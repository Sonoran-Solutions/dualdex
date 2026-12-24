package com.dualdex.library

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.dualdex.companion.RomItem
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.safeBoolean
import com.dualdex.settings.safeString
import com.dualdex.settings.safeStringSet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Locale

/** Per-ROM library preferences (hidden, favorite, custom name, cover, SteamGridDB key, persisted URIs, last-played). Local only. */
class LibraryPrefs internal constructor(
    private val prefs: SharedPreferences,
    private val isReadOnly: () -> Boolean = { false }
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences("dualdex_library", Context.MODE_PRIVATE),
        isReadOnly = { SettingsManager(context.applicationContext).isSchemaReadOnly }
    )

    private inline fun editIfWritable(block: SharedPreferences.Editor.() -> Unit) {
        if (isReadOnly()) return
        prefs.edit().apply(block).apply()
    }

    fun isHidden(uri: String) = uri in hidden()
    fun hidden(): Set<String> = prefs.safeStringSet("hidden")
    fun setHidden(uri: String, hide: Boolean) {
        val next = hidden().toMutableSet().apply { if (hide) add(uri) else remove(uri) }
        editIfWritable { putStringSet("hidden", next) }
    }

    /** Pinned ROMs, keyed like last-played times; see [RomLibraryIndex.withFavorite]. */
    fun favorites(): Set<String> = prefs.safeStringSet(KEY_FAVORITES)
    fun isFavorite(uri: String, sha256: String?): Boolean = RomLibraryIndex.isFavorite(favorites(), uri, sha256)
    fun setFavorite(uri: String, sha256: String?, favorite: Boolean) {
        val next = RomLibraryIndex.withFavorite(favorites(), uri, sha256, favorite)
        editIfWritable { putStringSet(KEY_FAVORITES, next) }
    }

    fun customName(uri: String): String? = prefs.safeString("name:$uri", null)
    fun setCustomName(uri: String, name: String?) {
        editIfWritable {
            if (name.isNullOrBlank()) remove("name:$uri") else putString("name:$uri", name.trim())
        }
    }

    /** Explicit "play anyway" acknowledgement for an unsupported ROM, keyed by SHA-256. */
    fun isUnsupportedAccepted(sha256: String) = prefs.safeBoolean("accept:$sha256", false)
    fun acceptUnsupported(sha256: String) {
        editIfWritable { putBoolean("accept:$sha256", true) }
    }

    /** User-supplied SteamGridDB API key. Stored only in app-private prefs; never bundled. */
    var steamGridDbKey: String?
        get() = prefs.safeString("steamgriddb_key", null)
        set(value) {
            editIfWritable {
                if (value.isNullOrBlank()) remove("steamgriddb_key") else putString("steamgriddb_key", value.trim())
            }
        }

    fun lastPlayedAtMs(uriString: String, sha256: String? = null): Long? {
        val map = RomLibraryIndex.parseLastPlayedMap(prefs.safeString(KEY_LAST_PLAYED_MAP, null))
        return RomLibraryIndex.lookupLastPlayed(map, uriString, sha256)
    }

    fun recordLastPlayed(uriString: String, sha256: String?, playedAtMs: Long) {
        if (isReadOnly() || playedAtMs <= 0L) return
        val existing = RomLibraryIndex.parseLastPlayedMap(prefs.safeString(KEY_LAST_PLAYED_MAP, null))
        val updated = RomLibraryIndex.withRecordedLastPlayed(existing, uriString, sha256, playedAtMs)
        editIfWritable {
            putString(KEY_LAST_PLAYED_MAP, RomLibraryIndex.encodeLastPlayedMap(updated))
        }
    }

    fun persistedRomUris(): List<String> =
        RomLibraryIndex.parsePersistedUriList(prefs.safeString(KEY_PERSISTED_ROM_URIS, null))

    fun addPersistedRomUri(uriString: String) {
        val trimmed = uriString.trim()
        if (isReadOnly() || trimmed.isEmpty()) return
        val current = persistedRomUris()
        if (trimmed in current) return
        val updated = current + trimmed
        editIfWritable {
            putString(KEY_PERSISTED_ROM_URIS, RomLibraryIndex.encodePersistedUriList(updated))
        }
    }

    fun removePersistedRomUri(uriString: String) {
        prunePersistedRomUris(setOf(uriString))
    }

    fun prunePersistedRomUris(staleUris: Set<String>): Int {
        if (isReadOnly() || staleUris.isEmpty()) return 0
        val current = persistedRomUris()
        val remaining = RomLibraryIndex.prunePersistedUriList(current, staleUris)
        val removed = current.size - remaining.size
        if (removed > 0) {
            editIfWritable {
                putString(KEY_PERSISTED_ROM_URIS, RomLibraryIndex.encodePersistedUriList(remaining))
            }
        }
        return removed
    }

    companion object {
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_LAST_PLAYED_MAP = "last_played_at_ms_json"
        private const val KEY_PERSISTED_ROM_URIS = "persisted_rom_uris_json"
    }
}

internal data class ScannedRomRecord(
    val title: String,
    val fileName: String,
    val uriString: String,
    val sizeBytes: Long,
    val status: RomCompatibilityStatus?,
    val sha256: String,
    val profileName: String
)

/**
 * Single-owner coordinator for post-patch library refreshes.
 * Ensures each distinct [PatchFlow.Status.Saved] outcome triggers at most one scan,
 * resets when a new [PatchFlow.Status.Patching] run starts, and always resolves the
 * target folder URI at refresh time rather than using a stale pre-patch URI.
 */
internal class PatchRefreshTracker(initialHandledSavedKey: Any? = null) {
    private var lastHandledKey: Any? = initialHandledSavedKey

    fun onPatchStatus(
        status: PatchFlow.Status,
        currentFolderUri: () -> String?,
        triggerScan: (currentFolderUri: String?) -> Unit
    ): Boolean = when (status) {
        is PatchFlow.Status.Patching -> onPatching()
        is PatchFlow.Status.Saved -> onSaved(status, currentFolderUri, triggerScan)
        PatchFlow.Status.Idle, is PatchFlow.Status.ChooseBase, is PatchFlow.Status.Failed -> false
    }

    internal fun onPatching(): Boolean {
        lastHandledKey = null
        return false
    }

    internal fun onSaved(
        savedKey: Any,
        currentFolderUri: () -> String?,
        triggerScan: (currentFolderUri: String?) -> Unit
    ): Boolean {
        if (savedKey == lastHandledKey) return false
        lastHandledKey = savedKey
        triggerScan(currentFolderUri())
        return true
    }
}

data class LibraryScanDiagnostics(
    val folderAccessRevoked: Boolean = false,
    val stalePersistedUris: List<String> = emptyList()
) {
    val hasIssues: Boolean
        get() = folderAccessRevoked || stalePersistedUris.isNotEmpty()
}

/** Recursive linked-folder scan, persisted single-ROM scan, and app-private patched ROM enumeration. */
object LibraryScanner {
    const val PATCHED_ROMS_DIR = "patched_roms"

    private val _scanDiagnostics = MutableStateFlow(LibraryScanDiagnostics())
    val scanDiagnostics: StateFlow<LibraryScanDiagnostics> = _scanDiagnostics.asStateFlow()

    fun isRomUriReadable(context: Context, uri: Uri): Boolean {
        return when (uri.scheme) {
            null, "file" -> {
                val path = uri.path ?: uri.toString()
                val file = File(path)
                file.exists() && file.isFile && file.canRead() && file.length() > 0L
            }
            "content" -> runCatching {
                val doc = DocumentFile.fromSingleUri(context, uri)
                if (doc != null && doc.exists() && !doc.canRead()) return@runCatching false
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    stream.read() >= 0
                } ?: false
            }.getOrDefault(false)
            else -> false
        }
    }

    fun scan(context: Context, folder: Uri?, profiles: List<RomHackProfile>): List<RomItem> {
        val cache = RomScanCache(File(context.filesDir, "library_scan_cache.json"), profiles)
        val seen = mutableSetOf<String>()
        var folderAccessRevoked = false

        val linkedRecords = if (folder != null) {
            val root = runCatching {
                DocumentFile.fromTreeUri(context, folder)?.takeIf { it.isDirectory && it.canRead() }
            }.getOrNull()
            if (root != null) {
                val found = mutableListOf<DocumentFile>()
                val collectedOk = runCatching { collect(root, 0, found) }.isSuccess
                if (!collectedOk) {
                    folderAccessRevoked = true
                }
                found.mapNotNull { doc ->
                    val key = doc.uri.toString()
                    seen += key
                    val name = doc.name ?: return@mapNotNull null
                    val verdict = cache.lookup(key, doc.length(), doc.lastModified(), name)
                        ?: runCatching { inspect(context, doc, name, profiles) }.getOrNull()?.also { cache.put(it) }
                    ScannedRomRecord(
                        title = name.substringBeforeLast('.'),
                        fileName = name,
                        uriString = key,
                        sizeBytes = doc.length(),
                        status = verdict?.status,
                        sha256 = verdict?.sha256.orEmpty(),
                        profileName = verdict?.profileName.orEmpty()
                    )
                }
            } else {
                folderAccessRevoked = true
                emptyList()
            }
        } else emptyList()

        val privateRecords = scanPrivateRomDirectory(
            patchedDir = File(context.filesDir, PATCHED_ROMS_DIR),
            cache = cache,
            profiles = profiles,
            seenKeys = seen,
            uriForFile = { Uri.fromFile(it).toString() }
        )

        val stalePersisted = mutableListOf<String>()
        val persistedRecords = mutableListOf<ScannedRomRecord>()
        val libraryPrefs = LibraryPrefs(context)
        for (uriStr in libraryPrefs.persistedRomUris()) {
            if (uriStr in seen) continue
            val uri = runCatching { Uri.parse(uriStr) }.getOrNull()
            if (uri == null || !isRomUriReadable(context, uri)) {
                stalePersisted += uriStr
                continue
            }
            if (uri.scheme == null || uri.scheme == "file") {
                val file = File(uri.path ?: uriStr)
                val size = file.length()
                val mtime = file.lastModified()
                val verdict = cache.lookup(uriStr, size, mtime, file.name)
                    ?: runCatching {
                        val (header, sums) = headerAndChecksums(file.inputStream())
                        val compat = RomHackDetector.detectCompatibilityFromBytes(header, sums.sha256, profiles, file.name, size)
                        ScanVerdict(uriStr, size, mtime, sums.sha256, compat.status, compat.detectedProfile?.name.orEmpty(), file.name)
                    }.getOrNull()?.also { cache.put(it) }
                seen += uriStr
                persistedRecords += ScannedRomRecord(
                    title = file.name.substringBeforeLast('.'),
                    fileName = file.name,
                    uriString = uriStr,
                    sizeBytes = size,
                    status = verdict?.status,
                    sha256 = verdict?.sha256.orEmpty(),
                    profileName = verdict?.profileName.orEmpty()
                )
            } else {
                val doc = runCatching { DocumentFile.fromSingleUri(context, uri) }.getOrNull()
                val name = doc?.name
                if (doc == null || name.isNullOrBlank()) {
                    stalePersisted += uriStr
                    continue
                }
                val size = doc.length()
                val mtime = doc.lastModified()
                val verdict = cache.lookup(uriStr, size, mtime, name)
                    ?: runCatching { inspect(context, doc, name, profiles) }.getOrNull()?.also { cache.put(it) }
                seen += uriStr
                persistedRecords += ScannedRomRecord(
                    title = name.substringBeforeLast('.'),
                    fileName = name,
                    uriString = uriStr,
                    sizeBytes = size,
                    status = verdict?.status,
                    sha256 = verdict?.sha256.orEmpty(),
                    profileName = verdict?.profileName.orEmpty()
                )
            }
        }

        _scanDiagnostics.value = LibraryScanDiagnostics(
            folderAccessRevoked = folderAccessRevoked,
            stalePersistedUris = stalePersisted
        )

        runCatching { cache.retainAndSave(seen) }
        return RomLibraryIndex.mergeUniqueUriRecords(linkedRecords, persistedRecords, privateRecords).map { record ->
            RomItem(
                title = record.title,
                fileName = record.fileName,
                uri = Uri.parse(record.uriString),
                sizeFormatted = formatSize(record.sizeBytes),
                status = record.status,
                sha256 = record.sha256,
                profileName = record.profileName
            )
        }
    }

    internal fun isPrivateRomFileName(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        if (lower.startsWith(".") || lower.endsWith(".tmp") || lower.endsWith(".bak") || lower.endsWith(".pending")) {
            return false
        }
        return RomScanCache.isRomName(name)
    }

    internal fun collectPrivateRomFiles(patchedDir: File, depth: Int = 0): List<File> {
        if (!patchedDir.isDirectory) return emptyList()
        val children = patchedDir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) } ?: return emptyList()
        val out = mutableListOf<File>()
        for (file in children) {
            val name = file.name
            if (name.startsWith(".")) continue
            if (file.isDirectory) {
                if (depth < RomScanCache.MAX_DEPTH) {
                    out += collectPrivateRomFiles(file, depth + 1)
                }
            } else if (file.isFile && file.length() > 0L && isPrivateRomFileName(name)) {
                out += file
            }
        }
        return out
    }

    internal fun scanPrivateRomDirectory(
        patchedDir: File,
        cache: RomScanCache,
        profiles: List<RomHackProfile>,
        seenKeys: MutableSet<String> = mutableSetOf(),
        uriForFile: (File) -> String = { it.toURI().toString() }
    ): List<ScannedRomRecord> {
        val files = collectPrivateRomFiles(patchedDir)
        return files.map { file ->
            val uriString = uriForFile(file)
            seenKeys += uriString
            val size = file.length()
            val mtime = file.lastModified()
            val verdict = cache.lookup(uriString, size, mtime, file.name)
                ?: runCatching {
                    val (header, sums) = headerAndChecksums(file.inputStream())
                    val compat = RomHackDetector.detectCompatibilityFromBytes(header, sums.sha256, profiles, file.name, size)
                    ScanVerdict(uriString, size, mtime, sums.sha256, compat.status, compat.detectedProfile?.name.orEmpty(), file.name)
                }.getOrNull()?.also { cache.put(it) }
            ScannedRomRecord(
                title = file.name.substringBeforeLast('.'),
                fileName = file.name,
                uriString = uriString,
                sizeBytes = size,
                status = verdict?.status,
                sha256 = verdict?.sha256.orEmpty(),
                profileName = verdict?.profileName.orEmpty()
            )
        }
    }

    internal fun mergeAndDeduplicateRoms(
        linkedRoms: List<ScannedRomRecord>,
        privateRoms: List<ScannedRomRecord>
    ): List<ScannedRomRecord> {
        val seenUris = mutableSetOf<String>()
        val seenHashes = mutableSetOf<String>()
        val merged = mutableListOf<ScannedRomRecord>()
        for (record in linkedRoms + privateRoms) {
            if (!seenUris.add(record.uriString)) continue
            val normalizedHash = record.sha256.trim().lowercase(Locale.US)
            if (normalizedHash.isNotEmpty() && !seenHashes.add(normalizedHash)) continue
            merged += record
        }
        return merged.sortedBy { it.title.lowercase(Locale.US) }
    }

    private fun collect(dir: DocumentFile, depth: Int, out: MutableList<DocumentFile>) {
        for (f in dir.listFiles()) {
            val name = f.name ?: continue
            if (name.startsWith(".")) continue
            if (f.isDirectory) {
                if (depth < RomScanCache.MAX_DEPTH) collect(f, depth + 1, out)
            } else if (RomScanCache.isRomName(name)) {
                out += f
            }
        }
    }

    private fun inspect(context: Context, doc: DocumentFile, name: String, profiles: List<RomHackProfile>): ScanVerdict? {
        val (header, sums) = context.contentResolver.openInputStream(doc.uri)?.let(::headerAndChecksums) ?: return null
        val compat = RomHackDetector.detectCompatibilityFromBytes(header, sums.sha256, profiles, name, doc.length())
        // No detected profile (unsupported, or a base-game hack with no profile): no profile name, so
        // the library never labels or searches cover art by the "Unsupported ROM" placeholder.
        val profileName = compat.detectedProfile?.name.orEmpty()
        return ScanVerdict(doc.uri.toString(), doc.length(), doc.lastModified(), sums.sha256, compat.status, profileName, name)
    }

    /** Reads the 192-byte header and checksums the whole stream; [input] is always closed. */
    internal fun headerAndChecksums(input: InputStream): Pair<ByteArray, RomChecksums> = input.use {
        val header = ByteArray(192)
        var read = 0
        while (read < header.size) {
            val n = it.read(header, read, header.size - read)
            if (n < 0) break
            read += n
        }
        header to RomInfo.checksums(SequenceInputStream(header.copyOf(read).inputStream(), it) as InputStream)
    }

    fun formatSize(length: Long): String = if (length >= 1024 * 1024) {
        String.format(Locale.US, "%.1f MB", length / (1024.0 * 1024.0))
    } else "${length / 1024} KB"
}
