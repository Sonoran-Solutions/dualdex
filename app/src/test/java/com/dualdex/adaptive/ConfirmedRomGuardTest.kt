package com.dualdex.adaptive

import com.dualdex.companion.ui.RomBoundAction
import com.dualdex.emulator.CoreOwner
import com.dualdex.emulator.RomIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmedRomGuardTest {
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
}
