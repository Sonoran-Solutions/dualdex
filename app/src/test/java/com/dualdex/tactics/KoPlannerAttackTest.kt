package com.dualdex.tactics

import com.dualdex.battle.BattleDamageCalculator
import com.dualdex.battle.BattlePresentationBuilder
import com.dualdex.battle.MoveTileModels
import com.dualdex.battle.StatStages
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcResultPresentation
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.StatBlock
import com.dualdex.calculator.buildCalcRequestJson
import com.dualdex.calculator.parseCalcResponseJson
import com.dualdex.companion.ui.KoPlannerInput
import com.dualdex.companion.ui.KoPlannerRenderState
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.romhack.RomHackProfile
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    /** Runs the shipped `calc_bundle.js` against a Snorlax. */
    private fun engine(
        attacker: String, move: String, critical: Boolean = false, attackStage: Int = 0, defenseStage: Int = 0, snorlaxHp: Int? = null
    ): DamageCalculationResponse {
        fun mon(species: String, boosts: StatBlock, hp: Int? = null) = CalcPokemonInput(species, nature = "Hardy", curHP = hp,
            ivs = StatBlock(31, 31, 31, 31, 31, 31), evs = StatBlock(), boosts = boosts)
        val request = DamageCalculationRequest(
            attacker = mon(attacker, StatBlock(atk = attackStage)), defender = mon("Snorlax", StatBlock(def = defenseStage), snorlaxHp),
            move = CalcMoveInput(move, isCrit = critical)
        )
        val root = generateSequence(File("").absoluteFile, File::getParentFile).first { File(it, "tools/calc-bundler").isDirectory }
        val process = ProcessBuilder("node", File(root, "tools/calc-bundler/run_production_request.js").path,
            File(root, "app/src/main/assets/calc_bundle.js").path).redirectErrorStream(true).start()
        process.outputStream.use { it.write(buildCalcRequestJson(request).toByteArray()) }
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        return parseCalcResponseJson(request, output)
    }

    @Test
    fun `the shipped calculator bundle feeds the planner its full distribution`() {
        assertRockSlideOdds(KoPlannerAttack.of(engine("Machamp", "Rock Slide"), "Rock Slide", pack)!!)
        val crits = engine("Machamp", "Rock Slide", critical = true).exactRolls
        assertEquals(16, crits.size)
        assertTrue("$crits", crits.first() > rockSlide.last() && crits.distinct().size > 2)
    }

    @Test
    fun `stat stages that only change critical rolls still refresh the planner`() {
        fun state(stage: Int): KoPlannerRenderState {
            val normal = engine("Machamp", "Rock Slide", attackStage = stage, defenseStage = stage)
            val crits = engine("Machamp", "Rock Slide", critical = true, attackStage = stage, defenseStage = stage)
            val input = KoPlannerInput(
                attacks = listOf(KoPlannerAttack.of(normal, "Rock Slide", pack)!!), currentHp = 120, maxHp = 235,
                defenderTypes = listOf(PokemonType.NORMAL), generation = 3, rockEffectiveness = 1.0
            )
            return KoPlannerRenderState(input, KoPlannerAssumptions(), critDenominator = 16, critRolls = crits.exactRolls)
        }
        fun ohko(state: KoPlannerRenderState) =
            plan(state.input.attacks.single(), 120, CritModel(state.critRolls!!, 1, 16)).ohko.toDouble()

        val neutral = state(0)
        val boosted = state(2)
        // A critical hit ignores the defender's +2 but keeps the attacker's: only its rolls double.
        assertEquals(neutral.input, boosted.input)
        assertEquals(102 to 120, neutral.critRolls!!.let { it.first() to it.last() })
        assertEquals(200 to 236, boosted.critRolls!!.let { it.first() to it.last() })
        assertNotEquals("the render cache must miss", neutral, boosted)
        assertEquals("an unchanged matchup still hits", neutral, state(0))
        assertEquals(0.00390625, ohko(neutral), 0.0)
        assertEquals(0.0625, ohko(boosted), 0.0)
        assertTrue(neutral.lines(TurnResidualConfig()).single().startsWith("Rock Slide: 0.4% chance to OHKO"))
        assertTrue(boosted.lines(TurnResidualConfig()).single().startsWith("Rock Slide: 6.3% chance to OHKO"))
    }

    @Test
    fun `the calc screen drops engine KO claims the move cannot keep`() {
        fun shown(attacker: String, move: String, hp: Int): Pair<DamageCalculationResponse, DamageCalculationResponse> {
            val raw = engine(attacker, move, snorlaxHp = hp)
            return raw to KoClaims.correct(raw, move, pack)
        }
        for ((attacker, move, claim) in listOf(
            Triple("Scyther", "False Swipe", "Leaves at least 1 HP"), Triple("Kangaskhan", "Fake Out", "Single-turn preview only")
        )) {
            val (raw, fixed) = shown(attacker, move, 45)
            assertEquals("guaranteed 2HKO", raw.koChanceText)
            assertEquals(claim, fixed.koChanceText)
            assertFalse(fixed.desc, "HKO" in fixed.desc)
            assertTrue(fixed.desc, "${raw.minDamage}-${raw.maxDamage}" in fixed.desc)
            assertEquals(raw.exactRolls, fixed.exactRolls)
        }
        // Nothing lets False Swipe take the last HP, but a lethal first Fake Out is real.
        assertEquals("Leaves at least 1 HP", shown("Scyther", "False Swipe", 5).second.koChanceText)
        val (lethal, kept) = shown("Kangaskhan", "Fake Out", 5)
        assertEquals("guaranteed OHKO", lethal.koChanceText)
        assertEquals(lethal, kept)
        val (surf, unchanged) = shown("Kangaskhan", "Surf", 45)
        assertEquals("guaranteed 3HKO", surf.koChanceText)
        assertEquals(surf, unchanged)
    }

    @Test
    fun `battle details drop engine KO claims the move cannot keep`() {
        fun tile(move: String, claim: String) = BattlePresentationBuilder.build(
            moveInfo = pack.getMoveByName(move)!!, currentPp = 10, attacker = mon(68), defender = mon(143),
            profile = RomHackProfile.DEFAULT_FIRERED, attackerStages = StatStages(), defenderStages = StatStages(),
            calculator = BattleDamageCalculator {
                parseCalcResponseJson(it, json(move, "[120]", 120, 120)).copy(koChanceText = claim)
            }
        ).let { MoveTileModels.fullDamageText(it, 200) to it.damageDisplayText }

        for (claim in listOf("guaranteed OHKO", "guaranteed 2HKO")) {
            val (details, line) = tile("False Swipe", claim)
            assertEquals("120–120 HP · 60–60% · Leaves at least 1 HP", details)
            assertEquals("120-120 (Estimate) · Leaves at least 1 HP", line)
        }
        assertEquals("120–120 HP · 60–60% · Single-turn preview only", tile("Fake Out", "guaranteed 2HKO").first)
        assertEquals("120–120 HP · 60–60% · guaranteed OHKO", tile("Fake Out", "guaranteed OHKO").first)
        assertEquals("120–120 HP · 60–60% · guaranteed 2HKO", tile("Rock Slide", "guaranteed 2HKO").first)
    }

    private fun rockSlideTile(pp: Int?, claim: String = "", damage: List<Int> = rockSlide) = BattlePresentationBuilder.build(
        moveInfo = pack.getMoveByName("Rock Slide")!!, currentPp = pp, attacker = mon(68), defender = mon(143),
        profile = RomHackProfile.DEFAULT_FIRERED, attackerStages = StatStages(), defenderStages = StatStages(),
        calculator = BattleDamageCalculator {
            parseCalcResponseJson(it, json("Rock Slide", damage.toString(), damage.first(), damage.last())).copy(koChanceText = claim)
        }
    )

    @Test
    fun `battle details drop engine KO claims the remaining PP cannot reach`() {
        fun claim(pp: Int?, text: String) = rockSlideTile(pp, text).koChanceText
        for (text in listOf("guaranteed 2HKO", "41.4% chance to 2HKO", "guaranteed KO in 2 turns after toxic damage")) {
            assertEquals("No PP left", claim(0, text))
            assertEquals("Only 1 PP left", claim(1, text))
            assertEquals(text, claim(2, text))
            assertEquals("unknown PP sets no limit", text, claim(null, text))
        }
        assertEquals("Only 2 PP left", claim(2, "guaranteed 3HKO"))
        assertEquals("guaranteed OHKO", claim(1, "guaranteed OHKO"))
        assertEquals("No PP left", claim(0, "guaranteed OHKO"))
        assertEquals("", claim(0, ""))
    }

    @Test
    fun `battle plans stop when the PP runs out`() {
        fun plan(pp: Int?, hp: Int, damage: List<Int> = listOf(50)) =
            KoPlannerAttack.of(rockSlideTile(pp, damage = damage), pack)!!.describe(hp, hp, TurnResidualConfig())
        assertEquals("Rock Slide: No PP left", plan(0, 50))
        assertEquals("Rock Slide: guaranteed OHKO · Only 1 PP left", plan(1, 50))
        assertEquals("Rock Slide: 6.3% chance to OHKO · Only 1 PP left", plan(1, 60, rockSlide))
        assertEquals("Rock Slide: no KO within 1 hit · Only 1 PP left", plan(1, 100))
        assertEquals("Rock Slide: guaranteed 2HKO · Only 2 PP left\nKO by end of turn: T1 0.0% · T2 100.0%", plan(2, 100))
        assertEquals("Rock Slide: no KO within 2 hits · Only 2 PP left", plan(2, 101))
        val unlimited = "Rock Slide: guaranteed 2HKO\nKO by end of turn: T1 0.0% · T2 100.0% · T3 100.0% · T4 100.0%"
        for (pp in listOf(4, 10, null)) assertEquals(unlimited, plan(pp, 100))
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
