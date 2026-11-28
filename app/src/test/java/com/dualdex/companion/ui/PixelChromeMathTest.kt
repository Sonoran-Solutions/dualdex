package com.dualdex.companion.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for clean-room pixel-grid layout math, HP bar thresholds, 6 slot visual
 * states + active-lead emphasis, staircase corner geometry, and procedural pixel chrome tokens.
 */
class PixelChromeMathTest {

    @Test
    fun gbaPixelSizeClampsToAtLeastOneAcrossDensitiesAndDegenerateInputs() {
        assertEquals(1, PixelChromeMath.gbaPixelSize(0, 2.3f))
        assertEquals(1, PixelChromeMath.gbaPixelSize(-16, 3.0f))
        assertEquals(1, PixelChromeMath.gbaPixelSize(24, 0f))
        assertEquals(1, PixelChromeMath.gbaPixelSize(0f))
        assertEquals(1, PixelChromeMath.gbaPixelSize(-10f))

        // At 16dp @ 2.0x = 32px -> round(32 / 16) = 2
        assertEquals(2, PixelChromeMath.gbaPixelSize(16, 2.0f))
        // At 24dp @ 2.3x = 55.2px -> round(55.2 / 16) = 3
        assertEquals(3, PixelChromeMath.gbaPixelSize(24, 2.3f))
        // At 32dp @ 3.0x = 96px -> round(96 / 16) = 6
        assertEquals(6, PixelChromeMath.gbaPixelSize(32, 3.0f))
    }

    @Test
    fun pixelGridMetricsComputesExactIntegerScaleAcrossThorAndCompactViewports() {
        val baseW = PartySlotModel.MIN_WINDOW_WIDTH + PartySlotModel.PAD * 2 // 84
        val baseH = PartySlotModel.slotViewHeight // 50

        // Thor bottom screen (1240x1080): 3x2 grid cells (~407x260 per cell).
        val thor3x2 = PixelGridMetrics.computeCellMetrics(cellW = 407, cellH = 260, baseW = baseW, baseH = baseH)
        assertEquals(4, thor3x2.scale) // floor(min(407/84, 260/50)) = floor(min(4.84, 5.2)) = 4
        assertTrue(thor3x2.pixelWidth <= 407)
        assertTrue(thor3x2.pixelHeight <= 260)
        assertTrue("Extra width becomes extra GBA columns instead of letterboxing", thor3x2.extraCols > 0)
        assertTrue("Extra height becomes extra GBA rows instead of letterboxing", thor3x2.extraRows > 0)

        // Compact phone cell (180x110).
        val compact = PixelGridMetrics.computeCellMetrics(cellW = 180, cellH = 110, baseW = baseW, baseH = baseH)
        assertEquals(2, compact.scale)
        assertEquals(90, compact.logicalWidth)
        assertEquals(6, compact.extraCols)
        assertEquals(55, compact.logicalHeight)
        assertEquals(5, compact.extraRows)
    }

    @Test
    fun pixelGridMetricsHandlesDegenerateZeroAndNegativeDimensionsSafely() {
        val baseW = PartySlotModel.MIN_WINDOW_WIDTH + PartySlotModel.PAD * 2
        val baseH = PartySlotModel.slotViewHeight

        for (w in intArrayOf(-100, 0, 1, 40)) {
            for (h in intArrayOf(-50, 0, 1, 20)) {
                val m = PixelGridMetrics.computeCellMetrics(cellW = w, cellH = h, baseW = baseW, baseH = baseH)
                assertTrue("scale >= 1 for ${w}x$h", m.scale >= 1)
                assertTrue("logicalWidth >= baseW for ${w}x$h", m.logicalWidth >= baseW)
                assertTrue("logicalHeight >= baseH for ${w}x$h", m.logicalHeight >= baseH)
            }
        }
        val zeroBase = PixelGridMetrics.computeCellMetrics(cellW = 300, cellH = 200, baseW = 0, baseH = -5)
        assertTrue(zeroBase.scale >= 1)
        assertEquals(300, zeroBase.logicalWidth)
        assertEquals(200, zeroBase.logicalHeight)
    }

    @Test
    fun stretchToFillWidensHpBarTrackWithExtraColumns() {
        val tight = PartySlotModel.chooseGrid(width = 1000, maxHeight = 260, gapPx = 12)
        val wide = PartySlotModel.chooseGrid(width = 1240, maxHeight = 260, gapPx = 12)
        assertEquals(tight.scale, wide.scale)
        val tightTrackW = tight.windowWidth - 23
        val wideTrackW = wide.windowWidth - 23
        assertTrue("Wider cell at same scale should give wider logical HP track ($wideTrackW vs $tightTrackW)", wideTrackW > tightTrackW)

        val thor = PartySlotModel.chooseGrid(width = 1240, maxHeight = 1080, gapPx = 12)
        assertTrue("Thor cell should stretch beyond MIN_WINDOW_WIDTH (${thor.windowWidth})", thor.windowWidth > PartySlotModel.MIN_WINDOW_WIDTH)
        val metrics = PartySlotModel.cellMetrics(thor)
        assertEquals(thor.scale, metrics.scale)
        assertTrue(metrics.pixelWidth <= thor.cellWidth)

        val dist = PixelGridMetrics.distributeExtraPixels(extra = 11, buckets = 3)
        assertArrayEquals(intArrayOf(4, 4, 3), dist)
        assertEquals(11, dist.sum())
    }

    @Test
    fun hpBarThresholdsAndMinimumOneFilledPixelInvariantHold() {
        assertEquals(HpBarLevel.GREEN, PixelHpBarMath.levelFor(100, 100))
        assertEquals(HpBarLevel.GREEN, PixelHpBarMath.levelFor(53, 100))
        assertEquals(HpBarLevel.YELLOW, PixelHpBarMath.levelFor(50, 100))
        assertEquals(HpBarLevel.YELLOW, PixelHpBarMath.levelFor(21, 100))
        assertEquals(HpBarLevel.RED, PixelHpBarMath.levelFor(20, 100))
        assertEquals(HpBarLevel.RED, PixelHpBarMath.levelFor(1, 500))
        assertEquals(HpBarLevel.EMPTY, PixelHpBarMath.levelFor(0, 500))

        // 1 HP out of 500 must still draw >= 1 filled pixel on any positive track width.
        assertEquals(1, PixelHpBarMath.scaledFillPixels(currentHp = 1, maxHp = 500, trackWidthPixels = 48))
        assertEquals(0, PixelHpBarMath.scaledFillPixels(currentHp = 0, maxHp = 500, trackWidthPixels = 48))
        assertEquals(0, PixelHpBarMath.scaledFillPixels(currentHp = 10, maxHp = 50, trackWidthPixels = 0))

        val greenColors = PixelHpBarMath.colorsFor(HpBarLevel.GREEN)
        val yellowColors = PixelHpBarMath.colorsFor(HpBarLevel.YELLOW)
        val redColors = PixelHpBarMath.colorsFor(HpBarLevel.RED)
        val emptyColors = PixelHpBarMath.colorsFor(HpBarLevel.EMPTY)
        assertNotEquals(greenColors.main, yellowColors.main)
        assertNotEquals(yellowColors.main, redColors.main)
        assertEquals(emptyColors.emptyTrack, emptyColors.main)
    }

    @Test
    fun allSixPartySlotVisualStatesAndActiveLeadMapCleanly() {
        fun mk(hp: Int = 50, max: Int = 50, egg: Boolean = false, selected: Boolean = false, lead: Boolean = false) =
            PartySlotState(
                name = "Gardevoir",
                level = 42,
                currentHp = hp,
                maxHp = max,
                status = null,
                gender = '♀',
                shiny = false,
                isEgg = egg,
                selected = selected,
                isFallenNuzlocke = false,
                isActiveLead = lead
            )

        assertEquals(PartySlotVisualState.NORMAL, mk().visualState)
        assertEquals(PartySlotVisualState.SELECTED, mk(selected = true, lead = true).visualState)
        assertEquals(PartySlotVisualState.FAINTED, mk(hp = 0).visualState)
        assertEquals(PartySlotVisualState.SELECTED_FAINTED, mk(hp = 0, selected = true).visualState)
        assertEquals(PartySlotVisualState.NO_HP_NORMAL, mk(hp = 0, egg = true).visualState)
        assertEquals(PartySlotVisualState.NO_HP_NORMAL, PartySlotModel.visualStateFor(null))
        assertEquals(PartySlotVisualState.NO_HP_SELECTED, mk(hp = 0, egg = true, selected = true).visualState)
        assertTrue(mk(lead = true).isActiveLead)
        assertFalse(mk(lead = false).isActiveLead)
    }

    @Test
    fun staircaseCornersAreSymmetricAndMonotonicAcrossHeights() {
        val outer = PixelStaircaseFrame.DEFAULT_OUTER_CORNER
        for (h in 4..64) {
            assertTrue("h=$h should be symmetric and monotonic", PixelStaircaseFrame.isSymmetricAndMonotonic(h, outer))
            assertEquals(2, PixelStaircaseFrame.rowInset(0, h, outer))
            assertEquals(1, PixelStaircaseFrame.rowInset(1, h, outer))
            val expectedMidInset = if (h >= outer.size * 2 + 1) 0 else 1
            assertEquals(expectedMidInset, PixelStaircaseFrame.rowInset(h / 2, h, outer))
            assertEquals(2, PixelStaircaseFrame.rowInset(h - 1, h, outer))
        }
        assertEquals(0, PixelStaircaseFrame.rowWidth(0, totalCols = 4, totalRows = 10, cornerSteps = outer))
        assertEquals(76, PixelStaircaseFrame.rowWidth(0, totalCols = 80, totalRows = 46, cornerSteps = outer))
        assertEquals(80, PixelStaircaseFrame.rowWidth(23, totalCols = 80, totalRows = 46, cornerSteps = outer))

        assertArrayEquals(intArrayOf(1), PixelStaircaseFrame.innerCornerSteps(outer, insetPixels = 1))
        assertArrayEquals(IntArray(0), PixelStaircaseFrame.innerCornerSteps(outer, insetPixels = 2))
    }

    @Test
    fun pokeBallMatricesAndStatusStylesAreWellFormed() {
        assertEquals(PixelPokeBallArt.SIZE, PixelPokeBallArt.MATRIX_12.size)
        assertEquals(PixelPokeBallArt.SIZE, PixelPokeBallArt.MATRIX_OPEN_12.size)
        assertTrue(PixelPokeBallArt.MATRIX_12.all { it.length == PixelPokeBallArt.SIZE })
        assertTrue(PixelPokeBallArt.MATRIX_OPEN_12.all { it.length == PixelPokeBallArt.SIZE })
        assertNotEquals(PixelPokeBallArt.MATRIX_12, PixelPokeBallArt.MATRIX_OPEN_12)

        assertEquals(PixelPokeBallArt.COMPACT_SIZE, PixelPokeBallArt.MATRIX_7_CLOSED.size)
        assertEquals(PixelPokeBallArt.COMPACT_SIZE, PixelPokeBallArt.MATRIX_7_OPEN.size)
        assertTrue(PixelPokeBallArt.MATRIX_7_CLOSED.all { it.length == PixelPokeBallArt.COMPACT_SIZE })
        assertTrue(PixelPokeBallArt.MATRIX_7_OPEN.all { it.length == PixelPokeBallArt.COMPACT_SIZE })
        assertNotEquals(PixelPokeBallArt.MATRIX_7_CLOSED, PixelPokeBallArt.MATRIX_7_OPEN)

        assertNotEquals(
            PixelPokeBallArt.colorForChar('r', PixelBallState.CLOSED),
            PixelPokeBallArt.colorForChar('r', PixelBallState.MUTED)
        )

        for (code in listOf("PSN", "TOX", "PAR", "SLP", "FRZ", "BRN", "FNT", "???")) {
            val style = PixelStatusPalette.forLabel(code)
            assertEquals(code, style.code)
            assertTrue(style.fullName.isNotBlank())
            assertNotEquals(style.fillColor, style.textColor)
        }
    }
}
