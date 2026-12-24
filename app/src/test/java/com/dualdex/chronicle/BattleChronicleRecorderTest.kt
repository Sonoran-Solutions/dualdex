package com.dualdex.chronicle

import com.dualdex.battle.BattlePresence
import com.dualdex.chronicle.BattleChronicleEvent.BattleEnded
import com.dualdex.chronicle.BattleChronicleEvent.BattleStarted
import com.dualdex.chronicle.BattleChronicleEvent.DamageDelta
import com.dualdex.chronicle.BattleChronicleEvent.FaintEvent
import com.dualdex.chronicle.BattleChronicleEvent.FieldConditionChanged
import com.dualdex.chronicle.BattleChronicleEvent.StatStageChanged
import com.dualdex.chronicle.BattleChronicleEvent.StatusChanged
import com.dualdex.chronicle.BattleChronicleEvent.SwitchEvent
import com.dualdex.nuzlocke.NuzlockeBattleKind
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.state.BattleCombatantSnapshot
import com.dualdex.state.BattleStatStages
import com.dualdex.state.ProvenancedValue
import com.dualdex.state.SnapshotInvalidationReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleChronicleRecorderTest {
    private val player = ChronicleSide.PLAYER
    private val foe = ChronicleSide.FOE
    private val recorder = BattleChronicleRecorder()

    private fun context(
        turn: Int? = null,
        kind: NuzlockeBattleKind = NuzlockeBattleKind.TRAINER_SINGLE,
        area: String? = "Route 101"
    ) = BattleObservationContext(battleKind = kind, areaName = area, turnNumber = turn)

    private fun exit(sequence: Long, reason: SnapshotInvalidationReason = SnapshotInvalidationReason.BATTLE_EXIT) =
        battleSnapshot(sequence - 1).invalidated(reason, nextSequence = sequence, atTimestampMs = 1_000L * sequence)

    private fun only() = recorder.log().battles.single()

    @Test
    fun recordsAMultiTurnTrainerBattleInOrder() {
        recorder.observe(battleSnapshot(1), context(turn = 1))
        // Turn 1: the foe is hit, the player is paralysed, rain starts.
        recorder.observe(
            battleSnapshot(
                2, player = listOf(battler("Pikachu", status = "Paralysis")),
                foe = listOf(battler("Zubat", hp = 10)), weather = "Rain"
            ),
            context(turn = 1)
        )
        // Turn 2: the foe faints and is replaced; the player gets +2 Speed; terrain and Trick Room start.
        recorder.observe(
            battleSnapshot(
                3, player = listOf(battler("Pikachu", status = "Paralysis", stages = BattleStatStages(spe = 2))),
                foe = listOf(battler("Zubat", hp = 0)), weather = "Rain", terrain = "Electric Terrain", trickRoom = true
            ),
            context(turn = 2)
        )
        recorder.observe(
            battleSnapshot(
                4, player = listOf(battler("Pikachu", status = "Paralysis", stages = BattleStatStages(spe = 2))),
                foe = listOf(battler("Geodude", level = 12)), weather = "Rain", terrain = "Electric Terrain", trickRoom = true
            ),
            context(turn = 2)
        )
        // Turn 3: the player switches, then the last foe faints.
        recorder.observe(
            battleSnapshot(
                5, player = listOf(battler("Mudkip", level = 11)), foe = listOf(battler("Geodude", level = 12, hp = 0)),
                weather = "Rain", terrain = "Electric Terrain", trickRoom = true
            ),
            context(turn = 3)
        )
        recorder.observe(exit(6))

        val battle = only()
        assertEquals(
            listOf(
                BattleStarted(
                    1, ChronicleBattleKind.TRAINER, "Route 101",
                    listOf(ChronicleBattler("Pikachu", 10)), listOf(ChronicleBattler("Zubat", 10)), "None", "None"
                ),
                StatusChanged(1, player, "Pikachu", "None", "Paralysis"),
                DamageDelta(1, foe, "Zubat", 100, 25, 100, -75, false),
                FieldConditionChanged(1, ChronicleFieldCondition.WEATHER, "None", "Rain"),
                StatStageChanged(2, player, "Pikachu", ChronicleStat.SPEED, 0, 2),
                DamageDelta(2, foe, "Zubat", 25, 0, 100, -25, true),
                FaintEvent(2, foe, "Zubat", 10),
                FieldConditionChanged(2, ChronicleFieldCondition.TERRAIN, "None", "Electric Terrain"),
                FieldConditionChanged(2, ChronicleFieldCondition.TRICK_ROOM, "None", "Active"),
                SwitchEvent(2, foe, ChronicleBattler("Zubat", 10), ChronicleBattler("Geodude", 12)),
                SwitchEvent(3, player, ChronicleBattler("Pikachu", 10), ChronicleBattler("Mudkip", 11)),
                DamageDelta(3, foe, "Geodude", 100, 0, 100, -100, true),
                FaintEvent(3, foe, "Geodude", 12),
                BattleEnded(ChronicleBattleOutcome.VICTORY, 3)
            ),
            battle.events
        )
        assertEquals(ChronicleBattleOutcome.VICTORY, battle.outcome)
        assertEquals(3, battle.totalTurns)
        assertEquals(6_000L, battle.endedAtMs)
    }

    @Test
    fun duplicateStaleAndUnchangedSnapshotsProduceNoEvents() {
        val hit = battleSnapshot(2, foe = listOf(battler("Zubat", hp = 20)))
        assertTrue(recorder.observe(battleSnapshot(1)))
        assertTrue(recorder.observe(hit))
        val before = recorder.log()

        assertFalse(recorder.observe(hit))
        assertFalse(recorder.observe(battleSnapshot(1)))
        // Same state on a newer frame is accepted, but nothing happened.
        assertTrue(recorder.observe(battleSnapshot(3, foe = listOf(battler("Zubat", hp = 20)))))
        assertEquals(before, recorder.log())
        assertEquals(2, only().events.size)
    }

    @Test
    fun interruptingReasonsCloseTheBattleAndKeepHistory() {
        for (reason in listOf(
            SnapshotInvalidationReason.ROM_RESET,
            SnapshotInvalidationReason.TITLE_TRANSITION,
            SnapshotInvalidationReason.PROVIDER_DISCONNECT
        )) {
            val recorder = BattleChronicleRecorder()
            recorder.observe(battleSnapshot(1, foe = listOf(battler("Zubat", hp = 5))))
            recorder.observe(battleSnapshot(2, foe = listOf(battler("Zubat", hp = 0))))
            recorder.observe(exit(3))
            recorder.observe(battleSnapshot(4))
            recorder.observe(exit(5, reason))
            // Repeating the invalidation must not add a second ending.
            recorder.invalidate(reason, 9_000L)

            val battles = recorder.log().battles
            assertEquals("$reason", listOf(1, 2), battles.map { it.battleNumber })
            assertEquals(
                "$reason",
                listOf(ChronicleBattleOutcome.VICTORY, ChronicleBattleOutcome.INTERRUPTED), battles.map { it.outcome }
            )
            assertEquals("$reason", 1, battles[1].events.count { it is BattleEnded })
        }
    }

    @Test
    fun clearAndSessionSwitchStartAFreshChronicle() {
        for (reason in listOf(SnapshotInvalidationReason.MANUAL_CLEAR, SnapshotInvalidationReason.SESSION_SWITCH)) {
            val recorder = BattleChronicleRecorder()
            recorder.observe(battleSnapshot(1))
            recorder.observe(exit(2))
            recorder.observe(battleSnapshot(3))
            recorder.observe(exit(4, reason))
            assertEquals("$reason", BattleChronicleLog(), recorder.log())

            recorder.observe(battleSnapshot(5, session = "s2"))
            assertEquals("$reason", 1, recorder.log().battles.single().battleNumber)
        }
    }

    @Test
    fun aNewSessionInterruptsTheOldBattleAndItsLateFramesAreIgnored() {
        recorder.observe(battleSnapshot(1))
        recorder.observe(battleSnapshot(1, foe = listOf(battler("Abra")), session = "s2"))
        assertFalse(recorder.observe(battleSnapshot(9, foe = listOf(battler("Zubat", hp = 1)))))

        val battles = recorder.log().battles
        assertEquals(listOf(ChronicleBattleOutcome.INTERRUPTED, null), battles.map { it.outcome })
        assertEquals(listOf("Zubat", "Abra"), battles.map { it.start.foeLeads.single().species })
        assertEquals(1, battles[1].events.size)
    }

    @Test
    fun battlesAndEventsAreBoundedOldestFirstWithCounters() {
        var sequence = 0L
        repeat(MAX_BATTLES + 7) {
            recorder.observe(battleSnapshot(++sequence))
            recorder.observe(exit(++sequence))
        }
        val log = recorder.log()
        assertEquals(MAX_BATTLES, log.battles.size)
        assertEquals(7, log.truncatedBattlesCount)
        assertEquals((8..MAX_BATTLES + 7).toList(), log.battles.map { it.battleNumber })

        // 250 HP changes + start + end = 252 events, 52 over the bound.
        recorder.observe(battleSnapshot(++sequence, player = listOf(battler("Pikachu", hp = 300, maxHp = 300))))
        repeat(250) {
            recorder.observe(battleSnapshot(++sequence, player = listOf(battler("Pikachu", hp = 299 - it, maxHp = 300))))
        }
        recorder.observe(exit(++sequence))
        val battle = recorder.log().battles.last()
        assertEquals(MAX_EVENTS_PER_BATTLE, battle.events.size)
        assertEquals(52, battle.truncatedEventsCount)
        assertTrue(battle.events.first() is BattleStarted)
        assertEquals(248, (battle.events[1] as DamageDelta).hpBefore)
        assertTrue(battle.events.last() is BattleEnded)
        assertEquals(8, recorder.log().truncatedBattlesCount)
    }

    @Test
    fun outcomesFollowTheObservedStateUnlessTheProducerKnowsBetter() {
        fun outcome(
            playerHp: Int, foeHp: Int, kind: NuzlockeBattleKind, known: ChronicleBattleOutcome? = null
        ): ChronicleBattleOutcome? {
            val recorder = BattleChronicleRecorder()
            recorder.observe(battleSnapshot(1), context(kind = kind))
            recorder.observe(
                battleSnapshot(2, listOf(battler("Pikachu", hp = playerHp)), listOf(battler("Zubat", hp = foeHp))),
                context(kind = kind)
            )
            recorder.observe(exit(3), context(kind = kind).copy(outcome = known))
            return recorder.log().battles.single().outcome
        }
        val wild = NuzlockeBattleKind.WILD_SINGLE
        val trainer = NuzlockeBattleKind.TRAINER_SINGLE
        assertEquals(ChronicleBattleOutcome.VICTORY, outcome(40, 0, trainer))
        assertEquals(ChronicleBattleOutcome.DEFEAT, outcome(0, 40, trainer))
        assertEquals(ChronicleBattleOutcome.FLED, outcome(40, 40, wild))
        assertEquals(ChronicleBattleOutcome.CAUGHT, outcome(40, 5, wild, ChronicleBattleOutcome.CAUGHT))
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, outcome(40, 40, trainer))
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, outcome(40, 40, NuzlockeBattleKind.UNKNOWN))
    }

    @Test
    fun levelUpsAndMaxHpChangesAreNotDamageOrSwitches() {
        recorder.observe(battleSnapshot(1, player = listOf(battler("Pikachu", level = 10, hp = 20, maxHp = 40))))
        recorder.observe(battleSnapshot(2, player = listOf(battler("Pikachu", level = 11, hp = 23, maxHp = 43))))
        assertEquals(1, only().events.size)
        recorder.observe(battleSnapshot(3, player = listOf(battler("Pikachu", level = 11, hp = 43, maxHp = 43))))
        assertEquals(DamageDelta(null, player, "Pikachu", 23, 43, 43, 47, false), only().events.last())
    }

    @Test
    fun slotKeysTellSameSpeciesBattlersApart() {
        val first = context().copy(foeSlotKeys = listOf(0))
        recorder.observe(battleSnapshot(1), first)
        recorder.observe(battleSnapshot(2, foe = listOf(battler("Zubat", hp = 0))), first)
        recorder.observe(battleSnapshot(3), context().copy(foeSlotKeys = listOf(1)))
        assertEquals(
            SwitchEvent(null, foe, ChronicleBattler("Zubat", 10), ChronicleBattler("Zubat", 10)), only().events.last()
        )
    }

    @Test
    fun stagesLeftOverFromTheSwitchedOutBattlerAreNotBlamedOnTheNewOne() {
        val boosted = BattleStatStages(atk = 3)
        recorder.observe(battleSnapshot(1, player = listOf(battler("Pikachu", stages = boosted))))
        recorder.observe(battleSnapshot(2, player = listOf(battler("Mudkip", stages = boosted))))
        recorder.observe(battleSnapshot(3, player = listOf(battler("Mudkip"))))
        recorder.observe(battleSnapshot(4, player = listOf(battler("Mudkip", stages = BattleStatStages(def = -1)))))
        assertEquals(
            listOf(
                StatStageChanged(null, player, "Pikachu", ChronicleStat.ATTACK, 0, 3),
                StatStageChanged(null, player, "Mudkip", ChronicleStat.DEFENSE, 0, -1)
            ),
            only().events.filterIsInstance<StatStageChanged>()
        )
    }

    @Test
    fun stagesRaisedAfterAnUnreadableSwitchAreTheNewBattlersOwn() {
        val boosted = BattleStatStages(atk = 2)
        fun play(vararg afterSwitch: BattleStatStages?): List<BattleChronicleEvent> {
            val recorder = BattleChronicleRecorder()
            recorder.observe(battleSnapshot(1, player = listOf(battler("Pikachu", stages = boosted))))
            for ((index, stages) in afterSwitch.withIndex()) {
                recorder.observe(battleSnapshot(2L + index, player = listOf(battler("Mudkip", stages = stages))))
            }
            val events = recorder.log().battles.single().events
            assertEquals(1, events.count { it is SwitchEvent })
            return events.filterIsInstance<StatStageChanged>().filter { it.species == "Mudkip" }
        }
        fun attack(from: Int, to: Int) = StatStageChanged(null, player, "Mudkip", ChronicleStat.ATTACK, from, to)
        val lowered = BattleStatStages(atk = 1)

        // `null`: the stages could not be read on the poll that saw the switch.
        assertEquals(listOf(attack(0, 2), attack(2, 1)), play(null, boosted, boosted, lowered))
        assertEquals(listOf(attack(0, 2), attack(2, 1)), play(null, boosted, null, boosted, lowered))
        // A single leftover reading is still not blamed on the new battler, whenever it is made.
        assertEquals(emptyList<BattleChronicleEvent>(), play(boosted, BattleStatStages()))
        assertEquals(emptyList<BattleChronicleEvent>(), play(null, boosted, BattleStatStages()))
        assertEquals(listOf(attack(0, 1)), play(null, lowered))
    }

    @Test
    fun doublesTrackBothPositionsOfEachSide() {
        fun pair(a: BattleCombatantSnapshot, b: BattleCombatantSnapshot) = listOf(a, b)
        recorder.observe(
            battleSnapshot(
                1, pair(battler("Pikachu"), battler("Mudkip", slot = 1)),
                pair(battler("Zubat"), battler("Geodude", slot = 1)), format = "Doubles"
            )
        )
        recorder.observe(
            battleSnapshot(
                2, pair(battler("Pikachu"), battler("Mudkip", hp = 0, slot = 1)),
                pair(battler("Zubat"), battler("Geodude", hp = 20, slot = 1)), format = "Doubles"
            )
        )
        val battle = only()
        assertEquals(ChronicleBattleKind.DOUBLES, battle.start.kind)
        assertEquals(listOf("Zubat", "Geodude"), battle.start.foeLeads.map { it.species })
        assertEquals(listOf("Mudkip", "Geodude"), battle.events.filterIsInstance<DamageDelta>().map { it.species })
        // One fallen partner is not a defeat.
        recorder.observe(exit(3))
        assertEquals(ChronicleBattleOutcome.INTERRUPTED, only().outcome)
    }

    @Test
    fun battleKindAndAreaAreFilledInOnceReadable() {
        recorder.observe(battleSnapshot(1), context(kind = NuzlockeBattleKind.UNKNOWN, area = null))
        recorder.observe(battleSnapshot(2), context(kind = NuzlockeBattleKind.WILD_SINGLE, area = "Route\n102\u202E"))
        assertEquals(ChronicleBattleKind.WILD, only().start.kind)
        assertEquals("Route 102", only().start.areaName)
        assertEquals(1, only().events.size)
    }

    @Test
    fun onlyObservedValuesAreRecorded() {
        val guess = battler("Zubat").copy(species = ProvenancedValue.inferred("Mewtwo"))
        recorder.observe(battleSnapshot(1, foe = listOf(guess)))
        assertTrue(recorder.log().battles.isEmpty())

        recorder.observe(battleSnapshot(2))
        val staleHp = battler("Zubat").copy(currentHp = ProvenancedValue.stale(1))
        recorder.observe(battleSnapshot(3, foe = listOf(staleHp), weather = null, terrain = null, trickRoom = null))
        assertEquals(1, only().events.size)
    }

    @Test
    fun hiddenOpponentDataNeverReachesEventsOrExports() {
        val secrets = listOf(
            "Explosion", "Choice Band", "Levitate", "Salamence", "Metagross", // moves, item, ability, bench
            "SECRETOT", "Adamant", "47113", "51729", "3390156873", "2882343476"
        )
        fun spoilery(hp: Int) = battler("Zubat", hp = hp, maxHp = 173).copy(
            heldItem = sure("Choice Band"),
            ability = sure("Levitate"),
            moves = listOf(sure("Explosion"))
        )
        val bench = listOf(battler("Salamence", level = 55, slot = 1), battler("Metagross", level = 57, slot = 2))
        recorder.observe(battleSnapshot(1, foe = listOf(spoilery(173)) + bench), context(turn = 1))
        recorder.observe(battleSnapshot(2, foe = listOf(spoilery(113)) + bench), context(turn = 1))
        recorder.observe(exit(3))

        // Exact foe HP reveals the HP IV/EVs, so only the bar percentage is kept.
        assertEquals(DamageDelta(1, foe, "Zubat", 100, 65, 100, -35, false), only().events[1])

        val report = NuzlockeChronicleBuilder.build(
            run = NuzlockeRunState("a".repeat(64), enabled = true),
            party = listOf(partyMon(25, pid = 2_882_343_476L, nickname = "Sparky")),
            battleLog = recorder.log(),
            speciesName = { "Pikachu" }
        )
        val outputs = listOf(
            recorder.log().toString(), report.toString(),
            ChronicleExporter.toMarkdown(report), ChronicleExporter.toJson(report)
        )
        for (output in outputs) {
            for (secret in secrets + listOf("173", "113")) assertFalse("leaked $secret", secret in output)
            for (key in listOf("pid", "otId", "\"iv", "\"ev", "nature", "ability", "heldItem", "moves")) {
                assertFalse("leaked key $key", output.contains("$key\"") || output.contains("$key="))
            }
        }
    }

    @Test
    fun liveFeedRecordsKnockoutsTurnsAndOutcomesFromPollTicks() {
        var now = 5_000L
        val feed = LiveBattleChronicleFeed { now++ }
        val names = mapOf(25 to "Pikachu", 41 to "Zubat", 74 to "Geodude", 371 to "Bagon")
        val sha = "a".repeat(64)
        feed.bindRom(sha)
        val lead = partyMon(25, hp = 30, maxHp = 30)
        fun tick(
            ui: com.dualdex.battle.BattleUiState, foeSlot: Int?, vararg foes: com.dualdex.pokemon.ParsedPokemon,
            inBattle: Boolean = true, party: List<com.dualdex.pokemon.ParsedPokemon>? = listOf(lead),
            kind: NuzlockeBattleKind = NuzlockeBattleKind.TRAINER_SINGLE
        ) = feed.onTick(
            LiveBattleObservation(
                inBattle = inBattle, presence = if (inBattle) BattlePresence.OBSERVED else BattlePresence.NOT_OBSERVED,
                party = party, enemyParty = foes.toList(),
                playerSlots = listOf(0), foeSlots = listOf(foeSlot), battleKind = kind, areaName = "Route 101",
                uiState = ui, speciesName = { names.getValue(it) }
            )
        )
        val command = com.dualdex.battle.BattleUiState.COMMAND_MENU
        val running = com.dualdex.battle.BattleUiState.TURN_RUNNING
        val bench = partyMon(371, level = 30)
        val zubat = partyMon(41)
        val geodude = partyMon(74)

        tick(command, null, inBattle = false)
        tick(command, 0, zubat, geodude, bench)
        tick(com.dualdex.battle.BattleUiState.MOVE_MENU, 0, zubat, geodude, bench)
        tick(command, 0, zubat, geodude, bench) // backed out of the move menu: still turn 1
        tick(running, 0, zubat, geodude, bench)
        // The reader withholds a fainted foe's slot; the knockout must still be seen.
        tick(running, null, zubat.copy(currentHp = 0), geodude, bench)
        tick(command, 1, zubat.copy(currentHp = 0), geodude, bench)
        tick(running, null, zubat.copy(currentHp = 0), geodude.copy(currentHp = 0), bench)
        // The party read fails on the first tick after the battle; the ending waits for a good one.
        tick(running, null, inBattle = false, party = null)
        assertNull(feed.log(sha).battles.single().outcome)
        tick(running, null, inBattle = false)

        val battle = feed.log(sha).battles.single()
        assertEquals(
            listOf("Zubat" to 1, "Geodude" to 2),
            battle.events.filterIsInstance<FaintEvent>().map { it.species to it.turn }
        )
        assertEquals(ChronicleBattleOutcome.VICTORY, battle.outcome)
        assertEquals(2, battle.totalTurns)
        assertFalse("an unseen team member leaked", "Bagon" in battle.toString())

        // A wild catch is recognised from the new party member; without one it is an escape.
        val wild = NuzlockeBattleKind.WILD_SINGLE
        tick(command, 0, zubat, kind = wild)
        tick(command, null, inBattle = false, party = listOf(lead, zubat))
        tick(command, 0, zubat.copy(pid = 9L), kind = wild)
        tick(command, null, inBattle = false)
        // With a full party a catch is sent to the PC, so an escape cannot be claimed.
        val full = (1..6).map { lead.copy(pid = it.toLong()) }
        tick(command, 0, zubat, party = full, kind = wild)
        tick(command, null, inBattle = false, party = full)
        assertEquals(
            listOf(ChronicleBattleOutcome.CAUGHT, ChronicleBattleOutcome.FLED, ChronicleBattleOutcome.INTERRUPTED),
            feed.log(sha).battles.drop(1).map { it.outcome }
        )

        // A state load breaks the battle off; the resumed one has no trustworthy turn count.
        tick(command, 0, zubat)
        feed.interrupt(SnapshotInvalidationReason.ROM_RESET)
        tick(command, 0, zubat)
        val resumed = feed.log(sha).battles.takeLast(2)
        assertEquals(listOf(ChronicleBattleOutcome.INTERRUPTED, null), resumed.map { it.outcome })
        assertNull(resumed.last().totalTurns)

        // Another game never sees this log, and binding it starts over.
        assertTrue(feed.log("b".repeat(64)).battles.isEmpty())
        feed.bindRom(null)
        assertEquals(6, feed.log(sha).battles.size)
        feed.bindRom("b".repeat(64))
        feed.bindRom(sha)
        assertTrue(feed.log(sha).battles.isEmpty())
    }
}
