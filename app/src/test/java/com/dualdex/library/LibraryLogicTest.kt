package com.dualdex.library

import com.dualdex.community.CommunityManifestFixtures
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackProfile
import com.dualdex.system.SystemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryLogicTest {

    @Test fun scanCacheRejectsLegacyAndOldVersionEntries() {
        val file = File(tmp.root, "old-cache.json")
        val entry = """{"p1":{"size":10,"mtime":100,"sha256":"aa","status":"VERIFIED","profile":"FireRed","name":"a.gba"}}"""
        file.writeText(entry)
        assertNull(RomScanCache(file, emptyList()).lookup("p1", 10, 100, "a.gba"))
        file.writeText("""{"version":${RomScanCache.FORMAT_VERSION - 1},"entries":$entry}""")
        assertNull(RomScanCache(file, emptyList()).lookup("p1", 10, 100, "a.gba"))
        file.writeText("""{"version":${RomScanCache.FORMAT_VERSION},"entries":$entry}""")
        assertNull(RomScanCache(file, emptyList()).lookup("p1", 10, 100, "a.gba"))
        file.writeText("""{"version":${RomScanCache.FORMAT_VERSION},"profileFingerprint":"${RomScanCache.fingerprint(emptyList())}","entries":$entry}""")
        assertEquals("FireRed", RomScanCache(file, emptyList()).lookup("p1", 10, 100, "a.gba")?.profileName)
    }
    @get:Rule val tmp = TemporaryFolder()

    // --- updater ---

    @Test fun semverCompare() {
        assertTrue(UpdateChecker.compareVersions("v1.0.0", "0.9.0") > 0)
        assertEquals(0, UpdateChecker.compareVersions("v1.2", "1.2.0"))
        assertTrue(UpdateChecker.compareVersions("1.10.0", "1.9.9") > 0)
        assertTrue(UpdateChecker.compareVersions("0.9.0", "0.9.0-dev") > 0)
        assertTrue(UpdateChecker.compareVersions("v0.9.0-beta.1", "0.9.0") < 0)
    }

    private fun release(tag: String, draft: Boolean = false, pre: Boolean = false, apk: Boolean = true) = """
        {"tag_name":"$tag","name":"$tag","body":"notes","draft":$draft,"prerelease":$pre,
         "assets":[${if (apk) """{"name":"dualdex-$tag.apk","browser_download_url":"https://x/$tag.apk","size":42}""" else """{"name":"src.zip","browser_download_url":"u","size":1}"""}]}
    """

    @Test fun selectsNewestStableReleaseWithApk() {
        val json = "[" + listOf(
            release("v2.0.0", draft = true),
            release("v1.5.0", pre = true),
            release("v1.4.0", apk = false),
            release("v1.2.0"),
            release("v1.3.0"),
            release("v0.8.0")
        ).joinToString(",") + "]"
        val update = UpdateChecker.selectUpdate(json, "0.9.0-dev")!!
        assertEquals("v1.3.0", update.tag)
        assertEquals("dualdex-v1.3.0.apk", update.apkName)
        assertEquals(42L, update.apkSize)
        assertNull(UpdateChecker.selectUpdate(json, "1.3.0"))
    }

    // --- frontend extras ---

    @Test fun frontendReferencePrefersDataThenExtrasInOrder() {
        assertEquals("content://a", FrontendLaunch.romReference("content://a", mapOf("rom" to "/b")))
        assertEquals("/r", FrontendLaunch.romReference(null, mapOf("path" to "/p", "rom" to "/r")))
        assertEquals("/p", FrontendLaunch.romReference("", mapOf("ROM" to " ", "path" to "/p")))
        assertNull(FrontendLaunch.romReference(null, mapOf("other" to "/x")))
        assertEquals("/sd/My Game.gba", FrontendLaunch.filesystemPath("file:///sd/My%20Game.gba"))
        assertNull(FrontendLaunch.filesystemPath("content://x/y"))
        assertEquals("Emerald.gba", FrontendLaunch.displayName("content://prov/tree/primary%3AROMs%2FEmerald.gba"))
    }

    @Test fun frontendDisplayNameAndSystemDetectionCoverEverySystem() {
        assertEquals("Crystal.gbc", FrontendLaunch.displayName("content://prov/tree/primary%3AROMs%2FCrystal.gbc"))
        assertEquals("Red.gb", FrontendLaunch.displayName("/sd/roms/Red.gb"))
        assertEquals("Platinum.nds", FrontendLaunch.displayName("file:///sd/roms/Platinum.nds"))
        assertEquals("frontend_rom.gba", FrontendLaunch.displayName("content://prov/"))
        assertEquals("frontend_rom.gba", FrontendLaunch.displayName("content://prov/", SystemId.GBA))
        assertEquals("frontend_rom.gb", FrontendLaunch.displayName("content://prov/", SystemId.GB))
        assertEquals("frontend_rom.gbc", FrontendLaunch.displayName("content://prov/", SystemId.GBC))
        assertEquals("frontend_rom.nds", FrontendLaunch.displayName("content://prov/", SystemId.NDS))

        assertEquals(SystemId.GBA, FrontendLaunch.detectSystem("content://prov/tree/primary%3AROMs%2FEmerald.gba")?.id)
        assertEquals(SystemId.GBA, FrontendLaunch.detectSystem("/sd/roms/Emerald.BIN")?.id)
        assertEquals(SystemId.GB, FrontendLaunch.detectSystem("file:///sd/My%20Roms/Red.gb")?.id)
        assertEquals(SystemId.GBC, FrontendLaunch.detectSystem("content://prov/tree/primary%3AROMs%2FCrystal.GBC")?.id)
        assertEquals(SystemId.NDS, FrontendLaunch.detectSystem("/sd/roms/Platinum.nds")?.id)
        assertNull(FrontendLaunch.detectSystem("content://prov/document/msf%3A1234"))
        assertNull(FrontendLaunch.detectSystem("/sd/roms/Emerald.sav"))
        assertNull(FrontendLaunch.detectSystem("/sd/roms/Emerald.gba.bak"))
        assertNull(FrontendLaunch.detectSystem("content://prov/"))
    }

    @Test fun frontendNamesSurviveLiteralPercentPlusDotSegmentsAndQueries() {
        // Plain paths are never percent-decoded, so a literal '%' cannot throw.
        assertEquals("/sd/roms/Pokemon 100%.gbc", FrontendLaunch.filesystemPath("/sd/roms/Pokemon 100%.gbc"))
        assertEquals("Pokemon 100_.gbc", FrontendLaunch.displayName("/sd/roms/Pokemon 100%.gbc"))
        assertEquals(SystemId.GBC, FrontendLaunch.detectSystem("/sd/roms/Pokemon 100%.gbc")?.id)
        assertEquals("/sd/roms/Crystal+.gbc", FrontendLaunch.filesystemPath("/sd/roms/Crystal+.gbc"))
        assertEquals("Crystal_.gbc", FrontendLaunch.displayName("/sd/roms/Crystal+.gbc"))
        assertEquals(SystemId.GBC, FrontendLaunch.detectSystem("/sd/roms/Crystal+.gbc")?.id)

        // file:// URIs decode only valid escapes and keep '+'.
        assertEquals("/sd/roms/Pokemon 100%.gbc", FrontendLaunch.filesystemPath("file:///sd/roms/Pokemon%20100%.gbc"))
        assertEquals("/sd/roms/Crystal+.gbc", FrontendLaunch.filesystemPath("file:///sd/roms/Crystal+.gbc"))
        assertEquals("/sd/roms/Crystal.gbc", FrontendLaunch.filesystemPath("file:///sd/roms/Crystal.gbc?x=1#top"))

        // Dot segments are no name at all.
        assertEquals("frontend_rom.gba", FrontendLaunch.displayName("file:///sd/roms/.."))
        assertEquals("frontend_rom.gba", FrontendLaunch.displayName("file:///sd/roms/."))
        assertEquals("frontend_rom.gbc", FrontendLaunch.displayName("/sd/roms/..", SystemId.GBC))
        assertNull(FrontendLaunch.detectSystem("file:///sd/roms/.."))

        // Query and fragment are not part of the name.
        assertEquals("Crystal.gbc", FrontendLaunch.displayName("content://prov/roms/Crystal.gbc?inline=1"))
        assertEquals(SystemId.GBC, FrontendLaunch.detectSystem("content://prov/roms/Crystal.gbc?inline=1")?.id)
        assertEquals(SystemId.NDS, FrontendLaunch.detectSystem("file:///sd/Platinum.nds#v1")?.id)
    }

    @Test fun copyIfChangedSkipsMatchingBytes() {
        val target = File(tmp.root, "out/rom.gba")
        val a = byteArrayOf(1, 2, 3)
        assertTrue(FrontendLaunch.copyIfChanged({ a.inputStream() }, 3, target))
        assertFalse(FrontendLaunch.copyIfChanged({ a.inputStream() }, 3, target))
        assertTrue(FrontendLaunch.copyIfChanged({ byteArrayOf(1, 2, 4).inputStream() }, 3, target))
        assertEquals(listOf<Byte>(1, 2, 4), target.readBytes().toList())
    }

    // --- scan cache ---

    @Test fun scanCacheInvalidatesOnSizeOrMtimeAndPrunes() {
        val file = File(tmp.root, "cache.json")
        RomScanCache(file, emptyList()).apply {
            put(ScanVerdict("p1", 10, 100, "aa", RomCompatibilityStatus.VERIFIED, "Emerald", "a.gba"))
            put(ScanVerdict("p2", 10, 100, "bb", RomCompatibilityStatus.UNSUPPORTED, "", "a.gba"))
            retainAndSave(setOf("p1"))
        }
        val reloaded = RomScanCache(file, emptyList())
        assertEquals("Emerald", reloaded.lookup("p1", 10, 100, "a.gba")?.profileName)
        assertNull(reloaded.lookup("p1", 11, 100, "a.gba"))
        assertNull(reloaded.lookup("p1", 10, 101, "a.gba"))
        assertNull(reloaded.lookup("p1", 10, 100, "renamed.gba"))
        assertNull(reloaded.lookup("p2", 10, 100, "a.gba"))
        assertTrue(RomScanCache.isRomName("x.GBA") && !RomScanCache.isRomName("x.sav"))
    }

    /** A provider may keep the URI, size and mtime of a renamed document, yet its name is detection evidence. */
    @Test fun renamingADocumentBehindAStableUriRunsDetectionAgain() {
        val community = CommunityManifestFixtures.manifest(
            listOf("detection", mapOf("headerKeywords" to listOf("Starlight Saga")))
        ).toProfile()
        val profiles = CommunityManifestFixtures.builtIns + community
        val uri = "content://prov/document/42"
        for ((index, names) in listOf(
            listOf("Starlight Saga.gba", "Other.gba"), listOf("Other.gba", "Starlight Saga.gba")
        ).withIndex()) {
            val file = File(tmp.root, "rename-$index.json")
            var reads = 0
            // Every scan starts from the cache file, as the app does.
            fun scan(name: String): ScanVerdict {
                val cache = RomScanCache(file, profiles)
                val verdict = LibraryScanner.verdictFor(cache, profiles, uri, name, 4096, 100) {
                    reads++
                    ByteArray(4096).inputStream()
                }
                cache.retainAndSave(setOf(uri))
                return requireNotNull(verdict)
            }
            for ((renames, name) in names.withIndex()) {
                repeat(2) {
                    val verdict = scan(name)
                    val matches = name == "Starlight Saga.gba"
                    assertEquals(name, if (matches) community.name else "", verdict.profileName)
                    assertEquals(name, matches, verdict.status == RomCompatibilityStatus.COMMUNITY_UNVERIFIED)
                }
                assertEquals("only a rename reads the ROM again", renames + 1, reads)
            }
        }
    }

    @Test fun romNamesCoverEverySystemAndStillRejectNonRoms() {
        for (name in listOf(
            "x.gba", "x.agb", "x.bin", "x.gb", "x.sgb", "x.gbc", "x.nds",
            "X.GB", "X.Gbc", "X.NDS", "Pokemon.Crystal.gbc", ".hidden.gba"
        )) {
            assertTrue(name, RomScanCache.isRomName(name))
        }
        for (name in listOf(
            "", " ", "x", "gba", "x.", ".gba", ".gb", ".nds", "x.sav", "x.srm", "x.tmp", "x.bak",
            "x.txt", "x.gba.bak", "x.gbc.tmp", "x.nds.sav", "x.zip", ".dualdex_patch_tok.tmp"
        )) {
            assertFalse(name, RomScanCache.isRomName(name))
        }
    }

    @Test fun scanCacheTracksProfileIdentityHashesAndVerificationWithoutVersionBump() {
        val file = File(tmp.root, "profile-cache.json")
        val profile = RomHackProfile.DEFAULT_FIRERED.copy(id = "unbound", gameDataPackId = "unbound_exact")
        val profiles = listOf(profile)
        RomScanCache(file, profiles).apply {
            put(ScanVerdict("p1", 10, 100, "aa", RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, "Unbound", "a.gba"))
            retainAndSave(setOf("p1"))
        }
        assertEquals("Unbound", RomScanCache(file, profiles.map { it.copy() }).lookup("p1", 10, 100, "a.gba")?.profileName)
        val changed = listOf(
            profile.copy(id = "other"),
            profile.copy(system = SystemId.GBC),
            profile.copy(gameCodes = listOf("CPUE")),
            profile.copy(sha256Hashes = listOf("aa")),
            profile.copy(isVerified = !profile.isVerified),
            profile.copy(memoryLayoutVerified = !profile.memoryLayoutVerified),
            profile.copy(battleStateReadVerified = !profile.battleStateReadVerified),
            profile.copy(interactiveControlsVerified = !profile.interactiveControlsVerified),
            profile.copy(gameDataPackId = "modern"),
            profile.copy(name = "Renamed"),
            profile.copy(headerTitles = listOf("NEW TITLE"))
        )
        for (revision in changed) {
            assertNull("changed profile $revision", RomScanCache(file, listOf(revision)).lookup("p1", 10, 100, "a.gba"))
        }
        assertNull(RomScanCache(file, emptyList()).lookup("p1", 10, 100, "a.gba"))
        assertNull(RomScanCache(file, profiles + profile.copy(id = "new")).lookup("p1", 10, 100, "a.gba"))
        assertEquals("Unbound", RomScanCache(file, profiles).lookup("p1", 10, 100, "a.gba")?.profileName)
    }

    @Test fun scanCacheFingerprintNormalizesHashCaseAndOrderButKeepsProfilePriority() {
        val a = RomHackProfile.DEFAULT_FIRERED.copy(sha256Hashes = listOf("BB", "aa"))
        val b = a.copy(id = "second")
        assertEquals(RomScanCache.fingerprint(listOf(a)),
            RomScanCache.fingerprint(listOf(a.copy(sha256Hashes = listOf("AA", "bb")))))
        assertFalse(RomScanCache.fingerprint(listOf(a, b)) == RomScanCache.fingerprint(listOf(b, a)))
    }

    // --- ROM info ---

    @Test fun headerAndChecksums() {
        val rom = ByteArray(0x200)
        "POKEMON EMER".toByteArray().copyInto(rom, 0xA0)
        "BPEE".toByteArray().copyInto(rom, 0xAC)
        "01".toByteArray().copyInto(rom, 0xB0)
        rom[0xBC] = 1
        "FLASH1M_V103".toByteArray().copyInto(rom, 0x1F0 - 4)
        val sums = RomInfo.checksums(rom.inputStream())
        assertEquals(GbaHeader("POKEMON EMER", "BPEE", "01", 1), sums.header)
        assertEquals("Flash 128 KB", sums.saveType)
        assertEquals(0x200L, sums.size)
        val crc = java.util.zip.CRC32().apply { update(rom) }.value
        assertEquals("%08x".format(crc), sums.crc32)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(rom).joinToString("") { "%02x".format(it) }
        assertEquals(sha, sums.sha256)
        assertEquals(40, sums.sha1.length)
        assertEquals("None detected", RomInfo.saveType(emptySet()))
    }
}
