package com.dualdex.training

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack

/** Speed mechanics that differ between games. */
enum class SpeedRuleset(
    val paralysisDivisor: Int,
    /** Gen III doubles Speed for weather abilities before the stage ratio, so the floor lands differently. */
    val abilityDoublesBeforeStage: Boolean
) {
    GEN_3(4, true),
    GEN_4_TO_6(4, false),
    GEN_7_PLUS(2, false);

    companion object {
        fun forPack(pack: GameDataPack): SpeedRuleset = when {
            // Pinned H&S config sets B_PARALYSIS_SPEED to GEN_3 on a modern engine.
            pack === HeartAndSoul205DataPack -> GEN_4_TO_6
            pack.generation <= 3 -> GEN_3
            pack.generation <= 6 -> GEN_4_TO_6
            else -> GEN_7_PLUS
        }
    }
}

enum class SpeedItem(val names: Set<String>) {
    NONE(emptySet()),
    CHOICE_SCARF(setOf("Choice Scarf")),
    /** Iron Ball, Macho Brace and the Power items all halve Speed. */
    HALVING(setOf("Iron Ball", "Macho Brace") + TrainingStat.entries.map { it.powerItem }),
    /** Doubles Speed for an untransformed Ditto only. */
    QUICK_POWDER(setOf("Quick Powder"));

    companion object {
        fun fromName(name: String?): SpeedItem =
            entries.firstOrNull { item -> item.names.any { it.equals(name, ignoreCase = true) } } ?: NONE
    }
}

enum class SpeedAbility(val displayName: String?) {
    NONE(null),
    SWIFT_SWIM("Swift Swim"),
    CHLOROPHYLL("Chlorophyll"),
    SAND_RUSH("Sand Rush"),
    SLUSH_RUSH("Slush Rush"),
    SURGE_SURFER("Surge Surfer"),
    UNBURDEN("Unburden"),
    QUICK_FEET("Quick Feet"),
    SLOW_START("Slow Start");

    val isWeatherDoubler: Boolean get() = this in SWIFT_SWIM..SLUSH_RUSH
    val isDoubler: Boolean get() = this in SWIFT_SWIM..UNBURDEN

    companion object {
        fun fromName(name: String?): SpeedAbility =
            entries.firstOrNull { it.displayName != null && it.displayName.equals(name, ignoreCase = true) } ?: NONE
    }
}

/**
 * @property abilityActive the ability's trigger (weather, terrain, lost item, first five turns) is met.
 *   Quick Feet ignores it and follows [paralyzed]/[otherStatus].
 * @property otherStatus burned, poisoned, asleep or frozen.
 */
data class SpeedContext(
    val stage: Int = 0,
    val item: SpeedItem = SpeedItem.NONE,
    val ability: SpeedAbility = SpeedAbility.NONE,
    val abilityActive: Boolean = false,
    val paralyzed: Boolean = false,
    val otherStatus: Boolean = false,
    val tailwind: Boolean = false,
    val isDitto: Boolean = false
) {
    init {
        require(stage in -6..6) { "Speed stage must be -6..6, was $stage" }
    }
}

sealed class OutspeedResult {
    data class AlreadyFaster(val speed: Int) : OutspeedResult()

    /** [fitsBudget] is false when the 510 total leaves too few EVs without lowering another stat. */
    data class Achievable(val evsNeeded: Int, val speed: Int, val fitsBudget: Boolean) : OutspeedResult()
    data class UnreachableAtCurrentNatureIv(val bestSpeed: Int) : OutspeedResult()

    /** The active pack has no verified base Speed for the species, so nothing can be projected. */
    object UnverifiedBaseStats : OutspeedResult()
}

data class SpeedBenchmark(
    val baseSpeed: Int,
    /** True for 252 EVs and a Speed-raising nature, false for 0 EVs and a neutral nature. Both use 31 IVs. */
    val maxInvestment: Boolean,
    val speed: Int,
    /** Species whose verified base Speed in the active pack is this one, for recognition only. */
    val examples: List<String>
) {
    val label: String get() = "Base $baseSpeed ${if (maxInvestment) "max Speed" else "uninvested"}"
}

/** Reference-only Speed comparisons: no live opponent data is ever an input. */
object SpeedTierComparator {
    val UNINVESTED_TIERS = listOf(70, 80, 90, 100, 110, 120, 130)
    val MAX_SPEED_TIERS = listOf(80, 100, 110, 130)

    /** Applies [context] to an unmodified Speed stat, flooring after every step as the games do. */
    fun effectiveSpeed(speed: Int, context: SpeedContext, rules: SpeedRuleset): Int {
        require(speed >= 0) { "Speed must not be negative, was $speed" }
        val quickFeet = context.ability == SpeedAbility.QUICK_FEET
        val doublesFirst = rules.abilityDoublesBeforeStage && context.ability.isWeatherDoubler && context.abilityActive

        var result = if (doublesFirst) speed * 2 else speed
        result = if (context.stage >= 0) result * (2 + context.stage) / 2 else result * 2 / (2 - context.stage)

        if (quickFeet) {
            if (context.paralyzed || context.otherStatus) result = result * 150 / 100
        } else if (context.abilityActive && !doublesFirst) {
            if (context.ability.isDoubler) result *= 2
            if (context.ability == SpeedAbility.SLOW_START) result /= 2
        }
        // Unburden only starts once the held item is gone, so that item no longer changes Speed.
        val itemLost = context.ability == SpeedAbility.UNBURDEN && context.abilityActive
        when (if (itemLost) SpeedItem.NONE else context.item) {
            SpeedItem.CHOICE_SCARF -> result = result * 150 / 100
            SpeedItem.HALVING -> result /= 2
            SpeedItem.QUICK_POWDER -> if (context.isDitto) result *= 2
            SpeedItem.NONE -> Unit
        }
        if (context.tailwind) result *= 2
        if (context.paralyzed && !quickFeet) result /= rules.paralysisDivisor
        return result
    }

    fun benchmarkSpeed(baseSpeed: Int, maxInvestment: Boolean, level: Int): Int =
        if (maxInvestment) EvTrainingPlanner.nonHp(baseSpeed, 31, 252, level, 11)
        else EvTrainingPlanner.nonHp(baseSpeed, 31, 0, level, 10)

    /** The reference tiers at [level], slowest first. */
    fun benchmarks(pack: GameDataPack, level: Int): List<SpeedBenchmark> {
        val examples = examplesByBaseSpeed(pack)
        return (UNINVESTED_TIERS.map { it to false } + MAX_SPEED_TIERS.map { it to true })
            .map { (base, max) -> SpeedBenchmark(base, max, benchmarkSpeed(base, max, level), examples[base].orEmpty()) }
            .sortedBy { it.speed }
    }

    private fun examplesByBaseSpeed(pack: GameDataPack): Map<Int, List<String>> {
        // The Gen III pack shares a database that also lists later species.
        val lastDex = if (pack.generation == 3) 386 else 1025
        return (1..lastDex)
            .filter { dex -> pack.romSpeciesIdForNationalDex(dex)?.let(pack::hasVerifiedBaseStats) == true }
            .mapNotNull(pack::getSpeciesByNationalDex)
            .groupBy(SpeciesInfo::baseSpe, SpeciesInfo::name)
            .mapValues { (_, names) -> names.distinct().take(2) }
    }

    /**
     * Fewest extra Speed EVs that make the player's Pokémon strictly faster than [targetSpeed].
     * [context] applies to the player's side only.
     */
    fun evsToOutspeed(
        speed: StatInputs,
        currentEv: Int,
        remainingTotalEvs: Int,
        level: Int,
        targetSpeed: Int,
        rules: SpeedRuleset,
        context: SpeedContext = SpeedContext()
    ): OutspeedResult {
        require(speed.stat == TrainingStat.SPEED) { "Expected Speed inputs, was ${speed.stat}" }
        fun at(ev: Int) = effectiveSpeed(speed.at(ev, level), context, rules)
        val now = at(currentEv)
        if (now > targetSpeed) return OutspeedResult.AlreadyFaster(now)
        val ev = (currentEv + 1..EvCapRuleset.EFFECTIVE_STAT_MAX).firstOrNull { at(it) > targetSpeed }
            ?: return OutspeedResult.UnreachableAtCurrentNatureIv(at(maxOf(currentEv, EvCapRuleset.EFFECTIVE_STAT_MAX)))
        val needed = ev - currentEv
        return OutspeedResult.Achievable(needed, at(ev), needed <= remainingTotalEvs)
    }

    /** [evsToOutspeed] against a reference Pokémon of [targetBaseSpeed] at the same [level]. */
    fun evsToOutspeedBase(
        report: EvTrainingReport,
        targetBaseSpeed: Int,
        maxInvestment: Boolean,
        level: Int,
        rules: SpeedRuleset,
        context: SpeedContext = SpeedContext()
    ): OutspeedResult {
        val own = report[TrainingStat.SPEED]
        val inputs = own.projection?.inputs ?: return OutspeedResult.UnverifiedBaseStats
        return evsToOutspeed(
            inputs, own.ev, report.remainingTotalEvs, level,
            benchmarkSpeed(targetBaseSpeed, maxInvestment, level), rules, context
        )
    }
}
