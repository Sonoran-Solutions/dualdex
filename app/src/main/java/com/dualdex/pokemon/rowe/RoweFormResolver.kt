package com.dualdex.pokemon.rowe

/**
 * Static form-resolution status aligned with `tools/rom-evidence/rowe_data_contract.json`
 * and `docs/ROWE_PLAYER_PARTY_ADAPTER_DESIGN.md` section F.
 */
enum class RoweFormResolutionStatus {
    STATIC_VERIFIED,
    EMPTY_OR_UNSET,
    UNSUPPORTED_SPECIES_ID,
    UNSUPPORTED_FORM_ID,
    UNSUPPORTED_FORM_TABLE,
    UNSUPPORTED_RESOLVED_SPECIES
}

/**
 * Result of resolving a R.O.W.E. v2.1.9.1 `(rawSpeciesId, rawFormId)` pair through the ROM's
 * static form-species pointer table. Never overwrites the raw stored pair.
 */
data class RoweFormResolution(
    val rawSpeciesId: Int,
    val rawFormId: Int,
    val resolvedSpeciesId: Int?,
    val status: RoweFormResolutionStatus,
    val usedNullPointerFallback: Boolean = false
) {
    val isResolved: Boolean
        get() = status == RoweFormResolutionStatus.STATIC_VERIFIED && resolvedSpeciesId != null
}

/**
 * Exact R.O.W.E. v2.1.9.1 Experimental form-table resolver implementing the algorithm in
 * `tools/rom-evidence/rowe_data_contract.json`:
 *   `species_id * 4` ROM pointer -> `form_id * 2` u16 -> `0xFFFF` list sentinel;
 *   null pointer (`0x00000000`) returns the stored `species_id`.
 *
 * Uses checked `Long` arithmetic with 32 MiB GBA ROM bounds (`[0x08000000, 0x0A000000)`) and
 * strict 4-byte pointer alignment; every malformed, misaligned, unterminated, or out-of-bounds
 * table fails closed.
 */
object RoweFormResolver {
    const val ROM_BASE: Long = 0x08000000L
    const val ROM_MAX_SIZE: Long = 33_554_432L
    const val ROM_END_CAP: Long = ROM_BASE + ROM_MAX_SIZE
    const val DEFAULT_FORM_POINTER_TABLE: Long = 0x085E700CL
    const val SPECIES_POINTER_SLOTS: Int = 1960
    const val FORM_SENTINEL: Int = 0xFFFF
    const val FORM_LIMIT: Int = 32

    fun resolve(
        romBytes: ByteArray,
        speciesId: Int,
        formId: Int,
        formPointerTableAddress: Long = DEFAULT_FORM_POINTER_TABLE,
        speciesCount: Int = SPECIES_POINTER_SLOTS
    ): RoweFormResolution {
        if (speciesId == 0) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.EMPTY_OR_UNSET
            )
        }
        if (speciesCount <= 0 || speciesId < 0 || speciesId >= speciesCount) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.UNSUPPORTED_SPECIES_ID
            )
        }
        if (formId < 0 || formId >= FORM_LIMIT) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.UNSUPPORTED_FORM_ID
            )
        }

        val romLen = romBytes.size.toLong()
        if (romLen <= 0L || romLen > ROM_MAX_SIZE) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.UNSUPPORTED_FORM_TABLE
            )
        }
        if (!isValidAlignedRomPointer(formPointerTableAddress, romLen, 4L)) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.UNSUPPORTED_FORM_TABLE
            )
        }

        val ptrEntryAddr = formPointerTableAddress + speciesId.toLong() * 4L
        if (!isValidAlignedRomPointer(ptrEntryAddr, romLen, 4L)) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.UNSUPPORTED_FORM_TABLE
            )
        }

        val ptrEntryOffset = (ptrEntryAddr - ROM_BASE).toInt()
        val formTablePtr = readU32Le(romBytes, ptrEntryOffset)
        if (formTablePtr == 0L) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = speciesId,
                status = RoweFormResolutionStatus.STATIC_VERIFIED,
                usedNullPointerFallback = true
            )
        }

        // Non-null form table pointer must lie inside the 32 MiB ROM and be 4-byte aligned.
        if (!isValidAlignedRomPointer(formTablePtr, romLen, 2L)) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.UNSUPPORTED_FORM_TABLE
            )
        }

        val entries = IntArray(FORM_LIMIT)
        var entryCount = 0
        var terminated = false
        for (i in 0 until FORM_LIMIT) {
            val entryAddr = formTablePtr + i.toLong() * 2L
            if (entryAddr < ROM_BASE || entryAddr > ROM_END_CAP - 2L) {
                return RoweFormResolution(
                    rawSpeciesId = speciesId,
                    rawFormId = formId,
                    resolvedSpeciesId = null,
                    status = RoweFormResolutionStatus.UNSUPPORTED_FORM_TABLE
                )
            }
            val fileOffset = entryAddr - ROM_BASE
            if (fileOffset < 0L || fileOffset > romLen - 2L) {
                return RoweFormResolution(
                    rawSpeciesId = speciesId,
                    rawFormId = formId,
                    resolvedSpeciesId = null,
                    status = RoweFormResolutionStatus.UNSUPPORTED_FORM_TABLE
                )
            }
            val value = readU16Le(romBytes, fileOffset.toInt())
            if (value == FORM_SENTINEL) {
                terminated = true
                break
            }
            entries[entryCount++] = value
        }

        if (!terminated || entryCount == 0) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.UNSUPPORTED_FORM_TABLE
            )
        }
        if (formId >= entryCount) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.UNSUPPORTED_FORM_ID
            )
        }

        val resolved = entries[formId]
        if (resolved <= 0 || resolved >= speciesCount) {
            return RoweFormResolution(
                rawSpeciesId = speciesId,
                rawFormId = formId,
                resolvedSpeciesId = null,
                status = RoweFormResolutionStatus.UNSUPPORTED_RESOLVED_SPECIES
            )
        }

        return RoweFormResolution(
            rawSpeciesId = speciesId,
            rawFormId = formId,
            resolvedSpeciesId = resolved,
            status = RoweFormResolutionStatus.STATIC_VERIFIED,
            usedNullPointerFallback = false
        )
    }

    /**
     * Extracts all statically verified `(rawSpeciesId, rawFormId) -> resolvedSpeciesId` mappings
     * from valid, `0xFFFF`-terminated form-species pointer lists in [romBytes].
     *
     * Null table pointers and malformed/unterminated lists are skipped (never guessed), so
     * non-zero forms without a verified list entry remain explicitly unresolved.
     */
    fun extractVerifiedFormMap(
        romBytes: ByteArray,
        formPointerTableAddress: Long = DEFAULT_FORM_POINTER_TABLE,
        speciesCount: Int = SPECIES_POINTER_SLOTS
    ): Map<Pair<Int, Int>, Int> {
        val romLen = romBytes.size.toLong()
        if (speciesCount <= 1 || romLen <= 0L || romLen > ROM_MAX_SIZE) return emptyMap()
        if (!isValidAlignedRomPointer(formPointerTableAddress, romLen, 4L)) return emptyMap()

        val result = LinkedHashMap<Pair<Int, Int>, Int>()
        val entries = IntArray(FORM_LIMIT)
        for (speciesId in 1 until speciesCount) {
            val ptrEntryAddr = formPointerTableAddress + speciesId.toLong() * 4L
            if (!isValidAlignedRomPointer(ptrEntryAddr, romLen, 4L)) break
            val formTablePtr = readU32Le(romBytes, (ptrEntryAddr - ROM_BASE).toInt())
            if (formTablePtr == 0L) continue
            if (!isValidAlignedRomPointer(formTablePtr, romLen, 2L)) continue

            var entryCount = 0
            var terminated = false
            for (i in 0 until FORM_LIMIT) {
                val entryAddr = formTablePtr + i.toLong() * 2L
                if (entryAddr < ROM_BASE || entryAddr > ROM_END_CAP - 2L) break
                val fileOffset = entryAddr - ROM_BASE
                if (fileOffset < 0L || fileOffset > romLen - 2L) break
                val value = readU16Le(romBytes, fileOffset.toInt())
                if (value == FORM_SENTINEL) {
                    terminated = true
                    break
                }
                entries[entryCount++] = value
            }
            if (!terminated || entryCount == 0) continue

            for (formId in 0 until entryCount) {
                val resolved = entries[formId]
                if (resolved in 1 until speciesCount) {
                    result[speciesId to formId] = resolved
                }
            }
        }
        return result
    }

    private fun isValidAlignedRomPointer(address: Long, romLen: Long, minBytes: Long): Boolean {
        if (address < ROM_BASE || address >= ROM_END_CAP) return false
        if ((address and 3L) != 0L) return false
        val fileOffset = address - ROM_BASE
        return fileOffset >= 0L && minBytes <= romLen && fileOffset <= romLen - minBytes
    }

    private fun readU16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU32Le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
}
