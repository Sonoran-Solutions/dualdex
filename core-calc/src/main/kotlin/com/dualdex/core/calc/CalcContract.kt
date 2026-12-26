package com.dualdex.core.calc

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Outcome of one bridge calculation. Anything the contract cannot verify is a [Failure]. */
sealed class CalcBridgeResult {
    /** The damage bounds are totals: a multi-hit move reports the sum over all of its hits. */
    data class Success(
        val minDamage: Int,
        val maxDamage: Int,
        val description: String,
        /** The full engine response, for callers that need more than the damage range. */
        val responseJson: String,
    ) : CalcBridgeResult()

    data class Failure(val reason: String) : CalcBridgeResult()
}

/** JSON contract of `DualDexCalc.calculateDamage`, checked on both sides of the JNI call. */
object CalcContract {
    const val MAX_REQUEST_CHARS = 64 * 1024

    /** Real payloads nest about 5 levels. org.json and QuickJS both recurse, so depth is bounded first. */
    const val MAX_JSON_DEPTH = 32

    private val GENERATIONS = 1..9
    private val LEVELS = 1..100
    private val STAT_RANGES = mapOf("ivs" to 0..31, "evs" to 0..255, "boosts" to -6..6, "rawStats" to 1..Int.MAX_VALUE)

    /** `@smogon/calc` tells the rolls of one hit from a list of fixed-damage hits by this length. */
    private const val SINGLE_HIT_ROLLS = 16

    /** Returns why [requestJson] must not reach the engine, or `null` when it is valid. */
    fun requestError(requestJson: String): String? {
        if (requestJson.length > MAX_REQUEST_CHARS) return "Request is too large"
        val root = parseObject(requestJson) ?: return "Request is not a JSON object"
        if (!isIntIn(root, "gen", GENERATIONS)) return "Request has an unsupported generation"
        for (side in listOf("attacker", "defender")) {
            val mon = root.optJSONObject(side) ?: return "Request has no $side"
            if (!hasText(mon, "species")) return "Request has no $side species"
            if (!isIntIn(mon, "level", LEVELS)) return "Request has an invalid $side level"
            if (!isIntIn(mon, "curHP", 0..Int.MAX_VALUE)) return "Request has an invalid $side curHP"
            for ((key, range) in STAT_RANGES) {
                if (!mon.has(key)) continue
                val stats = mon.optJSONObject(key)
                if (stats == null || !stats.keys().asSequence().all { isIntIn(stats, it, range) }) {
                    return "Request has invalid $side $key"
                }
            }
        }
        val move = root.optJSONObject("move") ?: return "Request has no move"
        return if (hasText(move, "name")) null else "Request has no move name"
    }

    fun parseResponse(responseJson: String?): CalcBridgeResult {
        if (responseJson == null) return CalcBridgeResult.Failure("Calculator returned no result")
        val root = parseObject(responseJson)
            ?: return CalcBridgeResult.Failure("Calculator returned malformed JSON")
        if (root.opt("success") != true) {
            val reason = (root.opt("error") as? String)?.takeIf { it.isNotBlank() }
            return CalcBridgeResult.Failure(reason ?: "Calculator reported an unknown error")
        }
        val total = totalDamage(root)
            ?: return CalcBridgeResult.Failure("Calculator returned an invalid damage range")
        return CalcBridgeResult.Success(total.first, total.last, root.opt("desc") as? String ?: "", responseJson)
    }

    /**
     * Total damage bounds of a successful response, or `null` when its fields contradict each other.
     *
     * - One hit: `minDamage`/`maxDamage` are numbers, and `range`, if not empty, repeats them.
     * - Several hits: `damage` has one ascending roll list per hit, `minDamage`/`maxDamage` are the
     *   lists of the first and last hit, and `range` is the total over all hits.
     * - Several fixed-damage hits: `damage` has one number per hit, `minDamage`/`maxDamage` are the
     *   first and last of them, and both ends of `range` are their sum.
     */
    private fun totalDamage(root: JSONObject): IntRange? {
        val range = if (root.has("range")) rolls(root.opt("range")) ?: return null else emptyList()
        if (range.size != 0 && range.size != 2) return null

        val min = root.opt("minDamage")
        val max = root.opt("maxDamage")
        if (min is Int && max is Int) {
            if (min < 0 || max < min) return null
            // Checked first: the bounds of several hits are not totals, even if range repeats them.
            val perHit = root.opt("damage") as? JSONArray
            if (perHit != null && isMultiHit(perHit)) {
                val hits = rolls(perHit) ?: return null
                val total = hits.sumOf { it.toLong() }
                val consistent = hits.first() == min && hits.last() == max &&
                    range.isNotEmpty() && range.all { it.toLong() == total }
                return if (consistent) range[0]..range[1] else null
            }
            return if (range.isEmpty() || range == listOf(min, max)) min..max else null
        }

        val damage = root.opt("damage") as? JSONArray ?: return null
        val hits = (0 until damage.length()).map { index ->
            rolls(damage.opt(index))?.takeIf { it.isNotEmpty() } ?: return null
        }
        if (hits.size < 2 || range.isEmpty() || rolls(min) != hits.first() || rolls(max) != hits.last()) return null
        val consistent = range[0].toLong() == hits.sumOf { it.first().toLong() } &&
            range[1].toLong() == hits.sumOf { it.last().toLong() }
        return if (consistent) range[0]..range[1] else null
    }

    /** True when [damage] has one entry per hit instead of the rolls of a single hit. */
    private fun isMultiHit(damage: JSONArray): Boolean =
        damage.length() in 2 until SINGLE_HIT_ROLLS || (0 until damage.length()).any { damage.opt(it) is JSONArray }

    /** [value] as an ascending list of non-negative integers, or `null` when it is anything else. */
    private fun rolls(value: Any?): List<Int>? {
        val array = value as? JSONArray ?: return null
        val list = (0 until array.length()).map { array.opt(it) as? Int ?: return null }
        return list.takeIf { all -> all.all { it >= 0 } && all.zipWithNext().all { (a, b) -> a <= b } }
    }

    /** True when [key] is absent, so the engine default applies, or an integer in [range]. */
    private fun isIntIn(json: JSONObject, key: String, range: IntRange): Boolean =
        !json.has(key) || (json.opt(key) as? Int)?.let { it in range } == true

    private fun hasText(json: JSONObject, key: String): Boolean =
        !(json.opt(key) as? String).isNullOrBlank()

    private fun parseObject(json: String): JSONObject? =
        try {
            // org.json also accepts comments, unquoted text and trailing garbage; the engine does not.
            if (JsonSyntax(json, MAX_JSON_DEPTH).isValid()) JSONObject(json) else null
        } catch (_: JSONException) {
            null
        }
}
