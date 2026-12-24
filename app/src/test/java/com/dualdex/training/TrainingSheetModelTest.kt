package com.dualdex.training

import com.dualdex.companion.ui.trainingItemName
import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.rowe.RoweDataPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingSheetModelTest {
    private fun TrainingSheetModel.text(title: String) = sections.first { it.title == title }.lines.joinToString("\n") { it.text }

    @Test
    fun sheetSummarisesBudgetEvolutionAndSpeed() {
        val mon = playerMon(393, 30, evs = listOf(5, 0, 0, 100, 0, 0), heldItem = 195, speed = 80)
        val model = TrainingSheetModel(mon, VerifiedStatsPack(Gen3VanillaDataPack), EMERALD, gen3Item)
        assertEquals(listOf("EV BUDGET", "EVOLUTION", "SPEED"), model.sections.map { it.title })
        assertTrue(model.text("EV BUDGET").startsWith("105 / 510 used · 405 remaining"))
        assertTrue(model.text("EVOLUTION").startsWith("Holding an Everstone"))
        assertEquals(SheetTone.WARNING, model.sections[1].lines.first().tone)
        val speed = model.text("SPEED")
        assertTrue(speed, speed.contains("+1 stage: 120 · Choice Scarf: 120 · Tailwind: 160 · Paralyzed: 20"))
        assertTrue(speed, speed.contains("Next tier at Lv. 30") && speed.contains("Next tier at Lv. 50"))
    }

    @Test
    fun liveSpeedIncludesTheHeldItemAndParalysis() {
        val brace = playerMon(25, 50, heldItem = 181, speed = 100)
        assertEquals("Macho Brace", gen3Item(181))
        assertTrue(TrainingSheetModel(brace, Gen3VanillaDataPack, EMERALD, gen3Item).text("SPEED").startsWith("Speed now: 50 (stat 100)"))
        val paralyzed = brace.copy(heldItem = 0, statusCondition = 1L shl 6)
        assertTrue(TrainingSheetModel(paralyzed, HeartAndSoul205DataPack, HNS, expansionItem).text("SPEED").startsWith("Speed now: 25 (stat 100)"))
    }

    @Test
    fun spreadLinesExplainBerriesAndBattles() {
        val mon = playerMon(445, 50, evs = listOf(30, 252, 0, 0, 0, 0))
        val lines = TrainingSheetModel(mon, HeartAndSoul205DataPack, HNS, expansionItem).spreadLines(EvPreset.PHYSICAL_SWEEPER).map { it.text }
        assertEquals("4 HP / 252 Atk / 252 Spe", lines.first())
        assertTrue(lines[1], lines[1].startsWith("HP: -30 EVs (30 → 0) with 3× Pomeg Berry, then +4 EVs"))
        assertTrue(lines[2], lines[2].contains("252/126/84 battles at +1/+2/+3 yield (14/13/12 with Power Anklet and Pokérus)"))
        assertEquals(3, lines.size)
    }

    @Test
    fun gen4BerriesShowTheDropTo100() {
        val gen4 = VerifiedStatsPack(HeartAndSoul205DataPack, generation = 4)
        val mon = playerMon(445, 50, evs = listOf(252, 0, 150, 0, 0, 0))
        val lines = TrainingSheetModel(mon, gen4, 0, expansionItem).spreadLines(EvPreset.MIXED_WALL).map { it.text }
        assertTrue(lines[1], lines[1].startsWith("Def: -50 EVs (150 → 100) with 1× Qualot Berry, then +28 EVs"))
    }

    /** Retail Raichu has 100 base Speed, the bundled Gen III pack 110: 120 here, not a projected 130. */
    @Test
    fun unverifiedBaseStatsShowNoProjectionOrEvAdvice() {
        val raichu = playerMon(26, 50, evs = listOf(30, 0, 0, 0, 0, 0), speed = 120)
        val model = TrainingSheetModel(raichu, Gen3VanillaDataPack, EMERALD, gen3Item)
        val budget = model.text("EV BUDGET")
        assertTrue(budget, budget.contains("HP: 30 / 255 EVs · 2 wasted") && budget.contains("Projected stats are unavailable"))
        assertFalse(budget, budget.contains("next point"))

        val speed = model.text("SPEED")
        assertTrue(speed, speed.startsWith("Speed now: 120") && speed.contains("EVs to outspeed are unavailable"))
        assertTrue(speed, speed.contains("Base 90 uninvested · 110: currently faster"))
        assertTrue(speed, speed.contains("Base 100 uninvested · 120: currently tied"))
        assertTrue(speed, speed.contains("Base 110 uninvested · 130: currently slower"))
        for (claim in listOf("Speed EVs", "Next tier", "already faster", "e.g.")) assertFalse(claim, speed.contains(claim))

        val spread = model.spreadLines(EvPreset.PHYSICAL_SWEEPER).joinToString("\n") { it.text }
        assertTrue(spread, spread.contains("HP: -30 EVs (30 → 0)") && spread.contains("Stat changes are unavailable"))
        assertFalse(spread, spread.contains("at Lv. 50"))

        val hns = TrainingSheetModel(raichu, HeartAndSoul205DataPack, HNS, expansionItem)
        assertTrue(hns.text("EV BUDGET").contains("for next point"))
        assertTrue(hns.text("SPEED").contains("Next tier at Lv. 50") && hns.text("SPEED").contains("Speed EVs"))
    }

    @Test
    fun invalidRecordsCannotBePlanned() {
        val mon = playerMon(26, 50, speed = 120)
        val invalid = listOf(mon.copy(speedEv = 253), mon.copy(hpEv = 252, attackEv = 252, defenseEv = 7), mon.copy(hiddenNature = 25))
        for (bad in invalid) {
            val model = TrainingSheetModel(bad, HeartAndSoul205DataPack, HNS, expansionItem)
            assertFalse(model.canPlanSpread)
            assertTrue(model.spreadLines(EvPreset.MIXED_WALL).isEmpty())
            assertFalse(model.text("SPEED").contains("Next tier"))
        }
    }

    @Test
    fun evolutionsImpossibleInThisGameAreNotShownAsReady() {
        val eevee = playerMon(133, 20, friendship = 255)
        fun lines(gameId: Int) = TrainingSheetModel(eevee, Gen3VanillaDataPack, gameId, gen3Item).sections[1].lines
        for (gameId in listOf(FIRERED, LEAFGREEN)) for (target in listOf("Espeon", "Umbreon")) {
            val line = lines(gameId).single { it.text.contains(target) }
            assertTrue(line.text, line.text.startsWith("Unavailable: $target"))
            assertEquals(SheetTone.MUTED, line.tone)
        }
        assertTrue(lines(EMERALD).single { it.text.contains("Espeon") }.text.startsWith("Ready: "))
    }

    /** Pinned H&S sets Unburden only after the held item is gone. */
    @Test
    fun unburdenPreviewDropsTheHeldItem() {
        val unburden = object : GameDataPack by HeartAndSoul205DataPack {
            override fun getDeclaredAbilityForSlot(id: Int, slot: Int) = DeclaredAbility.Declared(84, "Unburden")
        }
        for ((name, now) in listOf("Choice Scarf" to 150, "Iron Ball" to 50)) {
            val mon = playerMon(26, 50, heldItem = 1, speed = 100)
            val speed = TrainingSheetModel(mon, unburden, HNS) { name }.text("SPEED")
            assertTrue(speed, speed.startsWith("Speed now: $now (stat 100)"))
            assertTrue(speed, speed.contains("Unburden active (item lost): 200"))
        }
    }

    @Test
    fun unreadableEvsStillShowLiveSpeed() {
        val mon = playerMon(1, 50, speed = 100).copy(ivsEvsKnown = false, heldItemKnown = false)
        val model = TrainingSheetModel(mon, RoweDataPack, 10, expansionItem)
        assertFalse(model.canPlanSpread)
        assertTrue(model.spreadLines(EvPreset.MIXED_WALL).isEmpty())
        assertTrue(model.text("EV BUDGET").contains("cannot be read"))
        assertTrue(model.text("SPEED").startsWith("Speed now: 100"))
    }

    /** Game IDs 3-5 (LeafGreen, Ruby, Sapphire) fall through to expansion items elsewhere. */
    @Test
    fun everyGen3GameResolvesTheRetailEverstone() {
        for (gameId in 1..5) assertEquals("Everstone", trainingItemName(195, gameId, Gen3VanillaDataPack))
        assertEquals("Everstone", trainingItemName(245, 8, HeartAndSoul205DataPack))
    }
}
