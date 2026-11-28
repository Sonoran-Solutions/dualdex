package com.dualdex.emulator.storage

import com.dualdex.settings.StorageSchemaMigration
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure JVM backup exporter that packages canonical battery saves (`.sav`) and save states
 * (`.state`) across all ROMs into a deterministic ZIP archive with a checksummed `manifest.json`.
 */
object SaveBackupExporter {

    const val MANIFEST_FILE_NAME = "manifest.json"
    const val ARCHIVE_FORMAT = "dualdex-save-backup"
    const val MANIFEST_VERSION = 1

    /** Set by MainActivity to open Android SAF CreateDocument for a full save backup ZIP. */
    @Volatile
    var requestBackupExport: (() -> Unit)? = null

    data class BackupEntry(
        val archivePath: String,
        val romKey: String,
        val fileName: String,
        val kind: String,
        val sizeBytes: Long,
        val sha256: String,
        val lastModifiedMs: Long
    )

    sealed class ExportResult {
        data class Success(
            val romCount: Int,
            val fileCount: Int,
            val bytesWritten: Long,
            val entries: List<BackupEntry>
        ) : ExportResult()

        data class Failure(
            val reason: String,
            val cause: Throwable? = null
        ) : ExportResult()
    }

    fun suggestedFileName(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMs))
        return "dualdex-saves-backup-$stamp.zip"
    }

    fun collectBackupFiles(canonicalBaseDir: File): List<Pair<String, File>> {
        if (!canonicalBaseDir.exists() || !canonicalBaseDir.isDirectory) return emptyList()
        val romDirs = canonicalBaseDir.listFiles { f -> f.isDirectory }
            ?.sortedBy { it.name }
            ?: return emptyList()

        val result = ArrayList<Pair<String, File>>()
        for (romDir in romDirs) {
            val files = romDir.listFiles { f ->
                f.isFile &&
                    f.length() > 0L &&
                    !AtomicSaveFile.isInternalSidecarName(f.name) &&
                    isBackupIncludedFile(f.name)
            }?.sortedBy { it.name } ?: continue
            for (file in files) {
                result += romDir.name to file
            }
        }
        return result
    }

    internal fun isBackupIncludedFile(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        return lower.endsWith(".sav") || lower.endsWith(".state")
    }

    internal fun classifyKind(fileName: String): String = when (fileName.lowercase(Locale.ROOT)) {
        SaveStateFiles.BATTERY -> "battery_save"
        SaveStateFiles.QUICK_SAVE -> "quick_save"
        SaveStateFiles.AUTO_RESUME -> "auto_resume"
        SaveStateFiles.UNDO_LOAD -> "undo_load"
        else -> if (fileName.endsWith(".sav", ignoreCase = true)) "battery_save" else "save_state"
    }

    fun buildManifestJson(
        entries: List<BackupEntry>,
        storageSchemaVersion: Int = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
        exportedAtMs: Long
    ): String {
        val romKeys = entries.map { it.romKey }.distinct()
        val entriesJson = JSONArray()
        for (entry in entries) {
            entriesJson.put(
                JSONObject().apply {
                    put("path", entry.archivePath)
                    put("romKey", entry.romKey)
                    put("fileName", entry.fileName)
                    put("kind", entry.kind)
                    put("sizeBytes", entry.sizeBytes)
                    put("sha256", entry.sha256)
                    put("lastModifiedMs", entry.lastModifiedMs)
                }
            )
        }
        return JSONObject().apply {
            put("format", ARCHIVE_FORMAT)
            put("manifestVersion", MANIFEST_VERSION)
            put("storageSchemaVersion", storageSchemaVersion)
            put("exportedAtMs", exportedAtMs)
            put("romCount", romKeys.size)
            put("fileCount", entries.size)
            put("entries", entriesJson)
        }.toString(2)
    }

    /**
     * Builds the backup archive atomically via a temporary file and moves it into [destFile].
     * On failure, [destFile] is never left partially written or overwritten.
     */
    fun exportToFile(
        canonicalBaseDir: File,
        destFile: File,
        storageSchemaVersion: Int = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
        exportedAtMs: Long = System.currentTimeMillis()
    ): ExportResult {
        val parent = destFile.parentFile ?: return ExportResult.Failure(
            UserFacingErrorMapper.backupExportFailed()
        )
        if (!parent.exists() && !parent.mkdirs()) {
            return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
        }
        val tmpFile = File(parent, "${destFile.name}.tmp")
        return try {
            val result = FileOutputStream(tmpFile).use { fos ->
                writeArchiveToStream(
                    canonicalBaseDir = canonicalBaseDir,
                    outputStream = fos,
                    storageSchemaVersion = storageSchemaVersion,
                    exportedAtMs = exportedAtMs
                ).also {
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }
            if (result !is ExportResult.Success) {
                tmpFile.delete()
                return result
            }
            val moved = try {
                Files.move(
                    tmpFile.toPath(),
                    destFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
                true
            } catch (_: Exception) {
                try {
                    Files.move(
                        tmpFile.toPath(),
                        destFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                    true
                } catch (_: Exception) {
                    tmpFile.renameTo(destFile)
                }
            }
            if (!moved || !destFile.isFile || destFile.length() == 0L) {
                tmpFile.delete()
                return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
            }
            result
        } catch (e: Exception) {
            tmpFile.delete()
            ExportResult.Failure(UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorContext.BACKUP_EXPORT), e)
        }
    }

    /**
     * Stages the backup ZIP into memory/temp before streaming to [outputStream] so an error
     * reading canonical files never writes a truncated archive to a SAF document.
     */
    fun exportToStream(
        canonicalBaseDir: File,
        outputStream: OutputStream,
        stagingDir: File? = null,
        storageSchemaVersion: Int = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
        exportedAtMs: Long = System.currentTimeMillis()
    ): ExportResult {
        val tempZip: File? = if (stagingDir != null) {
            runCatching {
                if (!stagingDir.exists()) stagingDir.mkdirs()
                File.createTempFile("backup_export_", ".zip.tmp", stagingDir)
            }.getOrNull()
        } else {
            null
        }

        return try {
            if (tempZip != null) {
                val result = FileOutputStream(tempZip).use { fos ->
                    writeArchiveToStream(
                        canonicalBaseDir = canonicalBaseDir,
                        outputStream = fos,
                        storageSchemaVersion = storageSchemaVersion,
                        exportedAtMs = exportedAtMs
                    ).also { fos.flush() }
                }
                if (result !is ExportResult.Success) {
                    return result
                }
                tempZip.inputStream().use { input ->
                    input.copyTo(outputStream)
                }
                outputStream.flush()
                result
            } else {
                val buffer = ByteArrayOutputStream()
                val result = writeArchiveToStream(
                    canonicalBaseDir = canonicalBaseDir,
                    outputStream = buffer,
                    storageSchemaVersion = storageSchemaVersion,
                    exportedAtMs = exportedAtMs
                )
                if (result !is ExportResult.Success) {
                    return result
                }
                outputStream.write(buffer.toByteArray())
                outputStream.flush()
                result
            }
        } catch (e: Exception) {
            ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorContext.BACKUP_EXPORT),
                e
            )
        } finally {
            tempZip?.delete()
        }
    }

    private fun writeArchiveToStream(
        canonicalBaseDir: File,
        outputStream: OutputStream,
        storageSchemaVersion: Int,
        exportedAtMs: Long
    ): ExportResult {
        return try {
            val collected = collectBackupFiles(canonicalBaseDir)
            val payloads = ArrayList<Pair<BackupEntry, ByteArray>>(collected.size)

            for ((romKey, file) in collected) {
                val bytes = file.readBytes()
                if (bytes.isEmpty()) continue
                val archivePath = "saves/$romKey/${file.name}"
                val entry = BackupEntry(
                    archivePath = archivePath,
                    romKey = romKey,
                    fileName = file.name,
                    kind = classifyKind(file.name),
                    sizeBytes = bytes.size.toLong(),
                    sha256 = sha256(bytes),
                    lastModifiedMs = file.lastModified()
                )
                payloads += entry to bytes
            }

            val entries = payloads.map { it.first }
            val manifestBytes = buildManifestJson(
                entries = entries,
                storageSchemaVersion = storageSchemaVersion,
                exportedAtMs = exportedAtMs
            ).toByteArray(Charsets.UTF_8)

            val countingStream = CountingOutputStream(outputStream)
            ZipOutputStream(countingStream).use { zip ->
                val manifestEntry = ZipEntry(MANIFEST_FILE_NAME).apply {
                    time = 0L
                }
                zip.putNextEntry(manifestEntry)
                zip.write(manifestBytes)
                zip.closeEntry()

                for ((meta, bytes) in payloads) {
                    val zipEntry = ZipEntry(meta.archivePath).apply {
                        time = 0L
                    }
                    zip.putNextEntry(zipEntry)
                    zip.write(bytes)
                    zip.closeEntry()
                }
                zip.finish()
            }

            val romCount = entries.map { it.romKey }.distinct().size
            ExportResult.Success(
                romCount = romCount,
                fileCount = entries.size,
                bytesWritten = countingStream.bytesWritten,
                entries = entries
            )
        } catch (e: Exception) {
            ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorContext.BACKUP_EXPORT),
                e
            )
        }
    }

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten += 1L
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len.toLong()
        }

        override fun flush() {
            delegate.flush()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
