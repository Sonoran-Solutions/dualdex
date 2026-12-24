package com.dualdex.state

import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.ActiveEnemyState
import com.dualdex.battle.StatStages
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.LiveObservationStabilizer
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.pokemon.GbDvs
import com.dualdex.pokemon.GbMoveSlot
import com.dualdex.pokemon.GbStatExp
import com.dualdex.pokemon.Gen1ActiveBattle
import com.dualdex.pokemon.Gen1BattleMon
import com.dualdex.pokemon.Gen1BattleSnapshot
import com.dualdex.pokemon.Gen1GameVariant
import com.dualdex.pokemon.Gen1PartyMon
import com.dualdex.pokemon.Gen1PartySnapshot
import com.dualdex.pokemon.Gen1StatStages
import com.dualdex.pokemon.Gen1Stats
import com.dualdex.pokemon.Gen2BattleSnapshot
import com.dualdex.pokemon.Gen2GameVariant
import com.dualdex.pokemon.Gen2PartyMon
import com.dualdex.pokemon.Gen2PartySnapshot
import com.dualdex.pokemon.Gen2Stats
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.gen12.Gen12GameSystem
import com.dualdex.pokemon.gen12.Gen12JoinConflict
import com.dualdex.pokemon.gen12.Gen12LiveState
import com.dualdex.pokemon.gen12.Gen1DataPack
import com.dualdex.pokemon.gen12.Gen2DataPack
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class VersionedBattleSnapshotWiringTest {
    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)
    private val identityA = RomIdentity(shaA, "Synthetic A")
    private val identityB = RomIdentity(shaB, "Synthetic B")

    private val red = RomHackProfile(
        id = "gb_red", name = "Synthetic Red", baseGame = "Red", gameId = 0, engine = "Gen 1",
        gameDataPackId = Gen1DataPack.id, sha256Hashes = listOf(shaA), isVerified = true,
        memoryLayoutVerified = true, battleStateReadVerified = true
    )
    private val fireRed = RomHackProfile(
        id = "synthetic-fr", name = "Synthetic FireRed", baseGame = "FireRed", gameId = 2,
        sha256Hashes = listOf(shaB), isVerified = true, memoryLayoutVerified = true, battleStateReadVerified = true
    )

    private fun species(name: String) = (1..255).first { Gen1DataPack.getSpeciesByRomSpeciesId(it)?.name == name }
    private val moves = listOf(GbMoveSlot(33, 35, 0)) + List(3) { GbMoveSlot(0, 0, 0) }
    private val dvs = GbDvs(9, 8, 7, 6, 12)

    private fun gen1Mon(name: String = "Pikachu", level: Int = 20) = Gen1PartyMon(
        internalSpecies = species(name), nationalSpecies = 25, level = level, status = 0, type1 = 0, type2 = 0,
        catchRateOrHeldItem = 0, moves = moves, dvs = dvs, hp = 40, maxHp = 50, stats = Gen1Stats(30, 25, 45, 28),
        otId = 1, experience = 8000L, statExp = GbStatExp(1, 2, 3, 4, 5), nickname = "PIKA", otName = "RED"
    )

    private fun battleMon(name: String, level: Int) = Gen1BattleMon(
        internalSpecies = species(name), nationalSpecies = 0, level = level, status = 0, type1 = 0, type2 = 0,
        catchRate = 0, moves = moves, dvs = dvs, hp = 30, maxHp = 50, stats = Gen1Stats(30, 25, 45, 28)
    )

    private fun gen1Battle(playerLevel: Int = 20) = Gen1BattleSnapshot(1, Gen1ActiveBattle(
        partyCount = 1, activePartySlot = 0, badgesMask = 0x03,
        player = battleMon("Pikachu", playerLevel), playerStages = Gen1StatStages(1, 0, 0, 0, 0, 0),
        enemy = battleMon("Gengar", 22), enemyStages = Gen1StatStages(0, 0, -1, 0, 0, 0)
    ))

    private fun gbaMon(species: Int) = ParsedPokemon(
        isValid = true, isEmpty = false, pid = species.toLong(), tid = 1, sid = 2, nickname = "x", otName = "y",
        species = species, heldItem = 0, level = 5, nature = 0, natureName = "Hardy", isShiny = false,
        abilitySlot = 0, isEgg = false, friendship = 0, experience = 0L, hpIv = 0, attackIv = 0, defenseIv = 0,
        speedIv = 0, spAttackIv = 0, spDefenseIv = 0, hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0,
        spAttackEv = 0, spDefenseEv = 0, moves = intArrayOf(33, 0, 0, 0), pp = intArrayOf(35, 0, 0, 0),
        currentHp = 10, maxHp = 20, attack = 1, defense = 1, speed = 1, spAttack = 1, spDefense = 1,
        statusCondition = 0L
    )

    private inner class FakeCore : LibretroCoreCoordinator(object : LibretroCoreBridge {
        override fun loadRom(romPath: String) = true
        override fun loadState(statePath: String) = true
        override fun loadSaveRam(savePath: String) = true
    }) {
        val gbReads = mutableListOf<String>()
        val gbaReads = mutableListOf<String>()
        var gen1Party: Gen1PartySnapshot? = Gen1PartySnapshot(0x03, listOf(gen1Mon()))
        var gen1Battle: Gen1BattleSnapshot? = gen1Battle()
        var gen2Party: Gen2PartySnapshot? = null
        var gbaParty: Array<ParsedPokemon>? = arrayOf(gbaMon(25))
        var gbaEnemyParty: Array<ParsedPokemon>? = arrayOf(gbaMon(150))

        override fun readGen1Party(variant: Gen1GameVariant): Gen1PartySnapshot? {
            gbReads += "party1:$variant"; return gen1Party
        }
        override fun readGen1Battle(variant: Gen1GameVariant): Gen1BattleSnapshot? {
            gbReads += "battle1:$variant"; return gen1Battle
        }
        override fun readGen2Party(variant: Gen2GameVariant): Gen2PartySnapshot? {
            gbReads += "party2:$variant"; return gen2Party
        }
        override fun readGen2Battle(variant: Gen2GameVariant): Gen2BattleSnapshot? {
            gbReads += "battle2:$variant"; return Gen2BattleSnapshot(0, null)
        }
        override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? {
            gbaReads += "party"; return gbaParty
        }
        override fun readEnemyPartyFromCore(gameId: Int): Array<ParsedPokemon>? {
            gbaReads += "enemy"; return gbaEnemyParty
        }
        override fun readBattlePresence(gameId: Int): Int { gbaReads += "presence"; return 1 }
        override fun getActiveBattlerSlot(gameId: Int): Int = 0
        override fun resolveActiveEnemy(gameId: Int) =
            ActiveEnemyResolution(state = ActiveEnemyState.SLOT, partySlot = 0)
        override fun readBattleStatStages(gameId: Int, battlerIndex: Int): IntArray? = IntArray(7)
    }

    private fun session(core: FakeCore, profile: RomHackProfile, identity: RomIdentity): CompanionViewModel {
        bindSyntheticRom(core, identity)
        return CompanionViewModel(coreCoordinator = core).also { vm ->
            var now = 1_000L
            vm.snapshotClock = { now += 100; now }
            vm.setRomSession(RomCompatibility.verified(profile, identity.sha256), identity)
        }
    }

    private fun trust(battle: Boolean = true, layout: Boolean = true) = RuntimeRomTrust(
        matchMethod = ProfileMatchMethod.EXACT_SHA256, detectedSha256 = shaA, activeRomSha256 = shaA,
        profileVerified = true, memoryLayoutVerified = layout, battleStateReadVerified = battle,
        profileSha256Hashes = listOf(shaA)
    )

    // --- view model ----------------------------------------------------------------------------

    @Test
    fun everyTickPublishesOneSnapshotWithARisingSequenceInOneSession() {
        val core = FakeCore()
        val vm = session(core, red, identityA)
        assertNull(vm.battleSnapshot.value)
        val seen = (1..5).map { vm.pollTick(); vm.battleSnapshot.value!! }
        assertEquals(1, seen.map { it.sessionId }.toSet().size)
        assertTrue(seen.zipWithNext().all { (a, b) -> b.sequenceOrFrame > a.sequenceOrFrame })
        assertTrue(seen.zipWithNext().all { (a, b) -> b.timestampMs > a.timestampMs })
        assertEquals(Gen1DataPack.id, seen.last().rulesetId)
        assertTrue("a Game Boy session must not use GBA offsets", core.gbaReads.isEmpty())
        assertEquals(setOf("party1:RED_BLUE", "battle1:RED_BLUE"), core.gbReads.toSet())
    }

    @Test
    fun gen1BattleReachesTheScreensAndTheSnapshot() {
        val vm = session(FakeCore(), red, identityA)
        repeat(2) { vm.pollTick() }
        assertTrue(vm.isInBattle.value)
        assertEquals(StatStages(atk = 1), vm.playerStatStages.value)
        assertEquals(0, vm.activePlayerBattlerIndex.value)
        assertEquals(species("Gengar"), checkNotNull(vm.enemyParty.value.single()).species)
        assertEquals(0x03, checkNotNull(vm.gen12Battle.value).badgesMask)

        val snapshot = vm.battleSnapshot.value!!
        val opponent = snapshot.opponentCombatants.single()
        assertEquals("Gengar" to FieldProvenance.CONFIRMED, opponent.species.value to opponent.species.provenance)
        assertEquals(setOf("Boulder", "Cascade"), snapshot.badges.value)
        assertEquals(FieldProvenance.CONFIRMED, snapshot.badges.provenance)
        // Follows from the rules, not from memory.
        assertEquals("None" to FieldProvenance.INFERRED,
            snapshot.fieldState.weather.value to snapshot.fieldState.weather.provenance)
        assertEquals(LiveSnapshotFactory.DERIVED, opponent.heldItem.sourceDetail)
        // The reader has no such field.
        assertEquals(FieldProvenance.UNKNOWN, snapshot.fieldState.opponentSideConditions.provenance)
        assertEquals(FieldProvenance.UNKNOWN, snapshot.location.provenance)
    }

    @Test
    fun aRomSwitchInvalidatesTheOldSessionAndTheNewOneNeverMixesWithIt() {
        val core = FakeCore()
        val vm = session(core, red, identityA)
        vm.pollTick()
        val old = vm.battleSnapshot.value!!

        vm.setRomSession(RomCompatibility.verified(fireRed, shaB), identityB)
        val closed = vm.battleSnapshot.value!!
        assertEquals(SnapshotInvalidationReason.SESSION_SWITCH, closed.invalidationReason)
        assertEquals(old.sessionId, closed.sessionId)
        assertTrue(closed.sequenceOrFrame > old.sequenceOrFrame)
        assertTrue(closed.playerParty.isEmpty() && closed.playerCombatants.isEmpty())
        assertEquals(FieldProvenance.UNKNOWN, closed.badges.provenance)
        assertNull(closed.badges.value)
        assertNull(vm.gen12Battle.value)

        // The core still runs the old ROM: nothing may be published for either session.
        vm.pollTick()
        assertEquals(closed, vm.battleSnapshot.value)

        bindSyntheticRom(core, identityB)
        vm.pollTick()
        val next = vm.battleSnapshot.value!!
        assertNotEquals(old.sessionId, next.sessionId)
        assertNull(next.invalidationReason)
        assertTrue(next.sequenceOrFrame > closed.sequenceOrFrame)
        assertEquals("Pikachu", next.playerParty.single().species.value)
        assertEquals(FieldProvenance.UNKNOWN, next.badges.provenance)
    }

    @Test
    fun aCoreResetStartsANewSession() {
        val core = FakeCore()
        val vm = session(core, red, identityA)
        vm.pollTick()
        val before = vm.battleSnapshot.value!!.sessionId
        core.resetCore()
        vm.pollTick()
        assertNotEquals(before, vm.battleSnapshot.value!!.sessionId)
        assertNull(vm.battleSnapshot.value!!.invalidationReason)
    }

    @Test
    fun clearingObservationsDoesNotSilenceTheRunningSession() {
        val vm = session(FakeCore(), red, identityA)
        vm.pollTick()
        vm.clearLiveMemoryObservations()
        assertNotNull(vm.battleSnapshot.value!!.invalidationReason)
        vm.pollTick()
        assertNull(vm.battleSnapshot.value!!.invalidationReason)
        assertEquals(1, vm.battleSnapshot.value!!.playerParty.size)
    }

    @Test
    fun anUnverifiedGameBoyProfileReadsNothingAndPublishesNothing() {
        for (profile in listOf(red.copy(isVerified = false), red.copy(memoryLayoutVerified = false))) {
            val core = FakeCore()
            val vm = session(core, profile, identityA)
            repeat(3) { vm.pollTick() }
            assertTrue(core.gbReads.isEmpty() && core.gbaReads.isEmpty())
            assertNull(vm.battleSnapshot.value)
            assertTrue(vm.playerParty.value.isEmpty())
        }
    }

    @Test
    fun aFailedPartyReadTurnsStaleThenIsDropped() {
        val core = FakeCore()
        val vm = session(core, red, identityA)
        vm.pollTick()
        assertEquals(FieldProvenance.CONFIRMED, vm.battleSnapshot.value!!.playerParty.single().level.provenance)
        core.gen1Party = null
        vm.pollTick()
        val level = vm.battleSnapshot.value!!.playerParty.single().level
        assertEquals(20 to FieldProvenance.STALE, level.value to level.provenance)
        // A battle cannot be tied to a party that was not read, so it is withheld at once.
        assertNull(vm.gen12Battle.value)
        assertTrue(vm.battleSnapshot.value!!.playerCombatants.isEmpty())
        repeat(LiveObservationStabilizer.DEFAULT_INVALID_READ_THRESHOLD) { vm.pollTick() }
        assertTrue(vm.battleSnapshot.value!!.playerParty.isEmpty())
        core.gen1Party = Gen1PartySnapshot(0, listOf(gen1Mon()))
        vm.pollTick()
        assertEquals(FieldProvenance.CONFIRMED, vm.battleSnapshot.value!!.playerParty.single().level.provenance)
    }

    @Test
    fun gbaBattlersWithoutALiveReadFallBackToThePartyRecord() {
        val core = FakeCore()
        val vm = session(core, fireRed, identityB)
        repeat(3) { vm.pollTick() }
        assertTrue(vm.isInBattle.value)
        assertTrue(core.gbReads.isEmpty())
        val player = vm.battleSnapshot.value!!.playerCombatants.single()
        assertEquals("Pikachu" to FieldProvenance.INFERRED, player.species.value to player.species.provenance)
        assertEquals(LiveSnapshotFactory.PARTY_FALLBACK, player.species.sourceDetail)
        assertEquals(FieldProvenance.CONFIRMED,
            vm.battleSnapshot.value!!.playerParty.single().species.provenance)
    }

    @Test
    fun aRetainedGbaPartyKeepsItsTimeAndNeverStandsInForABattler() {
        val core = FakeCore()
        val vm = session(core, fireRed, identityB)
        repeat(3) { vm.pollTick() }
        val fresh = vm.battleSnapshot.value!!
        assertEquals(1, fresh.playerCombatants.size)
        assertEquals(1, fresh.opponentCombatants.size)
        val readAt = fresh.playerParty.single().level.observedAtMs

        core.gbaParty = null
        repeat(2) { vm.pollTick() }
        val playerStale = vm.battleSnapshot.value!!
        val level = playerStale.playerParty.single().level
        assertEquals(5 to FieldProvenance.STALE, level.value to level.provenance)
        assertEquals("a stale value keeps the time it was really read", readAt, level.observedAtMs)
        assertTrue(playerStale.timestampMs > readAt!!)
        assertTrue("a stale record is not an INFERRED battler", playerStale.playerCombatants.isEmpty())
        // The enemy party is still being read, so its freshness is its own.
        assertEquals(FieldProvenance.INFERRED, playerStale.opponentCombatants.single().level.provenance)

        core.gbaParty = arrayOf(gbaMon(25))
        core.gbaEnemyParty = null
        vm.pollTick()
        val enemyStale = vm.battleSnapshot.value!!
        assertEquals(FieldProvenance.INFERRED, enemyStale.playerCombatants.single().level.provenance)
        assertTrue(enemyStale.opponentCombatants.isEmpty())
    }

    @Test
    fun aPartyRecordThatIsNotTheActiveBattlerIsAConflictAndIsNotMixedIn() {
        val core = FakeCore()
        val vm = session(core, red, identityA)
        vm.pollTick()
        val joined = checkNotNull(vm.gen12Battle.value)
        assertTrue(joined.playerConflicts.isEmpty())
        assertEquals("PIKA" to 5, joined.player.nickname to joined.player.spAttackEv)

        core.gen1Battle = gen1Battle(playerLevel = 21)
        vm.pollTick()
        val conflicted = checkNotNull(vm.gen12Battle.value)
        assertEquals(setOf(Gen12JoinConflict.LEVEL), conflicted.playerConflicts)
        assertEquals("", conflicted.player.nickname)
        assertEquals(0, conflicted.player.spAttackEv)
        assertFalse(conflicted.player.ivsEvsKnown)
        assertEquals(FieldProvenance.CONFLICTED,
            vm.battleSnapshot.value!!.playerCombatants.single().level.provenance)
    }

    @Test
    fun everyJoinConflictIsNamed() {
        val battle = gen1Battle()
        fun conflicts(vararg party: Gen1PartyMon) =
            checkNotNull(Gen12LiveState.battle(battle, party.map(Gen12LiveState::fromParty))).playerConflicts
        assertEquals(emptySet<Gen12JoinConflict>(), conflicts(gen1Mon()))
        assertEquals(setOf(Gen12JoinConflict.PARTY_COUNT), conflicts(gen1Mon(), gen1Mon()))
        assertEquals(setOf(Gen12JoinConflict.SPECIES), conflicts(gen1Mon(name = "Raichu")))
        assertEquals(setOf(Gen12JoinConflict.DVS), conflicts(gen1Mon().copy(dvs = dvs.copy(speed = 8))))
        val egg = listOf(Gen12LiveState.fromParty(gen1Mon()).copy(isEgg = true))
        assertEquals(setOf(Gen12JoinConflict.EGG), checkNotNull(Gen12LiveState.battle(battle, egg)).playerConflicts)
        assertNull("a slot outside the party joins nothing", Gen12LiveState.battle(battle, emptyList()))
    }

    // --- provider ------------------------------------------------------------------------------

    @Test
    fun providerReadsOnlyWhatTrustAllows() {
        val core = FakeCore()
        val provider = Gen12GameStateProvider("s", Gen12GameSystem.YELLOW, core, SnapshotSessionGuard())
        assertNull(provider.read(RuntimeRomTrust()))
        assertNull(provider.read(trust(layout = false)))
        assertTrue(core.gbReads.isEmpty())

        val partyOnly = provider.read(trust(battle = false))!!
        assertEquals(listOf("party1:YELLOW"), core.gbReads)
        assertEquals(1, partyOnly.party!!.size)
        assertNull(partyOnly.battle)
        assertEquals(com.dualdex.battle.BattlePresence.UNKNOWN, partyOnly.presence)

        assertNotNull(provider.read(trust())!!.battle)
        core.gen1Battle = Gen1BattleSnapshot(0, null)
        assertEquals(com.dualdex.battle.BattlePresence.NOT_OBSERVED, provider.read(trust())!!.presence)
        core.gen1Battle = null
        assertEquals(com.dualdex.battle.BattlePresence.UNKNOWN, provider.read(trust())!!.presence)
        core.gen1Party = Gen1PartySnapshot(0, listOf(gen1Mon().copy(internalSpecies = 0xFF)))
        assertNull("an unreadable member voids the party", provider.read(trust())!!.party)
    }

    @Test
    fun providerHonoursTheSharedGuardAndItsOwnClosing() {
        val guard = SnapshotSessionGuard()
        val provider = Gen12GameStateProvider("s", Gen12GameSystem.RED_BLUE, FakeCore(), guard)
        val heard = mutableListOf<VersionedBattleSnapshot>()
        provider.addListener { heard += it }
        val input = LiveSnapshotInput(pack = Gen1DataPack, party = emptyList())
        assertTrue(provider.publish(input, 5, 10, "1") is GuardDecision.Accepted)
        assertTrue(provider.publish(input, 5, 11, "1") is GuardDecision.Rejected)
        assertTrue(provider.publish(input, 4, 12, "1") is GuardDecision.Rejected)
        assertEquals(listOf(5L), heard.map { it.sequenceOrFrame })
        provider.close()
        assertEquals(SnapshotInvalidationReason.PROVIDER_DISCONNECT, heard.last().invalidationReason)
        assertTrue(provider.publish(input, 99, 13, "1") is GuardDecision.Rejected)
        assertEquals(2, heard.size)
    }

    @Test
    fun aListenerThatClosesTheProviderStillLetsEveryoneHearTheDisconnect() {
        val provider = Gen12GameStateProvider("s", Gen12GameSystem.RED_BLUE, FakeCore(), SnapshotSessionGuard())
        val input = LiveSnapshotInput(pack = Gen1DataPack, party = emptyList())
        val closer = mutableListOf<SnapshotInvalidationReason?>()
        val other = mutableListOf<SnapshotInvalidationReason?>()
        val late = mutableListOf<SnapshotInvalidationReason?>()
        provider.addListener {
            closer += it.invalidationReason
            if (it.invalidationReason == null) {
                provider.close()
                provider.addListener { snapshot -> late += snapshot.invalidationReason }
            }
        }
        provider.addListener { other += it.invalidationReason }
        assertTrue(provider.publish(input, 1, 10, "1") is GuardDecision.Accepted)
        val expected = listOf(null, SnapshotInvalidationReason.PROVIDER_DISCONNECT)
        assertEquals(expected, closer)
        assertEquals("the snapshot first, then the disconnect", expected, other)

        // Closed for good: nothing is delivered twice, and nobody new is let in.
        provider.addListener { snapshot -> late += snapshot.invalidationReason }
        provider.close()
        provider.invalidate(SnapshotInvalidationReason.ROM_RESET, 11)
        assertTrue(provider.publish(input, 2, 12, "1") is GuardDecision.Rejected)
        assertEquals(expected, closer)
        assertEquals(expected, other)
        assertTrue("registered after close()", late.isEmpty())
    }

    @Test
    fun invalidatingAReplacedSessionNeverTouchesItsReplacement() {
        val guard = SnapshotSessionGuard()
        val old = Gen12GameStateProvider("old", Gen12GameSystem.RED_BLUE, FakeCore(), guard)
        val new = Gen12GameStateProvider("new", Gen12GameSystem.RED_BLUE, FakeCore(), guard)
        val input = LiveSnapshotInput(pack = Gen1DataPack, party = emptyList())
        old.publish(input, 1, 10, "1")
        new.publish(input, 2, 11, "1")
        for (reason in SnapshotInvalidationReason.values()) old.invalidate(reason, 12)
        assertNull(guard.currentSnapshot()!!.invalidationReason)
        assertTrue(new.publish(input, 3, 13, "1") is GuardDecision.Accepted)
        assertTrue(old.publish(input, 99, 14, "1") is GuardDecision.Rejected)
    }

    @Test
    fun theSessionIsCheckedInTheSameStepAsTheInvalidation() {
        // Every round races one conditional invalidation against the switch to a new session.
        repeat(300) { round ->
            val guard = SnapshotSessionGuard("old")
            val input = LiveSnapshotInput(pack = Gen1DataPack, party = emptyList())
            guard.offer(LiveSnapshotFactory.build(input, "old", 1, 10, "1"))
            val start = CountDownLatch(1)
            val invalidator = thread {
                start.await()
                guard.invalidate(SnapshotInvalidationReason.PROVIDER_DISCONNECT, 11, expectedSessionId = "old")
            }
            val switcher = thread {
                start.await()
                guard.offer(LiveSnapshotFactory.build(input, "new", 2, 12, "1"))
            }
            start.countDown()
            invalidator.join()
            switcher.join()
            assertEquals("round $round", "new", guard.currentValidSnapshot()?.sessionId)
            assertTrue(guard.isTombstoned("old"))
        }
    }

    @Test
    fun aBattleExitBeforeTheFirstSnapshotKeepsTheSessionAlive() {
        val guard = SnapshotSessionGuard()
        val provider = Gen12GameStateProvider("s", Gen12GameSystem.RED_BLUE, FakeCore(), guard)
        val input = LiveSnapshotInput(pack = Gen1DataPack, party = emptyList())
        provider.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 5, atSequenceOrFrame = 10)
        assertFalse(guard.isTombstoned("s"))
        assertTrue("the fence still holds", provider.publish(input, 10, 6, "1") is GuardDecision.Rejected)
        assertTrue(provider.publish(input, 11, 7, "1") is GuardDecision.Accepted)

        val closed = Gen12GameStateProvider("t", Gen12GameSystem.RED_BLUE, FakeCore(), SnapshotSessionGuard())
        closed.invalidate(SnapshotInvalidationReason.PROVIDER_DISCONNECT, 5, null)
        assertTrue(closed.publish(input, 1, 6, "1") is GuardDecision.Rejected)
    }

    @Test
    fun listenersHearAcceptedSnapshotsInOrder() {
        val provider = Gen12GameStateProvider("s", Gen12GameSystem.RED_BLUE, FakeCore(), SnapshotSessionGuard())
        val input = LiveSnapshotInput(pack = Gen1DataPack, party = emptyList())
        val heard = Collections.synchronizedList(mutableListOf<Long>())
        // The first listener publishes again; the second must still hear 1 before 2.
        provider.addListener { if (it.sequenceOrFrame == 1L) provider.publish(input, 2, 11, "1") }
        provider.addListener { heard += it.sequenceOrFrame }
        provider.publish(input, 1, 10, "1")
        assertEquals(listOf(1L, 2L), heard.toList())

        val next = AtomicLong(2)
        val accepted = AtomicInteger(2)
        List(4) {
            thread {
                repeat(200) {
                    val sequence = next.incrementAndGet()
                    if (provider.publish(input, sequence, 20, "1") is GuardDecision.Accepted) accepted.incrementAndGet()
                }
            }
        }.forEach { it.join() }
        assertEquals(accepted.get(), heard.size)
        assertEquals(heard.sorted(), heard.toList())
    }

    // --- provenance transitions ----------------------------------------------------------------

    private fun build(player: ActiveBattler?, pack: com.dualdex.pokemon.GameDataPack = Gen3VanillaDataPack) =
        LiveSnapshotFactory.build(LiveSnapshotInput(pack = pack, party = emptyList(), player = player), "s", 1, 5, "1")

    @Test
    fun liveReadsProduceEveryStateExceptImported() {
        val record = gbaMon(25)
        val live = LiveBattlerReading.of(record)
        fun level(player: ActiveBattler) = build(player).playerCombatants.single().level
        val confirmed = level(ActiveBattler(0, live, record, StatStages()))
        val inferred = level(ActiveBattler(0, null, record, null))
        val conflicted = level(ActiveBattler(0, live.copy(level = 6), record, null))
        val unknown = build(ActiveBattler(0, live, record, null)).playerCombatants.single().statStages
        val stale = LiveSnapshotFactory.build(
            LiveSnapshotInput(
                pack = Gen3VanillaDataPack, party = listOf(record), partyIsStale = true, partyObservedAtMs = 3
            ), "s", 1, 5, "1"
        ).playerParty.single().level
        assertEquals(3L, stale.observedAtMs)
        assertEquals(
            listOf(FieldProvenance.CONFIRMED, FieldProvenance.INFERRED, FieldProvenance.CONFLICTED,
                FieldProvenance.UNKNOWN, FieldProvenance.STALE),
            listOf(confirmed.provenance, inferred.provenance, conflicted.provenance, unknown.provenance, stale.provenance)
        )
        // IMPORTED is what a user supplies by hand; a live reader must never claim it.
        assertEquals(FieldProvenance.values().toSet() - FieldProvenance.IMPORTED,
            setOf(confirmed, inferred, conflicted, unknown, stale).map { it.provenance }.toSet())
    }

    @Test
    fun aStaleRecordNeitherReplacesNorContradictsAReading() {
        val record = gbaMon(25)
        val live = LiveBattlerReading.of(record).copy(level = 6)
        assertTrue(build(ActiveBattler(0, null, record, StatStages(), recordIsStale = true)).playerCombatants.isEmpty())
        val level = build(ActiveBattler(0, live, record, null, recordIsStale = true)).playerCombatants.single().level
        assertEquals(6 to FieldProvenance.CONFIRMED, level.value to level.provenance)
    }

    private fun typhlosion(heldItem: Int = 0x8A, moves: List<GbMoveSlot> = this.moves) = Gen2PartyMon(
        species = 157, isEgg = false, isShiny = false, heldItem = heldItem, level = 50, status = 0, happiness = 70,
        pokerus = 0, caughtData = 0, moves = moves, dvs = dvs, hp = 100, maxHp = 140,
        stats = Gen2Stats(80, 80, 100, 110, 90), otId = 1, experience = 1L, statExp = GbStatExp(0, 0, 0, 0, 0),
        nickname = "BLAZE", otName = "GOLD"
    )

    @Test
    fun itemAndMoveIdsAreResolvedByTheRunningGen2Game() {
        fun snapshot(id: String, heldItem: Int): BattleCombatantSnapshot {
            val core = FakeCore()
            core.gen2Party = Gen2PartySnapshot(listOf(
                typhlosion(heldItem, listOf(GbMoveSlot(33, 35, 0), GbMoveSlot(0xFE, 5, 0)))
            ))
            val vm = session(core, red.copy(id = id, engine = "Gen 2", gameDataPackId = Gen2DataPack.id), identityA)
            vm.pollTick()
            return vm.battleSnapshot.value!!.playerParty.single()
        }
        for (item in listOf(0x46, 0x73, 0x74, 0x81)) {
            for (id in listOf("gbc_gold", "gbc_silver")) {
                assertEquals("$id $item", FieldProvenance.UNKNOWN, snapshot(id, item).heldItem.provenance)
            }
            assertEquals("$item", FieldProvenance.CONFIRMED, snapshot("gbc_crystal", item).heldItem.provenance)
        }
        assertEquals("Charcoal", snapshot("gbc_gold", 0x8A).heldItem.value)
        val moves = snapshot("gbc_gold", 0).moves
        assertEquals(listOf(FieldProvenance.CONFIRMED, FieldProvenance.UNKNOWN), moves.map { it.provenance })
        assertNull(moves[1].value)
    }

    @Test
    fun gen2MarksWhatItsReaderCannotSeeAsUnknown() {
        val core = FakeCore()
        core.gen2Party = Gen2PartySnapshot(listOf(typhlosion()))
        val crystal = red.copy(id = "gbc_crystal", engine = "Gen 2", gameDataPackId = Gen2DataPack.id)
        val vm = session(core, crystal, identityA)
        vm.pollTick()
        val snapshot = vm.battleSnapshot.value!!
        assertEquals(setOf("party2:CRYSTAL", "battle2:CRYSTAL"), core.gbReads.toSet())
        assertEquals("Typhlosion", snapshot.playerParty.single().species.value)
        assertEquals("Charcoal", snapshot.playerParty.single().heldItem.value)
        assertEquals(FieldProvenance.UNKNOWN, snapshot.badges.provenance)
        assertEquals(LiveSnapshotFactory.NOT_EXPOSED, snapshot.badges.sourceDetail)
    }
}
