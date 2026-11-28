package com.dualdex.emulator

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Clean-room WSOLA (Waveform Similarity Overlap-Add) time-scale compressor for
 * interleaved 16-bit PCM audio.
 *
 * Compresses audio duration during fast-forward (`speedMultiplier > 1.05f`) while
 * preserving the original musical pitch and minimizing phase discontinuities via
 * normalized cross-correlation over a ±4 ms search window.
 *
 * Designed for zero per-call heap allocations in the real-time audio loop when
 * invoked via [process] with a pre-allocated output buffer.
 */
class PitchSteadyAudioProcessor(
    val sampleRate: Int = 48000,
    val channels: Int = 2
) {
    companion object {
        const val BYPASS_SPEED_THRESHOLD = 1.05f
        const val MIN_SPEED = 1.0f
        const val MAX_SPEED = 8.0f
    }

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(channels >= 1) { "channels must be >= 1" }
    }

    // ~20 ms Hann window, rounded to an even frame count for exact 50% COLA overlap.
    val windowFrames: Int =
        (((sampleRate * 0.020f).roundToInt() / 2) * 2).coerceAtLeast(32)
    val synthesisHopFrames: Int = windowFrames / 2

    // ±4 ms waveform similarity search radius.
    val searchRadiusFrames: Int =
        (sampleRate * 0.004f).roundToInt().coerceAtLeast(1)

    private val hannWindow = FloatArray(windowFrames).also { win ->
        val twoPiOverN = (2.0 * PI) / windowFrames.toDouble()
        for (i in 0 until windowFrames) {
            win[i] = (0.5 * (1.0 - cos(twoPiOverN * i))).toFloat()
        }
    }

    private val overlapTail = FloatArray(synthesisHopFrames * channels)
    private val naturalRefMono = FloatArray(synthesisHopFrames)
    private var naturalRefEnergy = 0f

    private val inputCapacityFrames: Int =
        maxOf(4096, (windowFrames + searchRadiusFrames * 2) * 2)
    private val inputBuf = ShortArray(inputCapacityFrames * channels)
    private var bufferedFrames = 0
    private var nominalFrameOffset = 0
    private var nominalPosAccum = 0.0
    private var hasPreviousFrame = false

    fun reset() {
        bufferedFrames = 0
        nominalFrameOffset = 0
        nominalPosAccum = 0.0
        hasPreviousFrame = false
        naturalRefEnergy = 0f
        overlapTail.fill(0f)
        naturalRefMono.fill(0f)
    }

    /**
     * Convenience overload that returns [input] unchanged (zero-copy passthrough) when
     * [speedMultiplier] <= [BYPASS_SPEED_THRESHOLD], or a newly sized array of time-compressed
     * samples otherwise.
     */
    fun process(input: ShortArray, speedMultiplier: Float): ShortArray {
        if (speedMultiplier.isNaN() || speedMultiplier <= BYPASS_SPEED_THRESHOLD) {
            resetIfActive()
            return input
        }
        if (input.isEmpty()) return ShortArray(0)

        val clampedSpeed = speedMultiplier.coerceIn(MIN_SPEED, MAX_SPEED)
        val inputFrames = input.size / channels
        val totalFrames = bufferedFrames + inputFrames
        val minStepFrames = (synthesisHopFrames * clampedSpeed).toInt().coerceAtLeast(1)
        val maxSteps = (totalFrames / minStepFrames) + 4
        val out = ShortArray(maxSteps * synthesisHopFrames * channels)
        val written = process(input, inputFrames * channels, out, clampedSpeed)
        return if (written == out.size) out else out.copyOf(written)
    }

    /**
     * Zero-allocation streaming processor for the real-time audio thread.
     *
     * Reads [inputCount] interleaved samples from [input] and writes processed interleaved
     * samples into [output], returning the number of `Short` samples written.
     */
    fun process(
        input: ShortArray,
        inputCount: Int = input.size,
        output: ShortArray,
        speedMultiplier: Float
    ): Int {
        val validCount = (inputCount.coerceIn(0, input.size) / channels) * channels
        if (speedMultiplier.isNaN() || speedMultiplier <= BYPASS_SPEED_THRESHOLD) {
            resetIfActive()
            val copyCount = minOf(validCount, output.size)
            if (copyCount > 0 && input !== output) {
                System.arraycopy(input, 0, output, 0, copyCount)
            }
            return copyCount
        }
        if (validCount == 0) return 0

        val effectiveSpeed = speedMultiplier.coerceIn(MIN_SPEED, MAX_SPEED)
        val inFramesTotal = validCount / channels
        val hopShorts = synthesisHopFrames * channels
        var inFrameCursor = 0
        var outShortPos = 0

        while (true) {
            if (outShortPos + hopShorts > output.size) break

            val skipDirect = (nominalFrameOffset - searchRadiusFrames).coerceAtLeast(0)
            if (bufferedFrames == 0 && skipDirect > 0 && inFrameCursor < inFramesTotal) {
                val skipped = minOf(skipDirect, inFramesTotal - inFrameCursor)
                inFrameCursor += skipped
                nominalFrameOffset -= skipped
            }

            if (inFrameCursor < inFramesTotal && bufferedFrames < inputCapacityFrames) {
                val copyFrames = minOf(inFramesTotal - inFrameCursor, inputCapacityFrames - bufferedFrames)
                System.arraycopy(
                    input,
                    inFrameCursor * channels,
                    inputBuf,
                    bufferedFrames * channels,
                    copyFrames * channels
                )
                bufferedFrames += copyFrames
                inFrameCursor += copyFrames
            }

            var stepRan = false
            while (outShortPos + hopShorts <= output.size) {
                val requiredFrames = if (!hasPreviousFrame) {
                    nominalFrameOffset + windowFrames
                } else {
                    nominalFrameOffset + searchRadiusFrames + windowFrames
                }
                if (bufferedFrames < requiredFrames) break

                val bestPos = if (!hasPreviousFrame) {
                    nominalFrameOffset
                } else {
                    findBestMatchPos()
                }

                synthesizeHop(bestPos, output, outShortPos)
                outShortPos += hopShorts
                updateOverlapTailAndRef(bestPos)
                hasPreviousFrame = true

                nominalPosAccum += synthesisHopFrames.toDouble() * effectiveSpeed
                val advance = nominalPosAccum.toInt()
                nominalPosAccum -= advance
                nominalFrameOffset += advance
                stepRan = true
            }

            val discard = (nominalFrameOffset - searchRadiusFrames)
                .coerceAtLeast(0)
                .coerceAtMost(bufferedFrames)
            if (discard > 0) {
                val rem = bufferedFrames - discard
                if (rem > 0) {
                    System.arraycopy(inputBuf, discard * channels, inputBuf, 0, rem * channels)
                }
                bufferedFrames = rem
                nominalFrameOffset -= discard
            }

            if (inFrameCursor >= inFramesTotal && !stepRan) {
                break
            }
        }

        return outShortPos
    }

    private fun resetIfActive() {
        if (hasPreviousFrame || bufferedFrames > 0 || nominalFrameOffset != 0 || nominalPosAccum != 0.0) {
            reset()
        }
    }

    private fun findBestMatchPos(): Int {
        if (naturalRefEnergy <= 1e-3f) {
            return nominalFrameOffset
        }

        val minDelta = -minOf(searchRadiusFrames, nominalFrameOffset)
        val maxDelta = searchRadiusFrames
        var bestDelta = 0
        var bestScore = Float.NEGATIVE_INFINITY

        for (delta in minDelta..maxDelta) {
            val candStart = nominalFrameOffset + delta
            var dot = 0f
            var candEnergy = 0f
            if (channels == 2) {
                var idx = candStart * 2
                for (f in 0 until synthesisHopFrames) {
                    val cSample = (inputBuf[idx].toInt() + inputBuf[idx + 1].toInt()).toFloat()
                    idx += 2
                    dot += naturalRefMono[f] * cSample
                    candEnergy += cSample * cSample
                }
            } else if (channels == 1) {
                for (f in 0 until synthesisHopFrames) {
                    val cSample = inputBuf[candStart + f].toFloat()
                    dot += naturalRefMono[f] * cSample
                    candEnergy += cSample * cSample
                }
            } else {
                for (f in 0 until synthesisHopFrames) {
                    val base = (candStart + f) * channels
                    var sum = 0f
                    for (c in 0 until channels) {
                        sum += inputBuf[base + c].toFloat()
                    }
                    dot += naturalRefMono[f] * sum
                    candEnergy += sum * sum
                }
            }

            if (candEnergy <= 1e-3f) continue
            val score = dot / sqrt(candEnergy)
            if (score > bestScore) {
                bestScore = score
                bestDelta = delta
            }
        }

        return nominalFrameOffset + bestDelta
    }

    private fun synthesizeHop(bestPos: Int, output: ShortArray, outShortPos: Int) {
        var outIdx = outShortPos
        for (f in 0 until synthesisHopFrames) {
            val wIn = hannWindow[f]
            val inBase = (bestPos + f) * channels
            val tailBase = f * channels
            for (c in 0 until channels) {
                val prevTail = if (hasPreviousFrame) overlapTail[tailBase + c] else 0f
                val sample = inputBuf[inBase + c].toFloat() * wIn + prevTail
                output[outIdx++] = sample
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }
    }

    private fun updateOverlapTailAndRef(bestPos: Int) {
        var refEnergy = 0f
        for (f in 0 until synthesisHopFrames) {
            val wOut = hannWindow[synthesisHopFrames + f]
            val inBase = (bestPos + synthesisHopFrames + f) * channels
            val tailBase = f * channels
            var monoSum = 0f
            for (c in 0 until channels) {
                val s = inputBuf[inBase + c].toFloat()
                overlapTail[tailBase + c] = s * wOut
                monoSum += s
            }
            naturalRefMono[f] = monoSum
            refEnergy += monoSum * monoSum
        }
        naturalRefEnergy = refEnergy
    }
}
