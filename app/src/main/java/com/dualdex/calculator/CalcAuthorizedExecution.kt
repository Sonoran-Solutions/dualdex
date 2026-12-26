package com.dualdex.calculator

/** Executes an authorized request and fails closed if the engine contradicts a caveat. */
object CalcAuthorizedExecution {
    const val ECHO_FAILURE: String = "Calculator did not confirm ignored mechanics were neutralized"

    fun calculate(
        verdict: CalcCapabilityVerdict,
        calculate: (DamageCalculationRequest) -> DamageCalculationResponse
    ): DamageCalculationResponse {
        val request = verdict.request
        if (request == null || !verdict.mayRunEngine) {
            return DamageCalculationResponse(success = false, error = "Calculation refused by capability policy")
        }
        val isUnbound = verdict.ruleset == CalcRuleset.UNBOUND_CFRU
        val isCfru = isUnbound || verdict.ruleset == CalcRuleset.CFRU_TIER_B
        val isExpansionTierB = verdict.ruleset == CalcRuleset.EXPANSION_TIER_B
        val isTierB = verdict.ruleset == CalcRuleset.EXPANSION_TIER_B || verdict.ruleset == CalcRuleset.CFRU_TIER_B
        if (isCfru != (request.typeSystem == UnboundCalcInputs.TYPE_SYSTEM) ||
            (isCfru && (verdict.support != CalcSupport.ESTIMATED || request.unboundOperands == null))
        ) return DamageCalculationResponse(
            success = false,
            error = if (isUnbound) "Unbound request was not authorized" else "CFRU request was not authorized"
        )
        if (isExpansionTierB != (request.typeSystem == TierBCalcInputs.EXPANSION_TYPE_SYSTEM) ||
            (isExpansionTierB && (verdict.support != CalcSupport.ESTIMATED || request.expansionTierBOperands == null))
        ) return DamageCalculationResponse(success = false, error = "Expansion Tier-B request was not authorized")
        if (isTierB && (verdict.support != CalcSupport.ESTIMATED ||
                CalcLimitation.TIER_B_ESTIMATED_ENGINE !in verdict.limitations)
        ) return DamageCalculationResponse(success = false, error = "Tier-B request must remain explicitly estimated")

        val isGen12 = Gen12CalcInputs.isGen12(verdict.ruleset)
        if (isGen12 != Gen12CalcInputs.isTypeSystem(request.typeSystem) ||
            (isGen12 && (verdict.support != CalcSupport.ESTIMATED || request.gen12Operands == null))
        ) return DamageCalculationResponse(success = false, error = "Gen 1/2 request was not authorized")

        val isGen45 = Gen45CalcInputs.isGen45(verdict.ruleset)
        if (isGen45 != Gen45CalcInputs.isTypeSystem(request.typeSystem) ||
            (isGen45 && (verdict.support != CalcSupport.ESTIMATED || request.gen45Operands == null))
        ) return DamageCalculationResponse(success = false, error = "Gen 4/5 request was not authorized")

        val response = calculate(request)
        if (isGen12 && response.success &&
            !Gen12CalcInputs.validRolls(response.range, response.minDamage, response.maxDamage)
        ) return DamageCalculationResponse(success = false, error = "Invalid Gen 1/2 calculator result")
        if (isGen45 && response.success &&
            !Gen45CalcInputs.validRolls(response.range, response.minDamage, response.maxDamage)
        ) return DamageCalculationResponse(success = false, error = "Invalid Gen 4/5 calculator result")
        if (isUnbound && response.success &&
            !validUnboundRolls(response.range, response.minDamage, response.maxDamage)
        ) {
            return DamageCalculationResponse(success = false, error = "Invalid Unbound calculator result")
        }
        if (isTierB && response.success && (
            !validUnboundRolls(response.range, response.minDamage, response.maxDamage) ||
                !validTierBResponseMetadata(request, response)
            )
        ) {
            return DamageCalculationResponse(
                success = false,
                error = if (isCfru) "Invalid Unbound calculator result" else "Invalid addon calculator result"
            )
        }
        if (response.success && !validRepeatedStrikeResponse(request, response)) {
            return DamageCalculationResponse(success = false, error = "Calculator did not confirm repeated-strike scope")
        }
        if (!response.success || verdict.ignoredMechanics.isEmpty()) return response

        val echo = response.engineEcho
        if (echo == null || !echo.hasCompleteContract) {
            return DamageCalculationResponse(success = false, error = ECHO_FAILURE)
        }

        for (mechanic in verdict.ignoredMechanics) {
            val neutral = when (mechanic) {
                is IgnoredCalcMechanic.Ability -> {
                    val attacker = mechanic.decision.side == HnsAbilitySide.ATTACKER
                    val sent = if (attacker) request.attacker else request.defender
                    val echoed = if (attacker) echo.attackerAbility else echo.defenderAbility
                    if (sent.abilityId != null && sent.abilityId == mechanic.decision.abilityId) {
                        mayKeepIdentity(request, mechanic) && echoed == sent.ability
                    } else {
                        echoed == "(other)"
                    }
                }
                is IgnoredCalcMechanic.Item -> {
                    val attacker = mechanic.decision.side == HnsItemSide.ATTACKER
                    val sent = if (attacker) request.attacker else request.defender
                    val echoed = if (attacker) echo.attackerItem else echo.defenderItem
                    if (sent.itemId != null && sent.itemId == mechanic.decision.itemId) {
                        // An item the engine does not model is sent as an ID without a name.
                        mayKeepIdentity(request, mechanic) && echoed == sent.item
                    } else {
                        echoed == null
                    }
                }
                is IgnoredCalcMechanic.Field -> request.hnsLiveBattleState?.fieldStatuses?.let {
                    (it and mechanic.decision.rawMask) == 0
                } == true
            }
            if (!neutral) return DamageCalculationResponse(success = false, error = ECHO_FAILURE)
        }
        return response
    }

    /**
     * The only ignored identities the policy sends unneutralized: ones the selected move reads as its
     * own operand, whose caveat (a survival cap, execution state or turn order) the engine never applies.
     */
    private fun mayKeepIdentity(request: DamageCalculationRequest, mechanic: IgnoredCalcMechanic): Boolean =
        CalcCapabilityPolicy.isEngineInertCaveat(mechanic) && HnsPostBetaMoveAuthority.readsIdentity(request, mechanic)

    internal fun validRepeatedStrikeResponse(request: DamageCalculationRequest, response: DamageCalculationResponse): Boolean {
        if (!HnsRepeatedStrikeAuthority.isFamily(request)) return response.repeatedStrike == null
        if (HnsRepeatedStrikeAuthority.forRequest(request).stability != HnsRepeatedStrikeAuthority.Stability.STABLE) return false
        val countAuthority = HnsRepeatedStrikeCountAuthority.forRequest(request)
        val expectedCounts = countAuthority.nominalCounts ?: return false
        val sequence = response.repeatedStrike ?: return false
        val hp = request.hnsLiveBattleState?.defenderHp ?: return false
        val expectedAssumptions = listOf(
            if (request.move.isCrit) "All executed strikes critical" else "All executed strikes noncritical",
            "Conditional on successful connection from unchanged observed operands, including chosen move/protection; no intervening action before the selected move",
            "Independent damage rolls; interval endpoints do not imply every interior value is reachable"
        )
        val rolls = sequence.firstStrikeRolls
        if (sequence.nominalCounts != expectedCounts || rolls.size != 16 || rolls.any { it < 0 } ||
            rolls != rolls.sorted() || sequence.totals.map { it.nominalCount } != expectedCounts ||
            sequence.assumptions != expectedAssumptions ||
            sequence.totalUnavailableReasons.isNotEmpty() || response.range.isNotEmpty() || response.koChanceText.isNotEmpty()) return false
        // Triple Kick and Triple Axel list their own rolls for strikes 2 and 3; every other family repeats one strike.
        val escalating = HnsRepeatedStrikeCountAuthority.isEscalatingMove(
            com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id)
        val later = sequence.laterStrikeRolls
        if (later.size != (if (escalating) expectedCounts.last() - 1 else 0) ||
            later.any { it.size != 16 || it != it.sorted() || it.first() < 0 || (it.last() == 0) != (rolls.last() == 0) }) return false
        val strikes = List(expectedCounts.last()) { index -> if (index == 0 || !escalating) rolls else later[index - 1] }
        val hi = rolls.last()
        /** Strikes needed to use up the target's HP when each deals [damage], capped at [count]. */
        fun hits(count: Int, damage: (List<Int>) -> Int): Int {
            var total = 0L
            for (index in 0 until count) {
                total += damage(strikes[index])
                if (total >= hp) return index + 1
            }
            return count
        }
        val totals = expectedCounts.map { count ->
            RepeatedStrikeTotal(count,
                minOf(hp.toLong(), strikes.take(count).sumOf { it.first().toLong() }).toInt(),
                minOf(hp.toLong(), strikes.take(count).sumOf { it.last().toLong() }).toInt(),
                if (hi == 0) 0 else hits(count) { it.last() },
                if (hi == 0) 0 else hits(count) { it.first() })
        }
        return sequence.totals == totals && response.minDamage == totals.minOf { it.minHpLoss } &&
            response.maxDamage == totals.maxOf { it.maxHpLoss }
    }
}

internal fun validUnboundRolls(rolls: List<Int>, min: Int, max: Int): Boolean =
    rolls.size == 16 && rolls.first() == min && rolls.last() == max && rolls.first() >= 0 &&
        (rolls.first() > 0 || rolls.last() == 0) && rolls.zipWithNext().all { (low, high) -> low <= high }

internal fun validTierBResponseMetadata(
    request: DamageCalculationRequest,
    response: DamageCalculationResponse
): Boolean {
    val expected = expectedAddonDisplayMetadata(request) ?: return false
    if (response.attackerName.isBlank() || response.defenderName.isBlank() || response.moveName.isBlank()) {
        return false
    }
    if (response.attackerName != expected.attackerName ||
        response.defenderName != expected.defenderName ||
        response.moveName != expected.moveName ||
        response.defenderMaxHP != expected.defenderMaxHp
    ) return false
    if (request.typeSystem == TierBCalcInputs.EXPANSION_TYPE_SYSTEM) {
        val eff = response.effectiveness ?: return false
        if (!eff.isFinite()) return false
        val consistent = (eff == 0.0 && response.range.all { it == 0 }) ||
            (eff > 0.0 && response.range.all { it >= 1 })
        if (!consistent) return false
    }
    return true
}
