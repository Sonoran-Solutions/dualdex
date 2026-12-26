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

    private val presentation = CalcResultPresentation("HEADLINE", isVerified = false, support = CalcSupport.ESTIMATED)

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

    /** Whole Calc result for the shipped bundle's own responses, level 50 against Swampert. */
    @Test
    fun calcResultForPerHitResponsesShowsNoTotalOrKoEstimate() {
        val furyHit = "[10,10,10,10,10,10,10,11,11,11,11,11,11,11,11,12]"
        val furyAttack = """{"success":true,"damage":[$furyHit,$furyHit,$furyHit],"minDamage":$furyHit,"maxDamage":$furyHit,
            "range":[30,36],"desc":"0 Atk Fearow Fury Attack (3 hits) vs. 0 HP / 0 Def Swampert: 30-36 (17.1 - 20.5%) -- possible 5HKO",
            "moveName":"Fury Attack","moveCategory":"Physical","moveType":"Normal","movePower":15,"attackerName":"Fearow",
            "defenderName":"Swampert","defenderMaxHP":175,"koChanceText":"possible 5HKO","effectiveness":1}"""
        val kickHit = "[7,7,7,7,8,8,8,8,8,8,8,8,8,8,8,9]"
        val tripleKick = """{"success":true,"damage":[$kickHit,$kickHit,$kickHit],"minDamage":$kickHit,"maxDamage":$kickHit,
            "range":[21,27],"desc":"0 Atk Hitmontop Triple Kick (60 BP) (3 hits) vs. 0 HP / 0 Def Swampert: 21-27 (12 - 15.4%) -- possible 7HKO",
            "moveName":"Triple Kick","moveCategory":"Physical","moveType":"Fighting","movePower":10,"attackerName":"Hitmontop",
            "defenderName":"Swampert","defenderMaxHP":175,"koChanceText":"possible 7HKO","effectiveness":1}"""

        assertEquals(
            "HEADLINE\n\nMulti-hit total damage is not modelled for Fury Attack\n\nDamage Range: N/A\n" +
                "Move: Fury Attack (Normal Physical, 15 Power)\nDefender Max HP: 175 HP",
            presentation.resultText(parse(furyAttack))
        )
        assertEquals(
            "HEADLINE\n\nMulti-hit total damage is not modelled for Triple Kick [Critical Hit!] [Reflect]\n\nDamage Range: N/A\n" +
                "Move: Triple Kick (Fighting Physical, 10 Power)\nDefender Max HP: 175 HP",
            presentation.resultText(parse(tripleKick), isCrit = true, fieldSuffix = " [Reflect]")
        )
        for (json in listOf(furyAttack, tripleKick)) {
            val response = parse(json)
            assertTrue(response.toString(), response.isPerHitOnly && response.koChanceText.isNotBlank())
            val text = presentation.resultText(response)
            for (fabricated in response.range.map { it.toString() } + listOf("HKO", "KO Chance", "Rolls", "%", "3 hits")) {
                assertFalse("$fabricated in $text", text.contains(fabricated))
            }
        }
    }

    @Test
    fun calcResultForSingleHitKeepsDescriptionRangeRollsAndKoEstimate() {
        val response = DamageCalculationResponse(
            success = true, damageScope = "Scope", minDamage = 10, maxDamage = 12, range = listOf(10, 12), damageRolls = listOf(10, 12), desc = "A vs. B: 10-12",
            moveName = "Tackle", moveCategory = "Physical", moveType = "Normal", movePower = 35, defenderMaxHP = 40,
            koChanceText = "guaranteed 4HKO"
        )
        assertEquals(
            "HEADLINE\n\nScope\nA vs. B: 10-12 [Critical Hit!] [Weather: Rain]\n\nDamage Range: 10 - 12 HP\n" +
                "Move: Tackle (Normal Physical, 35 Power)\nDefender Max HP: 40 HP\nKO Chance: guaranteed 4HKO\n\n" +
                "Damage Rolls (2): [10, 12]",
            presentation.resultText(response, isCrit = true, fieldSuffix = " [Weather: Rain]")
        )
        val repeated = response.copy(
            damageScope = null, range = emptyList(), koChanceText = "",
            repeatedStrike = RepeatedStrikeResult(listOf(2), listOf(5, 6), listOf(RepeatedStrikeTotal(2, 10, 12, 2, 2)), listOf("one", "two"))
        )
        assertEquals(
            "HEADLINE\n\nA vs. B: 10-12\n\nFirst strike: 5–6 HP\nTotal HP loss: 10–12\nNominal hits: 2 · 2 executed hits\none; two\n" +
                "Move: Tackle (Normal Physical, 35 Power)\nDefender Max HP: 40 HP\n\nFirst-strike rolls (2): [5, 6]",
            presentation.resultText(repeated)
        )
    }

    @Test
    fun engineErrorsKeepTheirMessage() {
        val parsed = parse("""{"success":false,"error":"Invalid attacker level"}""")
        assertFalse(parsed.success)
        assertEquals("Invalid attacker level", parsed.error)
    }
}
