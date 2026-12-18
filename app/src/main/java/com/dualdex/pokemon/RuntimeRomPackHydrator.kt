package com.dualdex.pokemon

import java.io.File
import java.io.IOException
import java.security.MessageDigest

enum class RuntimeTypeChartEncoding {
    GEN3_TRIPLES,
    CFRU_BYTE_MATRIX,
    EXPANSION_UQ4_12_MATRIX,
    EXPANSION_UQ4_12_U32_MATRIX
}

data class RuntimeTypeChartSpec(
    val address: Long,
    val count: Int,
    val encoding: RuntimeTypeChartEncoding,
    /**
     * Optional explicit neutral/immune byte semantics for [RuntimeTypeChartEncoding.CFRU_BYTE_MATRIX].
     * Real CFRU ROMs (Unbound, Radical Red 4.10, GS Chronicles 2.7.6) store a zero-initialized sparse
     * 24x24 byte matrix where `neutralByte = 0` (1.0x), `immuneByte = 1` (0.0x), `5` (0.5x), `20` (2.0x).
     * When both are null, legacy dense semantics apply (`0` = immune, `1` or `10` = neutral).
     */
    val neutralByte: Int? = null,
    val immuneByte: Int? = null
)

data class RuntimeRomTableConfig(
    val tables: RuntimeRomTableSpec,
    val generation: Int,
    val hasFairyType: Boolean,
    val hasPhysicalSpecialSplit: Boolean,
    val steelResistsGhostDark: Boolean,
    val typeChart: RuntimeTypeChartSpec? = null,
    val hasStellarType: Boolean = false,
    val formPointerTableAddress: Long? = null,
    val iconTableSpec: RomIconTableSpec? = null
)

sealed class HydrationResult {
    data class Success(val pack: RuntimeRomDataPack) : HydrationResult()
    data class Unavailable(val reason: String) : HydrationResult()
}

/** The cache is keyed by the digest of the bytes the reader actually consumed. */
class RuntimeRomPackHydrator {
    private data class Cached(val config: RuntimeRomTableConfig, val pack: RuntimeRomDataPack)

    private val cache = LinkedHashMap<String, Cached>(CACHE_SIZE + 1, 0.75f, true)
    private var active: RuntimeRomDataPack? = null

    @Synchronized
    fun hydrate(
        romBytes: ByteArray,
        config: RuntimeRomTableConfig,
        expectedSha256: String? = null
    ): HydrationResult {
        if (romBytes.size !in 1..MAX_ROM_BYTES) return unavailable("ROM size is outside supported bounds")
        // Detach from caller-owned bytes before hashing and decoding.
        return hydrateSnapshot(romBytes.copyOf(), config, expectedSha256)
    }

    @Synchronized
    fun hydrate(
        romFile: File,
        config: RuntimeRomTableConfig,
        expectedSha256: String? = null
    ): HydrationResult {
        val bytes = try {
            if (!romFile.isFile) return unavailable("ROM file is missing or is not a regular file")
            val size = romFile.length()
            if (size !in 1L..MAX_ROM_BYTES.toLong()) return unavailable("ROM size is outside supported bounds")
            romFile.inputStream().use { stream ->
                val snapshot = ByteArray(size.toInt())
                var offset = 0
                while (offset < snapshot.size) {
                    val read = stream.read(snapshot, offset, snapshot.size - offset)
                    if (read < 0) return unavailable("ROM file was truncated while reading")
                    offset += read
                }
                if (stream.read() != -1) return unavailable("ROM file grew while reading")
                snapshot
            }
        } catch (_: IOException) {
            return unavailable("Could not read ROM file")
        } catch (_: SecurityException) {
            return unavailable("Could not access ROM file")
        }
        return hydrateSnapshot(bytes, config, expectedSha256)
    }

    @Synchronized
    fun activePackFor(romSha256: String): RuntimeRomDataPack? =
        active?.takeIf { it.romSha256 == romSha256.lowercase() }

    @Synchronized
    fun clearActive() {
        active = null
    }

    @Synchronized
    fun clearAll() {
        active = null
        cache.clear()
    }

    private fun unavailable(reason: String): HydrationResult.Unavailable {
        active = null
        return HydrationResult.Unavailable(reason)
    }

    private fun hydrateSnapshot(
        bytes: ByteArray,
        config: RuntimeRomTableConfig,
        expectedSha256: String?
    ): HydrationResult {
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        if (expectedSha256 != null && sha256 != expectedSha256.lowercase()) {
            return unavailable("ROM SHA-256 does not match the session")
        }

        // The same image can be reopened with a different spec. Keep a private copy of reader
        // inputs so mutable caller maps cannot turn a cache hit into validation of a different spec.
        val spec = config.tables
        val stableConfig = config.copy(tables = spec.copy(
            typeMapping = spec.typeMapping?.toMap(),
            speciesToNationalDex = spec.speciesToNationalDex?.toMap(),
            sanity = spec.sanity.copy(
                expectedMoveAnchors = spec.sanity.expectedMoveAnchors.toMap(),
                expectedSpeciesAnchors = spec.sanity.expectedSpeciesAnchors.toMap()
            )
        ))
        cache[sha256]?.takeIf { it.config == stableConfig }?.let {
            active = it.pack
            return HydrationResult.Success(it.pack)
        }

        val snapshot = when (val result = RuntimeRomTableReader.read(bytes, stableConfig.tables)) {
            is RuntimeRomTableResult.Success -> result.snapshot
            is RuntimeRomTableResult.Unavailable -> return unavailable(result.reason)
        }
        val chart = stableConfig.typeChart?.let {
            readTypeChart(bytes, stableConfig.tables, it) ?: return unavailable("Invalid runtime type chart")
        }
        val effectiveSpeciesToNationalDex = stableConfig.tables.speciesToNationalDex
            ?: if (stableConfig.generation == 3 &&
                stableConfig.tables.layoutVersion == TableLayoutVersion.GEN3_VANILLA_BYTE
            ) {
                RuntimeRomTableReader.GEN3_INTERNAL_TO_NATIONAL_DEX
            } else {
                null
            }
        val formResolutions = stableConfig.formPointerTableAddress?.let { ptrTableAddr ->
            com.dualdex.pokemon.rowe.RoweFormResolver.extractVerifiedFormMap(
                romBytes = bytes,
                formPointerTableAddress = ptrTableAddr,
                speciesCount = stableConfig.tables.species.count
            ).filterValues { targetSpeciesId -> targetSpeciesId in snapshot.species }
        } ?: emptyMap()
        val pack = RuntimeRomDataPack(
            romSha256 = sha256,
            id = "${snapshot.specId}_runtime",
            generation = stableConfig.generation,
            hasFairyType = stableConfig.hasFairyType,
            hasPhysicalSpecialSplit = stableConfig.hasPhysicalSpecialSplit,
            speciesById = snapshot.species,
            movesById = snapshot.moves,
            itemsById = snapshot.items.mapValues { (id, name) -> RuntimeItemEntry(id, name) },
            typeChart = chart,
            steelResistsGhostDark = stableConfig.steelResistsGhostDark,
            hasStellarType = stableConfig.hasStellarType,
            speciesToNationalDex = effectiveSpeciesToNationalDex,
            formResolutions = formResolutions,
            speciesBaseStatsVerified = snapshot.speciesBaseStatsVerified,
            moveAccuracyPpVerified = snapshot.moveAccuracyPpVerified
        )
        cache[sha256] = Cached(stableConfig, pack)
        if (cache.size > CACHE_SIZE) cache.remove(cache.keys.first())
        active = pack
        return HydrationResult.Success(pack)
    }

    private fun readTypeChart(
        bytes: ByteArray,
        tables: RuntimeRomTableSpec,
        spec: RuntimeTypeChartSpec
    ): Map<Pair<PokemonType, PokemonType>, Double>? {
        if (spec.address !in RuntimeRomTableReader.ROM_BASE until RuntimeRomTableReader.ROM_END_CAP) return null
        val offset = (spec.address - RuntimeRomTableReader.ROM_BASE).toInt()
        val mapping = tables.typeMapping ?: when (tables.layoutVersion) {
            TableLayoutVersion.GEN3_VANILLA_BYTE -> RuntimeRomTableReader.GEN3_TYPE_MAP
            else -> RuntimeRomTableReader.EXPANSION_TYPE_MAP
        }
        // Both built-in mappings alias Mystery to Normal for display. The real Normal row owns
        // its matchups. Matrix holes (e.g. CFRU slots 18–22) also have no PokemonType.
        val canonicalTypes = mapping.toSortedMap().entries.distinctBy { it.value }.associate { it.key to it.value }
        val chart = mutableMapOf<Pair<PokemonType, PokemonType>, Double>()
        if (spec.encoding == RuntimeTypeChartEncoding.GEN3_TRIPLES) {
            if (spec.count !in 2..512 || offset > bytes.size - spec.count * 3) return null
            var sawForesight = false
            for (row in 0 until spec.count) {
                val pos = offset + row * 3
                val attack = unsigned(bytes, pos)
                val defend = unsigned(bytes, pos + 1)
                val multiplier = unsigned(bytes, pos + 2)
                when (attack) {
                    0xFF -> {
                        if (defend != 0xFF || multiplier != 0 || row != spec.count - 1) return null
                        return chart.takeIf { 0.0 in it.values && 0.5 in it.values && 2.0 in it.values }
                    }
                    0xFE -> {
                        if (defend != 0xFE || multiplier != 0 || sawForesight) return null
                        sawForesight = true
                    }
                    else -> {
                        val attackType = canonicalTypes[attack] ?: return null
                        val defendType = canonicalTypes[defend] ?: return null
                        if (multiplier !in setOf(0, 5, 10, 20)) return null
                        val pair = attackType to defendType
                        val value = multiplier / 10.0
                        val previous = chart.put(pair, value)
                        if (previous != null && previous != value) return null
                    }
                }
            }
            return null
        }

        val isFixedU16 = spec.encoding == RuntimeTypeChartEncoding.EXPANSION_UQ4_12_MATRIX
        val isFixedU32 = spec.encoding == RuntimeTypeChartEncoding.EXPANSION_UQ4_12_U32_MATRIX
        val fixedPoint = isFixedU16 || isFixedU32
        val cellWidth = when {
            isFixedU32 -> 4
            isFixedU16 -> 2
            else -> 1
        }
        val dimension = spec.count
        if (dimension !in 1..32 || canonicalTypes.keys.any { it !in 0 until dimension } ||
            offset > bytes.size - dimension * dimension * cellWidth
        ) return null
        val scale = if (fixedPoint) 0x1000 else 10
        val sparseCfru = !fixedPoint && spec.neutralByte == 0 && spec.immuneByte == 1
        if (!fixedPoint && (spec.neutralByte != null || spec.immuneByte != null) && !sparseCfru) {
            return null
        }
        val validMultipliers = when {
            fixedPoint -> setOf(0, 0x800, 0x1000, 0x2000)
            sparseCfru -> setOf(0, 1, 5, 20)
            else -> setOf(0, 1, 5, 10, 20)
        }
        val seen = mutableSetOf<Int>()
        for ((attack, attackType) in canonicalTypes) {
            for ((defend, defendType) in canonicalTypes) {
                val pos = offset + (attack * dimension + defend) * cellWidth
                val multiplier = when {
                    isFixedU32 -> {
                        if (unsigned(bytes, pos + 2) != 0 || unsigned(bytes, pos + 3) != 0) return null
                        unsigned(bytes, pos) or (unsigned(bytes, pos + 1) shl 8)
                    }
                    isFixedU16 -> unsigned(bytes, pos) or (unsigned(bytes, pos + 1) shl 8)
                    else -> unsigned(bytes, pos)
                }
                if (multiplier !in validMultipliers) return null
                seen += multiplier
                chart[attackType to defendType] = when {
                    sparseCfru -> when (multiplier) {
                        0 -> 1.0
                        1 -> 0.0
                        5 -> 0.5
                        20 -> 2.0
                        else -> return null
                    }
                    !fixedPoint && multiplier == 1 -> 1.0
                    else -> multiplier.toDouble() / scale
                }
            }
        }
        if (!fixedPoint && !sparseCfru && 1 in seen && 10 in seen) return null
        return chart.takeIf { 0.0 in it.values && 0.5 in it.values && 1.0 in it.values && 2.0 in it.values }
    }

    private fun unsigned(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and 0xFF

    companion object {
        private const val CACHE_SIZE = 4
        const val MAX_ROM_BYTES = 32 * 1024 * 1024

        /**
         * Reviewed exact-SHA-256 runtime table configurations shipped by DualDex.
         *
         * Assembled from [ReviewedRomConfigs] and keyed strictly by lowercase 64-hex SHA-256 so
         * hydration activates only for reviewed builds with pinned table addresses and never from
         * ROM header/title heuristics.
         */
        fun defaultReviewedConfigs(): Map<String, RuntimeRomTableConfig> =
            ReviewedRomConfigs.all()
    }
}
