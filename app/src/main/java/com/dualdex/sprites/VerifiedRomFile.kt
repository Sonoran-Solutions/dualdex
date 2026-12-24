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
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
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
         * no symbolic link at that directory or anywhere below it. Links above it (Android's own
         * `/data/user/0`) are the system's and are resolved. Blocks for the whole hash.
         */
        fun open(romFile: File, trustedDir: File, sha256: String): VerifiedRomFile? = try {
            openLinkFree(romFile, trustedDir)?.let { channel ->
                var verified: VerifiedRomFile? = null
                try {
                    verified = verify(channel, sha256.lowercase())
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

        private fun openLinkFree(romFile: File, trustedDir: File): FileChannel? {
            val dir = trustedDir.toPath().toAbsolutePath().normalize()
            val file = romFile.toPath().toAbsolutePath().normalize()
            if (file == dir || !file.startsWith(dir)) return null
            // Only what lies above the trusted directory is resolved, never the directory itself.
            val parent = dir.parent?.toRealPath() ?: return null
            val names = listOf(dir.fileName) + dir.relativize(file).toList()
            return Files.newDirectoryStream(parent).use { stream ->
                if (stream is SecureDirectoryStream<Path>) openBelow(stream, names) else openByPath(parent, names)
            }
        }

        /**
         * Walks [names] relative to open directory descriptors, following no link. Each step starts
         * from the directory already opened, so renaming or replacing one cannot redirect the walk.
         */
        private fun openBelow(dir: SecureDirectoryStream<Path>, names: List<Path>): FileChannel? {
            val name = names.first()
            if (names.size > 1) {
                return dir.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS).use { openBelow(it, names.drop(1)) }
            }
            val attributes = dir.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!attributes.readAttributes().isRegularFile) return null
            val channel = dir.newByteChannel(name, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))
            if (channel is FileChannel) return channel
            channel.close()
            return null
        }

        /**
         * Fallback for a platform without [SecureDirectoryStream]: every component must be the same
         * link-free directory or file before and after the open. Weaker than [openBelow], since a
         * directory swapped in and back out between the two checks goes unnoticed.
         */
        internal fun openByPath(parent: Path, names: List<Path>): FileChannel? {
            val before = linkFreeKeys(parent, names) ?: return null
            val path = names.fold(parent) { at, name -> at.resolve(name) }
            val channel = FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            var unchanged = false
            try {
                unchanged = linkFreeKeys(parent, names) == before
            } finally {
                if (!unchanged) channel.close()
            }
            return channel.takeIf { unchanged }
        }

        /** Identity of each component, or null unless they are real directories down to a regular file. */
        private fun linkFreeKeys(parent: Path, names: List<Path>): List<Any>? {
            var at = parent
            return names.mapIndexed { i, name ->
                at = at.resolve(name)
                val attributes = Files.readAttributes(at, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                val expectedType = if (i == names.lastIndex) attributes.isRegularFile else attributes.isDirectory
                if (!expectedType) return null
                attributes.fileKey() ?: return null
            }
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
