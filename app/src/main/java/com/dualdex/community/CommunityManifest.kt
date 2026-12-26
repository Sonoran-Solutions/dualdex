package com.dualdex.community

import com.dualdex.romhack.RomHackProfile
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import java.security.MessageDigest

/**
 * Mechanics family an author declares for reference data. It selects a generic, bundled data set; it
 * is not evidence about a ROM, and `CalcCapabilityPolicy` still decides whether damage may be shown.
 */
enum class CommunityCalcFamily(
    val id: String,
    val engine: String,
    val gameDataPackId: String,
    val hasPhysSpecSplit: Boolean
) {
    VANILLA_GEN3("vanilla_gen3", "Vanilla", "gen3_vanilla", false),
    CFRU("cfru", "CFRU", "modern_cfru", true),
    EXPANSION("expansion", "pokeemerald-expansion", "modern", true),
    GEN12("gen12", "Gen I/II", "gen3_vanilla", false),
    GEN45("gen45", "Gen IV/V", "gen3_vanilla", true),
    NONE("none", "Unknown", "gen3_vanilla", false)
}

enum class CommunityEvPolicy(val id: String) { STANDARD("standard"), DISABLED("disabled") }

data class CommunityLevelCap(val milestone: String, val level: Int)

data class CommunityGuideLink(val label: String, val url: String)

/**
 * A validated schema-v1 community manifest: descriptive, manual-companion metadata only.
 *
 * It has no field for a memory address, a verification flag, a native game id or code, so no value
 * of this type can express more trust than `COMMUNITY_UNVERIFIED`. Build it only through
 * [CommunityManifestValidator].
 */
data class CommunityManifestV1(
    val manifestId: String,
    val displayName: String,
    val author: String,
    val version: String,
    val description: String,
    val sourceUrl: String?,
    val console: SystemId,
    val sha256: List<String>,
    val romCode: String?,
    val headerKeywords: List<String>,
    val calcFamily: CommunityCalcFamily,
    val evPolicy: CommunityEvPolicy?,
    val levelCaps: List<CommunityLevelCap>,
    val notes: String?,
    val guideLinks: List<CommunityGuideLink>
) {
    /** The manifest as a JSON tree; optional fields that were absent stay absent. */
    internal fun toTree(): Map<String, Any?> = buildMap {
        put("schemaVersion", SCHEMA_VERSION)
        put("manifestId", manifestId)
        put("displayName", displayName)
        put("author", author)
        put("version", version)
        put("description", description)
        sourceUrl?.let { put("sourceUrl", it) }
        put("console", console.id)
        put("detection", buildMap {
            if (sha256.isNotEmpty()) put("sha256", sha256)
            romCode?.let { put("romCode", it) }
            if (headerKeywords.isNotEmpty()) put("headerKeywords", headerKeywords)
        })
        put("capabilities", buildMap {
            put("calcFamily", calcFamily.id)
            evPolicy?.let { put("evPolicy", it.id) }
            if (levelCaps.isNotEmpty()) {
                put("levelCaps", levelCaps.map { mapOf("milestone" to it.milestone, "level" to it.level) })
            }
            notes?.let { put("notes", it) }
            if (guideLinks.isNotEmpty()) {
                put("guideLinks", guideLinks.map { mapOf("label" to it.label, "url" to it.url) })
            }
        })
    }

    /** SHA-256 of the canonical JSON, so formatting and key order never change a manifest's digest. */
    val digest: String by lazy {
        MessageDigest.getInstance("SHA-256")
            .digest(StrictJson.canonical(toTree()).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /**
     * The presentation profile for a matched ROM. Every trust flag, offset and game id keeps its
     * fail-closed default, and [RomHackProfile.communityManifest] marks it so the trust model
     * refuses it even if a later copy changed those flags.
     *
     * No `docsUrl` is set: the Docs tab would load that unreviewed host without being asked.
     */
    fun toProfile(): RomHackProfile = RomHackProfile(
        id = RUNTIME_ID_PREFIX + manifestId,
        name = displayName,
        baseGame = SystemDescriptor.forSystem(console).displayName,
        gameId = 0,
        developer = author,
        engine = calcFamily.engine,
        hasEvs = evPolicy != CommunityEvPolicy.DISABLED,
        hasPhysSpecSplit = calcFamily.hasPhysSpecSplit,
        steelResistsGhostDark = calcFamily != CommunityCalcFamily.CFRU && calcFamily != CommunityCalcFamily.EXPANSION,
        headerTitles = headerKeywords,
        sha256Hashes = sha256,
        gameDataPackId = calcFamily.gameDataPackId,
        system = console,
        communityManifest = this
    )

    companion object {
        const val SCHEMA_VERSION = 1

        /** `:` is outside both the manifest-id and built-in profile-id grammars, so ids cannot collide. */
        const val RUNTIME_ID_PREFIX = "community:"

        /** The manifest id inside a runtime profile id, or null when it is not a well-formed one. */
        fun manifestIdOf(profileId: String?): String? =
            profileId?.takeIf { it.startsWith(RUNTIME_ID_PREFIX) }
                ?.removePrefix(RUNTIME_ID_PREFIX)
                ?.takeIf { CommunityManifestValidator.MANIFEST_ID.matches(it) }
    }
}
