package com.dualdex.community

import com.dualdex.community.CommunityManifestFixtures.builtIns
import com.dualdex.community.CommunityManifestFixtures.bytes
import com.dualdex.community.CommunityManifestFixtures.codes
import com.dualdex.community.CommunityManifestFixtures.manifest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.nio.file.Files

class CommunityManifestStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var folder: File

    @Before
    fun setUp() {
        filesDir = temp.newFolder("files")
        folder = File(filesDir, "community_manifests")
    }

    private fun registry(profiles: List<com.dualdex.romhack.RomHackProfile> = builtIns) =
        CommunityManifestRegistry(CommunityManifestStore(filesDir), profiles)

    private fun CommunityManifestRegistry.import(raw: ByteArray) = importFrom { ByteArrayInputStream(raw) }

    private fun CommunityManifestRegistry.ids() = state.value.listing.installed.map { it.manifest.manifestId }

    private fun rejection(registry: CommunityManifestRegistry) =
        registry.state.value.listing.rejected.single().errors.single().code

    @Test
    fun importReloadToggleAndRemove() {
        assertEquals(emptyList<String>(), codes(registry().import(bytes())))
        assertEquals(listOf("starlight-saga.json"), folder.list()!!.toList())

        var reloaded = registry()
        assertEquals(manifest(), reloaded.state.value.listing.installed.single().manifest)
        assertEquals(1, reloaded.enabledProfiles().size)

        assertNull(reloaded.setEnabled("starlight-saga", false))
        assertTrue(reloaded.enabledProfiles().isEmpty())
        reloaded = registry()
        assertFalse(reloaded.state.value.listing.installed.single().enabled)
        assertEquals(listOf("starlight-saga.json"), folder.list()!!.toList())

        assertNull(reloaded.setEnabled("starlight-saga", true))
        assertEquals("community:starlight-saga", registry().enabledProfiles().single().id)

        assertNull(reloaded.remove("starlight-saga"))
        assertEquals(emptyList<String>(), folder.list()!!.toList())
        assertEquals("NOT_INSTALLED", reloaded.remove("starlight-saga")?.code)
        assertEquals("NOT_INSTALLED", reloaded.setEnabled("starlight-saga", true)?.code)
    }

    @Test
    fun storedFileRecordsDigestAndToggle() {
        registry().import(bytes())
        val stored = StrictJson.parse(File(folder, "starlight-saga.json").readText(), 17) as Map<*, *>
        assertEquals(CommunityManifestFixtures.baseDigest, stored["digest"])
        assertEquals(true, stored["enabled"])
    }

    @Test
    fun rejectedImportsWriteNothing() {
        val registry = registry()
        assertEquals(listOf("FORBIDDEN_FIELD"), codes(registry.import(bytes(listOf("isVerified", true)))))
        assertEquals(listOf("INVALID_MANIFEST_ID"), codes(registry.import(bytes(listOf("manifestId", "../evil")))))
        assertFalse(folder.exists())
        assertFalse(File(filesDir, "evil.json").exists())
    }

    @Test
    fun endlessStreamIsCutOffAtTheLimit() {
        var served = 0L
        val endless = object : InputStream() {
            override fun read(): Int { served++; return ' '.code }
            override fun read(b: ByteArray, off: Int, len: Int): Int { b.fill(' '.code.toByte(), off, off + len); served += len; return len }
        }
        assertEquals(listOf("OVERSIZED"), codes(registry().importFrom { endless }))
        assertTrue("read $served bytes", served <= CommunityManifestValidator.MAX_BYTES + 8192)
    }

    @Test
    fun unreadableDocumentsReportNoPath() {
        val registry = registry()
        for (open in listOf<() -> InputStream?>({ null }, { throw FileNotFoundException("/storage/emulated/0/secret.json") }, { throw SecurityException("content://x") })) {
            val error = (registry.importFrom(open) as ManifestValidation.Invalid).errors.single()
            assertEquals("IO_ERROR", error.code)
            assertFalse(error.message.contains("/") || error.message.contains("content"))
        }
    }

    @Test
    fun duplicateIdsAndHashesAreRefused() {
        val registry = registry()
        registry.import(bytes())
        assertEquals(listOf("DUPLICATE_MANIFEST_ID"), codes(registry.import(bytes(listOf("version", "2.0"), listOf("detection.sha256")))))
        assertEquals("1.4.0", registry.state.value.listing.installed.single().manifest.version)
        assertEquals(listOf("DUPLICATE_SHA256"), codes(registry.import(bytes(listOf("manifestId", "copycat")))))
        assertEquals(listOf("starlight-saga"), registry.ids())
    }

    @Test
    fun installedCountIsCapped() {
        val store = CommunityManifestStore(filesDir)
        val template = manifest(listOf("detection.sha256"))
        repeat(CommunityManifestStore.MAX_MANIFESTS) { store.add(template.copy(manifestId = "pack-%02d".format(it))) }
        val registry = registry()
        assertEquals(64, registry.ids().size)
        assertEquals(listOf("TOO_MANY_MANIFESTS"), codes(registry.import(bytes())))
        // A folder stuffed from outside is capped on read as well.
        File(folder, "pack-00.json").copyTo(File(folder, "zz-extra.json"))
        assertEquals("TOO_MANY_MANIFESTS", rejection(registry()))
    }

    @Test
    fun symlinkedFolderIsNeverReadOrWritten() {
        val outside = temp.newFolder("outside")
        Files.createSymbolicLink(folder.toPath(), outside.toPath())
        val registry = registry()
        assertEquals("UNSAFE_STORAGE", registry.state.value.storageError?.code)
        assertEquals(listOf("UNSAFE_STORAGE"), codes(registry.import(bytes())))
        assertEquals("UNSAFE_STORAGE", registry.remove("starlight-saga")?.code)
        assertEquals(0, outside.list()!!.size)
        assertTrue(registry.enabledProfiles().isEmpty())
    }

    @Test
    fun symlinkedEntryIsNeverFollowed() {
        registry().import(bytes())
        val entry = File(folder, "starlight-saga.json")
        val outside = File(temp.root, "outside.json")
        assertTrue(entry.renameTo(outside))
        val original = outside.readBytes()
        Files.createSymbolicLink(entry.toPath(), outside.toPath())

        val registry = registry()
        assertTrue(registry.enabledProfiles().isEmpty())
        assertEquals("CORRUPT_STORED_MANIFEST", rejection(registry))
        assertNotNull(registry.setEnabled("starlight-saga", false))
        assertEquals(listOf("DUPLICATE_MANIFEST_ID"), codes(registry.import(bytes())))

        assertNull(registry.remove("starlight-saga"))
        assertFalse(Files.exists(entry.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertArrayEquals(original, outside.readBytes())
    }

    @Test
    fun symlinkedTempOrBackupFileIsNeverWrittenThrough() {
        folder.mkdirs()
        val victim = File(filesDir, "battery.sav").apply { writeText("save") }
        for (suffix in listOf(".tmp", ".bak")) {
            val link = File(folder, "starlight-saga.json$suffix").toPath()
            Files.createSymbolicLink(link, victim.toPath())
            assertEquals(suffix, listOf("UNSAFE_STORAGE"), codes(registry().import(bytes())))
            assertEquals("save", victim.readText())
            Files.delete(link)
        }
    }

    @Test
    fun pathTraversalIdsAreRefusedByTheStoreItself() {
        registry().import(bytes())
        val victim = File(filesDir, "evil.json").apply { writeText("{}") }
        val registry = registry()
        for (id in listOf("../evil", "..", "", "/etc/passwd", "a/../../evil")) {
            assertEquals(id, "INVALID_MANIFEST_ID", registry.remove(id)?.code)
            assertEquals(id, "INVALID_MANIFEST_ID", registry.setEnabled(id, true)?.code)
        }
        assertTrue(victim.exists())
    }

    @Test
    fun tamperedStoredFilesAreNotUsed() {
        registry().import(bytes())
        val entry = File(folder, "starlight-saga.json")
        val good = entry.readText()

        entry.writeText(good.replace("Starlight Saga hack", "Edited hack"))
        assertEquals("CORRUPT_STORED_MANIFEST", rejection(registry()))
        entry.writeText(good.replace("\"console\"", "\"isVerified\":true,\"console\""))
        assertEquals("FORBIDDEN_FIELD", rejection(registry()))
        entry.writeText(good.dropLast(10))
        assertEquals("CORRUPT_STORED_MANIFEST", rejection(registry()))
        entry.writeText(good)
        assertEquals(listOf("starlight-saga"), registry().ids())

        assertTrue(entry.renameTo(File(folder, "renamed.json")))
        assertEquals("CORRUPT_STORED_MANIFEST", rejection(registry()))
    }

    /** An app update that starts bundling the ROM retires a manifest installed before it. */
    @Test
    fun manifestIsRetiredWhenABuiltInLaterOwnsItsHash() {
        registry().import(bytes())
        val newBuiltIn = builtIns.first().copy(id = "starlight_official", name = "Starlight Official", sha256Hashes = listOf("ab".repeat(32)))
        val updated = registry(builtIns + newBuiltIn)
        assertTrue(updated.enabledProfiles().isEmpty())
        assertEquals("BUILTIN_SHA256_COLLISION", rejection(updated))
        assertNull(updated.remove("starlight-saga"))
    }

    @Test
    fun communityProfilesFollowBuiltInsAndNeedACatalog() {
        val registry = registry().also { it.import(bytes()) }
        CommunityManifestRegistry.active = registry
        try {
            val all = CommunityManifestRegistry.withCommunityProfiles(builtIns)
            assertEquals(builtIns, all.dropLast(1))
            assertTrue(all.last().isCommunityManifest)
            assertTrue(CommunityManifestRegistry.withCommunityProfiles(emptyList()).isEmpty())
        } finally {
            CommunityManifestRegistry.active = null
        }
    }
}
