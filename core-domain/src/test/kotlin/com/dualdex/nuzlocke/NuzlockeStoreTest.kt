package com.dualdex.nuzlocke

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(NuzlockeStoreTestApi::class)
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

        val queue = NuzlockeWriteQueue.sharedFor(store)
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

    /** A second queue for one directory would restart its revisions and overwrite newer snapshots. */
    @Test
    fun queuesCannotBeConstructedDirectly() {
        // Kotlin adds a synthetic public constructor so that the companion can reach the private one.
        assertTrue(NuzlockeWriteQueue::class.java.constructors.all { it.isSynthetic })
        val dir = tempFolder.newFolder("one_queue")
        assertSame(NuzlockeWriteQueue.sharedFor(NuzlockeStore(dir)), NuzlockeWriteQueue.sharedFor(NuzlockeStore(dir)))
    }

    /** Another directory's queue has its own revisions, so it must not write to this one. */
    @Test
    fun queueRejectsStoresOfAnotherDirectory() {
        val dirA = tempFolder.newFolder("bound_a")
        val storeA = NuzlockeStore(dirA)
        val storeB = NuzlockeStore(tempFolder.newFolder("bound_b"))
        val qa = NuzlockeWriteQueue.sharedFor(storeA)
        val qb = NuzlockeWriteQueue.sharedFor(storeB)
        val newer = NuzlockeRunState(shaA, enabled = true, levelCap = 52)
        val older = NuzlockeRunState(shaA, enabled = true, levelCap = 38)

        assertTrue(qa.enqueue(storeA, shaA, revision = 2L, state = newer))
        assertTrue(qa.awaitIdle(5_000L))
        assertFalse(qa.enqueue(storeA, shaA, revision = 1L, state = older))
        assertThrows(IllegalArgumentException::class.java) { qb.enqueue(storeA, shaA, revision = 1L, state = older) }
        assertThrows(IllegalArgumentException::class.java) { qb.enqueueLatest(storeA, shaA, older) }
        assertThrows(IllegalArgumentException::class.java) { qb.claimRun(storeA, shaA, Any()) }
        assertTrue(qb.awaitIdle(5_000L))
        assertEquals(52, storeA.load(shaA).levelCap)

        // The rejected calls left no trace in qb, and another path to the bound directory is accepted.
        assertNull(qb.latestStateForRom(shaA))
        assertEquals(1L, qb.enqueueLatest(storeB, shaA, older))
        assertEquals(3L, qa.enqueueLatest(NuzlockeStore(File(dirA, ".")), shaA, newer))
        assertTrue(qa.awaitIdle(5_000L) && qb.awaitIdle(5_000L))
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
}
