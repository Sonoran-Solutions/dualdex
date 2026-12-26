package com.dualdex.emulator

import android.view.KeyEvent
import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_B
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class TouchLayoutEditorStateTest {
    private val request = TouchControlsLayoutRequest(
        1000, 500, 1f, TouchControlsLayout.CORNER_ANCHORED_BOUNDED,
        touchSafeInsets = InsetsPx(left = 40, top = 20, right = 60, bottom = 30), rewindAvailable = true
    )
    private val safe = FloatRect(40f, 20f, 940f, 470f)

    private fun state(saved: TouchCustomLayout = TouchCustomLayout.DEFAULT) = TouchLayoutEditorState(saved, request)
    private fun TouchLayoutEditorState.bounds(id: TouchControlId) =
        geometry.boundsOf(id) ?: throw AssertionError("$id is not shown")

    private fun placed(id: TouchControlId, x: Float, y: Float, scale: Float = 1f, opacity: Float? = null) =
        TouchCustomLayout.DEFAULT.with(id, TouchControlPlacement(x, y, scale, opacity))

    @Test
    fun editorOverridesFollowPresetMirrorAndOffsetsInScreenSpace() {
        val config = TouchErgonomicsConfig(TouchLayoutPreset.LEFT_HANDED, dpadOffsetXDp = -12f, faceOffsetYDp = 8f)
        val r = request.copy(ergonomics = config, scale = 0.8f, floatingStick = true)
        val base = TouchControlsLayoutEngine.compute(r)
        val editor = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, r)
        assertEquals(base, editor.geometry)
        val pad = requireNotNull(base.dpad)
        assertTrue(pad.centerX > safe.centerX)
        assertTrue(base.stickZone?.contains(safe.right - 1f, safe.top + 1f) == true)
        editor.setScale(TouchControlId.DPAD, 0.6f)
        assertEquals(pad.centerX, editor.bounds(TouchControlId.DPAD).centerX, 0.01f)
        editor.dragTo(TouchControlId.DPAD, 250f, 150f)
        assertEquals(250f, editor.bounds(TouchControlId.DPAD).centerX, 0.01f)
        assertEquals(150f, editor.bounds(TouchControlId.DPAD).centerY, 0.01f)
        assertEquals(base.buttons, editor.geometry.buttons)
        editor.setScale(TouchControlId.FACE, 0.6f)
        editor.dragTo(TouchControlId.FACE, -100f, -100f)
        for (hit in editor.geometry.hitRects()) {
            assertTrue("$hit", safe.contains(hit))
            assertTrue("$hit", hit.width >= 47.99f && hit.height >= 47.99f)
        }
        assertEquals(editor.geometry, TouchControlsLayoutEngine.compute(r.copy(customLayout = editor.layout)))
        editor.reset()
        assertEquals(base, editor.geometry)
    }

    @Test
    fun swappedDsPlacementsProtectTheActualStylusScreen() {
        val r = request.copy(
            console = TouchConsoleProfile.NDS, floatingStick = true,
            ndsScreens = listOf(NdsPlacement(NdsScreen.BOTTOM, NdsRect(40f, 20f, 300f, 215f)))
        )
        val geometry = TouchControlsLayoutEngine.compute(r)
        val screen = requireNotNull(r.touchScreen)
        assertFalse(geometry.hitRects().any(screen::intersects))
        assertFalse(geometry.stickZone!!.contains(screen.centerX, screen.centerY))
        val tracker = TouchPointerTracker(geometry).apply { floatingStick = FloatingStickConfig() }
        assertFalse(tracker.onDown(0, screen.centerX, screen.centerY).claimSequence)
    }

    // ---- Dragging ----

    @Test
    fun dragMovesOnlyThatControlAndStoresAFractionOfTheSafeArea() {
        val state = state()
        val before = state.geometry
        state.dragTo(TouchControlId.DPAD, 490f, 245f)
        assertEquals(0.5f, state.layout[TouchControlId.DPAD].x ?: -1f, 0.0001f)
        assertEquals(0.5f, state.layout[TouchControlId.DPAD].y ?: -1f, 0.0001f)
        assertEquals(490f, state.bounds(TouchControlId.DPAD).centerX, 0.01f)
        assertEquals(245f, state.bounds(TouchControlId.DPAD).centerY, 0.01f)
        assertEquals(before.buttons, state.geometry.buttons)
        assertEquals(before.utilities, state.geometry.utilities)
        assertTrue(state.isDirty)
    }

    @Test
    fun faceButtonsMoveAsOneCluster() {
        val state = state()
        fun offset(): Pair<Float, Float> {
            val a = state.geometry.buttons.single { it.bit == BTN_A }.rect
            val b = state.geometry.buttons.single { it.bit == BTN_B }.rect
            return a.centerX - b.centerX to a.centerY - b.centerY
        }
        val before = offset()
        state.dragTo(TouchControlId.FACE, 500f, 200f)
        assertEquals(500f, state.bounds(TouchControlId.FACE).centerX, 0.01f)
        assertEquals(before.first, offset().first, 0.01f)
        assertEquals(before.second, offset().second, 0.01f)
    }

    @Test
    fun draggingPastAnyEdgeClampsInsideTheSafeArea() {
        val far = listOf(-5000f to -5000f, 5000f to -5000f, -5000f to 5000f, 5000f to 5000f)
        for (scale in listOf(0.6f, 1f, 1.6f)) for ((x, y) in far) {
            val state = state()
            for (id in state.geometry.controlIds) {
                state.setScale(id, scale)
                state.dragTo(id, x, y)
                val b = state.bounds(id)
                assertTrue("$id at $scale: $b", safe.contains(b))
                assertEquals("margin", TouchControlsLayoutEngine.CUSTOM_EDGE_MARGIN_DP, minOf(b.left - 40f, 940f - b.right), 0.01f)
                assertTrue("$id is storable", state.layout[id].isValid)
            }
        }
    }

    @Test
    fun aControlTooBigForTheWindowShrinksToFit() {
        val tiny = request.copy(widthPx = 200, heightPx = 120, touchSafeInsets = InsetsPx.ZERO)
        val state = TouchLayoutEditorState(placed(TouchControlId.DPAD, 0.5f, 0.5f, scale = 1.6f), tiny)
        assertTrue(FloatRect(0f, 0f, 200f, 120f).contains(state.bounds(TouchControlId.DPAD)))
    }

    @Test
    fun snapPlacesCentresOnTheFivePercentGrid() {
        val state = state()
        state.snapToGrid = true
        state.dragTo(TouchControlId.DPAD, 40f + 900f * 0.512f, 20f + 450f * 0.481f)
        assertEquals(0.50f, state.layout[TouchControlId.DPAD].x ?: -1f, 0.0001f)
        assertEquals(0.50f, state.layout[TouchControlId.DPAD].y ?: -1f, 0.0001f)
        state.dragTo(TouchControlId.START, 40f + 900f * 0.63f, 20f + 450f * 0.33f)
        for (v in listOf(state.layout[TouchControlId.START].x, state.layout[TouchControlId.START].y)) {
            val steps = (v ?: -1f) / TouchLayoutEditorState.GRID_STEP
            assertEquals(steps.roundToInt().toFloat(), steps, 0.001f)
        }
        // Safety beats the grid at the edge.
        state.dragTo(TouchControlId.DPAD, -100f, 245f)
        assertTrue(safe.contains(state.bounds(TouchControlId.DPAD)))
    }

    @Test
    fun nonFiniteInputIsIgnored() {
        val state = state()
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            state.dragTo(TouchControlId.DPAD, bad, 100f)
            state.dragTo(TouchControlId.DPAD, 100f, bad)
            state.setScale(TouchControlId.DPAD, bad)
            state.setOpacity(TouchControlId.DPAD, bad)
        }
        assertFalse(state.isDirty)
        assertFalse(state.canUndo)
    }

    @Test
    fun layoutScalesAcrossResolutionsAndAspectRatios() {
        val layout = placed(TouchControlId.FACE, 0.75f, 0.4f)
        for ((w, h) in listOf(800 to 400, 1600 to 720, 1280 to 960)) {
            val r = request.copy(widthPx = w, heightPx = h, touchSafeInsets = InsetsPx.ZERO, customLayout = layout)
            val b = TouchControlsLayoutEngine.compute(r).boundsOf(TouchControlId.FACE) ?: throw AssertionError()
            assertEquals(0.75f, b.centerX / w, 0.001f)
            assertEquals(0.4f, b.centerY / h, 0.001f)
        }
    }

    @Test
    fun controlsTheConsoleDoesNotShowCannotBeEdited() {
        val state = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, request.copy(console = TouchConsoleProfile.GB_GBC))
        state.dragTo(TouchControlId.L, 300f, 300f)
        state.setScale(TouchControlId.L, 1.2f)
        state.select(TouchControlId.L)
        assertFalse(state.isDirty)
        assertNull(state.selected)
    }

    // ---- Scale and opacity ----

    @Test
    fun scaleIsBoundedAndKeepsUsableTouchTargets() {
        val state = state()
        val base = state.bounds(TouchControlId.DPAD).width
        state.setScale(TouchControlId.DPAD, 99f)
        assertEquals(1.6f, state.layout[TouchControlId.DPAD].scale, 0f)
        assertEquals(base * 1.6f, state.bounds(TouchControlId.DPAD).width, 0.1f)
        state.setScale(TouchControlId.DPAD, 0f)
        assertEquals(0.6f, state.layout[TouchControlId.DPAD].scale, 0f)

        for (id in listOf(TouchControlId.FACE, TouchControlId.L, TouchControlId.START)) state.setScale(id, 0.6f)
        for (button in state.geometry.buttons) {
            assertTrue("${button.label} ${button.hitRect}", button.hitRect.width >= 47.99f && button.hitRect.height >= 47.99f)
        }
        state.stepScale(TouchControlId.START, 1)
        assertEquals(0.7f, state.layout[TouchControlId.START].scale, 0.0001f)
    }

    @Test
    fun opacityIsBoundedPerControlAndCanFollowTheGlobalSettingAgain() {
        val state = state()
        state.setOpacity(TouchControlId.L, 0f)
        assertEquals(mapOf(TouchControlId.L to 0.15f), state.geometry.opacities)
        state.setOpacity(TouchControlId.L, 4f)
        assertEquals(1f, state.geometry.opacities[TouchControlId.L] ?: -1f, 0f)
        state.setOpacity(TouchControlId.L, null)
        assertTrue(state.layout.isDefault)
    }

    // ---- History ----

    @Test
    fun aWholeDragIsOneUndoStep() {
        val state = state()
        state.beginGesture()
        for (x in 300..500 step 10) state.dragTo(TouchControlId.DPAD, x.toFloat(), 245f)
        state.endGesture()
        val dragged = state.layout
        state.setScale(TouchControlId.DPAD, 1.2f)

        assertTrue(state.undo())
        assertEquals(dragged, state.layout)
        assertTrue(state.undo())
        assertTrue(state.layout.isDefault)
        assertFalse(state.isDirty)
        assertFalse(state.undo())

        assertTrue(state.redo())
        assertEquals(dragged, state.layout)
        assertTrue(state.redo())
        assertEquals(1.2f, state.layout[TouchControlId.DPAD].scale, 0f)
        assertFalse(state.redo())
    }

    @Test
    fun aNewEditDropsTheRedoHistoryAndNoOpsAddNothing() {
        val state = state()
        state.setScale(TouchControlId.L, 1.2f)
        state.undo()
        assertTrue(state.canRedo)
        state.setScale(TouchControlId.L, 0.8f)
        assertFalse(state.canRedo)
        state.undo()
        state.beginGesture()
        state.endGesture()
        state.setScale(TouchControlId.L, 1f)
        assertFalse("nothing changed", state.canUndo)
    }

    @Test
    fun aCancelledGestureRestoresTheLayoutWithoutHistory() {
        val state = state()
        state.beginGesture()
        state.dragTo(TouchControlId.DPAD, 400f, 200f)
        state.cancelGesture()
        assertTrue(state.layout.isDefault)
        assertFalse(state.canUndo)
    }

    @Test
    fun historyIsBounded() {
        val state = state()
        repeat(TouchLayoutEditorState.MAX_HISTORY * 2) { state.setScale(TouchControlId.L, if (it % 2 == 0) 1.2f else 0.8f) }
        var steps = 0
        while (state.undo()) steps++
        assertEquals(TouchLayoutEditorState.MAX_HISTORY, steps)
    }

    @Test
    fun resetReturnsToTheConsoleDefaultAndIsUndoable() {
        val saved = placed(TouchControlId.DPAD, 0.4f, 0.4f, 1.3f, 0.8f)
        val state = state(saved)
        assertFalse(state.isDirty)
        state.reset()
        assertTrue(state.layout.isDefault)
        assertEquals(TouchControlsLayoutEngine.compute(request), state.geometry)
        assertTrue("reset must be saved", state.isDirty)
        state.undo()
        assertEquals(saved, state.layout)
    }

    // ---- Selection and warnings ----

    @Test
    fun hitTestPrefersTheSelectedControlWhereTwoOverlap() {
        val state = state()
        val (x, y) = state.bounds(TouchControlId.FACE).let { it.centerX to it.centerY }
        assertEquals(TouchControlId.FACE, state.hitTest(x, y))
        assertNull(state.hitTest(490f, 100f))
        state.dragTo(TouchControlId.DPAD, x, y)
        state.select(TouchControlId.DPAD)
        assertEquals(TouchControlId.DPAD, state.hitTest(x, y))
        state.select(TouchControlId.FACE)
        assertEquals(TouchControlId.FACE, state.hitTest(x, y))
    }

    @Test
    fun overlapsAreReportedForBothControls() {
        val state = state()
        assertTrue(state.overlapping().isEmpty())
        val l = state.bounds(TouchControlId.L)
        state.dragTo(TouchControlId.START, l.centerX, l.centerY)
        assertEquals(setOf(TouchControlId.L, TouchControlId.START), state.overlapping())
        state.undo()
        assertTrue(state.overlapping().isEmpty())
    }

    @Test
    fun coveringTheDsTouchScreenIsReported() {
        val ds = request.copy(console = TouchConsoleProfile.NDS, videoViewport = RectPx(340, 0, 660, 480))
        val state = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, ds)
        assertTrue(state.overlapping().isEmpty())
        state.dragTo(TouchControlId.START, 500f, 400f)
        assertEquals(setOf(TouchControlId.START), state.overlapping())
    }

    @Test
    fun aNewWindowKeepsTheEditsAndRevalidatesThem() {
        val state = state()
        state.dragTo(TouchControlId.DPAD, 5000f, 5000f)
        val edited = state.layout
        state.request = request.copy(widthPx = 500, heightPx = 900, touchSafeInsets = InsetsPx.ZERO)
        assertEquals(edited, state.layout)
        assertTrue(FloatRect(0f, 0f, 500f, 900f).contains(state.bounds(TouchControlId.DPAD)))
    }

    // ---- Keyboard and gamepad ----

    @Test
    fun tabAndShoulderButtonsCycleThroughEveryControl() {
        val state = state()
        val ids = state.geometry.controlIds
        val seen = ids.map { assertTrue(state.onKeyDown(KeyEvent.KEYCODE_TAB)); state.selected }
        assertEquals(ids, seen)
        state.onKeyDown(KeyEvent.KEYCODE_BUTTON_R1)
        assertEquals("wraps", ids.first(), state.selected)
        state.onKeyDown(KeyEvent.KEYCODE_BUTTON_L1)
        assertEquals("wraps back", ids.last(), state.selected)
        state.onKeyDown(KeyEvent.KEYCODE_TAB, shift = true)
        assertEquals(ids[ids.size - 2], state.selected)
        assertFalse("selecting is not an edit", state.isDirty || state.canUndo)

        val gameBoy = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, request.copy(console = TouchConsoleProfile.GB_GBC))
        repeat(20) { gameBoy.onKeyDown(KeyEvent.KEYCODE_TAB); assertTrue(gameBoy.selected != TouchControlId.L) }
    }

    @Test
    fun arrowsNudgeTheSelectionAndOneHeldKeyIsOneUndoStep() {
        val state = state()
        state.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("the first arrow only selects", state.geometry.controlIds.first(), state.selected)
        assertFalse(state.isDirty)

        val before = state.bounds(TouchControlId.DPAD)
        repeat(5) { state.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT) }
        state.endGesture()
        assertEquals(before.centerX + 20f, state.bounds(TouchControlId.DPAD).centerX, 0.01f)
        assertEquals(before.centerY, state.bounds(TouchControlId.DPAD).centerY, 0.01f)
        state.onKeyDown(KeyEvent.KEYCODE_DPAD_UP)
        state.endGesture()
        assertEquals(before.centerY - 4f, state.bounds(TouchControlId.DPAD).centerY, 0.01f)
        state.onKeyDown(KeyEvent.KEYCODE_PLUS)
        state.endGesture()
        assertEquals(1.1f, state.layout[TouchControlId.DPAD].scale, 0.0001f)

        repeat(3) { assertTrue(state.undo()) }
        assertFalse(state.canUndo)
        assertTrue(state.layout.isDefault)
        assertFalse("other keys pass through", state.onKeyDown(KeyEvent.KEYCODE_ENTER))
    }

    @Test
    fun nudgingFollowsTheGridAndStopsAtTheSafeEdge() {
        val state = state()
        state.select(TouchControlId.DPAD)
        state.snapToGrid = true
        state.dragTo(TouchControlId.DPAD, 490f, 245f)
        assertTrue(state.nudge(1, 0))
        assertEquals(0.55f, state.layout[TouchControlId.DPAD].x ?: 0f, 0.0001f)
        assertTrue(state.nudge(0, -1))
        assertEquals(0.45f, state.layout[TouchControlId.DPAD].y ?: 0f, 0.0001f)
        state.snapToGrid = false
        var steps = 0
        while (state.nudge(1, 0)) assertTrue(++steps < 500)
        val edge = state.bounds(TouchControlId.DPAD)
        assertTrue(safe.contains(edge))
        assertEquals(940f - TouchControlsLayoutEngine.CUSTOM_EDGE_MARGIN_DP, edge.right, 0.6f)
        assertFalse(state.nudge(0, 0))
        state.select(null)
        assertFalse(state.nudge(1, 0))
    }

    @Test
    fun nudgingStepsOverAHingeInBothDirections() {
        val hinge = RectPx(480, 0, 510, 500)
        for (snap in listOf(false, true)) {
            val state = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, request.copy(exclusions = listOf(hinge)))
            state.snapToGrid = snap
            state.select(TouchControlId.DPAD)
            for (direction in listOf(1, -1)) {
                var steps = 0
                while (state.nudge(direction, 0)) {
                    val b = state.bounds(TouchControlId.DPAD)
                    assertTrue("on the hinge: $b", b.right <= 480f || b.left >= 510f)
                    assertTrue(++steps < 500)
                }
                val b = state.bounds(TouchControlId.DPAD)
                assertTrue("reached the far side: $b", if (direction > 0) b.right > 900f else b.left < 80f)
            }
        }
    }

    @Test
    fun descriptionsSayWhereAControlIs() {
        val state = state()
        state.dragTo(TouchControlId.DPAD, 490f, 245f)
        state.setScale(TouchControlId.DPAD, 1.2f)
        assertEquals("D-Pad, 50% across, 50% down, size 120%", state.describe(TouchControlId.DPAD))
        val l = state.bounds(TouchControlId.L)
        state.dragTo(TouchControlId.START, l.centerX, l.centerY)
        assertTrue(state.describe(TouchControlId.L).endsWith(", overlapping"))
    }

    // ---- Back from the Companion presentation ----

    @Test
    fun backFromAnotherWindowClosesTheEditorOnceAndOnlyWhileEditing() {
        var editing = false
        var dismissed = 0
        val relay = EditorBackKeyRelay({ editing }) { dismissed++; editing = false }
        val back = KeyEvent.KEYCODE_BACK
        assertFalse("normal Back is untouched", relay.onKey(back, KeyEvent.ACTION_DOWN))
        editing = true
        assertFalse("a press from before the editor opened", relay.onKey(back, KeyEvent.ACTION_UP))
        assertEquals(0, dismissed)

        assertTrue(relay.onKey(back, KeyEvent.ACTION_DOWN))
        assertTrue(relay.onKey(back, KeyEvent.ACTION_DOWN)) // auto-repeat
        assertEquals("closes on release", 0, dismissed)
        assertTrue(relay.onKey(back, KeyEvent.ACTION_UP))
        assertEquals(1, dismissed)
        assertFalse(relay.onKey(back, KeyEvent.ACTION_DOWN))
        assertFalse(relay.onKey(back, KeyEvent.ACTION_UP))

        editing = true
        assertFalse(relay.onKey(KeyEvent.KEYCODE_BUTTON_X, KeyEvent.ACTION_DOWN))
        assertTrue(relay.onKey(back, KeyEvent.ACTION_DOWN))
        assertTrue(relay.onKey(back, KeyEvent.ACTION_UP, canceled = true))
        assertTrue(relay.onKey(back, KeyEvent.ACTION_DOWN))
        editing = false // Saved meanwhile: the release is still ours, but closes nothing.
        assertTrue(relay.onKey(back, KeyEvent.ACTION_UP))
        assertEquals(1, dismissed)
    }

    // ---- JSON ----

    @Test
    fun jsonRoundTripsExactly() {
        val layout = placed(TouchControlId.DPAD, 0.123456f, 0.987654f, 1.37f, 0.42f)
            .with(TouchControlId.FACE, TouchControlPlacement(scale = 0.6f))
            .with(TouchControlId.REWIND, TouchControlPlacement(0f, 1f))
            .with(TouchControlId.L, TouchControlPlacement(opacity = 0.15f))
        assertEquals(layout, TouchCustomLayout.fromJson(layout.toJson()))
        assertTrue(TouchCustomLayout.fromJson(TouchCustomLayout.DEFAULT.toJson()).isDefault)
    }

    @Test
    fun damagedJsonFallsBackToTheDefaultLayout() {
        fun control(body: String) = """{"version":1,"controls":{"L":{"scale":1.2},"DPAD":{$body}}}"""
        assertFalse("the template itself is valid", TouchCustomLayout.fromJson(control("\"scale\":1.1")).isDefault)
        val damaged = listOf(
            null, "", "   ", "{", "[]", "null", "42", "not json", "\u0000", "{}",
            """{"version":1}""", """{"version":2,"controls":{}}""", """{"version":"1","controls":{}}""",
            """{"version":1,"controls":[]}""", """{"version":1,"controls":{"DPAD":5}}""",
            """{"version":1,"controls":{"TURBO_BUTTON":{"scale":1.2}}}""",
            control("\"x\":NaN,\"y\":0.5"), control("\"x\":\"NaN\",\"y\":0.5"), control("\"x\":\"0.5\",\"y\":0.5"),
            control("\"x\":Infinity,\"y\":0.5"), control("\"x\":0.5,\"y\":-Infinity"),
            control("\"x\":1e999,\"y\":0.5"), control("\"x\":1.01,\"y\":0.5"), control("\"x\":-0.01,\"y\":0.5"),
            control("\"x\":0.5"), control("\"y\":0.5"), control("\"x\":null,\"y\":0.5"),
            control("\"scale\":0.59"), control("\"scale\":1.61"), control("\"scale\":NaN"), control("\"scale\":true"),
            control("\"opacity\":0.1"), control("\"opacity\":1.5"), control("\"opacity\":-Infinity"),
            " ".repeat(9000) + control("\"scale\":1.1"), "[".repeat(5000)
        )
        for (json in damaged) {
            assertTrue("accepted: ${json?.take(80)}", TouchCustomLayout.fromJson(json).isDefault)
        }
        val good = placed(TouchControlId.DPAD, 0.4f, 0.4f).toJson()
        for (cut in 0 until good.length) assertTrue(TouchCustomLayout.fromJson(good.substring(0, cut)).isDefault)
    }

    @Test
    fun invalidPlacementsAreNeverStored() {
        val base = placed(TouchControlId.L, 0.5f, 0.5f)
        for (bad in listOf(
            TouchControlPlacement(Float.NaN, 0.5f), TouchControlPlacement(0.5f, Float.POSITIVE_INFINITY),
            TouchControlPlacement(0.5f, null), TouchControlPlacement(scale = Float.NaN), TouchControlPlacement(scale = 3f),
            TouchControlPlacement(opacity = 0f)
        )) assertSame(base, base.with(TouchControlId.L, bad))
        assertTrue(base.with(TouchControlId.L, TouchControlPlacement.DEFAULT).isDefault)
    }

    @Test
    fun anUntouchedLayoutLeavesTheEngineOutputUnchanged() {
        for (console in TouchConsoleProfile.values()) {
            val plain = TouchControlsLayoutEngine.compute(request.copy(console = console))
            // A placement at a control's own default centre must not move it.
            val dpad = plain.dpad ?: throw AssertionError()
            val same = placed(TouchControlId.DPAD, (dpad.centerX - 40f) / 900f, (dpad.centerY - 20f) / 450f)
            val moved = TouchControlsLayoutEngine.compute(request.copy(console = console, customLayout = same)).dpad
            assertTrue(abs((moved?.centerX ?: 0f) - dpad.centerX) < 0.01f && abs((moved?.centerY ?: 0f) - dpad.centerY) < 0.01f)
        }
    }
}
