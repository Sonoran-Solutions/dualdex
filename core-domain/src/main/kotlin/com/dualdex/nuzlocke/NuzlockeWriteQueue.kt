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
 * - Switching ROMs preserves pending progress writes for previous ROMs.
 * - Failed snapshots and failure errors are retained per canonical SHA-256 until a newer
 *   revision for that ROM succeeds.
 * - With [replaceForRestore], a restored run supersedes every
 *   revision enqueued before it, and starts a new restore epoch that refuses later writes still
 *   based on the replaced run. While it runs, writes for that ROM are refused, never accepted and
 *   then dropped.
 * - A session that only closes its own run ([enqueueLatest] with `session`) never replaces a run that
 *   a later session has opened ([claimRun]) or that something else has put on disk since. Until it is
 *   written it is not an unsaved state either, so no session ever starts from it.
 * - A snapshot stops being unsaved the moment it is renamed into place. From then on a session starts
 *   from the file, which may have been replaced since.
 * - A snapshot that failed to be written is handed to a new session only while no other run is known to
 *   have taken the place of the file it was based on. One that is still to be written always is.
 *
 * The caller's session lock and the queue's per-ROM file lock each precede [queueLock]. The
 * writer releases [queueLock] before acquiring [NuzlockeStore.writeLock] and releases both file
 * locks before invoking callbacks. The rename callback only updates the concurrent maps.
 *
 * Only [sharedFor] creates queues: a second queue for one directory would have its own revisions
 * and could overwrite a newer snapshot. For the same reason a queue only accepts stores of the
 * directory it was created for.
 */
class NuzlockeWriteQueue private constructor(private val boundDir: File) {

    private data class WriteRequest(
        val store: NuzlockeStore,
        val romSha256: String,
        val revision: Long,
        val state: NuzlockeRunState,
        /** Set for a write that depends on this session still owning the run, see [enqueueLatest]. */
        val session: Any?,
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
    private val sessionByRom = HashMap<String, Any>()

    /** ROMs whose run [replaceForRestore] is replacing right now. */
    private val restoringRoms = HashSet<String>()
    private var writing = false

    /**
     * One lock per ROM, held while that ROM's file is written. Always taken before [queueLock],
     * and never held while callbacks run, so a restore cannot deadlock with a listener.
     */
    private val fileLocks = ConcurrentHashMap<String, ReentrantLock>()

    /** Content of a run's file, `null` for no file. Compared by identity. */
    private class FileContent(val bytes: ByteArray?)

    /**
     * The file that the current run of each ROM comes from: what [claimRun] loaded it from or, since
     * then, what this queue renamed into place. Nothing else may be entered here, in particular not
     * what a write finds on disk: that could be someone else's. Without an entry nothing is known.
     */
    private val knownFileByRom = ConcurrentHashMap<String, FileContent>()

    /** The last revision renamed into place, set before the write is synced and completed. */
    private val renamedRevisionByRom = ConcurrentHashMap<String, Long>()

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
     *
     * @throws IllegalArgumentException if [store] does not write to the directory of this queue
     */
    fun enqueue(
        store: NuzlockeStore,
        romSha256: String,
        revision: Long,
        state: NuzlockeRunState,
        onComplete: (String, Long, Result<Unit>) -> Unit = { _, _, _ -> }
    ): Boolean {
        requireBoundStore(store)
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return false
        val request = WriteRequest(store, canonical, revision, state, session = null, onComplete)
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
     *
     * With a [session], [state] is written only while that session is the last one to have claimed the
     * run, and only over the file its run comes from. Otherwise the run has moved on without the
     * session, and its snapshot would bring back what was reset or changed since. [onComplete] is not
     * called for a write that was dropped for this. An earlier error stays, and so does the progress that
     * could not be saved then: [claimRun] decides whether another run has taken its place.
     *
     * @return `null` if nothing was enqueued.
     * @throws IllegalArgumentException if [store] does not write to the directory of this queue
     */
    fun enqueueLatest(
        store: NuzlockeStore,
        romSha256: String,
        state: NuzlockeRunState,
        basedOnEpoch: Long? = null,
        session: Any? = null,
        onComplete: (String, Long, Result<Unit>) -> Unit = { _, _, _ -> }
    ): Long? {
        requireBoundStore(store)
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return null
        val revision: Long
        queueLock.withLock {
            if (canonical in restoringRoms) return null
            if (basedOnEpoch != null && basedOnEpoch != restoreEpochLocked(canonical)) return null
            if (session != null && sessionByRom[canonical] !== session) return null
            revision = (highestEnqueuedRevisionByRom[canonical] ?: 0L) + 1L
            val request = WriteRequest(store, canonical, revision, state, session, onComplete)
            highestEnqueuedRevisionByRom[canonical] = revision
            if (session == null) latestStateByRom[canonical] = StateSnapshot(revision, state)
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
                unsavedLocked(canonical)?.state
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
        restoreEpochByRom[canonical] = restoreEpochLocked(canonical) + 1L
        pendingQueue.removeAll { it.romSha256 == canonical }
        latestStateByRom.remove(canonical)
        lastErrorByRom.remove(canonical)
        knownFileByRom.remove(canonical)
        if (pendingQueue.isEmpty() && !writing) idleCondition.signalAll()
    }

    private fun fileLock(canonical: String) = fileLocks.computeIfAbsent(canonical) { ReentrantLock() }

    /**
     * Returns the latest in-memory state for [romSha256] that is not on disk yet, so a ROM switch
     * back or Activity recreation never silently reverts unsaved progress to stale disk data.
     * Leaves out writes made with a session: whether those apply is only known once they are written.
     */
    fun latestStateForRom(romSha256: String): NuzlockeRunState? {
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return null
        return queueLock.withLock { unsavedLocked(canonical)?.state }
    }

    private fun unsavedLocked(canonical: String): StateSnapshot? =
        latestStateByRom[canonical]?.takeIf { it.revision > (renamedRevisionByRom[canonical] ?: 0L) }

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

    fun snapshotForRom(romSha256: String): RomSnapshot {
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: return RomSnapshot(null, null, 0L, 0L)
        return queueLock.withLock { snapshotLocked(canonical, unsavedLocked(canonical)?.state) }
    }

    /**
     * Makes [session] the one that owns the run of [romSha256] and cancels what was still queued to
     * close that run for an earlier session, or for this one before it came back. Returns the run
     * [session] has to start from: the unsaved state if there is one, otherwise what is on disk. An
     * unsaved state whose write failed gives way to another run found on disk; its error stays.
     * [session] is retained: pass a plain token.
     */
    fun claimRun(store: NuzlockeStore, romSha256: String, session: Any): RomSnapshot {
        requireBoundStore(store)
        val canonical = NuzlockeStore.canonicalSha256(romSha256)
            ?: return RomSnapshot(store.load(romSha256), null, 0L, 0L)
        queueLock.withLock {
            sessionByRom[canonical] = session
            pendingQueue.removeAll { it.romSha256 == canonical && it.session != null }
            if (pendingQueue.isEmpty() && !writing) idleCondition.signalAll()
        }
        while (true) {
            startOrNull(store, canonical, session)?.let { return it }
        }
    }

    /**
     * Picks what [session] starts from and, if that is the file, remembers the very bytes it was decoded
     * from. The file is read without holding [queueLock] and without waiting for a running write.
     *
     * @return `null` if the known file or the unsaved state changed in the meantime: try again.
     */
    private fun startOrNull(store: NuzlockeStore, canonical: String, session: Any): RomSnapshot? {
        val unsaved: StateSnapshot?
        val known: FileContent?
        val restoreEpoch: Long
        queueLock.withLock {
            unsaved = unsavedLocked(canonical)
            // Not attempted or not finished yet, so it has not failed: it will be written regardless.
            if (unsaved != null && unsaved.revision > (lastCompletedRevisionByRom[canonical] ?: 0L)) {
                return snapshotLocked(canonical, unsaved.state)
            }
            known = knownFileByRom[canonical]
            restoreEpoch = restoreEpochLocked(canonical)
        }

        val read = runCatching { FileContent(store.readBytes(canonical)) }.getOrNull()
        val onDisk = read?.bytes?.let { store.parseOrNull(canonical, it) }
        // Progress that could not be saved is given up only for another run that is really there, not
        // for a file that is missing, unreadable or corrupt, or that cannot be told from the known one.
        val isReplaced = known != null && onDisk != null && !read?.bytes.contentEquals(known.bytes)
        val kept = unsaved?.takeUnless { isReplaced }
        // A file that could not be read or decoded is not where the run comes from.
        val file = if (kept != null) known else read?.takeIf { it.bytes == null || onDisk != null }

        return queueLock.withLock {
            if (restoreEpochLocked(canonical) != restoreEpoch) return null
            if (canonical !in restoringRoms && sessionByRom[canonical] === session) {
                if (unsavedLocked(canonical) !== unsaved) return null
                val current = knownFileByRom.compute(canonical) { _, now -> if (now === known) file else now }
                if (current !== file) return null
                if (unsaved != null && kept == null) latestStateByRom.remove(canonical)
            }
            snapshotLocked(canonical, kept?.state ?: onDisk ?: NuzlockeRunState(romSha256 = canonical))
        }
    }

    private fun restoreEpochLocked(canonical: String) = restoreEpochByRom[canonical] ?: 0L

    private fun snapshotLocked(canonical: String, state: NuzlockeRunState?) = RomSnapshot(
        state, lastErrorByRom[canonical]?.message, lastCompletedRevisionByRom[canonical] ?: 0L,
        restoreEpochLocked(canonical)
    )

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

    private fun requireBoundStore(store: NuzlockeStore) {
        val dir = store.canonicalDirectory
        require(dir == boundDir) { "Queue for $boundDir cannot write to $dir" }
    }

    private fun drainNext() {
        val (req, ownFile) = queueLock.withLock {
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
            // Taken now: a session that claims the run from here on may load a different file.
            next to knownFileByRom[next.romSha256]
        }

        try {
            val result = fileLock(req.romSha256).withLock { writeUnlessSuperseded(req, ownFile) } ?: return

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

    /** Call with the ROM's file lock held so a restore cannot race the write or its bookkeeping. */
    private fun writeUnlessSuperseded(req: WriteRequest, ownFile: FileContent?): Result<Unit>? {
        val superseded = queueLock.withLock {
            req.revision <= (supersededRevisionByRom[req.romSha256] ?: 0L) ||
                (req.session != null && sessionByRom[req.romSha256] !== req.session)
        }
        if (superseded) return null
        val result = try {
            persist(req, ownFile) ?: return null
        } catch (t: Throwable) {
            Result.failure(t)
        }
        queueLock.withLock {
            val prevCompleted = lastCompletedRevisionByRom[req.romSha256] ?: 0L
            if (req.revision > prevCompleted) {
                lastCompletedRevisionByRom[req.romSha256] = req.revision
            }
            if (result.isSuccess) {
                val latest = latestStateByRom[req.romSha256]
                if (latest != null && latest.revision <= req.revision) {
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

    /**
     * Checks and writes under one [NuzlockeStore.writeLock], so that no other store gets in between.
     *
     * @return `null` if [req] depends on its session's run still being on disk as [ownFile] and it is not.
     */
    private fun persist(req: WriteRequest, ownFile: FileContent?): Result<Unit>? {
        val rom = req.romSha256
        return synchronized(req.store.writeLock(rom)) {
            if (req.session != null &&
                (ownFile == null || !req.store.readBytes(rom).contentEquals(ownFile.bytes))
            ) {
                return null
            }
            req.store.saveResult(rom, req.state) {
                // Publish the new file before marking the revision as renamed.
                knownFileByRom[rom] = FileContent(it)
                renamedRevisionByRom[rom] = req.revision
            }
        }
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
            return sharedQueues.computeIfAbsent(store.canonicalDirectory) { NuzlockeWriteQueue(it) }
        }

        fun formatError(error: Throwable?): String =
            error?.message?.takeIf { it.isNotBlank() } ?: "Failed to save Nuzlocke progress."
    }
}
