package com.dualdex.pokemon.gen12

import com.dualdex.pokemon.PokemonType

/** Gen 2 Hidden Power, which is fully determined by the user's DVs. */
data class Gen2HiddenPower(val type: PokemonType, val power: Int) {
    companion object {
        /** All 16 results in the games' order: every type except Normal. */
        private val TYPES = listOf(
            PokemonType.FIGHTING, PokemonType.FLYING, PokemonType.POISON, PokemonType.GROUND,
            PokemonType.ROCK, PokemonType.BUG, PokemonType.GHOST, PokemonType.STEEL,
            PokemonType.FIRE, PokemonType.WATER, PokemonType.GRASS, PokemonType.ELECTRIC,
            PokemonType.PSYCHIC, PokemonType.ICE, PokemonType.DRAGON, PokemonType.DARK
        )

        /** @throws IllegalArgumentException if a DV is outside 0..15. */
        fun fromDvs(attack: Int, defense: Int, speed: Int, special: Int): Gen2HiddenPower {
            require(listOf(attack, defense, speed, special).all { it in 0..15 }) { "DVs must be 0..15" }
            val type = TYPES[(attack and 3) * 4 + (defense and 3)]
            val topBits = (attack shr 3) * 8 + (defense shr 3) * 4 + (speed shr 3) * 2 + (special shr 3)
            return Gen2HiddenPower(type, (5 * topBits + (special and 3)) / 2 + 31)
        }
    }
}
