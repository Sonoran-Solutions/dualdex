package com.dualdex.nuzlocke

import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Single-threaded serialized persistence queue for [NuzlockeRunState] snapshots.
 *
 * Guarantees:
 * - One shared instance per canonical store directory so recreated ViewModels serialize cleanly.
 * - Writes execute off the UI thread in FIFO order on one dedicated daemon worker thread.
 * - Per-ROM monotonic revisions prevent older snapshots from ever overwriting newer ones.
 * - Switching ROMs never cancels or drops pending writes for previous ROMs.
 * - Failed snapshots and failure errors are retained per canonical SHA-256 until a newer
 *   revision for that ROM succeeds.
 * - [replaceForRestore] is the only thing that discards writes: a restored run supersedes every
 *   revision enqueued before it, and starts a new restore epoch that refuses later writes still
 *   based on the replaced run. While it runs, writes for that ROM are refused, never accepted and
 *   then dropped.
 */
internal class NuzlockeWriteQueue {

    private data class WriteRequest(
        val store: NuzlockeStore,
        val romSha256: String,
        val revision: Long,
        val state: NuzlockeRunState,
        val onComplete: (String, Long, Result<Unit>) -> Unit
    )

    private data class StateSnapshot(
        val revision: Long,
        val state: NuzlockeRunState
    )

    private data class ErrorSnapshot(
        val revision: Long,
        val message: String
    )

    private val queueLock = ReentrantLock()
    private val idleCondition = queueLock.newCondition()
    private val pendingQueue = ArrayDeque<WriteRequest>()
    private val highestEnqueuedRevisionByRom = HashMap<String, Long>()
    private val lastAttemptedRevisionByRom = HashMap<String, Long>()
    private val lastCompletedRevisionByRom = HashMap<String, Long>()
    private val latestStateByRom = HashMap<String, StateSnapshot>()
    private val lastErrorByRom = HashMap<String, ErrorSnapshot>()
    private val supersededRevisionByRom = HashMap<String, Long>()
    private val restoreEpochByRom = HashMap<String, Long>()

    /** ROMs whose run [replaceForRestore] is replacing right now. */
    private val restoringRoms = HashSet<String>()
    private var writing = false

    /**
     * One lock per ROM, held while that ROM's file is written. Always taken before [queueLock],
     * and never held while callbacks run, so a restore cannot deadlock with a listener.
     */
    private val fileLocks = ConcurrentHashMap<String, ReentrantLock>()

    private val listenersLock = Any()
    private val listeners = ArrayList<WeakReference<(String, Long, Result<Unit>) -> Unit>>()

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DualDex-NuzlockeIO").apply { isDaemon = true }
    }

    /**
     * Registers a listener notified outside [queueLock] whenever any write on this queue completes,
     * before [awaitIdle] is unblocked. Held weakly so ViewModel instances are never leaked.
     */
    fun addWeakListener(listener: (String, Long, Result<Unit>) -> Unit) {
        synchronized(listenersLock) {
            listeners.removeAll { it.get() == null || it.get() === listener }
            listeners.add(WeakReference(listener))
        }
    }

    /**
     * Enqueues [state] for [romSha256] at [revision]. Returns `false` if [romSha256] is not a
     * canonical SHA-256, if a greater-or-equal revision was already enqueued for that ROM, or while
     * a restore is replacing its run.
     */
    fun enqueue(
        store: NuzlockeStore,
        romSha256: String,
        revision: Long,
        state: NuzlockeRunState,
        onComplete: (String, Long, Result<Unit>) -> Unit = { _, _, _ -> }
    ): Boolean {
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return false
        val request = WriteRequest(store, canonical, revision, state, onComplete)
        queueLock.withLock {
            if (canonical in restoringRoms) return false
            val highest = highestEnqueuedRevisionByRom[canonical] ?: 0L
            if (revision <= highest) return false
            highestEnqueuedRevisionByRom[canonical] = revision
            latestStateByRom[canonical] = StateSnapshot(revision, state)
            pendingQueue.addLast(request)
        }
        executor.execute(::drainNext)
        return true
    }

    /**
     * Atomically allocates the next monotonic revision for [romSha256] and enqueues [state].
     * Returns null, writing nothing, if a restore is replacing the run right now or replaced it after
     * [basedOnEpoch] ([RomSnapshot.restoreEpoch] when the caller loaded it): the caller must reload.
     * It never waits for a restore, because the UI thread calls it.
     */
    fun enqueueLatest(
        store: NuzlockeStore,
        romSha256: String,
        state: NuzlockeRunState,
        basedOnEpoch: Long? = null,
        onComplete: (String, Long, Result<Unit>) -> Unit = { _, _, _ -> }
    ): Long? {
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return null
        val revision: Long
        queueLock.withLock {
            if (canonical in restoringRoms) return null
            if (basedOnEpoch != null && basedOnEpoch != (restoreEpochByRom[canonical] ?: 0L)) return null
            revision = (highestEnqueuedRevisionByRom[canonical] ?: 0L) + 1L
            val request = WriteRequest(store, canonical, revision, state, onComplete)
            highestEnqueuedRevisionByRom[canonical] = revision
            latestStateByRom[canonical] = StateSnapshot(revision, state)
            pendingQueue.addLast(request)
        }
        executor.execute(::drainNext)
        return revision
    }

    /**
     * Runs [replace] while no write for [romSha256] is in flight. It receives the newest local run
     * that never reached the disk, if any. From the moment that run is read until this returns, new
     * writes for the ROM are refused, so it really is the last one before the restore. When [replace]
     * returns true, every revision enqueued so far for that ROM (queued, waiting for the file, or
     * retained after a failure) is dropped and a new restore epoch starts. When it returns false or
     * throws, the queue is unchanged.
     */
    fun replaceForRestore(romSha256: String, replace: (unsaved: NuzlockeRunState?) -> Boolean): Boolean {
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return false
        return fileLock(canonical).withLock {
            val unsaved = queueLock.withLock {
                if (!restoringRoms.add(canonical)) return false // Called again from inside [replace].
                latestStateByRom[canonical]?.state
            }
            var replaced = false
            try {
                replaced = replace(unsaved)
            } finally {
                queueLock.withLock {
                    if (replaced) supersedeAllLocked(canonical)
                    restoringRoms.remove(canonical)
                }
            }
            replaced
        }
    }

    private fun supersedeAllLocked(canonical: String) {
        val superseded = highestEnqueuedRevisionByRom[canonical] ?: 0L
        lastAttemptedRevisionByRom[canonical] = superseded
        lastCompletedRevisionByRom[canonical] = superseded
        supersededRevisionByRom[canonical] = superseded
        restoreEpochByRom[canonical] = (restoreEpochByRom[canonical] ?: 0L) + 1L
        pendingQueue.removeAll { it.romSha256 == canonical }
        latestStateByRom.remove(canonical)
        lastErrorByRom.remove(canonical)
        if (pendingQueue.isEmpty() && !writing) idleCondition.signalAll()
    }

    private fun fileLock(canonical: String) = fileLocks.computeIfAbsent(canonical) { ReentrantLock() }

    /**
     * Returns the latest un-flushed or failed in-memory state for [romSha256], so a ROM switch
     * back or Activity recreation never silently reverts unsaved progress to stale disk data.
     */
    fun latestStateForRom(romSha256: String): NuzlockeRunState? {
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return null
        return queueLock.withLock { latestStateByRom[canonical]?.state }
    }

    /**
     * Returns the latest persistence error message for [romSha256] until a newer save succeeds.
     */
    fun lastErrorForRom(romSha256: String): String? {
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return null
        return queueLock.withLock { lastErrorByRom[canonical]?.message }
    }

    data class RomSnapshot(
        val state: NuzlockeRunState?,
        val lastError: String?,
        val lastCompletedRevision: Long,
        /** How many restores have replaced this ROM's run; see [enqueueLatest]. */
        val restoreEpoch: Long
    )

    /**
     * Atomically captures the latest retained state, persistence error, and completed revision
     * for [romSha256] under a single [queueLock] acquisition.
     */
    fun snapshotForRom(romSha256: String): RomSnapshot {
        val canonical = NuzlockeStore.canonicalSha256(romSha256)
            ?: return RomSnapshot(null, null, 0L, 0L)
        return queueLock.withLock {
            RomSnapshot(
                state = latestStateByRom[canonical]?.state,
                lastError = lastErrorByRom[canonical]?.message,
                lastCompletedRevision = lastCompletedRevisionByRom[canonical] ?: 0L,
                restoreEpoch = restoreEpochByRom[canonical] ?: 0L
            )
        }
    }

    fun lastCompletedRevisionForRom(romSha256: String): Long {
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return 0L
        return queueLock.withLock { lastCompletedRevisionByRom[canonical] ?: 0L }
    }

    fun awaitIdle(timeoutMs: Long = 5000L): Boolean {
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        queueLock.withLock {
            while (pendingQueue.isNotEmpty() || writing) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) return false
                idleCondition.awaitNanos(remainingNs)
            }
            return true
        }
    }

    private fun drainNext() {
        val req = queueLock.withLock {
            val next = pendingQueue.removeFirstOrNull() ?: run {
                if (!writing) idleCondition.signalAll()
                return
            }
            val lastAttempted = lastAttemptedRevisionByRom[next.romSha256] ?: 0L
            if (next.revision <= lastAttempted) {
                if (pendingQueue.isEmpty() && !writing) {
                    idleCondition.signalAll()
                }
                return
            }
            lastAttemptedRevisionByRom[next.romSha256] = next.revision
            writing = true
            next
        }

        try {
            val result = fileLock(req.romSha256).withLock { writeUnlessSuperseded(req) } ?: return

            // Publish completion callbacks outside queueLock before marking the queue idle so
            // awaitIdle() never returns before save errors are published.
            req.onComplete(req.romSha256, req.revision, result)
            notifyListeners(req.romSha256, req.revision, result)
        } finally {
            queueLock.withLock {
                writing = false
                if (pendingQueue.isEmpty()) {
                    idleCondition.signalAll()
                }
            }
        }
    }

    /** Call with the ROM's file lock held. Null when a restore replaced the run while [req] waited. */
    private fun writeUnlessSuperseded(req: WriteRequest): Result<Unit>? {
        if (queueLock.withLock { req.revision <= (supersededRevisionByRom[req.romSha256] ?: 0L) }) return null
        val result = try {
            req.store.saveResult(req.romSha256, req.state)
        } catch (t: Throwable) {
            Result.failure(t)
        }
        queueLock.withLock {
            val prevCompleted = lastCompletedRevisionByRom[req.romSha256] ?: 0L
            if (req.revision > prevCompleted) {
                lastCompletedRevisionByRom[req.romSha256] = req.revision
            }
            if (result.isSuccess) {
                if (latestStateByRom[req.romSha256]?.revision == req.revision) {
                    latestStateByRom.remove(req.romSha256)
                }
                val errorRev = lastErrorByRom[req.romSha256]?.revision ?: 0L
                if (req.revision >= errorRev) {
                    lastErrorByRom.remove(req.romSha256)
                }
            } else {
                val errorRev = lastErrorByRom[req.romSha256]?.revision ?: 0L
                if (req.revision >= errorRev) {
                    lastErrorByRom[req.romSha256] = ErrorSnapshot(
                        revision = req.revision,
                        message = formatError(result.exceptionOrNull())
                    )
                }
            }
        }
        return result
    }

    private fun notifyListeners(romSha256: String, revision: Long, result: Result<Unit>) {
        val active = synchronized(listenersLock) {
            val live = ArrayList<(String, Long, Result<Unit>) -> Unit>(listeners.size)
            val iter = listeners.iterator()
            while (iter.hasNext()) {
                val listener = iter.next().get()
                if (listener == null) {
                    iter.remove()
                } else {
                    live.add(listener)
                }
            }
            live
        }
        for (listener in active) {
            listener(romSha256, revision, result)
        }
    }

    companion object {
        private val sharedQueues = ConcurrentHashMap<File, NuzlockeWriteQueue>()

        fun sharedFor(store: NuzlockeStore): NuzlockeWriteQueue {
            val key = canonicalDir(store.directory)
            return sharedQueues.computeIfAbsent(key) { NuzlockeWriteQueue() }
        }

        internal fun formatError(error: Throwable?): String =
            error?.message?.takeIf { it.isNotBlank() } ?: "Failed to save Nuzlocke progress."

        private fun canonicalDir(dir: File): File =
            runCatching { dir.canonicalFile }.getOrElse { dir.absoluteFile }
    }
}
