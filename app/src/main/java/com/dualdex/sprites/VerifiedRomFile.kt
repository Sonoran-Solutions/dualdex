package com.dualdex.sprites

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * Read-only ROM file whose content was proven to match a SHA-256 through the channel it keeps open.
 *
 * The pathname is never opened again, so replacing it cannot redirect a read. While the whole file
 * is hashed, a digest of every [CHUNK_BYTES] chunk is kept too, and each later read re-checks the
 * chunks it touches. Bytes overwritten in place are therefore refused as well, whatever the file's
 * length and timestamps say. At most one chunk is held in memory at a time.
 */
class VerifiedRomFile private constructor(
    val sha256: String,
    private val channel: FileChannel,
    private val size: Long,
    private val chunkDigests: List<ByteArray>
) : Closeable {
    /** Bounds-checked view of the verified bytes; every read is null once this is closed. */
    val table: GbaRomPointerTable = GbaRomPointerTable.of(size, ::read)

    val isOpen: Boolean get() = channel.isOpen

    override fun close() {
        try {
            channel.close()
        } catch (_: IOException) {
            // Read-only: nothing can be lost.
        }
    }

    private fun read(offset: Long, length: Int): ByteArray? {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val at = offset + done
            val chunk = readChunk((at / CHUNK_BYTES).toInt()) ?: return null
            val from = (at % CHUNK_BYTES).toInt()
            val count = minOf(length - done, chunk.size - from)
            chunk.copyInto(out, done, from, from + count)
            done += count
        }
        return out
    }

    private fun readChunk(index: Int): ByteArray? = try {
        val start = index.toLong() * CHUNK_BYTES
        val bytes = ByteArray(minOf(CHUNK_BYTES.toLong(), size - start).toInt())
        bytes.takeIf {
            readFully(channel, start, ByteBuffer.wrap(it)) &&
                MessageDigest.isEqual(newSha256().digest(it), chunkDigests[index])
        }
    } catch (_: IOException) {
        null // includes a channel closed by a ROM switch while this read was running
    }

    companion object {
        const val CHUNK_BYTES = 64 * 1024

        /**
         * Opens [romFile] and hashes it through the opened channel. Null unless the content matches
         * [sha256] and the file is a regular one of legal size strictly inside [trustedDir], with
         * no symbolic link anywhere below that directory. Links above it (Android's own
         * `/data/user/0`) are the system's and are resolved. Blocks for the whole hash.
         */
        fun open(romFile: File, trustedDir: File, sha256: String): VerifiedRomFile? = try {
            val path = linkFreePath(romFile, trustedDir)
            if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                null
            } else {
                val channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
                var verified: VerifiedRomFile? = null
                try {
                    // Checked again now that the file is open: a parent may have been swapped meanwhile.
                    if (path.toRealPath() == path) verified = verify(channel, sha256.lowercase())
                } finally {
                    if (verified == null) channel.close()
                }
                verified
            }
        } catch (_: IOException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: InvalidPathException) {
            null
        }

        private fun linkFreePath(romFile: File, trustedDir: File): Path? {
            val dir = trustedDir.toPath().toAbsolutePath().normalize()
            val file = romFile.toPath().toAbsolutePath().normalize()
            if (file == dir || !file.startsWith(dir)) return null
            // The parent directory is already real, so any difference is a link in a later component.
            val expected = dir.toRealPath().resolve(dir.relativize(file))
            return expected.takeIf { it.toRealPath() == it }
        }

        private fun verify(channel: FileChannel, sha256: String): VerifiedRomFile? {
            val size = channel.size()
            if (size !in 1L..GbaRomPointerTable.MAX_ROM_BYTES) return null
            val whole = newSha256()
            val chunkDigests = ArrayList<ByteArray>()
            val buffer = ByteBuffer.allocate(CHUNK_BYTES)
            var position = 0L
            while (position < size) {
                buffer.clear()
                buffer.limit(minOf(CHUNK_BYTES.toLong(), size - position).toInt())
                if (!readFully(channel, position, buffer)) return null
                whole.update(buffer.array(), 0, buffer.limit())
                chunkDigests += newSha256().apply { update(buffer.array(), 0, buffer.limit()) }.digest()
                position += buffer.limit()
            }
            val actual = whole.digest().joinToString("") { "%02x".format(it) }
            if (actual != sha256 || channel.size() != size) return null
            return VerifiedRomFile(actual, channel, size, chunkDigests)
        }

        private fun readFully(channel: FileChannel, start: Long, buffer: ByteBuffer): Boolean {
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, start + buffer.position()) < 0) return false
            }
            return true
        }

        private fun newSha256() = MessageDigest.getInstance("SHA-256")
    }
}
