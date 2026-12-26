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
            "[x]\n82025840 0044\n".repeat(CheatExchange.MAX_ENTRIES + 1) to "limit",
            // Damaged headers: the third line's code must not be attached to an entry it is not part of.
            "[One]\n82025840 0044\n[Two\n82025840 0045\n[Three]\n82025840 0046" to "Line 3",
            "[One]\n82025840 0044\n  [Two  \n82025840 0045" to "Line 3",
            "[One]\n82025840 0044\nTwo]\n82025840 0045" to "Line 3",
            "[One]\n82025840 0044]" to "Line 2",
            "[One]\n82025840 0044 [Two]" to "Line 2",
            "[One] 82025840 0044" to "Line 1",
            "[One] [Two]\n82025840 0044" to "Line 1",
            "[One]]\n82025840 0044" to "Line 1",
            "[" to "Line 1", "]" to "Line 1", "# x\n[]\n82025840 0044" to "Line 2", "[ \t]\n82025840 0044" to "Line 1"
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
        val named = CheatExchange.parse("\uFEFF# file\n[One]\n82025840 0044\n// [x\n82025840 0045\n\n[Two [b]]\n82025840 0046", CheatSystem.GBA)
        assertEquals(listOf("One" to "82025840 0044\n82025840 0045", "Two [b]" to "82025840 0046"),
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

    @Test fun exportedNamesNeverProduceAFileThatImportRefuses() {
        val names = listOf("", " ", "[", "]", "][", "a]b", "[Two", "x".repeat(119) + "[y]", "#", "cheats = 9")
        val cheats = names.mapIndexed { i, name -> custom("$i").copy(name = name) }
        for (format in CheatExchangeFormat.entries) {
            val parsed = CheatExchange.parse(CheatExchange.export(cheats, CheatSystem.GBA, format).text, CheatSystem.GBA)
            assertNull("${parsed.error}", parsed.error)
            assertEquals(names.size, parsed.entries.size)
            assertEquals("Cheat 1", parsed.entries.first().name)
        }
    }

    /** Each entry is valid by itself; together they pass 512 KiB. */
    private fun bulky(count: Int) = (0 until count).map { entry ->
        custom("$entry", (0 until CheatCodePayload.MAX_CODES).joinToString("\n") {
            "82025840 %04X%04X".format(entry, it)
        })
    }

    @Test fun oversizedExportsAreRefusedAndTheLargestAcceptedOnesReimport() {
        for (format in CheatExchangeFormat.entries) {
            val refused = CheatExchange.export(bulky(57), CheatSystem.GBA, format)
            assertEquals("", refused.text)
            assertEquals(0, refused.exported)
            assertTrue(refused.error!!, refused.error!!.contains("512 KiB") && refused.error!!.contains("Delete"))

            val accepted = CheatExchange.export(bulky(56), CheatSystem.GBA, format)
            assertNull(accepted.error)
            val bytes = accepted.text.toByteArray()
            assertTrue(bytes.size <= CheatExchange.MAX_FILE_BYTES)
            val parsed = CheatExchange.parse(CheatExchange.readBounded(bytes.inputStream())!!, CheatSystem.GBA)
            assertNull(parsed.error)
            assertEquals(56, parsed.entries.size)
        }
        val tooMany = (0..CheatExchange.MAX_ENTRIES).map { custom("$it") }
        assertTrue(CheatExchange.export(tooMany, CheatSystem.GBA, CheatExchangeFormat.CHT).error!!.contains("500"))
    }

    @Test fun exportSizeCountsUtf8BytesOfNames() {
        // 500 names of 120 three-byte characters: 180 KB more than their UTF-16 length suggests.
        val codes = (0 until 48).joinToString("\n") { "82025840 0044%04X".format(it) }
        val cheats = (0 until CheatExchange.MAX_ENTRIES).map { custom("$it", codes).copy(name = "\u3042".repeat(120)) }
        for (format in CheatExchangeFormat.entries) {
            assertNotNull(CheatExchange.export(cheats, CheatSystem.GBA, format).error)
            assertNull(CheatExchange.export(cheats.map { it.copy(name = "a".repeat(120)) }, CheatSystem.GBA, format).error)
        }
    }

    @Test fun pastedTextIsMeasuredInUtf8BytesLikeAFile() {
        val entry = "[a]\n82025840 0044\n"
        val line = "# " + "\u3042".repeat(1000) + "\n"
        val big = entry + line.repeat(180)
        assertTrue(big.length < CheatExchange.MAX_FILE_BYTES && big.toByteArray().size > CheatExchange.MAX_FILE_BYTES)
        assertTrue(CheatExchange.parse(big, CheatSystem.GBA).error!!.contains("too large"))
        assertNull(CheatExchange.readBounded(big.toByteArray().inputStream()))

        // The same boundary for both, to the byte.
        val rest = CheatExchange.MAX_FILE_BYTES - (entry + line.repeat(100)).toByteArray().size
        val exact = entry + line.repeat(100) + ("#".repeat(99) + "\n").repeat(rest / 100) + "\n".repeat(rest % 100)
        assertEquals(CheatExchange.MAX_FILE_BYTES, exact.toByteArray().size)
        assertNull(CheatExchange.parse(exact, CheatSystem.GBA).error)
        assertNotNull(CheatExchange.readBounded(exact.toByteArray().inputStream()))
        assertNotNull(CheatExchange.parse(exact + "\n", CheatSystem.GBA).error)
        assertNull(CheatExchange.readBounded((exact + "\n").toByteArray().inputStream()))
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
        val hostile = custom("active", "82025840 0099").copy(enabled = true, disabledReason = "x")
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

    @Test fun importCannotCopyAQuarantinedBuiltIn() {
        val storage = mutableMapOf<String, String>()
        val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
        val original = custom("old", "82025840 00aa\nD8BAE4D9 4864DCE5").copy(name = "old", isPreset = true)
        manager.saveCheats(rom, listOf(original))
        assertEquals(CheatManager.UNVERIFIED, manager.getCheats(rom).single().disabledReason)
        val before = storage.toMap()
        for (text in listOf(
            "[old]\n82025840 00AA\nD8BAE4D9 4864DCE5", "[Renamed]\n82025840 00AA\nD8BAE4D9 4864DCE5",
            "[x]\n# note\n82025840+00aa+d8bae4d9:4864dce5", "[x]\n\n 82025840\t00Aa\n\n// y\nD8BAE4D9 4864dce5 "
        )) {
            val parsed = CheatExchange.parse(text, CheatSystem.GBA)
            assertEquals(1, parsed.entries.size)
            val result = manager.importCheats(rom, parsed.entries)
            assertFalse(text, result.accepted)
            assertTrue(result.message, result.message.contains("built-in"))
            // The raw text through the manager API, without the parser's canonical form.
            assertFalse(manager.importCheats(rom, listOf(custom("n", text.substringAfter("]\n")))).accepted)
            assertEquals(before, storage)
        }
        // Other entries in the same file are still imported.
        val mixed = manager.importCheats(rom, listOf(original.copy(id = "n", isPreset = false), custom("new")))
        assertTrue(mixed.accepted)
        assertTrue(mixed.message, mixed.message.contains("Imported 1") && mixed.message.contains("Skipped 1"))
        assertEquals(listOf("old", "Cheat new"), manager.getCheats(rom).map { it.name })
        assertTrue(manager.applyCheats(rom).accepted)
        assertTrue(bridge.sets.isEmpty())
        assertEquals(1, manager.exportCheats(rom, CheatExchangeFormat.CHT)!!.exported)
    }

    /** Everything import strips from a line: space, tab, NBSP, em, ideographic and line separator, BOM. */
    private val padding = listOf(" ", "\t", "\u00A0", "\u2003", "\u3000", "\u2028", "\uFEFF", "\uFEFF\u00A0 \u2003")

    /** Saves [code] as a quarantined built-in, then asserts that no import of [texts] gets past it. */
    private fun assertQuarantineRefuses(code: String, texts: List<String>) {
        val storage = mutableMapOf<String, String>()
        val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
        assertTrue(manager.saveCheats(rom, listOf(custom("old", code).copy(isPreset = true))).accepted)
        with(manager.getCheats(rom).single()) {
            assertEquals(code, this.code)
            assertEquals(CheatManager.UNVERIFIED, disabledReason)
        }
        val before = storage.toMap()
        for (text in texts) {
            val label = (code + " <- " + text).map { if (it in ' '..'~') "$it" else "\\u%04X".format(it.code) }
                .joinToString("")
            val parsed = CheatExchange.parse(text, CheatSystem.GBA)
            assertEquals(label, 1, parsed.entries.size)
            val result = manager.importCheats(rom, parsed.entries)
            assertFalse(label, result.accepted)
            assertTrue(label, result.message.contains("built-in"))
            assertFalse(label, manager.importCheats(rom, listOf(custom("n", text))).accepted)
            assertEquals(label, before, storage)
        }
    }

    @Test fun paddingNeverHidesAQuarantinedBuiltInFromImport() {
        val lines = listOf("82025840 0044", "D8BAE4D9 4864DCE5")
        val plain = lines.joinToString("\n")
        for (pad in padding) {
            for (saved in listOf(
                pad + plain, plain + pad, lines.joinToString("\n") { pad + it }, lines.joinToString("\r\n") { it + pad },
                "$pad# note\n$plain", "$pad// note\n$pad\n$plain"
            )) {
                assertQuarantineRefuses(saved, listOf(saved, plain))
                assertQuarantineRefuses(plain, listOf(saved))
            }
        }
    }

    @Test fun quarantinedImportFileTextIsRefusedToo() {
        val code = "82025840 0044"
        assertQuarantineRefuses("[Old]\n$code", listOf(code))
        assertQuarantineRefuses("cheats = 1\ncheat0_code = \"82025840+0044\"", listOf(code))
    }

    @Test fun paddingIsStrippedAroundLinesButNeverInsideCodes() {
        for (pad in padding) {
            val text = CheatExchange.parse("$pad[Name]$pad\n${pad}82025840 0044$pad\n$pad", CheatSystem.GBA)
            assertEquals(listOf("Name" to "82025840 0044"), text.entries.map { it.name to it.code })
            val cht = CheatExchange.parse("${pad}cheats = 1\n${pad}cheat0_code$pad=${pad}82025840+0044$pad", CheatSystem.GBA)
            assertEquals(listOf("82025840 0044"), cht.entries.map { it.code })
            if (pad == " " || pad == "\t") continue // Ordinary word separators.
            assertTrue(CheatExchange.parse("82025840${pad}0044", CheatSystem.GBA).entries.isEmpty())
            assertNull(CheatCodePayload.normalize("${pad}82025840 0044"))
        }
        // Stripping padding must not admit characters that only become hex digits when uppercased.
        for (text in listOf("82025840 00\uFB00", "\uFEFF82025840 00\uFB00", "\u00A082025840 00\uFB00\u2003")) {
            val parsed = CheatExchange.parse(text, CheatSystem.GBA)
            assertTrue(parsed.entries.isEmpty())
            assertEquals(1, parsed.rejected.size)
            assertNull(CheatCodePayload.normalize(text))
        }
    }

    @Test fun importOfSavedListKeepsProvenance() {
        val storage = mutableMapOf(key to """[
          {"id":"p","name":"Built-in","code":"82025840 0001","enabled":true,"isPreset":true},
          {"id":"u","name":"Unknown","code":"82025840 0002","enabled":true},
          {"id":"m","name":"Malformed built-in","code":"82025840\n0003","enabled":true,"isPreset":true},
          {"id":"c","name":"Mine","code":"82025840 0004","enabled":true,"isPreset":false}
        ]""")
        val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
        val saved = manager.getCheats(rom)
        assertEquals(listOf(CheatManager.UNVERIFIED, CheatManager.UNKNOWN_SOURCE, CheatManager.UNVERIFIED, null),
            saved.map { it.disabledReason })
        val before = storage.toMap()
        assertFalse(manager.importCheats(rom, saved).accepted)
        // A quarantined payload that is malformed by line breaks is still recognized once repaired.
        assertFalse(manager.importCheats(rom, listOf(custom("x", "82025840 0003"))).accepted)
        assertEquals(before, storage)

        // Provenance is refused even where the ROM has no saved copy to compare with.
        bind(other)
        for (entry in saved.take(3) + custom("r").copy(disabledReason = CheatManager.UNVERIFIED)) {
            assertFalse(manager.importCheats(other, listOf(entry)).accepted)
        }
        assertTrue(manager.getCheats(other).isEmpty())
        // Quarantine is per ROM, so an ordinary import of the same payload elsewhere is allowed.
        assertTrue(manager.importCheats(other, listOf(custom("x", "82025840 0001"))).accepted)
    }

    @Test fun entryLimitAppliesToEveryWayOfGrowingTheList() {
        fun distinct(count: Int) = (0 until count).map { custom("$it", "82025840 %04X".format(it), enabled = false) }
        val storage = mutableMapOf<String, String>()
        val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
        val max = CheatExchange.MAX_ENTRIES
        val refused = manager.saveCheats(rom, distinct(max + 1))
        assertFalse(refused.accepted)
        assertTrue(refused.message.contains("$max"))
        assertTrue(storage.isEmpty())
        assertTrue(manager.saveCheats(rom, distinct(max)).accepted)
        val full = storage.toMap()
        assertFalse(manager.saveCheats(rom, distinct(max + 1)).accepted)
        assertFalse(manager.addCheat(rom, custom("extra", "82025840 FFFF")).accepted)
        assertFalse(manager.importCheats(rom, listOf(custom("extra", "82025840 FFFF"))).accepted)
        assertEquals(full, storage)

        // A longer list from before the limit is kept, and can be edited and reduced but not extended.
        storage[key] = org.json.JSONArray(distinct(max + 2).map {
            mapOf("id" to it.id, "name" to it.name, "code" to it.code, "enabled" to false, "isPreset" to false)
        }).toString()
        assertEquals(max + 2, manager.getCheats(rom).size)
        assertFalse(manager.addCheat(rom, custom("extra", "82025840 FFFF")).accepted)
        assertTrue(manager.toggleCheat(rom, "0", true).accepted)
        assertTrue(manager.deleteCheat(rom, "1").accepted)
        assertEquals(max + 1, manager.getCheats(rom).size)
    }

    @Test fun multilineGameBoyCodesAreNeverDispatchedToAGbaCore() {
        val block = "# a\n010116D0\n\n// b\n010217D0"
        val manager = CheatManager(memoryStorage = mutableMapOf(), coreCoordinator = core)
        assertEquals(CheatManager.WRONG_SYSTEM, manager.addCheat(rom, custom("gs", block)).message)
        assertTrue(CheatExchange.parse(block, CheatSystem.GBA).entries.isEmpty())
        assertTrue(bridge.sets.isEmpty())
        bind(other, SystemId.GB)
        assertTrue(manager.addCheat(other, custom("gs", block)).accepted)
        assertEquals(listOf("010116D0\n010217D0"), bridge.sets)
    }

    @Test fun importIsRefusedForStaleRomFullListAndUnreadableStore() {
        val storage = mutableMapOf<String, String>()
        val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
        assertEquals(CheatResult.stale, manager.importCheats(other, listOf(custom("a"))))
        val many = (0..CheatExchange.MAX_ENTRIES).map { custom("$it", "82025840 %04X".format(it)) }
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
            byteArrayOf('['.code.toByte(), 0xC3.toByte(), 0x28, ']'.code.toByte()),
            "[][]".toByteArray(), "[] trailing".toByteArray()
        )) {
            storeFile.writeBytes(bytes)
            val manager = storeManager()
            assertTrue(manager.getCheats(rom).isEmpty())
            for (result in listOf(
                manager.addCheat(rom, custom("a")), manager.saveCheats(rom, emptyList()),
                manager.importCheats(rom, listOf(custom("a"))), manager.toggleCheat(rom, "a", true),
                manager.updateCheat(rom, custom("a")),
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
            // Temp names are random, so a planted link is neither written through nor removed.
            Files.createSymbolicLink(File(storeFile.parentFile, ".$key.json.tmp").toPath(), victim.toPath())
            assertTrue(storeManager().addCheat(rom, custom("a")).accepted)
            assertEquals("[]", victim.readText())

            storeFile.parentFile!!.deleteRecursively()
            Files.createSymbolicLink(storeFile.parentFile!!.toPath(), outside.toPath())
            assertFalse(storeManager().addCheat(rom, custom("a")).accepted)
            assertEquals(listOf("victim.json"), outside.list()!!.toList())
        } finally { outside.deleteRecursively() }
    }

    @Test fun hardLinkedFilesAreRefusedForReadAndWrite() {
        val victim = File(base, "victim.json").apply { writeText("[]") }
        storeFile.parentFile!!.mkdirs()
        Files.createLink(storeFile.toPath(), victim.toPath())
        val store = CheatStore(base)
        assertThrows(IOException::class.java) { store.read(key) }
        assertThrows(IOException::class.java) { store.write(key, "[1]") }
        assertFalse(storeManager().addCheat(rom, custom("a")).accepted)
        assertEquals("[]", victim.readText())
        assertEquals("[]", storeFile.readText())
        assertEquals(listOf(storeFile.name), storeFile.parentFile!!.list()!!.toList())
        // Without the second link the same file is ordinary again.
        Files.delete(victim.toPath())
        assertEquals("[]", store.read(key))
        store.write(key, "[1]")
        assertEquals("[1]", store.read(key))
    }

    /** Runs [interfere] between the synced temp file and its rename; the write must fail. */
    private fun assertInterferenceRefused(interfere: (directory: File, temp: File) -> Unit) {
        val directory = storeFile.parentFile!!
        val store = CheatStore(base)
        store.write(key, "[\"old\"]")
        store.beforeCommit = { interfere(directory, directory.listFiles()!!.single { it.name.endsWith(".tmp") }) }
        assertThrows(IOException::class.java) { store.write(key, "[\"new\"]") }
    }

    @Test fun directorySwappedDuringAWriteIsNeitherWrittenNorCleaned() {
        val moved = File(base, "moved")
        val outside = File(base, "outside").apply { mkdirs() }
        lateinit var tempName: String
        assertInterferenceRefused { directory, temp ->
            tempName = temp.name
            Files.move(directory.toPath(), moved.toPath())
            // Same names in the replacement: a path-based rename or cleanup would touch these.
            File(outside, temp.name).writeText("planted temp")
            File(outside, storeFile.name).writeText("planted target")
            Files.createSymbolicLink(directory.toPath(), outside.toPath())
        }
        assertEquals("planted temp", File(outside, tempName).readText())
        assertEquals("planted target", File(outside, storeFile.name).readText())
        assertEquals(listOf(storeFile.name), moved.list()!!.toList()) // Its own temp is gone.
        assertEquals("[\"old\"]", File(moved, storeFile.name).readText())
    }

    @Test fun replacedTempFileIsNeitherCommittedNorDeleted() {
        lateinit var planted: File
        assertInterferenceRefused { directory, temp ->
            Files.move(temp.toPath(), File(directory, "aside").toPath())
            planted = temp.apply { writeText("planted") }
        }
        assertEquals("planted", planted.readText())
        assertEquals("[\"old\"]", storeFile.readText())
    }

    /** Deletes [temp] and creates another file with its name. Unlike moving it aside, this frees its
     * inode, which ext4 then gives to the new file unless the writer still has the old one open. */
    private fun unlinkAndRecreate(temp: File, content: String) {
        Files.delete(temp.toPath())
        Files.write(temp.toPath(), content.toByteArray(), java.nio.file.StandardOpenOption.CREATE_NEW)
    }

    @Test fun recreatedTempFileIsNeverCommitted() = repeat(12) {
        lateinit var planted: File
        assertInterferenceRefused { _, temp ->
            planted = temp
            unlinkAndRecreate(temp, "[\"attacker\"]")
        }
        assertEquals("[\"old\"]", storeFile.readText())
        assertEquals("[\"attacker\"]", planted.readText())
        assertTrue(planted.delete())
    }

    @Test fun recreatedTempFileIsNeverDeletedOnAbort() = repeat(12) {
        lateinit var planted: File
        assertInterferenceRefused { _, temp ->
            planted = temp
            unlinkAndRecreate(temp, "sentinel")
            throw IOException("forced abort")
        }
        assertEquals("sentinel", planted.readText())
        assertEquals("[\"old\"]", storeFile.readText())
        assertTrue(planted.delete())
    }

    @Test fun abortedWriteRemovesItsOwnTempFile() {
        assertInterferenceRefused { _, _ -> throw IOException("forced abort") }
        assertEquals("[\"old\"]", storeFile.readText())
        assertEquals(listOf(storeFile.name), storeFile.parentFile!!.list()!!.toList())
    }

    @Test fun linksPlantedDuringAWriteAreRefusedAndTheTempIsRemoved() {
        val extra = File(base, "extra")
        assertInterferenceRefused { _, temp -> Files.createLink(extra.toPath(), temp.toPath()) }
        assertEquals("[\"old\"]", storeFile.readText())
        assertEquals(listOf(storeFile.name), storeFile.parentFile!!.list()!!.toList())

        val victim = File(base, "victim").apply { writeText("victim") }
        assertInterferenceRefused { _, _ ->
            storeFile.delete()
            Files.createLink(storeFile.toPath(), victim.toPath())
        }
        assertEquals("victim", victim.readText())
        assertEquals(listOf(storeFile.name), storeFile.parentFile!!.list()!!.toList())
    }

    @Test fun concurrentDirectorySwapsNeverRedirectReadsOrWrites() {
        val directory = storeFile.parentFile!!
        val parked = File(base, "parked")
        val outside = File(base, "outside").apply { mkdirs() }
        val planted = File(outside, storeFile.name).apply { writeText("[\"planted\"]") }
        val store = CheatStore(base)
        store.write(key, "[0]")
        val stop = java.util.concurrent.atomic.AtomicBoolean()
        val swaps = java.util.concurrent.atomic.AtomicInteger()
        val swapper = Thread {
            while (!stop.get()) {
                Files.move(directory.toPath(), parked.toPath())
                // In either gap a write may legitimately create a new, empty store directory.
                val linked = runCatching { Files.createSymbolicLink(directory.toPath(), outside.toPath()) }.isSuccess
                if (linked) Files.delete(directory.toPath())
                while (runCatching { Files.move(parked.toPath(), directory.toPath()) }.isFailure) {
                    directory.deleteRecursively()
                }
                if (linked) swaps.incrementAndGet()
                Thread.sleep(1)
            }
        }
        swapper.start()
        var reads = 0
        try {
            val deadline = System.nanoTime() + 2_000_000_000L
            var i = 0
            while (System.nanoTime() < deadline && i < 2_000) {
                runCatching { store.read(key) }.onSuccess { text ->
                    assertNotEquals("[\"planted\"]", text)
                    if (text != null) reads++
                }
                if (i++ % 4 == 0) runCatching { store.write(key, "[$i]") }
            }
        } finally {
            stop.set(true)
            swapper.join(5000)
        }
        assertFalse(swapper.isAlive)
        assertTrue("reads=$reads swaps=$swaps", reads > 0 && swaps.get() > 0)
        assertEquals("[\"planted\"]", planted.readText())
        assertEquals(listOf(storeFile.name), outside.list()!!.toList())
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
            "]", "[\"open",
            // org.json reads x" as an unquoted literal, so its quote does not start a string.
            "[x\"," + "[".repeat(50) + "]".repeat(50) + ",x\"]",
            "[x\"," + nested + ",x\"]"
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

    @Test fun onlyOneStrictJsonArrayIsAccepted() {
        val max = CheatJsonGuard.MAX_DEPTH
        for (valid in listOf(
            "[]", " \t\r\n[ ] \n", "[{}]", "[1]", "[-0, 0.5, 10e3, 1E-2, 2e+7]", "[true,false,null]",
            """[ { "a" : [ ] , "b" : { "c" : "\u00e9\n\/" } } , "x" ]""", "[".repeat(max) + "]".repeat(max)
        )) assertTrue(valid, CheatJsonGuard.isSafe(valid))
        for (invalid in listOf(
            "", " ", "{}", "1", "\"a\"", "null", "[][]", "[] []", "[]x", "[],", "[]\u0000", "\uFEFF[]", "[]//", "[]]",
            "[1,]", "[,1]", "[,]", "[1 2]", "[1;2]", "[", "[1", "[1,", "[}", "[{]", "[{]}", "[{},", "(1)",
            "{\"a\":1}", "[{\"a\"}]", "[{\"a\":}]", "[{\"a\":1,}]", "[{a:1}]", "[{'a':1}]", "[{\"a\"=1}]", "[{1:1}]",
            "[{\"a\" 1}]", "['a']", "[a]", "[a\"]", "[tru]", "[TRUE]", "[truex]", "[nullnull]",
            "[01]", "[-]", "[+1]", "[.5]", "[1.]", "[1e]", "[1e+]", "[0x10]", "[NaN]", "[Infinity]", "[--1]", "[\uFF11]",
            "[\"a\nb\"]", "[\"\\x\"]", "[\"\\u12G4\"]", "[\"\\u12\"]", "[\"\\", "[\"a", "[/**/1]", "[1#x\n]", "[1]//x",
            "[\u00A0]", "[1\u000C]", "[".repeat(max + 1) + "]".repeat(max + 1)
        )) assertFalse(invalid, CheatJsonGuard.isSafe(invalid))
    }

    @Test fun trailingContentIsKeptByteForByteAcrossEveryOperation() {
        val entry = """{"id":"a","name":"A","code":"82025840 0044","enabled":true,"isPreset":false}"""
        val preset = """{"id":"p","name":"P","code":"82025840 0044","enabled":true,"isPreset":true}"""
        for (raw in listOf(
            "[][]", "[] []", "[$entry][$entry]", "[$entry]garbage", "[$entry],", "[$entry]\n{}", "[$entry]\u0000",
            "[$preset][]" // Would trigger a quarantine write if the first array were trusted.
        )) {
            val storage = mutableMapOf(key to raw)
            val manager = CheatManager(memoryStorage = storage, coreCoordinator = core)
            assertTrue(manager.getCheats(rom).isEmpty())
            for (result in listOf(
                manager.saveCheats(rom, emptyList()), manager.saveCheats(rom, listOf(custom("b"))),
                manager.addCheat(rom, custom("b")), manager.importCheats(rom, listOf(custom("b", "82025840 0045"))),
                manager.updateCheat(rom, custom("a")), manager.toggleCheat(rom, "a", false),
                manager.deleteCheat(rom, "a"), manager.disableAllCheats(rom), manager.applyCheats(rom)
            )) assertFalse(raw, result.accepted)
            assertNull(manager.exportCheats(rom, CheatExchangeFormat.TEXT))
            assertEquals(raw, storage[key])
        }
        assertTrue(bridge.sets.isEmpty())
        // Whitespace after the array is not content.
        val padded = mutableMapOf(key to "[$entry] \r\n\t")
        assertEquals(1, CheatManager(memoryStorage = padded, coreCoordinator = core).getCheats(rom).size)
    }

    @Test fun namesFullOfJsonSyntaxStillRoundTripThroughStorage() {
        val manager = storeManager()
        val name = "[[[[[[[[[[{{\"\\'/#;=</script>"
        assertTrue(manager.addCheat(rom, custom("a").copy(name = name)).accepted)
        assertEquals(name, storeManager().getCheats(rom).single().name)
    }
}
