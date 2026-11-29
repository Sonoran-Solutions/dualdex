package com.dualdex.emulator.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.dualdex.emulator.RomIdentity
import com.dualdex.settings.SettingsManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Opt-in save sharing with other emulators (#153): a plain `<rom>.sav` (or an existing `<rom>.srm`)
 * in a user-chosen folder. The SHA-256 canonical store stays the source of truth; this is a copy.
 *
 * Never-clobber rule: DualDex only overwrites the shared file when it is missing, already equal,
 * or still exactly what DualDex last wrote. If another emulator changed it, the export is skipped
 * ([ExportAction.CONFLICT]) until the user picks LOAD SAVE (import it) in the Saves tab.
 */
open class SaveShareStore(private val context: Context? = null) {

    enum class ExportAction { WRITE, IN_SYNC, CONFLICT }

    enum class Status { OFF, IN_SYNC, WRITTEN, CONFLICT, NO_SHARED_FILE, FAILED }

    private val settings by lazy { context?.let { SettingsManager(it) } }
    private val shareIoLock = Any()

    open fun isEnabled(): Boolean = !settings?.shareSavesFolderUri.isNullOrBlank()

    private fun folder(): DocumentFile? {
        val ctx = context ?: return null
        val uri = settings?.shareSavesFolderUri ?: return null
        return try {
            DocumentFile.fromTreeUri(ctx, Uri.parse(uri))?.takeIf { it.canWrite() }
        } catch (e: Exception) {
            Log.w(TAG, "Share folder unavailable: ${e.message}")
            null
        }
    }

    protected open fun shareFolder(): DocumentFile? = folder()

    protected open fun findExistingSharedFile(dir: DocumentFile, base: String): DocumentFile? =
        sharedFile(dir, base)

    protected open fun openSharedFileInputStream(doc: DocumentFile): InputStream? =
        context?.contentResolver?.openInputStream(doc.uri)

    protected open fun openSharedFileOutputStream(doc: DocumentFile): OutputStream? =
        context?.contentResolver?.openOutputStream(doc.uri, "wt")

    protected open fun createSharedFile(dir: DocumentFile, fileName: String): DocumentFile? =
        dir.createFile("application/octet-stream", fileName)

    /** Stem other emulators use: the ROM's own file name (from the last-played URI) minus extension. */
    open fun romBaseName(identity: RomIdentity): String {
        val name = try {
            settings?.lastPlayedRomUri?.let { DocumentFile.fromSingleUri(context!!, Uri.parse(it))?.name }
        } catch (e: Exception) {
            null
        }
        return SaveStateFiles.shareBaseName(name, identity.sanitizedTitle)
    }

    private fun sharedFile(dir: DocumentFile, base: String): DocumentFile? =
        dir.findFile("$base.sav") ?: dir.findFile("$base.srm")

    private fun lastExportFile(canonicalDir: File) = File(canonicalDir, LAST_EXPORT)

    private sealed class SharedHashLookup {
        data object Absent : SharedHashLookup()
        data class Present(val sha256: String) : SharedHashLookup()
        data object TooLarge : SharedHashLookup()
        data object Unreadable : SharedHashLookup()
    }

    private fun inspectExistingSharedHash(dir: DocumentFile, base: String): Pair<DocumentFile?, SharedHashLookup> {
        val existing = findExistingSharedFile(dir, base) ?: return null to SharedHashLookup.Absent
        val stream = try {
            openSharedFileInputStream(existing)
        } catch (e: Exception) {
            Log.w(TAG, "Failed opening existing shared save ${existing.name}: ${e.message}")
            return existing to SharedHashLookup.Unreadable
        }
        if (stream == null) {
            Log.w(TAG, "Existing shared save ${existing.name} returned null input stream; refusing overwrite")
            return existing to SharedHashLookup.Unreadable
        }
        val hash = try {
            stream.use { sha256StreamBounded(it, DEFAULT_MAX_SHARED_SAVE_BYTES) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading existing shared save ${existing.name}: ${e.message}")
            return existing to SharedHashLookup.Unreadable
        }
        return if (hash == null) {
            Log.w(
                TAG,
                "Existing shared save ${existing.name} exceeded $DEFAULT_MAX_SHARED_SAVE_BYTES bytes; refusing overwrite"
            )
            existing to SharedHashLookup.TooLarge
        } else {
            existing to SharedHashLookup.Present(hash)
        }
    }

    /** Copies the canonical battery save out, unless that would clobber another emulator's newer save. */
    open fun export(identity: RomIdentity, canonicalSave: File): Status {
        if (!isEnabled()) return Status.OFF
        val canonicalDir = canonicalSave.parentFile ?: return Status.FAILED
        val bytes = try {
            canonicalSave.readBytes()
        } catch (e: Exception) {
            Log.e(TAG, "Share export failed reading canonical save: ${e.message}")
            return Status.FAILED
        }
        return export(identity, canonicalDir, bytes)
    }

    /**
     * Snapshot-based share export safe to invoke outside [SaveStateManager.globalSaveLock].
     * Never overwrites an existing shared file whose stream cannot be opened/hashed or exceeds
     * [DEFAULT_MAX_SHARED_SAVE_BYTES].
     */
    open fun export(identity: RomIdentity, canonicalDir: File, canonicalBytes: ByteArray): Status =
        export(identity, canonicalDir, canonicalBytes, targetBaseName = null)

    /**
     * Snapshot-based share export with an optional pre-captured [targetBaseName] so a delayed
     * export after a ROM switch still targets the original ROM's shared save file.
     */
    open fun export(
        identity: RomIdentity,
        canonicalDir: File,
        canonicalBytes: ByteArray,
        targetBaseName: String?
    ): Status = synchronized(shareIoLock) {
        if (!isEnabled()) return Status.OFF
        val dir = shareFolder() ?: return Status.FAILED
        return try {
            val base = targetBaseName?.takeIf { it.isNotBlank() } ?: romBaseName(identity)
            val canonicalHash = sha256(canonicalBytes)
            val (existing, lookup) = inspectExistingSharedHash(dir, base)
            val sharedHash = when (lookup) {
                SharedHashLookup.Absent -> null
                is SharedHashLookup.Present -> lookup.sha256
                SharedHashLookup.TooLarge -> return Status.CONFLICT
                SharedHashLookup.Unreadable -> return Status.FAILED
            }
            val lastFile = lastExportFile(canonicalDir)
            val last = lastFile.takeIf { it.exists() }?.readText()?.trim()
            when (exportAction(sharedHash, last, canonicalHash)) {
                ExportAction.IN_SYNC -> {
                    lastFile.writeText(canonicalHash)
                    Status.IN_SYNC
                }
                ExportAction.CONFLICT -> {
                    Log.w(TAG, "Shared save ${existing?.name} was changed elsewhere; not overwriting")
                    Status.CONFLICT
                }
                ExportAction.WRITE -> {
                    val target = existing ?: createSharedFile(dir, "$base.sav") ?: return Status.FAILED
                    // "wt" truncates; a plain "w" can leave stale tail bytes on some providers.
                    openSharedFileOutputStream(target)?.use { it.write(canonicalBytes) } ?: return Status.FAILED
                    lastFile.writeText(canonicalHash)
                    Status.WRITTEN
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Share export failed: ${e.message}")
            Status.FAILED
        }
    }

    internal open fun openSharedInputStream(identity: RomIdentity): Pair<String, InputStream>? {
        val dir = shareFolder() ?: return null
        val f = findExistingSharedFile(dir, romBaseName(identity)) ?: return null
        val stream = openSharedFileInputStream(f) ?: return null
        return (f.name ?: "") to stream
    }

    /**
     * Reads the shared save up to [maxAllowedBytes], or null if sharing is off, there is no
     * shared file for this ROM, or the provider stream exceeds [maxAllowedBytes].
     */
    open fun readShared(
        identity: RomIdentity,
        maxAllowedBytes: Int = DEFAULT_MAX_SHARED_SAVE_BYTES
    ): Pair<String, ByteArray>? {
        val (name, stream) = openSharedInputStream(identity) ?: return null
        val bytes = stream.use { readStreamBounded(it, maxAllowedBytes) } ?: run {
            Log.w(TAG, "Rejected oversized shared save stream for ${identity.storageKey} (> $maxAllowedBytes bytes)")
            return null
        }
        return name to bytes
    }

    /** Writes [canonicalSave] to `<rom>.backup-<yyyyMMdd-HHmmss>.<ext>` next to the shared save. */
    open fun writeBackup(identity: RomIdentity, canonicalSave: File, ext: String): Boolean {
        val dir = folder() ?: return false
        if (!canonicalSave.isFile || canonicalSave.length() == 0L) return true // nothing to protect
        return try {
            val name = SaveStateFiles.backupName(romBaseName(identity), ext, System.currentTimeMillis())
            val doc = dir.createFile("application/octet-stream", name) ?: return false
            val bytes = canonicalSave.readBytes()
            context!!.contentResolver.openOutputStream(doc.uri, "wt")?.use { it.write(bytes) } ?: return false
            doc.length() == bytes.size.toLong()
        } catch (e: Exception) {
            Log.e(TAG, "Backup before LOAD SAVE failed: ${e.message}")
            false
        }
    }

    open fun markInSync(canonicalDir: File, bytes: ByteArray) {
        lastExportFile(canonicalDir).writeText(sha256(bytes))
    }

    companion object {
        private const val TAG = "SaveShareStore"
        const val LAST_EXPORT = "shared_export.sha256"
        const val DEFAULT_MAX_SHARED_SAVE_BYTES = 512 * 1024 + 48

        /** Set by the activity: launches the folder picker, starting at the given suggestion. */
        @Volatile
        var requestFolderPicker: ((Uri?) -> Unit)? = null

        // Internal compatibility auto-scan paths for external emulator save folders (never shown in UI).
        private val EMULATOR_SAVE_DIRS = listOf(
            "RetroArch/saves/mGBA", "RetroArch/saves/gpSP", "RetroArch/saves/VBA-M",
            "RetroArch/saves/VBA Next", "RetroArch/saves/Beetle GBA", "RetroArch/saves",
            "mGBA", "Pizza Boy GBA", "My Boy", "Saves"
        )

        /**
         * Reads at most [maxBytes] + 1 bytes from [inputStream]. Returns null if the stream
         * exceeds [maxBytes] so oversized provider streams fail closed without unbounded allocation.
         */
        internal fun readStreamBounded(inputStream: InputStream, maxBytes: Int): ByteArray? {
            if (maxBytes < 0) return null
            val out = ByteArrayOutputStream(minOf(maxBytes, 65536))
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val remainingWithProbe = (maxBytes + 1) - total
                if (remainingWithProbe <= 0) {
                    return null
                }
                val toRead = minOf(buffer.size, remainingWithProbe)
                val read = inputStream.read(buffer, 0, toRead)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    return null
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }

        fun exportAction(sharedHash: String?, lastExportedHash: String?, canonicalHash: String): ExportAction = when {
            sharedHash == null -> ExportAction.WRITE
            sharedHash.equals(canonicalHash, true) -> ExportAction.IN_SYNC
            lastExportedHash != null && sharedHash.equals(lastExportedHash, true) -> ExportAction.WRITE
            else -> ExportAction.CONFLICT
        }

        /** Existing emulator save folders on each storage volume root, most specific first. */
        fun suggestedDirs(volumeRoots: List<File>): List<File> =
            volumeRoots.flatMap { root -> EMULATOR_SAVE_DIRS.map { File(root, it) } }.filter { it.isDirectory }

        /** `/storage/emulated/0/a/b` -> `primary:a/b`; `/storage/ABCD-1234/a` -> `ABCD-1234:a`. */
        fun externalStorageDocId(file: File): String? {
            val path = file.absolutePath
            Regex("^/storage/emulated/0/?(.*)$").find(path)?.let { return "primary:${it.groupValues[1]}" }
            Regex("^/storage/([^/]+)/?(.*)$").find(path)?.let { return "${it.groupValues[1]}:${it.groupValues[2]}" }
            return null
        }

        /** Volume roots derived from app-specific dirs (`<root>/Android/data/...`). */
        fun volumeRoots(context: Context): List<File> =
            context.getExternalFilesDirs(null).filterNotNull().mapNotNull { dir ->
                dir.absolutePath.substringBefore("/Android/", "").takeIf { it.isNotEmpty() }?.let(::File)
            }

        fun initialPickerUri(context: Context): Uri? {
            val dir = suggestedDirs(volumeRoots(context)).firstOrNull() ?: return null
            val docId = externalStorageDocId(dir) ?: return null
            return DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", docId)
        }

        internal fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        internal fun sha256StreamBounded(inputStream: InputStream, maxBytes: Int): String? {
            if (maxBytes < 0) return null
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val remainingWithProbe = (maxBytes + 1) - total
                if (remainingWithProbe <= 0) {
                    return null
                }
                val toRead = minOf(buffer.size, remainingWithProbe)
                val read = inputStream.read(buffer, 0, toRead)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    return null
                }
                if (read > 0) digest.update(buffer, 0, read)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
