package com.dualdex.cheats

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CodingErrorAction
import java.nio.file.DirectoryStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

/**
 * Optional per-ROM file storage for [CheatManager]: one JSON file per key in
 * [trustedBase]`/`[directoryName].
 *
 * [trustedBase] is an app-private directory supplied by the platform. Its own path may legitimately
 * contain links (Android's `/data/user/0`), so it is resolved once per call. Below it, the cheat
 * directory is opened once without following links and every open, create, rename and delete is
 * relative to that open directory, so swapping the directory cannot redirect an operation. Links,
 * special files and files with more than one hard link are refused.
 *
 * Writes go to a new randomly named temp file, are synced, then atomically renamed, so a failure
 * leaves the previous file intact. Every problem, including a platform without
 * [SecureDirectoryStream], throws [IOException]; the caller must never treat that as an empty store.
 *
 * Not synchronized: [CheatManager] calls it only while holding its process-wide storage lock.
 */
class CheatStore(private val trustedBase: File, private val directoryName: String = "cheats_v2") {
    init {
        require(directoryName.matches(Regex("[A-Za-z0-9_-]+"))) { "Invalid cheat directory name" }
    }

    /** Test seam: runs after the temp file is synced and before the checks that precede the rename. */
    internal var beforeCommit: () -> Unit = {}

    /** Null only when nothing was ever stored for [key]. */
    @Throws(IOException::class)
    fun read(key: String): String? {
        val name = fileName(key)
        val bytes = withDirectory(create = false) { it.read(name) } ?: return null
        return Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }

    @Throws(IOException::class)
    fun write(key: String, value: String) {
        val name = fileName(key)
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) throw IOException("Cheat data exceeds $MAX_FILE_BYTES bytes")
        withDirectory(create = true) { it.replace(name, bytes) }
    }

    private fun fileName(key: String): String {
        if (!key.matches(KEY)) throw IOException("Invalid cheat storage key")
        return "$key.json"
    }

    /** Null only when the cheat directory does not exist and [create] is false. */
    private fun <T> withDirectory(create: Boolean, block: (Directory) -> T): T? {
        val base = trustedBase.toPath().toRealPath()
        val name = base.fileSystem.getPath(directoryName)
        secure(Files.newDirectoryStream(base)).use { parent ->
            if (create) {
                try {
                    Files.createDirectory(base.resolve(name))
                } catch (_: FileAlreadyExistsException) {
                    // Judged by the open below, which does not follow links.
                }
            }
            val entries = try {
                parent.newDirectoryStream(name, NOFOLLOW_LINKS)
            } catch (e: NoSuchFileException) {
                if (create) throw e else return null
            }
            return entries.use { block(Directory(base.resolve(name), it)) }
        }
    }

    private fun secure(stream: DirectoryStream<Path>): SecureDirectoryStream<Path> {
        if (stream is SecureDirectoryStream<Path>) return stream
        stream.close()
        throw IOException("Race-free directory access is unavailable")
    }

    /** The open cheat directory. [path] is used only to compare identities, never to change files. */
    private inner class Directory(private val path: Path, private val entries: SecureDirectoryStream<Path>) {
        fun read(fileName: String): ByteArray? {
            val file = path.fileSystem.getPath(fileName)
            val key = inspect(file)
            if (key == null) {
                requireAttached()
                return null
            }
            val bytes = entries.newByteChannel(file, setOf<OpenOption>(StandardOpenOption.READ, NOFOLLOW_LINKS))
                .use(::readBounded)
            if (inspect(file) != key) throw IOException("Cheat file was replaced while being read")
            return bytes
        }

        fun replace(fileName: String, bytes: ByteArray) {
            val target = path.fileSystem.getPath(fileName)
            inspect(target)
            val temp = path.fileSystem.getPath(".$fileName.${UUID.randomUUID()}.tmp")
            entries.newByteChannel(
                temp,
                setOf<OpenOption>(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, NOFOLLOW_LINKS),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
            ).use { channel ->
                // Open until the rename and cleanup are done: the kernel can give the inode of a closed,
                // unlinked file to its replacement, which would then have the same fileKey.
                var tempKey: Any? = null
                try {
                    tempKey = attributes(temp)?.fileKey() ?: throw IOException("Cheat temp file has no identity")
                    val buffer = ByteBuffer.wrap(bytes)
                    while (buffer.hasRemaining()) channel.write(buffer)
                    (channel as? FileChannel ?: throw IOException("Cheat file cannot be synced")).force(true)
                    beforeCommit()
                    requireAttached()
                    inspect(target)
                    if (inspect(temp) != tempKey) throw IOException("Cheat temp file was replaced")
                    entries.move(temp, entries, target) // Always atomic, and replaces the target.
                    if (inspect(target) != tempKey) throw IOException("Cheat file was replaced during the write")
                } finally {
                    // Only this writer's own file: never something else that now has its name. An extra
                    // hard link to it does not matter here, since only this name is removed.
                    runCatching {
                        if (tempKey != null && attributes(temp)?.fileKey() == tempKey) entries.deleteFile(temp)
                    }
                }
            }
            // The rename is already visible; syncing the directory only improves crash durability.
            runCatching {
                entries.newByteChannel(path.fileSystem.getPath("."), setOf<OpenOption>(StandardOpenOption.READ))
                    .use { (it as FileChannel).force(true) }
            }
        }

        /**
         * Identity of [file], or null when absent. Throws unless it is a regular file with one link.
         * Link counts are only readable by path, so that lookup must find the same file as the one
         * relative to the open directory.
         */
        private fun inspect(file: Path): Any? {
            val attributes = attributes(file) ?: return null
            if (!attributes.isRegularFile) throw IOException("Cheat file is not a regular file")
            val key = attributes.fileKey() ?: throw IOException("Cheat file has no identity")
            val byPath = try {
                Files.readAttributes(path.resolve(file), "unix:nlink,fileKey", NOFOLLOW_LINKS)
            } catch (e: RuntimeException) {
                throw IOException("Hard links cannot be checked", e)
            }
            if (byPath["fileKey"] != key) throw IOException("Cheat file or directory was replaced")
            if ((byPath["nlink"] as? Number)?.toLong() != 1L) throw IOException("Cheat file has other hard links")
            return key
        }

        /** The open directory must still be the one at [path], or its files are no longer the store. */
        private fun requireAttached() {
            val open = entries.getFileAttributeView(BasicFileAttributeView::class.java).readAttributes().fileKey()
            val current = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).fileKey()
            if (open == null || open != current) throw IOException("Cheat directory was replaced")
        }

        private fun attributes(file: Path): BasicFileAttributes? = try {
            entries.getFileAttributeView(file, BasicFileAttributeView::class.java, NOFOLLOW_LINKS).readAttributes()
        } catch (_: NoSuchFileException) {
            null
        }
    }

    private fun readBounded(channel: SeekableByteChannel): ByteArray {
        val size = channel.size()
        if (size > MAX_FILE_BYTES) throw IOException("Cheat file exceeds $MAX_FILE_BYTES bytes")
        val buffer = ByteBuffer.allocate(size.toInt())
        while (buffer.hasRemaining() && channel.read(buffer) >= 0) Unit
        if (buffer.hasRemaining()) throw IOException("Cheat file changed while being read")
        return buffer.array()
    }

    companion object {
        const val MAX_FILE_BYTES = 8 * 1024 * 1024
        private val KEY = Regex("cheats_[0-9a-f]{64}")
    }
}

/**
 * Accepts exactly one RFC 8259 array, nested at most [MAX_DEPTH] deep, before `org.json` sees stored
 * text. That parser recurses per level (a deep document raises StackOverflowError, which is not an
 * [Exception]), accepts unquoted literals, single quotes and comments, and ignores anything after
 * the first value, so its idea of the document could otherwise differ from what is stored.
 */
internal object CheatJsonGuard {
    const val MAX_DEPTH = 8

    fun isSafe(text: String): Boolean = Scanner(text).isBoundedArray()

    /** Iterative: the only nesting state is the closing bracket expected at each open level. */
    private class Scanner(private val text: String) {
        private var i = 0

        fun isBoundedArray(): Boolean {
            val closers = CharArray(MAX_DEPTH)
            var depth = 0
            skipWhitespace()
            if (peek() != '[') return false
            while (true) {
                // A value starts here.
                skipWhitespace()
                val c = peek()
                if (c == '[' || c == '{') {
                    if (depth == MAX_DEPTH) return false
                    i++
                    closers[depth++] = if (c == '[') ']' else '}'
                    skipWhitespace()
                    if (peek() != closers[depth - 1]) {
                        if (c == '{' && !memberName()) return false
                        continue
                    }
                } else if (!(if (c == '"') string() else literal() || number())) {
                    return false
                }
                // A value just ended: close containers, then expect a separator or the end.
                skipWhitespace()
                while (depth > 0 && peek() == closers[depth - 1]) {
                    i++
                    depth--
                    skipWhitespace()
                }
                if (depth == 0) return i == text.length
                if (!take(',')) return false
                if (closers[depth - 1] == '}' && !memberName()) return false
            }
        }

        /** NUL at the end of input; a literal NUL is never accepted, so the two cannot be confused. */
        private fun peek(): Char = if (i < text.length) text[i] else '\u0000'

        private fun take(c: Char): Boolean = (peek() == c).also { if (it) i++ }

        private fun skipWhitespace() {
            while (i < text.length && text[i] in " \t\n\r") i++
        }

        private fun memberName(): Boolean {
            skipWhitespace()
            if (!string()) return false
            skipWhitespace()
            return take(':')
        }

        private fun string(): Boolean {
            if (!take('"')) return false
            while (i < text.length) {
                val c = text[i++]
                when {
                    c == '"' -> return true
                    c < ' ' -> return false
                    c == '\\' -> {
                        val escape = peek()
                        i++
                        if (escape == 'u') {
                            repeat(4) { if (peek().isAsciiHexDigit()) i++ else return false }
                        } else if (escape !in "\"\\/bfnrt") return false
                    }
                }
            }
            return false
        }

        private fun literal(): Boolean {
            val word = LITERALS.firstOrNull { text.startsWith(it, i) } ?: return false
            i += word.length
            return true
        }

        private fun number(): Boolean {
            take('-')
            if (!take('0') && !digits()) return false
            if (take('.') && !digits()) return false
            if (take('e') || take('E')) {
                if (!take('+')) take('-')
                return digits()
            }
            return true
        }

        private fun digits(): Boolean {
            val start = i
            while (peek() in '0'..'9') i++
            return i > start
        }
    }

    private val LITERALS = listOf("true", "false", "null")
}

internal fun Char.isAsciiHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
