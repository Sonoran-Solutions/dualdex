package com.dualdex.emulator

import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.emulator.storage.UserFacingErrorMapper
import java.nio.file.Files

/**
 * The Undo Last Load action and its RetroAchievements Hardcore rule.
 *
 * [SaveStateManager] owns the one undo slot (`undo_load.state`): every quick or slot load, from the
 * screen or a controller, first replaces it with the state from just before that load. Hardcore
 * forbids going back to that state, so while it is active the slot is unavailable and is erased;
 * turning Hardcore off later does not bring it back.
 */
class SaveStateUndoManager(
    private val saves: SaveStateManager,
    /** True when a newer app version owns the storage, whose files must stay untouched. */
    private val isReadOnly: () -> Boolean = { false }
) {

    fun isAvailable(identity: RomIdentity): Boolean = !wipeIfHardcore(identity) && saves.hasUndoLoad(identity)

    fun undoLastLoad(identity: RomIdentity): SaveOpOutcome {
        if (wipeIfHardcore(identity)) {
            return SaveOpOutcome(
                false,
                UserFacingErrorMapper.invalidOrIncompatibleSaveState("previous state", hardcoreBlocked = true)
            )
        }
        val ok = saves.undoLoad(identity)
        return SaveOpOutcome(ok, if (ok) null else UserFacingErrorMapper.invalidOrIncompatibleSaveState("previous state"))
    }

    /** Erases the slot when Hardcore is active; returns whether it is. */
    fun wipeIfHardcore(identity: RomIdentity): Boolean {
        if (!saves.coreCoordinator.raHardcorePolicy.isHardcoreActive) return false
        if (identity.isValid && !isReadOnly()) {
            synchronized(SaveStateManager.globalSaveLock) {
                val slot = saves.canonicalFilePath(identity, SaveStateFiles.UNDO_LOAD).toPath()
                val copies = listOf("", ".bak", ".bak.mtime", ".no_autoload", ".tmp").map { slot.resolveSibling("${slot.fileName}$it") }
                for (file in copies + saves.getStagingFile(identity, SaveStateFiles.UNDO_LOAD).toPath()) {
                    runCatching { Files.deleteIfExists(file) }
                }
            }
        }
        return true
    }
}
