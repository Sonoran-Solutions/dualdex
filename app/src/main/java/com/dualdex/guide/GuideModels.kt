package com.dualdex.guide

/**
 * Hint-first, spoiler-safe companion guide domain (Wave 4 `w4-guide-tab`).
 *
 * Every entry is original, concise reference metadata written for DualDex (MIT clean-room); no
 * game script dumps or copyrighted assets. Entries reveal progressively: a collapsed card shows only
 * its title, the first tap shows a spoiler-light hint, the second tap shows the full answer.
 */
enum class GuidePage(val label: String) {
    HERE("HERE"),
    NEXT_BOSS("NEXT BOSS"),
    EVOLUTIONS("EVOLUTIONS"),
    TIPS("TIPS")
}

/** Tap progression is `COLLAPSED -> HINT -> ANSWER -> COLLAPSED`. */
enum class GuideRevealStage(val nextTapLabel: String) {
    COLLAPSED("Tap for HINT"),
    HINT("Tap for ANSWER"),
    ANSWER("Tap to hide");

    fun next(): GuideRevealStage = when (this) {
        COLLAPSED -> HINT
        HINT -> ANSWER
        ANSWER -> COLLAPSED
    }
}

enum class GuideEntryKind { AREA_ENCOUNTERS, AREA_ITEMS, AREA_GIFTS, BOSS, EVOLUTION, TIP }

/**
 * One guide card.
 *
 * - [title] and [hint] are pre-answer text and must stay spoiler-light. When [requiredSpeciesDex]
 *   is set, [title] names that species (the evolving Pokémon for [GuideEntryKind.EVOLUTION]); the
 *   engine masks it while spoiler-safe mode is active and the species is unseen.
 * - [spoilerSpeciesDexIds] are National Dex ids named only in [answer] (evolved forms, gifts, aces).
 *   Spoiler-safe search never matches answer text that names an unseen species.
 * - [badgeIndex] is the badge bit (0..7) a [GuidePage.NEXT_BOSS] entry awards; `null` for
 *   rivals, villains, League and post-game entries, which are never auto-ticked from badges.
 * - [isLeagueMilestone] marks the one [GuidePage.NEXT_BOSS] entry of a catalog that is next once every
 *   badge is won. Story checkpoints before it cannot be ticked, so they must not take its place.
 */
data class GuideEntry(
    val id: String,
    val page: GuidePage,
    val kind: GuideEntryKind,
    val title: String,
    val hint: String,
    val answer: String,
    val areaNames: Set<String> = emptySet(),
    val badgeIndex: Int? = null,
    val levelCap: Int? = null,
    val requiredSpeciesDex: Int? = null,
    val spoilerSpeciesDexIds: Set<Int> = emptySet(),
    val isLeagueMilestone: Boolean = false
)

/** The highest level a boss brings, for players who keep their team at or under it. */
data class BossLevelCap(
    val entryId: String,
    val title: String,
    /** Badge bit this boss awards; null for rivals, villains, the League and later fights. */
    val badgeIndex: Int?,
    val levelCap: Int,
    /** Where a hack's caps come from and how far to trust them; null for a retail game. */
    val note: String?
)

/**
 * Live state the guide may read. Nullable fields mean "not readable for this ROM"; the engine never
 * guesses them. [isSupportedProfile] must only be true for a verified profile/ROM identity.
 */
data class GuideLiveContext(
    val profileId: String,
    val gameId: Int,
    val isSupportedProfile: Boolean,
    val areaName: String?,
    val badgeBits: Int?,
    val badgeCount: Int?,
    val partyNationalDexIds: Set<Int>,
    val seenDexIds: Set<Int>?,
    val caughtDexIds: Set<Int>?,
    val spoilerSafe: Boolean = true
)

/**
 * A card ready to draw. [visibleHint] is non-null at [GuideRevealStage.HINT] and
 * [GuideRevealStage.ANSWER]; [visibleAnswer] only at [GuideRevealStage.ANSWER]. [entry] keeps the
 * raw catalog data for identity and must not be drawn directly; draw [displayTitle] instead.
 */
data class RenderedGuideCard(
    val entry: GuideEntry,
    val stage: GuideRevealStage,
    val isDone: Boolean,
    val isNextBoss: Boolean,
    val nextTapLabel: String,
    val visibleHint: String?,
    val visibleAnswer: String?,
    val displayTitle: String = entry.title,
    val isInParty: Boolean = false,
    val isCurrentArea: Boolean = false,
    val isTitleMasked: Boolean = false
)
