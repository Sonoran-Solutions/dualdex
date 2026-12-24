package com.dualdex.companion.modern

import com.dualdex.calculator.StatBlock
import com.dualdex.champions.ChampionsSpSpread
import com.dualdex.pokemon.PokemonType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PokepasteParserTest {
    private val garchomp = """
        Chompy (Garchomp) (F) @ Choice Scarf
        Ability: Rough Skin
        Level: 50
        Shiny: Yes
        Tera Type: Steel
        EVs: 4 HP / 252 Atk / 252 Spe
        Jolly Nature
        IVs: 0 SpA
        - Earthquake
        - Dragon Claw
        - Rock Slide
        - Stomping Tantrum
    """.trimIndent()

    private fun one(text: String): PokepasteSet {
        val result = PokepasteParser.parse(text)
        assertEquals(emptyList<PokepasteDiagnostic>(), result.diagnostics)
        return result.sets.single()
    }

    private fun assertRejected(text: String, line: Int, message: String) {
        val result = PokepasteParser.parse(text)
        assertEquals(emptyList<PokepasteSet>(), result.sets)
        assertFalse(result.isValid)
        assertTrue("${result.errors}", result.errors.any { it.line == line && it.message.contains(message) })
    }

    @Test
    fun `reads every field`() {
        assertEquals(
            PokepasteSet(
                species = "Garchomp",
                nickname = "Chompy",
                gender = PokepasteGender.FEMALE,
                item = "Choice Scarf",
                ability = "Rough Skin",
                level = 50,
                shiny = true,
                teraType = PokemonType.STEEL,
                evs = StatBlock(hp = 4, atk = 252, spe = 252),
                nature = "Jolly",
                ivs = StatBlock(31, 31, 31, 0, 31, 31),
                moves = listOf("Earthquake", "Dragon Claw", "Rock Slide", "Stomping Tantrum")
            ),
            one(garchomp)
        )
    }

    @Test
    fun `header variants`() {
        assertEquals(PokepasteSet("Pikachu"), one("Pikachu"))
        assertEquals(PokepasteSet("Pikachu", gender = PokepasteGender.MALE), one("Pikachu (M)"))
        assertEquals(PokepasteSet("Pikachu", nickname = "Sparky"), one("Sparky (Pikachu)"))
        assertEquals(PokepasteSet("Pikachu", nickname = "A (B) C", item = "Light Ball"), one("A (B) C (Pikachu) @ Light Ball"))
        assertEquals(PokepasteSet("Type: Null", item = "Eviolite"), one("Type: Null @ Eviolite"))
        assertEquals(PokepasteSet("Ogerpon-Wellspring", gender = PokepasteGender.FEMALE), one("Ogerpon-Wellspring (F)"))
        assertEquals(PokepasteSet("Pikachu", nickname = "a@b"), one("a@b (Pikachu)"))
        assertEquals("Pikachu", one("Pikachu (Pikachu)").species)
        assertNull(one("Pikachu (Pikachu)").nickname)
    }

    @Test
    fun `reads Champions stat points`() {
        assertEquals(ChampionsSpSpread(hp = 2, atk = 32, spe = 32), one("Garchomp\nSPs: 2 HP / 32 Atk / 32 Spe").sps)
        assertEquals(ChampionsSpSpread(spa = 32), one("Garchomp\nSP: 32 SpA").sps)
        assertRejected("Garchomp\nSPs: 33 Atk", 2, "exceeds 32")
        assertRejected("Garchomp\nSPs: 32 HP / 32 Atk / 3 Spe", 2, "SP total 67 exceeds 66")
        assertRejected("Garchomp\nSPs: 32 Atk\nEVs: 252 Atk", 3, "cannot be combined")
        assertRejected("Garchomp\nEVs: 252 Atk\nSPs: 32 Atk", 3, "cannot be combined")
        assertRejected("Garchomp\nSPs: 32 Atk\nSP: 32 Atk", 3, "given twice")
    }

    @Test
    fun `stat points exclude IVs and other levels in any line order`() {
        assertRejected("Garchomp\nSPs: 32 Atk\nIVs: 0 Spe", 3, "IVs and SPs cannot be combined")
        assertRejected("Garchomp\nIVs: 0 Spe\nSPs: 32 Atk", 2, "IVs and SPs cannot be combined")
        assertRejected("Garchomp\nIVs: 31 HP\nSPs: 32 Atk", 2, "IVs and SPs cannot be combined")
        assertRejected("Garchomp\nSPs: 32 Atk\nLevel: 100", 3, "always Level 50")
        assertRejected("Garchomp\nLevel: 49\nSPs: 32 Atk", 2, "always Level 50")
        for (lines in listOf(listOf("SPs: 32 Atk", "IVs: 0 Spe", "Level: 100"), listOf("Level: 100", "IVs: 0 Spe", "SPs: 32 Atk"))) {
            assertEquals(2, PokepasteParser.parse("Garchomp\n" + lines.joinToString("\n")).errors.size)
        }
        assertEquals(50, one("Garchomp\nSPs: 32 Atk\nLevel: 50").level)
        assertEquals(50, one("Garchomp\nLevel: 50\nSPs: 32 Atk").level)
        assertThrows(IllegalArgumentException::class.java) {
            PokepasteParser.export(listOf(PokepasteSet("Garchomp", sps = ChampionsSpSpread(atk = 32), level = 100)))
        }
    }

    @Test
    fun `raw lines are checked before trimming and before headers are skipped`() {
        assertRejected("===\u0000===\nPikachu", 1, "control characters")
        assertRejected("=== " + "x".repeat(300) + " ===\nPikachu", 1, "longer than")
        assertRejected("Pikachu\u000B", 1, "control characters")
        assertRejected("Pikachu\n\u000B\n", 2, "control characters")
        assertRejected("Pikachu\n- Tackle\u000C", 3 - 1, "control characters")
        assertRejected("\u001FPikachu", 1, "control characters")
        assertRejected("Pikachu\n\n" + " ".repeat(PokepasteParser.MAX_LINE_CHARS + 1), 3, "longer than")
        assertRejected("Pikachu" + " ".repeat(PokepasteParser.MAX_LINE_CHARS), 1, "longer than")
        assertRejected("Pika\tchu", 1, "control characters")
        assertEquals("Pikachu", one("\tPikachu\t").species)
    }

    @Test
    fun `reads a full team with headers, CRLF, trailing spaces and a BOM`() {
        val team = "\uFEFF=== [gen9vgc] Team ===\r\n\r\n" + List(6) { "Mon$it @ Item$it  \r\n- Move$it  " }.joinToString("\r\n\r\n\r\n")
        val result = PokepasteParser.parse(team)
        assertTrue(result.isValid)
        assertEquals((0..5).map { "Mon$it" }, result.sets.map { it.species })
        assertEquals("Item5", result.sets[5].item)
        assertEquals(listOf("Move5"), result.sets[5].moves)
    }

    @Test
    fun `a seventh Pokemon is an error but the first six are kept`() {
        val result = PokepasteParser.parse(List(7) { "Mon$it" }.joinToString("\n\n"))
        assertEquals(6, result.sets.size)
        assertFalse(result.isValid)
        assertEquals(13, result.errors.single().line)
    }

    @Test
    fun `one broken set does not hide the others`() {
        val result = PokepasteParser.parse("Pikachu\nLevel: 101\n\nEevee\n- Tackle")
        assertEquals(listOf("Eevee"), result.sets.map { it.species })
        assertEquals(listOf(2), result.errors.map { it.line })
    }

    @Test
    fun `out of range values are rejected with their line`() {
        assertRejected("Pikachu\nLevel: 0", 2, "Level")
        assertRejected("Pikachu\nLevel: 101", 2, "Level")
        assertRejected("Pikachu\nLevel: 99999999999", 2, "Level")
        assertRejected("Pikachu\nEVs: 253 Atk", 2, "exceeds 252")
        assertRejected("Pikachu\nEVs: 252 HP / 252 Atk / 7 Spe", 2, "exceeds 510")
        assertRejected("Pikachu\nIVs: 32 Atk", 2, "exceeds 31")
        assertRejected("Pikachu\nEVs: -4 Atk", 2, "Cannot read")
    }

    @Test
    fun `malformed lines are rejected with their line`() {
        assertRejected("Pikachu\nEVs: 4 Atk / 8 Atk", 2, "given twice")
        assertRejected("Pikachu\nEVs: 252 Attack", 2, "Cannot read")
        assertRejected("Pikachu\nEVs: 252 Atk /", 2, "Cannot read")
        assertRejected("Pikachu\nEVs:", 2, "no value")
        assertRejected("Pikachu\nSpeedy Nature", 2, "Unknown nature")
        assertRejected("Pikachu\nJolly Nature\nTimid Nature", 3, "given twice")
        assertRejected("Pikachu\nTera Type: Shadow", 2, "Unknown Tera Type")
        assertRejected("Pikachu\nShiny: maybe", 2, "Shiny")
        assertRejected("Pikachu\nAbility: Static\nAbility: Lightning Rod", 3, "given twice")
        assertRejected("Pikachu\nFavourite Food: Curry", 2, "Unknown attribute")
        assertRejected("Pikachu\nnonsense", 2, "Unrecognised")
        assertRejected("Pikachu\n- A\n- B\n- C\n- D\n- E", 6, "More than 4 moves")
        assertRejected("Pikachu\n- Tackle\n- tackle", 3, "Duplicate move")
        assertRejected("Pikachu @", 1, "Missing item")
        assertRejected("(M) @ Light Ball", 1, "Cannot read a species")
        assertRejected("Ability: Static", 1, "Expected a Pokémon name")
        assertRejected("- Tackle", 1, "Expected a Pokémon name")
        assertRejected("Pika\u0000chu", 1, "control characters")
    }

    @Test
    fun `attribute names that only match by Unicode case folding are unknown`() {
        // U+0131 dotless i, U+0130 dotted I, U+017F long s, U+212A Kelvin sign
        for (line in listOf("\u0131Vs: 0 Spe", "\u0130Vs: 0 Spe", "IV\u017F: 0 Spe", "\u017FPs: 1 Spe", "Po\u212Aeball: Dusk Ball")) {
            assertRejected("Garchomp\n$line", 2, "Unknown attribute: ${line.substringBefore(':')}")
            // Next to stat points, whose checks look the other attributes up again.
            assertRejected("Garchomp\nSPs: 32 Atk\n$line", 3, "Unknown attribute: ${line.substringBefore(':')}")
        }
        // ASCII case still does not matter.
        assertEquals(StatBlock(31, 31, 31, 31, 31, 0), one("Garchomp\nivs: 0 Spe").ivs)
        assertRejected("Garchomp\nSPs: 32 Atk\nsps: 1 Spe", 3, "given twice")
    }

    @Test
    fun `size limits`() {
        assertRejected("", 1, "no Pokémon")
        assertRejected(" \n\n", 1, "no Pokémon")
        assertRejected("x".repeat(PokepasteParser.MAX_INPUT_CHARS + 1), 1, "maximum")
        assertRejected("x".repeat(PokepasteParser.MAX_LINE_CHARS + 1), 1, "longer than")
        assertEquals(PokepasteParser.MAX_LINE_CHARS, one("x".repeat(PokepasteParser.MAX_LINE_CHARS)).species.length)
    }

    @Test
    fun `unused Showdown attributes only warn`() {
        val result = PokepasteParser.parse("Pikachu\nHappiness: 0\nGigantamax: Yes\n-")
        assertTrue(result.isValid)
        assertEquals(listOf(2, 3, 4), result.diagnostics.map { it.line })
    }

    @Test
    fun `export writes the documented layout`() {
        assertEquals(garchomp + "\n", PokepasteParser.export(PokepasteParser.parse(garchomp).sets))
    }

    @Test
    fun `export round-trips every combination`() {
        val sets = listOf(
            PokepasteSet("Pikachu"),
            one(garchomp),
            PokepasteSet("Eevee", sps = ChampionsSpSpread(hp = 2, atk = 32, spe = 32), nature = "Hardy", moves = listOf("Hidden Power [Ice]")),
            PokepasteSet("Snorlax", evs = StatBlock(), ivs = StatBlock(31, 31, 31, 31, 31, 31)),
            PokepasteSet("Type: Null", nickname = "N (1)", teraType = PokemonType.STELLAR),
            PokepasteSet("Magnezone", ivs = StatBlock())
        )
        assertEquals(sets, PokepasteParser.parse(PokepasteParser.export(sets)).sets)
    }

    @Test
    fun `export refuses text that would read back differently`() {
        for (bad in listOf(
            PokepasteSet("Pikachu", nickname = "x\nLevel: 1"),
            PokepasteSet("Pikachu", ability = "Static\n- Splash"),
            PokepasteSet("Pikachu", nickname = "me @ home"),
            PokepasteSet("Pikachu", level = 0),
            PokepasteSet("Pikachu", evs = StatBlock(atk = 300)),
            PokepasteSet("")
        )) assertThrows(IllegalArgumentException::class.java) { PokepasteParser.export(listOf(bad)) }
        assertThrows(IllegalArgumentException::class.java) { PokepasteParser.export(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { PokepasteParser.export(List(7) { PokepasteSet("Pikachu") }) }
    }
}
