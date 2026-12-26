package com.dualdex.emulator

import com.dualdex.adaptive.AdaptiveLayoutInput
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
import com.dualdex.adaptive.TouchControlsPreference
import com.dualdex.adaptive.TouchControlsState
import com.dualdex.adaptive.UserLayoutOverride
import com.dualdex.adaptive.WindowGeometrySnapshot
import com.dualdex.adaptive.videoInControls
import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_B
import com.dualdex.emulator.InputManager.Companion.BTN_L
import com.dualdex.emulator.InputManager.Companion.BTN_LEFT
import com.dualdex.emulator.InputManager.Companion.BTN_R
import com.dualdex.emulator.InputManager.Companion.BTN_SELECT
import com.dualdex.emulator.InputManager.Companion.BTN_START
import com.dualdex.emulator.TouchLayoutPreset.COMPACT
import com.dualdex.emulator.TouchLayoutPreset.LEFT_HANDED
import com.dualdex.emulator.TouchLayoutPreset.ONE_HANDED_LEFT
import com.dualdex.emulator.TouchLayoutPreset.ONE_HANDED_RIGHT
import com.dualdex.emulator.TouchLayoutPreset.STANDARD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min
import kotlin.math.roundToInt

/** Every preset, scale and fine offset on real device windows. Density 1 unless stated, so px == dp. */
class TouchErgonomicsLayoutTest {
    private val gameplayBits = listOf(BTN_A, BTN_B, BTN_L, BTN_R, BTN_START, BTN_SELECT).sorted()
    private val scales = listOf(0.80f, 1.0f, 1.25f)
    private val gesture = InsetsPx(left = 24, top = 24, right = 24, bottom = 32)

    private class Window(val name: String, val w: Int, val h: Int, val insets: List<InsetsPx>)

    private val windows = listOf(
        Window("phone portrait", 360, 800, listOf(InsetsPx.ZERO, gesture, InsetsPx(0, 40, 0, 24))),
        Window("phone portrait", 412, 915, listOf(InsetsPx.ZERO, gesture, InsetsPx(0, 48, 0, 24))),
        Window("phone landscape", 800, 360, listOf(InsetsPx.ZERO, InsetsPx(48, 0, 0, 0), InsetsPx(0, 0, 48, 20))),
        Window("phone landscape", 915, 412, listOf(InsetsPx.ZERO, InsetsPx(32, 0, 0, 0), InsetsPx(24, 0, 56, 24))),
        Window("small phone", 320, 568, listOf(InsetsPx.ZERO, InsetsPx(0, 24, 0, 24))),
        Window("foldable", 840, 900, listOf(InsetsPx.ZERO, gesture, InsetsPx(0, 40, 36, 0))),
        Window("foldable", 1100, 840, listOf(InsetsPx.ZERO, gesture, InsetsPx(40, 0, 0, 24)))
    )

    /** The requests the running app makes for [window], including a clamshell tabletop where one fits. */
    private fun policyRequests(window: Window, insets: InsetsPx) =
        listOf(UserLayoutOverride.AUTO, UserLayoutOverride.CLAMSHELL_TABLETOP).map { override ->
            val geometry = WindowGeometrySnapshot(RectPx(0, 0, window.w, window.h), 1f, touchSafeInsets = insets)
            val resolved = DisplayLayoutPolicy.resolve(
                AdaptiveLayoutInput(
                    geometry = geometry,
                    touch = TouchControlsState(TouchControlsPreference.ALWAYS),
                    layoutOverride = override
                )
            )
            val controls = requireNotNull(resolved.touchControlsRect)
            val safe = geometry.touchSafeRect.clippedTo(controls)
            TouchControlsLayoutRequest(
                controls.width, controls.height, 1f, resolved.touchControlsLayout, resolved.videoInControls(),
                InsetsPx(safe.left - controls.left, safe.top - controls.top,
                    controls.right - safe.right, controls.bottom - safe.bottom)
            )
        }

    /** Every engine layout in the whole window, whether or not the policy would pick it there. */
    private fun directRequests(window: Window, insets: InsetsPx): List<TouchControlsLayoutRequest> {
        val videoW = window.h * 3 / 2
        val pillar = RectPx((window.w - videoW) / 2, 0, (window.w + videoW) / 2, window.h)
        return listOf(PORTRAIT_DECK, TABLETOP_SPLIT_DECK, CORNER_ANCHORED_BOUNDED, LANDSCAPE_PILLARBOX).map {
            TouchControlsLayoutRequest(
                window.w, window.h, 1f, it, pillar.takeIf { _ -> it == LANDSCAPE_PILLARBOX }, insets
            )
        }
    }

    private val offsets = listOf(-24f, 24f).let { ends ->
        ends.flatMap { a -> ends.flatMap { b -> ends.flatMap { c -> ends.map { d -> listOf(a, b, c, d) } } } }
    } + listOf(listOf(0f, 0f, 0f, 0f))

    private fun config(preset: TouchLayoutPreset, o: List<Float> = listOf(0f, 0f, 0f, 0f)) = TouchErgonomicsConfig(
        preset = preset, dpadOffsetXDp = o[0], dpadOffsetYDp = o[1], faceOffsetXDp = o[2], faceOffsetYDp = o[3]
    )

    private fun compute(r: TouchControlsLayoutRequest, c: TouchErgonomicsConfig, scale: Float = 1f, rewind: Boolean = true) =
        TouchControlsLayoutEngine.compute(r.copy(scale = scale, rewindAvailable = rewind, ergonomics = c))

    private fun TouchControlsGeometry.button(bit: Int) = buttons.single { it.bit == bit }
    private fun TouchControlsGeometry.pad() = requireNotNull(dpad)

    private fun safeRect(r: TouchControlsLayoutRequest) = r.touchSafeInsets.inset(RectPx(0, 0, r.widthPx, r.heightPx))
        .let { FloatRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }

    private fun assertSound(where: String, r: TouchControlsLayoutRequest, g: TouchControlsGeometry) {
        val safe = safeRect(r)
        assertEquals(where, gameplayBits, g.buttons.map { it.bit }.sorted())
        assertEquals(where, if (r.rewindAvailable) 4 else 3, g.utilities.size)
        val visuals = listOf(g.pad().bounds) + g.buttons.map { it.rect } + g.utilities.map { it.rect }
        val hits = g.hitRects()
        for (rect in visuals + hits) {
            assertTrue("$where: $rect", listOf(rect.left, rect.top, rect.right, rect.bottom).all { it.isFinite() })
            assertTrue("$where: $rect outside $safe", safe.contains(rect))
        }
        for (b in g.buttons) assertTrue("$where: ${b.label}", b.hitRect.contains(b.rect))
        for (hit in hits) {
            assertTrue("$where: $hit is under 48 dp", hit.width >= 47.99f || isTightShoulder(r, g, hit))
            assertTrue("$where: $hit is under 48 dp", hit.height >= 47.99f)
        }
        for (i in hits.indices) for (j in i + 1 until hits.size) {
            assertFalse("$where: ${hits[i]} overlaps ${hits[j]}", hits[i].intersects(hits[j]))
        }
        assertClear(where, r, g)
    }

    /** Nothing touchable, and no D-pad outline, over the glance HUD, the video or the safe edge. */
    private fun assertClear(where: String, r: TouchControlsLayoutRequest, g: TouchControlsGeometry) {
        val density = r.density.takeIf { it.isFinite() } ?: 1f
        val rects = g.hitRects() + listOfNotNull(g.dpad?.bounds?.outset(0.75f * density))
        for (rect in rects) assertTrue("$where: $rect outside", safeRect(r).contains(rect))
        if (g.layout == TABLETOP_SPLIT_DECK) {
            val hud = hudOf(r)
            for (rect in rects) assertFalse("$where: $rect covers the HUD $hud", rect.intersects(hud))
        }
        if (g.layout != CORNER_ANCHORED_BOUNDED) r.videoViewport?.toFloats()?.let { video ->
            for (rect in rects + g.utilities.map { it.rect.outset(PULSE_REACH_DP * density) }) {
                assertFalse("$where: $rect covers the video", rect.intersects(video))
            }
        }
    }

    private fun RectPx.toFloats() = FloatRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

    /** The policy's HUD band, spelled out here so that a change to the shared helper is noticed. */
    private fun hudOf(r: TouchControlsLayoutRequest): FloatRect {
        val density = r.density.takeIf { it.isFinite() } ?: 1f
        val safe = safeRect(r)
        val column = min((180 * density).roundToInt(), (safe.width * 0.3f).roundToInt())
        return safe.copy(left = safe.left + column, right = safe.right - column)
    }

    /** Six 48 dp targets and their gaps need a 302 dp row; below that L and R give way. */
    private fun isTightShoulder(r: TouchControlsLayoutRequest, g: TouchControlsGeometry, hit: FloatRect) =
        g.layout == PORTRAIT_DECK && safeRect(r).width < 302f &&
            (hit == g.button(BTN_L).hitRect || hit == g.button(BTN_R).hitRect)

    private fun forEachRequest(body: (String, TouchControlsLayoutRequest) -> Unit) {
        for (window in windows) for (insets in window.insets) {
            for (r in policyRequests(window, insets) + directRequests(window, insets)) {
                body("${window.name} ${window.w}x${window.h} ${r.layout} in ${r.widthPx}x${r.heightPx} $insets", r)
            }
        }
    }

    // ---- The matrix ----

    @Test
    fun everyPresetScaleAndOffsetIsSoundOnEveryWindow() {
        var checked = 0
        forEachRequest { name, base ->
            for (rewind in listOf(true, false)) for (scale in scales) {
                for (preset in TouchLayoutPreset.entries) for (o in offsets) {
                    val r = base.copy(rewindAvailable = rewind)
                    val g = compute(r, config(preset, o), scale, rewind)
                    val where = "$name $preset scale=$scale offsets=$o rewind=$rewind"
                    assertSound(where, r, g)
                    if (preset == LEFT_HANDED) {
                        assertEquals(where, LEFT_HANDED, g.effectivePreset)
                        val centre = safeRect(r).centerX
                        assertTrue("$where: D-pad right of centre", g.pad().bounds.left > centre)
                        assertTrue("$where: A/B left of centre", listOf(BTN_A, BTN_B).all { g.button(it).rect.right < centre })
                    }
                    checked++
                }
            }
        }
        // 20 window/inset pairs x 6 layouts x 2 x 3 scales x 5 presets x 17 offsets.
        assertEquals(20 * 6 * 2 * 3 * 5 * 17, checked)
    }

    @Test
    fun matrixExercisesEveryLayoutAndEveryPresetWithoutFallback() {
        val seen = HashSet<Pair<TouchControlsLayout, TouchLayoutPreset>>()
        forEachRequest { _, r ->
            for (preset in TouchLayoutPreset.entries) compute(r, config(preset)).let { seen += it.layout to it.effectivePreset }
        }
        for (layout in listOf(PORTRAIT_DECK, TABLETOP_SPLIT_DECK, CORNER_ANCHORED_BOUNDED, LANDSCAPE_PILLARBOX)) {
            for (preset in TouchLayoutPreset.entries) assertTrue("$layout $preset never used", (layout to preset) in seen)
        }
    }

    // ---- Presets ----

    private val deck = TouchControlsLayoutRequest(412, 272, 1f, PORTRAIT_DECK, RectPx(0, -571, 412, -296))
    private val pillarbox = TouchControlsLayoutRequest(867, 396, 1f, LANDSCAPE_PILLARBOX, RectPx(136, 0, 730, 396))
    private val tabletop = TouchControlsLayoutRequest(704, 414, 1f, TABLETOP_SPLIT_DECK, RectPx(23, -438, 680, 0))

    @Test
    fun defaultRequestIsTheStandardLayout() {
        for (r in listOf(deck, pillarbox, tabletop)) {
            val g = TouchControlsLayoutEngine.compute(r)
            assertEquals(STANDARD, g.effectivePreset)
            assertEquals(g, TouchControlsLayoutEngine.compute(r.copy(ergonomics = config(STANDARD))))
        }
        // Frozen from the engine before presets existed.
        val g = TouchControlsLayoutEngine.compute(deck)
        assertEquals(TouchDpadSpec(80f, 164f, 68f), g.pad())
        assertEquals(343.2f, g.button(BTN_A).rect.left, 0.01f)
        assertEquals(121.4f, g.button(BTN_A).rect.top, 0.01f)
    }

    @Test
    fun compactIsTighterLowerAndFurtherIn() {
        for (r in listOf(deck, pillarbox)) {
            val standard = compute(r, config(STANDARD))
            val compact = compute(r, config(COMPACT))
            assertEquals(COMPACT, compact.effectivePreset)
            assertEquals(0.88f, compact.pad().radius / standard.pad().radius, 0.001f)
            assertEquals(0.88f, compact.button(BTN_A).rect.width / standard.button(BTN_A).rect.width, 0.001f)
            assertTrue("D-pad moves in", compact.pad().bounds.left > standard.pad().bounds.left)
            assertTrue("A moves in", compact.button(BTN_A).rect.right < standard.button(BTN_A).rect.right)
            assertTrue("D-pad moves down", compact.pad().centerY > standard.pad().centerY)
        }
    }

    @Test
    fun leftHandedIsAnExactReflectionWithAsymmetricInsets() {
        val insets = InsetsPx(left = 40, top = 0, right = 8, bottom = 20)
        val r = TouchControlsLayoutRequest(915, 412, 1f, CORNER_ANCHORED_BOUNDED, null, insets)
        val left = compute(r, config(LEFT_HANDED))
        val right = compute(r.copy(touchSafeInsets = insets.copy(left = 8, right = 40)), config(STANDARD))
        assertEquals(915f - right.pad().centerX, left.pad().centerX, 0.001f)
        for (b in right.buttons) assertEquals(b.label, b.hitRect.mirrored(915f), left.button(b.bit).hitRect)
        val a = left.button(BTN_A).rect
        val b = left.button(BTN_B).rect
        assertTrue("B sits down-right of A", b.centerX > a.centerX && b.centerY > a.centerY)
        assertTrue("L is above the D-pad", left.button(BTN_L).rect.centerX > left.button(BTN_R).rect.centerX)
        assertTrue(left.button(BTN_SELECT).rect.centerX > left.button(BTN_START).rect.centerX)
    }

    @Test
    fun mirroredShouldersCanKeepTheirSides() {
        for (preset in listOf(LEFT_HANDED, ONE_HANDED_LEFT)) for (r in listOf(deck, tabletop)) {
            val swapped = compute(r, config(preset))
            val kept = compute(r, config(preset).copy(swapShouldersWithMirror = false))
            assertEquals(preset, kept.effectivePreset)
            assertTrue(kept.button(BTN_L).rect.centerX < kept.button(BTN_R).rect.centerX)
            assertEquals(swapped.button(BTN_L).hitRect, kept.button(BTN_R).hitRect)
            assertEquals(swapped.pad(), kept.pad())
        }
        // Only a mirror swaps anything.
        assertEquals(compute(deck, config(STANDARD)), compute(deck, config(STANDARD).copy(swapShouldersWithMirror = false)))
    }

    @Test
    fun utilityPillsReadInTheSameOrderWhenMirrored() {
        val left = compute(deck, config(LEFT_HANDED)).utilities
        assertEquals(TouchUtilityAction.values().toList(), left.map { it.action })
        assertEquals(left, left.sortedBy { it.hitRect.left })
    }

    @Test
    fun oneHandedPutsEveryGameplayControlUnderOneThumb() {
        for (r in listOf(deck, pillarbox, tabletop, tabletop.copy(layout = CORNER_ANCHORED_BOUNDED))) {
            val right = compute(r, config(ONE_HANDED_RIGHT))
            val left = compute(r, config(ONE_HANDED_LEFT))
            assertEquals("${r.layout}", ONE_HANDED_RIGHT, right.effectivePreset)
            assertEquals("${r.layout}", ONE_HANDED_LEFT, left.effectivePreset)
            val w = r.widthPx.toFloat()
            for (rect in listOf(right.pad().bounds) + right.buttons.map { it.hitRect }) {
                assertTrue("${r.layout}: $rect", rect.left >= w - 250f)
            }
            for (rect in listOf(left.pad().bounds) + left.buttons.map { it.hitRect }) {
                assertTrue("${r.layout}: $rect", rect.right <= 250f)
            }
        }
    }

    @Test
    fun oneHandedFallsBackToCompactThenStandard() {
        for (preset in listOf(ONE_HANDED_RIGHT, ONE_HANDED_LEFT)) {
            // A 300 dp tall gutter cannot stack the D-pad above A/B.
            val shallow = TouchControlsLayoutRequest(760, 300, 1f, LANDSCAPE_PILLARBOX, RectPx(155, 0, 605, 300))
            val compact = compute(shallow, config(preset))
            assertEquals(COMPACT, compact.effectivePreset)
            assertEquals(compute(shallow, config(COMPACT)), compact)

            // Nothing fits in 100 x 100 dp: the result is still deterministic and finite.
            val tiny = TouchControlsLayoutRequest(100, 100, 1f, CORNER_ANCHORED_BOUNDED)
            val standard = compute(tiny, config(preset))
            assertEquals(STANDARD, standard.effectivePreset)
            assertEquals(compute(tiny, config(STANDARD)), standard)
            assertTrue(standard.hitRects().all { it.left.isFinite() && it.bottom.isFinite() })
        }
    }

    @Test
    fun utilityOnlyIgnoresThePreset() {
        for (preset in TouchLayoutPreset.entries) {
            val r = pillarbox.copy(utilityOnly = true)
            assertEquals(compute(r, config(STANDARD)), compute(r, config(preset, listOf(24f, 24f, 24f, 24f))))
        }
    }

    /** The deck under a 3:2 picture on an unfolded 840 x 900 dp foldable, with and without gesture insets. */
    @Test
    fun shortFoldableDeckKeepsAUsablePad() {
        val r = TouchControlsLayoutRequest(792, 208, 1f, CORNER_ANCHORED_BOUNDED)
        for (preset in TouchLayoutPreset.entries) {
            val g = compute(r, config(preset))
            assertSound("$preset", r.copy(rewindAvailable = true), g)
            assertTrue("$preset ${g.pad().radius * 2f}", g.pad().radius * 2f >= 70f)
        }
        val tall = r.copy(heightPx = 240)
        assertEquals("standard is unchanged where it already fitted", 57.6f, compute(tall, config(STANDARD)).pad().radius * 2f, 0.01f)
        assertTrue(compute(tall, config(COMPACT)).pad().radius * 2f > 90f)
        assertEquals(ONE_HANDED_RIGHT, compute(tall, config(ONE_HANDED_RIGHT)).effectivePreset)
    }

    // ---- Fine offsets ----

    @Test
    fun offsetsMoveTheirOwnClusterInScreenSpace() {
        val r = TouchControlsLayoutRequest(1100, 840, 1f, CORNER_ANCHORED_BOUNDED)
        for (preset in listOf(STANDARD, LEFT_HANDED)) {
            val base = compute(r, config(preset))
            val moved = compute(r, config(preset, listOf(6f, -4f, -5f, 3f)))
            assertEquals(6f, moved.pad().centerX - base.pad().centerX, 0.01f)
            assertEquals(-4f, moved.pad().centerY - base.pad().centerY, 0.01f)
            for (bit in listOf(BTN_A, BTN_B)) {
                assertEquals(-5f, moved.button(bit).rect.left - base.button(bit).rect.left, 0.01f)
                assertEquals(3f, moved.button(bit).rect.top - base.button(bit).rect.top, 0.01f)
            }
            for (bit in listOf(BTN_L, BTN_R, BTN_START, BTN_SELECT)) assertEquals(base.button(bit), moved.button(bit))
        }
    }

    @Test
    fun blockedOffsetsStopAtTheObstacleAndGrowSmoothly() {
        val video = pillarbox.videoViewport!!
        var last = compute(pillarbox, config(STANDARD)).pad().centerX
        for (step in 1..24) {
            val g = compute(pillarbox, config(STANDARD, listOf(step.toFloat(), 0f, 0f, 0f)))
            assertTrue(g.pad().centerX >= last && g.pad().centerX - last <= 1.001f)
            last = g.pad().centerX
        }
        val right = compute(pillarbox, config(STANDARD, listOf(24f, 0f, -24f, 0f)))
        // The outline is painted 0.75 dp past the pad, so the pad stops that far short, plus a margin.
        val gap = video.left - right.pad().bounds.right
        assertTrue("rests just clear of the video: $gap", gap in 0.75f..1.5f)
        val face = listOf(BTN_A, BTN_B).minOf { right.button(it).rect.left }
        assertTrue("A/B outlines stay clear too", face - 1f >= video.right)
        val up = compute(pillarbox, config(STANDARD, listOf(0f, -24f, 0f, 0f)))
        assertTrue(up.pad().centerY < compute(pillarbox, config(STANDARD)).pad().centerY)
        assertTrue(up.pad().bounds.top >= up.button(BTN_L).hitRect.bottom)
    }

    @Test
    fun tabletopOffsetsStayOutOfTheHudBand() {
        for (preset in TouchLayoutPreset.entries) for (o in offsets) {
            for (rect in compute(tabletop, config(preset, o)).hitRects()) {
                assertFalse("$preset $o: $rect", rect.intersects(FloatRect(180f, 0f, 524f, 414f)))
            }
        }
    }

    // ---- Tabletop decks and the glance HUD ----

    private fun tabletopRequest(
        w: Int, h: Int, density: Float = 1f, touchInsets: InsetsPx = InsetsPx.ZERO, fold: FoldSnapshot? = null
    ): Pair<TouchControlsLayoutRequest, FloatRect> {
        fun px(dp: Int) = (dp * density).roundToInt()
        val insets = InsetsPx(px(touchInsets.left), px(touchInsets.top), px(touchInsets.right), px(touchInsets.bottom))
        val geometry = WindowGeometrySnapshot(RectPx(0, 0, px(w), px(h)), density, touchSafeInsets = insets, fold = fold)
        val resolved = DisplayLayoutPolicy.resolve(
            AdaptiveLayoutInput(
                geometry, touch = TouchControlsState(TouchControlsPreference.ALWAYS),
                layoutOverride = if (fold == null) UserLayoutOverride.CLAMSHELL_TABLETOP else UserLayoutOverride.AUTO
            )
        )
        assertEquals(TABLETOP_SPLIT_DECK, resolved.touchControlsLayout)
        val deck = resolved.touchControlsRect!!
        val hud = resolved.glanceHudRect!!
        return TouchControlsLayoutRequest(
            deck.width, deck.height, density, TABLETOP_SPLIT_DECK, resolved.videoInControls()
        ) to RectPx(hud.left - deck.left, hud.top - deck.top, hud.right - deck.left, hud.bottom - deck.top).toFloats()
    }

    @Test
    fun tabletopControlsNeverOverlapTheHudThePolicyPlaces() {
        val bounds = mapOf(320 to (96f to 224f), 360 to (108f to 252f), 412 to (124f to 288f), 704 to (180f to 524f))
        for ((w, h) in listOf(320 to 568, 360 to 800, 412 to 915, 704 to 852)) for (density in listOf(1f, 2f, 2.625f, 3f)) {
            val (r, hud) = tabletopRequest(w, h, density)
            assertEquals(hudOf(r), hud)
            if (density == 1f) assertEquals(bounds.getValue(w), hud.left to hud.right)
            for (preset in TouchLayoutPreset.entries) for (scale in scales) for (rewind in listOf(true, false)) {
                for (o in offsets) {
                    val g = compute(r, config(preset, o), scale, rewind)
                    val where = "$w x $h @$density $preset scale=$scale rewind=$rewind $o"
                    for (hit in g.hitRects()) assertFalse("$where: $hit covers $hud", hit.intersects(hud))
                    if (density == 1f) assertSound(where, r.copy(rewindAvailable = rewind), g)
                }
                for (hit in compute(r.copy(utilityOnly = true), config(preset), scale, rewind).hitRects()) {
                    assertFalse("$w x $h utilities: $hit", hit.intersects(hud))
                }
            }
        }
    }

    @Test
    fun oneHandedPadNudgedTowardTheHudStopsBesideIt() {
        val (r, hud) = tabletopRequest(360, 800)
        val g = compute(r, config(ONE_HANDED_RIGHT, listOf(-24f, 0f, 0f, 0f)))
        assertEquals(ONE_HANDED_RIGHT, g.effectivePreset)
        assertTrue("${g.pad().bounds.left}", g.pad().bounds.left - 0.75f >= hud.right)
        assertTrue("the pad still moves", g.pad().centerX < compute(r, config(ONE_HANDED_RIGHT)).pad().centerX)
        assertSound("one-handed", r.copy(rewindAvailable = true), g)
    }

    @Test
    fun touchesStartingInsideTheHudNeverClaimThePad() {
        val (r, hud) = tabletopRequest(360, 800)
        val g = compute(r, config(ONE_HANDED_RIGHT, listOf(-24f, 0f, 0f, 0f)))
        val pad = g.pad()
        assertEquals(hud, g.hudExclusionRect)
        val (x, y) = 251f to 208f
        assertTrue(hud.contains(x, y))
        assertTrue("in the slop ring", pad.centerX - x in pad.radius..pad.radius * TouchControlsLayoutEngine.DPAD_SLOP)

        val tracker = TouchPointerTracker(g)
        assertEquals(TouchPointerResult(claimSequence = false, mask = 0), tracker.onDown(0, x, y))
        assertEquals("the ring still works beside the HUD", BTN_LEFT, tracker.onDown(0, hud.right + 0.5f, y).mask)
        tracker.onUp(0, hud.right + 0.5f, y)

        // A second finger is refused too, even while another control holds the sequence.
        val a = g.button(BTN_A).rect
        tracker.onDown(0, a.centerX, a.centerY)
        assertEquals(TouchPointerResult(claimSequence = true, mask = BTN_A), tracker.onPointerDown(1, x, y))
        tracker.onUp(0, a.centerX, a.centerY)

        // A finger that went down on the pad keeps steering over the HUD.
        assertEquals(TouchPointerResult(claimSequence = true, mask = 0), tracker.onDown(0, pad.centerX, pad.centerY))
        assertEquals(TouchPointerResult(claimSequence = true, mask = BTN_LEFT), tracker.onMove(0, x, y))
    }

    // ---- Pillarbox gutters ----

    @Test
    fun utilityOutlinesAndPulseStayOffThePillarboxVideo() {
        val video = RectPx(112, 0, 652, 360)
        val base = TouchControlsLayoutRequest(764, 360, 1f, LANDSCAPE_PILLARBOX, video)
        for (r in listOf(base, base.copy(utilityOnly = true))) for (preset in TouchLayoutPreset.entries) {
            for (rewind in listOf(true, false)) {
                val g = compute(r, config(preset), rewind = rewind)
                assertEquals(LANDSCAPE_PILLARBOX, g.layout)
                assertEquals("the view clips drawing to this", video.toFloats(), g.videoObstacle)
                assertEquals(if (rewind) 4 else 3, g.utilities.size)
                for (u in g.utilities) {
                    assertFalse("$preset ${u.action} ${u.rect}", u.rect.outset(PULSE_REACH_DP).intersects(video.toFloats()))
                    assertTrue("$preset ${u.action}", u.hitRect.width >= 48f && u.hitRect.height >= 48f)
                }
            }
        }
        assertEquals(LEFT_HANDED, compute(base, config(LEFT_HANDED)).effectivePreset)
    }

    /** Too small for any device: whatever cannot be laid out cleanly is dropped, not overlapped. */
    @Test
    fun tinyContainersAreValidOrEmpty() {
        for (w in 1..121 step 5) for (h in 1..121 step 5) for (preset in TouchLayoutPreset.entries) {
            for (layout in listOf(PORTRAIT_DECK, TABLETOP_SPLIT_DECK, CORNER_ANCHORED_BOUNDED, LANDSCAPE_PILLARBOX)) {
                val r = TouchControlsLayoutRequest(w, h, 1f, layout)
                val g = compute(r, config(preset))
                val hits = g.hitRects().map { it.outset(-1f / 64f) }
                if (g != TouchControlsGeometry.EMPTY) assertEquals(11, hits.size)
                for (i in hits.indices) {
                    assertTrue("$layout $w x $h $preset: ${hits[i]}", safeRect(r).contains(hits[i]))
                    for (j in i + 1 until hits.size) {
                        assertFalse("$layout $w x $h $preset", hits[i].intersects(hits[j]))
                    }
                }
            }
        }
    }

    @Test
    fun shortNarrowTabletopDecksHoldEveryControl() {
        // A fold with 220 dp below it, of which a 32 dp gesture inset leaves 188.
        val fold = FoldSnapshot(RectPx(0, 280, 320, 280), FoldOrientation.HORIZONTAL, FoldState.HALF_OPENED, true)
        val folded = tabletopRequest(320, 500, touchInsets = InsetsPx(bottom = 32), fold = fold).first
        assertEquals(320 to 188, folded.widthPx to folded.heightPx)
        val requests = listOf(
            folded,
            TouchControlsLayoutRequest(320, 188, 1f, TABLETOP_SPLIT_DECK),
            TouchControlsLayoutRequest(320, 220, 1f, TABLETOP_SPLIT_DECK, touchSafeInsets = InsetsPx(bottom = 32))
        )
        for (r in requests) for (preset in TouchLayoutPreset.entries) for (scale in scales) {
            for (rewind in listOf(true, false)) for (o in offsets) {
                val g = compute(r, config(preset, o), scale, rewind)
                val where = "${r.heightPx} $preset scale=$scale rewind=$rewind $o"
                assertSound(where, r.copy(rewindAvailable = rewind), g)
                assertTrue("$where: pad ${g.pad().radius * 2f}", g.pad().radius * 2f >= 80f)
                assertTrue("$where: A ${g.button(BTN_A).rect.width}", g.button(BTN_A).rect.width >= 36f)
            }
        }
    }

    /** Sizes the policy never asks for as well: whatever is asked, nothing may collide. */
    @Test
    fun noContainerSizeEverProducesOverlappingTargets() {
        var checked = 0
        for (density in listOf(1f, 2f, 2.625f, 3.5f)) for (wDp in 100..760 step 33) for (hDp in 90..440 step 23) {
            val w = (wDp * density).roundToInt()
            val h = (hDp * density).roundToInt()
            val videoW = min(h * 3 / 2, w)
            val video = RectPx((w - videoW) / 2, 0, (w + videoW) / 2, h)
            for (layout in listOf(PORTRAIT_DECK, TABLETOP_SPLIT_DECK, CORNER_ANCHORED_BOUNDED, LANDSCAPE_PILLARBOX)) {
                val r = TouchControlsLayoutRequest(w, h, density, layout, video.takeIf { layout == LANDSCAPE_PILLARBOX })
                for (preset in TouchLayoutPreset.entries) for (scale in scales) for (rewind in listOf(true, false)) {
                    for (o in listOf(offsets.first(), offsets.last())) {
                        val g = compute(r, config(preset, o), scale, rewind)
                        val where = "$layout $wDp x $hDp @$density $preset scale=$scale rewind=$rewind $o"
                        val hits = g.hitRects()
                        assertEquals(where, if (rewind) 11 else 10, hits.size)
                        for (hit in hits) assertTrue("$where: $hit", hit.width > 0f && hit.height > 0f)
                        for (b in g.buttons) assertTrue("$where: ${b.label}", b.hitRect.contains(b.rect))
                        for (i in hits.indices) for (j in i + 1 until hits.size) {
                            assertFalse("$where: ${hits[i]} overlaps ${hits[j]}", hits[i].intersects(hits[j]))
                        }
                        assertClear(where, r, g)
                        checked++
                    }
                }
            }
        }
        assertEquals(4 * 21 * 16 * 4 * 5 * 3 * 2 * 2, checked)
    }

    // ---- Narrow portrait decks ----

    @Test
    fun narrowInsetPortraitDeckKeepsFullSizeFaceTargets() {
        val r = policyRequests(Window("small phone", 320, 568, emptyList()), InsetsPx(left = 40, right = 24)).first()
        assertEquals(Triple(256, 236, PORTRAIT_DECK), Triple(r.widthPx, r.heightPx, r.layout))
        for (preset in TouchLayoutPreset.entries) for (scale in scales) for (o in offsets) {
            val g = compute(r, config(preset, o), scale, rewind = false)
            assertSound("$preset scale=$scale $o", r.copy(rewindAvailable = false), g)
            for (bit in listOf(BTN_A, BTN_B)) assertTrue("$preset $scale", g.button(bit).hitRect.width >= 48f)
        }
        assertTrue(compute(r, config(STANDARD), 0.80f, rewind = false).pad().radius * 2f >= 90f)
    }

    // ---- Density and corrupt input ----

    @Test
    fun geometryScalesWithDensity() {
        for (preset in TouchLayoutPreset.entries) {
            val o = listOf(24f, -24f, -24f, 24f)
            val dense = compute(deck.copy(widthPx = 1236, heightPx = 816, density = 3f, videoViewport = null), config(preset, o))
            val base = compute(deck.copy(videoViewport = null), config(preset, o))
            assertEquals(base.effectivePreset, dense.effectivePreset)
            for ((a, b) in base.hitRects().zip(dense.hitRects())) {
                assertEquals(a.left, b.left / 3f, 0.05f)
                assertEquals(a.bottom, b.bottom / 3f, 0.05f)
            }
        }
    }

    @Test
    fun nonFiniteInputsBehaveLikeTheDefaults() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            for (preset in TouchLayoutPreset.entries) for (r in listOf(deck, pillarbox, tabletop)) {
                val corrupt = TouchErgonomicsConfig(preset, bad, bad, bad, bad, bad, bad)
                val g = compute(r.copy(density = bad), corrupt, scale = bad)
                assertSound("$bad $preset ${r.layout}", r.copy(rewindAvailable = true), g)
                assertEquals(compute(r, config(preset)), g)
            }
        }
        assertEquals(TouchErgonomicsConfig(), TouchErgonomicsConfig(STANDARD, Float.NaN, Float.NaN, Float.NaN).sanitized())
        assertNotEquals(compute(deck, config(STANDARD)), compute(deck, config(STANDARD, listOf(4f, 0f, 0f, 0f))))
    }

    private companion object {
        /** How far the battle-pulse ring paints past a pill; every other outline is narrower. */
        const val PULSE_REACH_DP =
            TouchControlsLayoutEngine.PULSE_OUTSET_DP + TouchControlsLayoutEngine.PULSE_STROKE_DP / 2f
    }
}
