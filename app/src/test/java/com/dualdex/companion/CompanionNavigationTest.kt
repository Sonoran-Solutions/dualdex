package com.dualdex.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.dualdex.adaptive.BackAction
import com.dualdex.adaptive.BackNavigationPolicy
import com.dualdex.companion.ui.BattleMode

class CompanionNavigationTest {
    @Test
    fun primaryTabsContainOnlyTheFiveGlobalDestinations() {
        assertEquals(
            listOf(CompanionTab.HOME, CompanionTab.PARTY, CompanionTab.BATTLE, CompanionTab.MAP, CompanionTab.MORE),
            CompanionNavigation.primaryTabs
        )
    }

    @Test
    fun everyScreenMapsToTheCorrectHighlightedPrimaryDestination() {
        val expected = mapOf(
            CompanionTab.HOME to CompanionTab.HOME,
            CompanionTab.PARTY to CompanionTab.PARTY,
            CompanionTab.BATTLE to CompanionTab.BATTLE,
            CompanionTab.MAP to CompanionTab.MAP,
            CompanionTab.MORE to CompanionTab.MORE,
            CompanionTab.POKEDEX to CompanionTab.MORE,
            CompanionTab.BAG to CompanionTab.MORE,
            CompanionTab.GUIDE to CompanionTab.MORE,
            CompanionTab.CALC to CompanionTab.MORE,
            CompanionTab.TYPES to CompanionTab.MORE,
            CompanionTab.SAVES to CompanionTab.MORE,
            CompanionTab.DOCS to CompanionTab.MORE,
            CompanionTab.CHEATS to CompanionTab.MORE,
            CompanionTab.CHAMPIONS to CompanionTab.MORE,
            CompanionTab.SETTINGS to CompanionTab.MORE
        )

        assertEquals(CompanionTab.values().toSet(), expected.keys)
        expected.forEach { (tab, primaryTab) ->
            assertEquals("Unexpected primary destination for $tab", primaryTab, CompanionNavigation.primaryTabFor(tab))
        }
        assertTrue(CompanionNavigation.primaryTabs.all { it in expected.values })
    }

    @Test
    fun globalBattleDestinationRestoresPrimaryBattleMode() {
        assertEquals(BattleMode.BATTLE, CompanionNavigation.battleModeForGlobalDestination(CompanionTab.BATTLE))
        assertEquals(null, CompanionNavigation.battleModeForGlobalDestination(CompanionTab.TYPES))
    }

    @Test
    fun backCollapsesDiagnosticsBeforeMoreGivesItUp() {
        val order = mutableListOf<SecondaryBack>()
        var tab = CompanionTab.SETTINGS
        var expanded = true
        while (true) {
            val back = CompanionNavigation.secondaryBack(tab, achievementsOpen = false, diagnosticsExpanded = expanded)
            order += back
            when (back) {
                SecondaryBack.RETURN_TO_MORE -> tab = CompanionTab.MORE
                SecondaryBack.COLLAPSE_DIAGNOSTICS -> expanded = false
                SecondaryBack.NONE -> break
            }
        }
        assertEquals(
            listOf(SecondaryBack.RETURN_TO_MORE, SecondaryBack.COLLAPSE_DIAGNOSTICS, SecondaryBack.NONE), order
        )
        // Achievements covers the More list, so it closes first.
        assertEquals(
            SecondaryBack.RETURN_TO_MORE,
            CompanionNavigation.secondaryBack(CompanionTab.MORE, achievementsOpen = true, diagnosticsExpanded = true)
        )
        assertEquals(
            SecondaryBack.RETURN_TO_MORE,
            CompanionNavigation.secondaryBack(
                CompanionTab.MORE, achievementsOpen = false, diagnosticsExpanded = true, nuzlockeOpen = true
            )
        )
        // An expanded panel left behind on More never captures Back on another primary tab.
        for (primary in CompanionNavigation.primaryTabs - CompanionTab.MORE) {
            assertEquals(
                SecondaryBack.NONE,
                CompanionNavigation.secondaryBack(primary, achievementsOpen = false, diagnosticsExpanded = true)
            )
        }
    }

    @Test
    fun modalSheetClosesBeforeExpandedDiagnostics() {
        val collapses = CompanionNavigation.secondaryBack(
            CompanionTab.MORE, achievementsOpen = false, diagnosticsExpanded = true
        ) != SecondaryBack.NONE
        fun back(sheetOpen: Boolean) = BackNavigationPolicy.resolve(
            hasTransientPopup = false,
            canDocsWebViewGoBack = false,
            isModalCompanionSheetOpen = sheetOpen,
            canNavigateBackFromSecondaryScreen = collapses,
            isLaunchedFromFrontend = false,
            hasActiveRomSession = true
        )
        assertEquals(BackAction.CLOSE_MODAL_SHEET, back(sheetOpen = true))
        assertEquals(BackAction.COMPANION_SECONDARY_BACK, back(sheetOpen = false))
    }
}
