package com.dualdex.companion.modern

import com.dualdex.champions.ChampionsBundleRequest

enum class ModernPlatform(val displayName: String) {
    NINTENDO_3DS("Nintendo 3DS"),
    NINTENDO_SWITCH("Nintendo Switch")
}

/** What a companion session can know about the running game. */
enum class ModernSupportLevel(val userDescription: String) {
    /** The only level offered here: nothing is read from a console, emulator or game process. */
    LEVEL_1_MANUAL_IMPORT("Manual entry and team import. DualDex does not read this game's memory.")
}

enum class ModernStatSystem { EV_IV, CHAMPIONS_STAT_POINTS }

enum class BattleGimmick { MEGA_EVOLUTION, PRIMAL_REVERSION, Z_MOVE, DYNAMAX, TERASTALLIZATION }

data class ModernConsoleGame(
    val id: String,
    val displayName: String,
    val platform: ModernPlatform,
    val calculatorAsset: String,
    /** The `gen` of a `gen69_calc_bundle.js` request; null when the bundle does not take one. */
    val calculatorGeneration: Int?,
    val statSystem: ModernStatSystem,
    val gimmicks: Set<BattleGimmick>,
    /** Binary export [CleanRoomPkBinaryParser] can read; null means Pokepaste / manual entry only. */
    val pkFormat: PkFormat?,
    /** Shown to the user next to the import options. Always set when [pkFormat] is. */
    val limitation: String? = null
) {
    val supportLevel: ModernSupportLevel get() = ModernSupportLevel.LEVEL_1_MANUAL_IMPORT
}

/** The 3DS and Switch games with a Level 1 companion. */
object ModernConsoleCatalog {
    const val GEN69_ASSET_NAME = "gen69_calc_bundle.js"

    val games: List<ModernConsoleGame> = listOf(
        gen69("xy", "Pokémon X / Y", ModernPlatform.NINTENDO_3DS, 6, PkFormat.PK6, BattleGimmick.MEGA_EVOLUTION),
        gen69(
            "oras", "Pokémon Omega Ruby / Alpha Sapphire", ModernPlatform.NINTENDO_3DS, 6, PkFormat.PK6,
            BattleGimmick.MEGA_EVOLUTION, BattleGimmick.PRIMAL_REVERSION
        ),
        gen69(
            "sm", "Pokémon Sun / Moon", ModernPlatform.NINTENDO_3DS, 7, PkFormat.PK7,
            BattleGimmick.MEGA_EVOLUTION, BattleGimmick.PRIMAL_REVERSION, BattleGimmick.Z_MOVE
        ),
        gen69(
            "usum", "Pokémon Ultra Sun / Ultra Moon", ModernPlatform.NINTENDO_3DS, 7, PkFormat.PK7,
            BattleGimmick.MEGA_EVOLUTION, BattleGimmick.PRIMAL_REVERSION, BattleGimmick.Z_MOVE
        ),
        gen69("swsh", "Pokémon Sword / Shield", ModernPlatform.NINTENDO_SWITCH, 8, PkFormat.PK8, BattleGimmick.DYNAMAX),
        gen69("bdsp", "Pokémon Brilliant Diamond / Shining Pearl", ModernPlatform.NINTENDO_SWITCH, 8, null)
            .copy(limitation = "BDSP exports (.pb8) use a different structure and cannot be imported; use a Pokepaste."),
        gen69("sv", "Pokémon Scarlet / Violet", ModernPlatform.NINTENDO_SWITCH, 9, PkFormat.PK9, BattleGimmick.TERASTALLIZATION),
        ModernConsoleGame(
            id = "champions",
            displayName = "Pokémon Champions",
            platform = ModernPlatform.NINTENDO_SWITCH,
            calculatorAsset = ChampionsBundleRequest.ASSET_NAME,
            calculatorGeneration = null,
            statSystem = ModernStatSystem.CHAMPIONS_STAT_POINTS,
            gimmicks = setOf(BattleGimmick.MEGA_EVOLUTION),
            pkFormat = null,
            limitation = "For team preparation and practice. Regulation legality is not checked."
        )
    )

    private fun unconfirmedImport(format: PkFormat) =
        "The .${format.extension} import is experimental: its byte offsets come from public format documentation and " +
            "have only been tested with synthetic files. They still await confirmation against exports from real hardware. " +
            "Check every imported value, or use a Pokepaste."

    fun find(id: String): ModernConsoleGame? = games.firstOrNull { it.id == id }

    private fun gen69(
        id: String,
        displayName: String,
        platform: ModernPlatform,
        generation: Int,
        pkFormat: PkFormat?,
        vararg gimmicks: BattleGimmick
    ) = ModernConsoleGame(id, displayName, platform, GEN69_ASSET_NAME, generation, ModernStatSystem.EV_IV, gimmicks.toSet(), pkFormat, pkFormat?.let(::unconfirmedImport))
}
