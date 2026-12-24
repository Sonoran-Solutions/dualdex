package com.dualdex.calculator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The generic calculator path must refuse a malformed success instead of throwing or showing 0-0. */
class CalcResponseContractTest {
    private val request = DamageCalculationRequest(
        attacker = CalcPokemonInput(species = "Swampert", level = 50),
        defender = CalcPokemonInput(species = "Blaziken", level = 50),
        move = CalcMoveInput(name = "Earthquake")
    )

    private fun parse(json: String) = parseCalcResponseJson(request, json)

    private fun success(damage: String = "[10,12]", min: String = "10", max: String = "12", range: String = "[10,12]") =
        """{"success":true,"damage":$damage,"minDamage":$min,"maxDamage":$max,"range":$range}"""

    @Test
    fun wellFormedResponsesParse() {
        val parsed = parse(success())
        assertTrue(parsed.toString(), parsed.success)
        assertEquals(listOf(10, 12), parsed.range)
        assertEquals(10 to 12, parsed.minDamage to parsed.maxDamage)
        assertTrue(parse(success("[0]", "0", "0", "[0,0]")).success)
    }

    @Test
    fun malformedSuccessesFailCleanly() {
        val nulls = List(16) { "null" }.toString()
        val malformed = listOf(
            success(nulls, "null", "null", "[null,null]"), // The shipped response to level 1e308.
            success(range = "[null,12]"), success(range = "[10]"), success(range = "[]"), success(range = "null"),
            success(range = "[10,13]"), success(range = "[\"10\",12]"), success(range = "[10.5,12]"),
            success(damage = "[null]"), success(damage = "[]"), success(damage = "null"), success(damage = "[[10,12]]"),
            success(damage = "[-1,12]"), success(min = "null"), success(max = "1e308"),
            success("[12,10]", "12", "10", "[12,10]"), success("[-2]", "-2", "-2", "[-2,-2]"),
            """{"success":true}""", """{"success":true,"damage":[null]}""", "", "null", "[]", "{", "not json"
        )
        for (json in malformed) {
            val parsed = parse(json)
            assertFalse(json, parsed.success)
            assertNotNull(json, parsed.error)
        }
    }

    @Test
    fun contradictoryRollsAndBoundsFailCleanly() {
        val contradictory = listOf(
            success("[999]", "1", "2", "[1,2]"), success("[1,2]", "1", "3", "[1,3]"), success("[1,5,2]", "1", "2", "[1,2]"),
            success("[50,50]", "50", "50", "[100,101]"), success("[50,50]", "100", "100", "[100,100]"),
            success("[1,2]", "1", "2", "[3,3]"), success(List(16) { 1 }.toString(), "1", "1", "[16,16]"),
            success("[[1,2],[3,4]]", "[1,2]", "[3,4]", "[4,7]"), success("[[1,2],[3,4]]", "4", "6", "[4,6]"),
            success("[[1,2],[3,4]]", "[1,2]", "[1,2]", "[4,6]"), success("[[1,2],[null]]", "[1,2]", "[null]", "[1,2]"),
            success("[[1,2],[]]", "[1,2]", "[]", "[1,2]"), success("[[1,2],3]", "[1,2]", "3", "[4,5]"),
            success("[[-1,2],[3,4]]", "[-1,2]", "[3,4]", "[2,6]")
        )
        for (json in contradictory) {
            val parsed = parse(json)
            assertFalse(json, parsed.success)
            assertNotNull(json, parsed.error)
        }
    }

    @Test
    fun perHitResponsesParseWithoutPublishingATotal() {
        val hit = "[10,10,10,10,10,10,10,11,11,11,11,11,11,11,11,12]"
        val furyAttack = parse(success("[$hit,$hit,$hit]", hit, hit, "[30,36]"))
        assertTrue(furyAttack.toString(), furyAttack.success && furyAttack.isPerHitOnly)
        assertEquals(0 to 0, furyAttack.minDamage to furyAttack.maxDamage)

        val parentalBondSeismicToss = parse(success("[50,50]", "50", "50", "[100,100]"))
        assertTrue(parentalBondSeismicToss.success && parentalBondSeismicToss.isPerHitOnly)
        assertEquals(50 to 50, parentalBondSeismicToss.minDamage to parentalBondSeismicToss.maxDamage)

        assertFalse(parse(success()).isPerHitOnly)
        assertFalse(parse(success("[0]", "0", "0", "[0,0]")).isPerHitOnly)
    }

    @Test
    fun engineErrorsKeepTheirMessage() {
        val parsed = parse("""{"success":false,"error":"Invalid attacker level"}""")
        assertFalse(parsed.success)
        assertEquals("Invalid attacker level", parsed.error)
    }
}
