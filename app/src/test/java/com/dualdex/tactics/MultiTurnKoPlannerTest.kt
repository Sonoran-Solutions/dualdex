package com.dualdex.tactics

import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiTurnKoPlannerTest {

    private fun plan(
        rolls: List<Int>, hp: Int, maxHp: Int = hp, config: TurnResidualConfig = TurnResidualConfig(), crit: CritModel? = null
    ): KoPlan = (MultiTurnKoPlanner.plan(rolls, hp, maxHp, config, crit) as KoPlanOutcome.Planned).plan

    private fun assertFraction(numerator: Long, denominator: Long, actual: ExactProbability) =
        assertEquals(ExactProbability.of(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator)), actual)

    /** 1-based turn by which the KO is certain, or null. */
    private fun KoPlan.guaranteedTurn(): Int? = koByTurn.indexOfFirst { it.isCertain }.takeIf { it >= 0 }?.plus(1)

    @Test
    fun `sixteen rolls give the exact two hit fraction`() {
        // Rolls 45..60 against 100 HP: 55 of the 256 ordered pairs sum below 100.
        val plan = plan((45..60).toList(), 100)
        assertTrue(plan.ohko!!.isImpossible)
        assertFraction(201, 256, plan.twoHitKo!!)
        assertTrue(plan.threeHitKo!!.isCertain)
        assertEquals("78.5% chance to 2HKO (guaranteed 3HKO)", plan.summary)
    }

    @Test
    fun `one hit KO counts rolls and four hit KO is reported`() {
        assertFraction(6, 16, plan((85..100).toList(), 95).ohko!!)
        assertEquals("guaranteed OHKO", plan((95..110).toList(), 95).summary)
        assertEquals("guaranteed 4HKO", plan(List(16) { 25 }, 100).summary)
        assertEquals("no KO within 4 hits", plan(List(16) { 24 }, 100).summary)
        assertEquals("no KO within 4 hits", plan(List(16) { 0 }, 100).summary)
    }

    @Test
    fun `255 of 256 is never called guaranteed`() {
        // Only 49 + 49 misses 99 HP.
        val plan = plan(List(15) { 50 } + 49, 99)
        assertFraction(255, 256, plan.twoHitKo!!)
        assertFalse(plan.twoHitKo!!.isCertain)
        assertEquals("99.6% chance to 2HKO (guaranteed 3HKO)", plan.summary)
    }

    @Test
    fun `percent text reserves 100 and 0 for certain and impossible events`() {
        val nearlyCertain = plan(List(255) { 50 } + 49, 99).twoHitKo!!
        assertFraction(65535, 65536, nearlyCertain)
        assertEquals(">99.9%", nearlyCertain.toPercentText())
        assertEquals("<0.1%", ExactProbability.of(BigInteger.ONE, BigInteger.valueOf(65536)).toPercentText())
        assertEquals("100.0%", ExactProbability.of(BigInteger.TEN, BigInteger.TEN).toPercentText())
        assertEquals("0.0%", ExactProbability.of(BigInteger.ZERO, BigInteger.TEN).toPercentText())
        assertEquals("87.5%", ExactProbability.of(BigInteger.valueOf(7), BigInteger.valueOf(8)).toPercentText())
    }

    @Test
    fun `Leftovers turns a two hit KO into a three hit KO`() {
        assertEquals("guaranteed 2HKO", plan(listOf(80), 160).summary)
        val healed = plan(listOf(80), 160, config = TurnResidualConfig(item = ResidualItem.LEFTOVERS))
        assertTrue(healed.twoHitKo!!.isImpossible) // 160-80+10-80 = 10
        assertEquals("guaranteed 3HKO after Leftovers", healed.summary)
    }

    @Test
    fun `Leftovers never heals above max HP and is not credited for an OHKO`() {
        // Uncapped healing would reach 170 after a harmless roll and survive the 160 that follows.
        val config = TurnResidualConfig(item = ResidualItem.LEFTOVERS)
        assertFraction(3, 4, plan(listOf(0, 160), 160, config = config).twoHitKo!!)
        assertEquals("guaranteed OHKO", plan(listOf(160), 160, config = config).summary)
    }

    @Test
    fun `Stealth Rock and Sandstorm turn a three hit KO into a guaranteed two hit KO`() {
        assertEquals("guaranteed 3HKO", plan(listOf(60), 160).summary)
        val plan = plan(listOf(60), 160, config = TurnResidualConfig(
            generation = 4, stealthRock = StealthRockDamage.NEUTRAL, weather = ResidualWeather.SANDSTORM
        ))
        // 160-20 -60-10 -60-10 = 0: the second Sandstorm tick finishes it.
        assertTrue(plan.koOnHitByTurn[1].isImpossible)
        assertTrue(plan.twoHitKo!!.isCertain)
        assertEquals("guaranteed 2HKO after Stealth Rock & Sandstorm", plan.summary)
    }

    @Test
    fun `weather immunity and airborne targets ignore their residuals`() {
        val sand = TurnResidualConfig(weather = ResidualWeather.SANDSTORM, weatherImmune = true)
        assertEquals("no KO within 4 hits", plan(listOf(0), 1, 160, sand).summary)
        val spikes = TurnResidualConfig(spikesLayers = 3, grounded = false)
        assertEquals("guaranteed 2HKO", plan(listOf(80), 160, config = spikes).summary)
    }

    @Test
    fun `entry hazards use exact fractions with a minimum of one`() {
        fun survivesEntryAt(hp: Int, maxHp: Int, config: TurnResidualConfig) = !plan(listOf(0), hp, maxHp, config).faintsOnEntry
        for ((rock, loss) in listOf(
            StealthRockDamage.QUARTER_EFFECTIVE to 9, StealthRockDamage.HALF_EFFECTIVE to 18, StealthRockDamage.NEUTRAL to 37,
            StealthRockDamage.DOUBLE_EFFECTIVE to 75, StealthRockDamage.QUADRUPLE_EFFECTIVE to 150
        )) {
            val config = TurnResidualConfig(generation = 4, stealthRock = rock) // max HP 301
            assertFalse("$rock", survivesEntryAt(loss, 301, config))
            assertTrue("$rock", survivesEntryAt(loss + 1, 301, config))
        }
        for ((layers, loss) in listOf(1 to 37, 2 to 50, 3 to 75)) {
            val config = TurnResidualConfig(spikesLayers = layers)
            assertFalse(survivesEntryAt(loss, 301, config))
            assertTrue(survivesEntryAt(loss + 1, 301, config))
        }
        val tiny = TurnResidualConfig(generation = 4, stealthRock = StealthRockDamage.QUARTER_EFFECTIVE)
        assertEquals("faints on entry to Stealth Rock", plan(listOf(0), 1, 10, tiny).summary)
        assertEquals(StealthRockDamage.DOUBLE_EFFECTIVE, StealthRockDamage.forEffectiveness(2.0))
        assertEquals(null, StealthRockDamage.forEffectiveness(3.0))
    }

    @Test
    fun `Toxic escalates one sixteenth per turn`() {
        val toxic = TurnResidualConfig(status = ResidualStatus.TOXIC)
        // Max 160: 10, 20, 30, 40 -> cumulative 10, 30, 60, 100.
        for ((hp, turn) in listOf(10 to 1, 11 to 2, 30 to 2, 31 to 3, 60 to 3, 61 to 4, 100 to 4)) {
            assertEquals("hp $hp", turn, plan(listOf(0), hp, 160, toxic).guaranteedTurn())
        }
        assertEquals(null, plan(listOf(0), 101, 160, toxic).guaranteedTurn())
        // floor(100 / 16) * 5 = 30, starting from the fifth poisoned turn.
        val fifth = toxic.copy(toxicCounter = 5)
        assertEquals(1, plan(listOf(0), 30, 100, fifth).guaranteedTurn())
        assertEquals(2, plan(listOf(0), 31, 100, fifth).guaranteedTurn())
        // The sixteenth is at least 1 before it is multiplied: 1 + 2 + 3 + 4 = 10 of 15.
        assertEquals(4, plan(listOf(0), 10, 15, toxic).guaranteedTurn())
        assertEquals(null, plan(listOf(0), 11, 15, toxic).guaranteedTurn())
        // The multiplier stops at 15: 1500 of 1600 on turn one, the same again on turn two.
        val capped = toxic.copy(toxicCounter = 15)
        assertEquals(1, plan(listOf(0), 1500, 1600, capped).guaranteedTurn())
        assertEquals(2, plan(listOf(0), 1501, 1600, capped).guaranteedTurn())
    }

    @Test
    fun `Toxic floors the sixteenth before multiplying it`() {
        // 105 HP: 43 + 6 leaves 56, then 43 + 6 * 2 leaves 1. Flooring 105 * 2 / 16 = 13 would KO.
        val plan = plan(listOf(43), 105, config = TurnResidualConfig(status = ResidualStatus.TOXIC))
        assertTrue(plan.twoHitKo!!.isImpossible)
        assertEquals(3, plan.guaranteedTurn())
    }

    @Test
    fun `cumulative odds are listed whenever the turns differ`() {
        val coinFlip = plan(listOf(0, 100), 100)
        assertEquals("KO by end of turn: T1 50.0% · T2 75.0% · T3 87.5% · T4 93.8%", coinFlip.cumulativeText)
        assertEquals(
            "Move: 50.0% chance to OHKO\nKO by end of turn: T1 50.0% · T2 75.0% · T3 87.5% · T4 93.8%",
            KoPlannerAttack("Move", listOf(0, 100)).describe(100, 100, TurnResidualConfig())
        )
        assertEquals("KO by end of turn: T1 0.0% · T2 100.0% · T3 100.0% · T4 100.0%", plan(listOf(50), 100).cumulativeText)
        assertEquals(null, plan(listOf(100), 100).cumulativeText)
        assertEquals(null, plan(listOf(0), 100).cumulativeText)
    }

    @Test
    fun `active effects disclose their fraction and generation`() {
        fun labels(config: TurnResidualConfig) = config.assumptionLabels()
        assertEquals(emptyList<String>(), labels(TurnResidualConfig()))
        assertEquals(listOf("Burn 1/8 max HP (Gen 3-6)"), labels(TurnResidualConfig(status = ResidualStatus.BURN)))
        assertEquals(listOf("Burn 1/16 max HP (Gen 7+)"), labels(TurnResidualConfig(generation = 8, status = ResidualStatus.BURN)))
        assertEquals(
            listOf("Sandstorm 1/16 max HP", "Leftovers heal 1/16 max HP", "Toxic ⌊max HP/16⌋×n, n counted from 1"),
            labels(TurnResidualConfig(weather = ResidualWeather.SANDSTORM, item = ResidualItem.LEFTOVERS, status = ResidualStatus.TOXIC))
        )
        assertEquals(listOf("Hail: target is immune"), labels(TurnResidualConfig(weather = ResidualWeather.HAIL, weatherImmune = true)))
        assertEquals(listOf("Sitrus Berry heals 30 HP once at 1/2 HP"), labels(TurnResidualConfig(berry = HealingBerry.SITRUS)))
        assertEquals(listOf("Sitrus Berry heals 1/4 max HP once at 1/2 HP"),
            labels(TurnResidualConfig(generation = 4, berry = HealingBerry.SITRUS)))
        assertEquals(
            listOf("Stealth Rock 1/8 max HP", "Spikes 1/6 max HP", "Focus Sash survives one hit from full HP at 1 HP",
                "Sturdy survives a hit from full HP at 1 HP"),
            labels(TurnResidualConfig(generation = 5, stealthRock = StealthRockDamage.NEUTRAL, spikesLayers = 2,
                focusSash = true, sturdy = true))
        )
    }

    @Test
    fun `burn and poison fractions follow the generation`() {
        fun loss(config: TurnResidualConfig): Int =
            (1..160).last { plan(listOf(0), it, 160, config).ohko!!.isCertain }
        assertEquals(20, loss(TurnResidualConfig(generation = 3, status = ResidualStatus.BURN)))
        assertEquals(20, loss(TurnResidualConfig(generation = 6, status = ResidualStatus.BURN)))
        assertEquals(10, loss(TurnResidualConfig(generation = 7, status = ResidualStatus.BURN)))
        assertEquals(20, loss(TurnResidualConfig(generation = 7, status = ResidualStatus.POISON)))
        assertEquals(10, loss(TurnResidualConfig(weather = ResidualWeather.HAIL)))
        assertEquals(20, loss(TurnResidualConfig(generation = 4, item = ResidualItem.BLACK_SLUDGE)))
        // Residuals never round down to nothing.
        assertEquals(1, plan(listOf(0), 1, 7, TurnResidualConfig(status = ResidualStatus.BURN)).guaranteedTurn())
    }

    @Test
    fun `Black Sludge heals Poison types like Leftovers`() {
        val config = TurnResidualConfig(generation = 4, item = ResidualItem.BLACK_SLUDGE, isPoisonType = true)
        assertEquals("guaranteed 3HKO after Black Sludge", plan(listOf(80), 160, config = config).summary)
    }

    @Test
    fun `Sitrus Berry triggers once at half HP`() {
        val sitrus = TurnResidualConfig(generation = 4, berry = HealingBerry.SITRUS)
        // 160-80 = 80 (exactly half) +40 = 120, -80 = 40 with no second berry, then KO.
        assertEquals("guaranteed 3HKO after Sitrus Berry", plan(listOf(80), 160, config = sitrus).summary)
        // 160-79 = 81 is above half, so the berry waits for the second hit: 2 + 40 = 42, KO on turn 3.
        val late = plan(listOf(79), 160, config = sitrus)
        assertTrue(late.twoHitKo!!.isImpossible && late.threeHitKo!!.isCertain)
    }

    @Test
    fun `berry amounts and thresholds are exact`() {
        // 160 -65 -65 = 30: Gen 4 heals to 70 and survives a third 65; Gen 3 heals to 60 and does not.
        val gen4 = TurnResidualConfig(generation = 4, berry = HealingBerry.SITRUS)
        assertEquals(4, plan(listOf(65), 160, config = gen4).guaranteedTurn())
        assertEquals(3, plan(listOf(65), 160, config = gen4.copy(generation = 3)).guaranteedTurn())
        // Oran: 100-50 = 50 +10 = 60, -50 = 10, KO on turn 3.
        assertEquals(3, plan(listOf(50), 100, config = TurnResidualConfig(berry = HealingBerry.ORAN)).guaranteedTurn())
        // One HP above half does not trigger: 101-50 = 51, then 1 -> +10 = 11.
        assertEquals(3, plan(listOf(50), 101, config = TurnResidualConfig(berry = HealingBerry.ORAN)).guaranteedTurn())

        // Pinch: 120-60 = 60 is above a quarter, so without Gluttony the second hit KOs.
        val pinch = TurnResidualConfig(generation = 8, berry = HealingBerry.PINCH_THIRD)
        assertEquals("guaranteed 2HKO", plan(listOf(60), 120, config = pinch).summary)
        assertEquals("guaranteed 3HKO after pinch berry", plan(listOf(60), 120, config = pinch.copy(gluttony = true)).summary)
        // 160-60-60 = 40 is exactly a quarter: +53 = 93 leaves 33 after a third hit, KO on turn 4.
        assertEquals(4, plan(listOf(60), 160, config = pinch).guaranteedTurn())
        // At 41 it does not trigger yet, and the third hit KOs from there.
        assertEquals(3, plan(listOf(60), 161, 163, pinch).guaranteedTurn())
        // 100-46-46 = 8: a third heals to 41 and the third hit KOs; a half heals to 58 and survives it.
        assertEquals(3, plan(listOf(46), 100, config = pinch).guaranteedTurn())
        assertEquals(4, plan(listOf(46), 100, config = pinch.copy(berry = HealingBerry.PINCH_HALF)).guaranteedTurn())
    }

    @Test
    fun `Focus Sash survives at one HP then faints to residual damage`() {
        val sash = TurnResidualConfig(generation = 4, focusSash = true)
        assertEquals("guaranteed 2HKO after Focus Sash", plan(listOf(500), 100, config = sash).summary)

        val sand = plan(listOf(500), 100, config = sash.copy(weather = ResidualWeather.SANDSTORM))
        assertTrue(sand.koOnHitByTurn[0].isImpossible)
        assertTrue(sand.ohko!!.isCertain)
        assertEquals("guaranteed OHKO after Focus Sash & Sandstorm", sand.summary)
        assertTrue(plan(listOf(500), 100, config = sash.copy(status = ResidualStatus.BURN)).ohko!!.isCertain)

        // Any missing HP, including entry damage, breaks the sash.
        assertEquals("guaranteed OHKO", plan(listOf(500), 99, 100, sash).summary)
        assertEquals("guaranteed OHKO after Stealth Rock",
            plan(listOf(500), 100, config = sash.copy(stealthRock = StealthRockDamage.NEUTRAL)).summary)
    }

    @Test
    fun `Sturdy survives a full HP hit only from Gen 5`() {
        assertEquals("guaranteed 2HKO after Sturdy",
            plan(listOf(500), 100, config = TurnResidualConfig(generation = 5, sturdy = true)).summary)
        assertEquals("guaranteed OHKO", plan(listOf(500), 100, config = TurnResidualConfig(generation = 4, sturdy = true)).summary)
    }

    @Test
    fun `critical hits shift the probability by their exact chance`() {
        val sixteenth = plan(listOf(50), 100, crit = CritModel(listOf(100), 1, 16))
        assertFraction(1, 16, sixteenth.ohko!!)
        assertEquals("6.3% chance to OHKO (guaranteed 2HKO)", sixteenth.summary)
        assertFraction(1, 24, plan(listOf(50), 100, crit = CritModel(listOf(100), 1, 24)).ohko!!)
        // 7/8 * 1/2 + 1/8 * 3/4, with roll vectors of different lengths.
        assertFraction(17, 32, plan(listOf(90, 100), 100, crit = CritModel(listOf(90, 100, 110, 120), 1, 8)).ohko!!)
        assertTrue(plan(listOf(50), 100, crit = CritModel(listOf(100), 0, 1)).ohko!!.isImpossible)
        assertTrue(plan(listOf(50), 100, crit = CritModel(listOf(100), 1, 1)).ohko!!.isCertain)
    }

    @Test
    fun `distribution matches brute force enumeration of every sequence`() {
        val rolls = listOf(21, 24, 24, 27, 31)
        val config = TurnResidualConfig(item = ResidualItem.LEFTOVERS, status = ResidualStatus.POISON)
        val maxHp = 97
        val koCounts = LongArray(4)
        fun walk(turn: Int, hp: Int) {
            for (roll in rolls) {
                var next = hp - roll
                if (next > 0) next = minOf(maxHp, next + 6) - 12
                if (next <= 0) for (t in turn until 4) koCounts[t] += pow(rolls.size, 3 - turn)
                else if (turn < 3) walk(turn + 1, next)
            }
        }
        walk(0, maxHp)
        val plan = plan(rolls, maxHp, config = config)
        // Each count above is in units of full four-turn sequences.
        koCounts.forEachIndexed { turn, count -> assertFraction(count, pow(rolls.size, 4), plan.koByTurn[turn]) }
        assertTrue(koCounts.toList() == koCounts.sorted() && koCounts[2] in 1 until pow(rolls.size, 4))
    }

    private fun pow(base: Int, exponent: Int): Long = (0 until exponent).fold(1L) { product, _ -> product * base }

    @Test
    fun `turns past the last PP have no probability`() {
        // 50 damage into 100 HP: impossible on turn one, certain from turn two.
        for (turns in 1..MultiTurnKoPlanner.MAX_TURNS) {
            val plan = (MultiTurnKoPlanner.plan(listOf(50), 100, 100, turns = turns) as KoPlanOutcome.Planned).plan
            val getters = listOf(plan.ohko, plan.twoHitKo, plan.threeHitKo, plan.fourHitKo)
            assertEquals("$turns turns", plan.koByTurn + List(4 - turns) { null }, getters)
            assertTrue(plan.ohko!!.isImpossible)
            if (turns >= 2) assertTrue(getters.subList(1, turns).all { it!!.isCertain })
        }
        val empty = KoPlan(emptyList(), emptyList(), faintsOnEntry = false, summary = "")
        assertEquals(List(5) { null }, listOf(empty.ohko, empty.twoHitKo, empty.threeHitKo, empty.fourHitKo, empty.cumulativeText))
    }

    @Test
    fun `invalid inputs are refused without a probability`() {
        fun refused(
            rolls: List<Int> = listOf(10), hp: Int = 50, maxHp: Int = 100,
            config: TurnResidualConfig = TurnResidualConfig(), crit: CritModel? = null
        ) = assertTrue(MultiTurnKoPlanner.plan(rolls, hp, maxHp, config, crit) is KoPlanOutcome.Refused)

        refused(rolls = emptyList())
        refused(rolls = listOf(10, -1))
        refused(rolls = List(MultiTurnKoPlanner.MAX_ROLLS + 1) { 1 })
        refused(maxHp = 0)
        refused(maxHp = -5)
        refused(hp = 0)
        refused(hp = 101)
        refused(hp = 1, maxHp = Int.MAX_VALUE)
        refused(crit = CritModel(emptyList(), 1, 16))
        refused(crit = CritModel(listOf(-1), 1, 16))
        refused(crit = CritModel(listOf(10), -1, 16))
        refused(crit = CritModel(listOf(10), 17, 16))
        refused(crit = CritModel(listOf(10), 1, 0))
        refused(config = TurnResidualConfig(spikesLayers = 4))
        refused(config = TurnResidualConfig(toxicCounter = 0))
        refused(config = TurnResidualConfig(toxicCounter = 16))
        refused(config = TurnResidualConfig(generation = 3, stealthRock = StealthRockDamage.NEUTRAL))
        refused(config = TurnResidualConfig(generation = 3, focusSash = true))
        refused(config = TurnResidualConfig(generation = 4, focusSash = true, item = ResidualItem.LEFTOVERS))
    }

    @Test
    fun `what-if assumptions map to the generation and target typing`() {
        val picked = KoPlannerAssumptions(
            item = AssumedItem.FOCUS_SASH, weather = ResidualWeather.SANDSTORM, stealthRock = true, spikesLayers = 2, sturdy = true
        )
        val steelFlying = listOf(com.dualdex.pokemon.PokemonType.STEEL, com.dualdex.pokemon.PokemonType.FLYING)
        val modern = picked.toConfig(8, steelFlying, rockEffectiveness = 1.0)
        assertEquals(StealthRockDamage.NEUTRAL, modern.stealthRock)
        assertTrue(modern.focusSash && modern.sturdy && modern.weatherImmune && !modern.grounded)
        // Nothing Gen 3 lacks survives, so the plan is never refused for a stale pick.
        val gen3 = picked.toConfig(3, steelFlying, rockEffectiveness = 1.0)
        assertTrue(gen3.stealthRock == null && !gen3.focusSash && !gen3.sturdy)
        assertTrue(MultiTurnKoPlanner.plan(listOf(10), 50, 100, gen3) is KoPlanOutcome.Planned)
        // A foe already on the field takes no entry damage; its visible status applies until overridden.
        val fielded = picked.toConfig(8, steelFlying, 1.0, ResidualStatus.BURN, entryHazards = false)
        assertTrue(fielded.stealthRock == null && fielded.spikesLayers == 0)
        assertEquals(ResidualStatus.BURN, fielded.status)
        assertEquals(ResidualStatus.NONE,
            picked.copy(status = ResidualStatus.NONE).toConfig(8, steelFlying, 1.0, ResidualStatus.BURN).status)
    }
}
