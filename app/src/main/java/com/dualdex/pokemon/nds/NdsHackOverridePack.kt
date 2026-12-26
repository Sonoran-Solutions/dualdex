package com.dualdex.pokemon.nds

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveCategory.PHYSICAL
import com.dualdex.pokemon.MoveCategory.SPECIAL
import com.dualdex.pokemon.MoveCategory.STATUS
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.PokemonType.BUG
import com.dualdex.pokemon.PokemonType.DARK
import com.dualdex.pokemon.PokemonType.DRAGON
import com.dualdex.pokemon.PokemonType.ELECTRIC
import com.dualdex.pokemon.PokemonType.FAIRY
import com.dualdex.pokemon.PokemonType.FIGHTING
import com.dualdex.pokemon.PokemonType.FIRE
import com.dualdex.pokemon.PokemonType.FLYING
import com.dualdex.pokemon.PokemonType.GHOST
import com.dualdex.pokemon.PokemonType.GRASS
import com.dualdex.pokemon.PokemonType.GROUND
import com.dualdex.pokemon.PokemonType.ICE
import com.dualdex.pokemon.PokemonType.NORMAL
import com.dualdex.pokemon.PokemonType.POISON
import com.dualdex.pokemon.PokemonType.PSYCHIC
import com.dualdex.pokemon.PokemonType.ROCK
import com.dualdex.pokemon.PokemonType.STEEL
import com.dualdex.pokemon.PokemonType.WATER

/** Where the values of an [NdsHackOverridePack] come from. */
enum class NdsOverrideProvenance {
    /** Facts taken from public documentation of the hack. No ROM table was read. */
    DOCUMENTED_HACK_REFERENCE
}

data class NdsBaseStats(val hp: Int, val atk: Int, val def: Int, val spa: Int, val spd: Int, val spe: Int) {
    val total: Int get() = hp + atk + def + spa + spd + spe
}

/** What a hack is documented to change about a species. A null field is not documented as changed. */
data class NdsSpeciesOverride(
    val speciesId: Int,
    /** One or two types. */
    val types: List<PokemonType>? = null,
    val baseStats: NdsBaseStats? = null,
    val note: String? = null
)

/**
 * What a hack is documented to do with a move slot. [moveId] is the original game's ID; when [replaces]
 * is set, the slot now holds a different move called [name].
 */
data class NdsMoveOverride(
    val moveId: Int,
    val name: String,
    /** Null when the documentation does not state it. */
    val type: PokemonType?,
    val category: MoveCategory,
    val power: Int,
    /** The original move that is no longer available. */
    val replaces: String? = null
)

/**
 * A reference of what one DS hack is documented to change, for showing next to the original game's data.
 *
 * Every pack is an estimate. The values were compiled from public documentation and never compared with
 * a ROM, they cover only part of each hack, and a hack's versions differ. The calculator does not apply
 * them. Anything that shows a value from here must show [estimateDisclaimer] too.
 */
class NdsHackOverridePack internal constructor(
    val rules: NdsHackRules,
    val hackName: String,
    val mechanicsNotes: List<String>,
    species: List<NdsSpeciesOverride> = emptyList(),
    moves: List<NdsMoveOverride> = emptyList(),
    evolutions: List<NdsEvolution> = emptyList()
) {
    val profileId: String get() = rules.profileId
    val generation: Int get() = rules.generation
    val hasFairyType: Boolean get() = rules.hasFairyType
    val isEstimate: Boolean get() = true
    val provenance: NdsOverrideProvenance get() = NdsOverrideProvenance.DOCUMENTED_HACK_REFERENCE

    val estimateDisclaimer: String =
        "Estimate: $hackName values come from public documentation, not from your ROM. " +
            "They are incomplete and may differ by version, so check them in the game."

    private val retail: NdsDataPack = if (generation == 4) Gen4DataPack else Gen5DataPack

    val speciesOverrides: Map<Int, NdsSpeciesOverride> = species.associateBy { it.speciesId }
    val moveOverrides: Map<Int, NdsMoveOverride> = moves.associateBy { it.moveId }
    val evolutionChanges: Map<Int, List<NdsEvolution>> = evolutions.groupBy { it.fromId }

    /**
     * The documented change to [speciesId], or null. In a hack with the Fairy type, a species that became
     * part Fairy in Gen 6 gets that typing unless the hack documents another one.
     */
    fun speciesOverride(speciesId: Int): NdsSpeciesOverride? {
        speciesOverrides[speciesId]?.let { return it }
        if (!hasFairyType || retail.getSpecies(speciesId) == null) return null
        return NdsDrayanoOverrides.fairyTyping(speciesId)
            ?.let { NdsSpeciesOverride(speciesId, types = it, note = "Main-series Fairy typing") }
    }

    fun moveOverride(moveId: Int): NdsMoveOverride? = moveOverrides[moveId]

    /**
     * The documented new ways for [speciesId] to evolve; empty when none is documented. A species can have
     * several, such as Eevee, or several ways to reach the same evolution. An evolution that is not listed
     * should still work as in the original game.
     */
    fun evolutionChange(speciesId: Int): List<NdsEvolution> = evolutionChanges[speciesId].orEmpty()

    /** The rules worth knowing, one per line, ending with [estimateDisclaimer]. */
    fun mechanicsSummary(): String = (mechanicsNotes + estimateDisclaimer).joinToString("\n")
}

/**
 * The tables behind [NdsDrayanoOverrides.overridePackFor]. Sources are listed in
 * docs/NDS_COMPANION_DATA_PACKS.md.
 */
internal object NdsHackOverrideTables {
    private fun species(
        id: Int, hp: Int, atk: Int, def: Int, spa: Int, spd: Int, spe: Int,
        type1: PokemonType? = null, type2: PokemonType? = null, note: String? = null
    ) = NdsSpeciesOverride(
        id, type1?.let { listOfNotNull(it, type2) }, NdsBaseStats(hp, atk, def, spa, spd, spe), note
    )

    private fun move(id: Int, name: String, type: PokemonType?, category: MoveCategory, power: Int) =
        NdsMoveOverride(id, name, type, category, power)

    private fun replaced(
        id: Int, old: String, new: String, type: PokemonType, category: MoveCategory, power: Int
    ) = NdsMoveOverride(id, new, type, category, power, replaces = old)

    /** The held item of a trade evolution, used from the bag instead. The same in every hack that has it. */
    private val tradeItemsUsedDirectly = listOf(
        byItem(61, 186, "King's Rock"), // Poliwhirl -> Politoed
        byItem(79, 199, "King's Rock"), // Slowpoke -> Slowking
        byItem(95, 208, "Metal Coat"), // Onix -> Steelix
        byItem(112, 464, "Protector"), // Rhydon -> Rhyperior
        byItem(117, 230, "Dragon Scale"), // Seadra -> Kingdra
        byItem(123, 212, "Metal Coat"), // Scyther -> Scizor
        byItem(125, 466, "Electirizer"), // Electabuzz -> Electivire
        byItem(126, 467, "Magmarizer"), // Magmar -> Magmortar
        byItem(137, 233, "Up-Grade"), // Porygon -> Porygon2
        byItem(233, 474, "Dubious Disc"), // Porygon2 -> Porygon-Z
        byItem(356, 477, "Reaper Cloth"), // Dusclops -> Dusknoir
        byItem(366, 367, "Deep Sea Tooth"), // Clamperl -> Huntail
        byItem(366, 368, "Deep Sea Scale") // Clamperl -> Gorebyss
    )

    /** Eevee and Feebas, the same in Renegade Platinum and Redux. */
    private val sharedStoneEvolutions = listOf(
        byItem(133, 196, "Sun Stone"), // Eevee -> Espeon
        byItem(133, 197, "Moon Stone"), // Eevee -> Umbreon
        byItem(133, 470, "Leaf Stone"), // Eevee -> Leafeon
        byItem(133, 471, "Ice Stone"), // Eevee -> Glaceon
        byItem(349, 350, "Prism Scale") // Feebas -> Milotic
    )

    // --- Renegade Platinum -----------------------------------------------------------------------

    /** Types and base stats of the Complete version. The Classic version keeps the original ones. */
    private val renegadeSpecies = listOf(
        species(6, 78, 84, 78, 110, 85, 100, FIRE, DRAGON), // Charizard
        species(38, 73, 67, 75, 81, 100, 109, FIRE, FAIRY), // Ninetales
        species(55, 80, 82, 78, 95, 80, 85, WATER, PSYCHIC), // Golduck
        species(83, 55, 110, 60, 55, 60, 110, FIGHTING, FLYING), // Farfetchd
        species(154, 80, 82, 100, 93, 100, 80, GRASS, FAIRY), // Meganium
        species(160, 85, 110, 100, 79, 83, 78, WATER, DARK), // Feraligatr
        species(164, 100, 40, 40, 106, 116, 60, PSYCHIC, FLYING), // Noctowl
        species(181, 90, 75, 85, 115, 90, 55, ELECTRIC, DRAGON), // Ampharos
        species(200, 60, 60, 60, 85, 85, 85, GHOST, FAIRY), // Misdreavus
        species(254, 70, 90, 65, 110, 80, 120, GRASS, DRAGON), // Sceptile
        species(284, 70, 50, 50, 110, 100, 100, BUG, WATER), // Masquerain
        species(313, 65, 33, 75, 107, 85, 100, BUG, ELECTRIC), // Volbeat
        NdsSpeciesOverride(314, types = listOf(BUG, FAIRY)), // Illumise: its documented stats do not add up
        species(328, 55, 100, 45, 45, 45, 10, BUG, GROUND), // Trapinch
        species(329, 60, 80, 55, 90, 55, 70, BUG, DRAGON), // Vibrava
        species(330, 90, 110, 85, 130, 85, 100, BUG, DRAGON), // Flygon
        species(333, 45, 60, 60, 60, 75, 50, FAIRY, FLYING), // Swablu
        species(334, 75, 90, 90, 90, 105, 80, DRAGON, FAIRY), // Altaria
        species(336, 75, 115, 60, 80, 60, 75, POISON, DARK), // Seviper
        species(350, 95, 60, 79, 100, 125, 81, WATER, FAIRY), // Milotic
        species(362, 80, 110, 110, 60, 60, 80, ICE, ROCK), // Glalie
        species(370, 50, 30, 75, 95, 75, 125, WATER, FAIRY), // Luvdisc
        species(405, 80, 120, 79, 95, 79, 70, ELECTRIC, DARK), // Luxray
        species(428, 65, 106, 84, 44, 96, 105, NORMAL, FIGHTING), // Lopunny
        species(429, 60, 60, 60, 105, 105, 105, GHOST, FAIRY), // Mismagius
        species(466, 75, 123, 67, 95, 85, 95, ELECTRIC, FIGHTING), // Electivire
        species(480, 75, 75, 130, 75, 130, 95, PSYCHIC, FAIRY), // Uxie
        species(481, 80, 105, 105, 105, 105, 80, PSYCHIC, FAIRY), // Mesprit
        species(482, 75, 125, 70, 125, 70, 115, PSYCHIC, FAIRY) // Azelf
    )

    private val renegadeMoves = listOf(
        move(15, "Cut", GRASS, PHYSICAL, 60),
        move(19, "Fly", FLYING, PHYSICAL, 100),
        move(61, "Bubble Beam", WATER, SPECIAL, 75),
        move(62, "Aurora Beam", ICE, SPECIAL, 75),
        move(70, "Strength", NORMAL, PHYSICAL, 100),
        move(124, "Sludge", POISON, SPECIAL, 75),
        move(172, "Flame Wheel", FIRE, PHYSICAL, 75),
        move(249, "Rock Smash", FIGHTING, PHYSICAL, 60),
        move(299, "Blaze Kick", FIRE, PHYSICAL, 90),
        move(302, "Needle Arm", GRASS, PHYSICAL, 90),
        move(305, "Poison Fang", POISON, PHYSICAL, 65),
        move(325, "Shadow Punch", GHOST, PHYSICAL, 80),
        move(342, "Poison Tail", POISON, PHYSICAL, 90),
        move(421, "Shadow Claw", GHOST, PHYSICAL, 80),
        move(431, "Rock Climb", ROCK, PHYSICAL, 80),
        move(440, "Cross Poison", POISON, PHYSICAL, 90),
        move(448, "Chatter", FLYING, SPECIAL, 90),
        replaced(32, "Horn Drill", "Drill Run", GROUND, PHYSICAL, 80),
        replaced(66, "Submission", "Play Rough", FAIRY, PHYSICAL, 90),
        replaced(132, "Constrict", "Icicle Crash", ICE, PHYSICAL, 85),
        replaced(140, "Barrage", "Draining Kiss", FAIRY, SPECIAL, 75),
        replaced(239, "Twister", "Hurricane", FLYING, SPECIAL, 110),
        replaced(295, "Luster Purge", "Dazzling Gleam", FAIRY, SPECIAL, 80),
        replaced(296, "Mist Ball", "Disarming Voice", FAIRY, SPECIAL, 50),
        replaced(328, "Sand Tomb", "Bulldoze", GROUND, PHYSICAL, 60),
        replaced(344, "Volt Tackle", "Wild Charge", ELECTRIC, PHYSICAL, 100),
        replaced(362, "Brine", "Scald", WATER, SPECIAL, 80),
        replaced(461, "Lunar Dance", "Moonblast", FAIRY, SPECIAL, 95)
    )

    private val renegadeEvolutions = tradeItemsUsedDirectly + sharedStoneEvolutions + listOf(
        byLevel(64, 65, 36), // Kadabra -> Alakazam
        byLevel(67, 68, 36), // Machoke -> Machamp
        byLevel(75, 76, 36), // Graveler -> Golem
        byLevel(93, 94, 36), // Haunter -> Gengar
        byFriendship(406, 315), // Budew -> Roselia
        byFriendship(433, 358), // Chingling -> Chimecho
        byFriendship(447, 448), // Riolu -> Lucario
        byLevel(77, 78, 35), // Ponyta -> Rapidash
        byLevel(79, 80, 33), // Slowpoke -> Slowbro
        byLevel(88, 89, 35), // Grimer -> Muk
        byLevel(111, 112, 36), // Rhyhorn -> Rhydon
        byLevel(138, 139, 30), // Omanyte -> Omastar
        byLevel(140, 141, 30), // Kabuto -> Kabutops
        byLevel(218, 219, 32), // Slugma -> Magcargo
        byLevel(304, 305, 24), byLevel(305, 306, 40), // Aron line
        byLevel(307, 308, 33), // Meditite -> Medicham
        byLevel(320, 321, 36), // Wailmer -> Wailord
        byLevel(328, 329, 30), // Trapinch -> Vibrava
        byLevel(343, 344, 32), // Baltoy -> Claydol
        byLevel(345, 346, 30), // Lileep -> Cradily
        byLevel(347, 348, 30), // Anorith -> Armaldo
        byLevel(353, 354, 32), // Shuppet -> Banette
        byLevel(355, 356, 32), // Duskull -> Dusclops
        byLevel(361, 362, 32), // Snorunt -> Glalie
        byLevel(363, 364, 24), byLevel(364, 365, 40), // Spheal line
        byLevel(431, 432, 32), // Glameow -> Purugly
        byLevel(434, 435, 32), // Stunky -> Skuntank
        byLevel(451, 452, 30), // Skorupi -> Drapion
        byLevel(453, 454, 33) // Croagunk -> Toxicroak
    )

    private val renegadePlatinum = NdsHackOverridePack(
        NdsDrayanoOverrides.RENEGADE_PLATINUM,
        "Renegade Platinum",
        listOf(
            "The Fairy type exists and takes the place of the ??? type. Gen 4 damage rules otherwise apply.",
            "Base stats and types follow Gen 7. The Complete version adds the custom types and stats listed " +
                "here; the Classic version leaves them out.",
            "Many move values follow later games, such as 90 power for Flamethrower and Surf.",
            "Nothing needs a trade: four species evolve at level 36, and trade items work like stones."
        ),
        renegadeSpecies, renegadeMoves, renegadeEvolutions
    )

    // --- Sacred Gold / Storm Silver ----------------------------------------------------------------

    private val sacredGoldSpecies = listOf(
        // New types
        species(49, 70, 65, 60, 115, 75, 90, BUG, PSYCHIC), // Venomoth
        species(83, 55, 110, 55, 60, 65, 105, FIGHTING, FLYING), // Farfetch'd
        species(284, 70, 60, 62, 100, 102, 90, BUG, WATER), // Masquerain
        species(313, 80, 30, 60, 100, 90, 90, BUG, ELECTRIC), // Volbeat
        species(314, 80, 30, 60, 90, 100, 90, BUG, ELECTRIC), // Illumise
        species(362, 80, 100, 120, 80, 60, 60, ICE, ROCK), // Glalie
        NdsSpeciesOverride(404, types = listOf(ELECTRIC, DARK)), // Luxio
        species(405, 80, 120, 79, 95, 79, 82, ELECTRIC, DARK), // Luxray
        species(455, 74, 120, 72, 90, 72, 86, GRASS, DARK), // Carnivine
        NdsSpeciesOverride(466, types = listOf(ELECTRIC, FIGHTING)), // Electivire
        // Early routes: base stats only
        species(12, 60, 45, 50, 100, 100, 80), // Butterfree
        species(15, 65, 100, 40, 45, 90, 95), // Beedrill
        species(18, 103, 91, 75, 70, 70, 91), // Pidgeot
        species(20, 65, 91, 60, 50, 70, 107), // Raticate
        species(22, 65, 95, 65, 61, 61, 105), // Fearow
        species(162, 85, 86, 64, 45, 55, 108), // Furret
        species(166, 55, 95, 50, 35, 110, 85), // Ledian
        species(168, 70, 90, 70, 60, 60, 80), // Ariados
        species(192, 75, 75, 90, 125, 95, 30), // Sunflora
        // Starters: abilities only
        NdsSpeciesOverride(154, note = "Can have Natural Cure"), // Meganium
        NdsSpeciesOverride(160, note = "Can have Intimidate") // Feraligatr
    )

    private val sacredGoldMoves = listOf(
        move(15, "Cut", null, PHYSICAL, 60),
        move(70, "Strength", null, PHYSICAL, 60),
        move(249, "Rock Smash", null, PHYSICAL, 60)
    )

    private val sacredGoldEvolutions = tradeItemsUsedDirectly + listOf(
        byItem(64, 65, "Covenant Orb"), // Kadabra -> Alakazam
        byItem(67, 68, "Covenant Orb"), // Machoke -> Machamp
        byItem(75, 76, "Covenant Orb"), // Graveler -> Golem
        byItem(93, 94, "Covenant Orb"), // Haunter -> Gengar
        byItem(82, 462, "Voltaic Ore"), // Magneton -> Magnezone
        byItem(299, 476, "Voltaic Ore"), // Nosepass -> Probopass
        byItem(133, 196, "Aubade Orb"), // Eevee -> Espeon
        byItem(133, 197, "Serenade Orb"), // Eevee -> Umbreon
        byItem(133, 470, "Woodland Ore"), // Eevee -> Leafeon
        byItem(133, 471, "Chilled Ore") // Eevee -> Glaceon
    )

    private val sacredGoldStormSilver = NdsHackOverridePack(
        NdsDrayanoOverrides.SACRED_GOLD_STORM_SILVER,
        "Sacred Gold / Storm Silver",
        listOf(
            "There is no Fairy type. The Gen 4 type chart and damage rules apply.",
            "Cut, Strength and Rock Smash are reworked to 60 power, and some moves use Black and White values.",
            "Nothing needs a trade: a Covenant Orb evolves the four plain trade species, and trade items work " +
                "like stones.",
            "About a hundred species have changed base stats; only a selection is listed here."
        ),
        sacredGoldSpecies, sacredGoldMoves, sacredGoldEvolutions
    )

    // --- Blaze Black 2 / Volt White 2 Redux ---------------------------------------------------------

    /** Types and base stats of the Complete version. The Classic version keeps the original ones. */
    private val reduxSpecies = listOf(
        species(5, 58, 64, 58, 80, 65, 80, FIRE, DRAGON), // Charmeleon
        species(6, 75, 101, 75, 109, 75, 100, FIRE, DRAGON), // Charizard
        species(21, 50, 60, 40, 31, 31, 70, FLYING), // Spearow
        species(22, 85, 95, 80, 61, 64, 100, FLYING), // Fearow
        species(38, 73, 67, 75, 81, 100, 109, FIRE, FAIRY), // Ninetales
        species(55, 80, 82, 78, 95, 80, 85, WATER, PSYCHIC), // Golduck
        species(78, 65, 100, 70, 80, 80, 105, FIRE, FAIRY), // Rapidash
        species(83, 55, 110, 65, 75, 65, 100, FIGHTING, FLYING), // Farfetchd
        species(90, 30, 65, 100, 45, 25, 40, WATER, ICE), // Shellder
        species(154, 80, 82, 100, 93, 100, 80, GRASS, FAIRY), // Meganium
        species(164, 100, 40, 40, 106, 116, 60, PSYCHIC, FLYING), // Noctowl
        species(181, 95, 80, 90, 115, 90, 55, ELECTRIC, DRAGON), // Ampharos
        species(200, 60, 60, 60, 85, 85, 85, GHOST, FAIRY), // Misdreavus
        species(209, 60, 80, 50, 40, 40, 30, FIGHTING, FAIRY), // Snubbull
        species(210, 90, 120, 75, 60, 60, 45, FIGHTING, FAIRY), // Granbull
        species(216, 60, 80, 50, 50, 50, 40, NORMAL, GROUND), // Teddiursa
        species(217, 90, 130, 75, 75, 75, 55, NORMAL, GROUND), // Ursaring
        species(254, 70, 105, 67, 85, 88, 120, GRASS, DRAGON), // Sceptile
        species(284, 70, 60, 55, 100, 100, 100, BUG, WATER), // Masquerain
        species(313, 65, 33, 65, 107, 85, 100, BUG, ELECTRIC), // Volbeat
        species(314, 70, 33, 85, 87, 95, 100, BUG, FAIRY), // Illumise
        species(328, 55, 100, 45, 45, 45, 10, BUG, GROUND), // Trapinch
        species(329, 60, 80, 70, 90, 70, 80, BUG, DRAGON), // Vibrava
        species(330, 90, 110, 85, 130, 85, 100, BUG, DRAGON), // Flygon
        species(333, 65, 50, 60, 50, 75, 50, FAIRY, FLYING), // Swablu
        species(334, 95, 80, 90, 70, 105, 80, DRAGON, FAIRY), // Altaria
        species(354, 64, 125, 65, 93, 63, 65, GHOST, NORMAL), // Banette
        species(362, 80, 110, 110, 60, 60, 80, ICE, ROCK), // Glalie
        species(370, 53, 30, 65, 90, 65, 117, WATER, FAIRY), // Luvdisc
        species(405, 80, 120, 79, 95, 79, 70, ELECTRIC, DARK), // Luxray
        species(428, 65, 96, 84, 54, 96, 105, NORMAL, FIGHTING), // Lopunny
        species(429, 60, 64, 66, 105, 105, 95, GHOST, FAIRY), // Mismagius
        species(466, 75, 123, 67, 95, 85, 95, ELECTRIC, FIGHTING), // Electivire
        species(476, 70, 50, 135, 90, 140, 40, ROCK, ELECTRIC), // Probopass
        species(480, 75, 75, 130, 75, 130, 95, PSYCHIC, FAIRY), // Uxie
        species(481, 80, 105, 105, 105, 105, 80, PSYCHIC, FAIRY), // Mesprit
        species(482, 75, 125, 70, 125, 70, 115, PSYCHIC, FAIRY), // Azelf
        species(496, 60, 60, 75, 60, 75, 83, GRASS, DRAGON), // Servine
        species(497, 80, 75, 95, 77, 95, 113, GRASS, DRAGON), // Serperior
        species(499, 90, 93, 55, 70, 55, 55, FIRE, GROUND), // Pignite
        species(500, 115, 125, 80, 70, 80, 65, FIRE, GROUND), // Emboar
        species(502, 75, 75, 60, 83, 60, 60, WATER, FIGHTING), // Dewott
        species(503, 95, 100, 85, 110, 75, 70, WATER, FIGHTING), // Samurott
        species(517, 76, 25, 45, 67, 55, 24, PSYCHIC, FAIRY), // Munna
        species(518, 116, 55, 85, 107, 95, 29, PSYCHIC, FAIRY), // Musharna
        species(531, 103, 60, 86, 60, 86, 50, NORMAL, FAIRY), // Audino
        species(574, 45, 30, 50, 55, 65, 45, PSYCHIC, DARK), // Gothita
        species(575, 60, 45, 70, 75, 85, 55, PSYCHIC, DARK), // Gothorita
        species(576, 70, 55, 95, 95, 110, 65, PSYCHIC, DARK), // Gothitelle
        species(584, 71, 95, 85, 110, 95, 79, ICE, FAIRY), // Vanilluxe
        species(614, 105, 130, 80, 70, 80, 55, ICE, FIGHTING) // Beartic
    )

    private val reduxMoves = listOf(
        move(15, "Cut", GRASS, PHYSICAL, 50),
        move(19, "Fly", FLYING, PHYSICAL, 80),
        move(70, "Strength", NORMAL, PHYSICAL, 85),
        move(172, "Flame Wheel", FIRE, PHYSICAL, 75),
        move(204, "Charm", FAIRY, STATUS, 0),
        move(236, "Moonlight", FAIRY, STATUS, 0),
        move(249, "Rock Smash", FIGHTING, PHYSICAL, 55),
        move(291, "Dive", WATER, PHYSICAL, 100),
        move(337, "Dragon Claw", DRAGON, PHYSICAL, 85),
        move(343, "Covet", FAIRY, PHYSICAL, 60),
        move(396, "Aura Sphere", FIGHTING, SPECIAL, 90),
        move(401, "Aqua Tail", WATER, PHYSICAL, 100),
        move(412, "Energy Ball", GRASS, SPECIAL, 90),
        move(430, "Flash Cannon", STEEL, SPECIAL, 90),
        move(431, "Rock Climb", ROCK, PHYSICAL, 80),
        move(440, "Cross Poison", POISON, PHYSICAL, 90),
        replaced(66, "Submission", "Play Rough", FAIRY, PHYSICAL, 90),
        replaced(186, "Sweet Kiss", "Draining Kiss", FAIRY, SPECIAL, 70),
        replaced(295, "Luster Purge", "Dazzling Gleam", FAIRY, SPECIAL, 80),
        replaced(296, "Mist Ball", "Moonblast", FAIRY, SPECIAL, 95),
        replaced(496, "Round", "Disarming Voice", FAIRY, SPECIAL, 40)
    )

    private val reduxEvolutions = tradeItemsUsedDirectly + sharedStoneEvolutions + listOf(
        byItem(64, 65, "Link Cable"), // Kadabra -> Alakazam
        byItem(67, 68, "Link Cable"), // Machoke -> Machamp
        byItem(75, 76, "Link Cable"), // Graveler -> Golem
        byItem(93, 94, "Link Cable"), // Haunter -> Gengar
        byItem(525, 526, "Link Cable"), // Boldore -> Gigalith
        byItem(533, 534, "Link Cable"), // Gurdurr -> Conkeldurr
        byItem(588, 589, "Metal Coat"), // Karrablast -> Escavalier
        NdsEvolution(588, 589, NdsEvolutionTrigger.LEVEL_WITH_PARTY_MEMBER, "Shelmet in the party"),
        byItem(616, 617, "Reaper Cloth"), // Shelmet -> Accelgor
        NdsEvolution(616, 617, NdsEvolutionTrigger.LEVEL_WITH_PARTY_MEMBER, "Karrablast in the party"),
        byItem(207, 472, "Razor Fang"), // Gligar -> Gliscor
        byItem(215, 461, "Razor Claw"), // Sneasel -> Weavile
        byItem(361, 362, "Ice Stone"), // Snorunt -> Glalie
        byFriendship(406, 315), // Budew -> Roselia
        NdsEvolution(433, 358, NdsEvolutionTrigger.LEVEL_KNOWING_MOVE, "Heal Bell"), // Chingling -> Chimecho
        NdsEvolution(447, 448, NdsEvolutionTrigger.LEVEL_KNOWING_MOVE, "Aura Sphere"), // Riolu -> Lucario
        byLevel(183, 184, 21), // Marill -> Azumarill
        byLevel(328, 329, 30), byLevel(329, 330, 55), // Trapinch line
        byLevel(527, 528, 25), // Woobat -> Swoobat
        byLevel(540, 541, 21), // Sewaddle -> Swadloon
        byLevel(543, 544, 20), // Venipede -> Whirlipede
        byLevel(551, 552, 27), // Sandile -> Krokorok
        byLevel(559, 560, 30), // Scraggy -> Scrafty
        byLevel(574, 575, 30), // Gothita -> Gothorita
        byLevel(577, 578, 30), // Solosis -> Duosion
        byLevel(582, 583, 29), // Vanillite -> Vanillish
        byLevel(595, 596, 39), // Joltik -> Galvantula
        byLevel(599, 600, 30), // Klink -> Klang
        byLevel(602, 603, 30), // Tynamo -> Eelektrik
        byLevel(605, 606, 37), // Elgyem -> Beheeyem
        byLevel(607, 608, 27), // Litwick -> Lampent
        byLevel(622, 623, 40), // Golett -> Golurk
        byLevel(624, 625, 40), // Pawniard -> Bisharp
        byLevel(627, 628, 40), // Rufflet -> Braviary
        byLevel(629, 630, 40), // Vullaby -> Mandibuzz
        byLevel(633, 634, 38), byLevel(634, 635, 58) // Deino line
    )

    private val redux = NdsHackOverridePack(
        NdsDrayanoOverrides.BLAZE_BLACK2_VOLT_WHITE2_REDUX,
        "Blaze Black 2 / Volt White 2 Redux",
        listOf(
            "The Fairy type exists. Gen 5 damage rules otherwise apply.",
            "Base stats and abilities follow Gen 8. The Complete version adds the custom types and stats listed " +
                "here; the Classic version leaves them out.",
            "Challenge Mode gives important trainers their own teams at higher levels, with full teams of six " +
                "from the first Gym.",
            "Outside Normal Mode, a trainer's Pokémon can show a level that does not match its real stats. The " +
                "original games have the same fault.",
            "Nothing needs a trade: a Link Cable evolves the plain trade species, and trade items work like stones."
        ),
        reduxSpecies, reduxMoves, reduxEvolutions
    )

    // --- Platinum Kaizo ----------------------------------------------------------------------------

    /** No table: nothing about its species, moves or evolutions is documented well enough to repeat. */
    private val platinumKaizo = NdsHackOverridePack(
        NdsDrayanoOverrides.PLATINUM_KAIZO,
        "Platinum Kaizo",
        listOf(
            "There is no Fairy type. The Gen 4 type chart and damage rules apply.",
            "Battles default to Set mode. Boss teams are far harder than in Platinum, so expect aggressive play.",
            "Gym Leaders and Barry refuse to battle a party that is over their level cap.",
            "Hardcore runs also ban bag items in trainer battles. That is a player rule.",
            "Trainer teams and balance changes are not included. Enter each opponent in the calculator by hand " +
                "from what the game shows."
        )
    )

    val packs: Map<String, NdsHackOverridePack> =
        listOf(renegadePlatinum, sacredGoldStormSilver, redux, platinumKaizo).associateBy { it.profileId }
}
