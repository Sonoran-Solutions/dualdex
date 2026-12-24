package com.dualdex.pokemon.gen12

import com.dualdex.pokemon.PokemonType

/** Gen 2 items by id (0x01..0xFF), as stored in the held-item byte. */
object Gen2Items {
    /** Item [id]'s name in [variant], or null for "no item" (0) and ids that version leaves unused. */
    fun name(id: Int, variant: Gen2MapNames.Variant): String? =
        if (variant == Gen2MapNames.Variant.GOLD_SILVER && id in CRYSTAL_ONLY) null else NAMES.getOrNull(id - 1)

    /** The move type a held item strengthens by 10% ([TYPE_BOOST_MULTIPLIER]), or null. */
    fun boostedType(id: Int): PokemonType? = TYPE_BOOSTS[id]

    const val TYPE_BOOST_MULTIPLIER = 1.1

    /** Includes the retail quirk that Dragon Scale, not Dragon Fang, boosts Dragon moves. */
    private val TYPE_BOOSTS: Map<Int, PokemonType> = mapOf(
        0x4C to PokemonType.GROUND, // Soft Sand
        0x4D to PokemonType.FLYING, // Sharp Beak
        0x51 to PokemonType.POISON, // Poison Barb
        0x58 to PokemonType.BUG, // Silver Powder
        0x5F to PokemonType.WATER, // Mystic Water
        0x60 to PokemonType.PSYCHIC, // Twisted Spoon
        0x62 to PokemonType.FIGHTING, // Black Belt
        0x66 to PokemonType.DARK, // Black Glasses
        0x68 to PokemonType.NORMAL, // Pink Bow
        0x6B to PokemonType.ICE, // Never-Melt Ice
        0x6C to PokemonType.ELECTRIC, // Magnet
        0x71 to PokemonType.GHOST, // Spell Tag
        0x75 to PokemonType.GRASS, // Miracle Seed
        0x7D to PokemonType.ROCK, // Hard Stone
        0x8A to PokemonType.FIRE, // Charcoal
        0x8F to PokemonType.STEEL, // Metal Coat
        0x97 to PokemonType.DRAGON, // Dragon Scale
        0xAA to PokemonType.NORMAL // Polkadot Bow
    )

    /** Clear Bell, GS Ball, Blue Card and Egg Ticket; Gold and Silver leave these ids unused. */
    private val CRYSTAL_ONLY = setOf(0x46, 0x73, 0x74, 0x81)

    /** Crystal's items. Index = id - 1. */
    private val NAMES: List<String?> = listOf(
        "Master Ball", "Ultra Ball", "Bright Powder", "Great Ball", "Poke Ball", null, "Bicycle", "Moon Stone",
        "Antidote", "Burn Heal", "Ice Heal", "Awakening", "Paralyze Heal", "Full Restore", "Max Potion",
        "Hyper Potion", "Super Potion", "Potion", "Escape Rope", "Repel", "Max Elixer", "Fire Stone",
        "Thunder Stone", "Water Stone", null, "HP Up", "Protein", "Iron", "Carbos", "Lucky Punch", "Calcium",
        "Rare Candy", "X Accuracy", "Leaf Stone", "Metal Powder", "Nugget", "Poke Doll", "Full Heal", "Revive",
        "Max Revive", "Guard Spec.", "Super Repel", "Max Repel", "Dire Hit", null, "Fresh Water", "Soda Pop",
        "Lemonade", "X Attack", null, "X Defense", "X Speed", "X Special", "Coin Case", "Itemfinder", null,
        "Exp. Share", "Old Rod", "Good Rod", "Silver Leaf", "Super Rod", "PP Up", "Ether", "Max Ether",
        "Elixer", "Red Scale", "Secret Potion", "S.S. Ticket", "Mystery Egg", "Clear Bell", "Silver Wing",
        "Moomoo Milk", "Quick Claw", "PSNCureBerry", "Gold Leaf", "Soft Sand", "Sharp Beak", "PRZCureBerry",
        "Burnt Berry", "Ice Berry", "Poison Barb", "King's Rock", "Bitter Berry", "Mint Berry", "Red Apricorn",
        "Tiny Mushroom", "Big Mushroom", "Silver Powder", "Blue Apricorn", null, "Amulet Coin",
        "Yellow Apricorn", "Green Apricorn", "Cleanse Tag", "Mystic Water", "Twisted Spoon", "White Apricorn",
        "Black Belt", "Black Apricorn", null, "Pink Apricorn", "Black Glasses", "Slowpoke Tail", "Pink Bow",
        "Stick", "Smoke Ball", "Never-Melt Ice", "Magnet", "MiracleBerry", "Pearl", "Big Pearl", "Everstone",
        "Spell Tag", "Rage Candy Bar", "GS Ball", "Blue Card", "Miracle Seed", "Thick Club", "Focus Band", null,
        "Energy Powder", "Energy Root", "Heal Powder", "Revival Herb", "Hard Stone", "Lucky Egg", "Card Key",
        "Machine Part", "Egg Ticket", "Lost Item", "Stardust", "Star Piece", "Basement Key", "Pass", null, null,
        null, "Charcoal", "Berry Juice", "Scope Lens", null, null, "Metal Coat", "Dragon Fang", null,
        "Leftovers", null, null, null, "MysteryBerry", "Dragon Scale", "Berserk Gene", null, null, null,
        "Sacred Ash", "Heavy Ball", "Flower Mail", "Level Ball", "Lure Ball", "Fast Ball", null, "Light Ball",
        "Friend Ball", "Moon Ball", "Love Ball", "Normal Box", "Gorgeous Box", "Sun Stone", "Polkadot Bow",
        null, "Up-Grade", "Berry", "Gold Berry", "Squirt Bottle", null, "Park Ball", "Rainbow Wing", null,
        "Brick Piece", "Surf Mail", "Lite Blue Mail", "Portrait Mail", "Lovely Mail", "Eon Mail", "Morph Mail",
        "Bluesky Mail", "Music Mail", "Mirage Mail", null, "TM01", "TM02", "TM03", "TM04", null, "TM05", "TM06",
        "TM07", "TM08", "TM09", "TM10", "TM11", "TM12", "TM13", "TM14", "TM15", "TM16", "TM17", "TM18", "TM19",
        "TM20", "TM21", "TM22", "TM23", "TM24", "TM25", "TM26", "TM27", "TM28", null, "TM29", "TM30", "TM31",
        "TM32", "TM33", "TM34", "TM35", "TM36", "TM37", "TM38", "TM39", "TM40", "TM41", "TM42", "TM43", "TM44",
        "TM45", "TM46", "TM47", "TM48", "TM49", "TM50", "HM01", "HM02", "HM03", "HM04", "HM05", "HM06", "HM07",
        null, null, null, null, null, null
    )
}
