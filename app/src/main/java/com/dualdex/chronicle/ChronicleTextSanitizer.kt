package com.dualdex.chronicle

/**
 * Makes ROM-, save- and user-controlled text (nicknames, area names, profile titles) safe to store
 * and export. [singleLine] is idempotent, so the strict JSON parser can reject any string that is
 * not already in sanitized form.
 */
object ChronicleTextSanitizer {
    /** Upper bound on one exported text field, in Unicode code points. */
    const val MAX_FIELD_CODE_POINTS = 64

    private const val ELLIPSIS = "…"
    private const val MARKDOWN_STRUCTURAL = "\\|`*_[]<>#~&"
    private val WWW_PREFIX = Regex("(www)\\.", RegexOption.IGNORE_CASE)
    private val WINDOWS_DRIVE = Regex("^[A-Za-z]:[\\\\/]")
    private val ENCODED_SEPARATOR = Regex("%2F|%3A|%5C", RegexOption.IGNORE_CASE)

    /**
     * One printable line: line breaks and whitespace runs collapse to a single space; control,
     * invisible (bidi, zero-width, joiner, filler) and unpaired-surrogate characters are removed; the
     * result is trimmed and capped at [MAX_FIELD_CODE_POINTS]. Returns [fallback] when nothing is left.
     */
    fun singleLine(raw: String?, fallback: String = ""): String {
        val out = StringBuilder()
        var pendingSpace = false
        var index = 0
        val text = raw.orEmpty()
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            when {
                isLineBreakOrSpace(codePoint) -> pendingSpace = out.isNotEmpty()
                isUnsafe(codePoint) -> Unit
                else -> {
                    if (pendingSpace) out.append(' ')
                    pendingSpace = false
                    out.appendCodePoint(codePoint)
                }
            }
        }
        if (out.isEmpty()) return fallback
        if (out.codePointCount(0, out.length) <= MAX_FIELD_CODE_POINTS) return out.toString()
        val end = out.offsetByCodePoints(0, MAX_FIELD_CODE_POINTS - 1)
        return out.substring(0, end).trimEnd() + ELLIPSIS
    }

    /** [singleLine] for a game title, reduced to its last component when it is a path or URI. */
    fun profileTitle(raw: String?, fallback: String): String {
        val line = raw.orEmpty().trim()
        val isPath = line.startsWith("/") || line.startsWith("~/") || line.startsWith("\\\\") ||
            "://" in line || WINDOWS_DRIVE.containsMatchIn(line)
        val name = if (isPath) {
            line.replace(ENCODED_SEPARATOR, "/").replace('\\', '/').trimEnd('/').substringAfterLast('/')
        } else {
            line
        }
        return singleLine(name, fallback)
    }

    /**
     * Backslash-escapes Markdown structure so [text] stays literal in table cells and inline spans.
     *
     * Renderers look for GFM autolinks (`https://`, `www.`, e-mail addresses) after they have
     * resolved escapes and entities, so escaping cannot stop them. The one character that such a link
     * needs is therefore replaced by its visible full-width form.
     */
    fun escapeMarkdown(text: String): String = buildString(text.length + 8) {
        val unlinked = text.replace("://", "：//").replace(WWW_PREFIX, "$1．").replace('@', '＠')
        for (char in unlinked) {
            if (char in MARKDOWN_STRUCTURAL) append('\\')
            append(char)
        }
    }

    private fun isLineBreakOrSpace(codePoint: Int): Boolean =
        codePoint in 0x09..0x0D || codePoint == 0x85 || codePoint == 0x2028 || codePoint == 0x2029 ||
            Character.isSpaceChar(codePoint)

    private fun isUnsafe(codePoint: Int): Boolean =
        when (Character.getType(codePoint).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.SURROGATE -> true
            else -> isInvisible(codePoint)
        }

    /** Characters outside the Unicode categories above that still render as nothing or as a blank. */
    private fun isInvisible(codePoint: Int): Boolean =
        codePoint == 0x034F || codePoint == 0x115F || codePoint == 0x1160 || // combining joiner, Hangul fillers
            codePoint == 0x3164 || codePoint == 0xFFA0 || codePoint == 0x2800 || // more fillers, blank Braille
            codePoint == 0x17B4 || codePoint == 0x17B5 || codePoint in 0x180B..0x180F ||
            codePoint in 0x2060..0x206F || codePoint in 0xFE00..0xFE0F || // reserved, variation selectors
            codePoint in 0xE0000..0xE0FFF
}
