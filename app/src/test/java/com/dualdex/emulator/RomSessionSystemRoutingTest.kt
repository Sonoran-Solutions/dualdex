package com.dualdex.emulator

import android.net.FakeUri
import android.net.Uri
import com.dualdex.community.CommunityManifestFixtures
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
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
        override fun queryProviderDisplayName(uri: Uri): String? = displayName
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
            override fun queryProviderDisplayName(uri: Uri): String? { queried += uri.toString(); return provider() }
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
    fun ndsFileWithoutItsCoreFailsFastWithoutCopyingOrTouchingTheActiveGbaSession() = runBlocking {
        val manager = newManager()
        val activeSha = startActiveGbaSession(manager)
        val eventsBefore = bridge.events.toList()
        val cacheBefore = cacheNames()

        val result = manager.switchRomFile(romFile("Platinum.nds", 0x22), emptyList(), preferredTitle = "Platinum")

        assertTrue(result is SwitchResult.Failure)
        val failure = result as SwitchResult.Failure
        assertFalse(failure.isAccessError)
        assertEquals(
            UserFacingErrorMapper.missingNdsCore(),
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
    fun opaqueSafUriResolvingToNdsWithoutItsCoreIsRejectedBeforeOpeningOrUnloading() = runBlocking {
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
    fun pickerOpenedNextWaveHacksAreRecognizedByTheirSourceFileName() = runBlocking {
        val profiles = profilesFromAssets()
        val files = mapOf(
            "run_and_bun" to "Pokemon Run & Bun v1.07.gba",
            "inflamed_red" to "Pokemon Inflamed Red.gba",
            "inclement_emerald" to "Pokemon Inclement Emerald 1.13.gba",
            "firered_rocket_edition" to "Pokemon FireRed Rocket Edition.gba",
            "firered_omega" to "Pokemon FireRed Omega.gba"
        )
        for ((id, name) in files) {
            val emerald = profiles.single { it.id == id }.baseGame == "Emerald"
            val vanillaName = if (emerald) "Pokemon Emerald" else "Pokemon FireRed"
            // 2 KiB stands for any non-retail (expanded) size; 16 MiB is a retail-size patch.
            for (length in listOf(2048, RomHackDetector.RETAIL_ROM_SIZE.toInt())) {
                val bytes = ByteArray(length)
                (if (emerald) "POKEMON EMERBPEE" else "POKEMON FIREBPRE").toByteArray(Charsets.US_ASCII).copyInto(bytes, 0xA0)
                // Distinct bytes, so every ROM has its own unknown hash.
                name.toByteArray().copyInto(bytes, 0x100)
                val sha = RomIdentity.calculateSha256(bytes).lowercase()
                val uri = FakeUri("content://com.android.providers.downloads.documents/document/msf%3A1234")
                fun open(title: String?) = runBlocking {
                    saveStateManager.activeIdentity = null // A fresh app start: no game is running.
                    resolvingManager(name) { ByteArrayInputStream(bytes) }.switchRom(uri, profiles, preferredTitle = title)
                }

                val picked = open(null)
                assertTrue("$name: $picked", picked is SwitchResult.Success)
                val success = picked as SwitchResult.Success
                assertEquals("$name $length", id, success.profile.id)
                // Cache and save identity are what they were before the source name was consulted.
                assertTrue(cacheNames().contains("$sha.gba"))
                assertEquals(sha, success.identity.storageKey)
                assertEquals(vanillaName, success.identity.displayName)
                assertEquals(RomIdentity.create(sha, vanillaName).legacyStorageKey, success.identity.legacyStorageKey)

                // Continue reopens it under the stored title, which names only the base game.
                val continued = open(settingsManager.lastPlayedRomTitle)
                assertEquals("$name $length", id, (continued as SwitchResult.Success).profile.id)
                assertEquals(vanillaName, continued.identity.displayName)
                assertEquals(id, (open(" ") as SwitchResult.Success).profile.id)
            }
        }
    }

    @Test
    fun encodedDocumentUrisKeepColonsInsideTheFileName() = runBlocking {
        val profiles = profilesFromAssets()
        val bytes = fireRedLookingBytes()
        val documents = "content://com.android.externalstorage.documents"
        for (address in listOf(
            "$documents/document/primary%3AROMs%2FPokemon%20FireRed%3A%20Rocket%20Edition.gba",
            "$documents/document/primary%3APokemon%20FireRed%3A%20Rocket%20Edition.gba",
            "$documents/tree/primary%3AROMs/document/primary%3AROMs%2FPokemon%20FireRed%3A%20Rocket%20Edition.gba"
        )) {
            // The picker supplies no title; Continue supplies the stored base-game one.
            for (title in listOf(null, "Pokemon FireRed")) {
                saveStateManager.activeIdentity = null
                // The real display-name lookup: the URI already names a ROM, so it is used as is.
                val result = newManager { ByteArrayInputStream(bytes) }
                    .switchRom(FakeUri(address), profiles, preferredTitle = title)
                assertTrue("$address $title: $result", result is SwitchResult.Success)
                val success = result as SwitchResult.Success
                assertEquals("$address $title", "firered_rocket_edition", success.profile.id)
                assertEquals("Pokemon FireRed", success.identity.displayName)
            }
        }
    }

    @Test
    fun sourceFileNameNeverOverridesAHackTitleOrGrantsTrust() {
        val profiles = profilesFromAssets()
        val file = File(testBaseDir, "rom.gba").apply { writeBytes(fireRedLookingBytes()) }
        fun detect(title: String?, source: String?) = RomSessionManager.detectSessionCompatibility(
            file, SystemDescriptor.forSystem(SystemId.GBA), RomIdentity.calculateSha256(file), profiles, title, source
        )

        assertEquals("inflamed_red", detect("Pokemon Inflamed Red", "Pokemon FireRed Omega.gba").first.profile.id)
        val omega = detect(null, "content://prov/document/primary%3AROMs%2FPokemon%20FireRed%20Omega.gba").first
        assertEquals("firered_omega", omega.profile.id)
        assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, omega.status)
        assertFalse(omega.mayReadLiveMemory)
        assertEquals("firered_rocket_edition", detect(null, "Pokemon FireRed: Rocket Edition.gba").first.profile.id)
        // A folder name, a plain base-game name or no name at all changes nothing.
        for (source in listOf("/sd/Pokemon FireRed Omega/rom.gba", "Pokemon FireRed.gba", "content://prov/document/msf%3A1", null)) {
            assertEquals("$source", detect(null, null), detect(null, source))
        }
    }

    @Test
    fun gameBoySessionsRecognizeTheirOwnProfilesLikeTheLibraryWithoutGrantingTrust() {
        val profiles = profilesFromAssets()
        val file = romFile("cached.tmp", 0x00)
        val unknownSha = RomIdentity.calculateSha256(file)
        fun hashOf(id: String) = profiles.single { it.id == id }.sha256Hashes.single()

        for ((system, source, sha, id) in listOf(
            SessionCase(SystemId.GB, "renamed.gb", hashOf("gb_red"), "gb_red"),
            SessionCase(SystemId.GBC, "renamed.gbc", hashOf("gbc_crystal"), "gbc_crystal"),
            SessionCase(SystemId.GB, "Gold.gb", hashOf("gbc_gold"), "gbc_gold"),
            SessionCase(SystemId.GBC, "Pokemon Prism.gbc", unknownSha, "gbc_prism"),
            SessionCase(SystemId.GBC, "content://prov/document/primary%3AROMs%2FPokemon%20Crystal%20Clear.gbc", unknownSha, "gbc_crystal_clear")
        )) {
            val (session, title) = RomSessionManager.detectSessionCompatibility(
                file, SystemDescriptor.forSystem(system), sha, profiles, null, source
            )
            assertEquals(source, id, session.detectedProfile?.id)
            assertEquals(RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, session.status)
            assertEquals(sha, session.sha256)
            assertFalse(source, session.isVerified)
            assertFalse(source, session.mayReadLiveMemory)
            // The source name, not the profile name, still titles the session (legacy save key).
            assertEquals(RomSessionManager.sourceTitleStem(source), title)

            val library = RomHackDetector.detectCompatibilityFromBytes(
                ByteArray(192), sha, profiles, SystemDescriptor.lastNameSegment(source)!!, file.length()
            )
            assertEquals("library and session must agree on $source", library, session)
        }

        // The same names and hashes in a GBA session select no Game Boy profile.
        for ((name, sha) in listOf("Pokemon Polished Crystal.gba" to unknownSha, "red.gba" to hashOf("gb_red"))) {
            val (gba, _) = RomSessionManager.detectSessionCompatibility(
                file, SystemDescriptor.forSystem(SystemId.GBA), sha, profiles, name.substringBeforeLast('.'), name
            )
            assertEquals(name, RomCompatibilityStatus.UNSUPPORTED, gba.status)
        }
    }

    private data class SessionCase(val system: SystemId, val source: String, val sha256: String, val profileId: String)

    @Test
    fun sourceTitleStemDropsOnlyARomExtension() {
        assertEquals("Crystal", RomSessionManager.sourceTitleStem("Crystal.gbc"))
        assertEquals("Pokemon: Prism", RomSessionManager.sourceTitleStem("Pokemon: Prism.gbc"))
        assertEquals("Red", RomSessionManager.sourceTitleStem("content://prov/document/primary%3AROMs%2FRed.gb"))
        assertEquals("Notes.txt", RomSessionManager.sourceTitleStem("/sd/Notes.txt"))
        assertEquals(null, RomSessionManager.sourceTitleStem(null))
        assertEquals(null, RomSessionManager.sourceTitleStem("content://prov/"))
    }

    @Test
    fun providerDisplayNameOverridesUriExtensionAndPreservesColonsForLibraryParity() = runBlocking {
        val profiles = profilesFromAssets()
        val gbBytes = ByteArray(32 * 1024) { 0x11 }
        val gbaBytes = ByteArray(1024 * 1024) { 0x22 }

        fun switchFresh(displayName: String?, uri: String, bytes: ByteArray): SwitchResult.Success {
            saveStateManager.activeIdentity = null
            cacheDir.listFiles()?.forEach { it.delete() }
            val result = runBlocking {
                resolvingManager(displayName) { ByteArrayInputStream(bytes) }
                    .switchRom(FakeUri(uri), profiles)
            }
            assertTrue("expected Success for $displayName / $uri but got $result", result is SwitchResult.Success)
            return result as SwitchResult.Success
        }

        // 1. Opaque content URI carrying an extension: provider display name wins.
        val opaqueExt = switchFresh("Pokemon Prism.gbc", "content://prov/document/42.gbc", gbBytes)
        assertEquals("gbc_prism", opaqueExt.profile.id)
        assertFalse(opaqueExt.profile.isVerified)
        assertTrue(cacheNames().contains("${opaqueExt.identity.sha256.lowercase()}.gbc"))

        // 2. Display name with colon punctuation matches LibraryStore identically.
        val withColon = switchFresh("Pokemon: Prism.gbc", "content://prov/document/msf%3A99", gbBytes)
        assertEquals("gbc_prism", withColon.profile.id)
        assertEquals("Pokemon: Prism", withColon.identity.displayName)
        val libraryColon = RomHackDetector.detectCompatibilityFromBytes(
            ByteArray(192), withColon.identity.sha256, profiles, "Pokemon: Prism.gbc", gbBytes.size.toLong()
        )
        assertEquals(libraryColon.detectedProfile?.id, withColon.profile.id)

        // 3. Conflicting extensions: provider says .gba while URI ends in .gbc -> stays GBA and never matches GBC Prism.
        val conflicting = switchFresh("Pokemon Prism.gba", "content://prov/document/Pokemon%20Prism.gbc", gbaBytes)
        assertEquals(RomHackProfile.UNSUPPORTED.id, conflicting.profile.id)
        assertTrue(cacheNames().contains("${conflicting.identity.sha256.lowercase()}.gba"))
        val libraryConflict = RomHackDetector.detectCompatibilityFromBytes(
            ByteArray(192), conflicting.identity.sha256, profiles, "Pokemon Prism.gba", gbaBytes.size.toLong()
        )
        assertEquals(RomCompatibilityStatus.UNSUPPORTED, libraryConflict.status)

        // 4. Null provider display name falls back cleanly to the URI string.
        val fallbackUri = switchFresh(null, "content://prov/document/primary%3AROMs%2FPokemon%20Prism.gbc", gbBytes)
        assertEquals("gbc_prism", fallbackUri.profile.id)
        assertEquals("Pokemon Prism", fallbackUri.identity.displayName)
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
