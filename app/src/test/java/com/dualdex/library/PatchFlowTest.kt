package com.dualdex.library

import android.net.FakeUri
import com.dualdex.community.CommunityManifestFixtures
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.SyncFailedException
import java.nio.channels.FileChannel
import java.nio.file.Path
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PatchFlowTest {

    @get:Rule val tmp = TemporaryFolder()

    private class FakeSafTarget(
        var writable: Boolean = true,
        val initialEntries: MutableMap<String, Pair<String, ByteArray>> = linkedMapOf(),
        var forcedCreateName: String? = null,
        var failWrite: Boolean = false,
        var renameMode: RenameMode = RenameMode.SUCCEED,
        /** When set, a successful rename reports this provider-chosen name instead of the requested one. */
        var forcedRenameName: String? = null
    ) : SafDocumentTarget {
        enum class RenameMode { SUCCEED, RETURN_NULL, THROW_UNSUPPORTED, RETURN_NON_GBA }

        val calls = mutableListOf<String>()
        val entries = initialEntries.toMutableMap()
        private var nextId = 1

        override fun canWrite(): Boolean = writable

        override fun listEntryNamesAndUris(): List<StagedDocument> =
            entries.map { (uri, pair) -> StagedDocument(uri, pair.first) }

        override fun createStagingDocument(displayName: String): StagedDocument? {
            calls += "create:$displayName"
            val actualName = forcedCreateName ?: displayName
            val uri = "content://saf/doc_${nextId++}"
            entries[uri] = actualName to ByteArray(0)
            return StagedDocument(uri, actualName)
        }

        override fun writeAll(uriString: String, bytes: ByteArray) {
            calls += "write:$uriString"
            if (failWrite) throw IOException("simulated write failure")
            val current = entries[uriString] ?: error("missing staged doc $uriString")
            entries[uriString] = current.first to bytes.copyOf()
        }

        override fun renameDocument(uriString: String, targetName: String): StagedDocument? {
            calls += "rename:$uriString->$targetName"
            return when (renameMode) {
                RenameMode.RETURN_NULL -> null
                RenameMode.THROW_UNSUPPORTED -> throw UnsupportedOperationException("rename unsupported")
                RenameMode.RETURN_NON_GBA -> {
                    val newUri = "content://saf/renamed_${nextId++}"
                    val data = entries.remove(uriString)?.second ?: ByteArray(0)
                    entries[newUri] = "bad.tmp" to data
                    StagedDocument(newUri, "bad.tmp")
                }
                RenameMode.SUCCEED -> {
                    val newUri = "content://saf/published_${nextId++}"
                    val data = entries.remove(uriString)?.second ?: ByteArray(0)
                    val actualName = forcedRenameName ?: targetName
                    entries[newUri] = actualName to data
                    StagedDocument(newUri, actualName)
                }
            }
        }

        override fun deleteDocument(uriString: String): Boolean {
            calls += "delete:$uriString"
            return entries.remove(uriString) != null
        }
    }

    @Test
    fun safPublicationStagesUnderNonRomTmpNameWritesFlushesThenRenamesToGba() {
        val target = FakeSafTarget(
            initialEntries = linkedMapOf("content://saf/existing" to ("Emerald.gba" to byteArrayOf(1)))
        )
        val payload = "GBA_PATCHED".toByteArray()

        val published = PatchFlow.publishStagedDocument(target, "Emerald", payload, uniqueToken = "tok1")
        assertNotNull(published)
        assertEquals("Emerald (1).gba", published!!.name)

        // Staging doc must be created under .dualdex_patch_*.tmp, written, and only then renamed.
        assertEquals(
            listOf(
                "create:.dualdex_patch_tok1.tmp",
                "write:content://saf/doc_1",
                "rename:content://saf/doc_1->Emerald (1).gba"
            ),
            target.calls
        )
        assertArrayEquals(payload, target.entries[published.uriString]?.second)
        assertFalse(target.entries.values.any { it.first.endsWith(".tmp") })
    }

    @Test
    fun safPublicationCleansUpStagingAndNeverExposesGbaOnWriteFailureOrUnsupportedRename() {
        val writeFailTarget = FakeSafTarget(failWrite = true)
        assertNull(PatchFlow.publishStagedDocument(writeFailTarget, "Hack", byteArrayOf(1, 2), uniqueToken = "wfail"))
        assertFalse(writeFailTarget.calls.any { it.startsWith("rename:") })
        assertTrue(writeFailTarget.calls.any { it.startsWith("delete:") })
        assertTrue(writeFailTarget.entries.isEmpty())

        for (mode in listOf(
            FakeSafTarget.RenameMode.RETURN_NULL,
            FakeSafTarget.RenameMode.THROW_UNSUPPORTED,
            FakeSafTarget.RenameMode.RETURN_NON_GBA
        )) {
            val renameFailTarget = FakeSafTarget(renameMode = mode)
            assertNull(PatchFlow.publishStagedDocument(renameFailTarget, "Hack", byteArrayOf(1, 2), uniqueToken = "rfail"))
            assertTrue(renameFailTarget.entries.isEmpty())
            assertTrue(renameFailTarget.calls.any { it.startsWith("delete:") })
        }

        // If provider forces a ROM extension (.bin or .gba) onto the staging document, never write bytes to it.
        val romExtTarget = FakeSafTarget(forcedCreateName = ".dualdex_patch_bad.tmp.bin")
        assertNull(PatchFlow.publishStagedDocument(romExtTarget, "Hack", byteArrayOf(1, 2), uniqueToken = "badext"))
        assertFalse(romExtTarget.calls.any { it.startsWith("write:") })
        assertFalse(romExtTarget.calls.any { it.startsWith("rename:") })
        assertTrue(romExtTarget.entries.isEmpty())
    }

    @Test
    fun outputNamesFollowTheRequestedSystemExtension() {
        assertEquals(listOf("Hack.gba", "Hack (1).gba", "Hack (2).gba"), PatchFlow.outputNames("Hack").take(3).toList())
        assertEquals(listOf("Hack.gb", "Hack (1).gb"), PatchFlow.outputNames("Hack", "gb").take(2).toList())
        assertEquals(listOf("Hack.gbc", "Hack (1).gbc"), PatchFlow.outputNames("Hack", "gbc").take(2).toList())
        assertEquals(listOf("Hack.nds", "Hack (1).nds"), PatchFlow.outputNames("Hack", "nds").take(2).toList())
        // Aliases, case, and a leading dot normalize to the canonical extension.
        assertEquals("Hack.gbc", PatchFlow.outputNames("Hack", ".GBC").first())
        assertEquals("Hack.gb", PatchFlow.outputNames("Hack", "sgb").first())
        assertEquals("Hack.gba", PatchFlow.outputNames("Hack", "bin").first())
        // An unknown extension never reaches a published file name.
        assertEquals("Hack.gba", PatchFlow.outputNames("Hack", "sav").first())
        assertEquals("Hack.gba", PatchFlow.outputNames("Hack", "").first())
    }

    @Test
    fun safPublicationPreservesNonGbaSystemExtensions() {
        for (extension in listOf("gb", "gbc", "nds")) {
            val payload = byteArrayOf(1, 2, 3)
            val target = FakeSafTarget(
                initialEntries = linkedMapOf("content://saf/existing" to ("Hack.$extension" to byteArrayOf(9)))
            )
            val published = requireNotNull(
                PatchFlow.publishStagedDocument(target, "Hack", payload, uniqueToken = "tok", extension = extension)
            )
            assertEquals("Hack (1).$extension", published.name)
            assertEquals("create:.dualdex_patch_tok.tmp", target.calls.first())
            assertArrayEquals(payload, target.entries[published.uriString]?.second)
            assertEquals(setOf("Hack.$extension", "Hack (1).$extension"), target.entries.values.map { it.first }.toSet())
        }

        // The default still publishes .gba, and a same-stem ROM of another system is not a collision.
        val gbaTarget = FakeSafTarget(
            initialEntries = linkedMapOf("content://saf/existing" to ("Hack.gbc" to byteArrayOf(9)))
        )
        val gba = requireNotNull(PatchFlow.publishStagedDocument(gbaTarget, "Hack", byteArrayOf(4), uniqueToken = "tok"))
        assertEquals("Hack.gba", gba.name)
    }

    @Test
    fun safPublicationRejectsAnySystemRomExtensionOnStagingAndMismatchedFinalNames() {
        for (forced in listOf(
            ".dualdex_patch_bad.tmp.gb", ".dualdex_patch_bad.tmp.sgb", ".dualdex_patch_bad.tmp.gbc",
            ".dualdex_patch_bad.tmp.NDS", ".dualdex_patch_bad.tmp.gba", ".dualdex_patch_bad.tmp.agb"
        )) {
            for (extension in listOf("gba", "gb", "gbc", "nds")) {
                val target = FakeSafTarget(forcedCreateName = forced)
                assertNull(
                    "$forced as $extension",
                    PatchFlow.publishStagedDocument(target, "Hack", byteArrayOf(1, 2), uniqueToken = "badext", extension = extension)
                )
                assertFalse(target.calls.any { it.startsWith("write:") })
                assertFalse(target.calls.any { it.startsWith("rename:") })
                assertTrue(target.entries.isEmpty())
            }
        }

        // A provider that renames to a non-matching name is rejected and cleaned up for every system.
        for (extension in listOf("gb", "gbc", "nds")) {
            val target = FakeSafTarget(renameMode = FakeSafTarget.RenameMode.RETURN_NON_GBA)
            assertNull(PatchFlow.publishStagedDocument(target, "Hack", byteArrayOf(1, 2), uniqueToken = "rfail", extension = extension))
            assertTrue(target.entries.isEmpty())
        }
    }

    @Test
    fun safPublicationRejectsHiddenDotfileRenames() {
        for ((extension, forcedName) in listOf(
            "gbc" to ".gbc", "gbc" to ".Hack.gbc", "gba" to ".Hack.gba", "gb" to ".gb"
        )) {
            val target = FakeSafTarget(forcedRenameName = forcedName)
            assertNull(
                "$forcedName as $extension",
                PatchFlow.publishStagedDocument(target, "Hack", byteArrayOf(1, 2), uniqueToken = "dot", extension = extension)
            )
            assertTrue("$forcedName must be deleted", target.entries.isEmpty())
            assertTrue(target.calls.any { it.startsWith("delete:content://saf/published_") })
        }

        // A provider-chosen visible name of the same system is still accepted.
        val accepted = FakeSafTarget(forcedRenameName = "Hack (renamed).gbc")
        val published = requireNotNull(
            PatchFlow.publishStagedDocument(accepted, "Hack", byteArrayOf(1), uniqueToken = "ok", extension = "gbc")
        )
        assertEquals("Hack (renamed).gbc", published.name)
        // ...but a visible name of another system is not.
        val otherSystem = FakeSafTarget(forcedRenameName = "Hack.gba")
        assertNull(PatchFlow.publishStagedDocument(otherSystem, "Hack", byteArrayOf(1), uniqueToken = "x", extension = "gbc"))
        assertTrue(otherSystem.entries.isEmpty())
    }

    @Test
    fun normalizeOutputStemDropsARedundantSameSystemExtension() {
        assertEquals("PolishedCrystal", PatchFlow.normalizeOutputStem("PolishedCrystal.gbc", "gbc"))
        assertEquals("PolishedCrystal", PatchFlow.normalizeOutputStem("PolishedCrystal.GBC", "gbc"))
        assertEquals("Red Hack", PatchFlow.normalizeOutputStem("Red Hack.sgb", "gb"))
        assertEquals("Emerald Hack", PatchFlow.normalizeOutputStem("Emerald Hack.gba", "gba"))
        assertEquals("Pokemon.Crystal", PatchFlow.normalizeOutputStem("Pokemon.Crystal.gbc", "gbc"))
        // Another system's extension, a non-ROM suffix, or nothing left keeps the stem as is.
        assertEquals("Crystal.gba", PatchFlow.normalizeOutputStem("Crystal.gba", "gbc"))
        assertEquals("Hack v1.2", PatchFlow.normalizeOutputStem("Hack v1.2", "gba"))
        assertEquals("gbc", PatchFlow.normalizeOutputStem("gbc", "gbc"))
        assertEquals("Patched ROM", PatchFlow.normalizeOutputStem("Patched ROM", "gbc"))
        assertEquals("PolishedCrystal.gbc", PatchFlow.outputNames(PatchFlow.normalizeOutputStem("PolishedCrystal.gbc", "gbc"), "gbc").first())
    }

    @Test
    fun patchedCompatibilityUsesTheGbaDetectorOnlyForGbaOutput() {
        val profiles = ProfileLoader.loadAllProfiles(File(repositoryRoot(), "app/src/main/assets/profiles"))
        val bytes = ByteArray(0x200).also { rom ->
            "POKEMON FIRE".toByteArray(Charsets.US_ASCII).copyInto(rom, 0xA0)
            "BPRE".toByteArray(Charsets.US_ASCII).copyInto(rom, 0xAC)
        }
        val sha = "cd".repeat(32)

        // Control: the same bytes and name as a GBA ROM are recognized by the GBA detector.
        val asGba = PatchFlow.PatchedRom(bytes, sha, "Pokemon Unbound.gba").detect(profiles)
        assertTrue(asGba.status != RomCompatibilityStatus.UNSUPPORTED)

        for (extension in listOf("gb", "gbc", "nds")) {
            val result = PatchFlow.PatchedRom(bytes, sha, "Pokemon Unbound FireRed.$extension").detect(profiles)
            assertEquals(extension, RomCompatibilityStatus.UNSUPPORTED, result.status)
            assertEquals(RomHackProfile.UNSUPPORTED.id, result.profile.id)
            assertEquals(sha, result.sha256)
        }
    }

    /** The banner must agree with the library and session, which only ever see the published name. */
    @Test
    fun savedPatchIsDetectedByTheNameTheProviderPublished() {
        val builtIns = ProfileLoader.loadAllProfiles(File(repositoryRoot(), "app/src/main/assets/profiles"))
        val profiles = builtIns + CommunityManifestFixtures.manifest(
            listOf("detection", mapOf("headerKeywords" to listOf("Starlight Saga")))
        ).toProfile()
        val rom = ByteArray(0x200) { 7 }
        val sha = "cd".repeat(32)
        // Requested stem, provider's name (null keeps the request), whether the final name matches.
        for ((stem, renamed, matches) in listOf(
            Triple("Starlight Saga", null, true),
            Triple("Starlight Saga", "Starlight Saga (1).gba", true),
            Triple("Starlight Saga", "document-42.gba", false),
            Triple("foo", "Starlight Saga.gba", true)
        )) {
            val published = requireNotNull(
                PatchFlow.publishStagedDocument(FakeSafTarget(forcedRenameName = renamed), stem, rom, uniqueToken = "t")
            )
            val name = requireNotNull(published.name)
            val saved = PatchFlow.saved(FakeUri(published.uriString), name, null, rom, sha, profiles)
            val library = RomHackDetector.detectCompatibilityFromBytes(rom.copyOf(RomInfo.HEADER_SIZE), sha, profiles, name, rom.size.toLong())
            assertEquals(name, saved.fileName)
            assertEquals(name, matches, saved.compatibility.profile.isCommunityManifest)
            assertEquals(name, library, saved.compatibility)
            assertEquals(name, library, (PatchFlow.refreshed(saved, profiles) as PatchFlow.Status.Saved).compatibility)
        }
    }

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "app/src/main/assets/profiles").isDirectory }
            ?: throw AssertionError("Unable to locate DualDex repository root")

    @Test
    fun privateFallbackKeepsNonGbaSystemExtension() {
        val patchedDir = File(tmp.root, LibraryScanner.PATCHED_ROMS_DIR)
        val rom = ByteArray(0x200) { 7 }

        val first = PatchFlow.savePrivatelyToDir(patchedDir, "Crystal Hack", rom, extension = "gbc")
        val second = PatchFlow.savePrivatelyToDir(patchedDir, "Crystal Hack", rom, extension = "gbc")
        val gba = PatchFlow.savePrivatelyToDir(patchedDir, "Crystal Hack", rom)
        assertEquals("Crystal Hack.gbc", first.name)
        assertEquals("Crystal Hack (1).gbc", second.name)
        assertEquals("Crystal Hack.gba", gba.name)
        assertArrayEquals(rom, first.readBytes())
        assertFalse(patchedDir.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        assertTrue(RomScanCache.isRomName(first.name))
    }

    @Test
    fun privateFallbackPersistsAcrossRestartsAndScannerIgnoresTmpStagingFiles() {
        val patchedDir = File(tmp.root, LibraryScanner.PATCHED_ROMS_DIR)
        val romA = ByteArray(0x200).also { "FIRE RED".toByteArray().copyInto(it, 0xA0) }
        val romB = ByteArray(0x200).also { "EMERALD".toByteArray().copyInto(it, 0xA0) }

        val savedA = PatchFlow.savePrivatelyToDir(patchedDir, "My Hack", romA)
        val savedB = PatchFlow.savePrivatelyToDir(patchedDir, "My Hack", romB)
        assertEquals("My Hack.gba", savedA.name)
        assertEquals("My Hack (1).gba", savedB.name)
        assertEquals(patchedDir, savedA.parentFile)

        // Plant staging, temp, backup, hidden, empty, and non-ROM files that must be ignored.
        File(patchedDir, "incomplete.gba.tmp").writeBytes(romA)
        File(patchedDir, ".dualdex_patch_orphan.tmp").writeBytes(romA)
        File(patchedDir, "My Hack.gba.bak").writeBytes(romA)
        File(patchedDir, ".hidden.gba").writeBytes(romA)
        File(patchedDir, "empty.gba").writeBytes(ByteArray(0))
        File(patchedDir, "readme.txt").writeText("ignore me")

        val enumerated = LibraryScanner.collectPrivateRomFiles(patchedDir)
        assertEquals(listOf("My Hack (1).gba", "My Hack.gba"), enumerated.map { it.name })

        val cacheFile = File(tmp.root, "library_scan_cache.json")
        val firstScanCache = RomScanCache(cacheFile, emptyList())
        val seen1 = mutableSetOf<String>()
        val firstPass = LibraryScanner.scanPrivateRomDirectory(patchedDir, firstScanCache, emptyList(), seen1)
        firstScanCache.retainAndSave(seen1)
        assertEquals(2, firstPass.size)
        assertTrue(firstPass.all { it.sha256.length == 64 })

        // Simulate app restart with a fresh RomScanCache instance backed by the same cache file.
        val restartedCache = RomScanCache(cacheFile, emptyList())
        val secondPass = LibraryScanner.scanPrivateRomDirectory(patchedDir, restartedCache, emptyList())
        assertEquals(firstPass.map { it.fileName to it.sha256 }, secondPass.map { it.fileName to it.sha256 })
    }

    @Test
    fun mergesAndDeduplicatesLinkedAndPrivateRomsByUriAndSha256() {
        val linked = listOf(
            ScannedRomRecord("Alpha", "Alpha.gba", "content://saf/alpha", 1024, RomCompatibilityStatus.VERIFIED, "AA11", "Emerald"),
            ScannedRomRecord("Beta", "Beta.gba", "content://saf/beta", 1024, RomCompatibilityStatus.UNSUPPORTED, "BB22", ""),
            ScannedRomRecord("UninspectedA", "UninspectedA.gba", "content://saf/u1", 1024, null, "", "")
        )
        val private = listOf(
            ScannedRomRecord("Alpha Copy", "Alpha Copy.gba", "file:///private/alpha.gba", 1024, RomCompatibilityStatus.VERIFIED, "aa11", "Emerald"),
            ScannedRomRecord("Beta Same Uri", "Beta.gba", "content://saf/beta", 1024, RomCompatibilityStatus.UNSUPPORTED, "BB22", ""),
            ScannedRomRecord("Gamma", "Gamma.gba", "file:///private/gamma.gba", 2048, RomCompatibilityStatus.VERIFIED, "CC33", "FireRed"),
            ScannedRomRecord("UninspectedB", "UninspectedB.gba", "file:///private/u2.gba", 1024, null, "", "")
        )

        val merged = LibraryScanner.mergeAndDeduplicateRoms(linked, private)
        assertEquals(
            listOf("Alpha", "Beta", "Gamma", "UninspectedA", "UninspectedB"),
            merged.map { it.title }
        )
        assertEquals("content://saf/alpha", merged.first { it.title == "Alpha" }.uriString)
    }

    @Test
    fun patchRefreshTrackerRunsOncePerSaveAndResolvesCurrentFolderUri() {
        val tracker = PatchRefreshTracker()
        var currentFolder: String? = "content://saf/folderA"
        val triggeredWith = mutableListOf<String?>()

        assertFalse(tracker.onPatchStatus(PatchFlow.Status.Idle, { currentFolder }) { triggeredWith += it })
        assertFalse(tracker.onPatchStatus(PatchFlow.Status.Failed("boom"), { currentFolder }) { triggeredWith += it })

        // Saved event after folder switch triggers once using the CURRENT folder URI.
        currentFolder = "content://saf/folderB"
        assertTrue(tracker.onSaved("save-1", { currentFolder }) { triggeredWith += it })
        assertFalse(tracker.onSaved("save-1", { currentFolder }) { triggeredWith += it })
        assertEquals(listOf("content://saf/folderB"), triggeredWith)

        // New patch run resets tracker; private fallback (no linked folder) still triggers refresh.
        assertFalse(tracker.onPatchStatus(PatchFlow.Status.Patching, { currentFolder }) { triggeredWith += it })
        currentFolder = null
        assertTrue(tracker.onSaved("save-2", { currentFolder }) { triggeredWith += it })
        assertEquals(listOf("content://saf/folderB", null), triggeredWith)

        // Activity recreation initialized with already-handled Saved key does not trigger a duplicate scan.
        val recreatedTracker = PatchRefreshTracker(initialHandledSavedKey = "save-2")
        assertFalse(recreatedTracker.onSaved("save-2", { currentFolder }) { triggeredWith += it })
    }

    @Test
    fun safWritePropagatesFdSyncFailureSoStagingCleansUpWithoutRename() {
        val stagedFile = File(tmp.root, "saf_staged.tmp")
        try {
            PatchFlow.writeAllAndSync(
                FileOutputStream(stagedFile),
                byteArrayOf(1, 2, 3),
                syncFd = { throw SyncFailedException("simulated sync failure") }
            )
            fail("Expected SyncFailedException to propagate")
        } catch (expected: SyncFailedException) {
            assertEquals("simulated sync failure", expected.message)
        }

        // Non-FileOutputStream streams still write and flush cleanly.
        val memOut = ByteArrayOutputStream()
        PatchFlow.writeAllAndSync(memOut, byteArrayOf(4, 5, 6))
        assertArrayEquals(byteArrayOf(4, 5, 6), memOut.toByteArray())

        // Integration with publishStagedDocument: fd.sync() failure aborts before rename and deletes staging.
        val safBacking = File(tmp.root, "saf_backing.tmp")
        val target = FakeSafTarget()
        val syncFailTarget = object : SafDocumentTarget by target {
            override fun writeAll(uriString: String, bytes: ByteArray) {
                PatchFlow.writeAllAndSync(
                    FileOutputStream(safBacking),
                    bytes,
                    syncFd = { throw SyncFailedException("SAF sync failed") }
                )
            }
        }
        assertNull(PatchFlow.publishStagedDocument(syncFailTarget, "Hack", byteArrayOf(7, 8), uniqueToken = "syncfail"))
        assertFalse(target.calls.any { it.startsWith("rename:") })
        assertTrue(target.calls.any { it.startsWith("delete:") })
        assertTrue(target.entries.isEmpty())
    }

    @Test
    fun privateSavePropagatesFsyncAndStrictAtomicMoveFailuresLeavingExistingIntact() {
        val patchedDir = File(tmp.root, "strict_private")
        val existing = File(patchedDir, "Existing.gba")
        patchedDir.mkdirs()
        val originalBytes = "ORIGINAL_ROM".toByteArray()
        existing.writeBytes(originalBytes)

        // 1. forceFile failure propagates, removes .tmp, and leaves existing file untouched.
        try {
            PatchFlow.writeAtomicallyTo(
                existing,
                "NEW_ROM".toByteArray(),
                object : PatchFlow.PrivateFileOps {
                    override fun forceFile(channel: FileChannel) {
                        throw IOException("simulated channel.force failure")
                    }
                    override fun atomicMove(source: Path, target: Path) =
                        PatchFlow.DefaultPrivateFileOps.atomicMove(source, target)
                    override fun forceDir(dir: Path) =
                        PatchFlow.DefaultPrivateFileOps.forceDir(dir)
                }
            )
            fail("Expected forceFile failure")
        } catch (expected: IOException) {
            assertEquals("simulated channel.force failure", expected.message)
        }
        assertArrayEquals(originalBytes, existing.readBytes())
        assertFalse(File(patchedDir, "${existing.name}.tmp").exists())

        // 2. atomicMove failure must NOT fall back to non-atomic move; cleans .tmp and preserves existing.
        try {
            PatchFlow.writeAtomicallyTo(
                existing,
                "NEW_ROM".toByteArray(),
                object : PatchFlow.PrivateFileOps {
                    override fun forceFile(channel: FileChannel) =
                        PatchFlow.DefaultPrivateFileOps.forceFile(channel)
                    override fun atomicMove(source: Path, target: Path) {
                        throw IOException("simulated ATOMIC_MOVE failure")
                    }
                    override fun forceDir(dir: Path) =
                        PatchFlow.DefaultPrivateFileOps.forceDir(dir)
                }
            )
            fail("Expected atomicMove failure")
        } catch (expected: IOException) {
            assertEquals("simulated ATOMIC_MOVE failure", expected.message)
        }
        assertArrayEquals(originalBytes, existing.readBytes())
        assertFalse(File(patchedDir, "${existing.name}.tmp").exists())

        // 3. savePrivatelyToDir propagates errors cleanly without leaving .tmp or broken .gba files.
        try {
            PatchFlow.savePrivatelyToDir(
                patchedDir,
                "Fresh",
                "FRESH_ROM".toByteArray(),
                object : PatchFlow.PrivateFileOps {
                    override fun forceFile(channel: FileChannel) =
                        PatchFlow.DefaultPrivateFileOps.forceFile(channel)
                    override fun atomicMove(source: Path, target: Path) {
                        throw IOException("atomic move unsupported")
                    }
                    override fun forceDir(dir: Path) =
                        PatchFlow.DefaultPrivateFileOps.forceDir(dir)
                }
            )
            fail("Expected savePrivatelyToDir failure")
        } catch (expected: IOException) {
            assertEquals("atomic move unsupported", expected.message)
        }
        assertFalse(File(patchedDir, "Fresh.gba").exists())
        assertFalse(File(patchedDir, "Fresh.gba.tmp").exists())
    }
}
