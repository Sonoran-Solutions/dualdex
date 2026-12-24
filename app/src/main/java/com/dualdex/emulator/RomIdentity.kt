package com.dualdex.emulator

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class RomIdentity(
    val sha256: String,
    val displayName: String,
    val storageKey: String = sha256.trim().lowercase(),
    val md5: String = ""
) {
    val shortHash: String
        get() = if (sha256.length >= 12) sha256.take(12) else sha256.padEnd(12, '0')

    val sanitizedTitle: String
        get() = sanitizeTitle(displayName)

    val isValid: Boolean
        get() = sha256.length == 64 &&
            sha256.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } &&
            !sha256.all { it == '0' }

    val legacyStorageKey: String
        get() = "${sanitizedTitle}__${shortHash}"

    companion object {
        private const val MAX_TITLE_LENGTH = 40
        private const val DEFAULT_TITLE = "game"
        private const val DEFAULT_SHORT_HASH = "000000000000"

        /** Files are hashed and copied through one buffer of this size, never read whole. */
        internal const val HASH_CHUNK_BYTES = 64 * 1024

        /** Largest image any supported system has (an NDS card); anything longer has no identity. */
        internal const val MAX_ROM_BYTES = 512L * 1024 * 1024

        fun sanitizeTitle(title: String): String {
            val clean = title.trim()
                .replace(Regex("[^a-zA-Z0-9_-]"), "_")
                .replace(Regex("_+"), "_")
                .trim('_')
            return if (clean.isEmpty()) DEFAULT_TITLE else clean.take(MAX_TITLE_LENGTH)
        }

        fun create(sha256: String, displayName: String): RomIdentity {
            val lowerHash = sha256.trim().lowercase()
            return RomIdentity(
                sha256 = lowerHash,
                displayName = displayName.ifBlank { "Unknown Game" },
                storageKey = lowerHash
            )
        }

        internal fun MessageDigest.hexDigest(): String =
            digest().joinToString("") { "%02x".format(it) }

        private fun hashFile(file: File, vararg algorithms: String): List<String> {
            val noIdentity = algorithms.map { "" }
            if (!file.exists() || file.length() == 0L || file.length() > MAX_ROM_BYTES) return noIdentity
            val digests = algorithms.map(MessageDigest::getInstance)
            FileInputStream(file).use { stream ->
                val buffer = ByteArray(HASH_CHUNK_BYTES)
                var total = 0L
                while (true) {
                    val bytesRead = stream.read(buffer)
                    if (bytesRead < 0) break
                    total += bytesRead
                    if (total > MAX_ROM_BYTES) return noIdentity // grew while being read
                    digests.forEach { it.update(buffer, 0, bytesRead) }
                }
            }
            return digests.map { it.hexDigest() }
        }

        private fun hashBytes(bytes: ByteArray, algorithm: String): String {
            if (bytes.isEmpty()) return ""
            return MessageDigest.getInstance(algorithm).apply { update(bytes) }.hexDigest()
        }

        /** Blank for a missing, empty, or over-[MAX_ROM_BYTES] file. */
        fun calculateSha256(file: File): String = hashFile(file, "SHA-256").single()
        fun calculateSha256(bytes: ByteArray): String = hashBytes(bytes, "SHA-256")
        fun calculateMd5(file: File): String = hashFile(file, "MD5").single()
        fun calculateMd5(bytes: ByteArray): String = hashBytes(bytes, "MD5")

        fun fromFile(file: File, preferredTitle: String? = null): RomIdentity {
            val (sha256, md5) = hashFile(file, "SHA-256", "MD5")
            val name = preferredTitle?.ifBlank { null } ?: file.nameWithoutExtension.ifEmpty { DEFAULT_TITLE }
            return create(sha256, name).copy(md5 = md5)
        }

        fun fromBytes(bytes: ByteArray, preferredTitle: String? = null): RomIdentity {
            val name = preferredTitle?.ifBlank { null } ?: DEFAULT_TITLE
            return create(calculateSha256(bytes), name).copy(md5 = calculateMd5(bytes))
        }
    }
}
