package com.dualdex.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.dualdex.community.CommunityManifestRegistry
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.settings.SettingsManager
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class StagedDocument(val uriString: String, val name: String?)

internal interface SafDocumentTarget {
    fun canWrite(): Boolean
    fun listEntryNamesAndUris(): List<StagedDocument>
    fun createStagingDocument(displayName: String): StagedDocument?
    fun writeAll(uriString: String, bytes: ByteArray)
    fun renameDocument(uriString: String, targetName: String): StagedDocument?
    fun deleteDocument(uriString: String): Boolean
}

object PatchFlow {
    /** The hosting Activity launches OpenDocument and forwards its result to [onPatchPicked]. */
    var pickPatchRequest: (() -> Unit)? = null

    sealed interface Status {
        data object Idle : Status
        data object Patching : Status
        /** The patch is valid but names no base ROM (IPS): answer with [applyToBase] or [cancelBaseChoice]. */
        data class ChooseBase(val patchName: String) : Status
        data class Failed(val reason: String) : Status
        data class Saved(
            val uri: Uri,
            val fileName: String,
            val linkedFolder: Uri?,
            val compatibility: RomCompatibility,
            val saveId: Long = 0L,
            /** What [compatibility] was detected from, so it can follow community manifest changes. */
            val rom: PatchedRom? = null
        ) : Status
    }

    /** The detection inputs of a patched ROM saved as [fileName], without its bytes. */
    class PatchedRom internal constructor(
        outputBytes: ByteArray,
        private val sha256: String,
        private val fileName: String
    ) {
        private val header = outputBytes.copyOf(RomInfo.HEADER_SIZE)
        private val length = outputBytes.size.toLong()

        /** The same detection as the library and ROM sessions, for the output's own system. */
        internal fun detect(profiles: List<RomHackProfile>): RomCompatibility = RomHackDetector.detectCompatibilityFromBytes(
            headerBytes = header,
            sha256 = sha256,
            profiles = profiles,
            fileName = fileName,
            romLength = length
        )
    }

    private val scope = CoroutineScope(Dispatchers.IO)
    private val nextSaveId = AtomicLong(0L)
    private val mutableStatus = MutableStateFlow<Status>(Status.Idle)
    val status = mutableStatus.asStateFlow()

    /** A checked IPS patch waiting for the user to pick its base ROM. Owns [spool]. */
    private class PendingPatch(val spool: File, val stem: String)
    private val pendingPatch = AtomicReference<PendingPatch?>(null)

    /** Pass the picker result here from the Activity. A null URI means the picker was cancelled. */
    fun onPatchPicked(context: Context, uri: Uri?) {
        if (uri == null) return
        val previous = mutableStatus.value
        if (previous == Status.Patching || !mutableStatus.compareAndSet(previous, Status.Patching)) return
        discardPendingPatch()
        launchWork(context) { app, profiles -> patch(app, uri, profiles) }
    }

    /** Applies the patch behind [Status.ChooseBase] to the ROM the user picked. */
    fun applyToBase(context: Context, baseUri: Uri, baseFileName: String) {
        val previous = mutableStatus.value
        if (previous !is Status.ChooseBase || !mutableStatus.compareAndSet(previous, Status.Patching)) return
        launchWork(context) { app, profiles ->
            val pending = pendingPatch.getAndSet(null)
                ?: return@launchWork Status.Failed("Choose the patch again.")
            try {
                val sizeHint = if (baseUri.scheme == "content") DocumentFile.fromSingleUri(app, baseUri)?.length() else null
                val base = app.contentResolver.openInputStream(baseUri)
                    ?.use { RomPatcher.readBaseRom(it, sizeHint) }
                    ?: throw IOException("Could not open the base ROM.")
                applyAndSave(app, linkedRoot(app), base, baseFileName, pending.spool, pending.stem, profiles)
            } finally {
                pending.spool.delete()
            }
        }
    }

    fun cancelBaseChoice() {
        val previous = mutableStatus.value
        if (previous is Status.ChooseBase && mutableStatus.compareAndSet(previous, Status.Idle)) discardPendingPatch()
    }

    private fun discardPendingPatch() {
        pendingPatch.getAndSet(null)?.spool?.delete()
    }

    private fun launchWork(context: Context, work: (Context, List<RomHackProfile>) -> Status) {
        val app = context.applicationContext
        scope.launch {
            val failure = try {
                val bundled = ProfileLoader.loadProfilesFromAssets(app)
                val currentProfiles = { CommunityManifestRegistry.withCommunityProfiles(bundled) }
                publish(work(app, currentProfiles()), currentProfiles)
                return@launch
            } catch (e: IllegalArgumentException) {
                Status.Failed(e.message ?: "Invalid patch.")
            } catch (e: IOException) {
                Status.Failed(e.message ?: "Could not read or save the ROM.")
            } catch (_: SecurityException) {
                Status.Failed("DualDex could not access the patch or ROM folder.")
            } catch (_: IllegalStateException) {
                Status.Failed("DualDex could not finish reading or saving the ROM.")
            } catch (_: OutOfMemoryError) {
                Status.Failed("DualDex ran out of memory while patching this ROM.")
            }
            mutableStatus.value = failure
        }
    }

    /**
     * Held while the profiles are read *and* the status they produce is stored. Every manifest change
     * is followed by a refresh, so whichever update runs last has seen the latest change.
     */
    private val statusLock = Any()

    /** Shows [outcome], re-detected because a manifest may have changed while the ROM was being saved. */
    internal fun publish(outcome: Status, currentProfiles: () -> List<RomHackProfile>) = synchronized(statusLock) {
        mutableStatus.value = refreshed(outcome, currentProfiles())
    }

    /**
     * Re-detects a saved patch, so its banner and play confirmation never keep a community profile
     * that was since disabled or removed. [currentProfiles] must read the live registry, not a copy
     * taken by the caller.
     */
    fun refreshCompatibility(currentProfiles: () -> List<RomHackProfile>) = synchronized(statusLock) {
        mutableStatus.update { refreshed(it, currentProfiles()) }
    }

    internal fun refreshed(status: Status, profiles: List<RomHackProfile>): Status {
        val rom = (status as? Status.Saved)?.rom ?: return status
        return status.copy(compatibility = rom.detect(profiles))
    }

    private fun linkedRoot(context: Context): DocumentFile? =
        SettingsManager(context).romsFolderUri?.let(Uri::parse)
            ?.let { DocumentFile.fromTreeUri(context, it) }?.takeIf { it.isDirectory }

    private fun patch(context: Context, uri: Uri, profiles: List<RomHackProfile>): Status {
        val patchName = DocumentFile.fromSingleUri(context, uri)?.name.orEmpty()
        val stem = patchName.substringBeforeLast('.')
            .replace(Regex("""[\\/:*?"<>|\p{C}]"""), "_")
            .take(80).trim(' ', '.').ifEmpty { "Patched ROM" }

        val spoolFile = spoolPatch(context, uri)
        var keepSpool = false
        try {
            val header = RomPatcher.inspect(spoolFile)
            if (!header.format.identifiesSource) {
                pendingPatch.set(PendingPatch(spoolFile, stem))
                keepSpool = true
                return Status.ChooseBase(patchName.ifBlank { "this patch" })
            }
            if (SettingsManager(context).romsFolderUri == null) {
                return Status.Failed("Choose a ROM folder containing the base ROM first.")
            }
            val root = linkedRoot(context)
                ?: return Status.Failed("DualDex could not open the linked ROM folder.")
            val candidates = romDocuments(root).map { doc ->
                RomPatcher.BaseRomCandidate(doc, doc.length().takeIf { it > 0 }) {
                    context.contentResolver.openInputStream(doc.uri)
                }
            }
            val match = RomPatcher.findMatchingBaseRomWithBudget(header, candidates, spoolFile.length())
                ?: return Status.Failed("No base ROM matched ${header.sourceSize} bytes and CRC32 %08x.".format(header.sourceCrc32))
            return applyAndSave(context, root, match.bytes, match.entry.name, spoolFile, stem, profiles)
        } finally {
            if (!keepSpool) spoolFile.delete()
        }
    }

    private fun applyAndSave(
        context: Context,
        root: DocumentFile?,
        base: ByteArray,
        baseFileName: String?,
        spoolFile: File,
        stem: String,
        profiles: List<RomHackProfile>
    ): Status {
        // The patched ROM keeps the base ROM's system, so a .gbc base never becomes a .gba.
        val extension = SystemDescriptor.canonicalExtensionFor(baseFileName, SystemId.GBA)
        val outputStem = normalizeOutputStem(stem, extension)
        val result = when (val outcome = RomPatcher.apply(base, spoolFile)) {
            is PatchOutcome.Failure -> return Status.Failed(outcome.reason)
            is PatchOutcome.Success -> outcome
        }
        val linkedOutput = root?.let { saveToFolder(context, it, outputStem, result.outputBytes, extension) }
        if (linkedOutput != null) {
            return saved(linkedOutput.first, linkedOutput.second, root.uri, result.outputBytes, result.sha256, profiles)
        }
        val output = savePrivately(context, outputStem, result.outputBytes, extension)
        return saved(Uri.fromFile(output), output.name, null, result.outputBytes, result.sha256, profiles)
    }

    /**
     * The outcome for a ROM published as [fileName]. That is the name the library and a session will
     * detect it by, and a SAF provider may have chosen another one than was asked for.
     */
    internal fun saved(
        uri: Uri,
        fileName: String,
        linkedFolder: Uri?,
        outputBytes: ByteArray,
        sha256: String,
        profiles: List<RomHackProfile>
    ): Status.Saved {
        val rom = PatchedRom(outputBytes, sha256, fileName)
        return Status.Saved(uri, fileName, linkedFolder, rom.detect(profiles), nextSaveId.incrementAndGet(), rom)
    }

    private fun romDocuments(dir: DocumentFile, depth: Int = 0): Sequence<DocumentFile> = sequence {
        for (doc in dir.listFiles()) {
            val name = doc.name ?: continue
            if (name.startsWith(".")) continue
            if (doc.isDirectory) {
                if (depth < RomScanCache.MAX_DEPTH) yieldAll(romDocuments(doc, depth + 1))
            } else if (doc.isFile && RomScanCache.isRomName(name)) {
                yield(doc)
            }
        }
    }

    // Spool unknown-length SAF streams to disk to enforce the cap and stream patching without loading patch bytes into RAM.
    private fun spoolPatch(context: Context, uri: Uri): File {
        val temporary = File.createTempFile("rom-patch-", ".tmp", context.cacheDir)
        var spooled = false
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Could not open the patch.")
            input.use {
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) throw IOException("Could not read the patch.")
                        total += count
                        if (total > RomPatcher.MAX_PATCH_BYTES) {
                            throw PatchException(
                                "Patch exceeds the ${RomPatcher.MAX_PATCH_BYTES / (1024 * 1024)} MiB size limit."
                            )
                        }
                        output.write(buffer, 0, count)
                    }
                    output.flush()
                }
            }
            spooled = true
            return temporary
        } finally {
            if (!spooled) temporary.delete()
        }
    }

    /**
     * Drops a trailing ROM extension of the output's own system from a patch-derived stem
     * (`PolishedCrystal.gbc.bps` -> `PolishedCrystal`, not `PolishedCrystal.gbc.gbc`). The stem is
     * kept as is when nothing would remain.
     */
    internal fun normalizeOutputStem(rawStem: String, extension: String): String {
        val dot = rawStem.lastIndexOf('.')
        if (dot <= 0) return rawStem
        val trailing = SystemDescriptor.fromExtension(rawStem.substring(dot + 1)) ?: return rawStem
        if (trailing.canonicalExtension != normalizedExtension(extension)) return rawStem
        return rawStem.substring(0, dot).trim(' ', '.').ifEmpty { rawStem }
    }

    /** Canonical extension for a known ROM [extension]; anything unrecognized falls back to GBA. */
    internal fun normalizedExtension(extension: String): String =
        SystemDescriptor.fromExtension(extension)?.canonicalExtension ?: SystemDescriptor.forSystem(SystemId.GBA).canonicalExtension

    internal fun outputNames(
        stem: String,
        extension: String = SystemDescriptor.forSystem(SystemId.GBA).canonicalExtension
    ): Sequence<String> {
        val ext = normalizedExtension(extension)
        return generateSequence(0) { it + 1 }.map {
            if (it == 0) "$stem.$ext" else "$stem ($it).$ext"
        }
    }

    internal fun stagingFileName(uniqueToken: String): String = ".dualdex_patch_${uniqueToken}.tmp"

    internal fun isStagingFileName(name: String): Boolean =
        name.startsWith(".dualdex_patch_") && name.endsWith(".tmp", ignoreCase = true)

    /**
     * Stages the patched ROM under a non-ROM `.tmp` filename, writes + flushes completely,
     * and atomically publishes it to `<stem>.<extension>` via rename only after writing succeeds.
     * Returns null (cleaning up staging) if the provider does not support safe staged rename.
     */
    internal fun publishStagedDocument(
        target: SafDocumentTarget,
        stem: String,
        bytes: ByteArray,
        uniqueToken: String = UUID.randomUUID().toString().replace("-", ""),
        extension: String = SystemDescriptor.forSystem(SystemId.GBA).canonicalExtension
    ): StagedDocument? {
        val normalizedExt = normalizedExtension(extension)
        val existing = try {
            if (!target.canWrite()) return null
            target.listEntryNamesAndUris()
        } catch (_: SecurityException) {
            return null
        } catch (_: IllegalStateException) {
            return null
        }
        val existingNames = existing.mapNotNull { it.name?.lowercase() }.toSet()
        val existingUris = existing.map { it.uriString }.toSet()
        val finalTargetName = outputNames(stem, normalizedExt).first { it.lowercase() !in existingNames }
        val stagingName = generateSequence(0) { it + 1 }
            .map { idx -> if (idx == 0) stagingFileName(uniqueToken) else stagingFileName("${uniqueToken}_$idx") }
            .first { it.lowercase() !in existingNames }

        val staged = try {
            target.createStagingDocument(stagingName)
        } catch (_: SecurityException) {
            null
        } catch (_: IllegalStateException) {
            null
        } ?: return null

        if (staged.uriString in existingUris) return null
        val actualStagingName = staged.name
        if (actualStagingName.isNullOrBlank() || RomScanCache.isRomName(actualStagingName)) {
            runCatching { target.deleteDocument(staged.uriString) }
            return null
        }

        var publishedUri: String? = null
        try {
            target.writeAll(staged.uriString, bytes)
            val renamed = target.renameDocument(staged.uriString, finalTargetName) ?: return null
            val actualFinalName = renamed.name?.takeIf {
                !it.startsWith(".") &&
                    SystemDescriptor.fromFilename(it)?.canonicalExtension == normalizedExt &&
                    !isStagingFileName(it)
            } ?: run {
                if (renamed.uriString !in existingUris) {
                    runCatching { target.deleteDocument(renamed.uriString) }
                }
                return null
            }
            publishedUri = renamed.uriString
            return StagedDocument(renamed.uriString, actualFinalName)
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        } catch (_: UnsupportedOperationException) {
            return null
        } catch (_: IllegalStateException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        } finally {
            if (publishedUri == null) {
                runCatching { target.deleteDocument(staged.uriString) }
            }
        }
    }

    private class AndroidSafDocumentTarget(
        private val context: Context,
        private val root: DocumentFile
    ) : SafDocumentTarget {
        private val createdDocs = mutableMapOf<String, DocumentFile>()

        override fun canWrite(): Boolean = try {
            root.canWrite()
        } catch (_: SecurityException) {
            false
        }

        override fun listEntryNamesAndUris(): List<StagedDocument> =
            root.listFiles().map { StagedDocument(it.uri.toString(), it.name) }

        override fun createStagingDocument(displayName: String): StagedDocument? {
            val doc = root.createFile("application/octet-stream", displayName) ?: return null
            val uriString = doc.uri.toString()
            createdDocs[uriString] = doc
            return StagedDocument(uriString, doc.name)
        }

        override fun writeAll(uriString: String, bytes: ByteArray) {
            val docUri = Uri.parse(uriString)
            val stream = context.contentResolver.openOutputStream(docUri, "w")
                ?: throw IOException("Could not open staged SAF document for writing.")
            writeAllAndSync(stream, bytes)
        }

        override fun renameDocument(uriString: String, targetName: String): StagedDocument? {
            val docUri = Uri.parse(uriString)
            val renamedUri = DocumentsContract.renameDocument(context.contentResolver, docUri, targetName)
                ?: return null
            val renamedName = DocumentFile.fromSingleUri(context, renamedUri)?.name
            return StagedDocument(renamedUri.toString(), renamedName)
        }

        override fun deleteDocument(uriString: String): Boolean {
            val tracked = createdDocs.remove(uriString)
            if (tracked != null && tracked.delete()) return true
            val docUri = Uri.parse(uriString)
            if (DocumentFile.fromSingleUri(context, docUri)?.delete() == true) return true
            return runCatching { DocumentsContract.deleteDocument(context.contentResolver, docUri) }.getOrDefault(false)
        }
    }

    internal interface PrivateFileOps {
        fun forceFile(channel: FileChannel)
        fun atomicMove(source: Path, target: Path)
        fun forceDir(dir: Path)
    }

    internal object DefaultPrivateFileOps : PrivateFileOps {
        override fun forceFile(channel: FileChannel) {
            channel.force(true)
        }

        override fun atomicMove(source: Path, target: Path) {
            Files.move(
                source,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        }

        override fun forceDir(dir: Path) {
            FileChannel.open(dir, StandardOpenOption.READ).use { dirChannel ->
                dirChannel.force(true)
            }
        }
    }

    internal fun writeAllAndSync(
        out: OutputStream,
        bytes: ByteArray,
        syncFd: (FileDescriptor) -> Unit = { it.sync() }
    ) {
        out.use { stream ->
            stream.write(bytes)
            stream.flush()
            (stream as? FileOutputStream)?.fd?.let(syncFd)
        }
    }

    private fun saveToFolder(
        context: Context,
        root: DocumentFile,
        stem: String,
        bytes: ByteArray,
        extension: String = SystemDescriptor.forSystem(SystemId.GBA).canonicalExtension
    ): Pair<Uri, String>? {
        val published = publishStagedDocument(
            AndroidSafDocumentTarget(context, root), stem, bytes, extension = extension
        ) ?: return null
        val name = published.name ?: return null
        return Uri.parse(published.uriString) to name
    }

    internal fun writeAtomicallyTo(
        dest: File,
        bytes: ByteArray,
        fileOps: PrivateFileOps = DefaultPrivateFileOps
    ) {
        if (bytes.isEmpty()) throw IOException("Refusing to write empty patched ROM.")
        val parent = dest.parentFile ?: throw IOException("Patched ROM destination has no parent directory.")
        if (!parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Could not create DualDex’s patched ROM folder.")
        }
        if (!parent.isDirectory) {
            throw IOException("Patched ROM destination parent is not a directory.")
        }
        val tmp = File(parent, "${dest.name}.tmp")
        try {
            FileChannel.open(
                tmp.toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
            ).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) {
                    channel.write(buffer)
                }
                fileOps.forceFile(channel)
            }
            fileOps.atomicMove(tmp.toPath(), dest.toPath())
            fileOps.forceDir(parent.toPath())
        } finally {
            runCatching { Files.deleteIfExists(tmp.toPath()) }
        }
    }

    internal fun savePrivatelyToDir(
        dir: File,
        stem: String,
        bytes: ByteArray,
        fileOps: PrivateFileOps = DefaultPrivateFileOps,
        extension: String = SystemDescriptor.forSystem(SystemId.GBA).canonicalExtension
    ): File {
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("Could not create DualDex’s patched ROM folder.")
        }
        if (!dir.isDirectory) {
            throw IOException("DualDex’s patched ROM path is not a directory.")
        }
        val existingNames = dir.listFiles()?.map { it.name.lowercase() }?.toSet().orEmpty()
        val targetName = outputNames(stem, extension).first {
            val lower = it.lowercase()
            lower !in existingNames && "$lower.tmp" !in existingNames
        }
        val output = File(dir, targetName)
        writeAtomicallyTo(output, bytes, fileOps)
        return output
    }

    private fun savePrivately(
        context: Context,
        stem: String,
        bytes: ByteArray,
        extension: String = SystemDescriptor.forSystem(SystemId.GBA).canonicalExtension
    ): File = savePrivatelyToDir(File(context.filesDir, "patched_roms"), stem, bytes, extension = extension)
}
