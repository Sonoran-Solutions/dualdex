package com.dualdex.tactics

import java.math.BigInteger

/** Stealth Rock damage as `1/denominator` of max HP, keyed by the defender's Rock effectiveness. */
enum class StealthRockDamage(val denominator: Int) {
    QUARTER_EFFECTIVE(32), HALF_EFFECTIVE(16), NEUTRAL(8), DOUBLE_EFFECTIVE(4), QUADRUPLE_EFFECTIVE(2);

    companion object {
        /** Null for an effectiveness outside the five dual-type products (e.g. an unknown typing). */
        fun forEffectiveness(rockEffectiveness: Double): StealthRockDamage? = when (rockEffectiveness) {
            0.25 -> QUARTER_EFFECTIVE
            0.5 -> HALF_EFFECTIVE
            1.0 -> NEUTRAL
            2.0 -> DOUBLE_EFFECTIVE
            4.0 -> QUADRUPLE_EFFECTIVE
            else -> null
        }
    }
}

enum class ResidualItem { NONE, LEFTOVERS, BLACK_SLUDGE }

enum class ResidualWeather { NONE, SANDSTORM, HAIL }

enum class ResidualStatus { NONE, BURN, POISON, TOXIC }

/** Single-use healing berries. The pinch pair heals 1/3 (Gen 8+) or 1/2 (Gen 7) of max HP. */
enum class HealingBerry(val label: String) {
    NONE(""), SITRUS("Sitrus Berry"), ORAN("Oran Berry"), PINCH_THIRD("pinch berry"), PINCH_HALF("pinch berry")
}

/**
 * Everything besides the hits themselves that changes the defender's HP. Every field is an explicit
 * assertion by the caller; nothing here is inferred from hidden foe state.
 */
data class TurnResidualConfig(
    val generation: Int = 3,
    val stealthRock: StealthRockDamage? = null,
    val spikesLayers: Int = 0,
    /** False for Flying types: Spikes then deal nothing. */
    val grounded: Boolean = true,
    val item: ResidualItem = ResidualItem.NONE,
    /** Black Sludge heals Poison types and damages everyone else. */
    val isPoisonType: Boolean = false,
    val weather: ResidualWeather = ResidualWeather.NONE,
    val weatherImmune: Boolean = false,
    val status: ResidualStatus = ResidualStatus.NONE,
    /** Toxic multiplier `n` applied at the end of the first planned turn. */
    val toxicCounter: Int = 1,
    val berry: HealingBerry = HealingBerry.NONE,
    /** Raises the pinch-berry threshold from 25% to 50%. */
    val gluttony: Boolean = false,
    val focusSash: Boolean = false,
    /** Sturdy only survives a full-HP hit from Gen 5; earlier it blocks one-hit-KO moves only. */
    val sturdy: Boolean = false
) {
    /** The rule behind every active effect, including those that depend on the generation. */
    fun assumptionLabels(): List<String> = buildList {
        stealthRock?.let { add("Stealth Rock 1/${it.denominator} max HP") }
        if (spikesLayers > 0) add(if (grounded) "Spikes 1/${spikesDenominator(spikesLayers)} max HP" else "Spikes miss Flying types")
        if (weather != ResidualWeather.NONE) {
            val name = if (weather == ResidualWeather.HAIL) "Hail" else "Sandstorm"
            add(if (weatherImmune) "$name: target is immune" else "$name 1/16 max HP")
        }
        when (item) {
            ResidualItem.LEFTOVERS -> add("Leftovers heal 1/16 max HP")
            ResidualItem.BLACK_SLUDGE -> add(if (isPoisonType) "Black Sludge heals 1/16 max HP" else "Black Sludge costs 1/8 max HP")
            ResidualItem.NONE -> Unit
        }
        when (status) {
            ResidualStatus.BURN -> add(if (generation >= 7) "Burn 1/16 max HP (Gen 7+)" else "Burn 1/8 max HP (Gen 3-6)")
            ResidualStatus.POISON -> add("Poison 1/8 max HP")
            ResidualStatus.TOXIC -> add("Toxic ⌊max HP/16⌋×n, n counted from $toxicCounter")
            ResidualStatus.NONE -> Unit
        }
        val pinchThreshold = if (gluttony) "1/2" else "1/4"
        when (berry) {
            HealingBerry.SITRUS -> add("Sitrus Berry heals ${if (generation >= 4) "1/4 max HP" else "30 HP"} once at 1/2 HP")
            HealingBerry.ORAN -> add("Oran Berry heals 10 HP once at 1/2 HP")
            HealingBerry.PINCH_THIRD -> add("Pinch berry heals 1/3 max HP once at $pinchThreshold HP")
            HealingBerry.PINCH_HALF -> add("Pinch berry heals 1/2 max HP once at $pinchThreshold HP")
            HealingBerry.NONE -> Unit
        }
        if (focusSash) add("Focus Sash survives one hit from full HP at 1 HP")
        if (sturdy && generation >= 5) add("Sturdy survives a hit from full HP at 1 HP")
    }
}

private fun spikesDenominator(layers: Int): Int = when (layers) { 1 -> 8; 2 -> 6; else -> 4 }

/** Rolls of a critical hit, used with probability `chanceNumerator / chanceDenominator`. */
data class CritModel(val rolls: List<Int>, val chanceNumerator: Int, val chanceDenominator: Int)

/** Exact probability in lowest terms. */
data class ExactProbability private constructor(val numerator: BigInteger, val denominator: BigInteger) {
    val isCertain: Boolean get() = numerator == denominator
    val isImpossible: Boolean get() = numerator.signum() == 0

    fun toDouble(): Double = numerator.toBigDecimal().divide(denominator.toBigDecimal(), java.math.MathContext.DECIMAL64).toDouble()

    /**
     * One-decimal percentage. `100.0%` and `0.0%` are reserved for a certain and an impossible
     * event; anything that would merely round there reads `>99.9%` or `<0.1%`.
     */
    fun toPercentText(): String {
        if (isCertain) return "100.0%"
        if (isImpossible) return "0.0%"
        val thousand = BigInteger.valueOf(1000)
        val two = BigInteger.valueOf(2)
        // Round half up in integer tenths of a percent.
        val tenths = (numerator * thousand * two + denominator).divide(denominator * two).toInt()
        return when (tenths) {
            0 -> "<0.1%"
            1000 -> ">99.9%"
            else -> "${tenths / 10}.${tenths % 10}%"
        }
    }

    companion object {
        fun of(numerator: BigInteger, denominator: BigInteger): ExactProbability {
            require(denominator.signum() > 0 && numerator.signum() >= 0 && numerator <= denominator)
            val gcd = numerator.gcd(denominator)
            return ExactProbability(numerator / gcd, denominator / gcd)
        }
    }
}

sealed class KoPlanOutcome {
    data class Planned(val plan: KoPlan) : KoPlanOutcome()

    /** The inputs cannot describe a real matchup; no probability is offered. */
    data class Refused(val reason: String) : KoPlanOutcome()
}

/**
 * Cumulative KO probabilities. [koByTurn]`[n - 1]` is the chance the defender has fainted by the end
 * of turn `n`, residuals included; [koOnHitByTurn] excludes turn `n`'s own end-of-turn residuals.
 * Both hold one entry per planned turn.
 */
data class KoPlan(
    val koByTurn: List<ExactProbability>,
    val koOnHitByTurn: List<ExactProbability>,
    /** Entry hazards alone leave the defender at 0 HP. */
    val faintsOnEntry: Boolean,
    val summary: String
) {
    /** Null for a turn the plan does not reach: the PP ran out, which is not a 0% chance. */
    val ohko: ExactProbability? get() = koByTurn.getOrNull(0)
    val twoHitKo: ExactProbability? get() = koByTurn.getOrNull(1)
    val threeHitKo: ExactProbability? get() = koByTurn.getOrNull(2)
    val fourHitKo: ExactProbability? get() = koByTurn.getOrNull(3)

    /** Every turn's cumulative chance, or null when the turns do not differ. */
    val cumulativeText: String?
        get() = if (koByTurn.distinct().size <= 1) null
            else koByTurn.withIndex().joinToString(" · ", prefix = "KO by end of turn: ") { (i, chance) ->
                "T${i + 1} ${chance.toPercentText()}"
            }
}

/**
 * Exact multi-turn KO engine. The state is a probability mass function over `(HP, berry eaten, sash
 * used)` whose integer weights share one denominator per turn, so no probability is ever rounded.
 *
 * Turn order: hit (Sturdy / Focus Sash), berry, weather, Leftovers / Black Sludge, status, with the
 * berry re-checked after each loss. The same move is assumed to connect every turn.
 */
object MultiTurnKoPlanner {
    const val MAX_TURNS = 4

    /** Far above any real HP stat; bounds the number of PMF states a bad read could allocate. */
    const val MAX_SUPPORTED_HP = 10_000
    const val MAX_ROLLS = 256
    const val MAX_CRIT_DENOMINATOR = 65_536

    private data class State(val hp: Int, val berryUsed: Boolean, val sashUsed: Boolean)

    /** Which conditional effects actually fired on some path, so the summary names no idle ones. */
    private data class Trace(var berry: Boolean = false, var sash: Boolean = false, var sturdy: Boolean = false)

    fun plan(
        rolls: List<Int>,
        currentHp: Int,
        maxHp: Int,
        config: TurnResidualConfig = TurnResidualConfig(),
        crit: CritModel? = null,
        /** Fewer than [MAX_TURNS] when the move runs out of PP first. */
        turns: Int = MAX_TURNS
    ): KoPlanOutcome {
        require(turns in 1..MAX_TURNS)
        refusalReason(rolls, currentHp, maxHp, config, crit)?.let { return KoPlanOutcome.Refused(it) }

        val (hits, turnDenominator) = hitWeights(rolls, crit)
        val trace = Trace()
        val entry = applyEntry(currentHp, maxHp, config, trace)
        var alive: Map<State, BigInteger> = if (entry.hp > 0) mapOf(entry to BigInteger.ONE) else emptyMap()
        var fainted = if (entry.hp > 0) BigInteger.ZERO else BigInteger.ONE
        var total = BigInteger.ONE

        val byTurn = ArrayList<ExactProbability>(MAX_TURNS)
        val onHit = ArrayList<ExactProbability>(MAX_TURNS)
        // traces[n] is what had fired by the end of turn n; traces[0] is the entry step.
        val traces = arrayListOf(trace.copy())

        for (turn in 1..turns) {
            total *= turnDenominator
            fainted *= turnDenominator

            val afterHit = HashMap<State, BigInteger>()
            for ((state, weight) in alive) {
                for ((damage, hitWeight) in hits) {
                    val next = applyHit(state, damage, maxHp, config, trace)
                    val mass = weight * hitWeight
                    if (next.hp <= 0) fainted += mass else afterHit.merge(next, mass, BigInteger::add)
                }
            }
            onHit += ExactProbability.of(fainted, total)

            val afterResiduals = HashMap<State, BigInteger>()
            for ((state, mass) in afterHit) {
                val next = applyEndOfTurn(state, maxHp, config, turn, trace)
                if (next.hp <= 0) fainted += mass else afterResiduals.merge(next, mass, BigInteger::add)
            }
            byTurn += ExactProbability.of(fainted, total)
            alive = afterResiduals
            traces += trace.copy()
        }

        return KoPlanOutcome.Planned(
            KoPlan(
                koByTurn = byTurn,
                koOnHitByTurn = onHit,
                faintsOnEntry = entry.hp <= 0,
                summary = summarize(byTurn, onHit, entry.hp <= 0, config, traces)
            )
        )
    }

    private fun refusalReason(
        rolls: List<Int>, currentHp: Int, maxHp: Int, config: TurnResidualConfig, crit: CritModel?
    ): String? = when {
        rolls.isEmpty() -> "No damage rolls"
        rolls.size > MAX_ROLLS -> "Too many damage rolls"
        rolls.any { it < 0 } -> "Negative damage roll"
        maxHp <= 0 -> "Max HP must be positive"
        maxHp > MAX_SUPPORTED_HP -> "Max HP exceeds $MAX_SUPPORTED_HP"
        currentHp !in 1..maxHp -> "Current HP must be between 1 and max HP"
        crit != null && crit.rolls.isEmpty() -> "No critical-hit rolls"
        crit != null && crit.rolls.size > MAX_ROLLS -> "Too many critical-hit rolls"
        crit != null && crit.rolls.any { it < 0 } -> "Negative critical-hit roll"
        crit != null && crit.chanceDenominator !in 1..MAX_CRIT_DENOMINATOR -> "Invalid critical-hit chance"
        crit != null && crit.chanceNumerator !in 0..crit.chanceDenominator ->
            "Critical-hit chance must be between 0 and 1"
        config.generation !in 1..9 -> "Unknown generation"
        config.spikesLayers !in 0..3 -> "Spikes layers must be between 0 and 3"
        config.toxicCounter !in 1..15 -> "Toxic counter must be between 1 and 15"
        config.generation < 4 && config.stealthRock != null -> "Stealth Rock does not exist before Gen 4"
        config.generation < 4 && config.focusSash -> "Focus Sash does not exist before Gen 4"
        config.generation < 4 && config.item == ResidualItem.BLACK_SLUDGE -> "Black Sludge does not exist before Gen 4"
        // One held item: two would let a single plan claim effects no battle can combine.
        listOf(config.item != ResidualItem.NONE, config.berry != HealingBerry.NONE, config.focusSash).count { it } > 1 ->
            "Only one held item can be planned"
        else -> null
    }

    /** Integer weight per distinct damage value, and their common denominator for one turn. */
    private fun hitWeights(rolls: List<Int>, crit: CritModel?): Pair<Map<Int, BigInteger>, BigInteger> {
        val weights = HashMap<Int, BigInteger>()
        val critRollCount = crit?.rolls?.size ?: 1
        val critNumerator = crit?.chanceNumerator ?: 0
        val critDenominator = crit?.chanceDenominator ?: 1
        val normalWeight = BigInteger.valueOf((critDenominator - critNumerator).toLong() * critRollCount)
        val critWeight = BigInteger.valueOf(critNumerator.toLong() * rolls.size)
        if (normalWeight.signum() > 0) rolls.forEach { weights.merge(it, normalWeight, BigInteger::add) }
        if (critWeight.signum() > 0) crit!!.rolls.forEach { weights.merge(it, critWeight, BigInteger::add) }
        return weights to BigInteger.valueOf(critDenominator.toLong() * rolls.size * critRollCount)
    }

    private fun fraction(maxHp: Int, denominator: Int): Int = (maxHp / denominator).coerceAtLeast(1)

    private fun applyEntry(currentHp: Int, maxHp: Int, config: TurnResidualConfig, trace: Trace): State {
        val hp = currentHp - entryDamage(maxHp, config)
        return eatBerry(State(hp, berryUsed = false, sashUsed = false), maxHp, config, trace)
    }

    /** HP lost to the configured entry hazards. Shared with [SwitchInDangerAnalyzer]. */
    internal fun entryDamage(maxHp: Int, config: TurnResidualConfig): Int {
        var damage = 0
        config.stealthRock?.let { damage += fraction(maxHp, it.denominator) }
        if (config.spikesLayers > 0 && config.grounded) damage += fraction(maxHp, spikesDenominator(config.spikesLayers))
        return damage
    }

    private fun applyHit(state: State, damage: Int, maxHp: Int, config: TurnResidualConfig, trace: Trace): State {
        val hp = state.hp - damage
        if (hp <= 0 && state.hp == maxHp) {
            // Sturdy resolves first, so a Sturdy holder keeps its Focus Sash.
            if (config.sturdy && config.generation >= 5) {
                trace.sturdy = true
                return eatBerry(state.copy(hp = 1), maxHp, config, trace)
            }
            if (config.focusSash && !state.sashUsed) {
                trace.sash = true
                return state.copy(hp = 1, sashUsed = true)
            }
        }
        return eatBerry(state.copy(hp = hp), maxHp, config, trace)
    }

    private fun applyEndOfTurn(start: State, maxHp: Int, config: TurnResidualConfig, turn: Int, trace: Trace): State {
        var state = start
        fun change(delta: Int) {
            if (state.hp <= 0) return
            state = eatBerry(state.copy(hp = minOf(maxHp, state.hp + delta)), maxHp, config, trace)
        }
        if (config.weather != ResidualWeather.NONE && !config.weatherImmune) change(-fraction(maxHp, 16))
        when (config.item) {
            ResidualItem.LEFTOVERS -> change(fraction(maxHp, 16))
            ResidualItem.BLACK_SLUDGE -> change(if (config.isPoisonType) fraction(maxHp, 16) else -fraction(maxHp, 8))
            ResidualItem.NONE -> Unit
        }
        when (config.status) {
            ResidualStatus.BURN -> change(-fraction(maxHp, if (config.generation >= 7) 16 else 8))
            ResidualStatus.POISON -> change(-fraction(maxHp, 8))
            ResidualStatus.TOXIC -> {
                // The sixteenth is floored (minimum 1) before it is multiplied: pokeemerald
                // src/battle_util.c, ENDTURN_BAD_POISON.
                val counter = (config.toxicCounter + turn - 1).coerceAtMost(15)
                change(-fraction(maxHp, 16) * counter)
            }
            ResidualStatus.NONE -> Unit
        }
        return state
    }

    private fun eatBerry(state: State, maxHp: Int, config: TurnResidualConfig, trace: Trace): State {
        if (config.berry == HealingBerry.NONE || state.berryUsed || state.hp <= 0) return state
        val pinch = config.berry == HealingBerry.PINCH_THIRD || config.berry == HealingBerry.PINCH_HALF
        // HP is integral, so `hp * k <= maxHp` is the exact fraction test.
        val thresholdDenominator = if (pinch && !config.gluttony) 4 else 2
        if (state.hp * thresholdDenominator > maxHp) return state
        val heal = when (config.berry) {
            HealingBerry.SITRUS -> if (config.generation >= 4) fraction(maxHp, 4) else 30
            HealingBerry.ORAN -> 10
            HealingBerry.PINCH_THIRD -> fraction(maxHp, 3)
            HealingBerry.PINCH_HALF -> fraction(maxHp, 2)
            HealingBerry.NONE -> 0
        }
        trace.berry = true
        return state.copy(hp = minOf(maxHp, state.hp + heal), berryUsed = true)
    }

    private fun summarize(
        byTurn: List<ExactProbability>,
        onHit: List<ExactProbability>,
        faintsOnEntry: Boolean,
        config: TurnResidualConfig,
        traces: List<Trace>
    ): String {
        val hazards = buildList {
            if (config.stealthRock != null) add("Stealth Rock")
            if (config.spikesLayers > 0 && config.grounded) add("Spikes")
        }
        if (faintsOnEntry) return "faints on entry to ${hazards.joinToString(" & ")}"

        val first = byTurn.indexOfFirst { !it.isImpossible }
        // With no KO in range every configured effect had its chance to matter.
        val turnIndex = if (first >= 0) first else byTurn.lastIndex
        val lastResidualsMatter = first < 0 || byTurn[turnIndex] != onHit[turnIndex]
        val residualsActed = turnIndex > 0 || lastResidualsMatter
        val trace = traces[turnIndex + 1]
        // A berry eaten by this turn's survivors cannot have changed this turn's KO chance.
        val berryActed = if (lastResidualsMatter) trace.berry else traces[turnIndex].berry
        val effects = buildList {
            if (residualsActed) when (config.item) {
                ResidualItem.LEFTOVERS -> add("Leftovers")
                ResidualItem.BLACK_SLUDGE -> add("Black Sludge")
                ResidualItem.NONE -> Unit
            }
            if (berryActed) add(config.berry.label)
            if (trace.sash) add("Focus Sash")
            if (trace.sturdy) add("Sturdy")
            addAll(hazards)
            if (residualsActed && !config.weatherImmune) when (config.weather) {
                ResidualWeather.SANDSTORM -> add("Sandstorm")
                ResidualWeather.HAIL -> add("Hail")
                ResidualWeather.NONE -> Unit
            }
            if (residualsActed) when (config.status) {
                ResidualStatus.BURN -> add("burn")
                ResidualStatus.POISON -> add("poison")
                ResidualStatus.TOXIC -> add("Toxic")
                ResidualStatus.NONE -> Unit
            }
        }
        val suffix = when (effects.size) {
            0 -> ""
            1 -> " after ${effects[0]}"
            else -> " after ${effects.dropLast(1).joinToString(", ")} & ${effects.last()}"
        }

        if (first < 0) return "no KO within ${byTurn.size} ${if (byTurn.size == 1) "hit" else "hits"}$suffix"
        if (byTurn[first].isCertain) return "guaranteed ${koName(first + 1)}$suffix"
        val guaranteed = byTurn.indexOfFirst { it.isCertain }
        val fallback = if (guaranteed > 0) " (guaranteed ${koName(guaranteed + 1)})" else ""
        return "${byTurn[first].toPercentText()} chance to ${koName(first + 1)}$fallback$suffix"
    }

    private fun koName(turns: Int): String = if (turns == 1) "OHKO" else "${turns}HKO"
}
