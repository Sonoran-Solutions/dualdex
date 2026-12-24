package com.dualdex.tactics

import com.dualdex.battle.BattleDamageCalculator
import com.dualdex.battle.BattlePresentationBuilder
import com.dualdex.battle.StatStages
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcResultPresentation
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.StatBlock
import com.dualdex.calculator.buildCalcRequestJson
import com.dualdex.calculator.parseCalcResponseJson
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.romhack.RomHackProfile
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Calculator JSON to KO odds, through the same parser and factories the Battle and Calc screens use. */
class KoPlannerAttackTest {

    private val pack = Gen3VanillaDataPack

    /** ROLLS_MACHAMP_ROCK_SLIDE_SINGLES in native/tests/test_js_calc.c. */
    private val rockSlide = listOf(51, 51, 52, 52, 53, 54, 54, 55, 55, 56, 57, 57, 58, 58, 59, 60)

    private fun request(move: String) =
        DamageCalculationRequest(attacker = CalcPokemonInput("Machamp"), defender = CalcPokemonInput("Snorlax"), move = CalcMoveInput(move))

    private fun json(move: String, damage: String?, min: Int, max: Int): String =
        """{"success":true,${damage?.let { "\"damage\":$it," }.orEmpty()}"minDamage":$min,"maxDamage":$max,"range":[$min,$max],""" +
            """"desc":"","moveName":"$move","moveCategory":"Physical","moveType":"Rock","movePower":75,"defenderMaxHP":235,"koChanceText":""}"""

    private fun response(move: String = "Rock Slide", damage: String? = rockSlide.toString(), min: Int = 51, max: Int = 60) =
        parseCalcResponseJson(request(move), json(move, damage, min, max))

    private fun plan(attack: KoPlannerAttack, hp: Int, crit: CritModel? = null) =
        (MultiTurnKoPlanner.plan(attack.rolls, hp, hp, crit = crit) as KoPlanOutcome.Planned).plan

    private fun assertRockSlideOdds(attack: KoPlannerAttack) {
        assertEquals(rockSlide, attack.rolls)
        assertEquals(0.0625, plan(attack, 60).ohko.toDouble(), 0.0)
        assertEquals(0.00390625, plan(attack, 120).twoHitKo.toDouble(), 0.0)
        assertEquals(0.004272, plan(attack, 235).fourHitKo.toDouble(), 0.000001)
    }

    @Test
    fun `calc screen plans with all sixteen engine rolls`() {
        val response = response()
        assertEquals(listOf(51, 60), response.range)
        assertRockSlideOdds(KoPlannerAttack.of(response, "Rock Slide", pack)!!)
        assertEquals("Rock Slide: 6.3% chance to OHKO (guaranteed 2HKO)\nKO by end of turn: T1 6.3% · T2 100.0% · T3 100.0% · T4 100.0%",
            KoPlannerAttack.of(response, "Rock Slide", pack)!!.describe(60, 60, TurnResidualConfig()))
    }

    @Test
    fun `the shipped calculator bundle feeds the planner its full distribution`() {
        val spread = StatBlock(31, 31, 31, 31, 31, 31)
        fun mon(species: String) = CalcPokemonInput(species, nature = "Hardy", ivs = spread, evs = StatBlock())
        fun engine(critical: Boolean): DamageCalculationResponse {
            val request = DamageCalculationRequest(
                attacker = mon("Machamp"), defender = mon("Snorlax"), move = CalcMoveInput("Rock Slide", isCrit = critical)
            )
            val root = generateSequence(File("").absoluteFile, File::getParentFile).first { File(it, "tools/calc-bundler").isDirectory }
            val process = ProcessBuilder("node", File(root, "tools/calc-bundler/run_production_request.js").path,
                File(root, "app/src/main/assets/calc_bundle.js").path).redirectErrorStream(true).start()
            process.outputStream.use { it.write(buildCalcRequestJson(request).toByteArray()) }
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.waitFor())
            return parseCalcResponseJson(request, output)
        }
        assertRockSlideOdds(KoPlannerAttack.of(engine(critical = false), "Rock Slide", pack)!!)
        val crits = engine(critical = true).exactRolls
        assertEquals(16, crits.size)
        assertTrue("$crits", crits.first() > rockSlide.last() && crits.distinct().size > 2)
    }

    @Test
    fun `battle tiles plan with all sixteen engine rolls`() {
        val tile = BattlePresentationBuilder.build(
            moveInfo = pack.getMoveByName("Rock Slide")!!, currentPp = 10, attacker = mon(68), defender = mon(143),
            profile = RomHackProfile.DEFAULT_FIRERED, attackerStages = StatStages(), defenderStages = StatStages(),
            calculator = BattleDamageCalculator { parseCalcResponseJson(it, json("Rock Slide", rockSlide.toString(), 51, 60)) }
        )
        assertRockSlideOdds(KoPlannerAttack.of(tile, pack)!!)
    }

    @Test
    fun `critical rolls keep their whole distribution`() {
        // Doubled rolls are 102..120, and only the 120 KOs from 120 HP: 1/16 * 1/16 on turn one.
        val crits = response(damage = rockSlide.map { it * 2 }.toString(), min = 102, max = 120).exactRolls
        assertEquals(16, crits.size)
        val attack = KoPlannerAttack.of(response(), "Rock Slide", pack)!!
        assertEquals(1.0 / 256, plan(attack, 120, CritModel(crits, 1, 16)).ohko.toDouble(), 0.0)
    }

    @Test
    fun `one sixteen and other roll counts are parsed and labelled`() {
        assertEquals(listOf(50), response(damage = "50", min = 50, max = 50).exactRolls)
        assertEquals("Damage Rolls (1): [50]", CalcResultPresentation.rollsLine(response(damage = "[50]", min = 50, max = 50)))
        assertTrue(CalcResultPresentation.rollsLine(response()).startsWith("Damage Rolls (16): [51, 51, 52,"))
        assertTrue(CalcResultPresentation.rollsLine(response(damage = (1..39).toList().toString(), min = 1, max = 39))
            .startsWith("Damage Rolls (39): "))
        // A per-hit matrix is not a single-hit distribution.
        val matrix = response("Double Kick", "[$rockSlide,$rockSlide]", 102, 120)
        assertTrue(matrix.success && matrix.damageRolls.isEmpty())
        assertEquals("Damage Rolls: only the total is known, 102 to 120", CalcResultPresentation.rollsLine(matrix))
    }

    @Test
    fun `bare endpoints are shown but never weighted as rolls`() {
        val endpoints = response(damage = null)
        assertEquals(listOf(51, 60), endpoints.damageRolls)
        assertTrue(endpoints.exactRolls.isEmpty())
        assertNull(KoPlannerAttack.of(endpoints, "Rock Slide", pack))
        // Equal endpoints leave no doubt about the roll.
        assertEquals(listOf(50, 50), response(damage = null, min = 50, max = 50).exactRolls)
    }

    private fun attack(move: String, pack: GameDataPack = this.pack) =
        KoPlannerAttack.of(response(move, "[50]", 50, 50), move, pack)!!

    @Test
    fun `moves whose next hit differs get no multi-turn plan`() {
        val withheld = "Single-turn preview only · move damage varies or is non-repeatable across turns"
        for (move in listOf("Super Fang", "False Swipe", "Fake Out", "Overheat", "Eruption", "Hyper Beam", "Solar Beam",
            "Explosion", "Self-Destruct", "Rollout", "Focus Punch", "Superpower", "Future Sight", "Fissure", "Beat Up")) {
            assertEquals("$move: $withheld", attack(move).describe(100, 100, TurnResidualConfig()))
        }
        for (move in listOf("Super Fang", "False Swipe", "Fake Out", "Overheat", "Eruption", "Draco Meteor", "Hammer Arm",
            "V-create", "Brine", "Phantom Force", "Knock Off", "Last Resort", "Hold Back", "Double Kick")) {
            assertFalse(move, attack(move, HeartAndSoul205DataPack).repeatable)
        }
    }

    @Test
    fun `ordinary attacks stay plannable`() {
        for (move in listOf("Rock Slide", "Surf", "Seismic Toss", "Earthquake", "Double-Edge", "Giga Drain")) {
            assertEquals(move, "guaranteed 2HKO", plan(attack(move), 100).summary)
        }
        for (move in listOf("Surf", "Close Combat", "Night Shade", "Flare Blitz", "Psyshock", "Low Kick", "Foul Play")) {
            assertTrue(move, attack(move, HeartAndSoul205DataPack).repeatable)
        }
    }

    @Test
    fun `a calculator scope or a repeated strike rules out a plan`() {
        val plain = response("Surf", "[50]", 50, 50)
        assertTrue(KoPlannerAttack.of(plain, "Surf", pack)!!.repeatable)
        assertFalse(KoPlannerAttack.of(plain.copy(damageScope = "Damaging-turn preview."), "Surf", pack)!!.repeatable)
        assertNull(KoPlannerAttack.of(DamageCalculationResponse(success = false), "Surf", pack))
        assertNull(KoPlannerAttack.of(response("Surf", "[0]", 0, 0), "Surf", pack))
        assertNotNull(KoPlannerAttack.of(plain, "Surf", pack))
    }
}
