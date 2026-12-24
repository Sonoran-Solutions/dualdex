package com.dualdex.adaptive

import com.dualdex.companion.ui.RomBoundAction
import com.dualdex.emulator.CoreOwner
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.SaveStateManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ConfirmedRomGuardTest {
    @get:Rule val folder = TemporaryFolder()

    private val romA = RomIdentity("a".repeat(64), "A")
    private val romB = RomIdentity("b".repeat(64), "B")
    private val session = Any()
    private val core = CoreOwner().apply { claim(session) }
    private var active: RomIdentity? = romA
    private val loaded = mutableListOf<RomIdentity>()

    private fun load(confirmed: RomIdentity) =
        runOnConfirmedRom(confirmed, { active }, { core.isOwner(session) }) { loaded += it; "loaded" }

    @Test
    fun `loads the confirmed rom while nothing changed`() {
        assertEquals("loaded", load(romA))
        assertEquals(listOf(romA), loaded)
    }

    @Test
    fun `a rom switch between confirmation and execution loads nothing`() {
        val confirmed = romA
        val background = mutableListOf<() -> String?>()
        // The dialog's own check passes; the load itself only runs later, on another thread.
        RomBoundAction({ active == confirmed }, action = { background.add { load(confirmed) } }).confirm()
        active = romB
        assertNull(background.single().invoke())
        active = null
        assertNull(load(confirmed))
        assertTrue(loaded.isEmpty())
    }

    @Test
    fun `a session that lost the core loads nothing`() {
        core.claim(Any())
        assertNull(load(romA))
        assertTrue(loaded.isEmpty())
    }

    @Test
    fun `losing the core while waiting for the save lock refuses the stale quick load and save`() {
        val coreCalls = mutableListOf<String>()
        val manager = SaveStateManager(customBaseDir = folder.root, coreBridge = object : LibretroCoreBridge {
            override fun getSaveStateSize() = 32L
            override fun saveState(statePath: String): Boolean {
                coreCalls += "save"
                File(statePath).writeBytes(ByteArray(32))
                return true
            }
            override fun loadState(statePath: String): Boolean = coreCalls.add("load")
        })
        // The replacement session runs the same ROM, so the ROM checks alone cannot tell them apart.
        manager.setActiveGame(romA)
        val quickLoad = { rom: RomIdentity -> manager.quickLoadDetailed(rom).success }
        val quickSave = { rom: RomIdentity -> manager.quickSave(rom) }
        val owned = { core.isOwner(session) }
        assertEquals(true, runOnConfirmedRom(romA, { active }, owned, quickSave))
        assertEquals(true, runOnConfirmedRom(romA, { active }, owned, quickLoad))

        for (action in listOf(quickLoad, quickSave)) {
            core.claim(session)
            coreCalls.clear()
            var result: Boolean? = true
            val worker = Thread { result = runOnConfirmedRom(romA, { active }, owned, action) }
            synchronized(SaveStateManager.globalSaveLock) {
                worker.start()
                val deadline = System.nanoTime() + 10_000_000_000L
                while (worker.state != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.sleep(1)
                assertEquals(Thread.State.BLOCKED, worker.state)
                core.claim(Any())
            }
            worker.join(10_000L)
            assertFalse(worker.isAlive)
            assertNull(result)
            assertEquals(emptyList<String>(), coreCalls)
        }
    }
}
