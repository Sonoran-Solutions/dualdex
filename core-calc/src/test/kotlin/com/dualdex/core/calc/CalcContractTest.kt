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
