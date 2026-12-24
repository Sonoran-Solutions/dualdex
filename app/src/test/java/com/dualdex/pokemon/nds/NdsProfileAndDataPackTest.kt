package com.dualdex.pokemon.nds

import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.ProfileSchemaValidator
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.system.SystemId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NdsProfileAndDataPackTest {
    private val directory = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
        .map { File(it, "app/src/main/assets/profiles") }.first { it.isDirectory }
    private val profiles = ProfileLoader.loadAllProfilesValidated(directory).profiles
    private val nds = profiles.filter { it.system == SystemId.NDS }

    // --- profiles and detection ----------------------------------------------------------------

    private fun detect(code: String, fileName: String, title: String = "POKEMON") =
        RomHackDetector.detectCompatibilityFromBytes(
            ByteArray(512).also {
                title.toByteArray().copyInto(it, 0)
                code.toByteArray().copyInto(it, 0x0C)
            },
            "e".repeat(64), profiles, fileName, 128L * 1024 * 1024
        )

    @Test
    fun everyRetailCartridgeIsRecognizedByGameCodeButNeverTrusted() {
        val codes = mapOf(
            "ADAE" to "nds_diamond", "APAE" to "nds_pearl", "CPUE" to "nds_platinum", "IPKE" to "nds_heartgold",
            "IPGE" to "nds_soulsilver", "IRBO" to "nds_black", "IRAO" to "nds_white",
            "IREO" to "nds_black2", "IRDO" to "nds_white2"
        )
        for ((code, id) in codes) {
            val found = detect(code, "game.nds")
            assertEquals(code, id, found.profile.id)
            assertEquals(code, ProfileMatchMethod.BASE_GAME_FALLBACK, found.matchMethod)
            assertEquals(code, RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, found.status)
            assertFalse(code, found.mayReadLiveMemory)
        }
    }

    @Test
    fun hacksNeedTheRightCartridgeAndTheirNameInTheFile() {
        assertEquals("nds_renegade_platinum", detect("CPUE", "Pokemon Renegade Platinum.nds").profile.id)
        assertEquals("nds_platinum_kaizo", detect("CPUE", "Platinum Kaizo v1.nds").profile.id)
        assertEquals("nds_sacred_gold_storm_silver", detect("IPKE", "Sacred Gold.nds").profile.id)
        assertEquals("nds_sacred_gold_storm_silver", detect("IPGE", "Storm Silver.nds").profile.id)
        assertEquals("nds_blaze_black2_volt_white2_redux", detect("IREO", "Blaze Black 2 Redux.nds").profile.id)
        assertEquals("nds_blaze_black2_volt_white2_redux", detect("IRDO", "Volt White 2 Redux.nds").profile.id)
        assertEquals("a name on the wrong cartridge", "nds_diamond", detect("ADAE", "Renegade Platinum.nds").profile.id)
    }

    @Test
    fun systemsNeverShareProfiles() {
        assertEquals(RomCompatibilityStatus.UNSUPPORTED, detect("ZZZE", "game.nds").status)
        assertEquals(RomCompatibilityStatus.UNSUPPORTED, detect("ZZZE", "Pokemon Emerald.nds").status)
        assertFalse("a GBA file never gets a DS profile", detect("CPUE", "game.gba").profile.system == SystemId.NDS)
    }

    @Test
    fun theSchemaRefusesGbaLayoutsAndMissingGameCodesOnDsProfiles() {
        val valid = File(directory, "nds_platinum.json").readText()
        fun errors(edit: JSONObject.() -> Unit) =
            ProfileSchemaValidator.validateRawProfileJson(JSONObject(valid).apply(edit).toString(), true).errors
        assertTrue(errors {}.isEmpty())
        assertTrue(errors { put("systemId", "ds") }.isNotEmpty())
        assertTrue(errors { put("gameCodes", org.json.JSONArray()) }.isNotEmpty())
        assertTrue(errors { put("gameCodes", org.json.JSONArray(listOf("cpue"))) }.isNotEmpty())
        assertTrue(errors { put("playerPartyOffset", 1234) }.isNotEmpty())
        assertTrue(errors { put("systemId", "gba") }.isNotEmpty())
    }

    // --- data packs ----------------------------------------------------------------------------

    @Test
    fun everyDsProfileResolvesToItsGenerationsPack() {
        assertEquals(13, nds.size)
        for (profile in nds) {
            val expected = if (profile.engine == "Gen 4") Gen4DataPack else Gen5DataPack
            assertEquals(profile.id, expected, GameDataPackRegistry.getForProfile(profile))
        }
    }

    @Test
    fun contentStopsAtTheEndOfEachGeneration() {
        assertEquals("Arceus", Gen4DataPack.getSpecies(493)?.name)
        assertNull(Gen4DataPack.getSpecies(494))
        assertNull(Gen4DataPack.getSpeciesByName("Victini"))
        assertEquals("Genesect", Gen5DataPack.getSpecies(649)?.name)
        assertNull(Gen5DataPack.getSpecies(650))
        assertEquals("Shadow Force", Gen4DataPack.getMove(467)?.name)
        assertNull(Gen4DataPack.getMove(468))
        assertNull(Gen5DataPack.getMove(560))
        assertNull(Gen5DataPack.getMoveByName("Moonblast"))
        assertEquals("Bad Dreams", Gen4DataPack.abilityName(123))
        assertNull(Gen4DataPack.abilityName(124))
        assertEquals("Teravolt", Gen5DataPack.abilityName(164))
        assertNull(Gen5DataPack.abilityName(165))
        assertNull(Gen5DataPack.abilityName(0))
        assertTrue("gems are Gen 5 items", Gen5DataPack.heldItems.values.any { it == "Dragon Gem" })
        assertFalse(Gen4DataPack.heldItems.values.any { it == "Dragon Gem" })
    }

    @Test
    fun everySpeciesMoveAndHeldItemInRangeIsUsable() {
        for ((pack, species, moves) in listOf(Triple(Gen4DataPack, 493, 467), Triple(Gen5DataPack, 649, 559))) {
            for (id in 1..species) {
                val entry = pack.getSpecies(id)!!
                assertEquals(id, entry.id)
                assertTrue(entry.name, entry.name.isNotBlank() && entry.type1 != entry.type2)
                val stats = listOf(entry.baseHP, entry.baseAtk, entry.baseDef, entry.baseSpA, entry.baseSpD, entry.baseSpe)
                assertTrue("${entry.name} $stats", stats.all { it in 1..255 })
            }
            for (id in 1..moves) {
                val move = pack.getMove(id)!!
                assertEquals(id, move.id)
                assertTrue(move.name, move.name.isNotBlank() && move.power in 0..250)
                if (move.category == MoveCategory.STATUS) assertEquals(move.name, 0, move.power)
            }
            assertTrue(pack.heldItems.all { (id, name) -> id > 0 && name.isNotBlank() })
            assertEquals("Leftovers", pack.heldItems[234])
            assertEquals("Life Orb", pack.heldItems[270])
        }
    }

    @Test
    fun laterGenerationChangesArePutBack() {
        for (pack in listOf(Gen4DataPack, Gen5DataPack)) {
            for (id in generateSequence(1) { it + 1 }.takeWhile { pack.getSpecies(it) != null }) {
                val species = pack.getSpecies(id)!!
                assertFalse(species.name, PokemonType.FAIRY in listOf(species.type1, species.type2))
            }
            for (id in generateSequence(1) { it + 1 }.takeWhile { pack.getMove(it) != null }) {
                assertFalse("${pack.getMove(id)}", pack.getMove(id)!!.type == PokemonType.FAIRY)
            }
            assertEquals(95, pack.getMoveByName("Thunderbolt")!!.power)
            assertEquals(140, pack.getMoveByName("Draco Meteor")!!.power)
            assertEquals(MoveCategory.PHYSICAL, pack.getMoveByName("Bite")!!.category)
            assertEquals(0.5, pack.getEffectiveness(PokemonType.GHOST, PokemonType.STEEL), 0.0)
            assertEquals(0.5, pack.getEffectiveness(PokemonType.DARK, PokemonType.STEEL), 0.0)
        }
        assertEquals(PokemonType.NORMAL, Gen4DataPack.getSpeciesByName("Clefable")!!.type1)
        assertEquals(PokemonType.PSYCHIC to null, Gen5DataPack.getSpeciesByName("Gardevoir")!!.let { it.type1 to it.type2 })
        // Tackle: 35 up to Gen 4, 50 in Gen 5.
        assertEquals(35, Gen4DataPack.getMoveByName("Tackle")!!.power)
        assertEquals(50, Gen5DataPack.getMoveByName("Tackle")!!.power)
    }

    // --- formes and hacks ----------------------------------------------------------------------

    @Test
    fun formesResolveByIndexAndAnUnknownFormIsNotTheBaseForm() {
        assertEquals("Rotom", NdsFormes.name(Gen4DataPack, 479, 0))
        assertEquals("Rotom-Wash", NdsFormes.name(Gen4DataPack, 479, 2))
        assertNull(NdsFormes.name(Gen4DataPack, 479, 6))
        assertEquals("Unown", NdsFormes.name(Gen4DataPack, 201, 27))
        assertNull(NdsFormes.name(Gen4DataPack, 445, 1))
        assertNull("not in Gen 4", NdsFormes.name(Gen4DataPack, 646, 1))
        assertEquals(646, NdsFormes.speciesId(Gen5DataPack, "kyurem-black"))
        assertNull(NdsFormes.speciesId(Gen4DataPack, "Kyurem-Black"))
    }

    @Test
    fun onlyTheTwoFairyHacksHaveTheFairyType() {
        assertEquals(
            setOf("nds_renegade_platinum", "nds_blaze_black2_volt_white2_redux"),
            nds.filter { NdsDrayanoOverrides.forProfile(it.id)?.hasFairyType == true }.map { it.id }.toSet()
        )
        assertEquals(
            setOf(
                "nds_renegade_platinum", "nds_platinum_kaizo", "nds_sacred_gold_storm_silver",
                "nds_blaze_black2_volt_white2_redux"
            ),
            nds.filter { NdsDrayanoOverrides.forProfile(it.id) != null }.map { it.id }.toSet()
        )
        assertEquals(listOf(PokemonType.FAIRY, PokemonType.FLYING), NdsDrayanoOverrides.fairyTyping(468))
        assertNull(NdsDrayanoOverrides.fairyTyping(445))
        assertTrue(NdsDrayanoOverrides.fairyMoves.any { it.name == "Moonblast" })
        assertTrue(NdsDrayanoOverrides.fairyMoves.all { it.type == PokemonType.FAIRY && it.power > 0 })
    }
}
