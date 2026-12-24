package com.dualdex.calculator

import com.dualdex.battle.BattleDamageCalculator
import com.dualdex.battle.BattlePresentationBuilder
import com.dualdex.battle.BattlePresence
import com.dualdex.battle.DamageConfidence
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
import com.dualdex.pokemon.PokemonType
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
    fun burnReachesTheEngineOnceAndDirectStatsReplaceIt() {
        val burned = Gen12ManualSide("Tauros", isBurned = true)
        val snorlax = Gen12ManualSide("Snorlax")
        val computed = json(manual(CalcRuleset.GEN1_RBY, burned, snorlax, "Body Slam")).getJSONObject("attacker")
        assertEquals("brn", computed.getString("status"))
        // A stat typed in from the screen already includes the halving.
        val direct = json(
            manual(CalcRuleset.GEN1_RBY, burned.copy(directStats = mapOf(Gen12Stat.ATK to "60")), snorlax, "Body Slam")
        ).getJSONObject("attacker")
        assertFalse(direct.has("status"))
        assertEquals(60, direct.getJSONObject("liveStats").getInt("atk"))
        assertEquals(setOf("atk"), direct.getJSONObject("liveStats").keySet())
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
        assertEquals(129, attacker.getJSONObject("liveStats").getInt("spa"))
        assertEquals(105, attacker.getJSONObject("liveStats").getInt("spd"))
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
            init = { log += "init $it"; !failNext },
            evaluate = { "ok:$it" },
            cleanup = { log += "cleanup" }
        )
        assertTrue(host.ensure(CalcEngine.DEFAULT))
        assertEquals("ok:a", host.calculate(CalcEngine.DEFAULT, "a"))
        assertEquals("ok:b", host.calculate(CalcEngine.GEN12, "b"))
        assertEquals("ok:c", host.calculate(CalcEngine.GEN12, "c"))
        assertEquals(listOf("init DEFAULT", "cleanup", "init GEN12"), log)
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

    private fun liveBattle(playerStatus: Int = 0, enemyType: PokemonType = PokemonType.NORMAL) = Gen12LiveState.battle(
        Gen1BattleSnapshot(1, Gen1ActiveBattle(
            partyCount = 1, activePartySlot = 0, badgesMask = 0x40,
            player = battleMon("Alakazam", Gen1Stats(60, 60, 140, 303), PokemonType.PSYCHIC, playerStatus),
            playerStages = Gen1StatStages(0, 0, 0, 2, 0, 0),
            enemy = battleMon("Snorlax", Gen1Stats(120, 75, 40, 80), enemyType),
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

    private fun present(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        battle: com.dualdex.pokemon.gen12.Gen12LiveBattle = liveBattle()!!,
        seen: MutableList<DamageCalculationRequest> = mutableListOf()
    ) = BattlePresentationBuilder.build(
        moveInfo = psychic, currentPp = 10, attacker = battle.player, defender = battle.enemy, profile = profile,
        runtimeTrust = trust,
        calculator = BattleDamageCalculator {
            seen += it
            parseCalcResponseJson(it, answer("gen1_rby", 1, List(39) { roll -> 40 + roll }))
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
        assertEquals(DamageConfidence.UNAVAILABLE, present(verified, exactTrust(true), converted).damageConfidence)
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
