package com.dualdex.chronicle

import com.dualdex.chronicle.ChronicleExportTransfer.RequestResult
import com.dualdex.nuzlocke.EncounterOutcome
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChronicleExporterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var dir: Path

    @Before
    fun setUp() {
        dir = temp.newFolder("exports").toPath()
    }

    private val lead = ChronicleBattler("Pikachu", 10)
    private val zubat = ChronicleBattler("Zubat", 9)

    /** One event of every type. */
    private val fullBattle = BattleChronicleSession(
        battleNumber = 3, startedAtMs = 1_700_000_000_000L, endedAtMs = 1_700_000_060_000L, truncatedEventsCount = 2,
        events = listOf(
            BattleChronicleEvent.BattleStarted(null, ChronicleBattleKind.WILD, "Route 101", listOf(lead), listOf(zubat), "Rain", null),
            BattleChronicleEvent.DamageDelta(1, ChronicleSide.PLAYER, "Pikachu", 30, 21, 40, -22, false),
            BattleChronicleEvent.SwitchEvent(1, ChronicleSide.PLAYER, lead, ChronicleBattler("Mudkip", 11)),
            BattleChronicleEvent.StatusChanged(2, ChronicleSide.FOE, "Zubat", "None", "Burn"),
            BattleChronicleEvent.FieldConditionChanged(2, ChronicleFieldCondition.TRICK_ROOM, null, "Active"),
            BattleChronicleEvent.StatStageChanged(2, ChronicleSide.FOE, "Zubat", ChronicleStat.EVASION, -1, 6),
            BattleChronicleEvent.DamageDelta(2, ChronicleSide.FOE, "Zubat", 40, 0, 100, -40, true),
            BattleChronicleEvent.FaintEvent(2, ChronicleSide.FOE, "Zubat", 9),
            BattleChronicleEvent.BattleEnded(ChronicleBattleOutcome.VICTORY, 2)
        )
    )

    private val report = RunChronicleReport(
        metadata = RunMetadata("Emerald \"Q\" é🐉", "0123abcd", ChronicleRunStatus.IN_PROGRESS, true, 30, 2),
        encounters = listOf(ChronicleEncounter("Route 101", "Zubat", 4, EncounterOutcome.CAUGHT, 1_700_000_000_000L)),
        squad = listOf(ChronicleSquadMember("Sparky\\", "Pikachu", 10, 21, 40, "Healthy")),
        fallen = listOf(ChronicleFallen(1, "Batty", "Zubat", 7, "Route 102", 0L)),
        battles = listOf(
            fullBattle,
            BattleChronicleSession(4, 1L, null, listOf(fullBattle.start))
        ),
        truncatedBattlesCount = 5
    )
    private val json = ChronicleExporter.toJson(report)

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8).size

    private fun bigReport(battles: Int, name: String = "Z".repeat(60)) = report.copy(
        battles = (1..battles).map { number ->
            BattleChronicleSession(
                number, 1L, null,
                listOf(fullBattle.start) + List(MAX_EVENTS_PER_BATTLE - 1) {
                    BattleChronicleEvent.StatusChanged(it, ChronicleSide.FOE, name, "None", "Burn")
                }
            )
        },
        truncatedBattlesCount = 0
    )

    // ---- Markdown and JSON output ---------------------------------------------------------------

    @Test
    fun markdownListsEveryPartOfTheRun() {
        val markdown = ChronicleExporter.toMarkdown(report)
        for (line in listOf(
            "# Emerald \"Q\" é🐉 — Nuzlocke Chronicle",
            "- **Level cap:** Lv. 30",
            "- **Survival:** 50% (1 alive in party, 1 fallen)",
            "| Sparky\\\\ | Pikachu | 10 | 21/40 | Healthy |",
            "| 1 | Batty | Zubat | 7 | Route 102 | Unknown |",
            "Caught: 1 · Missed: 0 · Dupes: 0 · Pending: 0 · Met: 0",
            "| 1 | Route 101 | Zubat | 4 | Caught | 2023-11-14 22:13 UTC |",
            "- **Older battles dropped:** 5",
            "### Battle 3: Wild, Route 101",
            "- **Turns:** 2",
            "- **Knockouts:** Foe Zubat (Lv. 9)",
            "- **Older events dropped:** 2",
            "- Battle began: Pikachu (Lv. 10) vs. Zubat (Lv. 9) (weather Rain)",
            "- Turn 1: Player Pikachu HP 30/40 → 21/40 (-22%)",
            "- Turn 1: Player switched Pikachu (Lv. 10) → Mudkip (Lv. 11)",
            "- Turn 2: Foe Zubat status None → Burn",
            "- Turn 2: Trick Room Unknown → Active",
            "- Turn 2: Foe Zubat Evasion -1 → +6",
            "- Turn 2: Foe Zubat HP 40% → 0% (-40%), KO",
            "- Turn 2: Foe Zubat (Lv. 9) fainted",
            "- Turn 2: Battle ended: Victory",
            "- **Outcome:** In progress"
        )) {
            assertTrue("missing: $line", line in markdown.lines())
        }
        assertEquals(markdown, ChronicleExporter.toMarkdown(report))
        assertEquals("dualdex-run-Emerald_Q-0123abcd.md", ChronicleExporter.suggestedFileName(report, ChronicleExportFormat.MARKDOWN))
    }

    @Test
    fun jsonRoundTripsWithAStableKeyOrder() {
        assertEquals(report, parseChronicleJson(json))
        assertEquals(json, ChronicleExporter.toJson(parseChronicleJson(json)))
        assertTrue(json.startsWith("{\"schemaVersion\":1,\"run\":{\"title\":\"Emerald \\\"Q\\\" é🐉\",\"romFingerprint\":\"0123abcd\","))
        // An independent parser agrees on the basics.
        assertEquals(2, org.json.JSONObject(json).getJSONArray("battles").length())
        // Insignificant whitespace is legal JSON.
        assertEquals(report, parseChronicleJson(" \n$json\t\r\n"))
    }

    @Test
    fun oversizedExportsAreCutDeterministicallyBelowTheCap() {
        val big = bigReport(battles = 50)
        val markdown = ChronicleExporter.toMarkdown(big)
        assertTrue(bytes(markdown) in (MAX_EXPORT_BYTES - 1_024)..MAX_EXPORT_BYTES)
        assertTrue(markdown.endsWith("\n\n${ChronicleExporter.TRUNCATION_NOTICE}\n"))
        assertTrue(markdown.removeSuffix("\n${ChronicleExporter.TRUNCATION_NOTICE}\n").endsWith("None → Burn\n"))
        assertEquals(markdown, ChronicleExporter.toMarkdown(big))

        val fitted = ChronicleExporter.toJson(big)
        assertTrue(bytes(fitted) <= MAX_EXPORT_BYTES)
        val parsed = parseChronicleJson(fitted)
        assertTrue(parsed.battles.size in 1..49)
        assertEquals(50, parsed.battles.size + parsed.truncatedBattlesCount)
        assertEquals("the newest battles are kept", 50, parsed.battles.last().battleNumber)
        assertFalse(ChronicleExporter.TRUNCATION_NOTICE in ChronicleExporter.toMarkdown(report))
    }

    @Test
    fun jsonThatFitsTheCapExactlyKeepsEveryBattle() {
        val battles = 20
        val perBattle = MAX_EVENTS_PER_BATTLE - 1
        /** Lengthens one-letter species names by [extra] ASCII bytes in total. */
        fun padded(extra: Int): RunChronicleReport {
            var left = extra
            val sessions = (1..battles).map { number ->
                BattleChronicleSession(number, 1L, null, listOf(fullBattle.start) + List(perBattle) {
                    val more = minOf(left, ChronicleTextSanitizer.MAX_FIELD_CODE_POINTS - 1)
                    left -= more
                    BattleChronicleEvent.StatusChanged(it, ChronicleSide.FOE, "Z".repeat(1 + more), "None", "Burn")
                })
            }
            assertEquals("fixture cannot hold the padding", 0, left)
            return report.copy(battles = sessions, truncatedBattlesCount = 0)
        }
        val room = MAX_EXPORT_BYTES - bytes(ChronicleExporter.toJson(padded(0)))

        val exact = ChronicleExporter.toJson(padded(room))
        assertEquals(MAX_EXPORT_BYTES, bytes(exact))
        assertEquals(padded(room), parseChronicleJson(exact))

        val over = ChronicleExporter.toJson(padded(room + 1))
        assertTrue(bytes(over) <= MAX_EXPORT_BYTES)
        val parsed = parseChronicleJson(over)
        assertEquals((2..battles).toList(), parsed.battles.map { it.battleNumber })
        assertEquals(1, parsed.truncatedBattlesCount)
    }

    @Test
    fun jsonRefusesARunThatCannotFitAtAll() {
        val huge = report.copy(encounters = List(6_000) { report.encounters[0].copy(areaName = "A".repeat(60)) })
        assertThrows(ChronicleSizeException::class.java) { ChronicleExporter.toJson(huge) }
        assertTrue(bytes(ChronicleExporter.toMarkdown(huge)) <= MAX_EXPORT_BYTES)
    }

    // ---- Strict parser --------------------------------------------------------------------------

    private fun rejects(label: String, text: String) {
        try {
            parseChronicleJson(text)
        } catch (_: ChronicleFormatException) {
            return
        }
        throw AssertionError("accepted: $label")
    }

    private fun edited(old: String, new: String): String {
        assertTrue("fixture lacks $old", old in json)
        return json.replaceFirst(old, new)
    }

    @Test
    fun parserRejectsInvalidGrammar() {
        val cases = mapOf(
            "empty" to "",
            "trailing garbage" to "$json x",
            "second document" to "$json{}",
            "NUL after the document" to "$json\u0000",
            "NUL in a string" to edited("Route 101", "Route\u0000101"),
            "escaped NUL" to edited("Route 101", "Route\\u0000101"),
            "BOM" to "\uFEFF$json",
            "comment" to "/**/$json",
            "trailing comma" to json.dropLast(1) + ",}",
            "unterminated" to json.dropLast(1),
            "duplicate key" to edited("{\"schemaVersion\":1", "{\"schemaVersion\":1,\"schemaVersion\":1"),
            "leading zero" to edited("\"schemaVersion\":1", "\"schemaVersion\":01"),
            "bare plus" to edited("\"schemaVersion\":1", "\"schemaVersion\":+1"),
            "NaN" to edited("\"schemaVersion\":1", "\"schemaVersion\":NaN"),
            "huge integer" to edited("\"schemaVersion\":1", "\"schemaVersion\":99999999999999999999"),
            "single quotes" to edited("\"schemaVersion\"", "'schemaVersion'"),
            "bad escape" to edited("Route 101", "Route\\x101"),
            "short unicode escape" to edited("Route 101\"", "Route\\u12\""),
            "lone surrogate escape" to edited("Route 101", "\\ud800"),
            "raw lone surrogate" to edited("Route 101", "\uD800")
        )
        cases.forEach(::rejects)
    }

    @Test
    fun parserBoundsNestingAndSize() {
        val sixteen = "[".repeat(16) + "]".repeat(16)
        ChronicleJsonReader(sixteen).readDocument()
        assertThrows(ChronicleFormatException::class.java) { ChronicleJsonReader("[$sixteen]").readDocument() }
        rejects("deep nesting", "[".repeat(100_000))

        // Fewer than 512 Ki characters, but more than 512 KiB of UTF-8.
        val wide = "\"" + "é".repeat(MAX_EXPORT_BYTES / 2) + "\""
        assertTrue(wide.length < MAX_EXPORT_BYTES)
        rejects("oversized UTF-8", wide)
        assertEquals(report, parseChronicleJson(json + " ".repeat(MAX_EXPORT_BYTES - bytes(json))))
        rejects("one byte over", json + " ".repeat(MAX_EXPORT_BYTES - bytes(json) + 1))
    }

    @Test
    fun parserRejectsAnythingOutsideSchemaV1() {
        val cases = mapOf(
            "array root" to "[]",
            "future version" to edited("\"schemaVersion\":1", "\"schemaVersion\":2"),
            "string version" to edited("\"schemaVersion\":1", "\"schemaVersion\":\"1\""),
            "fractional version" to edited("\"schemaVersion\":1", "\"schemaVersion\":1.0"),
            "missing version" to edited("\"schemaVersion\":1,", ""),
            "missing field" to edited("\"dupesClause\":true,", ""),
            "unknown field" to edited("\"dupesClause\":true,", "\"dupesClause\":true,\"pid\":7,"),
            "wrong type" to edited("\"dupesClause\":true", "\"dupesClause\":1"),
            "unknown status" to edited("\"IN_PROGRESS\"", "\"WINNING\""),
            "enum case" to edited("\"WILD\"", "\"wild\""),
            "unknown event" to edited("\"FaintEvent\"", "\"MoveUsed\""),
            "negative dropped battles" to edited("\"truncatedBattles\":5", "\"truncatedBattles\":-5"),
            "negative dropped events" to edited("\"truncatedEvents\":2", "\"truncatedEvents\":-2"),
            "negative level" to edited("\"level\":4", "\"level\":-4"),
            "summary mismatch" to edited("\"CAUGHT\":1", "\"CAUGHT\":2"),
            "losses mismatch" to edited("\"totalLosses\":1", "\"totalLosses\":0"),
            "stage out of range" to edited("\"newStage\":6", "\"newStage\":7"),
            "exact foe HP" to edited(
                "\"hpBefore\":40,\"hpAfter\":0,\"maxHp\":100,\"percentDelta\":-40",
                "\"hpBefore\":40,\"hpAfter\":0,\"maxHp\":80,\"percentDelta\":-50"
            ),
            "path as fingerprint" to edited("0123abcd", "/sdcard/"),
            "unsanitized text" to edited("Route 101", "Route\\n101"),
            "bidi override" to edited("Route 101", "\u202E101"),
            "int overflow" to edited("\"battleNumber\":3", "\"battleNumber\":4294967299"),
            "battles out of order" to edited("\"battleNumber\":3", "\"battleNumber\":9")
        )
        cases.forEach(::rejects)
    }

    // ---- Stream writer and pending transfer -----------------------------------------------------

    @Test
    fun streamWriterChecksTheSizeBeforeWriting() {
        val out = ByteArrayOutputStream()
        assertEquals(3, ChronicleFileWriter.writeToStream(out, "aé"))
        assertArrayEquals("aé".toByteArray(), out.toByteArray())

        val untouched = ByteArrayOutputStream()
        assertThrows(ChronicleSizeException::class.java) {
            ChronicleFileWriter.writeToStream(untouched, "é".repeat(MAX_EXPORT_BYTES / 2 + 1))
        }
        assertThrows(ChronicleSizeException::class.java) { ChronicleFileWriter.writeToStream(untouched, "\uD800") }
        assertEquals(0, untouched.size())
    }

    @Test
    fun pendingExportSurvivesActivityRecreationAndIsUsedOnce() {
        val transfer = ChronicleExportTransfer()
        assertEquals(
            "no activity attached", RequestResult.UNAVAILABLE, transfer.request(ChronicleExportFormat.JSON, "run.json", "x")
        )
        assertNull(transfer.take(ChronicleExportFormat.JSON))

        var launched: String? = null
        transfer.launchPicker = { format, name -> launched = "$format $name" }
        assertEquals(RequestResult.LAUNCHED, transfer.request(ChronicleExportFormat.JSON, "run.json", "payload"))
        assertEquals("JSON run.json", launched)

        transfer.launchPicker = null // the old activity is destroyed while the picker is open
        assertNull(transfer.take(ChronicleExportFormat.MARKDOWN))
        val pending = transfer.take(ChronicleExportFormat.JSON)!!
        assertNull(transfer.take(ChronicleExportFormat.JSON))

        val out = ByteArrayOutputStream()
        assertTrue(transfer.write(pending) { out })
        assertEquals("payload", out.toString("UTF-8"))

        transfer.launchPicker = { _, _ -> throw IllegalStateException("no picker") }
        assertEquals(RequestResult.UNAVAILABLE, transfer.request(ChronicleExportFormat.JSON, "run.json", "x"))
        assertNull(transfer.take(ChronicleExportFormat.JSON))
    }

    @Test
    fun overlappingExportIsRefusedAndTheFirstOneSurvives() {
        val transfer = ChronicleExportTransfer()
        val launched = mutableListOf<String>()
        transfer.launchPicker = { _, name -> launched += name }
        assertEquals(RequestResult.LAUNCHED, transfer.request(ChronicleExportFormat.JSON, "first.json", "first"))
        // Neither the same format nor another one may replace the content the open picker is for.
        assertEquals(RequestResult.BUSY, transfer.request(ChronicleExportFormat.JSON, "second.json", "second"))
        assertEquals(RequestResult.BUSY, transfer.request(ChronicleExportFormat.MARKDOWN, "second.md", "second"))
        assertEquals(listOf("first.json"), launched)
        val first = transfer.take(ChronicleExportFormat.JSON)!!
        assertEquals("first", first.content)

        // The picker has answered, but the export is not finished yet.
        assertEquals(RequestResult.BUSY, transfer.request(ChronicleExportFormat.MARKDOWN, "second.md", "second"))
        transfer.cancel(first)
        assertEquals(RequestResult.LAUNCHED, transfer.request(ChronicleExportFormat.MARKDOWN, "third.md", "third"))
        transfer.cancel(first) // late duplicate: must not free the third export
        assertEquals(RequestResult.BUSY, transfer.request(ChronicleExportFormat.JSON, "fourth.json", "fourth"))
        assertEquals("third", transfer.take(ChronicleExportFormat.MARKDOWN)?.content)
    }

    @Test
    fun nextExportIsRefusedUntilTheRunningWriteIsFinished() {
        val transfer = ChronicleExportTransfer()
        transfer.launchPicker = { _, _ -> }
        fun request() = transfer.request(ChronicleExportFormat.JSON, "run.json", "payload")
        assertEquals(RequestResult.LAUNCHED, request())
        val first = transfer.take(ChronicleExportFormat.JSON)!!

        val reached = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val out = object : ByteArrayOutputStream() {
            // The provider hangs at the very end, after all bytes were handed over.
            override fun close() {
                reached.countDown()
                assertTrue(unblock.await(10, TimeUnit.SECONDS))
            }
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val written = executor.submit(Callable { transfer.write(first) { out } })
            assertTrue(reached.await(10, TimeUnit.SECONDS))
            assertEquals(RequestResult.BUSY, request())
            assertNull("the running export is not handed out again", transfer.take(ChronicleExportFormat.JSON))
            unblock.countDown()
            assertTrue(written.get(10, TimeUnit.SECONDS))
        } finally {
            unblock.countDown()
            executor.shutdownNow()
        }
        assertEquals("payload", out.toString("UTF-8"))
        assertEquals(RequestResult.LAUNCHED, request())
    }

    @Test
    fun failedWritesFreeTheTransfer() {
        val transfer = ChronicleExportTransfer()
        transfer.launchPicker = { _, _ -> }
        val full = object : OutputStream() {
            override fun write(b: Int) = throw IOException("full")
        }
        val failures = listOf<() -> OutputStream?>(
            { null }, { full }, { throw IOException("gone") }, { throw SecurityException("revoked") }
        )
        for (open in failures) {
            assertEquals(RequestResult.LAUNCHED, transfer.request(ChronicleExportFormat.JSON, "run.json", "x"))
            assertFalse(transfer.write(transfer.take(ChronicleExportFormat.JSON)!!, open))
        }
        assertEquals(RequestResult.LAUNCHED, transfer.request(ChronicleExportFormat.JSON, "run.json", "x"))
    }

    @Test
    fun aSecondRequestThatCouldNotLaunchKeepsTheFirstExport() {
        val transfer = ChronicleExportTransfer()
        transfer.launchPicker = { _, _ -> }
        assertEquals(RequestResult.LAUNCHED, transfer.request(ChronicleExportFormat.JSON, "first.json", "first"))
        transfer.launchPicker = { _, _ -> throw IllegalStateException("no picker") }
        assertEquals(RequestResult.BUSY, transfer.request(ChronicleExportFormat.JSON, "second.json", "second"))
        transfer.launchPicker = null
        assertEquals(RequestResult.BUSY, transfer.request(ChronicleExportFormat.JSON, "second.json", "second"))
        assertEquals("first", transfer.take(ChronicleExportFormat.JSON)?.content)
    }

    // ---- Atomic file writer ---------------------------------------------------------------------

    private fun names(): List<String> = dir.toFile().list().orEmpty().sorted()

    private fun refuses(name: String = "run.json", hooks: ChronicleFileWriter.Hooks = ChronicleFileWriter.Hooks()) {
        assertThrows(IOException::class.java) { ChronicleFileWriter.writeAtomically(dir, name, "new", hooks) }
    }

    @Test
    fun atomicWriteCreatesAndReplacesWithoutLeftovers() {
        ChronicleFileWriter.writeAtomically(dir, "run.json", "one")
        ChronicleFileWriter.writeAtomically(dir, "run.json", "two é")
        assertEquals("two é", dir.resolve("run.json").toFile().readText())
        assertEquals(listOf("run.json"), names())
    }

    @Test
    fun directorySyncUsesTheOpenHandleInsteadOfTheOriginalPath() {
        val moved = temp.root.toPath().resolve("moved")
        ChronicleFileWriter.writeAtomically(
            dir, "run.json", "new", ChronicleFileWriter.Hooks(afterCommit = { Files.move(dir, moved) })
        )
        assertEquals("new", moved.resolve("run.json").toFile().readText())
        assertFalse(Files.exists(dir, LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun atomicWriteRefusesSymlinksHardLinksAndUnsafeNames() {
        val victim = File(temp.root, "victim").apply { writeText("precious") }.toPath()

        val symlink = Files.createSymbolicLink(dir.resolve("sym.json"), victim)
        refuses("sym.json")
        assertTrue(Files.isSymbolicLink(symlink))

        Files.createLink(dir.resolve("hard.json"), victim)
        refuses("hard.json")

        Files.createDirectory(dir.resolve("dir.json"))
        refuses("dir.json")

        for (name in listOf("", ".", "..", "../x.json", "a/b.json", ".hidden", "a\u0000b")) refuses(name)
        assertEquals("precious", victim.toFile().readText())
        assertEquals(listOf("dir.json", "hard.json", "sym.json"), names())

        val linkedDir = Files.createSymbolicLink(temp.root.toPath().resolve("linked"), dir)
        assertThrows(IOException::class.java) { ChronicleFileWriter.writeAtomically(linkedDir, "run.json", "x") }
        assertFalse(Files.exists(dir.resolve("run.json"), LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun atomicWriteRefusesOversizedContentBeforeTouchingTheDirectory() {
        assertThrows(ChronicleSizeException::class.java) {
            ChronicleFileWriter.writeAtomically(dir, "run.json", "x".repeat(MAX_EXPORT_BYTES + 1))
        }
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun recreatedTempFileIsNotCommitted() {
        dir.resolve("run.json").toFile().writeText("old")
        var foreign: Path? = null
        refuses(hooks = ChronicleFileWriter.Hooks(afterWrite = { temp ->
            Files.delete(temp)
            temp.toFile().writeText("bad") // same length as the real content
            foreign = temp
        }))
        assertEquals("old", dir.resolve("run.json").toFile().readText())
        assertEquals("a foreign file is left alone", "bad", foreign!!.toFile().readText())
    }

    @Test
    fun recreatedTempFileIsNotDeletedOnAbort() {
        val failure = IOException("disk trouble")
        var foreign: Path? = null
        val thrown = assertThrows(IOException::class.java) {
            ChronicleFileWriter.writeAtomically(dir, "run.json", "new", ChronicleFileWriter.Hooks(afterWrite = { temp ->
                Files.delete(temp)
                temp.toFile().writeText("bad")
                foreign = temp
                throw failure
            }))
        }
        assertSame(failure, thrown)
        assertEquals("bad", foreign!!.toFile().readText())
        assertEquals(listOf(foreign!!.fileName.toString()), names())
    }

    @Test
    fun ownTempFileIsRemovedOnAbortAndLinkingItBlocksTheCommit() {
        refuses(hooks = ChronicleFileWriter.Hooks(afterWrite = { throw IOException("disk trouble") }))
        assertEquals(emptyList<String>(), names())

        refuses(hooks = ChronicleFileWriter.Hooks(afterWrite = { Files.createLink(dir.resolve("extra"), it) }))
        assertEquals(listOf("extra"), names())
    }

    @Test
    fun targetSwappedForASymlinkDuringTheWriteIsRefused() {
        val victim = File(temp.root, "victim").apply { writeText("precious") }.toPath()
        refuses(hooks = ChronicleFileWriter.Hooks(afterWrite = { Files.createSymbolicLink(dir.resolve("run.json"), victim) }))
        assertEquals("precious", victim.toFile().readText())
        assertEquals(listOf("run.json"), names())
    }
}
