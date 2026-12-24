package com.dualdex.champions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChampionsSpeedLadderTest {
    private fun speed(base: Int, modifiers: SpeedModifiers) = ChampionsSpeedLadder.effectiveSpeed(base, modifiers)
    private fun order(entries: List<SpeedEntry>, trickRoom: Boolean = false) =
        ChampionsSpeedLadder.ladder(entries, trickRoom).map { tier -> tier.entries.map { it.name } }

    @Test
    fun `single modifiers`() {
        assertEquals(135, speed(135, SpeedModifiers()))
        assertEquals(270, speed(135, SpeedModifiers(tailwind = true)))
        assertEquals(67, speed(135, SpeedModifiers(paralyzed = true)))
        // 202.5: the games round an exact half down.
        assertEquals(202, speed(135, SpeedModifiers(choiceScarf = true)))
        assertEquals(202, speed(135, SpeedModifiers(paradoxSpeedBoost = true)))
    }

    @Test
    fun `all thirteen stages`() {
        assertEquals(
            listOf(33, 38, 45, 54, 67, 90, 135, 202, 270, 337, 405, 472, 540),
            (-6..6).map { speed(135, SpeedModifiers(stage = it)) }
        )
    }

    @Test
    fun `modifiers combine`() {
        assertEquals(405, speed(135, SpeedModifiers(tailwind = true, choiceScarf = true)))
        assertEquals(304, speed(135, SpeedModifiers(choiceScarf = true, paradoxSpeedBoost = true)))
        assertEquals(135, speed(135, SpeedModifiers(tailwind = true, paralyzed = true)))
        // Stage first: 101 -> 151 -> x1.5 = 226.5 -> 226.
        assertEquals(226, speed(101, SpeedModifiers(stage = 1, choiceScarf = true)))
    }

    @Test
    fun `effective speed is capped at 10000`() {
        assertEquals(10000, speed(9999, SpeedModifiers(stage = 6, tailwind = true, choiceScarf = true, paradoxSpeedBoost = true)))
    }

    @Test
    fun `out of range input is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { SpeedModifiers(stage = 7) }
        assertThrows(IllegalArgumentException::class.java) { SpeedModifiers(stage = -7) }
        assertThrows(IllegalArgumentException::class.java) { SpeedEntry("x", 0) }
        assertThrows(IllegalArgumentException::class.java) { SpeedEntry("x", 10001) }
        assertThrows(IllegalArgumentException::class.java) { SpeedEntry("x", 100, priority = 6) }
    }

    @Test
    fun `Trick Room reverses the ladder`() {
        val entries = listOf(SpeedEntry("mid", 100), SpeedEntry("fast", 169), SpeedEntry("slow", 40))
        assertEquals(listOf(listOf("fast"), listOf("mid"), listOf("slow")), order(entries))
        assertEquals(listOf(listOf("slow"), listOf("mid"), listOf("fast")), order(entries, trickRoom = true))
    }

    @Test
    fun `equal effective speeds are one tier in either direction`() {
        val entries = listOf(SpeedEntry("a", 200), SpeedEntry("b", 100, SpeedModifiers(tailwind = true)), SpeedEntry("c", 199))
        for (trickRoom in listOf(false, true)) {
            val tie = ChampionsSpeedLadder.ladder(entries, trickRoom).single { it.isTie }
            assertEquals(listOf("a", "b"), tie.entries.map { it.name })
        }
        assertEquals(0, ChampionsSpeedLadder.compare(entries[0], entries[1], trickRoom = true))
        assertTrue(ChampionsSpeedLadder.compare(entries[0], entries[2], trickRoom = false) > 0)
        assertTrue(ChampionsSpeedLadder.compare(entries[0], entries[2], trickRoom = true) < 0)
    }

    @Test
    fun `Trick Room has no 1809 overflow in Champions`() {
        val entries = listOf(SpeedEntry("1808", 1808), SpeedEntry("1", 1), SpeedEntry("1809", 1809), SpeedEntry("1810", 1810), SpeedEntry("80", 80))
        assertEquals(listOf("1", "80", "1808", "1809", "1810").map(::listOf), order(entries, trickRoom = true))
        // Regieleki 277 at +6 with Choice Scarf and Tailwind: 3324, still behind Speed 80.
        val regieleki = SpeedEntry("Regieleki", 277, SpeedModifiers(stage = 6, tailwind = true, choiceScarf = true))
        val incineroar = SpeedEntry("Incineroar", 80)
        assertEquals(3324, regieleki.effectiveSpeed)
        assertEquals(listOf(listOf("Incineroar"), listOf("Regieleki")), order(listOf(regieleki, incineroar), trickRoom = true))
        assertTrue(ChampionsSpeedLadder.compare(regieleki, incineroar, trickRoom = true) < 0)
        assertEquals(listOf(listOf("cap"), listOf("Regieleki")), order(listOf(SpeedEntry("cap", 10000), regieleki)))
    }

    @Test
    fun `Trick Room reverses Speed inside each priority bracket only`() {
        val entries = listOf(
            SpeedEntry("fast", 2000), SpeedEntry("slow", 50),
            SpeedEntry("fast +1", 2000, priority = 1), SpeedEntry("slow +1", 50, priority = 1),
            SpeedEntry("fast -7", 2000, priority = -7), SpeedEntry("slow -7", 50, priority = -7)
        )
        assertEquals(listOf("slow +1", "fast +1", "slow", "fast", "slow -7", "fast -7").map(::listOf), order(entries, trickRoom = true))
    }

    @Test
    fun `Trick Room does not reorder priority`() {
        val entries = listOf(SpeedEntry("slow", 30), SpeedEntry("extreme speed", 100, priority = 2), SpeedEntry("fake out", 60, priority = 3))
        val expected = listOf(listOf("fake out"), listOf("extreme speed"), listOf("slow"))
        assertEquals(expected, order(entries))
        assertEquals(expected, order(entries, trickRoom = true))
    }

    @Test
    fun `a ladder keeps every entry and an empty one is empty`() {
        assertTrue(ChampionsSpeedLadder.ladder(emptyList()).isEmpty())
        val tier = ChampionsSpeedLadder.ladder(listOf(SpeedEntry("only", 100))).single()
        assertFalse(tier.isTie)
    }
}
