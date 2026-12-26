package com.dualdex.state

import java.util.Collections

/** Where a [VersionedBattleSnapshot] was observed. */
enum class ObservationSourceKind {
    /** The in-process libretro core (verified RAM reads). */
    EMBEDDED_LIBRETRO,

    /** User-supplied data (team paste, save import, manual entry). */
    MANUAL_IMPORT,

    /** An external game DualDex can only observe through restricted, non-memory channels. */
    RESTRICTED_EXTERNAL
}

/** Why a snapshot stopped describing a live battle. */
enum class SnapshotInvalidationReason {
    ROM_RESET,
    TITLE_TRANSITION,
    BATTLE_EXIT,
    PROVIDER_DISCONNECT,
    SESSION_SWITCH,
    MANUAL_CLEAR
}

/** In-battle stat stage modifiers; every stage must be within [MIN_STAGE]..[MAX_STAGE]. */
data class BattleStatStages(
    val atk: Int = 0,
    val def: Int = 0,
    val spa: Int = 0,
    val spd: Int = 0,
    val spe: Int = 0,
    val accuracy: Int = 0,
    val evasion: Int = 0
) {
    init {
        requireStage("atk", atk)
        requireStage("def", def)
        requireStage("spa", spa)
        requireStage("spd", spd)
        requireStage("spe", spe)
        requireStage("accuracy", accuracy)
        requireStage("evasion", evasion)
    }

    companion object {
        const val MIN_STAGE: Int = -6
        const val MAX_STAGE: Int = 6

        private fun requireStage(name: String, stage: Int) {
            require(stage in MIN_STAGE..MAX_STAGE) {
                "$name stage must be in $MIN_STAGE..$MAX_STAGE, was $stage"
            }
        }
    }
}

/**
 * One battler as observed by any source. Identifiers are ruleset-scoped display/ID
 * strings (interpreted via the snapshot's `rulesetId`), not GBA-specific indices.
 *
 * Immutable: [moves] is defensively copied into an unmodifiable list at construction,
 * so mutating the caller's list afterwards has no effect. Value semantics (`equals`,
 * `hashCode`, `toString`, `copy`) match a data class with the same properties.
 */
class BattleCombatantSnapshot(
    val slotIndex: Int,
    val species: ProvenancedValue<String>,
    val level: ProvenancedValue<Int>,
    val currentHp: ProvenancedValue<Int>,
    val maxHp: ProvenancedValue<Int>,
    val status: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val heldItem: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val ability: ProvenancedValue<String> = ProvenancedValue.unknown(),
    moves: List<ProvenancedValue<String>> = emptyList(),
    val statStages: ProvenancedValue<BattleStatStages> = ProvenancedValue.unknown()
) {
    val moves: List<ProvenancedValue<String>> = immutableListCopy(moves)

    init {
        require(slotIndex >= 0) { "slotIndex must be >= 0, was $slotIndex" }
    }

    /**
     * Weakest provenance across the core fields ([species], [level], [currentHp],
     * [maxHp]), every entry of [moves], and each optional field ([status], [heldItem],
     * [ability], [statStages]) that is **populated** (not `UNKNOWN`).
     *
     * `UNKNOWN` optional fields are skipped: that is their normal state for hidden
     * opponent information, and including them would collapse almost every combatant
     * to `UNKNOWN`. A populated optional field that is `INFERRED`, `STALE` or
     * `CONFLICTED` does lower the result, so it is never masked as `CONFIRMED`.
     */
    fun weakestProvenance(): FieldProvenance {
        val states = ArrayList<FieldProvenance>(8 + moves.size)
        states.add(species.provenance)
        states.add(level.provenance)
        states.add(currentHp.provenance)
        states.add(maxHp.provenance)
        moves.mapTo(states) { it.provenance }
        val optional = listOf(
            status.provenance,
            heldItem.provenance,
            ability.provenance,
            statStages.provenance
        )
        optional.filterTo(states) { it != FieldProvenance.UNKNOWN }
        return FieldProvenance.weakest(states)
    }

    /** Applies [ProvenancedValue.evaluateStaleness] to every field, including the optional ones. */
    fun evaluateStaleness(nowMs: Long, maxAgeMs: Long): BattleCombatantSnapshot =
        copy(
            species = species.evaluateStaleness(nowMs, maxAgeMs),
            level = level.evaluateStaleness(nowMs, maxAgeMs),
            currentHp = currentHp.evaluateStaleness(nowMs, maxAgeMs),
            maxHp = maxHp.evaluateStaleness(nowMs, maxAgeMs),
            status = status.evaluateStaleness(nowMs, maxAgeMs),
            heldItem = heldItem.evaluateStaleness(nowMs, maxAgeMs),
            ability = ability.evaluateStaleness(nowMs, maxAgeMs),
            moves = moves.map { it.evaluateStaleness(nowMs, maxAgeMs) },
            statStages = statStages.evaluateStaleness(nowMs, maxAgeMs)
        )

    fun copy(
        slotIndex: Int = this.slotIndex,
        species: ProvenancedValue<String> = this.species,
        level: ProvenancedValue<Int> = this.level,
        currentHp: ProvenancedValue<Int> = this.currentHp,
        maxHp: ProvenancedValue<Int> = this.maxHp,
        status: ProvenancedValue<String> = this.status,
        heldItem: ProvenancedValue<String> = this.heldItem,
        ability: ProvenancedValue<String> = this.ability,
        moves: List<ProvenancedValue<String>> = this.moves,
        statStages: ProvenancedValue<BattleStatStages> = this.statStages
    ): BattleCombatantSnapshot =
        BattleCombatantSnapshot(
            slotIndex = slotIndex,
            species = species,
            level = level,
            currentHp = currentHp,
            maxHp = maxHp,
            status = status,
            heldItem = heldItem,
            ability = ability,
            moves = moves,
            statStages = statStages
        )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BattleCombatantSnapshot) return false
        return slotIndex == other.slotIndex &&
            species == other.species &&
            level == other.level &&
            currentHp == other.currentHp &&
            maxHp == other.maxHp &&
            status == other.status &&
            heldItem == other.heldItem &&
            ability == other.ability &&
            moves == other.moves &&
            statStages == other.statStages
    }

    override fun hashCode(): Int {
        var result = slotIndex
        result = 31 * result + species.hashCode()
        result = 31 * result + level.hashCode()
        result = 31 * result + currentHp.hashCode()
        result = 31 * result + maxHp.hashCode()
        result = 31 * result + status.hashCode()
        result = 31 * result + heldItem.hashCode()
        result = 31 * result + ability.hashCode()
        result = 31 * result + moves.hashCode()
        result = 31 * result + statStages.hashCode()
        return result
    }

    override fun toString(): String =
        "BattleCombatantSnapshot(slotIndex=$slotIndex, species=$species, level=$level, " +
            "currentHp=$currentHp, maxHp=$maxHp, status=$status, heldItem=$heldItem, " +
            "ability=$ability, moves=$moves, statStages=$statStages)"
}

/**
 * Battle-wide state. Every field defaults to `UNKNOWN`.
 *
 * Immutable: the side-condition sets are defensively copied into unmodifiable sets at
 * construction. Value semantics (`equals`, `hashCode`, `toString`, `copy`) match a
 * data class with the same properties.
 *
 * @param battleFormat e.g. `"Singles"`, `"Doubles"`.
 */
class BattleFieldSnapshot(
    val battleFormat: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val weather: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val terrain: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val trickRoomActive: ProvenancedValue<Boolean> = ProvenancedValue.unknown(),
    playerSideConditions: ProvenancedValue<Set<String>> = ProvenancedValue.unknown(),
    opponentSideConditions: ProvenancedValue<Set<String>> = ProvenancedValue.unknown()
) {
    val playerSideConditions: ProvenancedValue<Set<String>> = immutableSetCopy(playerSideConditions)
    val opponentSideConditions: ProvenancedValue<Set<String>> = immutableSetCopy(opponentSideConditions)

    /**
     * Weakest provenance across **all six** fields. A source that knows a field does
     * not apply (e.g. no terrain in a Gen III ruleset) should emit an explicit
     * confirmed "none" value rather than leave it `UNKNOWN`.
     */
    fun weakestProvenance(): FieldProvenance =
        FieldProvenance.weakest(
            battleFormat.provenance,
            weather.provenance,
            terrain.provenance,
            trickRoomActive.provenance,
            playerSideConditions.provenance,
            opponentSideConditions.provenance
        )

    fun evaluateStaleness(nowMs: Long, maxAgeMs: Long): BattleFieldSnapshot =
        copy(
            battleFormat = battleFormat.evaluateStaleness(nowMs, maxAgeMs),
            weather = weather.evaluateStaleness(nowMs, maxAgeMs),
            terrain = terrain.evaluateStaleness(nowMs, maxAgeMs),
            trickRoomActive = trickRoomActive.evaluateStaleness(nowMs, maxAgeMs),
            playerSideConditions = playerSideConditions.evaluateStaleness(nowMs, maxAgeMs),
            opponentSideConditions = opponentSideConditions.evaluateStaleness(nowMs, maxAgeMs)
        )

    fun copy(
        battleFormat: ProvenancedValue<String> = this.battleFormat,
        weather: ProvenancedValue<String> = this.weather,
        terrain: ProvenancedValue<String> = this.terrain,
        trickRoomActive: ProvenancedValue<Boolean> = this.trickRoomActive,
        playerSideConditions: ProvenancedValue<Set<String>> = this.playerSideConditions,
        opponentSideConditions: ProvenancedValue<Set<String>> = this.opponentSideConditions
    ): BattleFieldSnapshot =
        BattleFieldSnapshot(
            battleFormat = battleFormat,
            weather = weather,
            terrain = terrain,
            trickRoomActive = trickRoomActive,
            playerSideConditions = playerSideConditions,
            opponentSideConditions = opponentSideConditions
        )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BattleFieldSnapshot) return false
        return battleFormat == other.battleFormat &&
            weather == other.weather &&
            terrain == other.terrain &&
            trickRoomActive == other.trickRoomActive &&
            playerSideConditions == other.playerSideConditions &&
            opponentSideConditions == other.opponentSideConditions
    }

    override fun hashCode(): Int {
        var result = battleFormat.hashCode()
        result = 31 * result + weather.hashCode()
        result = 31 * result + terrain.hashCode()
        result = 31 * result + trickRoomActive.hashCode()
        result = 31 * result + playerSideConditions.hashCode()
        result = 31 * result + opponentSideConditions.hashCode()
        return result
    }

    override fun toString(): String =
        "BattleFieldSnapshot(battleFormat=$battleFormat, weather=$weather, terrain=$terrain, " +
            "trickRoomActive=$trickRoomActive, playerSideConditions=$playerSideConditions, " +
            "opponentSideConditions=$opponentSideConditions)"
}

/**
 * Source-agnostic, immutable observation of a battle (roadmap §2.2, `F2`).
 *
 * Identity is `(sessionId, sourceKind, sequenceOrFrame, timestampMs, rulesetId,
 * packVersion)`. Ordering within a session is by [sequenceOrFrame]; see
 * [SnapshotSessionGuard] for the acceptance rules.
 *
 * An invalidated snapshot ([invalidationReason] non-null) is a tombstone marker and
 * must carry no battle data: constructing one with combatants or a non-empty
 * [fieldState] throws, so stale battle data cannot leak past an invalidation. Use
 * [invalidated] rather than `copy(invalidationReason = ...)`.
 *
 * The combatant lists are defensively copied into unmodifiable lists **before**
 * validation, so mutating the caller's list afterwards can neither change a published
 * snapshot nor smuggle data into an invalidated one. Value semantics (`equals`,
 * `hashCode`, `toString`, `copy`) match a data class with the same properties.
 *
 * [playerParty], [location] and [badges] describe the player outside the battle itself. They obey the
 * same invalidation rule, but [overallProvenance] stays a statement about the battle only.
 *
 * @property rulesetId e.g. `"gen3_vanilla"`, `"gen1_rby"`, `"champions_reg_m_d"`.
 * @property playerParty every party member; `slotIndex` is the party slot.
 * @property badges names of the badges the player holds.
 */
class VersionedBattleSnapshot(
    val sessionId: String,
    val sourceKind: ObservationSourceKind,
    val sequenceOrFrame: Long,
    val timestampMs: Long,
    val rulesetId: String,
    val packVersion: String,
    playerCombatants: List<BattleCombatantSnapshot> = emptyList(),
    opponentCombatants: List<BattleCombatantSnapshot> = emptyList(),
    val fieldState: BattleFieldSnapshot = BattleFieldSnapshot(),
    val invalidationReason: SnapshotInvalidationReason? = null,
    playerParty: List<BattleCombatantSnapshot> = emptyList(),
    val location: ProvenancedValue<String> = ProvenancedValue.unknown(),
    badges: ProvenancedValue<Set<String>> = ProvenancedValue.unknown()
) {
    val playerParty: List<BattleCombatantSnapshot> = immutableListCopy(playerParty)
    val badges: ProvenancedValue<Set<String>> = immutableSetCopy(badges)
    val playerCombatants: List<BattleCombatantSnapshot> = immutableListCopy(playerCombatants)
    val opponentCombatants: List<BattleCombatantSnapshot> = immutableListCopy(opponentCombatants)

    init {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        require(sequenceOrFrame >= 0L) { "sequenceOrFrame must be >= 0, was $sequenceOrFrame" }
        require(timestampMs >= 0L) { "timestampMs must be >= 0, was $timestampMs" }
        require(rulesetId.isNotBlank()) { "rulesetId must not be blank" }
        require(packVersion.isNotBlank()) { "packVersion must not be blank" }
        if (invalidationReason != null) {
            require(
                this.playerCombatants.isEmpty() &&
                    this.opponentCombatants.isEmpty() &&
                    fieldState == BattleFieldSnapshot() &&
                    this.playerParty.isEmpty() &&
                    location == ProvenancedValue.unknown<String>() &&
                    this.badges == ProvenancedValue.unknown<Set<String>>()
            ) { "an invalidated snapshot must not carry battle data" }
        }
    }

    val isValid: Boolean
        get() = invalidationReason == null

    /**
     * `UNKNOWN` when invalidated or when there are no combatants on either side;
     * otherwise the weakest of every combatant's
     * [BattleCombatantSnapshot.weakestProvenance] and
     * [BattleFieldSnapshot.weakestProvenance].
     */
    fun overallProvenance(): FieldProvenance {
        if (!isValid) return FieldProvenance.UNKNOWN
        val combatants = playerCombatants + opponentCombatants
        if (combatants.isEmpty()) return FieldProvenance.UNKNOWN
        return FieldProvenance.weakest(
            combatants.map { it.weakestProvenance() } + fieldState.weakestProvenance()
        )
    }

    /**
     * Returns the invalidated successor of this snapshot: same identity, no combatants,
     * empty [fieldState], [invalidationReason] set to [reason], and a strictly higher
     * sequence ([nextSequence] must be `> sequenceOrFrame`).
     */
    fun invalidated(
        reason: SnapshotInvalidationReason,
        nextSequence: Long = sequenceOrFrame + 1L,
        atTimestampMs: Long = timestampMs
    ): VersionedBattleSnapshot {
        require(nextSequence > sequenceOrFrame) {
            "nextSequence must be > $sequenceOrFrame, was $nextSequence"
        }
        return copy(
            sequenceOrFrame = nextSequence,
            timestampMs = atTimestampMs,
            playerCombatants = emptyList(),
            opponentCombatants = emptyList(),
            fieldState = BattleFieldSnapshot(),
            invalidationReason = reason,
            playerParty = emptyList(),
            location = ProvenancedValue.unknown(),
            badges = ProvenancedValue.unknown()
        )
    }

    /** Ages every combatant and field value; identity and sequence are unchanged. */
    fun evaluateStaleness(nowMs: Long, maxAgeMs: Long): VersionedBattleSnapshot {
        require(nowMs >= 0L) { "nowMs must be >= 0" }
        require(maxAgeMs >= 0L) { "maxAgeMs must be >= 0" }
        if (!isValid) return this
        return copy(
            playerCombatants = playerCombatants.map { it.evaluateStaleness(nowMs, maxAgeMs) },
            opponentCombatants = opponentCombatants.map { it.evaluateStaleness(nowMs, maxAgeMs) },
            fieldState = fieldState.evaluateStaleness(nowMs, maxAgeMs),
            playerParty = playerParty.map { it.evaluateStaleness(nowMs, maxAgeMs) },
            location = location.evaluateStaleness(nowMs, maxAgeMs),
            badges = badges.evaluateStaleness(nowMs, maxAgeMs)
        )
    }

    fun copy(
        sessionId: String = this.sessionId,
        sourceKind: ObservationSourceKind = this.sourceKind,
        sequenceOrFrame: Long = this.sequenceOrFrame,
        timestampMs: Long = this.timestampMs,
        rulesetId: String = this.rulesetId,
        packVersion: String = this.packVersion,
        playerCombatants: List<BattleCombatantSnapshot> = this.playerCombatants,
        opponentCombatants: List<BattleCombatantSnapshot> = this.opponentCombatants,
        fieldState: BattleFieldSnapshot = this.fieldState,
        invalidationReason: SnapshotInvalidationReason? = this.invalidationReason,
        playerParty: List<BattleCombatantSnapshot> = this.playerParty,
        location: ProvenancedValue<String> = this.location,
        badges: ProvenancedValue<Set<String>> = this.badges
    ): VersionedBattleSnapshot =
        VersionedBattleSnapshot(
            sessionId = sessionId,
            sourceKind = sourceKind,
            sequenceOrFrame = sequenceOrFrame,
            timestampMs = timestampMs,
            rulesetId = rulesetId,
            packVersion = packVersion,
            playerCombatants = playerCombatants,
            opponentCombatants = opponentCombatants,
            fieldState = fieldState,
            invalidationReason = invalidationReason,
            playerParty = playerParty,
            location = location,
            badges = badges
        )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VersionedBattleSnapshot) return false
        return sessionId == other.sessionId &&
            sourceKind == other.sourceKind &&
            sequenceOrFrame == other.sequenceOrFrame &&
            timestampMs == other.timestampMs &&
            rulesetId == other.rulesetId &&
            packVersion == other.packVersion &&
            playerCombatants == other.playerCombatants &&
            opponentCombatants == other.opponentCombatants &&
            fieldState == other.fieldState &&
            invalidationReason == other.invalidationReason &&
            playerParty == other.playerParty &&
            location == other.location &&
            badges == other.badges
    }

    override fun hashCode(): Int {
        var result = sessionId.hashCode()
        result = 31 * result + sourceKind.hashCode()
        result = 31 * result + sequenceOrFrame.hashCode()
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + rulesetId.hashCode()
        result = 31 * result + packVersion.hashCode()
        result = 31 * result + playerCombatants.hashCode()
        result = 31 * result + opponentCombatants.hashCode()
        result = 31 * result + fieldState.hashCode()
        result = 31 * result + (invalidationReason?.hashCode() ?: 0)
        result = 31 * result + playerParty.hashCode()
        result = 31 * result + location.hashCode()
        result = 31 * result + badges.hashCode()
        return result
    }

    override fun toString(): String =
        "VersionedBattleSnapshot(sessionId=$sessionId, sourceKind=$sourceKind, " +
            "sequenceOrFrame=$sequenceOrFrame, timestampMs=$timestampMs, rulesetId=$rulesetId, " +
            "packVersion=$packVersion, playerCombatants=$playerCombatants, " +
            "opponentCombatants=$opponentCombatants, fieldState=$fieldState, " +
            "invalidationReason=$invalidationReason, playerParty=$playerParty, " +
            "location=$location, badges=$badges)"
}

/** API-28-safe unmodifiable snapshot of [source] (no `List.copyOf`, which needs Java 10). */
private fun <E> immutableListCopy(source: List<E>): List<E> =
    if (source.isEmpty()) emptyList() else Collections.unmodifiableList(ArrayList(source))

/** Normalizes a provenanced set into an unmodifiable, insertion-ordered copy (API-28 safe). */
private fun immutableSetCopy(source: ProvenancedValue<Set<String>>): ProvenancedValue<Set<String>> =
    source.map<Set<String>> { Collections.unmodifiableSet(LinkedHashSet(it)) }
