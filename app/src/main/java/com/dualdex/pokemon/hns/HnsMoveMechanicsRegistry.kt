package com.dualdex.pokemon.hns

/**
 * How one H&S 2.0.5 move's damage semantics map onto the generation III (ADV) pipeline that
 * `@smogon/calc` 0.11.0 executes (issue #9, Gap C4a).
 *
 * The bridge forwards only `power` / `type` / `category`, which fully describes an ordinary
 * fixed-base-power attack and nothing else. H&S scales base power, reads battle state, hits
 * multiple times or deals fixed damage through a move's effect ID, so a request that clears the
 * effect gate is the only kind that may reach the engine.
 */
enum class HnsMoveMechanicsCategory {
    /**
     * `EFFECT_HIT` with no multi-hit, explosion, always-crit or unmodelled state-dependent damage
     * flag. `ignoresTargetAbility` is delegated to the request-local Group C ability layer.
     */
    ORDINARY_PROVEN_EQUIVALENT,

    /** Fixed single-hit recoil, with a separately modelled Reckless BP slot. */
    FIXED_SINGLE_HIT_RECOIL,

    /** Fixed selected hit; Heal Block and Triage are separately authorized. */
    FIXED_SINGLE_HIT_DRAIN,

    /** Singles fixed hit with separate semi-state execution and modifier authority. */
    FIXED_SINGLE_HIT_EARTHQUAKE,

    /** Singles explosion with independent execution and damage-time operands. */
    FIXED_SINGLE_HIT_EXPLOSION,

    /** Singles Surf/Whirlpool, with separately authorized underwater execution and damage. */
    FIXED_SINGLE_HIT_UNDERWATER,

    /** One damaging-strike preview at current conditions for the exact five reviewed moves. */
    FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW,

    /** Singles Belch: selection and damage require the party member's source `PartyState.ateBerry`. */
    FIXED_SINGLE_HIT_BELCH,

    /** Singles source status predicate, before base-power modifiers. */
    FIXED_SINGLE_HIT_STATUS_DOUBLE,

    /** Singles live defender floor-half predicate in the Q12 base-power accumulator. */
    FIXED_SINGLE_HIT_BRINE,

    /** Singles dynamic base power from exact effective Speeds. */
    FIXED_SINGLE_HIT_GYRO_BALL,

    /** Singles integer Speed-ratio table; defender zero is refused. */
    FIXED_SINGLE_HIT_ELECTRO_BALL,

    /** One selected hit from current live chain / Defense Curl operands. */
    FIXED_SINGLE_HIT_ROLLOUT,

    /** Fixed selected hit; subsequent pivot is outside the damage result. */
    FIXED_SINGLE_HIT_ESCAPE,

    /** Singles selected Rapid Spin hit; Sheer Force applies, and the Speed boost and cleanup are post-damage. */
    FIXED_SINGLE_HIT_RAPID_SPIN,

    /** Singles selected Mortal Spin hit (EFFECT_RAPID_SPIN, ID 794); Sheer Force applies, post-hit poison/cleanup excluded. */
    FIXED_SINGLE_HIT_MORTAL_SPIN,

    /** Singles fixed/level/percent damage (Sonic Boom, Seismic Toss, Dragon Rage, Night Shade, Super Fang). */
    FIXED_SINGLE_HIT_FIXED_DAMAGE,

    /** Singles attacker-HP-ratio scaled base power (Flail, Reversal, Eruption, Water Spout). */
    FIXED_SINGLE_HIT_HP_SCALED,

    /** Singles situational/conditional hit with explicit scope caveat (Pursuit, Assurance, Last Resort, Sucker Punch). */
    FIXED_SINGLE_HIT_SITUATIONAL,

    /** Singles weight-scaled hit (Low Kick, Grass Knot, Heavy Slam, Heat Crash). */
    FIXED_SINGLE_HIT_WEIGHT_SCALED,

    /** Singles Special move targeting physical Defense (Psyshock, Psystrike, Secret Sword). */
    FIXED_SINGLE_HIT_PSYSHOCK,

    /** Singles cross-stat attack move (Foul Play using target Attack; Body Press using user Defense). */
    FIXED_SINGLE_HIT_CROSS_STAT_ATTACK,

    /** Singles hit with post-damage/airborne-neutral/miss-crash effect outside hit damage. */
    FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT,

    /** Singles EFFECT_HIT ignoring defender Defense stages (Chip Away, Darkest Lariat). */
    FIXED_SINGLE_HIT_IGNORE_DEF_STAGES,

    /** Singles defender-HP-ratio scaled base power (Wring Out, Crush Grip). */
    FIXED_SINGLE_HIT_TARGET_HP_SCALED,

    /** Singles Facade (x2.0 Q12 BP on Burn/Poison/Paralysis/Frostbite and ignores Burn halving). */
    FIXED_SINGLE_HIT_FACADE,

    /** Singles Solar Beam/Solar Blade damaging-turn preview with x0.5 BP in Rain/Sand/Hail/Snow/Fog. */
    FIXED_SINGLE_HIT_SOLAR,

    /** Singles two-turn charge-move damaging-turn preview at current stats (excludes charge turn). */
    FIXED_SINGLE_HIT_CHARGE_PREVIEW,

    /** Singles exact live-state formula moves (Endeavor, Synchronoise, Stored Power, Freeze-Dry, Power Trip). */
    FIXED_SINGLE_HIT_EXACT_FORMULA,

    /** Singles always-critical hit; the crit is blocked only by effective Battle Armor / Shell Armor. */
    FIXED_SINGLE_HIT_ALWAYS_CRIT,

    /** Singles hit whose execution, type or base power is exact from observed live state. */
    FIXED_SINGLE_HIT_LIVE_CONDITION,

    /** Singles hit whose base power is rolled from a pinned table when it is used (Magnitude, Present). */
    FIXED_SINGLE_HIT_RANDOM_POWER,

    /** Triple Kick / Triple Axel: up to three strikes at 1x, 2x and 3x the source power. */
    ESCALATING_THREE_HIT,

    /** Plain fixed-two EFFECT_HIT; sequence stability is authorized separately. */
    FIXED_TWO_HIT_PLAIN,

    /** Plain source-selected random 2–5 multiHit EFFECT_HIT family. */
    VARIABLE_MULTI_HIT_PLAIN,

    /** Scale Shot: random 2–5 damage; its unique stat script is source-proven after loop exit. */
    VARIABLE_MULTI_HIT_SCALE_SHOT,

    /**
     * The move reads battle state the request cannot express (current HP, friendship, weight,
     * speed, consecutive use, airborne/underground target, chosen move). Its damage is not a
     * function of the request fields the calculator carries.
     */
    UNSUPPORTED_STATE_DEPENDENT,

    /**
     * The move computes damage through a different formula than the ordinary path (fixed damage,
     * OHKO, level/percent damage, defence selection, or a per-hit sequence).
     */
    UNSUPPORTED_FORMULA_DIFFERENT,

    /**
     * The move's damage reads held-item state and is refused by the dedicated C3 interaction
     * audit. This registry intentionally does not add a second, competing blocker for it.
     */
    ITEM_DEPENDENT_HANDLED_ELSEWHERE,

    /**
     * The move's effect could not be resolved from the pinned source, the move is absent from the
     * generated map, or the move is otherwise not audited. Fails closed.
     */
    UNCLASSIFIED;

    /** True when a request may pass the move-mechanics gate with no blocker from this registry. */
    val isSupportedFixedSingleHit: Boolean
        get() = this == ORDINARY_PROVEN_EQUIVALENT || this == FIXED_SINGLE_HIT_RECOIL || this == FIXED_SINGLE_HIT_DRAIN || this == FIXED_SINGLE_HIT_EARTHQUAKE || this == FIXED_SINGLE_HIT_EXPLOSION || this == FIXED_SINGLE_HIT_UNDERWATER || this == FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW || this == FIXED_SINGLE_HIT_STATUS_DOUBLE || this == FIXED_SINGLE_HIT_BRINE || this == FIXED_SINGLE_HIT_GYRO_BALL || this == FIXED_SINGLE_HIT_ELECTRO_BALL || this == FIXED_SINGLE_HIT_ROLLOUT || this == FIXED_SINGLE_HIT_ESCAPE || this == FIXED_SINGLE_HIT_RAPID_SPIN || this == FIXED_SINGLE_HIT_BELCH || this == FIXED_SINGLE_HIT_MORTAL_SPIN || this == FIXED_SINGLE_HIT_FIXED_DAMAGE || this == FIXED_SINGLE_HIT_HP_SCALED || this == FIXED_SINGLE_HIT_SITUATIONAL || this == FIXED_SINGLE_HIT_WEIGHT_SCALED || this == FIXED_SINGLE_HIT_PSYSHOCK || this == FIXED_SINGLE_HIT_CROSS_STAT_ATTACK || this == FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT || this == FIXED_SINGLE_HIT_IGNORE_DEF_STAGES || this == FIXED_SINGLE_HIT_TARGET_HP_SCALED || this == FIXED_SINGLE_HIT_FACADE || this == FIXED_SINGLE_HIT_SOLAR || this == FIXED_SINGLE_HIT_CHARGE_PREVIEW || this == FIXED_SINGLE_HIT_EXACT_FORMULA || this == FIXED_SINGLE_HIT_ALWAYS_CRIT || this == FIXED_SINGLE_HIT_LIVE_CONDITION || this == FIXED_SINGLE_HIT_RANDOM_POWER

    /** Arithmetic eligibility for one strike, never a sequence-stability verdict. */
    val isSupportedSelectedStrike: Boolean
        get() = isSupportedFixedSingleHit || this == FIXED_TWO_HIT_PLAIN || this == VARIABLE_MULTI_HIT_PLAIN || this == VARIABLE_MULTI_HIT_SCALE_SHOT || this == ESCALATING_THREE_HIT

    val isSupportedForOrdinaryDamage: Boolean
        get() = this == ORDINARY_PROVEN_EQUIVALENT
}

/**
 * The audited mechanics decision for one exact H&S move.
 *
 * [moveId] is the build's own numeric `enum Move` value and is the only lookup key.
 * [effect] is the exact `enum BattleMoveEffects` symbol when the pinned source declares one
 * unambiguously; null means the effect was conditional/computed and must be treated as unknown.
 * [category] and [rationale] are for diagnostics and documentation.
 */
data class HnsMoveMechanicsEntry(
    val moveId: Int?,
    val effect: String?,
    val category: HnsMoveMechanicsCategory,
    val rationale: String
) {
    /**
     * True when this registry must add `HNS_MOVE_MECHANICS_NOT_MODELLED`. An item-dependent move
     * is excluded because the C3 item audit already refuses it.
     */
    val requiresBlock: Boolean
        get() = !category.isSupportedSelectedStrike &&
            category != HnsMoveMechanicsCategory.ITEM_DEPENDENT_HANDLED_ELSEWHERE
}

/**
 * Capability audit of every H&S 2.0.5 move's damage semantics against the generation III pipeline.
 *
 * Source: `pokehns-expansion` commit `1f42b74dff0e9fe942419845d040663dd829a973`.
 *
 * The ordinary set is generated from the pinned source by
 * `tools/hns-move-mechanics/generate_hns_move_effects.py`; it is derived from the exact
 * `src/data/moves_info.h`, never from a hand-maintained list of move names. The registry is
 * deliberately a strict allow-list: ordinary moves and the separate generated fixed-single-hit
 * recoil family are admitted. Item-dependent and other move shapes remain independently refused.
 */
object HnsMoveMechanicsRegistry {

    /** `EFFECT_OHKO`: Guillotine, Horn Drill, Fissure, Sheer Cold. Damage is the target's current HP. */
    val ohkoMoveIds: Set<Int> = setOf(12, 32, 90, 329)

    /** Every admitted `DoFixedDamageMoveCalc` move: fixed, level, percent, Psywave and one-hit KO damage. */
    val fixedSingleHitFixedDamageMoveIds: Set<Int> = setOf(49, 69, 82, 101, 149, 162) + ohkoMoveIds

    /** Post-beta Singles attacker-HP-ratio scaled move IDs. */
    val fixedSingleHitHpScaledMoveIds: Set<Int> = setOf(175, 179, 284, 323)

    /** Post-beta Singles situational/conditional move IDs with explicit damageScope caveats. */
    val fixedSingleHitSituationalMoveIds: Set<Int> = setOf(206, 228, 248, 252, 264, 279, 353, 371, 372, 387, 389, 419, 610, 623, 736)

    /** Post-beta Singles Mortal Spin ID (same EFFECT_RAPID_SPIN family as Rapid Spin 229). */
    val fixedSingleHitMortalSpinMoveIds: Set<Int> = setOf(794)

    /** Post-beta Wave 2 Singles weight-scaled move IDs (Low Kick, Grass Knot, Heavy Slam, Heat Crash). */
    val fixedSingleHitWeightScaledMoveIds: Set<Int> = setOf(67, 447, 484, 535)

    /** Post-beta Wave 2 Singles Psyshock defense-swap move IDs (Psyshock, Psystrike, Secret Sword). */
    val fixedSingleHitPsyshockMoveIds: Set<Int> = setOf(473, 540, 548)

    /** Post-beta Wave 2 Singles cross-stat attack move IDs (Foul Play 492, Body Press 704). */
    val fixedSingleHitCrossStatAttackMoveIds: Set<Int> = setOf(492, 704)

    /** Post-beta Wave 3 Singles post-damage/airborne-neutral/crash-on-miss single-hit move IDs. */
    val fixedSingleHitPostDamageEffectMoveIds: Set<Int> = setOf(26, 136, 168, 239, 253, 327, 479, 509, 525, 542, 565, 758, 763, 773, 844)

    /** Post-beta Wave 3 Singles defense-stage-ignoring move IDs (Chip Away 498, Darkest Lariat 626). */
    val fixedSingleHitIgnoreDefStagesMoveIds: Set<Int> = setOf(498, 626)

    /** Post-beta Wave 3 Singles target-HP-scaled move IDs (Wring Out 378, Crush Grip 462). */
    val fixedSingleHitTargetHpScaledMoveIds: Set<Int> = setOf(378, 462)

    /** Post-beta Wave 3 Singles Facade ID (263). */
    val fixedSingleHitFacadeMoveIds: Set<Int> = setOf(263)

    /** Post-beta Wave 3 Singles Solar Beam/Solar Blade IDs (76, 632). */
    val fixedSingleHitSolarMoveIds: Set<Int> = setOf(76, 632)

    /** Post-beta Wave 3 Singles two-turn charge-preview move IDs (Razor Wind 13, Skull Bash 130, Sky Attack 143, Meteor Beam 728). */
    val fixedSingleHitChargePreviewMoveIds: Set<Int> = setOf(13, 130, 143, 728)

    /** Post-beta Wave 3 Singles exact live-state formula move IDs (Endeavor 283, Synchronoise 485, Stored Power 500, Freeze-Dry 573, Power Trip 644). */
    val fixedSingleHitExactFormulaMoveIds: Set<Int> = setOf(283, 485, 500, 573, 644)

    /** Wave 4 Singles always-critical move IDs (Storm Throw, Frost Breath, Wicked Blow, Flower Trick). */
    val fixedSingleHitAlwaysCritMoveIds: Set<Int> = setOf(480, 524, 745, 798)

    /**
     * Wave 4 Singles hits whose execution, type or base power is an exact function of observed
     * live state: Dream Eater, Snore, Return, Frustration, Hidden Power, Weather Ball, Trump Card,
     * Punishment, Sky Drop, Burn Up, Raging Bull, Double Shock. Wave 6 adds Fury Cutter, Spit Up,
     * Echoed Voice, Retaliate, Stomping Tantrum, Rage Fist and Temper Flare.
     */
    val fixedSingleHitLiveConditionMoveIds: Set<Int> =
        setOf(138, 173, 210, 216, 218, 237, 255, 311, 376, 386, 497, 507, 514, 645, 661, 801, 815, 818, 843)

    /** Wave 6 moves whose power is rolled on use from a pinned table: Present, Magnitude. */
    val fixedSingleHitRandomPowerMoveIds: Set<Int> = setOf(217, 222)

    /** Wave 6 `EFFECT_TRIPLE_KICK` moves: Triple Kick, Triple Axel. */
    val escalatingThreeHitMoveIds: Set<Int> = setOf(167, 741)

    /**
     * Reflect-damage moves (Counter 68, Mirror Coat 243, Metal Burst 368) remain explicitly refused:
     * they require live incoming damage taken earlier in the turn (`gProtectStructs.physicalDmg` /
     * `specialDmg` / `bideDmg`), which is not observable at the pre-action battle menu.
     */
    val deferredIncomingDamageMoveIds: Set<Int> = setOf(68, 243, 368)

    /**
     * Effects whose damage depends on battle state the request shape cannot express. Used only to
     * give a precise rationale; the allow-list decision is [Hns205MoveEffects.ordinaryMoveIds].
     */
    private val stateDependentEffects: Set<String> = setOf(
        "EFFECT_FACADE",
        "EFFECT_BRINE",
        "EFFECT_RETURN",
        "EFFECT_FRUSTRATION",
        "EFFECT_FLAIL",
        "EFFECT_WEATHER_BALL",
        "EFFECT_SOLAR_BEAM",
        "EFFECT_PURSUIT",
        "EFFECT_ASSURANCE",
        "EFFECT_REVENGE",
        "EFFECT_PUNISHMENT",
        "EFFECT_POWER_BASED_ON_USER_HP",
        "EFFECT_MAGNITUDE",
        "EFFECT_PRESENT",
        "EFFECT_SPIT_UP",
        "EFFECT_TRUMP_CARD",
        "EFFECT_FURY_CUTTER",
        "EFFECT_ROLLOUT",
        "EFFECT_STORED_POWER",
        "EFFECT_ELECTRO_BALL",
        "EFFECT_GYRO_BALL",
        "EFFECT_LOW_KICK",
        "EFFECT_HEAT_CRASH",
        "EFFECT_NATURE_POWER",
        "EFFECT_BEAT_UP",
        "EFFECT_BIDE",
        "EFFECT_REFLECT_DAMAGE",
        "EFFECT_MULTI_HIT",
        "EFFECT_DOUBLE_HIT",
        "EFFECT_TRIPLE_KICK"
    )

    /** Effects whose damage uses a different formula than the ordinary path. */
    private val formulaDifferentEffects: Set<String> = setOf(
        "EFFECT_HIDDEN_POWER",
        "EFFECT_FOUL_PLAY",
        "EFFECT_BODY_PRESS",
        "EFFECT_PSYSHOCK",
        "EFFECT_FIXED_HP_DAMAGE",
        "EFFECT_LEVEL_DAMAGE",
        "EFFECT_FIXED_PERCENT_DAMAGE",
        "EFFECT_ENDEAVOR",
        "EFFECT_FINAL_GAMBIT",
        "EFFECT_OHKO"
    )

    /**
     * Classifies [moveId]'s damage mechanics. A null, absent or unresolved ID is
     * [HnsMoveMechanicsCategory.UNCLASSIFIED] and requires a blocker (fail closed).
     */
    fun classify(moveId: Int?): HnsMoveMechanicsEntry {
        if (moveId == null) {
            return HnsMoveMechanicsEntry(
                moveId = null,
                effect = null,
                category = HnsMoveMechanicsCategory.UNCLASSIFIED,
                rationale = "Move ID is absent; damage mechanics cannot be proven."
            )
        }

        if (moveId in HnsMoveItemInteractionRegistry.auditedMoveIds()) {
            return HnsMoveMechanicsEntry(
                moveId = moveId,
                effect = Hns205MoveEffects.effectById[moveId],
                category = HnsMoveMechanicsCategory.ITEM_DEPENDENT_HANDLED_ELSEWHERE,
                rationale = "Move reads held-item state; refused by the C3 item-interaction audit."
            )
        }

        if (moveId in Hns205MoveEffects.fixedTwoHitPlainMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_HIT", HnsMoveMechanicsCategory.FIXED_TWO_HIT_PLAIN,
                "Pinned plain fixed-two strikes; requires independent sequence authority.")
        }

        if (moveId in Hns205MoveEffects.variableMultiHitPlainMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_HIT", HnsMoveMechanicsCategory.VARIABLE_MULTI_HIT_PLAIN,
                "Pinned plain random-count multiHit strikes; count authority and sequence stability are separate.")
        }

        if (moveId in Hns205MoveEffects.variableMultiHitScaleShotMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_HIT", HnsMoveMechanicsCategory.VARIABLE_MULTI_HIT_SCALE_SHOT,
                "Scale Shot descriptor is exact; its stat effect runs only after the repeated damage loop exits.")
        }

        if (moveId in Hns205MoveEffects.ordinaryMoveIds) {
            return HnsMoveMechanicsEntry(
                moveId = moveId,
                effect = "EFFECT_HIT",
                category = HnsMoveMechanicsCategory.ORDINARY_PROVEN_EQUIVALENT,
                rationale = "EFFECT_HIT with no multi-hit, explosion, always-crit or " +
                    "unmodelled state-dependent damage flag in the pinned source."
            )
        }

        if (moveId in Hns205MoveEffects.fixedSingleHitRecoilMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_RECOIL",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RECOIL,
                "Pinned fixed single hit; recoil follows damage, Reckless uses its exact BP slot.")
        }

        if (moveId in Hns205MoveEffects.fixedSingleHitDrainMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_ABSORB",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_DRAIN,
                "Pinned fixed selected hit; pre-hit execution and effective priority require live authority.")
        }

        if (moveId in Hns205MoveEffects.fixedSingleHitEarthquakeMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_EARTHQUAKE",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EARTHQUAKE,
                "Pinned Singles hit; exact semi-state and effect-specific modifiers require live authority.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitExplosionMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_HIT",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EXPLOSION,
                "Pinned Singles explosion; Damp gate precedes HP=0 and modern selected-hit damage.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitUnderwaterMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_HIT",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_UNDERWATER,
                "Pinned Singles Surf/Whirlpool hit; neutral or underwater execution, post-hit wrap excluded.")
        }
        if (moveId in Hns205MoveEffects.semiInvulnerablePreviewMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_SEMI_INVULNERABLE",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW,
                "Pinned one-strike damaging-turn preview; preparation and future battle state are not predicted.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitStatusDoubleMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_DOUBLE_POWER_ON_ARG_STATUS",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_STATUS_DOUBLE,
                "Pinned Singles pre-hit status power; post-hit status effects excluded.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitBrineMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_BRINE",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_BRINE,
                "Pinned Singles live defender floor-half Q12 base-power modifier.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitGyroBallMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_GYRO_BALL",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_GYRO_BALL,
                "Pinned Singles dynamic power from source effective Speeds.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitElectroBallMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_ELECTRO_BALL",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ELECTRO_BALL,
                "Pinned Singles integer effective-Speed ratio table; undefined zero divisor refused.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitRolloutMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_ROLLOUT",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ROLLOUT,
                "Pinned Singles selected hit from authoritative current chain state.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitEscapeMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_HIT_ESCAPE",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ESCAPE,
                "Pinned fixed selected hit; later pivot handling does not change damage.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitRapidSpinMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_RAPID_SPIN",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RAPID_SPIN,
                "Pinned Singles selected hit; Speed boost and move-end cleanup do not change damage.")
        }
        if (moveId in Hns205MoveEffects.fixedSingleHitBelchMoveIds) {
            return HnsMoveMechanicsEntry(moveId, "EFFECT_BELCH",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_BELCH,
                "Pinned Singles Belch; selection requires this party member's source ateBerry flag.")
        }
        if (moveId in fixedSingleHitMortalSpinMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId] ?: "EFFECT_RAPID_SPIN",
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_MORTAL_SPIN,
                "Pinned Singles Mortal Spin selected hit; Sheer Force applies, post-hit poison and hazard cleanup excluded.")
        }
        if (moveId in fixedSingleHitFixedDamageMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FIXED_DAMAGE,
                "Pinned fixed/level/percent/Psywave/one-hit-KO damage hit; Group C type/ability immunities apply before fixed damage.")
        }
        if (moveId in fixedSingleHitHpScaledMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_HP_SCALED,
                "Pinned Singles HP-ratio scaled hit; requires authoritative live attacker current and max HP.")
        }
        if (moveId in fixedSingleHitSituationalMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SITUATIONAL,
                "Pinned Singles situational hit with explicit damageScope caveat for unforecasted turn conditions.")
        }
        if (moveId in fixedSingleHitWeightScaledMoveIds) {
            val resolvedEffect = Hns205MoveEffects.effectById[moveId]
                ?: if (moveId == 67) "EFFECT_LOW_KICK" else null
            return HnsMoveMechanicsEntry(moveId, resolvedEffect,
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_WEIGHT_SCALED,
                "Pinned Singles weight-scaled hit; requires authoritative live species weights and models Heavy/Light Metal and Float Stone.")
        }
        if (moveId in fixedSingleHitPsyshockMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_PSYSHOCK,
                "Pinned Singles Special hit targeting physical Defense (swapped by Wonder Room); usesDefStat abilities follow source CalcDefenseStat.")
        }
        if (moveId in fixedSingleHitCrossStatAttackMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_CROSS_STAT_ATTACK,
                "Pinned Singles cross-stat attack hit (Foul Play reads defender Attack/stage; Body Press reads attacker Defense/stage).")
        }
        if (moveId in fixedSingleHitPostDamageEffectMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT,
                "Pinned Singles selected hit; post-damage, airborne-neutral, or miss-crash side effects do not alter hit damage (Reckless modelled for recoil-if-miss).")
        }
        if (moveId in fixedSingleHitIgnoreDefStagesMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_IGNORE_DEF_STAGES,
                "Pinned Singles EFFECT_HIT ignoring defender Defense stat stages.")
        }
        if (moveId in fixedSingleHitTargetHpScaledMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_TARGET_HP_SCALED,
                "Pinned Singles defender-HP-ratio scaled hit; requires authoritative live defender HP and max HP.")
        }
        if (moveId in fixedSingleHitFacadeMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FACADE,
                "Pinned Singles Facade; doubles Q12 base power on Burn/Poison/Paralysis/Frostbite and ignores Burn halving.")
        }
        if (moveId in fixedSingleHitSolarMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SOLAR,
                "Pinned Singles Solar damaging-turn preview; halves Q12 base power in Rain, Sandstorm, Hail, Snow, or Fog.")
        }
        if (moveId in fixedSingleHitChargePreviewMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_CHARGE_PREVIEW,
                "Pinned Singles two-turn charge-move damaging-turn preview at current stats; charge turn excluded.")
        }
        if (moveId in fixedSingleHitExactFormulaMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EXACT_FORMULA,
                "Pinned Singles exact live-state formula hit (Endeavor, Synchronoise, Stored Power, Power Trip, Freeze-Dry).")
        }
        if (moveId in fixedSingleHitAlwaysCritMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ALWAYS_CRIT,
                "Pinned Singles alwaysCriticalHit strike; only effective Battle Armor / Shell Armor (or refused Lucky Chant) blocks the crit.")
        }
        if (moveId in fixedSingleHitLiveConditionMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_LIVE_CONDITION,
                "Pinned Singles hit whose execution, type or base power is read from observed live state; any unread operand refuses.")
        }
        if (moveId in fixedSingleHitRandomPowerMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RANDOM_POWER,
                "Pinned Singles hit with a power table rolled on use; the engine lists every tier at its exact weight.")
        }
        if (moveId in escalatingThreeHitMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId],
                HnsMoveMechanicsCategory.ESCALATING_THREE_HIT,
                "Pinned three-strike move at 1x, 2x and 3x source power; count and sequence stability are authorized separately.")
        }
        if (moveId in deferredIncomingDamageMoveIds) {
            return HnsMoveMechanicsEntry(moveId, Hns205MoveEffects.effectById[moveId] ?: "EFFECT_REFLECT_DAMAGE",
                HnsMoveMechanicsCategory.UNSUPPORTED_STATE_DEPENDENT,
                "Reflect-damage move requires incoming damage received earlier in the turn, which is not observed at the pre-action battle menu.")
        }
        val effect = Hns205MoveEffects.effectById[moveId]
        if (effect == null) {
            return HnsMoveMechanicsEntry(
                moveId = moveId,
                effect = null,
                category = HnsMoveMechanicsCategory.UNCLASSIFIED,
                rationale = "Effect is absent, conditional or computed in the pinned source; " +
                    "the build's active branch is not resolved, so this move fails closed."
            )
        }
        val category = when (effect) {
            in stateDependentEffects -> HnsMoveMechanicsCategory.UNSUPPORTED_STATE_DEPENDENT
            in formulaDifferentEffects -> HnsMoveMechanicsCategory.UNSUPPORTED_FORMULA_DIFFERENT
            else -> HnsMoveMechanicsCategory.UNCLASSIFIED
        }
        return HnsMoveMechanicsEntry(
            moveId = moveId,
            effect = effect,
            category = category,
            rationale = "Pinned effect $effect is not the ordinary EFFECT_HIT damage path."
        )
    }
}
