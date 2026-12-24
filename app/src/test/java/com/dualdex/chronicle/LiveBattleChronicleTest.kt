package com.dualdex.chronicle

import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.ActiveEnemyState
import com.dualdex.battle.BattlePresence
import com.dualdex.battle.BattleUiState
import com.dualdex.battle.StatStages
import com.dualdex.chronicle.BattleChronicleEvent.DamageDelta
import com.dualdex.chronicle.BattleChronicleEvent.StatStageChanged
import com.dualdex.chronicle.BattleChronicleEvent.SwitchEvent
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.nuzlocke.EncounterOutcome
import com.dualdex.nuzlocke.NuzlockeBattleKind
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PlayerLocation
import com.dualdex.pokemon.hns.HnsBattlerRuntimeState
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus
import com.dualdex.pokemon.hns.HnsDoublesBattler
import com.dualdex.pokemon.hns.HnsDoublesRuntimeState
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.state.SnapshotInvalidationReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** From poll ticks to the battle log: the feed on its own, and wired to the view model's poll loop. */
class LiveBattleChronicleTest {
    @get:Rule
    val temp = TemporaryFolder()

    // ---- Feed -----------------------------------------------------------------------------------

    private val sha = "a".repeat(64)
    private var now = 1_000L
    private val feed = LiveBattleChronicleFeed { now++ }.apply { bindRom(sha) }
    private val lead = partyMon(25, hp = 30, maxHp = 30)
    private val zubat = partyMon(41)

    private fun battles() = feed.log(sha).battles

    private fun fight(
        foes: List<ParsedPokemon?>? = listOf(zubat),
        party: List<ParsedPokemon>? = listOf(lead),
        ui: BattleUiState = BattleUiState.UNKNOWN,
        kind: NuzlockeBattleKind = NuzlockeBattleKind.TRAINER_SINGLE,
        playerSlots: List<Int?> = listOf(0),
        foeSlots: List<Int?> = listOf(0),
        playerStages: StatStages? = null,
        foeStages: StatStages? = null
    ) = feed.onTick(
        LiveBattleObservation(
            inBattle = true, presence = BattlePresence.OBSERVED, party = party, enemyParty = foes,
            playerSlots = playerSlots, foeSlots = foeSlots, playerStages = playerStages, foeStages = foeStages,
            battleKind = kind, uiState = ui
        )
    )

    private fun overworld(
        party: List<ParsedPokemon>?,
        presence: BattlePresence = BattlePresence.NOT_OBSERVED
    ) = feed.onTick(
        LiveBattleObservation(
            inBattle = false, presence = presence, party = party, enemyParty = null,
            playerSlots = listOf(null), foeSlots = listOf(null)
        )
    )

    @Test
    fun aBattleThatEndedUnreadIsClosedBeforeTheNextOneStarts() {
        overworld(listOf(lead))
        fight(ui = BattleUiState.COMMAND_MENU)
        fight(ui = BattleUiState.TURN_RUNNING)
        fight(listOf(zubat.copy(currentHp = 10)), ui = BattleUiState.COMMAND_MENU)
        overworld(party = null)
        val exitedBefore = now
        overworld(party = null)

        // A new Zubat in the same slot: merged, it would look like healing on turn 2.
        val caught = partyMon(74, pid = 5L)
        fight(listOf(zubat.copy(pid = 7L)), party = listOf(lead, caught), ui = BattleUiState.COMMAND_MENU)

        val (first, second) = battles().also { assertEquals(2, it.size) }
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, first.outcome)
        assertEquals(2, first.totalTurns)
        assertTrue("ends when the game left the battle", first.endedAtMs!! < exitedBefore)
        assertNull(second.outcome)
        assertEquals("only its own start, no inherited events", listOf(second.start), second.events)
        assertEquals("the turn counter starts over", 1, second.totalTurns)

        // The catch baseline is fresh too: the Geodude was already in the party when battle 2 began.
        fight(listOf(caught.copy(pid = 8L)), party = listOf(lead, caught), foeSlots = listOf(0))
        overworld(listOf(lead, caught))
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, battles().last().outcome)
    }

    @Test
    fun onlyAConfirmedOverworldPollResolvesAnExit() {
        val withCatch = listOf(lead, zubat.copy(pid = 9L))
        fun wildBattleLeftUnread() {
            feed.clear()
            overworld(listOf(lead))
            fight(kind = NuzlockeBattleKind.WILD_SINGLE)
            overworld(party = null)
        }
        for (party in listOf(listOf(lead), withCatch)) {
            wildBattleLeftUnread()
            overworld(party, BattlePresence.OBSERVED)
            assertEquals(ChronicleBattleOutcome.INTERRUPTED, battles().single().outcome)
        }

        wildBattleLeftUnread()
        overworld(withCatch, BattlePresence.UNKNOWN)
        assertNull("an unreadable probe confirms nothing", battles().single().outcome)
        overworld(withCatch)
        assertEquals(ChronicleBattleOutcome.CAUGHT, battles().single().outcome)
    }

    @Test
    fun resetsAndTitleTransitionsCloseAnUnresolvedExitExactlyOnce() {
        for (reason in listOf(SnapshotInvalidationReason.TITLE_TRANSITION, SnapshotInvalidationReason.ROM_RESET)) {
            feed.clear()
            fight()
            overworld(party = null)
            feed.interrupt(reason)
            feed.interrupt(reason)
            overworld(listOf(lead)) // a late party read has nothing left to resolve
            fight()
            assertEquals("$reason", listOf(ChronicleBattleOutcome.INTERRUPTED, null), battles().map { it.outcome })
        }
        feed.bindRom("b".repeat(64)) // SESSION_SWITCH: another game, so nothing is carried over
        assertTrue(feed.log("b".repeat(64)).battles.isEmpty())
    }

    @Test
    fun titleTransitionClosesARunningBattle() {
        fight()
        feed.interrupt(SnapshotInvalidationReason.TITLE_TRANSITION)
        overworld(listOf(lead))
        fight(listOf(zubat.copy(currentHp = 5)))
        assertEquals(listOf(ChronicleBattleOutcome.INTERRUPTED, null), battles().map { it.outcome })
        assertEquals(1, battles().last().events.size)
    }

    @Test
    fun stagesAreNeverRecordedInDoubles() {
        val boosted = StatStages(atk = 2, spe = -1)
        val pair = listOf(zubat, partyMon(74))
        val party = listOf(lead, partyMon(258))
        // Both flanks readable, or doubles known only from the battle kind.
        val formats = listOf(
            listOf(0, 1) to NuzlockeBattleKind.UNKNOWN,
            listOf(0) to NuzlockeBattleKind.DOUBLES,
            listOf(0) to NuzlockeBattleKind.MULTI_OR_PARTNER
        )
        for ((slots, kind) in formats) {
            feed.clear()
            fight(pair, party, kind = kind, playerSlots = slots, foeSlots = slots, playerStages = StatStages(), foeStages = StatStages())
            fight(pair, party, kind = kind, playerSlots = slots, foeSlots = slots, playerStages = boosted, foeStages = boosted)
            // One battler per side left: still a double battle.
            fight(pair, party, kind = NuzlockeBattleKind.UNKNOWN, playerStages = boosted, foeStages = boosted)
            val battle = battles().single()
            assertEquals(ChronicleBattleKind.DOUBLES, battle.start.kind)
            assertEquals("$slots $kind", 0, battle.events.count { it is StatStageChanged })
        }
        feed.clear()
        fight(playerStages = boosted, foeStages = boosted)
        assertEquals("singles still record both sides", 4, battles().single().events.count { it is StatStageChanged })
    }

    // ---- View model poll loop ---------------------------------------------------------------------

    private val hnsSha = "edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"
    private val sparky = partyMon(25, nickname = "Sparky")
    private val trainerFlags = 0x0C
    private val wildFlags = 0x04
    private var runs = 0

    private data class ReserveCase(
        val gameId: Int, val romSha: String, val flags: Int, val kind: ChronicleBattleKind, val encounters: Int
    )

    private inner class LiveGame(gameId: Int, romSha: String) {
        var party: Array<ParsedPokemon>? = arrayOf(sparky)
        var enemies: Array<ParsedPokemon>? = null
        var presence = 0
        var foeSlot = 0
        var location: PlayerLocation? = PlayerLocation(0, 16, 0, 5, 5, 5, 5, 0, 0, isIndoors = false, isValid = true)
        var stages = IntArray(7)
        var battlers: List<HnsBattlerRuntimeState> = emptyList()
        /** `null`: that word cannot be read. */
        var flags: Int? = trainerFlags
        var battlersCount: Int? = 2
        /** Runs inside every party read, before it returns. */
        var onPartyRead: () -> Unit = {}

        private val core = object : LibretroCoreCoordinator(object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun loadState(statePath: String) = true
            override fun loadSaveRam(savePath: String) = true
        }) {
            override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? {
                onPartyRead()
                return party
            }
            override fun readEnemyPartyFromCore(gameId: Int) = enemies
            override fun readBattlePresence(gameId: Int) = presence
            override fun getActiveBattlerSlot(gameId: Int) = 0
            override fun resolveActiveEnemy(gameId: Int) = when {
                presence != 1 -> ActiveEnemyResolution()
                battlers.isNotEmpty() -> ActiveEnemyResolution(ActiveEnemyState.AMBIGUOUS, opponentBattlers = 2)
                else -> ActiveEnemyResolution(ActiveEnemyState.SLOT, partySlot = foeSlot, opponentBattlers = 1)
            }
            override fun readBattleStatStages(gameId: Int, battlerIndex: Int): IntArray? = stages
            override fun readHnsBattlers(gameId: Int) = battlers
            override fun readPlayerLocation(gameId: Int) = location
            override fun readGbaMemory(address: Int, length: Int): ByteArray? = when (address) {
                0x020000AC -> flags?.let { byteArrayOf(it.toByte(), 0, 0, 0) }
                0x020000B0 -> battlersCount?.let { byteArrayOf(it.toByte()) }
                else -> null
            }
        }
        val vm = CompanionViewModel(coreCoordinator = core, nuzlockeStore = NuzlockeStore(temp.newFolder("run${runs++}")))

        init {
            var clock = 1_000L
            vm.chronicleClock = { clock++ }
            val id = RomIdentity(romSha, "Game")
            val profile = RomHackProfile(
                id = if (gameId == 8) "heart_and_soul" else "p$gameId", name = "Game $gameId", baseGame = "Emerald", gameId = gameId,
                sha256Hashes = listOf(romSha), isVerified = true, memoryLayoutVerified = true,
                battleStateReadVerified = true
            )
            bindSyntheticRom(core, id)
            vm.setRomSession(RomCompatibility.verified(profile, romSha), id)
            vm.setNuzlockeEnabled(true)
            tick(2)
        }

        fun tick(times: Int = 1) = repeat(times) { vm.pollTick() }

        fun enterBattle(vararg foes: ParsedPokemon) {
            enemies = arrayOf(*foes)
            presence = 1
            tick(2)
        }

        /** A running poll holds the core until it is done. */
        fun awaitPollEnd() = core.executeExclusive(10_000L) {}

        fun leaveBattle() {
            enemies = null
            presence = 0
            tick(2)
        }

        fun exports() = report().let { report -> ChronicleExportFormat.values().map { ChronicleExporter.export(report, it) } }
        fun report() = vm.chronicleSource()!!.report(isChampion = false)
        fun battles() = report().battles

        /** The outcome per species, which every export format has to agree on. */
        fun ledger(): Map<String, EncounterOutcome> {
            val (markdown, json) = exports()
            val outcomes = report().encounters.associate { it.species to it.outcome }
            assertEquals(outcomes, parseChronicleJson(json).encounters.associate { it.species to it.outcome })
            val rows = markdown.substringAfter("## Encounter Ledger").substringBefore("## Battle Chronicle").lines()
            for ((species, outcome) in outcomes) {
                assertEquals(1, rows.count { it.contains("| $species |") && it.contains("| ${outcome.label} |") })
            }
            return outcomes
        }
    }

    @Test
    fun exportsAreIdenticalWhateverTheFoeHasInReserve() {
        val reserves = (1..5).map { partyMon(74, pid = 100L + it) }
        fun play(gameId: Int, romSha: String, flags: Int, bench: List<ParsedPokemon>): Pair<RunChronicleReport, List<String>> {
            val game = LiveGame(gameId, romSha)
            game.flags = flags
            game.enterBattle(zubat, *bench.toTypedArray())
            game.enterBattle(zubat.copy(currentHp = 5), *bench.toTypedArray())
            game.leaveBattle()
            return game.report() to game.exports()
        }
        val other = "b".repeat(64)
        val games = listOf(
            // Verified battle-type flags: only a wild battle is an encounter.
            ReserveCase(8, hnsSha, wildFlags, ChronicleBattleKind.WILD, encounters = 1),
            ReserveCase(8, hnsSha, trainerFlags, ChronicleBattleKind.TRAINER, encounters = 0),
            // No verified way to tell.
            ReserveCase(3, other, wildFlags, ChronicleBattleKind.UNKNOWN, encounters = 0)
        )
        for (case in games) {
            val (report, alone) = play(case.gameId, case.romSha, case.flags, emptyList())
            assertEquals(case.kind, report.battles.single().start.kind)
            assertEquals("$case", case.encounters, report.encounters.size)
            for (size in 1..5) {
                assertEquals("$case, $size reserves", alone, play(case.gameId, case.romSha, case.flags, reserves.take(size)).second)
            }
        }
    }

    @Test
    fun returningToTheTitleScreenInterruptsTheBattle() {
        val game = LiveGame(8, hnsSha)
        game.enterBattle(zubat.copy(currentHp = 1))
        game.party = emptyArray()
        game.leaveBattle()
        assertNull("a short gap in the party reads is not the title screen", game.battles().single().outcome)
        game.tick(5)
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, game.battles().single().outcome)

        // The save is loaded again and the next battle is a new one.
        game.party = arrayOf(sparky)
        game.tick(2)
        game.enterBattle(zubat)
        assertEquals(listOf(ChronicleBattleOutcome.INTERRUPTED, null), game.battles().map { it.outcome })
    }

    @Test
    fun consecutiveBattlesStaySeparateWhenThePartyCannotBeRead() {
        val game = LiveGame(8, hnsSha)
        game.enterBattle(zubat.copy(currentHp = 5))
        game.party = null
        game.leaveBattle()
        game.enterBattle(zubat.copy(pid = 7L))
        game.party = arrayOf(sparky)
        game.tick()
        val battles = game.battles()
        assertEquals(listOf(ChronicleBattleOutcome.INTERRUPTED, null), battles.map { it.outcome })
        assertEquals(1, battles.last().events.size)
    }

    @Test
    fun theFirstPollOfTheNextBattleDoesNotResolveThePreviousOne() {
        val game = LiveGame(8, hnsSha)
        game.flags = wildFlags
        game.enterBattle(zubat)
        game.party = null
        game.leaveBattle()

        // One poll sees the next battle and the party again, before the battle state is debounced.
        game.party = arrayOf(sparky)
        game.enemies = arrayOf(zubat.copy(pid = 7L))
        game.presence = 1
        game.tick()
        assertFalse(game.vm.isInBattle.value)
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, game.battles().single().outcome)

        game.tick()
        val battles = game.battles()
        assertEquals(listOf(ChronicleBattleOutcome.INTERRUPTED, null), battles.map { it.outcome })
        assertEquals(listOf(battles.last().start), battles.last().events)
    }

    @Test
    fun theNextBattlesPartyNeverResolvesThePreviousEncounter() {
        val caughtZubat = zubat.copy(pid = 9L)
        val geodude = partyMon(74)
        val nextRoute = PlayerLocation(0, 17, 0, 5, 5, 5, 5, 0, 0, isIndoors = false, isValid = true)
        // The party becomes readable on the first raw poll of battle B, or only once B is debounced.
        for (readableAtOnce in listOf(true, false)) {
            val game = LiveGame(8, hnsSha)
            game.flags = wildFlags
            game.enterBattle(zubat)
            assertEquals(mapOf("Zubat" to EncounterOutcome.MET), game.ledger())
            game.party = null
            game.leaveBattle()
            assertEquals("still waiting for a party read", mapOf("Zubat" to EncounterOutcome.MET), game.ledger())

            game.location = nextRoute
            game.enemies = arrayOf(geodude)
            game.presence = 1
            if (readableAtOnce) game.party = arrayOf(sparky, caughtZubat)
            game.tick()
            assertFalse(game.vm.isInBattle.value)
            assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING), game.ledger())
            assertEquals(ChronicleBattleOutcome.INTERRUPTED, game.battles().single().outcome)

            // Battle B is tracked from its own start, with its own party baseline.
            game.party = arrayOf(sparky, caughtZubat)
            game.tick()
            assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING, "Geodude" to EncounterOutcome.MET), game.ledger())
            game.party = arrayOf(sparky, caughtZubat, geodude)
            game.leaveBattle()
            assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING, "Geodude" to EncounterOutcome.CAUGHT), game.ledger())
            assertEquals(
                listOf(ChronicleBattleOutcome.INTERRUPTED, ChronicleBattleOutcome.CAUGHT),
                game.battles().map { it.outcome }
            )
        }
    }

    @Test
    fun anEncounterWaitsForAConfirmedExitAndEndsAtTheTitleScreen() {
        fun leftUnread() = LiveGame(8, hnsSha).also {
            it.flags = wildFlags
            it.enterBattle(zubat)
            it.party = null
            it.leaveBattle()
        }
        val withCatch = arrayOf(sparky, zubat.copy(pid = 9L))

        val waiting = leftUnread()
        waiting.party = withCatch
        waiting.presence = -1
        waiting.tick()
        assertEquals("an unreadable probe confirms nothing", mapOf("Zubat" to EncounterOutcome.MET), waiting.ledger())
        waiting.presence = 0
        waiting.tick()
        assertEquals(mapOf("Zubat" to EncounterOutcome.CAUGHT), waiting.ledger())

        val reset = leftUnread()
        reset.party = emptyArray()
        reset.tick(5)
        assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING), reset.ledger())
        reset.party = withCatch // the save that is loaded next
        reset.tick(2)
        assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING), reset.ledger())
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, reset.battles().single().outcome)
    }

    @Test
    fun failedReadsAreSkippedInsteadOfLoggingRetainedValues() {
        val game = LiveGame(8, hnsSha)
        assertNotNull("the fixture location must have a name", game.vm.resolvedLocation.value?.name)
        val geodude = partyMon(74, hp = 20, maxHp = 20)

        // The location read fails while the battle starts; the screen still shows the old area.
        game.location = null
        game.enterBattle(zubat, geodude)
        assertNotNull(game.vm.resolvedLocation.value?.name)
        assertNull(game.battles().single().start.areaName)

        // Geodude comes in at half HP while the enemy party cannot be read. The retained party still
        // has it at full HP, which would be logged as a switch followed by damage that never happened.
        game.enemies = null
        game.foeSlot = 1
        game.tick()
        assertTrue(game.vm.enemyParty.value.isNotEmpty())
        assertEquals(1, game.battles().single().events.size)

        game.enemies = arrayOf(zubat, geodude.copy(currentHp = 10))
        game.tick()
        val events = game.battles().single().events
        assertEquals(1, events.count { it is SwitchEvent })
        assertEquals(0, events.count { it is DamageDelta })
    }

    @Test
    fun liveDoublesHaveNoStatStageEvents() {
        val game = LiveGame(8, hnsSha)
        game.party = arrayOf(sparky, partyMon(258))
        val packet = HnsDoublesRuntimeState(4, 0, listOf(0, 0), false, (0..3).map {
            HnsDoublesBattler(it, it, it / 2, 20, 25, 0, 0, false, false, false, 0, 0, 0)
        })
        game.battlers = listOf(
            HnsBattlerRuntimeState(status = HnsBattlerRuntimeStatus.OBSERVED, battlerIndex = 1, doubles = packet)
        )
        game.enterBattle(zubat, partyMon(74))
        game.stages = intArrayOf(2, 0, -1, 0, 0, 0, 0)
        game.tick(2)
        assertEquals(2, game.vm.playerStatStages.value?.atk)
        val battle = game.battles().single()
        assertEquals(ChronicleBattleKind.DOUBLES, battle.start.kind)
        assertEquals(2, battle.start.foeLeads.size)
        assertEquals(0, battle.events.count { it is StatStageChanged })
    }

    @Test
    fun doublesAreRecognizedWithoutTheDetailedPacketOrBothBattlers() {
        fun play(flags: Int?, battlersCount: Int?): BattleChronicleSession {
            val game = LiveGame(8, hnsSha)
            game.flags = flags
            game.battlersCount = battlersCount
            // First seen mid-battle with one battler per side left and stages already changed.
            game.stages = intArrayOf(1, 0, 0, 0, 0, 0, 0)
            game.enterBattle(zubat, partyMon(74, hp = 0))
            game.stages = intArrayOf(2, 0, -1, 0, 0, 0, 0)
            game.tick(2)
            assertEquals(2, game.vm.playerStatStages.value?.atk)
            return game.battles().single()
        }
        val trainerDoubles = trainerFlags or 0x01
        val evidence = listOf(
            trainerDoubles to 4, trainerFlags to 4, trainerDoubles to 2, // agreeing, disagreeing
            null to 4, trainerDoubles to null // the other one cannot be read
        )
        for ((flags, count) in evidence) {
            val battle = play(flags, count)
            assertEquals("$flags/$count", ChronicleBattleKind.DOUBLES, battle.start.kind)
            assertEquals("$flags/$count", 0, battle.events.count { it is StatStageChanged })
        }
        // Without positive evidence for either, the format is unknown and is not treated as singles.
        for ((flags, count) in listOf(null to null, null to 2, trainerFlags to null, wildFlags to null)) {
            val battle = play(flags, count)
            assertEquals("$flags/$count", ChronicleBattleKind.UNKNOWN, battle.start.kind)
            assertEquals("$flags/$count", 0, battle.events.count { it is StatStageChanged })
        }
        assertTrue("singles still record them", play(trainerFlags, 2).events.any { it is StatStageChanged })
    }

    @Test
    fun aPollStillReadingWhenPollingStopsPublishesNothing() {
        val game = LiveGame(8, hnsSha)
        game.flags = wildFlags
        game.enterBattle(zubat)
        game.party = null
        game.tick()
        val before = game.report()
        val partyBefore = game.vm.playerParty.value
        assertEquals(emptyList<ChronicleSquadMember>(), before.squad)

        // The next poll would restore the squad, record a loss and end both battle and encounter.
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pollThread = AtomicReference<Thread>()
        val reads = AtomicInteger()
        game.party = arrayOf(sparky.copy(currentHp = 0), zubat.copy(pid = 9L))
        game.enemies = null
        game.presence = 0
        game.onPartyRead = {
            pollThread.set(Thread.currentThread())
            reads.incrementAndGet()
            reading.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }
        try {
            game.vm.startPolling(intervalMs = 1L)
            assertTrue(reading.await(10, TimeUnit.SECONDS))
            game.vm.stopPolling() // returns although the read is still blocked
        } finally {
            release.countDown()
        }
        game.awaitPollEnd()

        assertEquals("the stopped loop does not poll again", 1, reads.get())
        assertNotEquals(Thread.currentThread(), pollThread.get())
        assertEquals(partyBefore, game.vm.playerParty.value)
        assertTrue(game.vm.isInBattle.value)
        assertEquals(before, game.report())
        for (text in game.exports()) assertFalse(text, text.contains("Sparky"))

        // Polling can be resumed, and only then is the party current again.
        game.onPartyRead = {}
        game.tick()
        assertEquals(2, game.report().squad.size + game.report().fallen.size)
    }

    @Test
    fun theWholeReportIgnoresRetainedValues() {
        val game = LiveGame(8, hnsSha)
        game.flags = wildFlags
        val buddy = partyMon(258, nickname = "Buddy")
        game.party = arrayOf(sparky, buddy)
        game.tick()
        val oldArea = game.vm.resolvedLocation.value!!.name

        // Location reads fail while a wild battle starts and a party member faints.
        game.location = null
        game.enterBattle(zubat)
        game.party = arrayOf(sparky, buddy.copy(currentHp = 0))
        game.tick()
        assertEquals("the screen still shows it", oldArea, game.vm.resolvedLocation.value?.name)
        var report = game.report()
        assertEquals(emptyList<ChronicleEncounter>(), report.encounters)
        assertEquals("Unknown Area", report.fallen.single().areaName)
        assertNull(report.battles.single().start.areaName)
        for (text in game.exports()) assertFalse(text, text.contains(oldArea))

        // The encounter is recorded as soon as the area is known, and under the right one.
        game.location = PlayerLocation(0, 17, 0, 5, 5, 5, 5, 0, 0, isIndoors = false, isValid = true)
        game.tick()
        val newArea = game.vm.resolvedLocation.value!!.name
        assertNotEquals(oldArea, newArea)
        assertEquals(newArea, game.report().encounters.single().areaName)
        assertEquals("right after a valid poll", listOf("Sparky"), game.report().squad.map { it.nickname })

        // A failed party read withholds the squad instead of exporting the retained one.
        game.party = null
        game.tick()
        assertTrue(game.vm.playerParty.value.isNotEmpty())
        report = game.report()
        assertEquals(emptyList<ChronicleSquadMember>(), report.squad)
        assertNull("not 0 %", report.survivalPercent)
        val (markdown, json) = game.exports()
        assertTrue(markdown, markdown.contains("_The current party could not be read._"))
        for (text in listOf(markdown, json)) assertFalse(text, text.contains("Sparky"))
        assertEquals(report, parseChronicleJson(json))

        game.party = arrayOf(sparky)
        game.tick()
        assertEquals(listOf("Sparky"), game.report().squad.map { it.nickname })
        game.vm.stopPolling()
        assertEquals("nothing is being read any more", emptyList<ChronicleSquadMember>(), game.report().squad)
    }
}
