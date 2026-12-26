package com.dualdex.champions.vision

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * One caller-supplied image: row-major ARGB, as `Bitmap.getPixels` returns it. The vision code never
 * obtains pixels itself, and nothing here keeps a frame after the call that received it.
 */
class ArgbFrame(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        require(width > 0 && height > 0) { "Frame size must be positive, got ${width}x$height" }
        require(pixels.size.toLong() == width.toLong() * height) { "${width}x$height needs ${width.toLong() * height} pixels, got ${pixels.size}" }
    }

    operator fun get(x: Int, y: Int): Int = pixels[y * width + x]

    fun crop(rect: PixelRect): ArgbFrame {
        require(rect.right <= width && rect.bottom <= height) { "$rect is outside ${width}x$height" }
        val out = IntArray(rect.width * rect.height)
        for (row in 0 until rect.height) pixels.copyInto(out, row * rect.width, (rect.top + row) * width + rect.left, (rect.top + row) * width + rect.right)
        return ArgbFrame(rect.width, rect.height, out)
    }
}

/** Never empty and never negative; `right` and `bottom` are exclusive. */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    init {
        require(left >= 0 && top >= 0 && right > left && bottom > top) { "Invalid pixel rectangle $left,$top,$right,$bottom" }
    }

    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** A region in 0..1 of the game image. */
data class NormalizedRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    init {
        // NaN fails every comparison, so it is refused here too.
        require(left >= 0f && top >= 0f && right <= 1f && bottom <= 1f && left < right && top < bottom) {
            "Region must be a non-empty part of 0..1, got $left,$top,$right,$bottom"
        }
    }

    /** Rounded outwards, so a region is never empty, and kept inside [image]. */
    fun toPixels(image: PixelRect): PixelRect {
        val x0 = floor(left * image.width).toInt().coerceIn(0, image.width - 1)
        val y0 = floor(top * image.height).toInt().coerceIn(0, image.height - 1)
        val x1 = ceil(right * image.width).toInt().coerceIn(x0 + 1, image.width)
        val y1 = ceil(bottom * image.height).toInt().coerceIn(y0 + 1, image.height)
        return PixelRect(image.left + x0, image.top + y0, image.left + x1, image.top + y1)
    }

    companion object {
        /** Clamps a calibration that reaches over the edge; null when nothing of it is left. */
        fun clamped(left: Float, top: Float, right: Float, bottom: Float): NormalizedRect? {
            if (listOf(left, top, right, bottom).any { !it.isFinite() }) return null
            val rect = listOf(left, top, right, bottom).map { it.coerceIn(0f, 1f) }
            return if (rect[0] < rect[2] && rect[1] < rect[3]) NormalizedRect(rect[0], rect[1], rect[2], rect[3]) else null
        }
    }
}

enum class VisualSide { PLAYER, OPPONENT }

/**
 * Where things are on the Champions screen, relative to the game image. The game image has
 * [aspectRatio]; a frame of another shape is taken to show it centred between bars.
 *
 * Every value is replaceable, because Champions updates can move its UI. [PROVISIONAL] has NOT been
 * measured on real Champions frames: it is a starting point for calibration, not evidence.
 */
data class ChampionsFrameLayoutSpec(
    val aspectRatio: Float,
    val playerSlots: List<NormalizedRect>,
    val opponentSlots: List<NormalizedRect>,
    /** Active Pokémon in field order; two per side in Doubles. */
    val playerHpBars: List<NormalizedRect>,
    val opponentHpBars: List<NormalizedRect>,
    /** Same order as the HP bars. */
    val playerStatusBadges: List<NormalizedRect>,
    val opponentStatusBadges: List<NormalizedRect>,
    val fieldIndicator: NormalizedRect
) {
    init {
        require(isSupportedAspect(aspectRatio)) { "Unsupported aspect ratio $aspectRatio" }
        require(playerSlots.size == TEAM_SIZE && opponentSlots.size == TEAM_SIZE) { "Team Preview has $TEAM_SIZE slots per side" }
        require(playerHpBars.size in 1..2 && opponentHpBars.size in 1..2) { "One or two active Pokémon per side" }
        require(playerStatusBadges.size == playerHpBars.size && opponentStatusBadges.size == opponentHpBars.size) { "One status badge per HP bar" }
    }

    fun slots(side: VisualSide) = if (side == VisualSide.PLAYER) playerSlots else opponentSlots
    fun hpBars(side: VisualSide) = if (side == VisualSide.PLAYER) playerHpBars else opponentHpBars

    /** The part of a [width] x [height] frame that shows the game, or null for a frame that cannot be a landscape game image. */
    fun gameImage(width: Int, height: Int): PixelRect? {
        if (width < MIN_WIDTH || height < MIN_HEIGHT || !isSupportedAspect(width.toFloat() / height)) return null
        val frameAspect = width.toFloat() / height
        // Rounding of one pixel is not a letterbox.
        if (abs(frameAspect - aspectRatio) * height < 1f) return PixelRect(0, 0, width, height)
        return if (frameAspect > aspectRatio) {
            val used = (height * aspectRatio).toInt().coerceIn(1, width)
            val left = (width - used) / 2
            PixelRect(left, 0, left + used, height)
        } else {
            val used = (width / aspectRatio).toInt().coerceIn(1, height)
            val top = (height - used) / 2
            PixelRect(0, top, width, top + used)
        }
    }

    companion object {
        const val TEAM_SIZE = 6
        const val MIN_WIDTH = 320
        const val MIN_HEIGHT = 180
        private const val MIN_ASPECT = 1.25f
        private const val MAX_ASPECT = 2.5f

        fun isSupportedAspect(aspect: Float): Boolean = aspect in MIN_ASPECT..MAX_ASPECT

        private fun column(left: Float, right: Float) = List(TEAM_SIZE) { row ->
            val top = 0.14f + row * 0.125f
            NormalizedRect(left, top, right, top + 0.11f)
        }

        /** Uncalibrated 16:9 defaults; see the class documentation. */
        val PROVISIONAL = ChampionsFrameLayoutSpec(
            aspectRatio = 16f / 9f,
            playerSlots = column(0.06f, 0.14f),
            opponentSlots = column(0.86f, 0.94f),
            playerHpBars = listOf(NormalizedRect(0.05f, 0.93f, 0.20f, 0.95f), NormalizedRect(0.25f, 0.93f, 0.40f, 0.95f)),
            opponentHpBars = listOf(NormalizedRect(0.60f, 0.08f, 0.75f, 0.10f), NormalizedRect(0.80f, 0.08f, 0.95f, 0.10f)),
            playerStatusBadges = listOf(NormalizedRect(0.05f, 0.96f, 0.09f, 0.99f), NormalizedRect(0.25f, 0.96f, 0.29f, 0.99f)),
            opponentStatusBadges = listOf(NormalizedRect(0.60f, 0.11f, 0.64f, 0.14f), NormalizedRect(0.80f, 0.11f, 0.84f, 0.14f)),
            fieldIndicator = NormalizedRect(0.42f, 0.02f, 0.58f, 0.08f)
        )
    }
}
