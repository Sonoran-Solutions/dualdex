package com.dualdex.romhack

import com.dualdex.system.SystemId
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ProfileSchemaValidatorTest {

    private val validShaA = "a".repeat(64)
    private val validShaB = "b".repeat(64)

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull {
                File(it, "app/src/main/assets/profiles").isDirectory &&
                    File(it, "gamedata/gen3").isDirectory &&
                    File(it, "native/include/pokemon_reader.h").isFile
            }
            ?: throw AssertionError("Unable to locate DualDex repository root")

    private fun baseValidProfile(
        id: String = "test_hack",
        name: String = "Test Hack",
        baseGame: String = "Emerald",
        gameId: Int = 1,
        engine: String = "pokeemerald-expansion",
        sha256Hashes: List<String> = listOf(validShaA),
        isVerified: Boolean = false,
        memoryLayoutVerified: Boolean = false,
        battleStateReadVerified: Boolean = false,
        battleUiVerified: Boolean = false,
        interactiveControlsVerified: Boolean = false,
        commandCursorVerified: Boolean = false,
        moveCursorVerified: Boolean = false,
        partyCursorVerified: Boolean = false,
        moveSelectionVerified: Boolean = false,
        partySwitchVerified: Boolean = false,
        partyActionMenuVerified: Boolean = false,
        playerPartyOffset: Long = 0L,
        enemyPartyOffset: Long = 0L,
        docsUrl: String? = null,
        schemaVersion: Int = RomHackProfile.CURRENT_SCHEMA_VERSION
    ): RomHackProfile = RomHackProfile(
        id = id,
        name = name,
        baseGame = baseGame,
        gameId = gameId,
        engine = engine,
        playerPartyOffset = playerPartyOffset,
        enemyPartyOffset = enemyPartyOffset,
        docsUrl = docsUrl,
        sha256Hashes = sha256Hashes,
        isVerified = isVerified,
        interactiveControlsVerified = interactiveControlsVerified,
        memoryLayoutVerified = memoryLayoutVerified,
        battleStateReadVerified = battleStateReadVerified,
        battleUiVerified = battleUiVerified,
        commandCursorVerified = commandCursorVerified,
        moveCursorVerified = moveCursorVerified,
        partyCursorVerified = partyCursorVerified,
        moveSelectionVerified = moveSelectionVerified,
        partySwitchVerified = partySwitchVerified,
        partyActionMenuVerified = partyActionMenuVerified,
        schemaVersion = schemaVersion
    )

    private fun baseValidJson(
        schemaVersionLine: String? = "\"schemaVersion\": 1,",
        id: String = "test_hack",
        name: String = "Test Hack",
        baseGame: String = "Emerald",
        gameId: Int = 1,
        engine: String = "pokeemerald-expansion",
        sha256HashesJson: String = "[\"$validShaA\"]",
        isVerified: Boolean = false,
        memoryLayoutVerified: Boolean = false,
        battleStateReadVerified: Boolean = false,
        battleUiVerified: Boolean = false,
        interactiveControlsVerified: Boolean = false,
        playerPartyOffset: Long = 0L,
        enemyPartyOffset: Long = 0L,
        docsUrlJson: String = "null"
    ): String = buildString {
        appendLine("{")
        if (schemaVersionLine != null) appendLine("  $schemaVersionLine")
        appendLine("  \"id\": \"$id\",")
        appendLine("  \"name\": \"$name\",")
        appendLine("  \"baseGame\": \"$baseGame\",")
        appendLine("  \"gameId\": $gameId,")
        appendLine("  \"engine\": \"$engine\",")
        appendLine("  \"playerPartyOffset\": $playerPartyOffset,")
        appendLine("  \"enemyPartyOffset\": $enemyPartyOffset,")
        appendLine("  \"docsUrl\": $docsUrlJson,")
        appendLine("  \"headerTitles\": [\"TESTHACK\"],")
        appendLine("  \"sha256Hashes\": $sha256HashesJson,")
        appendLine("  \"isVerified\": $isVerified,")
        appendLine("  \"memoryLayoutVerified\": $memoryLayoutVerified,")
        appendLine("  \"battleStateReadVerified\": $battleStateReadVerified,")
        appendLine("  \"battleUiVerified\": $battleUiVerified,")
        appendLine("  \"interactiveControlsVerified\": $interactiveControlsVerified")
        append("}")
    }

    private fun assertInvalidWithCode(result: ProfileSchemaValidator.ValidationResult, expectedCode: String) {
        assertFalse("Expected validation failure ($expectedCode), but passed", result.isValid)
        val invalid = result as ProfileSchemaValidator.ValidationResult.Invalid
        assertTrue(
            "Expected error code '$expectedCode', got ${invalid.errors.map { it.code }}",
            invalid.errors.any { it.code == expectedCode }
        )
    }

    // ------------------------------------------------------------------
    // Bundled asset catalog & gamedata/gen3/ cross-check
    // ------------------------------------------------------------------

    @Test
    fun allBundledProfilesPassStrictValidationWithSchemaVersion1AndNoCollisions() {
        val root = repositoryRoot()
        val profilesDir = File(root, "app/src/main/assets/profiles")
        val jsonFiles = profilesDir.listFiles { file -> file.isFile && file.extension == "json" }
            ?.sortedBy { it.name }
            ?: throw AssertionError("Profiles directory not found")

        assertEquals(44, jsonFiles.size)

        for (file in jsonFiles) {
            val rawJson = file.readText()
            val rawResult = ProfileSchemaValidator.validateRawProfileJson(rawJson, requireSchemaVersion = true)
            assertTrue("${file.name} failed raw validation: ${rawResult.errors}", rawResult.isValid)

            val parsed = ProfileLoader.parseValidatedProfile(rawJson)
            assertEquals("${file.name} must declare schemaVersion 1", 1, parsed.schemaVersion)
            assertEquals("${file.name} stem must match id", file.nameWithoutExtension, parsed.id)

            val modelResult = ProfileSchemaValidator.validateProfile(parsed, rawJson, requireSchemaVersion = true)
            assertTrue("${file.name} failed model validation: ${modelResult.errors}", modelResult.isValid)
        }

        val catalogLoad = ProfileLoader.loadAllProfilesValidated(profilesDir)
        assertTrue("Catalog load failures: ${catalogLoad.failures}", catalogLoad.failures.isEmpty())
        assertEquals(44, catalogLoad.profiles.size)
        assertEquals(44, catalogLoad.profiles.map { it.id }.toSet().size)

        assertEquals(
            mapOf(SystemId.GBA to 22, SystemId.GB to 3, SystemId.GBC to 6, SystemId.NDS to 13),
            catalogLoad.profiles.groupingBy { it.system }.eachCount()
        )
        val allHashes = catalogLoad.profiles.flatMap { it.sha256Hashes }
        assertEquals(allHashes.size, allHashes.toSet().size)

        assertEquals(
            ProfileSchemaValidator.ValidationResult.Valid,
            ProfileSchemaValidator.validateCatalog(catalogLoad.profiles)
        )
    }

    @Test
    fun bundledProfilesKeepBattleStateReadGuardAndMatchGamedataGen3Configs() {
        val root = repositoryRoot()
        val profiles = ProfileLoader.loadAllProfiles(File(root, "app/src/main/assets/profiles"))
        val byId = profiles.associateBy { it.id }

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

        val nativeIds = parseNativeGameIds(File(root, "native/include/pokemon_reader.h"))
        val gamedataDir = File(root, "gamedata/gen3")
        val gdConfigs = gamedataDir.listFiles { f -> f.isFile && f.extension == "json" }
            ?.associate { file ->
                val obj = JSONObject(file.readText())
                obj.getString("id") to obj
            }
            ?: throw AssertionError("Unable to load gamedata/gen3/*.json")

        val gdByNumericGameId = gdConfigs.values.associateBy { cfg ->
            nativeIds.getValue(cfg.getString("gameId"))
        }

        for (profile in profiles) {
            if (profile.gameId == 0) {
                assertFalse("${profile.id} scaffold must have isVerified=false", profile.isVerified)
                assertFalse("${profile.id} scaffold must have memoryLayoutVerified=false", profile.memoryLayoutVerified)
                continue
            }

            val gdCfg = gdByNumericGameId[profile.gameId]
                ?: throw AssertionError("${profile.id} (gameId=${profile.gameId}) has no matching gamedata/gen3 config")

            val hashes = gdCfg.getJSONObject("signature").getJSONArray("sha256")
            assertEquals(
                "${profile.id} hashes vs gamedata",
                (0 until hashes.length()).map { hashes.getString(it) }.sorted(),
                profile.sha256Hashes.sorted()
            )
            val resolvedFields = resolveGamedataFields(gdConfigs, gdCfg.getString("id"))
            val expectedPlayerOffset = extractGamedataPartyAddress(resolvedFields, "player")
            val expectedEnemyOffset = extractGamedataPartyAddress(resolvedFields, "enemy")

            assertEquals("${profile.id} playerPartyOffset vs gamedata/${gdCfg.getString("id")}", expectedPlayerOffset, profile.playerPartyOffset)
            assertEquals("${profile.id} enemyPartyOffset vs gamedata/${gdCfg.getString("id")}", expectedEnemyOffset, profile.enemyPartyOffset)

            extractGamedataBool(resolvedFields["has_evs"])?.let { expectedEvs ->
                assertEquals("${profile.id} hasEvs vs gamedata", expectedEvs, profile.hasEvs)
            }
            extractGamedataBool(resolvedFields["has_ivs"])?.let { expectedIvs ->
                assertEquals("${profile.id} hasIvs vs gamedata", expectedIvs, profile.hasIvs)
            }
        }
    }

    // ------------------------------------------------------------------
    // Schema version & identity checks
    // ------------------------------------------------------------------

    @Test
    fun rejectsMissingAndUnsupportedSchemaVersions() {
        val missingJson = baseValidJson(schemaVersionLine = null)
        assertInvalidWithCode(
            ProfileSchemaValidator.validateRawProfileJson(missingJson, requireSchemaVersion = true),
            "MISSING_SCHEMA_VERSION"
        )

        val futureJson = baseValidJson(schemaVersionLine = "\"schemaVersion\": 99,")
        assertInvalidWithCode(
            ProfileSchemaValidator.validateRawProfileJson(futureJson, requireSchemaVersion = true),
            "UNSUPPORTED_SCHEMA_VERSION"
        )

        val zeroJson = baseValidJson(schemaVersionLine = "\"schemaVersion\": 0,")
        assertInvalidWithCode(
            ProfileSchemaValidator.validateRawProfileJson(zeroJson, requireSchemaVersion = true),
            "UNSUPPORTED_SCHEMA_VERSION"
        )

        val stringVersionJson = baseValidJson(schemaVersionLine = "\"schemaVersion\": \"1\",")
        assertInvalidWithCode(
            ProfileSchemaValidator.validateRawProfileJson(stringVersionJson, requireSchemaVersion = true),
            "INVALID_SCHEMA_VERSION_TYPE"
        )

        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(schemaVersion = 99)),
            "UNSUPPORTED_SCHEMA_VERSION"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(schemaVersion = 0)),
            "UNSUPPORTED_SCHEMA_VERSION"
        )
    }

    @Test
    fun rejectsBlankIdentityFieldsAndInvalidIdSlugs() {
        assertInvalidWithCode(ProfileSchemaValidator.validateProfile(baseValidProfile(id = "")), "BLANK_ID")
        assertInvalidWithCode(ProfileSchemaValidator.validateProfile(baseValidProfile(id = "   ")), "BLANK_ID")
        assertInvalidWithCode(ProfileSchemaValidator.validateProfile(baseValidProfile(id = "Bad-Slug")), "INVALID_ID_FORMAT")
        assertInvalidWithCode(ProfileSchemaValidator.validateProfile(baseValidProfile(id = "bad slug")), "INVALID_ID_FORMAT")
        assertInvalidWithCode(ProfileSchemaValidator.validateProfile(baseValidProfile(name = " ")), "BLANK_NAME")
        assertInvalidWithCode(ProfileSchemaValidator.validateProfile(baseValidProfile(baseGame = "")), "BLANK_BASE_GAME")
        assertInvalidWithCode(ProfileSchemaValidator.validateProfile(baseValidProfile(engine = "")), "BLANK_ENGINE")
        assertInvalidWithCode(ProfileSchemaValidator.validateProfile(baseValidProfile(gameId = -1)), "NEGATIVE_GAME_ID")
    }

    // ------------------------------------------------------------------
    // Hash integrity checks
    // ------------------------------------------------------------------

    @Test
    fun rejectsMalformedUppercaseAndDuplicateSha256Hashes() {
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(sha256Hashes = listOf("not_a_sha"))),
            "INVALID_SHA256_FORMAT"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(sha256Hashes = listOf("a".repeat(63)))),
            "INVALID_SHA256_FORMAT"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(sha256Hashes = listOf("A".repeat(64)))),
            "INVALID_SHA256_FORMAT"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateRawProfileJson(
                baseValidJson(sha256HashesJson = "[\"${"A".repeat(64)}\"]"),
                requireSchemaVersion = true
            ),
            "INVALID_SHA256_FORMAT"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(sha256Hashes = listOf(validShaA, validShaA))),
            "DUPLICATE_SHA256"
        )
    }

    // ------------------------------------------------------------------
    // Trust & capability invariant checks (fail-closed)
    // ------------------------------------------------------------------

    @Test
    fun aVerifiedNdsProfileLoadsWithoutAGbaLayoutId() {
        val files = File(repositoryRoot(), "app/src/main/assets/profiles")
            .listFiles { file -> file.name.startsWith("nds_") }!!.sortedBy { it.name }
        assertEquals(13, files.size)
        fun verified(file: File, hash: String) = JSONObject(file.readText())
            .put("sha256Hashes", listOf(hash)).put("isVerified", true).put("memoryLayoutVerified", true)
            .put("battleStateReadVerified", true)

        val catalog = files.withIndex().associate { (index, file) ->
            file.name to verified(file, index.toString(16).repeat(64)).toString()
        }
        val loaded = ProfileLoader.loadAllProfilesValidated(catalog)
        assertEquals("$loaded", files.map { it.nameWithoutExtension }.toSet(), loaded.profiles.map { it.id }.toSet())
        assertTrue(loaded.profiles.all { it.memoryLayoutVerified && it.battleStateReadVerified && it.gameId == 0 })

        // Everything else about a verified profile still holds, and a GBA one still needs its layout ID.
        val platinum = files.single { it.name == "nds_platinum.json" }
        fun refused(edit: JSONObject.() -> Unit) {
            val json = verified(platinum, validShaA).apply(edit).toString()
            assertTrue(json, ProfileLoader.loadAllProfilesValidated(mapOf("nds_platinum.json" to json)).profiles.isEmpty())
        }
        refused { put("gameId", 3) }
        refused { put("sha256Hashes", emptyList<String>()) }
        refused { put("isVerified", false) }
        for (system in listOf("gba", "gb", "gbc")) refused { put("systemId", system).put("gameCodes", emptyList<String>()) }
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(gameId = 0, isVerified = true, memoryLayoutVerified = true)),
            "MEMORY_LAYOUT_WITHOUT_GAME_ID"
        )
    }

    @Test
    fun identityOnlyVerificationNeedsAGameIdExceptOnNds() {
        for (system in listOf(SystemId.GBA, SystemId.GB, SystemId.GBC)) {
            val identityOnly = baseValidProfile(gameId = 0, isVerified = true, memoryLayoutVerified = false).copy(system = system)
            val result = ProfileSchemaValidator.validateProfile(identityOnly)
            assertFalse("$system", result.isValid)
            assertEquals(
                "$system", listOf("VERIFIED_WITHOUT_GAME_ID"),
                (result as ProfileSchemaValidator.ValidationResult.Invalid).errors.map { it.code }
            )
            for (allowed in listOf(identityOnly.copy(gameId = 1), identityOnly.copy(isVerified = false))) {
                assertTrue("$system $allowed", ProfileSchemaValidator.validateProfile(allowed).isValid)
            }
        }
        val nds = baseValidProfile(gameId = 0, isVerified = true, memoryLayoutVerified = false)
            .copy(system = SystemId.NDS, gameCodes = listOf("CPUE"))
        assertTrue("${ProfileSchemaValidator.validateProfile(nds)}", ProfileSchemaValidator.validateProfile(nds).isValid)
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(nds.copy(sha256Hashes = emptyList())), "VERIFIED_WITHOUT_HASHES"
        )
    }

    @Test
    fun rejectsImpossibleTrustAndCapabilityFlagCombinations() {
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(isVerified = true, sha256Hashes = emptyList())),
            "VERIFIED_WITHOUT_HASHES"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(isVerified = false, memoryLayoutVerified = true)),
            "MEMORY_LAYOUT_WITHOUT_VERIFIED"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(baseValidProfile(gameId = 0, isVerified = true, memoryLayoutVerified = true)),
            "MEMORY_LAYOUT_WITHOUT_GAME_ID"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(isVerified = true, memoryLayoutVerified = false, battleStateReadVerified = true)
            ),
            "BATTLE_STATE_WITHOUT_MEMORY_LAYOUT"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(
                    isVerified = true,
                    memoryLayoutVerified = true,
                    battleStateReadVerified = false,
                    battleUiVerified = true
                )
            ),
            "BATTLE_UI_WITHOUT_BATTLE_STATE"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(
                    isVerified = true,
                    memoryLayoutVerified = true,
                    battleStateReadVerified = false,
                    battleUiVerified = false,
                    interactiveControlsVerified = true
                )
            ),
            "INTERACTIVE_CONTROLS_WITHOUT_BATTLE_STATE"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(
                    isVerified = true,
                    memoryLayoutVerified = true,
                    battleStateReadVerified = true,
                    battleUiVerified = false,
                    interactiveControlsVerified = true
                )
            ),
            "INTERACTIVE_CONTROLS_WITHOUT_BATTLE_UI"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(
                    isVerified = true,
                    memoryLayoutVerified = true,
                    battleStateReadVerified = true,
                    battleUiVerified = false,
                    commandCursorVerified = true
                )
            ),
            "COMMAND_CURSOR_WITHOUT_BATTLE_UI"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(
                    isVerified = true,
                    memoryLayoutVerified = true,
                    battleStateReadVerified = true,
                    battleUiVerified = false,
                    moveCursorVerified = true
                )
            ),
            "MOVE_CURSOR_WITHOUT_BATTLE_UI"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(
                    isVerified = true,
                    memoryLayoutVerified = true,
                    battleStateReadVerified = true,
                    battleUiVerified = false,
                    partyCursorVerified = true
                )
            ),
            "PARTY_CURSOR_WITHOUT_BATTLE_UI"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(
                    isVerified = true,
                    memoryLayoutVerified = true,
                    battleStateReadVerified = true,
                    battleUiVerified = true,
                    commandCursorVerified = true,
                    moveCursorVerified = false,
                    moveSelectionVerified = true
                )
            ),
            "MOVE_SELECTION_MISSING_PREREQUISITES"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(
                    isVerified = true,
                    memoryLayoutVerified = true,
                    battleStateReadVerified = true,
                    battleUiVerified = true,
                    partyCursorVerified = false,
                    partyActionMenuVerified = true
                )
            ),
            "PARTY_ACTION_MENU_MISSING_PREREQUISITES"
        )
        assertInvalidWithCode(
            ProfileSchemaValidator.validateProfile(
                baseValidProfile(
                    isVerified = true,
                    memoryLayoutVerified = true,
                    battleStateReadVerified = true,
                    battleUiVerified = true,
                    commandCursorVerified = true,
                    partyCursorVerified = true,
                    partyActionMenuVerified = false,
                    partySwitchVerified = true
                )
            ),
            "PARTY_SWITCH_MISSING_PREREQUISITES"
        )
    }

    // ------------------------------------------------------------------
    // Memory offset & URL safety checks
    // ------------------------------------------------------------------

    @Test
    fun acceptsValidGbaAddressBoundsAndRejectsInvalidOffsets() {
        for (validOffset in listOf(0L, 0x02000000L, 0x0203FFFFL, 0x03000000L, 0x03007FFFL, 0x08000000L, 0x09FFFFFFL)) {
            val result = ProfileSchemaValidator.validateProfile(
                baseValidProfile(playerPartyOffset = validOffset, enemyPartyOffset = validOffset)
            )
            assertTrue("Offset 0x${validOffset.toString(16)} should be valid: ${result.errors}", result.isValid)
        }

        for (badOffset in listOf(-1L, 1L, 0x01FFFFFFL, 0x02040000L, 0x02FFFFFFL, 0x03008000L, 0x04000000L, 0x0A000000L)) {
            assertInvalidWithCode(
                ProfileSchemaValidator.validateProfile(baseValidProfile(playerPartyOffset = badOffset)),
                "INVALID_MEMORY_OFFSET"
            )
            assertInvalidWithCode(
                ProfileSchemaValidator.validateProfile(baseValidProfile(enemyPartyOffset = badOffset)),
                "INVALID_MEMORY_OFFSET"
            )
        }
    }

    @Test
    fun enforcesHttpsOnlyDocsUrls() {
        assertTrue(ProfileSchemaValidator.validateProfile(baseValidProfile(docsUrl = null)).isValid)
        assertTrue(ProfileSchemaValidator.validateProfile(baseValidProfile(docsUrl = "https://dex.radicalred.net")).isValid)

        for (unsafeUrl in listOf(
            "http://example.com",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://",
            "https://example.com/has space",
            "ftp://example.com/docs"
        )) {
            assertInvalidWithCode(
                ProfileSchemaValidator.validateProfile(baseValidProfile(docsUrl = unsafeUrl)),
                "INVALID_DOCS_URL"
            )
        }
    }

    // ------------------------------------------------------------------
    // Catalog uniqueness & ProfileLoader fail-closed behavior
    // ------------------------------------------------------------------

    @Test
    fun catalogValidationRejectsDuplicateIdsAndCollidingSha256Hashes() {
        val p1 = baseValidProfile(id = "hack_one", sha256Hashes = listOf(validShaA))
        val p1Duplicate = baseValidProfile(id = "hack_one", sha256Hashes = listOf(validShaB))
        assertInvalidWithCode(
            ProfileSchemaValidator.validateCatalog(listOf(p1, p1Duplicate)),
            "DUPLICATE_PROFILE_ID"
        )

        val p2CollidingHash = baseValidProfile(id = "hack_two", sha256Hashes = listOf(validShaA))
        assertInvalidWithCode(
            ProfileSchemaValidator.validateCatalog(listOf(p1, p2CollidingHash)),
            "COLLIDING_SHA256"
        )
    }

    @Test
    fun profileLoaderRejectsMalformedAndInvalidProfilesWithoutFallingBackToFireRed() {
        val validJson = baseValidJson(id = "valid_hack", sha256HashesJson = "[\"$validShaA\"]")
        val missingVersionJson = baseValidJson(schemaVersionLine = null, id = "no_version", sha256HashesJson = "[]")
        val badFlagsJson = baseValidJson(
            id = "bad_flags",
            sha256HashesJson = "[]",
            isVerified = true,
            memoryLayoutVerified = true
        )
        val badUrlJson = baseValidJson(
            id = "bad_url",
            sha256HashesJson = "[]",
            docsUrlJson = "\"http://insecure.example.com\""
        )
        val malformedJson = "{ not valid json"

        assertThrows(ProfileValidationException::class.java) {
            ProfileLoader.parseValidatedProfile(missingVersionJson)
        }
        assertThrows(ProfileValidationException::class.java) {
            ProfileLoader.parseValidatedProfile(badFlagsJson)
        }

        val catalog = ProfileLoader.loadAllProfilesValidated(
            mapOf(
                "valid_hack.json" to validJson,
                "no_version.json" to missingVersionJson,
                "bad_flags.json" to badFlagsJson,
                "bad_url.json" to badUrlJson,
                "broken.json" to malformedJson
            )
        )

        assertEquals(listOf("valid_hack"), catalog.profiles.map { it.id })
        assertEquals(
            setOf("no_version.json", "bad_flags.json", "bad_url.json", "broken.json"),
            catalog.failures.map { it.source }.toSet()
        )
        assertTrue(catalog.profiles.none { it.id == RomHackProfile.DEFAULT_FIRERED.id })

        // When every entry is invalid, the loader returns emptyList (never FireRed).
        val allInvalid = ProfileLoader.loadAllProfilesValidated(
            mapOf(
                "no_version.json" to missingVersionJson,
                "broken.json" to malformedJson
            )
        )
        assertTrue(allInvalid.profiles.isEmpty())
        assertEquals(2, allInvalid.failures.size)

        // Colliding SHA-256 or duplicate ID across files rejects colliding entries fail-closed.
        val collisionCatalog = ProfileLoader.loadAllProfilesValidated(
            mapOf(
                "a_valid.json" to baseValidJson(id = "alpha_hack", sha256HashesJson = "[\"$validShaA\"]"),
                "b_impostor.json" to baseValidJson(id = "beta_hack", sha256HashesJson = "[\"$validShaA\"]"),
                "c_clean.json" to baseValidJson(id = "gamma_hack", sha256HashesJson = "[\"$validShaB\"]")
            )
        )
        assertEquals(listOf("gamma_hack"), collisionCatalog.profiles.map { it.id })
        assertEquals(setOf("a_valid.json", "b_impostor.json"), collisionCatalog.failures.map { it.source }.toSet())
    }

    // ------------------------------------------------------------------
    // Helpers for gamedata/gen3 cross-checks
    // ------------------------------------------------------------------

    private fun parseNativeGameIds(headerFile: File): Map<String, Int> {
        val header = headerFile.readText()
        val enumBody = Regex("""typedef enum\s*\{([\s\S]*?)}\s*GbaGameId\s*;""")
            .find(header)?.groupValues?.get(1)
            ?: throw AssertionError("Unable to locate GbaGameId enum")
        val entryPattern = Regex("""^\s*(GAME_[A-Z0-9_]+)(?:\s*=\s*(\d+))?\s*,?\s*(?://.*)?$""")
        var nextId = 0
        return enumBody.lineSequence().mapNotNull { line ->
            if (!line.trimStart().startsWith("GAME_")) return@mapNotNull null
            val match = entryPattern.matchEntire(line)
                ?: throw AssertionError("Unable to parse GbaGameId entry: $line")
            val id = match.groupValues[2].toIntOrNull() ?: nextId
            nextId = id + 1
            match.groupValues[1] to id
        }.toMap()
    }

    private fun resolveGamedataFields(configs: Map<String, JSONObject>, id: String): Map<String, Any?> {
        val cfg = configs.getValue(id)
        val merged = linkedMapOf<String, Any?>()
        val baseId = if (cfg.has("base") && !cfg.isNull("base")) cfg.getString("base") else null
        if (baseId != null) {
            merged.putAll(resolveGamedataFields(configs, baseId))
        }
        val fields = cfg.optJSONObject("fields") ?: return merged
        val keys = fields.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            merged[k] = if (fields.isNull(k)) null else fields.get(k)
        }
        return merged
    }

    private fun extractGamedataGbaAddress(fieldVal: Any?): Long {
        if (fieldVal !is JSONObject) return 0L
        if (fieldVal.has("ewram") && !fieldVal.isNull("ewram")) {
            return 0x02000000L + parseHexOrDecimal(fieldVal.get("ewram"))
        }
        if (fieldVal.has("iwram") && !fieldVal.isNull("iwram")) {
            return 0x03000000L + parseHexOrDecimal(fieldVal.get("iwram"))
        }
        if (fieldVal.has("gba") && !fieldVal.isNull("gba")) {
            return parseHexOrDecimal(fieldVal.get("gba"))
        }
        return 0L
    }

    private fun extractGamedataPartyAddress(resolvedFields: Map<String, Any?>, side: String): Long {
        val offset = extractGamedataGbaAddress(resolvedFields["${side}_party_offset"])
        return if (offset != 0L) offset else extractGamedataGbaAddress(resolvedFields["${side}_party_gba_address"])
    }

    private fun extractGamedataBool(fieldVal: Any?): Boolean? = when (fieldVal) {
        is Boolean -> fieldVal
        is JSONObject -> if (fieldVal.has("value") && fieldVal.opt("value") is Boolean) fieldVal.getBoolean("value") else null
        else -> null
    }

    private fun parseHexOrDecimal(raw: Any): Long = when (raw) {
        is Number -> raw.toLong()
        is String -> {
            val trimmed = raw.trim()
            if (trimmed.startsWith("0x", ignoreCase = true)) {
                trimmed.substring(2).toLong(16)
            } else {
                trimmed.toLong()
            }
        }
        else -> throw AssertionError("Unexpected numeric field value: $raw")
    }

    private fun iconTableJson(key: String = validShaA, edit: (org.json.JSONObject) -> Unit = {}): String {
        val table = org.json.JSONObject()
            .put("iconPointerTable", 0x083D37A0L).put("paletteIndexTable", 0x083D3E81L)
            .put("paletteTable", 0x083D4038L).put("speciesCount", 440)
        edit(table)
        return org.json.JSONObject(baseValidJson()).put("iconTables", org.json.JSONObject().put(key, table)).toString()
    }

    @Test
    fun iconTablesAreOptionalAndParsePerHash() {
        assertTrue(ProfileLoader.parseValidatedProfile(baseValidJson()).iconTables.isEmpty())
        val parsed = ProfileLoader.parseValidatedProfile(
            iconTableJson { it.put("lz77", true).put("frameCount", 1).put("unownFormBase", 413) }
        )
        assertEquals(
            mapOf(
                validShaA to com.dualdex.pokemon.VanillaMonIconSpec(
                    0x083D37A0L, 0x083D3E81L, 0x083D4038L, 440,
                    frameCount = 1, iconDataLz77 = true, unownFormBaseId = 413
                )
            ),
            parsed.iconTables
        )
    }

    @Test
    fun invalidIconTablesAreRejected() {
        val bad = mapOf(
            "unknown hash" to iconTableJson(key = validShaB),
            "unaligned" to iconTableJson { it.put("iconPointerTable", 0x083D37A2L) },
            "not ROM" to iconTableJson { it.put("paletteTable", 0x02000000L) },
            "missing address" to iconTableJson { it.remove("paletteIndexTable") },
            "missing count" to iconTableJson { it.remove("speciesCount") },
            "count" to iconTableJson { it.put("speciesCount", 0) },
            "frames" to iconTableJson { it.put("frameCount", 3) },
            "flag type" to iconTableJson { it.put("lz77", "yes") },
            "not an object" to org.json.JSONObject(baseValidJson()).put("iconTables", 1).toString()
        )
        for ((name, json) in bad) {
            assertFalse(name, ProfileSchemaValidator.validateRawProfileJson(json).isValid)
        }
    }
}
