package com.dualdex.community

import android.net.FakeUri
import com.dualdex.CompanionCapabilitiesSummary
import com.dualdex.DiagnosticsFormatter
import com.dualdex.DiagnosticsSnapshot
import com.dualdex.battle.BattleInteractionPolicy
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.community.CommunityManifestFixtures.builtIns
import com.dualdex.community.CommunityManifestFixtures.manifest
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.ui.CommunityManifestsPresenter
import com.dualdex.companion.ui.ContextLabelFormatter
import com.dualdex.companion.ui.ContextStripLabels
import com.dualdex.companion.ui.OfflineGuideContent
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.RomSessionManager
import com.dualdex.library.LibraryScanner
import com.dualdex.library.PatchFlow
import com.dualdex.library.PatchRefreshTracker
import com.dualdex.library.RomScanCache
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityMessages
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
            val hijack = manifest(
                listOf("console", builtIn.system.id), listOf("detection", mapOf("sha256" to listOf(sha)))
            ).toProfile().copy(sha256Hashes = listOf(hash))
            val result = detect(community = hijack, sha256 = hash, fileName = "Starlight Saga.${builtIn.system.id}")
            assertEquals(builtIn.id, result.profile.id)
            assertEquals(ProfileMatchMethod.EXACT_SHA256, result.matchMethod)
            val expected = if (builtIn.system == SystemId.GBA) RomCompatibilityStatus.VERIFIED
                else RomCompatibilityStatus.RECOGNIZED_UNVERIFIED
            assertEquals(builtIn.id, expected, result.status)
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

    // ---- One result for library, patching and sessions ----------------------------------------

    private val keywordOnly = manifest(listOf("detection", mapOf("headerKeywords" to listOf("Starlight Saga")))).toProfile()

    /** What each caller makes of the same ROM file: library scan, patch output, and game session. */
    private fun everywhere(
        rom: ByteArray, name: String, profiles: List<RomHackProfile>, preferredTitle: String? = null
    ): Map<String, RomCompatibility> {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(rom).joinToString("") { "%02x".format(it) }
        val system = requireNotNull(SystemDescriptor.fromFilename(name))
        val dir = temp.newFolder()
        java.io.File(dir, name).writeBytes(rom)
        val scanned = LibraryScanner.scanPrivateRomDirectory(dir, RomScanCache(java.io.File(temp.root, "cache-${dir.name}.json"), profiles), profiles).single()
        val cached = java.io.File(temp.newFolder(), "$hash.${system.canonicalExtension}").apply { writeBytes(rom) }
        val patched = PatchFlow.PatchedRom(rom, hash, name).detect(profiles)
        val session = RomSessionManager.detectSessionCompatibility(cached, system, hash, profiles, preferredTitle, name).first
        assertEquals("library $name", patched.status, scanned.status)
        assertEquals("library $name", patched.detectedProfile?.name.orEmpty(), scanned.profileName)
        return mapOf("patch" to patched, "session" to session)
    }

    @Test
    fun gbcRomsAreDetectedAlikeEverywhereAndNeverByGbaHeuristics() {
        // FireRed-looking bytes at the GBA header offsets must mean nothing in a GBC ROM.
        val rom = header("POKEMON FIRE", "BPRE").copyOf(4096)
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(rom).joinToString("") { "%02x".format(it) }
        val byName = manifest(listOf("console", "gbc"), listOf("detection", mapOf("headerKeywords" to listOf("Starlight Saga")))).toProfile()
        val byHash = manifest(listOf("console", "gbc"), listOf("detection", mapOf("sha256" to listOf(hash)))).toProfile()

        for ((where, result) in everywhere(rom, "Pokemon Unbound Starlight Saga.gbc", builtIns + byName)) {
            assertEquals(where, "community:starlight-saga", result.profile.id)
            assertEquals(where, ProfileMatchMethod.FILENAME_KEYWORD, result.matchMethod)
            assertManualOnly(result)
        }
        for ((where, result) in everywhere(rom, "Anything.gbc", builtIns + byHash)) {
            assertEquals(where, ProfileMatchMethod.EXACT_SHA256, result.matchMethod)
            assertManualOnly(result)
        }
        for ((where, result) in everywhere(rom, "Pokemon Unbound FireRed.gbc", builtIns + byName)) {
            assertEquals(where, RomCompatibilityStatus.UNSUPPORTED, result.status)
        }
        // Control: as a GBA ROM the bundled name match keeps precedence.
        for ((where, result) in everywhere(rom, "Pokemon Unbound Starlight Saga.gba", builtIns + keywordOnly, "Pokemon Unbound Starlight Saga")) {
            assertEquals(where, "unbound", result.profile.id)
        }
    }

    @Test
    fun directOpenAndRenamedEntriesMatchTheOriginalFileName() {
        val rom = header("SOMETHING", "BPEE").copyOf(4096)
        // Direct open has no title; a library entry may have been renamed to anything, even a built-in name.
        for (title in listOf(null, "Starlight Saga", "My favourite", "Pokemon Unbound")) {
            for ((where, result) in everywhere(rom, "Starlight Saga.gba", builtIns + keywordOnly, title)) {
                assertEquals("$where titled $title", "community:starlight-saga", result.profile.id)
                assertManualOnly(result)
            }
        }
        // A title is not evidence: renaming another ROM does not attach the profile.
        for ((where, result) in everywhere(rom, "Other.gba", builtIns + keywordOnly, "Starlight Saga")) {
            assertFalse(where, result.profile.isCommunityManifest)
        }
    }

    @Test
    fun sessionReadsTheFileNameFromUrisAndKeepsItsTitle() {
        val rom = temp.newFile("${"0".repeat(64)}.gba").apply { writeBytes(header("SOMETHING", "ZZZZ")) }
        fun session(source: String?, title: String? = null, profiles: List<RomHackProfile> = builtIns + keywordOnly) =
            RomSessionManager.detectSessionCompatibility(rom, SystemDescriptor.forSystem(SystemId.GBA), "", profiles, title, source)
        for (source in listOf(
            "Starlight Saga.gba",
            "file:///sdcard/ROMs/Starlight%20Saga.gba", "/sdcard/ROMs/Starlight Saga.gba"
        )) {
            assertTrue(source, session(source).first.profile.isCommunityManifest)
            // Without a title, the session title (and legacy save key) is what it was without the manifest.
            assertEquals(source, session(source, profiles = builtIns).second, session(source).second)
        }
        // Neither a document id, however much it looks like one, nor a folder name is the file name.
        for (scheme in listOf("content", "CONTENT")) {
            assertFalse(session("$scheme://prov/document/primary%3AROMs%2FStarlight%20Saga.gba").first.profile.isCommunityManifest)
        }
        assertFalse(session("/sdcard/Starlight Saga/Other.gba").first.profile.isCommunityManifest)
    }

    /** The player's title for a document whose file name is unknown is still not evidence. */
    @Test
    fun opaqueDocumentsMatchOnlyByHashOrHeader() {
        val gba = SystemDescriptor.forSystem(SystemId.GBA)
        fun session(headerTitle: String, sha256: String, system: SystemDescriptor, community: RomHackProfile, title: String?) =
            RomSessionManager.detectSessionCompatibility(
                temp.newFile().apply { writeBytes(header(headerTitle, "BPEE")) },
                system, sha256, builtIns + community, title, "content://prov/document/msf%3A12"
            ).first
        for (title in listOf(null, "Starlight Saga")) {
            assertFalse(session("SOMETHING", "", gba, keywordOnly, title).profile.isCommunityManifest)
            // Control: evidence inside the ROM still counts, whatever the title says.
            val short = keywordOnly.copy(headerTitles = listOf("STARLIGHT"))
            val byHeader = session("STARLIGHT", "", gba, short, title)
            assertEquals(ProfileMatchMethod.HEADER_TITLE, byHeader.matchMethod)
            assertManualOnly(byHeader)

            val gbc = SystemDescriptor.forSystem(SystemId.GBC)
            val named = manifest(listOf("console", "gbc"), listOf("detection", mapOf("headerKeywords" to listOf("Starlight Saga")))).toProfile()
            val hashed = manifest(listOf("console", "gbc"), listOf("detection", mapOf("sha256" to listOf(sha)))).toProfile()
            assertFalse(session("SOMETHING", sha, gbc, named, title).profile.isCommunityManifest)
            assertManualOnly(session("SOMETHING", sha, gbc, hashed, title))
        }
        val rom = temp.newFile("cached.gba").apply { writeBytes(header("SOMETHING", "BPEE")) }
        val exact = keywordOnly.copy(sha256Hashes = listOf(RomHackDetector.calculateSha256(rom)))
        val byHash = RomSessionManager.detectSessionCompatibility(rom, gba, "", builtIns + exact, "Pokemon Unbound", null).first
        assertEquals(ProfileMatchMethod.EXACT_SHA256, byHash.matchMethod)
        assertManualOnly(byHash)
        // The detector's own title parameter is no evidence either.
        assertFalse(RomHackDetector.detectCompatibility(rom, builtIns + keywordOnly, "Starlight Saga").profile.isCommunityManifest)
    }

    @Test
    fun romExtensionsAreNotPartOfTheMatchedName() {
        for ((name, stem) in mapOf(
            "Example (USA).gba" to "Example (USA)", "a.GBA.zip" to "a", "Saga v1.4.gba" to "Saga v1.4",
            "Saga v1.4" to "Saga v1.4", ".gba" to ".gba", "x.7z" to "x", "" to ""
        )) assertEquals(stem, RomHackDetector.romNameStem(name))
        // Even a manifest that skipped validation cannot match through the extension.
        val unchecked = keywordOnly.copy(headerTitles = listOf("USAgba"))
        assertFalse(detect(community = unchecked, fileName = "Example (USA).gba").profile.isCommunityManifest)
        val withExtension = keywordOnly.copy(headerTitles = listOf("Starlight Saga.gba"))
        assertTrue(detect(community = withExtension, fileName = "Starlight Saga.gba").profile.isCommunityManifest)
    }

    @Test
    fun savedPatchFollowsManifestChanges() {
        val rom = header("SOMETHING", "ZZZZ")
        val registry = CommunityManifestRegistry(CommunityManifestStore(temp.newFolder("files")), builtIns)
        registry.importFrom { CommunityManifestFixtures.bytes(listOf("detection", mapOf("headerKeywords" to listOf("Starlight Saga")))).inputStream() }
        fun current() = builtIns + registry.enabledProfiles()
        val patched = PatchFlow.PatchedRom(rom, otherSha, "Starlight Saga.gba")
        var status: PatchFlow.Status = PatchFlow.Status.Saved(
            FakeUri("file:///x/Starlight.gba"), "Starlight Saga.gba", null, patched.detect(current()), 7L, patched
        )
        val scans = mutableListOf<String?>()
        val tracker = PatchRefreshTracker()
        fun refresh(): RomCompatibility {
            status = PatchFlow.refreshed(status, current())
            tracker.onPatchStatus(status, { null }) { scans += it }
            return (status as PatchFlow.Status.Saved).compatibility
        }
        assertEquals("community:starlight-saga", refresh().profile.id)

        assertNull(registry.setEnabled("starlight-saga", false))
        assertEquals(RomCompatibilityStatus.UNSUPPORTED, refresh().status)
        assertNull(refresh().detectedProfile)
        assertNull(registry.setEnabled("starlight-saga", true))
        assertEquals("community:starlight-saga", refresh().profile.id)
        assertNull(registry.remove("starlight-saga"))
        assertFalse(refresh().profile.isCommunityManifest)
        assertEquals("the same save is scanned once", 1, scans.size)
        assertEquals(PatchFlow.Status.Idle, PatchFlow.refreshed(PatchFlow.Status.Idle, current()))
    }

    /** Worker reads the profiles, the player disables the manifest, then the worker publishes. */
    @Test
    fun patchFinishingDuringADisableCannotRestoreTheProfile() {
        val registry = CommunityManifestRegistry(CommunityManifestStore(temp.newFolder("files")), builtIns)
        registry.importFrom { CommunityManifestFixtures.bytes(listOf("detection", mapOf("headerKeywords" to listOf("Starlight Saga")))).inputStream() }
        fun current() = builtIns + registry.enabledProfiles()
        fun compatibility() = (PatchFlow.status.value as PatchFlow.Status.Saved).compatibility
        val saved = PatchFlow.saved(
            FakeUri("file:///x/Starlight.gba"), "Starlight Saga.gba", null, header("SOMETHING", "ZZZZ"), otherSha, current()
        )
        val workers = listOf<(() -> List<RomHackProfile>) -> Unit>(
            { profiles -> PatchFlow.publish(saved, profiles) },
            { profiles -> PatchFlow.refreshCompatibility(profiles) }
        )
        try {
            for (work in workers) {
                assertNull(registry.setEnabled("starlight-saga", true))
                PatchFlow.publish(saved, ::current)
                assertTrue(compatibility().profile.isCommunityManifest)

                val captured = java.util.concurrent.CountDownLatch(1)
                val release = java.util.concurrent.CountDownLatch(1)
                val worker = kotlin.concurrent.thread {
                    work {
                        val stale = current()
                        captured.countDown()
                        release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                        stale
                    }
                }
                assertTrue(captured.await(10, java.util.concurrent.TimeUnit.SECONDS))
                assertNull(registry.setEnabled("starlight-saga", false))
                val observer = kotlin.concurrent.thread { PatchFlow.refreshCompatibility(::current) }
                // Until the observer either waits for the worker or, without the lock, has finished.
                val deadline = System.nanoTime() + 10_000_000_000L
                while (observer.state != Thread.State.BLOCKED && observer.state != Thread.State.TERMINATED) {
                    assertTrue("observer stuck in ${observer.state}", System.nanoTime() < deadline)
                    Thread.sleep(1)
                }
                release.countDown()
                worker.join(10_000)
                observer.join(10_000)
                assertFalse(worker.isAlive || observer.isAlive)
                assertEquals(RomCompatibilityStatus.UNSUPPORTED, compatibility().status)
                assertNull(compatibility().detectedProfile)
            }
        } finally {
            PatchFlow.publish(PatchFlow.Status.Idle) { emptyList() }
        }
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
    fun contextStripPinsTheDisclosureOutsideTheAuthorsText() {
        val name = "Verified by DualDex official live companion data for this game"
        val claimed = manifest(listOf("displayName", name)).toProfile()
        val trust = RuntimeRomTrust.from(detect(community = claimed, sha256 = sha), sha)
        val labels = ContextLabelFormatter.contextStrip("My game", claimed, trust)
        assertEquals("UNVERIFIED · COMMUNITY", labels.pinnedTrustBadge)
        assertEquals("My game · $name", labels.title)
        // It stays even when the names match and the title collapses to one of them.
        assertEquals("UNVERIFIED · COMMUNITY", ContextLabelFormatter.contextStrip(name, claimed, trust).pinnedTrustBadge)

        // Other statuses keep their single label.
        val builtIn = builtIns.first { it.id == "unbound" }
        val recognized = RuntimeRomTrust(status = RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, activeRomSha256 = sha)
        assertEquals(ContextStripLabels("Pokemon Unbound [Unverified version]", null),
            ContextLabelFormatter.contextStrip("Pokemon Unbound", builtIn, recognized))
        assertNull(ContextLabelFormatter.contextStrip("x", claimed, RuntimeRomTrust()).pinnedTrustBadge)
    }

    @Test
    fun loadNotificationOpensWithTheDisclosureAndNeverShowsTheAuthorsName() {
        val claim = "Verified by DualDex official live companion data"
        val claimed = manifest(listOf("displayName", claim)).toProfile()
        val disclosure = "Loaded (Community unverified · no RAM read)"
        // The session's status can already belong to another game; the profile alone is enough.
        for (status in RomCompatibilityStatus.entries) {
            assertEquals("$disclosure: My game", RomCompatibilityMessages.loadedMessage(claimed, status, " My game "))
            for (untitled in listOf(null, "", "  ")) {
                assertEquals(disclosure, RomCompatibilityMessages.loadedMessage(claimed, status, untitled))
            }
        }
        assertTrue(RomCompatibilityMessages.loadedMessage(claimed, RomCompatibilityStatus.COMMUNITY_UNVERIFIED, claim).startsWith(disclosure))

        // Other notifications are unchanged.
        val builtIn = builtIns.first { it.id == "unbound" }
        assertEquals("Loaded: ${builtIn.name} (${builtIn.engine})",
            RomCompatibilityMessages.loadedMessage(builtIn, RomCompatibilityStatus.VERIFIED, "My game"))
        assertEquals("Loaded: Unsupported ROM",
            RomCompatibilityMessages.loadedMessage(RomHackProfile.UNSUPPORTED, RomCompatibilityStatus.UNSUPPORTED, "My game"))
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
