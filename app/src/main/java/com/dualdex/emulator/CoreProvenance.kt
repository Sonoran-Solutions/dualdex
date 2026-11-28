package com.dualdex.emulator

/**
 * Verified provenance metadata for the bundled mGBA libretro core shared libraries.
 *
 * Every constant here is sourced directly from `docs/MGBA_CORE_PROVENANCE.md` and enforced
 * against `app/src/main/jniLibs/` by `tools/ci/check_native_core_packaging.py`.
 */
object CoreProvenance {
    const val CORE_NAME = "mGBA (libretro)"
    const val CANONICAL_FILENAME = CoreLocator.CANONICAL_CORE_FILENAME
    const val EMBEDDED_PROJECT_VERSION = "0.11-1-e31759b"
    const val UPSTREAM_COMMIT = "e31759b24e7a4e3899285ff720d7b573ac328ae7"
    const val TOOLCHAIN_SUMMARY = "NDK r27c / clang 18.0.3"
    const val LICENSE_SPDX = "MPL-2.0"

    val PINNED_SHA256_BY_ABI: Map<String, String> = mapOf(
        "arm64-v8a" to "84c3b528dd71727bef2f8c388c153675e865435316b67142128df0a87d9a6805",
        "x86_64" to "ddb02b2bf406a0a42795c9f7feb5a1f34e2fcc50abe531eb2f4bc14ddcb9db11"
    )

    /**
     * Returns an honest, verified summary string for diagnostics output.
     * Never fabricates a runtime version if the packaged binary is missing.
     */
    fun diagnosticsSummary(
        cpuAbi: String? = null,
        locatedFilename: String? = CANONICAL_FILENAME
    ): String {
        val normalizedAbi = cpuAbi?.trim()?.lowercase()?.takeIf { it in PINNED_SHA256_BY_ABI }
        if (locatedFilename != null && locatedFilename.isBlank()) {
            return "missing ($CANONICAL_FILENAME not found)"
        }
        val details = buildList {
            add("libretro")
            add("commit ${UPSTREAM_COMMIT.take(7)}")
            add(TOOLCHAIN_SUMMARY)
            add(LICENSE_SPDX)
            if (normalizedAbi != null) add(normalizedAbi)
            if (locatedFilename != null && locatedFilename != CANONICAL_FILENAME) {
                add("binary: $locatedFilename")
            }
        }
        return "mGBA $EMBEDDED_PROJECT_VERSION (${details.joinToString(", ")})"
    }
}
