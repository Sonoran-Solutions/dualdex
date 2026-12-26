package com.dualdex.core.calc

/** RFC 8259 syntax check of one complete document, nested at most [maxDepth] levels deep. */
internal class JsonSyntax(private val text: String, private val maxDepth: Int) {
    private var at = 0

    fun isValid(): Boolean = value(0) && at == text.length

    /** Consumes one value and the whitespace around it. */
    private fun value(depth: Int): Boolean {
        skipWhitespace()
        val ok = when (text.getOrNull(at)) {
            '{' -> depth < maxDepth && members('}') { key() && value(depth + 1) }
            '[' -> depth < maxDepth && members(']') { value(depth + 1) }
            '"' -> string()
            't' -> literal("true")
            'f' -> literal("false")
            'n' -> literal("null")
            else -> number()
        }
        skipWhitespace()
        return ok
    }

    private inline fun members(close: Char, member: () -> Boolean): Boolean {
        at++
        skipWhitespace()
        if (take(close)) return true
        while (member()) {
            if (take(close)) return true
            if (!take(',')) return false
        }
        return false
    }

    private fun key(): Boolean {
        skipWhitespace()
        if (!string()) return false
        skipWhitespace()
        return take(':')
    }

    private fun string(): Boolean {
        if (!take('"')) return false
        while (at < text.length) {
            val c = text[at++]
            when {
                c == '"' -> return true
                c < ' ' -> return false
                c == '\\' -> if (!escape()) return false
            }
        }
        return false
    }

    private fun escape(): Boolean {
        val c = text.getOrNull(at++) ?: return false
        if (c != 'u') return c in "\"\\/bfnrt"
        repeat(4) {
            val digit = text.getOrNull(at++) ?: return false
            if (digit !in '0'..'9' && digit !in 'a'..'f' && digit !in 'A'..'F') return false
        }
        return true
    }

    private fun number(): Boolean {
        take('-')
        if (!take('0') && !digits()) return false
        if (take('.') && !digits()) return false
        if (take('e') || take('E')) {
            if (!take('+')) take('-')
            return digits()
        }
        return true
    }

    private fun digits(): Boolean {
        val start = at
        while (at < text.length && text[at] in '0'..'9') at++
        return at > start
    }

    private fun literal(word: String): Boolean = text.startsWith(word, at).also { if (it) at += word.length }

    private fun take(c: Char): Boolean = (text.getOrNull(at) == c).also { if (it) at++ }

    private fun skipWhitespace() {
        while (at < text.length && text[at] in " \t\r\n") at++
    }
}
