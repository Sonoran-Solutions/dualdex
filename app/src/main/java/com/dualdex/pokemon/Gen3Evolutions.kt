package com.dualdex.pokemon

import com.dualdex.pokemon.EvolutionCondition.AttackVsDefense
import com.dualdex.pokemon.EvolutionCondition.Circumstance
import com.dualdex.pokemon.EvolutionCondition.HoldsItem
import com.dualdex.pokemon.EvolutionCondition.MinFriendship
import com.dualdex.pokemon.EvolutionCondition.UpperPidMod10

/**
 * Retail Gen III evolution table, keyed by ROM internal species ID (Hoenn rows start at 277).
 *
 * Transcribed from `gEvolutionTable` in pret/pokeemerald `d2e25d26edb99e4341377c8c42af1c41e452a635`
 * (`src/data/pokemon/evolution.h`), which is identical in pret/pokefirered. Item IDs are the retail
 * Gen III item IDs. The games differ only in code, not data: FireRed/LeafGreen have no clock, so rules marked
 * `requiresClock` never fire there, and stop evolutions past #151 until the National Dex is obtained, which
 * the notes call out.
 */
internal object Gen3Evolutions {
    private const val FRIENDSHIP_THRESHOLD = 220
    private const val FRLG_NATIONAL_DEX = "FireRed/LeafGreen: needs the National Dex"
    private val DAY = Circumstance("between 12:00 and 23:59", routine = true)
    private val NIGHT = Circumstance("between 0:00 and 11:59", routine = true)

    fun get(romSpeciesId: Int): List<EvolutionRule> = rules[romSpeciesId].orEmpty()

    private fun level(level: Int, target: Int, vararg conditions: EvolutionCondition, note: String? = null) =
        EvolutionRule(EvolutionMethod.LEVEL_UP, target, level = level, conditions = conditions.toList(), note = note)

    private fun friendship(target: Int, vararg conditions: EvolutionCondition, note: String? = null) =
        level(0, target, MinFriendship(FRIENDSHIP_THRESHOLD), *conditions, note = note)

    private fun timedFriendship(target: Int, time: EvolutionCondition) =
        friendship(target, time).copy(requiresClock = true)

    private fun beauty(value: Int, target: Int) = level(0, target, Circumstance("with Beauty $value or more"))

    private fun item(itemId: Int, target: Int, note: String? = null) =
        EvolutionRule(EvolutionMethod.USE_ITEM, target, itemId = itemId, note = note)

    private fun trade(target: Int, vararg conditions: EvolutionCondition, note: String? = null) =
        EvolutionRule(EvolutionMethod.TRADE, target, conditions = conditions.toList(), note = note)

    private fun shed(target: Int) = EvolutionRule(
        EvolutionMethod.OTHER, target,
        conditions = listOf(Circumstance("when Nincada evolves with an empty party slot"))
    )

    private val rules: Map<Int, List<EvolutionRule>> = mapOf(
        1 to listOf(level(16, 2)), // Bulbasaur
        2 to listOf(level(32, 3)), // Ivysaur
        4 to listOf(level(16, 5)), // Charmander
        5 to listOf(level(36, 6)), // Charmeleon
        7 to listOf(level(16, 8)), // Squirtle
        8 to listOf(level(36, 9)), // Wartortle
        10 to listOf(level(7, 11)), // Caterpie
        11 to listOf(level(10, 12)), // Metapod
        13 to listOf(level(7, 14)), // Weedle
        14 to listOf(level(10, 15)), // Kakuna
        16 to listOf(level(18, 17)), // Pidgey
        17 to listOf(level(36, 18)), // Pidgeotto
        19 to listOf(level(20, 20)), // Rattata
        21 to listOf(level(20, 22)), // Spearow
        23 to listOf(level(22, 24)), // Ekans
        25 to listOf(item(96, 26)), // Pikachu
        27 to listOf(level(22, 28)), // Sandshrew
        29 to listOf(level(16, 30)), // Nidoran F
        30 to listOf(item(94, 31)), // Nidorina
        32 to listOf(level(16, 33)), // Nidoran M
        33 to listOf(item(94, 34)), // Nidorino
        35 to listOf(item(94, 36)), // Clefairy
        37 to listOf(item(95, 38)), // Vulpix
        39 to listOf(item(94, 40)), // Jigglypuff
        41 to listOf(level(22, 42)), // Zubat
        42 to listOf(friendship(169, note = FRLG_NATIONAL_DEX)), // Golbat
        43 to listOf(level(21, 44)), // Oddish
        44 to listOf(item(98, 45), item(93, 182, note = FRLG_NATIONAL_DEX)), // Gloom
        46 to listOf(level(24, 47)), // Paras
        48 to listOf(level(31, 49)), // Venonat
        50 to listOf(level(26, 51)), // Diglett
        52 to listOf(level(28, 53)), // Meowth
        54 to listOf(level(33, 55)), // Psyduck
        56 to listOf(level(28, 57)), // Mankey
        58 to listOf(item(95, 59)), // Growlithe
        60 to listOf(level(25, 61)), // Poliwag
        61 to listOf(item(97, 62), trade(186, HoldsItem(187), note = FRLG_NATIONAL_DEX)), // Poliwhirl
        63 to listOf(level(16, 64)), // Abra
        64 to listOf(trade(65)), // Kadabra
        66 to listOf(level(28, 67)), // Machop
        67 to listOf(trade(68)), // Machoke
        69 to listOf(level(21, 70)), // Bellsprout
        70 to listOf(item(98, 71)), // Weepinbell
        72 to listOf(level(30, 73)), // Tentacool
        74 to listOf(level(25, 75)), // Geodude
        75 to listOf(trade(76)), // Graveler
        77 to listOf(level(40, 78)), // Ponyta
        79 to listOf(level(37, 80), trade(199, HoldsItem(187), note = FRLG_NATIONAL_DEX)), // Slowpoke
        81 to listOf(level(30, 82)), // Magnemite
        84 to listOf(level(31, 85)), // Doduo
        86 to listOf(level(34, 87)), // Seel
        88 to listOf(level(38, 89)), // Grimer
        90 to listOf(item(97, 91)), // Shellder
        92 to listOf(level(25, 93)), // Gastly
        93 to listOf(trade(94)), // Haunter
        95 to listOf(trade(208, HoldsItem(199), note = FRLG_NATIONAL_DEX)), // Onix
        96 to listOf(level(26, 97)), // Drowzee
        98 to listOf(level(28, 99)), // Krabby
        100 to listOf(level(30, 101)), // Voltorb
        102 to listOf(item(98, 103)), // Exeggcute
        104 to listOf(level(28, 105)), // Cubone
        109 to listOf(level(35, 110)), // Koffing
        111 to listOf(level(42, 112)), // Rhyhorn
        113 to listOf(friendship(242, note = FRLG_NATIONAL_DEX)), // Chansey
        116 to listOf(level(32, 117)), // Horsea
        117 to listOf(trade(230, HoldsItem(201), note = FRLG_NATIONAL_DEX)), // Seadra
        118 to listOf(level(33, 119)), // Goldeen
        120 to listOf(item(97, 121)), // Staryu
        123 to listOf(trade(212, HoldsItem(199), note = FRLG_NATIONAL_DEX)), // Scyther
        129 to listOf(level(20, 130)), // Magikarp
        133 to listOf(item(96, 135), item(97, 134), item(95, 136), timedFriendship(196, DAY), timedFriendship(197, NIGHT)), // Eevee
        137 to listOf(trade(233, HoldsItem(218), note = FRLG_NATIONAL_DEX)), // Porygon
        138 to listOf(level(40, 139)), // Omanyte
        140 to listOf(level(40, 141)), // Kabuto
        147 to listOf(level(30, 148)), // Dratini
        148 to listOf(level(55, 149)), // Dragonair
        152 to listOf(level(16, 153)), // Chikorita
        153 to listOf(level(32, 154)), // Bayleef
        155 to listOf(level(14, 156)), // Cyndaquil
        156 to listOf(level(36, 157)), // Quilava
        158 to listOf(level(18, 159)), // Totodile
        159 to listOf(level(30, 160)), // Croconaw
        161 to listOf(level(15, 162)), // Sentret
        163 to listOf(level(20, 164)), // Hoothoot
        165 to listOf(level(18, 166)), // Ledyba
        167 to listOf(level(22, 168)), // Spinarak
        170 to listOf(level(27, 171)), // Chinchou
        172 to listOf(friendship(25)), // Pichu
        173 to listOf(friendship(35)), // Cleffa
        174 to listOf(friendship(39)), // Igglybuff
        175 to listOf(friendship(176)), // Togepi
        177 to listOf(level(25, 178)), // Natu
        179 to listOf(level(15, 180)), // Mareep
        180 to listOf(level(30, 181)), // Flaaffy
        183 to listOf(level(18, 184)), // Marill
        187 to listOf(level(18, 188)), // Hoppip
        188 to listOf(level(27, 189)), // Skiploom
        191 to listOf(item(93, 192)), // Sunkern
        194 to listOf(level(20, 195)), // Wooper
        204 to listOf(level(31, 205)), // Pineco
        209 to listOf(level(23, 210)), // Snubbull
        216 to listOf(level(30, 217)), // Teddiursa
        218 to listOf(level(38, 219)), // Slugma
        220 to listOf(level(33, 221)), // Swinub
        223 to listOf(level(25, 224)), // Remoraid
        228 to listOf(level(24, 229)), // Houndour
        231 to listOf(level(25, 232)), // Phanpy
        236 to listOf(level(20, 107, AttackVsDefense(-1)), level(20, 106, AttackVsDefense(1)), level(20, 237, AttackVsDefense(0))), // Tyrogue
        238 to listOf(level(30, 124)), // Smoochum
        239 to listOf(level(30, 125)), // Elekid
        240 to listOf(level(30, 126)), // Magby
        246 to listOf(level(30, 247)), // Larvitar
        247 to listOf(level(55, 248)), // Pupitar
        277 to listOf(level(16, 278)), // Treecko
        278 to listOf(level(36, 279)), // Grovyle
        280 to listOf(level(16, 281)), // Torchic
        281 to listOf(level(36, 282)), // Combusken
        283 to listOf(level(16, 284)), // Mudkip
        284 to listOf(level(36, 285)), // Marshtomp
        286 to listOf(level(18, 287)), // Poochyena
        288 to listOf(level(20, 289)), // Zigzagoon
        290 to listOf(level(7, 291, UpperPidMod10(0, 4)), level(7, 293, UpperPidMod10(5, 9))), // Wurmple
        291 to listOf(level(10, 292)), // Silcoon
        293 to listOf(level(10, 294)), // Cascoon
        295 to listOf(level(14, 296)), // Lotad
        296 to listOf(item(97, 297)), // Lombre
        298 to listOf(level(14, 299)), // Seedot
        299 to listOf(item(98, 300)), // Nuzleaf
        301 to listOf(level(20, 302), shed(303)), // Nincada
        304 to listOf(level(22, 305)), // Taillow
        306 to listOf(level(23, 307)), // Shroomish
        309 to listOf(level(25, 310)), // Wingull
        311 to listOf(level(22, 312)), // Surskit
        313 to listOf(level(40, 314)), // Wailmer
        315 to listOf(item(94, 316)), // Skitty
        318 to listOf(level(36, 319)), // Baltoy
        323 to listOf(level(30, 324)), // Barboach
        326 to listOf(level(30, 327)), // Corphish
        328 to listOf(beauty(170, 329)), // Feebas
        330 to listOf(level(30, 331)), // Carvanha
        332 to listOf(level(35, 333)), // Trapinch
        333 to listOf(level(45, 334)), // Vibrava
        335 to listOf(level(24, 336)), // Makuhita
        337 to listOf(level(26, 338)), // Electrike
        339 to listOf(level(33, 340)), // Numel
        341 to listOf(level(32, 342)), // Spheal
        342 to listOf(level(44, 343)), // Sealeo
        344 to listOf(level(32, 345)), // Cacnea
        346 to listOf(level(42, 347)), // Snorunt
        350 to listOf(friendship(183)), // Azurill
        351 to listOf(level(32, 352)), // Spoink
        356 to listOf(level(37, 357)), // Meditite
        358 to listOf(level(35, 359)), // Swablu
        360 to listOf(level(15, 202)), // Wynaut
        361 to listOf(level(37, 362)), // Duskull
        364 to listOf(level(18, 365)), // Slakoth
        365 to listOf(level(36, 366)), // Vigoroth
        367 to listOf(level(26, 368)), // Gulpin
        370 to listOf(level(20, 371)), // Whismur
        371 to listOf(level(40, 372)), // Loudred
        373 to listOf(trade(374, HoldsItem(192)), trade(375, HoldsItem(193))), // Clamperl
        377 to listOf(level(37, 378)), // Shuppet
        382 to listOf(level(32, 383)), // Aron
        383 to listOf(level(42, 384)), // Lairon
        388 to listOf(level(40, 389)), // Lileep
        390 to listOf(level(40, 391)), // Anorith
        392 to listOf(level(20, 393)), // Ralts
        393 to listOf(level(30, 394)), // Kirlia
        395 to listOf(level(30, 396)), // Bagon
        396 to listOf(level(50, 397)), // Shelgon
        398 to listOf(level(20, 399)), // Beldum
        399 to listOf(level(45, 400)), // Metang
    )
}
