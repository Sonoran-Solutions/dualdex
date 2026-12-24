package com.dualdex.battle

import com.dualdex.calculator.CalcCapabilityVerdict
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.HnsAbilityRequestDecision
import com.dualdex.calculator.HnsAbilityRequestRelevance
import com.dualdex.calculator.HnsAbilitySide
import com.dualdex.calculator.HnsFieldRequestDecision
import com.dualdex.calculator.HnsFieldRequestRelevance
import com.dualdex.calculator.HnsItemRequestDecision
import com.dualdex.calculator.HnsItemRequestRelevance
import com.dualdex.calculator.HnsItemSide
import com.dualdex.pokemon.hns.HnsAbilityCategory
import com.dualdex.pokemon.hns.HnsFieldState
import com.dualdex.pokemon.hns.HnsFieldStatus
import com.dualdex.pokemon.hns.HnsItemCategory

/**
 * One reason a Battle-tab damage estimate was refused, kept structured until the move card renders.
 *
 * Every blocker class is retained side by side: an ability blocker never hides an item blocker, and
 * neither hides a move-mechanic or live-state blocker. The global field word, the weather word and a
 * side's status word are separate classes, so a terrain, a weather and a screen are never reported
 * as the same condition. [headline] is the text used when it is the only blocker; [detail] is its
 * compact line in a multi-blocker list.
 */
sealed interface DamageBlockerPresentation {
    val headline: String
    val detail: String

    /**
     * One active live `gFieldStatuses` condition that was not proven irrelevant: a pinned bit, or
     * every bit outside the reviewed pinned mask. [rawWord] is the whole observed word.
     */
    data class Field(
        val decision: HnsFieldRequestDecision,
        val rawWord: Int?,
        val ignored: Boolean = false
    ) : DamageBlockerPresentation {
        override val headline: String
            get() = if (decision.status == null) {
                "Unknown field state ${HnsFieldState.formatMask(decision.rawMask)}"
            } else if (ignored) {
                "Ignoring Field: ${decision.label}"
            } else {
                "${decision.label} not modelled"
            }

        /** The condition with its own observed mask, e.g. `Electric Terrain (0x00000100)`. */
        val condition: String
            get() = if (decision.status == null) {
                "Unknown bits ${HnsFieldState.formatMask(decision.rawMask)}"
            } else {
                "${decision.label} (${HnsFieldState.formatMask(decision.rawMask)})"
            }
        override val detail: String get() = if (ignored) "Field: ${decision.label}" else "Field: $condition"
    }

    /** The live `gBattleWeather` word carries a weather the calculator does not model. */
    data class Weather(val word: Int?, val limitations: List<CalcLimitation>) : DamageBlockerPresentation {
        override val headline: String get() = "Weather not modelled" + word.hex(4)
        override val detail: String get() = "Weather: not modelled" + word.hex(4)
    }

    /** The defender's live `gSideStatuses` word carries a side condition other than Reflect/Light Screen. */
    data class SideStatus(val word: Int?, val limitations: List<CalcLimitation>) : DamageBlockerPresentation {
        override val headline: String get() = "Foe side status not modelled" + word.hex(8)
        override val detail: String get() = "Foe side: not modelled" + word.hex(8)
    }

    /** A globally unsupported/unresolved effective ability that was not proven irrelevant. */
    data class Ability(
        val decision: HnsAbilityRequestDecision,
        val ignored: Boolean = false
    ) : DamageBlockerPresentation {
        private val attacker get() = decision.side == HnsAbilitySide.ATTACKER
        override val headline: String
            get() = if (ignored) {
                "Ignoring ${owner(attacker)}: ${decision.abilityName}"
            } else {
                "${possessive(attacker)} ${decision.abilityName}: ${decision.rationale}"
            }
        override val detail: String get() = if (ignored) "${owner(attacker)}: ${decision.abilityName}" else headline
    }

    /** A globally unsupported/unresolved live held item that was not proven irrelevant. */
    data class Item(
        val decision: HnsItemRequestDecision,
        val ignored: Boolean = false
    ) : DamageBlockerPresentation {
        private val attacker get() = decision.side == HnsItemSide.ATTACKER
        override val headline: String
            get() = if (ignored) {
                "Ignoring ${owner(attacker)}: ${decision.itemName}"
            } else {
                "${possessive(attacker)} ${decision.itemName}: ${decision.rationale}"
            }
        override val detail: String get() = if (ignored) "${owner(attacker)}: ${decision.itemName}" else headline
    }

    /** A move or mechanic the calculator does not model (move effect, item-dependent move, ...). */
    data class Mechanic(val reason: String, val limitations: List<CalcLimitation>) : DamageBlockerPresentation {
        override val headline: String get() = reason
        override val detail: String get() = reason
    }

    /** Live battle state that is missing or outside the modelled shape (Doubles, unread words, ...). */
    data class State(val reason: String, val limitations: List<CalcLimitation>) : DamageBlockerPresentation {
        override val headline: String get() = reason
        override val detail: String get() = reason
    }

    /**
     * Says which foe details the battle has not shown yet. It depends only on what was revealed, so
     * seeing it never hints that the foe actually has a relevant item or ability.
     */
    data class FoeNotRevealed(val item: Boolean, val ability: Boolean) : DamageBlockerPresentation {
        override val headline: String
            get() = "Foe " + listOfNotNull("item".takeIf { item }, "ability".takeIf { ability }).joinToString(" and ") +
                " not revealed, so this may be off"
        override val detail: String get() = headline
    }

    companion object {
        private fun Int?.hex(digits: Int) = this?.let { " (0x%0${digits}X)".format(it) }.orEmpty()
        private fun possessive(attacker: Boolean) = if (attacker) "Your" else "Foe's"
        private fun owner(attacker: Boolean) = if (attacker) "You" else "Foe"

        /** Same structured causes used for refusals, formatted as estimate caveats. */
        fun ignoredFrom(verdict: CalcCapabilityVerdict): List<DamageBlockerPresentation> =
            verdict.ignoredMechanics.map { mechanic ->
                when (mechanic) {
                    is com.dualdex.calculator.IgnoredCalcMechanic.Ability -> Ability(mechanic.decision, ignored = true)
                    is com.dualdex.calculator.IgnoredCalcMechanic.Item -> Item(mechanic.decision, ignored = true)
                    is com.dualdex.calculator.IgnoredCalcMechanic.Field -> Field(
                        mechanic.decision,
                        rawWord = verdict.hnsFieldDiagnostics?.fieldState?.raw,
                        ignored = true
                    )
                }
            }

        fun ignoredText(mechanics: List<DamageBlockerPresentation>): String {
            val (notRevealed, ignored) = mechanics.partition { it is FoeNotRevealed }
            return (if (ignored.isEmpty()) "" else "\nIgnores:\n" + ignored.joinToString("\n") { it.detail }) +
                notRevealed.joinToString("") { "\n" + it.detail }
        }

        /**
         * All blockers of a refused verdict, ordered State, Field, Weather, SideStatus, Ability, Item,
         * Mechanic.
         *
         * Only blocking limitations are listed. Ability and item limitations are represented by their
         * structured decisions; the generic label is used only when no structured decision exists
         * (for example the pinch-ability path), so no limitation is dropped.
         */
        fun from(verdict: CalcCapabilityVerdict, observedDoubles: Boolean): List<DamageBlockerPresentation> {
            val limitations = verdict.limitations.distinct()
            val blocking = verdict.blockingLimitations.toMutableSet()
            val requestBlockers = blocking.toList()
            val states = mutableListOf<DamageBlockerPresentation>()
            val mechanics = mutableListOf<DamageBlockerPresentation>()

            fun take(set: Set<CalcLimitation>): List<CalcLimitation> =
                blocking.filter { it in set }.also { blocking.removeAll(it.toSet()) }

            val doubles = take(setOf(CalcLimitation.HNS_DOUBLES_TARGET_COUNT_NOT_MODELLED))
            val format = take(setOf(CalcLimitation.HNS_LIVE_BATTLE_FORMAT_NOT_MODELLED))
            if (doubles.isNotEmpty()) states += State("Doubles target count unavailable", doubles)
            if (format.isNotEmpty()) states += State(
                if (observedDoubles) "Doubles topology incomplete" else "Live battle format not supported", format)
            take(setOf(CalcLimitation.HNS_DOUBLES_PARTNER_STATE_UNKNOWN)).takeIf { it.isNotEmpty() }
                ?.let { states += State("Doubles partner state incomplete", it) }
            take(setOf(CalcLimitation.HNS_DOUBLES_SWITCH_IN_UNSETTLED)).takeIf { it.isNotEmpty() }
                ?.let { states += State("Doubles switch-in state unresolved", it) }
            take(setOf(CalcLimitation.HNS_DOUBLES_SELECTED_TARGET_UNRESOLVED)).takeIf { it.isNotEmpty() }
                ?.let { states += State("Doubles target or execution unresolved", it) }
            take(setOf(CalcLimitation.HNS_DOUBLES_SUPPRESSION_UNRESOLVED)).takeIf { it.isNotEmpty() }
                ?.let { states += State("Doubles ability suppression unresolved", it) }
            take(
                setOf(
                    CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN,
                    CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED,
                    CalcLimitation.HNS_EFFECTIVE_ABILITY_UNREADABLE,
                    CalcLimitation.HNS_EFFECTIVE_ITEM_UNREADABLE,
                    CalcLimitation.HNS_LIVE_WEATHER_UNKNOWN,
                    CalcLimitation.HNS_LIVE_SCREENS_UNKNOWN,
                    CalcLimitation.HNS_GIMMICK_STATE_UNREADABLE
                )
            ).takeIf { it.isNotEmpty() }?.let { states += State("Live battle state incomplete", it) }
            take(setOf(CalcLimitation.CATEGORY_SPLIT_TOGGLE_UNREADABLE))
                .takeIf { it.isNotEmpty() }?.let { states += State("Move category unavailable", it) }
            take(
                setOf(
                    CalcLimitation.FAIRY_TOGGLE_UNREADABLE,
                    CalcLimitation.RANDOM_TYPES_UNREADABLE,
                    CalcLimitation.RANDOM_TYPE_EFFECTIVENESS_UNREADABLE,
                    CalcLimitation.RANDOM_TYPES_ACTIVE_NOT_MODELLED,
                    CalcLimitation.RANDOM_TYPE_EFFECTIVENESS_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_RANDOM_MOVES_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_BASE_STAT_EQUALIZER_NOT_MODELLED
                )
            ).takeIf { it.isNotEmpty() }?.let { states += State("Challenge setting not modelled", it) }
            take(setOf(CalcLimitation.HNS_DEFENDER_HP_UNKNOWN))
                .takeIf { it.isNotEmpty() }?.let { states += State("Defender HP unread or invalid", it) }
            take(setOf(CalcLimitation.HNS_DEFENDER_STATUS_UNKNOWN, CalcLimitation.HNS_LIVE_STATUS_NOT_MODELLED, CalcLimitation.STATUS_NOT_MODELLED))
                .takeIf { it.isNotEmpty() }?.let { states += State("Status not modelled", it) }
            take(setOf(CalcLimitation.FIELD_CONDITION_NOT_MODELLED))
                .takeIf { it.isNotEmpty() }?.let { states += State("Weather/terrain input not modelled", it) }

            // Live field word: one blocker per active condition that was not proven irrelevant, named
            // from the pinned bit table and carrying its observed mask. Ion Deluge on a Normal move is
            // refused through the active dynamic-type limitation, which it then explains, unless the
            // attacker is also Electrified (that cause keeps its own blocker).
            val diagnostics = verdict.hnsFieldDiagnostics
            val rawField = diagnostics?.fieldState?.raw
            val fieldDecisions = verdict.hnsFieldDecisions
                .filter {
                    it.relevance == HnsFieldRequestRelevance.RELEVANT ||
                        it.relevance == HnsFieldRequestRelevance.UNKNOWN
                }
            val fields = mutableListOf<DamageBlockerPresentation>()
            val ionDeluge = fieldDecisions.filter {
                it.status == HnsFieldStatus.ION_DELUGE && it.relevance == HnsFieldRequestRelevance.RELEVANT
            }
            if (ionDeluge.isNotEmpty() && CalcLimitation.HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED in blocking) {
                fields += ionDeluge.map { Field(it, rawField) }
                if (diagnostics?.attackerElectrified == false) {
                    blocking.remove(CalcLimitation.HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED)
                }
            }
            val fieldLimitation = take(setOf(CalcLimitation.HNS_FIELD_STATUS_NOT_MODELLED))
            // A known relevant field can be caveated even when another blocker refuses this
            // request. Only UNKNOWN field decisions are causes of the blocking soft limitation.
            val fieldBlockers = fieldDecisions
                .filter { it !in ionDeluge && it.relevance == HnsFieldRequestRelevance.UNKNOWN }
                .map { Field(it, rawField) }
            fields += fieldBlockers
            if (fieldLimitation.isNotEmpty() && fieldBlockers.isEmpty()) {
                states += State("Field condition not modelled", fieldLimitation)
            }
            val weather = take(setOf(CalcLimitation.HNS_LIVE_WEATHER_NOT_MODELLED))
            if (weather.isNotEmpty()) fields += Weather(diagnostics?.weatherWord, weather)
            val side = take(setOf(CalcLimitation.HNS_LIVE_SIDE_STATUS_NOT_MODELLED))
            if (side.isNotEmpty()) fields += SideStatus(diagnostics?.defenderSideStatuses, side)
            take(
                setOf(
                    CalcLimitation.HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_GLAIVE_RUSH_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_CHARGE_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_TAR_SHOT_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_FORESIGHT_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_MIRACLE_EYE_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_GROUNDING_VOLATILE_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_ROOST_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_ABILITY_SUPPRESSED_NOT_MODELLED,
                    CalcLimitation.HNS_SUBSTITUTE_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_ENDURED_ACTIVE_NOT_MODELLED,
                    CalcLimitation.HNS_GIMMICK_ACTIVE_NOT_MODELLED
                )
            ).takeIf { it.isNotEmpty() }?.let { states += State("Battle effect not modelled", it) }
            take(setOf(CalcLimitation.BADGE_BOOST_NOT_MODELLED))
                .takeIf { it.isNotEmpty() }?.let { states += State("Badge boost not modelled", it) }
            take(setOf(CalcLimitation.LIVE_INPUTS_NOT_VERIFIED))
                .takeIf { it.isNotEmpty() }?.let { states += State("ROM not verified", it) }

            // When a participant's live observation is missing, the unread words also surface as
            // format/status/field/badge limitations. Those are one cause, so they are shown as the
            // single live-state blocker (its limitations are all retained) rather than as a list of
            // symptoms. Ability, item and move blockers are never folded.
            if (CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in limitations) {
                val folded = states.filterIsInstance<State>()
                if (folded.size > 1) {
                    states.removeAll(folded)
                    states += State("Live battle state incomplete", folded.flatMap { it.limitations })
                }
            }

            val abilityLimitation = take(setOf(CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED))
            val abilityConditionLimitations = take(setOf(CalcLimitation.HNS_ABILITY_CONDITION_UNVERIFIED))
            val abilityIdentityLimitations = take(setOf(
                CalcLimitation.HNS_ABILITY_EFFECT_UNCLASSIFIED,
                CalcLimitation.HNS_ABILITY_IDENTITY_NOT_AUTHORITATIVE
            ))
            // If one ability is UNKNOWN, the soft limitation blocks the request, but other
            // RELEVANT abilities still have complete caveat evidence and are not blockers.
            val unsupportedAbilities = verdict.hnsAbilityDecisions
                .filter {
                    when {
                        it.globalCategory == HnsAbilityCategory.UNCLASSIFIED ->
                            CalcLimitation.HNS_ABILITY_EFFECT_UNCLASSIFIED in abilityIdentityLimitations
                        else -> abilityLimitation.isNotEmpty() &&
                            it.globalCategory == HnsAbilityCategory.UNSUPPORTED_DAMAGE_RELEVANT &&
                            it.relevance == HnsAbilityRequestRelevance.UNKNOWN
                    }
                }
                .map(::Ability)
            val conditionalAbilities = if (abilityConditionLimitations.isNotEmpty()) {
                verdict.hnsAbilityDecisions
                    .filter {
                        it.globalCategory == HnsAbilityCategory.MODELLED_HNS_CONDITIONAL &&
                            it.relevance == HnsAbilityRequestRelevance.UNKNOWN
                    }
                    .map(::Ability)
            } else {
                emptyList()
            }
            val abilities = unsupportedAbilities + conditionalAbilities
            if (abilityLimitation.isNotEmpty() && abilities.isEmpty()) {
                mechanics += Mechanic("Ability effect not modelled", abilityLimitation)
            }
            if (abilityConditionLimitations.isNotEmpty() && conditionalAbilities.isEmpty()) {
                mechanics += Mechanic("Ability condition not verified", abilityConditionLimitations)
            }
            if (abilityIdentityLimitations.isNotEmpty() && abilities.isEmpty()) {
                mechanics += Mechanic("Ability identity/capability not authoritative", abilityIdentityLimitations)
            }
            val itemLimitation = take(setOf(CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED))
            val itemIdentityLimitations = take(setOf(CalcLimitation.HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE))
            val itemClassificationLimitations = take(setOf(CalcLimitation.HNS_ITEM_EFFECT_UNCLASSIFIED))
            // As with abilities, only UNKNOWN decisions are blockers for the soft item code.
            val items = verdict.hnsItemDecisions
                .filter {
                    when {
                        it.globalCategory == HnsItemCategory.UNCLASSIFIED ->
                            CalcLimitation.HNS_ITEM_EFFECT_UNCLASSIFIED in itemClassificationLimitations
                        else -> itemLimitation.isNotEmpty() &&
                            it.globalCategory == HnsItemCategory.UNSUPPORTED_DAMAGE_RELEVANT &&
                            it.relevance == HnsItemRequestRelevance.UNKNOWN
                    }
                }
                .map(::Item)
            if (itemLimitation.isNotEmpty() && items.isEmpty()) {
                mechanics += Mechanic("Item effect not modelled", itemLimitation)
            }
            if (itemIdentityLimitations.isNotEmpty() && items.isEmpty()) {
                mechanics += Mechanic("Item identity not authoritative", itemIdentityLimitations)
            }
            if (itemClassificationLimitations.isNotEmpty() && items.isEmpty()) {
                mechanics += Mechanic("Item capability not classified", itemClassificationLimitations)
            }
            take(
                setOf(
                    CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED,
                    CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED
                )
            ).takeIf { it.isNotEmpty() }?.let { mechanics += Mechanic("Move effect not modelled", it) }
            take(setOf(CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN))
                .takeIf { it.isNotEmpty() }?.let { mechanics += Mechanic("Semi-invulnerable state unknown", it) }
            take(setOf(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED))
                .takeIf { it.isNotEmpty() }?.let { mechanics += Mechanic("Semi-invulnerable target not supported", it) }
            take(setOf(CalcLimitation.HNS_DAMP_BLOCKS_EXPLOSION))
                .takeIf { it.isNotEmpty() }?.let { mechanics += Mechanic("Damp prevents this move from executing", it) }
            take(setOf(CalcLimitation.HNS_EXPLOSION_EXECUTION_UNKNOWN))
                .takeIf { it.isNotEmpty() }?.let { mechanics += Mechanic("Explosion execution authority unknown", it) }
            if (blocking.isNotEmpty()) {
                mechanics += Mechanic("Damage interaction not modelled", blocking.toList())
            }

            val all = states + fields + abilities + items + mechanics
            return all.ifEmpty {
                if (requestBlockers.isEmpty()) emptyList()
                else listOf(Mechanic("Damage interaction not modelled", requestBlockers))
            }
        }

        /** The compact one-line reason: the only blocker's headline, or a typed count. */
        fun headline(blockers: List<DamageBlockerPresentation>): String? = when {
            blockers.isEmpty() -> null
            blockers.size == 1 -> blockers.single().headline
            blockers.all { it is Ability } -> "${blockers.size} ability blockers"
            blockers.all { it is Item } -> "${blockers.size} item blockers"
            blockers.all { it is Field } -> "${blockers.size} field blockers"
            else -> "${blockers.size} blockers"
        }

        /**
         * The lines shown under the headline. A multi-blocker list gets one line per blocker (field
         * lines drop their `Field:` prefix when every blocker is a field condition). A single field
         * blocker still gets its line, so the observed mask is always on screen.
         */
        fun detailLines(blockers: List<DamageBlockerPresentation>): List<String> = when {
            blockers.size == 1 -> listOfNotNull((blockers.single() as? Field)?.detail)
            blockers.all { it is Field } -> blockers.map { (it as Field).condition }
            else -> blockers.map { it.detail }
        }

        /** The complete move-card text for a refusal with these blockers. */
        fun unavailableText(blockers: List<DamageBlockerPresentation>, fallbackReason: String?): String {
            val headline = headline(blockers) ?: fallbackReason
            val lines = detailLines(blockers)
            return (listOf("Damage unavailable" + headline?.let { " · $it" }.orEmpty()) + lines).joinToString("\n")
        }
    }
}

/**
 * This presentation with every foe item and ability the player hasn't seen taken out of its text.
 *
 * [MovePresentation]s are built from the full live reading; anything shown to the player goes
 * through here first. [intel] is null when nothing about the foe has been revealed.
 */
fun MovePresentation.spoilerSafe(intel: FoeIntel?): MovePresentation {
    // Only the H&S path names items and abilities, and it always reports its support level.
    if (calculatorSupport == null) return this
    val item = intel?.item
    val abilityId = intel?.abilityId
    fun hides(decision: HnsAbilityRequestDecision): Boolean =
        decision.side == HnsAbilitySide.DEFENDER && (abilityId == null || decision.abilityId != abilityId)
    fun hides(decision: HnsItemRequestDecision): Boolean =
        decision.side == HnsItemSide.DEFENDER && (item?.held != true || decision.itemId != item.itemId)
    fun hides(entry: DamageBlockerPresentation): Boolean = when (entry) {
        is DamageBlockerPresentation.Ability -> hides(entry.decision)
        is DamageBlockerPresentation.Item -> hides(entry.decision)
        // Names Damp without saying whose it is.
        is DamageBlockerPresentation.Mechanic ->
            abilityId == null && CalcLimitation.HNS_DAMP_BLOCKS_EXPLOSION in entry.limitations
        else -> false
    }

    val shownBlockers = damageBlockers.filterNot { hides(it) }
    val anyHidden = shownBlockers.size != damageBlockers.size
    // The same words any other unmodelled interaction gets.
    val blockers = if (anyHidden) {
        shownBlockers + DamageBlockerPresentation.Mechanic("Damage interaction not modelled", emptyList())
    } else {
        damageBlockers
    }
    val caveats = damageIgnoredMechanics.filterNot { hides(it) }
    val notRevealed = DamageBlockerPresentation.FoeNotRevealed(item = item == null, ability = abilityId == null)
        .takeIf { damageConfidence == DamageConfidence.ESTIMATE && (it.item || it.ability) }
    return copy(
        damageAbilityBlockers = damageAbilityBlockers.filterNot { hides(it) },
        damageItemBlockers = damageItemBlockers.filterNot { hides(it) },
        damageBlockers = blockers,
        damageIgnoredMechanics = caveats + listOfNotNull(notRevealed),
        damageUnavailableReason = if (anyHidden) DamageBlockerPresentation.headline(blockers) else damageUnavailableReason
    )
}
