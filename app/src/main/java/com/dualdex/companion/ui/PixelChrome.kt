package com.dualdex.companion.ui

import kotlin.math.roundToInt

/**
 * Pure-JVM clean-room procedural GBA pixel-chrome geometry, scale math, HP-bar bands, status pill
 * tokens, and Poké Ball pixel matrices (issues #151, #154).
 *
 * Kept completely free of Android graphics types so every invariant can be verified on the host JVM.
 */
object PixelChromeMath {
    /** Integer GBA pixel size derived from a base dp dimension (`>= 1`). */
    fun gbaPixelSize(baseDp: Int, density: Float): Int {
        if (baseDp <= 0 || density <= 0f) return 1
        return ((baseDp * density) / 16f).roundToInt().coerceAtLeast(1)
    }

    /** Integer GBA pixel size derived from a raw pixel span (`>= 1`). */
    fun gbaPixelSize(basePx: Float): Int {
        if (basePx <= 0f) return 1
        return (basePx / 16f).roundToInt().coerceAtLeast(1)
    }

    /**
     * Multiplies [argb]'s source alpha by [drawableAlpha] (`0..255`).
     * Returns `0` (fully transparent) when `drawableAlpha <= 0`.
     */
    fun applyDrawableAlpha(argb: Int, drawableAlpha: Int): Int {
        val alpha = drawableAlpha.coerceIn(0, 255)
        if (alpha <= 0) return 0
        if (alpha == 255) return argb
        val srcAlpha = argb ushr 24
        val combinedAlpha = (srcAlpha * alpha) / 255
        return (combinedAlpha shl 24) or (argb and 0x00FFFFFF)
    }
}

/** Result of sizing a logical pixel-grid cell inside [cellW]×[cellH] physical pixels. */
data class PixelCellMetrics(
    val scale: Int,
    val logicalWidth: Int,
    val logicalHeight: Int,
    val extraCols: Int,
    val extraRows: Int,
    val pixelWidth: Int,
    val pixelHeight: Int
)

/**
 * Computes exact integer pixel-grid scaling and stretch-to-fill extra columns/rows (fill instead
 * of letterboxing) for any GBA pixel cell and viewport.
 */
object PixelGridMetrics {
    fun computeCellMetrics(
        cellW: Int,
        cellH: Int,
        baseW: Int,
        baseH: Int,
        minScale: Int = 1
    ): PixelCellMetrics {
        val safeBaseW = baseW.coerceAtLeast(1)
        val safeBaseH = baseH.coerceAtLeast(1)
        val safeCellW = cellW.coerceAtLeast(0)
        val safeCellH = cellH.coerceAtLeast(0)
        val floorScale = minScale.coerceAtLeast(1)

        val fitScale = if (safeCellW == 0 || safeCellH == 0 || baseW <= 0 || baseH <= 0) {
            floorScale
        } else {
            minOf(safeCellW / safeBaseW, safeCellH / safeBaseH).coerceAtLeast(1)
        }
        val scale = if (safeCellW >= safeBaseW * floorScale && safeCellH >= safeBaseH * floorScale) {
            maxOf(fitScale, floorScale)
        } else {
            fitScale
        }

        val logicalWidth = maxOf(safeBaseW, safeCellW / scale)
        val logicalHeight = maxOf(safeBaseH, safeCellH / scale)
        val extraCols = (logicalWidth - safeBaseW).coerceAtLeast(0)
        val extraRows = (logicalHeight - safeBaseH).coerceAtLeast(0)
        return PixelCellMetrics(
            scale = scale,
            logicalWidth = logicalWidth,
            logicalHeight = logicalHeight,
            extraCols = extraCols,
            extraRows = extraRows,
            pixelWidth = logicalWidth * scale,
            pixelHeight = logicalHeight * scale
        )
    }

    /** Distributes [extra] whole pixels across [buckets] slots without fractional drift. */
    fun distributeExtraPixels(extra: Int, buckets: Int): IntArray {
        val count = buckets.coerceAtLeast(1)
        val safeExtra = extra.coerceAtLeast(0)
        val base = safeExtra / count
        val rem = safeExtra % count
        return IntArray(count) { i -> base + if (i < rem) 1 else 0 }
    }
}

/** One border ring in a layered GBA staircase frame. */
data class PixelFrameLayer(
    val color: Int,
    val borderPixels: Int = 1
)

/** Specification for a multi-layered whole-pixel staircase frame. */
data class PixelFrameSpec(
    val layers: List<PixelFrameLayer>,
    val fillColor: Int,
    val topBandColor: Int? = null,
    val splitRowPixels: Int? = null,
    val highlightColor: Int = 0,
    val shadowColor: Int = 0,
    val cornerSteps: IntArray = PixelStaircaseFrame.DEFAULT_OUTER_CORNER
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PixelFrameSpec) return false
        return layers == other.layers &&
            fillColor == other.fillColor &&
            topBandColor == other.topBandColor &&
            splitRowPixels == other.splitRowPixels &&
            highlightColor == other.highlightColor &&
            shadowColor == other.shadowColor &&
            cornerSteps.contentEquals(other.cornerSteps)
    }

    override fun hashCode(): Int {
        var result = layers.hashCode()
        result = 31 * result + fillColor
        result = 31 * result + (topBandColor ?: 0)
        result = 31 * result + (splitRowPixels ?: 0)
        result = 31 * result + highlightColor
        result = 31 * result + shadowColor
        result = 31 * result + cornerSteps.contentHashCode()
        return result
    }
}

/**
 * Whole-pixel staircase corner geometry math. Every row inset is symmetric top/bottom and
 * left/right, and monotonically non-increasing from the corners toward the vertical center.
 */
object PixelStaircaseFrame {
    val DEFAULT_OUTER_CORNER = intArrayOf(2, 1)
    val DEFAULT_INNER_CORNER = intArrayOf(1)
    val PILL_CORNER = intArrayOf(1)
    val NO_CORNER = IntArray(0)

    /** Horizontal pixel inset on both left and right edges for [row] in `0 until totalRows`. */
    fun rowInset(row: Int, totalRows: Int, cornerSteps: IntArray): Int {
        if (totalRows <= 0 || row !in 0 until totalRows) return 0
        val distFromEdge = minOf(row, totalRows - 1 - row)
        val raw = cornerSteps.getOrElse(distFromEdge) { 0 }
        return raw.coerceAtLeast(0)
    }

    /** Active pixel width for [row] inside a [totalCols]×[totalRows] staircase grid. */
    fun rowWidth(row: Int, totalCols: Int, totalRows: Int, cornerSteps: IntArray): Int {
        if (totalCols <= 0 || totalRows <= 0 || row !in 0 until totalRows) return 0
        val inset = rowInset(row, totalRows, cornerSteps)
        return (totalCols - inset * 2).coerceAtLeast(0)
    }

    /**
     * Horizontal inset (in physical pixels) on both left and right edges for physical row
     * [y] in `0 until height` at scale [pixelSize].
     */
    fun physicalRowInset(y: Int, height: Int, pixelSize: Int, cornerSteps: IntArray): Int {
        if (height <= 0 || y !in 0 until height || cornerSteps.isEmpty()) return 0
        val px = pixelSize.coerceAtLeast(1)
        val band = minOf(y, height - 1 - y) / px
        return cornerSteps.getOrElse(band) { 0 }.coerceAtLeast(0) * px
    }

    /**
     * Active physical pixel width for physical row [y] inside a [width]×[height] frame at scale
     * [pixelSize].
     */
    fun physicalRowSpan(y: Int, width: Int, height: Int, pixelSize: Int, cornerSteps: IntArray): Int {
        if (width <= 0 || height <= 0 || y !in 0 until height) return 0
        val inset = physicalRowInset(y, height, pixelSize, cornerSteps)
        return (width - inset * 2).coerceAtLeast(0)
    }

    /** Computes nested staircase corner steps inset by [insetPixels] inside [outerSteps]. */
    fun innerCornerSteps(outerSteps: IntArray, insetPixels: Int): IntArray {
        val safeInset = insetPixels.coerceAtLeast(0)
        if (safeInset == 0) return outerSteps.copyOf()
        val remainingRows = (outerSteps.size - safeInset).coerceAtLeast(0)
        if (remainingRows == 0) return NO_CORNER
        return IntArray(remainingRows) { idx ->
            (outerSteps[idx] - safeInset).coerceAtLeast(0)
        }
    }

    /**
     * Emits horizontal spans `(rLeft, rTop, rRight, rBottom)` covering `[left, top, right, bottom)`
     * with staircase corner insets at physical pixel scale [pixelSize]. Matches [physicalRowInset]
     * on every physical row `0 until (bottom - top)` so odd heights (e.g. `20×7` at `px = 2`)
     * never drop a middle row, and never emits rectangles outside `[left, top, right, bottom)`.
     */
    inline fun forEachStaircaseSpan(
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        pixelSize: Int,
        cornerSteps: IntArray,
        emit: (rLeft: Int, rTop: Int, rRight: Int, rBottom: Int) -> Unit
    ) {
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0) return
        if (cornerSteps.isEmpty()) {
            emit(left, top, right, bottom)
            return
        }
        val px = pixelSize.coerceAtLeast(1)
        val midUpper = (h + 1) / 2
        val steps = cornerSteps.size
        for (band in 0 until steps) {
            val xIn = cornerSteps[band].coerceAtLeast(0) * px
            val rLeft = left + xIn
            val rRight = right - xIn
            if (rRight <= rLeft) continue

            val t0 = band * px
            val t1 = minOf((band + 1) * px, midUpper)
            val b0 = maxOf(h - (band + 1) * px, midUpper)
            val b1 = h - band * px

            if (t0 < t1) {
                if (t1 == b0 && b0 < b1) {
                    emit(rLeft, top + t0, rRight, top + b1)
                } else {
                    emit(rLeft, top + t0, rRight, top + t1)
                    if (b0 < b1) emit(rLeft, top + b0, rRight, top + b1)
                }
            } else if (b0 < b1) {
                emit(rLeft, top + b0, rRight, top + b1)
            }
        }
        val cornerLimit = steps * px
        val midTop = top + cornerLimit
        val midBottom = bottom - cornerLimit
        if (midBottom > midTop) {
            emit(left, midTop, right, midBottom)
        }
    }

    /**
     * Emits all clipped integer rectangles `(left, top, right, bottom, color)` for [spec] inside
     * `[boundsLeft, boundsTop, boundsRight, boundsBottom)` using precomputed layer tables so draw
     * callers perform zero allocations.
     */
    inline fun forEachFrameRect(
        boundsLeft: Int,
        boundsTop: Int,
        boundsRight: Int,
        boundsBottom: Int,
        pixelSize: Int,
        spec: PixelFrameSpec,
        layerInsets: IntArray,
        layerSteps: Array<IntArray>,
        interiorInset: Int,
        interiorSteps: IntArray,
        emit: (left: Int, top: Int, right: Int, bottom: Int, color: Int) -> Unit
    ) {
        if (boundsRight <= boundsLeft || boundsBottom <= boundsTop) return
        val px = pixelSize.coerceAtLeast(1)

        for (i in spec.layers.indices) {
            val layer = spec.layers[i]
            if (layer.borderPixels <= 0 || (layer.color ushr 24) == 0) continue
            val insetPx = layerInsets[i] * px
            forEachStaircaseSpan(
                left = boundsLeft + insetPx,
                top = boundsTop + insetPx,
                right = boundsRight - insetPx,
                bottom = boundsBottom - insetPx,
                pixelSize = px,
                cornerSteps = layerSteps[i]
            ) { l, t, r, b -> emit(l, t, r, b, layer.color) }
        }

        val intInsetPx = interiorInset * px
        val intLeft = boundsLeft + intInsetPx
        val intTop = boundsTop + intInsetPx
        val intRight = boundsRight - intInsetPx
        val intBottom = boundsBottom - intInsetPx
        if (intRight <= intLeft || intBottom <= intTop) return

        if ((spec.fillColor ushr 24) != 0) {
            forEachStaircaseSpan(intLeft, intTop, intRight, intBottom, px, interiorSteps) { l, t, r, b ->
                emit(l, t, r, b, spec.fillColor)
            }
        }

        val topBand = spec.topBandColor
        val splitRows = spec.splitRowPixels
        if (topBand != null && (topBand ushr 24) != 0 && splitRows != null && splitRows > 0) {
            val bandBottom = minOf(intTop + splitRows * px, intBottom)
            forEachStaircaseSpan(intLeft, intTop, intRight, intBottom, px, interiorSteps) { l, t, r, b ->
                val clippedB = minOf(b, bandBottom)
                if (clippedB > t) emit(l, t, r, clippedB, topBand)
            }
        }

        val topRowInset = (interiorSteps.firstOrNull()?.coerceAtLeast(0) ?: 0) * px
        val hlLeft = intLeft + topRowInset
        val hlRight = intRight - topRowInset
        if ((spec.highlightColor ushr 24) != 0 && intBottom - intTop >= px && hlRight > hlLeft) {
            emit(hlLeft, intTop, hlRight, intTop + px, spec.highlightColor)
        }
        if ((spec.shadowColor ushr 24) != 0 && intBottom - intTop >= px * 2 && hlRight > hlLeft) {
            emit(hlLeft, intBottom - px, hlRight, intBottom, spec.shadowColor)
        }
    }

    /** Convenience overload computing layer tables for [spec] (for pure-JVM tests). */
    inline fun forEachFrameRect(
        boundsLeft: Int,
        boundsTop: Int,
        boundsRight: Int,
        boundsBottom: Int,
        pixelSize: Int,
        spec: PixelFrameSpec,
        emit: (left: Int, top: Int, right: Int, bottom: Int, color: Int) -> Unit
    ) {
        val count = spec.layers.size
        val layerInsets = IntArray(count)
        val layerSteps = Array(count) { NO_CORNER }
        var acc = 0
        for (i in 0 until count) {
            layerInsets[i] = acc
            layerSteps[i] = innerCornerSteps(spec.cornerSteps, acc)
            acc += spec.layers[i].borderPixels.coerceAtLeast(0)
        }
        val interiorSteps = innerCornerSteps(spec.cornerSteps, acc)
        forEachFrameRect(
            boundsLeft = boundsLeft,
            boundsTop = boundsTop,
            boundsRight = boundsRight,
            boundsBottom = boundsBottom,
            pixelSize = pixelSize,
            spec = spec,
            layerInsets = layerInsets,
            layerSteps = layerSteps,
            interiorInset = acc,
            interiorSteps = interiorSteps,
            emit = emit
        )
    }

    /** Verifies top/bottom symmetry and corner-to-center monotonicity of [cornerSteps]. */
    fun isSymmetricAndMonotonic(totalRows: Int, cornerSteps: IntArray): Boolean {
        if (totalRows <= 0) return false
        for (row in 0 until totalRows) {
            val top = rowInset(row, totalRows, cornerSteps)
            val bottom = rowInset(totalRows - 1 - row, totalRows, cornerSteps)
            if (top != bottom) return false
        }
        val mid = totalRows / 2
        for (row in 1..mid) {
            if (rowInset(row, totalRows, cornerSteps) > rowInset(row - 1, totalRows, cornerSteps)) {
                return false
            }
        }
        return true
    }
}

/** Two-tone pixel fill and frame colors for a GBA HP bar. */
data class PixelHpBarColors(
    val main: Int,
    val highlight: Int,
    val outline: Int,
    val emptyTrack: Int,
    val labelColor: Int
)

/**
 * Pure JVM threshold and pixel-fill math for GBA-style HP bars.
 *
 * Colour bands intentionally follow Gen 3 `battle_interface.c` `GetHPBarLevel` 48-px quantization
 * (via [PartySlotModel.hpBarLevel]) rather than raw unquantized percentages: for example, `52/100`
 * scales to `24/48` (`YELLOW`), while `53/100` scales to `25/48` (`GREEN`).
 */
object PixelHpBarMath {
    const val LOGICAL_HEIGHT = 9
    val HP_TAG_WIDTH = PixelFont.measure("HP")
    const val OUTLINE = 0xFF1A2430.toInt()
    const val EMPTY_TRACK = 0xFF3A4652.toInt()
    const val LABEL = 0xFFF8D048.toInt()
    const val GREEN = 0xFF4CC878.toInt()
    const val GREEN_HI = 0xFF9CF0B4.toInt()
    const val YELLOW = 0xFFF0C030.toInt()
    const val YELLOW_HI = 0xFFFFE890.toInt()
    const val RED = 0xFFF05040.toInt()
    const val RED_HI = 0xFFFFA090.toInt()

    private val GREEN_COLORS = PixelHpBarColors(GREEN, GREEN_HI, OUTLINE, EMPTY_TRACK, LABEL)
    private val YELLOW_COLORS = PixelHpBarColors(YELLOW, YELLOW_HI, OUTLINE, EMPTY_TRACK, LABEL)
    private val RED_COLORS = PixelHpBarColors(RED, RED_HI, OUTLINE, EMPTY_TRACK, LABEL)
    private val EMPTY_COLORS = PixelHpBarColors(EMPTY_TRACK, EMPTY_TRACK, OUTLINE, EMPTY_TRACK, LABEL)

    /**
     * Returns the Gen 3 `GetHPBarLevel` band using 48-px quantization (via [PartySlotModel.hpBarLevel]):
     * full is `GREEN`; `scaled(48) > 24` is `GREEN`; `scaled(48) > 9` is `YELLOW`; `> 0` is `RED`;
     * `0` is `EMPTY`. Note that `52/100` quantizes to `24/48` (`YELLOW`), matching the Gen 3 HUD.
     */
    fun levelFor(currentHp: Int, maxHp: Int): HpBarLevel =
        PartySlotModel.hpBarLevel(currentHp, maxHp)

    fun scaledFillPixels(currentHp: Int, maxHp: Int, trackWidthPixels: Int): Int {
        if (trackWidthPixels <= 0) return 0
        return PartySlotModel.scaledHp(currentHp, maxHp, trackWidthPixels)
    }

    fun colorsFor(level: HpBarLevel): PixelHpBarColors = when (level) {
        HpBarLevel.GREEN -> GREEN_COLORS
        HpBarLevel.YELLOW -> YELLOW_COLORS
        HpBarLevel.RED -> RED_COLORS
        HpBarLevel.EMPTY -> EMPTY_COLORS
    }

    /**
     * Emits clipped integer rectangles `(left, top, right, bottom, color)` for an HP bar inside
     * `[boundsLeft, boundsTop, boundsRight, boundsBottom)`. Every emitted rectangle is strictly
     * clamped to the offered bounds so tiny bounds (e.g. `1×1` or `20×7`) never overflow.
     */
    inline fun forEachRect(
        boundsLeft: Int,
        boundsTop: Int,
        boundsRight: Int,
        boundsBottom: Int,
        pixelSize: Int,
        showLabel: Boolean,
        currentHp: Int,
        maxHp: Int,
        emit: (left: Int, top: Int, right: Int, bottom: Int, color: Int) -> Unit
    ) {
        val w = boundsRight - boundsLeft
        val h = boundsBottom - boundsTop
        if (w <= 0 || h <= 0) return
        val px = pixelSize.coerceAtLeast(1)
        val level = levelFor(currentHp, maxHp)
        val colors = colorsFor(level)

        val drawH = LOGICAL_HEIGHT * px
        val barTop = boundsTop + ((h - drawH) / 2).coerceAtLeast(0)
        var barLeft = boundsLeft

        if (showLabel) {
            val tagW = (HP_TAG_WIDTH + 2) * px
            val tagRight = minOf(barLeft + tagW, boundsRight)
            val tagBottom = minOf(barTop + drawH, boundsBottom)
            if (tagRight > barLeft && tagBottom > barTop) {
                emit(barLeft, barTop, tagRight, tagBottom, colors.outline)
            }
            val textOriginX = barLeft + px
            val textOriginY = barTop + px
            PixelFont.forEachInk("HP", 0, 0) { gx, gy ->
                val x0 = maxOf(textOriginX + gx * px, boundsLeft)
                val y0 = maxOf(textOriginY + gy * px, boundsTop)
                val x1 = minOf(textOriginX + (gx + 1) * px, boundsRight)
                val y1 = minOf(textOriginY + (gy + 1) * px, boundsBottom)
                if (x1 > x0 && y1 > y0) {
                    emit(x0, y0, x1, y1, colors.labelColor)
                }
            }
            barLeft += tagW
        }

        val bezelRight = boundsRight
        if (bezelRight - barLeft < px * 4) return

        val bezelTop = maxOf(barTop + px, boundsTop)
        val bezelBottom = minOf(barTop + (LOGICAL_HEIGHT - 1) * px, boundsBottom)
        if (bezelRight <= barLeft || bezelBottom <= bezelTop) return

        emit(barLeft, bezelTop, bezelRight, bezelBottom, colors.outline)

        val trackLeft = barLeft + px
        val trackRight = bezelRight - px
        val trackTop = maxOf(bezelTop + px, boundsTop)
        val trackBottom = minOf(bezelBottom - px, boundsBottom)
        val trackLogicalW = ((trackRight - trackLeft) / px).coerceAtLeast(0)
        if (trackLogicalW <= 0 || trackBottom <= trackTop) return

        emit(trackLeft, trackTop, trackRight, trackBottom, colors.emptyTrack)

        val filledLogical = scaledFillPixels(currentHp, maxHp, trackLogicalW)
        if (filledLogical > 0) {
            val fillRight = if (filledLogical >= trackLogicalW) {
                trackRight
            } else {
                minOf(trackLeft + filledLogical * px, trackRight)
            }
            val hiBottom = minOf(trackTop + px, trackBottom)
            if (hiBottom > trackTop && fillRight > trackLeft) {
                emit(trackLeft, trackTop, fillRight, hiBottom, colors.highlight)
            }
            if (trackBottom > hiBottom && fillRight > trackLeft) {
                emit(trackLeft, hiBottom, fillRight, trackBottom, colors.main)
            }
        }
    }
}

/** Accessible high-contrast pixel status badge specification. */
data class PixelStatusStyle(
    val code: String,
    val fullName: String,
    val fillColor: Int,
    val textColor: Int,
    val borderColor: Int
)

/** Clean-room pixel status badge palette (`>= 4.5:1` foreground/background contrast). */
object PixelStatusPalette {
    const val BORDER = 0xFF141C26.toInt()
    private const val LIGHT_TEXT = 0xFFF8F8F8.toInt()
    private const val DARK_TEXT = 0xFF141A22.toInt()

    val PSN = PixelStatusStyle("PSN", "Poisoned", 0xFF8E44AD.toInt(), LIGHT_TEXT, BORDER)
    val TOX = PixelStatusStyle("TOX", "Badly Poisoned", 0xFF6B2D8B.toInt(), LIGHT_TEXT, BORDER)
    val PAR = PixelStatusStyle("PAR", "Paralyzed", 0xFFF2C038.toInt(), DARK_TEXT, BORDER)
    val SLP = PixelStatusStyle("SLP", "Asleep", 0xFF566373.toInt(), LIGHT_TEXT, BORDER)
    val FRZ = PixelStatusStyle("FRZ", "Frozen", 0xFF2876A8.toInt(), LIGHT_TEXT, BORDER)
    val BRN = PixelStatusStyle("BRN", "Burned", 0xFFC04820.toInt(), LIGHT_TEXT, BORDER)
    val FNT = PixelStatusStyle("FNT", "Fainted", 0xFFB82E2E.toInt(), LIGHT_TEXT, BORDER)
    val UNKNOWN = PixelStatusStyle("???", "Unknown status", 0xFF4F5660.toInt(), LIGHT_TEXT, BORDER)

    fun forLabel(label: String): PixelStatusStyle = when (label.uppercase()) {
        "PSN" -> PSN
        "TOX" -> TOX
        "PAR" -> PAR
        "SLP" -> SLP
        "FRZ" -> FRZ
        "BRN" -> BRN
        "FNT" -> FNT
        else -> UNKNOWN.copy(code = label.ifBlank { "???" })
    }
}

/** Visual state of the procedural pixel Poké Ball indicator. */
enum class PixelBallState { CLOSED, OPEN, MUTED }

/**
 * Clean-room procedural Poké Ball pixel artwork (`12×12` slot badge and `7×7` compact emblem).
 * Original DualDex pixel matrices; zero bundled game sprites.
 */
object PixelPokeBallArt {
    const val SIZE = 12
    const val COMPACT_SIZE = 7
    const val SPLIT_ROW = 4
    const val TRANSPARENT = 0

    val MATRIX_12: List<String> = listOf(
        "....kkkk....",
        "..kkrrrrkk..",
        ".kRRrrrrrrk.",
        ".kRrrrrrrrk.",
        "krrrkkkkrrrk",
        "kkkkwwwwkkkk",
        "kkkkwwwwkkkk",
        "kwwwkkkkwwwk",
        ".kwwwwwwwwk.",
        ".kwwwwwwwgk.",
        "..kkggggkk..",
        "....kkkk....",
    )

    val MATRIX_OPEN_12: List<String> = listOf(
        "....kkkk....",
        "..kkrrrrkk..",
        ".kRRrrrrrrk.",
        "krrkkkkkrrrk",
        "kk.kllllk.kk",
        "....kkkk....",
        "kwwwkkkkwwwk",
        ".kwwllllwwk.",
        ".kwwwwwwwwk.",
        "..kwwwwwwgk.",
        "...kkggkk...",
        ".....kk.....",
    )

    val MATRIX_7_CLOSED: List<String> = listOf(
        "..kkk..",
        ".kRrrk.",
        "krrkrrk",
        "kkkwkkk",
        "kwwkwwk",
        ".kwwwk.",
        "..kkk..",
    )

    val MATRIX_7_OPEN: List<String> = listOf(
        "..kkk..",
        ".kRrrk.",
        "krkkkrk",
        "k.klk.k",
        "kwkkkwk",
        ".kwwwk.",
        "..kkk..",
    )

    fun matrixFor(state: PixelBallState, compact: Boolean = false): List<String> = when {
        compact && state == PixelBallState.OPEN -> MATRIX_7_OPEN
        compact -> MATRIX_7_CLOSED
        state == PixelBallState.OPEN -> MATRIX_OPEN_12
        else -> MATRIX_12
    }

    /** Returns the ARGB color for [ch] in [state], or [TRANSPARENT] (`0`) for empty cells. */
    fun colorForChar(ch: Char, state: PixelBallState): Int = when (state) {
        PixelBallState.CLOSED -> when (ch) {
            'k' -> 0xFF1D222B.toInt()
            'r' -> 0xFFE23838.toInt()
            'R' -> 0xFFF89C9C.toInt()
            'w' -> 0xFFF4F6FA.toInt()
            'g' -> 0xFFB2BAC8.toInt()
            'l' -> 0xFFF8F8F8.toInt()
            else -> TRANSPARENT
        }
        PixelBallState.OPEN -> when (ch) {
            'k' -> 0xFF1D222B.toInt()
            'r' -> 0xFFF04848.toInt()
            'R' -> 0xFFFFB2B2.toInt()
            'w' -> 0xFFFFFFFF.toInt()
            'g' -> 0xFFB8C4D4.toInt()
            'l' -> 0xFF7CEEFF.toInt()
            else -> TRANSPARENT
        }
        PixelBallState.MUTED -> when (ch) {
            'k' -> 0xFF282D38.toInt()
            'r' -> 0xFF6B7280.toInt()
            'R' -> 0xFF8C94A4.toInt()
            'w' -> 0xFFA2AAB8.toInt()
            'g' -> 0xFF6E7684.toInt()
            'l' -> 0xFF8C94A4.toInt()
            else -> TRANSPARENT
        }
    }

    /** Calls [plot] for every opaque pixel `(col, row, color)` on the ball's integer grid. */
    inline fun forEachPixel(
        state: PixelBallState,
        compact: Boolean = false,
        plot: (col: Int, row: Int, color: Int) -> Unit
    ) {
        val rows = matrixFor(state, compact)
        for (row in rows.indices) {
            val line = rows[row]
            for (col in line.indices) {
                val color = colorForChar(line[col], state)
                if (color == TRANSPARENT) continue
                plot(col, row, color)
            }
        }
    }

    /**
     * Emits integer-aligned rectangles `(left, top, right, bottom, color)` for the Poké Ball
     * centered inside `[boundsLeft, boundsTop, boundsRight, boundsBottom)`. Emits nothing when the
     * bounds cannot fit at least 1 pixel per logical cell.
     */
    inline fun forEachScaledRect(
        boundsLeft: Int,
        boundsTop: Int,
        boundsRight: Int,
        boundsBottom: Int,
        state: PixelBallState,
        compact: Boolean = false,
        emit: (left: Int, top: Int, right: Int, bottom: Int, color: Int) -> Unit
    ) {
        val w = boundsRight - boundsLeft
        val h = boundsBottom - boundsTop
        if (w <= 0 || h <= 0) return
        val size = if (compact) COMPACT_SIZE else SIZE
        val cellPx = minOf(w / size, h / size)
        if (cellPx <= 0) return
        val drawSize = size * cellPx
        val ox = boundsLeft + (w - drawSize) / 2
        val oy = boundsTop + (h - drawSize) / 2
        forEachPixel(state, compact) { col, row, color ->
            val x0 = ox + col * cellPx
            val y0 = oy + row * cellPx
            emit(x0, y0, x0 + cellPx, y0 + cellPx, color)
        }
    }
}
