package com.dualdex.pokemon

import java.util.Locale

enum class BagPocketType(val label: String) {
    ITEMS("Items"),
    KEY_ITEMS("Key Items"),
    POKE_BALLS("Balls"),
    TMS_HMS("TMs/HMs"),
    BERRIES("Berries")
}

data class TrainerCardSnapshot(
    val playerName: String,
    val isFemale: Boolean,
    val trainerId: Int,
    val secretId: Int,
    val money: Long,
    val playHours: Int,
    val playMinutes: Int,
    val playSeconds: Int,
    val badgeBits: Int,
    val badgeCount: Int
) {
    val formattedTrainerId: String get() = String.format(Locale.ROOT, "%05d", trainerId)
    val formattedMoney: String get() = String.format(Locale.ROOT, "¥%,d", money)
    val formattedPlayTime: String get() = String.format(Locale.ROOT, "%02d:%02d", playHours, playMinutes)

    fun hasBadge(index: Int): Boolean = index in 0 until 8 && (badgeBits and (1 shl index)) != 0
}

data class BagItemSlot(val itemId: Int, val quantity: Int)

data class BagSnapshot(val pockets: Map<BagPocketType, List<BagItemSlot>>) {
    val totalItems: Int get() = pockets.values.sumOf { slots -> slots.sumOf { it.quantity } }
    val isEmpty: Boolean get() = pockets.values.all { it.isEmpty() }

    fun itemsIn(pocket: BagPocketType): List<BagItemSlot> = pockets[pocket].orEmpty()
}

object BagTrainerLogic {
    private const val GAME_EMERALD = 1
    private const val GAME_FIRERED = 2

    private val fireRedBadges = listOf("Boulder", "Cascade", "Thunder", "Rainbow", "Soul", "Marsh", "Volcano", "Earth")
    private val emeraldBadges = listOf("Stone", "Knuckle", "Dynamo", "Heat", "Balance", "Feather", "Mind", "Rain")

    fun badgeNamesForGame(gameId: Int): List<String> = when (gameId) {
        GAME_FIRERED -> fireRedBadges
        GAME_EMERALD -> emeraldBadges
        else -> emptyList()
    }

    fun resolveItemName(itemId: Int, @Suppress("UNUSED_PARAMETER") gameId: Int, pack: GameDataPack): String {
        (pack as? RuntimeRomDataPack)?.getItemName(itemId)?.let { return it }
        return if (pack.allowGlobalFallback) {
            ItemDatabase.get(itemId, isExpansion = pack.hasPhysicalSpecialSplit).name
        } else {
            "Item #$itemId"
        }
    }

    fun filterPocketItems(
        items: List<BagItemSlot>,
        query: String,
        gameId: Int,
        pack: GameDataPack
    ): List<Pair<BagItemSlot, String>> {
        val needle = query.trim()
        return items.mapNotNull { slot ->
            val name = resolveItemName(slot.itemId, gameId, pack)
            if (name.contains(needle, ignoreCase = true) || "#${slot.itemId}".contains(needle)) {
                slot to name
            } else {
                null
            }
        }
    }
}
