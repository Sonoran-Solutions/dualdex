package com.dualdex.companion.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MotionPolicyTest {
    @Test
    fun eitherOptOutStopsMotion() {
        assertTrue(MotionPolicy.shouldAnimate(1f, false))
        assertTrue(MotionPolicy.shouldAnimate(0.5f, false))
        assertTrue(MotionPolicy.shouldAnimate(10f, false))
        assertFalse(MotionPolicy.shouldAnimate(0f, false))
        assertFalse(MotionPolicy.shouldAnimate(1f, true))
        assertFalse(MotionPolicy.shouldAnimate(0f, true))
    }

    @Test
    fun nonsenseScalesDoNotAnimate() {
        assertFalse(MotionPolicy.shouldAnimate(-1f, false))
        assertFalse(MotionPolicy.shouldAnimate(Float.NaN, false))
    }

    /** Every companion file that starts an animation must ask the policy first. */
    @Test
    fun everyAnimatedCompanionSurfaceConsultsThePolicy() {
        val dir = listOf("src/main/java/com/dualdex", "app/src/main/java/com/dualdex").map(::File).first { it.isDirectory }
        val starts = Regex("""\.animate\(\)|ValueAnimator|ObjectAnimator|AnimatorSet|\.startAnimation\(|smoothScrollTo\(""")
        val animated = listOf("companion/ui", "adaptive")
            .flatMap { File(dir, it).walkTopDown().filter { file -> file.extension == "kt" }.toList() }
            .filter { starts.containsMatchIn(it.readText()) }
        assertTrue("no animated surface found; the scan is broken", animated.isNotEmpty())
        for (file in animated) {
            assertTrue("${file.name} animates without MotionPolicy", "MotionPolicy.shouldAnimate(" in file.readText())
        }
    }
}
