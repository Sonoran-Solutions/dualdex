package com.dualdex.calculator

import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.Hns205ItemMoveOperands
import com.dualdex.pokemon.hns.Hns205SpeciesMechanics
import com.dualdex.pokemon.hns.HnsItemRegistry
import com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry

/**
 * Request-local operands of the four H&S 2.0.5 moves whose damage reads the current held item:
 * Knock Off, Acrobatics, Natural Gift and Fling.
 *
 * The static C3 audit keeps every item-dependent move refused. [resolve] clears exactly one
 * request, and only when each item operand its pinned branch reads was observed in battle
 * (`gBattleMons[].item`, never party storage or manual input). Anything unread, out of the pinned
 * tables, or that makes the move fail in the engine returns null and stays refused. Poltergeist,
 * Judgment, Techno Blast and Multi-Attack have no resolution here.
 */
internal object HnsItemDependentMoveAuthority {
    const val MOVE_KNOCK_OFF = 282
    const val MOVE_NATURAL_GIFT = 363
    const val MOVE_FLING = 374
    const val MOVE_ACROBATICS = 512

    private const val OGERPON_BASE_SPECIES = 1416

    /**
     * [basePower] is `CalcMoveBasePower` before the Acrobatics gem case, which also needs the
     * effective move type and is applied by [basePower]. [type] is set only for Natural Gift.
     */
    data class Resolution(
        val moveId: Int,
        val basePower: Int,
        val type: PokemonType? = null,
        val knockOffBoost: Boolean = false
    )

    fun isCandidate(moveId: Int?): Boolean = moveId == MOVE_KNOCK_OFF || moveId == MOVE_NATURAL_GIFT ||
        moveId == MOVE_FLING || moveId == MOVE_ACROBATICS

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
            MOVE_NATURAL_GIFT -> {
                val gift = Hns205ItemMoveOperands.naturalGiftById[usableAttackerItem(request) ?: return null] ?: return null
                val type = PokemonType.fromString(gift.type) ?: return null
                // The table type bypasses sFairyMoveAltTypes; with Fairy disabled it is unproven.
                if (type == PokemonType.FAIRY && request.hnsRuntimeRules?.fairyTypesEnabled != true) return null
                Resolution(moveId, gift.power, type = type)
            }
            else -> {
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
