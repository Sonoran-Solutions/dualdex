package com.dualdex.pokemon

/**
 * Reviewed exact-SHA-256 runtime table configurations for the Wave 2 `pokeemerald-expansion`
 * ROM hack pack:
 * - Pokemon Emerald Imperium v1.3.1 (`RHHEXP v1.10.0`, 260-byte `SpeciesInfo`)
 * - Pokemon Emerald Seaglass v3.0 (`RHHEXP v1.9.2`, 208-byte `SpeciesInfo`, 502 enabled species)
 * - Pokemon Lazarus v2.0 (`RHHEXP v1.9.4`, 212-byte `SpeciesInfo`, 667 enabled species)
 *
 * Every address, stride, count, and type-chart layout is pinned from the sanitized Phase 0B
 * evidence bundles under `tools/rom-evidence/evidence/` and keyed strictly by exact ROM SHA-256
 * so runtime hydration never activates from header or filename heuristics.
 */
object ReviewedExpansionConfigs {
    const val EMERALD_IMPERIUM_ID = "emerald_imperium"
    const val EMERALD_IMPERIUM_SHA256 =
        "79bfd6266f7980452c864a20ffe47783b8bb91ec9957174ed416b77d3facb3a0"

    const val EMERALD_SEAGLASS_ID = "emerald_seaglass"
    const val EMERALD_SEAGLASS_SHA256 =
        "6098296dca53655bb51493658d74ba206abe6bacbbe60db8d4f497367926809f"

    const val POKEMON_LAZARUS_ID = "pokemon_lazarus"
    const val POKEMON_LAZARUS_SHA256 =
        "d756b2783dede0bb2c534d1f07713bef733cf53500388e3912f14220a7e16e97"

    private const val EXPANSION_SPECIES_INLINE_NAME_OFFSET = 0x2C
    private const val EXPANSION_SPECIES_INLINE_NAME_MAX_LEN = 13
    private const val EXPANSION_TYPE_CHART_DIM = 21

    private val COMMON_MOVE_ANCHORS: Map<Int, Int> = mapOf(
        33 to 40,   // Tackle
        53 to 90,   // Flamethrower
        85 to 90,   // Thunderbolt
        89 to 100   // Earthquake
    )

    fun emeraldImperiumConfig(): RuntimeRomTableConfig = RuntimeRomTableConfig(
        tables = RuntimeRomTableSpec(
            id = "emerald_imperium_1_3_1",
            species = SpeciesTableSpec(
                baseStatsAddress = 0x08D5D9D8L,
                baseStatsStride = 260,
                count = 1536,
                inlineNameOffset = EXPANSION_SPECIES_INLINE_NAME_OFFSET,
                inlineNameMaxLength = EXPANSION_SPECIES_INLINE_NAME_MAX_LEN,
                inlineNameIsPointer = false,
                baseStatsVerified = true
            ),
            moves = MoveTableSpec(
                movesAddress = 0x08704A74L,
                movesStride = 52,
                count = 851,
                categoryRule = MoveCategoryRule.PACKED_BITFIELD,
                inlineNameOffset = 0,
                inlineNameIsPointer = true,
                packedCombatWordOffset = 0x0A,
                packedAccuracyWordOffset = 0x0C,
                ppOffset = 0x0E,
                accuracyPpVerified = true
            ),
            typeMapping = RuntimeRomTableReader.EXPANSION_TYPE_MAP,
            sanity = SanityProbeSpec(
                minSpeciesCount = 1000,
                maxSpeciesCount = 2048,
                minMoveCount = 700,
                maxMoveCount = 1500,
                minNonZeroStatSpeciesRatio = 0.5,
                minValidDecodedNameRatio = 0.8,
                expectedMoveAnchors = COMMON_MOVE_ANCHORS,
                expectedSpeciesAnchors = mapOf(
                    1 to (PokemonType.GRASS to PokemonType.POISON),
                    25 to (PokemonType.ELECTRIC to null),
                    255 to (PokemonType.FIRE to null)
                )
            ),
            layoutVersion = TableLayoutVersion.EXPANSION_V1_9_BITFIELD,
            layoutRevisionId = "EXPANSION_V1_9_BITFIELD",
            items = ItemTableSpec(
                itemsAddress = 0x086C7A64L,
                itemsStride = 80,
                count = 1002,
                nameOffset = 0x14,
                nameMaxLength = 20,
                nameIsPointer = false,
                descPtrOffset = 0x0C
            )
        ),
        generation = 9,
        hasFairyType = true,
        hasPhysicalSpecialSplit = true,
        steelResistsGhostDark = false,
        typeChart = RuntimeTypeChartSpec(
            address = 0x084EA6DCL,
            count = EXPANSION_TYPE_CHART_DIM,
            encoding = RuntimeTypeChartEncoding.EXPANSION_UQ4_12_U32_MATRIX
        ),
        hasStellarType = true
    )

    fun emeraldSeaglassConfig(): RuntimeRomTableConfig = RuntimeRomTableConfig(
        tables = RuntimeRomTableSpec(
            id = "emerald_seaglass_3_0",
            species = SpeciesTableSpec(
                baseStatsAddress = 0x088F0780L,
                baseStatsStride = 208,
                count = 1489,
                inlineNameOffset = EXPANSION_SPECIES_INLINE_NAME_OFFSET,
                inlineNameMaxLength = EXPANSION_SPECIES_INLINE_NAME_MAX_LEN,
                inlineNameIsPointer = false,
                baseStatsVerified = true
            ),
            moves = MoveTableSpec(
                movesAddress = 0x086D29E0L,
                movesStride = 56,
                count = 848,
                categoryRule = MoveCategoryRule.PACKED_BITFIELD,
                inlineNameOffset = 0,
                inlineNameIsPointer = true,
                packedCombatWordOffset = 0x0A,
                packedAccuracyWordOffset = 0x0C,
                ppOffset = 0x0E,
                accuracyPpVerified = true
            ),
            typeMapping = RuntimeRomTableReader.EXPANSION_TYPE_MAP,
            sanity = SanityProbeSpec(
                minSpeciesCount = 1000,
                maxSpeciesCount = 2048,
                minMoveCount = 700,
                maxMoveCount = 1500,
                // Families 479..1023 are disabled via config/species_enabled.h (502/1488 active).
                minNonZeroStatSpeciesRatio = 0.25,
                minValidDecodedNameRatio = 0.8,
                expectedMoveAnchors = COMMON_MOVE_ANCHORS,
                expectedSpeciesAnchors = mapOf(
                    1 to (PokemonType.GRASS to PokemonType.POISON),
                    25 to (PokemonType.ELECTRIC to null),
                    255 to (PokemonType.FIRE to null)
                )
            ),
            layoutVersion = TableLayoutVersion.EXPANSION_V1_9_BITFIELD,
            layoutRevisionId = "EXPANSION_V1_9_BITFIELD",
            items = ItemTableSpec(
                itemsAddress = 0x0867E768L,
                itemsStride = 84,
                count = 828,
                nameOffset = 0x14,
                nameMaxLength = 20,
                nameIsPointer = false,
                descPtrOffset = 0x0C
            )
        ),
        generation = 9,
        hasFairyType = true,
        hasPhysicalSpecialSplit = true,
        steelResistsGhostDark = false,
        typeChart = RuntimeTypeChartSpec(
            address = 0x084C2E0CL,
            count = EXPANSION_TYPE_CHART_DIM,
            encoding = RuntimeTypeChartEncoding.EXPANSION_UQ4_12_U32_MATRIX
        ),
        hasStellarType = true
    )

    fun pokemonLazarusConfig(): RuntimeRomTableConfig = RuntimeRomTableConfig(
        tables = RuntimeRomTableSpec(
            id = "pokemon_lazarus_2_0",
            species = SpeciesTableSpec(
                baseStatsAddress = 0x08C7A338L,
                baseStatsStride = 212,
                count = 1561,
                inlineNameOffset = EXPANSION_SPECIES_INLINE_NAME_OFFSET,
                inlineNameMaxLength = EXPANSION_SPECIES_INLINE_NAME_MAX_LEN,
                inlineNameIsPointer = false,
                baseStatsVerified = true
            ),
            moves = MoveTableSpec(
                movesAddress = 0x088CFAC8L,
                movesStride = 52,
                count = 850,
                categoryRule = MoveCategoryRule.PACKED_BITFIELD,
                inlineNameOffset = 0,
                inlineNameIsPointer = true,
                packedCombatWordOffset = 0x0A,
                packedAccuracyWordOffset = 0x0C,
                ppOffset = 0x0E,
                accuracyPpVerified = true
            ),
            typeMapping = RuntimeRomTableReader.EXPANSION_TYPE_MAP,
            sanity = SanityProbeSpec(
                minSpeciesCount = 1000,
                maxSpeciesCount = 2048,
                minMoveCount = 700,
                maxMoveCount = 1500,
                // Kanto starters (1..9) and several other families are disabled (667/1560 active).
                minNonZeroStatSpeciesRatio = 0.35,
                minValidDecodedNameRatio = 0.8,
                expectedMoveAnchors = COMMON_MOVE_ANCHORS,
                expectedSpeciesAnchors = mapOf(
                    25 to (PokemonType.ELECTRIC to null),
                    255 to (PokemonType.FIRE to null)
                )
            ),
            layoutVersion = TableLayoutVersion.EXPANSION_V1_9_BITFIELD,
            layoutRevisionId = "EXPANSION_V1_9_BITFIELD",
            items = ItemTableSpec(
                itemsAddress = 0x08868548L,
                itemsStride = 80,
                count = 867,
                nameOffset = 0x14,
                nameMaxLength = 20,
                nameIsPointer = false,
                descPtrOffset = 0x0C
            )
        ),
        generation = 9,
        hasFairyType = true,
        hasPhysicalSpecialSplit = true,
        steelResistsGhostDark = false,
        typeChart = RuntimeTypeChartSpec(
            address = 0x08571B78L,
            count = EXPANSION_TYPE_CHART_DIM,
            encoding = RuntimeTypeChartEncoding.EXPANSION_UQ4_12_U32_MATRIX
        ),
        hasStellarType = true
    )

    val entries: List<ReviewedRomConfigs.Entry> = listOf(
        ReviewedRomConfigs.Entry(
            id = EMERALD_IMPERIUM_ID,
            sha256 = EMERALD_IMPERIUM_SHA256,
            configProvider = ::emeraldImperiumConfig
        ),
        ReviewedRomConfigs.Entry(
            id = EMERALD_SEAGLASS_ID,
            sha256 = EMERALD_SEAGLASS_SHA256,
            configProvider = ::emeraldSeaglassConfig
        ),
        ReviewedRomConfigs.Entry(
            id = POKEMON_LAZARUS_ID,
            sha256 = POKEMON_LAZARUS_SHA256,
            configProvider = ::pokemonLazarusConfig
        )
    )
}
