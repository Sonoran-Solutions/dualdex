package com.dualdex.system

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * Static facts about one emulated system. Pure JVM: no Android types, so it can be used from
 * any layer and from host unit tests.
 *
 * [romExtensions] are lowercase with no leading dot and are unique across systems, so an
 * extension always identifies at most one system.
 */
data class SystemDescriptor(
    val id: SystemId,
    val displayName: String,
    val shortName: String,
    val canonicalExtension: String,
    val romExtensions: Set<String>,
    val nativeWidth: Int,
    val nativeHeight: Int,
    val aspectRatioNumerator: Int,
    val aspectRatioDenominator: Int,
    /** `RC_CONSOLE_*` value from `native/rcheevos/include/rc_consoles.h`. */
    val retroAchievementsConsoleId: Int,
    val maxRomBytes: Long,
    val maxSaveBytes: Long,
    val rewindSupportedByDefault: Boolean,
    val rewindBudgetBytes: Long,
    /**
     * Whether the bundled libretro core (mGBA only) can run this system. A recognized system that
     * is not runnable is rejected before any ROM bytes are copied or the active game is unloaded.
     */
    val emulationSupportedByBundledCore: Boolean
) {
    val defaultAspectRatio: Float
        get() = aspectRatioNumerator.toFloat() / aspectRatioDenominator.toFloat()

    companion object {
        private const val KIB = 1024L
        private const val MIB = 1024L * KIB

        /** Game Boy cartridge RAM plus the 48-byte MBC3 real-time-clock footer. */
        private const val GB_MAX_SAVE_BYTES = 128L * KIB + 48L

        private val DESCRIPTORS: List<SystemDescriptor> = listOf(
            SystemDescriptor(
                id = SystemId.GBA,
                displayName = "Game Boy Advance",
                shortName = "GBA",
                canonicalExtension = "gba",
                romExtensions = setOf("gba", "agb", "bin"),
                nativeWidth = 240,
                nativeHeight = 160,
                aspectRatioNumerator = 3,
                aspectRatioDenominator = 2,
                retroAchievementsConsoleId = 5,
                maxRomBytes = 32L * MIB,
                maxSaveBytes = 128L * KIB,
                rewindSupportedByDefault = true,
                rewindBudgetBytes = 32L * MIB,
                emulationSupportedByBundledCore = true
            ),
            SystemDescriptor(
                id = SystemId.GB,
                displayName = "Game Boy",
                shortName = "GB",
                canonicalExtension = "gb",
                romExtensions = setOf("gb", "sgb"),
                nativeWidth = 160,
                nativeHeight = 144,
                aspectRatioNumerator = 10,
                aspectRatioDenominator = 9,
                retroAchievementsConsoleId = 4,
                maxRomBytes = 8L * MIB,
                maxSaveBytes = GB_MAX_SAVE_BYTES,
                rewindSupportedByDefault = true,
                rewindBudgetBytes = 32L * MIB,
                emulationSupportedByBundledCore = true
            ),
            SystemDescriptor(
                id = SystemId.GBC,
                displayName = "Game Boy Color",
                shortName = "GBC",
                canonicalExtension = "gbc",
                romExtensions = setOf("gbc"),
                nativeWidth = 160,
                nativeHeight = 144,
                aspectRatioNumerator = 10,
                aspectRatioDenominator = 9,
                retroAchievementsConsoleId = 6,
                maxRomBytes = 8L * MIB,
                maxSaveBytes = GB_MAX_SAVE_BYTES,
                rewindSupportedByDefault = true,
                rewindBudgetBytes = 32L * MIB,
                emulationSupportedByBundledCore = true
            ),
            SystemDescriptor(
                id = SystemId.NDS,
                displayName = "Nintendo DS",
                shortName = "NDS",
                canonicalExtension = "nds",
                romExtensions = setOf("nds"),
                nativeWidth = 256,
                nativeHeight = 192,
                aspectRatioNumerator = 4,
                aspectRatioDenominator = 3,
                retroAchievementsConsoleId = 18,
                maxRomBytes = 512L * MIB,
                maxSaveBytes = 8L * MIB,
                rewindSupportedByDefault = false,
                rewindBudgetBytes = 0L,
                // DualDex bundles only mGBA; DS needs a separate core that is not shipped yet.
                emulationSupportedByBundledCore = false
            )
        )

        private val BY_ID: Map<SystemId, SystemDescriptor> = DESCRIPTORS.associateBy { it.id }

        private val BY_EXTENSION: Map<String, SystemDescriptor> =
            DESCRIPTORS.flatMap { descriptor -> descriptor.romExtensions.map { it to descriptor } }.toMap()

        private val ALL_ROM_EXTENSIONS: Set<String> = BY_EXTENSION.keys.toSet()

        fun forSystem(id: SystemId): SystemDescriptor = BY_ID.getValue(id)

        fun all(): List<SystemDescriptor> = DESCRIPTORS

        fun allRomExtensions(): Set<String> = ALL_ROM_EXTENSIONS

        /** Case-insensitive; surrounding whitespace and one optional leading `.` are ignored. */
        fun fromExtension(extension: String?): SystemDescriptor? {
            val key = extension?.trim()?.removePrefix(".")?.lowercase(Locale.ROOT)
            if (key.isNullOrEmpty()) return null
            return BY_EXTENSION[key]
        }

        /**
         * The system for a file name, path, or URI string, decided only by the text after the
         * last `.` of its last name segment (see [lastNameSegment]). For URI strings (containing
         * `://`) the `?query` and `#fragment` are dropped first; valid `%XX` UTF-8 escapes are then
         * decoded, so an encoded SAF document id such as `primary%3AROMs%2F.gbc` is judged by its
         * real name. Names without an extension, including dotfiles whose only dot is the leading
         * one (`.gba`), match nothing, and so do backup or temp names such as `game.gba.bak`.
         */
        fun fromFilename(filename: String?): SystemDescriptor? {
            val segment = lastNameSegment(filename) ?: return null
            val dot = segment.lastIndexOf('.')
            if (dot <= 0 || dot == segment.length - 1) return null
            return BY_EXTENSION[segment.substring(dot + 1).lowercase(Locale.ROOT)]
        }

        /**
         * The decoded, trimmed last name segment of a file name, path, or URI string, or null when
         * there is none. Segments are separated by `/` or `\`. A `:` belongs to the file name
         * (`Pokemon FireRed: Rocket Edition.gba`), except when it ends the volume of a SAF document
         * id that has no folder (`primary:Red.gb`). Text that is not a URI is treated as such an id
         * when it starts with a volume-like word, so use a provider's bare display name directly.
         */
        fun lastNameSegment(filename: String?): String? {
            var text = filename?.trim()
            if (text.isNullOrEmpty()) return null
            if (text.contains("://")) text = stripUriQueryAndFragment(text)
            val isUri = text.contains("://")
            val parent = if (isUri) text.substringBeforeLast('/') else ""
            // Split a URI before decoding: an encoded `/` is inside the document id, not the URI path.
            val decoded = decodePercentEscapes(if (isUri) text.substringAfterLast('/') else text).trim()
            val nameStart = decoded.lastIndexOfAny(NAME_SEPARATORS) + 1
            val mayHaveVolume = nameStart == 0 && (!isUri || SAF_ID_PARENTS.any { parent.endsWith(it) })
            val name = decoded.substring(nameStart)
            return (if (mayHaveVolume) name.replaceFirst(VOLUME_PREFIX, "") else name).trim().ifEmpty { null }
        }

        /** [uri] without its `?query` and `#fragment`. Only meaningful for URI strings. */
        fun stripUriQueryAndFragment(uri: String): String {
            val cut = uri.indexOfAny(QUERY_OR_FRAGMENT)
            return if (cut >= 0) uri.substring(0, cut) else uri
        }

        /**
         * Decodes runs of valid `%XX` escapes as UTF-8. Unlike `URLDecoder`, `+` stays `+`, and a
         * `%` not followed by two hex digits (`Pokemon 100%.gba`) or a run that is not valid UTF-8
         * is kept literally instead of throwing.
         */
        fun decodePercentEscapes(input: String): String {
            if (input.indexOf('%') < 0) return input
            val out = StringBuilder(input.length)
            var i = 0
            while (i < input.length) {
                if (!isEscapeAt(input, i)) {
                    out.append(input[i])
                    i++
                    continue
                }
                val start = i
                val bytes = ByteArrayOutputStream()
                while (isEscapeAt(input, i)) {
                    bytes.write((hexValue(input[i + 1]) shl 4) or hexValue(input[i + 2]))
                    i += 3
                }
                val decoded = try {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes.toByteArray()))
                        .toString()
                } catch (_: CharacterCodingException) {
                    input.substring(start, i)
                }
                out.append(decoded)
            }
            return out.toString()
        }

        private val NAME_SEPARATORS = charArrayOf('/', '\\')
        private val SAF_ID_PARENTS = listOf("/document", "/tree")

        /** `primary:`, `1A2B-3C4D:`, `msf:`. A volume has no spaces, unlike most titles before a `:`. */
        private val VOLUME_PREFIX = Regex("^[^\\s:]+:")
        private val QUERY_OR_FRAGMENT = charArrayOf('?', '#')

        private fun isEscapeAt(text: String, index: Int): Boolean =
            index + 2 < text.length && text[index] == '%' &&
                hexValue(text[index + 1]) >= 0 && hexValue(text[index + 2]) >= 0

        private fun hexValue(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        fun isSupportedRomFilename(filename: String?): Boolean = fromFilename(filename) != null

        /** Canonical extension of [filename]'s system, or of [fallback] when it is not a ROM name. */
        fun canonicalExtensionFor(filename: String?, fallback: SystemId = SystemId.GBA): String =
            (fromFilename(filename) ?: forSystem(fallback)).canonicalExtension
    }
}
