package com.dualdex.calculator

import com.dualdex.battle.BattleDamageCalculator
import com.dualdex.battle.BattlePresentationBuilder
import com.dualdex.battle.BattlePresence
import com.dualdex.battle.DamageConfidence
import com.dualdex.battle.DataConfidence
import com.dualdex.battle.StatStages
import com.dualdex.pokemon.GbDvs
import com.dualdex.pokemon.GbMoveSlot
import com.dualdex.pokemon.GbStatExp
import com.dualdex.pokemon.Gen1ActiveBattle
import com.dualdex.pokemon.Gen1BattleMon
import com.dualdex.pokemon.Gen1BattleSnapshot
import com.dualdex.pokemon.Gen1PartyMon
import com.dualdex.pokemon.Gen1StatStages
import com.dualdex.pokemon.Gen1Stats
import com.dualdex.pokemon.Gen2ActiveBattle
import com.dualdex.pokemon.Gen2BattleMon
import com.dualdex.pokemon.Gen2BattleSnapshot
import com.dualdex.pokemon.Gen2PartyMon
import com.dualdex.pokemon.Gen2StatStages
import com.dualdex.pokemon.Gen2Stats
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.gen12.Gen12LiveBattle
import com.dualdex.pokemon.gen12.Gen12LiveState
import com.dualdex.pokemon.gen12.Gen1DataPack
import com.dualdex.pokemon.gen12.Gen2DataPack
import com.dualdex.pokemon.gen12.Gen2HiddenPower
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Gen12CalcIntegrationTest {
    private val hash = "a".repeat(64)
    private val profiles = ProfileLoader.loadAllProfilesValidated(
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles") }
            .first { it.isDirectory }
    ).profiles.associateBy { it.id }
    private val retail = mapOf(
        "gb_red" to CalcRuleset.GEN1_RBY, "gb_blue" to CalcRuleset.GEN1_RBY, "gb_yellow" to CalcRuleset.GEN1_RBY,
        "gbc_gold" to CalcRuleset.GEN2_GSC, "gbc_silver" to CalcRuleset.GEN2_GSC, "gbc_crystal" to CalcRuleset.GEN2_GSC
    )

    private fun manual(
        ruleset: CalcRuleset,
        attacker: Gen12ManualSide,
        defender: Gen12ManualSide,
        move: String,
        edit: Gen12ManualInput.() -> Gen12ManualInput = { this }
    ): CalcRequestOutcome {
        val built = Gen12ManualCalc.build(Gen12ManualInput(ruleset, attacker, defender, move).edit())
        return (built as Gen12ManualCalc.Built.Request).outcome
    }

    private fun ready(outcome: CalcRequestOutcome): CalcRequestOutcome.Ready {
        assertTrue("$outcome", outcome is CalcRequestOutcome.Ready)
        return outcome as CalcRequestOutcome.Ready
    }

    private fun refusal(outcome: CalcRequestOutcome): List<CalcLimitation> {
        assertTrue("$outcome", outcome is CalcRequestOutcome.Refused)
        return (outcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
    }

    private fun json(outcome: CalcRequestOutcome) = JSONObject(buildCalcRequestJson(ready(outcome).request))

    private fun JSONObject.keySet() = keys().asSequence().toSet()

    // --- capability registration ---------------------------------------------------------------

    @Test
    fun everyRetailProfileHasAnEstimatedManualCapabilityAndHacksHaveNone() {
        for ((id, ruleset) in retail) {
            val capability = CalcCapabilityPolicy.capabilityFor(profiles.getValue(id))
            assertEquals(id, ruleset, capability?.ruleset)
            assertEquals(id, CalcSupport.ESTIMATED, capability?.ceiling)
        }
        for (id in listOf("gbc_polished_crystal", "gbc_crystal_clear", "gbc_prism")) {
            assertNull(id, CalcCapabilityPolicy.capabilityFor(profiles.getValue(id)))
        }
    }

    @Test
    fun manualCalculationsAreAvailableWithoutAnyRom() {
        for ((id, ruleset) in retail) {
            val outcome = CalcRequestBoundary.build(
                profile = profiles.getValue(id), trust = null,
                attacker = CalcParticipantState(species = "Pikachu", level = 50),
                defender = CalcParticipantState(species = "Gyarados", level = 50),
                move = CalcMoveInput(name = "Thunderbolt"),
                field = CalcFieldInput(gameType = CalcGameTypes.SINGLES)
            )
            assertEquals(id, CalcSupport.ESTIMATED, ready(outcome).verdict.support)
            assertEquals(id, ruleset, outcome.let { (it as CalcRequestOutcome.Ready).verdict.ruleset })
        }
    }

    // --- Gen 1 request -------------------------------------------------------------------------

    @Test
    fun gen1RequestUsesOneSpecialAndHasNoLaterGenerationFields() {
        val outcome = manual(
            CalcRuleset.GEN1_RBY,
            Gen12ManualSide(
                "Alakazam", level = "100",
                dvs = mapOf(Gen12Stat.ATK to "9", Gen12Stat.SPC to "14"),
                statExp = mapOf(Gen12Stat.SPC to "65535")
            ),
            Gen12ManualSide("Snorlax", level = "100"),
            "Psychic"
        ) { copy(isCrit = true, reflect = true, lightScreen = true) }
        val request = json(outcome)
        assertEquals(setOf("gen", "attacker", "defender", "move", "field"), request.keySet())
        assertEquals(1, request.getInt("gen"))
        val attacker = request.getJSONObject("attacker")
        assertEquals(setOf("atk", "def", "spe", "spc"), attacker.getJSONObject("dvs").keySet())
        assertEquals(14, attacker.getJSONObject("dvs").getInt("spc"))
        assertEquals(9, attacker.getJSONObject("dvs").getInt("atk"))
        assertEquals(15, attacker.getJSONObject("dvs").getInt("def"))
        assertEquals(65535, attacker.getJSONObject("statExp").getInt("spc"))
        assertEquals(0, attacker.getJSONObject("statExp").getInt("hp"))
        assertFalse(attacker.getJSONObject("boosts").has("spa"))
        for (absent in listOf("item", "ability", "nature", "badges", "liveStats", "status")) {
            assertFalse(absent, attacker.has(absent))
        }
        assertTrue(request.getJSONObject("move").getBoolean("isCrit"))
        assertFalse(request.getJSONObject("field").has("weather"))
        val side = request.getJSONObject("field").getJSONObject("defenderSide")
        assertTrue(side.getBoolean("isReflect") && side.getBoolean("isLightScreen"))
        // An unobserved badge state is disclosed, never assumed.
        assertTrue(CalcLimitation.GEN12_BADGE_BOOST_UNOBSERVED in ready(outcome).verdict.limitations)
    }

    @Test
    fun gen1RefusesSplitSpecialItemsWeatherAndLaterSpecies() {
        fun build(attacker: CalcParticipantState, weather: String? = null) = CalcRequestBoundary.build(
            profile = profiles.getValue("gb_red"), trust = null, attacker = attacker,
            defender = CalcParticipantState(species = "Snorlax", level = 50),
            move = CalcMoveInput(name = "Psychic"),
            field = CalcFieldInput(weather = weather, gameType = CalcGameTypes.SINGLES)
        )
        val mew = CalcParticipantState(species = "Mew", level = 50)
        ready(build(mew))
        assertTrue(CalcLimitation.STAT_VALUES_OUT_OF_RANGE in
            refusal(build(mew.copy(ivs = StatBlock(15, 15, 15, 15, 14, 15)))))
        assertTrue(CalcLimitation.STAT_VALUES_OUT_OF_RANGE in
            refusal(build(mew.copy(ivs = StatBlock(15, 16, 15, 15, 15, 15)))))
        assertTrue(CalcLimitation.STAT_VALUES_OUT_OF_RANGE in
            refusal(build(mew.copy(evs = StatBlock(hp = 65536)))))
        assertTrue(CalcLimitation.GEN12_ITEM_NOT_MODELLED in refusal(build(mew.copy(item = "Charcoal"))))
        assertTrue(CalcLimitation.FIELD_CONDITION_NOT_MODELLED in refusal(build(mew, weather = "Rain")))
        assertTrue(CalcLimitation.SPECIES_NOT_IN_PINNED_DATA in refusal(build(mew.copy(species = "Tyranitar"))))
    }

    @Test
    fun statusScreenStatsAreRawSoBurnAndCriticalHitsStillApplyToThem() {
        val burned = Gen12ManualSide("Tauros", isBurned = true)
        val snorlax = Gen12ManualSide("Snorlax")
        val computed = json(manual(CalcRuleset.GEN1_RBY, burned, snorlax, "Body Slam")).getJSONObject("attacker")
        assertEquals("brn", computed.getString("status"))
        assertFalse(computed.has("rawStats"))
        // test_gen12_calc.js runs these exact requests: Attack 120 burned rolls 35..42 rather than 68..81,
        // and a critical hit with Attack 20 or 200 rolls 22..27 or 217..255.
        val direct = json(
            manual(CalcRuleset.GEN1_RBY, burned.copy(directStats = mapOf(Gen12Stat.ATK to "120")), snorlax, "Body Slam")
        ).getJSONObject("attacker")
        assertEquals("brn", direct.getString("status"))
        assertEquals(setOf("atk"), direct.getJSONObject("rawStats").keySet())
        assertEquals(120, direct.getJSONObject("rawStats").getInt("atk"))
        assertFalse("a status-screen stat is not a final battle stat", direct.has("liveStats"))
        for (attack in listOf(20, 200)) {
            val request = json(manual(
                CalcRuleset.GEN1_RBY,
                Gen12ManualSide("Tauros", directStats = mapOf(Gen12Stat.ATK to "$attack")), snorlax, "Body Slam"
            ) { copy(isCrit = true) })
            assertTrue(request.getJSONObject("move").getBoolean("isCrit"))
            assertEquals(attack, request.getJSONObject("attacker").getJSONObject("rawStats").getInt("atk"))
            assertFalse(request.getJSONObject("attacker").has("liveStats"))
        }
    }

    @Test
    fun aTypedDefenderHpIsTheOneHpBehindEveryNumber() {
        val input = Gen12ManualInput(
            CalcRuleset.GEN1_RBY, Gen12ManualSide("Tauros"),
            Gen12ManualSide("Snorlax", directStats = mapOf(Gen12Stat.HP to "100")), "Body Slam"
        )
        val request = ready((Gen12ManualCalc.build(input) as Gen12ManualCalc.Built.Request).outcome).request
        val defender = JSONObject(buildCalcRequestJson(request)).getJSONObject("defender")
        assertEquals(100, defender.getJSONObject("rawStats").getInt("hp"))
        assertFalse(defender.has("liveStats"))

        // The engine's own answer to this request, as asserted in test_gen12_calc.js.
        val rolls = List(39) { 68 + it * 13 / 38 }
        val desc = "Tauros Body Slam vs. Snorlax: 68-81 (68 - 81%) -- guaranteed 2HKO"
        fun engine(hp: Int) = JSONObject(answer("gen1_rby", 1, rolls, hp)).put("desc", desc).toString()
        val text = Gen12ManualCalc.evaluate(input) { parseCalcResponseJson(it, engine(100)) }
        assertTrue(text, desc in text)
        assertTrue(text, "68 - 81 HP (68.0 - 81.0%)" in text)
        assertTrue(text, "Defender Max HP: 100 HP" in text)
        assertFalse("no KO in one hit: $text", "OHKO" in text)
        // An answer computed from another HP than the typed one is an error, not something to relabel.
        assertFalse(parseCalcResponseJson(request, engine(235)).success)
    }

    @Test
    fun theOhkoChanceIsWordedLikeTheEnginesDescription() {
        // Level 50 Tauros Body Slam against a Snorlax with 78 HP: 10 of the 39 rolls knock it out. The
        // description is the shipped engine's own, as asserted in test_gen12_calc.js.
        val request = ready(manual(
            CalcRuleset.GEN1_RBY, Gen12ManualSide("Tauros"),
            Gen12ManualSide("Snorlax", directStats = mapOf(Gen12Stat.HP to "78")), "Body Slam"
        )).request
        val rolls = (217..255).map { 81 * it / 255 }
        assertEquals(10, rolls.count { it >= 78 })
        val desc = "Tauros Body Slam vs. Snorlax: 68-81 (87.1 - 103.8%) -- 25.6% chance to OHKO"
        val engine = JSONObject(answer("gen1_rby", 1, rolls, hp = 78)).put("desc", desc).toString()
        val response = parseCalcResponseJson(request, engine)
        assertTrue(response.success)
        assertEquals("25.6% chance to OHKO", response.koChanceText)
        assertTrue(response.desc.endsWith(response.koChanceText))

        assertEquals("", Gen12CalcInputs.koChanceText(0))
        assertEquals("2.6% chance to OHKO", Gen12CalcInputs.koChanceText(1))
        assertEquals("a whole percentage has no decimal", "41% chance to OHKO", Gen12CalcInputs.koChanceText(16))
        assertEquals("97.4% chance to OHKO", Gen12CalcInputs.koChanceText(38))
        assertEquals("guaranteed OHKO", Gen12CalcInputs.koChanceText(39))
    }

    @Test
    fun badgeBoostsComeOnlyFromAnObservedMask() {
        assertEquals(CalcGen12Badges(atk = true), CalcGen12Badges.fromGen1Mask(0x01))
        assertEquals(CalcGen12Badges(def = true), CalcGen12Badges.fromGen1Mask(0x04))
        assertEquals(CalcGen12Badges(spe = true), CalcGen12Badges.fromGen1Mask(0x10))
        assertEquals(CalcGen12Badges(spc = true), CalcGen12Badges.fromGen1Mask(0x40))
        assertEquals(CalcGen12Badges(), CalcGen12Badges.fromGen1Mask(0xAA))
    }

    // --- Gen 2 request -------------------------------------------------------------------------

    @Test
    fun gen2RequestCarriesSplitStatsTypeItemWeatherAndScreens() {
        val outcome = manual(
            CalcRuleset.GEN2_GSC,
            Gen12ManualSide("Typhlosion", level = "50", item = "Charcoal",
                directStats = mapOf(Gen12Stat.SPA to "129", Gen12Stat.SPD to "105")),
            Gen12ManualSide("Skarmory", level = "50"),
            "Flamethrower"
        ) { copy(weather = "Sun", lightScreen = true) }
        val request = json(outcome)
        assertEquals(2, request.getInt("gen"))
        val attacker = request.getJSONObject("attacker")
        assertEquals("Charcoal", attacker.getString("item"))
        assertEquals(129, attacker.getJSONObject("rawStats").getInt("spa"))
        assertEquals(105, attacker.getJSONObject("rawStats").getInt("spd"))
        assertTrue(attacker.getJSONObject("boosts").has("spa"))
        assertFalse(attacker.has("badges"))
        assertEquals("Sun", request.getJSONObject("field").getString("weather"))
        assertTrue(request.getJSONObject("field").getJSONObject("defenderSide").getBoolean("isLightScreen"))
    }

    @Test
    fun gen2ItemsAreCheckedAgainstTheGen2Table() {
        fun with(item: String) = manual(
            CalcRuleset.GEN2_GSC, Gen12ManualSide("Typhlosion", item = item), Gen12ManualSide("Skarmory"), "Ember"
        )
        // A real item without a damage effect is simply not sent.
        assertFalse(json(with("Leftovers")).getJSONObject("attacker").has("item"))
        assertTrue(CalcLimitation.GEN12_ITEM_NOT_MODELLED in refusal(with("Choice Band")))
        assertTrue("Charcoal" in Gen12CalcInputs.damageItemNames)
        assertFalse("Leftovers" in Gen12CalcInputs.damageItemNames)
    }

    @Test
    fun crystalOnlyItemsAreUnknownInGoldAndSilver() {
        fun heldBy(id: String, item: Int) = CalcRequestBoundary.build(
            profile = verified(id), trust = exactTrust(true),
            attacker = checkNotNull(Gen12LiveOperands.player(gen2Battle(item = item), Gen2DataPack)),
            defender = checkNotNull(Gen12LiveOperands.enemy(gen2Battle(item = item), Gen2DataPack)),
            move = CalcMoveInput(name = "Body Slam"), field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = true, battlePresence = BattlePresence.OBSERVED
        )
        for (item in listOf(0x46, 0x73, 0x74, 0x81)) {
            ready(heldBy("gbc_crystal", item))
            for (id in listOf("gbc_gold", "gbc_silver")) {
                assertTrue("$id $item", CalcLimitation.GEN12_ITEM_NOT_MODELLED in refusal(heldBy(id, item)))
            }
        }
        for (id in listOf("gbc_gold", "gbc_silver", "gbc_crystal")) ready(heldBy(id, 0x8A))
    }

    @Test
    fun happinessDecidesReturnAndFrustration() {
        val powers = mapOf("Return" to mapOf(255 to 102, 70 to 28, 2 to 1, 0 to 1),
            "Frustration" to mapOf(0 to 102, 185 to 28, 253 to 1, 255 to 1))
        fun sentPower(outcome: CalcRequestOutcome) =
            json(outcome).getJSONObject("move").getJSONObject("overrides").getInt("basePower")
        for ((move, cases) in powers) for ((happiness, power) in cases) {
            assertEquals("$move $happiness", power, sentPower(manual(
                CalcRuleset.GEN2_GSC, Gen12ManualSide("Tauros", happiness = "$happiness"), Gen12ManualSide("Snorlax"), move
            )))
            assertEquals("live $move $happiness", power, sentPower(liveGen2(gen2Battle(happiness = happiness), move)))
        }
        for (move in powers.keys) {
            // Never the 102 the engine would assume.
            assertTrue(CalcLimitation.GEN12_HAPPINESS_UNKNOWN in refusal(
                manual(CalcRuleset.GEN2_GSC, Gen12ManualSide("Tauros"), Gen12ManualSide("Snorlax"), move)
            ))
            assertNull(Gen12CalcInputs.happinessPower(move, 256))
        }
        assertFalse(json(manual(CalcRuleset.GEN2_GSC, Gen12ManualSide("Tauros"), Gen12ManualSide("Snorlax"), "Body Slam"))
            .getJSONObject("move").has("overrides"))
    }

    @Test
    fun turnDependentMovesAreRefusedLiveAndDisclosedByHand() {
        for (move in listOf("Rollout", "Fury Cutter", "Rage")) {
            val byHand = ready(manual(CalcRuleset.GEN2_GSC, Gen12ManualSide("Tauros"), Gen12ManualSide("Snorlax"), move))
            assertTrue(move, CalcLimitation.GEN12_FIRST_USE_POWER_ASSUMED in byHand.verdict.limitations)
            assertTrue(move, "first use" in checkNotNull(Gen12CalcInputs.caveatText(byHand.verdict.limitations)))
            assertTrue(move, CalcLimitation.GEN12_MOVE_NOT_MODELLED in refusal(liveGen2(gen2Battle(), move)))
        }
    }

    @Test
    fun gen2HiddenPowerIsDecidedByTheDvsThatAreSent() {
        val dvs = mapOf(Gen12Stat.ATK to "15", Gen12Stat.DEF to "13", Gen12Stat.SPE to "15", Gen12Stat.SPC to "15")
        val sent = json(
            manual(CalcRuleset.GEN2_GSC, Gen12ManualSide("Zapdos", dvs = dvs), Gen12ManualSide("Golem"), "Hidden Power")
        ).getJSONObject("attacker").getJSONObject("dvs")
        val hiddenPower = Gen2HiddenPower.fromDvs(
            sent.getInt("atk"), sent.getInt("def"), sent.getInt("spe"), sent.getInt("spc")
        )
        assertEquals(Gen2HiddenPower(PokemonType.ICE, 70), hiddenPower)
    }

    @Test
    fun unanswerableMovesAreRefusedInsteadOfShownAsZeroDamage() {
        for ((ruleset, moves) in mapOf(
            CalcRuleset.GEN1_RBY to listOf("Fissure", "Fury Swipes", "Thunder Wave", "Counter"),
            CalcRuleset.GEN2_GSC to listOf("Horn Drill", "Magnitude", "Bonemerang", "Mirror Coat")
        )) for (move in moves) {
            val limitations = refusal(manual(ruleset, Gen12ManualSide("Snorlax"), Gen12ManualSide("Snorlax"), move))
            assertTrue("$move: $limitations", CalcLimitation.GEN12_MOVE_NOT_MODELLED in limitations)
            assertFalse(move, move in Gen12ManualCalc.moveNames(ruleset))
        }
    }

    // --- manual form ---------------------------------------------------------------------------

    @Test
    fun manualFormRejectsOutOfRangeNumbersWithTheirRange() {
        fun message(attacker: Gen12ManualSide) = (Gen12ManualCalc.build(
            Gen12ManualInput(CalcRuleset.GEN1_RBY, attacker, Gen12ManualSide("Snorlax"), "Tackle")
        ) as Gen12ManualCalc.Built.Invalid).message
        assertEquals("Attacker Atk DV must be 0 to 15",
            message(Gen12ManualSide("Mew", dvs = mapOf(Gen12Stat.ATK to "16"))))
        assertEquals("Attacker HP Stat Exp must be 0 to 65535",
            message(Gen12ManualSide("Mew", statExp = mapOf(Gen12Stat.HP to "65536"))))
        assertEquals("Attacker level must be 1 to 100", message(Gen12ManualSide("Mew", level = "101")))
        assertEquals("Attacker Atk stat must be 1 to 999",
            message(Gen12ManualSide("Mew", directStats = mapOf(Gen12Stat.ATK to "0"))))
        assertEquals("Attacker happiness must be 0 to 255", message(Gen12ManualSide("Mew", happiness = "256")))
        assertEquals("Attacker: choose a Gen 1 Pokemon", message(Gen12ManualSide("Chikorita")))
    }

    @Test
    fun manualModeOffersExactlyItsGenerationsSpecies() {
        assertEquals(151, Gen12ManualCalc.speciesNames(CalcRuleset.GEN1_RBY).size)
        assertEquals(251, Gen12ManualCalc.speciesNames(CalcRuleset.GEN2_GSC).size)
        assertEquals(CalcRuleset.GEN1_RBY, Gen12ManualCalc.effectiveRuleset(null, profiles.getValue("gb_yellow")))
        assertNull(Gen12ManualCalc.effectiveRuleset(null, RomHackProfile.DEFAULT_FIRERED))
        assertEquals(CalcRuleset.GEN2_GSC,
            Gen12ManualCalc.effectiveRuleset(CalcRuleset.GEN2_GSC, RomHackProfile.DEFAULT_FIRERED))
    }

    // --- engine answer -------------------------------------------------------------------------

    private fun answer(ruleset: String, gen: Int, rolls: List<Int>, hp: Int = 200) = JSONObject()
        .put("success", true).put("ruleset", ruleset).put("gen", gen)
        .put("damage", org.json.JSONArray(rolls)).put("minDamage", rolls.first()).put("maxDamage", rolls.last())
        .put("defenderRawStats", JSONObject().put("hp", hp)).put("desc", "synthetic").toString()

    @Test
    fun onlyAnAnswerFromTheRequestedRulesetIsAccepted() {
        val request = ready(
            manual(CalcRuleset.GEN1_RBY, Gen12ManualSide("Mew"), Gen12ManualSide("Snorlax"), "Psychic")
        ).request
        val rolls = List(39) { 100 + it }
        val good = parseCalcResponseJson(request, answer("gen1_rby", 1, rolls))
        assertTrue(good.success)
        assertEquals(100 to 138, good.minDamage to good.maxDamage)
        assertEquals(200, good.defenderMaxHP)
        for (bad in listOf(
            answer("gen2_gsc", 1, rolls), answer("gen1_rby", 2, rolls), answer("gen1_rby", 1, rolls.take(16)),
            answer("gen1_rby", 1, rolls.reversed()), answer("gen1_rby", 1, rolls, hp = 0), "not json",
            """{"success":false,"error":"x"}"""
        )) assertFalse(bad, parseCalcResponseJson(request, bad).success)
    }

    @Test
    fun engineHostSwapsBundlesOnlyWhenTheEngineChangesAndRecoversFromAFailedLoad() {
        val log = mutableListOf<String>()
        var failNext = false
        val host = CalcEngineHost(
            loadBundle = { it.name },
            init = { id, bundle -> log += "init $id $bundle"; !failNext },
            evaluate = { _, request -> "ok:$request" },
            cleanup = { log += "cleanup $it" }
        )
        assertTrue(host.ensure(CalcEngine.DEFAULT))
        assertEquals("ok:a", host.calculate(CalcEngine.DEFAULT, "a"))
        assertEquals("ok:b", host.calculate(CalcEngine.GEN12, "b"))
        assertEquals("ok:c", host.calculate(CalcEngine.GEN12, "c"))
        assertEquals(listOf("init 0 DEFAULT", "cleanup 0", "init 1 GEN12"), log)
        failNext = true
        assertNull(host.calculate(CalcEngine.DEFAULT, "d"))
        failNext = false
        assertEquals("ok:e", host.calculate(CalcEngine.DEFAULT, "e"))
    }

    // --- live battle ---------------------------------------------------------------------------

    private val dvs = GbDvs(attack = 10, defense = 11, speed = 12, special = 13, hp = 5)
    private fun gen1Species(name: String) =
        (1..255).first { Gen1DataPack.getSpeciesByRomSpeciesId(it)?.name == name }
    private fun gen1Type(type: PokemonType) = (0..40).first { Gen1DataPack.typeFromRomId(it) == type }
    private val psychic = Gen1DataPack.getMoveByName("Psychic")!!
    private val slots = listOf(GbMoveSlot(psychic.id, 10, 0)) + List(3) { GbMoveSlot(0, 0, 0) }

    private fun battleMon(name: String, stats: Gen1Stats, type: PokemonType, status: Int = 0) = Gen1BattleMon(
        internalSpecies = gen1Species(name), nationalSpecies = 0, level = 50, status = status,
        type1 = gen1Type(type), type2 = gen1Type(type), catchRate = 0, moves = slots, dvs = dvs,
        hp = 120, maxHp = 130, stats = stats
    )

    private fun liveBattle(
        playerStatus: Int = 0,
        enemyType: PokemonType = PokemonType.NORMAL,
        editPlayer: (Gen1BattleMon) -> Gen1BattleMon = { it },
        editEnemy: (Gen1BattleMon) -> Gen1BattleMon = { it }
    ) = Gen12LiveState.battle(
        Gen1BattleSnapshot(1, Gen1ActiveBattle(
            partyCount = 1, activePartySlot = 0, badgesMask = 0x40,
            player = editPlayer(battleMon("Alakazam", Gen1Stats(60, 60, 140, 303), PokemonType.PSYCHIC, playerStatus)),
            playerStages = Gen1StatStages(0, 0, 0, 2, 0, 0),
            enemy = editEnemy(battleMon("Snorlax", Gen1Stats(120, 75, 40, 80), enemyType)),
            enemyStages = Gen1StatStages(0, 0, 0, 0, 0, 0)
        )),
        listOf(Gen12LiveState.fromParty(Gen1PartyMon(
            internalSpecies = gen1Species("Alakazam"), nationalSpecies = 65, level = 50, status = 0,
            type1 = 0, type2 = 0, catchRateOrHeldItem = 0, moves = slots, dvs = dvs, hp = 120, maxHp = 130,
            stats = Gen1Stats(60, 60, 140, 150), otId = 7, experience = 1L,
            statExp = GbStatExp(1, 2, 3, 4, 40000), nickname = "ABRA", otName = "RED"
        )))
    )

    private fun exactTrust(battle: Boolean) = RuntimeRomTrust(
        matchMethod = ProfileMatchMethod.EXACT_SHA256, detectedSha256 = hash, activeRomSha256 = hash,
        profileVerified = true, memoryLayoutVerified = true, battleStateReadVerified = battle,
        profileSha256Hashes = listOf(hash)
    )

    private fun verified(id: String) = profiles.getValue(id).copy(
        sha256Hashes = listOf(hash), isVerified = true, memoryLayoutVerified = true, battleStateReadVerified = true
    )

    /** Tauros against Snorlax, as Crystal, Gold or Silver would hold it. */
    private fun gen2Battle(item: Int = 0, happiness: Int = 70): Gen12LiveBattle {
        val stats = Gen2Stats(120, 115, 130, 60, 90)
        fun mon(name: String) = Gen2BattleMon(
            species = checkNotNull(Gen2DataPack.getSpeciesByName(name)).id, isShiny = false, heldItem = item, level = 50,
            status = 0, happiness = happiness, type1 = 0, type2 = 0, moves = slots, dvs = dvs, hp = 140, maxHp = 150,
            stats = stats
        )
        val neutral = Gen2StatStages(0, 0, 0, 0, 0, 0, 0)
        val record = Gen2PartyMon(
            species = checkNotNull(Gen2DataPack.getSpeciesByName("Tauros")).id, isEgg = false, isShiny = false,
            heldItem = item, level = 50, status = 0, happiness = happiness, pokerus = 0, caughtData = 0, moves = slots,
            dvs = dvs, hp = 140, maxHp = 150, stats = stats, otId = 7, experience = 1L,
            statExp = GbStatExp(0, 0, 0, 0, 0), nickname = "BULL", otName = "GOLD"
        )
        return checkNotNull(Gen12LiveState.battle(
            Gen2BattleSnapshot(1, Gen2ActiveBattle(1, 0, mon("Tauros"), neutral, mon("Snorlax"), neutral)),
            listOf(Gen12LiveState.fromParty(record))
        ))
    }

    private fun liveGen2(battle: Gen12LiveBattle, move: String) = CalcRequestBoundary.build(
        profile = verified("gbc_crystal"), trust = exactTrust(true),
        attacker = checkNotNull(Gen12LiveOperands.player(battle, Gen2DataPack)),
        defender = checkNotNull(Gen12LiveOperands.enemy(battle, Gen2DataPack)),
        move = CalcMoveInput(name = move), field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
        activeBattle = true, battlePresence = BattlePresence.OBSERVED
    )

    private fun present(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        battle: Gen12LiveBattle = liveBattle()!!,
        seen: MutableList<DamageCalculationRequest> = mutableListOf()
    ) = BattlePresentationBuilder.build(
        moveInfo = psychic, currentPp = 10, attacker = battle.player, defender = battle.enemy, profile = profile,
        runtimeTrust = trust,
        calculator = BattleDamageCalculator {
            seen += it
            parseCalcResponseJson(it, answer("gen1_rby", 1, List(39) { roll -> 40 + roll }, hp = 130))
        },
        attackerStages = battle.playerStages, defenderStages = battle.enemyStages,
        dataPack = Gen1DataPack, gen12Battle = battle
    )

    @Test
    fun liveBattleDamageIsRefusedForEveryShippedProfileEvenWithForgedTrust() {
        for (id in listOf("gb_red", "gb_blue", "gb_yellow")) {
            val profile = profiles.getValue(id)
            assertFalse("$id ships unverified", profile.isVerified || profile.battleStateReadVerified)
            for (trust in listOf(null, RuntimeRomTrust(), exactTrust(battle = true))) {
                val seen = mutableListOf<DamageCalculationRequest>()
                val shown = present(profile, trust, seen = seen)
                assertEquals(id, DamageConfidence.UNAVAILABLE, shown.damageConfidence)
                assertTrue(id, CalcLimitation.LIVE_INPUTS_NOT_VERIFIED in shown.damageLimitations)
                assertTrue("$id must not reach the engine", seen.isEmpty())
            }
        }
    }

    @Test
    fun eachLiveGateIsNecessaryAndTogetherTheyAreSufficient() {
        val verified = profiles.getValue("gb_red").copy(
            sha256Hashes = listOf(hash), isVerified = true, memoryLayoutVerified = true, battleStateReadVerified = true
        )
        for ((profile, trust) in listOf(
            verified.copy(isVerified = false) to exactTrust(true),
            verified.copy(memoryLayoutVerified = false) to exactTrust(true),
            verified.copy(battleStateReadVerified = false) to exactTrust(true),
            verified to exactTrust(false),
            verified to exactTrust(true).copy(activeRomSha256 = "b".repeat(64)),
            verified to null
        )) assertEquals(DamageConfidence.UNAVAILABLE, present(profile, trust).damageConfidence)

        val seen = mutableListOf<DamageCalculationRequest>()
        val shown = present(verified, exactTrust(true), seen = seen)
        assertEquals(DamageConfidence.ESTIMATE, shown.damageConfidence)
        assertEquals(40 to 78, shown.minDamage to shown.maxDamage)
        assertTrue(CalcLimitation.GEN12_LIVE_FIELD_UNREAD in shown.damageLimitations)
        // The live Special already includes the stage and the badge, and is sent as is.
        val attacker = JSONObject(buildCalcRequestJson(seen.single())).getJSONObject("attacker")
        assertEquals(303, attacker.getJSONObject("liveStats").getInt("spc"))
        assertEquals(130, attacker.getJSONObject("rawStats").getInt("hp"))
        assertEquals(40000, attacker.getJSONObject("statExp").getInt("spc"))
        assertEquals(2, attacker.getJSONObject("boosts").getInt("spc"))
        assertTrue(attacker.getJSONObject("badges").getBoolean("spc"))
        assertFalse(attacker.getJSONObject("badges").getBoolean("atk"))
    }

    @Test
    fun aTypeChangedBattlerIsNotCalculatedFromItsSpeciesTypes() {
        val verified = profiles.getValue("gb_red").copy(
            sha256Hashes = listOf(hash), isVerified = true, memoryLayoutVerified = true, battleStateReadVerified = true
        )
        val converted = liveBattle(enemyType = PokemonType.WATER)!!
        assertFalse(converted.typesAreSpeciesTypes)
        val shown = present(verified, exactTrust(true), converted)
        assertEquals(DamageConfidence.UNAVAILABLE, shown.damageConfidence)
        assertTrue(CalcLimitation.GEN12_TYPE_CHANGED in shown.damageLimitations)
        assertEquals(DataConfidence.UNAVAILABLE, shown.effectivenessConfidence)
        assertNotNull(shown.damageUnavailableReason)
    }

    private fun refusedLive(battle: Gen12LiveBattle?): List<CalcLimitation> {
        val seen = mutableListOf<DamageCalculationRequest>()
        val shown = present(verified("gb_red"), exactTrust(true), checkNotNull(battle), seen)
        assertEquals(DamageConfidence.UNAVAILABLE, shown.damageConfidence)
        assertEquals(0, shown.maxDamage)
        assertTrue("must not reach the engine", seen.isEmpty())
        return shown.damageLimitations
    }

    @Test
    fun aFaintedBattlerGetsNoDamage() {
        assertTrue(CalcLimitation.GEN12_BATTLER_FAINTED in
            refusedLive(liveBattle(editEnemy = { it.copy(hp = 0, maxHp = 150) })))
        assertTrue(CalcLimitation.GEN12_BATTLER_FAINTED in refusedLive(liveBattle(editPlayer = { it.copy(hp = 0) })))
    }

    @Test
    fun anImplausibleBattlerGetsNoDamage() {
        val edits = listOf<(Gen1BattleMon) -> Gen1BattleMon>(
            { it.copy(stats = it.stats.copy(attack = 0)) },
            { it.copy(stats = it.stats.copy(defense = 0)) },
            { it.copy(stats = it.stats.copy(speed = 0)) },
            { it.copy(stats = it.stats.copy(special = 0)) },
            { it.copy(maxHp = 0) },
            { it.copy(hp = 131, maxHp = 130) }
        )
        for ((index, edit) in edits.withIndex()) {
            assertTrue("enemy $index",
                CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in refusedLive(liveBattle(editEnemy = edit)))
            assertTrue("player $index",
                CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in refusedLive(liveBattle(editPlayer = edit)))
        }
    }

    @Test
    fun aBattlerNeedsItsBattleStatsButABenchedPokemonOnlyItsRecord() {
        val battle = liveBattle()!!
        val player = checkNotNull(Gen12LiveOperands.player(battle, Gen1DataPack))
        val enemy = checkNotNull(Gen12LiveOperands.enemy(battle, Gen1DataPack))
        val bench = checkNotNull(Gen12LiveOperands.bench(battle.player, battle, Gen1DataPack))
        fun build(attacker: CalcParticipantState, defender: CalcParticipantState, inBattle: Boolean = true) =
            CalcRequestBoundary.build(
                profile = verified("gb_red"), trust = exactTrust(true), attacker = attacker, defender = defender,
                move = CalcMoveInput(name = "Psychic"), field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
                activeBattle = inBattle,
                battlePresence = if (inBattle) BattlePresence.OBSERVED else BattlePresence.NOT_OBSERVED
            )
        fun CalcParticipantState.withoutStats() = copy(gen12 = gen12!!.copy(finalStats = null))

        ready(build(player, enemy))
        ready(build(bench, enemy))
        ready(build(enemy, bench))
        // The record behind the battler is complete, yet it is not what is fighting: with the observed
        // stages, badges and burn applied on top it would be modified twice.
        for (outcome in listOf(
            build(player.withoutStats(), enemy), build(player, enemy.withoutStats()),
            build(player.withoutStats(), enemy, inBattle = false),
            // In a battle, a live read that does not say what it is counts as a battler.
            build(player.copy(gen12 = null), enemy), build(player, enemy.copy(gen12 = null))
        )) assertTrue("$outcome", CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in refusal(outcome))
    }

    @Test
    fun aBattlerThatIsNotItsPartyRecordGetsNoDamage() {
        // The party holds a level 50 Alakazam with these DVs.
        for (battle in listOf(
            liveBattle(editPlayer = { it.copy(level = 51) }),
            liveBattle(editPlayer = { it.copy(dvs = it.dvs.copy(attack = 11)) }),
            liveBattle(editPlayer = { it.copy(internalSpecies = gen1Species("Kadabra")) })
        )) assertTrue(CalcLimitation.GEN12_IDENTITY_CONFLICT in refusedLive(battle))
    }

    @Test
    fun aPartyOnlyLiveReadNeedsEveryFlagAndAnObservedOverworld() {
        val state = CalcInputPreparation.fromParsed(
            liveBattle()!!.player, "Alakazam", boosts = StatStages().toBoostStatBlock()
        )
        fun build(profile: RomHackProfile, presence: BattlePresence?) = CalcRequestBoundary.build(
            profile = profile, trust = exactTrust(false), attacker = state,
            defender = CalcParticipantState(species = "Snorlax", level = 50),
            move = CalcMoveInput(name = "Psychic"), field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = false, battlePresence = presence
        )
        val red = verified("gb_red")
        ready(build(red, BattlePresence.NOT_OBSERVED))
        for (profile in listOf(red.copy(isVerified = false), red.copy(memoryLayoutVerified = false))) {
            assertFalse(CalcCapabilityPolicy.isExactRuntimeVerified(profile, exactTrust(true)))
            assertTrue(CalcLimitation.LIVE_INPUTS_NOT_VERIFIED in refusal(build(profile, BattlePresence.NOT_OBSERVED)))
        }
        for (presence in listOf(null, BattlePresence.UNKNOWN, BattlePresence.OBSERVED)) {
            assertTrue("$presence", CalcLimitation.LIVE_INPUTS_NOT_VERIFIED in refusal(build(red, presence)))
        }
    }

    @Test
    fun aLiveGen2EstimateSaysThatBadgesAreMissing() {
        val battle = gen2Battle()
        val bodySlam = checkNotNull(Gen2DataPack.getMoveByName("Body Slam"))
        val shown = BattlePresentationBuilder.build(
            moveInfo = bodySlam, currentPp = 10, attacker = battle.player, defender = battle.enemy,
            profile = verified("gbc_crystal"), runtimeTrust = exactTrust(true),
            calculator = BattleDamageCalculator {
                parseCalcResponseJson(it, answer("gen2_gsc", 2, List(39) { roll -> 40 + roll }, hp = 150))
            },
            attackerStages = battle.playerStages, defenderStages = battle.enemyStages,
            dataPack = Gen2DataPack, gen12Battle = battle
        )
        assertEquals(DamageConfidence.ESTIMATE, shown.damageConfidence)
        assertTrue("adge boosts are not applied" in checkNotNull(shown.damageCaveat))
    }

    @Test
    fun aLiveReadIsRefusedOutOfBattleTooUnlessTheRomIsExact() {
        val mon = liveBattle()!!.player
        val state = CalcInputPreparation.fromParsed(mon, "Alakazam", boosts = StatStages().toBoostStatBlock())
        val outcome = CalcRequestBoundary.build(
            profile = profiles.getValue("gb_red"), trust = null, attacker = state,
            defender = CalcParticipantState(species = "Snorlax", level = 50),
            move = CalcMoveInput(name = "Psychic"), field = CalcFieldInput(gameType = CalcGameTypes.SINGLES),
            activeBattle = false, battlePresence = BattlePresence.NOT_OBSERVED
        )
        assertTrue(CalcLimitation.LIVE_INPUTS_NOT_VERIFIED in refusal(outcome))
    }

    @Test
    fun steelResistsGhostAndDarkOnlyInGen2() {
        assertEquals(0.5, Gen2DataPack.getEffectiveness(PokemonType.GHOST, PokemonType.STEEL), 0.0)
        assertEquals(0.5, Gen2DataPack.getEffectiveness(PokemonType.DARK, PokemonType.STEEL), 0.0)
        assertNotNull(Gen2DataPack.getSpeciesByName("Steelix"))
        assertNull(Gen1DataPack.getSpeciesByName("Steelix"))
    }
}
