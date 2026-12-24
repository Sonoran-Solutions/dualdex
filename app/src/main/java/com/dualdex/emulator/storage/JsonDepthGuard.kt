package com.dualdex.emulator.storage

/**
 * Checks JSON from restored or stored files before `org.json` sees it. Android's `JSONTokener`
 * recurses once per nested array or object, so deep nesting ends in a `StackOverflowError`.
 *
 * One pass, no recursion. Only strict JSON punctuation is accepted outside strings: the lenient
 * extras `JSONTokener` allows (single quotes, comments, quotes inside bare words) could hide
 * brackets from this scan, and DualDex never writes them.
 *
 * [isSafe] only makes parsing safe, so a damaged local file still opens. Data that enters a backup
 * or arrives from one must pass [isStrict].
 */
object JsonDepthGuard {
    /** DualDex's own files nest at most three levels. */
    const val MAX_DEPTH = 32

    /** False when [json] nests deeper than [maxDepth], is unbalanced, or is not strict JSON punctuation. */
    fun isSafe(json: String, maxDepth: Int = MAX_DEPTH): Boolean {
        var depth = 0
        var index = 0
        var previous = ' '
        while (index < json.length) {
            val c = json[index]
            when (c) {
                '"' -> {
                    if (isBareWord(previous)) return false
                    index = endOfString(json, index)
                    if (index < 0) return false
                }
                '{', '[' -> if (++depth > maxDepth) return false
                '}', ']' -> if (--depth < 0) return false
                ' ', '\t', '\n', '\r', ',', ':' -> Unit
                else -> if (!isBareWord(c)) return false
            }
            previous = c
            index++
        }
        return depth == 0
    }

    /**
     * Whether [json] is exactly one RFC 8259 value nested at most [maxDepth] deep. `JSONTokener` also
     * accepts unquoted or single-quoted names and strings, comments, `;` and `=` as separators,
     * trailing commas, odd number formats and anything after the first value.
     */
    fun isStrict(json: String, maxDepth: Int = MAX_DEPTH): Boolean = StrictScanner(json, maxDepth).isDocument()

    /** Recursive, but never deeper than [maxDepth]. Every step also skips the whitespace after what it read. */
    private class StrictScanner(private val json: String, private val maxDepth: Int) {
        private var index = 0

        fun isDocument(): Boolean {
            skipSpace()
            return value(0) && index == json.length
        }

        private fun value(depth: Int): Boolean = when (json.getOrNull(index)) {
            '{' -> depth < maxDepth && items('{', '}') { string() && take(':') && value(depth + 1) }
            '[' -> depth < maxDepth && items('[', ']') { value(depth + 1) }
            '"' -> string()
            else -> literal()
        }

        private inline fun items(open: Char, close: Char, item: () -> Boolean): Boolean {
            take(open)
            if (take(close)) return true
            do { if (!item()) return false } while (take(','))
            return take(close)
        }

        private fun string(): Boolean {
            if (json.getOrNull(index) != '"') return false
            index++
            while (index < json.length) {
                when (val c = json[index++]) {
                    '"' -> return true.also { skipSpace() }
                    '\\' -> when (json.getOrNull(index++)) {
                        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                        'u' -> {
                            if (index + 4 > json.length || (index until index + 4).any { !isHexDigit(json[it]) }) return false
                            index += 4
                        }
                        else -> return false
                    }
                    else -> if (c < ' ') return false
                }
            }
            return false
        }

        private fun literal(): Boolean {
            val start = index
            while (index < json.length && isBareWord(json[index])) index++
            val word = json.substring(start, index)
            skipSpace()
            return word == "true" || word == "false" || word == "null" || NUMBER.matches(word)
        }

        private fun take(c: Char): Boolean {
            if (json.getOrNull(index) != c) return false
            index++
            skipSpace()
            return true
        }

        private fun skipSpace() {
            while (index < json.length && json[index] in " \t\n\r") index++
        }
    }

    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    private fun isHexDigit(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    /** Index of the closing quote of the string opening at [start], or -1. */
    private fun endOfString(json: String, start: Int): Int {
        var index = start + 1
        while (index < json.length) {
            when (json[index]) {
                '\\' -> index++
                '"' -> return index
            }
            index++
        }
        return -1
    }

    /** Characters of numbers, `true`, `false` and `null`. */
    private fun isBareWord(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '+' || c == '.'
}
