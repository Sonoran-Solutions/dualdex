package com.dualdex.emulator

import java.io.File

/**
 * Resolves the mGBA libretro shared library from an application's native library directory.
 *
 * Packaged builds ship only [CANONICAL_CORE_FILENAME] under `app/src/main/jniLibs/<abi>/`.
 * [DEV_FALLBACK_CORE_FILENAME] is retained solely as a secondary lookup for local development
 * setups and is never packaged in `jniLibs/`.
 */
object CoreLocator {
    const val CANONICAL_CORE_FILENAME = "libmgba_libretro.so"
    const val DEV_FALLBACK_CORE_FILENAME = "mgba_libretro.so"

    /**
     * Returns the preferred mGBA core file inside [libDir], or `null` if neither the canonical
     * library nor the development fallback exists as a regular file.
     */
    fun locate(libDir: File?): File? {
        if (libDir == null || !libDir.isDirectory) return null
        return candidateNames()
            .asSequence()
            .map { File(libDir, it) }
            .firstOrNull { it.isFile }
    }

    /** Convenience overload for Android's `ApplicationInfo.nativeLibraryDir`. */
    fun locate(libDirPath: String?): File? =
        libDirPath?.takeIf { it.isNotBlank() }?.let { locate(File(it)) }

    private fun candidateNames(): List<String> =
        listOf(CANONICAL_CORE_FILENAME, DEV_FALLBACK_CORE_FILENAME)
}
