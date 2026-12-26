package com.dualdex.cheats

import com.dualdex.emulator.CoreLocator
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.RomSessionManager
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.SwitchResult
import com.dualdex.retroachievements.RaHardcorePolicy
import com.dualdex.system.SystemId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class CheatRaHardcoreExclusionTest {
    private val rom = RomIdentity.create("1".repeat(64), "Synthetic")
    private val custom = CheatItem(id = "custom", name = "User code", code = "82025840 0044", enabled = true)
    private val preset = custom.copy(id = "synthetic-only", isPreset = true)

    /** Models the core: which cheats are live right now, plus every call in order. */
    private class Bridge : LibretroCoreBridge {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val live: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var onSet: (() -> Unit)? = null
        override fun loadRom(romPath: String): Boolean { calls += "load"; return true }
        override fun unloadRom() = true
        override fun flushSaveRam(savePath: String): Boolean {
            File(savePath).writeBytes(ByteArray(getSaveRamSize().toInt())); return true
        }
        override fun saveState(statePath: String): Boolean {
            File(statePath).writeBytes(ByteArray(getSaveStateSize().toInt())); return true
        }
        override fun cheatReset() { calls += "reset"; live.clear() }
        override fun cheatSet(index: Int, enabled: Boolean, code: String) {
            onSet?.invoke(); calls += "set"; live += code
        }
    }

    private val bridge = Bridge()
    private val core = LibretroCoreCoordinator(bridge)
    private val storage = ConcurrentHashMap<String, String>()
    private val policy = CheatPresetPolicy(mapOf(rom.sha256 to listOf(preset)))
    private val manager = CheatManager(memoryStorage = storage, coreCoordinator = core, presetPolicy = policy)

    private fun bind() = core.executeExclusive { core.loadRom(rom.sha256); core.bindCheatRom(rom) }
    private fun hardcore(on: Boolean) = core.executeExclusive { core.setRaHardcoreLocked(on) }

    private fun everyMutation(m: CheatManager) = listOf(
        "apply" to { m.applyCheats(rom) },
        "add enabled" to { m.addCheat(rom, custom.copy(id = "new")) },
        "add disabled" to { m.addCheat(rom, custom.copy(id = "new", enabled = false)) },
        "update" to { m.updateCheat(rom, custom.copy(name = "Changed")) },
        "toggle on" to { m.toggleCheat(rom, custom.id, true) },
        "toggle off" to { m.toggleCheat(rom, custom.id, false) },
        "delete" to { m.deleteCheat(rom, custom.id) },
        "disable all" to { m.disableAllCheats(rom) },
        "save" to { m.saveCheats(rom, emptyList()) },
        "import" to { m.importCheats(rom, listOf(custom.copy(name = "Imported"))) },
        "presets" to { m.loadPresets(rom) }
    )

    private fun assertEverythingBlocked(m: CheatManager) {
        val saved = storage.toMap()
        for ((name, operation) in everyMutation(m)) {
            bridge.calls.clear()
            assertEquals(name, CheatResult(false, CheatManager.HARDCORE_BLOCKED), operation())
            assertEquals("$name must only reset", listOf("reset"), bridge.calls.toList())
            assertEquals("$name must keep saved cheats", saved, storage.toMap())
        }
        assertTrue(m.resetToDefaultPresets(rom).isEmpty())
        assertEquals(saved, storage.toMap())
        assertTrue(bridge.live.isEmpty())
    }

    @Test fun enteringHardcoreClearsLiveCheatsAndLeavingKeepsThemSaved() {
        bind()
        assertTrue(manager.addCheat(rom, custom).accepted)
        assertEquals(listOf(custom.code), bridge.live.toList())
        val saved = manager.getCheats(rom)
        bridge.calls.clear()

        // No cheat-manager call is involved: the transition itself must clear the core.
        hardcore(true)
        assertEquals(listOf("reset"), bridge.calls.toList())
        assertTrue(bridge.live.isEmpty())
        hardcore(true)
        assertEquals("staying in Hardcore is not a transition", 1, bridge.calls.size)

        assertEverythingBlocked(manager)
        assertEquals(saved, manager.getCheats(rom))
        assertEquals("export stays available", 1, manager.exportCheats(rom, CheatExchangeFormat.CHT)!!.exported)

        hardcore(false)
        assertTrue(bridge.live.isEmpty())
        assertTrue(manager.applyCheats(rom).accepted)
        assertEquals(listOf(custom.code), bridge.live.toList())
    }

    @Test fun injectedProviderCanOnlyTightenTheLivePolicy() {
        bind()
        assertTrue(manager.addCheat(rom, custom).accepted)
        val strict = CheatManager(memoryStorage = storage, coreCoordinator = core, presetPolicy = policy,
            hardcorePolicyProvider = { RaHardcorePolicy(isHardcoreActive = true) })
        assertEverythingBlocked(strict)
        hardcore(true)
        assertEverythingBlocked(manager) // Its default provider reports Softcore.
    }

    @Test fun hardcoreResetsEvenForAStaleRom() {
        core.executeExclusive { core.loadRom("other") }
        hardcore(true)
        bridge.calls.clear()
        assertEquals(CheatManager.HARDCORE_BLOCKED, manager.applyCheats(rom).message)
        assertEquals(listOf("reset"), bridge.calls.toList())
    }

    @Test fun hardcoreBlocksRomLoadAndCheatEnableOnEveryConsole() = runBlocking {
        val dir = Files.createTempDirectory("cheat-hardcore-load").toFile()
        try {
            val libDir = File(dir, "lib").apply { mkdirs() }
            File(libDir, CoreLocator.MELONDSDS_CORE_FILENAME).writeText("fake core for Bridge")
            val sessions = RomSessionManager(
                saveStateManager = SaveStateManager(customBaseDir = File(dir, "saves"), coreBridge = bridge,
                    customCoordinator = core),
                cheatManager = manager, customCoordinator = core, coreBridge = bridge,
                customRomCacheDir = File(dir, "cache"), nativeLibDir = libDir
            )
            for (system in SystemId.entries) {
                val file = File(dir, "synthetic.${system.id}").apply {
                    // Distinct hashes and a readable zero-filled NDS header.
                    writeBytes(ByteArray(1024 + system.ordinal))
                }
                val identity = RomIdentity.fromFile(file, "Synthetic")
                val code = when (system) {
                    SystemId.GBA -> custom.code
                    SystemId.GB, SystemId.GBC -> "010116D0"
                    SystemId.NDS -> "02000000 00000001"
                }
                val entry = custom.copy(code = code)
                val disabledEntry = entry.copy(id = "disabled", enabled = false)
                assertTrue(manager.saveCheats(identity, listOf(entry, disabledEntry)).accepted)
                val saved = storage.toMap()

                core.armRaHardcore(true)
                bridge.calls.clear()
                val loaded = sessions.switchRomFile(file, emptyList(), "Synthetic")
                assertTrue("$system: $loaded", loaded is SwitchResult.Success)
                assertEquals(system, core.raSession.rom?.system)
                assertFalse(core.raSession.policy.mayUseCheats)
                assertEquals(CheatSystem.of(system), manager.systemFor(identity))
                assertEquals("reset", bridge.calls.last())
                assertFalse("$system loaded a cheat in Hardcore", "set" in bridge.calls)

                bridge.calls.clear()
                assertEquals(
                    CheatManager.HARDCORE_BLOCKED,
                    manager.toggleCheat(identity, disabledEntry.id, true).message
                )
                assertEquals(CheatManager.HARDCORE_BLOCKED, manager.applyCheats(identity).message)
                core.cheatSet(0, true, code)
                core.cheatSet(1, false, code)
                assertEquals(listOf("reset", "reset"), bridge.calls.toList())
                assertTrue(bridge.live.isEmpty())
                assertEquals(saved, storage.toMap())

                core.armRaHardcore(false)
                assertTrue(sessions.switchRomFile(file, emptyList(), "Synthetic") is SwitchResult.Success)
                assertEquals(listOf(code), bridge.live.toList())
                hardcore(true)
                assertTrue("$system kept a live cheat on activation", bridge.live.isEmpty())
                hardcore(false)
            }
        } finally {
            core.cleanup()
            dir.deleteRecursively()
        }
    }

    private fun runWorkers(vararg workers: () -> Unit) {
        val failures = ConcurrentLinkedQueue<Throwable>()
        val threads = workers.map { work -> Thread { try { work() } catch (t: Throwable) { failures += t } } }
        threads.forEach { it.isDaemon = true; it.start() }
        threads.forEach { it.join(20_000) }
        assertTrue("deadlocked: ${threads.filter { it.isAlive }.map { it.stackTrace.toList() }}", threads.none { it.isAlive })
        assertTrue("$failures", failures.isEmpty())
    }

    /** The transition waits for an apply already in progress, then clears what it dispatched. */
    @Test fun transitionDuringApplyWaitsThenClears() {
        bind()
        assertTrue(manager.addCheat(rom, custom).accepted)
        val setting = CountDownLatch(1)
        val release = CountDownLatch(1)
        bridge.onSet = { setting.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        val applied = AtomicReference<CheatResult>()
        runWorkers(
            { applied.set(manager.applyCheats(rom)) },
            {
                check(setting.await(5, TimeUnit.SECONDS))
                val transition = Thread { hardcore(true) }.apply { start() }
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (!core.lock.hasQueuedThread(transition) && System.nanoTime() < deadline) Thread.yield()
                val queued = core.lock.hasQueuedThread(transition)
                val early = core.raHardcorePolicy.isHardcoreActive
                release.countDown()
                transition.join(5_000)
                assertTrue("transition must queue on the core lock", queued)
                assertFalse(early)
            }
        )
        assertTrue(applied.get().accepted)
        assertTrue(core.raHardcorePolicy.isHardcoreActive)
        assertEquals("reset", bridge.calls.last())
        assertTrue(bridge.live.isEmpty())
    }

    /** Mode flips, edits through two managers and policy reads together: no lock inversion, and
     * whenever Hardcore is observed under the core lock the core holds no cheat. */
    @Test fun concurrentTransitionsNeverLeaveACheatLiveInHardcore() {
        bind()
        assertTrue(manager.addCheat(rom, custom).accepted)
        val second = CheatManager(memoryStorage = storage, coreCoordinator = core, presetPolicy = policy)
        val rounds = 200
        runWorkers(
            { repeat(rounds) { hardcore(it % 2 == 0) } },
            { repeat(rounds) { manager.toggleCheat(rom, custom.id, true) } },
            { repeat(rounds) { second.applyCheats(rom); second.getCheats(rom) } },
            {
                repeat(rounds) {
                    core.executeExclusive {
                        if (core.raHardcorePolicy.isHardcoreActive) assertTrue(bridge.live.isEmpty())
                    }
                }
            }
        )
        hardcore(true)
        assertTrue(bridge.live.isEmpty())
        assertTrue(manager.getCheats(rom).any { it.id == custom.id && it.enabled })
    }

    @Test fun policyProviderRunsBeforeTheSharedStorageLockIsTaken() {
        // If it ran inside the storage lock, a provider blocked here would stall every manager.
        val inProvider = CountDownLatch(1)
        val release = CountDownLatch(1)
        bind()
        val blocked = CheatManager(memoryStorage = storage, coreCoordinator = core, hardcorePolicyProvider = {
            inProvider.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            RaHardcorePolicy()
        })
        val independent = CheatManager(memoryStorage = ConcurrentHashMap(), coreCoordinator = LibretroCoreCoordinator(Bridge()))
        runWorkers(
            { blocked.applyCheats(rom) },
            {
                check(inProvider.await(5, TimeUnit.SECONDS))
                val done = CountDownLatch(1)
                Thread { independent.getCheats(rom); done.countDown() }.apply { isDaemon = true }.start()
                val finished = done.await(3, TimeUnit.SECONDS)
                release.countDown()
                assertTrue("provider must not run under the storage lock", finished)
            }
        )
    }
}
