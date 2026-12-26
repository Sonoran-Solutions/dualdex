package com.dualdex.romhack

import com.dualdex.community.CommunityManifestV1
import com.dualdex.pokemon.RomIconTableSpec
import com.dualdex.system.SystemId

data class SpeciesOverride(
    val name: String,
    val type1: String,
    val type2: String? = null,
    val hp: Int = 70,
    val atk: Int = 70,
    val def: Int = 70,
    val spa: Int = 70,
    val spd: Int = 70,
    val spe: Int = 70
)

data class RomHackProfile(
    val id: String,
    val name: String,
    val baseGame: String,
    val gameId: Int,
    val developer: String = "",
    val engine: String = "Vanilla",
    val hasEvs: Boolean = true,
    val hasIvs: Boolean = true,
    val hasPhysSpecSplit: Boolean = false,
    val steelResistsGhostDark: Boolean = true,
    val cfruOffsets: Boolean = false,
    val playerPartyOffset: Long = 0L,
    val enemyPartyOffset: Long = 0L,
    val docsUrl: String? = null,
    val headerTitles: List<String> = emptyList(),
    val sha256Hashes: List<String> = emptyList(),
    val customSpecies: Map<Int, SpeciesOverride> = emptyMap(),
    val isVerified: Boolean = false,
    val interactiveControlsVerified: Boolean = false,
    val memoryLayoutVerified: Boolean = false,
    /**
     * True only when this build's **live battle-state** addresses are proven for the retail image:
     * the `gBattleMons` base that everything battle-derived is read through, and the companion
     * `gBattlersCount` / `gBattleTypeFlags` / `gBattleOutcome` globals.
     *
     * This is deliberately separate from [memoryLayoutVerified], which covers the whole profile.
     * Repairing a profile's SHA-256 values makes `RuntimeRomTrust.exactRuntimeVerified` true, and
     * that flag is the universal live-memory gate — so a corrected hash can silently promote reads
     * whose absolute addresses were never proven for the retail build. The party group and the
     * location fields are proven structurally (their offsets are declared relative to a
     * `SaveBlock1` whose base is derived from `gPlayerParty`, and the pinned builds reproduce the
     * declared addresses exactly); the battle globals are linker-ordered EWRAM placements inside a
     * section that also holds asset arrays, so only the retail image can prove them.
     *
     * Defaults to false: a new profile may not read battle state until someone proves its
     * addresses. Proving the `gBattleMons` base is necessary but not sufficient — for vanilla it is
     * also the legacy presence heuristic that would run, and the enemy-party path additionally needs
     * the authoritative lifecycle gate this group of offsets carries, which no vanilla layout
     * declares. See `docs/VANILLA_CALCULATOR_EVIDENCE.md` §7.3-§7.4 and
     * `tools/calc-goldens/audit_vanilla_layout.py --firered-rom/--emerald-rom`.
     */
    val battleStateReadVerified: Boolean = false,
    val battleUiVerified: Boolean = false,
    val commandCursorVerified: Boolean = false,
    /** Read-only observation of `gMoveSelectionCursor` (`BattleInteractionCapabilities.readMoveCursor`). */
    val moveCursorVerified: Boolean = false,
    val partyCursorVerified: Boolean = false,
    /** Interactive touch-to-select-move input injection (`BattleInteractionPolicy.isInteractiveVerified` / `selectMove`); never set for read-only profiles. */
    val moveSelectionVerified: Boolean = false,
    val partySwitchVerified: Boolean = false,
    val partyActionMenuVerified: Boolean = false,
    val gameDataPackId: String? = null,
    /**
     * Optional party mini-icon tables by lowercase ROM SHA-256; each key must be one of
     * [sha256Hashes]. Addresses belong to one exact build, so they are never shared between hashes.
     * Omitted means procedural Poké Balls. Resolved by `RuntimeIconTables`.
     */
    val iconTables: Map<String, RomIconTableSpec> = emptyMap(),
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    /** Target console. Dual-mode Game Boy cartridges may use either the GB or GBC extension. */
    val system: SystemId = SystemId.GBA,
    /** Nintendo DS cartridge game codes (header offset 0x0C) this game ships under; NDS profiles only. */
    val gameCodes: List<String> = emptyList(),
    /** The user-imported manifest this profile came from; null for every bundled profile. */
    val communityManifest: CommunityManifestV1? = null
) {
    /**
     * True for user-imported metadata. [RuntimeRomTrust] and [RomCompatibility] refuse live memory
     * for such a profile whatever its other flags say.
     */
    val isCommunityManifest: Boolean
        get() = communityManifest != null

    fun isSupportedVanillaGen3(): Boolean =
        isVerified && memoryLayoutVerified && engine.equals("Vanilla", ignoreCase = true) && !hasPhysSpecSplit && customSpecies.isEmpty() && gameId in 1..5

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1

        val DEFAULT_FIRERED = RomHackProfile(
            id = "vanilla_firered",
            name = "Pokemon FireRed",
            baseGame = "FireRed",
            gameId = 2,
            hasEvs = true,
            hasIvs = true,
            hasPhysSpecSplit = false,
            steelResistsGhostDark = true,
            isVerified = true,
            memoryLayoutVerified = true,
            battleUiVerified = false,
            interactiveControlsVerified = false,
            gameDataPackId = "gen3_vanilla"
        )

        /**
         * Explicit placeholder for a ROM DualDex cannot identify.
         *
         * This is NOT a supported profile: it claims no game ([gameId] 0 == native GAME_UNKNOWN),
         * asserts no layout or hash, and carries no hack-specific species. It exists only so
         * presentation code keeps a non-null identity instead of silently defaulting an unknown
         * ROM to FireRed. The manual calculator falls back to the conservative Gen 3 data pack.
         */
        val UNSUPPORTED = RomHackProfile(
            id = "unsupported_rom",
            name = "Unsupported ROM",
            baseGame = "Unknown",
            gameId = 0,
            developer = "",
            engine = "Unknown",
            hasEvs = true,
            hasIvs = true,
            hasPhysSpecSplit = false,
            steelResistsGhostDark = true,
            cfruOffsets = false,
            playerPartyOffset = 0L,
            enemyPartyOffset = 0L,
            headerTitles = emptyList(),
            sha256Hashes = emptyList(),
            customSpecies = emptyMap(),
            isVerified = false,
            memoryLayoutVerified = false,
            battleUiVerified = false,
            interactiveControlsVerified = false,
            gameDataPackId = "gen3_vanilla"
        )

        /** True when this profile is the explicit "not identified" placeholder. */
        fun isUnsupportedPlaceholder(profile: RomHackProfile): Boolean = profile.id == UNSUPPORTED.id
    }
}
