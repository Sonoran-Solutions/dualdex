package com.dualdex.battle

import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.hns.BattlerRuntimeObservation
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus

/** Which party PP still belongs to the moves a battler has now. A null PP is unknown and sets no limit. */
object PartyMovePp {
    private const val MIMIC_MOVE_ID = 102

    /** The H&S runtime's own Transform flag, when it describes the party member in [partySlot]. */
    fun isObservedTransformed(observation: BattlerRuntimeObservation?, partySlot: Int): Boolean =
        observation?.state?.let {
            it.status == HnsBattlerRuntimeStatus.OBSERVED && it.partySlot == partySlot && it.volatileTransformed
        } == true

    /** The live moves of the party member in [partySlot], when it is the observed Singles battler. */
    fun observedMoves(battler: LiveBattlerSnapshot?, partySlot: Int): List<Int>? = battler?.takeIf {
        it.status == LiveBattlerStatus.OBSERVED && it.battlersCount == 2 && it.partySlot == partySlot
    }?.moves?.takeIf { moves -> moves.any { it > 0 } }

    /**
     * PP for each slot of [currentMoves], from the same party slot. A move the party slot does not
     * hold has its own unread PP. Mimic replaces only its own slot. Transform replaces the whole
     * moveset, so then no slot keeps its party PP, not even one whose copied move happens to match.
     */
    fun remaining(
        partyMoves: IntArray?, partyPp: IntArray?, currentMoves: List<Int>, isTransformed: Boolean
    ): List<Int?> {
        val replaced = isTransformed || (0 until MoveTileModels.MOVE_SLOTS).any { slot ->
            val own = partyMoves?.getOrNull(slot) ?: 0
            own != MIMIC_MOVE_ID && own != (currentMoves.getOrNull(slot) ?: 0)
        }
        return currentMoves.mapIndexed { slot, id ->
            if (replaced || partyMoves?.getOrNull(slot) != id) null
            else partyPp?.getOrNull(slot)?.takeIf { it >= 0 }
        }
    }

    /** [remaining] for the active [attacker] of a battle screen, which lists its party moves. */
    fun ofActiveBattler(attacker: ParsedPokemon, context: BattleHnsCalculationContext): List<Int?> = remaining(
        partyMoves = attacker.moves,
        partyPp = attacker.pp,
        currentMoves = context.livePlayerMoves ?: attacker.moves.asList(),
        isTransformed = isObservedTransformed(context.playerBattlerState, context.activePlayerSlot)
    )
}
