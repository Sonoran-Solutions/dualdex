package com.dualdex.pokemon.nextwave

import com.dualdex.battle.BattlePresence
import com.dualdex.calculator.CalcAuthorizedExecution
import com.dualdex.calculator.CalcFieldInput
import com.dualdex.calculator.CalcGen12Badges
import com.dualdex.calculator.CalcGen12Participant
import com.dualdex.calculator.CalcGen45Participant
import com.dualdex.calculator.CalcHnsLiveBattleState
import com.dualdex.calculator.CalcHnsRuntimeRules
import com.dualdex.calculator.CalcInputField
import com.dualdex.calculator.CalcInputOrigin
import com.dualdex.calculator.CalcItemProvenance
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcCapabilityVerdict
import com.dualdex.calculator.CalcDataOverrides
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcMoveOverride
import com.dualdex.calculator.CalcParticipantPresenter
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcRawStats
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.CalcSpeciesOverride
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.CalcUnboundParticipant
import com.dualdex.calculator.CalcVanillaLiveBattleState
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.StatBlock
import com.dualdex.calculator.buildCalcRequestJson
import com.dualdex.calculator.parseCalcResponseJson
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.pokemon.hns.HnsChallengeSettingsStatus
import com.dualdex.pokemon.hns.HnsOptionStyle
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.system.SystemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NextWaveGbaHacksTest {

    private val root = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
        .first { File(it, "ci.sh").isFile }
    private val profiles = ProfileLoader.loadAllProfiles(File(root, "app/src/main/assets/profiles"))
    private val nextWave = NextWaveHackCatalog.hacks.map { hack -> profiles.single { it.id == hack.profileId } }
    private val runAndBun = profiles.single { it.id == "run_and_bun" }
    private val unknownSha = "0".repeat(64)

    private val rulesets = mapOf(
        "run_and_bun" to CalcRuleset.EXPANSION_TIER_B,
        "inflamed_red" to CalcRuleset.CFRU_TIER_B,
        "inclement_emerald" to CalcRuleset.EXPANSION_TIER_B,
        "firered_rocket_edition" to CalcRuleset.VANILLA_GEN3,
        "firered_omega" to CalcRuleset.VANILLA_GEN3
    )

    private fun header(title: String, code: String) = ByteArray(192).also {
        title.toByteArray().copyInto(it, 160)
        code.toByteArray().copyInto(it, 172)
    }

    private fun detect(
        fileName: String,
        base: String,
        catalog: List<RomHackProfile> = profiles,
        length: Long = RomHackDetector.RETAIL_ROM_SIZE
    ): RomCompatibility = RomHackDetector.detectCompatibilityFromBytes(
        if (base == "Emerald") header("POKEMON EMER", "BPEE") else header("POKEMON FIRE", "BPRE"),
        unknownSha, catalog, fileName, length
    )

    /** Flamethrower is admitted by all three engines, and every hack agrees it is Special. */
    private fun request(evs: StatBlock? = null, move: String = "Flamethrower") = DamageCalculationRequest(
        attacker = CalcPokemonInput("Salamence", nature = "Hardy", evs = evs),
        defender = CalcPokemonInput("Tyranitar", nature = "Hardy", evs = evs),
        move = CalcMoveInput(move)
    )

    private fun assertRefused(message: String, limitation: CalcLimitation, verdict: CalcCapabilityVerdict) {
        assertEquals(message, CalcSupport.UNSUPPORTED, verdict.support)
        assertNull(message, verdict.request)
        assertTrue("$message: ${verdict.limitations}", limitation in verdict.blockingLimitations)
    }

    /** Asserts that the boundary and the policy each refuse [request] on their own, for [limitation]. */
    private fun assertRefusedEverywhere(
        message: String,
        limitation: CalcLimitation,
        profile: RomHackProfile,
        request: DamageCalculationRequest
    ) {
        val outcome = CalcRequestBoundary.build(profile, null, request)
        assertTrue("$message got $outcome", outcome is CalcRequestOutcome.Refused)
        assertRefused("$message (boundary)", limitation, (outcome as CalcRequestOutcome.Refused).verdict)
        assertRefused("$message (policy)", limitation, CalcCapabilityPolicy.evaluate(profile, null, request))
    }

    private fun ready(profile: RomHackProfile, request: DamageCalculationRequest): CalcRequestOutcome.Ready {
        val outcome = CalcRequestBoundary.build(profile, null, request)
        assertTrue("${profile.id}: expected Ready, got $outcome", outcome is CalcRequestOutcome.Ready)
        return outcome as CalcRequestOutcome.Ready
    }

    /** Runs an authorized request through the shipped bundles, loaded in the app's own order. */
    private fun execute(outcome: CalcRequestOutcome.Ready): DamageCalculationResponse {
        val bundle = File.createTempFile("dualdex-calc", ".js")
        try {
            bundle.writeText(
                listOf("calc_bundle.js", "unbound_calc_bundle.js", "expansion_tierb_calc_bundle.js")
                    .joinToString("\n;") { File(root, "app/src/main/assets/$it").readText() }
            )
            return CalcAuthorizedExecution.calculate(outcome.verdict) { authorized ->
                val process = ProcessBuilder(
                    "node", File(root, "tools/calc-bundler/run_production_request.js").path, bundle.path
                ).redirectErrorStream(true).start()
                process.outputStream.bufferedWriter().use { it.write(buildCalcRequestJson(authorized)) }
                val output = process.inputStream.bufferedReader().readText()
                assertEquals(output, 0, process.waitFor())
                parseCalcResponseJson(authorized, output)
            }
        } finally {
            bundle.delete()
        }
    }

    @Test
    fun `all five profiles ship unverified with no hash or address claims`() {
        assertEquals(rulesets.keys, nextWave.map { it.id }.toSet())
        for (profile in nextWave) {
            assertFalse(profile.id, profile.isVerified)
            assertFalse(profile.id, profile.memoryLayoutVerified)
            assertFalse(profile.id, profile.battleStateReadVerified)
            assertFalse(profile.id, profile.battleUiVerified)
            assertFalse(profile.id, profile.interactiveControlsVerified)
            assertTrue(profile.id, profile.sha256Hashes.isEmpty())
            assertEquals(profile.id, 0, profile.gameId)
            assertEquals(profile.id, 0L, profile.playerPartyOffset)
            assertEquals(profile.id, 0L, profile.enemyPartyOffset)
        }
        assertFalse(runAndBun.hasEvs)
    }

    @Test
    fun `bundled profiles pass the repository schema checker`() {
        val process = ProcessBuilder("python3", File(root, "tools/ci/check_profiles_schema.py").path)
            .redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
    }

    @Test
    fun `each hack is detected by filename but never trusted`() {
        val files = mapOf(
            "run_and_bun" to listOf("Pokemon Run & Bun v1.07.gba", "run_and_bun.gba", "RunBun.gba"),
            "inflamed_red" to listOf("Pokemon Inflamed Red.gba", "inflamedred_v1.gba"),
            "inclement_emerald" to listOf("Pokemon Inclement Emerald 1.13.gba", "inclement.gba"),
            "firered_rocket_edition" to listOf(
                "Pokemon FireRed - Rocket Edition.gba", "Pokemon Fire Red Rocket Edition.gba", "Pokemon Rocket Edition.gba"
            ),
            "firered_omega" to listOf("Pokemon FireRed Omega.gba", "Pokemon Fire Red Omega.gba")
        )
        for ((id, names) in files) for (name in names) for (length in listOf(RomHackDetector.RETAIL_ROM_SIZE, 32L * 1024 * 1024)) {
            val result = detect(name, profiles.single { it.id == id }.baseGame, length = length)
            assertEquals(name, id, result.profile.id)
            assertEquals(name, ProfileMatchMethod.FILENAME_KEYWORD, result.matchMethod)
            assertEquals(name, RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, result.status)
            assertFalse(name, result.mayReadLiveMemory)
            assertFalse(name, RuntimeRomTrust.from(result, unknownSha).mayReadLiveMemory)
        }
    }

    @Test
    fun `adding the hacks changes no detection result for the existing profiles`() {
        val existing = profiles - nextWave.toSet()
        val gba = existing.filter { it.system == SystemId.GBA }
        val gameBoy = existing.filter { it.system == SystemId.GB || it.system == SystemId.GBC }
        val nds = existing.filter { it.system == SystemId.NDS }
        assertEquals(17, gba.size)
        assertEquals(9, gameBoy.size)
        assertEquals(13, nds.size)
        val names = existing.flatMap { it.headerTitles + it.name } + listOf(
            "rom.gba", "Pokemon - FireRed Version (USA).gba", "Pokemon - Emerald Version (USA, Europe).gba",
            "Pokemon Team Rocket Edition.gba", "Pokemon Omega Ruby.gba", "Pokemon Radical Red 4.1.gba", ""
        )
        for (name in names) for (base in listOf("Emerald", "FireRed")) for (length in listOf(RomHackDetector.RETAIL_ROM_SIZE, 32L * 1024 * 1024)) {
            assertEquals("$name on $base", detect(name, base, existing, length), detect(name, base, profiles, length))
        }
        assertEquals("vanilla_emerald", detect("rom.gba", "Emerald").profile.id)
        assertEquals("vanilla_firered", detect("rom.gba", "FireRed").profile.id)
    }

    @Test
    fun `manual calculation is allowed as an estimate for all five hacks`() {
        for (profile in nextWave) {
            val outcome = ready(profile, request())
            assertEquals(profile.id, rulesets.getValue(profile.id), outcome.verdict.ruleset)
            assertEquals(profile.id, CalcSupport.ESTIMATED, outcome.verdict.support)
            assertTrue(profile.id, CalcLimitation.UNVERIFIED_PROFILE_MANUAL_ONLY in outcome.verdict.limitations)
            val response = execute(outcome)
            assertTrue("${profile.id}: ${response.error}", response.success)
            // With #311's full-roll parser, all three engines report all sixteen damage rolls.
            assertEquals(profile.id, 16, response.range.size)
            assertTrue(profile.id, response.minDamage > 0)
        }
    }

    @Test
    fun `Fairy content is calculated only by the hacks that have it`() {
        val fairy = DamageCalculationRequest(
            attacker = CalcPokemonInput("Sylveon"),
            defender = CalcPokemonInput("Dragonite"),
            move = CalcMoveInput("Moonblast")
        )
        for (profile in nextWave) {
            val isReady = CalcRequestBoundary.build(profile, null, fairy) is CalcRequestOutcome.Ready
            assertEquals(profile.id, rulesets.getValue(profile.id) != CalcRuleset.VANILLA_GEN3, isReady)
        }
    }

    @Test
    fun `any live evidence refuses the calculation for all five hacks`() {
        val live = CalcInputOrigin.LIVE_READ
        val party = CalcUnboundParticipant(373, CalcRawStats(150, 100, 120, 130, 100), 170)
        val manual = request()
        for (profile in nextWave) {
            val attempts = listOf(
                CalcRequestBoundary.build(profile, null, manual.copy(attacker = manual.attacker.copy(origin = live))),
                CalcRequestBoundary.build(profile, null, manual.copy(defender = manual.defender.copy(origin = live))),
                CalcRequestBoundary.build(profile, null, manual.copy(attacker = manual.attacker.copy(unbound = party))),
                CalcRequestBoundary.build(profile, null, manual, inputsFromLiveRead = true),
                CalcRequestBoundary.build(profile, null, manual, activeBattle = true),
                CalcRequestBoundary.build(profile, null, manual, battlePresence = BattlePresence.OBSERVED)
            )
            attempts.forEachIndexed { index, outcome ->
                assertTrue("${profile.id} #$index got $outcome", outcome is CalcRequestOutcome.Refused)
                val verdict = (outcome as CalcRequestOutcome.Refused).verdict
                assertEquals(CalcSupport.UNSUPPORTED, verdict.support)
                assertNull(verdict.request)
                assertTrue(CalcLimitation.LIVE_INPUTS_NOT_VERIFIED in verdict.blockingLimitations)
            }
            // The policy refuses on its own too, for callers that skip the boundary.
            val direct = CalcCapabilityPolicy.evaluate(
                profile, null, manual.copy(attacker = manual.attacker.copy(origin = live))
            )
            assertFalse(profile.id, direct.mayRunEngine)
        }
    }

    @Test
    fun `reader evidence is refused even when the participant claims to be manual`() {
        val stats = CalcRawStats(150, 100, 120, 130, 100)
        val tampering = mapOf<String, (CalcPokemonInput) -> CalcPokemonInput>(
            "review reproduction" to {
                it.copy(
                    origin = CalcInputOrigin.MANUAL, partySlot = 0, abilityId = 37,
                    itemProvenance = CalcItemProvenance.BATTLE_EFFECTIVE, itemId = 0
                )
            },
            "party slot" to { it.copy(partySlot = 0) },
            "ability id" to { it.copy(abilityId = 37) },
            "item id" to { it.copy(itemId = 0) },
            "battle item" to { it.copy(itemProvenance = CalcItemProvenance.BATTLE_EFFECTIVE) },
            "party item" to { it.copy(itemProvenance = CalcItemProvenance.PARTY_STORAGE) },
            "unknown item" to { it.copy(itemProvenance = CalcItemProvenance.UNKNOWN) },
            "item out of domain" to { it.copy(itemOutOfDomain = true) },
            "unknown field" to { it.copy(unknownFields = listOf(CalcInputField.ABILITY)) },
            "party record" to { it.copy(unbound = CalcUnboundParticipant(373, stats, 170)) },
            "DS battler" to { it.copy(gen45 = CalcGen45Participant(isBattler = true)) },
            "DS substitute" to {
                it.copy(gen45 = CalcGen45Participant(blockers = setOf(CalcLimitation.GEN45_SUBSTITUTE_UP)))
            },
            "Game Boy battle stats" to { it.copy(gen12 = CalcGen12Participant(finalStats = StatBlock(atk = 150))) },
            "Game Boy badges" to { it.copy(gen12 = CalcGen12Participant(badges = CalcGen12Badges())) },
            "Game Boy conflict" to {
                it.copy(gen12 = CalcGen12Participant(blockers = setOf(CalcLimitation.GEN12_IDENTITY_CONFLICT)))
            }
        )
        val limitation = CalcLimitation.LIVE_INPUTS_NOT_VERIFIED
        for (profile in nextWave) {
            val manual = request()
            ready(profile, manual)
            for ((name, tamper) in tampering) {
                assertRefusedEverywhere(
                    "${profile.id} attacker $name", limitation, profile, manual.copy(attacker = tamper(manual.attacker))
                )
                assertRefusedEverywhere(
                    "${profile.id} defender $name", limitation, profile, manual.copy(defender = tamper(manual.defender))
                )
            }
        }
    }

    @Test
    fun `supplied live battle state is refused before anything strips it`() {
        val stats = CalcRawStats(150, 100, 120, 130, 100)
        val manual = request()
        val attempts = mapOf(
            "vanilla state" to manual.copy(
                vanillaLiveBattleState = CalcVanillaLiveBattleState(stats, 170, listOf("Dragon"), stats, 175, listOf("Rock"))
            ),
            "H&S state" to manual.copy(hnsLiveBattleState = CalcHnsLiveBattleState()),
            "H&S rules" to manual.copy(hnsRuntimeRules = CalcHnsRuntimeRules())
        )
        for (profile in nextWave) for ((name, request) in attempts) {
            val message = "${profile.id} $name"
            assertRefusedEverywhere(message, CalcLimitation.LIVE_INPUTS_NOT_VERIFIED, profile, request)
            // Enriching first strips the state, but the refusal survives it.
            val enriched = CalcDataOverrides.enrichRequest(profile, request)
            assertNull(message, enriched.vanillaLiveBattleState)
            assertRefused(
                "$message (enriched)", CalcLimitation.LIVE_INPUTS_NOT_VERIFIED,
                CalcCapabilityPolicy.evaluate(profile, null, enriched)
            )
        }
    }

    @Test
    fun `a limitation only a live read can produce is refused as live evidence`() {
        val live = CalcLimitation.values().filter { it.describesLiveRead }
        assertTrue(CalcLimitation.GEN12_LIVE_FIELD_UNREAD in live)
        assertTrue(CalcLimitation.GEN45_LIVE_EFFECTS_UNREAD in live)
        assertTrue(CalcLimitation.VANILLA_LIVE_BADGE_BOOST_UNREAD in live)
        assertTrue(CalcLimitation.UNBOUND_PARTY_OPERANDS_ASSUMED in live)
        for (profile in nextWave) for (marker in live) {
            assertRefusedEverywhere(
                "${profile.id} $marker", CalcLimitation.LIVE_INPUTS_NOT_VERIFIED, profile,
                request().copy(preparationLimitations = listOf(marker))
            )
        }
        // Every other limitation that does not refuse by itself is one a manual request can carry.
        // A new one fails here until it is either listed or marked as describing a live read.
        val manual = setOf(
            CalcLimitation.GEN12_ESTIMATED_ENGINE,
            CalcLimitation.GEN12_BADGE_BOOST_UNOBSERVED,
            CalcLimitation.GEN12_FIRST_USE_POWER_ASSUMED,
            CalcLimitation.GEN45_ESTIMATED_ENGINE,
            CalcLimitation.GEN45_HACK_DATA_NOT_INCLUDED,
            CalcLimitation.GEN45_FAIRY_VALUES_ASSUMED,
            CalcLimitation.GEN45_ABILITY_NOT_SET,
            CalcLimitation.UNBOUND_CFRU_SOURCE_APPROXIMATE,
            CalcLimitation.VANILLA_GEN3_HACK_ESTIMATED,
            CalcLimitation.TIER_B_ESTIMATED_ENGINE,
            CalcLimitation.UNVERIFIED_PROFILE_MANUAL_ONLY,
            CalcLimitation.EV_CAP_ENFORCED,
            CalcLimitation.VANILLA_GEN3_HACK_RULES_DIFFER,
            CalcLimitation.ROM_NOT_EXACT_VERIFIED,
            CalcLimitation.BUILDS_NOT_HASH_VERIFIED,
            CalcLimitation.ABILITY_NOT_MODELLED,
            CalcLimitation.ITEM_NOT_MODELLED,
            CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED,
            CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED,
            CalcLimitation.ITEM_BOOST_PERCENTAGE_DIFFERS,
            CalcLimitation.MECHANICS_GENERATION_MISMATCH
        )
        assertEquals(manual, CalcLimitation.values().filterNot { it.blocksCalculation || it.describesLiveRead }.toSet())
        for (profile in nextWave) {
            ready(profile, request().copy(preparationLimitations = listOf(CalcLimitation.EV_CAP_ENFORCED)))
        }
    }

    @Test
    fun `challenge settings read from the game are refused`() {
        val manual = request()
        // The policy has no snapshot parameter: what it can receive is the rules resolved from one.
        val resolved = CalcHnsRuntimeRules(optionStyle = HnsOptionStyle.PER_MOVE_SPLIT, fairyTypesEnabled = true)
        for (profile in nextWave) {
            for (status in listOf(HnsChallengeSettingsStatus.OBSERVED, HnsChallengeSettingsStatus.OBSERVED_INVALID)) {
                val outcome = CalcRequestBoundary.build(
                    profile, null, manual, challengeSettings = HnsChallengeSettingsSnapshot(status)
                )
                assertTrue("${profile.id} $status got $outcome", outcome is CalcRequestOutcome.Refused)
                assertRefused(
                    "${profile.id} $status", CalcLimitation.LIVE_INPUTS_NOT_VERIFIED,
                    (outcome as CalcRequestOutcome.Refused).verdict
                )
            }
            assertRefusedEverywhere(
                "${profile.id} rules", CalcLimitation.LIVE_INPUTS_NOT_VERIFIED, profile,
                manual.copy(hnsRuntimeRules = resolved)
            )
            // The UI passes the empty snapshot when nothing was read, which must stay usable.
            val unread = CalcRequestBoundary.build(
                profile, null, manual, challengeSettings = HnsChallengeSettingsSnapshot()
            )
            assertTrue("${profile.id} got $unread", unread is CalcRequestOutcome.Ready)
        }
    }

    @Test
    fun `direct policy evaluation never executes caller supplied overrides`() {
        val manual = request()
        val salamence = CalcSpeciesOverride(StatBlock(95, 135, 80, 110, 80, 100), listOf("Fairy", "Fire"))
        val tyranitar = CalcSpeciesOverride(StatBlock(100, 134, 110, 95, 100, 61), listOf("Fairy"))
        val attempts = mapOf(
            "physical Flamethrower" to manual.copy(moveOverride = CalcMoveOverride(95, "Fire", "Physical")),
            "Fairy attacker" to manual.copy(attackerOverride = salamence),
            "Fairy defender" to manual.copy(defenderOverride = tyranitar),
            "all" to manual.copy(
                attackerOverride = salamence, defenderOverride = tyranitar,
                moveOverride = CalcMoveOverride(999, "Fairy", "Physical")
            )
        )
        for (id in listOf("firered_rocket_edition", "firered_omega")) {
            val profile = profiles.single { it.id == id }
            val clean = CalcCapabilityPolicy.evaluate(profile, null, manual)
            assertEquals(CalcSupport.ESTIMATED, clean.support)
            for ((name, request) in attempts) {
                assertEquals("$id $name", clean, CalcCapabilityPolicy.evaluate(profile, null, request))
            }
            // The rolls of an ordinary Special Flamethrower; the overrides gave 21-25 and 29-35.
            val response = execute(CalcRequestOutcome.Ready(checkNotNull(clean.request), clean))
            assertEquals(id, 19 to 23, response.minDamage to response.maxDamage)
        }
        // Overrides cannot hide a matchup the hack's own rules refuse, either.
        val rocket = profiles.single { it.id == "firered_rocket_edition" }
        assertRefusedEverywhere(
            "Dragon Claw", CalcLimitation.VANILLA_GEN3_CATEGORY_NOT_MODELLED, rocket,
            request(move = "Dragon Claw").copy(moveOverride = CalcMoveOverride(80, "Dragon", "Special"))
        )
    }

    @Test
    fun `Rocket Edition keeps its real rules and refuses what the Gen III engine gets wrong`() {
        val rocket = profiles.single { it.id == "firered_rocket_edition" }
        val hack = checkNotNull(NextWaveHackCatalog.forProfile(rocket))
        assertTrue(hack.hasFairyType)
        assertTrue(hack.hasPhysicalSpecialSplit)
        assertTrue(rocket.hasPhysSpecSplit)
        assertEquals(CalcEngineFamily.VANILLA_GEN3, hack.calcEngineFamily)
        for (each in nextWave) {
            assertEquals(each.id, each.hasPhysSpecSplit, NextWaveHackCatalog.forProfile(each)!!.hasPhysicalSpecialSplit)
        }

        for (move in listOf("Earthquake", "Flamethrower")) {
            val outcome = ready(rocket, request(move = move))
            assertTrue(move, CalcLimitation.VANILLA_GEN3_HACK_RULES_DIFFER in outcome.verdict.limitations)
            val response = execute(outcome)
            assertTrue("$move: ${response.error}", response.success && response.minDamage > 0)
        }

        // Dragon Claw is the reviewed case; the others cover both directions and more types.
        for (move in listOf("Dragon Claw", "Crunch", "Waterfall", "Shadow Ball", "Sludge Bomb", "Hidden Power")) {
            assertRefusedEverywhere(move, CalcLimitation.VANILLA_GEN3_CATEGORY_NOT_MODELLED, rocket, request(move = move))
        }

        // Gardevoir, Clefable and Mawile exist in Gen III data without their Fairy type.
        val base = request()
        val fairy = listOf(
            base.copy(attacker = CalcPokemonInput("Gardevoir"), move = CalcMoveInput("Psychic")),
            base.copy(defender = CalcPokemonInput("Clefable")),
            base.copy(defender = CalcPokemonInput("Mawile")),
            base.copy(move = CalcMoveInput("Charm")),
            base.copy(move = CalcMoveInput("Moonblast"))
        )
        for (request in fairy.dropLast(1)) {
            assertRefusedEverywhere("$request", CalcLimitation.VANILLA_GEN3_FAIRY_NOT_MODELLED, rocket, request)
        }
        assertRefusedEverywhere("Moonblast", CalcLimitation.MOVE_NOT_IN_PINNED_DATA, rocket, fairy.last())

        // FireRed Omega documents neither rule, so the engine's own rules are the right ones there.
        val omega = profiles.single { it.id == "firered_omega" }
        val dragonClaw = ready(omega, request(move = "Dragon Claw"))
        assertFalse(CalcLimitation.VANILLA_GEN3_HACK_RULES_DIFFER in dragonClaw.verdict.limitations)
        ready(omega, fairy.first())
    }

    @Test
    fun `Inclement Emerald keeps player EVs and says only trainers lose them on Normal`() {
        val inclement = profiles.single { it.id == "inclement_emerald" }
        val hack = checkNotNull(NextWaveHackCatalog.forProfile(inclement))
        assertNull(hack.evCap)
        val evNotes = hack.notableMechanics.filter { "EVs" in it }
        assertTrue(evNotes.any { "Your own Pokemon keep their EVs" in it && "including Normal" in it })
        assertTrue(evNotes.any { "Opposing trainers' Pokemon have 0 EVs on Normal" in it && "Hard and Challenge" in it })
        assertTrue(evNotes.none { "enter 0 EVs" in it })

        val evs = StatBlock(spa = 252, spe = 252)
        val outcome = ready(inclement, request(evs))
        assertEquals(evs, outcome.request.attacker.evs)
        assertFalse(CalcLimitation.EV_CAP_ENFORCED in outcome.verdict.limitations)
    }

    @Test
    fun `manual access needs a catalogued id and the matching engine`() {
        for (profile in nextWave) {
            assertNotNull(profile.id, CalcCapabilityPolicy.capabilityFor(profile))
            assertNull(profile.id, CalcCapabilityPolicy.capabilityFor(profile.copy(id = "some_other_hack")))
            assertNull(profile.id, CalcCapabilityPolicy.capabilityFor(profile.copy(engine = "Unknown")))
            assertNull(
                profile.id,
                CalcCapabilityPolicy.capabilityFor(profile.copy(hasPhysSpecSplit = !profile.hasPhysSpecSplit))
            )
        }
        assertNull(CalcCapabilityPolicy.capabilityFor(profiles.single { it.id == "ghost_grey" }))
    }

    @Test
    fun `Run and Bun produces exact zero EV rolls whatever EVs are supplied`() {
        // Level 50, 31 IVs, 0 EVs: Garchomp Atk 150, Tyranitar Def 130 and 175 HP. Base damage is
        // 22*80*150/130/50 + 2 = 42, then 85-100% rolls and x1.5 STAB rounded half down.
        val expected = listOf(52, 54, 54, 54, 55, 55, 57, 57, 58, 58, 58, 60, 60, 61, 61, 63)
        fun garchomp(evs: StatBlock?) = request(evs, move = "Dragon Claw").copy(
            attacker = CalcPokemonInput("Garchomp", nature = "Hardy", evs = evs)
        )
        val spreads = listOf(
            null, StatBlock(), StatBlock(252, 252, 252, 252, 252, 252), StatBlock(4, 0, 0, 0, 0, 252), StatBlock(-8, 999, 0, 0, 0, 0)
        )
        for (evs in spreads) {
            val outcome = ready(runAndBun, garchomp(evs))
            assertEquals(StatBlock(), outcome.request.attacker.evs)
            assertEquals(StatBlock(), outcome.request.defender.evs)
            assertEquals(
                "$evs", evs != null && evs != StatBlock(), CalcLimitation.EV_CAP_ENFORCED in outcome.verdict.limitations
            )
            val response = execute(outcome)
            assertEquals("$evs", expected, response.range)
            assertEquals("$evs", 175, response.defenderMaxHP)
        }
        // The clamp is what does it: the same engine without the 0 EV rule gives a different answer.
        val inclement = profiles.single { it.id == "inclement_emerald" }
        val invested = ready(inclement, garchomp(StatBlock(atk = 252)))
        assertFalse(CalcLimitation.EV_CAP_ENFORCED in invested.verdict.limitations)
        assertTrue(execute(invested).maxDamage > expected.last())
    }

    @Test
    fun `Run and Bun strips the 252 EV benchmark spreads the Calc screen starts from`() {
        val outcome = CalcRequestBoundary.build(
            profile = runAndBun,
            trust = null,
            attacker = CalcParticipantPresenter.benchmarkAttacker("Garchomp"),
            defender = CalcParticipantPresenter.benchmarkDefender("Tyranitar"),
            move = CalcMoveInput("Dragon Claw"),
            field = CalcFieldInput()
        )
        assertTrue("got $outcome", outcome is CalcRequestOutcome.Ready)
        val request = (outcome as CalcRequestOutcome.Ready).request
        assertEquals(StatBlock(), request.attacker.evs)
        assertEquals(StatBlock(), request.defender.evs)
    }

    @Test
    fun `boss level caps match their documentation or are left out`() {
        val byId = NextWaveHackCatalog.hacks.associateBy { it.profileId }
        val expected = mapOf(
            "run_and_bun" to listOf(
                12, 17, 21, 25, 32, 35, 38, 42, 48, 54, 57, 65, 66, 69, 73, 76, 79, 81, 85, 89, 91, 95, 99
            ),
            "inclement_emerald" to listOf(16, 25, 38, 50, 54, 70, 85, 92, 95)
        )
        assertEquals(expected.keys, byId.values.filter { it.bossLevelCaps.isNotEmpty() }.map { it.profileId }.toSet())
        for ((id, levels) in expected) {
            val hack = byId.getValue(id)
            assertEquals(id, levels, hack.bossLevelCaps.map { it.level })
            assertTrue(id, levels.zipWithNext().all { (low, high) -> low < high })
            assertTrue(id, hack.levelCapsDocumented)
            assertTrue(id, hack.levelCapNote.isNotBlank())
        }

        val omega = byId.getValue("firered_omega")
        assertTrue(omega.bossLevelCaps.isEmpty())
        assertFalse(omega.levelCapsDocumented)
        assertTrue(omega.levelCapNote, omega.levelCapNote.startsWith("Unconfirmed") && "vary across" in omega.levelCapNote)
        assertEquals(listOf("run_and_bun"), byId.values.filter { it.evCap != null }.map { it.profileId })
    }
}
