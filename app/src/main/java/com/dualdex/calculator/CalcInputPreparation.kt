package com.dualdex.calculator

import com.dualdex.pokemon.ItemDatabase
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.ParsedPokemon

/**
 * Where a calculation participant's fields came from.
 *
 * This exists because "the field is absent" and "the field is present and neutral" are different
 * facts, and the engine cannot tell them apart: it treats an omitted status as no status, an omitted
 * boost set as stage 0, and an omitted ability as the *species'* first bundled ability.
 *
 * Without this distinction a live memory read that simply did not carry a field would be
 * indistinguishable from an observation that the field is neutral, and an exact-verified ROM would
 * promote that silence to "Verified". A burned attacker that drops its status while being prepared
 * computes as unburned, and an attacker with Guts computes as if it had no ability.
 */
enum class CalcInputOrigin {
    /** Entered by the user as a hypothetical matchup. Nothing was read from the running game. */
    MANUAL,

    /**
     * Read from the running game. Every damage-relevant field that the reader could not supply is
     * recorded as *unknown* rather than neutral, and an unknown field blocks a verified result.
     */
    LIVE_READ
}

/**
 * The damage-relevant state of one participant, with unknown fields represented explicitly.
 *
 * A null field means **unknown**, never "neutral". Use the neutral value ([CalcParticipantState.NONE])
 * when the state was actually observed to be neutral.
 */
data class CalcParticipantState(
    val species: String,
    val level: Int,
    val nature: String? = null,
    val item: String? = null,
    val ability: String? = null,
    val status: String? = null,
    val boosts: StatBlock? = null,
    val curHP: Int? = null,
    val ivs: StatBlock? = null,
    val evs: StatBlock? = null,
    val origin: CalcInputOrigin = CalcInputOrigin.MANUAL,
    /**
     * Fields this participant's reader could not supply, recorded at read time.
     *
     * Kept separately from "the value is null" because a null field can also mean "observed to be
     * neutral" (no status, no held item, stage 0). Only this list is evidence that a field was
     * genuinely unavailable.
     */
    val unknownFields: List<CalcInputField> = emptyList(),
    /**
     * Party slot provenance for live reads (0-indexed party slot, or null if manual/unknown).
     */
    val partySlot: Int? = null,
    /**
     * Authoritative numeric ability ID for live reads (or null if manual/unknown).
     */
    val abilityId: Int? = null,
    /**
     * Authoritative numeric item ID (issue #9, Gap C3). For a live H&S read this is the current
     * battle item for an active battler or the exact parsed party item for a bench participant.
     */
    val itemId: Int? = null,
    /** Where [itemId] came from. */
    val itemProvenance: CalcItemProvenance = CalcItemProvenance.MANUAL,
    /** True when an observed item ID was outside the exact H&S item domain. */
    val itemOutOfDomain: Boolean = false,
    val unbound: CalcUnboundParticipant? = null,
    /** What the party record itself held. [ivs] can be replaced with `copy`; this cannot be rebuilt. */
    val ivRecord: CalcIvRecord? = null,
    val gen12: CalcGen12Participant? = null,
    val gen45: CalcGen45Participant? = null
) {
    companion object {
        /**
         * The state of a participant that was observed to have no status, no boosts and no held
         * item. Used by manual entry, where the user asserts these values rather than reading them.
         */
        val NONE: StatBlock = StatBlock()
    }
}

/**
 * The IVs and moves of one parsed party record together with the slot and personality that identify it.
 *
 * Only [CalcInputPreparation.fromParsed] creates one, straight from the [ParsedPokemon], and it has no
 * `copy`, so a holder can neither pair other values with this identity nor another identity with these values.
 */
class CalcIvRecord private constructor(
    internal val partySlot: Int,
    internal val personality: Long,
    internal val ivs: StatBlock,
    internal val moves: List<Int>
) {
    override fun equals(other: Any?): Boolean = other is CalcIvRecord &&
        partySlot == other.partySlot && personality == other.personality && ivs == other.ivs && moves == other.moves

    override fun hashCode(): Int = listOf(partySlot, personality, ivs, moves).hashCode()

    internal companion object {
        /** Null for a record that is empty, invalid, an egg, or whose IVs were not read. */
        fun from(parsed: ParsedPokemon, partySlot: Int?): CalcIvRecord? =
            if (partySlot == null || !parsed.isValid || parsed.isEmpty || parsed.isEgg || !parsed.ivsEvsKnown) null
            else CalcIvRecord(
                partySlot, parsed.pid,
                StatBlock(hp = parsed.hpIv, atk = parsed.attackIv, def = parsed.defenseIv,
                    spa = parsed.spAttackIv, spd = parsed.spDefenseIv, spe = parsed.speedIv),
                parsed.moves.toList()
            )
    }
}

/**
 * Result of preparing a calculation from observed participant state.
 *
 * [request] is always produced, so a caller can present the estimate; [unknownLiveFields] records
 * what a live read did not carry, and [preparationLimitations] carries the limitations that follow.
 * The boundary turns those into a refusal for a verified result, which is the point: preparation
 * never decides support, and support never treats silence as evidence.
 */
data class CalcParticipantPreparation(
    val request: DamageCalculationRequest,
    val unknownLiveFields: List<CalcInputField>,
    val preparationLimitations: List<CalcLimitation>
)

/** A damage-relevant field of a participant. Used to name what a live read did not carry. */
enum class CalcInputField {
    NATURE, ITEM, ABILITY, STATUS, BOOSTS, CURRENT_HP, IVS, EVS;

    /** User-facing description of the field. */
    val displayName: String
        get() = when (this) {
            NATURE -> "nature"
            ITEM -> "held item"
            ABILITY -> "ability"
            STATUS -> "status condition"
            BOOSTS -> "stat stages"
            CURRENT_HP -> "current HP"
            IVS -> "IVs"
            EVS -> "EVs"
        }
}

/**
 * True when either participant's values came from a live memory read.
 *
 * The origin is carried per participant, so a caller cannot claim "this was manual" for a request
 * that contains a live read: the request itself is the evidence.
 */
fun DamageCalculationRequest.isFromLiveRead(): Boolean =
    attacker.origin == CalcInputOrigin.LIVE_READ || defender.origin == CalcInputOrigin.LIVE_READ

/**
 * Every damage-relevant field the live reads behind this request did not carry.
 *
 * Read from the request rather than from a side channel, so provenance cannot be dropped by a caller
 * that chooses a different boundary overload.
 */
fun DamageCalculationRequest.unknownLiveFields(): List<CalcInputField> {
    val fields = LinkedHashSet<CalcInputField>()
    listOf(attacker, defender).forEach { participant ->
        if (participant.origin == CalcInputOrigin.LIVE_READ) fields += participant.unknownFields
    }
    return fields.toList()
}

/**
 * Outcome of resolving the authoritative live effective ability for a calculation participant (issue #9).
 *
 * Distinct states:
 * - [ObservedAbility]: Live engine currently uses this named ability;
 * - [ObservedNone]: Live engine explicitly has ABILITY_NONE (0);
 * - [UnknownAbility]: Ability could not be authoritatively resolved (mismatching slot, bench, faint, etc.).
 */
sealed class EffectiveAbilityResolution {
    data class ObservedAbility(val name: String, val abilityId: Int? = null) : EffectiveAbilityResolution()
    object ObservedNone : EffectiveAbilityResolution()
    object UnknownAbility : EffectiveAbilityResolution()
}

/**
 * Where a calculation participant's held-item identity came from.
 *
 * "Stored party item" and "current battle item" are deliberately distinct facts:
 * a battle can consume, knock off, swap or steal an item, and the party record
 * is NOT guaranteed to hold the same atomic current state. H&S controllers DO
 * propagate some in-battle item changes back into party data immediately (via
 * `REQUEST_HELDITEM_BATTLE`), so the party record must not be assumed to be
 * frozen until battle end; it is still a separate, asynchronously-updated copy.
 * For a live H&S participant the battle engine's current item wins whenever the
 * participant is the authoritative active battler; a bench participant keeps the
 * exact parsed party item.
 */
enum class CalcItemProvenance {
    /** Supplied by the user as a hypothetical; no game read. */
    MANUAL,

    /** Exact parsed party structure item; authoritative for a bench participant. */
    PARTY_STORAGE,

    /** The battle engine's current item (`gBattleMons[battler].item`); wins for an active battler. */
    BATTLE_EFFECTIVE,

    /** The item identity could not be authoritatively resolved. */
    UNKNOWN
}

/**
 * Outcome of resolving the authoritative current item for a calculation participant (issue #9).
 *
 * Distinct states:
 * - [BattleEffective]: the live engine's current item (ITEM_NONE = 0 means explicitly no item);
 * - [PartyStored]: the exact parsed party structure item (bench/out-of-battle);
 * - [UnknownItem]: the item could not be authoritatively resolved (unreadable, out of domain, or
 *   an active-battle window in which no single authoritative battler exists).
 * - [GenericDatabase]: the legacy generic `ItemDatabase` name lookup, used only by non-H&S builds.
 */
sealed class EffectiveItemResolution {
    data class BattleEffective(val itemId: Int) : EffectiveItemResolution()
    data class PartyStored(val itemId: Int) : EffectiveItemResolution()
    object UnknownItem : EffectiveItemResolution()
    object GenericDatabase : EffectiveItemResolution()
}

/**
 * The single production transformation from parsed participant state to a calculation request.
 *
 * Both the Calc screen and the regression tests drive this function, so the tests exercise the
 * production path rather than a hand-authored request that happens to look like it.
 *
 * The rules it enforces:
 *  - A LIVE_READ participant carries every field the reader supplied, plus an explicit record of
 *    every damage-relevant field it did not. Unknown fields are never shortened to neutral.
 *  - A LIVE_READ participant's ability is recorded as unknown unless an authoritative live battle
 *    observation is supplied. The generic party parser supplies only an ability slot, not an
 *    effective ability; Heart & Soul 2.0.5 has a separate authoritative battle-state reader (PR #56),
 *    and only that exact-trusted runtime observation from gBattleMons may fill the live effective ability.
 *    Vanilla builds have no live runtime ability reader, and the library's own species default is
 *    evidence about the species, not about this Pokemon.
 *  - A manual participant keeps whatever the caller supplied, because the caller is asserting those
 *    values rather than reading them, and the screen's benchmark defaults are part of that
 *    assertion.
 */
object CalcInputPreparation {

    /**
     * Prepare a request for one participant against [defender].
     *
     * [attacker] and [defender] are already-resolved states. Use [fromParsed] to build one from a
     * live read.
     */
    fun prepare(
        attacker: CalcParticipantState,
        defender: CalcParticipantState,
        move: CalcMoveInput,
        field: CalcFieldInput,
        gen: Int = 3
    ): CalcParticipantPreparation {
        val unknown = LinkedHashSet<CalcInputField>()
        val limitations = LinkedHashSet<CalcLimitation>()

        listOf(attacker, defender).forEach { participant ->
            if (participant.origin == CalcInputOrigin.LIVE_READ) {
                unknown += participant.unknownLiveFields()
            }
        }

        if (unknown.isNotEmpty()) {
            limitations.add(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
        }

        return CalcParticipantPreparation(
            request = DamageCalculationRequest(
                gen = gen,
                attacker = attacker.toInput(),
                defender = defender.toInput(),
                move = move,
                field = field,
                // Carried on the request so the policy cannot evaluate the inputs without seeing
                // what the preparation already knew about them.
                preparationLimitations = limitations.toList()
            ),
            unknownLiveFields = unknown.toList(),
            preparationLimitations = limitations.toList()
        )
    }

    /**
     * Build a participant state from a live read of [parsed].
     *
     * The generic party reader reliably reports nature, level, IVs, EVs, current HP, the HP slot and
     * the held-item id. It reports an ability slot rather than an ability, and does not report stat
     * stages, so those are recorded as unknown unless the caller supplies authoritative live observations.
     *
     * [boosts] must be supplied only when the reader actually reports this participant's stat
     * stages; pass null when they were not observed. A null is recorded as unknown, which is what
     * stops an observed-but-unread stage change from being calculated as neutral.
     *
     * [effectiveAbility] must be supplied only from an authoritative live observation (e.g. H&S
     * `gBattleMons[battler].ability` for a slot-matching active battler); pass [EffectiveAbilityResolution.UnknownAbility]
     * when the ability was not read or when slot matching fails.
     *
     * [effectiveItem] must be supplied from the participant's own authoritative item resolution:
     * the battle engine's current item for an active battler, the exact parsed party item for a
     * bench participant, or [EffectiveItemResolution.UnknownItem] when neither was read. Only
     * [EffectiveItemResolution.GenericDatabase] (the non-H&S default) names an item through the
     * generic `ItemDatabase`; H&S never does.
     */
    fun fromParsed(
        parsed: ParsedPokemon,
        speciesName: String,
        boosts: StatBlock? = null,
        itemName: String? = null,
        isExpansionItems: Boolean = false,
        effectiveAbility: EffectiveAbilityResolution = EffectiveAbilityResolution.UnknownAbility,
        partySlot: Int? = null,
        effectiveItem: EffectiveItemResolution = EffectiveItemResolution.GenericDatabase
    ): CalcParticipantState {
        val resolvedItem: String?
        val resolvedItemId: Int?
        val itemProvenance: CalcItemProvenance
        var itemOutOfDomain = false
        var itemUnknown = false
        when (effectiveItem) {
            is EffectiveItemResolution.GenericDatabase -> {
                if (!parsed.heldItemKnown) {
                    resolvedItem = null
                    resolvedItemId = null
                    itemProvenance = CalcItemProvenance.UNKNOWN
                    itemUnknown = true
                } else {
                    resolvedItem = itemName
                        ?: if (parsed.heldItem > 0) {
                            ItemDatabase.get(parsed.heldItem, isExpansionItems).name
                        } else {
                            // An empty held-item slot is an observation, not a gap.
                            NO_ITEM
                        }
                    resolvedItemId = null
                    itemProvenance = CalcItemProvenance.PARTY_STORAGE
                }
            }
            is EffectiveItemResolution.BattleEffective -> {
                val resolved = resolveHnsItem(effectiveItem.itemId, CalcItemProvenance.BATTLE_EFFECTIVE)
                resolvedItem = resolved.name
                resolvedItemId = resolved.id
                itemProvenance = resolved.provenance
                itemOutOfDomain = resolved.outOfDomain
                itemUnknown = resolved.unknown
            }
            is EffectiveItemResolution.PartyStored -> {
                val resolved = resolveHnsItem(effectiveItem.itemId, CalcItemProvenance.PARTY_STORAGE)
                resolvedItem = resolved.name
                resolvedItemId = resolved.id
                itemProvenance = resolved.provenance
                itemOutOfDomain = resolved.outOfDomain
                itemUnknown = resolved.unknown
            }
            EffectiveItemResolution.UnknownItem -> {
                resolvedItem = null
                resolvedItemId = null
                itemProvenance = CalcItemProvenance.UNKNOWN
                itemUnknown = true
            }
        }

        val (resolvedAbility, resolvedAbilityId, abilityUnknown) = when (effectiveAbility) {
            is EffectiveAbilityResolution.ObservedAbility -> Triple(effectiveAbility.name, effectiveAbility.abilityId, false)
            is EffectiveAbilityResolution.ObservedNone -> Triple("None", 0, false)
            is EffectiveAbilityResolution.UnknownAbility -> Triple(null, null, true)
        }

        return CalcParticipantState(
            species = speciesName,
            level = parsed.level,
            nature = parsed.natureName.takeIf { it.isNotBlank() },
            item = resolvedItem,
            ability = resolvedAbility,
            status = statusNameOf(parsed),
            boosts = boosts,
            curHP = parsed.currentHp.takeIf { it > 0 },
            ivs = if (parsed.ivsEvsKnown) StatBlock(
                hp = parsed.hpIv,
                atk = parsed.attackIv,
                def = parsed.defenseIv,
                spa = parsed.spAttackIv,
                spd = parsed.spDefenseIv,
                spe = parsed.speedIv
            ) else null,
            evs = if (parsed.ivsEvsKnown) StatBlock(
                hp = parsed.hpEv,
                atk = parsed.attackEv,
                def = parsed.defenseEv,
                spa = parsed.spAttackEv,
                spd = parsed.spDefenseEv,
                spe = parsed.speedEv
            ) else null,
            origin = CalcInputOrigin.LIVE_READ,
            // The generic party reader supplies only an ability slot. Only an exact-trusted H&S
            // battle-state reader (gBattleMons) can name the live effective ability or the current
            // battle item; when none was supplied, or when stat stages were not observed, those
            // fields are genuinely uncarried.
            unknownFields = buildList {
                if (abilityUnknown) add(CalcInputField.ABILITY)
                if (itemUnknown) add(CalcInputField.ITEM)
                if (boosts == null) add(CalcInputField.BOOSTS)
                if (!parsed.ivsEvsKnown) {
                    add(CalcInputField.IVS)
                    add(CalcInputField.EVS)
                }
                // A non-zero condition matching no known bit is lost information, not a healthy
                // Pokemon, so it is recorded as unknown as well as sent for rejection.
                if (statusNameOf(parsed) == UNKNOWN_STATUS) add(CalcInputField.STATUS)
            },
            partySlot = partySlot,
            abilityId = resolvedAbilityId,
            itemId = resolvedItemId,
            itemProvenance = itemProvenance,
            itemOutOfDomain = itemOutOfDomain,
            unbound = parsed.takeIf { it.isValid && !it.isEmpty && !it.isEgg }?.let {
                CalcUnboundParticipant(
                    speciesId = it.species,
                    stats = CalcRawStats(it.attack, it.defense, it.speed, it.spAttack, it.spDefense),
                    maxHp = it.maxHp,
                    partyMoveIds = it.moves.toList(),
                    partyHeldItemId = if (it.heldItemKnown) it.heldItem else null,
                    partyStatus = it.statusCondition
                )
            },
            ivRecord = CalcIvRecord.from(parsed, partySlot)
        )
    }

    /**
     * Build a participant state directly from an observed live Singles `gBattleMons` snapshot
     * (CFRU, pokeemerald-expansion Trio, or R.O.W.E. 2.1.9.1).
     *
     * Every damage-relevant operand (species, raw battle stats, HP, max HP, effective types,
     * stat stages, effective ability ID, current battle item ID, and status1) comes exclusively
     * from the live battle struct — never from party storage. Any missing, fainted (`hp <= 0`),
     * or out-of-domain field is explicitly recorded so downstream policy fails closed.
     *
     * An unmodelled live typing (e.g. active 3rd type from Trick-or-Treat, Stellar, or Odyssey
     * Aether) is stored as an empty type list on [CalcUnboundParticipant.types] rather than null
     * so downstream validators refuse with [CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED]
     * instead of falling back to static species types.
     */
    fun fromLiveBattler(
        live: LiveBattlerSnapshot,
        speciesName: String
    ): CalcParticipantState {
        if (live.status != LiveBattlerStatus.OBSERVED) {
            return CalcParticipantState(
                species = speciesName,
                level = live.level.coerceIn(1, 100),
                origin = CalcInputOrigin.LIVE_READ,
                unknownFields = listOf(
                    CalcInputField.ABILITY,
                    CalcInputField.ITEM,
                    CalcInputField.BOOSTS,
                    CalcInputField.CURRENT_HP,
                    CalcInputField.STATUS
                ),
                partySlot = live.partySlot.takeIf { it in 0..5 },
                itemProvenance = CalcItemProvenance.UNKNOWN
            )
        }

        val resolvedBoosts = live.toBoostStatBlock()
        val resolvedTypes = live.resolveTypes()
        val statusWord = live.status1.toLong() and 0xFFFFFFFFL
        val resolvedStatus = statusNameOfWord(statusWord)
        val validSlot = live.partySlot.takeIf { it in 0..5 }
        val validHp = live.hp.takeIf { it in 1..live.maxHp }

        val unknowns = buildList {
            if (resolvedBoosts == null) add(CalcInputField.BOOSTS)
            if (validHp == null) add(CalcInputField.CURRENT_HP)
            if (resolvedStatus == UNKNOWN_STATUS) add(CalcInputField.STATUS)
        }

        return CalcParticipantState(
            species = speciesName,
            level = live.level,
            nature = null,
            item = null,
            ability = null,
            status = resolvedStatus,
            boosts = resolvedBoosts,
            curHP = validHp,
            ivs = null,
            evs = null,
            origin = CalcInputOrigin.LIVE_READ,
            unknownFields = unknowns,
            partySlot = validSlot,
            abilityId = live.ability,
            itemId = live.item,
            itemProvenance = CalcItemProvenance.BATTLE_EFFECTIVE,
            itemOutOfDomain = false,
            unbound = CalcUnboundParticipant(
                speciesId = live.species,
                stats = CalcRawStats(
                    attack = live.attack,
                    defense = live.defense,
                    speed = live.speed,
                    spAttack = live.spAttack,
                    spDefense = live.spDefense
                ),
                maxHp = live.maxHp,
                types = resolvedTypes ?: emptyList(),
                partyMoveIds = null,
                partyHeldItemId = null,
                partyStatus = null,
                liveMoveIds = live.moves
            )
        )
    }

    /** One participant item resolution, from the exact H&S catalogue. */
    private data class ResolvedHnsItem(
        val name: String?,
        val id: Int?,
        val provenance: CalcItemProvenance,
        val outOfDomain: Boolean,
        val unknown: Boolean
    )

    /**
     * Resolves a numeric H&S item ID against the exact generated catalogue.
     *
     * ID 0 (`ITEM_NONE`) is an authoritative no-item observation. An ID outside the
     * exact domain is unknown, never coerced and never treated as no item.
     */
    private fun resolveHnsItem(id: Int, provenance: CalcItemProvenance): ResolvedHnsItem {
        if (id == 0) {
            return ResolvedHnsItem(null, 0, provenance, outOfDomain = false, unknown = false)
        }
        val data = com.dualdex.pokemon.hns.Hns205ItemCatalogue.get(id)
        if (id < 0 || data == null) {
            return ResolvedHnsItem(null, null, provenance, outOfDomain = true, unknown = true)
        }
        return ResolvedHnsItem(data.sourceName, id, provenance, outOfDomain = false, unknown = false)
    }

    /**
     * The status string a live read carries: a real status name, null when the Pokemon has none, or
     * [UNKNOWN_STATUS] for a word that is not exactly one known condition.
     *
     * The bit layout is the one the battle console already uses for the same purpose. The game never
     * combines conditions, so a word with contradictory or unclaimed bits is a bad read. It is
     * reported as unknown and refused; picking one of its bits would compute a wrong status.
     */
    fun statusNameOf(parsed: ParsedPokemon): String? = statusNameOfWord(parsed.statusCondition)

    /**
     * Names a raw status1 word only when the whole word is one status the engine can produce: a sleep
     * turn count, a single status bit, or Toxic with its turn counter (bits 8-11). Combined statuses and
     * stray bits are [UNKNOWN_STATUS], so a corrupt read is refused rather than named after one of its
     * bits.
     */
    fun statusNameOfWord(statusCondition: Long): String? = when (statusCondition) {
        0L -> null
        in 1L..7L -> "slp"
        1L shl 3 -> "psn"
        1L shl 4 -> "brn"
        1L shl 5 -> "frz"
        1L shl 6 -> "par"
        else -> if (statusCondition and TOXIC_COUNTER_MASK.inv() == 1L shl 7) "tox" else UNKNOWN_STATUS
    }

    private const val TOXIC_COUNTER_MASK: Long = 0xF00L

    /** The sentinel a live read uses for an empty held-item slot. */
    const val NO_ITEM: String = "None"

    /**
     * Returned by [statusNameOf] for a word that is not exactly one known condition. It is
     * deliberately not a real status name, so the policy refuses it instead of computing it.
     */
    const val UNKNOWN_STATUS: String = "unrecognised-status-bits"

    private fun CalcParticipantState.toInput(): CalcPokemonInput = CalcPokemonInput(
        species = species,
        level = level,
        item = item?.takeIf { it != NO_ITEM },
        nature = nature,
        ability = ability,
        curHP = curHP,
        ivs = ivs,
        evs = evs,
        boosts = boosts,
        // [UNKNOWN_STATUS] is deliberately PRESERVED here. Substituting null for it would assert
        // "this Pokemon has no status", which is the unknown-versus-neutral confusion this class
        // exists to prevent - and the engine would then compute a healthy Pokemon. The sentinel is
        // not one of the modelled status names, so the policy refuses it.
        status = status,
        origin = origin,
        unknownFields = unknownFields,
        partySlot = partySlot,
        abilityId = abilityId,
        // The sentinel is dropped from [item] because the engines do not know that name, so a manual
        // "no item" is carried as ITEM_NONE; otherwise it would read as an unstated item.
        itemId = itemId ?: 0.takeIf { origin == CalcInputOrigin.MANUAL && item == NO_ITEM },
        itemProvenance = itemProvenance,
        itemOutOfDomain = itemOutOfDomain,
        unbound = unbound,
        gen12 = gen12,
        gen45 = gen45
    )

    /**
     * The damage-relevant fields a live read did not carry.
     *
     * [CalcParticipantState.unknownFields] is the authoritative record, populated at read time by
     * [fromParsed]. A null field is deliberately NOT treated as a gap here: null means the reader
     * observed nothing there (no status, no held item) and such a field is an observation of
     * neutrality, not an absence of evidence. Only fields the reader could not supply are reported.
     */
    private fun CalcParticipantState.unknownLiveFields(): List<CalcInputField> =
        if (origin == CalcInputOrigin.LIVE_READ) unknownFields else emptyList()
}

/**
 * Converts observed stat stages (`[1]=Atk, [2]=Def, [3]=Spe, [4]=SpA, [5]=SpD` in `-6..+6`)
 * on [LiveBattlerSnapshot] into a calculator [StatBlock], failing closed (`null`) if
 * unobserved or out of range. Lives in `com.dualdex.calculator` to keep `pokemon` independent
 * of `calculator`.
 */
fun LiveBattlerSnapshot.toBoostStatBlock(): StatBlock? {
    if (status != LiveBattlerStatus.OBSERVED || statStages.size < 8) return null
    val atk = statStages[1]
    val def = statStages[2]
    val spe = statStages[3]
    val spa = statStages[4]
    val spd = statStages[5]
    if (listOf(atk, def, spe, spa, spd, statStages[6], statStages[7]).any { it !in -6..6 }) {
        return null
    }
    return StatBlock(hp = 0, atk = atk, def = def, spa = spa, spd = spd, spe = spe)
}
