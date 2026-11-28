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

    companion object {
        const val NATIVE_WIRE_BYTES = 36

        fun fromNativeBytes(bytes: ByteArray?): TrainerCardSnapshot? {
            if (bytes == null || bytes.size != NATIVE_WIRE_BYTES) return null
            var nameLen = 0
            while (nameLen < 16 && bytes[nameLen].toInt() != 0) nameLen++
            if (nameLen == 0) return null
            val name = String(bytes, 0, nameLen, Charsets.UTF_8).trim()
            if (name.isEmpty()) return null

            val gender = bytes[16].toInt() and 0xFF
            if (gender > 1) return null
            val badgeCount = bytes[17].toInt() and 0xFF
            val tid = readU16Le(bytes, 18)
            val sid = readU16Le(bytes, 20)
            val money = readU32Le(bytes, 22)
            val hours = readU16Le(bytes, 26)
            val minutes = bytes[28].toInt() and 0xFF
            val seconds = bytes[29].toInt() and 0xFF
            val badgeBits = readU16Le(bytes, 30)
            if (minutes >= 60 || seconds >= 60 || money > 999_999L || badgeCount > 8) return null

            return TrainerCardSnapshot(
                playerName = name,
                isFemale = gender == 1,
                trainerId = tid,
                secretId = sid,
                money = money,
                playHours = hours,
                playMinutes = minutes,
                playSeconds = seconds,
                badgeBits = badgeBits,
                badgeCount = badgeCount
            )
        }

        private fun readU16Le(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

        private fun readU32Le(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xFFL) or
                ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
                ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
                ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
    }
}

data class BagItemSlot(val itemId: Int, val quantity: Int)

data class BagSnapshot(val pockets: Map<BagPocketType, List<BagItemSlot>>) {
    val totalItems: Int get() = pockets.values.sumOf { slots -> slots.sumOf { it.quantity } }
    val isEmpty: Boolean get() = pockets.values.all { it.isEmpty() }

    fun itemsIn(pocket: BagPocketType): List<BagItemSlot> = pockets[pocket].orEmpty()

    companion object {
        private const val MAX_SLOTS_PER_POCKET = 64

        fun fromNativeBytes(bytes: ByteArray?): BagSnapshot? {
            val pocketTypes = BagPocketType.values()
            if (bytes == null || bytes.size < pocketTypes.size) return null
            val counts = IntArray(pocketTypes.size) { bytes[it].toInt() and 0xFF }
            var totalSlots = 0
            for (c in counts) {
                if (c > MAX_SLOTS_PER_POCKET) return null
                totalSlots += c
            }
            if (bytes.size != pocketTypes.size + totalSlots * 4) return null

            val pockets = LinkedHashMap<BagPocketType, List<BagItemSlot>>(pocketTypes.size)
            var pos = pocketTypes.size
            for (i in pocketTypes.indices) {
                val count = counts[i]
                val slots = ArrayList<BagItemSlot>(count)
                for (s in 0 until count) {
                    val itemId = (bytes[pos].toInt() and 0xFF) or ((bytes[pos + 1].toInt() and 0xFF) shl 8)
                    val qty = (bytes[pos + 2].toInt() and 0xFF) or ((bytes[pos + 3].toInt() and 0xFF) shl 8)
                    if (itemId <= 0 || qty <= 0) return null
                    slots.add(BagItemSlot(itemId, qty))
                    pos += 4
                }
                pockets[pocketTypes[i]] = slots
            }
            return BagSnapshot(pockets)
        }
    }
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
