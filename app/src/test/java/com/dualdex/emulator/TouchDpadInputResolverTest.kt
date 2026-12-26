package com.dualdex.emulator

import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_DOWN
import com.dualdex.emulator.InputManager.Companion.BTN_LEFT
import com.dualdex.emulator.InputManager.Companion.BTN_RIGHT
import com.dualdex.emulator.InputManager.Companion.BTN_UP
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchDpadInputResolverTest {
    private val r = 100f

    /** Counter-clockwise from the right, as on paper; the resolver itself takes +dy as down. */
    private fun at(degrees: Double, bias: Float = 45f, distance: Float = 60f): Int {
        val rad = Math.toRadians(degrees)
        return TouchDpadInputResolver.resolve(
            (cos(rad) * distance).toFloat(), (-sin(rad) * distance).toFloat(), r, 0.20f, bias
        )
    }

    @Test
    fun deadzoneIsExclusiveOfItsEdge() {
        for (deadzone in listOf(0.10f, 0.20f, 0.38f)) {
            assertEquals(0, TouchDpadInputResolver.resolve(0f, 0f, r, deadzone))
            assertEquals(0, TouchDpadInputResolver.resolve(r * deadzone - 0.01f, 0f, r, deadzone))
            assertEquals(BTN_RIGHT, TouchDpadInputResolver.resolve(r * deadzone, 0f, r, deadzone))
        }
    }

    @Test
    fun outerSlopIsInclusiveAndOnlySteerIgnoresIt() {
        val edge = r * TouchControlsLayoutEngine.DPAD_SLOP
        assertEquals(BTN_UP, TouchDpadInputResolver.resolve(0f, -edge, r))
        assertEquals(0, TouchDpadInputResolver.resolve(0f, -edge - 0.01f, r))
        assertEquals(BTN_UP, TouchDpadInputResolver.steer(0f, -edge * 3f, r))
    }

    @Test
    fun cardinalsAreCleanAtEveryBias() {
        for (bias in listOf(22.5f, 45f, 60f)) {
            assertEquals(BTN_RIGHT, at(0.0, bias))
            assertEquals(BTN_UP, at(90.0, bias))
            assertEquals(BTN_LEFT, at(180.0, bias))
            assertEquals(BTN_DOWN, at(270.0, bias))
        }
    }

    @Test
    fun diagonalSectorsAreExactlyAsWideAsTheBias() {
        val quadrants = listOf(
            Triple(BTN_RIGHT, BTN_UP, 0.0), Triple(BTN_UP, BTN_LEFT, 90.0),
            Triple(BTN_LEFT, BTN_DOWN, 180.0), Triple(BTN_DOWN, BTN_RIGHT, 270.0)
        )
        for (bias in listOf(22.5f, 45f, 60f)) for ((first, second, start) in quadrants) {
            val enter = start + 45.0 - bias / 2.0
            val leave = start + 45.0 + bias / 2.0
            assertEquals("$bias at $enter", first, at(enter - 0.01, bias))
            assertEquals("$bias at $enter", first or second, at(enter + 0.01, bias))
            assertEquals(first or second, at(start + 45.0, bias))
            assertEquals("$bias at $leave", first or second, at(leave - 0.01, bias))
            assertEquals("$bias at $leave", second, at(leave + 0.01, bias))
        }
        // 30 degrees off the axis: a diagonal only while the sectors are balanced or wide.
        assertEquals(listOf(BTN_RIGHT, BTN_RIGHT or BTN_UP, BTN_RIGHT or BTN_UP), listOf(22.5f, 45f, 60f).map { at(30.0, it) })
    }

    @Test
    fun everyTouchIsSymmetricAndNeverOpposed() {
        fun flipX(m: Int) = (m and (BTN_UP or BTN_DOWN)) or
            (if (m and BTN_LEFT != 0) BTN_RIGHT else 0) or (if (m and BTN_RIGHT != 0) BTN_LEFT else 0)
        fun flipY(m: Int) = (m and (BTN_LEFT or BTN_RIGHT)) or
            (if (m and BTN_UP != 0) BTN_DOWN else 0) or (if (m and BTN_DOWN != 0) BTN_UP else 0)
        for (bias in listOf(22.5f, 33f, 45f, 60f)) for (x in 0..130 step 2) for (y in 0..130 step 2) {
            val dx = x + 0.5f
            val dy = y + 0.5f
            val m = TouchDpadInputResolver.resolve(dx, dy, r, 0.2f, bias)
            assertEquals(flipX(m), TouchDpadInputResolver.resolve(-dx, dy, r, 0.2f, bias))
            assertEquals(flipY(m), TouchDpadInputResolver.resolve(dx, -dy, r, 0.2f, bias))
            assertEquals(flipX(flipY(m)), TouchDpadInputResolver.resolve(-dx, -dy, r, 0.2f, bias))
            assertFalse(m and BTN_UP != 0 && m and BTN_DOWN != 0)
            assertFalse(m and BTN_LEFT != 0 && m and BTN_RIGHT != 0)
        }
    }

    @Test
    fun nonFiniteInputIsSafe() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            for (f in listOf(TouchDpadInputResolver::resolve, TouchDpadInputResolver::steer)) {
                assertEquals(0, f(bad, 0f, r, 0.2f, 45f))
                assertEquals(0, f(60f, bad, r, 0.2f, 45f))
                assertEquals(0, f(60f, 0f, bad, 0.2f, 45f))
                assertEquals("calibration falls back to the default", BTN_RIGHT, f(60f, 0f, r, bad, bad))
                assertEquals(0, f(19f, 0f, r, bad, bad))
            }
        }
        assertEquals(0, TouchDpadInputResolver.resolve(60f, 0f, 0f))
        assertEquals(0, TouchDpadInputResolver.resolve(60f, 0f, -5f))
        // Out-of-range calibration clamps rather than disabling the pad.
        assertEquals(BTN_RIGHT, TouchDpadInputResolver.resolve(38f, 0f, r, 5f))
    }

    @Test
    fun trackerUsesTheCalibrationAndKeepsSteeringPastTheSlop() {
        val geometry = TouchControlsLayoutEngine.compute(
            TouchControlsLayoutRequest(704, 414, 1f, TouchControlsLayout.TABLETOP_SPLIT_DECK)
        )
        val pad = geometry.dpad!!
        val x = pad.centerX + pad.radius * 0.6f
        val y = pad.centerY - pad.radius * 0.35f // about 30 degrees above the horizontal
        val tracker = TouchPointerTracker(geometry)
        assertEquals(BTN_RIGHT or BTN_UP, tracker.onDown(0, x, y).mask)
        tracker.ergonomics = TouchErgonomicsConfig(diagonalBiasDegrees = 22.5f, dpadDeadzoneFraction = 0.38f)
        assertEquals(BTN_RIGHT, tracker.mask)
        assertEquals(0, tracker.onMove(0, pad.centerX + pad.radius * 0.3f, pad.centerY).mask)
        assertEquals(BTN_LEFT, tracker.onMove(0, pad.centerX - pad.radius * 3f, pad.centerY).mask)
        assertTrue(tracker.isSequenceClaimed)
    }

    // ---- Several pointers on the pad ----

    private val geometry = TouchControlsLayoutEngine.compute(
        TouchControlsLayoutRequest(704, 414, 1f, TouchControlsLayout.TABLETOP_SPLIT_DECK)
    )
    private val pad = geometry.dpad!!
    private val reach = pad.radius * 0.6f

    /** A point on the pad in the direction ([dx], [dy]). */
    private fun on(dx: Int, dy: Int) = Pair(pad.centerX + dx * reach, pad.centerY + dy * reach)

    private fun assertNotOpposed(mask: Int) {
        assertFalse("LEFT | RIGHT in $mask", mask and (BTN_LEFT or BTN_RIGHT) == BTN_LEFT or BTN_RIGHT)
        assertFalse("UP | DOWN in $mask", mask and (BTN_UP or BTN_DOWN) == BTN_UP or BTN_DOWN)
    }

    private fun checkOpposingPointers(first: Pair<Float, Float>, firstBit: Int, second: Pair<Float, Float>, secondBit: Int) {
        val tracker = TouchPointerTracker(geometry)
        assertEquals(firstBit, tracker.onDown(1, first.first, first.second).mask)
        assertEquals("the newest pointer steers", secondBit, tracker.onPointerDown(2, second.first, second.second).mask)
        // The older pointer moving does not take the pad back.
        assertEquals(secondBit, tracker.onMove(1, first.first + 2f, first.second + 2f).mask)

        // Lifting the older one changes nothing; lifting the owner hands the pad back.
        assertEquals(secondBit, tracker.onPointerUp(1, first.first, first.second).mask)
        assertEquals(firstBit, tracker.onPointerDown(3, first.first, first.second).mask)
        assertEquals(secondBit, tracker.onPointerUp(3, first.first, first.second).mask)
        assertEquals(0, tracker.onUp(2, second.first, second.second).mask)

        tracker.onDown(1, first.first, first.second)
        tracker.onPointerDown(2, second.first, second.second)
        assertEquals(0, tracker.onCancel().mask)
        assertEquals(0, tracker.mask)
        assertFalse(tracker.isSequenceClaimed)
        assertEquals("cancelled pointers stay dead", 0, tracker.onMove(2, second.first, second.second).mask)
    }

    @Test
    fun leftAndRightPointersNeverPressBoth() {
        checkOpposingPointers(on(-1, 0), BTN_LEFT, on(1, 0), BTN_RIGHT)
        checkOpposingPointers(on(1, 0), BTN_RIGHT, on(-1, 0), BTN_LEFT)
    }

    @Test
    fun upAndDownPointersNeverPressBoth() {
        checkOpposingPointers(on(0, -1), BTN_UP, on(0, 1), BTN_DOWN)
        checkOpposingPointers(on(0, 1), BTN_DOWN, on(0, -1), BTN_UP)
    }

    @Test
    fun twoSlidingPointersAreNeverOpposedAndLeaveButtonsAlone() {
        val (ax, ay) = geometry.buttons.single { it.bit == BTN_A }.rect.let { it.centerX to it.centerY }
        val directions = (-1..1).flatMap { x -> (-1..1).map { y -> on(x, y) } }
        val tracker = TouchPointerTracker(geometry)
        tracker.onDown(0, ax, ay)
        tracker.onPointerDown(1, pad.centerX, pad.centerY)
        tracker.onPointerDown(2, pad.centerX, pad.centerY)
        for ((x1, y1) in directions) for ((x2, y2) in directions) {
            tracker.onMove(1, x1, y1)
            val mask = tracker.onMove(2, x2, y2).mask
            assertNotOpposed(mask)
            assertEquals(BTN_A, mask and BTN_A)
        }
    }

    @Test
    fun oppositesAreStrippedPairByPair() {
        assertEquals(BTN_A, TouchDpadInputResolver.withoutOpposites(BTN_A or BTN_LEFT or BTN_RIGHT))
        assertEquals(BTN_LEFT, TouchDpadInputResolver.withoutOpposites(BTN_LEFT or BTN_UP or BTN_DOWN))
        assertEquals(0, TouchDpadInputResolver.withoutOpposites(BTN_LEFT or BTN_RIGHT or BTN_UP or BTN_DOWN))
        for (mask in listOf(0, BTN_UP or BTN_LEFT, BTN_DOWN or BTN_RIGHT or BTN_A)) {
            assertEquals(mask, TouchDpadInputResolver.withoutOpposites(mask))
        }
    }

    // ---- The slop ring beside the video ----

    @Test
    fun slopRingOverTheVideoOnlySteersAPointerThatStartedOnThePad() {
        val video = RectPx(136, 0, 730, 396)
        val g = TouchControlsLayoutEngine.compute(
            TouchControlsLayoutRequest(867, 396, 1f, TouchControlsLayout.LANDSCAPE_PILLARBOX, video)
        )
        val p = g.dpad!!
        val inVideo = video.left + 1f
        assertTrue("the ring reaches the video", inVideo - p.centerX < p.radius * TouchControlsLayoutEngine.DPAD_SLOP)
        val tracker = TouchPointerTracker(g)

        assertFalse(tracker.onDown(0, inVideo, p.centerY).claimSequence)
        assertEquals(0, tracker.onMove(0, p.centerX + p.radius * 0.6f, p.centerY).mask)

        // As a second finger it is just as dead, even once it slides onto the pad.
        val a = g.buttons.single { it.bit == BTN_A }.rect
        assertEquals(BTN_A, tracker.onDown(0, a.centerX, a.centerY).mask)
        assertEquals(BTN_A, tracker.onPointerDown(1, inVideo, p.centerY).mask)
        assertEquals(BTN_A, tracker.onMove(1, p.centerX + p.radius * 0.6f, p.centerY).mask)

        // The ring outside the video still claims, and a drag into the video keeps steering.
        assertEquals(BTN_UP, tracker.onDown(0, p.centerX, p.centerY - p.radius * 1.2f).mask)
        assertEquals(BTN_RIGHT, tracker.onMove(0, inVideo + 40f, p.centerY).mask)
    }

    @Test
    fun aPadFloatingOverTheVideoKeepsItsWholeSlopRing() {
        val g = TouchControlsLayoutEngine.compute(
            TouchControlsLayoutRequest(840, 560, 1f, TouchControlsLayout.CORNER_ANCHORED_BOUNDED, RectPx(0, 0, 840, 560))
        )
        val p = g.dpad!!
        assertEquals(BTN_RIGHT, TouchPointerTracker(g).onDown(0, p.centerX + p.radius * 1.2f, p.centerY).mask)
    }
}
