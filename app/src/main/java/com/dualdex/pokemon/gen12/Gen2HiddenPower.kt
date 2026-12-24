package com.dualdex.pokemon.gen12

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType

/** Gen 2 Hidden Power, which is fully determined by the user's DVs. */
data class Gen2HiddenPower(val type: PokemonType, val power: Int) {
    companion object {
        private const val MOVE_ID = 237

        /**
         * [move] as [user] actually uses it: Hidden Power gets the type, category and power its DVs give
         * it, and any other move is returned unchanged. The move tables list Hidden Power as a
         * variable-power Normal move, which it can never be, so with unknown DVs the listed record is
         * returned and [isUnresolved] is true for it.
         */
        fun resolve(move: MoveInfo, user: ParsedPokemon, generation: Int): MoveInfo {
            val hiddenPower = (if (generation == 2 && move.id == MOVE_ID) of(user) else null) ?: return move
            return move.copy(
                type = hiddenPower.type,
                category = if (hiddenPower.type in SPECIAL_TYPES) MoveCategory.SPECIAL else MoveCategory.PHYSICAL,
                power = hiddenPower.power,
                variablePowerDescription = null
            )
        }

        /** True for a Hidden Power whose type could not be worked out; see [resolve]. */
        fun isUnresolved(resolved: MoveInfo, generation: Int): Boolean =
            generation == 2 && resolved.id == MOVE_ID && resolved.type == PokemonType.NORMAL

        /** The Hidden Power of a Gen 2 [mon], or null when its DVs are unknown or impossible. */
        fun of(mon: ParsedPokemon): Gen2HiddenPower? {
            if (!mon.ivsEvsKnown || mon.isEmpty || !mon.isValid) return null
            return runCatching { fromDvs(mon.attackIv, mon.defenseIv, mon.speedIv, mon.spAttackIv) }.getOrNull()
        }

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
