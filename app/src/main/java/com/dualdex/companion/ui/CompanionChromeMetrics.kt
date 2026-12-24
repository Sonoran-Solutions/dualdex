package com.dualdex.companion.ui

import com.dualdex.adaptive.ChromeDensity

/**
 * Fixed vertical chrome of the companion shell, in dp, for one `(density, style)` pair.
 *
 * [ChromeDensity.STANDARD] describes the shell exactly as the external presentation builds it and
 * must never change. [ChromeDensity.COMPACT] is the single-window budget for short panes
 * (`SINGLE_SCREEN_ADAPTIVE_PLAN.md` §5.1 #2): 4 + 32 + 48 = 84 dp in Navigator, 80 dp in Quiet.
 */
internal data class CompanionChromeMetrics(
    /** Navigator outer shell rim per side; 0 in the Quiet style, which has no shell. */
    val shellInsetDp: Int,
    /** Navigator bezel between the shell rim and the content, per side; 0 in the Quiet style. */
    val bezelInsetDp: Int,
    /** Nominal context-bar height. STANDARD bars grow to fit their 48 dp controls. */
    val contextBarHeightDp: Int,
    /** Whether the "DUALDEX NAV" brand and the host clock/battery are shown at all. */
    val showBrandAndClock: Boolean,
    val navBarHeightDp: Int,
    val navBarTopPaddingDp: Int,
    val navBarBottomPaddingDp: Int
) {
    /** Shell + bezel on the top edge plus the bottom edge. */
    val totalOuterVerticalChromeDp: Int get() = 2 * (shellInsetDp + bezelInsetDp)

    val totalNavBarDp: Int get() = navBarTopPaddingDp + navBarHeightDp + navBarBottomPaddingDp

    val totalFixedVerticalChromeDp: Int
        get() = totalOuterVerticalChromeDp + contextBarHeightDp + totalNavBarDp

    companion object {
        const val COMPACT_SHELL_INSET_DP = 1
        const val COMPACT_BEZEL_INSET_DP = 1
        const val COMPACT_CONTEXT_BAR_HEIGHT_DP = 32
        const val COMPACT_NAV_BAR_HEIGHT_DP = 48

        fun resolve(chromeDensity: ChromeDensity, isNavigator: Boolean): CompanionChromeMetrics =
            when (chromeDensity) {
                ChromeDensity.STANDARD -> CompanionChromeMetrics(
                    shellInsetDp = if (isNavigator) DualDexTheme.Control.shellInset else 0,
                    bezelInsetDp = if (isNavigator) DualDexTheme.Control.bezelInset else 0,
                    contextBarHeightDp = if (isNavigator) 36 else 44,
                    showBrandAndClock = true,
                    navBarHeightDp = if (isNavigator) 60 else 56,
                    navBarTopPaddingDp = DualDexTheme.Spacing.tight,
                    navBarBottomPaddingDp = if (isNavigator) 0 else DualDexTheme.Spacing.compact
                )
                ChromeDensity.COMPACT -> CompanionChromeMetrics(
                    shellInsetDp = if (isNavigator) COMPACT_SHELL_INSET_DP else 0,
                    bezelInsetDp = if (isNavigator) COMPACT_BEZEL_INSET_DP else 0,
                    contextBarHeightDp = COMPACT_CONTEXT_BAR_HEIGHT_DP,
                    showBrandAndClock = false,
                    navBarHeightDp = COMPACT_NAV_BAR_HEIGHT_DP,
                    navBarTopPaddingDp = 0,
                    navBarBottomPaddingDp = 0
                )
            }
    }
}
