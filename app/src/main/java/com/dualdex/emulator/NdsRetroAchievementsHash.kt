package com.dualdex.emulator

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * The hash RetroAchievements knows an NDS game by. It is not the file's MD5: it covers only the
 * cartridge header, the ARM9 and ARM7 programs, and the icon block, exactly like
 * `rc_hash_nintendo_ds` in `native/rcheevos/src/rhash/hash_rom.c`.
 */
internal object NdsRetroAchievementsHash {
    private const val HEADER_READ_BYTES = 512
    private const val HEADER_HASHED_BYTES = 0x160
    private const val ICON_BYTES = 0xA00
    private const val MAX_CODE_BYTES = 16L * 1024 * 1024

    /** Lowercase MD5 hex, or null when [rom] is not a readable NDS image. */
    fun compute(rom: File): String? = runCatching {
        RandomAccessFile(rom, "r").use { file ->
            val header = ByteArray(HEADER_READ_BYTES)
            file.readFully(header)
            var base = 0L
            if (isSuperCardHeader(header)) {
                base = HEADER_READ_BYTES.toLong()
                file.readFully(header)
            }

            val arm9Size = header.u32(0x2C)
            val arm7Size = header.u32(0x3C)
            if (arm9Size + arm7Size > MAX_CODE_BYTES) return null

            val md5 = MessageDigest.getInstance("MD5")
            md5.update(header, 0, HEADER_HASHED_BYTES)
            if (!md5.updateFrom(file, base + header.u32(0x20), arm9Size)) return null
            if (!md5.updateFrom(file, base + header.u32(0x30), arm7Size)) return null
            // Homebrew may end inside its icon block; the missing part counts as zeros.
            val iconStart = base + header.u32(0x68)
            val iconBytes = (file.length() - iconStart).coerceIn(0L, ICON_BYTES.toLong())
            if (!md5.updateFrom(file, iconStart, iconBytes)) return null
            md5.update(ByteArray(ICON_BYTES - iconBytes.toInt()))
            with(RomIdentity) { md5.hexDigest() }
        }
    }.getOrNull()

    private fun isSuperCardHeader(h: ByteArray): Boolean =
        h.u32(0) == 0xEA00002EL && h.u32(0xB0) == 0x00964644L

    private fun ByteArray.u32(at: Int): Long =
        (0..3).fold(0L) { acc, i -> acc or ((this[at + i].toLong() and 0xFF) shl (8 * i)) }

    /** False when the file ends before [size] bytes. */
    private fun MessageDigest.updateFrom(file: RandomAccessFile, offset: Long, size: Long): Boolean {
        val buffer = ByteArray(RomIdentity.HASH_CHUNK_BYTES)
        var left = size
        file.seek(offset)
        while (left > 0) {
            val read = file.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (read <= 0) return false
            update(buffer, 0, read)
            left -= read
        }
        return true
    }
}
