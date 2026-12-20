package com.dualdex.system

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
    val rewindBudgetBytes: Long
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
                rewindBudgetBytes = 32L * MIB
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
                rewindBudgetBytes = 32L * MIB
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
                rewindBudgetBytes = 32L * MIB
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
                rewindBudgetBytes = 0L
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
         * last `.` of the last `/`- or `:`-separated segment. Names without an extension,
         * including dotfiles whose only dot is the leading one (`.gba`), match nothing, and so do
         * backup or temp names such as `game.gba.bak`.
         */
        fun fromFilename(filename: String?): SystemDescriptor? {
            val segment = filename?.trim()?.substringAfterLast('/')?.substringAfterLast(':')?.trim()
            if (segment.isNullOrEmpty()) return null
            val dot = segment.lastIndexOf('.')
            if (dot <= 0 || dot == segment.length - 1) return null
            return BY_EXTENSION[segment.substring(dot + 1).lowercase(Locale.ROOT)]
        }

        fun isSupportedRomFilename(filename: String?): Boolean = fromFilename(filename) != null

        /** Canonical extension of [filename]'s system, or of [fallback] when it is not a ROM name. */
        fun canonicalExtensionFor(filename: String?, fallback: SystemId = SystemId.GBA): String =
            (fromFilename(filename) ?: forSystem(fallback)).canonicalExtension
    }
}
