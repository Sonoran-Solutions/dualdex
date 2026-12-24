package com.dualdex.companion.ui

import com.dualdex.adaptive.ChromeDensity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionChromeMetricsTest {

    @Test
    fun standardNavigatorMatchesTheExistingShell() {
        val m = CompanionChromeMetrics.resolve(ChromeDensity.STANDARD, isNavigator = true)
        assertEquals(DualDexTheme.Control.shellInset, m.shellInsetDp)
        assertEquals(DualDexTheme.Control.bezelInset, m.bezelInsetDp)
        assertEquals(18, m.totalOuterVerticalChromeDp)
        assertEquals(36, m.contextBarHeightDp)
        assertEquals(60, m.navBarHeightDp)
        assertEquals(4, m.navBarTopPaddingDp)
        assertEquals(0, m.navBarBottomPaddingDp)
        assertTrue(m.showBrandAndClock)
        assertEquals(118, m.totalFixedVerticalChromeDp)
    }

    @Test
    fun standardQuietHasNoShellAndKeepsItsOwnBars() {
        val m = CompanionChromeMetrics.resolve(ChromeDensity.STANDARD, isNavigator = false)
        assertEquals(0, m.shellInsetDp)
        assertEquals(0, m.bezelInsetDp)
        assertEquals(0, m.totalOuterVerticalChromeDp)
        assertEquals(44, m.contextBarHeightDp)
        assertEquals(56, m.navBarHeightDp)
        assertEquals(4, m.navBarTopPaddingDp)
        assertEquals(8, m.navBarBottomPaddingDp)
        assertTrue(m.showBrandAndClock)
        assertEquals(112, m.totalFixedVerticalChromeDp)
    }

    @Test
    fun compactNavigatorIsEightyFourDp() {
        val m = CompanionChromeMetrics.resolve(ChromeDensity.COMPACT, isNavigator = true)
        assertEquals(1, m.shellInsetDp)
        assertEquals(1, m.bezelInsetDp)
        assertEquals(4, m.totalOuterVerticalChromeDp)
        assertEquals(32, m.contextBarHeightDp)
        assertEquals(48, m.navBarHeightDp)
        assertEquals(0, m.navBarTopPaddingDp)
        assertEquals(0, m.navBarBottomPaddingDp)
        assertEquals(48, m.totalNavBarDp)
        assertFalse(m.showBrandAndClock)
        assertEquals(84, m.totalFixedVerticalChromeDp)
    }

    @Test
    fun compactQuietHasNoShellInset() {
        val m = CompanionChromeMetrics.resolve(ChromeDensity.COMPACT, isNavigator = false)
        assertEquals(0, m.totalOuterVerticalChromeDp)
        assertFalse(m.showBrandAndClock)
        assertEquals(80, m.totalFixedVerticalChromeDp)
    }

    @Test
    fun compactAlwaysSavesChromeAndKeepsNavigationTouchable() {
        for (navigator in listOf(true, false)) {
            val standard = CompanionChromeMetrics.resolve(ChromeDensity.STANDARD, navigator)
            val compact = CompanionChromeMetrics.resolve(ChromeDensity.COMPACT, navigator)
            assertTrue(compact.totalFixedVerticalChromeDp in 80..84)
            assertTrue(standard.totalFixedVerticalChromeDp - compact.totalFixedVerticalChromeDp >= 32)
            assertTrue(compact.navBarHeightDp >= DualDexTheme.Spacing.touchTarget)
        }
    }
}
