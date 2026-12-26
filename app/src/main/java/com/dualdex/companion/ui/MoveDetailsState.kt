package com.dualdex.companion.ui

/**
 * Which move tile has its details open in the Battle pane. Leaving the pane or the battle closes
 * them, so Back never spends a press on something the user cannot see.
 */
class MoveDetailsState {
    var slot: Int? = null
        private set

    fun toggle(tile: Int) {
        slot = tile.takeIf { it != slot }
    }

    /** Closes the details and returns the tile they belonged to. */
    fun close(): Int? = slot.also { slot = null }

    /** True when switching to [mode] closed open details. */
    fun paneChanged(mode: BattleMode): Boolean = mode != BattleMode.BATTLE && close() != null

    /** True when the end of the battle closed open details. */
    fun battleChanged(inBattle: Boolean): Boolean = !inBattle && close() != null

    fun hasBackStep(panelShown: Boolean): Boolean = slot != null && panelShown
}
