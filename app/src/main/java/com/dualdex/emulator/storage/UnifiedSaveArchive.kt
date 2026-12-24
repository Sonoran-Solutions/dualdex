package com.dualdex.emulator.storage

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One game's cartridge save as a ZIP: `battery.sav`, an optional `battery.rtc` clock and a
 * `manifest.json` naming the ROM and the SHA-256 of each file.
 *
 * An archive to import can come from anywhere, so [read] accepts exactly what [write] produces and
 * refuses everything else. Nothing is ever extracted by entry name.
 */
object UnifiedSaveArchive {
    const val RTC = "battery.rtc"
    const val MANIFEST = "manifest.json"
    private const val FORMAT = "dualdex-game-save"
    private const val VERSION = 1

    /** The largest save of any system DualDex describes (8 MiB, Nintendo DS) plus a clock footer. */
    const val MAX_SAV_BYTES = 8 * 1024 * 1024 + 48
    const val MAX_RTC_BYTES = 4 * 1024
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val MAX_ARCHIVE_BYTES = MAX_SAV_BYTES + MAX_RTC_BYTES + MAX_MANIFEST_BYTES + 64 * 1024
    private val LIMITS = mapOf(
        SaveStateFiles.BATTERY to MAX_SAV_BYTES,
        RTC to MAX_RTC_BYTES,
        MANIFEST to MAX_MANIFEST_BYTES
    )
    private val SHA256 = Regex("[0-9a-f]{64}")

    class Contents(val romSha256: String, val exportedAtMs: Long, val batterySav: ByteArray, val rtc: ByteArray?)

    sealed interface ReadResult {
        class Valid(val contents: Contents) : ReadResult
        data class Rejected(val reason: String) : ReadResult
    }

    private class RejectedException(message: String) : Exception(message)

    fun suggestedFileName(gameTitle: String): String =
        "${gameTitle.replace(Regex("[^a-zA-Z0-9_-]+"), "_").trim('_').take(60).ifEmpty { "game" }}-save.zip"

    @Throws(IOException::class)
    fun write(output: OutputStream, contents: Contents) {
        val romSha256 = contents.romSha256.lowercase()
        require(SHA256.matches(romSha256)) { "ROM SHA-256 is not valid." }
        require(contents.batterySav.size in 1..MAX_SAV_BYTES) { "Battery save size is not supported." }
        require(contents.rtc == null || contents.rtc.size in 1..MAX_RTC_BYTES) { "Clock data size is not supported." }
        val files = listOfNotNull(
            SaveStateFiles.BATTERY to contents.batterySav,
            contents.rtc?.let { RTC to it }
        )
        val manifest = JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("romSha256", romSha256)
            .put("exportedAtMs", contents.exportedAtMs)
            .put("files", JSONArray(files.map { (name, bytes) ->
                JSONObject().put("name", name).put("sizeBytes", bytes.size).put("sha256", sha256(bytes))
            }))
        val zip = ZipOutputStream(output)
        for ((name, bytes) in files + (MANIFEST to manifest.toString(2).toByteArray(Charsets.UTF_8))) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
        zip.finish()
        zip.flush()
    }

    /** The clock file kept beside `battery.sav`, or null when there is none that can be archived. */
    fun readRtc(romDir: File): ByteArray? = try {
        Files.newInputStream(romDir.toPath().resolve(RTC), LinkOption.NOFOLLOW_LINKS)
            .use { readBounded(it, MAX_RTC_BYTES, RTC) }.takeIf { it.isNotEmpty() }
    } catch (_: IOException) {
        null
    } catch (_: RejectedException) {
        null
    }

    fun writeRtc(romDir: File, rtc: ByteArray): Boolean {
        if (rtc.size !in 1..MAX_RTC_BYTES || Files.isSymbolicLink(romDir.toPath())) return false
        return AtomicSaveFile.writeBytes(File(romDir, RTC), rtc)
    }

    /** Fully validates an archive in memory. Every read is bounded, whatever sizes the ZIP claims. */
    fun read(input: InputStream): ReadResult = try {
        val archive = readBounded(input, MAX_ARCHIVE_BYTES, "The archive")
        val listed = readDirectory(archive)
        val files = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val limit = limitFor(entry.name)
                if (files.put(entry.name, readBounded(zip, limit, entry.name)) != null) reject("The archive lists ${entry.name} twice.")
            }
        }
        // A reader that trusts the directory and one that walks the entries must see the same files.
        if (files.keys != listed) reject("The archive's file list does not match its contents.")
        ReadResult.Valid(verify(files))
    } catch (e: RejectedException) {
        ReadResult.Rejected(e.message.orEmpty())
    } catch (_: JSONException) {
        ReadResult.Rejected("The archive's manifest is damaged.")
    } catch (_: IOException) {
        ReadResult.Rejected("The archive is damaged or could not be read.")
    } catch (_: IllegalArgumentException) {
        // ZipInputStream throws this for entry names that are not valid text.
        ReadResult.Rejected("The archive is damaged or could not be read.")
    }

    private fun verify(files: Map<String, ByteArray>): Contents {
        val manifestBytes = files[MANIFEST] ?: reject("The archive has no manifest. It was not made by DualDex.")
        val manifest = JSONObject(String(manifestBytes, Charsets.UTF_8))
        if (manifest.getString("format") != FORMAT) reject("This is not a DualDex game save archive.")
        if (manifest.getInt("version") != VERSION) reject("The archive was made by a different version of DualDex.")
        val romSha256 = manifest.getString("romSha256")
        if (!SHA256.matches(romSha256)) reject("The archive's manifest is damaged.")

        val described = manifest.getJSONArray("files")
        val payload = files - MANIFEST
        val names = (0 until described.length()).map { described.getJSONObject(it).getString("name") }
        if (names.size != payload.size || names.toSet() != payload.keys) {
            reject("The archive's files do not match its manifest.")
        }
        for (i in names.indices) {
            val bytes = payload.getValue(names[i])
            val entry = described.getJSONObject(i)
            if (entry.getLong("sizeBytes") != bytes.size.toLong() || entry.getString("sha256") != sha256(bytes)) {
                reject("${names[i]} does not match its checksum. The archive is damaged or was changed.")
            }
        }
        val sav = payload[SaveStateFiles.BATTERY]
        if (sav == null || sav.isEmpty()) reject("The archive has no battery save.")
        return Contents(romSha256, manifest.optLong("exportedAtMs"), sav, payload[RTC])
    }

    /**
     * Names in the ZIP central directory. [ZipInputStream] does not expose it, and it is the only
     * place an entry is marked as a symlink. Comments and ZIP64 are never written, so are refused.
     */
    private fun readDirectory(zip: ByteArray): Set<String> {
        val end = zip.size - END_SIZE
        if (end < 0 || u32(zip, end) != END_SIGNATURE) reject("This is not a DualDex game save archive.")
        val count = u16(zip, end + 10)
        if (count > LIMITS.size) reject("The archive contains unexpected files.")
        var at = u32(zip, end + 16)
        val names = LinkedHashSet<String>()
        repeat(count) {
            if (at + ENTRY_SIZE > end || u32(zip, at.toInt()) != ENTRY_SIGNATURE) reject("The archive is damaged or could not be read.")
            val entry = at.toInt()
            val nameLength = u16(zip, entry + 28)
            val next = at + ENTRY_SIZE + nameLength + u16(zip, entry + 30) + u16(zip, entry + 32)
            if (next > end) reject("The archive is damaged or could not be read.")
            val name = String(zip, entry + ENTRY_SIZE, nameLength, Charsets.UTF_8)
            val limit = limitFor(name)
            val unixMode = (u32(zip, entry + 38) ushr 16).toInt()
            if (unixMode and UNIX_TYPE_MASK == UNIX_SYMLINK) reject("The archive contains a link, which is not allowed.")
            if (u32(zip, entry + 24) > limit) reject("$name is too large.")
            if (!names.add(name)) reject("The archive lists $name twice.")
            at = next
        }
        if (at != end.toLong()) reject("The archive is damaged or could not be read.")
        return names
    }

    /** Only the three known names pass, which rules out `../`, absolute paths and folders. */
    private fun limitFor(name: String): Int = LIMITS[name] ?: reject("The archive contains unexpected files.")

    private fun readBounded(input: InputStream, limit: Int, what: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toByteArray()
            if (count == 0) throw IOException("Stream returned no data")
            if (out.size() + count > limit) reject("$what is too large.")
            out.write(buffer, 0, count)
        }
    }

    private fun reject(reason: String): Nothing = throw RejectedException(reason)

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8)
    private fun u32(b: ByteArray, at: Int): Long = u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)

    private const val END_SIZE = 22
    private const val END_SIGNATURE = 0x06054b50L
    private const val ENTRY_SIZE = 46
    private const val ENTRY_SIGNATURE = 0x02014b50L
    private const val UNIX_TYPE_MASK = 0xF000
    private const val UNIX_SYMLINK = 0xA000
}
