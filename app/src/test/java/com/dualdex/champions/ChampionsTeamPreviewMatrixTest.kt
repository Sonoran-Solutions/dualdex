package com.dualdex.champions

import com.dualdex.calculator.StatBlock
import com.dualdex.champions.ui.ChampionsTypeCoverageAnalyzer
import com.dualdex.champions.ui.CoverageMove
import com.dualdex.champions.ui.SynergyMember
import com.dualdex.pokemon.PokemonType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChampionsTeamPreviewMatrixTest {
    private val tackle = PreviewMove("Tackle", PokemonType.NORMAL, PreviewMoveCategory.PHYSICAL, 40)
    private val earthquake = PreviewMove("Earthquake", PokemonType.GROUND, PreviewMoveCategory.PHYSICAL, 100, isSpread = true)
    private val surf = PreviewMove("Surf", PokemonType.WATER, PreviewMoveCategory.SPECIAL, 90, isSpread = true)
    private val tailwind = PreviewMove("Tailwind", PokemonType.FLYING, PreviewMoveCategory.STATUS)

    private fun mon(
        name: String,
        vararg moves: PreviewMove = arrayOf(tackle),
        types: List<PokemonType> = listOf(PokemonType.NORMAL),
        atk: Int = 100,
        spa: Int = 100,
        spe: Int = 100,
        hp: Int = 150,
        immunities: Set<PokemonType> = emptySet()
    ) = PreviewPokemon(name, types, StatBlock(hp, atk, 100, spa, 100, spe), moves.toList(), immunities = immunities)

    private fun team(size: Int = 6) = List(size) { mon("P$it") }

    @Test
    fun `full teams give 6x6 matchups, 15 leads and 15 sets of four`() {
        val matrix = ChampionsTeamPreviewMatrix(team(), team())
        assertEquals(6, matrix.matchups.size)
        assertTrue(matrix.matchups.all { it.size == 6 })
        assertEquals(15, matrix.leads.map { setOf(it.first, it.second) }.toSet().size)
        assertEquals(15, matrix.leads.size)
        assertEquals(15, matrix.bringFours.map { it.members }.toSet().size)
        assertTrue(matrix.bringFours.all { it.members.toSet().size == 4 && it.members.all { m -> m in 0..5 } })
    }

    @Test
    fun `four Pokemon give 6 leads and one set of four`() {
        val matrix = ChampionsTeamPreviewMatrix(team(4), team(5))
        assertEquals(6, matrix.leads.size)
        assertEquals(listOf(0, 1, 2, 3), matrix.bringFours.single().members)
    }

    @Test
    fun `team sizes outside 4 to 6 are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { ChampionsTeamPreviewMatrix(team(3), team()) }
        assertThrows(IllegalArgumentException::class.java) { ChampionsTeamPreviewMatrix(team(), team(7)) }
    }

    @Test
    fun `damage estimate matches a hand calculation`() {
        val garchomp = mon("Garchomp", earthquake, types = listOf(PokemonType.DRAGON, PokemonType.GROUND), atk = 182)
        // floor(floor(22*100*182/100)/50)+2 = 82; x0.925 roll x0.75 spread x1.5 STAB, 150 HP.
        assertEquals(82 * 0.925 * 0.75 * 1.5 / 150, ChampionsTeamPreviewMatrix.estimateDamage(garchomp, mon("t"), earthquake), 1e-9)
        assertEquals(1.0, ChampionsTeamPreviewMatrix.estimateDamage(garchomp, mon("t", types = listOf(PokemonType.STEEL)), earthquake), 0.0)
        assertEquals(0.0, ChampionsTeamPreviewMatrix.estimateDamage(garchomp, mon("t", types = listOf(PokemonType.FLYING)), earthquake), 0.0)
        assertEquals(0.0, ChampionsTeamPreviewMatrix.estimateDamage(garchomp, mon("t", immunities = setOf(PokemonType.GROUND)), earthquake), 0.0)
        assertEquals(0.0, ChampionsTeamPreviewMatrix.estimateDamage(garchomp, mon("t"), tailwind), 0.0)
    }

    @Test
    fun `equal teams are perfectly even`() {
        val matrix = ChampionsTeamPreviewMatrix(team(), team())
        assertTrue(matrix.leads.all { it.averageScore == 0.0 && it.worstScore == 0.0 })
        assertEquals(0, matrix.matchups[0][0].speedEdge)
        // Equal scores keep team order.
        assertEquals(0 to 1, matrix.bestLead.let { it.first to it.second })
        assertEquals(listOf(0, 1, 2, 3), matrix.bestBringFour.members)
    }

    @Test
    fun `the strongest pair is the best lead and is brought`() {
        val mine = team().toMutableList()
        mine[2] = mon("C", surf, types = listOf(PokemonType.WATER), spa = 180, spe = 150)
        mine[5] = mon("F", surf, types = listOf(PokemonType.WATER), spa = 170, spe = 140)
        val theirs = List(6) { mon("R$it", types = listOf(PokemonType.ROCK)) }
        val matrix = ChampionsTeamPreviewMatrix(mine, theirs)
        assertEquals(2 to 5, matrix.bestLead.let { it.first to it.second })
        assertTrue(matrix.bestBringFour.members.containsAll(listOf(2, 5)))
        assertEquals(matrix.bestLead, matrix.bestBringFour.lead)
        assertEquals(emptyList<Int>(), matrix.bestBringFour.uncoveredOpponents)
        assertEquals(surf, matrix.matchups[2][0].bestMove)
        val withoutWater = matrix.bringFours.single { it.members == listOf(0, 1, 3, 4) }
        assertEquals((0..5).toList(), withoutWater.uncoveredOpponents)
    }

    @Test
    fun `speed control is flagged and rewarded`() {
        val mine = team().toMutableList()
        mine[3] = mon("D", tackle, tailwind)
        mine[4] = mon("E", tackle, PreviewMove("Icy Wind", PokemonType.ICE, PreviewMoveCategory.SPECIAL, 55, isSpread = true))
        val matrix = ChampionsTeamPreviewMatrix(mine, team())
        val both = matrix.leads.single { it.first == 3 && it.second == 4 }
        assertEquals(setOf(SpeedControl.TAILWIND, SpeedControl.SPEED_DROP), both.speedControl)
        assertEquals(emptySet<SpeedControl>(), matrix.leads.single { it.first == 0 && it.second == 1 }.speedControl)
        assertTrue(matrix.bestLead.speedControl.isNotEmpty())
        assertEquals(SpeedControl.TRICK_ROOM, SpeedControl.fromMove("Trick Room"))
        assertEquals(SpeedControl.SPEED_DROP, SpeedControl.fromMove("Electroweb"))
        assertNull(SpeedControl.fromMove("Tackle"))
    }

    @Test
    fun `Trick Room turns the speed edge around`() {
        val slow = List(6) { mon("S$it", spe = 40) }
        assertEquals(-1, ChampionsTeamPreviewMatrix(slow, team()).matchups[0][0].speedEdge)
        val matrix = ChampionsTeamPreviewMatrix(slow, team(), trickRoom = true)
        assertEquals(1, matrix.matchups[0][0].speedEdge)
        assertEquals(ChampionsTeamPreviewMatrix.SPEED_WEIGHT, matrix.bestLead.averageScore, 1e-9)
    }

    @Test
    fun `coverage counts damaging moves only`() {
        val mine = List(4) { mon("P$it", earthquake, tailwind) }
        val coverage = ChampionsTeamPreviewMatrix(mine, team()).offensiveCoverage
        assertEquals(18, coverage.size)
        assertEquals(2f, coverage.getValue(PokemonType.STEEL))
        assertEquals(0f, coverage.getValue(PokemonType.FLYING))
        // Tailwind is Flying-type but deals no damage.
        assertEquals(0.5f, coverage.getValue(PokemonType.GRASS))
    }

    @Test
    fun `malformed Pokemon are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { mon("x", types = emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { mon("x", types = listOf(PokemonType.FIRE, PokemonType.FIRE)) }
        assertThrows(IllegalArgumentException::class.java) { mon("x", tackle, tackle, tackle, tackle, tackle) }
        assertThrows(IllegalArgumentException::class.java) { mon("x", hp = 0) }
        assertThrows(IllegalArgumentException::class.java) { PreviewMove("x", PokemonType.FIRE, PreviewMoveCategory.STATUS, 40) }
    }

    private val protect = PreviewMove("Protect", PokemonType.NORMAL, PreviewMoveCategory.STATUS)

    @Test
    fun `a single-target move hits only one opponent per turn`() {
        val attackers = List(4) { mon("A$it", tackle) }
        val defenders = List(4) { mon("D$it", protect) }
        // floor(22*40*100/100/50)+2 = 19; x0.925 x1.5 STAB, 150 HP.
        val one = ChampionsTeamPreviewMatrix.estimateDamage(attackers[0], defenders[0], tackle)
        assertEquals(0.17575, one, 1e-9)
        // Two Tackles land on two bars in total: (0.17575 + 0.17575) / 2, not 0.3515.
        assertTrue(ChampionsTeamPreviewMatrix(attackers, defenders).leads.all { Math.abs(it.averageScore - one) < 1e-9 && Math.abs(it.worstScore - one) < 1e-9 })
        // Incoming damage follows the same rule.
        assertTrue(ChampionsTeamPreviewMatrix(defenders, attackers).leads.all { Math.abs(it.averageScore + one) < 1e-9 })
    }

    @Test
    fun `only spread moves hit both opponents, at three quarters`() {
        val spread = PreviewMove("Swift", PokemonType.NORMAL, PreviewMoveCategory.PHYSICAL, 40, isSpread = true)
        val targets = listOf(mon("x", protect), mon("y", protect))
        val one = 0.17575
        fun turn(vararg attackers: PreviewPokemon) = ChampionsTeamPreviewMatrix.bestTurn(attackers.toList(), targets)
        assertEquals(one * 0.75, turn(mon("a", spread), mon("b", protect)), 1e-9)
        assertEquals((one * 1.5 + one) / 2, turn(mon("a", spread), mon("b", tackle)), 1e-9)
        assertEquals(one / 2, turn(mon("a", tackle), mon("b", protect)), 1e-9)
        assertEquals(0.0, turn(mon("a", protect), mon("b", protect)), 0.0)
    }

    @Test
    fun `Dragon Darts strikes each opponent once at full power`() {
        val darts = PreviewMove("Dragon Darts", PokemonType.DRAGON, PreviewMoveCategory.PHYSICAL, 50)
        val attacker = mon("a", darts, types = listOf(PokemonType.DRAGON))
        val idle = mon("b", protect)
        val target = mon("x", protect)
        // floor(22*50*100/100/50)+2 = 24; x0.925 x1.5 STAB, 150 HP, and no x0.75.
        val dart = 24 * 0.925 * 1.5 / 150
        assertEquals(dart, ChampionsTeamPreviewMatrix.estimateDamage(attacker, target, darts), 1e-9)
        assertEquals(dart, ChampionsTeamPreviewMatrix.bestTurn(listOf(attacker, idle), listOf(target, mon("y", protect))), 1e-9)
        val fairy = mon("fairy", protect, types = listOf(PokemonType.FAIRY))
        assertEquals("only eligible opponents", dart / 2, ChampionsTeamPreviewMatrix.bestTurn(listOf(attacker, idle), listOf(target, fairy)), 1e-9)
        // The same move aimed at one opponent is worth half of it.
        val single = mon("a", darts.copy(name = "Dragon Claw"), types = listOf(PokemonType.DRAGON))
        assertEquals(dart / 2, ChampionsTeamPreviewMatrix.bestTurn(listOf(single, idle), listOf(target, mon("y", protect))), 1e-9)
    }

    @Test
    fun `the pair picks targets and moves together`() {
        val ground = mon("ground", earthquake.copy(name = "High Horsepower", isSpread = false), atk = 400)
        val normal = mon("normal", tackle)
        // Ground cannot hit the Flying type and knocks out the Steel type; the partner must therefore take the Flying type.
        val steel = mon("steel", types = listOf(PokemonType.STEEL))
        val flying = mon("flying", types = listOf(PokemonType.FLYING))
        assertEquals((1.0 + 0.17575) / 2, ChampionsTeamPreviewMatrix.bestTurn(listOf(ground, normal), listOf(steel, flying)), 1e-9)
        // Overkill on one target is worth nothing: two knock-out hits are split.
        val bait = listOf(mon("s1", types = listOf(PokemonType.STEEL)), mon("s2", types = listOf(PokemonType.STEEL)))
        assertEquals(1.0, ChampionsTeamPreviewMatrix.bestTurn(listOf(ground, ground), bait), 0.0)
        assertEquals(0.5, ChampionsTeamPreviewMatrix.bestTurn(listOf(ground, mon("idle", protect)), bait), 0.0)
    }

    @Test
    fun `duplicate and unusable team members are rejected`() {
        val four = team(4)
        assertThrows(IllegalArgumentException::class.java) { ChampionsTeamPreviewMatrix(List(4) { four[0] }, team()) }
        assertThrows(IllegalArgumentException::class.java) { ChampionsTeamPreviewMatrix(team(), four.dropLast(1) + mon(" p0 ")) }
        // The same Pokémon on both sides is a legal mirror.
        assertEquals(6, ChampionsTeamPreviewMatrix(four, four).leads.size)
        assertThrows(IllegalArgumentException::class.java) { mon(" ") }
        assertThrows(IllegalArgumentException::class.java) { PreviewMove("", PokemonType.FIRE, PreviewMoveCategory.STATUS) }
        assertThrows(IllegalArgumentException::class.java) { mon("x", tackle, PreviewMove("tackle ", PokemonType.NORMAL, PreviewMoveCategory.PHYSICAL, 40)) }
        for (bad in listOf(-1, 0, 10001, 3000000, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { mon("x", atk = bad) }
            assertThrows(IllegalArgumentException::class.java) { mon("x", spa = bad) }
            assertThrows(IllegalArgumentException::class.java) { mon("x", hp = bad) }
        }
    }

    @Test
    fun `the largest accepted values do not overflow`() {
        val hardest = PreviewMove("Hardest", PokemonType.NORMAL, PreviewMoveCategory.PHYSICAL, 250)
        val frail = PreviewPokemon("frail", listOf(PokemonType.NORMAL), StatBlock(PreviewPokemon.MAX_STAT, 1, 1, 1, 1, 1), listOf(tackle))
        assertEquals(1.0, ChampionsTeamPreviewMatrix.estimateDamage(mon("x", hardest, atk = PreviewPokemon.MAX_STAT), frail, hardest), 0.0)
    }

    @Test
    fun `preview and synergy agree on the moves that break the type chart`() {
        val expected = mapOf(
            "Freeze-Dry" to mapOf(PokemonType.WATER to 2f, PokemonType.GRASS to 2f, PokemonType.FIRE to 0.5f, PokemonType.STEEL to 0.5f),
            "Flying Press" to mapOf(PokemonType.GRASS to 2f, PokemonType.GHOST to 0f, PokemonType.FLYING to 0.5f, PokemonType.STEEL to 1f, PokemonType.ROCK to 1f)
        )
        for (move in listOf(
            PreviewMove("Freeze-Dry", PokemonType.ICE, PreviewMoveCategory.SPECIAL, 70), PreviewMove("Flying Press", PokemonType.FIGHTING, PreviewMoveCategory.PHYSICAL, 100)
        )) {
            val matrix = ChampionsTeamPreviewMatrix(List(4) { mon("P$it", move) }, team(4))
            val synergy = ChampionsTypeCoverageAnalyzer.offense(listOf(SynergyMember("Any", listOf(PokemonType.NORMAL), null, listOf(CoverageMove(move.name, move.type)))))
            for (tally in synergy) {
                val type = tally.defendingType
                val preview = ChampionsTeamPreviewMatrix.effectiveness(move, mon("t", types = listOf(type)))
                assertEquals("${move.name} vs $type", tally.bestMultiplier.toDouble(), preview, 0.0)
                assertEquals("${move.name} vs $type", tally.bestMultiplier, matrix.offensiveCoverage.getValue(type), 0f)
                expected.getValue(move.name)[type]?.let { assertEquals("${move.name} vs $type", it, tally.bestMultiplier, 0f) }
            }
        }
        val freezeDry = PreviewMove("Freeze-Dry", PokemonType.ICE, PreviewMoveCategory.SPECIAL, 70)
        assertEquals(4.0, ChampionsTeamPreviewMatrix.effectiveness(freezeDry, mon("Swampert", types = listOf(PokemonType.WATER, PokemonType.GROUND))), 0.0)
    }
}
