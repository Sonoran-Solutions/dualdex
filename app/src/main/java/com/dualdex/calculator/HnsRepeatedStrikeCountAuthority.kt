package com.dualdex.calculator

import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.Hns205MoveEffects
import com.dualdex.pokemon.hns.HnsAbilityRegistry
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds
import com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry

/** Count selection is resolved separately from selected-strike arithmetic and sequence stability. */
object HnsRepeatedStrikeCountAuthority {
    enum class Mode { FIXED_TWO, ORDINARY_RANDOM, SKILL_LINK, LOADED_DICE, ACCURACY_PER_STRIKE, SURE_HIT }
    data class Result(
        val nominalCounts: List<Int>?,
        val mode: Mode?,
        val limitation: CalcLimitation? = null
    )

    fun isVariableCountMove(moveId: Int): Boolean =
        moveId in Hns205MoveEffects.variableMultiHitPlainMoveIds || moveId in Hns205MoveEffects.variableMultiHitScaleShotMoveIds ||
            isEscalatingMove(moveId)

    /**
     * `EFFECT_TRIPLE_KICK`: up to three strikes whose power grows by the source power each time. Every
     * strike rolls accuracy again and a miss ends the move, unless Skill Link or Loaded Dice skips it or
     * no strike can miss.
     */
    fun isEscalatingMove(moveId: Int?): Boolean = moveId in HnsMoveMechanicsRegistry.escalatingThreeHitMoveIds

    fun forRequest(request: DamageCalculationRequest): Result {
        if (request.typeSystem != "hns_2_0_5") return unknown()
        val moveId = HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id ?: return unknown()
        if (moveId in Hns205MoveEffects.fixedTwoHitPlainMoveIds)
            return Result(listOf(2), Mode.FIXED_TWO)
        if (!isVariableCountMove(moveId)) return unknown()

        val live = request.hnsLiveBattleState ?: return unknown()
        val attackerVolatiles = live.attackerPersistentVolatiles ?: return unknown()
        val defenderVolatiles = live.defenderPersistentVolatiles ?: return unknown()
        if (!attackerVolatiles.observed || !defenderVolatiles.observed ||
            live.attackerNeutralizingGas == null || live.defenderNeutralizingGas == null) return unknown()
        val abilityId = request.attacker.abilityId ?: return unknown()
        if (HnsAbilityRegistry.classify(abilityId).abilityId != abilityId) return unknown()
        val gasActive = live.attackerNeutralizingGas && !attackerVolatiles.gastroAcid ||
            live.defenderNeutralizingGas && !defenderVolatiles.gastroAcid
        if (isEscalatingMove(moveId) && !growingStrikeOperandsRead(request, live)) return unknown()
        // Skill Link is checked before the hold-effect branch in CancelerMultihitMoves.
        if (abilityId == SKILL_LINK_ABILITY_ID) {
            // Effective ability IDs already fold Gastro Acid to ABILITY_NONE. A still-effective
            // Skill Link paired with Gastro Acid is contradictory, so fail closed.
            if (attackerVolatiles.gastroAcid) return unknown()
            var skillLinkActive = true
            if (gasActive) {
                val abilityShield = HnsHoldEffectAuthority.abilityShieldActiveIgnoringAbilityForRequest(request, HnsItemSide.ATTACKER)
                    ?: return unknown()
                skillLinkActive = abilityShield
            }
            if (skillLinkActive) return Result(
                if (isEscalatingMove(moveId)) ESCALATING_ALL_STRIKES else Hns205MoveEffects.variableMultiHitSkillLinkNominalCounts,
                Mode.SKILL_LINK)
        }

        val hold = HnsHoldEffectAuthority.forRequest(request, HnsItemSide.ATTACKER)
        if (hold.state == HnsHoldEffectState.UNKNOWN || hold.effectiveHoldEffect == null) return unknown()
        // A count override is read from GetBattlerHoldEffect; the raw item label is not authority.
        return if (hold.effectiveHoldEffect == LOADED_DICE_HOLD_EFFECT) {
            Result(if (isEscalatingMove(moveId)) ESCALATING_ALL_STRIKES else Hns205MoveEffects.variableMultiHitLoadedDiceNominalCounts,
                Mode.LOADED_DICE)
        } else if (isEscalatingMove(moveId)) {
            when (everyStrikeConnects(request, live, moveId, gasActive, hold.effectiveHoldEffect)) {
                true -> Result(ESCALATING_ALL_STRIKES, Mode.SURE_HIT)
                false -> Result(listOf(1, 2, 3), Mode.ACCURACY_PER_STRIKE)
                null -> unknown()
            }
        } else {
            ordinary()
        }
    }

    private fun stage(stages: List<Int>?, index: Int): Int? =
        stages?.takeIf { it.size >= 8 && it.all { value -> value in -6..6 } }?.get(index)

    /**
     * Every operand a growing-strike move must have observed, however its strike count is decided. A sure
     * hit never excuses an unread one: the stages also scale the damage, and Glaive Rush doubles it, which
     * is not modelled. Fog refuses.
     */
    private fun growingStrikeOperandsRead(request: DamageCalculationRequest, live: CalcHnsLiveBattleState): Boolean {
        val defenderHold = HnsHoldEffectAuthority.forRequest(request, HnsItemSide.DEFENDER)
        return live.attackerSureHitOnDefender != null && live.attackerUsedMicleBerry != null &&
            live.defenderGlaiveRush == false && live.fieldStatuses != null &&
            live.weatherObserved && live.weatherWord and WEATHER_FOG == 0 &&
            stage(live.attackerStatStages, STAT_ACC) != null && stage(live.defenderStatStages, STAT_EVASION) != null &&
            defenderHold.state != HnsHoldEffectState.UNKNOWN && defenderHold.effectiveHoldEffect != null
    }

    /**
     * Pinned `CanMoveSkipAccuracyCalc` and `GetTotalAccuracy` (`src/battle_util.c:10372,10441`): true when
     * no strike can miss, false when every strike can, null when an operand is unread or not modelled.
     * `RandomPercentage` always succeeds from 100 up. [growingStrikeOperandsRead] has already held.
     */
    private fun everyStrikeConnects(
        request: DamageCalculationRequest, live: CalcHnsLiveBattleState, moveId: Int, gasActive: Boolean, attackerHold: String
    ): Boolean? {
        fun activeAbility(side: HnsItemSide): Int? {
            val id = (if (side == HnsItemSide.ATTACKER) request.attacker else request.defender).abilityId ?: return null
            if (!gasActive) return id
            val shielded = HnsHoldEffectAuthority.abilityShieldActiveIgnoringAbilityForRequest(request, side) ?: return null
            return if (shielded) id else HnsBattlerRuntimeStateIds.ABILITY_NONE
        }
        val attackerAbility = activeAbility(HnsItemSide.ATTACKER) ?: return null
        val defenderAbility = activeAbility(HnsItemSide.DEFENDER) ?: return null
        val defenderVolatiles = live.defenderPersistentVolatiles ?: return null
        val sureHit = live.attackerSureHitOnDefender ?: return null
        val usedMicleBerry = live.attackerUsedMicleBerry ?: return null
        val field = live.fieldStatuses ?: return null
        val accuracyStage = stage(live.attackerStatStages, STAT_ACC) ?: return null
        val evasionStage = stage(live.defenderStatStages, STAT_EVASION) ?: return null
        if (HnsHoldEffectAuthority.forRequest(request, HnsItemSide.DEFENDER).effectiveHoldEffect == "HOLD_EFFECT_EVASION_UP" ||
            attackerAbility in unmodelledAttackerAccuracyAbilityIds || defenderAbility in unmodelledDefenderAccuracyAbilityIds) return null
        // No Guard is not breakable, so a Mold Breaker attacker does not remove the target's.
        if (sureHit || defenderVolatiles.telekinesis ||
            attackerAbility == NO_GUARD_ABILITY_ID || defenderAbility == NO_GUARD_ABILITY_ID) return true

        val evasionIgnored = attackerAbility == KEEN_EYE_ABILITY_ID || defenderVolatiles.foresight || defenderVolatiles.miracleEye
        val (dividend, divisor) = accuracyStageRatios[
            (accuracyStage - if (evasionIgnored) 0 else evasionStage).coerceIn(-6, 6) + 6]

        var accuracies = listOf(dividend * (HeartAndSoul205DataPack.getMove(moveId)?.accuracy ?: return null) / divisor)
        fun scale(numerator: Int, denominator: Int) { accuracies = accuracies.map { it * numerator / denominator } }
        if (attackerAbility == HUSTLE_ABILITY_ID) {
            when (HnsMoveAuthority.forRequest(request, true).category) {
                null -> return null
                com.dualdex.pokemon.MoveCategory.PHYSICAL -> scale(80, 100)
                else -> Unit
            }
        }
        when (attackerHold) {
            "HOLD_EFFECT_WIDE_LENS" -> scale(110, 100)
            // Zoom Lens works only if the target has already acted, which is not known here: keep both.
            "HOLD_EFFECT_ZOOM_LENS" -> accuracies = accuracies + accuracies.map { it * 120 / 100 }
        }
        if (usedMicleBerry) scale(120, 100)
        if (field and com.dualdex.pokemon.hns.HnsFieldStatusData.STATUS_FIELD_GRAVITY != 0) scale(5, 3)
        return when {
            accuracies.all { it >= 100 } -> true
            accuracies.all { it < 100 } -> false
            else -> null
        }
    }

    /**
     * The generic live suppression gate is cleared only when suppression changes this move's
     * count selection or resolves Gastro Acid to the boundary's effective ABILITY_NONE. Gas is
     * not a blanket waiver for other damage abilities on either battler.
     */
    fun suppressionStateExactForVariableCount(request: DamageCalculationRequest): Boolean {
        val moveId = HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id ?: return false
        if (!isVariableCountMove(moveId) || forRequest(request).nominalCounts == null) return false
        val live = request.hnsLiveBattleState ?: return false
        val attackerVolatiles = live.attackerPersistentVolatiles ?: return false
        val defenderVolatiles = live.defenderPersistentVolatiles ?: return false
        if (!attackerVolatiles.observed || !defenderVolatiles.observed ||
            live.attackerNeutralizingGas == null || live.defenderNeutralizingGas == null) return false
        val attackerId = request.attacker.abilityId ?: return false
        val defenderId = request.defender.abilityId ?: return false
        if (HnsAbilityRegistry.classify(attackerId).abilityId != attackerId ||
            HnsAbilityRegistry.classify(defenderId).abilityId != defenderId) return false
        if (attackerVolatiles.gastroAcid && attackerId != HnsBattlerRuntimeStateIds.ABILITY_NONE ||
            defenderVolatiles.gastroAcid && defenderId != HnsBattlerRuntimeStateIds.ABILITY_NONE) return false
        val gasActive = live.attackerNeutralizingGas && !attackerVolatiles.gastroAcid ||
            live.defenderNeutralizingGas && !defenderVolatiles.gastroAcid
        if (!gasActive) return true
        fun safeUnderGas(side: HnsItemSide, abilityId: Int, gastroAcid: Boolean): Boolean {
            if (gastroAcid || abilityId == HnsBattlerRuntimeStateIds.ABILITY_NONE ||
                abilityId == com.dualdex.pokemon.hns.HnsFieldStatusData.ABILITY_NEUTRALIZING_GAS ||
                side == HnsItemSide.ATTACKER && abilityId == SKILL_LINK_ABILITY_ID) return true
            return HnsHoldEffectAuthority.abilityShieldActiveIgnoringAbilityForRequest(request, side) == true
        }
        return safeUnderGas(HnsItemSide.ATTACKER, attackerId, attackerVolatiles.gastroAcid) &&
            safeUnderGas(HnsItemSide.DEFENDER, defenderId, defenderVolatiles.gastroAcid)
    }

    private fun ordinary() = Result(Hns205MoveEffects.variableMultiHitOrdinaryNominalCounts, Mode.ORDINARY_RANDOM)
    private fun unknown() = Result(null, null, CalcLimitation.HNS_REPEATED_STRIKE_STATE_UNKNOWN)

    private const val SKILL_LINK_ABILITY_ID = 92
    private const val KEEN_EYE_ABILITY_ID = 51
    private const val HUSTLE_ABILITY_ID = 55
    private const val NO_GUARD_ABILITY_ID = 99
    // Compound Eyes, Illuminate, Unaware, Victory Star, Ripen, Mind's Eye; plus the weather suppressors.
    private val unmodelledAttackerAccuracyAbilityIds = setOf(14, 35, 109, 162, 247, 300, 13, 76)
    // Sand Veil, Tangled Feet, Snow Cloak, Unaware; plus the weather suppressors.
    private val unmodelledDefenderAccuracyAbilityIds = setOf(8, 77, 81, 109, 13, 76)
    private const val WEATHER_FOG = 1 shl 8 // B_WEATHER_FOG
    private const val STAT_ACC = 6
    private const val STAT_EVASION = 7
    /** `gAccuracyStageRatios` (`src/battle_script_commands.c:848`), stages -6..+6. */
    private val accuracyStageRatios = listOf(33 to 100, 36 to 100, 43 to 100, 50 to 100, 60 to 100, 75 to 100, 1 to 1,
        133 to 100, 166 to 100, 2 to 1, 233 to 100, 133 to 50, 3 to 1)
    private val ESCALATING_ALL_STRIKES = listOf(3)
    private const val LOADED_DICE_HOLD_EFFECT = "HOLD_EFFECT_LOADED_DICE"
}
