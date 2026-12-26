package com.dualdex.library

import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackProfile
import com.dualdex.system.SystemDescriptor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * One scanned ROM's verdict. Valid only while [size], [mtime] and [fileName] still match the file:
 * the name decides the system and can decide the profile, and a document keeps its URI when renamed.
 */
data class ScanVerdict(
    val path: String,
    val size: Long,
    val mtime: Long,
    val sha256: String,
    val status: RomCompatibilityStatus,
    val profileName: String,
    val fileName: String
)

/**
 * Per-file scan verdicts keyed by path and invalidated by size, mtime or name, so a rescan only hashes
 * new or changed ROMs. Profile changes invalidate all verdicts. Persisted as one small JSON file.
 */
class RomScanCache(private val file: File, profiles: List<RomHackProfile>) {
    private val profileFingerprint = fingerprint(profiles)
    private val entries = mutableMapOf<String, ScanVerdict>()

    init {
        runCatching {
            if (file.exists()) {
                val json = JSONObject(file.readText())
                if (json.optInt("version") != FORMAT_VERSION ||
                    json.optString("profileFingerprint") != profileFingerprint) return@runCatching
                val cached = json.getJSONObject("entries")
                for (key in cached.keys()) {
                    runCatching {
                        val o = cached.getJSONObject(key)
                        val status = RomCompatibilityStatus.valueOf(o.getString("status"))
                        entries[key] = ScanVerdict(
                            key,
                            o.getLong("size"),
                            o.getLong("mtime"),
                            o.getString("sha256"),
                            status,
                            o.optString("profile"),
                            o.getString("name")
                        )
                    }
                }
            }
        }
    }

    fun lookup(path: String, size: Long, mtime: Long, fileName: String): ScanVerdict? =
        entries[path]?.takeIf {
            it.size == size && it.mtime == mtime && it.fileName.equals(fileName, ignoreCase = true)
        }

    fun put(verdict: ScanVerdict) { entries[verdict.path] = verdict }

    fun remove(path: String) { entries.remove(path) }

    /** Drop entries for files that no longer exist in the scan, then write to disk. */
    fun retainAndSave(seenPaths: Set<String>) {
        entries.keys.retainAll(seenPaths)
        val json = JSONObject()
        entries.values.forEach {
            json.put(it.path, JSONObject()
                .put("size", it.size).put("mtime", it.mtime).put("sha256", it.sha256)
                .put("status", it.status.name).put("profile", it.profileName).put("name", it.fileName))
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(JSONObject().put("version", FORMAT_VERSION).put("profileFingerprint", profileFingerprint).put("entries", json).toString())
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    companion object {
        // Profile order is significant: detection chooses the first matching profile.
        internal fun fingerprint(profiles: List<RomHackProfile>): String {
            val identity = JSONArray(profiles.map { p ->
                JSONArray(listOf(
                    p.id, p.name, p.baseGame, p.system.id, JSONArray(p.gameCodes), JSONArray(p.headerTitles),
                    JSONArray(p.sha256Hashes.map { it.lowercase() }.sorted()), p.gameDataPackId,
                    p.isVerified, p.memoryLayoutVerified, p.interactiveControlsVerified,
                    p.battleStateReadVerified, p.battleUiVerified, p.commandCursorVerified,
                    p.moveCursorVerified, p.partyCursorVerified, p.moveSelectionVerified,
                    p.partySwitchVerified, p.partyActionMenuVerified
                ))
            }).toString()
            return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

        /** 2: GB, GBC and NDS ROMs are no longer matched to GBA profiles, so older verdicts are dropped. Entries also need their file name. */
        const val FORMAT_VERSION = 2
        const val MAX_DEPTH = 3
        fun isRomName(name: String): Boolean = SystemDescriptor.isSupportedRomFilename(name)
    }
}
