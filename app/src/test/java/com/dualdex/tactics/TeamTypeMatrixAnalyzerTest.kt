package com.dualdex.tactics

import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.PokemonType.*
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.romhack.RomHackProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
        DefensiveAbilities.apply(ability, attack, chart.effectiveness(attack, types.toList()), chart.generation)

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
    }

    @Test
    fun `a declared ability is a labelled assumption and never hides a weakness`() {
        val row = matrix(gen6, member(GHOST, POISON, ability = "Levitate", name = "Gastly"), member(FIRE)).taking(GROUND)
        assertEquals(listOf("Gastly" to 2.0, "Mon" to 2.0), row.taken)
        assertEquals(2 to 0, row.weak to row.immune)
        assertEquals(listOf(AbilityAssumption("Gastly", "Levitate", 0.0)), row.abilityAssumptions)
        assertTrue("Team gap: 2 weak to Ground, 0 resists" in
            matrix(gen6, member(GHOST, POISON, ability = "Levitate"), member(FIRE)).gapMessages)
        assertTrue(matrix(gen6, member(GHOST, POISON, ability = "Levitate")).taking(FIRE).abilityAssumptions.isEmpty())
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
        val taken = gen3.types.associateWith { multiplier("Wonder Guard", it, BUG, GHOST, chart = gen3) }
        assertEquals(setOf(FIRE, FLYING, ROCK, GHOST, DARK), taken.filterValues { it > 1.0 }.keys)
        assertEquals(12, taken.values.count { it == 0.0 })
    }

    @Test
    fun `an unknown ability is never assumed`() {
        assertEquals(2.0, multiplier(null, GROUND, POISON), 0.0)
        // Vanilla tables declare no abilities, so Gastly's Levitate stays unclaimed.
        assertNull(gen3Rules.declaredAbilityOf(mon(92)))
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
        val team = gen3Rules.teamOf(listOf(mon(6, moves = listOf(53)), mon(3, isEgg = true), mon(0, isEmpty = true), mon(9, currentHp = 0)), healthyOnly = false)!!
        assertEquals(listOf("Mon6", "Mon9"), team.map { it.name })
        assertEquals(listOf(FIRE, FLYING), team[0].types)
        assertEquals(listOf("Flamethrower"), team[0].moves.map { it.name })
        assertNull(gen3Rules.teamOf(listOf(mon(6), mon(9999)), healthyOnly = false))
        assertNull(gen3Rules.teamOf(emptyList(), healthyOnly = false))
    }

    private fun request(party: List<ParsedPokemon>, healthyOnly: Boolean) =
        TeamMatrixRequest(party, RomHackProfile.DEFAULT_FIRERED, Gen3VanillaDataPack, null, healthyOnly)

    @Test
    fun `a fainted teammate covers the full roster but not the live team`() {
        val party = listOf(mon(9), mon(134), mon(50, currentHp = 0)) // Blastoise, Vaporeon, fainted Diglett
        val gap = "Team gap: 2 weak to Electric, 0 resists"
        val live = TeamMatrixCache().get(request(party, healthyOnly = true)) as TeamMatrixOutcome.Ready
        assertEquals(2, live.matrix.teamSize)
        assertTrue(gap in live.matrix.gapMessages)
        assertEquals("Live (healthy): 2 of 3 Pokémon", live.scope)
        val roster = TeamMatrixCache().get(request(party, healthyOnly = false)) as TeamMatrixOutcome.Ready
        assertFalse(gap in roster.matrix.gapMessages)
        assertEquals("Full roster: 3 Pokémon", roster.scope)
    }

    @Test
    fun `an all fainted party has no healthy coverage`() {
        val party = listOf(mon(9, currentHp = 0), mon(50, currentHp = 0))
        assertEquals(TeamMatrixOutcome.Unavailable("Every Pokémon has fainted, so there is no healthy type coverage."),
            TeamMatrixCache().get(request(party, healthyOnly = true)))
        assertTrue(TeamMatrixCache().get(request(party, healthyOnly = false)) is TeamMatrixOutcome.Ready)
        assertTrue(TeamMatrixCache().get(request(emptyList(), healthyOnly = true)) is TeamMatrixOutcome.Unavailable)
    }

    @Test
    fun `the matrix is reused until a challenge rule changes`() {
        val cache = TeamMatrixCache()
        fun get(settings: HnsChallengeSettingsSnapshot?) =
            cache.get(TeamMatrixRequest(listOf(mon(36)), hnsProfile, HeartAndSoul205DataPack, settings, healthyOnly = true))
        fun TeamMatrixOutcome.typeCount() = (this as TeamMatrixOutcome.Ready).matrix.defense.size

        val withFairy = get(HnsChallengeSettingsSnapshot(txModeFairyTypes = setting(1)))
        assertEquals(18, withFairy.typeCount())
        assertSame(withFairy, get(HnsChallengeSettingsSnapshot(txModeFairyTypes = setting(1)))) // steady 10 Hz poll
        assertEquals(17, get(HnsChallengeSettingsSnapshot(txModeFairyTypes = setting(0))).typeCount())
        assertTrue(get(HnsChallengeSettingsSnapshot(txRandomType = setting(1))) is TeamMatrixOutcome.Unavailable)
        val split = get(HnsChallengeSettingsSnapshot(optionStyle = setting(0)))
        assertNotSame(split, get(HnsChallengeSettingsSnapshot(optionStyle = setting(1))))
    }

    @Test
    fun `H and S option style picks the move category`() {
        fun category(raw: Int, move: Int) = hnsRules(HnsChallengeSettingsSnapshot(optionStyle = setting(raw)))!!.move(move)!!.category
        assertEquals(MoveCategory.PHYSICAL, category(0, 9)) // Thunder Punch
        assertEquals(MoveCategory.SPECIAL, category(1, 9))
        assertEquals(MoveCategory.STATUS, category(1, 92)) // Toxic
        assertEquals(setOf(MoveCategory.PHYSICAL, MoveCategory.SPECIAL),
            hnsRules(null)!!.run { categoriesOf(move(9)!!) }.toSet())
    }

    @Test
    fun `observed H and S settings replace the default chart`() {
        fun rules(settings: HnsChallengeSettingsSnapshot?) = hnsRules(settings)
        val off = setting(0)
        val on = setting(1)
        val clefable = mon(36)

        assertEquals(18, rules(null)!!.chart.types.size)
        val classic = rules(HnsChallengeSettingsSnapshot(txModeFairyTypes = off))!!
        assertEquals(17, classic.chart.types.size)
        assertEquals(listOf(NORMAL), classic.typesOf(clefable))
        assertEquals(listOf(FAIRY), rules(HnsChallengeSettingsSnapshot(txModeFairyTypes = on))!!.typesOf(clefable))
        assertNull(rules(HnsChallengeSettingsSnapshot(txRandomType = on)))
        assertNull(rules(HnsChallengeSettingsSnapshot(txRandomTypeEffectiveness = on)))
        assertNotNull(rules(null)!!.declaredAbilityOf(clefable))
        assertNull(rules(HnsChallengeSettingsSnapshot(txRandomAbilities = on))!!.declaredAbilityOf(clefable))
    }
}
