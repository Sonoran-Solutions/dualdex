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
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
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

    /** Internal test seam to inject `fd.sync()` failures during backup staging/export. */
    @Volatile
    internal var syncHookForTest: ((FileOutputStream) -> Unit)? = null

    /** Internal test seam to inject atomic move failures (e.g. `AtomicMoveNotSupportedException`). */
    @Volatile
    internal var moveFileHookForTest: ((Path, Path) -> Unit)? = null

    /** Internal test seam to simulate non-`SecureDirectoryStream` or failing directory streams. */
    @Volatile
    internal var directoryStreamOpenerForTest: ((Path) -> DirectoryStream<Path>)? = null

    @Throws(IOException::class)
    private fun openSecureDirectoryStream(path: Path): SecureDirectoryStream<Path> {
        val dirStream = directoryStreamOpenerForTest?.invoke(path) ?: Files.newDirectoryStream(path)
        if (dirStream is SecureDirectoryStream<*>) {
            @Suppress("UNCHECKED_CAST")
            return dirStream as SecureDirectoryStream<Path>
        }
        runCatching { dirStream.close() }
        throw IOException("Filesystem does not support SecureDirectoryStream for canonical saves root")
    }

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
     * Empty files hold nothing to export and are skipped, unless [includeEmpty] asks for them so
     * the caller can report a save that was truncated to nothing.
     */
    @Throws(IOException::class)
    fun collectBackupFiles(canonicalBaseDir: File, includeEmpty: Boolean = false): List<Pair<String, File>> {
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
        return openSecureDirectoryStream(canonicalRootRealPath).use { secureRoot ->
            collectBackupFilesFromSecureRoot(canonicalRootRealPath, secureRoot, includeEmpty).map { item ->
                item.romKey to canonicalRootRealPath.resolve(item.romKey).resolve(item.fileName).toFile()
            }
        }
    }

    private data class CollectedBackupFile(
        val romKey: String,
        val fileName: String,
        val lastModifiedMs: Long
    )

    @Throws(IOException::class)
    private fun collectBackupFilesFromSecureRoot(
        canonicalRootRealPath: Path,
        secureRoot: SecureDirectoryStream<Path>,
        includeEmpty: Boolean = false
    ): List<CollectedBackupFile> {
        val fs = canonicalRootRealPath.fileSystem
        val romDirs = ArrayList<String>()
        val result = ArrayList<CollectedBackupFile>()
        for (entry in secureRoot) {
            val romKey = entry.fileName?.toString().orEmpty()
            if (!isSafeArchiveComponent(romKey)) {
                throw IOException("Refusing unsafe ROM directory name in saves root")
            }
            val romRelPath = fs.getPath(romKey)
            val romAttrs = secureRoot.getFileAttributeView(
                romRelPath,
                BasicFileAttributeView::class.java,
                LinkOption.NOFOLLOW_LINKS
            )?.readAttributes() ?: throw IOException("Unreadable ROM save entry: $romKey")
            if (romAttrs.isSymbolicLink) {
                throw IOException("Refusing symlink inside saves directory: ${entry.fileName}")
            }
            if (!romAttrs.isDirectory) {
                continue
            }
            val romRealPath = canonicalRootRealPath.resolve(romKey).toRealPath()
            if (!romRealPath.startsWith(canonicalRootRealPath) || romRealPath == canonicalRootRealPath) {
                throw IOException("Refusing ROM directory escaping canonical saves root")
            }
            if (!Files.isReadable(romRealPath)) {
                throw IOException("Unreadable ROM save directory: $romKey")
            }
            romDirs += romKey
        }
        romDirs.sort()

        for (romKey in romDirs) {
            val romFiles = ArrayList<CollectedBackupFile>()
            val romRelPath = fs.getPath(romKey)
            secureRoot.newDirectoryStream(romRelPath, LinkOption.NOFOLLOW_LINKS).use { fileStream ->
                for (filePath in fileStream) {
                    val fileName = filePath.fileName?.toString().orEmpty()
                    if (!isSafeArchiveComponent(fileName)) {
                        throw IOException("Refusing unsafe save filename in $romKey")
                    }
                    val fileRelPath = fs.getPath(fileName)
                    val fileAttrs = fileStream.getFileAttributeView(
                        fileRelPath,
                        BasicFileAttributeView::class.java,
                        LinkOption.NOFOLLOW_LINKS
                    )?.readAttributes()
                    if (fileAttrs == null || fileAttrs.isSymbolicLink) {
                        throw IOException("Refusing symlink save file in $romKey")
                    }
                    if (!fileAttrs.isRegularFile) {
                        continue
                    }
                    if (AtomicSaveFile.isInternalSidecarName(fileName) || !isBackupIncludedFile(fileName)) {
                        continue
                    }
                    if (includeEmpty || fileAttrs.size() > 0L) {
                        romFiles += CollectedBackupFile(
                            romKey = romKey,
                            fileName = fileName,
                            lastModifiedMs = fileAttrs.lastModifiedTime().toMillis()
                        )
                    }
                }
            }
            romFiles.sortBy { it.fileName }
            result.addAll(romFiles)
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
    ): StagedBackup = stageBackupArchiveInternal(
        canonicalBaseDir = canonicalBaseDir,
        stagingDir = stagingDir,
        storageSchemaVersion = storageSchemaVersion,
        exportedAtMs = exportedAtMs,
        outputStreamWrapper = null
    )

    internal fun stageBackupArchive(
        canonicalBaseDir: File,
        stagingDir: File?,
        storageSchemaVersion: Int,
        exportedAtMs: Long,
        outputStreamWrapper: ((OutputStream) -> OutputStream)?
    ): StagedBackup = stageBackupArchiveInternal(
        canonicalBaseDir = canonicalBaseDir,
        stagingDir = stagingDir,
        storageSchemaVersion = storageSchemaVersion,
        exportedAtMs = exportedAtMs,
        outputStreamWrapper = outputStreamWrapper
    )

    private fun stageBackupArchiveInternal(
        canonicalBaseDir: File,
        stagingDir: File?,
        storageSchemaVersion: Int,
        exportedAtMs: Long,
        outputStreamWrapper: ((OutputStream) -> OutputStream)?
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
                    UserFacingErrorMapper.fromThrowable(
                        e,
                        UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT,
                        isLocalCachePath = true
                    ),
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
                    exportedAtMs = exportedAtMs,
                    outputStreamWrapper = outputStreamWrapper
                ).also { res ->
                    if (res is ExportResult.Success) {
                        fos.flush()
                        val hook = syncHookForTest
                        if (hook != null) {
                            hook(fos)
                        } else {
                            fos.fd.sync()
                        }
                    }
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
    ): ExportResult = exportToFileInternal(
        canonicalBaseDir = canonicalBaseDir,
        destFile = destFile,
        storageSchemaVersion = storageSchemaVersion,
        exportedAtMs = exportedAtMs,
        outputStreamWrapper = null
    )

    internal fun exportToFile(
        canonicalBaseDir: File,
        destFile: File,
        storageSchemaVersion: Int,
        exportedAtMs: Long,
        outputStreamWrapper: ((OutputStream) -> OutputStream)?
    ): ExportResult = exportToFileInternal(
        canonicalBaseDir = canonicalBaseDir,
        destFile = destFile,
        storageSchemaVersion = storageSchemaVersion,
        exportedAtMs = exportedAtMs,
        outputStreamWrapper = outputStreamWrapper
    )

    private fun exportToFileInternal(
        canonicalBaseDir: File,
        destFile: File,
        storageSchemaVersion: Int,
        exportedAtMs: Long,
        outputStreamWrapper: ((OutputStream) -> OutputStream)?
    ): ExportResult {
        val fileName = destFile.name
        if (fileName.isEmpty() || fileName == "." || fileName == ".." || !isSafeArchiveComponent(fileName)) {
            return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
        }
        val parent = destFile.parentFile ?: return ExportResult.Failure(
            UserFacingErrorMapper.backupExportFailed()
        )
        val destPath = destFile.toPath()
        if (hasParentTraversalComponent(destPath) || hasParentTraversalComponent(destPath.toAbsolutePath())) {
            return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
        }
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
                UserFacingErrorMapper.fromThrowable(
                    e,
                    UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT,
                    isLocalCachePath = true
                ),
                e
            )
        }

        val preCreateResolvedDest = try {
            resolvePathWithRealAncestor(destPath)
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Refusing unsafe backup destination path: ${e.message}", e) }
            return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed(), e)
        }
        if (preCreateResolvedDest.startsWith(canonicalRootRealPath)) {
            return ExportResult.Failure(
                "Choose a backup destination outside DualDex internal save storage."
            )
        }

        val parentPath = parent.toPath()
        try {
            if (!Files.exists(parentPath, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(parentPath)
            }
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed creating backup parent directory: ${e.message}", e) }
            return ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(
                    e,
                    UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT,
                    isLocalCachePath = true
                ),
                e
            )
        }

        val resolvedParent = try {
            parentPath.toRealPath()
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed resolving backup parent directory: ${e.message}", e) }
            return ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(
                    e,
                    UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT,
                    isLocalCachePath = true
                ),
                e
            )
        }
        if (!Files.isDirectory(resolvedParent, LinkOption.NOFOLLOW_LINKS)) {
            return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
        }
        val targetPath = resolvedParent.resolve(fileName)
        if (resolvedParent.startsWith(canonicalRootRealPath) || targetPath.startsWith(canonicalRootRealPath)) {
            return ExportResult.Failure(
                "Choose a backup destination outside DualDex internal save storage."
            )
        }
        if (Files.isSymbolicLink(targetPath)) {
            return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
        }

        val safePrefix = (fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(32).padEnd(3, '_')) + "."
        val tmpPath: Path = try {
            Files.createTempFile(resolvedParent, safePrefix, ".tmp")
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed creating temp archive file: ${e.message}", e) }
            return ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(
                    e,
                    UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT,
                    isLocalCachePath = true
                ),
                e
            )
        }

        return try {
            val result = FileOutputStream(tmpPath.toFile()).use { fos ->
                writeArchiveToStream(
                    canonicalBaseDir = canonicalBaseDir,
                    outputStream = fos,
                    storageSchemaVersion = storageSchemaVersion,
                    exportedAtMs = exportedAtMs,
                    outputStreamWrapper = outputStreamWrapper
                ).also { res ->
                    if (res is ExportResult.Success) {
                        fos.flush()
                        val hook = syncHookForTest
                        if (hook != null) {
                            hook(fos)
                        } else {
                            fos.fd.sync()
                        }
                    }
                }
            }
            if (result !is ExportResult.Success) {
                return result
            }

            try {
                val moveHook = moveFileHookForTest
                if (moveHook != null) {
                    moveHook(tmpPath, targetPath)
                } else {
                    Files.move(
                        tmpPath,
                        targetPath,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
            } catch (e: AtomicMoveNotSupportedException) {
                runCatching { Log.w(TAG, "Atomic move not supported for backup destination: ${e.message}", e) }
                return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed(), e)
            } catch (e: UnsupportedOperationException) {
                runCatching { Log.w(TAG, "Atomic move unsupported for backup destination: ${e.message}", e) }
                return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed(), e)
            }

            if (!Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS) || Files.size(targetPath) == 0L) {
                return ExportResult.Failure(UserFacingErrorMapper.backupExportFailed())
            }
            result
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Backup file export failed: ${e.message}", e) }
            ExportResult.Failure(
                UserFacingErrorMapper.fromThrowable(
                    e,
                    UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT,
                    isLocalCachePath = true
                ),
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
        exportedAtMs: Long,
        outputStreamWrapper: ((OutputStream) -> OutputStream)? = null
    ): ExportResult {
        return try {
            val rootPath = canonicalBaseDir.toPath()
            if (Files.isSymbolicLink(rootPath) ||
                !Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS) ||
                !Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS) ||
                !Files.isReadable(rootPath)
            ) {
                throw IOException("Canonical saves root directory is missing or unreadable")
            }
            val canonicalRootRealPath = rootPath.toRealPath()

            val countingStream = CountingOutputStream(
                BufferedOutputStream(NonClosingOutputStream(outputStream), STREAM_BUFFER_SIZE)
            )
            val zipTargetStream = outputStreamWrapper?.invoke(countingStream) ?: countingStream
            val entries = openSecureDirectoryStream(canonicalRootRealPath).use { secureRoot ->
                val collected = collectBackupFilesFromSecureRoot(canonicalRootRealPath, secureRoot)
                val builtEntries = ArrayList<BackupEntry>(collected.size)
                val buffer = ByteArray(STREAM_BUFFER_SIZE)
                ZipOutputStream(zipTargetStream).use { zip ->
                    for (item in collected) {
                        val romKey = item.romKey
                        val fileName = item.fileName
                        val archivePath = "saves/$romKey/$fileName"
                        val lastModifiedMs = item.lastModifiedMs
                        val digest = MessageDigest.getInstance("SHA-256")
                        var totalBytes = 0L

                        openValidatedSourceInputStream(
                            canonicalRootRealPath = canonicalRootRealPath,
                            secureRoot = secureRoot,
                            romKey = romKey,
                            fileName = fileName
                        ).use { input ->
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
                            builtEntries += BackupEntry(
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
                        entries = builtEntries,
                        storageSchemaVersion = storageSchemaVersion,
                        exportedAtMs = exportedAtMs
                    ).toByteArray(Charsets.UTF_8)

                    val manifestEntry = ZipEntry(MANIFEST_FILE_NAME).apply {
                        time = 0L
                    }
                    zip.putNextEntry(manifestEntry)
                    zip.write(manifestBytes)
                    zip.closeEntry()
                    zip.finish()
                    zip.flush()
                }
                builtEntries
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
                UserFacingErrorMapper.fromThrowable(
                    e,
                    UserFacingErrorMapper.ErrorOperation.BACKUP_EXPORT,
                    isLocalCachePath = true
                ),
                e
            )
        }
    }

    @Throws(IOException::class)
    private fun openValidatedSourceInputStream(
        canonicalRootRealPath: Path,
        secureRoot: SecureDirectoryStream<Path>,
        romKey: String,
        fileName: String
    ): InputStream {
        if (!isSafeArchiveComponent(romKey) || !isSafeArchiveComponent(fileName)) {
            throw IOException("Refusing unsafe save component in $romKey")
        }
        val fs = canonicalRootRealPath.fileSystem
        val romRelPath = fs.getPath(romKey)
        val fileRelPath = fs.getPath(fileName)
        val romDirAttrs = secureRoot.getFileAttributeView(
            romRelPath,
            BasicFileAttributeView::class.java,
            LinkOption.NOFOLLOW_LINKS
        )?.readAttributes()
        if (romDirAttrs == null || romDirAttrs.isSymbolicLink || !romDirAttrs.isDirectory) {
            throw IOException("Refusing symlink or non-directory ROM save folder: $romKey")
        }
        secureRoot.newDirectoryStream(romRelPath, LinkOption.NOFOLLOW_LINKS).use { romDirStream ->
            val attrView = romDirStream.getFileAttributeView(
                fileRelPath,
                BasicFileAttributeView::class.java,
                LinkOption.NOFOLLOW_LINKS
            )
            val attrs = attrView?.readAttributes()
            if (attrs == null || attrs.isSymbolicLink || !attrs.isRegularFile) {
                throw IOException("Refusing symlink or non-regular save file in $romKey")
            }
            val channel = romDirStream.newByteChannel(
                fileRelPath,
                setOf<OpenOption>(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            )
            return Channels.newInputStream(channel)
        }
    }

    private fun hasParentTraversalComponent(path: Path): Boolean {
        for (i in 0 until path.nameCount) {
            val part = path.getName(i).toString()
            if (part == "..") return true
        }
        return false
    }

    private fun resolvePathWithRealAncestor(path: Path): Path {
        if (hasParentTraversalComponent(path)) {
            throw IOException("Refusing parent-traversal component in backup destination path")
        }
        val abs = path.toAbsolutePath()
        if (hasParentTraversalComponent(abs)) {
            throw IOException("Refusing parent-traversal component in backup destination path")
        }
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
