package com.dualdex.adaptive

import kotlin.math.roundToInt

/** Root-relative pixels. Right and bottom edges are exclusive. */
data class RectPx(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = (right.toLong() - left).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    val height get() = (bottom.toLong() - top).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    val area get() = width.toLong() * height
    val isEmpty get() = width == 0 || height == 0

    val isOrdered get() = left <= right && top <= bottom

    fun contains(other: RectPx) = isOrdered && other.isOrdered &&
        left <= other.left && top <= other.top &&
        right >= other.right && bottom >= other.bottom

    fun intersects(other: RectPx) = intersectionArea(other) > 0

    fun intersectionArea(other: RectPx) = RectPx(
        maxOf(left, other.left), maxOf(top, other.top),
        minOf(right, other.right), minOf(bottom, other.bottom)
    ).area

    /** Collapse inverted or exhausted spans at their leading edge. */
    fun clippedTo(bounds: RectPx): RectPx {
        val maxX = maxOf(bounds.left, bounds.right)
        val maxY = maxOf(bounds.top, bounds.bottom)
        val l = left.coerceIn(bounds.left, maxX)
        val t = top.coerceIn(bounds.top, maxY)
        return RectPx(l, t, right.coerceIn(l, maxX), bottom.coerceIn(t, maxY))
    }
}

data class InsetsPx(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0) {
    fun inset(rect: RectPx): RectPx {
        val x = rect.left + left.coerceIn(0, rect.width)
        val y = rect.top + top.coerceIn(0, rect.height)
        return RectPx(
            x, y, maxOf(x, rect.right - right.coerceIn(0, rect.width)),
            maxOf(y, rect.bottom - bottom.coerceIn(0, rect.height))
        )
    }

    companion object {
        val ZERO = InsetsPx()
    }
}

/** Monitor role is resolved by display selection before layout (SD-1). */
enum class ExternalMonitorRole {
    COMPANION, GAME;

    fun toggled() = if (this == COMPANION) GAME else COMPANION
}

sealed interface DisplayTopology {
    object SingleWindow : DisplayTopology
    /** [isBuiltInDisplay]: a handheld's own second panel (AYN Thor), not a removable monitor. */
    data class ExternalCompanionDisplay(val displayId: Int, val isBuiltInDisplay: Boolean = false) : DisplayTopology
}

enum class SizeBucketV2 { COMPACT, MEDIUM, EXPANDED, LARGE, XLARGE }
enum class FoldOrientation { VERTICAL, HORIZONTAL }
enum class FoldState { FLAT, HALF_OPENED }

data class FoldSnapshot(
    val boundsInRoot: RectPx,
    val orientation: FoldOrientation,
    val state: FoldState,
    val isSeparating: Boolean = false,
    val isOccluding: Boolean = false
)

/** Insets are absolute margins from the window. Only companion content consumes IME insets. */
data class WindowGeometrySnapshot(
    val windowBoundsPx: RectPx,
    val density: Float,
    val renderSafeInsets: InsetsPx = InsetsPx.ZERO,
    val touchSafeInsets: InsetsPx = renderSafeInsets,
    val imeInsets: InsetsPx = InsetsPx.ZERO,
    val fold: FoldSnapshot? = null
) {
    private val effectiveDensity = density.takeIf { it.isFinite() && it > 0f } ?: 1f

    fun dpToPx(dp: Int) = (dp * effectiveDensity).roundToInt()
    fun pxToDp(px: Int) = px / effectiveDensity

    val renderSafeRect get() = renderSafeInsets.inset(windowBoundsPx)
    val touchSafeRect get() = touchSafeInsets.inset(windowBoundsPx).clippedTo(renderSafeRect)
    val widthBucket get() = bucket(windowBoundsPx.width)
    val heightBucket get() = bucket(windowBoundsPx.height)

    private fun bucket(px: Int): SizeBucketV2 {
        val dp = pxToDp(px)
        return when {
            dp < 600f -> SizeBucketV2.COMPACT
            dp < 840f -> SizeBucketV2.MEDIUM
            dp < 1200f -> SizeBucketV2.EXPANDED
            dp < 1600f -> SizeBucketV2.LARGE
            else -> SizeBucketV2.XLARGE
        }
    }
}

enum class LastInputSource { NONE, TOUCH, GAMEPAD }
enum class TouchControlsPreference { AUTO_LAST_INPUT, ALWAYS, CONTROLLER_ONLY, HYBRID_UTILITY_ONLY }

data class TouchControlsState(
    val preference: TouchControlsPreference = TouchControlsPreference.AUTO_LAST_INPUT,
    val lastInput: LastInputSource = LastInputSource.NONE,
    val hasPhysicalGamepad: Boolean = false
) {
    val isOverlayVisible get() = when (preference) {
        TouchControlsPreference.AUTO_LAST_INPUT -> when (lastInput) {
            LastInputSource.TOUCH -> true
            LastInputSource.NONE, LastInputSource.GAMEPAD -> !hasPhysicalGamepad
        }
        TouchControlsPreference.CONTROLLER_ONLY -> false
        else -> true // Hybrid renders just the utility targets in the same bounds.
    }

    /** Only a deliberate preference change can reclaim deck space. */
    val reservesPortraitDeckSpace get() = preference != TouchControlsPreference.CONTROLLER_ONLY
}

enum class CoreKind { GBA, GB_GBC, NDS, STANDALONE_COMPANION }

/** NDS can supply a composite aspect until its dual-viewport composer lands. */
data class CorePresentationSpec(
    val kind: CoreKind,
    val displayAspect: Float,
    val statusBarHeightDp: Int = 0
) {
    init {
        require(kind == CoreKind.STANDALONE_COMPANION || (displayAspect.isFinite() && displayAspect > 0))
        require(statusBarHeightDp >= 0)
    }

    companion object {
        fun GBA(statusBarEnabled: Boolean = false) =
            CorePresentationSpec(CoreKind.GBA, 1.5f, if (statusBarEnabled) 20 else 0)

        fun GB_GBC(statusBarEnabled: Boolean = false) =
            CorePresentationSpec(CoreKind.GB_GBC, 10f / 9f, if (statusBarEnabled) 20 else 0)

        val STANDALONE_COMPANION = CorePresentationSpec(CoreKind.STANDALONE_COMPANION, 0f)
    }
}

enum class UserLayoutOverride { AUTO, GAME_FULLSCREEN, DOCKED_SPLIT, CREASE_EQUAL_SPLIT, CLAMSHELL_TABLETOP }

data class AdaptiveLayoutInput(
    val geometry: WindowGeometrySnapshot,
    val topology: DisplayTopology = DisplayTopology.SingleWindow,
    val touch: TouchControlsState = TouchControlsState(),
    val core: CorePresentationSpec = CorePresentationSpec.GBA(),
    val layoutOverride: UserLayoutOverride = UserLayoutOverride.AUTO,
    val autoPauseOnModalFullSheet: Boolean = true,
    val isModalSheetOpen: Boolean = false
)

enum class CompanionHostMode {
    EXTERNAL_PRESENTATION, DOCKED_RIGHT, DOCKED_BOTTOM, MODAL_SIDE_SHEET, MODAL_FULL_SHEET
}
enum class GlanceHudMode { NONE, FLOATING_PEEK_PILL, COMPACT_STRIP_1ROW, TACTICAL_HUD_2ROW }
enum class TouchControlsLayout {
    HIDDEN, PORTRAIT_DECK, LANDSCAPE_PILLARBOX, TABLETOP_SPLIT_DECK, CORNER_ANCHORED_BOUNDED
}
enum class OrientationPolicy { LOCK_LANDSCAPE, UNLOCKED_USER }
enum class ChromeDensity { STANDARD, COMPACT }

/** Modal bounds describe the open target even while closed. Touch bounds anchor outer clusters. */
data class ResolvedAdaptiveLayout(
    val gamePaneRect: RectPx?,
    val videoViewportRect: RectPx?,
    val companionHostMode: CompanionHostMode,
    val companionPaneRect: RectPx?,
    val glanceHudMode: GlanceHudMode,
    val glanceHudRect: RectPx?,
    val touchControlsLayout: TouchControlsLayout,
    val touchControlsRect: RectPx?,
    val orientationLock: OrientationPolicy,
    val chromeDensity: ChromeDensity,
    val modalSheetObscuresOverHalfGame: Boolean,
    val shouldPauseWhenSheetOpen: Boolean,
    val shouldAutoPauseEmulation: Boolean
)
