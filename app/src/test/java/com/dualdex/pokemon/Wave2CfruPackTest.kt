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
 * - Pokemon Radical Red v4.10 (`gameId=7`)
 * - Pokemon GS Chronicles v2.7.6 (`gameId=16`)
 * - Pokemon Odyssey v4.1 (`gameId=17`)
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
    fun bundledProfilesMatchVerifiedWave2CfruContract() {
        val expected = listOf(
            Triple("radical_red", 7, ReviewedCfruConfigs.RADICAL_RED_4_10_SHA256),
            Triple("gs_chronicles", 16, ReviewedCfruConfigs.GS_CHRONICLES_2_7_6_SHA256),
            Triple("pokemon_odyssey", 17, ReviewedCfruConfigs.POKEMON_ODYSSEY_4_1_SHA256)
        )
        for ((id, gameId, hash) in expected) {
            val profile = bundledProfile(id)
            assertEquals("$id gameId", gameId, profile.gameId)
            assertEquals("$id sha256Hashes", listOf(hash), profile.sha256Hashes)
            assertTrue("$id isVerified", profile.isVerified)
            assertTrue("$id memoryLayoutVerified", profile.memoryLayoutVerified)
            assertFalse("$id battleStateReadVerified must stay false", profile.battleStateReadVerified)
            assertFalse("$id battleUiVerified must stay false", profile.battleUiVerified)
            assertFalse("$id interactiveControlsVerified must stay false", profile.interactiveControlsVerified)
            assertEquals("$id playerPartyOffset", 0x02024284, profile.playerPartyOffset)
            assertEquals("$id enemyPartyOffset", 0x0202402C, profile.enemyPartyOffset)

            val cap = CalcCapabilityPolicy.capabilityFor(profile)
            assertNotNull("$id capability", cap)
            assertEquals(CalcRuleset.CFRU_TIER_B, cap!!.ruleset)
            assertEquals(CalcSupport.ESTIMATED, cap.ceiling)
            assertEquals(listOf(CalcLimitation.TIER_B_ESTIMATED_ENGINE), cap.alwaysLimitations)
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
    fun radicalRedAndGsChroniclesAuthorizeOrdinaryCfruHitsAndRequireExactHash() {
        for (id in listOf("radical_red", "gs_chronicles")) {
            val profile = bundledProfile(id)
            val request = DamageCalculationRequest(
                attacker = CalcPokemonInput("Charizard", level = 50),
                defender = CalcPokemonInput("Venusaur", level = 50),
                move = CalcMoveInput("Flamethrower")
            )
            val ready = CalcRequestBoundary.build(profile, exactTrust(profile), request)
            assertTrue("$id should authorize ordinary Singles hit, got $ready", ready is CalcRequestOutcome.Ready)
            val verdict = (ready as CalcRequestOutcome.Ready).verdict
            assertEquals(CalcRuleset.CFRU_TIER_B, verdict.ruleset)
            assertEquals(CalcSupport.ESTIMATED, verdict.support)

            // Without exact SHA-256 trust, Tier-B fails closed.
            val untrusted = CalcRequestBoundary.build(profile, null, request)
            assertTrue("$id must refuse untrusted session", untrusted is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_ROM_NOT_EXACT_VERIFIED in
                    (untrusted as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        }
    }

    @Test
    fun pokemonOdysseyFailsClosedOnAetherSpeciesMovesAlteredMatchupsAndFairyWhileAllowingUnmodifiedHits() {
        val odyssey = bundledProfile("pokemon_odyssey")
        val trust = exactTrust(odyssey)

        // 1. Unmodified standard matchup (Fire -> Grass/Poison) authorizes cleanly as CFRU_TIER_B ESTIMATED.
        val unmodified = CalcRequestBoundary.build(
            odyssey,
            trust,
            DamageCalculationRequest(
                attacker = CalcPokemonInput("Charizard", level = 50),
                defender = CalcPokemonInput("Venusaur", level = 50),
                move = CalcMoveInput("Flamethrower")
            )
        )
        assertTrue("Unmodified Odyssey matchup should authorize, got $unmodified", unmodified is CalcRequestOutcome.Ready)
        assertEquals(CalcRuleset.CFRU_TIER_B, (unmodified as CalcRequestOutcome.Ready).verdict.ruleset)

        // 2. Odyssey Type 9 (Aether) species (Clefable #36, Mewtwo #150) fail closed.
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
            assertTrue("Odyssey Aether species $aetherSpecies must fail closed", res is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED in
                    (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        }

        // 3. Odyssey Type 9 (Aether) ordinary-hit moves (Swift #129, Bullet Punch #418) fail closed.
        for (aetherMove in listOf("Swift", "Bullet Punch")) {
            val res = CalcRequestBoundary.build(
                odyssey,
                trust,
                DamageCalculationRequest(
                    attacker = CalcPokemonInput("Charizard", level = 50),
                    defender = CalcPokemonInput("Blastoise", level = 50),
                    move = CalcMoveInput(aetherMove)
                )
            )
            assertTrue("Odyssey Aether move $aetherMove must fail closed", res is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED in
                    (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        }

        // 4. Odyssey altered non-Aether matchups (Poison->Water, Psychic->Ice, Dark->Ice) fail closed.
        // Uses non-Aether defenders (Blastoise #9, Articuno #144) so the altered-matchup guard itself is exercised.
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
            assertTrue("Odyssey altered matchup $move ($atk -> $def) must fail closed", res is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED in
                    (res as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )
        }

        // 5. Fairy move fails closed because Odyssey has no Fairy type.
        val fairyRes = CalcRequestBoundary.build(
            odyssey,
            trust,
            DamageCalculationRequest(
                attacker = CalcPokemonInput("Alakazam", level = 50),
                defender = CalcPokemonInput("Dragonite", level = 50),
                move = CalcMoveInput("Dazzling Gleam")
            )
        )
        assertTrue("Odyssey must refuse Fairy moves", fairyRes is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED in
                (fairyRes as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )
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
