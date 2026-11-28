package com.dualdex.emulator.storage

import android.util.Log
import com.dualdex.settings.StorageSchemaMigration
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure JVM backup exporter that streams canonical battery saves (`.sav`) and save states
 * (`.state`) across all ROMs directly into a disk-backed ZIP archive with a trailing checksummed
 * `manifest.json`.
 */
object SaveBackupExporter {

    private const val TAG = "SaveBackupExporter"
    const val MANIFEST_FILE_NAME = "manifest.json"
    const val ARCHIVE_FORMAT = "dualdex-save-backup"
    const val MANIFEST_VERSION = 1
    private const val STREAM_BUFFER_SIZE = 16 * 1024

    /** Set by MainActivity to open Android SAF CreateDocument for a full save backup ZIP. */
    @Volatile
    var requestBackupExport: (() -> Unit)? = null

    /** Internal test seam to simulate a failure while closing/finishing a staged ZIP. */
    @Volatile
    internal var beforeFinishHookForTest: (() -> Unit)? = null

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

    sealed class StagedBackup {
        data class Ready(
            val tempFile: File,
            val result: ExportResult.Success
        ) : StagedBackup()

        data class Failed(
            val failure: ExportResult.Failure
        ) : StagedBackup()
    }

    fun suggestedFileName(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMs))
        return "dualdex-saves-backup-$stamp.zip"
    }

    internal fun isSafeArchiveComponent(name: String): Boolean {
        if (name.isEmpty() || name == "." || name == "..") return false
        return !name.any { ch ->
            ch == '/' || ch == '\\' || ch.code < 0x20 || ch.code == 0x7F || Character.isISOControl(ch)
        }
    }

    /**
     * Collects eligible canonical save files while rejecting symlinks, path-traversal components,
     * and unreadable directories so incomplete coverage never silently reports success.
     */
    @Throws(IOException::class)
    fun collectBackupFiles(canonicalBaseDir: File): List<Pair<String, File>> {
        val rootPath = canonicalBaseDir.toPath()
        if (Files.isSymbolicLink(rootPath)) {
            throw IOException("Refusing symlink saves root directory")
        }
        if (!Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isReadable(rootPath)
        ) {
            throw IOException("Canonical saves root directory is missing or unreadable")
        }
        val canonicalRootRealPath = rootPath.toRealPath()

        val romDirs = ArrayList<Pair<String, Path>>()
        Files.newDirectoryStream(canonicalRootRealPath).use { dirStream ->
            for (entry in dirStream) {
                if (Files.isSymbolicLink(entry)) {
                    throw IOException("Refusing symlink inside saves directory: ${entry.fileName}")
                }
                if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue
                }
                val romKey = entry.fileName?.toString().orEmpty()
                if (!isSafeArchiveComponent(romKey)) {
                    throw IOException("Refusing unsafe ROM directory name in saves root")
                }
                val romRealPath = entry.toRealPath()
                if (!romRealPath.startsWith(canonicalRootRealPath) || romRealPath == canonicalRootRealPath) {
                    throw IOException("Refusing ROM directory escaping canonical saves root")
                }
                if (!Files.isReadable(romRealPath)) {
                    throw IOException("Unreadable ROM save directory: $romKey")
                }
                romDirs += romKey to romRealPath
            }
        }
        romDirs.sortBy { it.first }

        val result = ArrayList<Pair<String, File>>()
        for ((romKey, romRealPath) in romDirs) {
            val romFiles = ArrayList<Pair<String, File>>()
            Files.newDirectoryStream(romRealPath).use { fileStream ->
                for (filePath in fileStream) {
                    if (Files.isSymbolicLink(filePath)) {
                        throw IOException("Refusing symlink save file in $romKey")
                    }
                    if (!Files.isRegularFile(filePath, LinkOption.NOFOLLOW_LINKS)) {
                        continue
                    }
                    val fileName = filePath.fileName?.toString().orEmpty()
                    if (AtomicSaveFile.isInternalSidecarName(fileName) || !isBackupIncludedFile(fileName)) {
                        continue
                    }
                    if (!isSafeArchiveComponent(fileName)) {
                        throw IOException("Refusing unsafe save filename in $romKey")
                    }
                    val fileRealPath = filePath.toRealPath()
                    if (!fileRealPath.startsWith(romRealPath) || !fileRealPath.startsWith(canonicalRootRealPath)) {
                        throw IOException("Refusing save file escaping canonical saves root")
                    }
                    if (!Files.isReadable(fileRealPath)) {
                        throw IOException("Unreadable save file in $romKey")
                    }
                    if (Files.size(fileRealPath) > 0L) {
                        romFiles += fileName to fileRealPath.toFile()
                    }
                }
            }
            romFiles.sortBy { it.first }
            for ((_, file) in romFiles) {
                result += romKey to file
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
     * Stages the full backup ZIP archive into a unique temporary file on disk.
     * Never buffers uncompressed save payloads or the output archive in heap memory.
     */
    fun stageBackupArchive(
        canonicalBaseDir: File,
        stagingDir: File? = null,
        storageSchemaVersion: Int = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
        exportedAtMs: Long = System.currentTimeMillis()
    ): StagedBackup {
        val tempZip = try {
            if (stagingDir != null) {
                val stagingPath = stagingDir.toPath()
                if (!Files.exists(stagingPath)) {
                    Files.createDirectories(stagingPath)
                }
                Files.createTempFile(stagingPath, "backup_export_", ".zip.tmp").toFile()
            } else {
                Files.createTempFile("backup_export_", ".zip.tmp").toFile()
            }
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed to create staging temp file for backup: ${e.message}", e) }
            return StagedBackup.Failed(
                ExportResult.Failure(
                    UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                    e
                )
            )
        }

        return try {
            val writeResult = FileOutputStream(tempZip).use { fos ->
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
            when (writeResult) {
                is ExportResult.Success -> StagedBackup.Ready(tempZip, writeResult)
                is ExportResult.Failure -> {
                    runCatching { Files.deleteIfExists(tempZip.toPath()) }
                    StagedBackup.Failed(writeResult)
                }
            }
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(tempZip.toPath()) }
            runCatching { Log.w(TAG, "Failed staging backup archive: ${e.message}", e) }
            StagedBackup.Failed(
                ExportResult.Failure(
                    UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                    e
                )
            )
        }
    }

    /**
     * Builds the backup archive atomically via an exclusive temporary file in [destFile]'s parent
     * directory and atomically replaces [destFile] only after the ZIP is completely written and closed.
     * Rejects destinations that resolve inside [canonicalBaseDir].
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
        val destPath = destFile.toPath()
        if (Files.isSymbolicLink(destPath)) {
            return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
        }

        val rootPath = canonicalBaseDir.toPath()
        if (Files.isSymbolicLink(rootPath) ||
            !Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS)
        ) {
            return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
        }
        val canonicalRootRealPath = try {
            rootPath.toRealPath()
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed resolving saves root: ${e.message}", e) }
            return ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                e
            )
        }

        val resolvedDestPath = resolvePathWithRealAncestor(destPath)
        if (resolvedDestPath.startsWith(canonicalRootRealPath)) {
            return ExportResult.Failure(
                "Choose a backup destination outside DualDex internal save storage."
            )
        }

        val parentPath = parent.toPath()
        try {
            if (!Files.exists(parentPath)) {
                Files.createDirectories(parentPath)
            }
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed creating backup parent directory: ${e.message}", e) }
            return ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                e
            )
        }

        val safePrefix = (destFile.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(32).padEnd(3, '_')) + "."
        val tmpPath: Path = try {
            Files.createTempFile(parentPath, safePrefix, ".tmp")
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed creating temp archive file: ${e.message}", e) }
            return ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                e
            )
        }

        return try {
            val result = FileOutputStream(tmpPath.toFile()).use { fos ->
                writeArchiveToStream(
                    canonicalBaseDir = canonicalBaseDir,
                    outputStream = fos,
                    storageSchemaVersion = storageSchemaVersion,
                    exportedAtMs = exportedAtMs
                ).also { res ->
                    if (res is ExportResult.Success) {
                        fos.flush()
                        runCatching { fos.fd.sync() }
                    }
                }
            }
            if (result !is ExportResult.Success) {
                return result
            }

            try {
                Files.move(
                    tmpPath,
                    destPath,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmpPath, destPath, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: UnsupportedOperationException) {
                Files.move(tmpPath, destPath, StandardCopyOption.REPLACE_EXISTING)
            }

            if (!Files.isRegularFile(destPath, LinkOption.NOFOLLOW_LINKS) || Files.size(destPath) == 0L) {
                return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
            }
            result
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Backup file export failed: ${e.message}", e) }
            ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                e
            )
        } finally {
            runCatching { Files.deleteIfExists(tmpPath) }
        }
    }

    /**
     * Stages the backup ZIP into a disk-backed temporary file before streaming to [outputStream]
     * so an error reading canonical files never writes a truncated archive to a SAF document.
     * Fails closed if staging temp-file creation fails (never buffers the ZIP in heap memory).
     */
    fun exportToStream(
        canonicalBaseDir: File,
        outputStream: OutputStream,
        stagingDir: File? = null,
        storageSchemaVersion: Int = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION,
        exportedAtMs: Long = System.currentTimeMillis()
    ): ExportResult {
        val staged = when (
            val stageResult = stageBackupArchive(
                canonicalBaseDir = canonicalBaseDir,
                stagingDir = stagingDir,
                storageSchemaVersion = storageSchemaVersion,
                exportedAtMs = exportedAtMs
            )
        ) {
            is StagedBackup.Ready -> stageResult
            is StagedBackup.Failed -> return stageResult.failure
        }

        return try {
            FileInputStream(staged.tempFile).use { input ->
                val buffer = ByteArray(STREAM_BUFFER_SIZE)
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
            runCatching { Log.w(TAG, "Backup stream copy failed: ${e.message}", e) }
            ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                e
            )
        } finally {
            runCatching { Files.deleteIfExists(staged.tempFile.toPath()) }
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
            val entries = ArrayList<BackupEntry>(collected.size)
            val buffer = ByteArray(STREAM_BUFFER_SIZE)

            val countingStream = CountingOutputStream(
                BufferedOutputStream(NonClosingOutputStream(outputStream), STREAM_BUFFER_SIZE)
            )
            ZipOutputStream(countingStream).use { zip ->
                for ((romKey, file) in collected) {
                    val fileName = file.name
                    val archivePath = "saves/$romKey/$fileName"
                    val lastModifiedMs = file.lastModified()
                    val digest = MessageDigest.getInstance("SHA-256")
                    var totalBytes = 0L

                    FileInputStream(file).use { input ->
                        val firstRead = input.read(buffer)
                        if (firstRead <= 0) {
                            return@use
                        }
                        val zipEntry = ZipEntry(archivePath).apply {
                            time = 0L
                        }
                        zip.putNextEntry(zipEntry)
                        zip.write(buffer, 0, firstRead)
                        digest.update(buffer, 0, firstRead)
                        totalBytes += firstRead.toLong()

                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read > 0) {
                                zip.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                totalBytes += read.toLong()
                            }
                        }
                        zip.closeEntry()
                    }

                    if (totalBytes > 0L) {
                        entries += BackupEntry(
                            archivePath = archivePath,
                            romKey = romKey,
                            fileName = fileName,
                            kind = classifyKind(fileName),
                            sizeBytes = totalBytes,
                            sha256 = digest.digest().joinToString("") { "%02x".format(it) },
                            lastModifiedMs = lastModifiedMs
                        )
                    }
                }

                val manifestBytes = buildManifestJson(
                    entries = entries,
                    storageSchemaVersion = storageSchemaVersion,
                    exportedAtMs = exportedAtMs
                ).toByteArray(Charsets.UTF_8)

                val manifestEntry = ZipEntry(MANIFEST_FILE_NAME).apply {
                    time = 0L
                }
                zip.putNextEntry(manifestEntry)
                zip.write(manifestBytes)
                zip.closeEntry()
                beforeFinishHookForTest?.invoke()
                zip.finish()
                zip.flush()
            }

            val romCount = entries.map { it.romKey }.distinct().size
            ExportResult.Success(
                romCount = romCount,
                fileCount = entries.size,
                bytesWritten = countingStream.bytesWritten,
                entries = entries
            )
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Writing backup ZIP failed: ${e.message}", e) }
            ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT),
                e
            )
        }
    }

    private fun resolvePathWithRealAncestor(path: Path): Path {
        val abs = path.toAbsolutePath().normalize()
        var cur: Path? = abs
        val missingParts = ArrayDeque<Path>()
        while (cur != null && !Files.exists(cur, LinkOption.NOFOLLOW_LINKS)) {
            cur.fileName?.let { missingParts.addFirst(it) }
            cur = cur.parent
        }
        var resolved = if (cur != null) cur.toRealPath() else abs
        for (part in missingParts) {
            resolved = resolved.resolve(part)
        }
        return resolved.normalize()
    }

    private class NonClosingOutputStream(private val delegate: OutputStream) : OutputStream() {
        override fun write(b: Int) = delegate.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = delegate.write(b, off, len)
        override fun flush() = delegate.flush()
        override fun close() = delegate.flush()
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

        override fun close() {
            delegate.close()
        }
    }
}
