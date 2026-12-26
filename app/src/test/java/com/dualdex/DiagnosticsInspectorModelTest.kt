package com.dualdex

import com.dualdex.community.CommunityManifestFixtures
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.ui.DiagnosticsInspectorModel
import com.dualdex.companion.ui.DiagnosticsSession
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomDurableResumeTest
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.RomSessionManager
import com.dualdex.retroachievements.RaAccountStatus
import com.dualdex.retroachievements.RaCredentials
import com.dualdex.retroachievements.RaGameStatus
import com.dualdex.retroachievements.RaHardcorePolicy
import com.dualdex.retroachievements.RaScreenModel
import com.dualdex.retroachievements.RaSessionState
import com.dualdex.retroachievements.RaTokenStore
import com.dualdex.retroachievements.RetroAchievementsService
import com.dualdex.retroachievements.RetroAchievementsTest
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.settings.SettingsManager
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

class DiagnosticsInspectorModelTest {
    @get:Rule val temp = TemporaryFolder()

    private val sha = "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac"
    private val fireRed = RomHackProfile.DEFAULT_FIRERED.copy(sha256Hashes = listOf(sha))
    private val gba = SystemDescriptor.forSystem(SystemId.GBA)

    private fun trust(profile: RomHackProfile = fireRed, method: ProfileMatchMethod = ProfileMatchMethod.EXACT_SHA256) =
        RuntimeRomTrust(
            matchMethod = method,
            detectedSha256 = sha,
            activeRomSha256 = sha,
            profileVerified = profile.isVerified,
            memoryLayoutVerified = profile.memoryLayoutVerified,
            battleStateReadVerified = profile.battleStateReadVerified,
            profileSha256Hashes = profile.sha256Hashes
        )

    private fun snapshot(
        model: String = "AYN Thor",
        core: String = "mGBA 0.11",
        title: String? = null
    ) = DiagnosticsSnapshot(
        versionName = "0.9.0-dev",
        versionCode = 1,
        buildType = "debug",
        androidRelease = "13",
        androidSdkInt = 33,
        deviceManufacturer = "AYN",
        deviceModel = model,
        cpuAbi = "arm64-v8a",
        displays = listOf(
            DisplayDescriptor(0, false, true, 1920, 1080),
            DisplayDescriptor(1, true, false, 1240, 1080)
        ),
        activeRomSha256 = sha,
        activeProfileId = fireRed.id,
        activeProfileName = fireRed.name,
        compatibilityStatus = RomCompatibilityStatus.VERIFIED,
        exactRuntimeVerified = true,
        engine = fireRed.engine,
        baseGame = fireRed.baseGame,
        capabilities = CompanionCapabilitiesSummary(),
        coreVersion = core,
        activeRomTitle = title,
        gitCommitSha = "0123456789abcdef0123456789abcdef01234567"
    )

    private fun DiagnosticsInspectorModel.value(section: String, row: String): String =
        sections.single { it.title == section }.rows.single { it.label == row }.value

    @Test
    fun verifiedGameReportsIdentityTierDisplaysAndHardcoreState() {
        val model = DiagnosticsInspectorModel(
            snapshot().copy(androidBackupStatus = "restored saves imported"), gba, fireRed, trust(),
            RaSessionState(
                account = RaAccountStatus.SIGNED_IN,
                game = RaGameStatus.ACTIVE,
                hardcoreRequested = true,
                hardcorePolicy = RaHardcorePolicy(true)
            )
        )
        assertEquals("restored saves imported", model.value("Build & device", "Android Backup"))
        assertEquals("3d0c79f16270", model.value("Game", "ROM SHA-256 (short)"))
        assertEquals("VERIFIED", model.value("Game", "Compatibility"))
        assertEquals("Pokemon FireRed (vanilla_firered)", model.value("Game", "Profile"))
        assertEquals("Allowed", model.value("Game", "Live memory reads"))
        assertEquals("Blocked", model.value("Game", "Live battle reads"))
        assertTrue(model.value("Calculator", "Ruleset").startsWith("VANILLA_GEN3"))
        assertEquals("Tier A (up to Verified)", model.value("Calculator", "Tier"))
        assertEquals("2 displays", model.value("Displays", "Topology"))
        assertEquals(
            "Cheats, Load State, Auto-Resume, Rewind, Touch Battle Controls, Touch Turbo",
            model.value("RetroAchievements", "Locked assists")
        )

        // The report carries every on-screen value, and only the short ROM hash.
        val report = model.formatSanitizedBugReport()
        for (row in model.sections.flatMap { it.rows }) assertTrue(row.label, "**${row.label}:** ${row.value}" in report)
        assertFalse(report.contains(sha))
        assertTrue(report.contains("0123456789abcdef0123456789abcdef01234567"))
        assertFalse("clean input must not be redacted", report.contains("[redacted]"))
    }

    @Test
    fun communityReportDisclosesTheManifestIdWithoutTheAuthorsText() {
        val profile = CommunityManifestFixtures.manifest().toProfile()
        val compatibility = RomCompatibility.communityUnverified(
            profile, sha, ProfileMatchMethod.FILENAME_KEYWORD, RomCompatibility.unsupported(sha)
        )
        val model = DiagnosticsInspectorModel(
            snapshot(), gba, profile, RuntimeRomTrust.from(compatibility, sha), RaSessionState()
        )
        assertEquals("community manifest `starlight-saga`", model.value("Game", "Profile"))
        assertEquals("COMMUNITY_UNVERIFIED", model.value("Game", "Compatibility"))
        assertFalse(model.formatSanitizedBugReport().contains(profile.name))
    }

    @Test
    fun hostileInputsNeverReachTheReport() {
        val account = "canary_player"
        val report = DiagnosticsInspectorModel(
            snapshot(
                model = "Thor dylan@example.com\n- **Injected:** row",
                core = "mGBA at /data/app/com.dualdex/lib/My Core.so",
                title = "/storage/emulated/0/ROMs/Private Name.gba"
            ),
            gba,
            fireRed.copy(name = "content://com.android.providers/document/primary%3AROMs%2FSecret.gba"),
            trust(),
            RaSessionState(
                account = RaAccountStatus.SIGNED_IN,
                username = account,
                richPresence = "canary presence",
                message = "token=canarytoken for $account"
            )
        ).formatSanitizedBugReport()
        for (leak in listOf(
            account, "canary", "dylan", "example.com", "/data/", "My Core", "/storage", "Private Name",
            "content://", "Secret", "ROMs"
        )) assertFalse("leaked $leak:\n$report", report.contains(leak))
        assertFalse("line breaks must not forge rows", report.lines().any { it.startsWith("- **Injected") })
    }

    @Test
    fun unverifiedUnidentifiedAndMissingGamesClaimNothing() {
        val unverified = DiagnosticsInspectorModel(
            snapshot(), gba, fireRed, trust(method = ProfileMatchMethod.HEADER_TITLE), RaSessionState()
        )
        assertEquals("RECOGNIZED_UNVERIFIED", unverified.value("Game", "Compatibility"))
        assertEquals("Blocked", unverified.value("Game", "Live memory reads"))
        assertTrue(unverified.value("Calculator", "Tier").startsWith("Untiered"))

        val unidentified = DiagnosticsInspectorModel(
            snapshot(), null, RomHackProfile.UNSUPPORTED, RuntimeRomTrust(activeRomSha256 = sha), RaSessionState()
        )
        assertEquals("Not determined", unidentified.value("Game", "Compatibility"))
        assertEquals("Unavailable", unidentified.value("Calculator", "Tier"))

        val none = DiagnosticsInspectorModel(
            snapshot(), null, RomHackProfile.UNSUPPORTED, RuntimeRomTrust(), RaSessionState()
        )
        assertEquals("No game loaded", none.value("Game", "ROM"))
        assertEquals("None", none.value("RetroAchievements", "Locked assists"))
    }

    @Test
    fun consoleComesFromTheSessionCacheAndIsUnknownWhenAmbiguous() {
        val dir = temp.root
        assertNull(DiagnosticsInspectorModel.systemOfCachedRom(dir, sha))
        File(dir, "$sha.gbc").writeText("x")
        assertEquals(SystemId.GBC, DiagnosticsInspectorModel.systemOfCachedRom(dir, sha.uppercase())?.id)
        File(dir, "$sha.gba").writeText("x")
        assertNull(DiagnosticsInspectorModel.systemOfCachedRom(dir, sha))
    }

    @Test
    fun shortHashRejectsAnythingThatIsNotASha256() {
        assertEquals("Unavailable", DiagnosticsInspectorModel.shortHash(null))
        assertEquals("Unavailable", DiagnosticsInspectorModel.shortHash("/storage/emulated/0/a.gba"))
    }

    @Test
    fun everyHostileInputIsRemovedFromTheFinalReport() {
        for (input in HOSTILE_DIAGNOSTICS_INPUTS) {
            val report = DiagnosticsInspectorModel(
                snapshot(model = input, core = input, title = input), gba, fireRed.copy(name = input), trust(),
                RaSessionState()
            ).formatSanitizedBugReport()
            assertFalse("leaked from <$input>:\n$report", report.contains("canary"))
            assertTrue(report.contains("**Device:** [redacted]"))
            assertTrue("other rows must survive", report.contains("- **ROM SHA-256 (short):** 3d0c79f16270"))
        }
    }

    @Test
    fun pendingHardcoreProtectionIsNotReportedAsTracking() {
        val model = DiagnosticsInspectorModel(
            snapshot(), gba, fireRed, trust(),
            RaSessionState(hardcoreRequested = true, hardcorePolicy = RaHardcorePolicy(true), canRetrySignIn = true)
        )
        assertTrue(model.value("RetroAchievements", "Hardcore active").startsWith("Pending"))
        assertTrue(model.value("RetroAchievements", "Locked assists").startsWith("Cheats"))
    }

    @Test
    fun reportUsesTheVerdictTheSessionPublished() {
        // An unknown retail-sized build, opened without a title, that only its header identifies.
        val rom = temp.newFile("unknown.gba")
        RandomAccessFile(rom, "rw").use {
            it.setLength(16L * 1024 * 1024)
            it.seek(0xA0)
            it.write("POKEMON FIREBPRE".toByteArray())
        }
        val profiles = ProfileLoader.loadAllProfiles(
            listOf("src/main/assets/profiles", "app/src/main/assets/profiles").map(::File).first { it.isDirectory }
        )
        fun detect(title: String?) =
            RomSessionManager.detectSessionCompatibility(rom, gba, "ab".repeat(32), profiles, title, null)
        val (compatibility, title) = detect(null)
        assertEquals(ProfileMatchMethod.HEADER_TITLE, compatibility.matchMethod)
        // Why diagnostics must not detect again: the derived display name changes the answer.
        assertEquals(ProfileMatchMethod.FILENAME_KEYWORD, detect(title).first.matchMethod)

        val viewModel = CompanionViewModel()
        val identity = RomIdentity("ab".repeat(32), title)
        viewModel.setRomSession(compatibility, identity)
        val verdict = viewModel.romSessionVerdict()
        assertEquals(identity, verdict.identity)
        val model = DiagnosticsInspectorModel(snapshot(), gba, verdict.profile, verdict.trust, RaSessionState())
        assertEquals("HEADER_TITLE", model.value("Game", "Detected by"))
        assertEquals("RECOGNIZED_UNVERIFIED", model.value("Game", "Compatibility"))

        // The published verdict stands even when the console cannot be read back from the cache.
        val noConsole = DiagnosticsInspectorModel(snapshot(), null, verdict.profile, verdict.trust, RaSessionState())
        assertEquals("Unknown", noConsole.value("Game", "Console"))
        assertEquals("HEADER_TITLE", noConsole.value("Game", "Detected by"))
    }

    /**
     * A real coordinator, view model, and RetroAchievements service, driven in the order
     * [RomSessionManager] switches ROMs. The service only advances in [catchUpAchievements].
     */
    private inner class Session(signedIn: Boolean = false) {
        val core = LibretroCoreCoordinator(bridge = object : LibretroCoreBridge {})
        val viewModel = CompanionViewModel(coreCoordinator = core)
        val a = RomIdentity("a".repeat(64), "a")
        val b = RomIdentity("b".repeat(64), "b")
        val collected = mutableListOf<String?>()
        val native = RetroAchievementsTest.FakeRaNativeBackend().apply { loginStatus = 2 } // NATIVE_READY
        val achievements = RetroAchievementsService(
            core,
            RaTokenStore(RomDurableResumeTest.FakeSharedPreferences()).apply {
                if (signedIn) save(RaCredentials("player", "saved-token"))
            },
            SettingsManager(RomDurableResumeTest.FakeSharedPreferences()).apply { retroAchievementsHardcore = true },
            native,
            autoStart = false
        )

        fun catchUpAchievements() = runBlocking { achievements.drainForTest() }

        fun sample() = DiagnosticsSession.sample(viewModel, achievements)

        /** The RetroAchievements rows of a report, or null when collection failed closed. */
        fun achievementRows(during: () -> Unit = {}): Map<String, String>? =
            DiagnosticsInspectorModel.collectForStableSession(::sample) {
                during()
                DiagnosticsInspectorModel(snapshot(), gba, it.verdict.profile, it.verdict.trust, it.achievements)
                    .sections.single { section -> section.title == "RetroAchievements" }
                    .rows.associate { row -> row.label to row.value }
            }

        fun load(identity: RomIdentity) {
            core.unloadRom()
            assertTrue(core.loadVerifiedRom("${identity.displayName}.gba", identity))
        }

        fun publish(identity: RomIdentity) =
            viewModel.setRomSession(
                RomCompatibility(
                    status = RomCompatibilityStatus.UNSUPPORTED,
                    profile = RomHackProfile.UNSUPPORTED,
                    detectedProfile = null,
                    matchMethod = ProfileMatchMethod.DEFAULT_FALLBACK,
                    sha256 = identity.sha256,
                    reason = "test"
                ),
                identity
            )

        fun collect(during: () -> Unit = {}): String? = DiagnosticsInspectorModel.collectForStableSession(::sample) {
            val name = it.verdict.identity?.displayName
            collected += name
            during()
            name ?: "none"
        }
    }

    @Test
    fun collectionThatSpansARomSwitchIsDiscarded() {
        val session = Session()
        session.load(session.a)
        session.publish(session.a)
        assertEquals("b", session.collect {
            if (session.collected.size == 1) {
                session.load(session.b)
                session.publish(session.b)
            }
        })
        assertEquals(listOf("a", "b"), session.collected)
        // A session that never settles is reported as such instead of guessed at.
        assertNull(session.collect { session.load(session.b) })
    }

    @Test
    fun coreThatAdvancesBeforeTheVerdictIsPublishedIsDiscarded() {
        val session = Session()
        assertEquals("none", session.collect())
        session.load(session.a)
        assertNull("first load is not published yet", session.collect())
        session.publish(session.a)
        assertEquals("a", session.collect())

        // The core moves to B during collection while the view model still publishes A.
        session.collected.clear()
        assertNull(session.collect { session.load(session.b) })
        assertEquals("only the attempt that started on A may run", listOf<String?>("a"), session.collected)
        assertEquals(session.a, session.viewModel.romSessionVerdict().identity)

        // Collection that starts inside the window: before and after agree, but on different games.
        session.collected.clear()
        assertNull(session.collect())
        assertTrue(session.collected.isEmpty())

        session.publish(session.b)
        assertEquals("b", session.collect())

        // Close Game unloads the core before it clears the session.
        session.core.unloadRom()
        assertNull(session.collect())
        session.viewModel.clearRomSession()
        assertEquals("none", session.collect())
    }

    @Test
    fun reloadingTheSameRomDuringCollectionIsDiscarded() {
        val session = Session()
        session.load(session.a)
        session.publish(session.a)
        assertEquals("a", session.collect { if (session.collected.size == 1) session.load(session.a) })
        assertEquals(listOf<String?>("a", "a"), session.collected)
    }

    @Test
    fun achievementsOfAnEarlierGameNeverReachTheReport() {
        val session = Session(signedIn = true)
        val a = session.a.copy(md5 = "a".repeat(32))
        val b = session.b.copy(md5 = "b".repeat(32))
        val unlocked = arrayOf<String?>("1", "First", "", "5", "1", "0", null, "0")
        val locked = arrayOf<String?>("2", "Second", "", "5", "0", "0", null, "0")
        session.catchUpAchievements()

        session.load(a)
        session.publish(a)
        session.native.gameStatus = 2 // NATIVE_ACTIVE
        session.native.achievementFields = unlocked + locked
        session.catchUpAchievements()
        val rowsOfA = session.achievementRows()!!
        assertEquals("Yes", rowsOfA["Hardcore active"])
        assertEquals(RaScreenModel.progress(session.achievements.state.value.achievements).label, rowsOfA["Set"])

        // Core and view model agree on B while the service still publishes A's set.
        session.load(b)
        session.publish(b)
        assertEquals(2, session.achievements.state.value.achievements.size)
        assertNull(session.achievementRows())

        session.native.gameStatus = 3 // NATIVE_NO_SET
        session.catchUpAchievements()
        val rowsOfB = session.achievementRows()!!
        assertEquals("No set for this ROM", rowsOfB["Set"])
        assertEquals("No", rowsOfB["Hardcore active"])

        // Reloading the same ROM is a new load, too.
        session.load(b)
        assertNull(session.achievementRows())
        session.catchUpAchievements()
        assertEquals(rowsOfB, session.achievementRows())

        // Close Game: the host unloads the native set together with the ROM.
        session.core.unloadRom()
        session.native.gameStatus = 0 // NATIVE_NONE
        session.viewModel.clearRomSession()
        assertNull(session.achievementRows())
        session.catchUpAchievements()
        assertEquals("None", session.achievementRows()!!["Set"])
        assertFalse(
            "a set cannot belong to an unloaded game",
            session.sample().run { copy(achievements = achievements.copy(game = RaGameStatus.ACTIVE)) }.isConsistent
        )
    }

    @Test
    fun achievementProgressDuringCollectionKeepsTheSampledState() {
        val session = Session(signedIn = true)
        val a = session.a.copy(md5 = "a".repeat(32))
        session.load(a)
        session.publish(a)
        session.catchUpAchievements()
        var attempts = 0
        val rows = session.achievementRows {
            attempts++
            session.native.gameStatus = 2 // NATIVE_ACTIVE
            session.catchUpAchievements()
        }
        assertEquals("Looking up", rows!!["Set"])
        assertEquals(1, attempts)
        assertEquals(RaGameStatus.ACTIVE, session.achievements.state.value.game)
    }

    @Test
    fun signedOutPlayersCanCollectForEveryGame() {
        val session = Session()
        val a = session.a.copy(md5 = "a".repeat(32))
        val b = session.b.copy(md5 = "b".repeat(32))
        assertEquals("Signed out", session.achievementRows()!!["Account"])
        for (rom in listOf(a, b)) {
            session.load(rom)
            session.publish(rom)
            assertNull(session.achievementRows())
            session.catchUpAchievements()
            assertEquals("Signed out", session.achievementRows()!!["Account"])
        }

        // The game closes before the service gets to a sign-in requested while it ran.
        session.native.loginStatus = 1 // Still pending
        session.achievements.signIn("player", "pw".encodeToByteArray())
        session.core.unloadRom()
        session.viewModel.clearRomSession()
        session.catchUpAchievements()
        assertEquals("Signing in", session.achievementRows()!!["Account"])
    }
}
