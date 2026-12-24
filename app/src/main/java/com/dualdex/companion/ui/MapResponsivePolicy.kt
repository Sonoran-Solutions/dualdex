package com.dualdex.companion.ui

object MapResponsivePolicy {
    const val COMPACT_AREA_PEEK_HEIGHT_DP = 40

    fun shouldCollapseRegionButtons(
        availableWidthPx: Int,
        measuredTabsWidthPx: Int,
        minSubtitleWidthPx: Int
    ): Boolean = availableWidthPx > 0 && measuredTabsWidthPx.toLong() + minSubtitleWidthPx > availableWidthPx

    fun shouldUseCompactAreaPeek(viewportHeightPx: Int, density: Float): Boolean =
        viewportHeightPx > 0 && viewportHeightPx < 420f * density
}
