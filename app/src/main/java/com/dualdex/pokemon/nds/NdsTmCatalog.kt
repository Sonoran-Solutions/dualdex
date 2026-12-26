package com.dualdex.pokemon.nds

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType

/** Retail games that share one TM and HM list, locations included. */
enum class NdsMachineSet(val pack: NdsDataPack, val profileIds: Set<String>) {
    DIAMOND_PEARL(Gen4DataPack, setOf("nds_diamond", "nds_pearl")),
    PLATINUM(Gen4DataPack, setOf("nds_platinum")),
    HEARTGOLD_SOULSILVER(Gen4DataPack, setOf("nds_heartgold", "nds_soulsilver")),
    BLACK_WHITE(Gen5DataPack, setOf("nds_black", "nds_white")),
    BLACK2_WHITE2(Gen5DataPack, setOf("nds_black2", "nds_white2"))
}

/** One TM or HM. Type and category come from the generation's own data pack. */
data class NdsMachine(
    /** "TM01" to "TM95" or "HM01" to "HM08". */
    val label: String,
    val moveId: Int,
    val moveName: String,
    val type: PokemonType,
    val category: MoveCategory,
    /** One place to get it, or why it cannot be had. Other sources may exist. */
    val locationHint: String,
    /** HMs never run out; TMs do in Gen 4 but not in Gen 5. */
    val isReusable: Boolean
) {
    val isHm: Boolean get() = label.startsWith("HM")
}

/**
 * TMs and HMs of the retail DS games: Gen 4 has TM01 to TM92 and eight HMs, Gen 5 has TM01 to TM95 and
 * six HMs. HM05 is Defog in Diamond, Pearl and Platinum but Whirlpool in HeartGold and SoulSilver.
 *
 * Written for DualDex from public facts; no ROM was read. Hacks move and replace TMs, so they have no
 * list here.
 */
object NdsTmCatalog {
    private class Row(val moveId: Int, val firstHint: String, val secondHint: String)

    private fun row(moveId: Int, firstHint: String, secondHint: String) = Row(moveId, firstHint, secondHint)

    /** Move ID, then where Platinum (see [diamondPearlHint]) and HeartGold / SoulSilver keep it. */
    private val gen4Tms: List<Row> = listOf(
        row(264, "Oreburgh Gate", "Cianwood Gym prize"), // TM01 Focus Punch
        row(337, "Mt. Coronet", "Route 27"), // TM02 Dragon Claw
        row(352, "Ravaged Path", "Cerulean Gym prize"), // TM03 Water Pulse
        row(347, "Battle Frontier", "Battle Frontier"), // TM04 Calm Mind
        row(46, "Route 213", "Route 32"), // TM05 Roar
        row(92, "Battle Frontier", "Battle Frontier"), // TM06 Toxic
        row(258, "Route 217", "Mahogany Gym prize"), // TM07 Hail
        row(339, "Battle Frontier", "Battle Frontier"), // TM08 Bulk Up
        row(331, "Route 204", "Route 32"), // TM09 Bullet Seed
        row(237, "Veilstone Game Corner", "Lake of Rage"), // TM10 Hidden Power
        row(241, "Route 212", "Goldenrod Radio Tower"), // TM11 Sunny Day
        row(269, "Route 211", "Ilex Forest"), // TM12 Taunt
        row(58, "Route 216", "Goldenrod Game Corner"), // TM13 Ice Beam
        row(59, "Veilstone Department Store", "Goldenrod Department Store"), // TM14 Blizzard
        row(63, "Veilstone Department Store", "Goldenrod Department Store"), // TM15 Hyper Beam
        row(113, "Veilstone Department Store", "Goldenrod Department Store"), // TM16 Light Screen
        row(182, "Veilstone Department Store", "Goldenrod Department Store"), // TM17 Protect
        row(240, "Route 223", "Slowpoke Well"), // TM18 Rain Dance
        row(202, "Route 209", "Celadon Gym prize"), // TM19 Giga Drain
        row(219, "Veilstone Department Store", "Celadon Department Store"), // TM20 Safeguard
        row(218, "Galactic Warehouse in Veilstone", "Celadon Department Store"), // TM21 Frustration
        row(76, "Veilstone Department Store", "Goldenrod Department Store"), // TM22 Solar Beam
        row(231, "Iron Island", "Olivine Gym prize"), // TM23 Iron Tail
        row(85, "Valley Windworks", "Goldenrod Game Corner"), // TM24 Thunderbolt
        row(87, "Veilstone Department Store", "Goldenrod Department Store"), // TM25 Thunder
        row(89, "Wayward Cave", "Victory Road"), // TM26 Earthquake
        row(216, "Lost Tower", "Celadon Department Store"), // TM27 Return
        row(91, "Route 214", "National Park"), // TM28 Dig
        row(94, "Veilstone Game Corner", "Saffron City"), // TM29 Psychic
        row(247, "Route 210", "Ecruteak Gym prize"), // TM30 Shadow Ball
        row(280, "Oreburgh Gate", "Battle Frontier"), // TM31 Brick Break
        row(104, "Veilstone Game Corner", "Celadon Game Corner"), // TM32 Double Team
        row(115, "Veilstone Department Store", "Goldenrod Department Store"), // TM33 Reflect
        row(351, "Route 215", "Vermilion Gym prize"), // TM34 Shock Wave
        row(53, "Fuego Ironworks", "Route 28"), // TM35 Flamethrower
        row(188, "Galactic Warehouse in Veilstone", "Route 43"), // TM36 Sludge Bomb
        row(201, "Route 228", "Route 27"), // TM37 Sandstorm
        row(126, "Lake Verity", "Goldenrod Department Store"), // TM38 Fire Blast
        row(317, "Ravaged Path", "Union Cave"), // TM39 Rock Tomb
        row(332, "Route 213", "Mt. Mortar"), // TM40 Aerial Ace
        row(259, "Victory Road", "Celadon Department Store"), // TM41 Torment
        row(263, "Survival Area", "Goldenrod Department Store lottery"), // TM42 Facade
        row(290, "Amity Square", "Lake of Rage"), // TM43 Secret Power
        row(156, "Veilstone Game Corner", "Goldenrod Game Corner"), // TM44 Rest
        row(213, "Amity Square", "Goldenrod Gym prize"), // TM45 Attract
        row(168, "Eterna City", "Rocket hideout in Mahogany"), // TM46 Thief
        row(211, "Route 209", "Route 28"), // TM47 Steel Wing
        row(285, "Canalave City", "Saffron Gym prize"), // TM48 Skill Swap
        row(289, "Galactic Warehouse in Veilstone", "Rocket hideout in Mahogany"), // TM49 Snatch
        row(315, "Stark Mountain", "Seafoam Islands Gym prize"), // TM50 Overheat
        row(355, "Route 210", "Violet Gym prize"), // TM51 Roost
        row(411, "Veilstone Department Store", "Goldenrod Department Store"), // TM52 Focus Blast
        row(412, "Route 226", "Battle Frontier"), // TM53 Energy Ball
        row(206, "Veilstone Department Store", "Dark Cave"), // TM54 False Swipe
        row(362, "Pastoria Gym prize", "Celadon Department Store"), // TM55 Brine
        row(374, "Route 222", "Rock Tunnel"), // TM56 Fling
        row(451, "Sunyshore Gym prize", "Olivine City"), // TM57 Charge Beam
        row(203, "Veilstone Game Corner", "Celadon Game Corner"), // TM58 Endure
        row(406, "Victory Road", "Blackthorn Gym prize"), // TM59 Dragon Pulse
        row(409, "Veilstone Gym prize", "Route 39"), // TM60 Drain Punch
        row(261, "Battle Frontier", "Battle Frontier"), // TM61 Will O Wisp
        row(318, "Route 212", "Route 6"), // TM62 Silver Wind
        row(373, "Veilstone City", "Route 34"), // TM63 Embargo
        row(153, "Veilstone Game Corner", "Underground Path between Routes 5 and 6"), // TM64 Explosion
        row(421, "Hearthome Gym prize", "Route 42"), // TM65 Shadow Claw
        row(371, "Route 215", "Route 35"), // TM66 Payback
        row(278, "Eterna City", "Celadon City"), // TM67 Recycle
        row(416, "Veilstone Game Corner", "Celadon Game Corner"), // TM68 Giga Impact
        row(397, "Mt. Coronet", "Route 10"), // TM69 Rock Polish
        row(148, "Oreburgh Gate", "Sprout Tower"), // TM70 Flash
        row(444, "Victory Road", "Battle Frontier"), // TM71 Stone Edge
        row(419, "Snowpoint Gym prize", "Ice Path"), // TM72 Avalanche
        row(86, "Battle Frontier", "Battle Frontier"), // TM73 Thunder Wave
        row(360, "Veilstone Game Corner", "Celadon Game Corner"), // TM74 Gyro Ball
        row(14, "Veilstone Game Corner", "Goldenrod Game Corner"), // TM75 Swords Dance
        row(446, "Oreburgh Gym prize", "Mt. Silver"), // TM76 Stealth Rock
        row(244, "Route 211", "Viridian Forest"), // TM77 Psych Up
        row(445, "Route 204", "Goldenrod Game Corner"), // TM78 Captivate
        row(399, "Victory Road", "Victory Road"), // TM79 Dark Pulse
        row(157, "Mt. Coronet", "Pewter Gym prize"), // TM80 Rock Slide
        row(404, "Route 221", "Battle Frontier"), // TM81 X Scissor
        row(214, "Eterna Forest", "Goldenrod Department Store basement"), // TM82 Sleep Talk
        row(363, "Veilstone Department Store", "MooMoo Farm on Route 39"), // TM83 Natural Gift
        row(398, "Route 212", "Fuchsia Gym prize"), // TM84 Poison Jab
        row(138, "Valor Lakefront", "Viridian City"), // TM85 Dream Eater
        row(447, "Eterna Gym prize", "Route 11"), // TM86 Grass Knot
        row(207, "Pokémon Mansion on Route 212", "Olivine Lighthouse"), // TM87 Swagger
        row(365, "Floaroma Town", "Route 40"), // TM88 Pluck
        row(369, "Veilstone Game Corner", "Azalea Gym prize"), // TM89 U Turn
        row(164, "Old Chateau", "Goldenrod Game Corner"), // TM90 Substitute
        row(430, "Canalave Gym prize", "Route 9"), // TM91 Flash Cannon
        row(433, "Route 213", "Viridian Gym prize") // TM92 Trick Room
    )

    /** Diamond and Pearl have the Battle Park where Platinum has the Battle Frontier. */
    private fun diamondPearlHint(platinumHint: String) =
        if (platinumHint == "Battle Frontier") "Battle Park" else platinumHint

    /** Move ID, then where Black / White and Black 2 / White 2 keep it. */
    private val gen5Tms: List<Row> = listOf(
        row(468, "Cold Storage", "Victory Road"), // TM01 Hone Claws
        row(337, "Victory Road", "Dragonspiral Tower"), // TM02 Dragon Claw
        row(473, "Giant Chasm", "Giant Chasm"), // TM03 Psyshock
        row(347, "Relic Castle", "Striaton City mart"), // TM04 Calm Mind
        row(46, "Route 10", "Route 23"), // TM05 Roar
        row(92, "Route 17", "Seaside Cave"), // TM06 Toxic
        row(258, "Mistralton City mart", "Mistralton City mart"), // TM07 Hail
        row(339, "Route 14", "Striaton City mart"), // TM08 Bulk Up
        row(474, "Route 15", "Virbank Gym prize"), // TM09 Venoshock
        row(237, "Nuvema Town, for Pokédex progress", "Pokémon World Tournament"), // TM10 Hidden Power
        row(241, "Mistralton City mart", "Mistralton City mart"), // TM11 Sunny Day
        row(269, "Victory Road", "Route 23"), // TM12 Taunt
        row(58, "Giant Chasm", "Giant Chasm"), // TM13 Ice Beam
        row(59, "Icirrus City mart", "Lacunosa Town mart"), // TM14 Blizzard
        row(63, "Shopping Mall Nine", "Shopping Mall Nine"), // TM15 Hyper Beam
        row(113, "Nimbasa City mart", "Nimbasa City mart"), // TM16 Light Screen
        row(182, "Nuvema Town, for Pokédex progress", "Pokémon World Tournament"), // TM17 Protect
        row(240, "Mistralton City mart", "Mistralton City mart"), // TM18 Rain Dance
        row(477, "Route 18", "Route 18"), // TM19 Telekinesis
        row(219, "Nimbasa City mart", "Pokémon World Tournament"), // TM20 Safeguard
        row(218, "Nimbasa City mart", "Floccesy Ranch"), // TM21 Frustration
        row(76, "Pinwheel Forest", "Pinwheel Forest"), // TM22 Solar Beam
        row(479, "Battle Subway", "Pokémon World Tournament"), // TM23 Smack Down
        row(85, "P2 Laboratory", "Victory Road"), // TM24 Thunderbolt
        row(87, "Icirrus City mart", "Lacunosa Town mart"), // TM25 Thunder
        row(89, "Relic Castle", "Route 15"), // TM26 Earthquake
        row(216, "Nimbasa City mart", "Aspertia City, from Bianca"), // TM27 Return
        row(91, "Route 4", "Route 4"), // TM28 Dig
        row(94, "Route 13", "Route 13"), // TM29 Psychic
        row(247, "Relic Castle", "Reversal Mountain"), // TM30 Shadow Ball
        row(280, "Icirrus City", "Pokémon World Tournament"), // TM31 Brick Break
        row(104, "Route 18", "Pokémon World Tournament"), // TM32 Double Team
        row(115, "Nimbasa City mart", "Nimbasa City mart"), // TM33 Reflect
        row(482, "Battle Subway", "Pokémon World Tournament"), // TM34 Sludge Wave
        row(53, "Abundant Shrine", "Route 23"), // TM35 Flamethrower
        row(188, "Route 8", "Route 8"), // TM36 Sludge Bomb
        row(201, "Mistralton City mart", "Mistralton City mart"), // TM37 Sandstorm
        row(126, "Icirrus City mart", "Lacunosa Town mart"), // TM38 Fire Blast
        row(317, "Desert Resort", "Relic Castle"), // TM39 Rock Tomb
        row(332, "Mistralton City runway", "Mistralton City runway"), // TM40 Aerial Ace
        row(259, "Route 4", "Castelia Sewers"), // TM41 Torment
        row(263, "Route 8", "Marine Tube"), // TM42 Facade
        row(488, "Tubeline Bridge", "Tubeline Bridge"), // TM43 Flame Charge
        row(156, "Castelia City, Game Freak building", "Castelia City, Game Freak building"), // TM44 Rest
        row(213, "Castelia City", "Castelia City"), // TM45 Attract
        row(168, "Wellspring Cave", "Virbank Complex"), // TM46 Thief
        row(490, "Wellspring Cave", "Wellspring Cave"), // TM47 Low Sweep
        row(496, "Battle Subway", "Pokémon World Tournament"), // TM48 Round
        row(497, "Nimbasa City, Musical Theater", "Nimbasa City, Musical Theater"), // TM49 Echoed Voice
        row(315, "Route 11", "N's Castle"), // TM50 Overheat
        row(502, "Battle Subway", "Pokémon World Tournament"), // TM51 Ally Switch
        row(411, "Wellspring Cave", "Wellspring Cave"), // TM52 Focus Blast
        row(412, "Route 12", "Aspertia City"), // TM53 Energy Ball
        row(206, "Nuvema Town, for Pokédex progress", "Reversal Mountain"), // TM54 False Swipe
        row(503, "Cold Storage", "Humilau Gym prize"), // TM55 Scald
        row(374, "Tubeline Bridge", "Route 6"), // TM56 Fling
        row(451, "Route 7", "Lentimas Town"), // TM57 Charge Beam
        row(507, "Mistralton City", "Mistralton City"), // TM58 Sky Drop
        row(510, "Battle Subway", "Pokémon World Tournament"), // TM59 Incinerate
        row(511, "Battle Subway", "Pokémon World Tournament"), // TM60 Quash
        row(261, "Celestial Tower", "Celestial Tower"), // TM61 Will O Wisp
        row(512, "Mistralton Gym prize", "Mistralton Gym prize"), // TM62 Acrobatics
        row(373, "Dragonspiral Tower", "Driftveil Market"), // TM63 Embargo
        row(153, "Battle Subway", "Pokémon World Tournament"), // TM64 Explosion
        row(421, "Celestial Tower", "Celestial Tower"), // TM65 Shadow Claw
        row(371, "Route 16", "Route 16"), // TM66 Payback
        row(514, "Nacrene Gym prize", "Plasma Frigate"), // TM67 Retaliate
        row(416, "Shopping Mall Nine", "Shopping Mall Nine"), // TM68 Giga Impact
        row(397, "Chargestone Cave", "Reversal Mountain"), // TM69 Rock Polish
        row(148, "Castelia City", "Castelia City"), // TM70 Flash
        row(444, "Challenger's Cave", "Twist Mountain"), // TM71 Stone Edge
        row(521, "Nimbasa Gym prize", "Nimbasa Gym prize"), // TM72 Volt Switch
        row(86, "Nimbasa City mart", "Nimbasa City mart"), // TM73 Thunder Wave
        row(360, "Nimbasa City mart", "Nimbasa City mart"), // TM74 Gyro Ball
        row(14, "Dreamyard", "Pokémon World Tournament"), // TM75 Swords Dance
        row(522, "Castelia Gym prize", "Castelia Gym prize"), // TM76 Struggle Bug
        row(244, "Battle Subway", "Pokémon World Tournament"), // TM77 Psych Up
        row(523, "Driftveil Gym prize", "Driftveil Gym prize"), // TM78 Bulldoze
        row(524, "Icirrus Gym prize", "Pokémon World Tournament"), // TM79 Frost Breath
        row(157, "Mistralton Cave", "Mistralton Cave"), // TM80 Rock Slide
        row(404, "Route 7", "Route 7"), // TM81 X Scissor
        row(525, "Opelucid Gym prize", "Opelucid Gym prize"), // TM82 Dragon Tail
        row(526, "Striaton Gym prize", "Aspertia Gym prize"), // TM83 Work Up
        row(398, "Route 6", "Moor of Icirrus"), // TM84 Poison Jab
        row(138, "Dreamyard", "Dreamyard"), // TM85 Dream Eater
        row(447, "Pinwheel Forest", "Pinwheel Forest"), // TM86 Grass Knot
        row(207, "Battle Subway", "Pokémon World Tournament"), // TM87 Swagger
        row(365, "Battle Subway", "Pokémon World Tournament"), // TM88 Pluck
        row(369, "Route 13", "Pokémon World Tournament"), // TM89 U Turn
        row(164, "Twist Mountain, in winter", "Twist Mountain"), // TM90 Substitute
        row(430, "Twist Mountain", "Twist Mountain"), // TM91 Flash Cannon
        row(433, "Abundant Shrine", "Abundant Shrine"), // TM92 Trick Room
        row(528, "Victory Road", "Victory Road"), // TM93 Wild Charge
        row(249, "Pinwheel Forest", "Virbank Complex"), // TM94 Rock Smash
        row(
            555, "Unobtainable in normal play: needs the Lock Capsule event item, which was never released",
            "Lostlorn Forest"
        ) // TM95 Snarl
    )

    private fun sinnohHms(strength: String, defog: String): List<Pair<Int, String>> = listOf(
        15 to "Eterna City, from Cynthia", // HM01 Cut
        19 to "Galactic Warehouse in Veilstone", // HM02 Fly
        57 to "Celestic Town, from the elder", // HM03 Surf
        70 to strength, // HM04 Strength
        432 to defog, // HM05 Defog
        249 to "Oreburgh Gate, from a Hiker", // HM06 Rock Smash
        127 to "Sunyshore City, from Jasmine", // HM07 Waterfall
        431 to "Route 217" // HM08 Rock Climb
    )

    private val hgssHms: List<Pair<Int, String>> = listOf(
        15 to "Ilex Forest, from the charcoal maker", // HM01 Cut
        19 to "Cianwood City, after the Gym", // HM02 Fly
        57 to "Ecruteak Dance Theater", // HM03 Surf
        70 to "Route 42, from a Hiker", // HM04 Strength
        250 to "Rocket hideout in Mahogany, from Lance", // HM05 Whirlpool
        249 to "Route 36", // HM06 Rock Smash
        127 to "Ice Path", // HM07 Waterfall
        431 to "Pallet Town, from Professor Oak after 16 badges" // HM08 Rock Climb
    )

    private val bwHms: List<Pair<Int, String>> = listOf(
        15 to "Striaton City", // HM01 Cut
        19 to "Driftveil City, from Bianca", // HM02 Fly
        57 to "Twist Mountain, from Alder", // HM03 Surf
        70 to "Nimbasa City", // HM04 Strength
        127 to "Route 18", // HM05 Waterfall
        291 to "Undella Town" // HM06 Dive
    )

    private val b2w2Hms: List<Pair<Int, String>> = listOf(
        15 to "Virbank City, from Roxie", // HM01 Cut
        19 to "Route 5, from Bianca", // HM02 Fly
        57 to "Route 6, from Cheren", // HM03 Surf
        70 to "Castelia Sewers", // HM04 Strength
        127 to "Victory Road, from N", // HM05 Waterfall
        291 to "Undella Town" // HM06 Dive
    )

    private val catalogs: Map<NdsMachineSet, List<NdsMachine>> by lazy {
        mapOf(
            NdsMachineSet.DIAMOND_PEARL to build(
                Gen4DataPack, gen4Tms.map { it.moveId to diamondPearlHint(it.firstHint) },
                sinnohHms(strength = "Lost Tower", defog = "Great Marsh")
            ),
            NdsMachineSet.PLATINUM to build(
                Gen4DataPack, gen4Tms.map { it.moveId to it.firstHint },
                sinnohHms(strength = "Iron Island, from Riley", defog = "Solaceon Ruins")
            ),
            NdsMachineSet.HEARTGOLD_SOULSILVER to
                build(Gen4DataPack, gen4Tms.map { it.moveId to it.secondHint }, hgssHms),
            NdsMachineSet.BLACK_WHITE to
                build(Gen5DataPack, gen5Tms.map { it.moveId to it.firstHint }, bwHms),
            NdsMachineSet.BLACK2_WHITE2 to
                build(Gen5DataPack, gen5Tms.map { it.moveId to it.secondHint }, b2w2Hms)
        )
    }

    private fun build(pack: NdsDataPack, tms: List<Pair<Int, String>>, hms: List<Pair<Int, String>>): List<NdsMachine> {
        fun machines(prefix: String, rows: List<Pair<Int, String>>, reusable: Boolean) =
            rows.mapIndexed { index, (moveId, hint) ->
                val move = checkNotNull(pack.getMove(moveId)) { "$prefix${index + 1}: move $moveId is not in ${pack.id}" }
                NdsMachine(
                    prefix + (index + 1).toString().padStart(2, '0'),
                    moveId, move.name, move.type, move.category, hint, reusable
                )
            }
        return machines("TM", tms, reusable = pack.generation >= 5) + machines("HM", hms, reusable = true)
    }

    /** TMs in order, then HMs in order. */
    fun machines(set: NdsMachineSet): List<NdsMachine> = catalogs.getValue(set)

    /** Null for anything but a retail DS profile. */
    fun machinesForProfile(profileId: String): List<NdsMachine>? =
        NdsMachineSet.values().firstOrNull { profileId in it.profileIds }?.let(::machines)

    /** Finds "TM26" or "hm05"; null when the game has no such machine. */
    fun find(set: NdsMachineSet, label: String): NdsMachine? =
        machines(set).firstOrNull { it.label.equals(label.trim(), ignoreCase = true) }
}
