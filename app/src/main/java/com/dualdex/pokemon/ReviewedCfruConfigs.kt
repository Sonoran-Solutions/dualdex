package com.dualdex.pokemon

/**
 * Reviewed exact-SHA-256 runtime table configurations for Wave 2 CFRU FireRed hacks.
 *
 * Every address, stride, count, and type-chart encoding below is backed by sanitized Phase 0B
 * evidence under `tools/rom-evidence/evidence/`:
 * - `radical-red-4_10.json`
 * - `gs-chronicles-2_7_6.json`
 * - `pokemon-odyssey-4_1.json`
 *
 * Note on items: FireRed/CFRU item description strings in ROM are 1-byte-aligned rather than
 * 4-byte-aligned, so `items` is omitted (`null`) here to avoid failing `RuntimeRomTableReader`'s
 * strict 4-byte-aligned pointer check while keeping species, moves, type charts, and icons active.
 */
object ReviewedCfruConfigs {
    const val RADICAL_RED_4_10_SHA256 =
        "679d112cdfe699c2793d82c7e7999ac9dfca9e222ad5a85d4f8f1e457cd0283f"
    const val GS_CHRONICLES_2_7_6_SHA256 =
        "83de12ab57692aa39d5eff5314d404aed06b466b038ace637a8b84c9c25f1569"
    const val POKEMON_ODYSSEY_4_1_SHA256 =
        "edbfda62690e299ed42c63e22f5849a86372514c69577cde8431ebdef362ecba"

    /**
     * Exact Odyssey v4.1 internal species IDs (`1..411`) carrying custom Type 9 (`Aether`).
     * Used by [com.dualdex.calculator.TierBCalcInputs] to fail closed rather than silently
     * calculating with the standard 18-type CFRU chart.
     */
    val ODYSSEY_AETHER_SPECIES_IDS: Set<Int> = setOf(
        23, 24, 35, 36, 104, 105, 113, 150, 151, 177, 178, 226, 242, 249, 250, 268,
        270, 308, 348, 349, 350, 360, 361, 362, 385, 392, 393, 394, 401, 402, 403, 411
    )

    /**
     * Exact Odyssey v4.1 internal move IDs (`1..482`) carrying custom Type 9 (`Aether`).
     */
    val ODYSSEY_AETHER_MOVE_IDS: Set<Int> = setOf(
        129, 144, 166, 236, 322, 340, 355, 356, 357, 358, 359, 360, 362, 363, 364,
        365, 366, 367, 368, 369, 370, 372, 381, 382, 408, 417, 418, 431, 440, 468
    )

    /**
     * Non-Aether type matchups modified by Odyssey v4.1 (`0x0910c680` triple chart) relative to the
     * standard Gen 6+ CFRU type chart: Poison->Water (2.0x), Psychic->Ice (0.5x), Dark->Ice (0.5x).
     */
    val ODYSSEY_ALTERED_TYPE_MATCHUPS: Set<Pair<PokemonType, PokemonType>> = setOf(
        PokemonType.POISON to PokemonType.WATER,
        PokemonType.PSYCHIC to PokemonType.ICE,
        PokemonType.DARK to PokemonType.ICE
    )

    fun radicalRed410Config(): RuntimeRomTableConfig = RuntimeRomTableConfig(
        tables = RuntimeRomTableSpec(
            id = "radical_red_4_10",
            species = SpeciesTableSpec(
                baseStatsAddress = 0x097B98ECL,
                baseStatsStride = 28,
                count = 1376,
                namesAddress = 0x094042CCL,
                namesStride = 11
            ),
            moves = MoveTableSpec(
                movesAddress = 0x091521D0L,
                movesStride = 12,
                count = 1005,
                ppOffset = 4,
                categoryRule = MoveCategoryRule.BYTE_FIELD,
                splitOffset = 10,
                namesAddress = 0x090F3188L,
                namesStride = 13
            ),
            typeMapping = RuntimeRomTableReader.CFRU_TYPE_MAP,
            layoutVersion = TableLayoutVersion.GEN3_VANILLA_BYTE
        ),
        generation = 8,
        hasFairyType = true,
        hasPhysicalSpecialSplit = true,
        steelResistsGhostDark = false,
        typeChart = RuntimeTypeChartSpec(
            address = 0x09146CE2L,
            count = 24,
            encoding = RuntimeTypeChartEncoding.CFRU_BYTE_MATRIX,
            neutralByte = 0,
            immuneByte = 1
        ),
        // gMonIconTable is verified at 0x097FE6CC (count=1376, stride=4); iconTableSpec stays null
        // until gMonIconPaletteIndices and gMonIconPaletteTable are individually verified.
        iconTableSpec = null
    )

    fun gsChronicles276Config(): RuntimeRomTableConfig = RuntimeRomTableConfig(
        tables = RuntimeRomTableSpec(
            id = "gs_chronicles_2_7_6",
            species = SpeciesTableSpec(
                baseStatsAddress = 0x09798E18L,
                baseStatsStride = 28,
                count = 1313,
                namesAddress = 0x0941995CL,
                namesStride = 11
            ),
            moves = MoveTableSpec(
                movesAddress = 0x09D10BE3L,
                movesStride = 12,
                count = 939,
                ppOffset = 4,
                categoryRule = MoveCategoryRule.BYTE_FIELD,
                splitOffset = 10,
                namesAddress = 0x09CF5268L,
                namesStride = 13
            ),
            typeMapping = RuntimeRomTableReader.CFRU_TYPE_MAP,
            layoutVersion = TableLayoutVersion.GEN3_VANILLA_BYTE
        ),
        generation = 8,
        hasFairyType = true,
        hasPhysicalSpecialSplit = true,
        steelResistsGhostDark = false,
        typeChart = RuntimeTypeChartSpec(
            address = 0x09D0CC32L,
            count = 24,
            encoding = RuntimeTypeChartEncoding.CFRU_BYTE_MATRIX,
            neutralByte = 0,
            immuneByte = 1
        ),
        // gMonIconTable is verified at 0x097DA810 (count=1269, stride=4); iconTableSpec stays null
        // until gMonIconPaletteIndices and gMonIconPaletteTable are individually verified.
        iconTableSpec = null
    )

    fun pokemonOdyssey41Config(): RuntimeRomTableConfig = RuntimeRomTableConfig(
        tables = RuntimeRomTableSpec(
            id = "pokemon_odyssey_4_1",
            species = SpeciesTableSpec(
                baseStatsAddress = 0x08254784L,
                baseStatsStride = 28,
                count = 412,
                namesAddress = 0x08245EE0L,
                namesStride = 11
            ),
            moves = MoveTableSpec(
                movesAddress = 0x09377CC0L,
                movesStride = 12,
                count = 483,
                ppOffset = 4,
                categoryRule = MoveCategoryRule.BYTE_FIELD,
                splitOffset = 10,
                namesAddress = 0x09109B00L,
                namesStride = 13
            ),
            typeMapping = RuntimeRomTableReader.GEN3_TYPE_MAP,
            layoutVersion = TableLayoutVersion.GEN3_VANILLA_BYTE
        ),
        generation = 3,
        hasFairyType = false,
        hasPhysicalSpecialSplit = true,
        steelResistsGhostDark = false,
        // Odyssey's 122-entry triple chart at 0x0910c680 introduces custom Type 9 (Aether) and
        // alters Poison->Water / Psychic->Ice / Dark->Ice. Because PokemonType has no AETHER entry
        // (mapping 0x09 to NORMAL would collide with Normal in the chart), typeChart stays null
        // and TierBCalcInputs fails closed on every Aether species/move and altered matchup.
        typeChart = null,
        // gMonIconTable is verified at 0x083D37A0 (count=440, stride=4); iconTableSpec stays null
        // until gMonIconPaletteIndices and gMonIconPaletteTable are individually verified.
        iconTableSpec = null
    )

    val entries: List<ReviewedRomConfigs.Entry> = listOf(
        ReviewedRomConfigs.Entry(
            id = "radical_red_4_10",
            sha256 = RADICAL_RED_4_10_SHA256,
            configProvider = ::radicalRed410Config
        ),
        ReviewedRomConfigs.Entry(
            id = "gs_chronicles_2_7_6",
            sha256 = GS_CHRONICLES_2_7_6_SHA256,
            configProvider = ::gsChronicles276Config
        ),
        ReviewedRomConfigs.Entry(
            id = "pokemon_odyssey_4_1",
            sha256 = POKEMON_ODYSSEY_4_1_SHA256,
            configProvider = ::pokemonOdyssey41Config
        )
    )
}
