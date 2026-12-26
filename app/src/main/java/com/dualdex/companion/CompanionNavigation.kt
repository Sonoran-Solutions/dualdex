package com.dualdex.companion

import com.dualdex.companion.ui.BattleMode

enum class SecondaryBack { NONE, COLLAPSE_DIAGNOSTICS, RETURN_TO_MORE }

/** Pure mapping between any companion screen and the item highlighted in primary navigation. */
object CompanionNavigation {
    val primaryTabs = listOf(
        CompanionTab.HOME,
        CompanionTab.PARTY,
        CompanionTab.BATTLE,
        CompanionTab.MAP,
        CompanionTab.MORE
    )

    fun primaryTabFor(tab: CompanionTab): CompanionTab = when (tab) {
        CompanionTab.HOME,
        CompanionTab.PARTY,
        CompanionTab.BATTLE,
        CompanionTab.MAP -> tab
        CompanionTab.MORE,
        CompanionTab.POKEDEX,
        CompanionTab.BAG,
        CompanionTab.GUIDE,
        CompanionTab.CALC,
        CompanionTab.TYPES,
        CompanionTab.SAVES,
        CompanionTab.DOCS,
        CompanionTab.CHEATS,
        CompanionTab.CHAMPIONS,
        CompanionTab.SETTINGS -> CompanionTab.MORE
    }

    /** The primary tab [step] places after the one [tab] belongs to, wrapping at both ends. */
    fun adjacentPrimaryTab(tab: CompanionTab, step: Int): CompanionTab =
        primaryTabs[(primaryTabs.indexOf(primaryTabFor(tab)) + step).mod(primaryTabs.size)]

    /**
     * What Back does inside the companion. Diagnostics expands in place on the More list, so it closes
     * before More gives Back up; any other screen first returns to More.
     */
    fun secondaryBack(
        tab: CompanionTab,
        achievementsOpen: Boolean,
        diagnosticsExpanded: Boolean,
        nuzlockeOpen: Boolean = false
    ): SecondaryBack = when {
        tab !in primaryTabs || (tab == CompanionTab.MORE && (achievementsOpen || nuzlockeOpen)) ->
            SecondaryBack.RETURN_TO_MORE
        tab == CompanionTab.MORE && diagnosticsExpanded -> SecondaryBack.COLLAPSE_DIAGNOSTICS
        else -> SecondaryBack.NONE
    }

    /** Global Battle navigation always opens the primary Battle mode. */
    fun battleModeForGlobalDestination(tab: CompanionTab): BattleMode? =
        if (tab == CompanionTab.BATTLE) BattleMode.BATTLE else null
}

/**
 * Remembers the tab the Battle auto-open replaced so the companion can go back when the battle
 * ends. Returns only if the user is still on Battle; navigating elsewhere mid-battle cancels it.
 */
class BattleAutoOpenReturn {
    private var returnTo: CompanionTab? = null

    /** Battle started and auto-open fired from [previous]. */
    fun onAutoOpened(previous: CompanionTab) {
        returnTo = previous
    }

    /** Battle ended; the tab to navigate to, or null to stay put. */
    fun onBattleEnded(current: CompanionTab): CompanionTab? =
        returnTo.also { returnTo = null }?.takeIf { current == CompanionTab.BATTLE }
}
