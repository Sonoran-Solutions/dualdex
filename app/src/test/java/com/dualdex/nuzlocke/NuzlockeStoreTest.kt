package com.dualdex.nuzlocke

import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.ActiveEnemyState
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PlayerLocation
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class NuzlockeStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)

    @Test
    fun strictPerRomSerializedOrderingPreventsOlderRevisionFromOverwritingNewerRevision() {
        val dir = tempFolder.newFolder("ordered_queue")
        val firstWriteEntered = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        val writeCount = AtomicInteger(0)

        val store = NuzlockeStore(dir, object : NuzlockeStore.FileOps {
            override fun forceFile(channel: FileChannel) {
                if (writeCount.incrementAndGet() == 1) {
                    firstWriteEntered.countDown()
                    assertTrue(releaseFirstWrite.await(5, TimeUnit.SECONDS))
                }
                NuzlockeStore.DefaultFileOps.forceFile(channel)
            }

            override fun atomicMove(source: Path, target: Path) {
                NuzlockeStore.DefaultFileOps.atomicMove(source, target)
            }

            override fun forceDir(dirPath: Path) {
                NuzlockeStore.DefaultFileOps.forceDir(dirPath)
            }
        })

        val queue = NuzlockeWriteQueue()
        val rev1 = NuzlockeRunState(shaA, enabled = true, levelCap = 12)
        val rev2 = NuzlockeRunState(shaA, enabled = true, levelCap = 25)
        val staleRev1 = NuzlockeRunState(shaA, enabled = true, levelCap = 10)

        assertTrue(queue.enqueue(store, shaA, revision = 1L, state = rev1))
        assertTrue(firstWriteEntered.await(5, TimeUnit.SECONDS))

        // While rev 1 is still writing, enqueue rev 2; stale rev 1/0 must be rejected.
        assertTrue(queue.enqueue(store, shaA, revision = 2L, state = rev2))
        assertFalse(queue.enqueue(store, shaA, revision = 1L, state = staleRev1))
        assertFalse(queue.enqueue(store, shaA, revision = 2L, state = staleRev1))

        releaseFirstWrite.countDown()
        assertTrue(queue.awaitIdle(5_000L))
        assertEquals(25, store.load(shaA).levelCap)
    }

    @Test
    fun romSwitchFlushesAndPreservesPendingSaveForPreviousRom() {
        val dir = tempFolder.newFolder("switch_flush")
        val firstWriteEntered = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        val gated = AtomicBoolean(true)

        val store = NuzlockeStore(dir, object : NuzlockeStore.FileOps {
            override fun forceFile(channel: FileChannel) {
                if (gated.compareAndSet(true, false)) {
                    firstWriteEntered.countDown()
                    assertTrue(releaseFirstWrite.await(5, TimeUnit.SECONDS))
                }
                NuzlockeStore.DefaultFileOps.forceFile(channel)
            }

            override fun atomicMove(source: Path, target: Path) {
                NuzlockeStore.DefaultFileOps.atomicMove(source, target)
            }

            override fun forceDir(dirPath: Path) {
                NuzlockeStore.DefaultFileOps.forceDir(dirPath)
            }
        })

        val hnsSha = "edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"
        val profileA = RomHackProfile(
            id = "heart_and_soul", name = "Pokemon Heart & Soul", baseGame = "Emerald", gameId = 8,
            sha256Hashes = listOf(hnsSha), isVerified = true, memoryLayoutVerified = true,
            battleStateReadVerified = true
        )
        val profileB = profileA.copy(id = "synth-b", name = "Synth B", gameId = 1, sha256Hashes = listOf(shaB))
        val idA = RomIdentity(hnsSha, "Pokemon Heart & Soul")
        val idB = RomIdentity(shaB, "Synth B")

        val party = arrayOf(testMon(species = 25, pid = 10L))
        val enemy = arrayOf(testMon(species = 263, pid = 20L, level = 3))
        val location = PlayerLocation(0, 16, 0, 5, 5, 5, 5, 0, 0, isIndoors = false, isValid = true)

        val core = object : LibretroCoreCoordinator(object : LibretroCoreBridge {
            override fun loadRom(romPath: String) = true
            override fun loadState(statePath: String) = true
            override fun loadSaveRam(savePath: String) = true
        }) {
            override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? = party
            override fun readEnemyPartyFromCore(gameId: Int): Array<ParsedPokemon>? = enemy
            override fun readBattlePresence(gameId: Int): Int = 1
            override fun getActiveBattlerSlot(gameId: Int): Int = 0
            override fun resolveActiveEnemy(gameId: Int): ActiveEnemyResolution =
                ActiveEnemyResolution(ActiveEnemyState.SLOT, partySlot = 0, opponentBattlers = 1)
            override fun readPlayerLocation(gameId: Int): PlayerLocation? = location
            override fun readGbaMemory(address: Int, length: Int): ByteArray? = when (address) {
                0x020000AC -> byteArrayOf(0x04, 0x00, 0x00, 0x00)
                0x020000B0 -> byteArrayOf(0x02)
                else -> null
            }
        }

        val vm = CompanionViewModel(coreCoordinator = core, nuzlockeStore = store)
        bindSyntheticRom(core, idA)
        vm.setRomSession(RomCompatibility.verified(profileA, hnsSha), idA)

        // Enable Nuzlocke (write #1 blocks on latch), then record an encounter via pollTick (write #2 queued).
        vm.setNuzlockeEnabled(true)
        assertTrue(firstWriteEntered.await(5, TimeUnit.SECONDS))
        repeat(2) { vm.pollTick() }
        assertEquals(EncounterOutcome.MET, vm.nuzlockeState.value!!.encounters["0:16"]?.outcome)

        // Immediately switch to ROM B while ROM A's writes are still pending/in-flight!
        bindSyntheticRom(core, idB)
        vm.setRomSession(RomCompatibility.verified(profileB, shaB), idB)
        assertFalse(vm.nuzlockeState.value!!.enabled)

        releaseFirstWrite.countDown()
        assertTrue(vm.awaitNuzlockePersistence(5_000L))

        // ROM A's encounter & enabled state must have flushed completely to disk without being dropped.
        val persistedA = store.loadOrNull(hnsSha)
        assertNotNull(persistedA)
        assertTrue(persistedA!!.enabled)
        // The switch broke the battle off, so its encounter is left for manual resolution.
        assertEquals(EncounterOutcome.PENDING, persistedA.encounters["0:16"]?.outcome)
    }

    @Test
    fun failedWritePreservesLastGoodFileOnDiskAndReportsFailure() {
        val dir = tempFolder.newFolder("atomic_failure")
        val failFsync = AtomicBoolean(false)
        val failMove = AtomicBoolean(false)

        val store = NuzlockeStore(dir, object : NuzlockeStore.FileOps {
            override fun forceFile(channel: FileChannel) {
                if (failFsync.get()) throw IOException("simulated fsync failure")
                NuzlockeStore.DefaultFileOps.forceFile(channel)
            }

            override fun atomicMove(source: Path, target: Path) {
                if (failMove.get()) throw IOException("simulated atomic move failure")
                NuzlockeStore.DefaultFileOps.atomicMove(source, target)
            }

            override fun forceDir(dirPath: Path) {
                NuzlockeStore.DefaultFileOps.forceDir(dirPath)
            }
        })

        val goodState = NuzlockeRunState(
            romSha256 = shaA,
            enabled = true,
            levelCap = 18,
            encounters = linkedMapOf(
                "0:16" to AreaEncounter("0:16", "Route 101", 263, "Zigzagoon", 3, EncounterOutcome.CAUGHT, 1000L)
            )
        )
        assertTrue(store.saveResult(shaA, goodState).isSuccess)
        val targetFile = store.fileForRom(shaA)!!
        val goodBytes = targetFile.readBytes()

        // 1. fsync failure must report failure, clean .tmp, and preserve last good file.
        val nextState = goodState.copy(levelCap = 42)
        failFsync.set(true)
        val fsyncFailure = store.saveResult(shaA, nextState)
        assertTrue(fsyncFailure.isFailure)
        assertFalse(store.save(shaA, nextState))
        assertFalse(File(dir, "${targetFile.name}.tmp").exists())
        assertArrayEquals(goodBytes, targetFile.readBytes())
        assertEquals(goodState, store.load(shaA))

        // 2. atomic move failure must NOT fall back to non-atomic move; preserves last good file.
        failFsync.set(false)
        failMove.set(true)
        val moveFailure = store.saveResult(shaA, nextState)
        assertTrue(moveFailure.isFailure)
        assertFalse(File(dir, "${targetFile.name}.tmp").exists())
        assertArrayEquals(goodBytes, targetFile.readBytes())
        assertEquals(goodState, store.load(shaA))

        // 3. CompanionViewModel surfaces persistence errors and clears on next successful write or ROM switch.
        val profileA = RomHackProfile(
            id = "synth-a", name = "Synth A", baseGame = "Emerald", gameId = 1,
            sha256Hashes = listOf(shaA), isVerified = true, memoryLayoutVerified = true
        )
        val idA = RomIdentity(shaA, "Synth A")
        val vm = CompanionViewModel(nuzlockeStore = store)
        vm.setRomSession(RomCompatibility.verified(profileA, shaA), idA)

        vm.setNuzlockeLevelCap(50)
        assertTrue(vm.awaitNuzlockePersistence(5_000L))
        assertNotNull(vm.nuzlockePersistenceError.value)
        assertArrayEquals(goodBytes, targetFile.readBytes())

        // Clearing failure: next successful save clears error.
        failMove.set(false)
        vm.setNuzlockeLevelCap(55)
        assertTrue(vm.awaitNuzlockePersistence(5_000L))
        assertNull(vm.nuzlockePersistenceError.value)
        assertEquals(55, store.load(shaA).levelCap)

        // Also cleared on ROM switch.
        failMove.set(true)
        vm.setNuzlockeLevelCap(60)
        assertTrue(vm.awaitNuzlockePersistence(5_000L))
        assertNotNull(vm.nuzlockePersistenceError.value)
        vm.setRomIdentity(RomIdentity(shaB, "Synth B"))
        assertNull(vm.nuzlockePersistenceError.value)

        // Switching back to ROM A must restore BOTH the retained unsaved snapshot AND the error
        // until a newer save for ROM A succeeds.
        vm.setRomSession(RomCompatibility.verified(profileA, shaA), idA)
        assertEquals(60, vm.nuzlockeState.value!!.levelCap)
        assertNotNull(vm.nuzlockePersistenceError.value)
        assertEquals(55, store.load(shaA).levelCap)

        // Recreating CompanionViewModel against the same store directory also sees the retained
        // snapshot and error, and a new save succeeds monotonically without colliding revisions.
        val recreatedVm = CompanionViewModel(nuzlockeStore = NuzlockeStore(dir, store.let {
            object : NuzlockeStore.FileOps {
                override fun forceFile(channel: FileChannel) = NuzlockeStore.DefaultFileOps.forceFile(channel)
                override fun atomicMove(source: Path, target: Path) {
                    if (failMove.get()) throw IOException("simulated atomic move failure")
                    NuzlockeStore.DefaultFileOps.atomicMove(source, target)
                }
                override fun forceDir(dirPath: Path) = NuzlockeStore.DefaultFileOps.forceDir(dirPath)
            }
        }))
        recreatedVm.setRomSession(RomCompatibility.verified(profileA, shaA), idA)
        assertEquals(60, recreatedVm.nuzlockeState.value!!.levelCap)
        assertNotNull(recreatedVm.nuzlockePersistenceError.value)

        failMove.set(false)
        recreatedVm.setNuzlockeLevelCap(70)
        assertTrue(recreatedVm.awaitNuzlockePersistence(5_000L))
        assertNull(recreatedVm.nuzlockePersistenceError.value)
        assertEquals(70, store.load(shaA).levelCap)
        val sharedQueue = NuzlockeWriteQueue.sharedFor(store)
        assertNull(sharedQueue.latestStateForRom(shaA))
        assertNull(sharedQueue.lastErrorForRom(shaA))
    }

    @Test
    fun sharedWriteQueueSerializesRecreatedViewModelsAndRunsCallbacksBeforeAwaitIdleReturns() {
        val dirA = tempFolder.newFolder("shared_queue_a")
        val dirB = tempFolder.newFolder("shared_queue_b")
        val storeA1 = NuzlockeStore(dirA)
        val storeA2 = NuzlockeStore(File(dirA, "."))
        val storeB = NuzlockeStore(dirB)

        val shared1 = NuzlockeWriteQueue.sharedFor(storeA1)
        val shared2 = NuzlockeWriteQueue.sharedFor(storeA2)
        val isolated = NuzlockeWriteQueue.sharedFor(storeB)
        assertTrue(shared1 === shared2)
        assertFalse(shared1 === isolated)

        // Activity recreation while a write is still blocked in-flight shares queue & monotonic revisions.
        val firstWriteEntered = CountDownLatch(1)
        val releaseFirstWrite = CountDownLatch(1)
        val gated = AtomicBoolean(true)
        val gatedDir = tempFolder.newFolder("recreate_race")
        val gatedStore = NuzlockeStore(gatedDir, object : NuzlockeStore.FileOps {
            override fun forceFile(channel: FileChannel) {
                if (gated.compareAndSet(true, false)) {
                    firstWriteEntered.countDown()
                    assertTrue(releaseFirstWrite.await(5, TimeUnit.SECONDS))
                }
                NuzlockeStore.DefaultFileOps.forceFile(channel)
            }
            override fun atomicMove(source: Path, target: Path) =
                NuzlockeStore.DefaultFileOps.atomicMove(source, target)
            override fun forceDir(dirPath: Path) =
                NuzlockeStore.DefaultFileOps.forceDir(dirPath)
        })

        val profileA = RomHackProfile(
            id = "synth-a", name = "Synth A", baseGame = "Emerald", gameId = 1,
            sha256Hashes = listOf(shaA), isVerified = true, memoryLayoutVerified = true
        )
        val idA = RomIdentity(shaA, "Synth A")

        val vm1 = CompanionViewModel(nuzlockeStore = gatedStore)
        vm1.setRomSession(RomCompatibility.verified(profileA, shaA), idA)
        vm1.setNuzlockeLevelCap(11)
        assertTrue(firstWriteEntered.await(5, TimeUnit.SECONDS))

        // Recreate ViewModel while vm1's write is in-flight; vm2 inherits the pending snapshot
        // and enqueues a higher revision onto the same serialized queue.
        val vm2 = CompanionViewModel(nuzlockeStore = gatedStore)
        vm2.setRomSession(RomCompatibility.verified(profileA, shaA), idA)
        assertEquals(11, vm2.nuzlockeState.value!!.levelCap)
        vm2.setNuzlockeLevelCap(22)

        releaseFirstWrite.countDown()
        assertTrue(vm2.awaitNuzlockePersistence(5_000L))
        assertEquals(22, gatedStore.load(shaA).levelCap)

        // awaitIdle() must not return until after completion callbacks finish publishing.
        val callbackPublished = AtomicBoolean(false)
        val directQueue = NuzlockeWriteQueue()
        assertTrue(
            directQueue.enqueue(storeB, shaB, 1L, NuzlockeRunState(shaB, enabled = true)) { _, _, _ ->
                Thread.sleep(50L)
                callbackPublished.set(true)
            }
        )
        assertTrue(directQueue.awaitIdle(5_000L))
        assertTrue("awaitIdle must wait for completion callback to finish", callbackPublished.get())
    }

    @Test
    fun loadRejectsMismatchedEmbeddedShaAndSaveRefusesCrossRomWrite() {
        val dir = tempFolder.newFolder("cross_rom_isolation")
        val store = NuzlockeStore(dir)

        val stateB = NuzlockeRunState(
            romSha256 = shaB,
            enabled = true,
            dupesClause = false,
            levelCap = 35,
            encounters = linkedMapOf(
                "0:17" to AreaEncounter("0:17", "Route 102", 265, "Wurmple", 4, EncounterOutcome.CAUGHT, 2222L)
            )
        )
        assertTrue(store.save(shaB, stateB))
        val fileB = store.fileForRom(shaB)!!
        val originalBBytes = fileB.readBytes()

        // Tamper ROM A's file so its embedded romSha256 points to ROM B.
        val fileA = store.fileForRom(shaA)!!
        fileA.writeText(store.encode(stateB))

        // load(shaA) must reject the mismatched file and return clean default for ROM A.
        assertNull(store.loadOrNull(shaA))
        assertEquals(NuzlockeRunState(romSha256 = shaA), store.load(shaA))

        // save(shaA, stateWithShaB) must refuse without touching ROM B's file or writing ROM A.
        val tamperedBeforeSave = fileA.readBytes()
        val saveAttempt = store.saveResult(shaA, stateB)
        assertTrue(saveAttempt.isFailure)
        assertFalse(store.save(shaA, stateB))
        assertArrayEquals(originalBBytes, fileB.readBytes())
        assertArrayEquals(tamperedBeforeSave, fileA.readBytes())

        // Invalid / non-canonical SHA keys also fail closed.
        assertNull(store.fileForRom("../evil"))
        assertNull(store.loadOrNull("not-a-sha"))
        assertFalse(store.save("not-a-sha", stateB))
    }

    @Test
    fun strictValidationAcceptsOnlyCompleteWellTypedRuns() {
        val store = NuzlockeStore(tempFolder.newFolder("strict"))
        val full = NuzlockeRunState(
            shaA, enabled = true, levelCap = 55,
            levelCapMode = LevelCapMode.PROFILE_GYM_PROGRESSION, preset = NuzlockePreset.HARDCORE,
            manualBadges = 6, capTableId = "firered",
            encounters = mapOf("0:17" to AreaEncounter("0:17", "Route 102", 265, "Wurmple", 4, EncounterOutcome.CAUGHT, 1_700_000_000_000)),
            fallen = mapOf("1:2" to FallenMon("1:2", 265, "Wurmple", "", 5, "Route 102", 0))
        )
        val valid = store.encode(full)
        fun check(json: String) = NuzlockeStore.validateStrictJson(json, shaA)
        assertTrue(check(valid))
        assertTrue(check(store.encode(NuzlockeRunState(shaA))))
        val legacy = org.json.JSONObject(valid).apply {
            for (key in listOf("levelCapMode", "preset", "manualBadges", "capTableId")) remove(key)
        }.toString()
        assertTrue(check(legacy))
        assertEquals(LevelCapMode.CUSTOM, store.decode(legacy, shaA)?.levelCapMode)
        assertEquals(full.copy(fallen = full.fallen.mapValues { (_, mon) -> mon.copy(nickname = mon.speciesName) }),
            store.decode(valid, shaA))
        assertFalse(NuzlockeStore.validateStrictJson(valid, shaB))
        fun with(path: List<Any>, value: Any?): String {
            val root = org.json.JSONObject(valid)
            var node: Any = root
            for (step in path.dropLast(1)) node = if (node is org.json.JSONObject) node.get(step as String) else (node as org.json.JSONArray).get(step as Int)
            (node as org.json.JSONObject).run { if (value == null) remove(path.last() as String) else put(path.last() as String, value) }
            return root.toString()
        }
        val nil = org.json.JSONObject.NULL
        val bad = listOf(
            listOf("schemaVersion") to listOf(null, 2, "1"), listOf("romSha256") to listOf(null, shaB, 1),
            listOf("enabled") to listOf(null, "true", 1, nil), listOf("dupesClause") to listOf(null, "false", nil),
            listOf("levelCap") to listOf(null, 0, -1, "55", 5.5, true), listOf("encounters") to listOf(null, "bad", nil, 1),
            listOf("levelCapMode") to listOf(null, "OTHER", nil, 1), listOf("preset") to listOf(null, "OTHER", nil, 1),
            listOf("manualBadges") to listOf(-1, 9, "6", 6.5, nil), listOf("capTableId") to listOf("", " ", 1, nil),
            listOf("fallen") to listOf(null, 42, "bad", nil), listOf("unknown") to listOf(1),
            listOf("encounters", 0, "areaKey") to listOf(null, "", 1), listOf("encounters", 0, "outcome") to listOf(null, "WON", 1),
            listOf("encounters", 0, "speciesId") to listOf(null, 0, "265"), listOf("encounters", 0, "level") to listOf(null, -1, "4"),
            listOf("encounters", 0, "recordedAtMs") to listOf(null, -1, "1"), listOf("encounters", 0, "extra") to listOf(1),
            listOf("fallen", 0, "monKey") to listOf(null, " ", 2), listOf("fallen", 0, "nickname") to listOf(null, 1, nil)
        )
        for ((path, values) in bad) for (value in values) assertFalse("$path = $value", check(with(path, value)))
        // Entries that are not objects, a repeated key that decoding would merge, and trailing data.
        assertFalse(check(org.json.JSONObject(valid).put("fallen", org.json.JSONArray("[1]")).toString()))
        val twice = org.json.JSONObject(valid).apply { getJSONArray("fallen").run { put(getJSONObject(0)) } }
        assertFalse(check(twice.toString()))
        assertFalse(check("$valid {}"))
        // Text `JSONTokener` reads as this same complete run although it is not JSON.
        val lenient = listOf(
            valid.replace("\"enabled\"", "enabled"), valid.replace("\"enabled\"", "'enabled'"), valid.replace("\"Wurmple\"", "'Wurmple'"),
            valid.replace("\"Wurmple\"", "Wurmple"), "// run\n$valid", "$valid /* end */", valid.replace("true", "TRUE"),
            valid.trimEnd().dropLast(1) + ",}", valid.replaceFirst(",", ";")
        )
        for (json in lenient) {
            assertTrue(json != valid)
            assertFalse(json, check(json))
        }
        assertFalse(check(""))
    }

    private fun testMon(species: Int, pid: Long, level: Int = 5) = ParsedPokemon(
        isValid = true, isEmpty = false, pid = pid, tid = 123, sid = 456,
        nickname = "", otName = "Red", species = species, heldItem = 0,
        level = level, nature = 0, natureName = "Hardy", isShiny = false, abilitySlot = 0,
        isEgg = false, friendship = 70, experience = 100L,
        hpIv = 10, attackIv = 10, defenseIv = 10, speedIv = 10, spAttackIv = 10, spDefenseIv = 10,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = intArrayOf(33, 0, 0, 0), pp = intArrayOf(35, 0, 0, 0),
        currentHp = 20, maxHp = 20, attack = 10, defense = 10, speed = 10, spAttack = 10, spDefense = 10,
        statusCondition = 0L
    )
}
