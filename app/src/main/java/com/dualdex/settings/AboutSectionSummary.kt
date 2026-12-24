package com.dualdex.settings

import com.dualdex.BuildInfoFormatter
import com.dualdex.emulator.CoreProvenance
import java.net.URI

/**
 * Pure-JVM metadata, license attributions, offline privacy summary, and strict HTTPS external
 * links rendered inline in the Settings "About & Diagnostics" card (#178-safe).
 */
object AboutSectionSummary {

    const val REPO_OWNER = "Sonoran-Solutions"
    const val REPO_NAME = "dualdex"
    const val REPO_HTTPS_PREFIX = "https://github.com/$REPO_OWNER/$REPO_NAME"
    const val REPO_BLOB_MAIN_PREFIX = "$REPO_HTTPS_PREFIX/blob/main/"

    const val REPORT_BUG_URL = "$REPO_HTTPS_PREFIX/issues/new"
    const val COMPATIBILITY_GUIDE_URL = "${REPO_BLOB_MAIN_PREFIX}docs/EARLY_ACCESS_PLAN.md"
    const val PRIVACY_POLICY_URL = "${REPO_BLOB_MAIN_PREFIX}docs/PRIVACY_POLICY.md"
    const val LICENSE_URL = "${REPO_BLOB_MAIN_PREFIX}LICENSE"

    data class ActionLink(
        val id: String,
        val label: String,
        val url: String
    )

    data class AboutSummary(
        val appVersionLine: String,
        val buildMetaLine: String,
        val coreAttributionLine: String,
        val licenseAttributionText: String,
        val offlinePrivacySummary: String,
        val nonAffiliationNotice: String,
        val actionLinks: List<ActionLink>
    )

    val DEFAULT_CORE_ATTRIBUTION: String =
        "${CoreProvenance.CORE_NAME} ${CoreProvenance.EMBEDDED_PROJECT_VERSION} (${CoreProvenance.LICENSE_SPDX})"

    val ALLOWED_EXTERNAL_URLS: Set<String> = setOf(
        REPORT_BUG_URL,
        COMPATIBILITY_GUIDE_URL,
        PRIVACY_POLICY_URL,
        LICENSE_URL
    )

    val DEFAULT_ACTION_LINKS: List<ActionLink> = listOf(
        ActionLink(id = "report_bug", label = "Report a Bug", url = REPORT_BUG_URL),
        ActionLink(id = "compatibility_guide", label = "Compatibility Guide", url = COMPATIBILITY_GUIDE_URL),
        ActionLink(id = "privacy_policy", label = "Privacy Policy", url = PRIVACY_POLICY_URL)
    )

    /**
     * Builds the inline About summary using caller-provided build metadata (sourced from
     * `BuildInfo` / Android `BuildConfig`) and core provenance summary.
     */
    fun build(
        versionName: String,
        versionCode: Int,
        buildType: String,
        coreSummary: String? = null
    ): AboutSummary {
        val safeVersionName = versionName.trim().ifEmpty { "unknown" }
        val safeBuildType = buildType.trim().ifEmpty { "unknown" }
        val safeCoreSummary = coreSummary?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CORE_ATTRIBUTION

        return AboutSummary(
            appVersionLine = BuildInfoFormatter.versionLabel(safeVersionName),
            buildMetaLine = BuildInfoFormatter.buildMetaLine(versionCode, safeBuildType),
            coreAttributionLine = "Core: $safeCoreSummary",
            licenseAttributionText = buildString {
                appendLine("Licenses & Attribution:")
                appendLine("• DualDex: MIT License (clean-room companion & frontend).")
                appendLine("• mGBA libretro core: MPL-2.0 (loaded dynamically at runtime via dlopen).")
                appendLine("• rcheevos (v12.5.0), QuickJS-NG & @smogon/calc: MIT License (local on-device).")
                append("• Ships zero bundled ROMs, BIOS files, or copyrighted game assets.")
            },
            offlinePrivacySummary = buildString {
                appendLine("Offline Privacy Summary:")
                appendLine("• Zero telemetry, analytics, crash-reporting SDKs, ads, or tracking identifiers.")
                appendLine("• Android encrypted cloud backup & device transfer exclude ROM caches, credentials, and ordinary settings. Device transfer copies saves_v2/, saves/, saves_fallback/ (saves, states, thumbnails, ROM metadata, .bak copies) and dualdex_legacy_catalog.xml. Cloud backup sends battery saves, ROM metadata, Nuzlocke runs, that catalog, and recent states that fit.")
                appendLine("• RetroAchievements is opt-in only (password sent over HTTPS for sign-in only and never persisted; username & token stored privately). Optional SteamGridDB cover-art lookup sends your API key and title query only if configured and requested.")
                appendLine("• Release builds automatically check GitHub Releases when Library opens (may retry if interrupted); debug builds check only on tap.")
                append("• Copy Diagnostics writes only to your local clipboard when tapped; nothing uploads automatically.")
            },
            nonAffiliationNotice =
                "Not affiliated with Nintendo, The Pokémon Company, Game Freak, AYN, or ROM-hack authors.",
            actionLinks = DEFAULT_ACTION_LINKS
        )
    }

    /** Returns true only for exact allowlisted `https://github.com/Sonoran-Solutions/dualdex` URLs. */
    fun isAllowedExternalUrl(rawUrl: String?): Boolean {
        if (rawUrl == null || rawUrl !in ALLOWED_EXTERNAL_URLS) return false
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.userInfo != null || uri.port != -1) return false
        if (!uri.host.equals("github.com", ignoreCase = true)) return false
        val normalized = uri.normalize().path.orEmpty()
        return normalized == uri.path &&
            (normalized == "/$REPO_OWNER/$REPO_NAME" || normalized.startsWith("/$REPO_OWNER/$REPO_NAME/"))
    }

    /** Extracts the repository-relative file path when [url] points to `/blob/main/<path>`. */
    fun repoRelativePathFromBlobUrl(url: String): String? {
        if (!isAllowedExternalUrl(url)) return null
        val path = URI(url).path.orEmpty()
        val prefix = "/$REPO_OWNER/$REPO_NAME/blob/main/"
        return if (path.startsWith(prefix)) path.removePrefix(prefix).takeIf { it.isNotEmpty() } else null
    }
}
