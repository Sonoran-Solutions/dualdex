package com.dualdex.pokemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BagTrainerTest {
    private val fireRed = 2
    private val emerald = 1

    @Test
    fun trainerCardFormatsValuesAndReadsOnlyTheEightBadgeBits() {
        val trainer = TrainerCardSnapshot(
            playerName = "Eden",
            isFemale = true,
            trainerId = 42,
            secretId = 65535,
            money = 123456,
            playHours = 9,
            playMinutes = 4,
            playSeconds = 59,
            badgeBits = 0x1A5,
            badgeCount = 4
        )
        assertEquals("00042", trainer.formattedTrainerId)
        assertEquals("¥123,456", trainer.formattedMoney)
        assertEquals("09:04", trainer.formattedPlayTime)
        assertEquals("312:04", trainer.copy(playHours = 312).formattedPlayTime)
        assertEquals(listOf(0, 2, 5, 7), (0 until 8).filter(trainer::hasBadge))
        assertFalse(trainer.hasBadge(-1))
        assertFalse(trainer.hasBadge(8))
        assertFalse(trainer.hasBadge(32))
    }

    @Test
    fun bagTotalsQuantitiesAcrossPocketsAndDefaultsMissingPocketsToEmpty() {
        val potions = listOf(BagItemSlot(13, 4), BagItemSlot(14, 1))
        val balls = listOf(BagItemSlot(4, 12))
        val bag = BagSnapshot(mapOf(BagPocketType.ITEMS to potions, BagPocketType.POKE_BALLS to balls))

        assertEquals(17, bag.totalItems)
        assertEquals(potions, bag.itemsIn(BagPocketType.ITEMS))
        assertEquals(balls, bag.itemsIn(BagPocketType.POKE_BALLS))
        assertTrue(bag.itemsIn(BagPocketType.KEY_ITEMS).isEmpty())
        assertFalse(bag.isEmpty)
        assertEquals(0, BagSnapshot(emptyMap()).totalItems)
        assertTrue(BagSnapshot(mapOf(BagPocketType.BERRIES to emptyList())).isEmpty)
    }

    @Test
    fun badgeNamesFollowEachVerifiedGameOrder() {
        assertEquals(
            listOf("Boulder", "Cascade", "Thunder", "Rainbow", "Soul", "Marsh", "Volcano", "Earth"),
            BagTrainerLogic.badgeNamesForGame(fireRed)
        )
        assertEquals(
            listOf("Stone", "Knuckle", "Dynamo", "Heat", "Balance", "Feather", "Mind", "Rain"),
            BagTrainerLogic.badgeNamesForGame(emerald)
        )
        for (unsupported in listOf(0, 3, 8, 9, 10)) {
            assertTrue(BagTrainerLogic.badgeNamesForGame(unsupported).isEmpty())
        }
    }

    @Test
    fun itemNamesPreferHydratedDataAndRespectFallbackPolicy() {
        val vanilla = Gen3VanillaDataPack
        val hydrated = RuntimeRomDataPack(
            romSha256 = "a".repeat(64),
            id = "bag-test",
            generation = 3,
            hasFairyType = false,
            hasPhysicalSpecialSplit = false,
            speciesById = emptyMap(),
            movesById = emptyMap(),
            itemsById = mapOf(13 to RuntimeItemEntry(13, "ROM Potion")),
            typeChart = null,
            fallbackPack = vanilla
        )
        val noFallback = object : GameDataPack by vanilla {
            override val allowGlobalFallback = false
        }
        val expansion = object : GameDataPack by vanilla {
            override val hasPhysicalSpecialSplit = true
        }
        assertEquals("ROM Potion", BagTrainerLogic.resolveItemName(13, fireRed, hydrated))
        assertEquals("Item #14", BagTrainerLogic.resolveItemName(14, fireRed, hydrated))
        assertEquals("Potion", BagTrainerLogic.resolveItemName(13, fireRed, vanilla))
        assertEquals("Master Ball", BagTrainerLogic.resolveItemName(1, emerald, vanilla))
        assertEquals("Poke Ball", BagTrainerLogic.resolveItemName(1, emerald, expansion))
        assertEquals("Item #13", BagTrainerLogic.resolveItemName(13, fireRed, noFallback))
        assertEquals("Item #9999", BagTrainerLogic.resolveItemName(9999, fireRed, vanilla))
    }

    @Test
    fun pocketSearchMatchesNamesAndIdsAndPreservesSlotOrder() {
        val potion = BagItemSlot(13, 2)
        val antidote = BagItemSlot(14, 7)
        val slots = listOf(potion, antidote)
        val pack = Gen3VanillaDataPack

        assertEquals(listOf(potion to "Potion"), BagTrainerLogic.filterPocketItems(slots, "  oTi ", fireRed, pack))
        assertEquals(listOf(antidote to "Antidote"), BagTrainerLogic.filterPocketItems(slots, "#14", fireRed, pack))
        assertEquals(
            listOf(potion to "Potion", antidote to "Antidote"),
            BagTrainerLogic.filterPocketItems(slots, " ", fireRed, pack)
        )
        assertTrue(BagTrainerLogic.filterPocketItems(slots, "berries", fireRed, pack).isEmpty())
    }
}
