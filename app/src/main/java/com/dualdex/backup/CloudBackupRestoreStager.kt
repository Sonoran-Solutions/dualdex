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
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/**
 * What importing the staged data would do. [rejection] is set when a whole staged set is unusable;
 * [unusableFiles] counts files kept only as evidence, which no import step can apply.
 */
data class CloudRestorePlan(
    val manifestSha256: String?,
    val items: List<Item>,
    val rejection: String? = null,
    val unusableFiles: Int = 0
) {
    enum class Kind { SAVES, NUZLOCKE }

    /** Only the cloud snapshot has a manifest; device-transfer files arrive one by one without digests. */
    enum class Source { CLOUD_SNAPSHOT, DEVICE_TRANSFER }
    enum class Classification { SAFE_TO_IMPORT_NEW, CONFLICT_LOCAL_EXISTS, REJECTED_INVALID }

    /** One ROM's saves (battery, metadata, states) or its Nuzlocke run; decided as a unit. */
    data class Item(
        val romSha256: String,
        val kind: Kind,
        val classification: Classification,
        val displayName: String?,
        val entries: List<CloudBackupSnapshotCodec.Entry>,
        val source: Source = Source.CLOUD_SNAPSHOT
    ) {
        val unit: UnitKey get() = UnitKey(kind, romSha256)
    }

    /** What a user decides about: one ROM's saves or its Nuzlocke run. */
    data class UnitKey(val kind: Kind, val romSha256: String)
}

/**
 * Quarantine for restored data. Receiving and planning never touch live saves; only
 * [applyNonConflicting] and [replaceConflicts] do, after re-verifying the staged data.
 *
 * Callers of the apply methods pass the loaded ROM's hash, because a running core would later
 * flush its own SRAM over an import, and must first check `SettingsManager.isSchemaReadOnly`.
 * The app goes through [CloudBackupRestoreCoordinator], which does both.
 */
class CloudBackupRestoreStager(
    private val filesDir: File,
    private val now: () -> Long = System::currentTimeMillis
) {
    enum class ApplyResult { APPLIED, DEFERRED_ROM_ACTIVE, NOT_APPLICABLE, FAILED }

    private val staging = File(filesDir, STAGING_DIR)
    private val incoming = File(staging, "incoming.zip")
    private val pending = File(staging, "pending.zip")
    private val rejected = File(staging, "rejected.zip")
    private val resolved = File(staging, "resolved.txt")
    private val deviceTree = File(staging, "device_tree")

    /** Always consumes [size] bytes. Returns false, leaving nothing behind, if they could not be staged. */
    fun receiveSnapshot(input: InputStream, size: Long): Boolean =
        receive(input, size, incoming, 1..CloudBackupSnapshotCodec.MAX_ARCHIVE_BYTES)

    /** Keeps a restored device-transfer file whose live counterpart already exists. */
    fun quarantineDeviceFile(relativePath: String, input: InputStream, size: Long, modifiedAtMillis: Long = 0): Boolean {
        val target = File(deviceTree, relativePath)
        return receive(input, size, target, 0..Long.MAX_VALUE).also { kept ->
            // Resume order is decided by file times, so an import must not see the time of the restore.
            if (kept && modifiedAtMillis > 0) target.setLastModified(modifiedAtMillis)
        }
    }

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

    /** Re-verifies everything staged and compares it with live data. Read-only. */
    fun plan(): CloudRestorePlan = synchronized(SaveStateManager.globalSaveLock) {
        val snapshot = planSnapshot()
        val setAside = if (Files.exists(rejected.toPath(), LinkOption.NOFOLLOW_LINKS)) 1 else 0
        try {
            val (entries, unusable) = deviceEntries()
            snapshot.copy(
                items = snapshot.items + planUnits(entries, CloudRestorePlan.Source.DEVICE_TRANSFER),
                unusableFiles = unusable + setAside
            )
        } catch (e: IOException) {
            snapshot.copy(rejection = snapshot.rejection ?: e.message, unusableFiles = setAside)
        }
    }

    private fun planSnapshot(): CloudRestorePlan = try {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, pending)
        if (!Files.exists(pending.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            CloudRestorePlan(null, emptyList())
        } else {
            val manifest = CloudBackupSnapshotCodec.verify(pending)
            val done = resolvedUnits(manifest.sha256)
            // The assignment file is keyed by the old device's absolute paths: kept as evidence, never imported.
            val entries = manifest.entries.filter { it.pathClass.category != Category.LEGACY_ASSIGNMENTS }
            CloudRestorePlan(
                manifest.sha256,
                planUnits(entries, CloudRestorePlan.Source.CLOUD_SNAPSHOT).filter { unitId(it.unit) !in done }
            )
        }
    } catch (e: IOException) {
        CloudRestorePlan(null, emptyList(), e.message)
    }

    private fun planUnits(
        entries: List<CloudBackupSnapshotCodec.Entry>,
        source: CloudRestorePlan.Source
    ): List<CloudRestorePlan.Item> = entries.groupBy { entry ->
        val kind = if (entry.pathClass.category == Category.NUZLOCKE) CloudRestorePlan.Kind.NUZLOCKE
        else CloudRestorePlan.Kind.SAVES
        CloudRestorePlan.UnitKey(kind, entry.pathClass.romSha256.orEmpty())
    }.map { (unit, unitEntries) -> planUnit(unit, unitEntries, source) }

    /** Importable device-transfer files, hashed now, and the number of files that cannot be imported. */
    private fun deviceEntries(): Pair<List<CloudBackupSnapshotCodec.Entry>, Int> {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, deviceTree)
        if (!Files.exists(deviceTree.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList<CloudBackupSnapshotCodec.Entry>() to 0
        val files = try {
            Files.walk(deviceTree.toPath()).use { walk ->
                walk.iterator().asSequence().filter { !Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.map { it.toFile() }.toList()
            }
        } catch (_: UncheckedIOException) {
            throw IOException("Unreadable restore staging")
        }
        val entries = files.sorted().mapNotNull { file ->
            CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, file)
            val path = file.relativeTo(deviceTree).path
            val category = QuotaBackupSelection.classify(path)?.category
            if (category == null || category == Category.LEGACY_ASSIGNMENTS || file.length() !in 1..category.maxEntryBytes) {
                null
            } else {
                val bytes = file.readBytes()
                CloudBackupSnapshotCodec.Entry(
                    path, bytes.size.toLong(), CloudBackupSnapshotCodec.sha256(bytes), file.lastModified().coerceAtLeast(1)
                )
            }
        }
        return entries to files.size - entries.size
    }

    /** Reads one staged entry, re-checking its digest. */
    private fun readStaged(source: CloudRestorePlan.Source, entry: CloudBackupSnapshotCodec.Entry): ByteArray {
        if (source == CloudRestorePlan.Source.CLOUD_SNAPSHOT) return CloudBackupSnapshotCodec.readEntry(pending, entry)
        val file = File(deviceTree, entry.relativePath)
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, file)
        return file.readBytes().also {
            if (CloudBackupSnapshotCodec.sha256(it) != entry.sha256) throw IOException("Staged file changed")
        }
    }

    /**
     * Imports every unit with no live counterpart. Conflicts and rejected units are left alone.
     * [snapshotOnly] skips device-transfer files, which have no manifest to verify against.
     */
    fun applyNonConflicting(
        activeRomSha256: String?,
        snapshotOnly: Boolean = false
    ): Map<CloudRestorePlan.Item, ApplyResult> = applyUnits(replace = false, activeRomSha256) {
        it.classification == CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW &&
            !(snapshotOnly && it.source == CloudRestorePlan.Source.DEVICE_TRANSFER)
    }

    /**
     * Replaces local data for the conflicts in [units], which the user must have confirmed. Swaps
     * the battery save (the local one stays in `battery.sav.bak`) or Nuzlocke run (`.json.bak`) and
     * never overwrites a local state; a resume barrier then stops older local states from rolling
     * the restored save back at boot.
     */
    fun replaceConflicts(
        units: Set<CloudRestorePlan.UnitKey>,
        activeRomSha256: String?
    ): Map<CloudRestorePlan.Item, ApplyResult> =
        applyUnits(replace = true, activeRomSha256) {
            it.classification == CloudRestorePlan.Classification.CONFLICT_LOCAL_EXISTS && it.unit in units
        }

    /** At most one staged copy per unit is applied, so a second one cannot push the local save out of `.bak`. */
    private fun applyUnits(
        replace: Boolean,
        activeRomSha256: String?,
        eligible: (CloudRestorePlan.Item) -> Boolean
    ): Map<CloudRestorePlan.Item, ApplyResult> = synchronized(SaveStateManager.globalSaveLock) {
        val plan = plan()
        val taken = hashSetOf<CloudRestorePlan.UnitKey>()
        val results = plan.items.associateWith { item ->
            when {
                !eligible(item) || !taken.add(item.unit) -> ApplyResult.NOT_APPLICABLE
                else -> importUnit(item, replace, activeRomSha256)
            }
        }
        try {
            finishUnits(plan, results.filterValues { it == ApplyResult.APPLIED }.keys)
        } catch (_: IOException) {
            // The imports stand. Units not recorded as finished show up again as conflicts.
        }
        results
    }

    /** Deletes everything staged, without following links. False if something could not be deleted. */
    fun discard(): Boolean = synchronized(SaveStateManager.globalSaveLock) {
        try {
            CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, staging)
            if (Files.exists(staging.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                Files.walk(staging.toPath()).use { walk -> walk.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
            }
            true
        } catch (_: IOException) {
            false
        } catch (_: UncheckedIOException) {
            false
        }
    }

    /**
     * Staged saves with no live counterpart. The next cloud snapshot replaces the one they came
     * from, so it must carry them until they are imported.
     */
    internal fun carryForwardSources(): List<CloudBackupSnapshotCodec.Source> = plan().items
        .filter { it.classification == CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW }
        .flatMap { item ->
            item.entries.map { entry ->
                CloudBackupSnapshotCodec.Source(entry.relativePath, entry.sizeBytes, entry.modifiedAtMillis) {
                    readStaged(item.source, entry)
                }
            }
        }

    private fun planUnit(
        unit: CloudRestorePlan.UnitKey,
        entries: List<CloudBackupSnapshotCodec.Entry>,
        source: CloudRestorePlan.Source
    ): CloudRestorePlan.Item {
        val (kind, rom) = unit
        var displayName: String? = null
        val valid = entries.all { entry ->
            val bytes = readStaged(source, entry)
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
        return CloudRestorePlan.Item(rom, kind, classification, displayName, entries, source)
    }

    /** Battery first: if anything after it fails, the essential save is in place and the unit stays pending. */
    private fun importUnit(item: CloudRestorePlan.Item, replace: Boolean, activeRomSha256: String?): ApplyResult {
        if (item.romSha256.equals(activeRomSha256, ignoreCase = true)) return ApplyResult.DEFERRED_ROM_ACTIVE
        val work = File(staging, "import.tmp")
        var applied = false
        return try {
            for (entry in item.entries.sortedBy { it.pathClass.category.ordinal }) {
                val category = entry.pathClass.category
                val target = File(filesDir, entry.relativePath)
                requireSafeTarget(target)
                if (target.exists()) {
                    // The local identity record stays; it does not make the ROM's saves a conflict either.
                    if (category == Category.SAVE_METADATA) continue
                    if (!replace) throw IOException("Import target appeared")
                    if (category == Category.STATE) continue
                }
                val bytes = readStaged(item.source, entry)
                // Retrying a half-finished replace must not rotate the restored bytes over the local `.bak`.
                if (!(target.isFile && target.readBytes().contentEquals(bytes))) {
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
                }
                applied = applied || category != Category.SAVE_METADATA
                if (replace && category == Category.CANONICAL_BATTERY) {
                    val barrier = File(target.parentFile, SaveStateFiles.RESUME_BARRIER)
                    requireSafeTarget(barrier)
                    if (!AtomicSaveFile.writeBytes(barrier, now().toString().toByteArray())) {
                        throw IOException("Resume barrier could not be written")
                    }
                }
            }
            // Nothing but colliding states: applying it would only drop the staged copy.
            if (applied) ApplyResult.APPLIED else ApplyResult.NOT_APPLICABLE
        } catch (_: IOException) {
            ApplyResult.FAILED
        } finally {
            work.delete()
        }
    }

    /**
     * Records finished units, and drops the snapshot once nothing in it is left to decide. If only
     * invalid units remain, it is set aside as `rejected.zip` instead of being deleted.
     */
    private fun finishUnits(plan: CloudRestorePlan, finished: Set<CloudRestorePlan.Item>) {
        val (fromSnapshot, fromDevice) = finished.partition { it.source == CloudRestorePlan.Source.CLOUD_SNAPSHOT }
        for (file in fromDevice.flatMap { it.entries }.map { File(deviceTree, it.relativePath) }) {
            Files.deleteIfExists(file.toPath())
            // Prunes directories this emptied; delete() refuses the first one that still holds a file.
            generateSequence(file.parentFile) { it.parentFile }.takeWhile { it != staging }.all { it.delete() }
        }
        val manifest = plan.manifestSha256
        if (manifest != null) {
            val open = plan.items.filter { it.source == CloudRestorePlan.Source.CLOUD_SNAPSHOT && it !in finished }
            if (open.all { it.classification == CloudRestorePlan.Classification.REJECTED_INVALID }) {
                if (open.isEmpty()) Files.deleteIfExists(pending.toPath()) else move(pending, rejected)
                resolved.delete()
            } else if (fromSnapshot.isNotEmpty()) {
                recordResolved(manifest, resolvedUnits(manifest) + fromSnapshot.map { unitId(it.unit) })
            }
        }
        staging.delete() // Only succeeds when empty.
    }

    private fun recordResolved(manifest: String, done: Set<String>) {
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

    private fun unitId(unit: CloudRestorePlan.UnitKey) = "${unit.kind} ${unit.romSha256}"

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
