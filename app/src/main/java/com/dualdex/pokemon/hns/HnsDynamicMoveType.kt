package com.dualdex.pokemon.hns

import com.dualdex.pokemon.PokemonType

/**
 * Move types that H&S 2.0.5 takes from an exact species row or the held item, as in
 * `GetDynamicMoveType` (`src/battle_main.c:6176`, commit `1f42b74dff`).
 *
 * Only rules decidable from a party record are here. Weather, terrain and gimmick rules need live
 * battle state.
 */
object HnsDynamicMoveType {
    private const val NATURAL_GIFT = 363
    private const val AURA_WHEEL = 711
    private const val TERA_STARSTORM = 834
    private const val MORPEKO_HANGRY = 1226
    private const val TERAPAGOS_STELLAR = 1433

    /** `EFFECT_CHANGE_TYPE_ON_ITEM` moves and the hold effect each one requires. */
    private val holdEffectByMove = mapOf(
        449 to "HOLD_EFFECT_PLATE", // Judgment
        546 to "HOLD_EFFECT_DRIVE", // Techno Blast
        672 to "HOLD_EFFECT_MEMORY" // Multi-Attack
    )

    private val driveTypes = mapOf(
        "ITEM_DOUSE_DRIVE" to PokemonType.WATER,
        "ITEM_SHOCK_DRIVE" to PokemonType.ELECTRIC,
        "ITEM_BURN_DRIVE" to PokemonType.FIRE,
        "ITEM_CHILL_DRIVE" to PokemonType.ICE
    )

    /**
     * The type [heldItem] gives [moveId], or `null` when it gives none. Natural Gift then fails; the
     * other moves keep their own type.
     */
    fun fromHeldItem(moveId: Int, heldItem: Int): PokemonType? {
        if (moveId == NATURAL_GIFT) return HeartAndSoul205DataPack.naturalGiftType(heldItem)
        val required = holdEffectByMove[moveId] ?: return null
        val item = Hns205ItemCatalogue.get(heldItem)?.takeIf { it.holdEffect == required } ?: return null
        return when (required) {
            "HOLD_EFFECT_PLATE" -> PokemonType.fromString(HnsItemRegistry.itemTypeName(heldItem))
            "HOLD_EFFECT_DRIVE" -> driveTypes[item.canonicalSymbol]
            // Every ITEM_<TYPE>_MEMORY has the matching TYPE_<TYPE> as its secondaryId.
            else -> PokemonType.fromString(item.canonicalSymbol.removePrefix("ITEM_").removeSuffix("_MEMORY"))
        }
    }

    /** The type the exact species row gives [moveId], or `null` when the move keeps its own type. */
    fun fromSpecies(moveId: Int, speciesId: Int): PokemonType? = when {
        moveId == AURA_WHEEL && speciesId == MORPEKO_HANGRY -> PokemonType.DARK
        moveId == TERA_STARSTORM && speciesId == TERAPAGOS_STELLAR -> PokemonType.STELLAR
        else -> null
    }
}
