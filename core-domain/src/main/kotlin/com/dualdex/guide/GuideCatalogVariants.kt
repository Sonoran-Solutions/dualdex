package com.dualdex.guide

import com.dualdex.guide.GuideCatalog.FRIENDSHIP
import com.dualdex.guide.GuideCatalog.LEVEL
import com.dualdex.guide.GuideCatalog.STONE
import com.dualdex.guide.GuideCatalog.TRADE
import com.dualdex.guide.GuideCatalog.area
import com.dualdex.guide.GuideCatalog.boss
import com.dualdex.guide.GuideCatalog.evo
import com.dualdex.guide.GuideCatalog.tip

/**
 * Catalogs for the games that share a region with FireRed or Emerald.
 *
 * LeafGreen, Ruby, Sapphire and Emerald Legacy start from the FireRed or Emerald catalog and state
 * only what differs, checked against the pinned decompilations (`pret/pokefirered`,
 * `pret/pokeruby`, and the Emerald Legacy 1.1.4 source tag). Emerald Kaizo publishes no source, so it
 * inherits nothing and claims only what [KAIZO_NOTE] says. Same clean-room rules as [GuideCatalog].
 *
 * Each page is its own function so no single method grows with the number of games.
 */
internal object GuideCatalogVariants {

    /**
     * [base] with its id prefix changed from [from] to [to], minus [drop], with [entries] replacing the
     * inherited entry of the same id or, when there is none, appended. [rename] (inherited id to own id)
     * lets a differently named entry take an inherited one's place, which keeps bosses in story order.
     */
    internal fun derive(
        base: List<GuideEntry>,
        from: String,
        to: String,
        entries: List<GuideEntry>,
        drop: Set<String> = emptySet(),
        rename: Map<String, String> = emptyMap()
    ): List<GuideEntry> {
        val baseIds = base.map { entry ->
            require(entry.id.startsWith("$from.")) { "${entry.id} is not a $from entry" }
            to + entry.id.removePrefix(from)
        }
        val changed = drop + rename.keys
        require(baseIds.containsAll(changed)) { "Unknown dropped or renamed ids: ${changed - baseIds.toSet()}" }
        val inherited = base.zip(baseIds) { entry, id -> entry.copy(id = rename[id] ?: id) }
        val inheritedIds = inherited.map { it.id }.toSet()
        require(entries.all { it.id.startsWith("$to.") && it.id !in drop }) { "Entries must be live $to ids" }
        val own = entries.associateBy { it.id }
        require(own.size == entries.size) { "Duplicate $to ids" }
        require(own.keys.containsAll(rename.values)) { "A renamed entry needs its own content" }
        return inherited.filter { it.id !in drop }.map { own[it.id] ?: it } +
            entries.filter { it.id !in inheritedIds }
    }

    // ---------------------------------------------------------------------------------------------
    // LeafGreen: FireRed's story, leaders and levels; different wild species
    // ---------------------------------------------------------------------------------------------

    fun leafGreen(): List<GuideEntry> = derive(
        GuideCatalog.fireRed, "frlg", "lg", leafGreenAreas() + leafGreenEvolutions() + leafGreenTips()
    )

    private fun leafGreenAreas() = listOf(
        area("lg.here.routes_5_8", "Routes 5–8", GuideEntryKind.AREA_ENCOUNTERS,
            "The roads around Saffron hold a Grass type and a Fire type that FireRed doesn't have.",
            "Wild: Bellsprout on Routes 5–7, Vulpix on Routes 7 and 8, Sandshrew on Route 8, plus Meowth and Pidgey.",
            areas = setOf("Route 5", "Route 6", "Route 7", "Route 8"),
            spoilers = setOf(69, 37, 27, 52, 16)),
        area("lg.here.routes_12_15", "Routes 12–15", GuideEntryKind.AREA_ENCOUNTERS,
            "The long southern road is good for Grass types, and one catch here copies whatever it meets.",
            "Wild: Bellsprout, Weepinbell, Venonat, and Pidgey, with Pidgeotto and Ditto on Routes 13–15.",
            areas = setOf("Route 12", "Route 13", "Route 14", "Route 15"),
            spoilers = setOf(69, 70, 48, 16, 17, 132)),
        area("lg.here.fuchsia", "Fuchsia City", GuideEntryKind.AREA_ITEMS,
            "The Safari Zone hides two field moves' worth of rewards, and a Bug type only this version has.",
            "In the Safari Zone, find the Secret House for HM03 Surf and the Gold Teeth. Return the teeth to the Warden for HM04 Strength. Pinsir appears here instead of FireRed's Scyther. Koga's Poison Gym awards the Soul Badge.",
            areas = setOf("Fuchsia City", "Safari Zone"),
            spoilers = setOf(127, 123)),
        area("lg.here.cinnabar", "Cinnabar Island", GuideEntryKind.AREA_ITEMS,
            "The Gym is locked; the key is somewhere in the burned-out mansion. The lab revives fossils.",
            "Find the Secret Key in the Pokémon Mansion to open Blaine's Fire Gym (Volcano Badge). The Mansion's wild Pokémon include Vulpix, Grimer, and Muk. The lab revives your fossil. Afterwards, Bill takes you to the Sevii Islands.",
            areas = setOf("Cinnabar Island", "Pokémon Mansion"),
            spoilers = setOf(37, 88, 89)),
        area("lg.here.victory_road", "Victory Road", GuideEntryKind.AREA_ENCOUNTERS,
            "Badge gates come first, then boulder puzzles that need a field move.",
            "Route 23 checks all eight badges. Inside, use Strength on the boulder switches. Wild: Machop/Machoke, Geodude, Onix, Marowak, Sandslash, Zubat/Golbat.",
            areas = setOf("Victory Road", "Route 23"),
            spoilers = setOf(66, 67, 74, 95, 105, 28, 41, 42))
    )

    private fun leafGreenEvolutions() = listOf(
        evo("lg.evo.eevee", "Eevee", 133, STONE,
            "Water Stone → Vaporeon, Thunder Stone → Jolteon, Fire Stone → Flareon. LeafGreen has no clock, so the day/night forms are not available here.",
            setOf(134, 135, 136)),
        evo("lg.evo.sandshrew", "Sandshrew", 27, LEVEL,
            "Sandshrew → Sandslash at Lv.22.", setOf(28)),
        evo("lg.evo.vulpix", "Vulpix", 37, STONE,
            "Use a Fire Stone on Vulpix to get Ninetales. Stones are sold in the Celadon Department Store.", setOf(38)),
        evo("lg.evo.bellsprout", "Bellsprout", 69, LEVEL,
            "Bellsprout → Weepinbell at Lv.21. Then use a Leaf Stone to get Victreebel.", setOf(70, 71)),
        evo("lg.evo.slowpoke", "Slowpoke", 79, LEVEL,
            "Slowpoke → Slowbro at Lv.37. Trading it while it holds a King's Rock gives Slowking instead, once you have the National Dex.",
            setOf(80, 199)),
        evo("lg.evo.staryu", "Staryu", 120, STONE,
            "Use a Water Stone on Staryu to get Starmie. Stones are sold in the Celadon Department Store.", setOf(121))
    )

    private fun leafGreenTips() = listOf(
        tip("lg.tip.exclusives", "Version exclusives",
            "Some species live only in this version. The others need a trade with FireRed.",
            "LeafGreen's wild Pokémon include Sandshrew, Vulpix, Bellsprout, Slowpoke, Staryu, Pinsir, Magmar, Marill, Misdreavus, Sneasel, Remoraid, and Mantine. " +
                "FireRed has Ekans, Oddish, Growlithe, Psyduck, Shellder, Scyther, Electabuzz, Wooper, Murkrow, Qwilfish, Delibird, and Skarmory instead.")
    )

    // ---------------------------------------------------------------------------------------------
    // Ruby and Sapphire: Emerald's map with their own bosses, villains and legendary
    // ---------------------------------------------------------------------------------------------

    /** Everything that differs between the two. [prefix] is also the id prefix. */
    private class RubySapphire(
        val prefix: String,
        val team: String,
        val seedLine: String,
        val seedDex: Int,
        val caveSpecies: String,
        val caveDex: Int,
        val ghost: String,
        val ghostDex: Int,
        val legendary: String,
        val legendaryDex: Int,
        val wild: String,
        val otherWild: String,
        val evolutions: List<GuideEntry>
    )

    fun ruby(): List<GuideEntry> = rubySapphire(RubySapphire(
        prefix = "ruby", team = "Team Magma",
        seedLine = "Seedot", seedDex = 273, caveSpecies = "Mawile", caveDex = 303,
        ghost = "Duskull", ghostDex = 355, legendary = "Groudon", legendaryDex = 383,
        wild = "Ruby has Seedot, Nuzleaf, Mawile, Zangoose, and Solrock.",
        otherWild = "Sapphire has Lotad, Lombre, Sableye, Seviper, and Lunatone.",
        evolutions = listOf(
            evo("ruby.evo.seedot", "Seedot", 273, LEVEL,
                "Seedot → Nuzleaf at Lv.14. Then use a Leaf Stone to get Shiftry.", setOf(274, 275)),
            evo("ruby.evo.duskull", "Duskull", 355, LEVEL,
                "Duskull → Dusclops at Lv.37.", setOf(356))
        )
    ))

    fun sapphire(): List<GuideEntry> = rubySapphire(RubySapphire(
        prefix = "sapphire", team = "Team Aqua",
        seedLine = "Lotad", seedDex = 270, caveSpecies = "Sableye", caveDex = 302,
        ghost = "Shuppet", ghostDex = 353, legendary = "Kyogre", legendaryDex = 382,
        wild = "Sapphire has Lotad, Lombre, Sableye, Seviper, and Lunatone.",
        otherWild = "Ruby has Seedot, Nuzleaf, Mawile, Zangoose, and Solrock.",
        evolutions = listOf(
            evo("sapphire.evo.lotad", "Lotad", 270, LEVEL,
                "Lotad → Lombre at Lv.14. Then use a Water Stone to get Ludicolo.", setOf(271, 272)),
            evo("sapphire.evo.shuppet", "Shuppet", 353, LEVEL,
                "Shuppet → Banette at Lv.37.", setOf(354))
        )
    ))

    private fun rubySapphire(v: RubySapphire): List<GuideEntry> = derive(
        GuideCatalog.emerald, "em", v.prefix,
        rubySapphireAreas(v) + rubySapphireGyms(v.prefix) + rubySapphireLateBosses(v.prefix) +
            v.evolutions + rubySapphireTips(v),
        drop = setOf("${v.prefix}.tip.match_call", "${v.prefix}.tip.mirage_tower"),
        rename = mapOf("${v.prefix}.boss.juan" to "${v.prefix}.boss.wallace")
    )

    private fun rubySapphireAreas(v: RubySapphire) = listOf(
        area("${v.prefix}.here.routes_101_103", "Route 101–103", GuideEntryKind.AREA_ENCOUNTERS,
            "Common early species, plus a rare Psychic type on the route west of Oldale.",
            "Wild: Poochyena, Zigzagoon, and Wurmple on Route 101; ${v.seedLine} and a rare Ralts on Route 102; Wingull on Route 103.",
            areas = setOf("Route 101", "Route 102", "Route 103"),
            spoilers = setOf(261, 263, 265, v.seedDex, 280, 278)),
        area("${v.prefix}.here.petalburg_woods", "Petalburg Woods", GuideEntryKind.AREA_ENCOUNTERS,
            "A forest with a future Fighting type and a lazy Normal type. Someone needs help.",
            "Wild: Shroomish, Slakoth, Wurmple and its cocoons. Defeat the ${v.team} grunt bothering the Devon researcher for a Great Ball. A girl near the exit gives a Miracle Seed.",
            spoilers = setOf(285, 287, 265)),
        area("${v.prefix}.here.granite_cave", "Granite Cave", GuideEntryKind.AREA_ENCOUNTERS,
            "Dark lower floors. Someone at the entrance can help you see.",
            "A hiker at the entrance gives HM05 Flash. Deliver the letter to Steven deep inside for TM47 Steel Wing. Wild includes Zubat, Makuhita, Abra, Geodude, and, on the lower floors, Aron and ${v.caveSpecies}.",
            spoilers = setOf(41, 296, 63, 74, 304, v.caveDex)),
        area("${v.prefix}.here.slateport", "Slateport City", GuideEntryKind.AREA_ITEMS,
            "A port with a museum where your Devon errand ends.",
            "Deliver the Devon Goods to Captain Stern at the Oceanic Museum (${v.team} shows up). The market sells useful items."),
        area("${v.prefix}.here.mt_pyre", "Mt. Pyre", GuideEntryKind.AREA_ENCOUNTERS,
            "A misty graveyard mountain full of Ghost types. The top matters to the story.",
            "Wild: ${v.ghost} on the inside floors. At the summit you can also meet Chimecho and both of Hoenn's early Ghost types, Duskull and Shuppet.",
            spoilers = setOf(355, 353, 358)),
        area("${v.prefix}.here.lilycove", "Lilycove City", GuideEntryKind.AREA_ITEMS,
            "The biggest store in Hoenn, the top contest rank, and a villain base by the sea.",
            "The Department Store sells TMs and battle items. The Contest Hall runs only Master Rank here; earlier ranks are in Verdanturf, Fallarbor, and Slateport. ${v.team}'s Hideout is reached by Surf from the shore."),
        area("${v.prefix}.here.sootopolis", "Sootopolis City", GuideEntryKind.AREA_ITEMS,
            "Reached from below the sea. The final Gym opens after a weather crisis.",
            "Dive under Route 126 to enter. Settle the crisis in the Cave of Origin, where HM07 Waterfall is also found. Wallace's Water Gym then awards the Rain Badge.",
            areas = setOf("Sootopolis City", "Cave of Origin")),
        area("${v.prefix}.here.victory_road", "Victory Road", GuideEntryKind.AREA_ENCOUNTERS,
            "Bring every field move. A familiar face is waiting for you.",
            "Needs Waterfall, Strength, and Rock Smash (Flash helps). Your friend Wally challenges you inside.",
            areas = setOf("Victory Road", "Ever Grande City"))
    )

    private fun rubySapphireGyms(prefix: String) = listOf(
        boss("$prefix.boss.roxanne", 0, "Roxanne — Rustboro Gym", "Rustboro City",
            "Rock specialist. Water, Grass, Fighting, and Steel moves are all strong.",
            "Team: Geodude Lv.14, Nosepass Lv.15 (ace). Level cap: Lv.15. Reward: Stone Badge.",
            15, setOf(74, 299)),
        boss("$prefix.boss.brawly", 1, "Brawly — Dewford Gym", "Dewford Town",
            "Fighting specialist in a dark Gym. Flying and Psychic moves shine.",
            "Team: Machop Lv.17, Makuhita Lv.18 (ace). Level cap: Lv.18. Reward: Knuckle Badge.",
            18, setOf(66, 296)),
        boss("$prefix.boss.wattson", 2, "Wattson — Mauville Gym", "Mauville City",
            "Electric specialist. Ground types are immune to his main attacks.",
            "Team: Magnemite Lv.22, Voltorb Lv.20, Magneton Lv.23 (ace). Level cap: Lv.23. Reward: Dynamo Badge.",
            23, setOf(81, 100, 82)),
        boss("$prefix.boss.flannery", 3, "Flannery — Lavaridge Gym", "Lavaridge Town",
            "Fire specialist. Water, Ground, and Rock moves win.",
            "Team: Slugma Lv.26, Slugma Lv.26, Torkoal Lv.28 (ace). Level cap: Lv.28. Reward: Heat Badge.",
            28, setOf(218, 324)),
        boss("$prefix.boss.norman", 4, "Norman — Petalburg Gym", "Petalburg City",
            "Normal specialist — your father. Fighting moves help; two of his team hit extremely hard but loaf every other turn.",
            "Team: Slaking Lv.28, Vigoroth Lv.30, Slaking Lv.31 (ace). Level cap: Lv.31. Reward: Balance Badge.",
            31, setOf(289, 288)),
        boss("$prefix.boss.winona", 5, "Winona — Fortree Gym", "Fortree City",
            "Flying specialist. Electric, Ice, and Rock moves work; her ace is part Dragon.",
            "Team: Swellow Lv.31, Pelipper Lv.30, Skarmory Lv.32, Altaria Lv.33 (ace). Level cap: Lv.33. Reward: Feather Badge.",
            33, setOf(277, 279, 227, 334)),
        boss("$prefix.boss.tate_liza", 6, "Tate & Liza — Mossdeep Gym", "Mossdeep City",
            "Psychic duo in a double battle, both part Rock. Water and Grass moves are super effective on both.",
            "Team: Lunatone Lv.42, Solrock Lv.42 (aces). Level cap: Lv.42. Reward: Mind Badge.",
            42, setOf(337, 338))
    )

    private fun rubySapphireLateBosses(prefix: String): List<GuideEntry> = listOf(
        boss("$prefix.boss.wallace", 7, "Wallace — Sootopolis Gym", "Sootopolis City",
            "Water specialist with an ice-floor puzzle. Electric and Grass moves cover most of his team; one member shrugs off Electric.",
            "Team: Luvdisc Lv.40, Whiscash Lv.42 (Water/Ground, immune to Electric), Sealeo Lv.40, Seaking Lv.42, Milotic Lv.43 (ace). Level cap: Lv.43. Reward: Rain Badge.",
            43, setOf(370, 340, 364, 119, 350)),
        boss("$prefix.boss.league", null, "Elite Four & Champion", "Ever Grande City",
            "Five battles back to back: Dark, Ghost, Ice, Dragon, then a Steel-focused Champion. Bring Fire, Fighting, and Ground coverage and plenty of healing.",
            "Sidney (Dark, ace Absol Lv.49), Phoebe (Ghost, ace Dusclops Lv.51), Glacia (Ice, ace Walrein Lv.53), Drake (Dragon, ace Salamence Lv.55), Champion Steven (ace Metagross Lv.58; also Skarmory, Claydol, Aggron, Cradily, Armaldo). Level cap: Lv.58.",
            58, setOf(359, 356, 365, 373, 376, 227, 344, 306, 346, 348), isLeague = true)
    )

    private fun rubySapphireTips(v: RubySapphire) = listOf(
        tip("${v.prefix}.tip.exclusives", "Version exclusives",
            "Some species live only in this version. The others need a trade.",
            "${v.wild} ${v.otherWild}"),
        tip("${v.prefix}.tip.trainers_eyes", "Trainer's Eyes",
            "Your PokéNav remembers trainers you've beaten.",
            "Open Trainer's Eyes on the PokéNav to see which beaten trainers want a rematch. There is no Match Call here, so check it yourself."),
        tip("${v.prefix}.tip.fossils", "Desert fossils",
            "Something old is buried in the desert. You'll need eye protection to reach it.",
            "With the Go-Goggles, cross the Route 111 desert and take either the Root Fossil (Lileep) or the Claw Fossil (Anorith). Taking one makes the other disappear. Devon in Rustboro revives it."),
        tip("${v.prefix}.tip.legendary", "The weather legendary",
            "The crisis ends face to face with its cause. Save first and bring plenty of Poké Balls.",
            "${v.legendary} (Lv.45) waits at the bottom of the Cave of Origin in Sootopolis City."),
        tip("${v.prefix}.tip.rayquaza", "Sky Pillar",
            "A tall ruin off Route 131 appears once your main journey is over.",
            "After you become Champion, Sky Pillar appears off Route 131. Bring the Mach Bike to cross the cracked floors and catch Rayquaza at the top (Lv.70).")
    )

    // ---------------------------------------------------------------------------------------------
    // Emerald Legacy 1.1.4
    // ---------------------------------------------------------------------------------------------

    fun emeraldLegacy(): List<GuideEntry> = derive(
        GuideCatalog.emerald, "em", "legacy",
        legacyAreas() + legacyGyms() + legacyLateBosses() + legacyEvolutions() + legacyTips(),
        rename = mapOf("legacy.boss.juan" to "legacy.boss.wallace")
    )

    private fun legacyAreas() = listOf(
        area("legacy.here.routes_101_103", "Route 101–103", GuideEntryKind.AREA_ENCOUNTERS,
            "Common early species, plus a rare Psychic type and two Grass lines that Ruby and Sapphire split between them.",
            "Wild: Poochyena, Zigzagoon, and Wurmple on Route 101; Lotad, Seedot, and Ralts on Route 102; Wingull, Lotad, Seedot, and Surskit on Route 103.",
            areas = setOf("Route 101", "Route 102", "Route 103"),
            spoilers = setOf(261, 263, 265, 270, 273, 280, 278, 283)),
        area("legacy.here.granite_cave", "Granite Cave", GuideEntryKind.AREA_ENCOUNTERS,
            "Dark lower floors. Someone at the entrance can help you see, and the deepest room holds a rare catch.",
            "A hiker at the entrance gives HM05 Flash. Deliver the letter to Steven deep inside for TM47 Steel Wing. Wild includes Zubat, Makuhita, Abra, and Geodude, with Aron and Nosepass on the lower floors and Beldum in Steven's room.",
            spoilers = setOf(41, 296, 63, 74, 304, 299, 374)),
        area("legacy.here.meteor_falls", "Meteor Falls", GuideEntryKind.AREA_ENCOUNTERS,
            "A cave of moon and sun stones. The first room already holds a future powerhouse.",
            "Wild: Bagon, Lunatone, Solrock, Mawile, and Zubat right inside the entrance.",
            spoilers = setOf(371, 337, 338, 303, 41)),
        area("legacy.here.sootopolis", "Sootopolis City", GuideEntryKind.AREA_ITEMS,
            "Reached from below the sea. The final Gym opens after a weather crisis.",
            "Dive under Route 126 to enter. After the legendary crisis is resolved, collect HM07 Waterfall, then beat Wallace's Water Gym for the Rain Badge."),
        area("legacy.here.victory_road", "Victory Road", GuideEntryKind.AREA_ENCOUNTERS,
            "Bring every field move. A familiar face is waiting for you.",
            "Needs Waterfall, Strength, and Rock Smash (Flash helps). Your friend Wally challenges you inside. Wild includes Lairon, Aggron, Hariyama, Exploud, and Golbat, with Houndour, Houndoom, and Rhydon further down.",
            areas = setOf("Victory Road", "Ever Grande City"),
            spoilers = setOf(305, 306, 297, 295, 42, 228, 229, 112))
    )

    private fun legacyGyms() = listOf(
        boss("legacy.boss.roxanne", 0, "Roxanne — Rustboro Gym", "Rustboro City",
            "Rock specialist with two ancient surprises. Fighting and Steel moves are the safest answers; Grass and Water are less reliable than usual.",
            "Team: Anorith Lv.13, Lileep Lv.12, Nosepass Lv.15 (ace). Level cap: Lv.15. Reward: Stone Badge.",
            15, setOf(347, 345, 299)),
        boss("legacy.boss.brawly", 1, "Brawly — Dewford Gym", "Dewford Town",
            "Fighting specialist in a dark Gym. Flying moves shine. He gets stronger if you come back with more badges.",
            "Team: Makuhita Lv.17, Meditite Lv.16, Breloom Lv.19 (ace). Level cap: Lv.19. His team levels up if you skip him and return later. Reward: Knuckle Badge.",
            19, setOf(296, 307, 286)),
        boss("legacy.boss.wattson", 2, "Wattson — Mauville Gym", "Mauville City",
            "Electric specialist. Ground types are immune to his main attacks, but one member is part Water.",
            "Team: Chinchou Lv.24, Magneton Lv.23, Plusle Lv.24, Manectric Lv.25 (ace). Level cap: Lv.25. Reward: Dynamo Badge.",
            25, setOf(170, 82, 311, 310)),
        boss("legacy.boss.flannery", 3, "Flannery — Lavaridge Gym", "Lavaridge Town",
            "Fire specialist. Water, Ground, and Rock moves win.",
            "Team: Vulpix Lv.29, Magcargo Lv.28, Camerupt Lv.30, Torkoal Lv.32 (ace). Level cap: Lv.32. Reward: Heat Badge.",
            32, setOf(37, 219, 323, 324)),
        boss("legacy.boss.norman", 4, "Norman — Petalburg Gym", "Petalburg City",
            "Normal specialist — your father. Fighting moves help; his ace hits extremely hard but loafs every other turn.",
            "Team: Vigoroth Lv.31, Girafarig Lv.30, Linoone Lv.31, Slaking Lv.33 (ace). Level cap: Lv.33. Reward: Balance Badge.",
            33, setOf(288, 203, 264, 289)),
        boss("legacy.boss.winona", 5, "Winona — Fortree Gym", "Fortree City",
            "Flying specialist. Electric, Ice, and Rock moves work; her ace is part Dragon.",
            "Team: Tropius Lv.36, Swellow Lv.37, Pelipper Lv.36, Skarmory Lv.37, Altaria Lv.38 (ace). Level cap: Lv.38. Reward: Feather Badge.",
            38, setOf(357, 277, 279, 227, 334)),
        boss("legacy.boss.tate_liza", 6, "Tate & Liza — Mossdeep Gym", "Mossdeep City",
            "Psychic duo in a double battle with a full team of six. Dark and Ghost moves are your widest coverage.",
            "Team: Claydol Lv.44, Xatu Lv.44, Medicham Lv.43, Chimecho Lv.43, Lunatone Lv.45, Solrock Lv.45 (aces). Level cap: Lv.45. Reward: Mind Badge.",
            45, setOf(344, 178, 308, 358, 337, 338))
    )

    private fun legacyLateBosses() = listOf(
        boss("legacy.boss.wallace", 7, "Wallace — Sootopolis Gym", "Sootopolis City",
            "Water specialist with an ice-floor puzzle. Electric covers most of his team, but one member ignores it.",
            "Team: Tentacruel Lv.49, Masquerain Lv.48, Whiscash Lv.49 (Water/Ground, immune to Electric), Ludicolo Lv.50, Milotic Lv.51 (ace). Level cap: Lv.51. Reward: Rain Badge.",
            51, setOf(73, 284, 340, 272, 350)),
        boss("legacy.boss.league", null, "Elite Four & Champion", "Ever Grande City",
            "Five battles back to back: Dark, Ghost, Ice, Dragon, then a Steel-focused Champion. Each member brings off-type cover, so pack variety and healing.",
            "Sidney (Dark, ace Absol Lv.53), Phoebe (Ghost, ace Dusclops Lv.54), Glacia (Ice, ace Walrein Lv.55), Drake (Dragon, ace Salamence Lv.56), Champion Steven (ace Metagross Lv.58; also Skarmory, Claydol, Aggron, Cradily, Armaldo). Level cap: Lv.58.",
            58, setOf(359, 356, 365, 373, 376, 227, 344, 306, 346, 348), isLeague = true)
    )

    private fun legacyEvolutions() = listOf(
        evo("legacy.evo.ralts", "Ralts", 280, LEVEL,
            "Ralts → Kirlia at Lv.16 → Gardevoir at Lv.30.", setOf(281, 282)),
        evo("legacy.evo.trapinch", "Trapinch", 328, LEVEL,
            "Trapinch → Vibrava at Lv.32 → Flygon at Lv.42.", setOf(329, 330)),
        evo("legacy.evo.bagon", "Bagon", 371, LEVEL,
            "Bagon → Shelgon at Lv.30 → Salamence at Lv.50. Bagon appears in Meteor Falls from the first room.", setOf(372, 373)),
        evo("legacy.evo.beldum", "Beldum", 374, LEVEL,
            "Beldum → Metang at Lv.20 → Metagross at Lv.45. Beldum can be caught in Steven's room in Granite Cave.", setOf(375, 376)),
        evo("legacy.evo.snorunt", "Snorunt", 361, LEVEL,
            "Snorunt → Glalie at Lv.36.", setOf(362)),
        evo("legacy.evo.clamperl", "Clamperl", 366, "Evolution item",
            "Use a DeepSeaTooth on Clamperl → Huntail, or a DeepSeaScale → Gorebyss. No trade needed.", setOf(367, 368)),
        evo("legacy.evo.kadabra", "Kadabra", 64, LEVEL,
            "Abra → Kadabra at Lv.16 → Alakazam at Lv.42. No trade needed.", setOf(63, 65)),
        evo("legacy.evo.machoke", "Machoke", 67, LEVEL,
            "Machop → Machoke at Lv.28 → Machamp at Lv.38. No trade needed.", setOf(66, 68)),
        evo("legacy.evo.graveler", "Graveler", 75, LEVEL,
            "Geodude → Graveler at Lv.25 → Golem at Lv.38. No trade needed.", setOf(74, 76)),
        evo("legacy.evo.haunter", "Haunter", 93, LEVEL,
            "Gastly → Haunter at Lv.25 → Gengar at Lv.42. No trade needed.", setOf(92, 94)),
        evo("legacy.evo.aron", "Aron", 304, LEVEL,
            "Aron → Lairon at Lv.28 → Aggron at Lv.42.", setOf(305, 306)),
        evo("legacy.evo.golbat", "Golbat", 42, FRIENDSHIP,
            "Zubat → Golbat at Lv.22. Golbat evolves into Crobat on level-up with high friendship.", setOf(41, 169))
    )

    private fun legacyTips() = listOf(
        tip("legacy.tip.no_trade", "No-trade evolutions",
            "You don't need a link partner to finish evolution lines here.",
            "Species that evolved by plain trade now evolve by level. Species that needed a held item now evolve when you use that item on them: King's Rock, Metal Coat, Dragon Scale, Up-Grade, DeepSeaTooth, or DeepSeaScale."),
        tip("legacy.tip.weather", "Weather hits differently",
            "Two weather conditions protect certain types more than they do in Emerald.",
            "A sandstorm raises the Special Defense of Rock types, and hail raises the Defense of Ice types. Plan around it against weather teams.")
    )

    // ---------------------------------------------------------------------------------------------
    // Emerald Kaizo: no public source, so no rosters, encounters or evolution levels are claimed
    // ---------------------------------------------------------------------------------------------

    private const val KAIZO_NOTE =
        "Emerald Kaizo changes trainers, encounters, and maps and publishes no source, so this card is a general reference. Check the hack's own documentation for exact details."

    private const val KAIZO_CAP_NOTE =
        "The cap is the community Nuzlocke convention, not an in-game limit."

    fun emeraldKaizo(): List<GuideEntry> = kaizoAreas() + kaizoBosses() + kaizoEvolutions() + kaizoTips()

    private fun kaizoAreas(): List<GuideEntry> {
        fun place(id: String, title: String, hint: String, answer: String) =
            area("kaizo.here.$id", title, GuideEntryKind.AREA_ITEMS, hint, "$answer $KAIZO_NOTE")
        return listOf(
            place("littleroot", "Littleroot Town",
                "The professor is in trouble just north of town; his bag holds your first partner.",
                "Rescue Prof. Birch on Route 101 to choose a starter. Think about the whole run, not just the first Gym."),
            place("petalburg", "Petalburg City",
                "Your father's Gym is here, but he won't battle you yet.",
                "In Emerald's story, Norman only accepts a challenge after four badges."),
            place("rustboro", "Rustboro City",
                "First Gym. Expect a full, well-planned team instead of a warm-up.",
                "The Rock Gym awards the Stone Badge. In Emerald, a resident here gives HM01 Cut."),
            place("dewford", "Dewford Town",
                "A small island with the second Gym and a cave to deliver a letter to.",
                "The Fighting Gym awards the Knuckle Badge. In Emerald, Steven waits in Granite Cave."),
            place("mauville", "Mauville City",
                "Third Gym and a crossroads for the whole region.",
                "The Electric Gym awards the Dynamo Badge. In Emerald, a resident here gives HM06 Rock Smash."),
            place("lavaridge", "Lavaridge Town",
                "Hot springs and a Fire Gym. The jump in difficulty here is steep.",
                "The Fire Gym awards the Heat Badge. Restock before you climb."),
            place("fortree", "Fortree City",
                "A treetop city. Something may block the Gym entrance.",
                "The Flying Gym awards the Feather Badge. In Emerald, Steven's Devon Scope on Route 120 clears the way."),
            place("mossdeep", "Mossdeep City",
                "A two-leader Gym and the way underwater.",
                "The Psychic Gym is a double battle for the Mind Badge. In Emerald, Steven gives HM08 Dive here."),
            place("sootopolis", "Sootopolis City",
                "Reached from below the sea. The last Gym waits here.",
                "The Water Gym awards the Rain Badge.")
        )
    }

    private fun kaizoBosses(): List<GuideEntry> {
        fun gym(id: String, badge: Int, title: String, city: String, hint: String, cap: Int, reward: String) =
            boss("kaizo.boss.$id", badge, title, city, hint,
                "Level cap: Lv.$cap. Reward: $reward. $KAIZO_CAP_NOTE $KAIZO_NOTE", cap, emptySet())
        return listOf(
            gym("roxanne", 0, "Roxanne — Rustboro Gym", "Rustboro City",
                "Rock specialist in Emerald. Plan for cover against Water and Grass.", 15, "Stone Badge"),
            gym("brawly", 1, "Brawly — Dewford Gym", "Dewford Town",
                "Fighting specialist in Emerald. Don't lean on a single Flying or Psychic type.", 19, "Knuckle Badge"),
            gym("wattson", 2, "Wattson — Mauville Gym", "Mauville City",
                "Electric specialist in Emerald. A Ground type helps, but expect an answer to it.", 29, "Dynamo Badge"),
            gym("flannery", 3, "Flannery — Lavaridge Gym", "Lavaridge Town",
                "Fire specialist in Emerald. Bring more than one kind of super-effective move.", 42, "Heat Badge"),
            gym("norman", 4, "Norman — Petalburg Gym", "Petalburg City",
                "Normal specialist in Emerald — your father. Watch for hard hitters.", 48, "Balance Badge"),
            gym("winona", 5, "Winona — Fortree Gym", "Fortree City",
                "Flying specialist in Emerald. Electric, Ice, and Rock moves are the usual starting point.", 55, "Feather Badge"),
            gym("tate_liza", 6, "Tate & Liza — Mossdeep Gym", "Mossdeep City",
                "Psychic duo in a double battle. Build a pair that works together.", 70, "Mind Badge"),
            gym("sootopolis", 7, "Sootopolis Gym", "Sootopolis City",
                "Water specialist in Emerald. Electric and Grass alone may not be enough.", 77, "Rain Badge"),
            boss("kaizo.boss.league", null, "Pokémon League", "Ever Grande City",
                "Five battles back to back. Bring a full, varied team and every healing plan the rules allow.",
                "Emerald's order is Dark, Ghost, Ice, Dragon, then the Champion. No reliable level cap is known for this stage. $KAIZO_NOTE",
                null, emptySet(), isLeague = true)
        )
    }

    private fun kaizoEvolutions(): List<GuideEntry> {
        fun starter(id: String, species: String, dex: Int, chain: String, evolved: Set<Int>) =
            evo("kaizo.evo.$id", species, dex, LEVEL, "Emerald's method: $chain. $KAIZO_NOTE", evolved)
        fun trade(id: String, species: String, dex: Int, evolved: String, evolvedDex: Int) =
            evo("kaizo.evo.$id", species, dex, TRADE,
                "Emerald's method: $species → $evolved when traded. Players report that this hack replaces trades with a level or a stone. $KAIZO_NOTE",
                setOf(evolvedDex))
        return listOf(
            starter("treecko", "Treecko", 252, "Grovyle at Lv.16, Sceptile at Lv.36", setOf(253, 254)),
            starter("torchic", "Torchic", 255, "Combusken at Lv.16, Blaziken at Lv.36", setOf(256, 257)),
            starter("mudkip", "Mudkip", 258, "Marshtomp at Lv.16, Swampert at Lv.36", setOf(259, 260)),
            trade("kadabra", "Kadabra", 64, "Alakazam", 65),
            trade("machoke", "Machoke", 67, "Machamp", 68),
            trade("graveler", "Graveler", 75, "Golem", 76),
            trade("haunter", "Haunter", 93, "Gengar", 94)
        )
    }

    private fun kaizoTips() = listOf(
        tip("kaizo.tip.disclaimer", "About this guide",
            "This guide is hint-first and intentionally general for Emerald Kaizo.", KAIZO_NOTE),
        tip("kaizo.tip.items", "Items in battle",
            "Don't count on healing your way through a fight.",
            "Players report that items can't be used from the Bag during battles, so held items and recovery moves matter more. $KAIZO_NOTE"),
        tip("kaizo.tip.scout", "Scout before you commit",
            "Vanilla knowledge can hurt you here.",
            "Expect familiar trainers to carry cover for their weaknesses. Save before each Gym, look at the first matchup, and rebuild if you need to. $KAIZO_NOTE")
    )
}
