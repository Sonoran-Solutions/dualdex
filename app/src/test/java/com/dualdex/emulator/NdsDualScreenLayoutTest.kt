package com.dualdex.emulator

import com.dualdex.adaptive.AdaptiveLayoutInput
import com.dualdex.adaptive.CompanionHostMode
import com.dualdex.adaptive.CorePresentationSpec
import com.dualdex.adaptive.DisplayLayoutPolicy
import com.dualdex.adaptive.FoldOrientation
import com.dualdex.adaptive.FoldSnapshot
import com.dualdex.adaptive.FoldState
import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.ResolvedAdaptiveLayout
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.adaptive.WindowGeometrySnapshot
import com.dualdex.adaptive.videoInControls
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
import kotlin.math.roundToInt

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
    fun integerZoomUsesTheActualFrameAndKeepsStylusCoordinatesOnTheTouchScreen() {
        val split = view(NdsLayoutMode.DS_TOP_BOTTOM_SPLIT, SECONDARY, secondary = true)!!
        val touch = layout.placements(split, 1281, 961, stretch = true, integerScaleWidth = 512)
        assertRect(128f, 96f, 1152f, 864f, touch.rectOf(BOTTOM))
        assertNull(layout.pointerFor(touch, 127f, 480f))
        assertNotNull(layout.pointerFor(touch, 128f, 480f))

        val pair = layout.placements(NdsView(NdsArrangement.STACKED, TOP), 800, 800, integerScaleWidth = 256)
        assertRect(144f, 16f, 656f, 400f, pair.rectOf(TOP))
        assertRect(144f, 400f, 656f, 784f, pair.rectOf(BOTTOM))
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

    // ---- DS control strip ----

    private class Strip(
        val rect: NdsRect,
        val layout: ResolvedAdaptiveLayout,
        val touch: TouchControlsGeometry,
        val safe: RectPx,
        val label: String
    ) {
        val pane get() = layout.gamePaneRect!!
        val hud get() = layout.glanceHudRect?.toNds()
    }

    /** The strip in a [w] x [h] dp window, solved from the same layout and touch geometry as in the app. */
    private fun strip(
        w: Int, h: Int, density: Float = 1f, foldAtDp: Int? = null, insetsDp: InsetsPx = InsetsPx.ZERO,
        aspect: Float = 1.5f, touchScale: Float = 1f, rewind: Boolean = true
    ): Strip {
        fun px(dp: Int) = (dp * density).roundToInt()
        val window = RectPx(0, 0, px(w), px(h))
        val insets = InsetsPx(px(insetsDp.left), px(insetsDp.top), px(insetsDp.right), px(insetsDp.bottom))
        val fold = foldAtDp?.let {
            FoldSnapshot(RectPx(0, px(it), window.right, px(it)), FoldOrientation.HORIZONTAL, FoldState.HALF_OPENED)
        }
        val geometry = WindowGeometrySnapshot(window, density, insets, fold = fold)
        val resolved = DisplayLayoutPolicy.resolve(
            AdaptiveLayoutInput(geometry, core = CorePresentationSpec.GBA().copy(displayAspect = aspect))
        )
        val touch = resolved.touchControlsRect?.let { controls ->
            val safe = geometry.touchSafeRect.clippedTo(controls)
            TouchControlsLayoutEngine.compute(
                TouchControlsLayoutRequest(
                    controls.width, controls.height, density, resolved.touchControlsLayout, resolved.videoInControls(),
                    InsetsPx(safe.left - controls.left, safe.top - controls.top,
                        controls.right - safe.right, controls.bottom - safe.bottom),
                    touchScale, rewindAvailable = rewind
                )
            )
        } ?: TouchControlsGeometry.EMPTY
        val (stripW, stripH) = NdsControlStrip.preferredSizePx(density)
        val rect = layout.placeControlStrip(
            resolved, touch, hudVisible = true, window.width, window.height, insets, stripW, stripH
        )!!
        val label = "${w}x$h@$density aspect $aspect rewind $rewind: $rect"
        assertEquals(label, stripW.toFloat(), rect.width, 0f)
        assertEquals(label, stripH.toFloat(), rect.height, 0f)
        return Strip(rect, resolved, touch, geometry.touchSafeRect, label)
    }

    private fun Strip.assertOnTheGame() {
        for (bounds in listOf(pane, safe)) {
            assertTrue("$label outside $bounds", rect.left >= bounds.left && rect.top >= bounds.top &&
                rect.right <= bounds.right && rect.bottom <= bounds.bottom)
        }
    }

    /** In window pixels, by name. */
    private fun Strip.controls(): Map<String, NdsRect> {
        val origin = layout.touchControlsRect ?: return emptyMap()
        val targets = touch.utilities.map { "${it.action}" to it.hitRect } +
            touch.buttons.map { it.label to it.hitRect } + listOfNotNull(touch.dpad?.let { "D-pad" to it.bounds })
        assertEquals("$label: the pills, six buttons and a D-pad", touch.utilities.size + 7, targets.size)
        return targets.associate { (name, hit) ->
            name to NdsRect(origin.left + hit.left, origin.top + hit.top, origin.left + hit.right, origin.top + hit.bottom)
        }
    }

    private fun Strip.assertCoversNothing() {
        assertOnTheGame()
        hud?.let { assertEquals("$label covers the HUD $it", 0f, rect.overlapArea(it), 0f) }
        for ((name, target) in controls()) assertEquals("$label covers $name $target", 0f, rect.overlapArea(target), 0f)
    }

    /** Tries every pixel, independently of how the layout searches. */
    private fun Strip.freePlaceExists(): Boolean {
        val obstacles = controls().values + listOfNotNull(hud)
        val area = pane.clippedTo(safe)
        val (w, h) = rect.width.toInt() to rect.height.toInt()
        return (area.top..area.bottom - h).any { y ->
            (area.left..area.right - w).any { x ->
                val at = NdsRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
                obstacles.none { it.overlapArea(at) > 0f }
            }
        }
    }

    /**
     * Nothing is covered, unless the controls leave no free place in the window. Then the strip is
     * still off the HUD and the utility pills. Returns whether it is clear of everything.
     */
    private fun Strip.assertCoversNothingAvoidable(): Boolean {
        assertOnTheGame()
        val covered = (controls() + listOfNotNull(hud?.let { "HUD" to it })).filterValues { rect.overlapArea(it) > 0f }.keys
        if (covered.isEmpty()) return true
        assertFalse("$label covers $covered although there is a free place", freePlaceExists())
        val kept = touch.utilities.map { "${it.action}" } + "HUD"
        assertTrue("$label covers $covered", covered.none { it in kept })
        return false
    }

    private companion object {
        /** GBA, and the DS arrangements: one screen, stacked, side by side, one large and one small. */
        val ASPECTS = listOf(1.5f, 4f / 3f, 2f / 3f, 8f / 3f, 2f)

        fun RectPx.toNds() = NdsRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
    }

    @Test
    fun theStripStaysAboveTheFoldOfATabletop() {
        for (density in listOf(1f, 2f)) for (aspect in ASPECTS) {
            val strip = strip(704, 852, density, foldAtDp = 438, aspect = aspect)
            fun px(dp: Int) = (dp * density).roundToInt()
            assertEquals(RectPx(0, 0, px(704), px(438)), strip.pane)
            assertEquals(RectPx(px(180), px(438), px(524), px(852)), strip.layout.glanceHudRect)
            assertEquals(TouchControlsLayout.TABLETOP_SPLIT_DECK, strip.touch.layout)
            strip.assertCoversNothing()
        }
        assertRect(268f, 0f, 436f, 56f, strip(704, 852, foldAtDp = 438).rect)
    }

    @Test
    fun theStripStaysOffTheUtilityPillsOfAPortraitPhone() {
        for (density in listOf(1f, 3f)) {
            val strip = strip(360, 800, density)
            assertEquals(TouchControlsLayout.PORTRAIT_DECK, strip.touch.layout)
            assertEquals(TouchUtilityAction.values().toList(), strip.touch.utilities.map { it.action })
            assertEquals("the HUD is right below the game", strip.pane.bottom, strip.layout.glanceHudRect!!.top)
            strip.assertCoversNothing()
        }
        assertRect(96f, 0f, 264f, 56f, strip(360, 800).rect)
    }

    @Test
    fun theStripAvoidsAHudThatFloatsOverTheGame() {
        for (density in listOf(1f, 2.625f)) for (aspect in ASPECTS) {
            val phone = strip(800, 360, density, insetsDp = InsetsPx(24, 0, 24, 16), aspect = aspect)
            assertTrue("the HUD is on the game", phone.pane.intersects(phone.layout.glanceHudRect!!))
            phone.assertCoversNothing()
        }
        assertEquals(TouchControlsLayout.LANDSCAPE_PILLARBOX, strip(800, 360).touch.layout)

        // Stacked DS screens in portrait: under the HUD on the upper screen, not over the touch screen.
        val stacked = strip(360, 800, aspect = 2f / 3f)
        assertTrue(stacked.pane.intersects(stacked.layout.glanceHudRect!!))
        stacked.assertCoversNothing()
        assertEquals(stacked.hud!!.bottom, stacked.rect.top, 0f)
    }

    @Test
    fun theStripStaysOffTheDockedCompanionOfATablet() {
        for (density in listOf(1f, 2f)) for (aspect in ASPECTS) {
            val tablet = strip(1280, 720, density, insetsDp = InsetsPx(0, 24, 0, 24), aspect = aspect)
            assertEquals(CompanionHostMode.DOCKED_RIGHT, tablet.layout.companionHostMode)
            assertEquals(0f, tablet.rect.overlapArea(tablet.layout.companionPaneRect!!.toNds()), 0f)
            tablet.assertCoversNothing()
        }
    }

    @Test
    fun theStripStaysOnTheGameInEveryWindow() {
        for (rewind in listOf(false, true)) for (aspect in ASPECTS) {
            for (w in 280..1400 step 40) for (h in 280..1400 step 40) {
                val strip = strip(w, h, aspect = aspect, insetsDp = InsetsPx(0, 24, 0, 16), rewind = rewind)
                val clear = strip.assertCoversNothingAvoidable()
                // Only windows this small can be too full of controls for the strip.
                assertTrue("${strip.label} covers a control", clear || (w <= 360 && h <= 480))
            }
        }
    }

    @Test
    fun theStripCoversNothingInSplitScreenAndLandscapeWindows() {
        val windows = listOf(
            360 to 400, 360 to 416, 360 to 800, 412 to 420, 600 to 480, 640 to 720, 704 to 852,
            640 to 360, 800 to 360, 1280 to 720
        )
        val full = mutableSetOf<Triple<Int, Int, Boolean>>()
        for (rewind in listOf(false, true)) for ((w, h) in windows) for (density in listOf(1f, 2.625f)) for (aspect in ASPECTS) {
            if (!strip(w, h, density, aspect = aspect, rewind = rewind).assertCoversNothingAvoidable()) {
                full += Triple(w, h, rewind)
            }
        }
        // With the rewind pill, the HUD and the controls of these two leave no gap as large as the strip.
        assertEquals(setOf(Triple(360, 400, true), Triple(360, 416, true)), full)

        // Free only between the pills, right below the HUD and off the center.
        for (h in listOf(400, 416)) for (aspect in ASPECTS) strip(360, h, aspect = aspect, rewind = false).assertCoversNothing()
        assertRect(112f, 48f, 280f, 104f, strip(360, 400, aspect = 4f / 3f, rewind = false).rect)
        assertRect(112f, 48f, 280f, 104f, strip(360, 416, aspect = 4f / 3f, rewind = false).rect)
    }

    @Test
    fun aCrowdedStripMovesAsideThenCoversAsLittleAsPossible() {
        val pane = RectPx(0, 0, 400, 300)
        fun place(avoid: List<NdsRect>, priority: List<NdsRect> = emptyList(), within: RectPx = pane) =
            layout.placeControlStrip(400, 300, InsetsPx(10, 20, 10, 20), within, 100, 50, avoid, priority)

        assertRect(150f, 20f, 250f, 70f, place(emptyList()))
        // Both edges are taken: directly under the upper obstacle.
        val upper = NdsRect(0f, 0f, 400f, 90.5f)
        val lower = NdsRect(0f, 200f, 400f, 300f)
        assertRect(150f, 91f, 250f, 141f, place(listOf(upper, lower)))

        // Both corners and the center of the only free row are taken: between two obstacles.
        val between = listOf(upper, lower, NdsRect(0f, 90f, 200.5f, 200f), NdsRect(320f, 90f, 400f, 200f))
        assertRect(201f, 91f, 301f, 141f, place(between))

        // No free spot: the bottom covers less, unless that is where the utility pills are.
        val all = NdsRect(0f, 0f, 400f, 300f)
        val bar = NdsRect(0f, 0f, 400f, 100f)
        assertEquals(230f, place(listOf(all, bar)).top, 0f)
        val pills = NdsRect(0f, 240f, 400f, 300f)
        assertEquals(0f, place(listOf(all, pills, bar), listOf(pills)).overlapArea(pills), 0f)

        // A pane too small for the strip: still on screen, inside the insets.
        val tiny = place(emptyList(), within = RectPx(380, 280, 400, 300))
        assertTrue("$tiny", tiny.left >= 10f && tiny.top >= 20f && tiny.right <= 390f && tiny.bottom <= 280f)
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
            "NdsDualScreenLayout.placeControlStrip(", "createNdsSurface = ::createSecondNdsSurface", "surfaceRole = NdsSurfaceRole.SECONDARY"
        )) assertTrue("MainActivity must call $call", call in activity)
        assertTrue("createNdsSurface?.invoke(" in java.io.File(main, "companion/CompanionPresentation.kt").readText())
    }
}
