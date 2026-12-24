package com.dualdex.library

import com.dualdex.emulator.RomDurableResumeTest
import com.dualdex.romhack.RomCompatibilityStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

class LibraryOnboardingAndIndexTest {

    @Test
    fun onboardingPolicyCoversRequiredGuidanceAndDismissal() {
        val visible = OnboardingPolicy.build(
            isOnboardingDismissed = false,
            dismissedInSession = false,
            hasConfiguredFolder = false
        )
        assertTrue(visible.isVisible)
        assertEquals("Choose ROM Folder", visible.primaryActionLabel)
        assertEquals("Settings", visible.settingsLinkLabel)
        assertEquals("Saves / Import .sav", visible.savesLinkLabel)
        assertEquals("Dismiss", visible.dismissLabel)

        val combinedText = visible.summaryPoints.joinToString("\n")
        assertTrue(combinedText.contains("No ROMs or BIOS", ignoreCase = true))
        for (extension in listOf(".gba", ".gb", ".gbc")) {
            assertTrue(extension, OnboardingPolicy.NO_ROMS_OR_BIOS_POINT.contains("$extension,") ||
                OnboardingPolicy.NO_ROMS_OR_BIOS_POINT.contains("$extension)"))
        }
        // The bundled core cannot run DS ROMs yet, so onboarding must not promise them.
        assertFalse(OnboardingPolicy.NO_ROMS_OR_BIOS_POINT.contains(".nds", ignoreCase = true))
        assertTrue(combinedText.contains(OnboardingPolicy.NO_ROMS_OR_BIOS_POINT))
        assertTrue(combinedText.contains("AYN Thor", ignoreCase = true))
        assertTrue(combinedText.contains("split-screen", ignoreCase = true))
        assertTrue(combinedText.contains("Unsupported or unverified", ignoreCase = true))
        assertTrue(combinedText.contains("fail-closed", ignoreCase = true))

        val withFolder = OnboardingPolicy.build(
            isOnboardingDismissed = false,
            dismissedInSession = false,
            hasConfiguredFolder = true
        )
        assertEquals("ROM Folder", withFolder.primaryActionLabel)

        assertFalse(
            OnboardingPolicy.build(
                isOnboardingDismissed = true,
                dismissedInSession = false
            ).isVisible
        )
        assertFalse(
            OnboardingPolicy.build(
                isOnboardingDismissed = false,
                dismissedInSession = true
            ).isVisible
        )
    }

    @Test
    fun duplicateDetectionGroupsAndFlagsIdenticalSha256PreservingDeterministicOrder() {
        val hashA = "A".repeat(64)
        val hashB = "b".repeat(64)
        val entries = listOf(
            RomLibraryIndex.LibraryEntryInput(
                title = "Emerald Copy",
                fileName = "Emerald (1).gba",
                uriString = "content://roms/emerald_1.gba",
                sizeFormatted = "16.0 MB",
                status = RomCompatibilityStatus.VERIFIED,
                sha256 = hashA.lowercase(Locale.US),
                profileName = "Emerald (Vanilla)"
            ),
            RomLibraryIndex.LibraryEntryInput(
                title = "Emerald",
                fileName = "Emerald.gba",
                uriString = "content://roms/emerald.gba",
                sizeFormatted = "16.0 MB",
                status = RomCompatibilityStatus.VERIFIED,
                sha256 = hashA,
                profileName = "Emerald (Vanilla)"
            ),
            RomLibraryIndex.LibraryEntryInput(
                title = "Unbound",
                fileName = "Unbound.gba",
                uriString = "content://roms/unbound.gba",
                sizeFormatted = "32.0 MB",
                status = RomCompatibilityStatus.RECOGNIZED_UNVERIFIED,
                sha256 = hashB,
                profileName = "Pokemon Unbound"
            ),
            RomLibraryIndex.LibraryEntryInput(
                title = "Uninspected",
                fileName = "Unknown.gba",
                uriString = "content://roms/unknown.gba",
                sizeFormatted = "8.0 MB",
                status = null,
                sha256 = "",
                profileName = ""
            )
        )

        val groups = RomLibraryIndex.groupDuplicatesBySha256(entries)
        assertEquals(1, groups.size)
        assertEquals(hashA.lowercase(Locale.US), groups[0].sha256)
        assertEquals(listOf("Emerald", "Emerald Copy"), groups[0].entries.map { it.title })

        val annotated = RomLibraryIndex.annotate(entries, lastPlayedLookup = { _, _ -> null })
        assertEquals(listOf("Emerald", "Emerald Copy", "Unbound", "Uninspected"), annotated.map { it.entry.title })
        assertTrue(annotated[0].isDuplicate)
        assertEquals(2, annotated[0].duplicateCount)
        assertTrue(annotated[1].isDuplicate)
        assertFalse(annotated[2].isDuplicate)
        assertFalse(annotated[3].isDuplicate)
    }

    @Test
    fun compatibilityBadgesAndHackVersionLabelsMatchContract() {
        assertEquals("Verified", RomLibraryIndex.compatibilityBadge(RomCompatibilityStatus.VERIFIED))
        assertEquals("Unverified", RomLibraryIndex.compatibilityBadge(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED))
        assertEquals("Unsupported", RomLibraryIndex.compatibilityBadge(RomCompatibilityStatus.UNSUPPORTED))
        assertEquals("Not inspected", RomLibraryIndex.compatibilityBadge(null))

        assertEquals(
            "Pokémon Heart & Soul v2.0.5",
            RomLibraryIndex.hackVersionLabel(RomCompatibilityStatus.VERIFIED, "Pokémon Heart & Soul v2.0.5")
        )
        assertEquals(
            "Pokemon Unbound",
            RomLibraryIndex.hackVersionLabel(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, "Pokemon Unbound")
        )
        assertNull(RomLibraryIndex.hackVersionLabel(RomCompatibilityStatus.UNSUPPORTED, "Unsupported ROM"))
        assertNull(RomLibraryIndex.hackVersionLabel(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, "Unsupported ROM"))
    }

    @Test
    fun lastPlayedPersistenceAndFormattingRespectReadOnlyAndPruneStaleUris() {
        val now = 1_760_000_000_000L
        assertNull(RomLibraryIndex.formatLastPlayed(null, now))
        assertEquals("Played just now", RomLibraryIndex.formatLastPlayed(now - 10_000L, now))
        assertEquals("Played 12m ago", RomLibraryIndex.formatLastPlayed(now - 12L * 60_000L, now))
        assertEquals("Played 4h ago", RomLibraryIndex.formatLastPlayed(now - 4L * 3_600_000L, now))
        assertEquals("Played yesterday", RomLibraryIndex.formatLastPlayed(now - 30L * 3_600_000L, now))
        assertEquals("Played 3d ago", RomLibraryIndex.formatLastPlayed(now - 3L * 86_400_000L, now))
        val older = RomLibraryIndex.formatLastPlayed(
            now - 14L * 86_400_000L,
            now,
            Locale.US,
            TimeZone.getTimeZone("UTC")
        )
        assertNotNull(older)
        assertTrue(older!!.startsWith("Played "))

        val prefs = RomDurableResumeTest.FakeSharedPreferences()
        val libraryPrefs = LibraryPrefs(prefs, isReadOnly = { false })
        val sha = "cd".repeat(32)
        libraryPrefs.recordLastPlayed("content://roms/a.gba", sha, now - 5_000L)
        assertEquals(now - 5_000L, libraryPrefs.lastPlayedAtMs("content://roms/a.gba", sha))
        // Lookup by matching SHA-256 works even across a renamed/different URI.
        assertEquals(now - 5_000L, libraryPrefs.lastPlayedAtMs("content://roms/b.gba", sha.uppercase(Locale.US)))

        libraryPrefs.addPersistedRomUri("content://roms/one.gba")
        libraryPrefs.addPersistedRomUri("content://roms/two.gba")
        assertEquals(listOf("content://roms/one.gba", "content://roms/two.gba"), libraryPrefs.persistedRomUris())
        assertEquals(1, libraryPrefs.prunePersistedRomUris(setOf("content://roms/one.gba")))
        assertEquals(listOf("content://roms/two.gba"), libraryPrefs.persistedRomUris())

        // Read-only schema mode blocks all LibraryPrefs writes.
        val readOnlyPrefs = LibraryPrefs(prefs, isReadOnly = { true })
        readOnlyPrefs.recordLastPlayed("content://roms/three.gba", "ef".repeat(32), now)
        readOnlyPrefs.addPersistedRomUri("content://roms/three.gba")
        readOnlyPrefs.prunePersistedRomUris(setOf("content://roms/two.gba"))
        readOnlyPrefs.setHidden("content://roms/two.gba", true)
        readOnlyPrefs.setCustomName("content://roms/two.gba", "Blocked")

        assertNull(readOnlyPrefs.lastPlayedAtMs("content://roms/three.gba", "ef".repeat(32)))
        assertEquals(listOf("content://roms/two.gba"), readOnlyPrefs.persistedRomUris())
        assertFalse(readOnlyPrefs.isHidden("content://roms/two.gba"))
        assertNull(readOnlyPrefs.customName("content://roms/two.gba"))
    }
}
