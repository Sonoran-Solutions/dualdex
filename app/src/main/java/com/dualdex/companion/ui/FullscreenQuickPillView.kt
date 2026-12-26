package com.dualdex.companion.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.adaptive.RectPx
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Floating quick actions over a fullscreen game. Collapsed it is one draggable 48 dp handle; a tap
 * opens the buttons, wrapped into rows where a single one would cover the touch controls and scrolling
 * below the handle where even those would. All rules live in [FullscreenQuickPillModel]; the host
 * supplies the area in parent coordinates and performs the actions.
 */
class FullscreenQuickPillView(
    context: Context,
    /** Asks for a fresh [setSession]: a controller hotkey changes the speed without telling the pill. */
    private val onOpening: () -> Unit,
    private val onAction: (QuickPillAction) -> Unit
) : ViewGroup(context) {

    var state = FullscreenQuickPillState(lastInteractionMs = SystemClock.uptimeMillis())
        private set

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private var safe = RectPx(0, 0, 0, 0)
    private var avoid: List<RectPx> = emptyList()
    private var boundButtons: List<QuickPillButton>? = null

    private var dot: View? = null
    private var handle: View? = null
    private val buttonViews = mutableListOf<TextView>()

    // The handle and every button get one cell of the same size, at least 48 dp square.
    private var shape = QuickPillShape(1, 1)
    private var cellWidth = 0
    private var cellHeight = 0

    private val grid = ButtonGrid()
    private val scroller = ScrollView(context).apply {
        isFocusable = false
        // The only sign that more buttons follow; not drawn while all of them fit.
        isScrollbarFadingEnabled = false
        addView(grid)
        setOnScrollChangeListener { _, _, _, _, _ ->
            if (state.expanded) update { FullscreenQuickPillModel.touched(it, SystemClock.uptimeMillis()) }
        }
    }

    private val idle = Runnable { update { FullscreenQuickPillModel.idleTick(it, SystemClock.uptimeMillis()) } }

    init {
        rebuildChrome()
    }

    /** Rebuilds children with fresh `dp` values and theme tokens, keeping [state]. */
    fun rebuildChrome() {
        removeAllViews()
        grid.removeAllViews()
        buttonViews.clear()
        boundButtons = null
        background = DualDexComponents.roundedDrawable(
            context, DualDexTheme.Color.elevatedSurface, HANDLE_DP / 2, DualDexTheme.Color.border
        )
        addView(scroller)
        // Above the scroller, which reaches under it when they share a row, but read out before it.
        handle = createHandle().also(::addView)
        handle?.id = generateViewId()
        scroller.accessibilityTraversalAfter = handle?.id ?: NO_ID
        render()
    }

    /** Where the pill may sit and what it must not cover, in the parent's coordinates. */
    fun setArea(safeArea: RectPx, avoidZones: List<RectPx>) {
        if (safeArea == safe && avoidZones == avoid) return
        safe = safeArea
        avoid = avoidZones
        if (resolveShape() != shape) requestLayout()
        reposition(animate = false)
    }

    fun setSession(hasRom: Boolean, speed: Int, raHardcoreActive: Boolean, rewindEnabled: Boolean) = update {
        it.copy(hasRom = hasRom, speed = speed, raHardcoreActive = raHardcoreActive, rewindEnabled = rewindEnabled)
    }

    fun setBattleAlert(active: Boolean) =
        update { FullscreenQuickPillModel.battleAlert(it, active, SystemClock.uptimeMillis()) }

    private fun update(transform: (FullscreenQuickPillState) -> FullscreenQuickPillState) {
        val next = transform(state)
        if (next == state) return
        state = next
        render()
        scheduleIdle()
    }

    private fun scheduleIdle() {
        removeCallbacks(idle)
        // A screen-reader user needs longer than any timeout to walk the buttons.
        if (state.faded || state.dragging || !isAttachedToWindow || accessibility?.isTouchExplorationEnabled == true) return
        val elapsed = SystemClock.uptimeMillis() - state.lastInteractionMs
        postDelayed(idle, (FullscreenQuickPillModel.IDLE_TIMEOUT_MS - elapsed).coerceAtLeast(0L))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleIdle()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(idle)
        animate().cancel()
        super.onDetachedFromWindow()
    }

    private fun render() {
        alpha = state.alpha
        dot?.visibility = if (state.battleAlert) VISIBLE else GONE
        handle?.contentDescription = listOfNotNull(
            QUICK_ACTIONS_LABEL, "battle in progress".takeIf { state.battleAlert },
            if (state.expanded) "expanded" else "collapsed"
        ).joinToString(", ")
        val buttons = FullscreenQuickPillModel.buttons(state)
        if (buttons != boundButtons) bindButtons(buttons)
        scroller.visibility = if (state.expanded) VISIBLE else GONE
    }

    /** Rebinds in place so changing the speed does not drop accessibility focus. */
    private fun bindButtons(buttons: List<QuickPillButton>) {
        boundButtons = buttons
        while (buttonViews.size > buttons.size) grid.removeView(buttonViews.removeAt(buttonViews.lastIndex))
        while (buttonViews.size < buttons.size) {
            val index = buttonViews.size
            buttonViews += DualDexComponents.smallButton(context, "", DualDexButtonStyle.GHOST) {
                boundButtons?.getOrNull(index)?.let { press(it.action) }
            }.also(grid::addView)
        }
        buttons.forEachIndexed { index, button ->
            buttonViews[index].apply {
                text = button.label
                contentDescription = button.contentDescription
                isEnabled = button.enabled
            }
        }
    }

    private fun press(action: QuickPillAction) {
        update { FullscreenQuickPillModel.touched(it, SystemClock.uptimeMillis()) }
        if (FullscreenQuickPillModel.isAllowed(state, action)) onAction(action)
    }

    private fun cells(): List<View> = listOfNotNull(handle) + if (state.expanded) buttonViews else emptyList()

    private fun resolveShape(): QuickPillShape =
        if (cellWidth == 0 || safe.isEmpty) shape
        else FullscreenQuickPillModel.shape(state.anchor, cells().size, cellWidth, cellHeight, safe, avoid)

    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)

    /** In one column the buttons scroll below the handle; otherwise they share its first row. */
    private val scrollerTop get() = if (shape.columns == 1) cellHeight else 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cells = cells()
        cellHeight = context.dp(HANDLE_DP)
        cells.forEach { it.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), exactly(cellHeight)) }
        cellWidth = maxOf(cellHeight, cells.maxOfOrNull { it.measuredWidth } ?: 0)
        // Never reshaped under the finger that is dragging it.
        if (!state.dragging) shape = resolveShape()
        val width = shape.columns * cellWidth
        val height = shape.rows * cellHeight
        handle?.measure(exactly(cellWidth), exactly(cellHeight))
        if (state.expanded) {
            // The cells were just measured at their natural width, and the shape is not in the specs.
            scroller.forceLayout()
            grid.forceLayout()
            scroller.measure(exactly(width), exactly(height - scrollerTop))
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        handle?.layout(0, 0, cellWidth, cellHeight)
        if (state.expanded) scroller.layout(0, scrollerTop, r - l, b - t)
        if (!state.dragging) reposition(animate = false)
    }

    /** The buttons, one cell each, leaving the handle's cell free where they share its row. */
    private inner class ButtonGrid : ViewGroup(context) {
        private val firstCell get() = if (scrollerTop == 0) 1 else 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            buttonViews.forEach { it.measure(exactly(cellWidth), exactly(cellHeight)) }
            val rows = FullscreenQuickPillModel.rows(firstCell + buttonViews.size, shape.columns)
            setMeasuredDimension(shape.columns * cellWidth, rows * cellHeight)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            buttonViews.forEachIndexed { index, button ->
                val x = (firstCell + index) % shape.columns * cellWidth
                val y = (firstCell + index) / shape.columns * cellHeight
                button.layout(x, y, x + cellWidth, y + cellHeight)
            }
        }
    }

    private fun reposition(animate: Boolean) {
        if (width == 0 || height == 0 || safe.isEmpty) return
        val spot = FullscreenQuickPillModel.place(state.anchor, width, height, safe, avoid)
        val x = (spot.left - left).toFloat()
        val y = (spot.top - top).toFloat()
        animate().cancel()
        if (animate && MotionPolicy.shouldAnimate(context)) {
            animate().translationX(x).translationY(y).setDuration(SNAP_MS)
        } else {
            translationX = x
            translationY = y
        }
    }

    @SuppressLint("ClickableViewAccessibility") // The listener only adds dragging; taps go through performClick.
    private fun createHandle(): View = FrameLayout(context).apply {
        contentDescription = QUICK_ACTIONS_LABEL
        isClickable = true
        isFocusable = true
        setOnClickListener {
            if (!state.expanded) {
                onOpening()
                scroller.scrollTo(0, 0)
            }
            update { FullscreenQuickPillModel.toggled(it, SystemClock.uptimeMillis()) }
        }
        addView(TextView(context).apply {
            text = "⋮⋮"
            gravity = Gravity.CENTER
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(DualDexTheme.Color.textPrimary)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val dotSize = context.dp(DOT_DP)
        dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(DualDexTheme.Color.danger)
            }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }.also {
            addView(it, FrameLayout.LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.END).apply {
                topMargin = dotSize / 2
                marginEnd = dotSize / 2
            })
        }

        var downX = 0f
        var downY = 0f
        var startX = 0f
        var startY = 0f
        setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = this@FullscreenQuickPillView.x
                    startY = this@FullscreenQuickPillView.y
                    update { FullscreenQuickPillModel.touched(it, SystemClock.uptimeMillis()) }
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!state.dragging && maxOf(abs(dx), abs(dy)) > touchSlop) {
                        this@FullscreenQuickPillView.animate().cancel()
                        update { FullscreenQuickPillModel.dragStarted(it, SystemClock.uptimeMillis()) }
                    }
                    if (state.dragging) dragTo(startX + dx, startY + dy)
                }
                MotionEvent.ACTION_UP -> if (state.dragging) endDrag() else view.performClick()
                MotionEvent.ACTION_CANCEL -> if (state.dragging) endDrag()
            }
            true
        }
    }

    private fun dragTo(x: Float, y: Float) {
        val spot = FullscreenQuickPillModel.clamp(x.roundToInt(), y.roundToInt(), width, height, safe)
        this.x = spot.left.toFloat()
        this.y = spot.top.toFloat()
    }

    private fun endDrag() {
        val left = x.roundToInt()
        val top = y.roundToInt()
        val anchor = FullscreenQuickPillModel.snap(RectPx(left, top, left + width, top + height), safe)
        update { FullscreenQuickPillModel.dragEnded(it, anchor, SystemClock.uptimeMillis()) }
        // A different shape fits the new spot: the layout pass places it.
        if (resolveShape() != shape) requestLayout() else reposition(animate = true)
    }

    private companion object {
        const val QUICK_ACTIONS_LABEL = "Quick actions"
        const val HANDLE_DP = 48
        const val DOT_DP = 10
        const val SNAP_MS = 160L
    }
}
