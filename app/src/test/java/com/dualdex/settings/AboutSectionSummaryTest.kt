package com.dualdex.settings

import com.dualdex.emulator.CoreLocator
import com.dualdex.emulator.CoreProvenance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AboutSectionSummaryTest {

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "LICENSE").isFile && File(it, "app/src/main/assets/profiles").isDirectory }
            ?: error("Could not locate repository root from ${System.getProperty("user.dir")}")

    @Test
    fun buildUsesProvidedBuildInfoAndCoreProvenanceVerbatim() {
        val coreSummary = CoreProvenance.diagnosticsSummary(
            cpuAbi = "arm64-v8a",
            locatedFilename = CoreLocator.CANONICAL_CORE_FILENAME,
            locatedSha256 = CoreProvenance.PINNED_SHA256_BY_ABI["arm64-v8a"]
        )
        val summary = AboutSectionSummary.build(
            versionName = "0.9.0-rc.42",
            versionCode = 42,
            buildType = "release",
            coreSummary = coreSummary
        )

        assertEquals("DualDex 0.9.0-rc.42", summary.appVersionLine)
        assertEquals("versionCode 42 · build type release", summary.buildMetaLine)
        assertTrue(summary.coreAttributionLine.contains("mGBA 0.11-1-e31759b"))
        assertTrue(summary.coreAttributionLine.contains("MPL-2.0"))
        assertTrue(summary.coreAttributionLine.contains("arm64-v8a"))
    }

    @Test
    fun licenseAttributionCoversMitAndMpl2WithoutClaimingGplv3Code() {
        val summary = AboutSectionSummary.build(
            versionName = "0.9.0-dev",
            versionCode = 1,
            buildType = "debug"
        )

        assertTrue(summary.licenseAttributionText.contains("DualDex: MIT License"))
        assertTrue(summary.licenseAttributionText.contains("MPL-2.0"))
        assertTrue(summary.licenseAttributionText.contains("rcheevos"))
        assertTrue(summary.licenseAttributionText.contains("QuickJS-NG"))
        assertTrue(summary.licenseAttributionText.contains("zero bundled ROMs", ignoreCase = true))
        assertFalse(summary.licenseAttributionText.contains("GPLv3", ignoreCase = true))
        assertFalse(summary.licenseAttributionText.contains("GPL", ignoreCase = true))
        assertTrue(summary.nonAffiliationNotice.contains("Nintendo"))
        assertTrue(summary.nonAffiliationNotice.contains("Game Freak"))
    }

    @Test
    fun offlinePrivacySummaryStatesZeroTelemetryAndOptInNetworking() {
        val summary = AboutSectionSummary.build(
            versionName = "0.9.0-dev",
            versionCode = 1,
            buildType = "debug"
        )

        assertTrue(summary.offlinePrivacySummary.contains("Zero telemetry", ignoreCase = true))
        assertTrue(summary.offlinePrivacySummary.contains("saves_v2/", ignoreCase = false))
        assertTrue(summary.offlinePrivacySummary.contains("cloud backup", ignoreCase = true))
        assertTrue(summary.offlinePrivacySummary.contains("RetroAchievements", ignoreCase = true))
        assertTrue(summary.offlinePrivacySummary.contains("GitHub Releases", ignoreCase = true))
        assertTrue(summary.offlinePrivacySummary.contains("Copy Diagnostics", ignoreCase = true))
    }

    @Test
    fun allActionLinksAreStrictHttpsToSonoranSolutionsAndMatchRepoFiles() {
        val root = repositoryRoot()
        val summary = AboutSectionSummary.build(
            versionName = "0.9.0-dev",
            versionCode = 1,
            buildType = "debug"
        )

        val expectedLabels = listOf("Report a Bug", "Compatibility Guide", "Privacy Policy")
        assertEquals(expectedLabels, summary.actionLinks.map { it.label })

        val urlsToVerify = summary.actionLinks.map { it.url } + AboutSectionSummary.LICENSE_URL
        for (url in urlsToVerify) {
            assertTrue("URL must start with https://github.com/Sonoran-Solutions/dualdex: $url",
                url.startsWith("https://github.com/Sonoran-Solutions/dualdex"))
            assertTrue("URL must pass strict external URL validation: $url",
                AboutSectionSummary.isAllowedExternalUrl(url))
            val repoRel = AboutSectionSummary.repoRelativePathFromBlobUrl(url)
            if (repoRel != null) {
                val targetFile = File(root, repoRel)
                assertTrue("Blob URL target must exist in repo: $repoRel", targetFile.isFile)
            }
        }

        assertFalse(AboutSectionSummary.isAllowedExternalUrl("http://github.com/Sonoran-Solutions/dualdex"))
        assertFalse(AboutSectionSummary.isAllowedExternalUrl("javascript:alert(1)"))
        assertFalse(AboutSectionSummary.isAllowedExternalUrl("https://evil.example/Sonoran-Solutions/dualdex"))
        assertFalse(AboutSectionSummary.isAllowedExternalUrl("https://github.com/Sonoran-Solutions/dualdex/blob/main/../../other-org/repo"))
        assertFalse(AboutSectionSummary.isAllowedExternalUrl("https://github.com:8443/Sonoran-Solutions/dualdex/issues/new"))
        assertFalse(AboutSectionSummary.isAllowedExternalUrl("https://github.com/Sonoran-Solutions/dualdex/settings"))
        val paddedPrivacyUrl = " ${AboutSectionSummary.PRIVACY_POLICY_URL} "
        assertFalse(AboutSectionSummary.isAllowedExternalUrl(paddedPrivacyUrl))
        assertEquals(null, AboutSectionSummary.repoRelativePathFromBlobUrl(paddedPrivacyUrl))
    }

    @Test
    fun settingsScreenViewContainsZeroRawDialogCalls() {
        val root = repositoryRoot()
        val settingsFile = File(root, "app/src/main/java/com/dualdex/companion/ui/SettingsScreenView.kt")
        assertTrue("SettingsScreenView.kt must exist", settingsFile.isFile)
        val source = settingsFile.readText()

        val forbiddenPatterns = listOf(
            Regex("\\bAlertDialog\\b"),
            Regex("\\bDialog\\("),
            Regex("\\bPopupWindow\\b"),
            Regex("\\bDialogFragment\\b"),
            Regex("WindowManager\\.addView"),
            Regex("\\.error\\s*="),
            Regex("\\bshowDialog\\b")
        )
        for (pattern in forbiddenPatterns) {
            assertFalse(
                "SettingsScreenView.kt must remain #178-safe (matched ${pattern.pattern})",
                pattern.containsMatchIn(source)
            )
        }
        assertNotNull(AboutSectionSummary.DEFAULT_ACTION_LINKS.firstOrNull { it.id == "privacy_policy" })
    }
}
