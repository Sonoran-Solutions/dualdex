package com.dualdex.community

import com.dualdex.CompanionCapabilitiesSummary
import com.dualdex.DiagnosticsFormatter
import com.dualdex.DiagnosticsSnapshot
import com.dualdex.battle.BattleInteractionPolicy
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.community.CommunityManifestFixtures.builtIns
import com.dualdex.community.CommunityManifestFixtures.manifest
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.ui.CommunityManifestsPresenter
import com.dualdex.companion.ui.OfflineGuideContent
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.RomSessionManager
import com.dualdex.library.RomScanCache
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CommunityManifestTrustTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val sha = "ab".repeat(32)
    private val otherSha = "12".repeat(32)
    private val expanded = 32L * 1024 * 1024
    private val profile = manifest().toProfile()

    private fun header(title: String, code: String) = ByteArray(192).also {
        title.toByteArray().copyInto(it, 160)
        code.toByteArray().copyInto(it, 172)
    }

    private fun detect(
        community: RomHackProfile = profile,
        sha256: String = otherSha,
        title: String = "POKEMON EMER",
        code: String = "BPEE",
        fileName: String = "game.gba",
        length: Long = expanded
    ): RomCompatibility = RomHackDetector.detectCompatibilityFromBytes(
        // Listed first on purpose: list order must not give a community profile precedence.
        header(title, code), sha256, listOf(community) + builtIns, fileName, length
    )

    private fun assertManualOnly(compatibility: RomCompatibility, activeSha: String = compatibility.sha256) {
        assertEquals(RomCompatibilityStatus.COMMUNITY_UNVERIFIED, compatibility.status)
        assertFalse(compatibility.isVerified)
        assertFalse(compatibility.mayReadLiveMemory)
        assertManualOnly(RuntimeRomTrust.from(compatibility, activeSha))
    }

    private fun assertManualOnly(trust: RuntimeRomTrust) {
        assertEquals(RomCompatibilityStatus.COMMUNITY_UNVERIFIED, trust.status)
        assertFalse(trust.exactRuntimeVerified)
        assertFalse(trust.isVerified)
        assertFalse(trust.mayReadLiveMemory)
        assertFalse(trust.mayReadBattleState)
    }

    // ---- Trust ceiling ------------------------------------------------------------------------

    @Test
    fun exactHashMatchStaysManualOnly() {
        val result = detect(sha256 = sha)
        assertEquals("community:starlight-saga", result.profile.id)
        assertEquals(ProfileMatchMethod.EXACT_SHA256, result.matchMethod)
        assertManualOnly(result)
    }

    /** The ceiling holds even for a profile copy whose every trust flag was turned on. */
    @Test
    fun forgedTrustFlagsCannotOpenLiveMemory() {
        val forged = profile.copy(
            gameId = 1, isVerified = true, memoryLayoutVerified = true, battleStateReadVerified = true,
            battleUiVerified = true, interactiveControlsVerified = true, moveSelectionVerified = true,
            commandCursorVerified = true, moveCursorVerified = true, playerPartyOffset = 0x02024284L
        )
        assertManualOnly(detect(community = forged, sha256 = sha))

        val claimed = RomCompatibility.verified(forged, sha)
        assertFalse(claimed.mayReadLiveMemory)
        assertManualOnly(RuntimeRomTrust.from(claimed, sha))

        val direct = RuntimeRomTrust(
            status = RomCompatibilityStatus.VERIFIED, matchMethod = ProfileMatchMethod.EXACT_SHA256,
            detectedSha256 = sha, activeRomSha256 = sha, profileVerified = true, memoryLayoutVerified = true,
            profileSha256Hashes = listOf(sha), battleStateReadVerified = true, isCommunityManifest = true
        )
        assertManualOnly(direct)
        assertFalse(BattleInteractionPolicy.isInteractiveVerified(forged, direct))
        // The same values without the community mark are trusted, so the mark is what closes the gate.
        assertTrue(direct.copy(isCommunityManifest = false).mayReadBattleState)
    }

    @Test
    fun runtimeProfileCarriesNoTrustAndNoCalculatorAuthority() {
        for (family in CommunityCalcFamily.entries) {
            val p = manifest(listOf("capabilities.calcFamily", family.id)).toProfile()
            assertTrue(p.isCommunityManifest)
            assertEquals(0, p.gameId)
            assertEquals(0L, p.playerPartyOffset)
            assertFalse(p.isVerified || p.memoryLayoutVerified || p.battleStateReadVerified || p.battleUiVerified ||
                p.interactiveControlsVerified || p.moveSelectionVerified || p.partySwitchVerified)
            assertNull("the Docs tab must not load an unreviewed host", p.docsUrl)
            assertNull(family.id, CalcCapabilityPolicy.capabilityFor(p))
        }
    }

    @Test
    fun viewModelPublishesTheCeilingForTheRunningGame() {
        val viewModel = CompanionViewModel()
        viewModel.setRomSession(detect(sha256 = sha), RomIdentity(sha, "Starlight Saga"))
        assertManualOnly(viewModel.runtimeRomTrust.value)
        assertEquals("starlight-saga", viewModel.activeProfile.value.communityManifest?.manifestId)
        assertEquals(0, viewModel.activeGameId.value)
    }

    // ---- Precedence ---------------------------------------------------------------------------

    @Test
    fun builtInExactHashAlwaysWins() {
        for (builtIn in builtIns.filter { it.sha256Hashes.isNotEmpty() }) {
            val hash = builtIn.sha256Hashes.first()
            // Even a manifest that skipped validation and claims the built-in hash loses.
            val hijack = profile.copy(sha256Hashes = listOf(hash))
            val result = detect(community = hijack, sha256 = hash, fileName = "Starlight Saga.gba")
            assertEquals(builtIn.id, result.profile.id)
            assertEquals(RomCompatibilityStatus.VERIFIED, result.status)
        }
    }

    @Test
    fun builtInNameRecognitionBeatsCommunityKeywordsButNotAnExactHash() {
        val fileName = "Pokemon Unbound Starlight Saga.gba"
        assertEquals("unbound", detect(fileName = fileName).profile.id)
        assertEquals("community:starlight-saga", detect(fileName = fileName, sha256 = sha).profile.id)
    }

    @Test
    fun keywordMatchesFileNameOrHeaderTitleAndRespectsRomCode() {
        assertEquals(ProfileMatchMethod.FILENAME_KEYWORD, detect(fileName = "Starlight Saga v1.4.gba").matchMethod)
        assertManualOnly(detect(fileName = "Starlight Saga v1.4.gba"))
        assertManualOnly(detect(title = "STARLIGHTSAG", fileName = "Starlight-Saga.gba"))
        val wrongCode = detect(fileName = "Starlight Saga.gba", title = "POKEMON FIRE", code = "BPRE")
        assertFalse(wrongCode.profile.isCommunityManifest)
    }

    @Test
    fun retailHeadersAreNeverHijacked() {
        val retailCodeAndHash = manifest(listOf("detection", mapOf("sha256" to listOf(sha), "romCode" to "BPEE"))).toProfile()
        for (length in listOf(RomHackDetector.RETAIL_ROM_SIZE, expanded)) {
            for (community in listOf(profile, retailCodeAndHash)) {
                val result = detect(community = community, length = length)
                assertFalse(result.profile.isCommunityManifest)
                assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, result.status)
            }
        }
    }

    @Test
    fun distinctRomCodeAloneMatches() {
        val coded = manifest(listOf("detection", mapOf("romCode" to "ZSTR"))).toProfile()
        assertManualOnly(detect(community = coded, title = "STARLIGHT", code = "ZSTR"))
        assertFalse(detect(community = coded).profile.isCommunityManifest)
    }

    @Test
    fun manifestsOnlyMatchTheirOwnConsole() {
        val gbc = manifest(listOf("console", "gbc"), listOf("detection", mapOf("sha256" to listOf(sha), "headerKeywords" to listOf("Starlight Saga")))).toProfile()
        assertFalse(detect(community = gbc, sha256 = sha, fileName = "Starlight Saga.gba").profile.isCommunityManifest)
        assertFalse(detect(sha256 = sha, fileName = "Starlight Saga.gbc").profile.isCommunityManifest)

        val rom = temp.newFile("cached.gbc")
        fun session(hash: String, name: String) = RomSessionManager.detectSessionCompatibility(
            rom, SystemDescriptor.forSystem(SystemId.GBC), hash, builtIns + gbc, null, name
        )
        val (exact, title) = session(sha, "whatever.gbc")
        assertManualOnly(exact)
        assertEquals("whatever", title)
        assertManualOnly(session(otherSha, "Starlight Saga.gbc").first)
        assertEquals(RomCompatibilityStatus.UNSUPPORTED, session(otherSha, "Other.gbc").first.status)
    }

    // ---- Saves, library and disclosure --------------------------------------------------------

    /** The title feeds the legacy save key, so installing a manifest must not change it. */
    @Test
    fun communityMatchKeepsTheSessionTitleItHadWithoutTheManifest() {
        for ((title, code, length) in listOf(
            Triple("POKEMON EMER", "BPEE", expanded),
            Triple("EMERALDISH", "BPEE", RomHackDetector.RETAIL_ROM_SIZE),
            Triple("SOMETHING", "ZZZZ", expanded)
        )) {
            val before = RomHackDetector.detectCompatibilityFromBytes(header(title, code), sha, builtIns, "game.gba", length)
            val after = detect(sha256 = sha, title = title, code = code, length = length)
            assertTrue(after.profile.isCommunityManifest)
            assertEquals(RomSessionManager.sessionTitle(null, before), RomSessionManager.sessionTitle(null, after))
        }
    }

    @Test
    fun libraryCacheIsInvalidatedByAnyManifestChange() {
        val plain = RomScanCache.fingerprint(builtIns)
        val first = RomScanCache.fingerprint(builtIns + profile)
        val changed = RomScanCache.fingerprint(builtIns + manifest(listOf("detection.romCode", "BPRE")).toProfile())
        assertEquals(3, setOf(plain, first, changed).size)
    }

    @Test
    fun diagnosticsDiscloseOnlyTheManifestIdAndStatus() {
        val hostile = manifest(
            listOf("displayName", "Saga /storage/emulated/0/x"), listOf("author", "content://author")
        ).toProfile()
        val trust = RuntimeRomTrust.from(detect(community = hostile, sha256 = sha), sha)
        fun report(profileId: String) = DiagnosticsFormatter.format(
            DiagnosticsSnapshot(
                versionName = "1", versionCode = 1, buildType = "debug", androidRelease = "14", androidSdkInt = 34,
                deviceManufacturer = "A", deviceModel = "B", cpuAbi = "arm64-v8a", displays = emptyList(),
                activeRomSha256 = sha, activeProfileId = profileId, activeProfileName = hostile.name,
                compatibilityStatus = trust.activeStatus, exactRuntimeVerified = trust.exactRuntimeVerified,
                engine = hostile.engine, baseGame = hostile.baseGame, capabilities = CompanionCapabilitiesSummary(),
                activeRomTitle = DiagnosticsFormatter.selectSafeRomTitle(null, profileId, hostile.name, trust.activeStatus)
            )
        )
        val text = report(hostile.id)
        assertTrue(text, text.contains("- **Profile:** community manifest `starlight-saga`"))
        assertTrue(text, text.contains("COMMUNITY_UNVERIFIED (exactRuntimeVerified=false)"))
        assertFalse(text, text.contains("Saga") || text.contains("/storage") || text.contains("author"))
        assertTrue(report("community:../evil").contains("- **Profile:** community manifest [redacted]"))
    }

    @Test
    fun guideShowsManifestMetadataAsUnverified() {
        val guide = OfflineGuideContent.build(profile, hasActiveRom = true, exactRuntimeVerified = false)
        assertTrue(guide.body.contains("Unverified: written by its author"))
        assertTrue(guide.body.contains("• Champion: Lv 80"))
        assertTrue(guide.body.contains("https://example.com/starlight/caps"))
    }

    @Test
    fun settingsCardStatesTheTrustLevelAndSummarizesErrors() {
        assertEquals("Community · Manual companion only (no live RAM read)", CommunityManifestsPresenter.TRUST_BADGE)
        val details = CommunityManifestsPresenter.details(InstalledCommunityManifest(manifest(), enabled = true))
        for (part in listOf("Example Author", "GBA", "3 level caps", "starlight-saga", CommunityManifestFixtures.baseDigest.take(12))) {
            assertTrue(details, details.contains(part))
        }
        val many = ManifestValidation.Invalid((1..6).map { CommunityManifestError("field$it", "X", "Bad") })
        val message = CommunityManifestsPresenter.importMessage(many)
        assertTrue(message, message.startsWith("Not imported.") && message.endsWith("and 2 more"))
        assertNotEquals(message, CommunityManifestsPresenter.importMessage(ManifestValidation.Valid(manifest())))
    }
}
