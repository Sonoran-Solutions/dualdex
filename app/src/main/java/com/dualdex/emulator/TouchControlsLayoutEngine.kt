package com.dualdex.emulator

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
import com.dualdex.emulator.InputManager.Companion.BTN_L2
import com.dualdex.emulator.InputManager.Companion.BTN_LEFT
import com.dualdex.emulator.InputManager.Companion.BTN_R
import com.dualdex.emulator.InputManager.Companion.BTN_R2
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

/** [rect] is the 48 x 36 dp visual pill; [hitRect] is its 48 x 48 dp touch target. */
data class TouchUtilitySpec(val action: TouchUtilityAction, val rect: FloatRect, val hitRect: FloatRect)

/** Where a floating stick may spawn: [rect] minus [blocked]; see [TouchControlsGeometry.blocked]. */
data class TouchStickZone(val rect: FloatRect, val blocked: List<FloatRect> = emptyList()) {
    fun contains(x: Float, y: Float) = rect.contains(x, y) && blocked.none { it.contains(x, y) }
}

/** [layout] is the layout actually used, which differs from the request after a fallback. */
data class TouchControlsGeometry(
    val layout: TouchControlsLayout,
    val dpad: TouchDpadSpec?,
    val buttons: List<TouchButtonSpec>,
    val utilities: List<TouchUtilitySpec>,
    /** Per-control opacity overrides; absent controls follow the global opacity. */
    val opacities: Map<TouchControlId, Float> = emptyMap(),
    /** Non-null only in floating-stick mode. */
    val stickZone: TouchStickZone? = null,
    /** Areas that keep their own touches: docked companion, DS touch screen, HUD, hinge. */
    val blocked: List<FloatRect> = emptyList()
) {
    fun isBlocked(x: Float, y: Float) = blocked.any { it.contains(x, y) }

    fun utility(action: TouchUtilityAction) = utilities.firstOrNull { it.action == action }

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
    val console: TouchConsoleProfile = TouchConsoleProfile.GBA,
    val customLayout: TouchCustomLayout = TouchCustomLayout.DEFAULT,
    val floatingStick: Boolean = false,
    /** Areas the stick and the D-pad's slop must leave alone, such as a docked companion pane. */
    val passThroughRects: List<RectPx> = emptyList(),
    /** Areas no control may cover; see [touchExclusions]. A fold crease can be zero pixels thick. */
    val exclusions: List<RectPx> = emptyList()
) {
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

    /** Width of each outer cluster column in the tabletop and corner-anchored layouts. */
    const val COLUMN_DP = 180f

    /** Narrowest pillarbox gutter that still holds a minimum-scale cluster. */
    const val MIN_GUTTER_DP = 112f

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

    // Only reached in containers far smaller than any supported pane.
    private const val MIN_FIT_SCALE = 0.4f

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
        val safe = request.safeRect
        if (safe.width <= 0f || safe.height <= 0f) return TouchControlsGeometry.EMPTY
        val pass = Pass(
            d = request.effectiveDensity,
            scale = clampScale(request.scale),
            safe = safe,
            actions = utilityActions(request.rewindAvailable),
            utilityOnly = request.utilityOnly,
            console = request.console,
            touchScreen = request.console.touchScreenRect(request.videoViewport),
            exclusions = request.exclusions.map { it.toFloatRect() }
        )
        val base = when (request.layout) {
            TouchControlsLayout.PORTRAIT_DECK -> pass.portraitDeck()
            TouchControlsLayout.LANDSCAPE_PILLARBOX -> pass.pillarbox(request.videoViewport) ?: pass.cornerAnchored()
            TouchControlsLayout.TABLETOP_SPLIT_DECK -> pass.tabletop()
            else -> pass.cornerAnchored()
        }
        val placed = clearExclusions(
            applyCustomLayout(base, request.customLayout, safe, request.effectiveDensity),
            pass.exclusions, pass.touchScreen, request.customLayout, safe, request.effectiveDensity
        ).copy(
            blocked = request.passThroughRects.map { it.toFloatRect() } + pass.exclusions + listOfNotNull(pass.touchScreen)
        )
        return if (request.floatingStick) placed.copy(stickZone = stickZone(placed, safe)) else placed
    }

    private fun stickZone(g: TouchControlsGeometry, safe: FloatRect): TouchStickZone? {
        val dpad = g.dpad ?: return null
        val right = max(safe.left + safe.width * STICK_ZONE_FRACTION, min(dpad.bounds.right, safe.centerX))
        return TouchStickZone(FloatRect(safe.left, safe.top, right, safe.bottom), g.blocked)
    }

    private fun applyCustomLayout(
        base: TouchControlsGeometry, layout: TouchCustomLayout, safe: FloatRect, d: Float
    ): TouchControlsGeometry {
        if (layout.isDefault) return base
        var g = base
        for ((id, placement) in layout.placements) g = place(g, id, placement, safe, d)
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
        var scaled = scaleControl(g, id, origin.centerX, origin.centerY, p.scale, MIN_TARGET_DP * d)
        var bounds = scaled.boundsOf(id) ?: return g
        val fit = min(safe.width / bounds.width, safe.height / bounds.height)
        if (fit < 1f) {
            // Clear of rounding.
            scaled = scaleControl(g, id, origin.centerX, origin.centerY, p.scale * fit * 0.999f, MIN_TARGET_DP * d)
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
                    else scaleControl(g, id, bounds.centerX, bounds.centerY, scale, target, separate = true)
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
        fun FloatRect.moved() = FloatRect(left + dx, top + dy, right + dx, bottom + dy)
        return g.copy(
            dpad = g.dpad?.let {
                if (id == TouchControlId.DPAD) it.copy(centerX = it.centerX + dx, centerY = it.centerY + dy) else it
            },
            buttons = g.buttons.map {
                if (id.bits and it.bit != 0) it.copy(rect = it.rect.moved(), hitRect = it.hitRect.moved()) else it
            },
            utilities = g.utilities.map {
                if (it.action == id.utility) it.copy(rect = it.rect.moved(), hitRect = it.hitRect.moved()) else it
            }
        )
    }

    /**
     * Touch targets follow the drawn size but never drop below [target] px (or their default, if smaller).
     * With [separate], round buttons of one cluster give up that minimum where they would reach each other.
     */
    private fun scaleControl(
        g: TouchControlsGeometry, id: TouchControlId, ox: Float, oy: Float, s: Float, target: Float,
        separate: Boolean = false
    ): TouchControlsGeometry {
        fun scaled(rect: FloatRect) = FloatRect.centered(
            ox + (rect.centerX - ox) * s, oy + (rect.centerY - oy) * s, rect.width * s, rect.height * s
        )
        fun hit(rect: FloatRect, base: FloatRect, least: Float = target) = FloatRect.centered(
            rect.centerX, rect.centerY,
            max(rect.width, min(base.width, least)), max(rect.height, min(base.height, least))
        )
        val round = g.buttons.filter { separate && id.bits and it.bit != 0 && it.round }.map { it.rect }
        val apart = round.flatMapIndexed { i, a ->
            round.drop(i + 1).map { b -> hypot(a.centerX - b.centerX, a.centerY - b.centerY) * s - ROUNDING_PX }
        }.minOrNull() ?: target
        return g.copy(
            dpad = g.dpad?.let { if (id == TouchControlId.DPAD) it.copy(radius = it.radius * s) else it },
            buttons = g.buttons.map { b ->
                if (id.bits and b.bit == 0) b
                else scaled(b.rect).let { rect ->
                    b.copy(rect = rect, hitRect = hit(rect, b.hitRect, if (b.round) min(target, apart) else target))
                }
            },
            utilities = g.utilities.map { u ->
                if (u.action != id.utility) u
                else scaled(u.rect).let { rect -> u.copy(rect = rect, hitRect = hit(rect, u.hitRect)) }
            }
        )
    }

    private class Pass(
        val d: Float,
        val scale: Float,
        val safe: FloatRect,
        val actions: List<TouchUtilityAction>,
        val utilityOnly: Boolean,
        val console: TouchConsoleProfile,
        val touchScreen: FloatRect?,
        val exclusions: List<FloatRect>
    ) {
        val diamond = console.has(BTN_X)
        val shoulders = console.has(BTN_L)
        val shortcuts = console.has(BTN_L2)

        /** Face cluster size in button diameters. */
        val faceW = if (diamond) DIAMOND_SPAN else FACE_PAIR_W
        val faceH = if (diamond) DIAMOND_SPAN else FACE_PAIR_H

        val margin = MARGIN_DP * d
        val gap = GAP_DP * d
        val target = MIN_TARGET_DP * d

        fun pill(action: TouchUtilityAction, left: Float, top: Float): TouchUtilitySpec {
            val hit = FloatRect(left, top, left + target, top + target)
            return TouchUtilitySpec(
                action, FloatRect.centered(hit.centerX, hit.centerY, UTILITY_W_DP * d, UTILITY_H_DP * d), hit
            )
        }

        /** A pill-shaped button drawn centred in a hit rect of at least 48 dp per side. */
        fun slotButton(bit: Int, label: String, cx: Float, cy: Float, w: Float, h: Float) = TouchButtonSpec(
            bit, label, FloatRect.centered(cx, cy, w, h), FloatRect.centered(cx, cy, max(w, target), max(h, target)),
            round = false
        )

        /** A above-right, B below-left, the pair centred on ([cx], [cy]). */
        fun facePair(cx: Float, cy: Float, a: Float): List<TouchButtonSpec> {
            val left = cx - a * FACE_PAIR_W / 2f
            val top = cy - a * FACE_PAIR_H / 2f
            val aRect = FloatRect(left + a * (FACE_PAIR_W - 1f), top, left + a * FACE_PAIR_W, top + a)
            val bRect = FloatRect(left, top + a * (FACE_PAIR_H - 1f), left + a, top + a * FACE_PAIR_H)
            return listOf(
                TouchButtonSpec(BTN_A, "A", aRect, aRect, round = true),
                TouchButtonSpec(BTN_B, "B", bRect, bRect, round = true)
            )
        }

        /** The DS diamond: X top, A right, B bottom, Y left. */
        fun faceDiamond(cx: Float, cy: Float, a: Float): List<TouchButtonSpec> {
            val reach = a * DIAMOND_REACH
            fun button(bit: Int, label: String, dx: Float, dy: Float): TouchButtonSpec {
                val rect = FloatRect.centered(cx + dx, cy + dy, a, a)
                return TouchButtonSpec(bit, label, rect, rect, round = true)
            }
            return listOf(
                button(BTN_A, "A", reach, 0f), button(BTN_B, "B", 0f, reach),
                button(BTN_X, "X", 0f, -reach), button(BTN_Y, "Y", -reach, 0f)
            )
        }

        fun faceCluster(cx: Float, cy: Float, a: Float) = if (diamond) faceDiamond(cx, cy, a) else facePair(cx, cy, a)

        /** Face button diameter in dp; the diamond spans exactly as much as the D-pad. */
        fun baseFace(baseDpad: Float, roomy: Float) =
            if (diamond) baseDpad / DIAMOND_SPAN else lerp(FACE_MIN_DP, FACE_MAX_DP, roomy)

        fun lerp(from: Float, to: Float, t: Float) = from + (to - from) * t.coerceIn(0f, 1f)

        fun portraitDeck(): TouchControlsGeometry {
            val rowTop = safe.top + margin
            val pillPitch = target + DECK_PILL_GAP_DP * d
            val pillsW = if (actions.isEmpty()) 0f else actions.size * pillPitch - DECK_PILL_GAP_DP * d
            val pillsLeft = safe.centerX - pillsW / 2f
            val utilities = actions.mapIndexed { i, action -> pill(action, pillsLeft + i * pillPitch, rowTop) }
            if (utilityOnly) return TouchControlsGeometry(TouchControlsLayout.PORTRAIT_DECK, null, emptyList(), utilities)

            val roomy = (safe.height / d - DECK_MIN_H_DP) / (DECK_ROOMY_H_DP - DECK_MIN_H_DP)
            val baseDpad = lerp(DPAD_MIN_DP, DPAD_MAX_DP, roomy)
            val baseFace = baseFace(baseDpad, roomy)
            val side = DECK_SIDE_DP * d
            val bandTop = rowTop + target + gap
            val bandBottom = safe.bottom - margin
            val fitW = (safe.width - 2 * side - 2 * gap) / ((baseDpad + baseFace * faceW + START_SELECT_W_DP) * d)
            val fitH = (bandBottom - bandTop) / (baseDpad * d)
            val s = min(scale, min(fitW, fitH)).coerceAtLeast(MIN_FIT_SCALE)

            val dpadD = baseDpad * s * d
            val face = baseFace * s * d
            val cy = (bandTop + bandBottom) / 2f
            val dpad = TouchDpadSpec(safe.left + side + dpadD / 2f, cy, dpadD / 2f)
            val buttons = ArrayList<TouchButtonSpec>()
            buttons += faceCluster(safe.right - side - face * faceW / 2f, cy, face)

            // START/SELECT share the gap between the clusters: side by side when it is wide enough.
            val gapLeft = safe.left + side + dpadD + gap
            val gapRight = safe.right - side - face * faceW - gap
            val ssW = START_SELECT_W_DP * s * d
            val ssH = START_SELECT_H_DP * s * d
            val ssSlotW = max(ssW, target)
            val x = (gapLeft + gapRight) / 2f
            if (gapRight - gapLeft >= 2 * ssSlotW + gap) {
                val y = bandBottom - target / 2f
                val offset = (ssSlotW + gap) / 2f
                buttons += slotButton(BTN_SELECT, "SELECT", x - offset, y, ssW, ssH)
                buttons += slotButton(BTN_START, "START", x + offset, y, ssW, ssH)
                if (shortcuts) {
                    buttons += slotButton(BTN_L2, "MIC", x - offset, y - target - gap, ssW, ssH)
                    buttons += slotButton(BTN_R2, "SWAP", x + offset, y - target - gap, ssW, ssH)
                }
            } else if (shortcuts) {
                // Four rows share the gap; a short deck gives up target height rather than overlap.
                val row = min(target, (bandBottom - bandTop) / 4f)
                val rowH = min(ssH, row * 0.8f)
                val rows = listOf(BTN_START to "START", BTN_SELECT to "SELECT", BTN_R2 to "SWAP", BTN_L2 to "MIC")
                rows.forEachIndexed { i, (bit, label) ->
                    val y = bandBottom - row * (i + 0.5f)
                    buttons += TouchButtonSpec(
                        bit, label, FloatRect.centered(x, y, ssW, rowH), FloatRect.centered(x, y, ssSlotW, row), round = false
                    )
                }
            } else {
                buttons += slotButton(BTN_SELECT, "SELECT", x, bandBottom - target * 1.5f, ssW, ssH)
                buttons += slotButton(BTN_START, "START", x, bandBottom - target / 2f, ssW, ssH)
            }

            if (!shoulders) return TouchControlsGeometry(TouchControlsLayout.PORTRAIT_DECK, dpad, buttons, utilities)

            // Shoulders flank the pill row and give way to it when the deck is narrow.
            val shoulderRoom = max(0f, (safe.width - pillsW) / 2f - margin - DECK_PILL_GAP_DP * d)
            val shW = min(SHOULDER_W_DP * s * d, shoulderRoom)
            val shH = SHOULDER_H_DP * s * d
            val shSlotW = max(shW, min(target, shoulderRoom))
            val rowCy = rowTop + target / 2f
            fun shoulder(bit: Int, label: String, cx: Float) = TouchButtonSpec(
                bit, label, FloatRect.centered(cx, rowCy, shW, shH), FloatRect.centered(cx, rowCy, shSlotW, target),
                round = false
            )
            buttons += shoulder(BTN_L, "L", safe.left + margin + shSlotW / 2f)
            buttons += shoulder(BTN_R, "R", safe.right - margin - shSlotW / 2f)
            return TouchControlsGeometry(TouchControlsLayout.PORTRAIT_DECK, dpad, buttons, utilities)
        }

        fun pillarbox(video: RectPx?): TouchControlsGeometry? {
            if (video == null) return null
            val left = FloatRect(safe.left, safe.top, min(video.left.toFloat(), safe.right), safe.bottom)
            val right = FloatRect(max(video.right.toFloat(), safe.left), safe.top, safe.right, safe.bottom)
            if (min(left.width, right.width) < MIN_GUTTER_DP * d) return null
            return columns(TouchControlsLayout.LANDSCAPE_PILLARBOX, left, right)
        }

        fun columnWidth(widthScale: Float = 1f) = min(COLUMN_DP * widthScale * d, safe.width / 2f)

        fun tabletop(): TouchControlsGeometry {
            val w = columnWidth()
            return columns(
                TouchControlsLayout.TABLETOP_SPLIT_DECK,
                FloatRect(safe.left, safe.top, safe.left + w, safe.bottom),
                FloatRect(safe.right - w, safe.top, safe.right, safe.bottom)
            )
        }

        /**
         * Outer bottom corners, with a height set by the dp specs rather than the window. When a DS
         * touch screen fills those corners the columns sit directly above it instead or, when the
         * screens are side by side and there is no room above, both move left of it.
         */
        fun cornerAnchored(): TouchControlsGeometry {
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
         * then SELECT (left) or START (right). Nothing is placed between the columns.
         */
        fun columns(
            layout: TouchControlsLayout,
            left: FloatRect,
            right: FloatRect,
            utilityPillsAtBottom: Boolean = false
        ): TouchControlsGeometry {
            val pillPitch = target + gap
            val pillTop = if (utilityPillsAtBottom) left.bottom - margin - target else left.top + margin
            val leftActions = actions.filter { it == TouchUtilityAction.COMPANION || it == TouchUtilityAction.PAUSE_SAVE }
            val rightActions = actions - leftActions.toSet()
            val utilities = leftActions.mapIndexed { i, action ->
                pill(action, left.left + margin + i * pillPitch, pillTop)
            } + rightActions.mapIndexed { i, action ->
                pill(action, right.right - margin - target - (rightActions.size - 1 - i) * pillPitch, pillTop)
            }
            if (utilityOnly) return TouchControlsGeometry(layout, null, emptyList(), utilities)

            val colW = min(left.width, right.width)
            val colH = min(left.height, right.height)
            val baseDpad = columnBaseDpad(colW)
            val baseFace = baseFace(baseDpad, columnRoominess(colW))
            val widest = max(max(baseDpad, baseFace * faceW), SHOULDER_W_DP)
            val fitW = (colW - 2 * COLUMN_EDGE_DP * d) / (widest * d)
            val fitH = (colH - columnFixedHeight()) / (baseDpad * d)
            val s = min(scale, min(fitW, fitH)).coerceAtLeast(MIN_FIT_SCALE)

            val dpadD = baseDpad * s * d
            val shoulderCy = left.top + margin + target + gap + target / 2f
            val startSelectCy = left.bottom - margin - target / 2f
            val clusterTop = if (shoulders) shoulderCy + target / 2f else left.top + margin + target
            val clusterCy = (clusterTop + startSelectCy - target / 2f) / 2f
            val shW = SHOULDER_W_DP * s * d
            val shH = SHOULDER_H_DP * s * d
            val ssW = START_SELECT_W_DP * s * d
            val ssH = START_SELECT_H_DP * s * d
            val buttons = ArrayList(faceCluster(right.centerX, clusterCy, baseFace * s * d))
            if (shoulders) {
                buttons += slotButton(BTN_L, "L", left.centerX, shoulderCy, shW, shH)
                buttons += slotButton(BTN_R, "R", right.centerX, shoulderCy, shW, shH)
            }
            // MIC and SWAP sit outboard of SELECT and START, each pair centred in its column.
            val ssSlot = max(ssW, target)
            val inboard = if (shortcuts) (target + gap) / 2f else 0f
            val outboard = (ssSlot + gap) / 2f
            buttons += slotButton(BTN_SELECT, "SELECT", left.centerX + inboard, startSelectCy, ssW, ssH)
            buttons += slotButton(BTN_START, "START", right.centerX - inboard, startSelectCy, ssW, ssH)
            if (shortcuts) {
                buttons += slotButton(BTN_L2, "MIC", left.centerX - outboard, startSelectCy, target, ssH)
                buttons += slotButton(BTN_R2, "SWAP", right.centerX + outboard, startSelectCy, target, ssH)
            }
            return TouchControlsGeometry(layout, TouchDpadSpec(left.centerX, clusterCy, dpadD / 2f), buttons, utilities)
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
 * With [floatingStick] set and a [TouchControlsGeometry.stickZone], a touch in the zone that misses
 * every button becomes a stick anchored where it landed. The anchor trails a thumb that outruns its
 * travel, so reversing direction responds at once, and disappears on release.
 */
class TouchPointerTracker(var geometry: TouchControlsGeometry = TouchControlsGeometry.EMPTY) {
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
            val stick = floatingStick.takeIf { floating }
            var bits = 0
            for (p in pointers.values) {
                if (p.role == Role.DPAD && dpad != null && stick != null) {
                    bits = bits or FloatingStickMath.mask(
                        p.x - p.anchorX, p.y - p.anchorY, dpad.radius * FloatingStickMath.TRAVEL, stick
                    )
                } else if (p.role == Role.DPAD && dpad != null) {
                    bits = bits or TouchControlsMath.dpadMask(p.x - dpad.centerX, p.y - dpad.centerY, dpad.radius)
                } else if (p.role == Role.BUTTON) {
                    bits = bits or (buttonAt(p.x, p.y)?.bit ?: 0)
                }
            }
            return bits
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

    // The D-pad's slop ring ranks last so it never steals a touch aimed at a neighbouring control.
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
