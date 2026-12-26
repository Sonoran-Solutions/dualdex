package com.dualdex.battle

import com.dualdex.calculator.CalcDataOverrides
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcFieldInput
import com.dualdex.calculator.CalcGameTypes
import com.dualdex.calculator.CalcHnsRuntimeRules
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcParticipantPresenter
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.CalcCapabilityVerdict
import com.dualdex.calculator.Gen12BattleKey
import com.dualdex.calculator.HnsAbilityRequestDecision
import com.dualdex.calculator.HnsItemRequestDecision
import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.gen12.Gen12LiveBattle
import com.dualdex.pokemon.hns.BattlerRuntimeObservation
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.pokemon.hns.HnsFairyTypeMappings
import com.dualdex.pokemon.hns.HnsOptionStyle
import com.dualdex.pokemon.hns.normalizeHnsBattlerTypes
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust

/** Immutable ViewModel observations needed to prepare one exact H&S live calculation. */
data class BattleHnsCalculationContext(
    val playerParty: List<ParsedPokemon>,
    val activePlayerSlot: Int,
    val activeEnemySlot: Int?,
    val challengeSettings: HnsChallengeSettingsSnapshot?,
    val playerBattlerState: BattlerRuntimeObservation?,
    val enemyBattlerState: BattlerRuntimeObservation?,
    val activeBattle: Boolean,
    /** Snapshot token prevents delayed Battle jobs from contaminating a later session. */
    val coverageSession: Long? = null,
    /** Observed moves of the active non-H&S battler ([PartyMovePp.observedMoves]), null when unread. */
    val livePlayerMoves: List<Int>? = null
)

/** Stable, value-based participant key (the ParsedPokemon move/PP fields are primitive arrays). */
data class BattlePokemonPresentationKey(
    /** Hidden Power is authorized only for the record whose personality matches the live battler. */
    val pid: Long,
    val species: Int,
    val level: Int,
    val heldItem: Int,
    val natureName: String,
    val currentHp: Int,
    val maxHp: Int,
    val statusCondition: Long,
    val ivs: List<Int>,
    val evs: List<Int>,
    val moves: List<Int>,
    val pp: List<Int>,
    /** Gen 1/2 damage is computed from the observed stats, and Return/Frustration from happiness. */
    val stats: List<Int>,
    val friendship: Int,
    val ivsEvsKnown: Boolean
) {
    companion object {
        fun from(mon: ParsedPokemon?): BattlePokemonPresentationKey? = mon?.let {
            BattlePokemonPresentationKey(
                pid = it.pid,
                species = it.species,
                level = it.level,
                heldItem = it.heldItem,
                natureName = it.natureName,
                currentHp = it.currentHp,
                maxHp = it.maxHp,
                statusCondition = it.statusCondition,
                ivs = listOf(it.hpIv, it.attackIv, it.defenseIv, it.spAttackIv, it.spDefenseIv, it.speedIv),
                evs = listOf(it.hpEv, it.attackEv, it.defenseEv, it.spAttackEv, it.spDefenseEv, it.speedEv),
                moves = it.moves.toList(),
                pp = it.pp.toList(),
                stats = listOf(it.attack, it.defense, it.spAttack, it.spDefense, it.speed),
                friendship = it.friendship,
                ivsEvsKnown = it.ivsEvsKnown
            )
        }
    }
}

/** All calculator operands the Battle move-presentation job reads, including observed H&S state. */
data class BattleMovePresentationCacheKey(
    val attacker: BattlePokemonPresentationKey?,
    val defender: BattlePokemonPresentationKey?,
    val profile: RomHackProfile,
    val runtimeTrust: RuntimeRomTrust,
    val playerStages: StatStages?,
    val enemyStages: StatStages?,
    val activeBattle: Boolean,
    val coverageSession: Long?,
    val activePlayerSlot: Int,
    val activeEnemySlot: Int?,
    val challengeSettings: HnsChallengeSettingsSnapshot?,
    val playerBattlerState: BattlerRuntimeObservation?,
    val enemyBattlerState: BattlerRuntimeObservation?,
    val gen12Battle: Gen12BattleKey? = null,
    val foeItem: FoeItemIntel? = null,
    val livePlayerMoves: List<Int>? = null
) {
    companion object {
        fun from(
            attacker: ParsedPokemon?,
            defender: ParsedPokemon?,
            profile: RomHackProfile,
            runtimeTrust: RuntimeRomTrust,
            playerStages: StatStages?,
            enemyStages: StatStages?,
            context: BattleHnsCalculationContext,
            gen12Battle: Gen12LiveBattle? = null,
            foeItem: FoeItemIntel? = null
        ) = BattleMovePresentationCacheKey(
            attacker = BattlePokemonPresentationKey.from(attacker),
            defender = BattlePokemonPresentationKey.from(defender),
            profile = profile,
            runtimeTrust = runtimeTrust,
            playerStages = playerStages,
            enemyStages = enemyStages,
            activeBattle = context.activeBattle,
            coverageSession = context.coverageSession,
            activePlayerSlot = context.activePlayerSlot,
            activeEnemySlot = context.activeEnemySlot,
            challengeSettings = context.challengeSettings,
            playerBattlerState = context.playerBattlerState,
            enemyBattlerState = context.enemyBattlerState,
            gen12Battle = Gen12BattleKey.from(gen12Battle),
            foeItem = foeItem,
            livePlayerMoves = context.livePlayerMoves
        )
    }
}

/** A boundary-authorized result or refusal, ready for the move-card model. */
data class BattleHnsDamagePresentation(
    val category: MoveCategory?,
    val moveType: PokemonType? = null,
    val effectiveness: EffectivenessLabel? = null,
    val effectivenessConfidence: DataConfidence = DataConfidence.UNAVAILABLE,
    val confidence: DamageConfidence = DamageConfidence.UNAVAILABLE,
    val repeatedStrike: com.dualdex.calculator.RepeatedStrikeResult? = null,
    val damageScope: String? = null,
    val minDamage: Int = 0,
    val maxDamage: Int = 0,
    val range: List<Int> = emptyList(),
    val damageRolls: List<Int> = emptyList(),
    val koChanceText: String = "",
    val support: CalcSupport? = null,
    val limitations: List<CalcLimitation> = emptyList(),
    /** Structured unresolved ability blockers; the UI must not truncate away blocker names. */
    val abilityBlockers: List<HnsAbilityRequestDecision> = emptyList(),
    /** Structured unresolved held-item blockers (side + exact pinned item identity). */
    val itemBlockers: List<HnsItemRequestDecision> = emptyList(),
    /** Every blocker class of a refusal, in display order; nothing is hidden behind another class. */
    val blockers: List<DamageBlockerPresentation> = emptyList(),
    /** Same structured ability/item causes, now explicitly ignored for an estimate. */
    val ignoredMechanics: List<DamageBlockerPresentation> = emptyList(),
    val unavailableReason: String? = null
)

/**
 * Connects Battle move cards to the production authorization boundary. This class prepares live
 * inputs with the same participant presenter as CalcTab, asks CalcRequestBoundary for permission,
 * and only executes a Ready ESTIMATED H&S request. It contains no H&S mechanics policy of its own.
 */
object BattleHnsDamagePresenter {

    private data class HnsMoveTypePresentation(
        val moveType: PokemonType?,
        val effectiveness: EffectivenessLabel? = null,
        val effectivenessConfidence: DataConfidence = DataConfidence.UNAVAILABLE
    )

    fun build(
        moveInfo: MoveInfo,
        defender: ParsedPokemon?,
        profile: RomHackProfile,
        runtimeTrust: RuntimeRomTrust?,
        context: BattleHnsCalculationContext?,
        calculator: BattleDamageCalculator,
        attackerStages: StatStages?,
        defenderStages: StatStages?,
        coverageLogger: com.dualdex.coverage.HnsCalcCoverageLogger = com.dualdex.coverage.HnsCoverage.logger
    ): BattleHnsDamagePresentation {
        val rules = CalcRequestBoundary.resolveHnsRuntimeRules(
            profile = profile,
            trust = runtimeTrust,
            challengeSettings = context?.challengeSettings
        )
        val typePresentation = resolveTypePresentation(
            moveInfo, defender, profile, runtimeTrust, rules, context
        )
        val category = resolveCategory(moveInfo, profile, rules, typePresentation.moveType)

        if (context == null || defender == null || !context.activeBattle) {
            return BattleHnsDamagePresentation(
                category = category,
                moveType = typePresentation.moveType,
                effectiveness = typePresentation.effectiveness,
                effectivenessConfidence = typePresentation.effectivenessConfidence,
                unavailableReason = "Live battle state incomplete",
                limitations = listOf(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
            )
        }

        val pack = GameDataPackRegistry.getForProfile(profile)
        val attackerState = CalcParticipantPresenter.attacker(
            party = context.playerParty,
            selectedIndex = context.activePlayerSlot,
            speciesNameOf = { member -> pack.getSpecies(member.species)?.name.orEmpty() },
            playerStages = attackerStages,
            isExpansionItems = profile.hasPhysSpecSplit,
            playerBattlerState = context.playerBattlerState,
            isExactHns = true,
            activeBattle = true
        )
        val defenderSpecies = pack.getSpecies(defender.species)?.name.orEmpty()
        val defenderState = CalcParticipantPresenter.defender(
            observedOpponent = defender,
            chosenSpecies = defenderSpecies,
            enemyStages = defenderStages,
            isExpansionItems = profile.hasPhysSpecSplit,
            enemyBattlerState = context.enemyBattlerState,
            isExactHns = true,
            activeEnemySlot = context.activeEnemySlot,
            activeBattle = true
        )

        val outcome = CalcRequestBoundary.build(
            profile = profile,
            trust = runtimeTrust,
            attacker = attackerState,
            defender = defenderState,
            move = CalcMoveInput(name = moveInfo.name),
            // In an active H&S battle the boundary replaces all caller defaults below with
            // observed runtime state, or refuses if the corresponding word was not read.
            field = CalcFieldInput(gameType = if (observedDoubles(context)) CalcGameTypes.DOUBLES else CalcGameTypes.SINGLES),
            challengeSettings = context.challengeSettings,
            playerBattlerState = context.playerBattlerState,
            enemyBattlerState = context.enemyBattlerState,
            activeBattle = true
        )

        val verdict = when (outcome) {
            is CalcRequestOutcome.Refused -> outcome.verdict
            is CalcRequestOutcome.Ready -> outcome.verdict
        }
        com.dualdex.coverage.HnsCoverage.observe(moveInfo, defender, profile, context, outcome, coverageLogger)
        HnsFieldDiagnostics.record(verdict.hnsFieldDiagnostics?.fieldState)

        return when (outcome) {
            is CalcRequestOutcome.Refused -> {
                val blockers = DamageBlockerPresentation.from(outcome.verdict, observedDoubles(context))
                // Keep the typed Battle presentation aligned with the request-level refusal list.
                // A complete caveat decision is not a blocker just because another cause refused.
                val abilityBlockers = blockers.filterIsInstance<DamageBlockerPresentation.Ability>()
                    .map { it.decision }
                val itemBlockers = blockers.filterIsInstance<DamageBlockerPresentation.Item>()
                    .map { it.decision }
                BattleHnsDamagePresentation(
                    category = category,
                    moveType = typePresentation.moveType,
                    effectiveness = typePresentation.effectiveness,
                    effectivenessConfidence = typePresentation.effectivenessConfidence,
                    support = outcome.verdict.support,
                    limitations = outcome.verdict.limitations,
                    abilityBlockers = abilityBlockers,
                    itemBlockers = itemBlockers,
                    blockers = blockers,
                    unavailableReason = DamageBlockerPresentation.headline(blockers)
                )
            }
            is CalcRequestOutcome.Ready -> {
                val requestTypePresentation = resolveTypePresentation(
                    moveInfo = moveInfo,
                    defender = defender,
                    profile = profile,
                    runtimeTrust = runtimeTrust,
                    rules = rules,
                    context = context,
                    request = outcome.request
                )
                val authorizedCategory = categoryFromRequest(outcome.request)
                    ?: resolveCategory(moveInfo, profile, rules, requestTypePresentation.moveType)
                if (outcome.verdict.support != CalcSupport.ESTIMATED ||
                    authorizedCategory == MoveCategory.STATUS ||
                    // A damaging move may resolve to exactly 0 (Spit Up with no Stockpile); the engine says why.
                    maxOf(moveInfo.power, outcome.request.moveOverride?.basePower ?: 0) <= 0
                ) {
                    BattleHnsDamagePresentation(
                        category = authorizedCategory ?: category,
                        moveType = requestTypePresentation.moveType,
                        effectiveness = requestTypePresentation.effectiveness,
                        effectivenessConfidence = requestTypePresentation.effectivenessConfidence,
                        support = outcome.verdict.support,
                        limitations = outcome.verdict.limitations,
                        unavailableReason = if (outcome.verdict.support == CalcSupport.ESTIMATED) null else "Calculation not supported"
                    )
                } else {
                    val response = com.dualdex.calculator.CalcAuthorizedExecution.calculate(outcome.verdict) {
                        calculator.calculate(it)
                    }
                    if (response.success) {
                        BattleHnsDamagePresentation(
                            category = parseCategory(response.moveCategory) ?: authorizedCategory ?: category,
                            moveType = requestTypePresentation.moveType,
                            effectiveness = requestTypePresentation.effectiveness,
                            effectivenessConfidence = requestTypePresentation.effectivenessConfidence,
                            confidence = DamageConfidence.ESTIMATE,
                            repeatedStrike = response.repeatedStrike,
                            damageScope = response.damageScope
                                ?: com.dualdex.calculator.HnsPostBetaMoveAuthority.damageScopeCaveat(
                                    moveInfo.id, outcome.verdict.request?.hnsLiveBattleState?.attackerTimesGotHit),
                            minDamage = response.minDamage,
                            maxDamage = response.maxDamage,
                            range = response.range,
                            damageRolls = response.exactRolls,
                            koChanceText = response.koChanceText,
                            support = outcome.verdict.support,
                            limitations = outcome.verdict.limitations,
                            ignoredMechanics = DamageBlockerPresentation.ignoredFrom(outcome.verdict)
                        )
                    } else {
                        BattleHnsDamagePresentation(
                            category = parseCategory(response.moveCategory) ?: authorizedCategory ?: category,
                            moveType = requestTypePresentation.moveType,
                            effectiveness = requestTypePresentation.effectiveness,
                            effectivenessConfidence = requestTypePresentation.effectivenessConfidence,
                            support = outcome.verdict.support,
                            unavailableReason = response.error ?: "Calculation unavailable"
                        )
                    }
                }
            }
        }
    }

    private fun categoryFromRequest(request: com.dualdex.calculator.DamageCalculationRequest): MoveCategory? {
        val override = request.moveOverride ?: return null
        parseCategory(override.category)?.let { return it }
        if (request.hnsRuntimeRules?.optionStyle != HnsOptionStyle.TYPE_BASED) return null
        val type = PokemonType.fromString(override.type) ?: return null
        return MoveEffectiveness.categoryForType(type)
    }

    private fun resolveCategory(
        moveInfo: MoveInfo,
        profile: RomHackProfile,
        rules: CalcHnsRuntimeRules?,
        effectiveMoveType: PokemonType?
    ): MoveCategory? {
        val pack = GameDataPackRegistry.getForProfile(profile)
        val pinnedMove = pack.getMoveByName(moveInfo.name) ?: return null
        if (pinnedMove.category == MoveCategory.STATUS) return MoveCategory.STATUS
        return when (rules?.optionStyle) {
            HnsOptionStyle.PER_MOVE_SPLIT -> CalcDataOverrides.resolveHnsMoveCategory(moveInfo.name, profile, rules)
            HnsOptionStyle.TYPE_BASED -> effectiveMoveType?.let(MoveEffectiveness::categoryForType)
            else -> null
        }
    }

    private fun resolveTypePresentation(
        moveInfo: MoveInfo,
        defender: ParsedPokemon?,
        profile: RomHackProfile,
        runtimeTrust: RuntimeRomTrust?,
        rules: CalcHnsRuntimeRules?,
        context: BattleHnsCalculationContext?,
        request: com.dualdex.calculator.DamageCalculationRequest? = null
    ): HnsMoveTypePresentation {
        val pack = GameDataPackRegistry.getForProfile(profile)
        val pinnedMove = pack.getMoveByName(moveInfo.name) ?: return HnsMoveTypePresentation(null)
        // Without an authorized request the data-pack type of these moves is only a placeholder, so it
        // must not decide a type, a type-based category or an effectiveness label.
        if (request == null && com.dualdex.calculator.HnsPostBetaMoveAuthority.hasDynamicType(pinnedMove.id)) {
            return HnsMoveTypePresentation(null)
        }
        val moveOverride = request?.moveOverride
            ?: CalcDataOverrides.buildHnsMoveOverride(moveInfo.name, profile, rules)
            ?: return HnsMoveTypePresentation(null)
        if (pinnedMove.type == PokemonType.FAIRY && rules?.fairyTypesEnabled == null) {
            return HnsMoveTypePresentation(null)
        }
        var effectiveMoveType = PokemonType.fromString(moveOverride.type)
            ?: return HnsMoveTypePresentation(null)

        if (context?.activeBattle == true) {
            val observations = matchingLiveObservations(profile, runtimeTrust, context)
                ?: return HnsMoveTypePresentation(null)
            val player = observations.first
            if (player.volatileElectrified ||
                (effectiveMoveType == PokemonType.NORMAL &&
                    (player.fieldStatuses and HnsBattlerRuntimeStateIds.STATUS_FIELD_ION_DELUGE) != 0)
            ) {
                effectiveMoveType = PokemonType.ELECTRIC
            }
        }

        if (pinnedMove.category == MoveCategory.STATUS || defender == null || defender.isEmpty || !defender.isValid) {
            return HnsMoveTypePresentation(effectiveMoveType)
        }

        val defenderName = pack.getSpecies(defender.species)?.name
            ?: return HnsMoveTypePresentation(effectiveMoveType)
        if (rules == null || rules.randomTypesEnabled != false || rules.randomTypeEffectivenessEnabled != false) {
            return HnsMoveTypePresentation(effectiveMoveType)
        }
        if (rules.fairyTypesEnabled == null &&
            HnsFairyTypeMappings.getPreFairyTypes(defenderName) != null
        ) {
            return HnsMoveTypePresentation(effectiveMoveType)
        }

        val defenderTypeNames = request?.defenderOverride?.types
            ?: CalcDataOverrides.buildSpeciesOverride(defenderName, pack, rules.fairyTypesEnabled)?.types
            ?: return HnsMoveTypePresentation(effectiveMoveType)
        val defenderTypes = defenderTypeNames.map { PokemonType.fromString(it) ?: return HnsMoveTypePresentation(effectiveMoveType) }
        if (defenderTypes.isEmpty() || defenderTypes.size > 2) return HnsMoveTypePresentation(effectiveMoveType)

        if (context?.activeBattle == true) {
            val observations = matchingLiveObservations(profile, runtimeTrust, context)
                ?: return HnsMoveTypePresentation(effectiveMoveType)
            val enemy = observations.second
            if (!enemy.persistentVolatilesObserved || enemy.volatileRoostActive) {
                return HnsMoveTypePresentation(effectiveMoveType)
            }
            val observedTypeNames = normalizeHnsBattlerTypes(enemy.types)
                ?: return HnsMoveTypePresentation(effectiveMoveType)
            val observedTypes = observedTypeNames.map { typeName ->
                PokemonType.fromString(typeName) ?: return HnsMoveTypePresentation(effectiveMoveType)
            }
            if (observedTypes.isEmpty() || observedTypes.size > 2 || observedTypes.toSet() != defenderTypes.toSet()) {
                return HnsMoveTypePresentation(effectiveMoveType)
            }
        }

        val label = MoveEffectiveness.confidence(
            moveType = effectiveMoveType,
            defenderType1 = defenderTypes[0],
            defenderType2 = defenderTypes.getOrNull(1),
            steelResistsGhostDark = profile.steelResistsGhostDark,
            dataPack = pack
        ) ?: return HnsMoveTypePresentation(effectiveMoveType)
        val confidence = if (CalcCapabilityPolicy.isExactRuntimeVerified(profile, runtimeTrust) &&
            pack.isMoveAuthoritative(moveInfo.id) && pack.isSpeciesAuthoritative(defender.species)
        ) DataConfidence.VERIFIED else DataConfidence.ESTIMATE
        return HnsMoveTypePresentation(effectiveMoveType, label, confidence)
    }

    private fun matchingLiveObservations(
        profile: RomHackProfile,
        runtimeTrust: RuntimeRomTrust?,
        context: BattleHnsCalculationContext
    ): Pair<com.dualdex.pokemon.hns.HnsBattlerRuntimeState, com.dualdex.pokemon.hns.HnsBattlerRuntimeState>? {
        if (!CalcCapabilityPolicy.isExactRuntimeVerified(profile, runtimeTrust)) return null
        val player = context.playerBattlerState?.state ?: return null
        val enemy = context.enemyBattlerState?.state ?: return null
        val pairMatches = player.status == HnsBattlerRuntimeStatus.OBSERVED &&
            enemy.status == HnsBattlerRuntimeStatus.OBSERVED &&
            player.partySlot == context.activePlayerSlot &&
            context.activeEnemySlot != null && enemy.partySlot == context.activeEnemySlot &&
            player.volatilesObserved &&
            player.fieldStatusesReadable && enemy.fieldStatusesReadable &&
            player.fieldStatuses == enemy.fieldStatuses
        return if (pairMatches) player to enemy else null
    }

    private fun parseCategory(category: String?): MoveCategory? = when (category?.lowercase()) {
        "physical" -> MoveCategory.PHYSICAL
        "special" -> MoveCategory.SPECIAL
        "status" -> MoveCategory.STATUS
        else -> null
    }

    private fun observedDoubles(context: BattleHnsCalculationContext?): Boolean {
        val playerState = context?.playerBattlerState?.state
        val enemyState = context?.enemyBattlerState?.state
        return playerState?.battlersCountReadable == true &&
            enemyState?.battlersCountReadable == true &&
            playerState.battlersCount == 4 && enemyState.battlersCount == 4
    }
}
