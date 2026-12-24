package com.dualdex.core.calc

import org.json.JSONException
import org.json.JSONObject

/** Outcome of one bridge calculation. Anything the contract cannot verify is a [Failure]. */
sealed class CalcBridgeResult {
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

    /** Returns why [requestJson] must not reach the engine, or `null` when it is valid. */
    fun requestError(requestJson: String): String? {
        if (requestJson.length > MAX_REQUEST_CHARS) return "Request is too large"
        val root = parseObject(requestJson) ?: return "Request is not a JSON object"
        for (side in listOf("attacker", "defender")) {
            val mon = root.optJSONObject(side) ?: return "Request has no $side"
            if (!hasText(mon, "species")) return "Request has no $side species"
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
        val min = root.opt("minDamage") as? Int
        val max = root.opt("maxDamage") as? Int
        if (min == null || max == null || min < 0 || max < min) {
            return CalcBridgeResult.Failure("Calculator returned an invalid damage range")
        }
        return CalcBridgeResult.Success(min, max, root.opt("desc") as? String ?: "", responseJson)
    }

    private fun hasText(json: JSONObject, key: String): Boolean =
        !(json.opt(key) as? String).isNullOrBlank()

    private fun parseObject(json: String): JSONObject? =
        try {
            JSONObject(json)
        } catch (_: JSONException) {
            null
        }
}
