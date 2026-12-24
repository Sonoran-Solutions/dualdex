package com.dualdex.romhack

import com.dualdex.pokemon.gen12DataPackOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
            val result = detect("renamed.bin", hash)
            assertEquals(id, result.profile.id)
            assertEquals(ProfileMatchMethod.EXACT_SHA256, result.matchMethod)
            assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, result.status)
            assertFalse("$id must not read live memory", result.mayReadLiveMemory)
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
        }
        assertTrue(byId.getValue("gbc_polished_crystal").hasEvs)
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
