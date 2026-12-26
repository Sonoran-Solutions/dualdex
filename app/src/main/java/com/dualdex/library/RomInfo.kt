package com.dualdex.library

import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcSupport
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.system.SystemDescriptor
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32

/** GBA cartridge header fields (GBATEK: title 0xA0, code 0xAC, maker 0xB0, version 0xBC). */
data class GbaHeader(val title: String, val gameCode: String, val makerCode: String, val revision: Int)

data class RomChecksums(
    val crc32: String,
    val sha1: String,
    val sha256: String,
    val size: Long,
    val header: GbaHeader?,
    val saveType: String,
    val md5: String = ""
)

/**
 * What the library's ROM Info panel shows. Built from the ROM's own bytes and the profile they
 * match, and holds the file name only: never a path or URI.
 */
data class RomInfoDetails(
    val fileName: String,
    val system: String,
    val sizeBytes: Long,
    val crc32: String,
    val md5: String,
    val sha1: String,
    val sha256: String,
    val profile: String,
    val tier: String,
    val verification: String,
    val dataPack: String,
    val calculator: String
) {
    /** Label/value pairs in display order. */
    fun rows(): List<Pair<String, String>> = listOf(
        "File" to fileName,
        "System" to system,
        "Size" to "${LibraryScanner.formatSize(sizeBytes)} ($sizeBytes bytes)",
        "Profile" to profile,
        "Support" to tier,
        "Verification" to verification,
        "Data pack" to dataPack,
        "Calculator" to calculator,
        "CRC32" to crc32,
        "MD5" to md5,
        "SHA-1" to sha1,
        "SHA-256" to sha256
    )
}

/** Pure ROM inspection for the library INFO sheet (#153). */
object RomInfo {
    const val HEADER_SIZE = 0xC0

    fun parseHeader(bytes: ByteArray): GbaHeader? {
        if (bytes.size < HEADER_SIZE) return null
        fun ascii(from: Int, len: Int) = String(bytes, from, len, Charsets.US_ASCII)
            .takeWhile { it != '\u0000' }.filter { it in ' '..'~' }.trim()
        return GbaHeader(ascii(0xA0, 12), ascii(0xAC, 4), ascii(0xB0, 2), bytes[0xBC].toInt() and 0xFF)
    }

    /** Reads only the 192-byte GBA header from [input] and closes it safely. */
    fun readHeader(input: InputStream): GbaHeader? = input.use { stream ->
        val header = ByteArray(HEADER_SIZE)
        var offset = 0
        while (offset < header.size) {
            val n = stream.read(header, offset, header.size - offset)
            if (n < 0) break
            offset += n
        }
        if (offset < HEADER_SIZE) null else parseHeader(header)
    }

    private val SAVE_MARKERS = listOf("FLASH1M_V", "FLASH512_V", "FLASH_V", "SRAM_F_V", "SRAM_V", "EEPROM_V")

    /** Save chip type from the library ID strings the Nintendo SDK embeds in the ROM. */
    fun saveType(found: Set<String>): String {
        fun has(m: String) = m in found
        return when {
            has("FLASH1M_V") -> "Flash 128 KB"
            has("FLASH512_V") || has("FLASH_V") -> "Flash 64 KB"
            has("SRAM_V") || has("SRAM_F_V") -> "SRAM 32 KB"
            has("EEPROM_V") -> "EEPROM"
            else -> "None detected"
        }
    }

    fun details(fileName: String, sums: RomChecksums, compatibility: RomCompatibility): RomInfoDetails {
        val system = SystemDescriptor.fromFilename(fileName)
        val profile = compatibility.detectedProfile
        val exact = compatibility.isVerified
        return RomInfoDetails(
            fileName = SystemDescriptor.lastNameSegment(fileName) ?: "Unknown",
            system = system?.displayName ?: "Unknown",
            sizeBytes = sums.size,
            crc32 = sums.crc32,
            md5 = sums.md5,
            sha1 = sums.sha1,
            sha256 = sums.sha256,
            profile = profile?.name ?: "None",
            tier = when {
                system?.emulationSupportedByBundledCore == false -> "Not playable in this version of DualDex"
                compatibility.mayReadLiveMemory -> "Companion with live game data"
                profile != null -> "Reference data only, no live game data"
                else -> "Emulation only"
            },
            verification = when (compatibility.status) {
                RomCompatibilityStatus.VERIFIED -> "Exact match for a verified ROM (SHA-256)"
                RomCompatibilityStatus.RECOGNIZED_UNVERIFIED -> "Recognized, but this exact version is not verified"
                RomCompatibilityStatus.COMMUNITY_UNVERIFIED -> "Unverified community manifest"
                RomCompatibilityStatus.UNSUPPORTED -> "Not recognized"
            },
            dataPack = when (val pack = profile?.gameDataPackId) {
                null -> "None"
                "modern" -> "modern (general data, not specific to this game)"
                else -> if (exact) pack else "$pack (may not match this version)"
            },
            calculator = when (profile?.let(CalcCapabilityPolicy::capabilityFor)?.ceiling) {
                CalcSupport.VERIFIED -> if (exact) "Verified for supported inputs" else "Estimates only"
                CalcSupport.ESTIMATED -> "Estimates only"
                CalcSupport.UNSUPPORTED, null -> "Not available"
            }
        )
    }

    /** CRC32, MD5, SHA-1, SHA-256, header and save type in one streaming pass. */
    fun checksums(input: InputStream): RomChecksums {
        val crc = CRC32()
        val md5 = MessageDigest.getInstance("MD5")
        val sha1 = MessageDigest.getInstance("SHA-1")
        val sha256 = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var size = 0L
        var header: GbaHeader? = null
        val found = mutableSetOf<String>()
        var tail = ""
        input.use {
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n); md5.update(buf, 0, n); sha1.update(buf, 0, n); sha256.update(buf, 0, n)
                if (header == null && size == 0L && n >= HEADER_SIZE) header = parseHeader(buf.copyOf(n))
                size += n
                // Keep a short overlap so a marker split across two reads is still found.
                val text = tail + String(buf, 0, n, Charsets.ISO_8859_1)
                SAVE_MARKERS.filterTo(found) { m -> m in text }
                tail = text.takeLast(16)
            }
        }
        return RomChecksums("%08x".format(crc.value), hex(sha1.digest()), hex(sha256.digest()), size, header, saveType(found), hex(md5.digest()))
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
