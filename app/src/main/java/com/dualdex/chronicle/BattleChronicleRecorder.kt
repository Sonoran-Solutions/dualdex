package com.dualdex.chronicle

import com.dualdex.nuzlocke.NuzlockeBattleKind
import com.dualdex.state.BattleCombatantSnapshot
import com.dualdex.state.BattleStatStages
import com.dualdex.state.GuardDecision
import com.dualdex.state.ProvenancedValue
import com.dualdex.state.SnapshotInvalidationReason
import com.dualdex.state.SnapshotSessionGuard
import com.dualdex.state.VersionedBattleSnapshot

/**
 * What a [VersionedBattleSnapshot] cannot express but its producer may know.
 *
 * @property playerSlotKeys opaque per-field-position keys (e.g. the party slot) that tell two
 *   Pokémon of the same species apart. Used only to detect switches; never recorded or exported.
 * @property outcome the observed result, honoured only for [SnapshotInvalidationReason.BATTLE_EXIT].
 */
data class BattleObservationContext(
    val battleKind: NuzlockeBattleKind = NuzlockeBattleKind.UNKNOWN,
    val areaName: String? = null,
    val turnNumber: Int? = null,
    val playerSlotKeys: List<Int?> = emptyList(),
    val foeSlotKeys: List<Int?> = emptyList(),
    val outcome: ChronicleBattleOutcome? = null
)

/**
 * Turns sequential battle snapshots into bounded, spoiler-safe [BattleChronicleSession]s.
 *
 * **Spoiler safety.** Only species, level, HP, status, stat stages and field conditions are read;
 * a snapshot's moves, held items and abilities are never touched. `slotIndex` is the field
 * position: a combatant outside the active positions (one in singles, two in doubles) is a benched
 * Pokémon and is ignored. Foe HP is reduced to a percentage. Values that are inferred, stale,
 * conflicted or unknown are treated as "not observed" and never produce an event.
 *
 * **Ordering.** Snapshots pass through a [SnapshotSessionGuard], so duplicates, regressions and
 * late frames of a closed session are ignored.
 *
 * **Lifecycle.** Any invalidation closes the running battle and keeps completed ones, except
 * `MANUAL_CLEAR` and `SESSION_SWITCH`, which drop everything and start over. A valid snapshot
 * without battlers says nothing and is ignored; the end of a battle is a `BATTLE_EXIT`.
 *
 * Thread-safe. Memory is bounded by [maxBattles] and [maxEventsPerBattle].
 */
class BattleChronicleRecorder(
    private val maxBattles: Int = MAX_BATTLES,
    private val maxEventsPerBattle: Int = MAX_EVENTS_PER_BATTLE
) {
    init {
        require(maxBattles in 1..MAX_BATTLES) { "maxBattles must be in 1..$MAX_BATTLES" }
        require(maxEventsPerBattle in 3..MAX_EVENTS_PER_BATTLE) {
            "maxEventsPerBattle must be in 3..$MAX_EVENTS_PER_BATTLE"
        }
    }

    private data class Seen(
        val side: ChronicleSide,
        val position: Int,
        val battler: ChronicleBattler,
        val hp: Int?,
        val maxHp: Int?,
        val status: String?,
        val stages: BattleStatStages?,
        val slotKey: Int?
    )

    /** @property staleStages the previous battler's stages, until this one's first stage reading. */
    private class Track(seen: Seen, var staleStages: BattleStatStages?) {
        var battler = seen.battler
        var slotKey = seen.slotKey
        var hp = seen.hp
        var maxHp = seen.maxHp
        var status = seen.status
        var stages = BattleStatStages()
        val fainted: Boolean get() = hp == 0
    }

    private class ActiveBattle(val number: Int, val startedAtMs: Long, start: BattleChronicleEvent.BattleStarted) {
        val events = ArrayList<BattleChronicleEvent>().apply { add(start) }
        var truncatedEvents = 0
        var lastTurn: Int? = start.turn
        val tracks = HashMap<Pair<ChronicleSide, Int>, Track>()
        val field = HashMap<ChronicleFieldCondition, String>()

        fun allFainted(side: ChronicleSide): Boolean {
            val own = tracks.filterKeys { it.first == side }.values
            return own.isNotEmpty() && own.all { it.fainted }
        }

        fun toSession(endedAtMs: Long?) =
            BattleChronicleSession(number, startedAtMs, endedAtMs, events.toList(), truncatedEvents)
    }

    private val guard = SnapshotSessionGuard()
    private val completed = ArrayDeque<BattleChronicleSession>()
    private var truncatedBattles = 0
    private var nextBattleNumber = 1
    private var active: ActiveBattle? = null

    /** Records [snapshot]; returns `false` when it was a duplicate or stale and was ignored. */
    @Synchronized
    fun observe(
        snapshot: VersionedBattleSnapshot,
        context: BattleObservationContext = BattleObservationContext()
    ): Boolean {
        val decision = guard.offer(snapshot) as? GuardDecision.Accepted ?: return false
        if (decision.replacedSessionId != null) {
            finish(ChronicleBattleOutcome.INTERRUPTED, snapshot.timestampMs)
        }
        val reason = snapshot.invalidationReason
        if (reason != null) close(reason, snapshot.timestampMs, context.outcome) else record(snapshot, context)
        return true
    }

    /** Applies [reason] right now, for producers that do not emit an invalidated snapshot. */
    @Synchronized
    fun invalidate(
        reason: SnapshotInvalidationReason,
        timestampMs: Long,
        outcome: ChronicleBattleOutcome? = null
    ) {
        guard.invalidate(reason, timestampMs)
        close(reason, timestampMs, outcome)
    }

    @Synchronized
    fun log(): BattleChronicleLog =
        BattleChronicleLog(completed + listOfNotNull(active?.toSession(endedAtMs = null)), truncatedBattles)

    private fun close(reason: SnapshotInvalidationReason, atMs: Long, outcome: ChronicleBattleOutcome?) {
        when (reason) {
            SnapshotInvalidationReason.MANUAL_CLEAR, SnapshotInvalidationReason.SESSION_SWITCH -> {
                active = null
                completed.clear()
                truncatedBattles = 0
                nextBattleNumber = 1
            }
            SnapshotInvalidationReason.BATTLE_EXIT -> finish(outcome ?: inferOutcome(), atMs)
            SnapshotInvalidationReason.ROM_RESET,
            SnapshotInvalidationReason.TITLE_TRANSITION,
            SnapshotInvalidationReason.PROVIDER_DISCONNECT -> finish(ChronicleBattleOutcome.INTERRUPTED, atMs)
        }
    }

    private fun inferOutcome(): ChronicleBattleOutcome {
        val battle = active ?: return ChronicleBattleOutcome.INTERRUPTED
        val kind = (battle.events.first() as BattleChronicleEvent.BattleStarted).kind
        return when {
            battle.allFainted(ChronicleSide.FOE) -> ChronicleBattleOutcome.VICTORY
            battle.allFainted(ChronicleSide.PLAYER) -> ChronicleBattleOutcome.DEFEAT
            kind == ChronicleBattleKind.WILD -> ChronicleBattleOutcome.FLED
            else -> ChronicleBattleOutcome.INTERRUPTED
        }
    }

    private fun finish(outcome: ChronicleBattleOutcome, atMs: Long) {
        val battle = active ?: return
        emit(battle, BattleChronicleEvent.BattleEnded(outcome, battle.lastTurn))
        completed.addLast(battle.toSession(maxOf(atMs, battle.startedAtMs)))
        active = null
    }

    private fun emit(battle: ActiveBattle, event: BattleChronicleEvent) {
        battle.events.add(event)
        if (battle.events.size > maxEventsPerBattle) {
            // BattleStarted is pinned so an evicted log still says which battle it describes.
            battle.events.removeAt(1)
            battle.truncatedEvents++
        }
    }

    private fun record(snapshot: VersionedBattleSnapshot, context: BattleObservationContext) {
        val doubles = snapshot.fieldState.battleFormat.observed()?.contains("double", ignoreCase = true) == true ||
            context.battleKind == NuzlockeBattleKind.DOUBLES ||
            context.battleKind == NuzlockeBattleKind.MULTI_OR_PARTNER
        val positions = if (doubles) 2 else 1
        val players = seen(ChronicleSide.PLAYER, snapshot.playerCombatants, positions, context.playerSlotKeys)
        val foes = seen(ChronicleSide.FOE, snapshot.opponentCombatants, positions, context.foeSlotKeys)
        val kind = when {
            doubles -> ChronicleBattleKind.DOUBLES
            context.battleKind == NuzlockeBattleKind.WILD_SINGLE -> ChronicleBattleKind.WILD
            context.battleKind == NuzlockeBattleKind.TRAINER_SINGLE -> ChronicleBattleKind.TRAINER
            else -> ChronicleBattleKind.UNKNOWN
        }
        val areaName = ChronicleTextSanitizer.singleLine(context.areaName).ifEmpty { null }
        val turn = context.turnNumber?.takeIf { it >= 0 }
        val field = observedField(snapshot)

        val battle = active ?: start(snapshot.timestampMs, players, foes, kind, areaName, turn, field) ?: return
        refineStart(battle, kind, areaName)
        if (turn != null) battle.lastTurn = turn
        (players + foes).forEach { apply(battle, it, turn) }
        for ((condition, current) in field) {
            val previous = battle.field.put(condition, current)
            if (previous != current && !(previous == null && current == CONDITION_NONE)) {
                emit(battle, BattleChronicleEvent.FieldConditionChanged(turn, condition, previous, current))
            }
        }
    }

    /** Needs a living, identified battler on each side, so end-of-battle leftovers never start one. */
    private fun start(
        atMs: Long,
        players: List<Seen>,
        foes: List<Seen>,
        kind: ChronicleBattleKind,
        areaName: String?,
        turn: Int?,
        field: List<Pair<ChronicleFieldCondition, String>>
    ): ActiveBattle? {
        if (players.none { it.hp != 0 } || foes.none { it.hp != 0 }) return null
        val known = field.toMap()
        val started = BattleChronicleEvent.BattleStarted(
            turn = turn,
            kind = kind,
            areaName = areaName,
            playerLeads = players.map { it.battler },
            foeLeads = foes.map { it.battler },
            weather = known[ChronicleFieldCondition.WEATHER],
            terrain = known[ChronicleFieldCondition.TERRAIN]
        )
        if (completed.size >= maxBattles) {
            completed.removeFirst()
            truncatedBattles++
        }
        return ActiveBattle(nextBattleNumber++, atMs, started).also { battle ->
            started.weather?.let { battle.field[ChronicleFieldCondition.WEATHER] = it }
            started.terrain?.let { battle.field[ChronicleFieldCondition.TERRAIN] = it }
            active = battle
        }
    }

    /** The battle type and area may only become readable a few frames after the leads do. */
    private fun refineStart(battle: ActiveBattle, kind: ChronicleBattleKind, areaName: String?) {
        val start = battle.events.first() as BattleChronicleEvent.BattleStarted
        battle.events[0] = start.copy(
            kind = if (start.kind == ChronicleBattleKind.UNKNOWN) kind else start.kind,
            areaName = start.areaName ?: areaName
        )
    }

    private fun apply(battle: ActiveBattle, seen: Seen, turn: Int?) {
        val key = seen.side to seen.position
        val known = battle.tracks[key]
        val track = when {
            known == null -> Track(seen, staleStages = null).also { battle.tracks[key] = it }
            isReplacement(known, seen) -> {
                emit(battle, BattleChronicleEvent.SwitchEvent(turn, seen.side, known.battler, seen.battler))
                // The engine clears stages a moment after the slot changes, so the first reading may
                // still be a copy of the previous battler's stages.
                Track(seen, staleStages = known.staleStages ?: known.stages.takeIf { it != BattleStatStages() })
                    .also { battle.tracks[key] = it }
            }
            else -> known
        }
        val leveled = track.battler.level != seen.battler.level
        track.battler = seen.battler
        track.slotKey = seen.slotKey ?: track.slotKey

        applyHp(battle, track, seen, turn, leveled)
        if (track.fainted) return
        applyStatus(battle, track, seen, turn)
        applyStages(battle, track, seen, turn)
    }

    private fun isReplacement(known: Track, seen: Seen): Boolean {
        val oldKey = known.slotKey
        if (oldKey != null && seen.slotKey != null) return oldKey != seen.slotKey
        return known.battler.species != seen.battler.species ||
            seen.battler.level < known.battler.level ||
            // Only the player's battler can gain a level mid-battle.
            (seen.side == ChronicleSide.FOE && seen.battler.level != known.battler.level) ||
            (known.fainted && seen.hp != null && seen.hp > 0)
    }

    private fun applyHp(battle: ActiveBattle, track: Track, seen: Seen, turn: Int?, leveled: Boolean) {
        val hp = seen.hp ?: return
        val maxHp = seen.maxHp ?: return
        val before = track.hp
        val rescaled = leveled || track.maxHp != maxHp
        track.hp = hp
        track.maxHp = maxHp
        // A level-up or max-HP change rescales the bar; that is not damage or healing.
        if (before == null || (rescaled && hp > 0)) return
        val hpBefore = before.coerceAtMost(maxHp)
        if (hpBefore == hp) return
        val side = seen.side
        val species = track.battler.species
        emit(
            battle,
            BattleChronicleEvent.DamageDelta(
                turn, side, species, hpBefore, hp, maxHp,
                percentDelta = BattleChronicleEvent.percentOf(hp - hpBefore, maxHp),
                knockedOut = hp == 0
            )
        )
        if (hp == 0) emit(battle, BattleChronicleEvent.FaintEvent(turn, side, species, track.battler.level))
    }

    private fun applyStatus(battle: ActiveBattle, track: Track, seen: Seen, turn: Int?) {
        val status = seen.status ?: return
        val previous = track.status
        track.status = status
        if (previous != null && previous != status) {
            emit(battle, BattleChronicleEvent.StatusChanged(turn, seen.side, track.battler.species, previous, status))
        }
    }

    private fun applyStages(battle: ActiveBattle, track: Track, seen: Seen, turn: Int?) {
        val stages = seen.stages ?: return
        val leftOver = track.staleStages == stages
        // Only one reading is withheld: a copy is gone by the next one, so if that shows the same
        // stages they are the new battler's own, raised while no stages could be read.
        track.staleStages = null
        if (leftOver) return
        val old = byStat(track.stages)
        for ((index, entry) in byStat(stages).withIndex()) {
            val (stat, stage) = entry
            val oldStage = old[index].second
            if (stage != oldStage) {
                emit(
                    battle,
                    BattleChronicleEvent.StatStageChanged(
                        turn, seen.side, track.battler.species, stat, oldStage, stage
                    )
                )
            }
        }
        track.stages = stages
    }

    private fun byStat(stages: BattleStatStages) = listOf(
        ChronicleStat.ATTACK to stages.atk,
        ChronicleStat.DEFENSE to stages.def,
        ChronicleStat.SP_ATTACK to stages.spa,
        ChronicleStat.SP_DEFENSE to stages.spd,
        ChronicleStat.SPEED to stages.spe,
        ChronicleStat.ACCURACY to stages.accuracy,
        ChronicleStat.EVASION to stages.evasion
    )

    private fun observedField(snapshot: VersionedBattleSnapshot): List<Pair<ChronicleFieldCondition, String>> {
        val field = snapshot.fieldState
        return listOfNotNull(
            field.weather.observed()?.let { ChronicleFieldCondition.WEATHER to conditionLabel(it) },
            field.terrain.observed()?.let { ChronicleFieldCondition.TERRAIN to conditionLabel(it) },
            field.trickRoomActive.observed()?.let {
                ChronicleFieldCondition.TRICK_ROOM to if (it) "Active" else CONDITION_NONE
            }
        )
    }

    private fun seen(
        side: ChronicleSide,
        combatants: List<BattleCombatantSnapshot>,
        positions: Int,
        slotKeys: List<Int?>
    ): List<Seen> = combatants
        .filter { it.slotIndex < positions }
        .distinctBy { it.slotIndex }
        .sortedBy { it.slotIndex }
        .mapNotNull { combatant ->
            val species = ChronicleTextSanitizer.singleLine(combatant.species.observed()).ifEmpty { return@mapNotNull null }
            val level = combatant.level.observed()?.takeIf { it >= 0 } ?: return@mapNotNull null
            val maxHp = combatant.maxHp.observed()?.takeIf { it > 0 }
            val hp = combatant.currentHp.observed()?.takeIf { maxHp != null }?.coerceIn(0, maxHp)
            val asPercent = side == ChronicleSide.FOE
            Seen(
                side = side,
                position = combatant.slotIndex,
                battler = ChronicleBattler(species, level),
                hp = if (asPercent && hp != null && maxHp != null) barPercent(hp, maxHp) else hp,
                maxHp = if (asPercent && maxHp != null) FOE_HP_SCALE else maxHp,
                status = combatant.status.observed()?.let(::conditionLabel),
                stages = combatant.statStages.observed(),
                slotKey = slotKeys.getOrNull(combatant.slotIndex)
            )
        }

    /** Like the in-game bar: never empty while the battler still has HP. */
    private fun barPercent(hp: Int, maxHp: Int): Int =
        if (hp == 0) 0 else (hp.toLong() * FOE_HP_SCALE / maxHp).toInt().coerceAtLeast(1)

    private fun conditionLabel(raw: String): String {
        val label = ChronicleTextSanitizer.singleLine(raw, CONDITION_NONE)
        return if (label.lowercase() in ABSENT_LABELS) CONDITION_NONE else label
    }

    /** The value only if it was actually observed; inferred, stale or conflicted data is not. */
    private fun <T : Any> ProvenancedValue<T>.observed(): T? = value.takeUnless { provenance.requiresCaution }

    private companion object {
        val ABSENT_LABELS = setOf("none", "clear", "healthy", "ok", "normal")
    }
}
