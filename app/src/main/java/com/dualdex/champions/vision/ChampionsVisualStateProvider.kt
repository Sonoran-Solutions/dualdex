package com.dualdex.champions.vision

import com.dualdex.champions.ChampionsSpSpread
import com.dualdex.state.BattleCombatantSnapshot
import com.dualdex.state.GameStateProvider
import com.dualdex.state.GuardDecision
import com.dualdex.state.ObservationSourceKind
import com.dualdex.state.ProvenancedValue
import com.dualdex.state.SnapshotInvalidationReason
import com.dualdex.state.SnapshotSessionGuard
import com.dualdex.state.VersionedBattleSnapshot

enum class FrameRejection { BLACK_OR_SECURE, UNSUPPORTED_SIZE, NO_HP_BAR_VISIBLE, OUT_OF_ORDER, CLOSED }

sealed interface FrameResult {
    data class Accepted(val state: ChampionsVisualState) : FrameResult
    /** Nothing was read from the frame and the previous state stands; it ages through its timestamps. */
    data class Rejected(val reason: FrameRejection) : FrameResult
}

/** One Team Preview slot. [match] is the latest visual reading, also while a manual correction overrides it. */
data class VisualSlot(
    val index: Int,
    val species: ProvenancedValue<String>,
    val match: SlotMatch?,
    /** Always UNKNOWN: Stat Points are never shown on screen. */
    val statPoints: ProvenancedValue<ChampionsSpSpread> = ProvenancedValue.unknown()
)

/**
 * The normalized [snapshot] plus what it has no field for. HP bars give a share of an unknown maximum,
 * so they are kept here as `0f..1f`, in field order, and the snapshot's HP numbers stay UNKNOWN.
 */
data class ChampionsVisualState(
    val snapshot: VersionedBattleSnapshot,
    val playerSlots: List<VisualSlot>,
    val opponentSlots: List<VisualSlot>,
    val playerHp: List<ProvenancedValue<Float>>,
    val opponentHp: List<ProvenancedValue<Float>>
)

/**
 * Read-only observation of Pokémon Champions from frames the caller captured. It has no access to the
 * game's process, files or network, and starts no capture itself.
 *
 * Trust: a visual reading is `INFERRED`, with its confidence in the source detail. A manual correction
 * is `IMPORTED` (the provenance for values the user supplied) with the detail [MANUAL], and always wins
 * over any visual reading until it is cleared or the battle ends. Moves, items, abilities and Stat
 * Points are never inferred and stay `UNKNOWN`.
 *
 * Thread-safe. Listeners run outside the lock and one at a time, on a thread that published. They see
 * snapshots strictly in sequence order: one published while another is being delivered, by a listener or
 * another thread, waits for its turn, so the publishing call can return first. A disconnect replaces
 * whatever is still waiting and is the last thing any listener sees.
 *
 * All timestamps must come from one clock.
 */
class ChampionsVisualStateProvider(
    override val sessionId: String,
    private val rulesetId: String,
    private val packVersion: String,
    private val matcher: ChampionsSlotMatcher,
    private val layout: ChampionsFrameLayoutSpec = ChampionsFrameLayoutSpec.PROVISIONAL,
    private val hpEstimator: ChampionsHpBarEstimator = ChampionsHpBarEstimator()
) : GameStateProvider {
    override val sourceKind: ObservationSourceKind = ObservationSourceKind.RESTRICTED_EXTERNAL

    private data class SlotReading(val match: SlotMatch, val timestampMs: Long)
    private data class HpReading(val reading: HpBarReading?, val timestampMs: Long)

    private val guard = SnapshotSessionGuard(sessionId)
    private val listeners = mutableListOf<(VersionedBattleSnapshot) -> Unit>()
    private val overrides = mutableMapOf<Pair<VisualSide, Int>, ProvenancedValue<String>>()
    private var slots: Map<VisualSide, List<SlotReading>> = emptyMap()
    private var hp: Map<VisualSide, List<HpReading>> = emptyMap()
    private var state: ChampionsVisualState? = null
    private var sequence = 0L
    private var lastFrameMs = 0L
    /** Frames captured and corrections made up to here belong to an invalidated battle. */
    private var invalidatedUntilMs = -1L
    /** Calls still to be made, in order. */
    private val deliveries = ArrayDeque<Pair<(VersionedBattleSnapshot) -> Unit, VersionedBattleSnapshot>>()
    private var isDelivering = false
    private var closed = false

    /** Reads the six slots of both sides. Every reading replaces the previous one; doubt becomes UNKNOWN. */
    fun onTeamPreviewFrame(frame: ArgbFrame, timestampMs: Long): FrameResult = onFrame(frame, timestampMs) { image ->
        slots = VisualSide.values().associateWith { side ->
            layout.slots(side).map { SlotReading(matcher.match(frame.crop(it.toPixels(image))), timestampMs) }
        }
        null
    }

    /** Reads the HP bars of the active Pokémon. */
    fun onBattleFrame(frame: ArgbFrame, timestampMs: Long): FrameResult = onFrame(frame, timestampMs) { image ->
        val readings = VisualSide.values().associateWith { side ->
            layout.hpBars(side).map { HpReading(hpEstimator.estimate(frame.crop(it.toPixels(image))), timestampMs) }
        }
        // An empty bar is just a dark strip. Without a filled one somewhere, this is not a battle screen.
        if (readings.values.flatten().none { (it.reading?.ratio ?: 0f) > 0f }) return@onFrame FrameRejection.NO_HP_BAR_VISIBLE
        hp = readings
        null
    }

    /** Manual correction; null, and without effect, when it was made in a battle that has ended or the provider is closed. */
    fun overrideSlot(side: VisualSide, index: Int, species: String, timestampMs: Long): ChampionsVisualState? {
        requireSlot(index)
        require(species.isNotBlank()) { "Species is required" }
        return correct(timestampMs) { overrides[side to index] = ProvenancedValue.imported(species.trim(), timestampMs, MANUAL) }
    }

    /** Returns the slot to its latest visual reading; null as for [overrideSlot]. */
    fun clearOverride(side: VisualSide, index: Int, timestampMs: Long): ChampionsVisualState? {
        requireSlot(index)
        return correct(timestampMs) { overrides.remove(side to index) }
    }

    /** Null before the first reading and after an invalidation. */
    @Synchronized
    fun latestState(): ChampionsVisualState? = state

    @Synchronized
    override fun latestSnapshot(): VersionedBattleSnapshot? = guard.currentSnapshot()

    @Synchronized
    override fun addListener(listener: (VersionedBattleSnapshot) -> Unit) {
        listeners += listener
    }

    @Synchronized
    override fun removeListener(listener: (VersionedBattleSnapshot) -> Unit) {
        listeners.removeAll { it === listener }
        deliveries.removeAll { it.first === listener }
    }

    /**
     * Also forgets every reading and manual correction: they belonged to the battle that ended. So does
     * any frame captured or correction made up to [timestampMs], however late it arrives.
     */
    override fun invalidate(reason: SnapshotInvalidationReason, timestampMs: Long, atSequenceOrFrame: Long?) {
        synchronized(this) { invalidateLocked(reason, timestampMs, atSequenceOrFrame) }
        deliver()
    }

    override fun close() {
        synchronized(this) {
            closed = true
            invalidateLocked(SnapshotInvalidationReason.PROVIDER_DISCONNECT, 0L, null)
            listeners.clear()
        }
        deliver()
    }

    /** Callers hold the monitor. */
    private fun invalidateLocked(reason: SnapshotInvalidationReason, timestampMs: Long, atSequenceOrFrame: Long?) {
        val invalidated = guard.invalidate(reason, timestampMs, atSequenceOrFrame)
        slots = emptyMap()
        hp = emptyMap()
        overrides.clear()
        state = null
        sequence = maxOf(sequence, atSequenceOrFrame ?: 0L, invalidated?.sequenceOrFrame ?: 0L)
        // The snapshot's time is never earlier than what it invalidates, also when the caller gave no time.
        invalidatedUntilMs = maxOf(invalidatedUntilMs, invalidated?.timestampMs ?: timestampMs)
        if (invalidated == null) return
        if (reason == SnapshotInvalidationReason.PROVIDER_DISCONNECT) deliveries.clear()
        enqueue(invalidated)
    }

    /** Callers hold the monitor, which makes the queue follow the sequence. */
    private fun enqueue(snapshot: VersionedBattleSnapshot) = listeners.forEach { deliveries += it to snapshot }

    /** Makes the waiting calls, unless a caller further up the stack or on another thread already does. */
    private fun deliver() {
        synchronized(this) {
            if (isDelivering) return
            isDelivering = true
        }
        var failure: Throwable? = null
        while (true) {
            val (listener, snapshot) = synchronized(this) {
                deliveries.removeFirstOrNull().also { if (it == null) isDelivering = false }
            } ?: break
            try {
                listener(snapshot)
            } catch (e: Throwable) {
                // One broken listener must not keep the others from hearing about a disconnect.
                if (failure == null) failure = e else if (failure !== e) failure.addSuppressed(e)
            }
        }
        failure?.let { throw it }
    }

    private fun onFrame(frame: ArgbFrame, timestampMs: Long, read: (PixelRect) -> FrameRejection?): FrameResult {
        require(timestampMs >= 0L) { "timestampMs must be >= 0, was $timestampMs" }
        val image = layout.gameImage(frame.width, frame.height) ?: return FrameResult.Rejected(FrameRejection.UNSUPPORTED_SIZE)
        if (ChampionsHpBarEstimator.isBlackOrSecureFrame(frame)) return FrameResult.Rejected(FrameRejection.BLACK_OR_SECURE)
        val published: ChampionsVisualState
        synchronized(this) {
            if (closed) return FrameResult.Rejected(FrameRejection.CLOSED)
            // A frame that was analysed late must not replace a newer one, nor bring back a battle that has ended.
            if (timestampMs < lastFrameMs || timestampMs <= invalidatedUntilMs) return FrameResult.Rejected(FrameRejection.OUT_OF_ORDER)
            read(image)?.let { return FrameResult.Rejected(it) }
            lastFrameMs = timestampMs
            published = publish(timestampMs) ?: return FrameResult.Rejected(FrameRejection.CLOSED)
        }
        deliver()
        return FrameResult.Accepted(published)
    }

    private fun correct(timestampMs: Long, edit: () -> Unit): ChampionsVisualState? {
        require(timestampMs >= 0L) { "timestampMs must be >= 0, was $timestampMs" }
        val published: ChampionsVisualState
        synchronized(this) {
            if (closed || timestampMs <= invalidatedUntilMs) return null
            edit()
            published = publish(timestampMs) ?: return null
        }
        deliver()
        return published
    }

    /** Null when the guard has closed the session for good. Callers hold the monitor. */
    private fun publish(timestampMs: Long): ChampionsVisualState? {
        val playerSlots = visualSlots(VisualSide.PLAYER)
        val opponentSlots = visualSlots(VisualSide.OPPONENT)
        val snapshot = VersionedBattleSnapshot(
            sessionId = sessionId,
            sourceKind = sourceKind,
            sequenceOrFrame = sequence + 1,
            timestampMs = maxOf(timestampMs, lastFrameMs),
            rulesetId = rulesetId,
            packVersion = packVersion,
            playerCombatants = playerSlots.map(::combatant),
            opponentCombatants = opponentSlots.map(::combatant)
        )
        if (guard.offer(snapshot) !is GuardDecision.Accepted) return null
        sequence++
        return ChampionsVisualState(snapshot, playerSlots, opponentSlots, hpValues(VisualSide.PLAYER), hpValues(VisualSide.OPPONENT)).also {
            state = it
            enqueue(snapshot)
        }
    }

    private fun visualSlots(side: VisualSide): List<VisualSlot> = List(ChampionsFrameLayoutSpec.TEAM_SIZE) { index ->
        val reading = slots[side]?.get(index)
        val seen = reading?.match?.species?.let { ProvenancedValue.inferred(it, reading.timestampMs, detail(reading.match.confidence)) }
        VisualSlot(index, overrides[side to index] ?: seen ?: ProvenancedValue.unknown(), reading?.match)
    }

    private fun hpValues(side: VisualSide): List<ProvenancedValue<Float>> = List(layout.hpBars(side).size) { index ->
        val reading = hp[side]?.get(index)
        reading?.reading?.let { ProvenancedValue.inferred(it.ratio, reading.timestampMs, detail(it.confidence)) } ?: ProvenancedValue.unknown()
    }

    /** Only the species comes from the screen; everything hidden is stated as UNKNOWN rather than left out. */
    private fun combatant(slot: VisualSlot) = BattleCombatantSnapshot(
        slotIndex = slot.index,
        species = slot.species,
        level = ProvenancedValue.inferred(BATTLE_LEVEL, sourceDetail = "Champions battles are flat Level $BATTLE_LEVEL"),
        currentHp = ProvenancedValue.unknown(),
        maxHp = ProvenancedValue.unknown(),
        moves = List(MOVE_SLOTS) { ProvenancedValue.unknown() }
    )

    private fun detail(confidence: Float) = "visual, confidence ${(confidence * 100).toInt()}%"

    private fun requireSlot(index: Int) =
        require(index in 0 until ChampionsFrameLayoutSpec.TEAM_SIZE) { "Slot must be in 0..${ChampionsFrameLayoutSpec.TEAM_SIZE - 1}, got $index" }

    companion object {
        /** Source detail of a value the user corrected by hand. */
        const val MANUAL = "MANUAL"
        private const val BATTLE_LEVEL = 50
        private const val MOVE_SLOTS = 4
    }
}
