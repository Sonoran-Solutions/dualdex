package com.dualdex.state

/**
 * A source of [VersionedBattleSnapshot]s (roadmap §2.2, `F2`): the seam that lets
 * consumers observe battle state without knowing whether it came from the embedded
 * core, a manual import, or a restricted external game.
 *
 * Implementations are expected to funnel emissions through a [SnapshotSessionGuard]
 * so listeners only ever see accepted (monotonic, non-tombstoned) snapshots.
 */
interface GameStateProvider {
    val sourceKind: ObservationSourceKind

    /** Identifier of the session this provider is currently emitting for. */
    val sessionId: String

    /** Most recent accepted snapshot (possibly an invalidated one), or `null` if none yet. */
    fun latestSnapshot(): VersionedBattleSnapshot?

    /** Registers [listener] for every subsequently accepted snapshot, including invalidations. */
    fun addListener(listener: (VersionedBattleSnapshot) -> Unit)

    /** Unregisters a [listener] previously passed to [addListener] (same instance). */
    fun removeListener(listener: (VersionedBattleSnapshot) -> Unit)

    /**
     * Immediately invalidates the current battle state and notifies listeners.
     * [atSequenceOrFrame], when given, fences in-flight frames at or below it (see
     * [SnapshotSessionGuard.invalidate]).
     */
    fun invalidate(
        reason: SnapshotInvalidationReason,
        timestampMs: Long = 0L,
        atSequenceOrFrame: Long? = null
    )

    /** Disconnects the provider; no snapshots are delivered afterwards. */
    fun close()
}
