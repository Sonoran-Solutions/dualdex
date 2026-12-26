package com.dualdex.pokemon.nds

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType

/** Diamond, Pearl, Platinum, HeartGold and SoulSilver: species 1..493, moves 1..467, abilities 1..123. */
object Gen4DataPack : NdsDataPack(
    id = "nds_gen4",
    generation = 4,
    speciesCount = 493,
    moveCount = 467,
    abilityCount = 123,
    typeFixes = Gen4Tables.typeFixes,
    statFixes = Gen4Tables.statFixes,
    moveFixes = Gen4Tables.moveFixes,
    heldItems = Gen4Tables.heldItems
)

internal object Gen4Tables {
    /** Species that became part Fairy in Gen 6. */
    val typeFixes: Map<Int, Pair<PokemonType, PokemonType?>> = mapOf(
        35 to (PokemonType.NORMAL to null), // Clefairy
        36 to (PokemonType.NORMAL to null), // Clefable
        39 to (PokemonType.NORMAL to null), // Jigglypuff
        40 to (PokemonType.NORMAL to null), // Wigglytuff
        122 to (PokemonType.PSYCHIC to null), // Mr. Mime
        173 to (PokemonType.NORMAL to null), // Cleffa
        174 to (PokemonType.NORMAL to null), // Igglybuff
        175 to (PokemonType.NORMAL to null), // Togepi
        176 to (PokemonType.NORMAL to PokemonType.FLYING), // Togetic
        183 to (PokemonType.WATER to null), // Marill
        184 to (PokemonType.WATER to null), // Azumarill
        209 to (PokemonType.NORMAL to null), // Snubbull
        210 to (PokemonType.NORMAL to null), // Granbull
        280 to (PokemonType.PSYCHIC to null), // Ralts
        281 to (PokemonType.PSYCHIC to null), // Kirlia
        282 to (PokemonType.PSYCHIC to null), // Gardevoir
        298 to (PokemonType.NORMAL to null), // Azurill
        303 to (PokemonType.STEEL to null), // Mawile
        439 to (PokemonType.PSYCHIC to null), // Mime Jr.
        468 to (PokemonType.NORMAL to PokemonType.FLYING) // Togekiss
    )

    /** Base stats raised in Gen 6 or 7: hp, atk, def, spa, spd, spe. */
    val statFixes: Map<Int, IntArray> = mapOf(
        12 to intArrayOf(60, 45, 50, 80, 80, 70), // Butterfree
        15 to intArrayOf(65, 80, 40, 45, 80, 75), // Beedrill
        18 to intArrayOf(83, 80, 75, 70, 70, 91), // Pidgeot
        24 to intArrayOf(60, 85, 69, 65, 79, 80), // Arbok
        25 to intArrayOf(35, 55, 30, 50, 40, 90), // Pikachu
        26 to intArrayOf(60, 90, 55, 90, 80, 100), // Raichu
        31 to intArrayOf(90, 82, 87, 75, 85, 76), // Nidoqueen
        34 to intArrayOf(81, 92, 77, 85, 75, 85), // Nidoking
        36 to intArrayOf(95, 70, 73, 85, 90, 60), // Clefable
        40 to intArrayOf(140, 70, 45, 75, 50, 45), // Wigglytuff
        45 to intArrayOf(75, 80, 85, 100, 90, 50), // Vileplume
        51 to intArrayOf(35, 80, 50, 50, 70, 120), // Dugtrio
        62 to intArrayOf(90, 85, 95, 70, 90, 70), // Poliwrath
        65 to intArrayOf(55, 50, 45, 135, 85, 120), // Alakazam
        71 to intArrayOf(80, 105, 65, 100, 60, 70), // Victreebel
        76 to intArrayOf(80, 110, 130, 55, 65, 45), // Golem
        83 to intArrayOf(52, 65, 55, 58, 62, 60), // Farfetch’d
        85 to intArrayOf(60, 110, 70, 60, 60, 100), // Dodrio
        101 to intArrayOf(60, 50, 70, 80, 80, 140), // Electrode
        103 to intArrayOf(95, 95, 85, 125, 65, 55), // Exeggutor
        164 to intArrayOf(100, 50, 50, 76, 96, 70), // Noctowl
        168 to intArrayOf(70, 90, 70, 60, 60, 40), // Ariados
        181 to intArrayOf(90, 75, 75, 115, 90, 55), // Ampharos
        182 to intArrayOf(75, 80, 85, 90, 100, 50), // Bellossom
        184 to intArrayOf(100, 50, 80, 50, 80, 50), // Azumarill
        189 to intArrayOf(75, 55, 70, 55, 85, 110), // Jumpluff
        211 to intArrayOf(65, 95, 75, 55, 55, 85), // Qwilfish
        219 to intArrayOf(50, 50, 120, 80, 80, 30), // Magcargo
        222 to intArrayOf(55, 55, 85, 65, 85, 35), // Corsola
        226 to intArrayOf(65, 40, 70, 80, 140, 70), // Mantine
        267 to intArrayOf(60, 70, 50, 90, 50, 65), // Beautifly
        277 to intArrayOf(60, 85, 60, 50, 50, 125), // Swellow
        279 to intArrayOf(60, 50, 100, 85, 70, 65), // Pelipper
        284 to intArrayOf(70, 60, 62, 80, 82, 60), // Masquerain
        295 to intArrayOf(104, 91, 63, 91, 63, 68), // Exploud
        301 to intArrayOf(70, 65, 65, 55, 55, 70), // Delcatty
        313 to intArrayOf(65, 73, 55, 47, 75, 85), // Volbeat
        314 to intArrayOf(65, 47, 55, 73, 75, 85), // Illumise
        337 to intArrayOf(70, 55, 65, 95, 85, 70), // Lunatone
        338 to intArrayOf(70, 95, 85, 55, 65, 70), // Solrock
        358 to intArrayOf(65, 50, 70, 95, 80, 65), // Chimecho
        398 to intArrayOf(85, 120, 70, 50, 50, 100), // Staraptor
        407 to intArrayOf(60, 70, 55, 125, 105, 90), // Roserade
        488 to intArrayOf(120, 70, 120, 75, 130, 85) // Cresselia
    )

    val moveFixes: Map<Int, NdsMoveFix> = mapOf(
        22 to NdsMoveFix(PokemonType.GRASS, MoveCategory.PHYSICAL, 35), // Vine Whip
        26 to NdsMoveFix(PokemonType.FIGHTING, MoveCategory.PHYSICAL, 85), // Jump Kick
        33 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 35), // Tackle
        37 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 90), // Thrash
        42 to NdsMoveFix(PokemonType.BUG, MoveCategory.PHYSICAL, 14), // Pin Missile
        53 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 95), // Flamethrower
        56 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 120), // Hydro Pump
        57 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 95), // Surf
        58 to NdsMoveFix(PokemonType.ICE, MoveCategory.SPECIAL, 95), // Ice Beam
        59 to NdsMoveFix(PokemonType.ICE, MoveCategory.SPECIAL, 120), // Blizzard
        80 to NdsMoveFix(PokemonType.GRASS, MoveCategory.SPECIAL, 90), // Petal Dance
        83 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 15), // Fire Spin
        85 to NdsMoveFix(PokemonType.ELECTRIC, MoveCategory.SPECIAL, 95), // Thunderbolt
        87 to NdsMoveFix(PokemonType.ELECTRIC, MoveCategory.SPECIAL, 120), // Thunder
        122 to NdsMoveFix(PokemonType.GHOST, MoveCategory.PHYSICAL, 20), // Lick
        123 to NdsMoveFix(PokemonType.POISON, MoveCategory.SPECIAL, 20), // Smog
        126 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 120), // Fire Blast
        130 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 100), // Skull Bash
        136 to NdsMoveFix(PokemonType.FIGHTING, MoveCategory.PHYSICAL, 100), // High Jump Kick
        141 to NdsMoveFix(PokemonType.BUG, MoveCategory.PHYSICAL, 20), // Leech Life
        145 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 20), // Bubble
        152 to NdsMoveFix(PokemonType.WATER, MoveCategory.PHYSICAL, 90), // Crabhammer
        168 to NdsMoveFix(PokemonType.DARK, MoveCategory.PHYSICAL, 40), // Thief
        173 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.SPECIAL, 40), // Snore
        186 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.STATUS, 0), // Sweet Kiss
        202 to NdsMoveFix(PokemonType.GRASS, MoveCategory.SPECIAL, 60), // Giga Drain
        204 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.STATUS, 0), // Charm
        210 to NdsMoveFix(PokemonType.BUG, MoveCategory.PHYSICAL, 10), // Fury Cutter
        229 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 20), // Rapid Spin
        236 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.STATUS, 0), // Moonlight
        248 to NdsMoveFix(PokemonType.PSYCHIC, MoveCategory.SPECIAL, 80), // Future Sight
        250 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 15), // Whirlpool
        251 to NdsMoveFix(PokemonType.DARK, MoveCategory.PHYSICAL, 10), // Beat Up
        253 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.SPECIAL, 50), // Uproar
        257 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 100), // Heat Wave
        265 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 60), // Smelling Salts
        282 to NdsMoveFix(PokemonType.DARK, MoveCategory.PHYSICAL, 20), // Knock Off
        295 to NdsMoveFix(PokemonType.PSYCHIC, MoveCategory.SPECIAL, 70), // Luster Purge
        296 to NdsMoveFix(PokemonType.PSYCHIC, MoveCategory.SPECIAL, 70), // Mist Ball
        309 to NdsMoveFix(PokemonType.STEEL, MoveCategory.PHYSICAL, 100), // Meteor Mash
        314 to NdsMoveFix(PokemonType.FLYING, MoveCategory.SPECIAL, 55), // Air Cutter
        315 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 140), // Overheat
        317 to NdsMoveFix(PokemonType.ROCK, MoveCategory.PHYSICAL, 50), // Rock Tomb
        328 to NdsMoveFix(PokemonType.GROUND, MoveCategory.PHYSICAL, 15), // Sand Tomb
        330 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 95), // Muddy Water
        331 to NdsMoveFix(PokemonType.GRASS, MoveCategory.PHYSICAL, 10), // Bullet Seed
        333 to NdsMoveFix(PokemonType.ICE, MoveCategory.PHYSICAL, 10), // Icicle Spear
        343 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 40), // Covet
        353 to NdsMoveFix(PokemonType.STEEL, MoveCategory.SPECIAL, 120), // Doom Desire
        358 to NdsMoveFix(PokemonType.FIGHTING, MoveCategory.PHYSICAL, 60), // Wake-Up Slap
        364 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 50), // Feint
        372 to NdsMoveFix(PokemonType.DARK, MoveCategory.PHYSICAL, 50), // Assurance
        387 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 130), // Last Resort
        389 to NdsMoveFix(PokemonType.DARK, MoveCategory.PHYSICAL, 80), // Sucker Punch
        396 to NdsMoveFix(PokemonType.FIGHTING, MoveCategory.SPECIAL, 90), // Aura Sphere
        406 to NdsMoveFix(PokemonType.DRAGON, MoveCategory.SPECIAL, 90), // Dragon Pulse
        408 to NdsMoveFix(PokemonType.ROCK, MoveCategory.SPECIAL, 70), // Power Gem
        409 to NdsMoveFix(PokemonType.FIGHTING, MoveCategory.PHYSICAL, 60), // Drain Punch
        412 to NdsMoveFix(PokemonType.GRASS, MoveCategory.SPECIAL, 80), // Energy Ball
        434 to NdsMoveFix(PokemonType.DRAGON, MoveCategory.SPECIAL, 140), // Draco Meteor
        437 to NdsMoveFix(PokemonType.GRASS, MoveCategory.SPECIAL, 140), // Leaf Storm
        448 to NdsMoveFix(PokemonType.FLYING, MoveCategory.SPECIAL, 60), // Chatter
        463 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 120) // Magma Storm
    )

    private val berries = listOf(
        "Cheri", "Chesto", "Pecha", "Rawst", "Aspear", "Leppa", "Oran", "Persim", "Lum", "Sitrus", "Figy",
        "Wiki", "Mago", "Aguav", "Iapapa", "Razz", "Bluk", "Nanab", "Wepear", "Pinap", "Pomeg", "Kelpsy",
        "Qualot", "Hondew", "Grepa", "Tamato", "Cornn", "Magost", "Rabuta", "Nomel", "Spelon", "Pamtre",
        "Watmel", "Durin", "Belue", "Occa", "Passho", "Wacan", "Rindo", "Yache", "Chople", "Kebia",
        "Shuca", "Coba", "Payapa", "Tanga", "Charti", "Kasib", "Haban", "Colbur", "Babiri", "Chilan",
        "Liechi", "Ganlon", "Salac", "Petaya", "Apicot", "Lansat", "Starf", "Enigma", "Micle", "Custap",
        "Jaboca", "Rowap"
    )

    /** Item IDs 213..327, contiguous. */
    private val battleItems = listOf(
        "Bright Powder", "White Herb", "Macho Brace", "Exp. Share", "Quick Claw", "Soothe Bell",
        "Mental Herb", "Choice Band", "King's Rock", "Silver Powder", "Amulet Coin", "Cleanse Tag",
        "Soul Dew", "Deep Sea Tooth", "Deep Sea Scale", "Smoke Ball", "Everstone", "Focus Band",
        "Lucky Egg", "Scope Lens", "Metal Coat", "Leftovers", "Dragon Scale", "Light Ball", "Soft Sand",
        "Hard Stone", "Miracle Seed", "Black Glasses", "Black Belt", "Magnet", "Mystic Water",
        "Sharp Beak", "Poison Barb", "Never-Melt Ice", "Spell Tag", "Twisted Spoon", "Charcoal",
        "Dragon Fang", "Silk Scarf", "Up-Grade", "Shell Bell", "Sea Incense", "Lax Incense", "Lucky Punch",
        "Metal Powder", "Thick Club", "Stick", "Red Scarf", "Blue Scarf", "Pink Scarf", "Green Scarf",
        "Yellow Scarf", "Wide Lens", "Muscle Band", "Wise Glasses", "Expert Belt", "Light Clay",
        "Life Orb", "Power Herb", "Toxic Orb", "Flame Orb", "Quick Powder", "Focus Sash", "Zoom Lens",
        "Metronome", "Iron Ball", "Lagging Tail", "Destiny Knot", "Black Sludge", "Icy Rock",
        "Smooth Rock", "Heat Rock", "Damp Rock", "Grip Claw", "Choice Scarf", "Sticky Barb",
        "Power Bracer", "Power Belt", "Power Lens", "Power Band", "Power Anklet", "Power Weight",
        "Shed Shell", "Big Root", "Choice Specs", "Flame Plate", "Splash Plate", "Zap Plate",
        "Meadow Plate", "Icicle Plate", "Fist Plate", "Toxic Plate", "Earth Plate", "Sky Plate",
        "Mind Plate", "Insect Plate", "Stone Plate", "Spooky Plate", "Draco Plate", "Dread Plate",
        "Iron Plate", "Odd Incense", "Rock Incense", "Full Incense", "Wave Incense", "Rose Incense",
        "Luck Incense", "Pure Incense", "Protector", "Electirizer", "Magmarizer", "Dubious Disc",
        "Reaper Cloth", "Razor Claw", "Razor Fang"
    )

    val heldItems: Map<Int, String> = buildMap {
        put(112, "Griseous Orb")
        put(135, "Adamant Orb")
        put(136, "Lustrous Orb")
        berries.forEachIndexed { i, name -> put(149 + i, "$name Berry") }
        battleItems.forEachIndexed { i, name -> put(213 + i, name) }
    }
}
