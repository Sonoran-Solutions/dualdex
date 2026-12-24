package com.dualdex.cheats

import com.dualdex.cheats.CheatFormat.*
import com.dualdex.cheats.CheatSystem.*
import com.dualdex.system.SystemId
import org.junit.Assert.*
import org.junit.Test

/** Syntax only. Every code here is synthetic and none is claimed to do anything in a real game. */
class CheatFormatParserTest {
    private fun assertValid(code: String, system: CheatSystem, payload: String, vararg formats: CheatFormat) =
        assertEquals(CheatValidation.Valid(payload, formats.toSet()), CheatCodePayload.validate(code, system))

    private fun assertInvalid(code: String, system: CheatSystem): CheatValidation.Invalid {
        val result = CheatCodePayload.validate(code, system)
        assertTrue("$system must reject \"$code\" but got $result", result is CheatValidation.Invalid)
        return result as CheatValidation.Invalid
    }

    @Test fun gbaGameSharkAndCodeBreakerAcceptEverySeparator() {
        for (code in listOf("82025840 00440001", "82025840+00440001", "82025840:00440001", " 82025840\t+ 00440001 ")) {
            assertValid(code, GBA, "82025840 00440001", GBA_GAMESHARK_AR)
        }
        assertValid("82025840 0044", GBA, "82025840 0044", GBA_CODEBREAKER)
        assertValid("d8bae4d9 4864dce5", GBA, "D8BAE4D9 4864DCE5", GBA_GAMESHARK_AR)
        assertValid(
            "# name\n82025840 0044\r\n  // note\nD8BAE4D9+4864DCE5+B3C94DA9 C04D368C", GBA,
            "82025840 0044\nD8BAE4D9 4864DCE5\nB3C94DA9 C04D368C", GBA_CODEBREAKER, GBA_GAMESHARK_AR
        )
    }

    @Test fun gbaRejectsGarbagePlaceholdersAndControlCharacters() {
        for (bad in listOf(
            "", "   ", "# only a comment", "82025840", "82025840 0044 garbage", "82025840 00GG", "XXXXXXXX XXXXXXXX",
            "82025840 004", "82025840 004400", "820258400044", "82025840 0044 # trailing comment",
            "00000000 00000000", "00000000 0000", "00000000 00000000\n00000000 0000",
            "82025840 0044\u0000", "82025840\u001B0044", "82025840 ００４４"
        )) assertInvalid(bad, GBA)
        // Zero words stay legal inside a script that has real content.
        assertValid("00000000 00000000\n82025840 0044", GBA, "00000000 00000000\n82025840 0044",
            GBA_GAMESHARK_AR, GBA_CODEBREAKER)
    }

    @Test fun payloadSizeIsBounded() {
        val line = "82025840 0044\n"
        assertTrue(CheatCodePayload.validate(line.repeat(CheatCodePayload.MAX_CODES), GBA) is CheatValidation.Valid)
        assertInvalid(line.repeat(CheatCodePayload.MAX_CODES + 1), GBA)
        assertInvalid(line + "#".repeat(CheatCodePayload.MAX_CODE_CHARS), GBA)
        assertInvalid("01FF16D0\n".repeat(CheatCodePayload.MAX_CODES + 1), GB_GBC)
    }

    @Test fun gameGenieIsCanonicalized() {
        for (code in listOf("00a-17b", "00A17B")) assertValid(code, GB_GBC, "00A-17B", GB_GAME_GENIE)
        for (code in listOf("00a-17b-c49", "00A17BC49")) assertValid(code, GB_GBC, "00A-17B-C49", GB_GAME_GENIE)
        assertValid("00A-17B-C49+3E1-2FF\n00a17c", GB_GBC, "00A-17B-C49\n3E1-2FF\n00A-17C", GB_GAME_GENIE)
    }

    @Test fun gameGenieRejectsBadShapesAndNonRomAddresses() {
        for (bad in listOf("00A-17", "00A-17B-C4", "00A-17BC49", "00A17B-C49", "00-A17B", "00A--17B", "00G-17B",
            "00A 17B", "00A-17B-C49-1", "-00A17B")) assertInvalid(bad, GB_GBC)
        // Sixth digit XOR F is the address's top digit; ROM ends at 7FFF.
        for (digit in "01234567") assertInvalid("00A-17$digit", GB_GBC)
        for (digit in "89ABCDEF") assertValid("00A-17$digit", GB_GBC, "00A-17$digit", GB_GAME_GENIE)
        // The eighth digit's meaning is undocumented, so it is deliberately not judged.
        for (digit in "0123456789ABCDEF") {
            assertValid("00A-17B-C${digit}9", GB_GBC, "00A-17B-C${digit}9", GB_GAME_GENIE)
        }
    }

    @Test fun gameBoyGameSharkChecksLittleEndianRamAddress() {
        for (code in listOf("010200A0", "0102FFDF", "0102FFBF", "010200C0", "000200C0", "91FF16D0", "ff0100d0")) {
            assertValid(code, GB_GBC, code.uppercase(), GB_GAMESHARK)
        }
        // 9FFF and E000 sit just outside; C0A0 written big-endian lands at A0C0 and stays legal.
        for (bad in listOf("0102FF9F", "010200E0", "01020000", "00000000", "0102D016", "010200A", "010200A0F")) {
            assertInvalid(bad, GB_GBC)
        }
        assertValid("010116D0+010217D0", GB_GBC, "010116D0\n010217D0", GB_GAMESHARK)
        assertInvalid("010116D0\n00A-17B", GB_GBC)
    }

    @Test fun ndsActionReplayNeedsFullWordPairs() {
        assertValid("# note\n94000130 fffb0000\n021C4D28 0000270F\n// end\nD2000000 00000000",
            NDS, "94000130 FFFB0000\n021C4D28 0000270F\nD2000000 00000000", NDS_ACTION_REPLAY)
        for (bad in listOf("", "94000130", "94000130 FFFB", "94000130 FFFB000G", "00000000 00000000",
            "94000130 FFFB0000 021C4D28")) assertInvalid(bad, NDS)
    }

    @Test fun codesForAnotherConsoleAreIdentified() {
        assertEquals(GB_GBC, assertInvalid("00A-17B-C49", GBA).otherSystem)
        assertEquals(GB_GBC, assertInvalid("010116D0", GBA).otherSystem)
        assertEquals(GBA, assertInvalid("82025840 0044", NDS).otherSystem)
        assertEquals(GBA, assertInvalid("82025840 0044", GB_GBC).otherSystem)
        assertEquals(GB_GBC, assertInvalid("00A-17B", NDS).otherSystem)
        assertNull(assertInvalid("nonsense", GBA).otherSystem)
        assertTrue(assertInvalid("00A-17B", GBA).reason.contains("Game Genie"))
    }

    @Test fun separateGameBoyLinesAreNeverPairedIntoOneGbaOrNdsCode() {
        for (block in listOf(
            "010116D0\n010217D0", "010116D0\r\n010217D0", "010116D0\r010217D0", "010116D0\n\n \t\n010217D0",
            "# lives\n010116D0\n// coins\n010217D0", "010116D0 +\n: 010217D0"
        )) {
            assertValid(block, GB_GBC, "010116D0\n010217D0", GB_GAMESHARK)
            for (system in listOf(GBA, NDS)) {
                assertEquals(block, GB_GBC, assertInvalid(block, system).otherSystem)
                assertNull(CheatCodePayload.normalize(block, system))
            }
        }
        // Even in total, but no line is a whole code; and one bad line spoils a good entry.
        assertInvalid("82025840\n0044", GBA)
        assertInvalid("82025840 0044 82025840\n0045", GBA)
        assertInvalid("94000130\nFFFB0000", NDS)
        assertInvalid("82025840 0044\n010116D0\n010217D0", GBA)
        // Several whole pairs may still share a line, as .cht files write them.
        assertValid("82025840+0044+82025840:0045", GBA, "82025840 0044\n82025840 0045", GBA_CODEBREAKER)
    }

    @Test fun onlyAsciiHexIsAcceptedBeforeCaseIsChanged() {
        val lookalikes = listOf(
            "\uFB00", // ff ligature: uppercases to "FF"
            "\u00DF", // sharp s: uppercases to "SS"
            "\uFF14\uFF14", "\uFF21\uFF26", // full-width digits and letters
            "\u0410\u0412", "\u0391\u0392", // Cyrillic and Greek capitals
            "\u0664\u0664", // Arabic-Indic digits
            "\u0131\u0131"
        )
        for (text in lookalikes) {
            assertNull(assertInvalid("82025840 00$text", GBA).otherSystem)
            assertInvalid("94000130 FFFB00$text", NDS)
            assertInvalid("0101$text" + "D0", GB_GBC)
            assertInvalid("00A-17B-C$text", GB_GBC)
        }
        // Unicode spaces and line separators are not separators on any platform's regex engine.
        for (space in listOf("\u00A0", "\u2003", "\u2028", "\u2029")) {
            assertInvalid("82025840${space}0044", GBA)
            assertInvalid("010116D0${space}010217D0", GBA)
        }
        assertValid("82025840 00ff", GBA, "82025840 00FF", GBA_CODEBREAKER)
    }

    @Test fun legacyNormalizeStaysGbaOnly() {
        assertEquals("82025840 0044", CheatCodePayload.normalize("82025840+0044"))
        assertNull(CheatCodePayload.normalize("00A-17B"))
        assertNull(CheatCodePayload.normalize("010116D0"))
    }

    @Test fun everySystemMapsToItsFormats() {
        assertEquals(listOf(GBA, GB_GBC, GB_GBC, NDS),
            listOf(SystemId.GBA, SystemId.GB, SystemId.GBC, SystemId.NDS).map(CheatSystem::of))
        for (system in CheatSystem.entries) assertTrue(CheatFormat.forSystem(system).isNotEmpty())
        assertEquals(CheatFormat.entries.toSet(), CheatSystem.entries.flatMap(CheatFormat::forSystem).toSet())
    }
}
