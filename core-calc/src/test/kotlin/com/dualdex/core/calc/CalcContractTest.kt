package com.dualdex.core.calc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalcContractTest {
    private val validRequest =
        """{"gen":3,"attacker":{"species":"Pikachu","level":50},"defender":{"species":"Squirtle"},"move":{"name":"Thunderbolt"}}"""

    private fun failure(result: CalcBridgeResult): String {
        assertTrue("expected a failure, got $result", result is CalcBridgeResult.Failure)
        return (result as CalcBridgeResult.Failure).reason
    }

    @Test
    fun acceptsMinimalValidRequest() {
        assertNull(CalcContract.requestError(validRequest))
    }

    @Test
    fun rejectsMalformedOrIncompleteRequests() {
        mapOf(
            "" to "Request is not a JSON object",
            "[]" to "Request is not a JSON object",
            "{" to "Request is not a JSON object",
            "{}" to "Request has no attacker",
            """{"attacker":{"species":" "}}""" to "Request has no attacker species",
            """{"attacker":{"species":7}}""" to "Request has no attacker species",
            """{"attacker":{"species":"Pikachu"}}""" to "Request has no defender",
            """{"attacker":{"species":"Pikachu"},"defender":{}}""" to "Request has no defender species",
            """{"attacker":{"species":"Pikachu"},"defender":{"species":"Squirtle"}}""" to "Request has no move",
            """{"attacker":{"species":"Pikachu"},"defender":{"species":"Squirtle"},"move":{"name":null}}""" to
                "Request has no move name",
        ).forEach { (request, expected) -> assertEquals(request, expected, CalcContract.requestError(request)) }
    }

    @Test
    fun rejectsOversizedRequest() {
        val padded = validRequest + " ".repeat(CalcContract.MAX_REQUEST_CHARS)
        assertEquals("Request is too large", CalcContract.requestError(padded))
    }

    @Test
    fun rejectsInvalidNumericFields() {
        fun attacker(fields: String) = validRequest.replace("\"level\":50", fields)
        mapOf(
            validRequest.replace("\"gen\":3", "\"gen\":0") to "Request has an unsupported generation",
            validRequest.replace("\"gen\":3", "\"gen\":10") to "Request has an unsupported generation",
            validRequest.replace("\"gen\":3", "\"gen\":\"3\"") to "Request has an unsupported generation",
            validRequest.replace("\"gen\":3", "\"gen\":null") to "Request has an unsupported generation",
            attacker("\"level\":-1") to "Request has an invalid attacker level",
            attacker("\"level\":0") to "Request has an invalid attacker level",
            attacker("\"level\":101") to "Request has an invalid attacker level",
            attacker("\"level\":50.5") to "Request has an invalid attacker level",
            attacker("\"level\":4294967346") to "Request has an invalid attacker level",
            attacker("\"curHP\":-1") to "Request has an invalid attacker curHP",
            attacker("\"ivs\":{\"atk\":32}") to "Request has invalid attacker ivs",
            attacker("\"evs\":{\"atk\":-4}") to "Request has invalid attacker evs",
            attacker("\"evs\":[]") to "Request has invalid attacker evs",
            attacker("\"boosts\":{\"spa\":7}") to "Request has invalid attacker boosts",
            attacker("\"rawStats\":{\"hp\":0}") to "Request has invalid attacker rawStats",
            validRequest.replace("\"Squirtle\"", "\"Squirtle\",\"level\":-1") to "Request has an invalid defender level",
        ).forEach { (request, expected) -> assertEquals(request, expected, CalcContract.requestError(request)) }
    }

    @Test
    fun acceptsNumericFieldsAtTheirBounds() {
        listOf(
            "\"level\":1",
            "\"level\":100",
            "\"curHP\":0,\"ivs\":{\"hp\":0,\"atk\":31},\"evs\":{\"hp\":255},\"boosts\":{\"atk\":-6,\"spe\":6}",
        ).forEach { assertNull(it, CalcContract.requestError(validRequest.replace("\"level\":50", it))) }
        for (gen in listOf(1, 9)) {
            assertNull(CalcContract.requestError(validRequest.replace("\"gen\":3", "\"gen\":$gen")))
        }
    }

    @Test
    fun rejectsTrailingGarbageAndLenientJson() {
        val validResponse = """{"success":true,"minDamage":91,"maxDamage":108}"""
        listOf(" garbage", "}", "{}", ",", "\u0000", " // comment").forEach {
            assertEquals(it, "Request is not a JSON object", CalcContract.requestError(validRequest + it))
            assertEquals(it, "Calculator returned malformed JSON", failure(CalcContract.parseResponse(validResponse + it)))
        }
        listOf(
            validRequest.replace("\"gen\"", "gen"),
            validRequest.replace("\"gen\"", "'gen'"),
            validRequest.replace("\"gen\":3", "\"gen\":03"),
            validRequest.replace("\"gen\":3,", "\"gen\":3,,"),
            validRequest.replace("Pikachu", "Pika\nchu"),
            validRequest.replace("Pikachu", "\\x50ikachu"),
            validRequest.replace("Pikachu", "\\u00g0"),
        ).forEach { assertEquals(it, "Request is not a JSON object", CalcContract.requestError(it)) }
        assertNull(CalcContract.requestError(" \r\n\t$validRequest \n"))
        assertNull(CalcContract.requestError(validRequest.replace("Pikachu", "\\u0050ikachu \\\"\\\\\\/")))
        assertNull(CalcContract.requestError(validRequest.dropLast(1) + ""","x":[-0.5e+3,1E2,true,false,null,[],{}]}"""))
    }

    @Test
    fun boundsJsonNesting() {
        fun nested(depth: Int) = validRequest.dropLast(1) + ",\"x\":" + "[".repeat(depth) + "]".repeat(depth) + "}"
        assertNull(CalcContract.requestError(nested(CalcContract.MAX_JSON_DEPTH - 1)))
        assertEquals("Request is not a JSON object", CalcContract.requestError(nested(CalcContract.MAX_JSON_DEPTH)))
        assertEquals("Request is not a JSON object", CalcContract.requestError(nested(30_000)))
        val response = """{"success":true,"minDamage":1,"maxDamage":2,"x":""" + "[".repeat(100_000) + "]".repeat(100_000) + "}"
        assertEquals("Calculator returned malformed JSON", failure(CalcContract.parseResponse(response)))
    }

    @Test
    fun parsesMultiHitResponses() {
        fun total(json: String) = (CalcContract.parseResponse(json) as CalcBridgeResult.Success).let { it.minDamage..it.maxDamage }
        assertEquals(22..26, total("""{"success":true,"damage":[[11,12,13],[11,12,13]],"minDamage":[11,12,13],"maxDamage":[11,12,13],"range":[22,26]}"""))
        // Triple Axel: each hit is stronger. Parental Bond: the second hit is weaker.
        assertEquals(42..51, total("""{"success":true,"damage":[[7,9],[14,17],[21,25]],"minDamage":[7,9],"maxDamage":[21,25],"range":[42,51]}"""))
        assertEquals(148..175, total("""{"success":true,"damage":[[99,117],[49,58]],"minDamage":[99,117],"maxDamage":[49,58],"range":[148,175]}"""))
        // Parental Bond Seismic Toss: fixed damage per hit.
        assertEquals(100..100, total("""{"success":true,"damage":[50,50],"minDamage":50,"maxDamage":50,"range":[100,100]}"""))
        // H&S repeated strikes report totals and leave the lists empty.
        assertEquals(20..60, total("""{"success":true,"damage":[],"minDamage":20,"maxDamage":60,"range":[]}"""))
    }

    @Test
    fun parsesSuccessfulResponse() {
        val json = """{"success":true,"minDamage":91,"maxDamage":108,"desc":"91-108"}"""
        assertEquals(CalcBridgeResult.Success(91, 108, "91-108", json), CalcContract.parseResponse(json))
    }

    @Test
    fun surfacesEngineErrors() {
        assertEquals("bad move", failure(CalcContract.parseResponse("""{"success":false,"error":"bad move"}""")))
        assertEquals("Calculator reported an unknown error", failure(CalcContract.parseResponse("""{"success":false}""")))
        assertEquals("Calculator reported an unknown error", failure(CalcContract.parseResponse("""{"success":"true"}""")))
    }

    @Test
    fun rejectsUnusableResponses() {
        assertEquals("Calculator returned no result", failure(CalcContract.parseResponse(null)))
        assertEquals("Calculator returned malformed JSON", failure(CalcContract.parseResponse("undefined")))
        listOf(
            """{"success":true}""",
            """{"success":true,"minDamage":5}""",
            """{"success":true,"minDamage":-1,"maxDamage":5}""",
            """{"success":true,"minDamage":6,"maxDamage":5}""",
            """{"success":true,"minDamage":"1","maxDamage":5}""",
            """{"success":true,"minDamage":1.5,"maxDamage":5}""",
            """{"success":true,"minDamage":4,"maxDamage":5,"range":[4,6]}""",
            """{"success":true,"minDamage":4,"maxDamage":5,"range":[4]}""",
            """{"success":true,"damage":[50,50],"minDamage":50,"maxDamage":50,"range":[100,101]}""",
            // The bounds of one hit are not the total of a fixed multi-hit move.
            """{"success":true,"damage":[50,50],"minDamage":50,"maxDamage":50,"range":[50,50]}""",
            """{"success":true,"damage":[50,50],"minDamage":50,"maxDamage":50,"range":[]}""",
            """{"success":true,"damage":[50,50],"minDamage":50,"maxDamage":50}""",
            """{"success":true,"damage":[50,50],"minDamage":100,"maxDamage":100,"range":[100,100]}""",
            """{"success":true,"damage":["50","50"],"minDamage":50,"maxDamage":50,"range":[50,50]}""",
            """{"success":true,"damage":[[4,5],[4,5]],"minDamage":4,"maxDamage":5,"range":[4,5]}""",
            """{"success":true,"damage":[[4,5],[4,5]],"minDamage":[4,5],"maxDamage":5,"range":[8,10]}""",
            """{"success":true,"damage":[[4,5],[4,5]],"minDamage":[4,5],"maxDamage":[4,5]}""",
            """{"success":true,"damage":[[4,5],[4,5]],"minDamage":[4,5],"maxDamage":[4,5],"range":[8,11]}""",
            """{"success":true,"damage":[[4,5],[4,5]],"minDamage":[4,6],"maxDamage":[4,5],"range":[8,10]}""",
            """{"success":true,"damage":[[5,4],[5,4]],"minDamage":[5,4],"maxDamage":[5,4],"range":[8,10]}""",
            """{"success":true,"damage":[[-1,5],[4,5]],"minDamage":[-1,5],"maxDamage":[4,5],"range":[3,10]}""",
            """{"success":true,"damage":[[],[]],"minDamage":[],"maxDamage":[],"range":[0,0]}""",
            """{"success":true,"minDamage":[4,5],"maxDamage":[4,5],"range":[8,10]}""",
        ).forEach {
            assertEquals(it, "Calculator returned an invalid damage range", failure(CalcContract.parseResponse(it)))
        }
    }

    /** Host JVMs have no libdualdex_calc.so, so this exercises the real missing-library path. */
    @Test
    fun bridgeFailsClosedWithoutNativeLibrary() {
        assertFalse(QuickJsCalcBridge.isAvailable)
        assertFalse(QuickJsCalcBridge.initialize("globalThis.DualDexCalc = {}"))
        assertEquals("Calculator library is not available", failure(QuickJsCalcBridge.calculate(validRequest)))
        assertEquals("Request has no attacker", failure(QuickJsCalcBridge.calculate("{}")))
        QuickJsCalcBridge.cleanup()
    }
}
