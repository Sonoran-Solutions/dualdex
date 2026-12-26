package com.dualdex.emulator.storage

import android.util.Log
import com.dualdex.emulator.RomUriPermissionManager
import com.dualdex.emulator.SwitchResult
import com.dualdex.library.FrontendLaunch
import com.dualdex.romhack.RomCompatibilityMessages
import com.dualdex.romhack.RomCompatibilityStatus
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Maps internal failures and exceptions to clear, actionable, exception-free messages.
 *
 * Guarantees that raw `Throwable.message` strings, Java class names, stack traces,
 * filesystem paths, and SAF URIs are never surfaced directly to users, while always logging
 * the underlying cause internally.
 */
object UserFacingErrorMapper {

    private const val TAG = "UserFacingErrorMapper"

    enum class ErrorOperation {
        LOAD_CORE,
        LOAD_ROM,
        IMPORT_BATTERY_SAVE,
        EXPORT_BATTERY_SAVE,
        LOAD_SAVE_STATE,
        SAVE_STATE,
        BACKUP_EXPORT,
        MIRROR_SYNC,
        SAF_ACCESS,
        FRONTEND_LAUNCH,
        LIBRARY_ACTION,
        STARTUP
    }

    enum class ErrorContext {
        STARTUP,
        ROM_OPEN,
        SAVE_STATE_LOAD,
        SAVE_STATE_SAVE,
        BATTERY_SAVE_IMPORT,
        BATTERY_SAVE_EXPORT,
        BACKUP_EXPORT,
        SAF_ACCESS;

        internal fun toOperation(): ErrorOperation = when (this) {
            STARTUP -> ErrorOperation.STARTUP
            ROM_OPEN -> ErrorOperation.LOAD_ROM
            SAVE_STATE_LOAD -> ErrorOperation.LOAD_SAVE_STATE
            SAVE_STATE_SAVE -> ErrorOperation.SAVE_STATE
            BATTERY_SAVE_IMPORT -> ErrorOperation.IMPORT_BATTERY_SAVE
            BATTERY_SAVE_EXPORT -> ErrorOperation.EXPORT_BATTERY_SAVE
            BACKUP_EXPORT -> ErrorOperation.BACKUP_EXPORT
            SAF_ACCESS -> ErrorOperation.SAF_ACCESS
        }
    }

    enum class SafTarget {
        ROM,
        SAVES_FOLDER,
        SHARE_FOLDER,
        BACKUP_DOCUMENT,
        GENERAL
    }

    enum class ErrorOrigin {
        UNSPECIFIED,
        SOURCE_OPEN,
        LOCAL_CACHE_WRITE
    }

    private val LEAKY_RAW_ERROR_REGEX = Regex(
        pattern = "(?i)(exception|throwable|stacktrace|at com\\.|java\\.|android\\.|kotlin\\.|content://|file://|/storage/|/sdcard/|/data/|/mnt/|errno|eacces|enoent|enospc)"
    )

    fun missingCore(): String =
        "The mGBA emulation core (libmgba_libretro.so) is missing or could not be loaded. Reinstall DualDex with a build matching your device ABI."

    fun missingNdsCore(): String =
        "The Nintendo DS emulation core (melonDS DS, libmelondsds_libretro.so) is missing or could not be loaded. Install a DualDex build that includes it for your device ABI."

    fun invalidNdsRom(): String =
        "Could not open this ROM. Make sure it is a valid, readable Nintendo DS (.nds) file and try again."

    fun invalidRom(): String =
        "Could not open this ROM. Make sure it is a valid, readable Game Boy Advance (.gba) file and try again."

    fun romCacheWriteFailed(): String =
        "Could not prepare the ROM in app storage. Free up device storage space and try again."

    fun romFlushBeforeSwitchFailed(): String =
        "Could not safely save the current game's progress before switching. Your current session was kept open."

    fun invalidBatterySave(
        expectedBytes: Int? = null,
        actualBytes: Int? = null,
        exceededMaxBytes: Boolean = false
    ): String {
        if (exceededMaxBytes && expectedBytes != null && expectedBytes > 0) {
            return "Could not import battery save (.sav): file exceeds the expected ${formatSize(expectedBytes)} save size for this game. Select a matching GBA .sav file."
        }
        if (expectedBytes != null && expectedBytes > 0 && actualBytes != null && actualBytes >= 0 && actualBytes != expectedBytes) {
            return "Could not import battery save (.sav): expected ${formatSize(expectedBytes)} for this game, got ${formatSize(actualBytes)}. Select a matching GBA .sav file."
        }
        return "Could not import battery save (.sav). Choose a valid, non-empty GBA .sav file matching this game."
    }

    fun batterySaveExportFailed(): String =
        "Could not export battery save (.sav). Make sure a game is running and the selected destination is writable."

    fun batterySaveFlushFailed(): String =
        "Could not write the cartridge battery save (.sav) to app storage. Check available storage and try again."

    fun invalidOrIncompatibleSaveState(
        slotLabel: String? = null,
        hardcoreBlocked: Boolean = false
    ): String {
        if (hardcoreBlocked) {
            return "Save state loading is disabled while RetroAchievements Hardcore mode is active."
        }
        val target = slotLabel?.takeIf { it.isNotBlank() } ?: "save state"
        return "Could not load $target: the file is missing, corrupt, or incompatible with this emulator core version. Your battery save (.sav) is unaffected."
    }

    fun saveStateWriteFailed(slotLabel: String? = null): String {
        val target = slotLabel?.takeIf { it.isNotBlank() } ?: "save state"
        return "Could not save $target. Check available storage and try again."
    }

    fun backupExportFailed(): String =
        "Could not create the save backup archive. Check available storage and folder write permissions, then try again."

    fun backupStagingFailed(): String =
        "Could not create the save backup archive in app storage. Check available device storage and try again."

    fun missingSavesRoot(): String =
        "No internal save storage directory exists yet. Play or save a game first, then try again."

    fun mirrorSyncFailed(syncedCount: Int = 0, failedCount: Int = 0): String = when {
        syncedCount > 0 && failedCount > 0 ->
            "Synced $syncedCount save file(s), but $failedCount file(s) failed to write to the mirror folder. Check folder permissions and available space."
        else ->
            "Could not write saves to the mirror folder. Check folder permissions and available storage, then try again."
    }

    fun libraryActionFailed(): String =
        "Could not complete that library action right now. Please try again."

    fun unsupportedOrUnverifiedRom(
        status: RomCompatibilityStatus,
        profileName: String? = null
    ): String = when (status) {
        RomCompatibilityStatus.VERIFIED -> ""
        RomCompatibilityStatus.RECOGNIZED_UNVERIFIED -> {
            val label = profileName?.takeIf { it.isNotBlank() }
            if (label != null) {
                "Recognized $label, but this exact version is unverified. Emulation and saves work normally; live companion reads stay disabled."
            } else {
                RomCompatibilityMessages.RECOGNIZED_UNVERIFIED_DETAIL
            }
        }
        RomCompatibilityStatus.COMMUNITY_UNVERIFIED -> RomCompatibilityMessages.COMMUNITY_UNVERIFIED_DETAIL
        RomCompatibilityStatus.UNSUPPORTED -> RomCompatibilityMessages.UNSUPPORTED_DETAIL
    }

    fun revokedOrMissingSafUri(target: SafTarget = SafTarget.GENERAL): String = when (target) {
        SafTarget.ROM -> RomUriPermissionManager.RECOVERY_MESSAGE
        SafTarget.SAVES_FOLDER ->
            "Access to the selected saves folder was revoked or the folder was moved. Re-select it in Saves or Settings; internal app saves are still preserved."
        SafTarget.SHARE_FOLDER ->
            "Access to the shared saves folder was revoked or unavailable. Choose the folder again to resume save sharing."
        SafTarget.BACKUP_DOCUMENT ->
            "Could not write to the chosen backup location. Pick another folder or filename and try again."
        SafTarget.GENERAL ->
            "File or folder access was revoked or the item no longer exists. Please select it again."
    }

    fun nullSourceStream(operation: ErrorOperation): String {
        logInternal(operation, "Source stream returned null", null)
        return when (operation) {
            ErrorOperation.LOAD_CORE -> missingCore()
            ErrorOperation.LOAD_ROM,
            ErrorOperation.FRONTEND_LAUNCH -> revokedOrMissingSafUri(SafTarget.ROM)
            ErrorOperation.IMPORT_BATTERY_SAVE -> invalidBatterySave()
            ErrorOperation.LOAD_SAVE_STATE -> invalidOrIncompatibleSaveState()
            ErrorOperation.EXPORT_BATTERY_SAVE -> batterySaveExportFailed()
            ErrorOperation.BACKUP_EXPORT -> revokedOrMissingSafUri(SafTarget.BACKUP_DOCUMENT)
            ErrorOperation.MIRROR_SYNC,
            ErrorOperation.SAF_ACCESS -> revokedOrMissingSafUri(SafTarget.SAVES_FOLDER)
            ErrorOperation.SAVE_STATE -> saveStateWriteFailed()
            ErrorOperation.LIBRARY_ACTION -> libraryActionFailed()
            ErrorOperation.STARTUP -> "DualDex encountered a storage error during startup. Check available device storage and try again."
        }
    }

    fun forRomSwitchFailure(failure: SwitchResult.Failure, coreMissing: Boolean = false): String {
        if (coreMissing) return missingCore()
        if (failure.cause != null) {
            logInternal(ErrorOperation.LOAD_ROM, failure.reason, failure.cause)
        }
        val root = unwrapCause(failure.cause)
        if (failure.isAccessError) {
            return when (root) {
                is SecurityException, is FileNotFoundException -> revokedOrMissingSafUri(SafTarget.ROM)
                is IOException -> invalidRom()
                null -> sanitizeUserMessage(failure.reason, revokedOrMissingSafUri(SafTarget.ROM))
                else -> invalidRom()
            }
        }
        return when (root) {
            is SecurityException -> revokedOrMissingSafUri(SafTarget.ROM)
            is FileNotFoundException -> romCacheWriteFailed()
            is IOException -> romCacheWriteFailed()
            else -> sanitizeUserMessage(failure.reason, invalidRom())
        }
    }

    fun fromThrowable(throwable: Throwable?, context: ErrorContext): String =
        fromThrowable(throwable, context.toOperation(), isLocalCachePath = false)

    fun fromThrowable(
        throwable: Throwable?,
        operation: ErrorOperation,
        isLocalCachePath: Boolean = false,
        origin: ErrorOrigin = ErrorOrigin.UNSPECIFIED
    ): String {
        logInternal(operation, throwable?.message, throwable)
        // Classify typed frontend/source wrappers BEFORE unwrapping so a generic IOException
        // inside SourceOpenException is never misattributed as a local cache-write failure.
        val resolvedOrigin = when {
            origin != ErrorOrigin.UNSPECIFIED -> origin
            else -> classifyFrontendOrigin(throwable) ?: if (isLocalCachePath) ErrorOrigin.LOCAL_CACHE_WRITE else ErrorOrigin.UNSPECIFIED
        }
        val root = unwrapCause(throwable)
        if (resolvedOrigin == ErrorOrigin.SOURCE_OPEN &&
            (operation == ErrorOperation.FRONTEND_LAUNCH || operation == ErrorOperation.LOAD_ROM)
        ) {
            return when (root) {
                is OutOfMemoryError ->
                    "DualDex ran out of memory while completing this operation. Close other apps and try again."
                is SecurityException, is FileNotFoundException -> revokedOrMissingSafUri(SafTarget.ROM)
                else -> invalidRom()
            }
        }
        if (resolvedOrigin == ErrorOrigin.LOCAL_CACHE_WRITE &&
            (operation == ErrorOperation.FRONTEND_LAUNCH || operation == ErrorOperation.LOAD_ROM)
        ) {
            return when (root) {
                is OutOfMemoryError ->
                    "DualDex ran out of memory while completing this operation. Close other apps and try again."
                else -> romCacheWriteFailed()
            }
        }
        val effectiveLocalCache = isLocalCachePath || resolvedOrigin == ErrorOrigin.LOCAL_CACHE_WRITE
        return when (root) {
            is SecurityException -> when {
                effectiveLocalCache && (operation == ErrorOperation.LOAD_ROM || operation == ErrorOperation.FRONTEND_LAUNCH) ->
                    romCacheWriteFailed()
                effectiveLocalCache && operation == ErrorOperation.BACKUP_EXPORT ->
                    backupStagingFailed()
                operation == ErrorOperation.LOAD_CORE -> missingCore()
                operation == ErrorOperation.LOAD_ROM ||
                    operation == ErrorOperation.FRONTEND_LAUNCH -> revokedOrMissingSafUri(SafTarget.ROM)
                operation == ErrorOperation.BACKUP_EXPORT -> revokedOrMissingSafUri(SafTarget.BACKUP_DOCUMENT)
                operation == ErrorOperation.EXPORT_BATTERY_SAVE ||
                    operation == ErrorOperation.IMPORT_BATTERY_SAVE ||
                    operation == ErrorOperation.MIRROR_SYNC ||
                    operation == ErrorOperation.SAF_ACCESS -> revokedOrMissingSafUri(SafTarget.SAVES_FOLDER)
                else -> revokedOrMissingSafUri(SafTarget.GENERAL)
            }
            is FileNotFoundException -> when {
                effectiveLocalCache && (operation == ErrorOperation.LOAD_ROM || operation == ErrorOperation.FRONTEND_LAUNCH) ->
                    romCacheWriteFailed()
                effectiveLocalCache && operation == ErrorOperation.BACKUP_EXPORT ->
                    backupStagingFailed()
                operation == ErrorOperation.LOAD_CORE -> missingCore()
                operation == ErrorOperation.LOAD_ROM ||
                    operation == ErrorOperation.FRONTEND_LAUNCH -> revokedOrMissingSafUri(SafTarget.ROM)
                operation == ErrorOperation.IMPORT_BATTERY_SAVE -> invalidBatterySave()
                operation == ErrorOperation.EXPORT_BATTERY_SAVE -> batterySaveExportFailed()
                operation == ErrorOperation.LOAD_SAVE_STATE -> invalidOrIncompatibleSaveState()
                operation == ErrorOperation.SAVE_STATE -> saveStateWriteFailed()
                operation == ErrorOperation.BACKUP_EXPORT -> revokedOrMissingSafUri(SafTarget.BACKUP_DOCUMENT)
                operation == ErrorOperation.MIRROR_SYNC -> revokedOrMissingSafUri(SafTarget.SAVES_FOLDER)
                operation == ErrorOperation.LIBRARY_ACTION -> libraryActionFailed()
                else -> revokedOrMissingSafUri(SafTarget.GENERAL)
            }
            is UnsatisfiedLinkError -> missingCore()
            is OutOfMemoryError -> "DualDex ran out of memory while completing this operation. Close other apps and try again."
            is IOException -> when {
                effectiveLocalCache && (operation == ErrorOperation.LOAD_ROM || operation == ErrorOperation.FRONTEND_LAUNCH) ->
                    romCacheWriteFailed()
                effectiveLocalCache && operation == ErrorOperation.BACKUP_EXPORT ->
                    backupStagingFailed()
                operation == ErrorOperation.LOAD_CORE -> missingCore()
                operation == ErrorOperation.LOAD_ROM ||
                    operation == ErrorOperation.FRONTEND_LAUNCH -> romCacheWriteFailed()
                operation == ErrorOperation.IMPORT_BATTERY_SAVE -> invalidBatterySave()
                operation == ErrorOperation.EXPORT_BATTERY_SAVE -> batterySaveExportFailed()
                operation == ErrorOperation.LOAD_SAVE_STATE -> invalidOrIncompatibleSaveState()
                operation == ErrorOperation.SAVE_STATE -> saveStateWriteFailed()
                operation == ErrorOperation.BACKUP_EXPORT -> backupExportFailed()
                operation == ErrorOperation.MIRROR_SYNC -> mirrorSyncFailed()
                operation == ErrorOperation.SAF_ACCESS -> revokedOrMissingSafUri(SafTarget.SAVES_FOLDER)
                operation == ErrorOperation.LIBRARY_ACTION -> libraryActionFailed()
                operation == ErrorOperation.STARTUP -> "DualDex encountered a storage error during startup. Check available device storage and try again."
                else -> "DualDex encountered a storage error while completing this operation. Check available device storage and try again."
            }
            else -> when {
                effectiveLocalCache && (operation == ErrorOperation.LOAD_ROM || operation == ErrorOperation.FRONTEND_LAUNCH) ->
                    romCacheWriteFailed()
                effectiveLocalCache && operation == ErrorOperation.BACKUP_EXPORT ->
                    backupStagingFailed()
                operation == ErrorOperation.LOAD_CORE -> missingCore()
                operation == ErrorOperation.STARTUP -> "DualDex could not finish starting up. Restart the app or reinstall if the problem continues."
                operation == ErrorOperation.LOAD_ROM ||
                    operation == ErrorOperation.FRONTEND_LAUNCH -> invalidRom()
                operation == ErrorOperation.LOAD_SAVE_STATE -> invalidOrIncompatibleSaveState()
                operation == ErrorOperation.SAVE_STATE -> saveStateWriteFailed()
                operation == ErrorOperation.IMPORT_BATTERY_SAVE -> invalidBatterySave()
                operation == ErrorOperation.EXPORT_BATTERY_SAVE -> batterySaveExportFailed()
                operation == ErrorOperation.BACKUP_EXPORT -> backupExportFailed()
                operation == ErrorOperation.MIRROR_SYNC -> mirrorSyncFailed()
                operation == ErrorOperation.SAF_ACCESS -> revokedOrMissingSafUri(SafTarget.GENERAL)
                operation == ErrorOperation.LIBRARY_ACTION -> libraryActionFailed()
                else -> "Could not complete this operation. Please try again."
            }
        }
    }

    /**
     * Returns [raw] if it is already clean and non-technical, or [fallback] if it is blank
     * or appears to contain exception class names, stack traces, URIs, or file paths.
     */
    fun sanitizeUserMessage(raw: String?, fallback: String): String {
        val cleaned = raw?.replace('\n', ' ')?.replace('\r', ' ')?.trim().orEmpty()
        if (cleaned.isEmpty()) return fallback
        if (LEAKY_RAW_ERROR_REGEX.containsMatchIn(cleaned)) return fallback
        return cleaned
    }

    private fun logInternal(operation: ErrorOperation, detail: String?, throwable: Throwable?) {
        runCatching {
            val msg = "[$operation] ${detail?.takeIf { it.isNotBlank() } ?: "Operation failed"}"
            if (throwable != null) {
                Log.w(TAG, msg, throwable)
            } else {
                Log.w(TAG, msg)
            }
        }
    }

    private fun classifyFrontendOrigin(throwable: Throwable?): ErrorOrigin? {
        var cur = throwable
        var depth = 0
        while (cur != null && depth < 6) {
            when (cur) {
                is FrontendLaunch.SourceOpenException -> return ErrorOrigin.SOURCE_OPEN
                is FrontendLaunch.CacheWriteException -> return ErrorOrigin.LOCAL_CACHE_WRITE
            }
            val next = cur.cause
            if (next === cur) break
            cur = next
            depth++
        }
        return null
    }

    private fun unwrapCause(throwable: Throwable?): Throwable? {
        var cur = throwable ?: return null
        var depth = 0
        while (cur.cause != null && cur.cause !== cur && depth < 6) {
            if (cur is SecurityException || cur is FileNotFoundException || cur is UnsatisfiedLinkError) {
                return cur
            }
            cur = cur.cause!!
            depth++
        }
        return cur
    }

    private fun formatSize(bytes: Int): String =
        if (bytes >= 1024 && bytes % 1024 == 0) "${bytes / 1024} KB" else "$bytes bytes"
}
