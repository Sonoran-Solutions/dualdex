package com.dualdex.champions.vision

import kotlin.math.max
import kotlin.math.min

/** Hue in degrees 0..360, saturation and value in 0..1. */
internal class Hsv(argb: Int) {
    val hue: Float
    val saturation: Float
    val value: Float

    init {
        val r = (argb shr 16 and 0xFF) / 255f
        val g = (argb shr 8 and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val high = max(r, max(g, b))
        val range = high - min(r, min(g, b))
        value = high
        saturation = if (high == 0f) 0f else range / high
        hue = when {
            range == 0f -> 0f
            high == r -> ((g - b) / range * 60f + 360f) % 360f
            high == g -> (b - r) / range * 60f + 120f
            else -> (r - g) / range * 60f + 240f
        }
    }
}

enum class HpBarColor { GREEN, YELLOW, RED }

/**
 * @property ratio filled part of the bar, 0..1.
 * @property confidence share of the region's pixels that fit a bar filled up to [ratio], 0..1.
 * @property color the most common fill colour; null for an empty bar.
 */
data class HpBarReading(val ratio: Float, val confidence: Float, val color: HpBarColor?)

/**
 * Reads how full an HP bar is from its colours: a green, yellow or red fill growing from the left over
 * a dark grey track. It reports a share of the bar, never an HP number, and abstains (null) when the
 * region does not look like such a bar, or when something hides the place where the fill ends.
 *
 * An empty bar is only recognised by its outline: a plain grey region says nothing about HP.
 */
class ChampionsHpBarEstimator(private val minConfidence: Float = 0.8f) {
    init {
        require(minConfidence in 0f..1f) { "minConfidence must be in 0..1, got $minConfidence" }
    }

    private enum class Pixel { GREEN, YELLOW, RED, TRACK, OTHER }

    /** [bar] is the cropped bar region. */
    fun estimate(bar: ArgbFrame): HpBarReading? {
        if (bar.width < MIN_BAR_WIDTH || isDark(bar)) return null
        val pixels = Array(bar.pixels.size) { classify(bar.pixels[it]) }
        fun at(x: Int, y: Int) = pixels[y * bar.width + x]
        fun isFill(pixel: Pixel) = pixel <= Pixel.RED

        val fillPerColumn = IntArray(bar.width) { x -> (0 until bar.height).count { isFill(at(x, it)) } }
        // The boundary that explains most pixels: fill to its left, track to its right.
        val trackPerColumn = IntArray(bar.width) { x -> (0 until bar.height).count { at(x, it) == Pixel.TRACK } }
        val explained = IntArray(bar.width + 1)
        explained[0] = trackPerColumn.sum()
        for (x in 0 until bar.width) explained[x + 1] = explained[x] + fillPerColumn[x] - trackPerColumn[x]
        val best = explained.max()
        val boundary = explained.indexOfFirst { it == best }
        val confidence = best.toFloat() / pixels.size
        if (confidence < minConfidence) return null

        // Every boundary that explains the pixels about as well, widened by the columns next to it that show neither fill nor track.
        fun isClear(perColumn: IntArray, x: Int) = perColumn[x] * 2 > bar.height
        fun isNearBest(score: Int) = (best - score) * 2 < bar.height
        var first = explained.indexOfFirst(::isNearBest)
        var last = explained.indexOfLast(::isNearBest)
        while (first > 0 && !isClear(fillPerColumn, first - 1)) first--
        while (last < bar.width && !isClear(trackPerColumn, last)) last++
        if (last - first > maxOf(MAX_UNCERTAIN_COLUMNS, (bar.width * MAX_UNCERTAIN_SHARE).toInt())) return null

        if (boundary == 0) {
            fun isEdge(points: List<Pixel>) = points.count { it == Pixel.OTHER } >= points.size * MIN_EDGE_SHARE
            fun row(y: Int) = List(bar.width) { at(it, y) }
            fun column(x: Int) = List(bar.height) { at(x, it) }
            val isOutlined = (isEdge(row(0)) && isEdge(row(bar.height - 1))) || (isEdge(column(0)) && isEdge(column(bar.width - 1)))
            if (!isOutlined) return null
        }
        val color = pixels.filter(::isFill).groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        return HpBarReading(boundary.toFloat() / bar.width, confidence, if (boundary == 0) null else color?.let { HpBarColor.valueOf(it.name) })
    }

    private fun classify(argb: Int): Pixel {
        if (argb ushr 24 < OPAQUE) return Pixel.OTHER
        val hsv = Hsv(argb)
        return when {
            hsv.saturation <= 0.35f && hsv.value in 0.1f..0.45f -> Pixel.TRACK
            hsv.saturation < 0.45f || hsv.value < 0.4f -> Pixel.OTHER
            hsv.hue in 80f..165f -> Pixel.GREEN
            hsv.hue in 38f..80f -> Pixel.YELLOW
            hsv.hue <= 20f || hsv.hue >= 340f -> Pixel.RED
            else -> Pixel.OTHER
        }
    }

    companion object {
        private const val MIN_BAR_WIDTH = 8
        /** How far the end of the fill may be in doubt: a share of the width, but at least a blurred edge. */
        private const val MAX_UNCERTAIN_SHARE = 0.03f
        private const val MAX_UNCERTAIN_COLUMNS = 2
        private const val MIN_EDGE_SHARE = 0.8f
        private const val OPAQUE = 128
        private const val DARK_CHANNEL = 16
        private const val DARK_SHARE = 0.99f
        private const val BLANK_RANGE = 4

        /**
         * True for a frame that cannot be read: black (as Android returns for secure windows),
         * transparent, or a single flat colour. A few bright pixels, such as a cursor drawn over a
         * secure window, do not make it readable.
         */
        fun isBlackOrSecureFrame(frame: ArgbFrame): Boolean = isDark(frame) || isFlat(frame)

        private fun isDark(frame: ArgbFrame): Boolean =
            frame.pixels.count { it ushr 24 < OPAQUE || brightest(it) <= DARK_CHANNEL } >= frame.pixels.size * DARK_SHARE

        /** Every channel stays within [BLANK_RANGE] over the whole image. */
        internal fun isFlat(frame: ArgbFrame): Boolean = intArrayOf(16, 8, 0).all { shift ->
            var low = 255
            var high = 0
            for (pixel in frame.pixels) {
                val channel = pixel shr shift and 0xFF
                if (channel < low) low = channel
                if (channel > high) high = channel
            }
            high - low <= BLANK_RANGE
        }

        private fun brightest(argb: Int): Int = max(argb shr 16 and 0xFF, max(argb shr 8 and 0xFF, argb and 0xFF))
    }
}
