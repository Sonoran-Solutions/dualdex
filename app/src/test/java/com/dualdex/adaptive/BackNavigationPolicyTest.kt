package com.dualdex.adaptive

import org.junit.Assert.assertEquals
import org.junit.Test

class BackNavigationPolicyTest {
    @Test fun imeRevealingNavigationBarKeepsSplitGameBoundsStable() {
        val safe = EdgeInsetsPx(top = 20, bottom = 8)
        val split = HostArrangement.SINGLE_SCREEN_SPLIT
        val before = AdaptivePaneBounds.resolve(split, 800, 1000, safe)
        for (expanded in listOf(false, true)) {
            val keyboard = AdaptivePaneBounds.resolve(
                split, 800, 1000, safe.copy(bottom = 64), expanded,
                imeBottom = 350, lastNonImeRenderSafeBottom = safe.bottom
            )
            assertEquals(before.game, keyboard.game)
            val companion = requireNotNull(keyboard.companion)
            assertEquals(936, companion.bottom)
            assertEquals(650, companion.bottom - keyboard.imePadding)
        }
    }

    @Test fun firstActiveLayerWinsForAllCombinations() {
        val priority = listOf(
            BackAction.DISMISS_TRANSIENT_POPUP, BackAction.DOCS_WEBVIEW_GO_BACK,
            BackAction.CLOSE_MODAL_SHEET, BackAction.COMPANION_SECONDARY_BACK,
            BackAction.MOVE_TASK_TO_BACK, BackAction.SHOW_EXIT_CONFIRM_DIALOG
        )
        for (bits in 0 until 64) {
            fun enabled(index: Int) = bits and (1 shl index) != 0
            val expected = priority.filterIndexed { i, _ -> enabled(i) }.firstOrNull()
                ?: BackAction.SYSTEM_BACK_FINISH
            assertEquals("flags=$bits", expected, BackNavigationPolicy.resolve(
                hasTransientPopup = enabled(0),
                canDocsWebViewGoBack = enabled(1),
                isModalCompanionSheetOpen = enabled(2),
                canNavigateBackFromSecondaryScreen = enabled(3),
                isLaunchedFromFrontend = enabled(4),
                hasActiveRomSession = enabled(5)
            ))
        }
    }
}
