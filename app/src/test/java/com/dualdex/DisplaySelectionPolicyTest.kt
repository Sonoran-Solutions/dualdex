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
        fun panel(
            name: String?, id: Int = 1, default: Boolean = false, presentation: Boolean = true, flags: Int = 8,
            handheld: Boolean = false
        ) = DisplaySelectionPolicy.isLikelyBuiltInSecondaryDisplay(
            id, default, presentation, flags, name, isKnownDualScreenHandheld = handheld
        )
        assertTrue(panel("Built-in Screen"))
        assertTrue(panel("Internal Panel"))
        assertTrue(panel("Pocket DS lower panel"))
        assertFalse(panel("Panel", id = 2))
        assertFalse(panel("Panel", default = true))
        assertFalse(panel("Panel", presentation = false))
        assertFalse(panel("Panel", flags = 4))
        for (name in listOf("hdmi 1", "DisplayPort", "DP-1", "USB-C", "Samsung DeX", "Wireless",
            "Wi-Fi", "Cast", "Virtual", "Overlay", "ScreenRecorder", "Miracast")) {
            assertFalse(name, panel(name))
            assertFalse(name, panel(name, handheld = true))
        }
        // A known handheld may omit the presentation category and report no useful name.
        assertTrue(panel(null, handheld = true))
        assertTrue(panel("AYN lower", presentation = false, handheld = true))
        assertFalse(panel(null, id = 2, handheld = true))
    }

    @Test
    fun edidNamedMonitorsOnPhonesAreNotBuiltIn() {
        for (name in listOf("LG TV", "DELL U2723QE", "SAMSUNG", null)) {
            assertFalse("$name", DisplaySelectionPolicy.isLikelyBuiltInSecondaryDisplay(1, false, true, 8, name))
            assertTrue("$name", DisplaySelectionPolicy.isLikelyBuiltInSecondaryDisplay(
                1, false, true, 8, name, isKnownDualScreenHandheld = true
            ))
            // So the GAME monitor role keeps the single-screen game on the TV.
            val monitor = DisplayDescriptor(1, isPresentationCategory = true, isDefaultDisplay = false,
                widthPx = 3840, heightPx = 2160,
                isBuiltInDisplay = DisplaySelectionPolicy.isLikelyBuiltInSecondaryDisplay(1, false, true, 8, name))
            val phone = DisplayDescriptor(0, false, true, 1080, 2400, isBuiltInDisplay = true)
            assertNull(DisplaySelectionPolicy.selectCompanionDisplay(0, listOf(phone, monitor), ExternalMonitorRole.GAME))
            assertEquals(monitor,
                DisplaySelectionPolicy.selectCompanionDisplay(0, listOf(phone, monitor), ExternalMonitorRole.COMPANION))
        }
    }

    @Test
    fun builtInDisplayZeroHostsCompanionWhenGameRunsOnDisplayOne() {
        val display0 = DisplayDescriptor(0, false, true, 1920, 1080, isBuiltInDisplay = true)
        val display1 = DisplayDescriptor(1, true, false, 1240, 1080, isBuiltInDisplay = true)
        for (role in ExternalMonitorRole.values()) {
            assertEquals(display0, DisplaySelectionPolicy.selectCompanionDisplay(1, listOf(display0, display1), role))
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

    private val phone = DisplayDescriptor(0, false, true, 1080, 2400, isBuiltInDisplay = true)
    private val hdmi = DisplayDescriptor(2, true, false, 1920, 1080)

    @Test
    fun externalMonitorIsFoundNextToTheDeviceScreen() {
        assertEquals(ExternalMonitorLink(hdmi, hostsDualDex = false),
            DisplaySelectionPolicy.findExternalMonitor(0, listOf(phone, hdmi)))
        // DualDex launched on the DeX desktop: the monitor hosts it.
        assertEquals(ExternalMonitorLink(hdmi, hostsDualDex = true),
            DisplaySelectionPolicy.findExternalMonitor(2, listOf(phone, hdmi)))
        assertNull(DisplaySelectionPolicy.findExternalMonitor(0, listOf(phone)))
        assertNull(DisplaySelectionPolicy.findExternalMonitor(2, listOf(hdmi)))
    }

    @Test
    fun builtInSecondPanelNeverCountsAsAnExternalMonitor() {
        val panel = DisplayDescriptor(1, true, false, 1240, 1080, isBuiltInDisplay = true)
        for (host in 0..1) {
            assertNull(DisplaySelectionPolicy.findExternalMonitor(host, listOf(phone, panel)))
            assertNull(DisplaySelectionPolicy.findExternalMonitor(host, listOf(phone, panel, hdmi)))
        }
    }

    @Test
    fun knownDualScreenHandheldsAreRecognisedByModel() {
        assertTrue(DisplaySelectionPolicy.isKnownDualScreenHandheld("AYN", "ayn", "AYN Thor"))
        assertTrue(DisplaySelectionPolicy.isKnownDualScreenHandheld("AYANEO", "AYANEO", "Pocket DS"))
        assertFalse(DisplaySelectionPolicy.isKnownDualScreenHandheld("AYN", "ayn", "Odin 2"))
        assertFalse(DisplaySelectionPolicy.isKnownDualScreenHandheld("samsung", "samsung", "SM-S928B"))
    }
}
