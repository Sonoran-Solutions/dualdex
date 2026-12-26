package com.dualdex.chronicle

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Hard UTF-8 size bound shared by both export formats, the parser and the writers. */
const val MAX_EXPORT_BYTES = 512 * 1024

/** The document is not a valid schema v1 chronicle. */
class ChronicleFormatException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** The content does not fit in [MAX_EXPORT_BYTES] or is not encodable as UTF-8. */
class ChronicleSizeException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

/** Encodes strictly (an unpaired surrogate is an error, not a `?`) and enforces [MAX_EXPORT_BYTES]. */
internal fun encodeBounded(content: String): ByteArray {
    // Every UTF-16 unit needs at least one byte, so oversized input is refused before allocating.
    if (content.length > MAX_EXPORT_BYTES) throw ChronicleSizeException("Export exceeds $MAX_EXPORT_BYTES bytes")
    val buffer: ByteBuffer = try {
        Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(CharBuffer.wrap(content))
    } catch (e: CharacterCodingException) {
        throw ChronicleSizeException("Export is not valid UTF-8 text", e)
    }
    if (buffer.remaining() > MAX_EXPORT_BYTES) throw ChronicleSizeException("Export exceeds $MAX_EXPORT_BYTES bytes")
    return ByteArray(buffer.remaining()).also(buffer::get)
}

/** Compact RFC 8259 output; keys appear exactly in the order given. */
internal object ChronicleJsonWriter {
    fun obj(vararg fields: Pair<String, Any?>): Map<String, Any?> = linkedMapOf(*fields)

    fun write(value: Any?): String = StringBuilder().also { append(it, value) }.toString()

    private fun append(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is Boolean, is Int, is Long -> out.append(value.toString())
            is String -> appendString(out, value)
            is Map<*, *> -> {
                out.append('{')
                value.entries.forEachIndexed { index, (key, item) ->
                    if (index > 0) out.append(',')
                    appendString(out, key as String)
                    out.append(':')
                    append(out, item)
                }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    append(out, item)
                }
                out.append(']')
            }
            else -> error("Unsupported JSON value: ${value::class}")
        }
    }

    private fun appendString(out: StringBuilder, value: String) {
        out.append('"')
        for (char in value) {
            when {
                char == '"' || char == '\\' -> out.append('\\').append(char)
                char < ' ' -> out.append("\\u").append(char.code.toString(16).padStart(4, '0'))
                else -> out.append(char)
            }
        }
        out.append('"')
    }
}

/**
 * Minimal strict RFC 8259 reader: no comments, trailing commas, duplicate keys, raw control
 * characters, unpaired surrogates or trailing content. Produces `Map`, `List`, `String`, `Long`,
 * `Double`, `Boolean` and `null`.
 */
internal class ChronicleJsonReader(private val text: String) {
    private var pos = 0

    fun readDocument(): Any? {
        val value = readValue(depth = 0)
        skipWhitespace()
        if (pos != text.length) fail("unexpected content after the document")
        return value
    }

    private fun readValue(depth: Int): Any? {
        skipWhitespace()
        return when (val char = peek()) {
            '{' -> readObject(nested(depth))
            '[' -> readArray(nested(depth))
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            else -> if (char == '-' || isDigit(char)) readNumber() else fail("unexpected character")
        }
    }

    private fun nested(depth: Int): Int =
        if (depth >= MAX_DEPTH) fail("nesting exceeds $MAX_DEPTH levels") else depth + 1

    private fun readObject(depth: Int): Map<String, Any?> {
        val result = LinkedHashMap<String, Any?>()
        pos++
        skipWhitespace()
        if (peek() == '}') {
            pos++
            return result
        }
        while (true) {
            skipWhitespace()
            if (peek() != '"') fail("expected an object key")
            val key = readString()
            if (key in result) fail("duplicate key")
            skipWhitespace()
            expect(':')
            result[key] = readValue(depth)
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return result
            }
            expect(',')
        }
    }

    private fun readArray(depth: Int): List<Any?> {
        val result = ArrayList<Any?>()
        pos++
        skipWhitespace()
        if (peek() == ']') {
            pos++
            return result
        }
        while (true) {
            result += readValue(depth)
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return result
            }
            expect(',')
        }
    }

    private fun readString(): String {
        pos++
        val out = StringBuilder()
        while (true) {
            val char = peek() ?: fail("unterminated string")
            pos++
            when {
                char == '"' -> break
                char < ' ' -> fail("raw control character in string")
                char == '\\' -> out.append(readEscape())
                else -> out.append(char)
            }
        }
        var index = 0
        while (index < out.length) {
            val codePoint = out.codePointAt(index)
            if (codePoint in 0xD800..0xDFFF) fail("unpaired surrogate in string")
            index += Character.charCount(codePoint)
        }
        return out.toString()
    }

    private fun readEscape(): Char {
        val char = peek() ?: fail("unterminated escape")
        pos++
        return when (char) {
            '"', '\\', '/' -> char
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                val hex = text.substring(pos, minOf(pos + 4, text.length))
                if (hex.length != 4 || hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) {
                    fail("invalid unicode escape")
                }
                pos += 4
                hex.toInt(16).toChar()
            }
            else -> fail("invalid escape")
        }
    }

    private fun readNumber(): Any {
        val start = pos
        if (peek() == '-') pos++
        when {
            peek() == '0' -> pos++
            isDigit(peek()) -> skipDigits()
            else -> fail("invalid number")
        }
        var integral = true
        if (peek() == '.') {
            integral = false
            pos++
            skipDigits()
        }
        if (peek() == 'e' || peek() == 'E') {
            integral = false
            pos++
            if (peek() == '+' || peek() == '-') pos++
            skipDigits()
        }
        val token = text.substring(start, pos)
        return if (integral) token.toLongOrNull() ?: fail("integer out of range") else token.toDouble()
    }

    private fun skipDigits() {
        if (!isDigit(peek())) fail("invalid number")
        while (isDigit(peek())) pos++
    }

    private fun <T> readLiteral(literal: String, value: T): T {
        if (!text.startsWith(literal, pos)) fail("invalid literal")
        pos += literal.length
        return value
    }

    private fun skipWhitespace() {
        while (pos < text.length && text[pos] in " \t\r\n") pos++
    }

    private fun expect(char: Char) {
        if (peek() != char) fail("expected '$char'")
        pos++
    }

    private fun peek(): Char? = text.getOrNull(pos)

    private fun isDigit(char: Char?): Boolean = char != null && char in '0'..'9'

    private fun fail(reason: String): Nothing = throw ChronicleFormatException("Invalid JSON at offset $pos: $reason")

    companion object {
        const val MAX_DEPTH = 16
    }
}
