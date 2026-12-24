package com.dualdex.adaptive

enum class BackAction {
    DISMISS_TRANSIENT_POPUP, DOCS_WEBVIEW_GO_BACK, CLOSE_MODAL_SHEET, COMPANION_SECONDARY_BACK,
    MOVE_TASK_TO_BACK, SHOW_EXIT_CONFIRM_DIALOG, SYSTEM_BACK_FINISH
}

/** Called after the IME and any dialog window have had first refusal. */
object BackNavigationPolicy {
    fun resolve(
        hasTransientPopup: Boolean,
        canDocsWebViewGoBack: Boolean,
        isModalCompanionSheetOpen: Boolean,
        canNavigateBackFromSecondaryScreen: Boolean,
        isLaunchedFromFrontend: Boolean,
        hasActiveRomSession: Boolean
    ): BackAction = when {
        hasTransientPopup -> BackAction.DISMISS_TRANSIENT_POPUP
        canDocsWebViewGoBack -> BackAction.DOCS_WEBVIEW_GO_BACK
        isModalCompanionSheetOpen -> BackAction.CLOSE_MODAL_SHEET
        canNavigateBackFromSecondaryScreen -> BackAction.COMPANION_SECONDARY_BACK
        isLaunchedFromFrontend -> BackAction.MOVE_TASK_TO_BACK
        hasActiveRomSession -> BackAction.SHOW_EXIT_CONFIRM_DIALOG
        else -> BackAction.SYSTEM_BACK_FINISH
    }
}
