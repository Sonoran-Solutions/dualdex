package com.dualdex.chronicle

import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.ActiveEnemyState
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.ui.ChronicleExportDialog
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.nuzlocke.AreaEncounter
import com.dualdex.nuzlocke.EncounterOutcome
import com.dualdex.nuzlocke.FallenMon
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.nuzlocke.monIdentityKey
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NuzlockeChronicleBuilderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val sha = "0123456789abcdef".repeat(4)
    private val names = mapOf(25 to "Pikachu", 41 to "Zubat", 258 to "Mudkip")
    private fun name(id: Int) = names[id].orEmpty()

    private fun encounter(key: String, area: String, outcome: EncounterOutcome, at: Long) =
        key to AreaEncounter(key, area, 41, "Zubat", 5, outcome, at)

    private fun fallen(key: String, nickname: String, at: Long, area: String = "Route 101") =
        key to FallenMon(key, 41, "Zubat", nickname, 7, area, at)

    @Test
    fun emptyRunHasNoDataAndIsInProgress() {
        val report = NuzlockeChronicleBuilder.build(NuzlockeRunState("not a hash"))
        assertEquals(RunMetadata("Pokémon Nuzlocke", null, ChronicleRunStatus.IN_PROGRESS, true, null, null), report.metadata)
        assertNull(report.survivalPercent)
        val markdown = ChronicleExporter.toMarkdown(report)
        for (section in listOf("## Run Summary", "## Active Squad", "## Graveyard", "## Encounter Ledger", "## Battle Chronicle")) {
            assertTrue("missing $section", "\n$section\n" in markdown)
        }
        assertEquals(report, parseChronicleJson(ChronicleExporter.toJson(report)))
    }

    @Test
    fun midRunCombinesLedgerSquadAndGraveyard() {
        val fallenMember = partyMon(41, pid = 77L, nickname = "Batty")
        val run = NuzlockeRunState(
            romSha256 = sha.uppercase(), enabled = true, dupesClause = false, levelCap = 25,
            encounters = mapOf(
                encounter("0:3", "Route 103", EncounterOutcome.DUPES_SKIPPED, 300L),
                encounter("0:1", "Route 101", EncounterOutcome.CAUGHT, 100L),
                encounter("0:4", "Route 104", EncounterOutcome.PENDING, 400L),
                encounter("0:2", "Route 102", EncounterOutcome.MISSED, 200L),
                encounter("0:5", "Route 105", EncounterOutcome.MET, 500L)
            ),
            fallen = mapOf(monIdentityKey(fallenMember) to fallen("x", "Batty", 250L).second)
        )
        val report = NuzlockeChronicleBuilder.build(
            run = run,
            party = listOf(
                partyMon(25, nickname = "Sparky", hp = 12, status = 1L shl 6),
                partyMon(258, nickname = ""),
                fallenMember, // healed after the battle, but dead for the run
                partyMon(258, pid = 5L, nickname = "Fainted", hp = 0),
                partyMon(25, pid = 6L, nickname = "Egg", isEgg = true),
                partyMon(25, pid = 7L, nickname = "Empty", isEmpty = true),
                partyMon(25, pid = 8L, nickname = "Invalid", isValid = false),
                partyMon(0, pid = 9L, nickname = "NoSpecies")
            ),
            profileTitle = "/storage/emulated/0/Roms/Emerald.gba",
            badgeCount = 3,
            speciesName = ::name
        )
        assertEquals(
            RunMetadata("Emerald.gba", "01234567", ChronicleRunStatus.IN_PROGRESS, false, 25, 3), report.metadata
        )
        assertEquals(
            listOf(
                ChronicleSquadMember("Sparky", "Pikachu", 5, 12, 20, "Paralysis"),
                ChronicleSquadMember("Mudkip", "Mudkip", 5, 20, 20, "Healthy")
            ),
            report.squad
        )
        assertEquals((101..105).map { "Route $it" }, report.encounters.map { it.areaName })
        for (outcome in EncounterOutcome.values()) assertEquals(1, report.encounterCount(outcome))
        assertEquals(1, report.totalLosses)
        assertEquals(66, report.survivalPercent)
        assertFalse("/storage" in ChronicleExporter.toMarkdown(report))
    }

    @Test
    fun championRunIsAHallOfFame() {
        val report = NuzlockeChronicleBuilder.build(
            NuzlockeRunState(sha), listOf(partyMon(25, nickname = "Sparky")), badgeCount = 8, isChampion = true,
            speciesName = ::name
        )
        assertEquals(ChronicleRunStatus.CHAMPION, report.metadata.status)
        val markdown = ChronicleExporter.toMarkdown(report)
        assertTrue("## Hall of Fame\n" in markdown)
        assertTrue("- **Status:** Champion\n" in markdown)
        assertTrue("| Sparky | Pikachu | 5 | 20/20 | Healthy |" in markdown)
        assertTrue("Hall of Fame: 1" in ChronicleExportDialog.previewText(report))
    }

    @Test
    fun aPartyWithoutSurvivorsIsAWipe() {
        val healed = partyMon(41, pid = 1L)
        val run = NuzlockeRunState(sha, fallen = mapOf(monIdentityKey(healed) to fallen("k", "Batty", 1L).second))
        val report = NuzlockeChronicleBuilder.build(run, listOf(healed, partyMon(25, hp = 0)), speciesName = ::name)
        assertEquals(ChronicleRunStatus.WIPED, report.metadata.status)
        assertEquals(0, report.survivalPercent)
        // An unreadable party proves nothing.
        assertEquals(ChronicleRunStatus.IN_PROGRESS, NuzlockeChronicleBuilder.build(run, null).metadata.status)
    }

    @Test
    fun outputDoesNotDependOnMapOrder() {
        val encounters = (1..20).map { encounter("0:$it", "Area $it", EncounterOutcome.CAUGHT, (it / 5).toLong()) }
        val fallen = (1..20).map { fallen("k$it", "Mon $it", (it / 5).toLong()) }
        fun report(shuffle: Boolean) = NuzlockeChronicleBuilder.build(
            NuzlockeRunState(
                sha,
                encounters = (if (shuffle) encounters.reversed() else encounters).toMap(),
                fallen = (if (shuffle) fallen.reversed() else fallen).toMap()
            )
        )
        for (format in ChronicleExportFormat.values()) {
            assertEquals(ChronicleExporter.export(report(false), format), ChronicleExporter.export(report(true), format))
        }
        assertEquals((1..20).toList(), report(true).fallen.map { it.order })
    }

    @Test
    fun hostileNamesCannotInjectMarkdownControlsOrBidi() {
        val hostile = "\u202E\u0000|x|\n# Pwned\r\n<img src=x>\u2066`*_[a](b)\\\u007F\u200F\u061C"
        val report = NuzlockeChronicleBuilder.build(
            run = NuzlockeRunState(
                sha,
                encounters = mapOf(encounter("0:1", hostile, EncounterOutcome.CAUGHT, 1L)),
                fallen = mapOf(fallen("k", hostile, 1L, hostile))
            ),
            party = listOf(partyMon(25, nickname = hostile)),
            profileTitle = hostile,
            speciesName = ::name
        )
        assertEquals("|x| # Pwned <img src=x>`*_[a](b)\\", report.fallen.single().nickname)
        val escaped = "\\|x\\| \\# Pwned \\<img src=x\\>\\`\\*\\_\\[a\\](b)\\\\"
        val markdown = ChronicleExporter.toMarkdown(report)
        assertTrue("| 1 | $escaped | Zubat | 7 | $escaped |" in markdown)
        assertEquals(1, markdown.lines().count { it.startsWith("# ") })
        assertFalse("<img" in markdown.replace("\\<img", ""))
        for (output in listOf(markdown.replace("\n", ""), ChronicleExporter.toJson(report))) {
            assertTrue(output.none { it < ' ' || it == '\u007F' || it in "\u202E\u2066\u200F\u061C" })
        }
        // Every table row keeps exactly the columns of its header.
        val unescapedPipe = Regex("""(?<!\\)(?:\\\\)*\|""")
        val graveyard = markdown.substringAfter("## Graveyard").substringBefore("## Encounter").lines().filter { it.startsWith("|") }
        assertEquals(setOf(7), graveyard.map { unescapedPipe.findAll(it).count() }.toSet())
    }

    @Test
    fun namesCannotBecomeLinksInMarkdownViewers() {
        val hostile = listOf(
            "https://evil.example", "HTTP://evil.example", "ftp://evil.example", "www.evil.example",
            "WWW.evil.example", "user@evil.example", "mailto:user@evil.example",
            // Invisible characters are removed first, so they cannot hide the pattern.
            "https:\u200B//evil.example", "www\u2060.evil.example"
        )
        val report = NuzlockeChronicleBuilder.build(
            run = NuzlockeRunState(
                sha,
                encounters = hostile.mapIndexed { i, text -> encounter("0:$i", text, EncounterOutcome.CAUGHT, 1L) }.toMap(),
                fallen = hostile.mapIndexed { i, text -> fallen("k$i", text, 1L, text) }.toMap()
            ),
            party = hostile.take(6).mapIndexed { i, text -> partyMon(25, pid = i + 1L, nickname = text) },
            profileTitle = "www.evil.example",
            speciesName = ::name
        )
        val markdown = ChronicleExporter.toMarkdown(report)
        // Everything a GFM autolink can start from. Escaped or encoded forms would still be linked.
        val autolink = Regex("""\\?:\\?/\\?/|www\\?\.|@|&#|&[a-z]+;""", RegexOption.IGNORE_CASE)
        assertNull(autolink.find(markdown)?.value)
        for (visible in listOf("https：//evil.example", "www．evil.example", "WWW．evil.example", "user＠evil.example")) {
            assertTrue("missing $visible", visible in markdown)
        }
        // Ordinary names keep their punctuation, and JSON keeps the text as it is.
        for (plain in listOf("Type: Null", "Mr. Mime", "Route 1.5", "Farfetch'd")) {
            assertEquals(plain, ChronicleTextSanitizer.escapeMarkdown(plain))
        }
        assertTrue("\"https://evil.example\"" in ChronicleExporter.toJson(report))
    }

    @Test
    fun everyInvisibleCharacterIsRemoved() {
        val invisible = listOf(
            0x00AD, 0x034F, 0x061C, 0x115F, 0x180E, 0x200B, 0x200C, 0x200D, 0x200E, 0x202E, 0x2060, 0x2063,
            0x2066, 0x206F, 0x2800, 0x3164, 0xFE0F, 0xFEFF, 0xFFA0, 0xFFF9, 0x1D173, 0xE0001, 0xE0041
        )
        for (codePoint in invisible) {
            val char = String(Character.toChars(codePoint))
            assertEquals("U+%04X".format(codePoint), "ab", ChronicleTextSanitizer.singleLine("a${char}b"))
            assertEquals("U+%04X".format(codePoint), "x", ChronicleTextSanitizer.singleLine(char, "x"))
        }
        // The whole Format category, not only the listed ones.
        for (codePoint in 0..Character.MAX_CODE_POINT) {
            if (Character.getType(codePoint).toByte() != Character.FORMAT) continue
            assertEquals("ab", ChronicleTextSanitizer.singleLine("a" + String(Character.toChars(codePoint)) + "b"))
        }
        assertEquals("Flabébé ♀ ピカ 🐉", ChronicleTextSanitizer.singleLine("Flabébé ♀ ピカ 🐉"))
    }

    @Test
    fun sanitizerIsIdempotentAndBounded() {
        for (raw in listOf("  a \t\n b  ", "é".repeat(200), "🐉".repeat(100), "a\uD800b", "\uFEFF\u200B", "x".repeat(63) + " yz")) {
            val once = ChronicleTextSanitizer.singleLine(raw, "fallback")
            assertEquals(once, ChronicleTextSanitizer.singleLine(once))
            assertTrue(once.codePointCount(0, once.length) in 1..ChronicleTextSanitizer.MAX_FIELD_CODE_POINTS)
        }
        assertEquals("ab", ChronicleTextSanitizer.singleLine("a\uD800b"))
        assertEquals("fallback", ChronicleTextSanitizer.singleLine("\u202E\n\u0000", "fallback"))
        assertEquals("Emerald.gba", ChronicleTextSanitizer.profileTitle("content://docs/primary%3ARoms%2FEmerald.gba", "x"))
        assertEquals("Emerald.gba", ChronicleTextSanitizer.profileTitle("C:\\Roms\\Emerald.gba", "x"))
        assertEquals("FireRed / LeafGreen", ChronicleTextSanitizer.profileTitle("FireRed / LeafGreen", "x"))
    }

    @Test
    fun viewModelRecordsLiveBattlesOfTheActiveRunOnly() {
        val hnsSha = "edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"
        var party: Array<ParsedPokemon>? = arrayOf(partyMon(25, nickname = "Sparky"))
        var enemies: Array<ParsedPokemon>? = null
        var presence = 0
        val core = object : LibretroCoreCoordinator(object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun loadState(statePath: String) = true
            override fun loadSaveRam(savePath: String) = true
        }) {
            override fun readPartyFromCore(gameId: Int) = party
            override fun readEnemyPartyFromCore(gameId: Int) = enemies
            override fun readBattlePresence(gameId: Int) = presence
            override fun getActiveBattlerSlot(gameId: Int) = 0
            override fun resolveActiveEnemy(gameId: Int) = if (enemies?.get(0)?.currentHp ?: 0 > 0) {
                ActiveEnemyResolution(ActiveEnemyState.SLOT, partySlot = 0, opponentBattlers = 1)
            } else {
                ActiveEnemyResolution()
            }
            override fun readGbaMemory(address: Int, length: Int): ByteArray? = when (address) {
                0x020000AC -> byteArrayOf(4, 0, 0, 0) // wild single
                0x020000B0 -> byteArrayOf(2)
                else -> null
            }
        }
        val vm = CompanionViewModel(coreCoordinator = core, nuzlockeStore = NuzlockeStore(temp.newFolder("nuzlocke")))
        fun bind(id: RomIdentity, gameId: Int) {
            val profile = RomHackProfile(
                id = "p$gameId", name = "Game $gameId", baseGame = "Emerald", gameId = gameId,
                sha256Hashes = listOf(id.sha256), isVerified = true, memoryLayoutVerified = true,
                battleStateReadVerified = true
            )
            bindSyntheticRom(core, id)
            vm.setRomSession(RomCompatibility.verified(profile, id.sha256), id)
        }
        fun ticks() = repeat(2) { vm.pollTick() }
        fun fight() {
            enemies = arrayOf(partyMon(41, pid = 9L))
            presence = 1
            ticks()
            enemies = arrayOf(partyMon(41, pid = 9L, hp = 0))
            ticks()
            enemies = null
            presence = 0
            ticks()
        }

        bind(RomIdentity(hnsSha, "my private file name"), 8)
        assertNull("no export without a run", vm.chronicleSource())
        ticks()
        fight() // Nuzlocke tracking is off: not part of any run
        vm.setNuzlockeEnabled(true)
        assertTrue(vm.chronicleSource()!!.report(false).battles.isEmpty())

        ticks()
        fight()
        val report = vm.chronicleSource()!!.report(isChampion = false)
        assertEquals("Game 8", report.metadata.title)
        assertEquals(listOf("Sparky"), report.squad.map { it.nickname })
        val battle = report.battles.single()
        assertEquals(ChronicleBattleKind.WILD, battle.start.kind)
        assertEquals(ChronicleBattleOutcome.VICTORY, battle.outcome)
        assertEquals(1, battle.events.count { it is BattleChronicleEvent.FaintEvent })

        // Resetting the run and switching games both drop the recorded battles.
        vm.resetNuzlockeRun()
        assertTrue(vm.chronicleSource()!!.report(false).battles.isEmpty())
        fight()
        assertEquals(1, vm.chronicleSource()!!.report(false).battles.size)
        party = arrayOf(partyMon(25))
        bind(RomIdentity("b".repeat(64), "Other"), 3)
        vm.setNuzlockeEnabled(true)
        assertNotNull(vm.chronicleSource())
        assertTrue(vm.chronicleSource()!!.report(false).battles.isEmpty())
        assertTrue(vm.awaitNuzlockePersistence())
    }
}
