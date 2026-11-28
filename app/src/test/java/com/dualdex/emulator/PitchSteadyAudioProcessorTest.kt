package com.dualdex.emulator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class PitchSteadyAudioProcessorTest {

    private val sampleRate = 48000
    private val channels = 2

    private fun generateStereoSine(
        freqHz: Double,
        durationSeconds: Double,
        amplitude: Double = 16000.0
    ): ShortArray {
        val totalFrames = (sampleRate * durationSeconds).roundToInt()
        val pcm = ShortArray(totalFrames * channels)
        val twoPiFOverFs = 2.0 * PI * freqHz / sampleRate.toDouble()
        for (f in 0 until totalFrames) {
            val v = (sin(twoPiFOverFs * f) * amplitude)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            pcm[f * 2] = v
            pcm[f * 2 + 1] = v
        }
        return pcm
    }

    private fun estimateFrequencyHz(stereoPcm: ShortArray, skipFrames: Int = 480): Double {
        val totalFrames = stereoPcm.size / channels
        assertTrue("Expected enough frames for frequency estimation", totalFrames > skipFrames + 480)
        var crossings = 0
        var firstCrossingFrame = -1.0
        var lastCrossingFrame = -1.0

        for (f in (skipFrames + 1) until totalFrames) {
            val prev = stereoPcm[(f - 1) * channels].toDouble()
            val curr = stereoPcm[f * channels].toDouble()
            if (prev <= 0.0 && curr > 0.0) {
                val frac = -prev / (curr - prev)
                val exactFrame = (f - 1).toDouble() + frac
                if (firstCrossingFrame < 0.0) {
                    firstCrossingFrame = exactFrame
                } else {
                    crossings++
                }
                lastCrossingFrame = exactFrame
            }
        }
        assertTrue("Expected multiple rising zero crossings", crossings >= 10)
        val spanSeconds = (lastCrossingFrame - firstCrossingFrame) / sampleRate.toDouble()
        return crossings.toDouble() / spanSeconds
    }

    @Test
    fun oneXAndBelowThresholdReturnBitExactPassthrough() {
        val processor = PitchSteadyAudioProcessor(sampleRate = sampleRate, channels = channels)
        val input = generateStereoSine(440.0, 0.1)

        val out1x = processor.process(input, 1.0f)
        assertSame("1x passthrough should return exact input reference", input, out1x)

        val outNearOne = processor.process(input, 1.05f)
        assertSame("<= 1.05x should bypass with zero copy", input, outNearOne)

        val outNan = processor.process(input, Float.NaN)
        assertSame("NaN speed should fail safe to 1x bypass", input, outNan)

        val preAllocated = ShortArray(input.size)
        val written = processor.process(input, input.size, preAllocated, 1.0f)
        assertEquals(input.size, written)
        assertArrayEquals(input, preAllocated)
    }

    @Test
    fun twoXAndFourXPreserve440HzPitchAndShrinkDuration() {
        val input = generateStereoSine(440.0, durationSeconds = 2.0, amplitude = 16000.0)

        for (speed in listOf(2.0f, 4.0f)) {
            val processor = PitchSteadyAudioProcessor(sampleRate = sampleRate, channels = channels)
            val output = processor.process(input, speed)

            val expectedSize = input.size.toDouble() / speed.toDouble()
            val ratioError = abs(output.size - expectedSize) / expectedSize
            assertTrue(
                "Output length ${output.size} should match expected ~$expectedSize at ${speed}x (err=$ratioError)",
                ratioError < 0.10
            )

            val measuredHz = estimateFrequencyHz(output)
            assertTrue(
                "Pitch at ${speed}x must stay near 440 Hz (measured=$measuredHz Hz)",
                abs(measuredHz - 440.0) <= 44.0
            )

            var peak = 0
            for (s in output) {
                val a = abs(s.toInt())
                if (a > peak) peak = a
            }
            assertTrue("Output must not collapse to silence at ${speed}x (peak=$peak)", peak > 8000)
            assertTrue("Output must stay bounded without clipping distortion (peak=$peak)", peak <= 18000)
        }
    }

    @Test
    fun streamingAudioDriverChunkSizesPreservePitchAndResetCleanly() {
        val input = generateStereoSine(440.0, durationSeconds = 1.5, amplitude = 14000.0)
        val processor = PitchSteadyAudioProcessor(sampleRate = sampleRate, channels = channels)
        val chunkOut = ShortArray(4096)
        val collected = ArrayList<Short>(input.size / 2)

        var offset = 0
        val chunkSize = 1024 // matches AudioDriver sampleBuf size (512 stereo frames)
        while (offset < input.size) {
            val len = minOf(chunkSize, input.size - offset)
            val slice = input.copyOfRange(offset, offset + len)
            val written = processor.process(slice, len, chunkOut, 2.0f)
            for (i in 0 until written) {
                collected.add(chunkOut[i])
            }
            offset += len
        }

        val streamedOut = collected.toShortArray()
        val expectedSize = input.size / 2.0
        assertTrue(abs(streamedOut.size - expectedSize) / expectedSize < 0.10)
        val measuredHz = estimateFrequencyHz(streamedOut)
        assertTrue("Streamed 2x pitch should stay near 440 Hz (measured=$measuredHz)", abs(measuredHz - 440.0) <= 44.0)

        // Reset restores clean initial state identical to a fresh processor.
        processor.reset()
        val fresh = PitchSteadyAudioProcessor(sampleRate = sampleRate, channels = channels)
        val probe = generateStereoSine(440.0, durationSeconds = 0.25, amplitude = 12000.0)
        assertArrayEquals(fresh.process(probe, 2.0f), processor.process(probe, 2.0f))
    }

    @Test
    fun extremeAmplitudeDoesNotOverflowInt16() {
        val processor = PitchSteadyAudioProcessor(sampleRate = sampleRate, channels = channels)
        val fullScale = generateStereoSine(440.0, durationSeconds = 0.5, amplitude = 32767.0)
        val out = processor.process(fullScale, 2.5f)
        assertTrue(out.isNotEmpty())
        // Ensure zero polarity-flip wraparound (consecutive sample jumps on a 440 Hz wave at 48 kHz are small).
        var maxStep = 0
        for (f in 1 until (out.size / channels)) {
            val delta = abs(out[f * channels].toInt() - out[(f - 1) * channels].toInt())
            if (delta > maxStep) maxStep = delta
        }
        assertTrue("Full-scale output should not suffer int16 overflow wraparound (maxStep=$maxStep)", maxStep < 8000)
    }
}
