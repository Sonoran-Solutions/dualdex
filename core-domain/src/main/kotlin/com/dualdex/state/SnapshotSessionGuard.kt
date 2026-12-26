package com.dualdex.state

/** Why [SnapshotSessionGuard.offer] refused a snapshot. */
enum class RejectionReason {
    /** Sequence is not strictly greater than the last accepted one for the session. */
    NON_MONOTONIC_SEQUENCE,

    /** The snapshot belongs to the current session, which was terminally invalidated. */
    SESSION_INVALIDATED,

    /** The snapshot tries to revive an earlier session that was closed or replaced. */
    TOMBSTONED_SESSION
}

/** Outcome of [SnapshotSessionGuard.offer]. */
sealed class GuardDecision {
    /**
     * @property replacedSessionId the previously current session when this snapshot
     *   started a new one, else `null`.
     */
    data class Accepted(
        val snapshot: VersionedBattleSnapshot,
        val replacedSessionId: String? = null
    ) : GuardDecision()

    data class Rejected(
        val reason: RejectionReason,
        val snapshot: VersionedBattleSnapshot
    ) : GuardDecision()
}

/**
 * Thread-safe gatekeeper between a snapshot source and its consumers. Every public
 * method synchronizes on the guard.
 *
 * Rules:
 * 1. **Monotonic sequences.** Within a session a snapshot is accepted only if its
 *    `sequenceOrFrame` is strictly greater than the last accepted one (invalidations
 *    issued through [invalidate] consume a sequence number too, and an explicit
 *    `atSequenceOrFrame` fence raises the floor further). Duplicates and regressions
 *    are rejected and leave the guard untouched.
 * 2. **Immediate invalidation.** [invalidate] replaces the current snapshot with its
 *    data-free [VersionedBattleSnapshot.invalidated] successor.
 * 3. **Terminal reasons tombstone the session.** `ROM_RESET`, `PROVIDER_DISCONNECT`
 *    and `SESSION_SWITCH` close the current `sessionId` for good: later snapshots for
 *    it — including in-flight frames with higher sequences — are rejected, and later
 *    [invalidate] calls for it are no-ops that return `null` (the terminal state is
 *    immutable). This also applies when the session was declared with [startSession]
 *    (or the constructor) but no snapshot has been accepted yet. The non-terminal
 *    reasons (`BATTLE_EXIT`, `TITLE_TRANSITION`, `MANUAL_CLEAR`) keep the session
 *    alive; [currentValidSnapshot] stays `null` until a valid snapshot with a strictly
 *    higher sequence arrives.
 * 4. **Session switching.** A snapshot with a different, never-tombstoned `sessionId`
 *    (or an explicit [startSession]) starts a new session. The replaced session is
 *    tombstoned so its late frames cannot switch the guard back.
 *
 * A snapshot that arrives already invalidated is subject to the same rules; when
 * accepted it clears the valid state, and a terminal reason tombstones its session.
 *
 * Tombstones are bounded: at most [maxTombstones] session ids are remembered, and the
 * eldest one is forgotten first. The active session's own tombstone is never evicted,
 * so a terminally closed current session cannot be revived by eviction.
 *
 * @param initialSessionId optional session to start in (equivalent to calling
 *   [startSession] on a fresh guard); must not be blank.
 * @param maxTombstones upper bound on remembered tombstones; must be `>= 1`.
 */
class SnapshotSessionGuard(
    initialSessionId: String? = null,
    private val maxTombstones: Int = DEFAULT_MAX_TOMBSTONES
) {
    private var latest: VersionedBattleSnapshot? = null
    private var activeSessionId: String? = null
    private var lastSequence: Long = -1L
    private val tombstones = LinkedHashSet<String>()

    init {
        require(maxTombstones >= 1) { "maxTombstones must be >= 1, was $maxTombstones" }
        if (initialSessionId != null) {
            require(initialSessionId.isNotBlank()) { "initialSessionId must not be blank" }
            activeSessionId = initialSessionId
        }
    }

    /** Offers [snapshot] to the guard; see the class documentation for the rules. */
    @Synchronized
    fun offer(snapshot: VersionedBattleSnapshot): GuardDecision {
        val incomingSession = snapshot.sessionId
        val active = activeSessionId
        if (incomingSession in tombstones) {
            val reason = if (incomingSession == active) {
                RejectionReason.SESSION_INVALIDATED
            } else {
                RejectionReason.TOMBSTONED_SESSION
            }
            return GuardDecision.Rejected(reason, snapshot)
        }

        var replaced: String? = null
        if (active != null) {
            if (incomingSession == active) {
                if (snapshot.sequenceOrFrame <= lastSequence) {
                    return GuardDecision.Rejected(RejectionReason.NON_MONOTONIC_SEQUENCE, snapshot)
                }
            } else {
                replaced = active
            }
        }

        activeSessionId = incomingSession
        if (replaced != null) addTombstone(replaced)
        lastSequence = snapshot.sequenceOrFrame
        latest = snapshot
        val reason = snapshot.invalidationReason
        if (reason != null && isTerminal(reason)) {
            addTombstone(incomingSession)
        }
        return GuardDecision.Accepted(snapshot, replaced)
    }

    /**
     * Explicitly starts (or re-affirms) [sessionId] as the active session, before any of
     * its snapshots arrive. Idempotent when [sessionId] is already active. When another
     * session is active it is tombstoned, the current snapshot is cleared, and the
     * sequence floor is reset so the new session's first snapshot may use any sequence.
     *
     * @throws IllegalArgumentException if [sessionId] is blank.
     * @throws IllegalStateException if [sessionId] is tombstoned (a closed or replaced
     *   session can never be restarted).
     */
    @Synchronized
    fun startSession(sessionId: String) {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        check(sessionId !in tombstones) { "session $sessionId is tombstoned" }
        val active = activeSessionId
        if (active == sessionId) return
        activeSessionId = sessionId
        if (active != null) addTombstone(active)
        latest = null
        lastSequence = -1L
    }

    /**
     * Tombstones [sessionId] so its snapshots are rejected from now on. Tombstoning the
     * active session closes it: [currentValidSnapshot] returns `null` and [invalidate]
     * becomes a no-op, while [currentSnapshot] keeps returning the last accepted
     * snapshot unchanged (no synthetic invalidation is emitted).
     *
     * @throws IllegalArgumentException if [sessionId] is blank.
     */
    @Synchronized
    fun tombstoneSession(sessionId: String) {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        addTombstone(sessionId)
    }

    /**
     * Invalidates the current battle state right now.
     *
     * - If the active session is tombstoned, nothing changes and `null` is returned.
     * - If no snapshot has been accepted yet, `null` is returned; but a terminal
     *   [reason] still tombstones the active session (if any), and a non-terminal one
     *   with [atSequenceOrFrame] raises the sequence floor so in-flight frames at or
     *   below it are rejected.
     * - Otherwise returns the invalidated snapshot (no battle data), which also becomes
     *   [currentSnapshot]. Its sequence is the larger of the current sequence `+ 1` and
     *   [atSequenceOrFrame]; its timestamp is [timestampMs], but never earlier than the
     *   snapshot it replaces. Terminal reasons (see class documentation) tombstone the
     *   session.
     *
     * With [expectedSessionId] only that session can be affected, checked in the same step as the
     * invalidation, so a session that replaced it in the meantime is left alone. When another session is
     * active, a terminal [reason] still closes the expected one for good and `null` is returned. When no
     * session is active yet, the expected one becomes active first, which keeps it (and any fence) alive
     * through a non-terminal invalidation that arrives before its first snapshot.
     *
     * @param atSequenceOrFrame optional fence: the source's sequence/frame at which the
     *   invalidation happened; must be `>= 0` when given.
     * @param expectedSessionId the only session the caller means; `null` means whichever is active.
     */
    @Synchronized
    fun invalidate(
        reason: SnapshotInvalidationReason,
        timestampMs: Long,
        atSequenceOrFrame: Long? = null,
        expectedSessionId: String? = null
    ): VersionedBattleSnapshot? {
        require(timestampMs >= 0L) { "timestampMs must be >= 0, was $timestampMs" }
        require(atSequenceOrFrame == null || atSequenceOrFrame >= 0L) {
            "atSequenceOrFrame must be >= 0, was $atSequenceOrFrame"
        }
        if (expectedSessionId != null && expectedSessionId != activeSessionId) {
            if (activeSessionId != null) {
                if (isTerminal(reason)) addTombstone(expectedSessionId)
                return null
            }
            activeSessionId = expectedSessionId
        }
        val active = activeSessionId
        if (active != null && active in tombstones) return null

        val current = latest
        if (current == null) {
            if (active != null) {
                if (isTerminal(reason)) {
                    addTombstone(active)
                } else if (atSequenceOrFrame != null) {
                    lastSequence = maxOf(lastSequence, atSequenceOrFrame)
                }
            }
            return null
        }

        val bumped = current.sequenceOrFrame + 1L
        val nextSequence = maxOf(bumped, atSequenceOrFrame ?: bumped)
        val invalidated = current.invalidated(
            reason = reason,
            nextSequence = nextSequence,
            atTimestampMs = maxOf(timestampMs, current.timestampMs)
        )
        latest = invalidated
        lastSequence = nextSequence
        if (isTerminal(reason)) {
            addTombstone(invalidated.sessionId)
        }
        return invalidated
    }

    fun onRomReset(timestampMs: Long, atSequenceOrFrame: Long? = null): VersionedBattleSnapshot? =
        invalidate(SnapshotInvalidationReason.ROM_RESET, timestampMs, atSequenceOrFrame)

    fun onTitleTransition(timestampMs: Long, atSequenceOrFrame: Long? = null): VersionedBattleSnapshot? =
        invalidate(SnapshotInvalidationReason.TITLE_TRANSITION, timestampMs, atSequenceOrFrame)

    fun onBattleExit(timestampMs: Long, atSequenceOrFrame: Long? = null): VersionedBattleSnapshot? =
        invalidate(SnapshotInvalidationReason.BATTLE_EXIT, timestampMs, atSequenceOrFrame)

    fun onProviderDisconnect(timestampMs: Long, atSequenceOrFrame: Long? = null): VersionedBattleSnapshot? =
        invalidate(SnapshotInvalidationReason.PROVIDER_DISCONNECT, timestampMs, atSequenceOrFrame)

    /** Latest accepted snapshot, valid or invalidated; `null` if none was ever accepted. */
    @Synchronized
    fun currentSnapshot(): VersionedBattleSnapshot? = latest

    /**
     * Latest accepted snapshot if it is still valid and its session is not tombstoned,
     * else `null`.
     */
    @Synchronized
    fun currentValidSnapshot(): VersionedBattleSnapshot? {
        val active = activeSessionId
        if (active != null && active in tombstones) return null
        val current = latest ?: return null
        return if (current.isValid) current else null
    }

    /**
     * Like [currentValidSnapshot], but the returned copy has staleness evaluated at
     * [nowMs] against [maxAgeMs] (both `>= 0`); the stored snapshot is not modified.
     */
    @Synchronized
    fun currentValidSnapshot(nowMs: Long, maxAgeMs: Long): VersionedBattleSnapshot? {
        require(nowMs >= 0L) { "nowMs must be >= 0, was $nowMs" }
        require(maxAgeMs >= 0L) { "maxAgeMs must be >= 0, was $maxAgeMs" }
        return currentValidSnapshot()?.evaluateStaleness(nowMs, maxAgeMs)
    }

    /** Whether [sessionId] has been closed or replaced and can never be accepted again. */
    @Synchronized
    fun isTombstoned(sessionId: String): Boolean = sessionId in tombstones

    /**
     * Records [sessionId] as the most recent tombstone, then evicts the eldest entries
     * (never the active session's) until at most [maxTombstones] remain. Callers hold
     * the monitor.
     */
    private fun addTombstone(sessionId: String) {
        tombstones.remove(sessionId)
        tombstones.add(sessionId)
        val iterator = tombstones.iterator()
        while (tombstones.size > maxTombstones && iterator.hasNext()) {
            if (iterator.next() != activeSessionId) iterator.remove()
        }
    }

    private fun isTerminal(reason: SnapshotInvalidationReason): Boolean =
        reason == SnapshotInvalidationReason.ROM_RESET ||
            reason == SnapshotInvalidationReason.PROVIDER_DISCONNECT ||
            reason == SnapshotInvalidationReason.SESSION_SWITCH

    companion object {
        /** Default bound on remembered tombstones. */
        const val DEFAULT_MAX_TOMBSTONES: Int = 512
    }
}
