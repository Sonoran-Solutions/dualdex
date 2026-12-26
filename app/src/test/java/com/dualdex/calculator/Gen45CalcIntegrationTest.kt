package com.dualdex.calculator

import com.dualdex.battle.BattlePresence
import com.dualdex.pokemon.nds.NdsActiveBattle
import com.dualdex.pokemon.nds.NdsBattleSnapshot
import com.dualdex.pokemon.nds.NdsBattler
import com.dualdex.pokemon.nds.NdsDrayanoOverrides
import com.dualdex.pokemon.nds.NdsGender
import com.dualdex.pokemon.nds.NdsLiveState
import com.dualdex.pokemon.nds.NdsMoveSlot
import com.dualdex.pokemon.nds.NdsPartySnapshot
import com.dualdex.pokemon.nds.NdsPartyStats
import com.dualdex.pokemon.nds.NdsPokemon
import com.dualdex.pokemon.nds.NdsSideState
import com.dualdex.pokemon.nds.NdsStatBytes
import com.dualdex.pokemon.nds.NdsStatStages
import com.dualdex.pokemon.nds.NdsStats
import com.dualdex.pokemon.nds.NdsStatus
import com.dualdex.pokemon.nds.NdsWeather
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.system.SystemId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Gen 4/5 from the typed or memory-read inputs to the parsed answer of the shipped
 * `gen45_calc_bundle.js`. Expected rolls are the literals of `native/tests/test_js_calc_gen45.c`, whose
 * reference formulas share no code with the bundle.
 */
class Gen45CalcIntegrationTest {
    private val root = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
        .first { File(it, "app/src/main/assets/gen45_calc_bundle.js").isFile }
    private val profiles = ProfileLoader.loadAllProfilesValidated(File(root, "app/src/main/assets/profiles"))
        .profiles.associateBy { it.id }

    // --- harness -------------------------------------------------------------------------------

    /** Runs one serialized request in the shipped bundle, as the native engine does. */
    private fun runBundle(json: String): String {
        val process = ProcessBuilder(
            "node", File(root, "tools/calc-bundler/run_production_request.js").path,
            File(root, "app/src/main/assets/gen45_calc_bundle.js").path
        ).redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.write(json) }
        val output = process.inputStream.bufferedReader().readText()
        assertTrue("node did not exit", process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(output, 0, process.exitValue())
        return output
    }

    private fun engine(request: DamageCalculationRequest): DamageCalculationResponse =
        parseCalcResponseJson(request, runBundle(buildCalcRequestJson(request)))

    private fun neverRun(request: DamageCalculationRequest): DamageCalculationResponse =
        throw AssertionError("a refused request reached the engine: $request")

    private fun ready(outcome: CalcRequestOutcome?): CalcRequestOutcome.Ready {
        val refusal = (outcome as? CalcRequestOutcome.Refused)?.verdict?.blockingLimitations
        assertTrue("expected Ready, got $refusal", outcome is CalcRequestOutcome.Ready)
        return outcome as CalcRequestOutcome.Ready
    }

    private fun assertRefused(outcome: CalcRequestOutcome?, vararg reasons: CalcLimitation) {
        assertTrue("expected Refused, got $outcome", outcome is CalcRequestOutcome.Refused)
        val verdict = (outcome as CalcRequestOutcome.Refused).verdict
        assertNull(verdict.request)
        reasons.forEach { assertTrue("$it not in ${verdict.blockingLimitations}", it in verdict.blockingLimitations) }
        assertFalse(CalcAuthorizedExecution.calculate(verdict, ::neverRun).success)
    }

    private fun run(outcome: CalcRequestOutcome?): DamageCalculationResponse {
        val ready = ready(outcome)
        assertEquals("Gen 4/5 results always stay estimates", CalcSupport.ESTIMATED, ready.verdict.support)
        val result = CalcAuthorizedExecution.calculate(ready.verdict, ::engine)
        assertTrue("${result.error}", result.success)
        return result
    }

    private fun json(ready: CalcRequestOutcome.Ready) = JSONObject(buildCalcRequestJson(ready.request))

    // --- manual inputs -------------------------------------------------------------------------

    private fun mon(species: String, types: List<String> = emptyList()) =
        Gen45ManualSide(species = species, level = "100", types = types)

    private val garchomp = mon("Garchomp").copy(nature = "Jolly", evs = mapOf(Gen45Stat.ATK to "252"))

    private fun manual(
        ruleset: CalcRuleset, attacker: Gen45ManualSide, defender: Gen45ManualSide, move: String,
        isDoubles: Boolean = false, field: CalcGen45Field = CalcGen45Field()
    ) = Gen45ManualInput(ruleset, attacker, defender, move, isDoubles = isDoubles, field = field)

    private fun outcome(input: Gen45ManualInput): CalcRequestOutcome {
        val built = Gen45ManualCalc.build(input)
        assertTrue("$built", built is Gen45ManualCalc.Built.Request)
        return (built as Gen45ManualCalc.Built.Request).outcome
    }

    @Test
    fun manualSinglesReproduceTheReferenceRollsInBothGenerations() {
        val gen4 = outcome(manual(CalcRuleset.GEN4_NDS, garchomp, mon("Metagross"), "Outrage"))
        val sent = json(ready(gen4))
        assertEquals(setOf("gen", "attacker", "defender", "move", "field"), sent.keys().asSequence().toSet())
        assertEquals(4, sent.getInt("gen"))
        assertEquals("Singles", sent.getJSONObject("field").getString("gameType"))
        assertEquals(100, sent.getJSONObject("attacker").getInt("level"))
        assertEquals("Jolly", sent.getJSONObject("attacker").getString("nature"))
        assertEquals(252, sent.getJSONObject("attacker").getJSONObject("evs").getInt("atk"))
        assertEquals(31, sent.getJSONObject("defender").getJSONObject("ivs").getInt("hp"))
        assertEquals(CalcRuleset.GEN4_NDS, ready(gen4).verdict.ruleset)
        run(gen4).let {
            assertEquals(listOf(78, 79, 80, 81, 82, 83, 84, 85, 86, 87, 87, 89, 90, 90, 91, 93), it.range)
            assertEquals(listOf(78, 93), listOf(it.minDamage, it.maxDamage))
            assertEquals(listOf("Garchomp", "Metagross", "Outrage"), listOf(it.attackerName, it.defenderName, it.moveName))
            assertEquals("80 base HP at level 100", 301, it.defenderMaxHP)
        }

        val gen5 = outcome(manual(CalcRuleset.GEN5_NDS, garchomp, mon("Hydreigon"), "Outrage"))
        assertEquals(5, json(ready(gen5)).getInt("gen"))
        assertEquals(CalcRuleset.GEN5_NDS, ready(gen5).verdict.ruleset)
        assertEquals(
            listOf(428, 434, 440, 444, 450, 456, 458, 464, 470, 474, 480, 486, 488, 494, 500, 506), run(gen5).range
        )
    }

    @Test
    fun manualDoublesReproduceTheReferenceRollsInBothGenerations() {
        val helped = CalcGen45Field(attackerSide = CalcGen45Side(isHelpingHand = true))
        fun earthquake(ruleset: CalcRuleset, field: CalcGen45Field = CalcGen45Field()) =
            outcome(manual(ruleset, garchomp, mon("Metagross"), "Earthquake", isDoubles = true, field = field))

        val sent = json(ready(earthquake(CalcRuleset.GEN4_NDS, helped))).getJSONObject("field")
        assertEquals("Doubles", sent.getString("gameType"))
        assertTrue(sent.getJSONObject("attackerSide").getBoolean("isHelpingHand"))
        assertEquals(
            "spread move at 3/4",
            listOf(194, 198, 198, 200, 204, 206, 210, 210, 212, 216, 218, 218, 222, 224, 228, 230),
            run(earthquake(CalcRuleset.GEN4_NDS)).range
        )
        assertEquals(
            listOf(294, 296, 300, 306, 308, 312, 314, 318, 320, 326, 330, 332, 336, 338, 342, 348),
            run(earthquake(CalcRuleset.GEN4_NDS, helped)).range
        )
        assertEquals(
            listOf(290, 294, 300, 302, 306, 308, 312, 314, 318, 324, 326, 330, 332, 336, 338, 344),
            run(earthquake(CalcRuleset.GEN5_NDS, helped)).range
        )

        val guarded = CalcGen45Field(defenderSide = CalcGen45Side(isFriendGuard = true))
        fun outrage(ruleset: CalcRuleset) =
            outcome(manual(ruleset, garchomp, mon("Metagross"), "Outrage", isDoubles = true, field = guarded))
        assertEquals(
            listOf(58, 59, 60, 61, 61, 62, 63, 64, 64, 65, 65, 67, 67, 67, 68, 70), run(outrage(CalcRuleset.GEN5_NDS)).range
        )
        assertRefused(outrage(CalcRuleset.GEN4_NDS), CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        assertRefused(
            outcome(manual(CalcRuleset.GEN4_NDS, garchomp, mon("Metagross"), "Earthquake", field = helped)),
            CalcLimitation.FIELD_CONDITION_NOT_MODELLED
        )
    }

    @Test
    fun theCalcTabTextComesFromTheSameAuthorizedResult() {
        val text = Gen45ManualCalc.evaluate(
            manual(CalcRuleset.GEN4_NDS, garchomp, mon("Metagross"), "Outrage"), calculate = ::engine
        )
        assertTrue(text, text.startsWith(CalcResultPresentation.ESTIMATED_PREFIX))
        assertTrue(text, "78 - 93 HP (25.9 - 30.8%)" in text)
        assertEquals(
            "Attacker level must be 1 to 100",
            Gen45ManualCalc.evaluate(
                manual(CalcRuleset.GEN4_NDS, garchomp.copy(level = "101"), mon("Metagross"), "Outrage"), calculate = ::neverRun
            )
        )
        val refused = Gen45ManualCalc.evaluate(
            manual(CalcRuleset.GEN4_NDS, mon("Garchomp").copy(ability = "Pixilate"), mon("Metagross"), "Outrage"),
            calculate = ::neverRun
        )
        assertTrue(refused, "the ability does not exist in this generation" in refused)
    }

    @Test
    fun contentOfALaterGenerationIsRefused() {
        assertEquals(
            Gen45ManualCalc.Built.Invalid("Defender: choose a Gen 4 Pokemon"),
            Gen45ManualCalc.build(manual(CalcRuleset.GEN4_NDS, garchomp, mon("Hydreigon"), "Outrage"))
        )
        assertRefused(
            outcome(manual(CalcRuleset.GEN4_NDS, garchomp.copy(item = "Dragon Gem"), mon("Metagross"), "Outrage")),
            CalcLimitation.GEN45_ITEM_NOT_IN_GAME
        )
        assertRefused(
            outcome(manual(CalcRuleset.GEN5_NDS, mon("Cloyster"), mon("Metagross"), "Icicle Spear")),
            CalcLimitation.GEN45_MOVE_INPUT_MISSING
        )
    }

    private val lv50Blissey = Gen45ManualSide(species = "Blissey")

    @Test
    fun acrobaticsCountsAHeldItemTheEngineDoesNotKnow() {
        fun crobat(item: String, move: String = "Acrobatics") =
            outcome(manual(CalcRuleset.GEN5_NDS, Gen45ManualSide(species = "Crobat", item = item), lv50Blissey, move))

        val leftovers = run(crobat("Leftovers"))
        assertEquals(listOf(114, 135, 55), leftovers.let { listOf(it.minDamage, it.maxDamage, it.movePower) })
        val empty = run(crobat(""))
        assertEquals(listOf(228, 268, 110), empty.let { listOf(it.minDamage, it.maxDamage, it.movePower) })
        for (item in listOf("Exp. Share", "Lucky Egg", "Soothe Bell", "amulet coin")) {
            val sent = json(ready(crobat(item))).getJSONObject("attacker")
            assertTrue(item, sent.getBoolean("hasInertHeldItem"))
            assertFalse(item, sent.has("item"))
            assertEquals(item, leftovers.range, run(crobat(item)).range)
        }
        // What Fling and Natural Gift do depends on which item it is.
        for (move in listOf("Fling", "Natural Gift")) {
            assertRefused(crobat("Lucky Egg", move), CalcLimitation.GEN45_MOVE_INPUT_MISSING)
        }
    }

    @Test
    fun klutzDoesNotMakeAcrobaticsForgetTheHeldItem() {
        fun swoobat(ability: String, item: String) = run(
            outcome(
                manual(
                    CalcRuleset.GEN5_NDS, Gen45ManualSide(species = "Swoobat", ability = ability, item = item),
                    lv50Blissey, "Acrobatics"
                )
            )
        ).let { listOf(it.minDamage, it.maxDamage, it.movePower) }

        assertEquals(listOf(160, 189, 110), swoobat("Klutz", ""))
        for (item in listOf("Lucky Egg", "Leftovers", "Macho Brace", "Flying Gem")) {
            assertEquals(item, listOf(81, 96, 55), swoobat("Klutz", item))
        }
        assertEquals(listOf(81, 96, 55), swoobat("Unaware", "Lucky Egg"))
        assertEquals("a gem that is used up", 110, swoobat("Unaware", "Flying Gem").last())
    }

    @Test
    fun movesThatAlwaysCritAreAcceptedAndSaidToCrit() {
        fun input(move: String, defender: Gen45ManualSide = lv50Blissey, isCrit: Boolean = false) =
            manual(CalcRuleset.GEN5_NDS, Gen45ManualSide(species = "Cloyster"), defender, move).copy(isCrit = isCrit)

        for ((move, range) in mapOf("Frost Breath" to (33 to 39), "Storm Throw" to (234 to 276))) {
            val result = run(outcome(input(move)))
            assertEquals(move, range, result.minDamage to result.maxDamage)
            assertTrue(move, result.isCrit)
            val text = Gen45ManualCalc.evaluate(input(move), calculate = ::engine)
            assertTrue(text, "Critical Hit: always, for this move" in text)
        }
        val armored = input("Storm Throw", lv50Blissey.copy(ability = "Battle Armor"))
        assertFalse(run(outcome(armored)).isCrit)
        val prevented = Gen45ManualCalc.evaluate(armored.copy(isCrit = true), calculate = ::engine)
        assertTrue(prevented, "Critical Hit: not possible here" in prevented)

        // Any other move that comes back as an unrequested critical hit is not the one asked for.
        val surf = ready(outcome(input("Surf")))
        val answer = JSONObject(runBundle(buildCalcRequestJson(surf.request)))
        assertFalse(parseCalcResponseJson(surf.request, answer.put("isCrit", true).toString()).success)
    }

    @Test
    fun multiHitMovesShowEachHitInsteadOfSynchronizedTotals() {
        val input = manual(CalcRuleset.GEN5_NDS, Gen45ManualSide(species = "Cloyster"), lv50Blissey, "Rock Blast").copy(hits = "2")
        val result = run(outcome(input))
        assertEquals(74 to 88, result.minDamage to result.maxDamage)
        assertEquals(2, result.hitRolls.size)
        assertTrue(result.hitRolls.all { 37 in it && 38 in it })
        assertFalse("37 + 38 is possible but not a sum at equal roll index", 75 in result.range)

        val text = Gen45ManualCalc.evaluate(input, calculate = ::engine)
        assertTrue(text, "Rolls of each of the 2 hits: ${result.hitRolls.first()}" in text)
        assertTrue(text, "Total of 2 hits: 74 to 88. Each hit rolls separately" in text)
        assertFalse(text, "Damage Rolls" in text || "${result.range}" in text)
    }

    @Test
    fun extremeValuesNeitherWrapNorOverflow() {
        fun extreme(ruleset: CalcRuleset) = manual(
            ruleset,
            mon("Garchomp").copy(
                ability = "Huge Power", stages = mapOf(Gen45Stat.ATK to "6"), directStats = mapOf(Gen45Stat.ATK to "999")
            ),
            mon("Blissey").copy(directStats = mapOf(Gen45Stat.DEF to "1")), "Earthquake"
        ).copy(isCrit = true, movePower = "255")

        val gen4 = run(outcome(extreme(CalcRuleset.GEN4_NDS)))
        assertEquals(4_365_313 to 5_135_664, gen4.minDamage to gen4.maxDamage)
        assertEquals(651, gen4.defenderMaxHP)
        val text = Gen45ManualCalc.damageText(gen4)
        assertEquals("4365313 - 5135664 HP (670554.9 - 788888.4%)", text)
        assertTrue("same percentages as the engine", "(670554.9 - 788888.4%)" in gen4.desc)

        val gen5 = CalcAuthorizedExecution.calculate(ready(outcome(extreme(CalcRuleset.GEN5_NDS))).verdict, ::engine)
        assertFalse(gen5.success)
        assertTrue("${gen5.error}", "exceed the damage range" in gen5.error.orEmpty())
    }

    // --- hacks ---------------------------------------------------------------------------------

    @Test
    fun aHackStaysNamedWhetherOrNotFairyIsUsed() {
        val hacks = listOf("nds_sacred_gold_storm_silver", "nds_platinum_kaizo", "nds_renegade_platinum")
        for (id in hacks) {
            val hack = NdsDrayanoOverrides.forProfile(id)!!
            assertEquals(id, Gen45CalcInputs.manualProfile(CalcRuleset.GEN4_NDS, hack = hack).id)
            val input = manual(CalcRuleset.GEN4_NDS, garchomp, mon("Metagross"), "Outrage").copy(hack = hack)
            assertTrue(id, CalcLimitation.GEN45_HACK_DATA_NOT_INCLUDED in ready(outcome(input)).verdict.limitations)
            val text = Gen45ManualCalc.evaluate(input, calculate = ::engine)
            assertTrue(text, "stats, types, abilities and moves are not included: the original game's values" in text)
        }
        // Fairy asked for in a hack without it means the hack of that generation that has it.
        val sacredGold = NdsDrayanoOverrides.forProfile("nds_sacred_gold_storm_silver")
        val withFairy = manual(CalcRuleset.GEN4_NDS, garchomp, mon("Metagross"), "Outrage", field = fairy).copy(hack = sacredGold)
        assertTrue(CalcLimitation.GEN45_HACK_DATA_NOT_INCLUDED in ready(outcome(withFairy)).verdict.limitations)
        // A hack of the other generation has no say, and a retail game has nothing to disclose.
        assertEquals("nds_black2", Gen45CalcInputs.manualProfile(CalcRuleset.GEN5_NDS, hack = sacredGold).id)
        val retail = ready(outcome(manual(CalcRuleset.GEN4_NDS, garchomp, mon("Metagross"), "Outrage")))
        assertFalse(CalcLimitation.GEN45_HACK_DATA_NOT_INCLUDED in retail.verdict.limitations)
    }

    // --- Fairy overrides -----------------------------------------------------------------------

    private val fairy = CalcGen45Field(hasFairyType = true)

    @Test
    fun theFairyOverrideAppliesTheHacksTypingsAndMovesWhenEnabled() {
        val moonblast = outcome(manual(CalcRuleset.GEN4_NDS, mon("Togekiss"), mon("Garchomp"), "Moonblast", field = fairy))
        assertEquals(NdsDrayanoOverrides.RENEGADE_PLATINUM.profileId, Gen45CalcInputs.manualProfile(CalcRuleset.GEN4_NDS, true).id)
        val sent = json(ready(moonblast))
        assertTrue(sent.getBoolean("allowFairyOverride"))
        assertTrue(sent.getJSONObject("move").getBoolean("isCustom"))
        assertEquals(
            listOf("Fairy", "Flying"),
            sent.getJSONObject("attacker").getJSONObject("overrides").getJSONArray("types").let { a -> List(a.length()) { a.getString(it) } }
        )
        assertTrue(CalcLimitation.GEN45_FAIRY_VALUES_ASSUMED in ready(moonblast).verdict.limitations)
        assertEquals(
            listOf(272, 276, 278, 284, 288, 290, 294, 296, 300, 302, 306, 308, 312, 314, 318, 324), run(moonblast).range
        )
        assertEquals(
            listOf(540, 552, 556, 564, 568, 576, 580, 588, 592, 600, 604, 612, 616, 624, 628, 640),
            run(outcome(manual(CalcRuleset.GEN5_NDS, mon("Gardevoir"), mon("Hydreigon"), "Moonblast", field = fairy))).range
        )
        val immune = run(outcome(manual(CalcRuleset.GEN4_NDS, garchomp, mon("Togekiss"), "Outrage", field = fairy)))
        assertEquals("Dragon does nothing to Fairy", List(16) { 0 }, immune.range)
    }

    @Test
    fun fairyIsRefusedAtEveryLayerWhenDisabled() {
        for (ruleset in listOf(CalcRuleset.GEN4_NDS, CalcRuleset.GEN5_NDS)) {
            assertTrue(
                Gen45ManualCalc.build(manual(ruleset, mon("Togekiss"), mon("Garchomp"), "Moonblast"))
                    is Gen45ManualCalc.Built.Invalid
            )
            assertRefused(
                outcome(manual(ruleset, garchomp, mon("Togekiss", listOf("Fairy", "Flying")), "Outrage")),
                CalcLimitation.GEN45_FAIRY_NOT_IN_GAME
            )
        }
        val stock = ready(outcome(manual(CalcRuleset.GEN4_NDS, garchomp, mon("Togekiss"), "Outrage")))
        assertFalse(json(stock).has("allowFairyOverride"))
        assertTrue("Normal/Flying takes Dragon damage", run(stock).minDamage > 0)

        // The flag asked for on a game that has no Fairy type.
        val enabled = ready(outcome(manual(CalcRuleset.GEN4_NDS, mon("Togekiss"), mon("Garchomp"), "Moonblast", field = fairy)))
        for (id in listOf("nds_platinum", "nds_sacred_gold_storm_silver")) {
            assertRefused(
                CalcRequestBoundary.build(profiles.getValue(id), null, enabled.request), CalcLimitation.GEN45_FAIRY_NOT_IN_GAME
            )
        }
        // The engine itself refuses the same operands without the flag.
        val withoutFlag = json(enabled).apply { remove("allowFairyOverride") }.toString()
        val answer = parseCalcResponseJson(enabled.request, runBundle(withoutFlag))
        assertFalse(answer.success)
        assertTrue("${answer.error}", "allowFairyOverride" in answer.error.orEmpty())
    }

    // --- live reads ----------------------------------------------------------------------------

    private val sha = "d".repeat(64)
    private val noSide = NdsSideState(false, false, false, false, false, 0, 0, 0, 0, 0, 0, 0, 0)

    private fun battler(side: Int, species: Int, types: Pair<Int, Int>, ability: Int, stats: NdsStats, hp: Int, maxHp: Int) =
        NdsBattler(
            side = side, partySlot = 0, species = species, form = 0, isShiny = false, gender = NdsGender.MALE, heldItem = 0,
            ability = ability, type1 = types.first, type2 = types.second, level = 100, currentHp = hp, maxHp = maxHp,
            stats = stats, moves = listOf(NdsMoveSlot(OUTRAGE, 10)) + List(3) { NdsMoveSlot(0, 0) },
            stages = NdsStatStages(0, 0, 0, 0, 0, 0, 0), status = NdsStatus(0), volatileRaw = 0, isTransformed = false,
            isIllusion = false, hasSubstitute = false, substituteHp = 0
        )

    /** The operands of the reference case "liveStats replace derived stats and stages still apply". */
    private val liveGarchomp = battler(0, 445, 16 to 4, 8, NdsStats(300, 226, 240, 196, 206), 357, 357)
        .let { it.copy(stages = it.stages.copy(attack = 1)) }
    private val liveSwampert = battler(1, 260, 11 to 4, 67, NdsStats(256, 200, 156, 206, 216), 399, 400)

    private fun live(
        attacker: NdsBattler = liveGarchomp, defender: NdsBattler = liveSwampert, weather: NdsWeather = NdsWeather.NONE,
        opponentSide: NdsSideState = noSide, party: NdsPartySnapshot? = NdsPartySnapshot(emptyList())
    ) = NdsLiveState(
        party,
        NdsBattleSnapshot(
            NdsActiveBattle(false, listOf(attacker, defender), weather, false, 0, 0, 0, noSide, opponentSide)
        )
    )

    /** A shipped profile as the production loader returns it once its ROM hash and layouts were proven. */
    private fun proven(id: String, battle: Boolean = true): RomHackProfile {
        val json = JSONObject(File(root, "app/src/main/assets/profiles/$id.json").readText())
            .put("sha256Hashes", listOf(sha)).put("isVerified", true).put("memoryLayoutVerified", true)
            .put("battleStateReadVerified", battle)
        val loaded = ProfileLoader.loadAllProfilesValidated(mapOf("$id.json" to json.toString()))
        assertTrue("$id: $loaded", loaded.profiles.size == 1)
        return loaded.profiles.single()
    }

    private fun exactTrust(profile: RomHackProfile, hash: String = profile.sha256Hashes.first()) =
        RuntimeRomTrust.from(RomCompatibility.verified(profile, hash), hash)

    private fun build(profile: RomHackProfile, trust: RuntimeRomTrust?, live: NdsLiveState = live()) =
        Gen45LiveCalc.build(profile, trust, live, attackerPosition = 0, defenderPosition = 1, moveId = OUTRAGE)

    private fun partyMon(currentHp: Int = 300, isEgg: Boolean = false) = NdsPokemon(
        pid = 1, otId = 1, otSecretId = 1, isShiny = false, species = 445, heldItem = 0, experience = 0, friendship = 255,
        ability = 8, hasHiddenAbility = false, nature = 13, moves = emptyList(), ppUps = emptyList(),
        ivs = NdsStatBytes(31, 31, 31, 31, 31, 31), evs = NdsStatBytes(0, 252, 0, 0, 0, 0), isEgg = isEgg, isNicknamed = false,
        isFatefulEncounter = false, gender = NdsGender.MALE, form = 0, pokerus = 0, nickname = "", otName = "",
        party = NdsPartyStats(NdsStatus(0), 100, currentHp, 357, NdsStats(359, 226, 333, 176, 206))
    )

    @Test
    fun noShippedDsProfileMayBeReadLive() {
        val nds = profiles.values.filter { it.system == SystemId.NDS }
        assertEquals(13, nds.size)
        val idle = NdsLiveState(NdsPartySnapshot(listOf(partyMon())), NdsBattleSnapshot(null))
        for (profile in nds) {
            // Even a trust object that claims everything cannot stand in for the profile's own flags.
            val claimed = exactTrust(proven(profile.id))
            for (trust in listOf(null, claimed)) {
                assertRefused(build(profile, trust), CalcLimitation.LIVE_INPUTS_NOT_VERIFIED)
                assertEquals(
                    Gen45LiveCalc.NOT_READABLE, Gen45LiveCalc.describe(profile, trust, live(), ::neverRun)
                )
                assertTrue(Gen45LiveCalc.partyAttackers(profile, trust, idle).isEmpty())
            }
        }
    }

    @Test
    fun aLiveBattleNeedsTheExactRomAndAProvenBattleLayout() {
        val platinum = proven("nds_platinum")
        val exact = exactTrust(platinum)
        val untrusted = listOf(
            null, exact.copy(matchMethod = ProfileMatchMethod.BASE_GAME_FALLBACK), exact.copy(activeRomSha256 = "0".repeat(64)),
            exact.copy(memoryLayoutVerified = false), exact.copy(battleStateReadVerified = false)
        )
        for (trust in untrusted) {
            assertRefused(build(platinum, trust), CalcLimitation.LIVE_INPUTS_NOT_VERIFIED)
            assertEquals(Gen45LiveCalc.NOT_READABLE, Gen45LiveCalc.describe(platinum, trust, live(), ::neverRun))
        }
        val partyOnly = proven("nds_platinum", battle = false)
        assertRefused(build(partyOnly, exactTrust(partyOnly)), CalcLimitation.LIVE_INPUTS_NOT_VERIFIED)
        assertRefused(build(partyOnly, exact), CalcLimitation.LIVE_INPUTS_NOT_VERIFIED)
    }

    @Test
    fun aGen5BattleIsRefusedEvenWithEveryFlagSet() {
        for (id in listOf("nds_black", "nds_white", "nds_black2", "nds_white2", "nds_blaze_black2_volt_white2_redux")) {
            val profile = proven(id)
            val trust = exactTrust(profile)
            assertTrue("the gate under test is not the trust gate", trust.mayReadBattleState)
            assertRefused(build(profile, trust), CalcLimitation.GEN45_GEN5_BATTLE_UNAVAILABLE)
            assertEquals(
                Gen45LiveCalc.GEN5_BATTLE_NOT_READABLE, Gen45LiveCalc.describe(profile, trust, live(), ::neverRun)
            )
        }
        val header = File(root, "native/src/nds_gen5_reader.c").readText()
        assertTrue("the native reader has the same gate", "!layout->battle.available" in header)
    }

    @Test
    fun aProvenGen4BattleSendsTheValuesReadFromMemory() {
        val platinum = proven("nds_platinum")
        val trust = exactTrust(platinum)
        val outcome = build(platinum, trust)
        val sent = json(ready(outcome))
        sent.getJSONObject("attacker").let {
            assertEquals(300, it.getJSONObject("liveStats").getInt("atk"))
            assertEquals(1, it.getJSONObject("boosts").getInt("atk"))
            assertEquals("Sand Veil", it.getString("ability"))
            assertEquals(listOf("Dragon", "Ground"), it.getJSONObject("overrides").getJSONArray("types").let { a -> List(a.length()) { i -> a.getString(i) } })
        }
        sent.getJSONObject("defender").let {
            assertEquals(400, it.getJSONObject("liveStats").getInt("hp"))
            assertEquals(200, it.getJSONObject("liveStats").getInt("def"))
            assertEquals(399, it.getInt("curHP"))
        }
        assertTrue(CalcLimitation.GEN45_LIVE_EFFECTS_UNREAD in ready(outcome).verdict.limitations)
        val rolls = listOf(289, 294, 297, 300, 303, 307, 310, 313, 318, 321, 324, 327, 331, 334, 337, 342)
        run(outcome).let {
            assertEquals(rolls, it.range)
            assertEquals(400, it.defenderMaxHP)
        }
        val text = Gen45LiveCalc.describe(platinum, trust, live(), ::engine)!!
        assertTrue(text, "Garchomp vs. Swampert\n  Outrage: 289 - 342 HP (72.2 - 85.5%)" in text)

        val screened = run(build(platinum, trust, live(opponentSide = noSide.copy(reflect = true, reflectTurns = 3))))
        assertTrue("Reflect is read from the battle", screened.maxDamage in rolls.last() / 2 - 2..rolls.last() / 2 + 2)
        assertNull("no battle, nothing to describe", Gen45LiveCalc.describe(platinum, trust, NdsLiveState(null, null), ::neverRun))
    }

    @Test
    fun aLiveHackBattleSaysThatRetailDataIsAssumed() {
        val disclosure = CalcCapabilityVerdict.describe(CalcLimitation.GEN45_HACK_DATA_NOT_INCLUDED)
        for (id in listOf("nds_platinum_kaizo", "nds_sacred_gold_storm_silver", "nds_renegade_platinum")) {
            val profile = proven(id)
            val trust = exactTrust(profile)
            val limitations = ready(build(profile, trust)).verdict.limitations
            assertTrue(id, CalcLimitation.GEN45_HACK_DATA_NOT_INCLUDED in limitations)
            val text = Gen45LiveCalc.describe(profile, trust, live(), ::engine)!!
            assertTrue(text, text.startsWith("${CalcResultPresentation.ESTIMATED_PREFIX} — read from the battle; "))
            assertTrue(text, "Outrage: 289 - 342 HP (72.2 - 85.5%)" in text)
            for (limitation in limitations) assertTrue("$limitation: $text", CalcCapabilityVerdict.describe(limitation) in text)
            assertEquals("said once: $text", 2, text.split(disclosure).size)
        }
        val platinum = proven("nds_platinum")
        val retail = Gen45LiveCalc.describe(platinum, exactTrust(platinum), live(), ::engine)!!
        assertFalse(retail, disclosure in retail)
        assertTrue(retail, CalcCapabilityVerdict.describe(CalcLimitation.GEN45_LIVE_EFFECTS_UNREAD) in retail)
    }

    @Test
    fun sharedLimitationsAreSaidOnceWhicheverMovesAreRefused() {
        fun knowing(vararg moves: Int) =
            liveGarchomp.copy(moves = List(4) { NdsMoveSlot(moves.getOrElse(it) { 0 }, 10) })
        val damage = "Outrage: 289 - 342 HP (72.2 - 85.5%)"
        val refusal = "Swords Dance: no result — ${CalcCapabilityVerdict.describe(CalcLimitation.GEN45_MOVE_NOT_MODELLED)}"
        val hacks = listOf("nds_platinum_kaizo", "nds_sacred_gold_storm_silver", "nds_renegade_platinum")
        for (id in hacks + "nds_platinum") {
            val profile = proven(id)
            fun lines(attacker: NdsBattler): List<String> {
                val text = Gen45LiveCalc.describe(profile, exactTrust(profile), live(attacker), ::engine)!!
                val expected = mapOf(
                    CalcLimitation.GEN45_HACK_DATA_NOT_INCLUDED to if (id in hacks) 1 else 0,
                    CalcLimitation.GEN45_ESTIMATED_ENGINE to 1,
                    CalcLimitation.GEN45_LIVE_EFFECTS_UNREAD to 1
                )
                for ((limitation, count) in expected) {
                    val disclosure = CalcCapabilityVerdict.describe(limitation)
                    assertEquals("$id $limitation: $text", count, text.split(disclosure).size - 1)
                    assertEquals("$id $limitation in the headline", count == 1, disclosure in text.lines().first())
                }
                return text.lines().drop(2).map { it.trim() }
            }
            assertEquals(id, listOf(damage, refusal), lines(knowing(OUTRAGE, SWORDS_DANCE)))
            assertEquals(id, listOf(refusal, damage), lines(knowing(SWORDS_DANCE, OUTRAGE)))
            assertEquals(id, listOf(refusal), lines(knowing(SWORDS_DANCE)))
            lines(knowing(OUTRAGE, EARTHQUAKE)).let {
                assertEquals(id, damage, it.first())
                assertTrue("$id: $it", it.size == 2 && Regex("Earthquake: \\d+ - \\d+ HP \\(.*%\\)").matches(it.last()))
            }
        }
    }

    @Test
    fun liveValuesThatCannotBeTrustedOrNamedAreRefused() {
        val platinum = proven("nds_platinum")
        val trust = exactTrust(platinum)
        fun refused(reason: CalcLimitation, attacker: NdsBattler = liveGarchomp, defender: NdsBattler = liveSwampert) =
            assertRefused(build(platinum, trust, live(attacker, defender)), reason)

        refused(CalcLimitation.GEN45_BATTLER_FAINTED, defender = liveSwampert.copy(currentHp = 0))
        refused(CalcLimitation.STAT_VALUES_OUT_OF_RANGE, defender = liveSwampert.copy(currentHp = 401))
        refused(CalcLimitation.STAT_VALUES_OUT_OF_RANGE, attacker = liveGarchomp.copy(stats = NdsStats(1000, 1, 1, 1, 1)))
        refused(CalcLimitation.LEVEL_OUT_OF_RANGE, attacker = liveGarchomp.copy(level = 101))
        refused(
            CalcLimitation.BOOSTS_OUT_OF_RANGE, attacker = liveGarchomp.copy(stages = liveGarchomp.stages.copy(attack = 7))
        )
        refused(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN, attacker = liveGarchomp.copy(ability = 124))
        refused(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN, attacker = liveGarchomp.copy(heldItem = 65535))
        refused(CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED, defender = liveSwampert.copy(type1 = 9))
        refused(CalcLimitation.GEN45_SUBSTITUTE_UP, defender = liveSwampert.copy(hasSubstitute = true, substituteHp = 100))
        assertNull("species outside Gen 4", build(platinum, trust, live(defender = liveSwampert.copy(species = 494))))
        assertNull("fog has no calculator weather", build(platinum, trust, live(weather = NdsWeather.FOG)))
    }

    @Test
    fun aZeroStatReadFromTheGameIsNeverReplacedByAComputedOne() {
        val platinum = proven("nds_platinum")
        val trust = exactTrust(platinum)
        val zeroes = listOf(
            NdsStats(0, 226, 240, 196, 206), NdsStats(300, 0, 240, 196, 206), NdsStats(300, 226, 0, 196, 206),
            NdsStats(300, 226, 240, 0, 206), NdsStats(300, 226, 240, 196, 0)
        )
        for (stats in zeroes) {
            assertRefused(
                build(platinum, trust, live(attacker = liveGarchomp.copy(stats = stats))), CalcLimitation.STAT_VALUES_OUT_OF_RANGE
            )
            assertRefused(
                build(platinum, trust, live(defender = liveSwampert.copy(stats = stats))), CalcLimitation.STAT_VALUES_OUT_OF_RANGE
            )
        }
        // Even operands built around the check keep the 0, which the engine refuses.
        val operands = ready(build(platinum, trust)).request.gen45Operands!!
        val input = operands.attacker.input
        val zeroed = operands.copy(
            attacker = operands.attacker.copy(input = input.copy(gen45 = input.gen45!!.copy(stats = input.gen45!!.stats!!.copy(atk = 0))))
        ).toJson()
        assertEquals(0, zeroed.getJSONObject("attacker").getJSONObject("liveStats").getInt("atk"))
        assertFalse(JSONObject(runBundle(zeroed.toString())).getBoolean("success"))
        // Typed values keep meaning "computed" where they are blank.
        val typed = mon("Garchomp").copy(directStats = mapOf(Gen45Stat.ATK to "300"))
        val sent = json(ready(outcome(manual(CalcRuleset.GEN4_NDS, typed, mon("Metagross"), "Outrage"))))
        assertEquals(setOf("atk"), sent.getJSONObject("attacker").getJSONObject("liveStats").keys().asSequence().toSet())
    }

    @Test
    fun anAssembledRequestCannotHideAFieldTheGameDidNotGive() {
        val platinum = proven("nds_platinum", battle = false)
        val trust = exactTrust(platinum)
        fun assembled(unknown: List<CalcInputField>) = DamageCalculationRequest(
            attacker = CalcPokemonInput(
                "Garchomp", level = 100, ability = "Sand Veil", origin = CalcInputOrigin.LIVE_READ, unknownFields = unknown,
                gen45 = CalcGen45Participant(stats = StatBlock(357, 359, 226, 176, 206, 333))
            ),
            defender = CalcPokemonInput("Metagross", level = 100),
            move = CalcMoveInput("Outrage")
        )
        fun authorize(request: DamageCalculationRequest) =
            CalcRequestBoundary.build(platinum, trust, request, battlePresence = BattlePresence.NOT_OBSERVED)

        ready(authorize(assembled(emptyList())))
        for (field in CalcInputField.entries) {
            val request = assembled(listOf(field))
            assertTrue(request.preparationLimitations.isEmpty())
            assertRefused(authorize(request), CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
            assertRefused(
                CalcRequestBoundary.build(
                    platinum, trust, request, inputsFromLiveRead = true, battlePresence = BattlePresence.NOT_OBSERVED
                ),
                CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            )
            assertNull(CalcCapabilityPolicy.evaluate(platinum, trust, request).request)
        }
        val withoutStats = assembled(emptyList()).let { it.copy(attacker = it.attacker.copy(gen45 = null)) }
        assertRefused(authorize(withoutStats), CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
    }

    @Test
    fun aPartyMemberIsAnAttackerOnlyOutsideBattle() {
        val platinum = proven("nds_platinum", battle = false)
        val trust = exactTrust(platinum)
        val party = NdsPartySnapshot(listOf(partyMon(), partyMon(isEgg = true)))
        val idle = NdsLiveState(party, NdsBattleSnapshot(null))
        val attacker = Gen45LiveCalc.partyAttackers(platinum, trust, idle).single()
        val input = manual(CalcRuleset.GEN4_NDS, mon("Bidoof"), mon("Metagross"), "Outrage")

        val built = Gen45ManualCalc.build(input, attacker) as Gen45ManualCalc.Built.Request
        assertEquals(359, json(ready(built.outcome)).getJSONObject("attacker").getJSONObject("liveStats").getInt("atk"))
        assertEquals(
            "the stats of the Singles case, read instead of typed",
            listOf(78, 79, 80, 81, 82, 83, 84, 85, 86, 87, 87, 89, 90, 90, 91, 93), run(built.outcome).range
        )
        for (presence in BattlePresence.entries.filter { it != BattlePresence.NOT_OBSERVED }) {
            val stale = Gen45ManualCalc.build(input, attacker.copy(presence = presence)) as Gen45ManualCalc.Built.Request
            assertRefused(stale.outcome, CalcLimitation.LIVE_INPUTS_NOT_VERIFIED)
        }
        assertTrue("in battle", Gen45LiveCalc.partyAttackers(platinum, trust, live(party = party)).isEmpty())
        assertTrue("battle not read", Gen45LiveCalc.partyAttackers(platinum, trust, NdsLiveState(party, null)).isEmpty())
    }

    // --- other systems -------------------------------------------------------------------------

    private fun request(attacker: String, defender: String, move: String) = DamageCalculationRequest(
        attacker = CalcPokemonInput(attacker), defender = CalcPokemonInput(defender), move = CalcMoveInput(move)
    )

    @Test
    fun manualPickActivatesOnlyItsOwnFormEvenWhenAnotherGameIsRunning() {
        val red = profiles.getValue("gb_red")
        val platinum = profiles.getValue("nds_platinum")
        assertNull(Gen12ManualCalc.effectiveRuleset(CalcRuleset.GEN5_NDS, red))
        assertEquals(CalcRuleset.GEN5_NDS, Gen45ManualCalc.effectiveRuleset(CalcRuleset.GEN5_NDS, red))
        assertNull(Gen45ManualCalc.effectiveRuleset(CalcRuleset.GEN2_GSC, platinum))
        assertEquals(CalcRuleset.GEN2_GSC, Gen12ManualCalc.effectiveRuleset(CalcRuleset.GEN2_GSC, platinum))
    }

    @Test
    fun everyGbaProfileKeepsItsRuleset() {
        val expected = mapOf(
            "vanilla_emerald" to CalcRuleset.VANILLA_GEN3, "vanilla_firered" to CalcRuleset.VANILLA_GEN3,
            "vanilla_leafgreen" to CalcRuleset.VANILLA_GEN3, "vanilla_ruby" to CalcRuleset.VANILLA_GEN3,
            "vanilla_sapphire" to CalcRuleset.VANILLA_GEN3, "emerald_kaizo" to CalcRuleset.VANILLA_GEN3,
            "emerald_legacy" to CalcRuleset.VANILLA_GEN3, "heart_and_soul" to CalcRuleset.HNS_2_0_5,
            "unbound" to CalcRuleset.UNBOUND_CFRU, "gs_chronicles" to CalcRuleset.CFRU_TIER_B,
            "pokemon_odyssey" to CalcRuleset.CFRU_TIER_B, "radical_red" to CalcRuleset.CFRU_TIER_B,
            "emerald_imperium" to CalcRuleset.EXPANSION_TIER_B, "emerald_seaglass" to CalcRuleset.EXPANSION_TIER_B,
            "pokemon_lazarus" to CalcRuleset.EXPANSION_TIER_B, "rowe" to CalcRuleset.EXPANSION_TIER_B, "ghost_grey" to null,
            "run_and_bun" to CalcRuleset.EXPANSION_TIER_B, "inflamed_red" to CalcRuleset.CFRU_TIER_B,
            "inclement_emerald" to CalcRuleset.EXPANSION_TIER_B,
            "firered_rocket_edition" to CalcRuleset.VANILLA_GEN3, "firered_omega" to CalcRuleset.VANILLA_GEN3
        )
        val gba = profiles.values.filter { it.system == SystemId.GBA }
        assertEquals(expected, gba.associate { it.id to CalcCapabilityPolicy.capabilityFor(it)?.ruleset })
        for (profile in profiles.values.filter { it.system != SystemId.NDS }) {
            assertNull(profile.id, Gen45CalcInputs.rulesetFor(profile))
            assertNull(profile.id, Gen45ManualCalc.effectiveRuleset(null, profile))
            assertNull(profile.id, Gen45LiveCalc.describe(profile, null, live(), ::neverRun))
        }
        // A GBA profile that names a DS data pack or ID still is not a DS profile.
        assertNull(Gen45CalcInputs.rulesetFor(profiles.getValue("nds_platinum").copy(system = SystemId.GBA)))
    }

    @Test
    fun gbaRequestsNeverCarryGen45StateIntoTheirEngines() {
        val gen45 = ready(outcome(manual(CalcRuleset.GEN4_NDS, garchomp, mon("Metagross"), "Outrage"))).request
        val cases = listOf(
            Triple("vanilla_emerald", request("Machamp", "Snorlax", "Rock Slide"), null),
            Triple("unbound", request("Charmander", "Bulbasaur", "Flamethrower"), UnboundCalcInputs.TYPE_SYSTEM),
            Triple("radical_red", request("Sylveon", "Dragonite", "Moonblast"), UnboundCalcInputs.TYPE_SYSTEM),
            Triple("emerald_imperium", request("Sylveon", "Dragonite", "Moonblast"), TierBCalcInputs.EXPANSION_TYPE_SYSTEM)
        )
        for ((id, plain, typeSystem) in cases) {
            val profile = profiles.getValue(id)
            val trust = exactTrust(profile)
            val clean = ready(CalcRequestBoundary.build(profile, trust, plain))
            val forged = ready(
                CalcRequestBoundary.build(
                    profile, trust, plain.copy(typeSystem = gen45.typeSystem, gen45Operands = gen45.gen45Operands)
                )
            )
            // The operand classes compare by identity; the serialized comparison below covers their values.
            fun DamageCalculationRequest.withoutOperands() = copy(unboundOperands = null, expansionTierBOperands = null)
            assertEquals(id, clean.request.withoutOperands(), forged.request.withoutOperands())
            assertNull(id, forged.request.gen45Operands)
            assertEquals(id, typeSystem, clean.request.typeSystem)
            assertEquals(id, buildCalcRequestJson(clean.request), buildCalcRequestJson(forged.request))
            assertFalse(id, "allowFairyOverride" in buildCalcRequestJson(clean.request))
            // An authorized GBA verdict cannot be used to run a Gen 4/5 request.
            val swapped = clean.verdict.copy(request = gen45)
            assertFalse(id, CalcAuthorizedExecution.calculate(swapped, ::neverRun).success)
        }

        val hns = profiles.getValue("heart_and_soul")
        assertRefused(
            CalcRequestBoundary.build(hns, null, request("Machamp", "Snorlax", "Rock Slide")),
            CalcLimitation.CATEGORY_SPLIT_TOGGLE_UNREADABLE
        )
    }

    @Test
    fun anAnswerThatDoesNotDescribeTheRequestIsRejected() {
        val ready = ready(outcome(manual(CalcRuleset.GEN4_NDS, garchomp, mon("Metagross"), "Outrage")))
        val answer = runBundle(buildCalcRequestJson(ready.request))
        assertTrue(parseCalcResponseJson(ready.request, answer).success)
        val edits: List<JSONObject.() -> Unit> = listOf(
            { put("gen", 5) }, { put("gameType", "Doubles") }, { put("isCrit", true) }, { put("requestedIsCrit", true) }, { remove("isCrit") },
            { put("fairyOverride", true) }, { put("hits", 2) }, { put("synchronizedRolls", true) }, { remove("hitDamage") },
            { getJSONArray("hitDamage").getJSONArray(0).put(3, 80) },
            { put("defenderName", "Heatran") }, { put("moveName", "Earthquake") }, { put("maxDamage", 94) },
            { put("defenderMaxHP", 0) }, { getJSONArray("damage").remove(15) }, { remove("damage") }
        )
        edits.forEachIndexed { index, edit ->
            assertFalse("edit $index", parseCalcResponseJson(ready.request, JSONObject(answer).apply(edit).toString()).success)
        }
        assertFalse(parseCalcResponseJson(ready.request, "{not json").success)
        assertNotNull(ready.request.gen45Operands)
        assertEquals("{}", buildCalcRequestJson(ready.request.copy(gen45Operands = null)))
    }

    private companion object {
        const val SWORDS_DANCE = 14
        const val EARTHQUAKE = 89
        const val OUTRAGE = 200
    }
}
