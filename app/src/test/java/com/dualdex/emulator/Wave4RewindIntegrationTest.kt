package com.dualdex.emulator

import android.view.KeyEvent
import com.dualdex.L2PressAction
import com.dualdex.L2TriggerPressTracker
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.RewindPreferenceSynchronizer
import com.dualdex.retroachievements.RaHardcorePolicy
import com.dualdex.settings.RewindHotkey
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.TriggerShortcutMode
import com.dualdex.settings.effectiveRewindHotkey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class Wave4RewindIntegrationTest {

    private val romA = RomIdentity(
        sha256 = "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac",
        displayName = "Pokemon FireRed",
        md5 = "0123456789abcdef0123456789abcdef"
    )
    private val romB = RomIdentity(
        sha256 = "a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af",
        displayName = "Pokemon Emerald",
        md5 = "fedcba9876543210fedcba9876543210"
    )

    private class SyntheticRewindBridge : LibretroCoreBridge {
        var frameCounter = 0
        var activeState = ByteArray(1024)
        var failUnserialize = false
        var throwOnUnserialize: RuntimeException? = null
        var onUnserialize: (() -> Unit)? = null

        val stepThreads = Collections.synchronizedList(mutableListOf<String>())
        val serializeThreads = Collections.synchronizedList(mutableListOf<String>())
        val unserializeThreads = Collections.synchronizedList(mutableListOf<String>())
        val restoredStates = Collections.synchronizedList(mutableListOf<ByteArray>())

        override fun loadRom(romPath: String): Boolean {
            frameCounter = 0
            activeState = ByteArray(1024) { 0x10 }
            return true
        }

        override fun unloadRom(): Boolean {
            frameCounter = 0
            return true
        }

        override fun stepFrame(): Boolean {
            stepThreads += Thread.currentThread().name
            frameCounter++
            val state = ByteArray(1024) { (it and 0xFF).toByte() }
            state[0] = (frameCounter and 0xFF).toByte()
            state[1] = ((frameCounter ushr 8) and 0xFF).toByte()
            state[100] = (frameCounter * 7 and 0xFF).toByte()
            activeState = state
            return true
        }

        override fun serializeStateBytes(): ByteArray {
            serializeThreads += Thread.currentThread().name
            return activeState.copyOf()
        }

        override fun unserializeStateBytes(data: ByteArray): Boolean {
            unserializeThreads += Thread.currentThread().name
            onUnserialize?.invoke()
            throwOnUnserialize?.let { throw it }
            if (failUnserialize) return false
            activeState = data.copyOf()
            restoredStates += data.copyOf()
            return true
        }
    }

    @Test
    fun capturesAndRewindsConsecutivelyStrictlyOnOwnerThread() {
        val bridge = SyntheticRewindBridge()
        val buffer = RewindBuffer(maxBytes = 1024 * 1024, keyframeInterval = 2, captureIntervalFrames = 3)
        val coordinator = LibretroCoreCoordinator(bridge = bridge, rewindBuffer = buffer)

        try {
            assertFalse(coordinator.rewindEnabled)
            assertTrue(coordinator.loadVerifiedRom("firered.gba", romA))

            // Disabled by default: stepping frames must not capture anything.
            repeat(6) { assertTrue(coordinator.stepFrame()) }
            assertEquals(0, coordinator.rewindStats().frameCount)
            assertEquals(0, bridge.serializeThreads.size)

            // Enable rewind and advance 9 frames -> captures at frames 3, 6, 9 (total frames 9, 12, 15).
            coordinator.setRewindEnabled(true)
            assertTrue(coordinator.rewindEnabled)
            repeat(9) { assertTrue(coordinator.stepFrame()) }

            assertEquals(3, coordinator.rewindStats().frameCount)
            assertEquals(3, bridge.serializeThreads.size)

            // Every stepFrame and serializeStateBytes call ran on the single dedicated owner thread.
            val ownerThreadNames = (bridge.stepThreads + bridge.serializeThreads).toSet()
            assertEquals("All core calls must share the single owner thread", 1, ownerThreadNames.size)
            assertTrue(ownerThreadNames.single().startsWith("DualDexEmuCore-"))

            // Consecutive rewindStep() calls restore states in LIFO order on the same owner thread.
            val genBeforeRewind = coordinator.stateGeneration
            assertTrue(coordinator.rewindStep())
            assertEquals(15, bridge.activeState[0].toInt() and 0xFF)
            assertEquals(2, coordinator.rewindStats().frameCount)
            assertEquals(genBeforeRewind + 1L, coordinator.stateGeneration)

            assertTrue(coordinator.rewindStep())
            assertEquals(12, bridge.activeState[0].toInt() and 0xFF)
            assertEquals(1, coordinator.rewindStats().frameCount)
            assertEquals(genBeforeRewind + 2L, coordinator.stateGeneration)

            assertTrue(coordinator.rewindStep())
            assertEquals(9, bridge.activeState[0].toInt() and 0xFF)
            assertEquals(0, coordinator.rewindStats().frameCount)
            assertEquals(genBeforeRewind + 3L, coordinator.stateGeneration)

            // Buffer exhausted -> fails closed.
            assertFalse(coordinator.rewindStep())

            val allThreads = (bridge.stepThreads + bridge.serializeThreads + bridge.unserializeThreads).toSet()
            assertEquals("All serialize and unserialize calls must share the owner thread", 1, allThreads.size)
            assertEquals(3, bridge.restoredStates.size)
            assertArrayEquals(bridge.restoredStates[0], byteArrayOf(15, 0) + bridge.restoredStates[0].copyOfRange(2, 1024))
        } finally {
            coordinator.cleanup()
        }
    }

    @Test
    fun failedUnserializeClearsRemainingRewindHistoryFailClosed() {
        val bridge = SyntheticRewindBridge()
        val buffer = RewindBuffer(maxBytes = 1024 * 1024, keyframeInterval = 4, captureIntervalFrames = 1)
        val coordinator = LibretroCoreCoordinator(bridge = bridge, rewindBuffer = buffer)

        try {
            coordinator.setRewindEnabled(true)
            assertTrue(coordinator.loadVerifiedRom("firered.gba", romA))
            repeat(3) { assertTrue(coordinator.stepFrame()) }
            assertEquals(3, coordinator.rewindStats().frameCount)

            bridge.failUnserialize = true
            assertFalse(coordinator.rewindStep())
            assertEquals(0, coordinator.rewindStats().frameCount)
            assertEquals(0, coordinator.rewindStats().usedBytes)
        } finally {
            coordinator.cleanup()
        }
    }

    @Test
    fun hardcoreModeClearsRewindHistoryAndBlocksCaptureAndRestore() {
        val bridge = SyntheticRewindBridge()
        val buffer = RewindBuffer(maxBytes = 1024 * 1024, keyframeInterval = 4, captureIntervalFrames = 2)
        val coordinator = LibretroCoreCoordinator(bridge = bridge, rewindBuffer = buffer)

        try {
            coordinator.setRewindEnabled(true)
            assertTrue(coordinator.loadVerifiedRom("firered.gba", romA))
            repeat(6) { assertTrue(coordinator.stepFrame()) }
            assertEquals(3, coordinator.rewindStats().frameCount)

            coordinator.executeExclusive {
                coordinator.setRaHardcoreLocked(true)
            }
            assertFalse(coordinator.raHardcorePolicy.mayUseRewind)
            assertFalse(coordinator.rewindStats().enabled)
            assertEquals(0, coordinator.rewindStats().frameCount)
            assertEquals(0, coordinator.rewindStats().usedBytes)

            // Cannot capture or rewind while Hardcore is active, even if setRewindEnabled(true) is called.
            coordinator.setRewindEnabled(true)
            repeat(4) { assertTrue(coordinator.stepFrame()) }
            assertEquals(0, coordinator.rewindStats().frameCount)
            assertFalse(coordinator.rewindStep())

            // Disabling Hardcore restores rewind capture capability cleanly.
            coordinator.executeExclusive {
                coordinator.setRaHardcoreLocked(false)
            }
            assertTrue(coordinator.raHardcorePolicy.mayUseRewind)
            assertTrue(coordinator.rewindStats().enabled)
            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(1, coordinator.rewindStats().frameCount)
            assertTrue(coordinator.rewindStep())
        } finally {
            coordinator.cleanup()
        }
    }

    @Test
    fun romSwitchUnloadStateMutationsAndDisableClearRewindHistory() {
        val bridge = SyntheticRewindBridge()
        val buffer = RewindBuffer(maxBytes = 1024 * 1024, keyframeInterval = 4, captureIntervalFrames = 1)
        val coordinator = LibretroCoreCoordinator(bridge = bridge, rewindBuffer = buffer)

        try {
            coordinator.setRewindEnabled(true)
            assertTrue(coordinator.loadVerifiedRom("firered.gba", romA))
            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(2, coordinator.rewindStats().frameCount)

            // Switching to ROM B clears ROM A's history immediately.
            assertTrue(coordinator.loadVerifiedRom("emerald.gba", romB))
            assertEquals(0, coordinator.rewindStats().frameCount)
            assertEquals(romB.sha256, coordinator.rewindStats().boundRomSha256)
            assertFalse(coordinator.rewindStep())

            // External state mutations (loadState, resetCore, loadSaveRam) clear rewind history.
            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(2, coordinator.rewindStats().frameCount)
            assertTrue(coordinator.loadState("slot1.state"))
            assertEquals(0, coordinator.rewindStats().frameCount)

            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(2, coordinator.rewindStats().frameCount)
            coordinator.resetCore()
            assertEquals(0, coordinator.rewindStats().frameCount)

            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(2, coordinator.rewindStats().frameCount)
            assertTrue(coordinator.loadSaveRam("save.sav"))
            assertEquals(0, coordinator.rewindStats().frameCount)

            // Turning rewind OFF immediately clears buffered RAM snapshots.
            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(2, coordinator.rewindStats().frameCount)
            coordinator.setRewindEnabled(false)
            assertEquals(0, coordinator.rewindStats().frameCount)
            assertEquals(0, coordinator.rewindStats().usedBytes)
            assertFalse(coordinator.rewindStep())

            // Unloading ROM also clears and unbinds.
            coordinator.setRewindEnabled(true)
            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(2, coordinator.rewindStats().frameCount)
            assertTrue(coordinator.unloadRom())
            assertEquals(0, coordinator.rewindStats().frameCount)
            assertFalse(coordinator.rewindStep())
        } finally {
            coordinator.cleanup()
        }
    }

    @Test
    fun rewindSettingsAndChordDoNotConflictWithFastForward() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences()
        val settings = SettingsManager(prefs)
        assertFalse(settings.isRewindEnabled)
        assertEquals(RewindHotkey.SELECT_L1, settings.rewindHotkey)

        settings.isRewindEnabled = true
        settings.rewindHotkey = RewindHotkey.L2
        val reloaded = SettingsManager(prefs)
        assertTrue(reloaded.isRewindEnabled)
        assertEquals(RewindHotkey.L2, reloaded.rewindHotkey)

        val fired = mutableListOf<String>()
        val input = InputManager().apply {
            onChord = { fired += it.id }
        }

        // With rewindChordEnabled = false, SELECT + L1 passes through to the game without firing rewind.
        input.onKeyDown(KeyEvent.KEYCODE_BUTTON_SELECT)
        input.onKeyDown(KeyEvent.KEYCODE_BUTTON_L1)
        assertTrue(fired.isEmpty())
        assertEquals(InputManager.BTN_SELECT or InputManager.BTN_L, input.getCurrentMask())
        input.onKeyUp(KeyEvent.KEYCODE_BUTTON_L1)
        input.onKeyUp(KeyEvent.KEYCODE_BUTTON_SELECT)

        // With rewindChordEnabled = true, SELECT + L1 fires CHORD_REWIND and SELECT + R1 fires fast-forward.
        input.rewindChordEnabled = true
        input.onKeyDown(KeyEvent.KEYCODE_BUTTON_SELECT)
        input.onKeyDown(KeyEvent.KEYCODE_BUTTON_L1)
        assertEquals(listOf(InputManager.CHORD_REWIND), fired)
        assertEquals(InputManager.BTN_SELECT, input.getCurrentMask())
        input.onKeyUp(KeyEvent.KEYCODE_BUTTON_L1)

        input.onKeyDown(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals(listOf(InputManager.CHORD_REWIND, InputManager.CHORD_TOGGLE_FAST_FORWARD), fired)
        assertEquals(InputManager.BTN_SELECT, input.getCurrentMask())
        input.onKeyUp(KeyEvent.KEYCODE_BUTTON_R1)
        input.onKeyUp(KeyEvent.KEYCODE_BUTTON_SELECT)
    }

    @Test
    fun concurrentSetRewindEnabledFalseDuringRewindStepSerializesAndReEnablesCleanly() {
        val bridge = SyntheticRewindBridge()
        val buffer = RewindBuffer(maxBytes = 1024 * 1024, keyframeInterval = 4, captureIntervalFrames = 1)
        val coordinator = LibretroCoreCoordinator(bridge = bridge, rewindBuffer = buffer)

        try {
            coordinator.setRewindEnabled(true)
            assertTrue(coordinator.loadVerifiedRom("firered.gba", romA))
            repeat(3) { assertTrue(coordinator.stepFrame()) }
            assertEquals(3, coordinator.rewindStats().frameCount)

            val enteredUnserialize = CountDownLatch(1)
            val releaseUnserialize = CountDownLatch(1)
            bridge.onUnserialize = {
                enteredUnserialize.countDown()
                check(releaseUnserialize.await(5, TimeUnit.SECONDS))
            }

            val rewindResult = AtomicReference<Boolean?>()
            val rewindThread = Thread {
                rewindResult.set(coordinator.rewindStep())
            }
            val disableFinished = CountDownLatch(1)
            val disableThread = Thread {
                coordinator.setRewindEnabled(false)
                disableFinished.countDown()
            }

            rewindThread.start()
            assertTrue(enteredUnserialize.await(5, TimeUnit.SECONDS))

            disableThread.start()
            assertFalse(
                "setRewindEnabled(false) must wait for in-flight rewindStep() core lock",
                disableFinished.await(50, TimeUnit.MILLISECONDS)
            )

            releaseUnserialize.countDown()
            rewindThread.join(5_000)
            disableThread.join(5_000)

            assertFalse(rewindThread.isAlive)
            assertFalse(disableThread.isAlive)
            assertEquals(true, rewindResult.get())
            assertFalse(coordinator.rewindEnabled)
            assertEquals(0, coordinator.rewindStats().frameCount)

            // Re-enabling binds cleanly to current stateGeneration and captures new frames.
            bridge.onUnserialize = null
            coordinator.setRewindEnabled(true)
            assertTrue(coordinator.rewindEnabled)
            assertTrue(coordinator.rewindStats().enabled)
            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(2, coordinator.rewindStats().frameCount)
            assertTrue(coordinator.rewindStep())
            assertEquals(1, coordinator.rewindStats().frameCount)
        } finally {
            coordinator.cleanup()
        }
    }

    @Test
    fun unserializeExceptionRebindsRewindBufferInFinallySoSubsequentCapturesWork() {
        val bridge = SyntheticRewindBridge()
        val buffer = RewindBuffer(maxBytes = 1024 * 1024, keyframeInterval = 4, captureIntervalFrames = 1)
        val coordinator = LibretroCoreCoordinator(bridge = bridge, rewindBuffer = buffer)

        try {
            coordinator.setRewindEnabled(true)
            assertTrue(coordinator.loadVerifiedRom("firered.gba", romA))
            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(2, coordinator.rewindStats().frameCount)

            val genBeforeThrow = coordinator.stateGeneration
            bridge.throwOnUnserialize = RuntimeException("synthetic unserialize fault")
            try {
                coordinator.rewindStep()
                fail("Expected RuntimeException from unserializeStateBytes")
            } catch (e: RuntimeException) {
                assertEquals("synthetic unserialize fault", e.message)
            }

            assertTrue(coordinator.stateGeneration > genBeforeThrow)
            assertEquals(0, coordinator.rewindStats().frameCount)
            assertEquals(0, coordinator.rewindStats().usedBytes)

            // Buffer must be rebound to the new stateGeneration so subsequent captures and rewinds work.
            bridge.throwOnUnserialize = null
            repeat(2) { assertTrue(coordinator.stepFrame()) }
            assertEquals(2, coordinator.rewindStats().frameCount)
            assertTrue(coordinator.rewindStep())
            assertEquals(1, coordinator.rewindStats().frameCount)
        } finally {
            coordinator.cleanup()
        }
    }

    @Test
    fun effectiveRewindHotkeyReturnsOffUnderHardcoreAndRestoresWhenCleared() {
        val normalPolicy = RaHardcorePolicy(isHardcoreActive = false)
        val hardcorePolicy = RaHardcorePolicy(isHardcoreActive = true)

        assertEquals(
            RewindHotkey.SELECT_L1,
            effectiveRewindHotkey(rewindEnabled = true, configuredHotkey = RewindHotkey.SELECT_L1, policy = normalPolicy)
        )
        assertEquals(
            RewindHotkey.L2,
            effectiveRewindHotkey(rewindEnabled = true, configuredHotkey = RewindHotkey.L2, policy = normalPolicy)
        )
        assertEquals(
            RewindHotkey.OFF,
            effectiveRewindHotkey(rewindEnabled = false, configuredHotkey = RewindHotkey.SELECT_L1, policy = normalPolicy)
        )

        // Under Hardcore, configured hotkeys are never consumed (must return OFF).
        assertEquals(
            RewindHotkey.OFF,
            effectiveRewindHotkey(rewindEnabled = true, configuredHotkey = RewindHotkey.SELECT_L1, policy = hardcorePolicy)
        )
        assertEquals(
            RewindHotkey.OFF,
            effectiveRewindHotkey(rewindEnabled = true, configuredHotkey = RewindHotkey.L2, policy = hardcorePolicy)
        )

        // Turning Hardcore off restores the configured hotkey cleanly.
        assertEquals(
            RewindHotkey.L2,
            effectiveRewindHotkey(rewindEnabled = true, configuredHotkey = RewindHotkey.L2, policy = normalPolicy)
        )
    }

    @Test
    fun rewindPreferenceSynchronizerSerializesCoalescesHandlesTimeoutsAndConverges() = runBlocking {
        val prefs = RomDurableResumeTest.FakeSharedPreferences()
        val settings = SettingsManager(prefs)
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val firstApplyEntered = CountDownLatch(1)
        val releaseFirstApply = CountDownLatch(1)
        val concurrentWorkers = AtomicInteger(0)
        val maxConcurrentWorkers = AtomicInteger(0)
        val appliedHistory = Collections.synchronizedList(mutableListOf<Boolean>())
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val failNextAttempts = AtomicInteger(0)
        val throwTimeoutException = AtomicBoolean(false)

        try {
            val sync = RewindPreferenceSynchronizer(
                scope = scope,
                dispatcher = Dispatchers.IO,
                retryDelayMs = 1L,
                onError = { _, t -> errors += t }
            ) { enabled ->
                val cur = concurrentWorkers.incrementAndGet()
                maxConcurrentWorkers.updateAndGet { maxOf(it, cur) }
                try {
                    if (appliedHistory.isEmpty()) {
                        firstApplyEntered.countDown()
                        check(releaseFirstApply.await(5, TimeUnit.SECONDS))
                    }
                    if (failNextAttempts.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) {
                        if (throwTimeoutException.get()) {
                            throw TimeoutException("synthetic timeout")
                        }
                        throw LibretroCoreCoordinator.LockTimeoutException("synthetic contention")
                    }
                    appliedHistory += enabled
                } finally {
                    concurrentWorkers.decrementAndGet()
                }
            }

            // 1. Rapid concurrent toggles while first apply is stalled must serialize and converge to latest.
            settings.isRewindEnabled = true
            sync.requestSync { settings.isRewindEnabled }
            assertTrue(firstApplyEntered.await(5, TimeUnit.SECONDS))

            // Simulate interleaved toggles from MainActivity and SettingsScreenView while first write is in flight.
            val t1 = Thread {
                settings.isRewindEnabled = false
                sync.requestSync { settings.isRewindEnabled }
            }
            val t2 = Thread {
                settings.isRewindEnabled = true
                sync.requestSync { settings.isRewindEnabled }
            }
            t1.start()
            t1.join(5_000)
            t2.start()
            t2.join(5_000)
            settings.isRewindEnabled = false
            sync.requestSync { settings.isRewindEnabled }

            releaseFirstApply.countDown()
            withTimeout(5_000L) { sync.awaitIdleForTest() }

            assertEquals("Only one apply cycle may execute at a time", 1, maxConcurrentWorkers.get())
            assertEquals("Latest persisted value (false) must win", false, appliedHistory.last())

            // 2. Single transient LockTimeoutException retries once and converges without crashing.
            failNextAttempts.set(1)
            settings.isRewindEnabled = true
            sync.requestSync { settings.isRewindEnabled }
            withTimeout(5_000L) { sync.awaitIdleForTest() }
            assertEquals(1, errors.size)
            assertTrue(errors.single() is LibretroCoreCoordinator.LockTimeoutException)
            assertEquals(true, appliedHistory.last())

            // 3. Prolonged TimeoutException contention spanning >2 attempts automatically retries
            // and converges to false without crashing or needing another requestSync call.
            errors.clear()
            throwTimeoutException.set(true)
            failNextAttempts.set(3)
            settings.isRewindEnabled = false
            sync.requestSync { settings.isRewindEnabled }
            withTimeout(5_000L) { sync.awaitIdleForTest() }
            assertEquals(3, errors.size)
            assertTrue(errors.all { it is TimeoutException })
            assertEquals("Synchronizer must converge to false automatically once contention clears", false, appliedHistory.last())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun companionViewModelSyncRewindEnabledHandlesCoreLockTimeoutAndConverges() = runBlocking {
        val prefs = RomDurableResumeTest.FakeSharedPreferences()
        val settings = SettingsManager(prefs)
        val bridge = SyntheticRewindBridge()
        val coordinator = object : LibretroCoreCoordinator(
            bridge = bridge,
            rewindBuffer = RewindBuffer(maxBytes = 1024 * 1024, keyframeInterval = 4, captureIntervalFrames = 1)
        ) {
            val failOnce = AtomicBoolean(true)
            override fun <T> executeExclusive(timeoutMs: Long, block: () -> T): T {
                if (failOnce.compareAndSet(true, false)) {
                    throw LockTimeoutException("simulated 5s command timeout")
                }
                return super.executeExclusive(timeoutMs, block)
            }
        }
        val vm = CompanionViewModel(coreCoordinator = coordinator)
        try {
            settings.isRewindEnabled = true
            vm.syncRewindEnabled { settings.isRewindEnabled }
            withTimeout(5_000L) { vm.rewindPreferenceSynchronizer.awaitIdleForTest() }
            assertTrue("Coordinator must converge to true after timeout retry", coordinator.rewindEnabled)

            // Concurrent rapid toggling converges to latest persisted preference.
            settings.isRewindEnabled = false
            vm.syncRewindEnabled { settings.isRewindEnabled }
            settings.isRewindEnabled = true
            vm.syncRewindEnabled { settings.isRewindEnabled }
            settings.isRewindEnabled = false
            vm.syncRewindEnabled { settings.isRewindEnabled }
            withTimeout(5_000L) { vm.rewindPreferenceSynchronizer.awaitIdleForTest() }
            assertFalse(coordinator.rewindEnabled)
        } finally {
            coordinator.cleanup()
        }
    }

    @Test
    fun rewindPreferenceSynchronizerRethrowsCancellationException() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())
        val sync = RewindPreferenceSynchronizer(
            scope = scope,
            dispatcher = Dispatchers.Default,
            retryDelayMs = 1L,
            onError = { _, t -> errors += t }
        ) {
            throw CancellationException("job cancelled")
        }
        try {
            sync.requestSync { true }
            withTimeout(2_000L) { sync.awaitIdleForTest() }
            assertTrue("CancellationException must propagate, not be swallowed by onError", errors.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun l2PressTracksOwningActionAcrossHardcoreTransitionsAndReset() {
        var hardcore = true
        var rewindEnabled = true
        var shortcutMode = TriggerShortcutMode.HOLD_SPEED
        var rewindStarted = 0
        var rewindStopped = 0
        val holdSpeedWrites = mutableListOf<Float>()
        var currentHoldSpeed = 0f

        var fakeClockNs = 1_000_000_000L
        val holdSpeedState = com.dualdex.settings.HoldSpeedState()
        val tracker = L2TriggerPressTracker(
            effectiveRewindHotkey = {
                effectiveRewindHotkey(
                    rewindEnabled = rewindEnabled,
                    configuredHotkey = RewindHotkey.L2,
                    policy = RaHardcorePolicy(isHardcoreActive = hardcore)
                )
            },
            triggerShortcutMode = { shortcutMode },
            onTriggerRewind = { rewindStarted++ },
            onStopRewind = { rewindStopped++ },
            onSetHoldSpeed = { speed ->
                currentHoldSpeed = holdSpeedState.onTriggerHold(InputManager.Trigger.L2, speed > 0f)
                holdSpeedWrites += currentHoldSpeed
            }
        )
        val input = InputManager().apply {
            nanoClock = { fakeClockNs }
            onShortcut = { trigger ->
                if (trigger == InputManager.Trigger.L2) tracker.onL2ShortcutPressed()
            }
            onTriggerHold = { trigger, held ->
                if (trigger == InputManager.Trigger.L2) tracker.onL2HoldChanged(held)
            }
        }

        // 1. L2 pressed via key-down while Hardcore is ON -> HOLD_SPEED owns the press.
        // Hardcore clears mid-press AND analog threshold crosses >300ms later while key is still held:
        // owner MUST stay HOLD_SPEED (never overwritten by REWIND) and release clears HoldSpeedState.
        input.onKeyDown(KeyEvent.KEYCODE_BUTTON_L2)
        assertEquals(L2PressAction.HOLD_SPEED, tracker.activeAction)
        assertEquals(SettingsManager.HOLD_SLOW_SPEED, currentHoldSpeed, 0.001f)
        assertEquals(0, rewindStarted)

        hardcore = false // Restores effective RewindHotkey.L2 mid-press.
        fakeClockNs += 500_000_000L // Past 300ms cooldown.
        input.onTriggerAxes(1.0f, 0.0f) // Analog threshold while key still held.
        assertEquals(L2PressAction.HOLD_SPEED, tracker.activeAction)
        assertEquals(0, rewindStarted)

        input.onKeyUp(KeyEvent.KEYCODE_BUTTON_L2)
        assertEquals(L2PressAction.HOLD_SPEED, tracker.activeAction) // Still held via analog.
        input.onTriggerAxes(0.0f, 0.0f)
        assertEquals(L2PressAction.NONE, tracker.activeAction)
        assertEquals(0f, currentHoldSpeed, 0.001f)
        assertFalse(holdSpeedState.holdSlowActive)
        assertEquals(listOf(SettingsManager.HOLD_SLOW_SPEED, 0f), holdSpeedWrites)
        assertEquals(0, rewindStarted)
        assertEquals(0, rewindStopped)

        // 2. Separate physical press past cooldown while Hardcore is OFF -> REWIND owns the press.
        // Hardcore engages before release -> release stops rewind without touching holdSpeed.
        fakeClockNs += 500_000_000L
        holdSpeedWrites.clear()
        currentHoldSpeed = 2.0f // Simulate unrelated active state (e.g. R2) that must not be touched.
        input.onKeyDown(KeyEvent.KEYCODE_BUTTON_L2)
        assertEquals(L2PressAction.REWIND, tracker.activeAction)
        assertEquals(1, rewindStarted)
        assertTrue("Rewind press must not touch holdSpeed", holdSpeedWrites.isEmpty())

        hardcore = true // Rewind hotkey disappears mid-press.
        input.onKeyUp(KeyEvent.KEYCODE_BUTTON_L2)
        assertEquals(L2PressAction.NONE, tracker.activeAction)
        assertEquals(1, rewindStopped)
        assertTrue("Rewind release must not touch holdSpeed", holdSpeedWrites.isEmpty())
        assertEquals(2.0f, currentHoldSpeed, 0.001f)

        // 3. Reset on pause / focus loss / ROM unload unwinds active HOLD_SPEED and clears triggers.
        fakeClockNs += 500_000_000L
        currentHoldSpeed = 0f
        holdSpeedWrites.clear()
        input.onKeyDown(KeyEvent.KEYCODE_BUTTON_L2)
        assertEquals(L2PressAction.HOLD_SPEED, tracker.activeAction)
        assertEquals(SettingsManager.HOLD_SLOW_SPEED, currentHoldSpeed, 0.001f)

        tracker.reset()
        holdSpeedState.reset()
        input.resetTriggers()
        assertEquals(L2PressAction.NONE, tracker.activeAction)
        assertEquals(0f, currentHoldSpeed, 0.001f)

        // Stale release after reset is a safe no-op; subsequent press works cleanly.
        input.onKeyUp(KeyEvent.KEYCODE_BUTTON_L2)
        assertEquals(listOf(SettingsManager.HOLD_SLOW_SPEED, 0f), holdSpeedWrites)
    }
}
