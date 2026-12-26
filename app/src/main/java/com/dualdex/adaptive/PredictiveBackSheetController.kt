package com.dualdex.adaptive

/**
 * Decides whether a Back gesture may preview closing the modal companion sheet. It never closes
 * anything: the caller commits through the normal Back path when the gesture completes and [commit] allows it.
 */
class PredictiveBackSheetController {
    data class SheetPreview(val translationX: Float, val translationY: Float, val scrimAlpha: Float)

    var isPreviewing = false
        private set

    /** The gesture in progress began as "close the sheet", whatever Back would do by now. */
    private var targetedSheet = false

    /** The progress to show, or null when [action] is anything but closing the sheet. */
    fun start(action: BackAction, progress: Float): Float? {
        targetedSheet = action == BackAction.CLOSE_MODAL_SHEET
        return preview(action, progress)
    }

    /** Null once another layer takes over Back; the preview then stays off until the next [start]. */
    fun update(action: BackAction, progress: Float): Float? =
        if (isPreviewing) preview(action, progress) else null

    private fun preview(action: BackAction, progress: Float): Float? {
        isPreviewing = action == BackAction.CLOSE_MODAL_SHEET
        return progress.takeIf { isPreviewing }?.let(::sanitize)
    }

    /**
     * Ends the gesture and returns whether Back may perform [action]. False when the gesture was
     * closing a sheet that has since gone or been covered: the user never aimed at what is there now.
     * Always true without a gesture (a Back key or button).
     */
    fun commit(action: BackAction): Boolean {
        val allowed = !targetedSheet || (isPreviewing && action == BackAction.CLOSE_MODAL_SHEET)
        end()
        return allowed
    }

    /**
     * The modal sheet closed while a gesture may have been targeting it. Stops any active preview
     * while preserving [targetedSheet] until [commit] or [end], so closing and reopening the sheet
     * without an intervening progress callback cannot let the original gesture dismiss the new sheet.
     * Returns true when an active preview was invalidated.
     */
    fun onSheetClosed(): Boolean {
        val wasPreviewing = isPreviewing
        isPreviewing = false
        return wasPreviewing
    }

    /** The gesture was cancelled or committed. */
    fun end() {
        isPreviewing = false
        targetedSheet = false
    }

    companion object {
        /** A full swipe moves the sheet this far toward off-screen; committing covers the rest. */
        const val MAX_TRAVEL_FRACTION = 0.4f
        const val MIN_SCRIM_ALPHA = 0.5f

        private fun sanitize(progress: Float) = if (progress.isNaN()) 0f else progress.coerceIn(0f, 1f)

        /**
         * Null for modes without a sheet. [exitWidth] and [exitHeight] are the distances that would
         * move the sheet fully off the right or bottom edge.
         */
        fun preview(mode: CompanionHostMode, progress: Float, exitWidth: Int, exitHeight: Int): SheetPreview? {
            val p = sanitize(progress)
            val travel = p * MAX_TRAVEL_FRACTION
            val scrim = 1f - p * (1f - MIN_SCRIM_ALPHA)
            return when (mode) {
                CompanionHostMode.MODAL_SIDE_SHEET -> SheetPreview(travel * exitWidth.coerceAtLeast(0), 0f, scrim)
                CompanionHostMode.MODAL_FULL_SHEET -> SheetPreview(0f, travel * exitHeight.coerceAtLeast(0), scrim)
                else -> null
            }
        }
    }
}
