package com.dualdex.guide

import java.text.Normalizer
import java.util.EnumMap
import java.util.Locale

/** Inline note shown on [GuidePage.HERE] when the live area is unknown or has no guide entry. */
const val GUIDE_AREA_UNAVAILABLE_NOTE = "Current area unavailable — browsing all areas"

/** Inline note shown on [GuidePage.NEXT_BOSS] when live badge progress is unavailable. */
const val GUIDE_BADGE_UNAVAILABLE_NOTE = "Live badge progress unavailable — tap any boss card for a spoiler-safe hint"

/** Title shown instead of an unseen species' name while spoiler-safe mode is active. */
const val GUIDE_MASKED_SPECIES_TITLE = "Unseen Pokémon"

/**
 * The only way to obtain guide entries. Fails closed: an unsupported/unverified profile, an
 * unknown profile id, or a profile id paired with the wrong game id yields an empty list, so one
 * game's guide never leaks into another (e.g. FireRed entries on Ghost Grey).
 */
fun supportedCatalogFor(profileId: String, gameId: Int, isSupportedProfile: Boolean): List<GuideEntry> {
    if (!isSupportedProfile) return emptyList()
    return GuideCatalog.catalogFor(profileId, gameId).orEmpty()
}

/**
 * Progressive-reveal state. At most one entry per page is open, so opening a card collapses its
 * neighbour and players never spoil an adjacent entry by accident.
 */
class GuideRevealState {
    private val openByPage = EnumMap<GuidePage, Pair<String, GuideRevealStage>>(GuidePage::class.java)
    private var boundRom: String? = null
    private var hasBoundRom = false

    fun stageOf(page: GuidePage, entryId: String): GuideRevealStage =
        openByPage[page]?.takeIf { it.first == entryId }?.second ?: GuideRevealStage.COLLAPSED

    fun openEntryId(page: GuidePage): String? = openByPage[page]?.first

    /** Advances `COLLAPSED -> HINT -> ANSWER -> COLLAPSED`; any other open entry on [page] collapses. */
    fun tap(page: GuidePage, entryId: String): GuideRevealStage {
        val current = openByPage[page]
        val next = if (current?.first == entryId) current.second.next() else GuideRevealStage.HINT
        if (next == GuideRevealStage.COLLAPSED) openByPage.remove(page) else openByPage[page] = entryId to next
        return next
    }

    fun collapseAll() = openByPage.clear()

    /**
     * Binds the state to a ROM. Returns true (and collapses everything) when the ROM differs from
     * the previously bound one, including the first bind; false when it is unchanged.
     */
    fun resetForRom(romSha256: String?): Boolean {
        val normalized = romSha256?.trim()?.lowercase(Locale.ROOT)?.ifEmpty { null }
        if (hasBoundRom && normalized == boundRom) return false
        hasBoundRom = true
        boundRom = normalized
        collapseAll()
        return true
    }
}

/**
 * Builds the cards for [page]. Pure and deterministic: the catalog comes only from
 * [supportedCatalogFor], so an unsupported [context] always yields an empty list.
 *
 * - HERE: entries matching [GuideLiveContext.areaName] first, then the rest alphabetically; with no
 *   match everything is alphabetical (pair with [guideAreaNote]).
 * - NEXT_BOSS: catalog order; done-ticks from badge bits (preferred) or badge count. The next boss is
 *   the first one whose badge is missing, or the first entry after the last badge once all are won.
 *   Checkpoints between Gyms are never next, because no badge tells whether they are done. Without any
 *   badge data nothing is ticked or highlighted.
 * - EVOLUTIONS: entries for species in the current party first, then the rest in catalog order.
 * - Spoiler-safe: while a card is not at ANSWER, a title naming an unseen species is masked, and
 *   search never matches masked titles or answers that name unseen species.
 */
fun buildCards(
    page: GuidePage,
    context: GuideLiveContext,
    revealState: GuideRevealState,
    query: String = ""
): List<RenderedGuideCard> {
    val entries = supportedCatalogFor(context.profileId, context.gameId, context.isSupportedProfile)
        .filter { it.page == page }
    if (entries.isEmpty()) return emptyList()

    val known: Set<Int> = context.seenDexIds.orEmpty() + context.partyNationalDexIds
    val party = context.partyNationalDexIds

    val ordered: List<Pair<GuideEntry, Boolean>> = when (page) {
        GuidePage.HERE -> {
            val (here, rest) = entries.partition { matchesArea(it, context.areaName) }
            here.map { it to true } + rest.sortedBy { foldText(it.title) }.map { it to false }
        }
        GuidePage.EVOLUTIONS -> {
            val (inParty, rest) = entries.partition { isInParty(it, party) }
            (inParty + rest).map { it to false }
        }
        GuidePage.NEXT_BOSS, GuidePage.TIPS -> entries.map { it to false }
    }

    val badgeEntries = entries.filter { it.badgeIndex != null }
    val doneById = ordered.associate { (entry, _) ->
        entry.id to isBossDone(entry, badgeEntries.indexOf(entry), context)
    }
    val hasBadgeData = context.badgeBits != null || context.badgeCount != null
    val nextBossId = if (page == GuidePage.NEXT_BOSS && hasBadgeData) {
        val next = badgeEntries.firstOrNull { doneById[it.id] != true }
            ?: entries.drop(entries.indexOfLast { it.badgeIndex != null } + 1).firstOrNull()
        next?.id
    } else null

    val foldedQuery = foldText(query)
    return ordered.mapNotNull { (entry, isCurrentArea) ->
        val stage = revealState.stageOf(page, entry.id)
        val masked = isTitleMasked(entry, stage, context.spoilerSafe, known)
        if (foldedQuery.isNotEmpty() && !matchesQuery(entry, stage, masked, context.spoilerSafe, foldedQuery)) {
            return@mapNotNull null
        }
        RenderedGuideCard(
            entry = entry,
            stage = stage,
            isDone = doneById[entry.id] == true,
            isNextBoss = entry.id == nextBossId,
            nextTapLabel = stage.nextTapLabel,
            visibleHint = if (stage != GuideRevealStage.COLLAPSED) entry.hint else null,
            visibleAnswer = if (stage == GuideRevealStage.ANSWER) entry.answer else null,
            displayTitle = if (masked) GUIDE_MASKED_SPECIES_TITLE else entry.title,
            isInParty = page == GuidePage.EVOLUTIONS && isInParty(entry, party),
            isCurrentArea = isCurrentArea,
            isTitleMasked = masked
        )
    }
}

/**
 * [GUIDE_AREA_UNAVAILABLE_NOTE] when a supported catalog has HERE entries but the live area is
 * unknown or unmatched; null otherwise (including unsupported profiles, which show no guide at all).
 */
fun guideAreaNote(context: GuideLiveContext): String? {
    val areas = supportedCatalogFor(context.profileId, context.gameId, context.isSupportedProfile)
        .filter { it.page == GuidePage.HERE }
    if (areas.isEmpty()) return null
    return if (areas.any { matchesArea(it, context.areaName) }) null else GUIDE_AREA_UNAVAILABLE_NOTE
}

/** [gymOrder] is the entry's place among badge entries, which is not always its badge bit (Platinum). */
private fun isBossDone(entry: GuideEntry, gymOrder: Int, context: GuideLiveContext): Boolean {
    val index = entry.badgeIndex ?: return false
    if (entry.page != GuidePage.NEXT_BOSS || index !in 0..31) return false
    context.badgeBits?.let { return ((it ushr index) and 1) == 1 }
    context.badgeCount?.let { return gymOrder < it }
    return false
}

private fun isInParty(entry: GuideEntry, party: Set<Int>): Boolean {
    if (party.isEmpty()) return false
    val required = entry.requiredSpeciesDex
    return (required != null && required in party) || entry.spoilerSpeciesDexIds.any { it in party }
}

/** Masks unseen species titles in spoiler-safe mode even when Pokédex data is unavailable. */
private fun isTitleMasked(entry: GuideEntry, stage: GuideRevealStage, spoilerSafe: Boolean, known: Set<Int>): Boolean {
    if (!spoilerSafe || stage == GuideRevealStage.ANSWER) return false
    val species = entry.requiredSpeciesDex ?: return false
    return species !in known
}

private fun matchesQuery(
    entry: GuideEntry,
    stage: GuideRevealStage,
    titleMasked: Boolean,
    spoilerSafe: Boolean,
    foldedQuery: String
): Boolean {
    val answerSearchable = !spoilerSafe || stage == GuideRevealStage.ANSWER
    val haystack = buildList {
        add(if (titleMasked) GUIDE_MASKED_SPECIES_TITLE else entry.title)
        add(entry.hint)
        addAll(entry.areaNames)
        if (answerSearchable) add(entry.answer)
    }.joinToString(" ") { foldText(it) }
    return haystack.contains(foldedQuery)
}

/** Word-boundary match so "Route 1" never matches "Route 10"; either side may be the longer name. */
internal fun matchesArea(entry: GuideEntry, areaName: String?): Boolean {
    val current = areaName?.let(::foldText)?.takeIf { it.isNotEmpty() } ?: return false
    val paddedCurrent = " $current "
    return entry.areaNames.any { name ->
        val candidate = foldText(name)
        candidate.isNotEmpty() && (paddedCurrent.contains(" $candidate ") || " $candidate ".contains(paddedCurrent))
    }
}

/** Lowercase, accent-free, punctuation-free, single-spaced text ("Mt. Moon" -> "mt moon"). */
internal fun foldText(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .lowercase(Locale.ROOT)
        .replace(NON_ALPHANUMERIC, " ")
        .trim()

private val COMBINING_MARKS = Regex("\\p{Mn}+")
private val NON_ALPHANUMERIC = Regex("[^a-z0-9]+")
