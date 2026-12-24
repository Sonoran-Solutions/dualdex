package com.dualdex.companion

import com.dualdex.adaptive.CompanionHostMode
import com.dualdex.companion.ui.SingleScreenBattlePeekPolicy

/** What the host must do after a battle or sheet event; a null tab means "stay put". */
data class BattleAutoOpenDecision(val switchToTab: CompanionTab?, val shouldPulseGlanceHud: Boolean)

/**
 * The one owner of battle auto-open state (plan §3.4). A visible companion (external, docked, or
 * an open modal sheet) switches to Battle and back; a collapsed one only pulses the glance HUD and
 * is never opened over gameplay. It lives on the session so a re-attach, rebuild, hot-plug or
 * resize re-delivers the same battle state without replaying either behaviour.
 */
class BattleAutoOpenCoordinator {
    private val autoOpenReturn = BattleAutoOpenReturn()
    private val peekPolicy = SingleScreenBattlePeekPolicy()

    fun onBattleStateChanged(
        inBattle: Boolean,
        isAutoOpenEnabled: Boolean,
        isAchievementsOpen: Boolean,
        currentTab: CompanionTab,
        companionHostMode: CompanionHostMode,
        isSheetOpen: Boolean,
        isTextEditorFocused: Boolean
    ): BattleAutoOpenDecision {
        val visible = isCompanionVisiblyShowing(companionHostMode, isSheetOpen)
        if (inBattle == peekPolicy.inBattle) return BattleAutoOpenDecision(null, pulse(visible))

        peekPolicy.onBattleStateChanged(inBattle, isSheetOpen = visible)
        val switchTo = if (inBattle) {
            autoOpenTarget(visible, isAutoOpenEnabled, isAchievementsOpen, currentTab, isTextEditorFocused)
        } else {
            // Always consume the saved target so it cannot leak into the next battle.
            autoOpenReturn.onBattleEnded(currentTab).takeIf { visible && !isTextEditorFocused }
        }
        return BattleAutoOpenDecision(switchTo, pulse(visible))
    }

    /**
     * The sheet was opened. Answering a still-pending battle pulse delivers the auto-open that the
     * collapsed sheet deferred, so the prior tab is restored when the battle ends.
     */
    fun onSheetOpened(
        isAutoOpenEnabled: Boolean,
        isAchievementsOpen: Boolean,
        currentTab: CompanionTab,
        isTextEditorFocused: Boolean
    ): BattleAutoOpenDecision {
        val pending = peekPolicy.shouldShowBattlePulse
        peekPolicy.onSheetOpened()
        val switchTo = if (pending) {
            autoOpenTarget(true, isAutoOpenEnabled, isAchievementsOpen, currentTab, isTextEditorFocused)
        } else null
        return BattleAutoOpenDecision(switchTo, shouldPulseGlanceHud = false)
    }

    /** Silences the pulse and any auto-reopen until the next distinct battle. */
    fun onSheetDismissedByUser(): BattleAutoOpenDecision {
        peekPolicy.onSheetDismissedByUser()
        return BattleAutoOpenDecision(null, shouldPulseGlanceHud = false)
    }

    fun currentPulseActive(companionHostMode: CompanionHostMode, isSheetOpen: Boolean): Boolean =
        pulse(isCompanionVisiblyShowing(companionHostMode, isSheetOpen))

    private fun pulse(visible: Boolean) = !visible && peekPolicy.shouldShowBattlePulse

    private fun autoOpenTarget(
        visible: Boolean,
        isAutoOpenEnabled: Boolean,
        isAchievementsOpen: Boolean,
        currentTab: CompanionTab,
        isTextEditorFocused: Boolean
    ): CompanionTab? {
        if (!visible || !isAutoOpenEnabled || isAchievementsOpen || isTextEditorFocused ||
            currentTab == CompanionTab.BATTLE) return null
        autoOpenReturn.onAutoOpened(currentTab)
        return CompanionTab.BATTLE
    }

    companion object {
        /** Tabs are on screen: an external or docked companion, or a modal sheet that is open. */
        fun isCompanionVisiblyShowing(companionHostMode: CompanionHostMode, isSheetOpen: Boolean): Boolean =
            when (companionHostMode) {
                CompanionHostMode.EXTERNAL_PRESENTATION,
                CompanionHostMode.DOCKED_RIGHT,
                CompanionHostMode.DOCKED_BOTTOM -> true
                CompanionHostMode.MODAL_SIDE_SHEET,
                CompanionHostMode.MODAL_FULL_SHEET -> isSheetOpen
            }
    }
}
