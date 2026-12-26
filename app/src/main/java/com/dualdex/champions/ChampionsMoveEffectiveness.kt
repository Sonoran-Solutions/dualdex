package com.dualdex.champions

import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.TypeChart

/** The type chart plus the moves that break it. Every Champions type calculation goes through here, so that they agree. */
object ChampionsMoveEffectiveness {
    /** Multiplier against a single [defending] type. [moveType] is the type the user gives the move. */
    fun against(moveName: String, moveType: PokemonType, defending: PokemonType): Float = when {
        moveName.equals("Freeze-Dry", ignoreCase = true) && defending == PokemonType.WATER -> 2f
        moveName.equals("Flying Press", ignoreCase = true) ->
            TypeChart.getEffectiveness(moveType, defending) * TypeChart.getEffectiveness(PokemonType.FLYING, defending)
        else -> TypeChart.getEffectiveness(moveType, defending)
    }

    /** Multiplier against a Pokémon with all of [defending]. */
    fun against(moveName: String, moveType: PokemonType, defending: List<PokemonType>): Float =
        defending.fold(1f) { acc, type -> acc * against(moveName, moveType, type) }
}
