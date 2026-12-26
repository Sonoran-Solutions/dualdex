package com.dualdex.romhack

import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcLimitation
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.CalcSupport
import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.GbaGame
import com.dualdex.pokemon.nextwave.NextWaveHackCatalog
import com.dualdex.pokemon.rowe.RoweDataPack
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.system.SystemId
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RomHackProfileTest {

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull {
                File(it, "app/src/main/assets/profiles").isDirectory &&
                    File(it, "native/include/pokemon_reader.h").isFile
            }
            ?: throw AssertionError("Unable to locate DualDex repository root")

    private fun loadBundledProfiles(): List<RomHackProfile> {
        val profilesDir = File(repositoryRoot(), "app/src/main/assets/profiles")

        return profilesDir.listFiles { file -> file.extension == "json" }
            ?.sortedBy { it.name }
            ?.map { ProfileLoader.parseValidatedProfile(it.readText()) }
            ?: throw AssertionError("No bundled ROM profiles found")
    }

    private fun nativeGameIds(): Map<String, Int> {
        val header = File(repositoryRoot(), "native/include/pokemon_reader.h").readText()
        val enumBody = Regex("""typedef enum\s*\{([\s\S]*?)}\s*GbaGameId\s*;""")
            .find(header)?.groupValues?.get(1)
            ?: throw AssertionError("Unable to locate native GbaGameId enum")
        val entryPattern = Regex("""^\s*(GAME_[A-Z0-9_]+)(?:\s*=\s*(\d+))?\s*,?\s*(?://.*)?$""")
        var nextId = 0

        return enumBody.lineSequence().mapNotNull { line ->
            if (!line.trimStart().startsWith("GAME_")) return@mapNotNull null
            val match = entryPattern.matchEntire(line)
                ?: throw AssertionError("Unable to parse native GbaGameId entry: $line")
            val id = match.groupValues[2].toIntOrNull() ?: nextId
            nextId = id + 1
            match.groupValues[1] to id
        }.toMap()
    }

    private fun assertNativeGameId(profile: RomHackProfile, expected: GbaGame, nativeIds: Map<String, Int>) {
        val nativeId = nativeIds.getValue("GAME_${expected.name}")
        assertEquals("${expected.name} Kotlin/native mapping", nativeId, expected.id)
        assertEquals("${profile.id} profile gameId", nativeId, profile.gameId)
        assertEquals("${profile.id} native layout", expected, GbaGame.fromId(profile.gameId))
    }

    private fun interactiveFlags(profile: RomHackProfile) = mapOf(
        "battleUiVerified" to profile.battleUiVerified,
        "interactiveControlsVerified" to profile.interactiveControlsVerified,
        "commandCursorVerified" to profile.commandCursorVerified,
        "moveCursorVerified" to profile.moveCursorVerified,
        "partyCursorVerified" to profile.partyCursorVerified,
        "moveSelectionVerified" to profile.moveSelectionVerified,
        "partySwitchVerified" to profile.partySwitchVerified,
        "partyActionMenuVerified" to profile.partyActionMenuVerified
    ).filterValues { it }.keys

    @Test
    fun onlyHeartAndSoulEnablesMoveSelectionAndNoProfileSwitchesParty() {
        val profiles = loadBundledProfiles()
        assertTrue(profiles.size > 1)
        // Device evidence: docs/HNS_BATTLE_MOVE_SELECT_EVIDENCE.md (#175). Party switching is unverified.
        val hns = profiles.single { it.id == "heart_and_soul" }
        assertEquals(
            setOf("battleUiVerified", "commandCursorVerified", "moveCursorVerified", "moveSelectionVerified"),
            interactiveFlags(hns)
        )
        assertEquals(listOf("edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"), hns.sha256Hashes)
        val readOnlyBattleUiIds = setOf(
            "vanilla_emerald",
            "vanilla_firered",
            "vanilla_leafgreen",
            "vanilla_ruby",
            "vanilla_sapphire",
            "emerald_legacy",
            "emerald_kaizo",
            "emerald_imperium",
            "emerald_seaglass",
            "pokemon_lazarus",
            "rowe",
            "unbound",
            "radical_red",
            "gs_chronicles",
            "pokemon_odyssey"
        )
        for (id in readOnlyBattleUiIds) {
            assertEquals(
                "$id should unlock read-only battle UI & cursors without moveSelectionVerified",
                setOf("battleUiVerified", "commandCursorVerified", "moveCursorVerified"),
                interactiveFlags(profiles.single { it.id == id })
            )
        }
        profiles.filter { it.id != "heart_and_soul" }.forEach { profile ->
            assertFalse("${profile.id} must not enable moveSelectionVerified", profile.moveSelectionVerified)
            assertFalse("${profile.id} must not enable interactiveControlsVerified", profile.interactiveControlsVerified)
            if (profile.id !in readOnlyBattleUiIds) {
                assertEquals("${profile.id} must stay read-only for battle controls", emptySet<String>(), interactiveFlags(profile))
            }
        }
        profiles.forEach { profile ->
            assertFalse("${profile.id} must not enable party cursor reads", profile.partyCursorVerified)
            assertFalse("${profile.id} must not enable party switching", profile.partySwitchVerified)
            assertFalse("${profile.id} must not enable the party action menu", profile.partyActionMenuVerified)
        }
    }

    @Test
    fun bundledProfilesUseTheNativeGameLayoutIds() {
        val expectedGames = mapOf(
            "vanilla_emerald" to GbaGame.EMERALD,
            "vanilla_firered" to GbaGame.FIRERED,
            "vanilla_leafgreen" to GbaGame.LEAFGREEN,
            "vanilla_ruby" to GbaGame.RUBY,
            "vanilla_sapphire" to GbaGame.SAPPHIRE,
            "ghost_grey" to GbaGame.GHOST_GREY,
            "radical_red" to GbaGame.RADICAL_RED,
            "heart_and_soul" to GbaGame.HEART_AND_SOUL,
            "unbound" to GbaGame.UNBOUND,
        )
        val activeCustomNativeIds = mapOf(
            "rowe" to "GAME_ROWE_2_1_9_1",
            "emerald_legacy" to "GAME_EMERALD_LEGACY",
            "emerald_kaizo" to "GAME_EMERALD_KAIZO",
            "emerald_imperium" to "GAME_EMERALD_IMPERIUM",
            "emerald_seaglass" to "GAME_EMERALD_SEAGLASS",
            "pokemon_lazarus" to "GAME_POKEMON_LAZARUS",
            "gs_chronicles" to "GAME_GS_CHRONICLES",
            "pokemon_odyssey" to "GAME_POKEMON_ODYSSEY"
        )
        // Hacks with no verified memory layout select no native layout at all (GAME_UNKNOWN).
        val unverifiedScaffolds = NextWaveHackCatalog.hacks.map { it.profileId }.toSet()
        // DS profiles have no GBA layout ID; ndsProfilesDeclareTheirSystemGameCodesAndNothingVerified covers them.
        val profiles = loadBundledProfiles().filter { it.system != SystemId.NDS }
        val nativeIds = nativeGameIds()

        val reservedWave2NativeIds = emptyMap<String, Int>()
        assertEquals(
            GbaGame.values().map { "GAME_${it.name}" }.toSet() + activeCustomNativeIds.values + reservedWave2NativeIds.keys,
            nativeIds.keys
        )
        assertEquals(10, nativeIds.getValue("GAME_ROWE_2_1_9_1"))
        assertEquals(11, nativeIds.getValue("GAME_EMERALD_LEGACY"))
        assertEquals(12, nativeIds.getValue("GAME_EMERALD_KAIZO"))
        reservedWave2NativeIds.forEach { (symbol, expectedId) ->
            assertEquals("Pre-allocated Wave 2 native ID $symbol", expectedId, nativeIds.getValue(symbol))
        }
        GbaGame.values().forEach { game ->
            assertEquals("${game.name} Kotlin/native mapping", nativeIds.getValue("GAME_${game.name}"), game.id)
        }
        // Game Boy profiles have no layout in the GBA reader, so they must keep GAME_UNKNOWN (0).
        val (gameBoyProfiles, gbaProfiles) = profiles.partition { it.system != SystemId.GBA }
        assertEquals(9, gameBoyProfiles.size)
        gameBoyProfiles.forEach { assertEquals("${it.id} profile gameId", 0, it.gameId) }
        assertEquals(expectedGames.keys + activeCustomNativeIds.keys + unverifiedScaffolds, gbaProfiles.map { it.id }.toSet())
        gbaProfiles.forEach { profile ->
            val customNative = activeCustomNativeIds[profile.id]
            if (profile.id in unverifiedScaffolds) {
                assertEquals("${profile.id} must claim no native layout", 0, profile.gameId)
            } else if (customNative != null) {
                assertEquals("${profile.id} profile gameId", nativeIds.getValue(customNative), profile.gameId)
            } else {
                assertNativeGameId(profile, expectedGames.getValue(profile.id), nativeIds)
            }
        }
    }

    @Test
    fun unverifiedProfileScaffoldsStayFailClosedAndNeverStealBaseGameRoms() {
        val scaffoldIds = setOf(
            "run_and_bun", "inflamed_red", "inclement_emerald", "firered_rocket_edition", "firered_omega"
        )
        val wave2HackIds = setOf(
            "emerald_legacy",
            "emerald_kaizo",
            "emerald_imperium",
            "emerald_seaglass",
            "pokemon_lazarus",
            "gs_chronicles",
            "pokemon_odyssey"
        )
        val profiles = loadBundledProfiles()
        val scaffolds = profiles.filter { it.id in scaffoldIds }
        assertEquals(scaffoldIds, scaffolds.map { it.id }.toSet())

        for (profile in scaffolds) {
            assertFalse("${profile.id} must have isVerified=false", profile.isVerified)
            assertFalse("${profile.id} must have memoryLayoutVerified=false", profile.memoryLayoutVerified)
            assertFalse("${profile.id} must have battleStateReadVerified=false", profile.battleStateReadVerified)
            assertTrue("${profile.id} must have empty sha256Hashes", profile.sha256Hashes.isEmpty())
            assertEquals("${profile.id} must have gameId=0", 0, profile.gameId)
            val expectedPack = if (profile.engine == "Vanilla") "gen3_vanilla" else "modern"
            assertEquals("${profile.id} data pack", expectedPack, profile.gameDataPackId)
        }

        // Both unverified scaffolds and verified Wave 2 hacks must stay fail-closed on unknown SHA
        // (filename/header recognition only) and never declare bare BPRE/BPEE in headerTitles.
        val unverifiedOrHackTargets = profiles.filter { it.id in (scaffoldIds + wave2HackIds) }
        assertEquals(scaffoldIds + wave2HackIds, unverifiedOrHackTargets.map { it.id }.toSet())
        for (profile in unverifiedOrHackTargets) {
            assertTrue(
                "${profile.id} must never list bare BPRE/BPEE in headerTitles",
                profile.headerTitles.none { it.equals("BPRE", ignoreCase = true) || it.equals("BPEE", ignoreCase = true) }
            )

            val recognizedByFilename = RomHackDetector.detectCompatibilityFromBytes(
                headerBytes = gbaHeader("POKEMON EMER", "BPEE"),
                sha256 = unknownSha,
                profiles = profiles,
                fileName = "${profile.name}.gba",
                romLength = unboundLength
            )
            assertEquals(profile.id, recognizedByFilename.profile.id)
            assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, recognizedByFilename.status)
            assertFalse(recognizedByFilename.isVerified)
            assertFalse(recognizedByFilename.mayReadLiveMemory)
            assertFalse(RuntimeRomTrust.from(recognizedByFilename, unknownSha).mayReadLiveMemory)
        }

        // Generic BPRE/BPEE headers with unknown filename must never match any scaffold or Wave 2 hack.
        for ((title, code) in listOf("POKEMON FIRE" to "BPRE", "POKEMON EMER" to "BPEE", "UNKNOWN HACK" to "BPEE")) {
            val generic = RomHackDetector.detectCompatibilityFromBytes(
                headerBytes = gbaHeader(title, code),
                sha256 = unknownSha,
                profiles = profiles,
                fileName = "unknown_hack.gba",
                romLength = unboundLength
            )
            assertFalse(generic.profile.id in (scaffoldIds + wave2HackIds))
            assertFalse(generic.mayReadLiveMemory)
        }
    }

    @Test
    fun staleProfileIdsAreCaughtBeforeTheyCanChooseAnotherNativeLayout() {
        val staleRadicalRed = ProfileLoader.parseProfile(
            radicalRedJson.replace("\"gameId\": 7", "\"gameId\": 5")
        )
        val staleHeartAndSoul = ProfileLoader.parseProfile(
            heartAndSoulJson.replace("\"gameId\": 8", "\"gameId\": 1")
        )
        val nativeIds = nativeGameIds()

        assertEquals(GbaGame.SAPPHIRE, GbaGame.fromId(staleRadicalRed.gameId))
        assertEquals(GbaGame.EMERALD, GbaGame.fromId(staleHeartAndSoul.gameId))
        assertThrows(AssertionError::class.java) {
            assertNativeGameId(staleRadicalRed, GbaGame.RADICAL_RED, nativeIds)
        }
        assertThrows(AssertionError::class.java) {
            assertNativeGameId(staleHeartAndSoul, GbaGame.HEART_AND_SOUL, nativeIds)
        }
    }

    private val ghostGreyJson = """
        {
          "id": "ghost_grey",
          "name": "Pokemon Ghost Grey",
          "baseGame": "FireRed",
          "gameId": 6,
          "developer": "JoeyZeed",
          "engine": "HexManiacAdvance",
          "hasEvs": false,
          "hasIvs": false,
          "hasPhysSpecSplit": true,
          "steelResistsGhostDark": true,
          "cfruOffsets": false,
          "playerPartyOffset": 33702532,
          "enemyPartyOffset": 33701932,
          "docsUrl": null,
          "headerTitles": ["GHOSTGREY", "POKEMONGHOST"],
          "sha256Hashes": ["abcdef1234567890"],
          "customSpecies": {
            "500": { "name": "Lichtoise", "type1": "Water", "type2": "Ghost", "hp": 79, "atk": 63, "def": 100, "spa": 85, "spd": 105, "spe": 78 }
          }
        }
    """.trimIndent()

    private val radicalRedJson = """
        {
          "id": "radical_red",
          "name": "Pokemon Radical Red",
          "baseGame": "FireRed",
          "gameId": 7,
          "engine": "CFRU",
          "hasEvs": true,
          "hasIvs": true,
          "hasPhysSpecSplit": true,
          "steelResistsGhostDark": false,
          "cfruOffsets": true,
          "docsUrl": "https://dex.radicalred.net",
          "headerTitles": ["RADICALRED"]
        }
    """.trimIndent()

    private val unboundJson = """
        {
          "id": "unbound",
          "name": "Pokemon Unbound",
          "baseGame": "FireRed",
          "gameId": 9,
          "developer": "Skeli789",
          "engine": "CFRU",
          "hasEvs": true,
          "hasIvs": true,
          "hasPhysSpecSplit": true,
          "steelResistsGhostDark": false,
          "cfruOffsets": true,
          "playerPartyOffset": 33702532,
          "enemyPartyOffset": 33701932,
          "docsUrl": "https://pokemonunboundpokedex.com/borrius/",
          "headerTitles": ["UNBOUND", "POKEMON UNBOUND"],
          "sha256Hashes": []
        }
    """.trimIndent()

    @Test
    fun testParseGhostGreyProfile() {
        val profile = ProfileLoader.parseProfile(ghostGreyJson)
        assertEquals("ghost_grey", profile.id)
        assertEquals("Pokemon Ghost Grey", profile.name)
        assertEquals("FireRed", profile.baseGame)
        assertEquals(6, profile.gameId)
        assertFalse(profile.hasEvs)
        assertFalse(profile.hasIvs)
        assertTrue(profile.hasPhysSpecSplit)
        assertTrue(profile.steelResistsGhostDark)
        assertFalse(profile.cfruOffsets)

        assertTrue(profile.customSpecies.containsKey(500))
        val lichtoise = profile.customSpecies[500]!!
        assertEquals("Lichtoise", lichtoise.name)
        assertEquals("Water", lichtoise.type1)
        assertEquals("Ghost", lichtoise.type2)
        assertEquals(79, lichtoise.hp)
    }

    @Test
    fun testParseRadicalRedProfile() {
        val profile = ProfileLoader.parseProfile(radicalRedJson)
        assertEquals("radical_red", profile.id)
        assertEquals("CFRU", profile.engine)
        assertTrue(profile.hasEvs)
        assertTrue(profile.hasIvs)
        assertTrue(profile.cfruOffsets)
        assertEquals(7, profile.gameId)
        assertEquals("https://dex.radicalred.net", profile.docsUrl)
    }

    @Test
    fun testParseUnboundProfile() {
        val profile = ProfileLoader.parseProfile(unboundJson)
        assertEquals("unbound", profile.id)
        assertEquals("Pokemon Unbound", profile.name)
        assertEquals("FireRed", profile.baseGame)
        assertEquals(9, profile.gameId)
        assertEquals("CFRU", profile.engine)
        assertTrue(profile.hasEvs)
        assertTrue(profile.hasIvs)
        assertTrue(profile.hasPhysSpecSplit)
        assertFalse(profile.steelResistsGhostDark)
        assertTrue(profile.cfruOffsets)
        assertEquals(33702532L, profile.playerPartyOffset)
        assertEquals(33701932L, profile.enemyPartyOffset)
        assertEquals("https://pokemonunboundpokedex.com/borrius/", profile.docsUrl)
        assertEquals(listOf("UNBOUND", "POKEMON UNBOUND"), profile.headerTitles)
    }

    private val heartAndSoulJson = """
        {
          "id": "heart_and_soul",
          "name": "Pokemon Heart & Soul",
          "baseGame": "Emerald",
          "gameId": 8,
          "developer": "Lil Dill / PokemonHnS-Development",
          "engine": "pokeemerald-expansion",
          "hasEvs": true,
          "hasIvs": true,
          "hasPhysSpecSplit": true,
          "steelResistsGhostDark": false,
          "cfruOffsets": false,
          "playerPartyOffset": 33703148,
          "enemyPartyOffset": 33703748,
          "docsUrl": "https://pokemonhns-development.github.io/pokehns-expansion-documentation/",
          "headerTitles": ["HEARTSOUL", "HNS", "POKEHNS"]
        }
    """.trimIndent()

    @Test
    fun testParseHeartAndSoulProfile() {
        val profile = ProfileLoader.parseProfile(heartAndSoulJson)
        assertEquals("heart_and_soul", profile.id)
        assertEquals("Pokemon Heart & Soul", profile.name)
        assertEquals("Emerald", profile.baseGame)
        assertEquals(8, profile.gameId)
        assertTrue(profile.hasEvs)
        assertTrue(profile.hasIvs)
        assertTrue(profile.hasPhysSpecSplit)
        assertFalse(profile.steelResistsGhostDark)
        assertEquals("pokeemerald-expansion", profile.engine)
        assertEquals("https://pokemonhns-development.github.io/pokehns-expansion-documentation/", profile.docsUrl)
    }

    @Test
    fun testRomHackDetectorByHeaderTitle() {
        val profiles = listOf(
            ProfileLoader.parseProfile(ghostGreyJson),
            ProfileLoader.parseProfile(radicalRedJson),
            ProfileLoader.parseProfile(unboundJson),
            RomHackProfile.DEFAULT_FIRERED
        )

        // Mock Ghost Grey header (offset 160: "GHOSTGREY\u0000\u0000\u0000")
        val ghostGreyHeader = ByteArray(192)
        val ggBytes = "GHOSTGREY".toByteArray(Charsets.US_ASCII)
        System.arraycopy(ggBytes, 0, ghostGreyHeader, 160, ggBytes.size)

        val detectedGG = RomHackDetector.detectProfileFromBytes(ghostGreyHeader, profiles = profiles)
        assertEquals("ghost_grey", detectedGG.id)

        // Mock Radical Red header (offset 160: "RADICALRED\u0000\u0000")
        val radRedHeader = ByteArray(192)
        val rrBytes = "RADICALRED".toByteArray(Charsets.US_ASCII)
        System.arraycopy(rrBytes, 0, radRedHeader, 160, rrBytes.size)

        val detectedRR = RomHackDetector.detectProfileFromBytes(radRedHeader, profiles = profiles)
        assertEquals("radical_red", detectedRR.id)

        // Retail-size vanilla FireRed header (offset 160: "POKEMON FIRE"). Unbound ships this same
        // header, so it is covered by the real-shape tests below rather than an invented title.
        val fireRedHeader = ByteArray(192)
        val frBytes = "POKEMON FIRE".toByteArray(Charsets.US_ASCII)
        System.arraycopy(frBytes, 0, fireRedHeader, 160, frBytes.size)

        val detectedFR = RomHackDetector.detectProfileFromBytes(
            fireRedHeader, profiles = profiles, romLength = RomHackDetector.RETAIL_ROM_SIZE
        )
        assertEquals("vanilla_firered", detectedFR.id)
    }

    @Test
    fun bundledProfilesClaimingVerificationCarryAnExactHash() {
        val profiles = loadBundledProfiles()
        assertTrue(profiles.size > 1)
        profiles.forEach { p ->
            if (p.isVerified || p.memoryLayoutVerified) {
                assertTrue("${p.id} claims verification flags without a sha256 hash", p.sha256Hashes.isNotEmpty())
            }
        }
    }

    @Test
    fun bundledUnboundProfileSelectsTheExactRomDataPack() {
        val unbound = loadBundledProfiles().single { it.id == "unbound" }
        assertSame(UnboundDataPack, GameDataPackRegistry.getForProfile(unbound, unboundSha))
    }

    // Real Unbound shape (docs/UNBOUND_RELEASE_EVIDENCE.md): FireRed header and code, 32 MiB.
    private val unboundSha = "7aa25bbf568f7cfcf6ee1cf2e9e6ff637350b3d0705c2375cabb6baa7d9739f7"
    private val unknownSha = "0".repeat(64)
    private val unboundLength = 33_554_432L

    private fun gbaHeader(title: String, code: String) = ByteArray(192).also {
        title.toByteArray(Charsets.US_ASCII).copyInto(it, 160)
        code.toByteArray(Charsets.US_ASCII).copyInto(it, 172)
    }

    private fun assertNoVanillaTrust(result: RomCompatibility) {
        assertFalse(result.profile.id.startsWith("vanilla_"))
        assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, result.status)
        assertFalse(result.isVerified)
        assertFalse(result.mayReadLiveMemory)
        val trust = RuntimeRomTrust.from(result, result.sha256)
        assertFalse(trust.mayReadLiveMemory)
        val capability = CalcCapabilityPolicy.capabilityFor(result.profile)
        if (result.profile.id == "unbound") {
            assertEquals(CalcRuleset.UNBOUND_CFRU, capability?.ruleset)
            assertEquals(CalcSupport.ESTIMATED, capability?.ceiling)
            assertFalse(
                "unverified Unbound ROM must never satisfy exact calculator verification",
                CalcCapabilityPolicy.isExactRuntimeVerified(result.profile, trust)
            )
        } else {
            assertNull("no calculator row, in particular not VANILLA_GEN3", capability)
        }
    }

    @Test
    fun bundledGhostGreyClaimsNoGameCodeAndIsNeverSelectedByOne() {
        val profiles = loadBundledProfiles()
        val ghostGrey = profiles.single { it.id == "ghost_grey" }
        assertEquals(listOf("GHOSTGREY", "POKEMONGHOST"), ghostGrey.headerTitles)
        assertTrue(ghostGrey.sha256Hashes.isEmpty())

        for (order in listOf(profiles, listOf(ghostGrey) + (profiles - ghostGrey))) {
            // Every FireRed-based hack ships as BPRE, so an unknown one must not become Ghost Grey.
            for (title in listOf("POKEMON FIRE", "SOME HACK", "BPRE", "")) {
                for (name in listOf("BPRE.gba", "rom.gba", "")) {
                    val expanded = RomHackDetector.detectCompatibilityFromBytes(
                        gbaHeader(title, "BPRE"), unknownSha, order, name, 2 * RomHackDetector.RETAIL_ROM_SIZE
                    )
                    assertNoVanillaTrust(expanded)
                    assertNull("$title / $name", expanded.detectedProfile)

                    val retailSize = RomHackDetector.detectCompatibilityFromBytes(
                        gbaHeader(title, "BPRE"), unknownSha, order, name, RomHackDetector.RETAIL_ROM_SIZE
                    )
                    assertEquals("$title / $name", "vanilla_firered", retailSize.profile.id)
                    assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, retailSize.status)
                    assertFalse(retailSize.mayReadLiveMemory)
                }
            }
            // Its own names still identify it, without granting trust.
            for ((title, name, method) in listOf(
                Triple("GHOSTGREY", "", ProfileMatchMethod.HEADER_TITLE),
                Triple("POKEMONGHOST", "", ProfileMatchMethod.HEADER_TITLE),
                Triple("POKEMON FIRE", "Pokemon Ghost Grey v1.gba", ProfileMatchMethod.FILENAME_KEYWORD)
            )) {
                val named = RomHackDetector.detectCompatibilityFromBytes(
                    gbaHeader(title, "BPRE"), unknownSha, order, name, RomHackDetector.RETAIL_ROM_SIZE
                )
                assertEquals("ghost_grey", named.profile.id)
                assertEquals(method, named.matchMethod)
                assertNoVanillaTrust(named)
            }
        }
    }

    @Test
    fun exactUnboundHashVerifiesRegardlessOfFilenameCaseOrKnownLength() {
        val profiles = loadBundledProfiles()
        assertEquals(listOf(unboundSha), profiles.single { it.id == "unbound" }.sha256Hashes)
        for (sha in listOf(unboundSha, unboundSha.uppercase())) {
            for (name in listOf("rom.gba", "Pokemon Unbound.gba", "Pokemon FireRed.gba", "")) {
                for (length in listOf(unboundLength, null)) {
                    val result = RomHackDetector.detectCompatibilityFromBytes(
                        gbaHeader("POKEMON FIRE", "BPRE"), sha, profiles, name, length
                    )
                    assertEquals("unbound", result.profile.id)
                    assertEquals(RomCompatibilityStatus.VERIFIED, result.status)
                    assertEquals(ProfileMatchMethod.EXACT_SHA256, result.matchMethod)
                    assertTrue(result.mayReadLiveMemory)
                    val trust = RuntimeRomTrust.from(result, sha)
                    assertTrue(trust.mayReadLiveMemory)
                    assertTrue("Unbound live battle reads verified across 2 jittered boots", trust.mayReadBattleState)
                    assertSame(UnboundDataPack, GameDataPackRegistry.getForProfile(result.profile, sha))
                    val capability = CalcCapabilityPolicy.capabilityFor(result.profile)
                    assertNotNull(capability)
                    assertEquals(CalcRuleset.UNBOUND_CFRU, capability?.ruleset)
                    assertEquals(CalcSupport.ESTIMATED, capability?.ceiling)
                    assertTrue(CalcLimitation.UNBOUND_CFRU_SOURCE_APPROXIMATE in capability!!.alwaysLimitations)
                    assertTrue(CalcCapabilityPolicy.isExactRuntimeVerified(result.profile, trust))
                    assertTrue(result.profile.battleUiVerified)
                    assertTrue(result.profile.commandCursorVerified)
                    assertTrue(result.profile.moveCursorVerified)
                    assertFalse(result.profile.moveSelectionVerified)
                    assertFalse(result.profile.interactiveControlsVerified)
                }
            }
        }
    }

    @Test
    fun oneCharacterDifferentUnboundHashNeverInheritsTrustFromFilename() {
        val sha = unboundSha.dropLast(1) + "0"
        val profiles = loadBundledProfiles()
        assertTrue(profiles.none { p -> p.sha256Hashes.any { it.equals(sha, ignoreCase = true) } })
        for (length in listOf(unboundLength, null)) {
            val result = RomHackDetector.detectCompatibilityFromBytes(
                gbaHeader("POKEMON FIRE", "BPRE"), sha, profiles, "Pokemon Unbound.gba", length
            )
            assertEquals("unbound", result.profile.id)
            assertEquals(ProfileMatchMethod.FILENAME_KEYWORD, result.matchMethod)
            assertNoVanillaTrust(result)
            val pack = GameDataPackRegistry.getForProfile(result.profile, sha)
            assertFalse(pack.allowGlobalFallback)
            assertNull(pack.getSpecies(277))
        }
    }

    @Test
    fun expandedFireRedHeaderWithUnknownHashIsAFireRedBasedHackNotVanilla() {
        val profiles = loadBundledProfiles()
        assertTrue(profiles.none { unknownSha in it.sha256Hashes })
        for (name in listOf("rom.gba", "Pokemon FireRed.gba", "")) {
            val result = RomHackDetector.detectCompatibilityFromBytes(
                gbaHeader("POKEMON FIRE", "BPRE"), unknownSha, profiles, name, unboundLength
            )
            assertNoVanillaTrust(result)
            assertTrue(name, RomHackProfile.isUnsupportedPlaceholder(result.profile))
            assertNull(result.detectedProfile)
            assertEquals(ProfileMatchMethod.BASE_GAME_FALLBACK, result.matchMethod)
            assertTrue(result.reason, result.reason.contains("FireRed-based hack"))
        }
        // Unknown length is not retail size, and the Emerald base game is gated the same way.
        assertNoVanillaTrust(
            RomHackDetector.detectCompatibilityFromBytes(gbaHeader("POKEMON FIRE", "BPRE"), unknownSha, profiles, "rom.gba")
        )
        assertNoVanillaTrust(
            RomHackDetector.detectCompatibilityFromBytes(gbaHeader("POKEMON EMER", "BPEE"), unknownSha, profiles, "rom.gba", unboundLength)
        )
    }

    @Test
    fun unboundFilenameSelectsTheUnboundProfileUnverified() {
        val result = RomHackDetector.detectCompatibilityFromBytes(
            gbaHeader("POKEMON FIRE", "BPRE"), unknownSha, loadBundledProfiles(), "Pokemon Unbound v2.1.1.1.gba", unboundLength
        )
        assertEquals("unbound", result.profile.id)
        assertEquals(ProfileMatchMethod.FILENAME_KEYWORD, result.matchMethod)
        assertNoVanillaTrust(result)
    }

    @Test
    fun retailSizeFireRedHeaderAndExactHashKeepTheirVanillaResults() {
        val profiles = loadBundledProfiles()
        val header = gbaHeader("POKEMON FIRE", "BPRE")
        val recognized = RomHackDetector.detectCompatibilityFromBytes(
            header, unknownSha, profiles, "rom.gba", RomHackDetector.RETAIL_ROM_SIZE
        )
        assertEquals("vanilla_firered", recognized.profile.id)
        assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, recognized.status)
        assertEquals(ProfileMatchMethod.HEADER_TITLE, recognized.matchMethod)
        assertFalse(recognized.mayReadLiveMemory)

        // The size gate never touches step 1: an exact hash is VERIFIED even with no known length.
        val exactSha = profiles.single { it.id == "vanilla_firered" }.sha256Hashes.first()
        for (length in listOf(RomHackDetector.RETAIL_ROM_SIZE, null)) {
            val exact = RomHackDetector.detectCompatibilityFromBytes(header, exactSha, profiles, "rom.gba", length)
            assertEquals("vanilla_firered", exact.profile.id)
            assertEquals(RomCompatibilityStatus.VERIFIED, exact.status)
            assertTrue(exact.mayReadLiveMemory)
        }
    }

    @Test
    fun testRomHackDetectorBySha256() {
        val profiles = listOf(
            ProfileLoader.parseProfile(ghostGreyJson),
            RomHackProfile.DEFAULT_FIRERED
        )

        val dummyHeader = ByteArray(192)
        val detected = RomHackDetector.detectProfileFromBytes(dummyHeader, sha256 = "abcdef1234567890", profiles = profiles)
        assertEquals("ghost_grey", detected.id)
    }

    @Test
    fun exactRoweHashVerifiesAndNeverStealsEmeraldOrOtherHashes() {
        val profiles = loadBundledProfiles()
        val rowe = profiles.single { it.id == "rowe" }
        assertEquals("Pokemon R.O.W.E. v2.1.9.1", rowe.name)
        assertEquals("Emerald", rowe.baseGame)
        assertEquals("pokeemerald-expansion", rowe.engine)
        assertEquals(10, rowe.gameId)
        assertEquals(listOf(RoweDataPack.ROM_SHA256), rowe.sha256Hashes)
        assertTrue("rowe must never match bare header titles", rowe.headerTitles.isEmpty())
        assertTrue(rowe.hasPhysSpecSplit)
        assertFalse(rowe.steelResistsGhostDark)
        assertTrue(rowe.isVerified)
        assertTrue(rowe.memoryLayoutVerified)
        assertTrue(rowe.battleStateReadVerified)
        assertTrue(rowe.battleUiVerified)
        assertTrue(rowe.commandCursorVerified)
        assertTrue(rowe.moveCursorVerified)
        assertFalse(rowe.moveSelectionVerified)
        assertFalse(rowe.interactiveControlsVerified)
        assertEquals(RoweDataPack.id, rowe.gameDataPackId)

        for (sha in listOf(RoweDataPack.ROM_SHA256, RoweDataPack.ROM_SHA256.uppercase())) {
            for (name in listOf("rom.gba", "Pokemon Emerald.gba", "ROWE_2.1.9.1.gba", "")) {
                val result = RomHackDetector.detectCompatibilityFromBytes(
                    gbaHeader("POKEMON EMER", "BPEE"), sha, profiles, name, RoweDataPack.ROM_SIZE_BYTES.toLong()
                )
                assertEquals("rowe", result.profile.id)
                assertEquals(RomCompatibilityStatus.VERIFIED, result.status)
                assertEquals(ProfileMatchMethod.EXACT_SHA256, result.matchMethod)
                assertTrue(result.mayReadLiveMemory)
                val trust = RuntimeRomTrust.from(result, sha)
                assertTrue(trust.mayReadLiveMemory)
                assertTrue("R.O.W.E. live battle reads verified across 2 jittered boots", trust.mayReadBattleState)
                assertSame(RoweDataPack, GameDataPackRegistry.getForProfile(result.profile, sha))
            }
        }

        // Bare Emerald headers with non-matching hashes never verify as R.O.W.E.
        val alteredSha = RoweDataPack.ROM_SHA256.dropLast(1) + "0"
        val nonMatching = RomHackDetector.detectCompatibilityFromBytes(
            gbaHeader("POKEMON EMER", "BPEE"), alteredSha, profiles, "rom.gba", RoweDataPack.ROM_SIZE_BYTES.toLong()
        )
        assertNotEquals("rowe", nonMatching.profile.id)
        assertFalse(nonMatching.mayReadLiveMemory)
        assertFalse(RuntimeRomTrust.from(nonMatching, alteredSha).mayReadLiveMemory)

        // Retail Emerald with unknown hash remains recognized as vanilla_emerald (unverified), never R.O.W.E.
        val retailEmerald = RomHackDetector.detectCompatibilityFromBytes(
            gbaHeader("POKEMON EMER", "BPEE"), unknownSha, profiles, "emerald.gba", RomHackDetector.RETAIL_ROM_SIZE
        )
        assertEquals("vanilla_emerald", retailEmerald.profile.id)
        assertFalse(retailEmerald.mayReadLiveMemory)
    }

    @Test
    fun bundledProfilesPassSchemaVersionCatalogAndBattleReadGuards() {
        val profilesDir = File(repositoryRoot(), "app/src/main/assets/profiles")
        val loaded = ProfileLoader.loadAllProfilesValidated(profilesDir)
        assertTrue("Unexpected profile load failures: ${loaded.failures}", loaded.failures.isEmpty())
        assertEquals(44, loaded.profiles.size)
        loaded.profiles.forEach { profile ->
            assertEquals("${profile.id} schemaVersion", RomHackProfile.CURRENT_SCHEMA_VERSION, profile.schemaVersion)
        }
        assertEquals(ProfileSchemaValidator.ValidationResult.Valid, ProfileSchemaValidator.validateCatalog(loaded.profiles))

        val byId = loaded.profiles.associateBy { it.id }
        for (uiId in listOf(
            "vanilla_emerald", "vanilla_firered", "vanilla_leafgreen", "vanilla_ruby",
            "vanilla_sapphire", "emerald_legacy", "emerald_kaizo",
            "emerald_imperium", "emerald_seaglass", "pokemon_lazarus", "rowe",
            "unbound", "radical_red", "gs_chronicles", "pokemon_odyssey"
        )) {
            val unlocked = byId.getValue(uiId)
            assertTrue("$uiId battleStateReadVerified unlocked", unlocked.battleStateReadVerified)
            assertTrue("$uiId battleUiVerified unlocked", unlocked.battleUiVerified)
            assertTrue("$uiId commandCursorVerified unlocked", unlocked.commandCursorVerified)
            assertTrue("$uiId moveCursorVerified unlocked", unlocked.moveCursorVerified)
            assertFalse("$uiId must keep moveSelectionVerified=false", unlocked.moveSelectionVerified)
            assertFalse("$uiId must keep interactiveControlsVerified=false", unlocked.interactiveControlsVerified)
        }
        assertFalse("ghost_grey must keep battleStateReadVerified=false", byId.getValue("ghost_grey").battleStateReadVerified)
        assertEquals(
            setOf(
                "ghost_grey", "run_and_bun", "inflamed_red", "inclement_emerald", "firered_rocket_edition", "firered_omega",
                "gb_red", "gb_blue", "gb_yellow", "gbc_gold", "gbc_silver", "gbc_crystal",
                "gbc_polished_crystal", "gbc_crystal_clear", "gbc_prism"
            ),
            loaded.profiles.filterNot { it.isVerified || it.system == SystemId.NDS }.map { it.id }.toSet()
        )
    }

    @Test
    fun ndsProfilesDeclareTheirSystemGameCodesAndNothingVerified() {
        val expected = mapOf(
            "nds_diamond" to listOf("ADAE"), "nds_pearl" to listOf("APAE"), "nds_platinum" to listOf("CPUE"),
            "nds_heartgold" to listOf("IPKE"), "nds_soulsilver" to listOf("IPGE"),
            "nds_black" to listOf("IRBO"), "nds_white" to listOf("IRAO"),
            "nds_black2" to listOf("IREO"), "nds_white2" to listOf("IRDO"),
            "nds_renegade_platinum" to listOf("CPUE"), "nds_platinum_kaizo" to listOf("CPUE"),
            "nds_sacred_gold_storm_silver" to listOf("IPKE", "IPGE"),
            "nds_blaze_black2_volt_white2_redux" to listOf("IREO", "IRDO")
        )
        val nds = ProfileLoader.loadAllProfilesValidated(File(repositoryRoot(), "app/src/main/assets/profiles"))
            .profiles.filter { it.system == SystemId.NDS }
        assertEquals(expected, nds.associate { it.id to it.gameCodes })
        nds.forEach { profile ->
            assertFalse(profile.id, profile.isVerified || profile.memoryLayoutVerified)
            assertFalse(profile.id, profile.battleStateReadVerified || profile.battleUiVerified)
            assertTrue(profile.id, profile.sha256Hashes.isEmpty())
            assertEquals("${profile.id} has no GBA layout", 0, profile.gameId)
            assertEquals(profile.id, 0L, profile.playerPartyOffset + profile.enemyPartyOffset)
        }
    }
}
