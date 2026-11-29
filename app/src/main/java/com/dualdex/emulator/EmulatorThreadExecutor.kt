package com.dualdex.emulator

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One dedicated daemon thread that runs submitted calls strictly one at a time, in FIFO order.
 *
 * [LibretroCoreCoordinator] hands every libretro call to it, so the core (and the video, audio
 * and input callbacks it fires from inside retro_run) is only ever entered from this thread.
 *
 * - [execute] blocks until the call has run, then returns its result or rethrows exactly what the
 *   call threw. A failing call never terminates the thread.
 * - A call made from the owner thread itself runs inline, so re-entrant calls cannot deadlock on
 *   the queue.
 * - Waiting is deliberately not interruptible: a queued call always runs to completion and its
 *   caller always observes the outcome (the caller's interrupt status is restored afterwards).
 *   The coordinator relies on this to never release core ownership while the core is still
 *   executing on the owner's behalf.
 * - The thread starts lazily and exits after [idleTimeoutMs] without work; the next call starts a
 *   fresh one. At most one owner thread exists at a time, and it is a daemon, so it never keeps a
 *   JVM or a unit-test run alive.
 */
internal class EmulatorThreadExecutor(
    private val threadName: String,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    private val threadFactory: (Runnable, String) -> Thread = { task, name -> Thread(task, name) }
) {
    private class Command(private val call: () -> Any?) {
        private val done = CountDownLatch(1)
        private var result: Any? = null
        private var failure: Throwable? = null

        fun run() {
            try {
                result = call()
            } catch (t: Throwable) {
                failure = t
            } finally {
                done.countDown()
            }
        }

        fun await(): Any? {
            var interrupted = false
            while (true) {
                try {
                    done.await()
                    break
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
            failure?.let { throw it }
            return result
        }
    }

    private val queue = LinkedBlockingQueue<Command>()
    private val startLock = Any()
    @Volatile private var owner: Thread? = null
    @Volatile private var pinned = false

    /** True only on the live owner thread. */
    val isCurrentThread: Boolean
        get() = Thread.currentThread() === owner

    val isPinned: Boolean
        get() = pinned

    /**
     * Pins or unpins the owner thread's idle retirement.
     *
     * While pinned (e.g. while a native core is initialized), the owner thread never retires on
     * idle timeout so single-thread affinity survives pauses and ROM switches. Unpinning wakes a
     * parked idle thread without interrupting any active command so it can retire after
     * [idleTimeoutMs].
     */
    fun setPinned(value: Boolean) {
        synchronized(startLock) {
            pinned = value
            if (!value && owner != null) {
                queue.offer(WAKEUP)
            }
        }
    }

    fun <T> execute(call: () -> T): T {
        if (isCurrentThread) return call()
        val command = Command(call)
        synchronized(startLock) {
            if (owner == null) {
                val thread = threadFactory(
                    Runnable { runLoop() },
                    "$threadName-${threadIds.incrementAndGet()}"
                ).apply {
                    isDaemon = true
                    priority = Thread.MAX_PRIORITY
                }
                owner = thread
                try {
                    thread.start()
                } catch (t: Throwable) {
                    owner = null
                    throw t
                }
            }
            // LinkedBlockingQueue.offer is non-blocking and non-interruptible on an unbounded queue.
            queue.offer(command)
        }
        @Suppress("UNCHECKED_CAST")
        return command.await() as T
    }

    private fun runLoop() {
        while (true) {
            val command = try {
                if (pinned) queue.take() else queue.poll(idleTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                continue
            }
            if (command === WAKEUP) {
                continue
            }
            if (command == null) {
                // Retire only when nothing was queued and the thread is not pinned; execute() and
                // setPinned() take the same lock, so a racing submission or pin either is seen
                // here or starts a replacement thread.
                synchronized(startLock) {
                    if (queue.isEmpty() && !pinned) {
                        owner = null
                        return
                    }
                }
                continue
            }
            // A stray interrupt aimed at this thread must not leak into the next libretro call.
            Thread.interrupted()
            command.run()
        }
    }

    companion object {
        const val DEFAULT_IDLE_TIMEOUT_MS = 10_000L
        private val threadIds = AtomicInteger()
        private val WAKEUP = Command {}
    }
}
