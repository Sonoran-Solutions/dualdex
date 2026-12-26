package com.dualdex.emulator

import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.ResolvedAdaptiveLayout
import com.dualdex.system.SystemId
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** One of the two NDS screens. In the core's stacked frame, [TOP] is the upper half. */
enum class NdsScreen {
    TOP, BOTTOM;

    val other: NdsScreen get() = if (this == TOP) BOTTOM else TOP
}

/** What the player picks. The `DS_` modes are for two displays, the others for one. */
enum class NdsLayoutMode(val label: String) {
    /** Top screen on display 0, touch screen on display 1. */
    DS_TOP_BOTTOM_SPLIT("One screen per display"),
    /** Both screens on display 0, in the arrangement that fits it best; the companion keeps display 1. */
    DS_BOTH_TOP_COMPANION_BOTTOM("Both screens (automatic)"),
    /** One screen filling display 0; swapping flips to the other. */
    DS_SINGLE_FOCUS_FLIP("One screen, swap to flip"),
    PORTRAIT_STACKED("Stacked"),
    LANDSCAPE_SIDE_BY_SIDE("Side by side"),
    /** One large screen with the other beside it at half its size. */
    LANDSCAPE_HYBRID_FOCUS("One large, one small"),
    /** One screen on each side of a horizontal fold hinge. */
    FOLDABLE_CLAMSHELL("Around the fold")
}

/** Which display a surface is on: [PRIMARY] is display 0, [SECONDARY] is display 1. */
enum class NdsSurfaceRole { PRIMARY, SECONDARY }

data class NdsDisplayState(
    val mode: NdsLayoutMode = NdsLayoutMode.DS_BOTH_TOP_COMPANION_BOTTOM,
    val swapped: Boolean = false
)

/** Pixels from the surface's top-left corner; right and bottom are exclusive. */
data class NdsRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom
    fun overlapArea(other: NdsRect): Float =
        maxOf(0f, minOf(right, other.right) - maxOf(left, other.left)) *
            maxOf(0f, minOf(bottom, other.bottom) - maxOf(top, other.top))
}

enum class NdsArrangement(
    /** Width over height of the whole arrangement; null when it takes the display's own shape. */
    internal val aspect: Float?
) {
    SINGLE(4f / 3f),
    STACKED(2f / 3f),
    SIDE_BY_SIDE(8f / 3f),
    HYBRID(2f),
    CLAMSHELL(null)
}

/** [first] is the upper, left, large, or only screen, depending on [arrangement]. */
data class NdsView(val arrangement: NdsArrangement, val first: NdsScreen)

/** Where one screen is drawn. */
data class NdsPlacement(val screen: NdsScreen, val rect: NdsRect)

/** `RETRO_DEVICE_POINTER` axes, -0x7fff..0x7fff over the core's whole stacked frame. */
data class NdsPointer(val x: Int, val y: Int)

/**
 * Splits the core's stacked DS frame into its two screens and places them on a surface. Pure JVM:
 * the renderer draws what this returns, and touch input is mapped through the same placements.
 */
object NdsDualScreenLayout {
    const val SCREEN_WIDTH = 256
    const val SCREEN_HEIGHT = 192
    private const val MAX_SCALE = 4
    private const val SCREEN_ASPECT = 4f / 3f
    private const val POINTER_MAX = 0x7fff

    private val TOP_UV = NdsRect(0f, 0f, 1f, 0.5f)
    private val BOTTOM_UV = NdsRect(0f, 0.5f, 1f, 1f)

    /** The part of the frame texture that holds [screen], with v growing downwards. */
    fun uvFor(screen: NdsScreen): NdsRect = if (screen == NdsScreen.TOP) TOP_UV else BOTTOM_UV

    /** True for a frame of both screens stacked without a gap, at 1x to 4x. */
    fun isStackedFrame(width: Int, height: Int): Boolean =
        width % SCREEN_WIDTH == 0 && width / SCREEN_WIDTH in 1..MAX_SCALE &&
            height == width / SCREEN_WIDTH * SCREEN_HEIGHT * 2

    /**
     * What a surface shows, or null for nothing. [displayWidth] and [displayHeight] are those of the
     * display, never the surface: the surface is sized from the resulting aspect, so choosing from
     * it would feed back into itself. A split without a second surface shows both screens instead,
     * so the touch screen is always reachable.
     */
    fun viewFor(
        state: NdsDisplayState,
        role: NdsSurfaceRole,
        secondaryAttached: Boolean,
        displayWidth: Int,
        displayHeight: Int
    ): NdsView? {
        val first = if (state.swapped) NdsScreen.BOTTOM else NdsScreen.TOP
        val split = state.mode == NdsLayoutMode.DS_TOP_BOTTOM_SPLIT && secondaryAttached
        if (role == NdsSurfaceRole.SECONDARY) {
            return if (split) NdsView(NdsArrangement.SINGLE, first.other) else null
        }
        val arrangement = when (state.mode) {
            NdsLayoutMode.DS_TOP_BOTTOM_SPLIT ->
                if (split) NdsArrangement.SINGLE else bestForBoth(displayWidth, displayHeight)
            NdsLayoutMode.DS_BOTH_TOP_COMPANION_BOTTOM -> bestForBoth(displayWidth, displayHeight)
            NdsLayoutMode.DS_SINGLE_FOCUS_FLIP -> NdsArrangement.SINGLE
            NdsLayoutMode.PORTRAIT_STACKED -> NdsArrangement.STACKED
            NdsLayoutMode.LANDSCAPE_SIDE_BY_SIDE -> NdsArrangement.SIDE_BY_SIDE
            NdsLayoutMode.LANDSCAPE_HYBRID_FOCUS -> NdsArrangement.HYBRID
            NdsLayoutMode.FOLDABLE_CLAMSHELL -> NdsArrangement.CLAMSHELL
        }
        return NdsView(arrangement, first)
    }

    /** The modes worth offering: a split needs a second display, a clamshell a horizontal fold. */
    fun availableModes(hasSecondDisplay: Boolean, hasHorizontalFold: Boolean): List<NdsLayoutMode> =
        NdsLayoutMode.values().filter {
            when (it) {
                NdsLayoutMode.DS_TOP_BOTTOM_SPLIT -> hasSecondDisplay
                NdsLayoutMode.FOLDABLE_CLAMSHELL -> hasHorizontalFold && !hasSecondDisplay
                else -> true
            }
        }

    /** True when the second display shows a DS screen; for every other system or mode it is the companion's. */
    fun takesSecondDisplay(system: SystemId?, state: NdsDisplayState): Boolean =
        system == SystemId.NDS && state.mode == NdsLayoutMode.DS_TOP_BOTTOM_SPLIT

    /**
     * A horizontal [fold] in window pixels, moved into a [width] x [height] surface whose corner is at
     * ([left], [top]). Null when it does not cross that surface from side to side.
     */
    fun hingeInSurface(fold: NdsRect?, left: Int, top: Int, width: Int, height: Int): NdsRect? {
        if (fold == null) return null
        val moved = NdsRect(fold.left - left, fold.top - top, fold.right - left, fold.bottom - top)
        return moved.takeIf { it.top > 0f && it.bottom < height && it.left < width && it.right > 0f }
    }

    /** Whichever equal-size arrangement draws the screens larger. */
    private fun bestForBoth(width: Int, height: Int): NdsArrangement {
        val stacked = minOf(width / SCREEN_WIDTH.toFloat(), height / (2f * SCREEN_HEIGHT))
        val sideBySide = minOf(width / (2f * SCREEN_WIDTH), height / SCREEN_HEIGHT.toFloat())
        return if (sideBySide > stacked) NdsArrangement.SIDE_BY_SIDE else NdsArrangement.STACKED
    }

    /** Aspect the surface should be given to show [view] without bars. */
    fun aspectOf(view: NdsView, displayWidth: Int, displayHeight: Int): Float =
        view.arrangement.aspect
            ?: if (displayWidth > 0 && displayHeight > 0) displayWidth.toFloat() / displayHeight
            else NdsArrangement.STACKED.aspect!!

    /**
     * Screen rectangles of [view] on a [width] x [height] surface. Screens keep 4:3 and are centered
     * with bars unless [stretch]. [hinge] is the horizontal fold in surface pixels, kept clear by
     * [NdsArrangement.CLAMSHELL]; without a usable one the surface is split in half.
     * Set [integerScaleWidth] to one screen's framebuffer width for whole-pixel zoom on both
     * screens. This takes priority over stretch, with letterboxing if 1x does not fit.
     */
    fun placements(
        view: NdsView,
        width: Int,
        height: Int,
        hinge: NdsRect? = null,
        stretch: Boolean = false,
        integerScaleWidth: Int = 0
    ): List<NdsPlacement> {
        if (width <= 0 || height <= 0) return emptyList()
        val surface = NdsRect(0f, 0f, width.toFloat(), height.toFloat())
        fun place(area: NdsRect, aspect: Float, columns: Int = 1): NdsRect {
            if (integerScaleWidth <= 0) return if (stretch) area else fit(area, aspect)
            val baseWidth = integerScaleWidth * columns
            val baseHeight = (baseWidth / aspect).roundToInt()
            val scale = minOf(area.width.toInt() / baseWidth, area.height.toInt() / baseHeight)
            if (scale < 1) return fit(area, aspect)
            val w = baseWidth * scale
            val h = baseHeight * scale
            val left = floor(area.left + (area.width - w) / 2)
            val top = floor(area.top + (area.height - h) / 2)
            return NdsRect(left, top, left + w, top + h)
        }

        val second = view.first.other
        val aspect = view.arrangement.aspect
        if (aspect == null) {
            val fold = hinge?.takeIf { it.top > 0f && it.bottom >= it.top && it.bottom < surface.bottom }
            val middle = surface.bottom / 2
            val upper = surface.copy(bottom = fold?.top ?: middle)
            val lower = surface.copy(top = fold?.bottom ?: middle)
            return listOf(
                NdsPlacement(view.first, place(upper, SCREEN_ASPECT)),
                NdsPlacement(second, place(lower, SCREEN_ASPECT))
            )
        }
        // The smaller screen in the hybrid arrangement is one third of the total width.
        val columns = when (view.arrangement) {
            NdsArrangement.SIDE_BY_SIDE -> 2
            NdsArrangement.HYBRID -> 3
            else -> 1
        }
        val box = place(surface, aspect, columns)
        return when (view.arrangement) {
            NdsArrangement.STACKED -> listOf(
                NdsPlacement(view.first, box.part(0f, 0f, 1f, 0.5f)),
                NdsPlacement(second, box.part(0f, 0.5f, 1f, 1f))
            )
            NdsArrangement.SIDE_BY_SIDE -> listOf(
                NdsPlacement(view.first, box.part(0f, 0f, 0.5f, 1f)),
                NdsPlacement(second, box.part(0.5f, 0f, 1f, 1f))
            )
            NdsArrangement.HYBRID -> listOf(
                NdsPlacement(view.first, box.part(0f, 0f, 2f / 3f, 1f)),
                NdsPlacement(second, box.part(2f / 3f, 0.5f, 1f, 1f))
            )
            else -> listOf(NdsPlacement(view.first, box))
        }
    }

    /** The largest [aspect] rectangle centered in [area]. */
    private fun fit(area: NdsRect, aspect: Float): NdsRect {
        val w = minOf(area.width, area.height * aspect)
        val h = w / aspect
        val left = area.left + (area.width - w) / 2
        val top = area.top + (area.height - h) / 2
        return NdsRect(left, top, left + w, top + h)
    }

    private fun NdsRect.part(l: Float, t: Float, r: Float, b: Float) =
        NdsRect(left + width * l, top + height * t, left + width * r, top + height * b)

    /**
     * Maps a touch at surface pixel ([x], [y]) to the core's pointer. Null for a touch on the top
     * screen or a bar; with [clamp], those map to the nearest touch-screen edge instead, so a drag
     * that leaves the screen does not jump. Always null when the touch screen is not shown.
     *
     * The core reads the pointer against its whole frame, whose lower half is the touch screen, so
     * y spans only 0..0x7fff.
     */
    fun pointerFor(placements: List<NdsPlacement>, x: Float, y: Float, clamp: Boolean = false): NdsPointer? {
        val rect = placements.firstOrNull { it.screen == NdsScreen.BOTTOM }?.rect ?: return null
        if (rect.width <= 0f || rect.height <= 0f || x.isNaN() || y.isNaN()) return null
        if (!clamp && !rect.contains(x, y)) return null
        val u = ((x - rect.left) / rect.width).coerceIn(0f, 1f)
        val v = ((y - rect.top) / rect.height).coerceIn(0f, 1f)
        return NdsPointer(
            x = Math.round((u * 2f - 1f) * POINTER_MAX),
            y = Math.round(v * POINTER_MAX)
        )
    }

    /**
     * Where the DS control strip goes in window pixels, or null without a game pane: on the game,
     * clear of the glance HUD if [hudVisible] and of every control in [touch], whose coordinates are
     * relative to the layout's touch controls rectangle.
     */
    fun placeControlStrip(
        layout: ResolvedAdaptiveLayout,
        touch: TouchControlsGeometry,
        hudVisible: Boolean,
        windowWidth: Int,
        windowHeight: Int,
        safeInsets: InsetsPx,
        stripWidth: Int,
        stripHeight: Int
    ): NdsRect? {
        val pane = layout.gamePaneRect ?: return null
        val hud = layout.glanceHudRect?.takeIf { hudVisible }
            ?.let { NdsRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }
        val origin = layout.touchControlsRect
        fun inWindow(rects: List<FloatRect>) = if (origin == null) emptyList() else rects.map {
            NdsRect(origin.left + it.left, origin.top + it.top, origin.left + it.right, origin.top + it.bottom)
        }
        val utilities = inWindow(touch.utilities.map { it.hitRect })
        val gameplay = inWindow(listOfNotNull(touch.dpad?.bounds) + touch.buttons.map { it.hitRect })
        return placeControlStrip(
            windowWidth, windowHeight, safeInsets, pane, stripWidth, stripHeight,
            avoidRects = listOfNotNull(hud) + utilities + gameplay, priorityRects = listOfNotNull(hud) + utilities
        )
    }

    /**
     * Places a [stripWidth] x [stripHeight] strip inside the safe part of [gamePaneRect], or of the
     * window if the pane is too small for it. It takes the first position that touches none of
     * [avoidRects]: an edge or corner, else one against the sides of one or two of them, which finds
     * a free position whenever there is one. If there is none it covers as little as possible, first
     * of [priorityRects] (a subset of [avoidRects]), then of all.
     */
    fun placeControlStrip(
        windowWidth: Int,
        windowHeight: Int,
        safeInsets: InsetsPx,
        gamePaneRect: RectPx,
        stripWidth: Int,
        stripHeight: Int,
        avoidRects: List<NdsRect>,
        priorityRects: List<NdsRect> = emptyList()
    ): NdsRect {
        val safe = safeInsets.inset(RectPx(0, 0, windowWidth, windowHeight))
        val area = gamePaneRect.clippedTo(safe)
            .takeIf { it.width >= stripWidth && it.height >= stripHeight } ?: safe
        val left = area.left
        val top = area.top
        val right = maxOf(left, area.right - stripWidth)
        val bottom = maxOf(top, area.bottom - stripHeight)
        val center = left + (right - left) / 2

        val bounds = NdsRect(left.toFloat(), top.toFloat(), area.right.toFloat(), area.bottom.toFloat())
        val obstacles = avoidRects.filter { it.overlapArea(bounds) > 0f }
        val besideX = obstacles
            .flatMap { listOf(ceil(it.right).toInt(), floor(it.left).toInt() - stripWidth) }
            .filter { it in left..right }.sortedBy { abs(it - center) }
        val besideY = obstacles
            .flatMap { listOf(ceil(it.bottom).toInt(), floor(it.top).toInt() - stripHeight) }
            .filter { it in top..bottom }.sorted()
        val xs = (listOf(center, left, right) + besideX).distinct()
        val nudged = xs.flatMap { x -> besideY.map { x to it } }
        val edges = xs.flatMap { listOf(it to top, it to bottom) }
        val anchors = listOf(
            center to top, center to bottom, left to top, right to top, left to bottom, right to bottom
        )
        // A tall pane stacks the DS screens, so its bottom edge is the touch screen: stay near the top.
        val ordered = (if (area.height > area.width) {
            anchors.take(1) + nudged.filter { it.first == center } + anchors.drop(1) + nudged + edges
        } else anchors + nudged + edges).distinct()
        val candidates = ordered.map { (x, y) ->
            NdsRect(x.toFloat(), y.toFloat(), (x + stripWidth).toFloat(), (y + stripHeight).toFloat())
        }
        fun NdsRect.covered(rects: List<NdsRect>) = rects.sumOf { overlapArea(it).toDouble() }
        return candidates.firstOrNull { it.covered(avoidRects) == 0.0 }
            ?: candidates.sortedWith(compareBy({ it.covered(priorityRects) }, { it.covered(avoidRects) })).first()
    }
}

/** The arrangement shared by all surfaces of one core, read by each of them on every vsync. */
class NdsDisplayController {
    private val stateRef = AtomicReference(NdsDisplayState())
    private val secondarySurfaces = AtomicInteger(0)

    val state: NdsDisplayState get() = stateRef.get()

    /** True while a [NdsSurfaceRole.SECONDARY] surface is on screen. */
    val secondaryAttached: Boolean get() = secondarySurfaces.get() > 0

    fun setMode(mode: NdsLayoutMode) {
        update { it.copy(mode = mode) }
    }

    /**
     * Exchanges the two screens. Only texture coordinates change, with no surface or core work, so
     * it shows on the next vsync of each display.
     */
    fun swapScreens() {
        update { it.copy(swapped = !it.swapped) }
    }

    private inline fun update(change: (NdsDisplayState) -> NdsDisplayState) {
        while (true) {
            val old = stateRef.get()
            if (stateRef.compareAndSet(old, change(old))) return
        }
    }

    internal fun onSecondaryAttached() { secondarySurfaces.incrementAndGet() }
    internal fun onSecondaryDetached() { secondarySurfaces.updateAndGet { maxOf(0, it - 1) } }
}

/**
 * Follows the one finger that acts as the stylus. A touch counts only when it starts on the touch
 * screen; it is then clamped to that screen until lifted. Synchronized because an input release may
 * come from another thread than the touches.
 */
internal class NdsStylusTracker(private val send: (x: Int, y: Int, pressed: Boolean) -> Unit) {
    private var pointerId = NONE
    private var last = NdsPointer(0, 0)

    val isDown: Boolean @Synchronized get() = pointerId != NONE

    /** Returns whether this finger became the stylus. */
    @Synchronized
    fun onDown(id: Int, x: Float, y: Float, placements: List<NdsPlacement>): Boolean {
        if (isDown) return false
        last = NdsDualScreenLayout.pointerFor(placements, x, y) ?: return false
        pointerId = id
        send(last.x, last.y, true)
        return true
    }

    @Synchronized
    fun onMove(id: Int, x: Float, y: Float, placements: List<NdsPlacement>) {
        if (id != pointerId) return
        val at = NdsDualScreenLayout.pointerFor(placements, x, y, clamp = true) ?: return cancel()
        if (at == last) return
        last = at
        send(at.x, at.y, true)
    }

    @Synchronized
    fun onUp(id: Int) {
        if (id == pointerId) cancel()
    }

    /** Lifts the stylus where it was, e.g. when the layout under the finger changed. */
    @Synchronized
    fun cancel() {
        if (!isDown) return
        pointerId = NONE
        send(last.x, last.y, false)
    }

    private companion object {
        const val NONE = -1
    }
}
