package com.dualdex.state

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
 */
data class BattleCombatantSnapshot(
    val slotIndex: Int,
    val species: ProvenancedValue<String>,
    val level: ProvenancedValue<Int>,
    val currentHp: ProvenancedValue<Int>,
    val maxHp: ProvenancedValue<Int>,
    val status: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val heldItem: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val ability: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val moves: List<ProvenancedValue<String>> = emptyList(),
    val statStages: ProvenancedValue<BattleStatStages> = ProvenancedValue.unknown()
) {
    init {
        require(slotIndex >= 0) { "slotIndex must be >= 0, was $slotIndex" }
    }

    /**
     * Weakest provenance across the core fields ([species], [level], [currentHp],
     * [maxHp]) and every entry of [moves].
     *
     * The optional fields ([status], [heldItem], [ability], [statStages]) are
     * intentionally excluded: `UNKNOWN` is their normal state for hidden opponent
     * information, and including them would collapse almost every combatant to
     * `UNKNOWN`. Consumers that need them must inspect those fields directly.
     */
    fun weakestProvenance(): FieldProvenance =
        FieldProvenance.weakest(
            listOf(species.provenance, level.provenance, currentHp.provenance, maxHp.provenance) +
                moves.map { it.provenance }
        )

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
}

/** Battle-wide state. Every field defaults to `UNKNOWN`. */
data class BattleFieldSnapshot(
    /** e.g. `"Singles"`, `"Doubles"`. */
    val battleFormat: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val weather: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val terrain: ProvenancedValue<String> = ProvenancedValue.unknown(),
    val trickRoomActive: ProvenancedValue<Boolean> = ProvenancedValue.unknown(),
    val playerSideConditions: ProvenancedValue<Set<String>> = ProvenancedValue.unknown(),
    val opponentSideConditions: ProvenancedValue<Set<String>> = ProvenancedValue.unknown()
) {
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
 * @property rulesetId e.g. `"gen3_vanilla"`, `"gen1_rby"`, `"champions_reg_m_d"`.
 */
data class VersionedBattleSnapshot(
    val sessionId: String,
    val sourceKind: ObservationSourceKind,
    val sequenceOrFrame: Long,
    val timestampMs: Long,
    val rulesetId: String,
    val packVersion: String,
    val playerCombatants: List<BattleCombatantSnapshot> = emptyList(),
    val opponentCombatants: List<BattleCombatantSnapshot> = emptyList(),
    val fieldState: BattleFieldSnapshot = BattleFieldSnapshot(),
    val invalidationReason: SnapshotInvalidationReason? = null
) {
    init {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        require(sequenceOrFrame >= 0L) { "sequenceOrFrame must be >= 0, was $sequenceOrFrame" }
        require(timestampMs >= 0L) { "timestampMs must be >= 0, was $timestampMs" }
        require(rulesetId.isNotBlank()) { "rulesetId must not be blank" }
        require(packVersion.isNotBlank()) { "packVersion must not be blank" }
        if (invalidationReason != null) {
            require(
                playerCombatants.isEmpty() &&
                    opponentCombatants.isEmpty() &&
                    fieldState == BattleFieldSnapshot()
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
            invalidationReason = reason
        )
    }

    /** Ages every combatant and field value; identity and sequence are unchanged. */
    fun evaluateStaleness(nowMs: Long, maxAgeMs: Long): VersionedBattleSnapshot {
        require(maxAgeMs >= 0L) { "maxAgeMs must be >= 0" }
        if (!isValid) return this
        return copy(
            playerCombatants = playerCombatants.map { it.evaluateStaleness(nowMs, maxAgeMs) },
            opponentCombatants = opponentCombatants.map { it.evaluateStaleness(nowMs, maxAgeMs) },
            fieldState = fieldState.evaluateStaleness(nowMs, maxAgeMs)
        )
    }
}
