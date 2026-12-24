package com.dualdex.emulator

import com.dualdex.system.SystemId
import java.io.File
import java.security.MessageDigest

/**
 * Verified provenance metadata for the bundled mGBA libretro core shared libraries.
 *
 * [PINNED_SHA256_BY_ABI] pins the exact AGP-stripped APK-packaged digests (NDK `27.2.12479018`
 * `llvm-strip --strip-unneeded`) extracted to `nativeLibraryDir` at runtime, while
 * [PINNED_UNSTRIPPED_SHA256_BY_ABI] records the committed `app/src/main/jniLibs/` source binaries.
 * Both sets of constants are sourced from `docs/MGBA_CORE_PROVENANCE.md` and enforced by
 * `tools/ci/check_native_core_packaging.py`.
 */
object CoreProvenance {
    const val CORE_NAME = "mGBA (libretro)"
    const val CANONICAL_FILENAME = CoreLocator.CANONICAL_CORE_FILENAME
    const val EMBEDDED_PROJECT_VERSION = "0.11-1-e31759b"
    const val UPSTREAM_COMMIT = "e31759b24e7a4e3899285ff720d7b573ac328ae7"
    const val TOOLCHAIN_SUMMARY = "NDK r27c / clang 18.0.3"
    const val LICENSE_SPDX = "MPL-2.0"

    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")

    /** Packaged APK-extracted (`llvm-strip --strip-unneeded`) SHA-256 digests verified at runtime. */
    val PINNED_SHA256_BY_ABI: Map<String, String> = mapOf(
        "arm64-v8a" to "7f66653496d5b832e4a6de60f350327f91a900337d23dac87cd69bd9fa4848b4",
        "x86_64" to "80a9429e74ffb6d9b016e3f594e002f613ae1767be471e7466d138cca449896c"
    )

    /** Committed unstripped `app/src/main/jniLibs/<abi>/libmgba_libretro.so` SHA-256 digests. */
    val PINNED_UNSTRIPPED_SHA256_BY_ABI: Map<String, String> = mapOf(
        "arm64-v8a" to "84c3b528dd71727bef2f8c388c153675e865435316b67142128df0a87d9a6805",
        "x86_64" to "ddb02b2bf406a0a42795c9f7feb5a1f34e2fcc50abe531eb2f4bc14ddcb9db11"
    )

    /**
     * Returns an honest, verified summary string for diagnostics output.
     *
     * - Missing (`null` or blank) [locatedFilename] reports `"missing (...)"`.
     * - Pinned version/commit/toolchain/license provenance is reserved strictly for the canonical
     *   packaged library ([CANONICAL_FILENAME]) whose actual [locatedSha256] matches the pinned
     *   ABI digest.
     * - Missing, malformed, or mismatched digests (and fallback filenames) are reported honestly
     *   as unverified without fabricating packaged provenance.
     */
    fun diagnosticsSummary(
        cpuAbi: String? = null,
        locatedFilename: String? = null,
        locatedSha256: String? = null
    ): String {
        val safeFilename = locatedFilename
            ?.trim()
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            .orEmpty()
        if (safeFilename.isEmpty()) {
            return "missing ($CANONICAL_FILENAME not found)"
        }

        val trimmedAbi = cpuAbi?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val normalizedAbi = trimmedAbi?.takeIf { it in PINNED_SHA256_BY_ABI }
        val expectedPinnedSha = normalizedAbi?.let { PINNED_SHA256_BY_ABI[it] }
        val rawSha = locatedSha256?.trim()
        val validHexSha = rawSha?.takeIf { SHA256_HEX_REGEX.matches(it) }

        val isPinnedVerified = safeFilename == CANONICAL_FILENAME &&
            validHexSha != null &&
            when {
                expectedPinnedSha != null -> validHexSha.equals(expectedPinnedSha, ignoreCase = true)
                trimmedAbi == null -> PINNED_SHA256_BY_ABI.values.any { it.equals(validHexSha, ignoreCase = true) }
                else -> false
            }

        if (!isPinnedVerified) {
            val abiSuffix = normalizedAbi?.let { ", $it" }.orEmpty()
            return "mGBA (libretro, unverified binary: $safeFilename$abiSuffix)"
        }

        val details = buildList {
            add("libretro")
            add("commit ${UPSTREAM_COMMIT.take(7)}")
            add(TOOLCHAIN_SUMMARY)
            add(LICENSE_SPDX)
            if (normalizedAbi != null) add(normalizedAbi)
        }
        return "mGBA $EMBEDDED_PROJECT_VERSION (${details.joinToString(", ")})"
    }

    /**
     * Computes the actual SHA-256 of [coreFile] and formats a verified diagnostics summary
     * without leaking full filesystem paths.
     */
    fun diagnosticsSummaryForFile(coreFile: File?, cpuAbi: String? = null): String {
        if (coreFile == null || !coreFile.isFile || !coreFile.canRead()) {
            return diagnosticsSummary(cpuAbi = cpuAbi, locatedFilename = null, locatedSha256 = null)
        }
        val digest = computeSha256(coreFile)
        return diagnosticsSummary(
            cpuAbi = cpuAbi,
            locatedFilename = coreFile.name,
            locatedSha256 = digest
        )
    }

    internal fun computeSha256(file: File): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                md.update(buffer, 0, read)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()
}

/**
 * Verified provenance metadata for the bundled melonDS DS libretro core, which plays NDS.
 *
 * Same two-digest scheme as [CoreProvenance]: [MELONDSDS_APK_SHA256_BY_ABI] is what
 * `nativeLibraryDir` holds on a device, [MELONDSDS_SOURCE_SHA256_BY_ABI] is the committed
 * `app/src/main/jniLibs/` input. Sourced from `docs/MELONDS_CORE_PROVENANCE.md`, reproduced by
 * `tools/build_melondsds_android.sh`, enforced by `tools/ci/check_native_core_packaging.py`.
 */
object MelonDsProvenance {
    const val CORE_NAME = "melonDS DS (libretro)"
    const val CANONICAL_FILENAME = CoreLocator.MELONDSDS_CORE_FILENAME
    const val VERSION = "1.4.0"
    const val UPSTREAM_COMMIT = "f394adbacb5722ee97c1b37c8064da9a25818310"
    /** melonDS revision the core embeds. */
    const val MELONDS_COMMIT = "16f127dbb587a73371827ce79689c5d237c4b59b"
    const val TOOLCHAIN_SUMMARY = CoreProvenance.TOOLCHAIN_SUMMARY
    const val LICENSE_SPDX = "GPL-3.0-or-later"

    /** Packaged APK-extracted (`llvm-strip --strip-unneeded`) SHA-256 digests verified at runtime. */
    val MELONDSDS_APK_SHA256_BY_ABI: Map<String, String> = mapOf(
        "arm64-v8a" to "f391a3bfb67177c91bdcb78b587b2401939c9f35518ce631a147400e4504ae7b",
        "x86_64" to "3d9f6f584cd0033f41761ad70b397f103d15ce31d71be75f61c4766dd6dd0c9b"
    )

    /** Committed `app/src/main/jniLibs/<abi>/libmelondsds_libretro.so` SHA-256 digests. */
    val MELONDSDS_SOURCE_SHA256_BY_ABI: Map<String, String> = mapOf(
        "arm64-v8a" to "2640c1c8f930313e4db709b2f5ca61e32838730b58dad4d52d036ddcdddcdee5",
        "x86_64" to "e7d92723df40958f1c2b77866b9d3a06ebe60d2837e76a25a2feb8a18dccbb44"
    )

    /** True only for the canonical file name carrying the digest pinned for [cpuAbi]. */
    fun isPinned(cpuAbi: String, filename: String, sha256: String?): Boolean =
        filename == CANONICAL_FILENAME && sha256 != null &&
            MELONDSDS_APK_SHA256_BY_ABI[cpuAbi].equals(sha256.trim(), ignoreCase = true)

    /** Diagnostics line for [coreFile]; version and license are claimed only for the pinned binary. */
    fun diagnosticsSummaryForFile(coreFile: File?, cpuAbi: String): String = when {
        coreFile == null || !coreFile.isFile || !coreFile.canRead() ->
            "missing ($CANONICAL_FILENAME not found)"
        isPinned(cpuAbi, coreFile.name, CoreProvenance.computeSha256(coreFile)) ->
            "melonDS DS $VERSION (libretro, commit ${UPSTREAM_COMMIT.take(7)}, $TOOLCHAIN_SUMMARY, $LICENSE_SPDX, $cpuAbi)"
        else -> "melonDS DS (libretro, unverified binary: ${coreFile.name}, $cpuAbi)"
    }
}

/** Diagnostics text for whichever bundled core plays a system, so an NDS session never reports mGBA. */
object BundledCoreProvenance {

    /** Provenance of the core in [libDir] that plays [system], or of every bundled core when it is null. */
    fun diagnosticsSummary(
        libDir: String?,
        system: SystemId?,
        cpuAbi: String,
        summarize: (SystemId, File?) -> String = { played, file -> summaryForFile(played, file, cpuAbi) }
    ): String = (if (system != null) listOf(system) else listOf(SystemId.GBA, SystemId.NDS))
        .joinToString("; ") { summarize(it, CoreLocator.locate(libDir, it)) }

    fun summaryForFile(system: SystemId, coreFile: File?, cpuAbi: String): String =
        if (system == SystemId.NDS) MelonDsProvenance.diagnosticsSummaryForFile(coreFile, cpuAbi)
        else CoreProvenance.diagnosticsSummaryForFile(coreFile, cpuAbi)
}
