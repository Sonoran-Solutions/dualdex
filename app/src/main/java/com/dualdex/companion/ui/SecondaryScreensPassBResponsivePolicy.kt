package com.dualdex.companion.ui

/**
 * Pure sizing decisions for the Pokédex, Bag/Trainer and Guide screens and for the Battle
 * console's party and Best Switch rows on 320 dp side rails, 340 dp bottom panes and large font
 * scales (plan §5.2).
 *
 * Widths are compared after dividing by the font scale: text grows with the scale while the pane
 * does not, so a 400 dp pane at 1.3× has the same room for labels as a 307 dp pane at 1.0×.
 * A zero, negative or NaN size is "not measured yet" and never selects a narrow or short layout.
 */
internal object SecondaryScreensPassBResponsivePolicy {
    const val TOUCH_TARGET_DP = DualDexTheme.Spacing.touchTarget
    /** Exclusive: panes at or above this font-scale-adjusted width keep the standard layout. */
    const val NARROW_RAIL_MAX_WIDTH_DP = 360f
    /** Exclusive; the same short-pane bound as the Map and Battle screens. */
    const val SHORT_PANE_MAX_HEIGHT_DP = 420f
    /** Font scales outside 1.0..2.0 are clamped so a bogus configuration cannot flip every layout. */
    const val MIN_FONT_SCALE = 1f
    const val MAX_FONT_SCALE = 2f

    /** Narrowest equal-width tab that still shows its longest label on one line at 1.0×. */
    const val POKEDEX_FILTER_MIN_TAB_WIDTH_DP = 84
    const val BAG_POCKET_MIN_TAB_WIDTH_DP = 80
    const val GUIDE_PAGE_MIN_TAB_WIDTH_DP = 100

    /** Pokédex column widths at 1.0×; scale them with [fontScaledDp]. */
    const val POKEDEX_STAT_LABEL_WIDTH_DP = 34
    const val POKEDEX_STAT_VALUE_WIDTH_DP = 32
    const val POKEDEX_DEX_NUMBER_WIDTH_DP = 46
    const val TRAINER_BADGE_CHIP_MIN_WIDTH_DP = 58

    const val SWITCH_OFFENSE_MAX_LINES = 1
    const val SWITCH_OFFENSE_STACKED_MAX_LINES = 2

    /** Pixel size to dp; unmeasured sizes and invalid densities report 0. */
    fun paneDp(sizePx: Int, density: Float): Float =
        if (sizePx > 0 && density > 0f) sizePx / density else 0f

    fun normalizedFontScale(fontScale: Float): Float = when {
        fontScale.isNaN() || fontScale < MIN_FONT_SCALE -> MIN_FONT_SCALE
        fontScale > MAX_FONT_SCALE -> MAX_FONT_SCALE
        else -> fontScale
    }

    /** Pane width expressed in 1.0× text units; 0 while unmeasured. */
    fun effectiveWidthDp(widthDp: Float, fontScale: Float): Float =
        if (widthDp > 0f) widthDp / normalizedFontScale(fontScale) else 0f

    fun isNarrowRail(widthDp: Float, fontScale: Float = MIN_FONT_SCALE): Boolean {
        val effective = effectiveWidthDp(widthDp, fontScale)
        return effective > 0f && effective < NARROW_RAIL_MAX_WIDTH_DP
    }

    fun isShortPane(heightDp: Float): Boolean = heightDp > 0f && heightDp < SHORT_PANE_MAX_HEIGHT_DP

    /**
     * Short panes scroll the header, tabs and search with the list so the list is not left with
     * a sliver; taller panes keep them pinned above it. Height is compared in 1.0× text units:
     * the header grows with the font scale, so a 520 dp pane at 1.3× is as tight as 400 dp at 1.0×.
     */
    fun shouldScrollHeaderControls(heightDp: Float, fontScale: Float = MIN_FONT_SCALE): Boolean =
        heightDp > 0f && heightDp / normalizedFontScale(fontScale) < SHORT_PANE_MAX_HEIGHT_DP

    /**
     * Equal-width tabs share one row while every tab gets [minTabWidthDp]; below that the strip
     * wraps at natural widths instead of breaking labels mid-word.
     */
    fun shouldWrapTabs(widthDp: Float, fontScale: Float, tabCount: Int, minTabWidthDp: Int): Boolean {
        val effective = effectiveWidthDp(widthDp, fontScale)
        return effective > 0f && tabCount > 0 && minTabWidthDp > 0 &&
            effective < tabCount.toFloat() * minTabWidthDp
    }

    /** Wrapped tabs get roomier side padding; equal-width cells keep the tight one. */
    fun tabHorizontalPaddingDp(wrapped: Boolean): Int =
        if (wrapped) DualDexTheme.Spacing.compact else DualDexTheme.Spacing.tight

    /** Title above its action buttons instead of beside them. */
    fun shouldStackHeaderActions(widthDp: Float, fontScale: Float): Boolean = isNarrowRail(widthDp, fontScale)

    /** Guide status pills (`NEXT`, `IN PARTY`, …) on their own line above the card title. */
    fun shouldStackGuideCardPills(widthDp: Float, fontScale: Float): Boolean = isNarrowRail(widthDp, fontScale)

    /**
     * Battle party rows move the status badge under the HP line, and Best Switch rows move the
     * reason tag under the name, so neither competes with the Pokémon name for one line.
     */
    fun shouldStackBattleRowBadges(widthDp: Float, fontScale: Float): Boolean = isNarrowRail(widthDp, fontScale)

    fun switchOffenseMaxLines(stacked: Boolean): Int =
        if (stacked) SWITCH_OFFENSE_STACKED_MAX_LINES else SWITCH_OFFENSE_MAX_LINES

    /** Fixed-width text columns grow with the font scale (rounded up) so they never clip. */
    fun fontScaledDp(baseDp: Int, fontScale: Float): Int =
        if (baseDp <= 0) 0 else Math.ceil((baseDp * normalizedFontScale(fontScale)).toDouble()).toInt()

    /** Interactive controls never go below the 48 dp touch target. */
    fun touchTargetDp(requestedDp: Int): Int = maxOf(requestedDp, TOUCH_TARGET_DP)
}
