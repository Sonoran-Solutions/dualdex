package com.dualdex.library

/**
 * Pure-JVM presentation model and visibility policy for the inline `#178`-safe
 * first-run onboarding card shown at the top of the Library tab.
 */
data class LibraryOnboardingModel(
    val isVisible: Boolean,
    val title: String,
    val summaryPoints: List<String>,
    val primaryActionLabel: String,
    val settingsLinkLabel: String,
    val savesLinkLabel: String,
    val dismissLabel: String
)

object OnboardingPolicy {

    const val TITLE = "Welcome to DualDex"
    const val PRIMARY_ACTION_CHOOSE_FOLDER = "Choose ROM Folder"
    const val PRIMARY_ACTION_CHANGE_FOLDER = "ROM Folder"
    const val SETTINGS_LINK_LABEL = "Settings"
    const val SAVES_LINK_LABEL = "Saves / Import .sav"
    const val DISMISS_LABEL = "Dismiss"

    const val NO_ROMS_OR_BIOS_POINT =
        "No ROMs or BIOS files included: bring your own legally obtained GBA, GB, or GBC ROMs (.gba, .gb, .gbc)."
    const val DUAL_SCREEN_POINT =
        "Dual-screen companion: on AYN Thor, the game runs on the top screen and the live companion runs on the bottom screen (with automatic split-screen fallback on single-display devices)."
    const val COMPATIBILITY_TRUST_POINT =
        "Unsupported or unverified ROMs still emulate and save normally, while live memory companion features stay fail-closed and read-only unless your exact ROM build is verified."

    fun shouldShow(
        isOnboardingDismissed: Boolean,
        dismissedInSession: Boolean = false
    ): Boolean = !isOnboardingDismissed && !dismissedInSession

    fun build(
        isOnboardingDismissed: Boolean,
        dismissedInSession: Boolean = false,
        hasConfiguredFolder: Boolean = false
    ): LibraryOnboardingModel = LibraryOnboardingModel(
        isVisible = shouldShow(
            isOnboardingDismissed = isOnboardingDismissed,
            dismissedInSession = dismissedInSession
        ),
        title = TITLE,
        summaryPoints = listOf(
            NO_ROMS_OR_BIOS_POINT,
            DUAL_SCREEN_POINT,
            COMPATIBILITY_TRUST_POINT
        ),
        primaryActionLabel = if (hasConfiguredFolder) {
            PRIMARY_ACTION_CHANGE_FOLDER
        } else {
            PRIMARY_ACTION_CHOOSE_FOLDER
        },
        settingsLinkLabel = SETTINGS_LINK_LABEL,
        savesLinkLabel = SAVES_LINK_LABEL,
        dismissLabel = DISMISS_LABEL
    )
}
