package com.dualdex.emulator

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.BatteryReplaceJournal
import com.dualdex.emulator.storage.BatterySaveFormat
import com.dualdex.emulator.storage.LegacyCandidate
import com.dualdex.emulator.storage.LegacySaveCatalog
import com.dualdex.emulator.storage.MigrationResult
import com.dualdex.emulator.storage.MirrorStatus
import com.dualdex.emulator.storage.RomSaveMetadata
import com.dualdex.emulator.storage.SafMirrorStore
import com.dualdex.emulator.storage.SaveBackupExporter
import com.dualdex.emulator.storage.SaveShareStore
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.emulator.storage.SaveWriteResult
import com.dualdex.emulator.storage.UnifiedSaveArchive
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.StorageSchemaMigration
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

data class SaveSlotInfo(
    val slotIndex: Int,
    val exists: Boolean,
    val timestampMs: Long,
    val formattedDate: String,
    val sizeBytes: Long
)

data class LegacyMigrationResult(
    val filesFound: Int,
    val gameTitles: List<String>,
    val message: String
)

/**
 * Tracks a pre-existing boot-resume state whose load was skipped for the active ROM session
 * (for example while RetroAchievements Hardcore mode or set lookup was active).
 *
 * Scoped to both [romSha256] and [sessionGeneration] so switching or closing the ROM never
 * leaks protection across sessions.
 */
data class PreservedAutoResume(
    val romSha256: String,
    val sessionGeneration: Long,
    val resumeFileName: String
)

sealed class PreserveAutoResumeResult {
    data object None : PreserveAutoResumeResult()
    data class Preserved(val record: PreservedAutoResume) : PreserveAutoResumeResult()
    data class Failed(val reason: String) : PreserveAutoResumeResult()
}

data class SaveOpOutcome(
    val success: Boolean,
    val userMessage: String? = null
)

data class BackupStatus(
    val isSuccess: Boolean,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)

open class SaveStateManager(
    private val context: Context? = null,
    private val customBaseDir: File? = null,
    private val customSafStore: SafMirrorStore? = null,
    private val customLegacyCatalog: LegacySaveCatalog? = null,
    coreBridge: LibretroCoreBridge? = null,
    customCoordinator: LibretroCoreCoordinator? = null,
    private val customSettingsManager: SettingsManager? = null,
    private val customShareStore: SaveShareStore? = null,
    private val customShareExportExecutor: ExecutorService? = null,
    /** Replaces the PNG or JPEG capture of the current frame, which needs a device. */
    private val customFrameCapture: (() -> ByteArray?)? = null
) {
    var coreCoordinator: LibretroCoreCoordinator = customCoordinator
        ?: (if (coreBridge != null) LibretroCoreCoordinator(coreBridge) else LibretroCoreCoordinator.defaultInstance)
        set(value) {
            field.removeHardcoreActivationListener(hardcoreActivationListener)
            field = value
            value.addHardcoreActivationListener(hardcoreActivationListener)
        }

    var coreBridge: LibretroCoreBridge? = coreBridge
        set(value) {
            field = value
            coreCoordinator.bridge = value
        }

    init {
        if (coreBridge != null) {
            coreCoordinator.bridge = coreBridge
        }
    }

    private val settingsManager by lazy { customSettingsManager ?: context?.let { SettingsManager(it) } }

    private fun isStorageSchemaReadOnly(): Boolean = settingsManager?.isSchemaReadOnly == true
    private val safMirrorStore by lazy { customSafStore ?: SafMirrorStore(context) }
    private val legacyCatalog by lazy { customLegacyCatalog ?: LegacySaveCatalog(context) }
    val saveShareStore by lazy { customShareStore ?: SaveShareStore(context) }

    /**
     * Names the game the core holds. Advances, under [globalSaveLock], in the same transaction that
     * loads a game, so reopening the very same ROM is a new session too, and again when [closeGame]
     * unloads it, so a closed session is never current. Never 0 once a game loaded.
     */
    @Volatile var romSessionGeneration: Long = 0L
        private set

    /** [romSessionGeneration] of the game in the core, or null while none is loaded. */
    internal val loadedGameGeneration: Long?
        get() = if (activeIdentity != null) romSessionGeneration else null

    private data class UndoCapture(val sessionGeneration: Long, val romSha256: String)

    /** The load Undo can revert, or null. Set and used under the core lock, so Hardcore cannot start in between. */
    @Volatile
    private var undoCapture: UndoCapture? = null

    /**
     * Hardcore forbids returning to the state from before a load, for good: whichever way it starts,
     * the capture is dropped and its files erased, whether or not any screen is open. Runs with the
     * core lock held, so it must not take [globalSaveLock].
     */
    private val hardcoreActivationListener = Runnable {
        undoCapture = null
        activeIdentity?.let(::eraseUndoSnapshot)
    }

    private val inMemoryPreservedResumeByRomKey = mutableMapOf<String, String>()
    private val _preservedAutoResume = MutableStateFlow<PreservedAutoResume?>(null)
    val preservedAutoResume: StateFlow<PreservedAutoResume?> = _preservedAutoResume.asStateFlow()
    private val _backupStatus = MutableStateFlow<BackupStatus?>(null)
    val backupStatus: StateFlow<BackupStatus?> = _backupStatus.asStateFlow()
    private var failedAutoResumePreservationGeneration: Long? = null

    /**
     * True after a failed import whose rollback the core refused: the running game may hold a save the
     * player was told was not imported. Until a ROM load, a loaded battery save or a complete import
     * replaces it, neither it nor a state containing it is written to disk. Guarded by [globalSaveLock].
     */
    private var liveBatteryPersistenceBlocked = false
    private val shareExportSeqByRom = ConcurrentHashMap<String, AtomicLong>()

    /**
     * This session's `battery.sav` was refused, by the core or because it is not safely contained.
     * Until the next [setActiveGame], nothing in `battery.sav` (the refused bytes, a run begun from
     * blank SRAM, or a later import) may be rotated over the last good `.bak`.
     */
    private var batteryRejectedForSession = false

    @Volatile var activeIdentity: RomIdentity? = null
        set(value) {
            field = value
            if (value == null || !value.isValid ||
                !undoCapture?.romSha256.equals(value.sha256, ignoreCase = true)
            ) {
                undoCapture = null
            }
            if (value == null || !value.isValid ||
                _preservedAutoResume.value?.romSha256?.equals(value.sha256, ignoreCase = true) != true
            ) {
                _preservedAutoResume.value = null
                failedAutoResumePreservationGeneration = null
            }
        }
    var activeProfileName: String? = null
    var activeProfileId: String? = null

    private fun nativeLoadSaveRam(path: String): Boolean = coreCoordinator.loadSaveRam(path)
    private fun nativeFlushSaveRam(path: String): Boolean = coreCoordinator.flushSaveRam(path)
    private fun batterySaveFormat(): BatterySaveFormat? = coreCoordinator.executeExclusive {
        BatterySaveFormat.of(coreCoordinator.getSaveRamSize(), coreCoordinator.getRtcSize())
    }

    private fun canImport(format: BatterySaveFormat): Boolean {
        val maxSram = if (coreCoordinator.activeSystem == SystemId.NDS) {
            SystemDescriptor.forSystem(SystemId.NDS).maxSaveBytes
        } else MAX_SUPPORTED_SRAM_BYTES
        return format.sramBytes <= maxSram && format.rtcBytes <= UnifiedSaveArchive.MAX_RTC_BYTES
    }

    /** Sizes at which the existing `battery.sav` may become `.bak`; see [AtomicSaveFile.copyFromStaging]. */
    private fun rotatableBatterySizes(format: BatterySaveFormat?): Set<Long>? =
        if (batteryRejectedForSession) emptySet() else format?.acceptedBytes
    private fun nativeGetSaveStateSize(): Long = coreCoordinator.getSaveStateSize()
    private fun nativeSaveState(path: String): Boolean = coreCoordinator.saveState(path)
    private fun nativeLoadState(path: String): Boolean = coreCoordinator.loadState(path)
    private fun nativeResetCore() { coreCoordinator.resetCore() }

    init {
        coreCoordinator.addHardcoreActivationListener(hardcoreActivationListener)
    }

    /** Records the game just loaded into the core and returns its new [romSessionGeneration]. */
    fun setActiveGame(identity: RomIdentity, profileName: String? = null, profileId: String? = null): Long =
        synchronized(globalSaveLock) {
            romSessionGeneration++
            undoCapture = null
            batteryRejectedForSession = false
            liveBatteryPersistenceBlocked = false
            activeIdentity = identity
            activeProfileName = profileName
            activeProfileId = profileId
            _preservedAutoResume.value = null
            failedAutoResumePreservationGeneration = null
            if (identity.isValid) {
                // First: which states may resume depends on whether an interrupted restore was completed.
                settleInterruptedBatteryReplaceLocked(identity)
                // A ROM can load straight into Hardcore, before this identity was known to the listener.
                if (!coreCoordinator.raHardcorePolicy.mayLoadSaveState) eraseUndoSnapshot(identity)
                migrateOldBranchDirIfPresent(identity)
                recordMetadata(identity, profileId)
                restoreDurablePreservedAutoResumeLocked(identity)
            }
            romSessionGeneration
        }

    /** False when an interrupted battery replacement (see [BatteryReplaceJournal]) is still unsettled. */
    private fun settleInterruptedBatteryReplaceLocked(identity: RomIdentity): Boolean {
        if (isStorageSchemaReadOnly()) return true
        if (refusesSaveFolder("settleInterruptedBatteryReplace", identity)) return false
        return BatteryReplaceJournal.recover(canonicalRomDirPath(identity)).also { settled ->
            if (!settled) Log.e(TAG, "Interrupted battery replacement for ${identity.storageKey} could not be settled")
        }
    }

    internal fun canonicalBaseDirPath(): File =
        File(customBaseDir ?: context?.filesDir ?: File("build/test_saves"), "saves_v2")

    fun canonicalRomDirPath(identity: RomIdentity): File =
        File(canonicalBaseDirPath(), identity.storageKey)

    fun canonicalFilePath(identity: RomIdentity, fileName: String): File =
        File(canonicalRomDirPath(identity), fileName)

    private val canonicalBaseDir: File
        get() = canonicalBaseDirPath().apply {
            if (!exists()) mkdirs()
        }

    private fun stagingDirPath(): File =
        File(customBaseDir ?: context?.filesDir ?: File("build/test_saves"), "save_staging")

    private val stagingDir: File
        get() = stagingDirPath().apply {
            if (!exists()) mkdirs()
        }

    /** Only read from, so never created: creating it could follow a dangling link. */
    private val fallbackBaseDir: File
        get() = File(customBaseDir ?: context?.filesDir ?: File("build/test_saves"), "saves_fallback")

    fun getCanonicalRomDir(identity: RomIdentity): File {
        return File(canonicalBaseDir, identity.storageKey).apply {
            if (!exists()) mkdirs()
        }
    }

    fun getCanonicalFile(identity: RomIdentity, fileName: String): File {
        return File(getCanonicalRomDir(identity), fileName)
    }

    fun getStagingFile(identity: RomIdentity, fileName: String): File {
        return File(stagingDir, stagingName(identity, fileName))
    }

    private fun stagingName(identity: RomIdentity, fileName: String) = "${identity.storageKey}__$fileName"

    fun isUsingSaf(): Boolean = safMirrorStore.isSafConfigured() && safMirrorStore.getSafFolder() != null

    fun getSafMirrorStatus(identity: RomIdentity, fileName: String = "battery.sav"): MirrorStatus {
        // The check hashes the file, so it must not follow a link either.
        if (refusesSaveFolder("getSafMirrorStatus", identity, listOf(fileName))) return MirrorStatus.UNAVAILABLE
        val canonicalFile = canonicalFilePath(identity, fileName)
        return safMirrorStore.checkMirrorStatus(identity, fileName, canonicalFile)
    }

    fun getSaveDirectoryDescription(): String {
        val safRoot = safMirrorStore.getSafFolder()
        return if (safRoot != null) {
            safRoot.name?.let { "SAF ($it)" } ?: "SAF Folder"
        } else {
            "Internal App Storage (Private)"
        }
    }

    // ---------------------------------------------------------
    // Metadata Management
    // ---------------------------------------------------------

    private fun recordMetadata(
        identity: RomIdentity,
        profileId: String?,
        explicitStatus: MirrorStatus? = null
    ) {
        if (!identity.isValid || isStorageSchemaReadOnly()) return
        if (refusesSaveFolder("recordMetadata", identity, AtomicSaveFile.siblingNames(METADATA))) return
        val metaFile = getCanonicalFile(identity, METADATA)
        val existing = if (metaFile.exists()) {
            RomSaveMetadata.fromJson(metaFile.readText())
        } else null

        val finalStatus = explicitStatus ?: if (safMirrorStore.isSafConfigured()) {
            getSafMirrorStatus(identity)
        } else {
            MirrorStatus.UNAVAILABLE
        }

        val updated = RomSaveMetadata(
            sha256 = identity.sha256,
            displayName = identity.displayName,
            lastKnownProfileId = profileId ?: existing?.lastKnownProfileId,
            createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
            saveGeneration = (existing?.saveGeneration ?: 0L) + 1L,
            mirrorStatus = finalStatus
        )
        try {
            AtomicSaveFile.writeBytes(metaFile, updated.toJson().toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write metadata: ${e.message}")
        }
    }

    // ---------------------------------------------------------
    // Old Branch Title+12Hash Migration
    // ---------------------------------------------------------

    /** Why the existing old-branch folder [oldDir] may not be migrated, or null. Checks each folder from the legacy root down. */
    private fun validateOldBranchDir(oldDir: File): String? {
        val rootPath = fallbackBaseDir.toPath()
        val dirPath = oldDir.toPath()
        if (Files.isSymbolicLink(rootPath)) return "the legacy saves root is a symbolic link"
        if (Files.isSymbolicLink(dirPath)) return "the legacy ROM folder is a symbolic link"
        val rootRealPath = rootPath.toRealPath()
        val dirRealPath = dirPath.toRealPath()
        if (!dirRealPath.startsWith(rootRealPath) || dirRealPath == rootRealPath) {
            return "the legacy ROM folder escapes the legacy saves root"
        }
        if (Files.isSymbolicLink(dirPath.resolve(".migration_in_progress"))) return "its progress marker is a symbolic link"
        return null
    }

    fun migrateOldBranchDirIfPresent(identity: RomIdentity): Boolean {
        if (!identity.isValid || isStorageSchemaReadOnly() || refusesSaveFolder("migrateOldBranch", identity)) return false
        val canonicalDir = getCanonicalRomDir(identity)

        // Check fallbackBaseDir for <sanitizedTitle>__<shortHash>
        val oldKey = identity.legacyStorageKey
        val oldDir = File(fallbackBaseDir, oldKey)
        if (!oldDir.exists() || !oldDir.isDirectory) return false

        // Before the marker is checked, created or deleted, or any file is listed.
        validateOldBranchDir(oldDir)?.let { reason ->
            Log.e(TAG, "Refusing old-branch migration for $oldKey: $reason")
            return false
        }
        val inProgressMarker = File(oldDir, ".migration_in_progress")
        val resumingIncomplete = inProgressMarker.exists()

        val canonicalHasSaves = canonicalDir.listFiles { f ->
            f.isFile && (f.name.endsWith(".sav") || f.name.endsWith(".state"))
        }?.isNotEmpty() == true

        if (canonicalHasSaves && !resumingIncomplete) return false

        // Linked files are left where they are: a copy would turn outside content into a regular save file.
        val (linkedFiles, oldFiles) = (oldDir.listFiles { f ->
            !AtomicSaveFile.isInternalSidecarName(f.name) && (f.isFile || Files.isSymbolicLink(f.toPath()))
        } ?: return false).partition { Files.isSymbolicLink(it.toPath()) }
        for (file in linkedFiles) Log.e(TAG, "Not migrating ${file.name} from $oldKey: it is a symbolic link")
        // Without the file that says how old a state may be, no migrated state is safe to resume by itself.
        val freshnessUnknown = linkedFiles.any { it.name == SaveStateFiles.BATTERY || it.name == SaveStateFiles.RESUME_BARRIER }

        if (oldFiles.isEmpty()) return false

        if (!resumingIncomplete) {
            val markerCreated = try {
                inProgressMarker.writeText("1")
                inProgressMarker.exists()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to mark old-branch migration in progress for $oldKey: ${e.message}")
                false
            }
            if (!markerCreated) return false
        }

        Log.i(TAG, "Migrating old branch save directory from $oldKey to canonical ${identity.storageKey} (resuming=$resumingIncomplete)")
        var migratedAny = false
        var allMigrated = true
        for (file in oldFiles) {
            val target = File(canonicalDir, file.name)
            // When resuming an incomplete migration, protect any canonical file that already exists
            // (including newer saves created after the partial pass) and only migrate missing files.
            if (target.isFile && target.length() > 0L) {
                continue
            }
            val sourceExcluded = AtomicSaveFile.isAutoLoadExcluded(file)
            val isStateFile = file.name.endsWith(".state")
            val isFreshnessAnchor = file.name == SaveStateFiles.BATTERY ||
                file.name == SaveStateFiles.RESUME_BARRIER
            if (AtomicSaveFile.copyFromStaging(
                    stagingFile = file,
                    targetFile = target,
                    markAutoLoadExcluded = sourceExcluded || (isStateFile && freshnessUnknown),
                    preserveSourceTimestampForAutoLoad = isStateFile,
                    preserveSourceTimestamp = isFreshnessAnchor
                )
            ) {
                migratedAny = true
            } else {
                allMigrated = false
            }
        }

        if (allMigrated) {
            inProgressMarker.delete()
            val bakDir = File(fallbackBaseDir, "${oldKey}.migrated.bak")
            oldDir.renameTo(bakDir)
        }
        return migratedAny
    }

    // ---------------------------------------------------------
    // Save States (Slots 1..SLOT_COUNT)
    // ---------------------------------------------------------

    /**
     * Must be called with [globalSaveLock] held (a ROM switch holds it for its whole transaction).
     * A deferred caller (e.g. a controller shortcut) may carry an identity captured before a ROM switch;
     * the core would then hold a different ROM and the state would land in the wrong ROM's files.
     */
    private fun isLoadedRom(identity: RomIdentity): Boolean =
        activeIdentity?.sha256.equals(identity.sha256, ignoreCase = true)

    /**
     * True when the running game's battery RAM is left over from a failed import and must never reach
     * disk. Leaving the game then skips the usual flush; it could not succeed, and reloading is the way out.
     */
    fun mustDiscardLiveBattery(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        liveBatteryPersistenceBlocked && isLoadedRom(identity)
    }

    private fun refuse(op: String, identity: RomIdentity): Boolean {
        if (!identity.isValid) {
            Log.e(TAG, "Refusing $op on invalid RomIdentity")
            return true
        }
        if (!isLoadedRom(identity)) {
            Log.w(TAG, "Refusing $op: ${identity.displayName} is not the loaded ROM")
            return true
        }
        return false
    }

    /** A later changed battery must also outrank live states written past a future-dated barrier. */
    private fun copyLiveSave(stagingFile: File, targetFile: File, expectedPriorSizes: Set<Long>?): Boolean {
        val timestamp = try {
            SaveStateFiles.nextStateTimestamp(checkNotNull(targetFile.parentFile))
        } catch (failure: IOException) {
            Log.e(TAG, "Cannot order new save safely", failure)
            return false
        }
        return AtomicSaveFile.copyFromStaging(
            stagingFile, targetFile, expectedPriorSizes = expectedPriorSizes, modifiedTime = timestamp
        )
    }

    /** Serializes the core into [fileName] via staging; the previous file is kept as `.bak` by [AtomicSaveFile]. */
    private fun writeState(identity: RomIdentity, fileName: String): File? {
        // A state carries the live battery RAM, and boot resume would bring it back after a reload.
        if (liveBatteryPersistenceBlocked) {
            Log.e(TAG, "Refusing to write $fileName: $LIVE_BATTERY_BLOCKED_MESSAGE")
            return null
        }
        if (refusesStatePaths("write", identity, fileName)) return null
        val stagingFile = getStagingFile(identity, fileName)
        val ok = nativeSaveState(stagingFile.absolutePath)
        if (!ok || !stagingFile.exists() || stagingFile.length() == 0L) return null
        val canonicalFile = getCanonicalFile(identity, fileName)
        val expectedStateSize = nativeGetSaveStateSize().takeIf { it > 0 }
        return canonicalFile.takeIf {
            copyLiveSave(
                stagingFile = stagingFile,
                targetFile = it,
                expectedPriorSizes = expectedStateSize?.let { size -> setOf(size) }
            )
        }
    }

    /**
     * Validates and loads [fileName]. With [snapshotUndo] the current state is first written to
     * `undo_load.state`, so an accidental load can be reverted with [undoLoad].
     * When [allowRecovery] is false (used by automatic boot resume after candidate recovery and
     * eligibility checks have already completed under [globalSaveLock]), refuses to retry backup
     * recovery or load any file marked `.no_autoload`.
     */
    private fun loadStateFile(
        identity: RomIdentity,
        fileName: String,
        snapshotUndo: Boolean,
        allowRecovery: Boolean = true
    ): Boolean {
        if (!coreCoordinator.raHardcorePolicy.mayLoadSaveState) return false
        // Before anything is recovered, cleaned up, read or staged: a link could lead outside the save folders.
        if (refusesStatePaths("load", identity, fileName)) return false
        val readOnly = isStorageSchemaReadOnly()
        val canonicalFile = if (readOnly) {
            canonicalFilePath(identity, fileName)
        } else {
            getCanonicalFile(identity, fileName)
        }
        val expectedSize = nativeGetSaveStateSize()
        if (allowRecovery && !readOnly) {
            AtomicSaveFile.recoverInterrupted(canonicalFile, if (expectedSize > 0) expectedSize else null)
        } else if (!allowRecovery && AtomicSaveFile.isAutoLoadExcluded(canonicalFile)) {
            Log.w(TAG, "Refusing automatic load of $fileName: durable auto-load exclusion marker present")
            return false
        }
        if (!canonicalFile.exists() || canonicalFile.length() == 0L) return false
        if (expectedSize > 0 && canonicalFile.length() != expectedSize) {
            Log.e(TAG, "$fileName size mismatch: expected $expectedSize, got ${canonicalFile.length()}")
            return false
        }
        val stagingFile = getStagingFile(identity, fileName)
        canonicalFile.copyTo(stagingFile, overwrite = true)
        if (!stagingFile.exists() || stagingFile.length() == 0L) return false
        // One core transaction, so Hardcore starts either before it (and the load is refused) or after
        // it (and the listener finds the finished snapshot to erase).
        return coreCoordinator.executeExclusive {
            if (!coreCoordinator.raHardcorePolicy.mayLoadSaveState) return@executeExclusive false
            var captured = false
            if (snapshotUndo) {
                undoCapture = null
                if (!readOnly) {
                    // Drop the previous undo first: if the new snapshot fails, the UI must not offer an
                    // undo that reverts to some older, unrelated point. The load itself still proceeds.
                    getCanonicalFile(identity, SaveStateFiles.UNDO_LOAD).delete()
                    captured = writeState(identity, SaveStateFiles.UNDO_LOAD) != null
                    if (!captured) Log.w(TAG, "Could not snapshot undo state before loading $fileName; no undo offered")
                }
            }
            val loaded = nativeLoadState(stagingFile.absolutePath)
            if (captured && loaded) undoCapture = UndoCapture(romSessionGeneration, identity.sha256.lowercase())
            loaded
        }
    }

    /** Deletes the undo state with its backup, sidecars and staging copy, unless a newer app owns the storage. */
    private fun eraseUndoSnapshot(identity: RomIdentity) {
        if (!identity.isValid || isStorageSchemaReadOnly()) return
        AtomicSaveFile.deleteWithSiblings(canonicalFilePath(identity, SaveStateFiles.UNDO_LOAD))
        AtomicSaveFile.deleteWithSiblings(File(stagingDirPath(), stagingName(identity, SaveStateFiles.UNDO_LOAD)))
    }

    fun saveSlot(identity: RomIdentity, slotIndex: Int): Boolean = synchronized(globalSaveLock) {
        if (refuse("saveSlot", identity) || isStorageSchemaReadOnly()) return false
        if (slotIndex !in 1..SaveStateFiles.SLOT_COUNT) return false
        val fileName = SaveStateFiles.slotState(slotIndex)
        val canonicalFile = writeState(identity, fileName) ?: return false
        writeThumbnail(identity, slotIndex)
        safMirrorStore.mirrorFile(identity, fileName, canonicalFile)
        recordMetadata(identity, activeProfileId)
        return true
    }

    fun loadSlot(
        identity: RomIdentity,
        slotIndex: Int,
        profileName: String? = null,
        profileId: String? = null
    ): Boolean = loadSlotDetailed(identity, slotIndex, profileName, profileId).success

    fun loadSlotDetailed(
        identity: RomIdentity,
        slotIndex: Int,
        profileName: String? = null,
        profileId: String? = null
    ): SaveOpOutcome = synchronized(globalSaveLock) {
        val label = "Slot $slotIndex"
        if (refuse("loadSlot", identity)) {
            return SaveOpOutcome(false, UserFacingErrorMapper.invalidOrIncompatibleSaveState(label))
        }
        if (!coreCoordinator.raHardcorePolicy.mayLoadSaveState) {
            return SaveOpOutcome(false, UserFacingErrorMapper.invalidOrIncompatibleSaveState(label, hardcoreBlocked = true))
        }
        val fileName = SaveStateFiles.slotState(slotIndex)
        val loaded = loadStateFile(identity, fileName, snapshotUndo = true)
        if (loaded) {
            if (!isStorageSchemaReadOnly()) {
                AtomicSaveFile.clearAutoLoadExcluded(getCanonicalFile(identity, fileName))
            }
            if (preservedAutoResumeFor(identity)?.resumeFileName == fileName) {
                clearPreservedAutoResumeLocked(identity)
            }
            return SaveOpOutcome(true)
        }
        return SaveOpOutcome(false, UserFacingErrorMapper.invalidOrIncompatibleSaveState(label))
    }

    private fun hasCurrentSessionUndoLocked(identity: RomIdentity): Boolean {
        if (!identity.isValid || isStorageSchemaReadOnly() || !isLoadedRom(identity)) return false
        if (undoCapture != UndoCapture(romSessionGeneration, identity.sha256.lowercase())) return false
        if (refusesStatePaths("check", identity, SaveStateFiles.UNDO_LOAD)) return false
        return canonicalFilePath(identity, SaveStateFiles.UNDO_LOAD).let { it.isFile && it.length() > 0L }
    }

    /** Reverts the most recent slot/quick load by restoring the state captured just before it. */
    fun undoLoad(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        if (refuse("undoLoad", identity)) return false
        return coreCoordinator.executeExclusive {
            hasCurrentSessionUndoLocked(identity) &&
                loadStateFile(identity, SaveStateFiles.UNDO_LOAD, snapshotUndo = false)
        }
    }

    fun hasUndoLoad(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        hasCurrentSessionUndoLocked(identity)
    }

    /**
     * Best effort: a missing thumbnail never fails the save. The slot now holds another state, so when
     * no picture of it can be stored the old one is deleted rather than shown for the wrong state.
     */
    private fun writeThumbnail(identity: RomIdentity, slotIndex: Int) {
        val thumbnails = SaveStateThumbnailStore(canonicalBaseDirPath())
        val image = if (customFrameCapture != null) runCatching(customFrameCapture).getOrNull() else captureFramePng()
        if (image == null || !thumbnails.write(identity.storageKey, slotIndex, image)) {
            thumbnails.delete(identity.storageKey, slotIndex)
        }
    }

    /** The current frame as a PNG, or null when there is none (always off-device). */
    private fun captureFramePng(): ByteArray? {
        if (context == null) return null
        return try {
            val buffer = java.nio.ByteBuffer.allocateDirect(CoreVideoGeometry.MAX_FRAME_BYTES)
            val meta = IntArray(4) // width, height, pitch, pixelFormat
            if (!coreCoordinator.getVideoFrame(buffer, meta)) return null
            val (w, h, pitch, fmt) = meta.toList()
            if (w <= 0 || h <= 0 || pitch <= 0 || pitch.toLong() * h > buffer.capacity()) return null
            val bytes = ByteArray(pitch * h).also { buffer.position(0); buffer.get(it) }
            val bitmap = android.graphics.Bitmap.createBitmap(
                SaveStateFiles.opaqueArgb(bytes, w, h, pitch, fmt), w, h, android.graphics.Bitmap.Config.ARGB_8888
            ) ?: return null
            // Both DS screens at 4x exceed the thumbnail store's limit even in a valid frame.
            val longest = maxOf(w, h)
            val thumbnail = if (longest > 512) {
                android.graphics.Bitmap.createScaledBitmap(bitmap, w * 512 / longest, h * 512 / longest, true)
            } else bitmap
            try {
                val png = ByteArrayOutputStream()
                if (thumbnail.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png)) png.toByteArray() else null
            } finally {
                if (thumbnail !== bitmap) thumbnail.recycle()
                bitmap.recycle()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Slot thumbnail skipped: ${t.message}")
            null
        }
    }

    // ---------------------------------------------------------
    // Manual Quick Save vs Auto Resume State
    // ---------------------------------------------------------

    fun quickSave(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        if (refuse("quickSave", identity) || isStorageSchemaReadOnly()) return false
        val canonicalFile = writeState(identity, SaveStateFiles.QUICK_SAVE) ?: return false
        safMirrorStore.mirrorFile(identity, SaveStateFiles.QUICK_SAVE, canonicalFile)
        recordMetadata(identity, activeProfileId)
        return true
    }

    fun quickLoad(
        identity: RomIdentity,
        profileName: String? = null,
        profileId: String? = null
    ): Boolean = quickLoadDetailed(identity, profileName, profileId).success

    fun quickLoadDetailed(
        identity: RomIdentity,
        profileName: String? = null,
        profileId: String? = null
    ): SaveOpOutcome = synchronized(globalSaveLock) {
        val label = "Quick Save"
        if (refuse("quickLoad", identity)) {
            return SaveOpOutcome(false, UserFacingErrorMapper.invalidOrIncompatibleSaveState(label))
        }
        if (!coreCoordinator.raHardcorePolicy.mayLoadSaveState) {
            return SaveOpOutcome(false, UserFacingErrorMapper.invalidOrIncompatibleSaveState(label, hardcoreBlocked = true))
        }
        val loaded = loadStateFile(identity, SaveStateFiles.QUICK_SAVE, snapshotUndo = true)
        if (loaded) {
            if (!isStorageSchemaReadOnly()) {
                AtomicSaveFile.clearAutoLoadExcluded(getCanonicalFile(identity, SaveStateFiles.QUICK_SAVE))
            }
            if (preservedAutoResumeFor(identity)?.resumeFileName == SaveStateFiles.QUICK_SAVE) {
                clearPreservedAutoResumeLocked(identity)
            }
            return SaveOpOutcome(true)
        }
        return SaveOpOutcome(false, UserFacingErrorMapper.invalidOrIncompatibleSaveState(label))
    }

    private fun deleteDurablePreservedMarkerLocked(identity: RomIdentity) {
        if (isStorageSchemaReadOnly() || refusesSaveFolder("deletePreservedMarker", identity)) return
        AtomicSaveFile.deleteWithSiblings(canonicalFilePath(identity, SaveStateFiles.PRESERVED_AUTO_RESUME))
    }

    private fun clearPreservedAutoResumeLocked(identity: RomIdentity) {
        if (identity.isValid) {
            inMemoryPreservedResumeByRomKey.remove(identity.storageKey)
        }
        if (_preservedAutoResume.value?.romSha256?.equals(identity.sha256, ignoreCase = true) == true) {
            _preservedAutoResume.value = null
        }
        if (identity.isValid && !isStorageSchemaReadOnly()) {
            deleteDurablePreservedMarkerLocked(identity)
        }
    }

    private fun hasFailedAutoResumePreservationLocked(identity: RomIdentity): Boolean =
        identity.isValid && isLoadedRom(identity) && failedAutoResumePreservationGeneration == romSessionGeneration

    private fun recoverResumeCandidatesLocked(dir: File, expectedSize: Long?): Set<String> {
        if (isStorageSchemaReadOnly()) {
            return SaveStateFiles.allResumeStateNames.filter { name ->
                val candidate = File(dir, name)
                AtomicSaveFile.isAutoLoadExcluded(candidate) || (expectedSize != null && candidate.length() != expectedSize)
            }.toSet()
        }
        val excluded = mutableSetOf<String>()
        for (name in SaveStateFiles.allResumeStateNames) {
            val candidate = File(dir, name)
            val bak = File(dir, "$name.bak")
            if (candidate.exists() || bak.exists()) {
                val outcome = AtomicSaveFile.recoverInterruptedDetailed(candidate, expectedSize)
                if (outcome == AtomicSaveFile.RecoveryOutcome.UNAVAILABLE ||
                    outcome == AtomicSaveFile.RecoveryOutcome.RESTORED_WITHOUT_ORIGINAL_TIMESTAMP
                ) {
                    excluded += name
                }
            }
        }
        return excluded
    }

    /**
     * When the resume barrier was set, or 0 when there is none. A barrier that is a link says nothing
     * about when it was set, so then no state is new enough to resume.
     */
    private fun resumeBarrierMsLocked(identity: RomIdentity): Long =
        if (refusesSaveFolder("readResumeBarrier", identity, listOf(SaveStateFiles.RESUME_BARRIER))) {
            Long.MAX_VALUE
        } else {
            canonicalFilePath(identity, SaveStateFiles.RESUME_BARRIER).lastModified()
        }

    private fun isPreservedTargetValidLocked(
        identity: RomIdentity,
        dir: File,
        fileName: String,
        readOnly: Boolean
    ): Boolean {
        if (fileName.isEmpty() || !SaveStateFiles.isResumeStateName(fileName)) return false
        if (refusesSaveFolder("readPreservedState", identity, AtomicSaveFile.siblingNames(fileName))) return false
        val target = File(dir, fileName)
        val expectedSize = if (isLoadedRom(identity)) nativeGetSaveStateSize().takeIf { it > 0 } else null
        val isAutoLoadExcluded = if (!readOnly) {
            val outcome = AtomicSaveFile.recoverInterruptedDetailed(target, expectedSize)
            if (outcome == AtomicSaveFile.RecoveryOutcome.UNAVAILABLE) return false
            outcome == AtomicSaveFile.RecoveryOutcome.RESTORED_WITHOUT_ORIGINAL_TIMESTAMP ||
                AtomicSaveFile.isAutoLoadExcluded(target)
        } else {
            AtomicSaveFile.isAutoLoadExcluded(target)
        }
        val barrier = resumeBarrierMsLocked(identity)
        val invalidatedByBarrier = barrier > 0L && (
            isAutoLoadExcluded || target.lastModified() <= barrier
            )
        // Read-only storage is not recovered above, so the size is checked here for both.
        val hasValidSize = if (expectedSize != null) target.length() == expectedSize else target.length() > 0L
        return target.isFile && hasValidSize && !invalidatedByBarrier
    }

    private fun readDurablePreservedFileNameLocked(identity: RomIdentity): String? {
        if (!identity.isValid) return null
        val readOnly = isStorageSchemaReadOnly()
        val markerNames = AtomicSaveFile.siblingNames(SaveStateFiles.PRESERVED_AUTO_RESUME)
        if (refusesSaveFolder("readPreservedMarker", identity, markerNames)) {
            // Dropped like any other unusable marker (a link is removed, not followed), or a new one could never be written.
            if (!readOnly) deleteDurablePreservedMarkerLocked(identity)
            return null
        }
        val dir = if (readOnly) canonicalRomDirPath(identity) else getCanonicalRomDir(identity)
        if (readOnly && (!dir.exists() || !dir.isDirectory)) return null
        val markerFile = File(dir, SaveStateFiles.PRESERVED_AUTO_RESUME)
        if (!readOnly && !AtomicSaveFile.recoverInterrupted(markerFile)) return null
        if (!markerFile.isFile || markerFile.length() == 0L) return null
        val fileName = runCatching { markerFile.readText(Charsets.UTF_8).trim() }.getOrNull()
        if (fileName.isNullOrEmpty() || !isPreservedTargetValidLocked(identity, dir, fileName, readOnly)) {
            if (!readOnly) deleteDurablePreservedMarkerLocked(identity)
            return null
        }
        return fileName
    }

    private fun readInMemoryPreservedFileNameLocked(identity: RomIdentity): String? {
        if (!identity.isValid || !isStorageSchemaReadOnly()) return null
        val candidate = inMemoryPreservedResumeByRomKey[identity.storageKey] ?: return null
        val dir = canonicalRomDirPath(identity)
        if (!dir.exists() || !dir.isDirectory ||
            !isPreservedTargetValidLocked(identity, dir, candidate, readOnly = true)
        ) {
            inMemoryPreservedResumeByRomKey.remove(identity.storageKey)
            return null
        }
        return candidate
    }

    private fun restoreDurablePreservedAutoResumeLocked(identity: RomIdentity): PreservedAutoResume? {
        val fileName = readDurablePreservedFileNameLocked(identity)
            ?: readInMemoryPreservedFileNameLocked(identity)
            ?: run {
                _preservedAutoResume.value = null
                return null
            }
        val record = PreservedAutoResume(
            romSha256 = identity.sha256.lowercase(),
            sessionGeneration = romSessionGeneration,
            resumeFileName = fileName
        )
        _preservedAutoResume.value = record
        return record
    }

    fun preservedAutoResumeFor(identity: RomIdentity): PreservedAutoResume? = synchronized(globalSaveLock) {
        val record = _preservedAutoResume.value ?: return null
        if (!identity.isValid || !isLoadedRom(identity)) return null
        if (record.sessionGeneration != romSessionGeneration) return null
        if (!record.romSha256.equals(identity.sha256, ignoreCase = true)) return null
        return record
    }

    fun hasPreservedAutoResume(identity: RomIdentity): Boolean =
        preservedAutoResumeFor(identity) != null

    /**
     * Records that boot-time auto-resume was skipped for the active ROM session (e.g. while
     * RetroAchievements Hardcore mode or set lookup is active), when an eligible resume state
     * or an already-preserved durable reference exists on disk. While preserved, automatic
     * [saveAutoResume] writes will not overwrite the preserved auto-resume slot until the player
     * explicitly resolves it.
     *
     * When the storage schema is read-only (newer DualDex version), keeps the skipped resume
     * reference in memory ([inMemoryPreservedResumeByRomKey]) without writing marker files on disk.
     * Otherwise fails closed if an eligible resume state exists and the durable marker cannot be
     * written: returns [PreserveAutoResumeResult.Failed] without publishing an in-memory record
     * and blocks [saveAutoResume] / [closeGame] for this session.
     */
    fun preserveSkippedAutoResume(identity: RomIdentity): PreserveAutoResumeResult = synchronized(globalSaveLock) {
        if (refuse("preserveSkippedAutoResume", identity)) {
            return PreserveAutoResumeResult.Failed("ROM is not active")
        }
        val existingPreserved = readDurablePreservedFileNameLocked(identity)
            ?: readInMemoryPreservedFileNameLocked(identity)
        if (existingPreserved != null) {
            failedAutoResumePreservationGeneration = null
            val record = PreservedAutoResume(
                romSha256 = identity.sha256.lowercase(),
                sessionGeneration = romSessionGeneration,
                resumeFileName = existingPreserved
            )
            _preservedAutoResume.value = record
            return PreserveAutoResumeResult.Preserved(record)
        }
        if (refusesSaveFolder("preserveSkippedAutoResume", identity)) {
            // Nothing in there can be resumed, and writeState refuses the folder too.
            failedAutoResumePreservationGeneration = null
            _preservedAutoResume.value = null
            return PreserveAutoResumeResult.None
        }
        val readOnly = isStorageSchemaReadOnly()
        val dir = if (readOnly) canonicalRomDirPath(identity) else getCanonicalRomDir(identity)
        if (readOnly && (!dir.exists() || !dir.isDirectory)) {
            failedAutoResumePreservationGeneration = null
            _preservedAutoResume.value = null
            return PreserveAutoResumeResult.None
        }
        val expectedSize = nativeGetSaveStateSize().takeIf { it > 0 }
        val excludedNames = recoverResumeCandidatesLocked(dir, expectedSize)
        val barrier = resumeBarrierMsLocked(identity)
        val newest = SaveStateFiles.newestResumeState(
            dir = dir,
            barrierMs = barrier,
            excludedNames = excludedNames
        )
        if (newest == null) {
            failedAutoResumePreservationGeneration = null
            _preservedAutoResume.value = null
            return PreserveAutoResumeResult.None
        }
        if (readOnly) {
            failedAutoResumePreservationGeneration = null
            inMemoryPreservedResumeByRomKey[identity.storageKey] = newest.name
            val record = PreservedAutoResume(
                romSha256 = identity.sha256.lowercase(),
                sessionGeneration = romSessionGeneration,
                resumeFileName = newest.name
            )
            _preservedAutoResume.value = record
            return PreserveAutoResumeResult.Preserved(record)
        }
        val markerFile = File(dir, SaveStateFiles.PRESERVED_AUTO_RESUME)
        if (!AtomicSaveFile.writeBytes(markerFile, newest.name.toByteArray(Charsets.UTF_8))) {
            Log.e(TAG, "Failed to persist durable preserved auto-resume marker for ${identity.storageKey}")
            _preservedAutoResume.value = null
            failedAutoResumePreservationGeneration = romSessionGeneration
            return PreserveAutoResumeResult.Failed(
                "Could not durably protect skipped boot-resume state (${newest.name})"
            )
        }
        failedAutoResumePreservationGeneration = null
        val record = PreservedAutoResume(
            romSha256 = identity.sha256.lowercase(),
            sessionGeneration = romSessionGeneration,
            resumeFileName = newest.name
        )
        _preservedAutoResume.value = record
        return PreserveAutoResumeResult.Preserved(record)
    }

    /**
     * Explicitly restores the preserved boot-resume state once state loading is permitted (e.g.
     * after RetroAchievements lookup resolves to Softcore / no achievement set). Bound to
     * [expected] under [globalSaveLock] so a stale UI click from an earlier session generation
     * of the same ROM cannot restore a newer session's record. Fails closed while Hardcore mode
     * blocks state loading, leaving the preserved state protected.
     */
    fun restorePreservedAutoResume(
        identity: RomIdentity,
        expected: PreservedAutoResume
    ): Boolean = synchronized(globalSaveLock) {
        if (refuse("restorePreservedAutoResume", identity)) return false
        val record = preservedAutoResumeFor(identity) ?: return false
        if (record != expected) return false
        val loaded = loadStateFile(identity, record.resumeFileName, snapshotUndo = true)
        if (loaded) {
            if (!isStorageSchemaReadOnly()) {
                AtomicSaveFile.clearAutoLoadExcluded(getCanonicalFile(identity, record.resumeFileName))
            }
            clearPreservedAutoResumeLocked(identity)
        }
        return loaded
    }

    /**
     * Explicitly discards preservation so the player keeps the current session and re-enables
     * automatic [saveAutoResume] writes for this session. Bound to [expected] under
     * [globalSaveLock] so a stale UI click cannot dismiss a newer session's record.
     */
    fun keepCurrentSessionOverPreservedAutoResume(
        identity: RomIdentity,
        expected: PreservedAutoResume
    ): Boolean = synchronized(globalSaveLock) {
        if (refuse("keepCurrentSessionOverPreservedAutoResume", identity)) return false
        val record = preservedAutoResumeFor(identity) ?: return false
        if (record != expected) return false
        clearPreservedAutoResumeLocked(identity)
        return true
    }

    fun saveAutoResume(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        if (refuse("saveAutoResume", identity) || isStorageSchemaReadOnly()) return false
        if (hasFailedAutoResumePreservationLocked(identity)) {
            Log.e(TAG, "Refusing saveAutoResume for ${identity.storageKey}: durable preservation of skipped boot-resume state failed")
            return false
        }
        if (preservedAutoResumeFor(identity) != null) {
            Log.i(TAG, "Skipping saveAutoResume for ${identity.storageKey}: preserving skipped boot-resume state")
            return false
        }
        // Until this is settled, the state on disk may be barred by mistake; do not rotate it away.
        if (!settleInterruptedBatteryReplaceLocked(identity)) return false
        return writeState(identity, SaveStateFiles.AUTO_RESUME) != null
    }

    fun loadAutoResume(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        if (refuse("loadAutoResume", identity)) return false
        val loaded = loadStateFile(identity, SaveStateFiles.AUTO_RESUME, snapshotUndo = false)
        if (loaded) {
            if (!isStorageSchemaReadOnly()) {
                AtomicSaveFile.clearAutoLoadExcluded(getCanonicalFile(identity, SaveStateFiles.AUTO_RESUME))
            }
            if (preservedAutoResumeFor(identity)?.resumeFileName == SaveStateFiles.AUTO_RESUME) {
                clearPreservedAutoResumeLocked(identity)
            }
        }
        return loaded
    }

    /**
     * Boot-time resume: loads the newest of auto-resume and the manual states (see
     * [SaveStateFiles.newestResumeState]), honouring the barrier set by [clearAutoResume].
     * Returns the loaded file name, or null when nothing was loaded (the game boots normally).
     */
    fun loadNewestResumeState(identity: RomIdentity): String? = synchronized(globalSaveLock) {
        if (refuse("loadNewestResumeState", identity) || !hasContainedSaveFolders(identity)) return null
        val readOnly = isStorageSchemaReadOnly()
        val dir = if (readOnly) canonicalRomDirPath(identity) else getCanonicalRomDir(identity)
        if (readOnly && (!dir.exists() || !dir.isDirectory)) return null
        val expectedSize = nativeGetSaveStateSize().takeIf { it > 0 }
        val excludedNames = recoverResumeCandidatesLocked(dir, expectedSize)
        val barrier = resumeBarrierMsLocked(identity)
        val newest = SaveStateFiles.newestResumeState(
            dir = dir,
            barrierMs = barrier,
            excludedNames = excludedNames
        ) ?: return null
        val loadedName = newest.name.takeIf {
            loadStateFile(identity, it, snapshotUndo = false, allowRecovery = false)
        }
        if (loadedName != null && preservedAutoResumeFor(identity)?.resumeFileName == loadedName) {
            clearPreservedAutoResumeLocked(identity)
        }
        return loadedName
    }

    /**
     * Deletes the auto-resume state and makes every existing state ineligible for boot-time
     * resume, so a stale state can't roll back a battery save that was just replaced.
     * Manual slots stay on disk and remain loadable by hand.
     */
    fun clearAutoResume(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        if (!publishResumeBarrier(identity)) return false
        deleteAutoResumeLocked(identity)
        true
    }

    /** Called under globalSaveLock. A failed publication must never discard a resume state. */
    private fun publishResumeBarrier(identity: RomIdentity): Boolean {
        if (!identity.isValid || isStorageSchemaReadOnly()) return false
        if (refusesStatePaths("publish", identity, SaveStateFiles.RESUME_BARRIER)) return false
        if (!settleInterruptedBatteryReplaceLocked(identity)) return false
        return try {
            val dir = getCanonicalRomDir(identity)
            val timestamp = SaveStateFiles.nextStateTimestamp(dir)
            val staged = getStagingFile(identity, SaveStateFiles.RESUME_BARRIER)
            staged.writeText(timestamp.toString())
            AtomicSaveFile.copyFromStaging(staged, File(dir, SaveStateFiles.RESUME_BARRIER), modifiedTime = timestamp)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write resume barrier: ${e.message}")
            false
        }
    }

    private fun deleteAutoResumeLocked(identity: RomIdentity) {
        clearPreservedAutoResumeLocked(identity)
        val autoResumeFile = canonicalFilePath(identity, SaveStateFiles.AUTO_RESUME)
        autoResumeFile.delete()
        AtomicSaveFile.autoLoadExcludedFile(autoResumeFile).delete()
        AtomicSaveFile.backupProvenanceFile(autoResumeFile).delete()
    }

    // ---------------------------------------------------------
    // Restart / Close
    // ---------------------------------------------------------

    /** Flushes the battery save, then resets the core. Refuses (no reset) if the flush fails. */
    fun restartGame(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        if (refuse("restartGame", identity)) return false
        if (hasFailedAutoResumePreservationLocked(identity)) return false
        if (flushBatterySave(identity) !is SaveWriteResult.Success) return false
        nativeResetCore()
        return true
    }

    /**
     * Close Game, in this order: [pauseEmulation] (caller stops the frame loop and polling), write
     * the battery save and the resume state (unless a skipped boot-resume state is preserved), and
     * only if both succeeded unload the ROM. If a save fails or throws nothing is unloaded and
     * [resumeEmulation] restarts the game. Once the core has let go of the ROM the game is over,
     * even if the unload then throws: emulation stays paused and [onUnloading] tells the caller to
     * clear its session. It runs under the save and core locks, so it must not take other locks.
     *
     * [expectedSession] is the [romSessionGeneration] the user asked to close. A request for a game
     * that is no longer loaded, because it was closed already or another game or the same ROM again
     * was loaded meanwhile, is refused before it touches anything: neither callback runs, and a
     * newer game is not saved or unloaded. The checks, the callbacks, the saves, and the unload
     * share one [globalSaveLock] hold, so no ROM switch or other close can come between them.
     * After a refused import rollback, [mustDiscardLiveBattery] requires unloading without saving.
     */
    fun closeGame(
        identity: RomIdentity,
        pauseEmulation: () -> Unit = {},
        resumeEmulation: () -> Unit = {},
        expectedSession: Long = romSessionGeneration,
        onUnloading: () -> Unit = {}
    ): Boolean = synchronized(globalSaveLock) {
        if (expectedSession != romSessionGeneration) {
            Log.w(TAG, "Refusing closeGame: session $expectedSession is no longer the loaded one")
            return false
        }
        if (refuse("closeGame", identity)) return false
        pauseEmulation()
        var unloaded = false
        try {
            if (!mustDiscardLiveBattery(identity)) {
                if (hasFailedAutoResumePreservationLocked(identity)) return false
                if (flushBatterySave(identity) !is SaveWriteResult.Success) return false
                if (!hasPreservedAutoResume(identity) && !saveAutoResume(identity)) return false
            }
            return coreCoordinator.executeExclusive {
                try {
                    coreCoordinator.unloadRom()
                } finally {
                    // Ask the core: a throwing unload has usually dropped the ROM already.
                    if (coreCoordinator.loadedRomSnapshotLocked().status == LoadedRomStatus.UNLOADED) {
                        unloaded = true
                        activeIdentity = null
                        romSessionGeneration++
                        onUnloading()
                    }
                }
                true
            }
        } finally {
            // Also when the core lock timed out: an unreturned pause would hold the game for good.
            if (!unloaded) resumeEmulation()
        }
    }

    // ---------------------------------------------------------
    // Slot & File Info
    // ---------------------------------------------------------

    fun getSlotInfo(
        identity: RomIdentity,
        slotIndex: Int,
        profileName: String? = null,
        profileId: String? = null
    ): SaveSlotInfo {
        if (!identity.isValid) {
            return SaveSlotInfo(slotIndex, false, 0L, "No active ROM", 0L)
        }
        val fileName = "slot_${slotIndex}.state"
        return getFileInfo(identity, fileName, slotIndex)
    }

    fun getAllSlotsInfo(
        identity: RomIdentity,
        maxSlots: Int = SaveStateFiles.SLOT_COUNT,
        profileName: String? = null,
        profileId: String? = null
    ): List<SaveSlotInfo> {
        if (!identity.isValid) {
            return (1..maxSlots).map { SaveSlotInfo(it, false, 0L, "No active ROM", 0L) }
        }
        return (1..maxSlots).map { getSlotInfo(identity, it, profileName, profileId) }
    }

    fun getBatterySaveInfo(
        identity: RomIdentity,
        profileName: String? = null,
        profileId: String? = null
    ): SaveSlotInfo {
        if (!identity.isValid) {
            return SaveSlotInfo(0, false, 0L, "No active ROM", 0L)
        }
        return getFileInfo(identity, "battery.sav", slotIndex = 0)
    }

    private fun getFileInfo(identity: RomIdentity, fileName: String, slotIndex: Int): SaveSlotInfo =
        synchronized(globalSaveLock) {
            val refusal = if (fileName == SaveStateFiles.BATTERY) {
                validateActiveSaveContainmentLocked(identity)
            } else validateSaveTargetsLocked(identity, AtomicSaveFile.siblingNames(fileName))
            if (refusal != null) {
                Log.e(TAG, "Not reading $fileName info for ${identity.storageKey}: $refusal")
                return missingFileInfo(slotIndex)
            }
            val canonicalFile = canonicalFilePath(identity, fileName)
            val validSizes = if (fileName == SaveStateFiles.BATTERY) {
                // Another ROM's save must not be judged (and replaced by its .bak) by this cartridge's sizes.
                if (isLoadedRom(identity)) batterySaveFormat()?.acceptedBytes.orEmpty() else emptySet()
            } else if (fileName.endsWith(".state")) {
                setOfNotNull(nativeGetSaveStateSize().takeIf { it > 0 })
            } else emptySet()
            if (!isStorageSchemaReadOnly()) {
                AtomicSaveFile.recoverInterrupted(canonicalFile, validSizes)
            }
            if (canonicalFile.exists() && canonicalFile.length() > 0L) {
                val ts = canonicalFile.lastModified()
                val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ts))
                SaveSlotInfo(
                    slotIndex = slotIndex,
                    exists = true,
                    timestampMs = ts,
                    formattedDate = dateStr,
                    sizeBytes = canonicalFile.length()
                )
            } else {
                missingFileInfo(slotIndex)
            }
        }

    private fun missingFileInfo(slotIndex: Int) = SaveSlotInfo(
        slotIndex = slotIndex,
        exists = false,
        timestampMs = 0L,
        formattedDate = if (slotIndex == 0) "No .sav file" else "Empty",
        sizeBytes = 0L
    )

    // ---------------------------------------------------------
    // Cartridge Battery Save (.sav) Management
    // ---------------------------------------------------------

    fun loadBatterySave(
        identity: RomIdentity,
        profileName: String? = null,
        profileId: String? = null
    ): Boolean = synchronized(globalSaveLock) {
        if (refuse("loadBatterySave", identity)) return false
        if (profileName != null) activeProfileName = profileName
        if (profileId != null) activeProfileId = profileId

        // Before anything is created, recovered, cleaned up or read: a link could lead outside the save folders.
        validateBatteryPathsLocked(identity)?.let { reason ->
            Log.e(TAG, "Refusing battery save load for ${identity.storageKey}: $reason")
            batteryRejectedForSession = true
            return false
        }

        val readOnly = isStorageSchemaReadOnly()
        val canonicalFile = if (readOnly) {
            canonicalFilePath(identity, "battery.sav")
        } else {
            getCanonicalFile(identity, "battery.sav")
        }
        if (!readOnly) {
            AtomicSaveFile.recoverInterrupted(canonicalFile, batterySaveFormat()?.acceptedBytes.orEmpty())
        }
        if (!canonicalFile.exists() || canonicalFile.length() == 0L) {
            return false
        }

        // Rejected until the core has taken it, so a failed or throwing copy counts as well.
        val rejectedEarlier = batteryRejectedForSession
        batteryRejectedForSession = true
        val stagingFile = getStagingFile(identity, "battery.sav")
        canonicalFile.copyTo(stagingFile, overwrite = true)
        if (!stagingFile.exists() || stagingFile.length() == 0L) {
            return false
        }

        val loaded = nativeLoadSaveRam(stagingFile.absolutePath)
        batteryRejectedForSession = rejectedEarlier || !loaded
        if (loaded) liveBatteryPersistenceBlocked = false
        return loaded
    }

    /**
     * Keeps a byte-identical copy of a battery save the core refused beside the original, as
     * `battery.rejected-<hash>.sav`: the next flush replaces battery.sav with this session's blank
     * SRAM. True when there was nothing to keep or the copy is in place; false when the save files
     * are not safely contained, since nothing could be saved this session. Never writes through or
     * trusts a symbolic link: the copy is a new file, moved into place once complete.
     */
    internal fun preserveRejectedBatterySave(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        val rejected = canonicalFilePath(identity, SaveStateFiles.BATTERY).toPath()
        try {
            validateActiveSaveContainmentLocked(identity)?.let { reason ->
                Log.e(TAG, "Refusing to preserve rejected battery save for ${identity.storageKey}: $reason")
                return false
            }
            if (!Files.exists(rejected, LinkOption.NOFOLLOW_LINKS)) return true
            if (Files.size(rejected) == 0L) return true
            val digest = sha256NoFollow(rejected)
            val copyName = "battery.rejected-${digest.take(16)}.sav"
            validateActiveSaveContainmentLocked(identity, listOf(copyName, "$copyName.tmp"))?.let { reason ->
                Log.e(TAG, "Refusing to preserve rejected battery save for ${identity.storageKey}: $reason")
                return false
            }
            val copy = rejected.resolveSibling(copyName)
            val independentCopyExists = Files.exists(copy, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSameFile(copy, rejected) && sha256NoFollow(copy) == digest
            if (independentCopyExists) return true

            val tmp = rejected.resolveSibling("$copyName.tmp")
            Files.deleteIfExists(tmp) // left by an interrupted attempt
            try {
                // CREATE_NEW fails on anything already there, a link included.
                FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { out ->
                    FileChannel.open(rejected, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
                        val size = input.size()
                        var copied = 0L
                        while (copied < size) {
                            val n = input.transferTo(copied, size - copied, out)
                            if (n <= 0L) break
                            copied += n
                        }
                    }
                    out.force(true)
                }
                if (sha256NoFollow(tmp) != digest) return false
                Files.move(tmp, copy, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(tmp)
            }
            sha256NoFollow(copy) == digest
        } catch (e: java.io.IOException) {
            Log.e(TAG, "Could not preserve rejected battery save: ${e.message}", e)
            false
        }
    }

    private fun sha256NoFollow(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Why the ROM's battery files may not be written, or null. [extraTargets] are file names checked like the battery's own. */
    private fun validateActiveSaveContainmentLocked(
        identity: RomIdentity,
        extraTargets: List<String> = emptyList()
    ): String? = validateSaveTargetsLocked(
        identity,
        AtomicSaveFile.siblingNames(SaveStateFiles.BATTERY) + AtomicSaveFile.siblingNames(UnifiedSaveArchive.RTC) + extraTargets
    )

    /** True, with a log entry, when the ROM's save folder or one of [targetNames] in it leads outside the saves root. */
    private fun refusesSaveFolder(op: String, identity: RomIdentity, targetNames: List<String> = emptyList()): Boolean {
        val reason = validateSaveTargetsLocked(identity, targetNames) ?: return false
        Log.e(TAG, "Refusing $op for ${identity.storageKey}: $reason")
        return true
    }

    /** Checks every path a load or write of the state [fileName] uses, its staging copy included. */
    private fun refusesStatePaths(op: String, identity: RomIdentity, fileName: String): Boolean {
        val reason = validateSaveTargetsLocked(identity, AtomicSaveFile.siblingNames(fileName))
            ?: validateStagingContainmentLocked(identity, listOf(stagingName(identity, fileName)))
            ?: return false
        Log.e(TAG, "Refusing to $op $fileName for ${identity.storageKey}: $reason")
        return true
    }

    /** False, with a log entry, when the ROM's save folder or the staging folder is a link: nothing may be resumed through it. */
    fun hasContainedSaveFolders(identity: RomIdentity): Boolean = synchronized(globalSaveLock) {
        val reason = validateSaveTargetsLocked(identity, emptyList())
            ?: validateStagingContainmentLocked(identity, emptyList())
            ?: return true
        Log.e(TAG, "Save folders of ${identity.storageKey} are not usable: $reason")
        return false
    }

    /** Why [targetNames] in the ROM's save folder may not be used, or null. Checks each folder from the saves root down. */
    private fun validateSaveTargetsLocked(identity: RomIdentity, targetNames: List<String>): String? {
        if (!SaveBackupExporter.isSafeArchiveComponent(identity.storageKey)) {
            return "Unsafe ROM storage key"
        }
        val basePath = canonicalBaseDirPath().toPath()
        if (Files.isSymbolicLink(basePath)) {
            return "Canonical saves root must not be a symbolic link"
        }
        if (Files.exists(basePath, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(basePath, LinkOption.NOFOLLOW_LINKS)) {
                return "Canonical saves root is not a directory"
            }
            val canonicalRootRealPath = basePath.toRealPath()
            val romDirPath = canonicalRomDirPath(identity).toPath()
            if (Files.isSymbolicLink(romDirPath)) {
                return "Active ROM save directory must not be a symbolic link"
            }
            if (Files.exists(romDirPath, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(romDirPath, LinkOption.NOFOLLOW_LINKS)) {
                    return "Active ROM save path is not a directory"
                }
                val romDirRealPath = romDirPath.toRealPath()
                if (!romDirRealPath.startsWith(canonicalRootRealPath) || romDirRealPath == canonicalRootRealPath) {
                    return "Active ROM save directory escapes canonical saves root"
                }
            }
            for (name in targetNames) {
                val targetPath = romDirPath.resolve(name)
                if (Files.isSymbolicLink(targetPath)) {
                    return "Save target $name must not be a symbolic link"
                }
                if (Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                    if (!Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                        return "Save target $name is not a regular file"
                    }
                    val targetRealPath = targetPath.toRealPath()
                    if (!targetRealPath.startsWith(canonicalRootRealPath)) {
                        return "Save target $name escapes canonical saves root"
                    }
                }
            }
        }
        return null
    }

    private fun validateStagingContainmentLocked(
        identity: RomIdentity,
        targetNames: List<String>
    ): String? {
        if (!SaveBackupExporter.isSafeArchiveComponent(identity.storageKey)) {
            return "Unsafe ROM storage key"
        }
        val stagingPath = stagingDirPath().toPath()
        if (Files.isSymbolicLink(stagingPath)) {
            return "Save staging root must not be a symbolic link"
        }
        if (Files.exists(stagingPath, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(stagingPath, LinkOption.NOFOLLOW_LINKS)) {
                return "Save staging root is not a directory"
            }
            val stagingRealPath = stagingPath.toRealPath()
            for (name in targetNames) {
                val targetPath = stagingPath.resolve(name)
                if (Files.isSymbolicLink(targetPath)) {
                    return "Staging target $name must not be a symbolic link"
                }
                if (Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                    if (!Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                        return "Staging target $name is not a regular file"
                    }
                    val targetRealPath = targetPath.toRealPath()
                    if (!targetRealPath.startsWith(stagingRealPath)) {
                        return "Staging target $name escapes save staging root"
                    }
                }
            }
        }
        return null
    }

    /** Checks every path a load or capture of `battery.sav` uses. */
    private fun validateBatteryPathsLocked(identity: RomIdentity): String? =
        validateActiveSaveContainmentLocked(identity)
            ?: validateStagingContainmentLocked(identity, listOf(stagingName(identity, SaveStateFiles.BATTERY)))

    /** Why the live battery save may not be captured into `battery.sav`, or null. */
    private fun validateBatteryCaptureLocked(identity: RomIdentity): String? =
        LIVE_BATTERY_BLOCKED_MESSAGE.takeIf { liveBatteryPersistenceBlocked } ?: validateBatteryPathsLocked(identity)

    private fun flushBatterySaveCanonicalOnlyLocked(identity: RomIdentity): SaveWriteResult {
        // An activity can hold an identity captured before another entry point switched ROMs;
        // flushing then would write the loaded ROM's SRAM into this ROM's save.
        if (refuse("flushBatterySave", identity)) return SaveWriteResult.Failure("Not the loaded ROM")
        if (isStorageSchemaReadOnly()) return SaveWriteResult.Failure(SCHEMA_READ_ONLY_MESSAGE)
        validateBatteryCaptureLocked(identity)?.let { reason ->
            Log.e(TAG, "Refusing battery save flush for ${identity.storageKey}: $reason")
            return SaveWriteResult.Failure(reason)
        }
        // DS homebrew and some cards have no save memory. Reporting that as a failed flush would
        // keep the player from ever leaving the game, since a switch or close aborts on failure.
        if (coreCoordinator.activeSystem == SystemId.NDS && coreCoordinator.getSaveRamSize() == 0L) {
            return SaveWriteResult.Success(canonicalWritten = false, mirrorStatus = MirrorStatus.UNAVAILABLE)
        }

        val stagingFile = getStagingFile(identity, "battery.sav")
        val flushed = nativeFlushSaveRam(stagingFile.absolutePath)
        if (!flushed || !stagingFile.exists() || stagingFile.length() == 0L) {
            Log.e(TAG, "nativeFlushSaveRam failed or produced empty file")
            return SaveWriteResult.Failure("Native SRAM flush failed")
        }

        val canonicalFile = getCanonicalFile(identity, "battery.sav")
        // Unchanged SRAM is not rewritten: a no-op flush (e.g. onDestroy after onPause) must not bump
        // battery.sav's mtime past the resume state written in between, or the next boot rejects it as stale.
        val unchanged = canonicalFile.isFile && canonicalFile.length() == stagingFile.length() &&
            canonicalFile.readBytes().contentEquals(stagingFile.readBytes())
        val committed = unchanged || copyLiveSave(
            stagingFile = stagingFile,
            targetFile = canonicalFile,
            expectedPriorSizes = rotatableBatterySizes(batterySaveFormat())
        )
        if (!committed) {
            Log.e(TAG, "Atomic commit to canonical battery.sav failed")
            return SaveWriteResult.Failure("Canonical commit failed")
        }

        return SaveWriteResult.Success(
            canonicalWritten = true,
            mirrorStatus = MirrorStatus.UNAVAILABLE
        )
    }

    internal data class ShareExportSnapshot(
        val identity: RomIdentity,
        val canonicalDir: File,
        val bytes: ByteArray,
        val sequence: Long,
        val targetBaseName: String = identity.sanitizedTitle
    )

    /**
     * Serializes background share-store exports against shared-save imports without ever acquiring
     * [globalSaveLock] from the share-export worker (strict lock order: shareExportIoLock -> globalSaveLock).
     */
    private val shareExportIoLock = Any()

    private fun nextShareExportSeqLocked(identity: RomIdentity): Long =
        shareExportSeqByRom.computeIfAbsent(identity.storageKey) { AtomicLong(0L) }.incrementAndGet()

    internal fun currentShareExportSeq(identity: RomIdentity): Long =
        shareExportSeqByRom[identity.storageKey]?.get() ?: 0L

    internal fun submitShareExport(snapshot: ShareExportSnapshot): Future<*> {
        val executor = customShareExportExecutor ?: DEFAULT_SHARE_EXPORT_EXECUTOR
        return executor.submit {
            runShareExportTask(snapshot)
        }
    }

    private fun runShareExportTask(snapshot: ShareExportSnapshot) {
        synchronized(shareExportIoLock) {
            val latestSeq = currentShareExportSeq(snapshot.identity)
            if (snapshot.sequence < latestSeq) {
                return
            }
            try {
                saveShareStore.export(
                    identity = snapshot.identity,
                    canonicalDir = snapshot.canonicalDir,
                    canonicalBytes = snapshot.bytes,
                    targetBaseName = snapshot.targetBaseName
                )
            } catch (e: Exception) {
                Log.w(TAG, "Background share export failed: ${e.message}")
            }
        }
    }

    fun flushBatterySave(
        identity: RomIdentity,
        mirrorSafAsync: Boolean = false
    ): SaveWriteResult {
        var shareSnapshot: ShareExportSnapshot? = null
        val initialStatus: MirrorStatus
        synchronized(globalSaveLock) {
            val canonicalResult = flushBatterySaveCanonicalOnlyLocked(identity)
            if (canonicalResult !is SaveWriteResult.Success || !canonicalResult.canonicalWritten) {
                return canonicalResult
            }

            val canonicalFile = getCanonicalFile(identity, "battery.sav")
            val profileIdSnapshot = activeProfileId
            if (saveShareStore.isEnabled()) {
                val shareDir = canonicalFile.parentFile
                val shareBytes = if (shareDir != null) {
                    runCatching { canonicalFile.readBytes() }.getOrNull()
                } else {
                    null
                }
                if (shareDir != null && shareBytes != null) {
                    // Freeze the ROM's shared-save filename at snapshot time so a delayed export
                    // after a ROM switch cannot write this ROM's bytes under the next ROM's name.
                    val frozenBaseName = saveShareStore.romBaseName(identity)
                    shareSnapshot = ShareExportSnapshot(
                        identity = identity,
                        canonicalDir = shareDir,
                        bytes = shareBytes,
                        sequence = nextShareExportSeqLocked(identity),
                        targetBaseName = frozenBaseName
                    )
                }
            }

            initialStatus = if (!mirrorSafAsync) {
                val status = safMirrorStore.mirrorFile(identity, "battery.sav", canonicalFile)
                recordMetadata(identity, profileIdSnapshot, explicitStatus = status)
                status
            } else {
                val pendingStatus = if (safMirrorStore.isSafConfigured()) MirrorStatus.PENDING else MirrorStatus.UNAVAILABLE
                // Record metadata with PENDING status immediately without blocking on SAF hashing
                recordMetadata(identity, profileIdSnapshot, explicitStatus = pendingStatus)

                // Asynchronous SAF mirror to avoid blocking on slow cloud/SAF document providers
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    try {
                        val finalStatus = safMirrorStore.mirrorFile(identity, "battery.sav", canonicalFile)
                        recordMetadata(identity, profileIdSnapshot, explicitStatus = finalStatus)
                    } catch (e: Exception) {
                        Log.w(TAG, "Background SAF mirror failed: ${e.message}")
                        recordMetadata(identity, profileIdSnapshot, explicitStatus = MirrorStatus.FAILED)
                    }
                }
                pendingStatus
            }
        }

        // Run slow SAF share export on the sequential share-export executor, never while holding globalSaveLock.
        shareSnapshot?.let { snapshot ->
            val future = submitShareExport(snapshot)
            if (!mirrorSafAsync && !Thread.holdsLock(globalSaveLock)) {
                runCatching { future.get() }
            }
        }

        return SaveWriteResult.Success(
            canonicalWritten = true,
            mirrorStatus = initialStatus
        )
    }

    fun importBatterySave(identity: RomIdentity, inputStream: InputStream): Boolean =
        importBatterySaveDetailed(identity, inputStream).success

    fun importBatterySaveDetailed(identity: RomIdentity, inputStream: InputStream): SaveOpOutcome =
        // Acquire shareExportIoLock BEFORE globalSaveLock (strict lock order) so any in-flight
        // share export finishes before the import commits. Queued older exports are invalidated
        // inside importBatterySaveDetailedLocked ONLY on successful commit so failed imports
        // never cancel a valid queued export.
        synchronized(shareExportIoLock) {
            importBatterySaveDetailedLocked(identity, inputStream)
        }

    private fun importBatterySaveDetailedLocked(identity: RomIdentity, inputStream: InputStream): SaveOpOutcome = synchronized(globalSaveLock) {
        if (refuse("importBatterySave", identity)) {
            return SaveOpOutcome(false, UserFacingErrorMapper.invalidBatterySave())
        }
        if (isStorageSchemaReadOnly()) {
            return SaveOpOutcome(false, SCHEMA_READ_ONLY_MESSAGE)
        }

        try {
            // 1. Determine the cartridge's save sizes FIRST (FAIL CLOSED if not determinable)
            val format = batterySaveFormat()
            if (format == null || !canImport(format)) {
                Log.e(TAG, "Import rejected: loaded core SRAM size cannot be determined ($format)")
                return SaveOpOutcome(false, UserFacingErrorMapper.invalidBatterySave())
            }
            val expectedRamSize = format.canonicalBytes.toInt()
            val maxAllowedBytes = maxImportBytes(format)

            val rawBytes = inputStream.use { stream ->
                when (val bounded = readStreamBounded(stream, maxAllowedBytes)) {
                    is BoundedReadResult.TooLarge -> {
                        Log.e(TAG, "Import rejected: candidate .sav exceeded max allowed size ($maxAllowedBytes bytes)")
                        return SaveOpOutcome(
                            false,
                            UserFacingErrorMapper.invalidBatterySave(
                                expectedBytes = expectedRamSize,
                                exceededMaxBytes = true
                            )
                        )
                    }
                    is BoundedReadResult.Success -> bounded.bytes
                }
            }
            if (rawBytes.isEmpty()) {
                Log.e(TAG, "Import rejected: input bytes are empty")
                return SaveOpOutcome(false, UserFacingErrorMapper.invalidBatterySave())
            }

            // 2. Normalize known emulator footer formats ONLY when appropriate
            // Standalone mGBA on PC adds a 16-byte RTC footer to GBA saves (expectedRamSize + 16).
            // Game Boy saves have no such footer: 16 stray bytes there mean the file is not ours.
            // activeSystem comes from the file name (a Game Boy ROM may be called .bin), so ask the core.
            val cleanBytes = if (rawBytes.size == expectedRamSize + 16 && format.rtcBytes == 0L &&
                coreCoordinator.isGbaConfirmed()
            ) {
                Log.i(TAG, "Stripping 16-byte mGBA RTC footer from import (${rawBytes.size} -> $expectedRamSize)")
                rawBytes.copyOfRange(0, expectedRamSize)
            } else {
                rawBytes
            }

            // 3. Require a size this cartridge's core loads
            if (cleanBytes.size.toLong() !in format.acceptedBytes) {
                Log.e(TAG, "Import rejected: candidate file size ${cleanBytes.size} not in ${format.acceptedBytes}")
                return SaveOpOutcome(
                    false,
                    UserFacingErrorMapper.invalidBatterySave(
                        expectedBytes = expectedRamSize,
                        actualBytes = cleanBytes.size
                    )
                )
            }

            return commitBatteryImportLocked(identity, format, cleanBytes)
        } catch (e: Exception) {
            Log.e(TAG, "Error importing battery save: ${e.message}", e)
            return SaveOpOutcome(
                false,
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorContext.BATTERY_SAVE_IMPORT)
            )
        }
    }

    /**
     * Imports a validated [archive]: SRAM and clock are checked, joined into the one `.sav` the core
     * reads and committed together by [commitBatteryImportLocked], so they never come from different saves.
     */
    fun importSaveArchive(identity: RomIdentity, archive: UnifiedSaveArchive.Contents): SaveOpOutcome =
        synchronized(shareExportIoLock) {
            synchronized(globalSaveLock) {
                if (refuse("importSaveArchive", identity)) {
                    return SaveOpOutcome(false, UserFacingErrorMapper.invalidBatterySave())
                }
                if (isStorageSchemaReadOnly()) return SaveOpOutcome(false, SCHEMA_READ_ONLY_MESSAGE)
                if (!archive.romSha256.equals(identity.sha256, ignoreCase = true)) {
                    return SaveOpOutcome(false, "This archive belongs to a different game or ROM version.")
                }
                try {
                    val format = batterySaveFormat()
                    if (format == null || !canImport(format)) {
                        Log.e(TAG, "Archive import rejected: loaded core SRAM size cannot be determined ($format)")
                        return SaveOpOutcome(false, UserFacingErrorMapper.invalidBatterySave())
                    }
                    val save = format.join(archive.batterySav, archive.rtc)
                    if (save == null) {
                        Log.e(TAG, "Archive import rejected: ${archive.batterySav.size} + ${archive.rtc?.size} bytes do not fit $format")
                        val message = if (archive.rtc != null && archive.batterySav.size.toLong() == format.sramBytes) {
                            "The archive's clock data does not fit this game. Nothing was changed."
                        } else {
                            UserFacingErrorMapper.invalidBatterySave(format.sramBytes.toInt(), archive.batterySav.size)
                        }
                        return SaveOpOutcome(false, message)
                    }
                    commitBatteryImportLocked(identity, format, save)
                } catch (e: Exception) {
                    Log.e(TAG, "Error importing save archive: ${e.message}", e)
                    SaveOpOutcome(
                        false,
                        UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.IMPORT_BATTERY_SAVE)
                    )
                }
            }
        }

    /**
     * Replaces both the live and the stored battery save with [saveBytes], or leaves both as they
     * were. Every path is checked before anything is changed, and the reset, the published copies and
     * the resume state only follow a complete commit. Needs [shareExportIoLock] and [globalSaveLock].
     */
    private fun commitBatteryImportLocked(
        identity: RomIdentity,
        format: BatterySaveFormat,
        saveBytes: ByteArray
    ): SaveOpOutcome {
        val token = UUID.randomUUID()
        val rollback = File(stagingDirPath(), stagingName(identity, "import_rollback_$token.sav"))
        val candidate = File(stagingDirPath(), stagingName(identity, "import_candidate_$token.tmp"))
        val refusal = validateActiveSaveContainmentLocked(identity, listOf(SaveStateFiles.RESUME_BARRIER))
            // Older releases used fixed names. Refuse links left there even though new transactions
            // use unique paths so a later import cannot overwrite a refused rollback.
            ?: validateStagingContainmentLocked(
                identity, listOf(
                    rollback.name, candidate.name,
                    stagingName(identity, "import_rollback.sav"), stagingName(identity, "import_candidate.tmp")
                )
            )
        if (refusal != null) {
            Log.e(TAG, "Import refused for ${identity.storageKey}: $refusal")
            return SaveOpOutcome(false, UserFacingErrorMapper.invalidBatterySave())
        }
        stagingDirPath().mkdirs()
        val canonicalDir = getCanonicalRomDir(identity)
        val canonicalFile = File(canonicalDir, SaveStateFiles.BATTERY)
        var preImportBackupCreated = false
        var rollbackRefused = false

        val committed = try {
            coreCoordinator.executeExclusive {
                val storedBefore = if (canonicalFile.isFile) canonicalFile.readBytes() else null
                val storedMtime = canonicalFile.lastModified()
                if (!nativeFlushSaveRam(rollback.absolutePath) || rollback.length() != format.canonicalBytes) {
                    Log.e(TAG, "Import aborted: failed to capture reliable rollback backup of live SRAM")
                    return@executeExclusive false
                }
                val barrier = File(canonicalDir, SaveStateFiles.RESUME_BARRIER)
                val newBarrier = Files.notExists(barrier.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    Files.notExists(File(canonicalDir, BatteryReplaceJournal.FILE_NAME).toPath(), LinkOption.NOFOLLOW_LINKS)
                // A state carries its own SRAM. Do not even load the candidate until the rename is durable.
                if (!publishResumeBarrier(identity)) {
                    Log.e(TAG, "Import aborted: resume barrier could not be durably published")
                    return@executeExclusive false
                }
                val replaced = try {
                    Files.newOutputStream(
                        candidate.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE
                    ).use { it.write(saveBytes) }
                    if (!nativeLoadSaveRam(candidate.absolutePath)) {
                        Log.e(TAG, "Import rejected: core failed to load candidate SRAM payload")
                        false
                    } else if (storedBefore != null && storedBefore.isNotEmpty() &&
                        createPreImportBatteryBackupLocked(canonicalDir, canonicalFile) == null
                    ) {
                        Log.e(TAG, "Import aborted: failed to write pre-import battery backup")
                        false
                    } else {
                        preImportBackupCreated = storedBefore != null && storedBefore.isNotEmpty()
                        AtomicSaveFile.writeBytes(
                            targetFile = canonicalFile,
                            bytes = saveBytes,
                            expectedPriorSizes = rotatableBatterySizes(format)
                        )
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Import failed: ${e.message}", e)
                    false
                }
                if (!replaced) {
                    rollbackRefused = !runCatching { nativeLoadSaveRam(rollback.absolutePath) }.getOrDefault(false)
                    if (rollbackRefused) {
                        liveBatteryPersistenceBlocked = true
                        Log.e(TAG, "Import rollback: core refused its own previous battery save, kept as ${rollback.name}")
                    }
                    val restored = restoreStoredBatterySave(canonicalFile, storedBefore, storedMtime)
                    // The states still belong to the restored battery. A refused live rollback
                    // blocks all further persistence independently of boot resume eligibility.
                    if (restored && newBarrier) barrier.delete()
                    return@executeExclusive false
                }
                deleteAutoResumeLocked(identity)
                if (preImportBackupCreated) prunePreImportBatteryBackups(canonicalDir, MAX_PRE_IMPORT_BACKUPS)
                liveBatteryPersistenceBlocked = false
                nativeResetCore()
                true
            }
        } finally {
            // A refused rollback is the only copy of what the game held before the import.
            for (file in listOfNotNull(candidate, rollback.takeUnless { rollbackRefused })) {
                runCatching {
                    if (!AtomicSaveFile.isReachedThroughLink(file) && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        Files.deleteIfExists(file.toPath())
                    }
                }
            }
        }
        if (rollbackRefused) return SaveOpOutcome(false, LIVE_BATTERY_BLOCKED_MESSAGE)
        if (!committed) return SaveOpOutcome(false, UserFacingErrorMapper.invalidBatterySave())

        // Supersede any pending earlier share-export snapshot for this ROM so an older SRAM
        // flush can never overwrite a newly imported battery save.
        nextShareExportSeqLocked(identity)
        // The save is in place: a failing mirror must not report the import itself as failed.
        runCatching { safMirrorStore.mirrorFile(identity, SaveStateFiles.BATTERY, canonicalFile) }
            .onFailure { Log.w(TAG, "Mirroring imported battery save failed: ${it.message}") }
        recordMetadata(identity, activeProfileId)

        Log.i(TAG, "Import battery save succeeded for ${identity.storageKey} (${saveBytes.size} bytes)")
        return SaveOpOutcome(
            success = true,
            userMessage = if (preImportBackupCreated) "Imported battery save (previous save backed up)!" else null
        )
    }

    /** Puts back what [canonicalFile] held before a failed import; does nothing when it still holds it. */
    private fun restoreStoredBatterySave(canonicalFile: File, previous: ByteArray?, previousMtime: Long): Boolean {
        return try {
            if (previous == null) {
                if (!Files.deleteIfExists(canonicalFile.toPath())) return true
            } else {
                if (canonicalFile.isFile && canonicalFile.readBytes().contentEquals(previous)) return true
                // An empty set of sizes keeps the failed import out of the `.bak`.
                if (!AtomicSaveFile.writeBytes(canonicalFile, previous, expectedPriorSizes = emptySet())) {
                    Log.e(TAG, "Import rollback: could not restore ${canonicalFile.name}; its backup is kept beside it")
                    return false
                }
                if (!canonicalFile.setLastModified(previousMtime)) return false
            }
            AtomicSaveFile.syncDirectory(checkNotNull(canonicalFile.parentFile))
            true
        } catch (e: IOException) {
            Log.e(TAG, "Import rollback: could not restore ${canonicalFile.name}: ${e.message}", e)
            false
        }
    }

    fun exportBatterySave(identity: RomIdentity, outputStream: OutputStream): Boolean = synchronized(globalSaveLock) {
        if (refuse("exportBatterySave", identity)) return false

        try {
            validateBatteryCaptureLocked(identity)?.let { reason ->
                Log.e(TAG, "Export aborted for ${identity.storageKey}: $reason")
                return false
            }

            if (isStorageSchemaReadOnly()) {
                // Non-mutating live SRAM capture for the active ROM: never silently fall back to
                // stale canonical bytes on disk if live SRAM capture fails.
                val tempLiveSram = Files.createTempFile(stagingDir.toPath(), "ro_sram_export_", ".sav.tmp").toFile()
                return try {
                    val flushed = nativeFlushSaveRam(tempLiveSram.absolutePath)
                    if (!flushed || !tempLiveSram.exists() || tempLiveSram.length() == 0L) {
                        Log.e(TAG, "Non-mutating export aborted: live SRAM capture failed for ${identity.storageKey}")
                        false
                    } else {
                        outputStream.use { out ->
                            tempLiveSram.inputStream().use { input ->
                                input.copyTo(out)
                            }
                        }
                        Log.i(TAG, "Non-mutating export battery save succeeded for ${identity.storageKey}")
                        true
                    }
                } finally {
                    runCatching { Files.deleteIfExists(tempLiveSram.toPath()) }
                }
            }

            // 1. Capture current SRAM into staging
            val stagingFile = getStagingFile(identity, "battery.sav")
            val flushed = nativeFlushSaveRam(stagingFile.absolutePath)
            if (!flushed || !stagingFile.exists() || stagingFile.length() == 0L) {
                Log.e(TAG, "Export aborted: failed to capture current SRAM from emulator")
                return false
            }

            // 2. Commit newly captured SRAM to canonical internal store
            val canonicalFile = getCanonicalFile(identity, "battery.sav")
            val committed = copyLiveSave(
                stagingFile = stagingFile,
                targetFile = canonicalFile,
                expectedPriorSizes = rotatableBatterySizes(batterySaveFormat())
            )
            if (!committed || !canonicalFile.exists() || canonicalFile.length() == 0L) {
                Log.e(TAG, "Export aborted: failed to commit fresh SRAM to canonical store")
                return false
            }

            // 3. Export newly committed data
            outputStream.use { out ->
                canonicalFile.inputStream().use { input ->
                    input.copyTo(out)
                }
            }
            Log.i(TAG, "Export battery save succeeded for ${identity.storageKey}")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Error exporting battery save: ${e.message}", e)
            return false
        }
    }

    /**
     * Exports the current battery save and clock as a [UnifiedSaveArchive]. [openOutput] is only
     * called once the archive is complete, so a failed capture leaves the destination alone.
     */
    fun exportSaveArchive(identity: RomIdentity, openOutput: () -> OutputStream?): SaveOpOutcome {
        val failed = SaveOpOutcome(false, UserFacingErrorMapper.batterySaveExportFailed())
        return try {
            val archive = ByteArrayOutputStream()
            synchronized(globalSaveLock) {
                val save = ByteArrayOutputStream()
                if (!exportBatterySave(identity, save)) return failed
                val (sram, rtc) = batterySaveFormat()?.split(save.toByteArray()) ?: return failed
                UnifiedSaveArchive.write(
                    archive, UnifiedSaveArchive.Contents(identity.sha256, System.currentTimeMillis(), sram, rtc)
                )
            }
            val output = openOutput() ?: return failed
            output.use { it.write(archive.toByteArray()) }
            SaveOpOutcome(true)
        } catch (e: Exception) {
            Log.e(TAG, "Error exporting save archive: ${e.message}", e)
            SaveOpOutcome(
                false,
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.EXPORT_BATTERY_SAVE)
            )
        }
    }

    /**
     * "LOAD SAVE" from the shared folder (#153): backs the current save up as
     * `<rom>.backup-<yyyyMMdd-HHmmss>.<ext>` beside it (aborting if that fails), then imports the
     * shared file through [importBatterySave] (size-validated, rollback-safe, clears auto-resume).
     */
    fun loadSharedSave(identity: RomIdentity): Boolean = synchronized(shareExportIoLock) {
        // Serialize against any already-in-flight share export under shareExportIoLock BEFORE
        // reading/importing/marking in sync so an older in-flight export can never overwrite
        // the imported save or hash. Queued older exports are invalidated only on successful
        // commit inside importBatterySaveDetailedLocked so a failed readShared never cancels
        // a valid queued export.
        synchronized(globalSaveLock) {
            if (refuse("loadSharedSave", identity) || isStorageSchemaReadOnly()) return false
            val format = batterySaveFormat()
            if (format == null || !canImport(format)) return false
            val (name, bytes) = saveShareStore.readShared(identity, maxImportBytes(format)) ?: return false
            if (validateBatteryCaptureLocked(identity) != null) return false
            // Back up live SRAM from staging, without committing a flush before the import barrier
            // or holding the core lock while the external document provider writes the backup.
            val live = getStagingFile(identity, SaveStateFiles.BATTERY)
            if (!nativeFlushSaveRam(live.absolutePath) || live.length() != format.canonicalBytes) return false
            if (!saveShareStore.writeBackup(identity, live, name.substringAfterLast('.', "sav"))) return false
            if (!importBatterySaveDetailedLocked(identity, bytes.inputStream()).success) return false
            saveShareStore.markInSync(getCanonicalRomDir(identity), bytes)
            true
        }
    }

    fun importBatterySave(identity: RomIdentity, uri: Uri): Boolean =
        importBatterySaveDetailed(identity, uri).success

    fun importBatterySaveDetailed(identity: RomIdentity, uri: Uri): SaveOpOutcome {
        if (isStorageSchemaReadOnly()) {
            return SaveOpOutcome(false, SCHEMA_READ_ONLY_MESSAGE)
        }
        return try {
            val stream = context?.contentResolver?.openInputStream(uri)
                ?: return SaveOpOutcome(
                    false,
                    UserFacingErrorMapper.nullSourceStream(UserFacingErrorMapper.ErrorOperation.IMPORT_BATTERY_SAVE)
                )
            stream.use { importBatterySaveDetailed(identity, it) }
        } catch (e: Exception) {
            Log.e(TAG, "Error opening import URI: ${e.message}", e)
            SaveOpOutcome(
                false,
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.IMPORT_BATTERY_SAVE)
            )
        }
    }

    fun exportBatterySave(identity: RomIdentity, uri: Uri): Boolean =
        exportBatterySaveDetailed(identity, uri).success

    fun exportBatterySaveDetailed(identity: RomIdentity, uri: Uri): SaveOpOutcome {
        return try {
            val stream = context?.contentResolver?.openOutputStream(uri)
                ?: return SaveOpOutcome(false, UserFacingErrorMapper.batterySaveExportFailed())
            val ok = stream.use { exportBatterySave(identity, it) }
            if (ok) SaveOpOutcome(true) else SaveOpOutcome(false, UserFacingErrorMapper.batterySaveExportFailed())
        } catch (e: Exception) {
            Log.e(TAG, "Error opening export URI: ${e.message}", e)
            SaveOpOutcome(
                false,
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.EXPORT_BATTERY_SAVE)
            )
        }
    }

    internal interface SafBackupTargetGateway {
        /**
         * Returns the confirmed existing byte size of the SAF target before writing (`0L` for a
         * genuinely empty freshly-created document, `> 0L` for a pre-existing non-empty document),
         * or `null` when the provider does not report a known size.
         */
        fun queryDocumentSizeBytes(uri: Uri): Long?
        fun openOutputStream(uri: Uri): OutputStream?
        fun deleteDocument(uri: Uri): Boolean
    }

    private fun androidSafBackupTargetGateway(ctx: Context): SafBackupTargetGateway = object : SafBackupTargetGateway {
        override fun queryDocumentSizeBytes(uri: Uri): Long? {
            val queriedSize = runCatching {
                ctx.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val openableIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val docIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val colIdx = when {
                        openableIdx >= 0 && !cursor.isNull(openableIdx) -> openableIdx
                        docIdx >= 0 && !cursor.isNull(docIdx) -> docIdx
                        else -> -1
                    }
                    if (colIdx >= 0) cursor.getLong(colIdx).takeIf { it >= 0L } else null
                }
            }.getOrNull()
            if (queriedSize != null) return queriedSize
            return runCatching {
                ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length.takeIf { it >= 0L }
                }
            }.getOrNull()
        }

        override fun openOutputStream(uri: Uri): OutputStream? =
            ctx.contentResolver.openOutputStream(uri)

        override fun deleteDocument(uri: Uri): Boolean {
            return try {
                val deleted = runCatching {
                    DocumentsContract.deleteDocument(ctx.contentResolver, uri)
                }.getOrDefault(false)
                if (deleted) {
                    true
                } else {
                    DocumentFile.fromSingleUri(ctx, uri)?.delete() == true
                }
            } catch (e: Exception) {
                Log.w(TAG, "Best-effort cleanup of failed SAF backup document failed: ${e.message}")
                false
            }
        }
    }

    fun stageBackupForExport(): SaveBackupExporter.StagedBackup = synchronized(globalSaveLock) {
        try {
            val baseDir = canonicalBaseDirPath()
            val basePath = baseDir.toPath()
            if (Files.isSymbolicLink(basePath) ||
                !Files.exists(basePath, LinkOption.NOFOLLOW_LINKS) ||
                !Files.isDirectory(basePath, LinkOption.NOFOLLOW_LINKS) ||
                !Files.isReadable(basePath)
            ) {
                Log.w(TAG, "Aborting full save backup: canonical saves root is missing or unreadable")
                return SaveBackupExporter.StagedBackup.Failed(
                    SaveBackupExporter.ExportResult.Failure(
                        UserFacingErrorMapper.missingSavesRoot()
                    )
                )
            }
            val active = activeIdentity?.takeIf { it.isValid }
            if (active != null && isLoadedRom(active) && !isStorageSchemaReadOnly()) {
                validateActiveSaveContainmentLocked(active)?.let { containmentReason ->
                    Log.e(TAG, "Aborting full save backup: active save containment failed for ${active.storageKey}: $containmentReason")
                    return SaveBackupExporter.StagedBackup.Failed(
                        SaveBackupExporter.ExportResult.Failure(
                            UserFacingErrorMapper.backupStagingFailed()
                        )
                    )
                }
                val flushResult = flushBatterySaveCanonicalOnlyLocked(active)
                if (flushResult !is SaveWriteResult.Success) {
                    val detail = (flushResult as? SaveWriteResult.Failure)?.reason ?: "Unknown SRAM flush error"
                    Log.e(TAG, "Aborting full save backup: failed to flush live SRAM for ${active.storageKey}: $detail")
                    return SaveBackupExporter.StagedBackup.Failed(
                        SaveBackupExporter.ExportResult.Failure(
                            UserFacingErrorMapper.batterySaveFlushFailed()
                        )
                    )
                }
            }
            val schemaVersion = settingsManager?.storageSchemaVersion ?: StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION
            SaveBackupExporter.stageBackupArchive(
                canonicalBaseDir = baseDir,
                stagingDir = stagingDir,
                storageSchemaVersion = schemaVersion
            )
        } catch (e: Exception) {
            Log.e(TAG, "Full save backup staging failed: ${e.message}", e)
            SaveBackupExporter.StagedBackup.Failed(
                SaveBackupExporter.ExportResult.Failure(
                    UserFacingErrorMapper.fromThrowable(
                        e,
                        UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT,
                        isLocalCachePath = true
                    ),
                    e
                )
            )
        }
    }

    fun discardStagedBackup(staged: SaveBackupExporter.StagedBackup.Ready?) {
        if (staged != null) {
            runCatching { Files.deleteIfExists(staged.tempFile.toPath()) }
        }
    }

    /**
     * Exports all canonical battery saves (`.sav`) and save states across every ROM into a
     * deterministic ZIP archive with `manifest.json`.
     */
    fun exportAllSavesBackup(outputStream: OutputStream): SaveBackupExporter.ExportResult {
        val staged = when (val stageResult = stageBackupForExport()) {
            is SaveBackupExporter.StagedBackup.Ready -> stageResult
            is SaveBackupExporter.StagedBackup.Failed -> return stageResult.failure
        }
        // globalSaveLock is released BEFORE streaming so slow SAF/cloud I/O never blocks onPause().
        return try {
            FileInputStream(staged.tempFile).use { input ->
                val buffer = ByteArray(BACKUP_STREAM_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        outputStream.write(buffer, 0, read)
                    }
                }
            }
            outputStream.flush()
            staged.result
        } catch (e: Exception) {
            Log.e(TAG, "Error streaming all saves backup: ${e.message}", e)
            SaveBackupExporter.ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                e
            )
        } finally {
            discardStagedBackup(staged)
        }
    }

    fun exportStagedBackup(staged: SaveBackupExporter.StagedBackup.Ready, uri: Uri): SaveBackupExporter.ExportResult {
        val ctx = context
        if (ctx == null) {
            discardStagedBackup(staged)
            return SaveBackupExporter.ExportResult.Failure(
                UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.BACKUP_DOCUMENT)
            )
        }
        return exportStagedBackupWithGateway(staged, uri, androidSafBackupTargetGateway(ctx))
    }

    internal fun exportStagedBackupWithGateway(
        staged: SaveBackupExporter.StagedBackup.Ready,
        uri: Uri,
        gateway: SafBackupTargetGateway
    ): SaveBackupExporter.ExportResult {
        var confirmedFreshEmpty = false
        return try {
            // Check initial document size BEFORE opening output stream so we refuse pre-existing
            // or unknown-size destinations without opening or deleting them, and only clean up
            // genuinely empty freshly-created documents on write failure.
            val initialSize = try {
                gateway.queryDocumentSizeBytes(uri)
            } catch (e: Exception) {
                Log.w(TAG, "Failed querying SAF backup destination size: ${e.message}")
                null
            }
            if (initialSize == null || initialSize != 0L) {
                Log.w(TAG, "Refusing SAF backup export to non-empty or unknown-size destination (initialSize=$initialSize)")
                return SaveBackupExporter.ExportResult.Failure(
                    "Selected destination already contains data or could not be verified as a new empty file. Choose a new file name to protect existing backups."
                )
            }
            confirmedFreshEmpty = true

            val stream = gateway.openOutputStream(uri)
            if (stream == null) {
                Log.e(TAG, "SAF openOutputStream returned null for backup URI")
                runCatching { gateway.deleteDocument(uri) }
                return SaveBackupExporter.ExportResult.Failure(
                    UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.BACKUP_DOCUMENT)
                )
            }
            stream.use { out ->
                FileInputStream(staged.tempFile).use { input ->
                    val buffer = ByteArray(BACKUP_STREAM_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            out.write(buffer, 0, read)
                        }
                    }
                }
                out.flush()
            }
            staged.result
        } catch (e: Exception) {
            Log.e(TAG, "Error exporting all saves backup to SAF: ${e.message}", e)
            if (confirmedFreshEmpty) {
                runCatching { gateway.deleteDocument(uri) }
            }
            SaveBackupExporter.ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                e
            )
        } finally {
            discardStagedBackup(staged)
        }
    }

    fun exportAllSavesBackup(uri: Uri): SaveBackupExporter.ExportResult {
        val ctx = context ?: return SaveBackupExporter.ExportResult.Failure(
            UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.BACKUP_DOCUMENT)
        )
        return exportAllSavesBackup(uri, androidSafBackupTargetGateway(ctx))
    }

    internal fun exportAllSavesBackup(uri: Uri, gateway: SafBackupTargetGateway): SaveBackupExporter.ExportResult {
        // Stage BEFORE touching or ever deleting the destination URI.
        val staged = when (val stageResult = stageBackupForExport()) {
            is SaveBackupExporter.StagedBackup.Ready -> stageResult
            is SaveBackupExporter.StagedBackup.Failed -> return stageResult.failure
        }
        return exportStagedBackupWithGateway(staged, uri, gateway)
    }

    fun publishBackupStatus(result: SaveBackupExporter.ExportResult) {
        _backupStatus.value = when (result) {
            is SaveBackupExporter.ExportResult.Success -> {
                val msg = if (result.fileCount == 0) {
                    "Backup archive created (no saved games on disk yet)."
                } else {
                    "Backed up ${result.fileCount} save file(s) across ${result.romCount} game(s)."
                }
                BackupStatus(isSuccess = true, message = msg)
            }
            is SaveBackupExporter.ExportResult.Failure -> {
                BackupStatus(
                    isSuccess = false,
                    message = UserFacingErrorMapper.sanitizeUserMessage(
                        result.reason,
                        UserFacingErrorMapper.backupExportFailed()
                    )
                )
            }
        }
    }

    // ---------------------------------------------------------
    // SAF Mirror Sync
    // ---------------------------------------------------------

    fun syncCanonicalToSafDetailed(identity: RomIdentity): SafMirrorStore.MirrorSyncResult = synchronized(globalSaveLock) {
        if (!identity.isValid) return SafMirrorStore.MirrorSyncResult(SafMirrorStore.MirrorSyncState.NO_SAVES_TO_SYNC)
        val canonicalDir = canonicalRomDirPath(identity)
        return safMirrorStore.syncCanonicalToSafDetailed(identity, canonicalDir)
    }

    fun syncCanonicalToSafOutcome(identity: RomIdentity): SaveOpOutcome {
        val result = syncCanonicalToSafDetailed(identity)
        return when (result.state) {
            SafMirrorStore.MirrorSyncState.SYNCED ->
                SaveOpOutcome(true, "Synced ${result.syncedCount} save file(s) to mirror folder.")
            SafMirrorStore.MirrorSyncState.NO_SAVES_TO_SYNC ->
                SaveOpOutcome(true, "Mirror folder up to date (no save files on disk yet).")
            SafMirrorStore.MirrorSyncState.NOT_CONFIGURED ->
                SaveOpOutcome(false, "No mirror folder configured. Choose a folder first to enable sync.")
            SafMirrorStore.MirrorSyncState.PERMISSION_REVOKED ->
                SaveOpOutcome(false, UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.SAVES_FOLDER))
            SafMirrorStore.MirrorSyncState.FAILED ->
                SaveOpOutcome(false, UserFacingErrorMapper.mirrorSyncFailed(result.syncedCount, result.failedCount))
        }
    }

    fun syncCanonicalToSaf(identity: RomIdentity): Int = synchronized(globalSaveLock) {
        if (!identity.isValid) return 0
        val canonicalDir = canonicalRomDirPath(identity)
        return safMirrorStore.syncCanonicalToSaf(identity, canonicalDir)
    }

    // ---------------------------------------------------------
    // Legacy Save Management
    // ---------------------------------------------------------

    fun discoverLegacyCandidates(): List<LegacyCandidate> {
        return legacyCatalog.discoverCandidates()
    }

    fun assignLegacyCandidate(candidate: LegacyCandidate, targetIdentity: RomIdentity): MigrationResult = synchronized(globalSaveLock) {
        if (isStorageSchemaReadOnly() || refusesSaveFolder("assignLegacyCandidate", targetIdentity)) {
            return MigrationResult.FAILURE
        }
        val battery = candidate.targetFileName == SaveStateFiles.BATTERY
        if (battery && !publishResumeBarrier(targetIdentity)) return MigrationResult.FAILURE
        val result = legacyCatalog.assignCandidateToRom(candidate, targetIdentity, getCanonicalRomDir(targetIdentity))
        if (battery && result.isSuccess) deleteAutoResumeLocked(targetIdentity)
        return result
    }

    fun checkAndMigrateLegacySavesOnFirstOpen(): LegacyMigrationResult = synchronized(globalSaveLock) {
        val candidates = legacyCatalog.discoverCandidates()
        if (candidates.isEmpty()) {
            return LegacyMigrationResult(0, emptyList(), "No unmigrated legacy saves found")
        }

        val titles = candidates.map { it.suggestedTitle }.distinct()
        return LegacyMigrationResult(
            filesFound = candidates.size,
            gameTitles = titles,
            message = "Cataloged ${candidates.size} legacy files across ${titles.size} games"
        )
    }

    // ---------------------------------------------------------
    // Backward Compatibility Overloads (gameKey: String)
    // ---------------------------------------------------------

    private fun identityFromKey(gameKey: String): RomIdentity {
        return RomIdentity.create("", gameKey)
    }

    fun getSaveFilePath(gameKey: String, slotIndex: Int): File {
        val identity = identityFromKey(gameKey)
        return getStagingFile(identity, "slot_${slotIndex}.state")
    }

    fun getQuickSaveFilePath(gameKey: String): File {
        val identity = identityFromKey(gameKey)
        return getStagingFile(identity, "quicksave.state")
    }

    fun getBatterySaveFilePath(gameKey: String): File {
        val identity = identityFromKey(gameKey)
        return getStagingFile(identity, "battery.sav")
    }

    fun saveSlot(gameKey: String, slotIndex: Int): Boolean =
        saveSlot(identityFromKey(gameKey), slotIndex)

    fun loadSlot(gameKey: String, slotIndex: Int): Boolean =
        loadSlot(identityFromKey(gameKey), slotIndex)

    fun quickSave(gameKey: String): Boolean =
        quickSave(identityFromKey(gameKey))

    fun quickLoad(gameKey: String): Boolean =
        quickLoad(identityFromKey(gameKey))

    fun getSlotInfo(gameKey: String, slotIndex: Int): SaveSlotInfo =
        getSlotInfo(identityFromKey(gameKey), slotIndex)

    fun getAllSlotsInfo(gameKey: String, maxSlots: Int = SaveStateFiles.SLOT_COUNT): List<SaveSlotInfo> =
        getAllSlotsInfo(identityFromKey(gameKey), maxSlots)

    fun loadBatterySave(gameKey: String): Boolean =
        loadBatterySave(identityFromKey(gameKey))

    fun flushBatterySave(gameKey: String): Boolean =
        flushBatterySave(identityFromKey(gameKey)) is SaveWriteResult.Success

    fun getBatterySaveInfo(gameKey: String): SaveSlotInfo =
        getBatterySaveInfo(identityFromKey(gameKey))

    fun importBatterySave(gameKey: String, inputStream: InputStream): Boolean =
        importBatterySave(identityFromKey(gameKey), inputStream)

    fun exportBatterySave(gameKey: String, outputStream: OutputStream): Boolean =
        exportBatterySave(identityFromKey(gameKey), outputStream)

    fun importBatterySave(gameKey: String, uri: Uri): Boolean =
        importBatterySave(identityFromKey(gameKey), uri)

    fun exportBatterySave(gameKey: String, uri: Uri): Boolean =
        exportBatterySave(identityFromKey(gameKey), uri)

    internal sealed class BoundedReadResult {
        data class Success(val bytes: ByteArray) : BoundedReadResult()
        data object TooLarge : BoundedReadResult()
    }

    companion object {
        private const val TAG = "SaveStateManager"
        private const val METADATA = "metadata.json"
        private const val MAX_SUPPORTED_SRAM_BYTES = 512 * 1024L
        internal const val MAX_SUPPORTED_RTC_FOOTER_BYTES = BatterySaveFormat.MGBA_RTC_FOOTER_BYTES
        private const val BACKUP_STREAM_BUFFER_SIZE = 16 * 1024

        /** Import read limit: the largest valid save, with room to recognize a foreign footer. */
        private fun maxImportBytes(format: BatterySaveFormat): Int =
            (format.sramBytes + maxOf(format.rtcBytes, MAX_SUPPORTED_RTC_FOOTER_BYTES)).toInt()

        internal const val MAX_PRE_IMPORT_BACKUPS = 3
        private val PRE_IMPORT_BACKUP_REGEX = Regex("""^battery\.pre-import-(\d{8}-\d{6})(?:-(\d+))?\.sav$""")
        internal const val LIVE_BATTERY_BLOCKED_MESSAGE =
            "The import failed and the game's previous save could not be put back. " +
                "Saving is off until you close and reopen the game."
        internal const val SCHEMA_READ_ONLY_MESSAGE =
            "Saves were written by a newer version of DualDex; save modifications are disabled to protect your data."
        val globalSaveLock = Any()

        internal fun isPreImportBatteryBackupName(fileName: String): Boolean =
            PRE_IMPORT_BACKUP_REGEX.matches(fileName)

        /** Copies [canonicalFile] next to itself under a new pre-import name. Null when that failed. */
        internal fun createPreImportBatteryBackupLocked(
            canonicalDir: File,
            canonicalFile: File,
            nowMs: Long = System.currentTimeMillis()
        ): File? {
            if (!canonicalFile.isFile || canonicalFile.length() == 0L) return null
            val existingBytes = runCatching { canonicalFile.readBytes() }.getOrNull()
            if (existingBytes == null || existingBytes.isEmpty()) return null
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMs))
            val highestSuffixForStamp = canonicalDir.listFiles { file ->
                file.isFile && isPreImportBatteryBackupName(file.name)
            }.orEmpty().mapNotNull { file ->
                val match = PRE_IMPORT_BACKUP_REGEX.matchEntire(file.name) ?: return@mapNotNull null
                if (match.groupValues[1] != stamp) return@mapNotNull null
                match.groupValues[2].toIntOrNull() ?: 1
            }.maxOrNull() ?: 0

            val nextSuffix = highestSuffixForStamp + 1
            val targetName = if (nextSuffix <= 1) {
                "battery.pre-import-$stamp.sav"
            } else {
                "battery.pre-import-$stamp-${nextSuffix.toString().padStart(2, '0')}.sav"
            }
            val target = File(canonicalDir, targetName)
            if (target.exists()) return null
            val written = AtomicSaveFile.writeBytes(targetFile = target, bytes = existingBytes)
            return target.takeIf { written && it.isFile && it.length() == existingBytes.size.toLong() }
        }

        internal fun prunePreImportBatteryBackups(
            canonicalDir: File,
            maxToKeep: Int = MAX_PRE_IMPORT_BACKUPS
        ): Int {
            val backups = canonicalDir.listFiles { file ->
                file.isFile && isPreImportBatteryBackupName(file.name)
            }.orEmpty()
            if (backups.size <= maxToKeep.coerceAtLeast(0)) return 0
            val sortedNewestFirst = backups.sortedWith(
                compareByDescending<File> { it.lastModified() }
                    .thenByDescending { file ->
                        val match = PRE_IMPORT_BACKUP_REGEX.matchEntire(file.name)
                        match?.groupValues?.get(1).orEmpty()
                    }
                    .thenByDescending { file ->
                        val match = PRE_IMPORT_BACKUP_REGEX.matchEntire(file.name)
                        match?.groupValues?.get(2)?.toIntOrNull() ?: 1
                    }
                    .thenByDescending { it.name }
            )
            var deleted = 0
            for (stale in sortedNewestFirst.drop(maxToKeep.coerceAtLeast(0))) {
                if (stale.delete()) deleted++
            }
            return deleted
        }
        private val DEFAULT_SHARE_EXPORT_EXECUTOR: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "dualdex-share-export").apply {
                isDaemon = true
            }
        }

        internal fun readStreamBounded(inputStream: InputStream, maxBytes: Int): BoundedReadResult {
            val out = ByteArrayOutputStream(minOf(maxBytes.coerceAtLeast(0), 65536))
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val remainingWithProbe = (maxBytes + 1) - total
                if (remainingWithProbe <= 0) {
                    return BoundedReadResult.TooLarge
                }
                val toRead = minOf(buffer.size, remainingWithProbe)
                val read = inputStream.read(buffer, 0, toRead)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    return BoundedReadResult.TooLarge
                }
                out.write(buffer, 0, read)
            }
            return BoundedReadResult.Success(out.toByteArray())
        }

        @Volatile
        private var instance: SaveStateManager? = null

        fun getInstance(context: Context): SaveStateManager {
            return instance ?: synchronized(globalSaveLock) {
                instance ?: SaveStateManager(context.applicationContext).also { instance = it }
            }
        }
    }
}
