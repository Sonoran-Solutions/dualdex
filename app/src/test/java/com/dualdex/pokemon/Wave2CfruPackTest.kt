package com.dualdex.pokemon

import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcMoveInput
import com.dualdex.calculator.CalcPokemonInput
import com.dualdex.calculator.CalcRequestBoundary
import com.dualdex.calculator.CalcRequestOutcome
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.CalcSupport
import com.dualdex.calculator.DamageCalculationRequest
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import java.io.File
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
        assertFalse("pokemon_odyssey battleStateReadVerified must stay false", odyssey.battleStateReadVerified)
        assertFalse(odyssey.battleUiVerified)
        assertFalse(odyssey.interactiveControlsVerified)
        assertEquals(0x02024284, odyssey.playerPartyOffset)
        assertEquals(0x0202402C, odyssey.enemyPartyOffset)

        val odCap = CalcCapabilityPolicy.capabilityFor(odyssey)
        assertNotNull(odCap)
        assertEquals(CalcRuleset.CFRU_TIER_B, odCap!!.ruleset)
        assertEquals(CalcSupport.ESTIMATED, odCap.ceiling)
        assertEquals(listOf(CalcLimitation.TIER_B_ESTIMATED_ENGINE), odCap.alwaysLimitations)

        // Radical Red 4.10 and GS Chronicles 2.7.6 are verified via 2-boot party-loaded headless mGBA captures
        // (tools/rom-evidence/evidence/{radical-red-4_10,gs-chronicles-2_7_6}.json); battle reads stay fail-closed.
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
            assertFalse("$id battleStateReadVerified must stay false", profile.battleStateReadVerified)
            assertFalse("$id battleUiVerified must stay false", profile.battleUiVerified)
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
