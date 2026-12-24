package com.dualdex.adaptive

/**
 * Translates window-relative [WindowManagerCompat.FoldSummary] bounds into the root-relative
 * [FoldSnapshot] the layout policy consumes. Returns null when no fold crosses the root, which is
 * the mandatory no-hinge fallback for slabs, tablets, split-screen and freeform windows.
 */
object FoldGeometryMapper {

    fun resolve(
        summaries: List<WindowManagerCompat.FoldSummary>,
        rootWindowX: Int,
        rootWindowY: Int,
        rootWidth: Int,
        rootHeight: Int
    ): FoldSnapshot? {
        if (rootWidth <= 0 || rootHeight <= 0) return null
        val valid = summaries.mapNotNull { toSnapshot(it, rootWindowX, rootWindowY, rootWidth, rootHeight) }
        return valid.firstOrNull { it.isOccluding }
            ?: valid.firstOrNull { it.state == FoldState.HALF_OPENED }
            ?: valid.firstOrNull { it.isSeparating }
            ?: valid.firstOrNull()
    }

    /** A real crease is often 0 px thick, so emptiness is never the rejection test. */
    private fun toSnapshot(
        summary: WindowManagerCompat.FoldSummary,
        rootWindowX: Int,
        rootWindowY: Int,
        rootWidth: Int,
        rootHeight: Int
    ): FoldSnapshot? {
        if (summary.boundsLeft > summary.boundsRight || summary.boundsTop > summary.boundsBottom) return null
        val left = summary.boundsLeft.toLong() - rootWindowX
        val top = summary.boundsTop.toLong() - rootWindowY
        val right = summary.boundsRight.toLong() - rootWindowX
        val bottom = summary.boundsBottom.toLong() - rootWindowY
        val bounds = if (summary.isVertical) {
            if (left <= 0 || right >= rootWidth || bottom <= 0 || top >= rootHeight) return null
            RectPx(left.toInt(), top.coerceAtLeast(0).toInt(), right.toInt(), bottom.coerceAtMost(rootHeight.toLong()).toInt())
        } else {
            if (top <= 0 || bottom >= rootHeight || right <= 0 || left >= rootWidth) return null
            RectPx(left.coerceAtLeast(0).toInt(), top.toInt(), right.coerceAtMost(rootWidth.toLong()).toInt(), bottom.toInt())
        }
        return FoldSnapshot(
            boundsInRoot = bounds,
            orientation = if (summary.isVertical) FoldOrientation.VERTICAL else FoldOrientation.HORIZONTAL,
            state = if (summary.isHalfOpened) FoldState.HALF_OPENED else FoldState.FLAT,
            isSeparating = summary.isSeparating,
            isOccluding = summary.occludesContent
        )
    }
}
