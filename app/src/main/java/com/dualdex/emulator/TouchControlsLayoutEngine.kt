package com.dualdex.emulator

import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.adaptive.TouchControlsLayout
import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_B
import com.dualdex.emulator.InputManager.Companion.BTN_L
import com.dualdex.emulator.InputManager.Companion.BTN_R
import com.dualdex.emulator.InputManager.Companion.BTN_SELECT
import com.dualdex.emulator.InputManager.Companion.BTN_START
import kotlin.math.abs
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

/** [rect] is the 48 x 36 dp visual pill; [hitRect] is its 48 x 48 dp touch target. */
data class TouchUtilitySpec(val action: TouchUtilityAction, val rect: FloatRect, val hitRect: FloatRect)

/**
 * [layout] and [effectivePreset] are what was actually used; either differs from the request after
 * a fallback. Utility-only geometry has nothing to rearrange and always reports STANDARD.
 */
data class TouchControlsGeometry(
    val layout: TouchControlsLayout,
    val dpad: TouchDpadSpec?,
    val buttons: List<TouchButtonSpec>,
    val utilities: List<TouchUtilitySpec>,
    val effectivePreset: TouchLayoutPreset = TouchLayoutPreset.STANDARD
) {
    fun utility(action: TouchUtilityAction) = utilities.firstOrNull { it.action == action }

    /** One touch target per control: the D-pad's bounds, then every button and pill hit rect. */
    fun hitRects() = listOfNotNull(dpad?.bounds) + buttons.map { it.hitRect } + utilities.map { it.hitRect }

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
    val ergonomics: TouchErgonomicsConfig = TouchErgonomicsConfig()
)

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

    /** Cluster size and spacing of the compact and one-handed presets, relative to standard. */
    const val COMPACT_FACTOR = 0.88f

    // B sits down-left of A: the pair spans 2.125 x 1.5 face diameters.
    private const val FACE_PAIR_W = 2.125f
    private const val FACE_PAIR_H = 1.5f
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

    // How far the compact preset pulls its clusters toward the centre, where there is room.
    private const val COMPACT_INWARD_DP = 12f

    // One-handed never draws smaller than compact does at the smallest user scale.
    private const val MIN_ONE_HANDED_SCALE = MIN_SCALE * COMPACT_FACTOR

    // Keeps a nudged control clear of its neighbour despite float rounding.
    private const val NUDGE_EPS_PX = 1f / 64f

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
        val config = request.ergonomics.sanitized()
        val standard = place(request, TouchLayoutPreset.STANDARD) ?: return TouchControlsGeometry.EMPTY
        if (request.utilityOnly) return standard

        // Layouts beside or below the video keep clear of it. Where even the standard controls
        // float over it, it is a backdrop rather than an obstacle.
        val video = request.videoViewport?.toFloatRect()?.takeIf { v -> standard.hitRects().none(v::intersects) }
        val safe = safePx.toFloatRect()
        val placed = when (config.preset) {
            TouchLayoutPreset.STANDARD -> standard
            // An exact reflection fits wherever the standard layout does.
            TouchLayoutPreset.LEFT_HANDED -> place(request, config.preset, config.swapShouldersWithMirror)
            else -> listOf(config.preset, TouchLayoutPreset.COMPACT).firstNotNullOfOrNull { preset ->
                place(request, preset, config.swapShouldersWithMirror)?.takeIf { isWellFormed(it, safe, video) }
            }
        } ?: standard
        return nudge(placed, config, density(request), safe, video)
    }

    private fun density(request: TouchControlsLayoutRequest) =
        request.density.takeIf { it.isFinite() && it > 0f } ?: 1f

    private fun RectPx.toFloatRect() = FloatRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

    /** The unvalidated geometry of [preset], or null when its container is plainly too tight. */
    private fun place(
        request: TouchControlsLayoutRequest,
        preset: TouchLayoutPreset,
        swapShoulders: Boolean = true
    ): TouchControlsGeometry? {
        val mirrored = preset.isMirrored
        val w = request.widthPx
        val insets = request.touchSafeInsets.let { if (mirrored) it.copy(left = it.right, right = it.left) else it }
        val video = request.videoViewport?.let {
            if (mirrored) it.copy(left = w - it.right, right = w - it.left) else it
        }
        val actions = utilityActions(request.rewindAvailable)
        val pass = Pass(
            d = density(request),
            scale = clampScale(request.scale),
            safe = insets.inset(RectPx(0, 0, w, request.heightPx)).toFloatRect(),
            // Reversed here and reflected back, each group of pills still reads in display order.
            actions = if (mirrored) actions.reversed() else actions,
            utilityOnly = request.utilityOnly,
            compact = preset == TouchLayoutPreset.COMPACT,
            oneHanded = preset == TouchLayoutPreset.ONE_HANDED_RIGHT || preset == TouchLayoutPreset.ONE_HANDED_LEFT
        )
        val g = when (request.layout) {
            TouchControlsLayout.PORTRAIT_DECK -> pass.portraitDeck()
            TouchControlsLayout.LANDSCAPE_PILLARBOX -> pass.pillarbox(video)
            TouchControlsLayout.TABLETOP_SPLIT_DECK -> pass.tabletop()
            else -> pass.cornerAnchored()
        } ?: return null
        return (if (mirrored) reflect(g, w.toFloat(), swapShoulders) else g).copy(effectivePreset = preset)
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

    private fun isWellFormed(g: TouchControlsGeometry, safe: FloatRect, video: FloatRect?): Boolean {
        val hits = g.hitRects()
        return hits.withIndex().all { (i, hit) ->
            safe.contains(hit) && video?.intersects(hit) != true &&
                (i + 1 until hits.size).none { hits[it].intersects(hit) }
        }
    }

    /** Applies the user's fine offsets, each stopping short of whatever is in its way. */
    private fun nudge(
        g: TouchControlsGeometry,
        config: TouchErgonomicsConfig,
        d: Float,
        safe: FloatRect,
        video: FloatRect?
    ): TouchControlsGeometry {
        val dpad = g.dpad ?: return g
        // Clusters never cross the centre line, nor the glance HUD between the tabletop columns.
        val halfW = safe.width / 2f
        val column = if (g.layout == TouchControlsLayout.TABLETOP_SPLIT_DECK) min(COLUMN_DP * d, halfW) else halfW
        val middle = FloatRect(safe.left + column, safe.top, safe.right - column, safe.bottom)
        val fixed = listOfNotNull(video, middle) + g.utilities.map { it.hitRect }
        val (face, others) = g.buttons.partition { it.bit == BTN_A || it.bit == BTN_B }

        val (px, py) = slide(
            listOf(dpad.bounds), fixed + g.buttons.map { it.hitRect }, safe,
            config.dpadOffsetXDp * d, config.dpadOffsetYDp * d
        )
        val movedDpad = dpad.copy(centerX = dpad.centerX + px, centerY = dpad.centerY + py)
        val (fx, fy) = slide(
            face.map { it.hitRect }, fixed + others.map { it.hitRect } + movedDpad.bounds, safe,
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
        group: List<FloatRect>, obstacles: List<FloatRect>, safe: FloatRect, dx: Float, dy: Float
    ): Pair<Float, Float> {
        val x = reach(group, obstacles, safe, dx)
        // Swapping the axes lets one sweep serve both directions.
        fun FloatRect.transposed() = FloatRect(top, left, bottom, right)
        val y = reach(
            group.map { it.translate(x, 0f).transposed() }, obstacles.map { it.transposed() }, safe.transposed(), dy
        )
        return Pair(x, y)
    }

    /** How far of [want] the group can move along x. Rects it already touches cannot trap it. */
    private fun reach(group: List<FloatRect>, obstacles: List<FloatRect>, safe: FloatRect, want: Float): Float {
        if (want == 0f) return 0f
        val forward = want > 0f
        var limit = abs(want)
        for (r in group) {
            limit = min(limit, (if (forward) safe.right - r.right else r.left - safe.left) - NUDGE_EPS_PX)
            for (o in obstacles) {
                val inLane = r.top < o.bottom && o.top < r.bottom
                val room = if (forward) o.left - r.right else r.left - o.right
                if (inLane && room >= 0f) limit = min(limit, room - NUDGE_EPS_PX)
            }
        }
        return max(0f, limit).let { if (forward) it else -it }
    }

    private class Pass(
        val d: Float,
        val scale: Float,
        val safe: FloatRect,
        val actions: List<TouchUtilityAction>,
        val utilityOnly: Boolean,
        val compact: Boolean = false,
        val oneHanded: Boolean = false
    ) {
        /** Applied after fitting, so compact stays tighter than standard in a tight container too. */
        val sizeFactor = if (compact) COMPACT_FACTOR else 1f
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
            fun hit(rect: FloatRect, hitCx: Float): FloatRect {
                if (a >= target) return rect
                val hitTop = (rect.centerY - target / 2f).coerceAtMost(zone.bottom - target).coerceAtLeast(zone.top)
                return FloatRect(
                    min(rect.left, max(hitCx - target / 2f, zone.left)), min(rect.top, hitTop),
                    max(rect.right, min(hitCx + target / 2f, zone.right)),
                    max(rect.bottom, min(hitTop + target, zone.bottom))
                )
            }
            return listOf(
                TouchButtonSpec(BTN_A, "A", aRect, hit(aRect, cx + pitch / 2f), round = true),
                TouchButtonSpec(BTN_B, "B", bRect, hit(bRect, cx - pitch / 2f), round = true)
            )
        }

        fun lerp(from: Float, to: Float, t: Float) = from + (to - from) * t.coerceIn(0f, 1f)

        val deckPillPitch = target + DECK_PILL_GAP_DP * d
        val deckPillsWidth = actions.size * deckPillPitch - DECK_PILL_GAP_DP * d

        fun portraitDeck(): TouchControlsGeometry? {
            if (oneHanded) return oneHandedCluster(TouchControlsLayout.PORTRAIT_DECK)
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
            val pairW = if (compact) faceHitWidth(face) else face * FACE_PAIR_W

            // START/SELECT share the gap between the clusters: side by side when it is wide enough.
            val gapLeft = safe.left + side + dpadD + gap
            val gapRight = safe.right - side - pairW - gap
            val ssW = START_SELECT_W_DP * s * d
            val ssH = START_SELECT_H_DP * s * d
            val ssSlotW = max(ssW, target)
            val x = (gapLeft + gapRight) / 2f
            val sideBySide = gapRight - gapLeft >= 2 * ssSlotW + gap
            val ssHalfW = if (sideBySide) ssSlotW + gap / 2f else ssSlotW / 2f

            // Compact clusters sit lower and move into whatever room START/SELECT leave.
            val inward = if (compact) {
                min(COMPACT_INWARD_DP * d, (gapRight - gapLeft) / 2f - ssHalfW).coerceAtLeast(0f)
            } else 0f
            val cy = if (compact) bandBottom - dpadD / 2f else (bandTop + bandBottom) / 2f
            val dpad = TouchDpadSpec(safe.left + side + inward + dpadD / 2f, cy, dpadD / 2f)
            val buttons = ArrayList<TouchButtonSpec>()
            buttons += facePair(
                safe.right - side - inward - pairW / 2f, cy, face,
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

        fun tabletop(): TouchControlsGeometry? {
            val w = columnWidth()
            return columns(
                TouchControlsLayout.TABLETOP_SPLIT_DECK,
                FloatRect(safe.left, safe.top, safe.left + w, safe.bottom),
                FloatRect(safe.right - w, safe.top, safe.right, safe.bottom)
            )
        }

        /** Outer bottom corners, with a height set by the dp specs rather than the window. */
        fun cornerAnchored(): TouchControlsGeometry? {
            if (oneHanded) return oneHandedCluster(TouchControlsLayout.CORNER_ANCHORED_BOUNDED)
            val w = columnWidth(max(1f, scale))
            val natural = columnFixedHeight() + columnBaseDpad(w) * scale * d
            val top = max(safe.top, safe.bottom - natural)
            return columns(
                TouchControlsLayout.CORNER_ANCHORED_BOUNDED,
                FloatRect(safe.left, top, safe.left + w, safe.bottom),
                FloatRect(safe.right - w, top, safe.right, safe.bottom),
                utilityPillsAtBottom = utilityOnly
            )
        }

        // Margins plus the pill, shoulder and START/SELECT rows, each one 48 dp target tall.
        fun columnFixedHeight() = 2 * margin + 3 * gap + 3 * target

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
        ): TouchControlsGeometry? {
            if (oneHanded) return oneHandedColumn(layout, left, right)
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

            val shoulderCy = top + margin + target / 2f + if (sharesRow) 0f else target + gap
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

        fun columnPills(left: FloatRect, right: FloatRect, pillTop: Float): List<TouchUtilitySpec> {
            val pillPitch = target + gap
            val leftActions = actions.filter { it == TouchUtilityAction.COMPANION || it == TouchUtilityAction.PAUSE_SAVE }
            val rightActions = actions - leftActions.toSet()
            return leftActions.mapIndexed { i, action ->
                pill(action, left.left + margin + i * pillPitch, pillTop)
            } + rightActions.mapIndexed { i, action ->
                pill(action, right.right - margin - target - (rightActions.size - 1 - i) * pillPitch, pillTop)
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
 */
class TouchPointerTracker(
    var geometry: TouchControlsGeometry = TouchControlsGeometry.EMPTY,
    var ergonomics: TouchErgonomicsConfig = TouchErgonomicsConfig()
) {
    private enum class Role { NONE, DPAD, BUTTON, UTILITY }

    private class Pointer(val role: Role, val utility: TouchUtilityAction?, var x: Float, var y: Float) {
        var armed = utility != null
    }

    private val pointers = LinkedHashMap<Int, Pointer>()

    var isSequenceClaimed = false
        private set

    val mask: Int
        get() {
            val dpad = geometry.dpad
            var bits = 0
            for (p in pointers.values) {
                if (p.role == Role.DPAD && dpad != null) {
                    bits = bits or TouchDpadInputResolver.steer(
                        p.x - dpad.centerX, p.y - dpad.centerY, dpad.radius,
                        ergonomics.dpadDeadzoneFraction, ergonomics.diagonalBiasDegrees
                    )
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

    private fun release(pointerId: Int, x: Float, y: Float, last: Boolean): TouchPointerResult {
        val wasClaimed = isSequenceClaimed
        val p = pointers.remove(pointerId)
        val fired = if (p != null && p.armed && isOverUtility(p.utility, x, y)) p.utility else null
        if (last) reset()
        return TouchPointerResult(wasClaimed, mask, fired)
    }

    private fun result() = TouchPointerResult(isSequenceClaimed, mask)

    private fun buttonAt(x: Float, y: Float) = geometry.buttons.firstOrNull { it.rect.contains(x, y) }
        ?: geometry.buttons.firstOrNull { it.hitRect.contains(x, y) }

    private fun isOverUtility(action: TouchUtilityAction?, x: Float, y: Float) =
        action != null && geometry.utility(action)?.hitRect?.contains(x, y) == true

    // The D-pad's slop ring ranks last so it never steals a touch aimed at a neighbouring control.
    private fun classify(x: Float, y: Float): Pointer {
        val dpad = geometry.dpad
        val dpadDistance = dpad?.let { hypot(x - it.centerX, y - it.centerY) }
        val utility = geometry.utilities.firstOrNull { it.hitRect.contains(x, y) }?.action
        val role = when {
            dpad != null && dpadDistance != null && dpadDistance <= dpad.radius -> Role.DPAD
            buttonAt(x, y) != null -> Role.BUTTON
            utility != null -> Role.UTILITY
            dpad != null && dpadDistance != null && dpadDistance <= dpad.radius * TouchControlsLayoutEngine.DPAD_SLOP ->
                Role.DPAD
            else -> Role.NONE
        }
        return Pointer(role, utility.takeIf { role == Role.UTILITY }, x, y)
    }
}
