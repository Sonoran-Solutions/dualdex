package com.dualdex.pokemon.gen12

import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesInfo

private val GEN1_TYPES_BY_ROM_ID = mapOf(
    0x00 to PokemonType.NORMAL,
    0x01 to PokemonType.FIGHTING,
    0x02 to PokemonType.FLYING,
    0x03 to PokemonType.POISON,
    0x04 to PokemonType.GROUND,
    0x05 to PokemonType.ROCK,
    0x07 to PokemonType.BUG,
    0x08 to PokemonType.GHOST,
    0x14 to PokemonType.FIRE,
    0x15 to PokemonType.WATER,
    0x16 to PokemonType.GRASS,
    0x17 to PokemonType.ELECTRIC,
    0x18 to PokemonType.PSYCHIC,
    0x19 to PokemonType.ICE,
    0x1A to PokemonType.DRAGON
)

/**
 * Red / Blue / Yellow. [getSpecies] is keyed by National Dex number; the ROM's own species ids are the
 * unordered internal indices, translated by [getSpeciesByRomSpeciesId] and [romSpeciesIdForNationalDex].
 */
object Gen1DataPack : RetailGbDataPack(GEN1_SPECIES, GEN1_MOVES, GEN1_TYPE_CHART, GEN1_TYPES_BY_ROM_ID) {
    override val id: String = "gen1_rby"
    override val generation: Int = 1

    override fun getSpeciesByRomSpeciesId(romSpeciesId: Int): SpeciesInfo? =
        INTERNAL_TO_NATIONAL.getOrNull(romSpeciesId)?.let { getSpecies(it) }

    override fun hasVerifiedBaseStats(romSpeciesId: Int): Boolean =
        getSpeciesByRomSpeciesId(romSpeciesId) != null

    override fun romSpeciesIdForNationalDex(nationalDex: Int): Int? =
        if (nationalDex in 1..GEN1_SPECIES.size) INTERNAL_TO_NATIONAL.indexOf(nationalDex) else null

    /** Internal index 0x00..0xBF -> National Dex number; 0 = MissingNo. Mirrors gb_gen1_reader.c. */
    private val INTERNAL_TO_NATIONAL: List<Int> = listOf(
        0, 112, 115, 32, 35, 21, 100, 34, 80, 2, 103, 108, 102, 88, 94, 29,
        31, 104, 111, 131, 59, 151, 130, 90, 72, 92, 123, 120, 9, 127, 114, 0,
        0, 58, 95, 22, 16, 79, 64, 75, 113, 67, 122, 106, 107, 24, 47, 54,
        96, 76, 0, 126, 0, 125, 82, 109, 0, 56, 86, 50, 128, 0, 0, 0,
        83, 48, 149, 0, 0, 0, 84, 60, 124, 146, 144, 145, 132, 52, 98, 0,
        0, 0, 37, 38, 25, 26, 0, 0, 147, 148, 140, 141, 116, 117, 0, 0,
        27, 28, 138, 139, 39, 40, 133, 136, 135, 134, 66, 41, 23, 46, 61, 62,
        13, 14, 15, 0, 85, 57, 51, 49, 87, 0, 0, 10, 11, 12, 68, 0,
        55, 97, 42, 150, 143, 129, 0, 0, 89, 0, 99, 91, 0, 101, 36, 110,
        53, 105, 0, 93, 63, 65, 17, 18, 121, 1, 3, 73, 0, 118, 119, 0,
        0, 0, 0, 77, 78, 19, 20, 33, 30, 74, 137, 142, 0, 81, 0, 0,
        4, 7, 5, 8, 6, 0, 0, 0, 0, 43, 44, 45, 69, 70, 71, 0
    )
}
