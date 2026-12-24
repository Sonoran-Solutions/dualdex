package com.dualdex.emulator

import com.dualdex.emulator.storage.UserFacingErrorMapper

/** Quick Save/Load issued from a shortcut or menu and run later on an IO thread. */
object QuickStateShortcut {
    /**
     * The Hardcore refusal to show instead of running [request], or null to go ahead.
     * [DesktopShortcut.QUICK_LOAD_REFUSED] stays refused without consulting [mayLoadState].
     */
    fun refusal(request: DesktopShortcut, mayLoadState: () -> Boolean): String? {
        val refused = request == DesktopShortcut.QUICK_LOAD_REFUSED ||
            (request == DesktopShortcut.QUICK_LOAD && !mayLoadState())
        return if (refused) UserFacingErrorMapper.invalidOrIncompatibleSaveState("Quick Save", hardcoreBlocked = true)
        else null
    }

    fun refusal(request: DesktopShortcut, mayLoadState: Boolean): String? =
        refusal(request) { mayLoadState }

    /**
     * Returns the message to show, or null when the issuing session no longer owns the core. The ROM
     * hash cannot tell two sessions of the same ROM apart, so [isSessionCurrent] is checked under
     * [SaveStateManager.globalSaveLock], which is then held through the save or load. A replacement
     * session needs that lock to load its ROM. [manager] rejects a changed ROM under the same lock.
     */
    fun run(
        manager: SaveStateManager, identity: RomIdentity, request: DesktopShortcut, isSessionCurrent: () -> Boolean
    ): String? {
        require(request == DesktopShortcut.QUICK_SAVE || request == DesktopShortcut.QUICK_LOAD)
        val save = request == DesktopShortcut.QUICK_SAVE
        return try {
            synchronized(SaveStateManager.globalSaveLock) {
                when {
                    !isSessionCurrent() -> null
                    save ->
                        if (manager.quickSave(identity)) "Quick saved"
                        else UserFacingErrorMapper.saveStateWriteFailed("Quick Save")
                    else -> {
                        val outcome = manager.quickLoadDetailed(identity)
                        if (outcome.success) "Quick loaded"
                        else outcome.userMessage ?: UserFacingErrorMapper.invalidOrIncompatibleSaveState("Quick Save")
                    }
                }
            }
        } catch (e: Exception) {
            UserFacingErrorMapper.fromThrowable(
                e,
                if (save) UserFacingErrorMapper.ErrorContext.SAVE_STATE_SAVE
                else UserFacingErrorMapper.ErrorContext.SAVE_STATE_LOAD
            )
        }
    }
}
