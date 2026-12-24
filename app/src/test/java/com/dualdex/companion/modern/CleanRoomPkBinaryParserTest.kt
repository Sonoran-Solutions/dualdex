package com.dualdex.companion.modern

import com.dualdex.calculator.StatBlock
import com.dualdex.pokemon.PokemonType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every file here is built in the test from literal offsets; no game data is involved. This
 * proves the parser against the documented layout, not against a file exported by a game.
 */
class CleanRoomPkBinaryParserTest {
    private class Bytes(size: Int) {
        val data = ByteArray(size)
        fun u8(offset: Int, value: Int) = apply { data[offset] = value.toByte() }
        fun u16(offset: Int, value: Int) = u8(offset, value and 0xFF).u8(offset + 1, value shr 8)
        fun u32(offset: Int, value: Long) = u16(offset, (value and 0xFFFF).toInt()).u16(offset + 2, (value shr 16).toInt())
    }

    // HP 31, Atk 0, Def 30, Spe 5, SpA 17, SpD 9, not an egg, nicknamed.
    private val packedIvs = 31L or (0L shl 5) or (30L shl 10) or (5L shl 15) or (17L shl 20) or (9L shl 25) or (1L shl 31)

    private fun gen67(size: Int = 260) = Bytes(size).apply {
        u16(0x08, 445).u16(0x0A, 287).u32(0x10, 156250).u8(0x14, 24).u8(0x1C, 13)
        listOf(4, 252, 0, 252, 1, 1).forEachIndexed { i, ev -> u8(0x1E + i, ev) }
        listOf(89, 337, 0, 157).forEachIndexed { i, move -> u16(0x5A + 2 * i, move) }
        u32(0x74, packedIvs)
        if (size == 260) u8(0xEC, 50)
    }

    private fun gen89(size: Int = 344) = Bytes(size).apply {
        u16(0x08, 445).u16(0x0A, 287).u32(0x10, 156250).u16(0x14, 260).u8(0x20, 13).u8(0x21, 3)
        listOf(4, 252, 0, 252, 1, 1).forEachIndexed { i, ev -> u8(0x26 + i, ev) }
        listOf(89, 337, 0, 157).forEachIndexed { i, move -> u16(0x72 + 2 * i, move) }
        u32(0x8C, packedIvs)
        if (size == 344) u8(0x148, 50)
    }

    private fun synthetic(format: PkFormat, party: Boolean = true): Bytes = when (format) {
        PkFormat.PK6, PkFormat.PK7 -> gen67(if (party) 260 else 232)
        PkFormat.PK8 -> gen89(if (party) 344 else 328)
        PkFormat.PK9 -> gen89(if (party) 344 else 328).u8(0x94, 8).u8(0x95, 19)
    }

    /** Written separately from the parser's own checksum. */
    private fun Bytes.sealed(format: PkFormat): ByteArray {
        val end = if (format.generation <= 7) 232 else 328
        var sum = 0
        for (i in 8 until end) sum += (data[i].toInt() and 0xFF) * (if (i % 2 == 0) 1 else 256)
        return u16(0x06, sum and 0xFFFF).data
    }

    private fun ok(bytes: ByteArray, format: PkFormat): PkPokemon =
        when (val result = CleanRoomPkBinaryParser.parse(bytes, format)) {
            is PkParseResult.Success -> result.pokemon
            is PkParseResult.Failure -> throw AssertionError("$format: ${result.reason} ${result.message}")
        }

    private fun rejection(bytes: ByteArray, format: PkFormat): PkRejection? =
        (CleanRoomPkBinaryParser.parse(bytes, format) as? PkParseResult.Failure)?.reason

    private fun assertFieldRejected(format: PkFormat, what: String, change: Bytes.() -> Unit) =
        assertEquals("$format $what", PkRejection.FIELD_OUT_OF_RANGE, rejection(synthetic(format).apply(change).sealed(format), format))

    @Test
    fun `reads every field of all four formats`() {
        for (format in PkFormat.values()) {
            val pokemon = ok(synthetic(format).sealed(format), format)
            assertEquals(445, pokemon.speciesIndex)
            assertEquals(445, pokemon.nationalDexNumber)
            assertEquals(287, pokemon.heldItemId)
            assertEquals(if (format.generation <= 7) 24 else 260, pokemon.abilityId)
            assertEquals("Jolly", pokemon.nature.name)
            assertEquals(if (format.generation <= 7) "Jolly" else "Adamant", pokemon.statNature.name)
            assertEquals(StatBlock(hp = 4, atk = 252, def = 0, spa = 1, spd = 1, spe = 252), pokemon.evs)
            assertEquals(StatBlock(hp = 31, atk = 0, def = 30, spa = 17, spd = 9, spe = 5), pokemon.ivs)
            assertEquals(false, pokemon.isEgg)
            assertEquals(true, pokemon.isNicknamed)
            assertEquals(listOf(89, 337, 157), pokemon.moveIds)
            assertEquals(156250L, pokemon.experience)
            assertEquals(50, pokemon.level)
        }
    }

    @Test
    fun `box files have no level`() {
        for (format in PkFormat.values()) {
            val bytes = synthetic(format, party = false).sealed(format)
            assertEquals(format.storedSize, bytes.size)
            assertNull(ok(bytes, format).level)
        }
    }

    @Test
    fun `egg and nickname flags are bits 30 and 31`() {
        val egg = ok(gen67().u32(0x74, 1L shl 30).sealed(PkFormat.PK6), PkFormat.PK6)
        assertEquals(true to false, egg.isEgg to egg.isNicknamed)
        assertEquals(StatBlock(), egg.ivs)
    }

    @Test
    fun `Tera Type of pk9`() {
        val unchanged = ok(synthetic(PkFormat.PK9).sealed(PkFormat.PK9), PkFormat.PK9)
        assertEquals(PokemonType.STEEL to PokemonType.STEEL, unchanged.originalTeraType to unchanged.teraType)
        val changed = ok(synthetic(PkFormat.PK9).u8(0x95, 17).sealed(PkFormat.PK9), PkFormat.PK9)
        assertEquals(PokemonType.STEEL to PokemonType.FAIRY, changed.originalTeraType to changed.teraType)
        assertEquals(PokemonType.STELLAR, ok(synthetic(PkFormat.PK9).u8(0x95, 99).sealed(PkFormat.PK9), PkFormat.PK9).teraType)
        assertNull(ok(synthetic(PkFormat.PK8).sealed(PkFormat.PK8), PkFormat.PK8).teraType)
        assertFieldRejected(PkFormat.PK9, "original Tera") { u8(0x94, 18) }
        assertFieldRejected(PkFormat.PK9, "original Tera cannot be 'unchanged'") { u8(0x94, 19) }
        assertFieldRejected(PkFormat.PK9, "Tera override") { u8(0x95, 20) }
    }

    @Test
    fun `pk9 species from 917 on are not presented as National Dex numbers`() {
        fun national(species: Int, format: PkFormat) = ok(synthetic(format).u16(0x08, species).sealed(format), format).nationalDexNumber
        assertEquals(916, national(916, PkFormat.PK9))
        assertNull(national(917, PkFormat.PK9))
        assertNull(national(1025, PkFormat.PK9))
        assertEquals(898, national(898, PkFormat.PK8))
    }

    @Test
    fun `checksum is the 16-bit sum of little-endian words`() {
        val bytes = Bytes(232).u16(0x08, 0xFFFF).u16(0x0A, 0x0003).u16(0xE6, 0x0100).data
        assertEquals(0x0102, CleanRoomPkBinaryParser.checksum(bytes, PkFormat.PK6))
    }

    @Test
    fun `any changed byte in the checksummed area is detected`() {
        for (format in PkFormat.values()) {
            val valid = synthetic(format).sealed(format)
            for (offset in 6 until format.storedSize) {
                val corrupt = valid.copyOf().also { it[offset] = (it[offset] + 1).toByte() }
                assertEquals("$format at $offset", PkRejection.BAD_CHECKSUM, rejection(corrupt, format))
            }
        }
    }

    @Test
    fun `wrong lengths are rejected`() {
        for (format in PkFormat.values()) {
            val valid = synthetic(format).sealed(format)
            val sizes = listOf(0, 1, 7, 8, format.storedSize - 1, format.storedSize + 1, format.partySize - 1, format.partySize + 1, 4096)
            for (size in sizes) assertEquals("$format $size", PkRejection.WRONG_SIZE, rejection(valid.copyOf(size), format))
        }
        assertEquals(PkRejection.WRONG_SIZE, rejection(gen67().sealed(PkFormat.PK7), PkFormat.PK8))
        assertEquals(PkRejection.WRONG_SIZE, rejection(gen89().sealed(PkFormat.PK8), PkFormat.PK7))
    }

    @Test
    fun `blank and unfinished files are rejected`() {
        for (format in PkFormat.values()) {
            assertEquals(PkRejection.EMPTY_SLOT, rejection(ByteArray(format.storedSize), format))
            assertEquals(PkRejection.NOT_DECRYPTED, rejection(synthetic(format).u16(0x04, 1).sealed(format), format))
        }
    }

    @Test
    fun `out of range fields are rejected even with a valid checksum`() {
        val maxSpecies = mapOf(PkFormat.PK6 to 721, PkFormat.PK7 to 807, PkFormat.PK8 to 898, PkFormat.PK9 to 1025)
        val maxMove = mapOf(PkFormat.PK6 to 621, PkFormat.PK7 to 728, PkFormat.PK8 to 826, PkFormat.PK9 to 919)
        for (format in PkFormat.values()) {
            val old = format.generation <= 7
            val nature = if (old) 0x1C else 0x20
            val evs = if (old) 0x1E else 0x26
            val moves = if (old) 0x5A else 0x72
            assertEquals(maxSpecies[format], ok(synthetic(format).u16(0x08, maxSpecies.getValue(format)).sealed(format), format).speciesIndex)
            assertFieldRejected(format, "species") { u16(0x08, maxSpecies.getValue(format) + 1) }
            assertFieldRejected(format, "item") { u16(0x0A, 0xFFFF) }
            assertFieldRejected(format, "ability 0") { if (old) u8(0x14, 0) else u16(0x14, 0) }
            assertFieldRejected(format, "ability") { if (old) u8(0x14, 255) else u16(0x14, 311) }
            assertFieldRejected(format, "nature") { u8(nature, 25) }
            assertFieldRejected(format, "EV") { u8(evs + 1, 253).u8(evs + 3, 0) }
            assertFieldRejected(format, "EV total") { u8(evs + 2, 1) }
            assertFieldRejected(format, "move") { u16(moves, maxMove.getValue(format) + 1) }
            assertFieldRejected(format, "duplicate move") { u16(moves + 4, 89) }
            assertFieldRejected(format, "no moves") { u16(moves, 0).u16(moves + 2, 0).u16(moves + 6, 0) }
            assertFieldRejected(format, "experience") { u32(0x10, 1_640_001) }
            assertFieldRejected(format, "experience is unsigned") { u32(0x10, 0xFFFFFFFFL) }
            assertFieldRejected(format, "level 0") { u8(if (old) 0xEC else 0x148, 0) }
            assertFieldRejected(format, "level 101") { u8(if (old) 0xEC else 0x148, 101) }
        }
        assertFieldRejected(PkFormat.PK8, "stat nature") { u8(0x21, 25) }
    }

    @Test
    fun `parsing never changes the input`() {
        val bytes = synthetic(PkFormat.PK9).sealed(PkFormat.PK9)
        val before = bytes.copyOf()
        CleanRoomPkBinaryParser.parse(bytes, PkFormat.PK9)
        assertTrue(before.contentEquals(bytes))
    }

    @Test
    fun `format comes from the file extension`() {
        assertEquals(PkFormat.PK7, PkFormat.fromFileName("445 - Garchomp.PK7"))
        assertEquals(PkFormat.PK9, PkFormat.fromFileName("a.pk6.pk9"))
        for (name in listOf("x.pb8", "x.pa8", "x.pa9", "x.ek6", "x.pk5", "pk6", "")) assertNull(name, PkFormat.fromFileName(name))
    }
}
