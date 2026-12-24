package com.dualdex.sprites

import com.dualdex.pokemon.RomIconTableSpec
import com.dualdex.pokemon.VanillaMonIconSpec
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust

/**
 * Decides whether, and from which tables, party icons may be extracted from the running ROM.
 *
 * Addresses are facts from the `symbols` branches of the public pret decompilations, whose builds
 * are byte-identical to the retail ROMs named by [RetailBuild.sha1]:
 * pokefirered `3b401eaf`, pokeemerald `989ff638`, pokeruby `78b19905`. Every build lists
 * `gMonIconTable` (440 pointers), `gMonIconPaletteIndices` (440 bytes) and `gMonIconPaletteTable`
 * (6 `SpritePalette`s) back to back, so one address fixes all three.
 */
object RuntimeIconTables {
    private const val RETAIL_ICON_COUNT = 440
    private const val SPECIES_UNOWN_B = 413

    /**
     * [sha256] is null for retail revisions no DualDex profile pins yet. Such a build is never
     * matched: its icons stay procedural until its exact SHA-256 is reviewed and added.
     */
    data class RetailBuild(val name: String, val iconTable: Long, val sha1: String, val sha256: String?) {
        val spec: VanillaMonIconSpec
            get() = VanillaMonIconSpec(
                iconPtrTableGba = iconTable,
                paletteIndexTableGba = iconTable + RETAIL_ICON_COUNT * 4L,
                paletteTableGba = iconTable + RETAIL_ICON_COUNT * 5L,
                speciesCount = RETAIL_ICON_COUNT,
                unownFormBaseId = SPECIES_UNOWN_B
            )
    }

    val RETAIL_BUILDS: List<RetailBuild> = listOf(
        RetailBuild(
            "FireRed v1.0", 0x083D37A0L, "41cb23d8dccc8ebd7c649cd8fbb58eeace6e2fdc",
            "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac"
        ),
        RetailBuild(
            "FireRed v1.1", 0x083D3810L, "dd5945db9b930750cb39d00c84da8571feebf417",
            "729041b940afe031302d630fdbe57c0c145f3f7b6d9b8eca5e98678d0ca4d059"
        ),
        RetailBuild("LeafGreen v1.0", 0x083D35DCL, "574fa542ffebb14be69902d1d36f1ec0a4afd71e", null),
        RetailBuild(
            "LeafGreen v1.1", 0x083D364CL, "7862c67bdecbe21d1d69ce082ce34327e1c6ed5e",
            "2f978f635b9593f6ca26ec42481c53a6b39f6cddd894ad5c062c1419fac58825"
        ),
        RetailBuild(
            "Emerald", 0x0857BCA8L, "f3ae088181bf583e55daf962a92bb46f4f1d07b7",
            "a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af"
        ),
        RetailBuild("Ruby v1.0", 0x083BBD20L, "f28b6ffc97847e94a6c21a63cacf633ee5c8df1e", null),
        RetailBuild(
            "Ruby v1.1", 0x083BBD3CL, "610b96a9c9a7d03d2bafb655e7560ccff1a6d894",
            "0d80909998a901c7edef5942068585bc855a85aec7e083aa6aeff84a5b2f8ec0"
        ),
        RetailBuild("Ruby v1.2", 0x083BBD3CL, "5b64eacf892920518db4ec664e62a086dd5f5bc8", null),
        RetailBuild("Sapphire v1.0", 0x083BBD78L, "3ccbbd45f8553c36463f13b938e833f652b793e4", null),
        RetailBuild("Sapphire v1.1", 0x083BBD98L, "4722efb8cd45772ca32555b98fd3b9719f8e60a9", null),
        RetailBuild(
            "Sapphire v1.2", 0x083BBD98L, "89b45fb172e6b55d51fc0e61989775187f6fe63c",
            "02ca41513580a8b780989dee428df747b52a0b1a55bec617886b4059eb1152fb"
        )
    )

    /**
     * The icon tables of the running ROM, or null (procedural Poké Ball) unless [trust] proves the
     * exact build and that same SHA-256 has a table: one declared by [profile], or a retail one.
     */
    fun resolve(profile: RomHackProfile, trust: RuntimeRomTrust): RomIconTableSpec? {
        if (!trust.exactRuntimeVerified) return null
        val sha256 = trust.activeRomSha256?.lowercase() ?: return null
        return profile.iconTables[sha256] ?: RETAIL_BUILDS.firstOrNull { it.sha256 == sha256 }?.spec
    }
}
