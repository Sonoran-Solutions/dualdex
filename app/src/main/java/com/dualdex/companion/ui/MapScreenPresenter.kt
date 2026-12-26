package com.dualdex.companion.ui

import com.dualdex.pokemon.LocationUnavailableReason
import com.dualdex.pokemon.PlayerLocation
import com.dualdex.pokemon.RegionId
import com.dualdex.pokemon.RegionMapDatabase
import com.dualdex.pokemon.RegionMapSection
import com.dualdex.pokemon.LocationStrategy
import com.dualdex.romhack.RuntimeRomTrust

/**
 * What the Map screen is currently showing in its location header and detail sheet.
 *
 * These are mutually exclusive, and keeping them as one value is what prevents the
 * two bugs this type was introduced to fix:
 *
 *  * a live location could be shown in the heading while the detail sheet kept
 *    describing an older location, because "is this live?" was a bare boolean that
 *    was only ever set once;
 *  * tapping a static tile and then receiving a live update silently replaced the
 *    user's deliberate selection.
 */
sealed interface MapSelection {
    /** Nothing is selected; the sheet must not imply a location. */
    data object None : MapSelection

    /**
     * The detail sheet is following the player's own resolved location, so it must
     * update on every location change and clear when the location is invalidated.
     */
    data class Live(val section: RegionMapSection) : MapSelection

    /**
     * The user deliberately selected a static map section. It survives live updates
     * and is never presented as the player's current position.
     */
    data class Browsing(val section: RegionMapSection) : MapSelection
}

/** Which canvas the map is drawing, and why. */
data class MapCanvasSelection(
    val region: RegionId,
    /**
     * True while the canvas follows the player's own region. An automatic choice
     * must not silently become a permanent user override, or entering Kanto (or
     * switching to another game) would leave the wrong canvas showing.
     */
    val followsLiveRegion: Boolean,
)

/** How the location header and environment badge should read. */
sealed interface MapHeaderState {
    /** No ROM, or no location read yet. */
    data class NoLiveLocation(val trust: RuntimeRomTrust) : MapHeaderState

    /** A raw read exists but cannot be turned into a trustworthy section. */
    data class Unavailable(
        val location: PlayerLocation,
        val reason: LocationUnavailableReason?,
        val mayReadLiveMemory: Boolean,
    ) : MapHeaderState

    /** An authoritative live location. */
    data class Live(
        val section: RegionMapSection,
        val location: PlayerLocation,
    ) : MapHeaderState {
        val isIndoors: Boolean get() = location.isIndoors
    }
}

/**
 * Presentation decisions for the Map screen, derived from view-model state.
 *
 * This is real production logic rather than a test double: [MapScreenView] consumes
 * these results to drive its views, and the tests exercise this same object, so the
 * two cannot drift apart.
 */
object MapScreenPresenter {

    /**
     * Resolve what the header should show.
     *
     * A live section is only authoritative when a valid read produced it. Otherwise
     * the screen must say why it cannot name the location.
     */
    fun headerState(
        location: PlayerLocation?,
        section: RegionMapSection?,
        trust: RuntimeRomTrust,
        reason: LocationUnavailableReason?,
    ): MapHeaderState = when {
        location == null || !location.isValid -> MapHeaderState.NoLiveLocation(trust)
        section == null -> MapHeaderState.Unavailable(location, reason, trust.mayReadLiveMemory)
        else -> MapHeaderState.Live(section, location)
    }

    /**
     * The canvas to draw, given the live region and the user's explicit overrides.
     *
     * [browseOverride] is non-null only after the user taps a region tab. While it
     * is null the canvas tracks the player's own region, so a later Johto -> Kanto
     * move (or a different game's region) is followed automatically instead of
     * being pinned to whichever region happened to be current first.
     */
    fun canvasSelection(
        strategy: LocationStrategy,
        browseOverride: RegionId?,
        liveSection: RegionMapSection?,
        current: MapCanvasSelection,
    ): MapCanvasSelection {
        // A browsing override is honoured only when the strategy can actually draw that region.
        // An override the strategy has no canvas for would leave the screen rendering an empty grid
        // with no section to tap, which is a dead end the user cannot back out of: Sinjoh and Alola
        // are region ids the H&S table produces and DualDex draws nothing for.
        if (browseOverride != null && canvasRegions(strategy).contains(browseOverride)) {
            return MapCanvasSelection(browseOverride, followsLiveRegion = false)
        }

        val liveRegion = liveSection?.region
        val usable = liveRegion != null &&
            liveRegion.hasCanvas &&
            liveSection.presentable &&
            MapScreenPresenter.canvasRegions(strategy).contains(liveRegion)

        if (usable && liveRegion != null) {
            return MapCanvasSelection(liveRegion, followsLiveRegion = true)
        }

        // Nothing live to follow: keep drawing whatever canvas is already up, but
        // fall back to a region this strategy can actually render.
        val fallback = current.region.takeIf { canvasRegions(strategy).contains(it) }
            ?: defaultRegionFor(strategy)
        return MapCanvasSelection(fallback, followsLiveRegion = true)
    }

    /**
     * Selection state after a live location change.
     *
     * A live selection follows every change; a browsing selection is preserved; an
     * empty selection becomes live as soon as a section is available.
     */
    fun onLiveLocation(
        current: MapSelection,
        section: RegionMapSection?,
    ): MapSelection = when {
        current is MapSelection.Browsing -> current
        section == null -> MapSelection.None
        else -> MapSelection.Live(section)
    }

    /**
     * Selection state after the live location is invalidated (unreadable location,
     * trust loss, ROM unload or switch).
     *
     * The live selection and its detail content are dropped. A deliberate browsing
     * selection is kept, because it is not live data and erasing it would throw away
     * a view the user chose.
     */
    fun onLiveInvalidated(current: MapSelection): MapSelection =
        if (current is MapSelection.Browsing) current else MapSelection.None

    /**
     * Selection state after the user deliberately picks a static section by tapping
     * the canvas.
     *
     * Only a real tile tap may reach this. Centering the viewport on the player is
     * *not* a browsing gesture, so [MapScreenView] must not route it here.
     */
    fun onBrowsed(section: RegionMapSection): MapSelection = MapSelection.Browsing(section)

    /**
     * The highlight the renderer should draw for [selection] on the current canvas,
     * or null when nothing may be highlighted.
     *
     * This is a separate drawing path from the live marker: `onDraw` draws
     * `selectedSection` unconditionally, so a selection left over from another
     * canvas would be highlighted at its old coordinates. A selection is only
     * drawable when the active strategy's canvas for the drawn region contains that
     * exact identity with presentable geometry.
     */
    fun drawableHighlight(
        selection: MapSelection,
        strategy: LocationStrategy,
        canvasRegion: RegionId,
    ): RegionMapSection? {
        val section = when (selection) {
            is MapSelection.Live -> selection.section
            is MapSelection.Browsing -> selection.section
            MapSelection.None -> return null
        }
        return section.takeIf {
            isDrawableOn(it, strategy, canvasRegion)
        }
    }

    /** True when [section] can be drawn on this strategy's canvas for [region]. */
    fun isDrawableOn(
        section: RegionMapSection,
        strategy: LocationStrategy,
        canvasRegion: RegionId,
    ): Boolean {
        if (!section.presentable) return false
        if (section.region != canvasRegion) return false
        if (section.gridX < 0 || section.gridY < 0) return false
        if (section.width < 1 || section.height < 1) return false
        return sectionsFor(strategy, canvasRegion).any { it.id == section.id }
    }

    /**
     * Reconcile a selection with the canvas that is now being drawn.
     *
     * Called on every canvas or strategy change, before any live emission, because a
     * region tab or a game switch must not leave stale detail content or an old
     * highlight waiting for the next location update.
     *
     *  * a selection the new canvas cannot draw is dropped, so the header/kind
     *    indicator and the highlight are cleared immediately;
     *  * a browsing selection that the new canvas *does* provide is re-resolved to
     *    the new canvas's own section, so its identity survives without its
     *    coordinates being reused across a different rendering;
     *  * a live selection is left for [onLiveInvalidated] to clear.
     */
    fun reconcileSelection(
        selection: MapSelection,
        strategy: LocationStrategy,
        canvasRegion: RegionId,
    ): MapSelection = when (selection) {
        MapSelection.None -> MapSelection.None
        is MapSelection.Live ->
            if (isDrawableOn(selection.section, strategy, canvasRegion)) {
                selection
            } else {
                MapSelection.None
            }
        is MapSelection.Browsing -> {
            val resolved = sectionsFor(strategy, canvasRegion)
                .firstOrNull { it.id == selection.section.id }
            if (resolved != null) MapSelection.Browsing(resolved) else MapSelection.None
        }
    }

    /** True when the detail sheet's content describes the player's own position. */
    fun isLive(selection: MapSelection): Boolean = selection is MapSelection.Live

    /**
     * The section a canvas tap should report as a deliberate browsing selection.
     *
     * [RegionMapView] reports every `onSectionSelected` through this gate, which is
     * how the event contract stays testable without an Android view: the renderer and
     * the tests call the same function, so a change to what counts as a browsing
     * gesture is caught by both.
     *
     * A tap that found no section reports nothing.
     */
    fun sectionReportedByTap(hit: RegionMapSection?): RegionMapSection? = hit

    /**
     * The section [step] places from [current] in reading order, wrapping: how a controller or
     * TalkBack user browses the canvas that touch users tap. Starts at either end with no selection.
     */
    fun adjacentSection(sections: List<RegionMapSection>, current: RegionMapSection?, step: Int): RegionMapSection? {
        if (sections.isEmpty()) return null
        val ordered = sections.sortedWith(compareBy({ it.gridY }, { it.gridX }, { it.id }))
        val index = ordered.indexOfFirst { it.id == current?.id }
        return if (index < 0) (if (step > 0) ordered.first() else ordered.last())
        else ordered[Math.floorMod(index + step, ordered.size)]
    }

    /**
     * Centering the viewport on the player is a viewport gesture, **not** a browsing
     * gesture, so it reports no section at all.
     *
     * Reporting one would make the screen classify the player's own position as a
     * static browsing selection, which then survives the player moving away and
     * survives invalidation. This is enforced structurally by
     * `MapScreenPresentationTest.centerOnPlayerReportsNoSelection`, which reads the
     * compiled renderer and fails if centering ever reaches the browsing callback
     * again. That test is the reason [MapScreenPresenter.sectionReportedByTap] exists
     * for taps and nothing equivalent exists here.
     */
    const val CENTERING_REPORTS_NO_SELECTION: Boolean = true

    /** Regions this strategy can actually draw. */
    fun canvasRegions(strategy: LocationStrategy): Set<RegionId> =
        RegionId.entries.filter { region ->
            region.hasCanvas &&
                RegionMapDatabase.getSectionsForStrategy(strategy, region).isNotEmpty()
        }.toSet()

    /**
     * The canvas a strategy should open on when there is no live location yet.
     *
     * This replaces the legacy `gameId`/profile-name heuristics with the typed
     * strategy, and never falls through to Johto for an unknown game.
     */
    fun defaultRegionFor(strategy: LocationStrategy): RegionId = when (strategy) {
        LocationStrategy.HEART_AND_SOUL_205 -> RegionId.JOHTO
        LocationStrategy.EMERALD -> RegionId.HOENN
        LocationStrategy.FIRERED -> RegionId.KANTO
        LocationStrategy.UNBOUND, LocationStrategy.UNVERIFIED -> RegionId.JOHTO
    }

    /**
     * Canvas sections for a strategy and region.
     *
     * Thin delegation so the screen has exactly one place to ask, and the tests can
     * assert what the screen will draw without rebuilding the view.
     */
    fun sectionsFor(strategy: LocationStrategy, region: RegionId): List<RegionMapSection> =
        RegionMapDatabase.getSectionsForStrategy(strategy, region)

    /**
     * The section that may carry a live player marker, or null when none may.
     *
     * This is the single marker gate, consumed by the view itself: a marker needs a
     * valid read, a section the active canvas actually draws, a region matching the
     * canvas being drawn, and a real canvas anchor. Browsing a Kanto canvas can
     * therefore never draw the player's Johto position over it, and a section DualDex
     * cannot place (Sinjoh, Alola, a dynamic area) never gets one at all.
     *
     * [resolved] must be the resolution of [playerLocation] itself under [strategy]. That is
     * re-derived here rather than trusted, because the two reach this gate as independent
     * parameters: a browsed section handed in beside the player's real location satisfied every
     * other condition, so a map the player was not standing on could receive the position marker.
     * A `null` [resolved] still fails closed, and a resolver that refuses the pair yields no marker.
     */
    fun markerSection(
        resolved: RegionMapSection?,
        playerLocation: PlayerLocation?,
        strategy: LocationStrategy,
        canvasRegion: RegionId,
    ): RegionMapSection? {
        if (playerLocation?.isValid != true) return null
        val section = resolved ?: return null
        if (!section.presentable) return null
        if (section.region != canvasRegion) return null
        if (section.gridX < 0 || section.gridY < 0) return null
        if (section.width < 1 || section.height < 1) return null

        // The supplied section has to be what the active strategy resolves this exact raw read to.
        val authoritative = RegionMapDatabase.resolveLocationDetailed(strategy, playerLocation)
        if (authoritative.section?.id != section.id) return null

        return section
    }
}

/**
 * The Map screen's state machine.
 *
 * Every screen event updates this object, and the view renders whatever it holds.
 * It exists because copying the event orchestration into a test harness had already
 * diverged from `MapScreenView` at exactly the branch that mattered: the real tile
 * handler installed a browsing override only when the tapped section's region
 * differed from the displayed one, so an ordinary tap on a visible tile left the
 * override null and the selection was later discarded when the canvas followed a
 * live region change. The harness set the override unconditionally, so it passed.
 *
 * With the transitions here, the view and the tests drive the same entrypoints, so
 * there is no second copy to drift. [onEvent] is how the view learns that it must
 * repaint the canvas, the highlight and the detail sheet together.
 */
class MapScreenState(
    strategy: LocationStrategy,
    private val onEvent: (MapScreenState) -> Unit,
) {
    var strategy: LocationStrategy = strategy
        private set

    var browseOverride: RegionId? = null
        private set

    var canvas: MapCanvasSelection = MapCanvasSelection(
        region = MapScreenPresenter.defaultRegionFor(strategy),
        followsLiveRegion = true,
    )
        private set

    var selection: MapSelection = MapSelection.None
        private set

    /** The section the canvas should highlight, or null when none may be drawn. */
    var highlight: RegionMapSection? = null
        private set

    /**
     * Recompute selection, canvas and highlight from the live inputs.
     *
     * [liveSection] is the resolved live location and [hasLiveLocation] says whether
     * a valid read produced it; together they decide whether a browsing selection may
     * be retained.
     */
    fun render(liveSection: RegionMapSection?, hasLiveLocation: Boolean) {
        canvas = MapScreenPresenter.canvasSelection(
            strategy = strategy,
            browseOverride = browseOverride,
            liveSection = liveSection,
            current = canvas,
        )

        selection = if (hasLiveLocation) {
            MapScreenPresenter.onLiveLocation(selection, liveSection)
        } else {
            MapScreenPresenter.onLiveInvalidated(selection)
        }

        publish()
    }

    /**
     * A deliberate tap on a map tile.
     *
     * A valid tap always establishes browsing on that tile's own canvas, so the
     * selection is never discarded merely because the canvas happened to be
     * following the live region at the time.
     */
    fun onTileTapped(section: RegionMapSection, liveSection: RegionMapSection?, hasLiveLocation: Boolean) {
        val region = section.region
        if (region != null && region.hasCanvas) {
            browseOverride = region
        }
        selection = MapScreenPresenter.onBrowsed(section)
        recomputeCanvasOnly(liveSection, hasLiveLocation)
        publish()
    }

    /**
     * The user chose a region canvas explicitly, which clears the detail sheet: the
     * new canvas is a browsing choice, not a claim about where the player is.
     *
     * Only a region the active strategy can draw becomes the browsing override. Sinjoh and Alola
     * are real H&S regions with no DualDex canvas, so accepting one would pin the screen to an
     * empty grid; the canvas keeps following the live region instead.
     */
    fun onRegionSelected(region: RegionId, liveSection: RegionMapSection?, hasLiveLocation: Boolean) {
        val drawable = MapScreenPresenter.canvasRegions(strategy).contains(region)
        browseOverride = region.takeIf { drawable }
        selection = MapSelection.None
        recomputeCanvasOnly(liveSection, hasLiveLocation)
        publish()
    }

    /**
     * A different game's map table became active.
     *
     * The previous browsing region belonged to the old game's canvas, so the
     * override is dropped; the retained selection is revalidated against the new
     * canvas by [render].
     */
    fun onStrategyChanged(newStrategy: LocationStrategy, liveSection: RegionMapSection?, hasLiveLocation: Boolean) {
        strategy = newStrategy
        browseOverride = null
        render(liveSection, hasLiveLocation)
    }

    private fun recomputeCanvasOnly(liveSection: RegionMapSection?, hasLiveLocation: Boolean) {
        canvas = MapScreenPresenter.canvasSelection(
            strategy = strategy,
            browseOverride = browseOverride,
            liveSection = liveSection,
            current = canvas,
        )
    }

    /**
     * Reconcile, then publish the highlight.
     *
     * [hasLiveLocation] is false only when there is no valid live read; a browsing
     * selection is still reconciled and kept in that case, so a deliberate choice
     * survives an unreadable read.
     */
    private fun publish() {
        selection = MapScreenPresenter.reconcileSelection(selection, strategy, canvas.region)
        highlight = MapScreenPresenter.drawableHighlight(
            selection = selection,
            strategy = strategy,
            canvasRegion = canvas.region,
        )
        onEvent(this)
    }
}
