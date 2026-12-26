package com.dualdex.backup

import com.dualdex.emulator.SaveStateManager
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption

/**
 * Everything [DualDexBackupAgent] decides, without Android types, so host tests can drive it.
 * The agent may run without the app's `Application`, so this uses only direct file access.
 */
internal class DualDexBackupPolicy(
    private val filesDir: File,
    private val sharedPrefsDir: File,
    private val status: CloudBackupStatus = CloudBackupStatus(filesDir)
) {
    private val stager = CloudBackupRestoreStager(filesDir)
    private val snapshot = File(filesDir, QuotaBackupSelection.CLOUD_SNAPSHOT_PATH)

    /** Whether a cloud snapshot arrived in this restore, and whether it was staged completely. */
    private var snapshotDelivered = false
    private var snapshotReceived = false
    private var filesRestored = 0L
    private var filesKeptLocal = 0L
    private var filesNotKept = 0L
    private val liveUnits = hashMapOf<String, Boolean>()

    /**
     * [streamDeviceTransfer] must emit the full XML allowlist; [streamSnapshot] must emit exactly
     * the file it is given. A cloud refusal throws a fixed message, because the platform logs it.
     */
    @Throws(IOException::class)
    fun fullBackup(
        clientSideEncryption: Boolean,
        deviceToDeviceTransfer: Boolean,
        quotaBytes: Long,
        streamDeviceTransfer: () -> Unit,
        streamSnapshot: (File) -> Unit
    ) {
        when (QuotaBackupSelection.dispatch(clientSideEncryption, deviceToDeviceTransfer)) {
            // Same result as the XML rules this agent replaced: unencrypted transports get nothing.
            QuotaBackupSelection.BackupRoute.REFUSAL ->
                status.record(CloudBackupStatus.Event.CLOUD_REFUSED_UNENCRYPTED)
            QuotaBackupSelection.BackupRoute.DEVICE_TRANSFER -> {
                try {
                    streamDeviceTransfer()
                } catch (e: Exception) {
                    status.record(CloudBackupStatus.Event.DEVICE_TRANSFER_FAILED)
                    throw e
                }
                status.record(CloudBackupStatus.Event.DEVICE_TRANSFER_PREPARED)
            }
            QuotaBackupSelection.BackupRoute.CLOUD_SNAPSHOT -> cloudBackup(quotaBytes, streamSnapshot)
        }
    }

    private fun cloudBackup(quotaBytes: Long, streamSnapshot: (File) -> Unit) {
        var event = CloudBackupStatus.Event.CLOUD_FAILED
        var counts = emptyArray<Pair<CloudBackupStatus.Count, Long>>()
        try {
            clearSnapshotDir()
            // Saves are copied under the lock; the slow transport stream runs after it is released.
            synchronized(SaveStateManager.globalSaveLock) {
                val inventory = CloudBackupInventory(filesDir, sharedPrefsDir).scan(stager.carryForwardSources())
                val selection = QuotaBackupSelection.select(
                    inventory.candidates, inventoryComplete = true, QuotaBackupSelection.budgetFor(quotaBytes),
                    CloudBackupSnapshotCodec.ENTRY_OVERHEAD_BYTES
                )
                val leftOut = selection.excluded.size.toLong() + inventory.unassignableSaves
                counts = arrayOf(
                    CloudBackupStatus.Count.FILES to selection.selected.size.toLong(),
                    CloudBackupStatus.Count.ROMS to selection.coveredRomIdentities.size.toLong(),
                    CloudBackupStatus.Count.BYTES to selection.selectedBytes,
                    CloudBackupStatus.Count.LEFT_OUT to leftOut + inventory.heldBackStates,
                    CloudBackupStatus.Count.UNPROTECTED_ROMS to
                        selection.unprotectedRomIdentities.size.toLong() + inventory.unassignableSaves
                )
                event = when {
                    selection.entryLimitExceeded -> CloudBackupStatus.Event.CLOUD_REFUSED_TOO_MANY_FILES
                    selection.verdict == QuotaBackupSelection.Verdict.REFUSAL ->
                        CloudBackupStatus.Event.CLOUD_REFUSED_OVER_BUDGET
                    selection.selected.isEmpty() && leftOut == 0L -> CloudBackupStatus.Event.CLOUD_NOTHING_TO_BACK_UP
                    selection.selected.isEmpty() -> CloudBackupStatus.Event.CLOUD_FAILED
                    else -> {
                        CloudBackupSnapshotCodec.build(
                            selection.selected.map { inventory.sources.getValue(it.relativePath) },
                            snapshot, QuotaBackupSelection.archiveLimitFor(quotaBytes)
                        )
                        if (leftOut + inventory.heldBackStates == 0L) CloudBackupStatus.Event.CLOUD_PREPARED
                        else CloudBackupStatus.Event.CLOUD_PREPARED_PARTIAL
                    }
                }
            }
            when (event) {
                CloudBackupStatus.Event.CLOUD_NOTHING_TO_BACK_UP -> Unit
                CloudBackupStatus.Event.CLOUD_PREPARED, CloudBackupStatus.Event.CLOUD_PREPARED_PARTIAL ->
                    streamSnapshot(snapshot)
                else -> throw IOException()
            }
        } catch (_: Exception) {
            if (event != CloudBackupStatus.Event.CLOUD_REFUSED_OVER_BUDGET &&
                event != CloudBackupStatus.Event.CLOUD_REFUSED_TOO_MANY_FILES
            ) event = CloudBackupStatus.Event.CLOUD_FAILED
            // No cause: exporter and filesystem messages can contain paths and ROM hashes.
            throw IOException("Cloud snapshot was not backed up")
        } finally {
            runCatching { clearSnapshotDir() }
            status.record(event, *counts)
        }
    }

    fun quotaExceeded(backupDataBytes: Long, quotaBytes: Long) = status.record(
        CloudBackupStatus.Event.CLOUD_QUOTA_EXCEEDED,
        CloudBackupStatus.Count.BYTES to backupDataBytes,
        CloudBackupStatus.Count.QUOTA_BYTES to quotaBytes
    )

    /**
     * Snapshots go to quarantine. Ordinary allowlisted files use [restoreInPlace], the platform
     * default, unless that ROM or file already has live data: Android does not clear app data
     * before restoring an app that has its own agent, so those are quarantined too.
     *
     * Staging problems are recorded, not thrown: a failed restore can make Android clear app data.
     */
    fun restoreFile(
        input: InputStream,
        size: Long,
        destination: File,
        isDirectory: Boolean,
        modifiedAtMillis: Long = 0,
        restoreInPlace: () -> Unit
    ) {
        val path = relativePath(destination)
        val route = path?.let(QuotaBackupSelection::routeRestore) ?: QuotaBackupSelection.RestoreRoute.REJECT
        when {
            path == null || route == QuotaBackupSelection.RestoreRoute.REJECT -> discard(input, size)
            route == QuotaBackupSelection.RestoreRoute.STAGE_CLOUD_SNAPSHOT -> {
                snapshotDelivered = true
                snapshotReceived = if (isDirectory) false.also { discard(input, size) } else stager.receiveSnapshot(input, size)
            }
            isDirectory -> restoreInPlace()
            hasLiveCounterpart(path) ->
                if (stager.quarantineDeviceFile(path, input, size, modifiedAtMillis)) filesKeptLocal++ else filesNotKept++
            else -> {
                filesRestored++
                restoreInPlace()
            }
        }
    }

    /** Ends the session. Android may reuse this instance, so nothing carries over to the next one. */
    fun restoreFinished() = try {
        recordRestoreOutcome()
    } finally {
        snapshotDelivered = false
        snapshotReceived = false
        filesRestored = 0
        filesKeptLocal = 0
        filesNotKept = 0
        liveUnits.clear()
    }

    private fun recordRestoreOutcome() {
        if (snapshotReceived) {
            val plan = runCatching { stager.finishRestore() }
                .getOrDefault(CloudRestorePlan(null, emptyList(), "staging failed"))
            if (plan.rejection != null) {
                status.record(CloudBackupStatus.Event.RESTORE_REJECTED)
            } else {
                status.record(
                    CloudBackupStatus.Event.RESTORE_PENDING_IMPORT,
                    CloudBackupStatus.Count.ROMS to plan.items.distinctBy { it.romSha256 }.size.toLong()
                )
            }
        } else if (snapshotDelivered) {
            // Truncated, oversized or unwritable. An earlier pending snapshot, if any, is untouched.
            status.record(CloudBackupStatus.Event.RESTORE_REJECTED)
        } else if (filesNotKept > 0) {
            status.record(
                CloudBackupStatus.Event.RESTORE_FILES_INCOMPLETE,
                CloudBackupStatus.Count.FILES to filesRestored,
                CloudBackupStatus.Count.KEPT_LOCAL to filesKeptLocal,
                CloudBackupStatus.Count.NOT_KEPT to filesNotKept
            )
        } else if (filesRestored + filesKeptLocal > 0) {
            status.record(
                CloudBackupStatus.Event.RESTORE_FILES_WRITTEN,
                CloudBackupStatus.Count.FILES to filesRestored,
                CloudBackupStatus.Count.KEPT_LOCAL to filesKeptLocal
            )
        }
    }

    /**
     * Judged once per ROM directory, before its first restored file, so a restored state is never
     * mixed into a ROM that already has local saves.
     */
    private fun hasLiveCounterpart(path: String): Boolean {
        val parts = path.split('/')
        val unit = if (parts[0] == "saves_v2" && parts.size > 2) "saves_v2/${parts[1]}" else path
        return liveUnits.getOrPut(unit) {
            if (unit != path) CloudBackupRestoreStager.hasLiveFiles(File(filesDir, unit))
            else Files.exists(resolve(path).toPath(), LinkOption.NOFOLLOW_LINKS)
        }
    }

    private fun resolve(path: String): File =
        if (path == QuotaBackupSelection.LEGACY_CATALOG_PATH) File(sharedPrefsDir, QuotaBackupSelection.LEGACY_CATALOG_FILE)
        else File(filesDir, path)

    /**
     * Null when outside the known roots or behind a symlink. Android passes canonicalized roots, so
     * links above a root are resolved, but a root that is itself a link is never accepted.
     */
    private fun relativePath(destination: File): String? {
        for ((root, prefix) in listOf(filesDir to "", sharedPrefsDir to "sharedpref/")) {
            val direct = root.absoluteFile
            val canonical = direct.parentFile?.let { File(it.canonicalFile, direct.name) } ?: direct
            for (base in listOf(direct, canonical)) {
                if (!destination.toPath().toAbsolutePath().startsWith(base.toPath())) continue
                return runCatching {
                    CloudBackupSnapshotCodec.requireNoSymlinks(base, destination)
                    prefix + destination.toPath().toAbsolutePath().let(base.toPath()::relativize)
                }.getOrNull()
            }
        }
        return null
    }

    private fun discard(input: InputStream, size: Long) {
        CloudBackupRestoreStager.drain(input, size, output = null)
    }

    /** The directory belongs to this class alone and is not in the device-transfer allowlist. */
    private fun clearSnapshotDir() {
        val directory = snapshot.parentFile!!
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, snapshot)
        directory.listFiles()?.forEach { Files.delete(it.toPath()) }
        Files.deleteIfExists(directory.toPath())
    }
}
