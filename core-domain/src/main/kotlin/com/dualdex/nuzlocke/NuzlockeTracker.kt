package com.dualdex.nuzlocke

import com.dualdex.battle.BattlePresence
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PlayerLocation

/**
 * Pure JVM Nuzlocke run state machine.
 *
 * Tracks first wild encounters per area (with optional Dupes Clause), resolves catches vs misses
 * when a wild battle ends, and permanently records fainted non-egg party Pokémon. Strictly
 * read-only with respect to emulator RAM and game saves, and fails closed whenever the run is
 * disabled or live observations are unverified/transitioning.
 */
class NuzlockeTracker(
    initialState: NuzlockeRunState,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private data class ActiveWildEncounter(
        val areaKey: String,
        val speciesId: Int,
        val initialPartyKeys: Set<String>,
        val initialOccupiedSlots: Int,
        val wasDupeSkip: Boolean
    ) {
        /** Set once the game has left this battle, even while its outcome cannot be read yet. */
        var exited = false
    }

    private var _state: NuzlockeRunState = initialState
    val state: NuzlockeRunState get() = _state

    private val observedAlivePartyKeys = mutableSetOf<String>()
    private var activeWildEncounter: ActiveWildEncounter? = null

    /**
     * Replaces the tracked state (e.g., on ROM switch) and drops all transient battle/session memory.
     * Call [interruptSession] first if the replaced state is to be kept.
     */
    fun loadState(nextState: NuzlockeRunState) {
        _state = nextState
        dropTransientState()
    }

    /**
     * Ends the observation session while the run goes on: core reset, state load, ROM unload, trust
     * drop, or tracking switched off. A running encounter can no longer be resolved from live reads,
     * so it is interrupted before the transient tracking (active battle, alive-key cache) is dropped.
     *
     * @return true if [state] changed and should be published/persisted.
     */
    fun interruptSession(): Boolean {
        val changed = interruptActiveEncounter()
        dropTransientState()
        return changed
    }

    private fun dropTransientState() {
        observedAlivePartyKeys.clear()
        activeWildEncounter = null
    }

    /**
     * Gives up on the running wild encounter because nothing read from now on can belong to its
     * battle: the next battle began, or the game went back to the title screen. The encounter stays
     * in the ledger as [EncounterOutcome.PENDING] for manual resolution.
     *
     * @return true if [state] changed and should be published/persisted.
     */
    fun interruptActiveEncounter(): Boolean {
        val interrupted = activeWildEncounter ?: return false
        activeWildEncounter = null
        return resolveEncounter(interrupted, EncounterOutcome.PENDING)
    }

    private fun resolveEncounter(encounter: ActiveWildEncounter, outcome: EncounterOutcome): Boolean {
        if (encounter.wasDupeSkip) return false
        val existing = _state.encounters[encounter.areaKey]
        if (existing?.outcome != EncounterOutcome.MET || existing.speciesId != encounter.speciesId) return false
        val updated = LinkedHashMap(_state.encounters)
        updated[encounter.areaKey] = existing.copy(outcome = outcome)
        _state = _state.copy(encounters = updated)
        return true
    }

    /**
     * Processes one verified live observation snapshot.
     *
     * When [party] is `null` (the live party read failed on this poll tick), no deaths are
     * recorded and any pending wild-encounter battle-exit resolution is deferred until a fresh
     * party read arrives.
     *
     * A battle exit is only resolved from a poll that positively saw no battle, by the same rule as
     * [com.dualdex.chronicle.LiveBattleChronicleFeed]: a party read once the next battle has begun
     * says nothing about the previous one.
     *
     * @param inBattle debounced over several polls, so it trails [presence] on both ends of a battle
     *   and can stay `true` from one battle into the next.
     * @param presence what this very poll saw. Only `NOT_OBSERVED` positively means "no battle", and
     *   a single one ends the running battle whatever [inBattle] says.
     * @return true if [state] changed and should be published/persisted.
     */
    fun onObservation(
        party: List<ParsedPokemon>?,
        enemyParty: List<ParsedPokemon?>,
        activeEnemyIndex: Int,
        battleKind: NuzlockeBattleKind,
        inBattle: Boolean,
        presence: BattlePresence,
        location: PlayerLocation?,
        areaName: String?,
        speciesNameResolver: (Int) -> String = { "#$it" }
    ): Boolean {
        if (!_state.enabled) return false

        var changed = false
        activeWildEncounter?.let { running ->
            if (!inBattle || presence == BattlePresence.NOT_OBSERVED) running.exited = true
            // Seeing a battle again after the exit means the next one, debounced or not.
            if (running.exited && presence == BattlePresence.OBSERVED) changed = interruptActiveEncounter()
        }
        if (party == null) return changed

        val occupiedPartySlots = party.count { it.isValid && !it.isEmpty }
        val validParty = party.filter { it.isValid && !it.isEmpty && !it.isEgg && it.species > 0 }
        val resolvedArea = resolveAreaName(location, areaName)

        // 1. Permanent fainting: require an observed alive (>0 HP) -> fainted (0 HP) transition.
        for (mon in validParty) {
            val key = monIdentityKey(mon)
            if (key.isEmpty()) continue
            if (mon.maxHp <= 0) continue

            if (mon.currentHp > 0) {
                observedAlivePartyKeys += key
            } else {
                val wasAlive = observedAlivePartyKeys.remove(key)
                if (wasAlive && key !in _state.fallen) {
                    val speciesName = resolveSpeciesName(mon.species, speciesNameResolver)
                    val nickname = mon.nickname.ifBlank { speciesName }
                    val fallenMon = FallenMon(
                        monKey = key,
                        speciesId = mon.species,
                        speciesName = speciesName,
                        nickname = nickname,
                        level = mon.level,
                        areaName = resolvedArea ?: "Unknown Area",
                        fallenAtMs = clockMs()
                    )
                    val updatedFallen = LinkedHashMap(_state.fallen)
                    updatedFallen[key] = fallenMon
                    _state = _state.copy(fallen = updatedFallen)
                    changed = true
                }
            }
        }

        // 2. Wild encounter capture/miss resolution once the end of the wild battle is confirmed.
        val pending = activeWildEncounter
        if (pending != null && presence == BattlePresence.NOT_OBSERVED) {
            // Fail closed on empty/transient party reads if the player had a party when the battle started.
            if (validParty.isEmpty() && pending.initialPartyKeys.isNotEmpty()) {
                return changed
            }
            activeWildEncounter = null
            val currentKeys = validParty.mapNotNull { monIdentityKey(it).ifEmpty { null } }.toSet()
            val caughtNewMon = validParty.any { mon ->
                val key = monIdentityKey(mon)
                key.isNotEmpty() && key !in pending.initialPartyKeys && mon.species == pending.speciesId
            }
            // When the party was full (>= 6 slots) a catch goes directly to the PC, and when party
            // continuity cannot be established, leave the outcome PENDING for manual resolution
            // instead of falsely marking MISSED.
            val resolvedOutcome = when {
                caughtNewMon -> EncounterOutcome.CAUGHT
                pending.initialOccupiedSlots !in 1..5 -> EncounterOutcome.PENDING
                !currentKeys.containsAll(pending.initialPartyKeys) -> EncounterOutcome.PENDING
                else -> EncounterOutcome.MISSED
            }
            if (resolveEncounter(pending, resolvedOutcome)) changed = true
        }

        // 3. First wild encounter detection on entry into a verified wild single battle, which this
        // very poll must have seen: the debounced flag alone may still belong to the previous one.
        if (inBattle &&
            presence == BattlePresence.OBSERVED &&
            activeWildEncounter == null &&
            battleKind == NuzlockeBattleKind.WILD_SINGLE &&
            location != null && location.isValid
        ) {
            val wildEnemy = enemyParty.getOrNull(activeEnemyIndex)
                ?.takeIf { it.isValid && !it.isEmpty && !it.isEgg && it.species > 0 }
            if (wildEnemy != null) {
                val areaKey = areaKeyOf(location)
                val existing = _state.encounters[areaKey]
                val areaOpen = existing == null || existing.outcome == EncounterOutcome.DUPES_SKIPPED
                if (areaOpen) {
                    val isDupe = _state.dupesClause && isDupeSpecies(wildEnemy.species, validParty)
                    val outcome = if (isDupe) EncounterOutcome.DUPES_SKIPPED else EncounterOutcome.MET
                    val encounter = AreaEncounter(
                        areaKey = areaKey,
                        areaName = resolvedArea ?: "Area $areaKey",
                        speciesId = wildEnemy.species,
                        speciesName = resolveSpeciesName(wildEnemy.species, speciesNameResolver),
                        level = wildEnemy.level,
                        outcome = outcome,
                        recordedAtMs = clockMs()
                    )
                    val updatedEncounters = LinkedHashMap(_state.encounters)
                    updatedEncounters[areaKey] = encounter
                    _state = _state.copy(encounters = updatedEncounters)
                    activeWildEncounter = ActiveWildEncounter(
                        areaKey = areaKey,
                        speciesId = wildEnemy.species,
                        initialPartyKeys = validParty.mapNotNull { monIdentityKey(it).ifEmpty { null } }.toSet(),
                        initialOccupiedSlots = occupiedPartySlots,
                        wasDupeSkip = isDupe
                    )
                    changed = true
                }
            }
        }

        return changed
    }

    fun setEnabled(enabled: Boolean): Boolean {
        if (_state.enabled == enabled) return false
        _state = _state.copy(enabled = enabled)
        interruptSession()
        return true
    }

    fun setDupesClause(enabled: Boolean): Boolean {
        if (_state.dupesClause == enabled) return false
        _state = _state.copy(dupesClause = enabled)
        return true
    }

    /** Sets a custom cap, or turns the cap off when null. */
    fun setLevelCap(levelCap: Int?): Boolean {
        val normalized = levelCap?.takeIf { it > 0 }?.coerceAtMost(100)
        return update(
            _state.copy(
                levelCap = normalized,
                levelCapMode = if (normalized != null) LevelCapMode.CUSTOM else LevelCapMode.OFF
            )
        )
    }

    fun setLevelCapMode(mode: LevelCapMode): Boolean = update(
        _state.copy(
            levelCapMode = mode,
            // Leaving gym progression keeps its number as a starting point for a custom cap.
            levelCap = if (mode == LevelCapMode.CUSTOM) _state.levelCap ?: DEFAULT_CUSTOM_CAP else null
        )
    )

    /** Records the cap gym progression resolved to, so every screen shows the same number. */
    fun syncGymCap(cap: Int?): Boolean {
        if (_state.levelCapMode != LevelCapMode.PROFILE_GYM_PROGRESSION) return false
        return update(_state.copy(levelCap = cap))
    }

    fun setManualBadges(badges: Int?): Boolean =
        update(_state.copy(manualBadges = badges?.coerceIn(0, GymCapTable.BADGES)))

    fun setCapTable(tableId: String?): Boolean = update(_state.copy(capTableId = tableId))

    /**
     * Applies a rule preset. Hardcore turns on the Dupes Clause and a level cap, keeping a custom
     * cap the player already chose; Standard drops only the gym cap Hardcore would have added.
     */
    fun applyPreset(preset: NuzlockePreset): Boolean {
        val custom = _state.levelCapMode == LevelCapMode.CUSTOM
        return update(
            when (preset) {
                NuzlockePreset.HARDCORE -> _state.copy(
                    preset = preset,
                    dupesClause = true,
                    levelCapMode = if (custom) LevelCapMode.CUSTOM else LevelCapMode.PROFILE_GYM_PROGRESSION
                )
                NuzlockePreset.STANDARD -> _state.copy(
                    preset = preset,
                    levelCapMode = if (custom) LevelCapMode.CUSTOM else LevelCapMode.OFF,
                    levelCap = if (custom) _state.levelCap else null
                )
            }
        )
    }

    private fun update(next: NuzlockeRunState): Boolean {
        if (next == _state) return false
        _state = next
        return true
    }

    fun overrideEncounterOutcome(areaKey: String, outcome: EncounterOutcome): Boolean {
        val existing = _state.encounters[areaKey] ?: return false
        if (existing.outcome == outcome) return false
        if (activeWildEncounter?.areaKey == areaKey) {
            activeWildEncounter = null
        }
        val updated = LinkedHashMap(_state.encounters)
        updated[areaKey] = existing.copy(outcome = outcome)
        _state = _state.copy(encounters = updated)
        return true
    }

    fun reviveFallen(monKey: String): Boolean {
        if (monKey !in _state.fallen) return false
        val updated = LinkedHashMap(_state.fallen)
        updated.remove(monKey)
        // Do not add monKey to observedAlivePartyKeys; it must be observed > 0 HP before fainting again.
        observedAlivePartyKeys.remove(monKey)
        _state = _state.copy(fallen = updated)
        return true
    }

    /** The user starts over: unlike [interruptSession], nothing of the run is kept. */
    fun resetRun(): Boolean {
        val changed = _state.encounters.isNotEmpty() || _state.fallen.isNotEmpty()
        dropTransientState()
        if (!changed) return false
        _state = _state.copy(encounters = emptyMap(), fallen = emptyMap())
        return true
    }

    private fun isDupeSpecies(speciesId: Int, validParty: List<ParsedPokemon>): Boolean {
        if (validParty.any { it.species == speciesId }) return true
        if (_state.encounters.values.any { it.speciesId == speciesId && it.outcome == EncounterOutcome.CAUGHT }) {
            return true
        }
        if (_state.fallen.values.any { it.speciesId == speciesId }) return true
        return false
    }

    private fun resolveSpeciesName(speciesId: Int, resolver: (Int) -> String): String =
        resolver(speciesId).ifBlank { "#$speciesId" }

    private fun resolveAreaName(location: PlayerLocation?, areaName: String?): String? {
        val trimmed = areaName?.trim()
        if (!trimmed.isNullOrEmpty()) return trimmed
        return if (location != null && location.isValid) "Area ${areaKeyOf(location)}" else null
    }

    private companion object {
        const val DEFAULT_CUSTOM_CAP = 15
    }
}
