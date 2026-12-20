package com.dualdex.companion

import com.dualdex.adaptive.CompanionHostMode
import com.dualdex.adaptive.CompanionHostMode.DOCKED_BOTTOM
import com.dualdex.adaptive.CompanionHostMode.DOCKED_RIGHT
import com.dualdex.adaptive.CompanionHostMode.EXTERNAL_PRESENTATION
import com.dualdex.adaptive.CompanionHostMode.MODAL_FULL_SHEET
import com.dualdex.adaptive.CompanionHostMode.MODAL_SIDE_SHEET
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleAutoOpenCoordinatorTest {
    private val visibleModes = listOf(EXTERNAL_PRESENTATION, DOCKED_RIGHT, DOCKED_BOTTOM)
    private val modalModes = listOf(MODAL_SIDE_SHEET, MODAL_FULL_SHEET)

    private fun BattleAutoOpenCoordinator.battle(
        inBattle: Boolean,
        mode: CompanionHostMode,
        tab: CompanionTab = CompanionTab.MAP,
        sheetOpen: Boolean = false,
        autoOpen: Boolean = true,
        achievements: Boolean = false,
        typing: Boolean = false
    ) = onBattleStateChanged(inBattle, autoOpen, achievements, tab, mode, sheetOpen, typing)

    private fun BattleAutoOpenCoordinator.opened(
        tab: CompanionTab = CompanionTab.MAP,
        autoOpen: Boolean = true,
        achievements: Boolean = false,
        typing: Boolean = false
    ) = onSheetOpened(autoOpen, achievements, tab, typing)

    @Test fun visibilityFollowsHostModeAndSheetState() {
        for (mode in visibleModes) {
            assertTrue(BattleAutoOpenCoordinator.isCompanionVisiblyShowing(mode, isSheetOpen = false))
        }
        for (mode in modalModes) {
            assertFalse(BattleAutoOpenCoordinator.isCompanionVisiblyShowing(mode, isSheetOpen = false))
            assertTrue(BattleAutoOpenCoordinator.isCompanionVisiblyShowing(mode, isSheetOpen = true))
        }
    }

    @Test fun visibleCompanionSwitchesToBattleAndBack() {
        for (mode in visibleModes) {
            val c = BattleAutoOpenCoordinator()
            assertEquals(BattleAutoOpenDecision(null, false), c.battle(false, mode))
            assertEquals(BattleAutoOpenDecision(CompanionTab.BATTLE, false), c.battle(true, mode, CompanionTab.MAP))
            assertEquals(BattleAutoOpenDecision(CompanionTab.MAP, false), c.battle(false, mode, CompanionTab.BATTLE))
        }
        for (mode in modalModes) {
            val c = BattleAutoOpenCoordinator()
            assertEquals(CompanionTab.BATTLE, c.battle(true, mode, CompanionTab.PARTY, sheetOpen = true).switchToTab)
            assertEquals(CompanionTab.PARTY, c.battle(false, mode, CompanionTab.BATTLE, sheetOpen = true).switchToTab)
        }
    }

    @Test fun autoOpenIsSkippedWhenDisabledBusyOrAlreadyOnBattle() {
        fun start(
            autoOpen: Boolean = true, achievements: Boolean = false, typing: Boolean = false,
            tab: CompanionTab = CompanionTab.MAP
        ): BattleAutoOpenCoordinator {
            val c = BattleAutoOpenCoordinator()
            val decision = c.battle(true, DOCKED_RIGHT, tab, autoOpen = autoOpen, achievements = achievements, typing = typing)
            assertEquals(BattleAutoOpenDecision(null, false), decision)
            return c
        }
        // With no auto-open there is nothing to return to, even from the Battle tab.
        assertNull(start(autoOpen = false).battle(false, DOCKED_RIGHT, CompanionTab.BATTLE).switchToTab)
        assertNull(start(achievements = true).battle(false, DOCKED_RIGHT, CompanionTab.BATTLE).switchToTab)
        assertNull(start(typing = true).battle(false, DOCKED_RIGHT, CompanionTab.BATTLE).switchToTab)
        assertNull(start(tab = CompanionTab.BATTLE).battle(false, DOCKED_RIGHT, CompanionTab.BATTLE).switchToTab)
    }

    @Test fun collapsedSheetOnlyPulsesAndNeverSwitchesTabs() {
        for (mode in modalModes) {
            val c = BattleAutoOpenCoordinator()
            assertEquals(BattleAutoOpenDecision(null, true), c.battle(true, mode))
            assertTrue(c.currentPulseActive(mode, isSheetOpen = false))
            assertEquals(BattleAutoOpenDecision(null, false), c.battle(false, mode))
            assertFalse(c.currentPulseActive(mode, isSheetOpen = false))
        }
    }

    @Test fun repeatedBattleStateNeverReplaysAutoOpenOrADismissedPulse() {
        val c = BattleAutoOpenCoordinator()
        assertEquals(CompanionTab.BATTLE, c.battle(true, DOCKED_RIGHT, CompanionTab.MAP).switchToTab)
        // Re-attach, density rebuild, resize: the user has since moved to Party.
        repeat(3) {
            assertEquals(BattleAutoOpenDecision(null, false), c.battle(true, DOCKED_RIGHT, CompanionTab.PARTY))
            assertEquals(BattleAutoOpenDecision(null, false), c.battle(true, MODAL_FULL_SHEET, CompanionTab.PARTY))
        }

        val collapsed = BattleAutoOpenCoordinator()
        assertTrue(collapsed.battle(true, MODAL_SIDE_SHEET).shouldPulseGlanceHud)
        assertTrue("an undismissed pulse survives a re-emission", collapsed.battle(true, MODAL_SIDE_SHEET).shouldPulseGlanceHud)
        collapsed.opened()
        assertEquals(BattleAutoOpenDecision(null, false), collapsed.onSheetDismissedByUser())
        repeat(3) {
            assertEquals(BattleAutoOpenDecision(null, false), collapsed.battle(true, MODAL_SIDE_SHEET))
            assertEquals(BattleAutoOpenDecision(null, false), collapsed.battle(true, MODAL_FULL_SHEET))
        }
        assertFalse(collapsed.currentPulseActive(MODAL_SIDE_SHEET, isSheetOpen = false))
    }

    @Test fun dismissalSilencesOnlyTheCurrentBattle() {
        val c = BattleAutoOpenCoordinator()
        assertTrue(c.battle(true, MODAL_FULL_SHEET).shouldPulseGlanceHud)
        assertFalse(c.onSheetDismissedByUser().shouldPulseGlanceHud)
        assertFalse(c.currentPulseActive(MODAL_FULL_SHEET, isSheetOpen = false))
        // Reopening later in the same battle neither pulses nor hijacks the tab.
        assertEquals(BattleAutoOpenDecision(null, false), c.opened(CompanionTab.MAP))
        c.onSheetDismissedByUser()

        c.battle(false, MODAL_FULL_SHEET)
        assertEquals("the next distinct battle pulses again", BattleAutoOpenDecision(null, true), c.battle(true, MODAL_FULL_SHEET))
    }

    @Test fun dismissingOutsideBattleDoesNotSuppressTheNextBattle() {
        val c = BattleAutoOpenCoordinator()
        c.opened()
        assertFalse(c.onSheetDismissedByUser().shouldPulseGlanceHud)
        assertTrue(c.battle(true, MODAL_SIDE_SHEET).shouldPulseGlanceHud)
    }

    @Test fun pulseIsHiddenWhileTheCompanionIsVisibleAndReturnsWhenCollapsedAgain() {
        val c = BattleAutoOpenCoordinator()
        assertTrue(c.battle(true, MODAL_FULL_SHEET).shouldPulseGlanceHud)
        // Unfolding docks the companion; folding back restores the still-unanswered pulse.
        for (mode in visibleModes) assertFalse(c.currentPulseActive(mode, isSheetOpen = false))
        assertFalse(c.currentPulseActive(MODAL_FULL_SHEET, isSheetOpen = true))
        assertTrue(c.currentPulseActive(MODAL_FULL_SHEET, isSheetOpen = false))

        // A battle that began with the companion visible never pulses after a later collapse.
        val docked = BattleAutoOpenCoordinator()
        docked.battle(true, DOCKED_RIGHT)
        assertFalse(docked.currentPulseActive(MODAL_FULL_SHEET, isSheetOpen = false))
    }

    @Test fun collapsingTheDockedRailSilencesACoverStartedBattle() {
        val c = BattleAutoOpenCoordinator()
        // The battle starts on the cover screen with the sheet collapsed.
        assertTrue(c.battle(true, MODAL_FULL_SHEET, CompanionTab.MAP).shouldPulseGlanceHud)
        // Unfolding docks the companion; the deferred pulse is hidden but still pending.
        assertFalse(c.currentPulseActive(DOCKED_RIGHT, isSheetOpen = false))
        // The user collapses the docked rail (railCollapsed resolves as GAME_FULLSCREEN).
        assertEquals(BattleAutoOpenDecision(null, false), c.onSheetDismissedByUser())
        assertFalse(c.currentPulseActive(MODAL_SIDE_SHEET, isSheetOpen = false))
        assertFalse(c.currentPulseActive(MODAL_FULL_SHEET, isSheetOpen = false))
        repeat(3) {
            assertEquals(BattleAutoOpenDecision(null, false), c.battle(true, MODAL_SIDE_SHEET, CompanionTab.MAP))
        }
        // Re-expanding the rail later in the same battle does not hijack the tab.
        assertEquals(BattleAutoOpenDecision(null, false), c.opened(CompanionTab.MAP))
        assertEquals(BattleAutoOpenDecision(null, false), c.battle(true, DOCKED_RIGHT, CompanionTab.MAP))
        assertNull(c.battle(false, DOCKED_RIGHT, CompanionTab.MAP).switchToTab)
    }

    @Test fun answeringThePulseDeliversTheDeferredAutoOpenAndReturn() {
        val c = BattleAutoOpenCoordinator()
        c.battle(true, MODAL_FULL_SHEET, CompanionTab.MAP)
        assertEquals(BattleAutoOpenDecision(CompanionTab.BATTLE, false), c.opened(CompanionTab.MAP))
        assertFalse(c.currentPulseActive(MODAL_FULL_SHEET, isSheetOpen = false))
        assertEquals(
            CompanionTab.MAP,
            c.battle(false, MODAL_FULL_SHEET, CompanionTab.BATTLE, sheetOpen = true).switchToTab
        )
    }

    @Test fun openingTheSheetRespectsAutoOpenGuardsAndStillClearsThePulse() {
        fun pulsing() = BattleAutoOpenCoordinator().also { it.battle(true, MODAL_FULL_SHEET) }
        val decisions = listOf(
            pulsing().let { it to it.opened(autoOpen = false) },
            pulsing().let { it to it.opened(achievements = true) },
            pulsing().let { it to it.opened(typing = true) },
            pulsing().let { it to it.opened(tab = CompanionTab.BATTLE) }
        )
        for ((coordinator, decision) in decisions) {
            assertEquals(BattleAutoOpenDecision(null, false), decision)
            assertFalse(coordinator.currentPulseActive(MODAL_FULL_SHEET, isSheetOpen = false))
        }
        // Outside battle, opening the sheet is plain navigation.
        assertEquals(BattleAutoOpenDecision(null, false), BattleAutoOpenCoordinator().opened())
    }

    @Test fun battleEndAlwaysClearsTheReturnTargetButOnlyNavigatesWhenVisibleAndNotTyping() {
        // Typing when the battle ends: stay put, and the stale target must not leak into the next battle.
        val typing = BattleAutoOpenCoordinator()
        typing.battle(true, DOCKED_RIGHT, CompanionTab.MAP)
        assertNull(typing.battle(false, DOCKED_RIGHT, CompanionTab.BATTLE, typing = true).switchToTab)
        assertNull(typing.battle(true, DOCKED_RIGHT, CompanionTab.BATTLE).switchToTab)
        assertNull(typing.battle(false, DOCKED_RIGHT, CompanionTab.BATTLE).switchToTab)

        // Sheet closed before the battle ended: nothing visible to navigate.
        val closed = BattleAutoOpenCoordinator()
        closed.battle(true, MODAL_SIDE_SHEET, CompanionTab.MAP, sheetOpen = true)
        closed.onSheetDismissedByUser()
        assertEquals(BattleAutoOpenDecision(null, false), closed.battle(false, MODAL_SIDE_SHEET, CompanionTab.BATTLE))
        closed.battle(true, MODAL_SIDE_SHEET, CompanionTab.BATTLE, sheetOpen = true)
        assertNull(closed.battle(false, MODAL_SIDE_SHEET, CompanionTab.BATTLE, sheetOpen = true).switchToTab)

        // The user left Battle mid-fight: no forced return.
        val moved = BattleAutoOpenCoordinator()
        moved.battle(true, EXTERNAL_PRESENTATION, CompanionTab.MAP)
        assertNull(moved.battle(false, EXTERNAL_PRESENTATION, CompanionTab.HOME).switchToTab)
    }

    @Test fun stateSurvivesHostModeChangesMidBattle() {
        // Display 1 hot-plug mid-battle: the auto-open already happened and the return still works.
        val c = BattleAutoOpenCoordinator()
        assertEquals(CompanionTab.BATTLE, c.battle(true, DOCKED_RIGHT, CompanionTab.GUIDE).switchToTab)
        assertNull(c.battle(true, EXTERNAL_PRESENTATION, CompanionTab.BATTLE).switchToTab)
        assertEquals(CompanionTab.GUIDE, c.battle(false, EXTERNAL_PRESENTATION, CompanionTab.BATTLE).switchToTab)
    }
}
