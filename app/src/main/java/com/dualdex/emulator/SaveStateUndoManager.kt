package com.dualdex.emulator

import com.dualdex.emulator.storage.UserFacingErrorMapper

/**
 * The Undo Last Load action and its RetroAchievements Hardcore rule.
 *
 * [SaveStateManager] owns the one undo slot (`undo_load.state`): every quick or slot load, from the
 * screen or a controller, first replaces it with the state from just before that load. Hardcore
 * forbids going back to that state, so the save manager erases the slot the moment Hardcore starts;
 * turning Hardcore off later does not bring it back.
 */
class SaveStateUndoManager(private val saves: SaveStateManager) {

    private val mayLoadSaveState: Boolean get() = saves.coreCoordinator.raHardcorePolicy.mayLoadSaveState

    fun isAvailable(identity: RomIdentity): Boolean = mayLoadSaveState && saves.hasUndoLoad(identity)

    fun undoLastLoad(identity: RomIdentity): SaveOpOutcome {
        if (!mayLoadSaveState) {
            return SaveOpOutcome(
                false,
                UserFacingErrorMapper.invalidOrIncompatibleSaveState("previous state", hardcoreBlocked = true)
            )
        }
        val ok = saves.undoLoad(identity)
        return SaveOpOutcome(ok, if (ok) null else UserFacingErrorMapper.invalidOrIncompatibleSaveState("previous state"))
    }
}
