package com.dualdex.chronicle

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.dualdex.EmulationSessionHolder
import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.ActiveEnemyState
import com.dualdex.battle.BattlePresence
import com.dualdex.battle.BattleUiState
import com.dualdex.battle.StatStages
import com.dualdex.chronicle.BattleChronicleEvent.DamageDelta
import com.dualdex.chronicle.BattleChronicleEvent.StatStageChanged
import com.dualdex.chronicle.BattleChronicleEvent.SwitchEvent
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.nuzlocke.EncounterOutcome
import com.dualdex.nuzlocke.LevelCapMode
import com.dualdex.nuzlocke.NuzlockeBattleKind
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.nuzlocke.NuzlockeStoreTestApi
import com.dualdex.nuzlocke.NuzlockeWriteQueue
import com.dualdex.pokemon.BagSnapshot
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PlayerLocation
import com.dualdex.pokemon.PokedexSnapshot
import com.dualdex.pokemon.TrainerCardSnapshot
import com.dualdex.pokemon.hns.HnsBattlerRuntimeState
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus
import com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot
import com.dualdex.pokemon.hns.HnsDoublesBattler
import com.dualdex.pokemon.hns.HnsDoublesRuntimeState
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.state.SnapshotInvalidationReason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** From poll ticks to the battle log: the feed on its own, and wired to the view model's poll loop. */
@OptIn(NuzlockeStoreTestApi::class)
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
        foeStages: StatStages? = null,
        presence: BattlePresence = BattlePresence.OBSERVED
    ) = feed.onTick(
        LiveBattleObservation(
            inBattle = true, presence = presence, party = party, enemyParty = foes,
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
    fun theCatchBaselineIsTheFirstPartyReadOnAPollThatSawTheBattle() {
        val wild = NuzlockeBattleKind.WILD_SINGLE
        val withCatch = listOf(lead, zubat.copy(pid = 9L))
        fight(party = null, kind = wild)
        fight(kind = wild)
        fight(party = withCatch, kind = wild) // only the first one counts
        overworld(withCatch)
        assertEquals(ChronicleBattleOutcome.CAUGHT, battles().single().outcome)

        // The battle may be over on an unreadable probe, so a party read there is no baseline: taken as
        // one, the catch would look like it had been there all along and the battle like an escape.
        feed.clear()
        fight(party = null, kind = wild)
        fight(party = withCatch, kind = wild, presence = BattlePresence.UNKNOWN)
        overworld(withCatch)
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, battles().single().outcome)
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

    private inner class LiveGame(
        gameId: Int,
        romSha: String,
        val store: NuzlockeStore = NuzlockeStore(temp.newFolder("run${runs++}")),
        val vm: CompanionViewModel = CompanionViewModel()
    ) {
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
        /** Runs inside every memory read, before it returns, with the name of the reader. */
        @Volatile var onRead: (String) -> Unit = {}

        private fun <T> read(reader: String, value: () -> T): T {
            onRead(reader)
            return value()
        }

        val core = object : LibretroCoreCoordinator(object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun loadState(statePath: String) = true
            override fun loadSaveRam(savePath: String) = true
        }) {
            override fun readPartyFromCore(gameId: Int) = read("party") { party }
            override fun readEnemyPartyFromCore(gameId: Int) = read("enemyParty") { enemies }
            override fun readBattlePresence(gameId: Int) = read("presence") { presence }
            override fun getActiveBattlerSlot(gameId: Int) = read("activePlayer") { 0 }
            override fun resolveActiveEnemy(gameId: Int) = read("activeEnemy") {
                when {
                    presence != 1 -> ActiveEnemyResolution()
                    battlers.isNotEmpty() -> ActiveEnemyResolution(ActiveEnemyState.AMBIGUOUS, opponentBattlers = 2)
                    else -> ActiveEnemyResolution(ActiveEnemyState.SLOT, partySlot = foeSlot, opponentBattlers = 1)
                }
            }
            override fun readBattleStatStages(gameId: Int, battlerIndex: Int): IntArray? = read("stages") { stages }
            override fun readBattleUiState(gameId: Int): Int? = read("uiState") { null }
            override fun readHnsBattlers(gameId: Int) = read("battlers") { battlers }
            override fun readBattlerRuntimeState(gameId: Int, role: Int) = read("battlerState") { HnsBattlerRuntimeState() }
            override fun readLiveBattlerState(gameId: Int, role: Int) = read("liveBattler") { LiveBattlerSnapshot() }
            override fun readPlayerLocation(gameId: Int) = read("location") { location }
            override fun readChallengeSettings(gameId: Int) = read("challenge") { HnsChallengeSettingsSnapshot() }
            override fun readPokedex(gameId: Int, runtimeTrust: RuntimeRomTrust): PokedexSnapshot? = read("pokedex") { null }
            override fun readTrainerCard(gameId: Int, runtimeTrust: RuntimeRomTrust): TrainerCardSnapshot? = read("card") { null }
            override fun readBag(gameId: Int, runtimeTrust: RuntimeRomTrust): BagSnapshot? = read("bag") { null }
            override fun readGbaMemory(address: Int, length: Int): ByteArray? = read("battleType") {
                when (address) {
                    0x020000AC -> flags?.let { byteArrayOf(it.toByte(), 0, 0, 0) }
                    0x020000B0 -> battlersCount?.let { byteArrayOf(it.toByte()) }
                    else -> null
                }
            }
        }

        init {
            vm.coreCoordinator = core
            vm.attachNuzlockeStore(store)
            var clock = 1_000L
            vm.chronicleClock = { clock++ }
            val id = RomIdentity(romSha, "Game")
            val profile = RomHackProfile(
                id = if (gameId == 8) "heart_and_soul" else "p$gameId", name = "Game $gameId", baseGame = "Emerald", gameId = gameId,
                sha256Hashes = listOf(romSha), isVerified = true, memoryLayoutVerified = true,
                battleStateReadVerified = true, battleUiVerified = true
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

        /** The outcome per species as persisted on disk. */
        fun stored(romSha: String): Map<String, EncounterOutcome> {
            assertTrue(vm.awaitNuzlockePersistence())
            return store.load(romSha).encounters.values.associate { it.speciesName to it.outcome }
        }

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
    fun aShortExitGapSeparatesTwoWildBattlesInLedgerAndExports() {
        val caughtZubat = zubat.copy(pid = 9L)
        val geodude = partyMon(74)
        val game = LiveGame(8, hnsSha)
        game.flags = wildFlags
        game.enterBattle(zubat)

        // One poll sees the exit without a party, the next one nothing at all: too short for the
        // debounced state, which stays in battle throughout.
        game.party = null
        game.presence = 0
        game.tick()
        game.presence = -1
        game.party = arrayOf(sparky, caughtZubat)
        game.tick()
        assertTrue(game.vm.isInBattle.value)
        assertEquals("still waiting for a confirmed exit", mapOf("Zubat" to EncounterOutcome.MET), game.ledger())
        assertNull(game.battles().single().outcome)

        game.location = PlayerLocation(0, 17, 0, 5, 5, 5, 5, 0, 0, isIndoors = false, isValid = true)
        game.enemies = arrayOf(geodude)
        game.presence = 1
        game.tick()
        assertTrue(game.vm.isInBattle.value)
        assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING, "Geodude" to EncounterOutcome.MET), game.ledger())

        game.party = arrayOf(sparky, caughtZubat, geodude)
        game.leaveBattle()
        assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING, "Geodude" to EncounterOutcome.CAUGHT), game.ledger())
        val battles = game.battles()
        assertEquals(
            listOf(ChronicleBattleOutcome.INTERRUPTED, ChronicleBattleOutcome.CAUGHT), battles.map { it.outcome }
        )
        assertEquals(listOf("Zubat", "Geodude"), battles.map { it.start.foeLeads.single().species })
        val (markdown, json) = game.exports()
        assertEquals(battles, parseChronicleJson(json).battles)
        val chronicle = markdown.substringAfter("## Battle Chronicle")
        for (outcome in battles.map { it.outcome!! }) assertTrue(markdown, chronicle.contains(outcome.label))
    }

    @Test
    fun anUnreadableProbeMidBattleDoesNotSplitTheBattle() {
        val game = LiveGame(8, hnsSha)
        game.flags = wildFlags
        game.enterBattle(zubat)
        game.presence = -1
        game.tick(3)
        game.presence = 1
        game.enemies = arrayOf(zubat.copy(currentHp = 5))
        game.tick()
        assertEquals(1, game.battles().single().events.count { it is DamageDelta })
        assertEquals(mapOf("Zubat" to EncounterOutcome.MET), game.ledger())
        game.party = arrayOf(sparky, zubat.copy(pid = 9L))
        game.leaveBattle()
        assertEquals(mapOf("Zubat" to EncounterOutcome.CAUGHT), game.ledger())
        assertEquals(ChronicleBattleOutcome.CAUGHT, game.battles().single().outcome)
    }

    @Test
    fun aResetOrStateLoadLeavesTheRunningEncounterPending() {
        val geodude = partyMon(74)
        val interruptions = listOf<Pair<String, (LiveGame) -> Unit>>(
            "core reset" to { it.core.resetCore() },
            "state load" to { assertTrue(it.core.loadState("slot1")) }
        )
        for ((name, interrupt) in interruptions) {
            val game = LiveGame(8, hnsSha)
            game.flags = wildFlags
            game.enterBattle(zubat)
            assertEquals(name, mapOf("Zubat" to EncounterOutcome.MET), game.stored(hnsSha))
            interrupt(game)
            game.presence = 0
            game.enemies = null
            game.party = emptyArray() // the title screen, or a save from before the battle
            game.tick()
            assertEquals(name, mapOf("Zubat" to EncounterOutcome.PENDING), game.ledger())
            assertEquals(name, mapOf("Zubat" to EncounterOutcome.PENDING), game.stored(hnsSha))
            assertEquals(name, ChronicleBattleOutcome.INTERRUPTED, game.battles().single().outcome)

            game.party = arrayOf(sparky)
            game.location = PlayerLocation(0, 17, 0, 5, 5, 5, 5, 0, 0, isIndoors = false, isValid = true)
            game.tick(2)
            game.enterBattle(geodude)
            game.party = arrayOf(sparky, geodude)
            game.leaveBattle()
            val expected = mapOf("Zubat" to EncounterOutcome.PENDING, "Geodude" to EncounterOutcome.CAUGHT)
            assertEquals(name, expected, game.ledger())
            assertEquals(name, expected, game.stored(hnsSha))
        }
    }

    @Test
    fun aRomSwitchPersistsThePendingEncounterButAnExplicitRunResetClearsIt() {
        val switched = LiveGame(8, hnsSha)
        switched.flags = wildFlags
        switched.enterBattle(zubat)
        switched.vm.setRomIdentity(RomIdentity("b".repeat(64), "Other"))
        assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING), switched.stored(hnsSha))
        assertTrue(switched.vm.nuzlockeState.value!!.encounters.isEmpty())

        val reset = LiveGame(8, hnsSha)
        reset.flags = wildFlags
        reset.enterBattle(zubat)
        reset.vm.resetNuzlockeRun()
        assertEquals(emptyMap<String, EncounterOutcome>(), reset.ledger())
        assertEquals(emptyMap<String, EncounterOutcome>(), reset.stored(hnsSha))
        assertTrue(reset.battles().isEmpty())
        reset.core.resetCore()
        reset.presence = 0
        reset.tick()
        assertEquals("nothing comes back", emptyMap<String, EncounterOutcome>(), reset.stored(hnsSha))
    }

    @Test
    fun restoringDuringABattleKeepsTheRestoredRunAndClearsTheOldChronicle() {
        val game = LiveGame(8, hnsSha)
        game.flags = wildFlags
        game.enterBattle(zubat)
        assertEquals(mapOf("Zubat" to EncounterOutcome.MET), game.stored(hnsSha))
        assertEquals(1, game.battles().size)

        val restored = NuzlockeRunState(hnsSha, enabled = true, levelCap = 42, levelCapMode = LevelCapMode.CUSTOM)
        val queue = NuzlockeWriteQueue.sharedFor(game.store)
        assertTrue(queue.replaceForRestore(hnsSha) { unsaved ->
            assertNull(unsaved)
            game.store.save(hnsSha, restored)
        })
        game.vm.clearLiveMemoryObservations()
        assertTrue(queue.awaitIdle())
        assertEquals(restored, game.store.load(hnsSha))

        val report = game.report()
        assertEquals(42, report.metadata.levelCap)
        assertTrue(report.encounters.isEmpty())
        assertTrue(report.battles.isEmpty())
    }

    @Test
    fun aCatchIsRecognizedWhenThePartyBecomesReadableMidBattle() {
        val geodude = partyMon(74)
        val game = LiveGame(8, hnsSha)
        game.flags = wildFlags
        game.enterBattle(zubat)
        game.leaveBattle()
        assertEquals(mapOf("Zubat" to EncounterOutcome.MISSED), game.ledger())

        game.location = PlayerLocation(0, 17, 0, 5, 5, 5, 5, 0, 0, isIndoors = false, isValid = true)
        game.party = null
        game.enterBattle(geodude)
        game.party = arrayOf(sparky)
        game.tick()
        assertEquals(mapOf("Zubat" to EncounterOutcome.MISSED, "Geodude" to EncounterOutcome.MET), game.ledger())

        game.party = arrayOf(sparky, geodude)
        game.leaveBattle()
        assertEquals(mapOf("Zubat" to EncounterOutcome.MISSED, "Geodude" to EncounterOutcome.CAUGHT), game.ledger())
        val battles = game.battles()
        assertEquals(listOf(ChronicleBattleOutcome.FLED, ChronicleBattleOutcome.CAUGHT), battles.map { it.outcome })
        val (markdown, json) = game.exports()
        assertEquals(battles, parseChronicleJson(json).battles)
        val chronicle = markdown.substringAfter("## Battle Chronicle")
        assertTrue(markdown, chronicle.contains(ChronicleBattleOutcome.CAUGHT.label))
        assertFalse(markdown, chronicle.contains(ChronicleBattleOutcome.INTERRUPTED.label))
    }

    @Test
    fun switchingTrackingOffAndOnBetweenTwoPollsInterruptsTheBattle() {
        val game = LiveGame(8, hnsSha)
        game.flags = wildFlags
        game.enterBattle(zubat)
        game.vm.setNuzlockeEnabled(false)
        game.vm.setNuzlockeEnabled(true)
        assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING), game.ledger())
        val interrupted = game.battles().single()
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, interrupted.outcome)

        // The same battle goes on, but as one that was first seen now.
        game.enemies = arrayOf(zubat.copy(currentHp = 5))
        game.tick()
        val (first, second) = game.battles().also { assertEquals(2, it.size) }
        assertEquals("nothing is appended to it", interrupted, first)
        assertNull(second.outcome)
        assertEquals(listOf(second.start), second.events)
        assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING), game.stored(hnsSha))
    }

    @Test(timeout = 60_000L)
    fun closingForGoodLeavesTheRunningEncounterPendingForTheNextSession() {
        val holders = ViewModelStore()
        val holder = ViewModelProvider(holders, ViewModelProvider.NewInstanceFactory())[EmulationSessionHolder::class.java]
        val teardowns = listOf<Triple<String, CompanionViewModel, (LiveGame) -> Unit>>(
            Triple("view model", CompanionViewModel()) { it.vm.close() },
            // The order in which the owner of the core ends its session.
            Triple("core first", CompanionViewModel()) {
                it.vm.stopPolling()
                it.core.cleanup()
                it.vm.close()
            },
            Triple("session holder", holder.companionViewModel) { holders.clear() }
        )
        for ((name, vm, tearDown) in teardowns) {
            val game = LiveGame(8, hnsSha, vm = vm)
            game.flags = wildFlags
            game.enterBattle(zubat)
            assertEquals(name, mapOf("Zubat" to EncounterOutcome.MET), game.stored(hnsSha))
            vm.startPolling(intervalMs = 1L)
            tearDown(game)
            // On disk already, so not merely corrected when it is loaded again.
            assertEquals(name, mapOf("Zubat" to EncounterOutcome.PENDING), game.stored(hnsSha))
            assertEquals(name, ChronicleBattleOutcome.INTERRUPTED, game.battles().single().outcome)

            val reopened = LiveGame(8, hnsSha, game.store)
            assertEquals(name, mapOf("Zubat" to EncounterOutcome.PENDING), reopened.ledger())
            assertTrue(name, reopened.battles().isEmpty())
        }
    }

    @Test
    fun aLateTeardownNeverOverwritesTheRunOfANewerSession() {
        val none = emptyMap<String, EncounterOutcome>()
        val pending = mapOf("Zubat" to EncounterOutcome.PENDING)
        fun stoppedMidBattle() = LiveGame(8, hnsSha).also {
            it.flags = wildFlags
            it.enterBattle(zubat)
            it.vm.stopPolling()
            assertEquals(mapOf("Zubat" to EncounterOutcome.MET), it.stored(hnsSha))
        }
        val stores = listOf<Pair<String, (NuzlockeStore) -> NuzlockeStore>>(
            "same store" to { it },
            "own store on the same directory" to { NuzlockeStore(File(it.directory, ".")) }
        )
        for ((name, storeOf) in stores) {
            val older = stoppedMidBattle()
            val newer = LiveGame(8, hnsSha, storeOf(older.store))
            assertEquals(name, pending, newer.ledger())
            newer.vm.resetNuzlockeRun()
            assertEquals(name, none, newer.stored(hnsSha))
            older.vm.close()
            assertEquals(name, none, older.stored(hnsSha))
            assertEquals(name, none, LiveGame(8, hnsSha, storeOf(older.store)).ledger())

            // Without a newer session the teardown is what persists the encounter as unresolved.
            val only = stoppedMidBattle()
            only.vm.close()
            assertEquals(name, pending, only.stored(hnsSha))
            assertEquals(name, pending, LiveGame(8, hnsSha, storeOf(only.store)).ledger())
        }

        // The run was replaced on disk without any session claiming it.
        val older = stoppedMidBattle()
        val replaced = older.store.load(hnsSha).copy(encounters = emptyMap(), levelCap = 42)
        assertTrue(NuzlockeStore(older.store.directory).save(hnsSha, replaced))
        older.vm.close()
        assertEquals(none, older.stored(hnsSha))
        assertEquals(replaced, LiveGame(8, hnsSha, older.store).vm.nuzlockeState.value)
    }

    /** Lets a test stop the writer right before or right after a file is replaced, once per hook. */
    private class HookedFileOps : NuzlockeStore.FileOps by NuzlockeStore.DefaultFileOps {
        val beforeRename = AtomicReference<Pause?>()
        val afterRename = AtomicReference<Pause?>()

        override fun atomicMove(source: Path, target: Path) {
            beforeRename.getAndSet(null)?.hit()
            NuzlockeStore.DefaultFileOps.atomicMove(source, target)
        }

        override fun forceDir(dir: Path) {
            afterRename.getAndSet(null)?.hit()
            NuzlockeStore.DefaultFileOps.forceDir(dir)
        }
    }

    /** With [failure], the write fails there once it is released. */
    private class Pause(private val failure: IOException? = null) {
        private val reached = CountDownLatch(1)
        private val released = CountDownLatch(1)

        fun hit() {
            reached.countDown()
            check(released.await(20, TimeUnit.SECONDS)) { "never released" }
            failure?.let { throw it }
        }

        fun awaitReached() = assertTrue(reached.await(20, TimeUnit.SECONDS))
        fun release() = released.countDown()
    }

    @Test(timeout = 60_000L)
    fun reopeningARunNeverStartsFromATeardownThatIsStillQueued() {
        val met = mapOf("Zubat" to EncounterOutcome.MET)
        val pending = mapOf("Zubat" to EncounterOutcome.PENDING)
        val none = emptyMap<String, EncounterOutcome>()

        fun reopen(name: String, savedBeforeBlocking: Boolean, replaceOnDisk: Boolean, expected: Map<String, EncounterOutcome>) {
            val ops = HookedFileOps()
            val store = NuzlockeStore(temp.newFolder("reopen${runs++}"), ops)
            val older = LiveGame(8, hnsSha, store)
            older.flags = wildFlags
            if (savedBeforeBlocking) older.enterBattle(zubat)
            assertEquals(name, if (savedBeforeBlocking) met else none, older.stored(hnsSha))

            // The writer is busy with another ROM.
            val busy = Pause()
            ops.beforeRename.set(busy)
            assertNotNull(NuzlockeWriteQueue.sharedFor(store).enqueueLatest(store, sha, NuzlockeRunState(sha)))
            busy.awaitReached()
            if (!savedBeforeBlocking) older.enterBattle(zubat)
            if (replaceOnDisk) {
                val empty = NuzlockeRunState(hnsSha, enabled = true)
                store.fileForRom(hnsSha)!!.writeText(store.encode(empty))
            }

            older.vm.close()
            val newer = LiveGame(8, hnsSha, NuzlockeStore(store.directory))
            assertEquals(name, expected, newer.ledger())
            newer.vm.setNuzlockeLevelCap(30)
            busy.release()
            assertEquals(name, expected, newer.stored(hnsSha))
            assertEquals(name, 30, store.load(hnsSha).levelCap)
        }

        reopen("replaced on disk", savedBeforeBlocking = true, replaceOnDisk = true, expected = none)
        reopen("encounter on disk", savedBeforeBlocking = true, replaceOnDisk = false, expected = pending)
        // Not a teardown: the encounter itself is still to be saved.
        reopen("encounter still queued", savedBeforeBlocking = false, replaceOnDisk = false, expected = pending)
    }

    @Test(timeout = 60_000L)
    fun aRunReplacedWhileTheQueueIsWritingSurvivesTheTeardown() {
        val met = mapOf("Zubat" to EncounterOutcome.MET)
        val replacement = NuzlockeRunState(hnsSha, enabled = true, levelCap = 42)

        fun started(ops: HookedFileOps): LiveGame =
            LiveGame(8, hnsSha, NuzlockeStore(temp.newFolder("replace${runs++}"), ops)).also {
                it.flags = wildFlags
                assertTrue(it.stored(hnsSha).isEmpty())
            }

        /** Saves through a store of its own, which may have to wait for the paused writer. */
        fun replaceDuring(pause: Pause, game: LiveGame) {
            val saved = AtomicReference<Boolean>()
            val other = thread { saved.set(NuzlockeStore(File(game.store.directory, ".")).save(hnsSha, replacement)) }
            while (other.isAlive && other.state != Thread.State.BLOCKED) Thread.sleep(1L)
            pause.release()
            other.join()
            assertEquals(true, saved.get())
        }

        fun assertReplaced(name: String, game: LiveGame) {
            assertEquals(name, emptyMap<String, EncounterOutcome>(), game.stored(hnsSha))
            assertEquals(name, replacement, game.store.load(hnsSha))
        }

        // Right after the encounter was renamed into place, by another store or by anything else.
        for (throughStore in listOf(true, false)) {
            val ops = HookedFileOps()
            val game = started(ops)
            val renamed = Pause().also(ops.afterRename::set)
            game.enterBattle(zubat)
            renamed.awaitReached()
            assertEquals(met, game.store.load(hnsSha).encounters.values.associate { it.speciesName to it.outcome })
            if (throughStore) {
                replaceDuring(renamed, game)
            } else {
                game.store.fileForRom(hnsSha)!!.writeText(game.store.encode(replacement))
                renamed.release()
            }
            game.vm.close()
            assertReplaced("after the rename, through a store: $throughStore", game)
        }

        // While the teardown has checked the file but not replaced it yet.
        val ops = HookedFileOps()
        val game = started(ops)
        game.enterBattle(zubat)
        assertEquals(met, game.stored(hnsSha))
        val checked = Pause().also(ops.beforeRename::set)
        game.vm.close()
        checked.awaitReached()
        replaceDuring(checked, game)
        assertReplaced("between check and rename", game)
    }

    @Test(timeout = 60_000L)
    fun reopeningARunStartsFromTheFileOnceTheEncounterWasRenamedIntoPlace() {
        for (replaceOnDisk in listOf(true, false)) {
            val name = "replaced on disk: $replaceOnDisk"
            val ops = HookedFileOps()
            val store = NuzlockeStore(temp.newFolder("renamed${runs++}"), ops)
            val older = LiveGame(8, hnsSha, store)
            older.flags = wildFlags
            assertTrue(older.stored(hnsSha).isEmpty())
            val renamed = Pause().also(ops.afterRename::set)
            older.enterBattle(zubat)
            renamed.awaitReached()
            if (replaceOnDisk) {
                store.fileForRom(hnsSha)!!.writeText(store.encode(NuzlockeRunState(hnsSha, enabled = true)))
            }

            older.vm.close()
            val newer = LiveGame(8, hnsSha, store)
            newer.vm.setNuzlockeLevelCap(30)
            renamed.release()
            val expected = if (replaceOnDisk) emptyMap() else mapOf("Zubat" to EncounterOutcome.PENDING)
            assertEquals(name, expected, newer.stored(hnsSha))
            assertEquals(name, expected, newer.ledger())
            assertEquals(name, 30, store.load(hnsSha).levelCap)
        }
    }

    /** Keeps the writer of [store] busy with another ROM until the result is released. */
    private fun blockWriter(store: NuzlockeStore, ops: HookedFileOps): Pause {
        val busy = Pause().also(ops.beforeRename::set)
        assertNotNull(NuzlockeWriteQueue.sharedFor(store).enqueueLatest(store, sha, NuzlockeRunState(sha)))
        busy.awaitReached()
        return busy
    }

    /** Opens [existing] and fails to save its first encounter, after [changeFile] was done to its file. */
    private fun failedFirstWrite(ops: HookedFileOps, existing: NuzlockeRunState, changeFile: (File) -> Unit): LiveGame {
        val store = NuzlockeStore(temp.newFolder("failed${runs++}"), ops)
        assertTrue(store.save(hnsSha, existing))
        val game = LiveGame(8, hnsSha, store)
        game.flags = wildFlags

        // The encounter is the first write of this run, and waits behind another ROM.
        val busy = blockWriter(store, ops)
        game.enterBattle(zubat)
        changeFile(store.fileForRom(hnsSha)!!)
        ops.beforeRename.set(Pause(IOException("disk full")).also { it.release() })
        busy.release()
        assertTrue(game.vm.awaitNuzlockePersistence())
        assertEquals("disk full", game.vm.nuzlockePersistenceError.value)
        return game
    }

    @Test(timeout = 60_000L)
    fun aFailedFirstWriteNeverMakesAForeignRunTheOneToTearDown() {
        val existing = NuzlockeRunState(hnsSha, enabled = true, levelCap = 20)
        val replacement = existing.copy(levelCap = 42)
        for (replaceOnDisk in listOf(true, false)) {
            val name = "replaced on disk: $replaceOnDisk"
            val game = failedFirstWrite(HookedFileOps(), existing) {
                if (replaceOnDisk) it.writeText(NuzlockeStore(it.parentFile!!).encode(replacement))
            }
            val store = game.store
            assertEquals(name, if (replaceOnDisk) replacement else existing, store.load(hnsSha))

            game.vm.close()
            assertTrue(game.vm.awaitNuzlockePersistence())
            val reopened = LiveGame(8, hnsSha, store)
            if (replaceOnDisk) {
                assertEquals(name, replacement, store.load(hnsSha))
                assertEquals(name, replacement, reopened.vm.nuzlockeState.value)
                // The encounter was never saved, and nothing was saved since.
                assertEquals(name, "disk full", game.vm.nuzlockePersistenceError.value)
                assertEquals(name, "disk full", reopened.vm.nuzlockePersistenceError.value)
            } else {
                // Still the run this session opened, so closing it makes up for the failed write.
                assertEquals(name, mapOf("Zubat" to EncounterOutcome.PENDING), reopened.stored(hnsSha))
                assertNull(name, reopened.vm.nuzlockePersistenceError.value)
            }
        }
    }

    private val replaceFile = { file: File ->
        file.writeText(NuzlockeStore(file.parentFile!!).encode(NuzlockeRunState(hnsSha, enabled = true, levelCap = 42)))
    }

    /**
     * Opens a run again whose first encounter could not be saved, with its teardown either still queued
     * or, if [teardownCompletes], already dropped because its file is no longer the one it came from.
     */
    private fun reopenAfterFailedWrite(
        name: String,
        changeFile: (File) -> Unit,
        queuedCap: Int? = null,
        teardownCompletes: Boolean = false,
        expectedCap: Int,
        keepsEncounter: Boolean
    ) {
        val ops = HookedFileOps()
        val game = failedFirstWrite(ops, NuzlockeRunState(hnsSha, enabled = true, levelCap = 20), changeFile)
        val store = game.store
        val expected = if (keepsEncounter) mapOf("Zubat" to EncounterOutcome.PENDING) else emptyMap()

        val busy = if (teardownCompletes) {
            val before = store.readBytes(hnsSha)
            game.vm.close()
            assertTrue(name, game.vm.awaitNuzlockePersistence())
            assertArrayEquals(name, before, store.readBytes(hnsSha))
            blockWriter(store, ops)
        } else {
            // Never gets to check the file.
            blockWriter(store, ops).also {
                queuedCap?.let(game.vm::setNuzlockeLevelCap)
                game.vm.close()
            }
        }
        val reopened = LiveGame(8, hnsSha, store)
        assertEquals(name, expected, reopened.ledger())
        assertEquals(name, expectedCap, reopened.vm.nuzlockeState.value!!.levelCap)
        assertEquals(name, "disk full", reopened.vm.nuzlockePersistenceError.value)
        reopened.vm.setNuzlockeDupesClause(false)
        assertEquals(name, "disk full", reopened.vm.nuzlockePersistenceError.value)

        // Only an unreadable file is in the way of the next save.
        store.fileForRom(hnsSha)!!.let { if (it.isDirectory) assertTrue(it.delete()) }
        busy.release()
        assertEquals(name, expected, reopened.stored(hnsSha))
        val saved = store.load(hnsSha)
        assertEquals(name, expectedCap, saved.levelCap)
        assertFalse(name, saved.dupesClause)
        assertNull(name, reopened.vm.nuzlockePersistenceError.value)
    }

    @Test(timeout = 60_000L)
    fun aDroppedTeardownLeavesAReplacedRunInPlace() = reopenAfterFailedWrite(
        "replaced", replaceFile, teardownCompletes = true, expectedCap = 42, keepsEncounter = false
    )

    @Test(timeout = 60_000L)
    fun aDroppedTeardownKeepsUnsavedProgressWhenTheFileIsMissing() = reopenAfterFailedWrite(
        "missing", { assertTrue(it.delete()) }, teardownCompletes = true, expectedCap = 20, keepsEncounter = true
    )

    @Test(timeout = 60_000L)
    fun aDroppedTeardownKeepsUnsavedProgressWhenTheFileIsCorrupt() = reopenAfterFailedWrite(
        "corrupt", { it.writeText("{") }, teardownCompletes = true, expectedCap = 20, keepsEncounter = true
    )

    @Test(timeout = 60_000L)
    fun reopeningARunAfterAFailedWriteStartsFromAnotherRunFoundOnDisk() {
        reopenAfterFailedWrite("replaced", replaceFile, expectedCap = 42, keepsEncounter = false)
        // Nothing shows that another run took its place, so the unsaved progress stays.
        reopenAfterFailedWrite("unchanged", {}, expectedCap = 20, keepsEncounter = true)
        reopenAfterFailedWrite("missing", { assertTrue(it.delete()) }, expectedCap = 20, keepsEncounter = true)
        reopenAfterFailedWrite("corrupt", { it.writeText("{") }, expectedCap = 20, keepsEncounter = true)
        reopenAfterFailedWrite("unreadable", { assertTrue(it.delete() && it.mkdir()) }, expectedCap = 20, keepsEncounter = true)
        // Changed again since the failure: that write has not failed and is still to be made.
        reopenAfterFailedWrite("queued again", replaceFile, queuedCap = 25, expectedCap = 25, keepsEncounter = true)
    }

    @Test(timeout = 60_000L)
    fun switchingBackToAReplacedRunCancelsItsQueuedTeardown() {
        val ops = HookedFileOps()
        val store = NuzlockeStore(temp.newFolder("back${runs++}"), ops)
        val game = LiveGame(8, hnsSha, store)
        game.flags = wildFlags
        game.enterBattle(zubat)
        assertEquals(mapOf("Zubat" to EncounterOutcome.MET), game.stored(hnsSha))
        val replacement = NuzlockeRunState(hnsSha, enabled = true, levelCap = 42)
        store.fileForRom(hnsSha)!!.writeText(store.encode(replacement))

        val busy = Pause().also(ops.beforeRename::set)
        assertNotNull(NuzlockeWriteQueue.sharedFor(store).enqueueLatest(store, sha, NuzlockeRunState(sha)))
        busy.awaitReached()
        game.vm.setRomIdentity(RomIdentity("b".repeat(64), "Other"))
        game.vm.setRomIdentity(RomIdentity(hnsSha, "Back"))
        assertEquals(replacement, game.vm.nuzlockeState.value)
        busy.release()
        assertTrue(game.stored(hnsSha).isEmpty())
        assertEquals(replacement, store.load(hnsSha))
    }

    @Test
    fun anEncounterWhoseProcessWasKilledIsPendingOnceLoaded() {
        val killed = LiveGame(8, hnsSha)
        killed.flags = wildFlags
        killed.enterBattle(zubat)
        assertEquals(mapOf("Zubat" to EncounterOutcome.MET), killed.stored(hnsSha))
        assertEquals(mapOf("Zubat" to EncounterOutcome.PENDING), LiveGame(8, hnsSha, killed.store).ledger())
    }

    @Test
    fun stagesRaisedWhileTheFormatWasUnknownBelongToTheNewFoe() {
        val game = LiveGame(8, hnsSha)
        val geodude = partyMon(74)
        game.enterBattle(zubat, geodude)
        fun poll(attack: Int) {
            game.stages = intArrayOf(attack, 0, 0, 0, 0, 0, 0)
            game.tick()
        }
        poll(2)
        // The foe is replaced on a poll that cannot verify a single battle, so it has no stages.
        game.flags = null
        game.foeSlot = 1
        poll(0)
        game.flags = trainerFlags
        for (attack in listOf(2, 2, 1)) poll(attack)
        assertEquals(
            listOf(0 to 2, 2 to 1),
            game.battles().single().events.filterIsInstance<StatStageChanged>()
                .filter { it.side == ChronicleSide.FOE && it.species == "Geodude" }.map { it.oldStage to it.newStage }
        )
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

    /**
     * Stops polling while [reader] is blocked in the middle of a poll. Stopping must return before the
     * reader does, and what that poll read must never show up.
     */
    private fun stopWhileBlockedIn(reader: String, gameId: Int, romSha: String, tab: CompanionTab): LiveGame {
        val game = LiveGame(gameId, romSha)
        game.flags = wildFlags
        game.vm.selectTab(tab)
        game.enterBattle(zubat)
        game.party = null
        game.tick()
        val before = game.report()
        val partyBefore = game.vm.playerParty.value
        val locationBefore = game.vm.playerLocation.value
        assertEquals(emptyList<ChronicleSquadMember>(), before.squad)

        // The blocked poll would restore the squad, record a loss and end both battle and encounter.
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pollThread = AtomicReference<Thread>()
        val polls = AtomicInteger()
        // Whether the reader was released (true) or gave up waiting (false); null while it is blocked.
        // Recorded here because the poll loop swallows whatever a reader throws.
        val released = AtomicReference<Boolean?>()
        game.party = arrayOf(sparky.copy(currentHp = 0), zubat.copy(pid = 9L))
        game.enemies = null
        game.presence = 0
        game.location = PlayerLocation(0, 17, 0, 5, 5, 5, 5, 0, 0, isIndoors = false, isValid = true)
        game.onRead = { name ->
            if (name == "party") {
                polls.incrementAndGet()
                pollThread.set(Thread.currentThread())
            }
            // Selecting a tab also reads it once on another thread; only the poll is to be blocked.
            if (name == reader && Thread.currentThread() == pollThread.get() && reading.count > 0) {
                reading.countDown()
                released.set(release.await(20, TimeUnit.SECONDS))
            }
        }
        try {
            game.vm.startPolling(intervalMs = 1L)
            assertTrue("$reader is read", reading.await(10, TimeUnit.SECONDS))
            val startedNs = System.nanoTime()
            game.vm.stopPolling()
            val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)
            assertNull("$reader must still be blocked when stopPolling returns", released.get())
            assertTrue("$reader: stopping took $tookMs ms", tookMs < 5_000L)
        } finally {
            release.countDown()
        }
        game.awaitPollEnd()

        assertEquals("$reader resumed because it was released", true, released.get())
        assertNotEquals(Thread.currentThread(), pollThread.get())
        assertEquals("$reader: the stopped loop does not poll again", 1, polls.get())
        assertEquals(reader, partyBefore, game.vm.playerParty.value)
        assertEquals(reader, locationBefore, game.vm.playerLocation.value)
        assertEquals(reader, BattlePresence.OBSERVED, game.vm.battlePresence.value)
        assertTrue(reader, game.vm.isInBattle.value)
        assertEquals(reader, before, game.report())
        for (text in game.exports()) assertFalse(text, text.contains("Sparky"))
        return game
    }

    @Test
    fun aPollStillReadingWhenPollingStopsPublishesNothing() {
        val game = stopWhileBlockedIn("party", 8, hnsSha, CompanionTab.PARTY)
        // Polling can be resumed, and only then is the party current again.
        game.onRead = {}
        game.tick()
        assertEquals(2, game.report().squad.size + game.report().fallen.size)
    }

    @Test
    fun stoppingNeverWaitsForAnySecondaryReader() {
        val hnsReaders = listOf(
            "enemyParty", "presence", "activePlayer", "activeEnemy", "stages", "uiState", "battleType",
            "location", "challenge", "battlers", "battlerState", "pokedex", "card", "bag"
        )
        for (reader in hnsReaders) stopWhileBlockedIn(reader, 8, hnsSha, CompanionTab.BAG)
        stopWhileBlockedIn("liveBattler", 3, "b".repeat(64), CompanionTab.PARTY)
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
