package com.dualdex.calculator

import com.dualdex.pokemon.hns.HnsFieldState
import com.dualdex.pokemon.hns.HnsFieldStatus
import com.dualdex.pokemon.hns.HnsMoveMechanicsCategory
import com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry

/**
 * Source-backed fail-closed policy and arithmetic authority for H&S 2.0.5 post-beta move families.
 *
 * Covers the 14 newly admitted Singles moves (422 -> 436 total admitted H&S moves):
 *  - Fixed & level-based damage: Sonic Boom (49), Seismic Toss (69), Dragon Rage (82),
 *    Night Shade (101), Super Fang (162).
 *  - HP-ratio scaled base power: Flail (175), Reversal (179), Eruption (284), Water Spout (323).
 *  - Situational / conditional hits: Pursuit (228), Assurance (372), Last Resort (387),
 *    Sucker Punch (389).
 *  - Rapid-Spin family expansion: Mortal Spin (794).
 *
 * Counter (68), Mirror Coat (243), and Metal Burst (368) remain explicitly deferred/refused because
 * they require live incoming damage taken earlier in the turn, which is absent at the pre-action menu.
 */
internal object HnsPostBetaMoveAuthority {
    const val MOVE_SONIC_BOOM = 49
    const val MOVE_SEISMIC_TOSS = 69
    const val MOVE_DRAGON_RAGE = 82
    const val MOVE_NIGHT_SHADE = 101
    const val MOVE_SUPER_FANG = 162
    const val MOVE_FLAIL = 175
    const val MOVE_REVERSAL = 179
    const val MOVE_PURSUIT = 228
    const val MOVE_ERUPTION = 284
    const val MOVE_WATER_SPOUT = 323
    const val MOVE_ASSURANCE = 372
    const val MOVE_LAST_RESORT = 387
    const val MOVE_SUCKER_PUNCH = 389
    const val MOVE_MORTAL_SPIN = 794

    private val postBetaCategories = setOf(
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FIXED_DAMAGE,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_HP_SCALED,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SITUATIONAL,
        HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_MORTAL_SPIN
    )

    fun isPostBetaCategory(category: HnsMoveMechanicsCategory): Boolean =
        category in postBetaCategories

    fun isFixedDamageMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitFixedDamageMoveIds

    fun isHpScaledMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitHpScaledMoveIds

    fun isSituationalMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitSituationalMoveIds

    fun isMortalSpinMove(moveId: Int?): Boolean =
        moveId != null && moveId in HnsMoveMechanicsRegistry.fixedSingleHitMortalSpinMoveIds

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
     * Resolves the exact pre-modifier integer base power for an HP-scaled move from authoritative
     * live attacker HP, or returns null when live HP is unobserved or out of bounds.
     */
    fun dynamicBasePower(request: DamageCalculationRequest, moveId: Int): Int? {
        if (!isHpScaledMove(moveId)) return null
        val live = request.hnsLiveBattleState ?: return null
        val hp = live.attackerHp ?: return null
        val maxHp = live.attackerMaxHp ?: return null
        if (maxHp !in 1..65535 || hp !in 1..maxHp) return null
        return when (moveId) {
            MOVE_FLAIL, MOVE_REVERSAL -> flailBasePower(hp, maxHp)
            MOVE_ERUPTION, MOVE_WATER_SPOUT -> userHpScaledBasePower(150, hp, maxHp)
            else -> null
        }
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
        else -> null
    }

    /**
     * Enforces all Singles-only, semi-invulnerable, live-HP, level, and Psychic Terrain priority
     * gates for the post-beta move families. Always fails closed when any required operand is absent.
     */
    fun limitations(request: DamageCalculationRequest, moveId: Int): Set<CalcLimitation> {
        val category = HnsMoveMechanicsRegistry.classify(moveId).category
        if (!isPostBetaCategory(category)) return emptySet()

        val result = linkedSetOf<CalcLimitation>()
        val live = request.hnsLiveBattleState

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
                if (moveId == MOVE_SUCKER_PUNCH &&
                    live?.fieldStatuses?.let { HnsFieldState.decode(it).has(HnsFieldStatus.PSYCHIC_TERRAIN) } == true &&
                    live.defenderTerrainApplicability != HnsTerrainApplicability.NOT_AFFECTED
                ) {
                    result += if (live.defenderTerrainApplicability == HnsTerrainApplicability.AFFECTED) {
                        CalcLimitation.HNS_PRIORITY_BLOCKED
                    } else {
                        CalcLimitation.HNS_IMMUNITY_CONTEXT_UNVERIFIED
                    }
                }
            }
            HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_MORTAL_SPIN -> Unit
            else -> Unit
        }
        return result
    }
}
