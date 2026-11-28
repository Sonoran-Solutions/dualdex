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

    /** Computes nested staircase corner steps inset by [insetPixels] inside [outerSteps]. */
    fun innerCornerSteps(outerSteps: IntArray, insetPixels: Int): IntArray {
        val safeInset = insetPixels.coerceAtLeast(0)
        if (safeInset == 0) return outerSteps.copyOf()
        val remainingRows = (outerSteps.size - safeInset).coerceAtLeast(0)
        if (remainingRows == 0) return IntArray(0)
        return IntArray(remainingRows) { idx ->
            (outerSteps[idx] - safeInset).coerceAtLeast(0)
        }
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

/** Pure JVM threshold and pixel-fill math for GBA-style HP bars. */
object PixelHpBarMath {
    const val OUTLINE = 0xFF1A2430.toInt()
    const val EMPTY_TRACK = 0xFF3A4652.toInt()
    const val LABEL = 0xFFF8D048.toInt()
    const val GREEN = 0xFF4CC878.toInt()
    const val GREEN_HI = 0xFF9CF0B4.toInt()
    const val YELLOW = 0xFFF0C030.toInt()
    const val YELLOW_HI = 0xFFFFE890.toInt()
    const val RED = 0xFFF05040.toInt()
    const val RED_HI = 0xFFFFA090.toInt()

    fun levelFor(currentHp: Int, maxHp: Int): HpBarLevel =
        PartySlotModel.hpBarLevel(currentHp, maxHp)

    fun scaledFillPixels(currentHp: Int, maxHp: Int, trackWidthPixels: Int): Int {
        if (trackWidthPixels <= 0) return 0
        return PartySlotModel.scaledHp(currentHp, maxHp, trackWidthPixels)
    }

    fun colorsFor(level: HpBarLevel): PixelHpBarColors = when (level) {
        HpBarLevel.GREEN -> PixelHpBarColors(GREEN, GREEN_HI, OUTLINE, EMPTY_TRACK, LABEL)
        HpBarLevel.YELLOW -> PixelHpBarColors(YELLOW, YELLOW_HI, OUTLINE, EMPTY_TRACK, LABEL)
        HpBarLevel.RED -> PixelHpBarColors(RED, RED_HI, OUTLINE, EMPTY_TRACK, LABEL)
        HpBarLevel.EMPTY -> PixelHpBarColors(EMPTY_TRACK, EMPTY_TRACK, OUTLINE, EMPTY_TRACK, LABEL)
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

    fun colorForChar(ch: Char, state: PixelBallState): Int? = when (state) {
        PixelBallState.CLOSED -> when (ch) {
            'k' -> 0xFF1D222B.toInt()
            'r' -> 0xFFE23838.toInt()
            'R' -> 0xFFF89C9C.toInt()
            'w' -> 0xFFF4F6FA.toInt()
            'g' -> 0xFFB2BAC8.toInt()
            'l' -> 0xFFF8F8F8.toInt()
            else -> null
        }
        PixelBallState.OPEN -> when (ch) {
            'k' -> 0xFF1D222B.toInt()
            'r' -> 0xFFF04848.toInt()
            'R' -> 0xFFFFB2B2.toInt()
            'w' -> 0xFFFFFFFF.toInt()
            'g' -> 0xFFB8C4D4.toInt()
            'l' -> 0xFF7CEEFF.toInt()
            else -> null
        }
        PixelBallState.MUTED -> when (ch) {
            'k' -> 0xFF282D38.toInt()
            'r' -> 0xFF6B7280.toInt()
            'R' -> 0xFF8C94A4.toInt()
            'w' -> 0xFFA2AAB8.toInt()
            'g' -> 0xFF6E7684.toInt()
            'l' -> 0xFF8C94A4.toInt()
            else -> null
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
                val color = colorForChar(line[col], state) ?: continue
                plot(col, row, color)
            }
        }
    }
}
