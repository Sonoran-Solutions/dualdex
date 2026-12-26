package com.dualdex

import com.dualdex.emulator.CoreLocator
import com.dualdex.emulator.CoreProvenance
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DiagnosticsFormatterTest {

    private val sampleSha256 =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private val dualDisplays = listOf(
        DisplayDescriptor(
            displayId = 0,
            isPresentationCategory = false,
            isDefaultDisplay = true,
            widthPx = 1920,
            heightPx = 1080
        ),
        DisplayDescriptor(
            displayId = 1,
            isPresentationCategory = true,
            isDefaultDisplay = false,
            widthPx = 1240,
            heightPx = 1080
        )
    )

    private fun commitSnapshot(sha: String) = DiagnosticsSnapshot(
        versionName = "0.9.0-dev",
        versionCode = 1,
        buildType = "debug",
        androidRelease = "14",
        androidSdkInt = 34,
        deviceManufacturer = "Acme",
        deviceModel = "Phone",
        cpuAbi = "arm64-v8a",
        displays = dualDisplays,
        activeRomSha256 = null,
        activeProfileId = null,
        activeProfileName = null,
        compatibilityStatus = null,
        exactRuntimeVerified = false,
        engine = null,
        baseGame = null,
        capabilities = CompanionCapabilitiesSummary(),
        gitCommitSha = sha
    )

    @Test
    fun format_buildCommit_rendersValidShaAndFallsBackToUnknown() {
        assertTrue(DiagnosticsFormatter.format(commitSnapshot("0123456789ab"))
            .contains("- **Build Commit:** 0123456789ab\n"))
        assertTrue(DiagnosticsFormatter.format(commitSnapshot("  ABCDEF1234AB "))
            .contains("- **Build Commit:** abcdef1234ab\n"))
        assertTrue(DiagnosticsFormatter.format(commitSnapshot(""))
            .contains("- **Build Commit:** unknown\n"))
        assertTrue(DiagnosticsFormatter.format(commitSnapshot("unknown"))
            .contains("- **Build Commit:** unknown\n"))
    }

    @Test
    fun format_buildCommit_rejectsInjectionAndControlCharacters() {
        val injected = "abc123\n- **Injected:** yes"
        val formatted = DiagnosticsFormatter.format(commitSnapshot(injected))
        assertTrue(formatted.contains("- **Build Commit:** unknown\n"))
        assertFalse(formatted.contains("Injected"))
        assertEquals("unknown", BuildInfoFormatter.commitLabel("abc\u0000def1234"))
        assertEquals("unknown", BuildInfoFormatter.commitLabel(null))
        assertEquals(
            "versionCode 1 · build type debug · commit 0123456789ab",
            BuildInfoFormatter.buildMetaLine(1, "debug", "0123456789ab")
        )
        assertEquals(
            "versionCode 1 · build type debug",
            BuildInfoFormatter.buildMetaLine(1, "debug")
        )
    }

    @Test
    fun format_reportsAndroidBackupStatusAndRedactsPaths() {
        val snapshot = commitSnapshot("0123456789ab")
        assertTrue(DiagnosticsFormatter.format(snapshot).contains("- **Android Backup:** not recorded"))
        assertTrue(DiagnosticsFormatter.format(snapshot.copy(androidBackupStatus = "over quota (bytes=5)"))
            .contains("- **Android Backup:** over quota (bytes=5)"))
        assertTrue(DiagnosticsFormatter.format(snapshot.copy(androidBackupStatus = "/data/x"))
            .contains("- **Android Backup:** [redacted]"))
    }

    @Test
    fun format_loadedVerifiedRom_includesRequiredFieldsAndCapabilities() {
        val snapshot = DiagnosticsSnapshot(
            versionName = "0.9.0-beta.1",
            versionCode = 7,
            buildType = "release",
            androidRelease = "14",
            androidSdkInt = 34,
            deviceManufacturer = "AYN",
            deviceModel = "Thor",
            cpuAbi = "arm64-v8a",
            displays = dualDisplays,
            activeRomSha256 = sampleSha256.uppercase(),
            activeProfileId = "heart_and_soul_205",
            activeProfileName = "Pokemon Heart & Soul 2.0.5",
            compatibilityStatus = RomCompatibilityStatus.VERIFIED,
            exactRuntimeVerified = true,
            engine = "pokeemerald-expansion",
            baseGame = "Emerald",
            capabilities = CompanionCapabilitiesSummary(
                liveMemoryRead = true,
                battleStateRead = true,
                interactiveBattleControls = true,
                battleAutoOpen = true,
                smartFastForward = false,
                moveTileDamage = true,
                moveTileEffectiveness = true
            ),
            coreVersion = CoreProvenance.diagnosticsSummary(
                "arm64-v8a",
                CoreLocator.CANONICAL_CORE_FILENAME,
                CoreProvenance.PINNED_SHA256_BY_ABI["arm64-v8a"]
            ),
            activeRomTitle = "Pokemon Heart & Soul"
        )

        val formatted = DiagnosticsFormatter.format(snapshot)

        assertTrue(formatted.contains("### DualDex Diagnostics"))
        assertTrue(formatted.contains("DualDex 0.9.0-beta.1 (versionCode 7, release)"))
        assertTrue(formatted.contains("- **Core:** mGBA 0.11-1-e31759b (libretro, commit e31759b, NDK r27c / clang 18.0.3, MPL-2.0, arm64-v8a)"))
        assertTrue(formatted.contains("14 (SDK 34)"))
        assertTrue(formatted.contains("AYN / Thor (ABI: arm64-v8a)"))
        assertTrue(formatted.contains("2 (id=0 1920x1080 [default], id=1 1240x1080 [presentation])"))
        assertTrue(formatted.contains("- **ROM Title:** Pokemon Heart & Soul"))
        assertTrue(formatted.contains("- **ROM SHA-256:** $sampleSha256"))
        assertTrue(formatted.contains("Pokemon Heart & Soul 2.0.5 (`heart_and_soul_205`)"))
        assertTrue(formatted.contains("VERIFIED (exactRuntimeVerified=true)"))
        assertTrue(formatted.contains("pokeemerald-expansion / Emerald"))
        assertTrue(
            formatted.contains(
                "Enabled: live_memory, battle_state, interactive_battle_controls, battle_auto_open, move_tile_damage, move_tile_effectiveness"
            )
        )
        assertTrue(formatted.contains("Disabled: smart_fast_forward"))
    }

    @Test
    fun format_unverifiedRom_reportsUnverifiedTrustAndDisabledMemoryCapabilities() {
        val snapshot = DiagnosticsSnapshot(
            versionName = "0.9.0-dev",
            versionCode = 1,
            buildType = "debug",
            androidRelease = "13",
            androidSdkInt = 33,
            deviceManufacturer = "AYANEO",
            deviceModel = "Pocket DS",
            cpuAbi = "arm64-v8a",
            displays = listOf(
                DisplayDescriptor(0, isPresentationCategory = true, isDefaultDisplay = true, widthPx = 1920, heightPx = 1080),
                DisplayDescriptor(1, isPresentationCategory = true, isDefaultDisplay = false, widthPx = 1600, heightPx = 1200)
            ),
            activeRomSha256 = sampleSha256,
            activeProfileId = "pokemon_unbound",
            activeProfileName = "Pokemon Unbound",
            compatibilityStatus = RomCompatibilityStatus.RECOGNIZED_UNVERIFIED,
            exactRuntimeVerified = false,
            engine = "CFRU",
            baseGame = "FireRed",
            capabilities = CompanionCapabilitiesSummary(
                liveMemoryRead = false,
                battleStateRead = false,
                interactiveBattleControls = false,
                battleAutoOpen = true,
                smartFastForward = false,
                moveTileDamage = true,
                moveTileEffectiveness = false
            )
        )

        val formatted = DiagnosticsFormatter.format(snapshot)

        assertTrue(formatted.contains("AYANEO / Pocket DS (ABI: arm64-v8a)"))
        assertTrue(formatted.contains("id=0 1920x1080 [default,presentation]"))
        assertTrue(formatted.contains("id=1 1600x1200 [presentation]"))
        assertTrue(formatted.contains("- **ROM SHA-256:** $sampleSha256"))
        assertTrue(formatted.contains("RECOGNIZED_UNVERIFIED (exactRuntimeVerified=false)"))
        assertTrue(formatted.contains("CFRU / FireRed"))
        assertTrue(formatted.contains("Enabled: battle_auto_open, move_tile_damage"))
        assertTrue(
            formatted.contains(
                "Disabled: live_memory, battle_state, interactive_battle_controls, smart_fast_forward, move_tile_effectiveness"
            )
        )
    }

    @Test
    fun format_noRomLoaded_emitsNoneWithoutLeakingPlaceholderMetadata() {
        val snapshot = DiagnosticsSnapshot(
            versionName = "0.9.0-dev",
            versionCode = 1,
            buildType = "debug",
            androidRelease = "14",
            androidSdkInt = 34,
            deviceManufacturer = "Google",
            deviceModel = "Pixel 8",
            cpuAbi = "arm64-v8a",
            displays = listOf(
                DisplayDescriptor(0, isPresentationCategory = false, isDefaultDisplay = true, widthPx = 2400, heightPx = 1080)
            ),
            activeRomSha256 = null,
            activeProfileId = "unsupported_rom",
            activeProfileName = "Unsupported ROM",
            compatibilityStatus = null,
            exactRuntimeVerified = false,
            engine = "Unknown",
            baseGame = "Unknown",
            capabilities = CompanionCapabilitiesSummary(),
            activeRomTitle = "Stale ROM Title"
        )

        val formatted = DiagnosticsFormatter.format(snapshot)

        assertTrue(formatted.contains("- **ROM Title:** none"))
        assertTrue(formatted.contains("- **ROM SHA-256:** none"))
        assertTrue(formatted.contains("- **Profile:** none"))
        assertTrue(formatted.contains("- **Compatibility:** none (no ROM loaded)"))
        assertTrue(formatted.contains("- **Engine / Base Game:** none"))
        assertTrue(formatted.contains("Enabled: none"))
        assertFalse(formatted.contains("Stale ROM Title"))
    }

    @Test
    fun format_redactsOrDropsPathAndUriValuesPassedIntoFields() {
        val leakyUri = "content://com.android.externalstorage.documents/tree/primary%3AROMs/emerald.gba"
        val leakyPath = "/storage/emulated/0/ROMs/secret_hack.gba"

        val snapshot = DiagnosticsSnapshot(
            versionName = "0.9.0-dev",
            versionCode = 1,
            buildType = "debug",
            androidRelease = "14",
            androidSdkInt = 34,
            deviceManufacturer = "AYN",
            deviceModel = "Thor",
            cpuAbi = "arm64-v8a",
            displays = dualDisplays,
            activeRomSha256 = leakyUri,
            activeProfileId = leakyPath,
            activeProfileName = "file:///sdcard/my_game.gba",
            compatibilityStatus = RomCompatibilityStatus.UNSUPPORTED,
            exactRuntimeVerified = false,
            engine = "Vanilla",
            baseGame = "Emerald",
            capabilities = CompanionCapabilitiesSummary()
        )

        val formatted = DiagnosticsFormatter.format(snapshot)

        assertFalse("Must not leak content URI", formatted.contains("content://"))
        assertFalse("Must not leak file URI", formatted.contains("file://"))
        assertFalse("Must not leak storage path", formatted.contains("/storage/"))
        assertFalse("Must not leak sdcard path", formatted.contains("/sdcard/"))
        assertFalse("Must not leak .gba filename", formatted.contains(".gba"))
        assertTrue(formatted.contains("- **ROM SHA-256:** none"))

        // Also test when SHA-256 IS valid, path-like strings in profile fields and ROM title are still redacted
        val validShaWithLeakyProfile = snapshot.copy(
            activeRomSha256 = sampleSha256,
            activeRomTitle = leakyPath
        )
        val formattedWithSha = DiagnosticsFormatter.format(validShaWithLeakyProfile)
        assertFalse(formattedWithSha.contains("file://"))
        assertFalse(formattedWithSha.contains("/storage/"))
        assertFalse(formattedWithSha.contains("/sdcard/"))
        assertFalse(formattedWithSha.contains(".gba"))
        assertFalse(formattedWithSha.contains("secret_hack"))
        assertTrue(formattedWithSha.contains("- **ROM Title:** [redacted]"))
        assertTrue(formattedWithSha.contains("[redacted]"))
    }

    @Test
    fun format_romTitle_handlesNullBlankAndStripsExtensionsSafely() {
        val baseSnapshot = DiagnosticsSnapshot(
            versionName = "0.9.0-dev",
            versionCode = 1,
            buildType = "debug",
            androidRelease = "14",
            androidSdkInt = 34,
            deviceManufacturer = "AYN",
            deviceModel = "Thor",
            cpuAbi = "arm64-v8a",
            displays = dualDisplays,
            activeRomSha256 = sampleSha256,
            activeProfileId = "vanilla_emerald",
            activeProfileName = "Pokemon Emerald",
            compatibilityStatus = RomCompatibilityStatus.VERIFIED,
            exactRuntimeVerified = true,
            engine = "Vanilla",
            baseGame = "Emerald",
            capabilities = CompanionCapabilitiesSummary()
        )

        val blankTitle = DiagnosticsFormatter.format(baseSnapshot.copy(activeRomTitle = "   "))
        assertTrue(blankTitle.contains("- **ROM Title:** none"))

        val nullTitle = DiagnosticsFormatter.format(baseSnapshot.copy(activeRomTitle = null))
        assertTrue(nullTitle.contains("- **ROM Title:** none"))

        val withExtension = DiagnosticsFormatter.format(baseSnapshot.copy(activeRomTitle = "Pokemon Emerald.gba"))
        assertTrue(withExtension.contains("- **ROM Title:** Pokemon Emerald"))
        assertFalse(withExtension.contains(".gba"))

        val withSavExtension = DiagnosticsFormatter.format(baseSnapshot.copy(activeRomTitle = "Pokemon Emerald.sav"))
        assertTrue(withSavExtension.contains("- **ROM Title:** Pokemon Emerald"))
        assertFalse(withSavExtension.contains(".sav"))

        val withContentUri = DiagnosticsFormatter.format(
            baseSnapshot.copy(activeRomTitle = "content://com.android.externalstorage.documents/document/primary%3Aemerald.gba")
        )
        assertTrue(withContentUri.contains("- **ROM Title:** [redacted]"))
        assertFalse(withContentUri.contains("content://"))
    }

    @Test
    fun format_coreVersion_handlesFallbackAndMissingCoreHonestly() {
        val missingCoreSnapshot = DiagnosticsSnapshot(
            versionName = "0.9.0-dev",
            versionCode = 1,
            buildType = "debug",
            androidRelease = "14",
            androidSdkInt = 34,
            deviceManufacturer = "AYN",
            deviceModel = "Thor",
            cpuAbi = "arm64-v8a",
            displays = dualDisplays,
            activeRomSha256 = null,
            activeProfileId = null,
            activeProfileName = null,
            compatibilityStatus = null,
            exactRuntimeVerified = false,
            engine = null,
            baseGame = null,
            capabilities = CompanionCapabilitiesSummary(),
            coreVersion = CoreProvenance.diagnosticsSummary("x86_64", null)
        )
        val formattedMissing = DiagnosticsFormatter.format(missingCoreSnapshot)
        assertTrue(formattedMissing.contains("- **Core:** missing (libmgba_libretro.so not found)"))
        assertEquals("missing (libmgba_libretro.so not found)", CoreProvenance.diagnosticsSummary())
        assertEquals("missing (libmgba_libretro.so not found)", CoreProvenance.diagnosticsSummary("x86_64", ""))
        assertEquals("missing (libmgba_libretro.so not found)", CoreProvenance.diagnosticsSummary("x86_64", null))

        assertEquals(
            "7f66653496d5b832e4a6de60f350327f91a900337d23dac87cd69bd9fa4848b4",
            CoreProvenance.PINNED_SHA256_BY_ABI["arm64-v8a"]
        )
        assertEquals(
            "80a9429e74ffb6d9b016e3f594e002f613ae1767be471e7466d138cca449896c",
            CoreProvenance.PINNED_SHA256_BY_ABI["x86_64"]
        )
        assertEquals(
            "mGBA 0.11-1-e31759b (libretro, commit e31759b, NDK r27c / clang 18.0.3, MPL-2.0, arm64-v8a)",
            CoreProvenance.diagnosticsSummary(
                "arm64-v8a",
                CoreLocator.CANONICAL_CORE_FILENAME,
                CoreProvenance.PINNED_SHA256_BY_ABI["arm64-v8a"]
            )
        )
        assertEquals(
            "mGBA 0.11-1-e31759b (libretro, commit e31759b, NDK r27c / clang 18.0.3, MPL-2.0, x86_64)",
            CoreProvenance.diagnosticsSummary(
                "x86_64",
                CoreLocator.CANONICAL_CORE_FILENAME,
                CoreProvenance.PINNED_SHA256_BY_ABI["x86_64"]
            )
        )

        // Unstripped jniLibs source digest must NOT be accepted as the runtime packaged APK binary.
        val unstrippedRuntimeSummary = CoreProvenance.diagnosticsSummary(
            "arm64-v8a",
            CoreLocator.CANONICAL_CORE_FILENAME,
            CoreProvenance.PINNED_UNSTRIPPED_SHA256_BY_ABI["arm64-v8a"]
        )
        assertEquals("mGBA (libretro, unverified binary: libmgba_libretro.so, arm64-v8a)", unstrippedRuntimeSummary)

        // Canonical filename WITHOUT verified digest must report unverified, never pinned provenance.
        val canonicalWithoutDigest = CoreProvenance.diagnosticsSummary("arm64-v8a", CoreLocator.CANONICAL_CORE_FILENAME, null)
        assertEquals("mGBA (libretro, unverified binary: libmgba_libretro.so, arm64-v8a)", canonicalWithoutDigest)
        assertFalse(canonicalWithoutDigest.contains(CoreProvenance.EMBEDDED_PROJECT_VERSION))
        assertFalse(canonicalWithoutDigest.contains(CoreProvenance.TOOLCHAIN_SUMMARY))

        // Malformed digests (wrong length or non-hex) must report unverified, never trusted.
        for (malformed in listOf("", "   ", "not-a-sha256", "g".repeat(64))) {
            val malformedSummary = CoreProvenance.diagnosticsSummary(
                "arm64-v8a",
                CoreLocator.CANONICAL_CORE_FILENAME,
                malformed
            )
            assertTrue("Expected unverified for malformed digest '$malformed'", malformedSummary.contains("unverified binary"))
            assertFalse(malformedSummary.contains(CoreProvenance.EMBEDDED_PROJECT_VERSION))
        }

        val fallbackSummary = CoreProvenance.diagnosticsSummary("unknown-abi", CoreLocator.DEV_FALLBACK_CORE_FILENAME)
        assertEquals("mGBA (libretro, unverified binary: mgba_libretro.so)", fallbackSummary)
        assertFalse(fallbackSummary.contains(CoreProvenance.EMBEDDED_PROJECT_VERSION))
        assertFalse(fallbackSummary.contains(CoreProvenance.TOOLCHAIN_SUMMARY))

        val tamperedCanonical = CoreProvenance.diagnosticsSummary(
            "arm64-v8a",
            CoreLocator.CANONICAL_CORE_FILENAME,
            "0".repeat(64)
        )
        assertTrue(tamperedCanonical.contains("unverified binary"))
        assertFalse(tamperedCanonical.contains(CoreProvenance.EMBEDDED_PROJECT_VERSION))

        val wrongAbiDigest = CoreProvenance.diagnosticsSummary(
            "arm64-v8a",
            CoreLocator.CANONICAL_CORE_FILENAME,
            CoreProvenance.PINNED_SHA256_BY_ABI["x86_64"]
        )
        assertTrue(wrongAbiDigest.contains("unverified binary"))
        assertFalse(wrongAbiDigest.contains(CoreProvenance.EMBEDDED_PROJECT_VERSION))

        // File-based verification hashes actual bytes and never leaks filesystem paths.
        val tempDir = Files.createTempDirectory("dualdex_core_prov_test_").toFile()
        try {
            val fakeCore = File(tempDir, CoreLocator.CANONICAL_CORE_FILENAME).apply {
                writeBytes("not-the-pinned-core".toByteArray())
            }
            val fileSummary = CoreProvenance.diagnosticsSummaryForFile(fakeCore, "arm64-v8a")
            assertEquals("mGBA (libretro, unverified binary: libmgba_libretro.so, arm64-v8a)", fileSummary)
            assertFalse(fileSummary.contains(tempDir.absolutePath))
            assertFalse(fileSummary.contains(CoreProvenance.EMBEDDED_PROJECT_VERSION))

            assertEquals(
                "missing (libmgba_libretro.so not found)",
                CoreProvenance.diagnosticsSummaryForFile(null, "arm64-v8a")
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun selectSafeRomTitle_neverLeaksPrivateLibraryFilename() {
        // Private filename "Alice-private-run.gba" -> library title "Alice-private-run" must NEVER appear.
        val unsupportedTitle = DiagnosticsFormatter.selectSafeRomTitle(
            headerTitle = null,
            profileId = RomHackProfile.UNSUPPORTED.id,
            profileName = RomHackProfile.UNSUPPORTED.name,
            compatibilityStatus = RomCompatibilityStatus.UNSUPPORTED
        )
        assertNull(unsupportedTitle)

        val unsupportedReport = DiagnosticsFormatter.format(
            DiagnosticsSnapshot(
                versionName = "0.9.0-dev",
                versionCode = 1,
                buildType = "debug",
                androidRelease = "14",
                androidSdkInt = 34,
                deviceManufacturer = "AYN",
                deviceModel = "Thor",
                cpuAbi = "arm64-v8a",
                displays = dualDisplays,
                activeRomSha256 = sampleSha256,
                activeProfileId = RomHackProfile.UNSUPPORTED.id,
                activeProfileName = RomHackProfile.UNSUPPORTED.name,
                compatibilityStatus = RomCompatibilityStatus.UNSUPPORTED,
                exactRuntimeVerified = false,
                engine = "Unknown",
                baseGame = "Unknown",
                capabilities = CompanionCapabilitiesSummary(),
                activeRomTitle = unsupportedTitle
            )
        )
        assertTrue(unsupportedReport.contains("- **ROM Title:** none"))
        assertFalse(unsupportedReport.contains("Alice-private-run"))

        // Internal 12-byte GBA header title is allowed even when profile is unsupported.
        assertEquals(
            "POKEMON EMER",
            DiagnosticsFormatter.selectSafeRomTitle(
                headerTitle = "POKEMON EMER",
                profileId = RomHackProfile.UNSUPPORTED.id,
                profileName = RomHackProfile.UNSUPPORTED.name,
                compatibilityStatus = RomCompatibilityStatus.UNSUPPORTED
            )
        )

        // Known bundled profile name is allowed when header title is unavailable.
        assertEquals(
            "Pokemon Emerald",
            DiagnosticsFormatter.selectSafeRomTitle(
                headerTitle = null,
                profileId = "vanilla_emerald",
                profileName = "Pokemon Emerald",
                compatibilityStatus = RomCompatibilityStatus.VERIFIED
            )
        )
    }

    @Test
    fun redactRemovesPathsUrisSecretsAndEmails() {
        // Each input hides the word "canary" somewhere it must not survive.
        val inputs = listOf(
            "Path: /storage/emulated/0/My canary Games/a.gba (16 MiB)",
            "opened/storage/1234-ABCD/canary",
            "/data/user/0/com.dualdex/files/canary",
            "/data",
            "see /home/canary/file and more canary",
            "C:\\Users\\canary\\rom.gba",
            "content://com.android.externalstorage.documents/tree/primary%3Acanary",
            "CONTENT://canary",
            "file:///sdcard/canary's ROMs/x.gba",
            "https://user:canary@example.com/x?y=1",
            "primary%3AROMs%2Fcanary",
            "content%3A%2F%2Fcanary",
            "last save canary Emerald.sav",
            "canary.ss3",
            "token=canary",
            "\"Token\": \"canary with spaces\"",
            "raSessionToken: canary",
            "password = canary horse battery",
            "api_key=canary",
            "API key: canary",
            "Cookie: a=b; PHPSESSID=canary",
            "Set-Cookie: canary",
            "Authorization: Bearer canary",
            "used bearer canary",
            "r=login2&u=canary&p=canary&t=canary",
            "mail first.canary+tag@sub.example.co.uk now",
            "canary@localhost",
            "key AbCd1234canaryEfGh5678IjKl90",
            "tok_live_51canary1234567890abcdef"
        )
        for (input in inputs) {
            val output = DiagnosticsFormatter.redact(input)
            assertFalse("leaked from <$input>: <$output>", output.contains("canary"))
            assertTrue("no marker for <$input>: <$output>", output.contains("[redacted]"))
            assertEquals("redaction must be stable", output, DiagnosticsFormatter.redact(output))
        }
    }

    @Test
    fun redactKeepsOrdinaryDiagnosticsAndOtherLines() {
        val report = """
            - **App:** DualDex 0.9.0-beta.1
            - **Commit:** 0123456789abcdef0123456789abcdef01234567
            - **Device:** AYN / Thor (ABI: arm64-v8a)
            - **Core:** mGBA 0.11-1-e31759b (libretro, commit e31759b, NDK r27c / clang 18.0.3, MPL-2.0, arm64-v8a)
            - **Engine / Base Game:** pokeemerald-expansion / Emerald
            - **Displays:** 2 (id=0 1920x1080 [default], id=1 1240x1080 [presentation])
        """.trimIndent()
        assertEquals(report, DiagnosticsFormatter.redact(report))
        assertEquals("a\n[redacted]\nb", DiagnosticsFormatter.redact("a\n/storage/x\nb"))
    }

    @Test
    fun redactHandlesLabelledQuotedMultilineAndWindowsInputs() {
        for (input in HOSTILE_DIAGNOSTICS_INPUTS) {
            val output = DiagnosticsFormatter.redact(input)
            assertFalse("leaked from <$input>: <$output>", output.contains("canary"))
            assertTrue("no marker for <$input>: <$output>", output.contains("[redacted]"))
            assertEquals("redaction must be stable", output, DiagnosticsFormatter.redact(output))
        }
        assertEquals("a\nt=[redacted]\nb", DiagnosticsFormatter.redact("a\nt=\ncanary\nb"))
    }

    @Test
    fun redactFieldSeesThroughInvisibleSeparators() {
        for (input in listOf("t\u00A0=\u00A0canary", "t\u200B=\u2028canary", "token\u0000: canary")) {
            assertEquals("[redacted]", DiagnosticsFormatter.redactField(input, "unknown"))
        }
        assertEquals("AYN Thor", DiagnosticsFormatter.redactField(" AYN\nThor ", "unknown"))
        assertEquals("unknown", DiagnosticsFormatter.redactField(" \n", "unknown"))
    }

    private fun settingsReport(title: String = "POKEMON EMER", hostile: String = "Thor") =
        DiagnosticsFormatter.format(
            commitSnapshot("0123456789ab").copy(
                deviceModel = hostile,
                deviceManufacturer = hostile,
                cpuAbi = hostile,
                androidRelease = hostile,
                buildType = hostile,
                versionName = hostile,
                coreVersion = hostile,
                activeRomSha256 = sampleSha256,
                activeProfileId = hostile,
                activeProfileName = hostile,
                engine = hostile,
                baseGame = hostile,
                activeRomTitle = title
            )
        )

    @Test
    fun format_redactsHostileTitlesAndMetadataButKeepsTheValidatedHash() {
        val email = settingsReport(title = "a@b.example")
        assertFalse(email.contains("a@b.example"))
        assertTrue(email.contains("- **ROM Title:** [redacted]\n"))
        val token = DiagnosticsFormatter.format(commitSnapshot("0123456789ab").copy(deviceModel = "token=canary"))
        assertFalse(token.contains("canary"))
        assertTrue(token.contains("- **Device:** Acme / [redacted] (ABI: arm64-v8a)\n"))

        for (input in HOSTILE_DIAGNOSTICS_INPUTS) {
            val report = settingsReport(title = input, hostile = input)
            assertFalse("leaked from <$input>:\n$report", report.contains("canary"))
            assertTrue(report.contains("- **ROM SHA-256:** $sampleSha256\n"))
            assertTrue(report.contains("- **Build Commit:** 0123456789ab\n"))
        }
    }

    @Test
    fun bundledProfileFieldsAreNeverRedacted() {
        val profiles = ProfileLoader.loadAllProfiles(
            listOf("src/main/assets/profiles", "app/src/main/assets/profiles").map(::File).first { it.isDirectory }
        )
        assertTrue(profiles.isNotEmpty())
        for (profile in profiles) {
            for (value in listOf(profile.id, profile.name, profile.engine, profile.baseGame)) {
                assertEquals(value, DiagnosticsFormatter.redactField(value, ""))
            }
        }
    }
}
