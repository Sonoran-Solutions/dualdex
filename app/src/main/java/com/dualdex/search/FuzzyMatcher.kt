package com.dualdex.search

import java.text.Normalizer
import java.util.Locale

/** Ranked match quality, best first. Every score in one tier outranks every score in the next. */
enum class MatchTier {
    EXACT, PREFIX, WORD_BOUNDARY, SUBSTRING, SUBSEQUENCE, TYPO;

    internal val ceiling: Int get() = (values().size - ordinal) * TIER_SPAN

    internal companion object {
        const val TIER_SPAN = 1_000
    }
}

data class FuzzyMatch(val tier: MatchTier, val score: Int)

/**
 * Case-, accent- and punctuation-insensitive name matcher.
 *
 * Both sides are cut to [MAX_LENGTH] characters before any quadratic work, so one comparison is
 * bounded by `O(len(query) * len(target))` with both lengths at most 64.
 */
object FuzzyMatcher {
    const val MAX_LENGTH = 64

    private const val MIN_SUBSEQUENCE_LENGTH = 3
    private const val UNANCHORED_PENALTY = 300
    private const val INITIALS_PENALTY = 100
    private const val WORD_START_PENALTY = 200
    private const val TYPO_EDIT_PENALTY = 300

    /**
     * Player shorthand that plain initials cannot rank: one-word names ("eq") and initials shared by
     * several moves ("cc" is Close Combat before Cross Chop). Values are compact names.
     */
    private val SHORTHAND = mapOf(
        "eq" to "earthquake",
        "cc" to "closecombat",
        "sd" to "swordsdance",
        "dd" to "dragondance",
        "sr" to "stealthrock",
        "tb" to "thunderbolt",
        "ft" to "flamethrower",
        "np" to "nastyplot",
        "cm" to "calmmind"
    )

    /** Normalized text: [compact] drops separators, [wordStarts] are offsets into it. */
    class Text internal constructor(val compact: String, internal val wordStarts: IntArray) {
        internal val initials: String get() = String(CharArray(wordStarts.size) { compact[wordStarts[it]] })
    }

    /**
     * Folds case, accents and full-width forms; maps ♀/♂ to f/m; drops apostrophes and periods; and
     * treats every other non-alphanumeric character as a word separator.
     */
    fun normalize(raw: String): Text {
        val clipped = raw.trim().take(MAX_LENGTH)
        val folded = if (clipped.all { it.code < 128 }) {
            clipped.lowercase(Locale.ROOT)
        } else {
            Normalizer.normalize(clipped, Normalizer.Form.NFKD).lowercase(Locale.ROOT)
        }
        val compact = StringBuilder()
        val starts = ArrayList<Int>()
        var newWord = true
        var i = 0
        while (i < folded.length) {
            val codePoint = folded.codePointAt(i)
            if (compact.length + Character.charCount(codePoint) > MAX_LENGTH) break
            i += Character.charCount(codePoint)
            when {
                codePoint == '♀'.code || codePoint == '♂'.code -> {
                    starts += compact.length
                    compact.append(if (codePoint == '♀'.code) 'f' else 'm')
                    newWord = true
                }
                Character.isLetterOrDigit(codePoint) -> {
                    if (newWord) starts += compact.length
                    newWord = false
                    compact.appendCodePoint(codePoint)
                }
                codePoint == '\''.code || codePoint == '’'.code || codePoint == '.'.code -> Unit
                Character.getType(codePoint) == Character.NON_SPACING_MARK.toInt() -> Unit
                else -> newWord = true
            }
        }
        return Text(compact.toString(), starts.toIntArray())
    }

    fun match(query: String, target: String): FuzzyMatch? = match(normalize(query), normalize(target))

    /** Best tier for the pair, or `null`. An empty normalized query matches nothing. */
    fun match(query: Text, target: Text): FuzzyMatch? {
        val q = query.compact
        val t = target.compact
        if (q.isEmpty() || t.isEmpty()) return null
        val extra = t.length - q.length
        if (q == t) return result(MatchTier.EXACT, 0)
        if (t.startsWith(q)) return result(MatchTier.PREFIX, extra)
        wordBoundaryPenalty(q, target)?.let { return result(MatchTier.WORD_BOUNDARY, it) }
        if (t.contains(q)) return result(MatchTier.SUBSTRING, t.indexOf(q) + extra)
        subsequencePenalty(q, t)?.let { return result(MatchTier.SUBSEQUENCE, it) }
        val maxEdits = allowedEdits(q.length)
        if (maxEdits > 0) {
            val edits = editDistance(q, t, maxEdits)
            if (edits <= maxEdits) return result(MatchTier.TYPO, edits * TYPO_EDIT_PENALTY + kotlin.math.abs(extra))
        }
        return null
    }

    /**
     * Ranks [items] by score, then ascending [idOf]; non-matching items are dropped. Works for any
     * named catalogue (species, moves, items, abilities).
     */
    fun <T> rank(query: String, items: Iterable<T>, idOf: (T) -> Int, nameOf: (T) -> String): List<T> {
        val normalized = normalize(query)
        return items
            .mapNotNull { item -> match(normalized, normalize(nameOf(item)))?.let { item to it.score } }
            .sortedWith(compareByDescending<Pair<T, Int>> { it.second }.thenBy { idOf(it.first) })
            .map { it.first }
    }

    private fun result(tier: MatchTier, penalty: Int) =
        FuzzyMatch(tier, tier.ceiling - penalty.coerceIn(0, MatchTier.TIER_SPAN - 1))

    private fun wordBoundaryPenalty(q: String, target: Text): Int? {
        val t = target.compact
        if (SHORTHAND[q] == t) return 0
        if (q.length >= 2 && target.wordStarts.size >= 2) {
            val initials = target.initials
            if (initials.startsWith(q)) return INITIALS_PENALTY + (initials.length - q.length)
        }
        val start = target.wordStarts.firstOrNull { it > 0 && t.startsWith(q, it) } ?: return null
        return WORD_START_PENALTY + start + (t.length - q.length)
    }

    /**
     * Tightest in-order match. A match that skips the target's first letter must be dense, because
     * scattered letters would otherwise match most of the Pokédex.
     */
    private fun subsequencePenalty(q: String, t: String): Int? {
        if (q.length < MIN_SUBSEQUENCE_LENGTH || q.length > t.length) return null
        var best: Int? = null
        for (start in 0..t.length - q.length) {
            if (t[start] != q[0]) continue
            var qi = 1
            var ti = start + 1
            while (qi < q.length && ti < t.length) {
                if (t[ti] == q[qi]) qi++
                ti++
            }
            if (qi < q.length) break // A later start has even fewer letters left.
            val span = ti - start
            if (start > 0 && span > q.length * 3 / 2) continue
            val penalty = (if (start == 0) 0 else UNANCHORED_PENALTY) + (span - q.length) * 4 + (t.length - q.length)
            if (best == null || penalty < best) best = penalty
        }
        return best
    }

    private fun allowedEdits(length: Int): Int = when {
        length >= 7 -> 2
        length >= 4 -> 1
        else -> 0
    }

    /** Optimal string alignment distance, or `limit + 1` as soon as it must exceed [limit]. */
    internal fun editDistance(a: String, b: String, limit: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
        var beforePrevious = IntArray(b.length + 1)
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            var rowMin = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var value = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    value = minOf(value, beforePrevious[j - 2] + 1)
                }
                current[j] = value
                rowMin = minOf(rowMin, value)
            }
            // A transposition can reach back two rows, so both rows must be over the limit.
            if (rowMin > limit && previous.min() > limit) return limit + 1
            val recycled = beforePrevious
            beforePrevious = previous
            previous = current
            current = recycled
        }
        return minOf(previous[b.length], limit + 1)
    }
}
