package com.dualdex.adaptive

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.dualdex.companion.ui.CompanionScreenView
import com.dualdex.emulator.GameFrameLayout
import com.dualdex.emulator.TouchOverlayView

/** Where the companion lives relative to the game window. */
enum class HostArrangement {
    /** Companion is a Presentation on another display; the game fills this window. */
    EXTERNAL_PRESENTATION,

    /** One screen: game on the top half, companion on the bottom half. */
    SINGLE_SCREEN_SPLIT
}

/** Pixel rectangles for one [HostArrangement]; [companion] is null when the pane is hidden. */
data class AdaptivePaneBounds(val game: PaneRect, val companion: PaneRect?) {
    data class PaneRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    companion object {
        fun resolve(arrangement: HostArrangement, width: Int, height: Int): AdaptivePaneBounds = when (arrangement) {
            HostArrangement.EXTERNAL_PRESENTATION ->
                AdaptivePaneBounds(PaneRect(0, 0, width, height), null)
            HostArrangement.SINGLE_SCREEN_SPLIT ->
                AdaptivePaneBounds(PaneRect(0, 0, width, height / 2), PaneRect(0, height / 2, width, height))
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

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val bounds = AdaptivePaneBounds.resolve(arrangement, w, h)

        gamePaneHost.measure(exactly(bounds.game.width), exactly(bounds.game.height))
        // The controls sit over the game picture itself, which the game pane sizes (it shrinks to
        // the video aspect under the status bar), so they are measured after it.
        val picture = gamePaneHost.gameView
        if (touchControlsLayer.visibility != View.GONE) {
            touchControlsLayer.measure(
                exactly(picture?.measuredWidth ?: bounds.game.width),
                exactly(picture?.measuredHeight ?: bounds.game.height)
            )
        }
        val companion = bounds.companion
        if (companion != null && localCompanionHost.visibility != View.GONE) {
            localCompanionHost.measure(exactly(companion.width), exactly(companion.height))
        }
        for (overlay in fullWindowOverlays) {
            if (overlay.visibility != View.GONE) overlay.measure(exactly(w), exactly(h))
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val bounds = AdaptivePaneBounds.resolve(arrangement, w, h)
        val game = bounds.game

        // layout() positions the game pane's own children synchronously, so the picture's
        // offsets read below are current.
        gamePaneHost.layout(game.left, game.top, game.right, game.bottom)
        if (touchControlsLayer.visibility != View.GONE) {
            val picture = gamePaneHost.gameView
            val left = game.left + (picture?.left ?: 0)
            val top = game.top + (picture?.top ?: 0)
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
        }
        for (overlay in fullWindowOverlays) {
            if (overlay.visibility != View.GONE) overlay.layout(0, 0, w, h)
        }
    }

    private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size.coerceAtLeast(0), MeasureSpec.EXACTLY)
}
