package com.dualdex.emulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CoreVideoGeometryTest {

    @Test
    fun gbaDefaultIs240x160At3To2() {
        assertEquals(CoreVideoGeometry(240, 160, 1.5f), CoreVideoGeometry.GBA_DEFAULT)
    }

    @Test
    fun validFramesDeriveTheirAspectFromTheFramebuffer() {
        assertEquals(1.5f, CoreVideoGeometry.fromFrame(240, 160).displayAspect, 0f)
        assertEquals(10f / 9f, CoreVideoGeometry.fromFrame(160, 144).displayAspect, 0f)
        assertEquals(CoreVideoGeometry(160, 144, 10f / 9f), CoreVideoGeometry.fromFrame(160, 144))
    }

    @Test
    fun explicitDisplayAspectOverridesTheFramebufferRatio() {
        // SGB border frame shown at the Game Boy's 10:9.
        val geometry = CoreVideoGeometry.fromFrame(256, 224, 10f / 9f)
        assertEquals(256, geometry.fbWidth)
        assertEquals(224, geometry.fbHeight)
        assertEquals(10f / 9f, geometry.displayAspect, 0f)
    }

    @Test
    fun degenerateFramebufferFallsBackToGbaDefault() {
        assertSame(CoreVideoGeometry.GBA_DEFAULT, CoreVideoGeometry.fromFrame(0, 160))
        assertSame(CoreVideoGeometry.GBA_DEFAULT, CoreVideoGeometry.fromFrame(240, 0))
        assertSame(CoreVideoGeometry.GBA_DEFAULT, CoreVideoGeometry.fromFrame(-240, -160))
        assertSame(CoreVideoGeometry.GBA_DEFAULT, CoreVideoGeometry.fromFrame(0, 0, 4f / 3f))
    }

    @Test
    fun unusableDisplayAspectFallsBackToTheFramebufferRatio() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -1.5f)) {
            assertEquals("aspect=$bad", 10f / 9f, CoreVideoGeometry.fromFrame(160, 144, bad).displayAspect, 0f)
        }
    }

    @Test
    fun trackerStaysSilentWhileTheFirstFramesMatchTheDefault() {
        val tracker = CoreVideoGeometryTracker()
        assertSame(CoreVideoGeometry.GBA_DEFAULT, tracker.current)
        repeat(60) { assertNull(tracker.update(240, 160)) }
        assertSame(CoreVideoGeometry.GBA_DEFAULT, tracker.current)
    }

    @Test
    fun trackerEmitsOnceForAChangeThenDeduplicates() {
        val tracker = CoreVideoGeometryTracker()
        val gbc = tracker.update(160, 144)
        assertEquals(CoreVideoGeometry(160, 144, 10f / 9f), gbc)
        assertSame(gbc, tracker.current)
        repeat(60) { assertNull(tracker.update(160, 144)) }

        // Back to GBA: a change again.
        assertEquals(CoreVideoGeometry.GBA_DEFAULT, tracker.update(240, 160))
        assertNull(tracker.update(240, 160))
    }

    @Test
    fun trackerEmitsWhenOnlyTheDisplayAspectChanges() {
        val tracker = CoreVideoGeometryTracker()
        assertNotNull(tracker.update(256, 224))
        val reshaped = tracker.update(256, 224, 10f / 9f)
        assertEquals(CoreVideoGeometry(256, 224, 10f / 9f), reshaped)
        assertNull(tracker.update(256, 224, 10f / 9f))
    }

    @Test
    fun trackerIgnoresDegenerateFramesAndKeepsTheLastGeometry() {
        val tracker = CoreVideoGeometryTracker()
        val gbc = tracker.update(160, 144)
        assertNull(tracker.update(0, 144))
        assertNull(tracker.update(160, -1))
        assertSame(gbc, tracker.current)
        // A bad aspect on an otherwise unchanged frame resolves to the same geometry.
        assertNull(tracker.update(160, 144, Float.NaN))
    }

    @Test
    fun theFrameBufferHoldsWhatTheHostPublishes() {
        assertTrue("both DS screens at 4x", CoreVideoGeometry.MAX_FRAME_BYTES >= 1024 * 1536 * 4)
        val header = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "native/include/libretro_host.h") }.first { it.isFile }.readText()
        val factors = requireNotNull(
            Regex("""#define DUALDEX_VIDEO_FRAME_CAPACITY_BYTES \((\d+)u \* (\d+)u \* (\d+)u\)""").find(header)
        ) { "capacity define not found" }.groupValues.drop(1).map(String::toInt)
        assertEquals(factors.reduce(Int::times), CoreVideoGeometry.MAX_FRAME_BYTES)
    }
}
