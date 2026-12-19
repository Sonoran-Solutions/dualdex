package com.dualdex.pokemon

import com.dualdex.battle.BattlePresence
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.emulator.syntheticRomBridge
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcInputField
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
import com.dualdex.pokemon.rowe.RoweDataPack
import com.dualdex.pokemon.rowe.RoweFormResolutionStatus
import com.dualdex.pokemon.rowe.RoweFormResolver
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class RoweIntegrationTest {

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "app/src/main/assets/profiles/rowe.json").isFile }
            ?: throw AssertionError("Unable to locate DualDex repository root")

    private fun loadBundledProfiles(): List<RomHackProfile> {
        val dir = File(repositoryRoot(), "app/src/main/assets/profiles")
        return dir.listFiles { file -> file.extension == "json" }
            ?.map { ProfileLoader.parseProfile(it.readText()) }
            ?: throw AssertionError("No bundled profiles found")
    }

    private fun bundledRoweProfile(): RomHackProfile =
        ProfileLoader.parseProfile(File(repositoryRoot(), "app/src/main/assets/profiles/rowe.json").readText())

    private fun exactRoweTrust(profile: RomHackProfile = bundledRoweProfile()): RuntimeRomTrust =
        RuntimeRomTrust.from(RomCompatibility.verified(profile, RoweDataPack.ROM_SHA256), RoweDataPack.ROM_SHA256)

    private fun gbaHeader(title: String, code: String): ByteArray = ByteArray(192).also {
        title.toByteArray(Charsets.US_ASCII).copyInto(it, 160)
        code.toByteArray(Charsets.US_ASCII).copyInto(it, 172)
    }

    private fun putU16Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun putU32Le(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFFL).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }

    private fun encodeGen3Ascii(text: String, width: Int): ByteArray {
        val out = ByteArray(width)
        var idx = 0
        for (ch in text) {
            if (idx >= width - 1) break
            out[idx++] = when (ch) {
                in 'A'..'Z' -> (0xBB + (ch - 'A')).toByte()
                in 'a'..'z' -> (0xD5 + (ch - 'a')).toByte()
                in '0'..'9' -> (0xA1 + (ch - '0')).toByte()
                ' ' -> 0x00.toByte()
                '-' -> 0xAE.toByte()
                else -> 0x00.toByte()
            }
        }
        out[idx] = 0xFF.toByte()
        return out
    }

    @Test
    fun `rowe json parses cleanly and verifies only on exact SHA-256`() {
        val profiles = loadBundledProfiles()
        val rowe = bundledRoweProfile()

        assertEquals("rowe", rowe.id)
        assertEquals("Pokemon R.O.W.E. v2.1.9.1", rowe.name)
        assertEquals("Emerald", rowe.baseGame)
        assertEquals("pokeemerald-expansion", rowe.engine)
        assertEquals(10, rowe.gameId)
        assertEquals(listOf(RoweDataPack.ROM_SHA256), rowe.sha256Hashes)
        assertTrue(rowe.headerTitles.isEmpty())
        assertTrue(rowe.hasPhysSpecSplit)
        assertFalse(rowe.steelResistsGhostDark)
        assertTrue(rowe.hasEvs)
        assertTrue(rowe.hasIvs)
        assertTrue(rowe.isVerified)
        assertTrue(rowe.memoryLayoutVerified)
        assertTrue(rowe.battleStateReadVerified)
        assertTrue(rowe.battleUiVerified)
        assertTrue(rowe.commandCursorVerified)
        assertTrue(rowe.moveCursorVerified)
        assertFalse(rowe.moveSelectionVerified)
        assertFalse(rowe.interactiveControlsVerified)
        assertEquals(33706736L, rowe.enemyPartyOffset)
        assertEquals("rowe_2_1_9_1", rowe.gameDataPackId)

        val verified = RomHackDetector.detectCompatibilityFromBytes(
            headerBytes = gbaHeader("POKEMON EMER", "BPEE"),
            sha256 = RoweDataPack.ROM_SHA256,
            profiles = profiles,
            fileName = "anything.gba",
            romLength = RoweDataPack.ROM_SIZE_BYTES.toLong()
        )
        assertEquals("rowe", verified.profile.id)
        assertEquals(RomCompatibilityStatus.VERIFIED, verified.status)
        assertEquals(ProfileMatchMethod.EXACT_SHA256, verified.matchMethod)
        val trust = RuntimeRomTrust.from(verified, RoweDataPack.ROM_SHA256)
        assertTrue(trust.mayReadLiveMemory)
        assertTrue(trust.mayReadBattleState)

        // Bare Emerald / other hashes must never verify as R.O.W.E.
        val otherHash = "1".repeat(64)
        val other = RomHackDetector.detectCompatibilityFromBytes(
            headerBytes = gbaHeader("POKEMON EMER", "BPEE"),
            sha256 = otherHash,
            profiles = profiles,
            fileName = "emerald_hack.gba",
            romLength = RoweDataPack.ROM_SIZE_BYTES.toLong()
        )
        assertNotEquals("rowe", other.profile.id)
        assertFalse(other.isVerified)
        assertFalse(other.mayReadLiveMemory)

        // Registry returns RoweDataPack on exact hash and fails closed on a mismatched hash.
        assertSame(RoweDataPack, GameDataPackRegistry.getForProfile(rowe, RoweDataPack.ROM_SHA256))
        val unverifiedPack = GameDataPackRegistry.getForProfile(rowe, otherHash)
        assertFalse(unverifiedPack.allowGlobalFallback)
        assertNull(unverifiedPack.getSpecies(161))
    }

    @Test
    fun `RoweFormResolver resolves valid entries stops at 0xFFFF handles null pointer and rejects bad pointers`() {
        val rom = ByteArray(1024)
        val ptrTableOffset = 0x40
        val ptrTableAddr = RoweFormResolver.ROM_BASE + ptrTableOffset

        // Species 19 -> form list [19, 1551, 0xFFFF] at offset 0x200 (4-byte aligned)
        val rattataFormsOffset = 0x200
        putU32Le(rom, ptrTableOffset + 19 * 4, RoweFormResolver.ROM_BASE + rattataFormsOffset)
        putU16Le(rom, rattataFormsOffset + 0, 19)
        putU16Le(rom, rattataFormsOffset + 2, 1551)
        putU16Le(rom, rattataFormsOffset + 4, RoweFormResolver.FORM_SENTINEL)

        // Species 52 -> form list [52, 1560, 0xFFFF] at offset 0x210
        val meowthFormsOffset = 0x210
        putU32Le(rom, ptrTableOffset + 52 * 4, RoweFormResolver.ROM_BASE + meowthFormsOffset)
        putU16Le(rom, meowthFormsOffset + 0, 52)
        putU16Le(rom, meowthFormsOffset + 2, 1560)
        putU16Le(rom, meowthFormsOffset + 4, RoweFormResolver.FORM_SENTINEL)

        // Species 25 -> null form table pointer (0x00000000) -> returns stored species 25
        putU32Le(rom, ptrTableOffset + 25 * 4, 0L)

        // Species 30 -> misaligned pointer (0x08000222, not 4-byte aligned)
        putU32Le(rom, ptrTableOffset + 30 * 4, RoweFormResolver.ROM_BASE + 0x222)

        // Species 31 -> odd misaligned pointer (0x08000221)
        putU32Le(rom, ptrTableOffset + 31 * 4, RoweFormResolver.ROM_BASE + 0x221)

        // Species 32 -> out-of-ROM pointer below ROM_BASE (EWRAM 0x02025128)
        putU32Le(rom, ptrTableOffset + 32 * 4, 0x02025128L)

        // Species 33 -> out-of-ROM pointer at 32 MiB cap (0x0A000000)
        putU32Le(rom, ptrTableOffset + 33 * 4, RoweFormResolver.ROM_END_CAP)

        // Species 34 -> pointer past synthetic ROM buffer length
        putU32Le(rom, ptrTableOffset + 34 * 4, RoweFormResolver.ROM_BASE + 0x800)

        // Species 35 -> unterminated form list (32 entries without 0xFFFF sentinel)
        val unterminatedOffset = 0x240
        putU32Le(rom, ptrTableOffset + 35 * 4, RoweFormResolver.ROM_BASE + unterminatedOffset)
        for (i in 0 until RoweFormResolver.FORM_LIMIT) {
            putU16Le(rom, unterminatedOffset + i * 2, 35)
        }

        // Species 36 -> form list resolving to out-of-domain species 1960
        val badTargetOffset = 0x290
        putU32Le(rom, ptrTableOffset + 36 * 4, RoweFormResolver.ROM_BASE + badTargetOffset)
        putU16Le(rom, badTargetOffset + 0, 1960)
        putU16Le(rom, badTargetOffset + 2, RoweFormResolver.FORM_SENTINEL)

        val r0 = RoweFormResolver.resolve(rom, 19, 0, ptrTableAddr, speciesCount = 1960)
        assertEquals(RoweFormResolutionStatus.STATIC_VERIFIED, r0.status)
        assertEquals(19, r0.resolvedSpeciesId)
        assertEquals(19, r0.rawSpeciesId)
        assertEquals(0, r0.rawFormId)
        assertFalse(r0.usedNullPointerFallback)

        val r1 = RoweFormResolver.resolve(rom, 19, 1, ptrTableAddr, speciesCount = 1960)
        assertEquals(RoweFormResolutionStatus.STATIC_VERIFIED, r1.status)
        assertEquals(1551, r1.resolvedSpeciesId)
        assertEquals(19, r1.rawSpeciesId)
        assertEquals(1, r1.rawFormId)

        // Past 0xFFFF sentinel -> UNSUPPORTED_FORM_ID
        val r2 = RoweFormResolver.resolve(rom, 19, 2, ptrTableAddr, speciesCount = 1960)
        assertEquals(RoweFormResolutionStatus.UNSUPPORTED_FORM_ID, r2.status)
        assertNull(r2.resolvedSpeciesId)

        // Regional Meowth 52/1 -> 1560
        val m1 = RoweFormResolver.resolve(rom, 52, 1, ptrTableAddr, speciesCount = 1960)
        assertEquals(RoweFormResolutionStatus.STATIC_VERIFIED, m1.status)
        assertEquals(1560, m1.resolvedSpeciesId)

        // Null pointer -> returns stored speciesId
        val nullPtr = RoweFormResolver.resolve(rom, 25, 0, ptrTableAddr, speciesCount = 1960)
        assertEquals(RoweFormResolutionStatus.STATIC_VERIFIED, nullPtr.status)
        assertEquals(25, nullPtr.resolvedSpeciesId)
        assertTrue(nullPtr.usedNullPointerFallback)

        // Misaligned and out-of-bounds ROM pointers fail closed
        for (badSpecies in listOf(30, 31, 32, 33, 34, 35)) {
            val res = RoweFormResolver.resolve(rom, badSpecies, 0, ptrTableAddr, speciesCount = 1960)
            assertEquals("species $badSpecies must fail closed", RoweFormResolutionStatus.UNSUPPORTED_FORM_TABLE, res.status)
            assertNull(res.resolvedSpeciesId)
        }

        // Misaligned table base pointer fails closed
        val badBase = RoweFormResolver.resolve(rom, 19, 0, ptrTableAddr + 2L, speciesCount = 1960)
        assertEquals(RoweFormResolutionStatus.UNSUPPORTED_FORM_TABLE, badBase.status)

        // Out-of-domain resolved species fails closed
        val badResolved = RoweFormResolver.resolve(rom, 36, 0, ptrTableAddr, speciesCount = 1960)
        assertEquals(RoweFormResolutionStatus.UNSUPPORTED_RESOLVED_SPECIES, badResolved.status)
        assertNull(badResolved.resolvedSpeciesId)

        // Empty/out-of-range inputs fail closed
        assertEquals(RoweFormResolutionStatus.EMPTY_OR_UNSET, RoweFormResolver.resolve(rom, 0, 0, ptrTableAddr).status)
        assertEquals(RoweFormResolutionStatus.UNSUPPORTED_SPECIES_ID, RoweFormResolver.resolve(rom, -1, 0, ptrTableAddr).status)
        assertEquals(RoweFormResolutionStatus.UNSUPPORTED_SPECIES_ID, RoweFormResolver.resolve(rom, 1960, 0, ptrTableAddr).status)
        assertEquals(RoweFormResolutionStatus.UNSUPPORTED_FORM_ID, RoweFormResolver.resolve(rom, 19, -1, ptrTableAddr).status)
        assertEquals(RoweFormResolutionStatus.UNSUPPORTED_FORM_ID, RoweFormResolver.resolve(rom, 19, 32, ptrTableAddr).status)
    }

    @Test
    fun `RoweDataPack enforces no global fallback exposes pinned addresses and supports runtime hydration`() {
        RoweDataPack.clearHydratedRom()
        assertEquals("rowe_2_1_9_1", RoweDataPack.id)
        assertEquals(9, RoweDataPack.generation)
        assertTrue(RoweDataPack.hasFairyType)
        assertTrue(RoweDataPack.hasPhysicalSpecialSplit)
        assertFalse(RoweDataPack.allowGlobalFallback)
        assertFalse(RoweDataPack.isHydrated())

        // Pinned addresses from tools/rom-evidence/rowe_data_contract.json
        val cfg = RoweDataPack.runtimeTableConfig()
        assertEquals(0x08502C54L, cfg.tables.species.baseStatsAddress)
        assertEquals(0x084180A4L, cfg.tables.species.namesAddress)
        assertEquals(0x08435298L, cfg.tables.moves.movesAddress)
        assertEquals(0x0841E42CL, cfg.tables.moves.namesAddress)
        assertEquals(0x08F76D78L, cfg.tables.items?.itemsAddress)
        assertEquals(0x0842C182L, cfg.typeChart?.address)

        // Modern type chart semantics
        assertEquals(1.0, RoweDataPack.getEffectiveness(PokemonType.GHOST, PokemonType.STEEL), 0.0)
        assertEquals(1.0, RoweDataPack.getEffectiveness(PokemonType.DARK, PokemonType.STEEL), 0.0)
        assertEquals(2.0, RoweDataPack.getEffectiveness(PokemonType.FAIRY, PokemonType.DRAGON), 0.0)

        // ROM-free static fallback serves canonical Gen 1-3 & observed species without mapping out-of-domain IDs
        assertEquals("Sentret", RoweDataPack.getSpecies(161)?.name)
        assertEquals("Throh", RoweDataPack.getSpecies(538)?.name)
        assertEquals("Fletchling", RoweDataPack.getSpecies(661)?.name)
        assertEquals("Sylveon", RoweDataPack.getSpecies(700)?.name)
        assertNull(RoweDataPack.getSpecies(0))
        assertNull(RoweDataPack.getSpecies(1026))
        assertNull(RoweDataPack.getSpecies(1551))
        assertNull(RoweDataPack.getSpecies(1960))
        assertEquals("Tackle", RoweDataPack.getMove(33)?.name)
        assertEquals("Moonblast", RoweDataPack.getMove(585)?.name)
        assertNull(RoweDataPack.getMove(0))
        assertNull(RoweDataPack.getMove(943))

        // Synthetic ROM hydration test using a compact table layout
        val speciesCount = 17
        val moveCount = 17
        val rom = ByteArray(16 * 1024)
        val baseStatsOff = 0x100
        val speciesNamesOff = 0x1000
        val battleMovesOff = 0x1400
        val moveNamesOff = 0x2000

        for (id in 1 until speciesCount) {
            val row = baseStatsOff + id * 64
            rom[row + 0] = 80
            rom[row + 1] = 85
            rom[row + 2] = 75
            rom[row + 3] = 90
            rom[row + 4] = 100
            rom[row + 5] = 95
            rom[row + 12] = 18 // Fairy
            rom[row + 13] = 18
            val encoded = encodeGen3Ascii(if (id == 1) "Rowemon" else "Mon$id", 13)
            encoded.copyInto(rom, speciesNamesOff + id * 13)
        }
        for (id in 1 until moveCount) {
            val row = battleMovesOff + id * 56
            rom[row + 2] = 90
            rom[row + 3] = 18 // Fairy
            rom[row + 4] = 100
            rom[row + 5] = 15
            val encoded = encodeGen3Ascii(if (id == 1) "Rowebeam" else "Move$id", 17)
            encoded.copyInto(rom, moveNamesOff + id * 17)
        }
        val sha256 = MessageDigest.getInstance("SHA-256").digest(rom).joinToString("") { "%02x".format(it) }
        val syntheticConfig = RuntimeRomTableConfig(
            tables = RuntimeRomTableSpec(
                id = RoweDataPack.id,
                species = SpeciesTableSpec(
                    baseStatsAddress = RuntimeRomTableReader.ROM_BASE + baseStatsOff,
                    baseStatsStride = 64,
                    count = speciesCount,
                    type1Offset = 12,
                    type2Offset = 13,
                    namesAddress = RuntimeRomTableReader.ROM_BASE + speciesNamesOff,
                    namesStride = 13,
                    baseStatsVerified = false
                ),
                moves = MoveTableSpec(
                    movesAddress = RuntimeRomTableReader.ROM_BASE + battleMovesOff,
                    movesStride = 56,
                    count = moveCount,
                    powerOffset = 2,
                    typeOffset = 3,
                    categoryRule = MoveCategoryRule.UNVERIFIED,
                    namesAddress = RuntimeRomTableReader.ROM_BASE + moveNamesOff,
                    namesStride = 17,
                    accuracyPpVerified = false
                ),
                typeMapping = RoweDataPack.ROWE_TYPE_MAP,
                layoutVersion = TableLayoutVersion.GEN3_VANILLA_BYTE
            ),
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            steelResistsGhostDark = false
        )

        try {
            // Wrong expected SHA-256 must fail closed.
            val badHash = RoweDataPack.hydrateFromRom(rom, expectedSha256 = "0".repeat(64), config = syntheticConfig)
            assertTrue(badHash is HydrationResult.Unavailable)
            assertFalse(RoweDataPack.isHydrated())

            // Matching SHA-256 hydrates and serves ROM-backed entries authoritatively.
            val ok = RoweDataPack.hydrateFromRom(rom, expectedSha256 = sha256, config = syntheticConfig)
            assertTrue("Expected HydrationResult.Success, got $ok", ok is HydrationResult.Success)
            assertTrue(RoweDataPack.isHydrated())
            assertEquals("Rowemon", RoweDataPack.getSpecies(1)?.name)
            assertEquals(PokemonType.FAIRY, RoweDataPack.getSpecies(1)?.type1)
            assertEquals("Unverified base stats must be withheld (0)", 0, RoweDataPack.getSpecies(1)?.baseHP)
            assertFalse("Unverified base stats must not grant species authority", RoweDataPack.isSpeciesAuthoritative(1))
            assertEquals("Rowebeam", RoweDataPack.getMove(1)?.name)
            assertEquals(90, RoweDataPack.getMove(1)?.power)
            assertEquals("Unverified accuracy must be withheld (0)", 0, RoweDataPack.getMove(1)?.accuracy)
            assertEquals("Unverified PP must be withheld (0)", 0, RoweDataPack.getMove(1)?.pp)
            assertFalse(
                "R.O.W.E. hydrated moves must keep categoryVerified=false until split byte is verified",
                RoweDataPack.getMove(1)?.categoryVerified == true
            )
            assertFalse("Unverified move accuracy/PP/category must not grant move authority", RoweDataPack.isMoveAuthoritative(1))
            assertNull("Hydrated pack must never fall back globally on miss", RoweDataPack.getSpecies(161))
        } finally {
            RoweDataPack.clearHydratedRom()
        }
        assertFalse(RoweDataPack.isHydrated())
    }

    @Test
    fun `CalcCapabilityPolicy and CalcRequestBoundary authorize ROWE under EXPANSION_TIER_B across static and active battle states`() {
        val rowe = bundledRoweProfile()
        val trust = exactRoweTrust(rowe)
        val cap = CalcCapabilityPolicy.capabilityFor(rowe)
        assertNotNull(cap)
        assertEquals(CalcRuleset.EXPANSION_TIER_B, cap!!.ruleset)
        assertEquals(CalcSupport.ESTIMATED, cap.ceiling)
        assertEquals(RoweDataPack.id, cap.contentSource)

        val request = DamageCalculationRequest(
            attacker = CalcPokemonInput("Sylveon"),
            defender = CalcPokemonInput("Dragonite"),
            move = CalcMoveInput("Moonblast")
        )
        // Static RoweDataPack now pins exact ROM-verified u16 gBaseStats & gBattleMoves (+0x10 split):
        // ordinary single-hit Moonblast (split=1 Special) authorizes as ESTIMATED, while adaptive
        // Volt Tackle (id 344, split=3) fails closed with TIER_B_MOVE_NOT_MODELLED.
        val staticMoonblastOutcome = CalcRequestBoundary.build(rowe, trust, request)
        assertTrue("Static ROWE Moonblast should authorize under EXPANSION_TIER_B", staticMoonblastOutcome is CalcRequestOutcome.Ready)
        val adaptiveOutcome = CalcRequestBoundary.build(rowe, trust, request.copy(move = CalcMoveInput("Volt Tackle")))
        assertTrue("Adaptive split==3 move (Volt Tackle) must fail closed", adaptiveOutcome is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.TIER_B_MOVE_NOT_MODELLED in
                (adaptiveOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        // Register a verified-category hydrated pack for the exact R.O.W.E. SHA-256 to verify
        // Tier-B admission, disallowed-move refusal, active-battle refusal, and presence gating.
        val verifiedPack = RuntimeRomDataPack(
            romSha256 = RoweDataPack.ROM_SHA256,
            id = "rowe_2_1_9_1_runtime",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                700 to SpeciesInfo(700, "Sylveon", PokemonType.FAIRY, null, 95, 65, 65, 110, 130, 60),
                149 to SpeciesInfo(149, "Dragonite", PokemonType.DRAGON, PokemonType.FLYING, 91, 134, 95, 100, 100, 80)
            ),
            movesById = mapOf(
                585 to MoveInfo(585, "Moonblast", PokemonType.FAIRY, MoveCategory.SPECIAL, 95, 100, 15, categoryVerified = true),
                57 to MoveInfo(57, "Surf", PokemonType.WATER, MoveCategory.SPECIAL, 90, 100, 15, categoryVerified = true)
            ),
            itemsById = emptyMap(),
            typeChart = null
        )

        try {
            GameDataPackRegistry.registerRuntimePack(RoweDataPack.ROM_SHA256, verifiedPack, rowe.id) { true }

            val manualOutcome = CalcRequestBoundary.build(rowe, trust, request)
            assertTrue(manualOutcome is CalcRequestOutcome.Ready)
            val ready = manualOutcome as CalcRequestOutcome.Ready
            assertEquals(CalcRuleset.EXPANSION_TIER_B, ready.verdict.ruleset)
            assertEquals(CalcSupport.ESTIMATED, ready.verdict.support)
            assertTrue(CalcLimitation.TIER_B_ESTIMATED_ENGINE in ready.verdict.limitations)

            // Surf refused fail-closed.
            val surfOutcome = CalcRequestBoundary.build(rowe, trust, request.copy(move = CalcMoveInput("Surf")))
            assertTrue(surfOutcome is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_MOVE_NOT_MODELLED in
                    (surfOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            // Active battle refused fail-closed.
            val activeBattleOutcome = CalcRequestBoundary.build(
                profile = rowe,
                trust = trust,
                request = request,
                activeBattle = true
            )
            assertTrue(activeBattleOutcome is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED in
                    (activeBattleOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            // Live read with UNKNOWN battle presence refused fail-closed; confirmed NOT_OBSERVED succeeds as ESTIMATED.
            val liveReq = DamageCalculationRequest(
                attacker = CalcPokemonInput(
                    species = "Sylveon",
                    level = 50,
                    boosts = StatBlock(),
                    origin = CalcInputOrigin.LIVE_READ,
                    unknownFields = listOf(CalcInputField.ABILITY),
                    unbound = CalcUnboundParticipant(
                        speciesId = 700,
                        stats = CalcRawStats(90, 90, 80, 145, 150),
                        maxHp = 180,
                        types = listOf(PokemonType.FAIRY)
                    )
                ),
                defender = CalcPokemonInput("Dragonite"),
                move = CalcMoveInput("Moonblast")
            )
            val unknownPresence = CalcRequestBoundary.build(
                profile = rowe,
                trust = trust,
                request = liveReq,
                activeBattle = false,
                battlePresence = BattlePresence.UNKNOWN
            )
            assertTrue(unknownPresence is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.FIELD_CONDITION_NOT_MODELLED in
                    (unknownPresence as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            val outOfBattle = CalcRequestBoundary.build(
                profile = rowe,
                trust = trust,
                request = liveReq,
                activeBattle = false,
                battlePresence = BattlePresence.NOT_OBSERVED
            )
            assertTrue(outOfBattle is CalcRequestOutcome.Ready)
            assertEquals(CalcSupport.ESTIMATED, (outOfBattle as CalcRequestOutcome.Ready).verdict.support)
        } finally {
            GameDataPackRegistry.clearRuntimePack(RoweDataPack.ROM_SHA256)
        }
    }

    private fun sampleRoweMon(
        species: Int,
        rawForm: Int = 0,
        rawSpecies: Int = species,
        nickname: String = "Mon"
    ): ParsedPokemon = ParsedPokemon(
        isValid = true,
        isEmpty = false,
        pid = 0x12345678L,
        tid = 1234,
        sid = 5678,
        nickname = nickname,
        otName = "",
        species = species,
        heldItem = 0,
        level = 25,
        nature = 0,
        natureName = "Hardy",
        isShiny = false,
        abilitySlot = -1,
        isEgg = false,
        friendship = 70,
        experience = 10000L,
        hpIv = 15,
        attackIv = 15,
        defenseIv = 15,
        speedIv = 15,
        spAttackIv = 15,
        spDefenseIv = 15,
        hpEv = 0,
        attackEv = 0,
        defenseEv = 0,
        speedEv = 0,
        spAttackEv = 0,
        spDefenseEv = 0,
        moves = intArrayOf(33, 0, 0, 0),
        pp = intArrayOf(35, 0, 0, 0),
        currentHp = 60,
        maxHp = 60,
        attack = 40,
        defense = 40,
        speed = 40,
        spAttack = 40,
        spDefense = 40,
        statusCondition = 0L,
        abilitySlotKnown = false,
        rawForm = rawForm,
        rawSpecies = rawSpecies
    )

    @Test
    fun `ParsedPokemon propagates rawForm and rawSpecies and keeps unverified non-zero forms unresolved`() {
        val baseForm = sampleRoweMon(species = 19, rawForm = 0)
        assertEquals(0, baseForm.rawForm)
        assertEquals(19, baseForm.rawSpecies)
        assertFalse(baseForm.hasUnresolvedForm)

        val altFormUnresolved = sampleRoweMon(species = 0, rawForm = 1, rawSpecies = 19)
        assertEquals(1, altFormUnresolved.rawForm)
        assertEquals(19, altFormUnresolved.rawSpecies)
        assertTrue(altFormUnresolved.hasUnresolvedForm)
        assertNotEquals(baseForm, altFormUnresolved)
        assertNotEquals(baseForm.hashCode(), altFormUnresolved.hashCode())

        val altFormResolved = sampleRoweMon(species = 1551, rawForm = 1, rawSpecies = 19)
        assertEquals(1, altFormResolved.rawForm)
        assertEquals(19, altFormResolved.rawSpecies)
        assertFalse(altFormResolved.hasUnresolvedForm)
        assertNotEquals(altFormUnresolved, altFormResolved)

        RoweDataPack.clearHydratedRom()
        var partyToReturn: Array<ParsedPokemon>? = null
        val coordinator = object : LibretroCoreCoordinator(bridge = syntheticRomBridge()) {
            override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? = partyToReturn
        }
        val rowe = bundledRoweProfile()
        val identity = RomIdentity(RoweDataPack.ROM_SHA256, "Pokemon R.O.W.E. v2.1.9.1")
        val compat = RomCompatibility.verified(rowe, RoweDataPack.ROM_SHA256)
        bindSyntheticRom(coordinator, identity)
        val vm = CompanionViewModel(coreCoordinator = coordinator)
        vm.setRomSession(compat, identity)

        // Non-zero rawForm without verified form table must stay explicitly unresolved (species = 0),
        // never silently mislabeled as form 0 (species = 19).
        partyToReturn = arrayOf(
            sampleRoweMon(species = 161, rawForm = 0, nickname = "Sentret"),
            sampleRoweMon(species = 19, rawForm = 1, rawSpecies = 19, nickname = "AlolanRattata")
        )
        vm.pollTick()
        assertEquals(2, vm.playerParty.value.size)
        assertEquals(161, vm.playerParty.value[0].species)
        assertEquals(0, vm.playerParty.value[0].rawForm)
        assertFalse(vm.playerParty.value[0].hasUnresolvedForm)

        val unresolvedMon = vm.playerParty.value[1]
        assertEquals(0, unresolvedMon.species)
        assertEquals(19, unresolvedMon.rawSpecies)
        assertEquals(1, unresolvedMon.rawForm)
        assertTrue(unresolvedMon.hasUnresolvedForm)

        // Failed snapshot (null) must clear previous party immediately (never retain stale party).
        partyToReturn = null
        vm.pollTick()
        assertTrue("Failed/null read must clear stale party immediately", vm.playerParty.value.isEmpty())

        // Populate again, then simulate a JNI array containing a null slot (failed member conversion):
        // must not throw NPE and must clear stale party immediately.
        partyToReturn = arrayOf(sampleRoweMon(species = 161, rawForm = 0, nickname = "Sentret"))
        vm.pollTick()
        assertEquals(1, vm.playerParty.value.size)

        @Suppress("UNCHECKED_CAST")
        partyToReturn = arrayOf<ParsedPokemon?>(
            sampleRoweMon(species = 161, rawForm = 0, nickname = "Sentret"),
            null
        ) as Array<ParsedPokemon>
        vm.pollTick()
        assertTrue("Array containing null element must clear stale party immediately", vm.playerParty.value.isEmpty())
    }

    @Test
    fun `verified hydrated form table resolves non-zero rawForm while keeping unmapped forms unresolved`() {
        val packWithForms = RuntimeRomDataPack(
            romSha256 = RoweDataPack.ROM_SHA256,
            id = "rowe_2_1_9_1_runtime",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                19 to SpeciesInfo(19, "Rattata", PokemonType.NORMAL),
                1551 to SpeciesInfo(1551, "Rattata-Alola", PokemonType.DARK, PokemonType.NORMAL)
            ),
            movesById = emptyMap(),
            itemsById = emptyMap(),
            typeChart = null,
            formResolutions = mapOf((19 to 1) to 1551)
        )
        val vm = CompanionViewModel()
        val resolved = vm.resolveRoweMemberForm(
            sampleRoweMon(species = 0, rawForm = 1, rawSpecies = 19),
            packWithForms
        )
        assertEquals(1551, resolved.species)
        assertEquals(19, resolved.rawSpecies)
        assertEquals(1, resolved.rawForm)
        assertFalse(resolved.hasUnresolvedForm)

        val unmappedForm = vm.resolveRoweMemberForm(
            sampleRoweMon(species = 19, rawForm = 2, rawSpecies = 19),
            packWithForms
        )
        assertEquals(0, unmappedForm.species)
        assertEquals(19, unmappedForm.rawSpecies)
        assertEquals(2, unmappedForm.rawForm)
        assertTrue(unmappedForm.hasUnresolvedForm)

        // Form mapping whose target species row is NOT in validated speciesById must be rejected
        // by both RuntimeRomDataPack and CompanionViewModel.resolveRoweMemberForm.
        val packWithUnvalidatedTarget = RuntimeRomDataPack(
            romSha256 = RoweDataPack.ROM_SHA256,
            id = "rowe_2_1_9_1_runtime",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(19 to SpeciesInfo(19, "Rattata", PokemonType.NORMAL)),
            movesById = emptyMap(),
            itemsById = emptyMap(),
            typeChart = null,
            formResolutions = mapOf((19 to 1) to 1599)
        )
        assertNull(packWithUnvalidatedTarget.resolveFormSpecies(19, 1))
        val unvalidatedTargetMon = vm.resolveRoweMemberForm(
            sampleRoweMon(species = 0, rawForm = 1, rawSpecies = 19),
            packWithUnvalidatedTarget
        )
        assertEquals(0, unvalidatedTargetMon.species)
        assertTrue(unvalidatedTargetMon.hasUnresolvedForm)

        // Even if a custom GameDataPack returns an unvalidated target species ID, ViewModel refuses it.
        val unvalidatedPack = object : GameDataPack by packWithUnvalidatedTarget {
            override fun resolveFormSpecies(rawSpeciesId: Int, rawFormId: Int): Int = 1599
        }
        val refusedTargetMon = vm.resolveRoweMemberForm(
            sampleRoweMon(species = 0, rawForm = 1, rawSpecies = 19),
            unvalidatedPack
        )
        assertEquals(0, refusedTargetMon.species)
        assertTrue(refusedTargetMon.hasUnresolvedForm)
    }

    @Test
    fun `Tier-B calculator uses active hydrated ROWE pack and refuses unverified move categories`() {
        val rowe = bundledRoweProfile()
        val trust = exactRoweTrust(rowe)
        val unverifiedCategoryPack = RuntimeRomDataPack(
            romSha256 = RoweDataPack.ROM_SHA256,
            id = "rowe_2_1_9_1_runtime",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                1551 to SpeciesInfo(1551, "Rowemon", PokemonType.FAIRY, null, 95, 65, 65, 110, 130, 60),
                149 to SpeciesInfo(149, "Dragonite", PokemonType.DRAGON, PokemonType.FLYING, 91, 134, 95, 100, 100, 80)
            ),
            movesById = mapOf(
                585 to MoveInfo(
                    id = 585,
                    name = "Moonblast",
                    type = PokemonType.FAIRY,
                    category = MoveCategory.PHYSICAL,
                    power = 95,
                    accuracy = 100,
                    pp = 15,
                    categoryVerified = false
                )
            ),
            itemsById = emptyMap(),
            typeChart = null
        )
        val verifiedCategoryPack = RuntimeRomDataPack(
            romSha256 = RoweDataPack.ROM_SHA256,
            id = "rowe_2_1_9_1_runtime",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                1551 to SpeciesInfo(1551, "Rowemon", PokemonType.FAIRY, null, 95, 65, 65, 110, 130, 60),
                149 to SpeciesInfo(149, "Dragonite", PokemonType.DRAGON, PokemonType.FLYING, 91, 134, 95, 100, 100, 80)
            ),
            movesById = mapOf(
                585 to MoveInfo(
                    id = 585,
                    name = "Moonblast",
                    type = PokemonType.FAIRY,
                    category = MoveCategory.SPECIAL,
                    power = 95,
                    accuracy = 100,
                    pp = 15,
                    categoryVerified = true
                )
            ),
            itemsById = emptyMap(),
            typeChart = null
        )
        val req = DamageCalculationRequest(
            attacker = CalcPokemonInput("Rowemon"),
            defender = CalcPokemonInput("Dragonite"),
            move = CalcMoveInput("Moonblast")
        )

        try {
            // Hydrated pack with unverified move category must refuse fail-closed.
            GameDataPackRegistry.registerRuntimePack(RoweDataPack.ROM_SHA256, unverifiedCategoryPack, rowe.id) { true }
            val refused = CalcRequestBoundary.build(rowe, trust, req)
            assertTrue("Unverified move category must be refused, got $refused", refused is CalcRequestOutcome.Refused)
            assertTrue(
                CalcLimitation.TIER_B_MOVE_NOT_MODELLED in
                    (refused as CalcRequestOutcome.Refused).verdict.blockingLimitations
            )

            // Hydrated pack with verified move category resolves hydrated-only species "Rowemon"
            // through the exact same session pack as the UI.
            GameDataPackRegistry.registerRuntimePack(RoweDataPack.ROM_SHA256, verifiedCategoryPack, rowe.id) { true }
            val ready = CalcRequestBoundary.build(rowe, trust, req)
            assertTrue("Verified hydrated species/move should authorize Tier-B estimate, got $ready", ready is CalcRequestOutcome.Ready)
            val operands = (ready as CalcRequestOutcome.Ready).request.expansionTierBOperands
            assertNotNull(operands)
            assertEquals("Rowemon", operands!!.attackerName)
            assertEquals("Special", operands.category)
        } finally {
            GameDataPackRegistry.clearRuntimePack(RoweDataPack.ROM_SHA256)
        }
    }

    @Test
    fun `ROWE unread heldItemKnown and ivsEvsKnown propagate into CalcInputPreparation as unknown fields`() {
        val roweMon = sampleRoweMon(species = 52, rawForm = 0, nickname = "Meowth").copy(
            heldItemKnown = false,
            ivsEvsKnown = false
        )
        val vanillaMon = sampleRoweMon(species = 52, rawForm = 0, nickname = "Meowth").copy(
            heldItemKnown = true,
            ivsEvsKnown = true
        )
        assertNotEquals(roweMon, vanillaMon)
        assertNotEquals(roweMon.hashCode(), vanillaMon.hashCode())

        val prepared = com.dualdex.calculator.CalcInputPreparation.fromParsed(
            parsed = roweMon,
            speciesName = "Meowth"
        )
        assertNull("Unread held item must remain null (unknown), not None", prepared.item)
        assertNull("Unread held item must not publish observed empty slot 0 in unbound.partyHeldItemId", prepared.unbound?.partyHeldItemId)
        assertNull("Unread IVs must remain null", prepared.ivs)
        assertNull("Unread EVs must remain null", prepared.evs)
        assertTrue(CalcInputField.ITEM in prepared.unknownFields)
        assertTrue(CalcInputField.IVS in prepared.unknownFields)
        assertTrue(CalcInputField.EVS in prepared.unknownFields)
    }
}
