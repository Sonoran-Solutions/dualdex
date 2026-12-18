package com.dualdex.calculator

import com.dualdex.calculator.census.HnsCalcCensusBaseline as Baseline
import com.dualdex.pokemon.hns.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Post-beta H&S 2.0.5 production-boundary, fail-closed, and QuickJS-bundle parity tests
 * covering the 14 newly admitted moves (422 -> 436) and 6 newly cleared abilities.
 */
class HnsPostBetaCalcTest {
    private val root: File
        get() = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
            .first { File(it, "ci.sh").isFile }

    private fun observation(
        attacker: Boolean,
        speciesId: Int = if (attacker) 68 else 9,
        speciesName: String = if (attacker) "Machamp" else "Blastoise",
        types: List<String> = if (attacker) listOf("Fighting") else listOf("Water"),
        ability: String = "Insomnia",
        item: String? = null,
        hp: Int = 200,
        maxHp: Int = 200,
        hpObserved: Boolean = true,
        semiInvulnerable: Int = 0,
        substitute: Boolean = false,
        sideStatuses: Int = 0,
        statStages: List<Int> = List(8) { 0 },
        fieldStatuses: Int = 0,
        battlersCount: Int = 2
    ): BattlerRuntimeObservation {
        val abilityId = checkNotNull(HnsAbilityRegistry.classify(ability).abilityId)
        val itemId = item?.let(HnsItemRegistry::resolveIdByName) ?: 0
        return Baseline.observation(
            if (attacker) Baseline.Participant.ATTACKER else Baseline.Participant.DEFENDER,
            if (attacker) 0 else 1,
            speciesId,
            speciesName,
            types,
            abilityId,
            itemId,
            ability,
            Hns205ItemCatalogue.get(itemId),
            battlersCount
        ).let { o ->
            o.copy(
                state = o.state.copy(
                    rawAttack = 140,
                    rawSpAttack = 140,
                    rawDefense = 100,
                    rawSpDefense = 100,
                    rawSpeed = 100,
                    statStages = statStages,
                    hp = hp,
                    maxHp = maxHp,
                    hpObserved = hpObserved,
                    volatileSemiInvulnerable = semiInvulnerable,
                    volatileSubstitute = substitute,
                    sideStatuses = sideStatuses,
                    fieldStatuses = fieldStatuses
                )
            )
        }
    }

    private fun request(
        move: String,
        level: Int = 50,
        attackerSpecies: String = "Machamp",
        defenderSpecies: String = "Blastoise",
        gameType: String = "Singles"
    ) = DamageCalculationRequest(
        attacker = CalcPokemonInput(
            species = attackerSpecies,
            level = level,
            origin = CalcInputOrigin.LIVE_READ,
            partySlot = 0
        ),
        defender = CalcPokemonInput(
            species = defenderSpecies,
            level = 50,
            origin = CalcInputOrigin.LIVE_READ,
            partySlot = 1
        ),
        move = CalcMoveInput(move),
        field = CalcFieldInput(gameType = gameType)
    )

    private fun build(
        move: String,
        a: BattlerRuntimeObservation = observation(true),
        d: BattlerRuntimeObservation = observation(false),
        r: DamageCalculationRequest = request(move)
    ): CalcRequestOutcome = CalcRequestBoundary.build(
        Baseline.profile, Baseline.trust, r, Baseline.challengeSettings, a, d, activeBattle = true
    )

    private fun calculate(json: String): JSONObject {
        val p = ProcessBuilder(
            "node",
            File(root, "tools/calc-bundler/run_production_request.js").path,
            File(root, "app/src/main/assets/calc_bundle.js").path
        ).redirectErrorStream(true).start()
        p.outputStream.bufferedWriter().use { it.write(json) }
        val result = JSONObject(p.inputStream.bufferedReader().readText())
        assertEquals(0, p.waitFor())
        return result
    }

    private fun rolls(ready: CalcRequestOutcome.Ready): List<Int> {
        val result = calculate(buildCalcRequestJson(ready.request))
        assertTrue(result.toString(), result.getBoolean("success"))
        return (0..15).map { result.getJSONArray("damage").getInt(it) }
    }

    @Test
    fun `registry classifies all 14 post-beta moves accurately while keeping reflect-damage moves refused`() {
        for (id in setOf(49, 69, 82, 101, 162)) {
            val entry = HnsMoveMechanicsRegistry.classify(id)
            assertEquals("Move $id", HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_FIXED_DAMAGE, entry.category)
            assertTrue("Move $id", entry.category.isSupportedFixedSingleHit)
        }
        for (id in setOf(175, 179, 284, 323)) {
            val entry = HnsMoveMechanicsRegistry.classify(id)
            assertEquals("Move $id", HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_HP_SCALED, entry.category)
            assertTrue("Move $id", entry.category.isSupportedFixedSingleHit)
        }
        for (id in setOf(228, 372, 387, 389)) {
            val entry = HnsMoveMechanicsRegistry.classify(id)
            assertEquals("Move $id", HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SITUATIONAL, entry.category)
            assertTrue("Move $id", entry.category.isSupportedFixedSingleHit)
        }
        val mortalSpin = HnsMoveMechanicsRegistry.classify(794)
        assertEquals(HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_MORTAL_SPIN, mortalSpin.category)
        assertTrue(mortalSpin.category.isSupportedFixedSingleHit)
        // Rapid Spin stays in its frozen Slice 17 category unchanged.
        assertEquals(HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RAPID_SPIN, HnsMoveMechanicsRegistry.classify(229).category)

        for (id in setOf(68, 243, 368)) {
            val entry = HnsMoveMechanicsRegistry.classify(id)
            assertEquals("Reflect move $id", HnsMoveMechanicsCategory.UNSUPPORTED_STATE_DEPENDENT, entry.category)
            assertTrue("Reflect move $id must require block", entry.requiresBlock)
        }
    }

    @Test
    fun `fixed and level-based moves compute exact damage and respect type immunities`() {
        val seismic = build("Seismic Toss", r = request("Seismic Toss", level = 63)) as CalcRequestOutcome.Ready
        assertEquals(List(16) { 63 }, rolls(seismic))

        val seismicGhost = build(
            "Seismic Toss",
            d = observation(false, speciesId = 94, speciesName = "Gengar", types = listOf("Ghost", "Poison")),
            r = request("Seismic Toss", defenderSpecies = "Gengar")
        ) as CalcRequestOutcome.Ready
        assertEquals(List(16) { 0 }, rolls(seismicGhost))

        val nightShade = build("Night Shade", r = request("Night Shade", level = 42)) as CalcRequestOutcome.Ready
        assertEquals(List(16) { 42 }, rolls(nightShade))

        val nightShadeNormal = build(
            "Night Shade",
            d = observation(false, speciesId = 143, speciesName = "Snorlax", types = listOf("Normal")),
            r = request("Night Shade", defenderSpecies = "Snorlax")
        ) as CalcRequestOutcome.Ready
        assertEquals(List(16) { 0 }, rolls(nightShadeNormal))

        val dragonRage = build("Dragon Rage") as CalcRequestOutcome.Ready
        assertEquals(List(16) { 40 }, rolls(dragonRage))

        val dragonRageFairy = build(
            "Dragon Rage",
            d = observation(false, speciesId = 36, speciesName = "Clefable", types = listOf("Fairy")),
            r = request("Dragon Rage", defenderSpecies = "Clefable")
        ) as CalcRequestOutcome.Ready
        assertEquals(List(16) { 0 }, rolls(dragonRageFairy))

        val sonicBoom = build("Sonic Boom") as CalcRequestOutcome.Ready
        assertEquals(List(16) { 20 }, rolls(sonicBoom))

        val superFang = build("Super Fang", d = observation(false, hp = 151, maxHp = 200)) as CalcRequestOutcome.Ready
        assertEquals(List(16) { 75 }, rolls(superFang))

        val superFang1Hp = build("Super Fang", d = observation(false, hp = 1, maxHp = 200)) as CalcRequestOutcome.Ready
        assertEquals(List(16) { 1 }, rolls(superFang1Hp))

        // Super Fang fails closed when defender HP is unobserved.
        val superFangNoHp = build("Super Fang", d = observation(false, hpObserved = false))
        assertTrue(superFangNoHp is CalcRequestOutcome.Refused)
    }

    @Test
    fun `HP-ratio scaled moves scale accurately with live attacker HP and fail closed when HP is unobserved`() {
        val flailFull = rolls(build("Flail", a = observation(true, hp = 200, maxHp = 200)) as CalcRequestOutcome.Ready)
        val flailLow = rolls(build("Flail", a = observation(true, hp = 1, maxHp = 200)) as CalcRequestOutcome.Ready)
        assertTrue("1 HP Flail (200 BP) must deal far more than full-HP Flail (20 BP)", flailLow.first() > flailFull.last() * 5)

        val reversalLow = rolls(build("Reversal", a = observation(true, hp = 10, maxHp = 200)) as CalcRequestOutcome.Ready)
        val reversalFull = rolls(build("Reversal", a = observation(true, hp = 200, maxHp = 200)) as CalcRequestOutcome.Ready)
        assertTrue(reversalLow.first() > reversalFull.last() * 4)

        val eruptionFull = rolls(build("Eruption", a = observation(true, hp = 200, maxHp = 200)) as CalcRequestOutcome.Ready)
        val eruptionHalf = rolls(build("Eruption", a = observation(true, hp = 100, maxHp = 200)) as CalcRequestOutcome.Ready)
        assertTrue("Full-HP Eruption (150 BP) must exceed half-HP Eruption (75 BP)", eruptionFull.first() > eruptionHalf.last())

        val waterSpoutFull = rolls(build("Water Spout", a = observation(true, hp = 200, maxHp = 200)) as CalcRequestOutcome.Ready)
        val waterSpoutLow = rolls(build("Water Spout", a = observation(true, hp = 1, maxHp = 300)) as CalcRequestOutcome.Ready)
        assertTrue(waterSpoutFull.first() > waterSpoutLow.last() * 10)

        for (move in listOf("Flail", "Reversal", "Eruption", "Water Spout")) {
            val refused = build(move, a = observation(true, hpObserved = false))
            assertTrue("$move must refuse when attacker HP is unobserved", refused is CalcRequestOutcome.Refused)
        }
    }

    @Test
    fun `situational moves and Mortal Spin admit cleanly with caveats and Singles-only enforcement`() {
        for (move in listOf("Pursuit", "Assurance", "Last Resort", "Sucker Punch")) {
            val ready = build(move) as CalcRequestOutcome.Ready
            val res = calculate(buildCalcRequestJson(ready.request))
            assertTrue("$move must succeed", res.getBoolean("success"))
            assertTrue("$move must emit non-empty damageScope caveat", res.optString("damageScope").isNotBlank())
        }

        val mortalNeutral = rolls(build("Mortal Spin") as CalcRequestOutcome.Ready)
        val mortalSheer = rolls(build("Mortal Spin", a = observation(true, ability = "Sheer Force")) as CalcRequestOutcome.Ready)
        assertTrue("Sheer Force must boost Mortal Spin", mortalSheer.last() > mortalNeutral.last())

        // All 14 post-beta moves refuse Doubles and semi-invulnerable targets.
        val aBase = observation(true, battlersCount = 4)
        val dBase = observation(false, battlersCount = 4)
        val packet = Baseline.doublesPacket(aBase.state, dBase.state)
        val aDbl = aBase.copy(state = aBase.state.copy(doubles = packet))
        val dDbl = dBase.copy(state = dBase.state.copy(doubles = packet))
        for (move in listOf("Seismic Toss", "Dragon Rage", "Flail", "Eruption", "Pursuit", "Sucker Punch", "Mortal Spin")) {
            val dbl = build(move, a = aDbl, d = dDbl, r = request(move, gameType = "Doubles"))
            assertTrue("$move must refuse Doubles", dbl is CalcRequestOutcome.Refused)
            val semi = build(move, d = observation(false, semiInvulnerable = 1))
            assertTrue("$move must refuse semi-invulnerable defender", semi is CalcRequestOutcome.Refused)
        }

        // Reflect-damage moves remain refused.
        for (move in listOf("Counter", "Mirror Coat", "Metal Burst")) {
            assertTrue("$move must stay refused", build(move) is CalcRequestOutcome.Refused)
        }
    }

    @Test
    fun `Sucker Punch under Psychic Terrain fails closed for AFFECTED and UNKNOWN or null and clears only NOT_AFFECTED`() {
        val psychicMask = HnsFieldStatus.PSYCHIC_TERRAIN.mask

        // End-to-end grounded defender (Water Blastoise -> AFFECTED) must be refused with HNS_PRIORITY_BLOCKED.
        val grounded = build(
            "Sucker Punch",
            a = observation(true, fieldStatuses = psychicMask),
            d = observation(false, fieldStatuses = psychicMask)
        )
        val groundedRefused = grounded as? CalcRequestOutcome.Refused
            ?: error("Sucker Punch vs grounded defender under Psychic Terrain must refuse, got $grounded")
        assertTrue(
            "Grounded defender under Psychic Terrain must emit HNS_PRIORITY_BLOCKED",
            CalcLimitation.HNS_PRIORITY_BLOCKED in groundedRefused.verdict.blockingLimitations
        )

        // End-to-end ungrounded defender (Flying Pidgeot -> NOT_AFFECTED) must clear Psychic Terrain cleanly.
        val ungrounded = build(
            "Sucker Punch",
            a = observation(true, fieldStatuses = psychicMask),
            d = observation(false, speciesId = 18, speciesName = "Pidgeot", types = listOf("Normal", "Flying"), fieldStatuses = psychicMask),
            r = request("Sucker Punch", defenderSpecies = "Pidgeot")
        )
        val ungroundedReady = ungrounded as? CalcRequestOutcome.Ready
            ?: error("Sucker Punch vs ungrounded Flying defender under Psychic Terrain must clear, got $ungrounded")
        assertFalse(CalcLimitation.HNS_PRIORITY_BLOCKED in ungroundedReady.verdict.limitations)
        assertFalse(CalcLimitation.HNS_FIELD_STATUS_NOT_MODELLED in ungroundedReady.verdict.limitations)

        // Direct authority + field-policy verification for AFFECTED, UNKNOWN, null, and NOT_AFFECTED.
        val baseReady = build("Sucker Punch") as CalcRequestOutcome.Ready
        val baseLive = checkNotNull(baseReady.request.hnsLiveBattleState)

        fun withTerrain(app: HnsTerrainApplicability?): DamageCalculationRequest =
            baseReady.request.copy(
                hnsLiveBattleState = baseLive.copy(
                    fieldStatuses = psychicMask,
                    defenderTerrainApplicability = app
                )
            )

        assertTrue(
            CalcLimitation.HNS_PRIORITY_BLOCKED in
                HnsPostBetaMoveAuthority.limitations(withTerrain(HnsTerrainApplicability.AFFECTED), HnsPostBetaMoveAuthority.MOVE_SUCKER_PUNCH)
        )
        assertTrue(
            CalcLimitation.HNS_IMMUNITY_CONTEXT_UNVERIFIED in
                HnsPostBetaMoveAuthority.limitations(withTerrain(HnsTerrainApplicability.UNKNOWN), HnsPostBetaMoveAuthority.MOVE_SUCKER_PUNCH)
        )
        assertTrue(
            CalcLimitation.HNS_IMMUNITY_CONTEXT_UNVERIFIED in
                HnsPostBetaMoveAuthority.limitations(withTerrain(null), HnsPostBetaMoveAuthority.MOVE_SUCKER_PUNCH)
        )
        assertTrue(
            HnsPostBetaMoveAuthority.limitations(withTerrain(HnsTerrainApplicability.NOT_AFFECTED), HnsPostBetaMoveAuthority.MOVE_SUCKER_PUNCH).isEmpty()
        )

        val psychicState = HnsFieldState.decode(psychicMask)
        fun assessField(app: HnsTerrainApplicability?): HnsFieldRequestDecision =
            HnsFieldContextPolicy.assess(
                psychicState,
                HnsFieldContextPolicy.contextForRequest(
                    withTerrain(app),
                    selectedStrikeModelled = true,
                    moveId = HnsPostBetaMoveAuthority.MOVE_SUCKER_PUNCH
                )
            ).single()

        assertEquals(HnsFieldRequestRelevance.RELEVANT, assessField(HnsTerrainApplicability.AFFECTED).relevance)
        assertEquals(HnsFieldRequestRelevance.UNKNOWN, assessField(HnsTerrainApplicability.UNKNOWN).relevance)
        assertEquals(HnsFieldRequestRelevance.UNKNOWN, assessField(null).relevance)
        assertEquals(HnsFieldRequestRelevance.PROVEN_IRRELEVANT, assessField(HnsTerrainApplicability.NOT_AFFECTED).relevance)
    }

    @Test
    fun `newly handled abilities clear proven-irrelevant contexts and stay fail-closed when relevant or unknown`() {
        fun assertFullyCleared(label: String, outcome: CalcRequestOutcome) {
            val ready = outcome as? CalcRequestOutcome.Ready
                ?: error("$label expected Ready but got $outcome")
            assertFalse(
                "$label must not retain HNS_ABILITY_EFFECT_NOT_MODELLED",
                CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED in ready.verdict.limitations
            )
            assertTrue(
                "$label must not produce ignoredMechanics caveats",
                ready.verdict.ignoredMechanics.isEmpty()
            )
        }

        fun assertHardRefusedAbility(label: String, outcome: CalcRequestOutcome) {
            // All 6 abilities have HnsGroupETier.HARD_REFUSAL in HnsGroupEData, so non-cleared
            // contexts resolve to UNKNOWN -> softLimitationHasCompleteEvidence == false -> Refused.
            val refused = outcome as? CalcRequestOutcome.Refused
                ?: error("$label expected Refused (Group E HARD_REFUSAL) but got $outcome")
            assertTrue(
                "$label must block on HNS_ABILITY_EFFECT_NOT_MODELLED",
                CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED in refused.verdict.blockingLimitations
            )
        }

        // Heavy Metal / Light Metal clear on non-weight moves on both sides.
        for (ab in listOf("Heavy Metal", "Light Metal")) {
            assertFullyCleared("Attacker $ab clears Tackle", build("Tackle", a = observation(true, ability = ab)))
            assertFullyCleared("Defender $ab clears Tackle", build("Tackle", d = observation(false, ability = ab)))
        }
        // Scrappy / Mind's Eye clear on defender side and on non-Ghost attacker contexts;
        // Ghost-bypass attacker contexts stay refused by outer policy (Group E HARD_REFUSAL).
        for (ab in listOf("Scrappy", "Mind's Eye")) {
            assertFullyCleared("Defender $ab clears Tackle", build("Tackle", d = observation(false, ability = ab)))
            assertFullyCleared("Attacker $ab vs Water clears Tackle", build("Tackle", a = observation(true, ability = ab)))
            assertHardRefusedAbility(
                "Attacker $ab vs Ghost stays refused by outer policy",
                build(
                    "Tackle",
                    a = observation(true, ability = ab),
                    d = observation(false, speciesId = 94, speciesName = "Gengar", types = listOf("Ghost", "Poison")),
                    r = request("Tackle", defenderSpecies = "Gengar")
                )
            )
        }
        // Infiltrator clears on defender side and on attacker side with no screens or Substitute;
        // Reflect active stays refused by outer policy (Group E HARD_REFUSAL).
        assertFullyCleared("Defender Infiltrator clears", build("Tackle", d = observation(false, ability = "Infiltrator")))
        assertFullyCleared("Attacker Infiltrator without screens clears", build("Tackle", a = observation(true, ability = "Infiltrator")))
        assertHardRefusedAbility(
            "Attacker Infiltrator with Reflect remains refused by outer policy",
            build("Tackle", a = observation(true, ability = "Infiltrator"), d = observation(false, sideStatuses = 1))
        )
        // Unaware clears when opposing stat stage is 0, and stays refused when non-zero.
        assertFullyCleared("Attacker Unaware with 0 def stage clears", build("Tackle", a = observation(true, ability = "Unaware")))
        assertFullyCleared("Defender Unaware with 0 atk stage clears", build("Tackle", d = observation(false, ability = "Unaware")))
        assertHardRefusedAbility(
            "Attacker Unaware with +2 def stage stays refused by outer policy",
            build("Tackle", a = observation(true, ability = "Unaware"), d = observation(false, statStages = listOf(0, 0, 2, 0, 0, 0, 0, 0)))
        )
    }
}
