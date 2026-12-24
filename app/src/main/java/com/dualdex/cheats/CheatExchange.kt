package com.dualdex.cheats

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

enum class CheatExchangeFormat(val extension: String) { CHT("cht"), TEXT("txt") }

/**
 * Parsed import. A non-null [error] means the file itself is malformed and nothing is importable;
 * [rejected] explains individual entries that were left out of an otherwise well-formed file.
 */
data class CheatImport(
    val entries: List<CheatItem> = emptyList(),
    val rejected: List<String> = emptyList(),
    val error: String? = null
)

/** With a non-null [error] there is no [text]: DualDex could not import the result again. */
data class CheatExport(val text: String, val exported: Int, val skipped: Int, val error: String? = null)

/**
 * Bounded import/export of user cheats as libretro `.cht` or plain text.
 *
 * Plain text is `[Name]` headers each followed by code lines; a file without headers is one entry.
 * Brackets anywhere else, an empty name or unbalanced brackets inside one make the file malformed.
 * [MAX_FILE_BYTES] counts UTF-8 bytes for files, pasted text and exports alike.
 * Imported entries are always custom and disabled, whatever the file's `enable` flags say.
 * Exports contain custom entries with valid codes only: quarantined and built-in entries would lose
 * their provenance on re-import and so are counted as skipped.
 */
object CheatExchange {
    const val MAX_FILE_BYTES = 512 * 1024
    const val MAX_ENTRIES = 500
    const val MAX_LINE_CHARS = CheatCodePayload.MAX_CODE_CHARS + 256
    const val MAX_NAME_CHARS = 120

    private val chtAssignment = Regex("\\s*cheat(?:s|\\d+_\\w+)\\s*=.*")
    private val chtEntryKey = Regex("cheat(\\d{1,6})_(\\w+)")

    private class Malformed(message: String) : Exception(message)

    /** Reads at most [MAX_FILE_BYTES]; null when larger or not UTF-8. */
    fun readBounded(input: InputStream): String? {
        val buffer = ByteArray(MAX_FILE_BYTES + 1)
        var size = 0
        while (size < buffer.size) {
            val read = input.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
        if (size > MAX_FILE_BYTES) return null
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buffer, 0, size)).toString()
        } catch (_: CharacterCodingException) {
            null
        }
    }

    fun parse(text: String, system: CheatSystem): CheatImport = try {
        if (exceedsMaxBytes(text)) throw Malformed("The text is too large (maximum ${MAX_FILE_BYTES / 1024} KiB).")
        val rawLines = text.split('\n').map { it.removeSuffix("\r") }
        rawLines.forEachIndexed { i, line ->
            if (line.length > MAX_LINE_CHARS) malformed(i, "is too long")
            if (line.any { it.isISOControl() && it != '\t' }) malformed(i, "contains control characters")
        }
        val lines = rawLines.map(CheatCodePayload::trimLine)
        val raw = if (lines.any(chtAssignment::matches)) parseCht(lines) else parseText(lines)
        if (raw.isEmpty()) throw Malformed("No cheats found.")
        validated(raw, system)
    } catch (e: Malformed) {
        CheatImport(error = e.message)
    }

    /** Every UTF-16 unit needs at least one UTF-8 byte, so huge text is refused without encoding it. */
    private fun exceedsMaxBytes(text: String): Boolean =
        text.length > MAX_FILE_BYTES || text.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES

    private class RawEntry(val name: String, val code: String, val problem: String? = null)

    private fun malformed(index: Int, problem: String): Nothing =
        throw Malformed("Line ${index + 1} $problem. Nothing was imported.")

    private fun isIgnorable(line: String): Boolean =
        line.isEmpty() || line.startsWith("#") || line.startsWith("//")

    /** [lines] are already trimmed, here and in [parseText]. */
    private fun parseCht(lines: List<String>): List<RawEntry> {
        var count: Int? = null
        val fields = HashMap<Int, MutableMap<String, String>>()
        lines.forEachIndexed { i, line ->
            if (isIgnorable(line)) return@forEachIndexed
            val split = line.indexOf('=')
            if (split < 0) malformed(i, "is not a key = value setting")
            val key = CheatCodePayload.trimLine(line.substring(0, split))
            val value = unquote(CheatCodePayload.trimLine(line.substring(split + 1)))
                ?: malformed(i, "has unbalanced quotes")
            if (key == "cheats") {
                if (count != null) malformed(i, "repeats the cheat count")
                count = value.toIntOrNull()?.takeIf { it in 0..MAX_ENTRIES }
                    ?: malformed(i, "has an invalid cheat count (maximum $MAX_ENTRIES)")
                return@forEachIndexed
            }
            val match = chtEntryKey.matchEntire(key) ?: malformed(i, "has an unknown setting")
            val field = match.groupValues[2]
            if (field == "enable" && value != "true" && value != "false") malformed(i, "has an invalid enable value")
            val entry = fields.getOrPut(match.groupValues[1].toInt()) { HashMap() }
            if (entry.put(field, value) != null) malformed(i, "repeats a setting")
        }
        val total = count ?: throw Malformed("Missing \"cheats = N\". Nothing was imported.")
        if (fields.keys.any { it >= total }) {
            throw Malformed("The file has entries beyond its declared count of $total. Nothing was imported.")
        }
        return (0 until total).map { i ->
            val entry = fields[i].orEmpty()
            RawEntry(
                name = entry["desc"].orEmpty(),
                code = entry["code"].orEmpty(),
                problem = "uses a RetroArch memory handler, not a cheat code".takeIf {
                    entry["handler"].let { it != null && it != "0" }
                }
            )
        }
    }

    private fun unquote(value: String): String? = when {
        !value.contains('"') -> value
        value.length >= 2 && value.count { it == '"' } == 2 && value.first() == '"' && value.last() == '"' ->
            value.substring(1, value.length - 1)
        else -> null
    }

    private fun parseText(lines: List<String>): List<RawEntry> {
        val entries = mutableListOf<Pair<String, StringBuilder>>()
        var sawHeader = false
        lines.forEachIndexed { i, line ->
            if (isIgnorable(line)) return@forEachIndexed
            // No code contains a bracket, so any other bracketed line is a damaged header. Reading it
            // as code would silently attach the following codes to the wrong entry.
            if (line.any { it == '[' || it == ']' }) {
                if (!line.startsWith("[") || !line.endsWith("]")) malformed(i, "has an unclosed or misplaced [name]")
                val name = line.substring(1, line.length - 1)
                if (name.isBlank()) malformed(i, "has an empty [name]")
                if (!hasBalancedBrackets(name)) malformed(i, "has unbalanced brackets in its [name]")
                if (!sawHeader && entries.isNotEmpty()) malformed(i, "starts a named entry after unnamed codes")
                sawHeader = true
                if (entries.size == MAX_ENTRIES) malformed(i, "exceeds the $MAX_ENTRIES entry limit")
                entries += name to StringBuilder()
            } else {
                if (entries.isEmpty()) entries += "" to StringBuilder()
                entries.last().second.append(line).append('\n')
            }
        }
        return entries.map { (name, code) -> RawEntry(name, code.toString().trimEnd()) }
    }

    private fun hasBalancedBrackets(name: String): Boolean {
        var depth = 0
        for (c in name) {
            if (c == '[') depth++
            if (c == ']' && --depth < 0) return false
        }
        return depth == 0
    }

    private fun validated(raw: List<RawEntry>, system: CheatSystem): CheatImport {
        val entries = mutableListOf<CheatItem>()
        val rejected = mutableListOf<String>()
        raw.forEachIndexed { i, entry ->
            val name = cleanName(entry.name).ifEmpty { "Imported cheat ${i + 1}" }
            if (entry.problem != null) {
                rejected += "$name: ${entry.problem}"
                return@forEachIndexed
            }
            when (val result = CheatCodePayload.validate(entry.code, system)) {
                is CheatValidation.Valid ->
                    entries += CheatItem(name = name, code = result.payload, enabled = false, isPreset = false)
                is CheatValidation.Invalid -> rejected += "$name: ${result.reason}"
            }
        }
        return CheatImport(entries, rejected)
    }

    fun export(cheats: List<CheatItem>, system: CheatSystem, format: CheatExchangeFormat): CheatExport {
        val valid = cheats.filter { !it.isPreset && it.disabledReason == null }.mapNotNull { cheat ->
            CheatCodePayload.normalize(cheat.code, system)?.let { cheat to it }
        }
        val skipped = cheats.size - valid.size
        if (valid.size > MAX_ENTRIES) {
            return CheatExport("", 0, skipped, "Too many cheats to export: ${valid.size}, but a file can hold " +
                "$MAX_ENTRIES. Delete some cheats, then export again.")
        }
        val names = valid.mapIndexed { i, (cheat, _) -> cleanName(cheat.name).ifEmpty { "Cheat ${i + 1}" } }
        val text = buildString {
            when (format) {
                CheatExchangeFormat.CHT -> {
                    append("cheats = ").append(valid.size).append('\n')
                    valid.forEachIndexed { i, (cheat, payload) ->
                        append("\ncheat${i}_desc = \"${names[i]}\"\n")
                        append("cheat${i}_code = \"${payload.replace(' ', '+').replace('\n', '+')}\"\n")
                        append("cheat${i}_enable = ${cheat.enabled}\n")
                    }
                }
                CheatExchangeFormat.TEXT -> valid.forEachIndexed { i, (_, payload) ->
                    val name = names[i].let {
                        if (hasBalancedBrackets(it)) it else it.replace('[', '(').replace(']', ')')
                    }
                    if (i > 0) append('\n')
                    append("[$name]\n").append(payload).append('\n')
                }
            }
        }
        if (exceedsMaxBytes(text)) {
            return CheatExport("", 0, skipped, "These cheats are too large to export: a file can hold " +
                "${MAX_FILE_BYTES / 1024} KiB. Delete or shorten some cheats, then export again.")
        }
        return CheatExport(text, valid.size, skipped)
    }

    /** One bounded line without quotes, which `.cht` cannot escape. */
    private fun cleanName(name: String): String =
        name.map { if (it.isISOControl()) ' ' else if (it == '"') '\'' else it }
            .joinToString("").trim().take(MAX_NAME_CHARS).trim()
}
