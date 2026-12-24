package com.dualdex.training

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ModernDataPack
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedTierComparatorTest {
    private fun effective(speed: Int, context: SpeedContext, rules: SpeedRuleset = SpeedRuleset.GEN_7_PLUS) =
        SpeedTierComparator.effectiveSpeed(speed, context, rules)

    @Test
    fun paralysisQuartersBeforeGen7AndHalvesAfter() {
        val paralyzed = SpeedContext(paralyzed = true)
        assertEquals(50, effective(203, paralyzed, SpeedRuleset.GEN_3))
        assertEquals(50, effective(203, paralyzed, SpeedRuleset.GEN_4_TO_6))
        assertEquals(101, effective(203, paralyzed, SpeedRuleset.GEN_7_PLUS))
    }

    @Test
    fun rulesFollowThePackAndHnsKeepsGen3Paralysis() {
        assertEquals(SpeedRuleset.GEN_3, SpeedRuleset.forPack(Gen3VanillaDataPack))
        assertEquals(SpeedRuleset.GEN_7_PLUS, SpeedRuleset.forPack(ModernDataPack))
        assertEquals(8, HeartAndSoul205DataPack.generation)
        assertEquals(4, SpeedRuleset.forPack(HeartAndSoul205DataPack).paralysisDivisor)
    }

    @Test
    fun quickFeetIgnoresTheParalysisDrop() {
        val quickFeet = SpeedContext(ability = SpeedAbility.QUICK_FEET)
        for (rules in SpeedRuleset.entries) {
            assertEquals(100, effective(100, quickFeet, rules))
            assertEquals(150, effective(100, quickFeet.copy(paralyzed = true), rules))
            assertEquals(150, effective(100, quickFeet.copy(otherStatus = true), rules))
        }
    }

    @Test
    fun everyStageUsesTheMainlineRatio() {
        val expected = listOf(25, 28, 33, 40, 50, 66, 100, 150, 200, 250, 300, 350, 400)
        assertEquals(expected, (-6..6).map { effective(100, SpeedContext(stage = it)) })
        assertThrows(IllegalArgumentException::class.java) { SpeedContext(stage = 7) }
        assertThrows(IllegalArgumentException::class.java) { SpeedContext(stage = -7) }
    }

    @Test
    fun itemsApplyTheirMultipliers() {
        assertEquals(151, effective(101, SpeedContext(item = SpeedItem.CHOICE_SCARF)))
        assertEquals(50, effective(101, SpeedContext(item = SpeedItem.HALVING)))
        assertEquals(101, effective(101, SpeedContext(item = SpeedItem.QUICK_POWDER)))
        assertEquals(202, effective(101, SpeedContext(item = SpeedItem.QUICK_POWDER, isDitto = true)))
        assertEquals(SpeedItem.CHOICE_SCARF, SpeedItem.fromName("Choice Scarf"))
        for (name in listOf("Iron Ball", "Macho Brace", "Power Weight", "Power Bracer", "Power Belt", "Power Lens", "Power Band", "Power Anklet")) {
            assertEquals(name, SpeedItem.HALVING, SpeedItem.fromName(name))
        }
        assertEquals(SpeedItem.NONE, SpeedItem.fromName("Silk Scarf"))
        assertEquals(SpeedItem.NONE, SpeedItem.fromName(null))
    }

    @Test
    fun abilitiesOnlyActWhenTriggered() {
        val doublers = listOf(
            SpeedAbility.SWIFT_SWIM, SpeedAbility.CHLOROPHYLL, SpeedAbility.SAND_RUSH,
            SpeedAbility.SLUSH_RUSH, SpeedAbility.SURGE_SURFER, SpeedAbility.UNBURDEN
        )
        for (ability in doublers) {
            assertEquals(101, effective(101, SpeedContext(ability = ability)))
            assertEquals(202, effective(101, SpeedContext(ability = ability, abilityActive = true)))
            assertEquals(ability, SpeedAbility.fromName(ability.displayName))
        }
        assertEquals(50, effective(101, SpeedContext(ability = SpeedAbility.SLOW_START, abilityActive = true)))
        assertEquals(SpeedAbility.NONE, SpeedAbility.fromName("Static"))
    }

    @Test
    fun activeUnburdenIgnoresTheLostItem() {
        for (item in SpeedItem.entries) {
            val holder = SpeedContext(item = item, ability = SpeedAbility.UNBURDEN, isDitto = true)
            assertEquals("$item", 200, effective(100, holder.copy(abilityActive = true)))
            assertEquals("$item", effective(100, holder.copy(ability = SpeedAbility.NONE)), effective(100, holder))
        }
    }

    @Test
    fun outspeedingNeedsVerifiedBaseStats() {
        fun against(pack: GameDataPack) =
            SpeedTierComparator.evsToOutspeedBase(readyReport(playerMon(26, 50), pack), 100, false, 50, SpeedRuleset.forPack(pack))
        assertEquals(OutspeedResult.UnverifiedBaseStats, against(Gen3VanillaDataPack))
        assertEquals(HeartAndSoul205DataPack.getSpecies(26)?.baseSpe, 110)
        assertEquals(OutspeedResult.AlreadyFaster(130), against(HeartAndSoul205DataPack))
    }

    @Test
    fun modifiersStackWithAFloorAfterEachStep() {
        val all = SpeedContext(
            stage = -1, item = SpeedItem.CHOICE_SCARF, ability = SpeedAbility.SWIFT_SWIM,
            abilityActive = true, tailwind = true, paralyzed = true
        )
        // 101 -> 67 (-1) -> 134 (rain) -> 201 (Scarf) -> 402 (Tailwind) -> 201 or 100 (paralysis)
        assertEquals(201, effective(101, all, SpeedRuleset.GEN_7_PLUS))
        assertEquals(100, effective(101, all, SpeedRuleset.GEN_4_TO_6))
        assertEquals(600, effective(100, all.copy(stage = 0, paralyzed = false)))
    }

    @Test
    fun gen3DoublesWeatherSpeedBeforeTheStageRatio() {
        val rainAtMinusOne = SpeedContext(stage = -1, ability = SpeedAbility.SWIFT_SWIM, abilityActive = true)
        assertEquals(133, effective(100, rainAtMinusOne, SpeedRuleset.GEN_3)) // 200 * 2 / 3
        assertEquals(132, effective(100, rainAtMinusOne, SpeedRuleset.GEN_4_TO_6)) // 66 * 2
    }

    @Test
    fun benchmarksMatchKnownLevel50Tiers() {
        val tiers = SpeedTierComparator.benchmarks(Gen3VanillaDataPack, 50)
        assertEquals(11, tiers.size)
        assertEquals(tiers.map { it.speed }.sorted(), tiers.map { it.speed })
        fun speed(base: Int, max: Boolean) = tiers.single { it.baseSpeed == base && it.maxInvestment == max }.speed
        assertEquals(listOf(90, 100, 110, 120, 130, 140, 150), SpeedTierComparator.UNINVESTED_TIERS.map { speed(it, false) })
        assertEquals(listOf(145, 167, 178, 200), SpeedTierComparator.MAX_SPEED_TIERS.map { speed(it, true) })
    }

    @Test
    fun examplesComeFromTheActivePackOnly() {
        for (pack in listOf(Gen3VanillaDataPack, HeartAndSoul205DataPack)) {
            for (tier in SpeedTierComparator.benchmarks(pack, 50)) for (name in tier.examples) {
                val dex = (1..(if (pack === Gen3VanillaDataPack) 386 else 1025)).first { pack.getSpeciesByNationalDex(it)?.name == name }
                assertEquals(tier.baseSpeed, pack.getSpeciesByNationalDex(dex)?.baseSpe)
            }
        }
        assertTrue(SpeedTierComparator.benchmarks(HeartAndSoul205DataPack, 50).any { it.examples.isNotEmpty() })
        assertTrue("unverified base Speeds are not examples", SpeedTierComparator.benchmarks(Gen3VanillaDataPack, 50).all { it.examples.isEmpty() })
    }

    @Test
    fun evsToOutspeedFindsTheExactBoundary() {
        val base100 = StatInputs(TrainingStat.SPEED, 100, 31, 10)
        fun against(target: Int, currentEv: Int = 0, remaining: Int = 510, inputs: StatInputs = base100) =
            SpeedTierComparator.evsToOutspeed(inputs, currentEv, remaining, 50, target, SpeedRuleset.GEN_7_PLUS)

        assertEquals(OutspeedResult.AlreadyFaster(120), against(119))
        assertEquals("a tie is not faster", OutspeedResult.Achievable(4, 121, true), against(120))
        assertEquals(OutspeedResult.Achievable(12, 122, true), against(121))
        assertEquals(OutspeedResult.Achievable(2, 122, true), against(121, currentEv = 10))
        assertEquals(OutspeedResult.Achievable(252, 152, true), against(151))
        assertEquals(OutspeedResult.UnreachableAtCurrentNatureIv(152), against(152))
        assertEquals(OutspeedResult.UnreachableAtCurrentNatureIv(152), against(152, currentEv = 255))
        assertEquals(OutspeedResult.Achievable(12, 122, false), against(121, remaining = 11))
        assertEquals("a helpful nature reaches further", OutspeedResult.Achievable(172, 156, true),
            against(155, inputs = base100.copy(natureNum = 11)))
    }

    @Test
    fun ownModifiersCountTowardsOutspeeding() {
        val base70 = StatInputs(TrainingStat.SPEED, 70, 31, 10)
        val scarf = SpeedContext(item = SpeedItem.CHOICE_SCARF)
        val target = SpeedTierComparator.benchmarkSpeed(130, false, 50) // 150
        fun result(context: SpeedContext) =
            SpeedTierComparator.evsToOutspeed(base70, 0, 510, 50, target, SpeedRuleset.GEN_7_PLUS, context)
        assertEquals(OutspeedResult.UnreachableAtCurrentNatureIv(122), result(SpeedContext()))
        assertEquals(OutspeedResult.Achievable(84, 151, true), result(scarf)) // Needs 101 before the Scarf.
        assertEquals(OutspeedResult.AlreadyFaster(180), result(SpeedContext(tailwind = true)))
    }

    @Test
    fun partyPokemonCompareAgainstATargetBaseSpeed() {
        // Vanilla Jolteon: base 130.
        val report = readyReport(playerMon(135, 50, "Timid", evs = listOf(252, 0, 0, 252, 0, 0)), VerifiedStatsPack(Gen3VanillaDataPack))
        fun against(base: Int, max: Boolean, level: Int) =
            SpeedTierComparator.evsToOutspeedBase(report, base, max, level, SpeedRuleset.GEN_3)
        assertEquals(OutspeedResult.AlreadyFaster(165), against(130, false, 50))
        // Matching max Speed only ties.
        assertEquals(OutspeedResult.UnreachableAtCurrentNatureIv(200), against(130, true, 50))
        // Only 6 EVs remain, so 178 needs EVs moved from another stat.
        val fast = against(110, true, 50) as OutspeedResult.Achievable
        assertEquals(false, fast.fitsBudget)
        assertTrue(fast.speed > 178)
    }
}
