package com.dualdex.backup

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/**
 * An open directory whose files are created, renamed and deleted relative to its descriptor. Once it
 * is open, replacing its path with a link cannot redirect any of those operations elsewhere.
 */
internal class AnchoredDirectory private constructor(private val stream: SecureDirectoryStream<Path>) : Closeable {
    override fun close() = stream.close()

    /** Creates a file that must not exist yet. */
    fun create(name: String): FileChannel {
        val channel = stream.newByteChannel(
            component(name), setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
        )
        return channel as? FileChannel ?: channel.close().let { throw IOException("Staged file cannot be synced") }
    }

    /** Reads a file. Fails when [name] is a link. */
    fun read(name: String): InputStream =
        Channels.newInputStream(stream.newByteChannel(component(name), setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)))

    /** Null when [name] does not exist. Describes a link itself, not its target. */
    fun attributes(name: String): BasicFileAttributes? = try {
        view(name).readAttributes()
    } catch (_: NoSuchFileException) {
        null
    }

    fun setModified(name: String, millis: Long) = view(name).setTimes(FileTime.fromMillis(millis), null, null)

    /** Atomic; an existing [newName] is replaced. */
    fun rename(name: String, target: AnchoredDirectory, newName: String) =
        stream.move(component(name), target.stream, component(newName))

    fun deleteIfExists(name: String) = try {
        stream.deleteFile(component(name))
    } catch (_: NoSuchFileException) {
        // Already gone.
    }

    /** Leaves a directory that still holds something, and anything that is not a directory. */
    fun deleteDirectoryIfEmpty(name: String) {
        runCatching { stream.deleteDirectory(component(name)) }
    }

    /** Deletes [name] and everything below it. Links are deleted, never followed. */
    fun deleteTree(name: String) {
        val attributes = attributes(name) ?: return
        if (attributes.isDirectory) {
            open(name).use { child -> child.names().forEach(child::deleteTree) }
            stream.deleteDirectory(component(name))
        } else {
            stream.deleteFile(component(name))
        }
    }

    fun names(): List<String> = // A stream can be listed only once, so each listing opens its own.
        secure(stream.newDirectoryStream(Paths.get("."), LinkOption.NOFOLLOW_LINKS)).use { listing ->
            listing.map { it.fileName.toString() }
        }

    /** Fails when [name] is a link. */
    fun open(name: String) = AnchoredDirectory(secure(stream.newDirectoryStream(component(name), LinkOption.NOFOLLOW_LINKS)))

    /** Whether [directory] still names this open directory. */
    fun isAt(directory: File): Boolean = runCatching {
        val own = stream.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey()
        val named = Files.readAttributes(directory.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()
        own != null && own == named
    }.getOrDefault(false)

    private fun view(name: String) =
        stream.getFileAttributeView(component(name), BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)

    private fun component(name: String): Path {
        if (name.isEmpty() || name == "." || name == ".." || '/' in name) throw IOException("Unsafe file name")
        return Paths.get(name)
    }

    companion object {
        /**
         * Opens [directory], which is [root] or below it, one component at a time without following
         * links. Only the platform's directories above [root] may be links.
         */
        @Throws(IOException::class)
        fun open(root: File, directory: File, create: Boolean = false): AnchoredDirectory {
            CloudBackupSnapshotCodec.requireNoSymlinks(root, directory)
            val base = root.toPath().toAbsolutePath().normalize()
            var path = base.parent ?: throw IOException("Backup storage has no parent directory")
            var current = AnchoredDirectory(secure(Files.newDirectoryStream(path)))
            for (part in path.relativize(directory.toPath().toAbsolutePath())) {
                path = path.resolve(part)
                current = current.use {
                    // There is no way to create a directory relative to a descriptor. The open below still refuses a link.
                    if (create && it.attributes(part.toString()) == null) {
                        try { Files.createDirectory(path) } catch (_: FileAlreadyExistsException) { /* Same result. */ }
                    }
                    it.open(part.toString())
                }
            }
            return current
        }

        private fun secure(stream: java.nio.file.DirectoryStream<Path>): SecureDirectoryStream<Path> {
            if (stream is SecureDirectoryStream<Path>) return stream
            stream.close()
            throw IOException("Storage does not support anchored directories")
        }
    }
}
