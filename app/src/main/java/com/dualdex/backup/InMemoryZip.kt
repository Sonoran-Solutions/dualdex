package com.dualdex.backup

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipException

/**
 * Reads STORED entries of a ZIP through its central directory, like `ZipFile`, but from memory. No
 * file is involved, so any exception here is about the bytes: [ZipException], or an unchecked one
 * for an offset outside of them. At most [maxEntries] entries are listed.
 */
internal class InMemoryZip(private val bytes: ByteArray, maxEntries: Int) {
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val headers = HashMap<String, Int>()
    private val base: Int

    /** In directory order, duplicates included. */
    val entries: List<ZipEntry>

    init {
        val latest = bytes.size - END_BYTES
        val end = (latest downTo maxOf(0, latest - MAX_COMMENT_BYTES)).firstOrNull(::isEnd) ?: throw ZipException("No directory")
        var at = end - int32(end + 12)
        base = at - int32(end + 16) // Bytes in front of the archive, which its offsets do not count.
        if (base < 0) throw ZipException("Bad directory offset")
        entries = buildList {
            while (at < end && size < maxEntries) {
                if (uint32(at) != ENTRY_SIGNATURE || uint16(at + 8) and ENCRYPTED != 0) throw ZipException("Bad entry header")
                val nameEnd = at + ENTRY_BYTES + uint16(at + 28)
                val extraEnd = nameEnd + uint16(at + 30)
                val next = extraEnd + uint16(at + 32)
                if (next > end || !isExtraWellFormed(nameEnd, extraEnd)) throw ZipException("Bad entry header size")
                val name = CloudBackupSnapshotCodec.decodeStrictUtf8(bytes.copyOfRange(at + ENTRY_BYTES, nameEnd))
                    ?: throw ZipException("Bad entry name")
                add(ZipEntry(name).also {
                    it.method = uint16(at + 10)
                    it.compressedSize = uint32(at + 20)
                    it.size = uint32(at + 24)
                })
                headers[name] = at
                at = next
            }
        }
    }

    /** Null when there is no such entry. */
    fun open(name: String): InputStream? {
        val header = headers[name] ?: return null
        val local = Math.addExact(base, int32(header + 42))
        if (uint16(header + 10) != ZipEntry.STORED || uint32(local) != LOCAL_SIGNATURE) throw ZipException("Bad entry")
        val start = local + LOCAL_BYTES + uint16(local + 26) + uint16(local + 28)
        val size = int32(header + 20)
        if (size > bytes.size - start) throw ZipException("Entry is cut off")
        return ByteArrayInputStream(bytes, start, size)
    }

    /** Whether the end record at [at] directly follows the directory it describes, and its comment is complete. */
    private fun isEnd(at: Int): Boolean {
        if (uint32(at) != END_SIGNATURE || uint16(at + 20) > bytes.size - at - END_BYTES) return false
        val length = uint32(at + 12)
        return length in ENTRY_BYTES..at && uint32(at - length.toInt()) == ENTRY_SIGNATURE
    }

    /** Whether every block between the offsets, a tag and a size followed by that much data, ends in time. */
    private fun isExtraWellFormed(start: Int, end: Int): Boolean {
        var at = start
        while (at + 4 <= end) at += 4 + uint16(at + 2)
        return at <= end
    }

    private fun uint16(at: Int) = buffer.getShort(at).toInt() and 0xFFFF
    private fun uint32(at: Int) = buffer.getInt(at).toLong() and 0xFFFFFFFFL
    private fun int32(at: Int) = Math.toIntExact(uint32(at))

    private companion object {
        const val LOCAL_SIGNATURE = 0x04034b50L
        const val ENTRY_SIGNATURE = 0x02014b50L
        const val END_SIGNATURE = 0x06054b50L
        const val LOCAL_BYTES = 30
        const val ENTRY_BYTES = 46
        const val END_BYTES = 22
        const val MAX_COMMENT_BYTES = 0xFFFF
        const val ENCRYPTED = 1
    }
}
