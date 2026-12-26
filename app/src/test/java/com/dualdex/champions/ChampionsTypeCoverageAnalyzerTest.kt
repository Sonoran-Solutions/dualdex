package com.dualdex.champions

import com.dualdex.champions.ui.ChampionsTypeCoverageAnalyzer
import com.dualdex.champions.ui.CoverageMove
import com.dualdex.champions.ui.DefenseTally
import com.dualdex.champions.ui.OffenseTally
import com.dualdex.champions.ui.SynergyMember
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.PokemonType.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChampionsTypeCoverageAnalyzerTest {
    private fun taken(attacking: PokemonType, ability: String?, vararg types: PokemonType) =
        ChampionsTypeCoverageAnalyzer.defensiveMultiplier(attacking, types.toList(), ability)

    private fun defense(vararg team: SynergyMember): Map<PokemonType, DefenseTally> =
        ChampionsTypeCoverageAnalyzer.defense(team.toList()).associateBy { it.attackingType }

    private fun offense(vararg team: SynergyMember): Map<PokemonType, OffenseTally> =
        ChampionsTypeCoverageAnalyzer.offense(team.toList()).associateBy { it.defendingType }

    @Test
    fun `all 18 types of a dual type`() {
        // Garchomp, Dragon/Ground, from the published Gen 6+ chart.
        val expected = mapOf(
            NORMAL to 1f, FIRE to 0.5f, WATER to 1f, GRASS to 1f, ELECTRIC to 0f, ICE to 4f, FIGHTING to 1f, POISON to 0.5f, GROUND to 1f,
            FLYING to 1f, PSYCHIC to 1f, BUG to 1f, ROCK to 0.5f, GHOST to 1f, DRAGON to 2f, DARK to 1f, STEEL to 1f, FAIRY to 2f
        )
        val tallies = ChampionsTypeCoverageAnalyzer.defense(listOf(SynergyMember("Garchomp", listOf(DRAGON, GROUND), "Rough Skin")))
        assertEquals(expected, tallies.associate { it.attackingType to it.multipliers.single() })
        assertEquals(18, tallies.size)
    }

    @Test
    fun `immunity abilities`() {
        for ((ability, type) in listOf(
            "Levitate" to GROUND, "Eelevate" to GROUND, "Earth Eater" to GROUND, "Flash Fire" to FIRE, "Well-Baked Body" to FIRE, "Water Absorb" to WATER,
            "Storm Drain" to WATER, "Dry Skin" to WATER, "Volt Absorb" to ELECTRIC, "Lightning Rod" to ELECTRIC, "Motor Drive" to ELECTRIC, "Sap Sipper" to GRASS
        )) {
            // Steel/Rock is weak or neutral to all of these, so only the ability can make them 0.
            assertTrue(ability, taken(type, null, STEEL, ROCK) > 0f)
            assertEquals(ability, 0f, taken(type, ability, STEEL, ROCK), 0f)
            assertEquals(ability, 0f, taken(type, " ${ability.uppercase()} ", STEEL, ROCK), 0f)
            assertEquals(setOf(type), ChampionsTypeCoverageAnalyzer.abilityImmunities(ability))
            for (other in ChampionsTypeCoverageAnalyzer.TYPES - type - FIRE) {
                assertEquals("$ability $other", taken(other, null, STEEL, ROCK), taken(other, ability, STEEL, ROCK), 0f)
            }
        }
        assertEquals(emptySet<PokemonType>(), ChampionsTypeCoverageAnalyzer.abilityImmunities("Thick Fat"))
        assertEquals(emptySet<PokemonType>(), ChampionsTypeCoverageAnalyzer.abilityImmunities(null))
    }

    @Test
    fun `abilities that only change a multiplier`() {
        assertEquals(0.5f, taken(FIRE, "Thick Fat", NORMAL), 0f)
        assertEquals(0.5f, taken(ICE, "Thick Fat", NORMAL), 0f)
        assertEquals(2f, taken(FIGHTING, "Thick Fat", NORMAL), 0f)
        assertEquals(1f, taken(FIRE, "Thick Fat", ICE, GROUND), 0f)
        assertEquals(1.25f, taken(FIRE, "Dry Skin", POISON, FIGHTING), 0f)
        assertEquals(0.5f, taken(GHOST, "Purifying Salt", ROCK), 0f)
        assertEquals(1f, taken(FIRE, "Heatproof", STEEL, PSYCHIC), 0f)
        assertEquals(3f, taken(FIGHTING, "Filter", STEEL, ROCK), 0f)
        assertEquals(0.5f, taken(DARK, "Solid Rock", FIGHTING), 0f)
        assertEquals(0f, taken(NORMAL, "Wonder Guard", BUG, GHOST), 0f)
        assertEquals(0f, taken(WATER, "Wonder Guard", BUG, GHOST), 0f)
        assertEquals(2f, taken(FIRE, "Wonder Guard", BUG, GHOST), 0f)
    }

    @Test
    fun `team tally adds up`() {
        val team = arrayOf(
            SynergyMember("Garchomp", listOf(DRAGON, GROUND), "Rough Skin"), SynergyMember("Rotom-Wash", listOf(ELECTRIC, WATER), "Levitate"),
            SynergyMember("Heatran", listOf(FIRE, STEEL), "Flash Fire"), SynergyMember("Snorlax", listOf(NORMAL), "Thick Fat"),
            SynergyMember("Vaporeon", listOf(WATER), "Water Absorb"), SynergyMember("Kingambit", listOf(DARK, STEEL), "Defiant")
        )
        val tallies = defense(*team)
        for (tally in tallies.values) assertEquals(tally.attackingType.name, 6, tally.weak + tally.neutral + tally.resist + tally.immune)

        // Garchomp 1, Rotom immune, Heatran 4x, Snorlax 1, Vaporeon 1, Kingambit 2x
        val ground = tallies.getValue(GROUND)
        assertEquals(listOf(2, 1, 3, 0, 1), listOf(ground.weak, ground.quadWeak, ground.neutral, ground.resist, ground.immune))
        assertTrue(ground.isExposed)
        // Garchomp 0.5, Rotom 0.5, Heatran immune, Snorlax 0.5, Vaporeon 0.5, Kingambit 2x
        val fire = tallies.getValue(FIRE)
        assertEquals(listOf(1, 0, 0, 4, 1), listOf(fire.weak, fire.quadWeak, fire.neutral, fire.resist, fire.immune))
        assertFalse(fire.isExposed)
        // Vaporeon immune; Rotom 0.5; Heatran 2x
        val water = tallies.getValue(WATER)
        assertEquals(listOf(1, 0, 3, 1, 1), listOf(water.weak, water.quadWeak, water.neutral, water.resist, water.immune))
        assertTrue(ChampionsTypeCoverageAnalyzer.defense(emptyList()).all { it.multipliers.isEmpty() && !it.isExposed })
    }

    @Test
    fun `offensive STAB and coverage counts`() {
        val garchomp = SynergyMember("Garchomp", listOf(DRAGON, GROUND), null, listOf(
            CoverageMove("Earthquake", GROUND), CoverageMove("Stomping Tantrum", GROUND), CoverageMove("Rock Slide", ROCK), CoverageMove("Protect", NORMAL, false)
        ))
        val incineroar = SynergyMember("Incineroar", listOf(FIRE, DARK), null, listOf(CoverageMove("Flare Blitz", FIRE), CoverageMove("Seismic Toss", FIGHTING, false)))
        val tallies = offense(garchomp, incineroar)
        assertEquals(18, tallies.size)
        assertEquals(OffenseTally(STEEL, stabMembers = 2, coverageMembers = 2, superEffectiveMoves = 3, bestMultiplier = 2f), tallies[STEEL])
        assertEquals(OffenseTally(FLYING, stabMembers = 0, coverageMembers = 1, superEffectiveMoves = 1, bestMultiplier = 2f), tallies[FLYING])
        // Fixed damage and status moves cover nothing.
        assertEquals(OffenseTally(NORMAL, 0, 0, 0, 1f), tallies[NORMAL])
        assertEquals(0f, offense(SynergyMember("Blissey", listOf(NORMAL))).getValue(NORMAL).bestMultiplier, 0f)
    }

    @Test
    fun `moves that ignore the chart`() {
        val tallies = offense(SynergyMember("Any", listOf(ICE), null, listOf(CoverageMove("Freeze-Dry", ICE), CoverageMove("Flying Press", FIGHTING))))
        assertEquals(1, tallies.getValue(WATER).stabMembers)
        // Fighting x Flying: Grass 1x2, Rock 2x0.5
        assertEquals(2, tallies.getValue(GRASS).superEffectiveMoves)
        assertEquals(0, tallies.getValue(ROCK).superEffectiveMoves)
    }

    @Test
    fun `illegal members are refused`() {
        for (types in listOf(emptyList(), listOf(FIRE, FIRE), listOf(FIRE, WATER, GRASS), listOf(STELLAR))) {
            assertThrows(IllegalArgumentException::class.java) { SynergyMember("Bad", types) }
        }
    }
}
