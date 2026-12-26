package com.dualdex.emulator

import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_B
import com.dualdex.emulator.InputManager.Companion.BTN_LEFT
import com.dualdex.emulator.InputManager.Companion.BTN_RIGHT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Turbo as the core sees it: the native button mask at the start of every emulated frame. */
class TouchTurboRouterTest {
    private val frames = ArrayList<Int>()

    private inner class FakeCore : LibretroCoreCoordinator(
        bridge = object : LibretroCoreBridge {
            override fun loadRom(romPath: String): Boolean {
                duringLoad()
                return true
            }
            override fun stepFrame(): Boolean {
                frames += native
                return true
            }
        }
    ) {
        override fun setInputButtons(buttonMask: Int) { native = buttonMask }
    }

    @Volatile private var native = 0
    private var duringLoad: () -> Unit = {}
    private val previousProvider = ControllerInputRouter.coordinatorProvider
    private lateinit var core: LibretroCoreCoordinator
    private lateinit var scope: CoroutineScope
    private lateinit var input: InputManager

    @Before
    fun setUp() = start()

    private fun start() {
        core = FakeCore()
        ControllerInputRouter.coordinatorProvider = { core }
        ControllerInputRouter.reset()
        assertTrue(core.loadRom("synthetic.gba"))
        frames.clear()
        scope = CoroutineScope(Job())
        ControllerInputRouter.driveTurbo(scope)
        input = InputManager()
    }

    @After
    fun tearDown() {
        scope.cancel()
        ControllerInputRouter.reset()
        ControllerInputRouter.coordinatorProvider = previousProvider
    }

    private fun step(count: Int) = repeat(count) { assertTrue(core.stepFrame()) }
    private fun pattern(bit: Int = BTN_A) = frames.joinToString("") { if (it and bit != 0) "#" else "." }
    private fun activateHardcore() = core.executeExclusive { core.setRaHardcoreLocked(true) }

    @Test
    fun everyEmulatedFrameSeesTheExactCadence() {
        val expected = mapOf(
            TurboCadence.HZ_30 to "##.#.#.#.#.#", TurboCadence.HZ_20 to "###.##.##.##", TurboCadence.HZ_15 to "###..##..##."
        )
        for ((cadence, frames12) in expected) {
            tearDown()
            start()
            input.touchTurbo = TurboConfig(BTN_A, cadence)
            input.touchMask = BTN_A
            step(12)
            assertEquals(cadence.label, frames12, pattern())
        }
    }

    /** At a 30 Hz refresh the old display-driven pulse sampled frames 0, 1, 3, 5, 7... and held A for seconds. */
    @Test
    fun aThirtyHertzDisplayDoesNotAliasThirtyHertzTurbo() {
        input.touchTurbo = TurboConfig(BTN_A, TurboCadence.HZ_30)
        input.touchMask = BTN_A
        step(1)
        repeat(120) { refresh ->
            step(2)
            // The view only ever republishes what is held, once per refresh.
            input.touchMask = if (refresh % 2 == 0) BTN_A or BTN_RIGHT else BTN_A
        }
        assertEquals("##" + ".#".repeat(119) + ".", pattern())
    }

    @Test
    fun hardcoreActivationMidHoldCutsThePulsesInEveryPhase() {
        for (cadence in TurboCadence.values()) for (heldFrames in 0..9) {
            tearDown()
            start()
            val name = "$cadence after $heldFrames"
            input.touchTurbo = TurboConfig(BTN_A, cadence)
            input.touchMask = BTN_A or BTN_B
            step(heldFrames)
            frames.clear()

            // No settings or UI update runs: the policy alone must stop the pulses.
            activateHardcore()
            assertEquals("$name: native mask", BTN_B, native)
            step(10)
            input.touchMask = BTN_A or BTN_B or BTN_RIGHT // Same finger, stale turbo config.
            step(10)
            assertEquals("$name: assisted frames", ".".repeat(20), pattern())
            assertEquals("$name: ordinary holds continue", "#".repeat(20), pattern(BTN_B))

            input.touchMask = 0
            frames.clear()
            input.touchMask = BTN_A
            step(12)
            assertEquals("$name: a new press is a plain hold", "#".repeat(12), pattern())
        }
    }

    /** Loading an armed ROM activates Hardcore after its generation change, with no save restore to follow. */
    @Test
    fun loadingAnArmedRomCutsATurboHoldBeforeTheFirstProtectedFrame() {
        val identity = RomIdentity(sha256 = "a".repeat(64), displayName = "Synthetic", md5 = "b".repeat(32))
        for (pressedDuringLoad in listOf(false, true)) {
            tearDown()
            start()
            val name = "pressed during load: $pressedDuringLoad"
            input.touchTurbo = TurboConfig(BTN_A, TurboCadence.HZ_30)
            val press = { input.touchMask = BTN_A or BTN_B }
            if (pressedDuringLoad) duringLoad = press else press()
            core.armRaHardcore(true)
            assertTrue(core.loadVerifiedRom("synthetic.gba", identity))
            duringLoad = {}

            assertTrue(name, core.raHardcorePolicy.isHardcoreActive)
            assertEquals("$name: native mask", BTN_B, native)
            step(10)
            assertEquals("$name: assisted frames", ".".repeat(10), pattern())
            assertEquals("$name: ordinary holds continue", "#".repeat(10), pattern(BTN_B))
        }
    }

    @Test
    fun aGamepadPressIsDeliveredWhileARevokedTurboTouchIsStillDown() {
        val key = android.view.KeyEvent.KEYCODE_BUTTON_A
        input.touchTurbo = TurboConfig(BTN_A, TurboCadence.HZ_30)
        input.touchMask = BTN_A
        step(3)
        activateHardcore()
        assertEquals(0, native)

        input.onKeyDown(key)
        assertEquals("the real press goes through at once", BTN_A, native)
        frames.clear()
        step(6)
        assertEquals("######", pattern())
        input.onKeyUp(key)
        assertEquals("the revoked touch is still revoked", 0, native)

        // Lifting the finger under a gamepad hold ends the revocation without disturbing the hold.
        input.onKeyDown(key)
        input.touchMask = 0
        assertEquals(BTN_A, native)
        input.touchMask = BTN_A
        input.onKeyUp(key)
        assertEquals("a new touch is a plain hold", BTN_A, native)
        input.touchMask = 0
        assertEquals(0, native)
    }

    @Test
    fun aRevokedTurboTouchStaysReleasedAfterHardcoreEndsUntilItIsLifted() {
        input.touchTurbo = TurboConfig(BTN_A, TurboCadence.HZ_30)
        input.touchMask = BTN_A
        step(3)
        activateHardcore()
        core.executeExclusive { core.setRaHardcoreLocked(false) }
        assertFalse(core.raHardcorePolicy.isHardcoreActive)
        frames.clear()

        input.touchMask = BTN_A or BTN_B
        assertEquals("native mask", BTN_B, native)
        step(10)
        input.touchMask = BTN_A
        step(10)
        assertEquals("A was never lifted", ".".repeat(20), pattern())
        assertEquals("B is an ordinary hold", "#".repeat(10) + ".".repeat(10), pattern(BTN_B))

        input.touchMask = 0
        frames.clear()
        input.touchMask = BTN_A
        step(8)
        assertEquals("a new press pulses again", "##.#.#.#", pattern())
    }

    @Test
    fun aPublicationRacingWithHardcoreActivationNeverLeaksAPulse() {
        input.touchTurbo = TurboConfig(BTN_A, TurboCadence.HZ_30)
        repeat(50) {
            tearDown()
            start()
            input.touchTurbo = TurboConfig(BTN_A, TurboCadence.HZ_30)
            input.touchMask = BTN_A
            val stop = AtomicBoolean(false)
            val publisher = thread {
                var extra = 0
                while (!stop.get()) {
                    extra = extra xor BTN_RIGHT
                    input.touchMask = BTN_A or extra
                }
            }
            try {
                step(5)
                activateHardcore()
                frames.clear()
                step(20)
            } finally {
                stop.set(true)
                publisher.join()
            }
            assertEquals(".".repeat(20), pattern())
        }
    }

    @Test
    fun aGamepadHoldingTheSameButtonKeepsItSolid() {
        input.touchTurbo = TurboConfig(BTN_A or BTN_B, TurboCadence.HZ_30)
        input.touchMask = BTN_A or BTN_B
        input.onKeyDown(android.view.KeyEvent.KEYCODE_BUTTON_A)
        step(8)
        assertEquals("########", pattern(BTN_A))
        assertEquals("##.#.#.#", pattern(BTN_B))
    }

    @Test
    fun releasesAreImmediateAndAPausedGameDoesNotPulse() {
        input.touchTurbo = TurboConfig(BTN_A, TurboCadence.HZ_30)
        input.touchMask = BTN_A
        assertEquals(BTN_A, native)
        input.touchMask = 0
        assertEquals(0, native)
        input.touchMask = BTN_A
        step(3)
        val paused = native
        Thread.sleep(50)
        assertEquals(paused, native)
        input.releaseAllInputs()
        assertEquals(0, native)
        assertEquals(0, ControllerInputRouter.getPhysicalMask())
    }

    @Test
    fun pulsesNeverDropAnAutomatedPress() = runBlocking {
        input.touchTurbo = TurboConfig(BTN_A, TurboCadence.HZ_30)
        input.touchMask = BTN_A
        var checked = 0
        ControllerInputRouter.sendAutomatedFrameButton(BTN_LEFT, 0, waitFrames = {
            if (checked == 0) {
                frames.clear()
                step(6)
                checked = frames.count { it and BTN_LEFT != 0 }
            }
            true
        })
        assertEquals(6, checked)
        assertEquals(0, native and BTN_LEFT)
        step(2)
        frames.clear()
        step(6)
        assertEquals("pulses resume", 3, frames.count { it and BTN_A != 0 })
    }
}
