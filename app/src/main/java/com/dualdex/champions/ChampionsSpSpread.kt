package com.dualdex.champions

import com.dualdex.calculator.StatBlock
import com.dualdex.pokemon.NatureInfo

/**
 * A Pokémon Champions Stat Point (SP) spread: 0..[MAX_PER_STAT] per stat, at most
 * [MAX_TOTAL_SP] in total. An instance is always legal; use [validate] to list every
 * problem of raw user input instead of failing on the first one.
 *
 * Champions battles are flat Level 50 and have no IVs (every stat behaves as 31):
 * ```
 * HP    = floor((2*base + 31) / 2) + 60 + SP                    = base + SP + 75
 * other = floor((floor((2*base + 31) / 2) + 5 + SP) * nature)   = floor((base + SP + 20) * nature)
 * ```
 * A base HP of 1 (Shedinja) always yields 1 HP. SP is canonical: 32/32/2 is a legal
 * spread although its EV equivalent (252/252/12) exceeds the main-series 510 EV cap.
 */
data class ChampionsSpSpread(val points: StatBlock) {

    init {
        val problems = validate(points)
        require(problems.isEmpty()) { problems.joinToString("; ") }
    }

    constructor(hp: Int = 0, atk: Int = 0, def: Int = 0, spa: Int = 0, spd: Int = 0, spe: Int = 0) :
        this(StatBlock(hp, atk, def, spa, spd, spe))

    val total: Int get() = BattleStat.total(points)
    val remaining: Int get() = MAX_TOTAL_SP - total

    /** Exact Champions Level 50 stats. */
    fun stats(base: StatBlock, nature: NatureInfo): StatBlock = BattleStat.block { stat ->
        val baseStat = stat.of(base)
        require(baseStat in 1..255) { "Base ${stat.label} must be in 1..255, got $baseStat" }
        val sp = stat.of(points)
        val core = (2 * baseStat + 31) / 2
        when {
            stat != BattleStat.HP -> (core + 5 + sp) * stat.naturePercent(nature) / 100
            baseStat == 1 -> 1
            else -> core + 60 + sp
        }
    }

    /** The EVs that give the same Level 50 stats at 31 IVs. Not subject to the 510 EV cap. */
    fun toEquivalentEvs(): StatBlock = BattleStat.block { stat ->
        val sp = stat.of(points)
        if (sp == 0) 0 else 8 * sp - 4
    }

    companion object {
        const val MAX_PER_STAT = 32
        const val MAX_TOTAL_SP = 66

        /** Every rule [points] breaks, in stat order; empty when legal. */
        fun validate(points: StatBlock): List<String> {
            val problems = BattleStat.values().mapNotNull { stat ->
                val value = stat.of(points)
                when {
                    value < 0 -> "${stat.label} SP cannot be negative ($value)"
                    value > MAX_PER_STAT -> "${stat.label} SP $value exceeds $MAX_PER_STAT"
                    else -> null
                }
            }
            // Long: six huge values must not wrap into a legal-looking total.
            val total = BattleStat.values().sumOf { it.of(points).toLong() }
            return if (total > MAX_TOTAL_SP) problems + "SP total $total exceeds $MAX_TOTAL_SP" else problems
        }

        /** The classic 32/32/2: two maximised stats and the two left-over points. */
        fun maxed(first: BattleStat, second: BattleStat, leftover: BattleStat = BattleStat.HP): ChampionsSpSpread {
            require(setOf(first, second, leftover).size == 3) { "32/32/2 needs three different stats" }
            return ChampionsSpSpread(
                BattleStat.block { stat ->
                    when (stat) {
                        first, second -> MAX_PER_STAT
                        leftover -> MAX_TOTAL_SP - 2 * MAX_PER_STAT
                        else -> 0
                    }
                }
            )
        }
    }
}

/**
 * First-party starting points. [suggestedNature] is only a suggestion. "0 Speed" means 0 SP
 * with a Speed-lowering nature: Champions has no IVs to lower any further.
 */
enum class ChampionsSpPreset(val displayName: String, val spread: ChampionsSpSpread, val suggestedNature: String) {
    FAST_PHYSICAL("Fast physical 32/32/2", ChampionsSpSpread.maxed(BattleStat.ATK, BattleStat.SPE), "Jolly"),
    FAST_SPECIAL("Fast special 32/32/2", ChampionsSpSpread.maxed(BattleStat.SPA, BattleStat.SPE), "Timid"),
    BULKY_PHYSICAL("Bulky physical", ChampionsSpSpread.maxed(BattleStat.HP, BattleStat.ATK, BattleStat.SPD), "Adamant"),
    BULKY_SPECIAL("Bulky special", ChampionsSpSpread.maxed(BattleStat.HP, BattleStat.SPA, BattleStat.DEF), "Modest"),
    MIXED_WALL("Mixed wall", ChampionsSpSpread(hp = 32, def = 17, spd = 17), "Calm"),
    TRICK_ROOM_PHYSICAL("Trick Room physical, 0 Speed", ChampionsSpSpread.maxed(BattleStat.HP, BattleStat.ATK, BattleStat.DEF), "Brave"),
    TRICK_ROOM_SPECIAL("Trick Room special, 0 Speed", ChampionsSpSpread.maxed(BattleStat.HP, BattleStat.SPA, BattleStat.DEF), "Quiet")
}
