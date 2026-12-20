package com.dualdex.state

/**
 * Six-state provenance attached to every observed battle field (roadmap §2.2, `F2`).
 *
 * The entry names are the contract; older roadmap prose that mentions `ESTIMATED` /
 * `UNSUPPORTED` is superseded by this enum.
 *
 * ## Trust precedence
 *
 * [trustRank] orders the states from most to least trustworthy. A higher rank always
 * supersedes a lower one in [ProvenancedValue.mergeWith]:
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
 * [STALE] ranks above [CONFLICTED] on purpose: a stale value is a single coherent
 * (if old) reading, whereas a conflicted value is known to be wrong for at least one
 * source.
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
 * - [observedAtMs], when present, is `>= 0`.
 *
 * Prefer the companion factories over the raw constructor.
 *
 * @property value the observed (or, when conflicted, the primary/earlier) value.
 * @property observedAtMs when the value was observed, on the same clock the caller
 *   passes to [isStaleAt]; `null` means "no age information", which never ages out.
 * @property sourceDetail free-form, non-sensitive description of where the value came from.
 * @property conflictingValue the disagreeing candidate when [provenance] is `CONFLICTED`.
 */
data class ProvenancedValue<T : Any>(
    val value: T?,
    val provenance: FieldProvenance,
    val observedAtMs: Long? = null,
    val sourceDetail: String? = null,
    val conflictingValue: T? = null
) {
    init {
        if (provenance == FieldProvenance.UNKNOWN) {
            require(value == null) { "UNKNOWN must not carry a value" }
        } else {
            require(value != null) { "$provenance requires a non-null value" }
        }
        if (provenance == FieldProvenance.CONFLICTED) {
            require(conflictingValue != null) { "CONFLICTED requires a conflictingValue" }
        } else {
            require(conflictingValue == null) { "$provenance must not carry a conflictingValue" }
        }
        require(observedAtMs == null || observedAtMs >= 0L) { "observedAtMs must be >= 0" }
    }

    /**
     * Whether this value is too old to act on at [nowMs].
     *
     * `true` if already [FieldProvenance.STALE], or if the value is actionable, has a
     * timestamp, and its age is **strictly greater** than [maxAgeMs] (an age exactly
     * equal to [maxAgeMs] is still fresh). Values without a timestamp, and
     * `UNKNOWN`/`CONFLICTED` values, are never reported stale.
     */
    fun isStaleAt(nowMs: Long, maxAgeMs: Long): Boolean {
        require(maxAgeMs >= 0L) { "maxAgeMs must be >= 0" }
        if (provenance == FieldProvenance.STALE) return true
        val observed = observedAtMs ?: return false
        return provenance.isActionable && (nowMs - observed) > maxAgeMs
    }

    /**
     * Returns this value downgraded to [FieldProvenance.STALE] if it is actionable and
     * older than [maxAgeMs] at [nowMs]; otherwise returns `this` unchanged
     * (`UNKNOWN`, `CONFLICTED`, already-`STALE` and fresh values are untouched).
     */
    fun evaluateStaleness(nowMs: Long, maxAgeMs: Long): ProvenancedValue<T> =
        if (provenance.isActionable && isStaleAt(nowMs, maxAgeMs)) {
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
     * Deterministic rules, applied in order:
     * 1. `this` is `UNKNOWN` → [incoming].
     * 2. [incoming] is `UNKNOWN` → `this`.
     * 3. Higher [FieldProvenance.trustRank] wins outright. An incoming higher-trust value
     *    therefore replaces (and clears) a prior `STALE` or `CONFLICTED` state, and a
     *    `CONFIRMED` value is never displaced by an incoming `CONFLICTED` one.
     * 4. Equal rank (i.e. same provenance):
     *    - **Same value** (for `CONFLICTED`: same value *and* same conflicting value):
     *      `this` is kept, with [observedAtMs] advanced to the later of the two
     *      timestamps. [sourceDetail] stays that of `this`.
     *    - **Different values, actionable** (`CONFIRMED`/`IMPORTED`/`INFERRED`): the
     *      result is `CONFLICTED` with `value = this.value`,
     *      `conflictingValue = incoming.value`, the later timestamp, and `this`'s
     *      [sourceDetail].
     *    - **Different values, both `STALE` or both `CONFLICTED`**: newer wins — the
     *      [incoming] value is returned only if its [observedAtMs] is strictly greater
     *      (a missing timestamp counts as oldest); on a tie, or when neither has a
     *      timestamp, `this` is kept. Two stale readings are never escalated to
     *      `CONFLICTED`, since neither is actionable anyway.
     */
    fun mergeWith(incoming: ProvenancedValue<T>): ProvenancedValue<T> {
        if (provenance == FieldProvenance.UNKNOWN) return incoming
        if (incoming.provenance == FieldProvenance.UNKNOWN) return this
        if (incoming.provenance == FieldProvenance.CONFLICTED &&
            provenance == FieldProvenance.CONFIRMED
        ) {
            return this
        }
        val thisRank = provenance.trustRank
        val incomingRank = incoming.provenance.trustRank
        if (incomingRank > thisRank) return incoming
        if (thisRank > incomingRank) return this

        val thisAt = observedAtMs
        val incomingAt = incoming.observedAtMs
        val incomingIsNewer = incomingAt != null && (thisAt == null || incomingAt > thisAt)
        val latestAt = if (incomingIsNewer) incomingAt else thisAt

        val sameData = value == incoming.value && conflictingValue == incoming.conflictingValue
        if (sameData) {
            return if (incomingIsNewer) copy(observedAtMs = latestAt) else this
        }
        if (provenance.isActionable) {
            return conflicted(
                primaryValue = checkNotNull(value),
                conflictingValue = checkNotNull(incoming.value),
                observedAtMs = latestAt,
                sourceDetail = sourceDetail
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
     * Transforms the carried value(s), preserving provenance, timestamp and detail.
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
            conflictingValue = if (conflicting == null) null else transform(conflicting)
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

        /** A disagreement: [primaryValue] is the value held first, [conflictingValue] the challenger. */
        fun <T : Any> conflicted(
            primaryValue: T,
            conflictingValue: T,
            observedAtMs: Long? = null,
            sourceDetail: String? = null
        ): ProvenancedValue<T> =
            ProvenancedValue(
                primaryValue,
                FieldProvenance.CONFLICTED,
                observedAtMs,
                sourceDetail,
                conflictingValue
            )

        fun <T : Any> unknown(sourceDetail: String? = null): ProvenancedValue<T> =
            ProvenancedValue(null, FieldProvenance.UNKNOWN, null, sourceDetail)
    }
}
