package com.dualdex.backup

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Last backup and last restore outcome, for Copy Diagnostics. The API accepts only fixed event
 * names and numbers, so it cannot hold file names, paths, ROM hashes or exception text.
 *
 * No event claims cloud protection: the app cannot see whether Android stored the data. After any
 * refusal or failure, the previous cloud copy may be gone too (issue #194).
 */
class CloudBackupStatus(filesDir: File, private val now: () -> Long = System::currentTimeMillis) {
    enum class Event(val restore: Boolean, val summary: String) {
        CLOUD_PREPARED(false, "cloud snapshot handed to Android"),
        CLOUD_PREPARED_PARTIAL(false, "cloud snapshot handed to Android with some items left out"),
        CLOUD_NOTHING_TO_BACK_UP(false, "nothing to back up"),
        CLOUD_REFUSED_UNENCRYPTED(false, "refused: transport is not encrypted"),
        CLOUD_REFUSED_OVER_BUDGET(false, "refused: battery saves exceed the cloud quota; use Export / Backup All Saves"),
        CLOUD_REFUSED_TOO_MANY_FILES(false, "refused: too many battery saves for one snapshot; use Export / Backup All Saves"),
        CLOUD_FAILED(false, "failed; earlier cloud copy may be lost"),
        CLOUD_QUOTA_EXCEEDED(false, "rejected by Android: over quota; earlier cloud copy may be lost"),
        DEVICE_TRANSFER_PREPARED(false, "device transfer handed to Android"),
        DEVICE_TRANSFER_FAILED(false, "device transfer failed"),
        RESTORE_PENDING_IMPORT(true, "restored saves are staged and not yet imported"),
        RESTORE_IMPORTED(true, "restored saves imported"),
        RESTORE_REJECTED(true, "restored snapshot failed validation and was not imported"),
        RESTORE_DISCARDED(true, "staged restore discarded by the user"),
        RESTORE_FILES_WRITTEN(true, "device-transfer files restored"),
        RESTORE_FILES_INCOMPLETE(true, "device-transfer restore incomplete; some files could not be kept")
    }

    data class Record(val event: Event, val atMs: Long, val counts: Map<String, Long>)

    private val file = File(filesDir, FILE_NAME)

    /**
     * Diagnostics must never break a backup or restore, so write errors are ignored. Nothing is
     * written through a link: the temp file has a fresh name and is created exclusively.
     */
    fun record(event: Event, vararg counts: Pair<Count, Long>) {
        var temp: Path? = null
        runCatching {
            CloudBackupSnapshotCodec.requireNoSymlinks(file.absoluteFile.parentFile!!, file)
            val root = load()
            root.put(slot(event.restore), JSONObject().apply {
                put("event", event.name)
                put("atMs", now())
                put("counts", JSONObject().apply { counts.forEach { (key, value) -> put(key.name, value) } })
            })
            val staged = Files.createTempFile(file.absoluteFile.parentFile!!.toPath(), "$FILE_NAME.", ".tmp").also { temp = it }
            Files.write(staged, root.toString().toByteArray(), StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
            Files.move(staged, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        temp?.let { runCatching { Files.deleteIfExists(it) } } // Already gone after a successful move.
    }

    fun last(restore: Boolean): Record? = runCatching {
        val item = load().getJSONObject(slot(restore))
        val counts = item.getJSONObject("counts")
        Record(
            Event.valueOf(item.getString("event")), item.getLong("atMs"),
            Count.entries.filter { counts.has(it.name) }.associate { it.name to counts.getLong(it.name) }
        )
    }.getOrNull()

    /** One line of fixed text and numbers. */
    fun diagnosticsSummary(): String = listOfNotNull(last(restore = false), last(restore = true))
        .joinToString("; ") { record ->
            val counts = record.counts.entries.joinToString(", ") { "${it.key.lowercase()}=${it.value}" }
            record.event.summary + if (counts.isEmpty()) "" else " ($counts)"
        }.ifEmpty { "not recorded" }

    enum class Count { FILES, ROMS, BYTES, QUOTA_BYTES, LEFT_OUT, UNPROTECTED_ROMS, KEPT_LOCAL, NOT_KEPT, IMPORTED, PENDING, CONFLICTS, REJECTED }

    private fun slot(restore: Boolean) = if (restore) "restore" else "backup"
    private fun load(): JSONObject = runCatching {
        val bytes = Files.newInputStream(file.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { it.readBytes() }
        JSONObject(String(bytes, Charsets.UTF_8))
    }.getOrDefault(JSONObject())

    companion object {
        const val FILE_NAME = "cloud_backup_status.json"
    }
}
