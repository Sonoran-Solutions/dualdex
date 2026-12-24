package com.dualdex.tactics

import com.dualdex.battle.MoveEffectiveness
import com.dualdex.battle.SpeedComparison
import com.dualdex.battle.StatStages
import com.dualdex.battle.SwitchAdvisor
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesInfo

/** How dangerous it is to switch a benched Pokémon into the active foe, safest first. */
enum class SwitchInTier(val label: String) {
    SAFE_WALL("Safe wall"),
    PIVOT_OK("Pivot OK"),
    RISKY_2HKO("Risky: 2HKO"),
    DANGER_OHKO("Danger: OHKO")
}

/**
 * The active foe as the player is entitled to see it. There is deliberately no field for unrevealed
 * moves, held item, ability, IVs, EVs, or nature, so nothing downstream can leak one.
 */
data class KnownFoe(
    val species: SpeciesInfo,
    val types: List<PokemonType>,
    val level: Int,
    val currentHp: Int,
    /** Only moves the foe has been seen using this battle. */
    val revealedMoves: List<MoveInfo> = emptyList(),
    /** Effective Speed when it is known, otherwise null: no speed claim is then made. */
    val speed: Int? = null,
    /** Visible stat stages; null means they were not read. */
    val stages: StatStages? = null
)

data class SwitchInHit(val minDamage: Int, val maxDamage: Int)

/** Pluggable calculator. Returning null means "not authorized"; the analyzer then estimates instead. */
interface SwitchInDamageEvaluator {
    fun foeHitsBench(benchSlot: Int, move: MoveInfo): SwitchInHit?
    fun benchHitsFoe(benchSlot: Int, move: MoveInfo): SwitchInHit?
}

/** Entry hazards on the player's side, asserted by the player. */
data class SwitchInHazards(val stealthRock: Boolean = false, val spikesLayers: Int = 0)

data class RevengeKo(val moveName: String, val hits: Int) {
    val label: String get() = "Revenge ${if (hits == 1) "OHKO" else "${hits}HKO"}"
}

data class SwitchInAssessment(
    val slot: Int,
    val name: String,
    /** Null when the threat cannot be bounded; see [note]. */
    val tier: SwitchInTier?,
    /** Entry hazards plus the worst single hit, as a floored percentage of *current* HP. */
    val worstPercentOfCurrentHp: Int?,
    val worstThreat: String?,
    val usedCalculator: Boolean,
    val revengeKo: RevengeKo?,
    val note: String? = null
)

data class SwitchInReport(
    /** What the threat list is based on, e.g. `STAB estimate · no foe moves revealed`. */
    val basis: String,
    val assumptions: String,
    val assessments: List<SwitchInAssessment>
)

object SwitchInDangerAnalyzer {
    const val NO_MOVES_BASIS = "STAB estimate · no foe moves revealed"
    const val NO_ATTACKS_BASIS = "STAB estimate · no attacking foe moves revealed"
    const val ASSUMPTIONS = "Assumes a foe with 31 IVs, no EVs, and no item or ability; max roll, no crit"

    /** Stand-in power for an unseen STAB move (Surf / Thunderbolt class). */
    private const val STAB_BASELINE_POWER = 90
    private const val MOVE_SLOTS = 4

    private data class Threat(val name: String, val maxDamage: Int, val multiplier: Double, val calculated: Boolean)

    fun analyze(
        party: List<ParsedPokemon>,
        activeSlot: Int,
        foe: KnownFoe,
        rules: TacticsRules,
        hazards: SwitchInHazards = SwitchInHazards(),
        evaluator: SwitchInDamageEvaluator? = null
    ): SwitchInReport {
        val attacks = foe.revealedMoves.filter { it.category != MoveCategory.STATUS }
        val movesetComplete = foe.revealedMoves.size >= MOVE_SLOTS
        val basis = when {
            foe.revealedMoves.isEmpty() -> NO_MOVES_BASIS
            attacks.isEmpty() -> NO_ATTACKS_BASIS
            movesetComplete -> "All 4 foe moves revealed"
            else -> "${foe.revealedMoves.size} foe ${if (foe.revealedMoves.size == 1) "move" else "moves"} revealed · others unknown"
        }
        val assessments = party.mapIndexedNotNull { slot, mon ->
            if (!SwitchAdvisor.isEligibleBenchMember(slot, activeSlot, mon)) return@mapIndexedNotNull null
            assess(slot, mon, foe, attacks, movesetComplete, rules, hazards, evaluator)
        }.sortedWith(
            compareBy<SwitchInAssessment> { it.tier?.ordinal ?: Int.MAX_VALUE }
                .thenBy { it.worstPercentOfCurrentHp ?: Int.MAX_VALUE }
                .thenBy { it.slot }
        )
        return SwitchInReport(basis, ASSUMPTIONS, assessments)
    }

    private fun assess(
        slot: Int,
        mon: ParsedPokemon,
        foe: KnownFoe,
        attacks: List<MoveInfo>,
        movesetComplete: Boolean,
        rules: TacticsRules,
        hazards: SwitchInHazards,
        evaluator: SwitchInDamageEvaluator?
    ): SwitchInAssessment {
        val name = rules.nameOf(mon)
        val types = rules.typesOf(mon)
        if (types.isEmpty()) {
            return SwitchInAssessment(slot, name, null, null, null, false, null, "Typing unknown for this ROM")
        }
        val ability = rules.abilityOf(mon)
        fun taken(type: PokemonType): Double =
            DefensiveAbilities.apply(ability, type, rules.chart.effectiveness(type, types), rules.chart.generation)

        val threats = ArrayList<Threat>()
        val unmodelled = ArrayList<String>()
        for (move in attacks) {
            val multiplier = taken(move.type)
            val hit = if (multiplier == 0.0) null else evaluator?.foeHitsBench(slot, move)
            val damage = when {
                multiplier == 0.0 -> 0
                hit != null -> hit.maxDamage
                else -> estimateMaxDamage(move.power, move, foeAttack(foe, move.category), benchDefense(mon, move.category),
                    foe.level, move.type in foe.types, multiplier)
            }
            if (damage == null) unmodelled += move.name
            else threats += Threat(move.name, damage, multiplier, hit != null)
        }
        if (attacks.isEmpty()) {
            for (type in foe.types) {
                val multiplier = taken(type)
                // Without the physical/special split the type decides the category; with it, take the worse side.
                val categories = if (rules.pack.hasPhysicalSpecialSplit) listOf(MoveCategory.PHYSICAL, MoveCategory.SPECIAL)
                    else listOf(MoveEffectiveness.categoryForType(type))
                val damage = categories.map {
                    estimateMaxDamage(STAB_BASELINE_POWER, null, foeAttack(foe, it), benchDefense(mon, it), foe.level, true, multiplier)
                }.let { sides -> if (sides.any { it == null }) null else sides.maxOf { it!! } }
                if (damage == null) unmodelled += "${type.displayName} STAB"
                else threats += Threat("${type.displayName} STAB", damage, multiplier, false)
            }
        }

        val hazardDamage = hazardDamage(mon, types, ability, rules, hazards)
        val revenge = if (mon.currentHp > hazardDamage) revengeKo(slot, mon, types, foe, rules, evaluator) else null
        val worst = threats.maxWithOrNull(compareBy<Threat> { it.maxDamage }.thenBy { it.multiplier })
        val cost = hazardDamage.toLong() + (worst?.maxDamage ?: 0)
        val percent = (cost * 100 / mon.currentHp).toInt()
        val knownResisted = threats.all { it.multiplier < 1.0 }
        // An incomplete moveset may still hide the foe's own-type attacks, whose types are public.
        val stabWeak = !movesetComplete && foe.types.any { taken(it) > 1.0 }
        val bounded = when {
            percent >= 100 -> SwitchInTier.DANGER_OHKO
            percent >= 50 -> SwitchInTier.RISKY_2HKO
            // Below here a threat of unknown size could still be the worst one.
            unmodelled.isNotEmpty() || worst == null -> null
            percent < 30 && knownResisted && !stabWeak -> SwitchInTier.SAFE_WALL
            else -> SwitchInTier.PIVOT_OK
        }
        val note = when {
            mon.currentHp <= hazardDamage -> "Faints to entry hazards"
            unmodelled.isNotEmpty() -> "Damage unknown: ${unmodelled.joinToString(", ")}"
            else -> null
        }
        return SwitchInAssessment(
            slot = slot,
            name = name,
            tier = bounded,
            worstPercentOfCurrentHp = percent.takeIf { bounded != null },
            worstThreat = worst?.name,
            usedCalculator = worst?.calculated == true,
            revengeKo = revenge,
            note = note
        )
    }

    private fun hazardDamage(
        mon: ParsedPokemon, types: List<PokemonType>, ability: String?, rules: TacticsRules, hazards: SwitchInHazards
    ): Int = MultiTurnKoPlanner.entryDamage(
        mon.maxHp,
        TurnResidualConfig(
            generation = rules.chart.generation,
            stealthRock = if (!hazards.stealthRock) null
                else StealthRockDamage.forEffectiveness(rules.chart.effectiveness(PokemonType.ROCK, types)),
            spikesLayers = hazards.spikesLayers.coerceIn(0, 3),
            grounded = isGrounded(types, ability)
        )
    )

    internal fun isGrounded(types: List<PokemonType>, ability: String?): Boolean =
        PokemonType.FLYING !in types && !ability.equals("Levitate", ignoreCase = true)

    private fun revengeKo(
        slot: Int, mon: ParsedPokemon, types: List<PokemonType>, foe: KnownFoe, rules: TacticsRules,
        evaluator: SwitchInDamageEvaluator?
    ): RevengeKo? {
        val foeSpeed = foe.speed ?: return null
        val faster = SpeedComparison.calculate(
            playerBaseSpeed = mon.speed,
            playerParalyzed = (mon.statusCondition and PARALYSIS_MASK) != 0L,
            enemyBaseSpeed = foeSpeed
        ).playerMovesFirst == true
        if (!faster || foe.currentHp <= 0) return null
        return mon.moves.indices.mapNotNull { i ->
            if ((mon.pp.getOrNull(i) ?: 0) <= 0) return@mapNotNull null
            val move = mon.moves[i].takeIf { it > 0 }?.let(rules::move) ?: return@mapNotNull null
            if (move.category == MoveCategory.STATUS) return@mapNotNull null
            val multiplier = rules.chart.effectiveness(move.type, foe.types)
            // The low roll has to be enough: a badge is a plan the player will act on.
            val low = evaluator?.benchHitsFoe(slot, move)?.minDamage
                ?: estimateMaxDamage(move.power, move, benchAttack(mon, move.category), foeDefense(foe, move.category),
                    mon.level, move.type in types, multiplier)?.let { it * 85 / 100 }
                ?: return@mapNotNull null
            when {
                low <= 0 -> null
                low >= foe.currentHp -> RevengeKo(move.name, 1)
                low * 2L >= foe.currentHp -> RevengeKo(move.name, 2)
                else -> null
            }
        }.minByOrNull { it.hits }
    }

    /**
     * Standard damage formula at the top roll. Null when a stat is unknown or the move's damage does
     * not come from its listed power.
     */
    private fun estimateMaxDamage(
        power: Int, move: MoveInfo?, attack: Double?, defense: Double?, level: Int, stab: Boolean, multiplier: Double
    ): Int? {
        if (multiplier == 0.0) return 0
        if (attack == null || defense == null || level <= 0) return null
        // Power 0 or 1 is the ROM tables' marker for variable, fixed, and one-hit-KO damage.
        if (power <= 1 || (move != null && TeamTypeMatrixAnalyzer.isTypelessDamage(move))) return null
        val base = (2 * level / 5 + 2) * power * attack / defense / 50 + 2
        return (base * (if (stab) 1.5 else 1.0) * multiplier).toInt().coerceAtLeast(1)
    }

    private fun foeStat(base: Int, stage: Int?, level: Int): Double? =
        if (base <= 0) null else ((2 * base + 31) * level / 100 + 5) * StatStages.statMultiplier(stage ?: 0)

    private fun foeAttack(foe: KnownFoe, category: MoveCategory): Double? =
        if (category == MoveCategory.PHYSICAL) foeStat(foe.species.baseAtk, foe.stages?.atk, foe.level)
        else foeStat(foe.species.baseSpA, foe.stages?.spa, foe.level)

    private fun foeDefense(foe: KnownFoe, category: MoveCategory): Double? =
        if (category == MoveCategory.PHYSICAL) foeStat(foe.species.baseDef, foe.stages?.def, foe.level)
        else foeStat(foe.species.baseSpD, foe.stages?.spd, foe.level)

    // A benched Pokémon always enters with neutral stages, so its own party stats apply unchanged.
    private fun benchDefense(mon: ParsedPokemon, category: MoveCategory): Double? =
        (if (category == MoveCategory.PHYSICAL) mon.defense else mon.spDefense).takeIf { it > 0 }?.toDouble()

    private fun benchAttack(mon: ParsedPokemon, category: MoveCategory): Double? =
        (if (category == MoveCategory.PHYSICAL) mon.attack else mon.spAttack).takeIf { it > 0 }?.toDouble()

    private const val PARALYSIS_MASK = 1L shl 6
}

/**
 * Remembers which moves each foe has visibly used this battle. A move counts as revealed only when
 * its PP is seen to drop, so an unused move is never reported, not even its existence.
 */
class RevealedFoeMoveTracker {
    private class Entry(val pid: Long, val moves: List<Int>, var pp: List<Int>) {
        val revealed = LinkedHashSet<Int>()
    }

    private var session: Long? = null
    private val entries = HashMap<Int, Entry>()

    fun observe(battleSession: Long, enemies: List<ParsedPokemon?>) {
        if (battleSession != session) {
            entries.clear()
            session = battleSession
        }
        enemies.forEachIndexed { slot, mon ->
            if (mon == null || !mon.isValid || mon.isEmpty) return@forEachIndexed
            val moves = mon.moves.toList()
            val pp = mon.pp.toList()
            val known = entries[slot]
            if (known == null || known.pid != mon.pid || known.moves != moves) {
                entries[slot] = Entry(mon.pid, moves, pp)
                return@forEachIndexed
            }
            moves.forEachIndexed { i, move ->
                val before = known.pp.getOrNull(i)
                val now = pp.getOrNull(i)
                if (move > 0 && before != null && now != null && now < before) known.revealed += move
            }
            known.pp = pp
        }
    }

    fun revealedMoves(slot: Int): Set<Int> = entries[slot]?.revealed?.toSet().orEmpty()

    fun reset() {
        entries.clear()
        session = null
    }
}
