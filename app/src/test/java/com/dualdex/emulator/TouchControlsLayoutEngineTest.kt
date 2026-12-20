package com.dualdex.emulator

import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.adaptive.TouchControlsLayout.CORNER_ANCHORED_BOUNDED
import com.dualdex.adaptive.TouchControlsLayout.HIDDEN
import com.dualdex.adaptive.TouchControlsLayout.LANDSCAPE_PILLARBOX
import com.dualdex.adaptive.TouchControlsLayout.PORTRAIT_DECK
import com.dualdex.adaptive.TouchControlsLayout.TABLETOP_SPLIT_DECK
import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_B
import com.dualdex.emulator.InputManager.Companion.BTN_L
import com.dualdex.emulator.InputManager.Companion.BTN_LEFT
import com.dualdex.emulator.InputManager.Companion.BTN_R
import com.dualdex.emulator.InputManager.Companion.BTN_RIGHT
import com.dualdex.emulator.InputManager.Companion.BTN_SELECT
import com.dualdex.emulator.InputManager.Companion.BTN_START
import com.dualdex.emulator.InputManager.Companion.BTN_UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixtures are the dp windows from the adaptive plan, laid out at density 1 so px == dp. */
class TouchControlsLayoutEngineTest {
    private val gameplayBits = listOf(BTN_A, BTN_B, BTN_L, BTN_R, BTN_START, BTN_SELECT)
    private val phoneLandscapeVideo = RectPx(136, 0, 730, 396) // 594 x 396 centred in 867 x 396

    private fun compute(
        width: Int,
        height: Int,
        layout: TouchControlsLayout,
        video: RectPx? = null,
        insets: InsetsPx = InsetsPx.ZERO,
        scale: Float = 1f,
        utilityOnly: Boolean = false,
        rewind: Boolean = true,
        density: Float = 1f
    ) = TouchControlsLayoutEngine.compute(
        TouchControlsLayoutRequest(width, height, density, layout, video, insets, scale, utilityOnly, rewind)
    )

    private fun TouchControlsGeometry.requireDpad(): TouchDpadSpec = dpad ?: throw AssertionError("no D-pad")

    private fun TouchControlsGeometry.button(bit: Int): TouchButtonSpec =
        buttons.singleOrNull { it.bit == bit } ?: throw AssertionError("expected exactly one button for bit $bit")

    private fun TouchControlsGeometry.requireUtility(action: TouchUtilityAction): TouchUtilitySpec =
        utility(action) ?: throw AssertionError("no $action pill")

    /** Every rect that is drawn or touchable. */
    private fun TouchControlsGeometry.allRects(): List<FloatRect> =
        listOfNotNull(dpad?.bounds) + buttons.flatMap { listOf(it.rect, it.hitRect) } +
            utilities.flatMap { listOf(it.rect, it.hitRect) }

    /** Full gameplay set, everything inside the safe rect, and no two controls overlapping. */
    private fun assertFullAndWellFormed(g: TouchControlsGeometry, width: Int, height: Int, insets: InsetsPx = InsetsPx.ZERO) {
        g.requireDpad()
        assertEquals(gameplayBits.sorted(), g.buttons.map { it.bit }.sorted())
        assertWellFormed(g, width, height, insets)
    }

    private fun assertWellFormed(g: TouchControlsGeometry, width: Int, height: Int, insets: InsetsPx = InsetsPx.ZERO) {
        val safe = FloatRect(
            insets.left.toFloat(), insets.top.toFloat(), (width - insets.right).toFloat(), (height - insets.bottom).toFloat()
        )
        for (rect in g.allRects()) assertTrue("$rect outside $safe", safe.contains(rect))
        for (button in g.buttons) assertTrue(button.hitRect.contains(button.rect))
        for (pill in g.utilities) {
            assertTrue(pill.hitRect.contains(pill.rect))
            assertTrue(pill.hitRect.width >= 48f && pill.hitRect.height >= 48f)
            assertEquals(48f, pill.rect.width, 0.01f)
            assertEquals(36f, pill.rect.height, 0.01f)
        }
        val solids = listOfNotNull(g.dpad?.bounds) + g.buttons.map { it.rect } + g.utilities.map { it.hitRect }
        for (i in solids.indices) for (j in i + 1 until solids.size) {
            assertFalse("${solids[i]} overlaps ${solids[j]}", solids[i].intersects(solids[j]))
        }
    }

    private fun assertDpSpecs(g: TouchControlsGeometry, scale: Float = 1f) {
        val diameter = g.requireDpad().radius * 2f
        assertTrue("D-pad $diameter", diameter >= 124f * scale - 0.01f && diameter <= 144f * scale + 0.01f)
        val a = g.button(BTN_A).rect
        val b = g.button(BTN_B).rect
        assertTrue("A ${a.width}", a.width >= 52f * scale - 0.01f && a.width <= 60f * scale + 0.01f)
        assertEquals(a.width, a.height, 0.01f)
        assertEquals(a.width, b.width, 0.01f)
        assertTrue("B sits down-left of A", b.centerX < a.centerX && b.centerY > a.centerY)
        for (bit in listOf(BTN_L, BTN_R)) {
            val shoulder = g.button(bit)
            assertEquals(64f * scale, shoulder.rect.width, 0.01f)
            assertEquals(36f * scale, shoulder.rect.height, 0.01f)
            assertTrue(shoulder.hitRect.width >= 48f && shoulder.hitRect.height >= 48f)
        }
        for (bit in listOf(BTN_START, BTN_SELECT)) {
            val small = g.button(bit)
            assertEquals(52f * scale, small.rect.width, 0.01f)
            assertEquals(28f * scale, small.rect.height, 0.01f)
            assertTrue(small.hitRect.width >= 48f && small.hitRect.height >= 48f)
        }
    }

    // ---- Layout fixtures ----

    @Test
    fun portraitDeckOnA20By9Phone() {
        val g = compute(412, 272, PORTRAIT_DECK)
        assertEquals(PORTRAIT_DECK, g.layout)
        assertFullAndWellFormed(g, 412, 272)
        assertDpSpecs(g)
        val dpad = g.requireDpad()
        assertTrue("D-pad on the left", dpad.bounds.right < 206f)
        assertTrue("A/B on the right", g.button(BTN_B).rect.left > 206f)
        assertTrue("L top-left", g.button(BTN_L).rect.right < 206f && g.button(BTN_L).rect.bottom < dpad.bounds.top)
        assertTrue("R top-right", g.button(BTN_R).rect.left > 206f && g.button(BTN_R).rect.bottom < dpad.bounds.top)
        assertEquals(TouchUtilityAction.values().toList(), g.utilities.map { it.action })
        for (pill in g.utilities) {
            assertTrue("pills sit on the top row", pill.hitRect.bottom <= dpad.bounds.top)
            assertTrue(pill.hitRect.left > g.button(BTN_L).rect.right && pill.hitRect.right < g.button(BTN_R).rect.left)
        }
        for (bit in listOf(BTN_START, BTN_SELECT)) {
            val rect = g.button(bit).rect
            assertTrue("START/SELECT between the clusters", rect.left > dpad.bounds.right && rect.right < g.button(BTN_B).rect.left)
            assertTrue("START/SELECT in the lower half", rect.top > 136f)
        }
    }

    @Test
    fun portraitDeckOnACompactPhone() {
        val g = compute(360, 236, PORTRAIT_DECK)
        assertFullAndWellFormed(g, 360, 236)
        assertDpSpecs(g)
        assertEquals(124f, g.requireDpad().radius * 2f, 0.01f)
        assertEquals(52f, g.button(BTN_A).rect.width, 0.01f)
    }

    @Test
    fun portraitDeckRespectsTouchSafeInsetsAndDensity() {
        val insets = InsetsPx(left = 0, top = 0, right = 0, bottom = 24)
        assertFullAndWellFormed(compute(412, 296, PORTRAIT_DECK, insets = insets), 412, 296, insets)

        // 412 x 272 dp at density 2.625: sizes scale with density, not with the pixel window.
        val dense = compute(1082, 714, PORTRAIT_DECK, density = 2.625f)
        val diameterDp = dense.requireDpad().radius * 2f / 2.625f
        assertTrue("D-pad $diameterDp dp", diameterDp in 124f..144f)
        assertEquals(48f, dense.utilities.first().hitRect.width / 2.625f, 0.01f)
    }

    @Test
    fun landscapePillarboxKeepsEveryControlOutsideTheVideo() {
        val g = compute(867, 396, LANDSCAPE_PILLARBOX, video = phoneLandscapeVideo)
        assertEquals(LANDSCAPE_PILLARBOX, g.layout)
        assertFullAndWellFormed(g, 867, 396)
        assertDpSpecs(g)
        val video = FloatRect(136f, 0f, 730f, 396f)
        for (rect in g.allRects()) assertFalse("$rect covers game pixels", rect.intersects(video))
        assertTrue(g.requireDpad().bounds.right <= 136f)
        assertTrue(g.button(BTN_L).rect.right <= 136f && g.button(BTN_SELECT).rect.right <= 136f)
        for (bit in listOf(BTN_A, BTN_B, BTN_R, BTN_START)) assertTrue(g.button(bit).rect.left >= 730f)
        for (pill in g.utilities) assertTrue("pills in the upper corners", pill.hitRect.bottom <= 80f)
    }

    @Test
    fun landscapePillarboxClampsAnOversizedScaleToTheGutter() {
        val g = compute(867, 396, LANDSCAPE_PILLARBOX, video = phoneLandscapeVideo, scale = 1.25f)
        assertFullAndWellFormed(g, 867, 396)
        val video = FloatRect(136f, 0f, 730f, 396f)
        for (rect in g.allRects()) assertFalse(rect.intersects(video))
        assertTrue(g.requireDpad().radius * 2f <= 136f)
    }

    @Test
    fun landscapePillarboxFallsBackToCornerAnchoredWithoutUsableGutters() {
        val noVideo = compute(867, 396, LANDSCAPE_PILLARBOX)
        assertEquals(CORNER_ANCHORED_BOUNDED, noVideo.layout)
        assertFullAndWellFormed(noVideo, 867, 396)

        val narrow = compute(867, 396, LANDSCAPE_PILLARBOX, video = RectPx(40, 0, 827, 396))
        assertEquals(CORNER_ANCHORED_BOUNDED, narrow.layout)
        assertEquals(compute(867, 396, CORNER_ANCHORED_BOUNDED), narrow)
    }

    @Test
    fun tabletopSplitDeckLeavesTheCentreBandClear() {
        val g = compute(704, 414, TABLETOP_SPLIT_DECK)
        assertEquals(TABLETOP_SPLIT_DECK, g.layout)
        assertFullAndWellFormed(g, 704, 414)
        assertDpSpecs(g)
        val centreBand = FloatRect(180f, 0f, 524f, 414f) // 344 dp reserved for the glance HUD
        for (rect in g.allRects()) assertFalse("$rect enters the HUD band", rect.intersects(centreBand))
        assertTrue(g.requireDpad().bounds.right <= 180f)
        assertTrue(g.button(BTN_L).rect.right <= 180f && g.button(BTN_SELECT).rect.right <= 180f)
        for (bit in listOf(BTN_A, BTN_B, BTN_R, BTN_START)) assertTrue(g.button(bit).rect.left >= 524f)
    }

    @Test
    fun cornerAnchoredStaysDpBoundedOnA14InchTablet() {
        val g = compute(1538, 880, CORNER_ANCHORED_BOUNDED)
        assertEquals(CORNER_ANCHORED_BOUNDED, g.layout)
        assertFullAndWellFormed(g, 1538, 880)
        assertDpSpecs(g)
        val dpad = g.requireDpad()
        assertEquals(144f, dpad.radius * 2f, 0.01f)
        assertEquals(60f, g.button(BTN_A).rect.width, 0.01f)
        // Anchored to the outer bottom corners, not spread in proportion to the window.
        assertTrue(dpad.bounds.right <= 180f && g.button(BTN_L).rect.right <= 180f)
        assertTrue(g.button(BTN_B).rect.left >= 1538f - 180f && g.button(BTN_R).rect.left >= 1538f - 180f)
        for (rect in g.allRects()) assertTrue("$rect floats above the bottom corner", rect.top >= 880f - 340f)
    }

    @Test
    fun cornerAnchoredGeometryIsTheSameSizeOnAnyWindow() {
        val tablet = compute(1538, 880, CORNER_ANCHORED_BOUNDED)
        val fold = compute(933, 624, CORNER_ANCHORED_BOUNDED)
        assertEquals(tablet.requireDpad().radius, fold.requireDpad().radius, 0.01f)
        assertEquals(tablet.button(BTN_A).rect.width, fold.button(BTN_A).rect.width, 0.01f)
        assertTrue("A/B stay at the outer right edge", fold.button(BTN_B).rect.left >= 933f - 180f)
        assertFullAndWellFormed(fold, 933, 624)
    }

    @Test
    fun hiddenOrEmptyContainersProduceNoControls() {
        assertEquals(TouchControlsGeometry.EMPTY, compute(867, 396, HIDDEN))
        assertEquals(TouchControlsGeometry.EMPTY, compute(0, 396, PORTRAIT_DECK))
        assertEquals(TouchControlsGeometry.EMPTY, compute(40, 40, PORTRAIT_DECK, insets = InsetsPx(20, 20, 20, 20)))
    }

    // ---- Scale and opacity ----

    @Test
    fun scaleIsClampedAndMultipliesTheDpSpecs() {
        assertEquals(0.80f, TouchControlsLayoutEngine.clampScale(0.1f), 0f)
        assertEquals(1.25f, TouchControlsLayoutEngine.clampScale(5f), 0f)
        assertEquals(1.1f, TouchControlsLayoutEngine.clampScale(1.1f), 0f)
        assertEquals(1.0f, TouchControlsLayoutEngine.clampScale(Float.NaN), 0f)

        assertEquals(compute(1538, 880, CORNER_ANCHORED_BOUNDED, scale = 1.25f), compute(1538, 880, CORNER_ANCHORED_BOUNDED, scale = 9f))
        assertEquals(compute(1538, 880, CORNER_ANCHORED_BOUNDED, scale = 0.80f), compute(1538, 880, CORNER_ANCHORED_BOUNDED, scale = 0f))

        for (scale in listOf(0.80f, 1.25f)) {
            val g = compute(1538, 880, CORNER_ANCHORED_BOUNDED, scale = scale)
            assertFullAndWellFormed(g, 1538, 880)
            assertDpSpecs(g, scale)
            assertEquals(144f * scale, g.requireDpad().radius * 2f, 0.01f)
            assertEquals(60f * scale, g.button(BTN_A).rect.width, 0.01f)
        }
    }

    @Test
    fun everyFixtureStaysWellFormedAcrossTheScaleRange() {
        for (scale in listOf(0.80f, 1.0f, 1.25f)) {
            assertFullAndWellFormed(compute(412, 272, PORTRAIT_DECK, scale = scale), 412, 272)
            assertFullAndWellFormed(compute(360, 236, PORTRAIT_DECK, scale = scale), 360, 236)
            assertFullAndWellFormed(compute(867, 396, LANDSCAPE_PILLARBOX, phoneLandscapeVideo, scale = scale), 867, 396)
            assertFullAndWellFormed(compute(704, 414, TABLETOP_SPLIT_DECK, scale = scale), 704, 414)
            assertFullAndWellFormed(compute(1538, 880, CORNER_ANCHORED_BOUNDED, scale = scale), 1538, 880)
        }
        // The tabletop columns are fixed at 180 dp, so the HUD band survives the largest scale.
        val centreBand = FloatRect(180f, 0f, 524f, 414f)
        for (rect in compute(704, 414, TABLETOP_SPLIT_DECK, scale = 1.25f).allRects()) assertFalse(rect.intersects(centreBand))
    }

    @Test
    fun opacityIsClamped() {
        assertEquals(0.25f, TouchControlsLayoutEngine.clampOpacity(0f), 0f)
        assertEquals(0.90f, TouchControlsLayoutEngine.clampOpacity(1f), 0f)
        assertEquals(0.55f, TouchControlsLayoutEngine.clampOpacity(0.55f), 0f)
        assertEquals(0.55f, TouchControlsLayoutEngine.clampOpacity(Float.NaN), 0f)
    }

    // ---- Utility pills ----

    @Test
    fun utilityOnlyModeEmitsOnlyThePills() {
        val fixtures = listOf(
            Triple(412, 272, PORTRAIT_DECK), Triple(867, 396, LANDSCAPE_PILLARBOX),
            Triple(704, 414, TABLETOP_SPLIT_DECK), Triple(1538, 880, CORNER_ANCHORED_BOUNDED)
        )
        for ((w, h, layout) in fixtures) {
            val video = if (layout == LANDSCAPE_PILLARBOX) phoneLandscapeVideo else null
            val g = compute(w, h, layout, video = video, utilityOnly = true)
            assertNull("$layout", g.dpad)
            assertTrue("$layout", g.buttons.isEmpty())
            assertEquals(TouchUtilityAction.values().toSet(), g.utilities.map { it.action }.toSet())
            assertWellFormed(g, w, h)
        }
        val insets = InsetsPx(left = 48, top = 0, right = 48, bottom = 24)
        val corner = compute(1538, 880, CORNER_ANCHORED_BOUNDED, insets = insets, utilityOnly = true)
        assertWellFormed(corner, 1538, 880, insets)
        for (pill in corner.utilities) {
            assertTrue("pills hug the bottom edge", pill.hitRect.bottom >= 880f - 24f - 8f - 0.01f)
            assertTrue("pills hug a side edge", pill.hitRect.right <= 48f + 180f || pill.hitRect.left >= 1538f - 48f - 180f)
        }
        val pillarbox = compute(867, 396, LANDSCAPE_PILLARBOX, video = phoneLandscapeVideo, utilityOnly = true)
        for (pill in pillarbox.utilities) assertFalse(pill.hitRect.intersects(FloatRect(136f, 0f, 730f, 396f)))
    }

    @Test
    fun rewindPillExistsOnlyWhileRewindIsAvailable() {
        for (layout in listOf(PORTRAIT_DECK, TABLETOP_SPLIT_DECK, CORNER_ANCHORED_BOUNDED)) {
            for (utilityOnly in listOf(false, true)) {
                val without = compute(704, 414, layout, utilityOnly = utilityOnly, rewind = false)
                assertNull(without.utility(TouchUtilityAction.REWIND))
                assertEquals(3, without.utilities.size)
                assertWellFormed(without, 704, 414)
                val withRewind = compute(704, 414, layout, utilityOnly = utilityOnly, rewind = true)
                assertEquals(4, withRewind.utilities.size)
                withRewind.requireUtility(TouchUtilityAction.REWIND)
            }
        }
        assertEquals(
            listOf(TouchUtilityAction.COMPANION, TouchUtilityAction.FAST_FORWARD, TouchUtilityAction.PAUSE_SAVE),
            TouchControlsLayoutEngine.utilityActions(rewindAvailable = false)
        )
    }

    // ---- TouchPointerTracker ----

    private val tabletop = compute(704, 414, TABLETOP_SPLIT_DECK)
    private fun FloatRect.center() = Pair(centerX, centerY)

    @Test
    fun emptySpaceDownIsNotClaimed() {
        val tracker = TouchPointerTracker(tabletop)
        val down = tracker.onDown(0, 352f, 200f)
        assertFalse(down.claimSequence)
        assertEquals(0, down.mask)
        assertFalse(tracker.isSequenceClaimed)

        // The view returned false, so nothing later in that gesture may press a button.
        val (ax, ay) = tabletop.button(BTN_A).rect.center()
        val late = tracker.onPointerDown(1, ax, ay)
        assertFalse(late.claimSequence)
        assertEquals(0, late.mask)
        assertEquals(0, tracker.onMove(0, ax, ay).mask)
        assertFalse(tracker.onUp(0, ax, ay).claimSequence)
    }

    @Test
    fun dpadSlopRadiusClaimsTheTouch() {
        val dpad = tabletop.requireDpad()
        val tracker = TouchPointerTracker(tabletop)
        val inSlop = tracker.onDown(0, dpad.centerX + dpad.radius * 1.2f, dpad.centerY)
        assertTrue(inSlop.claimSequence)
        assertEquals(BTN_RIGHT, inSlop.mask)
        tracker.reset()

        val beyond = tracker.onDown(0, dpad.centerX + dpad.radius * 1.3f, dpad.centerY)
        assertFalse(beyond.claimSequence)
        assertEquals(0, beyond.mask)

        // Inside the dead zone the touch is still owned, it just presses nothing yet.
        val centre = tracker.onDown(0, dpad.centerX, dpad.centerY)
        assertTrue(centre.claimSequence)
        assertEquals(0, centre.mask)
    }

    @Test
    fun dpadSlidesWhileAnotherHandHoldsAChord() {
        val dpad = tabletop.requireDpad()
        val r = dpad.radius
        val (ax, ay) = tabletop.button(BTN_A).rect.center()
        val (rx, ry) = tabletop.button(BTN_R).rect.center()
        val tracker = TouchPointerTracker(tabletop)

        assertEquals(BTN_RIGHT, tracker.onDown(0, dpad.centerX + r * 0.6f, dpad.centerY).mask)
        assertEquals(BTN_RIGHT or BTN_A, tracker.onPointerDown(1, ax, ay).mask)
        val chord = tracker.onPointerDown(2, rx, ry)
        assertTrue(chord.claimSequence)
        assertEquals(BTN_RIGHT or BTN_A or BTN_R, chord.mask)

        assertEquals(BTN_UP or BTN_A or BTN_R, tracker.onMove(0, dpad.centerX, dpad.centerY - r * 0.6f).mask)
        assertEquals(
            BTN_UP or BTN_LEFT or BTN_A or BTN_R,
            tracker.onMove(0, dpad.centerX - r * 0.5f, dpad.centerY - r * 0.5f).mask
        )
        // A thumb that drifts past the slop ring keeps steering.
        assertEquals(BTN_LEFT or BTN_A or BTN_R, tracker.onMove(0, dpad.centerX - r * 3f, dpad.centerY).mask)
        // Jitter on the chord fingers changes nothing.
        assertEquals(BTN_LEFT or BTN_A or BTN_R, tracker.onMove(1, ax + 2f, ay - 2f).mask)

        assertEquals(BTN_A or BTN_R, tracker.onPointerUp(0, dpad.centerX - r * 3f, dpad.centerY).mask)
        assertEquals(BTN_A, tracker.onPointerUp(2, rx, ry).mask)
        val up = tracker.onUp(1, ax, ay)
        assertTrue(up.claimSequence)
        assertEquals(0, up.mask)
        assertNull(up.utilityAction)
        assertFalse(tracker.isSequenceClaimed)
    }

    @Test
    fun buttonPointerRollsBetweenButtonsButNeverOntoTheDpad() {
        val dpad = tabletop.requireDpad()
        val (ax, ay) = tabletop.button(BTN_A).rect.center()
        val (bx, by) = tabletop.button(BTN_B).rect.center()
        val tracker = TouchPointerTracker(tabletop)
        assertEquals(BTN_A, tracker.onDown(0, ax, ay).mask)
        assertEquals(BTN_B, tracker.onMove(0, bx, by).mask)
        assertEquals(0, tracker.onMove(0, 352f, 200f).mask)
        assertEquals(0, tracker.onMove(0, dpad.centerX + dpad.radius * 0.6f, dpad.centerY).mask)
        assertTrue(tracker.isSequenceClaimed)
    }

    @Test
    fun utilityPillFiresOnReleaseInsideItsRect() {
        val pill = tabletop.requireUtility(TouchUtilityAction.COMPANION)
        val (px, py) = pill.hitRect.center()
        val tracker = TouchPointerTracker(tabletop)

        val down = tracker.onDown(0, px, py)
        assertTrue(down.claimSequence)
        assertEquals(0, down.mask)
        assertNull(down.utilityAction)
        assertEquals(setOf(TouchUtilityAction.COMPANION), tracker.pressedUtilities)
        assertNull(tracker.onMove(0, px + 3f, py + 3f).utilityAction)

        val up = tracker.onUp(0, px + 3f, py + 3f)
        assertEquals(TouchUtilityAction.COMPANION, up.utilityAction)
        assertEquals(0, up.mask)
        assertTrue(tracker.pressedUtilities.isEmpty())
    }

    @Test
    fun utilityPillIsCancelledByDraggingOffOrByCancel() {
        val pill = tabletop.requireUtility(TouchUtilityAction.PAUSE_SAVE)
        val (px, py) = pill.hitRect.center()
        val tracker = TouchPointerTracker(tabletop)

        tracker.onDown(0, px, py)
        tracker.onMove(0, 352f, 200f)
        assertTrue(tracker.pressedUtilities.isEmpty())
        assertNull("released outside", tracker.onUp(0, 352f, 200f).utilityAction)

        tracker.onDown(0, px, py)
        tracker.onMove(0, 352f, 200f)
        tracker.onMove(0, px, py)
        assertNull("dragged off and back", tracker.onUp(0, px, py).utilityAction)

        tracker.onDown(0, px, py)
        assertNull("released off the pill", tracker.onUp(0, 352f, 200f).utilityAction)

        tracker.onDown(0, px, py)
        val cancel = tracker.onCancel()
        assertNull(cancel.utilityAction)
        assertEquals(0, cancel.mask)
        assertTrue(tracker.pressedUtilities.isEmpty())
        assertFalse(tracker.isSequenceClaimed)
    }

    @Test
    fun utilityTapDoesNotDisturbHeldGameplayButtons() {
        val dpad = tabletop.requireDpad()
        val (fx, fy) = tabletop.requireUtility(TouchUtilityAction.FAST_FORWARD).hitRect.center()
        val tracker = TouchPointerTracker(tabletop)
        tracker.onDown(0, dpad.centerX - dpad.radius * 0.6f, dpad.centerY)
        assertEquals(BTN_LEFT, tracker.onPointerDown(1, fx, fy).mask)
        val tap = tracker.onPointerUp(1, fx, fy)
        assertEquals(TouchUtilityAction.FAST_FORWARD, tap.utilityAction)
        assertEquals(BTN_LEFT, tap.mask)
        assertTrue(tap.claimSequence)
    }

    @Test
    fun resetClearsEveryPointerAndZeroesTheMask() {
        val dpad = tabletop.requireDpad()
        val (ax, ay) = tabletop.button(BTN_A).rect.center()
        val tracker = TouchPointerTracker(tabletop)
        tracker.onDown(0, dpad.centerX, dpad.centerY + dpad.radius * 0.6f)
        assertTrue(tracker.onPointerDown(1, ax, ay).mask != 0)

        val reset = tracker.reset()
        assertEquals(0, reset.mask)
        assertFalse(reset.claimSequence)
        assertEquals(0, tracker.mask)
        assertFalse(tracker.isSequenceClaimed)
        // Fingers still on the glass after a reset press nothing until a fresh DOWN.
        assertEquals(0, tracker.onMove(0, dpad.centerX + dpad.radius * 0.6f, dpad.centerY).mask)
        assertEquals(0, tracker.onMove(1, ax, ay).mask)
        assertEquals(0, tracker.onPointerUp(1, ax, ay).mask)
    }

    @Test
    fun utilityOnlyGeometryPassesGameplayTouchesThrough() {
        val dpad = tabletop.requireDpad()
        val utilityOnly = compute(704, 414, TABLETOP_SPLIT_DECK, utilityOnly = true)
        val tracker = TouchPointerTracker(utilityOnly)
        assertFalse(tracker.onDown(0, dpad.centerX, dpad.centerY).claimSequence)
        val (px, py) = utilityOnly.requireUtility(TouchUtilityAction.REWIND).hitRect.center()
        assertTrue(tracker.onDown(0, px, py).claimSequence)
        assertEquals(TouchUtilityAction.REWIND, tracker.onUp(0, px, py).utilityAction)
    }

    // ---- Gamepad capability ----

    private fun capable(
        sources: Int,
        a: Boolean = true,
        b: Boolean = true,
        start: Boolean = true,
        virtual: Boolean = false
    ) = TouchControlsLayoutEngine.isCapablePhysicalGamepad(virtual, sources, a, b, start)

    @Test
    fun capabilityAcceptsRealGamepads() {
        assertEquals(SOURCE_GAMEPAD, TouchControlsLayoutEngine.SOURCE_GAMEPAD)
        assertTrue("standard pad", capable(SOURCE_GAMEPAD or SOURCE_JOYSTICK or SOURCE_KEYBOARD))
        assertTrue("D-pad-only retro pad: A+B, no START, no stick", capable(SOURCE_GAMEPAD or SOURCE_DPAD, start = false))
        assertTrue("two of three keys is enough", capable(SOURCE_GAMEPAD, a = false))
    }

    @Test
    fun capabilityRejectsEverythingElse() {
        assertFalse("virtual device", capable(SOURCE_GAMEPAD or SOURCE_JOYSTICK, virtual = true))
        assertFalse("mouse", capable(SOURCE_MOUSE))
        assertFalse("stylus", capable(SOURCE_STYLUS))
        assertFalse("accelerometer", capable(SOURCE_SENSOR))
        assertFalse("keyboard shares only the button class bit", capable(SOURCE_KEYBOARD))
        assertFalse("keyboard with arrow keys", capable(SOURCE_KEYBOARD or SOURCE_DPAD))
        assertFalse("joystick axes without the gamepad source", capable(SOURCE_JOYSTICK))
        assertFalse("gamepad source with a single key", capable(SOURCE_GAMEPAD, b = false, start = false))
        assertFalse("gamepad source with no keys", capable(SOURCE_GAMEPAD, a = false, b = false, start = false))
    }

    // android.view.InputDevice source constants, repeated here to keep the test Android-free.
    private companion object {
        const val SOURCE_KEYBOARD = 0x00000101
        const val SOURCE_DPAD = 0x00000201
        const val SOURCE_GAMEPAD = 0x00000401
        const val SOURCE_MOUSE = 0x00002002
        const val SOURCE_STYLUS = 0x00004002
        const val SOURCE_JOYSTICK = 0x01000010
        const val SOURCE_SENSOR = 0x04000000
    }
}
