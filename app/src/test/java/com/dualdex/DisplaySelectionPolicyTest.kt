package com.dualdex

import com.dualdex.adaptive.ExternalMonitorRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplaySelectionPolicyTest {

    @Test
    fun builtInPanelWinsEvenWithMonitorAndGameRole() {
        val panel = DisplayDescriptor(1, true, false, 1240, 1080, isBuiltInDisplay = true)
        val monitor = DisplayDescriptor(2, true, false, 1920, 1080)
        for (role in ExternalMonitorRole.entries) {
            assertEquals(panel, DisplaySelectionPolicy.selectCompanionDisplay(0, listOf(monitor, panel), role))
        }
    }

    @Test
    fun monitorOnlyHostsCompanionWhenRequested() {
        val monitor = DisplayDescriptor(1, true, false, 1920, 1080)
        val displays = listOf(monitor)
        assertEquals(monitor, DisplaySelectionPolicy.selectCompanionDisplay(0, displays, ExternalMonitorRole.COMPANION))
        assertNull(DisplaySelectionPolicy.selectCompanionDisplay(0, displays, ExternalMonitorRole.GAME))
        assertNull(DisplaySelectionPolicy.selectCompanionDisplay(1, displays, ExternalMonitorRole.COMPANION))
    }

    @Test
    fun panelClassificationRejectsExternalTransportsAndVirtualDisplays() {
        fun panel(name: String?, id: Int = 1, default: Boolean = false, presentation: Boolean = true, flags: Int = 8) =
            DisplaySelectionPolicy.isLikelyBuiltInSecondaryDisplay(id, default, presentation, flags, name)
        assertTrue(panel("Built-in Screen"))
        assertTrue(panel("Pocket DS lower panel"))
        assertTrue(panel(null))
        assertFalse(panel("Panel", id = 2))
        assertFalse(panel("Panel", default = true))
        assertFalse(panel("Panel", presentation = false))
        assertFalse(panel("Panel", flags = 4))
        for (name in listOf("hdmi 1", "DisplayPort", "DP-1", "USB-C", "Samsung DeX", "Wireless",
            "Wi-Fi", "Cast", "Virtual", "Overlay", "ScreenRecorder", "Miracast")) {
            assertFalse(name, panel(name))
        }
    }

    @Test
    fun aynThor_hostOnDisplay0_selectsPresentationDisplay1() {
        val display0 = DisplayDescriptor(
            displayId = 0,
            isPresentationCategory = false,
            isDefaultDisplay = true,
            widthPx = 1920,
            heightPx = 1080
        )
        val display1 = DisplayDescriptor(
            displayId = 1,
            isPresentationCategory = true,
            isDefaultDisplay = false,
            widthPx = 1240,
            heightPx = 1080
        )

        val selected = DisplaySelectionPolicy.selectCompanionDisplay(
            hostDisplayId = 0,
            allDisplays = listOf(display0, display1)
        )

        assertEquals(display1, selected)
    }

    @Test
    fun ayaneoPocketDs_bothMarkedPresentation_hostOnDisplay0_neverSelectsDisplay0() {
        val display0 = DisplayDescriptor(
            displayId = 0,
            isPresentationCategory = true,
            isDefaultDisplay = true,
            widthPx = 1920,
            heightPx = 1080
        )
        val display1 = DisplayDescriptor(
            displayId = 1,
            isPresentationCategory = true,
            isDefaultDisplay = false,
            widthPx = 1600,
            heightPx = 1200
        )

        val selected = DisplaySelectionPolicy.selectCompanionDisplay(
            hostDisplayId = 0,
            allDisplays = listOf(display0, display1)
        )

        assertEquals(display1, selected)
        assertNotEquals(0, selected?.displayId)
    }

    @Test
    fun ayaneoPocketDs_launchedOnDisplay1_bothMarkedPresentation_selectsDisplay0() {
        val display0 = DisplayDescriptor(
            displayId = 0,
            isPresentationCategory = true,
            isDefaultDisplay = true,
            widthPx = 1920,
            heightPx = 1080
        )
        val display1 = DisplayDescriptor(
            displayId = 1,
            isPresentationCategory = true,
            isDefaultDisplay = false,
            widthPx = 1600,
            heightPx = 1200
        )

        val selected = DisplaySelectionPolicy.selectCompanionDisplay(
            hostDisplayId = 1,
            allDisplays = listOf(display0, display1)
        )

        assertEquals(display0, selected)
        assertNotEquals(1, selected?.displayId)
    }

    @Test
    fun singleScreenPhone_onlyDisplay0_returnsNullForSplitFallback() {
        val display0 = DisplayDescriptor(
            displayId = 0,
            isPresentationCategory = false,
            isDefaultDisplay = true,
            widthPx = 2400,
            heightPx = 1080
        )

        val selected = DisplaySelectionPolicy.selectCompanionDisplay(
            hostDisplayId = 0,
            allDisplays = listOf(display0)
        )

        assertNull(selected)
    }

    @Test
    fun singleScreenDevice_display0MarkedPresentation_stillReturnsNull() {
        val display0 = DisplayDescriptor(
            displayId = 0,
            isPresentationCategory = true,
            isDefaultDisplay = true,
            widthPx = 2400,
            heightPx = 1080
        )

        val selected = DisplaySelectionPolicy.selectCompanionDisplay(
            hostDisplayId = 0,
            allDisplays = listOf(display0)
        )

        assertNull(selected)
    }

    @Test
    fun secondaryNonPresentationDisplay_fallsBackToValidSecondaryDisplay() {
        val display0 = DisplayDescriptor(
            displayId = 0,
            isPresentationCategory = false,
            isDefaultDisplay = true,
            widthPx = 1920,
            heightPx = 1080
        )
        val display2 = DisplayDescriptor(
            displayId = 2,
            isPresentationCategory = false,
            isDefaultDisplay = false,
            widthPx = 1280,
            heightPx = 720
        )

        val selected = DisplaySelectionPolicy.selectCompanionDisplay(
            hostDisplayId = 0,
            allDisplays = listOf(display0, display2)
        )

        assertEquals(display2, selected)
    }

    @Test
    fun invalidOrZeroSizedSecondaryDisplays_areIgnored() {
        val display0 = DisplayDescriptor(
            displayId = 0,
            isPresentationCategory = false,
            isDefaultDisplay = true,
            widthPx = 1920,
            heightPx = 1080
        )
        val zeroSized = DisplayDescriptor(
            displayId = 1,
            isPresentationCategory = true,
            isDefaultDisplay = false,
            widthPx = 0,
            heightPx = 0
        )
        val negativeId = DisplayDescriptor(
            displayId = -1,
            isPresentationCategory = true,
            isDefaultDisplay = false,
            widthPx = 1280,
            heightPx = 720
        )

        val selected = DisplaySelectionPolicy.selectCompanionDisplay(
            hostDisplayId = 0,
            allDisplays = listOf(display0, zeroSized, negativeId)
        )

        assertNull(selected)
    }
}
