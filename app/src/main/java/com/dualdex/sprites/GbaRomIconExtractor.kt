package com.dualdex.sprites

import com.dualdex.pokemon.DecodedIcon
import com.dualdex.pokemon.ExpansionSpeciesIconSpec
import com.dualdex.pokemon.RomIconTableSpec
import com.dualdex.pokemon.VanillaMonIconSpec

/**
 * Extracts one species' party mini-icon from the player's own ROM using an explicit table spec.
 *
 * The caller decides whether the ROM may be read at all (see [RuntimeIconTables]). This object
 * only guarantees that a wrong or corrupt spec returns null instead of garbage pixels.
 */
object GbaRomIconExtractor {
    private const val SPRITE_PALETTE_BYTES = 8
    private const val LZ77_HEADER_BYTES = 4
    private const val SPECIES_UNOWN = 201

    /** Unown letter (0 = A .. 27 = ?) that the games derive from the personality value. */
    fun unownForm(pid: Long): Int {
        val value = ((pid shr 18) and 0xC0) or ((pid shr 12) and 0x30) or ((pid shr 6) and 0x0C) or (pid and 0x03)
        return (value % 28).toInt()
    }

    /** Icon form for a party member; only Unown's depends on data DualDex reads. */
    fun formFor(speciesId: Int, pid: Long): Int = if (speciesId == SPECIES_UNOWN) unownForm(pid) else 0

    fun extract(rom: GbaRomPointerTable, speciesId: Int, spec: RomIconTableSpec, formId: Int = 0): DecodedIcon? {
        if (spec.speciesCount <= 0 || spec.paletteCount <= 0 || spec.frameCount !in 1..2) return null
        if (!tablesAreValid(rom, spec)) return null
        val row = iconRow(speciesId, formId, spec) ?: return null

        val iconAddress: Long
        val paletteIndex: Int
        when (spec) {
            is VanillaMonIconSpec -> {
                iconAddress = rom.readPointer(spec.iconPtrTableGba + row * 4L) ?: return null
                paletteIndex = rom.readByte(spec.paletteIndexTableGba + row) ?: return null
            }
            is ExpansionSpeciesIconSpec -> {
                val rowAddress = spec.speciesInfoTableGba + row.toLong() * spec.stride
                iconAddress = rom.readPointer(rowAddress + spec.iconPtrOffset) ?: return null
                // The expansion packs monIconPalette into a 3-bit bitfield.
                paletteIndex = (rom.readByte(rowAddress + spec.paletteIndexOffset) ?: return null) and 0x07
            }
        }
        if (paletteIndex >= spec.paletteCount) return null

        val palette = readPalette(rom, spec, paletteIndex) ?: return null
        val sheet = readSheet(rom, spec, iconAddress) ?: return null
        val frames = List(spec.frameCount) { Gba4bppTileDecoder.decodeIconFrame(sheet, palette, it) ?: return null }
        return DecodedIcon(frames = frames)
    }

    private fun iconRow(speciesId: Int, formId: Int, spec: RomIconTableSpec): Int? {
        if (speciesId !in 0 until spec.speciesCount) return null
        if (formId == 0) return speciesId
        // Never show the wrong form: without a declared form layout there is no icon.
        val formBase = (spec as? VanillaMonIconSpec)?.unownFormBaseId ?: return null
        if (speciesId != SPECIES_UNOWN || formId !in 1..27) return null
        return (formBase + formId - 1).takeIf { it in 0 until spec.speciesCount }
    }

    private fun tableRanges(spec: RomIconTableSpec): List<LongRange> {
        fun range(address: Long, bytes: Long) = address until address + bytes
        val paletteEntryBytes =
            if (spec.paletteTableUsesSpritePaletteStruct) SPRITE_PALETTE_BYTES else Gba4bppTileDecoder.PALETTE_BYTES
        val palettes = range(spec.paletteTableGba, spec.paletteCount.toLong() * paletteEntryBytes)
        return when (spec) {
            is VanillaMonIconSpec -> listOf(
                range(spec.iconPtrTableGba, spec.speciesCount * 4L),
                range(spec.paletteIndexTableGba, spec.speciesCount.toLong()),
                palettes
            )
            is ExpansionSpeciesIconSpec ->
                listOf(range(spec.speciesInfoTableGba, spec.speciesCount.toLong() * spec.stride), palettes)
        }
    }

    private fun LongRange.overlaps(other: LongRange) = first <= other.last && other.first <= last

    /** Every table must lie wholly in the ROM, be aligned, and not overlap another table. */
    private fun tablesAreValid(rom: GbaRomPointerTable, spec: RomIconTableSpec): Boolean {
        if (spec is ExpansionSpeciesIconSpec) {
            if (spec.stride <= 0 || spec.stride % 4 != 0) return false
            if (spec.iconPtrOffset !in 0..spec.stride - 4 || spec.iconPtrOffset % 4 != 0) return false
            if (spec.paletteIndexOffset !in 0 until spec.stride) return false
        }
        val ranges = tableRanges(spec)
        // Only the vanilla palette-index table is an unaligned byte array.
        val byteTable = (spec as? VanillaMonIconSpec)?.paletteIndexTableGba
        return ranges.all {
            val alignment = if (it.first == byteTable) 1 else 4
            rom.offsetOf(it.first, it.last - it.first + 1, alignment) != null
        } && ranges.indices.none { a -> (a + 1 until ranges.size).any { b -> ranges[a].overlaps(ranges[b]) } }
    }

    /** True when data a table points to shares bytes with a table: the pointer or stream is corrupt. */
    private fun overlapsTable(spec: RomIconTableSpec, address: Long, bytes: Int): Boolean {
        val payload = address until address + bytes
        return tableRanges(spec).any { it.overlaps(payload) }
    }

    private fun readPalette(rom: GbaRomPointerTable, spec: RomIconTableSpec, index: Int): IntArray? {
        val address = if (spec.paletteTableUsesSpritePaletteStruct) {
            val target = rom.readPointer(spec.paletteTableGba + index.toLong() * SPRITE_PALETTE_BYTES) ?: return null
            if (overlapsTable(spec, target, Gba4bppTileDecoder.PALETTE_BYTES)) return null
            target
        } else {
            spec.paletteTableGba + index.toLong() * Gba4bppTileDecoder.PALETTE_BYTES
        }
        return rom.read(address, Gba4bppTileDecoder.PALETTE_BYTES)?.let { Gba4bppTileDecoder.decodePalette(it) }
    }

    private fun readSheet(rom: GbaRomPointerTable, spec: RomIconTableSpec, address: Long): ByteArray? {
        val sheetBytes = spec.frameCount * Gba4bppTileDecoder.BYTES_PER_ICON_FRAME
        val storedBytes = if (spec.iconDataLz77) {
            val header = rom.read(address, LZ77_HEADER_BYTES) ?: return null
            val size = GbaLz77Decoder.decompressedSize(header) ?: return null
            // Worst case is all literals: one flag byte per eight output bytes.
            minOf(rom.remaining(address), LZ77_HEADER_BYTES + size + (size + 7L) / 8).toInt()
        } else {
            sheetBytes
        }
        val stored = rom.read(address, storedBytes) ?: return null
        val sheet: ByteArray
        val usedBytes: Int
        if (spec.iconDataLz77) {
            val decoded = GbaLz77Decoder.decompressMeasured(stored) ?: return null
            sheet = decoded.bytes
            usedBytes = decoded.consumedInputBytes
        } else {
            sheet = stored
            usedBytes = storedBytes
        }
        return sheet.takeIf { it.size >= sheetBytes && !overlapsTable(spec, address, usedBytes) }
    }
}
