package com.dualdex.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapResponsivePolicyTest {
    @Test fun tabsCollapseOnlyWhenMeasuredContentExceedsPositiveWidth() {
        assertFalse(MapResponsivePolicy.shouldCollapseRegionButtons(0, 184, 96))
        assertFalse(MapResponsivePolicy.shouldCollapseRegionButtons(-1, 184, 96))
        assertFalse(MapResponsivePolicy.shouldCollapseRegionButtons(280, 184, 96))
        assertTrue(MapResponsivePolicy.shouldCollapseRegionButtons(279, 184, 96))
        assertTrue(MapResponsivePolicy.shouldCollapseRegionButtons(280, 185, 96))
        assertFalse(MapResponsivePolicy.shouldCollapseRegionButtons(280, 185, 95))
    }

    @Test fun compactPeekRequiresAPositiveHeightBelow420Dp() {
        assertEquals(40, MapResponsivePolicy.COMPACT_AREA_PEEK_HEIGHT_DP)
        assertFalse(MapResponsivePolicy.shouldUseCompactAreaPeek(0, 1f))
        assertFalse(MapResponsivePolicy.shouldUseCompactAreaPeek(-1, 1f))
        assertTrue(MapResponsivePolicy.shouldUseCompactAreaPeek(419, 1f))
        assertFalse(MapResponsivePolicy.shouldUseCompactAreaPeek(420, 1f))
        assertFalse(MapResponsivePolicy.shouldUseCompactAreaPeek(841, 2f))
    }

    @Test fun fractionalDensityKeepsSubpixelThreshold() {
        assertTrue(MapResponsivePolicy.shouldUseCompactAreaPeek(1102, 2.625f))
        assertFalse(MapResponsivePolicy.shouldUseCompactAreaPeek(1103, 2.625f))
        assertFalse(MapResponsivePolicy.shouldUseCompactAreaPeek(630, 1.5f))
    }
}
