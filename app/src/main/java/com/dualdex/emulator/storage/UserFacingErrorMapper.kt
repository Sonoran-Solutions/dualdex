package com.dualdex.emulator.storage

import com.dualdex.emulator.RomUriPermissionManager
import com.dualdex.emulator.SwitchResult
import com.dualdex.romhack.RomCompatibilityMessages
import com.dualdex.romhack.RomCompatibilityStatus
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Maps internal failures and exceptions to clear, actionable, exception-free messages.
 *
 * Guarantees that raw `Throwable.message` strings, Java class names, stack traces,
 * filesystem paths, and SAF URIs are never surfaced directly to users.
 */
object UserFacingErrorMapper {

    enum class ErrorContext {
        STARTUP,
        ROM_OPEN,
        SAVE_STATE_LOAD,
        SAVE_STATE_SAVE,
        BATTERY_SAVE_IMPORT,
        BATTERY_SAVE_EXPORT,
        BACKUP_EXPORT,
        SAF_ACCESS
    }

    enum class SafTarget {
        ROM,
        SAVES_FOLDER,
        SHARE_FOLDER,
        BACKUP_DOCUMENT,
        GENERAL
    }

    private val LEAKY_RAW_ERROR_REGEX = Regex(
        pattern = "(?i)(exception|throwable|stacktrace|at com\\.|java\\.|android\\.|kotlin\\.|content://|file://|/storage/|/sdcard/|/data/|/mnt/|errno|eacces|enoent|enospc)"
    )

    fun missingCore(): String =
        "The mGBA emulation core (libmgba_libretro.so) is missing or could not be loaded. Reinstall DualDex with a build matching your device ABI."

    fun invalidRom(): String =
        "Could not open this ROM. Make sure it is a valid, readable Game Boy Advance (.gba) file and try again."

    fun romCacheWriteFailed(): String =
        "Could not prepare the ROM in app storage. Free up device storage space and try again."

    fun romFlushBeforeSwitchFailed(): String =
        "Could not safely save the current game's progress before switching. Your current session was kept open."

    fun invalidBatterySave(expectedBytes: Int? = null, actualBytes: Int? = null): String {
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

    fun forRomSwitchFailure(failure: SwitchResult.Failure, coreMissing: Boolean = false): String {
        if (coreMissing) return missingCore()
        if (failure.isAccessError) {
            return if (failure.cause is SecurityException || failure.cause is FileNotFoundException) {
                revokedOrMissingSafUri(SafTarget.ROM)
            } else {
                invalidRom()
            }
        }
        return when (val cause = failure.cause) {
            is SecurityException, is FileNotFoundException -> revokedOrMissingSafUri(SafTarget.ROM)
            is IOException -> romCacheWriteFailed()
            else -> sanitizeUserMessage(failure.reason, invalidRom())
        }
    }

    fun fromThrowable(throwable: Throwable?, context: ErrorContext): String {
        val root = unwrapCause(throwable)
        return when (root) {
            is SecurityException -> when (context) {
                ErrorContext.ROM_OPEN -> revokedOrMissingSafUri(SafTarget.ROM)
                ErrorContext.BACKUP_EXPORT -> revokedOrMissingSafUri(SafTarget.BACKUP_DOCUMENT)
                ErrorContext.BATTERY_SAVE_EXPORT,
                ErrorContext.BATTERY_SAVE_IMPORT,
                ErrorContext.SAF_ACCESS -> revokedOrMissingSafUri(SafTarget.SAVES_FOLDER)
                else -> revokedOrMissingSafUri(SafTarget.GENERAL)
            }
            is FileNotFoundException -> when (context) {
                ErrorContext.ROM_OPEN -> revokedOrMissingSafUri(SafTarget.ROM)
                ErrorContext.BATTERY_SAVE_IMPORT -> invalidBatterySave()
                ErrorContext.SAVE_STATE_LOAD -> invalidOrIncompatibleSaveState()
                ErrorContext.BACKUP_EXPORT -> revokedOrMissingSafUri(SafTarget.BACKUP_DOCUMENT)
                else -> revokedOrMissingSafUri(SafTarget.GENERAL)
            }
            is UnsatisfiedLinkError -> missingCore()
            is OutOfMemoryError -> "DualDex ran out of memory while completing this operation. Close other apps and try again."
            is IOException -> when (context) {
                ErrorContext.ROM_OPEN -> romCacheWriteFailed()
                ErrorContext.BATTERY_SAVE_IMPORT -> invalidBatterySave()
                ErrorContext.BATTERY_SAVE_EXPORT -> batterySaveExportFailed()
                ErrorContext.SAVE_STATE_LOAD -> invalidOrIncompatibleSaveState()
                ErrorContext.SAVE_STATE_SAVE -> saveStateWriteFailed()
                ErrorContext.BACKUP_EXPORT -> backupExportFailed()
                ErrorContext.SAF_ACCESS -> revokedOrMissingSafUri(SafTarget.SAVES_FOLDER)
                ErrorContext.STARTUP -> "DualDex encountered a storage error during startup. Check available device storage and try again."
            }
            else -> when (context) {
                ErrorContext.STARTUP -> "DualDex could not finish starting up. Restart the app or reinstall if the problem continues."
                ErrorContext.ROM_OPEN -> invalidRom()
                ErrorContext.SAVE_STATE_LOAD -> invalidOrIncompatibleSaveState()
                ErrorContext.SAVE_STATE_SAVE -> saveStateWriteFailed()
                ErrorContext.BATTERY_SAVE_IMPORT -> invalidBatterySave()
                ErrorContext.BATTERY_SAVE_EXPORT -> batterySaveExportFailed()
                ErrorContext.BACKUP_EXPORT -> backupExportFailed()
                ErrorContext.SAF_ACCESS -> revokedOrMissingSafUri(SafTarget.GENERAL)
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
