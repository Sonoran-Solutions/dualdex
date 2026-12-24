package com.dualdex.emulator

import com.dualdex.adaptive.TouchControlsLayout
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** The window shapes that each keep their own custom layout. */
enum class TouchPosture(val label: String) {
    PORTRAIT_PHONE("Portrait"),
    LANDSCAPE_PHONE("Landscape"),
    UNFOLDED("Tablet / unfolded"),
    TABLETOP("Tabletop");

    companion object {
        private const val UNFOLDED_MIN_WIDTH_DP = 600f

        /** [layout] is the resolved one, so a half-folded or clamshell window counts as tabletop. */
        fun resolve(windowWidthPx: Int, windowHeightPx: Int, density: Float, layout: TouchControlsLayout): TouchPosture {
            val d = density.takeIf { it.isFinite() && it > 0f } ?: 1f
            return when {
                layout == TouchControlsLayout.TABLETOP_SPLIT_DECK -> TABLETOP
                min(windowWidthPx, windowHeightPx) / d >= UNFOLDED_MIN_WIDTH_DP -> UNFOLDED
                windowHeightPx > windowWidthPx -> PORTRAIT_PHONE
                else -> LANDSCAPE_PHONE
            }
        }
    }
}

data class TouchLayoutProfileKey(val posture: TouchPosture, val consoleProfile: TouchConsoleProfile) {
    /** Stable preference-key suffix. */
    val storageId: String get() = "${posture.name}_${consoleProfile.name}"
    val label: String get() = "${consoleProfile.label} · ${posture.label}"

    companion object {
        val ALL: List<TouchLayoutProfileKey> = TouchPosture.values().flatMap { posture ->
            TouchConsoleProfile.values().map { TouchLayoutProfileKey(posture, it) }
        }
    }
}

/**
 * One control's customisation. [x] and [y] are its centre as a fraction of the touch-safe area, or
 * null to keep the default position; [scale] multiplies the default size; a null [opacity] follows
 * the global setting.
 */
data class TouchControlPlacement(
    val x: Float? = null,
    val y: Float? = null,
    val scale: Float = 1f,
    val opacity: Float? = null
) {
    val isDefault: Boolean get() = this == DEFAULT

    val isValid: Boolean
        get() = (x == null) == (y == null) && (x == null || x in 0f..1f) && (y == null || y in 0f..1f) &&
            scale in MIN_SCALE..MAX_SCALE && (opacity == null || opacity in MIN_OPACITY..MAX_OPACITY)

    companion object {
        const val MIN_SCALE = 0.6f
        const val MAX_SCALE = 1.6f
        const val MIN_OPACITY = 0.15f
        const val MAX_OPACITY = 1f
        val DEFAULT = TouchControlPlacement()
    }
}

/** The customised controls of one profile; anything absent keeps the console default. Immutable. */
class TouchCustomLayout private constructor(val placements: Map<TouchControlId, TouchControlPlacement>) {
    val isDefault: Boolean get() = placements.isEmpty()

    operator fun get(id: TouchControlId): TouchControlPlacement = placements[id] ?: TouchControlPlacement.DEFAULT

    /** An invalid [placement] is ignored rather than stored. */
    fun with(id: TouchControlId, placement: TouchControlPlacement): TouchCustomLayout = when {
        !placement.isValid || placement == this[id] -> this
        placement.isDefault -> TouchCustomLayout(placements - id)
        else -> TouchCustomLayout(placements + (id to placement))
    }

    fun toJson(): String {
        val controls = JSONObject()
        for ((id, p) in placements) {
            val entry = JSONObject().put("scale", p.scale.toDouble())
            if (p.x != null && p.y != null) entry.put("x", p.x.toDouble()).put("y", p.y.toDouble())
            if (p.opacity != null) entry.put("opacity", p.opacity.toDouble())
            controls.put(id.name, entry)
        }
        return JSONObject().put("version", FORMAT_VERSION).put("controls", controls).toString()
    }

    override fun equals(other: Any?) = other is TouchCustomLayout && other.placements == placements
    override fun hashCode() = placements.hashCode()
    override fun toString() = "TouchCustomLayout($placements)"

    companion object {
        private const val FORMAT_VERSION = 1
        private const val MAX_JSON_LENGTH = 8 * 1024

        val DEFAULT = TouchCustomLayout(emptyMap())

        /**
         * All or nothing: malformed JSON, another format version, an unknown control, a wrongly typed
         * or non-finite number, or an out-of-range value yields [DEFAULT], never a half-applied layout.
         */
        fun fromJson(json: String?): TouchCustomLayout {
            if (json.isNullOrBlank() || json.length > MAX_JSON_LENGTH) return DEFAULT
            return try {
                parse(JSONObject(json))
            } catch (_: JSONException) {
                null
            } ?: DEFAULT
        }

        private fun parse(root: JSONObject): TouchCustomLayout? {
            if (root.opt("version") != FORMAT_VERSION) return null
            val controls = root.optJSONObject("controls") ?: return null
            val parsed = LinkedHashMap<TouchControlId, TouchControlPlacement>()
            for (name in controls.keys()) {
                val id = TouchControlId.values().firstOrNull { it.name == name } ?: return null
                val entry = controls.optJSONObject(name) ?: return null
                val placement = TouchControlPlacement(
                    x = entry.number("x"),
                    y = entry.number("y"),
                    scale = entry.number("scale") ?: 1f,
                    opacity = entry.number("opacity")
                )
                if (!placement.isValid) return null
                if (!placement.isDefault) parsed[id] = placement
            }
            return TouchCustomLayout(parsed)
        }

        /** Null when absent. Strings are rejected because `optDouble` would coerce "NaN". */
        private fun JSONObject.number(key: String): Float? {
            if (!has(key)) return null
            val value = (opt(key) as? Number)?.toFloat() ?: throw JSONException("$key is not a number")
            if (!value.isFinite()) throw JSONException("$key is not finite")
            return value
        }
    }
}

/**
 * The layout editor's model for one [TouchLayoutProfileKey]. Pixel inputs are in the touch-control
 * area's own coordinates. All edits go through the layout engine, so what is stored is always a
 * position the engine can honour inside the safe area.
 *
 * Edits between [beginGesture] and [endGesture] form one undo step; edits outside one are a step each.
 */
class TouchLayoutEditorState(
    private val saved: TouchCustomLayout,
    request: TouchControlsLayoutRequest
) {
    /** Replaced when the window changes under the editor; normalized positions carry over. */
    var request: TouchControlsLayoutRequest = request
        set(value) {
            field = value
            refresh()
        }

    var layout: TouchCustomLayout = saved
        private set

    var geometry: TouchControlsGeometry = compute(saved)
        private set

    var selected: TouchControlId? = null
        private set

    var snapToGrid: Boolean = false

    private val undoStack = ArrayDeque<TouchCustomLayout>()
    private val redoStack = ArrayDeque<TouchCustomLayout>()
    private var gestureStart: TouchCustomLayout? = null

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val isDirty get() = layout != saved

    private fun compute(custom: TouchCustomLayout) = TouchControlsLayoutEngine.compute(request.copy(customLayout = custom))

    private fun refresh() {
        geometry = compute(layout)
        if (selected?.let { geometry.boundsOf(it) } == null) selected = null
    }

    private fun replace(next: TouchCustomLayout) {
        layout = next
        refresh()
    }

    private fun edit(next: TouchCustomLayout) {
        if (next == layout) return
        if (gestureStart == null) pushUndo(layout)
        replace(next)
    }

    private fun pushUndo(previous: TouchCustomLayout) {
        undoStack.addLast(previous)
        if (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        redoStack.clear()
    }

    fun select(id: TouchControlId?) {
        selected = id?.takeIf { geometry.boundsOf(it) != null }
    }

    /** The control under a point; the selected one wins where controls overlap. */
    fun hitTest(x: Float, y: Float): TouchControlId? {
        val hits = geometry.controlIds.filter { geometry.boundsOf(it)?.contains(x, y) == true }
        return selected?.takeIf { it in hits } ?: hits.lastOrNull()
    }

    fun beginGesture() {
        if (gestureStart == null) gestureStart = layout
    }

    fun endGesture() {
        val start = gestureStart ?: return
        gestureStart = null
        if (start != layout) pushUndo(start)
    }

    fun cancelGesture() {
        val start = gestureStart ?: return
        gestureStart = null
        replace(start)
    }

    /** Moves [id]'s centre to a pixel position, snapped to the grid if enabled, then clamped to safety. */
    fun dragTo(id: TouchControlId, centerX: Float, centerY: Float) {
        val safe = request.safeRect
        if (!centerX.isFinite() || !centerY.isFinite() || safe.width <= 0f || safe.height <= 0f) return
        if (geometry.boundsOf(id) == null) return
        fun normalize(value: Float, from: Float, size: Float): Float {
            val fraction = ((value - from) / size).coerceIn(0f, 1f)
            return if (snapToGrid) ((fraction / GRID_STEP).roundToInt() * GRID_STEP).coerceIn(0f, 1f) else fraction
        }
        val x = normalize(centerX, safe.left, safe.width)
        val y = normalize(centerY, safe.top, safe.height)
        val moved = layout.with(id, layout[id].copy(x = x, y = y))
        val landed = compute(moved).boundsOf(id) ?: return
        // Keep the exact fraction unless the engine had to clamp, so grid positions stay on the grid.
        fun settle(wanted: Float, landedPx: Float, from: Float, size: Float) =
            if (abs(from + wanted * size - landedPx) < 0.5f) wanted
            else ((landedPx - from) / size).coerceIn(0f, 1f)
        edit(
            moved.with(
                id,
                moved[id].copy(
                    x = settle(x, landed.centerX, safe.left, safe.width),
                    y = settle(y, landed.centerY, safe.top, safe.height)
                )
            )
        )
    }

    /** Clamped to the per-control range; a non-finite value is ignored. */
    fun setScale(id: TouchControlId, scale: Float) {
        if (!scale.isFinite() || geometry.boundsOf(id) == null) return
        val clamped = scale.coerceIn(TouchControlPlacement.MIN_SCALE, TouchControlPlacement.MAX_SCALE)
        edit(layout.with(id, layout[id].copy(scale = clamped)))
    }

    /** One toolbar step, landing on whole tenths. */
    fun stepScale(id: TouchControlId, steps: Int) = setScale(id, ((layout[id].scale * 10f).roundToInt() + steps) / 10f)

    /** Clamped to the per-control range; null follows the global opacity again. */
    fun setOpacity(id: TouchControlId, opacity: Float?) {
        if ((opacity != null && !opacity.isFinite()) || geometry.boundsOf(id) == null) return
        val clamped = opacity?.coerceIn(TouchControlPlacement.MIN_OPACITY, TouchControlPlacement.MAX_OPACITY)
        edit(layout.with(id, layout[id].copy(opacity = clamped)))
    }

    fun undo(): Boolean {
        endGesture()
        val previous = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(layout)
        replace(previous)
        return true
    }

    fun redo(): Boolean {
        endGesture()
        val next = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(layout)
        replace(next)
        return true
    }

    /** Back to the console default; undoable like any other edit. */
    fun reset() {
        endGesture()
        edit(TouchCustomLayout.DEFAULT)
    }

    /** Controls drawn over another control, or over the DS touch screen. Allowed, but worth a warning. */
    fun overlapping(): Set<TouchControlId> {
        val parts = geometry.controlIds.associateWith { solids(it) }
        val touchScreen = request.console.touchScreenRect(request.videoViewport)
        return parts.filter { (id, own) ->
            (touchScreen != null && own.any { it.rect.intersects(touchScreen) }) ||
                parts.any { (other, theirs) -> other != id && own.any { a -> theirs.any { b -> a.overlaps(b) } } }
        }.keys
    }

    private class Solid(val rect: FloatRect, val round: Boolean) {
        fun overlaps(other: Solid): Boolean = when {
            round && other.round -> hypot(
                rect.centerX - other.rect.centerX, rect.centerY - other.rect.centerY
            ) < (rect.width + other.rect.width) / 2f
            round -> circleHits(other.rect)
            other.round -> other.circleHits(rect)
            else -> rect.intersects(other.rect)
        }

        private fun circleHits(r: FloatRect) = hypot(
            rect.centerX - rect.centerX.coerceIn(r.left, r.right), rect.centerY - rect.centerY.coerceIn(r.top, r.bottom)
        ) < rect.width / 2f
    }

    private fun solids(id: TouchControlId): List<Solid> =
        if (id == TouchControlId.DPAD) listOfNotNull(geometry.dpad?.bounds).map { Solid(it, round = true) }
        else geometry.buttons.filter { id.bits and it.bit != 0 }.map { Solid(it.rect, it.round) } +
            geometry.utilities.filter { it.action == id.utility }.map { Solid(it.rect, round = false) }

    companion object {
        const val GRID_STEP = 0.05f
        const val MAX_HISTORY = 50
    }
}
