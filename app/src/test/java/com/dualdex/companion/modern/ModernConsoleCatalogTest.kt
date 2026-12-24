package com.dualdex.companion.modern

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModernConsoleCatalogTest {
    @Test
    fun `covers the eight supported games`() {
        assertEquals(listOf("xy", "oras", "sm", "usum", "swsh", "bdsp", "sv", "champions"), ModernConsoleCatalog.games.map { it.id })
        assertEquals(4, ModernConsoleCatalog.games.count { it.platform == ModernPlatform.NINTENDO_3DS })
        assertNull(ModernConsoleCatalog.find("bw"))
    }

    @Test
    fun `every game is manual import only and says so`() {
        for (game in ModernConsoleCatalog.games) assertEquals(ModernSupportLevel.LEVEL_1_MANUAL_IMPORT, game.supportLevel)
        assertEquals(1, ModernSupportLevel.values().size)
        assertTrue(ModernSupportLevel.LEVEL_1_MANUAL_IMPORT.userDescription.contains("does not read this game's memory"))
    }

    @Test
    fun `import format and calculator generation agree`() {
        for (game in ModernConsoleCatalog.games) {
            game.pkFormat?.let { assertEquals(game.id, game.calculatorGeneration, it.generation) }
            assertNotNull("${game.id} must state its import limitation", game.limitation)
        }
        val champions = ModernConsoleCatalog.find("champions")!!
        assertEquals(ModernStatSystem.CHAMPIONS_STAT_POINTS, champions.statSystem)
        assertEquals("champions_calc_bundle.js", champions.calculatorAsset)
        assertNull(champions.calculatorGeneration)
    }

    @Test
    fun `binary imports disclose that their offsets are unconfirmed`() {
        val importable = ModernConsoleCatalog.games.filter { it.pkFormat != null }
        assertEquals(PkFormat.values().toSet(), importable.map { it.pkFormat }.toSet())
        for (game in importable) {
            val limitation = game.limitation.orEmpty()
            assertTrue(game.id, limitation.contains(".${game.pkFormat!!.extension} "))
            assertTrue(game.id, limitation.contains("await confirmation against exports from real hardware"))
        }
    }
}
