package com.dualdex.adaptive

class OverlayAutoPauseController {
    enum class Action { NONE, PAUSE_EMULATION, RESUME_EMULATION }

    var isPausedByOverlay = false
        private set

    fun onOverlayStateChanged(
        sheetOpen: Boolean,
        obscuresOverHalfGame: Boolean,
        autoPauseEnabled: Boolean,
        isGameRunning: Boolean
    ): Action {
        val shouldPause = sheetOpen && obscuresOverHalfGame && autoPauseEnabled
        if (shouldPause && isGameRunning && !isPausedByOverlay) {
            isPausedByOverlay = true
            return Action.PAUSE_EMULATION
        }
        if (!shouldPause && isPausedByOverlay) {
            isPausedByOverlay = false
            return Action.RESUME_EMULATION
        }
        return Action.NONE
    }
}
