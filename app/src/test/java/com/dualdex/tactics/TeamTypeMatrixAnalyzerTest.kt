package com.dualdex.tactics

import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.PokemonType.*
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.HnsChallengeField
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.romhack.RomHackProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamTypeMatrixAnalyzerTest {

    private val gen3 = TacticsTypeChart.forGeneration(3)
    private val gen6 = TacticsTypeChart.forGeneration(6)

    private fun member(vararg types: PokemonType, ability: String? = null, moves: List<MoveInfo> = emptyList(), name: String = "Mon") =
        TeamMember(name, types.toList(), ability, moves)

    private fun move(type: PokemonType, name: String = "Move", category: MoveCategory = MoveCategory.PHYSICAL) =
        MoveInfo(1, name, type, category, 80, 100, 10)

    private fun matrix(chart: TacticsTypeChart, vararg team: TeamMember) = TeamTypeMatrixAnalyzer.analyze(team.toList(), chart)!!

    private fun TeamTypeMatrix.taking(type: PokemonType) = defense.single { it.type == type }

    private fun multiplier(ability: String?, attack: PokemonType, vararg types: PokemonType, chart: TacticsTypeChart = gen6): Double =
        matrix(chart, member(*types, ability = ability)).taking(attack).taken.single().second

    @Test
    fun `charts match their generation`() {
        assertEquals(17, gen3.types.size)
        assertEquals(17, TacticsTypeChart.forGeneration(5).types.size)
        assertEquals(18, gen6.types.size)
        assertFalse(FAIRY in gen3.types)
        assertTrue(FAIRY in gen6.types && STELLAR !in gen6.types)
        for (type in listOf(GHOST, DARK)) {
            assertEquals(1, matrix(gen3, member(STEEL)).taking(type).resistHalf)
            assertEquals(1, matrix(gen6, member(STEEL)).taking(type).neutral)
        }
        assertEquals(gen3.types, TacticsTypeChart.forPack(Gen3VanillaDataPack).types)
        val hns = TacticsTypeChart.forPack(HeartAndSoul205DataPack)
        assertEquals(gen6.types, hns.types)
        assertEquals(1.0, hns.effectiveness(GHOST, listOf(STEEL)), 0.0)
    }

    @Test
    fun `defensive columns count every multiplier and add up to the team`() {
        val row = matrix(gen6,
            member(DRAGON, FLYING), member(GRASS), member(NORMAL), member(WATER), member(WATER, ICE), member(GROUND, FLYING)
        ).taking(ICE)
        assertEquals(listOf(2, 1, 1, 1, 1, 0),
            listOf(row.weak4x, row.weak2x, row.neutral, row.resistHalf, row.resistQuarter, row.immune))
        matrix(gen6, member(DRAGON, FLYING), member(GHOST), member(STEEL, FAIRY)).defense.forEach {
            assertEquals(3, it.weak + it.neutral + it.covered)
        }
    }

    @Test
    fun `known defensive abilities change the matching attack only`() {
        assertEquals(0.0, multiplier("Levitate", GROUND, POISON), 0.0)
        assertEquals(2.0, multiplier("Levitate", PSYCHIC, POISON), 0.0)
        assertEquals(0.0, multiplier("Earth Eater", GROUND, STEEL), 0.0)
        assertEquals(0.0, multiplier("Flash Fire", FIRE, GRASS), 0.0)
        assertEquals(0.0, multiplier("Well-Baked Body", FIRE, FAIRY), 0.0)
        assertEquals(0.0, multiplier("Water Absorb", WATER, GROUND), 0.0)
        assertEquals(0.0, multiplier("Volt Absorb", ELECTRIC, WATER), 0.0)
        assertEquals(0.0, multiplier("Motor Drive", ELECTRIC, FLYING), 0.0)
        assertEquals(0.0, multiplier("Sap Sipper", GRASS, WATER), 0.0)
        assertEquals(0.5, multiplier("Thick Fat", FIRE, NORMAL), 0.0)
        assertEquals(0.5, multiplier("Thick Fat", ICE, NORMAL), 0.0)
        assertEquals(1.0, multiplier("Heatproof", FIRE, STEEL), 0.0)
        assertEquals(3.0, multiplier("Solid Rock", WATER, GROUND, ROCK), 0.0)
        assertEquals(1.5, multiplier("Filter", FIRE, STEEL), 0.0)
        assertEquals(1.0, multiplier("Filter", WATER, STEEL), 0.0)
        assertEquals(0.0, multiplier("Dry Skin", WATER, GRASS), 0.0)
        assertEquals(1.25, multiplier("Dry Skin", FIRE, POISON), 0.0)
        // In-between multipliers stay in the nearest honest column.
        assertEquals(1, matrix(gen6, member(POISON, ability = "Dry Skin")).taking(FIRE).weak2x)
        assertEquals(1, matrix(gen6, member(GROUND, ROCK, ability = "Solid Rock")).taking(WATER).weak2x)
    }

    @Test
    fun `redirecting abilities only absorb from Gen 5`() {
        assertEquals(0.0, multiplier("Lightning Rod", ELECTRIC, WATER, chart = TacticsTypeChart.forGeneration(5)), 0.0)
        assertEquals(2.0, multiplier("Lightningrod", ELECTRIC, WATER, chart = gen3), 0.0)
        assertEquals(0.0, multiplier("Storm Drain", WATER, GROUND, chart = TacticsTypeChart.forGeneration(5)), 0.0)
        assertEquals(2.0, multiplier("Storm Drain", WATER, GROUND, chart = TacticsTypeChart.forGeneration(4)), 0.0)
    }

    @Test
    fun `Wonder Guard only takes super effective hits`() {
        val row = matrix(gen3, member(BUG, GHOST, ability = "Wonder Guard"))
        assertEquals(setOf(FIRE, FLYING, ROCK, GHOST, DARK), row.defense.filter { it.weak == 1 }.map { it.type }.toSet())
        assertEquals(12, row.defense.count { it.immune == 1 })
    }

    @Test
    fun `an unknown ability is never assumed`() {
        assertEquals(2.0, multiplier(null, GROUND, POISON), 0.0)
        // Vanilla tables declare no abilities, so Gastly's Levitate stays unclaimed.
        assertNull(gen3Rules.abilityOf(mon(92)))
    }

    @Test
    fun `gaps need a shared weakness that nobody covers`() {
        val exposed = matrix(gen6, member(DRAGON), member(GRASS), member(FLYING))
        assertTrue("Team gap: 3 weak to Ice, 0 resists" in exposed.gapMessages)
        assertEquals(ICE, exposed.defensiveGaps.first().type)
        val covered = matrix(gen6, member(DRAGON), member(GRASS), member(FLYING), member(WATER))
        assertTrue(covered.defensiveGaps.none { it.type == ICE })
        assertTrue(matrix(gen6, member(GRASS)).gapMessages.isEmpty())
    }

    @Test
    fun `offensive coverage counts members with a real super effective attack`() {
        val matrix = matrix(gen6,
            member(FIRE, moves = listOf(move(FIRE), move(FIRE)), name = "A"),
            member(FIRE, moves = listOf(move(FIRE)), name = "B"),
            member(FIGHTING, moves = listOf(move(FIGHTING, "Seismic Toss"), move(FIGHTING, category = MoveCategory.STATUS)), name = "C")
        )
        assertEquals(listOf("A", "B"), matrix.offense.single { it.type == GRASS }.superEffectiveMembers)
        assertTrue(matrix.offense.single { it.type == NORMAL }.superEffectiveMembers.isEmpty())
        assertEquals(gen6.types - setOf(GRASS, ICE, BUG, STEEL), matrix.offensiveGaps)
    }

    @Test
    fun `team size and typing are validated`() {
        assertNull(TeamTypeMatrixAnalyzer.analyze(emptyList(), gen6))
        assertNull(TeamTypeMatrixAnalyzer.analyze(List(7) { member(FIRE) }, gen6))
        assertNull(TeamTypeMatrixAnalyzer.analyze(listOf(member()), gen6))
        assertNotNull(TeamTypeMatrixAnalyzer.analyze(List(6) { member(FIRE) }, gen6))
    }

    @Test
    fun `party adapter skips eggs and refuses a partly unknown team`() {
        val team = gen3Rules.teamOf(listOf(mon(6, moves = listOf(53)), mon(3, isEgg = true), mon(0, isEmpty = true), mon(9, currentHp = 0)))!!
        assertEquals(listOf("Mon6", "Mon9"), team.map { it.name })
        assertEquals(listOf(FIRE, FLYING), team[0].types)
        assertEquals(listOf("Flamethrower"), team[0].moves.map { it.name })
        assertNull(gen3Rules.teamOf(listOf(mon(6), mon(9999))))
        assertNull(gen3Rules.teamOf(emptyList()))
    }

    @Test
    fun `observed H and S settings replace the default chart`() {
        val profile = RomHackProfile.DEFAULT_FIRERED.copy(
            id = "pokemon_heart_and_soul", engine = "pokeemerald-expansion", gameDataPackId = "hns_2_0_5", hasPhysSpecSplit = true
        )
        fun rules(settings: HnsChallengeSettingsSnapshot?) = TacticsRules.of(profile, HeartAndSoul205DataPack, settings)
        val off = HnsChallengeField(observed = true, raw = 0)
        val on = HnsChallengeField(observed = true, raw = 1)
        val clefable = mon(36)

        assertEquals(18, rules(null)!!.chart.types.size)
        val classic = rules(HnsChallengeSettingsSnapshot(txModeFairyTypes = off))!!
        assertEquals(17, classic.chart.types.size)
        assertEquals(listOf(NORMAL), classic.typesOf(clefable))
        assertEquals(listOf(FAIRY), rules(HnsChallengeSettingsSnapshot(txModeFairyTypes = on))!!.typesOf(clefable))
        assertNull(rules(HnsChallengeSettingsSnapshot(txRandomType = on)))
        assertNull(rules(HnsChallengeSettingsSnapshot(txRandomTypeEffectiveness = on)))
        assertNotNull(rules(null)!!.abilityOf(clefable))
        assertNull(rules(HnsChallengeSettingsSnapshot(txRandomAbilities = on))!!.abilityOf(clefable))
    }
}
