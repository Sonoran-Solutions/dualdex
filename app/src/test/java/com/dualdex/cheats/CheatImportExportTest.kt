package com.dualdex.cheats

import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.system.SystemId
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class CheatImportExportTest {
    private val rom = RomIdentity.create("1".repeat(64), "Synthetic")
    private val other = RomIdentity.create("2".repeat(64), "Synthetic B")
    private val key = "cheats_${rom.sha256}"
    private lateinit var base: File

    private class Bridge : LibretroCoreBridge {
        val sets = mutableListOf<String>()
        var resets = 0
        override fun loadRom(romPath: String) = true
        override fun cheatReset() { resets++ }
        override fun cheatSet(index: Int, enabled: Boolean, code: String) { sets += code }
    }
    private val bridge = Bridge()
    private val core = LibretroCoreCoordinator(bridge)

    private fun bind(identity: RomIdentity = rom, system: SystemId = SystemId.GBA) = core.executeExclusive {
        core.loadRom(identity.sha256)
        core.bindCheatRom(identity, system)
    }

    @Before fun setUp() { base = Files.createTempDirectory("cheat-store-test").toFile(); bind() }
    @After fun tearDown() { base.deleteRecursively() }

    private fun custom(id: String, code: String = "82025840 0044", enabled: Boolean = true) =
        CheatItem(id = id, name = "Cheat $id", code = code, enabled = enabled)

    // ---- .cht and text ---------------------------------------------------------------------

    @Test fun chtImportIgnoresEnableFlags() {
        val parsed = CheatExchange.parse("""
            cheats = 2

            cheat0_desc = "First = one"
            cheat0_code = "82025840+0044+D8BAE4D9+4864DCE5"
            cheat0_enable = true

            cheat1_desc = Unquoted
            cheat1_code = 82025840 0045
            cheat1_enable = "false"
            cheat1_handler = "0"
        """.trimIndent().replace("\n", "\r\n"), CheatSystem.GBA)
        assertNull(parsed.error)
        assertEquals(listOf("First = one", "Unquoted"), parsed.entries.map { it.name })
        assertEquals(listOf("82025840 0044\nD8BAE4D9 4864DCE5", "82025840 0045"), parsed.entries.map { it.code })
        assertTrue(parsed.entries.none { it.enabled || it.isPreset || it.disabledReason != null })
    }

    @Test fun malformedFilesImportNothingAndNameTheLine() {
        val entry = "cheat0_code = \"82025840+0044\""
        for ((text, expected) in listOf(
            "cheats = 1\n$entry\nnot a setting" to "Line 3",
            "cheats = 1\ncheat0_code = \"82025840+0044" to "Line 2",
            "cheats = 1\ncheat0_code = \"82025840\" 0044\"" to "Line 2",
            "cheats = 1\n$entry\n$entry" to "Line 3",
            "cheats = 1\ncheats = 1\n$entry" to "Line 2",
            "cheats = -1\n$entry" to "Line 1",
            "cheats = 99999999999\n$entry" to "Line 1",
            "cheats = ${CheatExchange.MAX_ENTRIES + 1}\n$entry" to "Line 1",
            "cheats = 1\nshader = 1\n$entry" to "Line 2",
            "cheats = 1\n$entry\ncheat0_enable = maybe" to "Line 3",
            "cheats = 1\n$entry\ncheat1_code = \"82025840+0044\"" to "beyond",
            entry to "Missing",
            "cheats = 0" to "No cheats",
            "" to "No cheats",
            "# nothing" to "No cheats",
            "82025840 0044\u0000" to "Line 1",
            "82025840 0044\n[Late header]\n82025840 0044" to "Line 2",
            "x".repeat(CheatExchange.MAX_LINE_CHARS + 1) to "Line 1",
            "a\n".repeat(CheatExchange.MAX_FILE_BYTES) to "too large",
            "[x]\n82025840 0044\n".repeat(CheatExchange.MAX_ENTRIES + 1) to "limit"
        )) {
            val parsed = CheatExchange.parse(text, CheatSystem.GBA)
            assertTrue("${text.take(60)} -> ${parsed.error}", parsed.error.orEmpty().contains(expected))
            assertTrue(parsed.entries.isEmpty() && parsed.rejected.isEmpty())
        }
    }

    @Test fun unusableEntriesAreRejectedIndividuallyWithReasons() {
        val parsed = CheatExchange.parse("""
            cheats = 5
            cheat0_desc = "Good"
            cheat0_code = "82025840+0044"
            cheat1_desc = "Placeholder"
            cheat1_code = "82025840+????"
            cheat2_desc = "Game Boy"
            cheat2_code = "00A-17B-C49"
            cheat3_desc = "Memory"
            cheat3_code = ""
            cheat3_handler = "1"
        """.trimIndent(), CheatSystem.GBA)
        assertEquals(listOf("Good"), parsed.entries.map { it.name })
        assertEquals(4, parsed.rejected.size)
        assertTrue(parsed.rejected[1].contains("Game Genie"))
        assertTrue(parsed.rejected[2].contains("memory handler"))
        assertTrue(parsed.rejected[3].startsWith("Imported cheat 5"))
    }

    @Test fun plainTextWithAndWithoutHeaders() {
        val named = CheatExchange.parse("\uFEFF# file\n[One]\n82025840 0044\n// x\n82025840 0045\n\n[]\n82025840 0046", CheatSystem.GBA)
        assertEquals(listOf("One" to "82025840 0044\n82025840 0045", "Imported cheat 2" to "82025840 0046"),
            named.entries.map { it.name to it.code })
        val bare = CheatExchange.parse("00a17bc49", CheatSystem.GB_GBC)
        assertEquals("00A-17B-C49", bare.entries.single().code)
    }

    @Test fun exportRoundTripsEverySystemInBothFormats() {
        val samples = mapOf(
            CheatSystem.GBA to listOf("82025840 0044\nD8BAE4D9 4864DCE5", "82025840 0045"),
            CheatSystem.GB_GBC to listOf("00A-17B-C49\n3E1-2FF", "010116D0\n010217D0"),
            CheatSystem.NDS to listOf("94000130 FFFB0000\nD2000000 00000000")
        )
        for ((system, codes) in samples) for (format in CheatExchangeFormat.entries) {
            val cheats = codes.mapIndexed { i, code -> custom("[\"$i\"]\nx", code) }
            val export = CheatExchange.export(cheats, system, format)
            assertEquals(codes.size, export.exported)
            val parsed = CheatExchange.parse(export.text, system)
            assertNull("${parsed.error}", parsed.error)
            assertTrue(parsed.rejected.isEmpty())
            assertEquals(codes, parsed.entries.map { it.code })
            assertEquals(codes.indices.map { "Cheat ['$it'] x" }, parsed.entries.map { it.name })
            assertTrue(parsed.entries.none { it.enabled })
        }
    }

    @Test fun exportNeverCarriesQuarantinedOrBuiltInEntries() {
        val export = CheatExchange.export(listOf(
            custom("ok"),
            custom("built-in").copy(isPreset = true),
            custom("quarantined").copy(disabledReason = CheatManager.UNKNOWN_SOURCE),
            custom("broken", "nope")
        ), CheatSystem.GBA, CheatExchangeFormat.CHT)
        assertEquals(1, export.exported)
        assertEquals(3, export.skipped)
        assertFalse(export.text.contains("built-in") || export.text.contains("quarantined"))
    }

    @Test fun readBoundedRejectsOversizeAndInvalidUtf8() {
        val limit = ByteArray(CheatExchange.MAX_FILE_BYTES) { 'a'.code.toByte() }
        assertEquals(limit.size, CheatExchange.readBounded(limit.inputStream())!!.length)
        assertNull(CheatExchange.readBounded((limit + 'a'.code.toByte()).inputStream()))
        assertNull(CheatExchange.readBounded(byteArrayOf(0xC3.toByte(), 0x28).inputStream()))
    }

    // ---- Manager import --------------------------------------------------------------------

    @Test fun managerForcesImportsToDisabledCustomEntriesAndDispatchesNothing() {
        val storage = mutableMapOf<String, String>()
        val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
        assertTrue(manager.addCheat(rom, custom("active")).accepted)
        bridge.sets.clear()
        val resets = bridge.resets
        val hostile = custom("active", "82025840 0099").copy(isPreset = true, enabled = true, disabledReason = "x")
        assertTrue(manager.importCheats(rom, listOf(hostile, hostile, custom("active"))).accepted)
        val saved = manager.getCheats(rom)
        assertEquals(2, saved.size)
        assertTrue(saved.first().enabled)
        with(saved.last()) {
            assertFalse(enabled || isPreset)
            assertNull(disabledReason)
            assertNotEquals("active", id)
        }
        assertTrue(bridge.sets.isEmpty())
        assertEquals(resets, bridge.resets)
        assertFalse(manager.importCheats(rom, listOf(hostile)).accepted)
        assertTrue(manager.applyCheats(rom).accepted)
        assertEquals(listOf("82025840 0044"), bridge.sets)
    }

    @Test fun importIsRefusedForStaleRomFullListAndUnreadableStore() {
        val storage = mutableMapOf<String, String>()
        val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
        assertEquals(CheatResult.stale, manager.importCheats(other, listOf(custom("a"))))
        val many = (0..CheatExchange.MAX_ENTRIES).map { custom("$it") }
        assertFalse(manager.importCheats(rom, many).accepted)
        assertTrue(storage.isEmpty())
        storage[key] = "[{broken"
        assertFalse(manager.importCheats(rom, listOf(custom("a"))).accepted)
        assertEquals("[{broken", storage[key])
        assertNull(manager.exportCheats(rom, CheatExchangeFormat.CHT))
    }

    @Test fun managerUsesTheLoadedConsoleForValidationAndDispatch() {
        val storage = mutableMapOf<String, String>()
        val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
        assertEquals(CheatManager.WRONG_SYSTEM, manager.addCheat(rom, custom("gg", "00a17bc49")).message)
        assertTrue(bridge.sets.isEmpty())
        assertNull(manager.systemFor(other))

        bind(other, SystemId.GBC)
        assertEquals(CheatSystem.GB_GBC, manager.systemFor(other))
        assertTrue(manager.addCheat(other, custom("gg", "00a17bc49")).accepted)
        assertEquals(listOf("00A-17B-C49"), bridge.sets)
        assertEquals(CheatManager.WRONG_SYSTEM, manager.addCheat(other, custom("gba")).message)

        // Reading the Game Boy list while a GBA ROM is loaded must not disable its entries.
        bind(rom)
        assertTrue(manager.getCheats(other).first { it.id == "gg" }.enabled)
        bridge.sets.clear()
        assertFalse(manager.applyCheats(other).accepted)
        assertTrue(bridge.sets.isEmpty())

        bind(other, SystemId.NDS)
        assertFalse(manager.getCheats(other).any { it.enabled })
    }

    // ---- File store and hostile JSON -------------------------------------------------------

    private fun storeManager(store: CheatStore = CheatStore(base), legacy: MutableMap<String, String>? = null) =
        CheatManager(memoryStorage = legacy, coreCoordinator = core, fileStore = store)
    private val storeFile get() = File(base, "cheats_v2/$key.json")

    @Test fun fileStorePersistsAtomicallyAndLeavesNoTemporaryFiles() {
        assertTrue(storeManager().addCheat(rom, custom("a")).accepted)
        assertTrue(storeManager().addCheat(rom, custom("b")).accepted)
        assertEquals(listOf("a", "b"), storeManager().getCheats(rom).map { it.id })
        assertEquals(listOf(storeFile.name), storeFile.parentFile!!.list()!!.toList())
        assertTrue(storeManager().getCheats(other).isEmpty())
    }

    @Test fun fileStoreReadsOlderStorageUntilItsFirstWrite() {
        val legacy = mutableMapOf<String, String>()
        assertTrue(CheatManager(memoryStorage = legacy, coreCoordinator = core).addCheat(rom, custom("old")).accepted)
        val before = legacy.toMap()
        val manager = storeManager(legacy = legacy)
        assertEquals(listOf("old"), manager.getCheats(rom).map { it.id })
        assertFalse(storeFile.exists())
        assertTrue(manager.deleteCheat(rom, "old").accepted)
        assertTrue(storeFile.isFile)
        assertTrue(manager.getCheats(rom).isEmpty())
        assertEquals(before, legacy)
    }

    @Test fun corruptFilesAreKeptByteForByte() {
        storeFile.parentFile!!.mkdirs()
        for (bytes in listOf(
            "[{broken".toByteArray(), "{}".toByteArray(), "[1]".toByteArray(), ByteArray(0),
            byteArrayOf('['.code.toByte(), 0xC3.toByte(), 0x28, ']'.code.toByte())
        )) {
            storeFile.writeBytes(bytes)
            val manager = storeManager()
            assertTrue(manager.getCheats(rom).isEmpty())
            for (result in listOf(
                manager.addCheat(rom, custom("a")), manager.saveCheats(rom, emptyList()),
                manager.disableAllCheats(rom), manager.deleteCheat(rom, "a"), manager.applyCheats(rom)
            )) assertFalse(result.accepted)
            assertArrayEquals(bytes, storeFile.readBytes())
        }
        assertTrue(bridge.sets.isEmpty())
    }

    @Test fun symbolicLinksAreNeverFollowed() {
        val outside = Files.createTempDirectory("cheat-outside").toFile()
        try {
            val victim = File(outside, "victim.json").apply { writeText("[]") }
            storeFile.parentFile!!.mkdirs()
            for (destination in listOf(victim, File(outside, "missing.json"))) {
                Files.createSymbolicLink(storeFile.toPath(), destination.toPath())
                assertFalse(storeManager().addCheat(rom, custom("a")).accepted)
                assertThrows(IOException::class.java) { CheatStore(base).read(key) }
                assertTrue(Files.isSymbolicLink(storeFile.toPath()))
                Files.delete(storeFile.toPath())
            }
            // A planted temp link is replaced, not written through.
            Files.createSymbolicLink(File(storeFile.parentFile, ".$key.json.tmp").toPath(), victim.toPath())
            assertTrue(storeManager().addCheat(rom, custom("a")).accepted)
            assertEquals("[]", victim.readText())

            storeFile.parentFile!!.deleteRecursively()
            Files.createSymbolicLink(storeFile.parentFile!!.toPath(), outside.toPath())
            assertFalse(storeManager().addCheat(rom, custom("a")).accepted)
            assertEquals(listOf("victim.json"), outside.list()!!.toList())
        } finally { outside.deleteRecursively() }
    }

    @Test fun trustedBaseMayItselfBeReachedThroughALink() {
        val link = File(base, "linked-base")
        val real = File(base, "real-base").apply { mkdirs() }
        Files.createSymbolicLink(link.toPath(), real.toPath())
        CheatStore(link).write(key, "[]")
        assertEquals("[]", CheatStore(real).read(key))
    }

    @Test fun storeRejectsForeignKeysAndOversizeData() {
        val store = CheatStore(base)
        store.write(key, "[]")
        for (bad in listOf("../escape", "cheats_short", "cheats_" + "G".repeat(64), "")) {
            assertThrows(IOException::class.java) { store.write(bad, "[]") }
        }
        assertThrows(IOException::class.java) { store.write(key, "x".repeat(CheatStore.MAX_FILE_BYTES + 1)) }
        assertEquals("[]", store.read(key))
        assertThrows(IllegalArgumentException::class.java) { CheatStore(base, "../up") }
    }

    @Test fun deeplyNestedOrDisguisedJsonIsRefusedBeforeParsing() {
        val deep = "[".repeat(200_000)
        val nested = deep + "]".repeat(200_000)
        for (hostile in listOf(
            deep, nested, "[{\"a\":".repeat(100_000),
            // Balanced for a scanner that mistakes the disguised quote for the start of a string.
            "['\"'," + nested + ",'\"']", "[/*\"*/" + nested + "/*\"*/]", "[#\"\n" + nested + "#\"\n]",
            "]", "[\"open"
        )) {
            assertFalse(CheatJsonGuard.isSafe(hostile))
            val storage = mutableMapOf(key to hostile)
            val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
            assertTrue(manager.getCheats(rom).isEmpty())
            assertFalse(manager.addCheat(rom, custom("a")).accepted)
            assertEquals(hostile, storage[key])
        }
        // Brackets and escapes inside strings are ordinary text.
        assertTrue(CheatJsonGuard.isSafe("""[{"name":"[[[[[[[[[[ \" \\ / # '"}]"""))
    }

    @Test fun namesFullOfJsonSyntaxStillRoundTripThroughStorage() {
        val manager = storeManager()
        val name = "[[[[[[[[[[{{\"\\'/#;=</script>"
        assertTrue(manager.addCheat(rom, custom("a").copy(name = name)).accepted)
        assertEquals(name, storeManager().getCheats(rom).single().name)
    }
}
