package com.dualdex.champions

import com.dualdex.calculator.StatBlock
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.TypeChart

enum class PreviewMoveCategory { PHYSICAL, SPECIAL, STATUS }

enum class SpeedControl(val moveNames: Set<String>) {
    TAILWIND(setOf("Tailwind")),
    TRICK_ROOM(setOf("Trick Room")),
    SPEED_DROP(setOf("Icy Wind", "Electroweb", "Bulldoze", "Rock Tomb", "Mud Shot", "Low Sweep", "Scary Face", "Cotton Spore", "String Shot")),
    PARALYSIS(setOf("Thunder Wave", "Nuzzle", "Stun Spore", "Glare"));

    companion object {
        fun fromMove(name: String): SpeedControl? = values().firstOrNull { name in it.moveNames }
    }
}

data class PreviewMove(
    val name: String,
    val type: PokemonType,
    val category: PreviewMoveCategory,
    val power: Int = 0,
    /** Hits both opponents: x0.75 in Doubles. */
    val isSpread: Boolean = false
) {
    init {
        require(power in 0..250) { "$name: power must be in 0..250, got $power" }
        require(category != PreviewMoveCategory.STATUS || power == 0) { "$name: a status move has no power" }
    }

    val isDamaging: Boolean get() = category != PreviewMoveCategory.STATUS && power > 0
}

data class PreviewPokemon(
    val name: String,
    val types: List<PokemonType>,
    /** Final battle stats, e.g. from [ChampionsSpSpread.stats]. */
    val stats: StatBlock,
    val moves: List<PreviewMove>,
    val speedModifiers: SpeedModifiers = SpeedModifiers(),
    /** Types blocked by ability or item (Levitate, Flash Fire, ...). */
    val immunities: Set<PokemonType> = emptySet()
) {
    init {
        require(types.size in 1..2 && types.distinct().size == types.size) { "$name must have one or two different types" }
        require(moves.size <= 4) { "$name has ${moves.size} moves; the maximum is 4" }
        require(BattleStat.values().all { it.of(stats) >= 1 }) { "$name: every stat must be at least 1" }
    }

    val speedControl: Set<SpeedControl> get() = moves.mapNotNull { SpeedControl.fromMove(it.name) }.toSet()
    internal val speedEntry: SpeedEntry get() = SpeedEntry(name, stats.spe, speedModifiers)
}

/** One of mine against one of theirs. Damage is an average-roll fraction of maximum HP, capped at 1. */
data class PreviewMatchup(
    val bestMove: PreviewMove?,
    val damageDealt: Double,
    val bestAnswer: PreviewMove?,
    val damageTaken: Double,
    /** 1 when mine acts first, -1 when theirs does, 0 on a speed tie. */
    val speedEdge: Int
) {
    val score: Double get() = damageDealt - damageTaken + ChampionsTeamPreviewMatrix.SPEED_WEIGHT * speedEdge
}

/** Indices into my team. [averageScore] and [worstScore] are over every opposing lead pair. */
data class PreviewLead(
    val first: Int,
    val second: Int,
    val averageScore: Double,
    val worstScore: Double,
    val speedControl: Set<SpeedControl>
)

data class PreviewBringFour(
    val lead: PreviewLead,
    /** The two back-row indices, ascending. */
    val back: List<Int>,
    val score: Double,
    /** Opponents no member of the four hits super effectively. */
    val uncoveredOpponents: List<Int>
) {
    val members: List<Int> get() = (listOf(lead.first, lead.second) + back).sorted()
}

/**
 * Bring-4-of-6 Team Preview analysis for Doubles.
 *
 * This is a fast heuristic for ranking options, not a damage calculator: it uses the exact
 * Level 50 stats, base power, STAB, the type chart, declared immunities and the spread
 * reduction, but no items, abilities, weather or screens. Use [ChampionsBundleRequest] for
 * real damage rolls. Results are deterministic; equal scores keep team order.
 */
class ChampionsTeamPreviewMatrix(
    val mine: List<PreviewPokemon>,
    val theirs: List<PreviewPokemon>,
    val trickRoom: Boolean = false
) {
    init {
        require(mine.size in BRING..TEAM_SIZE) { "My team must have $BRING..$TEAM_SIZE Pokémon, got ${mine.size}" }
        require(theirs.size in BRING..TEAM_SIZE) { "The opposing team must have $BRING..$TEAM_SIZE Pokémon, got ${theirs.size}" }
    }

    /** `matchups[mine][theirs]`, 6x6 for full teams. */
    val matchups: List<List<PreviewMatchup>> = mine.map { me -> theirs.map { them -> matchup(me, them) } }

    /** Every lead pair (15 for a full team), best average first. */
    val leads: List<PreviewLead> = pairs(mine.size).map(::scoreLead).sortedByDescending { it.averageScore }

    /** Every set of four (15 for a full team) with its best lead, best first. */
    val bringFours: List<PreviewBringFour> = fours(mine.size).map(::scoreFour).sortedByDescending { it.score }

    val bestLead: PreviewLead get() = leads.first()
    val bestBringFour: PreviewBringFour get() = bringFours.first()

    /** Best multiplier my damaging moves have against each single defending type. Status moves never count. */
    val offensiveCoverage: Map<PokemonType, Float> = PokemonType.values()
        .filter { it != PokemonType.STELLAR }
        .associateWith { defending ->
            mine.flatMap { it.moves }.filter { it.isDamaging }.maxOfOrNull { TypeChart.getEffectiveness(it.type, defending) } ?: 0f
        }

    private fun matchup(me: PreviewPokemon, them: PreviewPokemon): PreviewMatchup {
        val (move, dealt) = bestHit(me, them)
        val (answer, taken) = bestHit(them, me)
        val edge = ChampionsSpeedLadder.compare(me.speedEntry, them.speedEntry, trickRoom)
        return PreviewMatchup(move, dealt, answer, taken, edge.coerceIn(-1, 1))
    }

    private fun scoreLead(pair: Pair<Int, Int>): PreviewLead {
        val control = mine[pair.first].speedControl + mine[pair.second].speedControl
        val scores = pairs(theirs.size).map { scorePair(pair, it) + if (control.isEmpty()) 0.0 else SPEED_CONTROL_BONUS }
        return PreviewLead(pair.first, pair.second, scores.average(), scores.min(), control)
    }

    /** 2v2: both of a side may focus one target, whose HP loss is capped at 100%. */
    private fun scorePair(my: Pair<Int, Int>, their: Pair<Int, Int>): Double {
        val rows = my.toList()
        val columns = their.toList()
        val dealt = columns.sumOf { t -> rows.sumOf { m -> matchups[m][t].damageDealt }.coerceAtMost(1.0) } / 2
        val taken = rows.sumOf { m -> columns.sumOf { t -> matchups[m][t].damageTaken }.coerceAtMost(1.0) } / 2
        val speed = rows.sumOf { m -> columns.sumOf { t -> matchups[m][t].speedEdge } } / 4.0
        return dealt - taken + SPEED_WEIGHT * speed
    }

    private fun scoreFour(members: List<Int>): PreviewBringFour {
        val lead = leads.first { it.first in members && it.second in members }
        val answers = theirs.indices.map { t -> members.maxOf { matchups[it][t].score } }.average()
        val uncovered = theirs.indices.filter { t -> members.none { hitsSuperEffectively(mine[it], theirs[t]) } }
        return PreviewBringFour(lead, members - setOf(lead.first, lead.second), lead.averageScore + answers, uncovered)
    }

    companion object {
        const val TEAM_SIZE = 6
        const val BRING = 4

        /** Acting first is worth 10% of a health bar in a matchup score. */
        const val SPEED_WEIGHT = 0.1
        const val SPEED_CONTROL_BONUS = 0.1
        private const val AVERAGE_ROLL = 0.925

        fun effectiveness(move: PreviewMove, target: PreviewPokemon): Double =
            if (move.type in target.immunities) 0.0
            else target.types.fold(1.0) { acc, type -> acc * TypeChart.getEffectiveness(move.type, type) }

        /** Average-roll Level 50 Doubles damage as a fraction of the target's maximum HP, capped at 1. */
        fun estimateDamage(attacker: PreviewPokemon, target: PreviewPokemon, move: PreviewMove): Double {
            if (!move.isDamaging) return 0.0
            val physical = move.category == PreviewMoveCategory.PHYSICAL
            val attack = if (physical) attacker.stats.atk else attacker.stats.spa
            val defense = if (physical) target.stats.def else target.stats.spd
            val base = 22 * move.power * attack / defense / 50 + 2
            val damage = base * AVERAGE_ROLL * effectiveness(move, target) *
                (if (move.isSpread) 0.75 else 1.0) * (if (move.type in attacker.types) 1.5 else 1.0)
            return (damage / target.stats.hp).coerceAtMost(1.0)
        }

        private fun bestHit(attacker: PreviewPokemon, target: PreviewPokemon): Pair<PreviewMove?, Double> =
            attacker.moves.map { it to estimateDamage(attacker, target, it) }
                .filter { it.second > 0.0 }
                .maxByOrNull { it.second } ?: (null to 0.0)

        private fun hitsSuperEffectively(attacker: PreviewPokemon, target: PreviewPokemon): Boolean =
            attacker.moves.any { it.isDamaging && effectiveness(it, target) > 1.0 }

        private fun pairs(size: Int): List<Pair<Int, Int>> =
            (0 until size).flatMap { a -> (a + 1 until size).map { b -> a to b } }

        private fun fours(size: Int): List<List<Int>> =
            pairs(size).flatMap { (a, b) -> pairs(size).filter { it.first > b }.map { (c, d) -> listOf(a, b, c, d) } }
    }
}
