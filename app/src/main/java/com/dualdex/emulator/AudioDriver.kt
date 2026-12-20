package com.dualdex.emulator

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

class AudioDriver(private val defaultSampleRate: Int = 48000) {

    @Volatile var speedMultiplier: Float = 1.0f
    @Volatile var pitchSteadyFastForwardEnabled: Boolean = true

    private val lifecycleLock = Any()
    private val audioDrainLock = Any()
    private var audioTrack: AudioTrack? = null
    private var sessionRunning: AtomicBoolean? = null
    @Volatile private var activeSessionFlag: AtomicBoolean? = null
    private var audioThread: Thread? = null
    /** Set by [shutdown]; a disposed driver never opens another AudioTrack or audio thread. */
    private var disposed = false

    val isDisposed: Boolean get() = synchronized(lifecycleLock) { disposed }

    /** Whether a playback session is currently active. */
    val isRunning: Boolean get() = synchronized(lifecycleLock) { sessionRunning?.get() == true }

    fun start() {
        synchronized(lifecycleLock) {
            if (disposed) return@synchronized
            if (sessionRunning?.get() == true) return@synchronized

        try {
            // Android native mixer runs at 48000 Hz on modern Snapdragon chipsets
            val effectiveRate = if (AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) > 0) {
                48000
            } else if (AudioTrack.getMinBufferSize(44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) > 0) {
                44100
            } else {
                defaultSampleRate
            }

            // Instruct native host to resample mGBA's 65536 Hz stream to this exact rate in C
            LibretroCoreCoordinator.defaultInstance.setTargetAudioSampleRate(effectiveRate)

            val minBufferSize = AudioTrack.getMinBufferSize(
                effectiveRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufferSize = minBufferSize.coerceAtLeast(4096)

            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(effectiveRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }

            val track = builder.build()
            track.play()
            val processor = PitchSteadyAudioProcessor(sampleRate = effectiveRate, channels = 2)
            val runFlag = AtomicBoolean(true)
            audioTrack = track
            sessionRunning = runFlag
            synchronized(audioDrainLock) {
                activeSessionFlag = runFlag
            }

            // Each session owns its own runFlag, AudioTrack, and WSOLA processor so a slow-exiting
            // previous worker can never be re-enabled by a later start(), drain the shared native
            // PCM ring after stop()/restart, or write into a new track.
            audioThread = Thread({
                val sampleBuf = ShortArray(1024)
                val ffOutputBuf = ShortArray(4096)
                var wasFastForwardActive = false

                try {
                    while (runFlag.get()) {
                        val currentSpeed = speedMultiplier
                        val ffActive = pitchSteadyFastForwardEnabled &&
                            currentSpeed > PitchSteadyAudioProcessor.BYPASS_SPEED_THRESHOLD
                        if (wasFastForwardActive && !ffActive) {
                            processor.reset()
                        }
                        wasFastForwardActive = ffActive

                        val count = synchronized(audioDrainLock) {
                            if (!runFlag.get() || activeSessionFlag !== runFlag) 0
                            else LibretroCoreCoordinator.defaultInstance.getAudioSamples(sampleBuf)
                        }
                        if (!runFlag.get() || activeSessionFlag !== runFlag) break
                        if (count > 0) {
                            try {
                                if (ffActive) {
                                    val outCount = processor.process(sampleBuf, count, ffOutputBuf, currentSpeed)
                                    if (outCount > 0 && runFlag.get()) {
                                        track.write(ffOutputBuf, 0, outCount)
                                    }
                                } else {
                                    track.write(sampleBuf, 0, count)
                                }
                            } catch (e: Exception) {
                                // ignore write error during track shutdown
                            }
                        } else {
                            try {
                                Thread.sleep(1)
                            } catch (e: InterruptedException) {
                                break
                            }
                        }
                    }
                } finally {
                    processor.reset()
                    try {
                        track.stop()
                    } catch (_: Exception) {
                    }
                    try {
                        track.release()
                    } catch (_: Exception) {
                    }
                }
            }, "DualDexAudioThread").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }

            Log.i("DualDexAudio", "AudioDriver started (native resampled to ${effectiveRate}Hz, low-latency mode)")
        } catch (e: Exception) {
            Log.e("DualDexAudio", "Failed to start AudioDriver: ${e.message}")
        }
        }
    }

    fun updateSampleRate() {
        synchronized(lifecycleLock) {
            stop()
            start()
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            synchronized(audioDrainLock) {
                sessionRunning?.set(false)
                sessionRunning = null
                activeSessionFlag = null
            }
            val track = audioTrack
            audioTrack = null
            // Pause/flush/stop the track before joining so any blocking AudioTrack.write() unblocks immediately.
            try {
                track?.pause()
                track?.flush()
                track?.stop()
            } catch (_: Exception) {
            }
            val thread = audioThread
            audioThread = null
            thread?.interrupt()
            try {
                thread?.join(300)
            } catch (_: InterruptedException) {
            }
            Log.i("DualDexAudio", "AudioDriver stopped")
        }
    }

    /**
     * Permanently ends this driver: stops and releases any playback and turns every later
     * [start] (for example from a ROM switch still in flight) into a no-op. Idempotent.
     */
    fun shutdown() {
        synchronized(lifecycleLock) {
            disposed = true
            stop()
        }
    }
}
