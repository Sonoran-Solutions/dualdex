package com.dualdex.adaptive

import android.app.Activity
import android.graphics.Rect
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import androidx.window.layout.WindowMetricsCalculator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Thin bridge over Jetpack WindowManager (`androidx.window:window`).
 *
 * Phase 0 (`SD-4`) only proves these symbols compile against Kotlin 1.9.24 on compileSdk 34;
 * nothing is wired into an activity yet. Live fold collection is added in Phase 3.
 */
object WindowManagerCompat {

    /**
     * Immutable plain-data snapshot of a [FoldingFeature], free of WindowManager types. Bounds
     * are window-relative pixels (as reported by WindowManager); Phase 3 translates them to
     * root-view coordinates.
     */
    data class FoldSummary(
        val boundsLeft: Int,
        val boundsTop: Int,
        val boundsRight: Int,
        val boundsBottom: Int,
        val isHalfOpened: Boolean,
        val isVertical: Boolean,
        val isSeparating: Boolean,
        val occludesContent: Boolean
    )

    /** Bounds of the window this activity currently occupies. */
    fun currentWindowBounds(activity: Activity): Rect =
        WindowMetricsCalculator.getOrCreate().computeCurrentWindowMetrics(activity).bounds

    /** Largest bounds this activity could occupy on its display (e.g. if it were full screen). */
    fun maximumWindowBounds(activity: Activity): Rect =
        WindowMetricsCalculator.getOrCreate().computeMaximumWindowMetrics(activity).bounds

    /** Folding features that intersect the window in [info]. */
    fun foldSummaries(info: WindowLayoutInfo): List<FoldSummary> =
        info.displayFeatures.filterIsInstance<FoldingFeature>().map { summarize(it) }

    fun summarize(fold: FoldingFeature): FoldSummary = FoldSummary(
        boundsLeft = fold.bounds.left,
        boundsTop = fold.bounds.top,
        boundsRight = fold.bounds.right,
        boundsBottom = fold.bounds.bottom,
        isHalfOpened = fold.state == FoldingFeature.State.HALF_OPENED,
        isVertical = fold.orientation == FoldingFeature.Orientation.VERTICAL,
        isSeparating = fold.isSeparating,
        occludesContent = fold.occlusionType == FoldingFeature.OcclusionType.FULL
    )

    /** Cold flow of fold summaries; collect it within the activity's STARTED lifecycle. */
    fun foldSummaryUpdates(activity: Activity): Flow<List<FoldSummary>> =
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).map { foldSummaries(it) }
}
