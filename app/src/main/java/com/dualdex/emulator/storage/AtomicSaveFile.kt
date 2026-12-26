package com.dualdex.emulator.storage

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

object AtomicSaveFile {

    private const val TAG = "AtomicSaveFile"

    enum class RecoveryOutcome {
        UNAVAILABLE,
        TARGET_VALID,
        RESTORED_WITH_ORIGINAL_TIMESTAMP,
        RESTORED_WITHOUT_ORIGINAL_TIMESTAMP
    }

    @Volatile
    var syncHook: ((FileOutputStream) -> Unit)? = null

    @Volatile
    internal var directorySyncHook: ((File) -> Unit)? = null

    internal fun syncDirectory(directory: File) {
        directorySyncHook?.invoke(directory)
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    @Volatile
    var backupHook: ((File, File) -> Boolean)? = null

    @Volatile
    var preserveTimestampHook: ((File, Long) -> Boolean)? = null

    @Volatile
    var beforeRestoreCopyHook: ((File) -> Unit)? = null

    /** Runs before every atomic move; throwing makes that move fail. */
    @Volatile
    var atomicMoveHook: ((File, File) -> Unit)? = null

    fun backupProvenanceFile(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.bak.mtime")

    fun autoLoadExcludedFile(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.no_autoload")

    /** A marker that is a link counts as present, wherever it leads. */
    fun isAutoLoadExcluded(targetFile: File): Boolean =
        Files.exists(autoLoadExcludedFile(targetFile).toPath(), LinkOption.NOFOLLOW_LINKS)

    fun clearAutoLoadExcluded(targetFile: File): Boolean {
        val file = autoLoadExcludedFile(targetFile)
        return !file.exists() || file.delete()
    }

    fun isInternalSidecarName(fileName: String): Boolean =
        fileName == ".migration_in_progress" ||
            fileName == BatteryReplaceJournal.FILE_NAME ||
            fileName.endsWith(".tmp") ||
            fileName.endsWith(".bak") ||
            fileName.endsWith(".bak.mtime") ||
            fileName.endsWith(".no_autoload")

    /** Everything a write to, or recovery of, a target may read, replace or delete beside it. */
    private val SIBLING_SUFFIXES =
        listOf("", ".tmp", ".bak", ".bak.mtime", ".bak.mtime.tmp", ".no_autoload", ".no_autoload.tmp")

    /** Names of [fileName] and every file this object may keep beside it. */
    fun siblingNames(fileName: String): List<String> = SIBLING_SUFFIXES.map { "$fileName$it" }

    /** The target's folder and the one holding it: a save is `saves_v2/<rom>/<file>`, and either may be a link. */
    private fun foldersOf(targetFile: File): List<Path> =
        listOfNotNull(targetFile.absoluteFile.parentFile?.parentFile, targetFile.absoluteFile.parentFile).map(File::toPath)

    /**
     * True, with a log entry, when the saves root, the target's folder, the target or any file kept
     * beside it is a symbolic link. Following one would read or write outside the saves root, so
     * nothing is touched.
     */
    private fun refusesLinks(targetFile: File): Boolean {
        val dir = targetFile.parentFile?.toPath() ?: return true
        val linked = (foldersOf(targetFile) + siblingNames(targetFile.name).map { dir.resolve(it) })
            .firstOrNull(Files::isSymbolicLink) ?: return false
        Log.e(TAG, "Refusing ${targetFile.name}: ${linked.fileName} is a symbolic link")
        return true
    }

    /** True when [file], its folder or the one holding that is a symbolic link, so reading it could lead anywhere. */
    fun isReachedThroughLink(file: File): Boolean =
        Files.isSymbolicLink(file.toPath()) || foldersOf(file).any(Files::isSymbolicLink)

    /**
     * A new, empty staging file beside [targetFile]. The name cannot be predicted and creation fails
     * on anything already there, a link included, so opening it afterwards cannot reach another file.
     */
    private fun createStagedFile(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.${UUID.randomUUID()}.tmp").also { Files.createFile(it.toPath()) }

    /**
     * Copies [source] into the staged file [tmpFile], syncs it, and checks that exactly
     * [expectedSize] bytes arrived, so only a complete copy is ever moved into place.
     */
    private fun copyToStaged(source: File, tmpFile: File, expectedSize: Long, modifiedTime: Long? = null): Boolean {
        val copied = source.inputStream().use { input ->
            FileOutputStream(tmpFile).use { output ->
                val count = input.copyTo(output)
                output.flush()
                if (modifiedTime != null && (modifiedTime <= 0L ||
                    !applyLastModified(tmpFile, modifiedTime) || tmpFile.lastModified() != modifiedTime)
                ) throw IOException("Cannot persist ordering timestamp for ${tmpFile.name}")
                val hook = syncHook
                if (hook != null) hook(output) else output.fd.sync()
                count
            }
        }
        if (copied == expectedSize && tmpFile.length() == expectedSize) return true
        Log.e(TAG, "Staged copy verification failed for ${tmpFile.name}: expected $expectedSize, copied $copied, got ${tmpFile.length()}")
        return false
    }

    /** Removes temp files of [targetFile] and its sidecars left by a process that died mid-write. */
    private fun deleteLeftoverTemps(targetFile: File) {
        val staged = Regex(Regex.escape(targetFile.name) + "(\\.bak\\.mtime|\\.no_autoload)?(\\.[0-9a-f-]{36})?\\.tmp")
        targetFile.parentFile?.listFiles { file -> staged.matches(file.name) }.orEmpty().forEach { file ->
            Log.w(TAG, "Cleaning up leftover ${file.name}")
            file.delete()
        }
    }

    /** Deletes [targetFile] with its backup, sidecars and temp files. Links are removed, not followed. */
    fun deleteWithSiblings(targetFile: File) {
        if (foldersOf(targetFile).any(Files::isSymbolicLink)) return
        for (name in siblingNames(targetFile.name)) {
            runCatching { Files.deleteIfExists(targetFile.toPath().resolveSibling(name)) }
        }
        deleteLeftoverTemps(targetFile)
    }

    private fun applyLastModified(file: File, mtime: Long): Boolean {
        val hook = preserveTimestampHook
        return if (hook != null) {
            hook(file, mtime)
        } else {
            file.setLastModified(mtime)
        }
    }

    /** Replaces [dst] with [src] in one step, or throws and leaves both as they were. */
    private fun moveAtomicallyOrThrow(src: File, dst: File) {
        atomicMoveHook?.invoke(src, dst)
        Files.move(
            src.toPath(),
            dst.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        )
    }

    private fun moveFileAtomically(src: File, dst: File): Boolean = try {
        moveAtomicallyOrThrow(src, dst)
        true
    } catch (e: Exception) {
        Log.w(TAG, "Atomic move failed, falling back to REPLACE_EXISTING move: ${e.message}")
        try {
            Files.move(
                src.toPath(),
                dst.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
            true
        } catch (e2: Exception) {
            Log.w(TAG, "Replace move failed, falling back to rename without delete: ${e2.message}")
            // Never delete dst beforehand to avoid leaving an empty window!
            src.renameTo(dst)
        }
    }

    private fun writeSidecarAtomically(sidecarFile: File, content: String): Boolean {
        val parent = sidecarFile.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return false
        if (refusesLinks(sidecarFile)) return false
        var tmpFile: File? = null
        return try {
            tmpFile = createStagedFile(sidecarFile)
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                val hook = syncHook
                if (hook != null) {
                    hook(fos)
                } else {
                    fos.fd.sync()
                }
            }
            if (tmpFile.length() != bytes.size.toLong()) {
                tmpFile.delete()
                return false
            }
            val moved = moveFileAtomically(tmpFile, sidecarFile)
            if (moved && sidecarFile.exists() && sidecarFile.length() == bytes.size.toLong()) {
                true
            } else {
                tmpFile.delete()
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write sidecar ${sidecarFile.name}: ${e.message}")
            tmpFile?.delete()
            false
        }
    }

    private fun readVerifiedBackupMtime(targetFile: File, bakFile: File, expectedSize: Long): Long? {
        val provenanceFile = backupProvenanceFile(targetFile)
        if (!provenanceFile.isFile || provenanceFile.length() == 0L) return null
        val raw = runCatching { provenanceFile.readText(Charsets.UTF_8).trim() }.getOrNull() ?: return null
        val parts = raw.split(':')
        if (parts.size != 2) return null
        val recordedMtime = parts[0].toLongOrNull() ?: return null
        val recordedSize = parts[1].toLongOrNull() ?: return null
        if (recordedMtime <= 0L || recordedSize != expectedSize) return null
        if (bakFile.lastModified() != recordedMtime) return null
        return recordedMtime
    }

    /** Whether restoring [targetFile]'s `.bak` now would make it eligible for automatic boot loading. */
    internal fun hasVerifiedBackup(targetFile: File): Boolean {
        val bakFile = File(targetFile.parentFile, "${targetFile.name}.bak")
        return bakFile.isFile && readVerifiedBackupMtime(targetFile, bakFile, bakFile.length()) != null
    }

    /**
     * Rotates the existing canonical [targetFile] into [bakFile].
     * Deletes any stale provenance sidecar before mutating [bakFile], and publishes
     * `<target>.bak.mtime` ONLY after verifying that [targetFile] was not auto-load excluded and
     * that [bakFile] retained [targetFile]'s exact original modification timestamp.
     */
    private fun rotateBackup(targetFile: File, bakFile: File): Boolean {
        val origSize = targetFile.length()
        val origMtime = targetFile.lastModified()
        val origExcluded = isAutoLoadExcluded(targetFile)
        val provenanceFile = backupProvenanceFile(targetFile)

        if (provenanceFile.exists() && !provenanceFile.delete()) {
            Log.e(TAG, "Aborting backup rotation for ${targetFile.name}: could not clear stale backup provenance")
            return false
        }

        val backupOk = try {
            val hook = backupHook
            if (hook != null) {
                hook(targetFile, bakFile)
            } else {
                targetFile.copyTo(bakFile, overwrite = true)
                val copiedOk = bakFile.exists() && bakFile.isFile && bakFile.length() == origSize
                if (copiedOk && !origExcluded && origMtime > 0L) {
                    val mtimePreserved = applyLastModified(bakFile, origMtime) &&
                        bakFile.lastModified() == origMtime
                    if (mtimePreserved) {
                        val provenanceWritten = writeSidecarAtomically(
                            provenanceFile,
                            "$origMtime:$origSize"
                        )
                        if (!provenanceWritten && provenanceFile.exists()) {
                            provenanceFile.delete()
                        }
                    } else if (provenanceFile.exists()) {
                        provenanceFile.delete()
                    }
                }
                copiedOk
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create backup copy: ${e.message}")
            if (provenanceFile.exists()) provenanceFile.delete()
            false
        }
        if (!backupOk && provenanceFile.exists()) {
            provenanceFile.delete()
        }
        return backupOk
    }

    /**
     * Atomically write a byte array to targetFile with durability and previous-good backup (.bak).
     * When [expectedPriorSizes] is set and the existing [targetFile] has none of those sizes (e.g.
     * a truncated canonical file left beside a valid `.bak`), rotation is skipped so the existing
     * valid `.bak` is never overwritten by corrupt bytes. An empty set never rotates.
     */
    fun writeBytes(
        targetFile: File,
        bytes: ByteArray,
        expectedPriorSizes: Set<Long>? = null
    ): Boolean {
        if (bytes.isEmpty()) {
            Log.e(TAG, "Refusing to write 0-byte file to ${targetFile.absolutePath}")
            return false
        }

        val parent = targetFile.parentFile ?: return false
        if (refusesLinks(targetFile)) return false
        if (!parent.exists() && !parent.mkdirs()) {
            Log.e(TAG, "Failed to create directory: ${parent.absolutePath}")
            return false
        }

        var tmpFile: File? = null
        val bakFile = File(parent, "${targetFile.name}.bak")
        val expectedSize = bytes.size.toLong()

        try {
            deleteLeftoverTemps(targetFile)
            tmpFile = createStagedFile(targetFile)
            // 1. Write complete new file to temp
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                val hook = syncHook
                if (hook != null) {
                    hook(fos)
                } else {
                    fos.fd.sync()
                }
            }

            // 2. Verify temp file bytes
            if (tmpFile.length() != expectedSize) {
                Log.e(TAG, "Temp write verification failed for ${tmpFile.name}: expected $expectedSize, got ${tmpFile.length()}")
                tmpFile.delete()
                return false
            }

            // 3. Retain/rotate previous canonical file as .bak (FAIL CLOSED if backup cannot be created).
            // Never rotate a truncated/wrong-size canonical file over an existing valid .bak.
            val priorValidForBackup = expectedPriorSizes == null || targetFile.length() in expectedPriorSizes
            if (targetFile.exists() && targetFile.length() > 0L && priorValidForBackup) {
                if (!rotateBackup(targetFile, bakFile)) {
                    Log.e(TAG, "Aborting atomic write: failed to create verified previous-good backup")
                    tmpFile.delete()
                    return false
                }
            }

            // 4. Atomically replace canonical
            val moved = moveFileAtomically(tmpFile, targetFile)

            // 5. Verify final file exists and has expected size
            if (moved && targetFile.exists() && targetFile.length() == expectedSize) {
                clearAutoLoadExcluded(targetFile)
                return true
            }

            // If replacement failed, attempt recovery from backup
            Log.e(TAG, "Final verification failed for ${targetFile.absolutePath}")
            if (bakFile.exists() && (!targetFile.exists() || targetFile.length() == 0L)) {
                restoreBackup(targetFile)
            }
            return false
        } catch (e: Exception) {
            Log.e(TAG, "Exception during atomic write to ${targetFile.absolutePath}: ${e.message}", e)
            tmpFile?.delete()
            return false
        }
    }

    /**
     * Copy and fsync staging, replace the target, then sync its parent before reporting success.
     * A failed directory sync may leave the target replaced. [modifiedTime] orders new live saves
     * and resume barriers before fsync, without restamping imported files.
     * When [markAutoLoadExcluded] is true (e.g. migrating an already excluded state), writes
     * `<target>.no_autoload` durably before committing [targetFile] and preserves it after commit.
     * When [expectedPriorSizes] is set and the existing [targetFile] has none of those sizes (e.g.
     * a truncated canonical file left beside a valid `.bak`), rotation is skipped so the existing
     * valid `.bak` is never overwritten by corrupt bytes. An empty set never rotates.
     * A [stagingFile] that is a link, or lies in a linked folder, is refused: its content would
     * otherwise become a regular file that no later link check can tell apart.
     */
    fun copyFromStaging(
        stagingFile: File,
        targetFile: File,
        markAutoLoadExcluded: Boolean = false,
        expectedPriorSizes: Set<Long>? = null,
        preserveSourceTimestampForAutoLoad: Boolean = false,
        preserveSourceTimestamp: Boolean = false,
        modifiedTime: Long? = null
    ): Boolean {
        if (isReachedThroughLink(stagingFile)) {
            Log.e(TAG, "Refusing to copy ${stagingFile.name}: it is reached through a symbolic link")
            return false
        }
        if (!stagingFile.exists() || stagingFile.length() == 0L) {
            Log.e(TAG, "Staging file missing or empty: ${stagingFile.absolutePath}")
            return false
        }

        val parent = targetFile.parentFile ?: return false
        if (refusesLinks(targetFile)) return false
        if (!parent.exists() && !parent.mkdirs()) {
            Log.e(TAG, "Failed to create directory: ${parent.absolutePath}")
            return false
        }

        val expectedSize = stagingFile.length()
        val sourceMtime = stagingFile.lastModified()

        var tmpFile: File? = null
        val bakFile = File(parent, "${targetFile.name}.bak")

        try {
            deleteLeftoverTemps(targetFile)
            tmpFile = createStagedFile(targetFile)
            // 1-2. Copy staging to temp file with fsync, and verify it
            val timestamp = if (preserveSourceTimestamp) sourceMtime else modifiedTime
            if (!copyToStaged(stagingFile, tmpFile, expectedSize, timestamp)) {
                tmpFile.delete()
                return false
            }

            // 3. Retain/rotate previous canonical file as .bak (FAIL CLOSED if backup cannot be created).
            // Never rotate a truncated/wrong-size canonical file over an existing valid .bak.
            val priorValidForBackup = expectedPriorSizes == null || targetFile.length() in expectedPriorSizes
            if (targetFile.exists() && targetFile.length() > 0L && priorValidForBackup) {
                if (!rotateBackup(targetFile, bakFile)) {
                    Log.e(TAG, "Aborting atomic staging copy: failed to create verified previous-good backup")
                    tmpFile.delete()
                    return false
                }
            }

            // 3b. If preserving explicit-only exclusion or verifying source timestamp provenance,
            // persist the exclusion marker BEFORE publishing targetFile so there is zero window
            // where an unverified migrated state appears eligible for automatic boot loading.
            val guardWithExclusion = markAutoLoadExcluded || preserveSourceTimestampForAutoLoad
            if (guardWithExclusion && !writeSidecarAtomically(autoLoadExcludedFile(targetFile), "excluded\n")) {
                Log.e(TAG, "Aborting atomic staging copy: failed to persist auto-load exclusion marker for ${targetFile.name}")
                tmpFile.delete()
                return false
            }

            // A fallback move could remove the previous barrier before its replacement is in place.
            val moved = if (targetFile.name == SaveStateFiles.RESUME_BARRIER) {
                moveAtomicallyOrThrow(tmpFile, targetFile)
                true
            } else {
                moveFileAtomically(tmpFile, targetFile)
            }

            // 5. Verify final file
            if (moved && targetFile.exists() && targetFile.length() == expectedSize) {
                if (markAutoLoadExcluded) {
                    // Explicit-only status must stay durably excluded.
                } else if (preserveSourceTimestampForAutoLoad) {
                    val timestampPreserved = sourceMtime > 0L &&
                        applyLastModified(targetFile, sourceMtime) &&
                        targetFile.lastModified() == sourceMtime
                    if (timestampPreserved) {
                        clearAutoLoadExcluded(targetFile)
                    }
                } else {
                    clearAutoLoadExcluded(targetFile)
                }
                syncDirectory(parent)
                return true
            }

            Log.e(TAG, "Final verification failed for ${targetFile.absolutePath}")
            if (bakFile.exists() && (!targetFile.exists() || targetFile.length() == 0L)) {
                restoreBackup(targetFile)
            }
            return false
        } catch (e: Exception) {
            Log.e(TAG, "Exception during atomic copy to ${targetFile.absolutePath}: ${e.message}", e)
            tmpFile?.delete()
            return false
        }
    }

    /**
     * Restore canonical targetFile from its .bak sibling, preserving the backup's verified
     * original modification timestamp so recovered backups never masquerade as fresher than
     * newer saves.
     *
     * The backup is copied to a synced, size-checked temp file and then moved into place, so an
     * interrupted restore never leaves a partial `targetFile`: a save cut off before its clock has
     * the size of a valid save without one, and would pass for it. Only an atomic move will do: when
     * there is none, the restore fails and both the target and its backup stay as they were.
     *
     * Writes a durable `<target>.no_autoload` exclusion sidecar BEFORE publishing any `.bak` bytes
     * as `targetFile`, and removes it ONLY after verifying both backup provenance (`.bak.mtime`)
     * and the restored file's exact original timestamp. Any backup with unknown provenance (such
     * as pre-fix backups or failed rotation timestamps) or failed restore timestamp preservation
     * stays durably excluded from automatic boot loading across all callers and reopens, while
     * remaining available for explicit user restoration.
     */
    fun restoreBackupDetailed(targetFile: File): RecoveryOutcome {
        if (refusesLinks(targetFile)) return RecoveryOutcome.UNAVAILABLE
        val bakFile = File(targetFile.parentFile, "${targetFile.name}.bak")
        if (!bakFile.exists() || !bakFile.isFile || bakFile.length() == 0L) {
            return RecoveryOutcome.UNAVAILABLE
        }
        val expectedSize = bakFile.length()
        val verifiedOriginalMtime = readVerifiedBackupMtime(targetFile, bakFile, expectedSize)

        val excludeFile = autoLoadExcludedFile(targetFile)
        if (!writeSidecarAtomically(excludeFile, "1")) {
            Log.e(TAG, "Aborting backup restore for ${targetFile.name}: could not write durable auto-load exclusion marker")
            return RecoveryOutcome.UNAVAILABLE
        }

        beforeRestoreCopyHook?.invoke(targetFile)

        var tmpFile: File? = null
        return try {
            tmpFile = createStagedFile(targetFile)
            if (!copyToStaged(bakFile, tmpFile, expectedSize)) {
                tmpFile.delete()
                return RecoveryOutcome.UNAVAILABLE
            }
            moveAtomicallyOrThrow(tmpFile, targetFile)
            if (targetFile.length() != expectedSize) return RecoveryOutcome.UNAVAILABLE
            val timestampPreserved = if (verifiedOriginalMtime != null) {
                applyLastModified(targetFile, verifiedOriginalMtime) &&
                    targetFile.lastModified() == verifiedOriginalMtime
            } else {
                false
            }
            if (timestampPreserved) {
                if (clearAutoLoadExcluded(targetFile)) {
                    RecoveryOutcome.RESTORED_WITH_ORIGINAL_TIMESTAMP
                } else {
                    Log.w(TAG, "Restored ${targetFile.name} with verified timestamp but could not clear auto-load exclusion marker")
                    RecoveryOutcome.RESTORED_WITHOUT_ORIGINAL_TIMESTAMP
                }
            } else {
                Log.w(TAG, "Restored ${targetFile.name} from .bak without verified original timestamp; keeping durable auto-load exclusion")
                RecoveryOutcome.RESTORED_WITHOUT_ORIGINAL_TIMESTAMP
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to restore backup for ${targetFile.name}: ${e.message}")
            tmpFile?.delete()
            RecoveryOutcome.UNAVAILABLE
        }
    }

    /**
     * Restore canonical targetFile from its .bak sibling.
     */
    fun restoreBackup(targetFile: File): Boolean =
        restoreBackupDetailed(targetFile) != RecoveryOutcome.UNAVAILABLE

    /**
     * Detects interrupted .tmp / .bak states and recovers the last known valid canonical file,
     * reporting whether the target was already valid or restored from `.bak` with/without
     * establishing the backup's original modification timestamp.
     */
    fun recoverInterruptedDetailed(targetFile: File, expectedSize: Long? = null): RecoveryOutcome =
        recoverInterruptedDetailed(targetFile, setOfNotNull(expectedSize?.takeIf { it > 0L }))

    /**
     * [recoverInterruptedDetailed] for a file with several valid sizes: a target of any of
     * [validSizes] is kept, and only a `.bak` of one of them is restored. Empty means unknown.
     * Nothing is read, restored or cleaned up through a symbolic link: that is [RecoveryOutcome.UNAVAILABLE].
     */
    fun recoverInterruptedDetailed(targetFile: File, validSizes: Set<Long>): RecoveryOutcome {
        val parent = targetFile.parentFile ?: return RecoveryOutcome.UNAVAILABLE
        if (refusesLinks(targetFile)) return RecoveryOutcome.UNAVAILABLE
        val bakFile = File(parent, "${targetFile.name}.bak")

        if (validSizes.isNotEmpty()) {
            val isTargetInvalid = !targetFile.exists() || targetFile.length() !in validSizes
            if (isTargetInvalid) {
                if (bakFile.exists() && bakFile.isFile && bakFile.length() in validSizes) {
                    Log.w(TAG, "Interrupted write detected for ${targetFile.name} (expected $validSizes bytes, target has ${if (targetFile.exists()) targetFile.length() else -1}). Restoring from .bak")
                    val outcome = restoreBackupDetailed(targetFile)
                    deleteLeftoverTemps(targetFile)
                    return outcome
                }
                return RecoveryOutcome.UNAVAILABLE
            }

            // Target exists and has a valid size
            deleteLeftoverTemps(targetFile)
            return RecoveryOutcome.TARGET_VALID
        }

        // Expected size not known: conservative fallback
        // Case 1: Target file is missing or empty, but valid .bak exists -> restore from .bak
        if (!targetFile.exists() || targetFile.length() == 0L) {
            if (bakFile.exists() && bakFile.isFile && bakFile.length() > 0L) {
                Log.w(TAG, "Interrupted write detected for ${targetFile.name}. Restoring from .bak (${bakFile.length()} bytes)")
                val outcome = restoreBackupDetailed(targetFile)
                deleteLeftoverTemps(targetFile)
                return outcome
            }
        }

        // Case 2: Target file is valid, clean up any lingering .tmp file
        if (targetFile.exists() && targetFile.length() > 0L) {
            deleteLeftoverTemps(targetFile)
            return RecoveryOutcome.TARGET_VALID
        }

        return RecoveryOutcome.UNAVAILABLE
    }

    /**
     * Detects interrupted .tmp / .bak states and recovers the last known valid canonical file.
     * When expectedSize is provided, treats truncated or mismatched canonical files as invalid
     * and recovers from a matching .bak file.
     * Guaranteed to never silently discard a recoverable .bak file.
     */
    fun recoverInterrupted(targetFile: File, expectedSize: Long? = null): Boolean =
        recoverInterruptedDetailed(targetFile, expectedSize) != RecoveryOutcome.UNAVAILABLE

    fun recoverInterrupted(targetFile: File, validSizes: Set<Long>): Boolean =
        recoverInterruptedDetailed(targetFile, validSizes) != RecoveryOutcome.UNAVAILABLE
}
