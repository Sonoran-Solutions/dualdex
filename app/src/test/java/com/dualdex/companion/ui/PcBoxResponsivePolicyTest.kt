package com.dualdex.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcBoxResponsivePolicyTest {

    /** Content width in px for a pane of [paneDp], after the screen's 8 dp side padding. */
    private fun contentPx(paneDp: Int, density: Float): Int =
        (paneDp * density).toInt() - 2 * (8 * density).toInt()

    @Test
    fun constantsDescribeAnAuthenticSixByFiveBox() {
        assertEquals(6, PcBoxResponsivePolicy.COLUMNS)
        assertEquals(5, PcBoxResponsivePolicy.ROWS)
        assertEquals(286, PcBoxResponsivePolicy.MIN_GRID_WIDTH_DP)
        assertEquals(298, PcBoxResponsivePolicy.FULL_FIT_GRID_WIDTH_DP)
        assertEquals(314, PcBoxResponsivePolicy.FULL_FIT_CONTENT_WIDTH_DP)
        assertTrue(PcBoxResponsivePolicy.MIN_CELL_WIDTH_DP in 44..48)
        assertEquals(48, PcBoxResponsivePolicy.MIN_CELL_HEIGHT_DP)
    }

    @Test
    fun paneAtThresholdFillsWidthWithoutScrolling() {
        val m = PcBoxResponsivePolicy.resolveGridMetrics(contentPx(314, 1f), 1f)
        assertFalse(m.needsHorizontalScroll)
        assertEquals(298, m.gridWidthPx)
        assertEquals(48, m.cellWidthPx)
    }

    @Test
    fun widerPanesShareTheWholeWidthEvenly() {
        for (pane in intArrayOf(320, 360, 420, 620)) {
            val available = contentPx(pane, 1f)
            val m = PcBoxResponsivePolicy.resolveGridMetrics(available, 1f)
            assertFalse("pane $pane", m.needsHorizontalScroll)
            assertEquals(available, m.gridWidthPx)
            assertEquals((available - 10) / 6, m.cellWidthPx)
            assertTrue(m.cellWidthPx >= 48)
            assertTrue(6 * m.cellWidthPx + 10 <= m.gridWidthPx)
        }
    }

    @Test
    fun panesJustUnderFullFitStillFillWithLegibleCells() {
        for (pane in intArrayOf(302, 308, 313)) {
            val available = contentPx(pane, 1f)
            val m = PcBoxResponsivePolicy.resolveGridMetrics(available, 1f)
            assertFalse("pane $pane", m.needsHorizontalScroll)
            assertEquals(available, m.gridWidthPx)
            assertTrue("pane $pane", m.cellWidthPx in 46..47)
        }
    }

    @Test
    fun narrowPanesKeepSixLegibleColumnsAndScroll() {
        for (pane in intArrayOf(301, 296, 280, 240)) {
            val available = contentPx(pane, 1f)
            val m = PcBoxResponsivePolicy.resolveGridMetrics(available, 1f)
            assertTrue("pane $pane", m.needsHorizontalScroll)
            assertEquals(46, m.cellWidthPx)
            assertEquals(6 * 46 + 5 * 2, m.gridWidthPx)
            assertTrue(m.gridWidthPx > available)
        }
    }

    @Test
    fun fractionalDensitiesKeepCellsInsideTheLegibleBand() {
        for (density in floatArrayOf(0.75f, 1.5f, 2.625f, 2.75f, 3.5f)) {
            val gapPx = (2 * density).toInt()
            val narrow = PcBoxResponsivePolicy.resolveGridMetrics(contentPx(296, density), density)
            assertTrue("density $density", narrow.needsHorizontalScroll)
            val cellDp = narrow.cellWidthPx / density
            assertTrue("density $density cell ${cellDp}dp", cellDp >= 44f && cellDp <= 48f)
            assertEquals(6 * narrow.cellWidthPx + 5 * gapPx, narrow.gridWidthPx)

            val available = contentPx(360, density)
            val wide = PcBoxResponsivePolicy.resolveGridMetrics(available, density)
            assertFalse("density $density", wide.needsHorizontalScroll)
            assertEquals(available, wide.gridWidthPx)
            assertTrue(wide.cellWidthPx / density >= 47.5f)
        }
    }

    @Test
    fun defaultGapMatchesTheScreenCellMarginAtFractionalDensity() {
        val density = 2.75f
        // PcBoxScreenView spaces cells with Context.dp(GAP_DP) = (GAP_DP * density).toInt().
        val screenGapPx = (PcBoxResponsivePolicy.GAP_DP * density).toInt()
        assertEquals(5, screenGapPx)
        assertEquals(screenGapPx, PcBoxResponsivePolicy.defaultGapPx(density))
        for (pane in intArrayOf(296, 360)) {
            val available = contentPx(pane, density)
            val implicit = PcBoxResponsivePolicy.resolveGridMetrics(available, density)
            val explicit = PcBoxResponsivePolicy.resolveGridMetrics(available, density, gapPx = screenGapPx)
            assertEquals("pane $pane", explicit, implicit)
            assertTrue("pane $pane", 6 * implicit.cellWidthPx + 5 * screenGapPx <= implicit.gridWidthPx)
        }
    }

    @Test
    fun degenerateInputsStillReturnAUsableScrollingGrid() {
        val zero = PcBoxResponsivePolicy.resolveGridMetrics(0, 2f)
        assertTrue(zero.needsHorizontalScroll)
        assertEquals(92, zero.cellWidthPx)
        val badDensity = PcBoxResponsivePolicy.resolveGridMetrics(100, 0f)
        assertTrue(badDensity.needsHorizontalScroll)
        assertEquals(46, badDensity.cellWidthPx)
    }
}
