package com.dualdex.emulator

import com.dualdex.emulator.storage.SaveStateFiles
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Slot screenshots, stored next to the slot as `<savesRoot>/<storageKey>/slot_<n>.png`.
 *
 * A thumbnail is decoration: every failure is a missing picture, never a failed save. Keys and
 * slots are checked before they become a path, and symlinks are never followed.
 */
class SaveStateThumbnailStore(private val savesRoot: File) {

    /** The image bytes, or null when there is no acceptable thumbnail. */
    fun read(storageKey: String, slot: Int): ByteArray? {
        val path = thumbnailPath(storageKey, slot) ?: return null
        return try {
            FileChannel.open(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
                val size = channel.size()
                if (size !in 1..MAX_BYTES.toLong()) return null
                val buffer = ByteBuffer.allocate(size.toInt())
                while (buffer.hasRemaining() && channel.read(buffer) >= 0) Unit
                buffer.array().takeIf { !buffer.hasRemaining() && isImage(it) }
            }
        } catch (_: IOException) {
            null
        }
    }

    /** Atomically replaces the slot's thumbnail with [image] (PNG or JPEG). */
    fun write(storageKey: String, slot: Int, image: ByteArray): Boolean {
        if (image.size > MAX_BYTES || !isImage(image)) return false
        val path = thumbnailPath(storageKey, slot) ?: return false
        var staged: Path? = null
        return try {
            staged = Files.createTempFile(path.parent, "thumb_", ".tmp")
            FileChannel.open(staged, StandardOpenOption.WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(image)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            Files.move(staged, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: IOException) {
            false
        } finally {
            staged?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    /** Removes the slot's thumbnail and the backup copies [com.dualdex.emulator.storage.AtomicSaveFile] keeps. */
    fun delete(storageKey: String, slot: Int) {
        val path = thumbnailPath(storageKey, slot) ?: return
        for (suffix in listOf("", ".bak", ".bak.mtime", ".tmp")) {
            runCatching { Files.deleteIfExists(path.resolveSibling("${path.fileName}$suffix")) }
        }
    }

    /** Drops thumbnails whose slot has neither a state nor a recoverable backup. */
    fun deleteOrphans(storageKey: String) {
        for (slot in 1..SaveStateFiles.SLOT_COUNT) {
            val path = thumbnailPath(storageKey, slot) ?: return
            val state = path.resolveSibling(SaveStateFiles.slotState(slot))
            val backup = path.resolveSibling("${SaveStateFiles.slotState(slot)}.bak")
            if (Files.notExists(state, LinkOption.NOFOLLOW_LINKS) && Files.notExists(backup, LinkOption.NOFOLLOW_LINKS)) {
                delete(storageKey, slot)
            }
        }
    }

    /** Null unless the key and slot are valid and neither the saves root nor anything below it is a symlink. */
    private fun thumbnailPath(storageKey: String, slot: Int): Path? {
        if (!STORAGE_KEY.matches(storageKey) || slot !in 1..SaveStateFiles.SLOT_COUNT) return null
        val romDir = savesRoot.toPath().resolve(storageKey)
        if (Files.isSymbolicLink(savesRoot.toPath()) || !Files.isDirectory(romDir, LinkOption.NOFOLLOW_LINKS)) return null
        return romDir.resolve(SaveStateFiles.slotThumbnail(slot)).takeIf { !Files.isSymbolicLink(it) }
    }

    companion object {
        /** A raw 512x512 RGBA frame, the largest a core hands over, is 1 MiB before compression. */
        const val MAX_BYTES = 2 * 1024 * 1024

        /** [RomIdentity.storageKey] is the ROM's lowercase SHA-256. */
        private val STORAGE_KEY = Regex("[0-9a-f]{64}")
        private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())

        private fun isImage(bytes: ByteArray) = listOf(PNG, JPEG).any { magic ->
            bytes.size > magic.size && magic.indices.all { bytes[it] == magic[it] }
        }
    }
}
