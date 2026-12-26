package com.dualdex.tactics

import com.dualdex.battle.DamageConfidence
import com.dualdex.battle.MovePresentation
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.pokemon.GameDataPack

/** One attack offered to the KO planner, with its full roll distribution. */
data class KoPlannerAttack(
    val name: String,
    val rolls: List<Int>,
    /** False when a later turn would not deal this damage again; no multi-turn odds are then shown. */
    val repeatable: Boolean = true,
    /** Turns to plan: fewer than [MultiTurnKoPlanner.MAX_TURNS] when the PP runs out first, 0 without PP. */
    val turns: Int = MultiTurnKoPlanner.MAX_TURNS
) {
    /** The planner's text for this attack: its summary, then cumulative odds when they vary by turn. */
    fun describe(currentHp: Int, maxHp: Int, config: TurnResidualConfig, crit: CritModel? = null): String {
        if (turns <= 0) return "$name: ${KoClaims.ppLeft(0)}"
        if (!repeatable) return "$name: $SINGLE_TURN_ONLY"
        val ppLimit = if (turns < MultiTurnKoPlanner.MAX_TURNS) " · ${KoClaims.ppLeft(turns)}" else ""
        return when (val outcome = MultiTurnKoPlanner.plan(rolls, currentHp, maxHp, config, crit, turns)) {
            is KoPlanOutcome.Planned ->
                listOfNotNull("$name: ${outcome.plan.summary}$ppLimit", outcome.plan.cumulativeText).joinToString("\n")
            is KoPlanOutcome.Refused -> "$name: no plan (${outcome.reason})"
        }
    }

    companion object {
        const val SINGLE_TURN_ONLY =
            "${KoClaims.SINGLE_TURN} · move damage varies or is non-repeatable across turns"

        /** Null when the calculator gave no damage or no exact rolls to plan with. A null [pp] is unknown. */
        fun of(response: DamageCalculationResponse, moveName: String, pack: GameDataPack, pp: Int?): KoPlannerAttack? {
            if (!response.success || response.isPerHitOnly || response.maxDamage <= 0) return null
            return create(
                name = response.moveName.ifBlank { moveName },
                moveId = pack.getMoveByName(moveName)?.id,
                rolls = response.exactRolls,
                singleTurnScope = response.damageScope != null || response.repeatedStrike != null,
                pack = pack,
                pp = pp
            )
        }

        /** Same rules for a battle move tile, which carries the same calculator response. */
        fun of(move: MovePresentation, pack: GameDataPack): KoPlannerAttack? {
            if (move.damageConfidence == DamageConfidence.UNAVAILABLE || move.maxDamage <= 0) return null
            return create(
                name = move.name,
                moveId = move.moveId,
                rolls = move.damageRolls,
                singleTurnScope = move.damageScope != null || move.repeatedStrike != null,
                pack = pack,
                pp = move.currentPp
            )
        }

        private fun create(
            name: String, moveId: Int?, rolls: List<Int>, singleTurnScope: Boolean, pack: GameDataPack, pp: Int?
        ): KoPlannerAttack? {
            val repeatable = !singleTurnScope && TacticsMoveTraits.isRepeatable(name, moveId, pack)
            if (repeatable && rolls.isEmpty()) return null
            // Unknown PP sets no limit.
            val turns = pp?.coerceIn(0, MultiTurnKoPlanner.MAX_TURNS) ?: MultiTurnKoPlanner.MAX_TURNS
            return KoPlannerAttack(name, rolls, repeatable, turns)
        }
    }
}
