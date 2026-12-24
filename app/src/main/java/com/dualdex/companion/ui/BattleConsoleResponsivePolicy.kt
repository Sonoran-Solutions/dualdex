package com.dualdex.companion.ui

import com.dualdex.adaptive.ChromeDensity

/** Pure sizing decisions for [BattleConsoleScreenView] on short or narrow panes (plan §5.2). */
internal object BattleConsoleResponsivePolicy {
    /** Tall enough for name, type/PP and damage lines; above the 48dp touch minimum. */
    const val MOVE_TILE_MIN_HEIGHT_DP = 64
    /** Short compact panes only; still above the 48dp touch minimum. */
    const val COMPACT_MOVE_TILE_MIN_HEIGHT_DP = 52
    const val SHORT_VIEWPORT_MAX_HEIGHT_DP = 420f
    const val NARROW_CHIP_MAX_WIDTH_DP = 360f

    /** A zero or negative viewport is "not measured yet", never "short". */
    fun useCompactMoveTiles(chromeDensity: ChromeDensity, viewportHeightDp: Float): Boolean =
        chromeDensity == ChromeDensity.COMPACT &&
            viewportHeightDp > 0f && viewportHeightDp < SHORT_VIEWPORT_MAX_HEIGHT_DP

    fun moveTileMinHeightDp(chromeDensity: ChromeDensity, viewportHeightDp: Float): Int =
        if (useCompactMoveTiles(chromeDensity, viewportHeightDp)) COMPACT_MOVE_TILE_MIN_HEIGHT_DP
        else MOVE_TILE_MIN_HEIGHT_DP

    fun moveTileVerticalPaddingDp(chromeDensity: ChromeDensity, viewportHeightDp: Float): Int =
        if (useCompactMoveTiles(chromeDensity, viewportHeightDp)) DualDexTheme.Spacing.tight
        else DualDexTheme.Spacing.compact

    fun shouldUseCompactChipLayout(viewportWidthDp: Float): Boolean =
        viewportWidthDp > 0f && viewportWidthDp < NARROW_CHIP_MAX_WIDTH_DP
}
