package com.dualdex.companion.ui

import com.dualdex.romhack.RomCompatibilityMessages
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import java.util.Locale

/**
 * What the context strip shows. [title] is ellipsized when space runs out; [pinnedTrustBadge] is a
 * separate view that never is, so no name can push the disclosure off screen.
 */
data class ContextStripLabels(val title: String, val pinnedTrustBadge: String?)

/** Bounded normalization for suppressing duplicate game/profile labels in the context strip. */
object ContextLabelFormatter {
    fun contextStrip(gameName: String, profile: RomHackProfile, trust: RuntimeRomTrust): ContextStripLabels {
        val displayName = gameName.trim().ifBlank { "Game" }
        val profileName = RomCompatibilityMessages.profileLabel(profile, trust.status).trim()
        val title = if (profileName.isNotBlank() && !namesDescribeSameGame(displayName, profileName)) {
            "$displayName · $profileName"
        } else {
            displayName
        }
        return when {
            // The profile name is the manifest author's text, so the disclosure stays out of the title.
            trust.hasActiveRom && trust.status == RomCompatibilityStatus.COMMUNITY_UNVERIFIED ->
                ContextStripLabels(title, RomCompatibilityMessages.COMMUNITY_UNVERIFIED_STRIP_BADGE)
            trust.hasActiveRom && !trust.isVerified && profile.id != RomHackProfile.UNSUPPORTED.id ->
                ContextStripLabels("$title [${RomCompatibilityMessages.badge(trust.status)}]", null)
            else -> ContextStripLabels(title, null)
        }
    }

    fun namesDescribeSameGame(gameName: String, profileName: String): Boolean {
        val game = normalize(gameName)
        val profile = normalize(profileName)
        if (game.isEmpty() || profile.isEmpty()) return false
        return game == profile || game.contains(profile) || profile.contains(game)
    }

    private fun normalize(value: String): String = value
        .lowercase(Locale.ROOT)
        .replace("&", " and ")
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()
}
