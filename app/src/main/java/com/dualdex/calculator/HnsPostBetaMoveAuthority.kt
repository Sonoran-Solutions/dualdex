package com.dualdex.calculator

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
    const val MOVE_HIGH_JUMP_KICK = 136
    const val MOVE_SKY_ATTACK = 143
    const val MOVE_SUPER_FANG = 162
    const val MOVE_FLAIL = 175
    const val MOVE_REVERSAL = 179
    const val MOVE_FALSE_SWIPE = 206
    const val MOVE_PURSUIT = 228
    const val MOVE_TWISTER = 239
    const val MOVE_FAKE_OUT = 252
    const val MOVE_UPROAR = 253
    const val MOVE_FACADE = 263
    const val MOVE_REVENGE = 279
    const val MOVE_ENDEAVOR = 283
    const val MOVE_ERUPTION = 284
    const val MOVE_WATER_SPOUT = 323
    const val MOVE_SKY_UPPERCUT = 327
    const val MOVE_PAYBACK = 371
    const val MOVE_ASSURANCE = 372
    const val MOVE_WRING_OUT = 378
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
    const val MOVE_CHIP_AWAY = 498
    const val MOVE_STORED_POWER = 500
    const val MOVE_CIRCLE_THROW = 509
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
    const val MOVE_BODY_PRESS = 704
    const val MOVE_METEOR_BEAM = 728
    const val MOVE_STONE_AXE = 758
    const val MOVE_CEASELESS_EDGE = 773
    const val MOVE_MORTAL_SPIN = 794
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
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EXACT_FORMULA
    )

    fun isPostBetaCategory(category: HnsMoveMechanicsCategory): Boolean =
        category in postBetaCategories

    fun isFixedDamageMove(moveId: Int?): Boolean =
        moveId != null && (moveId in HnsMoveMechanicsRegistry.fixedSingleHitFixedDamageMoveIds || moveId == MOVE_ENDEAVOR)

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

    /** Explicit damageScope caveat for situational post-beta moves. */
    fun damageScopeCaveat(moveId: Int): String? = when (moveId) {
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

        // All four post-beta families are Singles-only (selected hit against one active target).
        if (request.field.gameType != "Singles" || live?.observedBattlersCount != 2) {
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
                if (moveId == MOVE_SEISMIC_TOSS || moveId == MOVE_NIGHT_SHADE) {
                    if (request.attacker.level !in 1..100) {
                        result += CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED
                    }
                }
                if (moveId == MOVE_SUPER_FANG) {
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
            else -> Unit
        }
        return result
    }
}
