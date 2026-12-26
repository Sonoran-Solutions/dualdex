package com.dualdex.community

import java.math.BigInteger

/**
 * Small RFC 8259 reader for untrusted manifests.
 *
 * `org.json` is not used here on purpose: Android's implementation accepts comments, single quotes,
 * unquoted text and duplicate keys, and the host-test artifact behaves differently, so a check
 * proven on the host would not hold on a device. Objects become [Map], arrays [List], integers
 * [Long] (or [BigInteger] when out of its range), other numbers [NotAnInteger], and the rest
 * String/Boolean/null.
 */
internal object StrictJson {

    class JsonException(val code: String, message: String) : Exception(message)

    /** A syntactically valid number that no manifest field accepts. */
    object NotAnInteger

    private const val MAX_NUMBER_CHARS = 32

    fun parse(text: String, maxDepth: Int): Any? {
        if (nestingDepth(text) > maxDepth) {
            throw JsonException("EXCESSIVE_NESTING", "JSON nesting exceeds $maxDepth levels")
        }
        return Parser(text).document()
    }

    /** Deepest bracket nesting outside strings. Runs first so [Parser]'s recursion is bounded. */
    private fun nestingDepth(text: String): Int {
        var depth = 0
        var deepest = 0
        var inString = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                inString && c == '\\' -> i++
                c == '"' -> inString = !inString
                inString -> Unit
                c == '{' || c == '[' -> { depth++; deepest = maxOf(deepest, depth) }
                c == '}' || c == ']' -> depth--
            }
            i++
        }
        return deepest
    }

    /** Sorted keys, no whitespace, minimal escapes: the bytes that manifest digests are taken over. */
    fun canonical(value: Any?): String = StringBuilder().also { write(value, it) }.toString()

    private fun write(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is Boolean, is Int, is Long -> out.append(value.toString())
            is String -> {
                out.append('"')
                for (c in value) {
                    if (c == '"' || c == '\\') out.append('\\')
                    out.append(c)
                }
                out.append('"')
            }
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { i, item -> if (i > 0) out.append(','); write(item, out) }
                out.append(']')
            }
            is Map<*, *> -> {
                out.append('{')
                value.keys.map { it as String }.sorted().forEachIndexed { i, key ->
                    if (i > 0) out.append(',')
                    write(key, out)
                    out.append(':')
                    write(value[key], out)
                }
                out.append('}')
            }
            else -> throw IllegalArgumentException("Not canonicalizable")
        }
    }

    private class Parser(private val text: String) {
        private var pos = 0

        fun document(): Any? {
            val value = value()
            skipWhitespace()
            if (pos != text.length) malformed("unexpected trailing content")
            return value
        }

        private fun malformed(why: String): Nothing =
            throw JsonException("MALFORMED_JSON", "Not valid JSON: $why at character $pos")

        private fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\n\r") pos++
        }

        private fun peek(): Char = if (pos < text.length) text[pos] else malformed("unexpected end")

        private fun expect(c: Char) {
            if (peek() != c) malformed("expected '$c'")
            pos++
        }

        private fun value(): Any? {
            skipWhitespace()
            return when (peek()) {
                '{' -> obj()
                '[' -> array()
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> number()
            }
        }

        private fun literal(word: String, value: Any?): Any? {
            if (!text.startsWith(word, pos)) malformed("unknown literal")
            pos += word.length
            return value
        }

        private fun obj(): Map<String, Any?> {
            expect('{')
            val out = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') { pos++; return out }
            while (true) {
                skipWhitespace()
                val key = string()
                if (key in out) throw JsonException("DUPLICATE_KEY", "An object repeats the same key")
                skipWhitespace()
                expect(':')
                out[key] = value()
                skipWhitespace()
                if (peek() == '}') { pos++; return out }
                expect(',')
            }
        }

        private fun array(): List<Any?> {
            expect('[')
            val out = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') { pos++; return out }
            while (true) {
                out.add(value())
                skipWhitespace()
                if (peek() == ']') { pos++; return out }
                expect(',')
            }
        }

        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                val c = peek()
                pos++
                when {
                    c == '"' -> return out.toString()
                    c.code < 0x20 -> malformed("raw control character in string")
                    c != '\\' -> out.append(c)
                    else -> out.append(escape())
                }
            }
        }

        private fun escape(): Char {
            val c = peek()
            pos++
            return when (c) {
                '"', '\\', '/' -> c
                'b' -> '\b'
                'f' -> '\u000C'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    val hex = if (pos + 4 <= text.length) text.substring(pos, pos + 4) else ""
                    if (hex.length != 4 || hex.any { it !in HEX }) malformed("bad unicode escape")
                    pos += 4
                    hex.toInt(16).toChar()
                }
                else -> malformed("bad escape")
            }
        }

        private fun number(): Any {
            val match = NUMBER.find(text.substring(pos, minOf(text.length, pos + MAX_NUMBER_CHARS + 1)))
                ?: malformed("unexpected character")
            if (match.value.length > MAX_NUMBER_CHARS) malformed("number too long")
            pos += match.value.length
            return if (match.groupValues[1].isEmpty()) match.value.toLongOrNull() ?: BigInteger(match.value) else NotAnInteger
        }
    }

    private const val HEX = "0123456789abcdefABCDEF"
    private val NUMBER = Regex("^-?(?:0|[1-9][0-9]*)((?:\\.[0-9]+)?(?:[eE][-+]?[0-9]+)?)")
}
