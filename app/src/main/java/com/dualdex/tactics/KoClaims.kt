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

    /** [engineText] when [name] can back it, otherwise the honest replacement. */
    fun text(engineText: String, name: String, moveId: Int?, pack: GameDataPack, singleTurnScope: Boolean): String = when {
        TacticsMoveTraits.isNonLethal(name) -> LEAVES_ONE_HP
        // One hit is all these moves promise, so a one-hit claim stands.
        engineText.isBlank() || "OHKO" in engineText -> engineText
        singleTurnScope || !TacticsMoveTraits.isRepeatable(name, moveId, pack) -> SINGLE_TURN
        else -> engineText
    }

    /** Corrects both places the engine puts its claim: `koChanceText` and the tail of `desc`. */
    fun correct(response: DamageCalculationResponse, moveName: String, pack: GameDataPack): DamageCalculationResponse {
        if (!response.success) return response
        val claim = text(
            response.koChanceText, moveName, pack.getMoveByName(moveName)?.id, pack,
            singleTurnScope = response.damageScope != null || response.repeatedStrike != null
        )
        if (claim == response.koChanceText) return response
        return response.copy(desc = response.desc.substringBefore(" -- "), koChanceText = claim)
    }
}
