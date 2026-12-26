package com.dualdex.calculator

import com.dualdex.pokemon.hns.HnsBattlerGender
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.pokemon.hns.HnsChallengeSettingsStatus

data class CalcPokemonInput(
    val species: String,
    val level: Int = 50,
    val item: String? = null,
    val nature: String? = null,
    val ability: String? = null,
    val curHP: Int? = null,
    val ivs: StatBlock? = null,
    val evs: StatBlock? = null,
    val boosts: StatBlock? = null,
    val status: String? = null,
    /**
     * Where these values came from. A live memory read must never be able to pass for a complete
     * observation: the engine cannot distinguish an omitted status from a neutral one, so the
     * capability policy needs the origin to decide whether silence may be reported as verified.
     *
     * Defaults to [CalcInputOrigin.MANUAL] for callers that are asserting values rather than
     * reading them.
     */
    val origin: CalcInputOrigin = CalcInputOrigin.MANUAL,
    /**
     * Damage-relevant fields this participant's source could not supply, carried on the request so
     * the boundary can evaluate completeness without a side channel.
     *
     * An empty list means nothing was known to be missing; it is not a claim that the values are
     * complete. Only a reader that reports what it could not carry populates this.
     */
    val unknownFields: List<CalcInputField> = emptyList(),
    /**
     * Party slot provenance for live reads (0-indexed party slot, or null if manual/unknown).
     * Used by [CalcRequestBoundary] to verify that live runtime observations match this
     * specific participant rather than another party member or stale battler.
     */
    val partySlot: Int? = null,
    /**
     * Authoritative numeric ability ID for Heart & Soul 2.0.5 live reads (or null if manual/unknown).
     * Used by [CalcCapabilityPolicy] to determine ability capability directly from the authoritative
     * runtime ID rather than from a display name string.
     */
    val abilityId: Int? = null,
    /**
     * Authoritative numeric item ID for Heart & Soul 2.0.5 (or null if manual/unknown). For a live
     * read this is the engine's current held-item identity (`gBattleMons[battler].item`) when the
     * participant is the active battler, or the exact parsed party held-item ID for a bench
     * participant. Capability is decided from this numeric ID, never from [item].
     */
    val itemId: Int? = null,
    /** Where [itemId] came from; only [CalcItemProvenance.BATTLE_EFFECTIVE] is current battle state. */
    val itemProvenance: CalcItemProvenance = CalcItemProvenance.MANUAL,
    /** True when an observed item ID was outside the exact H&S item domain. */
    val itemOutOfDomain: Boolean = false,
    val unbound: CalcUnboundParticipant? = null,
    /** Gen 1/2 only; see [CalcGen12Participant] for how DVs and Stat Exp are carried. */
    val gen12: CalcGen12Participant? = null,
    val gen45: CalcGen45Participant? = null
)

data class StatBlock(
    val hp: Int = 0,
    val atk: Int = 0,
    val def: Int = 0,
    val spa: Int = 0,
    val spd: Int = 0,
    val spe: Int = 0
)

data class CalcMoveInput(
    val name: String,
    val isCrit: Boolean = false,
    val gen45: CalcGen45Move? = null
)

data class SideConditions(
    val isReflect: Boolean = false,
    val isLightScreen: Boolean = false
)

/**
 * Canonical `@smogon/calc` battle-format identifiers.
 *
 * The embedded engine compares `field.gameType` case-sensitively against
 * `'Singles'` / `'Doubles'` (its own `Field` default is `'Singles'`). Sending
 * the lowercase spelling selected the doubles damage path, which halved Gen III
 * spread moves such as Rock Slide in single battles (issue #29). Build requests
 * from these constants; the bundle boundary additionally normalises legacy
 * lowercase input and rejects unknown formats.
 */
object CalcGameTypes {
    const val SINGLES = "Singles"
    const val DOUBLES = "Doubles"
}

data class CalcFieldInput(
    val gameType: String = CalcGameTypes.SINGLES,
    val weather: String? = null,
    val terrain: String? = null,
    val defenderSide: SideConditions? = null,
    val gen45: CalcGen45Field? = null
)

data class CalcSpeciesOverride(
    val baseStats: StatBlock,
    val types: List<String>
)

data class CalcMoveOverride(
    val basePower: Int,
    val type: String,
    val category: String? = null
)

/**
 * Calculator-owned immutable representation of Heart & Soul 2.0.5 runtime challenge rules.
 *
 * Resolved and owned by [CalcRequestBoundary] strictly from an authoritative, exact-trusted
 * [com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot].
 *
 * Source defaults are NEVER used: unobserved or out-of-domain fields are represented as
 * unknown ([com.dualdex.pokemon.hns.HnsOptionStyle.UNAVAILABLE] or `null`).
 */
data class CalcHnsRuntimeRules(
    val optionStyle: com.dualdex.pokemon.hns.HnsOptionStyle = com.dualdex.pokemon.hns.HnsOptionStyle.UNAVAILABLE,
    val fairyTypesEnabled: Boolean? = null,
    val randomTypesEnabled: Boolean? = null,
    val randomTypeEffectivenessEnabled: Boolean? = null,
    // Remaining value-changing / behaviour-changing challenge settings (Gap C4a). Each is the
    // directly observed raw source value (multi-bit fields) or boolean meaning (1-bit fields), or
    // null when the field was unobserved / out of the pinned source's domain. Source defaults are
    // never substituted: null means "not known", and the policy decides whether it must block.
    /** `tx_Random_Abilities` (1-bit). Effect captured downstream by the observed effective ability. */
    val randomAbilitiesEnabled: Boolean? = null,
    /** `tx_Random_Moves` (1-bit). Active blocks: the current learned move is not authoritative. */
    val randomMovesEnabled: Boolean? = null,
    /** `tx_Challenges_NoEvs` (1-bit). Effect captured downstream by the observed EV values. */
    val noEvsEnabled: Boolean? = null,
    /** `tx_Challenges_BaseStatEqualizer` raw index into the 0/100/255/500 table. Nonzero blocks. */
    val baseStatEqualizerMode: Int? = null,
    /** `tx_Challenges_Mirror` (1-bit). Effect captured downstream by the observed party. */
    val mirrorEnabled: Boolean? = null,
    /** `tx_Challenges_Mirror_Thief` (1-bit). Effect captured downstream by the observed party. */
    val mirrorThiefEnabled: Boolean? = null,
    /** `tx_Challenges_TrainerScalingIVs` raw mode. Effect captured downstream by observed IVs. */
    val trainerScalingIvsMode: Int? = null,
    /** `tx_Challenges_TrainerScalingEVs` raw mode. Effect captured downstream by observed EVs. */
    val trainerScalingEvsMode: Int? = null,
    /** `tx_Challenges_MaxPartyIVs` raw mode. Effect captured downstream by observed IVs. */
    val maxPartyIvsMode: Int? = null,
    /** `tx_Mode_Sturdy` (1-bit). Only reachable through the Sturdy ability, which is blocked. */
    val sturdyEnabled: Boolean? = null,
    /** `tx_Challenges_LevelCap` raw mode. Effect captured downstream by the observed level. */
    val levelCapMode: Int? = null,
    /** `tx_Challenges_ExpMultiplier` raw mode. Effect captured downstream by the observed level. */
    val expMultiplierMode: Int? = null,
    /** `tx_Mode_Legendary_Abilities` (1-bit). Effect captured downstream by the observed ability. */
    val legendaryAbilitiesEnabled: Boolean? = null
)

/**
 * Authoritative live H&S battle state that can differ from the static request operands (Gap C4a R1).
 *
 * H&S mutates damage operands during battle: `SET_BATTLER_TYPE` rewrites current effective types
 * (Soak), Power Trick swaps the raw `gBattleMons` battle stat words, and `SetTypeBeforeUsingMove`
 * can force the current move's type to Electric (Ion Deluge / Electrify) without changing its
 * static effect ID. The static species/move request is therefore not the live truth.
 *
 * Bound by [CalcRequestBoundary] from the exact-trusted runtime observation. A null
 * [DamageCalculationRequest.hnsLiveBattleState] means the request does not claim to be an active
 * battle (manual hypothetical, or a live read of stored party data), so the live-battle-state gate
 * does not apply. When it is present, every mutable class must be authoritatively observed:
 *
 *  - [attackerTypes] / [defenderTypes]: the engine's current effective types for that participant,
 *    or null when unobserved. These are serialized as type overrides. A third non-empty type,
 *    an out-of-domain value, or typeless state cannot be represented by the two-type calculator
 *    and remains blocked.
 *  - [attackerBattleStatWordsObserved] / [defenderBattleStatWordsObserved]: true only when the
 *    runtime reader authoritatively observed the engine's current raw stat words.
 *  - [dynamicMoveTypeObserved]: true only when the boundary observed the field and volatile words
 *    needed to prove the current move type is unchanged.
 *  - [transientStateObserved]: true only when every transient damage-state operand reachable by
 *    the supported ordinary subset was authoritatively observed: the defender's Glaive Rush
 *    volatile, the attacker's Charge timer and the defender's Tar Shot volatile. A short tuple
 *    that does not carry the latter two leaves this false, and the policy fails closed.
 *  - [moveTargetCount]: the authoritative number of currently present targets
 *    (`GetMoveTargetCount(ctx)`), or null when unobserved. H&S halves a spread move only when this
 *    is exactly 2, so a Doubles spread move without an observed count fails closed rather than
 *    guessing from `field.gameType`. Computed at the boundary from the authoritative runtime
 *    observations (`gAbsentBattlerFlags` + the observed `gBattlersCount` from both battle-level
 *    observations + the move's static target class). Supported ordinary-hit Doubles requests
 *    carry this authority; missing, unread or unsupported target authority still fails closed.
 *  - [observedBattlersCount]: the battle-level topology (`gBattlersCount`) agreed by both
 *    observations, or null when unread/disagreeing. Production supports Singles and an
 *    authoritative ordinary-hit Doubles subset. Unsupported Doubles execution, targeting and
 *    partner states retain their specific refusals (see docs/HNS_DOUBLES_AUTHORITY.md).
 *  - [switchInEventsSettled]: true only when both runtime observations agree that H&S has reached
 *    `SWITCH_IN_EVENTS_COUNT`, cleared every active `BattlerState.switchIn` flag, and returned to
 *    the stable action-selection callback. The callback gate covers the earlier replacement window
 *    before `switchineffects` resets the event fields. Null or false prevents Group B entry-writer
 *    proofs from treating an intermediate action/script frame as done.
 */
data class CalcRawStats(
    val attack: Int,
    val defense: Int,
    val speed: Int,
    val spAttack: Int,
    val spDefense: Int
)

/** Internal species identity and raw, pre-stage stats supplied by a participant's source. */
data class CalcUnboundParticipant(
    val speciesId: Int,
    val stats: CalcRawStats,
    val maxHp: Int,
    val types: List<com.dualdex.pokemon.PokemonType>? = null,
    val partyMoveIds: List<Int>? = null,
    val partyHeldItemId: Int? = null,
    val partyStatus: Long? = null,
    /** Live `gBattleMons[b].moves[0..3]` observed in battle (distinct from party storage). */
    val liveMoveIds: List<Int>? = null
)

data class CalcBadgeBoosts(
    val atk: Boolean = false,
    val def: Boolean = false,
    val spe: Boolean = false,
    val spa: Boolean = false,
    val spd: Boolean = false
)

enum class HnsAnalyticTurnOrder { LAST_TO_MOVE, NOT_LAST_TO_MOVE, UNKNOWN }

data class CalcHnsLiveBattleState(
    val attackerTypes: List<String>? = null,
    val defenderTypes: List<String>? = null,
    val attackerBattleStatWordsObserved: Boolean = false,
    val defenderBattleStatWordsObserved: Boolean = false,
    val dynamicMoveTypeObserved: Boolean = false,
    val transientStateObserved: Boolean = false,
    val attackerRawStats: CalcRawStats? = null,
    val defenderRawStats: CalcRawStats? = null,
    val attackerStatStages: List<Int>? = null,
    val defenderStatStages: List<Int>? = null,
    val attackerBadgeBoosts: CalcBadgeBoosts? = null,
    val defenderBadgeBoosts: CalcBadgeBoosts? = null,
    /**
     * The authoritative number of currently present targets for the selected move
     * (`GetMoveTargetCount(ctx)`), or null when unobserved. Only H&S Doubles spread moves read
     * this: the Gen-III reduction applies when the count is exactly 2. The boundary binds it
     * from the exact-trusted runtime observations only; a caller-crafted value is stripped.
     * It is null in production today because the real boundary cannot observe the
     * four-battler Doubles battle shape (see §12.1 of the capability doc), and the policy
     * fails closed rather than guessing.
     */
    val moveTargetCount: Int? = null,
    // --- Gap C4e live operand authority ------------------------------------------------------
    /**
     * The battle-global `gFieldStatuses` word, unmasked, or null when it was not read. A non-null
     * value is an authoritative observation (0 is an observed clear field). Ion Deluge is the only
     * bit that can retype an ordinary move (Normal to Electric); every active bit is decided per
     * request by [HnsFieldContextPolicy].
     */
    val fieldStatuses: Int? = null,
    /** Shared source-backed result of IsBattlerTerrainAffected for the attacker. */
    val attackerTerrainApplicability: HnsTerrainApplicability? = null,
    /** Shared source-backed result of IsBattlerTerrainAffected for the defender. */
    val defenderTerrainApplicability: HnsTerrainApplicability? = null,
    /**
     * `gBattleMons[attacker].volatiles.electrified` (Electrify), or null when unread. Electrify
     * retypes any move to Electric, so it must be observed false for the ordinary subset.
     */
    val attackerElectrified: Boolean? = null,
    /**
     * `gBattleMons[defender].volatiles.glaiveRush`, or null when unread. Glaive Rush doubles the
     * damage of any incoming move regardless of type, so it must be observed false.
     */
    val defenderGlaiveRush: Boolean? = null,
    /**
     * `gBattleMons[attacker].volatiles.chargeTimer`, or null when unread. A non-zero value
     * doubles an Electric move's base-power accumulator at the pinned pre-terrain stage.
     * `0` is observed inactive. Move Charge and Wind Power/Electromorphosis share this field.
     */
    /** Observed pre-hit execution operand, never defaulted from a missing tuple. */
    val attackerHealBlock: Boolean? = null,
    val defenderSemiInvulnerableState: Int? = null,
    /** Observed `gBattleMons[defender].volatiles.minimize` (doubles damage of pinned minimizeDoubleDamage moves). */
    val defenderMinimize: Boolean? = null,
    /** Observed `gBattleMons[attacker].volatiles.autotomizeCount` (`0..255`), or null when unread. */
    val attackerAutotomizeCount: Int? = null,
    /** Observed `gBattleMons[defender].volatiles.autotomizeCount` (`0..255`), or null when unread. */
    val defenderAutotomizeCount: Int? = null,
    /** Raw observed attacker semi-state; charging/continuation must not be inferred as a strike. */
    val attackerSemiInvulnerableState: Int? = null,
    /** Exact multi-turn execution bit from the existing observed attacker volatile window. */
    val attackerMultipleTurns: Boolean? = null,
    val attackerChargeTimer: Int? = null,
    /**
     * `gBattleMons[defender].volatiles.tarShot`, or null when unread. Tar Shot doubles the
     * damage of a Fire move against the holder. The ordinary subset requires it observed false
     * and refuses a positive value.
     */
    val defenderTarShot: Boolean? = null,
    /**
     * `gBattleStruct->gimmick.activeGimmick[side][partySlot]` for the attacker, or null when
     * unread. 0 is `GIMMICK_NONE`; any other value is a live gimmick (Tera/Dynamax/Z/...).
     */
    val attackerGimmick: Int? = null,
    /** The defender's active gimmick, or null when unread. */
    val defenderGimmick: Int? = null,
    /**
     * The attacker's authoritative current HP and max HP (`gBattleMons[attacker].hp` / `.maxHP`),
     * or null when unread. Required to decide a pinch ability's 1/3-HP condition from live state,
     * never from a stale party snapshot.
     */
    val attackerHp: Int? = null,
    val attackerMaxHp: Int? = null,
    /** Boundary-owned defender HP and max HP from the active gBattleMons record. */
    val defenderHp: Int? = null,
    val defenderMaxHp: Int? = null,
    /** Boundary-owned current defender battle species/form ID; null means it was not observed. */
    val defenderSpeciesId: Int? = null,
    /** Boundary-owned current attacker battle species/form from its existing live observation. */
    val attackerSpeciesId: Int? = null,
    /**
     * The attacker's authoritative `status1` word, or null when unread. 0 is an observed
     * "no status". Positive values are usable only for the exact Guts, Toxic Boost, and Flare
     * Boost damage contexts that the request-local ability policy proves.
     */
    val attackerStatus1: Int? = null,
    /** Boundary-owned defender status1 word; 0 is observed status-free. */
    val defenderStatus1: Int? = null,
    /** Live `BattlePokemon.personality`; only the low byte is consumed by pinned gender logic. */
    val attackerPersonality: Int? = null,
    val defenderPersonality: Int? = null,
    val attackerGender: HnsBattlerGender = HnsBattlerGender.UNKNOWN,
    val defenderGender: HnsBattlerGender = HnsBattlerGender.UNKNOWN,
    val attackerSideStatuses: Int? = null,
    val defenderSlowStartTimer: Int? = null,
    /** Conservative Beak Blast/protection authority; null for legacy/unread packets. */
    val defenderChosenMove: Int? = null,
    val defenderProtectedMethod: Int? = null,
    /**
     * The four party-record moves of the observed defender, bound by slot and personality; null when
     * that identity cannot be shown. The battle moves themselves (`gBattleMons[].moves`) are unread,
     * so [HnsRepeatedStrikeAuthority] accepts these only where no engine path can have rewritten them.
     */
    val defenderRecordMoves: List<Int>? = null,
    val attackerRolloutState: HnsRolloutAuthority.Operands? = null,
    val attackerSlowStartTimer: Int? = null,
    val attackerFlashFireBoosted: Boolean? = null,
    val attackerTransformed: Boolean? = null,
    val defenderTransformed: Boolean? = null,
    /** `volatiles.embargo`, with an observed false kept distinct from an unread tuple. */
    val attackerEmbargo: Boolean? = null,
    val defenderEmbargo: Boolean? = null,
    /** Exact live `volatiles.metronomeItemCounter`; null when its generated tuple extension is absent. */
    val attackerMetronomeItemCounter: Int? = null,
    val defenderMetronomeItemCounter: Int? = null,
    /** Exact live `volatiles.transformedMonSpecies`, including SPECIES_NONE (0). */
    val attackerTransformedMonSpecies: Int? = null,
    val defenderTransformedMonSpecies: Int? = null,
    val attackerBoosterEnergyActivated: Boolean? = null,
    val defenderBoosterEnergyActivated: Boolean? = null,
    val attackerParadoxBoostedStat: Int? = null,
    val defenderParadoxBoostedStat: Int? = null,
    val attackerVesselOfRuin: Boolean? = null,
    val defenderVesselOfRuin: Boolean? = null,
    val attackerSwordOfRuin: Boolean? = null,
    val defenderSwordOfRuin: Boolean? = null,
    val attackerTabletsOfRuin: Boolean? = null,
    val defenderTabletsOfRuin: Boolean? = null,
    val attackerBeadsOfRuin: Boolean? = null,
    val defenderBeadsOfRuin: Boolean? = null,
    val defenderIsFirstTurn: Int? = null,
    val attackerSupremeOverlordCounter: Int? = null,
    val attackerNeutralizingGas: Boolean? = null,
    val defenderNeutralizingGas: Boolean? = null,
    val attackerSelectedGimmick: Int? = null,
    val defenderSelectedGimmick: Int? = null,
    /** `gBattleStruct->partyState[side][slot].ateBerry` for the attacker's authoritative slot; null when unread. */
    val attackerAteBerry: Boolean? = null,
    /** `gBattleMons[attacker].friendship`; null when unread. Return and Frustration read nothing else. */
    val attackerFriendship: Int? = null,
    /**
     * The attacker's IVs, from the parsed party record whose slot and personality match the observed
     * battler. The runtime tuple carries no IVs, so an assembled request can never supply these.
     */
    val attackerIvs: StatBlock? = null,
    /** The selected move's own `gBattleMons[attacker].pp` slot before this use; null when unread. */
    val attackerSelectedMovePp: Int? = null,
    /** `volatiles.stockpileCounter` (0..3) and `volatiles.furyCutterCounter` (0..5); null when unread. */
    val attackerStockpileCounter: Int? = null,
    val attackerFuryCutterCounter: Int? = null,
    /** `partyState[side][slot].timesGotHit` for the attacker's authoritative slot; null when unread. */
    val attackerTimesGotHit: Int? = null,
    /** `battlerState[attacker].stompingTantrumTimer`: 1 means its previous move failed last turn. */
    val attackerStompingTantrumTimer: Int? = null,
    /** `gSideTimers[attacker side].retaliateTimer`: 1 means an ally fainted last turn. */
    val attackerRetaliateTimer: Int? = null,
    /** Battle-global `gBattleStruct->echoedVoiceCounter` (0..4); null unless both battlers' reads agree. */
    val echoedVoiceCounter: Int? = null,
    /** The attacker's `volatiles.battlerWithSureHit` names this defender (Lock-On, Mind Reader); null when unread. */
    val attackerSureHitOnDefender: Boolean? = null,
    /** `battlerState[attacker].usedMicleBerry`: its next move is more accurate; null when unread. */
    val attackerUsedMicleBerry: Boolean? = null,
    val attackerAnalyticTurnOrder: HnsAnalyticTurnOrder = HnsAnalyticTurnOrder.UNKNOWN,
    // --- Gap C4e correction: live field conditions -------------------------------------------
    /**
     * The battle-global `gBattleWeather` flags word, or null when it was not read. The boundary
     * binds `field.weather` from this (0 = observed clear, Rain/Sun map to their names); the
     * policy refuses when it is unread, or when it carries a bit outside Rain/Sun. Caller-supplied
     * neutral weather can therefore never stand in for an unobserved live word.
     */
    val weatherObserved: Boolean = false,
    val weatherWord: Int = 0,
    /**
     * The defender's authoritative `gSideStatuses[side]` word, or null when it was not read. The
     * boundary binds `field.defenderSide` from this (Reflect / Light Screen bits); the policy
     * refuses when it is unread, or when it carries an unmodelled side-status bit.
     */
    val defenderScreensObserved: Boolean = false,
    val defenderSideStatuses: Int = 0,
    // --- Gap C4e correction (review round 4): persistent damage-path volatiles ----------------
    /**
     * The persistent `gBattleMons[attacker].volatiles` states the pinned ordinary-damage path
     * reads (Foresight / Miracle Eye immunity bypass, Ingrain / Smack Down grounding, Telekinesis
     * / Magnet Rise ungrounding, Gastro Acid ability suppression, Roost effective-type change),
     * or null when the window was not observed. A non-null value is authoritative; every field is
     * required neutral by the first production subset.
     */
    val attackerPersistentVolatiles: CalcHnsPersistentVolatiles? = null,
    /** The defender's persistent volatile window, or null when unobserved. */
    val defenderPersistentVolatiles: CalcHnsPersistentVolatiles? = null,
    // --- Gap C4e correction (review round 5): boundary-owned live battle format --------------
    /**
     * The authoritative live battle topology read from `gBattlersCount`: exactly `2` for a Singles
     * battle or `4` for a Doubles battle, or null when both battle-level observations did not read
     * the word or did not agree on it.
     *
     * H&S selects different arithmetic by format: `GetScreensModifier` multiplies Reflect / Light
     * Screen by `UQ_4_12(0.667)` in Doubles and `UQ_4_12(0.5)` in Singles, the spread reduction
     * depends on the observed target count, and the partner-dependent branches are Doubles-only.
     * The request's `field.gameType` is caller/UI-supplied, so it cannot be the authority: the
     * boundary binds this value from the exact-trusted runtime observations only, strips any
     * caller-crafted value, and the policy refuses a live request that cannot be established as
     * the observed Singles topology (see
     * [CalcLimitation.HNS_LIVE_BATTLE_FORMAT_NOT_MODELLED]).
     */
    val observedBattlersCount: Int? = null,
    /** Boundary-owned proof that the global switch-in/event driver has settled, or null if unread. */
    val switchInEventsSettled: Boolean? = null,
    val doubles: CalcHnsDoublesOperands? = null,
    val doublesFailure: CalcLimitation? = null
)

/**
 * The raw live field-condition words an H&S verdict was decided from, kept so a refusal can say
 * exactly what was read. [fieldState] preserves the unmasked `gFieldStatuses` word (null when it
 * was not authoritatively read); [weatherWord] is `gBattleWeather` and [defenderSideStatuses] the
 * defender's `gSideStatuses` word, each null when unread. They are separate classes: a terrain, a
 * weather and a screen are never reported as the same condition.
 */
data class CalcHnsFieldDiagnostics(
    val fieldState: com.dualdex.pokemon.hns.HnsFieldState?,
    val weatherWord: Int?,
    val defenderSideStatuses: Int?,
    val attackerElectrified: Boolean?
)

/**
 * The persistent volatile states, read from one battler's `gBattleMons[].volatiles` window,
 * that the pinned H&S ordinary-damage path can read without a move-flag trigger (review round 4).
 *
 * [observed] is true only when the generated volatile window was actually decoded. Every field is
 * then authoritative, so an observed `false` is a proven neutral, distinct from an unread window.
 */
data class CalcHnsPersistentVolatiles(
    val observed: Boolean = false,
    /** `volatiles.foresight`: Normal/Fighting bypasses this battler's Ghost immunity. */
    val foresight: Boolean = false,
    /** `volatiles.miracleEye`: Psychic bypasses this battler's Dark immunity. */
    val miracleEye: Boolean = false,
    /** `volatiles.root` (Ingrain): the engine treats this battler as grounded. */
    val root: Boolean = false,
    /** `volatiles.smackDown`: the engine treats this battler as grounded. */
    val smackDown: Boolean = false,
    /** `volatiles.telekinesis`: the engine treats this battler as ungrounded. */
    val telekinesis: Boolean = false,
    /** `volatiles.magnetRise`: the engine treats this battler as ungrounded. */
    val magnetRise: Boolean = false,
    /** `volatiles.gastroAcid`: `GetBattlerAbility()` returns `ABILITY_NONE` while set. */
    val gastroAcid: Boolean = false,
    /** `volatiles.roostActive`: `GetBattlerTypes()` drops this battler's Flying type. */
    val roostActive: Boolean = false,
    /** `volatiles.substitute`: `DoesSubstituteBlockMove` redirects the computed damage. */
    val substitute: Boolean = false,
    /** `volatiles.endured`: `GetAdjustedDamage` caps incoming damage at HP-1. */
    val endured: Boolean = false
) {
    /** True when any persistent volatile the ordinary subset requires neutral is active. */
    val anyActive: Boolean
        get() = foresight || miracleEye || root || smackDown ||
            telekinesis || magnetRise || gastroAcid || roostActive ||
            substitute || endured
}

/**
 * Observed battle operands for a Gen III request. The defender's are null for a what-if, whose foe
 * spread is hypothetical: the engine then derives them from its own Gen III species table.
 */
data class CalcVanillaLiveBattleState(
    val attackerRawStats: CalcRawStats,
    val attackerMaxHp: Int,
    val attackerTypes: List<String>,
    val defenderRawStats: CalcRawStats?,
    val defenderMaxHp: Int?,
    val defenderTypes: List<String>?
)

data class DamageCalculationRequest(
    val gen: Int = 3,
    val typeSystem: String? = null,
    val attacker: CalcPokemonInput,
    val defender: CalcPokemonInput,
    val move: CalcMoveInput,
    val field: CalcFieldInput = CalcFieldInput(),
    /**
     * Limitations discovered while the request was prepared from participant state, before any
     * support decision was made. Carried on the request so the production preparation path and the
     * capability policy cannot disagree about what the inputs actually cover.
     *
     * Defaults to empty for callers that assert complete values.
     */
    val preparationLimitations: List<CalcLimitation> = emptyList(),
    val attackerOverride: CalcSpeciesOverride? = null,
    val defenderOverride: CalcSpeciesOverride? = null,
    val moveOverride: CalcMoveOverride? = null,
    val hnsRuntimeRules: CalcHnsRuntimeRules? = null,
    /**
     * Authoritative live battle state for an active exact-H&S battle, or null when the request is
     * not an active battle (Gap C4a R1). Boundary-owned: [CalcRequestBoundary] overwrites any
     * caller-supplied value from the exact-trusted runtime observation.
     */
    val hnsLiveBattleState: CalcHnsLiveBattleState? = null,
    val vanillaLiveBattleState: CalcVanillaLiveBattleState? = null,
    val unboundOperands: CalcUnboundOperands? = null,
    val expansionTierBOperands: CalcExpansionTierBOperands? = null,
    val gen12Operands: CalcGen12Operands? = null,
    val gen45Operands: CalcGen45Operands? = null
)

/**
 * True when any part of this request was, or claims to have been, read from the running game.
 *
 * [CalcPokemonInput.origin] alone is not proof of manual entry: it defaults to
 * [CalcInputOrigin.MANUAL], so a participant can keep a reader's party slot, numeric IDs, item
 * provenance or unknown-field record while calling itself manual. A typed-in participant has none
 * of these. A preparation limitation that only a live read can produce
 * ([CalcLimitation.describesLiveRead]) counts too, as does a [challengeSettings] snapshot supplied
 * beside the request that was read from the game, even if its contents were invalid. Check this
 * before anything strips or normalizes the request.
 */
fun DamageCalculationRequest.carriesLiveEvidence(
    challengeSettings: HnsChallengeSettingsSnapshot? = null
): Boolean =
    attacker.carriesLiveEvidence() || defender.carriesLiveEvidence() ||
        hnsRuntimeRules != null || hnsLiveBattleState != null || vanillaLiveBattleState != null ||
        gen12Operands?.let { it.attacker.carriesLiveEvidence() || it.defender.carriesLiveEvidence() } == true ||
        gen45Operands?.let { it.attacker.input.carriesLiveEvidence() || it.defender.input.carriesLiveEvidence() } == true ||
        preparationLimitations.any { it.describesLiveRead } ||
        (challengeSettings != null && challengeSettings.status != HnsChallengeSettingsStatus.UNAVAILABLE)

private fun CalcPokemonInput.carriesLiveEvidence(): Boolean =
    origin != CalcInputOrigin.MANUAL || partySlot != null || abilityId != null || itemId != null ||
        itemProvenance != CalcItemProvenance.MANUAL || itemOutOfDomain ||
        unknownFields.isNotEmpty() || unbound != null ||
        gen12?.finalStats != null || gen12?.badges != null || gen12?.blockers?.any { it.describesLiveRead } == true ||
        gen45?.isBattler == true || gen45?.blockers?.any { it.describesLiveRead } == true

private fun CalcGen12Side.carriesLiveEvidence(): Boolean = finalStats != null || badges != null

data class DamageCalculationResponse(
    val success: Boolean,
    /** Product scope derived from the trusted move identity, never from response JSON. */
    val damageScope: String? = null,
    /** Present only for authorized repeats; legacy endpoints then mean executable total HP loss. */
    val repeatedStrike: RepeatedStrikeResult? = null,
    val minDamage: Int = 0,
    val maxDamage: Int = 0,
    /** Every damage roll the engine listed; only its two endpoints when it gave no flat roll list. */
    val range: List<Int> = emptyList(),
    /**
     * Every equally likely damage value with its multiplicity: 16 rolls normally, one for fixed
     * damage, 39 in Gen 1-2. Empty when the engine reports no single-hit distribution (multi-hit).
     */
    val damageRolls: List<Int> = emptyList(),
    /** The engine omitted its rolls, so [damageRolls] holds only the [range] endpoints. */
    val rollsAreEndpointsOnly: Boolean = false,
    val desc: String = "",
    val moveName: String = "",
    val moveCategory: String = "",
    val moveType: String = "",
    val movePower: Int = 0,
    val attackerName: String = "",
    val defenderName: String = "",
    /** 0 when the engine reported none, because the maximum it needed was not observed. */
    val defenderMaxHP: Int = 0,
    val koChanceText: String = "",
    val effectiveness: Double? = null,
    /** Pinned H&S source records that caused a zero hit, kept for audit and regression checks. */
    val immunityCauses: List<CalcImmunityCause> = emptyList(),
    /** Echo of operands read by the H&S calculation path, used to verify caveat neutralization. */
    val engineEcho: CalcEngineOperandEcho? = null,
    /** Gen 4/5 only: a critical hit was applied, which can differ from the one asked for. */
    val isCrit: Boolean = false,
    /**
     * Gen 4/5 only: the 16 rolls of each hit. With several hits, [range] adds them at equal roll index:
     * its ends are exact, but the hits roll independently, so it does not list every possible total.
     */
    val hitRolls: List<List<Int>> = emptyList(),
    val error: String? = null
) {
    /** [damageRolls] when they are a real distribution; endpoints must never be weighted as one. */
    val exactRolls: List<Int> get() = if (rollsAreEndpointsOnly) emptyList() else damageRolls

    /**
     * True when the engine described each hit of a multi-hit move separately. [minDamage] and [maxDamage]
     * are then not the move's damage, and [range] sums a hit count the engine assumed: show neither.
     */
    val isPerHitOnly: Boolean
        get() = range.isNotEmpty() && (range.first() != minDamage || range.last() != maxDamage)
}

data class RepeatedStrikeTotal(
    val nominalCount: Int,
    val minHpLoss: Int,
    val maxHpLoss: Int,
    val minExecutedHits: Int,
    val maxExecutedHits: Int
)

data class RepeatedStrikeResult(
    val nominalCounts: List<Int>,
    val firstStrikeRolls: List<Int>,
    val totals: List<RepeatedStrikeTotal>,
    val assumptions: List<String>,
    val totalUnavailableReasons: List<CalcLimitation> = emptyList(),
    /** Rolls of strikes 2, 3, ... when each has its own power (Triple Kick, Triple Axel); otherwise empty. */
    val laterStrikeRolls: List<List<Int>> = emptyList()
) {
    val presentation: String get() {
        val first = "First strike: ${firstStrikeRolls.first()}–${firstStrikeRolls.last()} HP" +
            laterStrikeRolls.mapIndexed { index, rolls -> "\nStrike ${index + 2}: ${rolls.first()}–${rolls.last()} HP" }
                .joinToString("")
        if (nominalCounts == listOf(2) && totals.size == 1) {
            val total = totals.single()
            val hits = if (total.minExecutedHits == total.maxExecutedHits) "${total.maxExecutedHits} executed hits"
                else "${total.minExecutedHits}–${total.maxExecutedHits} executed hits"
            return "$first\nTotal HP loss: ${total.minHpLoss}–${total.maxHpLoss}\nNominal hits: 2 · $hits"
        }
        val branches = totals.joinToString("\n") { total ->
            val hits = if (total.minExecutedHits == total.maxExecutedHits) " · ${total.maxExecutedHits} executed hits"
                else " · ${total.minExecutedHits}–${total.maxExecutedHits} executed hits"
            "${total.nominalCount} hits: ${total.minHpLoss}–${total.maxHpLoss} HP$hits"
        }
        val aggregate = "Across possible hit counts: ${totals.minOf { it.minHpLoss }}–${totals.maxOf { it.maxHpLoss }} HP"
        val countLabel = if (nominalCounts.size == 1) nominalCounts.single().toString()
            else "${nominalCounts.first()}–${nominalCounts.last()}"
        return "$first\n$branches\n$aggregate\nNominal hits: $countLabel"
    }
}

data class CalcImmunityCause(
    val kind: String,
    val source: String,
    val name: String
)

data class CalcEngineOperandEcho(
    val attackerAbility: String?,
    val defenderAbility: String?,
    val attackerItem: String?,
    val defenderItem: String?,
    val hasCompleteContract: Boolean
)
