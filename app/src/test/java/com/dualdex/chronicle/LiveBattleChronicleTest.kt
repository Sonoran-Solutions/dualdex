package com.dualdex.chronicle

import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.ActiveEnemyState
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
            inBattle = true, outOfBattleConfirmed = false, party = party, enemyParty = foes,
            playerSlots = playerSlots, foeSlots = foeSlots, playerStages = playerStages, foeStages = foeStages,
            battleKind = kind, uiState = ui
        )
    )

    private fun overworld(party: List<ParsedPokemon>?) = feed.onTick(
        LiveBattleObservation(
            inBattle = false, outOfBattleConfirmed = true, party = party, enemyParty = null,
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
    private var runs = 0

    private inner class LiveGame(gameId: Int, romSha: String) {
        var party: Array<ParsedPokemon>? = arrayOf(sparky)
        var enemies: Array<ParsedPokemon>? = null
        var presence = 0
        var foeSlot = 0
        var location: PlayerLocation? = PlayerLocation(0, 16, 0, 5, 5, 5, 5, 0, 0, isIndoors = false, isValid = true)
        var stages = IntArray(7)
        var battlers: List<HnsBattlerRuntimeState> = emptyList()

        private val core = object : LibretroCoreCoordinator(object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun loadState(statePath: String) = true
            override fun loadSaveRam(savePath: String) = true
        }) {
            override fun readPartyFromCore(gameId: Int) = party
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
                0x020000AC -> byteArrayOf(trainerFlags.toByte(), 0, 0, 0)
                0x020000B0 -> byteArrayOf(2)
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

        fun leaveBattle() {
            enemies = null
            presence = 0
            tick(2)
        }

        fun report() = vm.chronicleSource()!!.report(isChampion = false)
        fun battles() = report().battles
    }

    @Test
    fun exportsAreIdenticalWhateverTheFoeHasInReserve() {
        val reserves = (1..5).map { partyMon(74, pid = 100L + it) }
        fun exports(gameId: Int, romSha: String, bench: List<ParsedPokemon>): Pair<ChronicleBattleKind, List<String>> {
            val game = LiveGame(gameId, romSha)
            game.enterBattle(zubat, *bench.toTypedArray())
            game.enterBattle(zubat.copy(currentHp = 5), *bench.toTypedArray())
            game.leaveBattle()
            val report = game.report()
            return report.battles.single().start.kind to ChronicleExportFormat.values().map { ChronicleExporter.export(report, it) }
        }
        val games = listOf(
            Triple(8, hnsSha, ChronicleBattleKind.TRAINER), // verified battle-type flags
            Triple(3, "b".repeat(64), ChronicleBattleKind.UNKNOWN) // no verified way to tell
        )
        for ((gameId, romSha, kind) in games) {
            val alone = exports(gameId, romSha, emptyList())
            assertEquals(kind, alone.first)
            for (size in 1..5) assertEquals("game $gameId, $size reserves", alone, exports(gameId, romSha, reserves.take(size)))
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
}
