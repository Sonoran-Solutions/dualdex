package com.dualdex.romhack

/**
 * How far DualDex is allowed to trust the ROM bytes that are currently loaded.
 *
 * This is the single source of truth for the beta safety rule: a ROM must never receive
 * confident-looking memory-derived companion data unless DualDex has enough runtime evidence to
 * trust the relevant memory layout. Generic GBA emulation, battery saves, and save states stay
 * available in every state.
 */
enum class RomCompatibilityStatus {
    /** Exact SHA-256 matched a supported profile whose verification flags are set. */
    VERIFIED,

    /**
     * Filename/header/base-game evidence suggests a known game, engine, or profile, but the exact
     * ROM bytes are not verified. Presentation metadata may be shown; profile-dependent memory
     * parsing stays disabled.
     */
    RECOGNIZED_UNVERIFIED,

    /**
     * Matched an enabled community manifest, even by exact SHA-256. The ceiling for user-imported
     * metadata: emulation plus manual companion reference, never live memory.
     */
    COMMUNITY_UNVERIFIED,

    /** No trustworthy supported profile/version. Emulation only. */
    UNSUPPORTED
}

/**
 * Result of inspecting a ROM: what DualDex believes it is, and what it may therefore read.
 *
 * [profile] is always populated so existing presentation callers keep a non-null identity, but it
 * is never a fabricated FireRed substitute: [UNSUPPORTED][RomCompatibilityStatus.UNSUPPORTED]
 * resolves to [RomHackProfile.UNSUPPORTED], which claims no game, no layout, and no hash.
 */
data class RomCompatibility(
    val status: RomCompatibilityStatus,
    /** Identity/profile used for presentation. Never grants memory access by itself. */
    val profile: RomHackProfile,
    /** Candidate profile when the ROM was recognized without an exact hash; null when unsupported. */
    val detectedProfile: RomHackProfile?,
    val matchMethod: ProfileMatchMethod,
    val sha256: String,
    /** Human-readable explanation of why this status was assigned. */
    val reason: String,
    /**
     * Name of the vanilla profile whose base game an expanded (non-retail-size) hack was recognized
     * as, when no profile was selected. Only for keeping the session title, and so the legacy save
     * key, what it was before such ROMs stopped being presented as vanilla; never a trust source.
     * For a community match it is the name built-in detection alone would have used, so installing
     * or removing a manifest never moves a game to another legacy save key.
     */
    val baseGameProfileName: String? = null
) {
    val isVerified: Boolean
        get() = status == RomCompatibilityStatus.VERIFIED

    /**
     * True only when profile-dependent memory parsing is allowed.
     *
     * Fail-closed by construction: an exact-hash verification is required, and the profile must
     * still assert both its own verification and its memory layout.
     */
    val mayReadLiveMemory: Boolean
        get() = status == RomCompatibilityStatus.VERIFIED &&
            !profile.isCommunityManifest &&
            profile.isVerified &&
            profile.memoryLayoutVerified

    companion object {
        fun verified(
            profile: RomHackProfile,
            sha256: String,
            matchMethod: ProfileMatchMethod = ProfileMatchMethod.EXACT_SHA256
        ): RomCompatibility = RomCompatibility(
            status = RomCompatibilityStatus.VERIFIED,
            profile = profile,
            detectedProfile = profile,
            matchMethod = matchMethod,
            sha256 = sha256,
            reason = "Exact SHA-256 match for ${profile.id} (layout verified)"
        )

        fun recognizedUnverified(
            profile: RomHackProfile?,
            sha256: String,
            matchMethod: ProfileMatchMethod,
            reason: String,
            baseGameProfileName: String? = null
        ): RomCompatibility = RomCompatibility(
            status = RomCompatibilityStatus.RECOGNIZED_UNVERIFIED,
            profile = profile ?: RomHackProfile.UNSUPPORTED,
            detectedProfile = profile,
            matchMethod = matchMethod,
            sha256 = sha256,
            reason = reason,
            baseGameProfileName = baseGameProfileName
        )

        /** [builtIn] is what bundled profiles alone made of the same ROM; it only keeps the save title. */
        fun communityUnverified(
            profile: RomHackProfile,
            sha256: String,
            matchMethod: ProfileMatchMethod,
            builtIn: RomCompatibility
        ): RomCompatibility = RomCompatibility(
            status = RomCompatibilityStatus.COMMUNITY_UNVERIFIED,
            profile = profile,
            detectedProfile = profile,
            matchMethod = matchMethod,
            sha256 = sha256,
            reason = "Matched community manifest ${profile.communityManifest?.manifestId} by $matchMethod; " +
                "community profiles are manual companion only",
            baseGameProfileName = builtIn.baseGameProfileName ?: builtIn.profile.name
        )

        fun unsupported(
            sha256: String,
            matchMethod: ProfileMatchMethod = ProfileMatchMethod.DEFAULT_FALLBACK,
            reason: String = "No supported profile matched the ROM header, filename, or SHA-256"
        ): RomCompatibility = RomCompatibility(
            status = RomCompatibilityStatus.UNSUPPORTED,
            profile = RomHackProfile.UNSUPPORTED,
            detectedProfile = null,
            matchMethod = matchMethod,
            sha256 = sha256,
            reason = reason
        )
    }
}

/**
 * User-facing wording for the compatibility model.
 *
 * Kept free of Android dependencies so the exact beta wording is unit-testable and cannot drift
 * between the shell status strip and the individual tabs.
 */
object RomCompatibilityMessages {

    const val VERIFIED_BADGE: String = "Verified"

    const val RECOGNIZED_UNVERIFIED_BADGE: String = "Unverified version"

    const val COMMUNITY_UNVERIFIED_BADGE: String = "Community · Manual companion only"

    /** Pinned in the context strip, where [COMMUNITY_UNVERIFIED_BADGE] would not fit. */
    const val COMMUNITY_UNVERIFIED_STRIP_BADGE: String = "UNVERIFIED · COMMUNITY"

    /** Opens the load notification, before any name. */
    const val COMMUNITY_UNVERIFIED_LOADED: String = "Loaded (Community unverified · no RAM read)"

    const val UNSUPPORTED_BADGE: String = "Unsupported ROM"

    const val RECOGNIZED_UNVERIFIED_DETAIL: String =
        "ROM recognized, but this exact version has not been verified. Live companion data is disabled."

    const val COMMUNITY_UNVERIFIED_DETAIL: String =
        "Matched a community profile you imported. It supplies reference notes only; live companion data is disabled."

    const val UNSUPPORTED_DETAIL: String =
        "This ROM can be played normally, but live companion features are unavailable."

    /** A missing detected profile must use the same status wording as the library. */
    fun profileLabel(profile: RomHackProfile, status: RomCompatibilityStatus): String =
        if (profile.id == RomHackProfile.UNSUPPORTED.id) badge(status) else profile.name

    /**
     * The notification for a ROM that just loaded. A community profile's name is its author's text and
     * could claim to be verified, so it is never shown here: only DualDex's own disclosure, followed by
     * [romTitle], the name the player opened the game by.
     */
    fun loadedMessage(profile: RomHackProfile, status: RomCompatibilityStatus, romTitle: String?): String = when {
        profile.isCommunityManifest || status == RomCompatibilityStatus.COMMUNITY_UNVERIFIED ->
            COMMUNITY_UNVERIFIED_LOADED + romTitle?.trim()?.takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()
        profile.id == RomHackProfile.UNSUPPORTED.id -> "Loaded: ${profileLabel(profile, status)}"
        else -> "Loaded: ${profileLabel(profile, status)} (${profile.engine})"
    }

    /** Short, single-line reason shown in a compact status surface. */
    fun badge(status: RomCompatibilityStatus): String = when (status) {
        RomCompatibilityStatus.VERIFIED -> VERIFIED_BADGE
        RomCompatibilityStatus.RECOGNIZED_UNVERIFIED -> RECOGNIZED_UNVERIFIED_BADGE
        RomCompatibilityStatus.COMMUNITY_UNVERIFIED -> COMMUNITY_UNVERIFIED_BADGE
        RomCompatibilityStatus.UNSUPPORTED -> UNSUPPORTED_BADGE
    }

    /** Full explanation shown inside an affected tab's unavailable state. */
    fun detail(status: RomCompatibilityStatus): String = when (status) {
        RomCompatibilityStatus.VERIFIED -> ""
        RomCompatibilityStatus.RECOGNIZED_UNVERIFIED -> RECOGNIZED_UNVERIFIED_DETAIL
        RomCompatibilityStatus.COMMUNITY_UNVERIFIED -> COMMUNITY_UNVERIFIED_DETAIL
        RomCompatibilityStatus.UNSUPPORTED -> UNSUPPORTED_DETAIL
    }
}
