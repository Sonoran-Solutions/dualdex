package com.dualdex.emulator.storage

/**
 * Checks JSON from restored or stored files before `org.json` sees it. Android's `JSONTokener`
 * recurses once per nested array or object, so deep nesting ends in a `StackOverflowError`.
 *
 * One pass, no recursion. Only strict JSON punctuation is accepted outside strings: the lenient
 * extras `JSONTokener` allows (single quotes, comments, quotes inside bare words) could hide
 * brackets from this scan, and DualDex never writes them.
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
