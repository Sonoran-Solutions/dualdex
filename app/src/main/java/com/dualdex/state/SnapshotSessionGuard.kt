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
 * Thread-safe gatekeeper between a snapshot source and its consumers.
 *
 * Rules:
 * 1. **Monotonic sequences.** Within a session a snapshot is accepted only if its
 *    `sequenceOrFrame` is strictly greater than the last accepted one (invalidations
 *    issued through [invalidate] consume a sequence number too). Duplicates and
 *    regressions are rejected and leave the guard untouched.
 * 2. **Immediate invalidation.** [invalidate] replaces the current snapshot with its
 *    data-free [VersionedBattleSnapshot.invalidated] successor.
 * 3. **Terminal reasons tombstone the session.** `ROM_RESET`, `PROVIDER_DISCONNECT`
 *    and `SESSION_SWITCH` close the current `sessionId` for good: later snapshots for
 *    it — including in-flight frames with higher sequences — are rejected. The
 *    non-terminal reasons (`BATTLE_EXIT`, `TITLE_TRANSITION`, `MANUAL_CLEAR`) keep the
 *    session alive; [currentValidSnapshot] stays `null` until a valid snapshot with a
 *    strictly higher sequence arrives.
 * 4. **Session switching.** A snapshot with a different, never-tombstoned `sessionId`
 *    starts a new session whose sequence floor is that snapshot's sequence. The
 *    replaced session is tombstoned so its late frames cannot switch the guard back.
 *
 * A snapshot that arrives already invalidated is subject to the same rules; when
 * accepted it clears the valid state, and a terminal reason tombstones its session.
 *
 * Tombstones are kept for the guard's lifetime (one short string per ended session).
 */
class SnapshotSessionGuard {
    private var latest: VersionedBattleSnapshot? = null
    private var activeSessionId: String? = null
    private var lastSequence: Long = -1L
    private val tombstones = HashSet<String>()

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
                tombstones.add(active)
                replaced = active
            }
        }

        activeSessionId = incomingSession
        lastSequence = snapshot.sequenceOrFrame
        latest = snapshot
        val reason = snapshot.invalidationReason
        if (reason != null && isTerminal(reason)) {
            tombstones.add(incomingSession)
        }
        return GuardDecision.Accepted(snapshot, replaced)
    }

    /**
     * Invalidates the current battle state right now.
     *
     * Returns the invalidated snapshot (sequence bumped by one, no battle data), which
     * also becomes [currentSnapshot]; or `null` if no snapshot was ever accepted. The
     * result's timestamp is [timestampMs], but never earlier than the snapshot it
     * replaces. Terminal reasons (see class documentation) tombstone the session.
     */
    @Synchronized
    fun invalidate(reason: SnapshotInvalidationReason, timestampMs: Long): VersionedBattleSnapshot? {
        require(timestampMs >= 0L) { "timestampMs must be >= 0, was $timestampMs" }
        val current = latest ?: return null
        val invalidated = current.invalidated(
            reason = reason,
            atTimestampMs = maxOf(timestampMs, current.timestampMs)
        )
        latest = invalidated
        lastSequence = invalidated.sequenceOrFrame
        if (isTerminal(reason)) {
            tombstones.add(invalidated.sessionId)
        }
        return invalidated
    }

    fun onRomReset(timestampMs: Long): VersionedBattleSnapshot? =
        invalidate(SnapshotInvalidationReason.ROM_RESET, timestampMs)

    fun onTitleTransition(timestampMs: Long): VersionedBattleSnapshot? =
        invalidate(SnapshotInvalidationReason.TITLE_TRANSITION, timestampMs)

    fun onBattleExit(timestampMs: Long): VersionedBattleSnapshot? =
        invalidate(SnapshotInvalidationReason.BATTLE_EXIT, timestampMs)

    fun onProviderDisconnect(timestampMs: Long): VersionedBattleSnapshot? =
        invalidate(SnapshotInvalidationReason.PROVIDER_DISCONNECT, timestampMs)

    /** Latest accepted snapshot, valid or invalidated; `null` if none was ever accepted. */
    @Synchronized
    fun currentSnapshot(): VersionedBattleSnapshot? = latest

    /**
     * Latest accepted snapshot if it is still valid, else `null`. When both [nowMs] and
     * [maxAgeMs] are supplied the returned copy has staleness evaluated; the stored
     * snapshot is not modified.
     */
    @Synchronized
    fun currentValidSnapshot(nowMs: Long? = null, maxAgeMs: Long? = null): VersionedBattleSnapshot? {
        val current = latest ?: return null
        if (!current.isValid) return null
        return if (nowMs != null && maxAgeMs != null) {
            current.evaluateStaleness(nowMs, maxAgeMs)
        } else {
            current
        }
    }

    /** Whether [sessionId] has been closed or replaced and can never be accepted again. */
    @Synchronized
    fun isTombstoned(sessionId: String): Boolean = sessionId in tombstones

    private fun isTerminal(reason: SnapshotInvalidationReason): Boolean =
        reason == SnapshotInvalidationReason.ROM_RESET ||
            reason == SnapshotInvalidationReason.PROVIDER_DISCONNECT ||
            reason == SnapshotInvalidationReason.SESSION_SWITCH
}
