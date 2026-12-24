package com.dualdex.backup

import com.dualdex.backup.QuotaBackupSelection.Category
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.BatteryReplaceJournal
import com.dualdex.emulator.storage.FileDigest
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.nuzlocke.NuzlockeWriteQueue
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.UncheckedIOException
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/**
 * What importing the staged data would do. [rejection] is set when a whole staged set is unusable;
 * [unusableFiles] counts files kept only as evidence, which no import step can apply.
 */
data class CloudRestorePlan(
    val manifestSha256: String?,
    val items: List<Item>,
    val rejection: String? = null,
    val unusableFiles: Int = 0,
    /**
     * Digest of everything staged and of the local saves next to it, as shown to the user before a
     * discard. Null when any of it could not be read or is a link; nothing can be replaced or
     * discarded then.
     */
    val discardToken: String? = null,
    /** False when something staged could not be examined at all, as opposed to being found damaged. */
    val isComplete: Boolean = true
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
        /** Digest of the staged entries and of every local file next to them. Null when one could not be read or is a link. */
        val fingerprint: String? = null
    ) {
        val unit: UnitKey get() = UnitKey(kind, romSha256)

        /** Applying it can only add states to free slots; the battery save stays as it is. */
        val onlyAddsStates: Boolean
            get() = kind == Kind.SAVES && entries.any { it.pathClass.category == Category.STATE } &&
                entries.none { it.pathClass.category == Category.CANONICAL_BATTERY }

        val reviewed: ReviewedUnit get() = ReviewedUnit(unit, source, fingerprint)
    }

    /** What a user decides about: one ROM's saves or its Nuzlocke run. */
    data class UnitKey(val kind: Kind, val romSha256: String)

    /**
     * One replacement as the user saw it. It stops matching once the staged copy or the local save
     * changes, so a confirmation can never be applied to something else. Without a [fingerprint] it
     * never matches.
     */
    data class ReviewedUnit(val unit: UnitKey, val source: Source, val fingerprint: String?)
}

/**
 * Quarantine for restored data. Receiving and planning never touch live saves; only
 * [applyNonConflicting] and [replaceConflicts] do, after re-verifying the staged data.
 *
 * Callers of the apply methods pass the loaded ROM's hash, because a running core would later
 * flush its own SRAM over an import, and must first check `SettingsManager.isSchemaReadOnly`.
 * The app goes through [CloudBackupRestoreCoordinator], which does both.
 *
 * Everything written to or deleted from staging goes through an [AnchoredDirectory], and temporary
 * files have random names, so neither a planted link nor a file of the same name can be affected.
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
        val cleared = runCatching { removeStaged(incoming) }.isSuccess
        return receive(input, size, incoming, if (cleared) 1..CloudBackupSnapshotCodec.MAX_ARCHIVE_BYTES else LongRange.EMPTY)
    }

    /**
     * Keeps a restored device-transfer file whose live counterpart already exists. Fails rather
     * than keep it with the time of the restore, because file times decide resume order. A different
     * copy already held for the same path is set aside under a new name, never overwritten.
     */
    fun quarantineDeviceFile(relativePath: String, input: InputStream, size: Long, modifiedAtMillis: Long = 0): Boolean =
        receive(input, size, File(deviceTree, relativePath), 0..Long.MAX_VALUE, modifiedAtMillis)

    /**
     * Fully verifies a received snapshot, contents included, and only then promotes it to pending.
     * A bad one is set aside as `rejected.zip`, and the earlier pending snapshot and its decisions
     * stay as they are. Units of the earlier one that are still undecided are carried over. If the
     * earlier one cannot be read, nothing is merged: it may be fine, so it keeps its place.
     *
     * Staging is opened once, and every change goes through that handle. Throws, changing nothing
     * more, once the staging path leads to another directory.
     */
    fun finishRestore(): CloudRestorePlan = synchronized(SaveStateManager.globalSaveLock) {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, incoming)
        openStaging().use { directory ->
            try {
                val manifest = CloudBackupSnapshotCodec.verify(incoming, requireValidContent = true)
                val undecided = undecidedAfter(manifest, directory)
                requireStagingAt(directory)
                if (undecided.isEmpty()) {
                    directory.rename(incoming.name, directory, pending.name)
                } else {
                    val received = manifest.entries.map { stagedSource(it) { CloudBackupSnapshotCodec.readEntry(incoming, it) } }
                    CloudBackupSnapshotCodec.buildIn(directory, received + undecided, pending, MAX_PENDING_BYTES)
                    directory.deleteIfExists(incoming.name)
                }
            } catch (e: IOException) {
                // The failure may be about files in a directory that took the place of this one.
                requireStagingAt(directory)
                if (directory.attributes(incoming.name) != null) directory.rename(incoming.name, directory, rejected.name)
                val invalid = e as? CloudBackupSnapshotCodec.InvalidSnapshotException
                return CloudRestorePlan(
                    null, emptyList(), invalid?.message ?: "Snapshot could not be staged", isComplete = invalid != null
                )
            }
            directory.deleteIfExists(resolved.name)
        }
        plan()
    }

    /** Files are verified by path, so what was found only applies to [directory] while the path leads there. */
    private fun requireStagingAt(directory: AnchoredDirectory) {
        if (!directory.isAt(staging)) throw IOException("Restore staging was replaced")
    }

    /**
     * Entries of the current pending snapshot that [incoming] must not displace. The newer
     * snapshot decides a ROM's saves only if it brings a battery save; without one it adds to them.
     * Throws, leaving the pending snapshot in place, when it cannot be read.
     */
    private fun undecidedAfter(
        incoming: CloudBackupSnapshotCodec.Manifest,
        directory: AnchoredDirectory
    ): List<CloudBackupSnapshotCodec.Source> {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, pending)
        if (directory.attributes(pending.name) == null) return emptyList()
        val current = try {
            CloudBackupSnapshotCodec.verify(pending, MAX_PENDING_BYTES)
        } catch (_: CloudBackupSnapshotCodec.InvalidSnapshotException) {
            requireStagingAt(directory)
            // Read and found damaged: nothing in it can be imported, so keep it as evidence only.
            directory.rename(pending.name, directory, rejected.name)
            return emptyList()
        }
        val done = resolvedUnits(current.sha256)
        val newer = unitsOf(incoming.entries)
        return unitsOf(current.entries).filterKeys { unitId(it) !in done }.flatMap { (unit, entries) ->
            val replacement = newer[unit].orEmpty()
            if (replacement.any { it.pathClass.category in DECISIVE }) emptyList()
            else entries.filter { entry -> replacement.none { it.relativePath == entry.relativePath } }
        }.map { stagedSource(it) { CloudBackupSnapshotCodec.readEntry(pending, it, MAX_PENDING_BYTES) } }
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

    /**
     * Re-verifies everything staged and compares it with live data. Read-only. Hashing all of staging
     * for [CloudRestorePlan.discardToken] is only needed when the plan is shown, replaces local data
     * or is discarded: see [forReview]. The items' fingerprints then cover all of staging too, because
     * a replacement also cleans up temporary files there.
     */
    fun plan(forReview: Boolean = true): CloudRestorePlan = synchronized(SaveStateManager.globalSaveLock) {
        val snapshot = planSnapshot()
        var setAside = 0
        val plan = try {
            if (CloudBackupSnapshotCodec.isPresent(rejected)) setAside = 1
            val (entries, unusable) = deviceEntries()
            snapshot.copy(
                items = snapshot.items + planUnits(entries, CloudRestorePlan.Source.DEVICE_TRANSFER),
                unusableFiles = unusable + setAside
            )
        } catch (e: IOException) {
            snapshot.copy(rejection = snapshot.rejection ?: e.message, unusableFiles = setAside, isComplete = false)
        }
        val token = if (forReview) discardToken(plan) else null
        // Without a token nothing can be replaced or discarded, whatever the items say.
        if (token == null) plan else plan.copy(
            items = plan.items.map { it.copy(fingerprint = digest(listOf(it.fingerprint!!, token.staging))) },
            discardToken = token.all
        )
    }

    /** [staging] covers the staged files alone, [all] also the local files next to them. */
    private class ReviewToken(val staging: String, val all: String)

    private fun discardToken(plan: CloudRestorePlan): ReviewToken? = if (!plan.isComplete) null else try {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, staging)
        val units = plan.items.map { "${it.classification}|${it.fingerprint ?: throw IOException("Unreadable save")}" }
        val staged = digest(walk(staging).map { describe(it, it.relativeTo(staging).path) })
        ReviewToken(staged, digest(units + staged))
    } catch (_: IOException) {
        null
    }

    /** Name, size, time and content of one file. Throws when it cannot be read completely or is a link. */
    private fun describe(file: File, name: String): String {
        val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (attributes.isDirectory) return "$name|directory"
        return "$name|${attributes.size()}|${attributes.lastModifiedTime().toMillis()}|${FileDigest.sha256(file)}"
    }

    /** Every non-directory under [root], links included but not followed, in a stable order. */
    private fun walk(root: File): List<File> {
        if (!CloudBackupSnapshotCodec.isPresent(root)) return emptyList()
        return try {
            Files.walk(root.toPath()).use { walk ->
                walk.iterator().asSequence().filter { !Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.map { it.toFile() }.toList()
            }.sorted()
        } catch (_: UncheckedIOException) {
            throw IOException("Unreadable restore staging")
        }
    }

    private fun digest(lines: List<String>) =
        CloudBackupSnapshotCodec.sha256(lines.joinToString("\n") { "${it.length}:$it" }.toByteArray())

    private fun planSnapshot(): CloudRestorePlan = try {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, pending)
        if (!CloudBackupSnapshotCodec.isPresent(pending)) {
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
        CloudRestorePlan(null, emptyList(), e.message, isComplete = e is CloudBackupSnapshotCodec.InvalidSnapshotException)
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
        if (source == CloudRestorePlan.Source.CLOUD_SNAPSHOT) {
            return CloudBackupSnapshotCodec.readEntry(pending, entry, MAX_PENDING_BYTES)
        }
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
        settleInterruptedReplacements()
        applyUnits(plan(forReview = false), replace = false, activeRomSha256) {
            it.classification == CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW &&
                !(snapshotOnly && it.source == CloudRestorePlan.Source.DEVICE_TRANSFER)
        }
    }

    /**
     * Replaces local data for the conflicts in [reviewed], which the user must have confirmed. If
     * any of them no longer matches, on the staged or the local side, nothing is replaced. The same
     * goes for anything else staged, or local to it, that cannot be read completely, as in [discard].
     *
     * Swaps the battery save (the local one stays in `battery.sav.bak`) or Nuzlocke run
     * (`.json.bak`) and never overwrites a local state; [BatteryReplaceJournal] stops local states
     * from rolling the restored save back at boot.
     */
    @Throws(StaleReviewException::class)
    fun replaceConflicts(
        reviewed: Set<CloudRestorePlan.ReviewedUnit>,
        activeRomSha256: String?
    ): Map<CloudRestorePlan.Item, ApplyResult> = synchronized(SaveStateManager.globalSaveLock) {
        settleInterruptedReplacements()
        if (reviewed.any { it.fingerprint.isNullOrBlank() }) throw StaleReviewException()
        val plan = plan()
        if (plan.discardToken == null) throw StaleReviewException()
        val conflicts = plan.items.filter { it.classification == CloudRestorePlan.Classification.CONFLICT_LOCAL_EXISTS }
        if (!conflicts.map { it.reviewed }.containsAll(reviewed)) throw StaleReviewException()
        applyUnits(plan, replace = true, activeRomSha256) { it in conflicts && it.reviewed in reviewed }
    }

    /**
     * Settles battery replacements the app died in the middle of, so states barred for a swap that
     * never happened can resume again. A ROM that cannot be settled stays as it is and is retried.
     */
    fun settleInterruptedReplacements() = synchronized(SaveStateManager.globalSaveLock) {
        val saves = File(filesDir, "saves_v2")
        for (rom in saves.list().orEmpty()) {
            val romDir = File(saves, rom)
            if (runCatching { CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, romDir) }.isSuccess) BatteryReplaceJournal.recover(romDir)
        }
    }

    /** At most one staged copy per unit is applied, so a second one cannot push the local save out of `.bak`. */
    private fun applyUnits(
        plan: CloudRestorePlan,
        replace: Boolean,
        activeRomSha256: String?,
        eligible: (CloudRestorePlan.Item) -> Boolean
    ): Map<CloudRestorePlan.Item, ApplyResult> {
        runCatching { if (stagingExists()) openStaging().use { sweep(it, "import", "resolved", "snapshot") } }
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
     * [reviewedToken] is [CloudRestorePlan.discardToken]. Data that cannot be read completely was
     * never fully reviewed, so it is not discarded.
     */
    fun discard(reviewedToken: String?): DiscardResult = synchronized(SaveStateManager.globalSaveLock) {
        try {
            CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, staging)
            if (reviewedToken.isNullOrBlank() || plan().discardToken != reviewedToken) return DiscardResult.STALE_REVIEW
            AnchoredDirectory.open(filesDir, filesDir).use { it.deleteTree(STAGING_DIR) }
            DiscardResult.DISCARDED
        } catch (_: IOException) {
            DiscardResult.FAILED
        }
    }

    /**
     * Staged cloud saves with no live counterpart. The next cloud snapshot replaces the one they
     * came from, so it must carry them until they are imported. Device-transfer files are never
     * carried: they have no manifest, and a snapshot would make them look verified and import
     * them unasked on the next fresh install.
     *
     * Throws when the staged snapshot cannot be read: a backup without its saves would replace the
     * only cloud copy of them. A damaged one has nothing to carry.
     */
    @Throws(IOException::class)
    internal fun carryForwardSources(): List<CloudBackupSnapshotCodec.Source> = synchronized(SaveStateManager.globalSaveLock) {
        val snapshot = planSnapshot()
        if (!snapshot.isComplete) throw IOException("Staged snapshot could not be read")
        snapshot.items.filter { it.classification == CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW }
            .flatMap { item -> item.entries.map { entry -> stagedSource(entry) { readStaged(item.source, entry) } } }
    }

    private fun planUnit(
        unit: CloudRestorePlan.UnitKey,
        entries: List<CloudBackupSnapshotCodec.Entry>,
        source: CloudRestorePlan.Source
    ): CloudRestorePlan.Item {
        val (kind, rom) = unit
        var displayName: String? = null
        val targetsAreSafe = runCatching { entries.forEach { requireSafeTarget(File(filesDir, it.relativePath)) } }.isSuccess
        val valid = targetsAreSafe && entries.all { entry ->
            val bytes = readStaged(source, entry)
            // Only a record that passed every check may name the game in a dialog.
            if (entry.pathClass.category == Category.SAVE_METADATA) {
                displayName = CloudBackupSnapshotCodec.readMetadata(bytes, rom)?.displayName?.take(MAX_NAME_CHARS)
            }
            CloudBackupSnapshotCodec.isContentValid(entry.relativePath, bytes)
        }
        val hasLocal = when (kind) {
            CloudRestorePlan.Kind.SAVES -> hasLiveFiles(File(filesDir, "saves_v2/$rom"))
            CloudRestorePlan.Kind.NUZLOCKE -> mayBePresent(File(filesDir, "nuzlocke/$rom.json"))
        }
        val classification = when {
            !valid -> CloudRestorePlan.Classification.REJECTED_INVALID
            // An identity record alone touches no save: it is added if missing, and dropped if not.
            !hasLocal || isIdentityOnly(entries) -> CloudRestorePlan.Classification.SAFE_TO_IMPORT_NEW
            entries.all { it.pathClass.category == Category.SAVE_METADATA || isSlotTaken(it) } ->
                CloudRestorePlan.Classification.BLOCKED_SLOTS_IN_USE
            else -> CloudRestorePlan.Classification.CONFLICT_LOCAL_EXISTS
        }
        val fingerprint = if (!targetsAreSafe) null else try {
            digest(
                listOf("$source|$kind|$rom") +
                    entries.map { "${it.relativePath}|${it.sizeBytes}|${it.sha256}|${it.modifiedAtMillis}" } +
                    liveFiles(unit)
            )
        } catch (_: IOException) {
            null
        }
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

    /**
     * Every local file a unit competes with, contents included: a replacement also decides about the
     * states and recovery copies next to the battery save, and overwrites leftover temporary files.
     * Throws when any of them, or whether it exists, cannot be read.
     */
    private fun liveFiles(unit: CloudRestorePlan.UnitKey): List<String> {
        val files = when (unit.kind) {
            CloudRestorePlan.Kind.SAVES -> {
                val romDir = File(filesDir, "saves_v2/${unit.romSha256}")
                if (!CloudBackupSnapshotCodec.isPresent(romDir)) emptyList()
                else romDir.listFiles()?.sorted() ?: throw IOException("Unreadable save directory")
            }
            // Not a listing: the app's own writes come and go under other names next to these.
            CloudRestorePlan.Kind.NUZLOCKE -> WRITE_SUFFIXES.map { File(filesDir, "nuzlocke/${unit.romSha256}.json$it") }
                .filter { CloudBackupSnapshotCodec.isPresent(it) }
        }
        // A replacement never enters a subdirectory, but a link in one still means this was not all examined.
        return files.flatMap { file ->
            listOf(describe(file, file.name)) +
                if (file.isDirectory) walk(file).map { describe(it, "${file.name}/${it.relativeTo(file).path}") } else emptyList()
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
        val now = now()
        val times = restoredTimes(item.entries, now)
        val battery = item.entries.firstOrNull { it.pathClass.category == Category.CANONICAL_BATTERY }
        if (replace && battery != null) replaceBattery(item.source, battery, times.getValue(battery), now)
        for (entry in item.entries.sortedBy { it.pathClass.category.ordinal }) {
            if (replace && entry == battery) continue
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
            val explicitOnly = category == Category.STATE &&
                (item.source == CloudRestorePlan.Source.DEVICE_TRANSFER || (replace && battery == null))
            publish(item.source, entry, target, times.getValue(entry), explicitOnly)
        }
    }

    /**
     * The times a unit's files get here. File times decide which state resumes, and one from the
     * future would make every later local state look stale. So when the other device's clock was
     * ahead, the whole unit moves back by the same amount, which keeps its order.
     */
    private fun restoredTimes(entries: List<CloudBackupSnapshotCodec.Entry>, now: Long): Map<CloudBackupSnapshotCodec.Entry, Long> {
        val ahead = (entries.maxOf { it.modifiedAtMillis } - now).coerceAtLeast(0)
        if (ahead == 0L) return entries.associateWith { it.modifiedAtMillis }
        val ranked = entries.map { it.modifiedAtMillis }.distinct().sorted()
        // The lower bound also rises with rank, so files that would land before 1970 keep their order too.
        return entries.associateWith { maxOf(it.modifiedAtMillis - ahead, (ranked.indexOf(it.modifiedAtMillis) + 1) * 1000L) }
    }

    private fun replaceBattery(source: CloudRestorePlan.Source, battery: CloudBackupSnapshotCodec.Entry, time: Long, now: Long) {
        val target = File(filesDir, battery.relativePath)
        val romDir = target.parentFile!!
        val touched = SaveStateFiles.allResumeStateNames + SaveStateFiles.RESUME_BARRIER + BatteryReplaceJournal.FILE_NAME + target.name
        touched.forEach { requireSafeTarget(File(romDir, it)) }
        try {
            BatteryReplaceJournal.begin(romDir, battery.sha256, now)
            if (holds(target, battery)) {
                if (target.lastModified() > now && !target.setLastModified(time)) throw IOException("Import time could not be set")
            } else {
                val keepBackup = isBetterBackup(target, battery.sizeBytes)
                if (keepBackup && target.length() > 0 &&
                    SaveStateManager.createPreImportBatteryBackupLocked(romDir, target, now) == null
                ) throw IOException("Local save could not be set aside")
                publish(source, battery, target, time, rotateLocal = !keepBackup)
            }
            BatteryReplaceJournal.finish(romDir)
        } catch (e: IOException) {
            // If the swap did not happen, local states can resume again. Otherwise it is settled as done.
            BatteryReplaceJournal.recover(romDir)
            throw e
        }
    }

    /**
     * Whether rotating [battery] over its `.bak` could lose the only good local copy. The restored
     * save may be truncated too, so its size is a hint for keeping the `.bak`, never for dropping it.
     */
    private fun isBetterBackup(battery: File, restoredSize: Long): Boolean {
        val backup = File(battery.parentFile, "${battery.name}.bak")
        if (!backup.isFile || backup.length() == 0L) return false
        val (size, backupSize) = battery.length() to backup.length()
        return backupSize > size || (backupSize == restoredSize && size != restoredSize) ||
            (isBatterySize(backupSize) && !isBatterySize(size))
    }

    /** A cartridge save is a power of two, sometimes followed by a clock footer. */
    private fun isBatterySize(size: Long) =
        size >= MIN_BATTERY_BYTES && size - java.lang.Long.highestOneBit(size) <= SaveStateManager.MAX_SUPPORTED_RTC_FOOTER_BYTES

    private fun publish(
        source: CloudRestorePlan.Source,
        entry: CloudBackupSnapshotCodec.Entry,
        target: File,
        time: Long,
        explicitOnly: Boolean = false,
        rotateLocal: Boolean = true
    ) {
        val category = entry.pathClass.category
        val bytes = readStaged(source, entry)
        withWorkFile(bytes, time) { work ->
            val written = AtomicSaveFile.copyFromStaging(
                stagingFile = work,
                targetFile = target,
                markAutoLoadExcluded = explicitOnly,
                // A local file is rotated only if it has this size, and none has a negative one.
                expectedPriorSize = if (rotateLocal) null else -1,
                preserveSourceTimestampForAutoLoad = category == Category.STATE,
                preserveSourceTimestamp = category == Category.CANONICAL_BATTERY
            )
            if (!written || !target.readBytes().contentEquals(bytes)) throw IOException("Import could not be verified")
            // An excluded state is published with the time of the copy; show and compare it by its own.
            if (explicitOnly && !target.setLastModified(work.lastModified())) throw IOException("Import time could not be kept")
        }
    }

    private fun withWorkFile(bytes: ByteArray, modifiedAtMillis: Long, block: (File) -> Unit) = openStaging().use { directory ->
        val name = temporaryName("import", "tmp")
        val channel = directory.create(name)
        try {
            channel.use { Channels.newOutputStream(it).write(bytes) }
            directory.setModified(name, modifiedAtMillis)
            block(File(staging, name))
        } finally {
            directory.deleteIfExists(name)
        }
    }

    /**
     * Records finished units, and drops the snapshot once nothing in it is left to decide. If only
     * invalid units remain, it is set aside as `rejected.zip` instead of being deleted.
     */
    private fun finishUnits(plan: CloudRestorePlan, finished: Set<CloudRestorePlan.Item>) {
        CloudBackupSnapshotCodec.requireNoSymlinks(filesDir, pending)
        val (fromSnapshot, fromDevice) = finished.partition { it.source == CloudRestorePlan.Source.CLOUD_SNAPSHOT }
        if (fromDevice.isNotEmpty()) {
            openStaging().use { directory ->
                for (entry in fromDevice.flatMap { it.entries }) removeAndPrune(directory, listOf(deviceTree.name) + entry.relativePath.split('/'))
            }
        }
        val manifest = plan.manifestSha256
        if (manifest != null) {
            val open = plan.items.filter { it.source == CloudRestorePlan.Source.CLOUD_SNAPSHOT && it !in finished }
            // Without a fingerprint the local side is the problem, so the staged copy may still be good.
            if (open.all { it.classification == CloudRestorePlan.Classification.REJECTED_INVALID && it.fingerprint != null }) {
                if (open.isEmpty()) removeStaged(pending) else move(pending, rejected)
                removeStaged(resolved)
            } else if (fromSnapshot.isNotEmpty()) {
                recordResolved(manifest, resolvedUnits(manifest) + fromSnapshot.map { unitId(it.unit) })
            }
        }
        AnchoredDirectory.open(filesDir, filesDir).use { it.deleteDirectoryIfEmpty(STAGING_DIR) }
    }

    /** Deletes the file at [path] and the directories this leaves empty. */
    private fun removeAndPrune(directory: AnchoredDirectory, path: List<String>) {
        if (path.size == 1) return directory.deleteIfExists(path[0])
        directory.open(path[0]).use { removeAndPrune(it, path.drop(1)) }
        directory.deleteDirectoryIfEmpty(path[0])
    }

    private fun recordResolved(manifest: String, done: Set<String>) = openStaging().use { directory ->
        val temp = temporaryName("resolved", "tmp")
        val channel = directory.create(temp)
        try {
            channel.use {
                Channels.newOutputStream(it).write((listOf(manifest) + done.sorted()).joinToString("\n").toByteArray())
                it.force(true)
            }
            directory.rename(temp, directory, resolved.name)
        } finally {
            directory.deleteIfExists(temp) // Already gone after a successful rename.
        }
    }

    /** Bound to the manifest digest, so decisions about one snapshot never apply to another. */
    private fun resolvedUnits(manifestSha256: String): Set<String> {
        if (!Files.isRegularFile(resolved.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptySet()
        val lines = resolved.readLines()
        return if (lines.firstOrNull() == manifestSha256) lines.drop(1).toSet() else emptySet()
    }

    private fun unitId(unit: CloudRestorePlan.UnitKey) = "${unit.kind} ${unit.romSha256}"

    private fun requireSafeTarget(target: File) {
        for (suffix in WRITE_SUFFIXES) {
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
        val temp = temporaryName("incoming", "part")
        // Null when the size is refused or the path is unsafe; then nothing below touches the disk.
        val directory = if (size in allowed) runCatching { openStaging() }.getOrNull() else null
        val channel = directory?.runCatching { sweep(this, "incoming"); create(temp) }?.getOrNull()
        if (directory == null || channel == null) {
            directory?.close()
            drain(input, size, output = null)
            return false
        }
        return directory.use {
            try {
                val complete = drain(input, size, Channels.newOutputStream(channel))
                complete && runCatching {
                    channel.force(true)
                    channel.close()
                    if (modifiedAtMillis > 0) directory.setModified(temp, modifiedAtMillis)
                    publishReceived(directory, temp, target)
                }.isSuccess
            } finally {
                runCatching { channel.close() }
                runCatching { directory.deleteIfExists(temp) } // Already gone after a successful rename.
            }
        }
    }

    private fun publishReceived(directory: AnchoredDirectory, temp: String, target: File) =
        AnchoredDirectory.open(filesDir, target.parentFile!!, create = true).use { destination ->
            if (!directory.isAt(staging)) throw IOException("Restore staging was replaced")
            val existing = destination.attributes(target.name)
            if (existing != null) {
                if (!existing.isRegularFile) throw IOException("Staged path is in use")
                destination.rename(target.name, destination, "${target.name}.superseded-${UUID.randomUUID()}")
            }
            directory.rename(temp, destination, target.name)
        }

    private fun stagingExists() = CloudBackupSnapshotCodec.isPresent(staging)
    private fun openStaging() = AnchoredDirectory.open(filesDir, staging, create = true)

    /** Never the name of a file that is already there, so creating one never needs to delete another. */
    private fun temporaryName(purpose: String, suffix: String) = "$purpose-${UUID.randomUUID()}.$suffix"

    /** Deletes temporary files an interrupted run left behind. Only [temporaryName] and the snapshot codec make such names. */
    private fun sweep(directory: AnchoredDirectory, vararg purposes: String) {
        for (name in directory.names()) {
            if (TEMPORARY_NAME.matches(name) && name.substringBefore('-') in purposes) directory.deleteIfExists(name)
        }
    }

    private fun removeStaged(file: File) {
        if (stagingExists()) openStaging().use { it.deleteIfExists(file.name) }
    }

    /** Both files are directly in staging. */
    private fun move(from: File, to: File) = openStaging().use { it.rename(from.name, it, to.name) }

    companion object {
        const val STAGING_DIR = "cloud_restore_staging"
        private const val MAX_NAME_CHARS = 160
        private const val MIN_BATTERY_BYTES = 512L

        /** Every file [AtomicSaveFile] reads, overwrites or deletes while writing one target. */
        private val WRITE_SUFFIXES = listOf("", ".tmp", ".bak", ".bak.mtime", ".bak.mtime.tmp", ".no_autoload", ".no_autoload.tmp")
        private val TEMPORARY_NAME = Regex("[a-z]+-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.(part|tmp)")

        /** Room for undecided units of earlier snapshots next to a full new one. */
        private const val MAX_PENDING_BYTES = 4 * CloudBackupSnapshotCodec.MAX_ARCHIVE_BYTES

        /** A newer copy of one of these replaces everything staged earlier for the same unit. */
        private val DECISIVE = setOf(Category.CANONICAL_BATTERY, Category.NUZLOCKE)

        /** What cannot be examined counts as present, so it is never treated as free to write to. */
        private fun mayBePresent(file: File) = try {
            CloudBackupSnapshotCodec.isPresent(file)
        } catch (_: IOException) {
            true
        }

        /** Anything besides DualDex's own metadata counts as live data for that ROM. */
        internal fun hasLiveFiles(romDir: File): Boolean {
            if (!mayBePresent(romDir)) return false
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
