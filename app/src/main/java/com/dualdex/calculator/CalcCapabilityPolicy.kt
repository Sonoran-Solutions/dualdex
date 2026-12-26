package com.dualdex.calculator

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ModernDataPack
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hasMoveByName
import com.dualdex.pokemon.hasSpeciesByName
import com.dualdex.pokemon.nextwave.CalcEngineFamily
import com.dualdex.pokemon.nextwave.NextWaveHackCatalog
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.pokemon.unbound.UnboundSpeciesTable
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust

/**
 * How much confidence the application is allowed to show for one damage calculation.
 *
 * The order is the trust order: a verdict may only be lowered, never raised.
 */
enum class CalcSupport {
    /**
     * The exact running ROM is a supported build and every input of this calculation is
     * representable by the bridge, so the number may be presented as verified.
     */
    VERIFIED,

    /**
     * The calculation comes from the documented ruleset, but at least one input is not covered by
     * evidence for this exact build (or the running ROM is not exact-verified). The number must be
     * presented as an approximation, never as a verified result.
     *
     * This is the ceiling for Heart & Soul 2.0.5 and Unbound CFRU.
     */
    ESTIMATED,

    /**
     * No damage number may be produced. Either the build has no documented calculator capability,
     * the request names data the active build cannot resolve, or it depends on an input the games
     * cannot produce.
     */
    UNSUPPORTED
}

/**
 * Why a calculation is not fully verified.
 *
 * Every value is a documented, testable reason. Its exhaustive [disposition] separates ordinary
 * confidence limits, named mechanics that can be ignored, and hard refusals.
 */
enum class CalcLimitation {
    /** Unbound CFRU arithmetic is source-approximate and covers ordinary single hits in Singles. */
    UNBOUND_CFRU_SOURCE_APPROXIMATE,

    /** Tier-B engine estimate for ordinary single hits in Singles on verified Expansion/CFRU hacks. */
    TIER_B_ESTIMATED_ENGINE,

    /**
     * Verified non-retail Gen III (`Vanilla`/`pokeemerald`) ROM hack routed to the Generation III
     * calculator pipeline as an estimate because hack-specific stat/move/ability edits are not
     * individually audited.
     */
    VANILLA_GEN3_HACK_ESTIMATED,

    /**
     * Active Vanilla Gen III live battle snapshots do not read player badge flags from save memory,
     * so live forecasts cannot assert unbadged vs ×1.1 badge-boosted stats and are capped at
     * [CalcSupport.ESTIMATED].
     */
    VANILLA_LIVE_BADGE_BOOST_UNREAD,

    /** Non-retail Gen III hack calculator authorization requires an exact SHA-256 verified ROM. */
    VANILLA_GEN3_HACK_ROM_NOT_EXACT_VERIFIED,

    /** Tier-B calculator authorization requires an exact SHA-256 verified ROM. */
    TIER_B_ROM_NOT_EXACT_VERIFIED,

    /**
     * The hack's ROM and memory layout are unverified, so only user-entered matchups are calculated
     * and every live read is refused with [LIVE_INPUTS_NOT_VERIFIED].
     */
    UNVERIFIED_PROFILE_MANUAL_ONLY,

    /** The hack limits EVs (Run & Bun removes them), so the supplied EVs were lowered to its cap. */
    EV_CAP_ENFORCED,

    /**
     * The hack has the Fairy type or a per-move physical/special split, but is estimated with the
     * vanilla Generation III engine, which has neither. Matchups that depend on them are refused with
     * [VANILLA_GEN3_FAIRY_NOT_MODELLED] or [VANILLA_GEN3_CATEGORY_NOT_MODELLED].
     */
    VANILLA_GEN3_HACK_RULES_DIFFER,

    /** A Fairy-type Pokemon or move in a hack whose Generation III engine has no Fairy type. */
    VANILLA_GEN3_FAIRY_NOT_MODELLED,

    /** The hack's per-move category for this move differs from the engine's type-based one. */
    VANILLA_GEN3_CATEGORY_NOT_MODELLED,

    /** The move is outside the supported Tier-B ordinary-hit Singles schema. */
    TIER_B_MOVE_NOT_MODELLED,

    /** A supplied ability or held item is outside the supported Tier-B operand schema. */
    TIER_B_MODIFIER_NOT_MODELLED,

    /** A party forecast uses catalogue typing and assumes neutral unobserved abilities. */
    UNBOUND_PARTY_OPERANDS_ASSUMED,

    /** Unbound calculator authorization requires the pinned exact runtime SHA-256. */
    UNBOUND_ROM_NOT_EXACT_VERIFIED,

    /** The mapped move has not been admitted to the bounded ordinary-hit implementation. */
    UNBOUND_MOVE_NOT_MODELLED,

    /** The active Unbound battle's format and effective inputs are unavailable to the calculator. */
    UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE,

    /** A supplied ability or held item is outside the production Unbound bridge's supported domain. */
    UNBOUND_MODIFIER_NOT_MODELLED,

    /** The running ROM bytes are not the exact build this profile was verified against. */
    ROM_NOT_EXACT_VERIFIED,

    /**
     * This build has no verified SHA-256 in its profile, so no runtime can ever satisfy the exact
     * ROM gate and the build can never reach [CalcSupport.VERIFIED].
     */
    BUILDS_NOT_HASH_VERIFIED,

    /**
     * H&S 2.0.5 challenge settings (`SaveBlock3.challengeSettings`) can change damage-relevant
     * state (EV application, base-stat equalization, species types, ability and move data) and
     * could not be read from live memory, hold an invalid status, or have required fields unobserved.
     */
    CHALLENGE_SETTINGS_UNREADABLE,

    /** H&S 2.0.5 held items are not an authoritative table in this build. */
    HELD_ITEM_DATA_NOT_AUTHORITATIVE,

    /** The named ability's damage effect is not modelled for the active ruleset. */
    ABILITY_NOT_MODELLED,

    /** The named item's damage effect is not modelled for the active ruleset. */
    ITEM_NOT_MODELLED,

    /**
     * The build's damage-rule toggle for move category (`challengeSettings.optionStyle`, bound to
     * the "PHYS/SP SPLIT" row of the in-game Mode tab). Raw value 0 (`PER_MOVE_SPLIT`) selects
     * per-move category where a move's own `category` field decides physical/special; raw value 1
     * (`TYPE_BASED`) selects `gTypesInfo[effectiveType].damageCategory`. Unread, so the active
     * category rule is unknown.
     */
    CATEGORY_SPLIT_TOGGLE_UNREADABLE,

    /**
     * The build's "ADD FAIRY TYPE" toggle. Turning it off deletes the Fairy type: species revert to
     * their pre-Fairy typings and Fairy moves are retyped. Unread, so the defender's types are
     * unknown.
     */
    FAIRY_TOGGLE_UNREADABLE,

    /** The build's "RANDOM TYPES" toggle rewrites species typings at random. Unread. */
    RANDOM_TYPES_UNREADABLE,

    /** The build's "RANDOM TYPE EFFECTIVENESS" toggle remaps the attacking type in the chart. Unread. */
    RANDOM_TYPE_EFFECTIVENESS_UNREADABLE,

    /**
     * The Heart & Soul 2.0.5 modern type chart (Fairy type present; Steel does not resist Ghost/Dark)
     * is not modelled by the generation III calculation pipeline (Gap C).
     */
    HNS_TYPE_CHART_NOT_MODELLED,

    /**
     * An authoritative live effective ability could not be read from live memory (unobserved,
     * party slot mismatch, bench Pokemon, faint window, or out-of-domain ID), or an H&S manual
     * participant has an unspecified ability.
     */
    HNS_EFFECTIVE_ABILITY_UNREADABLE,

    /**
     * The Heart & Soul 2.0.5 ability's damage effect is not modelled by the calculator pipeline.
     */
    HNS_ABILITY_EFFECT_NOT_MODELLED,

    /** The ability ID/name is present, but its pinned capability classification is unresolved. */
    HNS_ABILITY_EFFECT_UNCLASSIFIED,

    /** A supplied ability name and numeric ability ID identify different pinned abilities. */
    HNS_ABILITY_IDENTITY_NOT_AUTHORITATIVE,

    /** A source-dependent immunity operand could not be proven from pinned move/request data. */
    HNS_IMMUNITY_CONTEXT_UNVERIFIED,

    /** A Mold Breaker-family attacker could suppress a relevant defender immunity. */
    HNS_MOLD_BREAKER_SUPPRESSION_NOT_MODELLED,

    /** Historical diagnostic retained for saved reports; production no longer emits it. */
    @Deprecated("Attacker Flash Fire is modelled from the observed activation payload; unread state uses HNS_ABILITY_CONDITION_UNVERIFIED")
    HNS_FLASH_FIRE_BOOST_NOT_MODELLED,

    /**
     * An authoritative live current held item could not be read from live memory (unobserved,
     * party-slot mismatch, faint window, doubles ambiguity, or out-of-domain ID), so the current
     * battle item is unknown. Distinct from an observed `ITEM_NONE`, which means explicitly no item
     * (issue #9, Gap C3).
     */
    HNS_EFFECTIVE_ITEM_UNREADABLE,

    /**
     * The Heart & Soul 2.0.5 held item is identity-known but its damage effect is not modelled by
     * the calculator pipeline (issue #9, Gap C3).
     */
    HNS_ITEM_EFFECT_NOT_MODELLED,

    /** The item ID/name is present, but its pinned capability classification is unresolved. */
    HNS_ITEM_EFFECT_UNCLASSIFIED,

    /**
     * A supplied item identity could not be tied to the exact H&S 2.0.5 item catalogue, so no
     * capability can be established for it (issue #9, Gap C3).
     */
    HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE,

    /**
     * The selected H&S 2.0.5 move's damage semantics read held-item state (attacker item
     * identity, defender item presence, or item absence) and that interaction is not
     * explicitly reproduced by this calculator (issue #9, Gap C3).
     *
     * Static item capability is not context-free: an item whose own hold effect never
     * touches the ordinary damage path can still determine Fling's base power, double
     * Acrobatics in the absence of an item, or add Knock Off's x1.5. The authorized
     * request strips supported items before the engine, which destroys exactly that
     * input, so the move must be refused before it ever reaches the engine rather than
     * allowed to no-op.
     */
    HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED,

    /**
     * The Heart & Soul 2.0.5 held-item system is not modelled by the calculator pipeline (Gap C3).
     */
    @Deprecated("Superseded by HNS_EFFECTIVE_ITEM_UNREADABLE, HNS_ITEM_EFFECT_NOT_MODELLED, and HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE")
    HNS_HELD_ITEM_SYSTEM_NOT_MODELLED,

    /**
     * The Heart & Soul 2.0.5 ability system is not modelled by the calculator pipeline (Gap C2).
     */
    @Deprecated("Superseded by HNS_EFFECTIVE_ABILITY_UNREADABLE and HNS_ABILITY_EFFECT_NOT_MODELLED")
    HNS_ABILITY_SYSTEM_NOT_MODELLED,

    /**
     * The request contains a type that cannot be represented in the type chart.
     */
    UNREPRESENTABLE_TYPE_NOT_MODELLED,

    /**
     * The Heart & Soul 2.0.5 "RANDOM TYPES" challenge is active in live memory, which is not modelled
     * by the calculator.
     */
    RANDOM_TYPES_ACTIVE_NOT_MODELLED,

    /**
     * The Heart & Soul 2.0.5 "RANDOM TYPE EFFECTIVENESS" challenge is active in live memory, which is
     * not modelled by the calculator.
     */
    RANDOM_TYPE_EFFECTIVENESS_ACTIVE_NOT_MODELLED,

    /**
     * The build's generation III badge boost (a flat x1.1 damage modifier for the player's side)
     * is active and has no equivalent in the request shape. This remains the next production
     * blocker now that the blanket held-item blocker has been replaced by conditional item
     * capability (issue #9, Gap C3 -> Gap C4).
     *
     * C4a audited the exact insertion point (post-stat-stage, composed in UQ4.12 and applied once
     * to the stat) and deliberately leaves this blocker in place: the authoritative badge flag
     * state lives in save memory behind `FlagGet` and is not read by DualDex, so a caller cannot
     * supply proven runtime badge state and the calculator must not fabricate it. See
     * docs/HNS_2_0_5_CALCULATOR_CAPABILITY.md §8.1.
     */
    BADGE_BOOST_NOT_MODELLED,

    /**
     * The H&S `tx_Challenges_BaseStatEqualizer` challenge replaces every non-HP base stat with a
     * fixed value (100 / 255 / 500) when it is active
     * (`GetBaseStatEqualizerValue`, `[src/challenge_menu.c:2359]`,
     * `[src/pokemon.c:3750]`). DualDex passes the pinned species' ordinary base stats, so an
     * active equalizer silently changes every damage-relevant stat. Blocked fail-closed (issue #9,
     * Gap C4a).
     */
    HNS_BASE_STAT_EQUALIZER_NOT_MODELLED,

    /**
     * The H&S `tx_Random_Moves` challenge rerolls a Pokemon's learned moves at acquisition
     * (`RandomizerFeatureEnabled(RANDOMIZE_LEARNSET)`, `[src/pokemon.c:3954]`). The calculator
     * never consults the observed party moveset, so when the challenge is active the selected move
     * cannot be proven to be the authoritative current learned move. Blocked fail-closed
     * (issue #9, Gap C4a).
     */
    HNS_RANDOM_MOVES_ACTIVE_NOT_MODELLED,

    /**
     * The selected H&S move's effect is not the ordinary `EFFECT_HIT` damage path, or its effect
     * could not be resolved from the pinned source, so the calculator cannot prove that the
     * generation III pipeline reproduces its damage semantics (issue #9, Gap C4a).
     *
     * This is the move-mechanics counterpart of the item-interaction gate: the bridge forwards
     * only `power` / `type` / `category`, which describes an ordinary fixed-base-power attack and
     * nothing else. Moves that read state, scale with HP/friendship/weight/speed, hit multiple
     * times, deal fixed damage, or otherwise alter the base power must fail here rather than let
     * the engine compute a confident but wrong number.
     */
    HNS_PRIORITY_BLOCKED,
    HNS_SEMI_INVULNERABLE_STATE_UNKNOWN,
    HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED,
    /** Belch: `gBattleStruct->partyState[side][slot].ateBerry` was not read for this party member. */
    HNS_BELCH_BERRY_STATE_UNKNOWN,
    /** Belch: the authoritative party member has observed `ateBerry == false`; the move is unusable. */
    HNS_BELCH_BERRY_NOT_EATEN,
    HNS_DAMP_BLOCKS_EXPLOSION,
    HNS_EXPLOSION_EXECUTION_UNKNOWN,
    HNS_HEAL_BLOCK_ACTIVE,
    HNS_HEAL_BLOCK_STATE_UNKNOWN,
    HNS_MOVE_MECHANICS_NOT_MODELLED,

    /**
     * The request would exercise a damage modifier whose H&S placement/rounding differs from the
     * ADV pipeline (issue #9, Gap C4a).
     *
     * The C4a arithmetic audit proved the bare base formula matches
     * (`power * Atk * (2L/5+2) / Def / 50 + 2`), but H&S applies the random roll *before* STAB,
     * type effectiveness, burn and screens, and composes each modifier in UQ4.12 half-down,
     * whereas `@smogon/calc` 0.11.0 applies burn/screens/weather before adding +2 and applies
     * STAB/type before the roll. Source goldens show the two produce different integer ranges for
     * STAB, super-effective and burned cases, so a request that exercises any of those modifiers
     * cannot be published from this host.
     */
    HNS_DAMAGE_MODIFIER_ORDER_NOT_MODELLED,

    /**
     * An active H&S battle's mutable damage operands are not authoritatively observed, so the
     * static species/move request is not the live truth (issue #9, Gap C4a R1).
     *
     * H&S rewrites damage operands during battle that static species/move data cannot establish:
     * `SET_BATTLER_TYPE` changes current effective types (Soak), Power Trick swaps the raw
     * `gBattleMons` battle stat words, and `SetTypeBeforeUsingMove` can force the current move's
     * type to Electric (Ion Deluge / Electrify) without changing its static effect ID. The
     * boundary supplies effective types and raw battle stat words from the exact-trusted live
     * reader. A request still fails closed when a required live value is unreadable or a remaining
     * operand (such as an active dynamic move retype or transient damage state) has no supported
     * calculation path. The check is per class; see §10.5 and the current production subset in
     * §14.9.
     */
    HNS_LIVE_BATTLE_STATE_NOT_MODELLED,

    /** The pinned target class has no agreed live target count; no guessed spread modifier. */
    HNS_DOUBLES_TARGET_COUNT_NOT_MODELLED,
    HNS_DOUBLES_PARTNER_STATE_UNKNOWN,
    /** Partner entry writers may still mutate current operands; missing phase is never neutral. */
    HNS_DOUBLES_SWITCH_IN_UNSETTLED,
    HNS_DOUBLES_SELECTED_TARGET_UNRESOLVED,
    HNS_DOUBLES_SUPPRESSION_UNRESOLVED,

    /** Unread/disagreeing topology or caller format contradicting the observed 2/4 battlers. */
    HNS_LIVE_BATTLE_FORMAT_NOT_MODELLED,

    /**
     * A vanilla Generation III **Doubles** request carries an active Reflect or Light Screen, whose
     * cartridge arithmetic this pipeline does not reproduce.
     *
     * The pinned engines apply the Doubles screen inside `CalculateBaseDamage` with a deliberately
     * *integer* operation order —
     * `if ((gBattleTypeFlags & BATTLE_TYPE_DOUBLE) && CountAliveMonsInBattle(BATTLE_ALIVE_DEF_SIDE) == 2)
     *      damage = 2 * (damage / 3);` (identical text in `pret/pokefirered src/pokemon.c:2547`
     * and `pret/pokeemerald src/pokemon.c:3270`) — so the division by 3
     * happens on the pre-roll value and is floored *before* the multiply. The shipped
     * `@smogon/calc` 0.11.0 ADV pipeline instead applies `floor(damage * 2 / 3)` to the rolled
     * value, which differs by one on fourteen of the sixteen rolls (for the Strength fixture:
     * the cartridge yields 35-42, the pipeline yields 36-43).
     *
     * The branch is also conditional on live state the request shape cannot express: the cartridge
     * takes `2 * (damage / 3)` only while **both** defending battlers are present, and falls back to
     * `damage / 2` otherwise. There is no target-presence operand, so a request cannot select the
     * correct branch even in principle.
     *
     * Because `VANILLA_GEN3` advertises `CalcSupport.VERIFIED`, leaving this shape computable would
     * let the application publish a number that differs from the cartridge under a Verified label.
     * The gate therefore refuses the request instead of presenting a confident wrong vector. It is
     * scoped to Doubles plus an active screen: Singles screens remain on the verified surface, the
     * vanilla engine keeps its documented pipeline order, and the Doubles **spread** reduction is
     * refused separately by [VANILLA_DOUBLES_SPREAD_NOT_MODELLED].
     */
    VANILLA_DOUBLES_SCREEN_NOT_MODELLED,

    /**
     * A vanilla Generation III **Doubles** request uses a move the shipped pipeline reduces as a
     * spread move, and the request carries no authoritative target count.
     *
     * The pinned engines apply the reduction inside `CalculateBaseDamage` only while both opposing
     * battlers are actually present —
     * `if ((gBattleTypeFlags & BATTLE_TYPE_DOUBLE) && gBattleMoves[move].target == MOVE_TARGET_BOTH
     *      && CountAliveMonsInBattle(BATTLE_ALIVE_DEF_SIDE) == 2) damage /= 2;`
     * (`pret/pokefirered src/pokemon.c:2553` physical, `:2604` special; identical at
     * `pret/pokeemerald src/pokemon.c:3276` and `:3327`) — so Rock Slide against a single remaining
     * foe is NOT halved. The shipped `@smogon/calc` 0.11.0 ADV pipeline reduces whenever
     * `field.gameType` says Doubles, and the static request has no target-presence operand, so a
     * lone opponent would be reduced where the cartridge does not. That is the same epistemic hole
     * as [VANILLA_DOUBLES_SCREEN_NOT_MODELLED], reached through the spread branch.
     *
     * [Gen3DoublesSpreadMoves] identifies the moves the shipped pipeline actually reduces (derived
     * from the pinned decompilation and checked against the shipped bundle by the host suite). H&S
     * Doubles already fails closed for its own reasons
     * ([HNS_DOUBLES_TARGET_COUNT_NOT_MODELLED]); this limitation is the vanilla half.
     */
    VANILLA_DOUBLES_SPREAD_NOT_MODELLED,

    /**
     * The move's effective type was authoritatively observed to be rewritten to Electric by an
     * active dynamic-type mechanism (`gFieldStatuses & STATUS_FIELD_ION_DELUGE` on a Normal move,
     * or the attacker's `volatiles.electrified` on any move).
     *
     * C4e observes the field word and the attacker volatile, so the *neutral* case is now
     * authoritative. The *active* Electric retype is deliberately not published: the ordinary
     * subset's arithmetic/type evidence does not cover the forced Electric typing, so the request
     * fails closed rather than compute it with the static type (issue #9, Gap C4e).
     */
    HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED,

    /**
     * The defender's `volatiles.glaiveRush` was authoritatively observed true. `GetGlaiveRushModifier`
     * doubles the damage of any incoming move, and that x2 is not part of the ordinary-subset
     * arithmetic, so the request fails closed (issue #9, Gap C4e).
     */
    HNS_GLAIVE_RUSH_ACTIVE_NOT_MODELLED,

    /**
     * The battle-global `gFieldStatuses` word was authoritatively observed with a condition that
     * [HnsFieldContextPolicy] could not prove irrelevant to this exact request: a relevant or
     * undecidable pinned bit (Wonder Room's Defense / Sp.Def swap, a terrain boosting this move's
     * type, Gravity with a Ground move, ...) or any bit outside the reviewed pinned mask. The
     * structured causes are [CalcCapabilityVerdict.hnsFieldDecisions]; the raw word is kept in
     * [CalcCapabilityVerdict.hnsFieldDiagnostics] (issue #9, Gap C4e correction; H&S field-context
     * audit in tools/hns-field-status/field_audit.json).
     */
    HNS_FIELD_STATUS_NOT_MODELLED,

    /**
     * The attacker's `volatiles.chargeTimer` was authoritatively observed non-zero and the
     * effective move type is Electric. `src/battle_util.c` doubles an Electric move while the
     * timer is positive, and that x2 is not part of the ordinary-subset arithmetic, so the
     * request fails closed (issue #9, Gap C4e correction).
     */
    HNS_CHARGE_ACTIVE_NOT_MODELLED,

    /**
     * The defender's `volatiles.tarShot` was authoritatively observed true and the effective move
     * type is Fire. `src/battle_util.c` doubles a Fire move against a tar-shotted defender, and
     * that x2 is not part of the ordinary-subset arithmetic, so the request fails closed
     * (issue #9, Gap C4e correction).
     */
    HNS_TAR_SHOT_ACTIVE_NOT_MODELLED,

    /**
     * The persistent `volatiles.foresight` was authoritatively observed true on a participant. The
     * pinned `MulByTypeEffectiveness` bypasses a Ghost immunity for Normal/Fighting moves while it
     * is set, which the static type chart cannot express, so the request fails closed rather than
     * compute the static immunity (review round 4).
     */
    HNS_FORESIGHT_ACTIVE_NOT_MODELLED,

    /**
     * The persistent `volatiles.miracleEye` was authoritatively observed true on a participant. The
     * pinned `MulByTypeEffectiveness` bypasses a Dark immunity for Psychic moves while it is set,
     * which the static type chart cannot express, so the request fails closed (review round 4).
     */
    HNS_MIRACLE_EYE_ACTIVE_NOT_MODELLED,

    /**
     * One of the persistent grounding volatiles (`root` / `smackDown` ground the holder;
     * `telekinesis` / `magnetRise` unground it) was authoritatively observed true on a participant.
     * The pinned `IsBattlerGrounded` reads them, so a Ground-type immunity can depend on live
     * volatile state the static chart does not carry; the request fails closed (review round 4).
     */
    HNS_GROUNDING_VOLATILE_ACTIVE_NOT_MODELLED,

    /**
     * The persistent `volatiles.roostActive` was authoritatively observed true on a participant.
     * The pinned `GetBattlerTypes` removes that battler's Flying type for the turn, so the raw
     * `gBattleMons[].types` bytes are no longer the engine's effective types and the static-type
     * comparison cannot prove the request neutral. The request fails closed (review round 4).
     */
    HNS_ROOST_ACTIVE_NOT_MODELLED,

    /**
     * The persistent `volatiles.gastroAcid` was authoritatively observed true, so the pinned
     * `GetBattlerAbility()` returns `ABILITY_NONE` and the engine's effective ability is not the
     * raw `gBattleMons[].ability` identity (for example a suppressed Overgrow pinch boost). The
     * request fails closed rather than classify the suppressed identity (review round 4).
     */
    HNS_ABILITY_SUPPRESSED_NOT_MODELLED,

    /**
     * The persistent `volatiles.substitute` was authoritatively observed true on a participant.
     * The pinned `GetAdjustedDamage` redirects the computed damage away from the battler, an
     * outcome this ordinary-damage calculation does not model, so the request fails closed
     * (review round 4).
     */
    HNS_SUBSTITUTE_ACTIVE_NOT_MODELLED,

    /**
     * The persistent `volatiles.endured` was authoritatively observed true on a participant. The
     * pinned `GetAdjustedDamage` caps incoming damage at HP-1, an outcome this ordinary-damage
     * calculation does not model, so the request fails closed (review round 4).
     */
    HNS_ENDURED_ACTIVE_NOT_MODELLED,

    /**
     * An active H&S battle's gimmick state (`gBattleStruct->gimmick.activeGimmick`) could not be
     * read, so Tera/Dynamax/Z/Mega could be silently active and change STAB, stats or type
     * semantics. Unreadable fails closed (issue #9, Gap C4e).
     */
    HNS_GIMMICK_STATE_UNREADABLE,

    /**
     * A live gimmick (Tera/Dynamax/Z/Mega/Ultra Burst) was authoritatively observed active for a
     * participant. The ordinary-subset arithmetic does not model any gimmick's damage effect, so
     * the request fails closed (issue #9, Gap C4e).
     */
    HNS_GIMMICK_ACTIVE_NOT_MODELLED,

    /**
     * The attacker's authoritative live `status1` is active outside the exact modelled Guts,
     * Toxic Boost, or Flare Boost damage paths, or could not be read. Other live statuses fail
     * closed rather than letting a stale party snapshot decide (issue #9, Gap C4e).
     */
    HNS_LIVE_STATUS_NOT_MODELLED,

    /** Repeated totals require affirmative sequence authority and no ignored mechanics. */
    HNS_REPEATED_STRIKE_STATE_UNKNOWN,
    HNS_REPEATED_STRIKE_TRANSITION_NOT_MODELLED,
    HNS_REPEATED_STRIKE_CAVEAT_NOT_ALLOWED,
    /** HP-dependent calculations require a positive authoritative live HP/maxHP pair. */
    HNS_DEFENDER_HP_UNKNOWN,

    HNS_EFFECTIVE_SPEED_UNKNOWN,
    HNS_ELECTRO_BALL_DEFENDER_SPEED_ZERO,
    HNS_ROLLOUT_STATE_UNKNOWN,
    HNS_ROLLOUT_PHASE_OR_LOCK_INCONSISTENT,

    /** Required defender status word is unread or outside the pinned status domain. */
    HNS_DEFENDER_STATUS_UNKNOWN,

    /**
     * A conditionally-supported pinch ability (`Overgrow`/`Blaze`/`Torrent`/`Swarm`) applies to the
     * selected move's type, but the authoritative live HP/max HP needed to decide its 1/3-HP
     * condition was not observed. The condition cannot be assumed inactive, so the request fails
     * closed (issue #9, Gap C4e).
     */
    HNS_ABILITY_CONDITION_UNVERIFIED,

    /**
     * An active H&S battle's battle-global weather word (`gBattleWeather`) was not authoritatively
     * read. The ordinary arithmetic applies Rain/Sun modifiers, so an unread word cannot be
     * assumed clear: a live Rain or Sun battle would otherwise compute as neutral (Gap C4e
     * correction).
     */
    HNS_LIVE_WEATHER_UNKNOWN,

    /**
     * The battle-global weather word was observed, but it carries a condition the ordinary
     * arithmetic does not model (Sandstorm, Hail, Snow, Fog, Strong Winds). The request fails
     * closed instead of silently computing it as clear (Gap C4e correction).
     */
    HNS_LIVE_WEATHER_NOT_MODELLED,

    /**
     * An active H&S battle's defender-side status word (`gSideStatuses[side]`) was not
     * authoritatively read, so Reflect / Light Screen could be active and halve the incoming move.
     * An unread word cannot be assumed screenless (Gap C4e correction).
     */
    HNS_LIVE_SCREENS_UNKNOWN,

    /**
     * The defender-side status word was observed, but it carries a bit the ordinary arithmetic
     * does not model (Aurora Veil or any other side status). The request fails closed rather than
     * silently computing it without that modifier (Gap C4e correction).
     */
    HNS_LIVE_SIDE_STATUS_NOT_MODELLED,

    /**
     * The build scales type-boost held items to a later-generation percentage than the generation
     * III pipeline applies.
     */
    ITEM_BOOST_PERCENTAGE_DIFFERS,

    /** The request asks for a different generation than the resolved ruleset uses. */
    MECHANICS_GENERATION_MISMATCH,

    /** The species is not present in the pinned data for this build. */
    SPECIES_NOT_IN_PINNED_DATA,

    /** The move is not present in the pinned data for this build. */
    MOVE_NOT_IN_PINNED_DATA,

    /** Supplied stat boosts are outside the range the games can produce. */
    BOOSTS_OUT_OF_RANGE,

    /** Supplied IVs/EVs are outside the range the active build can produce. */
    STAT_VALUES_OUT_OF_RANGE,

    /**
     * Supplied level is outside the range the games can produce. The engine accepts any level and
     * returns a normal-looking number for it.
     */
    LEVEL_OUT_OF_RANGE,

    /**
     * The status string is not one the engine models. It stores an unrecognised status verbatim and
     * then treats the Pokemon as simply "has a status", which turns on the Guts and Marvel Scale
     * modifiers while skipping the burn halving.
     */
    STATUS_NOT_MODELLED,

    /**
     * A field condition was supplied that the generation III pipeline does not model.
     *
     * This is a blocking refusal rather than a downgrade because the engine is worst-behaved here:
     * it compares weather names exactly and silently ignores anything it does not recognise (so
     * "Snow" would compute as *no weather*), and it ignores `terrain` entirely.
     */
    FIELD_CONDITION_NOT_MODELLED,

    /**
     * A participant whose values came from a live memory read is missing at least one
     * damage-relevant field, and the engine cannot distinguish that gap from a neutral value.
     *
     * This is the reason an exact-verified ROM alone must not produce a verified result: a burned
     * attacker whose status the reader did not carry would otherwise be calculated as unburned and
     * labelled verified. Blocking, because there is no honest number for a participant whose state
     * is incomplete - an omitted ability is not the species' default, and an omitted stat stage is
     * not stage zero.
     */
    LIVE_PARTICIPANT_STATE_UNKNOWN,

    /**
     * A participant came from a live memory read whose values are, alone, not enough to authorize
     * the calculation. Distinct from [LIVE_PARTICIPANT_STATE_UNKNOWN] and from
     * [ROM_NOT_EXACT_VERIFIED]: this says the inputs were read but are not verified, not that a
     * field is missing and not that the ROM is unrecognised.
     */
    LIVE_INPUTS_NOT_VERIFIED,

    /** Gen 1/2 results come from the bundled `@smogon/calc` RBY/GSC engine and stay estimates. */
    GEN12_ESTIMATED_ENGINE,

    /**
     * Badge boosts were not observed (Gen 1 stat boosts) or are not modelled (Gen 2 per-type
     * bonus), so none is applied: a badged player's real damage can be about 12% higher.
     */
    GEN12_BADGE_BOOST_UNOBSERVED,

    /** The Game Boy battle readers do not expose weather or screens; none is assumed in a live battle. */
    GEN12_LIVE_FIELD_UNREAD,

    /** A status, multi-hit, one-hit-KO or state-dependent move the Gen 1/2 engine cannot answer for. */
    GEN12_MOVE_NOT_MODELLED,

    /** A held item in Gen 1, or one that does not exist in the running Gen 2 game. */
    GEN12_ITEM_NOT_MODELLED,

    /** A battler read from the game has no HP left, so it can neither attack nor be damaged. */
    GEN12_BATTLER_FAINTED,

    /** The battle's active Pokemon is not the party record it points at, so neither can be trusted. */
    GEN12_IDENTITY_CONFLICT,

    /** Conversion or a similar effect changed a battler's types; the engine only knows species types. */
    GEN12_TYPE_CHANGED,

    /** Return or Frustration without the happiness (0..255) that sets its power. */
    GEN12_HAPPINESS_UNKNOWN,

    /** Rollout, Fury Cutter or Rage by hand: the number is for the first use, later ones hit harder. */
    GEN12_FIRST_USE_POWER_ASSUMED,

    /** Gen 4/5 results come from the bundled `@smogon/calc` DPP/BW engine and stay estimates. */
    GEN45_ESTIMATED_ENGINE,

    /** A DS hack changes stats, types and moves, and only the values typed in by hand are used. */
    GEN45_HACK_DATA_NOT_INCLUDED,

    /** Fairy typings and Fairy moves use main-series values, which the hack may have changed. */
    GEN45_FAIRY_VALUES_ASSUMED,

    /** A manual Pokemon without an ability: none is applied. */
    GEN45_ABILITY_NOT_SET,

    /** Battle effects the Gen 4 reader does not decode, such as Charge or a suppressed ability. */
    GEN45_LIVE_EFFECTS_UNREAD,

    /** A status, one-hit-KO or state-dependent move the Gen 4/5 engine cannot answer for. */
    GEN45_MOVE_NOT_MODELLED,

    /** The move's damage depends on hits, power, happiness, IVs or an item that was not given. */
    GEN45_MOVE_INPUT_MISSING,

    /** The held item does not exist in this generation. */
    GEN45_ITEM_NOT_IN_GAME,

    /** The ability does not exist in this generation. */
    GEN45_ABILITY_NOT_IN_GAME,

    /** Fairy was asked for in a game that does not have it. */
    GEN45_FAIRY_NOT_IN_GAME,

    /** The target is behind a Substitute, which takes the hit instead. */
    GEN45_SUBSTITUTE_UP,

    /** A Pokemon read from the game has no HP left. */
    GEN45_BATTLER_FAINTED,

    /** No Gen 5 battle layout is known, so a running Gen 5 battle can never be read. */
    GEN45_GEN5_BATTLE_UNAVAILABLE;

    /**
     * The one product disposition for every limitation. This exhaustive `when` is deliberately
     * kept in one place: adding a limitation requires an explicit review decision at compile time.
     */
    val disposition: CalcLimitationDisposition
        get() = when (this) {
            UNBOUND_CFRU_SOURCE_APPROXIMATE,
            UNBOUND_PARTY_OPERANDS_ASSUMED,
            TIER_B_ESTIMATED_ENGINE,
            VANILLA_GEN3_HACK_ESTIMATED,
            VANILLA_LIVE_BADGE_BOOST_UNREAD,
            UNVERIFIED_PROFILE_MANUAL_ONLY,
            EV_CAP_ENFORCED,
            VANILLA_GEN3_HACK_RULES_DIFFER,
            ROM_NOT_EXACT_VERIFIED,
            BUILDS_NOT_HASH_VERIFIED,
            ABILITY_NOT_MODELLED,
            ITEM_NOT_MODELLED,
            ITEM_BOOST_PERCENTAGE_DIFFERS,
            GEN12_ESTIMATED_ENGINE,
            GEN12_BADGE_BOOST_UNOBSERVED,
            GEN12_LIVE_FIELD_UNREAD,
            GEN12_FIRST_USE_POWER_ASSUMED,
            GEN45_ESTIMATED_ENGINE,
            GEN45_HACK_DATA_NOT_INCLUDED,
            GEN45_FAIRY_VALUES_ASSUMED,
            GEN45_ABILITY_NOT_SET,
            GEN45_LIVE_EFFECTS_UNREAD,
            MECHANICS_GENERATION_MISMATCH -> CalcLimitationDisposition.NON_BLOCKING

            HNS_ABILITY_EFFECT_NOT_MODELLED,
            HNS_ITEM_EFFECT_NOT_MODELLED,
            HNS_FIELD_STATUS_NOT_MODELLED -> CalcLimitationDisposition.SOFT_IGNORED_MECHANIC

            UNBOUND_ROM_NOT_EXACT_VERIFIED,
            UNBOUND_MOVE_NOT_MODELLED,
            UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE,
            UNBOUND_MODIFIER_NOT_MODELLED,
            TIER_B_ROM_NOT_EXACT_VERIFIED,
            VANILLA_GEN3_HACK_ROM_NOT_EXACT_VERIFIED,
            VANILLA_GEN3_FAIRY_NOT_MODELLED,
            VANILLA_GEN3_CATEGORY_NOT_MODELLED,
            TIER_B_MOVE_NOT_MODELLED,
            TIER_B_MODIFIER_NOT_MODELLED,
            CHALLENGE_SETTINGS_UNREADABLE,
            HELD_ITEM_DATA_NOT_AUTHORITATIVE,
            CATEGORY_SPLIT_TOGGLE_UNREADABLE,
            FAIRY_TOGGLE_UNREADABLE,
            RANDOM_TYPES_UNREADABLE,
            RANDOM_TYPE_EFFECTIVENESS_UNREADABLE,
            HNS_TYPE_CHART_NOT_MODELLED,
            HNS_EFFECTIVE_ABILITY_UNREADABLE,
            HNS_ABILITY_EFFECT_UNCLASSIFIED,
            HNS_ABILITY_IDENTITY_NOT_AUTHORITATIVE,
            HNS_IMMUNITY_CONTEXT_UNVERIFIED,
            HNS_MOLD_BREAKER_SUPPRESSION_NOT_MODELLED,
            HNS_FLASH_FIRE_BOOST_NOT_MODELLED,
            HNS_EFFECTIVE_ITEM_UNREADABLE,
            HNS_ITEM_EFFECT_UNCLASSIFIED,
            HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE,
            HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED,
            HNS_HELD_ITEM_SYSTEM_NOT_MODELLED,
            HNS_ABILITY_SYSTEM_NOT_MODELLED,
            UNREPRESENTABLE_TYPE_NOT_MODELLED,
            RANDOM_TYPES_ACTIVE_NOT_MODELLED,
            RANDOM_TYPE_EFFECTIVENESS_ACTIVE_NOT_MODELLED,
            BADGE_BOOST_NOT_MODELLED,
            HNS_BASE_STAT_EQUALIZER_NOT_MODELLED,
            HNS_RANDOM_MOVES_ACTIVE_NOT_MODELLED,
            HNS_PRIORITY_BLOCKED,
            HNS_SEMI_INVULNERABLE_STATE_UNKNOWN,
            HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED,
            HNS_BELCH_BERRY_STATE_UNKNOWN,
            HNS_BELCH_BERRY_NOT_EATEN,
            HNS_DAMP_BLOCKS_EXPLOSION,
            HNS_EXPLOSION_EXECUTION_UNKNOWN,
            HNS_HEAL_BLOCK_ACTIVE,
            HNS_HEAL_BLOCK_STATE_UNKNOWN,
            HNS_MOVE_MECHANICS_NOT_MODELLED,
            HNS_DAMAGE_MODIFIER_ORDER_NOT_MODELLED,
            HNS_LIVE_BATTLE_STATE_NOT_MODELLED,
            HNS_DOUBLES_TARGET_COUNT_NOT_MODELLED,
            HNS_DOUBLES_PARTNER_STATE_UNKNOWN,
            HNS_DOUBLES_SWITCH_IN_UNSETTLED,
            HNS_DOUBLES_SELECTED_TARGET_UNRESOLVED,
            HNS_DOUBLES_SUPPRESSION_UNRESOLVED,
            HNS_LIVE_BATTLE_FORMAT_NOT_MODELLED,
            VANILLA_DOUBLES_SCREEN_NOT_MODELLED,
            VANILLA_DOUBLES_SPREAD_NOT_MODELLED,
            HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED,
            HNS_GLAIVE_RUSH_ACTIVE_NOT_MODELLED,
            HNS_CHARGE_ACTIVE_NOT_MODELLED,
            HNS_TAR_SHOT_ACTIVE_NOT_MODELLED,
            HNS_FORESIGHT_ACTIVE_NOT_MODELLED,
            HNS_MIRACLE_EYE_ACTIVE_NOT_MODELLED,
            HNS_GROUNDING_VOLATILE_ACTIVE_NOT_MODELLED,
            HNS_ROOST_ACTIVE_NOT_MODELLED,
            HNS_ABILITY_SUPPRESSED_NOT_MODELLED,
            HNS_SUBSTITUTE_ACTIVE_NOT_MODELLED,
            HNS_ENDURED_ACTIVE_NOT_MODELLED,
            HNS_GIMMICK_STATE_UNREADABLE,
            HNS_GIMMICK_ACTIVE_NOT_MODELLED,
            HNS_LIVE_STATUS_NOT_MODELLED,
            HNS_REPEATED_STRIKE_STATE_UNKNOWN,
            HNS_REPEATED_STRIKE_TRANSITION_NOT_MODELLED,
            HNS_REPEATED_STRIKE_CAVEAT_NOT_ALLOWED,
            HNS_DEFENDER_HP_UNKNOWN,
            HNS_EFFECTIVE_SPEED_UNKNOWN,
            HNS_ELECTRO_BALL_DEFENDER_SPEED_ZERO,
            HNS_ROLLOUT_STATE_UNKNOWN,
            HNS_ROLLOUT_PHASE_OR_LOCK_INCONSISTENT,
            HNS_DEFENDER_STATUS_UNKNOWN,
            HNS_ABILITY_CONDITION_UNVERIFIED,
            HNS_LIVE_WEATHER_UNKNOWN,
            HNS_LIVE_WEATHER_NOT_MODELLED,
            HNS_LIVE_SCREENS_UNKNOWN,
            HNS_LIVE_SIDE_STATUS_NOT_MODELLED,
            SPECIES_NOT_IN_PINNED_DATA,
            MOVE_NOT_IN_PINNED_DATA,
            BOOSTS_OUT_OF_RANGE,
            STAT_VALUES_OUT_OF_RANGE,
            LEVEL_OUT_OF_RANGE,
            STATUS_NOT_MODELLED,
            FIELD_CONDITION_NOT_MODELLED,
            LIVE_PARTICIPANT_STATE_UNKNOWN,
            GEN12_MOVE_NOT_MODELLED,
            GEN12_ITEM_NOT_MODELLED,
            GEN12_BATTLER_FAINTED,
            GEN12_IDENTITY_CONFLICT,
            GEN12_TYPE_CHANGED,
            GEN12_HAPPINESS_UNKNOWN,
            GEN45_MOVE_NOT_MODELLED,
            GEN45_MOVE_INPUT_MISSING,
            GEN45_ITEM_NOT_IN_GAME,
            GEN45_ABILITY_NOT_IN_GAME,
            GEN45_FAIRY_NOT_IN_GAME,
            GEN45_SUBSTITUTE_UP,
            GEN45_BATTLER_FAINTED,
            GEN45_GEN5_BATTLE_UNAVAILABLE,
            LIVE_INPUTS_NOT_VERIFIED -> CalcLimitationDisposition.HARD_REFUSAL
        }

    /**
     * True when this limitation can only describe state read, or attempted to be read, from the
     * running game. A typed-in matchup never carries one, so on a request it is live evidence (see
     * [carriesLiveEvidence]). Limitations that a manual request can also reach are left out.
     */
    val describesLiveRead: Boolean
        get() = when (this) {
            GEN12_LIVE_FIELD_UNREAD,
            GEN12_BATTLER_FAINTED,
            GEN12_IDENTITY_CONFLICT,
            GEN12_TYPE_CHANGED,
            GEN45_LIVE_EFFECTS_UNREAD,
            GEN45_BATTLER_FAINTED,
            GEN45_SUBSTITUTE_UP,
            GEN45_GEN5_BATTLE_UNAVAILABLE,
            VANILLA_LIVE_BADGE_BOOST_UNREAD,
            UNBOUND_PARTY_OPERANDS_ASSUMED,
            UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE,
            CHALLENGE_SETTINGS_UNREADABLE,
            CATEGORY_SPLIT_TOGGLE_UNREADABLE,
            FAIRY_TOGGLE_UNREADABLE,
            RANDOM_TYPES_UNREADABLE,
            RANDOM_TYPE_EFFECTIVENESS_UNREADABLE,
            RANDOM_TYPES_ACTIVE_NOT_MODELLED,
            RANDOM_TYPE_EFFECTIVENESS_ACTIVE_NOT_MODELLED,
            HNS_BASE_STAT_EQUALIZER_NOT_MODELLED,
            HNS_RANDOM_MOVES_ACTIVE_NOT_MODELLED,
            HNS_FLASH_FIRE_BOOST_NOT_MODELLED,
            HNS_EFFECTIVE_ITEM_UNREADABLE,
            HNS_SEMI_INVULNERABLE_STATE_UNKNOWN,
            HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED,
            HNS_BELCH_BERRY_STATE_UNKNOWN,
            HNS_BELCH_BERRY_NOT_EATEN,
            HNS_HEAL_BLOCK_ACTIVE,
            HNS_HEAL_BLOCK_STATE_UNKNOWN,
            HNS_LIVE_BATTLE_STATE_NOT_MODELLED,
            HNS_DOUBLES_TARGET_COUNT_NOT_MODELLED,
            HNS_DOUBLES_PARTNER_STATE_UNKNOWN,
            HNS_DOUBLES_SWITCH_IN_UNSETTLED,
            HNS_DOUBLES_SELECTED_TARGET_UNRESOLVED,
            HNS_DOUBLES_SUPPRESSION_UNRESOLVED,
            HNS_LIVE_BATTLE_FORMAT_NOT_MODELLED,
            HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED,
            HNS_GLAIVE_RUSH_ACTIVE_NOT_MODELLED,
            HNS_FIELD_STATUS_NOT_MODELLED,
            HNS_CHARGE_ACTIVE_NOT_MODELLED,
            HNS_TAR_SHOT_ACTIVE_NOT_MODELLED,
            HNS_FORESIGHT_ACTIVE_NOT_MODELLED,
            HNS_MIRACLE_EYE_ACTIVE_NOT_MODELLED,
            HNS_GROUNDING_VOLATILE_ACTIVE_NOT_MODELLED,
            HNS_ROOST_ACTIVE_NOT_MODELLED,
            HNS_ABILITY_SUPPRESSED_NOT_MODELLED,
            HNS_SUBSTITUTE_ACTIVE_NOT_MODELLED,
            HNS_ENDURED_ACTIVE_NOT_MODELLED,
            HNS_GIMMICK_STATE_UNREADABLE,
            HNS_GIMMICK_ACTIVE_NOT_MODELLED,
            HNS_LIVE_STATUS_NOT_MODELLED,
            HNS_REPEATED_STRIKE_STATE_UNKNOWN,
            HNS_DEFENDER_HP_UNKNOWN,
            HNS_EFFECTIVE_SPEED_UNKNOWN,
            HNS_ROLLOUT_STATE_UNKNOWN,
            HNS_ROLLOUT_PHASE_OR_LOCK_INCONSISTENT,
            HNS_DEFENDER_STATUS_UNKNOWN,
            HNS_ABILITY_CONDITION_UNVERIFIED,
            HNS_LIVE_WEATHER_UNKNOWN,
            HNS_LIVE_WEATHER_NOT_MODELLED,
            HNS_LIVE_SCREENS_UNKNOWN,
            HNS_LIVE_SIDE_STATUS_NOT_MODELLED,
            LIVE_PARTICIPANT_STATE_UNKNOWN,
            LIVE_INPUTS_NOT_VERIFIED -> true
            else -> false
        }

    /** True when no damage number may be produced at all from this request. */
    val blocksCalculation: Boolean get() = disposition == CalcLimitationDisposition.HARD_REFUSAL
}

enum class CalcLimitationDisposition {
    NON_BLOCKING,
    SOFT_IGNORED_MECHANIC,
    HARD_REFUSAL
}

/** Original structured evidence for a mechanic the policy authorized the engine to ignore. */
sealed interface IgnoredCalcMechanic {
    val limitation: CalcLimitation
    val presentationLine: String

    data class Ability(val decision: HnsAbilityRequestDecision) : IgnoredCalcMechanic {
        override val limitation = CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED
        override val presentationLine: String
            get() = "${if (decision.side == HnsAbilitySide.ATTACKER) "You" else "Foe"}: ${decision.abilityName}"
    }

    data class Item(val decision: HnsItemRequestDecision) : IgnoredCalcMechanic {
        override val limitation = CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED
        override val presentationLine: String
            get() = "${if (decision.side == HnsItemSide.ATTACKER) "You" else "Foe"}: ${decision.itemName}"
    }

    data class Field(val decision: HnsFieldRequestDecision) : IgnoredCalcMechanic {
        override val limitation = CalcLimitation.HNS_FIELD_STATUS_NOT_MODELLED
        override val presentationLine: String get() = "Field: ${decision.label}"
    }
}

/** A soft limitation is usable only when every causal mechanic has a known neutral form. */
private fun softLimitationHasCompleteEvidence(
    limitation: CalcLimitation,
    ignored: List<IgnoredCalcMechanic>,
    abilities: List<HnsAbilityRequestDecision>,
    items: List<HnsItemRequestDecision>,
    fields: List<HnsFieldRequestDecision>
): Boolean = when (limitation) {
    CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED -> {
        val causal = abilities.filter(HnsMechanicAttribution::isAbilityEffectCause)
        causal.isNotEmpty() && causal.all { decision ->
            decision.relevance == HnsAbilityRequestRelevance.RELEVANT &&
                ignored.any { it is IgnoredCalcMechanic.Ability && it.decision == decision }
        }
    }
    CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED -> {
        val causal = items.filter(HnsMechanicAttribution::isItemEffectCause)
        causal.isNotEmpty() && causal.all { decision ->
            decision.relevance == HnsItemRequestRelevance.RELEVANT &&
                ignored.any { it is IgnoredCalcMechanic.Item && it.decision == decision }
        }
    }
    CalcLimitation.HNS_FIELD_STATUS_NOT_MODELLED -> {
        val causal = fields.filter { it.relevance == HnsFieldRequestRelevance.RELEVANT ||
            it.relevance == HnsFieldRequestRelevance.UNKNOWN }
        causal.isNotEmpty() && causal.all { decision ->
            decision.status != null && decision.relevance == HnsFieldRequestRelevance.RELEVANT &&
                decision.status != com.dualdex.pokemon.hns.HnsFieldStatus.ION_DELUGE &&
                ignored.any { it is IgnoredCalcMechanic.Field && it.decision == decision }
        }
    }
    else -> false
}

/** The exact battle ruleset family a calculation is being produced for. */
enum class CalcRuleset {
    /** Exact vanilla FireRed/Emerald: the Gen III engine and Gen III data. */
    VANILLA_GEN3,

    /** Pokemon Heart & Soul 2.0.5 at commit 1f42b74dff0e9fe942419845d040663dd829a973. */
    HNS_2_0_5,

    /** Source-approximate CFRU calculator for the pinned Pokémon Unbound candidate. */
    UNBOUND_CFRU,

    /** Tier-B estimated ordinary-hit Singles ruleset for verified pokeemerald-expansion hacks. */
    EXPANSION_TIER_B,

    /** Tier-B estimated ordinary-hit Singles ruleset for verified CFRU hacks. */
    CFRU_TIER_B,

    /** Retail Red / Blue / Yellow. */
    GEN1_RBY,

    /** Retail Gold / Silver / Crystal. */
    GEN2_GSC,
    /** Diamond / Pearl / Platinum / HeartGold / SoulSilver, and hacks of them. */
    GEN4_NDS,

    /** Black / White / Black 2 / White 2, and hacks of them. */
    GEN5_NDS
}

/**
 * One row of the calculator capability matrix.
 *
 * [mechanicsGeneration] and [contentSource] are deliberately separate fields because they answer
 * different questions:
 *  - [mechanicsGeneration] is the `@smogon/calc` generation whose damage pipeline the build's
 *    engine is *individually demonstrated* to share constants with. It is the number sent as `gen`.
 *  - [contentSource] names where this build's species/move/item records come from. It is a pinned
 *    data-pack id, never a bundled dex, because the bridge selects content by name and must be able
 *    to prove a name belongs to this build.
 *
 * Two claims must NOT be read into these fields, because neither is true today:
 *
 *  1. **Authoritative data consumption is not mechanics equivalence.** The bridge forwards
 *     authoritative base stats, types, power, and category overrides from the pinned pack,
 *     which `@smogon/calc` consumes (Gap B closed). However, the engine still executes Gen 3
 *     pipeline arithmetic.
 *  2. **[mechanicsGeneration] is not an equivalence verdict.** For H&S 2.0.5 only the critical-hit
 *     multiplier, the two-target reduction and Thick Fat's placement are demonstrated to match. The
 *     generation III chart does **not** match the hack's (it makes Steel resist Ghost and Dark and
 *     has no Fairy), and abilities, items, the category rule, terrain and badge boost all differ.
 *
 * H&S 2.0.5 is nevertheless the case where the two fields diverge, which is why they are separate:
 * its content is the hack's own pinned pack (1427 species, 934 moves) while its damage arithmetic
 * shares individual generation III constants. What the pipeline cannot express is the hack's
 * *player-configurable rules*, which is why that row can never be verified. See
 * docs/HNS_2_0_5_CALCULATOR_CAPABILITY.md §§3-4.
 */
data class CalcCapability(
    val ruleset: CalcRuleset,
    val mechanicsGeneration: Int,
    /** Pinned data-pack id whose records describe this build's content. */
    val contentSource: String,
    /** Highest confidence this ruleset may ever reach. */
    val ceiling: CalcSupport,
    /** Limitations that hold for every request against this ruleset. */
    val alwaysLimitations: List<CalcLimitation>,
    /** Human-readable build identity used in labels and diagnostics. */
    val label: String
)

/**
 * The production decision for one damage-calculation request, together with the request the
 * application is allowed to send.
 *
 * The Calc screen presents exactly this value and never decides support on its own, so the screen
 * and the engine gate cannot drift apart.
 */
data class CalcCapabilityVerdict(
    val support: CalcSupport,
    val capability: CalcCapability,
    val limitations: List<CalcLimitation>,
    val request: DamageCalculationRequest?,
    /** Why the build itself is unsupported; empty for a recorded capability row. */
    val unsupportedReason: String = "",
    /** Request-local decisions for globally unsupported or unresolved H&S abilities. */
    val hnsAbilityDecisions: List<HnsAbilityRequestDecision> = emptyList(),
    /**
     * Request-local decisions for globally unsupported or unresolved H&S held items. A decision
     * that is not PROVEN_IRRELEVANT is the structured cause of an
     * [CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED] limitation.
     */
    val hnsItemDecisions: List<HnsItemRequestDecision> = emptyList(),
    /**
     * Request-local decisions for every active live `gFieldStatuses` condition (one per pinned bit,
     * plus one for any unknown bits). A decision that is not PROVEN_IRRELEVANT is the structured
     * cause of [CalcLimitation.HNS_FIELD_STATUS_NOT_MODELLED] (or, for Ion Deluge on a Normal move,
     * of [CalcLimitation.HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED]).
     */
    val hnsFieldDecisions: List<HnsFieldRequestDecision> = emptyList(),
    /** The raw live field/weather/side words this verdict was decided from, for diagnostics. */
    val hnsFieldDiagnostics: CalcHnsFieldDiagnostics? = null,
    /** Named ability/item mechanics deliberately neutralized in [request], when authorized. */
    val ignoredMechanics: List<IgnoredCalcMechanic> = emptyList()
) {
    /** True only when the result may be shown as verified. */
    val isVerified: Boolean get() = support == CalcSupport.VERIFIED

    /** True when a number may be shown at all, carrying an explicit estimate label. */
    val isCalculable: Boolean get() = support != CalcSupport.UNSUPPORTED && request != null

    /** Reasons that prevent execution. A soft limitation without structured evidence fails closed. */
    val blockingLimitations: List<CalcLimitation>
        get() = limitations.distinct().filter { limitation ->
            when (limitation.disposition) {
                CalcLimitationDisposition.HARD_REFUSAL -> true
                CalcLimitationDisposition.NON_BLOCKING -> false
                CalcLimitationDisposition.SOFT_IGNORED_MECHANIC ->
                    !softLimitationHasCompleteEvidence(
                        limitation, ignoredMechanics, hnsAbilityDecisions, hnsItemDecisions, hnsFieldDecisions
                    )
            }
        }

    val nonBlockingLimitations: List<CalcLimitation>
        get() = limitations.distinct().filter {
            it.disposition == CalcLimitationDisposition.NON_BLOCKING
        }

    val isCaveatedEstimate: Boolean
        get() = isCalculable && ignoredMechanics.isNotEmpty()

    val mayRunEngine: Boolean get() = isCalculable && blockingLimitations.isEmpty()

    val ruleset: CalcRuleset get() = capability.ruleset

    /** Short user-facing label for a result produced from this verdict. */
    val supportLabel: String
        get() = when (support) {
            CalcSupport.VERIFIED -> "Verified"
            CalcSupport.ESTIMATED -> "Approximate"
            CalcSupport.UNSUPPORTED -> "Unsupported"
        }

    /**
     * User-facing explanation. Never empty for anything except a fully verified vanilla
     * calculation, so an unverified result cannot be presented without its reason.
     */
    val supportDetail: String
        get() {
            // Several stages add reasons (the capability row, request validation, the production
            // preparation path and the live-read refusal), so the same reason can legitimately be
            // reached twice. De-duplicating here keeps a headline from repeating itself without
            // making every caller remember to.
            val distinct = limitations.distinct()
            return when {
                distinct.isNotEmpty() -> distinct.joinToString("; ") { describe(it) }
                support == CalcSupport.UNSUPPORTED -> unsupportedReason
                else -> ""
            }
        }

    companion object {
        fun describe(limitation: CalcLimitation): String = when (limitation) {
            CalcLimitation.UNBOUND_CFRU_SOURCE_APPROXIMATE ->
                "Unbound CFRU uses source-approximate damage for ordinary hits in Singles"
            CalcLimitation.UNBOUND_PARTY_OPERANDS_ASSUMED ->
                "party forecasts use catalogue typing and out-of-battle party stats"
            CalcLimitation.UNBOUND_ROM_NOT_EXACT_VERIFIED ->
                "the running ROM must match the pinned Unbound SHA-256"
            CalcLimitation.UNBOUND_MOVE_NOT_MODELLED ->
                "the move is outside the supported Unbound ordinary-hit set"
            CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE ->
                "the active Unbound battle's format and effective battler state are unavailable"
            CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED ->
                "the ability or held item is outside the supported Unbound calculator inputs"
            CalcLimitation.TIER_B_ESTIMATED_ENGINE ->
                "Tier-B engine estimate for ordinary single hits in Singles (abilities, held items, and hack-specific overrides are not verified)"
            CalcLimitation.VANILLA_GEN3_HACK_ESTIMATED ->
                "Gen III hack estimate using the vanilla Generation III damage pipeline (hack-specific stat, move, or ability edits are not individually audited)"
            CalcLimitation.VANILLA_LIVE_BADGE_BOOST_UNREAD ->
                "live Vanilla Gen III forecasts do not read player badge flags from save memory, so damage assumes unbadged stats"
            CalcLimitation.VANILLA_GEN3_HACK_ROM_NOT_EXACT_VERIFIED ->
                "the running ROM must match a verified SHA-256 hash for this Gen III hack"
            CalcLimitation.TIER_B_ROM_NOT_EXACT_VERIFIED ->
                "the running ROM must match a verified SHA-256 hash for Tier-B calculation"
            CalcLimitation.UNVERIFIED_PROFILE_MANUAL_ONLY ->
                "this hack is not verified, so only manually entered matchups are calculated"
            CalcLimitation.EV_CAP_ENFORCED ->
                "this hack limits EVs, so the entered EVs were lowered to its cap"
            CalcLimitation.VANILLA_GEN3_HACK_RULES_DIFFER ->
                "this hack has the Fairy type or per-move physical/special categories, which the Generation III engine lacks, so matchups that depend on them are refused"
            CalcLimitation.VANILLA_GEN3_FAIRY_NOT_MODELLED ->
                "this hack has the Fairy type, which the Generation III engine lacks, so Fairy-type Pokemon and moves cannot be calculated"
            CalcLimitation.VANILLA_GEN3_CATEGORY_NOT_MODELLED ->
                "this hack sets physical or special per move, and the Generation III engine would use the wrong category for this move"
            CalcLimitation.TIER_B_MOVE_NOT_MODELLED ->
                "the move is outside the supported Tier-B ordinary-hit Singles schema"
            CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED ->
                "the ability or held item is outside the supported Tier-B calculator inputs"
            CalcLimitation.ROM_NOT_EXACT_VERIFIED ->
                "the running ROM is not the exact verified build"
            CalcLimitation.BUILDS_NOT_HASH_VERIFIED ->
                "this build has no verified ROM hash, so a result cannot be confirmed against your ROM"
            CalcLimitation.CHALLENGE_SETTINGS_UNREADABLE ->
                "H&S challenge settings could not be read from live memory or are invalid"
            CalcLimitation.HELD_ITEM_DATA_NOT_AUTHORITATIVE ->
                "H&S 2.0.5 held items are not an authoritative table"
            CalcLimitation.ABILITY_NOT_MODELLED ->
                "the ability's damage effect is not modelled for this build"
            CalcLimitation.ITEM_NOT_MODELLED ->
                "the held item's damage effect is not modelled for this build"
            CalcLimitation.MECHANICS_GENERATION_MISMATCH ->
                "the request asked for a different generation than this build uses"
            CalcLimitation.CATEGORY_SPLIT_TOGGLE_UNREADABLE ->
                "this build can switch between per-move and per-type damage categories at any time and the setting is not read"
            CalcLimitation.FAIRY_TOGGLE_UNREADABLE ->
                "this build can remove the Fairy type at any time and the setting is not read"
            CalcLimitation.RANDOM_TYPES_UNREADABLE ->
                "this build can randomize species types and the setting is not read"
            CalcLimitation.RANDOM_TYPE_EFFECTIVENESS_UNREADABLE ->
                "this build can randomize type effectiveness and the setting is not read"
            CalcLimitation.HNS_TYPE_CHART_NOT_MODELLED ->
                "the H&S modern type chart (Fairy type and neutral Steel vs Ghost/Dark) is not modelled by the generation III calculation pipeline"
            CalcLimitation.HNS_EFFECTIVE_ABILITY_UNREADABLE ->
                "an authoritative live effective ability could not be read or ability is unspecified"
            CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED ->
                "the Heart & Soul 2.0.5 ability's damage effect is not modelled by the calculator"
            CalcLimitation.HNS_ABILITY_EFFECT_UNCLASSIFIED ->
                "the ability is known, but its Heart & Soul 2.0.5 damage capability is unclassified"
            CalcLimitation.HNS_ABILITY_IDENTITY_NOT_AUTHORITATIVE ->
                "the ability name and numeric ID identify different Heart & Soul 2.0.5 abilities"
            CalcLimitation.HNS_IMMUNITY_CONTEXT_UNVERIFIED ->
                "a pinned move flag or effective-priority operand required by the H&S immunity check could not be verified"
            CalcLimitation.HNS_MOLD_BREAKER_SUPPRESSION_NOT_MODELLED ->
                "Mold Breaker, Teravolt, or Turboblaze could suppress a defender immunity that the calculator does not model"
            CalcLimitation.HNS_FLASH_FIRE_BOOST_NOT_MODELLED ->
                "Flash Fire's attacker-side Fire boost depends on a live activation flag that is not observed"
            CalcLimitation.HNS_EFFECTIVE_ITEM_UNREADABLE ->
                "an authoritative live current held item could not be read"
            CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED ->
                "the Heart & Soul 2.0.5 held item's damage effect is not modelled by the calculator"
            CalcLimitation.HNS_ITEM_EFFECT_UNCLASSIFIED ->
                "the held item is known, but its Heart & Soul 2.0.5 damage capability is unclassified"
            CalcLimitation.HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE ->
                "the item could not be tied to the exact Heart & Soul 2.0.5 item catalogue"
            CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED ->
                "the selected move's damage depends on held-item state, which is not modelled for this build"
            CalcLimitation.HNS_HELD_ITEM_SYSTEM_NOT_MODELLED ->
                "the Heart & Soul 2.0.5 held-item system is not modelled by the calculator (Gap C3)"
            CalcLimitation.HNS_ABILITY_SYSTEM_NOT_MODELLED ->
                "the Heart & Soul 2.0.5 ability system is not modelled by the calculator (Gap C2)"
            CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED ->
                "the request contains an unrepresentable type not present in the type chart"
            CalcLimitation.RANDOM_TYPES_ACTIVE_NOT_MODELLED ->
                "this battle has the Random Types challenge active, which is not modelled"
            CalcLimitation.RANDOM_TYPE_EFFECTIVENESS_ACTIVE_NOT_MODELLED ->
                "this battle has the Random Type Effectiveness challenge active, which is not modelled"
            CalcLimitation.BADGE_BOOST_NOT_MODELLED ->
                "the generation III badge boost is not part of the calculation"
            CalcLimitation.HNS_BASE_STAT_EQUALIZER_NOT_MODELLED ->
                "this battle has the Base Stat Equalizer challenge active, which the calculator does not model"
            CalcLimitation.HNS_RANDOM_MOVES_ACTIVE_NOT_MODELLED ->
                "this battle has the Random Moves challenge active, so the selected move is not proven to be the current learned move"
            CalcLimitation.HNS_PRIORITY_BLOCKED ->
                "a priority-sensitive ability or terrain prevents the selected draining move"
            CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN ->
                "the selected move requires a valid observed defender semi-invulnerable state"
            CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED ->
                "the selected move cannot execute against this semi-invulnerable state within the supported scope"
            CalcLimitation.HNS_BELCH_BERRY_STATE_UNKNOWN ->
                "Belch requires an observed party-member Berry state (ateBerry) for the attacker"
            CalcLimitation.HNS_BELCH_BERRY_NOT_EATEN ->
                "the attacker has not eaten a Berry, so Belch cannot be used"
            CalcLimitation.HNS_DAMP_BLOCKS_EXPLOSION ->
                "Damp prevents Explosion/Self-Destruct from executing"
            CalcLimitation.HNS_EXPLOSION_EXECUTION_UNKNOWN ->
                "effective field ability or participant state is unknown for explosion execution"
            CalcLimitation.HNS_HEAL_BLOCK_ACTIVE ->
                "observed Heal Block prevents the selected draining move from executing"
            CalcLimitation.HNS_HEAL_BLOCK_STATE_UNKNOWN ->
                "the selected draining move requires authoritative pre-hit Heal Block state"
            CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED ->
                "the selected move's damage mechanics are not proven equivalent to the generation III pipeline"
            CalcLimitation.HNS_DAMAGE_MODIFIER_ORDER_NOT_MODELLED ->
                "the pinned H&S damage modifier order and fixed-point rounding differ from the generation III pipeline for this request"
            CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED ->
                "this active battle has a damage-relevant live operand that is unreadable or not represented by the calculator"
            CalcLimitation.HNS_DOUBLES_TARGET_COUNT_NOT_MODELLED ->
                "this is a Doubles battle whose current target count is not authoritatively observed, so the spread-move reduction cannot be determined"
            CalcLimitation.HNS_DOUBLES_PARTNER_STATE_UNKNOWN ->
                "Doubles partner operands are unread, invalid, disagree with the selected live participants, or require unresolved partner weather-item activation"
            CalcLimitation.HNS_DOUBLES_SWITCH_IN_UNSETTLED ->
                "Doubles switch-in state is pending, unread or disagrees across live observations, so partner entry effects may still change damage operands"
            CalcLimitation.HNS_DOUBLES_SELECTED_TARGET_UNRESOLVED ->
                "Doubles selected hit is unresolved under redirection, random/ally targeting, Commander, partner priority protection or combined Pledge state"
            CalcLimitation.HNS_DOUBLES_SUPPRESSION_UNRESOLVED ->
                "Doubles effective partner abilities are unresolved under active Neutralizing Gas or Mold Breaker suppression"
            CalcLimitation.HNS_LIVE_BATTLE_FORMAT_NOT_MODELLED ->
                "the observed live topology is unread, invalid, or disagrees with the requested battle format"
            CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED ->
                "this is a Doubles battle with Reflect or Light Screen active, whose cartridge arithmetic (2 * (damage / 3) only while both defenders are present) this calculation does not reproduce"
            CalcLimitation.VANILLA_DOUBLES_SPREAD_NOT_MODELLED ->
                "this Doubles move hits both opponents, and the reduction the games apply depends on how many opposing battlers are actually present, which this request does not establish"
            CalcLimitation.HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED ->
                "the current move's type is being rewritten to Electric by Ion Deluge or Electrify, which this calculation does not model"
            CalcLimitation.HNS_GLAIVE_RUSH_ACTIVE_NOT_MODELLED ->
                "the defender has the Glaive Rush volatile, which doubles incoming damage and is not modelled"
            CalcLimitation.HNS_FIELD_STATUS_NOT_MODELLED ->
                "the battle's live field status (Wonder Room, terrain, Gravity, Mud/Water Sport or another unmodelled field effect) is not modelled by this calculation"
            CalcLimitation.HNS_CHARGE_ACTIVE_NOT_MODELLED ->
                "the attacker is charging, which doubles its Electric moves and is not modelled by this calculation"
            CalcLimitation.HNS_TAR_SHOT_ACTIVE_NOT_MODELLED ->
                "the defender is tar-shotted, which doubles incoming Fire damage and is not modelled by this calculation"
            CalcLimitation.HNS_FORESIGHT_ACTIVE_NOT_MODELLED ->
                "a participant has the Foresight volatile, which bypasses Ghost immunity and is not modelled by this calculation"
            CalcLimitation.HNS_MIRACLE_EYE_ACTIVE_NOT_MODELLED ->
                "a participant has the Miracle Eye volatile, which bypasses Dark immunity and is not modelled by this calculation"
            CalcLimitation.HNS_GROUNDING_VOLATILE_ACTIVE_NOT_MODELLED ->
                "a participant's grounding volatile (Ingrain, Smack Down, Telekinesis or Magnet Rise) changes Ground immunity and is not modelled by this calculation"
            CalcLimitation.HNS_ROOST_ACTIVE_NOT_MODELLED ->
                "a participant has the Roost volatile, so the engine's effective types differ from the raw types and are not modelled by this calculation"
            CalcLimitation.HNS_ABILITY_SUPPRESSED_NOT_MODELLED ->
                "a participant's ability is suppressed by Gastro Acid, so the engine's effective ability is not the raw ability identity"
            CalcLimitation.HNS_SUBSTITUTE_ACTIVE_NOT_MODELLED ->
                "a participant has a substitute, which redirects the computed damage and is not modelled by this calculation"
            CalcLimitation.HNS_ENDURED_ACTIVE_NOT_MODELLED ->
                "a participant has the Endure volatile, which caps incoming damage at 1 HP and is not modelled by this calculation"
            CalcLimitation.HNS_GIMMICK_STATE_UNREADABLE ->
                "the battle's gimmick state (Tera/Dynamax/Z) could not be read"
            CalcLimitation.HNS_GIMMICK_ACTIVE_NOT_MODELLED ->
                "a battle gimmick (Tera/Dynamax/Z) is active and is not modelled by this calculation"
            CalcLimitation.HNS_ROLLOUT_STATE_UNKNOWN -> "current Rollout / Ice Ball state is unread or outside the reviewed Singles domain"
            CalcLimitation.HNS_ROLLOUT_PHASE_OR_LOCK_INCONSISTENT -> "Rollout / Ice Ball phase, counter, recharge or active move lock is unsupported or inconsistent"
            CalcLimitation.HNS_ELECTRO_BALL_DEFENDER_SPEED_ZERO -> "the pinned Electro Ball formula has no reviewed zero-divisor branch"
            CalcLimitation.HNS_EFFECTIVE_SPEED_UNKNOWN -> "the source effective-Speed operands are unread or unsupported"
            CalcLimitation.HNS_REPEATED_STRIKE_STATE_UNKNOWN -> "a required between-strike operand is unread or unproven"
            CalcLimitation.HNS_REPEATED_STRIKE_TRANSITION_NOT_MODELLED -> "a repeated-strike state transition is not modelled"
            CalcLimitation.HNS_REPEATED_STRIKE_CAVEAT_NOT_ALLOWED -> "repeated strikes require complete mechanics authority"
            CalcLimitation.HNS_DEFENDER_HP_UNKNOWN ->
                "the active defender HP/maxHP required by this move is unread or invalid"
            CalcLimitation.HNS_DEFENDER_STATUS_UNKNOWN ->
                "the defender status required by this move is unread or invalid"
            CalcLimitation.HNS_LIVE_STATUS_NOT_MODELLED ->
                "the attacker's live status condition is not modelled by this ordinary-damage calculation"
            CalcLimitation.HNS_ABILITY_CONDITION_UNVERIFIED ->
                "a conditional ability applies to this move but its required live condition or operand could not be verified"
            CalcLimitation.HNS_LIVE_WEATHER_UNKNOWN ->
                "the battle's live weather could not be read, so it cannot be assumed clear"
            CalcLimitation.HNS_LIVE_WEATHER_NOT_MODELLED ->
                "the battle's live weather is not modelled by this ordinary-damage calculation"
            CalcLimitation.HNS_LIVE_SCREENS_UNKNOWN ->
                "the defender's live Reflect / Light Screen state could not be read, so it cannot be assumed screenless"
            CalcLimitation.HNS_LIVE_SIDE_STATUS_NOT_MODELLED ->
                "the defender's live side status (for example Aurora Veil) is not modelled by this calculation"
            CalcLimitation.ITEM_BOOST_PERCENTAGE_DIFFERS ->
                "this build scales type-boost items differently from the generation III pipeline"
            CalcLimitation.LIVE_INPUTS_NOT_VERIFIED ->
                "these values were read from a game state that is not verified"
            CalcLimitation.SPECIES_NOT_IN_PINNED_DATA ->
                "the species is not in this build's pinned data"
            CalcLimitation.MOVE_NOT_IN_PINNED_DATA ->
                "the move is not in this build's pinned data"
            CalcLimitation.BOOSTS_OUT_OF_RANGE ->
                "the stat boosts are outside the range the games can produce"
            CalcLimitation.STAT_VALUES_OUT_OF_RANGE ->
                "the IVs or EVs are outside the range this build can produce"
            CalcLimitation.LEVEL_OUT_OF_RANGE ->
                "the level is outside the range the games can produce"
            CalcLimitation.STATUS_NOT_MODELLED ->
                "the status condition is not one this calculation models"
            CalcLimitation.FIELD_CONDITION_NOT_MODELLED ->
                "this calculation's engine does not model that weather or terrain"
            CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN ->
                "a live-read participant is missing a damage-relevant field, and a missing field is not a neutral one"
            CalcLimitation.GEN12_ESTIMATED_ENGINE ->
                "Gen 1/2 damage is an estimate"
            CalcLimitation.GEN12_BADGE_BOOST_UNOBSERVED ->
                "badge boosts are not applied"
            CalcLimitation.GEN12_LIVE_FIELD_UNREAD ->
                "weather and screens are not read from the game, only those set by hand are applied"
            CalcLimitation.GEN12_MOVE_NOT_MODELLED ->
                "this move's damage cannot be calculated for Gen 1/2"
            CalcLimitation.GEN12_ITEM_NOT_MODELLED ->
                "the held item does not exist in this game"
            CalcLimitation.GEN12_BATTLER_FAINTED ->
                "one of the battlers has fainted"
            CalcLimitation.GEN12_IDENTITY_CONFLICT ->
                "the battle and party records disagree about the active Pokemon"
            CalcLimitation.GEN12_TYPE_CHANGED ->
                "a battler's types changed during this battle"
            CalcLimitation.GEN12_HAPPINESS_UNKNOWN ->
                "this move's power depends on happiness (0 to 255), which is not known"
            CalcLimitation.GEN12_FIRST_USE_POWER_ASSUMED ->
                "this move's damage is for its first use, later consecutive hits are stronger"
            CalcLimitation.GEN45_ESTIMATED_ENGINE ->
                "Gen 4/5 damage is an estimate"
            CalcLimitation.GEN45_HACK_DATA_NOT_INCLUDED ->
                "this hack's own stats, types, abilities and moves are not included: the original game's values are " +
                    "assumed wherever the hack's are neither entered nor read from the game"
            CalcLimitation.GEN45_FAIRY_VALUES_ASSUMED ->
                "Fairy types and moves use the main-series values"
            CalcLimitation.GEN45_ABILITY_NOT_SET ->
                "a Pokemon without an ability is calculated as having none"
            CalcLimitation.GEN45_LIVE_EFFECTS_UNREAD ->
                "some battle effects, such as Charge or a suppressed ability, are not read from the game"
            CalcLimitation.GEN45_MOVE_NOT_MODELLED ->
                "this move's damage cannot be calculated for Gen 4/5"
            CalcLimitation.GEN45_MOVE_INPUT_MISSING ->
                "this move also needs its number of hits, power, happiness, IVs or held item"
            CalcLimitation.GEN45_ITEM_NOT_IN_GAME ->
                "the held item does not exist in this generation"
            CalcLimitation.GEN45_ABILITY_NOT_IN_GAME ->
                "the ability does not exist in this generation"
            CalcLimitation.GEN45_FAIRY_NOT_IN_GAME ->
                "this game has no Fairy type"
            CalcLimitation.GEN45_SUBSTITUTE_UP ->
                "the target is behind a Substitute"
            CalcLimitation.GEN45_BATTLER_FAINTED ->
                "one of the Pokemon has fainted"
            CalcLimitation.GEN45_GEN5_BATTLE_UNAVAILABLE ->
                "Gen 5 battles cannot be read from the game"
        }
    }
}

/**
 * The single, explicit calculator-capability policy for the beta targets.
 *
 * Rules, in order:
 *  1. Resolve the exact ruleset from the active [RomHackProfile]. A profile with no documented row
 *     is [CalcSupport.UNSUPPORTED] — never silently Gen III.
 *  2. Apply that row's capability matrix (mechanics generation, confidence ceiling, unconditional
 *     limitations).
 *  3. Add per-request limitations for anything the request asks for that the row does not cover.
 *     Unknown abilities, items, species and moves are refused rather than guessed, because the
 *     bridge selects content by name and the engine would otherwise substitute its own record.
 *  4. Cap the result at ESTIMATED unless the runtime ROM identity is the exact verified build.
 *
 * This policy reads no live memory, changes no trust hash, and extends no progression.
 */
object CalcCapabilityPolicy {

    /**
     * Vanilla Gen III: exactly the abilities `@smogon/calc`'s ADV pipeline applies to a damage
     * calculation it is asked to run.
     *
     * This is a whitelist rather than "every Gen III ability" on purpose. The engine does not error
     * on an ability it does not model - it silently ignores it - so the only way to keep an
     * unmodelled ability out of a *verified* result is to enumerate what is modelled. Anything
     * outside this set is refused for vanilla.
     *
     * Deliberately absent, with reasons:
     *  - `Air Lock` / `Cloud Nine`: recognised, but the engine only nulls weather for a Pokemon it
     *    was told is currently on the field (`abilityOn`), which this request shape cannot express.
     *  - `Intimidate`: the engine gates it behind `abilityOn` and never applies the Gen III
     *    switch-in trigger itself, so an Intimidate request would be under-modelled, not modelled.
     *  - the `abilityOn` group (`Flash Fire`, `Plus`, `Minus`): the boost needs a flag this request
     *    shape does not carry.
     *  - `Forecast`: it rewrites Castform's typing from supplied weather, but the bridge passes a
     *    chosen ability name rather than the ability the running game actually has.
     */
    val GEN3_MODELLED_ABILITIES: Set<String> = setOf(
        // Ability immunities resolved before the damage formula runs.
        "Levitate", "Volt Absorb", "Water Absorb", "Wonder Guard", "Soundproof",
        // Attack- and defense-stat modifiers.
        "Huge Power", "Pure Power", "Hustle", "Guts", "Marvel Scale", "Thick Fat",
        // Pinch boosts, whose condition the engine derives from the supplied current HP.
        "Blaze", "Torrent", "Overgrow", "Swarm",
        // Critical-hit immunity.
        "Battle Armor", "Shell Armor"
    )

    /** Vanilla Gen III items with a direct damage effect in the ADV pipeline. */
    val GEN3_DIRECT_EFFECT_ITEMS: Set<String> = setOf(
        "Choice Band", "Deep Sea Scale", "Deep Sea Tooth", "Light Ball", "Metal Powder",
        "Soul Dew", "Thick Club"
    )

    /**
     * Vanilla Gen III type-boost items.
     *
     * `Sea Incense` is deliberately absent: the engine models it as its own case at x1.05 for Water
     * rather than as the generic type-boost item, so listing it here would overstate what happens.
     */
    val GEN3_TYPE_BOOST_ITEMS: Set<String> = setOf(
        "Black Belt", "Black Glasses", "Charcoal", "Dragon Fang", "Hard Stone", "Magnet",
        "Metal Coat", "Miracle Seed", "Mystic Water", "Never-Melt Ice", "Pink Bow",
        "Poison Barb", "Polkadot Bow", "Sharp Beak", "Silk Scarf", "Silver Powder",
        "Soft Sand", "Spell Tag", "Twisted Spoon"
    )

    /** Every held item whose damage effect the ADV pipeline applies for vanilla Gen III. */
    val GEN3_MODELLED_ITEM_NAMES: Set<String> =
        GEN3_DIRECT_EFFECT_ITEMS + GEN3_TYPE_BOOST_ITEMS + "Sea Incense"

    /** Stat stages every supported build shares: -6..+6. */
    val BOOST_RANGE: IntRange = -6..6

    /** Gen III IV/EV model, shared by both supported builds. */
    val IV_RANGE: IntRange = 0..31
    val EV_RANGE: IntRange = 0..255

    /** Level range both supported builds share. */
    val LEVEL_RANGE: IntRange = 1..100

    /** Exact Gen I–III National Dex species and move ID bounds for [CalcRuleset.VANILLA_GEN3]. */
    const val GEN3_MAX_SPECIES_ID: Int = 386
    const val GEN3_MAX_MOVE_ID: Int = 354

    /**
     * The status conditions the engine models for the generation III pipeline.
     *
     * The engine stores an unrecognised string verbatim and then treats the Pokemon as simply
     * having *a* status: that turns on Guts and Marvel Scale while skipping the burn halving, so an
     * unknown condition silently produces a wrong number rather than an error.
     */
    val MODELLED_STATUSES: Set<String> = setOf("brn", "par", "slp", "frz", "psn", "tox")

    /**
     * The weather names the generation III pipeline applies.
     *
     * The engine compares weather strings exactly (`'Sun'`, `'Rain'`, `'Sand'`, `'Hail'`), so a
     * near-miss or a later-generation name is silently treated as *no weather* rather than
     * rejected. `Snow` in particular is a real, reachable condition in Heart & Soul 2.0.5
     * (`B_PREFERRED_ICE_WEATHER == B_ICE_WEATHER_BOTH`) that this pipeline cannot express, so it
     * must be refused, not ignored.
     */
    val MODELLED_WEATHER: Set<String> = setOf("Sun", "Rain", "Sand", "Hail")

    /**
     * The Heart & Soul 2.0.5 rule toggles that must be read before any H&S damage number may be
     * presented, in the canonical order they are reported when absent or unread.
     *
     * Each is `SaveBlock3.challengeSettings`, is player-settable on a free tab, and changes which
     * rule the engine applies rather than merely which values it uses:
     *  - `optionStyle` - the "PHYS/SP SPLIT" row. Raw value 0 (`PER_MOVE_SPLIT`) selects the move's
     *    own category; raw value 1 (`TYPE_BASED`) selects pinned H&S `gTypesInfo` by effective type.
     *  - `tx_Mode_Fairy_Types` - "ADD FAIRY TYPE". Off deletes the type: species revert to their
     *    pre-Fairy typings and Fairy moves are retyped.
     *  - `tx_Random_Type` - "RANDOM TYPES" rewrites species typings.
     *  - `tx_Random_TypeEffectiveness` - "RANDOM TYPE EFFECTIVENESS" remaps the attacking type
     *    inside the type chart at damage time.
     */
    val HNS_REQUIRED_RULE_READS: List<CalcLimitation> = listOf(
        CalcLimitation.CATEGORY_SPLIT_TOGGLE_UNREADABLE,
        CalcLimitation.FAIRY_TOGGLE_UNREADABLE,
        CalcLimitation.RANDOM_TYPES_UNREADABLE,
        CalcLimitation.RANDOM_TYPE_EFFECTIVENESS_UNREADABLE
    )

    val HNS_REPRESENTABLE_TYPES: Set<String> = setOf(
        "Normal", "Fighting", "Flying", "Poison", "Ground", "Rock", "Bug", "Ghost", "Steel",
        "Fire", "Water", "Grass", "Electric", "Psychic", "Ice", "Dragon", "Dark", "Fairy",
        "???"
    )

    /** `STATUS_FIELD_ION_DELUGE` from the pinned `include/constants/battle.h` (generated). */
    const val HNS_STATUS_FIELD_ION_DELUGE: Int =
        com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds.STATUS_FIELD_ION_DELUGE

    /**
     * The pinch abilities and the move type each boosts, keyed by the pinned numeric ability ID.
     *
     * Pinned H&S `CalcAttackStat` (`src/battle_util.c:7023`) applies x1.5 as an Attack-stat
     * modifier when `moveType == TYPE_X && hp <= maxHP/3`. These are the only conditional
     * abilities C4e promotes; every other ability stays on the generic capability gate.
     */
    val HNS_PINCH_ABILITY_TYPES: Map<Int, String> = mapOf(
        65 to "Grass", // Overgrow
        66 to "Fire",  // Blaze
        67 to "Water", // Torrent
        68 to "Bug"    // Swarm
    )

    const val HNS_DATA_PACK_ID = "hns_2_0_5"
    const val HNS_ENGINE = "pokeemerald-expansion"
    const val HNS_PINNED_COMMIT = "1f42b74dff0e9fe942419845d040663dd829a973"
    const val HNS_LABEL = "Pokemon Heart & Soul 2.0.5 (Release-v2.0.5, $HNS_PINNED_COMMIT)"

    /** Explicit allowlist of Tier-B-compatible pack IDs actually resolved by [GameDataPackRegistry]. */
    private val TIER_B_COMPATIBLE_PACK_IDS: Set<String> = setOf(
        "modern",
        "modern_cfru",
        "cfru",
        "rowe_2_1_9_1"
    )

    private val UNSUPPORTED_CAPABILITY = CalcCapability(
        ruleset = CalcRuleset.VANILLA_GEN3,
        mechanicsGeneration = 3,
        contentSource = "none",
        ceiling = CalcSupport.UNSUPPORTED,
        alwaysLimitations = emptyList(),
        label = "Unsupported build"
    )

    /**
     * Resolve the capability matrix row for [profile], or null when no row exists.
     *
     * Recognition is by explicit profile identity only: engine, physical/special split, pinned
     * data-pack id, and the absence of an unsupported overlay. A display name or file name can
     * never select a ruleset.
     */
    fun capabilityFor(profile: RomHackProfile): CalcCapability? {
        val packId = profile.gameDataPackId?.trim()?.lowercase()
        val engine = profile.engine.trim()
        val vanillaOrPokeemeraldEngine = engine.equals("Vanilla", ignoreCase = true) ||
            engine.equals("pokeemerald", ignoreCase = true)
        val expansionEngine = engine.equals(HNS_ENGINE, ignoreCase = true)
        val cfruEngine = engine.equals("CFRU", ignoreCase = true)

        // Manual calculations need no ROM, so an unverified retail Game Boy profile still has a row;
        // CalcRequestBoundary keeps live reads behind the profile's own verification flags.
        Gen12CalcInputs.rulesetFor(profile)?.let { ruleset ->
            val pack = Gen12CalcInputs.packFor(ruleset)
            return CalcCapability(
                ruleset = ruleset,
                mechanicsGeneration = pack.generation,
                contentSource = pack.id,
                ceiling = CalcSupport.ESTIMATED,
                alwaysLimitations = listOf(CalcLimitation.GEN12_ESTIMATED_ENGINE),
                label = "${profile.name} (Generation ${if (pack.generation == 1) "I" else "II"})"
            )
        }

        // Manual calculations need no ROM, so an unverified DS profile still has a row;
        // CalcRequestBoundary keeps live reads behind the profile's own verification flags.
        Gen45CalcInputs.rulesetFor(profile)?.let { ruleset ->
            val pack = Gen45CalcInputs.packFor(ruleset)
            return CalcCapability(
                ruleset = ruleset,
                mechanicsGeneration = pack.generation,
                contentSource = pack.id,
                ceiling = CalcSupport.ESTIMATED,
                alwaysLimitations = listOfNotNull(
                    CalcLimitation.GEN45_ESTIMATED_ENGINE,
                    CalcLimitation.GEN45_HACK_DATA_NOT_INCLUDED.takeIf {
                        com.dualdex.pokemon.nds.NdsDrayanoOverrides.forProfile(profile.id) != null
                    }
                ),
                label = "${profile.name} (Generation ${if (pack.generation == 4) "IV" else "V"})"
            )
        }

        if (profile.id == "unbound" && profile.gameDataPackId == UnboundDataPack.id &&
            cfruEngine && profile.hasPhysSpecSplit
        ) {
            return CalcCapability(
                ruleset = CalcRuleset.UNBOUND_CFRU,
                mechanicsGeneration = UnboundDataPack.generation,
                contentSource = UnboundDataPack.id,
                ceiling = CalcSupport.ESTIMATED,
                alwaysLimitations = listOf(CalcLimitation.UNBOUND_CFRU_SOURCE_APPROXIMATE),
                label = "Pokémon Unbound (CFRU)"
            )
        }

        if (packId == HNS_DATA_PACK_ID && expansionEngine && profile.hasPhysSpecSplit) {
            return CalcCapability(
                ruleset = CalcRuleset.HNS_2_0_5,
                // 3 is chosen because the hack is INDIVIDUALLY DEMONSTRATED to share three
                // generation III constants with this pipeline: the critical-hit multiplier is x2
                // (B_CRIT_MULTIPLIER GEN_3), a two-target hit is halved (B_MULTIPLE_TARGETS_DMG
                // GEN_3), and Thick Fat halves the attack stat. It is NOT an equivalence finding:
                // the generation III chart makes Steel resist Ghost and Dark while the hack's does
                // not, and the hack has Fairy. This value currently reaches no H&S result at all,
                // because the row below refuses every H&S request.
                // See docs/HNS_2_0_5_CALCULATOR_CAPABILITY.md §§3.2, 3.3.
                mechanicsGeneration = 3,
                // Pinned pack proves which names belong to this build. Data overrides are
                // forwarded via CalcDataOverrides (Gap B closed).
                contentSource = HNS_DATA_PACK_ID,
                ceiling = CalcSupport.ESTIMATED,
                // Gap C4e promotes the exact 2.0.5 ROM SHA into the profile, so this row no
                // longer carries a blanket "no hash" limitation. An untrusted or non-exact ROM
                // still adds ROM_NOT_EXACT_VERIFIED per request in evaluate().
                alwaysLimitations = emptyList(),
                label = HNS_LABEL
            )
        }

        // Exact retail vanilla Gen III only. A split-mechanics vanilla build, a CFRU hack, or any
        // other unnamed ROM must not inherit verified vanilla status: it gets its own engine-family
        // row or nothing.
        if (profile.isSupportedVanillaGen3() && !profile.hasPhysSpecSplit) {
            return CalcCapability(
                ruleset = CalcRuleset.VANILLA_GEN3,
                mechanicsGeneration = 3,
                contentSource = "gen3_vanilla",
                ceiling = CalcSupport.VERIFIED,
                // The generation III ruleset has no player-configurable damage rule, so a request
                // that matches the verified fixture inputs can be presented as verified.
                alwaysLimitations = emptyList(),
                label = "Vanilla ${profile.baseGame} (Generation III)"
            )
        }

        // Engine-family routing for verified exact-SHA-256 profiles that are not owned by a
        // bespoke exact-oracle ruleset or custom-species overlay:
        //   - Vanilla / pokeemerald (!hasPhysSpecSplit) -> VANILLA_GEN3 (ESTIMATED)
        //   - CFRU (hasPhysSpecSplit)                   -> CFRU_TIER_B (ESTIMATED)
        //   - pokeemerald-expansion (hasPhysSpecSplit)  -> EXPANSION_TIER_B (ESTIMATED)
        val isBespokeProfileId = profile.id.isBlank() ||
            RomHackProfile.isUnsupportedPlaceholder(profile) ||
            profile.id.equals("heart_and_soul", ignoreCase = true) ||
            profile.id.equals("unbound", ignoreCase = true) ||
            profile.id.startsWith("vanilla_", ignoreCase = true)
        val isBespokeOtherPack = packId in setOf(
            HNS_DATA_PACK_ID, "heart_and_soul", "hns", UnboundDataPack.id
        )
        val isTierBCompatiblePack = packId == null || packId in TIER_B_COMPATIBLE_PACK_IDS
        if (!isBespokeProfileId &&
            !isBespokeOtherPack &&
            profile.isVerified &&
            profile.memoryLayoutVerified &&
            profile.sha256Hashes.isNotEmpty() &&
            profile.customSpecies.isEmpty()
        ) {
            if (vanillaOrPokeemeraldEngine && !profile.hasPhysSpecSplit) {
                return CalcCapability(
                    ruleset = CalcRuleset.VANILLA_GEN3,
                    mechanicsGeneration = 3,
                    contentSource = "gen3_vanilla",
                    ceiling = CalcSupport.ESTIMATED,
                    alwaysLimitations = listOf(CalcLimitation.VANILLA_GEN3_HACK_ESTIMATED),
                    label = "${profile.name} (Generation III)"
                )
            }
            if (profile.hasPhysSpecSplit &&
                isTierBCompatiblePack &&
                GameDataPackRegistry.getForProfile(profile) !== Gen3VanillaDataPack
            ) {
                val contentSource = packId
                    ?.takeIf { it.isNotBlank() && it !in setOf("modern", "modern_cfru", "cfru") }
                    ?: "modern_tier_b"
                if (expansionEngine) {
                    return CalcCapability(
                        ruleset = CalcRuleset.EXPANSION_TIER_B,
                        mechanicsGeneration = 8,
                        contentSource = contentSource,
                        ceiling = CalcSupport.ESTIMATED,
                        alwaysLimitations = listOf(CalcLimitation.TIER_B_ESTIMATED_ENGINE),
                        label = "${profile.name} (Expansion Tier-B)"
                    )
                }
                if (cfruEngine) {
                    return CalcCapability(
                        ruleset = CalcRuleset.CFRU_TIER_B,
                        mechanicsGeneration = 8,
                        contentSource = contentSource,
                        ceiling = CalcSupport.ESTIMATED,
                        alwaysLimitations = listOf(CalcLimitation.TIER_B_ESTIMATED_ENGINE),
                        label = "${profile.name} (CFRU Tier-B)"
                    )
                }
            }
        }

        return manualOnlyCapability(profile)
    }

    /**
     * True for a catalogued hack whose ROM and memory layout are both still unverified. Such a hack
     * may calculate what the user typed in, and nothing that was read from the running game.
     */
    fun isManualOnly(profile: RomHackProfile): Boolean =
        !profile.isVerified && !profile.memoryLayoutVerified &&
            NextWaveHackCatalog.forProfile(profile) != null

    /** The manual-only row for [profile], or null unless its engine matches the catalogued family. */
    private fun manualOnlyCapability(profile: RomHackProfile): CalcCapability? {
        if (!isManualOnly(profile) || profile.customSpecies.isNotEmpty()) return null
        val hack = NextWaveHackCatalog.forProfile(profile) ?: return null
        val engine = when (hack.calcEngineFamily) {
            CalcEngineFamily.EXPANSION_TIER_B -> HNS_ENGINE
            CalcEngineFamily.CFRU_TIER_B -> "CFRU"
            CalcEngineFamily.VANILLA_GEN3 -> "Vanilla"
        }
        val isVanilla = hack.calcEngineFamily == CalcEngineFamily.VANILLA_GEN3
        if (!profile.engine.trim().equals(engine, ignoreCase = true) ||
            profile.hasPhysSpecSplit != hack.hasPhysicalSpecialSplit ||
            (GameDataPackRegistry.getForProfile(profile) === Gen3VanillaDataPack) != isVanilla
        ) return null
        val (ruleset, familyLimitation, family) = when (hack.calcEngineFamily) {
            CalcEngineFamily.EXPANSION_TIER_B ->
                Triple(CalcRuleset.EXPANSION_TIER_B, CalcLimitation.TIER_B_ESTIMATED_ENGINE, "Expansion Tier-B")
            CalcEngineFamily.CFRU_TIER_B ->
                Triple(CalcRuleset.CFRU_TIER_B, CalcLimitation.TIER_B_ESTIMATED_ENGINE, "CFRU Tier-B")
            CalcEngineFamily.VANILLA_GEN3 ->
                Triple(CalcRuleset.VANILLA_GEN3, CalcLimitation.VANILLA_GEN3_HACK_ESTIMATED, "Generation III")
        }
        return CalcCapability(
            ruleset = ruleset,
            mechanicsGeneration = hack.defaultGeneration,
            contentSource = if (isVanilla) "gen3_vanilla" else "modern_tier_b",
            ceiling = CalcSupport.ESTIMATED,
            alwaysLimitations = listOfNotNull(
                familyLimitation,
                CalcLimitation.UNVERIFIED_PROFILE_MANUAL_ONLY,
                CalcLimitation.VANILLA_GEN3_HACK_RULES_DIFFER.takeIf {
                    isVanilla && (hack.hasFairyType || hack.hasPhysicalSpecialSplit)
                }
            ),
            label = "${profile.name} ($family, manual only)"
        )
    }

    /**
     * [request], marked with [CalcLimitation.LIVE_INPUTS_NOT_VERIFIED] when [profile] is manual-only
     * and the request carries live evidence. The mark travels with the request, so stripping the
     * evidence afterwards cannot turn it into an acceptable manual one.
     */
    internal fun refuseLiveEvidenceIfManualOnly(
        profile: RomHackProfile,
        request: DamageCalculationRequest
    ): DamageCalculationRequest =
        if (isManualOnly(profile) && request.carriesLiveEvidence()) {
            request.copy(
                preparationLimitations = request.preparationLimitations + CalcLimitation.LIVE_INPUTS_NOT_VERIFIED
            )
        } else {
            request
        }

    /**
     * Refuses matchups where a manual-only hack's own rules disagree with the Generation III engine
     * that estimates it. The modern tables are consulted because the engine's own data has already
     * dropped the Fairy type and the per-move categories.
     */
    private fun collectVanillaEngineRuleConflicts(
        profile: RomHackProfile,
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>
    ) {
        val hack = NextWaveHackCatalog.forProfile(profile) ?: return
        val engineMove = Gen3VanillaDataPack.getMoveByName(request.move.name)
        val hackMove = engineMove?.let { ModernDataPack.getMove(it.id) }
        if (hack.hasFairyType) {
            val types = listOf(request.attacker.species, request.defender.species).flatMap { name ->
                val species = Gen3VanillaDataPack.getSpeciesByName(name)?.let { ModernDataPack.getSpecies(it.id) }
                listOf(species?.type1, species?.type2)
            } + hackMove?.type
            if (PokemonType.FAIRY in types) limitations.add(CalcLimitation.VANILLA_GEN3_FAIRY_NOT_MODELLED)
        }
        if (hack.hasPhysicalSpecialSplit && hackMove?.category != engineMove?.category) {
            limitations.add(CalcLimitation.VANILLA_GEN3_CATEGORY_NOT_MODELLED)
        }
    }

    /**
     * The production decision for [request] on [profile]. Live evidence on a manual-only profile is
     * refused and the hack's own EV rule applied before anything else reads the request.
     *
     * [trust] is the same runtime trust value the rest of the companion uses. When it is null, or
     * does not hold [RuntimeRomTrust.exactRuntimeVerified] for this profile's hashes, the verdict
     * is capped at ESTIMATED: the mechanics are known, but the running bytes are not proven to be
     * that build.
     */
    fun evaluate(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        request: DamageCalculationRequest
    ): CalcCapabilityVerdict = evaluatePrepared(
        profile,
        trust,
        EvCapPolicy.enforce(profile, refuseLiveEvidenceIfManualOnly(profile, request))
    )

    private fun evaluatePrepared(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        request: DamageCalculationRequest
    ): CalcCapabilityVerdict {
        val capability = capabilityFor(profile) ?: return unsupported(profile)
        val manualOnly = isManualOnly(profile)

        if (Gen12CalcInputs.isGen12(capability.ruleset)) {
            val limitations = LinkedHashSet(capability.alwaysLimitations)
            limitations += request.preparationLimitations
            val exact = isExactRuntimeVerified(profile, trust)
            // Defence in depth: the boundary applies the stricter in-battle gate as well.
            if (request.isFromLiveRead() && !exact) limitations += CalcLimitation.LIVE_INPUTS_NOT_VERIFIED
            val operands = Gen12CalcInputs.prepare(profile, capability.ruleset, request, limitations)
            return CalcCapabilityVerdict(
                support = if (operands == null) CalcSupport.UNSUPPORTED else CalcSupport.ESTIMATED,
                capability = capability,
                limitations = limitations.toList(),
                request = operands?.let {
                    request.copy(
                        gen = capability.mechanicsGeneration,
                        typeSystem = capability.contentSource,
                        attackerOverride = null,
                        defenderOverride = null,
                        moveOverride = null,
                        hnsRuntimeRules = null,
                        hnsLiveBattleState = null,
                        vanillaLiveBattleState = null,
                        unboundOperands = null,
                        expansionTierBOperands = null,
                        gen12Operands = it,
                        gen45Operands = null
                    )
                }
            )
        }

        if (Gen45CalcInputs.isGen45(capability.ruleset)) {
            val limitations = LinkedHashSet(capability.alwaysLimitations)
            limitations += request.preparationLimitations
            // Read from the request itself, so no caller can leave a field the game did not give out of the list.
            if (request.unknownLiveFields().isNotEmpty()) limitations += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            // Defence in depth: the boundary applies the stricter in-battle gate as well.
            if (request.isFromLiveRead() && !Gen45CalcInputs.mayReadLive(profile, trust)) {
                limitations += CalcLimitation.LIVE_INPUTS_NOT_VERIFIED
            }
            val operands = Gen45CalcInputs.prepare(profile, capability.ruleset, request, limitations)
            return CalcCapabilityVerdict(
                support = if (operands == null) CalcSupport.UNSUPPORTED else CalcSupport.ESTIMATED,
                capability = capability,
                limitations = limitations.toList(),
                request = operands?.let {
                    request.copy(
                        gen = capability.mechanicsGeneration,
                        typeSystem = capability.contentSource,
                        attackerOverride = null,
                        defenderOverride = null,
                        moveOverride = null,
                        hnsRuntimeRules = null,
                        hnsLiveBattleState = null,
                        vanillaLiveBattleState = null,
                        unboundOperands = null,
                        expansionTierBOperands = null,
                        gen12Operands = null,
                        gen45Operands = it
                    )
                }
            )
        }

        if (capability.ruleset == CalcRuleset.UNBOUND_CFRU) {
            val limitations = LinkedHashSet(capability.alwaysLimitations)
            limitations += request.preparationLimitations
            val exact = profile.isVerified && profile.memoryLayoutVerified &&
                isExactRuntimeVerified(profile, trust) &&
                UnboundSpeciesTable.ROM_SHA256.equals(trust?.activeRomSha256, ignoreCase = true)
            if (!exact) limitations += CalcLimitation.UNBOUND_ROM_NOT_EXACT_VERIFIED
            val operands = if (limitations.any { it.blocksCalculation }) null
                else UnboundCalcInputs.prepare(request, limitations)
            return CalcCapabilityVerdict(
                support = if (operands == null) CalcSupport.UNSUPPORTED else CalcSupport.ESTIMATED,
                capability = capability,
                limitations = limitations.toList(),
                request = operands?.let {
                    request.copy(
                        gen = capability.mechanicsGeneration,
                        typeSystem = UnboundCalcInputs.TYPE_SYSTEM,
                        attackerOverride = null,
                        defenderOverride = null,
                        moveOverride = null,
                        hnsRuntimeRules = null,
                        hnsLiveBattleState = null,
                        unboundOperands = it,
                        expansionTierBOperands = null,
                        gen12Operands = null,
                        gen45Operands = null
                    )
                }
            )
        }

        if (capability.ruleset == CalcRuleset.EXPANSION_TIER_B || capability.ruleset == CalcRuleset.CFRU_TIER_B) {
            val limitations = LinkedHashSet(capability.alwaysLimitations)
            limitations += request.preparationLimitations.filterNot {
                it == CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN &&
                    TierBCalcInputs.hasOnlyAssumedLiveAbilities(request)
            }
            val exact = profile.isVerified && profile.memoryLayoutVerified &&
                profile.customSpecies.isEmpty() &&
                isExactRuntimeVerified(profile, trust)
            if (!manualOnly && !exact) limitations += CalcLimitation.TIER_B_ROM_NOT_EXACT_VERIFIED
            val authorizedRequest = if (limitations.any { it.blocksCalculation }) {
                null
            } else if (capability.ruleset == CalcRuleset.EXPANSION_TIER_B) {
                TierBCalcInputs.prepareExpansion(profile, request, limitations, trust?.activeRomSha256)?.let { operands ->
                    request.copy(
                        gen = capability.mechanicsGeneration,
                        typeSystem = TierBCalcInputs.EXPANSION_TYPE_SYSTEM,
                        attackerOverride = null,
                        defenderOverride = null,
                        moveOverride = null,
                        hnsRuntimeRules = null,
                        hnsLiveBattleState = null,
                        unboundOperands = null,
                        expansionTierBOperands = operands,
                        gen12Operands = null,
                        gen45Operands = null
                    )
                }
            } else {
                TierBCalcInputs.prepareCfru(profile, request, limitations, trust?.activeRomSha256)?.let { operands ->
                    request.copy(
                        gen = capability.mechanicsGeneration,
                        typeSystem = UnboundCalcInputs.TYPE_SYSTEM,
                        attackerOverride = null,
                        defenderOverride = null,
                        moveOverride = null,
                        hnsRuntimeRules = null,
                        hnsLiveBattleState = null,
                        unboundOperands = operands,
                        expansionTierBOperands = null,
                        gen12Operands = null,
                        gen45Operands = null
                    )
                }
            }
            return CalcCapabilityVerdict(
                support = if (authorizedRequest == null) CalcSupport.UNSUPPORTED else CalcSupport.ESTIMATED,
                capability = capability,
                limitations = limitations.toList(),
                request = authorizedRequest
            )
        }

        val limitations = LinkedHashSet(capability.alwaysLimitations)
        val abilityDecisions = mutableListOf<HnsAbilityRequestDecision>()
        val itemDecisions = mutableListOf<HnsItemRequestDecision>()
        val fieldDecisions = mutableListOf<HnsFieldRequestDecision>()

        // Limitations the production preparation path already discovered are part of the decision,
        // not a separate opinion: an incomplete live read must be able to lower the verdict even
        // when every supplied field looks fine.
        limitations.addAll(request.preparationLimitations)

        if (request.gen != capability.mechanicsGeneration) {
            limitations.add(CalcLimitation.MECHANICS_GENERATION_MISMATCH)
        }

        collectRequestLimitations(profile, capability, request, limitations, abilityDecisions, itemDecisions)

        if (capability.ruleset == CalcRuleset.HNS_2_0_5) {
            val exactTrusted = isExactRuntimeVerified(profile, trust)
            val rules = if (exactTrusted) request.hnsRuntimeRules else null

            // 1. optionStyle (CATEGORY_SPLIT)
            if (rules?.optionStyle != com.dualdex.pokemon.hns.HnsOptionStyle.PER_MOVE_SPLIT &&
                rules?.optionStyle != com.dualdex.pokemon.hns.HnsOptionStyle.TYPE_BASED) {
                limitations.add(CalcLimitation.CATEGORY_SPLIT_TOGGLE_UNREADABLE)
            }

            // 2. Fairy Mode
            if (rules?.fairyTypesEnabled == null) {
                limitations.add(CalcLimitation.FAIRY_TOGGLE_UNREADABLE)
            }

            // 3. Random Types
            when (rules?.randomTypesEnabled) {
                null -> limitations.add(CalcLimitation.RANDOM_TYPES_UNREADABLE)
                true -> limitations.add(CalcLimitation.RANDOM_TYPES_ACTIVE_NOT_MODELLED)
                false -> { /* Observed OFF: no limitation */ }
            }

            // 4. Random Type Effectiveness
            when (rules?.randomTypeEffectivenessEnabled) {
                null -> limitations.add(CalcLimitation.RANDOM_TYPE_EFFECTIVENESS_UNREADABLE)
                true -> limitations.add(CalcLimitation.RANDOM_TYPE_EFFECTIVENESS_ACTIVE_NOT_MODELLED)
                false -> { /* Observed OFF: no limitation */ }
            }

            // 4b. Base Stat Equalizer rewrites every non-HP battle stat while the request still
            // carries the pinned species' ordinary base stats. The setting therefore changes a
            // value this request does not capture and cannot be cleared by downstream observation.
            // Unobserved / out-of-domain fails closed; observed nonzero blocks precisely.
            when (rules?.baseStatEqualizerMode) {
                null -> limitations.add(CalcLimitation.CHALLENGE_SETTINGS_UNREADABLE)
                0 -> { /* Observed OFF: ordinary base stats */ }
                else -> limitations.add(CalcLimitation.HNS_BASE_STAT_EQUALIZER_NOT_MODELLED)
            }

            // 4c. Random Moves rerolls the learned moveset at acquisition. The calculator never
            // consults the observed party moveset, so an active challenge means the selected move
            // cannot be proven to be the authoritative current learned move. Unobserved fails
            // closed; observed ON blocks precisely.
            when (rules?.randomMovesEnabled) {
                null -> limitations.add(CalcLimitation.CHALLENGE_SETTINGS_UNREADABLE)
                true -> limitations.add(CalcLimitation.HNS_RANDOM_MOVES_ACTIVE_NOT_MODELLED)
                false -> { /* Observed OFF: the party's own moveset is the authority */ }
            }

            // 5. Generic challenge settings unreadable
            val allRequiredObserved = rules != null &&
                (rules.optionStyle == com.dualdex.pokemon.hns.HnsOptionStyle.PER_MOVE_SPLIT ||
                 rules.optionStyle == com.dualdex.pokemon.hns.HnsOptionStyle.TYPE_BASED) &&
                rules.fairyTypesEnabled != null &&
                rules.randomTypesEnabled != null &&
                rules.randomTypeEffectivenessEnabled != null
            if (!allRequiredObserved) {
                limitations.add(CalcLimitation.CHALLENGE_SETTINGS_UNREADABLE)
            }

            // 6. Type chart modelling (Gap C1):
            // Types must be representable in the H&S type chart (standard 18 types or ???)
            val pack = GameDataPackRegistry.getForProfile(profile)
            val requestTypes = mutableListOf<String>()
            if (request.attackerOverride != null) {
                requestTypes.addAll(request.attackerOverride.types)
            } else {
                val s = pack.getSpeciesByName(request.attacker.species)
                if (s != null) {
                    requestTypes.add(s.type1.displayName)
                    s.type2?.let { requestTypes.add(it.displayName) }
                }
            }
            if (request.defenderOverride != null) {
                requestTypes.addAll(request.defenderOverride.types)
            } else {
                val s = pack.getSpeciesByName(request.defender.species)
                if (s != null) {
                    requestTypes.add(s.type1.displayName)
                    s.type2?.let { requestTypes.add(it.displayName) }
                }
            }
            if (request.moveOverride != null) {
                requestTypes.add(request.moveOverride.type)
            } else {
                val m = pack.getMoveByName(request.move.name)
                if (m != null) {
                    requestTypes.add(m.type.displayName)
                }
            }

            val unrepresentable = requestTypes.any { it !in HNS_REPRESENTABLE_TYPES }
            if (unrepresentable) {
                limitations.add(CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED)
            }

            val typeChartModelled = exactTrusted &&
                allRequiredObserved &&
                rules != null &&
                rules.randomTypesEnabled == false &&
                rules.randomTypeEffectivenessEnabled == false &&
                !unrepresentable &&
                request.typeSystem == "hns_2_0_5"

            if (!typeChartModelled) {
                limitations.add(CalcLimitation.HNS_TYPE_CHART_NOT_MODELLED)
            }

            // 7. Ordinary-damage modifier ordering (Gap C4b).
            // calculateHnsDamage in QuickJS implements the exact H&S 2.0.5 UQ4.12 roll-first
            // pipeline, supporting neutral base damage, STAB, type effectiveness, crits, stat
            // stages (-6..+6), burn, screens (Reflect / Light Screen), doubles, and rain/sun weather.
            if (hnsModifierOrderDiverges(pack, request)) {
                limitations.add(CalcLimitation.HNS_DAMAGE_MODIFIER_ORDER_NOT_MODELLED)
            }

            // 8. Badge boost observability (Gap C4b).
            // Badge possession is not a neutral default. When badge applicability is unspecified
            // (manual / out-of-battle request with no boundary-owned live state) the request must
            // fail closed, never silently compute with every badge boost false. In an active battle
            // the player attacker's badge boosts must be authoritatively observed from save memory.
            if (hnsBadgeBoostNotModelled(request)) {
                limitations.add(CalcLimitation.BADGE_BOOST_NOT_MODELLED)
            }

            // 8b. Doubles runtime target count (Gap C4b R2). H&S halves a spread move only when
            // GetMoveTargetCount(ctx) == 2, which is live target-presence state the static request
            // does not carry. Without an authoritative count, a Doubles request fails closed rather
            // than halving every spread move.
            if (hnsDoublesTargetCountNotModelled(request)) {
                limitations.add(CalcLimitation.HNS_DOUBLES_TARGET_COUNT_NOT_MODELLED)
            }

            // 8c. Live battle format (Gap C4e review round 5). H&S selects format-dependent
            // arithmetic (screens x0.667 vs x0.5, the spread target count, partner-dependent
            // branches). The request's `field.gameType` is caller/UI-owned and cannot be the
            // authority, so the boundary owns the observed `gBattlersCount` and this gate refuses
            // the whole live calculation when the label and observed topology disagree.
            if (hnsLiveBattleFormatNotModelled(request)) {
                limitations.add(CalcLimitation.HNS_LIVE_BATTLE_FORMAT_NOT_MODELLED)
            }

            if (request.hnsLiveBattleState?.observedBattlersCount == 4) {
                if (HnsDoublesAuthority.partnerPriorityUnresolved(request))
                    limitations += CalcLimitation.HNS_DOUBLES_SELECTED_TARGET_UNRESOLVED
                request.hnsLiveBattleState.doublesFailure?.let(limitations::add)
                if (request.hnsLiveBattleState.doubles == null && request.hnsLiveBattleState.doublesFailure == null)
                    limitations.add(CalcLimitation.HNS_DOUBLES_PARTNER_STATE_UNKNOWN)
            }

            // 9. Live battle state (Gap C4a R1 / C4b). The request shape carries static species/move
            // operands, but H&S mutates them during battle (current effective types, raw battle
            // stat words, dynamic move type, transient state). An active battle whose mutable
            // classes are not authoritatively observed fails closed here rather than letting the
            // static view clear the ordinary-safe path.
            if (hnsLiveBattleStateNotModelled(request)) {
                limitations.add(CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED)
            }

            // 9b. Gap C4e live-operand disposition. The boundary observed the field word,
            // electrified volatile, Glaive Rush volatile, gimmick state, HP and status; a positive
            // (or unread) value that the ordinary arithmetic does not model fails closed with its
            // own precise limitation rather than the coarse live-state blocker.
            collectHnsLiveOperandLimitations(pack, request, limitations, fieldDecisions)
        }

        if (manualOnly) {
            if (capability.ruleset == CalcRuleset.VANILLA_GEN3) {
                collectVanillaEngineRuleConflicts(profile, request, limitations)
            }
        } else if (!isExactRuntimeVerified(profile, trust)) {
            if (capability.ruleset == CalcRuleset.VANILLA_GEN3 && capability.ceiling != CalcSupport.VERIFIED) {
                limitations.add(CalcLimitation.VANILLA_GEN3_HACK_ROM_NOT_EXACT_VERIFIED)
            } else {
                limitations.add(CalcLimitation.ROM_NOT_EXACT_VERIFIED)
            }
        }

        val ignoredMechanics = collectIgnoredMechanics(
            limitations = limitations,
            abilityDecisions = abilityDecisions,
            itemDecisions = itemDecisions,
            fieldDecisions = fieldDecisions
        )
        if (HnsRepeatedStrikeAuthority.isFamily(request)) {
            HnsRepeatedStrikeCountAuthority.forRequest(request).limitation?.let(limitations::add)
            HnsRepeatedStrikeAuthority.forRequest(request).limitation?.let(limitations::add)
            if (ignoredMechanics.isNotEmpty()) limitations.add(CalcLimitation.HNS_REPEATED_STRIKE_CAVEAT_NOT_ALLOWED)
        }
        // A caveated identity the selected move itself reads is kept for the engine, which is sound
        // only when the engine applies no effect of its own for it. Otherwise refuse here.
        if (ignoredMechanics.any { HnsPostBetaMoveAuthority.readsIdentity(request, it) && !isEngineInertCaveat(it) }) {
            limitations.add(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        }
        val blocked = limitations.any { limitation ->
            when (limitation.disposition) {
                CalcLimitationDisposition.HARD_REFUSAL -> true
                CalcLimitationDisposition.NON_BLOCKING -> false
                CalcLimitationDisposition.SOFT_IGNORED_MECHANIC ->
                    !softLimitationHasCompleteEvidence(
                        limitation, ignoredMechanics, abilityDecisions, itemDecisions, fieldDecisions
                    )
            }
        }
        // Vanilla rulesets have no overrides of their own (see [CalcDataOverrides]), so any present
        // came from the caller. Dropping them keeps the executed request equal to the species and
        // move identities checked above.
        val isVanilla = capability.ruleset == CalcRuleset.VANILLA_GEN3
        val normalizedRequest = normaliseNames(
            capability.ruleset,
            request.copy(
                gen = capability.mechanicsGeneration,
                typeSystem = if (isVanilla) null else request.typeSystem,
                attackerOverride = if (isVanilla) null else request.attackerOverride,
                defenderOverride = if (isVanilla) null else request.defenderOverride,
                moveOverride = if (isVanilla) null else request.moveOverride,
                vanillaLiveBattleState = null,
                unboundOperands = null,
                expansionTierBOperands = null,
                gen12Operands = null,
                gen45Operands = null
            )
        )
        val executionRequest = neutralizeIgnoredMechanics(normalizedRequest, ignoredMechanics)
        val support = when {
            blocked -> CalcSupport.UNSUPPORTED
            // VERIFIED is reached only for a ruleset whose every damage rule is known and whose
            // request is fully covered - which today is only exact vanilla Gen III. What it claims
            // is that this pipeline reproduces that build's damage for the supplied inputs; it does
            // NOT claim to know the running game's full battle state. The known exclusions are the
            // generation III badge boost and move mechanics the engine does not model, all recorded
            // in docs/HNS_2_0_5_CALCULATOR_CAPABILITY.md §8. The golden fixtures in
            // native/tests/test_js_calc.c encode the unbadged state that claim is scoped to.
            limitations.isEmpty() && capability.ceiling == CalcSupport.VERIFIED -> CalcSupport.VERIFIED
            else -> CalcSupport.ESTIMATED
        }

        return CalcCapabilityVerdict(
            support = support,
            capability = capability,
            limitations = limitations.toList(),
            // Identity was inspected above. Only now is an explicitly ignored ability/item
            // neutralized in the execution request; the original identities remain in the
            // structured decisions and ignoredMechanics evidence attached to this verdict.
            request = if (blocked) null else executionRequest,
            hnsAbilityDecisions = abilityDecisions.toList(),
            hnsItemDecisions = itemDecisions.toList(),
            hnsFieldDecisions = fieldDecisions.toList(),
            hnsFieldDiagnostics = request.hnsLiveBattleState?.let { live ->
                CalcHnsFieldDiagnostics(
                    fieldState = live.fieldStatuses?.let(com.dualdex.pokemon.hns.HnsFieldState::decode),
                    weatherWord = if (live.weatherObserved) live.weatherWord else null,
                    defenderSideStatuses = if (live.defenderScreensObserved) live.defenderSideStatuses else null,
                    attackerElectrified = live.attackerElectrified
                )
            }.takeIf { capability.ruleset == CalcRuleset.HNS_2_0_5 },
            ignoredMechanics = ignoredMechanics
        )
    }

    /** Converts only authoritative, audited H&S unsupported-effect decisions into caveats. */
    private fun collectIgnoredMechanics(
        limitations: Set<CalcLimitation>,
        abilityDecisions: List<HnsAbilityRequestDecision>,
        itemDecisions: List<HnsItemRequestDecision>,
        fieldDecisions: List<HnsFieldRequestDecision>
    ): List<IgnoredCalcMechanic> = buildList {
        if (CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED in limitations) {
            abilityDecisions.asSequence()
                .filter {
                    it.globalCategory == com.dualdex.pokemon.hns.HnsAbilityCategory.UNSUPPORTED_DAMAGE_RELEVANT &&
                        it.abilityId != null && it.abilityId >= 0 && it.abilityName.isNotBlank() &&
                        it.relevance == HnsAbilityRequestRelevance.RELEVANT &&
                        !HnsDoublesAuthority.isExactPlusMinus(it) &&
                        !HnsAbilityContextPolicy.isExactHitEscapeLongReach(it) &&
                        !HnsAbilityContextPolicy.isExactWeightScaledMetalAbility(it) &&
                        !HnsAbilityContextPolicy.isExactOhkoSturdy(it)
                }
                .distinctBy { it.side to it.abilityId }
                .mapTo(this) { IgnoredCalcMechanic.Ability(it) }
        }
        if (CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED in limitations) {
            itemDecisions.asSequence()
                .filter {
                    it.globalCategory == com.dualdex.pokemon.hns.HnsItemCategory.UNSUPPORTED_DAMAGE_RELEVANT &&
                        it.itemId != null && it.itemId > 0 && it.itemName.isNotBlank() && it.itemName != "None" &&
                        it.relevance == HnsItemRequestRelevance.RELEVANT
                }
                .distinctBy { it.side to it.itemId }
                .mapTo(this) { IgnoredCalcMechanic.Item(it) }
        }
        if (CalcLimitation.HNS_FIELD_STATUS_NOT_MODELLED in limitations) {
            fieldDecisions.asSequence()
                .filter {
                    it.status != null && it.relevance == HnsFieldRequestRelevance.RELEVANT &&
                        it.status != com.dualdex.pokemon.hns.HnsFieldStatus.ION_DELUGE
                }
                .distinctBy { it.status }
                .mapTo(this) { IgnoredCalcMechanic.Field(it) }
        }
    }

    /**
     * Relevant decisions about survival caps, execution state and turn order. The calculator never
     * applies any of them from the ability or item identity, so that identity may be sent as is.
     */
    private val ENGINE_INERT_CAVEAT_RULES = setOf(
        "group_e_sturdy_survival_estimate", "terapagos_full_hp_relevant",
        "attacker_move_execution_state_unobserved", "speed_ability_attacker_analytic",
        "focus_sash_defender_at_max_hp", "focus_band_random_survival", "turn_order_item_attacker_analytic"
    )

    internal fun isEngineInertCaveat(mechanic: IgnoredCalcMechanic): Boolean = when (mechanic) {
        is IgnoredCalcMechanic.Ability -> mechanic.decision.rule
        is IgnoredCalcMechanic.Item -> mechanic.decision.rule
        is IgnoredCalcMechanic.Field -> null
    } in ENGINE_INERT_CAVEAT_RULES

    /**
     * Erases both the engine-facing name and the source numeric identity for each caveated
     * participant, except an identity the selected move reads as its own operand. H&S `(other)` is the engine's explicit no-ability value; an absent item is
     * ITEM_NONE semantics. This runs after policy evaluation and never changes observed inputs.
     */
    private fun neutralizeIgnoredMechanics(
        request: DamageCalculationRequest,
        ignoredMechanics: List<IgnoredCalcMechanic>
    ): DamageCalculationRequest {
        if (ignoredMechanics.isEmpty()) return request

        fun neutralize(input: CalcPokemonInput, side: HnsAbilitySide): CalcPokemonInput {
            val ignoreAbility = ignoredMechanics.any {
                it is IgnoredCalcMechanic.Ability && it.decision.side == side &&
                    !HnsPostBetaMoveAuthority.readsIdentity(request, it)
            }
            val itemSide = if (side == HnsAbilitySide.ATTACKER) HnsItemSide.ATTACKER else HnsItemSide.DEFENDER
            val ignoreItem = ignoredMechanics.any {
                it is IgnoredCalcMechanic.Item && it.decision.side == itemSide &&
                    !HnsPostBetaMoveAuthority.readsIdentity(request, it)
            }
            return input.copy(
                ability = if (ignoreAbility) "(other)" else input.ability,
                abilityId = if (ignoreAbility) null else input.abilityId,
                item = if (ignoreItem) null else input.item,
                itemId = if (ignoreItem) null else input.itemId
            )
        }

        val ignoredFieldMask = ignoredMechanics.asSequence()
            .filterIsInstance<IgnoredCalcMechanic.Field>()
            .fold(0) { mask, mechanic -> mask or mechanic.decision.rawMask }
        val liveState = request.hnsLiveBattleState?.let { live ->
            if (ignoredFieldMask == 0) live else live.copy(
                fieldStatuses = live.fieldStatuses?.and(ignoredFieldMask.inv())
            )
        }

        return request.copy(
            attacker = neutralize(request.attacker, HnsAbilitySide.ATTACKER),
            defender = neutralize(request.defender, HnsAbilitySide.DEFENDER),
            hnsLiveBattleState = liveState
        )
    }

    /** The verdict for a build with no documented calculator capability. */
    fun unsupported(profile: RomHackProfile): CalcCapabilityVerdict = CalcCapabilityVerdict(
        support = CalcSupport.UNSUPPORTED,
        capability = UNSUPPORTED_CAPABILITY,
        limitations = emptyList(),
        request = null,
        unsupportedReason = unsupportedReason(profile)
    )

    /**
     * True only when the running ROM is the exact build [profile] was verified against.
     *
     * Deliberately the same rule the rest of the companion uses: an exact match method, a profile
     * that asserts verification, a verified memory layout, and a runtime hash present in the
     * profile's own hash list.
     */
    fun isExactRuntimeVerified(profile: RomHackProfile, trust: RuntimeRomTrust?): Boolean {
        if (trust == null) return false
        if (!trust.exactRuntimeVerified) return false
        if (!profile.isVerified || !profile.memoryLayoutVerified) return false
        val active = trust.activeRomSha256 ?: return false
        return profile.sha256Hashes.any { it.equals(active, ignoreCase = true) }
    }

    /**
     * True only when the named ability's damage effect reaches the pipeline for [ruleset].
     *
     * A name the pipeline does not recognise is not an error there: it is silently ignored, which
     * is why an unrecognised ability must be refused rather than passed through.
     *
     * Names are compared on a normalised form. The engine's own comparison is case-sensitive, so the
     * normalisation happens here and the request is rewritten to the canonical spelling by
     * [normaliseNames] before it is serialised - otherwise "thick fat" would be passed through as
     * written, silently do nothing, and still be reported as verified.
     */
    fun isAbilityModelled(ruleset: CalcRuleset, ability: String): Boolean = when (ruleset) {
        CalcRuleset.VANILLA_GEN3 ->
            canonicalAbility(ability) != null
        CalcRuleset.HNS_2_0_5 ->
            com.dualdex.pokemon.hns.HnsAbilityRegistry.classify(ability).category.isSupportedForDamage
        CalcRuleset.UNBOUND_CFRU -> UnboundCalcInputs.abilityId(ability) != null
        CalcRuleset.EXPANSION_TIER_B, CalcRuleset.CFRU_TIER_B -> TierBCalcInputs.isNeutralAbility(ability)
        CalcRuleset.GEN1_RBY, CalcRuleset.GEN2_GSC -> false
        CalcRuleset.GEN4_NDS, CalcRuleset.GEN5_NDS -> Gen45CalcInputs.abilityName(ruleset, ability) != null
    }

    /**
     * True only when the numeric H&S ability ID's damage effect reaches the pipeline for [ruleset].
     */
    fun isAbilityModelled(ruleset: CalcRuleset, abilityId: Int): Boolean = when (ruleset) {
        CalcRuleset.VANILLA_GEN3 -> false
        CalcRuleset.HNS_2_0_5 ->
            abilityId in 0..com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds.ABILITY_ID_MAX &&
                com.dualdex.pokemon.hns.HnsAbilityRegistry.classify(abilityId).category.isSupportedForDamage
        CalcRuleset.UNBOUND_CFRU -> UnboundCalcInputs.isSupportedAbilityId(abilityId)
        CalcRuleset.EXPANSION_TIER_B, CalcRuleset.CFRU_TIER_B -> abilityId == 0
        CalcRuleset.GEN1_RBY, CalcRuleset.GEN2_GSC -> false
        CalcRuleset.GEN4_NDS, CalcRuleset.GEN5_NDS -> Gen45CalcInputs.packFor(ruleset).abilityName(abilityId) != null
    }

    /**
     * The canonical spelling of [ability] when the ADV pipeline models it, else null.
     *
     * The engine matches ability names exactly, so a differently-cased name is not the ability - it
     * is silently ignored. Matching leniently here and rewriting to the canonical spelling is the
     * only way to accept a reasonably-spelled name without publishing an unscaled number.
     */
    fun canonicalAbility(ability: String): String? =
        GEN3_MODELLED_ABILITIES.firstOrNull { it.equals(ability.trim(), ignoreCase = true) }

    /**
     * The limitation a held item NAME adds for [ruleset], or null when the item's damage effect
     * is faithfully represented.
     *
     * This is the manual/hypothetical name path. Live H&S participants are classified by numeric
     * ID in [collectHnsItemLimitation]; this helper exists for callers that only have a name and
     * resolves it against the exact H&S catalogue, never the generic expansion table.
     */
    fun itemLimitation(ruleset: CalcRuleset, item: String): CalcLimitation? = when (ruleset) {
        CalcRuleset.HNS_2_0_5 -> {
            val trimmed = item.trim()
            when {
                trimmed.equals("None", ignoreCase = true) -> null
                else -> {
                    val entry = com.dualdex.pokemon.hns.HnsItemRegistry.classifyByName(trimmed)
                    when {
                        entry.category.isSupportedForDamage -> null
                        entry.itemId == null -> CalcLimitation.HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE
                        else -> CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED
                    }
                }
            }
        }
        CalcRuleset.VANILLA_GEN3 ->
            if (canonicalItem(item) != null) null else CalcLimitation.ITEM_NOT_MODELLED
        CalcRuleset.UNBOUND_CFRU ->
            if (UnboundCalcInputs.isNoItem(item)) null else CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED
        CalcRuleset.EXPANSION_TIER_B, CalcRuleset.CFRU_TIER_B ->
            if (TierBCalcInputs.isNoItem(item)) null else CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED
        CalcRuleset.GEN1_RBY -> CalcLimitation.GEN12_ITEM_NOT_MODELLED
        CalcRuleset.GEN2_GSC ->
            if (Gen12CalcInputs.gen2ItemId(item) != null) null else CalcLimitation.GEN12_ITEM_NOT_MODELLED
        CalcRuleset.GEN4_NDS, CalcRuleset.GEN5_NDS ->
            if (Gen45CalcInputs.itemName(ruleset, item) != null) null else CalcLimitation.GEN45_ITEM_NOT_IN_GAME
    }

    /**
     * Records [CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED] when the selected H&S
     * move's damage semantics read held-item state and this calculator does not explicitly
     * reproduce that interaction.
     *
     * The move is resolved to the exact pack's numeric ID so a differently-cased or
     * differently-spelled name cannot dodge the audit. A move absent from the pack is already
     * refused by [CalcLimitation.MOVE_NOT_IN_PINNED_DATA]; this gate deliberately does not
     * double-report an unknown move, because it has no item interaction to reason about.
     */
    private fun collectHnsItemDependentMoveLimitation(
        pack: GameDataPack,
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>
    ) {
        val move = pack.getMoveByName(request.move.name) ?: return
        if (com.dualdex.pokemon.hns.HnsMoveItemInteractionRegistry.classify(move.id).requiresBlock &&
            HnsItemDependentMoveAuthority.resolve(request, move.id) == null
        ) {
            limitations.add(CalcLimitation.HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED)
        }
    }

    /**
     * True when [request] would exercise a damage modifier not supported by the H&S calculator
     * engine (Gap C4b arithmetic parity).
     *
     * In Gap C4b, calculateHnsDamage executes the exact H&S 2.0.5 pipeline: roll-first UQ4.12
     * half-down composition, STAB (including Adaptability), type effectiveness, crits (with drop
     * ignore rules), stat stages (-6..+6), burn, screens (Reflect / Light Screen, singles/doubles),
     * and weather (Rain / Sun).
     *
     * Requests with unsupported weather (e.g. Sandstorm / Hail), out-of-range stat stages, or
     * missing typeSystem fail closed.
     */
    private fun hnsModifierOrderDiverges(
        pack: GameDataPack,
        request: DamageCalculationRequest
    ): Boolean {
        if (request.typeSystem != "hns_2_0_5") return true
        val weather = request.field.weather?.trim()?.lowercase()
        if (!weather.isNullOrBlank() && weather != "none" &&
            !weather.contains("rain") && !weather.contains("sun")
        ) {
            return true
        }
        if (hnsHasOutOfRangeStages(request.attacker.boosts) ||
            hnsHasOutOfRangeStages(request.defender.boosts)
        ) {
            return true
        }
        return false
    }

    /** True when any stat stage is outside the supported -6..+6 range. */
    private fun hnsHasOutOfRangeStages(boosts: StatBlock?): Boolean {
        if (boosts == null) return false
        return boosts.atk !in -6..6 || boosts.def !in -6..6 ||
            boosts.spa !in -6..6 || boosts.spd !in -6..6 ||
            boosts.spe !in -6..6
    }

    /**
     * True when badge boost applicability/state is unmodelled or unobserved (Gap C4b R7).
     *
     * Badge boosts in H&S are player-side only: upstream `ShouldGetStatBadgeBoost` always returns
     * FALSE for non-player-side battlers (`!IsOnPlayerSide(battler)`). The enemy defender never
     * receives a badge boost, so only the attacker's badge state is relevant.
     *
     * A manual / out-of-battle request has no boundary-owned live state, which means badge
     * applicability is simply unspecified - it is NOT a neutral "the player owns no badges" state.
     * That fails closed here rather than silently computing with every badge boost false. In an
     * active battle the player attacker's badge state must be authoritatively observed from save
     * memory.
     */
    private fun hnsBadgeBoostNotModelled(request: DamageCalculationRequest): Boolean {
        val live = request.hnsLiveBattleState ?: return true
        // Only gate on attacker badge boosts: badges are player-side only. The defender
        // never has badge boosts regardless of battle position.
        if (request.attacker.partySlot != null && live.attackerBadgeBoosts == null) return true
        if (request.attacker.partySlot == null && request.defender.partySlot == null) return true
        return false
    }

    /** Missing/unsupported live target count cannot choose a spread modifier. */
    private fun hnsDoublesTargetCountNotModelled(request: DamageCalculationRequest): Boolean {
        if (!request.field.gameType.equals(CalcGameTypes.DOUBLES, ignoreCase = true)) return false
        val live = request.hnsLiveBattleState ?: return true
        val count = live.moveTargetCount ?: return true
        return count < 1
    }

    /** Format labels must match boundary-owned topology. Partner authority is gated separately. */
    private fun hnsLiveBattleFormatNotModelled(
        request: DamageCalculationRequest
    ): Boolean {
        val live = request.hnsLiveBattleState ?: return false
        val observed = live.observedBattlersCount ?: return true

        val requestIsSingles =
            request.field.gameType.equals(
                CalcGameTypes.SINGLES,
                ignoreCase = true
            )

        val requestIsDoubles = request.field.gameType.equals(CalcGameTypes.DOUBLES, ignoreCase = true)
        return !((observed == 2 && requestIsSingles) || (observed == 4 && requestIsDoubles))
    }

    /**
     * True when an active H&S battle carries a mutable damage operand this calculator does not
     * authoritatively observe (Gap C4a R1).
     *
     * Returns false when [DamageCalculationRequest.hnsLiveBattleState] is null: a manual
     * hypothetical, or a live read of stored party data, is not an active battle and none of these
     * operands can have been rewritten. When it is present, each class is checked independently so
     * a class that is provably neutral (observed live types that match the static record) does not
     * itself block, while every unobserved class does.
     */
    private fun hnsLiveBattleStateNotModelled(
        request: DamageCalculationRequest
    ): Boolean {
        val live = request.hnsLiveBattleState ?: return false

        // 1. Current effective battler types. They are sent as engine type overrides below, so an
        //    authoritative changed type is just as representable as the species default. Missing,
        //    out-of-domain, typeless, or third non-empty typing remains blocked.
        if (!hnsLiveTypesRepresentable(live.attackerTypes)) return true
        if (!hnsLiveTypesRepresentable(live.defenderTypes)) return true

        // 2. Raw battle stat words (Power Trick swaps gBattleMons attack/defense with unchanged
        //    stages). The runtime reader supplies these words; missing either observation blocks.
        if (!live.attackerBattleStatWordsObserved || !live.defenderBattleStatWordsObserved) return true

        // 3. Dynamic move type (Ion Deluge / Electrify via SetTypeBeforeUsingMove). The move keeps
        //    its static effect ID, so the generated effect map cannot see it. C4b.
        if (!live.dynamicMoveTypeObserved) return true

        // 4. Other transient damage state reachable by the supported ordinary subset. C4b.
        if (!live.transientStateObserved) return true

        // 5. Persistent volatile state the pinned ordinary-damage path reads (Foresight / Miracle
        //    Eye immunity bypass, Ingrain / Smack Down / Telekinesis / Magnet Rise grounding,
        //    Gastro Acid ability suppression, Roost effective-type change, and the
        //    GetAdjustedDamage substitute / endured states). An unread window cannot be assumed
        //    neutral, so it blocks here (review round 4).
        val attackerPersistent = live.attackerPersistentVolatiles
        val defenderPersistent = live.defenderPersistentVolatiles
        if (attackerPersistent == null || !attackerPersistent.observed) return true
        if (defenderPersistent == null || !defenderPersistent.observed) return true
        // Ruin is a field payload: ability replacement can leave a flag whose current holder
        // has a different identity. Require the window for every request, not only Ruin IDs.
        if (listOf(live.attackerVesselOfRuin, live.defenderVesselOfRuin,
                live.attackerSwordOfRuin, live.defenderSwordOfRuin,
                live.attackerTabletsOfRuin, live.defenderTabletsOfRuin,
                live.attackerBeadsOfRuin, live.defenderBeadsOfRuin,
                live.attackerNeutralizingGas, live.defenderNeutralizingGas).any { it == null }) return true

        return false
    }

    /** True when an authoritative current-type observation can be passed to the two-type engine. */
    private fun hnsLiveTypesRepresentable(observed: List<String>?): Boolean {
        if (observed == null || observed.isEmpty()) return false
        // The request shape carries at most two types; a third non-empty live type (e.g. a layered
        // AddType) cannot be represented and must block rather than be truncated.
        if (observed.size > 2) return false
        return observed.all { it in HNS_REPRESENTABLE_TYPES }
    }

    /**
     * Records [CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED] when the selected H&S move's
     * damage is not the source-proven ordinary `EFFECT_HIT` path this calculator reproduces.
     *
     * The lookup is by the exact pack's numeric move ID, so a differently-cased or renamed move
     * cannot dodge the audit. A move absent from the pinned pack is already refused by
     * [CalcLimitation.MOVE_NOT_IN_PINNED_DATA]; this gate deliberately does not double-report it.
     * An item-dependent move is refused by [collectHnsItemDependentMoveLimitation] instead, and
     * the mechanics registry reports it as handled elsewhere rather than adding a second blocker.
     */
    private fun collectHnsMoveMechanicsLimitation(
        pack: GameDataPack,
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>
    ) {
        val move = pack.getMoveByName(request.move.name) ?: return
        val mechanics = com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry.classify(move.id)
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_DRAIN) {
            val live = request.hnsLiveBattleState
            if (live?.fieldStatuses?.let { com.dualdex.pokemon.hns.HnsFieldState.decode(it)
                    .has(com.dualdex.pokemon.hns.HnsFieldStatus.PSYCHIC_TERRAIN) } == true &&
                live.defenderTerrainApplicability == HnsTerrainApplicability.AFFECTED &&
                HnsGroupCPolicy.effectivePriority(request, move.id)?.let { it > 0 } == true) {
                limitations.add(CalcLimitation.HNS_PRIORITY_BLOCKED)
            }
            when (request.hnsLiveBattleState?.attackerHealBlock) {
                true -> limitations.add(CalcLimitation.HNS_HEAL_BLOCK_ACTIVE)
                null -> limitations.add(CalcLimitation.HNS_HEAL_BLOCK_STATE_UNKNOWN)
                false -> Unit
            }
        }
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EARTHQUAKE) {
            when (request.hnsLiveBattleState?.defenderSemiInvulnerableState) {
                com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_NONE -> Unit
                com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_UNDERGROUND -> if (
                    com.dualdex.pokemon.hns.Hns205MoveEffects.earthquakeDamagesUndergroundById[move.id] != true)
                    limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
                null -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN)
                else -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
            }
        }
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_UNDERWATER) {
            when (request.hnsLiveBattleState?.defenderSemiInvulnerableState) {
                com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_NONE,
                com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_UNDERWATER -> Unit
                null -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN)
                else -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
            }
        }
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW) {
            val live = request.hnsLiveBattleState
            when (live?.attackerSemiInvulnerableState) {
                com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_NONE -> Unit
                null -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN)
                else -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
            }
            when (live?.attackerMultipleTurns) {
                false -> Unit
                null -> limitations.add(CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED)
                true -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
            }
            when (live?.defenderSemiInvulnerableState) {
                com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_NONE -> Unit
                null -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN)
                else -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
            }
            if (request.field.gameType != "Singles" || live?.observedBattlersCount != 2)
                limitations.add(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
            val gravityBanned = move.id in setOf(19, 340)
            when {
                !gravityBanned -> Unit
                live?.fieldStatuses == null -> limitations.add(CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED)
                live.fieldStatuses and com.dualdex.pokemon.hns.HnsFieldStatus.GRAVITY.mask != 0 ->
                    limitations.add(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
            }
            val herb = HnsHoldEffectAuthority.forRequest(request, HnsItemSide.ATTACKER)
            if (herb.state == HnsHoldEffectState.ACTIVE_EXACT && herb.effectiveHoldEffect == "HOLD_EFFECT_POWER_HERB")
                limitations.add(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        }
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_BELCH) {
            // Belch is admitted only by the party member's own source flag. Currently holding a Berry,
            // holding nothing, or a `usedHeldItem` record never substitutes for `ateBerry`.
            val live = request.hnsLiveBattleState
            when (live?.attackerAteBerry) {
                true -> Unit
                false -> limitations.add(CalcLimitation.HNS_BELCH_BERRY_NOT_EATEN)
                null -> limitations.add(CalcLimitation.HNS_BELCH_BERRY_STATE_UNKNOWN)
            }
            if (request.field.gameType != "Singles" || live?.observedBattlersCount != 2)
                limitations.add(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
            // Dynamax and the other gimmicks bypass or reshape selection; they stay refused.
            when {
                live?.attackerGimmick == null || live.attackerSelectedGimmick == null ->
                    limitations.add(CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED)
                live.attackerGimmick != 0 || live.attackerSelectedGimmick != 0 ->
                    limitations.add(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
            }
        }
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EXPLOSION) {
            val c = HnsAbilityContextPolicy.contextForRequest(request, HnsAbilitySide.ATTACKER, true)
            when (if (c.switchInEventsSettled == true) HnsFieldAbilityAuthority(c).present(6) else null) {
                true -> limitations.add(CalcLimitation.HNS_DAMP_BLOCKS_EXPLOSION)
                null -> limitations.add(CalcLimitation.HNS_EXPLOSION_EXECUTION_UNKNOWN)
                false -> Unit
            }
        }
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_STATUS_DOUBLE &&
            !HnsDefenderStatus.isValid(request.hnsLiveBattleState?.defenderStatus1)) {
            limitations.add(CalcLimitation.HNS_DEFENDER_STATUS_UNKNOWN)
        }
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_BRINE) {
            val live = request.hnsLiveBattleState
            val hp = live?.defenderHp
            val maxHp = live?.defenderMaxHp
            if (hp == null || maxHp == null || maxHp !in 1..65535 || hp !in 1..maxHp)
                limitations.add(CalcLimitation.HNS_DEFENDER_HP_UNKNOWN)
            when (live?.defenderSemiInvulnerableState) {
                0 -> Unit
                null -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN)
                else -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
            }
        }
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ESCAPE ||
            mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RAPID_SPIN) {
            when (request.hnsLiveBattleState?.defenderSemiInvulnerableState) {
                0 -> Unit
                null -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN)
                else -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
            }
        }
        if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ROLLOUT) {
            HnsRolloutAuthority.forRequest(request).limitation?.let(limitations::add)
            when (request.hnsLiveBattleState?.defenderSemiInvulnerableState) {
                0 -> Unit
                null -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN)
                else -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
            }
        }
        if (mechanics.moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitSpeedPowerMoveIds) {
            val attackerSpeed = HnsEffectiveSpeedAuthority.forRequest(request, HnsAbilitySide.ATTACKER).speed
            val defenderSpeed = HnsEffectiveSpeedAuthority.forRequest(request, HnsAbilitySide.DEFENDER).speed
            if (attackerSpeed == null || defenderSpeed == null)
                limitations.add(CalcLimitation.HNS_EFFECTIVE_SPEED_UNKNOWN)
            else if (mechanics.category == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ELECTRO_BALL && defenderSpeed == 0L)
                limitations.add(CalcLimitation.HNS_ELECTRO_BALL_DEFENDER_SPEED_ZERO)
            when (request.hnsLiveBattleState?.defenderSemiInvulnerableState) {
                0 -> Unit
                null -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_STATE_UNKNOWN)
                else -> limitations.add(CalcLimitation.HNS_SEMI_INVULNERABLE_EXECUTION_NOT_MODELLED)
            }
        }
        if (mechanics.requiresBlock || (mechanics.category in setOf(
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RECOIL,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_DRAIN,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EARTHQUAKE,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_EXPLOSION,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_UNDERWATER,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_STATUS_DOUBLE,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_BRINE,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_GYRO_BALL,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ELECTRO_BALL,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ESCAPE,
                com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RAPID_SPIN) &&
                (request.field.gameType != "Singles" || request.hnsLiveBattleState?.observedBattlersCount != 2))) {
            limitations.add(CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED)
        }
    }

    /**
     * Classifies one H&S participant's held item and records the exact limitation.
     *
     * The numeric ID is the capability authority:
     * - live read with battle-effective or party-storage provenance: an in-domain ID is classified
     *   by [com.dualdex.pokemon.hns.HnsItemRegistry.classify], an out-of-domain/absent ID is
     *   [CalcLimitation.HNS_EFFECTIVE_ITEM_UNREADABLE];
     * - live read with unknown provenance is unreadable;
     * - manual identity resolves through the exact H&S catalogue by ID or name; a name that does not
     *   resolve is [CalcLimitation.HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE];
     * - an omitted manual item is the request semantics' explicit no-item and adds no blocker.
     *
     * This is the STATIC half of the contextual capability. The move/item interaction is audited
     * separately by [collectHnsItemDependentMoveLimitation]; the final capability is the union, so a
     * statically-supported item is not silently trusted when the selected move reads item state.
     */
    private fun collectHnsItemLimitation(
        input: CalcPokemonInput,
        isAttacker: Boolean,
        request: DamageCalculationRequest,
        selectedStrikeModelled: Boolean?,
        limitations: MutableSet<CalcLimitation>,
        decisions: MutableList<HnsItemRequestDecision>
    ) {
        val suppliedItemName = input.item?.takeIf { it.isNotBlank() }
        if (input.origin == CalcInputOrigin.MANUAL && input.itemId != null && suppliedItemName != null &&
            com.dualdex.pokemon.hns.HnsItemRegistry.resolveIdByName(suppliedItemName) != input.itemId
        ) {
            limitations.add(CalcLimitation.HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE)
            return
        }

        // Global capability first; a globally unsupported or modelled item then gets exactly one
        // request-local decision, and only PROVEN_IRRELEVANT or MODELLED removes its blocker.
        fun classify(id: Int) {
            val entry = com.dualdex.pokemon.hns.HnsItemRegistry.classify(id)
            if (entry.category == com.dualdex.pokemon.hns.HnsItemCategory.PROVEN_NO_ORDINARY_DAMAGE_EFFECT) return
            val side = if (isAttacker) HnsItemSide.ATTACKER else HnsItemSide.DEFENDER
            val decision = HnsItemContextPolicy.assess(
                itemId = id,
                context = HnsItemContextPolicy.contextForRequest(request, side, selectedStrikeModelled)
            )
            decisions += decision
            if (entry.category == com.dualdex.pokemon.hns.HnsItemCategory.UNCLASSIFIED) {
                limitations.add(CalcLimitation.HNS_ITEM_EFFECT_UNCLASSIFIED)
                return
            }
            if (decision.relevance != HnsItemRequestRelevance.PROVEN_IRRELEVANT &&
                decision.relevance != HnsItemRequestRelevance.MODELLED) {
                limitations.add(CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED)
            }
        }

        if (input.origin == CalcInputOrigin.LIVE_READ) {
            when (input.itemProvenance) {
                CalcItemProvenance.BATTLE_EFFECTIVE,
                CalcItemProvenance.PARTY_STORAGE -> {
                    val id = input.itemId
                    if (id == null || input.itemOutOfDomain ||
                        !com.dualdex.pokemon.hns.HnsItemRegistry.isInDomain(id)
                    ) {
                        limitations.add(CalcLimitation.HNS_EFFECTIVE_ITEM_UNREADABLE)
                    } else {
                        classify(id)
                    }
                }
                CalcItemProvenance.UNKNOWN,
                CalcItemProvenance.MANUAL ->
                    limitations.add(CalcLimitation.HNS_EFFECTIVE_ITEM_UNREADABLE)
            }
            return
        }

        if (input.itemOutOfDomain) {
            limitations.add(CalcLimitation.HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE)
            return
        }
        val id = input.itemId
        if (id != null) {
            if (!com.dualdex.pokemon.hns.HnsItemRegistry.isInDomain(id)) {
                limitations.add(CalcLimitation.HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE)
            } else {
                classify(id)
            }
            return
        }
        val name = input.item?.takeIf { it.isNotBlank() } ?: return
        if (name.trim().equals("None", ignoreCase = true)) return
        // A manual name is only an identity once it resolves through the exact catalogue; the
        // numeric ID it resolves to is then the capability key, exactly as for a live read.
        val resolved = com.dualdex.pokemon.hns.HnsItemRegistry.resolveIdByName(name)
        if (resolved == null) {
            limitations.add(CalcLimitation.HNS_ITEM_IDENTITY_NOT_AUTHORITATIVE)
        } else {
            classify(resolved)
        }
    }

    /**
     * True when the selected H&S move is an admitted strike whose damage does not read item state,
     * or an item-dependent move [HnsItemDependentMoveAuthority] resolved for this exact request;
     * false for any other pinned move, and null when the move is not in the pinned pack.
     * This is an OPERAND of item relevance only; it never clears the move's own gates.
     */
    private fun hnsSelectedStrikeModelled(pack: GameDataPack, request: DamageCalculationRequest): Boolean? {
        val move = pack.getMoveByName(request.move.name) ?: return null
        return HnsItemDependentMoveAuthority.isSelectedStrike(request, move.id)
    }

    /** The canonical spelling of [item] when the ADV pipeline models it, else null. */
    fun canonicalItem(item: String): String? =
        GEN3_MODELLED_ITEM_NAMES.firstOrNull { it.equals(item.trim(), ignoreCase = true) }

    /**
     * Rewrites ability, held-item and weather names to the exact spelling the engine matches
     * against.
     *
     * This is not cosmetic. The engine compares all three exactly:
     *  - ability and item names are compared as strings, so a differently-cased name is silently
     *    ignored;
     *  - `Field.hasWeather` is `weathers.includes(this.weather)`, so `"rain"` and `"RAIN"` are not
     *    Rain - they behave exactly like *no weather at all* while still passing a lenient check.
     *
     * Validating leniently and forwarding verbatim would therefore reproduce the singles/Singles
     * defect this policy exists to prevent: an approved request that the engine silently reads
     * differently. Called by [evaluate] for an authorised request only, so what reaches the engine
     * is the same value the verdict was computed from.
     */
    fun normaliseNames(ruleset: CalcRuleset, request: DamageCalculationRequest): DamageCalculationRequest {
        fun fix(input: CalcPokemonInput): CalcPokemonInput = when (ruleset) {
            CalcRuleset.VANILLA_GEN3 -> input.copy(
                ability = input.ability?.let { canonicalAbility(it) ?: it },
                item = input.item?.let { canonicalItem(it) ?: it }
            )
            CalcRuleset.HNS_2_0_5 -> input.copy(
                ability = if (input.abilityId != null) {
                    com.dualdex.pokemon.hns.HnsAbilityRegistry.canonicalTitleCaseName(input.abilityId)
                        ?: input.ability?.let { com.dualdex.pokemon.hns.HnsAbilityRegistry.canonicalTitleCaseName(it) ?: it }
                } else {
                    input.ability?.let { com.dualdex.pokemon.hns.HnsAbilityRegistry.canonicalTitleCaseName(it) ?: it }
                },
                // Directly adapted modelled items return their explicit engine spelling. H&S-specific
                // item branches return null here and are serialized separately as numeric-ID-backed
                // hold-effect descriptors; neutral or request-locally irrelevant items also return
                // null. Forwarding a raw H&S source name could silently match an unrelated ADV item.
                //
                // Stripping non-modelled items is safe because a move whose damage reads item state is
                // either refused by HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED or resolved from the numeric
                // item ID, which is serialized separately and never from this display name.
                item = com.dualdex.pokemon.hns.HnsItemRegistry.engineItemName(input.itemId)
            )
            CalcRuleset.UNBOUND_CFRU,
            CalcRuleset.EXPANSION_TIER_B,
            CalcRuleset.CFRU_TIER_B,
            CalcRuleset.GEN1_RBY,
            CalcRuleset.GEN2_GSC,
            CalcRuleset.GEN4_NDS,
            CalcRuleset.GEN5_NDS -> input
        }
        return request.copy(
            attacker = fix(request.attacker),
            defender = fix(request.defender),
            field = request.field.copy(
                weather = request.field.weather?.let { canonicalWeather(it) ?: it }
            )
        )
    }

    /**
     * The canonical spelling of [weather] when the generation III pipeline models it, else null.
     *
     * Lenient on input, canonical on output, for the reason in [normaliseNames].
     */
    fun canonicalWeather(weather: String): String? =
        MODELLED_WEATHER.firstOrNull { it.equals(weather.trim(), ignoreCase = true) }

    /**
     * Records the ability limitation for one authoritative H&S classification (Gap C4e).
     *
     * Conditional abilities are authorized only from their exact live operands. Pinch abilities
     * (`Overgrow`/`Blaze`/`Torrent`/`Swarm`) use type and HP; Hustle uses category; Guts uses
     * category and status. Missing conditions fail closed with
     * [CalcLimitation.HNS_ABILITY_CONDITION_UNVERIFIED] rather than being assumed inactive.
     *
     * A modelled Attack-stage modifier is authorized only when its exact context predicate is
     * proved; other known relevant unsupported abilities can be named as caveats by the outer
     * policy, while unknown or unclassified effects remain hard refusals.
     */
    private fun collectHnsAbilityCapabilityLimitation(
        classification: com.dualdex.pokemon.hns.HnsAbilityEntry,
        isAttacker: Boolean,
        request: DamageCalculationRequest,
        selectedStrikeModelled: Boolean?,
        limitations: MutableSet<CalcLimitation>,
        decisions: MutableList<HnsAbilityRequestDecision>
    ) {
        val moveAuthority = HnsMoveAuthority.forRequest(request, selectedStrikeModelled)
        // Mold Breaker only matters when the current defender has an immunity that would
        // otherwise participate. The request-local Group C gate adds a hard blocker for that
        // precise interaction; the global unsupported label alone would incorrectly refuse
        // unrelated defenders and moves before the interaction could be assessed.
        if (isAttacker && classification.abilityId != null &&
            classification.abilityId in HnsGroupCPolicy.moldBreakerAbilityIds
        ) return

        val pinchType = classification.abilityId?.let { HNS_PINCH_ABILITY_TYPES[it] }
        if (pinchType != null) {
            if (!isAttacker) return // defender pinch abilities never modify incoming damage
            val moveType = moveAuthority.effectiveType?.displayName
            if (moveType == null) {
                // The ability is classified; what is missing is the final type operand that
                // decides whether this conditional effect applies. Keep this distinct from an
                // unclassified ability, even when the source type alone does not match, because
                // an unresolved dynamic rewrite may still make the move relevant.
                limitations.add(CalcLimitation.HNS_ABILITY_CONDITION_UNVERIFIED)
                decisions += HnsAbilityRequestDecision(
                    abilityId = classification.abilityId,
                    abilityName = classification.titleCaseName,
                    side = HnsAbilitySide.ATTACKER,
                    globalCategory = classification.category,
                    relevance = HnsAbilityRequestRelevance.UNKNOWN,
                    rule = "pinch_ability_effective_type_unverified",
                    source = "src/battle_util.c:7023",
                    rationale = "The effective move type needed to decide this conditional ability is not authoritative."
                )
            } else if (!moveType.equals(pinchType, ignoreCase = true)) {
                // Provably irrelevant for this move's type.
            } else {
                val hp = request.hnsLiveBattleState?.attackerHp
                val maxHp = request.hnsLiveBattleState?.attackerMaxHp
                if (hp == null || maxHp == null || maxHp <= 0) {
                    limitations.add(CalcLimitation.HNS_ABILITY_CONDITION_UNVERIFIED)
                    decisions += HnsAbilityRequestDecision(
                        abilityId = classification.abilityId,
                        abilityName = classification.titleCaseName,
                        side = HnsAbilitySide.ATTACKER,
                        globalCategory = classification.category,
                        relevance = HnsAbilityRequestRelevance.UNKNOWN,
                        rule = "pinch_ability_hp_condition_unverified",
                        source = "src/battle_util.c:7023",
                        rationale = "The move matches this conditional ability, but authoritative HP/max HP is missing."
                    )
                }
            }
            return
        }
        val modelledConditionalContext =
            classification.category == com.dualdex.pokemon.hns.HnsAbilityCategory.MODELLED_HNS_CONDITIONAL &&
                HnsAbilityContextPolicy.hasModelledConditionalDamageContext(classification.abilityId)
        if (classification.category == com.dualdex.pokemon.hns.HnsAbilityCategory.UNSUPPORTED_DAMAGE_RELEVANT ||
            modelledConditionalContext
        ) {
            val side = if (isAttacker) HnsAbilitySide.ATTACKER else HnsAbilitySide.DEFENDER
            val decision = HnsAbilityContextPolicy.assess(
                abilityId = classification.abilityId ?: -1,
                context = HnsAbilityContextPolicy.contextForRequest(request, side, selectedStrikeModelled)
            )
            decisions += decision
            if (classification.category == com.dualdex.pokemon.hns.HnsAbilityCategory.UNSUPPORTED_DAMAGE_RELEVANT &&
                decision.relevance != HnsAbilityRequestRelevance.PROVEN_IRRELEVANT &&
                !HnsAbilityContextPolicy.isExactStatusDoubleComatose(decision) &&
                !HnsAbilityContextPolicy.isExactHitEscapeLongReach(decision) &&
                !HnsAbilityContextPolicy.isExactWeightScaledMetalAbility(decision) &&
                !HnsAbilityContextPolicy.isExactOhkoSturdy(decision) &&
                !(request.hnsLiveBattleState?.doubles != null &&
                    HnsDoublesAuthority.isExactPlusMinus(decision))
            ) {
                limitations.add(CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED)
            } else if (modelledConditionalContext && decision.relevance == HnsAbilityRequestRelevance.UNKNOWN) {
                // Group D conditional stages are exact only where their required type/category,
                // source move metadata, and live status operands are authoritative.
                limitations.add(CalcLimitation.HNS_ABILITY_CONDITION_UNVERIFIED)
            }
        } else if (!classification.category.isSupportedForDamage) {
            decisions += HnsAbilityRequestDecision(
                abilityId = classification.abilityId,
                abilityName = classification.titleCaseName,
                side = if (isAttacker) HnsAbilitySide.ATTACKER else HnsAbilitySide.DEFENDER,
                globalCategory = classification.category,
                relevance = HnsAbilityRequestRelevance.UNKNOWN,
                rationale = "Unresolved global ability classification always fails closed."
            )
            limitations.add(CalcLimitation.HNS_ABILITY_EFFECT_UNCLASSIFIED)
        }
    }

    /**
     * Records the Gap C4e live-operand limitations for an active H&S battle.
     *
     * The boundary has already observed the operands ([CalcHnsLiveBattleState]); this decides
     * whether the observed values are usable:
     *  - every active `gFieldStatuses` bit is decided on its own by [HnsFieldContextPolicy]; a bit
     *    proven irrelevant is cleared, a known relevant bit can be named as a caveat, and unknown
     *    relevance blocks with [CalcLimitation.HNS_FIELD_STATUS_NOT_MODELLED];
     *  - an active dynamic-type retype (Electrify, or Ion Deluge on a Normal move) blocks;
     *  - an active defender Glaive Rush volatile blocks (x2 not modelled);
     *  - an unread gimmick blocks; an active gimmick blocks;
     *  - an unread live attacker status blocks; positive status is accepted only for exact
     *    modelled physical Guts, poison-only Toxic Boost, and Special burn Flare Boost paths.
     */
    private fun collectHnsLiveOperandLimitations(
        pack: GameDataPack,
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>,
        fieldDecisions: MutableList<HnsFieldRequestDecision>
    ) {
        val live = request.hnsLiveBattleState ?: return
        val selectedMoveId = pack.getMoveByName(request.move.name)?.id
        val variableMultiHitSuppressionExact = selectedMoveId?.let {
            HnsRepeatedStrikeCountAuthority.isVariableCountMove(it)
        } == true &&
            HnsRepeatedStrikeCountAuthority.suppressionStateExactForVariableCount(request)
        val moveAuthority = HnsMoveAuthority.forRequest(request, hnsSelectedStrikeModelled(pack, request))
        val preFieldType = moveAuthority.preFieldType?.displayName
        val effectiveMoveType = moveAuthority.effectiveType?.displayName
        val fieldStatuses = live.fieldStatuses
        val electrified = live.attackerElectrified
        // Field conditions are decided bit by bit from the raw observed word. A field decision only
        // ever adds its own limitation; it never removes one recorded elsewhere, and nothing recorded
        // elsewhere removes it. Ion Deluge keeps its dedicated dynamic-type limitation below.
        if (fieldStatuses != null) {
            val move = pack.getMoveByName(request.move.name)
            val decisions = HnsFieldContextPolicy.assess(
                state = com.dualdex.pokemon.hns.HnsFieldState.decode(fieldStatuses),
                context = HnsFieldContextPolicy.contextForRequest(request, hnsSelectedStrikeModelled(pack, request), move?.id)
            )
            fieldDecisions += decisions
            for (decision in decisions) {
                when {
                    decision.relevance == HnsFieldRequestRelevance.PROVEN_IRRELEVANT -> Unit
                    decision.relevance == HnsFieldRequestRelevance.MODELLED -> Unit
                    decision.status == com.dualdex.pokemon.hns.HnsFieldStatus.ION_DELUGE &&
                        decision.relevance == HnsFieldRequestRelevance.RELEVANT ->
                        limitations.add(CalcLimitation.HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED)
                    else -> limitations.add(CalcLimitation.HNS_FIELD_STATUS_NOT_MODELLED)
                }
            }
        }
        if (fieldStatuses != null && electrified != null) {
            val ionDelugeActive = (fieldStatuses and HNS_STATUS_FIELD_ION_DELUGE) != 0 &&
                preFieldType.equals("Normal", ignoreCase = true)
            if (electrified || ionDelugeActive) {
                limitations.add(CalcLimitation.HNS_DYNAMIC_MOVE_TYPE_ACTIVE_NOT_MODELLED)
            }
        }
        if (live.defenderGlaiveRush == true) {
            limitations.add(CalcLimitation.HNS_GLAIVE_RUSH_ACTIVE_NOT_MODELLED)
        }
        // Charge is consumed at its pinned base-power stage from the boundary-owned timer.
        // Unread/out-of-domain timers keep the independent live-state gate closed.
        // Tar Shot doubles a Fire move against the observed defender; an irrelevant move type
        // cannot be affected, so only the relevant positive case is refused.
        if (live.defenderTarShot == true &&
            effectiveMoveType.equals("Fire", ignoreCase = true)
        ) {
            limitations.add(CalcLimitation.HNS_TAR_SHOT_ACTIVE_NOT_MODELLED)
        }
        val attackerGimmick = live.attackerGimmick
        val defenderGimmick = live.defenderGimmick
        val attackerSelectedGimmick = live.attackerSelectedGimmick
        val defenderSelectedGimmick = live.defenderSelectedGimmick
        if (attackerGimmick == null || defenderGimmick == null ||
            attackerSelectedGimmick == null || attackerSelectedGimmick !in 0 until com.dualdex.pokemon.hns.HnsGroupDLayout.GIMMICKS_COUNT ||
            defenderSelectedGimmick == null || defenderSelectedGimmick !in 0 until com.dualdex.pokemon.hns.HnsGroupDLayout.GIMMICKS_COUNT) {
            limitations.add(CalcLimitation.HNS_GIMMICK_STATE_UNREADABLE)
        } else if (attackerGimmick != 0 || defenderGimmick != 0 ||
            attackerSelectedGimmick != 0 || defenderSelectedGimmick != 0) {
            limitations.add(CalcLimitation.HNS_GIMMICK_ACTIVE_NOT_MODELLED)
        }
        val status1 = live.attackerStatus1
        val hnsCategory = HnsMoveAuthority.forRequest(request, hnsSelectedStrikeModelled(pack, request)).category
        val gutsPhysicalStatusIsModelled = request.attacker.abilityId == 62 &&
            hnsCategory == com.dualdex.pokemon.MoveCategory.PHYSICAL &&
            status1 != null &&
            (status1 and 0x1fff.inv()) == 0 &&
            (status1 and 0x10ff) != 0
        val toxicBoostPoisonIsModelled = request.attacker.abilityId == 137 &&
            hnsCategory != null && status1 != null && hasOnlyPinnedPoisonStatus(status1)
        val flareBoostBurnIsModelled = request.attacker.abilityId == 138 &&
            hnsCategory != null && status1 == 0x10
        val facadeStatusIsModelled = selectedMoveId == HnsPostBetaMoveAuthority.MOVE_FACADE &&
            hnsCategory == com.dualdex.pokemon.MoveCategory.PHYSICAL &&
            status1 != null && HnsPostBetaMoveAuthority.hasOnlyPinnedFacadeStatus(status1)
        // Snore executes only while asleep, and sleep changes no other operand of its hit.
        val snoreSleepIsModelled = selectedMoveId == HnsPostBetaMoveAuthority.MOVE_SNORE &&
            status1 != null && status1 in 1..com.dualdex.pokemon.hns.Hns205MoveEffects.STATUS1_SLEEP
        if (status1 == null || status1 != 0 && !gutsPhysicalStatusIsModelled &&
            !toxicBoostPoisonIsModelled && !flareBoostBurnIsModelled &&
            !facadeStatusIsModelled && !snoreSleepIsModelled
        ) {
            limitations.add(CalcLimitation.HNS_LIVE_STATUS_NOT_MODELLED)
        }
        // Recoil self-thaw occurs before damage, unlike recoil/secondary consequences.
        // Do not reuse a menu-time Guts/Frostbite operand across that execution transition.
        if (selectedMoveId in com.dualdex.pokemon.hns.Hns205MoveEffects.recoilThawsUserMoveIds &&
            (status1 == null || status1 and 0x1020 != 0)) {
            limitations.add(CalcLimitation.HNS_LIVE_STATUS_NOT_MODELLED)
        }
        // Live field conditions (Gap C4e correction). The boundary binds these from the observed
        // battle-global weather word and defender-side status word; an unread word must never be
        // treated as an observed neutral one.
        if (!live.weatherObserved) {
            limitations.add(CalcLimitation.HNS_LIVE_WEATHER_UNKNOWN)
        } else if (live.weatherWord and
            com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds.B_WEATHER_MODELLED.inv() != 0
        ) {
            limitations.add(CalcLimitation.HNS_LIVE_WEATHER_NOT_MODELLED)
        }
        if (!live.defenderScreensObserved) {
            limitations.add(CalcLimitation.HNS_LIVE_SCREENS_UNKNOWN)
        } else if (live.defenderSideStatuses and
            (com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds.SIDE_STATUS_MODELLED or
                if (selectedMoveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitSpeedPowerMoveIds) 0x410 else 0).inv() != 0
        ) {
            limitations.add(CalcLimitation.HNS_LIVE_SIDE_STATUS_NOT_MODELLED)
        }
        // Persistent volatile state (review round 4). The first production subset does not model
        // any positive behavior of these states, so each observed-active class refuses with its own
        // precise limitation. Both battlers are checked: Foresight / Miracle Eye / grounding are
        // read on the defender, Gastro Acid suppresses either battler's effective ability, and
        // Roost changes either battler's effective types.
        val attackerPersistent = live.attackerPersistentVolatiles
        val defenderPersistent = live.defenderPersistentVolatiles
        if (attackerPersistent != null && defenderPersistent != null) {
            if (attackerPersistent.foresight || defenderPersistent.foresight) {
                limitations.add(CalcLimitation.HNS_FORESIGHT_ACTIVE_NOT_MODELLED)
            }
            if (attackerPersistent.miracleEye || defenderPersistent.miracleEye) {
                limitations.add(CalcLimitation.HNS_MIRACLE_EYE_ACTIVE_NOT_MODELLED)
            }
            if (attackerPersistent.root || defenderPersistent.root ||
                attackerPersistent.smackDown || defenderPersistent.smackDown ||
                attackerPersistent.telekinesis || defenderPersistent.telekinesis ||
                attackerPersistent.magnetRise || defenderPersistent.magnetRise
            ) {
                limitations.add(CalcLimitation.HNS_GROUNDING_VOLATILE_ACTIVE_NOT_MODELLED)
            }
            if (attackerPersistent.roostActive || defenderPersistent.roostActive) {
                limitations.add(CalcLimitation.HNS_ROOST_ACTIVE_NOT_MODELLED)
            }
            if (attackerPersistent.gastroAcid || defenderPersistent.gastroAcid ||
                live.attackerNeutralizingGas == true || live.defenderNeutralizingGas == true) {
                if (!variableMultiHitSuppressionExact)
                    limitations.add(CalcLimitation.HNS_ABILITY_SUPPRESSED_NOT_MODELLED)
            }
            if (attackerPersistent.substitute || defenderPersistent.substitute) {
                limitations.add(CalcLimitation.HNS_SUBSTITUTE_ACTIVE_NOT_MODELLED)
            }
            if (attackerPersistent.endured || defenderPersistent.endured) {
                limitations.add(CalcLimitation.HNS_ENDURED_ACTIVE_NOT_MODELLED)
            }
        }
    }

    /** The pinned `STATUS1_PSN_ANY` predicate plus only the toxic counter bits it owns. */
    private fun hasOnlyPinnedPoisonStatus(status1: Int): Boolean {
        val definedMask = 0x1fff // include/constants/battle.h:163
        val poisonAnyMask = 0x88 // STATUS1_POISON | STATUS1_TOXIC_POISON, line 162
        val toxicPoisonMask = 0x80 // STATUS1_TOXIC_POISON, line 158
        val toxicCounterMask = 0x0f00 // STATUS1_TOXIC_COUNTER, line 159
        if (status1 < 0 || (status1 and definedMask.inv()) != 0 ||
            (status1 and poisonAnyMask) == 0
        ) return false
        val allowedToxicCounter = if (status1 and toxicPoisonMask != 0) toxicCounterMask else 0
        return (status1 and poisonAnyMask.inv() and allowedToxicCounter.inv()) == 0
    }

    /**
     * True when a vanilla Generation III request is a **Doubles** battle with an active Reflect or
     * Light Screen, the one screen shape whose cartridge arithmetic this pipeline does not
     * reproduce (see [CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED]).
     *
     * Both the physical screen (Reflect, read for a physical move) and the special screen (Light
     * Screen, read for a special move) are refused, and the check deliberately does not narrow by
     * move category: the request shape cannot express the cartridge's own target-presence
     * condition (`CountAliveMonsInBattle(BATTLE_ALIVE_DEF_SIDE) == 2`), so there is no input that
     * would make the reproduced branch provable.
     */
    private fun vanillaDoublesScreenNotModelled(request: DamageCalculationRequest): Boolean {
        if (!request.field.gameType.equals(CalcGameTypes.DOUBLES, ignoreCase = true)) return false
        val side = request.field.defenderSide ?: return false
        return side.isReflect || side.isLightScreen
    }

    /**
     * True when a vanilla Generation III request is a **Doubles** battle whose move the shipped
     * pipeline reduces as a spread move (see
     * [CalcLimitation.VANILLA_DOUBLES_SPREAD_NOT_MODELLED]).
     *
     * The cartridge's condition is `CountAliveMonsInBattle(BATTLE_ALIVE_DEF_SIDE) == 2`, which the
     * static request cannot carry: there is no target-presence operand, and for vanilla there is no
     * live reader that supplies one either. The request therefore fails closed whenever the move is
     * one the pipeline would reduce, which [Gen3DoublesSpreadMoves] enumerates from the pinned
     * source.
     *
     * The table is a superset-safe construction rather than a guess about the engine: the host
     * suite (`check_gen3_spread_move_table_matches_engine`) recovers every Generation III move's
     * pre-roll damage in Singles and Doubles and fails if the engine reduces any move this table
     * omits, so a table that drifted out of date cannot silently let a reduced move through.
     */
    private fun vanillaDoublesSpreadNotModelled(request: DamageCalculationRequest): Boolean {
        if (!request.field.gameType.equals(CalcGameTypes.DOUBLES, ignoreCase = true)) return false
        return Gen3DoublesSpreadMoves.isSpread(request.move.name)
    }

    private fun collectRequestLimitations(
        profile: RomHackProfile,
        capability: CalcCapability,
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>,
        abilityDecisions: MutableList<HnsAbilityRequestDecision>,
        itemDecisions: MutableList<HnsItemRequestDecision>
    ) {
        val pack = if (capability.ruleset == CalcRuleset.VANILLA_GEN3) {
            Gen3VanillaDataPack
        } else {
            GameDataPackRegistry.getForProfile(profile)
        }
        val selectedStrikeModelled = if (capability.ruleset == CalcRuleset.HNS_2_0_5) hnsSelectedStrikeModelled(pack, request) else null

        // The bridge selects content by name. If a name is not in this build's pinned data, the
        // engine would fall back to its own record and produce a confident number from another
        // game's base stats, typing, or base power.
        // For VANILLA_GEN3, Gen3VanillaDataPack falls back to SpeciesDatabase/MoveDatabase (which
        // carry Gen 4+ records for display); bound VANILLA_GEN3 strictly to Gen I–III National Dex
        // species (1..386) and moves (1..354) so post-Gen-3 content fails closed.
        fun speciesKnown(name: String, id: Int?, override: CalcSpeciesOverride?): Boolean {
            if (capability.ruleset == CalcRuleset.VANILLA_GEN3) {
                val species = pack.getSpeciesByName(name)
                return species != null && species.id in 1..GEN3_MAX_SPECIES_ID
            }
            if (pack.hasSpeciesByName(name)) return true
            if (capability.ruleset != CalcRuleset.HNS_2_0_5 || id == null || override == null) return false
            return override == CalcDataOverrides.buildSpeciesOverride(
                name, pack, request.hnsRuntimeRules?.fairyTypesEnabled, id)
        }
        if (!speciesKnown(request.attacker.species, request.hnsLiveBattleState?.attackerSpeciesId, request.attackerOverride) ||
            !speciesKnown(request.defender.species, request.hnsLiveBattleState?.defenderSpeciesId, request.defenderOverride)) {
            limitations.add(CalcLimitation.SPECIES_NOT_IN_PINNED_DATA)
        }
        val moveKnown = if (capability.ruleset == CalcRuleset.VANILLA_GEN3) {
            val move = pack.getMoveByName(request.move.name)
            move != null && move.id in 1..GEN3_MAX_MOVE_ID
        } else {
            pack.hasMoveByName(request.move.name)
        }
        if (!moveKnown) {
            limitations.add(CalcLimitation.MOVE_NOT_IN_PINNED_DATA)
        }

        // Gap C3 item capability is contextual, not a property of the item alone. The static
        // item audit answers only whether an item's OWN hold effect touches the ordinary
        // damage path; a move whose damage semantics read item identity, presence or absence
        // is a separate interaction this calculator does not reproduce. The authorized request
        // strips supported items before the engine, which destroys exactly that input, so the
        // move must be refused here: before it reaches the engine and silently no-ops on the
        // wrong item state.
        if (capability.ruleset == CalcRuleset.HNS_2_0_5) {
            collectHnsItemDependentMoveLimitation(pack, request, limitations)
            collectHnsMoveMechanicsLimitation(pack, request, limitations)
            limitations.addAll(HnsGroupCPolicy.integrityLimitations(request))
        }

        // Field conditions the generation III pipeline cannot express. The engine accepts these
        // keys and then ignores the value, which would turn a Snow or terrain battle into a
        // confident no-weather, no-terrain number.
        request.field.weather?.takeIf { it.isNotBlank() }?.let { weather ->
            if (canonicalWeather(weather) == null) {
                limitations.add(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
            }
        }
        // H&S terrain authority is the observed raw field-status word carried on the live
        // battle state. The generic terrain label is caller-owned UI input and cannot change
        // the H&S execution request or its capability decision.
        if (capability.ruleset != CalcRuleset.HNS_2_0_5 && !request.field.terrain.isNullOrBlank()) {
            limitations.add(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        }

        // Field conditions the generation III pipeline expresses with the wrong operation order.
        // The vanilla ruleset advertises VERIFIED, so a Doubles screen whose cartridge arithmetic
        // this pipeline does not reproduce must fail closed rather than be published as verified.
        if (capability.ruleset == CalcRuleset.VANILLA_GEN3 && vanillaDoublesScreenNotModelled(request)) {
            limitations.add(CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED)
        }

        // The Doubles spread reduction has the same shape of problem: the games decide it from the
        // number of opposing battlers actually present, and this request cannot express that.
        if (capability.ruleset == CalcRuleset.VANILLA_GEN3 &&
            vanillaDoublesSpreadNotModelled(request)
        ) {
            limitations.add(CalcLimitation.VANILLA_DOUBLES_SPREAD_NOT_MODELLED)
        }

        listOf(request.attacker to true, request.defender to false).forEach { (input, isAttacker) ->
            if (capability.ruleset == CalcRuleset.HNS_2_0_5) {
                if (input.origin == CalcInputOrigin.MANUAL && input.abilityId != null && !input.ability.isNullOrBlank() &&
                    com.dualdex.pokemon.hns.HnsAbilityRegistry.classify(input.ability).abilityId != input.abilityId
                ) {
                    limitations.add(CalcLimitation.HNS_ABILITY_IDENTITY_NOT_AUTHORITATIVE)
                }
                if (input.origin == CalcInputOrigin.LIVE_READ) {
                    if (input.unknownFields.contains(CalcInputField.ABILITY) || input.ability.isNullOrBlank() || input.abilityId == null) {
                        limitations.add(CalcLimitation.HNS_EFFECTIVE_ABILITY_UNREADABLE)
                    } else if (input.abilityId !in 0..com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds.ABILITY_ID_MAX) {
                        limitations.add(CalcLimitation.HNS_EFFECTIVE_ABILITY_UNREADABLE)
                    } else {
                        // Authoritative numeric ability ID determines capability verdict,
                        // NEVER the display name string.
                        collectHnsAbilityCapabilityLimitation(
                            classification = com.dualdex.pokemon.hns.HnsAbilityRegistry.classify(input.abilityId),
                            isAttacker = isAttacker,
                            request = request,
                            selectedStrikeModelled = selectedStrikeModelled,
                            limitations = limitations,
                            decisions = abilityDecisions
                        )
                    }
                } else {
                    if (input.ability.isNullOrBlank()) {
                        limitations.add(CalcLimitation.HNS_EFFECTIVE_ABILITY_UNREADABLE)
                    } else {
                        val classification = if (input.abilityId != null) {
                            com.dualdex.pokemon.hns.HnsAbilityRegistry.classify(input.abilityId)
                        } else {
                            com.dualdex.pokemon.hns.HnsAbilityRegistry.classify(input.ability)
                        }
                        collectHnsAbilityCapabilityLimitation(
                            classification = classification,
                            isAttacker = isAttacker,
                            request = request,
                            selectedStrikeModelled = selectedStrikeModelled,
                            limitations = limitations,
                            decisions = abilityDecisions
                        )
                    }
                }

                collectHnsItemLimitation(input, isAttacker, request, selectedStrikeModelled, limitations, itemDecisions)
            } else {
                input.ability?.takeIf { it.isNotBlank() }?.let { ability ->
                    if (!isAbilityModelled(capability.ruleset, ability)) {
                        limitations.add(CalcLimitation.ABILITY_NOT_MODELLED)
                    }
                }

                input.item?.takeIf { it.isNotBlank() }?.let { item ->
                    itemLimitation(capability.ruleset, item)?.let(limitations::add)
                }
            }

            input.boosts?.let { boosts ->
                if (listOf(boosts.atk, boosts.def, boosts.spa, boosts.spd, boosts.spe)
                        .any { it !in BOOST_RANGE }
                ) {
                    limitations.add(CalcLimitation.BOOSTS_OUT_OF_RANGE)
                }
            }
            input.ivs?.let { ivs ->
                if (listOf(ivs.hp, ivs.atk, ivs.def, ivs.spa, ivs.spd, ivs.spe)
                        .any { it !in IV_RANGE }
                ) {
                    limitations.add(CalcLimitation.STAT_VALUES_OUT_OF_RANGE)
                }
            }
            input.evs?.let { evs ->
                if (listOf(evs.hp, evs.atk, evs.def, evs.spa, evs.spd, evs.spe)
                        .any { it !in EV_RANGE }
                ) {
                    limitations.add(CalcLimitation.STAT_VALUES_OUT_OF_RANGE)
                }
            }
            if (input.level !in LEVEL_RANGE) {
                limitations.add(CalcLimitation.LEVEL_OUT_OF_RANGE)
            }
            input.status?.takeIf { it.isNotBlank() }?.let { status ->
                // Case-sensitive on purpose: the engine's status comparison is exact, so "BRN"
                // is not burn to it. It would count as *a* status and turn on Guts and Marvel
                // Scale while skipping the burn halving.
                if (status !in MODELLED_STATUSES) {
                    limitations.add(CalcLimitation.STATUS_NOT_MODELLED)
                }
            }
        }
    }

    private fun unsupportedReason(profile: RomHackProfile): String = when {
        profile.id.isBlank() -> "no active ROM profile; no calculator capability is documented"
        profile.customSpecies.isNotEmpty() ->
            "profile '${profile.id}' defines custom species; no calculator capability is documented for it"
        (profile.engine.equals("Vanilla", ignoreCase = true) ||
            profile.engine.equals("pokeemerald", ignoreCase = true)) && profile.hasPhysSpecSplit ->
            "profile '${profile.id}' is a split-mechanics vanilla build; no calculator capability is documented for it"
        !profile.isVerified || !profile.memoryLayoutVerified ->
            "profile '${profile.id}' is not a verified build; no calculator capability is documented for it"
        else -> "profile '${profile.id}' has no documented calculator capability"
    }
}
