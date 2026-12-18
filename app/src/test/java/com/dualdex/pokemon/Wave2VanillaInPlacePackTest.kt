package com.dualdex.pokemon

import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.CalcSupport
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileSchemaValidator
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verification tests for the Wave 2 Vanilla & In-Place pack:
 * LeafGreen V1.1, Emerald Legacy 1.1.4, Emerald Kaizo, Ruby V1.1, and Sapphire Rev 2.
 */
class Wave2VanillaInPlacePackTest {

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull {
                File(it, "app/src/main/assets/profiles").isDirectory &&
                    File(it, "gamedata/gen3").isDirectory
            }
            ?: throw AssertionError("Unable to locate DualDex repository root")

    private fun loadProfiles(): Map<String, RomHackProfile> {
        val dir = File(repositoryRoot(), "app/src/main/assets/profiles")
        return ProfileLoader.loadAllProfiles(dir).associateBy { it.id }
    }

    private fun romOffset(gbaAddress: Long): Int = (gbaAddress - 0x08000000L).toInt()

    private fun writeGen3Text(rom: ByteArray, offset: Int, text: String, maxLen: Int) {
        val map = mapOf(
            ' ' to 0x00, 'A' to 0xBB, 'B' to 0xBC, 'C' to 0xBD, 'D' to 0xBE, 'E' to 0xBF,
            'F' to 0xC0, 'G' to 0xC1, 'H' to 0xC2, 'I' to 0xC3, 'J' to 0xC4, 'K' to 0xC5,
            'L' to 0xC6, 'M' to 0xC7, 'N' to 0xC8, 'O' to 0xC9, 'P' to 0xCA, 'Q' to 0xCB,
            'R' to 0xCC, 'S' to 0xCD, 'T' to 0xCE, 'U' to 0xCF, 'V' to 0xD0, 'W' to 0xD1,
            'X' to 0xD2, 'Y' to 0xD3, 'Z' to 0xD4,
            'a' to 0xD5, 'b' to 0xD6, 'c' to 0xD7, 'd' to 0xD8, 'e' to 0xD9, 'f' to 0xDA,
            'g' to 0xDB, 'h' to 0xDC, 'i' to 0xDD, 'j' to 0xDE, 'k' to 0xDF, 'l' to 0xE0,
            'm' to 0xE1, 'n' to 0xE2, 'o' to 0xE3, 'p' to 0xE4, 'q' to 0xE5, 'r' to 0xE6,
            's' to 0xE7, 't' to 0xE8, 'u' to 0xE9, 'v' to 0xEA, 'w' to 0xEB, 'x' to 0xEC,
            'y' to 0xED, 'z' to 0xEE
        )
        var i = 0
        while (i < text.length && i < maxLen - 1) {
            rom[offset + i] = (map[text[i]] ?: 0x00).toByte()
            i++
        }
        if (i < maxLen) rom[offset + i] = 0xFF.toByte()
    }

    private fun buildSyntheticRom(config: RuntimeRomTableConfig): ByteArray {
        val rom = ByteArray(16 * 1024 * 1024)
        val species = config.tables.species
        val baseOff = romOffset(species.baseStatsAddress)
        val spNameOff = romOffset(species.namesAddress!!)
        for (id in 1 until species.count) {
            val rowOff = baseOff + id * species.baseStatsStride
            rom[rowOff + species.hpOffset] = 45
            rom[rowOff + species.atkOffset] = 49
            rom[rowOff + species.defOffset] = 49
            rom[rowOff + species.speOffset] = 45
            rom[rowOff + species.spaOffset] = 65
            rom[rowOff + species.spdOffset] = 65
            rom[rowOff + species.type1Offset] = if (id == 25) 13 else 12 // Electric / Grass
            rom[rowOff + species.type2Offset] = if (id == 25) 13 else 3  // Poison
            writeGen3Text(rom, spNameOff + id * species.namesStride, if (id == 25) "Pikachu" else "Mon $id", species.namesStride)
        }
        writeGen3Text(rom, spNameOff, "None", species.namesStride)

        val moves = config.tables.moves
        val moveOff = romOffset(moves.movesAddress)
        val mvNameOff = romOffset(moves.namesAddress!!)
        for (id in 1 until moves.count) {
            val rowOff = moveOff + id * moves.movesStride
            rom[rowOff + moves.powerOffset] = if (id == 85) 95.toByte() else 40
            rom[rowOff + moves.typeOffset] = if (id == 85) 13 else 0 // Electric or Normal
            rom[rowOff + moves.accuracyOffset] = 100
            rom[rowOff + moves.ppOffset!!] = 15
            writeGen3Text(rom, mvNameOff + id * moves.namesStride, if (id == 85) "Thunderbolt" else "Move $id", moves.namesStride)
        }
        writeGen3Text(rom, mvNameOff, "-", moves.namesStride)

        val items = config.tables.items!!
        val itemOff = romOffset(items.itemsAddress)
        for (id in 0 until items.count) {
            writeGen3Text(rom, itemOff + id * items.itemsStride, if (id == 1) "Master Ball" else "Item $id", items.nameMaxLength!!)
        }

        val chart = config.typeChart!!
        val chartOff = romOffset(chart.address)
        // One triple: Fire (10) -> Grass (12) = 20 (2x); followed by FE FE 00 separator & FF terminator.
        rom[chartOff] = 10
        rom[chartOff + 1] = 12
        rom[chartOff + 2] = 20
        rom[chartOff + 3] = 0xFF.toByte()
        return rom
    }

    @Test
    fun reviewedConfigsRegisterAllFiveWave2HashesWithoutCollision() {
        val all = ReviewedRomConfigs.all()
        val expected = listOf(
            ReviewedVanillaInPlaceConfigs.LEAFGREEN_V11_SHA256,
            ReviewedVanillaInPlaceConfigs.EMERALD_LEGACY_114_SHA256,
            ReviewedVanillaInPlaceConfigs.EMERALD_KAIZO_SHA256,
            ReviewedVanillaInPlaceConfigs.RUBY_V11_SHA256,
            ReviewedVanillaInPlaceConfigs.SAPPHIRE_REV2_SHA256
        )
        for (sha in expected) {
            assertTrue("Missing ReviewedRomConfigs entry for $sha", all.containsKey(sha))
        }
        assertEquals(1 + expected.size, all.size)
    }

    @Test
    fun wave2VanillaAndInPlaceProfilesValidateAndRouteCalcCleanly() {
        val profiles = loadProfiles()
        data class Case(
            val id: String,
            val sha: String,
            val gameId: Int,
            val expectedSupport: CalcSupport,
            val expectedLimitation: CalcLimitation?,
            val expectedDataPack: String,
            val expectedPlayerOffset: Long
        )
        val cases = listOf(
            Case("vanilla_leafgreen", ReviewedVanillaInPlaceConfigs.LEAFGREEN_V11_SHA256, 3, CalcSupport.VERIFIED, null, "gen3_vanilla", 0x02024284L),
            Case("vanilla_ruby", ReviewedVanillaInPlaceConfigs.RUBY_V11_SHA256, 4, CalcSupport.VERIFIED, null, "gen3_vanilla", 0x03004360L),
            Case("vanilla_sapphire", ReviewedVanillaInPlaceConfigs.SAPPHIRE_REV2_SHA256, 5, CalcSupport.VERIFIED, null, "gen3_vanilla", 0x03004360L),
            Case("emerald_legacy", ReviewedVanillaInPlaceConfigs.EMERALD_LEGACY_114_SHA256, 11, CalcSupport.ESTIMATED, CalcLimitation.VANILLA_GEN3_HACK_ESTIMATED, "modern", 0x020244ECL),
            Case("emerald_kaizo", ReviewedVanillaInPlaceConfigs.EMERALD_KAIZO_SHA256, 12, CalcSupport.ESTIMATED, CalcLimitation.VANILLA_GEN3_HACK_ESTIMATED, "modern", 0x020244ECL)
        )

        for (c in cases) {
            val profile = profiles.getValue(c.id)
            assertEquals(c.gameId, profile.gameId)
            assertEquals(listOf(c.sha), profile.sha256Hashes)
            assertEquals(c.expectedPlayerOffset, profile.playerPartyOffset)
            assertTrue("${c.id} must be verified", profile.isVerified && profile.memoryLayoutVerified)
            assertFalse("${c.id} must keep battleStateReadVerified=false", profile.battleStateReadVerified)
            assertEquals(c.expectedDataPack, profile.gameDataPackId)
            assertEquals(
                ProfileSchemaValidator.ValidationResult.Valid,
                ProfileSchemaValidator.validateProfile(profile, requireSchemaVersion = true)
            )

            val compat = RomHackDetector.detectCompatibilityFromBytes(
                headerBytes = ByteArray(192),
                sha256 = c.sha,
                profiles = profiles.values.toList(),
                romLength = RomHackDetector.RETAIL_ROM_SIZE
            )
            assertEquals(RomCompatibilityStatus.VERIFIED, compat.status)
            assertTrue(compat.mayReadLiveMemory)

            val trust = RuntimeRomTrust.from(compat, c.sha)
            val cap = CalcCapabilityPolicy.capabilityFor(profile, trust)
            assertNotNull("${c.id} must map to a calculator capability", cap)
            assertEquals(CalcRuleset.VANILLA_GEN3, cap!!.ruleset)
            assertEquals(c.expectedSupport, cap.support)
            assertEquals(c.expectedLimitation, cap.limitation)
        }
    }

    @Test
    fun allFiveWave2ConfigsHydrateCleanlyFromSyntheticGen3Roms() {
        val hydrator = RuntimeRomPackHydrator()
        val configs = ReviewedRomConfigs.all()
        val profiles = loadProfiles()
        val cases = listOf(
            "vanilla_leafgreen" to ReviewedVanillaInPlaceConfigs.LEAFGREEN_V11_SHA256,
            "vanilla_ruby" to ReviewedVanillaInPlaceConfigs.RUBY_V11_SHA256,
            "vanilla_sapphire" to ReviewedVanillaInPlaceConfigs.SAPPHIRE_REV2_SHA256,
            "emerald_legacy" to ReviewedVanillaInPlaceConfigs.EMERALD_LEGACY_114_SHA256,
            "emerald_kaizo" to ReviewedVanillaInPlaceConfigs.EMERALD_KAIZO_SHA256
        )

        for ((profileId, sha) in cases) {
            val cfg = configs.getValue(sha)
            val romBytes = buildSyntheticRom(cfg)
            val result = hydrator.hydrate(romBytes, cfg)
            assertTrue("$profileId hydration failed: $result", result is HydrationResult.Success)
            val pack = (result as HydrationResult.Success).pack
            assertEquals("Pikachu", pack.getSpecies(25)?.name)
            assertEquals("Thunderbolt", pack.getMove(85)?.name)
            assertEquals(PokemonType.ELECTRIC, pack.getMove(85)?.type)
            assertEquals(MoveCategory.SPECIAL, pack.getMove(85)?.category)
            assertEquals("Master Ball", pack.getItemName(1))
            assertEquals(2.0, pack.getTypeEffectiveness(PokemonType.FIRE, PokemonType.GRASS, null), 0.001)

            // Verify GameDataPackRegistry session routing:
            // - vanilla_* keep Gen3VanillaDataPack by default unless opted in
            // - emerald_legacy / emerald_kaizo switch to the hydrated RuntimeRomDataPack
            try {
                GameDataPackRegistry.registerRuntimePack(pack, isSessionActive = { true })
                val profile = profiles.getValue(profileId)
                val resolved = GameDataPackRegistry.resolveForSession(profile, pack.romSha256)
                if (profileId.startsWith("vanilla_")) {
                    assertSame(Gen3VanillaDataPack, resolved)
                } else {
                    assertSame(pack, resolved)
                }
            } finally {
                GameDataPackRegistry.clearRuntimePack(pack)
            }
        }
    }
}
