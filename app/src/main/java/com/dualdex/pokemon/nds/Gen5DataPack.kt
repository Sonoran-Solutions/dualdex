package com.dualdex.pokemon.nds

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType

/** Black, White, Black 2 and White 2: species 1..649, moves 1..559, abilities 1..164. */
object Gen5DataPack : NdsDataPack(
    id = "nds_gen5",
    generation = 5,
    speciesCount = 649,
    moveCount = 559,
    abilityCount = 164,
    typeFixes = Gen4Tables.typeFixes + Gen5Tables.typeFixes,
    statFixes = Gen4Tables.statFixes + Gen5Tables.statFixes,
    moveFixes = Gen5Tables.moveFixes,
    heldItems = Gen4Tables.heldItems + Gen5Tables.heldItems
)

private object Gen5Tables {
    val typeFixes: Map<Int, Pair<PokemonType, PokemonType?>> = mapOf(
        546 to (PokemonType.GRASS to null), // Cottonee
        547 to (PokemonType.GRASS to null) // Whimsicott
    )

    /** Base stats raised in Gen 6 or 7: hp, atk, def, spa, spd, spe. */
    val statFixes: Map<Int, IntArray> = mapOf(
        508 to intArrayOf(85, 100, 90, 45, 90, 80), // Stoutland
        521 to intArrayOf(80, 105, 80, 65, 55, 93), // Unfezant
        526 to intArrayOf(85, 135, 130, 60, 70, 25), // Gigalith
        527 to intArrayOf(55, 45, 43, 55, 43, 72), // Woobat
        537 to intArrayOf(105, 85, 75, 85, 75, 74), // Seismitoad
        542 to intArrayOf(75, 103, 80, 70, 70, 92), // Leavanny
        545 to intArrayOf(60, 90, 89, 55, 69, 112), // Scolipede
        553 to intArrayOf(95, 117, 70, 65, 70, 92), // Krookodile
        558 to intArrayOf(70, 95, 125, 65, 75, 45), // Crustle
        614 to intArrayOf(95, 110, 80, 70, 80, 50), // Beartic
        615 to intArrayOf(70, 50, 30, 95, 135, 105) // Cryogonal
    )

    val moveFixes: Map<Int, NdsMoveFix> = mapOf(
        22 to NdsMoveFix(PokemonType.GRASS, MoveCategory.PHYSICAL, 35), // Vine Whip
        33 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 50), // Tackle
        42 to NdsMoveFix(PokemonType.BUG, MoveCategory.PHYSICAL, 14), // Pin Missile
        53 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 95), // Flamethrower
        56 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 120), // Hydro Pump
        57 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 95), // Surf
        58 to NdsMoveFix(PokemonType.ICE, MoveCategory.SPECIAL, 95), // Ice Beam
        59 to NdsMoveFix(PokemonType.ICE, MoveCategory.SPECIAL, 120), // Blizzard
        85 to NdsMoveFix(PokemonType.ELECTRIC, MoveCategory.SPECIAL, 95), // Thunderbolt
        87 to NdsMoveFix(PokemonType.ELECTRIC, MoveCategory.SPECIAL, 120), // Thunder
        122 to NdsMoveFix(PokemonType.GHOST, MoveCategory.PHYSICAL, 20), // Lick
        123 to NdsMoveFix(PokemonType.POISON, MoveCategory.SPECIAL, 20), // Smog
        126 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 120), // Fire Blast
        130 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 100), // Skull Bash
        141 to NdsMoveFix(PokemonType.BUG, MoveCategory.PHYSICAL, 20), // Leech Life
        145 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 20), // Bubble
        152 to NdsMoveFix(PokemonType.WATER, MoveCategory.PHYSICAL, 90), // Crabhammer
        168 to NdsMoveFix(PokemonType.DARK, MoveCategory.PHYSICAL, 40), // Thief
        173 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.SPECIAL, 40), // Snore
        186 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.STATUS, 0), // Sweet Kiss
        204 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.STATUS, 0), // Charm
        210 to NdsMoveFix(PokemonType.BUG, MoveCategory.PHYSICAL, 20), // Fury Cutter
        229 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 20), // Rapid Spin
        236 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.STATUS, 0), // Moonlight
        248 to NdsMoveFix(PokemonType.PSYCHIC, MoveCategory.SPECIAL, 100), // Future Sight
        257 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 100), // Heat Wave
        265 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.PHYSICAL, 60), // Smelling Salts
        282 to NdsMoveFix(PokemonType.DARK, MoveCategory.PHYSICAL, 20), // Knock Off
        295 to NdsMoveFix(PokemonType.PSYCHIC, MoveCategory.SPECIAL, 70), // Luster Purge
        296 to NdsMoveFix(PokemonType.PSYCHIC, MoveCategory.SPECIAL, 70), // Mist Ball
        309 to NdsMoveFix(PokemonType.STEEL, MoveCategory.PHYSICAL, 100), // Meteor Mash
        314 to NdsMoveFix(PokemonType.FLYING, MoveCategory.SPECIAL, 55), // Air Cutter
        315 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 140), // Overheat
        317 to NdsMoveFix(PokemonType.ROCK, MoveCategory.PHYSICAL, 50), // Rock Tomb
        330 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 95), // Muddy Water
        358 to NdsMoveFix(PokemonType.FIGHTING, MoveCategory.PHYSICAL, 60), // Wake-Up Slap
        372 to NdsMoveFix(PokemonType.DARK, MoveCategory.PHYSICAL, 50), // Assurance
        389 to NdsMoveFix(PokemonType.DARK, MoveCategory.PHYSICAL, 80), // Sucker Punch
        396 to NdsMoveFix(PokemonType.FIGHTING, MoveCategory.SPECIAL, 90), // Aura Sphere
        406 to NdsMoveFix(PokemonType.DRAGON, MoveCategory.SPECIAL, 90), // Dragon Pulse
        408 to NdsMoveFix(PokemonType.ROCK, MoveCategory.SPECIAL, 70), // Power Gem
        412 to NdsMoveFix(PokemonType.GRASS, MoveCategory.SPECIAL, 80), // Energy Ball
        434 to NdsMoveFix(PokemonType.DRAGON, MoveCategory.SPECIAL, 140), // Draco Meteor
        437 to NdsMoveFix(PokemonType.GRASS, MoveCategory.SPECIAL, 140), // Leaf Storm
        448 to NdsMoveFix(PokemonType.FLYING, MoveCategory.SPECIAL, 60), // Chatter
        463 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 120), // Magma Storm
        480 to NdsMoveFix(PokemonType.FIGHTING, MoveCategory.PHYSICAL, 40), // Storm Throw
        485 to NdsMoveFix(PokemonType.PSYCHIC, MoveCategory.SPECIAL, 70), // Synchronoise
        490 to NdsMoveFix(PokemonType.FIGHTING, MoveCategory.PHYSICAL, 60), // Low Sweep
        506 to NdsMoveFix(PokemonType.GHOST, MoveCategory.SPECIAL, 50), // Hex
        510 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 30), // Incinerate
        518 to NdsMoveFix(PokemonType.WATER, MoveCategory.SPECIAL, 50), // Water Pledge
        519 to NdsMoveFix(PokemonType.FIRE, MoveCategory.SPECIAL, 50), // Fire Pledge
        520 to NdsMoveFix(PokemonType.GRASS, MoveCategory.SPECIAL, 50), // Grass Pledge
        522 to NdsMoveFix(PokemonType.BUG, MoveCategory.SPECIAL, 30), // Struggle Bug
        524 to NdsMoveFix(PokemonType.ICE, MoveCategory.SPECIAL, 40), // Frost Breath
        542 to NdsMoveFix(PokemonType.FLYING, MoveCategory.SPECIAL, 120), // Hurricane
        546 to NdsMoveFix(PokemonType.NORMAL, MoveCategory.SPECIAL, 85) // Techno Blast
    )

    /** Item IDs 537..564, contiguous. */
    private val battleItems = listOf(
        "Prism Scale", "Eviolite", "Float Stone", "Rocky Helmet", "Air Balloon", "Red Card", "Ring Target",
        "Binding Band", "Absorb Bulb", "Cell Battery", "Eject Button", "Fire Gem", "Water Gem",
        "Electric Gem", "Grass Gem", "Ice Gem", "Fighting Gem", "Poison Gem", "Ground Gem", "Flying Gem",
        "Psychic Gem", "Bug Gem", "Rock Gem", "Ghost Gem", "Dragon Gem", "Dark Gem", "Steel Gem",
        "Normal Gem"
    )

    val heldItems: Map<Int, String> = buildMap {
        put(116, "Douse Drive")
        put(117, "Shock Drive")
        put(118, "Burn Drive")
        put(119, "Chill Drive")
        battleItems.forEachIndexed { i, name -> put(537 + i, name) }
    }
}
