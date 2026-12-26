package com.dualdex.champions

import com.dualdex.calculator.StatBlock
import com.dualdex.pokemon.NatureTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChampionsSpSpreadTest {
    private val garchomp = StatBlock(hp = 108, atk = 130, def = 95, spa = 80, spd = 85, spe = 102)

    private fun nature(name: String) = requireNotNull(BattleStat.natureOrNull(name))

    @Test
    fun `limits are 32 per stat and 66 in total`() {
        assertEquals(32, ChampionsSpSpread.MAX_PER_STAT)
        assertEquals(66, ChampionsSpSpread.MAX_TOTAL_SP)
        val spread = ChampionsSpSpread(hp = 2, atk = 32, spe = 32)
        assertEquals(66, spread.total)
        assertEquals(0, spread.remaining)
        assertEquals(66, ChampionsSpSpread().remaining)
    }

    @Test
    fun `exact Garchomp stats for 32-32-2 Jolly`() {
        assertEquals(
            StatBlock(hp = 185, atk = 182, def = 115, spa = 90, spd = 105, spe = 169),
            ChampionsSpSpread(hp = 2, atk = 32, spe = 32).stats(garchomp, nature("Jolly"))
        )
    }

    @Test
    fun `stats equal the main-series Level 50 formula with 31 IVs and the equivalent EVs`() {
        val spreads = listOf(ChampionsSpSpread()) + (0..32).map { ChampionsSpSpread(hp = it, atk = 32 - it, spe = it) }
        for (nature in NatureTable.getAll()) for (spread in spreads) for (base in listOf(2, 45, 100, 130, 255)) {
            val block = BattleStat.block { base }
            val evs = spread.toEquivalentEvs()
            val expected = BattleStat.block { stat ->
                val core = (2 * base + 31 + stat.of(evs) / 4) * 50 / 100
                if (stat == BattleStat.HP) core + 60 else (core + 5) * stat.naturePercent(nature) / 100
            }
            assertEquals("$nature $spread $base", expected, spread.stats(block, nature))
        }
    }

    @Test
    fun `each SP adds exactly one point before the nature`() {
        val hp = (0..32).map { ChampionsSpSpread(hp = it).stats(garchomp, nature("Hardy")).hp }
        assertEquals((183..215).toList(), hp)
    }

    @Test
    fun `natures raise and lower by ten percent rounded down`() {
        val spread = ChampionsSpSpread(spe = 32)
        assertEquals(154, spread.stats(garchomp, nature("Hardy")).spe)
        assertEquals(169, spread.stats(garchomp, nature("Timid")).spe)
        assertEquals(138, spread.stats(garchomp, nature("Brave")).spe)
    }

    @Test
    fun `Shedinja always has 1 HP`() {
        val shedinja = StatBlock(hp = 1, atk = 90, def = 45, spa = 30, spd = 30, spe = 40)
        assertEquals(1, ChampionsSpSpread(hp = 32).stats(shedinja, nature("Adamant")).hp)
    }

    @Test
    fun `equivalent EVs start at 4 and step by 8`() {
        assertEquals(StatBlock(hp = 0, atk = 4, def = 12, spa = 252), ChampionsSpSpread(atk = 1, def = 2, spa = 32).toEquivalentEvs())
        assertEquals(516, BattleStat.total(ChampionsSpSpread(hp = 2, atk = 32, spe = 32).toEquivalentEvs()))
    }

    @Test
    fun `overflow and negative values are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { ChampionsSpSpread(atk = 33) }
        assertThrows(IllegalArgumentException::class.java) { ChampionsSpSpread(atk = -1) }
        assertThrows(IllegalArgumentException::class.java) { ChampionsSpSpread(hp = 3, atk = 32, spe = 32) }
        assertThrows(IllegalArgumentException::class.java) { ChampionsSpSpread(atk = 32).copy(points = StatBlock(atk = 40)) }
        assertThrows(IllegalArgumentException::class.java) { ChampionsSpSpread().stats(garchomp.copy(spa = 0), nature("Hardy")) }
    }

    @Test
    fun `validate lists every problem`() {
        assertEquals(emptyList<String>(), ChampionsSpSpread.validate(StatBlock(hp = 2, atk = 32, spe = 32)))
        assertEquals(
            listOf("Atk SP 40 exceeds 32", "Spe SP cannot be negative (-1)", "SP total 71 exceeds 66"),
            ChampionsSpSpread.validate(StatBlock(hp = 32, atk = 40, spe = -1))
        )
    }

    @Test
    fun `a total beyond Int range is still an overflow`() {
        val problems = ChampionsSpSpread.validate(BattleStat.block { Int.MAX_VALUE })
        assertTrue(problems.last(), problems.last().startsWith("SP total 12884901882 "))
    }

    @Test
    fun `presets spend all points and Trick Room presets have no Speed`() {
        for (preset in ChampionsSpPreset.values()) {
            assertEquals(preset.name, 66, preset.spread.total)
            nature(preset.suggestedNature)
        }
        for (preset in listOf(ChampionsSpPreset.TRICK_ROOM_PHYSICAL, ChampionsSpPreset.TRICK_ROOM_SPECIAL)) {
            assertEquals(0, preset.spread.points.spe)
            assertEquals(90, BattleStat.SPE.naturePercent(nature(preset.suggestedNature)))
        }
        assertEquals(StatBlock(hp = 2, atk = 32, spe = 32), ChampionsSpPreset.FAST_PHYSICAL.spread.points)
    }

    @Test
    fun `maxed needs three different stats`() {
        assertThrows(IllegalArgumentException::class.java) { ChampionsSpSpread.maxed(BattleStat.HP, BattleStat.ATK) }
    }
}
