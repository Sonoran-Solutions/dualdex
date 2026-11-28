package com.dualdex.emulator

import com.dualdex.retroachievements.RaHardcorePolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RewindBufferTest {

    private val romA = "a1".repeat(32)
    private val romB = "b2".repeat(32)

    @Test
    fun codecRoundTripHandlesIdenticalSparseRandomAndSizeChanges() {
        val rng = Random(42)

        // 1. Identical states compress heavily and round-trip identically.
        val base = ByteArray(16 * 1024) { (it * 7 + 3).toByte() }
        val identicalEncoded = RewindCodec.encode(base, base.copyOf())
        assertTrue("Identical state should compress far smaller than raw", identicalEncoded.size < 32)
        assertArrayEquals(base, RewindCodec.decode(identicalEncoded, base))

        // 2. Sparse delta with long zero runs (>= 128) and isolated non-zero patches.
        val sparse = base.copyOf()
        for (i in 100 until 120) sparse[i] = (sparse[i].toInt() xor 0x5A).toByte()
        sparse[5000] = (sparse[5000].toInt() xor 0x01).toByte()
        sparse[5002] = (sparse[5002].toInt() xor 0x02).toByte() // isolated zero at 5001
        for (i in 12000 until 12150) sparse[i] = rng.nextInt().toByte()
        val sparseEncoded = RewindCodec.encode(base, sparse)
        assertTrue("Sparse delta should compress much smaller than raw", sparseEncoded.size < base.size / 4)
        assertArrayEquals(sparse, RewindCodec.decode(sparseEncoded, base))

        // 3. Random incompressible state triggers raw fallback and round-trips losslessly.
        val randomCurr = rng.nextBytes(4096)
        val randomEncoded = RewindCodec.encode(base.copyOf(4096), randomCurr)
        assertTrue("Incompressible state should stay bounded at raw + 1 header", randomEncoded.size <= randomCurr.size + 1)
        assertArrayEquals(randomCurr, RewindCodec.decode(randomEncoded, base.copyOf(4096)))

        // 4. Size changes: growing, shrinking, and empty states.
        val larger = ByteArray(base.size + 513) { i ->
            if (i < base.size) base[i] else (i and 0xFF).toByte()
        }
        assertArrayEquals(larger, RewindCodec.decode(RewindCodec.encode(base, larger), base))

        val smaller = base.copyOf(1024)
        assertArrayEquals(smaller, RewindCodec.decode(RewindCodec.encode(base, smaller), base))

        val empty = ByteArray(0)
        assertArrayEquals(empty, RewindCodec.decode(RewindCodec.encode(base, empty), base))
        assertArrayEquals(smaller, RewindCodec.decode(RewindCodec.encode(empty, smaller), empty))
    }

    @Test
    fun lifoPushAndPopAcrossMultipleKeyframeIntervals() {
        val buffer = RewindBuffer(maxBytes = 1024 * 1024, keyframeInterval = 8, captureIntervalFrames = 30)
        buffer.bindSession(romA, 1L)

        val expectedStates = mutableListOf<ByteArray>()
        val stateSize = 4096
        val base = ByteArray(stateSize) { (it % 251).toByte() }

        for (frame in 0 until 25) {
            val state = base.copyOf()
            // Mutate a small sliding region per frame so deltas compress well.
            val offset = (frame * 37) % (stateSize - 64)
            for (k in 0 until 32) {
                state[offset + k] = (frame * 13 + k).toByte()
            }
            expectedStates += state.copyOf()

            assertTrue(buffer.pushState(state, romA, 1L))
            // Mutate caller's array after push to verify defensive copying.
            state.fill(0x7F)
        }

        val stats = buffer.peekStats()
        assertEquals(25, stats.frameCount)
        assertEquals(romA, stats.boundRomSha256)
        assertTrue(stats.enabled)
        assertTrue(stats.usedBytes > 0)
        assertTrue("Delta compression should use far less than 25 raw states", stats.usedBytes < 25 * stateSize / 2)

        for (frame in 24 downTo 0) {
            val popped = buffer.popState(romA, 1L)
            assertArrayEquals("Frame $frame must reconstruct byte-for-byte", expectedStates[frame], popped)
        }

        assertNull(buffer.popState(romA, 1L))
        assertEquals(0, buffer.peekStats().frameCount)
        assertEquals(0, buffer.peekStats().usedBytes)
    }

    @Test
    fun evictsOldestFramesAndPromotesNewOldestToKeyframeUnderTightBudget() {
        val stateSize = 1024
        // Allows roughly 3 full states or 1 keyframe + many small deltas, forcing keyframe eviction.
        val maxBytes = 2500
        val buffer = RewindBuffer(maxBytes = maxBytes, keyframeInterval = 4, captureIntervalFrames = 1)
        buffer.bindSession(romA, 7L)

        val pushed = mutableListOf<ByteArray>()
        val base = ByteArray(stateSize) { 0x11 }
        for (i in 0 until 15) {
            val s = base.copyOf()
            // Make each delta ~64 bytes changed so frames 0..3 exceed 2500 once frame 4 keyframe arrives.
            for (k in 0 until 40) {
                s[(i * 40 + k) % stateSize] = (i + 0x20).toByte()
            }
            pushed += s
            assertTrue("Push $i should succeed via eviction", buffer.pushState(s, romA, 7L))
            assertTrue("usedBytes must never exceed maxBytes", buffer.peekStats().usedBytes <= maxBytes)
        }

        val remainingCount = buffer.peekStats().frameCount
        assertTrue("At least 2 frames should remain after eviction", remainingCount >= 2)
        assertTrue("Oldest frames must have been evicted", remainingCount < pushed.size)

        // Pop all remaining frames and verify exact LIFO byte equality against the tail of `pushed`.
        val poppedList = mutableListOf<ByteArray>()
        while (true) {
            val next = buffer.popState(romA, 7L) ?: break
            poppedList += next
        }
        assertEquals(remainingCount, poppedList.size)
        for (idx in poppedList.indices) {
            val expected = pushed[pushed.size - 1 - idx]
            assertArrayEquals("Surviving frame $idx must match exact bytes", expected, poppedList[idx])
        }
        assertEquals(0, buffer.peekStats().usedBytes)

        // Oversized single state fails closed without disturbing a non-empty buffer.
        assertTrue(buffer.pushState(pushed.last(), romA, 7L))
        assertFalse(buffer.pushState(ByteArray(maxBytes + 1) { 1 }, romA, 7L))
        assertFalse(buffer.pushState(ByteArray(0), romA, 7L))
        assertEquals(1, buffer.peekStats().frameCount)
        assertArrayEquals(pushed.last(), buffer.popState(romA, 7L))
    }

    @Test
    fun isolatesRomSwitchesAndStateGenerationsFailClosed() {
        val buffer = RewindBuffer(maxBytes = 64 * 1024, keyframeInterval = 4, captureIntervalFrames = 30)
        assertFalse(buffer.shouldCaptureFrame(30L)) // unbound

        buffer.bindSession(romA, 1L)
        assertTrue(buffer.shouldCaptureFrame(0L))
        assertFalse(buffer.shouldCaptureFrame(15L))
        assertTrue(buffer.shouldCaptureFrame(30L))
        assertFalse(buffer.shouldCaptureFrame(-30L))

        val stateA = ByteArray(256) { 0x42 }
        assertTrue(buffer.pushState(stateA, romA.uppercase(), 1L))
        assertFalse(buffer.pushState(stateA, romB, 1L))
        assertFalse(buffer.pushState(stateA, romA, 2L))
        assertFalse(buffer.pushState(stateA, "", 1L))
        assertNull(buffer.popState(romB, 1L))
        assertEquals(1, buffer.peekStats().frameCount)

        // Switching ROM clears all buffered frames immediately.
        buffer.bindSession(romB, 1L)
        assertEquals(0, buffer.peekStats().frameCount)
        assertEquals(0, buffer.peekStats().usedBytes)
        assertEquals(romB, buffer.peekStats().boundRomSha256)
        assertNull(buffer.popState(romA, 1L))
        assertNull(buffer.popState(romB, 1L))

        // Changing stateGeneration on the same ROM also clears buffered frames, and popState rejects stale generations.
        assertTrue(buffer.pushState(stateA, romB, 1L))
        assertNull(buffer.popState(romB, expectedStateGeneration = 99L))
        assertEquals(1, buffer.peekStats().frameCount)
        buffer.bindSession(romB, 2L)
        assertEquals(0, buffer.peekStats().frameCount)
        assertNull(buffer.popState(romB, 2L))

        // Pushing under generation 2 and popping with matching vs stale expectedStateGeneration.
        assertTrue(buffer.pushState(stateA, romB, 2L))
        assertNull(buffer.popState(romB, expectedStateGeneration = 1L))
        assertEquals(1, buffer.peekStats().frameCount)
        assertArrayEquals(stateA, buffer.popState(romB, expectedStateGeneration = 2L))
        assertEquals(0, buffer.peekStats().frameCount)

        // Binding null clears and unbinds.
        assertTrue(buffer.pushState(stateA, romB, 2L))
        buffer.bindSession(null, 2L)
        assertEquals(0, buffer.peekStats().frameCount)
        assertNull(buffer.peekStats().boundRomSha256)
        assertFalse(buffer.shouldCaptureFrame(30L))
    }

    @Test
    fun hardcorePolicyClearsBufferAndBlocksAllMutations() {
        val softcore = RaHardcorePolicy(isHardcoreActive = false)
        val hardcore = RaHardcorePolicy(isHardcoreActive = true)
        assertTrue(softcore.mayUseRewind)
        assertFalse(hardcore.mayUseRewind)

        val buffer = RewindBuffer(maxBytes = 64 * 1024, keyframeInterval = 4, captureIntervalFrames = 10)
        buffer.bindSession(romA, 1L)
        val state = ByteArray(512) { 0x33 }
        assertTrue(buffer.pushState(state, romA, 1L))
        assertEquals(1, buffer.peekStats().frameCount)

        // Activating Hardcore clears buffered states and rejects everything.
        buffer.enforceHardcorePolicy(hardcore)
        val hcStats = buffer.peekStats()
        assertFalse(hcStats.enabled)
        assertEquals(0, hcStats.frameCount)
        assertEquals(0, hcStats.usedBytes)
        assertFalse(buffer.shouldCaptureFrame(10L))
        assertFalse(buffer.pushState(state, romA, 1L))
        assertNull(buffer.popState(romA, 1L))

        // Calling setEnabled(true) cannot override active Hardcore protection.
        buffer.setEnabled(true)
        assertFalse(buffer.peekStats().enabled)
        assertFalse(buffer.pushState(state, romA, 1L))

        // Disabling Hardcore restores availability; user disabling also clears.
        buffer.enforceHardcorePolicy(softcore)
        assertTrue(buffer.peekStats().enabled)
        assertTrue(buffer.pushState(state, romA, 1L))
        buffer.setEnabled(false)
        assertFalse(buffer.peekStats().enabled)
        assertEquals(0, buffer.peekStats().frameCount)
        assertFalse(buffer.pushState(state, romA, 1L))
        assertNull(buffer.popState(romA, 1L))
    }
}
