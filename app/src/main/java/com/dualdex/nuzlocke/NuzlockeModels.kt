package com.dualdex.nuzlocke

import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PlayerLocation

/** Outcome of the tracked wild encounter for a single area. */
enum class EncounterOutcome(val label: String) {
    MET("Met"),
    PENDING("Pending"),
    CAUGHT("Caught"),
    MISSED("Missed"),
    DUPES_SKIPPED("Dupes")
}

/** Battle shape observed from live emulator memory (mirrors native BattleKind). */
enum class NuzlockeBattleKind {
    NONE,
    WILD_SINGLE,
    TRAINER_SINGLE,
    DOUBLES,
    MULTI_OR_PARTNER,
    UNKNOWN
}

/** Recorded first wild encounter for one map area (`mapGroup:mapNum`). */
data class AreaEncounter(
    val areaKey: String,
    val areaName: String,
    val speciesId: Int,
    val speciesName: String,
    val level: Int,
    val outcome: EncounterOutcome,
    val recordedAtMs: Long
)

/** Permanently recorded fainted party member for a Nuzlocke run. */
data class FallenMon(
    val monKey: String,
    val speciesId: Int,
    val speciesName: String,
    val nickname: String,
    val level: Int,
    val areaName: String,
    val fallenAtMs: Long
)

/** Rule sets a run can be started from. [rules] the app cannot see are listed as reminders. */
enum class NuzlockePreset(val label: String, val rules: List<String>) {
    STANDARD("Standard", listOf("First encounter per area only", "Fainted Pokémon are gone for good")),
    HARDCORE(
        "Hardcore",
        STANDARD.rules + listOf(
            "Battle style: Set (honor rule)",
            "No Bag items in battle (honor rule)",
            "Level cap before each gym",
            "Dupes Clause"
        )
    )
}

/** Complete persisted Nuzlocke run state scoped to a single ROM SHA-256. */
data class NuzlockeRunState(
    val romSha256: String,
    val enabled: Boolean = false,
    val dupesClause: Boolean = true,
    /** The custom cap, or the last cap resolved from gym progression. */
    val levelCap: Int? = null,
    val encounters: Map<String, AreaEncounter> = emptyMap(),
    val fallen: Map<String, FallenMon> = emptyMap(),
    /** Runs saved before modes existed carry only [levelCap], which was always a custom cap. */
    val levelCapMode: LevelCapMode = if (levelCap != null) LevelCapMode.CUSTOM else LevelCapMode.OFF,
    val preset: NuzlockePreset = NuzlockePreset.STANDARD,
    /** Badge count entered by the player, for games whose badges cannot be read live. */
    val manualBadges: Int? = null,
    /** Chosen [GymCapTable.id] when a game has caps per difficulty; null means its default. */
    val capTableId: String? = null
) {
    /**
     * This run as loaded into a new session. An encounter still [EncounterOutcome.MET] lost its battle
     * with the session that saved it (e.g. the process was killed), so it is left for manual resolution.
     */
    fun withLostBattlesPending(): NuzlockeRunState = copy(
        encounters = encounters.mapValues { (_, encounter) ->
            if (encounter.outcome == EncounterOutcome.MET) encounter.copy(outcome = EncounterOutcome.PENDING) else encounter
        }
    )
}

/** Combined 32-bit Gen III Original Trainer ID (`(sid << 16) | tid`). */
val ParsedPokemon.otId: Long
    get() = ((sid.toLong() and 0xFFFFL) shl 16) or (tid.toLong() and 0xFFFFL)

/**
 * Stable per-Pokémon identity key across party slot changes and healing, based on `pid` and `otId`.
 * Returns an empty string for eggs, empty slots, or invalid reads so callers can fail closed.
 */
fun monIdentityKey(mon: ParsedPokemon): String {
    if (!mon.isValid || mon.isEmpty || mon.isEgg || mon.species <= 0) return ""
    return "${mon.pid}:${mon.otId}"
}

/** Stable map area key (`mapGroup:mapNum`) for a valid [PlayerLocation]. */
fun areaKeyOf(location: PlayerLocation): String = "${location.mapGroup}:${location.mapNum}"
