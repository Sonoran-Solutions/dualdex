package com.dualdex.calculator

import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.pokemon.hns.HnsChallengeSettingsStatus
import com.dualdex.pokemon.hns.HnsOptionStyle
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds
import com.dualdex.pokemon.hns.normalizeHnsBattlerTypes
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust

/**
 * Outcome of building a production damage-calculation request.
 *
 * The boundary either produces a request *and* the verdict that authorises it, or it produces no
 * request at all. There is deliberately no third state, and no path that returns a request without
 * a verdict, so a caller cannot compute damage without also knowing what the result is worth.
 */
sealed class CalcRequestOutcome {

    /** A request may be sent, with [verdict] describing exactly what the result is worth. */
    data class Ready(
        val request: DamageCalculationRequest,
        val verdict: CalcCapabilityVerdict
    ) : CalcRequestOutcome()

    /** No request may be sent. [verdict] is always [CalcSupport.UNSUPPORTED]. */
    data class Refused(val verdict: CalcCapabilityVerdict) : CalcRequestOutcome()
}

/**
 * The production request-building boundary between the companion UI and the embedded calculator.
 *
 * This is the only place that may turn application state into a calculation request. Every public
 * entrypoint funnels into one authorization decision, so a caller cannot get a weaker answer by
 * choosing a different overload.
 *
 * ## What decides "trusted"
 *
 * Reading a value from the game does **not** make it untrusted, and it does not make it complete.
 * Two independent questions are asked, and they produce two independent reasons:
 *
 * | Situation | Treatment |
 * |---|---|
 * | live inputs, ROM not exact-trusted | refused: the *read* is untrusted ([CalcLimitation.LIVE_INPUTS_NOT_VERIFIED]) |
 * | live inputs, exact-trusted ROM, a required field unknown | refused: the *evidence* is incomplete ([CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN]) |
 * | live inputs, exact-trusted ROM, context complete | evaluated on its actual mechanics and inputs - the live source is not itself a reason to refuse |
 * | manual hypothetical | the policy's estimate/verified rules, with assumptions disclosed |
 *
 * Provenance is carried by the request itself ([CalcPokemonInput.origin]), so a caller cannot erase
 * it by picking a different overload; see [isFromLiveRead]. The legacy Boolean may only *add* live
 * provenance, never remove it.
 */
object CalcRequestBoundary {

    /**
     * Gen III moves whose cartridge power depends on unread `BattlePokemon.status2` (`+0x50`)
     * or `gDisableStruct` multi-turn / Stockpile counters (`Rollout`, `Fury Cutter`, `Spit Up`,
     * `Ice Ball`).
     */
    private val VANILLA_UNREAD_STATEFUL_MOVE_IDS = setOf(205, 210, 255, 301)

    /**
     * Build the request for a manual or already-assembled calculation on [profile].
     *
     * Live provenance is read from the request itself. A request whose participants declare
     * [CalcInputOrigin.LIVE_READ] is treated as a live read here even though this overload has no
     * flag, so a caller cannot bypass the live-read rules by calling the three-argument form.
     */
    fun build(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        request: DamageCalculationRequest,
        challengeSettings: HnsChallengeSettingsSnapshot? = null,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation? = null,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation? = null,
        activeBattle: Boolean = false,
        battlePresence: com.dualdex.battle.BattlePresence? = null,
        livePlayerBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null,
        liveEnemyBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null
    ): CalcRequestOutcome = authorize(
        profile = profile,
        trust = trust,
        request = request,
        liveReadHint = false,
        challengeSettings = challengeSettings,
        playerBattlerState = playerBattlerState,
        enemyBattlerState = enemyBattlerState,
        activeBattle = activeBattle,
        battlePresence = battlePresence,
        livePlayerBattler = livePlayerBattler,
        liveEnemyBattler = liveEnemyBattler
    )

    /**
     * Build the request for one participant pair, prepared through [CalcInputPreparation].
     *
     * This is the overload production callers use, because it starts from the same
     * [CalcParticipantState] values the screen holds rather than from a hand-assembled request. The
     * preparation records what a live read did not carry, and that record travels with the request
     * into [CalcCapabilityPolicy], so a verified hash cannot convert an unobserved status, ability
     * or stat stage into an authoritative one.
     */
    fun build(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        attacker: CalcParticipantState,
        defender: CalcParticipantState,
        move: CalcMoveInput,
        field: CalcFieldInput,
        gen: Int = 3,
        challengeSettings: HnsChallengeSettingsSnapshot? = null,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation? = null,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation? = null,
        activeBattle: Boolean = false,
        battlePresence: com.dualdex.battle.BattlePresence? = null,
        livePlayerBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null,
        liveEnemyBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null
    ): CalcRequestOutcome {
        val prepared = CalcInputPreparation.prepare(
            attacker = attacker,
            defender = defender,
            move = move,
            field = field,
            gen = gen
        )
        return authorize(
            profile = profile,
            trust = trust,
            request = prepared.request,
            liveReadHint = false,
            attackerRecord = attacker.ivRecord,
            defenderRecord = defender.ivRecord,
            challengeSettings = challengeSettings,
            playerBattlerState = playerBattlerState,
            enemyBattlerState = enemyBattlerState,
            activeBattle = activeBattle,
            battlePresence = battlePresence,
            livePlayerBattler = livePlayerBattler,
            liveEnemyBattler = liveEnemyBattler
        )
    }

    /**
     * Build the request, with an explicit live-read flag for callers that cannot set
     * [CalcPokemonInput.origin].
     *
     * [inputsFromLiveRead] is a *hint*: it can only add live provenance. Passing `false` for a
     * request whose participants already declare a live read does not make that request manual.
     */
    fun build(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        request: DamageCalculationRequest,
        inputsFromLiveRead: Boolean,
        challengeSettings: HnsChallengeSettingsSnapshot? = null,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation? = null,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation? = null,
        activeBattle: Boolean = false,
        battlePresence: com.dualdex.battle.BattlePresence? = null,
        livePlayerBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null,
        liveEnemyBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null
    ): CalcRequestOutcome = authorize(
        profile = profile,
        trust = trust,
        request = request,
        liveReadHint = inputsFromLiveRead,
        challengeSettings = challengeSettings,
        playerBattlerState = playerBattlerState,
        enemyBattlerState = enemyBattlerState,
        activeBattle = activeBattle,
        battlePresence = battlePresence,
        livePlayerBattler = livePlayerBattler,
        liveEnemyBattler = liveEnemyBattler
    )

    /**
     * Resolves calculator-owned [CalcHnsRuntimeRules] from [challengeSettings] under strict trust.
     *
     * Trust Contract:
     * 1. Profile must resolve to exact H&S 2.0.5 capability.
     * 2. Runtime trust must be exactRuntimeVerified for this profile.
     * 3. Snapshot must be non-null and have status OBSERVED (OBSERVED_INVALID or UNAVAILABLE fails closed).
     * 4. Each field must be observed and in-domain (outOfDomain fails closed to unknown).
     *
     * Source defaults are NEVER substituted. Non-H&S profiles or unverified trust produce null.
     */
    fun resolveHnsRuntimeRules(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        challengeSettings: HnsChallengeSettingsSnapshot?
    ): CalcHnsRuntimeRules? {
        val capability = CalcCapabilityPolicy.capabilityFor(profile) ?: return null
        if (capability.ruleset != CalcRuleset.HNS_2_0_5) return null
        if (!CalcCapabilityPolicy.isExactRuntimeVerified(profile, trust)) return null
        if (challengeSettings == null || challengeSettings.status != HnsChallengeSettingsStatus.OBSERVED) return null

        val optionStyle = if (challengeSettings.optionStyle.observed && !challengeSettings.optionStyle.outOfDomain) {
            challengeSettings.optionStyleSemantics
        } else {
            HnsOptionStyle.UNAVAILABLE
        }

        val fairy = if (challengeSettings.txModeFairyTypes.observed && !challengeSettings.txModeFairyTypes.outOfDomain) {
            challengeSettings.txModeFairyTypes.observedFlag
        } else {
            null
        }

        val randomTypes = if (challengeSettings.txRandomType.observed && !challengeSettings.txRandomType.outOfDomain) {
            challengeSettings.txRandomType.observedFlag
        } else {
            null
        }

        val randomEffectiveness = if (challengeSettings.txRandomTypeEffectiveness.observed && !challengeSettings.txRandomTypeEffectiveness.outOfDomain) {
            challengeSettings.txRandomTypeEffectiveness.observedFlag
        } else {
            null
        }

        return CalcHnsRuntimeRules(
            optionStyle = optionStyle,
            fairyTypesEnabled = fairy,
            randomTypesEnabled = randomTypes,
            randomTypeEffectivenessEnabled = randomEffectiveness,
            randomAbilitiesEnabled = observedFlag(challengeSettings.txRandomAbilities),
            randomMovesEnabled = observedFlag(challengeSettings.txRandomMoves),
            noEvsEnabled = observedFlag(challengeSettings.txChallengesNoEvs),
            baseStatEqualizerMode = observedRaw(challengeSettings.txChallengesBaseStatEqualizer),
            mirrorEnabled = observedFlag(challengeSettings.txChallengesMirror),
            mirrorThiefEnabled = observedFlag(challengeSettings.txChallengesMirrorThief),
            trainerScalingIvsMode = observedRaw(challengeSettings.txChallengesTrainerScalingIvs),
            trainerScalingEvsMode = observedRaw(challengeSettings.txChallengesTrainerScalingEvs),
            maxPartyIvsMode = observedRaw(challengeSettings.txChallengesMaxPartyIvs),
            sturdyEnabled = observedFlag(challengeSettings.txModeSturdy),
            levelCapMode = observedRaw(challengeSettings.txChallengesLevelCap),
            expMultiplierMode = observedRaw(challengeSettings.txChallengesExpMultiplier),
            legendaryAbilitiesEnabled = observedFlag(challengeSettings.txModeLegendaryAbilities)
        )
    }

    /** The boolean meaning of a 1-bit field, or null when it was unobserved / out of domain. */
    private fun observedFlag(field: com.dualdex.pokemon.hns.HnsChallengeField): Boolean? =
        if (field.observed && !field.outOfDomain) field.observedFlag else null

    /** The raw value of a multi-bit field, or null when it was unobserved / out of domain. */
    private fun observedRaw(field: com.dualdex.pokemon.hns.HnsChallengeField): Int? =
        if (field.observed && !field.outOfDomain) field.raw else null

    private fun reconcileParticipantAbility(
        participant: CalcPokemonInput,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        liveReadHint: Boolean,
        isExactHns: Boolean,
        isExactVerified: Boolean
    ): CalcPokemonInput {
        val isLive = participant.origin == CalcInputOrigin.LIVE_READ || liveReadHint
        if (!isExactHns || !isLive) {
            return participant
        }

        val state = observation?.state

        // Central boundary slot provenance binding:
        // A live-read participant under exact H&S must carry partySlot, and it must match the observed battler's partySlot.
        val isSlotMatched = participant.partySlot != null &&
            state?.partySlot != null &&
            state.partySlot == participant.partySlot

        // Direct range check on the engine's EFFECTIVE ability (raw id, or ABILITY_NONE when the
        // observed volatiles.gastroAcid suppresses it) against the pinned ability domain.
        val effectiveAbilityId = state?.effectiveAbilityId
        val isDomainValid = state != null &&
            !state.abilityOutOfDomain &&
            effectiveAbilityId != null &&
            effectiveAbilityId in 0..com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds.ABILITY_ID_MAX

        val isAuthoritativeValid = isExactVerified &&
            observation != null &&
            state != null &&
            state.status == com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED &&
            isDomainValid &&
            isSlotMatched

        if (state == null || !isAuthoritativeValid) {
            // Authoritative observation is missing, unreadable, invalid, or belongs to a different party slot.
            // A live-read participant cannot claim an ability without an authoritative runtime observation for its slot.
            val newUnknowns = if (participant.unknownFields.contains(CalcInputField.ABILITY)) {
                participant.unknownFields
            } else {
                participant.unknownFields + CalcInputField.ABILITY
            }
            return participant.copy(ability = null, abilityId = null, unknownFields = newUnknowns)
        }

        // Name the engine's effective runtime ID from the pinned catalogue. This field may
        // legitimately differ from the species/party declaration after Trace, Receiver, Power
        // of Alchemy, Wandering Spirit, or another ability replacement. Gastro Acid is already
        // folded into effectiveAbilityId as ABILITY_NONE; a missing/out-of-domain ID still fails.
        val authoritativeName =
            com.dualdex.pokemon.hns.HnsAbilityRegistry.canonicalTitleCaseName(effectiveAbilityId)

        if (authoritativeName == null) {
            val newUnknowns = if (participant.unknownFields.contains(CalcInputField.ABILITY)) {
                participant.unknownFields
            } else {
                participant.unknownFields + CalcInputField.ABILITY
            }
            return participant.copy(ability = null, abilityId = null, unknownFields = newUnknowns)
        }

        // Anti-spoofing: authoritative runtime observation wins over any caller-supplied value.
        // The published ID and display name both come from the engine's EFFECTIVE ability, so a
        // replacement or Gastro Acid suppression cannot fall back to a species default.
        val newUnknowns = participant.unknownFields - CalcInputField.ABILITY
        return participant.copy(
            ability = authoritativeName,
            abilityId = effectiveAbilityId,
            unknownFields = newUnknowns
        )
    }

    private fun reconcileLiveBattlerAbilities(
        request: DamageCalculationRequest,
        liveReadHint: Boolean,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactHns: Boolean,
        isExactVerified: Boolean
    ): DamageCalculationRequest {
        if (!isExactHns) return request
        val reconciledAttacker = reconcileParticipantAbility(
            participant = request.attacker,
            observation = playerBattlerState,
            liveReadHint = liveReadHint,
            isExactHns = isExactHns,
            isExactVerified = isExactVerified
        )
        val reconciledDefender = reconcileParticipantAbility(
            participant = request.defender,
            observation = enemyBattlerState,
            liveReadHint = liveReadHint,
            isExactHns = isExactHns,
            isExactVerified = isExactVerified
        )
        return request.copy(
            attacker = reconciledAttacker,
            defender = reconciledDefender
        )
    }

    /**
     * Reconciles one live H&S participant's held item against the authoritative observation.
     *
     * This is the anti-spoofing / stale-state boundary:
     * - an active-battle participant whose observed party slot matches its own [CalcPokemonInput.partySlot]
     *   takes the ENGINE'S CURRENT item (`gBattleMons[battler].item`), overriding anything the caller
     *   supplied — including a stale nonzero party item while the engine reports ITEM_NONE;
     * - a matching slot whose item read is unreadable/out of domain becomes explicitly unknown, and
     *   never falls back to the party item;
     * - a participant whose observed active slot is a different slot is on the bench and keeps its
     *   exact parsed party item — but only where a bench is meaningful ([allowBench]); an opponent
     *   whose observation names a different slot has no authoritative identity and fails closed;
     * - an active battle in which no single authoritative battler can be established (faint window,
     *   doubles ambiguity, unverified read) becomes unknown, never a party fallback.
     *
     * [activeBattle] is a HINT, not the authority: [reconcileLiveBattlerItems] treats any supplied
     * runtime observation as evidence that a battle is active, so this function is never called with
     * `activeBattle = false` while an authoritative battler exists. The party-storage branch is
     * therefore reachable only when no battle evidence is present at all.
     */
    private fun reconcileParticipantItem(
        participant: CalcPokemonInput,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        liveReadHint: Boolean,
        isExactHns: Boolean,
        isExactVerified: Boolean,
        activeBattle: Boolean,
        allowBench: Boolean
    ): CalcPokemonInput {
        val isLive = participant.origin == CalcInputOrigin.LIVE_READ || liveReadHint
        if (!isExactHns || !isLive) return participant

        if (!activeBattle) {
            // Out of battle: there is no current battle item. The parsed party structure is the
            // authoritative stored item, so it keeps party provenance and is not a battle claim.
            if (participant.itemId == null) {
                return participant.copy(
                    itemProvenance = CalcItemProvenance.UNKNOWN,
                    unknownFields = participant.unknownFields + CalcInputField.ITEM
                )
            }
            return participant.copy(
                itemProvenance = CalcItemProvenance.PARTY_STORAGE,
                itemOutOfDomain = false,
                unknownFields = participant.unknownFields - CalcInputField.ITEM
            )
        }

        val state = observation?.state
        val isSlotMatched = participant.partySlot != null &&
            state?.partySlot != null &&
            state.partySlot == participant.partySlot
        val itemDomainValid = state != null && !state.itemOutOfDomain &&
            state.itemId != null && state.itemId in 0..com.dualdex.pokemon.hns.Hns205ItemCatalogue.ITEM_ID_MAX
        val isAuthoritativeValid = isExactVerified &&
            observation != null &&
            state != null &&
            state.status == com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED &&
            isSlotMatched

        if (isAuthoritativeValid) {
            if (!itemDomainValid) {
                return participant.copy(
                    item = null,
                    itemId = null,
                    itemProvenance = CalcItemProvenance.UNKNOWN,
                    itemOutOfDomain = true,
                    unknownFields = participant.unknownFields + CalcInputField.ITEM
                )
            }
            val itemId = state!!.itemId!!
            return participant.copy(
                item = com.dualdex.pokemon.hns.Hns205ItemCatalogue.get(itemId)?.sourceName,
                itemId = itemId,
                itemProvenance = CalcItemProvenance.BATTLE_EFFECTIVE,
                itemOutOfDomain = false,
                unknownFields = participant.unknownFields - CalcInputField.ITEM
            )
        }

        // The observation names a different, authoritatively-known active slot: this participant is
        // on the bench, so the exact parsed party item is the right authority.
        val observedDifferentSlot = state != null &&
            state.status == com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED &&
            state.partySlot != null &&
            participant.partySlot != null &&
            state.partySlot != participant.partySlot
        if (observedDifferentSlot && allowBench) {
            return participant.copy(
                itemProvenance = CalcItemProvenance.PARTY_STORAGE,
                unknownFields = participant.unknownFields - CalcInputField.ITEM
            )
        }

        // No single authoritative active battler: the current item is unreadable. Never resurrect
        // a stale party item here.
        return participant.copy(
            item = null,
            itemId = null,
            itemProvenance = CalcItemProvenance.UNKNOWN,
            itemOutOfDomain = false,
            unknownFields = participant.unknownFields + CalcInputField.ITEM
        )
    }

    private fun reconcileLiveBattlerItems(
        request: DamageCalculationRequest,
        liveReadHint: Boolean,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactHns: Boolean,
        isExactVerified: Boolean,
        activeBattle: Boolean
    ): DamageCalculationRequest {
        if (!isExactHns) return request
        // Battle context is authoritative runtime provenance, not a caller declaration. A supplied
        // runtime observation is itself evidence that a battle is active, so a LIVE_READ caller
        // cannot pass `activeBattle = false` while handing over a current battler and thereby
        // downgrade to the party-stored item. When no observation exists the flag is the only
        // signal, and `false` then legitimately means the out-of-battle party-storage case.
        val battleContext = activeBattle || playerBattlerState != null || enemyBattlerState != null
        val reconciledAttacker = reconcileParticipantItem(
            participant = request.attacker,
            observation = playerBattlerState,
            liveReadHint = liveReadHint,
            isExactHns = isExactHns,
            isExactVerified = isExactVerified,
            activeBattle = battleContext,
            allowBench = true
        )
        val reconciledDefender = reconcileParticipantItem(
            participant = request.defender,
            observation = enemyBattlerState,
            liveReadHint = liveReadHint,
            isExactHns = isExactHns,
            isExactVerified = isExactVerified,
            activeBattle = battleContext,
            allowBench = false
        )
        return request.copy(
            attacker = reconciledAttacker,
            defender = reconciledDefender
        )
    }

    /**
     * Reconciles a live H&S participant's current HP and status against the authoritative live
     * `gBattleMons[battler].hp` / `.status1` words.
     *
     * Both are live battle state, not stored party snapshots: HP changes every turn and a battler
     * can be poisoned, burned or asleep while the party structure still reads healthy (or vice
     * versa). A caller-crafted `curHP` is rebound whenever the engine HP was read so a favorable
     * crafted value can never satisfy a pinch-ability threshold. A neutral live `status1` clears a
     * stale party status to null. Nonzero words remain raw authority for the narrow Guts physical
     * path and the six status-double defender predicates; policy refuses unsupported active
     * status contexts instead of converting them from display text.
     */
    private fun reconcileLiveBattlerHpStatus(
        request: DamageCalculationRequest,
        liveReadHint: Boolean,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactHns: Boolean,
        isExactVerified: Boolean,
        activeBattle: Boolean
    ): DamageCalculationRequest {
        if (!isExactHns) return request
        val battleContext = activeBattle || playerBattlerState != null || enemyBattlerState != null
        if (!battleContext) return request

        fun fix(
            participant: CalcPokemonInput,
            observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?
        ): CalcPokemonInput {
            val isLive = participant.origin == CalcInputOrigin.LIVE_READ || liveReadHint
            if (!isLive || !isExactVerified) return participant
            val state = observation?.state ?: return participant
            if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return participant
            if (participant.partySlot == null || state.partySlot == null ||
                state.partySlot != participant.partySlot
            ) {
                return participant
            }
            // Current HP is live battle state, not the stored party snapshot: rebind it from the
            // engine whenever it was read (a caller-crafted curHP must never survive).
            val withHp = if (state.hpObserved && state.hp >= 0) {
                participant.copy(curHP = state.hp)
            } else {
                participant
            }
            // The live status word is the authority for "has a status"; a neutral live word
            // clears a stale party status. A nonzero word stays raw for Guts and status-double
            // predicates; it is never guessed from the party/display string.
            return if (state.statusObserved && state.status1 == 0) {
                withHp.copy(status = null)
            } else {
                withHp
            }
        }

        return request.copy(
            attacker = fix(request.attacker, playerBattlerState),
            defender = fix(request.defender, enemyBattlerState)
        )
    }

    /**
     * Binds the authoritative live H&S battle state for [request], or null when this is not an
     * active battle.
     *
     * Battle context is authoritative evidence, not a caller declaration: an explicit
     * [activeBattle] hint, or any supplied runtime observation (which is itself evidence a battle
     * is active). Out of battle there is no mutable battle state, so the live-state gate does not
     * apply and null is correct.
     *
     * Every mutable operand is bound from the exact-trusted, slot-matched, OBSERVED runtime
     * observation: effective types, raw battle stat words, stat stages, badge state, HP/status,
     * the dynamic-move-type causes, the transient and persistent volatiles, the gimmick state,
     * the runtime move target count, and (review round 5) the battle format (`gBattlersCount`
     * agreed by both battle-level observations). An operand the reader did not carry stays
     * unobserved and the policy fails closed.
     */
    private fun bindHnsLiveBattleState(
        request: DamageCalculationRequest,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        activeBattle: Boolean,
        isExactVerified: Boolean,
        attackerRecord: CalcIvRecord?,
        defenderRecord: CalcIvRecord?
    ): CalcHnsLiveBattleState? {
        val battleContext = activeBattle || playerBattlerState != null || enemyBattlerState != null
        if (!battleContext) return null
        val attackerRaw = authoritativeObservedRawStats(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderRaw = authoritativeObservedRawStats(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerStages = authoritativeObservedStatStages(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderStages = authoritativeObservedStatStages(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerBadges = authoritativeObservedBadgeBoosts(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderBadges = authoritativeObservedBadgeBoosts(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerHpPair = authoritativeObservedHp(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderHpPair = authoritativeObservedHp(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderSpeciesId = authoritativeObservedSpecies(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerSpeciesId = authoritativeObservedSpecies(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerStatus1 = authoritativeObservedStatus1(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderStatus1 = authoritativeObservedStatus1(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val fieldStatuses = authoritativeObservedFieldStatuses(
            playerBattlerState = playerBattlerState,
            enemyBattlerState = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val weather = authoritativeObservedWeather(
            playerBattlerState = playerBattlerState,
            enemyBattlerState = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderSideStatuses = authoritativeObservedDefenderSideStatuses(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerElectrified = authoritativeObservedElectrified(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderGlaiveRush = authoritativeObservedGlaiveRush(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerChargeTimer = authoritativeObservedChargeTimer(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderTarShot = authoritativeObservedTarShot(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerPersistentVolatiles = authoritativeObservedPersistentVolatiles(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderPersistentVolatiles = authoritativeObservedPersistentVolatiles(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerGimmick = authoritativeObservedGimmick(
            participantPartySlot = request.attacker.partySlot,
            observation = playerBattlerState,
            isExactVerified = isExactVerified
        )
        val defenderGimmick = authoritativeObservedGimmick(
            participantPartySlot = request.defender.partySlot,
            observation = enemyBattlerState,
            isExactVerified = isExactVerified
        )
        val attackerRuntime = authoritativeObservedRuntimeState(
            request.attacker.partySlot, playerBattlerState, isExactVerified
        )
        val defenderRuntime = authoritativeObservedRuntimeState(
            request.defender.partySlot, enemyBattlerState, isExactVerified
        )
        val attackerGender = com.dualdex.pokemon.hns.HnsGenderAuthority.resolve(
            attackerSpeciesId,
            attackerRuntime?.takeIf { it.personalityObserved }?.personality,
            attackerSpeciesId?.let(com.dualdex.pokemon.hns.HeartAndSoul205DataPack::getSpecies)?.genderRatio
        )
        val defenderGender = com.dualdex.pokemon.hns.HnsGenderAuthority.resolve(
            defenderSpeciesId,
            defenderRuntime?.takeIf { it.personalityObserved }?.personality,
            defenderSpeciesId?.let(com.dualdex.pokemon.hns.HeartAndSoul205DataPack::getSpecies)?.genderRatio
        )
        val switchInEventsSettled = authoritativeSwitchInEventsSettled(
            playerBattlerState, enemyBattlerState, isExactVerified
        )
        val doublesAuthority = HnsDoublesAuthority.bind(
            request, attackerRuntime, defenderRuntime, isExactVerified, switchInEventsSettled
        )
        return CalcHnsLiveBattleState(
            doubles = doublesAuthority.first,
            doublesFailure = doublesAuthority.second,
            attackerTypes = authoritativeObservedTypes(
                participantPartySlot = request.attacker.partySlot,
                observation = playerBattlerState,
                isExactVerified = isExactVerified
            ),
            defenderTypes = authoritativeObservedTypes(
                participantPartySlot = request.defender.partySlot,
                observation = enemyBattlerState,
                isExactVerified = isExactVerified
            ),
            attackerBattleStatWordsObserved = attackerRaw != null,
            defenderBattleStatWordsObserved = defenderRaw != null,
            // Dynamic move type (Ion Deluge / Electrify via SetTypeBeforeUsingMove). The C4d
            // audit proved these are the only remaining relevant causes for the ordinary
            // EFFECT_HIT subset; both are now observed. The boolean is true only when BOTH the
            // battle-global field word and the attacker volatile were read; the actual observed
            // values are preserved on the state, so the policy can refuse an active retype.
            dynamicMoveTypeObserved = fieldStatuses != null && attackerElectrified != null,
            // Transient damage state. Glaive Rush (`GetGlaiveRushModifier`) doubles any incoming
            // move; Charge's non-zero `chargeTimer` doubles an Electric move and Tar Shot doubles
            // a Fire move (`src/battle_util.c`). Minimize and the semi-invulnerable states are
            // handled separately for the frozen Earthquake family; other move flags remain excluded
            // by tools/hns-move-mechanics STATE_DEPENDENT_FLAGS. Semi state has its own bound operand.
            // The boolean is true only when all three damage-relevant volatiles were read from the
            // same window; a positive value is refused precisely by the policy.
            transientStateObserved = defenderGlaiveRush != null &&
                attackerChargeTimer != null && defenderTarShot != null,
            attackerRawStats = attackerRaw,
            defenderRawStats = defenderRaw,
            attackerStatStages = attackerStages,
            defenderStatStages = defenderStages,
            attackerBadgeBoosts = attackerBadges,
            defenderBadgeBoosts = defenderBadges,
            // `GetMoveTargetCount(ctx)` computed from authoritative gAbsentBattlerFlags,
            // gBattlersCount, and the move's static target class. Only available when both
            // observations are present and the battler indices can be resolved.
            moveTargetCount = authoritativeMoveTargetCount(
                request = request,
                playerBattlerState = playerBattlerState,
                enemyBattlerState = enemyBattlerState,
                isExactVerified = isExactVerified
            ),
            // The live battle format is boundary-owned exactly like the other operands: the
            // caller/UI `field.gameType` is never the authority. Only the agreed, readable
            // `gBattlersCount` from both battle-level observations is published; an unread or
            // disagreeing word is null and the policy refuses the whole live calculation.
            observedBattlersCount = authoritativeObservedBattlersCount(
                playerBattlerState = playerBattlerState,
                enemyBattlerState = enemyBattlerState,
                isExactVerified = isExactVerified
            ),
            // The same two boundary-owned observations must agree on the generated H&S event
            // phase before Group B or Doubles can treat a live writer's output as settled.
            switchInEventsSettled = switchInEventsSettled,
            fieldStatuses = fieldStatuses,
            attackerTerrainApplicability = authoritativeTerrainApplicability(
                participantPartySlot = request.attacker.partySlot,
                observation = playerBattlerState,
                opposingObservation = enemyBattlerState,
                fieldStatuses = fieldStatuses,
                battlerIsDefender = false,
                isExactVerified = isExactVerified
            ),
            defenderTerrainApplicability = authoritativeTerrainApplicability(
                participantPartySlot = request.defender.partySlot,
                observation = enemyBattlerState,
                opposingObservation = playerBattlerState,
                fieldStatuses = fieldStatuses,
                battlerIsDefender = true,
                isExactVerified = isExactVerified
            ),
            attackerElectrified = attackerElectrified,
            defenderGlaiveRush = defenderGlaiveRush,
            defenderSemiInvulnerableState = defenderRuntime?.takeIf { it.volatilesObserved &&
                it.volatileSemiInvulnerable in 0 until com.dualdex.pokemon.hns.HnsGroupDLayout.SEMI_INVULNERABLE_COUNT }?.volatileSemiInvulnerable,
            defenderMinimize = defenderRuntime?.takeIf { it.volatilesObserved }?.volatileMinimize,
            attackerAutotomizeCount = attackerRuntime?.takeIf { it.autotomizeCountObserved }?.volatileAutotomizeCount,
            defenderAutotomizeCount = defenderRuntime?.takeIf { it.autotomizeCountObserved }?.volatileAutotomizeCount,
            attackerSemiInvulnerableState = attackerRuntime?.takeIf { it.volatilesObserved &&
                it.volatileSemiInvulnerable in 0 until com.dualdex.pokemon.hns.HnsGroupDLayout.SEMI_INVULNERABLE_COUNT }?.volatileSemiInvulnerable,
            attackerMultipleTurns = attackerRuntime?.multipleTurns,
            attackerHealBlock = attackerRuntime?.takeIf { it.healBlockObserved }?.volatileHealBlock,
            attackerChargeTimer = attackerChargeTimer,
            defenderTarShot = defenderTarShot,
            attackerPersistentVolatiles = attackerPersistentVolatiles,
            defenderPersistentVolatiles = defenderPersistentVolatiles,
            attackerGimmick = attackerGimmick,
            defenderGimmick = defenderGimmick,
            attackerHp = attackerHpPair?.first,
            attackerMaxHp = attackerHpPair?.second,
            defenderHp = defenderHpPair?.first,
            defenderMaxHp = defenderHpPair?.second,
            defenderSpeciesId = defenderSpeciesId,
            attackerSpeciesId = attackerSpeciesId,
            attackerStatus1 = attackerStatus1,
            defenderStatus1 = defenderStatus1,
            attackerPersonality = attackerRuntime?.takeIf { it.personalityObserved }?.personality,
            defenderPersonality = defenderRuntime?.takeIf { it.personalityObserved }?.personality,
            attackerGender = attackerGender,
            defenderGender = defenderGender,
            attackerSideStatuses = authoritativeObservedDefenderSideStatuses(request.attacker.partySlot, playerBattlerState, isExactVerified),
            defenderSlowStartTimer = defenderRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileSlowStartTimer,
            defenderChosenMove = defenderRuntime?.chosenMove.takeIf { defenderRuntime?.contactReactionStateObserved == true },
            defenderProtectedMethod = defenderRuntime?.protectedMethod.takeIf { defenderRuntime?.contactReactionStateObserved == true },
            attackerRolloutState = attackerRuntime?.let { state ->
                val timer = state.rolloutTimer
                val curl = state.defenseCurl
                val multiple = state.multipleTurns
                val recharge = state.rechargeTimer
                val locked = state.lockedMove
                if (timer == null || curl == null || multiple == null || locked == null || recharge == null) null
                else HnsRolloutAuthority.Operands(timer, curl, multiple, locked, recharge)
            },
            attackerSlowStartTimer = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileSlowStartTimer,
            attackerFlashFireBoosted = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileFlashFireBoosted,
            attackerTransformed = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileTransformed,
            defenderTransformed = defenderRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileTransformed,
            attackerEmbargo = attackerRuntime?.takeIf { it.itemVolatilesObserved }?.volatileEmbargo,
            defenderEmbargo = defenderRuntime?.takeIf { it.itemVolatilesObserved }?.volatileEmbargo,
            attackerMetronomeItemCounter = attackerRuntime?.takeIf { it.itemVolatilesObserved }?.volatileMetronomeItemCounter,
            defenderMetronomeItemCounter = defenderRuntime?.takeIf { it.itemVolatilesObserved }?.volatileMetronomeItemCounter,
            attackerTransformedMonSpecies = attackerRuntime?.takeIf { it.itemVolatilesObserved }?.volatileTransformedMonSpecies,
            defenderTransformedMonSpecies = defenderRuntime?.takeIf { it.itemVolatilesObserved }?.volatileTransformedMonSpecies,
            attackerBoosterEnergyActivated = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileBoosterEnergyActivated,
            defenderBoosterEnergyActivated = defenderRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileBoosterEnergyActivated,
            attackerParadoxBoostedStat = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileParadoxBoostedStat,
            defenderParadoxBoostedStat = defenderRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileParadoxBoostedStat,
            attackerVesselOfRuin = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileVesselOfRuin,
            defenderVesselOfRuin = defenderRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileVesselOfRuin,
            attackerSwordOfRuin = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileSwordOfRuin,
            defenderSwordOfRuin = defenderRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileSwordOfRuin,
            attackerTabletsOfRuin = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileTabletsOfRuin,
            defenderTabletsOfRuin = defenderRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileTabletsOfRuin,
            attackerBeadsOfRuin = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileBeadsOfRuin,
            defenderBeadsOfRuin = defenderRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileBeadsOfRuin,
            defenderIsFirstTurn = defenderRuntime?.takeIf { it.firstTurnObserved }?.isFirstTurn,
            attackerFriendship = attackerRuntime?.friendship,
            attackerIvs = observedRecord(attackerRecord, attackerRuntime)?.ivs,
            defenderRecordMoves = observedRecord(defenderRecord, defenderRuntime)?.moves,
            attackerSelectedMovePp = attackerRuntime?.let { HnsPostBetaMoveAuthority.selectedMovePp(it, request.move.name) },
            attackerStockpileCounter = attackerRuntime?.stockpileCounter,
            attackerFuryCutterCounter = attackerRuntime?.furyCutterCounter,
            attackerTimesGotHit = attackerRuntime?.timesGotHit,
            attackerStompingTantrumTimer = attackerRuntime?.stompingTantrumTimer,
            attackerRetaliateTimer = attackerRuntime?.retaliateTimer,
            echoedVoiceCounter = attackerRuntime?.echoedVoiceCounter
                ?.takeIf { it == defenderRuntime?.echoedVoiceCounter }, // battle-global: a disagreement is a torn read
            attackerSureHitOnDefender = attackerRuntime?.battlerWithSureHit?.let { target ->
                defenderRuntime?.battlerIndex?.let { target == it + 1 }
            },
            attackerUsedMicleBerry = attackerRuntime?.usedMicleBerry,
            attackerSupremeOverlordCounter = attackerRuntime?.takeIf { it.supremeOverlordCounterObserved }?.supremeOverlordCounter,
            attackerNeutralizingGas = attackerRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileNeutralizingGas,
            defenderNeutralizingGas = defenderRuntime?.takeIf { it.groupDVolatilesObserved }?.volatileNeutralizingGas,
            attackerSelectedGimmick = attackerRuntime?.takeIf { it.selectedGimmickObserved }?.selectedGimmick,
            defenderSelectedGimmick = defenderRuntime?.takeIf { it.selectedGimmickObserved }?.selectedGimmick,
            attackerAteBerry = attackerRuntime?.ateBerry,
            attackerAnalyticTurnOrder = attackerRuntime?.takeIf { it.analyticTurnOrderObserved && it.analyticCurrentMove ==
                com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id }
                ?.analyticTurnOrder?.let { if (it == 1) HnsAnalyticTurnOrder.LAST_TO_MOVE else HnsAnalyticTurnOrder.NOT_LAST_TO_MOVE }
                ?: HnsAnalyticTurnOrder.UNKNOWN,
            weatherObserved = weather != null,
            weatherWord = weather ?: 0,
            defenderScreensObserved = defenderSideStatuses != null,
            defenderSideStatuses = defenderSideStatuses ?: 0
        )
    }

    /**
     * Rebinds `field.weather` and `field.defenderSide` from the boundary-owned live observation.
     *
     * In an active exact-H&S battle the field conditions are live state, not user input: a
     * caller-supplied "clear weather / no screens" (or any other value) must not stand in for a
     * word the reader did not deliver. Only the engine's **ordinary** Rain / Sun bits map to the
     * engine's exact weather names; the primal Rain/Sun bits (Primordial Sea / Desolate Land)
     * are deliberately left unmapped so the policy refuses them, and an unobserved word clears
     * the field and refuses via [CalcHnsLiveBattleState.weatherObserved] /
     * [CalcHnsLiveBattleState.defenderScreensObserved]. A word carrying an unmodelled bit
     * (Sand/Hail/Snow/Fog/Strong Winds, the primal weathers, or Aurora Veil and other side
     * statuses) is preserved on the live state so the policy refuses it precisely.
     */
    private fun reconcileLiveFieldConditions(
        request: DamageCalculationRequest,
        live: CalcHnsLiveBattleState?
    ): DamageCalculationRequest {
        if (live == null) return request
        val ids = com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds
        val weatherSuppressed =
            ((com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id !in
                com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitExplosionMoveIds &&
                live.attackerHp?.let { it > 0 } == true && request.attacker.abilityId in setOf(13, 76)) ||
                (live.defenderHp?.let { it > 0 } == true && request.defender.abilityId in setOf(13, 76)))
        val weatherName = when {
            !live.weatherObserved || live.weatherWord == 0 || weatherSuppressed -> null
            live.weatherWord and ids.B_WEATHER_RAIN_NORMAL != 0 -> "Rain"
            live.weatherWord and ids.B_WEATHER_SUN_NORMAL != 0 -> "Sun"
            else -> null
        }
        val defenderSide = if (live.defenderScreensObserved &&
            live.defenderSideStatuses and
            ids.SIDE_STATUS_MODELLED != 0
        ) {
            SideConditions(
                isReflect = live.defenderSideStatuses and ids.SIDE_STATUS_REFLECT != 0,
                isLightScreen = live.defenderSideStatuses and ids.SIDE_STATUS_LIGHTSCREEN != 0
            )
        } else {
            null
        }
        return request.copy(
            field = request.field.copy(weather = weatherName, defenderSide = defenderSide)
        )
    }

    private fun authoritativeObservedRawStats(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): CalcRawStats? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (participantPartySlot == null || state.partySlot == null ||
            state.partySlot != participantPartySlot
        ) {
            return null
        }
        if (!state.statsObserved) return null
        val rawAttack = state.rawAttack ?: return null
        val rawDefense = state.rawDefense ?: return null
        val rawSpeed = state.rawSpeed ?: return null
        val rawSpAttack = state.rawSpAttack ?: return null
        val rawSpDefense = state.rawSpDefense ?: return null
        if (rawAttack <= 0 || rawDefense <= 0 || rawSpeed <= 0 ||
            rawSpAttack <= 0 || rawSpDefense <= 0
        ) {
            return null
        }
        return CalcRawStats(
            attack = rawAttack,
            defense = rawDefense,
            speed = rawSpeed,
            spAttack = rawSpAttack,
            spDefense = rawSpDefense
        )
    }

    private fun authoritativeObservedStatStages(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): List<Int>? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (participantPartySlot == null || state.partySlot == null ||
            state.partySlot != participantPartySlot
        ) {
            return null
        }
        if (!state.stagesObserved) return null
        if (state.statStages.size != 8) return null
        if (state.statStages.any { it !in -6..6 }) return null
        return state.statStages
    }

    private fun authoritativeObservedBadgeBoosts(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): CalcBadgeBoosts? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (participantPartySlot == null || state.partySlot == null ||
            state.partySlot != participantPartySlot
        ) {
            return null
        }
        // Pinned ShouldGetStatBadgeBoost excludes the opponent side by live battler ID.
        // This proof uses the exact slot-matched observation, never the caller/UI side.
        if (state.battlerIndex?.let { it in 0..3 && it and 1 != 0 } == true) return CalcBadgeBoosts()
        if (!state.badgesObserved) return null
        return CalcBadgeBoosts(
            atk = state.badgeBoostAtk,
            def = state.badgeBoostDef,
            spe = state.badgeBoostSpe,
            spa = state.badgeBoostSpa,
            spd = state.badgeBoostSpd
        )
    }

    /**
     * The engine's current effective types for one authoritative active battler, or null when they
     * were not observed.
     *
     * The empty-slot sentinel (`TYPE_NONE`) is dropped, never named "Normal"; an out-of-domain
     * value, a non-OBSERVED status, a failed exact-trust check, or a party-slot mismatch yields
     * null (unobserved) rather than a static fallback or a coerced type. H&S's ordinary third-slot
     * `TYPE_MYSTERY` sentinel is normalized away; any genuine third type is preserved so the
     * policy can reject it instead of truncating it.
     */
    private fun authoritativeObservedTypes(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): List<String>? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (participantPartySlot == null || state.partySlot == null ||
            state.partySlot != participantPartySlot
        ) {
            return null
        }
        if (state.typesOutOfDomain) return null
        return normalizeHnsBattlerTypes(state.types)
    }

    /**
     * The battle-global `gBattlersCount` topology, or null unless BOTH authoritative battle-level
     * observations actually read it and agree.
     *
     * `2` is Singles and `4` is Doubles. The count is battle-level state carried with each
     * observation, never inferred from `field.gameType` (that inference is exactly what the C4c
     * authority rule forbids). A readability bit that is clear means the read never happened, and
     * a single-word disagreement is a torn read: both fail closed to null rather than picking a
     * side. An observed value other than 2/4 is returned as-is for the policy to refuse.
     */
    private fun authoritativeObservedBattlersCount(
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Int? {
        if (!isExactVerified) return null
        val player = playerBattlerState?.state ?: return null
        val enemy = enemyBattlerState?.state ?: return null
        if (player.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (enemy.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!player.battlersCountReadable || !enemy.battlersCountReadable) return null
        if (player.battlersCount != enemy.battlersCount) return null
        return player.battlersCount
    }

    /**
     * The settled switch-in/event-script phase, or null unless both exact runtime observations
     * read the phase and agree. Native requires the completed event counter, clear active switchIn
     * flags, and H&S's stable action-selection callback; the callback gate covers replacement work
     * before switchineffects resets the event fields. A readable false must not authorize Group B
     * writer proofs or any derived Doubles operands.
     */
    private fun authoritativeSwitchInEventsSettled(
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Boolean? {
        if (!isExactVerified) return null
        val player = playerBattlerState?.state ?: return null
        val enemy = enemyBattlerState?.state ?: return null
        if (player.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED ||
            enemy.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED
        ) return null
        if (!player.switchInPhaseObserved || !enemy.switchInPhaseObserved) return null
        if (player.switchInEventsSettled != enemy.switchInEventsSettled) return null
        return player.switchInEventsSettled
    }

    /**
     * Compute the authoritative runtime target count for an H&S Doubles spread move,
     * equivalent to `GetMoveTargetCount(ctx)` from the pinned source.
     *
     * Every operand is bound to an OBSERVED runtime value; nothing is inferred from
     * the request shape:
     *
     * - exact trust is required;
     * - the request field must be a Doubles battle (static context only — the
     *   observed battler count is never substituted for it or vice versa);
     * - BOTH battle-level observations (player side and enemy side) must be present
     *   with the authoritative battle-level state readable:
     *     * `absentFlagsReadable` on both — a flags value of 0 is only authoritative
     *       when the read actually ran;
     *     * `battlersCountReadable` on both — the observed gBattlersCount is battle
     *       state carried with the observation, never topology inferred from
     *       `field.gameType` (that inference is exactly what the C4c authority rule
     *       forbids);
     *     * the two observations must AGREE on both `absentBattlerFlags` and
     *       `battlersCount` — a single-word disagreement is a torn read and fails
     *       closed;
     *     * the agreed observed count must be exactly 4 (the OBSERVED Doubles value).
     *       A count of 2 means the live battle is not a four-battler doubles battle,
     *       so no spread count can be computed from it — fail closed rather than
     *       trusting the request's game type label.
     *
     * The move's static target class is consumed as the internal
     * [com.dualdex.pokemon.hns.Hns205MoveEffects.SpreadTargetClass] values (exact pinned
     * `enum MoveTarget` numbers): BOTH=6 and FOES_AND_ALLY=11 compute the spread
     * count from the observed absent flags; OPPONENTS_FIELD=13 is always 1. Every
     * SELECTED/DEPENDS/RANDOM/OPPONENT use observed defender HP and presence; USER uses
     * attacker HP and presence. Unknown classes remain unknown. Random selected-target
     * identity is refused separately even when its source target count can be established.
     *
     * For the supported ordinary EFFECT_HIT subset, the target class is purely static:
     * `GetBattlerMoveTargetType` only adds dynamic overrides for EFFECT_CURSE, terrain,
     * and Tera Starstorm -- none of which apply to EFFECT_HIT.
     */
    private fun authoritativeMoveTargetCount(
        request: DamageCalculationRequest,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Int? {
        if (!isExactVerified) return null
        if (!request.field.gameType.equals(CalcGameTypes.DOUBLES, ignoreCase = true)) {
            // Singles: no spread reduction possible, count is irrelevant.
            return null
        }

        val playerState = playerBattlerState?.state ?: return null
        val enemyState = enemyBattlerState?.state ?: return null
        if (playerState.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (enemyState.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null

        val attackerBattler = playerState.battlerIndex ?: return null
        val defenderBattler = enemyState.battlerIndex ?: return null

        /* P1 (round 1 + round 2): absent_flags is only authoritative when the native
         * reader actually read the field (absentFlagsReadable); 0 otherwise means
         * 'unreadable', not 'none absent'. Both battle-level observations must agree. */
        if (!playerState.absentFlagsReadable) return null
        if (!enemyState.absentFlagsReadable) return null
        if (playerState.absentBattlerFlags != enemyState.absentBattlerFlags) return null
        val absentFlags = playerState.absentBattlerFlags

        /* P1 (round 2): gBattlersCount is battle-level state carried with each
         * observation, never inferred from field.gameType. Both observations must
         * have READ the count, must agree on it, and the agreed OBSERVED value must
         * be 4 (four-battler doubles). A 2-battler (singles) count or an unreadable
         * count fails closed. Shared with the review-round-5 format gate so the two
         * consumers cannot disagree about the observed topology. */
        val battlersCount = authoritativeObservedBattlersCount(
            playerBattlerState = playerBattlerState,
            enemyBattlerState = enemyBattlerState,
            isExactVerified = isExactVerified
        ) ?: return null
        if (battlersCount != 4) return null

        if (attackerBattler !in 0..3 || defenderBattler !in 0..3 || attackerBattler == defenderBattler ||
            absentFlags !in 0..15 || playerState.partySlot != request.attacker.partySlot ||
            enemyState.partySlot != request.defender.partySlot) return null

        // Get the move's static target class from the pinned source data.
        // For the ordinary EFFECT_HIT subset, the target class is purely static.
        val moveData = com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)
            ?: return null // move not in pinned H&S data
        val moveTargetClass = com.dualdex.pokemon.hns.Hns205MoveEffects.targetClassByMoveId[moveData.id]
            ?: return null // unknown move target class

        // Compute the target count using the same logic as the native
        // pokemon_compute_hns_target_count. The classes are the internal
        // SpreadTargetClass values, carried with the exact pinned `enum MoveTarget`
        // numbers: BOTH=6, FOES_AND_ALLY=11, OPPONENTS_FIELD=13.
        // Unknown/unsupported classes fail closed (null), never a fabricated count.
        val bitFlank = 2
        return when (moveTargetClass) {
            com.dualdex.pokemon.hns.Hns205MoveEffects.SpreadTargetClass.TARGET_BOTH,
            com.dualdex.pokemon.hns.Hns205MoveEffects.SpreadTargetClass.TARGET_FOES_AND_ALLY -> {
                val defPresent = if (absentFlags and (1 shl defenderBattler) == 0) 1 else 0
                val defPartner = defenderBattler xor bitFlank
                val defPartnerPresent = if (defPartner < battlersCount &&
                    absentFlags and (1 shl defPartner) == 0) 1 else 0
                var count = defPresent + defPartnerPresent
                if (moveTargetClass ==
                    com.dualdex.pokemon.hns.Hns205MoveEffects.SpreadTargetClass.TARGET_FOES_AND_ALLY
                ) {
                    val atkPartner = attackerBattler xor bitFlank
                    if (atkPartner < battlersCount &&
                        absentFlags and (1 shl atkPartner) == 0) {
                        count++
                    }
                }
                count
            }
            com.dualdex.pokemon.hns.Hns205MoveEffects.SpreadTargetClass.TARGET_OPPONENTS_FIELD ->
                1 // always 1 (Spikes/Toxic Spikes/Stealth Rock)
            1, 3, 4, 5 -> if (enemyState.hpObserved && enemyState.maxHp > 0 &&
                enemyState.hp in 0..enemyState.maxHp) {
                if (enemyState.hp > 0 && absentFlags and (1 shl defenderBattler) == 0) 1 else 0
            } else null
            7 -> if (playerState.hpObserved && playerState.maxHp > 0 &&
                playerState.hp in 0..playerState.maxHp) {
                if (playerState.hp > 0 && absentFlags and (1 shl attackerBattler) == 0) 1 else 0
            } else null
            else -> null

        }
    }

    /**
     * The battle-global `gFieldStatuses` word, or null unless BOTH authoritative battle-level
     * observations read it and agree.
     *
     * Field statuses are battle-global (the same word for both sides), so disagreement is a torn
     * read and must fail closed rather than pick a side. A read that produced 0 is an observed
     * neutral word, distinct from `null` (never read).
     */
    private fun authoritativeObservedFieldStatuses(
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Int? {
        if (!isExactVerified) return null
        val player = playerBattlerState?.state ?: return null
        val enemy = enemyBattlerState?.state ?: return null
        if (player.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (enemy.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!player.fieldStatusesReadable || !enemy.fieldStatusesReadable) return null
        if (player.fieldStatuses != enemy.fieldStatuses) return null
        return player.fieldStatuses
    }

    /**
     * The battle-global `gBattleWeather` flags word, or null unless BOTH authoritative
     * battle-level observations read it and agree.
     *
     * Weather is battle-global, so a one-sided read is a torn read and must fail closed rather
     * than pick a side. A read that produced 0 is an observed clear weather, distinct from `null`
     * (never read). The boundary maps the word to `field.weather`; the policy refuses an unread
     * word or a bit the ordinary arithmetic does not model.
     */
    private fun authoritativeObservedWeather(
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Int? {
        if (!isExactVerified) return null
        val player = playerBattlerState?.state ?: return null
        val enemy = enemyBattlerState?.state ?: return null
        if (player.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (enemy.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!player.weatherReadable || !enemy.weatherReadable) return null
        if (player.battleWeather != enemy.battleWeather) return null
        return player.battleWeather
    }

    /**
     * The defensive side's `gSideStatuses[side]` word, or null when the slot-matched enemy
     * observation did not read it.
     *
     * The enemy observation is the single authoritative opponent, i.e. the defender in the
     * supported Singles subset, so its own side word is the defender side. Reflect / Light Screen
     * are the only bits the ordinary arithmetic models; the policy refuses any unmodelled bit.
     */
    private fun authoritativeObservedDefenderSideStatuses(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Int? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        if (!state.sideStatusesReadable) return null
        return state.sideStatuses
    }

    /** `gBattleMons[battler].volatiles.electrified`, or null when the slot-matched dev word was not read. */
    private fun authoritativeObservedElectrified(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Boolean? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        if (!state.volatilesObserved) return null
        return state.volatileElectrified
    }

    /** `gBattleMons[battler].volatiles.glaiveRush`, or null when the slot-matched word was not read. */
    private fun authoritativeObservedGlaiveRush(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Boolean? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        if (!state.volatilesObserved) return null
        return state.volatileGlaiveRush
    }

    /**
     * `gBattleMons[battler].volatiles.chargeTimer`, or null when the extended volatile window
     * was not read. `0` is an observed "not charging"; a positive value doubles an Electric move.
     */
    private fun authoritativeObservedChargeTimer(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Int? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        if (!state.transientVolatilesObserved) return null
        return state.volatileChargeTimer.takeIf { it in 0..HnsBattlerRuntimeStateIds.VOLATILE_CHARGE_TIMER_MAX }
    }

    /**
     * `gBattleMons[battler].volatiles.tarShot`, or null when the extended volatile window was not
     * read. True doubles a Fire move against this battler.
     */
    private fun authoritativeObservedTarShot(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Boolean? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        if (!state.transientVolatilesObserved) return null
        return state.volatileTarShot
    }

    /**
     * The slot-matched persistent volatile window, or null when it was not read (review round 4).
     *
     * A non-null value is authoritative for Foresight / Miracle Eye / Ingrain / Smack Down /
     * Telekinesis / Magnet Rise / Gastro Acid / Roost; an observed `false` is a proven neutral,
     * distinct from an unread window.
     */
    private fun authoritativeObservedPersistentVolatiles(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): CalcHnsPersistentVolatiles? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        if (!state.persistentVolatilesObserved) return null
        return CalcHnsPersistentVolatiles(
            observed = true,
            foresight = state.volatileForesight,
            miracleEye = state.volatileMiracleEye,
            root = state.volatileRoot,
            smackDown = state.volatileSmackDown,
            telekinesis = state.volatileTelekinesis,
            magnetRise = state.volatileMagnetRise,
            gastroAcid = state.volatileGastroAcid,
            roostActive = state.volatileRoostActive,
            substitute = state.volatileSubstitute,
            endured = state.volatileEndured
        )
    }

    /** One boundary-owned terrain result shared by the field policy and the QuickJS engine. */
    private fun authoritativeTerrainApplicability(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        opposingObservation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        fieldStatuses: Int?,
        battlerIsDefender: Boolean,
        isExactVerified: Boolean
    ): HnsTerrainApplicability? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        val opposing = opposingObservation?.state?.takeIf {
            it.status == com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED
        } ?: return null
        return HnsTerrainAuthority.resolve(
            fieldStatuses,
            state,
            opposing.effectiveAbilityId,
            battlerIsDefender,
            holdEffectResolution = HnsHoldEffectAuthority.forObservedRuntime(
                state,
                fieldStatuses,
                observedNeutralizingGasOnField(state, opposing)
            ),
            abilityShieldActiveIgnoringAbility = HnsHoldEffectAuthority.abilityShieldActiveIgnoringAbility(
                itemId = state.itemId.takeUnless { state.itemOutOfDomain },
                itemProvenance = if (state.itemId != null && !state.itemOutOfDomain)
                    CalcItemProvenance.BATTLE_EFFECTIVE else CalcItemProvenance.UNKNOWN,
                fieldStatuses = fieldStatuses,
                embargo = state.volatileEmbargo.takeIf { state.itemVolatilesObserved }
            )
        )
    }

    internal fun observedNeutralizingGasOnField(
        battler: com.dualdex.pokemon.hns.HnsBattlerRuntimeState,
        opposing: com.dualdex.pokemon.hns.HnsBattlerRuntimeState
    ): Boolean? {
        // Neutralizing Gas is part of the Group D volatile window (native tuple entry 95),
        // not the later Group D item extension (entries 97+). Keep older 97-entry tuples
        // authoritative for Gas even when Embargo/Metronome/Transform metadata is absent.
        val battlerGas = battler.volatileNeutralizingGas.takeIf { battler.groupDVolatilesObserved }
        val opposingGas = opposing.volatileNeutralizingGas.takeIf { opposing.groupDVolatilesObserved }
        return when {
            battlerGas == true || opposingGas == true -> true
            battlerGas == false && opposingGas == false -> false
            else -> null
        }
    }

    /** The exact-trusted, slot-matched runtime record, for decoding newly added operands. */
    private fun authoritativeObservedRuntimeState(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): com.dualdex.pokemon.hns.HnsBattlerRuntimeState? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        return state
    }

    /**
     * [record] when it is this observed battler's party record: same slot and same 32-bit
     * personality, which `gBattleMons` copies from the party. Null when either cannot be shown.
     */
    private fun observedRecord(
        record: CalcIvRecord?,
        runtime: com.dualdex.pokemon.hns.HnsBattlerRuntimeState?
    ): CalcIvRecord? {
        if (record == null || runtime == null || !runtime.personalityObserved) return null
        if (!slotMatches(record.partySlot, runtime)) return null
        return record.takeIf { it.personality.toInt() == runtime.personality }
    }

    /** `gBattleStruct->gimmick.activeGimmick[side][slot]`, or null when the slot-matched value was not read. */
    private fun authoritativeObservedGimmick(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Int? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        if (!state.gimmickObserved) return null
        if (state.activeGimmick !in 0..5) return null
        return state.activeGimmick
    }

    /** The slot-matched live HP/maxHP pair, or null when either was not read. */
    private fun authoritativeObservedHp(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Pair<Int, Int>? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        if (!state.hpObserved) return null
        if (state.maxHp <= 0) return null
        return state.hp to state.maxHp
    }

    /** The current slot-matched BattlePokemon species/form, or null when it was not read. */
    private fun authoritativeObservedSpecies(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Int? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        val speciesId = state.speciesId?.takeIf { it > 0 } ?: return null
        // An arbitrary non-Terapagos number is not evidence of another form. Require this exact
        // source-domain lookup to succeed before the value can clear a form-specific blocker.
        return speciesId.takeIf {
            com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getSpecies(it) != null
        }
    }

    /** The slot-matched live `status1` word, or null when it was not read. 0 is an observed neutral. */
    private fun authoritativeObservedStatus1(
        participantPartySlot: Int?,
        observation: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
        isExactVerified: Boolean
    ): Int? {
        if (!isExactVerified) return null
        val state = observation?.state ?: return null
        if (state.status != com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED) return null
        if (!slotMatches(participantPartySlot, state)) return null
        if (!state.statusObserved) return null
        return state.status1
    }

    private fun slotMatches(
        participantPartySlot: Int?,
        state: com.dualdex.pokemon.hns.HnsBattlerRuntimeState
    ): Boolean = participantPartySlot != null && state.partySlot != null &&
        state.partySlot == participantPartySlot

    /**
     * Authoritative observed battler count from verified non-H&S live `gBattleMons` snapshots
     * (CFRU, pokeemerald-expansion Trio, R.O.W.E. 2.1.9.1).
     *
     * Gated strictly on exact ROM verification, [RomHackProfile.battleStateReadVerified], and
     * [RuntimeRomTrust.mayReadBattleState]. Returns `2` only when both sides are OBSERVED with
     * `battlersCount == 2`, `>= 4` when either side reports AMBIGUOUS or `battlersCount > 2`,
     * and `null` otherwise (fail-closed).
     */
    private fun authoritativeObservedLiveBattlersCount(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        livePlayerBattler: com.dualdex.pokemon.LiveBattlerSnapshot?,
        liveEnemyBattler: com.dualdex.pokemon.LiveBattlerSnapshot?,
        isExactVerified: Boolean
    ): Int? {
        if (livePlayerBattler == null && liveEnemyBattler == null) return null
        if (!isExactVerified || !profile.battleStateReadVerified || trust?.mayReadBattleState != true) {
            return null
        }
        val p = livePlayerBattler
        val e = liveEnemyBattler
        if (p?.status == com.dualdex.pokemon.LiveBattlerStatus.AMBIGUOUS ||
            e?.status == com.dualdex.pokemon.LiveBattlerStatus.AMBIGUOUS ||
            (p?.battlersCount ?: 0) > 2 ||
            (e?.battlersCount ?: 0) > 2
        ) {
            return maxOf(p?.battlersCount ?: 0, e?.battlersCount ?: 0).coerceAtLeast(4)
        }
        if (p?.status == com.dualdex.pokemon.LiveBattlerStatus.OBSERVED &&
            e?.status == com.dualdex.pokemon.LiveBattlerStatus.OBSERVED &&
            p.battlersCount == 2 &&
            e.battlersCount == 2
        ) {
            return 2
        }
        return null
    }

    /**
     * Anti-spoofing and slot-binding verification for live Singles calculations driven by
     * [com.dualdex.pokemon.LiveBattlerSnapshot]s. Rejects bench Pokémon, party-storage fallback
     * inputs, missing/fainted HP, or spoofed species/ability/item IDs.
     */
    private fun liveParticipantsMatchSnapshots(
        request: DamageCalculationRequest,
        livePlayerBattler: com.dualdex.pokemon.LiveBattlerSnapshot?,
        liveEnemyBattler: com.dualdex.pokemon.LiveBattlerSnapshot?
    ): Boolean {
        val lp = livePlayerBattler ?: return false
        val le = liveEnemyBattler ?: return false
        if (lp.status != com.dualdex.pokemon.LiveBattlerStatus.OBSERVED ||
            le.status != com.dualdex.pokemon.LiveBattlerStatus.OBSERVED
        ) {
            return false
        }
        fun matches(p: CalcPokemonInput, snap: com.dualdex.pokemon.LiveBattlerSnapshot): Boolean {
            val obs = p.unbound ?: return false
            val expectedBoosts = snap.toBoostStatBlock() ?: return false
            val expectedHp = snap.hp.takeIf { it in 1..snap.maxHp } ?: return false
            val expectedStatus = CalcInputPreparation.statusNameOfWord(snap.status1.toLong() and 0xFFFFFFFFL)
            if (expectedStatus == CalcInputPreparation.UNKNOWN_STATUS) return false
            val expectedTypes = snap.resolveTypes() ?: emptyList()
            return p.origin == CalcInputOrigin.LIVE_READ &&
                p.unknownFields.isEmpty() &&
                p.partySlot != null && p.partySlot == snap.partySlot &&
                p.level == snap.level &&
                obs.partyMoveIds == null &&
                obs.liveMoveIds == snap.moves &&
                snap.moves.any { it > 0 } &&
                obs.speciesId == snap.species &&
                obs.stats == CalcRawStats(
                    attack = snap.attack,
                    defense = snap.defense,
                    speed = snap.speed,
                    spAttack = snap.spAttack,
                    spDefense = snap.spDefense
                ) &&
                obs.maxHp == snap.maxHp &&
                obs.types == expectedTypes &&
                p.abilityId == snap.ability &&
                p.itemId == snap.item &&
                p.boosts == expectedBoosts &&
                p.curHP == expectedHp &&
                p.status == expectedStatus
        }
        return matches(request.attacker, lp) && matches(request.defender, le)
    }

    /**
     * Authoritative live field, side-status, volatile, and CFRU gimmick/circus reconciliation for
     * non-H&S Singles battles driven by [com.dualdex.pokemon.LiveBattlerSnapshot]s.
     *
     * Rebinds `field.weather` and `field.defenderSide` exclusively from the observed EWRAM globals
     * (`gBattleWeather`, defender `gSideStatuses`) so manual UI toggles can never override live
     * battle state. Weather decoding is keyed off [com.dualdex.pokemon.LiveBattlerTypeEncoding]:
     * - `CFRU`: `SOURCE_APPROXIMATE` exact single-bit ordinary Rain (`0x0001`), Sand (`0x0008`),
     *   and Sun (`0x0020`); all other non-zero masks (downpour/permanent/primal/Hail/mixed) fail closed.
     * - `EXPANSION_1BASED` (Imperium 1.3.1, Seaglass 3.0, Lazarus 2.0): ROM-disassembly-proven
     *   (`TryChangeWeather` / `sWeatherTable` / `ClearWeather`) exact single-bit ordinary Rain
     *   (`0x0001`), Sand (`0x0010`), and Sun (`0x0040`); Downpour (`0x0002`), Permanent (`0x0004`/
     *   `0x0020`/`0x0080`), Primal (`0x0008`/`0x0100`), Hail (`0x0200`/`0x0400`), Strong Winds
     *   (`0x0800`), Snow (`0x1000`/`0x2000`), Fog (`0x4000`/`0x8000`), and multi-bit masks fail closed.
     * - `ROWE_0BASED` (R.O.W.E. v2.1.9.1): ROM-disassembly-proven (`TryChangeWeather` @ `0x0804B318`
     *   / `sWeatherTable` @ `0x0842C726`) exact single-bit ordinary Rain (`0x0001`), Sand (`0x0008`),
     *   and Sun (`0x0020`); Downpour (`0x0002`), Permanent (`0x0004`/`0x0010`/`0x0040`), Hail
     *   (`0x0080`/`0x0100`), Primal (`0x0200`/`0x0400`), Strong Winds (`0x0800`), and multi-bit
     *   masks fail closed.
     * Also fails closed on unobserved/disagreeing globals, terrain/room/gravity (`fieldStatuses != 0`),
     * non-screen defender side statuses (e.g. Aurora Veil), active volatiles (`statuses3`/`statuses4`,
     * allowing only CFRU's neutral `STATUS3_SWITCH_IN_ABILITY_DONE = 0x00080000` on Unbound &
     * Radical Red), or CFRU Battle Circus / Dynamax / Gem / Neutralizing Gas flags.
     */
    private fun reconcileLiveBattleFieldState(
        profile: RomHackProfile,
        request: DamageCalculationRequest,
        livePlayerBattler: com.dualdex.pokemon.LiveBattlerSnapshot,
        liveEnemyBattler: com.dualdex.pokemon.LiveBattlerSnapshot,
        unavailableBlocker: CalcLimitation,
        blockers: MutableCollection<CalcLimitation>
    ): DamageCalculationRequest {
        val resolved = CalcLiveFieldResolver.resolveNonHns(
            profile = profile,
            livePlayerBattler = livePlayerBattler,
            liveEnemyBattler = liveEnemyBattler
        )
        if (!resolved.fieldStateObserved) {
            blockers += unavailableBlocker
            return request
        }
        if (resolved.hasUnmodelledFieldOrVolatile ||
            resolved.weatherStatus == LiveWeatherStatus.UNMODELLED ||
            resolved.defenderSideStatus == LiveSideStatus.UNMODELLED
        ) {
            blockers += CalcLimitation.FIELD_CONDITION_NOT_MODELLED
        }
        return request.copy(
            field = request.field.copy(
                weather = resolved.weatherName,
                defenderSide = resolved.defenderSide
            )
        )
    }

    /**
     * Gen 1/2 authorization. A manual hypothetical needs no ROM. A live read needs the exact verified
     * ROM and a profile that is itself verified, layout included, plus an answer to whether a battle is
     * running: in one the battle layout has to be proven as well, exactly like the readers that would
     * have supplied it, and out of one the absence has to be observed. An unknown answer is refused,
     * because a party record is wrong for a battler with stages, badge boosts or a status.
     */
    private fun authorizeGen12(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        request: DamageCalculationRequest,
        ruleset: CalcRuleset,
        isLiveRead: Boolean,
        inBattle: Boolean,
        overworldObserved: Boolean
    ): CalcRequestOutcome {
        // The shared preparation counts ability and nature as missing; re-derive that verdict from
        // the fields these games actually have.
        val limitations = LinkedHashSet(
            request.preparationLimitations - CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
        )
        if (Gen12CalcInputs.unknownLiveFields(ruleset, request).isNotEmpty() ||
            (isLiveRead && !request.isFromLiveRead()) ||
            listOf(request.attacker, request.defender).any { Gen12CalcInputs.lacksBattleStats(it, inBattle) }
        ) limitations += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN

        val exact = CalcCapabilityPolicy.isExactRuntimeVerified(profile, trust)
        val battleReadable = exact && profile.battleStateReadVerified && trust?.mayReadBattleState == true
        if ((isLiveRead && !exact) || (inBattle && !battleReadable) ||
            (isLiveRead && !inBattle && !overworldObserved)
        ) {
            limitations += CalcLimitation.LIVE_INPUTS_NOT_VERIFIED
        }
        if (inBattle) limitations += CalcLimitation.GEN12_LIVE_FIELD_UNREAD

        val verdict = CalcCapabilityPolicy.evaluate(
            profile, trust, request.copy(preparationLimitations = limitations.toList())
        )
        val authorized = verdict.request ?: return CalcRequestOutcome.Refused(verdict)
        return CalcRequestOutcome.Ready(authorized, verdict)
    }

    /**
     * Gen 4/5 authorization. A manual hypothetical needs no ROM. A live read needs the exact verified ROM
     * and a profile whose layout is itself verified. In a battle the battle layout has to be proven as
     * well, both sides have to be the active battlers, and a Gen 5 battle is always refused because no
     * layout for it is known. Out of battle the absence has to be observed: a party record is wrong for
     * a Pokemon that is fighting.
     */
    private fun authorizeGen45(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        request: DamageCalculationRequest,
        ruleset: CalcRuleset,
        liveReadHint: Boolean,
        activeBattle: Boolean,
        battlePresence: com.dualdex.battle.BattlePresence?
    ): CalcRequestOutcome {
        val limitations = LinkedHashSet(request.preparationLimitations)
        val participants = listOf(request.attacker, request.defender)
        if (liveReadHint && !request.isFromLiveRead()) limitations += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
        if (liveReadHint || request.isFromLiveRead()) {
            val inBattle = activeBattle || battlePresence == com.dualdex.battle.BattlePresence.OBSERVED ||
                participants.any { it.gen45?.isBattler == true }
            val readable = Gen45CalcInputs.mayReadLive(profile, trust) && if (inBattle) {
                profile.battleStateReadVerified && trust?.mayReadBattleState == true
            } else {
                battlePresence == com.dualdex.battle.BattlePresence.NOT_OBSERVED
            }
            if (!readable) limitations += CalcLimitation.LIVE_INPUTS_NOT_VERIFIED
            if (inBattle) {
                limitations += CalcLimitation.GEN45_LIVE_EFFECTS_UNREAD
                if (ruleset == CalcRuleset.GEN5_NDS) limitations += CalcLimitation.GEN45_GEN5_BATTLE_UNAVAILABLE
                if (participants.any { it.origin != CalcInputOrigin.LIVE_READ || it.gen45?.isBattler != true }) {
                    limitations += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
                }
            }
        }
        val verdict = CalcCapabilityPolicy.evaluate(
            profile, trust, request.copy(preparationLimitations = limitations.toList())
        )
        val authorized = verdict.request ?: return CalcRequestOutcome.Refused(verdict)
        return CalcRequestOutcome.Ready(authorized, verdict)
    }

    /**
     * The single authorization decision every entrypoint above funnels into.
     *
     * Trust and completeness are evaluated separately because they are separate defects with
     * separate fixes: a caller told only "not verified" cannot tell whether it needs a verified ROM
     * or a reader that carries more state.
     */
    private fun authorize(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        request: DamageCalculationRequest,
        liveReadHint: Boolean,
        /** The participants' party records; null for an already-assembled request, which proves none. */
        attackerRecord: CalcIvRecord? = null,
        defenderRecord: CalcIvRecord? = null,
        challengeSettings: HnsChallengeSettingsSnapshot? = null,
        playerBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation? = null,
        enemyBattlerState: com.dualdex.pokemon.hns.BattlerRuntimeObservation? = null,
        activeBattle: Boolean = false,
        battlePresence: com.dualdex.battle.BattlePresence? = null,
        livePlayerBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null,
        liveEnemyBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null
    ): CalcRequestOutcome {
        // An unverified hack has no trusted memory layout, so any sign that the inputs or the battle
        // came from the running game refuses the calculation. Only typed-in matchups continue. This
        // runs on the request as supplied, before any path below strips or rebinds live state.
        if (CalcCapabilityPolicy.isManualOnly(profile) && (
                liveReadHint || request.carriesLiveEvidence(challengeSettings) || activeBattle ||
                    battlePresence == com.dualdex.battle.BattlePresence.OBSERVED ||
                    playerBattlerState != null || enemyBattlerState != null ||
                    livePlayerBattler != null || liveEnemyBattler != null
                )
        ) {
            return CalcRequestOutcome.Refused(
                CalcCapabilityPolicy.evaluate(
                    profile,
                    trust,
                    request.copy(
                        preparationLimitations = request.preparationLimitations +
                            CalcLimitation.LIVE_INPUTS_NOT_VERIFIED
                    )
                )
            )
        }
        val ruleset = CalcCapabilityPolicy.capabilityFor(profile)?.ruleset
        if (ruleset != null && Gen12CalcInputs.isGen12(ruleset)) {
            return authorizeGen12(
                profile, trust, request, ruleset,
                isLiveRead = liveReadHint || request.isFromLiveRead(),
                inBattle = activeBattle || battlePresence == com.dualdex.battle.BattlePresence.OBSERVED,
                overworldObserved = !activeBattle &&
                    battlePresence == com.dualdex.battle.BattlePresence.NOT_OBSERVED
            )
        }
        if (ruleset != null && Gen45CalcInputs.isGen45(ruleset)) {
            return authorizeGen45(profile, trust, request, ruleset, liveReadHint, activeBattle, battlePresence)
        }
        if (ruleset == CalcRuleset.UNBOUND_CFRU) {
            val isLiveRead = liveReadHint || request.isFromLiveRead()
            val hasLiveSnapshots = livePlayerBattler != null || liveEnemyBattler != null
            val hasPositiveOverworldEvidence = !activeBattle && !hasLiveSnapshots &&
                battlePresence == com.dualdex.battle.BattlePresence.NOT_OBSERVED
            val inBattle = activeBattle ||
                battlePresence == com.dualdex.battle.BattlePresence.OBSERVED ||
                hasLiveSnapshots
            val blockers = linkedSetOf<CalcLimitation>()
            var effectiveRequest = request
            if (inBattle) {
                // A live battle is forecast only from verified battle-state reads of an observed
                // Singles battle whose two active battlers both carry complete battle observations
                // (docs/CFRU_LIVE_BATTLE_EVIDENCE.md). Anything else names why and fails closed.
                val isExactVerified = CalcCapabilityPolicy.isExactRuntimeVerified(profile, trust)
                val observedBattlersCount = authoritativeObservedLiveBattlersCount(
                    profile = profile,
                    trust = trust,
                    livePlayerBattler = livePlayerBattler,
                    liveEnemyBattler = liveEnemyBattler,
                    isExactVerified = isExactVerified
                ) ?: if (trust?.mayReadBattleState == true) {
                    authoritativeObservedBattlersCount(
                        playerBattlerState = playerBattlerState,
                        enemyBattlerState = enemyBattlerState,
                        isExactVerified = isExactVerified
                    )
                } else null
                when (observedBattlersCount) {
                    null -> blockers += CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE
                    2 -> {
                        if (hasLiveSnapshots) {
                            if (!liveParticipantsMatchSnapshots(request, livePlayerBattler, liveEnemyBattler)) {
                                blockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
                            } else {
                                effectiveRequest = reconcileLiveBattleFieldState(
                                    profile = profile,
                                    request = request,
                                    livePlayerBattler = livePlayerBattler!!,
                                    liveEnemyBattler = liveEnemyBattler!!,
                                    unavailableBlocker = CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE,
                                    blockers = blockers
                                )
                                UnboundCalcInputs.prepareLiveBattleSingles(profile, effectiveRequest, blockers)
                            }
                        } else {
                            UnboundCalcInputs.prepareLiveBattleSingles(profile, effectiveRequest, blockers)
                        }
                    }
                    else -> blockers += CalcLimitation.FIELD_CONDITION_NOT_MODELLED
                }
            } else if (isLiveRead && !hasPositiveOverworldEvidence) {
                blockers += CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE
            }
            if (liveReadHint && !request.isFromLiveRead()) blockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            val verdict = CalcCapabilityPolicy.evaluate(
                profile, trust, effectiveRequest.copy(preparationLimitations = effectiveRequest.preparationLimitations + blockers)
            )
            val authorized = verdict.request ?: return CalcRequestOutcome.Refused(verdict)
            return CalcRequestOutcome.Ready(authorized, verdict)
        }
        if (ruleset == CalcRuleset.EXPANSION_TIER_B || ruleset == CalcRuleset.CFRU_TIER_B) {
            val isLiveRead = liveReadHint || request.isFromLiveRead()
            val readIsTrusted = CalcCapabilityPolicy.isExactRuntimeVerified(profile, trust)
            val hasLiveSnapshots = livePlayerBattler != null || liveEnemyBattler != null
            val observedBattlersCount = authoritativeObservedLiveBattlersCount(
                profile = profile,
                trust = trust,
                livePlayerBattler = livePlayerBattler,
                liveEnemyBattler = liveEnemyBattler,
                isExactVerified = readIsTrusted
            ) ?: authoritativeObservedBattlersCount(
                playerBattlerState = playerBattlerState,
                enemyBattlerState = enemyBattlerState,
                isExactVerified = readIsTrusted
            )
            val hasBattleEvidence = activeBattle ||
                battlePresence == com.dualdex.battle.BattlePresence.OBSERVED ||
                playerBattlerState != null ||
                enemyBattlerState != null ||
                hasLiveSnapshots
            val confirmedOutOfBattle = !hasBattleEvidence &&
                battlePresence == com.dualdex.battle.BattlePresence.NOT_OBSERVED
            val topologyBlocked = if (hasBattleEvidence) {
                observedBattlersCount != 2
            } else {
                isLiveRead && !confirmedOutOfBattle
            }
            val boundaryBlockers = mutableListOf<CalcLimitation>()
            var effectiveRequest = request
            if (request.field.gameType != CalcGameTypes.SINGLES || topologyBlocked) {
                boundaryBlockers += CalcLimitation.FIELD_CONDITION_NOT_MODELLED
            }
            if (liveReadHint && !request.isFromLiveRead()) {
                boundaryBlockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            }
            if (hasBattleEvidence && hasLiveSnapshots && observedBattlersCount == 2) {
                if (!liveParticipantsMatchSnapshots(request, livePlayerBattler, liveEnemyBattler)) {
                    boundaryBlockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
                } else {
                    effectiveRequest = reconcileLiveBattleFieldState(
                        profile = profile,
                        request = request,
                        livePlayerBattler = livePlayerBattler!!,
                        liveEnemyBattler = liveEnemyBattler!!,
                        unavailableBlocker = CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                        blockers = boundaryBlockers
                    )
                }
            }
            val verdict = CalcCapabilityPolicy.evaluate(
                profile,
                trust,
                effectiveRequest.copy(
                    preparationLimitations = effectiveRequest.preparationLimitations +
                        CalcLimitation.TIER_B_ESTIMATED_ENGINE + boundaryBlockers
                )
            )
            if (boundaryBlockers.isNotEmpty()) {
                return CalcRequestOutcome.Refused(
                    verdict.copy(
                        support = CalcSupport.UNSUPPORTED,
                        request = null,
                        limitations = (verdict.limitations + boundaryBlockers).distinct()
                    )
                )
            }
            val authorized = verdict.request ?: return CalcRequestOutcome.Refused(verdict)
            return CalcRequestOutcome.Ready(authorized, verdict)
        }
        if (ruleset == CalcRuleset.VANILLA_GEN3) {
            val hasLiveSnapshots = livePlayerBattler != null || liveEnemyBattler != null
            val hasBattleEvidence = activeBattle ||
                battlePresence == com.dualdex.battle.BattlePresence.OBSERVED ||
                hasLiveSnapshots
            if (hasBattleEvidence && hasLiveSnapshots) {
                val readIsTrusted = CalcCapabilityPolicy.isExactRuntimeVerified(profile, trust)
                val observedBattlersCount = authoritativeObservedLiveBattlersCount(
                    profile = profile,
                    trust = trust,
                    livePlayerBattler = livePlayerBattler,
                    liveEnemyBattler = liveEnemyBattler,
                    isExactVerified = readIsTrusted
                )
                val boundaryBlockers = mutableListOf<CalcLimitation>()
                var effectiveRequest = request
                val validEncoding =
                    livePlayerBattler?.typeEncoding == com.dualdex.pokemon.LiveBattlerTypeEncoding.VANILLA_GEN3 &&
                        liveEnemyBattler?.typeEncoding == com.dualdex.pokemon.LiveBattlerTypeEncoding.VANILLA_GEN3
                if (request.field.gameType != CalcGameTypes.SINGLES || observedBattlersCount != 2) {
                    boundaryBlockers += CalcLimitation.FIELD_CONDITION_NOT_MODELLED
                }
                if ((observedBattlersCount == 2 && !validEncoding) ||
                    (liveReadHint && !request.isFromLiveRead())
                ) {
                    boundaryBlockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
                }
                var resolvedLiveState: CalcVanillaLiveBattleState? = null
                if (observedBattlersCount == 2 && validEncoding) {
                    if (!liveParticipantsMatchSnapshots(request, livePlayerBattler, liveEnemyBattler)) {
                        boundaryBlockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
                    } else {
                        val lp = livePlayerBattler!!
                        val le = liveEnemyBattler!!
                        val lpSpecies = com.dualdex.pokemon.Gen3VanillaDataPack.getSpeciesByRomSpeciesId(lp.species)?.name
                        val leSpecies = com.dualdex.pokemon.Gen3VanillaDataPack.getSpeciesByRomSpeciesId(le.species)?.name
                        val lpAbility = VanillaGen3CalcInputs.resolveAbilityName(lp.ability)
                        val leAbility = VanillaGen3CalcInputs.resolveAbilityName(le.ability)
                        val lpItemOk = VanillaGen3CalcInputs.isKnownItemId(lp.item)
                        val leItemOk = VanillaGen3CalcInputs.isKnownItemId(le.item)
                        val lpItem = VanillaGen3CalcInputs.resolveItemName(lp.item)
                        val leItem = VanillaGen3CalcInputs.resolveItemName(le.item)
                        val lpTypes = lp.resolveTypes()?.map { it.displayName }
                        val leTypes = le.resolveTypes()?.map { it.displayName }
                        if (lpSpecies == null || leSpecies == null ||
                            !request.attacker.species.trim().equals(lpSpecies, ignoreCase = true) ||
                            !request.defender.species.trim().equals(leSpecies, ignoreCase = true) ||
                            lpAbility == null || leAbility == null || !lpItemOk || !leItemOk ||
                            lpTypes.isNullOrEmpty() || leTypes.isNullOrEmpty()
                        ) {
                            boundaryBlockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
                        }
                        val moveInfo = com.dualdex.pokemon.Gen3VanillaDataPack.getMoveByName(request.move.name)
                        if (moveInfo == null || moveInfo.id !in 1..CalcCapabilityPolicy.GEN3_MAX_MOVE_ID ||
                            moveInfo.id !in lp.moves
                        ) {
                            boundaryBlockers += CalcLimitation.MOVE_NOT_IN_PINNED_DATA
                        } else if (moveInfo.id in VANILLA_UNREAD_STATEFUL_MOVE_IDS) {
                            // status2 (+0x50) and gDisableStruct chain/stockpile counters are unread.
                            boundaryBlockers += CalcLimitation.FIELD_CONDITION_NOT_MODELLED
                        }
                        effectiveRequest = reconcileLiveBattleFieldState(
                            profile = profile,
                            request = request.copy(
                                attacker = request.attacker.copy(
                                    species = lpSpecies ?: request.attacker.species,
                                    ability = lpAbility,
                                    item = lpItem
                                ),
                                defender = request.defender.copy(
                                    species = leSpecies ?: request.defender.species,
                                    ability = leAbility,
                                    item = leItem
                                )
                            ),
                            livePlayerBattler = lp,
                            liveEnemyBattler = le,
                            unavailableBlocker = CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
                            blockers = boundaryBlockers
                        )
                        if (lpTypes != null && leTypes != null) {
                            resolvedLiveState = CalcVanillaLiveBattleState(
                                attackerRawStats = request.attacker.unbound!!.stats,
                                attackerMaxHp = lp.maxHp,
                                attackerTypes = lpTypes,
                                defenderRawStats = request.defender.unbound!!.stats,
                                defenderMaxHp = le.maxHp,
                                defenderTypes = leTypes
                            )
                        }
                    }
                }
                val verdict = CalcCapabilityPolicy.evaluate(
                    profile,
                    trust,
                    effectiveRequest.copy(
                        preparationLimitations = effectiveRequest.preparationLimitations +
                            CalcLimitation.VANILLA_LIVE_BADGE_BOOST_UNREAD +
                            boundaryBlockers
                    )
                )
                if (boundaryBlockers.isNotEmpty()) {
                    return CalcRequestOutcome.Refused(
                        verdict.copy(
                            support = CalcSupport.UNSUPPORTED,
                            request = null,
                            limitations = (verdict.limitations + boundaryBlockers).distinct()
                        )
                    )
                }
                val authorizedBase = verdict.request ?: return CalcRequestOutcome.Refused(verdict)
                val authorized = authorizedBase.copy(vanillaLiveBattleState = resolvedLiveState)
                return CalcRequestOutcome.Ready(authorized, verdict.copy(request = authorized))
            }
        }
        val isExactHns = ruleset == CalcRuleset.HNS_2_0_5
        val readIsTrusted = CalcCapabilityPolicy.isExactRuntimeVerified(profile, trust)
        val reconciledAbilities = reconcileLiveBattlerAbilities(
            request = request,
            liveReadHint = liveReadHint,
            playerBattlerState = playerBattlerState,
            enemyBattlerState = enemyBattlerState,
            isExactHns = isExactHns,
            isExactVerified = readIsTrusted
        )
        val reconciled = reconcileLiveBattlerItems(
            request = reconciledAbilities,
            liveReadHint = liveReadHint,
            playerBattlerState = playerBattlerState,
            enemyBattlerState = enemyBattlerState,
            isExactHns = isExactHns,
            isExactVerified = readIsTrusted,
            activeBattle = activeBattle
        )
        val reconciledStatus = reconcileLiveBattlerHpStatus(
            request = reconciled,
            liveReadHint = liveReadHint,
            playerBattlerState = playerBattlerState,
            enemyBattlerState = enemyBattlerState,
            isExactHns = isExactHns,
            isExactVerified = readIsTrusted,
            activeBattle = activeBattle
        )
        val hnsRules = resolveHnsRuntimeRules(profile, trust, challengeSettings)
        val enriched = CalcDataOverrides.enrichRequest(profile, reconciledStatus, hnsRules)
        // Live battle state is boundary-owned exactly like the runtime rules: the caller cannot
        // inject it, and it is re-bound here from the exact-trusted runtime observation. A request
        // in an active H&S battle whose mutable operands (current types, battle stat words, dynamic
        // move type, transient state) are not authoritatively observed gets
        // HNS_LIVE_BATTLE_STATE_NOT_MODELLED rather than a static-operand answer.
        val withLiveState = enriched.copy(
            hnsLiveBattleState = if (isExactHns) {
                bindHnsLiveBattleState(
                    request = reconciledStatus,
                    playerBattlerState = playerBattlerState,
                    enemyBattlerState = enemyBattlerState,
                    activeBattle = activeBattle,
                    isExactVerified = readIsTrusted,
                    attackerRecord = attackerRecord,
                    defenderRecord = defenderRecord
                )
            } else {
                null
            }
        )
        // Source-identical display names are intentionally ambiguous in name lookup. Bind their
        // base-data override only from the slot-matched live species ID, never a species default.
        val identityBound = if (isExactHns && readIsTrusted) withLiveState.copy(
            attackerOverride = withLiveState.hnsLiveBattleState?.attackerSpeciesId?.let { id ->
                CalcDataOverrides.buildSpeciesOverride(withLiveState.attacker.species,
                    com.dualdex.pokemon.hns.HeartAndSoul205DataPack, hnsRules?.fairyTypesEnabled, id)
            } ?: withLiveState.attackerOverride,
            defenderOverride = withLiveState.hnsLiveBattleState?.defenderSpeciesId?.let { id ->
                CalcDataOverrides.buildSpeciesOverride(withLiveState.defender.species,
                    com.dualdex.pokemon.hns.HeartAndSoul205DataPack, hnsRules?.fairyTypesEnabled, id)
            } ?: withLiveState.defenderOverride
        ) else withLiveState
        // The live field conditions (weather, defender-side screens) are boundary-owned too: in an
        // active battle they are rebound from the observed words so a caller's clear/no-screens
        // default can never stand in for an unobserved live state.
        val liveBound = HnsPostBetaMoveAuthority.bindStrikeOperands(
            CalcDataOverrides.applyHnsMoveAuthority(
                reconcileLiveFieldConditions(
                    request = identityBound,
                    live = identityBound.hnsLiveBattleState
                )
            )
        )
        // Live provenance is a property of the request. The hint may add it, never remove it.
        val isLiveRead = liveReadHint || liveBound.isFromLiveRead()

        val base = CalcCapabilityPolicy.evaluate(profile, trust, liveBound)

        if (!isLiveRead) {
            val authorised = base.request ?: return CalcRequestOutcome.Refused(base)
            return CalcRequestOutcome.Ready(request = authorised, verdict = base)
        }

        val reasons = LinkedHashSet<CalcLimitation>()

        // (1) Is the read itself trusted? Only an exact-verified ROM makes a live read trusted.
        if (!readIsTrusted) reasons.add(CalcLimitation.LIVE_INPUTS_NOT_VERIFIED)

        // (2) Is the evidence complete? Independent of (1): a trusted ROM does not fill a field the
        // reader never carried, and an untrusted ROM does not make an unknown field less unknown.
        val evidenceIncomplete = liveBound.preparationLimitations.contains(
            CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
        ) || liveBound.unknownLiveFields().isNotEmpty()
        if (evidenceIncomplete) reasons.add(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)

        return when (val authorised = base.request) {
            // The policy already refused. Keep its reasons and add whichever live-read problems apply.
            null -> CalcRequestOutcome.Refused(
                base.copy(limitations = base.limitations + reasons)
            )
            // The policy authorised it. A live read is only refused for a reason that actually
            // applies: an untrusted read, or missing evidence. With both satisfied the request
            // stands on its own mechanics and inputs, and the live source is not itself a defect.
            else -> if (reasons.isEmpty()) {
                CalcRequestOutcome.Ready(request = authorised, verdict = base)
            } else {
                CalcRequestOutcome.Refused(
                    base.copy(
                        support = CalcSupport.UNSUPPORTED,
                        request = null,
                        limitations = base.limitations + reasons
                    )
                )
            }
        }
    }
}
