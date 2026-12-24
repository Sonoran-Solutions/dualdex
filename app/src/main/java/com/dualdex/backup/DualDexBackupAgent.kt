package com.dualdex.backup

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileInputStream

/**
 * Android Auto Backup entry point (`fullBackupOnly`). Device transfer keeps the platform's own
 * XML-driven file walk; cloud backup sends one compact snapshot. See [DualDexBackupPolicy] and
 * docs/ANDROID_CLOUD_BACKUP_DESIGN.md.
 */
class DualDexBackupAgent : BackupAgent() {
    private val policy by lazy { DualDexBackupPolicy(filesDir, File(dataDir, "shared_prefs")) }

    /** Key/value backup is unused. */
    override fun onBackup(oldState: ParcelFileDescriptor?, data: BackupDataOutput?, newState: ParcelFileDescriptor?) = Unit

    override fun onRestore(data: BackupDataInput?, appVersionCode: Int, newState: ParcelFileDescriptor?) = Unit

    override fun onFullBackup(data: FullBackupDataOutput) {
        val flags = data.transportFlags
        policy.fullBackup(
            clientSideEncryption = flags and FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED != 0,
            deviceToDeviceTransfer = flags and FLAG_DEVICE_TO_DEVICE_TRANSFER != 0,
            quotaBytes = data.quota,
            streamDeviceTransfer = { super.onFullBackup(data) },
            streamSnapshot = { fullBackupFile(it, data) }
        )
    }

    override fun onQuotaExceeded(backupDataBytes: Long, quotaBytes: Long) =
        policy.quotaExceeded(backupDataBytes, quotaBytes)

    override fun onRestoreFile(
        data: ParcelFileDescriptor,
        size: Long,
        destination: File,
        type: Int,
        mode: Long,
        mtime: Long
    ) = policy.restoreFile(
        input = FileInputStream(data.fileDescriptor), // Not closed: the platform owns the descriptor.
        size = size,
        destination = destination,
        isDirectory = type == TYPE_DIRECTORY,
        modifiedAtMillis = mtime,
        restoreInPlace = { super.onRestoreFile(data, size, destination, type, mode, mtime) }
    )

    override fun onRestoreFinished() = policy.restoreFinished()
}
