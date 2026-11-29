package com.dualdex.emulator

import com.dualdex.retroachievements.RaHardcorePolicy
import java.io.ByteArrayOutputStream

/**
 * Clean-room XOR + zero-run RLE codec for consecutive emulator save-state snapshots.
 *
 * Wire format:
 * - `MODE_RAW (0x00)` + exact raw bytes of `curr`.
 * - `MODE_XOR_RLE (0x01)` + 4-byte big-endian `curr.size` + run-length stream over
 *   `curr[i] xor prev[i]` (zero-extending `prev` if `curr.size > prev.size`):
 *   - `0x01..0x7F`: literal run of `tag` XOR bytes
 *   - `0x80..0xFE`: zero run of `(tag - 0x80) + 1` bytes (`1..127`)
 *   - `0xFF` + ULEB128 count: long zero run (`>= 128`)
 */
object RewindCodec {
    private const val MODE_RAW: Byte = 0x00
    private const val MODE_XOR_RLE: Byte = 0x01

    private const val MAX_SHORT_RUN = 127

    fun encode(prev: ByteArray, curr: ByteArray): ByteArray {
        val n = curr.size
        if (n == 0) {
            return byteArrayOf(MODE_RAW)
        }

        val out = ByteArrayOutputStream(minOf(n + 5, 4096))
        out.write(MODE_XOR_RLE.toInt())
        out.write((n ushr 24) and 0xFF)
        out.write((n ushr 16) and 0xFF)
        out.write((n ushr 8) and 0xFF)
        out.write(n and 0xFF)

        var i = 0
        while (i < n) {
            if (out.size() >= n) {
                return encodeRaw(curr)
            }

            if (xorByte(prev, curr, i) == 0) {
                var zeros = 1
                while (i + zeros < n && xorByte(prev, curr, i + zeros) == 0) {
                    zeros++
                }
                if (zeros <= MAX_SHORT_RUN) {
                    out.write(0x80 or (zeros - 1))
                } else {
                    out.write(0xFF)
                    writeUleb128(out, zeros)
                }
                i += zeros
            } else {
                val litStart = i
                i++
                while (i < n && (i - litStart) < MAX_SHORT_RUN) {
                    // Break before 2+ consecutive zeros; keep an isolated zero inside the literal run.
                    if (xorByte(prev, curr, i) == 0 && i + 1 < n && xorByte(prev, curr, i + 1) == 0) {
                        break
                    }
                    i++
                }
                val litLen = i - litStart
                out.write(litLen)
                for (k in litStart until i) {
                    out.write(xorByte(prev, curr, k))
                }
            }
        }

        val encoded = out.toByteArray()
        return if (encoded.size >= n) encodeRaw(curr) else encoded
    }

    fun decode(encoded: ByteArray, prev: ByteArray): ByteArray {
        require(encoded.isNotEmpty()) { "Encoded rewind delta must not be empty" }
        return when (encoded[0]) {
            MODE_RAW -> encoded.copyOfRange(1, encoded.size)
            MODE_XOR_RLE -> decodeXorRle(encoded, prev)
            else -> throw IllegalArgumentException("Unknown rewind delta mode: ${encoded[0].toInt() and 0xFF}")
        }
    }

    private fun decodeXorRle(encoded: ByteArray, prev: ByteArray): ByteArray {
        require(encoded.size >= 5) { "Truncated rewind delta header" }
        val currSize =
            ((encoded[1].toInt() and 0xFF) shl 24) or
                ((encoded[2].toInt() and 0xFF) shl 16) or
                ((encoded[3].toInt() and 0xFF) shl 8) or
                (encoded[4].toInt() and 0xFF)
        require(currSize >= 0) { "Negative rewind state size: $currSize" }

        val out = ByteArray(currSize)
        var pos = 5
        var outIdx = 0

        while (outIdx < currSize) {
            require(pos < encoded.size) { "Truncated rewind delta stream" }
            val tag = encoded[pos++].toInt() and 0xFF
            when {
                tag in 0x01..0x7F -> {
                    require(pos + tag <= encoded.size) { "Truncated literal run in rewind delta" }
                    require(tag <= currSize - outIdx) { "Literal run overflows rewind target state" }
                    for (k in 0 until tag) {
                        val p = if (outIdx < prev.size) prev[outIdx].toInt() and 0xFF else 0
                        val d = encoded[pos++].toInt() and 0xFF
                        out[outIdx++] = (d xor p).toByte()
                    }
                }
                tag in 0x80..0xFE -> {
                    val count = (tag - 0x80) + 1
                    require(count <= currSize - outIdx) { "Zero run overflows rewind target state" }
                    copyFromPrev(prev, out, outIdx, count)
                    outIdx += count
                }
                tag == 0xFF -> {
                    val (count, nextPos) = readUleb128(encoded, pos)
                    pos = nextPos
                    require(count > 0 && count <= currSize - outIdx) {
                        "Invalid long zero run length in rewind delta: $count"
                    }
                    copyFromPrev(prev, out, outIdx, count)
                    outIdx += count
                }
                else -> throw IllegalArgumentException("Invalid rewind delta tag: 0x00")
            }
        }

        require(pos == encoded.size) { "Trailing bytes in rewind delta stream" }
        return out
    }

    private fun copyFromPrev(prev: ByteArray, out: ByteArray, outIdx: Int, count: Int) {
        val prevAvail = (prev.size - outIdx).coerceAtLeast(0).coerceAtMost(count)
        if (prevAvail > 0) {
            System.arraycopy(prev, outIdx, out, outIdx, prevAvail)
        }
        // Any bytes beyond prev.size remain 0 in `out`.
    }

    private fun encodeRaw(curr: ByteArray): ByteArray {
        val out = ByteArray(curr.size + 1)
        out[0] = MODE_RAW
        System.arraycopy(curr, 0, out, 1, curr.size)
        return out
    }

    private fun xorByte(prev: ByteArray, curr: ByteArray, index: Int): Int {
        val p = if (index < prev.size) prev[index].toInt() and 0xFF else 0
        val c = curr[index].toInt() and 0xFF
        return c xor p
    }

    private fun writeUleb128(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while (true) {
            val b = v and 0x7F
            v = v ushr 7
            if (v == 0) {
                out.write(b)
                return
            }
            out.write(b or 0x80)
        }
    }

    private fun readUleb128(buf: ByteArray, startPos: Int): Pair<Int, Int> {
        var result = 0
        var shift = 0
        var pos = startPos
        while (true) {
            require(pos < buf.size) { "Truncated ULEB128 in rewind delta" }
            val b = buf[pos++].toInt() and 0xFF
            require(shift < 31 || (shift == 31 && (b and 0x7E) == 0)) {
                "ULEB128 overflow in rewind delta"
            }
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) {
                return result to pos
            }
            shift += 7
        }
    }
}

data class RewindStats(
    val frameCount: Int,
    val usedBytes: Int,
    val maxBytes: Int,
    val enabled: Boolean,
    val boundRomSha256: String?
)

/**
 * Thread-safe, memory-bounded, pure-Kotlin rewind ring buffer bound to `(romSha256, stateGeneration)`.
 *
 * Stores periodic full keyframes with XOR-RLE delta frames in between, promoting the next
 * oldest frame to a standalone keyframe whenever an oldest keyframe is evicted.
 */
class RewindBuffer(
    val maxBytes: Int = 32 * 1024 * 1024,
    val keyframeInterval: Int = 8,
    val captureIntervalFrames: Int = 30
) {
    init {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        require(keyframeInterval >= 1) { "keyframeInterval must be >= 1" }
        require(captureIntervalFrames >= 1) { "captureIntervalFrames must be >= 1" }
    }

    private class Entry(
        var isKeyframe: Boolean,
        var data: ByteArray
    )

    private val lock = Any()
    private val entries = ArrayDeque<Entry>()
    private var usedBytes: Int = 0
    private var userEnabled: Boolean = true
    private var hardcoreBlocked: Boolean = false
    private var boundRomSha256: String? = null
    private var boundStateGeneration: Long = 0L

    private val isEffectivelyEnabled: Boolean
        get() = userEnabled && !hardcoreBlocked

    fun bindSession(romSha256: String?, stateGeneration: Long) {
        val normalized = normalizeSha(romSha256)
        synchronized(lock) {
            if (normalized == null ||
                normalized != boundRomSha256 ||
                stateGeneration != boundStateGeneration
            ) {
                clearLocked()
                boundRomSha256 = normalized
                boundStateGeneration = stateGeneration
            }
        }
    }

    /**
     * Re-binds the remaining rewind stack to [newStateGeneration] after a rewind restore
     * advances the coordinator's state generation, preserving earlier snapshots for consecutive
     * rewind steps while still rejecting stale-generation pushes or pops.
     */
    fun advanceGenerationForRewind(
        romSha256: String,
        expectedOldGeneration: Long,
        newStateGeneration: Long
    ): Boolean {
        val normalized = normalizeSha(romSha256) ?: return false
        synchronized(lock) {
            if (!isEffectivelyEnabled) return false
            val boundSha = boundRomSha256 ?: return false
            if (normalized != boundSha || expectedOldGeneration != boundStateGeneration) return false
            boundStateGeneration = newStateGeneration
            return true
        }
    }

    fun setEnabled(enabled: Boolean) {
        synchronized(lock) {
            userEnabled = enabled
            if (!isEffectivelyEnabled) {
                clearLocked()
            }
        }
    }

    fun enforceHardcorePolicy(policy: RaHardcorePolicy) {
        synchronized(lock) {
            hardcoreBlocked = !policy.mayUseRewind
            if (!isEffectivelyEnabled) {
                clearLocked()
            }
        }
    }

    fun shouldCaptureFrame(frameCounter: Long): Boolean {
        synchronized(lock) {
            if (!isEffectivelyEnabled || boundRomSha256 == null || frameCounter < 0L) {
                return false
            }
            return (frameCounter % captureIntervalFrames.toLong()) == 0L
        }
    }

    fun pushState(state: ByteArray, romSha256: String, stateGeneration: Long): Boolean {
        val normalized = normalizeSha(romSha256) ?: return false
        synchronized(lock) {
            if (!isEffectivelyEnabled) return false
            val boundSha = boundRomSha256 ?: return false
            if (normalized != boundSha || stateGeneration != boundStateGeneration) return false
            if (state.isEmpty() || state.size > maxBytes) return false

            var newEntry = buildEntryLocked(state)

            while (entries.isNotEmpty() && usedBytes + newEntry.data.size > maxBytes) {
                evictOldestLocked()
            }
            if (entries.isEmpty() && !newEntry.isKeyframe) {
                newEntry = Entry(isKeyframe = true, data = state.copyOf())
            }
            if (usedBytes + newEntry.data.size > maxBytes) {
                return false
            }

            entries.addLast(newEntry)
            usedBytes += newEntry.data.size
            return true
        }
    }

    fun popState(expectedRomSha256: String, expectedStateGeneration: Long): ByteArray? {
        val normalized = normalizeSha(expectedRomSha256) ?: return null
        synchronized(lock) {
            if (!isEffectivelyEnabled) return null
            val boundSha = boundRomSha256 ?: return null
            if (normalized != boundSha || expectedStateGeneration != boundStateGeneration || entries.isEmpty()) return null

            var kfIdx = entries.lastIndex
            while (kfIdx >= 0 && !entries[kfIdx].isKeyframe) {
                kfIdx--
            }
            check(kfIdx >= 0) { "RewindBuffer invariant violated: no keyframe found" }

            if (kfIdx == entries.lastIndex) {
                val popped = entries.removeLast()
                usedBytes -= popped.data.size
                return popped.data
            }

            var prev = entries[kfIdx].data
            var curr = prev
            for (i in (kfIdx + 1)..entries.lastIndex) {
                prev = curr
                curr = RewindCodec.decode(entries[i].data, prev)
            }

            val popped = entries.removeLast()
            usedBytes -= popped.data.size
            return curr
        }
    }

    fun peekStats(): RewindStats {
        synchronized(lock) {
            return RewindStats(
                frameCount = entries.size,
                usedBytes = usedBytes,
                maxBytes = maxBytes,
                enabled = isEffectivelyEnabled,
                boundRomSha256 = boundRomSha256
            )
        }
    }

    fun clear() {
        synchronized(lock) {
            clearLocked()
        }
    }

    private fun buildEntryLocked(state: ByteArray): Entry {
        val forceKeyframe = entries.isEmpty() || deltasSinceLatestKeyframeLocked() + 1 >= keyframeInterval
        if (forceKeyframe) {
            return Entry(isKeyframe = true, data = state.copyOf())
        }
        val prev = reconstructStateAtLocked(entries.lastIndex)
        val encoded = RewindCodec.encode(prev, state)
        return if (encoded.size >= state.size) {
            Entry(isKeyframe = true, data = state.copyOf())
        } else {
            Entry(isKeyframe = false, data = encoded)
        }
    }

    private fun deltasSinceLatestKeyframeLocked(): Int {
        var count = 0
        for (i in entries.lastIndex downTo 0) {
            if (entries[i].isKeyframe) break
            count++
        }
        return count
    }

    private fun evictOldestLocked() {
        if (entries.isEmpty()) return
        val oldest = entries.removeFirst()
        usedBytes -= oldest.data.size
        if (entries.isEmpty()) {
            usedBytes = 0
            return
        }
        val next = entries.first()
        if (!next.isKeyframe) {
            val promoted = RewindCodec.decode(next.data, oldest.data)
            usedBytes += promoted.size - next.data.size
            next.isKeyframe = true
            next.data = promoted
        }
    }

    private fun reconstructStateAtLocked(targetIdx: Int): ByteArray {
        var kfIdx = targetIdx
        while (kfIdx >= 0 && !entries[kfIdx].isKeyframe) {
            kfIdx--
        }
        check(kfIdx >= 0) { "RewindBuffer invariant violated: no keyframe at or before $targetIdx" }
        var state = entries[kfIdx].data.copyOf()
        for (i in (kfIdx + 1)..targetIdx) {
            state = RewindCodec.decode(entries[i].data, state)
        }
        return state
    }

    private fun clearLocked() {
        entries.clear()
        usedBytes = 0
    }

    private fun normalizeSha(sha: String?): String? =
        sha?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
}
