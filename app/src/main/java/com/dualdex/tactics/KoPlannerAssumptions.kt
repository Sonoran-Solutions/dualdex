package com.dualdex.tactics

import com.dualdex.battle.StatusCondition
import com.dualdex.pokemon.PokemonType

/** Held items the player can assume for a what-if plan. */
enum class AssumedItem(val label: String, val minGeneration: Int) {
    NONE("none", 1),
    LEFTOVERS("Leftovers", 2),
    SITRUS("Sitrus Berry", 3),
    ORAN("Oran Berry", 3),
    PINCH("Pinch berry", 7),
    BLACK_SLUDGE("Black Sludge", 4),
    FOCUS_SASH("Focus Sash", 4)
}

/** What-if conditions picked by the player. None of them is read from, or confirmed for, the foe. */
data class KoPlannerAssumptions(
    val item: AssumedItem = AssumedItem.NONE,
    val weather: ResidualWeather = ResidualWeather.NONE,
    val stealthRock: Boolean = false,
    val spikesLayers: Int = 0,
    val sturdy: Boolean = false,
    /** Null follows [visibleStatus]. */
    val status: ResidualStatus? = null
) {
    fun nextItem(generation: Int): KoPlannerAssumptions {
        val choices = AssumedItem.values().filter { generation >= it.minGeneration }
        return copy(item = choices[(choices.indexOf(item) + 1) % choices.size])
    }

    fun nextWeather(): KoPlannerAssumptions =
        copy(weather = ResidualWeather.values()[(weather.ordinal + 1) % ResidualWeather.values().size])

    fun nextStatus(current: ResidualStatus): KoPlannerAssumptions =
        copy(status = ResidualStatus.values()[(current.ordinal + 1) % ResidualStatus.values().size])

    fun nextSpikes(): KoPlannerAssumptions = copy(spikesLayers = (spikesLayers + 1) % 4)

    /** Drops anything [generation] lacks, so a profile switch cannot leave a stale assumption. */
    fun toConfig(
        generation: Int,
        defenderTypes: List<PokemonType>,
        rockEffectiveness: Double,
        visibleStatus: ResidualStatus = ResidualStatus.NONE,
        entryHazards: Boolean = true
    ): TurnResidualConfig {
        val usableItem = item.takeIf { generation >= it.minGeneration } ?: AssumedItem.NONE
        return TurnResidualConfig(
            generation = generation,
            stealthRock = if (!entryHazards || !stealthRock || generation < 4) null
                else StealthRockDamage.forEffectiveness(rockEffectiveness),
            spikesLayers = if (entryHazards) spikesLayers else 0,
            grounded = SwitchInDangerAnalyzer.isGrounded(defenderTypes, ability = null),
            item = when (usableItem) {
                AssumedItem.LEFTOVERS -> ResidualItem.LEFTOVERS
                AssumedItem.BLACK_SLUDGE -> ResidualItem.BLACK_SLUDGE
                else -> ResidualItem.NONE
            },
            isPoisonType = PokemonType.POISON in defenderTypes,
            weather = weather,
            weatherImmune = when (weather) {
                ResidualWeather.SANDSTORM ->
                    defenderTypes.any { it == PokemonType.ROCK || it == PokemonType.GROUND || it == PokemonType.STEEL }
                ResidualWeather.HAIL -> PokemonType.ICE in defenderTypes
                ResidualWeather.NONE -> false
            },
            status = status ?: visibleStatus,
            berry = when (usableItem) {
                AssumedItem.SITRUS -> HealingBerry.SITRUS
                AssumedItem.ORAN -> HealingBerry.ORAN
                AssumedItem.PINCH -> if (generation >= 8) HealingBerry.PINCH_THIRD else HealingBerry.PINCH_HALF
                else -> HealingBerry.NONE
            },
            focusSash = usableItem == AssumedItem.FOCUS_SASH,
            sturdy = sturdy && generation >= 5
        )
    }

    companion object {
        /** The damaging status shown beside the foe's HP bar. */
        fun visibleStatus(condition: StatusCondition): ResidualStatus = when (condition) {
            StatusCondition.BURN -> ResidualStatus.BURN
            StatusCondition.POISON -> ResidualStatus.POISON
            StatusCondition.BAD_POISON -> ResidualStatus.TOXIC
            else -> ResidualStatus.NONE
        }
    }
}
