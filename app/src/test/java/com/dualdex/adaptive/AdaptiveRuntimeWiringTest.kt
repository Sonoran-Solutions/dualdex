package com.dualdex.adaptive

import com.dualdex.emulator.RomDurableResumeTest
import com.dualdex.settings.CompanionToggleShortcut
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.TouchOverlayMode
import com.dualdex.settings.toTouchControlsPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveRuntimeWiringTest {
    @Test
    fun persistedModesMapToPolicyPreferences() {
        assertEquals(TouchControlsPreference.AUTO_LAST_INPUT, TouchOverlayMode.AUTO.toTouchControlsPreference())
        assertEquals(TouchControlsPreference.ALWAYS, TouchOverlayMode.ALWAYS.toTouchControlsPreference())
        assertEquals(TouchControlsPreference.CONTROLLER_ONLY, TouchOverlayMode.NEVER.toTouchControlsPreference())
        assertEquals(TouchControlsPreference.HYBRID_UTILITY_ONLY, TouchOverlayMode.HYBRID.toTouchControlsPreference())
    }

    @Test
    fun resetRestoresAdaptiveDefaultsAndLeavesOtherSettingsAlone() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences()
        SettingsManager(prefs).apply {
            externalMonitorRole = ExternalMonitorRole.GAME
            userLayoutOverride = UserLayoutOverride.DOCKED_SPLIT
            touchOverlayMode = TouchOverlayMode.HYBRID
            touchControlsScale = 2f
            touchControlsOpacity = -1f
            companionToggleShortcut = CompanionToggleShortcut.R3
            isAutoPauseOnModalOverlayEnabled = false
            isGameStatusBarEnabled = true
        }
        SettingsManager(prefs).apply {
            assertEquals(ExternalMonitorRole.GAME, externalMonitorRole)
            assertEquals(UserLayoutOverride.DOCKED_SPLIT, userLayoutOverride)
            assertEquals(TouchOverlayMode.HYBRID, touchOverlayMode)
            assertEquals(1.25f, touchControlsScale, 0f)
            assertEquals(0.25f, touchControlsOpacity, 0f)
            assertEquals(CompanionToggleShortcut.R3, companionToggleShortcut)
            assertFalse(isAutoPauseOnModalOverlayEnabled)
            resetAdaptiveDefaults()
        }
        SettingsManager(prefs).apply {
            assertEquals(ExternalMonitorRole.COMPANION, externalMonitorRole)
            assertEquals(UserLayoutOverride.AUTO, userLayoutOverride)
            assertEquals(TouchOverlayMode.AUTO, touchOverlayMode)
            assertEquals(1f, touchControlsScale, 0f)
            assertEquals(0.55f, touchControlsOpacity, 0f)
            assertEquals(CompanionToggleShortcut.L3, companionToggleShortcut)
            assertTrue(isAutoPauseOnModalOverlayEnabled)
            assertTrue(isGameStatusBarEnabled)
        }
    }

    private fun resolve(w: Int, h: Int, touch: InsetsPx = InsetsPx.ZERO) = DisplayLayoutPolicy.resolve(
        AdaptiveLayoutInput(
            geometry = WindowGeometrySnapshot(RectPx(0, 0, w, h), 1f, touchSafeInsets = touch),
            isModalSheetOpen = true
        )
    )

    @Test
    fun onlyCoveringModalPausesAndResizingReleasesThatPause() {
        val controller = OverlayAutoPauseController()
        fun update(layout: ResolvedAdaptiveLayout) = controller.onOverlayStateChanged(
            sheetOpen = layout.companionHostMode.isModal,
            obscuresOverHalfGame = layout.modalSheetObscuresOverHalfGame,
            autoPauseEnabled = true,
            isGameRunning = true
        )
        val tablet = resolve(1280, 720)
        val side = resolve(867, 396)
        val full = resolve(412, 843)
        assertEquals(CompanionHostMode.DOCKED_RIGHT, tablet.companionHostMode)
        assertEquals(CompanionHostMode.MODAL_SIDE_SHEET, side.companionHostMode)
        assertEquals(CompanionHostMode.MODAL_FULL_SHEET, full.companionHostMode)
        for (layout in listOf(tablet, side)) {
            assertFalse(layout.modalSheetObscuresOverHalfGame)
            assertEquals(OverlayAutoPauseController.Action.NONE, update(layout))
        }
        assertTrue(full.modalSheetObscuresOverHalfGame)
        assertEquals(OverlayAutoPauseController.Action.PAUSE_EMULATION, update(full))
        assertEquals(OverlayAutoPauseController.Action.RESUME_EMULATION, update(side))
    }

    @Test
    fun thorTopologyFromSelectionKeepsAutoTouchHiddenUnlessAlways() {
        val topology = DisplayLayoutPolicy.resolveTopology(1, true, ExternalMonitorRole.GAME)
        assertEquals(DisplayTopology.ExternalCompanionDisplay(1, isBuiltInDisplay = true), topology)
        fun layout(mode: TouchOverlayMode) = DisplayLayoutPolicy.resolve(
            AdaptiveLayoutInput(
                geometry = WindowGeometrySnapshot(RectPx(0, 0, 1210, 820), 1f),
                topology = topology,
                touch = TouchControlsState(mode.toTouchControlsPreference(), LastInputSource.TOUCH, true)
            )
        ).touchControlsLayout
        assertEquals(TouchControlsLayout.HIDDEN, layout(TouchOverlayMode.AUTO))
        assertEquals(TouchControlsLayout.CORNER_ANCHORED_BOUNDED, layout(TouchOverlayMode.ALWAYS))
        assertEquals(TouchControlsLayout.CORNER_ANCHORED_BOUNDED, layout(TouchOverlayMode.HYBRID))
    }

    @Test
    fun viewportIsRelativeToControlsEvenWhenDisjoint() {
        val landscape = resolve(867, 396, InsetsPx(12, 8, 16, 20))
        assertEquals(RectPx(124, -8, 718, 388), landscape.videoInControls())
        val portrait = resolve(412, 843)
        assertEquals(RectPx(0, -571, 412, -296), portrait.videoInControls())
    }
}
