package com.dualdex.chronicle

import com.dualdex.battle.BattlePresence
import com.dualdex.battle.BattleUiState
import com.dualdex.battle.StatStages
import com.dualdex.battle.StatusConditionDecoder
import com.dualdex.calculator.CalcLiveFieldResolver
import com.dualdex.calculator.LiveWeatherStatus
import com.dualdex.nuzlocke.NuzlockeBattleKind
import com.dualdex.nuzlocke.monIdentityKey
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.hns.BattlerRuntimeObservation
import com.dualdex.pokemon.hns.HnsFieldState
import com.dualdex.pokemon.hns.HnsFieldStatus
import com.dualdex.romhack.RomHackProfile
import com.dualdex.state.BattleCombatantSnapshot
import com.dualdex.state.BattleFieldSnapshot
import com.dualdex.state.BattleStatStages
import com.dualdex.state.ObservationSourceKind
import com.dualdex.state.ProvenancedValue
import com.dualdex.state.SnapshotInvalidationReason
import com.dualdex.state.VersionedBattleSnapshot

/** Field conditions as verified live memory shows them; `null` means "not observed". */
data class LiveChronicleField(
    val weather: String? = null,
    val terrain: String? = null,
    val trickRoom: Boolean? = null
) {
    companion object {
        private val TERRAINS = listOf(
            HnsFieldStatus.GRASSY_TERRAIN, HnsFieldStatus.MISTY_TERRAIN,
            HnsFieldStatus.ELECTRIC_TERRAIN, HnsFieldStatus.PSYCHIC_TERRAIN
        )

        fun hns(player: BattlerRuntimeObservation?, enemy: BattlerRuntimeObservation?): LiveChronicleField {
            val resolved = CalcLiveFieldResolver.resolveHns(player, enemy)
            val state = player?.state?.takeIf { it.fieldStatusesReadable }?.let { HnsFieldState.decode(it.fieldStatuses) }
            return LiveChronicleField(
                weather = weatherLabel(resolved.weatherStatus, resolved.weatherName),
                terrain = state?.let { field -> TERRAINS.firstOrNull(field::has)?.displayName ?: CONDITION_NONE },
                trickRoom = state?.has(HnsFieldStatus.TRICK_ROOM)
            )
        }

        fun other(
            profile: RomHackProfile,
            player: LiveBattlerSnapshot?,
            enemy: LiveBattlerSnapshot?
        ): LiveChronicleField {
            if (player == null || enemy == null) return LiveChronicleField()
            val resolved = CalcLiveFieldResolver.resolveNonHns(profile, player, enemy)
            // These games' field bits are not decoded, so only an all-clear word is a statement.
            val clear = resolved.fieldStateObserved && player.fieldStatuses == 0
            return LiveChronicleField(
                weather = weatherLabel(resolved.weatherStatus, resolved.weatherName),
                terrain = CONDITION_NONE.takeIf { clear },
                trickRoom = false.takeIf { clear }
            )
        }

        private fun weatherLabel(status: LiveWeatherStatus, name: String?): String? = when (status) {
            LiveWeatherStatus.CLEAR -> CONDITION_NONE
            LiveWeatherStatus.MODELLED -> name
            LiveWeatherStatus.UNMODELLED, LiveWeatherStatus.UNOBSERVED -> null
        }
    }
}

/**
 * One poll tick of verified live memory. Every value must have been read on this very tick: a failed
 * read is `null` (or `UNKNOWN`), never the last known value, which would be logged as confirmed.
 *
 * @property inBattle debounced over several polls, so it trails [presence] on both ends of a battle
 *   and can stay `true` from one battle into the next.
 * @property presence what this very poll saw. Only `NOT_OBSERVED` positively means "no battle", and
 *   a single one ends the running battle whatever [inBattle] says.
 * @property playerSlots party slot per field position; `null` while it cannot be resolved.
 * @property battleKind from the game's battle-type flags or the battlers on the field only. It is
 *   exported, so it must never depend on how many Pokémon the foe has in reserve.
 */
data class LiveBattleObservation(
    val inBattle: Boolean,
    val presence: BattlePresence,
    val party: List<ParsedPokemon>?,
    val enemyParty: List<ParsedPokemon?>?,
    val playerSlots: List<Int?>,
    val foeSlots: List<Int?>,
    val playerStages: StatStages? = null,
    val foeStages: StatStages? = null,
    val battleKind: NuzlockeBattleKind = NuzlockeBattleKind.UNKNOWN,
    val areaName: String? = null,
    val uiState: BattleUiState = BattleUiState.UNKNOWN,
    val field: LiveChronicleField = LiveChronicleField(),
    val rulesetId: String = "unknown",
    val speciesName: (Int) -> String = { "#$it" }
)

/**
 * Adapts the embedded core's poll loop to [BattleChronicleRecorder].
 *
 * Only the battlers on the field are ever put into a snapshot, and only their species, level, HP,
 * status and stat stages: a trainer's unseen team, moves, items and abilities stay out entirely.
 *
 * Not thread-safe; the owner serializes calls (see `CompanionViewModel.observationSessionLock`).
 */
class LiveBattleChronicleFeed(private val clockMs: () -> Long = System::currentTimeMillis) {

    private class LiveBattle(val turnsObservable: Boolean) {
        /** What a catch is told by: the party on the first poll that saw both it and this battle. */
        var partyAtStart: List<ParsedPokemon>? = null
        var kind = NuzlockeBattleKind.UNKNOWN
        var doubles = false
        /** Set once the game has left this battle, even while its outcome cannot be read yet. */
        var exitedAtMs: Long? = null
        val lastPlayerSlots = HashMap<Int, Int>()
        val lastFoeSlots = HashMap<Int, Int>()
        var foes: Map<Int, ParsedPokemon> = emptyMap()
        var partyWiped = false
        var turn: Int? = null
        var turnResolved = true
    }

    private val recorder = BattleChronicleRecorder()
    private var romSha256: String? = null
    private var sessionNumber = 0L
    private var sequence = 0L
    private var battle: LiveBattle? = null
    private var sawOutOfBattle = false

    /** Starts a fresh chronicle when [sha256] is a different game; `null` only pauses recording. */
    fun bindRom(sha256: String?) {
        val next = sha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (next == null) {
            interrupt(SnapshotInvalidationReason.PROVIDER_DISCONNECT)
        } else if (next != romSha256) {
            reset(SnapshotInvalidationReason.SESSION_SWITCH)
            romSha256 = next
        }
    }

    /** Drops every recorded battle, e.g. because the Nuzlocke run was reset. */
    fun clear() = reset(SnapshotInvalidationReason.MANUAL_CLEAR)

    /** Closes a running battle whose observation broke off. Idempotent and cheap when idle. */
    fun interrupt(reason: SnapshotInvalidationReason) {
        sawOutOfBattle = false
        val interrupted = battle ?: return
        recorder.invalidate(reason, interrupted.exitedAtMs ?: clockMs())
        startSession()
    }

    /** The battles recorded for [sha256]; empty for any other game. */
    fun log(sha256: String?): BattleChronicleLog =
        if (sha256 != null && sha256.equals(romSha256, ignoreCase = true)) recorder.log() else BattleChronicleLog()

    fun onTick(tick: LiveBattleObservation) {
        val outOfBattle = !tick.inBattle || tick.presence == BattlePresence.NOT_OBSERVED
        battle?.let { running ->
            if (outOfBattle) running.exitedAtMs = running.exitedAtMs ?: clockMs()
            if (running.exitedAtMs == null) return@let
            when (tick.presence) {
                // Already the next battle, debounced or not: its party says nothing about this one.
                BattlePresence.OBSERVED -> endBattle(running, ChronicleBattleOutcome.INTERRUPTED)
                // A catch or a wipe can only be told from a fresh party read, so wait for one.
                BattlePresence.NOT_OBSERVED ->
                    if (tick.party != null) endBattle(running, outcomeOf(running, tick.party))
                BattlePresence.UNKNOWN -> return
            }
        }
        if (tick.presence == BattlePresence.NOT_OBSERVED) sawOutOfBattle = true
        if (outOfBattle) return
        // An unreadable probe continues a running battle but is no evidence of a new one.
        if (battle == null && tick.presence != BattlePresence.OBSERVED) return
        val current = battle ?: LiveBattle(turnsObservable = sawOutOfBattle).also { battle = it }
        sawOutOfBattle = false
        // On an unreadable probe the battle may already be over, and the party may include its catch.
        if (current.partyAtStart == null && tick.presence == BattlePresence.OBSERVED) current.partyAtStart = tick.party
        if (tick.battleKind != NuzlockeBattleKind.UNKNOWN) current.kind = tick.battleKind
        // Sticky: a double battle stays one when only a single battler per side is left.
        current.doubles = current.doubles || maxOf(tick.playerSlots.size, tick.foeSlots.size) > 1 ||
            tick.battleKind == NuzlockeBattleKind.DOUBLES || tick.battleKind == NuzlockeBattleKind.MULTI_OR_PARTNER
        advanceTurn(current, tick.uiState)

        val party = tick.party ?: return
        current.partyWiped = isWiped(party)
        val playerSlots = resolveSlots(tick.playerSlots, current.lastPlayerSlots, party)
        val enemyParty = tick.enemyParty.orEmpty()
        val foeSlots = resolveSlots(tick.foeSlots, current.lastFoeSlots, enemyParty)
        val players = battlers(playerSlots, party)
        val foes = battlers(foeSlots, enemyParty)
        if (foes.isNotEmpty()) current.foes = foes

        // The stage reader describes the single battler of a side, so it says nothing in doubles.
        val playerStages = tick.playerStages.takeUnless { current.doubles }
        val foeStages = tick.foeStages.takeUnless { current.doubles }
        recorder.observe(
            VersionedBattleSnapshot(
                sessionId = "live-$sessionNumber",
                sourceKind = ObservationSourceKind.EMBEDDED_LIBRETRO,
                sequenceOrFrame = ++sequence,
                timestampMs = clockMs().coerceAtLeast(0L),
                rulesetId = tick.rulesetId.ifBlank { "unknown" },
                packVersion = "live",
                playerCombatants = combatants(players, playerStages, tick.speciesName),
                opponentCombatants = combatants(foes, foeStages, tick.speciesName),
                fieldState = BattleFieldSnapshot(
                    battleFormat = ProvenancedValue.confirmed(if (current.doubles) "Doubles" else "Singles"),
                    weather = known(tick.field.weather),
                    terrain = known(tick.field.terrain),
                    trickRoomActive = known(tick.field.trickRoom)
                )
            ),
            BattleObservationContext(
                battleKind = current.kind,
                areaName = tick.areaName,
                turnNumber = current.turn,
                playerSlotKeys = playerSlots,
                foeSlotKeys = foeSlots
            )
        )
    }

    private fun endBattle(ended: LiveBattle, outcome: ChronicleBattleOutcome) {
        battle = null
        recorder.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, ended.exitedAtMs ?: clockMs(), outcome)
        sequence++ // the invalidation took the next number of this still-open session
    }

    private fun outcomeOf(ended: LiveBattle, party: List<ParsedPokemon>): ChronicleBattleOutcome {
        val foes = ended.foes.values
        val keysAtStart = ended.partyAtStart?.map(::monIdentityKey)
        val partyWasFull = ended.partyAtStart.let { it == null || it.size >= PARTY_SIZE }
        val caught = keysAtStart != null && party.any { mon ->
            val key = monIdentityKey(mon)
            key.isNotEmpty() && key !in keysAtStart && foes.any { it.species == mon.species }
        }
        return when {
            ended.partyWiped || isWiped(party) -> ChronicleBattleOutcome.DEFEAT
            foes.isNotEmpty() && foes.all { it.currentHp <= 0 } -> ChronicleBattleOutcome.VICTORY
            caught -> ChronicleBattleOutcome.CAUGHT
            // With a full party a catch goes to the PC, which looks the same as running away.
            ended.kind == NuzlockeBattleKind.WILD_SINGLE && !partyWasFull -> ChronicleBattleOutcome.FLED
            else -> ChronicleBattleOutcome.INTERRUPTED
        }
    }

    /**
     * A turn begins when the command menu returns after a turn was executed, so backing out of the
     * move or party menu does not count. Unknown if recording did not see the battle begin.
     */
    private fun advanceTurn(battle: LiveBattle, uiState: BattleUiState) {
        if (!battle.turnsObservable) return
        if (uiState == BattleUiState.TURN_RUNNING) battle.turnResolved = true
        if (battle.turnResolved && (uiState == BattleUiState.COMMAND_MENU || uiState == BattleUiState.MOVE_MENU)) {
            battle.turn = (battle.turn ?: 0) + 1
            battle.turnResolved = false
        }
    }

    /**
     * The reader withholds a fainted battler's slot until its replacement arrives. The previous slot
     * still names it as long as that party member is at 0 HP, which is how the knockout is seen.
     */
    private fun resolveSlots(
        now: List<Int?>,
        last: MutableMap<Int, Int>,
        party: List<ParsedPokemon?>
    ): List<Int?> = now.mapIndexed { position, slot ->
        if (slot != null) last[position] = slot
        slot ?: last[position]?.takeIf { previous ->
            party.getOrNull(previous)?.let { it.maxHp > 0 && it.currentHp <= 0 } == true
        }
    }

    private fun battlers(slots: List<Int?>, party: List<ParsedPokemon?>): Map<Int, ParsedPokemon> =
        slots.withIndex().mapNotNull { (position, slot) ->
            slot?.let(party::getOrNull)?.takeIf { monIdentityKey(it).isNotEmpty() }?.let { position to it }
        }.toMap()

    private fun combatants(
        battlers: Map<Int, ParsedPokemon>,
        stages: StatStages?,
        speciesName: (Int) -> String
    ): List<BattleCombatantSnapshot> = battlers.map { (position, mon) ->
        BattleCombatantSnapshot(
            slotIndex = position,
            species = ProvenancedValue.confirmed(speciesName(mon.species).ifBlank { "#${mon.species}" }),
            level = ProvenancedValue.confirmed(mon.level),
            currentHp = known(mon.currentHp.takeIf { mon.maxHp > 0 }),
            maxHp = known(mon.maxHp.takeIf { it > 0 }),
            status = ProvenancedValue.confirmed(StatusConditionDecoder.decode(mon.statusCondition).displayName),
            statStages = known(stages?.let { BattleStatStages(it.atk, it.def, it.spa, it.spd, it.spe, it.acc, it.eva) })
        )
    }

    private fun isWiped(party: List<ParsedPokemon>): Boolean {
        val members = party.filter { monIdentityKey(it).isNotEmpty() && it.maxHp > 0 }
        return members.isNotEmpty() && members.all { it.currentHp <= 0 }
    }

    private fun reset(reason: SnapshotInvalidationReason) {
        recorder.invalidate(reason, clockMs())
        startSession()
        sawOutOfBattle = false
    }

    /** Terminal invalidations close a session id for good, so recording continues under a new one. */
    private fun startSession() {
        battle = null
        sessionNumber++
        sequence = 0L
    }

    private fun <T : Any> known(value: T?): ProvenancedValue<T> =
        if (value == null) ProvenancedValue.unknown() else ProvenancedValue.confirmed(value)

    private companion object {
        const val PARTY_SIZE = 6
    }
}
