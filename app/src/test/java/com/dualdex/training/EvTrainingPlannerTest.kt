package com.dualdex.training

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ModernDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EvTrainingPlannerTest {
    private val garchomp = speciesOf(445, "Garchomp", 108, 130, 95, 80, 85, 102)

    private fun speedInputs(base: Int, natureNum: Int = 10, iv: Int = 31) = StatInputs(TrainingStat.SPEED, base, iv, natureNum)

    // ---- Stat formulas ---------------------------------------------------------------------

    /** Published worked example (Bulbapedia, "Stat"): Lv. 78 Adamant Garchomp. */
    @Test
    fun publishedGarchompExampleMatchesEveryStat() {
        val mon = playerMon(445, 78, "Adamant", evs = listOf(74, 190, 91, 48, 84, 23), ivs = listOf(24, 12, 30, 16, 23, 5))
        val report = readyReport(mon, SingleSpeciesPack(ModernDataPack, garchomp))
        assertEquals(listOf(289, 278, 193, 135, 171, 171), report.stats.map { it.projection!!.current.value })
        assertEquals(510, report.totalEvsUsed)
        assertEquals(0, report.remainingTotalEvs)
    }

    /** Well-known tier values: base 100 and base 130 Speed. */
    @Test
    fun level50And100SpeedTiersMatchKnownValues() {
        val expected = mapOf( // base, natureNum, ev -> Lv. 50, Lv. 100
            Triple(100, 11, 252) to (167 to 328), Triple(100, 10, 252) to (152 to 299),
            Triple(100, 10, 0) to (120 to 236), Triple(100, 9, 0) to (108 to 212),
            Triple(130, 11, 252) to (200 to 394), Triple(130, 10, 252) to (182 to 359)
        )
        for ((input, stats) in expected) {
            val (base, natureNum, ev) = input
            assertEquals("$input", stats.first, EvTrainingPlanner.nonHp(base, 31, ev, 50, natureNum))
            assertEquals("$input", stats.second, EvTrainingPlanner.nonHp(base, 31, ev, 100, natureNum))
        }
        assertEquals(714, EvTrainingPlanner.hp(255, 31, 252, 100)) // Blissey
        assertEquals(362, EvTrainingPlanner.hp(255, 31, 252, 50))
    }

    @Test
    fun shedinjaAlwaysHasOneHp() {
        // Vanilla Gen III stores Shedinja at internal row 303, H&S at 292.
        for ((pack, species) in listOf(VerifiedStatsPack(Gen3VanillaDataPack) to 303, HeartAndSoul205DataPack to 292)) {
            assertEquals("Shedinja", pack.getSpeciesByRomSpeciesId(species)?.name)
            val hp = readyReport(playerMon(species, 100, evs = listOf(252, 0, 0, 0, 0, 0)), pack)[TrainingStat.HP].projection!!
            assertEquals(1, hp.current.value)
            assertEquals(1, hp.atLevel50.value)
            assertEquals(252, hp.current.wastedEvs)
            assertNull(hp.current.evsToNextPoint)
        }
        assertTrue(readyReport(playerMon(302, 100), VerifiedStatsPack(Gen3VanillaDataPack))[TrainingStat.HP].projection!!.current.value > 1)
    }

    @Test
    fun natureComesFromTheStatEffectiveNature() {
        val timid = playerMon(25, 50, "Timid")
        val minted = timid.copy(hiddenNature = natureId("Modest"), natureModified = true)
        val plain = readyReport(timid, HeartAndSoul205DataPack)
        val mint = readyReport(minted, HeartAndSoul205DataPack)
        assertEquals(11, plain[TrainingStat.SPEED].projection!!.inputs.natureNum)
        assertEquals(9, plain[TrainingStat.ATTACK].projection!!.inputs.natureNum)
        assertEquals(10, plain[TrainingStat.HP].projection!!.inputs.natureNum)
        assertEquals(10, mint[TrainingStat.SPEED].projection!!.inputs.natureNum)
        assertEquals(11, mint[TrainingStat.SP_ATTACK].projection!!.inputs.natureNum)
    }

    // ---- Wasted EVs and next point ---------------------------------------------------------

    @Test
    fun wastedAndNextPointAtLevel100FollowStepsOfFour() {
        val inputs = speedInputs(100)
        assertEquals(EvLevelProjection(100, 236, 0, 4), EvTrainingPlanner.project(inputs, 0, 100))
        assertEquals(EvLevelProjection(100, 237, 1, 3), EvTrainingPlanner.project(inputs, 5, 100))
        assertEquals(EvLevelProjection(100, 299, 0, null), EvTrainingPlanner.project(inputs, 252, 100))
        assertEquals(EvLevelProjection(100, 299, 3, null), EvTrainingPlanner.project(inputs, 255, 100))
    }

    @Test
    fun wastedAndNextPointAtLevel50FollowStepsOfEight() {
        val inputs = speedInputs(100) // 231 before EVs: the first point costs 4, later ones 8.
        assertEquals(EvLevelProjection(50, 120, 0, 4), EvTrainingPlanner.project(inputs, 0, 50))
        assertEquals(EvLevelProjection(50, 121, 6, 2), EvTrainingPlanner.project(inputs, 10, 50))
        assertEquals(EvLevelProjection(50, 122, 0, 8), EvTrainingPlanner.project(inputs, 12, 50))
    }

    @Test
    fun aLoweringNatureCanSwallowAWholeStep() {
        // Lv. 100 raw 240 -> 216 and raw 241 -> 216, so four EVs beyond the first step add nothing.
        val inputs = speedInputs(102, natureNum = 9)
        val at0 = EvTrainingPlanner.project(inputs, 0, 100)
        assertEquals(216, at0.value)
        assertEquals(8, at0.evsToNextPoint)
        assertEquals(4, EvTrainingPlanner.project(inputs, 4, 100).wastedEvs)
    }

    @Test
    fun projectionsAgreeWithBruteForceEverywhere() {
        for (level in listOf(1, 5, 37, 50, 100)) for (nature in 9..11) for (ev in 0..255) {
            val inputs = speedInputs(77, nature, iv = 13)
            val p = EvTrainingPlanner.project(inputs, ev, level)
            assertEquals(p.value, inputs.at(ev - p.wastedEvs, level))
            if (ev > p.wastedEvs) assertTrue(inputs.at(ev - p.wastedEvs - 1, level) < p.value)
            val next = p.evsToNextPoint
            if (next == null) assertEquals(p.value, inputs.at(maxOf(ev, 252), level))
            else {
                assertTrue(inputs.at(ev + next, level) > p.value)
                assertEquals(p.value, inputs.at(ev + next - 1, level))
            }
        }
    }

    // ---- Target spreads --------------------------------------------------------------------

    @Test
    fun presetsAreValidAndMatchTheirNames() {
        assertEquals(listOf(508, 508, 508, 508, 508), EvPreset.entries.map { it.spread.total })
        assertEquals(EvSpread(hp = 4, attack = 252, speed = 252), EvPreset.PHYSICAL_SWEEPER.spread)
        assertEquals(EvSpread(hp = 4, spAttack = 252, speed = 252), EvPreset.SPECIAL_SWEEPER.spread)
        assertEquals(EvSpread(hp = 252, attack = 252, defense = 4), EvPreset.BULKY_PHYSICAL.spread)
        assertEquals(EvSpread(hp = 252, spAttack = 252, spDefense = 4), EvPreset.BULKY_SPECIAL.spread)
        assertEquals(EvSpread(hp = 252, defense = 128, spDefense = 128), EvPreset.MIXED_WALL.spread)
    }

    @Test
    fun spreadDeltaReportsNeededReducedAndGains() {
        val mon = playerMon(445, 100, "Jolly", evs = listOf(30, 100, 0, 0, 0, 252))
        val report = readyReport(mon, SingleSpeciesPack(ModernDataPack, garchomp))
        val plan = EvTrainingPlanner.planSpread(report, EvPreset.PHYSICAL_SWEEPER.spread)

        val attack = plan[TrainingStat.ATTACK]
        assertEquals(152, attack.evsNeeded)
        assertEquals(0, attack.berries)
        assertEquals(38, attack.gain?.atCurrentLevel)
        assertEquals(38, attack.gain?.atLevel100)
        assertEquals(19, attack.gain?.atLevel50)

        val hp = plan[TrainingStat.HP] // 30 -> 20 -> 10 -> 0, then 4 to earn back.
        assertEquals(3, hp.berries)
        assertEquals("the berries remove all 30, not 26", 30, hp.berryReduction)
        assertEquals(0, hp.postBerryEv)
        assertEquals(4, hp.evsNeeded)
        assertEquals(-6, hp.gain?.atLevel100)

        assertEquals(0, plan[TrainingStat.SPEED].evsNeeded)
        assertEquals(156, plan.totalEvsNeeded)
        assertEquals(30, plan.totalBerryReduction)
    }

    @Test
    fun berryCountsFollowEachGenerationsRule() {
        assertEquals(242, BerryRuleset.MINUS_TEN.afterOne(252))
        assertEquals(100, BerryRuleset.GEN_4_DROP_TO_100.afterOne(252))
        assertEquals(95, BerryRuleset.GEN_4_DROP_TO_100.afterOne(105))
        assertEquals(90, BerryRuleset.GEN_4_DROP_TO_100.afterOne(100))
        assertEquals(0, BerryRuleset.MINUS_TEN.afterOne(3))

        fun attackPlan(berries: BerryRuleset, target: Int, current: Int = 252): StatSpreadDelta {
            val report = readyReport(playerMon(445, 100, evs = listOf(0, current, 0, 0, 0, 0)), SingleSpeciesPack(ModernDataPack, garchomp))
            return EvTrainingPlanner.planSpread(
                report.copy(rules = report.rules.copy(berries = berries)), EvSpread(attack = target)
            )[TrainingStat.ATTACK]
        }
        assertEquals(26, attackPlan(BerryRuleset.MINUS_TEN, 0).berries)
        assertEquals(11, attackPlan(BerryRuleset.GEN_4_DROP_TO_100, 0).berries)
        val modern = attackPlan(BerryRuleset.MINUS_TEN, 128) // 13 berries land on 122.
        assertEquals(13 to 6, modern.berries to modern.evsNeeded)
        val gen4 = attackPlan(BerryRuleset.GEN_4_DROP_TO_100, 128) // One berry lands on 100.
        assertEquals(1 to 28, gen4.berries to gen4.evsNeeded)
        assertEquals(152 to 100, gen4.berryReduction to gen4.postBerryEv)
        val twoSteps = attackPlan(BerryRuleset.GEN_4_DROP_TO_100, 96, current = 150) // 150 -> 100 -> 90.
        assertEquals(2 to 6, twoSteps.berries to twoSteps.evsNeeded)
        assertEquals(60 to 90, twoSteps.berryReduction to twoSteps.postBerryEv)
        val none = attackPlan(BerryRuleset.MINUS_TEN, 252)
        assertEquals(listOf(0, 0, 252, 0), listOf(none.berries, none.berryReduction, none.postBerryEv, none.evsNeeded))
    }

    // ---- Yields ----------------------------------------------------------------------------

    @Test
    fun yieldPerBattleAppliesPowerItemBeforePokerus() {
        assertEquals(1, EvTrainingPlanner.evsPerBattle(1))
        assertEquals(4, EvTrainingPlanner.evsPerBattle(1, TrainingItem.MACHO_BRACE, pokerus = true))
        assertEquals(6, EvTrainingPlanner.evsPerBattle(2, TrainingItem.POWER_ITEM_GEN_4_TO_6))
        assertEquals(12, EvTrainingPlanner.evsPerBattle(2, TrainingItem.POWER_ITEM_GEN_4_TO_6, pokerus = true))
        assertEquals(10, EvTrainingPlanner.evsPerBattle(1, TrainingItem.POWER_ITEM_GEN_4_TO_6, pokerus = true))
        assertEquals(22, EvTrainingPlanner.evsPerBattle(3, TrainingItem.POWER_ITEM_GEN_7_PLUS, pokerus = true))
    }

    @Test
    fun battleCountsRoundUp() {
        assertEquals(252, EvTrainingPlanner.battlesNeeded(252, 1))
        assertEquals(126, EvTrainingPlanner.battlesNeeded(252, 2))
        assertEquals(84, EvTrainingPlanner.battlesNeeded(252, 3))
        assertEquals(63, EvTrainingPlanner.battlesNeeded(252, 1, TrainingItem.MACHO_BRACE, pokerus = true))
        assertEquals(26, EvTrainingPlanner.battlesNeeded(252, 1, TrainingItem.POWER_ITEM_GEN_4_TO_6, pokerus = true))
        assertEquals(14, EvTrainingPlanner.battlesNeeded(252, 1, TrainingItem.POWER_ITEM_GEN_7_PLUS, pokerus = true))
        assertEquals(12, EvTrainingPlanner.battlesNeeded(252, 3, TrainingItem.POWER_ITEM_GEN_7_PLUS, pokerus = true))
        assertEquals(0, EvTrainingPlanner.battlesNeeded(0, 1))
    }

    @Test
    fun rulesFollowThePack() {
        assertEquals(
            TrainingRules(EvCapRuleset.GEN_3_TO_5, BerryRuleset.MINUS_TEN, TrainingItem.MACHO_BRACE),
            TrainingRules.forPack(Gen3VanillaDataPack)
        )
        assertEquals(
            TrainingRules(EvCapRuleset.GEN_6_PLUS, BerryRuleset.MINUS_TEN, TrainingItem.POWER_ITEM_GEN_7_PLUS),
            TrainingRules.forPack(HeartAndSoul205DataPack)
        )
        assertEquals(255, EvCapRuleset.GEN_3_TO_5.perStatMax)
        assertEquals(252, EvCapRuleset.GEN_6_PLUS.perStatMax)
    }

    // ---- Fail closed -----------------------------------------------------------------------

    @Test
    fun outOfRangeInputsAreRejected() {
        val bad = listOf<() -> Any>(
            { EvTrainingPlanner.nonHp(0, 31, 0, 50, 10) }, { EvTrainingPlanner.nonHp(256, 31, 0, 50, 10) },
            { EvTrainingPlanner.nonHp(100, -1, 0, 50, 10) }, { EvTrainingPlanner.nonHp(100, 32, 0, 50, 10) },
            { EvTrainingPlanner.nonHp(100, 31, -1, 50, 10) }, { EvTrainingPlanner.nonHp(100, 31, 256, 50, 10) },
            { EvTrainingPlanner.nonHp(100, 31, 0, 0, 10) }, { EvTrainingPlanner.nonHp(100, 31, 0, 101, 10) },
            { EvTrainingPlanner.nonHp(100, 31, 0, 50, 8) }, { EvTrainingPlanner.hp(1, 31, 0, 101, isShedinja = true) },
            { EvSpread(attack = 253) }, { EvSpread(speed = -4) }, { EvSpread(hp = 252, attack = 252, speed = 8) },
            { EvTrainingPlanner.evsPerBattle(0) }, { EvTrainingPlanner.evsPerBattle(4) },
            { EvTrainingPlanner.battlesNeeded(-1, 1) }, { EvTrainingPlanner.battlesNeeded(511, 1) }
        )
        bad.forEachIndexed { index, call ->
            assertThrows("case $index", IllegalArgumentException::class.java) { call() }
        }
    }

    @Test
    fun unusablePokemonAreUnavailableRatherThanGuessed() {
        val pack = Gen3VanillaDataPack
        val good = playerMon(25)
        val cases = listOf(
            good.copy(isValid = false), good.copy(isEmpty = true), good.copy(isEgg = true), good.copy(ivsEvsKnown = false),
            good.copy(level = 0), good.copy(level = 101), good.copy(speedIv = 32), good.copy(hpEv = 256), good.copy(hpEv = -1),
            good.copy(species = 260) // Empty Gen III row.
        )
        cases.forEach { assertTrue("$it", EvTrainingPlanner.analyze(it, pack) is EvTrainingResult.Unavailable) }
        val noStats = SingleSpeciesPack(pack, speciesOf(25, "Form", 0, 0, 0, 0, 0, 0))
        assertTrue(EvTrainingPlanner.analyze(good, noStats) is EvTrainingResult.Unavailable)
    }

    private fun isReady(mon: ParsedPokemon, pack: GameDataPack) = EvTrainingPlanner.analyze(mon, pack) is EvTrainingResult.Ready

    @Test
    fun evsOverTheGamesLimitsAreRefused() {
        fun speedEv(ev: Int) = playerMon(26, evs = listOf(0, 0, 0, 0, 0, ev))
        assertTrue(isReady(speedEv(252), HeartAndSoul205DataPack))
        assertFalse(isReady(speedEv(253), HeartAndSoul205DataPack))
        assertTrue(isReady(speedEv(253), Gen3VanillaDataPack))
        assertTrue(isReady(speedEv(255), Gen3VanillaDataPack))
        assertFalse(isReady(speedEv(256), Gen3VanillaDataPack))
        for (pack in listOf(Gen3VanillaDataPack, HeartAndSoul205DataPack)) {
            val full = playerMon(26, evs = listOf(252, 252, 6, 0, 0, 0))
            assertEquals(0, readyReport(full, pack).remainingTotalEvs)
            assertFalse(isReady(full.copy(speedEv = 1), pack))
        }
    }

    @Test
    fun invalidStatNaturesAreRefusedRatherThanWrapped() {
        for (pack in listOf(Gen3VanillaDataPack, HeartAndSoul205DataPack)) {
            for (nature in listOf(0, 24)) assertTrue(isReady(playerMon(26).copy(hiddenNature = nature), pack))
            for (nature in listOf(-1, 25)) assertFalse("$nature", isReady(playerMon(26).copy(hiddenNature = nature), pack))
        }
    }

    /** The bundled Gen III pack lists later-generation base stats: Raichu 110 Speed instead of 100. */
    @Test
    fun unverifiedBaseStatsAreNeverProjected() {
        val raichu = playerMon(26, 50, evs = listOf(5, 0, 0, 100, 0, 0))
        val report = readyReport(raichu, Gen3VanillaDataPack)
        assertFalse(report.hasProjections)
        assertTrue(report.stats.all { it.projection == null })
        assertNull(report.matchesLiveStats)
        // What does not need base stats still works.
        assertEquals(105 to 405, report.totalEvsUsed to report.remainingTotalEvs)
        assertEquals(1, report[TrainingStat.HP].uncountedEvs)
        val hp = EvTrainingPlanner.planSpread(report, EvSpread(hp = 4))[TrainingStat.HP]
        assertEquals(listOf(1, 5, 4), listOf(hp.berries, hp.berryReduction, hp.evsNeeded))
        assertNull(hp.gain)

        assertTrue(readyReport(raichu, HeartAndSoul205DataPack).hasProjections)
    }

    @Test
    fun liveStatMismatchIsReported() {
        val pack = VerifiedStatsPack(Gen3VanillaDataPack)
        val mon = playerMon(25, 50)
        val stats = readyReport(mon, pack).stats.associate { it.stat to it.projection!!.current.value }
        val live = mon.copy(
            maxHp = stats.getValue(TrainingStat.HP), attack = stats.getValue(TrainingStat.ATTACK),
            defense = stats.getValue(TrainingStat.DEFENSE), spAttack = stats.getValue(TrainingStat.SP_ATTACK),
            spDefense = stats.getValue(TrainingStat.SP_DEFENSE), speed = stats.getValue(TrainingStat.SPEED)
        )
        assertEquals(true, readyReport(live, pack).matchesLiveStats)
        assertEquals(false, readyReport(live.copy(speedEv = 252), pack).matchesLiveStats)
    }
}
