package com.dualdex.pokemon.nextwave

import com.dualdex.battle.BattlePresence
import com.dualdex.calculator.CalcAuthorizedExecution
import com.dualdex.calculator.CalcFieldInput
import com.dualdex.calculator.CalcInputOrigin
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcParticipantPresenter
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcRawStats
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.CalcUnboundParticipant
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.DamageCalculationResponse
import com.dualdex.calculator.StatBlock
import com.dualdex.calculator.buildCalcRequestJson
import com.dualdex.calculator.parseCalcResponseJson
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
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

    private fun request(evs: StatBlock? = null) = DamageCalculationRequest(
        attacker = CalcPokemonInput("Salamence", nature = "Hardy", evs = evs),
        defender = CalcPokemonInput("Tyranitar", nature = "Hardy", evs = evs),
        move = CalcMoveInput("Dragon Claw")
    )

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
        assertEquals(17, existing.size)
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
            // The Gen III engine reports [min, max]; both Tier-B engines report all sixteen rolls.
            val expectedRolls = if (outcome.verdict.ruleset == CalcRuleset.VANILLA_GEN3) 2 else 16
            assertEquals(profile.id, expectedRolls, response.range.size)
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
        fun garchomp(evs: StatBlock?) = request(evs).copy(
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
    fun `boss level caps rise strictly and say how well they are sourced`() {
        val capped = NextWaveHackCatalog.hacks.filter { it.bossLevelCaps.isNotEmpty() }
        assertEquals(setOf("run_and_bun", "inclement_emerald", "firered_omega"), capped.map { it.profileId }.toSet())
        for (hack in capped) {
            val levels = hack.bossLevelCaps.map { it.level }
            assertTrue(hack.profileId, levels.zipWithNext().all { (low, high) -> low < high })
            assertTrue(hack.profileId, levels.all { it in 1..100 })
            assertTrue(hack.profileId, hack.levelCapNote.isNotBlank())
        }
        val byId = capped.associateBy { it.profileId }
        assertEquals(23, byId.getValue("run_and_bun").bossLevelCaps.size)
        assertEquals(9, byId.getValue("inclement_emerald").bossLevelCaps.size)
        assertEquals(9, byId.getValue("firered_omega").bossLevelCaps.size)
        assertFalse("no source confirms these levels", byId.getValue("firered_omega").levelCapsDocumented)
        assertEquals(listOf("run_and_bun"), NextWaveHackCatalog.hacks.filter { it.evCap != null }.map { it.profileId })
    }
}
