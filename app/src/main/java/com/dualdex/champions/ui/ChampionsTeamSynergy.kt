package com.dualdex.champions.ui

import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.TypeChart

/** A move as far as type coverage is concerned. */
data class CoverageMove(
    val name: String,
    val type: PokemonType,
    /** False for status moves and for fixed damage (Seismic Toss, ...), which type effectiveness does not scale. */
    val scalesWithType: Boolean = true
)

data class SynergyMember(
    val name: String,
    val types: List<PokemonType>,
    val ability: String? = null,
    val moves: List<CoverageMove> = emptyList()
) {
    init {
        require(types.size in 1..2 && types.distinct().size == types.size) { "$name must have one or two different types" }
        require(types.none { it == PokemonType.STELLAR }) { "$name: Stellar is not a defending type" }
    }
}

/** How the whole team takes hits of [attackingType]. [multipliers] are in team order. */
data class DefenseTally(val attackingType: PokemonType, val multipliers: List<Float>) {
    /** Includes [quadWeak]. */
    val weak: Int get() = multipliers.count { it > 1f }
    val quadWeak: Int get() = multipliers.count { it >= 4f }
    val neutral: Int get() = multipliers.count { it == 1f }
    /** Does not include [immune]. */
    val resist: Int get() = multipliers.count { it > 0f && it < 1f }
    val immune: Int get() = multipliers.count { it == 0f }

    /** More members weak to the type than members that resist or ignore it. */
    val isExposed: Boolean get() = weak > resist + immune
}

/** What the team can do against a single [defendingType]. A Pokémon counts once however many of its moves qualify. */
data class OffenseTally(
    val defendingType: PokemonType,
    /** Members with a super effective move of their own type. */
    val stabMembers: Int,
    /** Members with any super effective move. */
    val coverageMembers: Int,
    /** All super effective moves of the team. */
    val superEffectiveMoves: Int,
    /** 0 when the team has no damaging move. */
    val bestMultiplier: Float
)

/** Defensive synergy and offensive type coverage of a team, with the Gen 6+ chart Champions uses. */
object ChampionsTypeCoverageAnalyzer {
    /** The 18 types of the chart; Stellar is a Tera Type only. */
    val TYPES: List<PokemonType> = PokemonType.values().filter { it != PokemonType.STELLAR }

    /** What an ability does to hits of a type. A Pokémon behind Mold Breaker loses these. */
    private val ABILITY_MULTIPLIERS: Map<String, Map<PokemonType, Float>> = mapOf(
        "levitate" to mapOf(PokemonType.GROUND to 0f),
        "eelevate" to mapOf(PokemonType.GROUND to 0f),
        "earth eater" to mapOf(PokemonType.GROUND to 0f),
        "flash fire" to mapOf(PokemonType.FIRE to 0f),
        "well-baked body" to mapOf(PokemonType.FIRE to 0f),
        "water absorb" to mapOf(PokemonType.WATER to 0f),
        "storm drain" to mapOf(PokemonType.WATER to 0f),
        "dry skin" to mapOf(PokemonType.WATER to 0f, PokemonType.FIRE to 1.25f),
        "volt absorb" to mapOf(PokemonType.ELECTRIC to 0f),
        "lightning rod" to mapOf(PokemonType.ELECTRIC to 0f),
        "motor drive" to mapOf(PokemonType.ELECTRIC to 0f),
        "sap sipper" to mapOf(PokemonType.GRASS to 0f),
        "thick fat" to mapOf(PokemonType.FIRE to 0.5f, PokemonType.ICE to 0.5f),
        "heatproof" to mapOf(PokemonType.FIRE to 0.5f),
        "water bubble" to mapOf(PokemonType.FIRE to 0.5f),
        "purifying salt" to mapOf(PokemonType.GHOST to 0.5f),
        "fluffy" to mapOf(PokemonType.FIRE to 2f)
    )
    private val SOFTENS_SUPER_EFFECTIVE = setOf("filter", "solid rock", "prism armor")

    fun defensiveMultiplier(attacking: PokemonType, types: List<PokemonType>, ability: String?): Float {
        val chart = types.fold(1f) { acc, type -> acc * TypeChart.getEffectiveness(attacking, type) }
        val key = ability?.trim()?.lowercase() ?: return chart
        return when {
            key == "wonder guard" -> if (chart > 1f) chart else 0f
            key in SOFTENS_SUPER_EFFECTIVE && chart > 1f -> chart * 0.75f
            else -> chart * (ABILITY_MULTIPLIERS[key]?.get(attacking) ?: 1f)
        }
    }

    /** The types [ability] blocks completely, whatever the holder's own types are. */
    fun abilityImmunities(ability: String?): Set<PokemonType> =
        ability?.trim()?.lowercase()?.let { ABILITY_MULTIPLIERS[it] }.orEmpty().filterValues { it == 0f }.keys

    /** One tally per attacking type, always all 18. */
    fun defense(team: List<SynergyMember>): List<DefenseTally> =
        TYPES.map { type -> DefenseTally(type, team.map { defensiveMultiplier(type, it.types, it.ability) }) }

    /** One tally per single defending type, always all 18. */
    fun offense(team: List<SynergyMember>): List<OffenseTally> = TYPES.map { defending ->
        fun strong(member: SynergyMember) = member.moves.filter { it.scalesWithType && effectiveness(it, defending) > 1f }
        OffenseTally(
            defendingType = defending,
            stabMembers = team.count { member -> strong(member).any { it.type in member.types } },
            coverageMembers = team.count { strong(it).isNotEmpty() },
            superEffectiveMoves = team.sumOf { strong(it).size },
            bestMultiplier = team.flatMap { it.moves }.filter { it.scalesWithType }.maxOfOrNull { effectiveness(it, defending) } ?: 0f
        )
    }

    /** The chart, plus the two moves that break it. */
    private fun effectiveness(move: CoverageMove, defending: PokemonType): Float = when {
        move.name.equals("Freeze-Dry", ignoreCase = true) && defending == PokemonType.WATER -> 2f
        move.name.equals("Flying Press", ignoreCase = true) ->
            TypeChart.getEffectiveness(move.type, defending) * TypeChart.getEffectiveness(PokemonType.FLYING, defending)
        else -> TypeChart.getEffectiveness(move.type, defending)
    }
}
