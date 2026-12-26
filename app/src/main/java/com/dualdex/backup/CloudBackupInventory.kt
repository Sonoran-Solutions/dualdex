package com.dualdex.backup

import com.dualdex.emulator.storage.AtomicSaveFile
import com.dualdex.emulator.storage.SaveBackupExporter
import com.dualdex.emulator.storage.SaveStateFiles
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/**
 * Read-only list of files eligible for a cloud snapshot. Call with `SaveStateManager.globalSaveLock`
 * held. Any symlink, unsafe name or unreadable directory throws, so a partial scan is never
 * mistaken for a complete one.
 */
internal class CloudBackupInventory(private val filesDir: File, private val sharedPrefsDir: File) {
    class Result(
        val candidates: List<QuotaBackupSelection.Candidate>,
        val sources: Map<String, CloudBackupSnapshotCodec.Source>,
        /** Battery saves in a folder that is not a ROM SHA-256; they cannot be restored to a ROM. */
        val unassignableSaves: Int,
        /** States this device would never resume at boot, so a restore must not be able to either. */
        val heldBackStates: Int
    )

    private val candidates = mutableListOf<QuotaBackupSelection.Candidate>()
    private val sources = linkedMapOf<String, CloudBackupSnapshotCodec.Source>()

    /** [carriedForward] holds restored saves still awaiting import; live files always win. */
    fun scan(carriedForward: List<CloudBackupSnapshotCodec.Source> = emptyList()): Result {
        var unassignable = 0
        var heldBack = 0
        val saves = File(filesDir, "saves_v2")
        if (exists(saves)) {
            for ((romKey, file) in SaveBackupExporter.collectBackupFiles(saves, includeEmpty = true)) {
                val path = "saves_v2/$romKey/${file.name}"
                val pathClass = QuotaBackupSelection.classify(path)
                if (pathClass == null) {
                    // Recovery copies and undo states are excluded by design.
                    if (file.name == "battery.sav") unassignable++
                    continue
                }
                if (pathClass.category == QuotaBackupSelection.Category.STATE && isBarredFromAutoResume(file)) {
                    heldBack++
                    continue
                }
                addOpaque(path, file)
            }
            // Independent of the saves above: a game's identity record counts even before its first save.
            for (romKey in (saves.list() ?: throw IOException("Unreadable saves directory")).sorted()) {
                val path = "saves_v2/$romKey/${QuotaBackupSelection.METADATA_FILE}"
                val isRomDirectory = Files.isDirectory(File(saves, romKey).toPath(), LinkOption.NOFOLLOW_LINKS)
                if (isRomDirectory && QuotaBackupSelection.classify(path) != null) addValidated(path, File(filesDir, path))
            }
        }
        val nuzlocke = File(filesDir, "nuzlocke")
        if (exists(nuzlocke)) {
            if (!Files.isDirectory(nuzlocke.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("Unsafe Nuzlocke directory")
            val names = nuzlocke.list() ?: throw IOException("Unreadable Nuzlocke directory")
            names.sorted().map { "nuzlocke/$it" }.filter { QuotaBackupSelection.classify(it) != null }
                .forEach { addValidated(it, File(filesDir, it)) }
        }
        addValidated(
            QuotaBackupSelection.LEGACY_CATALOG_PATH, File(sharedPrefsDir, QuotaBackupSelection.LEGACY_CATALOG_FILE)
        )
        for (source in carriedForward) {
            if (source.relativePath in sources) continue
            add(source, valid = true)
        }
        return Result(candidates, sources, unassignable, heldBack)
    }

    /**
     * The `.no_autoload` marker and `resume_barrier` are not in the snapshot. Without them a fresh
     * install would boot into a state they rule out here and roll the battery save back to it.
     */
    private fun isBarredFromAutoResume(state: File): Boolean = AtomicSaveFile.isAutoLoadExcluded(state) ||
        state.lastModified() <= File(state.parentFile, SaveStateFiles.RESUME_BARRIER).lastModified() // 0 when absent

    private fun addOpaque(path: String, file: File) {
        requireRegular(file)
        val limit = QuotaBackupSelection.classify(path)?.category?.maxEntryBytes ?: return
        add(CloudBackupSnapshotCodec.Source(path, file.length(), modified(file)) { read(file, limit) }, valid = true)
    }

    /** Small structured files are read once here, so the validated bytes are the bytes packed. */
    private fun addValidated(path: String, file: File) {
        if (!exists(file)) return
        requireRegular(file)
        val limit = QuotaBackupSelection.classify(path)?.category?.maxEntryBytes ?: return
        val size = file.length()
        val bytes = if (size in 1..limit) read(file, limit) else ByteArray(0)
        add(
            CloudBackupSnapshotCodec.Source(path, if (bytes.isEmpty()) size else bytes.size.toLong(), modified(file)) { bytes },
            valid = bytes.isNotEmpty() && CloudBackupSnapshotCodec.isContentValid(path, bytes)
        )
    }

    private fun add(source: CloudBackupSnapshotCodec.Source, valid: Boolean) {
        sources[source.relativePath] = source
        candidates += QuotaBackupSelection.Candidate(source.relativePath, source.sizeBytes, source.modifiedAtMillis, valid)
    }

    private fun modified(file: File) = file.lastModified().coerceAtLeast(1)

    private fun exists(file: File): Boolean {
        if (Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return true
        if (!Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("Unreadable backup source")
        return false
    }

    private fun requireRegular(file: File) {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("Unsafe backup source")
    }

    private fun read(file: File, limit: Int): ByteArray =
        Files.newInputStream(file.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use {
            CloudBackupSnapshotCodec.readBounded(it, limit)
        }
}
