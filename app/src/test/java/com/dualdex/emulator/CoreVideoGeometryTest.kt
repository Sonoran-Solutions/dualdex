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

    // ---- Placement on the surface ----

    /** Left, bottom, right and top in surface pixels. */
    private fun placed(width: Int, height: Int, geometry: CoreVideoGeometry, stretch: Boolean = false, integer: Boolean = false): List<Float> {
        val quad = videoQuad(width, height, geometry, stretch, integer)
        assertEquals(8, quad.size)
        return listOf((quad[0] + 1) / 2 * width, (quad[1] + 1) / 2 * height, (quad[6] + 1) / 2 * width, (quad[7] + 1) / 2 * height)
    }

    private fun assertPlaced(expected: List<Float>, actual: List<Float>) =
        expected.zip(actual).forEach { (e, a) -> assertEquals("$expected / $actual", e, a, 0.01f) }

    @Test
    fun integerScalingUsesTheLargestWholeFactorOnWholePixels() {
        val gba = CoreVideoGeometry.GBA_DEFAULT
        assertPlaced(listOf(240f, 60f, 1680f, 1020f), placed(1920, 1080, gba, integer = true)) // 6x
        assertPlaced(listOf(8f, 5f, 488f, 325f), placed(497, 331, gba, integer = true)) // 2x, odd remainder
        val gb = CoreVideoGeometry.fromFrame(160, 144)
        assertPlaced(listOf(400f, 36f, 1520f, 1044f), placed(1920, 1080, gb, integer = true)) // 7x
        assertPlaced(listOf(0f, 0f, 160f, 144f), placed(160, 144, gb, integer = true))
    }

    @Test
    fun integerScalingLetterboxesWhenThePictureDoesNotFitAndBeatsStretch() {
        val gba = CoreVideoGeometry.GBA_DEFAULT
        assertPlaced(listOf(0f, 20f, 120f, 100f), placed(120, 120, gba, integer = true))
        assertPlaced(placed(1920, 1080, gba, integer = true), placed(1920, 1080, gba, stretch = true, integer = true))
    }

    @Test
    fun otherModesFillOrLetterbox() {
        val gba = CoreVideoGeometry.GBA_DEFAULT
        assertPlaced(listOf(0f, 0f, 1920f, 1080f), placed(1920, 1080, gba, stretch = true))
        assertPlaced(listOf(150f, 0f, 1770f, 1080f), placed(1920, 1080, gba))
    }
}
