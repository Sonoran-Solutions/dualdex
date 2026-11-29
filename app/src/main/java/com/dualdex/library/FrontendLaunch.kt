package com.dualdex.library

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * Pure helpers for frontend launches (ES-DE, Cocoon, iiSU, Daijisho). Frontends pass the ROM as
 * `intent.data` or as one of a handful of string extras; see docs/FRONTEND_LAUNCH.md.
 */
object FrontendLaunch {
    sealed class CopyException(
        message: String,
        cause: Throwable,
        val isLocalCacheError: Boolean
    ) : IOException(message, cause)

    class SourceOpenException(cause: Throwable) :
        CopyException("Failed to open or read frontend ROM source", cause, isLocalCacheError = false)

    class CacheWriteException(cause: Throwable) :
        CopyException("Failed to write frontend ROM cache file", cause, isLocalCacheError = true)

    /** Extra keys checked in order after `intent.data`. */
    val ROM_EXTRA_KEYS = listOf("rom", "ROM", "path", "file", "uri")

    /** The first non-blank ROM reference: [data] wins, then extras in [ROM_EXTRA_KEYS] order. */
    fun romReference(data: String?, extras: Map<String, Any?>): String? {
        if (!data.isNullOrBlank()) return data.trim()
        for (key in ROM_EXTRA_KEYS) {
            val value = extras[key]?.toString()?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    /** A plain filesystem path for `/abs/path` or `file://` references, else null (content:// etc.). */
    fun filesystemPath(reference: String): String? = when {
        reference.startsWith("/") -> reference
        reference.startsWith("file://") -> java.net.URLDecoder.decode(reference.removePrefix("file://"), "UTF-8")
        else -> null
    }

    /** Last path segment of a reference, sanitized for use as a local file name. */
    fun displayName(reference: String): String {
        val raw = java.net.URLDecoder.decode(reference, "UTF-8").substringAfterLast('/').substringAfterLast(':')
        val clean = raw.replace(Regex("[^A-Za-z0-9._ ()\\[\\]-]"), "_").trim()
        return clean.ifEmpty { "frontend_rom.gba" }
    }

    /**
     * Copy [source] into [target] unless [target] already holds exactly the same bytes.
     * Returns true when bytes were written. Writes go through a `.part` file and a rename so a
     * crash never leaves a truncated ROM in place.
     */
    fun copyIfChanged(openSource: () -> InputStream, sourceLength: Long, target: File): Boolean {
        if (target.exists() && (sourceLength < 0 || target.length() == sourceLength) && sameBytes(openSource, target)) {
            return false
        }
        val parentDir = target.parentFile
        if (parentDir != null) {
            if (parentDir.exists()) {
                if (!parentDir.isDirectory) {
                    throw CacheWriteException(
                        FileNotFoundException("Cache parent path is not a directory: ${parentDir.name}")
                    )
                }
            } else if (!parentDir.mkdirs() && !parentDir.isDirectory) {
                throw CacheWriteException(
                    FileNotFoundException("Could not create cache directory: ${parentDir.name}")
                )
            }
        }
        val part = File(parentDir, target.name + ".part")
        val input = try {
            openSource()
        } catch (e: SourceOpenException) {
            throw e
        } catch (e: Throwable) {
            throw SourceOpenException(e)
        }
        val out = try {
            part.outputStream()
        } catch (e: Throwable) {
            runCatching { input.close() }
            throw CacheWriteException(e)
        }
        var completed = false
        try {
            input.use { src ->
                out.use { dst ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = try {
                            src.read(buffer)
                        } catch (e: Throwable) {
                            throw SourceOpenException(e)
                        }
                        if (read < 0) break
                        if (read > 0) {
                            try {
                                dst.write(buffer, 0, read)
                            } catch (e: Throwable) {
                                throw CacheWriteException(e)
                            }
                        }
                    }
                    try {
                        dst.flush()
                    } catch (e: Throwable) {
                        throw CacheWriteException(e)
                    }
                }
            }
            if (!part.renameTo(target)) {
                target.delete()
                if (!part.renameTo(target)) {
                    throw CacheWriteException(IOException("Could not install ${target.name}"))
                }
            }
            completed = true
        } finally {
            if (!completed) {
                runCatching { part.delete() }
            }
        }
        return true
    }

    private fun sameBytes(openSource: () -> InputStream, target: File): Boolean {
        val srcStream = try {
            openSource()
        } catch (e: SourceOpenException) {
            throw e
        } catch (e: Throwable) {
            throw SourceOpenException(e)
        }
        val targetStream = try {
            target.inputStream()
        } catch (e: Throwable) {
            runCatching { srcStream.close() }
            throw CacheWriteException(e)
        }
        srcStream.buffered().use { a ->
            targetStream.buffered().use { b ->
                while (true) {
                    val x = try {
                        a.read()
                    } catch (e: Throwable) {
                        throw SourceOpenException(e)
                    }
                    val y = try {
                        b.read()
                    } catch (e: Throwable) {
                        throw CacheWriteException(e)
                    }
                    if (x != y) return false
                    if (x == -1) return true
                }
            }
        }
    }
}
