package com.dualdex.adaptive

import com.dualdex.adaptive.UserLayoutOverride.AUTO
import com.dualdex.adaptive.UserLayoutOverride.CLAMSHELL_TABLETOP
import com.dualdex.adaptive.UserLayoutOverride.CREASE_EQUAL_SPLIT
import com.dualdex.adaptive.UserLayoutOverride.DOCKED_SPLIT
import com.dualdex.adaptive.UserLayoutOverride.GAME_FULLSCREEN
import com.dualdex.companion.ui.BattleGlanceDisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptivePresetPolicyTest {
    private val single = DisplayTopology.SingleWindow
    private val external = DisplayTopology.ExternalCompanionDisplay(1, isBuiltInDisplay = true)

    private fun window(
        w: Int, h: Int, density: Float = 1f, fold: FoldSnapshot? = null, insets: InsetsPx = InsetsPx.ZERO
    ) = WindowGeometrySnapshot(RectPx(0, 0, w, h), density, insets, fold = fold)

    private fun vertical(x: Int, h: Int, thickness: Int = 0) =
        FoldSnapshot(RectPx(x, 0, x + thickness, h), FoldOrientation.VERTICAL, FoldState.FLAT)

    private fun horizontal(y: Int, w: Int, thickness: Int = 0) =
        FoldSnapshot(RectPx(0, y, w, y + thickness), FoldOrientation.HORIZONTAL, FoldState.FLAT)

    private val controller = TouchControlsState(TouchControlsPreference.CONTROLLER_ONLY)

    private fun presets(
        geometry: WindowGeometrySnapshot,
        core: CorePresentationSpec = CorePresentationSpec.GBA(),
        touch: TouchControlsState = TouchControlsState()
    ) = AdaptivePresetPolicy.availablePresets(geometry, single, core, touch)

    private fun resolve(
        geometry: WindowGeometrySnapshot,
        preset: UserLayoutOverride,
        core: CorePresentationSpec = CorePresentationSpec.GBA(),
        touch: TouchControlsState = TouchControlsState()
    ) = DisplayLayoutPolicy.resolve(AdaptiveLayoutInput(geometry, touch = touch, core = core, layoutOverride = preset))

    @Test fun labelsAreStable() {
        assertEquals(
            listOf("Auto", "Fullscreen", "Docked Split", "50/50 Crease", "Clamshell Tabletop"),
            UserLayoutOverride.entries.map(AdaptivePresetPolicy::labelFor)
        )
    }

    @Test fun externalCompanionOffersNoLocalPresets() {
        assertEquals(emptyList<UserLayoutOverride>(), AdaptivePresetPolicy.availablePresets(window(1920, 1080), external))
        for (override in UserLayoutOverride.entries) {
            assertFalse(
                AdaptivePresetPolicy.shouldShowQuickClamshellToggle(
                    window(1920, 1080, fold = horizontal(540, 1920)), external, override
                )
            )
        }
    }

    @Test fun autoAndFullscreenAreAlwaysOffered() {
        assertEquals(listOf(AUTO, GAME_FULLSCREEN), presets(window(600, 400)))
        assertEquals(listOf(AUTO, GAME_FULLSCREEN), presets(window(0, 0)))
    }

    @Test fun phonePresetsFollowOrientation() {
        assertEquals(listOf(AUTO, DOCKED_SPLIT, CLAMSHELL_TABLETOP, GAME_FULLSCREEN), presets(window(360, 800)))
        assertEquals(listOf(AUTO, DOCKED_SPLIT, CREASE_EQUAL_SPLIT, GAME_FULLSCREEN), presets(window(800, 360)))
        assertEquals(UserLayoutOverride.entries.toSet(), presets(window(1280, 800)).toSet())
    }

    @Test fun dockedSplitThresholds() {
        // Landscape rail at 780 dp.
        assertFalse(DOCKED_SPLIT in presets(window(741, 400)))
        assertFalse(DOCKED_SPLIT in presets(window(779, 400)))
        assertTrue(DOCKED_SPLIT in presets(window(780, 400)))
        // Portrait rail: 420 + 2 + 320 dp.
        assertFalse(DOCKED_SPLIT in presets(window(741, 800)))
        assertTrue(DOCKED_SPLIT in presets(window(742, 800)))
        // Portrait bottom dock needs 340 dp below the 267 dp GBA game pane.
        assertFalse(DOCKED_SPLIT in presets(window(400, 606)))
        assertTrue(DOCKED_SPLIT in presets(window(400, 607)))
    }

    @Test fun dockedSplitIsNotOfferedOnNarrowLandscapeOrShortPortrait() {
        for (geometry in listOf(window(752, 396), window(700, 600))) {
            assertFalse(DOCKED_SPLIT in presets(geometry))
            assertTrue(resolve(geometry, DOCKED_SPLIT).companionHostMode.isModal)
        }
        // 412 dp portrait with the 20 dp status bar leaves 305 dp below the game (< 340 dp).
        val phone = window(412, 600)
        val bar = CorePresentationSpec.GBA(statusBarEnabled = true)
        assertFalse(DOCKED_SPLIT in presets(phone, bar))
        assertTrue(resolve(phone, DOCKED_SPLIT, bar).companionHostMode.isModal)
        // A controller-only player docks the shorter (≥ 300 dp) bottom pane.
        assertTrue(DOCKED_SPLIT in presets(phone, bar, controller))
        assertEquals(CompanionHostMode.DOCKED_BOTTOM, resolve(phone, DOCKED_SPLIT, bar, controller).companionHostMode)
    }

    @Test fun fittingHorizontalFoldHonoursClamshellBelowTheGenericHeight() {
        for (w in listOf(400, 704)) {
            val geometry = window(w, 500, fold = horizontal(250, w))
            assertTrue(CLAMSHELL_TABLETOP in presets(geometry))
            val layout = resolve(geometry, CLAMSHELL_TABLETOP)
            assertEquals(TouchControlsLayout.TABLETOP_SPLIT_DECK, layout.touchControlsLayout)
            assertEquals(250, requireNotNull(layout.gamePaneRect).bottom)
        }
    }

    @Test fun controllerOnlyTabletopNeedsThreeHundredDpBelowTheHinge() {
        // 250 dp below the hinge is enough for the touch deck but not the controller pane.
        val geometry = window(400, 500, fold = horizontal(250, 400))
        assertFalse(CLAMSHELL_TABLETOP in presets(geometry, touch = controller))
        assertEquals(resolve(geometry, AUTO, touch = controller), resolve(geometry, CLAMSHELL_TABLETOP, touch = controller))
        val roomy = window(400, 520, fold = horizontal(220, 400))
        assertTrue(CLAMSHELL_TABLETOP in presets(roomy, touch = controller))
        val layout = resolve(roomy, CLAMSHELL_TABLETOP, touch = controller)
        assertEquals(CompanionHostMode.DOCKED_BOTTOM, layout.companionHostMode)
        assertEquals(220, requireNotNull(layout.gamePaneRect).bottom)
    }

    @Test fun fractionalDensityCreaseBoundaryAgreesWithTheResolver() {
        // px(320) = 426 and px(2) = 3 at 1.33: the split needs 2 × 426 + 3 = 855 px.
        assertFalse(CREASE_EQUAL_SPLIT in presets(window(854, 532, density = 1.33f)))
        assertTrue(CREASE_EQUAL_SPLIT in presets(window(855, 532, density = 1.33f)))
        for (w in 840..870) {
            val geometry = window(w, 532, density = 1.33f)
            val offered = CREASE_EQUAL_SPLIT in presets(geometry)
            val honoured = resolve(geometry, CREASE_EQUAL_SPLIT).companionHostMode == CompanionHostMode.DOCKED_RIGHT
            assertEquals("width $w px", offered, honoured)
        }
    }

    @Test fun thresholdsUseSafeAreaAndDensity() {
        assertFalse(CREASE_EQUAL_SPLIT in presets(window(641, 400)))
        assertTrue(CREASE_EQUAL_SPLIT in presets(window(642, 400)))
        assertFalse(CREASE_EQUAL_SPLIT in presets(window(1283, 800, density = 2f)))
        assertTrue(CREASE_EQUAL_SPLIT in presets(window(1284, 800, density = 2f)))
        assertFalse(CREASE_EQUAL_SPLIT in presets(window(650, 400, insets = InsetsPx(left = 9))))

        assertFalse(CLAMSHELL_TABLETOP in presets(window(400, 539)))
        assertTrue(CLAMSHELL_TABLETOP in presets(window(400, 540)))
        assertFalse(CLAMSHELL_TABLETOP in presets(window(400, 560, insets = InsetsPx(top = 24))))
    }

    @Test fun fittingFoldUnlocksItsSplitBelowTheGenericThreshold() {
        assertTrue(CREASE_EQUAL_SPLIT in presets(window(641, 400, fold = vertical(320, 400, thickness = 1))))
        assertTrue(CREASE_EQUAL_SPLIT in presets(window(640, 400, fold = vertical(320, 400))))
        // Too close to an edge for a 320 dp pane, or the wrong orientation.
        assertFalse(CREASE_EQUAL_SPLIT in presets(window(640, 400, fold = vertical(319, 400))))
        assertFalse(CREASE_EQUAL_SPLIT in presets(window(640, 400, fold = horizontal(200, 640))))

        assertTrue(CLAMSHELL_TABLETOP in presets(window(400, 500, fold = horizontal(250, 400))))
        assertFalse(CLAMSHELL_TABLETOP in presets(window(400, 500, fold = horizontal(219, 400))))
        assertFalse(CLAMSHELL_TABLETOP in presets(window(400, 500, fold = horizontal(250, 400, thickness = 31))))
        assertFalse(CLAMSHELL_TABLETOP in presets(window(400, 500, fold = vertical(200, 500))))
    }

    @Test fun quickToggleNeedsRoomAndAFoldOrTabletSizedWindow() {
        fun show(geometry: WindowGeometrySnapshot, current: UserLayoutOverride = AUTO) =
            AdaptivePresetPolicy.shouldShowQuickClamshellToggle(geometry, single, current)

        // Unfolded flat foldable.
        assertTrue(show(window(884, 1104, fold = vertical(442, 1104))))
        // Tablet without any fold.
        assertTrue(show(window(1280, 800)))
        assertTrue(show(window(600, 600)))
        assertFalse(show(window(599, 900)))
        assertTrue(show(window(1200, 1200, density = 2f)))
        assertFalse(show(window(1198, 1600, density = 2f)))
        // Slab phone: tall enough but neither folded nor tablet sized.
        assertFalse(show(window(412, 900)))
        // Too short for a tabletop even with a fold.
        assertFalse(show(window(900, 539, fold = vertical(450, 539))))
        assertTrue(show(window(900, 540, fold = vertical(450, 540))))
    }

    @Test fun quickToggleAlwaysOffersTheWayBackFromASplitPreset() {
        val tiny = window(320, 240)
        assertTrue(AdaptivePresetPolicy.shouldShowQuickClamshellToggle(tiny, single, CLAMSHELL_TABLETOP))
        assertTrue(AdaptivePresetPolicy.shouldShowQuickClamshellToggle(tiny, single, CREASE_EQUAL_SPLIT))
        for (other in listOf(AUTO, DOCKED_SPLIT, GAME_FULLSCREEN)) {
            assertFalse(AdaptivePresetPolicy.shouldShowQuickClamshellToggle(tiny, single, other))
        }
    }

    @Test fun clamshellToggleAndQuickTarget() {
        assertEquals(AUTO, AdaptivePresetPolicy.toggleClamshellPreset(CLAMSHELL_TABLETOP))
        for (other in listOf(AUTO, DOCKED_SPLIT, CREASE_EQUAL_SPLIT, GAME_FULLSCREEN)) {
            assertEquals(CLAMSHELL_TABLETOP, AdaptivePresetPolicy.toggleClamshellPreset(other))
        }
        assertEquals(AUTO, AdaptivePresetPolicy.quickToggleTarget(CLAMSHELL_TABLETOP))
        assertEquals(AUTO, AdaptivePresetPolicy.quickToggleTarget(CREASE_EQUAL_SPLIT))
        for (other in listOf(AUTO, DOCKED_SPLIT, GAME_FULLSCREEN)) {
            assertEquals(CLAMSHELL_TABLETOP, AdaptivePresetPolicy.quickToggleTarget(other))
        }
    }

    @Test fun offeredClamshellPresetResolvesToATabletop() {
        val geometry = window(884, 1104, fold = horizontal(552, 884))
        assertTrue(CLAMSHELL_TABLETOP in presets(geometry))
        val layout = DisplayLayoutPolicy.resolve(AdaptiveLayoutInput(geometry, layoutOverride = CLAMSHELL_TABLETOP))
        assertEquals(TouchControlsLayout.TABLETOP_SPLIT_DECK, layout.touchControlsLayout)
        assertEquals(552, requireNotNull(layout.gamePaneRect).bottom)
    }

    @Test fun glanceHudModeMapsToDisplayModeAndHidesUnderAnOpenSheet() {
        assertEquals(BattleGlanceDisplayMode.HIDDEN, GlanceHudMode.NONE.toBattleGlanceDisplayMode(sheetOpen = false))
        assertEquals(
            BattleGlanceDisplayMode.FLOATING_PEEK_PILL,
            GlanceHudMode.FLOATING_PEEK_PILL.toBattleGlanceDisplayMode(sheetOpen = false)
        )
        assertEquals(
            BattleGlanceDisplayMode.COMPACT_STRIP_1ROW,
            GlanceHudMode.COMPACT_STRIP_1ROW.toBattleGlanceDisplayMode(sheetOpen = false)
        )
        assertEquals(
            BattleGlanceDisplayMode.TACTICAL_HUD_2ROW,
            GlanceHudMode.TACTICAL_HUD_2ROW.toBattleGlanceDisplayMode(sheetOpen = false)
        )
        for (mode in GlanceHudMode.entries) {
            assertEquals(BattleGlanceDisplayMode.HIDDEN, mode.toBattleGlanceDisplayMode(sheetOpen = true))
        }
    }
}
