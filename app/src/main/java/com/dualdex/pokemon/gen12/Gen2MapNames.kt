package com.dualdex.pokemon.gen12

/**
 * Johto and Kanto map names by (`wMapGroup`, `wMapNumber`), both 1-based.
 *
 * Crystal inserted maps into groups 3, 4, 11, 20, 22, so the same pair names different
 * places in Gold/Silver and Crystal there; callers must pass the right [Variant].
 */
object Gen2MapNames {
    enum class Variant { GOLD_SILVER, CRYSTAL }

    /** Name of the map, or null when the pair is outside the [variant]'s map table. */
    fun name(mapGroup: Int, mapNumber: Int, variant: Variant): String? {
        val group = when (variant) {
            Variant.GOLD_SILVER -> GOLD_SILVER_ONLY[mapGroup]
            Variant.CRYSTAL -> null
        } ?: CRYSTAL.getOrNull(mapGroup - 1)
        return group?.getOrNull(mapNumber - 1)
    }

    /** Groups 1..26. */
    private val CRYSTAL: List<List<String>> = listOf(
        listOf(
            "Olivine Pokémon Center 1F", "Olivine Gym", "Olivine Tim's House", "Olivine House Beta",
            "Olivine Punishment Speech House", "Olivine Good Rod House", "Olivine Cafe", "Olivine Mart",
            "Route 38 Ecruteak Gate", "Route 39 Barn", "Route 39 Farmhouse", "Route 38", "Route 39",
            "Olivine City"
        ),
        listOf(
            "Mahogany Red Gyarados Speech House", "Mahogany Gym", "Mahogany Pokémon Center 1F",
            "Route 42 Ecruteak Gate", "Route 42", "Route 44", "Mahogany Town"
        ),
        listOf(
            "Sprout Tower 1F", "Sprout Tower 2F", "Sprout Tower 3F", "Tin Tower 1F", "Tin Tower 2F",
            "Tin Tower 3F", "Tin Tower 4F", "Tin Tower 5F", "Tin Tower 6F", "Tin Tower 7F", "Tin Tower 8F",
            "Tin Tower 9F", "Burned Tower 1F", "Burned Tower B1F", "National Park", "National Park Bug Contest",
            "Radio Tower 1F", "Radio Tower 2F", "Radio Tower 3F", "Radio Tower 4F", "Radio Tower 5F",
            "Ruins of Alph Outside", "Ruins of Alph Ho-Oh Chamber", "Ruins of Alph Kabuto Chamber",
            "Ruins of Alph Omanyte Chamber", "Ruins of Alph Aerodactyl Chamber", "Ruins of Alph Inner Chamber",
            "Ruins of Alph Research Center", "Ruins of Alph Ho-Oh Item Room", "Ruins of Alph Kabuto Item Room",
            "Ruins of Alph Omanyte Item Room", "Ruins of Alph Aerodactyl Item Room",
            "Ruins of Alph Ho-Oh Word Room", "Ruins of Alph Kabuto Word Room",
            "Ruins of Alph Omanyte Word Room", "Ruins of Alph Aerodactyl Word Room", "Union Cave 1F",
            "Union Cave B1F", "Union Cave B2F", "Slowpoke Well B1F", "Slowpoke Well B2F",
            "Olivine Lighthouse 1F", "Olivine Lighthouse 2F", "Olivine Lighthouse 3F", "Olivine Lighthouse 4F",
            "Olivine Lighthouse 5F", "Olivine Lighthouse 6F", "Mahogany Mart 1F", "Team Rocket Base B1F",
            "Team Rocket Base B2F", "Team Rocket Base B3F", "Ilex Forest", "Goldenrod Underground",
            "Goldenrod Underground Switch Room Entrances", "Goldenrod Dept. Store B1F",
            "Goldenrod Underground Warehouse", "Mt. Mortar 1F Outside", "Mt. Mortar 1F Inside",
            "Mt. Mortar 2F Inside", "Mt. Mortar B1F", "Ice Path 1F", "Ice Path B1F",
            "Ice Path B2F Mahogany Side", "Ice Path B2F Blackthorn Side", "Ice Path B3F", "Whirl Island NW",
            "Whirl Island NE", "Whirl Island SW", "Whirl Island Cave", "Whirl Island SE", "Whirl Island B1F",
            "Whirl Island B2F", "Whirl Island Lugia Chamber", "Silver Cave Room 1", "Silver Cave Room 2",
            "Silver Cave Room 3", "Silver Cave Item Rooms", "Dark Cave Violet Entrance",
            "Dark Cave Blackthorn Entrance", "Dragon's Den 1F", "Dragon's Den B1F", "Dragon Shrine",
            "Tohjo Falls", "Diglett's Cave", "Mt. Moon", "Underground Path", "Rock Tunnel 1F",
            "Rock Tunnel B1F", "Safari Zone Fuchsia Gate Beta", "Safari Zone Beta", "Victory Road"
        ),
        listOf(
            "Ecruteak Tin Tower Entrance", "Wise Trio's Room", "Ecruteak Pokémon Center 1F",
            "Ecruteak Lugia Speech House", "Dance Theater", "Ecruteak Mart", "Ecruteak Gym",
            "Ecruteak Itemfinder House", "Ecruteak City"
        ),
        listOf(
            "Blackthorn Gym 1F", "Blackthorn Gym 2F", "Blackthorn Dragon Speech House",
            "Blackthorn Emy's House", "Blackthorn Mart", "Blackthorn Pokémon Center 1F", "Move Deleter's House",
            "Route 45", "Route 46", "Blackthorn City"
        ),
        listOf(
            "Cinnabar Pokémon Center 1F", "Cinnabar Pokémon Center 2F Beta", "Route 19 Fuchsia Gate",
            "Seafoam Gym", "Route 19", "Route 20", "Route 21", "Cinnabar Island"
        ),
        listOf(
            "Cerulean Gym Badge Speech House", "Cerulean Police Station", "Cerulean Trade Speech House",
            "Cerulean Pokémon Center 1F", "Cerulean Pokémon Center 2F Beta", "Cerulean Gym", "Cerulean Mart",
            "Route 10 Pokémon Center 1F", "Route 10 Pokémon Center 2F Beta", "Power Plant", "Bill's House",
            "Route 4", "Route 9", "Route 10 North", "Route 24", "Route 25", "Cerulean City"
        ),
        listOf(
            "Azalea Pokémon Center 1F", "Charcoal Kiln", "Azalea Mart", "Kurt's House", "Azalea Gym",
            "Route 33", "Azalea Town"
        ),
        listOf(
            "Lake of Rage Hidden Power House", "Lake of Rage Magikarp House", "Route 43 Mahogany Gate",
            "Route 43 Gate", "Route 43", "Lake of Rage"
        ),
        listOf(
            "Route 32", "Route 35", "Route 36", "Route 37", "Violet City", "Violet Mart", "Violet Gym",
            "Earl's Pokémon Academy", "Violet Nickname Speech House", "Violet Pokémon Center 1F",
            "Violet Kyle's House", "Route 32 Ruins of Alph Gate", "Route 32 Pokémon Center 1F",
            "Route 35 Goldenrod Gate", "Route 35 National Park Gate", "Route 36 Ruins of Alph Gate",
            "Route 36 National Park Gate"
        ),
        listOf(
            "Route 34", "Goldenrod City", "Goldenrod Gym", "Goldenrod Bike Shop", "Goldenrod Happiness Rater",
            "Bill's Family's House", "Goldenrod Magnet Train Station", "Goldenrod Flower Shop",
            "Goldenrod PP Speech House", "Goldenrod Name Rater", "Goldenrod Dept. Store 1F",
            "Goldenrod Dept. Store 2F", "Goldenrod Dept. Store 3F", "Goldenrod Dept. Store 4F",
            "Goldenrod Dept. Store 5F", "Goldenrod Dept. Store 6F", "Goldenrod Dept. Store Elevator",
            "Goldenrod Dept. Store Roof", "Goldenrod Game Corner", "Goldenrod Pokémon Center 1F",
            "PokéCom Center Admin Office Mobile", "Ilex Forest Azalea Gate", "Route 34 Ilex Forest Gate",
            "Day Care"
        ),
        listOf(
            "Route 6", "Route 11", "Vermilion City", "Vermilion Fishing Speech House",
            "Vermilion Pokémon Center 1F", "Vermilion Pokémon Center 2F Beta", "Pokémon Fan Club",
            "Vermilion Magnet Train Speech House", "Vermilion Mart", "Vermilion Diglett's Cave Speech House",
            "Vermilion Gym", "Route 6 Saffron Gate", "Route 6 Underground Path Entrance"
        ),
        listOf(
            "Route 1", "Pallet Town", "Red's House 1F", "Red's House 2F", "Blue's House", "Oak's Lab"
        ),
        listOf(
            "Route 3", "Pewter City", "Pewter Nidoran Speech House", "Pewter Gym", "Pewter Mart",
            "Pewter Pokémon Center 1F", "Pewter Pokémon Center 2F Beta", "Pewter Snooze Speech House"
        ),
        listOf(
            "Olivine Port", "Vermilion Port", "Fast Ship 1F", "Fast Ship Cabins NNW NNE NE",
            "Fast Ship Cabins SW SSW NW", "Fast Ship Cabins SE SSE Captain's Cabin", "Fast Ship B1F",
            "Olivine Port Passage", "Vermilion Port Passage", "Mt. Moon Square", "Mt. Moon Gift Shop",
            "Tin Tower Roof"
        ),
        listOf(
            "Route 23", "Indigo Plateau Pokémon Center 1F", "Will's Room", "Koga's Room", "Bruno's Room",
            "Karen's Room", "Lance's Room", "Hall of Fame"
        ),
        listOf(
            "Route 13", "Route 14", "Route 15", "Route 18", "Fuchsia City", "Fuchsia Mart",
            "Safari Zone Main Office", "Fuchsia Gym", "Bill's Older Sister's House",
            "Fuchsia Pokémon Center 1F", "Fuchsia Pokémon Center 2F Beta", "Safari Zone Warden's Home",
            "Route 15 Fuchsia Gate"
        ),
        listOf(
            "Route 8", "Route 12", "Route 10 South", "Lavender Town", "Lavender Pokémon Center 1F",
            "Lavender Pokémon Center 2F Beta", "Mr. Fuji's House", "Lavender Speech House",
            "Lavender Name Rater", "Lavender Mart", "Soul House", "Lavender Radio Tower 1F",
            "Route 8 Saffron Gate", "Route 12 Super Rod House"
        ),
        listOf(
            "Route 28", "Silver Cave Outside", "Silver Cave Pokémon Center 1F", "Route 28 Steel Wing House"
        ),
        listOf(
            "Pokémon Center 2F", "Trade Center", "Colosseum", "Time Capsule", "Mobile Trade Room",
            "Mobile Battle Room"
        ),
        listOf(
            "Route 7", "Route 16", "Route 17", "Celadon City", "Celadon Dept. Store 1F",
            "Celadon Dept. Store 2F", "Celadon Dept. Store 3F", "Celadon Dept. Store 4F",
            "Celadon Dept. Store 5F", "Celadon Dept. Store 6F", "Celadon Dept. Store Elevator",
            "Celadon Mansion 1F", "Celadon Mansion 2F", "Celadon Mansion 3F", "Celadon Mansion Roof",
            "Celadon Mansion Roof House", "Celadon Pokémon Center 1F", "Celadon Pokémon Center 2F Beta",
            "Celadon Game Corner", "Celadon Game Corner Prize Room", "Celadon Gym", "Celadon Cafe",
            "Route 16 Fuchsia Speech House", "Route 16 Gate", "Route 7 Saffron Gate", "Route 17 Route 18 Gate"
        ),
        listOf(
            "Route 40", "Route 41", "Cianwood City", "Mania's House", "Cianwood Gym",
            "Cianwood Pokémon Center 1F", "Cianwood Pharmacy", "Cianwood Photo Studio",
            "Cianwood Lugia Speech House", "Poké Seer's House", "Battle Tower 1F", "Battle Tower Battle Room",
            "Battle Tower Elevator", "Battle Tower Hallway", "Route 40 Battle Tower Gate",
            "Battle Tower Outside"
        ),
        listOf(
            "Route 2", "Route 22", "Viridian City", "Viridian Gym", "Viridian Nickname Speech House",
            "Trainer House 1F", "Trainer House B1F", "Viridian Mart", "Viridian Pokémon Center 1F",
            "Viridian Pokémon Center 2F Beta", "Route 2 Nugget House", "Route 2 Gate", "Victory Road Gate"
        ),
        listOf(
            "Route 26", "Route 27", "Route 29", "New Bark Town", "Elm's Lab", "Player's House 1F",
            "Player's House 2F", "Player's Neighbor's House", "Elm's House", "Route 26 Heal House",
            "Day of Week Siblings House", "Route 27 Sandstorm House", "Route 29 Route 46 Gate"
        ),
        listOf(
            "Route 5", "Saffron City", "Fighting Dojo", "Saffron Gym", "Saffron Mart",
            "Saffron Pokémon Center 1F", "Saffron Pokémon Center 2F Beta", "Mr. Psychic's House",
            "Saffron Magnet Train Station", "Silph Co. 1F", "Copycat's House 1F", "Copycat's House 2F",
            "Route 5 Underground Path Entrance", "Route 5 Saffron Gate", "Route 5 Cleanse Tag House"
        ),
        listOf(
            "Route 30", "Route 31", "Cherrygrove City", "Cherrygrove Mart", "Cherrygrove Pokémon Center 1F",
            "Cherrygrove Gym Speech House", "Guide Gent's House", "Cherrygrove Evolution Speech House",
            "Route 30 Berry House", "Mr. Pokémon's House", "Route 31 Violet Gate"
        )
    )

    /** The groups whose numbering differs in Gold/Silver. */
    private val GOLD_SILVER_ONLY: Map<Int, List<String>> = mapOf(
        3 to listOf(
            "Sprout Tower 1F", "Sprout Tower 2F", "Sprout Tower 3F", "Tin Tower 1F", "Tin Tower 2F",
            "Tin Tower 3F", "Tin Tower 4F", "Tin Tower 5F", "Tin Tower 6F", "Tin Tower 7F", "Tin Tower 8F",
            "Tin Tower 9F", "Burned Tower 1F", "Burned Tower B1F", "National Park", "National Park Bug Contest",
            "Radio Tower 1F", "Radio Tower 2F", "Radio Tower 3F", "Radio Tower 4F", "Radio Tower 5F",
            "Ruins of Alph Outside", "Ruins of Alph Ho-Oh Chamber", "Ruins of Alph Kabuto Chamber",
            "Ruins of Alph Omanyte Chamber", "Ruins of Alph Aerodactyl Chamber", "Ruins of Alph Inner Chamber",
            "Ruins of Alph Research Center", "Union Cave 1F", "Union Cave B1F", "Union Cave B2F",
            "Slowpoke Well B1F", "Slowpoke Well B2F", "Olivine Lighthouse 1F", "Olivine Lighthouse 2F",
            "Olivine Lighthouse 3F", "Olivine Lighthouse 4F", "Olivine Lighthouse 5F", "Olivine Lighthouse 6F",
            "Mahogany Mart 1F", "Team Rocket Base B1F", "Team Rocket Base B2F", "Team Rocket Base B3F",
            "Ilex Forest", "Goldenrod Underground", "Goldenrod Underground Switch Room Entrances",
            "Goldenrod Dept. Store B1F", "Goldenrod Underground Warehouse", "Mt. Mortar 1F Outside",
            "Mt. Mortar 1F Inside", "Mt. Mortar 2F Inside", "Mt. Mortar B1F", "Ice Path 1F", "Ice Path B1F",
            "Ice Path B2F Mahogany Side", "Ice Path B2F Blackthorn Side", "Ice Path B3F", "Whirl Island NW",
            "Whirl Island NE", "Whirl Island SW", "Whirl Island Cave", "Whirl Island SE", "Whirl Island B1F",
            "Whirl Island B2F", "Whirl Island Lugia Chamber", "Silver Cave Room 1", "Silver Cave Room 2",
            "Silver Cave Room 3", "Silver Cave Item Rooms", "Dark Cave Violet Entrance",
            "Dark Cave Blackthorn Entrance", "Dragon's Den 1F", "Dragon's Den B1F", "Tohjo Falls",
            "Diglett's Cave", "Mt. Moon", "Underground Path", "Rock Tunnel 1F", "Rock Tunnel B1F",
            "Safari Zone Fuchsia Gate Beta", "Safari Zone Beta", "Victory Road"
        ),
        4 to listOf(
            "Ecruteak Tin Tower Entrance", "Ecruteak Tin Tower Back Entrance", "Ecruteak Pokémon Center 1F",
            "Ecruteak Lugia Speech House", "Dance Theater", "Ecruteak Mart", "Ecruteak Gym",
            "Ecruteak Itemfinder House", "Ecruteak City"
        ),
        11 to listOf(
            "Route 34", "Goldenrod City", "Goldenrod Gym", "Goldenrod Bike Shop", "Goldenrod Happiness Rater",
            "Bill's Family's House", "Goldenrod Magnet Train Station", "Goldenrod Flower Shop",
            "Goldenrod Pokémon Center 1F", "Goldenrod PP Speech House", "Goldenrod Name Rater",
            "Goldenrod Dept. Store 1F", "Goldenrod Dept. Store 2F", "Goldenrod Dept. Store 3F",
            "Goldenrod Dept. Store 4F", "Goldenrod Dept. Store 5F", "Goldenrod Dept. Store 6F",
            "Goldenrod Dept. Store Elevator", "Goldenrod Game Corner", "Ilex Forest Azalea Gate",
            "Route 34 Ilex Forest Gate", "Day Care"
        ),
        20 to listOf(
            "Pokémon Center 2F", "Trade Center", "Colosseum", "Time Capsule"
        ),
        22 to listOf(
            "Route 40", "Route 41", "Cianwood City", "Mania's House", "Cianwood Gym",
            "Cianwood Pokémon Center 1F", "Cianwood Pharmacy", "Cianwood Photo Studio",
            "Cianwood Lugia Speech House"
        )
    )
}
