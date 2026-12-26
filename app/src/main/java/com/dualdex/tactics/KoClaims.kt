package com.dualdex.tactics

import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.pokemon.GameDataPack

/**
 * Limits the calculator's own KO wording to what the move can really do. The engine repeats every
 * hit until the target faints, so it promises a "guaranteed 2HKO" even for False Swipe or Fake Out.
 */
internal object KoClaims {
    const val LEAVES_ONE_HP = "Leaves at least 1 HP"
    const val SINGLE_TURN = "Single-turn preview only"
    const val HITS_VARY = "KO depends on the number of hits"

    /** The engine writes `2HKO`, or `KO in 2 turns` when Toxic is involved. */
    private val MULTI_TURN_CLAIM = Regex("""(\d+)HKO|KO in (\d+) turns""")

    /** Turns the claim needs; 0 when [engineText] claims no KO. */
    private fun claimedTurns(engineText: String): Int =
        if ("OHKO" in engineText) 1
        else MULTI_TURN_CLAIM.find(engineText)?.groupValues?.drop(1)?.firstNotNullOfOrNull(String::toIntOrNull) ?: 0

    fun ppLeft(pp: Int): String = if (pp <= 0) "No PP left" else "Only $pp PP left"

    /** [engineText] when [name] can back it, otherwise the honest replacement. A null [pp] is unknown and sets no limit. */
    fun text(
        engineText: String, name: String, moveId: Int?, pack: GameDataPack, singleTurnScope: Boolean, pp: Int?
    ): String = when {
        TacticsMoveTraits.isNonLethal(name) -> LEAVES_ONE_HP
        pp != null && claimedTurns(engineText) > pp -> ppLeft(pp)
        engineText.isBlank() -> engineText
        TacticsMoveTraits.totalAssumesHitCount(name, pack) -> HITS_VARY
        // One hit is all these moves promise, so a one-hit claim stands.
        "OHKO" in engineText -> engineText
        singleTurnScope || !TacticsMoveTraits.isRepeatable(name, moveId, pack) -> SINGLE_TURN
        else -> engineText
    }

    /** Corrects both places the engine puts its claim: `koChanceText` and the tail of `desc`. A null [pp] is unknown. */
    fun correct(
        response: DamageCalculationResponse, moveName: String, pack: GameDataPack, pp: Int?
    ): DamageCalculationResponse {
        if (!response.success) return response
        val claim = text(
            response.koChanceText, moveName, pack.getMoveByName(moveName)?.id, pack,
            singleTurnScope = response.damageScope != null || response.repeatedStrike != null,
            pp = pp
        )
        if (claim == response.koChanceText) return response
        return response.copy(desc = response.desc.substringBefore(" -- "), koChanceText = claim)
    }
}
