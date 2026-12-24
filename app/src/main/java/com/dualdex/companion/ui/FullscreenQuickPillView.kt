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
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.dualdex.adaptive.RectPx
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Floating quick actions over a fullscreen game. Collapsed it is one draggable 48 dp handle; a tap
 * opens the buttons. All rules live in [FullscreenQuickPillModel]; the host supplies the area in
 * parent coordinates and performs the actions.
 */
class FullscreenQuickPillView(
    context: Context,
    /** Asks for a fresh [setSession]: a controller hotkey changes the speed without telling the pill. */
    private val onOpening: () -> Unit,
    private val onAction: (QuickPillAction) -> Unit
) : LinearLayout(context) {

    var state = FullscreenQuickPillState(lastInteractionMs = SystemClock.uptimeMillis())
        private set

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val accessibility = context.getSystemService(AccessibilityManager::class.java)
    private var safe = RectPx(0, 0, 0, 0)
    private var avoid: List<RectPx> = emptyList()
    private var boundButtons: List<QuickPillButton>? = null

    private var dot: View? = null
    private var handle: View? = null
    private val row = LinearLayout(context).apply { orientation = HORIZONTAL }
    // A window too narrow for every button scrolls them instead of shrinking the touch targets.
    private val scroller = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }
    private val idle = Runnable { update { FullscreenQuickPillModel.idleTick(it, SystemClock.uptimeMillis()) } }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        rebuildChrome()
    }

    /** Rebuilds children with fresh `dp` values and theme tokens, keeping [state]. */
    fun rebuildChrome() {
        removeAllViews()
        row.removeAllViews()
        boundButtons = null
        background = DualDexComponents.roundedDrawable(
            context, DualDexTheme.Color.elevatedSurface, HANDLE_DP / 2, DualDexTheme.Color.border
        )
        val size = context.dp(HANDLE_DP)
        handle = createHandle().also { addView(it, LayoutParams(size, size)) }
        addView(scroller, LayoutParams(LayoutParams.WRAP_CONTENT, size))
        render()
    }

    /** Where the pill may sit and what it must not cover, in the parent's coordinates. */
    fun setArea(safeArea: RectPx, avoidZones: List<RectPx>) {
        if (safeArea == safe && avoidZones == avoid) return
        safe = safeArea
        avoid = avoidZones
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
        scroller.visibility = if (state.expanded) VISIBLE else GONE
        dot?.visibility = if (state.battleAlert) VISIBLE else GONE
        handle?.contentDescription = listOfNotNull(
            "Quick actions", "battle in progress".takeIf { state.battleAlert },
            if (state.expanded) "expanded" else "collapsed"
        ).joinToString(", ")
        val buttons = FullscreenQuickPillModel.buttons(state)
        if (buttons != boundButtons) bindButtons(buttons)
    }

    /** Rebinds in place so changing the speed does not drop accessibility focus. */
    private fun bindButtons(buttons: List<QuickPillButton>) {
        boundButtons = buttons
        while (row.childCount > buttons.size) row.removeViewAt(row.childCount - 1)
        while (row.childCount < buttons.size) {
            val index = row.childCount
            row.addView(
                DualDexComponents.smallButton(context, "", DualDexButtonStyle.GHOST) {
                    boundButtons?.getOrNull(index)?.let { press(it.action) }
                },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
            )
        }
        buttons.forEachIndexed { index, button ->
            (row.getChildAt(index) as TextView).apply {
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

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!state.dragging) reposition(animate = false)
    }

    private fun reposition(animate: Boolean) {
        if (width == 0 || height == 0 || safe.isEmpty) return
        val spot = FullscreenQuickPillModel.place(state.anchor, width, height, safe, avoid)
        val x = (spot.left - left).toFloat()
        val y = (spot.top - top).toFloat()
        animate().cancel()
        if (animate) {
            animate().translationX(x).translationY(y).setDuration(SNAP_MS)
        } else {
            translationX = x
            translationY = y
        }
    }

    @SuppressLint("ClickableViewAccessibility") // The listener only adds dragging; taps go through performClick.
    private fun createHandle(): View = FrameLayout(context).apply {
        isClickable = true
        isFocusable = true
        setOnClickListener {
            if (!state.expanded) onOpening()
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
        reposition(animate = true)
    }

    private companion object {
        const val HANDLE_DP = 48
        const val DOT_DP = 10
        const val SNAP_MS = 160L
    }
}
