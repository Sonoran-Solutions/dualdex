package com.dualdex.adaptive

import com.dualdex.adaptive.CompanionHostMode.*
import com.dualdex.adaptive.GlanceHudMode.*
import com.dualdex.adaptive.TouchControlsLayout.*
import com.dualdex.adaptive.UserLayoutOverride.*
import kotlin.math.roundToInt

/** Allocate panes in pixels, rounding dp thresholds once and giving spare pixels to the trailing pane. */
object DisplayLayoutPolicy {
    const val MIN_COMPANION_RAIL_WIDTH_DP = 320
    const val MIN_DOCKED_BOTTOM_HEIGHT_DP = 340
    const val DIVIDER_DP = 2
    const val CLAMSHELL_MIN_SAFE_HEIGHT_DP = 540
    const val HUD_1ROW_MIN_DP = 72
    const val HUD_2ROW_MIN_DP = 180
    const val CHROME_COMPACT_MAX_WIDTH_DP = 420
    const val CHROME_COMPACT_MAX_HEIGHT_DP = 440
    const val TABLETOP_COLUMN_MAX_DP = 180
    private const val TABLETOP_COLUMN_FRACTION = 0.3f

    /** SD-1: the monitor role applies only to removable displays. */
    fun resolveTopology(
        companionDisplayId: Int?,
        isBuiltInSecondaryDisplay: Boolean,
        externalMonitorRole: ExternalMonitorRole
    ): DisplayTopology = when {
        companionDisplayId == null -> DisplayTopology.SingleWindow
        isBuiltInSecondaryDisplay || externalMonitorRole == ExternalMonitorRole.COMPANION ->
            DisplayTopology.ExternalCompanionDisplay(companionDisplayId, isBuiltInDisplay = isBuiltInSecondaryDisplay)
        else -> DisplayTopology.SingleWindow
    }

    fun resolve(input: AdaptiveLayoutInput): ResolvedAdaptiveLayout = Solver(input).resolve()

    /**
     * The glance HUD's band between the two control columns of a tabletop [deck]. The touch engine
     * calls this too, so the columns it fills are exactly the ones left free here.
     */
    internal fun tabletopHudRect(deck: RectPx, maxColumnPx: Int): RectPx {
        val column = minOf(maxColumnPx, (deck.width * TABLETOP_COLUMN_FRACTION).roundToInt())
        return deck.copy(left = deck.left + column, right = deck.right - column)
    }

    /**
     * Preset feasibility shares [Solver]'s hinge/rail math, so the picker can only offer a preset
     * that [resolve] actually honours in the same window, core and touch state.
     */
    internal fun isDockedSplitFeasible(
        geometry: WindowGeometrySnapshot,
        core: CorePresentationSpec = CorePresentationSpec.GBA(),
        touch: TouchControlsState = TouchControlsState()
    ) = honours(geometry, core, touch, DOCKED_SPLIT)

    internal fun isCreaseEqualSplitFeasible(
        geometry: WindowGeometrySnapshot,
        core: CorePresentationSpec = CorePresentationSpec.GBA(),
        touch: TouchControlsState = TouchControlsState()
    ) = honours(geometry, core, touch, CREASE_EQUAL_SPLIT)

    internal fun isClamshellTabletopFeasible(
        geometry: WindowGeometrySnapshot,
        core: CorePresentationSpec = CorePresentationSpec.GBA(),
        touch: TouchControlsState = TouchControlsState()
    ) = honours(geometry, core, touch, CLAMSHELL_TABLETOP)

    private fun honours(
        geometry: WindowGeometrySnapshot,
        core: CorePresentationSpec,
        touch: TouchControlsState,
        preset: UserLayoutOverride
    ) = Solver(AdaptiveLayoutInput(geometry, touch = touch, core = core, layoutOverride = preset)).honoursPreset()

    private class Solver(val input: AdaptiveLayoutInput) {
        private val window = input.geometry
        private val safe = window.renderSafeRect
        private val controls = window.touchSafeRect
        private val aspect = input.core.displayAspect
        private val bar = px(input.core.statusBarHeightDp)
        private val preset = input.layoutOverride
        private val landscape = safe.width >= safe.height
        private val divider = px(DIVIDER_DP)
        private val wide = safe.width >= px(600)
        private val controller = !input.touch.reservesPortraitDeckSpace

        private fun px(dp: Int) = window.dpToPx(dp)

        fun resolve(): ResolvedAdaptiveLayout {
            if (input.core.kind == CoreKind.STANDALONE_COMPANION) {
                return layout(null, DOCKED_BOTTOM, safe)
            }
            if (input.topology is DisplayTopology.ExternalCompanionDisplay) {
                return fullscreen(external = true)
            }

            physicalFold()?.let { fold ->
                return when (fold.orientation) {
                    FoldOrientation.HORIZONTAL -> tabletop(fold.boundsInRoot)
                    FoldOrientation.VERTICAL -> book(fold.boundsInRoot)
                }
            }
            if (preset == CLAMSHELL_TABLETOP) clamshellHinge()?.let { return tabletop(it) }
            if (preset == CREASE_EQUAL_SPLIT) creaseHinge()?.let { return book(it) }
            if (preset == GAME_FULLSCREEN) return fullscreen()
            railHinge()?.let { return book(it) }
            return if (landscape) fullscreen() else portrait()
        }

        /** Whether [resolve] produces the layout [preset] asks for rather than falling back. */
        fun honoursPreset(): Boolean {
            if (input.core.kind == CoreKind.STANDALONE_COMPANION ||
                input.topology is DisplayTopology.ExternalCompanionDisplay) return false
            physicalFold()?.let { fold ->
                return (preset == CLAMSHELL_TABLETOP && fold.orientation == FoldOrientation.HORIZONTAL) ||
                    (preset == CREASE_EQUAL_SPLIT && fold.orientation == FoldOrientation.VERTICAL)
            }
            return when (preset) {
                CLAMSHELL_TABLETOP -> clamshellHinge() != null
                CREASE_EQUAL_SPLIT -> creaseHinge() != null
                DOCKED_SPLIT -> railHinge() != null || (!landscape && portraitDocksBottom(portraitLower(portraitGame())))
                AUTO, GAME_FULLSCREEN -> true
            }
        }

        /** Only a physical gap can supersede an explicit preset. */
        private fun physicalFold(): FoldSnapshot? {
            val fold = window.fold ?: return null
            if (!fold.isOccluding && !(preset == AUTO && (fold.state == FoldState.HALF_OPENED || fold.isSeparating))) {
                return null
            }
            val fits = when (fold.orientation) {
                FoldOrientation.HORIZONTAL -> tabletopFits(fold.boundsInRoot)
                FoldOrientation.VERTICAL -> bookFits(fold.boundsInRoot)
            }
            return fold.takeIf { fits }
        }

        /** A fitting horizontal fold wins; otherwise a synthetic midpoint hinge needs the full clamshell height. */
        private fun clamshellHinge(): RectPx? {
            window.fold?.takeIf { it.orientation == FoldOrientation.HORIZONTAL }?.boundsInRoot
                ?.takeIf(::tabletopFits)?.let { return it }
            if (safe.height < px(CLAMSHELL_MIN_SAFE_HEIGHT_DP)) return null
            val y = safe.top + (safe.height - divider) / 2
            return RectPx(safe.left, y, safe.right, y + divider)
        }

        private fun creaseHinge(): RectPx? {
            val x = safe.left + (safe.width - divider) / 2
            val crease = window.fold?.takeIf { it.orientation == FoldOrientation.VERTICAL }?.boundsInRoot
                ?.takeIf(::bookFits) ?: RectPx(x, safe.top, x + divider, safe.bottom)
            return crease.takeIf(::bookFits)
        }

        /** The divider left of a docked right rail, opted into or automatic on roomy landscape windows. */
        private fun railHinge(): RectPx? {
            val railThreshold = if (landscape) px(780) else px(420) + divider + px(MIN_COMPANION_RAIL_WIDTH_DP)
            val optInRail = preset == DOCKED_SPLIT && safe.width >= railThreshold
            if (!optInRail && !(landscape && safe.width >= px(840) && safe.height >= px(500))) return null
            val desired = when {
                !landscape || safe.width < px(900) -> MIN_COMPANION_RAIL_WIDTH_DP
                safe.width < px(1220) -> 340
                safe.width < px(1440) -> 380
                else -> 440
            }
            val rail = minOf(px(desired), safe.width - divider - px(420))
            if (rail < px(MIN_COMPANION_RAIL_WIDTH_DP)) return null
            val x = safe.right - rail
            return RectPx(x - divider, safe.top, x, safe.bottom)
        }

        private fun portraitGame(): RectPx {
            val videoHeight = (safe.width / aspect).roundToInt()
            val height = minOf(videoHeight, (safe.height - bar).coerceAtLeast(0)) + minOf(bar, safe.height)
            return safe.copy(bottom = safe.top + height)
        }

        private fun portraitLower(game: RectPx) = safe.copy(top = game.bottom)

        // SD-2 permits the shorter 312–332 dp near-square controller pane.
        private fun portraitDocksBottom(lower: RectPx) = (controller && lower.height >= px(300)) ||
            (preset == DOCKED_SPLIT && lower.height >= px(MIN_DOCKED_BOTTOM_HEIGHT_DP)) ||
            (wide && lower.height >= px(480))

        private fun tabletopFits(hinge: RectPx) = hinge.isOrdered &&
            hinge.right > safe.left && hinge.left < safe.right &&
            hinge.top.toLong() - safe.top >= px(220) &&
            safe.bottom.toLong() - hinge.bottom >= px(if (input.touch.reservesPortraitDeckSpace) 220 else 300)

        private fun bookFits(hinge: RectPx) = hinge.isOrdered &&
            hinge.bottom > safe.top && hinge.top < safe.bottom &&
            hinge.left.toLong() - safe.left >= px(MIN_COMPANION_RAIL_WIDTH_DP) &&
            safe.right.toLong() - hinge.right >= px(MIN_COMPANION_RAIL_WIDTH_DP)

        private fun book(hinge: RectPx) = layout(
            safe.copy(right = hinge.left), DOCKED_RIGHT, safe.copy(left = hinge.right)
        )

        private fun tabletop(hinge: RectPx): ResolvedAdaptiveLayout {
            val game = safe.copy(bottom = hinge.top)
            val lower = safe.copy(top = hinge.bottom)
            if (!input.touch.reservesPortraitDeckSpace) return layout(game, DOCKED_BOTTOM, lower)

            val deck = controls.clippedTo(lower)
            val center = tabletopHudRect(deck, px(TABLETOP_COLUMN_MAX_DP))
            return layout(
                game, MODAL_FULL_SHEET, safe, hudMode(center.height), center,
                TABLETOP_SPLIT_DECK, deck
            )
        }

        private fun fullscreen(external: Boolean = false): ResolvedAdaptiveLayout {
            if (external) return layout(safe, EXTERNAL_PRESENTATION, null)

            val side = landscape && safe.width >= px(600)
            val width = when {
                safe.width < px(800) -> px(340)
                safe.width < px(900) -> px(360)
                else -> px(380)
            }
            val sheet = if (side) safe.copy(left = safe.right - width) else safe
            return layout(
                safe, if (side) MODAL_SIDE_SHEET else MODAL_FULL_SHEET, sheet,
                FLOATING_PEEK_PILL, controls
            )
        }

        private fun portrait(): ResolvedAdaptiveLayout {
            val game = portraitGame()
            val lower = portraitLower(game)
            if (portraitDocksBottom(lower)) return layout(game, DOCKED_BOTTOM, lower)
            if (controller || lower.height < px(200)) return fullscreen()

            val deckHeight = when {
                wide -> 240
                lower.height >= px(480) -> 272
                lower.height >= px(400) -> 264
                lower.height >= px(360) -> 256
                else -> 236
            }
            // Absorb independent pixel rounding in the flexible deck at the 72 dp boundary.
            val middle = if (wide && lower.height >= px(220) + px(HUD_1ROW_MIN_DP)) {
                maxOf(px(HUD_1ROW_MIN_DP), lower.height - px(deckHeight))
            } else {
                lower.height - px(deckHeight)
            }
            val hud = hudMode(middle, portrait = true)
            val floating = hud == FLOATING_PEEK_PILL
            val deck = if (floating) lower else lower.copy(top = lower.top + middle)
            val band = if (floating) controls.clippedTo(game) else lower.copy(bottom = deck.top)
            return layout(
                game, MODAL_FULL_SHEET, safe, hud, band,
                if (wide) CORNER_ANCHORED_BOUNDED else PORTRAIT_DECK, controls.clippedTo(deck)
            )
        }

        private fun hudMode(height: Int, portrait: Boolean = false) = when {
            height < px(HUD_1ROW_MIN_DP) -> FLOATING_PEEK_PILL
            height < px(HUD_2ROW_MIN_DP) -> COMPACT_STRIP_1ROW
            // §3.3 / §5.4 extend the GB/C portrait single-row band through 188 dp.
            portrait && input.core.kind == CoreKind.GB_GBC && window.pxToDp(height).roundToInt() <= 188 -> COMPACT_STRIP_1ROW
            else -> TACTICAL_HUD_2ROW
        }

        private fun pill(bounds: RectPx, video: RectPx): RectPx {
            // Wide enough for "Party 6/6 · Route 101"; the HUD view centres its own wrap-content pill.
            val width = minOf(bounds.width, px(220))
            val left = bounds.left + (bounds.width - width) / 2
            val top = if (bar > 0) video.top.coerceIn(bounds.top, bounds.bottom) else bounds.top
            return RectPx(left, top, left + width, top + minOf(bounds.bottom - top, px(48)))
        }

        /** Center the status bar and video as one unit, with the bar above the video. */
        private fun fit(pane: RectPx): RectPx {
            val available = (pane.height - bar).coerceAtLeast(0)
            val width = minOf(pane.width, (available * aspect).roundToInt())
            val height = minOf(available, (pane.width / aspect).roundToInt())
            val left = pane.left + (pane.width - width) / 2
            val top = pane.bottom - available + (available - height) / 2
            return RectPx(left, top, left + width, top + height)
        }

        /** Visibility is applied only after all geometry has been chosen. */
        private fun layout(
            game: RectPx?,
            mode: CompanionHostMode,
            companion: RectPx?,
            hud: GlanceHudMode = NONE,
            hudRect: RectPx? = null,
            touch: TouchControlsLayout = CORNER_ANCHORED_BOUNDED,
            touchRect: RectPx = controls
        ): ResolvedAdaptiveLayout {
            val external = mode == EXTERNAL_PRESENTATION
            val modal = mode == MODAL_FULL_SHEET || mode == MODAL_SIDE_SHEET
            val video = game?.let(::fit)
            val covered = modal && video != null && companion != null &&
                companion.intersectionArea(video) * 2 > video.area
            val pause = covered && input.autoPauseOnModalFullSheet
            // A built-in handheld's own controls make AUTO touch redundant; only an explicit
            // preference shows the overlay there.
            val builtInHandheld = (input.topology as? DisplayTopology.ExternalCompanionDisplay)?.isBuiltInDisplay == true &&
                input.touch.preference == TouchControlsPreference.AUTO_LAST_INPUT
            val resolvedTouch = when {
                game == null || !input.touch.isOverlayVisible || builtInHandheld || touchRect.isEmpty -> HIDDEN
                game == safe && landscape && video != null &&
                    minOf(video.left - controls.left, controls.right - video.right) >= px(100) -> LANDSCAPE_PILLARBOX
                else -> touch
            }
            val spacious = companion != null && companion.width > px(CHROME_COMPACT_MAX_WIDTH_DP) &&
                companion.height >= px(CHROME_COMPACT_MAX_HEIGHT_DP)
            return ResolvedAdaptiveLayout(
                gamePaneRect = game,
                videoViewportRect = video,
                companionHostMode = mode,
                companionPaneRect = companion,
                glanceHudMode = hud,
                glanceHudRect = if (hud == FLOATING_PEEK_PILL && hudRect != null && video != null) {
                    pill(hudRect, video)
                } else hudRect,
                touchControlsLayout = resolvedTouch,
                touchControlsRect = if (resolvedTouch == HIDDEN) null else touchRect,
                orientationLock = if (external) OrientationPolicy.LOCK_LANDSCAPE else OrientationPolicy.UNLOCKED_USER,
                chromeDensity = if (external || (!modal && spacious)) ChromeDensity.STANDARD else ChromeDensity.COMPACT,
                modalSheetObscuresOverHalfGame = covered,
                shouldPauseWhenSheetOpen = pause,
                shouldAutoPauseEmulation = pause && input.isModalSheetOpen
            )
        }
    }
}
