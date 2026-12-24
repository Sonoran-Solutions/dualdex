package com.dualdex.retroachievements

import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId

enum class RaAchievementFilter(val label: String) {
    ALL("All"),
    LOCKED("Locked"),
    UNLOCKED("Unlocked"),
    MISSABLE("Missable");

    fun accepts(achievement: RaAchievement): Boolean = when (this) {
        ALL -> true
        LOCKED -> !achievement.unlocked
        UNLOCKED -> achievement.unlocked
        MISSABLE -> achievement.isMissable
    }
}

data class RaProgress(val unlocked: Int, val total: Int, val points: Int, val totalPoints: Int) {
    val label: String get() = "$unlocked / $total unlocked · $points / $totalPoints pts"
}

/** Pure wording and arithmetic for the Achievements screen. */
object RaScreenModel {
    /**
     * Systems whose sets the native client accepts. `ra_bridge.c` maps GBA memory only and reports
     * any other console as "no set", so the screen must not blame the ROM for that.
     */
    val SUPPORTED_SYSTEMS: Set<SystemId> = setOf(SystemId.GBA)

    fun progress(achievements: List<RaAchievement>): RaProgress {
        val unlocked = achievements.filter { it.unlocked }
        return RaProgress(
            unlocked = unlocked.size,
            total = achievements.size,
            points = unlocked.sumOf { it.points },
            totalPoints = achievements.sumOf { it.points }
        )
    }

    fun modeTitle(policy: RaHardcorePolicy): String =
        if (policy.isHardcoreActive) "HARDCORE ACTIVE" else "SOFTCORE"

    fun modeDetail(state: RaSessionState): String {
        val locked = state.hardcorePolicy.lockedAssists
        return when {
            locked.isNotEmpty() ->
                "Locked: ${locked.joinToString(", ") { it.label }}. Fast-forward and the turbo buttons stay available."
            state.hardcoreRequested && state.account == RaAccountStatus.SIGNED_OUT ->
                "Hardcore is on in settings but not active. Sign in to use it; no assists are locked."
            state.hardcoreRequested ->
                "Hardcore is on in settings and starts when a supported game loads its set. No assists are locked now."
            else -> "No assists are locked."
        }
    }

    /** What the current game means for achievements, or empty when there is nothing to say. */
    fun gameStatus(state: RaSessionState, system: SystemDescriptor?): String {
        if (state.account != RaAccountStatus.SIGNED_IN) return ""
        val unsupported = system?.takeIf { it.id !in SUPPORTED_SYSTEMS }
        return when (state.game) {
            RaGameStatus.NONE -> "Open a GBA game to check for achievements."
            RaGameStatus.LOADING -> "Looking up achievement set…"
            RaGameStatus.ACTIVE -> state.gameTitle.orEmpty()
            RaGameStatus.NO_SET -> if (unsupported != null) {
                "Achievements are not available for ${unsupported.displayName} games in DualDex yet. " +
                    "The game plays normally and nothing is tracked."
            } else {
                "RetroAchievements has no usable set for this exact ROM file. It may be a different revision, " +
                    "a ROM hack, or a patched copy. The game plays normally and nothing is tracked."
            }
            RaGameStatus.UNAVAILABLE ->
                "The achievement set could not be loaded, so nothing is tracked yet. Retrying automatically."
        }
    }

    fun emptyFilterText(filter: RaAchievementFilter): String = when (filter) {
        RaAchievementFilter.ALL -> "This set has no achievements."
        RaAchievementFilter.LOCKED -> "Nothing left to unlock."
        RaAchievementFilter.UNLOCKED -> "Nothing unlocked yet."
        RaAchievementFilter.MISSABLE -> "This set marks no achievements as missable."
    }

    const val OFFLINE_TEXT =
        "Offline. Unlocks are kept in memory and sent when the connection returns. " +
            "Keep DualDex open: closing the app or signing out discards them."
}
