package com.dualdex.emulator

import com.dualdex.emulator.RomSaveIntegrityTest.Companion.HASH_A
import com.dualdex.emulator.RomSaveIntegrityTest.Companion.HASH_B
import com.dualdex.emulator.RomSaveIntegrityTest.Companion.STATE_SIZE_256K
import com.dualdex.emulator.storage.SaveStateFiles
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

/** A Quick Save/Load still waiting to run must not touch a core its session has since lost. */
class QuickStateShortcutOwnershipTest {
    private lateinit var dir: File
    private lateinit var bridge: RomSaveIntegrityTest.TestCoreBridge
    private lateinit var manager: SaveStateManager
    private val rom = RomIdentity.create(HASH_A, "FireRed")
    private val owner = CoreOwner()
    private val session = Any()
    private val requests = listOf(DesktopShortcut.QUICK_SAVE, DesktopShortcut.QUICK_LOAD)

    @Before fun setUp() {
        dir = Files.createTempDirectory("dualdex_quick_state_").toFile()
        bridge = RomSaveIntegrityTest.TestCoreBridge()
        manager = SaveStateManager(customBaseDir = dir, coreBridge = bridge)
        manager.setActiveGame(rom)
        owner.claim(session)
    }

    @After fun tearDown() { dir.deleteRecursively() }

    private fun run(request: DesktopShortcut) =
        QuickStateShortcut.run(manager, rom, request) { owner.isOwner(session) }

    /** Starts [request], holds it at the save lock while [meanwhile] runs, then lets it finish. */
    private fun runDelayed(request: DesktopShortcut, meanwhile: () -> Unit): String? {
        val result = AtomicReference<String?>("did not finish")
        val worker = Thread { result.set(run(request)) }.apply { isDaemon = true }
        synchronized(SaveStateManager.globalSaveLock) {
            worker.start()
            val deadline = System.nanoTime() + 10_000_000_000L
            while (worker.state != Thread.State.BLOCKED) {
                assertTrue("shortcut never reached the save lock", System.nanoTime() < deadline)
                Thread.sleep(1)
            }
            meanwhile()
        }
        worker.join(10_000)
        assertFalse("shortcut hung", worker.isAlive)
        return result.get()
    }

    private fun quickSaveFile() = manager.getCanonicalFile(rom, SaveStateFiles.QUICK_SAVE)

    @Test fun aDelayedShortcutIsRefusedAfterASameRomSessionTakesTheCore() {
        val saved = ByteArray(STATE_SIZE_256K) { 7 }
        quickSaveFile().writeBytes(saved)
        for (request in requests) {
            owner.claim(session)
            bridge.events.clear()
            val message = runDelayed(request) {
                owner.claim(Any())
                manager.setActiveGame(rom) // The hash still matches; only ownership tells them apart.
            }
            assertNull("$request", message)
            assertEquals("$request touched the core", emptyList<String>(), bridge.events.toList())
            assertArrayEquals("$request changed the quick save", saved, quickSaveFile().readBytes())
        }
    }

    @Test fun aDelayedShortcutIsRefusedAfterItsOwnSessionSwitchesRom() {
        quickSaveFile().writeBytes(ByteArray(STATE_SIZE_256K) { 7 })
        for (request in requests) {
            manager.setActiveGame(rom)
            bridge.events.clear()
            val message = runDelayed(request) { manager.setActiveGame(RomIdentity.create(HASH_B, "Emerald")) }
            assertNotEquals("Quick saved", message)
            assertNotEquals("Quick loaded", message)
            assertEquals("$request touched the core", emptyList<String>(), bridge.events.toList())
        }
    }

    @Test fun aDelayedShortcutStillRunsForTheOwningSession() {
        assertEquals("Quick saved", runDelayed(DesktopShortcut.QUICK_SAVE) {})
        assertTrue(quickSaveFile().exists())
        assertEquals("Quick loaded", runDelayed(DesktopShortcut.QUICK_LOAD) {})
        assertTrue(bridge.events.any { it.startsWith("loadState:") })
    }

    @Test fun ownershipIsCheckedUnderTheSaveLock() {
        for (request in requests) {
            var locked = false
            assertNull(QuickStateShortcut.run(manager, rom, request) {
                locked = Thread.holdsLock(SaveStateManager.globalSaveLock)
                false
            })
            assertTrue("$request", locked)
        }
    }
}
