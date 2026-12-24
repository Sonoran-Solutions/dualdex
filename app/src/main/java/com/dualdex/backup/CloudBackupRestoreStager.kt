package com.dualdex.backup

import com.dualdex.backup.QuotaBackupSelection.Category
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.RomSaveMetadata
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.nuzlocke.NuzlockeWriteQueue
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.UncheckedIOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * What importing the staged data would do. [rejection] is set when a whole staged set is unusable;
 * [unusableFiles] counts files kept only as evidence, which no import step can apply.
 */
data class CloudRestorePlan(
    val manifestSha256: String?,
    val items: List<Item>,
    val rejection: String? = null,
    val unusableFiles: Int = 0,
    /** Identifies everything staged and the local saves next to it, as shown to the user before a discard. */
    val discardToken: String = ""
) {
    enum class Kind { SAVES, NUZLOCKE }

    /** Only the cloud snapshot has a manifest; device-transfer files arrive one by one without digests. */
    enum class Source { CLOUD_SNAPSHOT, DEVICE_TRANSFER }
    enum class Classification {
        SAFE_TO_IMPORT_NEW,
        CONFLICT_LOCAL_EXISTS,

        /** Only states, and every one of their slots holds a different local state, which is never overwritten. */
        BLOCKED_SLOTS_IN_USE,
        REJECTED_INVALID
    }

    /** One ROM's saves (battery, metadata, states) or its Nuzlocke run; decided as a unit. */
    data class Item(
        val romSha256: String,
        val kind: Kind,
        val classification: Classification,
        val displayName: String?,
        val entries: List<CloudBackupSnapshotCodec.Entry>,
        val source: Source = Source.CLOUD_SNAPSHOT,
        /** Digest of the staged entries and of the local files they would replace. */
        val fingerprint: String = ""
    ) {
        val unit: UnitKey get() = UnitKey(kind, romSha256)
        val reviewed: ReviewedUnit get() = ReviewedUnit(unit, source, fingerprint)
    }

    /** What a user decides about: one ROM's saves or its Nuzlocke run. */
    data class UnitKey(val kind: Kind, val romSha256: String)

    /**
     * One replacement as the user saw it. It stops matching once the staged copy or the local save
     * changes, so a confirmation can never be applied to something else.
     */
    data class ReviewedUnit(val unit: UnitKey, val source: Source, val fingerprint: String)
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
    /** APPLIED also covers a unit whose data turned out to be in place already. */
    enum class ApplyResult { APPLIED, DEFERRED_ROM_ACTIVE, NOT_APPLICABLE, FAILED }
    enum class DiscardResult { DISCARDED, STALE_REVIEW, FAILED }

    /** What the user confirmed is no longer what is there. Nothing was changed. */
    class StaleReviewException : IOException("Restore plan changed since it was reviewed")

    private val staging = File(filesDir, STAGING_DIR)
    private val incoming = File(staging, "incoming.zip")
    private val pending = File(staging, "pending.zip")
    private val rejected = File(staging, "rejected.zip")
    private val resolved = File(staging, "resolved.txt")
    private val deviceTree = File(staging, "device_tree")
    private val nuzlockeStore by lazy { NuzlockeStore(File(filesDir, "nuzlocke")) }

    /** The queue the running app writes Nuzlocke runs through; shared per directory. */
    private val nuzlockeQueue by lazy { NuzlockeWriteQueue.sharedFor(nuzlockeStore) }

    /**
     * Always consumes [size] bytes. Returns false, leaving nothing behind, if they could not be
     * staged. A snapshot left over from an earlier, interrupted restore is dropped first, so
     * [finishRestore] can only ever see the one received here.
     */
    fun receiveSnapshot(input: InputStream, size: Long): Boolean {
        val cleared = runCatching {
            CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, incoming)
            Files.deleteIfExists(incoming.toPath())
        }.isSuccess
        return receive(input, size, incoming, if (cleared) 1..CloudBackupSnapshotCodec.MAX_ARCHIVE_BYTES else LongRange.EMPTY)
    }

    /**
     * Keeps a restored device-transfer file whose live counterpart already exists. Fails rather
     * than keep it with the time of the restore, because file times decide resume order.
     */
    fun quarantineDeviceFile(relativePath: String, input: InputStream, size: Long, modifiedAtMillis: Long = 0): Boolean =
        receive(input, size, File(deviceTree, relativePath), 0..Long.MAX_VALUE, modifiedAtMillis)

    /**
     * Fully verifies a received snapshot, contents included, and only then promotes it to pending.
     * A bad one is set aside as `rejected.zip`, and the earlier pending snapshot and its decisions
     * stay as they are. Units of the earlier one that are still undecided are carried over.
     */
    fun finishRestore(): CloudRestorePlan = synchronized(SaveStateManager.globalSaveLock) {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, incoming)
        try {
            val manifest = CloudBackupSnapshotCodec.verify(incoming, requireValidContent = true)
            val undecided = undecidedAfter(manifest)
            if (undecided.isEmpty()) {
                move(incoming, pending)
            } else {
                val received = manifest.entries.map { stagedSource(it) { CloudBackupSnapshotCodec.readEntry(incoming, it) } }
                CloudBackupSnapshotCodec.build(received + undecided, pending, MAX_PENDING_BYTES)
                Files.deleteIfExists(incoming.toPath())
            }
        } catch (e: IOException) {
            if (Files.exists(incoming.toPath(), LinkOption.NOFOLLOW_LINKS)) move(incoming, rejected)
            val reason = (e as? CloudBackupSnapshotCodec.InvalidSnapshotException)?.message
            return CloudRestorePlan(null, emptyList(), reason ?: "Snapshot could not be staged")
        }
        resolved.delete()
        plan()
    }

    /**
     * Entries of the current pending snapshot that [incoming] must not displace. The newer
     * snapshot decides a ROM's saves only if it brings a battery save; without one it adds to them.
     */
    private fun undecidedAfter(incoming: CloudBackupSnapshotCodec.Manifest): List<CloudBackupSnapshotCodec.Source> {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, pending)
        if (!Files.exists(pending.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
        val current = try {
            CloudBackupSnapshotCodec.verify(pending, MAX_PENDING_BYTES)
        } catch (_: CloudBackupSnapshotCodec.InvalidSnapshotException) {
            move(pending, rejected) // Damaged on disk: nothing in it can be imported, so keep it as evidence only.
            return emptyList()
        }
        val done = resolvedUnits(current.sha256)
        val newer = unitsOf(incoming.entries)
        return unitsOf(current.entries).filterKeys { unitId(it) !in done }.flatMap { (unit, entries) ->
            val replacement = newer[unit].orEmpty()
            if (replacement.any { it.pathClass.category in DECISIVE }) emptyList()
            else entries.filter { entry -> replacement.none { it.relativePath == entry.relativePath } }
        }.map { stagedSource(it) { CloudBackupSnapshotCodec.readEntry(pending, it) } }
    }

    private fun stagedSource(entry: CloudBackupSnapshotCodec.Entry, read: () -> ByteArray) =
        CloudBackupSnapshotCodec.Source(entry.relativePath, entry.sizeBytes, entry.modifiedAtMillis, read)

    /** The assignment file is keyed by the old device's absolute paths: kept as evidence, never imported. */
    private fun unitsOf(entries: List<CloudBackupSnapshotCodec.Entry>) =
        entries.filter { it.pathClass.category != Category.LEGACY_ASSIGNMENTS }.groupBy { entry ->
            val kind = if (entry.pathClass.category == Category.NUZLOCKE) CloudRestorePlan.Kind.NUZLOCKE
            else CloudRestorePlan.Kind.SAVES
            CloudRestorePlan.UnitKey(kind, entry.pathClass.romSha256.orEmpty())
        }

    /** Re-verifies everything staged and compares it with live data. Read-only. */
    fun plan(): CloudRestorePlan = synchronized(SaveStateManager.globalSaveLock) {
        val snapshot = planSnapshot()
        val setAside = if (Files.exists(rejected.toPath(), LinkOption.NOFOLLOW_LINKS)) 1 else 0
        val plan = try {
            val (entries, unusable) = deviceEntries()
            snapshot.copy(
                items = snapshot.items + planUnits(entries, CloudRestorePlan.Source.DEVICE_TRANSFER),
                unusableFiles = unusable + setAside
            )
        } catch (e: IOException) {
            snapshot.copy(rejection = snapshot.rejection ?: e.message, unusableFiles = setAside)
        }
        plan.copy(discardToken = discardToken(plan))
    }

    private fun discardToken(plan: CloudRestorePlan): String = try {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, staging)
        val files = walk(staging).map { file ->
            val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            "${file.relativeTo(staging).path}|${attributes.size()}|${attributes.lastModifiedTime().toMillis()}"
        }
        digest(plan.items.map { "${it.classification}|${it.fingerprint}" } + files)
    } catch (_: IOException) {
        ""
    }

    /** Every non-directory under [root], links included but not followed, in a stable order. */
    private fun walk(root: File): List<File> {
        if (!Files.exists(root.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
        return try {
            Files.walk(root.toPath()).use { walk ->
                walk.iterator().asSequence().filter { !Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.map { it.toFile() }.toList()
            }.sorted()
        } catch (_: UncheckedIOException) {
            throw IOException("Unreadable restore staging")
        }
    }

    private fun digest(lines: List<String>) = CloudBackupSnapshotCodec.sha256(lines.joinToString("\n").toByteArray())

    private fun planSnapshot(): CloudRestorePlan = try {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, pending)
        if (!Files.exists(pending.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            CloudRestorePlan(null, emptyList())
        } else {
            val manifest = CloudBackupSnapshotCodec.verify(pending, MAX_PENDING_BYTES)
            val done = resolvedUnits(manifest.sha256)
            CloudRestorePlan(
                manifest.sha256,
                planUnits(manifest.entries, CloudRestorePlan.Source.CLOUD_SNAPSHOT).filter { unitId(it.unit) !in done }
            )
        }
    } catch (e: IOException) {
        CloudRestorePlan(null, emptyList(), e.message)
    }

    private fun planUnits(
        entries: List<CloudBackupSnapshotCodec.Entry>,
        source: CloudRestorePlan.Source
    ): List<CloudRestorePlan.Item> = unitsOf(entries).map { (unit, unitEntries) -> planUnit(unit, unitEntries, source) }

    /** Importable device-transfer files, hashed now, and the number of files that cannot be imported. */
    private fun deviceEntries(): Pair<List<CloudBackupSnapshotCodec.Entry>, Int> {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, deviceTree)
        val files = walk(deviceTree)
        val entries = files.mapNotNull { file ->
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
    ): Map<CloudRestorePlan.Item, ApplyResult> = synchronized(SaveStateManager.globalSaveLock) {
        applyUnits(plan(), replace = false, activeRomSha256) {
            it.classification == CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW &&
                !(snapshotOnly && it.source == CloudRestorePlan.Source.DEVICE_TRANSFER)
        }
    }

    /**
     * Replaces local data for the conflicts in [reviewed], which the user must have confirmed. If
     * any of them no longer matches, on the staged or the local side, nothing is replaced.
     *
     * Swaps the battery save (the local one stays in `battery.sav.bak`) or Nuzlocke run
     * (`.json.bak`) and never overwrites a local state; a resume barrier, in place before the swap,
     * stops local states from rolling the restored save back at boot.
     */
    @Throws(StaleReviewException::class)
    fun replaceConflicts(
        reviewed: Set<CloudRestorePlan.ReviewedUnit>,
        activeRomSha256: String?
    ): Map<CloudRestorePlan.Item, ApplyResult> = synchronized(SaveStateManager.globalSaveLock) {
        val plan = plan()
        val conflicts = plan.items.filter { it.classification == CloudRestorePlan.Classification.CONFLICT_LOCAL_EXISTS }
        if (!conflicts.map { it.reviewed }.containsAll(reviewed)) throw StaleReviewException()
        applyUnits(plan, replace = true, activeRomSha256) { it in conflicts && it.reviewed in reviewed }
    }

    /** At most one staged copy per unit is applied, so a second one cannot push the local save out of `.bak`. */
    private fun applyUnits(
        plan: CloudRestorePlan,
        replace: Boolean,
        activeRomSha256: String?,
        eligible: (CloudRestorePlan.Item) -> Boolean
    ): Map<CloudRestorePlan.Item, ApplyResult> {
        val taken = hashSetOf<CloudRestorePlan.UnitKey>()
        val results = plan.items.associateWith { item ->
            when {
                !eligible(item) || !taken.add(item.unit) -> ApplyResult.NOT_APPLICABLE
                item.romSha256.equals(activeRomSha256, ignoreCase = true) -> ApplyResult.DEFERRED_ROM_ACTIVE
                else -> try {
                    if (item.kind == CloudRestorePlan.Kind.NUZLOCKE) importNuzlocke(item, replace) else importEntries(item, replace)
                    ApplyResult.APPLIED
                } catch (_: IOException) {
                    ApplyResult.FAILED
                }
            }
        }
        try {
            finishUnits(plan, results.filterValues { it == ApplyResult.APPLIED }.keys)
        } catch (_: IOException) {
            // The imports stand. Units not recorded as finished show up again as conflicts.
        }
        return results
    }

    /**
     * Deletes everything staged, without following links, if it is still what the user reviewed:
     * [reviewedToken] is [CloudRestorePlan.discardToken].
     */
    fun discard(reviewedToken: String): DiscardResult = synchronized(SaveStateManager.globalSaveLock) {
        try {
            CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, staging)
            if (plan().discardToken != reviewedToken) return DiscardResult.STALE_REVIEW
            if (Files.exists(staging.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                Files.walk(staging.toPath()).use { walk -> walk.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
            }
            DiscardResult.DISCARDED
        } catch (_: IOException) {
            DiscardResult.FAILED
        } catch (_: UncheckedIOException) {
            DiscardResult.FAILED
        }
    }

    /**
     * Staged cloud saves with no live counterpart. The next cloud snapshot replaces the one they
     * came from, so it must carry them until they are imported. Device-transfer files are never
     * carried: they have no manifest, and a snapshot would make them look verified and import
     * them unasked on the next fresh install.
     */
    internal fun carryForwardSources(): List<CloudBackupSnapshotCodec.Source> = plan().items
        .filter {
            it.source == CloudRestorePlan.Source.CLOUD_SNAPSHOT &&
                it.classification == CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW
        }
        .flatMap { item -> item.entries.map { entry -> stagedSource(entry) { readStaged(item.source, entry) } } }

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
            // An identity record alone touches no save: it is added if missing, and dropped if not.
            !hasLocal || isIdentityOnly(entries) -> CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW
            entries.all { it.pathClass.category == Category.SAVE_METADATA || isSlotTaken(it) } ->
                CloudRestorePlan.Classification.BLOCKED_SLOTS_IN_USE
            else -> CloudRestorePlan.Classification.CONFLICT_LOCAL_EXISTS
        }
        val fingerprint = digest(
            listOf("$source|$kind|$rom") +
                entries.map { "${it.relativePath}|${it.sizeBytes}|${it.sha256}|${it.modifiedAtMillis}" } +
                if (valid) liveFiles(unit) else emptyList()
        )
        return CloudRestorePlan.Item(rom, kind, classification, displayName, entries, source, fingerprint)
    }

    private fun isIdentityOnly(entries: List<CloudBackupSnapshotCodec.Entry>) =
        entries.all { it.pathClass.category == Category.SAVE_METADATA }

    private fun isSlotTaken(entry: CloudBackupSnapshotCodec.Entry): Boolean {
        val local = File(filesDir, entry.relativePath)
        return entry.pathClass.category == Category.STATE && local.exists() && !holds(local, entry)
    }

    private fun holds(file: File, entry: CloudBackupSnapshotCodec.Entry) =
        file.isFile && file.length() == entry.sizeBytes && CloudBackupSnapshotCodec.sha256(file.readBytes()) == entry.sha256

    /** Name, size and time of the local files a unit competes with, plus content digests of the saves and their `.bak`. */
    private fun liveFiles(unit: CloudRestorePlan.UnitKey): List<String> {
        val files = when (unit.kind) {
            CloudRestorePlan.Kind.SAVES -> File(filesDir, "saves_v2/${unit.romSha256}").listFiles().orEmpty()
                .filter { !it.name.startsWith(QuotaBackupSelection.METADATA_FILE) }.sorted()
            CloudRestorePlan.Kind.NUZLOCKE -> listOf(".json", ".json.bak").map { File(filesDir, "nuzlocke/${unit.romSha256}$it") }
        }
        val digested = setOf(SaveStateFiles.BATTERY, "${SaveStateFiles.BATTERY}.bak")
        return files.filter { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }.map { file ->
            val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            val content = if (attributes.isRegularFile && attributes.size() <= Category.CANONICAL_BATTERY.maxEntryBytes &&
                (unit.kind == CloudRestorePlan.Kind.NUZLOCKE || file.name in digested)
            ) CloudBackupSnapshotCodec.sha256(file.readBytes()) else ""
            "${file.name}|${attributes.size()}|${attributes.lastModifiedTime().toMillis()}|$content"
        }
    }

    /**
     * The app writes runs on its own queue, without the save lock. Local progress that has not
     * reached the disk is written first, so it is what ends up in `.json.bak`.
     */
    private fun importNuzlocke(item: CloudRestorePlan.Item, replace: Boolean) {
        val replaced = nuzlockeQueue.replaceForRestore(item.romSha256) { unsaved ->
            item.entries.forEach { requireSafeTarget(File(filesDir, it.relativePath)) }
            if (unsaved != null) nuzlockeStore.saveResult(item.romSha256, unsaved).getOrElse { throw IOException(it) }
            importEntries(item, replace)
            true
        }
        if (!replaced) throw IOException("Nuzlocke run could not be replaced")
    }

    /** Battery first: if anything after it fails, the essential save is in place and the unit stays pending. */
    private fun importEntries(item: CloudRestorePlan.Item, replace: Boolean) {
        val battery = item.entries.firstOrNull { it.pathClass.category == Category.CANONICAL_BATTERY }
        if (replace && battery != null) raiseResumeBarrier(File(filesDir, battery.relativePath).parentFile!!, battery.modifiedAtMillis)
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
            // Retrying a half-finished replace must not rotate the restored bytes over the local `.bak`.
            if (holds(target, entry)) continue
            // A state may resume at boot only if a verified snapshot says so, next to the battery save it belongs to.
            val explicitOnly = category == Category.STATE && (
                item.source == CloudRestorePlan.Source.DEVICE_TRANSFER || (replace && battery == null) ||
                    // Limiting both times to now would hide that this state is older than the battery save.
                    (battery != null && entry.modifiedAtMillis < battery.modifiedAtMillis && battery.modifiedAtMillis > now())
                )
            val bytes = readStaged(item.source, entry)
            // A future timestamp would make every later local state look stale.
            withWorkFile(bytes, minOf(entry.modifiedAtMillis, now())) { work ->
                val written = AtomicSaveFile.copyFromStaging(
                    stagingFile = work,
                    targetFile = target,
                    markAutoLoadExcluded = explicitOnly,
                    preserveSourceTimestampForAutoLoad = category == Category.STATE,
                    preserveSourceTimestamp = category == Category.CANONICAL_BATTERY
                )
                if (!written || !target.readBytes().contentEquals(bytes)) throw IOException("Import could not be verified")
                // An excluded state is published with the time of the copy; show and compare it by its own.
                if (explicitOnly && !target.setLastModified(work.lastModified())) throw IOException("Import time could not be kept")
            }
        }
    }

    /**
     * Makes every state now in [romDir] ineligible for boot resume, durably, before its battery save
     * is replaced. If this fails, or the app dies right after it, the local save is still untouched.
     */
    private fun raiseResumeBarrier(romDir: File, incomingBatteryMillis: Long) {
        val barrier = File(romDir, SaveStateFiles.RESUME_BARRIER)
        requireSafeTarget(barrier)
        // A `.bak` counts too: boot recovery can bring one back with its original time.
        val states = SaveStateFiles.allResumeStateNames.flatMap { listOf(it, "$it.bak") }
        val time = maxOf(now(), incomingBatteryMillis, (states + barrier.name).maxOf { File(romDir, it).lastModified() })
        withWorkFile(time.toString().toByteArray(), time) { work ->
            if (!AtomicSaveFile.copyFromStaging(work, barrier, preserveSourceTimestamp = true) || barrier.lastModified() < time) {
                throw IOException("Resume barrier could not be written")
            }
        }
        // The timestamp is what counts, and it was set after the content was synced.
        FileChannel.open(barrier.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
        FileChannel.open(romDir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    private fun withWorkFile(bytes: ByteArray, modifiedAtMillis: Long, block: (File) -> Unit) {
        val work = File(staging, "import.tmp")
        val channel = createOwned(work)
        try {
            channel.use { Channels.newOutputStream(it).write(bytes) }
            if (!work.setLastModified(modifiedAtMillis)) throw IOException("Import time could not be set")
            block(work)
        } finally {
            work.delete()
        }
    }

    /**
     * Records finished units, and drops the snapshot once nothing in it is left to decide. If only
     * invalid units remain, it is set aside as `rejected.zip` instead of being deleted.
     */
    private fun finishUnits(plan: CloudRestorePlan, finished: Set<CloudRestorePlan.Item>) {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, pending)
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
        createOwned(temp).use {
            Channels.newOutputStream(it).write((listOf(manifest) + done.sorted()).joinToString("\n").toByteArray())
            it.force(true)
        }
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

    private fun receive(
        input: InputStream,
        size: Long,
        target: File,
        allowed: LongRange,
        modifiedAtMillis: Long = 0
    ): Boolean {
        val temp = File(target.parentFile, "${target.name}.part")
        // Null when the size is refused or the path is unsafe; then nothing below touches the disk.
        val owned = if (size in allowed) runCatching { createOwned(temp) }.getOrNull() else null
        if (owned == null) {
            drain(input, size, output = null)
            return false
        }
        return try {
            val complete = drain(input, size, Channels.newOutputStream(owned))
            complete && runCatching {
                owned.force(true)
                owned.close()
                if (modifiedAtMillis > 0 && !temp.setLastModified(modifiedAtMillis)) throw IOException("Time could not be kept")
                move(temp, target)
            }.isSuccess
        } finally {
            runCatching { owned.close() }
            runCatching { Files.deleteIfExists(temp.toPath()) } // Already gone after a successful move.
        }
    }

    /**
     * Creates [file] below staging for this call alone, so the caller may delete it again. A leftover
     * from an interrupted run is replaced, but only once no part of the path is a link.
     */
    private fun createOwned(file: File): FileChannel {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, file)
        Files.createDirectories(file.parentFile!!.toPath())
        Files.deleteIfExists(file.toPath())
        return FileChannel.open(
            file.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS
        )
    }

    private fun move(from: File, to: File) {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, to)
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        const val STAGING_DIR = "cloud_restore_staging"
        private const val MAX_NAME_CHARS = 160

        /** Room for undecided units of earlier snapshots next to a full new one. */
        private const val MAX_PENDING_BYTES = 4 * CloudBackupSnapshotCodec.MAX_ARCHIVE_BYTES

        /** A newer copy of one of these replaces everything staged earlier for the same unit. */
        private val DECISIVE = setOf(Category.CANONICAL_BATTERY, Category.NUZLOCKE)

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
