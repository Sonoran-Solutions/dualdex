package com.dualdex.pokemon

/**
 * Reviewed exact-SHA-256 runtime table configurations for Wave 2 Vanilla & In-Place Gen III games.
 *
 * Pinned ROM table addresses and counts come from Phase 0B extraction evidence
 * (`tools/rom-evidence/evidence/`):
 * - LeafGreen V1.1 (`vanilla-leafgreen-v11.json`)
 * - Emerald Legacy 1.1.4 (`emerald-legacy-1_1_4.json`)
 * - Emerald Kaizo (`emerald-kaizo.json`)
 * - Ruby V1.1 (`vanilla-ruby-v11.json`)
 * - Sapphire Rev 2 (`vanilla-sapphire-rev2.json`)
 */
object ReviewedVanillaInPlaceConfigs {

    const val LEAFGREEN_V11_SHA256 = "2f978f635b9593f6ca26ec42481c53a6b39f6cddd894ad5c062c1419fac58825"
    const val EMERALD_LEGACY_114_SHA256 = "9ca1c7be17fa26a52f4a8f24517e21438684b49a916d1f85ad8c8cd955520f68"
    const val EMERALD_KAIZO_SHA256 = "ceb218cf629343dff7fc284f8c2de246fbc7f3e817a24f8b096b8d7102cbac4b"
    const val RUBY_V11_SHA256 = "0d80909998a901c7edef5942068585bc855a85aec7e083aa6aeff84a5b2f8ec0"
    const val SAPPHIRE_REV2_SHA256 = "02ca41513580a8b780989dee428df747b52a0b1a55bec617886b4059eb1152fb"

    private fun buildGen3VanillaInPlaceConfig(
        id: String,
        baseStatsAddress: Long,
        speciesNamesAddress: Long,
        movesAddress: Long,
        moveNamesAddress: Long,
        itemsAddress: Long,
        itemsCount: Int,
        typeEffectivenessAddress: Long
    ): RuntimeRomTableConfig = RuntimeRomTableConfig(
        tables = RuntimeRomTableSpec(
            id = id,
            species = SpeciesTableSpec(
                baseStatsAddress = baseStatsAddress,
                baseStatsStride = 28,
                count = 412,
                namesAddress = speciesNamesAddress,
                namesStride = 11
            ),
            moves = MoveTableSpec(
                movesAddress = movesAddress,
                movesStride = 12,
                count = 355,
                ppOffset = 4,
                categoryRule = MoveCategoryRule.BY_TYPE_GEN3,
                namesAddress = moveNamesAddress,
                namesStride = 13
            ),
            typeMapping = RuntimeRomTableReader.GEN3_TYPE_MAP,
            sanity = SanityProbeSpec(
                minSpeciesCount = 16,
                maxSpeciesCount = 412,
                minMoveCount = 16,
                maxMoveCount = 355,
                minNonZeroStatSpeciesRatio = 0.5,
                minValidDecodedNameRatio = 0.8
            ),
            layoutVersion = TableLayoutVersion.GEN3_VANILLA_BYTE,
            items = ItemTableSpec(
                itemsAddress = itemsAddress,
                itemsStride = 44,
                count = itemsCount,
                nameOffset = 0,
                nameMaxLength = 14,
                nameIsPointer = false,
                descPtrOffset = 20
            )
        ),
        generation = 3,
        hasFairyType = false,
        hasPhysicalSpecialSplit = false,
        steelResistsGhostDark = true,
        typeChart = RuntimeTypeChartSpec(
            address = typeEffectivenessAddress,
            count = 112,
            encoding = RuntimeTypeChartEncoding.GEN3_TRIPLES
        )
    )

    fun leafGreenV11Config(): RuntimeRomTableConfig = buildGen3VanillaInPlaceConfig(
        id = "vanilla_leafgreen",
        baseStatsAddress = 0x082547D0L,
        speciesNamesAddress = 0x08245F2CL,
        movesAddress = 0x08250C50L,
        moveNamesAddress = 0x082470E0L,
        itemsAddress = 0x083DAED4L,
        itemsCount = 375,
        typeEffectivenessAddress = 0x0824F09CL
    )

    fun emeraldLegacy114Config(): RuntimeRomTableConfig = buildGen3VanillaInPlaceConfig(
        id = "emerald_legacy",
        baseStatsAddress = 0x08348AF4L,
        speciesNamesAddress = 0x08340B58L,
        movesAddress = 0x08344EA0L,
        moveNamesAddress = 0x08341D2DL,
        itemsAddress = 0x085B6210L,
        itemsCount = 377,
        typeEffectivenessAddress = 0x083432B0L
    )

    fun emeraldKaizoConfig(): RuntimeRomTableConfig = buildGen3VanillaInPlaceConfig(
        id = "emerald_kaizo",
        baseStatsAddress = 0x083203CCL,
        speciesNamesAddress = 0x083185C8L,
        movesAddress = 0x0831C898L,
        moveNamesAddress = 0x0831977CL,
        itemsAddress = 0x085839A0L,
        itemsCount = 377,
        typeEffectivenessAddress = 0x0831ACE8L
    )

    fun rubyV11Config(): RuntimeRomTableConfig = buildGen3VanillaInPlaceConfig(
        id = "vanilla_ruby",
        baseStatsAddress = 0x081FEC30L,
        speciesNamesAddress = 0x081F7184L,
        movesAddress = 0x081FB144L,
        moveNamesAddress = 0x081F8338L,
        itemsAddress = 0x083C5580L,
        itemsCount = 349,
        typeEffectivenessAddress = 0x081F9738L
    )

    fun sapphireRev2Config(): RuntimeRomTableConfig = buildGen3VanillaInPlaceConfig(
        id = "vanilla_sapphire",
        baseStatsAddress = 0x081FEBC0L,
        speciesNamesAddress = 0x081F7114L,
        movesAddress = 0x081FB0D4L,
        moveNamesAddress = 0x081F82C8L,
        itemsAddress = 0x083C55DCL,
        itemsCount = 349,
        typeEffectivenessAddress = 0x081F96C8L
    )

    val entries: List<ReviewedRomConfigs.Entry> = listOf(
        ReviewedRomConfigs.Entry(
            id = "vanilla_leafgreen",
            sha256 = LEAFGREEN_V11_SHA256,
            configProvider = ::leafGreenV11Config
        ),
        ReviewedRomConfigs.Entry(
            id = "emerald_legacy",
            sha256 = EMERALD_LEGACY_114_SHA256,
            configProvider = ::emeraldLegacy114Config
        ),
        ReviewedRomConfigs.Entry(
            id = "emerald_kaizo",
            sha256 = EMERALD_KAIZO_SHA256,
            configProvider = ::emeraldKaizoConfig
        ),
        ReviewedRomConfigs.Entry(
            id = "vanilla_ruby",
            sha256 = RUBY_V11_SHA256,
            configProvider = ::rubyV11Config
        ),
        ReviewedRomConfigs.Entry(
            id = "vanilla_sapphire",
            sha256 = SAPPHIRE_REV2_SHA256,
            configProvider = ::sapphireRev2Config
        )
    )
}
