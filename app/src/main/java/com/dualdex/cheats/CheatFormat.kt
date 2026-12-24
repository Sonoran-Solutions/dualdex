package com.dualdex.cheats

import com.dualdex.system.SystemId
import java.util.Locale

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
 * Whole-line `#` and `//` comments are ignored. Spaces, tabs, `+` and `:` separate words within a
 * line. A GBA or NDS word pair must be complete on its line: two single-word lines are two Game Boy
 * codes, never one pair. Canonical output is uppercase, one code per line, which the mGBA libretro
 * splitter accepts on GBA and GB.
 */
object CheatCodePayload {
    const val MAX_CODE_CHARS = 16 * 1024
    const val MAX_CODES = 512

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
        val raw = wordLines(code)
        if (raw.isEmpty()) return CheatValidation.Invalid("Enter at least one code.")
        // Before changing case: uppercasing can turn a single non-ASCII character into hex digits.
        raw.flatten().firstOrNull { word -> !word.all { it.isAsciiHexDigit() || it == '-' } }?.let {
            return CheatValidation.Invalid("\"${excerpt(it)}\" is not ${expected(system)}.")
        }
        val lines = raw.map { line -> line.map { it.uppercase(Locale.ROOT) } }
        val result = parse(lines, system)
        if (result is CheatValidation.Valid) return result
        val other = CheatSystem.entries.firstOrNull { it != system && parse(lines, it) is CheatValidation.Valid }
            ?: return result
        val formats = (parse(lines, other) as CheatValidation.Valid).formats.joinToString { it.label }
        return CheatValidation.Invalid("This is a $formats code, but this is a ${system.label} game.", other)
    }

    /** What import drops around a line. [validate] stays stricter: these never separate or pad words. */
    private fun isPadding(c: Char): Boolean = c.isWhitespace() || c == '\uFEFF'

    /** The only trimming import may apply to a line, so that [comparisonKey] can always undo it. */
    internal fun trimLine(line: String): String = line.trim(::isPadding)

    /**
     * Identity of [code]'s content regardless of case, separators, line breaks, comments, Game Genie
     * dashes and anything [trimLine] removes. Also defined for malformed text, so that a quarantined
     * entry can be recognized. Never evidence that a code is valid.
     */
    internal fun comparisonKey(code: String): String = wordLines(
        code.map { if (isPadding(it) && it != '\n' && it != '\r') ' ' else it }.joinToString("")
    ).flatten()
        .map { it.replace("-", "").uppercase(Locale.ROOT) }.filter { it.isNotEmpty() }.joinToString(" ")

    /** The words of each line that has any. */
    private fun wordLines(code: String): List<List<String>> = code.lineSequence()
        .filterNot { line -> line.trimStart().let { it.startsWith("#") || it.startsWith("//") } }
        .map { line -> line.split(' ', '\t', '+', ':').filter { it.isNotEmpty() } }
        .filter { it.isNotEmpty() }
        .toList()

    private fun expected(system: CheatSystem) =
        CheatFormat.forSystem(system).joinToString(" or ") { it.syntax }

    private fun parse(lines: List<List<String>>, system: CheatSystem): CheatValidation = when (system) {
        CheatSystem.GBA -> parsePairs(lines, system) { second ->
            when {
                word8.matches(second) -> CheatFormat.GBA_GAMESHARK_AR
                word4.matches(second) -> CheatFormat.GBA_CODEBREAKER
                else -> null
            }
        }
        CheatSystem.NDS -> parsePairs(lines, system) { second ->
            CheatFormat.NDS_ACTION_REPLAY.takeIf { word8.matches(second) }
        }
        CheatSystem.GB_GBC -> parseGameBoy(lines.flatten())
    }

    private fun parsePairs(
        lines: List<List<String>>, system: CheatSystem, formatOf: (String) -> CheatFormat?
    ): CheatValidation {
        val expected = expected(system)
        lines.firstOrNull { it.size % 2 != 0 }?.let {
            return CheatValidation.Invalid(
                "Incomplete code \"${excerpt(it.joinToString(" "))}\". Expected $expected on one line."
            )
        }
        val pairs = lines.flatMap { it.chunked(2) }
        if (pairs.size > MAX_CODES) return tooMany()
        val formats = linkedSetOf<CheatFormat>()
        for ((first, second) in pairs) {
            val format = formatOf(second).takeIf { word8.matches(first) }
                ?: return CheatValidation.Invalid("\"${excerpt("$first $second")}\" is not $expected.")
            formats += format
        }
        // Zero words are meaningful inside some device scripts, but alone they are a placeholder.
        if (pairs.all { pair -> pair.all { word -> word.all { it == '0' } } }) {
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
                    "\"${excerpt(word)}\" is not ${expected(CheatSystem.GB_GBC)}."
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
