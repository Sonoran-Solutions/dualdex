package com.dualdex.backup

import com.dualdex.backup.QuotaBackupSelection.Category
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.RomSaveMetadata
import com.dualdex.emulator.storage.SaveStateFiles
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** What importing the staged snapshot would do. [rejection] is set when the whole snapshot is unusable. */
data class CloudRestorePlan(
    val manifestSha256: String?,
    val items: List<Item>,
    val rejection: String? = null
) {
    enum class Kind { SAVES, NUZLOCKE }
    enum class Classification { SAFE_TO_IMPORT_NEW, CONFLICT_LOCAL_EXISTS, REJECTED_INVALID }

    /** One ROM's saves (battery, metadata, states) or its Nuzlocke run; decided as a unit. */
    data class Item(
        val romSha256: String,
        val kind: Kind,
        val classification: Classification,
        val displayName: String?,
        val entries: List<CloudBackupSnapshotCodec.Entry>
    )
}

/**
 * Quarantine for restored data. Receiving and planning never touch live saves; only
 * [applyNonConflicting] and [resolveConflict] do, after re-verifying the whole snapshot.
 *
 * Callers of the apply methods pass the loaded ROM's hash, because a running core would later
 * flush its own SRAM over an import, and must first check `SettingsManager.isSchemaReadOnly`.
 */
class CloudBackupRestoreStager(
    private val filesDir: File,
    private val now: () -> Long = System::currentTimeMillis
) {
    enum class Resolution { KEEP_LOCAL, REPLACE_WITH_RESTORED }
    enum class ApplyResult { APPLIED, DEFERRED_ROM_ACTIVE, NOT_APPLICABLE, FAILED }

    private val staging = File(filesDir, STAGING_DIR)
    private val incoming = File(staging, "incoming.zip")
    private val pending = File(staging, "pending.zip")
    private val rejected = File(staging, "rejected.zip")
    private val resolved = File(staging, "resolved.txt")

    /** Always consumes [size] bytes. Returns false, leaving nothing behind, if they could not be staged. */
    fun receiveSnapshot(input: InputStream, size: Long): Boolean =
        receive(input, size, incoming, 1..CloudBackupSnapshotCodec.MAX_ARCHIVE_BYTES)

    /** Keeps a restored device-transfer file whose live counterpart already exists. */
    fun quarantineDeviceFile(relativePath: String, input: InputStream, size: Long): Boolean =
        receive(input, size, File(staging, "device_tree/$relativePath"), 0..Long.MAX_VALUE)

    /**
     * Verifies a received snapshot and promotes it to pending. A bad one is set aside as
     * `rejected.zip` and any earlier pending snapshot is kept.
     */
    fun finishRestore(): CloudRestorePlan {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, incoming)
        try {
            CloudBackupSnapshotCodec.verify(incoming)
        } catch (e: CloudBackupSnapshotCodec.InvalidSnapshotException) {
            if (Files.exists(incoming.toPath(), LinkOption.NOFOLLOW_LINKS)) move(incoming, rejected)
            return CloudRestorePlan(null, emptyList(), e.message)
        }
        resolved.delete()
        move(incoming, pending)
        return plan()
    }

    /** Re-verifies the pending snapshot and compares it with live data. Read-only. */
    fun plan(): CloudRestorePlan = synchronized(SaveStateManager.globalSaveLock) {
        try {
            CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, pending)
            if (!Files.exists(pending.toPath(), LinkOption.NOFOLLOW_LINKS)) return CloudRestorePlan(null, emptyList())
            val manifest = CloudBackupSnapshotCodec.verify(pending)
            val done = resolvedUnits(manifest.sha256)
            val items = manifest.entries
                // The assignment file is keyed by the old device's absolute paths: kept as evidence, never imported.
                .filter { it.pathClass.category != Category.LEGACY_ASSIGNMENTS }
                .groupBy { entry ->
                    val kind = if (entry.pathClass.category == Category.NUZLOCKE) CloudRestorePlan.Kind.NUZLOCKE
                    else CloudRestorePlan.Kind.SAVES
                    kind to entry.pathClass.romSha256.orEmpty()
                }
                .filterKeys { (kind, rom) -> unitId(kind, rom) !in done }
                .map { (unit, entries) -> planUnit(unit.first, unit.second, entries) }
            CloudRestorePlan(manifest.sha256, items)
        } catch (e: IOException) {
            CloudRestorePlan(null, emptyList(), e.message)
        }
    }

    /** Imports every unit with no live counterpart. Conflicts and rejected units are left staged. */
    fun applyNonConflicting(activeRomSha256: String?): Map<CloudRestorePlan.Item, ApplyResult> =
        synchronized(SaveStateManager.globalSaveLock) {
            val plan = plan()
            val results = plan.items.associateWith { item ->
                if (item.classification != CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW) ApplyResult.NOT_APPLICABLE
                else importUnit(item, replace = false, activeRomSha256)
            }
            finishUnits(plan, results.filterValues { it == ApplyResult.APPLIED }.keys)
            results
        }

    /**
     * Applies the user's choice for one conflict. Replacing swaps the battery save (the local one
     * stays in `battery.sav.bak`) or Nuzlocke run and never overwrites a local state; a resume
     * barrier then stops older local states from rolling the restored save back at boot.
     */
    fun resolveConflict(
        romSha256: String,
        kind: CloudRestorePlan.Kind,
        resolution: Resolution,
        activeRomSha256: String?
    ): ApplyResult = synchronized(SaveStateManager.globalSaveLock) {
        val plan = plan()
        val item = plan.items.singleOrNull {
            it.romSha256 == romSha256 && it.kind == kind &&
                it.classification == CloudRestorePlan.Classification.CONFLICT_LOCAL_EXISTS
        } ?: return ApplyResult.NOT_APPLICABLE
        val result = if (resolution == Resolution.KEEP_LOCAL) ApplyResult.APPLIED
        else importUnit(item, replace = true, activeRomSha256)
        if (result == ApplyResult.APPLIED) finishUnits(plan, setOf(item))
        result
    }

    /**
     * Staged saves with no live counterpart. The next cloud snapshot replaces the one they came
     * from, so it must carry them until they are imported.
     */
    internal fun carryForwardSources(): List<CloudBackupSnapshotCodec.Source> = plan().items
        .filter { it.classification == CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW }
        .flatMap { it.entries }
        .map { entry ->
            CloudBackupSnapshotCodec.Source(entry.relativePath, entry.sizeBytes, entry.modifiedAtMillis) {
                CloudBackupSnapshotCodec.readEntry(pending, entry)
            }
        }

    private fun planUnit(
        kind: CloudRestorePlan.Kind,
        rom: String,
        entries: List<CloudBackupSnapshotCodec.Entry>
    ): CloudRestorePlan.Item {
        var displayName: String? = null
        val valid = entries.all { entry ->
            val bytes = CloudBackupSnapshotCodec.readEntry(pending, entry)
            if (entry.pathClass.category == Category.SAVE_METADATA) {
                displayName = RomSaveMetadata.fromJson(String(bytes, Charsets.UTF_8))?.displayName?.take(MAX_NAME_CHARS)
            }
            CloudBackupSnapshotCodec.isContentValid(entry.relativePath, bytes) &&
                runCatching { requireSafeTarget(File(filesDir, entry.relativePath)) }.isSuccess
        }
        val hasLocal = when (kind) {
            CloudRestorePlan.Kind.SAVES -> hasLiveFiles(File(filesDir, "saves_v2/$rom"))
            CloudRestorePlan.Kind.NUZLOCKE ->
                Files.exists(File(filesDir, "nuzlocke/$rom.json").toPath(), LinkOption.NOFOLLOW_LINKS)
        }
        val classification = when {
            !valid -> CloudRestorePlan.Classification.REJECTED_INVALID
            hasLocal -> CloudRestorePlan.Classification.CONFLICT_LOCAL_EXISTS
            else -> CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW
        }
        return CloudRestorePlan.Item(rom, kind, classification, displayName, entries)
    }

    /** Battery first: if anything after it fails, the essential save is in place and the unit stays pending. */
    private fun importUnit(item: CloudRestorePlan.Item, replace: Boolean, activeRomSha256: String?): ApplyResult {
        if (item.romSha256.equals(activeRomSha256, ignoreCase = true)) return ApplyResult.DEFERRED_ROM_ACTIVE
        val work = File(staging, "import.tmp")
        return try {
            for (entry in item.entries.sortedBy { it.pathClass.category.ordinal }) {
                val category = entry.pathClass.category
                val target = File(filesDir, entry.relativePath)
                requireSafeTarget(target)
                val replaceable = category == Category.CANONICAL_BATTERY || category == Category.NUZLOCKE
                if (target.exists() && !(replace && replaceable)) {
                    if (replace) continue else throw IOException("Import target appeared")
                }
                val bytes = CloudBackupSnapshotCodec.readEntry(pending, entry)
                prepare(work)
                work.writeBytes(bytes)
                // A future timestamp would make every later local state look stale.
                work.setLastModified(minOf(entry.modifiedAtMillis, now()))
                val written = AtomicSaveFile.copyFromStaging(
                    stagingFile = work,
                    targetFile = target,
                    preserveSourceTimestampForAutoLoad = category == Category.STATE,
                    preserveSourceTimestamp = category == Category.CANONICAL_BATTERY
                )
                if (!written || !target.readBytes().contentEquals(bytes)) throw IOException("Import could not be verified")
                if (replace && category == Category.CANONICAL_BATTERY) {
                    val barrier = File(target.parentFile, SaveStateFiles.RESUME_BARRIER)
                    requireSafeTarget(barrier)
                    if (!AtomicSaveFile.writeBytes(barrier, now().toString().toByteArray())) {
                        throw IOException("Resume barrier could not be written")
                    }
                }
            }
            ApplyResult.APPLIED
        } catch (_: IOException) {
            ApplyResult.FAILED
        } finally {
            work.delete()
        }
    }

    /** Records finished units, and drops the snapshot once nothing in it is left to decide. */
    private fun finishUnits(plan: CloudRestorePlan, finished: Set<CloudRestorePlan.Item>) {
        val manifest = plan.manifestSha256 ?: return
        if (finished.isEmpty()) return
        if (finished.size == plan.items.size) {
            pending.delete()
            resolved.delete()
            return
        }
        val done = resolvedUnits(manifest) + finished.map { unitId(it.kind, it.romSha256) }
        val temp = File(staging, "resolved.tmp")
        prepare(temp)
        temp.writeText((listOf(manifest) + done.sorted()).joinToString("\n"))
        move(temp, resolved)
    }

    /** Bound to the manifest digest, so decisions about one snapshot never apply to another. */
    private fun resolvedUnits(manifestSha256: String): Set<String> {
        if (!Files.isRegularFile(resolved.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptySet()
        val lines = resolved.readLines()
        return if (lines.firstOrNull() == manifestSha256) lines.drop(1).toSet() else emptySet()
    }

    private fun unitId(kind: CloudRestorePlan.Kind, rom: String) = "$kind $rom"

    private fun requireSafeTarget(target: File) {
        for (suffix in listOf("", ".tmp", ".bak", ".bak.mtime", ".bak.mtime.tmp", ".no_autoload", ".no_autoload.tmp")) {
            CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, File(target.parentFile, target.name + suffix))
        }
    }

    private fun receive(input: InputStream, size: Long, target: File, allowed: LongRange): Boolean {
        val temp = File(target.parentFile, "${target.name}.part")
        var output: FileOutputStream? = null
        return try {
            if (size in allowed) {
                output = runCatching { prepare(temp); FileOutputStream(temp) }.getOrNull()
            }
            var complete = drain(input, size, output)
            if (output != null && complete) {
                complete = runCatching { output.fd.sync(); output.close(); move(temp, target) }.isSuccess
            }
            complete && output != null
        } finally {
            runCatching { output?.close() }
            runCatching { Files.deleteIfExists(temp.toPath()) }
        }
    }

    private fun prepare(file: File) {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, file)
        Files.createDirectories(file.parentFile!!.toPath())
    }

    private fun move(from: File, to: File) {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, to)
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        const val STAGING_DIR = "cloud_restore_staging"
        private const val MAX_NAME_CHARS = 160

        /** Anything besides DualDex's own metadata counts as live data for that ROM. */
        internal fun hasLiveFiles(romDir: File): Boolean {
            if (!Files.exists(romDir.toPath(), LinkOption.NOFOLLOW_LINKS)) return false
            val names = romDir.list() ?: return true
            return names.any { !it.startsWith(QuotaBackupSelection.METADATA_FILE) }
        }

        /**
         * Reads exactly [size] bytes, writing them to [output] when given. Reading continues after a
         * write error so the restore stream stays aligned for the next file.
         */
        internal fun drain(input: InputStream, size: Long, output: OutputStream?): Boolean {
            val buffer = ByteArray(16 * 1024)
            var sink = output
            var written = true
            var remaining = size
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) return false
                remaining -= read
                try {
                    sink?.write(buffer, 0, read)
                } catch (_: IOException) {
                    sink = null
                    written = false
                }
            }
            return written
        }
    }
}
