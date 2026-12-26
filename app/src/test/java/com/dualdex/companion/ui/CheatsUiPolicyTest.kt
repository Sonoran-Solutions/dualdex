package com.dualdex.companion.ui

import com.dualdex.cheats.CheatExchangeFormat
import com.dualdex.cheats.CheatImport
import com.dualdex.cheats.CheatItem
import com.dualdex.cheats.CheatManager
import com.dualdex.cheats.CheatSystem
import com.dualdex.emulator.RomIdentity
import com.dualdex.retroachievements.RaHardcorePolicy
import org.junit.Assert.*
import org.junit.Test

class CheatsUiPolicyTest {
    private val softcore = RaHardcorePolicy()
    private val hardcore = RaHardcorePolicy(isHardcoreActive = true)
    private val on = CheatItem(id = "on", name = "Max Money", code = "82025840 0044", enabled = true)
    private val off = CheatItem(id = "off", name = "Walk anywhere", code = "82025840 0045")
    private val builtIn = CheatItem(id = "built-in", name = "Old money preset", code = "82025840 0046",
        isPreset = true, disabledReason = CheatManager.UNVERIFIED)
    private val broken = CheatItem(id = "broken", name = "Broken", code = "nope", disabledReason = CheatManager.MALFORMED)
    private val all = listOf(on, off, builtIn, broken)

    private fun ids(query: String = "", filter: CheatListFilter = CheatListFilter.ALL) =
        CheatsUiPolicy.page(all, query, filter).rows.map { it.id }

    @Test fun filtersSelectTheirEntriesInSavedOrder() {
        assertEquals(listOf("on", "off", "built-in", "broken"), ids())
        assertEquals(listOf("on"), ids(filter = CheatListFilter.ENABLED))
        assertEquals(listOf("built-in", "broken"), ids(filter = CheatListFilter.QUARANTINED))
        assertEquals(listOf("on", "off", "broken"), ids(filter = CheatListFilter.CUSTOM))
    }

    @Test fun searchMatchesNameOrCodeAndCombinesWithFilters() {
        assertEquals(listOf("on", "built-in"), ids("MONEY"))
        assertEquals(listOf("built-in"), ids("  money   old "))
        assertEquals(listOf("off"), ids("0045"))
        assertEquals(listOf("on"), ids("money", CheatListFilter.ENABLED))
        assertTrue(ids("absent").isEmpty())
    }

    @Test fun longListsReportWhatIsHidden() {
        val many = (1..250).map { on.copy(id = "$it", name = "Cheat $it") }
        val page = CheatsUiPolicy.page(many, "", CheatListFilter.ALL)
        assertEquals(CheatsUiPolicy.MAX_VISIBLE_ROWS, page.rows.size)
        assertEquals(250, page.matches)
        assertEquals(150, page.hidden)
        assertEquals(0, CheatsUiPolicy.page(many, "Cheat 250", CheatListFilter.ALL).hidden)
    }

    @Test fun rowsAreEditableOnlyWhenPolicyAndProvenanceAllow() {
        val row = CheatsUiPolicy.row(on, CheatSystem.GBA, softcore)
        assertEquals(CheatRowState("Enabled", true, "GBA CodeBreaker", null, "User-supplied / unverified", true, true), row)
        val quarantined = CheatsUiPolicy.row(builtIn, CheatSystem.GBA, softcore)
        assertEquals("DISABLED BUILT-IN", quarantined.provenanceBadge)
        assertEquals(CheatManager.UNVERIFIED, quarantined.note)
        assertFalse(quarantined.canEdit)
        assertNull(CheatsUiPolicy.row(broken, CheatSystem.GBA, softcore).formatBadge)
        assertNull(CheatsUiPolicy.row(on, null, softcore).formatBadge)
    }

    @Test fun hardcoreDisablesEveryRowActionAndExplainsWhy() {
        for (cheat in all) with(CheatsUiPolicy.row(cheat, CheatSystem.GBA, hardcore)) {
            assertFalse(toggleEnabled || canEdit || canDelete)
        }
        assertEquals("Blocked", CheatsUiPolicy.row(on, CheatSystem.GBA, hardcore).toggleLabel)
        assertEquals("Off", CheatsUiPolicy.row(off, CheatSystem.GBA, hardcore).toggleLabel)
        val banner = CheatsUiPolicy.hardcoreBanner(hardcore)!!
        assertTrue(banner.contains(RaHardcorePolicy.SUMMARY))
        assertTrue(banner.contains("saved cheats are kept"))
        assertNull(CheatsUiPolicy.hardcoreBanner(softcore))
    }

    @Test fun badgesNameTheFormatForTheLoadedConsole() {
        fun badge(code: String, system: CheatSystem) = CheatsUiPolicy.formatBadge(code, system)
        assertEquals("GBA GameShark/AR", badge("82025840 00440001", CheatSystem.GBA))
        assertEquals("GBA CodeBreaker", badge("82025840 0044", CheatSystem.GBA))
        assertEquals("GB/GBC Game Genie", badge("00A-17B", CheatSystem.GB_GBC))
        assertEquals("GB/GBC GameShark", badge("010116D0", CheatSystem.GB_GBC))
        assertEquals("NDS Action Replay", badge("94000130 FFFB0000", CheatSystem.NDS))
        assertNull(badge("00A-17B", CheatSystem.GBA))
    }

    @Test fun inputFeedbackIsHonestAboutWhatWasChecked() {
        val valid = CheatsUiPolicy.inputFeedback("82025840 0044\n82025840 0045", CheatSystem.GBA)
        assertTrue(valid.valid)
        assertTrue(valid.message.contains("2 lines") && valid.message.contains("not verified"))
        val wrong = CheatsUiPolicy.inputFeedback("00A-17B", CheatSystem.GBA)
        assertFalse(wrong.valid)
        assertTrue(wrong.message.contains("Game Genie") && wrong.message.contains("GBA game"))
        for (system in CheatSystem.entries) {
            assertTrue(CheatsUiPolicy.inputHint(system).isNotBlank())
            assertTrue(CheatsUiPolicy.inputHelp(system).contains("unverified"))
        }
    }

    @Test fun importPreviewStatesDefaultsAndBoundsRejections() {
        val ready = CheatsUiPolicy.importPreview(CheatImport(listOf(off), List(8) { "Entry $it: bad" }))
        assertTrue(ready.canImport)
        assertEquals("Import 1 cheat?", ready.title)
        assertTrue(ready.message.contains("stay off") && ready.message.contains("unverified"))
        assertTrue(ready.message.contains("Not imported (8)") && ready.message.contains("and 3 more"))
        assertFalse(ready.message.contains("Entry 5"))
        assertFalse(CheatsUiPolicy.importPreview(CheatImport(rejected = listOf("x: bad"))).canImport)
        val failed = CheatsUiPolicy.importPreview(CheatImport(error = "Line 3 is bad."))
        assertFalse(failed.canImport)
        assertEquals("Line 3 is bad.", failed.message)
    }

    @Test fun exportNamesAndEmptyMessages() {
        val rom = RomIdentity.create("1".repeat(64), "../My Game: v2")
        assertEquals("My_Game_v2_cheats.cht", CheatsUiPolicy.exportFileName(rom, CheatExchangeFormat.CHT))
        assertEquals("My_Game_v2_cheats.txt", CheatsUiPolicy.exportFileName(rom, CheatExchangeFormat.TEXT))
        assertEquals("No cheats configured", CheatsUiPolicy.emptyMessage(0).first)
        assertEquals("No matching cheats", CheatsUiPolicy.emptyMessage(3).first)
    }
}
