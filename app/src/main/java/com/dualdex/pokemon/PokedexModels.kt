package com.dualdex.pokemon

enum class PokedexFilter(val label: String) {
    ALL("All"),
    SEEN("Seen"),
    CAUGHT("Caught"),
    MISSING("Missing")
}

enum class PokedexRegionMode(val label: String) {
    REGIONAL("Regional"),
    NATIONAL("National")
}

/**
 * Verified live Pokédex seen/caught bitfields.
 *
 * National Dex number `n` (`1..maxDexEntries`) maps to bit `n - 1` (`byte = (n - 1) / 8`,
 * `bit = (n - 1) % 8`). Every instance produced by [fromNativeBytes] has passed anti-cheat
 * verification in native C and subset/count verification in Kotlin.
 */
data class PokedexSnapshot(
    val maxDexEntries: Int,
    val nationalUnlocked: Boolean,
    val seenBits: ByteArray,
    val caughtBits: ByteArray,
    val seenCount: Int,
    val caughtCount: Int
) {
    fun isSeen(dexNum: Int): Boolean {
        if (dexNum < 1 || dexNum > maxDexEntries) return false
        val bitIndex = dexNum - 1
        val byteIndex = bitIndex ushr 3
        if (byteIndex >= seenBits.size) return false
        return ((seenBits[byteIndex].toInt() and 0xFF) and (1 shl (bitIndex and 7))) != 0
    }

    fun isCaught(dexNum: Int): Boolean {
        if (dexNum < 1 || dexNum > maxDexEntries) return false
        val bitIndex = dexNum - 1
        val byteIndex = bitIndex ushr 3
        if (byteIndex >= caughtBits.size) return false
        return ((caughtBits[byteIndex].toInt() and 0xFF) and (1 shl (bitIndex and 7))) != 0
    }

    fun seenInRange(range: IntRange): Int = seenInList(range)

    fun caughtInRange(range: IntRange): Int = caughtInList(range)

    fun seenInList(dexNumbers: Iterable<Int>): Int {
        var total = 0
        for (dex in dexNumbers) {
            if (isSeen(dex)) total++
        }
        return total
    }

    fun caughtInList(dexNumbers: Iterable<Int>): Int {
        var total = 0
        for (dex in dexNumbers) {
            if (isCaught(dex)) total++
        }
        return total
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PokedexSnapshot) return false
        return maxDexEntries == other.maxDexEntries &&
            nationalUnlocked == other.nationalUnlocked &&
            seenCount == other.seenCount &&
            caughtCount == other.caughtCount &&
            seenBits.contentEquals(other.seenBits) &&
            caughtBits.contentEquals(other.caughtBits)
    }

    override fun hashCode(): Int {
        var result = maxDexEntries
        result = 31 * result + nationalUnlocked.hashCode()
        result = 31 * result + seenBits.contentHashCode()
        result = 31 * result + caughtBits.contentHashCode()
        result = 31 * result + seenCount
        result = 31 * result + caughtCount
        return result
    }

    companion object {
        const val MAX_BITFIELD_BYTES: Int = 160
        const val MAX_SUPPORTED_ENTRIES: Int = MAX_BITFIELD_BYTES * 8
        const val HEADER_BYTES: Int = 16
        const val NATIVE_WIRE_SIZE: Int = HEADER_BYTES + MAX_BITFIELD_BYTES * 2 // 336
        const val GEN3_NATIONAL_MAX: Int = 386
        const val KANTO_REGIONAL_MAX: Int = 151
        const val JOHTO_REGIONAL_MAX: Int = 251
        const val HOENN_REGIONAL_START: Int = 252
        const val HOENN_REGIONAL_COUNT: Int = 202

        /**
         * Decodes the 336-byte wire buffer returned by `PokemonBridge.nativeReadPokedex`.
         * Fails closed (`null`) if truncated, out-of-range, or internally inconsistent.
         */
        fun fromNativeBytes(bytes: ByteArray?): PokedexSnapshot? {
            if (bytes == null || bytes.size != NATIVE_WIRE_SIZE) return null
            val maxDex = readInt32Le(bytes, 0)
            val natFlag = readInt32Le(bytes, 4)
            val seenCount = readInt32Le(bytes, 8)
            val caughtCount = readInt32Le(bytes, 12)

            if (maxDex !in 1..MAX_SUPPORTED_ENTRIES) return null
            if (natFlag != 0 && natFlag != 1) return null

            val seenBits = bytes.copyOfRange(HEADER_BYTES, HEADER_BYTES + MAX_BITFIELD_BYTES)
            val caughtBits = bytes.copyOfRange(
                HEADER_BYTES + MAX_BITFIELD_BYTES,
                HEADER_BYTES + MAX_BITFIELD_BYTES * 2
            )

            // Defense-in-depth: caught must be a subset of seen and counts must match exact bits.
            for (i in 0 until MAX_BITFIELD_BYTES) {
                val s = seenBits[i].toInt() and 0xFF
                val c = caughtBits[i].toInt() and 0xFF
                if ((c and s.inv()) != 0) return null
            }
            val computedSeen = countBits(seenBits, maxDex)
            val computedCaught = countBits(caughtBits, maxDex)
            if (seenCount != computedSeen || caughtCount != computedCaught) return null

            return PokedexSnapshot(
                maxDexEntries = maxDex,
                nationalUnlocked = natFlag == 1,
                seenBits = seenBits,
                caughtBits = caughtBits,
                seenCount = seenCount,
                caughtCount = caughtCount
            )
        }

        /** Pure JVM constructor for tests and previews. Enforces `caught ⊆ seen`. */
        fun fromDexSets(
            seen: Set<Int>,
            caught: Set<Int>,
            maxDexEntries: Int = GEN3_NATIONAL_MAX,
            nationalUnlocked: Boolean = false
        ): PokedexSnapshot {
            require(maxDexEntries in 1..MAX_SUPPORTED_ENTRIES) {
                "maxDexEntries $maxDexEntries outside 1..$MAX_SUPPORTED_ENTRIES"
            }
            val validSeen = seen.filter { it in 1..maxDexEntries }
            val validCaught = caught.filter { it in 1..maxDexEntries }
            require(validCaught.all { it in seen }) { "Every caught entry must also be seen" }

            val seenBits = ByteArray(MAX_BITFIELD_BYTES)
            val caughtBits = ByteArray(MAX_BITFIELD_BYTES)
            for (dex in validSeen) {
                val idx = dex - 1
                seenBits[idx ushr 3] = (seenBits[idx ushr 3].toInt() or (1 shl (idx and 7))).toByte()
            }
            for (dex in validCaught) {
                val idx = dex - 1
                caughtBits[idx ushr 3] = (caughtBits[idx ushr 3].toInt() or (1 shl (idx and 7))).toByte()
            }
            return PokedexSnapshot(
                maxDexEntries = maxDexEntries,
                nationalUnlocked = nationalUnlocked,
                seenBits = seenBits,
                caughtBits = caughtBits,
                seenCount = validSeen.toSet().size,
                caughtCount = validCaught.toSet().size
            )
        }

        private fun readInt32Le(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)

        private fun countBits(bits: ByteArray, maxEntries: Int): Int {
            var count = 0
            for (i in 0 until maxEntries) {
                if (((bits[i ushr 3].toInt() and 0xFF) and (1 shl (i and 7))) != 0) {
                    count++
                }
            }
            return count
        }
    }
}

data class PokedexEntry(
    val dexNum: Int,
    val species: SpeciesInfo,
    val seen: Boolean,
    val caught: Boolean,
    val spoilerMasked: Boolean
) {
    val displayName: String get() = if (spoilerMasked) "???" else species.name
    val baseStatTotal: Int
        get() = species.baseHP + species.baseAtk + species.baseDef +
            species.baseSpA + species.baseSpD + species.baseSpe
}

/** Pure Pokédex presentation, filtering, range-capping, and spoiler-masking logic. */
object PokedexLogic {
    private const val GAME_EMERALD = 1
    private const val GAME_FIRERED = 2
    private const val GAME_LEAFGREEN = 3
    private const val GAME_RUBY = 4
    private const val GAME_SAPPHIRE = 5
    private const val GAME_HEART_AND_SOUL = 8

    /**
     * Canonical 202-species Gen III Hoenn Regional Pokédex mapped to National Dex IDs in official
     * Hoenn Dex order (#001 Treecko #252 through #202 Deoxys #386), including all 67 Gen I/II
     * Hoenn residents alongside the 135 Gen III species.
     */
    val HOENN_REGIONAL_DEX_NUMBERS: List<Int> = listOf(
        252, 253, 254, 255, 256, 257, 258, 259, 260, 261,
        262, 263, 264, 265, 266, 267, 268, 269, 270, 271,
        272, 273, 274, 275, 276, 277, 278, 279, 280, 281,
        282, 283, 284, 285, 286, 287, 288, 289, 63, 64,
        65, 290, 291, 292, 293, 294, 295, 296, 297, 118,
        119, 129, 130, 298, 183, 184, 74, 75, 76, 299,
        300, 301, 41, 42, 169, 72, 73, 302, 303, 304,
        305, 306, 66, 67, 68, 307, 308, 309, 310, 311,
        312, 81, 82, 100, 101, 313, 314, 43, 44, 45,
        182, 84, 85, 315, 316, 317, 318, 319, 320, 321,
        322, 323, 218, 219, 324, 88, 89, 109, 110, 325,
        326, 27, 28, 327, 227, 328, 329, 330, 331, 332,
        333, 334, 335, 336, 337, 338, 339, 340, 341, 342,
        343, 344, 345, 346, 347, 348, 174, 39, 40, 349,
        350, 351, 120, 121, 352, 353, 354, 355, 356, 357,
        358, 359, 37, 38, 172, 25, 26, 54, 55, 360,
        202, 177, 178, 203, 231, 232, 127, 214, 111, 112,
        361, 362, 363, 364, 365, 366, 367, 368, 369, 222,
        170, 171, 370, 116, 117, 230, 371, 372, 373, 374,
        375, 376, 377, 378, 379, 380, 381, 382, 383, 384,
        385, 386
    )

    fun defaultMaxEntries(gameId: Int, snapshot: PokedexSnapshot?, pack: GameDataPack): Int {
        if (snapshot != null) return snapshot.maxDexEntries
        return when {
            gameId in GAME_EMERALD..GAME_SAPPHIRE -> PokedexSnapshot.GEN3_NATIONAL_MAX
            pack.generation <= 3 -> PokedexSnapshot.GEN3_NATIONAL_MAX
            else -> 898
        }
    }

    /**
     * Resolves the ordered National Dex IDs shown for [regionMode].
     *
     * Regional mode shows Kanto (`#1..#151`) for FireRed/LeafGreen, the exact 202-species Hoenn
     * roster for Emerald/Ruby/Sapphire, and Johto/Kanto (`#1..#251`) for Heart & Soul. National
     * mode spans `1..maxDexEntries`.
     */
    fun dexNumbers(regionMode: PokedexRegionMode, gameId: Int, maxDexEntries: Int): List<Int> {
        val clampedMax = maxDexEntries.coerceAtLeast(1)
        if (regionMode == PokedexRegionMode.NATIONAL) {
            return (1..clampedMax).toList()
        }
        return when (gameId) {
            GAME_FIRERED, GAME_LEAFGREEN -> (1..minOf(PokedexSnapshot.KANTO_REGIONAL_MAX, clampedMax)).toList()
            GAME_EMERALD, GAME_RUBY, GAME_SAPPHIRE -> HOENN_REGIONAL_DEX_NUMBERS.filter { it <= clampedMax }
            GAME_HEART_AND_SOUL -> (1..minOf(PokedexSnapshot.JOHTO_REGIONAL_MAX, clampedMax)).toList()
            else -> (1..minOf(PokedexSnapshot.KANTO_REGIONAL_MAX, clampedMax)).toList()
        }
    }

    /**
     * Resolves a contiguous National Dex ID range shown for [regionMode].
     *
     * Prefer [dexNumbers] for regional mode because Hoenn's 202-entry roster is non-contiguous in
     * National Dex numbering.
     */
    fun dexRange(regionMode: PokedexRegionMode, gameId: Int, maxDexEntries: Int): IntRange {
        val clampedMax = maxDexEntries.coerceAtLeast(1)
        if (regionMode == PokedexRegionMode.NATIONAL) {
            return 1..clampedMax
        }
        return when (gameId) {
            GAME_FIRERED, GAME_LEAFGREEN -> 1..minOf(PokedexSnapshot.KANTO_REGIONAL_MAX, clampedMax)
            GAME_EMERALD, GAME_RUBY, GAME_SAPPHIRE -> {
                if (clampedMax >= PokedexSnapshot.HOENN_REGIONAL_START) {
                    PokedexSnapshot.HOENN_REGIONAL_START..minOf(PokedexSnapshot.GEN3_NATIONAL_MAX, clampedMax)
                } else {
                    1..clampedMax
                }
            }
            GAME_HEART_AND_SOUL -> 1..minOf(PokedexSnapshot.JOHTO_REGIONAL_MAX, clampedMax)
            else -> 1..minOf(PokedexSnapshot.KANTO_REGIONAL_MAX, clampedMax)
        }
    }

    /**
     * Builds filtered Pokédex rows for [dexNumbers].
     *
     * When a live [snapshot] is active and [spoilerSafe] is enabled, unseen species are masked as
     * `"???"` and excluded from name-based search matches so spoilers cannot leak through search.
     * When [snapshot] is `null` (reference mode), entries remain unmasked for lookup.
     */
    fun buildEntries(
        dexNumbers: List<Int>,
        pack: GameDataPack,
        snapshot: PokedexSnapshot?,
        filter: PokedexFilter = PokedexFilter.ALL,
        query: String = "",
        spoilerSafe: Boolean = true
    ): List<PokedexEntry> = buildEntriesInternal(dexNumbers, pack, snapshot, filter, query, spoilerSafe)

    /** Builds filtered Pokédex rows for a contiguous [dexRange]. */
    fun buildEntries(
        dexRange: IntRange,
        pack: GameDataPack,
        snapshot: PokedexSnapshot?,
        filter: PokedexFilter = PokedexFilter.ALL,
        query: String = "",
        spoilerSafe: Boolean = true
    ): List<PokedexEntry> = buildEntriesInternal(dexRange, pack, snapshot, filter, query, spoilerSafe)

    private fun buildEntriesInternal(
        dexNumbers: Iterable<Int>,
        pack: GameDataPack,
        snapshot: PokedexSnapshot?,
        filter: PokedexFilter,
        query: String,
        spoilerSafe: Boolean
    ): List<PokedexEntry> {
        val term = query.trim()
        val result = ArrayList<PokedexEntry>()
        for (dexNum in dexNumbers) {
            val species = (
                pack.getSpeciesByNationalDex(dexNum)
                    ?: if (pack.allowGlobalFallback) SpeciesDatabase.getRaw(dexNum) else null
                ) ?: continue
            val seen = snapshot?.isSeen(dexNum) == true
            val caught = snapshot?.isCaught(dexNum) == true
            val passesFilter = when (filter) {
                PokedexFilter.ALL -> true
                PokedexFilter.SEEN -> seen
                PokedexFilter.CAUGHT -> caught
                PokedexFilter.MISSING -> !caught
            }
            if (!passesFilter) continue

            val masked = snapshot != null && spoilerSafe && !seen
            if (term.isNotEmpty()) {
                val numPlain = dexNum.toString()
                val numPadded = "#%03d".format(dexNum)
                val matchesNum = numPlain.contains(term, ignoreCase = true) ||
                    numPadded.contains(term, ignoreCase = true)
                val matchesText = if (masked) {
                    "???".contains(term, ignoreCase = true)
                } else {
                    species.name.contains(term, ignoreCase = true) ||
                        species.type1.displayName.contains(term, ignoreCase = true) ||
                        (species.type2?.displayName?.contains(term, ignoreCase = true) == true)
                }
                if (!matchesNum && !matchesText) continue
            }

            result.add(
                PokedexEntry(
                    dexNum = dexNum,
                    species = species,
                    seen = seen,
                    caught = caught,
                    spoilerMasked = masked
                )
            )
        }
        return result
    }

    /**
     * True only when [pack] supplies verified base stats for [dexNum] (e.g., source-pinned H&S or
     * a runtime-hydrated ROM whose base-stat offsets are verified). Prevents live vanilla FireRed /
     * Emerald Pokédex views from displaying later-generation (Gen VI+) base stats from the shared
     * fallback database.
     */
    fun hasVerifiedBaseStats(dexNum: Int, pack: GameDataPack): Boolean {
        val romSpeciesId = pack.romSpeciesIdForNationalDex(dexNum) ?: return false
        val species = pack.getSpeciesByNationalDex(dexNum) ?: return false
        return species.baseHP > 0 && pack.hasVerifiedBaseStats(romSpeciesId)
    }

    /** Collects source-backed declared abilities for slots 0..2 from [pack], preserving slot labels. */
    fun declaredAbilitiesFor(speciesId: Int, pack: GameDataPack): List<Pair<String, String>> {
        val labels = arrayOf("Ability 1", "Ability 2", "Hidden")
        val out = ArrayList<Pair<String, String>>(3)
        for (slot in 0..2) {
            when (val ability = pack.getDeclaredAbilityForSlot(speciesId, slot)) {
                is DeclaredAbility.Declared -> out.add(labels[slot] to ability.name)
                DeclaredAbility.EmptySlot, DeclaredAbility.Absent -> Unit
            }
        }
        return out
    }

    fun completionPercent(count: Int, total: Int): Int {
        if (total <= 0 || count <= 0) return 0
        return ((count.coerceAtMost(total) * 100) / total).coerceIn(0, 100)
    }
}
