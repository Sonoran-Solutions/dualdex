package com.dualdex.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecondaryScreensPassBResponsiveTest {
    private val policy = SecondaryScreensPassBResponsivePolicy

    private val tabStrips = listOf(
        4 to policy.POKEDEX_FILTER_MIN_TAB_WIDTH_DP,
        5 to policy.BAG_POCKET_MIN_TAB_WIDTH_DP,
        4 to policy.GUIDE_PAGE_MIN_TAB_WIDTH_DP
    )

    // --- Pane measurement guards ---

    @Test
    fun paneDpConvertsPixelsAndTreatsUnmeasuredAsZero() {
        assertEquals(320f, policy.paneDp(640, 2f), 0.001f)
        assertEquals(340f, policy.paneDp(340, 1f), 0.001f)
        assertEquals(320f, policy.paneDp(840, 2.625f), 0.001f)
        assertEquals(0f, policy.paneDp(0, 2f), 0f)
        assertEquals(0f, policy.paneDp(-1, 2f), 0f)
        assertEquals(0f, policy.paneDp(640, 0f), 0f)
        assertEquals(0f, policy.paneDp(640, -1f), 0f)
        assertEquals(0f, policy.paneDp(640, Float.NaN), 0f)
    }

    @Test
    fun fontScaleIsClampedToTheSupportedBand() {
        assertEquals(1f, policy.normalizedFontScale(1f), 0f)
        assertEquals(1.3f, policy.normalizedFontScale(1.3f), 0f)
        assertEquals(2f, policy.normalizedFontScale(2f), 0f)
        assertEquals(1f, policy.normalizedFontScale(0.85f), 0f)
        assertEquals(1f, policy.normalizedFontScale(0f), 0f)
        assertEquals(1f, policy.normalizedFontScale(-1f), 0f)
        assertEquals(1f, policy.normalizedFontScale(Float.NaN), 0f)
        assertEquals(2f, policy.normalizedFontScale(3.5f), 0f)
        assertEquals(2f, policy.normalizedFontScale(Float.POSITIVE_INFINITY), 0f)
    }

    @Test
    fun effectiveWidthDividesByFontScaleAndStaysZeroWhileUnmeasured() {
        assertEquals(320f, policy.effectiveWidthDp(320f, 1f), 0.001f)
        assertEquals(246.15f, policy.effectiveWidthDp(320f, 1.3f), 0.01f)
        assertEquals(400f, policy.effectiveWidthDp(400f, 0.85f), 0.001f)
        assertEquals(0f, policy.effectiveWidthDp(0f, 1.3f), 0f)
        assertEquals(0f, policy.effectiveWidthDp(-1f, 1.3f), 0f)
        assertEquals(0f, policy.effectiveWidthDp(Float.NaN, 1.3f), 0f)
    }

    // --- 320 dp narrow rails ---

    @Test
    fun narrowRailIsExclusiveAtThreeHundredSixtyDp() {
        assertTrue(policy.isNarrowRail(320f))
        assertTrue(policy.isNarrowRail(359.9f))
        assertFalse(policy.isNarrowRail(360f))
        assertFalse(policy.isNarrowRail(411f))
        assertFalse(policy.isNarrowRail(840f))
    }

    @Test
    fun largeFontScaleMakesAStandardPaneBehaveLikeANarrowRail() {
        assertFalse(policy.isNarrowRail(411f, 1f))
        assertTrue(policy.isNarrowRail(411f, 1.3f))
        assertTrue(policy.isNarrowRail(320f, 1.3f))
        assertFalse(policy.isNarrowRail(600f, 1.3f))
        // 468 / 1.3 == 360: the boundary stays exclusive after scaling.
        assertFalse(policy.isNarrowRail(470f, 1.3f))
        assertTrue(policy.isNarrowRail(466f, 1.3f))
        // Small font scales never widen the pane's budget.
        assertTrue(policy.isNarrowRail(340f, 0.85f))
    }

    @Test
    fun unmeasuredWidthIsNeverNarrow() {
        for (width in floatArrayOf(0f, -1f, Float.NaN)) {
            for (scale in floatArrayOf(1f, 1.3f, 2f)) {
                assertFalse(policy.isNarrowRail(width, scale))
                assertFalse(policy.shouldStackHeaderActions(width, scale))
                assertFalse(policy.shouldStackGuideCardPills(width, scale))
                assertFalse(policy.shouldStackBattleRowBadges(width, scale))
                for ((count, minWidth) in tabStrips) {
                    assertFalse(policy.shouldWrapTabs(width, scale, count, minWidth))
                }
            }
        }
    }

    // --- 340 dp short panes ---

    @Test
    fun shortPaneIsExclusiveAtFourHundredTwentyDp() {
        assertTrue(policy.isShortPane(340f))
        assertTrue(policy.isShortPane(419.9f))
        assertFalse(policy.isShortPane(420f))
        assertFalse(policy.isShortPane(700f))
        assertEquals(BattleConsoleResponsivePolicy.SHORT_VIEWPORT_MAX_HEIGHT_DP, policy.SHORT_PANE_MAX_HEIGHT_DP, 0f)
    }

    @Test
    fun shortPanesScrollTheHeaderControlsAndTallPanesPinThem() {
        assertTrue(policy.shouldScrollHeaderControls(340f))
        assertTrue(policy.shouldScrollHeaderControls(200f))
        assertFalse(policy.shouldScrollHeaderControls(420f))
        assertFalse(policy.shouldScrollHeaderControls(800f))
    }

    @Test
    fun largeFontScalesScrollTheHeaderControlsOnTallerPanes() {
        // 420–520 dp at 1.3× is under 420 dp in 1.0× text units (520 / 1.3 == 400).
        assertTrue(policy.shouldScrollHeaderControls(420f, 1.3f))
        assertTrue(policy.shouldScrollHeaderControls(480f, 1.3f))
        assertTrue(policy.shouldScrollHeaderControls(520f, 1.3f))
        assertTrue(policy.shouldScrollHeaderControls(545f, 1.3f))
        // 546 / 1.3 == 420: the bound stays exclusive.
        assertFalse(policy.shouldScrollHeaderControls(546f, 1.3f))
        assertFalse(policy.shouldScrollHeaderControls(800f, 1.3f))
    }

    @Test
    fun defaultAndSubunitFontScalesKeepTheUnscaledShortPaneBound() {
        assertFalse(policy.shouldScrollHeaderControls(420f, 1.0f))
        assertTrue(policy.shouldScrollHeaderControls(419.9f, 1.0f))
        // Below 1.0× (and NaN) clamps to 1.0×, so small fonts never pin controls on a short pane.
        assertTrue(policy.shouldScrollHeaderControls(419.9f, 0.85f))
        assertFalse(policy.shouldScrollHeaderControls(420f, 0.85f))
        assertFalse(policy.shouldScrollHeaderControls(420f, Float.NaN))
        // Above 2.0× clamps to 2.0×.
        assertTrue(policy.shouldScrollHeaderControls(839f, 3f))
        assertFalse(policy.shouldScrollHeaderControls(840f, 3f))
    }

    @Test
    fun unmeasuredHeightIsNeverShort() {
        for (height in floatArrayOf(0f, -1f, Float.NaN)) {
            assertFalse(policy.isShortPane(height))
            assertFalse(policy.shouldScrollHeaderControls(height))
            for (scale in floatArrayOf(1.3f, 2f, 0.85f, Float.NaN)) {
                assertFalse(policy.shouldScrollHeaderControls(height, scale))
            }
        }
    }

    // --- Tab and chip strips ---

    @Test
    fun everyTabStripWrapsOnAThreeHundredTwentyDpRail() {
        for ((count, minWidth) in tabStrips) {
            assertTrue(policy.shouldWrapTabs(320f, 1f, count, minWidth))
            assertTrue(policy.shouldWrapTabs(320f, 1.3f, count, minWidth))
        }
    }

    @Test
    fun everyTabStripSharesOneRowOnStandardAndWidePanes() {
        for ((count, minWidth) in tabStrips) {
            assertFalse(policy.shouldWrapTabs(411f, 1f, count, minWidth))
            assertFalse(policy.shouldWrapTabs(600f, 1.3f, count, minWidth))
            assertFalse(policy.shouldWrapTabs(840f, 1f, count, minWidth))
        }
    }

    @Test
    fun tabWrapThresholdIsExclusiveAtCountTimesMinimumWidth() {
        assertEquals(336, 4 * policy.POKEDEX_FILTER_MIN_TAB_WIDTH_DP)
        assertTrue(policy.shouldWrapTabs(335.9f, 1f, 4, policy.POKEDEX_FILTER_MIN_TAB_WIDTH_DP))
        assertFalse(policy.shouldWrapTabs(336f, 1f, 4, policy.POKEDEX_FILTER_MIN_TAB_WIDTH_DP))
        assertEquals(400, 5 * policy.BAG_POCKET_MIN_TAB_WIDTH_DP)
        assertTrue(policy.shouldWrapTabs(399.9f, 1f, 5, policy.BAG_POCKET_MIN_TAB_WIDTH_DP))
        assertFalse(policy.shouldWrapTabs(400f, 1f, 5, policy.BAG_POCKET_MIN_TAB_WIDTH_DP))
        assertEquals(400, 4 * policy.GUIDE_PAGE_MIN_TAB_WIDTH_DP)
        assertTrue(policy.shouldWrapTabs(399.9f, 1f, 4, policy.GUIDE_PAGE_MIN_TAB_WIDTH_DP))
        assertFalse(policy.shouldWrapTabs(400f, 1f, 4, policy.GUIDE_PAGE_MIN_TAB_WIDTH_DP))
    }

    @Test
    fun largeFontScaleWrapsTabsOnAPaneThatFitsThemAtDefaultScale() {
        for ((count, minWidth) in tabStrips) {
            assertFalse(policy.shouldWrapTabs(411f, 1f, count, minWidth))
            assertTrue(policy.shouldWrapTabs(411f, 1.3f, count, minWidth))
        }
    }

    @Test
    fun degenerateTabStripsNeverWrap() {
        assertFalse(policy.shouldWrapTabs(320f, 1f, 0, 84))
        assertFalse(policy.shouldWrapTabs(320f, 1f, -1, 84))
        assertFalse(policy.shouldWrapTabs(320f, 1f, 4, 0))
        assertFalse(policy.shouldWrapTabs(320f, 1f, 4, -8))
    }

    @Test
    fun equalWidthCellsAreAtLeastATouchTargetWideWheneverTabsShareARow() {
        // If the strip does not wrap, each cell gets at least the per-screen minimum, which is
        // itself above the 48 dp touch target.
        for ((_, minWidth) in tabStrips) {
            assertTrue(minWidth >= policy.TOUCH_TARGET_DP)
        }
    }

    @Test
    fun wrappedTabsGetRoomierSidePadding() {
        assertEquals(DualDexTheme.Spacing.tight, policy.tabHorizontalPaddingDp(false))
        assertEquals(DualDexTheme.Spacing.compact, policy.tabHorizontalPaddingDp(true))
    }

    // --- Row and chip stacking ---

    @Test
    fun narrowRailsStackHeaderActionsGuidePillsAndBattleRowBadges() {
        assertTrue(policy.shouldStackHeaderActions(320f, 1f))
        assertTrue(policy.shouldStackGuideCardPills(320f, 1f))
        assertTrue(policy.shouldStackBattleRowBadges(320f, 1f))
        assertTrue(policy.shouldStackHeaderActions(320f, 1.3f))
        assertTrue(policy.shouldStackGuideCardPills(320f, 1.3f))
        assertTrue(policy.shouldStackBattleRowBadges(320f, 1.3f))
    }

    @Test
    fun standardAndWidePanesKeepTheInlineRows() {
        for (width in floatArrayOf(360f, 411f, 600f, 840f)) {
            assertFalse(policy.shouldStackHeaderActions(width, 1f))
            assertFalse(policy.shouldStackGuideCardPills(width, 1f))
            assertFalse(policy.shouldStackBattleRowBadges(width, 1f))
        }
        assertFalse(policy.shouldStackBattleRowBadges(600f, 1.3f))
    }

    @Test
    fun stackingFollowsTheFontScaledNarrowRailBoundary() {
        for (width in floatArrayOf(200f, 320f, 359f, 360f, 411f, 467f, 469f, 700f)) {
            for (scale in floatArrayOf(1f, 1.15f, 1.3f, 2f)) {
                val narrow = policy.isNarrowRail(width, scale)
                assertEquals(narrow, policy.shouldStackHeaderActions(width, scale))
                assertEquals(narrow, policy.shouldStackGuideCardPills(width, scale))
                assertEquals(narrow, policy.shouldStackBattleRowBadges(width, scale))
            }
        }
    }

    @Test
    fun stackedSwitchRowsLetTheOffenseSummaryWrapOnce() {
        assertEquals(1, policy.switchOffenseMaxLines(false))
        assertEquals(2, policy.switchOffenseMaxLines(true))
    }

    // --- Font-scaled columns ---

    @Test
    fun fixedTextColumnsGrowWithTheFontScaleAndRoundUp() {
        assertEquals(34, policy.fontScaledDp(policy.POKEDEX_STAT_LABEL_WIDTH_DP, 1f))
        assertEquals(45, policy.fontScaledDp(policy.POKEDEX_STAT_LABEL_WIDTH_DP, 1.3f))
        assertEquals(32, policy.fontScaledDp(policy.POKEDEX_STAT_VALUE_WIDTH_DP, 1f))
        assertEquals(48, policy.fontScaledDp(policy.POKEDEX_STAT_VALUE_WIDTH_DP, 1.5f))
        assertEquals(46, policy.fontScaledDp(policy.POKEDEX_DEX_NUMBER_WIDTH_DP, 1f))
        assertEquals(60, policy.fontScaledDp(policy.POKEDEX_DEX_NUMBER_WIDTH_DP, 1.3f))
        assertEquals(58, policy.fontScaledDp(policy.TRAINER_BADGE_CHIP_MIN_WIDTH_DP, 1f))
        assertEquals(116, policy.fontScaledDp(policy.TRAINER_BADGE_CHIP_MIN_WIDTH_DP, 2f))
    }

    @Test
    fun fontScaledColumnsNeverShrinkBelowTheirBaseOrGoNegative() {
        assertEquals(34, policy.fontScaledDp(34, 0.85f))
        assertEquals(34, policy.fontScaledDp(34, 0f))
        assertEquals(34, policy.fontScaledDp(34, Float.NaN))
        assertEquals(68, policy.fontScaledDp(34, 5f))
        assertEquals(0, policy.fontScaledDp(0, 1.3f))
        assertEquals(0, policy.fontScaledDp(-4, 1.3f))
    }

    @Test
    fun pokedexStatColumnsLeaveRoomForTheBarOnANarrowRailAtLargeFont() {
        // 320 dp rail minus 8 dp screen padding and 12 dp card padding on each side.
        val cardInnerDp = 320 - 2 * DualDexTheme.Spacing.compact - 2 * DualDexTheme.Spacing.standard
        val columnsDp = policy.fontScaledDp(policy.POKEDEX_STAT_LABEL_WIDTH_DP, 1.3f) +
            policy.fontScaledDp(policy.POKEDEX_STAT_VALUE_WIDTH_DP, 1.3f) + DualDexTheme.Spacing.compact
        assertTrue(cardInnerDp - columnsDp >= 160)
    }

    // --- 48 dp touch targets ---

    @Test
    fun touchTargetIsFortyEightDpAndMatchesTheTheme() {
        assertEquals(48, policy.TOUCH_TARGET_DP)
        assertEquals(DualDexTheme.Spacing.touchTarget, policy.TOUCH_TARGET_DP)
    }

    @Test
    fun touchTargetFloorNeverGoesBelowFortyEightDp() {
        for (requested in intArrayOf(Int.MIN_VALUE, -1, 0, 1, 32, 47, 48)) {
            assertEquals(48, policy.touchTargetDp(requested))
        }
        assertEquals(49, policy.touchTargetDp(49))
        assertEquals(64, policy.touchTargetDp(64))
        assertEquals(Int.MAX_VALUE, policy.touchTargetDp(Int.MAX_VALUE))
    }
}
