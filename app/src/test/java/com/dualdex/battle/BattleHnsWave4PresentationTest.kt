package com.dualdex.battle

import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.HnsPostBetaMoveAuthority
import com.dualdex.calculator.census.HnsCalcCensusBaseline as Baseline
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.Hns205ItemCatalogue
import org.junit.Assert.*
import org.junit.Test

/** The Battle tab's own friendship, PP, IV and scope wiring for the Wave 4 moves. */
class BattleHnsWave4PresentationTest {
    private fun mon(species: Int, moves: List<Int> = listOf(33, 0, 0, 0), pp: List<Int> = listOf(35, 0, 0, 0),
                    friendship: Int = 255, known: Boolean = true) = ParsedPokemon(
        isValid = true, isEmpty = false, pid = 255L, tid = 1, sid = 2, nickname = "", otName = "", species = species,
        heldItem = 0, level = 50, nature = 0, natureName = "Hardy", isShiny = false, abilitySlot = 0, isEgg = false,
        friendship = friendship, experience = 1L,
        hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31, spDefenseIv = 31,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = moves.toIntArray(), pp = pp.toIntArray(), currentHp = 100, maxHp = 100, attack = 100, defense = 100,
        speed = 100, spAttack = 100, spDefense = 100, statusCondition = 0L, ivsEvsKnown = known)

    private fun present(moveId: Int, user: ParsedPokemon): Pair<BattleHnsDamagePresentation, DamageCalculationRequest?> {
        var sent: DamageCalculationRequest? = null
        val foe = mon(16)
        fun observation(attacker: Boolean) = Baseline.observation(
            if (attacker) Baseline.Participant.ATTACKER else Baseline.Participant.DEFENDER, 0,
            if (attacker) 152 else 16, if (attacker) "Chikorita" else "Pidgey",
            if (attacker) listOf("Grass") else listOf("Normal", "Flying"), 15, 0, "Insomnia",
            Hns205ItemCatalogue.get(0), 2)
        val shown = BattleHnsDamagePresenter.build(
            moveInfo = checkNotNull(HeartAndSoul205DataPack.getMove(moveId)), defender = foe,
            profile = Baseline.profile, runtimeTrust = Baseline.trust,
            context = BattleHnsCalculationContext(
                playerParty = listOf(user), activePlayerSlot = 0, activeEnemySlot = 0,
                challengeSettings = Baseline.challengeSettings, playerBattlerState = observation(true),
                enemyBattlerState = observation(false), activeBattle = true),
            calculator = BattleDamageCalculator { request ->
                sent = request
                DamageCalculationResponse(success = true, minDamage = 8, maxDamage = 12, range = listOf(8, 12))
            },
            attackerStages = StatStages(), defenderStages = StatStages())
        return shown to sent
    }

    @Test
    fun `Return uses the active slot's friendship and refuses an incomplete record`() {
        val moves = listOf(216, 0, 0, 0)
        val (shown, sent) = present(216, mon(152, moves, friendship = 70))
        assertEquals(shown.limitations.toString(), 28, sent?.moveOverride?.basePower)
        val (refused, none) = present(216, mon(152, moves, known = false))
        assertNull(none)
        assertTrue(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED in refused.limitations)
    }

    @Test
    fun `Trump Card uses its own slot's PP and refuses an ambiguous slot`() {
        assertEquals(80, present(376, mon(152, listOf(33, 376, 0, 0), listOf(35, 2, 0, 0))).second?.moveOverride?.basePower)
        assertNull(present(376, mon(152, listOf(376, 376, 0, 0), listOf(5, 2, 0, 0))).second)
        assertNull(present(376, mon(152)).second)
    }

    @Test
    fun `scope caveats reach the Battle tab even when the engine omits them`() {
        val (shown, sent) = present(248, mon(152, listOf(248, 0, 0, 0)))
        assertNotNull(sent)
        assertEquals(HnsPostBetaMoveAuthority.damageScopeCaveat(248), shown.damageScope)
    }
}
