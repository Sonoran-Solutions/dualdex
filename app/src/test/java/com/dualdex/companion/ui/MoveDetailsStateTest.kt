package com.dualdex.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveDetailsStateTest {
    private fun open(tile: Int = 2) = MoveDetailsState().apply { toggle(tile) }

    /** What one controller Back does with the console in this state. */
    private fun back(details: MoveDetailsState, panelShown: Boolean) = CompanionFocusPolicy.resolveBack(
        hasDocsHistory = false, hasDetail = details.hasBackStep(panelShown), isSecondaryScreen = false, focus = FocusRegion.CONTENT
    )

    @Test
    fun visibleDetailsTakeOneBackAndReturnTheirTile() {
        val details = open()
        assertEquals(CompanionBackStep.CLOSE_DETAIL, back(details, panelShown = true))
        assertEquals(2, details.close())
        assertEquals(CompanionBackStep.FOCUS_NAVIGATION, back(details, panelShown = true))
    }

    @Test
    fun longPressTogglesAndMovesBetweenTiles() {
        val details = open(1)
        details.toggle(3)
        assertEquals(3, details.slot)
        details.toggle(3)
        assertNull(details.slot)
    }

    @Test
    fun leavingTheBattlePaneClosesTheDetails() {
        for (mode in BattleMode.values().filter { it != BattleMode.BATTLE }) {
            val details = open()
            assertTrue("$mode", details.paneChanged(mode))
            assertFalse("$mode", details.hasBackStep(panelShown = true))
            assertEquals("$mode", CompanionBackStep.FOCUS_NAVIGATION, back(details, panelShown = true))
            details.paneChanged(BattleMode.BATTLE)
            assertNull("still closed on return from $mode", details.slot)
        }
    }

    @Test
    fun endingTheBattleClosesTheDetails() {
        val details = open()
        assertTrue(details.battleChanged(inBattle = false))
        assertEquals(CompanionBackStep.FOCUS_NAVIGATION, back(details, panelShown = true))
    }

    @Test
    fun refreshesOfAnActiveBattleKeepTheDetails() {
        val details = open()
        assertFalse(details.battleChanged(inBattle = true))
        assertFalse(details.paneChanged(BattleMode.BATTLE))
        assertTrue(details.hasBackStep(panelShown = true))
    }

    /** Moves are briefly empty during a recalculation: the slot stays open, Back must not see it. */
    @Test
    fun detailsBehindAHiddenAncestorNeverTakeBack() {
        val details = open()
        assertFalse(details.hasBackStep(panelShown = false))
        assertEquals(CompanionBackStep.FOCUS_NAVIGATION, back(details, panelShown = false))
        assertEquals(2, details.slot)
    }
}
