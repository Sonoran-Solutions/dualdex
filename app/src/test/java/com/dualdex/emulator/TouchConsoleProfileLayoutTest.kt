package com.dualdex.emulator

import com.dualdex.adaptive.AdaptiveLayoutInput
import com.dualdex.adaptive.CoreKind
import com.dualdex.adaptive.CorePresentationSpec
import com.dualdex.adaptive.DisplayLayoutPolicy
import com.dualdex.adaptive.FoldOrientation
import com.dualdex.adaptive.FoldSnapshot
import com.dualdex.adaptive.FoldState
import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.adaptive.TouchControlsLayout.CORNER_ANCHORED_BOUNDED
import com.dualdex.adaptive.TouchControlsLayout.LANDSCAPE_PILLARBOX
import com.dualdex.adaptive.TouchControlsLayout.PORTRAIT_DECK
import com.dualdex.adaptive.TouchControlsLayout.TABLETOP_SPLIT_DECK
import com.dualdex.adaptive.WindowGeometrySnapshot
import com.dualdex.adaptive.videoInControls
import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_B
import com.dualdex.emulator.InputManager.Companion.BTN_L
import com.dualdex.emulator.InputManager.Companion.BTN_L2
import com.dualdex.emulator.InputManager.Companion.BTN_R
import com.dualdex.emulator.InputManager.Companion.BTN_R2
import com.dualdex.emulator.InputManager.Companion.BTN_SELECT
import com.dualdex.emulator.InputManager.Companion.BTN_START
import com.dualdex.emulator.InputManager.Companion.BTN_X
import com.dualdex.emulator.InputManager.Companion.BTN_Y
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Every console profile in every posture, at density 1 so px == dp. */
class TouchConsoleProfileLayoutTest {
    private class Window(
        val name: String, val posture: TouchPosture, val width: Int, val height: Int,
        val insets: InsetsPx = InsetsPx.ZERO, val fold: FoldSnapshot? = null
    )

    /** Real windows, run through the production layout policy to get the control area and video rect. */
    private val windows = listOf(
        Window("20:9 phone portrait", TouchPosture.PORTRAIT_PHONE, 412, 915, InsetsPx(top = 48, bottom = 24)),
        Window("compact phone portrait", TouchPosture.PORTRAIT_PHONE, 360, 740, InsetsPx(top = 24, bottom = 24)),
        Window("phone landscape, cutout", TouchPosture.LANDSCAPE_PHONE, 915, 412, InsetsPx(left = 48, right = 24, bottom = 20)),
        Window("compact phone landscape", TouchPosture.LANDSCAPE_PHONE, 740, 360, InsetsPx(left = 24)),
        Window("unfolded book", TouchPosture.UNFOLDED, 841, 701, InsetsPx(top = 24, bottom = 24)),
        Window("tablet landscape", TouchPosture.UNFOLDED, 1280, 800, InsetsPx(top = 24, bottom = 24)),
        Window("tablet portrait", TouchPosture.UNFOLDED, 800, 1280, InsetsPx(top = 24, bottom = 24)),
        Window(
            "tabletop fold", TouchPosture.TABLETOP, 704, 844, InsetsPx(top = 16, bottom = 24),
            FoldSnapshot(RectPx(0, 412, 704, 432), FoldOrientation.HORIZONTAL, FoldState.HALF_OPENED, isSeparating = true)
        )
    )

    private fun core(console: TouchConsoleProfile) = when (console) {
        TouchConsoleProfile.GBA -> CorePresentationSpec.GBA()
        TouchConsoleProfile.GB_GBC -> CorePresentationSpec.GB_GBC()
        TouchConsoleProfile.NDS -> CorePresentationSpec(CoreKind.NDS, 256f / 384f)
    }

    private fun request(window: Window, console: TouchConsoleProfile, scale: Float = 1f): TouchControlsLayoutRequest {
        val geometry = WindowGeometrySnapshot(
            RectPx(0, 0, window.width, window.height), 1f, window.insets, window.insets, fold = window.fold
        )
        val layout = DisplayLayoutPolicy.resolve(AdaptiveLayoutInput(geometry, core = core(console)))
        val controls = layout.touchControlsRect ?: throw AssertionError("${window.name}: no control area")
        assertEquals(window.name, window.posture, TouchPosture.resolve(window.width, window.height, 1f, layout.touchControlsLayout))
        val safe = geometry.touchSafeRect.clippedTo(controls)
        return TouchControlsLayoutRequest(
            controls.width, controls.height, 1f, layout.touchControlsLayout, layout.videoInControls(),
            InsetsPx(safe.left - controls.left, safe.top - controls.top, controls.right - safe.right, controls.bottom - safe.bottom),
            scale = scale, rewindAvailable = true, console = console
        )
    }

    private fun forEachCase(block: (String, TouchControlsLayoutRequest, TouchControlsGeometry) -> Unit) {
        for (window in windows) for (console in TouchConsoleProfile.values()) for (scale in listOf(0.8f, 1f, 1.25f)) {
            val request = request(window, console, scale)
            block("${window.name} / $console / $scale", request, TouchControlsLayoutEngine.compute(request))
        }
    }

    private fun assertInsideAndSeparate(name: String, request: TouchControlsLayoutRequest, g: TouchControlsGeometry) {
        val safe = request.safeRect.let { FloatRect(it.left - 0.01f, it.top - 0.01f, it.right + 0.01f, it.bottom + 0.01f) }
        for (id in g.controlIds) {
            val bounds = g.boundsOf(id) ?: continue
            assertTrue("$name: $id $bounds outside $safe", safe.contains(bounds))
        }
        val state = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, request)
        assertEquals("$name: overlapping controls", emptySet<TouchControlId>(), state.overlapping())
        val round = g.buttons.filter { it.round }
        for (i in round.indices) for (j in i + 1 until round.size) {
            val a = round[i].rect
            val b = round[j].rect
            assertTrue(
                "$name: ${round[i].label} touches ${round[j].label}",
                hypot(a.centerX - b.centerX, a.centerY - b.centerY) >= (a.width + b.width) / 2f
            )
        }
    }

    @Test
    fun everyConsoleStaysOnScreenAndUnoverlappedInEveryPosture() {
        var cases = 0
        forEachCase { name, request, g ->
            assertNotNull("$name: D-pad", g.dpad)
            assertInsideAndSeparate(name, request, g)
            cases++
        }
        assertEquals(windows.size * 3 * 3, cases)
        assertEquals(TouchPosture.values().toSet(), windows.map { it.posture }.toSet())
    }

    @Test
    fun eachConsoleShowsExactlyItsOwnButtons() {
        val expected = mapOf(
            TouchConsoleProfile.GBA to setOf(BTN_A, BTN_B, BTN_L, BTN_R, BTN_START, BTN_SELECT),
            TouchConsoleProfile.GB_GBC to setOf(BTN_A, BTN_B, BTN_START, BTN_SELECT),
            TouchConsoleProfile.NDS to
                setOf(BTN_A, BTN_B, BTN_X, BTN_Y, BTN_L, BTN_R, BTN_START, BTN_SELECT, BTN_L2, BTN_R2)
        )
        forEachCase { name, request, g ->
            assertEquals(name, g.buttons.size, g.buttons.map { it.bit }.toSet().size)
            assertEquals(name, expected[request.console], g.buttons.map { it.bit }.toSet())
            assertEquals(name, 4, g.utilities.size)
        }
    }

    @Test
    fun gameBoyLeavesNoTraceOfHiddenControls() {
        for (window in windows) {
            val g = TouchControlsLayoutEngine.compute(request(window, TouchConsoleProfile.GB_GBC))
            for (id in listOf(TouchControlId.L, TouchControlId.R, TouchControlId.MIC, TouchControlId.SWAP)) {
                assertNull("${window.name}: $id", g.boundsOf(id))
            }
        }
        // Dropping the shoulder row makes the corner stack shorter than the GBA one.
        fun top(console: TouchConsoleProfile) = TouchControlsLayoutEngine.compute(
            TouchControlsLayoutRequest(1538, 880, 1f, CORNER_ANCHORED_BOUNDED, console = console)
        ).utilities.minOf { it.hitRect.top }
        assertEquals(56f, top(TouchConsoleProfile.GB_GBC) - top(TouchConsoleProfile.GBA), 0.01f)
    }

    @Test
    fun dsDiamondFollowsTheHardwareArrangement() {
        for (window in windows) {
            val g = TouchControlsLayoutEngine.compute(request(window, TouchConsoleProfile.NDS))
            fun rect(bit: Int) = g.buttons.single { it.bit == bit }.rect
            val face = g.boundsOf(TouchControlId.FACE) ?: throw AssertionError("no face cluster")
            assertTrue(window.name, rect(BTN_X).centerY < face.centerY && rect(BTN_B).centerY > face.centerY)
            assertTrue(window.name, rect(BTN_Y).centerX < face.centerX && rect(BTN_A).centerX > face.centerX)
        }
    }

    @Test
    fun dsControlsLeaveTheTouchScreenClear() {
        for (window in windows) {
            val request = request(window, TouchConsoleProfile.NDS)
            val touchScreen = TouchConsoleProfile.NDS.touchScreenRect(request.videoViewport) ?: throw AssertionError()
            val g = TouchControlsLayoutEngine.compute(request)
            for (id in g.controlIds) {
                assertFalse("${window.name}: $id", g.boundsOf(id)?.intersects(touchScreen) == true)
            }
            // A stick must not swallow stylus input either, unless it starts on the drawn pad.
            val zone = TouchControlsLayoutEngine.compute(request.copy(floatingStick = true)).stickZone
            assertFalse(window.name, zone?.contains(touchScreen.left + 1f, touchScreen.centerY) == true)
        }
    }

    @Test
    fun touchScreenIsTheLowerOrRightHalfOfADsFrameOnly() {
        assertEquals(FloatRect(10f, 192f, 266f, 384f), TouchConsoleProfile.NDS.touchScreenRect(RectPx(10, 0, 266, 384)))
        assertEquals(FloatRect(256f, 0f, 512f, 192f), TouchConsoleProfile.NDS.touchScreenRect(RectPx(0, 0, 512, 192)))
        assertNull(TouchConsoleProfile.GBA.touchScreenRect(RectPx(0, 0, 256, 384)))
        assertNull(TouchConsoleProfile.NDS.touchScreenRect(null))
    }

    @Test
    fun consoleComesFromTheCoreFrameSize() {
        assertEquals(TouchConsoleProfile.GBA, TouchConsoleProfile.fromFrame(240, 160))
        assertEquals(TouchConsoleProfile.GB_GBC, TouchConsoleProfile.fromFrame(160, 144))
        assertEquals(TouchConsoleProfile.NDS, TouchConsoleProfile.fromFrame(256, 384))
        assertEquals(TouchConsoleProfile.GBA, TouchConsoleProfile.fromFrame(0, 0))
    }

    @Test
    fun postureSeparatesPhonesTabletsAndTabletop() {
        fun posture(w: Int, h: Int, layout: TouchControlsLayout, density: Float = 1f) = TouchPosture.resolve(w, h, density, layout)
        assertEquals(TouchPosture.PORTRAIT_PHONE, posture(1080, 2400, PORTRAIT_DECK, 2.625f))
        assertEquals(TouchPosture.LANDSCAPE_PHONE, posture(2400, 1080, LANDSCAPE_PILLARBOX, 2.625f))
        assertEquals(TouchPosture.UNFOLDED, posture(841, 701, CORNER_ANCHORED_BOUNDED))
        assertEquals(TouchPosture.TABLETOP, posture(841, 701, TABLETOP_SPLIT_DECK))
        assertEquals(12, TouchLayoutProfileKey.ALL.map { it.storageId }.toSet().size)
    }

    @Test
    fun everyDrawnControlHasExactlyOneEditorId() {
        for (console in TouchConsoleProfile.values()) {
            val g = TouchControlsLayoutEngine.compute(request(windows[0], console))
            for (button in g.buttons) assertEquals(1, TouchControlId.values().count { it.bits and button.bit != 0 })
        }
        for (action in TouchUtilityAction.values()) assertEquals(action, TouchControlId.forUtility(action).utility)
    }

    @Test
    fun skinsKeepTheOriginalLookAndStayLegible() {
        val modern = TouchSkins.style(TouchVisualSkin.MODERN_TRANSLUCENT, TouchConsoleProfile.GBA, TouchControlId.FACE, 0.55f)
        assertEquals(0x46FFFFFF, modern.fill)
        assertEquals(0x8CFFFFFF.toInt(), modern.rim)
        for (skin in TouchVisualSkin.values()) for (console in TouchConsoleProfile.values()) for (id in TouchControlId.values()) {
            val style = TouchSkins.style(skin, console, id, 0.15f)
            assertTrue("$skin/$console/$id is invisible", style.rim ushr 24 > 0 && style.text ushr 24 > 0)
            assertTrue("$skin/$console/$id has no pressed state", style.pressedFill != style.fill)
        }
        val contrast = TouchSkins.style(TouchVisualSkin.HIGH_CONTRAST, TouchConsoleProfile.GBA, TouchControlId.L, 0.15f)
        assertEquals(255, contrast.text ushr 24)
        assertTrue(contrast.fill ushr 24 >= 190)
        assertEquals(0, TouchSkins.style(TouchVisualSkin.MINIMAL_OUTLINE, TouchConsoleProfile.GBA, TouchControlId.L, 1f).fill)
    }
}
