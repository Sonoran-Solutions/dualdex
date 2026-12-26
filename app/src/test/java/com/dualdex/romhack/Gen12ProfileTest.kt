package com.dualdex.romhack

import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.UnverifiedDataPack
import com.dualdex.pokemon.gen12DataPackOrNull
import com.dualdex.system.SystemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Schema, trust and recognition rules for the bundled Game Boy / Game Boy Color profiles. */
class Gen12ProfileTest {

    private val profilesDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles") }
            .first { it.isDirectory }

    private val catalog = ProfileLoader.loadAllProfilesValidated(profilesDir)
    private val byId = catalog.profiles.associateBy { it.id }

    private val gen1Retail = listOf("gb_red", "gb_blue", "gb_yellow")
    private val gen2Retail = listOf("gbc_gold", "gbc_silver", "gbc_crystal")
    private val hacks = listOf("gbc_polished_crystal", "gbc_crystal_clear", "gbc_prism")
    private val all = gen1Retail + gen2Retail + hacks

    private fun detect(fileName: String, sha256: String = "0".repeat(64)) =
        RomHackDetector.detectCompatibilityFromBytes(ByteArray(192), sha256, catalog.profiles, fileName, 2L * 1024 * 1024)

    @Test
    fun profilesPassSchemaAndCatalogValidation() {
        assertTrue("${catalog.failures}", catalog.failures.isEmpty())
        assertEquals(all.toSet(), byId.keys.filter { it.startsWith("gb_") || it.startsWith("gbc_") }.toSet())
        for (id in all) {
            assertEquals(id, if (id in gen1Retail) SystemId.GB else SystemId.GBC, byId.getValue(id).system)
            val raw = File(profilesDir, "$id.json").readText()
            val result = ProfileSchemaValidator.validateProfile(byId.getValue(id), raw, requireSchemaVersion = true)
            assertTrue("$id: ${result.errors}", result.isValid)
        }
        assertEquals(ProfileSchemaValidator.ValidationResult.Valid, ProfileSchemaValidator.validateCatalog(catalog.profiles))
    }

    @Test
    fun noProfileClaimsAnyVerification() {
        for (id in all) with(byId.getValue(id)) {
            assertEquals(id, 0, gameId)
            assertEquals(id, 0L, playerPartyOffset)
            assertEquals(id, 0L, enemyPartyOffset)
            assertFalse(
                id,
                isVerified || memoryLayoutVerified || battleStateReadVerified || battleUiVerified ||
                    interactiveControlsVerified || moveSelectionVerified || partySwitchVerified
            )
        }
    }

    @Test
    fun onlySourcedRetailHashesArePinned() {
        val pinned = all.filter { byId.getValue(it).sha256Hashes.isNotEmpty() }
        assertEquals(listOf("gb_red", "gb_blue", "gbc_gold", "gbc_crystal"), pinned)
        for (id in pinned) {
            val hash = byId.getValue(id).sha256Hashes.single()
            // Dual-mode cartridges are dumped as either .gb or .gbc.
            for (fileName in listOf("renamed.gb", "renamed.gbc")) {
                val result = detect(fileName, hash)
                assertEquals(id, result.profile.id)
                assertEquals(ProfileMatchMethod.EXACT_SHA256, result.matchMethod)
                assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, result.status)
                assertFalse("$id must not be verified", result.isVerified)
                assertFalse("$id must not read live memory", result.mayReadLiveMemory)
            }
            assertNull("$id must not match a GBA ROM", detect("renamed.gba", hash).detectedProfile)
        }
    }

    @Test
    fun mechanicsFlagsMatchEachGame() {
        for (id in gen1Retail) with(byId.getValue(id)) {
            assertEquals("gen1_rby", gameDataPackId)
            assertFalse(id, hasPhysSpecSplit || hasEvs || hasIvs || steelResistsGhostDark)
        }
        for (id in gen2Retail + "gbc_crystal_clear") with(byId.getValue(id)) {
            assertEquals("gen2_gsc", gameDataPackId)
            assertFalse(id, hasPhysSpecSplit || hasEvs || hasIvs)
            assertTrue(id, steelResistsGhostDark)
        }
        for (id in all) byId.getValue(id).gameDataPackId?.let { assertNotNull(id, gen12DataPackOrNull(it)) }
        // These two change the type chart and species table, so the retail Gen 2 pack would be wrong.
        for (id in listOf("gbc_polished_crystal", "gbc_prism")) with(byId.getValue(id)) {
            assertEquals(null, gameDataPackId)
            assertTrue(id, hasPhysSpecSplit)
            // Neither may borrow the modern (Gen 8) tables, whichever entry point asks.
            assertSame(UnverifiedDataPack, GameDataPackRegistry.getForProfile(this))
            assertSame(UnverifiedDataPack, GameDataPackRegistry.resolveForSession(this, "0".repeat(64)))
            assertSame(UnverifiedDataPack, GameDataPackRegistry.getForProfile(engine, hasPhysSpecSplit, gameDataPackId))
        }
        for (engine in listOf("Gen 1", "Gen 2", "Polished Crystal", "Prism")) for (split in listOf(true, false)) {
            assertSame(engine, UnverifiedDataPack, GameDataPackRegistry.getForProfile(engine, split))
        }
        assertTrue(byId.getValue("gbc_polished_crystal").hasEvs)
    }

    /** A 192-byte GBA header with [title] at 0xA0 and [code] at 0xAC. */
    private fun gbaHeader(title: String, code: String) = ByteArray(192).also { header ->
        title.toByteArray(Charsets.US_ASCII).copyInto(header, 0xA0)
        code.toByteArray(Charsets.US_ASCII).copyInto(header, 0xAC)
    }

    @Test
    fun gbaRomsNeverMatchAGameBoyProfile() {
        val unknownSha = "0".repeat(64)
        for (title in listOf("CRYSTALCLEAR", "POKEMONPRISM", "POLISHEDCRYS")) {
            val result = RomHackDetector.detectCompatibilityFromBytes(
                gbaHeader(title, "ZZZZ"), unknownSha, catalog.profiles, "rom.gba", 16L * 1024 * 1024
            )
            assertEquals(title, RomCompatibilityStatus.UNSUPPORTED, result.status)
        }
        // The base game is still identified behind a colliding title.
        val fireRedBased = RomHackDetector.detectCompatibilityFromBytes(
            gbaHeader("CRYSTALCLEAR", "BPRE"), unknownSha, catalog.profiles, "rom.gba", RomHackDetector.RETAIL_ROM_SIZE
        )
        assertEquals("vanilla_firered", fireRedBased.profile.id)

        for (id in all) {
            val name = byId.getValue(id).name
            // .bin and extensionless names are GBA throughout the app.
            for (fileName in listOf("$name.gba", "$name.agb", "$name.bin", name)) {
                assertNull(fileName, detect(fileName).detectedProfile)
            }
        }
        assertNull(detect("Pokemon Polished Crystal.gba").detectedProfile)
    }

    @Test
    fun gameBoyRomsNeverMatchAGbaProfile() {
        val gbaProfiles = catalog.profiles.filter { it.id !in all }
        for (extension in listOf("gb", "sgb", "gbc", "nds")) {
            for (profile in gbaProfiles) {
                val fileName = "${profile.name}.$extension"
                assertNull(fileName, detect(fileName).detectedProfile)
                for (hash in profile.sha256Hashes) assertNull(fileName, detect(fileName, hash).detectedProfile)
            }
            // Bytes at the GBA header offsets mean nothing in another system's ROM.
            val result = RomHackDetector.detectCompatibilityFromBytes(
                gbaHeader("POKEMON FIRE", "BPRE"), "0".repeat(64), catalog.profiles, "rom.$extension",
                RomHackDetector.RETAIL_ROM_SIZE
            )
            assertEquals(extension, RomCompatibilityStatus.UNSUPPORTED, result.status)
        }
    }

    @Test
    fun systemRatherThanProfileIdDeterminesHashCandidates() {
        val red = byId.getValue("gb_red").copy(id = "renamed")
        val hash = red.sha256Hashes.single()
        val profiles = listOf(red.copy(id = "gb_decoy", system = SystemId.GBA), red)
        fun exact(system: SystemId) = RomHackDetector.detectCompatibilityFromBytes(
            ByteArray(192), hash, profiles, system = system
        ).detectedProfile?.id
        assertEquals("renamed", exact(SystemId.GB))
        assertEquals("renamed", exact(SystemId.GBC))
        assertEquals("gb_decoy", exact(SystemId.GBA))
        assertNull(exact(SystemId.NDS))
    }

    @Test
    fun anExplicitSystemOverridesTheFileName() {
        fun detectAs(system: SystemId, fileName: String) = RomHackDetector.detectCompatibilityFromBytes(
            ByteArray(192), "0".repeat(64), catalog.profiles, fileName, 2L * 1024 * 1024, system
        ).detectedProfile?.id
        assertEquals("gbc_prism", detectAs(SystemId.GBC, "Pokemon Prism"))
        assertEquals("gbc_prism", detectAs(SystemId.GB, "Pokemon Prism"))
        assertNull(detectAs(SystemId.GBA, "Pokemon Prism.gbc"))
        assertNull(detectAs(SystemId.NDS, "Pokemon Prism.gbc"))
        assertNull(detectAs(SystemId.GBC, "Pokemon Radical Red.gba"))
    }

    @Test
    fun fileNamesSelectTheRightProfileWithoutGrantingTrust() {
        for ((fileName, id) in listOf(
            "Pokemon - Red Version (USA, Europe) (SGB Enhanced).gb" to "gb_red",
            "Pokemon - Blue Version (USA, Europe) (SGB Enhanced).gb" to "gb_blue",
            "Pokemon - Yellow Version - Special Pikachu Edition (USA, Europe) (CGB+SGB Enhanced).gb" to "gb_yellow",
            "Pokemon - Gold Version (USA, Europe) (SGB Enhanced) (GB Compatible).gbc" to "gbc_gold",
            "Pokemon - Silver Version (USA, Europe) (SGB Enhanced) (GB Compatible).gbc" to "gbc_silver",
            "Pokemon - Crystal Version (USA).gbc" to "gbc_crystal",
            "Pokemon Crystal Clear v2.5.gbc" to "gbc_crystal_clear",
            "polishedcrystal-3.2.3.gbc" to "gbc_polished_crystal",
            "Pokemon Prism.gbc" to "gbc_prism",
            // GBA titles must keep resolving to their own profiles.
            "Pokemon Radical Red.gba" to "radical_red",
            "Pokemon Heart and Soul.gba" to "heart_and_soul"
        )) {
            val result = detect(fileName)
            assertEquals(fileName, id, result.profile.id)
            assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, result.status)
            assertFalse(fileName, result.mayReadLiveMemory)
        }
    }
}
