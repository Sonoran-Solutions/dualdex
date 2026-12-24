package com.dualdex.nuzlocke

import com.dualdex.pokemon.ParsedPokemon

/** How a run's level cap is decided. */
enum class LevelCapMode(val label: String) {
    OFF("Off"),
    CUSTOM("Custom"),
    PROFILE_GYM_PROGRESSION("Next gym")
}

/** Where the badge count behind a gym-progression cap came from. */
enum class BadgeCountSource { LIVE, MANUAL }

data class BadgeCount(val count: Int, val source: BadgeCountSource)

/**
 * Highest level allowed before each major fight, indexed by badges held: entry 0 is the first gym's
 * cap and entry 8 is the League's.
 */
data class GymCapTable(
    val id: String,
    val label: String,
    val caps: List<Int>,
    /** Extra context for a badge count where one number cannot tell the whole story. */
    val notes: Map<Int, String> = emptyMap()
) {
    init {
        require(caps.size == BADGES + 1) { "$id must list ${BADGES + 1} caps, has ${caps.size}" }
    }

    companion object {
        const val BADGES = 8
    }
}

enum class LevelCapFlagKind(val label: String) {
    APPROACHING("1 level below cap"),
    AT_CAP("at cap"),
    OVER("over cap")
}

data class LevelCapFlag(val name: String, val level: Int, val kind: LevelCapFlagKind)

/** The cap in force now, or why there is none. */
data class LevelCapStatus(
    val mode: LevelCapMode,
    val cap: Int? = null,
    /** "Gym 3", "League", or null outside gym progression. */
    val nextFight: String? = null,
    val badges: BadgeCount? = null,
    val table: GymCapTable? = null,
    val note: String? = null,
    val unavailableReason: String? = null,
    val flags: List<LevelCapFlag> = emptyList()
) {
    val overCap: List<LevelCapFlag> get() = flags.filter { it.kind == LevelCapFlagKind.OVER }
}

/**
 * Gym-progression level caps for the games whose boss levels are documented.
 *
 * A profile without its own table gets none. ROM hacks built on a vanilla game (Emerald Kaizo,
 * Emerald Legacy, ...) have different rosters, so they never inherit the vanilla caps.
 */
object NuzlockeLevelCaps {
    // Emerald and FireRed/LeafGreen match GuideCatalog; Ruby/Sapphire per
    // nuzlockeuniversity.ca/2022/01/18/hardcore-nuzlocke-level-caps-by-generation
    private val EMERALD = listOf(
        GymCapTable("emerald", "Emerald", listOf(15, 19, 24, 29, 31, 33, 42, 46, 58))
    )
    private val RUBY_SAPPHIRE = listOf(
        GymCapTable("ruby_sapphire", "Ruby/Sapphire", listOf(15, 18, 23, 28, 31, 33, 42, 43, 58))
    )
    private val FIRERED_LEAFGREEN = listOf(
        GymCapTable("firered_leafgreen", "FireRed/LeafGreen", listOf(14, 21, 24, 29, 43, 43, 47, 50, 63))
    )

    // pokehns-expansion src/caps.c at 1f42b74dff0e9fe942419845d040663dd829a973 (Johto badges).
    private val HEART_AND_SOUL = listOf(
        GymCapTable("hns_normal", "Normal", listOf(11, 16, 21, 25, 31, 36, 38, 45, 56)),
        GymCapTable("hns_hard", "Hard", listOf(8, 15, 20, 23, 29, 33, 37, 42, 54))
    )

    // pokemonunbound.miraheze.org/wiki/Level_Cap
    private val UNBOUND = listOf(
        GymCapTable(
            "unbound_vanilla", "Vanilla", listOf(15, 22, 29, 33, 43, 51, 55, 60, 66),
            mapOf(4 to "Lv37 until Tarmigan Mansion is cleared, then Lv43 for Gym 5")
        ),
        GymCapTable(
            "unbound_difficult", "Difficult+", listOf(20, 26, 32, 36, 45, 52, 57, 61, 75),
            mapOf(4 to "Lv40 until Tarmigan Mansion is cleared, then Lv45 for Gym 5")
        )
    )

    // radicalredtracker.com/level-caps (v4.1)
    private val RADICAL_RED = listOf(
        GymCapTable("radical_red_normal", "Normal", listOf(15, 27, 34, 44, 59, 68, 76, 81, 85)),
        GymCapTable("radical_red_hardcore", "Hardcore", listOf(16, 28, 36, 44, 59, 68, 76, 81, 85))
    )

    /** Cap tables for a ROM profile, one per in-game difficulty, default first. Empty if unknown. */
    fun tablesFor(profileId: String): List<GymCapTable> = when (profileId) {
        "vanilla_emerald" -> EMERALD
        "vanilla_ruby", "vanilla_sapphire" -> RUBY_SAPPHIRE
        "vanilla_firered", "vanilla_leafgreen" -> FIRERED_LEAFGREEN
        "heart_and_soul" -> HEART_AND_SOUL
        "unbound" -> UNBOUND
        "radical_red" -> RADICAL_RED
        else -> emptyList()
    }

    /**
     * Resolves the cap for [state].
     *
     * @param liveBadges badges read from the running game, or null when they were not observed. A
     *   live count always wins over the player's own [NuzlockeRunState.manualBadges].
     * @param liveTableId the difficulty the running game itself reports, when it is readable
     */
    fun evaluate(
        state: NuzlockeRunState,
        profileId: String,
        liveBadges: Int?,
        party: List<ParsedPokemon> = emptyList(),
        liveTableId: String? = null,
        nameOf: (ParsedPokemon) -> String = { it.nickname.ifBlank { "#${it.species}" } }
    ): LevelCapStatus {
        val status = when (state.levelCapMode) {
            LevelCapMode.OFF -> LevelCapStatus(LevelCapMode.OFF)
            LevelCapMode.CUSTOM -> LevelCapStatus(
                LevelCapMode.CUSTOM,
                cap = state.levelCap,
                unavailableReason = if (state.levelCap == null) "No custom cap set" else null
            )
            LevelCapMode.PROFILE_GYM_PROGRESSION -> gymStatus(state, profileId, liveBadges, liveTableId)
        }
        val cap = status.cap ?: return status
        return status.copy(flags = flags(party, cap, state.fallen.keys, nameOf))
    }

    private fun gymStatus(
        state: NuzlockeRunState,
        profileId: String,
        liveBadges: Int?,
        liveTableId: String?
    ): LevelCapStatus {
        val mode = LevelCapMode.PROFILE_GYM_PROGRESSION
        val tables = tablesFor(profileId)
        val table = tables.firstOrNull { it.id == liveTableId }
            ?: tables.firstOrNull { it.id == state.capTableId }
            ?: tables.firstOrNull()
            ?: return LevelCapStatus(mode, unavailableReason = "No gym caps for this game. Set a custom cap instead.")
        // An impossible count from either source is no count at all.
        val possible = 0..GymCapTable.BADGES
        val badges = liveBadges?.takeIf { it in possible }?.let { BadgeCount(it, BadgeCountSource.LIVE) }
            ?: state.manualBadges?.takeIf { it in possible }?.let { BadgeCount(it, BadgeCountSource.MANUAL) }
            ?: return LevelCapStatus(
                mode, table = table, unavailableReason = "Badge count not read. Set your badges to see the cap."
            )
        return LevelCapStatus(
            mode = mode,
            cap = table.caps[badges.count],
            nextFight = if (badges.count < GymCapTable.BADGES) "Gym ${badges.count + 1}" else "League",
            badges = badges,
            table = table,
            note = table.notes[badges.count]
        )
    }

    /** Living, hatched party members at, over or one level below [cap]. */
    private fun flags(
        party: List<ParsedPokemon>,
        cap: Int,
        fallenKeys: Set<String>,
        nameOf: (ParsedPokemon) -> String
    ): List<LevelCapFlag> = party.mapNotNull { mon ->
        val key = monIdentityKey(mon)
        if (key.isEmpty() || key in fallenKeys || mon.currentHp <= 0) return@mapNotNull null
        val kind = when {
            mon.level > cap -> LevelCapFlagKind.OVER
            mon.level == cap -> LevelCapFlagKind.AT_CAP
            mon.level == cap - 1 -> LevelCapFlagKind.APPROACHING
            else -> return@mapNotNull null
        }
        LevelCapFlag(nameOf(mon), mon.level, kind)
    }
}
