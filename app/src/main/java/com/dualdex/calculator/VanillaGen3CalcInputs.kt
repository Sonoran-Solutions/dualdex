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

/**
 * Generation III badge stat boosts for the five retail games: which badge raises which stat, and in
 * which battles.
 *
 * Source (pinned decompilations; see `docs/VANILLA_CALCULATOR_EVIDENCE.md` §2.4):
 *  - `pret/pokeemerald src/pokemon.c:3161-3168` and `ShouldGetStatBadgeBoost` (`:3407`);
 *  - `pret/pokefirered src/pokemon.c:2381` and `:2440-2447`;
 *  - `pret/pokeruby src/calculate_base_damage.c:82-92` (`BADGE_BOOST`) and `:146-149`.
 *
 * In every game a boost is the truncating `(110 * stat) / 100`, applies only to the player's side,
 * and `gBattleMons` does not already contain it. Badge masks are `TrainerCardSnapshot.badgeBits`:
 * bit `n` is the `n + 1`th badge flag, counted from [Table.firstBadgeFlag].
 *
 * Emerald Legacy (11) and Emerald Kaizo (12) are deliberately absent. Legacy's engine adds sandstorm
 * and hail defensive boosts at the same step and Kaizo has no pinned source, so both fail closed.
 */
object VanillaBadgeBoosts {

    /** The battle's relevance to badge boosts. Anything not observed to be one of the first two is [OTHER]. */
    enum class BattleKind {
        WILD,

        /** An ordinary in-game trainer: not link, e-Reader, Battle Tower/Frontier or secret base. */
        TRAINER,

        /** Unknown or special. The games' exemptions differ here, so it always fails closed. */
        OTHER
    }

    /**
     * One game's badge table. [firstBadgeFlag] is `FLAG_BADGE01_GET`.
     *
     * [damageBoostNeedsTrainerBattle] is the Ruby/Sapphire rule: `BADGE_BOOST` also requires
     * `BATTLE_TYPE_TRAINER`, so Attack, Defense, Sp. Atk and Sp. Def are never boosted against wild
     * Pokémon there. The Speed boost has no such requirement in any game.
     */
    data class Table(
        val firstBadgeFlag: Int,
        val attackBadge: String,
        val speedBadge: String,
        val defenseBadge: String,
        val specialBadge: String,
        val damageBoostNeedsTrainerBattle: Boolean
    )

    /** Badge bits are at the same positions in all five games: badges 1, 3, 5 and 7. */
    const val ATTACK_BIT = 1 shl 0
    const val SPEED_BIT = 1 shl 2
    const val DEFENSE_BIT = 1 shl 4
    const val SPECIAL_BIT = 1 shl 6
    private val VALID_MASKS = 0..0xFF

    private fun kanto() = Table(0x820, "Boulder", "Thunder", "Soul", "Volcano", damageBoostNeedsTrainerBattle = false)

    private fun hoenn(firstBadgeFlag: Int, needsTrainer: Boolean) =
        Table(firstBadgeFlag, "Stone", "Dynamo", "Balance", "Mind", needsTrainer)

    private val TABLES: Map<Int, Table> = mapOf(
        1 to hoenn(0x867, needsTrainer = false), // Emerald
        2 to kanto(), // FireRed
        3 to kanto(), // LeafGreen
        4 to hoenn(0x807, needsTrainer = true), // Ruby
        5 to hoenn(0x807, needsTrainer = true) // Sapphire
    )

    /** Null for every game without pinned badge evidence. */
    fun tableFor(gameId: Int): Table? = TABLES[gameId]

    /**
     * Every boost [badgeMask] grants, with no battle-context rule applied. Null when [gameId] has no
     * table or [badgeMask] is not an 8-badge mask.
     *
     * The games apply the Speed boost after weather and stat stages, so `speed` here is the
     * cartridge's value only for a battler with neither. No Generation III damage formula reads it.
     */
    fun applyGen3BadgeBoosts(rawStats: CalcRawStats, badgeMask: Int, gameId: Int): CalcRawStats? {
        if (tableFor(gameId) == null || badgeMask !in VALID_MASKS) return null
        fun boost(stat: Int, bit: Int) = if (badgeMask and bit != 0) boosted(stat) else stat
        return CalcRawStats(
            attack = boost(rawStats.attack, ATTACK_BIT),
            defense = boost(rawStats.defense, DEFENSE_BIT),
            speed = boost(rawStats.speed, SPEED_BIT),
            spAttack = boost(rawStats.spAttack, SPECIAL_BIT),
            spDefense = boost(rawStats.spDefense, SPECIAL_BIT)
        )
    }

    /**
     * The player battler's exact pre-stage stats, ready to replace its raw stats in a live request.
     * Never call this for the opposing side, which is never boosted.
     *
     * Null means the boost is not established and [CalcLimitation.VANILLA_LIVE_BADGE_BOOST_UNREAD]
     * must stay on the request. That is the answer for a null [observedBadgeMask] (badges not read;
     * an observed badgeless save is `0`), an invalid mask, a game without a table, and
     * [BattleKind.OTHER].
     *
     * Set [attackDoubledByAbility] when the player attacks physically with Huge Power or Pure Power.
     * The cartridge doubles Attack before the badge boost and the calculator doubles it afterwards, so
     * a pre-boosted stat reproduces the cartridge only when both orders truncate alike; otherwise this
     * returns null.
     */
    fun resolveForPlayer(
        rawStats: CalcRawStats,
        observedBadgeMask: Int?,
        gameId: Int,
        battleKind: BattleKind,
        attackDoubledByAbility: Boolean = false
    ): CalcRawStats? {
        val table = tableFor(gameId) ?: return null
        if (observedBadgeMask == null || battleKind == BattleKind.OTHER) return null
        val all = applyGen3BadgeBoosts(rawStats, observedBadgeMask, gameId) ?: return null
        if (table.damageBoostNeedsTrainerBattle && battleKind != BattleKind.TRAINER) {
            return rawStats.copy(speed = all.speed)
        }
        if (attackDoubledByAbility && observedBadgeMask and ATTACK_BIT != 0 &&
            all.attack * 2 != boosted(rawStats.attack * 2)
        ) {
            return null
        }
        return all
    }

    private fun boosted(stat: Int): Int = (stat * 110) / 100
}
