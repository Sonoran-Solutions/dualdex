package com.dualdex.companion.ui

/**
 * Pure sizing decisions for the Home, More, Saves and Type Matchups screens on narrow side rails
 * (320 dp), short bottom panes (340 dp) and large font scales (1.3×).
 *
 * Every width or height argument is in dp. Zero, negative and NaN sizes mean "not measured yet"
 * and always resolve to the roomy default, never to the narrow or short variant.
 */
internal object SecondaryScreensPassAResponsivePolicy {
    const val TOUCH_TARGET_DP = DualDexTheme.Spacing.touchTarget
    const val SHORT_PANE_MAX_HEIGHT_DP = 420f
    const val NARROW_PANE_MAX_WIDTH_DP = 360f

    /** Smallest gap used between stacked text lines and picker cells. */
    const val MICRO_GAP_DP = 2

    /** Gap between the buttons of one action strip. */
    const val ACTION_GAP_DP = DualDexTheme.Spacing.compact
    /** Narrowest equal-width cell a labelled button keeps at 1.0× before the strip wraps instead. */
    const val MIN_SHARED_ACTION_WIDTH_DP = 96f

    const val COVER_THUMB_DP = 40
    const val NARROW_COVER_THUMB_DP = 32

    const val SAVE_SLOT_GAP_DP = DualDexTheme.Spacing.compact
    /** Narrowest slot tile that still fits a thumbnail, two text lines and a 48 dp SAVE button. */
    const val MIN_SAVE_SLOT_TILE_WIDTH_DP = 132f
    const val DEFAULT_SAVE_SLOT_COLUMNS = 2
    /** Short panes may use more columns so one row of thumbnails never fills the whole pane. */
    const val SHORT_PANE_MAX_SAVE_SLOT_COLUMNS = 4

    /** Types offered by the picker (the first eighteen: Normal through Fairy). */
    const val TYPE_PICKER_TYPE_COUNT = 18
    const val TYPE_PICKER_MAX_COLUMNS = 6
    const val TYPE_PICKER_MIN_COLUMNS = 2
    const val TYPE_PICKER_GAP_DP = DualDexTheme.Spacing.tight
    /** Fits the longest type name at 1.0× and stays above the 48 dp touch minimum. */
    const val TYPE_PICKER_MIN_CELL_WIDTH_DP = 62f

    /** Width of the "2× Weak" style label column at 1.0×. */
    const val MATCHUP_LABEL_WIDTH_DP = 68

    /** Font scales below 1.0 (or unreadable ones) never shrink a layout budget. */
    fun effectiveFontScale(fontScale: Float): Float =
        if (fontScale.isNaN() || fontScale.isInfinite() || fontScale < 1f) 1f else fontScale

    private fun isMeasured(sizeDp: Float): Boolean = !sizeDp.isNaN() && sizeDp > 0f

    fun isShortPane(heightDp: Float): Boolean =
        isMeasured(heightDp) && heightDp < SHORT_PANE_MAX_HEIGHT_DP

    /** A pane is narrow when its width, discounted by the font scale, is under 360 dp. */
    fun isNarrowPane(widthDp: Float, fontScale: Float): Boolean =
        isMeasured(widthDp) && widthDp / effectiveFontScale(fontScale) < NARROW_PANE_MAX_WIDTH_DP

    /** Top/bottom screen padding: short panes give the saved height back to content. */
    fun screenVerticalPaddingDp(heightDp: Float): Int =
        if (isShortPane(heightDp)) DualDexTheme.Spacing.compact else DualDexTheme.Spacing.section

    /**
     * Whether [buttonCount] buttons sharing [availableWidthDp] equally would each be narrower than
     * [MIN_SHARED_ACTION_WIDTH_DP] (scaled by the font scale). Wrapped strips lay the buttons out
     * at their natural width over as many rows as needed.
     */
    fun shouldWrapActionStrip(availableWidthDp: Float, fontScale: Float, buttonCount: Int): Boolean {
        if (!isMeasured(availableWidthDp) || buttonCount <= 1) return false
        val cellDp = (availableWidthDp - ACTION_GAP_DP * (buttonCount - 1)) / buttonCount
        return cellDp < MIN_SHARED_ACTION_WIDTH_DP * effectiveFontScale(fontScale)
    }

    /** Home "Continue" card: label and Resume button share one row only on short, roomy panes. */
    fun useSideBySideResumeCard(widthDp: Float, heightDp: Float, fontScale: Float): Boolean =
        isShortPane(heightDp) && isMeasured(widthDp) && !isNarrowPane(widthDp, fontScale)

    /** ROM cover thumbnail edge; narrow panes give the freed width to the title. */
    fun coverThumbSizeDp(widthDp: Float, fontScale: Float): Int =
        if (isNarrowPane(widthDp, fontScale)) NARROW_COVER_THUMB_DP else COVER_THUMB_DP

    /**
     * Save-slot grid columns for a grid [availableWidthDp] wide. Two columns by default; a single
     * column when two [MIN_SAVE_SLOT_TILE_WIDTH_DP] tiles do not fit; up to
     * [SHORT_PANE_MAX_SAVE_SLOT_COLUMNS] on short panes.
     */
    fun saveSlotColumns(availableWidthDp: Float, heightDp: Float): Int {
        if (!isMeasured(availableWidthDp)) return DEFAULT_SAVE_SLOT_COLUMNS
        val maxColumns =
            if (isShortPane(heightDp)) SHORT_PANE_MAX_SAVE_SLOT_COLUMNS else DEFAULT_SAVE_SLOT_COLUMNS
        val fit = ((availableWidthDp + SAVE_SLOT_GAP_DP) / (MIN_SAVE_SLOT_TILE_WIDTH_DP + SAVE_SLOT_GAP_DP)).toInt()
        return fit.coerceIn(1, maxColumns)
    }

    /**
     * Type picker columns for a grid [availableWidthDp] wide: as many touch-sized cells as fit,
     * between [TYPE_PICKER_MIN_COLUMNS] and [TYPE_PICKER_MAX_COLUMNS].
     */
    fun typePickerColumns(availableWidthDp: Float, fontScale: Float): Int {
        if (!isMeasured(availableWidthDp)) return TYPE_PICKER_MAX_COLUMNS
        val minCellDp = typePickerMinCellWidthDp(fontScale)
        val fit = ((availableWidthDp + TYPE_PICKER_GAP_DP) / (minCellDp + TYPE_PICKER_GAP_DP)).toInt()
        return fit.coerceIn(TYPE_PICKER_MIN_COLUMNS, TYPE_PICKER_MAX_COLUMNS)
    }

    fun typePickerMinCellWidthDp(fontScale: Float): Float =
        maxOf(TYPE_PICKER_MIN_CELL_WIDTH_DP * effectiveFontScale(fontScale), TOUCH_TARGET_DP.toFloat())

    /**
     * Exact cell width so [columns] cells and their gaps never exceed [availableWidthPx]. Returns 0
     * (leave cells unconstrained) while the grid is unmeasured.
     */
    fun typePickerCellWidthPx(availableWidthPx: Int, gapPx: Int, columns: Int): Int {
        if (availableWidthPx <= 0 || columns <= 0) return 0
        return ((availableWidthPx - gapPx.coerceAtLeast(0) * (columns - 1)) / columns).coerceAtLeast(0)
    }

    /** The matchup label column grows with the font scale so labels stay on one line and aligned. */
    fun matchupLabelWidthDp(fontScale: Float): Int =
        Math.ceil((MATCHUP_LABEL_WIDTH_DP * effectiveFontScale(fontScale)).toDouble()).toInt()
}
