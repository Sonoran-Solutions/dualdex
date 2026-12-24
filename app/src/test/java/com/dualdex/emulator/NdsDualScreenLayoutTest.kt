package com.dualdex.emulator

import com.dualdex.emulator.NdsScreen.BOTTOM
import com.dualdex.emulator.NdsScreen.TOP
import com.dualdex.emulator.NdsSurfaceRole.PRIMARY
import com.dualdex.emulator.NdsSurfaceRole.SECONDARY
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NdsDualScreenLayoutTest {

    private val layout = NdsDualScreenLayout
    private val eps = 0.01f

    private fun view(
        mode: NdsLayoutMode,
        role: NdsSurfaceRole = PRIMARY,
        swapped: Boolean = false,
        secondary: Boolean = false,
        display: Pair<Int, Int> = 1920 to 1080
    ) = layout.viewFor(NdsDisplayState(mode, swapped), role, secondary, display.first, display.second)

    private fun place(mode: NdsLayoutMode, w: Int, h: Int, swapped: Boolean = false, hinge: NdsRect? = null) =
        layout.placements(view(mode, swapped = swapped, display = w to h)!!, w, h, hinge)

    private fun List<NdsPlacement>.rectOf(screen: NdsScreen) = single { it.screen == screen }.rect

    private fun assertRect(l: Float, t: Float, r: Float, b: Float, actual: NdsRect) {
        assertEquals("left of $actual", l, actual.left, eps)
        assertEquals("top of $actual", t, actual.top, eps)
        assertEquals("right of $actual", r, actual.right, eps)
        assertEquals("bottom of $actual", b, actual.bottom, eps)
    }

    @Test
    fun recognizesOnlyStackedFramesFrom1xTo4x() {
        for (scale in 1..4) assertTrue("${scale}x", layout.isStackedFrame(256 * scale, 384 * scale))
        for ((w, h) in listOf(256 to 192, 512 to 192, 240 to 160, 160 to 144, 256 to 400, 512 to 384, 1280 to 1920, 0 to 0, -256 to -384)) {
            assertFalse("${w}x$h", layout.isStackedFrame(w, h))
        }
    }

    @Test
    fun eachScreenIsOneHalfOfTheTexture() {
        assertEquals(NdsRect(0f, 0f, 1f, 0.5f), layout.uvFor(TOP))
        assertEquals(NdsRect(0f, 0.5f, 1f, 1f), layout.uvFor(BOTTOM))
    }

    @Test
    fun theSystemGeometryIsTheStackedFrame() {
        val geometry = CoreVideoGeometry.forSystem(SystemDescriptor.forSystem(SystemId.NDS))
        assertEquals(256 to 384, geometry.fbWidth to geometry.fbHeight)
        assertEquals(2f / 3f, geometry.displayAspect, 0f)
        assertEquals(CoreVideoGeometry.GBA_DEFAULT, CoreVideoGeometry.forSystem(SystemDescriptor.forSystem(SystemId.GBA)))
    }

    @Test
    fun splitPutsTheTopScreenOnDisplay0AndTheTouchScreenOnDisplay1() {
        val mode = NdsLayoutMode.DS_TOP_BOTTOM_SPLIT
        assertEquals(NdsView(NdsArrangement.SINGLE, TOP), view(mode, PRIMARY, secondary = true))
        assertEquals(NdsView(NdsArrangement.SINGLE, BOTTOM), view(mode, SECONDARY, secondary = true))
        assertEquals(NdsView(NdsArrangement.SINGLE, BOTTOM), view(mode, PRIMARY, swapped = true, secondary = true))
        assertEquals(NdsView(NdsArrangement.SINGLE, TOP), view(mode, SECONDARY, swapped = true, secondary = true))
    }

    @Test
    fun splitWithoutASecondSurfaceStillShowsTheTouchScreen() {
        val placements = layout.placements(view(NdsLayoutMode.DS_TOP_BOTTOM_SPLIT, secondary = false)!!, 1920, 1080)
        assertEquals(setOf(TOP, BOTTOM), placements.map { it.screen }.toSet())
    }

    @Test
    fun onlySplitUsesTheSecondDisplay() {
        for (mode in NdsLayoutMode.values().filter { it != NdsLayoutMode.DS_TOP_BOTTOM_SPLIT }) {
            assertNull("$mode", view(mode, SECONDARY, secondary = true))
        }
    }

    @Test
    fun bothScreensUseTheArrangementThatFitsTheDisplayBest() {
        val mode = NdsLayoutMode.DS_BOTH_TOP_COMPANION_BOTTOM
        assertEquals(NdsArrangement.SIDE_BY_SIDE, view(mode, display = 1920 to 1080)?.arrangement)
        assertEquals(NdsArrangement.STACKED, view(mode, display = 1080 to 2340)?.arrangement)
        assertEquals(NdsArrangement.STACKED, view(mode, display = 1240 to 1080)?.arrangement)
    }

    @Test
    fun singleFocusFlipsBetweenTheScreens() {
        val mode = NdsLayoutMode.DS_SINGLE_FOCUS_FLIP
        assertEquals(listOf(TOP), place(mode, 1920, 1080).map { it.screen })
        assertEquals(listOf(BOTTOM), place(mode, 1920, 1080, swapped = true).map { it.screen })
        assertRect(240f, 0f, 1680f, 1080f, place(mode, 1920, 1080).rectOf(TOP))
    }

    @Test
    fun arrangementsKeepBothScreensAt4By3() {
        place(NdsLayoutMode.PORTRAIT_STACKED, 1080, 2340).let {
            assertRect(0f, 360f, 1080f, 1170f, it.rectOf(TOP))
            assertRect(0f, 1170f, 1080f, 1980f, it.rectOf(BOTTOM))
        }
        place(NdsLayoutMode.LANDSCAPE_SIDE_BY_SIDE, 1920, 1080).let {
            assertRect(0f, 180f, 960f, 900f, it.rectOf(TOP))
            assertRect(960f, 180f, 1920f, 900f, it.rectOf(BOTTOM))
        }
        place(NdsLayoutMode.LANDSCAPE_HYBRID_FOCUS, 1920, 960).let {
            assertRect(0f, 0f, 1280f, 960f, it.rectOf(TOP))
            assertRect(1280f, 480f, 1920f, 960f, it.rectOf(BOTTOM))
        }
        for (mode in NdsLayoutMode.values()) for ((w, h) in listOf(1920 to 1080, 1080 to 2340, 777 to 613)) {
            for ((screen, r) in place(mode, w, h)) {
                assertEquals("$mode $screen ${w}x$h", 4f / 3f, r.width / r.height, eps)
                assertTrue("$mode $r in ${w}x$h", r.left >= -eps && r.top >= -eps && r.right <= w + eps && r.bottom <= h + eps)
            }
        }
    }

    @Test
    fun swapExchangesTheScreensWithoutMovingAnyRectangle() {
        for (mode in NdsLayoutMode.values().filter { it != NdsLayoutMode.DS_SINGLE_FOCUS_FLIP }) {
            val before = place(mode, 1920, 1080)
            val after = place(mode, 1920, 1080, swapped = true)
            assertEquals("$mode", before.map { it.rect }, after.map { it.rect })
            assertEquals("$mode", before.map { it.screen.other }, after.map { it.screen })
        }
    }

    @Test
    fun clamshellKeepsTheHingeClear() {
        val hinge = NdsRect(0f, 1000f, 1800f, 1080f)
        val it = place(NdsLayoutMode.FOLDABLE_CLAMSHELL, 1800, 2200, hinge = hinge)
        assertTrue(it.rectOf(TOP).bottom <= hinge.top + eps)
        assertTrue(it.rectOf(BOTTOM).top >= hinge.bottom - eps)
        // A zero-height fold is still a split line; an unusable one falls back to the middle.
        assertTrue(place(NdsLayoutMode.FOLDABLE_CLAMSHELL, 1800, 2200, hinge = NdsRect(0f, 900f, 1800f, 900f)).rectOf(BOTTOM).top >= 900f - eps)
        for (bad in listOf(null, NdsRect(0f, 0f, 1800f, 0f), NdsRect(0f, 2100f, 1800f, 2300f))) {
            val split = place(NdsLayoutMode.FOLDABLE_CLAMSHELL, 1800, 2200, hinge = bad)
            assertTrue("$bad", split.rectOf(TOP).bottom <= 1100f + eps && split.rectOf(BOTTOM).top >= 1100f - eps)
        }
    }

    @Test
    fun surfaceAspectMatchesTheArrangementAndNeverTheSurface() {
        fun aspect(mode: NdsLayoutMode, w: Int, h: Int) = layout.aspectOf(view(mode, display = w to h)!!, w, h)
        assertEquals(2f / 3f, aspect(NdsLayoutMode.PORTRAIT_STACKED, 1080, 2340), 0f)
        assertEquals(8f / 3f, aspect(NdsLayoutMode.DS_BOTH_TOP_COMPANION_BOTTOM, 1920, 1080), 0f)
        assertEquals(2f, aspect(NdsLayoutMode.LANDSCAPE_HYBRID_FOCUS, 1920, 1080), 0f)
        assertEquals(4f / 3f, aspect(NdsLayoutMode.DS_SINGLE_FOCUS_FLIP, 1920, 1080), 0f)
        assertEquals(1800f / 2200f, aspect(NdsLayoutMode.FOLDABLE_CLAMSHELL, 1800, 2200), 0f)
        assertTrue(aspect(NdsLayoutMode.FOLDABLE_CLAMSHELL, 0, 0) > 0f)
    }

    @Test
    fun stretchFillsTheSurfaceAndDegenerateSurfacesShowNothing() {
        val stacked = view(NdsLayoutMode.PORTRAIT_STACKED)!!
        val filled = layout.placements(stacked, 1000, 500, stretch = true)
        assertRect(0f, 0f, 1000f, 250f, filled.rectOf(TOP))
        assertRect(0f, 250f, 1000f, 500f, filled.rectOf(BOTTOM))
        assertTrue(layout.placements(stacked, 0, 500).isEmpty())
        assertTrue(layout.placements(stacked, 500, -1).isEmpty())
    }

    @Test
    fun touchesInsideTheBottomScreenMapToTheLowerHalfOfTheFrame() {
        val placements = place(NdsLayoutMode.LANDSCAPE_SIDE_BY_SIDE, 1920, 1080)
        assertEquals(NdsPointer(-0x7fff, 0), layout.pointerFor(placements, 960f, 180f))
        assertEquals(NdsPointer(0, 0x4000), layout.pointerFor(placements, 1440f, 540f))

        // Undo the core's own mapping (pointer to frame pixel) for the center of every DS pixel.
        val r = placements.rectOf(BOTTOM)
        for (px in 0 until 256) for (py in 0 until 192) {
            val p = layout.pointerFor(placements, r.left + (px + 0.5f) * r.width / 256, r.top + (py + 0.5f) * r.height / 192)!!
            assertEquals(px, (p.x + 0x7fff) * 256 / 0xffff)
            assertEquals(192 + py, (p.y + 0x7fff) * 384 / 0xffff)
        }
    }

    @Test
    fun touchesOnTheTopScreenOrTheBarsAreIgnored() {
        val placements = place(NdsLayoutMode.LANDSCAPE_SIDE_BY_SIDE, 1920, 1080)
        for ((x, y) in listOf(
            480f to 540f, 959.9f to 540f, // top screen
            1440f to 100f, 1440f to 900f, 1920f to 540f, // bars and exclusive edges
            -1f to -1f, Float.NaN to 540f
        )) assertNull("$x,$y", layout.pointerFor(placements, x, y))
        // Swapping moves the touch screen with it.
        val swapped = place(NdsLayoutMode.LANDSCAPE_SIDE_BY_SIDE, 1920, 1080, swapped = true)
        assertNotNull(layout.pointerFor(swapped, 480f, 540f))
        assertNull(layout.pointerFor(swapped, 1440f, 540f))
        // No touch screen shown, nothing to touch, clamped or not.
        val topOnly = place(NdsLayoutMode.DS_SINGLE_FOCUS_FLIP, 1920, 1080)
        assertNull(layout.pointerFor(topOnly, 960f, 540f, clamp = true))
        assertNull(layout.pointerFor(emptyList(), 0f, 0f, clamp = true))
    }

    @Test
    fun aStylusStartsInsideAndIsThenClamped() {
        val placements = place(NdsLayoutMode.LANDSCAPE_SIDE_BY_SIDE, 1920, 1080)
        val sent = mutableListOf<Triple<Int, Int, Boolean>>()
        val stylus = NdsStylusTracker { x, y, pressed -> sent += Triple(x, y, pressed) }

        assertFalse("starts on the top screen", stylus.onDown(1, 400f, 500f, placements))
        stylus.onMove(1, 1440f, 540f, placements)
        stylus.onUp(1)
        assertTrue("dragging in does not press", sent.isEmpty())

        assertTrue(stylus.onDown(2, 1440f, 540f, placements))
        assertFalse("a second finger is not a stylus", stylus.onDown(3, 1500f, 540f, placements))
        stylus.onMove(3, 1000f, 200f, placements)
        stylus.onMove(2, 1440f, 540f, placements)
        stylus.onMove(2, 100f, 5000f, placements)
        stylus.onUp(3)
        assertTrue(stylus.isDown)
        stylus.onUp(2)
        stylus.cancel()
        assertEquals(
            listOf(Triple(0, 0x4000, true), Triple(-0x7fff, 0x7fff, true), Triple(-0x7fff, 0x7fff, false)),
            sent
        )
    }

    @Test
    fun aStylusIsLiftedWhenItsScreenDisappears() {
        val sent = mutableListOf<Boolean>()
        val stylus = NdsStylusTracker { _, _, pressed -> sent += pressed }
        stylus.onDown(0, 1440f, 540f, place(NdsLayoutMode.LANDSCAPE_SIDE_BY_SIDE, 1920, 1080))
        stylus.onMove(0, 1441f, 540f, place(NdsLayoutMode.DS_SINGLE_FOCUS_FLIP, 1920, 1080))
        assertEquals(listOf(true, false), sent)
        assertFalse(stylus.isDown)
    }

    @Test
    fun theControllerIsSharedStateReadPerFrame() {
        val controller = NdsDisplayController()
        assertEquals(NdsDisplayState(NdsLayoutMode.DS_BOTH_TOP_COMPANION_BOTTOM, swapped = false), controller.state)
        controller.setMode(NdsLayoutMode.DS_TOP_BOTTOM_SPLIT)
        controller.swapScreens()
        assertEquals(NdsDisplayState(NdsLayoutMode.DS_TOP_BOTTOM_SPLIT, swapped = true), controller.state)
        controller.swapScreens()
        assertFalse(controller.state.swapped)

        assertFalse(controller.secondaryAttached)
        controller.onSecondaryDetached()
        controller.onSecondaryAttached()
        assertTrue(controller.secondaryAttached)
        controller.onSecondaryDetached()
        assertFalse(controller.secondaryAttached)
    }

    @Test
    fun onlyModesTheHardwareCanShowAreOffered() {
        fun modes(second: Boolean, fold: Boolean) = layout.availableModes(second, fold)
        for (second in listOf(false, true)) for (fold in listOf(false, true)) {
            val offered = modes(second, fold)
            assertEquals(second, NdsLayoutMode.DS_TOP_BOTTOM_SPLIT in offered)
            assertEquals(fold && !second, NdsLayoutMode.FOLDABLE_CLAMSHELL in offered)
            assertTrue("the default is always offered", NdsDisplayState().mode in offered)
        }
        assertEquals("labels are distinct", NdsLayoutMode.values().size, NdsLayoutMode.values().map { it.label }.toSet().size)
    }

    @Test
    fun theSecondDisplayStaysTheCompanionsExceptInAnNdsSplit() {
        for (system in SystemId.values().toList() + null) for (mode in NdsLayoutMode.values()) {
            assertEquals(
                "$system $mode",
                system == SystemId.NDS && mode == NdsLayoutMode.DS_TOP_BOTTOM_SPLIT,
                layout.takesSecondDisplay(system, NdsDisplayState(mode))
            )
        }
    }

    @Test
    fun theHingeIsMovedIntoTheGameSurface() {
        val fold = NdsRect(0f, 1000f, 1800f, 1040f)
        assertEquals(NdsRect(-20f, 940f, 1780f, 980f), layout.hingeInSurface(fold, 20, 60, 1760, 1900))
        val hinge = layout.hingeInSurface(fold, 0, 60, 1800, 1900)
        val placed = place(NdsLayoutMode.FOLDABLE_CLAMSHELL, 1800, 1900, hinge = hinge)
        assertTrue(placed.rectOf(TOP).bottom <= 940f && placed.rectOf(BOTTOM).top >= 980f)

        assertNull("no fold", layout.hingeInSurface(null, 0, 0, 1800, 1900))
        assertNull("surface above the fold", layout.hingeInSurface(fold, 0, 0, 1800, 1000))
        assertNull("surface below the fold", layout.hingeInSurface(fold, 0, 1040, 1800, 900))
        assertNull("not laid out yet", layout.hingeInSurface(fold, 0, 0, 0, 0))
    }

    /** The views need a device; this only pins that the activity drives them through the layout. */
    @Test
    fun theActivityAndPresentationUseTheLayout() {
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "app/src/main/java/com/dualdex") }.first { it.isDirectory }
        val activity = java.io.File(main, "MainActivity.kt").readText()
        for (call in listOf(
            "setNdsScreenShown(", "NdsDualScreenLayout.takesSecondDisplay(", "ndsDisplay.swapScreens()",
            "emu.foldHinge = NdsDualScreenLayout.hingeInSurface(", ".setMicActive(active)", ".setLidClosed(!lidClosed)",
            "createNdsSurface = ::createSecondNdsSurface", "surfaceRole = NdsSurfaceRole.SECONDARY"
        )) assertTrue("MainActivity must call $call", call in activity)
        assertTrue("createNdsSurface?.invoke(" in java.io.File(main, "companion/CompanionPresentation.kt").readText())
    }
}
