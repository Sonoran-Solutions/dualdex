package com.dualdex.emulator

import com.dualdex.pokemon.BagSnapshot
import com.dualdex.pokemon.PokedexSnapshot
import com.dualdex.pokemon.TrainerCardSnapshot
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Ownership contract of the dedicated emulator owner thread behind [LibretroCoreCoordinator].
 *
 * Every libretro call (synthetic bridge calls and the protected live-memory reader hooks) must run
 * on one daemon owner thread, one at a time, while the transaction semantics of the core lock
 * (reentrancy, timeouts, generations, binding) stay exactly as before. ROM-free: all ROM hashes
 * are identifiers only and every core is a synthetic bridge.
 */
class EmulatorThreadCommandQueueTest {
    private companion object {
        // Retail FireRed hashes are used only as allowlisted identifiers; no ROM data is involved.
        const val FIRERED_REV0 = "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac"
        const val FIRERED_REV1 = "729041b940afe031302d630fdbe57c0c145f3f7b6d9b8eca5e98678d0ca4d059"
        const val FIRERED_GAME_ID = 2
        const val OWNER_THREAD_PREFIX = "DualDexEmuCore"
    }

    /** Synthetic core: records the thread of every libretro call and detects overlapping entry. */
    private class ThreadRecordingBridge : LibretroCoreBridge {
        val threads: MutableSet<Thread> = ConcurrentHashMap.newKeySet()
        val names: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val overlapped = AtomicBoolean(false)
        private val inside = AtomicInteger()
        @Volatile var onCall: (String) -> Unit = {}

        fun <T> enter(name: String, result: () -> T): T {
            threads.add(Thread.currentThread())
            if (inside.incrementAndGet() != 1) overlapped.set(true)
            try {
                names.add(name)
                log.add(name)
                onCall(name)
                return result()
            } finally {
                inside.decrementAndGet()
            }
        }

        override fun loadRom(romPath: String): Boolean = enter("loadRom") { true }
        override fun unloadRom(): Boolean = enter("unloadRom") { true }
        override fun getSaveRamSize(): Long = enter("getSaveRamSize") { 131072L }
        override fun getSaveStateSize(): Long = enter("getSaveStateSize") { 262144L }
        override fun saveState(statePath: String): Boolean = enter("saveState") { true }
        override fun loadState(statePath: String): Boolean = enter("loadState") { true }
        override fun loadSaveRam(savePath: String): Boolean = enter("loadSaveRam") { true }
        override fun flushSaveRam(savePath: String): Boolean = enter("flushSaveRam") { true }
        override fun resetCore() { enter("resetCore") {} }
        override fun stepFrame(): Boolean = enter("stepFrame") { true }
        override fun cheatReset() { enter("cheatReset") {} }
        override fun cheatSet(index: Int, enabled: Boolean, code: String) { enter("cheatSet") {} }
    }

    /** Routes the protected live-memory reader hooks through the same recorder. */
    private class ThreadRecordingCore(
        val recorder: ThreadRecordingBridge = ThreadRecordingBridge()
    ) : LibretroCoreCoordinator(recorder) {
        override fun readPokedexNative(gameId: Int): PokedexSnapshot? =
            recorder.enter("readPokedex") { null }

        override fun readTrainerCardNative(gameId: Int): TrainerCardSnapshot? =
            recorder.enter("readTrainerCard") { null }

        override fun readBagNative(gameId: Int): BagSnapshot? =
            recorder.enter("readBag") { null }
    }

    /** Daemon worker threads; joining fails on any thrown error or any thread still alive. */
    private class Workers {
        val failures = ConcurrentLinkedQueue<Throwable>()
        val threads = mutableListOf<Thread>()

        fun start(name: String, body: () -> Unit): Thread {
            val thread = Thread({
                try {
                    body()
                } catch (t: Throwable) {
                    failures.add(t)
                }
            }, name)
            thread.isDaemon = true
            threads.add(thread)
            thread.start()
            return thread
        }

        fun joinAll(timeoutMs: Long = 60_000L) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            for (thread in threads) {
                thread.join(maxOf(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())))
            }
            val stuck = threads.filter { it.isAlive }.map { it.name }
            assertTrue("deadlocked or stalled workers: $stuck", stuck.isEmpty())
            assertTrue("worker failures: ${failures.toList()}", failures.isEmpty())
        }
    }

    private fun trust(sha: String): RuntimeRomTrust = RuntimeRomTrust.from(
        RomCompatibility.verified(
            RomHackProfile(
                id = "synthetic-firered",
                name = "Synthetic FireRed",
                baseGame = "FireRed",
                gameId = FIRERED_GAME_ID,
                sha256Hashes = listOf(sha),
                isVerified = true,
                memoryLayoutVerified = true
            ),
            sha
        ),
        sha
    )

    private fun assertSingleOwnerThread(recorder: ThreadRecordingBridge, callers: Collection<Thread>): Thread {
        assertEquals("libretro calls ran on ${recorder.threads.map { it.name }}", 1, recorder.threads.size)
        val owner = recorder.threads.single()
        assertTrue(owner.name, owner.name.startsWith(OWNER_THREAD_PREFIX))
        assertTrue("owner thread must be a daemon", owner.isDaemon)
        assertTrue("a caller thread entered the core", callers.none { it === owner })
        assertFalse("libretro calls overlapped", recorder.overlapped.get())
        return owner
    }

    @Test fun everyLibretroCallRunsOnOneDedicatedDaemonThreadAcrossConcurrentCallers() {
        val core = ThreadRecordingCore()
        val identity = RomIdentity(FIRERED_REV0, "Synthetic FireRed")
        val trust = trust(FIRERED_REV0)
        bindSyntheticRom(core, identity)

        val workers = Workers()
        workers.start("frames") { repeat(100) { core.stepFrame() } }
        workers.start("states") {
            repeat(25) {
                assertTrue(core.saveState("synthetic.state"))
                assertTrue(core.loadState("synthetic.state"))
            }
        }
        workers.start("sram-reset") {
            repeat(25) {
                core.resetCore()
                assertTrue(core.loadSaveRam("synthetic.sav"))
                assertTrue(core.flushSaveRam("synthetic.sav"))
                assertEquals(131072L, core.getSaveRamSize())
                assertEquals(262144L, core.getSaveStateSize())
            }
        }
        workers.start("cheats") {
            repeat(25) {
                core.cheatReset()
                core.cheatSet(0, true, "82025840 0044")
            }
        }
        workers.start("switch") {
            repeat(25) {
                core.executeExclusive {
                    assertTrue(core.unloadRom())
                    bindSyntheticRom(core, identity)
                }
            }
        }
        workers.start("polling") {
            repeat(100) {
                core.readPokedex(FIRERED_GAME_ID, trust)
                core.readBag(FIRERED_GAME_ID, trust)
                core.readTrainerCard(FIRERED_GAME_ID, trust)
            }
        }
        workers.joinAll()

        // Uncontended reads always reach the hooks; prove they share the same owner thread too.
        assertNull(core.readPokedex(FIRERED_GAME_ID, trust))
        assertNull(core.readBag(FIRERED_GAME_ID, trust))
        assertNull(core.readTrainerCard(FIRERED_GAME_ID, trust))

        assertSingleOwnerThread(core.recorder, workers.threads + Thread.currentThread())
        assertEquals(
            setOf(
                "loadRom", "unloadRom", "stepFrame", "saveState", "loadState", "resetCore",
                "loadSaveRam", "flushSaveRam", "getSaveRamSize", "getSaveStateSize", "cheatReset",
                "cheatSet", "readPokedex", "readBag", "readTrainerCard"
            ),
            core.recorder.names.toSet()
        )
        assertFalse(core.isExclusiveLocked)
    }

    @Test fun nestedCallsInsideExclusiveTransactionRunInlineWithoutDeadlock() {
        val core = ThreadRecordingCore()
        val blockThread = AtomicReference<Thread>()
        val workers = Workers()
        val caller = workers.start("transaction") {
            val generation = core.stateGeneration
            val binding = core.romBindingGeneration
            val ok = core.executeExclusive {
                blockThread.set(Thread.currentThread())
                assertTrue(core.lock.isHeldByCurrentThread)
                assertTrue(core.unloadRom())
                assertTrue(core.loadRom("synthetic.gba"))
                assertTrue(core.loadSaveRam("synthetic.sav"))
                core.cheatReset()
                core.cheatSet(0, true, "82025840 0044")
                assertTrue(core.flushSaveRam("synthetic.sav"))
                assertTrue(core.stepFrame())
                // A tiny timeout cannot fail: the transaction already owns the core.
                core.executeExclusive(1L) { core.saveState("nested.state") }
            }
            assertTrue(ok)
            assertEquals(generation + 3, core.stateGeneration)
            assertEquals(binding + 2, core.romBindingGeneration)
            assertEquals(1L, core.completedFrames)
        }
        workers.joinAll(timeoutMs = 10_000L)

        // The transaction body keeps running on its caller; only libretro calls hop threads.
        assertSame(caller, blockThread.get())
        assertSingleOwnerThread(core.recorder, listOf(caller, Thread.currentThread()))
        assertEquals(
            listOf("unloadRom", "loadRom", "loadSaveRam", "cheatReset", "cheatSet", "flushSaveRam",
                "stepFrame", "saveState"),
            core.recorder.log.toList()
        )
    }

    @Test fun coordinatorCallsMadeFromInsideALibretroCallRunInlineOnTheOwnerThread() {
        val coreRef = AtomicReference<LibretroCoreCoordinator>()
        val threads: MutableList<Thread> = Collections.synchronizedList(mutableListOf())
        val bridge = object : LibretroCoreBridge {
            override fun getSaveStateSize(): Long {
                threads.add(Thread.currentThread())
                return 64L
            }

            override fun stepFrame(): Boolean {
                threads.add(Thread.currentThread())
                return true
            }

            override fun loadState(statePath: String): Boolean {
                threads.add(Thread.currentThread())
                val core = coreRef.get()
                // Re-entering the coordinator from the owner thread must neither queue nor wait
                // for the lock its blocked caller holds.
                return core.getSaveStateSize() == 64L && core.stepFrame() &&
                    core.executeExclusive(1L) { core.loadedRomSnapshot().status } == LoadedRomStatus.UNBOUND
            }
        }
        val core = LibretroCoreCoordinator(bridge)
        coreRef.set(core)
        val workers = Workers()
        val caller = workers.start("reentrant") {
            assertTrue(core.loadRom("synthetic.gba"))
            assertTrue(core.loadState("synthetic.state"))
        }
        workers.joinAll(timeoutMs = 10_000L)

        assertEquals(3, threads.size)
        val owner = threads.first()
        assertTrue(threads.all { it === owner })
        assertTrue(owner.name.startsWith(OWNER_THREAD_PREFIX))
        assertNotSame(caller, owner)
        assertEquals(1L, core.completedFrames)
        assertFalse(core.isExclusiveLocked)
    }

    @Test fun timedOutCommandsThrowAndNeverMutateTheCoreAfterTheTimeout() {
        val core = ThreadRecordingCore()
        val recorder = core.recorder
        assertTrue(core.loadRom("synthetic.gba"))
        val holding = CountDownLatch(1)
        val release = CountDownLatch(1)
        recorder.onCall = { name ->
            if (name == "saveState") {
                holding.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
        }
        val workers = Workers()
        workers.start("long-save") { assertTrue(core.saveState("long.state")) }
        assertTrue("long core command never started", holding.await(5, TimeUnit.SECONDS))

        val generation = core.stateGeneration
        val binding = core.romBindingGeneration
        val frames = core.completedFrames
        val logSize = recorder.log.size
        try {
            assertThrows(LibretroCoreCoordinator.LockTimeoutException::class.java) {
                core.executeExclusive(50L) { core.loadState("late.state") }
            }
            assertThrows(LibretroCoreCoordinator.LockTimeoutException::class.java) {
                core.executeExclusive(50L) {
                    core.unloadRom()
                    core.loadRom("late.gba")
                }
            }
            assertThrows(LibretroCoreCoordinator.LockTimeoutException::class.java) {
                core.executeExclusive(0L) { core.resetCore() }
            }
            // Companion readers fail closed instead of waiting.
            assertNull(core.readPokedex(FIRERED_GAME_ID, trust(FIRERED_REV0)))
            assertNull(core.readGbaMemory(0x02000000, 4))
        } finally {
            release.countDown()
        }
        workers.joinAll(timeoutMs = 10_000L)
        recorder.onCall = {}

        // FIFO barrier: anything still queued behind the long command would have run before this.
        assertEquals(131072L, core.getSaveRamSize())
        assertEquals(listOf("getSaveRamSize"), recorder.log.toList().drop(logSize))
        assertEquals(generation, core.stateGeneration)
        assertEquals(binding, core.romBindingGeneration)
        assertEquals(frames, core.completedFrames)
        assertEquals(LoadedRomStatus.UNBOUND, core.loadedRomSnapshot().status)
        assertSingleOwnerThread(recorder, workers.threads + Thread.currentThread())
    }

    @Test fun coreExceptionsPropagateToTheCallerWithoutKillingTheOwnerThread() {
        val core = ThreadRecordingCore()
        val recorder = core.recorder
        assertTrue(core.loadRom("synthetic.gba"))
        val owner = recorder.threads.single()
        recorder.onCall = { name ->
            when (name) {
                "saveState" -> throw IllegalStateException("synthetic core failure")
                "loadState" -> throw AssertionError("synthetic core error")
            }
        }

        val failure = assertThrows(IllegalStateException::class.java) { core.saveState("broken.state") }
        assertEquals("synthetic core failure", failure.message)
        assertFalse("a failed command must release the core", core.isExclusiveLocked)
        val generation = core.stateGeneration
        assertThrows(AssertionError::class.java) { core.loadState("broken.state") }
        assertEquals("loadState still invalidates input before the mutation", generation + 1, core.stateGeneration)
        assertFalse(core.isExclusiveLocked)

        recorder.onCall = {}
        assertTrue(core.saveState("ok.state"))
        assertTrue(core.loadState("ok.state"))
        assertTrue(core.stepFrame())
        assertTrue(owner.isAlive)
        assertSame(owner, assertSingleOwnerThread(recorder, listOf(Thread.currentThread())))
    }

    @Test fun interruptedCallerKeepsOwnershipUntilItsRunningCommandCompletes() {
        val core = ThreadRecordingCore()
        val recorder = core.recorder
        assertTrue(core.loadRom("synthetic.gba"))
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        recorder.onCall = { name ->
            if (name == "saveState") {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
        }
        val result = AtomicReference<Boolean?>()
        val interruptRestored = AtomicBoolean(false)
        val workers = Workers()
        val caller = workers.start("interrupted-save") {
            result.set(core.saveState("slow.state"))
            interruptRestored.set(Thread.currentThread().isInterrupted)
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        caller.interrupt()
        try {
            // The core is still executing for the interrupted caller, so it must stay owned.
            assertTrue(core.isExclusiveLocked)
            assertThrows(LibretroCoreCoordinator.LockTimeoutException::class.java) {
                core.executeExclusive(50L) { core.resetCore() }
            }
        } finally {
            release.countDown()
        }
        workers.joinAll(timeoutMs = 10_000L)
        assertEquals(true, result.get())
        assertTrue("caller interrupt status must be restored", interruptRestored.get())
        assertFalse(recorder.names.contains("resetCore"))
        assertFalse(core.isExclusiveLocked)
    }

    @Test fun videoAndAudioSnapshotsStayNonBlockingWhileACommandHoldsTheOwnerThread() {
        val core = ThreadRecordingCore()
        assertTrue(core.loadRom("synthetic.gba"))
        val holding = CountDownLatch(1)
        val release = CountDownLatch(1)
        core.recorder.onCall = { name ->
            if (name == "saveState") {
                holding.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
        }
        // A native-path coordinator whose core lock is held: clearAudio used to wait on it.
        val nativeCore = LibretroCoreCoordinator()
        val nativeHolding = CountDownLatch(1)
        val workers = Workers()
        workers.start("long-save") { assertTrue(core.saveState("long.state")) }
        workers.start("native-hold") {
            nativeCore.executeExclusive {
                nativeHolding.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
        }
        assertTrue(holding.await(5, TimeUnit.SECONDS))
        assertTrue(nativeHolding.await(5, TimeUnit.SECONDS))

        val errors = mutableListOf<Throwable>()
        val startedNs = System.nanoTime()
        try {
            for (coordinator in listOf(core, nativeCore)) {
                try {
                    coordinator.getVideoFrame(ByteBuffer.allocateDirect(512 * 512 * 4), IntArray(4))
                } catch (t: Throwable) {
                    errors.add(t)
                }
                try {
                    coordinator.getAudioSamples(ShortArray(1024))
                } catch (t: Throwable) {
                    errors.add(t)
                }
                coordinator.clearAudio()
            }
        } finally {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)
            release.countDown()
            workers.joinAll(timeoutMs = 10_000L)
            // The holders stay busy for up to 10 s; any lock or queue wait would blow this budget.
            assertTrue("snapshot paths waited ${elapsedMs}ms for a busy core", elapsedMs < 2_000L)
        }
        // Absent the native library every snapshot reaches JNI immediately and fails, never blocks.
        assertEquals(4, errors.size)
        assertTrue("unexpected failure: $errors", errors.all { it is UnsatisfiedLinkError })
    }

    @Test fun cleanupThenReuseKeepsGenerationsAndTheSingleOwnerThread() {
        val core = ThreadRecordingCore()
        val binding = core.romBindingGeneration
        val generation = core.stateGeneration
        assertTrue(core.loadRom("first.gba"))
        assertTrue(core.stepFrame())
        core.cleanup()
        assertEquals(LoadedRomStatus.UNLOADED, core.loadedRomSnapshot().status)
        assertFalse("an unloaded core never steps", core.stepFrame())
        bindSyntheticRom(core, RomIdentity(FIRERED_REV1, "Synthetic FireRed Rev 1"))
        assertEquals(LoadedRomStatus.BOUND, core.loadedRomSnapshot().status)
        assertTrue(core.stepFrame())
        assertEquals(binding + 3, core.romBindingGeneration)
        assertEquals(generation + 3, core.stateGeneration)
        assertEquals(2L, core.completedFrames)
        assertSingleOwnerThread(core.recorder, listOf(Thread.currentThread()))
    }

    @Test fun executorSerializesConcurrentCallsAndRetiresIdleDaemonThread() {
        val executor = EmulatorThreadExecutor("DualDexEmuTest", idleTimeoutMs = 50L)
        var unsynchronizedCounter = 0
        val inside = AtomicInteger()
        val overlapped = AtomicBoolean(false)
        val owners: MutableSet<Thread> = ConcurrentHashMap.newKeySet()
        val workers = Workers()
        repeat(8) { index ->
            workers.start("submitter-$index") {
                repeat(200) {
                    executor.execute {
                        if (inside.incrementAndGet() != 1) overlapped.set(true)
                        owners.add(Thread.currentThread())
                        unsynchronizedCounter++
                        inside.decrementAndGet()
                    }
                }
            }
        }
        workers.joinAll(timeoutMs = 30_000L)
        assertFalse(overlapped.get())
        assertEquals(1_600, executor.execute { unsynchronizedCounter })
        assertTrue(owners.all { it.isDaemon && it.name.startsWith("DualDexEmuTest") })
        assertFalse(executor.isCurrentThread)

        // Nested execution from the owner thread runs inline instead of deadlocking on the queue.
        val first = executor.execute { executor.execute { Thread.currentThread() } }
        assertTrue(executor.execute { executor.isCurrentThread })
        // After the idle timeout the owner retires; the next call starts a fresh daemon owner.
        first.join(10_000L)
        assertFalse("idle owner thread must exit", first.isAlive)
        val second = executor.execute { Thread.currentThread() }
        assertNotSame(first, second)
        assertTrue(second.isDaemon)
    }

    @Test fun stressSaveLoadDuringFastForwardWithCompanionPolling() {
        val core = ThreadRecordingCore()
        val recorder = core.recorder
        val trust = trust(FIRERED_REV0)
        bindSyntheticRom(core, RomIdentity(FIRERED_REV0, "Synthetic FireRed"))
        val initialGeneration = core.stateGeneration
        val initialBinding = core.romBindingGeneration
        val initialFrames = core.completedFrames
        val loads = AtomicInteger()
        val steppedFrames = AtomicInteger()
        val polls = AtomicInteger()
        val polling = AtomicBoolean(true)

        val writers = Workers()
        writers.start("fast-forward") {
            // 8x fast-forward: bursts of eight frames with no pacing sleep.
            repeat(250) {
                repeat(8) { if (core.stepFrame()) steppedFrames.incrementAndGet() }
                Thread.yield()
            }
        }
        repeat(2) { index ->
            writers.start("save-load-$index") {
                repeat(60) {
                    assertTrue(core.saveState("ff-$index.state"))
                    assertTrue(core.loadState("ff-$index.state"))
                    loads.incrementAndGet()
                }
            }
        }
        val pollers = Workers()
        repeat(2) { index ->
            pollers.start("companion-poll-$index") {
                var lastGeneration = core.stateGeneration
                while (polling.get()) {
                    core.readPokedex(FIRERED_GAME_ID, trust)
                    core.readBag(FIRERED_GAME_ID, trust)
                    core.readTrainerCard(FIRERED_GAME_ID, trust)
                    core.readGbaMemory(0x02000000, 4)
                    val generation = core.stateGeneration
                    assertTrue("stateGeneration went backwards", generation >= lastGeneration)
                    lastGeneration = generation
                    polls.incrementAndGet()
                }
            }
        }
        try {
            writers.joinAll()
        } finally {
            polling.set(false)
        }
        pollers.joinAll()

        assertEquals(120, loads.get())
        assertEquals(2_000, steppedFrames.get())
        assertTrue(polls.get() > 0)
        // Saving and frames never replace state; every load advances the generation exactly once.
        assertEquals(initialGeneration + loads.get(), core.stateGeneration)
        assertEquals(initialBinding, core.romBindingGeneration)
        assertEquals(initialFrames + 2_000, core.completedFrames)
        assertEquals(LoadedRomStatus.BOUND, core.loadedRomSnapshot().status)
        assertNull(core.readPokedex(FIRERED_GAME_ID, trust))
        assertTrue(recorder.names.containsAll(listOf("stepFrame", "saveState", "loadState", "readPokedex")))
        assertSingleOwnerThread(recorder, writers.threads + pollers.threads + Thread.currentThread())
        assertFalse(core.isExclusiveLocked)
    }

    @Test fun stressRapidRomSwitchingDuringFastForwardWithCompanionPolling() {
        val core = ThreadRecordingCore()
        val recorder = core.recorder
        val identities = listOf(
            RomIdentity(FIRERED_REV0, "Synthetic FireRed"),
            RomIdentity(FIRERED_REV1, "Synthetic FireRed Rev 1")
        )
        val hashes = identities.map { it.sha256 }.toSet()
        val trusts = identities.map { trust(it.sha256) }
        bindSyntheticRom(core, identities[0])
        val initialGeneration = core.stateGeneration
        val initialBinding = core.romBindingGeneration
        val switchCount = 80
        val switching = AtomicBoolean(true)
        val steppedFrames = AtomicInteger()
        val attemptedFrames = AtomicInteger()
        val observations = AtomicInteger()

        val switcher = Workers()
        val workersReady = CountDownLatch(3)
        val firstSwitchDone = CountDownLatch(1)
        val frameBetweenSwitches = CountDownLatch(1)
        val pollBetweenSwitches = CountDownLatch(1)
        switcher.start("rom-switch") {
            try {
                assertTrue("workers failed to start before ROM switching", workersReady.await(10, TimeUnit.SECONDS))
                repeat(switchCount) { index ->
                    val next = identities[(index + 1) % identities.size]
                    // Mirrors RomSessionManager's switch transaction: flush, unload, load, SRAM, cheats.
                    core.executeExclusive {
                        assertTrue(core.flushSaveRam("previous.sav"))
                        assertTrue(core.unloadRom())
                        core.clearAudio()
                        assertTrue(core.loadVerifiedRom("synthetic:${next.sha256}", next))
                        assertTrue(core.loadSaveRam("next.sav"))
                        core.bindCheatRom(next)
                        core.cheatReset()
                        core.cheatSet(0, true, "82025840 0044")
                        assertEquals(next.sha256, core.loadedRomSnapshot().sha256)
                    }
                    if (index == 0) {
                        firstSwitchDone.countDown()
                        assertTrue(
                            "frame stepper did not advance between switch 1 and switch 2",
                            frameBetweenSwitches.await(10, TimeUnit.SECONDS)
                        )
                        assertTrue(
                            "companion pollers did not observe between switch 1 and switch 2",
                            pollBetweenSwitches.await(10, TimeUnit.SECONDS)
                        )
                    }
                }
            } finally {
                switching.set(false)
            }
        }
        val others = Workers()
        others.start("fast-forward") {
            workersReady.countDown()
            assertTrue("first ROM switch did not complete", firstSwitchDone.await(10, TimeUnit.SECONDS))
            while (switching.get()) {
                repeat(8) {
                    attemptedFrames.incrementAndGet()
                    if (core.stepFrame()) {
                        if (steppedFrames.incrementAndGet() > 0) frameBetweenSwitches.countDown()
                    }
                }
                Thread.yield()
            }
        }
        repeat(2) { index ->
            others.start("companion-poll-$index") {
                workersReady.countDown()
                assertTrue("first ROM switch did not complete", firstSwitchDone.await(10, TimeUnit.SECONDS))
                var lastCoreGeneration = Long.MIN_VALUE
                var lastBinding = Long.MIN_VALUE
                while (switching.get()) {
                    val binding = core.romBindingGeneration
                    val snapshot = core.loadedRomSnapshot()
                    // Outside the switch transaction no unloaded or unbound state is observable.
                    assertEquals(LoadedRomStatus.BOUND, snapshot.status)
                    assertTrue(snapshot.sha256 in hashes)
                    assertTrue("coreGeneration went backwards", snapshot.coreGeneration >= lastCoreGeneration)
                    assertTrue("romBindingGeneration went backwards", binding >= lastBinding)
                    lastCoreGeneration = snapshot.coreGeneration
                    lastBinding = binding
                    for (trust in trusts) {
                        core.readPokedex(FIRERED_GAME_ID, trust)
                        core.readBag(FIRERED_GAME_ID, trust)
                    }
                    observations.incrementAndGet()
                    pollBetweenSwitches.countDown()
                }
            }
        }
        try {
            switcher.joinAll()
        } finally {
            switching.set(false)
        }
        others.joinAll()

        // Each switch: unload + verified load advance the binding; unload, load and SRAM the state.
        assertEquals(initialBinding + 2L * switchCount, core.romBindingGeneration)
        assertEquals(initialGeneration + 3L * switchCount, core.stateGeneration)
        // A frame can only ever see a fully switched, loaded ROM.
        assertTrue("expected positive stepped frames during stress run", steppedFrames.get() > 0)
        assertEquals(attemptedFrames.get(), steppedFrames.get())
        assertTrue("expected positive companion observations during stress run", observations.get() > 0)
        val finalIdentity = identities[switchCount % identities.size]
        val finalSnapshot = core.loadedRomSnapshot()
        assertEquals(LoadedRomStatus.BOUND, finalSnapshot.status)
        assertEquals(finalIdentity.sha256, finalSnapshot.sha256)
        assertTrue(core.executeExclusive { core.isCheatRom(finalIdentity) })
        assertSingleOwnerThread(recorder, switcher.threads + others.threads + Thread.currentThread())
        assertFalse(core.isExclusiveLocked)
    }

    @Test fun pinnedOwnerThreadSurvivesIdleTimeoutWhileCoreIsLoadedAndRetiresAfterCleanup() {
        val recorder = ThreadRecordingBridge()
        val idleTimeoutMs = 40L
        val core = LibretroCoreCoordinator(bridge = recorder, coreIdleTimeoutMs = idleTimeoutMs)

        assertTrue(core.loadCore("synthetic-core.so"))
        assertTrue(core.coreThread.isPinned)
        assertTrue(core.loadRom("first.gba"))
        val initialOwner = recorder.threads.single()
        assertTrue(initialOwner.isAlive)

        // Wait well past 3x idleTimeoutMs; the pinned owner thread must stay alive.
        Thread.sleep(idleTimeoutMs * 4)
        assertTrue("pinned owner thread must stay alive across idle pauses", initialOwner.isAlive)

        assertTrue(core.stepFrame())
        assertTrue(core.unloadRom())
        assertTrue(core.loadRom("second.gba"))
        assertTrue(core.stepFrame())
        assertSame(initialOwner, recorder.threads.single())

        core.cleanup()
        assertFalse(core.coreThread.isPinned)
        initialOwner.join(5_000L)
        assertFalse("owner thread must retire cleanly after cleanup unpins it", initialOwner.isAlive)
    }

    @Test fun interruptedCallerStillRunsUnloadRomToCompletionAndPreservesInterruptFlag() {
        val core = ThreadRecordingCore()
        bindSyntheticRom(core, RomIdentity(FIRERED_REV0, "Synthetic FireRed"))
        val unloadSucceeded = AtomicBoolean(false)
        val interruptPreserved = AtomicBoolean(false)
        val nestedSucceeded = AtomicBoolean(false)
        val nestedInterruptPreserved = AtomicBoolean(false)

        val workers = Workers()
        val topLevelCaller = workers.start("interrupted-top-level-unload") {
            Thread.currentThread().interrupt()
            unloadSucceeded.set(core.unloadRom())
            interruptPreserved.set(Thread.interrupted())
        }
        workers.joinAll(timeoutMs = 10_000L)

        assertTrue("top-level unloadRom must execute despite pre-set interrupt flag", unloadSucceeded.get())
        assertTrue("top-level caller interrupt flag must be preserved", interruptPreserved.get())
        assertEquals(LoadedRomStatus.UNLOADED, core.loadedRomSnapshot().status)

        bindSyntheticRom(core, RomIdentity(FIRERED_REV1, "Synthetic FireRed Rev 1"))
        val nestedWorkers = Workers()
        val nestedCaller = nestedWorkers.start("interrupted-nested-unload") {
            core.executeExclusive {
                Thread.currentThread().interrupt()
                nestedSucceeded.set(core.unloadRom())
                nestedInterruptPreserved.set(Thread.interrupted())
            }
        }
        nestedWorkers.joinAll(timeoutMs = 10_000L)

        assertTrue("nested unloadRom must execute despite interrupt flag", nestedSucceeded.get())
        assertTrue("nested caller interrupt flag must be preserved", nestedInterruptPreserved.get())
        assertEquals(LoadedRomStatus.UNLOADED, core.loadedRomSnapshot().status)
        assertSingleOwnerThread(core.recorder, listOf(topLevelCaller, nestedCaller, Thread.currentThread()))
    }

    @Test fun threadStartFailureLeavesQueueCleanForSubsequentCalls() {
        var failStart = true
        val executions = AtomicInteger()
        val executor = EmulatorThreadExecutor(
            threadName = "DualDexFailSafe",
            idleTimeoutMs = 50L,
            threadFactory = { task, name ->
                if (failStart) throw OutOfMemoryError("synthetic thread creation failure")
                Thread(task, name)
            }
        )

        assertThrows(OutOfMemoryError::class.java) {
            executor.execute { executions.incrementAndGet() }
        }
        assertEquals(0, executions.get())
        assertFalse(executor.isCurrentThread)

        failStart = false
        val owner = executor.execute {
            executions.incrementAndGet()
            Thread.currentThread()
        }
        assertEquals(1, executions.get())
        owner.join(5_000L)
        assertFalse(owner.isAlive)
    }

    @Test fun stoppedPacingSessionStepsZeroAdditionalFramesAndNeverClobbersReplacement() {
        val frame1Entered = CountDownLatch(1)
        val frame1Release = CountDownLatch(1)
        val session2Started = CountDownLatch(1)
        val session2AllowStep = CountDownLatch(1)
        val session2Stepped = CountDownLatch(1)
        val stepCount = AtomicInteger()
        val reportedSpeeds = Collections.synchronizedList(mutableListOf<Float>())

        val bridge = object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun stepFrame(): Boolean {
                val n = stepCount.incrementAndGet()
                if (n == 1) {
                    frame1Entered.countDown()
                    check(frame1Release.await(10, TimeUnit.SECONDS))
                } else {
                    session2Stepped.countDown()
                }
                return true
            }
        }
        val coordinator = LibretroCoreCoordinator(bridge = bridge)
        assertTrue(coordinator.loadRom("synthetic.gba"))
        val controller = EmulationLoopController(coordinator = coordinator, joinTimeoutMs = 300L)

        controller.start(
            rateProvider = { 2.0f },
            onEffectiveSpeedChanged = { reportedSpeeds.add(it) }
        )
        assertTrue("first session never entered stepFrame", frame1Entered.await(5, TimeUnit.SECONDS))

        // stop() waits out the 300ms join budget while frame 1 is still held.
        controller.stop { reportedSpeeds.add(it) }
        assertEquals(1, controller.retiringCount)
        assertFalse(coordinator.emulationRunning)

        // Immediately start replacement session while session 1 is still blocked in stepFrame().
        controller.start(
            rateProvider = {
                session2Started.countDown()
                check(session2AllowStep.await(10, TimeUnit.SECONDS))
                3.0f
            },
            onEffectiveSpeedChanged = { reportedSpeeds.add(it) }
        )
        assertTrue("replacement session never started", session2Started.await(5, TimeUnit.SECONDS))
        assertTrue(controller.isRunning)
        assertTrue(coordinator.emulationRunning)

        // Unblock session 1 while session 2 is gated before its own stepFrame().
        frame1Release.countDown()
        assertTrue("retiring session 1 thread did not exit", controller.awaitRetiringForTest(5_000L))

        assertEquals("stopped session 1 must step zero additional frames after unblocking", 1, stepCount.get())
        assertTrue("stopped session 1 must not clear replacement emulationRunning", coordinator.emulationRunning)
        assertTrue(controller.isRunning)

        // Allow replacement session to step, then stop cleanly.
        session2AllowStep.countDown()
        assertTrue("replacement session did not step a frame", session2Stepped.await(5, TimeUnit.SECONDS))
        controller.stop { reportedSpeeds.add(it) }
        assertFalse(controller.isRunning)
        assertFalse(coordinator.emulationRunning)
        assertEquals(0, controller.retiringCount)
        assertEquals(1.0f, reportedSpeeds.last())
    }

    @Test fun failedCleanupPreservesOwnerPinSoRetryUsesOriginalOwnerThread() {
        val bridge = object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
        }
        val coordinator = LibretroCoreCoordinator(bridge = bridge, coreIdleTimeoutMs = 40L)
        assertTrue(coordinator.loadCore("/fake/mgba.so"))
        val originalOwner = coordinator.executeExclusive {
            coordinator.executeOnCoreThread { Thread.currentThread() }
        }
        assertTrue(coordinator.coreThread.isPinned)

        val cleanupThreads = Collections.synchronizedList(mutableListOf<Thread>())
        val shouldFail = AtomicBoolean(true)
        coordinator.onCleanupHookForTest = {
            cleanupThreads.add(Thread.currentThread())
            if (shouldFail.get()) {
                throw IllegalStateException("synthetic cleanup failure")
            }
        }

        assertThrows(IllegalStateException::class.java) {
            coordinator.cleanup()
        }
        assertTrue("failed cleanup must keep owner thread pinned", coordinator.coreThread.isPinned)

        // Wait well beyond idle timeout: original owner must remain alive while teardown is incomplete.
        Thread.sleep(160L)
        assertTrue("original owner retired despite failed cleanup", originalOwner.isAlive)

        shouldFail.set(false)
        coordinator.cleanup()
        assertFalse("successful cleanup must release owner pin", coordinator.coreThread.isPinned)
        assertEquals(2, cleanupThreads.size)
        assertSame(originalOwner, cleanupThreads[0])
        assertSame(originalOwner, cleanupThreads[1])

        originalOwner.join(5_000L)
        assertFalse("unpinned owner thread should retire after cleanup succeeds", originalOwner.isAlive)
    }

    @Test fun nativeCleanupLinkageFailureKeepsOwnerPinnedThroughProductionPath() {
        // Production path (bridge == null): on the host JVM without JNI loaded, LibretroHost.nativeCleanup()
        // throws UnsatisfiedLinkError. cleanup() must propagate it and keep the owner thread pinned.
        val coordinator = LibretroCoreCoordinator(bridge = null, coreIdleTimeoutMs = 40L)
        coordinator.coreThread.setPinned(true)
        val originalOwner = coordinator.executeExclusive {
            coordinator.executeOnCoreThread { Thread.currentThread() }
        }
        assertTrue(coordinator.coreThread.isPinned)

        try {
            assertThrows(UnsatisfiedLinkError::class.java) {
                coordinator.cleanup()
            }
            assertTrue("linkage failure in nativeCleanup must keep owner pinned", coordinator.coreThread.isPinned)

            Thread.sleep(160L)
            assertTrue("original owner retired despite failed nativeCleanup", originalOwner.isAlive)
            val ownerAfterIdle = coordinator.executeExclusive {
                coordinator.executeOnCoreThread { Thread.currentThread() }
            }
            assertSame(originalOwner, ownerAfterIdle)
        } finally {
            coordinator.coreThread.setPinned(false)
            originalOwner.join(5_000L)
        }
        assertFalse("owner thread should retire once explicitly unpinned in test cleanup", originalOwner.isAlive)
    }

    @Test fun cancelledPacingSessionGatedBeforeSubmissionSubmitsZeroFrames() {
        val session1AtGate = CountDownLatch(1)
        val releaseSession1Gate = CountDownLatch(1)
        val session2Stepped = CountDownLatch(1)
        val session1Token = AtomicLong(0L)
        val totalSteps = AtomicInteger()
        val session2Ready = AtomicBoolean(false)

        val bridge = object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun stepFrame(): Boolean {
                totalSteps.incrementAndGet()
                if (session2Ready.get()) {
                    session2Stepped.countDown()
                }
                return true
            }
        }
        val coordinator = LibretroCoreCoordinator(bridge = bridge)
        assertTrue(coordinator.loadRom("synthetic.gba"))
        val controller = EmulationLoopController(coordinator = coordinator, joinTimeoutMs = 150L)

        // Gate session 1 AFTER loop entry check and BEFORE stepFrameForSession() submission.
        controller.beforeStepHookForTest = { token ->
            if (session1Token.compareAndSet(0L, token)) {
                session1AtGate.countDown()
                // Wait non-interruptibly for release so stop()'s interrupt cannot bypass the test gate.
                var done = false
                while (!done) {
                    try {
                        done = releaseSession1Gate.await(10, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        // Stay gated until the test explicitly releases session 1.
                    }
                }
            }
        }

        controller.start(rateProvider = { 1.0f })
        assertTrue("session 1 never reached pre-submission gate", session1AtGate.await(5, TimeUnit.SECONDS))

        // Stop session 1 while it is paused between entry check and frame submission.
        controller.stop()
        assertFalse(coordinator.emulationRunning)

        // Even direct coordinator admission with the stale token must submit zero frames.
        assertFalse(coordinator.stepFrameForSession(session1Token.get()))
        assertEquals(0, totalSteps.get())

        // Start session 2, then release session 1 before session 2 steps.
        val session2Gate = CountDownLatch(1)
        val session2AtGate = CountDownLatch(1)
        controller.beforeStepHookForTest = { token ->
            if (token != session1Token.get()) {
                session2AtGate.countDown()
                session2Gate.await(10, TimeUnit.SECONDS)
            }
        }
        controller.start(rateProvider = { 1.0f })
        assertTrue("session 2 never started", session2AtGate.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.emulationRunning)

        // Release session 1: it must exit with zero frames submitted and leave session 2 running.
        releaseSession1Gate.countDown()
        assertTrue("retiring session 1 thread did not exit", controller.awaitRetiringForTest(5_000L))
        assertEquals("cancelled session 1 must submit zero frames", 0, totalSteps.get())
        assertTrue("session 1 exit must not clear session 2 emulationRunning", coordinator.emulationRunning)

        // Now let session 2 step and stop cleanly.
        session2Ready.set(true)
        session2Gate.countDown()
        assertTrue("session 2 did not step a frame", session2Stepped.await(5, TimeUnit.SECONDS))
        controller.stop()
        assertFalse(coordinator.emulationRunning)
    }

    @Test fun twoPacingControllersSharingCoordinatorSupersedeCleanlyWithoutClobberingFlag() {
        val stepsAfterController1Stopped = AtomicInteger()
        val controller1Stopped = AtomicBoolean(false)
        val c1Stepped = CountDownLatch(1)
        val c2Stepped = CountDownLatch(1)

        val bridge = object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun stepFrame(): Boolean {
                if (!controller1Stopped.get()) {
                    c1Stepped.countDown()
                } else {
                    stepsAfterController1Stopped.incrementAndGet()
                    c2Stepped.countDown()
                }
                return true
            }
        }
        val coordinator = LibretroCoreCoordinator(bridge = bridge)
        assertTrue(coordinator.loadRom("synthetic.gba"))

        val controller1 = EmulationLoopController(coordinator = coordinator, joinTimeoutMs = 300L)
        val controller2 = EmulationLoopController(coordinator = coordinator, joinTimeoutMs = 300L)

        controller1.start(rateProvider = { 1.0f })
        assertTrue("controller 1 never stepped", c1Stepped.await(5, TimeUnit.SECONDS))
        assertTrue(coordinator.emulationRunning)
        assertTrue(controller1.isRunning)

        // Newer view starts BEFORE older view stops, superseding controller 1 on the shared coordinator.
        controller2.start(rateProvider = { 1.0f })
        assertTrue(coordinator.emulationRunning)
        assertFalse("superseded controller 1 must report not running", controller1.isRunning)
        assertTrue(controller2.isRunning)

        // Older view stops after newer view started: must NOT clear coordinator.emulationRunning!
        controller1.stop()
        assertEquals("controller 1 thread should have exited cleanly", 0, controller1.retiringCount)
        assertTrue("older controller.stop() must not clear newer controller's emulationRunning", coordinator.emulationRunning)
        assertTrue(controller2.isRunning)

        controller1Stopped.set(true)
        assertTrue("controller 2 never stepped after controller 1 stopped", c2Stepped.await(5, TimeUnit.SECONDS))
        assertTrue(stepsAfterController1Stopped.get() > 0)

        controller2.stop()
        assertFalse(controller2.isRunning)
        assertFalse(coordinator.emulationRunning)
    }
}
