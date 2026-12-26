package com.dualdex.emulator

import com.dualdex.system.SystemId
import java.io.File

/**
 * Resolves a bundled libretro core from an application's native library directory.
 *
 * mGBA plays GBA, GB and GBC; melonDS DS plays NDS. Packaged builds ship only the canonical `lib*.so`
 * names under `app/src/main/jniLibs/<abi>/`. The unprefixed fallbacks are retained solely as a
 * secondary lookup for local development setups and are never packaged in `jniLibs/`.
 */
object CoreLocator {
    const val CANONICAL_CORE_FILENAME = "libmgba_libretro.so"
    const val DEV_FALLBACK_CORE_FILENAME = "mgba_libretro.so"
    const val MELONDSDS_CORE_FILENAME = "libmelondsds_libretro.so"
    const val MELONDSDS_DEV_FALLBACK_CORE_FILENAME = "melondsds_libretro.so"

    /**
     * Returns the preferred mGBA core file inside [libDir], or `null` if neither the canonical
     * library nor the development fallback exists as a regular file.
     */
    fun locate(libDir: File?): File? = locate(libDir, SystemId.GBA)

    /** Convenience overload for Android's `ApplicationInfo.nativeLibraryDir`. */
    fun locate(libDirPath: String?): File? = locate(libDirPath, SystemId.GBA)

    /** The core that plays [system], or `null` when this build does not carry it. Never another system's core. */
    fun locate(libDir: File?, system: SystemId): File? {
        if (libDir == null || !libDir.isDirectory) return null
        return candidateNames(system)
            .asSequence()
            .map { File(libDir, it) }
            .firstOrNull { it.isFile }
    }

    fun locate(libDirPath: String?, system: SystemId): File? =
        libDirPath?.takeIf { it.isNotBlank() }?.let { locate(File(it), system) }

    /** Canonical packaged file name of the core that plays [system]. */
    fun canonicalFilename(system: SystemId): String = candidateNames(system).first()

    private fun candidateNames(system: SystemId): List<String> = when (system) {
        SystemId.GBA, SystemId.GB, SystemId.GBC -> listOf(CANONICAL_CORE_FILENAME, DEV_FALLBACK_CORE_FILENAME)
        SystemId.NDS -> listOf(MELONDSDS_CORE_FILENAME, MELONDSDS_DEV_FALLBACK_CORE_FILENAME)
    }
}
