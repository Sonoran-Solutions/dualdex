package com.dualdex.emulator

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.dualdex.adaptive.InsetsPx
import com.dualdex.adaptive.RectPx
import com.dualdex.companion.ui.DualDexButtonStyle
import com.dualdex.companion.ui.DualDexComponents
import com.dualdex.companion.ui.DualDexTheme
import kotlin.math.hypot
import kotlin.math.roundToInt

/** What the editor is editing. [controlsRect] places the touch-control area inside the editor view. */
data class TouchLayoutEditorTarget(
    val key: TouchLayoutProfileKey,
    val controlsRect: RectPx,
    val request: TouchControlsLayoutRequest
)

/**
 * Full-window layout editor shown over the paused game. Drag a control to move it, pinch or use the
 * toolbar to resize it, and tap empty space to deselect. All layout rules live in
 * [TouchLayoutEditorState]; this view only draws it and feeds it input.
 *
 * Without touch: Tab or the shoulder buttons select a control, arrows move it, +/- resize it, and
 * Enter or A goes to the toolbar, from which Tab or a shoulder button returns. Accessibility services
 * see each control as its own node with move actions.
 *
 * Rotating or folding mid-edit switches to that window shape's own layout and keeps the unsaved edits
 * of the previous one, so [onSave] may report several layouts.
 */
class TouchLayoutEditorOverlayView(
    context: Context,
    private var target: TouchLayoutEditorTarget,
    skin: TouchVisualSkin,
    private val globalOpacity: Float,
    private val loadLayout: (TouchLayoutProfileKey) -> TouchCustomLayout,
    private val onSave: (Map<TouchLayoutProfileKey, TouchCustomLayout>) -> Unit,
    private val onCancel: () -> Unit
) : FrameLayout(context) {

    private val states = LinkedHashMap<TouchLayoutProfileKey, TouchLayoutEditorState>()
    private var state = stateFor(target)
    private val renderer = TouchControlsRenderer().apply {
        this.skin = skin
        opacity = globalOpacity
    }

    private val density get() = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()

    private val gridPaint = Paint().apply { color = 0x33FFFFFF }
    private val safePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x99FFFFFF.toInt() }
    private val blockedPaint = Paint().apply { color = 0x55FF6B6B }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val title = tool("Move toolbar", style = DualDexButtonStyle.GHOST) { toggleToolbarEdge() }
    private val undo = tool("Undo") { state.undo(); refresh() }
    private val redo = tool("Redo") { state.redo(); refresh() }
    private val grid = tool("Grid", "Snap to grid") { toggleGrid() }
    private val reset = tool("Reset", "Reset this layout to the current preset") { state.reset(); refresh() }
    private val save = tool("Save", style = DualDexButtonStyle.PRIMARY) { commit() }
    private val smaller = tool("−", "Smaller") { step(-1) }
    private val larger = tool("+", "Larger") { step(1) }
    private val scaleLabel = label()
    private val opacityLabel = label()
    private val opacityBar = SeekBar(context).apply {
        max = OPACITY_STEPS
        contentDescription = "Control opacity"
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                val id = state.selected
                if (!fromUser || id == null) return
                state.setOpacity(id, opacityFor(progress))
                refresh()
            }
            override fun onStartTrackingTouch(bar: SeekBar) = state.beginGesture()
            override fun onStopTrackingTouch(bar: SeekBar) { state.endGesture(); refresh() }
        })
    }
    private val toolbar = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = DualDexComponents.surface(context, elevated = true)
        contentDescription = "Touch layout toolbar"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = true // Touches between buttons must not reach the controls underneath.
        setPadding(dp(4), 0, dp(4), dp(4))
        fun row(vararg views: Pair<View, Float>) = addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            for ((view, weight) in views) addView(view, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, weight))
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(title, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        row(tool("Cancel") { onCancel() } to 1.2f, undo to 1f, redo to 1f, grid to 1f, reset to 1f, save to 1.1f)
        row(smaller to 1f, scaleLabel to 1f, larger to 1f, opacityBar to 3f, opacityLabel to 1f)
    }
    private val board = Board()
    private val accessHelper = ControlAccessHelper()
    private var toolbarAtBottom = false

    /** Set by the host before layout: the window's touch-safe insets. */
    var windowInsetsPx: InsetsPx = InsetsPx.ZERO
        set(value) {
            if (field == value) return
            field = value
            placeToolbar()
        }

    init {
        ViewCompat.setAccessibilityDelegate(board, accessHelper)
        addView(board, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(toolbar)
        placeToolbar()
        refresh()
    }

    private fun tool(
        text: String, description: String = text, style: DualDexButtonStyle = DualDexButtonStyle.SECONDARY, click: () -> Unit
    ) = DualDexComponents.smallButton(context, text, style, click).apply {
        contentDescription = description
        setPadding(0, 0, 0, 0)
        maxLines = 1
    }

    private fun label() = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = DualDexTheme.Type.compact
        setTextColor(DualDexTheme.Color.textPrimary)
    }

    private fun stateFor(target: TouchLayoutEditorTarget): TouchLayoutEditorState {
        val existing = states[target.key]
        if (existing != null) return existing.also { it.request = target.request }
        return TouchLayoutEditorState(loadLayout(target.key), target.request).also { states[target.key] = it }
    }

    /** Follows a window, fold or console change. */
    fun retarget(next: TouchLayoutEditorTarget) {
        if (next == target) return
        cancelTouch()
        val snap = state.snapToGrid
        target = next
        state = stateFor(next)
        state.snapToGrid = snap
        placeToolbar()
        refresh()
    }

    private fun commit() {
        state.endGesture()
        onSave(states.filterValues { it.isDirty }.mapValues { it.value.layout })
    }

    private fun step(steps: Int) {
        state.selected?.let { state.stepScale(it, steps) }
        refresh()
    }

    private fun toggleGrid() {
        state.snapToGrid = !state.snapToGrid
        refresh()
    }

    private fun toggleToolbarEdge() {
        toolbarAtBottom = !toolbarAtBottom
        placeToolbar()
    }

    /** The toolbar starts on the edge away from a portrait deck and swaps edges when its title is tapped. */
    private fun placeToolbar() {
        val insets = windowInsetsPx
        val room = resources.displayMetrics.widthPixels - insets.left - insets.right - dp(16)
        toolbar.layoutParams = LayoutParams(
            minOf(dp(TOOLBAR_WIDTH_DP), room), LayoutParams.WRAP_CONTENT,
            (if (toolbarAtBottom) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL
        ).apply { setMargins(dp(8), insets.top + dp(8), dp(8), insets.bottom + dp(8)) }
    }

    private fun opacityFor(progress: Int) = TouchControlPlacement.MIN_OPACITY +
        (TouchControlPlacement.MAX_OPACITY - TouchControlPlacement.MIN_OPACITY) * progress / OPACITY_STEPS

    private fun progressFor(opacity: Float) = ((opacity - TouchControlPlacement.MIN_OPACITY) /
        (TouchControlPlacement.MAX_OPACITY - TouchControlPlacement.MIN_OPACITY) * OPACITY_STEPS).roundToInt()

    private fun percent(value: Float) = "${(value * 100).roundToInt()}%"

    private fun refresh() {
        val hadFocus = hasFocus()
        val id = state.selected
        val overlaps = state.overlapping()
        renderer.console = target.key.consoleProfile
        renderer.geometry = state.geometry
        title.text = buildString {
            append(target.key.label).append(" · ").append(id?.label ?: "Tap a control")
            if (overlaps.isNotEmpty()) append(" · ⚠ Overlap")
            append("  ⇅")
        }
        title.contentDescription = "${title.text}. Tap to move the toolbar."
        title.setTextColor(if (overlaps.isEmpty()) DualDexTheme.Color.textPrimary else DualDexTheme.Color.warning)
        undo.isEnabled = state.canUndo
        redo.isEnabled = state.canRedo
        reset.isEnabled = !state.layout.isDefault
        grid.isSelected = state.snapToGrid
        grid.background = DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, state.snapToGrid)
        grid.contentDescription = "Snap to grid, ${if (state.snapToGrid) "on" else "off"}"
        val placement = id?.let { state.layout[it] }
        smaller.isEnabled = placement != null && placement.scale > TouchControlPlacement.MIN_SCALE
        larger.isEnabled = placement != null && placement.scale < TouchControlPlacement.MAX_SCALE
        scaleLabel.text = placement?.let { percent(it.scale) } ?: "–"
        val opacity = placement?.let { it.opacity ?: globalOpacity }
        opacityBar.isEnabled = opacity != null
        if (opacity != null) opacityBar.progress = progressFor(opacity)
        opacityLabel.text = opacity?.let(::percent) ?: "–"
        // Disabling the focused button drops focus, which must not escape to the game underneath.
        if (hadFocus && !hasFocus()) board.requestFocus()
        accessHelper.invalidateRoot()
        board.invalidate()
    }

    private fun drawBoard(canvas: Canvas) {
        canvas.drawColor(SCRIM)
        canvas.save()
        canvas.translate(target.controlsRect.left.toFloat(), target.controlsRect.top.toFloat())
        val safe = state.request.safeRect
        if (state.snapToGrid) {
            val lines = (1f / TouchLayoutEditorState.GRID_STEP).roundToInt()
            for (i in 0..lines) {
                val x = safe.left + safe.width * i / lines
                val y = safe.top + safe.height * i / lines
                canvas.drawLine(x, safe.top, x, safe.bottom, gridPaint)
                canvas.drawLine(safe.left, y, safe.right, y, gridPaint)
            }
        }
        safePaint.strokeWidth = density
        safePaint.pathEffect = DashPathEffect(floatArrayOf(6f * density, 6f * density), 0f)
        canvas.drawRect(safe.left, safe.top, safe.right, safe.bottom, safePaint)
        for (r in state.request.exclusions) {
            // A crease can be zero pixels thick, so it always gets at least a hairline.
            canvas.drawRect(
                r.left.toFloat(), r.top.toFloat(), maxOf(r.right.toFloat(), r.left + density),
                maxOf(r.bottom.toFloat(), r.top + density), blockedPaint
            )
        }
        renderer.draw(canvas, density)
        ringPaint.strokeWidth = 2f * density
        for (id in state.overlapping()) if (id != state.selected) drawRing(canvas, id, DualDexTheme.Color.warning)
        state.selected?.let { drawRing(canvas, it, DualDexTheme.Color.accent) }
        canvas.restore()
    }

    private fun drawRing(canvas: Canvas, id: TouchControlId, color: Int) {
        val bounds = state.geometry.boundsOf(id) ?: return
        val out = 3f * density
        ringPaint.color = color
        canvas.drawRoundRect(
            bounds.left - out, bounds.top - out, bounds.right + out, bounds.bottom + out, 8f * density, 8f * density, ringPaint
        )
    }

    // ---- Touch: one finger drags the control it lands on, a second finger resizes the selection ----

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragging: TouchControlId? = null
    private var moved = false
    private var downX = 0f
    private var downY = 0f
    private var grabX = 0f
    private var grabY = 0f
    private var pinchStart = 0f
    private var pinchScale = 1f

    private fun cancelTouch() {
        state.cancelGesture()
        dragging = null
        pinchStart = 0f
    }

    private fun spread(event: MotionEvent) = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0))

    private fun onBoardTouch(event: MotionEvent): Boolean {
        val x = event.x - target.controlsRect.left
        val y = event.y - target.controlsRect.top
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                moved = false
                downX = x
                downY = y
                dragging = state.hitTest(x, y)
                dragging?.let { id ->
                    state.select(id)
                    state.geometry.boundsOf(id)?.let { grabX = it.centerX - x; grabY = it.centerY - y }
                }
                state.beginGesture()
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount == 2) {
                moved = true
                dragging = null
                pinchStart = spread(event)
                pinchScale = state.selected?.let { state.layout[it].scale } ?: 1f
            }
            MotionEvent.ACTION_MOVE -> {
                val selected = state.selected
                val id = dragging
                if (pinchStart > 0f && event.pointerCount >= 2 && selected != null) {
                    state.setScale(selected, pinchScale * spread(event) / pinchStart)
                } else if (id != null) {
                    if (!moved && hypot(x - downX, y - downY) > slop) moved = true
                    if (moved) state.dragTo(id, x + grabX, y + grabY)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> pinchStart = 0f
            MotionEvent.ACTION_UP -> {
                state.endGesture()
                if (!moved && dragging == null) state.select(null)
                dragging = null
                pinchStart = 0f
            }
            MotionEvent.ACTION_CANCEL -> cancelTouch()
        }
        refresh()
        return true
    }

    // ---- Keyboard, gamepad and accessibility services ----

    /** Keeps directional focus inside the editor instead of wandering to the game or a docked companion. */
    override fun focusSearch(focused: View?, direction: Int): View? =
        FocusFinder.getInstance().findNextFocus(this, focused, direction)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (!board.isFocused && !TouchLayoutEditorState.isSelectionKey(key)) return super.dispatchKeyEvent(event)
        val pressed = event.action == KeyEvent.ACTION_DOWN
        if (key in TOOLBAR_KEYS) {
            // On release, so the button that takes focus never sees the rest of this press.
            if (!pressed) toolbar.requestFocus()
            return true
        }
        if (!pressed) {
            state.endGesture()
            refresh()
            return super.dispatchKeyEvent(event)
        }
        if (!state.onKeyDown(key, event.isShiftPressed)) return super.dispatchKeyEvent(event)
        board.requestFocus()
        refresh()
        state.selected?.let { accessHelper.sendEventForVirtualView(it.ordinal, AccessibilityEvent.TYPE_VIEW_SELECTED) }
        return true
    }

    /** The full-window surface the controls are drawn on. Separate because it hosts virtual nodes only. */
    private inner class Board : View(context) {
        init {
            isFocusable = true
            isFocusableInTouchMode = true
            defaultFocusHighlightEnabled = false // The selection ring shows what keys act on.
            contentDescription = "Touch layout. Tab or shoulder buttons select a control, arrows move it, " +
                "plus and minus resize it, Enter opens the toolbar."
        }

        override fun onDraw(canvas: Canvas) = drawBoard(canvas)

        @SuppressLint("ClickableViewAccessibility") // The virtual nodes carry the click and move actions.
        override fun onTouchEvent(event: MotionEvent) = onBoardTouch(event)

        override fun dispatchHoverEvent(event: MotionEvent): Boolean =
            accessHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus) state.endGesture() // The key release will go to another window.
        }
    }

    private enum class MoveAction(val id: Int, val label: String, val dx: Int, val dy: Int) {
        LEFT(0x7E000001, "Move left", -1, 0), RIGHT(0x7E000002, "Move right", 1, 0),
        UP(0x7E000003, "Move up", 0, -1), DOWN(0x7E000004, "Move down", 0, 1)
    }

    /** One node per control; ids are [TouchControlId] ordinals. */
    private inner class ControlAccessHelper : ExploreByTouchHelper(board) {
        private fun controlFor(virtualViewId: Int) = TouchControlId.values().getOrNull(virtualViewId)

        override fun getVirtualViewAt(x: Float, y: Float): Int =
            state.hitTest(x - target.controlsRect.left, y - target.controlsRect.top)?.ordinal ?: INVALID_ID

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            for (id in state.geometry.controlIds) virtualViewIds.add(id.ordinal)
        }

        @Suppress("DEPRECATION") // ExploreByTouchHelper requires parent-relative bounds.
        override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
            val id = controlFor(virtualViewId)
            val bounds = id?.let { state.geometry.boundsOf(it) }
            if (id == null || bounds == null) {
                // A stale id still needs a description and non-empty bounds.
                node.contentDescription = "Unavailable control"
                node.setBoundsInParent(Rect(0, 0, 1, 1))
                return
            }
            node.contentDescription = state.describe(id)
            node.className = Button::class.java.name
            node.isSelected = id == state.selected
            node.isClickable = true
            node.addAction(AccessibilityActionCompat(AccessibilityNodeInfoCompat.ACTION_CLICK, "Select"))
            for (move in MoveAction.values()) node.addAction(AccessibilityActionCompat(move.id, move.label))
            node.setBoundsInParent(
                Rect(
                    bounds.left.roundToInt(), bounds.top.roundToInt(), bounds.right.roundToInt(), bounds.bottom.roundToInt()
                ).apply { offset(target.controlsRect.left, target.controlsRect.top) }
            )
        }

        override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            val id = controlFor(virtualViewId)?.takeIf { state.geometry.boundsOf(it) != null } ?: return false
            val move = MoveAction.values().firstOrNull { it.id == action }
            if (move == null && action != AccessibilityNodeInfoCompat.ACTION_CLICK) return false
            state.endGesture()
            state.select(id)
            val done = move == null || state.nudge(move.dx, move.dy)
            refresh()
            invalidateVirtualView(virtualViewId)
            sendEventForVirtualView(
                virtualViewId,
                if (move == null) AccessibilityEvent.TYPE_VIEW_CLICKED else AccessibilityEvent.TYPE_VIEW_SELECTED
            )
            return done
        }
    }

    companion object {
        private val TOOLBAR_KEYS = setOf(
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BUTTON_A
        )
        private const val SCRIM = 0x66000000
        private const val TOOLBAR_WIDTH_DP = 360
        private const val OPACITY_STEPS = 17 // 5% each across 15%..100%

        /**
         * Opens the editor over the game. The host activity owns this while it is alive, so Settings can
         * reach it from the companion on either display.
         */
        var requestOpen: (() -> Unit)? = null
    }
}
