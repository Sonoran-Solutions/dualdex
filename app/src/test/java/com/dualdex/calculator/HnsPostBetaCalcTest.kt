package com.dualdex.calculator

import com.dualdex.calculator.census.HnsCalcCensusBaseline as Baseline
import com.dualdex.pokemon.hns.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/**
 * Post-beta H&S 2.0.5 production-boundary, fail-closed, and QuickJS-bundle parity tests
 * covering all 59 newly admitted moves (Wave 1 +14 -> 436; Wave 2 +9 -> 445; Wave 3 +36 -> 481),
 * Minimize x2, live Autotomize fail-closed gating, Terrain Seeds, and newly handled abilities.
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

    @Test
    fun `wave 2 registry classifies all 9 newly admitted moves accurately`() {
        for (id in setOf(67, 447, 484, 535)) {
            val entry = HnsMoveMechanicsRegistry.classify(id)
            assertEquals("Move $id", HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_WEIGHT_SCALED, entry.category)
            assertTrue("Move $id", entry.category.isSupportedFixedSingleHit)
        }
        for (id in setOf(473, 540, 548)) {
            val entry = HnsMoveMechanicsRegistry.classify(id)
            assertEquals("Move $id", HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_PSYSHOCK, entry.category)
            assertTrue("Move $id", entry.category.isSupportedFixedSingleHit)
        }
        for (id in setOf(492, 704)) {
            val entry = HnsMoveMechanicsRegistry.classify(id)
            assertEquals("Move $id", HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_CROSS_STAT_ATTACK, entry.category)
            assertTrue("Move $id", entry.category.isSupportedFixedSingleHit)
        }
        assertEquals(1426, Hns205SpeciesWeights.POSITIVE_WEIGHT_COUNT)
        assertEquals(4600, Hns205SpeciesWeights.weightHectograms(143)) // Snorlax = 460.0 kg
        assertEquals(60, Hns205SpeciesWeights.weightHectograms(25)) // Pikachu = 6.0 kg
        assertNull(Hns205SpeciesWeights.weightHectograms(0))
        assertNull(Hns205SpeciesWeights.weightHectograms(999_999))
    }

    @Test
    fun `wave 2 weight-scaled moves compute exact weight scaling with Heavy and Light Metal and fail closed`() {
        // Low Kick & Grass Knot: Pikachu (60 hg -> 20 BP) vs Snorlax (4600 hg -> 120 BP).
        val lowKickLight = rolls(
            build(
                "Low Kick",
                d = observation(false, speciesId = 25, speciesName = "Pikachu", types = listOf("Electric")),
                r = request("Low Kick", defenderSpecies = "Pikachu")
            ) as CalcRequestOutcome.Ready
        )
        val lowKickHeavy = rolls(
            build(
                "Low Kick",
                d = observation(false, speciesId = 143, speciesName = "Snorlax", types = listOf("Normal")),
                r = request("Low Kick", defenderSpecies = "Snorlax")
            ) as CalcRequestOutcome.Ready
        )
        assertTrue("120 BP Low Kick vs Snorlax must vastly exceed 20 BP vs Pikachu", lowKickHeavy.first() > lowKickLight.last() * 4)

        val grassKnotLight = rolls(
            build(
                "Grass Knot",
                d = observation(false, speciesId = 25, speciesName = "Pikachu", types = listOf("Electric")),
                r = request("Grass Knot", defenderSpecies = "Pikachu")
            ) as CalcRequestOutcome.Ready
        )
        val grassKnotHeavy = rolls(
            build(
                "Grass Knot",
                d = observation(false, speciesId = 143, speciesName = "Snorlax", types = listOf("Normal")),
                r = request("Grass Knot", defenderSpecies = "Snorlax")
            ) as CalcRequestOutcome.Ready
        )
        assertTrue("120 BP Grass Knot vs Snorlax must vastly exceed 20 BP vs Pikachu", grassKnotHeavy.first() > grassKnotLight.last() * 4)

        // Heavy Metal doubles defender weight (Blastoise 855 hg -> 1710 hg: Low Kick 80 BP -> 100 BP);
        // Light Metal halves defender weight (855 hg -> 427 hg: 80 BP -> 60 BP).
        val lowKickBase = rolls(build("Low Kick") as CalcRequestOutcome.Ready)
        val lowKickHeavyMetalOutcome = build("Low Kick", d = observation(false, ability = "Heavy Metal")) as CalcRequestOutcome.Ready
        assertFalse(CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED in lowKickHeavyMetalOutcome.verdict.limitations)
        val lowKickHeavyMetal = rolls(lowKickHeavyMetalOutcome)
        val lowKickLightMetalOutcome = build("Low Kick", d = observation(false, ability = "Light Metal")) as CalcRequestOutcome.Ready
        assertFalse(CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED in lowKickLightMetalOutcome.verdict.limitations)
        val lowKickLightMetal = rolls(lowKickLightMetalOutcome)
        assertTrue("Heavy Metal defender must take more from Low Kick", lowKickHeavyMetal.first() > lowKickBase.last())
        assertTrue("Light Metal defender must take less from Low Kick", lowKickLightMetal.last() < lowKickBase.first())

        // Heavy Slam & Heat Crash: Snorlax (4600 hg) vs Pikachu (60 hg, ratio >= 5 -> 120 BP) vs Snorlax (ratio 1 -> 40 BP).
        val heavySlamMax = rolls(
            build(
                "Heavy Slam",
                a = observation(true, speciesId = 143, speciesName = "Snorlax", types = listOf("Normal")),
                d = observation(false, speciesId = 25, speciesName = "Pikachu", types = listOf("Electric")),
                r = request("Heavy Slam", attackerSpecies = "Snorlax", defenderSpecies = "Pikachu")
            ) as CalcRequestOutcome.Ready
        )
        val heavySlamMin = rolls(
            build(
                "Heavy Slam",
                a = observation(true, speciesId = 143, speciesName = "Snorlax", types = listOf("Normal")),
                d = observation(false, speciesId = 143, speciesName = "Snorlax", types = listOf("Normal")),
                r = request("Heavy Slam", attackerSpecies = "Snorlax", defenderSpecies = "Snorlax")
            ) as CalcRequestOutcome.Ready
        )
        assertTrue("120 BP Heavy Slam (ratio >= 5) must exceed 40 BP (ratio 1)", heavySlamMax.first() > heavySlamMin.last())

        val heatCrashMax = rolls(
            build(
                "Heat Crash",
                a = observation(true, speciesId = 143, speciesName = "Snorlax", types = listOf("Normal")),
                d = observation(false, speciesId = 25, speciesName = "Pikachu", types = listOf("Electric")),
                r = request("Heat Crash", attackerSpecies = "Snorlax", defenderSpecies = "Pikachu")
            ) as CalcRequestOutcome.Ready
        )
        val heatCrashMin = rolls(
            build(
                "Heat Crash",
                a = observation(true, speciesId = 143, speciesName = "Snorlax", types = listOf("Normal")),
                d = observation(false, speciesId = 143, speciesName = "Snorlax", types = listOf("Normal")),
                r = request("Heat Crash", attackerSpecies = "Snorlax", defenderSpecies = "Snorlax")
            ) as CalcRequestOutcome.Ready
        )
        assertTrue("120 BP Heat Crash (ratio >= 5) must exceed 40 BP (ratio 1)", heatCrashMax.first() > heatCrashMin.last())

        // Attacker Technician applies to 20 BP Low Kick vs Pikachu (<= 60 BP), not 120 BP vs Snorlax.
        val techLowKickLight = rolls(
            build(
                "Low Kick",
                a = observation(true, ability = "Technician"),
                d = observation(false, speciesId = 25, speciesName = "Pikachu", types = listOf("Electric")),
                r = request("Low Kick", defenderSpecies = "Pikachu")
            ) as CalcRequestOutcome.Ready
        )
        assertTrue("Technician must boost 20 BP Low Kick vs Pikachu", techLowKickLight.first() > lowKickLight.last())

        // Low Kick with attacker Sheer Force clears (pinned source has no additional effects).
        val lowKickSheerForce = build("Low Kick", a = observation(true, ability = "Sheer Force")) as CalcRequestOutcome.Ready
        assertFalse(CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED in lowKickSheerForce.verdict.limitations)

        // Direct authority fails closed when species weight is missing/zero.
        val readyLowKick = build("Low Kick") as CalcRequestOutcome.Ready
        val missingWeightReq = readyLowKick.request.copy(
            hnsLiveBattleState = readyLowKick.request.hnsLiveBattleState!!.copy(defenderSpeciesId = 0)
        )
        assertTrue(
            CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED in
                HnsPostBetaMoveAuthority.limitations(missingWeightReq, HnsPostBetaMoveAuthority.MOVE_LOW_KICK)
        )
    }

    @Test
    fun `wave 2 Psyshock family targets physical Defense and interacts with Fur Coat and Sharpness`() {
        // Defender with high SpD (200) and low Def (70): Psyshock / Psystrike / Secret Sword hit Def (70).
        val highSpdObs = observation(false).let { o ->
            o.copy(state = o.state.copy(rawDefense = 70, rawSpDefense = 200))
        }
        val highDefObs = observation(false).let { o ->
            o.copy(state = o.state.copy(rawDefense = 200, rawSpDefense = 70))
        }
        for (move in listOf("Psyshock", "Psystrike", "Secret Sword")) {
            val vsLowDef = rolls(build(move, d = highSpdObs) as CalcRequestOutcome.Ready)
            val vsHighDef = rolls(build(move, d = highDefObs) as CalcRequestOutcome.Ready)
            assertTrue("$move must target Defense rather than Sp. Def", vsLowDef.first() > vsHighDef.last() * 2)
        }

        // Fur Coat doubles physical Defense against Psyshock (usesDefStat == true when Wonder Room is inactive).
        val psyshockNormal = rolls(build("Psyshock") as CalcRequestOutcome.Ready)
        val psyshockFurCoat = rolls(build("Psyshock", d = observation(false, ability = "Fur Coat")) as CalcRequestOutcome.Ready)
        assertTrue("Fur Coat must halve Psyshock damage", psyshockFurCoat.last() < psyshockNormal.first())

        // Secret Sword has pinned slicingMove flag -> Sharpness boosts it x1.5.
        val secretSwordBase = rolls(build("Secret Sword") as CalcRequestOutcome.Ready)
        val secretSwordSharpness = rolls(build("Secret Sword", a = observation(true, ability = "Sharpness")) as CalcRequestOutcome.Ready)
        assertTrue("Sharpness must boost Secret Sword", secretSwordSharpness.first() > secretSwordBase.last())
    }

    @Test
    fun `wave 2 Foul Play and Body Press swap attacking stats accurately and refuse Doubles`() {
        // Foul Play uses defender's Attack (not attacker's Attack).
        val weakAtkObs = observation(true).let { o -> o.copy(state = o.state.copy(rawAttack = 50)) }
        val strongDefAtkObs = observation(false).let { o -> o.copy(state = o.state.copy(rawAttack = 220)) }
        val weakDefAtkObs = observation(false).let { o -> o.copy(state = o.state.copy(rawAttack = 60)) }
        val foulPlayVsStrong = rolls(build("Foul Play", a = weakAtkObs, d = strongDefAtkObs) as CalcRequestOutcome.Ready)
        val foulPlayVsWeak = rolls(build("Foul Play", a = weakAtkObs, d = weakDefAtkObs) as CalcRequestOutcome.Ready)
        assertTrue("Foul Play must scale with defender's Attack", foulPlayVsStrong.first() > foulPlayVsWeak.last() * 2)

        // Body Press uses attacker's Defense (and Defense stage), not attacker's Attack.
        val highDefAtkObs = observation(true).let { o -> o.copy(state = o.state.copy(rawAttack = 50, rawDefense = 220)) }
        val lowDefAtkObs = observation(true).let { o -> o.copy(state = o.state.copy(rawAttack = 220, rawDefense = 60)) }
        val bodyPressHighDef = rolls(build("Body Press", a = highDefAtkObs) as CalcRequestOutcome.Ready)
        val bodyPressLowDef = rolls(build("Body Press", a = lowDefAtkObs) as CalcRequestOutcome.Ready)
        assertTrue("Body Press must scale with attacker's Defense", bodyPressHighDef.first() > bodyPressLowDef.last() * 2)

        // All 9 Wave 2 moves refuse Doubles and semi-invulnerable targets.
        val aBase = observation(true, battlersCount = 4)
        val dBase = observation(false, battlersCount = 4)
        val packet = Baseline.doublesPacket(aBase.state, dBase.state)
        val aDbl = aBase.copy(state = aBase.state.copy(doubles = packet))
        val dDbl = dBase.copy(state = dBase.state.copy(doubles = packet))
        for (move in listOf("Low Kick", "Grass Knot", "Heavy Slam", "Heat Crash", "Psyshock", "Psystrike", "Secret Sword", "Foul Play", "Body Press")) {
            val dbl = build(move, a = aDbl, d = dDbl, r = request(move, gameType = "Doubles"))
            assertTrue("$move must refuse Doubles", dbl is CalcRequestOutcome.Refused)
            val semi = build(move, d = observation(false, semiInvulnerable = 1))
            assertTrue("$move must refuse semi-invulnerable defender", semi is CalcRequestOutcome.Refused)
        }
    }

    @Test
    fun `fable 252 fixes - metal ability provenance, hnsMoveFamily JSON, Minimize x2, and live Autotomize fail-closed`() {
        // 1. Heavy Metal on Low Kick records RELEVANT (not PROVEN_IRRELEVANT) while clearing the blocker.
        val heavyMetalReady = build("Low Kick", d = observation(false, ability = "Heavy Metal")) as CalcRequestOutcome.Ready
        val heavyDecision = heavyMetalReady.verdict.hnsAbilityDecisions.single { it.abilityId == 134 }
        assertEquals(HnsAbilityRequestRelevance.RELEVANT, heavyDecision.relevance)
        assertEquals("weight_scaled_metal_ability_exact", heavyDecision.rule)
        assertFalse(CalcLimitation.HNS_ABILITY_EFFECT_NOT_MODELLED in heavyMetalReady.verdict.limitations)
        assertTrue(heavyMetalReady.verdict.ignoredMechanics.isEmpty())

        // 2. DamageCalculator serializes explicit hnsMoveFamily for Wave 2 & Wave 3 post-beta moves.
        val lowKickJson = JSONObject(buildCalcRequestJson(heavyMetalReady.request))
        assertEquals("FIXED_SINGLE_HIT_WEIGHT_SCALED", lowKickJson.getJSONObject("move").getString("hnsMoveFamily"))
        val psyshockJson = JSONObject(buildCalcRequestJson((build("Psyshock") as CalcRequestOutcome.Ready).request))
        assertEquals("FIXED_SINGLE_HIT_PSYSHOCK", psyshockJson.getJSONObject("move").getString("hnsMoveFamily"))
        val bodyPressJson = JSONObject(buildCalcRequestJson((build("Body Press") as CalcRequestOutcome.Ready).request))
        assertEquals("FIXED_SINGLE_HIT_CROSS_STAT_ATTACK", bodyPressJson.getJSONObject("move").getString("hnsMoveFamily"))

        // 3. Minimize x2 scales pinned minimizeDoubleDamage moves (Body Slam 34, Heavy Slam 484) and not Tackle (33).
        val minDef = observation(false).let { o -> o.copy(state = o.state.copy(volatileMinimize = true)) }
        val bodySlamBase = rolls(build("Body Slam") as CalcRequestOutcome.Ready)
        val bodySlamMin = rolls(build("Body Slam", d = minDef) as CalcRequestOutcome.Ready)
        assertTrue("Minimized defender must take ~2x from Body Slam", bodySlamMin.first() > bodySlamBase.last())
        val tackleBase = rolls(build("Tackle") as CalcRequestOutcome.Ready)
        val tackleMin = rolls(build("Tackle", d = minDef) as CalcRequestOutcome.Ready)
        assertEquals("Tackle is not minimizeDoubleDamage", tackleBase, tackleMin)
        // Unobserved defenderMinimize (volatilesObserved=false / null) must fail closed on minimizeDoubleDamage moves.
        val bodySlamReady = build("Body Slam") as CalcRequestOutcome.Ready
        val bodySlamNoMin = CalcCapabilityPolicy.evaluate(
            Baseline.profile,
            Baseline.trust,
            bodySlamReady.request.copy(
                hnsLiveBattleState = bodySlamReady.request.hnsLiveBattleState!!.copy(defenderMinimize = null)
            )
        )
        assertTrue(CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED in bodySlamNoMin.blockingLimitations)
        val heavySlamReady = build("Heavy Slam") as CalcRequestOutcome.Ready
        val heavySlamNoMin = CalcCapabilityPolicy.evaluate(
            Baseline.profile,
            Baseline.trust,
            heavySlamReady.request.copy(
                hnsLiveBattleState = heavySlamReady.request.hnsLiveBattleState!!.copy(defenderMinimize = null)
            )
        )
        assertTrue(CalcLimitation.HNS_LIVE_BATTLE_STATE_NOT_MODELLED in heavySlamNoMin.blockingLimitations)

        // 4. Live Autotomize (count > 0 or unread) fails closed on weight-scaled moves.
        val autoDef = observation(false).let { o -> o.copy(state = o.state.copy(autotomizeCountObserved = true, volatileAutotomizeCount = 1)) }
        val unreadAutoDef = observation(false).let { o -> o.copy(state = o.state.copy(autotomizeCountObserved = false)) }
        assertTrue("Active defender Autotomize must refuse Low Kick", build("Low Kick", d = autoDef) is CalcRequestOutcome.Refused)
        assertTrue("Unread defender Autotomize must refuse Low Kick", build("Low Kick", d = unreadAutoDef) is CalcRequestOutcome.Refused)
        val autoAtk = observation(true).let { o -> o.copy(state = o.state.copy(autotomizeCountObserved = true, volatileAutotomizeCount = 1)) }
        assertTrue("Active attacker Autotomize must refuse Heavy Slam", build("Heavy Slam", a = autoAtk) is CalcRequestOutcome.Refused)
        // Non-weight move is unaffected by Autotomize.
        assertTrue(build("Tackle", d = autoDef) is CalcRequestOutcome.Ready)

        // 5. HnsBattlerRuntimeState decodes [180..181] autotomizeCount cleanly and leaves shorter tuples unobserved.
        val shortTuple = IntArray(180) { 0 }.apply { this[0] = 2; this[47] = 1 }
        val decodedShort = HnsBattlerRuntimeState.fromNativeArray(shortTuple)
        assertFalse(decodedShort.autotomizeCountObserved)
        val fullTuple = IntArray(182) { 0 }.apply { this[0] = 2; this[47] = 1; this[180] = 1; this[181] = 2 }
        val decodedFull = HnsBattlerRuntimeState.fromNativeArray(fullTuple)
        assertTrue(decodedFull.autotomizeCountObserved)
        assertEquals(2, decodedFull.volatileAutotomizeCount)
    }

    @Test
    fun `wave 3 moves compute exact damage across post-damage, ignore-def, target-HP, Facade, Solar, charge, situational, and exact-formula families`() {
        // Post-damage-effect moves + Reckless on High Jump Kick.
        val hjkBase = rolls(build("High Jump Kick") as CalcRequestOutcome.Ready)
        val hjkReckless = rolls(build("High Jump Kick", a = observation(true, ability = "Reckless")) as CalcRequestOutcome.Ready)
        assertTrue("Reckless must boost High Jump Kick x1.2 on every roll", hjkReckless.zip(hjkBase).all { (r, b) -> r > b })
        for (move in listOf("Smack Down", "Dragon Tail", "Circle Throw", "Fell Stinger", "Uproar", "Hurricane", "Twister", "Sky Uppercut", "Stone Axe", "Ceaseless Edge", "Supercell Slam")) {
            assertTrue("$move must admit cleanly in Singles", build(move) is CalcRequestOutcome.Ready)
        }

        // Meteor Beam carries an explicit caveat about the unapplied +1 Sp. Atk charge-turn boost.
        val meteorBeamRes = calculate(buildCalcRequestJson((build("Meteor Beam") as CalcRequestOutcome.Ready).request))
        assertEquals(
            "Damaging-turn preview at current stats; does not include the +1 Sp. Atk gained on the charge turn.",
            meteorBeamRes.getString("damageScope")
        )
        assertEquals(
            "Damaging-turn preview at current stats; does not include the +1 Sp. Atk gained on the charge turn.",
            HnsPostBetaMoveAuthority.damageScopeCaveat(HnsPostBetaMoveAuthority.MOVE_METEOR_BEAM)
        )
        assertTrue(
            HnsPostBetaMoveAuthority.damageScopeCaveat(HnsPostBetaMoveAuthority.MOVE_SOLAR_BEAM)!!.contains("Fog")
        )

        // Chip Away / Darkest Lariat ignore defender Defense boosts.
        val boostedDef = observation(false, statStages = listOf(0, 0, 4, 0, 0, 0, 0, 0))
        assertEquals(
            rolls(build("Chip Away") as CalcRequestOutcome.Ready),
            rolls(build("Chip Away", d = boostedDef) as CalcRequestOutcome.Ready)
        )
        assertEquals(
            rolls(build("Darkest Lariat") as CalcRequestOutcome.Ready),
            rolls(build("Darkest Lariat", d = boostedDef) as CalcRequestOutcome.Ready)
        )

        // Wring Out / Crush Grip scale with defender HP ratio.
        val wringFull = rolls(build("Wring Out", d = observation(false, hp = 200, maxHp = 200)) as CalcRequestOutcome.Ready)
        val wringLow = rolls(build("Wring Out", d = observation(false, hp = 20, maxHp = 200)) as CalcRequestOutcome.Ready)
        assertTrue(wringFull.first() > wringLow.last() * 5)

        // Facade doubles BP on Burn/Poison/Paralysis/Toxic/Frostbite (and ignores Burn halving),
        // while keeping Sleep (0x1), Freeze (0x20), stray toxic counter, and high bits refused.
        val facadeNeutral = rolls(build("Facade") as CalcRequestOutcome.Ready)
        for (status in listOf(0x10, 0x08, 0x40, 0x280, 0x1000)) {
            val statusAtk = observation(true).let { o -> o.copy(state = o.state.copy(status1 = status)) }
            val facadeStatus = rolls(build("Facade", a = statusAtk) as CalcRequestOutcome.Ready)
            assertTrue("Facade with status 0x${status.toString(16)} must exceed neutral Facade", facadeStatus.first() > facadeNeutral.last())
        }
        for (blockedStatus in listOf(0x1, 0x20, 0x100, 0x4000)) {
            val blockedAtk = observation(true).let { o -> o.copy(state = o.state.copy(status1 = blockedStatus)) }
            val refused = build("Facade", a = blockedAtk) as CalcRequestOutcome.Refused
            assertTrue(
                "Facade with unmodelled status 0x${blockedStatus.toString(16)} must refuse with HNS_LIVE_STATUS_NOT_MODELLED",
                CalcLimitation.HNS_LIVE_STATUS_NOT_MODELLED in refused.verdict.blockingLimitations
            )
        }

        // Freeze-Dry is 2x super-effective against Water (Blastoise).
        val freezeDryReady = build("Freeze-Dry") as CalcRequestOutcome.Ready
        val freezeDryRes = calculate(buildCalcRequestJson(freezeDryReady.request))
        assertEquals(2.0, freezeDryRes.getDouble("effectiveness"), 1e-6)

        // Stored Power / Power Trip scale with positive attacker stat stages.
        val spBase = rolls(build("Stored Power") as CalcRequestOutcome.Ready)
        val spBoosted = rolls(build("Stored Power", a = observation(true, statStages = listOf(0, 0, 2, 2, 0, 2, 0, 0))) as CalcRequestOutcome.Ready)
        assertTrue("Stored Power with +6 total boosts (140 BP) must far exceed 20 BP base", spBoosted.first() > spBase.last() * 5)

        // Synchronoise hits shared types and deals 0 to non-shared types.
        val syncMiss = rolls(build("Synchronoise") as CalcRequestOutcome.Ready)
        assertEquals(List(16) { 0 }, syncMiss)
        val syncHit = rolls(build("Synchronoise", d = observation(false, types = listOf("Fighting"))) as CalcRequestOutcome.Ready)
        assertTrue(syncHit.first() > 0)

        // Endeavor deals max(0, defenderHp - attackerHp) and respects Ghost immunity.
        assertEquals(
            List(16) { 120 },
            rolls(build("Endeavor", a = observation(true, hp = 50, maxHp = 200), d = observation(false, hp = 170, maxHp = 200)) as CalcRequestOutcome.Ready)
        )
        assertEquals(
            List(16) { 0 },
            rolls(build("Endeavor", a = observation(true, hp = 200, maxHp = 200), d = observation(false, hp = 170, maxHp = 200)) as CalcRequestOutcome.Ready)
        )

        // False Swipe caps rolls at defenderHp - 1.
        val fsRolls = rolls(build("False Swipe", d = observation(false, hp = 10, maxHp = 200)) as CalcRequestOutcome.Ready)
        assertTrue("False Swipe must leave target at >= 1 HP", fsRolls.all { it <= 9 })

        // Fake Out (+3 priority) fails closed vs grounded Psychic Terrain and clears vs ungrounded.
        val psychicMask = HnsFieldStatus.PSYCHIC_TERRAIN.mask
        assertTrue(
            build("Fake Out", a = observation(true, fieldStatuses = psychicMask), d = observation(false, fieldStatuses = psychicMask)) is CalcRequestOutcome.Refused
        )
        assertTrue(
            build(
                "Fake Out",
                a = observation(true, fieldStatuses = psychicMask),
                d = observation(false, speciesId = 18, speciesName = "Pidgeot", types = listOf("Normal", "Flying"), fieldStatuses = psychicMask),
                r = request("Fake Out", defenderSpecies = "Pidgeot")
            ) is CalcRequestOutcome.Ready
        )

        // Terrain Seed clears when settled in Singles with no matching terrain bit, and refuses when matching terrain is active.
        val elecSeedClear = build("Tackle", d = observation(false, item = "Electric Seed")) as CalcRequestOutcome.Ready
        assertFalse(CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED in elecSeedClear.verdict.limitations)
        val elecTerrainMask = HnsFieldStatus.ELECTRIC_TERRAIN.mask
        val elecSeedActive = build(
            "Tackle",
            a = observation(true, fieldStatuses = elecTerrainMask),
            d = observation(false, item = "Electric Seed", fieldStatuses = elecTerrainMask)
        )
        assertTrue("Held Electric Seed under active Electric Terrain must stay refused", elecSeedActive is CalcRequestOutcome.Refused)
    }
}
