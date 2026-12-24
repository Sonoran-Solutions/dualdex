package com.dualdex.emulator

import android.view.MotionEvent
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_B
import com.dualdex.emulator.InputManager.Companion.BTN_DOWN
import com.dualdex.emulator.InputManager.Companion.BTN_LEFT
import com.dualdex.emulator.InputManager.Companion.BTN_RIGHT
import com.dualdex.emulator.InputManager.Companion.BTN_START
import com.dualdex.emulator.InputManager.Companion.BTN_UP
import com.dualdex.emulator.TouchAutoHideController.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Floating stick, turbo and gamepad auto-hide. */
class TouchInputFeaturesTest {
    // ---- Stick maths ----

    private fun maskAt(degrees: Double, bias: Float, travel: Float = 1f): Int {
        val rad = Math.toRadians(degrees)
        return FloatingStickMath.mask(
            (cos(rad) * 100 * travel).toFloat(), (-sin(rad) * 100 * travel).toFloat(), 100f, FloatingStickConfig(bias)
        )
    }

    @Test
    fun evenBiasMatchesTheFixedDpad() {
        for (degrees in 0 until 360) {
            if (degrees % 45 == 22 || degrees % 45 == 23) continue // Sector edges, where rounding decides.
            val rad = Math.toRadians(degrees.toDouble())
            val expected = TouchControlsMath.dpadMask((cos(rad) * 100).toFloat(), (-sin(rad) * 100).toFloat(), 100f)
            assertEquals("$degrees", expected, maskAt(degrees.toDouble(), 0.5f))
        }
    }

    @Test
    fun zeroBiasIsFourWayAndHigherBiasWidensDiagonals() {
        for (degrees in 0 until 360) assertEquals(1, Integer.bitCount(maskAt(degrees.toDouble(), 0f)))
        assertEquals(BTN_RIGHT, maskAt(30.0, 0.3f))
        assertEquals(BTN_RIGHT or BTN_UP, maskAt(40.0, 0.3f))
        assertEquals(BTN_RIGHT or BTN_UP, maskAt(16.0, 0.7f))
        fun diagonals(bias: Float) = (0 until 360).count { Integer.bitCount(maskAt(it + 0.5, bias)) == 2 }
        assertTrue(diagonals(0.3f) < diagonals(0.5f) && diagonals(0.5f) < diagonals(0.7f))
        // Cardinals survive the widest allowed setting.
        assertEquals(BTN_UP, maskAt(90.0, 5f))
        assertEquals(FloatingStickConfig.DEFAULT_DIAGONAL_BIAS, FloatingStickConfig.clampBias(Float.NaN), 0f)
    }

    @Test
    fun deadzoneHoldsNothingAndIsCompensated() {
        assertEquals(0, maskAt(0.0, 0.5f, travel = 0.19f))
        assertEquals(BTN_RIGHT, maskAt(0.0, 0.5f, travel = 0.21f))
        assertEquals(StickVector.ZERO, FloatingStickMath.vector(19f, 0f, 100f))
        assertEquals("starts from zero", 0.0125f, FloatingStickMath.vector(21f, 0f, 100f).x, 0.001f)
        assertEquals(0.5f, FloatingStickMath.vector(0f, 60f, 100f).y, 0.001f)
        val beyond = FloatingStickMath.vector(300f, 400f, 100f)
        assertEquals("never exceeds full travel", 1f, hypot(beyond.x, beyond.y), 0.001f)
        for ((dx, radius) in listOf(Float.NaN to 100f, Float.POSITIVE_INFINITY to 100f, 50f to 0f, 50f to Float.NaN, 0f to 100f)) {
            assertEquals(0, FloatingStickMath.mask(dx, 0f, radius))
            assertEquals(StickVector.ZERO, FloatingStickMath.vector(dx, 0f, radius))
        }
    }

    // ---- Stick in the pointer tracker ----

    private val dock = RectPx(0, 0, 200, 60)
    private val geometry = TouchControlsLayoutEngine.compute(
        TouchControlsLayoutRequest(
            1000, 500, 1f, TouchControlsLayout.CORNER_ANCHORED_BOUNDED, floatingStick = true, passThroughRects = listOf(dock)
        )
    )
    private fun tracker() = TouchPointerTracker(geometry).apply { floatingStick = FloatingStickConfig() }

    @Test
    fun stickSpawnsWhereTheThumbLandsAndVanishesOnRelease() {
        val tracker = tracker()
        val down = tracker.onDown(0, 260f, 100f)
        assertTrue(down.claimSequence)
        assertEquals("landing presses nothing", 0, down.mask)
        assertEquals(FloatingStickState(260f, 100f, 260f, 100f), tracker.stickState)
        assertEquals(BTN_RIGHT, tracker.onMove(0, 290f, 100f).mask)
        assertEquals(BTN_UP, tracker.onMove(0, 260f, 70f).mask)
        assertEquals(0, tracker.onUp(0, 260f, 70f).mask)
        assertNull(tracker.stickState)

        // The next touch gets a fresh anchor.
        assertEquals(0, tracker.onDown(0, 220f, 200f).mask)
        assertEquals(220f, tracker.stickState?.anchorX ?: 0f, 0f)
        assertEquals(0, tracker.onCancel().mask)
        assertNull(tracker.stickState)
    }

    @Test
    fun anchorTrailsAFastThumbSoReversingIsImmediate() {
        val tracker = tracker()
        tracker.onDown(0, 100f, 100f)
        assertEquals(BTN_RIGHT, tracker.onMove(0, 280f, 100f).mask)
        val travel = (geometry.dpad?.radius ?: 0f) * FloatingStickMath.TRAVEL
        assertEquals(280f - travel, tracker.stickState?.anchorX ?: 0f, 0.01f)
        assertEquals(BTN_LEFT, tracker.onMove(0, 280f - travel * 1.5f, 100f).mask)
    }

    @Test
    fun stickKeepsOutOfButtonsDocksAndTheRightSide() {
        val tracker = tracker()
        assertFalse("docked companion", tracker.onDown(0, 100f, 30f).claimSequence)
        assertFalse("right side", tracker.onDown(0, 500f, 100f).claimSequence)
        val start = geometry.buttons.single { it.bit == BTN_START }.rect
        assertEquals(BTN_START, tracker.onDown(0, start.centerX, start.centerY).mask)
        assertNull(tracker.stickState)
    }

    @Test
    fun theDpadSlopRingYieldsToExcludedAreas() {
        val dpad = geometry.dpad ?: throw AssertionError()
        val slopX = dpad.centerX + dpad.radius * 1.1f
        // A docked pane that starts just outside the pad and covers the pad's own right edge too.
        val paneLeft = (dpad.centerX + dpad.radius * 0.5f).toInt()
        fun trackerWith(pass: List<RectPx>, exclusions: List<RectPx>) = TouchPointerTracker(
            TouchControlsLayoutEngine.compute(
                TouchControlsLayoutRequest(
                    1000, 500, 1f, TouchControlsLayout.CORNER_ANCHORED_BOUNDED, floatingStick = true,
                    passThroughRects = pass, exclusions = exclusions
                )
            )
        ).apply { floatingStick = FloatingStickConfig() }

        assertTrue("open space claims slop", trackerWith(emptyList(), emptyList()).onDown(0, slopX, dpad.centerY).claimSequence)
        val tracker = trackerWith(listOf(RectPx(paneLeft, 0, 1000, 500)), emptyList())
        assertFalse("slop over the pane", tracker.onDown(0, slopX, dpad.centerY).claimSequence)
        val drawnEdge = dpad.centerX + dpad.radius * FloatingStickMath.TRAVEL
        assertFalse("just outside the drawn stick", tracker.onDown(0, drawnEdge + 1f, dpad.centerY).claimSequence)
        assertTrue("the drawn stick itself", tracker.onDown(0, drawnEdge - 1f, dpad.centerY).claimSequence)
    }

    @Test
    fun theSlopRingNeverTakesDsStylusInput() {
        val video = RectPx(120, 0, 632, 192)
        val request = TouchControlsLayoutRequest(
            1000, 500, 1f, TouchControlsLayout.CORNER_ANCHORED_BOUNDED, console = TouchConsoleProfile.NDS,
            videoViewport = video, floatingStick = true,
            customLayout = TouchCustomLayout.DEFAULT.with(TouchControlId.DPAD, TouchControlPlacement(0.3f, 0.35f))
        )
        val g = TouchControlsLayoutEngine.compute(request)
        val dpad = g.dpad ?: throw AssertionError()
        val screen = TouchConsoleProfile.NDS.touchScreenRect(video) ?: throw AssertionError()
        val tracker = TouchPointerTracker(g).apply { floatingStick = FloatingStickConfig() }
        var checked = 0
        for (degrees in 0 until 360 step 5) for (reach in listOf(0.8f, 1f, 1.2f)) {
            val x = dpad.centerX + dpad.radius * reach * cos(Math.toRadians(degrees.toDouble())).toFloat()
            val y = dpad.centerY + dpad.radius * reach * sin(Math.toRadians(degrees.toDouble())).toFloat()
            if (!screen.contains(x, y)) continue
            checked++
            assertFalse("$degrees x$reach", tracker.onDown(0, x, y).claimSequence)
        }
        assertTrue("the ring reaches the screen", checked > 0)
    }

    @Test
    fun onlyOneStickAndButtonsStillChord() {
        val tracker = tracker()
        val a = geometry.buttons.single { it.bit == BTN_A }.rect
        tracker.onDown(0, 260f, 100f)
        tracker.onMove(0, 260f, 140f)
        assertEquals(BTN_DOWN, tracker.onPointerDown(1, 220f, 200f).mask)
        assertEquals("a second left touch does nothing", BTN_DOWN, tracker.onMove(1, 290f, 200f).mask)
        assertEquals(BTN_DOWN or BTN_A, tracker.onPointerDown(2, a.centerX, a.centerY).mask)
        assertEquals(BTN_A, tracker.onPointerUp(0, 260f, 140f).mask)
    }

    @Test
    fun withoutAStickZoneTheFixedDpadIsUnchanged() {
        val fixed = TouchControlsLayoutEngine.compute(TouchControlsLayoutRequest(1000, 500, 1f, TouchControlsLayout.CORNER_ANCHORED_BOUNDED))
        assertNull(fixed.stickZone)
        assertEquals(fixed, geometry.copy(stickZone = null, blocked = emptyList()))
        val tracker = TouchPointerTracker(fixed).apply { floatingStick = FloatingStickConfig() }
        val dpad = fixed.dpad ?: throw AssertionError()
        assertEquals(BTN_RIGHT, tracker.onDown(0, dpad.centerX + dpad.radius * 0.6f, dpad.centerY).mask)
        assertNull(tracker.stickState)
    }

    // ---- Turbo ----

    private fun scheduler(buttons: Int, cadence: TurboCadence = TurboCadence.HZ_15) =
        TurboInputScheduler().apply { config = TurboConfig(buttons, cadence) }

    private fun TurboInputScheduler.pattern(mask: Int, frames: LongRange) =
        frames.joinToString("") { if (output(mask, it) and mask != 0) "#" else "." }

    @Test
    fun turboPulsesAtTheConfiguredCadence() {
        // The first press runs through the next whole frame; after that the cycle is exact.
        assertEquals("###..##..##..", scheduler(BTN_A, TurboCadence.HZ_15).pattern(BTN_A, 100L..112L))
        assertEquals("###.##.##.", scheduler(BTN_A, TurboCadence.HZ_20).pattern(BTN_A, 7L..16L))
        assertEquals("##.#.#.#", scheduler(BTN_A, TurboCadence.HZ_30).pattern(BTN_A, 0L..7L))
        assertEquals(listOf(30, 20, 15), TurboCadence.values().map { 60 / it.periodFrames })
    }

    @Test
    fun turboDependsOnlyOnFramesNotOnHowOftenItIsPolled() {
        val everyFrame = scheduler(BTN_A)
        val twicePerFrame = scheduler(BTN_A)
        for (frame in 0L..40L) {
            val expected = everyFrame.output(BTN_A, frame)
            assertEquals(expected, twicePerFrame.output(BTN_A, frame))
            assertEquals(expected, twicePerFrame.output(BTN_A, frame))
        }
        // A 120 Hz display skips nothing and a stalled one rejoins the same cycle.
        val sparse = scheduler(BTN_A)
        sparse.output(BTN_A, 0L)
        val reference = scheduler(BTN_A)
        val full = (0L..41L).map { reference.output(BTN_A, it) }
        assertEquals(full[41], sparse.output(BTN_A, 41L))
    }

    @Test
    fun normalButtonsAreNeverDroppedAndReleasesAreImmediate() {
        val turbo = scheduler(BTN_A)
        for (frame in 0L..20L) {
            assertEquals("B is held solid", BTN_B or BTN_RIGHT, turbo.output(BTN_A or BTN_B or BTN_RIGHT, frame) and BTN_A.inv())
        }
        assertEquals(0, turbo.output(0, 21L))
        // Every new press starts pressed, whatever phase the last one ended in.
        for (frame in 22L..60L step 2) {
            assertEquals(BTN_A, turbo.output(BTN_A, frame))
            assertEquals(0, turbo.output(0, frame + 1))
        }
    }

    @Test
    fun eachTurboButtonKeepsItsOwnPhase() {
        val turbo = scheduler(BTN_A or BTN_B)
        turbo.output(BTN_A, 0L)
        turbo.output(BTN_A, 1L)
        turbo.output(BTN_A, 2L)
        assertEquals("A is between shots, B just landed", BTN_B, turbo.output(BTN_A or BTN_B, 3L))
        turbo.reset()
        assertEquals("a reset forgets the phase", BTN_A or BTN_B, turbo.output(BTN_A or BTN_B, 4L))
    }

    @Test
    fun hardcoreTurnsTurboIntoNormalHolds() {
        val config = TurboConfig(BTN_A or BTN_B, TurboCadence.HZ_30)
        assertEquals(config, config.effective(hardcoreActive = false))
        val locked = TurboInputScheduler().apply { this.config = config.effective(hardcoreActive = true) }
        for (frame in 0L..20L) assertEquals(BTN_A, locked.output(BTN_A, frame))
    }

    // ---- Auto-hide ----

    @Test
    fun gamepadInputFadesThenHides() {
        val hide = TouchAutoHideController(fadeMs = 200L)
        assertEquals(1f, hide.alphaAt(0L), 0f)
        assertTrue(hide.onGamepadInput(1000L))
        assertEquals(Phase.FADING, hide.phase)
        assertEquals(1f, hide.alphaAt(1000L), 0f)
        assertEquals(0.5f, hide.alphaAt(1100L), 0.001f)
        assertFalse("more input does not restart the fade", hide.onGamepadInput(1150L))
        assertEquals(0.25f, hide.alphaAt(1150L), 0.001f)
        assertEquals(0f, hide.alphaAt(1200L), 0f)
        assertEquals(Phase.HIDDEN, hide.phase)
        assertFalse(hide.onGamepadInput(5000L))
    }

    @Test
    fun aTouchRestoresInstantlyFromAnyPhase() {
        val hide = TouchAutoHideController(fadeMs = 200L)
        assertFalse("nothing to restore", hide.restore())
        hide.onGamepadInput(0L)
        hide.alphaAt(100L)
        assertTrue(hide.restore())
        assertEquals(1f, hide.alphaAt(100L), 0f)
        hide.onGamepadInput(1000L)
        hide.alphaAt(2000L)
        assertEquals(Phase.HIDDEN, hide.phase)
        assertTrue(hide.restore())
        assertEquals(1f, hide.alphaAt(2000L), 0f)
        assertTrue("and the gamepad can hide it again", hide.onGamepadInput(3000L))
    }

    /** Mirrors the activity: every event passes the gate before the overlay's pointer tracker sees it. */
    @Test
    fun theTouchThatRestoresHiddenControlsActivatesNothing() {
        val controls = TouchControlsLayoutEngine.compute(
            TouchControlsLayoutRequest(1000, 500, 1f, TouchControlsLayout.CORNER_ANCHORED_BOUNDED, rewindAvailable = true)
        )
        val rewind = controls.utility(TouchUtilityAction.REWIND)?.hitRect ?: throw AssertionError()
        val a = controls.buttons.single { it.bit == BTN_A }.rect
        for (end in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            val tracker = TouchPointerTracker(controls)
            val gate = TouchRestoreGestureGate()
            var hidden = true
            var restores = 0
            val activated = mutableListOf<Any>()
            fun send(action: Int, pointer: Int, x: Float, y: Float) {
                if (gate.consumes(action) { hidden }) {
                    if (action == MotionEvent.ACTION_DOWN) { hidden = false; restores++ }
                    return
                }
                val result = when (action) {
                    MotionEvent.ACTION_DOWN -> tracker.onDown(pointer, x, y)
                    MotionEvent.ACTION_POINTER_DOWN -> tracker.onPointerDown(pointer, x, y)
                    MotionEvent.ACTION_MOVE -> tracker.onMove(pointer, x, y)
                    MotionEvent.ACTION_POINTER_UP -> tracker.onPointerUp(pointer, x, y)
                    MotionEvent.ACTION_CANCEL -> tracker.onCancel()
                    else -> tracker.onUp(pointer, x, y)
                }
                if (result.mask != 0) activated += result.mask
                activated.addAll(tracker.pressedUtilities)
                result.utilityAction?.let { activated += it }
            }

            send(MotionEvent.ACTION_DOWN, 0, rewind.centerX, rewind.centerY)
            assertFalse("controls are back at once", hidden)
            send(MotionEvent.ACTION_MOVE, 0, a.centerX, a.centerY)
            send(MotionEvent.ACTION_POINTER_DOWN, 1, a.centerX, a.centerY)
            send(MotionEvent.ACTION_POINTER_UP, 1, a.centerX, a.centerY)
            send(MotionEvent.ACTION_MOVE, 0, rewind.centerX, rewind.centerY)
            send(end, 0, rewind.centerX, rewind.centerY)
            assertEquals("the whole gesture is swallowed", emptyList<Any>(), activated)

            send(MotionEvent.ACTION_DOWN, 0, rewind.centerX, rewind.centerY)
            assertEquals("a fresh touch plays", listOf<Any>(TouchUtilityAction.REWIND), activated)
            assertEquals(1, restores)
        }
    }

    @Test
    fun disablingAutoHideShowsTheControlsAndIgnoresGamepads() {
        val hide = TouchAutoHideController(fadeMs = 200L)
        hide.onGamepadInput(0L)
        hide.alphaAt(500L)
        hide.enabled = false
        assertEquals(Phase.SHOWN, hide.phase)
        assertFalse(hide.onGamepadInput(600L))
        assertEquals(1f, hide.alphaAt(900L), 0f)
    }
}
