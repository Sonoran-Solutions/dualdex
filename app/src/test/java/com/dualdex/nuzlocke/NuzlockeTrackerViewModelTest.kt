package com.dualdex.nuzlocke

import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.ActiveEnemyState
import com.dualdex.battle.BattlePresence
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PlayerLocation
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NuzlockeTrackerViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)

    private val speciesNames = mapOf(
        16 to "Pidgey",
        19 to "Rattata",
        25 to "Pikachu",
        261 to "Poochyena",
        263 to "Zigzagoon",
        265 to "Wurmple"
    )

    private val route101 = PlayerLocation(
        mapGroup = 0, mapNum = 16, warpId = 0, x = 5, y = 5, localX = 5, localY = 5,
        escapeMapGroup = 0, escapeMapNum = 0, isIndoors = false, isValid = true
    )

    private val route102 = route101.copy(mapNum = 17)

    private val invalidLocation = route101.copy(isValid = false)

    private fun mon(
        species: Int,
        pid: Long = species * 1000L,
        tid: Int = 12345,
        sid: Int = 54321,
        nickname: String = "",
        level: Int = 5,
        hp: Int = 20,
        maxHp: Int = 20,
        isEgg: Boolean = false,
        isValid: Boolean = true,
        isEmpty: Boolean = false
    ) = ParsedPokemon(
        isValid = isValid,
        isEmpty = isEmpty,
        pid = pid,
        tid = tid,
        sid = sid,
        nickname = nickname,
        otName = "Red",
        species = species,
        heldItem = 0,
        level = level,
        nature = 0,
        natureName = "Hardy",
        isShiny = false,
        abilitySlot = 0,
        isEgg = isEgg,
        friendship = 70,
        experience = 100L,
        hpIv = 10, attackIv = 10, defenseIv = 10, speedIv = 10, spAttackIv = 10, spDefenseIv = 10,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = intArrayOf(33, 0, 0, 0),
        pp = intArrayOf(35, 0, 0, 0),
        currentHp = hp,
        maxHp = maxHp,
        attack = 10, defense = 10, speed = 10, spAttack = 10, spDefense = 10,
        statusCondition = 0L
    )

    private fun resolver(id: Int): String = speciesNames[id] ?: "#$id"

    @Test
    fun companionViewModelRejectsOneMonTrainerAndUnknownBattleTypesFromConsumingArea() {
        val store = NuzlockeStore(tempFolder.newFolder("vm_battle_kind"))
        val hnsSha = "edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"
        val hnsProfile = RomHackProfile(
            id = "heart_and_soul", name = "Pokemon Heart & Soul", baseGame = "Emerald", gameId = 8,
            sha256Hashes = listOf(hnsSha), isVerified = true, memoryLayoutVerified = true,
            battleStateReadVerified = true
        )
        val unverifiedLayoutProfile = RomHackProfile(
            id = "synth-emerald", name = "Synth Emerald", baseGame = "Emerald", gameId = 1,
            sha256Hashes = listOf(shaA), isVerified = true, memoryLayoutVerified = true,
            battleStateReadVerified = true
        )

        var party = arrayOf(mon(species = 25, pid = 10L, hp = 20, maxHp = 20))
        var enemyParty: Array<ParsedPokemon>? = arrayOf(mon(species = 261, pid = 20L, level = 5))
        var battlePresence = 1
        var battleTypeFlags = 1 shl 3 // BATTLE_TYPE_TRAINER (1-mon trainer!)
        var battlersCount = 2

        val core = object : LibretroCoreCoordinator(object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun loadState(statePath: String) = true
            override fun loadSaveRam(savePath: String) = true
        }) {
            override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? = party
            override fun readEnemyPartyFromCore(gameId: Int): Array<ParsedPokemon>? = enemyParty
            override fun readBattlePresence(gameId: Int): Int = battlePresence
            override fun getActiveBattlerSlot(gameId: Int): Int = 0
            override fun resolveActiveEnemy(gameId: Int): ActiveEnemyResolution =
                if (battlePresence == 1) ActiveEnemyResolution(ActiveEnemyState.SLOT, partySlot = 0, opponentBattlers = 1)
                else ActiveEnemyResolution(ActiveEnemyState.NONE_ACTIVE)
            override fun readPlayerLocation(gameId: Int): PlayerLocation? = route101
            override fun readGbaMemory(address: Int, length: Int): ByteArray? = when (address) {
                0x020000AC -> byteArrayOf(
                    (battleTypeFlags and 0xFF).toByte(),
                    ((battleTypeFlags ushr 8) and 0xFF).toByte(),
                    ((battleTypeFlags ushr 16) and 0xFF).toByte(),
                    ((battleTypeFlags ushr 24) and 0xFF).toByte()
                )
                0x020000B0 -> byteArrayOf(battlersCount.toByte())
                else -> null
            }
        }

        val vm = CompanionViewModel(coreCoordinator = core, nuzlockeStore = store)

        // (b) Profile without verified per-ROM battle-type flags leaves battle kind UNKNOWN -> area open.
        val idUnknown = RomIdentity(shaA, "Synth Emerald")
        bindSyntheticRom(core, idUnknown)
        vm.setRomSession(RomCompatibility.verified(unverifiedLayoutProfile, shaA), idUnknown)
        vm.setNuzlockeEnabled(true)
        repeat(2) { vm.pollTick() }
        assertTrue(vm.nuzlockeState.value!!.encounters.isEmpty())

        // (a) H&S 2.0.5 1-mon trainer battle (BATTLE_TYPE_TRAINER set) -> does NOT consume area.
        val idHns = RomIdentity(hnsSha, "Pokemon Heart & Soul")
        bindSyntheticRom(core, idHns)
        vm.setRomSession(RomCompatibility.verified(hnsProfile, hnsSha), idHns)
        vm.setNuzlockeEnabled(true)
        repeat(2) { vm.pollTick() }
        assertTrue(vm.nuzlockeState.value!!.encounters.isEmpty())

        // Exit trainer battle, then enter real wild battle (no BATTLE_TYPE_TRAINER) -> records MET.
        battlePresence = 0
        enemyParty = null
        repeat(2) { vm.pollTick() }

        battleTypeFlags = 0x00000004 // BATTLE_TYPE_IS_MASTER, wild single
        enemyParty = arrayOf(mon(species = 263, pid = 30L, level = 3))
        battlePresence = 1
        repeat(2) { vm.pollTick() }
        assertEquals(EncounterOutcome.MET, vm.nuzlockeState.value!!.encounters["0:16"]?.outcome)
        assertEquals(263, vm.nuzlockeState.value!!.encounters["0:16"]?.speciesId)
    }

    @Test
    fun companionViewModelIsolatesRunsPerRomAndFeedsOnlyVerifiedObservations() {
        val store = NuzlockeStore(tempFolder.newFolder("vm_nuzlocke"))
        val hnsSha = "edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"
        val profileA = RomHackProfile(
            id = "heart_and_soul", name = "Pokemon Heart & Soul", baseGame = "Emerald", gameId = 8,
            sha256Hashes = listOf(hnsSha), isVerified = true, memoryLayoutVerified = true,
            battleStateReadVerified = true
        )
        val profileB = RomHackProfile(
            id = "synth-b", name = "Synth B", baseGame = "Emerald", gameId = 1,
            sha256Hashes = listOf(shaB), isVerified = true, memoryLayoutVerified = true,
            battleStateReadVerified = true
        )
        val idA = RomIdentity(hnsSha, "Pokemon Heart & Soul")
        val idB = RomIdentity(shaB, "Synth B")

        var party = arrayOf(mon(species = 25, pid = 10L, hp = 20, maxHp = 20))
        var enemyParty: Array<ParsedPokemon>? = arrayOf(mon(species = 263, pid = 20L, level = 3))
        var battlePresence = 1
        var location: PlayerLocation? = route101

        val core = object : LibretroCoreCoordinator(object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun loadState(statePath: String) = true
            override fun loadSaveRam(savePath: String) = true
        }) {
            override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? = party
            override fun readEnemyPartyFromCore(gameId: Int): Array<ParsedPokemon>? = enemyParty
            override fun readBattlePresence(gameId: Int): Int = battlePresence
            override fun getActiveBattlerSlot(gameId: Int): Int = 0
            override fun resolveActiveEnemy(gameId: Int): ActiveEnemyResolution =
                if (battlePresence == 1) ActiveEnemyResolution(ActiveEnemyState.SLOT, partySlot = 0, opponentBattlers = 1)
                else ActiveEnemyResolution(ActiveEnemyState.NONE_ACTIVE)
            override fun readPlayerLocation(gameId: Int): PlayerLocation? = location
            override fun readGbaMemory(address: Int, length: Int): ByteArray? = when (address) {
                0x020000AC -> byteArrayOf(0x04, 0x00, 0x00, 0x00) // BATTLE_TYPE_IS_MASTER (wild single)
                0x020000B0 -> byteArrayOf(0x02) // gBattlersCount = 2
                else -> null
            }
        }

        val vm = CompanionViewModel(coreCoordinator = core, nuzlockeStore = store)
        assertNull(vm.nuzlockeState.value)

        // Load ROM A as unverified identity first -> pollTick must fail closed.
        vm.setRomIdentity(idA)
        vm.setNuzlockeEnabled(true)
        vm.pollTick()
        assertTrue(vm.nuzlockeState.value!!.encounters.isEmpty())

        // Bind and verify ROM A -> wild battle stabilizes in 2 ticks and records Route 101 encounter.
        bindSyntheticRom(core, idA)
        vm.setRomSession(RomCompatibility.verified(profileA, hnsSha), idA)
        repeat(2) { vm.pollTick() }
        assertEquals(EncounterOutcome.MET, vm.nuzlockeState.value!!.encounters["0:16"]?.outcome)

        // Player mon faints and battle ends with new Zigzagoon caught.
        party = arrayOf(
            mon(species = 25, pid = 10L, hp = 0, maxHp = 20),
            mon(species = 263, pid = 20L, level = 3, hp = 15, maxHp = 15)
        )
        enemyParty = null
        battlePresence = 0
        repeat(2) { vm.pollTick() }

        val stateA = vm.nuzlockeState.value!!
        assertEquals(EncounterOutcome.CAUGHT, stateA.encounters["0:16"]?.outcome)
        assertEquals(1, stateA.fallen.size)

        // Switching to ROM B completely isolates its run state from ROM A.
        bindSyntheticRom(core, idB)
        vm.setRomSession(RomCompatibility.verified(profileB, shaB), idB)
        val stateB = vm.nuzlockeState.value!!
        assertEquals(shaB, stateB.romSha256)
        assertFalse(stateB.enabled)
        assertTrue(stateB.encounters.isEmpty())
        assertTrue(stateB.fallen.isEmpty())

        // Ensure background writes completed, then switch back to ROM A and verify disk reload.
        assertTrue(vm.awaitNuzlockePersistence())
        bindSyntheticRom(core, idA)
        vm.setRomSession(RomCompatibility.verified(profileA, hnsSha), idA)
        val reloadedA = vm.nuzlockeState.value!!
        assertTrue(reloadedA.enabled)
        assertEquals(EncounterOutcome.CAUGHT, reloadedA.encounters["0:16"]?.outcome)
        assertEquals(1, reloadedA.fallen.size)
    }

    @Test
    fun failedPartyReadDoesNotFeedStaleDisplayPartyIntoNuzlockeTracker() {
        val tracker = NuzlockeTracker(NuzlockeRunState(shaA, enabled = true), clockMs = { 5_000L })
        val starter = mon(species = 25, pid = 101L)
        val wildZigzagoon = mon(species = 263, pid = 202L, level = 3)

        assertTrue(
            tracker.onObservation(
                party = listOf(starter),
                enemyParty = listOf(wildZigzagoon),
                activeEnemyIndex = 0,
                battleKind = NuzlockeBattleKind.WILD_SINGLE,
                inBattle = true,
                presence = BattlePresence.OBSERVED,
                location = route101,
                areaName = "Route 101",
                speciesNameResolver = ::resolver
            )
        )
        assertEquals(EncounterOutcome.MET, tracker.state.encounters["0:16"]?.outcome)

        // Null party read at battle exit must defer resolution and ignore deaths until fresh read arrives.
        assertFalse(
            tracker.onObservation(
                party = null,
                enemyParty = emptyList(),
                activeEnemyIndex = -1,
                battleKind = NuzlockeBattleKind.NONE,
                inBattle = false,
                presence = BattlePresence.NOT_OBSERVED,
                location = route101,
                areaName = "Route 101",
                speciesNameResolver = ::resolver
            )
        )
        assertEquals(EncounterOutcome.MET, tracker.state.encounters["0:16"]?.outcome)

        // Fresh read with newly caught Zigzagoon resolves to CAUGHT.
        assertTrue(
            tracker.onObservation(
                party = listOf(starter, wildZigzagoon),
                enemyParty = emptyList(),
                activeEnemyIndex = -1,
                battleKind = NuzlockeBattleKind.NONE,
                inBattle = false,
                presence = BattlePresence.NOT_OBSERVED,
                location = route101,
                areaName = "Route 101",
                speciesNameResolver = ::resolver
            )
        )
        assertEquals(EncounterOutcome.CAUGHT, tracker.state.encounters["0:16"]?.outcome)

        // End-to-end CompanionViewModel: failed readPartyFromCore retains _playerParty for display
        // without passing that stale pre-catch party into NuzlockeTracker.
        val store = NuzlockeStore(tempFolder.newFolder("vm_null_party_read"))
        val hnsSha = "edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"
        val profile = RomHackProfile(
            id = "heart_and_soul", name = "Pokemon Heart & Soul", baseGame = "Emerald", gameId = 8,
            sha256Hashes = listOf(hnsSha), isVerified = true, memoryLayoutVerified = true,
            battleStateReadVerified = true
        )
        val identity = RomIdentity(hnsSha, "Pokemon Heart & Soul")

        var partyResponse: Array<ParsedPokemon>? = arrayOf(starter)
        var enemyResponse: Array<ParsedPokemon>? = arrayOf(wildZigzagoon)
        var battlePresence = 1

        val core = object : LibretroCoreCoordinator(object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun loadState(statePath: String) = true
            override fun loadSaveRam(savePath: String) = true
        }) {
            override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? = partyResponse
            override fun readEnemyPartyFromCore(gameId: Int): Array<ParsedPokemon>? = enemyResponse
            override fun readBattlePresence(gameId: Int): Int = battlePresence
            override fun getActiveBattlerSlot(gameId: Int): Int = 0
            override fun resolveActiveEnemy(gameId: Int): ActiveEnemyResolution =
                if (battlePresence == 1) ActiveEnemyResolution(ActiveEnemyState.SLOT, partySlot = 0, opponentBattlers = 1)
                else ActiveEnemyResolution(ActiveEnemyState.NONE_ACTIVE)
            override fun readPlayerLocation(gameId: Int): PlayerLocation? = route101
            override fun readGbaMemory(address: Int, length: Int): ByteArray? = when (address) {
                0x020000AC -> byteArrayOf(0x04, 0x00, 0x00, 0x00)
                0x020000B0 -> byteArrayOf(0x02)
                else -> null
            }
        }

        val vm = CompanionViewModel(coreCoordinator = core, nuzlockeStore = store)
        bindSyntheticRom(core, identity)
        vm.setRomSession(RomCompatibility.verified(profile, hnsSha), identity)
        vm.setNuzlockeEnabled(true)
        repeat(2) { vm.pollTick() }
        assertEquals(EncounterOutcome.MET, vm.nuzlockeState.value!!.encounters["0:16"]?.outcome)

        // Battle exits on the same poll ticks that party read transiently fails (returns null).
        // Display party retains the 1-mon pre-catch party, yet encounter must NOT become MISSED!
        partyResponse = null
        enemyResponse = null
        battlePresence = 0
        repeat(2) { vm.pollTick() }
        assertEquals(1, vm.playerParty.value.size)
        assertEquals(EncounterOutcome.MET, vm.nuzlockeState.value!!.encounters["0:16"]?.outcome)

        // Fresh party read arrives with the caught Zigzagoon -> resolves to CAUGHT.
        partyResponse = arrayOf(starter, wildZigzagoon)
        vm.pollTick()
        assertEquals(EncounterOutcome.CAUGHT, vm.nuzlockeState.value!!.encounters["0:16"]?.outcome)
    }
}
