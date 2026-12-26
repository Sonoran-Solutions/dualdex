package com.dualdex.pokemon.hns

import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ProfileOverlayDataPack
import com.dualdex.pokemon.PokemonType

/**
 * Live combat state of one authoritative active H&S 2.0.5 battler (issue #9).
 *
 * This is MEMORY-READ / OBSERVABILITY state only: it reports what the running
 * battle engine currently holds in `gBattleMons[battler]`, and nothing else.
 *
 * The three ability claims are deliberately distinct and must never be collapsed:
 *   1. the party's stored `abilityNum` (slot/index information);
 *   2. the pinned build's DECLARED ability for a species/slot
 *      ([com.dualdex.pokemon.DeclaredAbility], static content);
 *   3. [HnsBattlerRuntimeState.abilityId] — the effective ability identity the
 *      battle engine is CURRENTLY using for the battler.
 * Only claim 3 is established here. A catalogue identity (claim 2) is attached
 * to an observation purely to NAME the observed ID; it is never the source of
 * the observation and never evidence that the damage calculator models the
 * ability.
 *
 * The held item is governed by the same rule: [HnsBattlerRuntimeState.itemId] is the
 * engine's CURRENT item word (`gBattleMons[battler].item`), which the engine rewrites
 * on consume/knock-off/swap/steal/fling. It is NOT the party structure's stored item,
 * and the generated item catalogue is used only to NAME the observed ID.
 */
enum class HnsBattlerRuntimeStatus {
    /** No observation exists for this frame: no state is retained and no default is substituted. */
    UNAVAILABLE,
    /** The battle is active but more than one opponent battler is present; nothing is named. */
    AMBIGUOUS,
    /** Every field was decoded from live `gBattleMons` state and is inside the pinned domains. */
    OBSERVED,
    /** The bytes were read, but at least one value is outside the pinned source's domain. */
    OBSERVED_INVALID;

    val isObservation: Boolean
        get() = this == OBSERVED || this == OBSERVED_INVALID

    companion object {
        fun fromNativeCode(code: Int): HnsBattlerRuntimeStatus = when (code) {
            1 -> AMBIGUOUS
            2 -> OBSERVED
            3 -> OBSERVED_INVALID
            else -> UNAVAILABLE
        }
    }
}

/**
 * One observed current type slot of the active battler.
 *
 * The raw value is authoritative and verbatim: the empty-slot sentinel
 * (`TYPE_NONE` = 0) stays 0 — never "Normal" — and a value outside the pinned
 * `enum Type` domain is reported raw with [outOfDomain], never coerced.
 */
data class HnsBattlerTypeObservation(
    val observed: Boolean = false,
    val raw: Int = 0,
    val outOfDomain: Boolean = false
) {
    /**
     * The canonical H&S type name for the observed ID, or null when the slot is
     * the empty sentinel ([HnsBattlerRuntimeStateIds.TYPE_NONE]), the value is
     * out of domain, or the slot was not observed.
     */
    val name: String?
        get() = if (!observed || outOfDomain) null else hnsRuntimeTypeName(raw)

    /** True only for a legitimate observed empty-slot sentinel. */
    val isTypeNoneSentinel: Boolean
        get() = observed && !outOfDomain && raw == HnsBattlerRuntimeStateIds.TYPE_NONE
}

/**
 * Normalize the three live H&S type slots for calculator and Battle presentation consumers.
 *
 * H&S normally leaves `TYPE_MYSTERY` in slot 2 when a battler has no added third type. That one
 * exact shape is treated as an unused slot. `TYPE_MYSTERY` in either primary slot remains a real
 * battle type (for example during a typeless battle effect), and a non-Mystery third type remains
 * in the result so a two-type consumer can refuse it rather than silently truncate it. Empty
 * `TYPE_NONE` slots retain their existing sentinel behavior and are omitted. Incomplete or
 * out-of-domain observations return null instead of producing a partial list.
 */
fun normalizeHnsBattlerTypes(slots: List<HnsBattlerTypeObservation>): List<String>? {
    val names = mutableListOf<String>()
    slots.forEachIndexed { index, slot ->
        if (!slot.observed || slot.outOfDomain) return null
        if (slot.isTypeNoneSentinel) return@forEachIndexed
        if (index == 2 && slot.raw == HnsBattlerRuntimeStateIds.TYPE_MYSTERY) return@forEachIndexed
        names += slot.name ?: return null
    }
    return names.takeIf { it.isNotEmpty() }
}

/** Which authoritative active battler a live observation is requested for (matches the native enum). */
object HnsBattlerRole {
    const val PLAYER = 0
    const val OPPONENT = 1
}

/** The pinned H&S 2.0.5 battle-struct type IDs (pinned enum `Type`, packed ABI). */
object HnsBattlerRuntimeStateIds {
    /** Empty-slot sentinel: a monotype's second/third slot. Never a real type. */
    const val TYPE_NONE = 0
    /** Pinned `ABILITY_NONE`: the engine's effective "no ability" identity. */
    const val ABILITY_NONE = 0
    /** Battle-only "typeless" value (Roost removal et al.). Real but not a species typing. */
    const val TYPE_MYSTERY = 10
    /** Highest ID the pinned `enum Type` assigns (NUMBER_OF_MON_TYPES - 1). */
    const val TYPE_ID_MAX = 20
    /** Highest ID the pinned `enum Ability` assigns (ABILITIES_COUNT - 1). */
    const val ABILITY_ID_MAX = 310
    /**
     * Highest ID the pinned `enum Item` assigns (ITEMS_COUNT - 1). Sourced from the
     * exact generated H&S item catalogue so the game-state domain and the item
     * catalogue can never drift apart silently.
     */
    val ITEM_ID_MAX: Int get() = Hns205ItemCatalogue.ITEM_ID_MAX

    /**
     * Pinned `gBattleWeather` flags (`enum BattleWeather` bits). The modelled ordinary-damage
     * subset covers clear weather and **ordinary** Rain / Sun only; the primal variants
     * (`Primordial Sea` / `Desolate Land`) are part of the aggregate `B_WEATHER_RAIN` /
     * `B_WEATHER_SUN` masks but must never be collapsed onto the ordinary names, and every
     * other bit (Sandstorm/Hail/Snow/Fog/Strong Winds) is observed but refused by the policy
     * rather than silently treated as clear.
     */
    const val B_WEATHER_RAIN_NORMAL = 1 shl 0 // B_WEATHER_RAIN_NORMAL
    const val B_WEATHER_SUN_NORMAL = 1 shl 3  // B_WEATHER_SUN_NORMAL
    /** Aggregate pinned mask: includes the primal and downpour rain bits (0x7). */
    const val B_WEATHER_RAIN = 0x7 // (1<<0)|(1<<1)|(1<<2)
    /** Aggregate pinned mask: includes the primal sun bit (0x18). */
    const val B_WEATHER_SUN = 0x18 // (1<<3)|(1<<4)
    /** Only ordinary Rain and ordinary Sun are modelled; the primal bits are refused. */
    const val B_WEATHER_MODELLED = B_WEATHER_RAIN_NORMAL or B_WEATHER_SUN_NORMAL

    /** Pinned `gSideStatuses` bits. Only Reflect and Light Screen are modelled for the subset. */
    const val SIDE_STATUS_REFLECT = 1 shl 0
    const val SIDE_STATUS_LIGHTSCREEN = 1 shl 1
    const val SIDE_STATUS_MODELLED = SIDE_STATUS_REFLECT or SIDE_STATUS_LIGHTSCREEN

    /**
     * Pinned `STATUS_FIELD_ION_DELUGE` bit, generated from `include/constants/battle.h`
     * ([HnsFieldStatusData]). It forces a Normal move to Electric. Every other bit is decided per
     * request by `HnsFieldContextPolicy`; see [HnsFieldState].
     */
    const val STATUS_FIELD_ION_DELUGE = HnsFieldStatusData.STATUS_FIELD_ION_DELUGE

    /**
     * Pinned scripts write Charge timer values 1 or 2 and turn logic decrements them; the
     * production semantic domain is `0..2`. The compiled native reader's bitfield width is
     * a separate layout fact and does not authorize synthetic timer values.
     */
    const val VOLATILE_CHARGE_TIMER_MAX = 2
}

/**
 * The canonical H&S type name for a pinned runtime type ID, or null for the
 * empty-slot sentinel.
 *
 * Names for IDs 1-9 and 11-19 reuse the repository's canonical [PokemonType]
 * display names; 10 is the pinned TYPE_MYSTERY (typeless) battle value and 20
 * is Stellar. This is NOT the vanilla Gen III GBA type-id ordering
 * ([com.dualdex.pokemon.PokemonType.fromGbaId], which starts NORMAL at 0x00)
 * and must never be applied to vanilla battle bytes.
 */
fun hnsRuntimeTypeName(id: Int): String? = when (id) {
    HnsBattlerRuntimeStateIds.TYPE_NONE -> null // sentinel: explicitly not "Normal"
    1 -> PokemonType.NORMAL.displayName
    2 -> PokemonType.FIGHTING.displayName
    3 -> PokemonType.FLYING.displayName
    4 -> PokemonType.POISON.displayName
    5 -> PokemonType.GROUND.displayName
    6 -> PokemonType.ROCK.displayName
    7 -> PokemonType.BUG.displayName
    8 -> PokemonType.GHOST.displayName
    9 -> PokemonType.STEEL.displayName
    HnsBattlerRuntimeStateIds.TYPE_MYSTERY -> "Mystery" // battle-only typeless value, named verbatim
    11 -> PokemonType.FIRE.displayName
    12 -> PokemonType.WATER.displayName
    13 -> PokemonType.GRASS.displayName
    14 -> PokemonType.ELECTRIC.displayName
    15 -> PokemonType.PSYCHIC.displayName
    16 -> PokemonType.ICE.displayName
    17 -> PokemonType.DRAGON.displayName
    18 -> PokemonType.DARK.displayName
    19 -> PokemonType.FAIRY.displayName
    20 -> PokemonType.STELLAR.displayName
    else -> null // outside the pinned domain: unknown, never mapped to a valid type
}

/**
 * The effective ability and current types of one authoritative active battler,
 * read directly from the running H&S 2.0.5 battle engine.
 *
 * Exact trust and the authoritative lifecycle/battler mapping are required
 * upstream of this model: the reader publishes only from an authoritatively
 * ACTIVE battle whose battler is resolved through the same machinery as the
 * HP/stat-stage surfaces. Every failure is [HnsBattlerRuntimeStatus.UNAVAILABLE]
 * or [HnsBattlerRuntimeStatus.AMBIGUOUS] with no field carrying a value: no
 * stale ability, no previous battler, no slot-0 default, no single-enemy guess
 * in doubles, and no state retained across battle teardown or a ROM/profile
 * switch.
 *
 * @param abilityId the engine's current effective ability identity for the
 *   battler (raw numeric runtime fact). NOT the party's `abilityNum`, NOT a
 *   declared species-slot ability, and NOT calculator capability.
 * @param abilityOutOfDomain true when the ID is outside the pinned
 *   `enum Ability` domain; the raw value is still preserved.
 * @param itemId the engine's CURRENT held-item identity for the battler
 *   (`gBattleMons[battler].item`). NOT the party structure's stored item:
 *   the battle engine rewrites this word when an item is consumed, knocked off,
 *   swapped, stolen or flung. `ITEM_NONE` (0) is an authoritative "no item".
 * @param itemOutOfDomain true when the ID is outside the pinned `enum Item`
 *   domain; the raw value is still preserved.
 */
data class HnsBattlerRuntimeState(
    val status: HnsBattlerRuntimeStatus = HnsBattlerRuntimeStatus.UNAVAILABLE,
    val battlerIndex: Int? = null,
    val partySlot: Int? = null,
    /** Current battle species/form, or null when the live species word was not read. */
    val speciesId: Int? = null,
    val abilityId: Int? = null,
    val abilityOutOfDomain: Boolean = false,
    val types: List<HnsBattlerTypeObservation> = emptyList(),
    val itemId: Int? = null,
    val itemOutOfDomain: Boolean = false,
    val statsObserved: Boolean = false,
    val rawAttack: Int? = null,
    val rawDefense: Int? = null,
    val rawSpeed: Int? = null,
    val rawSpAttack: Int? = null,
    val rawSpDefense: Int? = null,
    val stagesObserved: Boolean = false,
    val statStages: List<Int> = emptyList(),
    val badgesObserved: Boolean = false,
    val badgeBoostAtk: Boolean = false,
    val badgeBoostDef: Boolean = false,
    val badgeBoostSpe: Boolean = false,
    val badgeBoostSpa: Boolean = false,
    val badgeBoostSpd: Boolean = false,
    val rawBadgesByte: Int? = null,
    /** `gAbsentBattlerFlags`: which battlers are currently absent (fainted/forced-out). 0 when not readable. */
    val absentBattlerFlags: Int = 0,
    /** true when absentBattlerFlags was actually read from live memory;
     *  distinguish 'the read produced 0' from 'the read never happened' or 'unreadable'. */
    val absentFlagsReadable: Boolean = false,
    /** `gBattlersCount`: battle-level topological count (2 for Singles, 4 for Doubles).
     *  0 when not readable. Battle-level state: both the player-side and enemy-side
     *  observations of the same active battle must carry the same value. */
    val battlersCount: Int = 0,
    /** true when battlersCount was actually read from live memory; distinguish
     *  'the read produced 0' from 'the read never happened' or 'unreadable'. */
    val battlersCountReadable: Boolean = false,
    // --- Gap C4e live damage operands -------------------------------------------------------
    /** true when the current HP / max HP pair was decoded from live `gBattleMons`. */
    val hpObserved: Boolean = false,
    /** Engine's current HP (`gBattleMons[battler].hp`). Only meaningful when [hpObserved]. */
    val hp: Int = 0,
    /** Engine's current max HP (`gBattleMons[battler].maxHP`). Only meaningful when [hpObserved]. */
    val maxHp: Int = 0,
    /** true when the current status word was decoded from live `gBattleMons`. */
    val statusObserved: Boolean = false,
    /** Engine's current status word; 0 is an observed 'no status'. */
    val status1: Int = 0,
    /** Current battle `gBattleMons[].personality`; only meaningful when observed. */
    val personalityObserved: Boolean = false,
    val personality: Int = 0,
    /** true when the damage-relevant volatile bits were decoded from live memory. */
    val volatilesObserved: Boolean = false,
    /** VOLATILE_ELECTRIFIED: Electrify forces the current move to Electric (any type). */
    val volatileElectrified: Boolean = false,
    /** VOLATILE_GLAIVE_RUSH: the defender takes double damage from any incoming move. */
    val volatileGlaiveRush: Boolean = false,
    /** VOLATILE_MINIMIZE (doubles damage of pinned minimizeDoubleDamage moves). */
    val volatileMinimize: Boolean = false,
    /** True when `Volatiles.autotomizeCount` was read from the authoritative volatile window. */
    val autotomizeCountObserved: Boolean = false,
    /** Raw `Volatiles.autotomizeCount` (`0..255`, each use reduces weight by 1000 hg before abilities/items). */
    val volatileAutotomizeCount: Int = 0,
    /** `enum SemiInvulnerableState` (recorded; only relevant to move-flagged effects). */
    val volatileSemiInvulnerable: Int = 0,
    /**
     * true when the extended volatile window (`chargeTimer`, `tarShot`) was decoded. Only a
     * tuple at least [C4E_TRANSIENT_TUPLE_LEN] ints long can carry it; a shorter tuple leaves
     * both values unobserved rather than defaulting them to neutral. Always false unless
     * [volatilesObserved] is also true (they are decoded from the same read window).
     */
    val transientVolatilesObserved: Boolean = false,
    /**
     * `volatiles.chargeTimer` raw value. Charge doubles an Electric move while it is non-zero.
     * Only source-written values `0..2` are accepted by the request boundary; this field
     * preserves the native payload so an out-of-domain value can fail closed there.
     */
    val volatileChargeTimer: Int = 0,
    /**
     * `volatiles.tarShot`: the defender takes double damage from Fire moves. Only meaningful
     * when [transientVolatilesObserved].
     */
    val volatileTarShot: Boolean = false,
    /**
     * true when the persistent volatile window (the review-round-4 states below) was decoded.
     * Only a tuple at least [C4E_PERSISTENT_TUPLE_LEN] ints long can carry it; a shorter tuple
     * leaves every persistent volatile unobserved rather than defaulting it to neutral. Always
     * false unless [volatilesObserved] is also true (they are decoded from the same read window).
     */
    val persistentVolatilesObserved: Boolean = false,
    /**
     * `volatiles.foresight`: a Normal/Fighting move bypasses this battler's Ghost immunity.
     * Only meaningful when [persistentVolatilesObserved].
     */
    val volatileForesight: Boolean = false,
    /**
     * `volatiles.miracleEye`: a Psychic move bypasses this battler's Dark immunity.
     * Only meaningful when [persistentVolatilesObserved].
     */
    val volatileMiracleEye: Boolean = false,
    /**
     * `volatiles.root` (Ingrain): the engine treats this battler as grounded.
     * Only meaningful when [persistentVolatilesObserved].
     */
    val volatileRoot: Boolean = false,
    /**
     * `volatiles.smackDown`: the engine treats this battler as grounded.
     * Only meaningful when [persistentVolatilesObserved].
     */
    val volatileSmackDown: Boolean = false,
    /**
     * `volatiles.telekinesis`: the engine treats this battler as ungrounded.
     * Only meaningful when [persistentVolatilesObserved].
     */
    val volatileTelekinesis: Boolean = false,
    /**
     * `volatiles.magnetRise`: the engine treats this battler as ungrounded.
     * Only meaningful when [persistentVolatilesObserved].
     */
    val volatileMagnetRise: Boolean = false,
    /**
     * `volatiles.gastroAcid`: `GetBattlerAbility()` returns `ABILITY_NONE` while set, so the
     * engine's effective ability differs from the raw `gBattleMons[].ability` identity.
     * Only meaningful when [persistentVolatilesObserved].
     */
    val volatileGastroAcid: Boolean = false,
    /**
     * `volatiles.roostActive`: `GetBattlerTypes()` removes this battler's Flying type for the
     * turn, so the engine's effective types differ from the raw `gBattleMons[].types` bytes.
     * Only meaningful when [persistentVolatilesObserved].
     */
    val volatileRoostActive: Boolean = false,
    /**
     * `volatiles.substitute`: a substitute is present, so the pinned `DoesSubstituteBlockMove`
     * redirects the computed damage away from this battler. Only meaningful when
     * [persistentVolatilesObserved].
     */
    val volatileSubstitute: Boolean = false,
    /**
     * `volatiles.endured`: the pinned `GetAdjustedDamage` caps incoming damage at HP-1 for this
     * battler. Only meaningful when [persistentVolatilesObserved].
     */
    val volatileEndured: Boolean = false,
    /** Additive v1 chosen-move/protection packet; unread is distinct from observed zero. */
    val contactReactionStateObserved: Boolean = false,
    val chosenMove: Int? = null,
    val protectedMethod: Int? = null,
    /** Additive v1 Rollout packet; null retains unread/malformed raw operands. */
    val rolloutTimer: Int? = null,
    val rechargeTimer: Int? = null,
    val defenseCurl: Boolean? = null,
    val multipleTurns: Boolean? = null,
    val lockedMove: Int? = null,
    /** The extended Group D volatile payload, decoded from the generated 42-byte window. */
    val groupDVolatilesObserved: Boolean = false,
    val volatileSlowStartTimer: Int = 0,
    val volatileFlashFireBoosted: Boolean = false,
    /**
     * `volatiles.transformed`, decoded from its own word whenever the volatile window was read: an invalid
     * sibling must not hide an observed Transform. A calculator operand only with [groupDVolatilesObserved].
     */
    val volatileTransformed: Boolean = false,
    val volatileBoosterEnergyActivated: Boolean = false,
    val volatileParadoxBoostedStat: Int = 0,
    val volatileVesselOfRuin: Boolean = false,
    val volatileSwordOfRuin: Boolean = false,
    val volatileTabletsOfRuin: Boolean = false,
    val volatileBeadsOfRuin: Boolean = false,
    /** true when `gBattleStruct->gimmick.activeGimmick[side][slot]` was decoded. */
    val gimmickObserved: Boolean = false,
    /** `enum Gimmick` active for this battler's party slot; 0 = GIMMICK_NONE. */
    val activeGimmick: Int = 0,
    /** true when the battle-global `gFieldStatuses` word was actually read. */
    val fieldStatusesReadable: Boolean = false,
    /** Battle-global status word (Ion Deluge is one bit). Only meaningful when readable. */
    val fieldStatuses: Int = 0,
    // --- Gap C4e correction: live field conditions -----------------------------------------
    /**
     * true when the battle-global `gBattleWeather` flags word was actually read. A readable word
     * of 0 is an observed clear weather, distinct from "never read".
     */
    val weatherReadable: Boolean = false,
    /** Engine's current weather flags word. Only meaningful when [weatherReadable]. */
    val battleWeather: Int = 0,
    /**
     * true when this battler's own `gSideStatuses[side]` word was actually read. The boundary
     * uses the defender observation's word for Reflect / Light Screen.
     */
    val sideStatusesReadable: Boolean = false,
    /** Engine's current status word for the observed battler's side. Only meaningful when readable. */
    val sideStatuses: Int = 0,
    /** true when the global switch-in event counter and every active battler flag were read. */
    val switchInPhaseObserved: Boolean = false,
    /** The event driver reached SWITCH_IN_EVENTS_COUNT and all active battler switchIn flags cleared. */
    val switchInEventsSettled: Boolean = false,
    /** Raw `BattlerState.isFirstTurn` two-bit domain; source tests exactly `== 2`. */
    val firstTurnObserved: Boolean = false,
    val isFirstTurn: Int = 0,
    /** Stored `BattleStruct.supremeOverlordCounter[battler]`, never derived from the party. */
    val supremeOverlordCounterObserved: Boolean = false,
    val supremeOverlordCounter: Int = 0,
    /** Exact `playerSelect ? usableGimmick[battler] : GIMMICK_NONE` value. */
    val selectedGimmickObserved: Boolean = false,
    val selectedGimmick: Int = 0,
    /**
     * Belch authority: `gBattleStruct->partyState[side][partySlot].ateBerry` for the battler's
     * authoritative party slot. `null` is unread or invalid (never false); `true`/`false` are observed.
     */
    val ateBerry: Boolean? = null,
    /**
     * `gBattleMons[battler].friendship`, `.moves` and `.pp` (four slots), or null when unread. The
     * party record is not a substitute: a mid-battle friendship gain is written to the party mon
     * only, and Transform rewrites only the battle copy. `moves` and `pp` are read together.
     */
    val friendship: Int? = null,
    val moves: List<Int>? = null,
    val pp: List<Int>? = null,
    /**
     * Live move-power counters, each null when unread or outside the domain the pinned engine can
     * produce (never zero): `volatiles.stockpileCounter` (0..3), `volatiles.furyCutterCounter`
     * (0..5), `PartyState.timesGotHit` of the authoritative party slot (0..31),
     * `BattlerState.stompingTantrumTimer` (0..2), this battler's own
     * `gSideTimers[side].retaliateTimer` (0..2) and `BattleStruct.echoedVoiceCounter` (0..4).
     */
    val stockpileCounter: Int? = null,
    val furyCutterCounter: Int? = null,
    val timesGotHit: Int? = null,
    val stompingTantrumTimer: Int? = null,
    val retaliateTimer: Int? = null,
    val echoedVoiceCounter: Int? = null,
    /**
     * Accuracy operands, each null when unread: `volatiles.battlerWithSureHit` (0, or the battler index
     * + 1 this battler's next move cannot miss after Lock-On or Mind Reader) and `BattlerState.usedMicleBerry`.
     */
    val battlerWithSureHit: Int? = null,
    val usedMicleBerry: Boolean? = null,
    /** Exact current-action phase result for Analytic: 0 unknown, 1 last, 2 not last. */
    val analyticTurnOrderObserved: Boolean = false,
    val volatileNeutralizingGas: Boolean = false,
    /** True only when the added item-state payload is present alongside the volatile read window. */
    val healBlockObserved: Boolean = false,
    val volatileHealBlock: Boolean = false,
    val itemVolatilesObserved: Boolean = false,
    val volatileEmbargo: Boolean = false,
    val volatileMetronomeItemCounter: Int = 0,
    val volatileTransformedMonSpecies: Int? = null,
    val analyticCurrentMove: Int = 0,
    val analyticTurnOrder: Int = 0,
    val doubles: HnsDoublesRuntimeState? = null,
    /** This battler's `gBattlerPositions` value, read independently of [doubles]; null when unread. */
    val battlerPosition: Int? = null
) {
    /**
     * Whether this battler is on the player's side, or null when its position was not read. Any battler
     * index can hold any position, so the index itself says nothing about the side.
     */
    val isPlayerSide: Boolean?
        get() = (battlerPosition ?: battlerIndex?.let { doubles?.battlers?.getOrNull(it)?.position })
            ?.let { it and 1 == 0 }

    /** True when at least one observed type ID is outside the pinned `enum Type` domain. */
    val typesOutOfDomain: Boolean get() = types.any { it.outOfDomain }

    /**
     * The engine's EFFECTIVE ability identity: `GetBattlerAbility()` returns `ABILITY_NONE`
     * whenever `volatiles.gastroAcid` is set (pinned `GetBattlerAbilityInternal`,
     * src/battle_util.c:4996-5027), so the raw `gBattleMons[].ability` word is not the identity
     * the damage path uses. Returns the raw [abilityId] when suppression was not positively
     * observed (the caller must still refuse an unread persistent volatile window separately),
     * and [HnsBattlerRuntimeStateIds.ABILITY_NONE] when it was.
     */
    val effectiveAbilityId: Int?
        get() = abilityId?.let {
            if (persistentVolatilesObserved && volatileGastroAcid) {
                HnsBattlerRuntimeStateIds.ABILITY_NONE
            } else {
                it
            }
        }

    /**
     * The canonical H&S ability identity for the observed ID, resolved through
     * the active data pack's pinned ability catalogue — used ONLY to name the
     * observed ID.
     *
     * Returns null when no observation exists, when the ID is out of domain,
     * or when the active pack is not the exact H&S 2.0.5 catalogue (a foreign
     * catalogue must never name this build's IDs). An ID the catalogue does not
     * contain resolves to [DeclaredAbility.Absent]: explicit absence, never a
     * substitute.
     */
    fun resolveAbilityIdentity(pack: GameDataPack?): DeclaredAbility? {
        if (!status.isObservation || abilityOutOfDomain) return null
        val id = abilityId ?: return null
        val hnsPack = if (pack != null) unwrapToHns(pack) else null
        return hnsPack?.getAbility(id)
    }

    /**
     * The exact H&S item identity for the observed current item ID, resolved through
     * the generated pinned catalogue — used ONLY to NAME the observed ID, never to
     * produce it or to authorize capability.
     *
     * Returns null when no observation exists, when the ID is out of domain, or when
     * the ID has no catalogue entry. `ITEM_NONE` (0) resolves to its catalogue
     * identity, which is the authoritative "no item" observation.
     */
    fun resolveItemIdentity(): HnsItemData? {
        if (!status.isObservation || itemOutOfDomain) return null
        val id = itemId ?: return null
        return Hns205ItemCatalogue.get(id)
    }

    companion object {
        /**
         * Decode the native tuple (all-zero/unavailable and malformed tuples
         * alike decode to UNAVAILABLE — never to a defaulted observation).
         *
         * Layout (must match BATTLER_RUNTIME_STATE_TUPLE_LEN in dualdex_jni.c):
         * [0] status, [1] battler index (-1 = none), [2] party slot
         * (-1 = unknown), [3] partySlotKnown, [4] abilityObserved,
         * [5] abilityInvalid, [6] ability id, [7] typesObserved,
         * [8] typesInvalid, [9] type count, [10..12] raw type values,
         * [13] itemObserved, [14] itemInvalid, [15] item id,
         * [16] statsObserved, [17..21] raw atk/def/spe/spa/spd,
         * [22] stagesObserved, [23..30] stat stages (hp..eva),
         * [31] badgesObserved, [32..36] badge boost atk/def/spe/spa/spd,
         * [37] raw badges byte, [38] absentBattlerFlags (possibly unreliable),
         * [39] absentFlagsReadable (1 = flags was actually read, 0 = unreadable),
         * [40] battlersCount (gBattlersCount; 0 = unreadable),
         * [41] battlersCountReadable (1 = count was actually read, 0 = unreadable),
         * [42] hpObserved, [43] hp, [44] maxHp, [45] statusObserved, [46] status1,
         * [47] volatilesObserved, [48] volatileElectrified, [49] volatileGlaiveRush,
         * [50] volatileMinimize, [51] volatileSemiInvulnerable,
         * [52] gimmickObserved, [53] activeGimmick,
         * [54] fieldStatusesReadable, [55] fieldStatuses,
         * [56] weatherReadable, [57] battleWeather,
         * [58] sideStatusesReadable, [59] sideStatuses,
         * [60] volatileChargeTimer, [61] volatileTarShot,
         * [62] volatileForesight, [63] volatileMiracleEye, [64] volatileRoot,
         * [65] volatileSmackDown, [66] volatileTelekinesis, [67] volatileMagnetRise,
         * [68] volatileGastroAcid, [69] volatileRoostActive,
         * [70] volatileSubstitute, [71] volatileEndured,
         * [72] speciesObserved, [73] current live battle species ID.
         * [74] switchInPhaseObserved, [75] switchInEventsSettled (event sentinel, clear flags,
         * and stable action-selection callback), [76] personalityObserved, [77] personality,
         * [78..86] state-backed Group D volatile payloads, [87..88] isFirstTurn observed/raw,
         * [89..90] stored Supreme Overlord counter observed/raw, [91..92] pending Dynamax
         * selection observed/result, [93..94] Analytic current-turn authority observed/result,
         * [95] neutralizingGas, [96] current move ID bound to the Analytic authority,
         * [97] embargo, [98] metronomeItemCounter, [99] transformedMonSpecies,
         * [100] source NUM_SPECIES, [101] metronome width, [102] transformed species width.
         * [165..173] Rollout v1: version, observed, raw timer, Defense Curl, multipleTurns, locked move, timer width, recharge timer, recharge width.
         * [103] Doubles packet observed; [104] packet version 1, [105] count, [106] absent,
         * [107..108] Follow Me timers, [109] action flags (bit 0 moldBreakerActive, bit 1 pledgeMove), [110..161] four 13-word
         * indexed records (see HnsDoublesRuntimeState). Short/old packets remain unobserved.
         * [182..203] live move-power operands, [204..207] accuracy operands.
         * [208] battler position observed, [209] gBattlerPositions value, independent of [103].
         *
         * Centralizes the minimum array size with BATTLER_RUNTIME_STATE_TUPLE_LEN so
         * the JNI, native reader, and this decoder can never drift. [TUPLE_LEN] is
         * the pre-C4e contract (still honored for existing tests); [C4E_TUPLE_LEN]
         * additionally carries the Gap C4e live operands, [C4E_FIELD_TUPLE_LEN]
         * the live weather / defender-side status operands, [C4E_TRANSIENT_TUPLE_LEN]
         * the Charge / Tar Shot volatile operands, and [C4E_PERSISTENT_TUPLE_LEN]
         * the review-round-4 persistent volatile operands; [PHASE_TUPLE_LEN] additionally carries
         * the authoritative switch-in/event settlement state; [GROUP_D_TUPLE_LEN] additionally
         * carries personality and state-backed Group D operands. Old and shorter tuples keep
         * these new operands unobserved.
         */
        private const val TUPLE_LEN = 42
        private const val C4E_TUPLE_LEN = 56
        private const val C4E_FIELD_TUPLE_LEN = 60
        private const val C4E_TRANSIENT_TUPLE_LEN = 62
        private const val C4E_PERSISTENT_TUPLE_LEN = 72
        private const val C4E_SPECIES_TUPLE_LEN = 74
        private const val PHASE_TUPLE_LEN = 76
        private const val GROUP_D_TUPLE_LEN = 97
        private const val ITEM_VOLATILES_TUPLE_LEN = 103
        private const val ATE_BERRY_TUPLE_LEN = 180
        private const val AUTOTOMIZE_TUPLE_LEN = 182
        private const val MOVE_POWER_TUPLE_LEN = 204
        private const val ACCURACY_TUPLE_LEN = 208
        private const val POSITION_TUPLE_LEN = 210

        /** One observed-flag/value pair of an appended payload, or null when not proven. */
        private fun observedWord(raw: IntArray, flag: Int, index: Int, domain: IntRange, tupleLen: Int = MOVE_POWER_TUPLE_LEN): Int? =
            if (raw.size >= tupleLen && raw[flag] == 1 && raw[index] in domain) raw[index] else null

        fun fromNativeArray(raw: IntArray?): HnsBattlerRuntimeState {
            if (raw == null || raw.size < 16) return HnsBattlerRuntimeState()
            val status = HnsBattlerRuntimeStatus.fromNativeCode(raw[0])
            if (!status.isObservation) return HnsBattlerRuntimeState(status = status)
            val typesObserved = raw[7] != 0
            val count = raw[9].coerceIn(0, 3)
            val types = (0 until count).map { slot ->
                HnsBattlerTypeObservation(
                    observed = typesObserved,
                    raw = raw[10 + slot],
                    outOfDomain = typesObserved && raw[8] != 0 &&
                        raw[10 + slot] > HnsBattlerRuntimeStateIds.TYPE_ID_MAX
                )
            }
            val moveSlots = raw.takeIf { it.size >= MOVE_POWER_TUPLE_LEN && it[184] == 1 }
                ?.let { it.slice(185..188) to it.slice(189..192) }
                ?.takeIf { (moves, pp) -> moves.all { it in 0 until HnsGroupDLayout.MOVES_COUNT } && pp.all { it in 0..255 } }
            val abilityObserved = raw[4] != 0
            val abilityId = raw[6].takeIf { abilityObserved }
            val abilityOutOfDomain = raw[5] != 0 ||
                (abilityObserved && (raw[6] < 0 || raw[6] > HnsBattlerRuntimeStateIds.ABILITY_ID_MAX))
            val itemObserved = raw[13] != 0
            val itemId = raw[15].takeIf { itemObserved }
            val itemOutOfDomain = raw[14] != 0 ||
                (itemObserved && (raw[15] < 0 || raw[15] > HnsBattlerRuntimeStateIds.ITEM_ID_MAX))
            val statsObserved = raw.size >= TUPLE_LEN && raw[16] != 0
            val rawAttack = if (statsObserved) raw[17] else null
            val rawDefense = if (statsObserved) raw[18] else null
            val rawSpeed = if (statsObserved) raw[19] else null
            val rawSpAttack = if (statsObserved) raw[20] else null
            val rawSpDefense = if (statsObserved) raw[21] else null
            val stagesObserved = raw.size >= TUPLE_LEN && raw[22] != 0
            val statStages = if (stagesObserved && raw.size >= 31) (23..30).map { raw[it] } else emptyList()
            val badgesObserved = raw.size >= TUPLE_LEN && raw[31] != 0
            val badgeBoostAtk = raw.size >= TUPLE_LEN && raw[32] != 0
            val badgeBoostDef = raw.size >= TUPLE_LEN && raw[33] != 0
            val badgeBoostSpe = raw.size >= TUPLE_LEN && raw[34] != 0
            val badgeBoostSpa = raw.size >= TUPLE_LEN && raw[35] != 0
            val badgeBoostSpd = raw.size >= TUPLE_LEN && raw[36] != 0
            val rawBadgesByte = if (badgesObserved && raw.size >= TUPLE_LEN) raw[37] else null
            /* absentBattlerFlags is only authoritative when the native reader
             * actually read the field; absentFlagsReadable [39] distinguishes
             * "the read produced 0" from "the read never happened". */
            val absentFlagsReadable = raw.size >= TUPLE_LEN && raw[39] != 0
            val absentBattlerFlags = if (absentFlagsReadable && raw.size >= TUPLE_LEN) raw[38] else 0
            /* battlersCount is battle-level: only authoritative when the native reader
             * actually read gBattlersCount; the readability bit distinguishes "the read
             * produced 0" from "the read never happened" (0 must never mean 'zero
             * battlers'). */
            val battlersCountReadable = raw.size >= TUPLE_LEN && raw[41] != 0
            val battlersCount = if (battlersCountReadable && raw.size >= TUPLE_LEN) raw[40] else 0
            // Gap C4e live operands. A field is only decoded when the tuple is long enough;
            // a short (pre-C4e) tuple leaves every new field unobserved rather than defaulting.
            val c4e = raw.size >= C4E_TUPLE_LEN
            val hpObserved = c4e && raw[42] != 0
            val statusObserved = c4e && raw[45] != 0
            val volatilesObserved = c4e && raw[47] == 1
            val gimmickObserved = c4e && raw[52] != 0
            val fieldStatusesReadable = c4e && raw[54] != 0
            // Gap C4e correction: weather / defender-side status operands. Decoded only from the
            // longer tuple; a 56-element tuple leaves them unobserved rather than defaulted.
            val c4eField = raw.size >= C4E_FIELD_TUPLE_LEN
            val weatherReadable = c4eField && raw[56] != 0
            val sideStatusesReadable = c4eField && raw[58] != 0
            // Gap C4e correction: chargeTimer / tarShot are decoded from the same volatile
            // window as electrified / glaiveRush, so they are only authoritative when the
            // window was read AND the tuple is long enough to carry them.
            val c4eTransient = raw.size >= C4E_TRANSIENT_TUPLE_LEN
            val transientVolatilesObserved = volatilesObserved && c4eTransient
            // Gap C4e correction (review round 4): the persistent volatile operands share the
            // same read window, so they are only authoritative when the window was read AND the
            // tuple is long enough to carry them.
            val c4ePersistent = raw.size >= C4E_PERSISTENT_TUPLE_LEN
            val speciesId = if (raw.size >= C4E_SPECIES_TUPLE_LEN && raw[72] != 0) raw[73] else null
            val switchInPhaseObserved = raw.size >= PHASE_TUPLE_LEN && raw[74] != 0
            val switchInEventsSettled = switchInPhaseObserved && raw[75] != 0
            val persistentVolatilesObserved = volatilesObserved && c4ePersistent
            val c4eGroupD = raw.size >= GROUP_D_TUPLE_LEN
            val itemVolatilesObserved = raw.size >= ITEM_VOLATILES_TUPLE_LEN && volatilesObserved &&
                raw[100] == HnsGroupDLayout.SPECIES_COUNT &&
                raw[101] == HnsGroupDLayout.METRONOME_ITEM_COUNTER_WIDTH &&
                raw[102] == HnsGroupDLayout.TRANSFORMED_MON_SPECIES_WIDTH &&
                raw[97] in 0..1 && raw[98] in 0..HnsGroupDLayout.METRONOME_ITEM_COUNTER_MAX &&
                raw[99] in 0 until HnsGroupDLayout.SPECIES_COUNT
            val groupDVolatilesObserved = c4eGroupD && volatilesObserved &&
                raw[78] in 0..HnsGroupDLayout.SLOW_START_MAX && raw[82] in 0 until HnsGroupDLayout.NUM_STATS &&
                listOf(79, 80, 81, 83, 84, 85, 86, 95).all { raw[it] in 0..1 }
            val personalityObserved = c4eGroupD && raw[76] == 1
            val firstTurnObserved = c4eGroupD && raw[87] == 1 && raw[88] in 0..HnsGroupDLayout.FIRST_TURN_MAX
            val supremeCounterObserved = c4eGroupD && raw[89] == 1 && raw[90] in 0..5
            val selectedGimmickObserved = c4eGroupD && raw[91] == 1 && raw[92] in 0 until HnsGroupDLayout.GIMMICKS_COUNT
            val analyticTurnOrderObserved = c4eGroupD && raw[93] == 1 && raw[94] in 1..2 && raw[96] in 1..65535
            val rolloutObserved = raw.size >= 174 && raw[165] == 1 && raw[166] == 1 &&
                raw[171] == HnsGroupDLayout.ROLLOUT_TIMER_WIDTH &&
                raw[173] == HnsGroupDLayout.RECHARGE_TIMER_WIDTH && raw[172] in 0..HnsGroupDLayout.RECHARGE_TIMER_MAX &&
                raw[167] in 0..HnsGroupDLayout.ROLLOUT_TIMER_MAX && raw[168] in 0..1 &&
                raw[169] in 0..1 && raw[170] in 0..65535
            val contactReactionObserved = raw.size >= 178 && raw[174] == 1 && raw[175] == 1 &&
                raw[176] in 0 until Hns205MoveEffects.selectedMoveCount && raw[177] in 0..127
            val decoded = HnsBattlerRuntimeState(
                contactReactionStateObserved = contactReactionObserved,
                chosenMove = raw.getOrNull(176).takeIf { contactReactionObserved },
                protectedMethod = raw.getOrNull(177).takeIf { contactReactionObserved },
                rolloutTimer = raw.getOrNull(167).takeIf { rolloutObserved },
                rechargeTimer = raw.getOrNull(172).takeIf { rolloutObserved },
                defenseCurl = raw.getOrNull(168)?.let { it == 1 }.takeIf { rolloutObserved },
                multipleTurns = raw.getOrNull(169)?.let { it == 1 }.takeIf { rolloutObserved },
                lockedMove = raw.getOrNull(170).takeIf { rolloutObserved },
                status = status,
                battlerIndex = raw[1].takeIf { it >= 0 },
                partySlot = raw[2].takeIf { raw[3] != 0 && it in 0..5 },
                speciesId = speciesId,
                abilityId = abilityId,
                abilityOutOfDomain = abilityOutOfDomain,
                types = types,
                itemId = itemId,
                itemOutOfDomain = itemOutOfDomain,
                statsObserved = statsObserved,
                rawAttack = rawAttack,
                rawDefense = rawDefense,
                rawSpeed = rawSpeed,
                rawSpAttack = rawSpAttack,
                rawSpDefense = rawSpDefense,
                stagesObserved = stagesObserved,
                statStages = statStages,
                badgesObserved = badgesObserved,
                badgeBoostAtk = badgeBoostAtk,
                badgeBoostDef = badgeBoostDef,
                badgeBoostSpe = badgeBoostSpe,
                badgeBoostSpa = badgeBoostSpa,
                badgeBoostSpd = badgeBoostSpd,
                rawBadgesByte = rawBadgesByte,
                absentBattlerFlags = absentBattlerFlags,
                absentFlagsReadable = absentFlagsReadable,
                battlersCount = battlersCount,
                battlersCountReadable = battlersCountReadable,
                hpObserved = hpObserved,
                hp = if (hpObserved) raw[43].coerceAtLeast(0) else 0,
                maxHp = if (hpObserved) raw[44].coerceAtLeast(0) else 0,
                statusObserved = statusObserved,
                status1 = if (statusObserved) raw[46] else 0,
                personalityObserved = personalityObserved,
                personality = if (personalityObserved) raw[77] else 0,
                volatilesObserved = volatilesObserved,
                volatileElectrified = volatilesObserved && raw[48] != 0,
                volatileGlaiveRush = volatilesObserved && raw[49] != 0,
                volatileMinimize = volatilesObserved && raw[50] != 0,
                autotomizeCountObserved = raw.size >= AUTOTOMIZE_TUPLE_LEN && volatilesObserved &&
                    raw[180] == 1 && raw[181] in 0..HnsGroupDLayout.AUTOTOMIZE_COUNT_MAX,
                volatileAutotomizeCount = if (raw.size >= AUTOTOMIZE_TUPLE_LEN && volatilesObserved &&
                    raw[180] == 1 && raw[181] in 0..HnsGroupDLayout.AUTOTOMIZE_COUNT_MAX
                ) raw[181] else 0,
                volatileSemiInvulnerable = if (volatilesObserved) raw[51] else 0,
                transientVolatilesObserved = transientVolatilesObserved,
                volatileChargeTimer = if (transientVolatilesObserved) {
                    raw[60]
                } else {
                    0
                },
                volatileTarShot = transientVolatilesObserved && raw[61] != 0,
                persistentVolatilesObserved = persistentVolatilesObserved,
                volatileForesight = persistentVolatilesObserved && raw[62] != 0,
                volatileMiracleEye = persistentVolatilesObserved && raw[63] != 0,
                volatileRoot = persistentVolatilesObserved && raw[64] != 0,
                volatileSmackDown = persistentVolatilesObserved && raw[65] != 0,
                volatileTelekinesis = persistentVolatilesObserved && raw[66] != 0,
                volatileMagnetRise = persistentVolatilesObserved && raw[67] != 0,
                volatileGastroAcid = persistentVolatilesObserved && raw[68] != 0,
                volatileRoostActive = persistentVolatilesObserved && raw[69] != 0,
                volatileSubstitute = persistentVolatilesObserved && raw[70] != 0,
                volatileEndured = persistentVolatilesObserved && raw[71] != 0,
                groupDVolatilesObserved = groupDVolatilesObserved,
                volatileSlowStartTimer = if (groupDVolatilesObserved) raw[78] else 0,
                volatileFlashFireBoosted = groupDVolatilesObserved && raw[79] != 0,
                volatileTransformed = c4eGroupD && volatilesObserved && raw[80] == 1,
                volatileBoosterEnergyActivated = groupDVolatilesObserved && raw[81] != 0,
                volatileParadoxBoostedStat = if (groupDVolatilesObserved) raw[82] else 0,
                volatileVesselOfRuin = groupDVolatilesObserved && raw[83] != 0,
                volatileSwordOfRuin = groupDVolatilesObserved && raw[84] != 0,
                volatileTabletsOfRuin = groupDVolatilesObserved && raw[85] != 0,
                volatileBeadsOfRuin = groupDVolatilesObserved && raw[86] != 0,
                gimmickObserved = gimmickObserved,
                activeGimmick = if (gimmickObserved) raw[53].coerceIn(0, 5) else 0,
                fieldStatusesReadable = fieldStatusesReadable,
                fieldStatuses = if (fieldStatusesReadable) raw[55] else 0,
                weatherReadable = weatherReadable,
                battleWeather = if (weatherReadable) raw[57] else 0,
                sideStatusesReadable = sideStatusesReadable,
                sideStatuses = if (sideStatusesReadable) raw[59] else 0,
                switchInPhaseObserved = switchInPhaseObserved,
                switchInEventsSettled = switchInEventsSettled,
                firstTurnObserved = firstTurnObserved,
                isFirstTurn = if (firstTurnObserved) raw[88] else 0,
                supremeOverlordCounterObserved = supremeCounterObserved,
                supremeOverlordCounter = if (supremeCounterObserved) raw[90] else 0,
                selectedGimmickObserved = selectedGimmickObserved,
                selectedGimmick = if (selectedGimmickObserved) raw[92] else 0,
                ateBerry = if (raw.size >= ATE_BERRY_TUPLE_LEN && raw[178] == 1 && raw[179] in 0..1) raw[179] == 1 else null,
                friendship = observedWord(raw, 182, 183, 0..255),
                moves = moveSlots?.first,
                pp = moveSlots?.second,
                stockpileCounter = observedWord(raw, 193, 194, 0..3).takeIf { volatilesObserved },
                furyCutterCounter = observedWord(raw, 193, 195, 0..5).takeIf { volatilesObserved },
                timesGotHit = observedWord(raw, 196, 197, 0..HnsGroupDLayout.TIMES_GOT_HIT_MAX),
                stompingTantrumTimer = observedWord(raw, 198, 199, 0..2),
                retaliateTimer = observedWord(raw, 200, 201, 0..2),
                echoedVoiceCounter = observedWord(raw, 202, 203, 0..4),
                battlerWithSureHit = observedWord(raw, 204, 205, 0..4, ACCURACY_TUPLE_LEN).takeIf { volatilesObserved },
                usedMicleBerry = observedWord(raw, 206, 207, 0..1, ACCURACY_TUPLE_LEN)?.let { it == 1 },
                analyticTurnOrderObserved = analyticTurnOrderObserved,
                volatileNeutralizingGas = groupDVolatilesObserved && raw[95] == 1,
                healBlockObserved = raw.size >= 165 && raw[162] == 1 && raw[163] == 1 &&
                    volatilesObserved && raw[164] in 0..1,
                volatileHealBlock = raw.size >= 165 && raw[164] == 1,
                itemVolatilesObserved = itemVolatilesObserved,
                volatileEmbargo = itemVolatilesObserved && raw[97] == 1,
                volatileMetronomeItemCounter = if (itemVolatilesObserved) raw[98] else 0,
                volatileTransformedMonSpecies = raw.getOrNull(99)?.takeIf { itemVolatilesObserved },
                analyticCurrentMove = if (analyticTurnOrderObserved) raw[96] else 0,
                doubles = HnsDoublesRuntimeState.decode(raw),
                battlerPosition = observedWord(raw, 208, 209, 0..3, POSITION_TUPLE_LEN),
                analyticTurnOrder = if (analyticTurnOrderObserved) raw[94] else 0
            )
            // Defense in depth: the native reader already reports OBSERVED_INVALID for
            // out-of-domain observations, but a tuple whose flags claim an out-of-domain
            // value while the status claims clean must degrade honestly rather than pass.
            return if (decoded.status == HnsBattlerRuntimeStatus.OBSERVED &&
                (decoded.abilityOutOfDomain || decoded.typesOutOfDomain || decoded.itemOutOfDomain ||
                    (volatilesObserved && decoded.volatileSemiInvulnerable !in 0 until HnsGroupDLayout.SEMI_INVULNERABLE_COUNT) ||
                    (raw.size >= ITEM_VOLATILES_TUPLE_LEN && !itemVolatilesObserved && volatilesObserved))
            ) {
                decoded.copy(status = HnsBattlerRuntimeStatus.OBSERVED_INVALID)
            } else {
                decoded
            }
        }

        /** Unwraps profile overlays to find the exact H&S 2.0.5 catalogue, if present. */
        private fun unwrapToHns(pack: GameDataPack): HeartAndSoul205DataPack? {
            var current: GameDataPack = pack
            repeat(4) {
                when (val p = current) {
                    is HeartAndSoul205DataPack -> return p
                    is ProfileOverlayDataPack -> current = p.basePack
                    else -> return null
                }
            }
            return null
        }
    }
}

/**
 * Live battler runtime state for an authoritative active battler (issue #9):
 * the engine's CURRENT effective ability, types and held item, read from `gBattleMons`,
 * never reconstructed from declarations or settings. Published with the ability and item
 * identities resolved against the pinned catalogues (naming only).
 */
data class BattlerRuntimeObservation(
    val state: HnsBattlerRuntimeState,
    /** Canonical H&S ability identity for the observed ID, when the catalogue knows it. */
    val abilityIdentity: DeclaredAbility? = null,
    /** Exact H&S item identity for the observed current item ID, when the catalogue knows it. */
    val itemIdentity: HnsItemData? = null
)
