package com.dualdex.adaptive

import org.junit.Assert.assertEquals
import org.junit.Test

class BackNavigationPolicyTest {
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
