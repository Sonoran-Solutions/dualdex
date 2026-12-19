package com.dualdex.calculator

import com.dualdex.pokemon.ItemDatabase

/**
 * Authoritative Gen III numeric ability/item/weather resolution for [CalcRuleset.VANILLA_GEN3]
 * live in-battle Singles forecasts.
 *
 * Keeps `ABILITY_NONE (0)` mapped to `"(other)"` so `@smogon/calc` never substitutes
 * `species.abilities[0]` when a battler has no active ability, and fails closed (`null`) on any
 * out-of-domain ability (`!in 0..77`), unknown item ID, or e-Reader programmable `Enigma Berry`.
 */
object VanillaGen3CalcInputs {

    /**
     * Exact Gen III ability table (`include/constants/abilities.h`, `ABILITIES_COUNT = 78`).
     * Index `0` (`ABILITY_NONE`) maps to `"(other)"`.
     */
    private val GEN3_ABILITY_NAMES: List<String> = listOf(
        "(other)",
        "Stench",
        "Drizzle",
        "Speed Boost",
        "Battle Armor",
        "Sturdy",
        "Damp",
        "Limber",
        "Sand Veil",
        "Static",
        "Volt Absorb",
        "Water Absorb",
        "Oblivious",
        "Cloud Nine",
        "Compound Eyes",
        "Insomnia",
        "Color Change",
        "Immunity",
        "Flash Fire",
        "Shield Dust",
        "Own Tempo",
        "Suction Cups",
        "Intimidate",
        "Shadow Tag",
        "Rough Skin",
        "Wonder Guard",
        "Levitate",
        "Effect Spore",
        "Synchronize",
        "Clear Body",
        "Natural Cure",
        "Lightning Rod",
        "Serene Grace",
        "Swift Swim",
        "Chlorophyll",
        "Illuminate",
        "Trace",
        "Huge Power",
        "Poison Point",
        "Inner Focus",
        "Magma Armor",
        "Water Veil",
        "Magnet Pull",
        "Soundproof",
        "Rain Dish",
        "Sand Stream",
        "Pressure",
        "Thick Fat",
        "Early Bird",
        "Flame Body",
        "Run Away",
        "Keen Eye",
        "Hyper Cutter",
        "Pickup",
        "Truant",
        "Hustle",
        "Cute Charm",
        "Plus",
        "Minus",
        "Forecast",
        "Sticky Hold",
        "Shed Skin",
        "Guts",
        "Marvel Scale",
        "Liquid Ooze",
        "Overgrow",
        "Blaze",
        "Torrent",
        "Swarm",
        "Rock Head",
        "Drought",
        "Arena Trap",
        "Vital Spirit",
        "White Smoke",
        "Pure Power",
        "Shell Armor",
        "Cacophony",
        "Air Lock"
    )

    private const val ITEM_ENIGMA_BERRY = 175
    private const val ITEM_NEVER_MELT_ICE = 212
    private const val MAX_VANILLA_ITEM_ID = 376

    fun resolveAbilityName(abilityId: Int): String? =
        GEN3_ABILITY_NAMES.getOrNull(abilityId)

    /**
     * True when [itemId] is `0` (no held item) or a known non-e-Reader vanilla Gen III item (`1..376`).
     * Refuses `ITEM_ENIGMA_BERRY` (175) because e-Reader berries carry programmable per-save hold
     * effects, and refuses `> 376` so [ItemDatabase.get] never falls through into `expansionMap`.
     */
    fun isKnownItemId(itemId: Int): Boolean {
        if (itemId == 0) return true
        if (itemId !in 1..MAX_VANILLA_ITEM_ID || itemId == ITEM_ENIGMA_BERRY) return false
        val info = ItemDatabase.get(itemId, isExpansion = false)
        return !info.name.startsWith("Item #")
    }

    fun resolveItemName(itemId: Int): String? {
        if (!isKnownItemId(itemId) || itemId == 0) return null
        if (itemId == ITEM_NEVER_MELT_ICE) return "Never-Melt Ice"
        return ItemDatabase.get(itemId, isExpansion = false).name
    }
}
