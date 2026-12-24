package com.dualdex.state

/**
 * Six-state provenance attached to every observed battle field (roadmap §2.2, `F2`).
 *
 * The entry names are the contract; older roadmap prose that mentions `ESTIMATED` /
 * `UNSUPPORTED` is superseded by this enum.
 *
 * ## Trust precedence
 *
 * [trustRank] orders the states from most to least trustworthy. Among the non-conflict
 * states a higher rank supersedes a lower one in [ProvenancedValue.mergeWith];
 * [CONFLICTED] is merged by the rank of its [ProvenancedValue.conflictOrigin] instead
 * (see [ProvenancedValue.mergeWith]):
 *
 * | State        | Rank | Meaning                                                                    |
 * |--------------|------|----------------------------------------------------------------------------|
 * | [CONFIRMED]  | 5    | Read from a verified live source (e.g. embedded verified RAM) this session |
 * | [IMPORTED]   | 4    | Supplied verbatim by the user or an import (team paste, save import)       |
 * | [INFERRED]   | 3    | Derived from other observations by rule; plausible but not directly read   |
 * | [STALE]      | 2    | Was known, but is too old (or was explicitly aged out) to act on           |
 * | [CONFLICTED] | 1    | Two equally trusted sources disagree; neither candidate can be preferred   |
 * | [UNKNOWN]    | 0    | No value at all (hidden, unread, or not modelled by the source)            |
 *
 * [STALE] ranks above [CONFLICTED] on purpose for [weakest] (uncertainty propagation):
 * a stale value is a single coherent (if old) reading, whereas a conflicted value is
 * known to be wrong for at least one source. This ordering is **not** override
 * authority: a `STALE` value never displaces a `CONFLICTED` one.
 */
enum class FieldProvenance(val trustRank: Int) {
    CONFIRMED(5),
    IMPORTED(4),
    INFERRED(3),
    STALE(2),
    CONFLICTED(1),
    UNKNOWN(0);

    /** `true` only for [CONFIRMED]: the value was read from a verified live source. */
    val isAuthoritative: Boolean
        get() = this == CONFIRMED

    /**
     * `true` for [CONFIRMED], [IMPORTED] and [INFERRED]: the value may be fed into a
     * calculation. [STALE], [CONFLICTED] and [UNKNOWN] must not be acted on silently.
     */
    val isActionable: Boolean
        get() = this == CONFIRMED || this == IMPORTED || this == INFERRED

    /**
     * `true` for [INFERRED], [STALE], [CONFLICTED] and [UNKNOWN]: consumers must surface
     * the uncertainty (badge, range, or refusal) rather than present the value as fact.
     *
     * This is deliberately **not** `!isAuthoritative`: [IMPORTED] is not authoritative
     * (it was not read live) but it is exactly what the user supplied, so it does not
     * require a caution marker. [INFERRED] is the one state that is both
     * [isActionable] and [requiresCaution].
     */
    val requiresCaution: Boolean
        get() = this == INFERRED || this == STALE || this == CONFLICTED || this == UNKNOWN

    companion object {
        /** Lowest-[trustRank] state among [states]; [UNKNOWN] when [states] is empty. */
        fun weakest(vararg states: FieldProvenance): FieldProvenance = weakest(states.asList())

        /** Lowest-[trustRank] state among [states]; [UNKNOWN] when [states] is empty. */
        fun weakest(states: Iterable<FieldProvenance>): FieldProvenance =
            states.minByOrNull { it.trustRank } ?: UNKNOWN
    }
}

/**
 * An observed value together with how much it can be trusted.
 *
 * Invariants (enforced at construction; violations throw [IllegalArgumentException]):
 * - [FieldProvenance.UNKNOWN] carries no data: [value] and [conflictingValue] are `null`.
 * - Every other state carries a non-null [value].
 * - [FieldProvenance.CONFLICTED] carries the disagreeing candidate in [conflictingValue];
 *   no other state may carry one. The two candidates are not required to differ, so
 *   that [map] with a lossy transform stays total.
 * - [FieldProvenance.CONFLICTED] carries a non-null, actionable [conflictOrigin]
 *   (`CONFIRMED`, `IMPORTED` or `INFERRED`); no other state may carry one.
 * - [observedAtMs], when present, is `>= 0`.
 *
 * Prefer the companion factories over the raw constructor.
 *
 * @property value the observed (or, when conflicted, the primary/earlier) value.
 * @property observedAtMs when the value was observed, on the same clock the caller
 *   passes to [isStaleAt]; `null` means "no age information", which never ages out.
 * @property sourceDetail free-form, non-sensitive description of where the value came from.
 * @property conflictingValue the disagreeing candidate when [provenance] is `CONFLICTED`.
 * @property conflictOrigin when [provenance] is `CONFLICTED`, the (actionable) provenance
 *   of the readings that disagreed; it decides which later observations may clear the
 *   conflict in [mergeWith].
 */
data class ProvenancedValue<T : Any>(
    val value: T?,
    val provenance: FieldProvenance,
    val observedAtMs: Long? = null,
    val sourceDetail: String? = null,
    val conflictingValue: T? = null,
    val conflictOrigin: FieldProvenance? = null
) {
    init {
        if (provenance == FieldProvenance.UNKNOWN) {
            require(value == null) { "UNKNOWN must not carry a value" }
        } else {
            require(value != null) { "$provenance requires a non-null value" }
        }
        if (provenance == FieldProvenance.CONFLICTED) {
            require(conflictingValue != null) { "CONFLICTED requires a conflictingValue" }
            require(conflictOrigin != null && conflictOrigin.isActionable) {
                "CONFLICTED requires an actionable conflictOrigin, was $conflictOrigin"
            }
        } else {
            require(conflictingValue == null) { "$provenance must not carry a conflictingValue" }
            require(conflictOrigin == null) { "$provenance must not carry a conflictOrigin" }
        }
        require(observedAtMs == null || observedAtMs >= 0L) { "observedAtMs must be >= 0" }
    }

    /**
     * Whether this value is too old to act on at [nowMs].
     *
     * `true` if already [FieldProvenance.STALE], or if the value is actionable, has a
     * timestamp, and its age is **strictly greater** than [maxAgeMs] (an age exactly
     * equal to [maxAgeMs] is still fresh). Values without a timestamp, and
     * `UNKNOWN`/`CONFLICTED` values, are never reported stale. A [nowMs] earlier than
     * [observedAtMs] is treated as fresh. Both arguments must be `>= 0`.
     */
    fun isStaleAt(nowMs: Long, maxAgeMs: Long): Boolean {
        require(nowMs >= 0L) { "nowMs must be >= 0" }
        require(maxAgeMs >= 0L) { "maxAgeMs must be >= 0" }
        if (provenance == FieldProvenance.STALE) return true
        val observed = observedAtMs ?: return false
        // nowMs > observed >= 0, so the subtraction cannot overflow.
        return provenance.isActionable && nowMs > observed && (nowMs - observed) > maxAgeMs
    }

    /**
     * Returns this value downgraded to [FieldProvenance.STALE] if it is actionable and
     * older than [maxAgeMs] at [nowMs]; otherwise returns `this` unchanged
     * (`UNKNOWN`, `CONFLICTED`, already-`STALE` and fresh values are untouched).
     */
    fun evaluateStaleness(nowMs: Long, maxAgeMs: Long): ProvenancedValue<T> =
        if (isStaleAt(nowMs, maxAgeMs) && provenance.isActionable) {
            copy(provenance = FieldProvenance.STALE)
        } else {
            this
        }

    /**
     * Unconditionally ages an actionable value to [FieldProvenance.STALE].
     * `UNKNOWN` stays `UNKNOWN`, `CONFLICTED` stays `CONFLICTED` (a conflict must be
     * resolved, not aged away), and `STALE` is returned as-is.
     */
    fun markStale(): ProvenancedValue<T> =
        if (provenance.isActionable) copy(provenance = FieldProvenance.STALE) else this

    /**
     * Combines this (current) value with a newly [incoming] observation of the same field.
     *
     * "Newer" below means [incoming]'s [observedAtMs] is strictly greater (a missing
     * timestamp counts as oldest); ties keep `this`. Where `this` is kept but [incoming]
     * is newer, [observedAtMs] is advanced to the later timestamp. [sourceDetail] always
     * stays that of whichever value is returned.
     *
     * Deterministic rules, applied in order:
     * 1. `this` is `UNKNOWN` → [incoming].
     * 2. [incoming] is `UNKNOWN` → `this`.
     * 3. `this` is `CONFLICTED` (origin `O` = [conflictOrigin]):
     *    - [incoming] `CONFLICTED` with origin `O'`: higher-ranked origin wins; on equal
     *      origin, same candidates keep `this` (timestamp advanced), different candidates
     *      → newer wins.
     *    - [incoming] `STALE` → `this` (a conflict is never aged away).
     *    - [incoming] actionable and ranked **above** `O` → [incoming] (clears the conflict,
     *      e.g. `CONFIRMED` resolving an `IMPORTED` disagreement).
     *    - [incoming] actionable and ranked **equal to or below** `O` → stays `CONFLICTED`
     *      (`this`, timestamp advanced when equal-rank and newer). A third equally trusted
     *      reading therefore never collapses a conflict back to a single value.
     * 4. [incoming] is `CONFLICTED` (origin `O'`) and `this` is not:
     *    - `this` actionable and ranked above `O'` → `this`.
     *    - otherwise (`this` is `STALE`, or ranked equal to or below `O'`) → [incoming].
     * 5. Neither side is `UNKNOWN` or `CONFLICTED`: higher [FieldProvenance.trustRank]
     *    wins outright (`CONFIRMED > IMPORTED > INFERRED > STALE`). On equal rank:
     *    - **Same value**: `this`, timestamp advanced.
     *    - **Different values, actionable**: `CONFLICTED` with `value = this.value`,
     *      `conflictingValue = incoming.value`, `conflictOrigin = provenance`, the later
     *      timestamp, and `this`'s [sourceDetail].
     *    - **Different values, both `STALE`**: newer wins. Two stale readings are never
     *      escalated to `CONFLICTED`, since neither is actionable anyway.
     */
    fun mergeWith(incoming: ProvenancedValue<T>): ProvenancedValue<T> {
        if (provenance == FieldProvenance.UNKNOWN) return incoming
        if (incoming.provenance == FieldProvenance.UNKNOWN) return this

        val thisAt = observedAtMs
        val incomingAt = incoming.observedAtMs
        val incomingIsNewer = incomingAt != null && (thisAt == null || incomingAt > thisAt)
        fun keepThisAdvanced(): ProvenancedValue<T> =
            if (incomingIsNewer) copy(observedAtMs = incomingAt) else this

        if (provenance == FieldProvenance.CONFLICTED) {
            val origin = checkNotNull(conflictOrigin)
            if (incoming.provenance == FieldProvenance.CONFLICTED) {
                val incomingOrigin = checkNotNull(incoming.conflictOrigin)
                return when {
                    incomingOrigin.trustRank > origin.trustRank -> incoming
                    incomingOrigin.trustRank < origin.trustRank -> this
                    value == incoming.value && conflictingValue == incoming.conflictingValue ->
                        keepThisAdvanced()
                    incomingIsNewer -> incoming
                    else -> this
                }
            }
            if (!incoming.provenance.isActionable) return this
            val incomingRank = incoming.provenance.trustRank
            return when {
                incomingRank > origin.trustRank -> incoming
                incomingRank == origin.trustRank -> keepThisAdvanced()
                else -> this
            }
        }

        if (incoming.provenance == FieldProvenance.CONFLICTED) {
            val incomingOrigin = checkNotNull(incoming.conflictOrigin)
            return if (provenance.isActionable && provenance.trustRank > incomingOrigin.trustRank) {
                this
            } else {
                incoming
            }
        }

        val thisRank = provenance.trustRank
        val incomingRank = incoming.provenance.trustRank
        if (incomingRank > thisRank) return incoming
        if (thisRank > incomingRank) return this

        if (value == incoming.value) return keepThisAdvanced()
        if (provenance.isActionable) {
            return conflicted(
                primaryValue = checkNotNull(value),
                conflictingValue = checkNotNull(incoming.value),
                observedAtMs = if (incomingIsNewer) incomingAt else thisAt,
                sourceDetail = sourceDetail,
                conflictOrigin = provenance
            )
        }
        return if (incomingIsNewer) incoming else this
    }

    /**
     * Replaces this value with an explicitly [chosenValue], clearing any conflict.
     *
     * [provenance] must be actionable (default `CONFIRMED`). Intended for `CONFLICTED`
     * values, but valid on any state (e.g. a user overriding a `STALE` reading); the
     * chosen value need not be one of the two candidates.
     */
    fun resolveConflict(
        chosenValue: T,
        provenance: FieldProvenance = FieldProvenance.CONFIRMED,
        observedAtMs: Long? = this.observedAtMs,
        sourceDetail: String? = this.sourceDetail
    ): ProvenancedValue<T> {
        require(provenance.isActionable) { "resolved provenance must be actionable, was $provenance" }
        return ProvenancedValue(chosenValue, provenance, observedAtMs, sourceDetail)
    }

    /**
     * Transforms the carried value(s), preserving provenance, timestamp, detail and
     * [conflictOrigin].
     * `UNKNOWN` maps to `UNKNOWN` without invoking [transform]; a `CONFLICTED` value's
     * [conflictingValue] is transformed too.
     */
    fun <R : Any> map(transform: (T) -> R): ProvenancedValue<R> {
        val current = value
        val conflicting = conflictingValue
        return ProvenancedValue(
            value = if (current == null) null else transform(current),
            provenance = provenance,
            observedAtMs = observedAtMs,
            sourceDetail = sourceDetail,
            conflictingValue = if (conflicting == null) null else transform(conflicting),
            conflictOrigin = conflictOrigin
        )
    }

    companion object {
        fun <T : Any> confirmed(
            value: T,
            observedAtMs: Long? = null,
            sourceDetail: String? = null
        ): ProvenancedValue<T> =
            ProvenancedValue(value, FieldProvenance.CONFIRMED, observedAtMs, sourceDetail)

        fun <T : Any> imported(
            value: T,
            observedAtMs: Long? = null,
            sourceDetail: String? = null
        ): ProvenancedValue<T> =
            ProvenancedValue(value, FieldProvenance.IMPORTED, observedAtMs, sourceDetail)

        fun <T : Any> inferred(
            value: T,
            observedAtMs: Long? = null,
            sourceDetail: String? = null
        ): ProvenancedValue<T> =
            ProvenancedValue(value, FieldProvenance.INFERRED, observedAtMs, sourceDetail)

        fun <T : Any> stale(
            value: T,
            observedAtMs: Long? = null,
            sourceDetail: String? = null
        ): ProvenancedValue<T> =
            ProvenancedValue(value, FieldProvenance.STALE, observedAtMs, sourceDetail)

        /**
         * A disagreement: [primaryValue] is the value held first, [conflictingValue] the
         * challenger, and [conflictOrigin] the (actionable) provenance of the readings that
         * disagreed. The default `INFERRED` is the weakest origin, so any `IMPORTED` or
         * `CONFIRMED` observation can clear it.
         */
        fun <T : Any> conflicted(
            primaryValue: T,
            conflictingValue: T,
            observedAtMs: Long? = null,
            sourceDetail: String? = null,
            conflictOrigin: FieldProvenance = FieldProvenance.INFERRED
        ): ProvenancedValue<T> =
            ProvenancedValue(
                primaryValue,
                FieldProvenance.CONFLICTED,
                observedAtMs,
                sourceDetail,
                conflictingValue,
                conflictOrigin
            )

        fun <T : Any> unknown(sourceDetail: String? = null): ProvenancedValue<T> =
            ProvenancedValue(null, FieldProvenance.UNKNOWN, null, sourceDetail)
    }
}
