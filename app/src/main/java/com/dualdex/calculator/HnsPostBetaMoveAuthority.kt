package com.dualdex.calculator

import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HnsFieldState
import com.dualdex.pokemon.hns.HnsFieldStatus
import com.dualdex.pokemon.hns.HnsMoveMechanicsCategory
import com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry

/**
 * Source-backed fail-closed policy and arithmetic authority for H&S 2.0.5 post-beta move families.
 *
 * Covers the 23 newly admitted Singles moves (422 -> 445 total admitted H&S moves):
 *  - Wave 1 (+14 moves):
 *    - Fixed & level-based damage: Sonic Boom (49), Seismic Toss (69), Dragon Rage (82),
 *      Night Shade (101), Super Fang (162).
 *    - HP-ratio scaled base power: Flail (175), Reversal (179), Eruption (284), Water Spout (323).
 *    - Situational / conditional hits: Pursuit (228), Assurance (372), Last Resort (387),
 *      Sucker Punch (389).
 *    - Rapid-Spin family expansion: Mortal Spin (794).
 *  - Wave 2 (+9 moves):
 *    - Weight-scaled base power: Low Kick (67), Grass Knot (447), Heavy Slam (484), Heat Crash (535).
 *    - Defense-swap Special moves: Psyshock (473), Psystrike (540), Secret Sword (548).
 *    - Cross-stat Attack moves: Foul Play (492), Body Press (704).
 *
 *  - Wave 4 (+23 moves; the four item-dependent ones live in [HnsItemDependentMoveAuthority]):
 *    - Always-critical hits: Storm Throw (480), Frost Breath (524), Wicked Blow (745), Flower Trick (798).
 *    - Scope-caveated hits: Future Sight (248), Focus Punch (264), Doom Desire (353).
 *    - Observed live condition, type or power: Dream Eater (138), Snore (173), Return (216),
 *      Frustration (218), Hidden Power (237), Weather Ball (311), Trump Card (376),
 *      Punishment (386), Sky Drop (507), Burn Up (645), Raging Bull (801), Double Shock (818).
 *
 *  - Wave 5 (+5 moves): one-hit KOs Guillotine (12), Horn Drill (32), Fissure (90), Sheer Cold (329),
 *    and Psywave (149), all from `DoFixedDamageMoveCalc`.
 *
 *  - Wave 6 (+18 moves; the four item-dependent ones live in [HnsItemDependentMoveAuthority]):
 *    - Observed counters and timers: Fury Cutter (210), Spit Up (255), Echoed Voice (497), Retaliate (514),
 *      Stomping Tantrum (661), Rage Fist (815), Temper Flare (843).
 *    - Power rolled on use, every tier listed: Present (217), Magnitude (222).
 *    - Growing strikes: Triple Kick (167), Triple Axel (741), sequenced by [HnsRepeatedStrikeAuthority].
 *    - Ordinary hits: Thief (168), Chloroblast (763), and Lash Out (736) at its undoubled power, because
 *      `lashOutAffected` can only become true during the turn.
 *
 * Counter (68), Mirror Coat (243), and Metal Burst (368) remain explicitly deferred/refused because
 * they require live incoming damage taken earlier in the turn, which is absent at the pre-action menu.
 */
internal object HnsPostBetaMoveAuthority {
    const val MOVE_RAZOR_WIND = 13
    const val MOVE_JUMP_KICK = 26
    const val MOVE_SONIC_BOOM = 49
    const val MOVE_LOW_KICK = 67
    const val MOVE_SEISMIC_TOSS = 69
    const val MOVE_SOLAR_BEAM = 76
    const val MOVE_DRAGON_RAGE = 82
    const val MOVE_NIGHT_SHADE = 101
    const val MOVE_SKULL_BASH = 130
    const val MOVE_DREAM_EATER = 138
    const val MOVE_HIGH_JUMP_KICK = 136
    const val MOVE_PSYWAVE = 149
    const val MOVE_SKY_ATTACK = 143
    const val MOVE_SUPER_FANG = 162
    const val MOVE_SNORE = 173
    const val MOVE_FLAIL = 175
    const val MOVE_REVERSAL = 179
    const val MOVE_FALSE_SWIPE = 206
    const val MOVE_FURY_CUTTER = 210
    const val MOVE_RETURN = 216
    const val MOVE_PRESENT = 217
    const val MOVE_FRUSTRATION = 218
    const val MOVE_MAGNITUDE = 222
    const val MOVE_PURSUIT = 228
    const val MOVE_HIDDEN_POWER = 237
    const val MOVE_TWISTER = 239
    const val MOVE_FUTURE_SIGHT = 248
    const val MOVE_FAKE_OUT = 252
    const val MOVE_UPROAR = 253
    const val MOVE_SPIT_UP = 255
    const val MOVE_FACADE = 263
    const val MOVE_FOCUS_PUNCH = 264
    const val MOVE_REVENGE = 279
    const val MOVE_ENDEAVOR = 283
    const val MOVE_ERUPTION = 284
    const val MOVE_WEATHER_BALL = 311
    const val MOVE_WATER_SPOUT = 323
    const val MOVE_SKY_UPPERCUT = 327
    const val MOVE_DOOM_DESIRE = 353
    const val MOVE_PAYBACK = 371
    const val MOVE_ASSURANCE = 372
    const val MOVE_TRUMP_CARD = 376
    const val MOVE_WRING_OUT = 378
    const val MOVE_PUNISHMENT = 386
    const val MOVE_LAST_RESORT = 387
    const val MOVE_SUCKER_PUNCH = 389
    const val MOVE_AVALANCHE = 419
    const val MOVE_GRASS_KNOT = 447
    const val MOVE_CRUSH_GRIP = 462
    const val MOVE_PSYSHOCK = 473
    const val MOVE_SMACK_DOWN = 479
    const val MOVE_HEAVY_SLAM = 484
    const val MOVE_SYNCHRONOISE = 485
    const val MOVE_FOUL_PLAY = 492
    const val MOVE_ECHOED_VOICE = 497
    const val MOVE_CHIP_AWAY = 498
    const val MOVE_STORED_POWER = 500
    const val MOVE_SKY_DROP = 507
    const val MOVE_CIRCLE_THROW = 509
    const val MOVE_RETALIATE = 514
    const val MOVE_DRAGON_TAIL = 525
    const val MOVE_HEAT_CRASH = 535
    const val MOVE_PSYSTRIKE = 540
    const val MOVE_HURRICANE = 542
    const val MOVE_SECRET_SWORD = 548
    const val MOVE_FELL_STINGER = 565
    const val MOVE_FREEZE_DRY = 573
    const val MOVE_HOLD_BACK = 610
    const val MOVE_FIRST_IMPRESSION = 623
    const val MOVE_DARKEST_LARIAT = 626
    const val MOVE_SOLAR_BLADE = 632
    const val MOVE_POWER_TRIP = 644
    const val MOVE_BURN_UP = 645
    const val MOVE_STOMPING_TANTRUM = 661
    const val MOVE_BODY_PRESS = 704
    const val MOVE_METEOR_BEAM = 728
    const val MOVE_LASH_OUT = 736
    const val MOVE_STONE_AXE = 758
    const val MOVE_CEASELESS_EDGE = 773
    const val MOVE_MORTAL_SPIN = 794
    const val MOVE_RAGING_BULL = 801
    const val MOVE_RAGE_FIST = 815
    const val MOVE_DOUBLE_SHOCK = 818
    const val MOVE_TEMPER_FLARE = 843
    const val MOVE_SUPERCELL_SLAM = 844

    /**
     * The 7 admitted B_UPDATED_MOVE_FLAGS = GEN_LATEST minimizeDoubleDamage=TRUE move IDs
     * (Flying Press 560 and Z-move Malicious Moonsault are also flagged in moves_info.h and remain unadmitted).
     */
    val minimizeDoubleDamageMoveIds: Set<Int> = setOf(23, 34, 407, 484, 535, 537, 844)

    /** Post-beta positive-priority moves subject to Psychic Terrain grounded-target blocking. */
    val postBetaPriorityMoveIds: Set<Int> = setOf(MOVE_FAKE_OUT, MOVE_SUCKER_PUNCH, MOVE_FIRST_IMPRESSION)

    /** Pinned EFFECT_RECOIL_IF_MISS move IDs boosted x1.2 by Reckless (src/battle_util.c:6668). */
    val recoilIfMissMoveIds: Set<Int> = setOf(MOVE_JUMP_KICK, MOVE_HIGH_JUMP_KICK, MOVE_SUPERCELL_SLAM)

    private const val ABILITY_HEAVY_METAL = 134
    private const val ABILITY_LIGHT_METAL = 135
    private const val ITEM_FLOAT_STONE = 495
    private const val ABILITY_BATTLE_ARMOR = 4
    private const val ABILITY_CLOUD_NINE = 13
    private const val ABILITY_PRESSURE = 46
    private const val ABILITY_SHELL_ARMOR = 75
    private const val ABILITY_AIR_LOCK = 76
    private const val ABILITY_TRIAGE = 205

    /** `src/data/pokemon/species_info`: Paldean Tauros breed -> `GetSpeciesType(species, 1)`. */
    private val RAGING_BULL_TYPES = mapOf(
        1402 to PokemonType.FIGHTING, 1403 to PokemonType.FIRE, 1404 to PokemonType.WATER
    )

    /** `gTypesInfo` entries with `isHiddenPowerType`, in enum order. */
    private val HIDDEN_POWER_TYPES = listOf(
        PokemonType.FIGHTING, PokemonType.FLYING, PokemonType.POISON, PokemonType.GROUND,
        PokemonType.ROCK, PokemonType.BUG, PokemonType.GHOST, PokemonType.STEEL,
        PokemonType.FIRE, PokemonType.WATER, PokemonType.GRASS, PokemonType.ELECTRIC,
        PokemonType.PSYCHIC, PokemonType.ICE, PokemonType.DRAGON, PokemonType.DARK
    )

    /** Trump Card has 5 base PP, and PP Max raises it to 8. */
    private const val TRUMP_CARD_MAX_PP = 8

    /** `sTrumpCardPowerTable`, indexed by the PP left after this use's deduction. */
    private val TRUMP_CARD_POWER_TABLE = intArrayOf(200, 80, 60, 50, 40)

    private val postBetaCategories = setOf(
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FIXED_DAMAGE,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_HP_SCALED,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SITUATIONAL,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_MORTAL_SPIN,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_WEIGHT_SCALED,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_PSYSHOCK,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_CROSS_STAT_ATTACK,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_IGNORE_DEF_STAGES,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_TARGET_HP_SCALED,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FACADE,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SOLAR,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_CHARGE_PREVIEW,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EXACT_FORMULA,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ALWAYS_CRIT,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_LIVE_CONDITION,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RANDOM_POWER
    )

    private val singlesOnlyPostDamageMoveIds = setOf(168, 763) // Thief, Chloroblast

    private val doublesSelectedTargetCategories = setOf(
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FIXED_DAMAGE,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT
    )

    fun isPostBetaCategory(category: HnsMoveMechanicsCategory): Boolean =
        category in postBetaCategories

    fun isFixedDamageMove(moveId: Int?): Boolean =
        moveId != null && (moveId in HnsMoveMechanicsRegistry.fixedSingleHitFixedDamageMoveIds || moveId == MOVE_ENDEAVOR)

    fun isOhkoMove(moveId: Int?): Boolean = moveId != null && moveId in HnsMoveMechanicsRegistry.ohkoMoveIds

    fun isHpScaledMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitHpScaledMoveIds

    fun isTargetHpScaledMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitTargetHpScaledMoveIds

    fun isStoredPowerMove(moveId: Int?): Boolean =
        moveId == MOVE_STORED_POWER || moveId == MOVE_POWER_TRIP

    fun isIgnoreDefStagesMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitIgnoreDefStagesMoveIds

    fun isSituationalMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitSituationalMoveIds

    fun isMortalSpinMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitMortalSpinMoveIds

    fun isWeightScaledMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitWeightScaledMoveIds

    fun isWeightRatioMove(moveId: Int?): Boolean =
        moveId == MOVE_HEAVY_SLAM || moveId == MOVE_HEAT_CRASH

    fun isPsyshockMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitPsyshockMoveIds

    fun isCrossStatAttackMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitCrossStatAttackMoveIds

    /**
     * Selected-target hits whose Doubles strike is the Singles one plus the partner slots every
     * ordinary hit already takes from the live packet. Fixed damage reads no partner modifier at
     * all. Twister (spread) and Uproar (random target) are excluded by their pinned target class;
     * Thief and Chloroblast, like every other Wave 6 move, are Singles-only.
     */
    fun isDoublesSelectedTargetMove(moveId: Int?): Boolean = moveId != null &&
        moveId !in singlesOnlyPostDamageMoveIds &&
        HnsMoveMechanicsRegistry.classify(moveId).category in doublesSelectedTargetCategories &&
        com.dualdex.pokemon.hns.Hns205MoveEffects.targetClassByMoveId[moveId] ==
        com.dualdex.pokemon.hns.Hns205MoveEffects.SpreadTargetClass.TARGET_SELECTED

    fun isAlwaysCritMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitAlwaysCritMoveIds

    /** Live-condition moves whose `CalcMoveBasePower` integer differs from the pinned power. */
    fun isLivePowerMove(moveId: Int?): Boolean = isBoundaryPowerMove(moveId) ||
        moveId == MOVE_WEATHER_BALL || moveId == MOVE_PUNISHMENT

    /**
     * Moves whose power operand (friendship, PP or a battle counter) QuickJS never sees. The boundary writes the
     * resolved integer into the move override and [limitations] requires exactly that value.
     */
    fun isBoundaryPowerMove(moveId: Int?): Boolean =
        moveId == MOVE_RETURN || moveId == MOVE_FRUSTRATION || moveId == MOVE_TRUMP_CARD ||
            moveId == MOVE_FURY_CUTTER || moveId == MOVE_SPIT_UP || moveId == MOVE_ECHOED_VOICE || moveId == MOVE_RAGE_FIST

    /** Moves the engine doubles in the first Q12 base-power slot when their observed timer is 1. */
    private fun doublingTimer(live: CalcHnsLiveBattleState?, moveId: Int): Int? =
        if (moveId == MOVE_RETALIATE) live?.attackerRetaliateTimer else live?.attackerStompingTantrumTimer

    /** Moves whose data-pack type is only a placeholder until [dynamicMoveType] resolves it. */
    fun hasDynamicType(moveId: Int?): Boolean = moveId == HnsItemDependentMoveAuthority.MOVE_NATURAL_GIFT ||
        moveId in HnsItemDependentMoveAuthority.typeItemHoldEffects ||
        moveId == MOVE_HIDDEN_POWER || moveId == MOVE_WEATHER_BALL || moveId == MOVE_RAGING_BULL

    /** [type] is null when a required live operand was not observed. */
    data class DynamicType(val type: PokemonType?)

    /**
     * The type `GetDynamicMoveType` assigns before, or excludes from, every attacker-ability
     * rewrite; null for a move with no such branch.
     */
    fun dynamicMoveType(request: DamageCalculationRequest, moveId: Int): DynamicType? = when (moveId) {
        HnsItemDependentMoveAuthority.MOVE_NATURAL_GIFT, in HnsItemDependentMoveAuthority.typeItemHoldEffects ->
            DynamicType(HnsItemDependentMoveAuthority.resolve(request, moveId)?.type)
        MOVE_HIDDEN_POWER -> DynamicType(
            // Transform copies the target's IVs into gBattleMons, which no reader observes.
            // QuickJS re-derives the type from the request's own IVs, so those must be the bound ones.
            request.hnsLiveBattleState?.takeIf { it.attackerTransformed == false }?.attackerIvs
                ?.takeIf { it == request.attacker.ivs }?.let(::hiddenPowerType)
        )
        MOVE_WEATHER_BALL -> DynamicType(weatherBallType(request))
        MOVE_RAGING_BULL -> request.hnsLiveBattleState?.attackerSpeciesId.let { species ->
            if (species == null) DynamicType(null) else RAGING_BULL_TYPES[species]?.let(::DynamicType)
        }
        else -> null
    }

    /** Pinned `EFFECT_HIDDEN_POWER`: `15 * typeBits / 63` over the 16 Hidden Power types. */
    fun hiddenPowerType(ivs: StatBlock): PokemonType? {
        val ordered = listOf(ivs.hp, ivs.atk, ivs.def, ivs.spe, ivs.spa, ivs.spd)
        if (ordered.any { it !in 0..31 }) return null
        val bits = ordered.foldIndexed(0) { index, acc, iv -> acc or ((iv and 1) shl index) }
        return HIDDEN_POWER_TYPES[(HIDDEN_POWER_TYPES.size - 1) * bits / 63]
    }

    /** The observed PP of [moveName]'s slot, or null unless it is in exactly one of four read slots. */
    fun selectedMovePp(user: com.dualdex.pokemon.hns.HnsBattlerRuntimeState, moveName: String): Int? {
        val moves = user.moves?.takeIf { it.size == 4 } ?: return null
        val pp = user.pp?.takeIf { it.size == 4 } ?: return null
        val moveId = com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(moveName)?.id ?: return null
        return moves.indices.singleOrNull { moves[it] == moveId }?.let(pp::get)
    }

    /** Sky Drop, whose serialized request must carry the operands of its grounded-phase check. */
    fun isSkyDrop(request: DamageCalculationRequest): Boolean = request.typeSystem == "hns_2_0_5" &&
        com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id == MOVE_SKY_DROP

    /** `EFFECT_FUTURE_SIGHT` strikes, which Analytic and therefore turn order never modify. */
    fun isFutureSightMove(moveId: Int?): Boolean = moveId == MOVE_FUTURE_SIGHT || moveId == MOVE_DOOM_DESIRE

    /**
     * True when the engine revalidates this move against the caveated participant's own ability or
     * item identity, so neutralizing that identity would leave the strike without its operand.
     */
    fun readsIdentity(request: DamageCalculationRequest, mechanic: IgnoredCalcMechanic): Boolean {
        val moveId = com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id
        val readsAttackerItem = moveId == MOVE_WEATHER_BALL || moveId != HnsItemDependentMoveAuthority.MOVE_KNOCK_OFF &&
            HnsItemDependentMoveAuthority.isCandidate(moveId) && moveId != HnsItemDependentMoveAuthority.MOVE_POLTERGEIST
        return when (mechanic) {
            is IgnoredCalcMechanic.Ability -> when (mechanic.decision.side) {
                HnsAbilitySide.DEFENDER -> isAlwaysCritMove(moveId) || isOhkoMove(moveId) || moveId == MOVE_DREAM_EATER
                // Klutz decides whether a held item is active, so the item readers need the ability too.
                HnsAbilitySide.ATTACKER -> moveId == MOVE_SNORE || readsAttackerItem && request.attacker.itemId != 0
            }
            is IgnoredCalcMechanic.Item -> when (mechanic.decision.side) {
                HnsItemSide.DEFENDER -> moveId == HnsItemDependentMoveAuthority.MOVE_KNOCK_OFF ||
                    moveId == HnsItemDependentMoveAuthority.MOVE_POLTERGEIST
                HnsItemSide.ATTACKER -> readsAttackerItem
            }
            is IgnoredCalcMechanic.Field -> false
        }
    }

    /** The engine's `HasWeatherEffect() ? gBattleWeather : 0`, or null when an operand is unread. */
    private fun effectiveWeather(request: DamageCalculationRequest): Int? {
        val live = request.hnsLiveBattleState?.takeIf { it.weatherObserved } ?: return null
        val suppressors = setOf(ABILITY_CLOUD_NINE, ABILITY_AIR_LOCK)
        for ((ability, hp) in listOf(
            request.attacker.abilityId to live.attackerHp, request.defender.abilityId to live.defenderHp
        )) {
            if (ability == null || hp == null) return null
            if (ability in suppressors && hp > 0) return 0
        }
        return live.weatherWord
    }

    private fun weatherBallType(request: DamageCalculationRequest): PokemonType? {
        val weather = effectiveWeather(request) ?: return null
        val hold = HnsHoldEffectAuthority.forRequest(request, HnsItemSide.ATTACKER)
        val umbrella = hold.effectiveHoldEffect == "HOLD_EFFECT_UTILITY_UMBRELLA"
        if (weather and 0x1f != 0 && hold.state == HnsHoldEffectState.UNKNOWN) return null
        return when {
            weather and 0x07 != 0 && !umbrella -> PokemonType.WATER
            weather and 0x20 != 0 -> PokemonType.ROCK
            weather and 0x18 != 0 && !umbrella -> PokemonType.FIRE
            weather and 0xc0 != 0 -> PokemonType.ICE
            else -> PokemonType.NORMAL
        }
    }

    /**
     * Whether an always-critical move actually crits: `CalcCritChanceStage` is blocked only by the
     * defender's effective Battle Armor / Shell Armor (both breakable). Null when undecidable.
     */
    fun alwaysCritLands(request: DamageCalculationRequest): Boolean? {
        val defender = request.defender.abilityId ?: return null
        if (defender != ABILITY_BATTLE_ARMOR && defender != ABILITY_SHELL_ARMOR) return true
        val attacker = request.attacker.abilityId ?: return null
        if (attacker !in HnsGroupCPolicy.moldBreakerAbilityIds) return false
        return HnsHoldEffectAuthority.abilityShieldActiveIgnoringAbilityForRequest(request, HnsItemSide.DEFENDER)
            ?.let { shielded -> !shielded }
    }

    /**
     * Rebinds the two strike operands a caller must not choose for the Wave 4 families: the
     * guaranteed crit outcome, and the friendship- or PP-derived base power. An unresolved operand
     * is left untouched and refused by [limitations].
     */
    fun bindStrikeOperands(request: DamageCalculationRequest): DamageCalculationRequest {
        if (request.typeSystem != "hns_2_0_5") return request
        val moveId = com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id
            ?: return request
        if (isAlwaysCritMove(moveId)) {
            val crit = alwaysCritLands(request) ?: return request
            return request.copy(move = request.move.copy(isCrit = crit))
        }
        if (!isBoundaryPowerMove(moveId)) return request
        val override = request.moveOverride ?: return request
        val power = dynamicBasePower(request, moveId) ?: return request
        return request.copy(moveOverride = override.copy(basePower = power))
    }

    /**
     * True when [status1] contains only Facade's modelled primary statuses:
     * Burn (0x10), Poison (0x08), Toxic (0x80, with toxic counter 0x0f00 only when 0x80 is set),
     * Paralysis (0x40), or Frostbite (0x1000).
     * Rejects Sleep (0x7), Freeze (0x20), stray toxic counter bits, and unknown high bits.
     */
    fun hasOnlyPinnedFacadeStatus(status1: Int): Boolean {
        val definedMask = 0x1fff
        val facadeAnyMask = 0x10d8
        val toxicPoisonMask = 0x80
        val toxicCounterMask = 0x0f00
        if (status1 < 0 || (status1 and definedMask.inv()) != 0 ||
            (status1 and facadeAnyMask) == 0
        ) return false
        val allowedToxicCounter = if (status1 and toxicPoisonMask != 0) toxicCounterMask else 0
        return (status1 and facadeAnyMask.inv() and allowedToxicCounter.inv()) == 0
    }

    /**
     * Pinned `CalcMoveBasePower` `EFFECT_FLAIL` tier table (`src/battle_util.c`):
     * `hpFraction = (48 * hp) / maxHp`.
     */
    fun flailBasePower(hp: Int, maxHp: Int): Int {
        require(maxHp > 0 && hp in 1..maxHp) { "Invalid Flail/Reversal HP operands: $hp/$maxHp" }
        val hpFraction = (48 * hp) / maxHp
        return when {
            hpFraction <= 1 -> 200
            hpFraction <= 4 -> 150
            hpFraction <= 9 -> 100
            hpFraction <= 16 -> 80
            hpFraction <= 32 -> 40
            else -> 20
        }
    }

    /**
     * Pinned `CalcMoveBasePower` `EFFECT_POWER_BASED_ON_USER_HP` formula (`src/battle_util.c`):
     * `max(1, hp * sourcePower / maxHp)`.
     */
    fun userHpScaledBasePower(sourcePower: Int, hp: Int, maxHp: Int): Int {
        require(sourcePower > 0 && maxHp > 0 && hp in 1..maxHp) {
            "Invalid user-HP scaled operands: power=$sourcePower hp=$hp/$maxHp"
        }
        return maxOf(1, (hp * sourcePower) / maxHp)
    }

    /**
     * Pinned `GetBattlerWeight` (`src/battle_util.c:6053-6086`), excluding unmodelled Autotomize.
     * Applies Heavy Metal (x2) / Light Metal (/2) unless suppressed, then Float Stone (/2), floor 1.
     */
    fun battlerWeightHectograms(
        speciesId: Int?,
        effectiveAbilityId: Int?,
        abilitySuppressed: Boolean,
        floatStoneActive: Boolean
    ): Int? {
        var weight = Hns205SpeciesWeights.weightHectograms(speciesId) ?: return null
        if (!abilitySuppressed) {
            when (effectiveAbilityId) {
                ABILITY_HEAVY_METAL -> weight *= 2
                ABILITY_LIGHT_METAL -> weight /= 2
            }
        }
        if (floatStoneActive) {
            weight /= 2
        }
        return maxOf(1, weight)
    }

    /**
     * Pinned `sWeightToDamageTable` (`src/battle_util.c:6162-6170`) for Low Kick / Grass Knot.
     */
    fun lowKickBasePower(targetWeightHectograms: Int): Int {
        require(targetWeightHectograms > 0) { "Invalid Low Kick target weight: $targetWeightHectograms" }
        return when {
            targetWeightHectograms < 100 -> 20
            targetWeightHectograms < 250 -> 40
            targetWeightHectograms < 500 -> 60
            targetWeightHectograms < 1000 -> 80
            targetWeightHectograms < 2000 -> 100
            else -> 120
        }
    }

    private val HEAT_CRASH_POWER_TABLE = intArrayOf(40, 40, 60, 80, 100, 120)

    /**
     * Pinned `sHeatCrashPowerTable` (`src/battle_util.c:6173`) for Heavy Slam / Heat Crash.
     */
    fun heatCrashBasePower(attackerWeightHectograms: Int, defenderWeightHectograms: Int): Int {
        require(attackerWeightHectograms > 0 && defenderWeightHectograms > 0) {
            "Invalid Heat Crash weight operands: $attackerWeightHectograms / $defenderWeightHectograms"
        }
        val ratio = attackerWeightHectograms / defenderWeightHectograms
        return HEAT_CRASH_POWER_TABLE[minOf(ratio, HEAT_CRASH_POWER_TABLE.lastIndex)]
    }

    private fun resolveFloatStoneActive(request: DamageCalculationRequest, side: HnsItemSide): Boolean? {
        val input = if (side == HnsItemSide.ATTACKER) request.attacker else request.defender
        val resolution = HnsHoldEffectAuthority.forRequest(request, side)
        return when (resolution.state) {
            HnsHoldEffectState.ACTIVE_EXACT -> resolution.effectiveHoldEffect == "HOLD_EFFECT_FLOAT_STONE"
            HnsHoldEffectState.SUPPRESSED_NONE -> false
            HnsHoldEffectState.UNKNOWN -> {
                val itemId = input.itemId ?: input.item?.takeIf { it.isNotBlank() }?.let {
                    com.dualdex.pokemon.hns.HnsItemRegistry.resolveIdByName(it)
                }
                if (itemId == ITEM_FLOAT_STONE || input.item.equals("Float Stone", ignoreCase = true)) {
                    null
                } else {
                    false
                }
            }
        }
    }

    /** Pinned defender `GetBattlerWeight` from live operands, or null when any is unread. */
    private fun defenderWeight(request: DamageCalculationRequest): Int? {
        val live = request.hnsLiveBattleState ?: return null
        if (live.defenderAutotomizeCount != 0) return null
        return battlerWeightHectograms(
            live.defenderSpeciesId,
            request.defender.abilityId ?: return null,
            defenderWeightAbilitySuppressed(request) ?: return null,
            resolveFloatStoneActive(request, HnsItemSide.DEFENDER) ?: return null
        )
    }

    private fun defenderWeightAbilitySuppressed(request: DamageCalculationRequest): Boolean? {
        val defAbilityId = request.defender.abilityId
        if (defAbilityId != ABILITY_HEAVY_METAL && defAbilityId != ABILITY_LIGHT_METAL) return false
        val atkAbilityId = request.attacker.abilityId ?: return null
        if (atkAbilityId !in HnsGroupCPolicy.moldBreakerAbilityIds) return false
        val shield = HnsHoldEffectAuthority.abilityShieldActiveIgnoringAbilityForRequest(request, HnsItemSide.DEFENDER)
            ?: return null
        return !shield
    }

    /**
     * Resolves the exact pre-modifier integer base power for an HP-scaled or weight-scaled move
     * from authoritative live state, or returns null when any required operand is unobserved.
     */
    fun dynamicBasePower(request: DamageCalculationRequest, moveId: Int): Int? {
        val live = request.hnsLiveBattleState ?: return null
        if (isHpScaledMove(moveId)) {
            val hp = live.attackerHp ?: return null
            val maxHp = live.attackerMaxHp ?: return null
            if (maxHp !in 1..65535 || hp !in 1..maxHp) return null
            return when (moveId) {
                MOVE_FLAIL, MOVE_REVERSAL -> flailBasePower(hp, maxHp)
                MOVE_ERUPTION, MOVE_WATER_SPOUT -> userHpScaledBasePower(150, hp, maxHp)
                else -> null
            }
        }
        if (isTargetHpScaledMove(moveId)) {
            val hp = live.defenderHp ?: return null
            val maxHp = live.defenderMaxHp ?: return null
            if (maxHp !in 1..65535 || hp !in 1..maxHp) return null
            return maxOf(1, (hp * 120) / maxHp)
        }
        if (isStoredPowerMove(moveId)) {
            val stages = live.attackerStatStages ?: return null
            if (stages.size < 8 || stages.any { it !in -6..6 }) return null
            val boosts = (1 until 8).sumOf { maxOf(0, stages[it]) }
            return 20 + 20 * boosts
        }
        if (isLivePowerMove(moveId)) return when (moveId) {
            // Friendship and PP come only from the slot-matched observed battler, never from the caller.
            // Transform copies another moveset.
            MOVE_RETURN, MOVE_FRUSTRATION -> live.attackerFriendship
                ?.takeIf { it in 0..255 && live.attackerTransformed == false }
                ?.let { maxOf(1, 10 * (if (moveId == MOVE_RETURN) it else 255 - it) / 25) }
            MOVE_TRUMP_CARD -> {
                val pp = live.attackerSelectedMovePp?.takeIf { it in 1..TRUMP_CARD_MAX_PP && live.attackerTransformed == false }
                    ?: return null
                val defenderAbility = request.defender.abilityId ?: return null
                // CancelerPPDeduction runs before damage, and Pressure costs one more PP.
                val left = maxOf(0, pp - if (defenderAbility == ABILITY_PRESSURE) 2 else 1)
                TRUMP_CARD_POWER_TABLE[minOf(left, TRUMP_CARD_POWER_TABLE.lastIndex)]
            }
            // CalcFuryCutterBasePower: the counter already holds the earlier consecutive hits.
            MOVE_FURY_CUTTER -> live.attackerFuryCutterCounter
                ?.takeIf { it in 0..5 && live.attackerTransformed == false }?.let { minOf(160, 40 shl it) }
            // 0 is exact: Spit Up fails without a Stockpile.
            MOVE_SPIT_UP -> live.attackerStockpileCounter
                ?.takeIf { it in 0..3 && live.attackerTransformed == false }?.let { 100 * it }
            MOVE_ECHOED_VOICE -> live.echoedVoiceCounter
                ?.takeIf { it in 0..4 && live.attackerTransformed == false }?.let { minOf(200, 40 + 40 * it) }
            MOVE_RAGE_FIST -> live.attackerTimesGotHit
                ?.takeIf { it in 0..31 && live.attackerTransformed == false }?.let { minOf(350, 50 + 50 * it) }
            MOVE_WEATHER_BALL -> effectiveWeather(request)?.let { if (it != 0) 100 else 50 }
            // CountBattlerStatIncreases(battlerDef, FALSE): accuracy and evasion are excluded.
            MOVE_PUNISHMENT -> live.defenderStatStages?.takeIf { it.size >= 8 && it.all { s -> s in -6..6 } }
                ?.let { stages -> minOf(200, 60 + 20 * (1..5).sumOf { maxOf(0, stages[it]) }) }
            else -> null
        }
        if (isWeightScaledMove(moveId)) {
            if (live.defenderAutotomizeCount != 0) return null
            if (isWeightRatioMove(moveId) && live.attackerAutotomizeCount != 0) return null
            val defFloatStone = resolveFloatStoneActive(request, HnsItemSide.DEFENDER) ?: return null
            val defSuppressed = defenderWeightAbilitySuppressed(request) ?: return null
            val defWeight = battlerWeightHectograms(
                live.defenderSpeciesId,
                request.defender.abilityId,
                defSuppressed,
                defFloatStone
            ) ?: return null
            return if (isWeightRatioMove(moveId)) {
                val atkFloatStone = resolveFloatStoneActive(request, HnsItemSide.ATTACKER) ?: return null
                val atkWeight = battlerWeightHectograms(
                    live.attackerSpeciesId,
                    request.attacker.abilityId,
                    abilitySuppressed = false,
                    floatStoneActive = atkFloatStone
                ) ?: return null
                heatCrashBasePower(atkWeight, defWeight)
            } else {
                lowKickBasePower(defWeight)
            }
        }
        return null
    }

    /**
     * Explicit damageScope caveat for situational post-beta moves. Rage Fist's depends on [timesGotHit]:
     * from six hits its power is already at the 350 BP cap.
     */
    fun damageScopeCaveat(moveId: Int, timesGotHit: Int? = null): String? = when (moveId) {
        MOVE_PURSUIT ->
            "Base non-switching hit (40 BP). Doubles to 80 BP if the target switches out."
        MOVE_ASSURANCE ->
            "Base hit (60 BP; assumes target has not taken damage this turn). Doubles to 120 BP if target already took damage this turn."
        MOVE_LAST_RESORT ->
            "Assumes all other known moves have been used this battle; otherwise Last Resort fails."
        MOVE_SUCKER_PUNCH ->
            "Assumes target selects a damaging move this turn; fails if target uses a status move or acts first."
        MOVE_LOW_KICK, MOVE_GRASS_KNOT ->
            "Weight-scaled base power (fails closed on active Autotomize)."
        MOVE_HEAVY_SLAM, MOVE_HEAT_CRASH ->
            "Weight-ratio base power (Minimize x2 modelled; fails closed on active Autotomize)."
        MOVE_REVENGE, MOVE_AVALANCHE ->
            "Base hit (60 BP). Doubles to 120 BP if user took damage from target this turn."
        MOVE_PAYBACK ->
            "Base hit (50 BP). Doubles to 100 BP if target already acted this turn (not switching)."
        MOVE_FAKE_OUT, MOVE_FIRST_IMPRESSION ->
            "Assumes user's first turn on the field; fails on subsequent turns."
        MOVE_FALSE_SWIPE, MOVE_HOLD_BACK ->
            "Always leaves the target with at least 1 HP."
        MOVE_SOLAR_BEAM, MOVE_SOLAR_BLADE ->
            "Damaging-turn hit preview (excludes charge turn; halves BP in Rain, Sandstorm, Hail, Snow, or Fog)."
        MOVE_METEOR_BEAM ->
            "Damaging-turn preview at current stats; does not include the +1 Sp. Atk gained on the charge turn."
        MOVE_RAZOR_WIND, MOVE_SKULL_BASH, MOVE_SKY_ATTACK ->
            "Damaging-turn hit preview at current stats (excludes charge turn)."
        MOVE_ENDEAVOR ->
            "Fixed HP-equalizing damage (max(0, target HP - user HP))."
        MOVE_FUTURE_SIGHT, MOVE_DOOM_DESIRE ->
            "Lands two turns later. Assumes the user is still active and both battlers keep their current stats, types and field."
        MOVE_FOCUS_PUNCH ->
            "Assumes the user is not hit before it moves; Focus Punch fails if it loses focus."
        MOVE_SNORE ->
            "Works only while the user is asleep; assumes its sleep state does not change before it moves."
        MOVE_DREAM_EATER ->
            "Deals damage only while the target is asleep; an awake target takes none."
        MOVE_SKY_DROP ->
            "Damaging-turn preview. Assumes current conditions when the target is dropped."
        MOVE_LASH_OUT ->
            "Base hit (75 BP). Doubles to 150 BP if the user's stats were lowered this turn."
        MOVE_RAGE_FIST ->
            if (timesGotHit != null && timesGotHit >= 6) "Counts the hits the user has taken so far; already at its 350 BP cap."
            else "Counts the hits the user has taken so far; gains 50 BP, up to its 350 BP cap, if it is hit again before it moves."
        MOVE_MAGNITUDE ->
            "Random power: 10 (5%), 30 (10%), 50 (20%), 70 (30%), 90 (20%), 110 (10%) or 150 (5%)."
        MOVE_PRESENT ->
            "Random power: 40 (40%), 80 (30%) or 120 (10%). Otherwise (20%) it heals the target instead; these rolls leave that out."
        else -> null
    }

    /**
     * Enforces all Singles-only, semi-invulnerable, live-HP, level, and Psychic Terrain priority
     * gates for the post-beta move families. Always fails closed when any required operand is absent.
     */
    fun limitations(request: DamageCalculationRequest, moveId: Int): Set<CalcLimitation> {
        val result = linkedSetOf<CalcLimitation>()
        val live = request.hnsLiveBattleState
        if (moveId in minimizeDoubleDamageMoveIds && live?.defenderMinimize == null) {
            result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
        }

        val category = HnsMoveMechanicsRegistry.classify(moveId).category
        if (!isPostBetaCategory(category)) return result

        // Post-beta families are Singles-only, except the selected-target hits of
        // [isDoublesSelectedTargetMove] once the complete four-battler packet is bound.
        val singles = request.field.gameType == CalcGameTypes.SINGLES && live?.observedBattlersCount == 2
        val boundDoubles = request.field.gameType == CalcGameTypes.DOUBLES && live?.observedBattlersCount == 4 &&
            live.doubles != null && isDoublesSelectedTargetMove(moveId)
        if (!singles && !boundDoubles) {
            result += CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED
        }

        // Semi-invulnerable defender state must be authoritatively observed as grounded/neutral (0).
        when (live?.defenderSemiInvulnerableState) {
            0 -> Unit
            null -> result += CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN
            else -> result += CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED
        }

        when (category) {
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FIXED_DAMAGE -> {
                if (moveId == MOVE_SEISMIC_TOSS || moveId == MOVE_NIGHT_SHADE || moveId == MOVE_PSYWAVE || isOhkoMove(moveId)) {
                    if (request.attacker.level !in 1..100 || isOhkoMove(moveId) && request.defender.level !in 1..100) {
                        result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                    }
                }
                if (moveId == MOVE_SUPER_FANG || isOhkoMove(moveId)) {
                    val hp = live?.defenderHp
                    val maxHp = live?.defenderMaxHp
                    if (hp == null || maxHp == null || maxHp !in 1..65535 || hp !in 1..maxHp) {
                        result += CalcLimitation.HNS_DEFENDER_HP_UNKNOWN
                    }
                }
            }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_HP_SCALED -> {
                val hp = live?.attackerHp
                val maxHp = live?.attackerMaxHp
                if (hp == null || maxHp == null || maxHp !in 1..65535 || hp !in 1..maxHp) {
                    result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                }
            }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SITUATIONAL -> {
                if (moveId in postBetaPriorityMoveIds &&
                    live?.fieldStatuses?.let { HnsFieldState.decode(it).has(HnsFieldStatus.PSYCHIC_TERRAIN) } == true &&
                    live.defenderTerrainApplicability != HnsTerrainApplicability.NOT_AFFECTED
                ) {
                    result += if (live.defenderTerrainApplicability == HnsTerrainApplicability.AFFECTED) {
                        CalcLimitation.HNS_PRIORITY_BLOCKED
                    } else {
                        CalcLimitation.HNS_IMMUNITY_CONTEXT_UNVERIFIED
                    }
                }
                if (moveId == MOVE_FALSE_SWIPE || moveId == MOVE_HOLD_BACK) {
                    val hp = live?.defenderHp
                    val maxHp = live?.defenderMaxHp
                    if (hp == null || maxHp == null || maxHp !in 1..65535 || hp !in 1..maxHp) {
                        result += CalcLimitation.HNS_DEFENDER_HP_UNKNOWN
                    }
                }
            }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_MORTAL_SPIN -> Unit
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_WEIGHT_SCALED -> {
                val defSpecies = live?.defenderSpeciesId
                if (Hns205SpeciesWeights.weightHectograms(defSpecies) == null) {
                    result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                }
                if (isWeightRatioMove(moveId) && Hns205SpeciesWeights.weightHectograms(live?.attackerSpeciesId) == null) {
                    result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                }
                if (live?.defenderAutotomizeCount != 0 ||
                    (isWeightRatioMove(moveId) && live?.attackerAutotomizeCount != 0)
                ) {
                    result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                }
                if (resolveFloatStoneActive(request, HnsItemSide.DEFENDER) == null ||
                    (isWeightRatioMove(moveId) && resolveFloatStoneActive(request, HnsItemSide.ATTACKER) == null)
                ) {
                    result += CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED
                }
                if (defenderWeightAbilitySuppressed(request) == null) {
                    result += CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED
                }
            }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_PSYSHOCK -> Unit
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_CROSS_STAT_ATTACK -> Unit
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT -> Unit
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_IGNORE_DEF_STAGES -> Unit
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_TARGET_HP_SCALED -> {
                val hp = live?.defenderHp
                val maxHp = live?.defenderMaxHp
                if (hp == null || maxHp == null || maxHp !in 1..65535 || hp !in 1..maxHp) {
                    result += CalcLimitation.HNS_DEFENDER_HP_UNKNOWN
                }
            }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FACADE -> {
                val status = live?.attackerStatus1
                if (status == null || (status != 0 && !hasOnlyPinnedFacadeStatus(status))) {
                    result += CalcLimitation.HNS_LIVE_STATUS_NOT_MODELLED
                }
            }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SOLAR -> {
                if (live?.weatherObserved != true || live.attackerHp == null || live.defenderHp == null) {
                    result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                }
            }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_CHARGE_PREVIEW -> Unit
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EXACT_FORMULA -> {
                when (moveId) {
                    MOVE_ENDEAVOR -> {
                        val atkHp = live?.attackerHp
                        val atkMaxHp = live?.attackerMaxHp
                        if (atkHp == null || atkMaxHp == null || atkMaxHp !in 1..65535 || atkHp !in 1..atkMaxHp) {
                            result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                        }
                        val defHp = live?.defenderHp
                        val defMaxHp = live?.defenderMaxHp
                        if (defHp == null || defMaxHp == null || defMaxHp !in 1..65535 || defHp !in 1..defMaxHp) {
                            result += CalcLimitation.HNS_DEFENDER_HP_UNKNOWN
                        }
                    }
                    MOVE_STORED_POWER, MOVE_POWER_TRIP -> {
                        val stages = live?.attackerStatStages
                        if (stages == null || stages.size < 8 || stages.any { it !in -6..6 }) {
                            result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                        }
                    }
                    MOVE_SYNCHRONOISE -> {
                        if (live?.attackerTypes.isNullOrEmpty() || live?.defenderTypes.isNullOrEmpty()) {
                            result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                        }
                    }
                    else -> Unit
                }
            }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ALWAYS_CRIT ->
                if (alwaysCritLands(request) != request.move.isCrit) {
                    result += CalcLimitation.HNS_IMMUNITY_CONTEXT_UNVERIFIED
                }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_LIVE_CONDITION ->
                liveConditionLimitation(request, live, moveId)?.let(result::add)
            else -> Unit
        }
        return result
    }

    /** The first unread or failing operand of one live-condition move, or null when all are exact. */
    private fun liveConditionLimitation(
        request: DamageCalculationRequest,
        live: CalcHnsLiveBattleState?,
        moveId: Int
    ): CalcLimitation? = when (moveId) {
        MOVE_DREAM_EATER -> when {
            !HnsDefenderStatus.isValid(live?.defenderStatus1) -> CalcLimitation.HNS_DEFENDER_STATUS_UNKNOWN
            live?.attackerHealBlock == null -> CalcLimitation.HNS_HEAL_BLOCK_STATE_UNKNOWN
            live.attackerHealBlock == true -> CalcLimitation.HNS_HEAL_BLOCK_ACTIVE
            // Triage would raise this healing move's priority; that execution path is unreviewed.
            request.attacker.abilityId == ABILITY_TRIAGE -> CalcLimitation.HNS_IMMUNITY_CONTEXT_UNVERIFIED
            else -> null
        }
        MOVE_SNORE -> CalcLimitation.HNS_LIVE_STATUS_NOT_MODELLED.takeIf { live?.attackerStatus1 == null }
        MOVE_RETURN, MOVE_FRUSTRATION, MOVE_TRUMP_CARD, MOVE_FURY_CUTTER, MOVE_SPIT_UP, MOVE_ECHOED_VOICE,
        MOVE_RAGE_FIST -> CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED.takeIf {
            val power = dynamicBasePower(request, moveId)
            power == null || request.moveOverride?.basePower != power
        }
        // A timer of 2 is written during a turn and is always lowered before the next menu, so it is not a menu state.
        MOVE_RETALIATE, MOVE_STOMPING_TANTRUM, MOVE_TEMPER_FLARE -> CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED.takeIf {
            doublingTimer(live, moveId) !in 0..1
        }
        MOVE_HIDDEN_POWER, MOVE_RAGING_BULL -> CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED.takeIf {
            dynamicMoveType(request, moveId)?.let { it.type == null } == true
        }
        MOVE_WEATHER_BALL -> CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED.takeIf {
            dynamicMoveType(request, moveId)?.type == null || dynamicBasePower(request, moveId) == null
        }
        MOVE_PUNISHMENT -> CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED.takeIf {
            dynamicBasePower(request, moveId) == null
        }
        MOVE_BURN_UP, MOVE_DOUBLE_SHOCK -> CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED.takeIf {
            val required = if (moveId == MOVE_BURN_UP) "Fire" else "Electric"
            live?.attackerTypes?.any { it.equals(required, ignoreCase = true) } != true
        }
        MOVE_SKY_DROP -> when {
            live?.attackerSemiInvulnerableState == null -> CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN
            live.attackerSemiInvulnerableState != 0 || live.attackerMultipleTurns != false ->
                CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED
            live.fieldStatuses == null || live.defenderTypes.isNullOrEmpty() ->
                CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
            live.fieldStatuses and HnsFieldStatus.GRAVITY.mask != 0 -> CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED
            // QuickJS re-derives the 200 kg check; Heavy/Light Metal stays with the ability gate.
            defenderWeight(request) == null -> CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
            else -> null
        }
        else -> CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED
    }
}
