package com.dualdex.cheats

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Optional per-ROM file storage for [CheatManager]: one JSON file per key in
 * [trustedBase]`/`[directoryName].
 *
 * [trustedBase] is an app-private directory supplied by the platform. Its own path may legitimately
 * contain links (Android's `/data/user/0`), so it is resolved once per call; everything below it is
 * checked without following links, and any link or special file is refused. Writes go to a new temp
 * file, are synced, then atomically renamed, so a failure leaves the previous file intact. Every
 * problem throws [IOException]; the caller must never treat that as an empty store.
 *
 * Not synchronized: [CheatManager] calls it only while holding its process-wide storage lock.
 */
class CheatStore(private val trustedBase: File, private val directoryName: String = "cheats_v2") {
    init {
        require(directoryName.matches(Regex("[A-Za-z0-9_-]+"))) { "Invalid cheat directory name" }
    }

    /** Null only when nothing was ever stored for [key]. */
    @Throws(IOException::class)
    fun read(key: String): String? {
        val target = (directory(create = false) ?: return null).resolve(fileName(key))
        if (!requireRegularFile(target)) return null
        val bytes = Files.newByteChannel(target, setOf(StandardOpenOption.READ, NOFOLLOW_LINKS)).use(::readBounded)
        return Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }

    @Throws(IOException::class)
    fun write(key: String, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) throw IOException("Cheat data exceeds $MAX_FILE_BYTES bytes")
        val directory = directory(create = true)!!
        val target = directory.resolve(fileName(key))
        requireRegularFile(target)
        // Fixed name: the storage lock allows one writer, and a crash leftover is reclaimed here.
        val temp = directory.resolve(".${fileName(key)}.tmp")
        Files.deleteIfExists(temp)
        try {
            FileChannel.open(
                temp, setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, NOFOLLOW_LINKS)
            ).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            directory(create = false) ?: throw IOException("Cheat directory disappeared")
            requireRegularFile(target)
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                throw IOException("Atomic replacement is unavailable", e)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
        // The rename is already visible; syncing the directory only improves crash durability.
        runCatching { FileChannel.open(directory, StandardOpenOption.READ).use { it.force(true) } }
    }

    private fun fileName(key: String): String {
        if (!key.matches(KEY)) throw IOException("Invalid cheat storage key")
        return "$key.json"
    }

    private fun directory(create: Boolean): Path? {
        val path = trustedBase.toPath().toRealPath().resolve(directoryName)
        if (attributes(path) == null) {
            if (!create) return null
            try {
                Files.createDirectory(path)
            } catch (_: FileAlreadyExistsException) {
                // Judged below without following links.
            }
        }
        if (attributes(path)?.isDirectory != true) throw IOException("Cheat directory is not a real directory")
        return path
    }

    /** False when absent; throws for links, directories and special files. */
    private fun requireRegularFile(path: Path): Boolean {
        val attributes = attributes(path) ?: return false
        if (!attributes.isRegularFile) throw IOException("Cheat file is not a regular file")
        return true
    }

    private fun attributes(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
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
 * Bounds nesting before `org.json` sees stored text: its parser recurses per level and a deep
 * document raises StackOverflowError, which is not an [Exception].
 *
 * Outside double-quoted strings only strict JSON characters are allowed. `org.json` also accepts
 * comments and single-quoted strings, which could otherwise hide brackets from this scan.
 */
internal object CheatJsonGuard {
    const val MAX_DEPTH = 8

    fun isSafe(text: String): Boolean {
        var depth = 0
        var inString = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                inString -> if (c == '\\') i++ else if (c == '"') inString = false
                c == '"' -> inString = true
                c == '[' || c == '{' -> if (++depth > MAX_DEPTH) return false
                c == ']' || c == '}' -> if (--depth < 0) return false
                c in "'/#;=\\" -> return false
            }
            i++
        }
        return depth == 0 && !inString
    }
}
