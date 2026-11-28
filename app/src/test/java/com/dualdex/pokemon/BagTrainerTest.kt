package com.dualdex.pokemon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun nativeWireDecodersRoundTripValidPayloadsAndRejectMalformedInput() {
        val cardBytes = ByteArray(TrainerCardSnapshot.NATIVE_WIRE_BYTES)
        "RED".toByteArray(Charsets.UTF_8).copyInto(cardBytes, 0)
        cardBytes[16] = 0 // Male
        cardBytes[17] = 3 // 3 badges
        cardBytes[18] = 0x39; cardBytes[19] = 0x30 // TID 12345
        cardBytes[20] = 0x56; cardBytes[21] = 0x12 // SID 4694
        cardBytes[22] = 0x40; cardBytes[23] = 0x42; cardBytes[24] = 0x0F; cardBytes[25] = 0x00 // 1,000,000 -> out of range!
        assertNull(TrainerCardSnapshot.fromNativeBytes(cardBytes))

        // Fix money to 999,999 (0x0F423F)
        cardBytes[22] = 0x3F; cardBytes[23] = 0x42; cardBytes[24] = 0x0F; cardBytes[25] = 0x00
        cardBytes[26] = 12; cardBytes[27] = 0 // 12 hours
        cardBytes[28] = 34 // minutes
        cardBytes[29] = 56 // seconds
        cardBytes[30] = 0b0000_0111; cardBytes[31] = 0 // 3 badges
        val decodedCard = TrainerCardSnapshot.fromNativeBytes(cardBytes)
        assertNotNull(decodedCard)
        assertEquals("RED", decodedCard!!.playerName)
        assertFalse(decodedCard.isFemale)
        assertEquals(12345, decodedCard.trainerId)
        assertEquals(999_999L, decodedCard.money)
        assertEquals(3, decodedCard.badgeCount)
        assertTrue(decodedCard.hasBadge(0) && decodedCard.hasBadge(1) && decodedCard.hasBadge(2))
        assertNull(TrainerCardSnapshot.fromNativeBytes(ByteArray(10)))

        val bagBytes = byteArrayOf(
            1, 0, 1, 0, 0, // 1 item in ITEMS, 1 item in POKE_BALLS
            13, 0, 5, 0,   // Potion x5
            4, 0, 10, 0    // Poke Ball x10
        )
        val decodedBag = BagSnapshot.fromNativeBytes(bagBytes)
        assertNotNull(decodedBag)
        assertEquals(listOf(BagItemSlot(13, 5)), decodedBag!!.itemsIn(BagPocketType.ITEMS))
        assertEquals(listOf(BagItemSlot(4, 10)), decodedBag.itemsIn(BagPocketType.POKE_BALLS))
        assertEquals(15, decodedBag.totalItems)
        assertNull(BagSnapshot.fromNativeBytes(byteArrayOf(1, 0, 0, 0, 0))) // truncated
    }
}
