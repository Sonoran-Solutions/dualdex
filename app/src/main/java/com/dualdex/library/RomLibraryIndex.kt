package com.dualdex.library

import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Library system chips. [systems] is empty for the chip that filters nothing. */
enum class LibrarySystemFilter(val label: String, val systems: Set<SystemId>) {
    ALL("All", emptySet()),
    GBA("GBA", setOf(SystemId.GBA)),
    GB_GBC("GB/GBC", setOf(SystemId.GB, SystemId.GBC)),
    NDS("NDS", setOf(SystemId.NDS))
}

/** Library chips by what a ROM was recognized as. A ROM that is neither known nor a hack shows only in [ALL]. */
enum class LibraryProfileFilter(val label: String) { ALL("All"), VANILLA("Vanilla"), ROM_HACKS("ROM Hacks") }

enum class LibrarySortOrder(val label: String) { RECENT("Recent"), NAME("Name"), SYSTEM("System") }

/** What the library list is narrowed to. Favorites come first in every [sort]. */
data class LibraryFilterState(
    val query: String = "",
    val system: LibrarySystemFilter = LibrarySystemFilter.ALL,
    val profile: LibraryProfileFilter = LibraryProfileFilter.ALL,
    val favoritesOnly: Boolean = false,
    val sort: LibrarySortOrder = LibrarySortOrder.NAME
) {
    fun apply(entries: List<RomLibraryIndex.AnnotatedLibraryEntry>): List<RomLibraryIndex.AnnotatedLibraryEntry> {
        val needle = query.trim()
        return entries.filter { item ->
            (!favoritesOnly || item.isFavorite) &&
                (system.systems.isEmpty() || item.system in system.systems) &&
                (profile == LibraryProfileFilter.ALL || item.profileGroup == profile) &&
                (needle.isEmpty() || listOfNotNull(item.entry.title, item.entry.fileName, item.hackVersionLabel)
                    .any { it.contains(needle, ignoreCase = true) })
        }.sortedWith(ORDER.getValue(sort))
    }

    private companion object {
        val BY_NAME = compareBy<RomLibraryIndex.AnnotatedLibraryEntry>(
            { it.entry.title.lowercase(Locale.US) },
            { it.entry.fileName.lowercase(Locale.US) },
            { it.entry.uriString }
        )
        val FAVORITES_FIRST = compareByDescending<RomLibraryIndex.AnnotatedLibraryEntry> { it.isFavorite }
        val ORDER = mapOf(
            LibrarySortOrder.RECENT to FAVORITES_FIRST.thenByDescending { it.lastPlayedAtMs ?: 0L }.then(BY_NAME),
            LibrarySortOrder.NAME to FAVORITES_FIRST.then(BY_NAME),
            LibrarySortOrder.SYSTEM to FAVORITES_FIRST.thenBy { it.system?.ordinal ?: Int.MAX_VALUE }.then(BY_NAME)
        )
    }
}

/**
 * Pure-JVM library indexing, duplicate SHA-256 detection, compatibility badge formatting,
 * last-played timestamp serialization/formatting, and stale URI pruning helpers.
 */
object RomLibraryIndex {

    data class LibraryEntryInput(
        val title: String,
        val fileName: String,
        val uriString: String,
        val sizeFormatted: String,
        val status: RomCompatibilityStatus?,
        val sha256: String,
        val profileName: String
    )

    data class AnnotatedLibraryEntry(
        val entry: LibraryEntryInput,
        val normalizedSha256: String,
        val isDuplicate: Boolean,
        val duplicateCount: Int,
        val compatibilityBadge: String,
        val hackVersionLabel: String?,
        val lastPlayedAtMs: Long?,
        val lastPlayedLabel: String?,
        val system: SystemId?,
        val isFavorite: Boolean,
        /** [LibraryProfileFilter.VANILLA], [LibraryProfileFilter.ROM_HACKS], or null when neither is known. */
        val profileGroup: LibraryProfileFilter?
    )

    data class DuplicateGroup(
        val sha256: String,
        val entries: List<LibraryEntryInput>
    )

    /** Normalizes a SHA-256 hex digest for case-insensitive matching; returns `""` when blank. */
    fun normalizeSha256(sha256: String?): String =
        sha256?.trim()?.lowercase(Locale.US).orEmpty()

    /**
     * Merges scanned ROM records across linked folder, private patched storage, and persisted
     * single-document URIs while preserving distinct URIs that share the same SHA-256 so the
     * Library can display an inline `Duplicate` indicator without deleting user files.
     *
     * Ordering is deterministic by lowercase title, lowercase filename, and URI.
     */
    internal fun mergeUniqueUriRecords(
        vararg groups: List<ScannedRomRecord>
    ): List<ScannedRomRecord> {
        val seenUris = HashSet<String>()
        val merged = ArrayList<ScannedRomRecord>()
        for (group in groups) {
            for (record in group) {
                if (record.uriString.isBlank()) continue
                if (seenUris.add(record.uriString)) {
                    merged += record
                }
            }
        }
        return merged.sortedWith(
            compareBy<ScannedRomRecord>(
                { it.title.lowercase(Locale.US) },
                { it.fileName.lowercase(Locale.US) },
                { it.uriString }
            )
        )
    }

    /**
     * Groups entries that share the same non-empty SHA-256 across at least two distinct URIs.
     * Preserves deterministic ordering within each group and across groups.
     */
    fun groupDuplicatesBySha256(entries: List<LibraryEntryInput>): List<DuplicateGroup> {
        val sorted = entries.sortedWith(
            compareBy<LibraryEntryInput>(
                { it.title.lowercase(Locale.US) },
                { it.fileName.lowercase(Locale.US) },
                { it.uriString }
            )
        )
        val byHash = LinkedHashMap<String, MutableList<LibraryEntryInput>>()
        for (entry in sorted) {
            val hash = normalizeSha256(entry.sha256)
            if (hash.isEmpty()) continue
            val bucket = byHash.getOrPut(hash) { ArrayList() }
            if (bucket.none { it.uriString == entry.uriString }) {
                bucket += entry
            }
        }
        return byHash.entries
            .filter { it.value.size > 1 }
            .map { (hash, list) -> DuplicateGroup(sha256 = hash, entries = list) }
    }

    fun duplicateSha256Set(entries: List<LibraryEntryInput>): Set<String> =
        groupDuplicatesBySha256(entries).mapTo(LinkedHashSet()) { it.sha256 }

    fun annotate(
        entries: List<LibraryEntryInput>,
        lastPlayedLookup: (uriString: String, normalizedSha256: String) -> Long?,
        nowMs: Long = System.currentTimeMillis(),
        locale: Locale = Locale.US,
        timeZone: TimeZone = TimeZone.getDefault(),
        isFavorite: (uriString: String, normalizedSha256: String) -> Boolean = { _, _ -> false }
    ): List<AnnotatedLibraryEntry> {
        val sorted = entries.sortedWith(
            compareBy<LibraryEntryInput>(
                { it.title.lowercase(Locale.US) },
                { it.fileName.lowercase(Locale.US) },
                { it.uriString }
            )
        )
        val countsByHash = HashMap<String, Int>()
        val seenUrisByHash = HashMap<String, HashSet<String>>()
        for (entry in sorted) {
            val hash = normalizeSha256(entry.sha256)
            if (hash.isEmpty()) continue
            val uriSet = seenUrisByHash.getOrPut(hash) { HashSet() }
            if (uriSet.add(entry.uriString)) {
                countsByHash[hash] = (countsByHash[hash] ?: 0) + 1
            }
        }
        return sorted.map { entry ->
            val hash = normalizeSha256(entry.sha256)
            val count = if (hash.isEmpty()) 1 else (countsByHash[hash] ?: 1)
            val playedAt = lastPlayedLookup(entry.uriString, hash)?.takeIf { it > 0L }
            AnnotatedLibraryEntry(
                entry = entry,
                normalizedSha256 = hash,
                isDuplicate = count > 1,
                duplicateCount = count,
                compatibilityBadge = compatibilityBadge(entry.status),
                hackVersionLabel = hackVersionLabel(entry.status, entry.profileName),
                lastPlayedAtMs = playedAt,
                lastPlayedLabel = formatLastPlayed(playedAt, nowMs, locale, timeZone),
                system = SystemDescriptor.fromFilename(entry.fileName)?.id,
                isFavorite = isFavorite(entry.uriString, hash),
                profileGroup = profileGroup(entry.status, entry.profileName)
            )
        }
    }

    /** Short compatibility badge matching `Verified`, `Unverified`, `Unsupported`, or `Not inspected`. */
    fun compatibilityBadge(status: RomCompatibilityStatus?): String = when (status) {
        RomCompatibilityStatus.VERIFIED -> "Verified"
        RomCompatibilityStatus.RECOGNIZED_UNVERIFIED -> "Unverified"
        RomCompatibilityStatus.COMMUNITY_UNVERIFIED -> "Community"
        RomCompatibilityStatus.UNSUPPORTED -> "Unsupported"
        null -> "Not inspected"
    }

    /** Returns the matched hack/profile name & version when available and meaningful. */
    fun hackVersionLabel(status: RomCompatibilityStatus?, profileName: String): String? {
        if (status == RomCompatibilityStatus.UNSUPPORTED) return null
        val trimmed = profileName.trim()
        if (trimmed.isEmpty() || trimmed.equals("Unsupported ROM", ignoreCase = true)) return null
        return trimmed
    }

    /** Names of the bundled `vanilla_*` profiles; the scan keeps only a ROM's profile name. */
    internal val VANILLA_PROFILE_NAMES = setOf(
        "Pokemon Ruby", "Pokemon Sapphire", "Pokemon Emerald", "Pokemon FireRed", "Pokemon LeafGreen"
    )

    /**
     * Whether a ROM was recognized as an original game or as a hack. A ROM recognized by its base
     * game alone, without a profile, is an expanded image of that game: a hack DualDex has no name for.
     */
    fun profileGroup(status: RomCompatibilityStatus?, profileName: String): LibraryProfileFilter? = when {
        status == null || status == RomCompatibilityStatus.UNSUPPORTED -> null
        profileName.trim() in VANILLA_PROFILE_NAMES -> LibraryProfileFilter.VANILLA
        else -> LibraryProfileFilter.ROM_HACKS
    }

    fun formatLastPlayed(
        lastPlayedAtMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
        locale: Locale = Locale.US,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String? {
        if (lastPlayedAtMs == null || lastPlayedAtMs <= 0L) return null
        val deltaMs = nowMs - lastPlayedAtMs
        if (deltaMs < 0L) {
            val sdf = SimpleDateFormat("MMM d, yyyy", locale).apply { this.timeZone = timeZone }
            return "Played ${sdf.format(Date(lastPlayedAtMs))}"
        }
        val minuteMs = 60_000L
        val hourMs = 60L * minuteMs
        val dayMs = 24L * hourMs
        return when {
            deltaMs < minuteMs -> "Played just now"
            deltaMs < hourMs -> "Played ${deltaMs / minuteMs}m ago"
            deltaMs < dayMs -> "Played ${deltaMs / hourMs}h ago"
            deltaMs < 2L * dayMs -> "Played yesterday"
            deltaMs < 7L * dayMs -> "Played ${deltaMs / dayMs}d ago"
            else -> {
                val sdf = SimpleDateFormat("MMM d, yyyy", locale).apply { this.timeZone = timeZone }
                "Played ${sdf.format(Date(lastPlayedAtMs))}"
            }
        }
    }

    // ---------------------------------------------------------
    // Clean, bounded serialization for persisted URIs & lastPlayedAtMs
    // ---------------------------------------------------------

    private const val MAX_LAST_PLAYED_ENTRIES = 256

    fun parseLastPlayedMap(rawJson: String?): Map<String, Long> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(rawJson)
            val result = LinkedHashMap<String, Long>()
            for (key in obj.keys()) {
                val cleanKey = key.trim()
                val ts = obj.optLong(key, -1L)
                if (cleanKey.isNotEmpty() && ts > 0L) {
                    result[cleanKey] = ts
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    fun encodeLastPlayedMap(map: Map<String, Long>): String {
        val entries = map.entries
            .filter { it.key.isNotBlank() && it.value > 0L }
            .sortedWith(
                compareByDescending<Map.Entry<String, Long>> { it.value }
                    .thenBy { it.key }
            )
            .take(MAX_LAST_PLAYED_ENTRIES)
        val obj = JSONObject()
        for ((k, v) in entries) {
            obj.put(k, v)
        }
        return obj.toString()
    }

    /**
     * [favorites] with the ROM pinned or unpinned. A hashed ROM is stored by SHA-256 so the pin
     * survives a moved or renamed file; unpinning drops both keys.
     */
    fun withFavorite(favorites: Set<String>, uriString: String, sha256: String?, favorite: Boolean): Set<String> {
        val hashKey = lastPlayedKeyForSha256(sha256)
        val uriKey = lastPlayedKeyForUri(uriString)
        val cleared = favorites - setOfNotNull(hashKey, uriKey)
        return if (favorite) cleared + setOfNotNull(hashKey ?: uriKey) else cleared
    }

    fun isFavorite(favorites: Set<String>, uriString: String, sha256: String?): Boolean =
        lastPlayedKeyForSha256(sha256)?.let { it in favorites } == true ||
            lastPlayedKeyForUri(uriString)?.let { it in favorites } == true

    fun lastPlayedKeyForSha256(sha256: String?): String? =
        normalizeSha256(sha256).takeIf { it.isNotEmpty() }?.let { "sha256:$it" }

    fun lastPlayedKeyForUri(uriString: String?): String? =
        uriString?.trim()?.takeIf { it.isNotEmpty() }?.let { "uri:$it" }

    fun lookupLastPlayed(
        map: Map<String, Long>,
        uriString: String,
        sha256: String?
    ): Long? {
        val byHash = lastPlayedKeyForSha256(sha256)?.let { map[it] }?.takeIf { it > 0L }
        if (byHash != null) return byHash
        return lastPlayedKeyForUri(uriString)?.let { map[it] }?.takeIf { it > 0L }
    }

    fun withRecordedLastPlayed(
        existing: Map<String, Long>,
        uriString: String,
        sha256: String?,
        playedAtMs: Long
    ): Map<String, Long> {
        if (playedAtMs <= 0L) return existing
        val next = LinkedHashMap(existing)
        lastPlayedKeyForSha256(sha256)?.let { next[it] = playedAtMs }
        lastPlayedKeyForUri(uriString)?.let { next[it] = playedAtMs }
        return next
    }

    fun parsePersistedUriList(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(rawJson)
            val seen = LinkedHashSet<String>()
            for (i in 0 until array.length()) {
                val uri = array.optString(i, "").trim()
                if (uri.isNotEmpty()) seen += uri
            }
            seen.toList()
        }.getOrDefault(emptyList())
    }

    fun encodePersistedUriList(uris: Collection<String>): String {
        val array = JSONArray()
        val seen = LinkedHashSet<String>()
        for (uri in uris) {
            val trimmed = uri.trim()
            if (trimmed.isNotEmpty() && seen.add(trimmed)) {
                array.put(trimmed)
            }
        }
        return array.toString()
    }

    fun prunePersistedUriList(existing: List<String>, staleUris: Set<String>): List<String> =
        existing.filter { it !in staleUris }
}
