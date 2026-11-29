package com.dualdex.emulator.storage

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.dualdex.emulator.RomIdentity
import com.dualdex.settings.SettingsManager
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

open class SafMirrorStore(private val context: Context? = null) {

    private val settingsManager by lazy { context?.let { SettingsManager(it) } }

    open fun getSafFolder(): DocumentFile? {
        val uriStr = settingsManager?.savesFolderUri ?: return null
        val ctx = context ?: return null
        return try {
            val treeUri = Uri.parse(uriStr)
            val root = DocumentFile.fromTreeUri(ctx, treeUri)
            if (root != null && root.canWrite()) root else null
        } catch (e: SecurityException) {
            Log.w(TAG, "SAF permission revoked: ${e.message}")
            null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to access SAF saves folder: ${e.message}")
            null
        }
    }

    open fun isSafConfigured(): Boolean {
        return settingsManager?.savesFolderUri != null
    }

    private fun getOrCreateSafRomDir(safRoot: DocumentFile, storageKey: String): DocumentFile? {
        return try {
            val rootName = safRoot.name ?: ""
            val savesRoot = when {
                rootName.equals("Saves", ignoreCase = true) -> safRoot
                rootName.equals("DualDex", ignoreCase = true) -> {
                    safRoot.findFile("Saves") ?: safRoot.createDirectory("Saves") ?: safRoot
                }
                else -> {
                    val dualDexDir = safRoot.findFile("DualDex") ?: safRoot.createDirectory("DualDex") ?: safRoot
                    dualDexDir.findFile("Saves") ?: dualDexDir.createDirectory("Saves") ?: dualDexDir
                }
            }
            savesRoot.findFile(storageKey) ?: savesRoot.createDirectory(storageKey)
        } catch (e: Exception) {
            Log.e(TAG, "Error creating SAF directory for $storageKey: ${e.message}", e)
            null
        }
    }

    internal open fun openMirrorOutputStream(doc: DocumentFile): OutputStream? =
        context?.contentResolver?.openOutputStream(doc.uri)

    /**
     * Mirror a single canonical file to SAF storage.
     */
    open fun mirrorFile(identity: RomIdentity, fileName: String, canonicalFile: File): MirrorStatus {
        if (!isSafConfigured()) return MirrorStatus.UNAVAILABLE

        val safRoot = try {
            getSafFolder()
        } catch (e: SecurityException) {
            return MirrorStatus.PERMISSION_REVOKED
        }

        if (safRoot == null) {
            return if (isSafConfigured()) MirrorStatus.PERMISSION_REVOKED else MirrorStatus.UNAVAILABLE
        }

        if (!canonicalFile.exists() || canonicalFile.length() == 0L) {
            return MirrorStatus.OUT_OF_SYNC
        }

        return try {
            val romDir = getOrCreateSafRomDir(safRoot, identity.storageKey)
                ?: return MirrorStatus.FAILED

            val doc = romDir.findFile(fileName)
                ?: romDir.createFile("application/octet-stream", fileName)
                ?: return MirrorStatus.FAILED

            val output = openMirrorOutputStream(doc)
                ?: run {
                    Log.w(TAG, "SAF mirror openOutputStream returned null for $fileName")
                    return MirrorStatus.FAILED
                }
            output.use { stream ->
                FileInputStream(canonicalFile).use { input ->
                    input.copyTo(stream)
                }
                stream.flush()
            }

            if (doc.length() == canonicalFile.length()) {
                MirrorStatus.IN_SYNC
            } else {
                Log.w(TAG, "SAF mirror size mismatch for $fileName: doc=${doc.length()}, canonical=${canonicalFile.length()}")
                MirrorStatus.FAILED
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "SAF permission error mirroring $fileName: ${e.message}")
            MirrorStatus.PERMISSION_REVOKED
        } catch (e: Exception) {
            Log.e(TAG, "Failed to mirror $fileName to SAF: ${e.message}", e)
            MirrorStatus.FAILED
        }
    }

    open fun calculateStreamSha256(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        var read: Int
        while (inputStream.read(buffer).also { read = it } != -1) {
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Check current sync status between canonical and SAF mirror.
     * Compares both file length and SHA-256 content digest so equal-sized different saves are OUT_OF_SYNC.
     */
    open fun checkMirrorStatus(identity: RomIdentity, fileName: String, canonicalFile: File): MirrorStatus {
        if (!isSafConfigured()) return MirrorStatus.UNAVAILABLE

        val safRoot = getSafFolder() ?: return MirrorStatus.UNAVAILABLE
        if (!canonicalFile.exists()) {
            return try {
                val romDir = getOrCreateSafRomDir(safRoot, identity.storageKey)
                val doc = romDir?.findFile(fileName)
                if (doc != null && doc.exists()) {
                    MirrorStatus.OUT_OF_SYNC
                } else {
                    MirrorStatus.IN_SYNC
                }
            } catch (e: Exception) {
                MirrorStatus.IN_SYNC
            }
        }

        return try {
            val romDir = getOrCreateSafRomDir(safRoot, identity.storageKey)
                ?: return MirrorStatus.OUT_OF_SYNC
            val doc = romDir.findFile(fileName) ?: return MirrorStatus.OUT_OF_SYNC

            if (doc.exists() && doc.length() == canonicalFile.length()) {
                if (canonicalFile.length() == 0L) return MirrorStatus.IN_SYNC
                val canonicalHash = canonicalFile.inputStream().use { calculateStreamSha256(it) }
                val docStream = context?.contentResolver?.openInputStream(doc.uri) ?: return MirrorStatus.OUT_OF_SYNC
                val docHash = docStream.use { calculateStreamSha256(it) }
                if (canonicalHash.equals(docHash, ignoreCase = true)) {
                    MirrorStatus.IN_SYNC
                } else {
                    MirrorStatus.OUT_OF_SYNC
                }
            } else {
                MirrorStatus.OUT_OF_SYNC
            }
        } catch (e: Exception) {
            MirrorStatus.OUT_OF_SYNC
        }
    }

    enum class MirrorSyncState {
        NOT_CONFIGURED,
        PERMISSION_REVOKED,
        NO_SAVES_TO_SYNC,
        SYNCED,
        FAILED
    }

    data class MirrorSyncResult(
        val state: MirrorSyncState,
        val syncedCount: Int = 0,
        val failedCount: Int = 0
    )

    /**
     * Push all canonical files in canonicalDir to SAF mirror with explicit sync outcome.
     */
    open fun syncCanonicalToSafDetailed(identity: RomIdentity, canonicalDir: File): MirrorSyncResult {
        if (!isSafConfigured()) {
            return MirrorSyncResult(MirrorSyncState.NOT_CONFIGURED)
        }
        val safRoot = try {
            getSafFolder()
        } catch (e: SecurityException) {
            Log.w(TAG, "SAF permission revoked during mirror sync: ${e.message}", e)
            return MirrorSyncResult(MirrorSyncState.PERMISSION_REVOKED)
        }
        if (safRoot == null) {
            return MirrorSyncResult(MirrorSyncState.PERMISSION_REVOKED)
        }
        if (!canonicalDir.exists() || !canonicalDir.isDirectory) {
            return MirrorSyncResult(MirrorSyncState.NO_SAVES_TO_SYNC)
        }

        val romDir = getOrCreateSafRomDir(safRoot, identity.storageKey)
            ?: return MirrorSyncResult(MirrorSyncState.FAILED, failedCount = 1)

        val files = canonicalDir.listFiles { f ->
            f.isFile && !AtomicSaveFile.isInternalSidecarName(f.name)
        } ?: return MirrorSyncResult(MirrorSyncState.FAILED, failedCount = 1)

        if (files.isEmpty()) {
            return MirrorSyncResult(MirrorSyncState.NO_SAVES_TO_SYNC)
        }

        var syncedCount = 0
        var failedCount = 0
        var permissionRevoked = false

        for (file in files) {
            try {
                val doc = romDir.findFile(file.name)
                    ?: romDir.createFile("application/octet-stream", file.name)

                if (doc == null) {
                    failedCount++
                    continue
                }
                val resolver = context?.contentResolver
                if (resolver == null) {
                    failedCount++
                    continue
                }
                val stream = resolver.openOutputStream(doc.uri)
                if (stream == null) {
                    failedCount++
                    continue
                }
                stream.use { out ->
                    FileInputStream(file).use { inp ->
                        inp.copyTo(out)
                    }
                    out.flush()
                }
                if (doc.length() == file.length()) {
                    syncedCount++
                } else {
                    failedCount++
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "SAF permission revoked syncing ${file.name}: ${e.message}", e)
                permissionRevoked = true
                failedCount++
            } catch (e: Exception) {
                Log.w(TAG, "Failed to sync ${file.name} to SAF: ${e.message}", e)
                failedCount++
            }
        }

        return when {
            permissionRevoked -> MirrorSyncResult(MirrorSyncState.PERMISSION_REVOKED, syncedCount, failedCount)
            failedCount > 0 -> MirrorSyncResult(MirrorSyncState.FAILED, syncedCount, failedCount)
            syncedCount == 0 -> MirrorSyncResult(MirrorSyncState.NO_SAVES_TO_SYNC)
            else -> MirrorSyncResult(MirrorSyncState.SYNCED, syncedCount, 0)
        }
    }

    /**
     * Push all canonical files in canonicalDir to SAF mirror.
     */
    open fun syncCanonicalToSaf(identity: RomIdentity, canonicalDir: File): Int =
        syncCanonicalToSafDetailed(identity, canonicalDir).syncedCount

    companion object {
        private const val TAG = "SafMirrorStore"
    }
}
