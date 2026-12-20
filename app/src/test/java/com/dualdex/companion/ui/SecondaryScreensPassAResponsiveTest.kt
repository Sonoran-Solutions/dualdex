package com.dualdex.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecondaryScreensPassAResponsiveTest {

    private val policy = SecondaryScreensPassAResponsivePolicy

    /** Screen padding on both sides (2 × 16 dp). */
    private val screenPaddingDp = 32f
    /** Screen padding plus one surface card's padding (2 × 16 dp more). */
    private val cardInsetDp = 64f

    private val unmeasured = floatArrayOf(0f, -1f, Float.NaN)

    // --- Shared thresholds -------------------------------------------------------------------

    @Test
    fun touchTargetBudgetsNeverDropBelowFortyEightDp() {
        assertEquals(48, policy.TOUCH_TARGET_DP)
        assertTrue(policy.MIN_SHARED_ACTION_WIDTH_DP >= policy.TOUCH_TARGET_DP)
        assertTrue(policy.TYPE_PICKER_MIN_CELL_WIDTH_DP >= policy.TOUCH_TARGET_DP)
        assertTrue(policy.MIN_SAVE_SLOT_TILE_WIDTH_DP >= policy.TOUCH_TARGET_DP)
        for (scale in floatArrayOf(0f, 0.85f, 1f, 1.3f, 2f, Float.NaN)) {
            assertTrue(policy.typePickerMinCellWidthDp(scale) >= policy.TOUCH_TARGET_DP)
        }
    }

    @Test
    fun fontScaleNeverShrinksALayoutBudget() {
        assertEquals(1f, policy.effectiveFontScale(1f), 0f)
        assertEquals(1.3f, policy.effectiveFontScale(1.3f), 0f)
        assertEquals(1f, policy.effectiveFontScale(0.85f), 0f)
        assertEquals(1f, policy.effectiveFontScale(0f), 0f)
        assertEquals(1f, policy.effectiveFontScale(-1f), 0f)
        assertEquals(1f, policy.effectiveFontScale(Float.NaN), 0f)
        assertEquals(1f, policy.effectiveFontScale(Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun shortPaneThresholdIsExclusiveAtFourHundredTwentyDp() {
        assertTrue(policy.isShortPane(340f))
        assertTrue(policy.isShortPane(419.9f))
        assertFalse(policy.isShortPane(420f))
        assertFalse(policy.isShortPane(800f))
    }

    @Test
    fun unmeasuredPaneIsNeitherShortNorNarrow() {
        for (size in unmeasured) {
            assertFalse(policy.isShortPane(size))
            assertFalse(policy.isNarrowPane(size, 1f))
            assertFalse(policy.isNarrowPane(size, 1.3f))
        }
    }

    @Test
    fun narrowPaneThresholdAccountsForFontScale() {
        assertTrue(policy.isNarrowPane(320f, 1f))
        assertTrue(policy.isNarrowPane(359.9f, 1f))
        assertFalse(policy.isNarrowPane(360f, 1f))
        assertFalse(policy.isNarrowPane(600f, 1f))
        // 400 dp at 1.3× reads like a ~308 dp pane; 480 dp like ~369 dp.
        assertTrue(policy.isNarrowPane(400f, 1.3f))
        assertFalse(policy.isNarrowPane(480f, 1.3f))
        // Small font scales never make a narrow pane count as roomy.
        assertTrue(policy.isNarrowPane(320f, 0.85f))
    }

    @Test
    fun shortPanesUseCompactVerticalScreenPadding() {
        assertEquals(DualDexTheme.Spacing.compact, policy.screenVerticalPaddingDp(340f))
        assertEquals(DualDexTheme.Spacing.section, policy.screenVerticalPaddingDp(420f))
        assertEquals(DualDexTheme.Spacing.section, policy.screenVerticalPaddingDp(800f))
        for (size in unmeasured) {
            assertEquals(DualDexTheme.Spacing.section, policy.screenVerticalPaddingDp(size))
        }
    }

    // --- Action strips (Home and Saves) ------------------------------------------------------

    @Test
    fun threeButtonStripWrapsOnThreeHundredTwentyDpRail() {
        val available = 320f - screenPaddingDp
        assertTrue(policy.shouldWrapActionStrip(available, 1f, 3))
        assertTrue(policy.shouldWrapActionStrip(available, 1.3f, 3))
    }

    @Test
    fun threeButtonStripSharesOneRowOnStandardPhoneWidth() {
        assertFalse(policy.shouldWrapActionStrip(360f - screenPaddingDp, 1f, 3))
        assertFalse(policy.shouldWrapActionStrip(600f - screenPaddingDp, 1f, 3))
        // 1.3× needs 124.8 dp per button; three no longer fit in 328 dp.
        assertTrue(policy.shouldWrapActionStrip(360f - screenPaddingDp, 1.3f, 3))
    }

    @Test
    fun twoButtonStripStaysInOneRowOnRailOutsideCards() {
        val available = 320f - screenPaddingDp
        assertFalse(policy.shouldWrapActionStrip(available, 1f, 2))
        assertFalse(policy.shouldWrapActionStrip(available, 1.3f, 2))
    }

    @Test
    fun twoButtonStripInsideCardWrapsOnRailAtLargeFontScale() {
        val available = 320f - cardInsetDp
        assertFalse(policy.shouldWrapActionStrip(available, 1f, 2))
        assertTrue(policy.shouldWrapActionStrip(available, 1.3f, 2))
    }

    @Test
    fun fourButtonRomActionStripWrapsOnRailAndFitsOnWidePane() {
        assertTrue(policy.shouldWrapActionStrip(320f - cardInsetDp, 1f, 4))
        assertFalse(policy.shouldWrapActionStrip(600f - cardInsetDp, 1f, 4))
    }

    @Test
    fun actionStripWrapThresholdIsExclusiveAtMinimumSharedWidth() {
        // Two buttons and one 8 dp gap: 200 dp gives exactly 96 dp each.
        assertFalse(policy.shouldWrapActionStrip(200f, 1f, 2))
        assertTrue(policy.shouldWrapActionStrip(199f, 1f, 2))
        // Font scales under 1.0 keep the 1.0× budget.
        assertFalse(policy.shouldWrapActionStrip(200f, 0.85f, 2))
    }

    @Test
    fun unmeasuredOrSingleButtonStripNeverWraps() {
        for (size in unmeasured) {
            assertFalse(policy.shouldWrapActionStrip(size, 1f, 3))
            assertFalse(policy.shouldWrapActionStrip(size, 1.3f, 4))
        }
        assertFalse(policy.shouldWrapActionStrip(60f, 1.3f, 1))
        assertFalse(policy.shouldWrapActionStrip(60f, 1.3f, 0))
    }

    @Test
    fun sharedRowAlwaysKeepsTouchSizedButtons() {
        for (count in 2..4) {
            var width = 100f
            while (width <= 1200f) {
                for (scale in floatArrayOf(1f, 1.15f, 1.3f, 2f)) {
                    if (!policy.shouldWrapActionStrip(width, scale, count)) {
                        val cell = (width - policy.ACTION_GAP_DP * (count - 1)) / count
                        assertTrue(
                            "width=$width scale=$scale count=$count cell=$cell",
                            cell >= policy.MIN_SHARED_ACTION_WIDTH_DP && cell >= policy.TOUCH_TARGET_DP
                        )
                    }
                }
                width += 4f
            }
        }
    }

    // --- Home ---------------------------------------------------------------------------------

    @Test
    fun resumeCardGoesSideBySideOnlyOnShortRoomyPanes() {
        assertTrue(policy.useSideBySideResumeCard(700f, 340f, 1f))
        assertTrue(policy.useSideBySideResumeCard(700f, 340f, 1.3f))
        // Short but narrow, or roomy but tall: keep the stacked card.
        assertFalse(policy.useSideBySideResumeCard(320f, 340f, 1f))
        assertFalse(policy.useSideBySideResumeCard(400f, 340f, 1.3f))
        assertFalse(policy.useSideBySideResumeCard(700f, 800f, 1f))
    }

    @Test
    fun resumeCardStaysStackedWhileUnmeasured() {
        for (size in unmeasured) {
            assertFalse(policy.useSideBySideResumeCard(size, 340f, 1f))
            assertFalse(policy.useSideBySideResumeCard(700f, size, 1f))
        }
    }

    @Test
    fun coverThumbnailShrinksOnlyOnNarrowPanes() {
        assertEquals(32, policy.coverThumbSizeDp(320f, 1f))
        assertEquals(32, policy.coverThumbSizeDp(400f, 1.3f))
        assertEquals(40, policy.coverThumbSizeDp(360f, 1f))
        assertEquals(40, policy.coverThumbSizeDp(840f, 1.3f))
        for (size in unmeasured) {
            assertEquals(40, policy.coverThumbSizeDp(size, 1f))
        }
    }

    // --- Saves --------------------------------------------------------------------------------

    @Test
    fun saveSlotsKeepTwoColumnsOnThreeHundredTwentyDpRail() {
        val available = 320f - screenPaddingDp
        assertEquals(2, policy.saveSlotColumns(available, 800f))
        assertEquals(2, policy.saveSlotColumns(available, 340f))
    }

    @Test
    fun saveSlotsNeverExceedTwoColumnsOnTallPanes() {
        assertEquals(2, policy.saveSlotColumns(668f, 800f))
        assertEquals(2, policy.saveSlotColumns(1200f, 420f))
    }

    @Test
    fun saveSlotsUseMoreColumnsOnShortWidePanes() {
        assertEquals(3, policy.saveSlotColumns(428f, 340f))
        assertEquals(4, policy.saveSlotColumns(668f, 340f))
        assertEquals(4, policy.saveSlotColumns(1200f, 340f))
    }

    @Test
    fun saveSlotsFallBackToOneColumnWhenTwoTilesDoNotFit() {
        // Two 132 dp tiles and one 8 dp gap need 272 dp.
        assertEquals(2, policy.saveSlotColumns(272f, 800f))
        assertEquals(1, policy.saveSlotColumns(271f, 800f))
        assertEquals(1, policy.saveSlotColumns(100f, 340f))
    }

    @Test
    fun saveSlotsUseDefaultColumnsWhileUnmeasured() {
        for (size in unmeasured) {
            assertEquals(policy.DEFAULT_SAVE_SLOT_COLUMNS, policy.saveSlotColumns(size, 340f))
            assertEquals(policy.DEFAULT_SAVE_SLOT_COLUMNS, policy.saveSlotColumns(size, 800f))
            // An unmeasured height is not short: the two-column cap stays.
            assertEquals(2, policy.saveSlotColumns(1200f, size))
        }
    }

    @Test
    fun multiColumnSaveSlotTilesAlwaysKeepMinimumWidth() {
        for (height in floatArrayOf(340f, 800f)) {
            var width = 100f
            while (width <= 1400f) {
                val columns = policy.saveSlotColumns(width, height)
                assertTrue(columns >= 1)
                if (columns > 1) {
                    val tile = (width - policy.SAVE_SLOT_GAP_DP * (columns - 1)) / columns
                    assertTrue("width=$width height=$height tile=$tile", tile >= policy.MIN_SAVE_SLOT_TILE_WIDTH_DP)
                }
                width += 4f
            }
        }
    }

    // --- Type Matchups ------------------------------------------------------------------------

    @Test
    fun typePickerUsesThreeColumnsOnThreeHundredTwentyDpRail() {
        val available = 320f - cardInsetDp
        assertEquals(3, policy.typePickerColumns(available, 1f))
        assertEquals(3, policy.typePickerColumns(available, 1.3f))
    }

    @Test
    fun typePickerGrowsToSixColumnsOnWidePanes() {
        assertEquals(4, policy.typePickerColumns(360f - cardInsetDp, 1f))
        assertEquals(5, policy.typePickerColumns(412f - cardInsetDp, 1f))
        assertEquals(6, policy.typePickerColumns(400f, 1f))
        assertEquals(6, policy.typePickerColumns(1000f, 1f))
        assertEquals(6, policy.typePickerColumns(1000f, 1.3f))
    }

    @Test
    fun typePickerNeverDropsBelowTwoColumns() {
        assertEquals(2, policy.typePickerColumns(100f, 1f))
        assertEquals(2, policy.typePickerColumns(320f - cardInsetDp, 2f))
    }

    @Test
    fun typePickerUsesLegacySixColumnsWhileUnmeasured() {
        for (size in unmeasured) {
            assertEquals(policy.TYPE_PICKER_MAX_COLUMNS, policy.typePickerColumns(size, 1f))
            assertEquals(policy.TYPE_PICKER_MAX_COLUMNS, policy.typePickerColumns(size, 1.3f))
        }
    }

    @Test
    fun typePickerCellsStayTouchSizedFromRailWidthUp() {
        var width = 200f
        while (width <= 1200f) {
            for (scale in floatArrayOf(1f, 1.15f, 1.3f, 1.5f, 2f)) {
                val columns = policy.typePickerColumns(width, scale)
                assertTrue(columns in policy.TYPE_PICKER_MIN_COLUMNS..policy.TYPE_PICKER_MAX_COLUMNS)
                val cell = (width - policy.TYPE_PICKER_GAP_DP * (columns - 1)) / columns
                assertTrue("width=$width scale=$scale cell=$cell", cell >= policy.TOUCH_TARGET_DP)
            }
            width += 4f
        }
    }

    @Test
    fun typePickerShowsTheSameEighteenTypesInWholeRowsAtSixColumns() {
        assertEquals(18, policy.TYPE_PICKER_TYPE_COUNT)
        assertEquals(0, policy.TYPE_PICKER_TYPE_COUNT % policy.TYPE_PICKER_MAX_COLUMNS)
    }

    @Test
    fun typePickerMinimumCellScalesWithFontScale() {
        assertEquals(62f, policy.typePickerMinCellWidthDp(1f), 0.001f)
        assertEquals(80.6f, policy.typePickerMinCellWidthDp(1.3f), 0.001f)
        assertEquals(62f, policy.typePickerMinCellWidthDp(0.5f), 0.001f)
    }

    @Test
    fun typePickerCellPixelsNeverOverflowTheGrid() {
        assertEquals(82, policy.typePickerCellWidthPx(256, 4, 3))
        for (available in intArrayOf(256, 511, 672, 1080, 1999)) {
            for (gap in intArrayOf(0, 4, 10, 11)) {
                for (columns in 2..6) {
                    val cell = policy.typePickerCellWidthPx(available, gap, columns)
                    assertTrue(cell > 0)
                    assertTrue(
                        "available=$available gap=$gap columns=$columns cell=$cell",
                        cell * columns + gap * (columns - 1) <= available
                    )
                }
            }
        }
    }

    @Test
    fun typePickerCellPixelsAreUnconstrainedWhileUnmeasured() {
        assertEquals(0, policy.typePickerCellWidthPx(0, 4, 6))
        assertEquals(0, policy.typePickerCellWidthPx(-1, 4, 6))
        assertEquals(0, policy.typePickerCellWidthPx(256, 4, 0))
        // Gaps wider than the grid clamp to zero instead of going negative.
        assertEquals(0, policy.typePickerCellWidthPx(10, 40, 3))
        // A negative gap is treated as no gap.
        assertEquals(100, policy.typePickerCellWidthPx(300, -8, 3))
    }

    @Test
    fun matchupLabelColumnGrowsWithFontScale() {
        assertEquals(68, policy.matchupLabelWidthDp(1f))
        assertEquals(89, policy.matchupLabelWidthDp(1.3f))
        assertEquals(68, policy.matchupLabelWidthDp(0.85f))
        assertEquals(68, policy.matchupLabelWidthDp(0f))
        assertEquals(68, policy.matchupLabelWidthDp(Float.NaN))
    }

    @Test
    fun matchupBadgesKeepRoomBesideLabelOnRailAtLargeFontScale() {
        // Badges wrap inside whatever is left of the card's inner width beside the label column.
        val remaining = 320f - cardInsetDp - policy.matchupLabelWidthDp(1.3f)
        assertTrue(remaining >= 2 * policy.TOUCH_TARGET_DP)
    }
}
