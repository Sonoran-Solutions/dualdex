package com.dualdex.emulator

import com.dualdex.adaptive.DisplayLayoutPolicy
import com.dualdex.adaptive.FoldSnapshot
import com.dualdex.adaptive.FoldState
import com.dualdex.adaptive.GlanceHudMode
import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.ResolvedAdaptiveLayout
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_B
import com.dualdex.emulator.InputManager.Companion.BTN_DOWN
import com.dualdex.emulator.InputManager.Companion.BTN_L
import com.dualdex.emulator.InputManager.Companion.BTN_LEFT
import com.dualdex.emulator.InputManager.Companion.BTN_R
import com.dualdex.emulator.InputManager.Companion.BTN_RIGHT
import com.dualdex.emulator.InputManager.Companion.BTN_SELECT
import com.dualdex.emulator.InputManager.Companion.BTN_START
import com.dualdex.emulator.InputManager.Companion.BTN_UP
import com.dualdex.emulator.InputManager.Companion.BTN_X
import com.dualdex.emulator.InputManager.Companion.BTN_Y
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Utility pills drawn next to the gameplay controls. Declaration order is display order. */
enum class TouchUtilityAction { COMPANION, FAST_FORWARD, REWIND, PAUSE_SAVE }

/** View-relative pixels. Right and bottom edges are exclusive. */
data class FloatRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom
    fun contains(other: FloatRect) =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom
    fun intersects(other: FloatRect) =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom

    fun union(other: FloatRect) =
        FloatRect(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

    /** Grown by [by] on every side, or shrunk when it is negative. */
    fun outset(by: Float) = FloatRect(left - by, top - by, right + by, bottom + by)

    fun translate(dx: Float, dy: Float) = FloatRect(left + dx, top + dy, right + dx, bottom + dy)

    /** Reflected left-to-right inside a container [width] wide. */
    fun mirrored(width: Float) = FloatRect(width - right, top, width - left, bottom)

    companion object {
        fun centered(cx: Float, cy: Float, width: Float, height: Float) =
            FloatRect(cx - width / 2f, cy - height / 2f, cx + width / 2f, cy + height / 2f)
    }
}

data class TouchDpadSpec(val centerX: Float, val centerY: Float, val radius: Float) {
    val bounds get() = FloatRect(centerX - radius, centerY - radius, centerX + radius, centerY + radius)
}

/** [rect] is what is drawn; [hitRect] is at least 48 dp tall/wide for the pill-shaped buttons. */
data class TouchButtonSpec(
    val bit: Int,
    val label: String,
    val rect: FloatRect,
    val hitRect: FloatRect,
    val round: Boolean
)

/**
 * [rect] is the visual pill, 48 x 36 dp unless its neighbour is closer than 4 dp; [hitRect] is its
 * 48 x 48 dp touch target.
 */
data class TouchUtilitySpec(val action: TouchUtilityAction, val rect: FloatRect, val hitRect: FloatRect)

/** Where a floating stick may spawn: [rect] minus [blocked]; see [TouchControlsGeometry.blocked]. */
data class TouchStickZone(val rect: FloatRect, val blocked: List<FloatRect> = emptyList()) {
    fun contains(x: Float, y: Float) = rect.contains(x, y) && blocked.none { it.contains(x, y) }
}

/**
 * [layout] and [effectivePreset] are what was actually used; either differs from the request after
 * a fallback. Utility-only geometry has nothing to rearrange and always reports STANDARD.
 * [videoObstacle] is the video the controls keep clear of, or null when they float over it.
 * [hudExclusionRect] is the glance HUD between the tabletop columns, or null in other layouts.
 */
data class TouchControlsGeometry(
    val layout: TouchControlsLayout,
    val dpad: TouchDpadSpec?,
    val buttons: List<TouchButtonSpec>,
    val utilities: List<TouchUtilitySpec>,
    val effectivePreset: TouchLayoutPreset = TouchLayoutPreset.STANDARD,
    val videoObstacle: FloatRect? = null,
    val hudExclusionRect: FloatRect? = null,
    /** Per-control opacity overrides; absent controls follow the global opacity. */
    val opacities: Map<TouchControlId, Float> = emptyMap(),
    /** Non-null only in floating-stick mode. */
    val stickZone: TouchStickZone? = null,
    /** Areas that keep their own touches: docked companion, DS touch screen, HUD, hinge. */
    val blocked: List<FloatRect> = emptyList()
) {
    fun isBlocked(x: Float, y: Float) = videoObstacle?.contains(x, y) == true ||
        hudExclusionRect?.contains(x, y) == true || blocked.any { it.contains(x, y) }

    fun utility(action: TouchUtilityAction) = utilities.firstOrNull { it.action == action }

    /** One touch target per control: the D-pad's bounds, then every button and pill hit rect. */
    fun hitRects() = listOfNotNull(dpad?.bounds) + buttons.map { it.hitRect } + utilities.map { it.hitRect }

    /** The separate touch targets of [id]; unlike [boundsOf], gaps inside a cluster stay free. */
    fun hitRectsOf(id: TouchControlId): List<FloatRect> =
        if (id == TouchControlId.DPAD) listOfNotNull(dpad?.bounds)
        else buttons.filter { id.bits and it.bit != 0 }.map { it.hitRect } +
            utilities.filter { it.action == id.utility }.map { it.hitRect }

    /** Everything drawn or touchable for [id]; null when this console or mode does not show it. */
    fun boundsOf(id: TouchControlId): FloatRect? {
        if (id == TouchControlId.DPAD) return dpad?.bounds
        var bounds: FloatRect? = null
        fun add(rect: FloatRect) { bounds = bounds?.union(rect) ?: rect }
        for (b in buttons) if (id.bits and b.bit != 0) { add(b.rect); add(b.hitRect) }
        for (u in utilities) if (u.action == id.utility) add(u.hitRect)
        return bounds
    }

    val controlIds: List<TouchControlId> get() = TouchControlId.values().filter { boundsOf(it) != null }

    companion object {
        val EMPTY = TouchControlsGeometry(TouchControlsLayout.HIDDEN, null, emptyList(), emptyList())
    }
}

/** Everything is in the overlay view's own coordinates. */
data class TouchControlsLayoutRequest(
    val widthPx: Int,
    val heightPx: Int,
    val density: Float,
    val layout: TouchControlsLayout,
    val videoViewport: RectPx? = null,
    val touchSafeInsets: InsetsPx = InsetsPx.ZERO,
    val scale: Float = 1f,
    val utilityOnly: Boolean = false,
    val rewindAvailable: Boolean = false,
    val ergonomics: TouchErgonomicsConfig = TouchErgonomicsConfig(),
    val console: TouchConsoleProfile = TouchConsoleProfile.GBA,
    val customLayout: TouchCustomLayout = TouchCustomLayout.DEFAULT,
    val floatingStick: Boolean = false,
    /** Areas the stick and the D-pad's slop must leave alone, such as a docked companion pane. */
    val passThroughRects: List<RectPx> = emptyList(),
    /** Areas no control may cover; see [touchExclusions]. A fold crease can be zero pixels thick. */
    val exclusions: List<RectPx> = emptyList(),
    /** Actual DS screens in overlay coordinates, or null when only the frame aspect is known. */
    val ndsScreens: List<NdsPlacement>? = null
) {
    val touchScreen: FloatRect?
        get() = if (ndsScreens == null) console.touchScreenRect(videoViewport)
            else ndsScreens.firstOrNull { it.screen == NdsScreen.BOTTOM }?.rect?.let {
                FloatRect(it.left, it.top, it.right, it.bottom)
            }

    val safeRect: FloatRect
        get() = touchSafeInsets.inset(RectPx(0, 0, widthPx.coerceAtLeast(0), heightPx.coerceAtLeast(0))).toFloatRect()

    val effectiveDensity: Float get() = density.takeIf { it.isFinite() && it > 0f } ?: 1f
}

private fun RectPx.toFloatRect() = FloatRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

/**
 * What the touch controls must keep clear of, in the control area's own coordinates: a hinge that hides
 * pixels or an actively folded crease, and the Companion HUD, which sits above the controls and would
 * take their touches. A flat, seamless crease is usable screen and is not excluded.
 */
fun ResolvedAdaptiveLayout.touchExclusions(fold: FoldSnapshot?): List<RectPx> {
    val controls = touchControlsRect ?: return emptyList()
    val hinge = fold?.takeIf { it.isOccluding || it.isSeparating || it.state == FoldState.HALF_OPENED }?.boundsInRoot
    val hud = glanceHudRect?.takeIf { glanceHudMode != GlanceHudMode.NONE }
    val area = controls.toFloatRect()
    return listOfNotNull(hinge, hud).filter { it.toFloatRect().intersects(area) }.map {
        RectPx(it.left - controls.left, it.top - controls.top, it.right - controls.left, it.bottom - controls.top)
    }
}

/**
 * Dp-bounded touch-control geometry (adaptive plan section 4.2 #1). Control sizes come from fixed
 * dp specs times the user scale, never from the window size; a container that is too tight shrinks
 * the gameplay controls below the user scale instead of clipping or overlapping them.
 */
object TouchControlsLayoutEngine {
    const val MIN_SCALE = 0.80f
    const val MAX_SCALE = 1.25f
    const val DEFAULT_SCALE = 1.0f
    const val MIN_OPACITY = 0.25f
    const val MAX_OPACITY = 0.90f
    const val DEFAULT_OPACITY = 0.55f

    /** Slop around the D-pad, as a multiple of its radius, that still claims a touch. */
    const val DPAD_SLOP = 1.25f

    /** `InputDevice.SOURCE_GAMEPAD`. */
    const val SOURCE_GAMEPAD = 0x00000401

    const val DPAD_MIN_DP = 124f
    const val DPAD_MAX_DP = 144f
    const val FACE_MIN_DP = 52f
    const val FACE_MAX_DP = 60f
    const val SHOULDER_W_DP = 64f
    const val SHOULDER_H_DP = 36f
    const val START_SELECT_W_DP = 52f
    const val START_SELECT_H_DP = 28f
    const val UTILITY_W_DP = 48f
    const val UTILITY_H_DP = 36f
    const val MIN_TARGET_DP = 48f

    /** Outline widths, centred on a control's edge, so half of each is painted outside it. */
    const val RIM_STROKE_DP = 1.5f
    const val PRESSED_RIM_STROKE_DP = 2f

    /** Room a nudged cluster leaves beside the video, the HUD and the safe edge for its outline. */
    const val RIM_CLEARANCE_DP = PRESSED_RIM_STROKE_DP / 2f + 0.25f

    /** The Companion pill's battle-pulse ring: its distance from the pill, and its centred stroke. */
    const val PULSE_OUTSET_DP = 3f
    const val PULSE_STROKE_DP = 2f

    /** Widest outer cluster column in the tabletop and corner-anchored layouts. */
    const val COLUMN_DP = DisplayLayoutPolicy.TABLETOP_COLUMN_MAX_DP.toFloat()

    /** Narrowest pillarbox gutter that still holds a minimum-scale cluster. */
    const val MIN_GUTTER_DP = 112f

    /** Cluster size and spacing of the compact and one-handed presets, relative to standard. */
    const val COMPACT_FACTOR = 0.88f

    // B sits down-left of A: the pair spans 2.125 x 1.5 face diameters.
    private const val FACE_PAIR_W = 2.125f
    private const val FACE_PAIR_H = 1.5f
    // The DS diamond: button centres 0.8 diameters from the middle, so neighbours never touch.
    private const val DIAMOND_REACH = 0.8f
    private const val DIAMOND_SPAN = 2f * DIAMOND_REACH + 1f

    /** Share of the width, from the left, that spawns a floating stick; the glance HUD starts after it. */
    private const val STICK_ZONE_FRACTION = 0.30f

    /** Customised controls keep this distance from the safe-area edge. */
    const val CUSTOM_EDGE_MARGIN_DP = 4f
    private const val MARGIN_DP = 8f
    private const val GAP_DP = 8f
    private const val COLUMN_EDGE_DP = 4f
    private const val DECK_SIDE_DP = 12f
    private const val DECK_PILL_GAP_DP = 4f
    private const val DECK_MIN_H_DP = 236f
    private const val DECK_ROOMY_H_DP = 296f
    private const val COLUMN_TIGHT_DP = 136f

    // A column too narrow to share its shoulder row pairs its rows up before the pad gets this small.
    private const val MIN_STACKED_PAD_DP = 80f

    // Below this share of its usual side margins a portrait deck has no room for three clusters.
    private const val MIN_DECK_SPACING = 0.2f
    private const val TIGHT_EDGE_DP = 2f

    // Only reached in containers far smaller than any supported pane.
    private const val MIN_FIT_SCALE = 0.4f

    // How far the compact preset pulls its clusters toward the centre, where there is room.
    private const val COMPACT_INWARD_DP = 12f

    // One-handed never draws smaller than compact does at the smallest user scale.
    private const val MIN_ONE_HANDED_SCALE = MIN_SCALE * COMPACT_FACTOR

    // Keeps a nudged control clear of its neighbour, and touching neighbours valid, despite rounding.
    private const val EPS_PX = 1f / 64f

    private const val CLEAR_SHRINK_STEP = 0.95f

    // A control at both maximum user scales may shrink as far as one at the default size.
    private const val MIN_CLEAR_SCALE = MIN_FIT_SCALE / (MAX_SCALE * TouchControlPlacement.MAX_SCALE)
    private const val MIN_CLEAR_SIZE_PX = 1f

    /** Half a touch target: a control moved off an exclusion may shrink this far to stay off its neighbours. */
    private const val MIN_SEPARATE_DP = MIN_TARGET_DP / 2f
    private const val ROUNDING_PX = 0.05f

    fun clampScale(scale: Float) = if (scale.isFinite()) scale.coerceIn(MIN_SCALE, MAX_SCALE) else DEFAULT_SCALE

    fun clampOpacity(opacity: Float) =
        if (opacity.isFinite()) opacity.coerceIn(MIN_OPACITY, MAX_OPACITY) else DEFAULT_OPACITY

    fun utilityActions(rewindAvailable: Boolean) =
        TouchUtilityAction.values().filter { it != TouchUtilityAction.REWIND || rewindAvailable }

    /**
     * A real gamepad: a physical device reporting the exact gamepad source and at least two of
     * A/B/START. No axis is required, so D-pad-only retro pads pass, while keyboards (which share
     * the button class bit), mice, styluses and sensors do not.
     */
    fun isCapablePhysicalGamepad(
        isVirtual: Boolean,
        sources: Int,
        hasButtonA: Boolean,
        hasButtonB: Boolean,
        hasButtonStart: Boolean
    ): Boolean = !isVirtual && (sources and SOURCE_GAMEPAD) == SOURCE_GAMEPAD &&
        listOf(hasButtonA, hasButtonB, hasButtonStart).count { it } >= 2

    fun compute(request: TouchControlsLayoutRequest): TouchControlsGeometry {
        if (request.layout == TouchControlsLayout.HIDDEN || request.widthPx <= 0 || request.heightPx <= 0) {
            return TouchControlsGeometry.EMPTY
        }
        val safePx = request.touchSafeInsets.inset(RectPx(0, 0, request.widthPx, request.heightPx))
        if (safePx.isEmpty) return TouchControlsGeometry.EMPTY
        val d = request.effectiveDensity
        val safe = safePx.toFloatRect()
        val config = request.ergonomics.sanitized()
        val wanted = if (request.utilityOnly) TouchLayoutPreset.STANDARD else config.preset
        // Left-handed fits wherever standard does, being its exact reflection.
        val last = if (wanted == TouchLayoutPreset.LEFT_HANDED) wanted else TouchLayoutPreset.STANDARD
        val tight = place(request, last, config.swapShouldersWithMirror, tight = true) ?: return TouchControlsGeometry.EMPTY

        // Layouts beside or below the video keep clear of it. Where even the standard controls
        // float over it, it is a backdrop rather than an obstacle.
        val reference = place(request, last) ?: tight
        val video = request.videoViewport?.toFloatRect()?.takeIf { v -> reference.hitRects().none(v::intersects) }
        val hud = if (request.layout == TouchControlsLayout.TABLETOP_SPLIT_DECK) hudRect(safePx, d) else null
        val obstacles = listOfNotNull(video, hud)
        val candidates = if (wanted.isOneHanded) listOf(wanted, TouchLayoutPreset.COMPACT, last) else listOf(wanted, last)
        val placed = candidates.distinct().firstNotNullOfOrNull { preset ->
            place(request, preset, config.swapShouldersWithMirror)?.takeIf { isWellFormed(it, safe, obstacles) }
        } ?: tight.takeIf { isWellFormed(it, safe, obstacles) } ?: return TouchControlsGeometry.EMPTY
        // The editor stores screen-space centres. Resolve handedness and offsets exactly once,
        // before replacing any individual centre or multiplying its size.
        val exclusions = request.exclusions.map { it.toFloatRect() }.ifEmpty { listOfNotNull(hud) }
        val console = consoleControls(placed, request, safe, exclusions)
        val base = nudge(console, config, d, safe, video, hud)
        val custom = request.customLayout
        val adjusted = applyCustomLayout(base, custom, safe, d)
        val result = clearExclusions(adjusted, exclusions, request.touchScreen, custom, safe, d)
        // A deliberately dragged control may sit on the game picture. Never clip its visible
        // surface while leaving an invisible touch target behind.
        val obstacle = video?.takeIf { v -> result.hitRects().none(v::intersects) }
        val geometry = result.copy(
            videoObstacle = obstacle, hudExclusionRect = hud,
            blocked = request.passThroughRects.map { it.toFloatRect() } + exclusions + listOfNotNull(request.touchScreen)
        )
        return if (request.floatingStick) geometry.copy(stickZone = stickZone(geometry, safe)) else geometry
    }

    /** The tabletop glance HUD, placed by the policy's own rule. */
    private fun hudRect(safe: RectPx, d: Float) = DisplayLayoutPolicy.tabletopHudRect(
        safe, (DisplayLayoutPolicy.TABLETOP_COLUMN_MAX_DP * d).roundToInt()
    ).toFloatRect()

    /**
     * The unvalidated geometry of [preset], or null when its container is plainly too tight.
     * [tight] forces the paired-row columns, which fit any container without overlap.
     */
    private fun place(
        request: TouchControlsLayoutRequest,
        preset: TouchLayoutPreset,
        swapShoulders: Boolean = true,
        tight: Boolean = false
    ): TouchControlsGeometry? {
        val mirrored = preset.isMirrored
        val w = request.widthPx
        val insets = request.touchSafeInsets.let { if (mirrored) it.copy(left = it.right, right = it.left) else it }
        val video = request.videoViewport?.let {
            if (mirrored) it.copy(left = w - it.right, right = w - it.left) else it
        }
        val actions = utilityActions(request.rewindAvailable)
        val pass = Pass(
            d = request.effectiveDensity,
            scale = clampScale(request.scale),
            safe = insets.inset(RectPx(0, 0, w, request.heightPx)).toFloatRect(),
            // Reversed here and reflected back, each group of pills still reads in display order.
            actions = if (mirrored) actions.reversed() else actions,
            utilityOnly = request.utilityOnly,
            shoulders = request.console.has(BTN_L),
            touchScreen = request.touchScreen?.let { if (mirrored) it.mirrored(w.toFloat()) else it },
            exclusions = request.exclusions.map { if (mirrored) it.toFloatRect().mirrored(w.toFloat()) else it.toFloatRect() },
            compact = preset == TouchLayoutPreset.COMPACT,
            oneHanded = preset.isOneHanded,
            tight = tight
        )
        val g = when (request.layout) {
            TouchControlsLayout.PORTRAIT_DECK -> pass.portraitDeck()
            TouchControlsLayout.LANDSCAPE_PILLARBOX -> pass.pillarbox(video)
            TouchControlsLayout.TABLETOP_SPLIT_DECK -> pass.tabletop()
            else -> pass.cornerAnchored()
        } ?: return null
        val controls = if (pass.shoulders) g else g.copy(buttons = g.buttons.filter { request.console.has(it.bit) })
        return (if (mirrored) reflect(controls, w.toFloat(), swapShoulders) else controls).copy(effectivePreset = preset)
    }

    private fun reflect(g: TouchControlsGeometry, width: Float, swapShoulders: Boolean) = g.copy(
        dpad = g.dpad?.let { it.copy(centerX = width - it.centerX) },
        buttons = g.buttons.map {
            val moved = it.copy(rect = it.rect.mirrored(width), hitRect = it.hitRect.mirrored(width))
            // L and R are the same size, so un-swapping them only exchanges what they press.
            when {
                swapShoulders -> moved
                it.bit == BTN_L -> moved.copy(bit = BTN_R, label = "R")
                it.bit == BTN_R -> moved.copy(bit = BTN_L, label = "L")
                else -> moved
            }
        },
        utilities = g.utilities.map {
            it.copy(rect = it.rect.mirrored(width), hitRect = it.hitRect.mirrored(width))
        }.reversed()
    )

    private fun isWellFormed(g: TouchControlsGeometry, safe: FloatRect, obstacles: List<FloatRect>): Boolean {
        // Shrinking one side forgives targets that merely touch.
        val hits = g.hitRects().map { it.outset(-EPS_PX) }
        return hits.withIndex().all { (i, hit) ->
            safe.contains(hit) && obstacles.none(hit::intersects) &&
                (i + 1 until hits.size).none { hits[it].intersects(hit) }
        }
    }

    /** Applies the user's fine offsets, each stopping short of whatever is in its way. */
    private fun nudge(
        g: TouchControlsGeometry,
        config: TouchErgonomicsConfig,
        d: Float,
        safeArea: FloatRect,
        video: FloatRect?,
        hud: FloatRect?
    ): TouchControlsGeometry {
        val dpad = g.dpad ?: return g
        // Outlines are painted past a control's edge, so clusters stop short of what they must not cover.
        val rim = RIM_CLEARANCE_DP * d
        val safe = safeArea.outset(-rim)
        // Clusters never cross the glance HUD between the tabletop columns, nor the centre line.
        val middle = hud ?: safeArea.copy(left = safeArea.centerX, right = safeArea.centerX)
        val fixed = listOfNotNull(video, middle).map { it.outset(rim) } + g.utilities.map { it.hitRect }
        val (face, others) = g.buttons.partition { it.bit and TouchControlId.FACE.bits != 0 }

        val (px, py) = slide(
            listOf(dpad.bounds), fixed + g.buttons.map { it.hitRect }, safe, rim,
            config.dpadOffsetXDp * d, config.dpadOffsetYDp * d
        )
        val movedDpad = dpad.copy(centerX = dpad.centerX + px, centerY = dpad.centerY + py)
        val (fx, fy) = slide(
            face.map { it.hitRect }, fixed + others.map { it.hitRect } + movedDpad.bounds, safe, rim,
            config.faceOffsetXDp * d, config.faceOffsetYDp * d
        )
        return g.copy(
            dpad = movedDpad,
            buttons = g.buttons.map {
                if (it !in face) it
                else it.copy(rect = it.rect.translate(fx, fy), hitRect = it.hitRect.translate(fx, fy))
            }
        )
    }

    /** The part of ([dx], [dy]) that [group] can travel, sideways first and then vertically. */
    private fun slide(
        group: List<FloatRect>, obstacles: List<FloatRect>, safe: FloatRect, rim: Float, dx: Float, dy: Float
    ): Pair<Float, Float> {
        val x = reach(group, obstacles, safe, rim, dx)
        // Swapping the axes lets one sweep serve both directions.
        fun FloatRect.transposed() = FloatRect(top, left, bottom, right)
        val y = reach(
            group.map { it.translate(x, 0f).transposed() }, obstacles.map { it.transposed() }, safe.transposed(), rim, dy
        )
        return Pair(x, y)
    }

    /**
     * How far of [want] the group can move along x. A rect it already sits deeper than [rim] inside
     * cannot trap it.
     */
    private fun reach(
        group: List<FloatRect>, obstacles: List<FloatRect>, safe: FloatRect, rim: Float, want: Float
    ): Float {
        if (want == 0f) return 0f
        val forward = want > 0f
        var limit = abs(want)
        for (r in group) {
            limit = min(limit, (if (forward) safe.right - r.right else r.left - safe.left) - EPS_PX)
            for (o in obstacles) {
                val inLane = r.top < o.bottom && o.top < r.bottom
                val room = if (forward) o.left - r.right else r.left - o.right
                if (inLane && room >= -rim - EPS_PX) limit = min(limit, room - EPS_PX)
            }
        }
        return max(0f, limit).let { if (forward) it else -it }
    }

    /** Fit the DS diamond and shortcuts around the preset's anchors before applying fine offsets. */
    private fun consoleControls(
        base: TouchControlsGeometry, request: TouchControlsLayoutRequest, safe: FloatRect, exclusions: List<FloatRect>
    ): TouchControlsGeometry {
        if (request.console != TouchConsoleProfile.NDS || base.dpad == null) return base
        val face = base.boundsOf(TouchControlId.FACE) ?: return base
        val d = request.effectiveDensity
        val target = MIN_TARGET_DP * d
        val diameter = base.dpad.radius * 2f / DIAMOND_SPAN
        val reach = max(diameter * DIAMOND_REACH, target / sqrt(2f) + ROUNDING_PX)
        val horizontal = if (base.effectivePreset.isMirrored) -reach else reach
        fun button(bit: Int, label: String, dx: Float, dy: Float): TouchButtonSpec {
            val rect = FloatRect.centered(face.centerX + dx, face.centerY + dy, diameter, diameter)
            val hit = max(diameter, target)
            return TouchButtonSpec(bit, label, rect, FloatRect.centered(rect.centerX, rect.centerY, hit, hit), true)
        }
        val diamond = listOf(
            button(BTN_A, "A", horizontal, 0f), button(BTN_B, "B", 0f, reach),
            button(BTN_X, "X", 0f, -reach), button(BTN_Y, "Y", -horizontal, 0f)
        )
        var g = base.copy(buttons = base.buttons.filterNot { it.round } + diamond)
        val avoid = exclusions + listOfNotNull(request.touchScreen)
        fun fit(id: TouchControlId) {
            val siblings = g.controlIds.filter { it != id }.flatMap { g.hitRectsOf(it) }
            val bounds = g.boundsOf(id) ?: return
            if (!safe.contains(bounds) || (avoid + siblings).any(bounds::intersects)) {
                g = clearControl(g, id, avoid, siblings, safe, d)
            }
        }
        fit(TouchControlId.FACE)
        for ((id, anchor) in listOf(TouchControlId.MIC to BTN_SELECT, TouchControlId.SWAP to BTN_START)) {
            val slot = base.buttons.first { it.bit == anchor }.rect
            val rect = FloatRect.centered(slot.centerX, slot.centerY, target, slot.height)
            val hit = FloatRect.centered(slot.centerX, slot.centerY, target, target)
            val label = if (id == TouchControlId.MIC) "MIC" else "SWAP"
            g = g.copy(buttons = g.buttons + TouchButtonSpec(id.bits, label, rect, hit, false))
            fit(id)
        }
        return g
    }

    private fun stickZone(g: TouchControlsGeometry, safe: FloatRect): TouchStickZone? {
        val dpad = g.dpad ?: return null
        val width = safe.width * STICK_ZONE_FRACTION
        val zone = if (dpad.centerX > safe.centerX) {
            safe.copy(left = min(safe.right - width, max(dpad.bounds.left, safe.centerX)))
        } else {
            safe.copy(right = max(safe.left + width, min(dpad.bounds.right, safe.centerX)))
        }
        return TouchStickZone(zone, g.blocked + listOfNotNull(g.videoObstacle, g.hudExclusionRect))
    }

    private fun applyCustomLayout(
        base: TouchControlsGeometry, layout: TouchCustomLayout, safe: FloatRect, d: Float
    ): TouchControlsGeometry {
        if (layout.isDefault) return base
        var g = base
        for ((id, placement) in layout.placements) {
            if (placement.x != null || placement.scale != 1f) g = place(g, id, placement, safe, d)
        }
        return g.copy(
            opacities = layout.placements.mapNotNull { (id, p) -> p.opacity?.let { id to it } }.toMap()
        )
    }

    /**
     * Scales control [id] about its centre, shrinking further if it could not fit [safe], then moves
     * it to its normalized position, clamped so nothing drawn or touchable leaves [safe].
     */
    private fun place(
        g: TouchControlsGeometry, id: TouchControlId, p: TouchControlPlacement, safe: FloatRect, d: Float
    ): TouchControlsGeometry {
        val origin = g.boundsOf(id) ?: return g
        val target = min(MIN_TARGET_DP * d, min(safe.width, safe.height))
        var scaled = if (p.scale == 1f) g else scaleControl(g, id, origin.centerX, origin.centerY, p.scale, target)
        var bounds = scaled.boundsOf(id) ?: return g
        val fit = min(safe.width / bounds.width, safe.height / bounds.height)
        if (fit < 1f) {
            // Clear of rounding.
            scaled = scaleControl(g, id, origin.centerX, origin.centerY, p.scale * fit * 0.999f, target)
            if (scaled.boundsOf(id)?.let { it.width > safe.width || it.height > safe.height } == true) return g
            bounds = scaled.boundsOf(id) ?: return g
        }
        val margin = CUSTOM_EDGE_MARGIN_DP * d
        fun clamp(center: Float, size: Float, low: Float, high: Float): Float {
            val m = min(margin, max(0f, (high - low - size) / 2f))
            val from = low + m + size / 2f
            return center.coerceIn(from, max(from, high - m - size / 2f))
        }
        val cx = clamp(p.x?.let { safe.left + it * safe.width } ?: origin.centerX, bounds.width, safe.left, safe.right)
        val cy = clamp(p.y?.let { safe.top + it * safe.height } ?: origin.centerY, bounds.height, safe.top, safe.bottom)
        return moveControl(scaled, id, cx - bounds.centerX, cy - bounds.centerY)
    }

    /**
     * Moves each control that covers an exclusion to the nearest spot in [safe] clear of the exclusions
     * and of every control already in its final place. The DS [touchScreen] is excluded too, except for
     * controls the user has positioned.
     */
    private fun clearExclusions(
        base: TouchControlsGeometry, exclusions: List<FloatRect>, touchScreen: FloatRect?, layout: TouchCustomLayout,
        safe: FloatRect, d: Float
    ): TouchControlsGeometry {
        if (exclusions.isEmpty() && touchScreen == null) return base
        fun avoid(id: TouchControlId) =
            if (layout[id].x == null) exclusions + listOfNotNull(touchScreen) else exclusions
        val (covering, settled) = base.controlIds.partition { id ->
            val bounds = base.boundsOf(id)
            bounds != null && avoid(id).any { it.intersects(bounds) }
        }
        var g = base
        val placed = settled.toMutableList()
        for (id in covering) {
            g = clearControl(g, id, avoid(id), placed.flatMap { g.hitRectsOf(it) }, safe, d)
            placed += id
        }
        return g
    }

    /**
     * Shrinks [id] only when no clear spot is big enough for it, giving up its 48 dp targets last.
     * It overlaps [siblings] only when even [MIN_SEPARATE_DP] does not fit between them. The result
     * never covers an exclusion; with no clear spot at all the control is left out.
     */
    private fun clearControl(
        g: TouchControlsGeometry, id: TouchControlId, exclusions: List<FloatRect>, siblings: List<FloatRect>,
        safe: FloatRect, d: Float
    ): TouchControlsGeometry {
        fitControl(g, id, exclusions + siblings, safe, d, MIN_SEPARATE_DP * d)?.let { return it }
        fitControl(g, id, exclusions, safe, d, MIN_CLEAR_SIZE_PX)?.let { return it }
        return g.copy(
            dpad = g.dpad.takeIf { id != TouchControlId.DPAD },
            buttons = g.buttons.filter { id.bits and it.bit == 0 },
            utilities = g.utilities.filter { it.action != id.utility }
        )
    }

    /** [id] at the largest size, no smaller than [minSize] px, that fits clear of [occupied]; null if none does. */
    private fun fitControl(
        g: TouchControlsGeometry, id: TouchControlId, occupied: List<FloatRect>, safe: FloatRect, d: Float, minSize: Float
    ): TouchControlsGeometry? {
        val bounds = g.boundsOf(id) ?: return null
        val full = MIN_TARGET_DP * d
        // The middle target only matters where rounding keeps a full one out of a gap of exactly 48 dp.
        for (target in listOf(full, full - 2 * ROUNDING_PX, 0f)) {
            var scale = 1f
            while (target == 0f || scale >= MIN_CLEAR_SCALE) {
                val scaled =
                    if (scale == 1f) g
                    else scaleControl(g, id, bounds.centerX, bounds.centerY, scale, target)
                val size = scaled.boundsOf(id) ?: return null
                if (max(size.width, size.height) < minSize) break
                // Touching edges do not overlap, so an exact fit counts; roomier spots are preferred.
                if (nearestClearCentre(size, occupied, safe, 0f) != null) {
                    for (gap in listOf(CUSTOM_EDGE_MARGIN_DP * d, ROUNDING_PX, 0f)) {
                        val (x, y) = nearestClearCentre(size, occupied, safe, gap) ?: continue
                        val moved = moveControl(scaled, id, x - size.centerX, y - size.centerY)
                        val landed = moved.boundsOf(id) ?: return null
                        if (occupied.none { it.intersects(landed) }) return moved
                    }
                }
                scale *= CLEAR_SHRINK_STEP
            }
        }
        return null
    }

    /** Occupied areas grown by half the control's size are the forbidden centres; the nearest free one is on an edge. */
    private fun nearestClearCentre(
        control: FloatRect, occupied: List<FloatRect>, safe: FloatRect, gap: Float
    ): Pair<Float, Float>? {
        val halfW = control.width / 2f
        val halfH = control.height / 2f
        val xRange = safe.left + halfW..safe.right - halfW
        val yRange = safe.top + halfH..safe.bottom - halfH
        if (xRange.isEmpty() || yRange.isEmpty()) return null
        val grown = occupied.map {
            FloatRect(it.left - halfW - gap, it.top - halfH - gap, it.right + halfW + gap, it.bottom + halfH + gap)
        }
        val xs = listOf(control.centerX.coerceIn(xRange)) + grown.flatMap { listOf(it.left, it.right) }.filter { it in xRange }
        val ys = listOf(control.centerY.coerceIn(yRange)) + grown.flatMap { listOf(it.top, it.bottom) }.filter { it in yRange }
        var best: Pair<Float, Float>? = null
        var bestDistance = Float.MAX_VALUE
        for (x in xs) for (y in ys) {
            val distance = hypot(x - control.centerX, y - control.centerY)
            if (distance >= bestDistance) continue
            if (grown.any { x > it.left && x < it.right && y > it.top && y < it.bottom }) continue
            best = x to y
            bestDistance = distance
        }
        return best
    }

    private fun moveControl(g: TouchControlsGeometry, id: TouchControlId, dx: Float, dy: Float): TouchControlsGeometry {
        return g.copy(
            dpad = g.dpad?.let {
                if (id == TouchControlId.DPAD) it.copy(centerX = it.centerX + dx, centerY = it.centerY + dy) else it
            },
            buttons = g.buttons.map {
                if (id.bits and it.bit != 0) it.copy(rect = it.rect.translate(dx, dy), hitRect = it.hitRect.translate(dx, dy)) else it
            },
            utilities = g.utilities.map {
                if (it.action == id.utility) it.copy(rect = it.rect.translate(dx, dy), hitRect = it.hitRect.translate(dx, dy)) else it
            }
        )
    }

    /**
     * Size and centre spacing scale together until the face buttons reach the target pitch.
     * Beyond that, shrink only the artwork so adjacent buttons still have distinct targets.
     */
    private fun scaleControl(
        g: TouchControlsGeometry, id: TouchControlId, ox: Float, oy: Float, s: Float, target: Float
    ): TouchControlsGeometry {
        val spacing = if (id == TouchControlId.FACE && target > 0f) {
            val round = g.buttons.filter { it.round }.map { it.rect }
            val pitch = round.flatMapIndexed { i, a ->
                round.drop(i + 1).map { b -> hypot(a.centerX - b.centerX, a.centerY - b.centerY) }
            }.minOrNull() ?: target
            max(s, (target + ROUNDING_PX) / pitch)
        } else s
        fun scaled(rect: FloatRect) = FloatRect.centered(
            ox + (rect.centerX - ox) * spacing, oy + (rect.centerY - oy) * spacing, rect.width * s, rect.height * s
        )
        fun hit(rect: FloatRect) = FloatRect.centered(
            rect.centerX, rect.centerY, max(rect.width, target), max(rect.height, target)
        )
        return g.copy(
            dpad = g.dpad?.let { if (id == TouchControlId.DPAD) it.copy(radius = max(target / 2f, it.radius * s)) else it },
            buttons = g.buttons.map { b ->
                if (id.bits and b.bit == 0) b
                else scaled(b.rect).let { rect ->
                    b.copy(rect = rect, hitRect = hit(rect))
                }
            },
            utilities = g.utilities.map { u ->
                if (u.action != id.utility) u
                else scaled(u.rect).let { rect -> u.copy(rect = rect, hitRect = hit(rect)) }
            }
        )
    }

    private class Pass(
        val d: Float,
        val scale: Float,
        val safe: FloatRect,
        val actions: List<TouchUtilityAction>,
        val utilityOnly: Boolean,
        val shoulders: Boolean,
        val touchScreen: FloatRect?,
        val exclusions: List<FloatRect>,
        val compact: Boolean = false,
        val oneHanded: Boolean = false,
        val tight: Boolean = false
    ) {
        /** Applied after fitting, so compact stays tighter than standard in a tight container too. */
        val sizeFactor = if (compact) COMPACT_FACTOR else 1f
        val margin = MARGIN_DP * d
        val gap = GAP_DP * d
        val target = MIN_TARGET_DP * d

        /** [pitch] is the distance to the next pill; the drawn pills never quite touch. */
        fun pill(action: TouchUtilityAction, left: Float, top: Float, pitch: Float = deckPillPitch): TouchUtilitySpec {
            val hit = FloatRect(left, top, left + target, top + target)
            val w = min(UTILITY_W_DP * d, pitch - DECK_PILL_GAP_DP * d)
            return TouchUtilitySpec(action, FloatRect.centered(hit.centerX, hit.centerY, w, UTILITY_H_DP * d), hit)
        }

        /** A pill-shaped button drawn centred in a hit rect of at least 48 dp per side. */
        fun slotButton(bit: Int, label: String, cx: Float, cy: Float, w: Float, h: Float) = TouchButtonSpec(
            bit, label, FloatRect.centered(cx, cy, w, h), FloatRect.centered(cx, cy, max(w, target), max(h, target)),
            round = false
        )

        /** Touch-target bounds of a [facePair] whose buttons are [a] px across. */
        fun faceHitWidth(a: Float) = max(a, target) + max(target, a * (FACE_PAIR_W - 1f))
        fun faceHitHeight(a: Float) = max(a, target) + a * (FACE_PAIR_H - 1f)

        /**
         * A above-right, B below-left, the pair centred on ([cx], [cy]). Buttons drawn smaller than
         * 48 dp get 48 dp hit rects side by side, kept inside [zone] so they never reach a neighbour.
         */
        fun facePair(cx: Float, cy: Float, a: Float, zone: FloatRect): List<TouchButtonSpec> {
            val left = cx - a * FACE_PAIR_W / 2f
            val top = cy - a * FACE_PAIR_H / 2f
            val aRect = FloatRect(left + a * (FACE_PAIR_W - 1f), top, left + a * FACE_PAIR_W, top + a)
            val bRect = FloatRect(left, top + a * (FACE_PAIR_H - 1f), left + a, top + a * FACE_PAIR_H)
            val pitch = max(target, a * (FACE_PAIR_W - 1f))
            // Each target slides within its own half of the zone before it gives up any width.
            fun hit(rect: FloatRect, hitCx: Float, from: Float, to: Float): FloatRect {
                if (a >= target) return rect
                val hitLeft = (hitCx - target / 2f).coerceAtMost(to - target).coerceAtLeast(from)
                val hitTop = (rect.centerY - target / 2f).coerceAtMost(zone.bottom - target).coerceAtLeast(zone.top)
                return FloatRect(
                    min(rect.left, hitLeft), min(rect.top, hitTop),
                    max(rect.right, min(hitLeft + target, to)), max(rect.bottom, min(hitTop + target, zone.bottom))
                )
            }
            return listOf(
                TouchButtonSpec(BTN_A, "A", aRect, hit(aRect, cx + pitch / 2f, cx, zone.right), round = true),
                TouchButtonSpec(BTN_B, "B", bRect, hit(bRect, cx - pitch / 2f, zone.left, cx), round = true)
            )
        }

        fun lerp(from: Float, to: Float, t: Float) = from + (to - from) * t.coerceIn(0f, 1f)

        val deckPillPitch = target + DECK_PILL_GAP_DP * d
        val deckPillsWidth = actions.size * deckPillPitch - DECK_PILL_GAP_DP * d

        fun portraitDeck(): TouchControlsGeometry? {
            if (oneHanded) return oneHandedCluster(TouchControlsLayout.PORTRAIT_DECK)
            if (tight) return halves(TouchControlsLayout.PORTRAIT_DECK, safe.top, columnWidth())
            val rowTop = safe.top + margin
            val pillPitch = deckPillPitch
            val pillsW = deckPillsWidth
            val pillsLeft = safe.centerX - pillsW / 2f
            val utilities = actions.mapIndexed { i, action -> pill(action, pillsLeft + i * pillPitch, rowTop) }
            if (utilityOnly) return TouchControlsGeometry(TouchControlsLayout.PORTRAIT_DECK, null, emptyList(), utilities)

            val roomy = (safe.height / d - DECK_MIN_H_DP) / (DECK_ROOMY_H_DP - DECK_MIN_H_DP)
            val baseDpad = lerp(DPAD_MIN_DP, DPAD_MAX_DP, roomy)
            val baseFace = lerp(FACE_MIN_DP, FACE_MAX_DP, roomy)
            val side = DECK_SIDE_DP * d
            val bandTop = rowTop + target + gap
            val bandBottom = safe.bottom - margin
            val fitW = (safe.width - 2 * side - 2 * gap) / ((baseDpad + baseFace * FACE_PAIR_W + START_SELECT_W_DP) * d)
            val fitH = (bandBottom - bandTop) / (baseDpad * d)
            val s = (min(scale, min(fitW, fitH)) * sizeFactor).coerceAtLeast(MIN_FIT_SCALE)

            val dpadD = baseDpad * s * d
            val face = baseFace * s * d
            val ssW = START_SELECT_W_DP * s * d
            val ssH = START_SELECT_H_DP * s * d
            val ssSlotW = max(ssW, target)

            // Small A/B have targets wider than they are drawn. Where those would run into START/SELECT,
            // the deck is spaced by targets and its margins give way.
            val drawnW = face * FACE_PAIR_W
            val hitW = faceHitWidth(face)
            val between = safe.width - 2 * (side + gap) - dpadD
            val overhangRoom = gap + min(0f, between - drawnW - ssSlotW) / 2f
            val byTarget = compact || (hitW - drawnW) / 2f > overhangRoom
            val pairW = if (byTarget) hitW else drawnW
            val spacing = if (byTarget) min(1f, 1f + (between - hitW - ssSlotW) / (2 * (side + gap))) else 1f
            if (spacing < MIN_DECK_SPACING) return null
            val edge = side * spacing
            val clusterGap = gap * spacing

            // START/SELECT share the gap between the clusters: side by side when it is wide enough.
            val gapLeft = safe.left + edge + dpadD + clusterGap
            val gapRight = safe.right - edge - pairW - clusterGap
            val x = (gapLeft + gapRight) / 2f
            val sideBySide = gapRight - gapLeft >= 2 * ssSlotW + gap
            val ssHalfW = if (sideBySide) ssSlotW + gap / 2f else ssSlotW / 2f

            // Compact clusters sit lower and move into whatever room START/SELECT leave.
            val inward = if (compact) {
                min(COMPACT_INWARD_DP * d, (gapRight - gapLeft) / 2f - ssHalfW).coerceAtLeast(0f)
            } else 0f
            val cy = if (compact) bandBottom - dpadD / 2f else (bandTop + bandBottom) / 2f
            val dpad = TouchDpadSpec(safe.left + edge + inward + dpadD / 2f, cy, dpadD / 2f)
            val buttons = ArrayList<TouchButtonSpec>()
            buttons += facePair(
                safe.right - edge - inward - pairW / 2f, cy, face,
                FloatRect(x + ssHalfW, rowTop + target, safe.right, safe.bottom)
            )
            if (sideBySide) {
                val y = bandBottom - target / 2f
                val offset = (ssSlotW + gap) / 2f
                buttons += slotButton(BTN_SELECT, "SELECT", x - offset, y, ssW, ssH)
                buttons += slotButton(BTN_START, "START", x + offset, y, ssW, ssH)
            } else {
                buttons += slotButton(BTN_SELECT, "SELECT", x, bandBottom - target * 1.5f, ssW, ssH)
                buttons += slotButton(BTN_START, "START", x, bandBottom - target / 2f, ssW, ssH)
            }

            // Shoulders flank the pill row and give way to it when the deck is narrow.
            val shoulderRoom = max(0f, (safe.width - pillsW) / 2f - margin - DECK_PILL_GAP_DP * d)
            val shW = min(SHOULDER_W_DP * s * d, shoulderRoom)
            val shH = SHOULDER_H_DP * s * d
            // On the narrowest decks the 48 dp target borrows from the margins, never from a pill.
            val shoulderSpace = max(0f, (safe.width - pillsW) / 2f - d)
            val shSlotW = max(shW, min(target, shoulderSpace))
            val shMargin = min(margin, max(0f, shoulderSpace - shSlotW))
            val rowCy = rowTop + target / 2f
            fun shoulder(bit: Int, label: String, cx: Float) = TouchButtonSpec(
                bit, label, FloatRect.centered(cx, rowCy, shW, shH), FloatRect.centered(cx, rowCy, shSlotW, target),
                round = false
            )
            buttons += shoulder(BTN_L, "L", safe.left + shMargin + shSlotW / 2f)
            buttons += shoulder(BTN_R, "R", safe.right - shMargin - shSlotW / 2f)
            return TouchControlsGeometry(TouchControlsLayout.PORTRAIT_DECK, dpad, buttons, utilities)
        }

        fun pillarbox(video: RectPx?): TouchControlsGeometry? {
            if (video == null) return cornerAnchored()
            val left = FloatRect(safe.left, safe.top, min(video.left.toFloat(), safe.right), safe.bottom)
            val right = FloatRect(max(video.right.toFloat(), safe.left), safe.top, safe.right, safe.bottom)
            if (min(left.width, right.width) < MIN_GUTTER_DP * d) return cornerAnchored()
            return columns(TouchControlsLayout.LANDSCAPE_PILLARBOX, left, right)
        }

        fun columnWidth(widthScale: Float = 1f) = min(COLUMN_DP * widthScale * d, safe.width / 2f)

        /** Two columns of the safe area, each [w] wide, from [top] to its bottom edge. */
        fun halves(layout: TouchControlsLayout, top: Float, w: Float, utilityPillsAtBottom: Boolean = false) = columns(
            layout,
            FloatRect(safe.left, top, safe.left + w, safe.bottom),
            FloatRect(safe.right - w, top, safe.right, safe.bottom),
            utilityPillsAtBottom
        )

        /** Fills exactly what the glance HUD leaves free on either side. */
        fun tabletop(): TouchControlsGeometry? {
            val deck = RectPx(safe.left.toInt(), safe.top.toInt(), safe.right.toInt(), safe.bottom.toInt())
            return halves(TouchControlsLayout.TABLETOP_SPLIT_DECK, safe.top, hudRect(deck, d).left - safe.left)
        }

        /** Outer bottom corners, with a height set by the dp specs rather than the window. */
        fun cornerAnchored(): TouchControlsGeometry? {
            if (oneHanded) return oneHandedCluster(TouchControlsLayout.CORNER_ANCHORED_BOUNDED)
            val full = columnWidth(max(1f, scale))
            fun naturalHeight(w: Float) = columnFixedHeight() + columnBaseDpad(w) * scale * d
            val covering = touchScreen?.takeIf { screen ->
                screen.bottom > safe.bottom - naturalHeight(full) && screen.top < safe.bottom &&
                    (screen.left < safe.left + full || screen.right > safe.right - full)
            }
            val minHeight = columnFixedHeight() + DPAD_MIN_DP * MIN_SCALE * d
            val above = covering?.takeIf { it.top - safe.top >= minHeight }
            val beside = covering?.takeIf { above == null && it.left - safe.left >= 2 * MIN_GUTTER_DP * d }
            val bottom = above?.top ?: safe.bottom
            val right = beside?.let { min(it.left, safe.right) } ?: safe.right
            val w = min(full, (right - safe.left) / 2f)
            var top = max(safe.top, bottom - naturalHeight(w))
            // Moved inward, the right column can reach the centred HUD; start the whole stack below it.
            if (beside != null) for (e in exclusions) {
                if (e.intersects(FloatRect(safe.left, top, right, bottom)) && bottom - e.bottom >= minHeight) top = e.bottom
            }
            return columns(
                TouchControlsLayout.CORNER_ANCHORED_BOUNDED,
                FloatRect(safe.left, top, safe.left + w, bottom),
                FloatRect(right - w, top, right, bottom),
                utilityPillsAtBottom = utilityOnly
            )
        }

        // Margins plus the pill, shoulder (if any) and START/SELECT rows, each one 48 dp target tall.
        fun columnFixedHeight() = if (shoulders) 2 * margin + 3 * gap + 3 * target else 2 * margin + 2 * gap + 2 * target

        fun columnRoominess(widthPx: Float) = (widthPx / d - COLUMN_TIGHT_DP) / (COLUMN_DP - COLUMN_TIGHT_DP)
        fun columnBaseDpad(widthPx: Float) = lerp(DPAD_MIN_DP, DPAD_MAX_DP, columnRoominess(widthPx))

        /**
         * Two outer columns, each stacked top to bottom: utility pills, shoulder, D-pad or A/B,
         * then SELECT (left) or START (right). Nothing is placed between the columns. Where that stack
         * would crush the D-pad, standard uses [tightColumns] and compact gives way to it.
         */
        fun columns(
            layout: TouchControlsLayout,
            left: FloatRect,
            right: FloatRect,
            utilityPillsAtBottom: Boolean = false
        ): TouchControlsGeometry? {
            if (oneHanded) return oneHandedColumn(layout, left, right)
            if (tight) return tightColumns(layout, left, right)
            if (utilityOnly) {
                val top = if (utilityPillsAtBottom) left.bottom - margin - target else left.top + margin
                return TouchControlsGeometry(layout, null, emptyList(), columnPills(left, right, top))
            }

            val colW = min(left.width, right.width)
            val colH = min(left.height, right.height)
            val baseDpad = columnBaseDpad(colW)
            val baseFace = lerp(FACE_MIN_DP, FACE_MAX_DP, columnRoominess(colW))
            val widest = max(max(baseDpad, baseFace * FACE_PAIR_W), SHOULDER_W_DP)
            val fitW = (colW - 2 * COLUMN_EDGE_DP * d) / (widest * d)

            // A column too short to stack every row without overlap (an unfolded foldable's portrait
            // deck) puts the shoulder beside the pills. Compact does so as soon as it hits the size floor.
            val pillsW = 2 * target + gap
            val sharedSlot = colW - 2 * margin - pillsW - gap
            val stackedPad = colH - columnFixedHeight()
            if (colW < 2 * target || (sharedSlot < target && stackedPad < MIN_STACKED_PAD_DP * d)) {
                return if (compact) null else tightColumns(layout, left, right)
            }
            val floorPad = baseDpad * MIN_FIT_SCALE * d
            val sharesRow = sharedSlot >= target && floorPad > if (compact) stackedPad else stackedPad + 2 * gap - d
            val fixedH = columnFixedHeight() - if (sharesRow) target + gap else 0f

            val fitH = (colH - fixedH) / (baseDpad * d)
            val s = (min(scale, min(fitW, fitH)) * sizeFactor).coerceAtLeast(MIN_FIT_SCALE)

            // At the size floor the pad may use the row gaps, but never the rows beyond them.
            val dpadD = min(baseDpad * s * d, colH - fixedH + 2 * gap - d).coerceAtLeast(0f)
            val face = baseFace * s * d
            val shW = min(SHOULDER_W_DP * s * d, if (sharesRow) sharedSlot else colW)
            val shH = SHOULDER_H_DP * s * d
            val ssW = START_SELECT_W_DP * s * d
            val ssH = START_SELECT_H_DP * s * d

            // Compact columns drop to the bottom edge and shift toward the centre within their column.
            val top = if (compact) max(left.top, left.bottom - fixedH - dpadD) else left.top
            val inward = if (compact) {
                val widestHit = max(max(dpadD, faceHitWidth(face)), max(shW, target))
                min(COMPACT_INWARD_DP * d, (colW - widestHit) / 2f - COLUMN_EDGE_DP * d).coerceAtLeast(0f)
            } else 0f
            val leftCx = left.centerX + inward
            val rightCx = right.centerX - inward

            val shoulderCy = top + margin + target / 2f + if (sharesRow || !shoulders) 0f else target + gap
            val besidePills = margin + pillsW + gap + max(shW, target) / 2f
            val startSelectCy = left.bottom - margin - target / 2f
            val clusterCy = (shoulderCy + target / 2f + startSelectCy - target / 2f) / 2f
            val faceZone = right.copy(top = shoulderCy + target / 2f, bottom = startSelectCy - target / 2f)
            val buttons = facePair(rightCx, clusterCy, face, faceZone) + listOf(
                slotButton(BTN_L, "L", if (sharesRow) left.left + besidePills else leftCx, shoulderCy, shW, shH),
                slotButton(BTN_R, "R", if (sharesRow) right.right - besidePills else rightCx, shoulderCy, shW, shH),
                slotButton(BTN_SELECT, "SELECT", leftCx, startSelectCy, ssW, ssH),
                slotButton(BTN_START, "START", rightCx, startSelectCy, ssW, ssH)
            )
            return TouchControlsGeometry(
                layout, TouchDpadSpec(leftCx, clusterCy, dpadD / 2f), buttons, columnPills(left, right, top + margin)
            )
        }

        /**
         * [columns] for a container too short or narrow for them: the rows are paired up beside each
         * other above the D-pad and A/B, or stacked one to a row where that gives larger targets.
         * Every control gets its own cell and shrinks into it, so nothing overlaps at any size.
         */
        fun tightColumns(layout: TouchControlsLayout, left: FloatRect, right: FloatRect): TouchControlsGeometry {
            val w = min(left.width, right.width)
            val h = min(left.height, right.height)
            val (leftActions, rightActions) = splitActions()

            // Stacked, a column needs its rows plus either A above B or a D-pad of 1.5 rows.
            val stackRows = if (utilityOnly) 2f else max(rightActions.size + 4f, 5.5f)
            val stackedH = min(target, h / stackRows)
            // A quarter pixel absorbs the rounding of the column itself.
            val paired = w / 2f + 0.25f >= min(stackedH, w)
            val rowH = if (paired) min(target, h / 3f) else stackedH
            val cellW = if (paired) min(w / 2f, target + gap) else w

            val padSpec = DPAD_MIN_DP * scale * d
            val rows = if (paired) 2 else 4
            val mainH = max(min(w, padSpec), if (paired) rowH else 2 * rowH)
            val rowGap = min(gap, max(0f, h - rows * rowH - mainH) / (rows + 2))
            fun rowTop(row: Int) = left.top + rowGap + row * (rowH + rowGap)
            // Measured from the next row, so rows without a gap share an edge exactly.
            fun rowBottom(row: Int) = rowTop(row + 1) - rowGap

            /** Cell [i] of a column's utility pills followed by its two buttons. */
            fun cell(column: FloatRect, pills: Int, i: Int, wide: Float): FloatRect {
                val row = if (!paired) i else if (i < pills) 0 else 1
                val side = when {
                    !paired -> 0f
                    // A lone pill keeps to the outer edge, like the shoulder below it.
                    i < pills && pills == 1 -> if (column === left) -0.5f else 0.5f
                    else -> (if (i < pills) i else i - pills) - 0.5f
                }
                val hit = FloatRect.centered(column.centerX + side * cellW, 0f, min(max(wide, target), cellW), 0f)
                return FloatRect(
                    max(hit.left, if (side > 0f) column.centerX else column.left), rowTop(row),
                    min(hit.right, if (side < 0f) column.centerX else column.right), rowBottom(row)
                )
            }
            fun drawn(hit: FloatRect, wide: Float, high: Float) = FloatRect.centered(
                hit.centerX, hit.centerY,
                min(wide, max(hit.width - DECK_PILL_GAP_DP * d, hit.width / 2f)), high
            ).let { it.copy(top = max(it.top, hit.top), bottom = min(it.bottom, hit.bottom)) }
            fun pills(column: FloatRect, own: List<TouchUtilityAction>) = own.mapIndexed { i, action ->
                val hit = cell(column, own.size, i, target)
                TouchUtilitySpec(action, drawn(hit, UTILITY_W_DP * d, UTILITY_H_DP * d), hit)
            }
            val utilities = pills(left, leftActions) + pills(right, rightActions)
            if (utilityOnly) return TouchControlsGeometry(layout, null, emptyList(), utilities)

            fun button(bit: Int, label: String, column: FloatRect, pills: Int, i: Int, wide: Float, high: Float) =
                cell(column, pills, pills + i, wide * scale * d).let { hit ->
                    TouchButtonSpec(bit, label, drawn(hit, wide * scale * d, high * scale * d), hit, round = false)
                }
            val nLeft = leftActions.size
            val nRight = rightActions.size
            // Shoulders sit on the outer edge when they share a row, and above START/SELECT otherwise.
            val rSlot = if (paired) 1 else 0
            val buttons = listOf(
                button(BTN_L, "L", left, nLeft, 0, SHOULDER_W_DP, SHOULDER_H_DP),
                button(BTN_R, "R", right, nRight, rSlot, SHOULDER_W_DP, SHOULDER_H_DP),
                button(BTN_SELECT, "SELECT", left, nLeft, 1, START_SELECT_W_DP, START_SELECT_H_DP),
                button(BTN_START, "START", right, nRight, 1 - rSlot, START_SELECT_W_DP, START_SELECT_H_DP)
            )

            /** What is left of [column] below its rows. */
            fun main(column: FloatRect, pills: Int): FloatRect {
                val lastRow = if (paired) 1 else pills + 1
                return column.copy(top = rowBottom(lastRow), bottom = column.top + h)
            }
            val padZone = main(left, nLeft)
            val padRoom = min(padZone.width, padZone.height)
            val dpadD = min(padSpec, padRoom - 2 * min(TIGHT_EDGE_DP * d, padRoom / 8f))
            val faceZone = main(right, nRight)
            val edge = min(TIGHT_EDGE_DP * d, min(faceZone.width, faceZone.height) / 8f)
            val faceSpec = FACE_MIN_DP * scale * d
            val face = if (paired) {
                val a = min(
                    faceSpec,
                    min((faceZone.width - 2 * edge) / FACE_PAIR_W, (faceZone.height - 2 * edge) / FACE_PAIR_H)
                )
                facePair(faceZone.centerX, faceZone.centerY, a, faceZone)
            } else {
                val cellH = min(faceZone.height / 2f, target + gap)
                val a = min(faceSpec, min(faceZone.width, cellH) - 2 * edge)
                val shift = min((faceZone.width - a) / 2f - edge, a / 2f)
                val cy = faceZone.centerY
                fun stacked(bit: Int, label: String, x: Float, y: Float, hit: FloatRect) =
                    TouchButtonSpec(bit, label, FloatRect.centered(x, y, a, a), hit, round = true)
                listOf(
                    stacked(BTN_A, "A", faceZone.centerX + shift, cy - cellH / 2f, faceZone.copy(top = max(cy - cellH, faceZone.top), bottom = cy)),
                    stacked(BTN_B, "B", faceZone.centerX - shift, cy + cellH / 2f, faceZone.copy(top = cy, bottom = min(cy + cellH, faceZone.bottom)))
                )
            }
            return TouchControlsGeometry(
                layout, TouchDpadSpec(padZone.centerX, padZone.centerY, dpadD / 2f), face + buttons, utilities
            )
        }

        /** The pills of the left and the right column, each in left-to-right order. */
        fun splitActions() =
            actions.partition { it == TouchUtilityAction.COMPANION || it == TouchUtilityAction.PAUSE_SAVE }

        fun columnPills(left: FloatRect, right: FloatRect, pillTop: Float): List<TouchUtilitySpec> {
            val (leftActions, rightActions) = splitActions()
            // Two 48 dp pills fit a 96 dp column; under 120 they share out what is left evenly, so in
            // any pillarbox gutter the inner pill's outline and pulse ring stay clear of the video.
            val spare = max(0f, min(left.width, right.width) - 2 * target)
            val roomy = spare >= 2 * margin + gap
            val edge = if (roomy) margin else spare / 3f
            val pillPitch = target + if (roomy) gap else edge
            return leftActions.mapIndexed { i, action ->
                pill(action, left.left + edge + i * pillPitch, pillTop, pillPitch)
            } + rightActions.mapIndexed { i, action ->
                pill(action, right.right - edge - target - (rightActions.size - 1 - i) * pillPitch, pillTop, pillPitch)
            }
        }

        /** The one-handed scale that fits, or null when it would shrink below a usable size. */
        fun oneHandedScale(vararg fits: Float): Float? =
            min(scale * COMPACT_FACTOR, fits.min()).takeIf { it >= MIN_ONE_HANDED_SCALE }

        /**
         * Everything in the bottom-right corner: a row of pills, the D-pad beside A/B, then
         * L / SELECT / START / R.
         */
        fun oneHandedCluster(layout: TouchControlsLayout): TouchControlsGeometry? {
            val fixedH = 2 * margin + 2 * target + 2 * gap
            val faceStagger = FACE_MIN_DP * (FACE_PAIR_W - 1f)
            val roomW = (safe.width - 2 * margin - gap) / d
            // One bound per regime of faceHitWidth: both dimensions at 48 dp, only the hit width, neither.
            val s = oneHandedScale(
                (safe.height - fixedH) / (DPAD_MIN_DP * d),
                (roomW - 2 * MIN_TARGET_DP) / DPAD_MIN_DP,
                (roomW - MIN_TARGET_DP) / (DPAD_MIN_DP + faceStagger),
                roomW / (DPAD_MIN_DP + FACE_MIN_DP * FACE_PAIR_W)
            ) ?: return null

            val dpadD = DPAD_MIN_DP * s * d
            val face = FACE_MIN_DP * s * d
            val pairW = faceHitWidth(face)
            val w = max(max(dpadD + gap + pairW, 4 * target + 3 * gap), deckPillsWidth)
            val right = safe.right - margin
            val left = right - w
            val pillTop = safe.bottom - fixedH - dpadD + margin
            val mainTop = pillTop + target + gap
            val cy = mainTop + dpadD / 2f
            val rowCy = safe.bottom - margin - target / 2f
            val shSlotW = (w - 2 * target - 3 * gap) / 2f
            val shW = min(SHOULDER_W_DP * s * d, shSlotW)
            val shH = SHOULDER_H_DP * s * d
            val ssW = min(START_SELECT_W_DP * s * d, target)
            val ssH = START_SELECT_H_DP * s * d
            val selectCx = left + shSlotW + gap + target / 2f
            val buttons = facePair(
                right - pairW / 2f, cy, face, FloatRect(left + dpadD + gap / 2f, mainTop, safe.right, mainTop + dpadD)
            ) + listOf(
                slotButton(BTN_L, "L", left + shSlotW / 2f, rowCy, shW, shH),
                slotButton(BTN_SELECT, "SELECT", selectCx, rowCy, ssW, ssH),
                slotButton(BTN_START, "START", selectCx + target + gap, rowCy, ssW, ssH),
                slotButton(BTN_R, "R", right - shSlotW / 2f, rowCy, shW, shH)
            )
            val pillsLeft = right - deckPillsWidth
            val utilities = actions.mapIndexed { i, action -> pill(action, pillsLeft + i * deckPillPitch, pillTop) }
            return TouchControlsGeometry(layout, TouchDpadSpec(left + dpadD / 2f, cy, dpadD / 2f), buttons, utilities)
        }

        /**
         * Every gameplay control stacked in the right column: L / R, D-pad, A/B, SELECT / START.
         * The utility pills keep their usual columns; a gutter has no room for all of them.
         */
        fun oneHandedColumn(layout: TouchControlsLayout, left: FloatRect, right: FloatRect): TouchControlsGeometry? {
            val fixedH = 2 * margin + 3 * target + 4 * gap
            val roomH = (right.height - fixedH) / d
            val roomW = right.width / d - 2 * COLUMN_EDGE_DP
            val faceStagger = FACE_MIN_DP * (FACE_PAIR_H - 1f)
            val s = oneHandedScale(
                (roomH - MIN_TARGET_DP) / (DPAD_MIN_DP + faceStagger),
                roomH / (DPAD_MIN_DP + FACE_MIN_DP * FACE_PAIR_H),
                roomW / DPAD_MIN_DP,
                (roomW - MIN_TARGET_DP) / (FACE_MIN_DP * (FACE_PAIR_W - 1f)),
                roomW / (FACE_MIN_DP * FACE_PAIR_W)
            ) ?: return null

            val dpadD = DPAD_MIN_DP * s * d
            val face = FACE_MIN_DP * s * d
            val pairH = faceHitHeight(face)
            val cx = right.centerX
            val pillTop = right.bottom - fixedH - dpadD - pairH + margin
            val shoulderCy = pillTop + target + gap + target / 2f
            val dpadTop = shoulderCy + target / 2f + gap
            val faceTop = dpadTop + dpadD + gap
            val startSelectCy = right.bottom - margin - target / 2f
            val shW = min(SHOULDER_W_DP * s * d, (roomW * d - gap) / 2f)
            val shH = SHOULDER_H_DP * s * d
            val shOffset = (max(shW, target) + gap) / 2f
            val ssW = min(START_SELECT_W_DP * s * d, target)
            val ssH = START_SELECT_H_DP * s * d
            val ssOffset = (target + gap) / 2f
            val buttons = facePair(
                cx, faceTop + pairH / 2f, face, right.copy(top = faceTop - gap / 2f, bottom = faceTop + pairH + gap / 2f)
            ) + listOf(
                slotButton(BTN_L, "L", cx - shOffset, shoulderCy, shW, shH),
                slotButton(BTN_R, "R", cx + shOffset, shoulderCy, shW, shH),
                slotButton(BTN_SELECT, "SELECT", cx - ssOffset, startSelectCy, ssW, ssH),
                slotButton(BTN_START, "START", cx + ssOffset, startSelectCy, ssW, ssH)
            )
            return TouchControlsGeometry(
                layout, TouchDpadSpec(cx, dpadTop + dpadD / 2f, dpadD / 2f), buttons, columnPills(left, right, pillTop)
            )
        }
    }
}

/**
 * Floating-stick response. [diagonalBias] sets how wide the diagonal sectors are: 0 is pure 4-way,
 * 0.5 gives eight equal 45 degree sectors (the fixed D-pad's behaviour), 1 is diagonals only.
 */
data class FloatingStickConfig(val diagonalBias: Float = DEFAULT_DIAGONAL_BIAS, val deadzone: Float = DEFAULT_DEADZONE) {
    companion object {
        const val DEFAULT_DIAGONAL_BIAS = 0.5f
        const val MAX_DIAGONAL_BIAS = 0.8f
        const val DEFAULT_DEADZONE = 0.2f

        fun clampBias(bias: Float) =
            if (bias.isFinite()) bias.coerceIn(0f, MAX_DIAGONAL_BIAS) else DEFAULT_DIAGONAL_BIAS
    }
}

/** Analog deflection, each axis -1..1 (+y is down), rescaled so it starts at 0 at the dead zone's edge. */
data class StickVector(val x: Float, val y: Float) {
    companion object { val ZERO = StickVector(0f, 0f) }
}

object FloatingStickMath {
    /** Stick travel as a fraction of the D-pad radius; a thumb pivots less than it slides. */
    const val TRAVEL = 0.75f

    fun vector(dx: Float, dy: Float, radius: Float, deadzone: Float = FloatingStickConfig.DEFAULT_DEADZONE): StickVector {
        val distance = hypot(dx, dy)
        if (!distance.isFinite() || !(radius > 0f)) return StickVector.ZERO
        val dead = deadzone.coerceIn(0f, 0.95f)
        val travel = distance / radius
        if (distance == 0f || travel < dead) return StickVector.ZERO
        val magnitude = ((travel - dead) / (1f - dead)).coerceAtMost(1f)
        return StickVector(dx / distance * magnitude, dy / distance * magnitude)
    }

    /** Directions held for a deflection; see [FloatingStickConfig.diagonalBias] for the sectors. */
    fun mask(dx: Float, dy: Float, radius: Float, config: FloatingStickConfig = FloatingStickConfig()): Int {
        val distance = hypot(dx, dy)
        if (!distance.isFinite() || !(radius > 0f) || distance == 0f || distance < radius * config.deadzone) return 0
        val horizontal = if (dx < 0f) BTN_LEFT else BTN_RIGHT
        val vertical = if (dy < 0f) BTN_UP else BTN_DOWN
        val fromHorizontal = Math.toDegrees(atan2(abs(dy).toDouble(), abs(dx).toDouble()))
        val diagonalHalfWidth = 45.0 * FloatingStickConfig.clampBias(config.diagonalBias)
        return when {
            abs(fromHorizontal - 45.0) < diagonalHalfWidth -> horizontal or vertical
            fromHorizontal < 45.0 -> horizontal
            else -> vertical
        }
    }
}

/** The live floating stick, for drawing: its anchor and where the thumb is. */
data class FloatingStickState(val anchorX: Float, val anchorY: Float, val thumbX: Float, val thumbY: Float)

/**
 * [claimSequence] is what `onTouchEvent` should return. [utilityAction] is set on the release that
 * activates a utility pill.
 */
data class TouchPointerResult(
    val claimSequence: Boolean,
    val mask: Int,
    val utilityAction: TouchUtilityAction? = null
)

/**
 * Per-pointer ownership for one touch sequence (adaptive plan section 4.2 #2). A sequence is
 * claimed only when its first pointer lands on a control, so touches on empty space fall through
 * to the views underneath. Each pointer keeps the role it went down with: a D-pad pointer steers
 * by angle wherever it slides, a button pointer presses whichever button it is over, and a utility
 * pointer fires its action only if it is released without ever leaving its pill.
 *
 * The D-pad has one owner at a time, like a physical pad: the newest pointer on it steers, and
 * lifting that pointer hands the pad back to the one before.
 * With [floatingStick] set and a [TouchControlsGeometry.stickZone], a touch in the zone that misses
 * every button becomes a stick anchored where it landed. The anchor trails a thumb that outruns its
 * travel, so reversing direction responds at once, and disappears on release.
 */
class TouchPointerTracker(
    var geometry: TouchControlsGeometry = TouchControlsGeometry.EMPTY,
    var ergonomics: TouchErgonomicsConfig = TouchErgonomicsConfig()
) {
    private enum class Role { NONE, DPAD, BUTTON, UTILITY }

    private class Pointer(val role: Role, val utility: TouchUtilityAction?, var x: Float, var y: Float) {
        var armed = utility != null
        var anchorX = x
        var anchorY = y
    }

    private val pointers = LinkedHashMap<Int, Pointer>()

    /** Null keeps the fixed D-pad. */
    var floatingStick: FloatingStickConfig? = null

    private val floating get() = floatingStick != null && geometry.stickZone != null

    val stickState: FloatingStickState?
        get() = if (!floating) null else pointers.values.firstOrNull { it.role == Role.DPAD }
            ?.let { FloatingStickState(it.anchorX, it.anchorY, it.x, it.y) }

    var isSequenceClaimed = false
        private set

    val mask: Int
        get() {
            val dpad = geometry.dpad
            val owner = pointers.values.lastOrNull { it.role == Role.DPAD }
            val stick = floatingStick.takeIf { floating }
            var bits = if (dpad == null || owner == null) 0 else if (stick != null) {
                FloatingStickMath.mask(
                    owner.x - owner.anchorX, owner.y - owner.anchorY, dpad.radius * FloatingStickMath.TRAVEL, stick
                )
            } else TouchDpadInputResolver.steer(
                owner.x - dpad.centerX, owner.y - dpad.centerY, dpad.radius,
                ergonomics.dpadDeadzoneFraction, ergonomics.diagonalBiasDegrees
            )
            for (p in pointers.values) if (p.role == Role.BUTTON) bits = bits or (buttonAt(p.x, p.y)?.bit ?: 0)
            return TouchDpadInputResolver.withoutOpposites(bits)
        }

    /** Utility pills currently held by a pointer that can still activate them. */
    val pressedUtilities: Set<TouchUtilityAction>
        get() = pointers.values.mapNotNullTo(LinkedHashSet<TouchUtilityAction>()) { p -> p.utility.takeIf { p.armed } }

    fun onDown(pointerId: Int, x: Float, y: Float): TouchPointerResult {
        pointers.clear()
        val pointer = classify(x, y)
        isSequenceClaimed = pointer.role != Role.NONE
        if (isSequenceClaimed) pointers[pointerId] = pointer
        return result()
    }

    fun onPointerDown(pointerId: Int, x: Float, y: Float): TouchPointerResult {
        if (isSequenceClaimed) pointers[pointerId] = classify(x, y)
        return result()
    }

    fun onMove(pointerId: Int, x: Float, y: Float): TouchPointerResult {
        pointers[pointerId]?.let { p ->
            p.x = x
            p.y = y
            if (p.role == Role.DPAD && floating) trailAnchor(p)
            if (p.armed && !isOverUtility(p.utility, x, y)) p.armed = false
        }
        return result()
    }

    fun onPointerUp(pointerId: Int, x: Float, y: Float): TouchPointerResult = release(pointerId, x, y, last = false)

    fun onUp(pointerId: Int, x: Float, y: Float): TouchPointerResult = release(pointerId, x, y, last = true)

    fun onCancel(): TouchPointerResult {
        val wasClaimed = isSequenceClaimed
        reset()
        return TouchPointerResult(wasClaimed, 0)
    }

    fun reset(): TouchPointerResult {
        pointers.clear()
        isSequenceClaimed = false
        return TouchPointerResult(false, 0)
    }

    private fun trailAnchor(p: Pointer) {
        val travel = (geometry.dpad ?: return).radius * FloatingStickMath.TRAVEL
        val dx = p.x - p.anchorX
        val dy = p.y - p.anchorY
        val distance = hypot(dx, dy)
        if (distance <= travel) return
        val excess = 1f - travel / distance
        p.anchorX += dx * excess
        p.anchorY += dy * excess
    }

    private fun release(pointerId: Int, x: Float, y: Float, last: Boolean): TouchPointerResult {
        val wasClaimed = isSequenceClaimed
        val p = pointers.remove(pointerId)
        val fired = if (p != null && p.armed && isOverUtility(p.utility, x, y)) p.utility else null
        if (last) reset()
        return TouchPointerResult(wasClaimed, mask, fired)
    }

    private fun result() = TouchPointerResult(isSequenceClaimed, mask)

    /** A drawn button beats a padded target; where two overlap, the nearer centre wins. */
    private fun buttonAt(x: Float, y: Float): TouchButtonSpec? =
        nearest(x, y) { it.rect } ?: nearest(x, y) { it.hitRect }

    private inline fun nearest(x: Float, y: Float, area: (TouchButtonSpec) -> FloatRect): TouchButtonSpec? {
        var best: TouchButtonSpec? = null
        var bestDistance = Float.MAX_VALUE
        for (b in geometry.buttons) {
            val box = area(b)
            val inside = if (b.round) {
                val radius = min(box.width, box.height) / 2f
                radius > 0f && hypot(x - box.centerX, y - box.centerY) <= radius
            } else {
                box.contains(x, y)
            }
            if (!inside) continue
            val distance = hypot(x - b.rect.centerX, y - b.rect.centerY)
            if (distance < bestDistance) { best = b; bestDistance = distance }
        }
        return best
    }

    private fun isOverUtility(action: TouchUtilityAction?, x: Float, y: Float) =
        action != null && geometry.utility(action)?.hitRect?.contains(x, y) == true

    // The D-pad's slop ring ranks last so it never steals a touch aimed at a neighbouring control, and
    // stops at the video or glance HUD beside it: only a pointer that already owns the pad may steer
    // from there.
    private fun classify(x: Float, y: Float): Pointer {
        val dpad = geometry.dpad
        val dpadDistance = dpad?.let { hypot(x - it.centerX, y - it.centerY) }
        val utility = geometry.utilities.firstOrNull { it.hitRect.contains(x, y) }?.action
        val role = when {
            floating -> when {
                buttonAt(x, y) != null -> Role.BUTTON
                utility != null -> Role.UTILITY
                pointers.values.any { it.role == Role.DPAD } -> Role.NONE // one stick at a time
                // The drawn stick is always usable; its slop ring yields to whatever is excluded.
                dpad != null && dpadDistance != null && dpadDistance <= dpad.radius * FloatingStickMath.TRAVEL -> Role.DPAD
                geometry.isBlocked(x, y) -> Role.NONE
                dpad != null && dpadDistance != null &&
                    dpadDistance <= dpad.radius * TouchControlsLayoutEngine.DPAD_SLOP -> Role.DPAD
                geometry.stickZone?.contains(x, y) == true -> Role.DPAD
                else -> Role.NONE
            }
            dpad != null && dpadDistance != null && dpadDistance <= dpad.radius -> Role.DPAD
            buttonAt(x, y) != null -> Role.BUTTON
            utility != null -> Role.UTILITY
            // No drawn control or target covers an excluded area unless the user put it on the DS touch screen.
            geometry.isBlocked(x, y) -> Role.NONE
            dpad != null && dpadDistance != null && dpadDistance <= dpad.radius * TouchControlsLayoutEngine.DPAD_SLOP ->
                Role.DPAD
            else -> Role.NONE
        }
        return Pointer(role, utility.takeIf { role == Role.UTILITY }, x, y)
    }
}
