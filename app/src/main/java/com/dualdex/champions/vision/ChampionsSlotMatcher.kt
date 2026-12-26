package com.dualdex.champions.vision

import kotlin.math.min

/** What the matcher compares: a 64-bit difference hash for the shape and a coarse histogram for the colours. */
class ImageSignature private constructor(val dHash: Long, private val histogram: FloatArray) {
    /** 0..1. Unrelated images differ in about half of the 32 of 64 hash bits, which scores 0 and not 0.5. */
    fun similarity(other: ImageSignature): Float {
        val shape = (1f - java.lang.Long.bitCount(dHash xor other.dHash) / 32f).coerceAtLeast(0f)
        val color = histogram.indices.sumOf { min(histogram[it], other.histogram[it]).toDouble() }.toFloat()
        return (SHAPE_WEIGHT * shape + (1f - SHAPE_WEIGHT) * color).coerceIn(0f, 1f)
    }

    companion object {
        private const val SHAPE_WEIGHT = 0.6f
        private const val HASH_COLUMNS = 9
        private const val HASH_ROWS = 8
        private const val HUES = 8
        private const val GREYS = 4

        /** Null when the image is black or flat, or too small: such an image identifies nothing. */
        fun of(image: ArgbFrame): ImageSignature? {
            if (image.width < HASH_COLUMNS || image.height < HASH_ROWS || ChampionsHpBarEstimator.isBlackOrSecureFrame(image)) return null
            return ImageSignature(differenceHash(image), histogram(image))
        }

        /** Bit set where a cell of the 9x8 brightness grid is darker than its right neighbour. */
        private fun differenceHash(image: ArgbFrame): Long {
            var hash = 0L
            for (row in 0 until HASH_ROWS) {
                val cells = LongArray(HASH_COLUMNS) { meanBrightness(image, it, row) }
                for (column in 0 until HASH_COLUMNS - 1) hash = (hash shl 1) or (if (cells[column] < cells[column + 1]) 1L else 0L)
            }
            return hash
        }

        private fun meanBrightness(image: ArgbFrame, column: Int, row: Int): Long {
            val xs = column * image.width / HASH_COLUMNS until (column + 1) * image.width / HASH_COLUMNS
            val ys = row * image.height / HASH_ROWS until (row + 1) * image.height / HASH_ROWS
            var sum = 0L
            for (y in ys) for (x in xs) {
                val pixel = image[x, y]
                sum += 299L * (pixel shr 16 and 0xFF) + 587L * (pixel shr 8 and 0xFF) + 114L * (pixel and 0xFF)
            }
            return sum / (xs.count() * ys.count())
        }

        /** Hue in [HUES] steps, each split into pale and strong, then [GREYS] steps of brightness for colourless pixels. */
        private fun histogram(image: ArgbFrame): FloatArray {
            val bins = FloatArray(HUES * 2 + GREYS)
            for (pixel in image.pixels) {
                val hsv = Hsv(pixel)
                val bin = if (hsv.saturation < 0.15f || hsv.value < 0.1f) {
                    HUES * 2 + (hsv.value * GREYS).toInt().coerceAtMost(GREYS - 1)
                } else {
                    (hsv.hue / 360f * HUES).toInt().coerceAtMost(HUES - 1) * 2 + if (hsv.saturation >= 0.55f) 1 else 0
                }
                bins[bin]++
            }
            return FloatArray(bins.size) { bins[it] / image.pixels.size }
        }
    }
}

/** A reference picture supplied by the caller. DualDex ships none. A species may have several. */
class SlotTemplate(val species: String, image: ArgbFrame) {
    internal val signature: ImageSignature = requireNotNull(ImageSignature.of(image)) { "The template for $species is blank or too small" }

    init {
        require(species.isNotBlank()) { "A template needs a species" }
    }
}

data class SlotCandidate(val species: String, val confidence: Float)

enum class SlotAbstention { NO_TEMPLATES, UNREADABLE_IMAGE, LOW_CONFIDENCE, AMBIGUOUS }

/**
 * @property candidates the best score of every species, best first, also when abstaining: they are
 *   suggestions for manual correction.
 * @property species the recognised species, or null for UNKNOWN; then [abstention] says why.
 */
data class SlotMatch(val candidates: List<SlotCandidate>, val species: String?, val abstention: SlotAbstention?) {
    val confidence: Float get() = candidates.firstOrNull()?.confidence ?: 0f
}

/** Compares a cropped slot with caller-supplied templates, and prefers no answer over a doubtful one. */
class ChampionsSlotMatcher(
    private val templates: List<SlotTemplate>,
    private val minConfidence: Float = 0.8f,
    /** The best species must beat the second best one by this much. An exact tie is ambiguous even at 0. */
    private val minMargin: Float = 0.08f
) {
    init {
        require(minConfidence in 0f..1f && minMargin in 0f..1f) { "Thresholds must be in 0..1" }
    }

    fun match(slot: ArgbFrame): SlotMatch {
        if (templates.isEmpty()) return SlotMatch(emptyList(), null, SlotAbstention.NO_TEMPLATES)
        val signature = ImageSignature.of(slot) ?: return SlotMatch(emptyList(), null, SlotAbstention.UNREADABLE_IMAGE)
        val candidates = templates.groupBy { it.species }
            .map { (species, own) -> SlotCandidate(species, own.maxOf { it.signature.similarity(signature) }) }
            .sortedWith(compareByDescending<SlotCandidate> { it.confidence }.thenBy { it.species })
        val best = candidates.first()
        val margin = if (candidates.size > 1) best.confidence - candidates[1].confidence else Float.MAX_VALUE
        val abstention = when {
            best.confidence < minConfidence -> SlotAbstention.LOW_CONFIDENCE
            margin <= 0f || margin < minMargin -> SlotAbstention.AMBIGUOUS
            else -> null
        }
        return SlotMatch(candidates, best.species.takeIf { abstention == null }, abstention)
    }
}
