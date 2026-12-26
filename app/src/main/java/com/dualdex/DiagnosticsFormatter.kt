package com.dualdex

import com.dualdex.community.CommunityManifestV1
import com.dualdex.emulator.CoreProvenance
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackProfile

/**
 * Summary of enabled/disabled companion capabilities for diagnostics reporting.
 */
data class CompanionCapabilitiesSummary(
    val liveMemoryRead: Boolean = false,
    val battleStateRead: Boolean = false,
    val interactiveBattleControls: Boolean = false,
    val battleAutoOpen: Boolean = false,
    val smartFastForward: Boolean = false,
    val moveTileDamage: Boolean = false,
    val moveTileEffectiveness: Boolean = false
)

/**
 * Privacy-safe diagnostics payload for GitHub issue reports.
 *
 * Intentionally excludes ROM file paths/URIs, ROM filenames, save contents, user credentials,
 * Pokemon nicknames, and raw memory dumps.
 */
data class DiagnosticsSnapshot(
    val versionName: String,
    val versionCode: Int,
    val buildType: String,
    val androidRelease: String,
    val androidSdkInt: Int,
    val deviceManufacturer: String,
    val deviceModel: String,
    val cpuAbi: String,
    val displays: List<DisplayDescriptor>,
    val activeRomSha256: String?,
    val activeProfileId: String?,
    val activeProfileName: String?,
    val compatibilityStatus: RomCompatibilityStatus?,
    val exactRuntimeVerified: Boolean,
    val engine: String?,
    val baseGame: String?,
    val capabilities: CompanionCapabilitiesSummary,
    val coreVersion: String = CoreProvenance.diagnosticsSummary(),
    val activeRomTitle: String? = null,
    val gitCommitSha: String = BuildInfo.gitCommitSha,
    val androidBackupStatus: String = "not recorded"
)

/**
 * Pure JVM formatter producing a clean, paste-ready Markdown diagnostics block for GitHub issues.
 */
object DiagnosticsFormatter {

    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val PATH_SEPARATOR_OR_SCHEME_REGEX = Regex("(?i)(://|[a-z]:\\\\|[/\\\\])")
    private val ROM_EXTENSION_SUFFIX_REGEX = Regex("(?i)\\.(gba|gb|gbc|sav|srm|ss[0-9]|zip|bps|ups)$")

    private const val REDACTED = "[redacted]"

    /** Separators and invisible characters that could hide a label from its value. */
    private val INVISIBLE_OR_SPACE_REGEX = Regex("[\\s\\p{Z}\\p{C}]+")

    /** `=` or `:` after a label, optionally closing its quotes or Markdown; may wrap to the next line. */
    private const val SEPARATOR = "[\"'`*]*\\s*[:=]\\s*"

    /** A whole quoted value, even across lines or unterminated, plus the rest of the value's line. */
    private const val VALUE = "(?:\"[^\"\\\\]*+(?:\\\\[\\s\\S][^\"\\\\]*+)*+(?:\"|$)|'[^']*+(?:'|$))?.*"

    /**
     * Free-text redaction rules, applied in order. A value may contain spaces (paths, headers, and
     * labelled secrets), so it is removed to the end of its line: losing trailing text is acceptable
     * in a public report, leaking the rest of a path or password is not.
     */
    private val REDACTION_RULES: List<Pair<Regex, String>> = listOf(
        // Cookie / Authorization headers and bearer tokens.
        Regex("(?i)\\b((?:set-)?cookie|(?:proxy-)?authorization)$SEPARATOR$VALUE") to "$1: $REDACTED",
        Regex("(?i)\\b(bearer|basic)\\s+\\S.*") to "$1 $REDACTED",
        // Labelled secrets: token=, "Password":, api_key=, PHPSESSID=, session id: ...
        Regex(
            "(?i)([\\w-]*(?:token|passw(?:or)?d|passphrase|pwd|secret|credential|" +
                "(?:api|access|private)[ _-]?key|sess(?:ion)?[ _-]?id)[\\w-]*)$SEPARATOR$VALUE"
        ) to "$1: $REDACTED",
        // Labelled accounts: user=, "username":, ra_user:, user id =, login: ...
        Regex("(?i)([\\w-]*(?:user(?:[ _-]?(?:name|id))?|login))$SEPARATOR$VALUE") to "$1: $REDACTED",
        // RetroAchievements request fields: u/z user, p password, t token, y web API key.
        Regex("(?i)(?<![A-Za-z0-9])([uptyz])$SEPARATOR$VALUE") to "$1=$REDACTED",
        // Any URI, including content:// and file://, and percent-encoded SAF document ids.
        Regex("(?i)\\b[a-z][a-z0-9+.-]*://.*") to REDACTED,
        Regex("(?i)\\S*%(?:2F|3A|3D|5C|40).*") to REDACTED,
        // Known Android roots anywhere, then any absolute POSIX path.
        Regex("(?i)/(?:storage|sdcard|data|mnt|emulated)\\b.*") to REDACTED,
        Regex("(?<![A-Za-z0-9])/[^\\s/]+/.*") to REDACTED,
        // Drive, UNC, rooted, and relative Windows paths. Ordinary diagnostics have no backslash.
        Regex("\\S*\\\\.*") to REDACTED,
        // ROM, patch, and save file names, which can carry a personal name.
        Regex("(?i)[^\\r\\n:*\"|]*\\.(?:gba|agb|gbc?|sgb|nds|sav|srm|state|ss\\d|zip|bps|ups)\\b") to REDACTED,
        Regex("[^\\s@<>\"'()|]+@[^\\s@<>\"'()|]+") to REDACTED,
        // Unlabelled opaque keys. Pure-hex runs (commit, short ROM hash) and multi-word lowercase
        // snake_case identifiers (e.g. bundled profile IDs like nds_blaze_black2_volt_white2_redux)
        // are kept; prefixed/high-entropy keys (sk_live_..., ghp_..., mixed-case) stay redacted.
        Regex(
            "(?<![\\w-])(?![0-9a-fA-F]+(?![\\w-]))" +
                "(?!(?:[a-z]{2,11}[0-9]?_){2,}[a-z]{2,11}[0-9]?(?![\\w-]))" +
                "(?=[\\w-]*[0-9])(?=[\\w-]*[A-Za-z])[\\w-]{24,}"
        ) to REDACTED
    )

    /**
     * Strips file paths, URIs, ROM file names, account names, RetroAchievements credentials, API
     * keys, cookies, and email-like strings from arbitrary text. Lines without a secret are kept.
     * Defense in depth for reports users paste in public: callers should still never put such values
     * in a report, and single values should go through [redactField].
     */
    fun redact(text: String): String = REDACTION_RULES.fold(text) { current, (pattern, replacement) ->
        pattern.replace(current, replacement)
    }

    /**
     * One report value on one line, or [REDACTED] as a whole when any part of it looks sensitive.
     * The raw text is checked before line breaks are flattened, so a value that wraps onto the next
     * line is still seen as its label's value. The flattened text is checked too, because flattening
     * can expose a label that invisible characters had split from its value.
     */
    internal fun redactField(raw: String?, fallback: String): String {
        val text = raw.orEmpty()
        val flat = text.replace(INVISIBLE_OR_SPACE_REGEX, " ").trim()
        return when {
            redact(text) != text || redact(flat) != flat -> REDACTED
            flat.isEmpty() -> fallback
            else -> flat
        }
    }

    fun format(snapshot: DiagnosticsSnapshot): String {
        val versionLine = "${BuildInfoFormatter.versionLabel(redactField(snapshot.versionName, "unknown"))} " +
            "(versionCode ${snapshot.versionCode}, ${redactField(snapshot.buildType, "unknown")})"
        val coreLine = redactField(snapshot.coreVersion, "unknown")
        val androidLine = "${redactField(snapshot.androidRelease, "unknown")} (SDK ${snapshot.androidSdkInt})"
        val manufacturer = redactField(snapshot.deviceManufacturer, "unknown")
        val model = redactField(snapshot.deviceModel, "unknown")
        val abi = redactField(snapshot.cpuAbi, "unknown")
        val deviceLine = "$manufacturer / $model (ABI: $abi)"
        val displaysLine = formatDisplays(snapshot.displays)

        val normalizedSha = normalizeSha256(snapshot.activeRomSha256)
        val hasRom = normalizedSha != null

        val romTitleLine = if (!hasRom) {
            "none"
        } else {
            sanitizeRomTitle(snapshot.activeRomTitle, "none")
        }
        val shaLine = normalizedSha ?: "none"
        val profileLine = if (!hasRom) {
            "none"
        } else if (isCommunityProfile(snapshot.activeProfileId)) {
            communityProfileLabel(snapshot.activeProfileId)
        } else {
            val id = redactField(snapshot.activeProfileId, "")
            val name = redactField(snapshot.activeProfileName, "")
            when {
                name.isNotEmpty() && id.isNotEmpty() -> "$name (`$id`)"
                name.isNotEmpty() -> name
                id.isNotEmpty() -> "`$id`"
                else -> "none"
            }
        }
        val compatibilityLine = if (!hasRom) {
            "none (no ROM loaded)"
        } else {
            val statusName = snapshot.compatibilityStatus?.name ?: RomCompatibilityStatus.UNSUPPORTED.name
            "$statusName (exactRuntimeVerified=${snapshot.exactRuntimeVerified})"
        }
        val engineBaseLine = if (!hasRom) {
            "none"
        } else {
            val engine = redactField(snapshot.engine, "Unknown")
            val baseGame = redactField(snapshot.baseGame, "Unknown")
            "$engine / $baseGame"
        }

        val capabilityEntries = listOf(
            "live_memory" to snapshot.capabilities.liveMemoryRead,
            "battle_state" to snapshot.capabilities.battleStateRead,
            "interactive_battle_controls" to snapshot.capabilities.interactiveBattleControls,
            "battle_auto_open" to snapshot.capabilities.battleAutoOpen,
            "smart_fast_forward" to snapshot.capabilities.smartFastForward,
            "move_tile_damage" to snapshot.capabilities.moveTileDamage,
            "move_tile_effectiveness" to snapshot.capabilities.moveTileEffectiveness
        )
        val enabledCaps = capabilityEntries.filter { it.second }.map { it.first }
        val disabledCaps = capabilityEntries.filterNot { it.second }.map { it.first }

        return buildString {
            appendLine("### DualDex Diagnostics")
            appendLine("- **App:** $versionLine")
            appendLine("- **Build Commit:** ${BuildInfoFormatter.commitLabel(snapshot.gitCommitSha)}")
            appendLine("- **Core:** $coreLine")
            appendLine("- **Android:** $androidLine")
            appendLine("- **Device:** $deviceLine")
            appendLine("- **Displays:** $displaysLine")
            appendLine("- **ROM Title:** $romTitleLine")
            appendLine("- **ROM SHA-256:** $shaLine")
            appendLine("- **Profile:** $profileLine")
            appendLine("- **Compatibility:** $compatibilityLine")
            appendLine("- **Engine / Base Game:** $engineBaseLine")
            appendLine("- **Android Backup:** ${redactField(snapshot.androidBackupStatus, "not recorded")}")
            appendLine("- **Capabilities:**")
            appendLine("  - Enabled: ${enabledCaps.ifEmpty { listOf("none") }.joinToString(", ")}")
            append("  - Disabled: ${disabledCaps.ifEmpty { listOf("none") }.joinToString(", ")}")
        }
    }

    private fun isCommunityProfile(profileId: String?): Boolean =
        profileId?.startsWith(CommunityManifestV1.RUNTIME_ID_PREFIX) == true

    /** Only the validated id is suitable for sharing. Author-supplied names stay out of both reports. */
    internal fun communityProfileLabel(profileId: String?): String =
        "community manifest " + (CommunityManifestV1.manifestIdOf(profileId)?.let { "`$it`" } ?: REDACTED)

    internal fun formatDisplays(displays: List<DisplayDescriptor>): String {
        if (displays.isEmpty()) return "0 (none)"
        val summary = displays
            .sortedBy { it.displayId }
            .joinToString(", ") { display ->
                val flags = buildList {
                    if (display.isDefaultDisplay) add("default")
                    if (display.isPresentationCategory) add("presentation")
                }
                val flagSuffix = if (flags.isEmpty()) "" else " [${flags.joinToString(",")}]"
                "id=${display.displayId} ${display.widthPx}x${display.heightPx}$flagSuffix"
            }
        return "${displays.size} ($summary)"
    }

    private fun normalizeSha256(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (SHA256_REGEX.matches(trimmed)) trimmed.lowercase() else null
    }

    /**
     * Sanitizes a ROM display/header title for privacy-safe diagnostics: strips a trailing
     * `.gba`/`.sav`/state extension, then applies [redactField]. Titles never contain a slash.
     */
    internal fun sanitizeRomTitle(raw: String?, fallback: String = "none"): String {
        val title = raw?.trim().orEmpty()
        if (title.isEmpty()) return fallback
        if (PATH_SEPARATOR_OR_SCHEME_REGEX.containsMatchIn(title)) return REDACTED
        return redactField(title.replace(ROM_EXTENSION_SUFFIX_REGEX, ""), REDACTED)
    }

    /**
     * Selects a privacy-safe ROM title strictly from the internal 12-byte GBA ROM header title
     * or a known bundled [RomHackProfile] name. Never accepts raw user/library filenames or a
     * community manifest's display name.
     */
    fun selectSafeRomTitle(
        headerTitle: String?,
        profileId: String?,
        profileName: String?,
        compatibilityStatus: RomCompatibilityStatus?
    ): String? {
        val cleanHeader = headerTitle?.replace('\n', ' ')?.replace('\r', ' ')?.trim().orEmpty()
        if (cleanHeader.isNotEmpty() && !PATH_SEPARATOR_OR_SCHEME_REGEX.containsMatchIn(cleanHeader)) {
            return sanitizeRomTitle(cleanHeader, "").takeIf { it.isNotEmpty() }
        }
        val knownProfile = !profileId.isNullOrBlank() &&
            !isCommunityProfile(profileId) &&
            profileId != RomHackProfile.UNSUPPORTED.id &&
            compatibilityStatus != null &&
            compatibilityStatus != RomCompatibilityStatus.UNSUPPORTED
        if (knownProfile) {
            return profileName?.replace('\n', ' ')?.replace('\r', ' ')?.trim()
                ?.takeIf { it.isNotEmpty() && !PATH_SEPARATOR_OR_SCHEME_REGEX.containsMatchIn(it) }
        }
        return null
    }
}
