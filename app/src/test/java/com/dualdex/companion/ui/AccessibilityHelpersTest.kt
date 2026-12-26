package com.dualdex.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityHelpersTest {
    private val multipliers = listOf(0.0, 0.25, 0.5, 1.0, 2.0, 4.0)

    @Test
    fun hpDescriptionSpeaksValuesAndPercent() {
        assertEquals("HP 84 of 120, 70 percent", AccessibilityHelpers.hpDescription(84, 120))
        assertEquals("HP 0 of 120, 0 percent", AccessibilityHelpers.hpDescription(0, 120))
        assertEquals("HP 0 of 120, 0 percent", AccessibilityHelpers.hpDescription(-3, 120))
        assertEquals("HP unavailable", AccessibilityHelpers.hpDescription(0, 0))
        assertEquals("HP unavailable", AccessibilityHelpers.hpDescription(5, -1))
    }

    @Test
    fun hpPercentNeverRoundsASurvivorToZeroOrADamagedMonToFull() {
        assertEquals(1, AccessibilityHelpers.hpPercent(1, 714))
        assertEquals(99, AccessibilityHelpers.hpPercent(713, 714))
        assertEquals(100, AccessibilityHelpers.hpPercent(714, 714))
        assertEquals(100, AccessibilityHelpers.hpPercent(900, 714))
        assertEquals(100, AccessibilityHelpers.hpPercent(Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun statusDescriptionsAreFullWordsAndDistinct() {
        assertEquals("Status: Paralyzed", AccessibilityHelpers.statusDescription("PAR"))
        val spoken = listOf("PAR", "PSN", "BRN", "SLP", "FRZ").map(AccessibilityHelpers::statusDescription)
        assertEquals(spoken.size, spoken.toSet().size)
        spoken.forEach { assertTrue(it, it.removePrefix("Status: ").length > 3) }
    }

    @Test
    fun effectivenessHasDistinctSymbolsAndSpeech() {
        assertEquals(listOf("0×", "¼×", "½×", "1×", "2×", "4×"), multipliers.map { SemanticBadges.effectiveness(it).symbol })
        assertEquals("4× Weak", SemanticBadges.effectiveness(4.0).text)
        assertEquals("One quarter damage, Resist", AccessibilityHelpers.effectivenessDescription(0.25))
        val spoken = multipliers.map(AccessibilityHelpers::effectivenessDescription)
        assertEquals(multipliers.size, spoken.toSet().size)
        spoken.forEach { assertTrue(it, it.none { c -> c in "×¼½" }) }
    }

    @Test
    fun severityAndTrustNeverDependOnColourAlone() {
        val severities = SemanticBadges.HpSeverity.values()
        assertEquals(severities.size, severities.map { it.symbol }.toSet().size)
        assertEquals(severities.size, severities.map { it.label }.toSet().size)
        val trust = SemanticBadges.Trust.values()
        assertEquals(listOf("VERIFIED", "UNVERIFIED", "ESTIMATE"), trust.map { it.label })
        assertEquals(trust.size, trust.map { it.symbol }.toSet().size)
        trust.forEach { assertTrue(it.symbol in it.text && it.label in it.text) }
    }

    @Test
    fun hpSeverityChangesExactlyWhereTheBarColourChanges() {
        val expected = mapOf(
            100 to SemanticBadges.HpSeverity.HEALTHY, 51 to SemanticBadges.HpSeverity.HEALTHY,
            50 to SemanticBadges.HpSeverity.CAUTION, 21 to SemanticBadges.HpSeverity.CAUTION,
            20 to SemanticBadges.HpSeverity.CRITICAL, 1 to SemanticBadges.HpSeverity.CRITICAL,
            0 to SemanticBadges.HpSeverity.FAINTED
        )
        for ((hp, severity) in expected) assertEquals("hp=$hp", severity, SemanticBadges.hpSeverity(hp, 100))
        assertEquals(SemanticBadges.HpSeverity.UNKNOWN, SemanticBadges.hpSeverity(10, 0))
        assertEquals("84/120", SemanticBadges.hpText(84, 120))
        assertEquals("▲ 40/120", SemanticBadges.hpText(40, 120))
        assertEquals("✕ 0/120", SemanticBadges.hpText(0, 120))
    }

    @Test
    fun liveTextGateDropsRepeatsAndSpacesBursts() {
        val gate = LiveTextGate(500)
        assertEquals(0L, gate.offer("Wild Zubat appeared", 1_000)!!)
        gate.published("Wild Zubat appeared", 1_000)
        assertNull(gate.offer("Wild Zubat appeared", 9_000))
        assertEquals(400L, gate.offer("Zubat used Bite", 1_100)!!)
        // The burst's latest text keeps the original deadline instead of pushing it back.
        assertEquals(100L, gate.offer("Zubat fainted", 1_400)!!)
        assertEquals(0L, gate.offer("Zubat fainted", 1_500)!!)
        gate.published("Zubat fainted", 1_500)
        gate.reset()
        assertEquals(0L, gate.offer("Zubat fainted", 1_501)!!)
    }

    @Test
    fun touchTargetFloorIs48Dp() = assertTrue(AccessibilityHelpers.MIN_TOUCH_TARGET_DP >= 48)

    /** WCAG 1.4.11: a focus indicator needs 3:1 against what surrounds it. */
    @Test
    fun focusRingStandsOutInBothStyles() {
        for ((name, palette) in listOf("quiet" to DualDexTheme.quietPalette, "navigator" to DualDexTheme.navigatorPalette)) {
            for (surface in listOf(palette.background, palette.surface, palette.elevatedSurface, palette.surfaceSelected, palette.surfaceFocused)) {
                val ratio = contrast(palette.focusRing, surface)
                assertTrue("$name ring contrast $ratio", ratio >= 3.0)
            }
        }
    }

    private fun contrast(a: Int, b: Int): Double {
        val (low, high) = listOf(luminance(a), luminance(b)).sorted()
        return (high + 0.05) / (low + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((color shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
