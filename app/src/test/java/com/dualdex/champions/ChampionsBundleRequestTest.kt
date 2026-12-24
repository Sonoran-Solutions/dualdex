package com.dualdex.champions

import com.dualdex.calculator.StatBlock
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChampionsBundleRequestTest {
    private val garchomp = ChampionsCombatant(
        "Garchomp", ChampionsStatSpread.StatPoints(ChampionsSpSpread(hp = 2, atk = 32, spe = 32)), "Jolly", ability = "Rough Skin"
    )
    private val incineroar = ChampionsCombatant(
        "Incineroar", ChampionsStatSpread.StatPoints(ChampionsSpSpread(hp = 32, def = 2, spd = 32)), "Careful", ability = "Intimidate"
    )

    /** Actual output of `champions_calc_bundle.js` for Garchomp's Earthquake against Incineroar (unused keys removed). */
    private val response = """
        {"success":true,"ruleset":"champions_sp",
         "damageByHit":[[138,140,140,144,144,146,150,150,152,152,156,156,158,158,162,164]],
         "minDamage":138,"maxDamage":164,
         "attacker":{"stats":{"hp":185,"atk":182,"def":115,"spa":90,"spd":105,"spe":169},"maxHP":185},
         "defender":{"stats":{"hp":202,"atk":135,"def":112,"spa":90,"spd":156,"spe":80},"maxHP":202},
         "speed":{"attacker":169,"defender":80},
         "koChance":"guaranteed 2HKO","desc":"32 Atk Garchomp Earthquake vs. 32 HP / 2 Def Incineroar","assumptions":[]}
    """.trimIndent()

    @Test
    fun `stat point request`() {
        val request = ChampionsBundleRequest(
            garchomp.copy(item = "Life Orb", boosts = StatBlock(atk = 1)),
            incineroar,
            ChampionsMove("Earthquake", hitsSingleTarget = true),
            ChampionsField(weather = "Sun", trickRoom = true, defenderSide = ChampionsSide(friendGuard = true))
        )
        val json = JSONObject(request.toJson())
        assertEquals("champions_sp", json.getString("mode"))
        val attacker = json.getJSONObject("attacker")
        assertEquals(32, attacker.getJSONObject("sps").getInt("atk"))
        assertEquals("Life Orb", attacker.getString("item"))
        assertEquals(setOf("atk", "def", "spa", "spd", "spe"), attacker.getJSONObject("boosts").keySet())
        for (key in listOf("evs", "ivs", "level", "teraType", "megaForm", "status")) assertFalse(key, attacker.has(key))
        assertTrue(json.getJSONObject("move").getBoolean("hitsSingleTarget"))
        val field = json.getJSONObject("field")
        assertEquals("Doubles", field.getString("gameType"))
        assertTrue(field.getBoolean("isTrickRoom"))
        assertTrue(field.getJSONObject("defenderSide").getBoolean("isFriendGuard"))
        assertFalse(field.getJSONObject("attackerSide").getBoolean("isFriendGuard"))
    }

    @Test
    fun `EV request`() {
        val evs = ChampionsStatSpread.EvIv(StatBlock(atk = 252, spe = 252), level = 100)
        val json = JSONObject(ChampionsBundleRequest(garchomp.copy(spread = evs), incineroar.copy(spread = evs), ChampionsMove("Earthquake")).toJson())
        assertEquals("gen9_ev", json.getString("mode"))
        val attacker = json.getJSONObject("attacker")
        assertEquals(100, attacker.getInt("level"))
        assertEquals(31, attacker.getJSONObject("ivs").getInt("spd"))
        assertFalse(attacker.has("sps"))
    }

    @Test
    fun `illegal requests cannot be built`() {
        val evs = ChampionsStatSpread.EvIv()
        for (build in listOf<() -> Any>(
            { ChampionsBundleRequest(garchomp.copy(spread = evs), incineroar, ChampionsMove("Earthquake")) },
            { garchomp.copy(ability = null) },
            { garchomp.copy(nature = "Speedy") },
            { garchomp.copy(megaForm = "Garchomp-Mega", teraType = "Steel") },
            { garchomp.copy(boosts = StatBlock(atk = 7)) },
            { garchomp.copy(boosts = StatBlock(hp = 1)) },
            { garchomp.copy(currentHp = 0) },
            { ChampionsStatSpread.EvIv(evs = StatBlock(252, 252, 252)) },
            { ChampionsStatSpread.EvIv(ivs = StatBlock(32)) }
        )) assertThrows(IllegalArgumentException::class.java) { build() }
    }

    @Test
    fun `reads a real response`() {
        val result = ChampionsBundleResponse.parse(response) as ChampionsBundleResponse.Success
        assertEquals(138 to 164, result.minDamage to result.maxDamage)
        assertEquals(16, result.damageByHit.single().size)
        assertEquals(StatBlock(185, 182, 115, 90, 105, 169), result.attackerStats)
        assertEquals(202, result.defenderMaxHp)
        assertEquals(169 to 80, result.attackerSpeed to result.defenderSpeed)
    }

    @Test
    fun `refusals and malformed responses are failures`() {
        assertEquals(ChampionsBundleResponse.Failure("Unknown move: X"), ChampionsBundleResponse.parse("""{"success":false,"error":"Unknown move: X"}"""))
        for (bad in listOf(
            null, "", "[]", "{}", "not json",
            """{"success":"true"}""",
            response.replace("138,140,", "138,"),
            response.replace("\"minDamage\":138", "\"minDamage\":137"),
            response.replace("\"maxHP\":202", "\"maxHP\":\"202\""),
            response.replace("\"ruleset\":\"champions_sp\"", "\"ruleset\":\"gen9_sv\""),
            response.replace("\"spe\":169", "\"speed\":169")
        )) assertTrue("$bad", ChampionsBundleResponse.parse(bad) is ChampionsBundleResponse.Failure)
    }
}
