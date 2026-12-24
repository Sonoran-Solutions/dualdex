package com.dualdex.cheats

import com.dualdex.system.SystemId

/** Consoles as cheat devices see them: GB and GBC share one set of code formats. */
enum class CheatSystem(val label: String) {
    GBA("GBA"),
    GB_GBC("GB/GBC"),
    NDS("NDS");

    companion object {
        fun of(id: SystemId): CheatSystem = when (id) {
            SystemId.GBA -> GBA
            SystemId.GB, SystemId.GBC -> GB_GBC
            SystemId.NDS -> NDS
        }
    }
}

enum class CheatFormat(val system: CheatSystem, val label: String, val syntax: String) {
    GBA_GAMESHARK_AR(CheatSystem.GBA, "GBA GameShark/AR", "XXXXXXXX YYYYYYYY"),
    GBA_CODEBREAKER(CheatSystem.GBA, "GBA CodeBreaker", "XXXXXXXX YYYY"),
    GB_GAME_GENIE(CheatSystem.GB_GBC, "GB/GBC Game Genie", "XXX-XXX or XXX-XXX-XXX"),
    GB_GAMESHARK(CheatSystem.GB_GBC, "GB/GBC GameShark", "01VVLLHH"),
    NDS_ACTION_REPLAY(CheatSystem.NDS, "NDS Action Replay", "XXXXXXXX YYYYYYYY");

    companion object {
        fun forSystem(system: CheatSystem): List<CheatFormat> = entries.filter { it.system == system }
    }
}

sealed interface CheatValidation {
    /** [payload] is the canonical text sent to the core; [formats] is in first-use order. */
    data class Valid(val payload: String, val formats: Set<CheatFormat>) : CheatValidation

    /** [otherSystem] is set when the text is a well-formed code for a different console. */
    data class Invalid(val reason: String, val otherSystem: CheatSystem? = null) : CheatValidation
}

/**
 * Clean-room syntax checks for user-supplied codes, written from public format descriptions. They
 * establish that a code is well formed for a console, never that it is compatible or what it does.
 *
 * Whole-line `#` and `//` comments are ignored. Whitespace, `+` and `:` separate words. Canonical
 * output is uppercase, one code per line, which the mGBA libretro splitter accepts on GBA and GB.
 */
object CheatCodePayload {
    const val MAX_CODE_CHARS = 16 * 1024
    const val MAX_CODES = 512

    private val separators = Regex("[\\s+:]+")
    private val word8 = Regex("[0-9A-F]{8}")
    private val word4 = Regex("[0-9A-F]{4}")
    private val gameGenie = Regex("([0-9A-F]{3})-?([0-9A-F]{3})(?:-?([0-9A-F]{3}))?")
    private val gameGenieShape = Regex("[0-9A-F]{3}-[0-9A-F]{3}(?:-[0-9A-F]{3})?|[0-9A-F]{6}|[0-9A-F]{9}")

    /** Legacy GBA-only entry point; null when [code] is not a usable GBA payload. */
    fun normalize(code: String): String? = normalize(code, CheatSystem.GBA)

    fun normalize(code: String, system: CheatSystem): String? =
        (validate(code, system) as? CheatValidation.Valid)?.payload

    fun validate(code: String, system: CheatSystem): CheatValidation {
        if (code.length > MAX_CODE_CHARS) return CheatValidation.Invalid("Code text is too long.")
        if (code.any { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }) {
            return CheatValidation.Invalid("Code contains control characters.")
        }
        val words = code.lineSequence().map { it.trim() }
            .filterNot { it.startsWith("#") || it.startsWith("//") }
            .flatMap { it.split(separators) }
            .filter { it.isNotEmpty() }
            .map { it.uppercase(java.util.Locale.ROOT) }
            .toList()
        if (words.isEmpty()) return CheatValidation.Invalid("Enter at least one code.")
        val result = parse(words, system)
        if (result is CheatValidation.Valid) return result
        val other = CheatSystem.entries.firstOrNull { it != system && parse(words, it) is CheatValidation.Valid }
            ?: return result
        val formats = (parse(words, other) as CheatValidation.Valid).formats.joinToString { it.label }
        return CheatValidation.Invalid("This is a $formats code, but this is a ${system.label} game.", other)
    }

    private fun parse(words: List<String>, system: CheatSystem): CheatValidation = when (system) {
        CheatSystem.GBA -> parsePairs(words, system) { second ->
            when {
                word8.matches(second) -> CheatFormat.GBA_GAMESHARK_AR
                word4.matches(second) -> CheatFormat.GBA_CODEBREAKER
                else -> null
            }
        }
        CheatSystem.NDS -> parsePairs(words, system) { second ->
            CheatFormat.NDS_ACTION_REPLAY.takeIf { word8.matches(second) }
        }
        CheatSystem.GB_GBC -> parseGameBoy(words)
    }

    private fun parsePairs(
        words: List<String>, system: CheatSystem, formatOf: (String) -> CheatFormat?
    ): CheatValidation {
        val expected = CheatFormat.forSystem(system).joinToString(" or ") { it.syntax }
        if (words.size % 2 != 0) return CheatValidation.Invalid("Incomplete code. Expected $expected.")
        val pairs = words.chunked(2)
        if (pairs.size > MAX_CODES) return tooMany()
        val formats = linkedSetOf<CheatFormat>()
        for ((first, second) in pairs) {
            val format = formatOf(second).takeIf { word8.matches(first) }
                ?: return CheatValidation.Invalid("\"${excerpt("$first $second")}\" is not $expected.")
            formats += format
        }
        // Zero words are meaningful inside some device scripts, but alone they are a placeholder.
        if (words.all { word -> word.all { it == '0' } }) {
            return CheatValidation.Invalid("All-zero codes are placeholders.")
        }
        return CheatValidation.Valid(pairs.joinToString("\n") { it.joinToString(" ") }, formats)
    }

    private fun parseGameBoy(words: List<String>): CheatValidation {
        if (words.size > MAX_CODES) return tooMany()
        val formats = linkedSetOf<CheatFormat>()
        val lines = words.map { word ->
            when {
                word8.matches(word) -> {
                    gameSharkProblem(word)?.let { return CheatValidation.Invalid(it) }
                    formats += CheatFormat.GB_GAMESHARK
                    word
                }
                gameGenieShape.matches(word) -> {
                    gameGenieProblem(word)?.let { return CheatValidation.Invalid(it) }
                    formats += CheatFormat.GB_GAME_GENIE
                    gameGenie.matchEntire(word)!!.groupValues.drop(1).filter { it.isNotEmpty() }.joinToString("-")
                }
                else -> return CheatValidation.Invalid(
                    "\"${excerpt(word)}\" is not " +
                        CheatFormat.forSystem(CheatSystem.GB_GBC).joinToString(" or ") { it.syntax } + "."
                )
            }
        }
        if (formats.size > 1) {
            return CheatValidation.Invalid("Use separate entries for Game Genie and GameShark codes.")
        }
        return CheatValidation.Valid(lines.joinToString("\n"), formats)
    }

    /** `01VVLLHH`: type/RAM bank, value, then the little-endian address `HHLL`. GameShark writes RAM. */
    private fun gameSharkProblem(code: String): String? {
        val address = code.substring(6, 8).toInt(16) shl 8 or code.substring(4, 6).toInt(16)
        return if (address in 0xA000..0xDFFF) null
        else "GameShark address ${"%04X".format(address)} is outside cartridge/work RAM (A000-DFFF)."
    }

    /**
     * `ABC-DEF-GHI`: AB is the new byte and FCDE the address XOR F000. Game Genie patches cartridge
     * ROM (0000-7FFF), so F must be 8-F. GI holds the original byte (XOR BA, rotated left 2); every
     * GI value decodes. Public documentation does not define H, so no check digit is enforced.
     */
    private fun gameGenieProblem(code: String): String? {
        val sixth = code.filter { it != '-' }[5].digitToInt(16)
        return if (sixth >= 8) null
        else "Game Genie code patches an address outside cartridge ROM; check the sixth digit."
    }

    private fun tooMany() = CheatValidation.Invalid("Too many codes in one entry (maximum $MAX_CODES).")

    private fun excerpt(text: String) = if (text.length <= 24) text else text.take(24) + "…"
}
