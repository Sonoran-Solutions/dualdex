package com.dualdex.pokemon

import com.dualdex.battle.BattlePresence
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcFieldInput
import com.dualdex.calculator.CalcInputOrigin
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcRawStats
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.CalcUnboundParticipant
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.calculator.StatBlock
import com.dualdex.calculator.buildCalcRequestJson
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Pure JVM, ROM-free verification for the Wave 2 CFRU pack:
 * - Pokemon Radical Red v4.10 (`gameId=7`, 2-boot party-loaded runtime verified)
 * - Pokemon GS Chronicles v2.7.6 (`gameId=16`, 2-boot party-loaded runtime verified)
 * - Pokemon Odyssey v4.1 (`gameId=17`, live 2-mon party + SaveBlock1 + PC Box verified)
 */
class Wave2CfruPackTest {
    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "app/src/main/assets/profiles").isDirectory }
            ?: throw AssertionError("Unable to locate DualDex repository root")

    private fun bundledProfile(id: String): RomHackProfile {
        val file = File(repositoryRoot(), "app/src/main/assets/profiles/$id.json")
        return ProfileLoader.parseValidatedProfile(file.readText())
    }

    private fun exactTrust(profile: RomHackProfile): RuntimeRomTrust {
        val hash = profile.sha256Hashes.single()
        return RuntimeRomTrust(
            matchMethod = ProfileMatchMethod.EXACT_SHA256,
            detectedSha256 = hash,
            activeRomSha256 = hash,
            profileVerified = profile.isVerified,
            memoryLayoutVerified = profile.memoryLayoutVerified,
            battleStateReadVerified = profile.battleStateReadVerified,
            profileSha256Hashes = profile.sha256Hashes
        )
    }

    @Test
    fun reviewedRomConfigsRegistersAllThreeWave2CfruExactHashes() {
        val configs = RuntimeRomPackHydrator.defaultReviewedConfigs()
        val rr = configs[ReviewedCfruConfigs.RADICAL_RED_4_10_SHA256]
        val gsc = configs[ReviewedCfruConfigs.GS_CHRONICLES_2_7_6_SHA256]
        val od = configs[ReviewedCfruConfigs.POKEMON_ODYSSEY_4_1_SHA256]

        assertNotNull("Radical Red 4.10 must be registered in ReviewedRomConfigs", rr)
        assertNotNull("GS Chronicles 2.7.6 must be registered in ReviewedRomConfigs", gsc)
        assertNotNull("Pokemon Odyssey 4.1 must be registered in ReviewedRomConfigs", od)

        assertEquals(0x097B98ECL, rr!!.tables.species.baseStatsAddress)
        assertEquals(1376, rr.tables.species.count)
        assertEquals(0x091521D0L, rr.tables.moves.movesAddress)
        assertEquals(1005, rr.tables.moves.count)
        assertEquals(RuntimeTypeChartEncoding.CFRU_BYTE_MATRIX, rr.typeChart?.encoding)
        assertEquals(0, rr.typeChart?.neutralByte)
        assertEquals(1, rr.typeChart?.immuneByte)
        assertNull(rr.iconTableSpec)

        assertEquals(0x09798E18L, gsc!!.tables.species.baseStatsAddress)
        assertEquals(1313, gsc.tables.species.count)
        assertEquals(0x09D10BE3L, gsc.tables.moves.movesAddress)
        assertEquals(939, gsc.tables.moves.count)
        assertEquals(0, gsc.typeChart?.neutralByte)
        assertEquals(1, gsc.typeChart?.immuneByte)
        assertNull(gsc.iconTableSpec)

        assertEquals(0x08254784L, od!!.tables.species.baseStatsAddress)
        assertEquals(412, od.tables.species.count)
        assertEquals(0x09377CC0L, od.tables.moves.movesAddress)
        assertEquals(483, od.tables.moves.count)
        assertFalse("Odyssey has no Fairy type", od.hasFairyType)
        assertTrue("Odyssey has physical/special split", od.hasPhysicalSpecialSplit)
        assertNull("Odyssey custom Type 9 chart stays null until AETHER type exists", od.typeChart)
        assertNull(od.iconTableSpec)
    }

    @Test
    fun bundledProfilesReflectHonestPartyLoadedVerificationContract() {
        val odyssey = bundledProfile("pokemon_odyssey")
        assertEquals(17, odyssey.gameId)
        assertEquals(listOf(ReviewedCfruConfigs.POKEMON_ODYSSEY_4_1_SHA256), odyssey.sha256Hashes)
        assertTrue("pokemon_odyssey has live 2-mon party + PC Box runtime proof", odyssey.isVerified)
        assertTrue("pokemon_odyssey memoryLayoutVerified", odyssey.memoryLayoutVerified)
        assertTrue("pokemon_odyssey battleStateReadVerified must be enabled after 2-boot capture", odyssey.battleStateReadVerified)
        assertTrue("pokemon_odyssey battleUiVerified must be enabled after 2-boot UI capture", odyssey.battleUiVerified)
        assertTrue("pokemon_odyssey commandCursorVerified must be enabled", odyssey.commandCursorVerified)
        assertTrue("pokemon_odyssey moveCursorVerified must be enabled", odyssey.moveCursorVerified)
        assertFalse(odyssey.moveSelectionVerified)
        assertFalse(odyssey.interactiveControlsVerified)
        assertEquals(0x02024284, odyssey.playerPartyOffset)
        assertEquals(0x0202402C, odyssey.enemyPartyOffset)

        val odCap = CalcCapabilityPolicy.capabilityFor(odyssey)
        assertNotNull(odCap)
        assertEquals(CalcRuleset.CFRU_TIER_B, odCap!!.ruleset)
        assertEquals(CalcSupport.ESTIMATED, odCap.ceiling)
        assertEquals(listOf(CalcLimitation.TIER_B_ESTIMATED_ENGINE), odCap.alwaysLimitations)

        // Radical Red 4.10 (trainer single 0xC) and GS Chronicles 2.7.6 (wild single 0x4) both have
        // 2-boot live battle + read-only Battle UI/cursor verification (CFRU_LIVE_BATTLE_EVIDENCE.md).
        val promotedCfruProfiles = listOf(
            Triple("radical_red", 7, ReviewedCfruConfigs.RADICAL_RED_4_10_SHA256),
            Triple("gs_chronicles", 16, ReviewedCfruConfigs.GS_CHRONICLES_2_7_6_SHA256)
        )
        for ((id, gameId, hash) in promotedCfruProfiles) {
            val profile = bundledProfile(id)
            assertEquals("$id gameId", gameId, profile.gameId)
            assertEquals("$id sha256Hashes", listOf(hash), profile.sha256Hashes)
            assertTrue("$id must be isVerified=true after 2-boot party-loaded capture", profile.isVerified)
            assertTrue("$id must be memoryLayoutVerified=true after 2-boot party-loaded capture", profile.memoryLayoutVerified)
            assertTrue("$id battleStateReadVerified must be true after 2-boot live capture", profile.battleStateReadVerified)
            assertTrue("$id battleUiVerified must be true after 2-boot UI capture", profile.battleUiVerified)
            assertTrue("$id commandCursorVerified must be true", profile.commandCursorVerified)
            assertTrue("$id moveCursorVerified must be true", profile.moveCursorVerified)
            assertFalse("$id moveSelectionVerified must stay false", profile.moveSelectionVerified)
            assertFalse("$id interactiveControlsVerified must stay false", profile.interactiveControlsVerified)
            assertEquals("$id playerPartyOffset", 0x02024284, profile.playerPartyOffset)
            assertEquals("$id enemyPartyOffset", 0x0202402C, profile.enemyPartyOffset)

            val cap = CalcCapabilityPolicy.capabilityFor(profile)
            assertNotNull("$id must resolve to CFRU_TIER_B capability", cap)
            assertEquals("$id ruleset", CalcRuleset.CFRU_TIER_B, cap!!.ruleset)
            assertEquals("$id ceiling", CalcSupport.ESTIMATED, cap.ceiling)
            assertEquals(listOf(CalcLimitation.TIER_B_ESTIMATED_ENGINE), cap.alwaysLimitations)

            val unverifiedCopy = profile.copy(isVerified = false, memoryLayoutVerified = false)
            assertNull("$id must stay calculator-refused when unverified", CalcCapabilityPolicy.capabilityFor(unverifiedCopy))
        }
    }

    @Test
    fun sparseCfru24x24MatrixHydratesZeroAsNeutralAndOneAsImmuneAndRejectsByte10() {
        val rom = buildSyntheticSparseCfruRom()
        val validConfig = syntheticSparseCfruConfig(neutralByte = 0, immuneByte = 1)
        val hydrator = RuntimeRomPackHydrator()
        val result = hydrator.hydrate(rom, validConfig)
        assertTrue("Expected sparse CFRU hydration success, got $result", result is HydrationResult.Success)
        val pack = (result as HydrationResult.Success).pack

        assertEquals(1.0, pack.getEffectiveness(PokemonType.NORMAL, PokemonType.NORMAL), 0.0)
        assertEquals(0.0, pack.getEffectiveness(PokemonType.NORMAL, PokemonType.GHOST), 0.0)
        assertEquals(0.5, pack.getEffectiveness(PokemonType.NORMAL, PokemonType.ROCK), 0.0)
        assertEquals(2.0, pack.getEffectiveness(PokemonType.FIRE, PokemonType.GRASS), 0.0)
        assertEquals(0.0, pack.getEffectiveness(PokemonType.DRAGON, PokemonType.FAIRY), 0.0)
        assertEquals(2.0, pack.getEffectiveness(PokemonType.FAIRY, PokemonType.DRAGON), 0.0)
        assertEquals(1.0, pack.getEffectiveness(PokemonType.GHOST, PokemonType.STEEL), 0.0)
        assertEquals(MoveCategory.SPECIAL, pack.getMove(1)?.category)
        assertEquals(PokemonType.FAIRY, pack.getSpecies(1)?.type1)

        // Byte 10 is invalid inside a zero-initialized sparse CFRU matrix (neutral=0, immune=1).
        val badRom = rom.copyOf()
        badRom[CHART_OFFSET + 0 * 24 + 0] = 10
        assertTrue(
            "Byte 10 must fail closed in sparse CFRU matrix",
            RuntimeRomPackHydrator().hydrate(badRom, validConfig) is HydrationResult.Unavailable
        )

        // Unsupported neutral/immune pair fails closed.
        assertTrue(
            "Unsupported neutral/immune pair must fail closed",
            RuntimeRomPackHydrator().hydrate(
                rom,
                syntheticSparseCfruConfig(neutralByte = 2, immuneByte = 3)
            ) is HydrationResult.Unavailable
        )
    }

    @Test
    fun hydratedCfruPackUsesCfruInternalMoveIdsAndRejectsNonOrdinaryCfruMoves() {
        val verifiedRr = bundledProfile("radical_red")
        assertTrue("radical_red must be verified", verifiedRr.isVerified)
        assertTrue("radical_red must be memoryLayoutVerified", verifiedRr.memoryLayoutVerified)
        val sha = ReviewedCfruConfigs.RADICAL_RED_4_10_SHA256
        val hydratedCfruPack = RuntimeRomDataPack(
            romSha256 = sha,
            id = "radical_red_4_10_runtime",
            generation = 8,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                6 to SpeciesInfo(6, "Charizard", PokemonType.FIRE, PokemonType.FLYING, 78, 84, 78, 109, 85, 100),
                3 to SpeciesInfo(3, "Venusaur", PokemonType.GRASS, PokemonType.POISON, 80, 82, 83, 100, 100, 80),
                149 to SpeciesInfo(149, "Dragonite", PokemonType.DRAGON, PokemonType.FLYING, 91, 134, 95, 100, 100, 80)
            ),
            // CFRU-internal move IDs (distinct from National/Expansion IDs for Gen 4-8 moves!).
            movesById = mapOf(
                53 to MoveInfo(53, "Flamethrower", PokemonType.FIRE, MoveCategory.SPECIAL, 90, 100, 15, categoryVerified = true),
                461 to MoveInfo(461, "Moonblast", PokemonType.FAIRY, MoveCategory.SPECIAL, 95, 100, 15, categoryVerified = true),
                // Non-ordinary CFRU internal IDs that collided with National ordinaryHitMoveIds!
                421 to MoveInfo(421, "Storm Throw", PokemonType.FIGHTING, MoveCategory.PHYSICAL, 60, 100, 10, categoryVerified = true),
                437 to MoveInfo(437, "Dual Chop", PokemonType.DRAGON, MoveCategory.PHYSICAL, 40, 90, 15, categoryVerified = true),
                438 to MoveInfo(438, "Double Hit", PokemonType.NORMAL, MoveCategory.PHYSICAL, 35, 90, 10, categoryVerified = true),
                440 to MoveInfo(440, "Acrobatics", PokemonType.FLYING, MoveCategory.PHYSICAL, 55, 100, 15, categoryVerified = true),
                482 to MoveInfo(482, "Stored Power", PokemonType.PSYCHIC, MoveCategory.SPECIAL, 20, 100, 10, categoryVerified = true),
                585 to MoveInfo(585, "Darkest Lariat", PokemonType.DARK, MoveCategory.PHYSICAL, 85, 100, 10, categoryVerified = true)
            ),
            itemsById = emptyMap(),
            typeChart = null
        )

        GameDataPackRegistry.registerRuntimePack(sha, hydratedCfruPack)
        try {
            val trust = exactTrust(verifiedRr)

            // Valid CFRU internal ordinary moves (53 Flamethrower, 461 Moonblast) succeed!
            for (goodMove in listOf("Flamethrower", "Moonblast")) {
                val res = CalcRequestBoundary.build(
                    verifiedRr,
                    trust,
                    DamageCalculationRequest(
                        attacker = CalcPokemonInput("Charizard", level = 50),
                        defender = CalcPokemonInput("Dragonite", level = 50),
                        move = CalcMoveInput(goodMove)
                    )
                )
                assertTrue("Hydrated CFRU move $goodMove should authorize, got $res", res is CalcRequestOutcome.Ready)
                val verdict = (res as CalcRequestOutcome.Ready).verdict
                assertEquals(CalcRuleset.CFRU_TIER_B, verdict.ruleset)
                assertEquals(CalcSupport.ESTIMATED, verdict.support)
            }

            // Non-ordinary CFRU internal move IDs MUST fail closed with TIER_B_MOVE_NOT_MODELLED!
            for (badMove in listOf("Storm Throw", "Dual Chop", "Double Hit", "Acrobatics", "Stored Power", "Darkest Lariat")) {
                val res = CalcRequestBoundary.build(
                    verifiedRr,
                    trust,
                    DamageCalculationRequest(
                        attacker = CalcPokemonInput("Charizard", level = 50),
                        defender = CalcPokemonInput("Venusaur", level = 50),
                        move = CalcMoveInput(badMove)
                    )
                )
                assertTrue("CFRU non-ordinary internal move $badMove must fail closed", res is CalcRequestOutcome.Refused)
                assertTrue(
                    "Expected TIER_B_MOVE_NOT_MODELLED for $badMove",
                    CalcLimitation.TIER_B_MOVE_NOT_MODELLED in
                        (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            }

            // Without exact SHA-256 trust, Tier-B fails closed.
            val untrusted = CalcRequestBoundary.build(
                verifiedRr,
                null,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", level = 50),
                    defender = CalcPokemonInput("Venusaur", level = 50),
                    move = CalcMoveInput("Flamethrower")
                )
            )
            assertTrue("Untrusted CFRU session must fail closed", untrusted is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_ROM_NOT_EXACT_VERIFIED in
                    (untrusted as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        } finally {
            GameDataPackRegistry.clearRuntimePack(sha)
        }
    }

    @Test
    fun hydratedPokemonOdysseyPackFailsClosedOnCustomMovesAetherAndAlteredMatchups() {
        val odyssey = bundledProfile("pokemon_odyssey")
        val sha = ReviewedCfruConfigs.POKEMON_ODYSSEY_4_1_SHA256
        val trust = exactTrust(odyssey)

        // Hydrated production-shape Odyssey RuntimeRomDataPack (GEN3_TYPE_MAP maps 0x09 -> NORMAL,
        // hasFairyType = false, typeChart = null, internal Odyssey species/move IDs).
        val hydratedOdysseyPack = RuntimeRomDataPack(
            romSha256 = sha,
            id = "pokemon_odyssey_4_1_runtime",
            generation = 3,
            hasFairyType = false,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                3 to SpeciesInfo(3, "Venusaur", PokemonType.GRASS, PokemonType.POISON, 80, 82, 83, 100, 100, 80),
                6 to SpeciesInfo(6, "Charizard", PokemonType.FIRE, PokemonType.FLYING, 78, 84, 78, 109, 85, 100),
                9 to SpeciesInfo(9, "Blastoise", PokemonType.WATER, null, 79, 83, 100, 85, 105, 78),
                36 to SpeciesInfo(36, "Clefable", PokemonType.NORMAL, null, 95, 70, 73, 95, 90, 60),    // Odyssey Type 9 Aether
                65 to SpeciesInfo(65, "Alakazam", PokemonType.PSYCHIC, null, 55, 50, 45, 135, 95, 120),
                144 to SpeciesInfo(144, "Articuno", PokemonType.ICE, PokemonType.FLYING, 90, 85, 100, 95, 125, 85),
                150 to SpeciesInfo(150, "Mewtwo", PokemonType.NORMAL, null, 106, 110, 90, 154, 90, 130), // Odyssey Type 9 Aether
                248 to SpeciesInfo(248, "Tyranitar", PokemonType.ROCK, PokemonType.DARK, 100, 134, 110, 95, 100, 61)
            ),
            movesById = mapOf(
                53 to MoveInfo(53, "Flamethrower", PokemonType.FIRE, MoveCategory.SPECIAL, 90, 100, 15, categoryVerified = true),
                94 to MoveInfo(94, "Psychic", PokemonType.PSYCHIC, MoveCategory.SPECIAL, 90, 100, 10, categoryVerified = true),
                129 to MoveInfo(129, "Swift", PokemonType.NORMAL, MoveCategory.SPECIAL, 60, 100, 20, categoryVerified = true), // Odyssey Type 9 Aether
                188 to MoveInfo(188, "Sludge Bomb", PokemonType.POISON, MoveCategory.SPECIAL, 90, 100, 10, categoryVerified = true),
                242 to MoveInfo(242, "Crunch", PokemonType.DARK, MoveCategory.PHYSICAL, 80, 100, 15, categoryVerified = true),
                // Odyssey custom moves >= 355 (including 404/424 multi-hit moves that are ordinary on RR/GSC!)
                404 to MoveInfo(404, "OdysseyMultiA", PokemonType.BUG, MoveCategory.PHYSICAL, 40, 100, 15, categoryVerified = true),
                424 to MoveInfo(424, "OdysseyMultiB", PokemonType.FIRE, MoveCategory.PHYSICAL, 40, 100, 15, categoryVerified = true),
                444 to MoveInfo(444, "OdysseyMultiC", PokemonType.ROCK, MoveCategory.PHYSICAL, 40, 100, 15, categoryVerified = true),
                461 to MoveInfo(461, "OdysseyCustom461", PokemonType.WATER, MoveCategory.SPECIAL, 90, 100, 15, categoryVerified = true)
            ),
            itemsById = emptyMap(),
            typeChart = null
        )

        GameDataPackRegistry.registerRuntimePack(sha, hydratedOdysseyPack)
        try {
            // 1. Unmodified standard <355 matchup (Fire -> Grass/Poison) authorizes cleanly.
            val unmodified = CalcRequestBoundary.build(
                odyssey,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", level = 50),
                    defender = CalcPokemonInput("Venusaur", level = 50),
                    move = CalcMoveInput("Flamethrower")
                )
            )
            assertTrue("Unmodified hydrated Odyssey matchup should authorize, got $unmodified", unmodified is CalcRequestOutcome.Ready)
            assertEquals(CalcRuleset.CFRU_TIER_B, (unmodified as CalcRequestOutcome.Ready).verdict.ruleset)

            // 2. ALL Odyssey custom moves >= 355 fail closed with TIER_B_MOVE_NOT_MODELLED!
            for (customMove in listOf("OdysseyMultiA", "OdysseyMultiB", "OdysseyMultiC", "OdysseyCustom461")) {
                val res = CalcRequestBoundary.build(
                    odyssey,
                    trust,
                    DamageCalculationRequest(
                        attacker = CalcPokemonInput("Charizard", level = 50),
                        defender = CalcPokemonInput("Venusaur", level = 50),
                        move = CalcMoveInput(customMove)
                    )
                )
                assertTrue("Odyssey custom move $customMove (>=355) must fail closed", res is CalcRequestOutcome.Refused)
                assertTrue(
                    CalcLimitation.TIER_B_MOVE_NOT_MODELLED in
                        (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            }

            // 3. Odyssey Type 9 (Aether) internal species (36 Clefable, 150 Mewtwo) fail closed on hydrated pack!
            for (aetherSpecies in listOf("Clefable", "Mewtwo")) {
                val res = CalcRequestBoundary.build(
                    odyssey,
                    trust,
                    DamageCalculationRequest(
                        attacker = CalcPokemonInput("Charizard", level = 50),
                        defender = CalcPokemonInput(aetherSpecies, level = 50),
                        move = CalcMoveInput("Flamethrower")
                    )
                )
                assertTrue("Hydrated Odyssey Aether species $aetherSpecies must fail closed", res is CalcRequestOutcome.Refused)
                assertTrue(
                    CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED in
                        (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            }

            // 4. Odyssey Type 9 (Aether) internal move (129 Swift) fails closed on hydrated pack!
            val aetherMoveRes = CalcRequestBoundary.build(
                odyssey,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", level = 50),
                    defender = CalcPokemonInput("Blastoise", level = 50),
                    move = CalcMoveInput("Swift")
                )
            )
            assertTrue("Hydrated Odyssey Aether move Swift must fail closed", aetherMoveRes is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED in
                    (aetherMoveRes as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            // 5. Odyssey altered non-Aether matchups (Poison->Water, Psychic->Ice, Dark->Ice) fail closed on hydrated pack!
            val alteredRequests = listOf(
                Triple("Venusaur", "Blastoise", "Sludge Bomb"), // Poison -> Water (2.0x in Odyssey vs 1.0x CFRU)
                Triple("Alakazam", "Articuno", "Psychic"),      // Psychic -> Ice (0.5x in Odyssey vs 1.0x CFRU)
                Triple("Tyranitar", "Articuno", "Crunch")       // Dark -> Ice (0.5x in Odyssey vs 1.0x CFRU)
            )
            for ((atk, def, move) in alteredRequests) {
                val res = CalcRequestBoundary.build(
                    odyssey,
                    trust,
                    DamageCalculationRequest(
                        attacker = CalcPokemonInput(atk, level = 50),
                        defender = CalcPokemonInput(def, level = 50),
                        move = CalcMoveInput(move)
                    )
                )
                assertTrue("Hydrated Odyssey altered matchup $move ($atk -> $def) must fail closed", res is CalcRequestOutcome.Refused)
                assertTrue(
                    CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED in
                        (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            }
        } finally {
            GameDataPackRegistry.clearRuntimePack(sha)
        }
    }

    @Test
    fun hydratedRadicalRedPackAppliesVerifiedCfruModifiersAndRefusesHackDivergences() {
        val rr = bundledProfile("radical_red")
        val sha = ReviewedCfruConfigs.RADICAL_RED_4_10_SHA256
        val trust = exactTrust(rr)
        val pack = RuntimeRomDataPack(
            romSha256 = sha,
            id = "radical_red_4_10_modifiers_test",
            generation = 8,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                6 to SpeciesInfo(6, "Charizard", PokemonType.FIRE, PokemonType.FLYING, 78, 84, 78, 109, 85, 100),
                57 to SpeciesInfo(57, "Primeape", PokemonType.FIGHTING, null, 65, 105, 60, 60, 70, 95),
                113 to SpeciesInfo(113, "Chansey", PokemonType.NORMAL, null, 250, 5, 5, 35, 105, 50),
                149 to SpeciesInfo(149, "Dragonite", PokemonType.DRAGON, PokemonType.FLYING, 91, 134, 95, 100, 100, 80),
                248 to SpeciesInfo(248, "Tyranitar", PokemonType.ROCK, PokemonType.DARK, 100, 134, 110, 95, 100, 61),
                1041 to SpeciesInfo(1041, "Corsola", PokemonType.GHOST, null, 60, 55, 100, 65, 100, 30) // Galarian Corsola
            ),
            movesById = mapOf(
                53 to MoveInfo(53, "Flamethrower", PokemonType.FIRE, MoveCategory.SPECIAL, 90, 100, 15, categoryVerified = true),
                85 to MoveInfo(85, "Thunderbolt", PokemonType.ELECTRIC, MoveCategory.SPECIAL, 90, 100, 15, categoryVerified = true),
                359 to MoveInfo(359, "Aura Sphere", PokemonType.FIGHTING, MoveCategory.SPECIAL, 80, 100, 20, categoryVerified = true),
                362 to MoveInfo(362, "Bug Buzz", PokemonType.BUG, MoveCategory.SPECIAL, 90, 100, 10, categoryVerified = true),
                363 to MoveInfo(363, "Bullet Punch", PokemonType.STEEL, MoveCategory.PHYSICAL, 40, 100, 30, categoryVerified = true),
                434 to MoveInfo(434, "Flare Blitz", PokemonType.FIRE, MoveCategory.PHYSICAL, 120, 100, 15, categoryVerified = true),
                455 to MoveInfo(455, "Razor Shell", PokemonType.WATER, MoveCategory.PHYSICAL, 75, 95, 10, categoryVerified = true),
                461 to MoveInfo(461, "Fairy Wind", PokemonType.FAIRY, MoveCategory.SPECIAL, 40, 100, 30, categoryVerified = true),
                753 to MoveInfo(753, "InfernoMarch", PokemonType.FIRE, MoveCategory.PHYSICAL, 80, 100, 15, categoryVerified = true)
            ),
            itemsById = emptyMap(),
            typeChart = null
        )

        GameDataPackRegistry.registerRuntimePack(sha, pack)
        try {
            // 1. Remapped RR ability IDs (Transistor 208 -> wire 72, Solid Rock 100 -> wire 261),
            // RR item IDs (Choice Specs 696, Assault Vest 711), and Sand weather (8).
            val remappedReady = CalcRequestBoundary.build(
                rr,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", ability = "Transistor", abilityId = 208, item = "Choice Specs", itemId = 696),
                    defender = CalcPokemonInput("Tyranitar", ability = "Solid Rock", abilityId = 100, item = "Assault Vest", itemId = 711),
                    move = CalcMoveInput("Thunderbolt"),
                    field = CalcFieldInput(weather = "Sand")
                )
            ) as CalcRequestOutcome.Ready
            val remappedJson = JSONObject(buildCalcRequestJson(remappedReady.request)).getJSONObject("unbound")
            assertEquals(8, remappedJson.getInt("weather"))
            assertEquals(72, remappedJson.getInt("attacker_ability"))
            assertEquals(261, remappedJson.getInt("defender_ability"))
            assertEquals(29, remappedJson.getInt("attacker_hold_effect"))
            assertEquals(1, remappedJson.getInt("attacker_item_param"))
            assertEquals(70, remappedJson.getInt("defender_hold_effect"))

            // 2. RR move-flag overrides: Razor Shell (455) clears Sheer Force bit; InfernoMarch (753)
            // clears Contact bit and sets Sheer Force bit; Bug Buzz (362) sets Sound + Sheer Force.
            val razorReady = CalcRequestBoundary.build(
                rr,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", ability = "Sheer Force"),
                    defender = CalcPokemonInput("Tyranitar"),
                    move = CalcMoveInput("Razor Shell")
                )
            ) as CalcRequestOutcome.Ready
            val razorFlags = JSONObject(buildCalcRequestJson(razorReady.request)).getJSONObject("unbound").getInt("move_flags")
            assertEquals("RR Razor Shell must clear Sheer Force bit (1<<0)", 0, razorFlags and 1)
            assertEquals("RR Razor Shell keeps Contact bit (1<<1)", 1 shl 1, razorFlags and (1 shl 1))

            val infernoReady = CalcRequestBoundary.build(
                rr,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", ability = "Sheer Force"),
                    defender = CalcPokemonInput("Tyranitar", ability = "Fluffy"),
                    move = CalcMoveInput("InfernoMarch")
                )
            ) as CalcRequestOutcome.Ready
            val infernoFlags = JSONObject(buildCalcRequestJson(infernoReady.request)).getJSONObject("unbound").getInt("move_flags")
            assertEquals("RR InfernoMarch sets Sheer Force bit (1<<0)", 1, infernoFlags and 1)
            assertEquals("RR InfernoMarch clears Contact bit (1<<1)", 0, infernoFlags and (1 shl 1))

            // 3. RR Eviolite uses Gen 9 evolution rules (Primeape NFE = 1) and rejects regional-type Corsola.
            val primeapeEviolite = CalcRequestBoundary.build(
                rr,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", ability = "Reckless", itemId = 678), // Life Orb
                    defender = CalcPokemonInput("Primeape", itemId = 700), // Eviolite
                    move = CalcMoveInput("Flare Blitz")
                )
            ) as CalcRequestOutcome.Ready
            val primeapeJson = JSONObject(buildCalcRequestJson(primeapeEviolite.request)).getJSONObject("unbound")
            assertEquals(74, primeapeJson.getInt("attacker_hold_effect"))
            assertEquals(71, primeapeJson.getInt("defender_hold_effect"))
            assertEquals(1, primeapeJson.getInt("defender_can_evolve"))
            assertEquals(1 shl 4, primeapeJson.getInt("move_flags") and (1 shl 4)) // Recoil

            val galarianCorsolaRefused = CalcRequestBoundary.build(
                rr,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard"),
                    defender = CalcPokemonInput("Corsola", item = "Eviolite"),
                    move = CalcMoveInput("Flamethrower")
                )
            )
            assertTrue("Galarian Corsola (type mismatch) must fail closed for Eviolite", galarianCorsolaRefused is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                    (galarianCorsolaRefused as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            // 4. RR-divergent abilities, items & Sheer Force + Fairy Wind (461, effect=0 / stray secChance=30)
            // MUST fail closed: Iron Fist (30% in RR), Steelworker/Prism Armor/Shadow Shield (replaced),
            // all 5 incenses (Sea param=10; Odd/Rock/Rose/Wave vanilla holdEffect 57/47/48/52 != 129),
            // and raw Unbound ability IDs that collide with other RR abilities (72=Purifying Salt, 261=White Smoke).
            val rrRefusedRequests = listOf(
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", ability = "Iron Fist"), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Bullet Punch")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", abilityId = 93), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Bullet Punch")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", ability = "Steelworker"), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Bullet Punch")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", abilityId = 72), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Thunderbolt")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", ability = "Sheer Force"), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Fairy Wind")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard"), defender = CalcPokemonInput("Dragonite", ability = "Prism Armor"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard"), defender = CalcPokemonInput("Dragonite", ability = "Shadow Shield", curHP = 166), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard"), defender = CalcPokemonInput("Dragonite", abilityId = 261), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", item = "Sea Incense"), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Razor Shell")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", itemId = 220), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Razor Shell")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", item = "Odd Incense"), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", itemId = 650), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", item = "Rock Incense"), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", itemId = 652), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", item = "Rose Incense"), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", itemId = 653), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", item = "Wave Incense"), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Razor Shell")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", itemId = 654), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Razor Shell"))
            )
            for (badReq in rrRefusedRequests) {
                val res = CalcRequestBoundary.build(rr, trust, badReq)
                assertTrue("Expected RR refusal for $badReq, got $res", res is CalcRequestOutcome.Refused)
                assertTrue(
                    CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                        (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            }
            // Non-Sheer-Force Fairy Wind (461) still authorizes cleanly on RR.
            val fairyWindPlain = CalcRequestBoundary.build(
                rr,
                trust,
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard"), defender = CalcPokemonInput("Tyranitar"), move = CalcMoveInput("Fairy Wind"))
            )
            assertTrue("Plain Fairy Wind (461) without Sheer Force should authorize on RR", fairyWindPlain is CalcRequestOutcome.Ready)
        } finally {
            GameDataPackRegistry.clearRuntimePack(sha)
        }
    }

    @Test
    fun hydratedGsChroniclesPackSupportsAll49AbilitiesVerifiedItemsAndRefusesDivergentItems() {
        val gsc = bundledProfile("gs_chronicles")
        val sha = ReviewedCfruConfigs.GS_CHRONICLES_2_7_6_SHA256
        val trust = exactTrust(gsc)
        val pack = RuntimeRomDataPack(
            romSha256 = sha,
            id = "gs_chronicles_2_7_6_modifiers_test",
            generation = 8,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                6 to SpeciesInfo(6, "Charizard", PokemonType.FIRE, PokemonType.FLYING, 78, 84, 78, 109, 85, 100),
                57 to SpeciesInfo(57, "Primeape", PokemonType.FIGHTING, null, 65, 105, 60, 60, 70, 95),
                113 to SpeciesInfo(113, "Chansey", PokemonType.NORMAL, null, 250, 5, 5, 35, 105, 50),
                248 to SpeciesInfo(248, "Tyranitar", PokemonType.ROCK, PokemonType.DARK, 100, 134, 110, 95, 100, 61)
            ),
            movesById = mapOf(
                53 to MoveInfo(53, "Flamethrower", PokemonType.FIRE, MoveCategory.SPECIAL, 90, 100, 15, categoryVerified = true),
                363 to MoveInfo(363, "Bullet Punch", PokemonType.STEEL, MoveCategory.PHYSICAL, 40, 100, 30, categoryVerified = true),
                455 to MoveInfo(455, "Razor Shell", PokemonType.WATER, MoveCategory.PHYSICAL, 75, 95, 10, categoryVerified = true),
                461 to MoveInfo(461, "Fairy Wind", PokemonType.FAIRY, MoveCategory.SPECIAL, 40, 100, 30, categoryVerified = true)
            ),
            itemsById = emptyMap(),
            typeChart = null
        )

        GameDataPackRegistry.registerRuntimePack(sha, pack)
        try {
            // 1. Iron Fist + Muscle Band (577) + Shadow Shield (169) + Sand weather all authorize on GSC.
            val gscReady = CalcRequestBoundary.build(
                gsc,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", ability = "Iron Fist", abilityId = 93, item = "Muscle Band", itemId = 577),
                    defender = CalcPokemonInput("Tyranitar", ability = "Shadow Shield", abilityId = 169, curHP = 175),
                    move = CalcMoveInput("Bullet Punch"),
                    field = CalcFieldInput(weather = "Sand")
                )
            ) as CalcRequestOutcome.Ready
            val gscJson = JSONObject(buildCalcRequestJson(gscReady.request)).getJSONObject("unbound")
            assertEquals(8, gscJson.getInt("weather"))
            assertEquals(93, gscJson.getInt("attacker_ability"))
            assertEquals(169, gscJson.getInt("defender_ability"))
            assertEquals(1, gscJson.getInt("defender_full_hp"))
            assertEquals(112, gscJson.getInt("attacker_hold_effect"))
            assertEquals(1 shl 2, gscJson.getInt("move_flags") and (1 shl 2)) // Punch

            // 2. GSC keeps Sheer Force bit set on Razor Shell (455) and Gen 8 Eviolite rules (Primeape = 0, Chansey = 1).
            val gscSheer = CalcRequestBoundary.build(
                gsc,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", ability = "Sheer Force", itemId = 504), // Flame Plate
                    defender = CalcPokemonInput("Primeape", itemId = 232), // Eviolite
                    move = CalcMoveInput("Razor Shell")
                )
            ) as CalcRequestOutcome.Ready
            val sheerJson = JSONObject(buildCalcRequestJson(gscSheer.request)).getJSONObject("unbound")
            assertEquals(1, sheerJson.getInt("move_flags") and 1) // Sheer Force intact on GSC
            assertEquals(72, sheerJson.getInt("attacker_hold_effect")) // Flame Plate
            assertEquals(10, sheerJson.getInt("attacker_item_param")) // Fire
            assertEquals(0, sheerJson.getInt("defender_can_evolve")) // Gen 8 Primeape is FE

            val gscChansey = CalcRequestBoundary.build(
                gsc,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard"),
                    defender = CalcPokemonInput("Chansey", item = "Eviolite"),
                    move = CalcMoveInput("Flamethrower")
                )
            ) as CalcRequestOutcome.Ready
            assertEquals(1, JSONObject(buildCalcRequestJson(gscChansey.request)).getJSONObject("unbound").getInt("defender_can_evolve"))

            // 3. GSC-absent, divergent-param, and vanilla holdEffect (42..60) type-boost items fail closed
            // with TIER_B_MODIFIER_NOT_MODELLED, as does Sheer Force + Fairy Wind (461, effect=0 / stray secChance=30).
            for (badItem in listOf(
                "Wise Glasses", "Expert Belt", "Rock Incense", "Wave Incense", "Rose Incense",
                "Odd Incense", "Silver Powder", "Sea Incense", "Draco Plate", "Dread Plate", "Pixie Plate",
                "Charcoal", "Mystic Water", "Miracle Seed", "Magnet", "Silk Scarf", "Metal Coat",
                "Black Belt", "Black Glasses", "Dragon Fang", "Hard Stone", "Never-Melt Ice",
                "Poison Barb", "Sharp Beak", "Soft Sand", "Spell Tag", "Twisted Spoon"
            )) {
                val res = CalcRequestBoundary.build(
                    gsc,
                    trust,
                    DamageCalculationRequest(
                        attacker = CalcPokemonInput("Charizard", item = badItem),
                        defender = CalcPokemonInput("Tyranitar"),
                        move = CalcMoveInput("Flamethrower")
                    )
                )
                assertTrue("GSC must fail closed on absent/vanilla/divergent item $badItem", res is CalcRequestOutcome.Refused)
                assertTrue(
                    CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                        (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            }
            for (badId in listOf(199, 203, 204, 205, 206, 207, 208, 209, 210, 211, 212, 213, 214, 215, 216, 217)) {
                val res = CalcRequestBoundary.build(
                    gsc,
                    trust,
                    DamageCalculationRequest(
                        attacker = CalcPokemonInput("Charizard", itemId = badId),
                        defender = CalcPokemonInput("Tyranitar"),
                        move = CalcMoveInput("Flamethrower")
                    )
                )
                assertTrue("GSC must fail closed on vanilla holdEffect itemId $badId", res is CalcRequestOutcome.Refused)
                assertTrue(
                    CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                        (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            }
            val gscSheerFairyWind = CalcRequestBoundary.build(
                gsc,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", ability = "Sheer Force"),
                    defender = CalcPokemonInput("Tyranitar"),
                    move = CalcMoveInput("Fairy Wind")
                )
            )
            assertTrue("GSC Sheer Force + Fairy Wind (461) must fail closed", gscSheerFairyWind is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                    (gscSheerFairyWind as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
            val gscPlainFairyWind = CalcRequestBoundary.build(
                gsc,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard"),
                    defender = CalcPokemonInput("Tyranitar"),
                    move = CalcMoveInput("Fairy Wind")
                )
            )
            assertTrue("GSC plain Fairy Wind (461) without Sheer Force should authorize", gscPlainFairyWind is CalcRequestOutcome.Ready)

            // 4. Live-read Shadow Shield lacking curHP fails closed.
            val liveNoHp = CalcRequestBoundary.build(
                profile = gsc,
                trust = trust,
                request = DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard"),
                    defender = CalcPokemonInput(
                        species = "Tyranitar",
                        level = 50,
                        ability = "Shadow Shield",
                        boosts = StatBlock(),
                        origin = CalcInputOrigin.LIVE_READ,
                        unbound = CalcUnboundParticipant(
                            speciesId = 248,
                            stats = CalcRawStats(154, 130, 81, 115, 120),
                            maxHp = 175,
                            types = listOf(PokemonType.ROCK, PokemonType.DARK)
                        )
                    ),
                    move = CalcMoveInput("Flamethrower")
                ),
                activeBattle = false,
                battlePresence = BattlePresence.NOT_OBSERVED
            )
            assertTrue("Live Shadow Shield without curHP must fail closed", liveNoHp is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in
                    (liveNoHp as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        } finally {
            GameDataPackRegistry.clearRuntimePack(sha)
        }
    }

    @Test
    fun hydratedOdysseyPackSupportsVerifiedSubsetAndFailsClosedOnSandGen3ItemsAndStubAbilities() {
        val odyssey = bundledProfile("pokemon_odyssey")
        val sha = ReviewedCfruConfigs.POKEMON_ODYSSEY_4_1_SHA256
        val trust = exactTrust(odyssey)
        val pack = RuntimeRomDataPack(
            romSha256 = sha,
            id = "pokemon_odyssey_4_1_modifiers_test",
            generation = 3,
            hasFairyType = false,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                3 to SpeciesInfo(3, "Venusaur", PokemonType.GRASS, PokemonType.POISON, 80, 82, 83, 100, 100, 80),
                6 to SpeciesInfo(6, "Charizard", PokemonType.FIRE, PokemonType.FLYING, 78, 84, 78, 109, 85, 100),
                113 to SpeciesInfo(113, "Chansey", PokemonType.NORMAL, null, 250, 5, 5, 35, 105, 50)
            ),
            movesById = mapOf(
                53 to MoveInfo(53, "Flamethrower", PokemonType.FIRE, MoveCategory.SPECIAL, 90, 100, 15, categoryVerified = true),
                85 to MoveInfo(85, "Thunderbolt", PokemonType.ELECTRIC, MoveCategory.SPECIAL, 90, 100, 15, categoryVerified = true)
            ),
            itemsById = emptyMap(),
            typeChart = null
        )

        GameDataPackRegistry.registerRuntimePack(sha, pack)
        try {
            // 1. Odyssey verified abilities (Adaptability ID 92 -> wire 88, Solid Rock ID 117 -> wire 261)
            // and verified items (Life Orb 229 -> 74, Assault Vest 232 -> 70) authorize cleanly.
            val ok = CalcRequestBoundary.build(
                odyssey,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", ability = "Adaptability", abilityId = 92, item = "Life Orb", itemId = 229),
                    defender = CalcPokemonInput("Venusaur", ability = "Solid Rock", abilityId = 117, item = "Assault Vest", itemId = 232),
                    move = CalcMoveInput("Flamethrower")
                )
            ) as CalcRequestOutcome.Ready
            val okJson = JSONObject(buildCalcRequestJson(ok.request)).getJSONObject("unbound")
            assertEquals(88, okJson.getInt("attacker_ability"))
            assertEquals(261, okJson.getInt("defender_ability"))
            assertEquals(74, okJson.getInt("attacker_hold_effect"))
            assertEquals(70, okJson.getInt("defender_hold_effect"))

            // 2. Expert Belt (235 -> 92) & Choice Band (186 -> 29/0) & Multiscale (137 -> 81) authorize cleanly.
            val ok2 = CalcRequestBoundary.build(
                odyssey,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", ability = "Pure Power", abilityId = 74, item = "Expert Belt", itemId = 235),
                    defender = CalcPokemonInput("Venusaur", ability = "Multiscale", abilityId = 137, curHP = 155),
                    move = CalcMoveInput("Flamethrower")
                )
            ) as CalcRequestOutcome.Ready
            val ok2Json = JSONObject(buildCalcRequestJson(ok2.request)).getJSONObject("unbound")
            assertEquals(259, ok2Json.getInt("attacker_ability"))
            assertEquals(81, ok2Json.getInt("defender_ability"))
            assertEquals(92, ok2Json.getInt("attacker_hold_effect"))
            assertEquals(1, ok2Json.getInt("defender_full_hp"))

            // 3. Sand weather MUST fail closed on Odyssey (Gen 3 engine lacks Rock SpDef boost).
            val sandRefused = CalcRequestBoundary.build(
                odyssey,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard"),
                    defender = CalcPokemonInput("Venusaur"),
                    move = CalcMoveInput("Flamethrower"),
                    field = CalcFieldInput(weather = "Sand")
                )
            )
            assertTrue("Odyssey must refuse Sand weather", sandRefused is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED in
                    (sandRefused as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            // 4. Odyssey stubbed/absent abilities (Sheer Force, Iron Fist, Tough Claws, Lightning Rod, Water Bubble)
            // and Gen 3 10%/5% items + Eviolite + missing items MUST fail closed.
            val odysseyRefused = listOf(
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", ability = "Sheer Force"), defender = CalcPokemonInput("Venusaur"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", ability = "Tough Claws"), defender = CalcPokemonInput("Venusaur"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", ability = "Water Bubble"), defender = CalcPokemonInput("Venusaur"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard"), defender = CalcPokemonInput("Venusaur", ability = "Lightning Rod"), move = CalcMoveInput("Thunderbolt")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", item = "Charcoal"), defender = CalcPokemonInput("Venusaur"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", item = "Sea Incense"), defender = CalcPokemonInput("Venusaur"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", item = "Flame Plate"), defender = CalcPokemonInput("Venusaur"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard", item = "Muscle Band"), defender = CalcPokemonInput("Venusaur"), move = CalcMoveInput("Flamethrower")),
                DamageCalculationRequest(attacker = CalcPokemonInput("Charizard"), defender = CalcPokemonInput("Chansey", item = "Eviolite"), move = CalcMoveInput("Flamethrower"))
            )
            for (badReq in odysseyRefused) {
                val res = CalcRequestBoundary.build(odyssey, trust, badReq)
                assertTrue("Expected Odyssey refusal for $badReq, got $res", res is CalcRequestOutcome.Refused)
                assertTrue(
                    CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED in
                        (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
                )
            }
        } finally {
            GameDataPackRegistry.clearRuntimePack(sha)
        }
    }

    private fun buildSyntheticSparseCfruRom(): ByteArray {
        val rom = ByteArray(0x4000)
        for (id in 1 until COUNT) {
            val spOff = SPECIES_OFFSET + id * 28
            for (s in 0..5) rom[spOff + s] = 65
            rom[spOff + 6] = if (id == 1) 0x17 else 0x0A
            rom[spOff + 7] = rom[spOff + 6]
            putText(rom, SPECIES_NAMES_OFFSET + id * 11, if (id == 1) "Sylveon" else "Mon")

            val mvOff = MOVES_OFFSET + id * 12
            rom[mvOff + 1] = 80
            rom[mvOff + 2] = if (id == 1) 0x17 else 0x0A
            rom[mvOff + 3] = 100
            rom[mvOff + 4] = 15
            rom[mvOff + 10] = 1 // SPECIAL
            putText(rom, MOVE_NAMES_OFFSET + id * 13, if (id == 1) "Moonblast" else "Flame")
        }
        // Zero-initialized 24x24 sparse CFRU matrix: 0=neutral, 1=immune, 5=0.5x, 20=2.0x.
        rom[CHART_OFFSET + 0 * 24 + 5] = 5   // Normal -> Rock = 0.5x
        rom[CHART_OFFSET + 0 * 24 + 7] = 1   // Normal -> Ghost = 0.0x
        rom[CHART_OFFSET + 10 * 24 + 12] = 20 // Fire -> Grass = 2.0x
        rom[CHART_OFFSET + 16 * 24 + 23] = 1  // Dragon -> Fairy = 0.0x
        rom[CHART_OFFSET + 23 * 24 + 16] = 20 // Fairy -> Dragon = 2.0x
        return rom
    }

    private fun syntheticSparseCfruConfig(neutralByte: Int, immuneByte: Int): RuntimeRomTableConfig =
        RuntimeRomTableConfig(
            tables = RuntimeRomTableSpec(
                id = "sparse_cfru_fixture",
                species = SpeciesTableSpec(
                    baseStatsAddress = RuntimeRomTableReader.ROM_BASE + SPECIES_OFFSET,
                    baseStatsStride = 28,
                    count = COUNT,
                    namesAddress = RuntimeRomTableReader.ROM_BASE + SPECIES_NAMES_OFFSET,
                    namesStride = 11
                ),
                moves = MoveTableSpec(
                    movesAddress = RuntimeRomTableReader.ROM_BASE + MOVES_OFFSET,
                    movesStride = 12,
                    count = COUNT,
                    ppOffset = 4,
                    categoryRule = MoveCategoryRule.BYTE_FIELD,
                    splitOffset = 10,
                    namesAddress = RuntimeRomTableReader.ROM_BASE + MOVE_NAMES_OFFSET,
                    namesStride = 13
                ),
                typeMapping = RuntimeRomTableReader.CFRU_TYPE_MAP,
                layoutVersion = TableLayoutVersion.GEN3_VANILLA_BYTE
            ),
            generation = 8,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            steelResistsGhostDark = false,
            typeChart = RuntimeTypeChartSpec(
                address = RuntimeRomTableReader.ROM_BASE + CHART_OFFSET,
                count = 24,
                encoding = RuntimeTypeChartEncoding.CFRU_BYTE_MATRIX,
                neutralByte = neutralByte,
                immuneByte = immuneByte
            )
        )

    private fun putText(rom: ByteArray, offset: Int, text: String) {
        for ((i, ch) in text.withIndex()) {
            rom[offset + i] = when (ch) {
                in 'A'..'Z' -> 0xBB + (ch - 'A')
                in 'a'..'z' -> 0xD5 + (ch - 'a')
                ' ' -> 0
                else -> error("Unsupported glyph $ch")
            }.toByte()
        }
        rom[offset + text.length] = 0xFF.toByte()
    }

    companion object {
        private const val COUNT = 16
        private const val SPECIES_OFFSET = 0x200
        private const val MOVES_OFFSET = 0x600
        private const val SPECIES_NAMES_OFFSET = 0xC00
        private const val MOVE_NAMES_OFFSET = 0xE00
        private const val CHART_OFFSET = 0x1200
    }
}
