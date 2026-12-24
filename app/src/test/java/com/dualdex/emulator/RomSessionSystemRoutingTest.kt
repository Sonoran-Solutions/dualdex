package com.dualdex.emulator

import android.net.FakeUri
import android.net.Uri
import com.dualdex.community.CommunityManifestFixtures
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackProfile
import com.dualdex.settings.SettingsManager
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

class RomSessionSystemRoutingTest {

    private val hash = "ab".repeat(32)

    private lateinit var testBaseDir: File
    private lateinit var cacheDir: File
    private lateinit var settingsManager: SettingsManager
    private lateinit var bridge: RomDurableResumeTest.TestCoreBridge
    private lateinit var saveStateManager: SaveStateManager

    @Before
    fun setUp() {
        testBaseDir = File("build/test_system_routing_${System.nanoTime()}").apply { mkdirs() }
        cacheDir = File(testBaseDir, "cache").apply { mkdirs() }
        settingsManager = SettingsManager(RomDurableResumeTest.FakeSharedPreferences())
        bridge = RomDurableResumeTest.TestCoreBridge()
        saveStateManager = SaveStateManager(customBaseDir = File(testBaseDir, "saves"), coreBridge = bridge)
    }

    @After
    fun tearDown() {
        testBaseDir.deleteRecursively()
    }

    /** A manager whose SAF display-name lookup returns [displayName], as a provider would. */
    private class ResolvingSessionManager(
        private val displayName: String?,
        saveStateManager: SaveStateManager,
        settingsManager: SettingsManager,
        cacheDir: File,
        bridge: LibretroCoreBridge,
        opener: (Uri) -> InputStream?
    ) : RomSessionManager(
        saveStateManager = saveStateManager,
        settingsManager = settingsManager,
        customRomCacheDir = cacheDir,
        coreBridge = bridge,
        customStreamOpener = opener
    ) {
        override fun resolveSourceDisplayName(uri: Uri): String? = displayName
    }

    private fun resolvingManager(displayName: String?, opener: (Uri) -> InputStream?): RomSessionManager =
        ResolvingSessionManager(displayName, saveStateManager, settingsManager, cacheDir, bridge, opener)

    /** Document ids are the provider's own, so one ending in a ROM extension is still not the file name. */
    @Test
    fun contentUrisUseTheProvidersNameBeforeTheirOwnPath() = runBlocking {
        val community = CommunityManifestFixtures.manifest(
            listOf("detection", mapOf("headerKeywords" to listOf("Starlight Saga")))
        ).toProfile()
        val queried = mutableListOf<String>()
        var provider: () -> String? = { null }
        val manager = object : RomSessionManager(
            saveStateManager = saveStateManager, settingsManager = settingsManager, customRomCacheDir = cacheDir,
            coreBridge = bridge, customStreamOpener = { ByteArrayInputStream(ByteArray(2048) { 0x33 }) }
        ) {
            override fun queryDisplayName(uri: Uri): String? { queried += uri.toString(); return provider() }
        }
        val profiles = profilesFromAssets() + community
        suspend fun open(uri: String, loaded: List<RomHackProfile> = profiles, displayName: () -> String?): RomHackProfile {
            provider = displayName
            saveStateManager.activeIdentity = null // The fake core has no save to flush before the next switch.
            return when (val result = manager.switchRom(FakeUri(uri), loaded, preferredTitle = "Any title")) {
                is SwitchResult.Success -> result.profile
                is SwitchResult.Failure -> throw AssertionError("$uri: ${result.reason}")
            }
        }
        val opaque = "content://prov/document/a1b2.gba"
        val named = "content://prov/document/primary%3AStarlight%20Saga.gba"
        assertTrue(open(opaque) { "Starlight Saga.gba" }.isCommunityManifest)
        assertFalse(open(named) { "Other.gba" }.isCommunityManifest)
        assertEquals(listOf(opaque, named), queried)
        // Without a reported name the path still chooses the console, but it is no file name evidence.
        val gbcCommunity = CommunityManifestFixtures.manifest(
            listOf("console", "gbc"), listOf("detection", mapOf("headerKeywords" to listOf("Starlight Saga")))
        ).toProfile()
        val sha = RomIdentity.calculateSha256(ByteArray(2048) { 0x33 }).lowercase()
        for (unreported in listOf<() -> String?>({ null }, { " " }, { throw SecurityException("revoked") })) {
            assertFalse(open(named, displayName = unreported).isCommunityManifest)
            for (extension in listOf("gba", "gbc", "gb")) {
                cacheDir.listFiles().orEmpty().forEach { it.delete() }
                val uri = named.replace(".gba", ".$extension")
                assertFalse(uri, open(uri, profiles + gbcCommunity, unreported).isCommunityManifest)
                assertEquals(setOf("$sha.$extension"), cacheNames())
            }
        }
        // Control: the same GBC manifest matches once the provider reports the name.
        assertTrue(open(opaque, profiles + gbcCommunity) { "Starlight Saga.gbc" }.isCommunityManifest)
        // Other schemes have no provider to ask.
        queried.clear()
        assertTrue(open("file:///sdcard/Starlight%20Saga.gba") { "Other.gba" }.isCommunityManifest)
        assertEquals(emptyList<String>(), queried)
    }

    /** Endless-looking source of zero bytes that records how much was actually read. */
    private class ZeroStream(private var remaining: Long) : InputStream() {
        var bytesRead = 0L
        override fun read(): Int {
            if (remaining <= 0) return -1
            remaining--
            bytesRead++
            return 0
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val n = minOf(len.toLong(), remaining).toInt()
            java.util.Arrays.fill(b, off, off + n, 0.toByte())
            remaining -= n
            bytesRead += n
            return n
        }
    }

    private fun newManager(opener: ((Uri) -> InputStream?)? = null) = RomSessionManager(
        saveStateManager = saveStateManager,
        settingsManager = settingsManager,
        customRomCacheDir = cacheDir,
        coreBridge = bridge,
        customStreamOpener = opener
    )

    private fun romFile(name: String, fill: Byte): File =
        File(testBaseDir, name).apply { writeBytes(ByteArray(2048) { fill }) }

    private fun cacheNames(): Set<String> = cacheDir.list().orEmpty().toSet()

    /** Starts a GBA session and returns its SHA-256. */
    private fun startActiveGbaSession(manager: RomSessionManager): String = runBlocking {
        val gba = romFile("Emerald.gba", 0x11)
        val result = manager.switchRomFile(gba, emptyList(), preferredTitle = "Pokemon Emerald")
        assertTrue("GBA session must start", result is SwitchResult.Success)
        val identity = requireNotNull(saveStateManager.activeIdentity)
        assertEquals(gba.absolutePath, settingsManager.lastPlayedRomUri)
        identity.sha256
    }

    private fun assertActiveGbaSessionIntact(manager: RomSessionManager, activeSha: String, eventsBefore: List<String>) {
        assertEquals("core must not be unloaded or reloaded", eventsBefore, bridge.events)
        assertEquals(activeSha, saveStateManager.activeIdentity?.sha256)
        val snapshot = manager.coreCoordinator.loadedRomSnapshot()
        assertEquals(LoadedRomStatus.BOUND, snapshot.status)
        assertEquals(activeSha, snapshot.sha256)
        assertEquals(File(testBaseDir, "Emerald.gba").absolutePath, settingsManager.lastPlayedRomUri)
        assertEquals("Pokemon Emerald", settingsManager.lastPlayedRomTitle)
    }

    private fun profilesFromAssets(): List<RomHackProfile> {
        val root = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "app/src/main/assets/profiles").isDirectory }
            ?: throw AssertionError("Unable to locate DualDex repository root")
        return ProfileLoader.loadAllProfiles(File(root, "app/src/main/assets/profiles"))
    }

    /** 0x200 bytes with a FireRed-looking GBA header at 0xA0. */
    private fun fireRedLookingBytes(): ByteArray = ByteArray(0x200) { 0x5A }.also { rom ->
        "POKEMON FIRE".toByteArray(Charsets.US_ASCII).copyInto(rom, 0xA0)
        "BPRE".toByteArray(Charsets.US_ASCII).copyInto(rom, 0xAC)
    }

    @Test
    fun ndsFileFailsFastWithoutCopyingOrTouchingTheActiveGbaSession() = runBlocking {
        val manager = newManager()
        val activeSha = startActiveGbaSession(manager)
        val eventsBefore = bridge.events.toList()
        val cacheBefore = cacheNames()

        val result = manager.switchRomFile(romFile("Platinum.nds", 0x22), emptyList(), preferredTitle = "Platinum")

        assertTrue(result is SwitchResult.Failure)
        val failure = result as SwitchResult.Failure
        assertFalse(failure.isAccessError)
        assertEquals(
            "Nintendo DS (.nds) emulation is not supported by the bundled emulator core yet.",
            failure.reason
        )
        assertEquals("no bytes may be copied into the ROM cache", cacheBefore, cacheNames())
        assertActiveGbaSessionIntact(manager, activeSha, eventsBefore)
    }

    @Test
    fun oversizedGbFileFailsBeforeCoreMutationAndCleansUpTheIncomingCopy() = runBlocking {
        val manager = newManager()
        val activeSha = startActiveGbaSession(manager)
        val eventsBefore = bridge.events.toList()
        val cacheBefore = cacheNames()
        val limit = SystemDescriptor.forSystem(SystemId.GB).maxRomBytes
        val huge = File(testBaseDir, "Huge.gb")
        RandomAccessFile(huge, "rw").use { it.setLength(limit + 1) }

        val result = manager.switchRomFile(huge, emptyList())

        assertTrue(result is SwitchResult.Failure)
        val failure = result as SwitchResult.Failure
        assertFalse(failure.isAccessError)
        assertEquals("ROM exceeds the 8 MiB size limit for GB.", failure.reason)
        assertEquals("incoming copy must be deleted", cacheBefore, cacheNames())
        assertActiveGbaSessionIntact(manager, activeSha, eventsBefore)
    }

    @Test
    fun oversizedStreamStopsReadingAtTheSystemLimit() = runBlocking {
        val limit = SystemDescriptor.forSystem(SystemId.GBC).maxRomBytes
        val source = ZeroStream(limit * 4)
        val manager = resolvingManager("Huge.gbc") { source }

        val result = manager.switchRom(FakeUri("content://prov/document/msf%3A99"), emptyList())

        assertTrue(result is SwitchResult.Failure)
        assertEquals("ROM exceeds the 8 MiB size limit for GBC.", (result as SwitchResult.Failure).reason)
        assertTrue("copy must stop at the limit, read ${source.bytesRead}", source.bytesRead <= limit + 64 * 1024)
        assertTrue(cacheNames().isEmpty())
        assertTrue(bridge.events.isEmpty())
    }

    @Test
    fun opaqueSafUriRoutesByItsResolvedDisplayName() = runBlocking {
        val uriString = "content://com.android.providers.downloads.documents/document/msf%3A1234"
        val bytes = ByteArray(2048) { 0x3C }
        val sha = RomIdentity.calculateSha256(bytes).lowercase()
        val manager = resolvingManager("Crystal.gbc") { ByteArrayInputStream(bytes) }

        val result = manager.switchRom(FakeUri(uriString), emptyList())

        assertTrue(result is SwitchResult.Success)
        val success = result as SwitchResult.Success
        assertEquals(sha, success.identity.sha256)
        assertEquals("Crystal", success.identity.displayName)
        assertTrue(cacheNames().contains("$sha.gbc"))
        assertFalse(cacheNames().contains("$sha.gba"))
        assertTrue(bridge.events.any { it.startsWith("loadRom:") && it.endsWith("$sha.gbc") })
        // The URI itself, not the display name, is what Continue reopens.
        assertEquals(uriString, settingsManager.lastPlayedRomUri)
    }

    @Test
    fun opaqueSafUriResolvingToNdsIsRejectedBeforeOpeningOrUnloading() = runBlocking {
        val activeSha = startActiveGbaSession(newManager())
        val eventsBefore = bridge.events.toList()
        val cacheBefore = cacheNames()
        var opened = 0
        val manager = resolvingManager("Platinum.nds") {
            opened++
            ByteArrayInputStream(ByteArray(2048) { 0x44 })
        }

        val result = manager.switchRom(
            FakeUri("content://com.android.providers.downloads.documents/document/msf%3A5678"),
            emptyList()
        )

        assertTrue(result is SwitchResult.Failure)
        assertEquals(0, opened)
        assertEquals(cacheBefore, cacheNames())
        assertActiveGbaSessionIntact(manager, activeSha, eventsBefore)
    }

    @Test
    fun unresolvedOpaqueSafUriKeepsTheGbaDefault() = runBlocking {
        val bytes = ByteArray(2048) { 0x4D }
        val sha = RomIdentity.calculateSha256(bytes).lowercase()
        // No Context: the default resolver falls back to the URI string, which names no system.
        val manager = newManager { ByteArrayInputStream(bytes) }

        val result = manager.switchRom(FakeUri("content://prov/document/msf%3A1234"), emptyList())

        assertTrue(result is SwitchResult.Success)
        assertTrue(cacheNames().contains("$sha.gba"))
    }

    @Test
    fun gbcRomWithGbaLookingHeaderOrHackNameIsNeverMatchedToAGbaProfile() = runBlocking {
        val profiles = profilesFromAssets()
        val bytes = fireRedLookingBytes()
        val file = File(testBaseDir, "rom.gbc").apply { writeBytes(bytes) }
        val sha = RomIdentity.calculateSha256(file)

        // Control: the GBA detector does recognize these bytes and names.
        val (asGba, _) = RomSessionManager.detectSessionCompatibility(
            file, SystemDescriptor.forSystem(SystemId.GBA), sha, profiles, "Pokemon Unbound", "Pokemon Unbound.gba"
        )
        assertNotEquals(RomCompatibilityStatus.UNSUPPORTED, asGba.status)

        for (system in listOf(SystemId.GB, SystemId.GBC)) {
            for ((preferred, source) in listOf(
                "Pokemon Unbound" to "Pokemon Unbound.gbc",
                null to "Pokemon FireRed.gbc",
                null to "POKEMON FIRE.gb"
            )) {
                val (detection, title) = RomSessionManager.detectSessionCompatibility(
                    file, SystemDescriptor.forSystem(system), sha, profiles, preferred, source
                )
                assertEquals("$system $source", RomCompatibilityStatus.UNSUPPORTED, detection.status)
                assertEquals(RomHackProfile.UNSUPPORTED.id, detection.profile.id)
                assertEquals(sha, detection.sha256)
                assertEquals(preferred ?: source.substringBeforeLast('.'), title)
            }
        }

        // End to end through a SAF switch.
        val manager = resolvingManager("Pokemon Unbound FireRed.gbc") { ByteArrayInputStream(bytes) }
        val result = manager.switchRom(FakeUri("content://prov/document/msf%3A42"), profiles)
        assertTrue(result is SwitchResult.Success)
        val success = result as SwitchResult.Success
        assertEquals(RomHackProfile.UNSUPPORTED.id, success.profile.id)
        assertEquals("Pokemon Unbound FireRed", success.identity.displayName)
    }

    @Test
    fun sourceTitleStemDropsOnlyARomExtension() {
        assertEquals("Crystal", RomSessionManager.sourceTitleStem("Crystal.gbc"))
        assertEquals("Red", RomSessionManager.sourceTitleStem("content://prov/document/primary%3AROMs%2FRed.gb"))
        assertEquals("Notes.txt", RomSessionManager.sourceTitleStem("/sd/Notes.txt"))
        assertEquals(null, RomSessionManager.sourceTitleStem(null))
        assertEquals(null, RomSessionManager.sourceTitleStem("content://prov/"))
    }

    @Test
    fun targetSystemPrefersTheDisplayNameThenTheIdentifier() {
        assertEquals(SystemId.GBC, RomSessionManager.targetSystemFor("Crystal.gbc", "content://x/msf%3A1").id)
        assertEquals(SystemId.GB, RomSessionManager.targetSystemFor("content://x/msf%3A1", "/sd/Red.gb").id)
        assertEquals(SystemId.GBA, RomSessionManager.targetSystemFor(null, "content://x/msf%3A1").id)
        assertEquals(SystemId.NDS, RomSessionManager.targetSystemFor("Platinum.nds", null).id)
    }

    @Test
    fun gbaSourcesKeepTheExistingCacheFileName() {
        for (source in listOf(
            "Emerald.gba", "EMERALD.GBA", "Emerald.agb", "Emerald.bin",
            "/sd/roms/Emerald.gba", "file:///sd/roms/Emerald.gba",
            "content://prov/tree/primary%3AROMs/document/primary%3AROMs%2FEmerald.gba"
        )) {
            assertEquals(source, "$hash.gba", RomSessionManager.cachedRomFileName(hash, source))
        }
    }

    @Test
    fun otherSystemsCacheUnderTheirCanonicalExtension() {
        assertEquals("$hash.gb", RomSessionManager.cachedRomFileName(hash, "Red.gb"))
        assertEquals("$hash.gb", RomSessionManager.cachedRomFileName(hash, "/sd/roms/Red.SGB"))
        assertEquals("$hash.gbc", RomSessionManager.cachedRomFileName(hash, "Pokemon.Crystal.gbc"))
        assertEquals(
            "$hash.gbc",
            RomSessionManager.cachedRomFileName(hash, "content://prov/document/primary%3AROMs%2FCrystal.GBC")
        )
        assertEquals("$hash.nds", RomSessionManager.cachedRomFileName(hash, "file:///sd/roms/Platinum.nds"))
    }

    @Test
    fun unknownOrMissingSourceNamesFallBackToGba() {
        for (source in listOf(
            null, "", "  ", "Emerald", "Emerald.sav", "Emerald.gbc.bak", "incoming_1.tmp", ".gbc",
            "content://prov/document/msf%3A1234"
        )) {
            assertEquals("$source", "$hash.gba", RomSessionManager.cachedRomFileName(hash, source))
        }
    }
}
