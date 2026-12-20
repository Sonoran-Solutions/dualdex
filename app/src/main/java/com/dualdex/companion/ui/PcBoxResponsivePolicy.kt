package com.dualdex.companion.ui

internal data class PcBoxGridMetrics(
    val cellWidthPx: Int,
    val gridWidthPx: Int,
    val needsHorizontalScroll: Boolean
)

/**
 * Keeps the PC box an authentic 6×5 grid on every pane (plan §5.2): wide panes share the width
 * evenly, panes too narrow for six touch-sized cells keep legible cells and scroll horizontally.
 */
internal object PcBoxResponsivePolicy {
    const val COLUMNS = 6
    const val ROWS = 5
    const val GAP_DP = 2
    /** Narrowest cell the grid ever shows; inside the 44–48 dp legibility band. */
    const val MIN_CELL_WIDTH_DP = 46
    const val MIN_CELL_HEIGHT_DP = 48
    const val FULL_FIT_CELL_WIDTH_DP = 48
    /** Horizontal padding of the screen around the grid, both sides combined. */
    const val HORIZONTAL_PADDING_DP = 16
    /** Below this inner width six [MIN_CELL_WIDTH_DP] cells no longer fit and the grid scrolls. */
    const val MIN_GRID_WIDTH_DP = COLUMNS * MIN_CELL_WIDTH_DP + (COLUMNS - 1) * GAP_DP
    const val FULL_FIT_GRID_WIDTH_DP = COLUMNS * FULL_FIT_CELL_WIDTH_DP + (COLUMNS - 1) * GAP_DP
    /** Pane width (including padding) from which every cell is a full 48 dp wide or more. */
    const val FULL_FIT_CONTENT_WIDTH_DP = FULL_FIT_GRID_WIDTH_DP + HORIZONTAL_PADDING_DP

    /**
     * [availableContentWidthPx] is the width inside the screen padding. While six minimum-width
     * cells fit, the cells share the whole width; below that they hold [MIN_CELL_WIDTH_DP] and the
     * grid scrolls. The threshold rounds up so fractional densities never squeeze cells under it.
     * [gapPx] must be the exact pixel margin the screen puts between cells (`context.dp(GAP_DP)`);
     * the default reproduces that truncating conversion for callers without a [android.content.Context].
     */
    fun resolveGridMetrics(
        availableContentWidthPx: Int,
        density: Float,
        gapPx: Int = defaultGapPx(density)
    ): PcBoxGridMetrics {
        val scale = if (density > 0f) density else 1f
        val gapsPx = (COLUMNS - 1) * gapPx.coerceAtLeast(0)
        val minGridPx = Math.ceil((MIN_GRID_WIDTH_DP * scale).toDouble()).toInt()
        if (availableContentWidthPx >= minGridPx) {
            return PcBoxGridMetrics(
                cellWidthPx = (availableContentWidthPx - gapsPx) / COLUMNS,
                gridWidthPx = availableContentWidthPx,
                needsHorizontalScroll = false
            )
        }
        val cellPx = Math.round(MIN_CELL_WIDTH_DP * scale).coerceAtLeast(1)
        return PcBoxGridMetrics(
            cellWidthPx = cellPx,
            gridWidthPx = COLUMNS * cellPx + gapsPx,
            needsHorizontalScroll = true
        )
    }

    /** Same truncating dp→px conversion as `Context.dp(GAP_DP)`. */
    fun defaultGapPx(density: Float): Int = (GAP_DP * (if (density > 0f) density else 1f)).toInt()
}
