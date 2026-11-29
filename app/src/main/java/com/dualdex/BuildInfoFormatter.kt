package com.dualdex

/**
 * Pure formatting for build/version metadata shown in About & Diagnostics.
 *
 * Kept free of Android APIs so the formatting rules can be unit-tested directly.
 * The actual values are provided by [BuildInfo], which reads Android-generated
 * BuildConfig metadata — never a hand-maintained string.
 */
object BuildInfoFormatter {
    const val APP_NAME = "DualDex"

    /** e.g. `DualDex 0.9.0-beta.1` */
    fun versionLabel(versionName: String): String = "$APP_NAME $versionName"

    /** e.g. `versionCode 1` */
    fun versionCodeLabel(versionCode: Int): String = "versionCode $versionCode"

    /** e.g. `build type debug` */
    fun buildTypeLabel(buildType: String): String = "build type $buildType"

    private val COMMIT_SHA_REGEX = Regex("^[0-9a-f]{7,40}$")

    /** Lowercase hex commit SHA (7-40 chars) or `unknown` for blank/invalid input. */
    fun commitLabel(gitCommitSha: String?): String {
        val trimmed = gitCommitSha?.trim()?.lowercase().orEmpty()
        return if (COMMIT_SHA_REGEX.matches(trimmed)) trimmed else "unknown"
    }

    /** e.g. `versionCode 1 · build type debug` (plus ` · commit abc123...` when [gitCommitSha] given) */
    fun buildMetaLine(versionCode: Int, buildType: String, gitCommitSha: String? = null): String {
        val base = "${versionCodeLabel(versionCode)} · ${buildTypeLabel(buildType)}"
        return if (gitCommitSha == null) base else "$base · commit ${commitLabel(gitCommitSha)}"
    }
}
