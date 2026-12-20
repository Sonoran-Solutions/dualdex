package com.dualdex.companion.ui

import com.dualdex.adaptive.ChromeDensity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleConsoleResponsivePolicyTest {

    @Test
    fun compactShortViewportsUseFiftyTwoDpTiles() {
        assertEquals(52, BattleConsoleResponsivePolicy.moveTileMinHeightDp(ChromeDensity.COMPACT, 300f))
        assertEquals(52, BattleConsoleResponsivePolicy.moveTileMinHeightDp(ChromeDensity.COMPACT, 419.9f))
        assertEquals(4, BattleConsoleResponsivePolicy.moveTileVerticalPaddingDp(ChromeDensity.COMPACT, 419.9f))
    }

    @Test
    fun thresholdIsExclusiveAtFourHundredTwentyDp() {
        assertEquals(64, BattleConsoleResponsivePolicy.moveTileMinHeightDp(ChromeDensity.COMPACT, 420f))
        assertEquals(64, BattleConsoleResponsivePolicy.moveTileMinHeightDp(ChromeDensity.COMPACT, 700f))
        assertEquals(8, BattleConsoleResponsivePolicy.moveTileVerticalPaddingDp(ChromeDensity.COMPACT, 420f))
    }

    @Test
    fun standardDensityNeverShrinksTiles() {
        for (height in floatArrayOf(0f, 200f, 419f, 420f, 900f)) {
            assertEquals(64, BattleConsoleResponsivePolicy.moveTileMinHeightDp(ChromeDensity.STANDARD, height))
            assertEquals(8, BattleConsoleResponsivePolicy.moveTileVerticalPaddingDp(ChromeDensity.STANDARD, height))
        }
    }

    @Test
    fun unmeasuredViewportIsNotShort() {
        assertEquals(64, BattleConsoleResponsivePolicy.moveTileMinHeightDp(ChromeDensity.COMPACT, 0f))
        assertEquals(64, BattleConsoleResponsivePolicy.moveTileMinHeightDp(ChromeDensity.COMPACT, -1f))
        assertEquals(8, BattleConsoleResponsivePolicy.moveTileVerticalPaddingDp(ChromeDensity.COMPACT, 0f))
    }

    @Test
    fun compactTilesStayAboveTheTouchTargetFloor() {
        assertTrue(BattleConsoleResponsivePolicy.COMPACT_MOVE_TILE_MIN_HEIGHT_DP >= DualDexTheme.Spacing.touchTarget)
    }

    @Test
    fun chipLayoutCompactsBelowThreeHundredSixtyDp() {
        assertTrue(BattleConsoleResponsivePolicy.shouldUseCompactChipLayout(320f))
        assertTrue(BattleConsoleResponsivePolicy.shouldUseCompactChipLayout(359.9f))
        assertFalse(BattleConsoleResponsivePolicy.shouldUseCompactChipLayout(360f))
        assertFalse(BattleConsoleResponsivePolicy.shouldUseCompactChipLayout(600f))
        assertFalse(BattleConsoleResponsivePolicy.shouldUseCompactChipLayout(0f))
    }
}
