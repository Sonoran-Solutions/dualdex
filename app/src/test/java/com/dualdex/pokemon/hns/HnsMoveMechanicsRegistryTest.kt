package com.dualdex.pokemon.hns

import com.dualdex.calculator.CalcFieldInput
import com.dualdex.calculator.CalcInputOrigin
import com.dualdex.calculator.CalcInputPreparation
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcParticipantState
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.EffectiveAbilityResolution
import com.dualdex.calculator.EffectiveItemResolution
import com.dualdex.calculator.StatBlock
import com.dualdex.calculator.census.HnsCalcCensusBaseline as Baseline
import com.dualdex.pokemon.ParsedPokemon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Move-mechanics capability audit for H&S 2.0.5 (issue #9, Gap C4a).
 *
 * These pin the fail-closed contract: only the source-derived ordinary `EFFECT_HIT` subset may
 * pass the gate, every representative special family is refused, and an unresolved effect is never
 * guessed.
 */
class HnsMoveMechanicsRegistryTest {

    @Test
    fun `ordinary fixed-base-power moves clear the gate`() {
        // Tackle (33) and Flamethrower (53) are EFFECT_HIT with no damage-relevant complication.
        val tackle = HnsMoveMechanicsRegistry.classify(33)
        assertEquals(HnsMoveMechanicsCategory.ORDINARY_PROVEN_EQUIVALENT, tackle.category)
        assertFalse(tackle.requiresBlock)

        val flamethrower = HnsMoveMechanicsRegistry.classify(53)
        assertEquals(HnsMoveMechanicsCategory.ORDINARY_PROVEN_EQUIVALENT, flamethrower.category)
        assertFalse(flamethrower.requiresBlock)
    }

    @Test
    fun `friendship and hidden power are state dependent and admitted only from observed state`() {
        for ((id, effect) in mapOf(216 to "EFFECT_RETURN", 218 to "EFFECT_FRUSTRATION", 237 to "EFFECT_HIDDEN_POWER")) {
            val entry = HnsMoveMechanicsRegistry.classify(id)
            assertEquals(HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_LIVE_CONDITION, entry.category)
            assertEquals(effect, entry.effect)
            assertFalse("never an ordinary fixed-power hit", id in Hns205MoveEffects.ordinaryMoveIds)
        }
        // The category alone admits nothing: the request must carry the observed operand.
        val ivs = StatBlock(hp = 31, atk = 31, def = 31, spa = 31, spd = 31, spe = 31)
        for (move in listOf("Return", "Frustration", "Hidden Power")) {
            val unread = outcome(move)
            assertTrue("$move without provenance", unread is CalcRequestOutcome.Refused)
            assertTrue(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED in
                (unread as CalcRequestOutcome.Refused).verdict.blockingLimitations)
        }
        val back = outcome("Return", friendship = 200) as CalcRequestOutcome.Ready
        assertEquals(80, back.request.moveOverride?.basePower)
        val frustration = outcome("Frustration", friendship = 200) as CalcRequestOutcome.Ready
        assertEquals(22, frustration.request.moveOverride?.basePower)
        // IVs on an assembled request prove nothing; only the battler's own party record does.
        assertTrue("Hidden Power from bare IVs", outcome("Hidden Power", ivs = ivs) is CalcRequestOutcome.Refused)
        val hiddenPower = hiddenPowerFromRecord(pid = 255L) as CalcRequestOutcome.Ready
        assertEquals("Dark", hiddenPower.request.moveOverride?.type)
        assertTrue("another personality", hiddenPowerFromRecord(pid = 256L) is CalcRequestOutcome.Refused)
        assertTrue("another slot", hiddenPowerFromRecord(pid = 255L, partySlot = 1) is CalcRequestOutcome.Refused)
    }

    private fun observation(attacker: Boolean) = Baseline.observation(
        if (attacker) Baseline.Participant.ATTACKER else Baseline.Participant.DEFENDER, 0,
        if (attacker) 68 else 9, if (attacker) "Machamp" else "Blastoise",
        listOf(if (attacker) "Fighting" else "Water"), 15, 0, "Insomnia", Hns205ItemCatalogue.get(0), 2)

    /** The participant overload with a parsed all-31 party record, as the screens call it. */
    private fun hiddenPowerFromRecord(pid: Long, partySlot: Int = 0): CalcRequestOutcome {
        val record = ParsedPokemon(
            isValid = true, isEmpty = false, pid = pid, tid = 1, sid = 2, nickname = "", otName = "", species = 68,
            heldItem = 0, level = 50, nature = 0, natureName = "Hardy", isShiny = false, abilitySlot = 0, isEgg = false,
            friendship = 0, experience = 1L, hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31,
            spDefenseIv = 31, hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
            moves = intArrayOf(237, 0, 0, 0), pp = intArrayOf(15, 0, 0, 0), currentHp = 100, maxHp = 100, attack = 100,
            defense = 100, speed = 100, spAttack = 100, spDefense = 100, statusCondition = 0L)
        return CalcRequestBoundary.build(Baseline.profile, Baseline.trust,
            attacker = CalcInputPreparation.fromParsed(record, "Machamp", boosts = CalcParticipantState.NONE,
                effectiveAbility = EffectiveAbilityResolution.ObservedAbility("Insomnia", 15), partySlot = partySlot,
                effectiveItem = EffectiveItemResolution.BattleEffective(0)),
            defender = CalcParticipantState(species = "Blastoise", level = 50,
                origin = CalcInputOrigin.LIVE_READ, partySlot = 0),
            move = CalcMoveInput("Hidden Power"), field = CalcFieldInput(gameType = "Singles"),
            challengeSettings = Baseline.challengeSettings, playerBattlerState = observation(true),
            enemyBattlerState = observation(false), activeBattle = true)
    }

    private fun outcome(move: String, friendship: Int? = null, ivs: StatBlock? = null): CalcRequestOutcome {
        val user = observation(true).let { it.copy(state = it.state.copy(friendship = friendship)) }
        return CalcRequestBoundary.build(Baseline.profile, Baseline.trust,
            DamageCalculationRequest(
                attacker = CalcPokemonInput(species = "Machamp", level = 50, ivs = ivs,
                    origin = CalcInputOrigin.LIVE_READ, partySlot = 0),
                defender = CalcPokemonInput(species = "Blastoise", level = 50,
                    origin = CalcInputOrigin.LIVE_READ, partySlot = 0),
                move = CalcMoveInput(move)),
            Baseline.challengeSettings, user, observation(false), activeBattle = true)
    }

    @Test
    fun `conditional effect is unresolved and blocked`() {
        // Struggle's effect is compiled conditionally; the generator refuses to guess it.
        val struggle = HnsMoveMechanicsRegistry.classify(165)
        assertEquals(HnsMoveMechanicsCategory.UNCLASSIFIED, struggle.category)
        assertNull(struggle.effect)
        assertTrue(struggle.requiresBlock)
    }

    @Test
    fun `plain random multi-hit has selected-strike arithmetic and separate sequence authority`() {
        val bulletSeed = HnsMoveMechanicsRegistry.classify(331)
        assertEquals(HnsMoveMechanicsCategory.VARIABLE_MULTI_HIT_PLAIN, bulletSeed.category)
        assertFalse(bulletSeed.requiresBlock)
        assertEquals("EFFECT_HIT", bulletSeed.effect)
        assertTrue(bulletSeed.category.isSupportedSelectedStrike)
        assertFalse(bulletSeed.category.isSupportedFixedSingleHit)
        assertFalse(331 in Hns205MoveEffects.ordinaryMoveIds)
        assertTrue(Hns205MoveEffects.variableMultiHitPlainMoveIds.containsAll(
            setOf(3, 4, 31, 42, 131, 154, 198, 292, 331, 333, 350, 541)))
        assertEquals(12, Hns205MoveEffects.variableMultiHitPlainMoveIds.size)
        for (id in listOf(41, 24, 167, 813, 711, 251, 374)) {
            assertFalse("distinct family must not inherit variable multi-hit", id in Hns205MoveEffects.variableMultiHitPlainMoveIds)
        }
        assertFalse(727 in Hns205MoveEffects.variableMultiHitPlainMoveIds) // Scale Shot
        assertTrue(727 in Hns205MoveEffects.variableMultiHitScaleShotMoveIds)
        assertEquals(HnsMoveMechanicsCategory.VARIABLE_MULTI_HIT_SCALE_SHOT,
            HnsMoveMechanicsRegistry.classify(727).category)
        assertEquals(setOf(727), Hns205MoveEffects.variableMultiHitScaleShotMoveIds)
        assertFalse(41 in Hns205MoveEffects.variableMultiHitPlainMoveIds) // Twineedle
        // Double Kick is EFFECT_HIT with strikeCount = 2.
        assertEquals(HnsMoveMechanicsCategory.FIXED_TWO_HIT_PLAIN, HnsMoveMechanicsRegistry.classify(24).category)
        assertFalse(HnsMoveMechanicsRegistry.classify(24).category.isSupportedFixedSingleHit)

        // Explosion has its separate modern-Defense family, with independent execution gates.
        assertFalse(HnsMoveMechanicsRegistry.classify(153).requiresBlock)
        assertFalse(HnsMoveMechanicsRegistry.classify(120).requiresBlock)
    }

    @Test
    fun `defence-ignoring EFFECT_HIT moves are blocked`() {
        // Sacred Sword ignores the target's defence stages.
        assertTrue(HnsMoveMechanicsRegistry.classify(533).requiresBlock)
    }

    @Test
    fun `item-dependent moves defer to the C3 audit without a duplicate blocker`() {
        val fling = HnsMoveMechanicsRegistry.classify(374)
        assertEquals(HnsMoveMechanicsCategory.ITEM_DEPENDENT_HANDLED_ELSEWHERE, fling.category)
        assertFalse(fling.requiresBlock)
    }

    @Test
    fun `unknown and null ids fail closed`() {
        val unknown = HnsMoveMechanicsRegistry.classify(999_999)
        assertEquals(HnsMoveMechanicsCategory.UNCLASSIFIED, unknown.category)
        assertTrue(unknown.requiresBlock)

        val missing = HnsMoveMechanicsRegistry.classify(null)
        assertEquals(HnsMoveMechanicsCategory.UNCLASSIFIED, missing.category)
        assertTrue(missing.requiresBlock)
    }

    @Test
    fun `the generated ordinary set is a strict subset of the effect map`() {
        assertTrue(Hns205MoveEffects.ordinaryMoveIds.isNotEmpty())
        assertTrue(Hns205MoveEffects.ordinaryMoveIds.all { it in Hns205MoveEffects.effectById })
        assertTrue(Hns205MoveEffects.ordinaryMoveIds.size < Hns205MoveEffects.effectById.size)
        assertTrue(Hns205MoveEffects.ordinaryMoveIds.all { Hns205MoveEffects.effectById[it] == "EFFECT_HIT" })
    }
}
