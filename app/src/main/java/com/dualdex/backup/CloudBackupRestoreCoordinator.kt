package com.dualdex.backup

import android.content.Context
import com.dualdex.backup.CloudBackupRestoreStager.ApplyResult
import com.dualdex.backup.CloudBackupRestoreStager.DiscardResult
import com.dualdex.backup.CloudRestorePlan.Classification
import com.dualdex.emulator.SaveStateManager
import com.dualdex.settings.SettingsManager
import java.io.File

/**
 * The app's only way into restored data: startup import, and the choices offered in Settings.
 *
 * Every call does file I/O, so call it off the main thread. Each one runs entirely under
 * [SaveStateManager.globalSaveLock], which a ROM switch also holds, so [activeRomSha256] cannot
 * change halfway through. Nothing here throws; the recorded outcome holds only names and counts.
 */
class CloudBackupRestoreCoordinator(
    filesDir: File,
    private val isReadOnly: () -> Boolean = { false },
    private val activeRomSha256: () -> String? = { null }
) {
    /** Counts of units (one ROM's saves, or one Nuzlocke run). */
    data class Outcome(
        val imported: Int = 0,
        /** Not applied because that ROM is loaded. */
        val deferred: Int = 0,
        val failed: Int = 0,
        /** Still staged afterwards. */
        val pendingNew: Int = 0,
        val conflicts: Int = 0,
        /** Still staged, but only as states whose slots are in use here; see [Classification.BLOCKED_SLOTS_IN_USE]. */
        val blocked: Int = 0,
        /** Damaged; never applied. */
        val rejected: Int = 0,
        /** The confirmed replacement no longer matched, so nothing was replaced. */
        val staleReview: Boolean = false
    )

    private val stager = CloudBackupRestoreStager(filesDir)
    private val status = CloudBackupStatus(filesDir)

    /**
     * Imports verified snapshot saves for ROMs with no local save. Does nothing while a ROM is
     * loaded. Safe to repeat: finished units leave staging, and conflicts stay there untouched.
     */
    fun importNonConflictingOnStartup(): Outcome = synchronized(SaveStateManager.globalSaveLock) {
        if (activeRomSha256() != null) Outcome() else applyAndRecord { stager.applyNonConflicting(null, snapshotOnly = true) }
    }

    /** The user asked: also imports device-transfer files, and skips only the loaded ROM. */
    fun importNew(): Outcome = applyAndRecord { stager.applyNonConflicting(activeRomSha256()) }

    /**
     * Replaces local data for exactly the staged and local copies the user was shown
     * ([CloudRestoreUiModel.conflicts]). Local copies stay in `.bak`. If any of them changed since,
     * nothing is replaced and [Outcome.staleReview] is set.
     */
    fun replaceConflicts(reviewed: Set<CloudRestorePlan.ReviewedUnit>): Outcome =
        applyAndRecord { stager.replaceConflicts(reviewed, activeRomSha256()) }

    /**
     * Deletes all staged data if it is still what [CloudRestoreUiModel.discardToken] described.
     * Local saves are not touched.
     */
    fun discard(reviewedToken: String?): DiscardResult = synchronized(SaveStateManager.globalSaveLock) {
        if (isReadOnly()) return DiscardResult.FAILED
        stager.discard(reviewedToken).also {
            if (it == DiscardResult.DISCARDED) status.record(CloudBackupStatus.Event.RESTORE_DISCARDED)
        }
    }

    fun uiModel(): CloudRestoreUiModel = synchronized(SaveStateManager.globalSaveLock) {
        // Before anything is shown: settling later would make what the user reviewed stale.
        if (!isReadOnly()) stager.settleInterruptedReplacements()
        CloudRestoreUiModel.build(stager.plan(), status.last(restore = false), status.last(restore = true), isReadOnly())
    }

    private fun applyAndRecord(step: () -> Map<CloudRestorePlan.Item, ApplyResult>): Outcome =
        synchronized(SaveStateManager.globalSaveLock) {
            if (isReadOnly()) return Outcome()
            var stale = false
            val byItem = try {
                step()
            } catch (_: CloudBackupRestoreStager.StaleReviewException) {
                stale = true
                emptyMap()
            } catch (_: Exception) {
                return Outcome(failed = 1)
            }
            val results = byItem.values
            val left = stager.plan(forReview = false)
            fun count(classification: Classification) = left.items.count { it.classification == classification }
            Outcome(
                imported = results.count { it == ApplyResult.APPLIED },
                deferred = results.count { it == ApplyResult.DEFERRED_ROM_ACTIVE },
                failed = results.count { it == ApplyResult.FAILED },
                pendingNew = count(Classification.SAFE_TO_IMPORT_NEW),
                conflicts = count(Classification.CONFLICT_LOCAL_EXISTS),
                blocked = count(Classification.BLOCKED_SLOTS_IN_USE),
                rejected = byItem.keys.count { it.classification == Classification.REJECTED_INVALID } +
                    if (left.rejection != null) 1 else 0,
                staleReview = stale
            ).also(::record)
        }

    private fun record(outcome: Outcome) {
        val event = when {
            outcome.pendingNew + outcome.conflicts + outcome.blocked > 0 -> CloudBackupStatus.Event.RESTORE_PENDING_IMPORT
            outcome.imported > 0 -> CloudBackupStatus.Event.RESTORE_IMPORTED
            outcome.rejected > 0 -> CloudBackupStatus.Event.RESTORE_REJECTED
            else -> return
        }
        // A later start that finds the same thing keeps the earlier, more informative record.
        if (outcome.imported == 0 && status.last(restore = true)?.event == event) return
        status.record(
            event,
            CloudBackupStatus.Count.IMPORTED to outcome.imported.toLong(),
            CloudBackupStatus.Count.PENDING to outcome.pendingNew.toLong(),
            CloudBackupStatus.Count.CONFLICTS to (outcome.conflicts + outcome.blocked).toLong(),
            CloudBackupStatus.Count.REJECTED to outcome.rejected.toLong()
        )
    }

    companion object {
        /** Holds only the application context. */
        fun create(context: Context): CloudBackupRestoreCoordinator {
            val app = context.applicationContext
            return CloudBackupRestoreCoordinator(
                filesDir = app.filesDir,
                isReadOnly = { SettingsManager(app).isSchemaReadOnly },
                activeRomSha256 = { SaveStateManager.getInstance(app).activeIdentity?.takeIf { it.isValid }?.sha256 }
            )
        }
    }
}
