package com.dualdex.tactics

import com.dualdex.battle.SpeedComparison
import com.dualdex.battle.StatStages
import com.dualdex.battle.SwitchAdvisor
import com.dualdex.pokemon.GameDataPack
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
    /** Assumed HP left: the visible HP bar applied to the assumed spread's max HP. */
    val currentHp: Int,
    /** Only moves the foe has been seen using this battle. */
    val revealedMoves: List<MoveInfo> = emptyList(),
    /** Assumed effective Speed (see [SwitchInDangerAnalyzer.ASSUMPTIONS]), or null: no speed claim is then made. */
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
    const val ASSUMPTIONS = "Assumes a foe with 31 IVs, no EVs, a neutral nature, and no item or ability; max roll, no crit. " +
        "Your team's abilities are not assumed either, because they can be changed or suppressed. " +
        "Weather and field effects are not applied."

    /** Stand-in power for an unseen STAB move (Surf / Thunderbolt class). */
    private const val STAB_BASELINE_POWER = 90
    private const val MOVE_SLOTS = 4

    private data class Threat(
        val name: String, val maxDamage: Int, val multiplier: Double, val calculated: Boolean,
        /** False when the same damage cannot follow next turn. */
        val repeatable: Boolean = true,
        val nonLethal: Boolean = false
    )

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
        val assumptions = if (!rules.categoryRuleUnread) ASSUMPTIONS
            else "$ASSUMPTIONS The physical/special setting was not read, so the worse side counts."
        return SwitchInReport(basis, assumptions, assessments)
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
        // Type chart only: a declared ability is no proof of the effective one, so it never lowers a threat.
        fun taken(type: PokemonType): Double = rules.chart.effectiveness(type, types)
        fun estimate(type: PokemonType, categories: List<MoveCategory>, power: Int, move: MoveInfo?): Int? {
            val sides = categories.map { side ->
                estimateMaxDamage(power, foeAttack(foe, side, move), benchDefense(mon, side), foe.level,
                    type in foe.types, taken(type), move, rules.pack)
            }
            return if (sides.isEmpty() || sides.any { it == null }) null else sides.maxOf { it!! }
        }

        val hazardDamage = hazardDamage(mon, types, rules, hazards)
        val hpAfterEntry = mon.currentHp - hazardDamage
        val threats = ArrayList<Threat>()
        val unmodelled = ArrayList<String>()
        for (move in attacks) {
            // Before any immunity: the listed type or power of these moves is not the real one.
            if (!TacticsMoveTraits.isBounded(move, rules.pack)) {
                unmodelled += move.name
                continue
            }
            val multiplier = taken(move.type)
            // A zero the type chart does not explain would rest on an unverified ability.
            val hit = if (multiplier == 0.0) null else evaluator?.foeHitsBench(slot, move)?.takeIf { it.maxDamage > 0 }
            val damage = when {
                multiplier == 0.0 -> 0
                hit != null -> hit.maxDamage
                else -> estimate(move.type, rules.categoriesOf(move), move.power, move)
            }
            if (damage == null) {
                unmodelled += move.name
                continue
            }
            val nonLethal = TacticsMoveTraits.isNonLethal(move.name)
            threats += Threat(
                name = move.name,
                maxDamage = if (nonLethal) damage.coerceAtMost((hpAfterEntry - 1).coerceAtLeast(0)) else damage,
                multiplier = multiplier,
                calculated = hit != null,
                repeatable = TacticsMoveTraits.repeatsTotalDamage(move, rules.pack),
                nonLethal = nonLethal
            )
        }
        if (attacks.isEmpty()) {
            for (type in foe.types) {
                val damage = estimate(type, rules.categoriesOf(type), STAB_BASELINE_POWER, move = null)
                if (damage == null) unmodelled += "${type.displayName} STAB"
                else threats += Threat("${type.displayName} STAB", damage, taken(type), false)
            }
        }

        val revenge = if (hpAfterEntry > 0) revengeKo(slot, mon, types, foe, rules, evaluator) else null
        val worst = threats.maxWithOrNull(compareBy<Threat> { it.maxDamage }.thenBy { it.multiplier })
        val worstDamage = (worst?.maxDamage ?: 0).toLong()
        // Two turns need a hit that is still there next turn; any other hit can come before or after it.
        val twoTurnDamage = threats.filter { it.repeatable }.maxOfOrNull { it.maxDamage + worstDamage } ?: 0L
        // Too much damage to call the switch safe, with no known second hit to call it a 2HKO.
        val followUpUnknown = worst != null && twoTurnDamage < hpAfterEntry && 2 * worstDamage >= hpAfterEntry
        val percent = ((hazardDamage + worstDamage) * 100 / mon.currentHp).toInt()
        val knownResisted = threats.all { it.multiplier < 1.0 }
        // An incomplete moveset may still hide the foe's own-type attacks, whose types are public.
        val stabWeak = !movesetComplete && foe.types.any { taken(it) > 1.0 }
        val bounded = when {
            // Entry damage is paid once, so it lowers the HP both hits work on.
            worstDamage >= hpAfterEntry -> SwitchInTier.DANGER_OHKO
            twoTurnDamage >= hpAfterEntry -> SwitchInTier.RISKY_2HKO
            // Below here a threat of unknown size could still be the worst one.
            unmodelled.isNotEmpty() || worst == null || followUpUnknown -> null
            percent < 30 && knownResisted && !stabWeak -> SwitchInTier.SAFE_WALL
            else -> SwitchInTier.PIVOT_OK
        }
        val note = listOfNotNull(
            when {
                hpAfterEntry <= 0 -> "Faints to entry hazards"
                unmodelled.isNotEmpty() -> "Damage unknown: ${unmodelled.joinToString(", ")}"
                else -> null
            },
            when {
                hpAfterEntry <= 0 || !followUpUnknown || worstDamage >= hpAfterEntry -> null
                worst?.nonLethal == true -> "${worst.name} leaves at least 1 HP; follow-up unclear"
                else -> "${worst?.name} counted for one hit only; follow-up unclear"
            },
            withheldImmunity(mon, types, attacks, foe, rules, hazards)
        ).joinToString(" · ").ifEmpty { null }
        return SwitchInAssessment(
            slot = slot,
            name = name,
            tier = bounded,
            worstPercentOfCurrentHp = percent.takeIf { bounded != null || (followUpUnknown && unmodelled.isEmpty()) },
            worstThreat = worst?.name,
            usedCalculator = worst?.calculated == true,
            revengeKo = revenge,
            note = note
        )
    }

    /** Names a declared ability that would block a threat here, so the player can judge it themselves. */
    private fun withheldImmunity(
        mon: ParsedPokemon, types: List<PokemonType>, attacks: List<MoveInfo>, foe: KnownFoe, rules: TacticsRules, hazards: SwitchInHazards
    ): String? {
        val ability = rules.declaredAbilityOf(mon) ?: return null
        val incoming = attacks.map { it.type }.ifEmpty { foe.types } +
            listOfNotNull(PokemonType.GROUND.takeIf { hazards.spikesLayers > 0 })
        val blocks = incoming.any { type ->
            val multiplier = rules.chart.effectiveness(type, types)
            multiplier > 0.0 && DefensiveAbilities.apply(ability, type, multiplier, rules.chart.generation) == 0.0
        }
        return if (blocks) "$ability not assumed (unverified live)" else null
    }

    private fun hazardDamage(
        mon: ParsedPokemon, types: List<PokemonType>, rules: TacticsRules, hazards: SwitchInHazards
    ): Int = MultiTurnKoPlanner.entryDamage(
        mon.maxHp,
        TurnResidualConfig(
            generation = rules.chart.generation,
            stealthRock = if (!hazards.stealthRock) null
                else StealthRockDamage.forEffectiveness(rules.chart.effectiveness(PokemonType.ROCK, types)),
            spikesLayers = hazards.spikesLayers.coerceIn(0, 3),
            grounded = PokemonType.FLYING !in types
        )
    )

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
            if (move.category == MoveCategory.STATUS || TacticsMoveTraits.isNonLethal(move.name) ||
                !TacticsMoveTraits.isBounded(move, rules.pack)) return@mapNotNull null
            val multiplier = rules.chart.effectiveness(move.type, foe.types)
            // The low roll on the weaker side has to be enough: a badge is a plan the player will act on.
            val low = evaluator?.benchHitsFoe(slot, move)?.minDamage
                ?: rules.categoriesOf(move).map { side ->
                    estimateMaxDamage(move.power, benchAttack(mon, side), foeDefense(foe, side), mon.level,
                        move.type in types, multiplier, move, rules.pack) ?: return@mapNotNull null
                }.min() * 85 / 100
            when {
                low <= 0 -> null
                low >= foe.currentHp -> RevengeKo(move.name, 1)
                low * 2L >= foe.currentHp && TacticsMoveTraits.repeatsTotalDamage(move, rules.pack) -> RevengeKo(move.name, 2)
                else -> null
            }
        }.minByOrNull { it.hits }
    }

    /**
     * Standard damage formula at the top roll, over every hit of a fixed multi-hit [move] (null for a
     * stand-in attack). Null when a stat is unknown.
     */
    private fun estimateMaxDamage(
        power: Int, attack: Double?, defense: Double?, level: Int, stab: Boolean, multiplier: Double,
        move: MoveInfo?, pack: GameDataPack
    ): Int? {
        if (multiplier == 0.0) return 0
        if (attack == null || defense == null || level <= 0) return null
        val base = (2 * level / 5 + 2) * power * attack / defense / 50 + 2
        val critical = if (move == null || !TacticsMoveTraits.alwaysCritical(move)) 1.0
            else TacticsMoveTraits.criticalMultiplier(pack)
        val perHit = (base * critical * (if (stab) 1.5 else 1.0) * multiplier).toInt().coerceAtLeast(1)
        return perHit * (move?.let(TacticsMoveTraits::hitCount) ?: 1)
    }

    /** A foe stat under the declared spread: 31 IVs, no EVs, neutral nature. Null for an unknown base. */
    internal fun assumedStat(base: Int, level: Int): Int? = if (base <= 0) null else (2 * base + 31) * level / 100 + 5

    /** Max HP under the same spread. A base of 1 is Shedinja, whose HP never grows. */
    internal fun assumedMaxHp(base: Int, level: Int): Int? = when {
        base <= 0 -> null
        base == 1 -> 1
        else -> (2 * base + 31) * level / 100 + level + 10
    }

    private fun foeStat(base: Int, stage: Int?, level: Int): Double? =
        assumedStat(base, level)?.let { it * StatStages.statMultiplier(stage ?: 0) }

    private fun foeAttack(foe: KnownFoe, category: MoveCategory, move: MoveInfo?): Double? {
        val (base, stage) = if (category == MoveCategory.PHYSICAL) foe.species.baseAtk to foe.stages?.atk
            else foe.species.baseSpA to foe.stages?.spa
        // A critical hit ignores the attacker's own stat drops.
        val ignoresDrops = move != null && TacticsMoveTraits.alwaysCritical(move)
        return foeStat(base, if (ignoresDrops) stage?.coerceAtLeast(0) else stage, foe.level)
    }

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
 * its PP drops while that foe is the resolved active opponent, so neither an unused move nor
 * anything about a benched foe is ever reported.
 */
class RevealedFoeMoveTracker {
    /** Baselines are per move slot and private; only [revealed] ever leaves the tracker. */
    private class Entry(val pid: Long) {
        var moveIds = IntArray(0)
        var pp = IntArray(0)
        val revealed = LinkedHashSet<Int>()
    }

    private var session: Long? = null
    private val entries = HashMap<Int, Entry>()
    /** The foe seen active by the previous observation; only its baseline is current. */
    private var lastActive: Entry? = null

    /** [activeFoe] is the foe in [activeSlot], or null while no single active foe is resolved. */
    fun observe(battleSession: Long, activeSlot: Int?, activeFoe: ParsedPokemon?) {
        if (battleSession != session) {
            reset()
            session = battleSession
        }
        if (activeSlot == null || activeFoe == null || !activeFoe.isValid || activeFoe.isEmpty) {
            lastActive = null
            return
        }
        val entry = entries[activeSlot]?.takeIf { it.pid == activeFoe.pid }
            ?: Entry(activeFoe.pid).also { entries[activeSlot] = it }
        // A foe that just entered only sets its baseline: a drop from its time on the bench is not a use.
        if (entry === lastActive) {
            for (i in activeFoe.moves.indices) {
                val move = activeFoe.moves[i]
                // A slot whose move was replaced starts over, without touching any earlier reveal.
                val sameMove = move > 0 && move == entry.moveIds.getOrNull(i)
                val before = entry.pp.getOrNull(i) ?: continue
                val now = activeFoe.pp.getOrNull(i) ?: continue
                if (sameMove && now < before) entry.revealed += move
            }
        }
        entry.moveIds = activeFoe.moves.copyOf()
        entry.pp = activeFoe.pp.copyOf()
        lastActive = entry
    }

    /**
     * Call when observation stops. The foe may leave, lose PP, and return unseen, so the next frame
     * only sets a new baseline. Earlier reveals stay.
     */
    fun invalidateActiveBaseline() {
        lastActive = null
    }

    fun revealedMoves(slot: Int): Set<Int> = entries[slot]?.revealed?.toSet().orEmpty()

    fun reset() {
        entries.clear()
        lastActive = null
        session = null
    }
}
