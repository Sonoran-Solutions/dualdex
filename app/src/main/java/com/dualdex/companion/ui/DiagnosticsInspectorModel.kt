package com.dualdex.companion.ui

import com.dualdex.BuildInfoFormatter
import com.dualdex.DiagnosticsFormatter
import com.dualdex.DiagnosticsSnapshot
import com.dualdex.calculator.CalcCapability
import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcSupport
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.RomSessionVerdict
import com.dualdex.emulator.LoadedRomSnapshot
import com.dualdex.emulator.LoadedRomStatus
import com.dualdex.retroachievements.RaAccountStatus
import com.dualdex.retroachievements.RaGameStatus
import com.dualdex.retroachievements.RaRom
import com.dualdex.retroachievements.RaScreenModel
import com.dualdex.retroachievements.RaSessionState
import com.dualdex.retroachievements.RetroAchievementsService
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.system.SystemDescriptor
import java.io.File

data class DiagnosticsRow(val label: String, val value: String)

data class DiagnosticsSection(val title: String, val rows: List<DiagnosticsRow>)

/**
 * The image the core holds next to the verdict and the RetroAchievements state published for it. A ROM
 * switch replaces the image first and each of the others follows on its own, so in between they
 * describe different games. [raRom] is null when nothing is loaded or the image has no usable MD5.
 */
data class DiagnosticsSession(
    val loadedRom: LoadedRomSnapshot,
    val raRom: RaRom?,
    val verdict: RomSessionVerdict,
    val achievements: RaSessionState
) {
    val isConsistent: Boolean
        get() = verdictMatchesCore && achievementsMatchCore

    private val verdictMatchesCore: Boolean
        get() = when (val identity = verdict.identity) {
            null -> loadedRom.status == LoadedRomStatus.UNLOADED
            else -> loadedRom.status == LoadedRomStatus.BOUND &&
                identity.sha256.equals(loadedRom.sha256, ignoreCase = true)
        }

    private val achievementsMatchCore: Boolean
        get() = achievements.observedRom == raRom && (raRom != null || achievements.game == RaGameStatus.NONE)

    companion object {
        fun sample(viewModel: CompanionViewModel, retroAchievements: RetroAchievementsService): DiagnosticsSession {
            val core = viewModel.coreCoordinator
            val (loadedRom, raRom) = core.executeExclusive { core.loadedRomSnapshotLocked() to core.raRom.value }
            return DiagnosticsSession(loadedRom, raRom, viewModel.romSessionVerdict(), retroAchievements.state.value)
        }
    }
}

/**
 * Pure model behind the in-app diagnostics inspector and its bug report.
 *
 * The screen and the report are built from the same [sections], so what the user reads is what gets
 * copied. Only whitelisted facts are read: the ROM's file name, title, and location and the
 * RetroAchievements user name and messages are never used. Every value also passes
 * [DiagnosticsFormatter.redactField] in case an input unexpectedly carries one.
 */
class DiagnosticsInspectorModel(
    private val snapshot: DiagnosticsSnapshot,
    private val system: SystemDescriptor?,
    private val profile: RomHackProfile,
    private val trust: RuntimeRomTrust,
    private val achievements: RaSessionState
) {
    val sections: List<DiagnosticsSection> = listOf(
        buildSection(),
        gameSection(),
        coreSection(),
        calculatorSection(),
        displaySection(),
        achievementsSection()
    )

    /** Paste-ready Markdown for a public GitHub issue. */
    fun formatSanitizedBugReport(): String = DiagnosticsFormatter.redact(buildString {
        appendLine("### DualDex Bug Report")
        appendLine()
        appendLine("**What happened:** ")
        appendLine()
        appendLine("**Steps to reproduce:** ")
        for (section in sections) {
            appendLine()
            appendLine("#### ${section.title}")
            section.rows.forEach { appendLine("- **${it.label}:** ${it.value}") }
        }
    }).trimEnd()

    private fun buildSection() = section(
        "Build & device",
        "App" to BuildInfoFormatter.versionLabel(snapshot.versionName),
        "Build" to BuildInfoFormatter.buildMetaLine(
            snapshot.versionCode, snapshot.buildType, snapshot.gitCommitSha
        ),
        "Android" to "${snapshot.androidRelease} (SDK ${snapshot.androidSdkInt})",
        "Device" to "${snapshot.deviceManufacturer} ${snapshot.deviceModel} (${snapshot.cpuAbi})",
        "Android Backup" to snapshot.androidBackupStatus
    )

    private fun gameSection(): DiagnosticsSection {
        if (!trust.hasActiveRom) return section("Game", "ROM" to "No game loaded")
        val console = system?.let { "${it.displayName} (${it.shortName})" } ?: "Unknown"
        // A session without compatibility evidence published no verdict to report.
        if (trust.detectedSha256.isBlank()) return section(
            "Game",
            "Console" to console,
            "ROM SHA-256 (short)" to shortHash(trust.activeRomSha256),
            "Compatibility" to "Not determined"
        )
        val recognized = !RomHackProfile.isUnsupportedPlaceholder(profile)
        return section(
            "Game",
            "Console" to console,
            "ROM SHA-256 (short)" to shortHash(trust.activeRomSha256),
            "Compatibility" to trust.status.name,
            "Detected by" to trust.matchMethod.name,
            "Profile" to when {
                profile.isCommunityManifest -> DiagnosticsFormatter.communityProfileLabel(profile.id)
                recognized -> "${profile.name} (${profile.id})"
                else -> "None"
            },
            "Engine / base game" to if (recognized) "${profile.engine} / ${profile.baseGame}" else "Unknown",
            "Profile flags" to if (recognized) flags(
                "verified" to profile.isVerified,
                "memory layout" to profile.memoryLayoutVerified,
                "battle state" to profile.battleStateReadVerified,
                "battle UI" to profile.battleUiVerified,
                "move selection" to profile.moveSelectionVerified,
                "interactive controls" to profile.interactiveControlsVerified
            ) else "None",
            "Live memory reads" to allowed(trust.mayReadLiveMemory),
            "Live battle reads" to allowed(trust.mayReadBattleState)
        )
    }

    private fun coreSection() = section(
        "Emulator core",
        "Core" to snapshot.coreVersion,
        "Runs this console" to when {
            system == null -> "Unknown (no identified game)"
            system.emulationSupportedByBundledCore -> "Yes (${system.shortName})"
            else -> "No (${system.shortName})"
        }
    )

    private fun calculatorSection(): DiagnosticsSection {
        val capability = if (trust.hasActiveRom) CalcCapabilityPolicy.capabilityFor(profile) else null
        return section(
            "Calculator",
            "Engine" to "@smogon/calc on QuickJS-NG",
            "Ruleset" to (capability?.let { "${it.ruleset.name} · ${it.label}" } ?: "None for this game"),
            "Tier" to calculatorTier(capability, trust.exactRuntimeVerified)
        )
    }

    private fun displaySection() = section(
        "Displays",
        "Topology" to when (snapshot.displays.size) {
            0 -> "Unknown"
            1 -> "Single display"
            else -> "${snapshot.displays.size} displays"
        },
        "Detected" to DiagnosticsFormatter.formatDisplays(snapshot.displays)
    )

    private fun achievementsSection(): DiagnosticsSection {
        val policy = achievements.hardcorePolicy
        return section(
            "RetroAchievements",
            "Account" to when (achievements.account) {
                RaAccountStatus.SIGNED_OUT -> "Signed out"
                RaAccountStatus.SIGNING_IN -> "Signing in"
                RaAccountStatus.SIGNED_IN -> "Signed in"
            },
            "Set" to when (achievements.game) {
                RaGameStatus.NONE -> "None"
                RaGameStatus.LOADING -> "Looking up"
                RaGameStatus.ACTIVE -> RaScreenModel.progress(achievements.achievements).label
                RaGameStatus.NO_SET -> "No set for this ROM"
                RaGameStatus.UNAVAILABLE -> "Unavailable, retrying"
            },
            "Hardcore requested" to yesNo(achievements.hardcoreRequested),
            "Hardcore active" to when {
                achievements.isTrackingHardcore -> "Yes"
                policy.isHardcoreActive -> "Pending (assists are locked; nothing is tracked yet)"
                else -> "No"
            },
            "Locked assists" to policy.lockedAssists.joinToString(", ") { it.label }.ifEmpty { "None" },
            "Offline" to yesNo(achievements.offline)
        )
    }

    private fun section(title: String, vararg rows: Pair<String, String>) =
        DiagnosticsSection(title, rows.map { (label, value) -> DiagnosticsRow(label, clean(value)) })

    companion object {
        private const val SHORT_HASH_LENGTH = 12
        private const val MAX_COLLECT_ATTEMPTS = 3
        private val SHA256 = Regex("^[0-9a-f]{64}$")

        fun shortHash(sha256: String?): String =
            sha256?.trim()?.lowercase()?.takeIf(SHA256::matches)?.take(SHORT_HASH_LENGTH) ?: "Unavailable"

        /**
         * README tiers: A is a verified live layout with a Verified calculator ceiling, B the same
         * with an Approximate ceiling. A build that is not exact-verified never reaches either.
         */
        fun calculatorTier(capability: CalcCapability?, exactRuntimeVerified: Boolean): String = when {
            capability == null || capability.ceiling == CalcSupport.UNSUPPORTED -> "Unavailable"
            !exactRuntimeVerified -> "Untiered (Approximate at most; this exact ROM is not verified)"
            capability.ceiling == CalcSupport.VERIFIED -> "Tier A (up to Verified)"
            else -> "Tier B (Approximate at most)"
        }

        /**
         * The console of a loaded ROM, read from the extension the session gave its cache file. Null
         * when the file is gone or the same bytes were cached for more than one console.
         */
        fun systemOfCachedRom(romCacheDir: File, sha256: String): SystemDescriptor? =
            SystemDescriptor.all().filter { cachedRom(romCacheDir, sha256, it).isFile }.singleOrNull()

        fun cachedRom(romCacheDir: File, sha256: String, system: SystemDescriptor): File =
            File(romCacheDir, "${sha256.lowercase()}.${system.canonicalExtension}")

        /**
         * Collects from one sample of the session. A ROM switch around [collect] would mix two
         * games, so a result counts only if the core held the sample's ROM, at the same core
         * generation, before and after. Achievement progress may move on meanwhile: [collect] only
         * sees the sampled state. Null when no attempt sees a settled session.
         */
        fun <T> collectForStableSession(session: () -> DiagnosticsSession, collect: (DiagnosticsSession) -> T): T? {
            repeat(MAX_COLLECT_ATTEMPTS) {
                val before = session()
                if (before.isConsistent) {
                    val result = collect(before)
                    if (session().copy(achievements = before.achievements) == before) return result
                }
            }
            return null
        }

        private fun clean(value: String): String = DiagnosticsFormatter.redactField(value, "unknown")

        private fun flags(vararg flags: Pair<String, Boolean>): String =
            flags.joinToString(", ") { (name, on) -> "$name ${yesNo(on).lowercase()}" }

        private fun yesNo(value: Boolean) = if (value) "Yes" else "No"
        private fun allowed(value: Boolean) = if (value) "Allowed" else "Blocked"
    }
}
