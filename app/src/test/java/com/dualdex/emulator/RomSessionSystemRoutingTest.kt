package com.dualdex.emulator

import org.junit.Assert.assertEquals
import org.junit.Test

class RomSessionSystemRoutingTest {

    private val hash = "ab".repeat(32)

    @Test
    fun gbaSourcesKeepTheExistingCacheFileName() {
        for (source in listOf(
            "Emerald.gba", "EMERALD.GBA", "Emerald.agb", "Emerald.bin",
            "/sd/roms/Emerald.gba", "file:///sd/roms/Emerald.gba",
            "content://prov/tree/primary%3AROMs/document/primary%3AROMs%2FEmerald.gba"
        )) {
            assertEquals(source, "$hash.gba", RomSessionManager.cachedRomFileName(hash, source))
        }
    }

    @Test
    fun otherSystemsCacheUnderTheirCanonicalExtension() {
        assertEquals("$hash.gb", RomSessionManager.cachedRomFileName(hash, "Red.gb"))
        assertEquals("$hash.gb", RomSessionManager.cachedRomFileName(hash, "/sd/roms/Red.SGB"))
        assertEquals("$hash.gbc", RomSessionManager.cachedRomFileName(hash, "Pokemon.Crystal.gbc"))
        assertEquals(
            "$hash.gbc",
            RomSessionManager.cachedRomFileName(hash, "content://prov/document/primary%3AROMs%2FCrystal.GBC")
        )
        assertEquals("$hash.nds", RomSessionManager.cachedRomFileName(hash, "file:///sd/roms/Platinum.nds"))
    }

    @Test
    fun unknownOrMissingSourceNamesFallBackToGba() {
        for (source in listOf(
            null, "", "  ", "Emerald", "Emerald.sav", "Emerald.gbc.bak", "incoming_1.tmp", ".gbc",
            "content://prov/document/msf%3A1234"
        )) {
            assertEquals("$source", "$hash.gba", RomSessionManager.cachedRomFileName(hash, source))
        }
    }
}
