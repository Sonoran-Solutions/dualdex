package com.dualdex.training

import com.dualdex.companion.ui.trainingItemName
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
        val model = TrainingSheetModel(mon, Gen3VanillaDataPack, gen3Item)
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
        assertTrue(TrainingSheetModel(brace, Gen3VanillaDataPack, gen3Item).text("SPEED").startsWith("Speed now: 50 (stat 100)"))
        val paralyzed = brace.copy(heldItem = 0, statusCondition = 1L shl 6)
        assertTrue(TrainingSheetModel(paralyzed, HeartAndSoul205DataPack, expansionItem).text("SPEED").startsWith("Speed now: 25 (stat 100)"))
    }

    @Test
    fun spreadLinesExplainBerriesAndBattles() {
        val mon = playerMon(445, 50, evs = listOf(30, 252, 0, 0, 0, 0))
        val lines = TrainingSheetModel(mon, HeartAndSoul205DataPack, expansionItem).spreadLines(EvPreset.PHYSICAL_SWEEPER).map { it.text }
        assertEquals("4 HP / 252 Atk / 252 Spe", lines.first())
        assertTrue(lines[1], lines[1].startsWith("HP: -26 EVs with 3× Pomeg Berry, then +4 EVs"))
        assertTrue(lines[2], lines[2].contains("252/126/84 battles at +1/+2/+3 yield (14/13/12 with Power Anklet and Pokérus)"))
        assertEquals(3, lines.size)
    }

    @Test
    fun unreadableEvsStillShowLiveSpeed() {
        val mon = playerMon(1, 50, speed = 100).copy(ivsEvsKnown = false, heldItemKnown = false)
        val model = TrainingSheetModel(mon, RoweDataPack, expansionItem)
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
