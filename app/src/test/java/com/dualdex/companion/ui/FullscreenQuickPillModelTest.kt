package com.dualdex.companion.ui

import com.dualdex.adaptive.AdaptiveLayoutInput
import com.dualdex.adaptive.DisplayLayoutPolicy
import com.dualdex.adaptive.DisplayTopology
import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.UserLayoutOverride
import com.dualdex.adaptive.WindowGeometrySnapshot
import com.dualdex.adaptive.touchZones
import com.dualdex.adaptive.videoInControls
import com.dualdex.companion.ui.QuickPillAction.*
import com.dualdex.emulator.TouchControlsLayoutEngine
import com.dualdex.emulator.TouchControlsLayoutRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FullscreenQuickPillModelTest {
    private val model = FullscreenQuickPillModel
    private val safe = RectPx(40, 10, 840, 410)

    private fun input(
        w: Int, h: Int, insets: InsetsPx = InsetsPx.ZERO,
        topology: DisplayTopology = DisplayTopology.SingleWindow,
        preset: UserLayoutOverride = UserLayoutOverride.AUTO
    ) = AdaptiveLayoutInput(
        WindowGeometrySnapshot(RectPx(0, 0, w, h), 1f, renderSafeInsets = insets), topology, layoutOverride = preset
    )

    private fun visible(input: AdaptiveLayoutInput, sheetOpen: Boolean = false) =
        model.isVisible(DisplayLayoutPolicy.resolve(input), input.geometry.renderSafeRect, sheetOpen)

    @Test
    fun `shows only over a fullscreen game with the companion collapsed`() {
        val phone = input(867, 396, InsetsPx(left = 30))
        assertTrue(visible(phone))
        assertFalse(visible(phone, sheetOpen = true))
        assertTrue(visible(input(1280, 720, preset = UserLayoutOverride.GAME_FULLSCREEN)))
        assertFalse("docked rail", visible(input(1280, 720)))
        assertFalse("portrait deck", visible(input(412, 843)))
        assertFalse("dual screen", visible(input(867, 396,
            topology = DisplayTopology.ExternalCompanionDisplay(1, isBuiltInDisplay = true))))
    }

    // -- Placement ----------------------------------------------------------------------------

    @Test
    fun `release snaps to the nearer edge at the same height`() {
        val left = model.snap(RectPx(300, 186, 348, 234), safe)
        assertEquals(PillEdge.LEFT, left.edge)
        assertEquals(0.5f, left.verticalFraction, 0.001f)
        assertEquals(RectPx(40, 186, 88, 234), model.place(left, 48, 48, safe, emptyList()))

        val right = model.snap(RectPx(500, 10, 548, 58), safe)
        assertEquals(PillEdge.RIGHT, right.edge)
        assertEquals(RectPx(792, 10, 840, 58), model.place(right, 48, 48, safe, emptyList()))
    }

    @Test
    fun `placement and dragging never leave the safe area`() {
        for (edge in PillEdge.entries) for (fraction in listOf(-1f, 0f, 0.5f, 1f, 2f)) {
            assertTrue(safe.contains(model.place(QuickPillAnchor(edge, fraction), 48, 48, safe, emptyList())))
        }
        assertEquals(RectPx(40, 10, 88, 58), model.clamp(-500, -500, 48, 48, safe))
        assertEquals(RectPx(792, 362, 840, 410), model.clamp(5000, 5000, 48, 48, safe))
        // Larger than the safe area: pinned, not thrown out of range.
        assertEquals(40, model.clamp(100, 100, 2000, 48, safe).left)
    }

    @Test
    fun `a zone on the edge moves the pill the shortest way around it`() {
        val anchor = QuickPillAnchor(PillEdge.LEFT, 0.5f)
        // Home is y 186..234; sliding up 26 px beats sliding down 114 or in 160.
        assertEquals(RectPx(40, 160, 88, 208), model.place(anchor, 48, 48, safe, listOf(RectPx(40, 208, 200, 300))))
        // The whole edge is taken: move in beside it.
        assertEquals(RectPx(140, 186, 188, 234), model.place(anchor, 48, 48, safe, listOf(RectPx(40, 10, 140, 410))))
        // No free spot anywhere: stay reachable at the anchor.
        assertEquals(RectPx(40, 186, 88, 234), model.place(anchor, 48, 48, safe, listOf(safe)))
    }

    @Test
    fun `the pill clears every real touch control in fullscreen layouts`() {
        for ((w, h) in listOf(867 to 396, 740 to 360, 1280 to 720)) {
            val input = input(w, h, InsetsPx(24, 0, 24, 12), preset = UserLayoutOverride.GAME_FULLSCREEN)
            val layout = DisplayLayoutPolicy.resolve(input)
            val controls = requireNotNull(layout.touchControlsRect)
            val zones = TouchControlsLayoutEngine.compute(
                TouchControlsLayoutRequest(controls.width, controls.height, 1f, layout.touchControlsLayout, layout.videoInControls())
            ).touchZones(controls)
            assertTrue(zones.size > 6)
            for (edge in PillEdge.entries) for (fraction in listOf(0f, 0.4f, 1f)) {
                val spot = model.place(QuickPillAnchor(edge, fraction), 48, 48, input.geometry.touchSafeRect, zones)
                assertTrue("$w x $h $edge $fraction: $spot", zones.none(spot::intersects))
                assertTrue(input.geometry.touchSafeRect.contains(spot))
            }
        }
    }

    // -- Idle fade ----------------------------------------------------------------------------

    @Test
    fun `fades and collapses after three idle seconds and wakes on touch`() {
        val open = model.toggled(FullscreenQuickPillState(), 1_000L)
        assertTrue(open.expanded)
        assertSame(open, model.idleTick(open, 3_999L))
        val idle = model.idleTick(open, 4_000L)
        assertTrue(idle.faded)
        assertFalse(idle.expanded)
        assertEquals(FullscreenQuickPillModel.IDLE_ALPHA, idle.alpha, 0f)
        assertSame(idle, model.idleTick(idle, 9_000L))

        val awake = model.touched(idle, 9_000L)
        assertEquals(FullscreenQuickPillModel.ACTIVE_ALPHA, awake.alpha, 0f)
        assertFalse(model.idleTick(awake, 11_999L).faded)
    }

    @Test
    fun `never fades during a drag and restarts the timer on release`() {
        val dragging = model.dragStarted(FullscreenQuickPillState(), 0L)
        assertSame(dragging, model.idleTick(dragging, 60_000L))
        val anchor = QuickPillAnchor(PillEdge.LEFT, 0.2f)
        val released = model.dragEnded(dragging, anchor, 60_000L)
        assertEquals(anchor, released.anchor)
        assertFalse(model.idleTick(released, 62_999L).faded)
        assertTrue(model.idleTick(released, 63_000L).faded)
    }

    @Test
    fun `a battle wakes the pill once and its dot outlives the fade`() {
        val faded = model.idleTick(FullscreenQuickPillState(), 3_000L)
        val alerted = model.battleAlert(faded, true, 10_000L)
        assertTrue(alerted.battleAlert)
        assertFalse(alerted.faded)
        assertSame(alerted, model.battleAlert(alerted, true, 11_000L))
        val idle = model.idleTick(alerted, 13_000L)
        assertTrue(idle.faded && idle.battleAlert)
        val answered = model.battleAlert(idle, false, 14_000L)
        assertFalse(answered.battleAlert)
        assertTrue(answered.faded)
    }

    // -- Buttons ------------------------------------------------------------------------------

    private fun enabled(state: FullscreenQuickPillState) =
        model.buttons(state).filter { it.enabled }.map { it.action }

    @Test
    fun `hardcore disables quick load and rewind but nothing else`() {
        val normal = FullscreenQuickPillState(hasRom = true, rewindEnabled = true)
        assertEquals(QuickPillAction.entries, enabled(normal))

        val hardcore = normal.copy(raHardcoreActive = true)
        // Still listed, greyed, and saying why.
        assertEquals(QuickPillAction.entries, model.buttons(hardcore).map { it.action })
        assertEquals(QuickPillAction.entries - setOf(QUICK_LOAD, REWIND), enabled(hardcore))
        assertFalse(model.isAllowed(hardcore, QUICK_LOAD))
        assertTrue(model.buttons(hardcore).single { it.action == QUICK_LOAD }.contentDescription.contains("Hardcore"))
    }

    @Test
    fun `without a game only the companion and menu work and rewind follows its setting`() {
        assertEquals(listOf(EXPAND_COMPANION, PAUSE_MENU), enabled(FullscreenQuickPillState()))
        assertFalse(model.buttons(FullscreenQuickPillState(hasRom = true)).any { it.action == REWIND })
    }

    @Test
    fun `speed steps through 1x 2x 4x and rejoins from other speeds`() {
        assertEquals(listOf(2, 4, 1), listOf(1, 2, 4).map(model::nextSpeed))
        assertEquals(listOf(4, 1), listOf(3, 8).map(model::nextSpeed))
        assertEquals("4x", model.buttons(FullscreenQuickPillState(speed = 4)).single { it.action == FAST_FORWARD }.label)
    }
}
