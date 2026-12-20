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

/** [layout] is the layout actually used, which differs from the request after a fallback. */
data class TouchControlsGeometry(
    val layout: TouchControlsLayout,
    val dpad: TouchDpadSpec?,
    val buttons: List<TouchButtonSpec>,
    val utilities: List<TouchUtilitySpec>
) {
    fun utility(action: TouchUtilityAction) = utilities.firstOrNull { it.action == action }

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
    val rewindAvailable: Boolean = false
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
        val pass = Pass(
            d = request.density.takeIf { it.isFinite() && it > 0f } ?: 1f,
            scale = clampScale(request.scale),
            safe = FloatRect(
                safePx.left.toFloat(), safePx.top.toFloat(), safePx.right.toFloat(), safePx.bottom.toFloat()
            ),
            actions = utilityActions(request.rewindAvailable),
            utilityOnly = request.utilityOnly
        )
        return when (request.layout) {
            TouchControlsLayout.PORTRAIT_DECK -> pass.portraitDeck()
            TouchControlsLayout.LANDSCAPE_PILLARBOX -> pass.pillarbox(request.videoViewport) ?: pass.cornerAnchored()
            TouchControlsLayout.TABLETOP_SPLIT_DECK -> pass.tabletop()
            else -> pass.cornerAnchored()
        }
    }

    private class Pass(
        val d: Float,
        val scale: Float,
        val safe: FloatRect,
        val actions: List<TouchUtilityAction>,
        val utilityOnly: Boolean
    ) {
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
            val baseFace = lerp(FACE_MIN_DP, FACE_MAX_DP, roomy)
            val side = DECK_SIDE_DP * d
            val bandTop = rowTop + target + gap
            val bandBottom = safe.bottom - margin
            val fitW = (safe.width - 2 * side - 2 * gap) / ((baseDpad + baseFace * FACE_PAIR_W + START_SELECT_W_DP) * d)
            val fitH = (bandBottom - bandTop) / (baseDpad * d)
            val s = min(scale, min(fitW, fitH)).coerceAtLeast(MIN_FIT_SCALE)

            val dpadD = baseDpad * s * d
            val face = baseFace * s * d
            val cy = (bandTop + bandBottom) / 2f
            val dpad = TouchDpadSpec(safe.left + side + dpadD / 2f, cy, dpadD / 2f)
            val buttons = ArrayList<TouchButtonSpec>()
            buttons += facePair(safe.right - side - face * FACE_PAIR_W / 2f, cy, face)

            // START/SELECT share the gap between the clusters: side by side when it is wide enough.
            val gapLeft = safe.left + side + dpadD + gap
            val gapRight = safe.right - side - face * FACE_PAIR_W - gap
            val ssW = START_SELECT_W_DP * s * d
            val ssH = START_SELECT_H_DP * s * d
            val ssSlotW = max(ssW, target)
            val x = (gapLeft + gapRight) / 2f
            if (gapRight - gapLeft >= 2 * ssSlotW + gap) {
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

        /** Outer bottom corners, with a height set by the dp specs rather than the window. */
        fun cornerAnchored(): TouchControlsGeometry {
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
            val baseFace = lerp(FACE_MIN_DP, FACE_MAX_DP, columnRoominess(colW))
            val widest = max(max(baseDpad, baseFace * FACE_PAIR_W), SHOULDER_W_DP)
            val fitW = (colW - 2 * COLUMN_EDGE_DP * d) / (widest * d)
            val fitH = (colH - columnFixedHeight()) / (baseDpad * d)
            val s = min(scale, min(fitW, fitH)).coerceAtLeast(MIN_FIT_SCALE)

            val dpadD = baseDpad * s * d
            val shoulderCy = left.top + margin + target + gap + target / 2f
            val startSelectCy = left.bottom - margin - target / 2f
            val clusterCy = (shoulderCy + target / 2f + startSelectCy - target / 2f) / 2f
            val shW = SHOULDER_W_DP * s * d
            val shH = SHOULDER_H_DP * s * d
            val ssW = START_SELECT_W_DP * s * d
            val ssH = START_SELECT_H_DP * s * d
            val buttons = facePair(right.centerX, clusterCy, baseFace * s * d) + listOf(
                slotButton(BTN_L, "L", left.centerX, shoulderCy, shW, shH),
                slotButton(BTN_R, "R", right.centerX, shoulderCy, shW, shH),
                slotButton(BTN_SELECT, "SELECT", left.centerX, startSelectCy, ssW, ssH),
                slotButton(BTN_START, "START", right.centerX, startSelectCy, ssW, ssH)
            )
            return TouchControlsGeometry(layout, TouchDpadSpec(left.centerX, clusterCy, dpadD / 2f), buttons, utilities)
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
class TouchPointerTracker(var geometry: TouchControlsGeometry = TouchControlsGeometry.EMPTY) {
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
