package com.dualdex.companion.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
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
        assertEquals(PixelPokeBallArt.TRANSPARENT, PixelPokeBallArt.colorForChar('.', PixelBallState.CLOSED))
        assertEquals(PixelPokeBallArt.TRANSPARENT, PixelPokeBallArt.colorForChar('.', PixelBallState.OPEN))
        assertEquals(PixelPokeBallArt.TRANSPARENT, PixelPokeBallArt.colorForChar('.', PixelBallState.MUTED))

        for (code in listOf("PSN", "TOX", "PAR", "SLP", "FRZ", "BRN", "FNT", "???")) {
            val style = PixelStatusPalette.forLabel(code)
            assertEquals(code, style.code)
            assertTrue(style.fullName.isNotBlank())
            assertNotEquals(style.fillColor, style.textColor)
        }
    }

    @Test
    fun staircasePhysicalSpansAtOddHeightNeverDropMiddleRow() {
        val outer = PixelStaircaseFrame.DEFAULT_OUTER_CORNER
        val width = 20
        val height = 7
        val px = 2

        val expectedSpans = intArrayOf(12, 12, 16, 16, 16, 12, 12)
        val actualSpans = IntArray(height) { y ->
            PixelStaircaseFrame.physicalRowSpan(y, width, height, px, outer)
        }
        assertArrayEquals(expectedSpans, actualSpans)

        // Rasterize forEachStaircaseSpan onto a 20x7 grid and verify exact row widths with zero overlap.
        val rowCounts = IntArray(height)
        val rowWidths = IntArray(height)
        PixelStaircaseFrame.forEachStaircaseSpan(0, 0, width, height, px, outer) { l, t, r, b ->
            assertTrue("non-empty span [$l,$t,$r,$b)", r > l && b > t)
            for (y in t until b) {
                rowCounts[y]++
                rowWidths[y] += (r - l)
            }
        }
        assertArrayEquals(IntArray(height) { 1 }, rowCounts)
        assertArrayEquals(expectedSpans, rowWidths)
    }

    @Test
    fun pureRasterEmittersNeverPaintOutsideBoundsEvenForTinyBounds() {
        val pad = 4
        val sentinel = 0x13572468
        val frameSpec = PixelFrameSpec(
            layers = listOf(
                PixelFrameLayer(0xFF071E26.toInt(), 1),
                PixelFrameLayer(0xFF2A6572.toInt(), 1)
            ),
            fillColor = 0xFF0D3541.toInt(),
            topBandColor = 0xFF15505C.toInt(),
            splitRowPixels = 10,
            highlightColor = 0xFF397D8C.toInt(),
            shadowColor = 0xFF062029.toInt(),
            cornerSteps = PixelStaircaseFrame.DEFAULT_OUTER_CORNER
        )

        val cases = listOf(0 to 0, 1 to 1, 2 to 2, 3 to 3, 20 to 7, 25 to 25)
        for ((w, h) in cases) {
            val canvasW = w + pad * 2
            val canvasH = h + pad * 2
            val bLeft = pad
            val bTop = pad
            val bRight = pad + w
            val bBottom = pad + h

            fun checkEmitter(label: String, run: ((Int, Int, Int, Int, Int) -> Unit) -> Unit) {
                val grid = IntArray(canvasW * canvasH) { sentinel }
                run { l, t, r, b, color ->
                    assertTrue("$label (${w}x$h): empty rect [$l,$t,$r,$b)", r > l && b > t)
                    assertTrue("$label (${w}x$h): left $l < $bLeft", l >= bLeft)
                    assertTrue("$label (${w}x$h): top $t < $bTop", t >= bTop)
                    assertTrue("$label (${w}x$h): right $r > $bRight", r <= bRight)
                    assertTrue("$label (${w}x$h): bottom $b > $bBottom", b <= bBottom)
                    for (y in t until b) for (x in l until r) {
                        grid[y * canvasW + x] = color
                    }
                }
                for (y in 0 until canvasH) for (x in 0 until canvasW) {
                    if (x !in bLeft until bRight || y !in bTop until bBottom) {
                        assertEquals("$label (${w}x$h) overwrote sentinel at ($x,$y)", sentinel, grid[y * canvasW + x])
                    }
                }
            }

            checkEmitter("staircase") { emit ->
                PixelStaircaseFrame.forEachStaircaseSpan(bLeft, bTop, bRight, bBottom, 2, PixelStaircaseFrame.DEFAULT_OUTER_CORNER) { l, t, r, b ->
                    emit(l, t, r, b, 0xFF112233.toInt())
                }
            }
            checkEmitter("frame") { emit ->
                PixelStaircaseFrame.forEachFrameRect(bLeft, bTop, bRight, bBottom, 2, frameSpec) { l, t, r, b, c ->
                    emit(l, t, r, b, c)
                }
            }
            checkEmitter("hpBarWithLabel") { emit ->
                PixelHpBarMath.forEachRect(bLeft, bTop, bRight, bBottom, 2, true, 50, 100) { l, t, r, b, c ->
                    emit(l, t, r, b, c)
                }
            }
            checkEmitter("hpBarNoLabel") { emit ->
                PixelHpBarMath.forEachRect(bLeft, bTop, bRight, bBottom, 2, false, 50, 100) { l, t, r, b, c ->
                    emit(l, t, r, b, c)
                }
            }
            checkEmitter("pokeBall12") { emit ->
                PixelPokeBallArt.forEachScaledRect(bLeft, bTop, bRight, bBottom, PixelBallState.OPEN, false) { l, t, r, b, c ->
                    emit(l, t, r, b, c)
                }
            }
            checkEmitter("pokeBall7") { emit ->
                PixelPokeBallArt.forEachScaledRect(bLeft, bTop, bRight, bBottom, PixelBallState.CLOSED, true) { l, t, r, b, c ->
                    emit(l, t, r, b, c)
                }
            }
        }
    }

    @Test
    fun cachedPaletteObjectsAndAlphaMultiplicationAvoidAllocationsAndPreserveRgb() {
        assertSame(PixelHpBarMath.colorsFor(HpBarLevel.GREEN), PixelHpBarMath.colorsFor(HpBarLevel.GREEN))
        assertSame(PixelHpBarMath.colorsFor(HpBarLevel.YELLOW), PixelHpBarMath.colorsFor(HpBarLevel.YELLOW))
        assertSame(PixelHpBarMath.colorsFor(HpBarLevel.RED), PixelHpBarMath.colorsFor(HpBarLevel.RED))
        assertSame(PixelHpBarMath.colorsFor(HpBarLevel.EMPTY), PixelHpBarMath.colorsFor(HpBarLevel.EMPTY))
        assertSame(PixelStaircaseFrame.NO_CORNER, PixelStaircaseFrame.innerCornerSteps(PixelStaircaseFrame.DEFAULT_OUTER_CORNER, 2))

        val opaque = 0xFF123456.toInt()
        val semi = 0x80123456.toInt()
        assertEquals(0, PixelChromeMath.applyDrawableAlpha(opaque, 0))
        assertEquals(0, PixelChromeMath.applyDrawableAlpha(opaque, -10))
        assertEquals(opaque, PixelChromeMath.applyDrawableAlpha(opaque, 255))
        assertEquals(semi, PixelChromeMath.applyDrawableAlpha(semi, 255))
        assertEquals(opaque, PixelChromeMath.applyDrawableAlpha(opaque, 300))

        val halfOpaque = PixelChromeMath.applyDrawableAlpha(opaque, 128)
        assertEquals(0x80, halfOpaque ushr 24)
        assertEquals(0x123456, halfOpaque and 0x00FFFFFF)

        val halfSemi = PixelChromeMath.applyDrawableAlpha(semi, 128)
        assertEquals(0x40, halfSemi ushr 24)
        assertEquals(0x123456, halfSemi and 0x00FFFFFF)
    }
}
