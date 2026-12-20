package com.dualdex.adaptive

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.dualdex.companion.ui.CompanionScreenView
import com.dualdex.emulator.GameFrameLayout
import com.dualdex.emulator.TouchOverlayView

data class EdgeInsetsPx(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

data class AdaptiveWindowInsets(
    val renderSafe: EdgeInsetsPx = EdgeInsetsPx(),
    val touchSafe: EdgeInsetsPx = EdgeInsetsPx(),
    val ime: EdgeInsetsPx = EdgeInsetsPx()
)

/** Where the companion lives relative to the game window. */
enum class HostArrangement {
    /** Companion is a Presentation on another display; the game fills this window. */
    EXTERNAL_PRESENTATION,

    /** One screen: game on the top half, companion on the bottom half. */
    SINGLE_SCREEN_SPLIT
}

/** Pixel rectangles for one [HostArrangement]; [companion] is null when the pane is hidden. */
data class AdaptivePaneBounds(val game: PaneRect, val companion: PaneRect?, val imePadding: Int = 0) {
    data class PaneRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    companion object {
        fun resolve(
            arrangement: HostArrangement, width: Int, height: Int,
            safe: EdgeInsetsPx = EdgeInsetsPx(), expanded: Boolean = false, imeBottom: Int = 0,
            lastNonImeRenderSafeBottom: Int = safe.bottom
        ): AdaptivePaneBounds {
            val left = safe.left.coerceAtMost(width)
            val top = safe.top.coerceAtMost(height)
            val right = (width - safe.right).coerceAtLeast(left)
            val bottom = (height - safe.bottom).coerceAtLeast(top)
            return when (arrangement) {
                HostArrangement.EXTERNAL_PRESENTATION ->
                    AdaptivePaneBounds(PaneRect(left, top, right, bottom), null)
                HostArrangement.SINGLE_SCREEN_SPLIT -> {
                    // The IME may reveal a hidden navigation bar. Only the companion follows it.
                    val gameInset = if (imeBottom > 0) lastNonImeRenderSafeBottom else safe.bottom
                    val gameBottom = (height - gameInset).coerceAtLeast(top)
                    val mid = top + (gameBottom - top) / 2
                    val overlap = (imeBottom - (height - bottom)).coerceAtLeast(0)
                    // A landscape keyboard can cover the entire lower half. Extend only the
                    // companion over the picture to retain its editor viewport above the padding.
                    val companionTop = if (expanded) top else (mid - overlap).coerceAtLeast(top)
                    AdaptivePaneBounds(
                        PaneRect(left, top, right, mid),
                        PaneRect(left, companionTop, right, bottom),
                        overlap
                    )
                }
            }
        }
    }
}

/**
 * The activity's only content view, installed once. Its children are added here, in Z-order, and
 * never removed: switching [arrangement] only re-measures and re-lays them out, so the emulator's
 * GLSurfaceView inside [gamePaneHost] keeps its surface across display, style, and density changes.
 *
 * The game pane snaps to its new bounds; nothing here animates its size, raises its Z-order, or
 * clips it with an outline.
 */
class AdaptiveRootContainer(
    context: Context,
    val gamePaneHost: GameFrameLayout,
    val touchControlsLayer: TouchOverlayView
) : ViewGroup(context) {

    private var insets = AdaptiveWindowInsets()
    private var lastNonImeRenderSafeBottom = 0
    private var lastNonImeTouchSafeBottom = 0
    private val controlsBottomInset: Int
        get() = if (arrangement == HostArrangement.SINGLE_SCREEN_SPLIT && insets.ime.bottom > 0)
            lastNonImeTouchSafeBottom else insets.touchSafe.bottom
    private var revealEditor = false
    var onGameTouch: (() -> Unit)? = null

    fun updateInsets(renderSafe: EdgeInsetsPx, touchSafe: EdgeInsetsPx, ime: EdgeInsetsPx) {
        val next = AdaptiveWindowInsets(renderSafe, touchSafe, ime)
        if (next == insets) return
        if (ime.bottom == 0) {
            lastNonImeRenderSafeBottom = renderSafe.bottom
            lastNonImeTouchSafeBottom = touchSafe.bottom
        }
        insets = next
        revealEditor = ime.bottom > 0
        floatingChromeLayer.setPadding(touchSafe.left, touchSafe.top, touchSafe.right, touchSafe.bottom)
        requestLayout()
    }

    // Observe before TouchOverlayView consumes the down, without stealing its pointer stream.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!sheetOpen && event.actionMasked == MotionEvent.ACTION_DOWN &&
            event.x >= gamePaneHost.left && event.x < gamePaneHost.right &&
            event.y >= gamePaneHost.top && event.y < gamePaneHost.bottom &&
            (localCompanionHost.visibility != VISIBLE || event.y < localCompanionHost.top)
        ) onGameTouch?.invoke()
        return super.dispatchTouchEvent(event)
    }

    var sheetOpen = false
        set(value) {
            if (field == value) return
            field = value
            gamePaneHost.descendantFocusability = if (value) FOCUS_BLOCK_DESCENDANTS else FOCUS_AFTER_DESCENDANTS
            if (value) gamePaneHost.clearFocus()
            gamePaneHost.importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            touchControlsLayer.importantForAccessibility = gamePaneHost.importantForAccessibility
            requestLayout()
        }

    /** Reserved for the Phase 3 battle glance HUD. */
    val glanceHudHost = FrameLayout(context).apply { visibility = View.GONE }

    /** Reserved for the Phase 2 modal-sheet scrim. */
    val overlayScrimView = View(context).apply { visibility = View.GONE }

    /** Holds the activity-context companion in [HostArrangement.SINGLE_SCREEN_SPLIT]. */
    val localCompanionHost = FrameLayout(context).apply { visibility = View.GONE }

    /** Holds chrome floating over the game in [HostArrangement.EXTERNAL_PRESENTATION]. */
    val floatingChromeLayer = FrameLayout(context)

    /** Layers that always cover the whole window; cached so measure/layout allocate nothing. */
    private val fullWindowOverlays: Array<View> = arrayOf(glanceHudHost, overlayScrimView, floatingChromeLayer)

    var arrangement: HostArrangement = HostArrangement.EXTERNAL_PRESENTATION
        set(value) {
            if (field == value) return
            field = value
            applyArrangementVisibility()
            requestLayout()
        }

    init {
        addView(gamePaneHost)
        addView(touchControlsLayer)
        addView(glanceHudHost)
        addView(overlayScrimView)
        addView(localCompanionHost)
        addView(floatingChromeLayer)
        applyArrangementVisibility()
    }

    private fun applyArrangementVisibility() {
        val split = arrangement == HostArrangement.SINGLE_SCREEN_SPLIT
        localCompanionHost.visibility = if (split) View.VISIBLE else View.GONE
        floatingChromeLayer.visibility = if (split) View.GONE else View.VISIBLE
    }

    /** Shows [view] as the local companion, replacing any previous one; null clears it. */
    fun setLocalCompanionView(view: CompanionScreenView?) {
        localCompanionHost.removeAllViews()
        if (view != null) {
            localCompanionHost.addView(
                view,
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
        }
    }

    /** Detaches the local companion. The caller still owns it and must release it. */
    fun clearLocalCompanionView() = setLocalCompanionView(null)

    private fun paneBounds(w: Int, h: Int) = AdaptivePaneBounds.resolve(
        arrangement, w, h, insets.renderSafe, sheetOpen, insets.ime.bottom, lastNonImeRenderSafeBottom
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val bounds = paneBounds(w, h)

        gamePaneHost.measure(exactly(bounds.game.width), exactly(bounds.game.height))
        // The controls sit over the game picture itself, which the game pane sizes (it shrinks to
        // the video aspect under the status bar), so they are measured after it.
        val picture = gamePaneHost.gameView
        if (touchControlsLayer.visibility != View.GONE) {
            val game = bounds.game
            val safe = insets.touchSafe
            val safeWidth = minOf(game.right, w - safe.right) - maxOf(game.left, safe.left)
            val safeHeight = minOf(game.bottom, h - controlsBottomInset) - maxOf(game.top, safe.top)
            touchControlsLayer.measure(
                exactly(minOf(safeWidth, picture?.measuredWidth ?: game.width)),
                exactly(minOf(safeHeight, picture?.measuredHeight ?: game.height))
            )
        }
        val companion = bounds.companion
        if (companion != null && localCompanionHost.visibility != View.GONE) {
            localCompanionHost.isClickable = sheetOpen || bounds.imePadding > 0
            localCompanionHost.setPadding(0, 0, 0, bounds.imePadding)
            localCompanionHost.measure(exactly(companion.width), exactly(companion.height))
        }
        for (overlay in fullWindowOverlays) {
            if (overlay.visibility != View.GONE) overlay.measure(exactly(w), exactly(h))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val bounds = paneBounds(w, h)
        val game = bounds.game

        // layout() positions the game pane's own children synchronously, so the picture's
        // offsets read below are current.
        gamePaneHost.layout(game.left, game.top, game.right, game.bottom)
        if (touchControlsLayer.visibility != View.GONE) {
            val picture = gamePaneHost.gameView
            val safe = insets.touchSafe
            val left = (game.left + (picture?.left ?: 0))
                .coerceAtMost(w - safe.right - touchControlsLayer.measuredWidth).coerceAtLeast(safe.left)
            val top = (game.top + (picture?.top ?: 0))
                .coerceAtMost(h - controlsBottomInset - touchControlsLayer.measuredHeight).coerceAtLeast(safe.top)
            touchControlsLayer.layout(
                left,
                top,
                left + touchControlsLayer.measuredWidth,
                top + touchControlsLayer.measuredHeight
            )
        }
        val companion = bounds.companion
        if (companion != null && localCompanionHost.visibility != View.GONE) {
            localCompanionHost.layout(companion.left, companion.top, companion.right, companion.bottom)
            if (revealEditor) {
                revealEditor = false
                localCompanionHost.findFocus()?.let { editor ->
                    editor.requestRectangleOnScreen(Rect(0, 0, editor.width, editor.height), true)
                }
            }
        }
        for (overlay in fullWindowOverlays) {
            if (overlay.visibility != View.GONE) overlay.layout(0, 0, w, h)
        }
    }

    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.EXACTLY)
}
