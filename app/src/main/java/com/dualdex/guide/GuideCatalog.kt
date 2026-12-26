package com.dualdex.guide

import com.dualdex.pokemon.RuntimeRomTableReader

/**
 * Clean-room progression catalogs for Gen III, [GuideCatalogVariants] and [NdsGuideCatalog].
 *
 * All text is original, concise reference metadata written for DualDex; nothing is copied from
 * game scripts, ROM data dumps, or third-party guides. Hints stay spoiler-light (type specialty,
 * method kind, where to look); answers carry the exact facts.
 *
 * Catalogs are keyed by the exact `(profileId, gameId)` pair from `assets/profiles/<id>.json`.
 * Anything else (ROM hacks without a catalog of their own, mismatched game ids) gets none, so a
 * FireRed guide can never surface on Ghost Grey, nor a Platinum guide on Renegade Platinum. Having a
 * catalog does not make a profile verified; [supportedCatalogFor] still hides it until the ROM is.
 */
object GuideCatalog {
    const val FIRERED_PROFILE_ID = "vanilla_firered"
    const val FIRERED_GAME_ID = 2
    const val EMERALD_PROFILE_ID = "vanilla_emerald"
    const val EMERALD_GAME_ID = 1
    const val HNS_PROFILE_ID = "heart_and_soul"
    /** Matches `heart_and_soul.json` and `CompanionViewModel.HNS_GAME_ID` (6 is Ghost Grey). */
    const val HNS_GAME_ID = 8
    const val LEAFGREEN_PROFILE_ID = "vanilla_leafgreen"
    const val LEAFGREEN_GAME_ID = 3
    const val RUBY_PROFILE_ID = "vanilla_ruby"
    const val RUBY_GAME_ID = 4
    const val SAPPHIRE_PROFILE_ID = "vanilla_sapphire"
    const val SAPPHIRE_GAME_ID = 5
    const val EMERALD_LEGACY_PROFILE_ID = "emerald_legacy"
    const val EMERALD_LEGACY_GAME_ID = 11
    const val EMERALD_KAIZO_PROFILE_ID = "emerald_kaizo"
    const val EMERALD_KAIZO_GAME_ID = 12

    /** Exact-pair lookup; `null` means no guide exists for this profile. */
    fun catalogFor(profileId: String, gameId: Int): List<GuideEntry>? = when {
        profileId == FIRERED_PROFILE_ID && gameId == FIRERED_GAME_ID -> fireRed
        profileId == EMERALD_PROFILE_ID && gameId == EMERALD_GAME_ID -> emerald
        profileId == HNS_PROFILE_ID && gameId == HNS_GAME_ID -> heartAndSoul
        profileId == LEAFGREEN_PROFILE_ID && gameId == LEAFGREEN_GAME_ID -> leafGreen
        profileId == RUBY_PROFILE_ID && gameId == RUBY_GAME_ID -> ruby
        profileId == SAPPHIRE_PROFILE_ID && gameId == SAPPHIRE_GAME_ID -> sapphire
        profileId == EMERALD_LEGACY_PROFILE_ID && gameId == EMERALD_LEGACY_GAME_ID -> emeraldLegacy
        profileId == EMERALD_KAIZO_PROFILE_ID && gameId == EMERALD_KAIZO_GAME_ID -> emeraldKaizo
        else -> NdsGuideCatalog.catalogFor(profileId, gameId)
    }

    /**
     * National Dex number for a raw party species ID, the only ID domain the catalogs use.
     *
     * Retail Gen III games and the in-place Emerald hacks store internal species rows (Torchic is
     * row 280, which is Ralts' National Dex number). Heart & Soul already stores National Dex IDs.
     * `null` for empty rows and for games without a catalog, whose ID domain is not established here.
     */
    fun nationalDexForRomSpecies(gameId: Int, romSpeciesId: Int): Int? = when (gameId) {
        FIRERED_GAME_ID, LEAFGREEN_GAME_ID, EMERALD_GAME_ID, RUBY_GAME_ID, SAPPHIRE_GAME_ID,
        EMERALD_LEGACY_GAME_ID, EMERALD_KAIZO_GAME_ID ->
            RuntimeRomTableReader.GEN3_INTERNAL_TO_NATIONAL_DEX[romSpeciesId]
        HNS_GAME_ID -> romSpeciesId.takeIf { it > 0 }
        else -> null
    }

    /**
     * Level caps in the order the bosses are fought, League and other checkpoints included. Empty when
     * [catalogFor] has no catalog for the pair.
     */
    fun levelCapsFor(profileId: String, gameId: Int): List<BossLevelCap> =
        catalogFor(profileId, gameId).orEmpty().mapNotNull { entry ->
            val cap = entry.levelCap ?: return@mapNotNull null
            BossLevelCap(entry.id, entry.title, entry.badgeIndex, cap, NdsGuideCatalog.levelCapNote(profileId))
        }

    val fireRed: List<GuideEntry> by lazy { fireRedEntries() }
    val emerald: List<GuideEntry> by lazy { emeraldEntries() }
    val heartAndSoul: List<GuideEntry> by lazy { heartAndSoulEntries() }
    val leafGreen: List<GuideEntry> by lazy { GuideCatalogVariants.leafGreen() }
    val ruby: List<GuideEntry> by lazy { GuideCatalogVariants.ruby() }
    val sapphire: List<GuideEntry> by lazy { GuideCatalogVariants.sapphire() }
    val emeraldLegacy: List<GuideEntry> by lazy { GuideCatalogVariants.emeraldLegacy() }
    val emeraldKaizo: List<GuideEntry> by lazy { GuideCatalogVariants.emeraldKaizo() }

    // ---------------------------------------------------------------------------------------------
    // Builders
    // ---------------------------------------------------------------------------------------------

    internal fun area(
        id: String,
        title: String,
        kind: GuideEntryKind,
        hint: String,
        answer: String,
        areas: Set<String> = setOf(title),
        spoilers: Set<Int> = emptySet()
    ) = GuideEntry(id, GuidePage.HERE, kind, title, hint, answer, areaNames = areas, spoilerSpeciesDexIds = spoilers)

    internal fun boss(
        id: String,
        badgeIndex: Int?,
        title: String,
        area: String?,
        hint: String,
        answer: String,
        levelCap: Int?,
        spoilers: Set<Int>,
        isLeague: Boolean = false
    ) = GuideEntry(
        id, GuidePage.NEXT_BOSS, GuideEntryKind.BOSS, title, hint, answer,
        areaNames = setOfNotNull(area), badgeIndex = badgeIndex, levelCap = levelCap,
        spoilerSpeciesDexIds = spoilers, isLeagueMilestone = isLeague
    )

    internal fun evo(
        id: String,
        species: String,
        dex: Int,
        method: String,
        answer: String,
        spoilers: Set<Int>
    ) = GuideEntry(
        id, GuidePage.EVOLUTIONS, GuideEntryKind.EVOLUTION, species, method, answer,
        requiredSpeciesDex = dex, spoilerSpeciesDexIds = spoilers
    )

    internal fun tip(id: String, title: String, hint: String, answer: String, spoilers: Set<Int> = emptySet()) =
        GuideEntry(id, GuidePage.TIPS, GuideEntryKind.TIP, title, hint, answer, spoilerSpeciesDexIds = spoilers)

    internal const val STONE = "Evolution stone"
    internal const val LEVEL = "Level-up"
    internal const val FRIENDSHIP = "Friendship"
    internal const val TRADE = "Link trade"

    // ---------------------------------------------------------------------------------------------
    // FireRed (Gen III Kanto)
    // ---------------------------------------------------------------------------------------------

    private fun fireRedEntries(): List<GuideEntry> = listOf(
        // HERE
        area("frlg.here.pallet", "Pallet Town", GuideEntryKind.AREA_GIFTS,
            "Your first partner waits in the lab; an errand from the next town unlocks the Pokédex.",
            "Pick Bulbasaur, Charmander, or Squirtle from Prof. Oak. Bring Oak's Parcel back from the Viridian Poké Mart to receive the Pokédex and Poké Balls.",
            spoilers = setOf(1, 4, 7)),
        area("frlg.here.route1", "Route 1", GuideEntryKind.AREA_ENCOUNTERS,
            "Only two common species live in the grass here; a shop clerk hands out a freebie.",
            "Wild: Pidgey and Rattata. A Poké Mart employee on the route gives a free Potion.",
            spoilers = setOf(16, 19)),
        area("frlg.here.viridian", "Viridian City", GuideEntryKind.AREA_ITEMS,
            "Check the Poké Mart first. The Gym here is not your first one.",
            "The Poké Mart gives Oak's Parcel to deliver. Viridian Gym stays locked until late game: it is the eighth Gym. Watching the old man's catching demo leads to the Teachy TV."),
        area("frlg.here.viridian_forest", "Viridian Forest", GuideEntryKind.AREA_ENCOUNTERS,
            "Mostly Bug types, plus a rare Electric catch worth hunting.",
            "Wild: Caterpie, Metapod, Weedle, Kakuna, and a rare Pikachu (about 5%). Bug Catchers are good early XP.",
            spoilers = setOf(10, 11, 13, 14, 25)),
        area("frlg.here.pewter", "Pewter City", GuideEntryKind.AREA_ITEMS,
            "First Gym. Win it, then head for the east exit for a speed upgrade.",
            "Brock's Rock Gym awards the Boulder Badge. Afterwards Prof. Oak's aide near the east exit gives the Running Shoes. The Museum is optional."),
        area("frlg.here.mt_moon", "Mt. Moon", GuideEntryKind.AREA_GIFTS,
            "A cave with a rare catch, a valuable stone, and a one-of-two fossil choice.",
            "Wild: Zubat, Geodude, Paras, and rare Clefairy. A Moon Stone is on the floor. At the end, choose the Dome Fossil (Kabuto) or Helix Fossil (Omanyte); revive it at the Cinnabar Lab. The Route 4 Pokémon Center sells a Magikarp.",
            areas = setOf("Mt. Moon", "Route 4"),
            spoilers = setOf(41, 74, 46, 35, 140, 138, 129)),
        area("frlg.here.cerulean", "Cerulean City", GuideEntryKind.AREA_ITEMS,
            "Second Gym, a bridge challenge to the north, and a tech-savvy friend past it.",
            "Misty's Water Gym awards the Cascade Badge. Clear Nugget Bridge (Route 24) for a Nugget, then help Bill on Route 25 to get the S.S. Ticket. The bike shop needs a voucher from Vermilion.",
            areas = setOf("Cerulean City", "Route 24", "Route 25")),
        area("frlg.here.vermilion", "Vermilion City", GuideEntryKind.AREA_ITEMS,
            "A port town: a ship to board, a fan club to visit, and a Gym behind a small tree.",
            "Board the S.S. Anne with the S.S. Ticket. The Pokémon Fan Club chairman gives the Bike Voucher. Lt. Surge's Electric Gym needs Cut to reach. The Pokémon Center hands out the VS Seeker."),
        area("frlg.here.ss_anne", "S.S. Anne", GuideEntryKind.AREA_ITEMS,
            "Explore the cabins for XP and visit the captain before the ship leaves.",
            "The seasick captain gives HM01 Cut. Expect a rival battle near his cabin. The ship departs once you leave."),
        area("frlg.here.rock_tunnel", "Rock Tunnel", GuideEntryKind.AREA_ENCOUNTERS,
            "Pitch dark: bring a light source from an aide who rewards Pokédex progress.",
            "HM05 Flash comes from Prof. Oak's aide in the Route 2 gate once you own 10 species. Wild: Zubat, Geodude, Machop, Onix.",
            spoilers = setOf(41, 74, 66, 95)),
        area("frlg.here.celadon", "Celadon City", GuideEntryKind.AREA_GIFTS,
            "A big shopping city: stones, a hidden base under the arcade, and a gift in a back room.",
            "Erika's Grass Gym awards the Rainbow Badge. The Department Store sells evolution stones and TMs. The Rocket Hideout under the Game Corner holds the Silph Scope. A free Eevee waits behind Celadon Mansion. An old woman in the Mansion gives Tea for the Saffron guards.",
            spoilers = setOf(133)),
        area("frlg.here.lavender", "Lavender Town", GuideEntryKind.AREA_ITEMS,
            "The tower here hides something you can't identify without a special scope.",
            "Use the Silph Scope in Pokémon Tower, then rescue Mr. Fuji at the top for the Poké Flute, which wakes the sleeping Snorlax on Routes 12 and 16.",
            spoilers = setOf(143)),
        area("frlg.here.saffron", "Saffron City", GuideEntryKind.AREA_GIFTS,
            "Thirsty guards block the gates. Inside, a corporate tower hides great prizes.",
            "Give the guards Tea from Celadon. Clear Silph Co. for a Lapras gift and the Master Ball. The Fighting Dojo offers Hitmonlee or Hitmonchan. Sabrina's Psychic Gym awards the Marsh Badge.",
            spoilers = setOf(131, 106, 107)),
        area("frlg.here.fuchsia", "Fuchsia City", GuideEntryKind.AREA_ITEMS,
            "The Safari Zone hides two field moves' worth of rewards.",
            "In the Safari Zone, find the Secret House for HM03 Surf and the Gold Teeth. Return the teeth to the Warden for HM04 Strength. Koga's Poison Gym awards the Soul Badge.",
            areas = setOf("Fuchsia City", "Safari Zone")),
        area("frlg.here.cinnabar", "Cinnabar Island", GuideEntryKind.AREA_ITEMS,
            "The Gym is locked; the key is somewhere in the burned-out mansion. The lab revives fossils.",
            "Find the Secret Key in the Pokémon Mansion to open Blaine's Fire Gym (Volcano Badge). The lab revives your fossil. Afterwards, Bill takes you to the Sevii Islands."),
        area("frlg.here.victory_road", "Victory Road", GuideEntryKind.AREA_ENCOUNTERS,
            "Badge gates come first, then boulder puzzles that need a field move.",
            "Route 23 checks all eight badges. Inside, use Strength on the boulder switches. Wild: Machop/Machoke, Geodude, Onix, Marowak, Arbok, Zubat/Golbat.",
            areas = setOf("Victory Road", "Route 23"),
            spoilers = setOf(66, 67, 74, 95, 105, 24, 41, 42)),

        // NEXT BOSS
        boss("frlg.boss.brock", 0, "Brock — Pewter Gym", "Pewter City",
            "Rock specialist. Water or Grass moves hit hard; avoid relying on Normal or Fire attacks.",
            "Team: Geodude Lv.12, Onix Lv.14 (ace). Level cap: Lv.14. Reward: Boulder Badge.",
            14, setOf(74, 95)),
        boss("frlg.boss.misty", 1, "Misty — Cerulean Gym", "Cerulean City",
            "Water specialist. Bring Electric or Grass; her ace is fast and can heal itself.",
            "Team: Staryu Lv.18, Starmie Lv.21 (ace). Level cap: Lv.21. Reward: Cascade Badge.",
            21, setOf(120, 121)),
        boss("frlg.boss.surge", 2, "Lt. Surge — Vermilion Gym", "Vermilion City",
            "Electric specialist. A Ground type ignores his best attacks.",
            "Team: Voltorb Lv.21, Pikachu Lv.18, Raichu Lv.24 (ace). Level cap: Lv.24. Reward: Thunder Badge.",
            24, setOf(100, 25, 26)),
        boss("frlg.boss.erika", 3, "Erika — Celadon Gym", "Celadon City",
            "Grass specialist. Fire, Flying, Ice, and Poison all work; expect sleep and status moves.",
            "Team: Victreebel Lv.29, Tangela Lv.24, Vileplume Lv.29 (ace). Level cap: Lv.29. Reward: Rainbow Badge.",
            29, setOf(71, 114, 45)),
        boss("frlg.boss.koga", 4, "Koga — Fuchsia Gym", "Fuchsia City",
            "Poison specialist with an invisible-wall maze. Psychic and Ground moves excel; pack Antidotes.",
            "Team: Koffing Lv.37, Muk Lv.39, Koffing Lv.37, Weezing Lv.43 (ace). Level cap: Lv.43. Reward: Soul Badge.",
            43, setOf(109, 89, 110)),
        boss("frlg.boss.sabrina", 5, "Sabrina — Saffron Gym", "Saffron City",
            "Psychic specialist behind a teleport-pad maze. Bug and Ghost moves help; bulk up Special Defense.",
            "Team: Kadabra Lv.38, Mr. Mime Lv.37, Venomoth Lv.38, Alakazam Lv.43 (ace). Level cap: Lv.43. Reward: Marsh Badge.",
            43, setOf(64, 122, 49, 65)),
        boss("frlg.boss.blaine", 6, "Blaine — Cinnabar Gym", "Cinnabar Island",
            "Fire specialist with a quiz door gauntlet. Water, Ground, and Rock moves win.",
            "Team: Growlithe Lv.42, Ponyta Lv.40, Rapidash Lv.42, Arcanine Lv.47 (ace). Level cap: Lv.47. Reward: Volcano Badge.",
            47, setOf(58, 77, 78, 59)),
        boss("frlg.boss.giovanni", 7, "Giovanni — Viridian Gym", "Viridian City",
            "Ground specialist and a familiar villain. Water, Grass, and Ice moves cover his whole team.",
            "Team: Rhyhorn Lv.45, Dugtrio Lv.42, Nidoqueen Lv.44, Nidoking Lv.45, Rhyhorn Lv.50 (ace). Level cap: Lv.50. Reward: Earth Badge.",
            50, setOf(111, 51, 31, 34)),
        boss("frlg.boss.league", null, "Elite Four & Champion", "Indigo Plateau",
            "Five battles in a row with no healing trips: Ice, Fighting, Ghost, Dragon, then your rival. Stock Full Restores and Revives.",
            "Lorelei (Ice, ace Lapras Lv.54), Bruno (Fighting, ace Machamp Lv.56), Agatha (Ghost, ace Gengar Lv.58), Lance (Dragon, ace Dragonite Lv.60), then the Champion rival whose ace is the starter that beats yours, Lv.63. Level cap: Lv.63.",
            63, setOf(131, 68, 94, 149), isLeague = true),

        // EVOLUTIONS
        evo("frlg.evo.bulbasaur", "Bulbasaur", 1, LEVEL,
            "Bulbasaur → Ivysaur at Lv.16 → Venusaur at Lv.32.", setOf(2, 3)),
        evo("frlg.evo.charmander", "Charmander", 4, LEVEL,
            "Charmander → Charmeleon at Lv.16 → Charizard at Lv.36.", setOf(5, 6)),
        evo("frlg.evo.squirtle", "Squirtle", 7, LEVEL,
            "Squirtle → Wartortle at Lv.16 → Blastoise at Lv.36.", setOf(8, 9)),
        evo("frlg.evo.pikachu", "Pikachu", 25, STONE,
            "Use a Thunder Stone on Pikachu to get Raichu. Stones are sold in the Celadon Department Store.", setOf(26)),
        evo("frlg.evo.eevee", "Eevee", 133, STONE,
            "Water Stone → Vaporeon, Thunder Stone → Jolteon, Fire Stone → Flareon. FireRed has no clock, so the day/night forms are not available here.",
            setOf(134, 135, 136)),
        evo("frlg.evo.kadabra", "Kadabra", 64, TRADE,
            "Abra → Kadabra at Lv.16. Kadabra evolves into Alakazam when traded.", setOf(63, 65)),
        evo("frlg.evo.haunter", "Haunter", 93, TRADE,
            "Gastly → Haunter at Lv.25. Haunter evolves into Gengar when traded.", setOf(92, 94)),
        evo("frlg.evo.machoke", "Machoke", 67, TRADE,
            "Machop → Machoke at Lv.28. Machoke evolves into Machamp when traded.", setOf(66, 68)),
        evo("frlg.evo.graveler", "Graveler", 75, TRADE,
            "Geodude → Graveler at Lv.25. Graveler evolves into Golem when traded.", setOf(74, 76)),
        evo("frlg.evo.magikarp", "Magikarp", 129, LEVEL,
            "Magikarp → Gyarados at Lv.20. Keep it in the party with an Exp. Share or switch it in early.", setOf(130)),
        evo("frlg.evo.golbat", "Golbat", 42, FRIENDSHIP,
            "Zubat → Golbat at Lv.22. Golbat evolves into Crobat on level-up with high friendship, but only once you have the National Dex.", setOf(41, 169)),
        evo("frlg.evo.chansey", "Chansey", 113, FRIENDSHIP,
            "Chansey evolves into Blissey on level-up with high friendship, but only once you have the National Dex.", setOf(242)),

        // TIPS
        tip("frlg.tip.vs_seeker", "VS Seeker",
            "A key item lets you rematch trainers you've already beaten.",
            "Get the VS Seeker in the Vermilion City Pokémon Center. Use it near beaten trainers; it recharges as you walk."),
        tip("frlg.tip.move_reminder", "Move Reminder",
            "Forgotten moves can be relearned on one of the Sevii Islands.",
            "The Move Maniac on Two Island reteaches a forgotten move in exchange for a Big Mushroom or two Tiny Mushrooms."),
        tip("frlg.tip.fame_checker", "Fame Checker",
            "A key item that collects facts about notable trainers.",
            "Open the Fame Checker to reread what you've learned about Gym Leaders and other famous people, including their specialties."),
        tip("frlg.tip.checkpoints", "Silph Scope & Poké Flute",
            "Two key items gate the mid-game; get them in order.",
            "Silph Scope (Rocket Hideout, Celadon) → identify the ghost in Pokémon Tower → rescue Mr. Fuji → Poké Flute → wake Snorlax on Routes 12/16 to reach Fuchsia.")
    )

    // ---------------------------------------------------------------------------------------------
    // Emerald (Gen III Hoenn)
    // ---------------------------------------------------------------------------------------------

    private fun emeraldEntries(): List<GuideEntry> = listOf(
        // HERE
        area("em.here.littleroot", "Littleroot Town", GuideEntryKind.AREA_GIFTS,
            "The professor is in trouble just north of town; his bag holds your first partner.",
            "Rescue Prof. Birch on Route 101 by choosing Treecko, Torchic, or Mudkip from his bag. After beating your rival on Route 103, return to the lab for the Pokédex.",
            spoilers = setOf(252, 255, 258)),
        area("em.here.routes_101_103", "Route 101–103", GuideEntryKind.AREA_ENCOUNTERS,
            "Common early species, plus a rare Psychic type on the route west of Oldale.",
            "Wild: Poochyena, Zigzagoon, Wurmple on Route 101; a rare Ralts on Route 102; Wingull on Route 103.",
            areas = setOf("Route 101", "Route 102", "Route 103"),
            spoilers = setOf(261, 263, 265, 280, 278)),
        area("em.here.petalburg", "Petalburg City", GuideEntryKind.AREA_ITEMS,
            "Your father's Gym is here, but he won't battle you yet.",
            "Norman's Normal Gym is the fifth Gym; he only accepts a challenge after four badges. He also asks you to escort Wally while he catches his first Pokémon."),
        area("em.here.petalburg_woods", "Petalburg Woods", GuideEntryKind.AREA_ENCOUNTERS,
            "A forest with a future Fighting type and a lazy Normal type. Someone needs help.",
            "Wild: Shroomish, Slakoth, Wurmple and its cocoons. Defeat the Team Aqua grunt bothering the Devon researcher for a Great Ball. A girl near the exit gives a Miracle Seed.",
            spoilers = setOf(285, 287, 265)),
        area("em.here.rustboro", "Rustboro City", GuideEntryKind.AREA_ITEMS,
            "First Gym. Win it to unlock a tree-clearing HM from a local resident.",
            "Roxanne's Rock Gym awards the Stone Badge. The Cutter's house gives HM01 Cut. Recovering the Devon Goods earns the PokéNav and an errand to Dewford and Slateport."),
        area("em.here.dewford", "Dewford Town", GuideEntryKind.AREA_ITEMS,
            "A small island with a Gym, a fishing gift, and a cave to deliver a letter to.",
            "Brawly's Fighting Gym awards the Knuckle Badge. A fisherman gives the Old Rod. Take the letter into Granite Cave."),
        area("em.here.granite_cave", "Granite Cave", GuideEntryKind.AREA_ENCOUNTERS,
            "Dark lower floors. Someone at the entrance can help you see.",
            "A hiker at the entrance gives HM05 Flash. Deliver the letter to Steven deep inside for TM47 Steel Wing. Wild includes Zubat, Makuhita, Abra, Geodude, Aron.",
            spoilers = setOf(41, 296, 63, 74, 304)),
        area("em.here.slateport", "Slateport City", GuideEntryKind.AREA_ITEMS,
            "A port with a museum where your Devon errand ends.",
            "Deliver the Devon Goods to Captain Stern at the Oceanic Museum (Team Aqua shows up). The market sells useful items."),
        area("em.here.mauville", "Mauville City", GuideEntryKind.AREA_ITEMS,
            "Third Gym, a free bike, and a field move for breaking rocks.",
            "Wattson's Electric Gym awards the Dynamo Badge. Rydel's Cycles gives a free Mach or Acro Bike. A resident gives HM06 Rock Smash."),
        area("em.here.lavaridge", "Lavaridge Town", GuideEntryKind.AREA_GIFTS,
            "Hot springs, a Fire Gym, and a free Egg from a local.",
            "Flannery's Fire Gym awards the Heat Badge. An old woman by the hot springs gives a Wynaut Egg. Your rival gives the Go-Goggles afterwards for the desert.",
            spoilers = setOf(360)),
        area("em.here.fortree", "Fortree City", GuideEntryKind.AREA_ITEMS,
            "A treetop city. Something invisible blocks the Gym entrance.",
            "Winona's Flying Gym awards the Feather Badge. Get the Devon Scope from Steven on Route 120 to reveal the hidden Kecleon blocking the Gym.",
            spoilers = setOf(352)),
        area("em.here.lilycove", "Lilycove City", GuideEntryKind.AREA_ITEMS,
            "The biggest store in Hoenn, the Contest Hall, and a villain base by the sea.",
            "The Department Store sells TMs and battle items. The Contest Hall hosts all contest ranks. Team Aqua's Hideout is reached by Surf from the east shore."),
        area("em.here.mossdeep", "Mossdeep City", GuideEntryKind.AREA_ITEMS,
            "A two-leader Gym, a space center, and a field move for going underwater.",
            "Tate & Liza's Psychic Gym (double battle) awards the Mind Badge. Steven gives HM08 Dive. A fisherman's house gives the Super Rod."),
        area("em.here.sootopolis", "Sootopolis City", GuideEntryKind.AREA_ITEMS,
            "Reached from below the sea. The final Gym opens after a weather crisis.",
            "Dive under Route 126 to enter. After the legendary crisis is resolved, Wallace gives HM07 Waterfall and Juan's Water Gym awards the Rain Badge."),
        area("em.here.victory_road", "Victory Road", GuideEntryKind.AREA_ENCOUNTERS,
            "Bring every field move. A familiar face waits at the entrance.",
            "Needs Waterfall, Strength, and Rock Smash (Flash helps). Your friend Wally challenges you inside.",
            areas = setOf("Victory Road", "Ever Grande City")),

        // NEXT BOSS
        boss("em.boss.roxanne", 0, "Roxanne — Rustboro Gym", "Rustboro City",
            "Rock specialist. Water, Grass, Fighting, and Steel moves are all strong.",
            "Team: Geodude Lv.12, Geodude Lv.12, Nosepass Lv.15 (ace). Level cap: Lv.15. Reward: Stone Badge.",
            15, setOf(74, 299)),
        boss("em.boss.brawly", 1, "Brawly — Dewford Gym", "Dewford Town",
            "Fighting specialist in a dark Gym. Flying and Psychic moves shine.",
            "Team: Machop Lv.16, Meditite Lv.16, Makuhita Lv.19 (ace). Level cap: Lv.19. Reward: Knuckle Badge.",
            19, setOf(66, 307, 296)),
        boss("em.boss.wattson", 2, "Wattson — Mauville Gym", "Mauville City",
            "Electric specialist. Ground types are immune to his main attacks.",
            "Team: Voltorb Lv.20, Electrike Lv.20, Magneton Lv.22, Manectric Lv.24 (ace). Level cap: Lv.24. Reward: Dynamo Badge.",
            24, setOf(100, 309, 82, 310)),
        boss("em.boss.flannery", 3, "Flannery — Lavaridge Gym", "Lavaridge Town",
            "Fire specialist; expect sunny-day style pressure. Water, Ground, and Rock moves win.",
            "Team: Numel Lv.24, Slugma Lv.24, Camerupt Lv.26, Torkoal Lv.29 (ace). Level cap: Lv.29. Reward: Heat Badge.",
            29, setOf(322, 218, 323, 324)),
        boss("em.boss.norman", 4, "Norman — Petalburg Gym", "Petalburg City",
            "Normal specialist — your father. Fighting moves help; his ace hits extremely hard but loafs every other turn.",
            "Team: Spinda Lv.27, Vigoroth Lv.27, Linoone Lv.29, Slaking Lv.31 (ace). Level cap: Lv.31. Reward: Balance Badge.",
            31, setOf(327, 288, 264, 289)),
        boss("em.boss.winona", 5, "Winona — Fortree Gym", "Fortree City",
            "Flying specialist. Electric, Ice, and Rock moves work; her ace is part Dragon.",
            "Team: Swablu Lv.29, Tropius Lv.29, Pelipper Lv.30, Skarmory Lv.31, Altaria Lv.33 (ace). Level cap: Lv.33. Reward: Feather Badge.",
            33, setOf(333, 357, 279, 227, 334)),
        boss("em.boss.tate_liza", 6, "Tate & Liza — Mossdeep Gym", "Mossdeep City",
            "Psychic duo in a double battle. Dark, Ghost, Water, and Grass moves cover their team.",
            "Team: Claydol Lv.41, Xatu Lv.41, Lunatone Lv.42, Solrock Lv.42 (aces). Level cap: Lv.42. Reward: Mind Badge.",
            42, setOf(344, 178, 337, 338)),
        boss("em.boss.juan", 7, "Juan — Sootopolis Gym", "Sootopolis City",
            "Water specialist with an ice-floor puzzle. Electric and Grass help, but his ace resists both.",
            "Team: Luvdisc Lv.41, Whiscash Lv.41, Sealeo Lv.43, Crawdaunt Lv.43, Kingdra Lv.46 (ace; weak only to Dragon). Level cap: Lv.46. Reward: Rain Badge.",
            46, setOf(370, 340, 364, 342, 230)),
        boss("em.boss.league", null, "Elite Four & Champion Wallace", "Ever Grande City",
            "Five battles back to back: Dark, Ghost, Ice, Dragon, then a Water-focused Champion. Bring Electric and Grass coverage and plenty of healing.",
            "Sidney (Dark, ace Absol Lv.49), Phoebe (Ghost, ace Dusclops Lv.51), Glacia (Ice, ace Walrein Lv.53), Drake (Dragon, ace Salamence Lv.55), Champion Wallace (ace Milotic Lv.58; also Wailord, Tentacruel, Ludicolo, Whiscash, Gyarados). Level cap: Lv.58.",
            58, setOf(359, 356, 365, 373, 350, 321, 73, 272, 340, 130), isLeague = true),

        // EVOLUTIONS
        evo("em.evo.treecko", "Treecko", 252, LEVEL,
            "Treecko → Grovyle at Lv.16 → Sceptile at Lv.36.", setOf(253, 254)),
        evo("em.evo.torchic", "Torchic", 255, LEVEL,
            "Torchic → Combusken at Lv.16 → Blaziken at Lv.36.", setOf(256, 257)),
        evo("em.evo.mudkip", "Mudkip", 258, LEVEL,
            "Mudkip → Marshtomp at Lv.16 → Swampert at Lv.36.", setOf(259, 260)),
        evo("em.evo.ralts", "Ralts", 280, LEVEL,
            "Ralts → Kirlia at Lv.20 → Gardevoir at Lv.30.", setOf(281, 282)),
        evo("em.evo.shroomish", "Shroomish", 285, LEVEL,
            "Shroomish → Breloom at Lv.23 (gains the Fighting type).", setOf(286)),
        evo("em.evo.slakoth", "Slakoth", 287, LEVEL,
            "Slakoth → Vigoroth at Lv.18 → Slaking at Lv.36 (Truant ability).", setOf(288, 289)),
        evo("em.evo.trapinch", "Trapinch", 328, LEVEL,
            "Trapinch → Vibrava at Lv.35 → Flygon at Lv.45.", setOf(329, 330)),
        evo("em.evo.feebas", "Feebas", 349, LEVEL,
            "Raise Feebas's Beauty condition with Pokéblocks, then level it up to evolve into Milotic. Feebas only bites on a few water tiles of Route 119.",
            setOf(350)),
        evo("em.evo.bagon", "Bagon", 371, LEVEL,
            "Bagon → Shelgon at Lv.30 → Salamence at Lv.50. Bagon lives deep in Meteor Falls (needs Waterfall).", setOf(372, 373)),
        evo("em.evo.beldum", "Beldum", 374, LEVEL,
            "Beldum → Metang at Lv.20 → Metagross at Lv.45. Beldum is a post-game gift at Steven's house in Mossdeep.", setOf(375, 376)),
        evo("em.evo.snorunt", "Snorunt", 361, LEVEL,
            "Snorunt → Glalie at Lv.42. Found in Shoal Cave.", setOf(362)),
        evo("em.evo.clamperl", "Clamperl", 366, TRADE,
            "Trade Clamperl holding a DeepSeaTooth → Huntail, or holding a DeepSeaScale → Gorebyss.", setOf(367, 368)),

        // TIPS
        tip("em.tip.match_call", "Match Call",
            "Your PokéNav can keep in touch with trainers you've beaten.",
            "Trainers registered in Match Call phone you when they want a rematch; their teams grow stronger over time."),
        tip("em.tip.bikes", "Mach vs Acro Bike",
            "Two bikes, different terrain. You can swap them for free.",
            "The Mach Bike climbs sandy slopes and crosses cracked floors (Sky Pillar, Granite Cave). The Acro Bike hops and rides thin white rails. Swap any time at Rydel's Cycles in Mauville."),
        tip("em.tip.mirage_tower", "Mirage Tower",
            "A structure appears in the desert. You'll need eye protection to reach it.",
            "With the Go-Goggles, cross the Route 111 desert to Mirage Tower and choose the Root Fossil (Lileep) or Claw Fossil (Anorith). The tower collapses afterwards, so the other fossil is gone. Devon in Rustboro revives it."),
        tip("em.tip.rayquaza", "Sky Pillar",
            "A tall ruin off Route 131 plays a role in the story and again after the League.",
            "You wake Rayquaza at Sky Pillar during the story. After becoming Champion, return with the Mach Bike to cross the cracked floors and catch it at the top (Lv.70).")
    )

    // ---------------------------------------------------------------------------------------------
    // Heart & Soul 2.0.5 (Johto on pokeemerald-expansion)
    // ---------------------------------------------------------------------------------------------

    private const val HNS_DISCLAIMER =
        "H&S 2.0.5 rebalances trainers and adds QoL changes; this card is a general reference. Check the in-game level cap or the H&S documentation for exact teams and levels."

    private const val HNS_AREA_NOTE = "(HGSS-based reference; H&S 2.0.5 may differ.)"

    private fun heartAndSoulEntries(): List<GuideEntry> = listOf(
        // HERE
        area("hns.here.new_bark", "New Bark Town", GuideEntryKind.AREA_GIFTS,
            "Your first partner comes from the local professor's lab.",
            "Choose Chikorita, Cyndaquil, or Totodile from Prof. Elm, then run his errand to Mr. Pokémon's house north of Cherrygrove. $HNS_AREA_NOTE",
            spoilers = setOf(152, 155, 158)),
        area("hns.here.cherrygrove", "Cherrygrove City", GuideEntryKind.AREA_ITEMS,
            "A friendly local shows you around; the errand continues north.",
            "The old guide shows you the town's facilities. Mr. Pokémon (Route 30) hands over a mysterious Egg for Prof. Elm, and your rival appears on the way back. $HNS_AREA_NOTE"),
        area("hns.here.violet", "Violet City", GuideEntryKind.AREA_GIFTS,
            "First Gym, a training tower, and the professor's aide with a gift.",
            "Falkner's Flying Gym awards the Zephyr Badge. Elm's aide at the Pokémon Center gives the Egg (it hatches into Togepi). A local offers an in-game trade. $HNS_AREA_NOTE",
            spoilers = setOf(175)),
        area("hns.here.sprout_tower", "Sprout Tower", GuideEntryKind.AREA_ENCOUNTERS,
            "A swaying tower of monks; clearing it is good prep for the Gym.",
            "Sage trainers favor Bellsprout. The Elder at the top awards HM05 Flash. $HNS_AREA_NOTE",
            spoilers = setOf(69)),
        area("hns.here.azalea", "Azalea Town", GuideEntryKind.AREA_ITEMS,
            "A Bug Gym, a well with a villain problem, and a craftsman who makes special balls.",
            "Clear the Slowpoke Well to unlock Bugsy's Bug Gym (Hive Badge). Kurt turns Apricorns into special Poké Balls. In Ilex Forest, help the charcoal makers for HM01 Cut. $HNS_AREA_NOTE",
            areas = setOf("Azalea Town", "Slowpoke Well", "Ilex Forest"),
            spoilers = setOf(79)),
        area("hns.here.goldenrod", "Goldenrod City", GuideEntryKind.AREA_GIFTS,
            "The biggest city: a free bike, a tough Gym, and a gift from a famous researcher.",
            "Whitney's Normal Gym awards the Plain Badge. The Bike Shop lends a free Bicycle. Bill gives an Eevee. The Flower Shop gives the SquirtBottle after Whitney (for the odd tree on Route 36). $HNS_AREA_NOTE",
            spoilers = setOf(133, 185)),
        area("hns.here.ecruteak", "Ecruteak City", GuideEntryKind.AREA_ITEMS,
            "History city: a burned tower, a dance theater, and a Ghost Gym.",
            "Explore the Burned Tower (rival battle, legendary beasts) before Morty's Ghost Gym (Fog Badge). Beat the Kimono Girls at the Dance Theater for HM03 Surf. $HNS_AREA_NOTE",
            areas = setOf("Ecruteak City", "Burned Tower")),
        area("hns.here.olivine", "Olivine City", GuideEntryKind.AREA_ITEMS,
            "The Gym Leader is busy at the lighthouse caring for a sick Pokémon.",
            "Jasmine stays at the Lighthouse until you fetch medicine from Cianwood. A sailor in the café gives HM04 Strength. $HNS_AREA_NOTE",
            areas = setOf("Olivine City", "Olivine Lighthouse")),
        area("hns.here.cianwood", "Cianwood City", GuideEntryKind.AREA_ITEMS,
            "Across the sea: a Fighting Gym, a pharmacy, and a flight HM.",
            "Chuck's Fighting Gym awards the Storm Badge. The pharmacy gives the SecretPotion for Olivine's lighthouse. Chuck's wife gives HM02 Fly. $HNS_AREA_NOTE"),
        area("hns.here.mahogany", "Mahogany Town", GuideEntryKind.AREA_ITEMS,
            "The Gym won't open until a suspicious shop and a disturbed lake are dealt with.",
            "Investigate the Lake of Rage, then clear the hideout under the souvenir shop with Lance. He gives HM06 Whirlpool and Pryce's Ice Gym (Glacier Badge) opens. $HNS_AREA_NOTE",
            areas = setOf("Mahogany Town", "Lake of Rage")),
        area("hns.here.blackthorn", "Blackthorn City", GuideEntryKind.AREA_GIFTS,
            "The last Johto Gym, a dragon-clan test, and a gift for good answers.",
            "Clair's Dragon Gym; finish the Dragon's Den test to receive the Rising Badge. The Elder may give a Dratini based on your answers. HM07 Waterfall is in the Ice Path on the way here. $HNS_AREA_NOTE",
            areas = setOf("Blackthorn City", "Dragon's Den", "Ice Path"),
            spoilers = setOf(147)),

        // NEXT BOSS (levels intentionally omitted; see HNS_DISCLAIMER)
        boss("hns.boss.falkner", 0, "Falkner — Violet Gym", "Violet City",
            "Flying specialist. Rock, Electric, and Ice moves work well.",
            "Signature ace: Pidgeotto. Rock or Electric types make this fight easy. Reward: Zephyr Badge. $HNS_DISCLAIMER",
            null, setOf(17)),
        boss("hns.boss.bugsy", 1, "Bugsy — Azalea Gym", "Azalea Town",
            "Bug specialist. Fire, Flying, and Rock moves are strongest.",
            "Signature ace: Scyther, a fast hard hitter. Reward: Hive Badge. $HNS_DISCLAIMER",
            null, setOf(123)),
        boss("hns.boss.whitney", 2, "Whitney — Goldenrod Gym", "Goldenrod City",
            "Normal specialist known as a wall for new players. Bring Fighting moves and a plan for a snowballing attack.",
            "Signature ace: Miltank (Rollout, healing, Attract). Fighting types and Rock/Steel walls help. Reward: Plain Badge. $HNS_DISCLAIMER",
            null, setOf(241)),
        boss("hns.boss.morty", 3, "Morty — Ecruteak Gym", "Ecruteak City",
            "Ghost specialist. Normal and Fighting moves can't hit Ghost types; use Dark or Ghost moves.",
            "Signature ace: Gengar (sleep and Ghost/Poison attacks). Reward: Fog Badge. $HNS_DISCLAIMER",
            null, setOf(94)),
        boss("hns.boss.chuck", 4, "Chuck — Cianwood Gym", "Cianwood City",
            "Fighting specialist. Flying and Psychic moves excel.",
            "Signature ace: Poliwrath (Water/Fighting; Grass, Electric, Flying, and Psychic all work). Reward: Storm Badge. $HNS_DISCLAIMER",
            null, setOf(62)),
        boss("hns.boss.jasmine", 5, "Jasmine — Olivine Gym", "Olivine City",
            "Steel specialist. Fire, Fighting, and Ground moves are strongest.",
            "Signature ace: Steelix (very high Defense; use special Fire or Water attacks, or strong Ground moves). Reward: Mineral Badge. $HNS_DISCLAIMER",
            null, setOf(208)),
        boss("hns.boss.pryce", 6, "Pryce — Mahogany Gym", "Mahogany Town",
            "Ice specialist on a slippery floor. Fire, Fighting, Rock, and Steel moves help.",
            "Signature ace: Piloswine (Ice/Ground; Water, Grass, Fire, Fighting, and Steel all work). Reward: Glacier Badge. $HNS_DISCLAIMER",
            null, setOf(221)),
        boss("hns.boss.clair", 7, "Clair — Blackthorn Gym", "Blackthorn City",
            "Dragon specialist. Ice and Dragon moves are your main answers; her ace resists most else.",
            "Signature ace: Kingdra (Water/Dragon). Finish the Dragon's Den test to collect the Rising Badge. $HNS_DISCLAIMER",
            null, setOf(230)),
        boss("hns.boss.league", null, "Johto League", "Indigo Plateau",
            "Five battles in a row: Psychic, Poison, Fighting, Dark, then a Dragon Champion. Ice moves and healing items are key.",
            "Will (Psychic), Koga (Poison), Bruno (Fighting), Karen (Dark), then Champion Lance with several Dragonite. $HNS_DISCLAIMER",
            null, setOf(149), isLeague = true),
        boss("hns.boss.kanto", null, "Kanto post-game", null,
            "After the League, a second region opens with eight more Gyms and a legendary final challenge.",
            "Sail to Kanto, earn its eight badges, then challenge Red atop Mt. Silver. Expect the hardest fights in the game. $HNS_DISCLAIMER",
            null, emptySet()),

        // EVOLUTIONS (H&S replaces link-trade evolutions with local methods; exact triggers vary)
        evo("hns.evo.eevee", "Eevee", 133, FRIENDSHIP,
            "High friendship + level-up by day → Espeon; at night → Umbreon. Stones give the other Eeveelutions.",
            setOf(196, 197)),
        evo("hns.evo.togepi", "Togepi", 175, FRIENDSHIP,
            "Togepi → Togetic with high friendship on level-up. Togetic → Togekiss with a Shiny Stone (Gen IV+ rule; depends on the stone being available).",
            setOf(176, 468)),
        evo("hns.evo.scyther", "Scyther", 123, TRADE,
            "Vanilla: trade holding a Metal Coat → Scizor. H&S 2.0.5 replaces trade evolutions with a local method — usually level-up while holding the same item; confirm in the H&S evolution docs.",
            setOf(212)),
        evo("hns.evo.onix", "Onix", 95, TRADE,
            "Vanilla: trade holding a Metal Coat → Steelix. H&S 2.0.5 uses a local, no-trade method — usually level-up while holding the item; confirm in the H&S evolution docs.",
            setOf(208)),
        evo("hns.evo.porygon", "Porygon", 137, TRADE,
            "Vanilla: trade holding an Up-Grade → Porygon2; Porygon2 holding a Dubious Disc → Porygon-Z. H&S 2.0.5 uses local methods for both; confirm in the H&S evolution docs.",
            setOf(233, 474)),
        evo("hns.evo.slowpoke", "Slowpoke", 79, LEVEL,
            "Slowpoke → Slowbro at Lv.37. Vanilla Slowking needs a trade holding a King's Rock; H&S 2.0.5 uses a local method — confirm in the H&S evolution docs.",
            setOf(80, 199)),
        evo("hns.evo.seadra", "Seadra", 117, TRADE,
            "Horsea → Seadra at Lv.32. Vanilla Kingdra needs a trade holding a Dragon Scale; H&S 2.0.5 uses a local method — confirm in the H&S evolution docs.",
            setOf(116, 230)),
        evo("hns.evo.poliwhirl", "Poliwhirl", 61, STONE,
            "Poliwag → Poliwhirl at Lv.25. Water Stone → Poliwrath. Vanilla Politoed needs a trade holding a King's Rock; H&S 2.0.5 uses a local method — confirm in the H&S evolution docs.",
            setOf(60, 62, 186)),

        // TIPS
        tip("hns.tip.disclaimer", "About this guide",
            "This guide is hint-first and intentionally general for H&S.",
            HNS_DISCLAIMER),
        tip("hns.tip.trade_evolutions", "No-trade evolutions",
            "You don't need a link partner to finish evolution lines in H&S.",
            "H&S 2.0.5 replaces link-trade evolutions with local methods (typically a level or level-up while holding the vanilla trade item). Exact triggers vary per species — check the H&S Evolution & Breeding docs."),
        tip("hns.tip.apricorns", "Apricorn Balls",
            "Fruit from route trees can become special Poké Balls.",
            "Pick Apricorns from trees along Johto routes and bring them to Kurt in Azalea Town to craft specialty balls."),
        tip("hns.tip.day_night", "Day & night",
            "Some evolutions and encounters depend on the time of day.",
            "Espeon/Umbreon and some wild encounters depend on the clock. If something is missing, try again at a different time of day.")
    )
}
