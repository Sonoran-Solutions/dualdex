package com.dualdex.emulator

import com.dualdex.adaptive.AdaptiveLayoutInput
import com.dualdex.adaptive.CoreKind
import com.dualdex.adaptive.CorePresentationSpec
import com.dualdex.adaptive.DisplayLayoutPolicy
import com.dualdex.adaptive.FoldOrientation
import com.dualdex.adaptive.FoldSnapshot
import com.dualdex.adaptive.FoldState
import com.dualdex.adaptive.GlanceHudMode
import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.adaptive.UserLayoutOverride
import com.dualdex.adaptive.WindowGeometrySnapshot
import com.dualdex.adaptive.videoInControls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hinge and Companion HUD avoidance, through the production layout policy, at density 1 so px == dp. */
class TouchExclusionLayoutTest {
    private fun vertical(left: Int, right: Int, height: Int = 701, state: FoldState = FoldState.HALF_OPENED, gap: Boolean = true) =
        FoldSnapshot(RectPx(left, 0, right, height), FoldOrientation.VERTICAL, state, isSeparating = gap, isOccluding = gap && right > left)

    private fun request(
        width: Int, height: Int, fold: FoldSnapshot? = null, insets: InsetsPx = InsetsPx(top = 24, bottom = 24),
        override: UserLayoutOverride = UserLayoutOverride.AUTO, console: TouchConsoleProfile = TouchConsoleProfile.GBA,
        scale: Float = 1f, core: CorePresentationSpec = CorePresentationSpec.GBA(), expectHud: Boolean? = null,
        expectLayout: TouchControlsLayout? = null
    ): TouchControlsLayoutRequest {
        val geometry = WindowGeometrySnapshot(RectPx(0, 0, width, height), 1f, insets, insets, fold = fold)
        val layout = DisplayLayoutPolicy.resolve(AdaptiveLayoutInput(geometry, core = core, layoutOverride = override))
        if (expectHud != null) assertEquals(expectHud, layout.glanceHudMode != GlanceHudMode.NONE)
        if (expectLayout != null) assertEquals(expectLayout, layout.touchControlsLayout)
        val controls = layout.touchControlsRect ?: throw AssertionError("no control area")
        val safe = geometry.touchSafeRect.clippedTo(controls)
        return TouchControlsLayoutRequest(
            controls.width, controls.height, 1f, layout.touchControlsLayout, layout.videoInControls(),
            InsetsPx(safe.left - controls.left, safe.top - controls.top, controls.right - safe.right, controls.bottom - safe.bottom),
            scale = scale, rewindAvailable = true, console = console, exclusions = layout.touchExclusions(fold)
        )
    }

    private fun rect(r: RectPx) = FloatRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat())

    private fun assertClear(name: String, request: TouchControlsLayoutRequest, g: TouchControlsGeometry) {
        val safe = request.safeRect.let { FloatRect(it.left - 0.01f, it.top - 0.01f, it.right + 0.01f, it.bottom + 0.01f) }
        for (id in g.controlIds) {
            val bounds = g.boundsOf(id) ?: throw AssertionError()
            assertTrue("$name: $id $bounds left the safe area", safe.contains(bounds))
            for (e in request.exclusions) assertFalse("$name: $id $bounds covers $e", rect(e).intersects(bounds))
        }
    }

    /** Aims every control at a sweep of positions, including dead centre of each exclusion. */
    private fun sweep(name: String, request: TouchControlsLayoutRequest) {
        assertTrue("$name: nothing to avoid", request.exclusions.isNotEmpty())
        val safe = request.safeRect
        val targets = request.exclusions.map { rect(it) }.map { it.centerX to it.centerY } +
            (0..10).flatMap { x -> (0..4).map { y -> safe.left + safe.width * x / 10 to safe.top + safe.height * y / 4 } }
        for (scale in listOf(0.6f, 1f, 1.6f)) for (id in TouchControlsLayoutEngine.compute(request).controlIds) {
            val editor = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, request)
            editor.setScale(id, scale)
            for ((x, y) in targets) {
                editor.dragTo(id, x, y)
                assertClear("$name, editing $id x$scale to $x,$y", request, editor.geometry)
                // What was saved must come back exactly where the editor showed it.
                val live = TouchControlsLayoutEngine.compute(request.copy(customLayout = TouchCustomLayout.fromJson(editor.layout.toJson())))
                val shown = editor.geometry.boundsOf(id) ?: throw AssertionError()
                val placed = live.boundsOf(id) ?: throw AssertionError()
                assertEquals("$name: $id x", shown.centerX, placed.centerX, 0.6f)
                assertEquals("$name: $id y", shown.centerY, placed.centerY, 0.6f)
                assertClear("$name, live $id", request, live)
            }
        }
    }

    @Test
    fun bookPostureKeepsEveryControlOffTheHinge() {
        for (console in TouchConsoleProfile.values()) {
            sweep("book / $console", request(841, 701, vertical(410, 430), console = console, expectHud = false))
        }
        sweep("zero-width crease", request(841, 701, vertical(420, 420), expectHud = false))
    }

    @Test
    fun tabletopAndFullscreenKeepEveryControlOffTheHud() {
        val hinge = FoldSnapshot(RectPx(0, 412, 704, 432), FoldOrientation.HORIZONTAL, FoldState.HALF_OPENED, isSeparating = true)
        for (console in TouchConsoleProfile.values()) {
            sweep("tabletop / $console", request(
                704, 844, hinge, console = console, expectHud = true, expectLayout = TouchControlsLayout.TABLETOP_SPLIT_DECK
            ))
        }
        sweep("phone landscape", request(915, 412, insets = InsetsPx(left = 48, right = 24), expectHud = true))
        sweep("tablet fullscreen", request(1280, 800, override = UserLayoutOverride.GAME_FULLSCREEN, expectHud = true))
    }

    @Test
    fun fullscreenAcrossAHalfOpenFoldAvoidsBothTheCreaseAndTheHud() {
        val fold = vertical(420, 420).copy(isSeparating = false)
        val request = request(841, 701, fold, override = UserLayoutOverride.GAME_FULLSCREEN, expectHud = true)
        assertEquals(2, request.exclusions.size)
        sweep("crease and HUD", request)
    }

    @Test
    fun aSavedLayoutMovesOffTheHingeWhenThePostureChangesAndReturnsAfterwards() {
        val centred = TouchCustomLayout.DEFAULT.with(TouchControlId.DPAD, TouchControlPlacement(0.5f, 0.6f))
        val flat = request(841, 701).copy(customLayout = centred)
        val book = request(841, 701, vertical(410, 430)).copy(customLayout = centred)
        fun centre(r: TouchControlsLayoutRequest) = TouchControlsLayoutEngine.compute(r).boundsOf(TouchControlId.DPAD)?.centerX ?: 0f
        assertEquals(420.5f, centre(flat), 0.01f)
        assertClear("book", book, TouchControlsLayoutEngine.compute(book))
        assertTrue("moved", kotlin.math.abs(centre(book) - 420f) > 70f)
        assertEquals("the saved position is not rewritten", 420.5f, centre(flat), 0.01f)

        // The same while the editor is open.
        val editor = TouchLayoutEditorState(centred, flat)
        editor.request = book
        assertClear("editor", book, editor.geometry)
        assertFalse(editor.isDirty)
    }

    @Test
    fun aFlatSeamlessCreaseIsUsableScreen() {
        val flat = vertical(420, 420, state = FoldState.FLAT, gap = false)
        assertTrue(request(841, 701, flat, override = UserLayoutOverride.DOCKED_SPLIT).exclusions.isEmpty())
    }

    @Test
    fun defaultLayoutsAreAlreadyClearAndUnchangedInOrdinaryWindows() {
        val windows = listOf(412 to 915, 360 to 740, 915 to 412, 740 to 360, 841 to 701, 1280 to 800, 800 to 1280)
        for ((w, h) in windows) for (scale in listOf(0.8f, 1f, 1.25f)) {
            val request = request(w, h, scale = scale)
            val g = TouchControlsLayoutEngine.compute(request)
            assertClear("$w x $h", request, g)
            assertEquals("$w x $h", TouchControlsLayoutEngine.compute(request.copy(exclusions = emptyList())), g)
        }
    }

    /** A phone-width clamshell deck has less room beside the HUD than the default columns use. */
    @Test
    fun narrowClamshellDefaultsAreMovedOutFromUnderTheHud() {
        for ((w, h) in listOf(412 to 915, 360 to 740)) for (scale in listOf(0.8f, 1f, 1.25f)) {
            val request = request(
                w, h, override = UserLayoutOverride.CLAMSHELL_TABLETOP, scale = scale, expectHud = true,
                expectLayout = TouchControlsLayout.TABLETOP_SPLIT_DECK
            )
            assertClear("$w x $h @ $scale", request, TouchControlsLayoutEngine.compute(request))
            val state = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, request)
            assertEquals("$w x $h @ $scale", emptySet<TouchControlId>(), state.overlapping())
        }
    }

    /** Both maximum scales together: a 275 dp D-pad beside a HUD that leaves 108 dp. */
    @Test
    fun maximumScaleControlsStayOffTheHudOnANarrowClamshell() {
        for ((w, h) in listOf(360 to 915, 360 to 740, 320 to 640)) for (console in TouchConsoleProfile.values()) {
            val name = "$w x $h / $console"
            val request = request(
                w, h, override = UserLayoutOverride.CLAMSHELL_TABLETOP, console = console,
                scale = TouchControlsLayoutEngine.MAX_SCALE, expectHud = true,
                expectLayout = TouchControlsLayout.TABLETOP_SPLIT_DECK
            )
            sweep(name, request)
            val everything = TouchControlId.values().fold(TouchCustomLayout.DEFAULT) { layout, id ->
                layout.with(id, TouchControlPlacement(0.5f, 0.5f, TouchControlPlacement.MAX_SCALE))
            }
            val g = TouchControlsLayoutEngine.compute(request.copy(customLayout = everything))
            assertClear("$name, everything on the HUD", request, g)
            assertEquals(name, TouchControlsLayoutEngine.compute(request).controlIds, g.controlIds)
            assertTrue("$name: D-pad still usable", (g.dpad?.radius ?: 0f) * 2f >= 48f)
        }
    }

    /** Whatever is excluded, a control is never left underneath it. */
    @Test
    fun aControlIsNeverLeftOnAnExclusionHoweverLittleRoomThereIs() {
        val request = TouchControlsLayoutRequest(360, 400, 1f, TouchControlsLayout.TABLETOP_SPLIT_DECK, rewindAvailable = true)
        val ids = TouchControlsLayoutEngine.compute(request).controlIds
        for (free in listOf(100, 40, 10)) {
            val squeezed = request.copy(exclusions = listOf(RectPx(free, 0, 360, 400)))
            val g = TouchControlsLayoutEngine.compute(squeezed)
            assertClear("$free px free", squeezed, g)
            assertEquals("$free px free", ids, g.controlIds)
        }
        val covered = request.copy(exclusions = listOf(RectPx(0, 0, 360, 400)))
        assertEquals(emptyList<TouchControlId>(), TouchControlsLayoutEngine.compute(covered).controlIds)
    }

    @Test
    fun aFloatingStickDoesNotSpawnUnderTheHud() {
        val request = request(1280, 800, override = UserLayoutOverride.GAME_FULLSCREEN).copy(
            floatingStick = true, exclusions = listOf(RectPx(200, 100, 400, 300))
        )
        val zone = TouchControlsLayoutEngine.compute(request).stickZone ?: throw AssertionError()
        assertFalse(zone.contains(250f, 200f))
        assertTrue(zone.contains(150f, 200f))
    }

    // ---- Side-by-side DS ----

    @Test
    fun narrowSideBySideDsKeepsTheStylusScreenClear() {
        for (scale in listOf(0.8f, 1f, 1.25f)) {
            val request = TouchControlsLayoutRequest(
                512, 360, 1f, TouchControlsLayout.CORNER_ANCHORED_BOUNDED, RectPx(0, 84, 512, 276),
                scale = scale, rewindAvailable = true, console = TouchConsoleProfile.NDS
            )
            val stylus = FloatRect(256f, 84f, 512f, 276f)
            assertEquals(stylus, TouchConsoleProfile.NDS.touchScreenRect(request.videoViewport))
            val g = TouchControlsLayoutEngine.compute(request)
            for (id in g.controlIds) {
                assertFalse("@ $scale: $id ${g.boundsOf(id)}", g.boundsOf(id)?.intersects(stylus) == true)
            }
            assertEquals(TouchConsoleProfile.NDS.buttonBits, g.buttons.fold(0) { bits, b -> bits or b.bit })
            assertClear("@ $scale", request, g)
            assertEquals("@ $scale", emptySet<TouchControlId>(), TouchLayoutEditorState(TouchCustomLayout.DEFAULT, request).overlapping())
        }
    }

    /** Below the width that fits two columns beside the stylus screen, controls still never cover it. */
    @Test
    fun tinySideBySideDsWindowsKeepTheStylusScreenClear() {
        val sideBySide = CorePresentationSpec(CoreKind.NDS, 512f / 192f)
        for ((w, h) in listOf(512 to 360, 512 to 320, 480 to 320, 440 to 300, 400 to 300)) for (scale in listOf(0.8f, 1f, 1.25f)) {
            val request = request(
                w, h, insets = InsetsPx.ZERO, override = UserLayoutOverride.GAME_FULLSCREEN,
                console = TouchConsoleProfile.NDS, scale = scale, core = sideBySide
            )
            val name = "$w x $h @ $scale"
            val stylus = TouchConsoleProfile.NDS.touchScreenRect(request.videoViewport) ?: throw AssertionError(name)
            val g = TouchControlsLayoutEngine.compute(request)
            assertClear(name, request, g)
            for (id in g.controlIds) assertFalse("$name: $id", g.boundsOf(id)?.intersects(stylus) == true)
            if (h == 360) {
                val state = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, request)
                assertEquals("$name: overlapping controls", emptySet<TouchControlId>(), state.overlapping())
            }
        }
    }

    @Test
    fun aControlTheUserPutOnTheStylusScreenStaysThere() {
        val request = TouchControlsLayoutRequest(
            512, 360, 1f, TouchControlsLayout.CORNER_ANCHORED_BOUNDED, RectPx(0, 84, 512, 276),
            console = TouchConsoleProfile.NDS,
            customLayout = TouchCustomLayout.DEFAULT.with(TouchControlId.R, TouchControlPlacement(0.75f, 0.5f))
        )
        assertEquals(384f, TouchControlsLayoutEngine.compute(request).boundsOf(TouchControlId.R)?.centerX ?: 0f, 0.01f)
    }

    @Test
    fun sideBySideDsControlsLeaveTheTouchScreenClear() {
        val sideBySide = CorePresentationSpec(CoreKind.NDS, 512f / 192f)
        for ((w, h) in listOf(800 to 360, 915 to 412, 740 to 360, 640 to 360, 1280 to 800)) for (scale in listOf(0.8f, 1f, 1.25f)) {
            val name = "$w x $h @ $scale"
            val request = request(
                w, h, insets = InsetsPx.ZERO, override = UserLayoutOverride.GAME_FULLSCREEN,
                console = TouchConsoleProfile.NDS, scale = scale, core = sideBySide
            )
            val touchScreen = TouchConsoleProfile.NDS.touchScreenRect(request.videoViewport) ?: throw AssertionError(name)
            assertEquals("$name: side by side", w / 2f, touchScreen.left, 1f)
            val g = TouchControlsLayoutEngine.compute(request)
            assertEquals(name, TouchConsoleProfile.NDS.buttonBits, g.buttons.fold(0) { bits, b -> bits or b.bit })
            for (id in g.controlIds) {
                val bounds = g.boundsOf(id) ?: throw AssertionError()
                assertFalse("$name: $id $bounds covers $touchScreen", bounds.intersects(touchScreen))
            }
            assertClear(name, request, g)
            val state = TouchLayoutEditorState(TouchCustomLayout.DEFAULT, request)
            assertEquals("$name: overlapping controls", emptySet<TouchControlId>(), state.overlapping())
            val zone = TouchControlsLayoutEngine.compute(request.copy(floatingStick = true)).stickZone
            assertFalse(name, zone?.contains(touchScreen.left + 1f, touchScreen.centerY) == true)
        }
    }
}
