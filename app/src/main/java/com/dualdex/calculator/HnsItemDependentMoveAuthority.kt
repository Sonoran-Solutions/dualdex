package com.dualdex.calculator

import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.Hns205ItemMoveOperands
import com.dualdex.pokemon.hns.Hns205SpeciesMechanics
import com.dualdex.pokemon.hns.HnsItemRegistry
import com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry

/**
 * Request-local operands of the H&S 2.0.5 moves whose damage reads the current held item: Knock Off,
 * Acrobatics, Natural Gift, Fling, Poltergeist, Judgment, Techno Blast and Multi-Attack.
 *
 * The static C3 audit keeps every item-dependent move refused. [resolve] clears exactly one
 * request, and only when each item operand its pinned branch reads was observed in battle
 * (`gBattleMons[].item`, never party storage or manual input). Anything unread or out of the pinned
 * tables returns null and stays refused. An item state that is observed and makes the move fail
 * resolves with [Resolution.fails], which the engine shows as an exact 0 with its reason.
 */
internal object HnsItemDependentMoveAuthority {
    const val MOVE_KNOCK_OFF = 282
    const val MOVE_NATURAL_GIFT = 363
    const val MOVE_FLING = 374
    const val MOVE_JUDGMENT = 449
    const val MOVE_ACROBATICS = 512
    const val MOVE_TECHNO_BLAST = 546
    const val MOVE_MULTI_ATTACK = 672
    const val MOVE_POLTERGEIST = 737

    /** `EFFECT_CHANGE_TYPE_ON_ITEM`: the effective hold effect that gives each move its item's type. */
    val typeItemHoldEffects: Map<Int, String> = mapOf(
        MOVE_JUDGMENT to "HOLD_EFFECT_PLATE",
        MOVE_TECHNO_BLAST to "HOLD_EFFECT_DRIVE",
        MOVE_MULTI_ATTACK to "HOLD_EFFECT_MEMORY"
    )

    private const val OGERPON_BASE_SPECIES = 1416

    /**
     * [basePower] is `CalcMoveBasePower` before the Acrobatics gem case, which also needs the
     * effective move type and is applied by [basePower]. [type] is set only for Natural Gift and
     * the [typeItemHoldEffects] moves. [fails] means the observed item state makes the move do nothing.
     */
    data class Resolution(
        val moveId: Int,
        val basePower: Int,
        val type: PokemonType? = null,
        val knockOffBoost: Boolean = false,
        val fails: Boolean = false
    )

    fun isCandidate(moveId: Int?): Boolean = moveId == MOVE_KNOCK_OFF || moveId == MOVE_NATURAL_GIFT ||
        moveId == MOVE_FLING || moveId == MOVE_ACROBATICS || moveId == MOVE_POLTERGEIST ||
        moveId in typeItemHoldEffects

    /** The registry's static selected-strike verdict, or a resolved item-dependent request. */
    fun isSelectedStrike(request: DamageCalculationRequest, moveId: Int): Boolean =
        HnsMoveMechanicsRegistry.classify(moveId).category.isSupportedSelectedStrike ||
            resolve(request, moveId) != null

    fun resolve(request: DamageCalculationRequest, moveId: Int): Resolution? {
        if (!isCandidate(moveId) || request.typeSystem != "hns_2_0_5") return null
        val live = request.hnsLiveBattleState ?: return null
        if (request.field.gameType != CalcGameTypes.SINGLES || live.observedBattlersCount != 2 ||
            live.defenderSemiInvulnerableState != 0
        ) return null
        val power = HeartAndSoul205DataPack.getMove(moveId)?.power ?: return null
        return when (moveId) {
            MOVE_KNOCK_OFF -> removable(
                item = battleItem(request.defender) ?: return null,
                holderSpecies = live.defenderSpeciesId,
                otherSpecies = live.attackerSpeciesId
            )?.let { Resolution(moveId, power, knockOffBoost = it) }
            MOVE_ACROBATICS -> {
                val item = battleItem(request.attacker) ?: return null
                if (HnsHoldEffectAuthority.forRequest(request, HnsItemSide.ATTACKER).state == HnsHoldEffectState.UNKNOWN)
                    return null
                Resolution(moveId, if (item == 0) power * 2 else power)
            }
            // CancelerMoveEffectFailureTarget: only an empty item slot makes Poltergeist fail.
            MOVE_POLTERGEIST -> battleItem(request.defender)?.let { Resolution(moveId, power, fails = it == 0) }
            in typeItemHoldEffects -> {
                val item = battleItem(request.attacker) ?: return null
                val hold = HnsHoldEffectAuthority.forRequest(request, HnsItemSide.ATTACKER)
                if (hold.state == HnsHoldEffectState.UNKNOWN) return null
                if (hold.effectiveHoldEffect != typeItemHoldEffects[moveId])
                    return Resolution(moveId, power, type = PokemonType.NORMAL)
                val type = Hns205ItemMoveOperands.typeByItemId[item]?.let(PokemonType::fromString) ?: return null
                // The item's type bypasses sFairyMoveAltTypes; with Fairy disabled it is unproven.
                if (type == PokemonType.FAIRY && request.hnsRuntimeRules?.fairyTypesEnabled != true) return null
                Resolution(moveId, power, type = type)
            }
            MOVE_NATURAL_GIFT -> {
                // GetDynamicMoveType reads the raw berry (src/battle_main.c:6327), so a berry Klutz, Embargo or
                // Magic Room blocks still sets the type of the failed move; any other item leaves it Normal.
                val fails = noUsableItem(request)
                val gift = Hns205ItemMoveOperands.naturalGiftById[
                    (if (fails) battleItem(request.attacker) else usableAttackerItem(request)) ?: return null]
                    ?: return if (fails) Resolution(moveId, 0, type = PokemonType.NORMAL, fails = true) else null
                val type = PokemonType.fromString(gift.type) ?: return null
                // The table type bypasses sFairyMoveAltTypes; with Fairy disabled it is unproven.
                if (type == PokemonType.FAIRY && request.hnsRuntimeRules?.fairyTypesEnabled != true) return null
                Resolution(moveId, if (fails) 0 else gift.power, type = type, fails = fails)
            }
            else -> {
                if (noUsableItem(request)) return Resolution(moveId, 0, fails = true)
                val item = usableAttackerItem(request) ?: return null
                val flingPower = Hns205ItemMoveOperands.flingPowerById[item] ?: return null
                if (removable(item, live.attackerSpeciesId, live.attackerSpeciesId) != true) return null
                Resolution(moveId, flingPower)
            }
        }
    }

    /**
     * Final `CalcMoveBasePower` integer, including Acrobatics' matching-gem doubling: the gem is
     * consumed after damage, so the engine tests `gemBoost` instead of an empty item slot.
     */
    fun basePower(request: DamageCalculationRequest, moveId: Int, effectiveType: PokemonType?): Int? {
        val resolution = resolve(request, moveId) ?: return null
        if (moveId != MOVE_ACROBATICS || request.attacker.itemId == 0) return resolution.basePower
        val hold = HnsHoldEffectAuthority.forRequest(request, HnsItemSide.ATTACKER)
        if (hold.effectiveHoldEffect != "HOLD_EFFECT_GEMS") return resolution.basePower
        val gemType = request.attacker.itemId?.let(HnsItemRegistry::itemTypeName)?.let(PokemonType::fromString) ?: return null
        if (effectiveType == null) return null
        return if (gemType == effectiveType) resolution.basePower * 2 else resolution.basePower
    }

    private fun battleItem(input: CalcPokemonInput): Int? = input.itemId?.takeIf {
        input.itemProvenance == CalcItemProvenance.BATTLE_EFFECTIVE && !input.itemOutOfDomain &&
            HnsItemRegistry.isInDomain(it)
    }

    /** Fling and Natural Gift both fail under Klutz, Embargo and Magic Room, or with no item. */
    private fun usableAttackerItem(request: DamageCalculationRequest): Int? {
        val item = battleItem(request.attacker)?.takeIf { it != 0 } ?: return null
        return item.takeIf {
            HnsHoldEffectAuthority.forRequest(request, HnsItemSide.ATTACKER).state == HnsHoldEffectState.ACTIVE_EXACT
        }
    }

    /** An observed empty slot, or an item whose observed Klutz, Embargo or Magic Room blocks its use. */
    private fun noUsableItem(request: DamageCalculationRequest): Boolean {
        val item = battleItem(request.attacker) ?: return false
        return item == 0 ||
            HnsHoldEffectAuthority.forRequest(request, HnsItemSide.ATTACKER).state == HnsHoldEffectState.SUPPRESSED_NONE
    }

    /** `item != ITEM_NONE && CanBattlerGetOrLoseItem(holder, other, item)`; null when undecidable. */
    private fun removable(item: Int, holderSpecies: Int?, otherSpecies: Int?): Boolean? {
        val table = Hns205ItemMoveOperands
        if (item == 0 || item in table.neverRemovableItemIds) return false
        val holderBase = Hns205SpeciesMechanics.baseSpeciesId(holderSpecies) ?: return null
        val other = otherSpecies ?: return null
        return !(item in table.formChangeItemIdsBySpecies[holderSpecies].orEmpty() ||
            item in table.boosterEnergyItemIds &&
            (holderSpecies in table.paradoxSpeciesIds || other in table.paradoxSpeciesIds) ||
            item in table.ogerponMaskItemIds && holderBase == OGERPON_BASE_SPECIES)
    }
}
