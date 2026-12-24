package com.dualdex.chronicle

import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom

/**
 * Writes finished exports. Both entry points enforce [MAX_EXPORT_BYTES] before the first byte.
 *
 * The app itself only uses [writeToStream], through Android's document picker. [writeAtomically] is
 * for directories that this app alone controls, such as its private storage.
 */
object ChronicleFileWriter {
    private val SAFE_NAME = Regex("[A-Za-z0-9_][A-Za-z0-9._-]{0,127}")
    private const val TEMP_ATTEMPTS = 4
    private val random = SecureRandom()

    /** Test seams for interference between the individual steps. */
    internal class Hooks(val afterWrite: (temp: Path) -> Unit = {}, val afterCommit: () -> Unit = {})

    /**
     * Writes [content] for a SAF document (`ContentResolver.openOutputStream`). Nothing is written
     * when the content is too large. The caller owns and closes [output].
     *
     * @return the number of bytes written.
     */
    @Throws(IOException::class)
    fun writeToStream(output: OutputStream, content: String): Int {
        val bytes = encodeBounded(content)
        output.write(bytes)
        output.flush()
        return bytes.size
    }

    /**
     * Atomically creates or replaces [fileName] in the existing [directory].
     *
     * [directory] must be exclusively controlled by this app. All changes, including the final
     * directory sync, go through one open directory handle and never follow symlinks. The temp file's
     * descriptor stays open until after commit or cleanup, so its inode cannot be recycled and a
     * changed `fileKey()` reveals that the name was given to another file before the check.
     *
     * These checks catch accidents and stale files, not an attacker with write access to the
     * directory. Java has no `fstat`, so the key is read from the directory entry right after its
     * exclusive creation under a random name, not from the descriptor. And POSIX has no atomic
     * "verify and rename" or "verify and unlink", so a file swapped in between a check and the
     * following rename or delete would go unnoticed.
     *
     * Fails closed with an [IOException] when the directory or target is a symlink, the target is
     * not a regular file or has other hard links, or the filesystem lacks [SecureDirectoryStream].
     */
    @Throws(IOException::class)
    fun writeAtomically(directory: Path, fileName: String, content: String) =
        writeAtomically(directory, fileName, content, Hooks())

    internal fun writeAtomically(directory: Path, fileName: String, content: String, hooks: Hooks) {
        if (!SAFE_NAME.matches(fileName)) throw IOException("Refusing unsafe export file name")
        val bytes = encodeBounded(content)
        val expectedDir = Files.readAttributes(directory, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (!expectedDir.isDirectory) throw IOException("Export directory is a symlink or not a directory")

        Files.newDirectoryStream(directory).use { stream ->
            val dir = stream as? SecureDirectoryStream<Path>
                ?: throw IOException("This filesystem does not support secure exports")
            val openedDir = dir.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes()
            if (!sameFile(openedDir, expectedDir.fileKey())) throw IOException("Export directory changed")
            // "." is resolved against the open handle, so this syncs the directory that was written to
            // even if its path has been renamed. Opened first: if it cannot be, nothing is written.
            val self = dir.newByteChannel(directory.fileSystem.getPath("."), setOf(StandardOpenOption.READ))
            self.use {
                val directoryChannel = it as? FileChannel ?: throw IOException("Cannot sync the export directory")
                commit(directory, dir, directory.fileSystem.getPath(fileName), bytes, hooks)
                hooks.afterCommit()
                directoryChannel.force(true)
            }
        }
    }

    private fun commit(
        directory: Path,
        dir: SecureDirectoryStream<Path>,
        target: Path,
        bytes: ByteArray,
        hooks: Hooks
    ) {
        requireReplaceable(directory, dir, target)
        val (temp, channel) = createTemp(directory, dir)
        var ownedKey: Any? = null
        var committed = false
        try {
            ownedKey = attributes(dir, temp)?.fileKey() ?: throw IOException("Cannot identify the temporary file")
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            (channel as? FileChannel ?: throw IOException("Cannot sync the export")).force(true)
            hooks.afterWrite(directory.resolve(temp))

            requireOwned(directory, dir, temp, ownedKey, bytes.size)
            requireReplaceable(directory, dir, target)
            dir.move(temp, dir, target)
            committed = true
            requireOwned(directory, dir, target, ownedKey, bytes.size)
        } finally {
            try {
                if (!committed && ownedKey != null && sameFile(attributes(dir, temp), ownedKey)) dir.deleteFile(temp)
            } finally {
                channel.close()
            }
        }
    }

    private fun createTemp(directory: Path, dir: SecureDirectoryStream<Path>): Pair<Path, SeekableByteChannel> {
        val options = setOf<OpenOption>(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
        val ownerOnly = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        repeat(TEMP_ATTEMPTS) {
            val suffix = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            val temp = directory.fileSystem.getPath(".chronicle-$suffix.tmp")
            try {
                return temp to dir.newByteChannel(temp, options, ownerOnly)
            } catch (_: FileAlreadyExistsException) {
                // Someone else owns that name; try another one.
            }
        }
        throw IOException("Cannot create a temporary export file")
    }

    private fun requireReplaceable(directory: Path, dir: SecureDirectoryStream<Path>, target: Path) {
        val existing = attributes(dir, target) ?: return
        if (!existing.isRegularFile) throw IOException("Export target is a symlink or not a regular file")
        requireSingleLink(directory, target, existing.fileKey())
    }

    private fun requireOwned(directory: Path, dir: SecureDirectoryStream<Path>, name: Path, key: Any, size: Int) {
        val current = attributes(dir, name)
        if (!sameFile(current, key) || current?.isRegularFile != true || current.size() != size.toLong()) {
            throw IOException("Export file was changed by another process")
        }
        requireSingleLink(directory, name, key)
    }

    /** The link count is only available by path, so it counts only if it describes the same file. */
    private fun requireSingleLink(directory: Path, name: Path, key: Any?) {
        val unix = try {
            Files.readAttributes(directory.resolve(name), "unix:nlink,fileKey", LinkOption.NOFOLLOW_LINKS)
        } catch (e: UnsupportedOperationException) {
            throw IOException("Cannot verify hard links on this filesystem", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("Cannot verify hard links on this filesystem", e)
        }
        if (key == null || unix["fileKey"] != key) throw IOException("Export file was changed by another process")
        if ((unix["nlink"] as? Number)?.toInt() != 1) throw IOException("Export file has other hard links")
    }

    private fun attributes(dir: SecureDirectoryStream<Path>, name: Path): BasicFileAttributes? = try {
        dir.getFileAttributeView(name, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).readAttributes()
    } catch (_: NoSuchFileException) {
        null
    }

    private fun sameFile(attributes: BasicFileAttributes?, key: Any?): Boolean =
        key != null && attributes?.fileKey() == key
}
