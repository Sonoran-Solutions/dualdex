package com.dualdex.companion.modern

import com.dualdex.calculator.StatBlock
import com.dualdex.pokemon.NatureInfo
import com.dualdex.pokemon.NatureTable
import com.dualdex.pokemon.PokemonType

/**
 * The unencrypted single-Pokémon export formats. The `max*` values are the highest index each
 * generation defines (ORAS, USUM, Sword/Shield, Scarlet/Violet).
 */
enum class PkFormat(
    val extension: String,
    val generation: Int,
    /** Box ("stored") structure; the checksum covers bytes 8 until here. */
    val storedSize: Int,
    /** Stored structure plus the battle stats block. */
    val partySize: Int,
    internal val layout: Layout,
    internal val maxSpecies: Int,
    internal val maxItem: Int,
    internal val maxAbility: Int,
    internal val maxMove: Int
) {
    PK6("pk6", 6, 232, 260, Layout.GEN_6_7, 721, 775, 191, 621),
    PK7("pk7", 7, 232, 260, Layout.GEN_6_7, 807, 959, 233, 728),
    PK8("pk8", 8, 328, 344, Layout.GEN_8_9, 898, 1607, 267, 826),
    PK9("pk9", 9, 328, 344, Layout.GEN_8_9, 1025, 2557, 310, 919);

    /** Byte offsets; all values are little-endian. */
    internal enum class Layout(
        val abilityIsWord: Boolean,
        val nature: Int,
        /** Nature used for stats after a Mint; Gen 8+ only. */
        val statNature: Int?,
        /** HP, Atk, Def, Spe, SpA, SpD, one byte each. */
        val evs: Int,
        val moves: Int,
        val ivs: Int,
        val partyLevel: Int
    ) {
        GEN_6_7(abilityIsWord = false, nature = 0x1C, statNature = null, evs = 0x1E, moves = 0x5A, ivs = 0x74, partyLevel = 0xEC),
        GEN_8_9(abilityIsWord = true, nature = 0x20, statNature = 0x21, evs = 0x26, moves = 0x72, ivs = 0x8C, partyLevel = 0x148)
    }

    companion object {
        /** By file extension. The same byte count is shared by two generations, so size alone cannot tell. */
        fun fromFileName(name: String): PkFormat? =
            name.substringAfterLast('.', "").let { ext -> values().firstOrNull { it.extension.equals(ext, ignoreCase = true) } }
    }
}

data class PkPokemon(
    val format: PkFormat,
    /**
     * Species number as stored. This is the National Pokédex number except in [PkFormat.PK9]
     * from 917 on, where Scarlet/Violet use their own order; see [nationalDexNumber].
     */
    val speciesIndex: Int,
    /** 0 when no item is held. */
    val heldItemId: Int,
    val abilityId: Int,
    val nature: NatureInfo,
    /** Differs from [nature] after a Mint (Gen 8+). */
    val statNature: NatureInfo,
    val evs: StatBlock,
    val ivs: StatBlock,
    val isEgg: Boolean,
    val isNicknamed: Boolean,
    /** 1..4 move ids, empty slots removed. */
    val moveIds: List<Int>,
    val experience: Long,
    /** Only party-size files store a level; for box files it depends on the species' growth rate. */
    val level: Int?,
    /** Scarlet/Violet only: the original Tera Type and, when changed, the current one. */
    val originalTeraType: PokemonType?,
    val teraType: PokemonType?
) {
    /** Null when the stored index is not a National Pokédex number, rather than a wrong species. */
    val nationalDexNumber: Int?
        get() = speciesIndex.takeIf { format != PkFormat.PK9 || it < FIRST_REORDERED_PK9_SPECIES }

    private companion object {
        const val FIRST_REORDERED_PK9_SPECIES = 917
    }
}

enum class PkRejection { WRONG_SIZE, NOT_DECRYPTED, BAD_CHECKSUM, EMPTY_SLOT, FIELD_OUT_OF_RANGE }

sealed interface PkParseResult {
    data class Success(val pokemon: PkPokemon) : PkParseResult
    data class Failure(val reason: PkRejection, val message: String) : PkParseResult
}

/**
 * Clean-room, read-only parser for unencrypted `.pk6` / `.pk7` / `.pk8` / `.pk9` files.
 *
 * Written only from publicly documented structure (field order, offsets and the checksum rule);
 * it contains no code or tables from any save editor. Public references:
 *  - Bulbapedia, "Pokémon data structure":
 *    https://bulbapedia.bulbagarden.net/wiki/Pok%C3%A9mon_data_structure
 *  - Project Pokémon, "PKM Structure (XY)", for the 232 / 260 byte Generation 6 layout that
 *    `.pk7` shares: https://projectpokemon.org/home/docs/gen-6/pkm-structure-xy-r66/
 *
 * UNCONFIRMED: the offsets of all four formats have only been exercised with synthetic files, not
 * with exports from real hardware, and no per-field public reference is recorded here for `.pk8`
 * and `.pk9`. [ModernConsoleGame.limitation] tells the user so.
 *
 * It never decrypts, repairs or writes data. BDSP (`.pb8`) and Legends (`.pa8`,
 * `.pa9`) files are different structures and are not accepted.
 *
 * The 16-bit checksum at 0x06 is the sum of every little-endian 16-bit word from 0x08 to the
 * end of the stored structure, modulo 65536. It is often called a CRC-16 but is not one.
 */
object CleanRoomPkBinaryParser {
    private const val SANITY = 0x04
    private const val CHECKSUM = 0x06
    private const val DATA_START = 0x08
    private const val SPECIES = 0x08
    private const val HELD_ITEM = 0x0A
    private const val EXPERIENCE = 0x10
    private const val ABILITY = 0x14
    private const val TERA_ORIGINAL = 0x94
    private const val TERA_OVERRIDE = 0x95

    private const val MAX_EXPERIENCE = 1_640_000L
    private const val TERA_NOT_CHANGED = 19
    private const val TERA_STELLAR = 99

    /** Game type order, 0..17. */
    private val TERA_TYPES = listOf(
        PokemonType.NORMAL, PokemonType.FIGHTING, PokemonType.FLYING, PokemonType.POISON, PokemonType.GROUND, PokemonType.ROCK,
        PokemonType.BUG, PokemonType.GHOST, PokemonType.STEEL, PokemonType.FIRE, PokemonType.WATER, PokemonType.GRASS,
        PokemonType.ELECTRIC, PokemonType.PSYCHIC, PokemonType.ICE, PokemonType.DRAGON, PokemonType.DARK, PokemonType.FAIRY
    )

    private class Rejected(val reason: PkRejection, message: String) : Exception(message)

    fun parse(bytes: ByteArray, format: PkFormat): PkParseResult = try {
        PkParseResult.Success(read(bytes, format))
    } catch (e: Rejected) {
        PkParseResult.Failure(e.reason, e.message.orEmpty())
    }

    /** The checksum the file should carry. [bytes] must hold at least the stored structure. */
    fun checksum(bytes: ByteArray, format: PkFormat): Int {
        require(bytes.size >= format.storedSize) { "Need ${format.storedSize} bytes, got ${bytes.size}" }
        return (DATA_START until format.storedSize step 2).sumOf { bytes.u16(it) } and 0xFFFF
    }

    private fun read(bytes: ByteArray, format: PkFormat): PkPokemon {
        val layout = format.layout
        if (bytes.size != format.storedSize && bytes.size != format.partySize) {
            throw Rejected(
                PkRejection.WRONG_SIZE,
                ".${format.extension} must be ${format.storedSize} or ${format.partySize} bytes, got ${bytes.size}"
            )
        }
        if (bytes.u16(SANITY) != 0) {
            throw Rejected(PkRejection.NOT_DECRYPTED, "Sanity field is not 0; the file is damaged or not a finished export")
        }
        val stored = bytes.u16(CHECKSUM)
        val expected = checksum(bytes, format)
        if (stored != expected) {
            throw Rejected(PkRejection.BAD_CHECKSUM, "Checksum is %04X, expected %04X; the file is damaged or still encrypted".format(stored, expected))
        }
        val species = bytes.u16(SPECIES)
        if (species == 0) throw Rejected(PkRejection.EMPTY_SLOT, "The file contains no Pokémon")

        val evBytes = List(6) { bytes.u8(layout.evs + it) }
        // Stored order is HP, Atk, Def, Spe, SpA, SpD: Speed comes before the special stats.
        val evs = StatBlock(hp = evBytes[0], atk = evBytes[1], def = evBytes[2], spe = evBytes[3], spa = evBytes[4], spd = evBytes[5])
        evBytes.forEach { ranged("EV", it, 0..252) }
        ranged("EV total", evBytes.sum(), 0..510)

        val packed = bytes.u32(layout.ivs)
        fun iv(slot: Int) = ((packed shr (5 * slot)) and 0x1F).toInt()

        val moves = List(4) { ranged("move", bytes.u16(layout.moves + 2 * it), 0..format.maxMove) }.filter { it != 0 }
        if (moves.isEmpty()) throw Rejected(PkRejection.FIELD_OUT_OF_RANGE, "The Pokémon has no moves")
        if (moves.distinct().size != moves.size) throw Rejected(PkRejection.FIELD_OUT_OF_RANGE, "The Pokémon knows a move twice: $moves")

        val experience = bytes.u32(EXPERIENCE)
        if (experience > MAX_EXPERIENCE) throw Rejected(PkRejection.FIELD_OUT_OF_RANGE, "Experience $experience exceeds $MAX_EXPERIENCE")

        val nature = nature(bytes.u8(layout.nature))
        val isGen9 = format == PkFormat.PK9
        val originalTera = if (isGen9) teraType(bytes.u8(TERA_ORIGINAL)) else null
        val override = if (isGen9) bytes.u8(TERA_OVERRIDE) else TERA_NOT_CHANGED
        return PkPokemon(
            format = format,
            speciesIndex = ranged("species", species, 1..format.maxSpecies),
            heldItemId = ranged("held item", bytes.u16(HELD_ITEM), 0..format.maxItem),
            abilityId = ranged("ability", if (layout.abilityIsWord) bytes.u16(ABILITY) else bytes.u8(ABILITY), 1..format.maxAbility),
            nature = nature,
            statNature = layout.statNature?.let { nature(bytes.u8(it)) } ?: nature,
            evs = evs,
            ivs = StatBlock(hp = iv(0), atk = iv(1), def = iv(2), spe = iv(3), spa = iv(4), spd = iv(5)),
            isEgg = (packed shr 30) and 1L == 1L,
            isNicknamed = (packed shr 31) and 1L == 1L,
            moveIds = moves,
            experience = experience,
            level = if (bytes.size == format.partySize) ranged("level", bytes.u8(layout.partyLevel), 1..100) else null,
            originalTeraType = originalTera,
            teraType = if (override == TERA_NOT_CHANGED) originalTera else teraType(override)
        )
    }

    private fun ranged(what: String, value: Int, range: IntRange): Int =
        if (value in range) value
        else throw Rejected(PkRejection.FIELD_OUT_OF_RANGE, "$what $value is outside ${range.first}..${range.last}")

    // NatureTable.get wraps out-of-range ids, so the range check must come first.
    private fun nature(id: Int): NatureInfo = NatureTable.get(ranged("nature", id, 0..24))

    private fun teraType(id: Int): PokemonType =
        if (id == TERA_STELLAR) PokemonType.STELLAR else TERA_TYPES[ranged("Tera Type", id, TERA_TYPES.indices)]

    private fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF
    private fun ByteArray.u16(offset: Int): Int = u8(offset) or (u8(offset + 1) shl 8)
    private fun ByteArray.u32(offset: Int): Long = u16(offset).toLong() or (u16(offset + 2).toLong() shl 16)
}
