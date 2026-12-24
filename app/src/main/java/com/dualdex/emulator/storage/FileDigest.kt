package com.dualdex.emulator.storage

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/** Streams a file's content into a SHA-256, without following a link in its last path component. */
internal object FileDigest {
    /** Lowercase hex. Throws when [file] is missing, unreadable, a link or not a regular file. */
    @Throws(IOException::class)
    fun sha256(file: File): String {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) throw IOException("Not a regular file")
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
