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
            gbaReads += "enemy"; return arrayOf(gbaMon(150))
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
        assertEquals(species("Gengar"), vm.enemyParty.value.single().species)
        assertEquals(0x03, vm.gen12Battle.value!!.badgesMask)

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
        assertFalse(closed.badges.isKnown())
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
            LiveSnapshotInput(pack = Gen3VanillaDataPack, party = listOf(record), partyIsStale = true), "s", 1, 5, "1"
        ).playerParty.single().level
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
    fun gen2MarksWhatItsReaderCannotSeeAsUnknown() {
        val core = FakeCore()
        core.gen2Party = Gen2PartySnapshot(listOf(Gen2PartyMon(
            species = 157, isEgg = false, isShiny = false, heldItem = 0x8A, level = 50, status = 0, happiness = 70,
            pokerus = 0, caughtData = 0, moves = moves, dvs = dvs, hp = 100, maxHp = 140,
            stats = Gen2Stats(80, 80, 100, 110, 90), otId = 1, experience = 1L, statExp = GbStatExp(0, 0, 0, 0, 0),
            nickname = "BLAZE", otName = "GOLD"
        )))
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
