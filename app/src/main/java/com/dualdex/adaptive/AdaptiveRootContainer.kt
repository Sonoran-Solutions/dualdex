package com.dualdex.adaptive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import com.dualdex.DisplayDescriptor
import com.dualdex.DisplaySelectionPolicy
import com.dualdex.EmulationSessionHolder
import com.dualdex.companion.ui.BattleGlanceDisplayMode
import com.dualdex.companion.ui.BattleGlanceHudView
import com.dualdex.companion.ui.CompanionScreenView
import com.dualdex.companion.ui.DualDexComponents
import com.dualdex.companion.ui.DualDexTheme
import com.dualdex.companion.ui.ExternalDisplayBannerController
import com.dualdex.companion.ui.ExternalDisplayBannerState
import com.dualdex.companion.ui.ExternalDisplayRoleBanner
import com.dualdex.companion.ui.FullscreenQuickPillModel
import com.dualdex.companion.ui.FullscreenQuickPillView
import com.dualdex.companion.ui.QuickPillAction
import com.dualdex.companion.ui.readDisplaysOrNull
import com.dualdex.emulator.CoreOwner
import com.dualdex.emulator.EmulatorSurfaceView
import com.dualdex.emulator.GameFrameLayout
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.TouchControlsGeometry
import com.dualdex.emulator.TouchControlsLayoutEngine
import com.dualdex.emulator.TouchControlsLayoutRequest
import com.dualdex.emulator.TouchOverlayView
import com.dualdex.emulator.TouchUtilityAction
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.settings.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

typealias EdgeInsetsPx = InsetsPx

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

/** Keep negative offsets when a deck sits entirely below the video. */
internal fun ResolvedAdaptiveLayout.videoInControls(): RectPx? {
    val video = videoViewportRect ?: return null
    val controls = touchControlsRect ?: return null
    return RectPx(video.left - controls.left, video.top - controls.top,
        video.right - controls.left, video.bottom - controls.top)
}

/**
 * Runs [action] on the ROM the user [confirmed], or returns null without running it when another ROM
 * is active by now or this session has lost the core. [action] never sees a ROM read afterwards.
 *
 * Both are checked under the lock every save, load and ROM switch holds, and [action] runs without
 * releasing it: a session that took the core over while this waited for the lock is never acted on.
 */
internal fun <T : Any> runOnConfirmedRom(
    confirmed: RomIdentity, activeRom: () -> RomIdentity?, ownsCore: () -> Boolean, action: (RomIdentity) -> T
): T? = synchronized(SaveStateManager.globalSaveLock) {
    if (ownsCore() && activeRom() == confirmed) action(confirmed) else null
}

/** Every on-screen control's touch target, in the coordinates [origin] is expressed in. */
internal fun TouchControlsGeometry.touchZones(origin: RectPx): List<RectPx> =
    // The D-pad also claims touches in a slop ring around what it draws.
    (listOfNotNull(dpad?.run { copy(radius = radius * TouchControlsLayoutEngine.DPAD_SLOP).bounds }) +
        buttons.map { it.hitRect } + utilities.map { it.hitRect }).map {
        RectPx(origin.left + floor(it.left).toInt(), origin.top + floor(it.top).toInt(),
            origin.left + ceil(it.right).toInt(), origin.top + ceil(it.bottom).toInt())
    }

internal val CompanionHostMode.isModal get() =
    this == CompanionHostMode.MODAL_SIDE_SHEET || this == CompanionHostMode.MODAL_FULL_SHEET

/** The permanent children are installed in compositing order. Only the sheet and scrim move. */
class AdaptiveRootContainer(
    context: Context,
    val gamePaneHost: GameFrameLayout,
    val touchControlsLayer: TouchOverlayView,
    private val glanceHudView: BattleGlanceHudView
) : ViewGroup(context) {
    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()
    private var lastNonImeRenderSafeBottom = 0
    private var lastNonImeTouchSafeBottom = 0
    private var render = InsetsPx.ZERO
    private var touch = InsetsPx.ZERO
    private var ime = InsetsPx.ZERO
    private var revealEditor = false
    var onGeometryChanged: (() -> Unit)? = null
    var onGameTouch: (() -> Unit)? = null
    var onToggle: (() -> Unit)? = null
    var onRecoverTouch: (() -> Unit)? = null
    var resolved: ResolvedAdaptiveLayout? = null
        private set
    var sheetOpen = false
        private set
    val localCompanionVisible get() = sheetOpen || when (resolved?.companionHostMode) {
        CompanionHostMode.DOCKED_RIGHT, CompanionHostMode.DOCKED_BOTTOM -> true
        else -> false
    }
    private var canRecover = false

    private var foldSummaries: List<WindowManagerCompat.FoldSummary> = emptyList()
    private val windowLoc = IntArray(2)
    private var rootWindowX = 0
    private var rootWindowY = 0

    /** Fold bounds arrive window-relative; the policy needs them relative to this root. */
    private fun resolveFold(rootWidth: Int, rootHeight: Int): FoldSnapshot? {
        if (foldSummaries.isEmpty()) return null
        if (isAttachedToWindow) getLocationInWindow(windowLoc) else windowLoc.fill(0)
        return FoldGeometryMapper.resolve(foldSummaries, windowLoc[0], windowLoc[1], rootWidth, rootHeight)
    }

    fun geometry(bounds: RectPx) = WindowGeometrySnapshot(
        bounds, resources.displayMetrics.density, render, touch, ime,
        fold = resolveFold(bounds.width, bounds.height)
    )

    fun updateFoldSummaries(summaries: List<WindowManagerCompat.FoldSummary>) {
        if (summaries == foldSummaries) return
        val before = resolveFold(measuredWidth, measuredHeight)
        foldSummaries = summaries
        if (resolveFold(measuredWidth, measuredHeight) != before) onGeometryChanged?.invoke()
    }

    fun updateInsets(renderSafe: InsetsPx, touchSafe: InsetsPx, keyboard: InsetsPx) {
        if (keyboard.bottom == 0) {
            lastNonImeRenderSafeBottom = renderSafe.bottom
            lastNonImeTouchSafeBottom = touchSafe.bottom
        }
        val nextRender = renderSafe.copy(bottom = lastNonImeRenderSafeBottom)
        val nextTouch = touchSafe.copy(bottom = lastNonImeTouchSafeBottom)
        if (nextRender == render && nextTouch == touch && keyboard == ime) return
        render = nextRender
        touch = nextTouch
        ime = keyboard
        revealEditor = ime.bottom > 0
        floatingChromeLayer.setPadding(touch.left, touch.top, touch.right, touch.bottom)
        onGeometryChanged?.invoke()
        requestLayout()
    }

    val glanceHudHost = FrameLayout(context)
    val overlayScrimView = View(context).apply {
        setBackgroundColor(0x99000000.toInt())
        setOnClickListener { if (sheetOpen) onToggle?.invoke() }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    val localCompanionHost = FrameLayout(context).apply { isClickable = true }
    val floatingChromeLayer = FrameLayout(context)
    private fun pill(label: String, click: () -> Unit) = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        textSize = 13f
        // Stay one 48 dp row at large font scales.
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        isFocusable = true
        setOnClickListener { click() }
    }
    private val timer = Handler(Looper.getMainLooper())
    private val recovery = pill("🎮 Show Touch Controls") {
        dismissRecovery()
        onRecoverTouch?.invoke()
    }
    private val hideRecovery = Runnable { recovery.visibility = GONE }

    private val viewModel get() = glanceHudView.viewModel
    private val settings = SettingsManager(context)
    private var chromeScope: CoroutineScope? = null

    private val quickPill = FullscreenQuickPillView(context, ::refreshQuickPill, ::onQuickPillAction)

    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val isDualScreenHandheld = DisplaySelectionPolicy.isKnownDualScreenHandheld(
        Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty(), Build.MODEL.orEmpty()
    )
    /** Null when the displays could not be read. */
    private var displays: List<DisplayDescriptor>? = null
    private var displayLabels: Map<Int, String> = emptyMap()
    private var topology: DisplayTopology = DisplayTopology.SingleWindow
    private val bannerController = ExternalDisplayBannerController()
    private val displayBanner = ExternalDisplayRoleBanner(context, ::swapDisplays) {
        bannerController.dismiss(it)
        refreshDisplayBanner()
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = readDisplays()
        override fun onDisplayRemoved(displayId: Int) = readDisplays()
        override fun onDisplayChanged(displayId: Int) = readDisplays()
    }

    init {
        addView(gamePaneHost)
        addView(touchControlsLayer)
        addView(glanceHudHost)
        addView(overlayScrimView)
        addView(localCompanionHost)
        addView(floatingChromeLayer)
        glanceHudHost.addView(glanceHudView, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        floatingChromeLayer.addView(recovery)
        quickPill.visibility = GONE
        floatingChromeLayer.addView(quickPill, FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.LEFT))
        floatingChromeLayer.addView(displayBanner)
        // The host's restore button comes and goes with the companion window, without a new layout.
        floatingChromeLayer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> post { refreshDisplayBanner() } }
        overlayScrimView.visibility = GONE
        localCompanionHost.visibility = GONE
        overlayScrimView.translationZ = 0f
        localCompanionHost.translationZ = 0f
        floatingChromeLayer.translationZ = 2f
        refreshChrome()
        gamePaneHost.setOnClickListener { showRecovery() }
        gamePaneHost.isFocusable = false
        gamePaneHost.isClickable = false
    }

    fun refreshChrome() {
        dismissRecovery()
        // Density can change in place without new pixel bounds; dp-bounded controls must rebuild.
        touchControlsLayer.invalidateGeometry()
        glanceHudView.rebuildChrome()
        quickPill.rebuildChrome()
        displayBanner.rebuildChrome()
        // Below both the peek pill and the host's "Restore Companion" button.
        displayBanner.layoutParams = FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(BANNER_TOP_DP)
            marginStart = dp(8)
            marginEnd = dp(8)
        }
        with(recovery) {
            setTextColor(DualDexTheme.Color.textPrimary)
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48), Gravity.CENTER)
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(DualDexTheme.Color.surface)
                setStroke(dp(1), DualDexTheme.Color.accent)
            }
        }
        resolved?.let { stylePanel(it.companionHostMode) }
    }

    private fun showRecovery() {
        if (!canRecover) return
        dismissRecovery()
        recovery.visibility = VISIBLE
        timer.postDelayed(hideRecovery, 3000L)
    }

    private fun dismissRecovery() {
        timer.removeCallbacks(hideRecovery)
        recovery.visibility = GONE
    }

    /** Highlights both ways into the companion while an unanswered battle is in progress. */
    fun setBattlePulse(pulsing: Boolean) {
        glanceHudView.setBattlePulse(pulsing)
        touchControlsLayer.battlePulseActive = pulsing
        quickPill.setBattleAlert(pulsing)
    }

    // -- Fullscreen quick pill ------------------------------------------------------------------

    private val emulatorView get() = gamePaneHost.gameView as? EmulatorSurfaceView
    private fun activeRom() = viewModel.activeRomIdentity.value?.takeIf { it.isValid }

    private fun refreshQuickPill(): Unit = quickPill.setSession(
        hasRom = activeRom() != null,
        speed = emulatorView?.getSpeedMultiplier() ?: 1,
        raHardcoreActive = viewModel.coreCoordinator.raHardcorePolicy.isHardcoreActive,
        rewindEnabled = settings.isRewindEnabled
    )

    private fun placeQuickPill(layout: ResolvedAdaptiveLayout, input: AdaptiveLayoutInput) {
        val visible = FullscreenQuickPillModel.isVisible(layout, input.geometry.renderSafeRect, sheetOpen)
        quickPill.visibility = if (visible) VISIBLE else GONE
        if (!visible) return
        refreshQuickPill()
        val controls = layout.touchControlsRect
        val zones = if (controls == null) emptyList() else with(touchControlsLayer) {
            TouchControlsLayoutEngine.compute(
                TouchControlsLayoutRequest(
                    widthPx = controls.width,
                    heightPx = controls.height,
                    density = resources.displayMetrics.density,
                    layout = controlsLayout,
                    videoViewport = videoViewportInView,
                    touchSafeInsets = touchSafeInsetsInView,
                    scale = controlsScale,
                    utilityOnly = utilityOnlyMode,
                    rewindAvailable = rewindAvailable,
                    ergonomics = ergonomics
                )
            ).touchZones(controls)
        }
        quickPill.setArea(input.geometry.touchSafeRect, zones + listOfNotNull(layout.glanceHudRect))
    }

    private fun onQuickPillAction(action: QuickPillAction) {
        when (action) {
            QuickPillAction.EXPAND_COMPANION -> glanceHudView.requestExpand()
            QuickPillAction.FAST_FORWARD -> {
                val emulator = emulatorView ?: return
                val speed = FullscreenQuickPillModel.nextSpeed(emulator.getSpeedMultiplier())
                emulator.setSpeedMultiplier(speed)
                touchControlsLayer.fastForwardActive = speed > 1
                settings.setRomSpeed(activeRom()?.storageKey, speed)
                refreshQuickPill()
            }
            QuickPillAction.QUICK_SAVE -> activeRom()?.let { runQuickState(it, save = true) }
            // Replaces unsaved progress, so it is never a single tap next to the game.
            QuickPillAction.QUICK_LOAD -> {
                val identity = activeRom() ?: return
                val ownsCore = coreOwnership()
                DualDexComponents.confirm(
                    context, "Quick Load?", "Replace current progress with the quick save?", "Load",
                    owner = this, isCurrent = { identity == activeRom() && ownsCore() }
                ) { runQuickState(identity, save = false) }
            }
            QuickPillAction.REWIND -> touchControlsLayer.onUtilityAction?.invoke(TouchUtilityAction.REWIND)
            QuickPillAction.PAUSE_MENU -> touchControlsLayer.onUtilityAction?.invoke(TouchUtilityAction.PAUSE_SAVE)
        }
    }

    /**
     * A check, usable from any thread, that turns false once a newer session has taken the process-wide
     * core over or this one has ended. Call this itself on the main thread, while the activity lives.
     */
    private fun coreOwnership(): () -> Boolean {
        val token = (context as? ViewModelStoreOwner)
            ?.let { ViewModelProvider(it)[EmulationSessionHolder::class.java].coreOwnerToken }
        return { token != null && CoreOwner.process.isOwner(token) }
    }

    /**
     * Acts only on [confirmed], the ROM the user chose this for. The save manager then checks it against
     * the ROM the core holds, and Hardcore, under the same lock.
     */
    private fun runQuickState(confirmed: RomIdentity, save: Boolean) {
        val app = context.applicationContext
        val ownsCore = coreOwnership()
        // Not chromeScope: leaving the screen must not cancel a save that has started.
        CoroutineScope(Dispatchers.IO).launch {
            val message = try {
                runOnConfirmedRom(confirmed, ::activeRom, ownsCore) { identity ->
                    val manager = SaveStateManager.getInstance(app)
                    if (save) {
                        if (manager.quickSave(identity)) "Quick saved" else UserFacingErrorMapper.saveStateWriteFailed("Quick Save")
                    } else {
                        val outcome = manager.quickLoadDetailed(identity)
                        if (outcome.success) "Quick loaded"
                        else outcome.userMessage ?: UserFacingErrorMapper.invalidOrIncompatibleSaveState("Quick Save")
                    }
                } ?: "The game changed; nothing was ${if (save) "saved" else "loaded"}."
            } catch (e: Exception) {
                UserFacingErrorMapper.fromThrowable(
                    e,
                    if (save) UserFacingErrorMapper.ErrorContext.SAVE_STATE_SAVE
                    else UserFacingErrorMapper.ErrorContext.SAVE_STATE_LOAD
                )
            }
            withContext(Dispatchers.Main) { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
        }
    }

    // -- External monitor banner (SD-1) -----------------------------------------------------------

    /** Any display can vanish between two reads, and some firmware throws from the calls themselves. */
    private fun readDisplays() {
        displays = readDisplaysOrNull {
            val manager = displayManager ?: return@readDisplaysOrNull null
            val presentationIds =
                manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).map { it.displayId }.toSet()
            val connected = manager.displays
            displayLabels = connected.associate { it.displayId to it.name.orEmpty() }
            connected.map { d ->
                val isDefault = d.displayId == Display.DEFAULT_DISPLAY
                val isPresentation = d.displayId in presentationIds
                // May throw: a made-up size would pass a connected monitor off as unplugged.
                val mode = d.mode
                DisplayDescriptor(
                    displayId = d.displayId,
                    isPresentationCategory = isPresentation,
                    isDefaultDisplay = isDefault,
                    widthPx = mode.physicalWidth,
                    heightPx = mode.physicalHeight,
                    isBuiltInDisplay = isDefault || DisplaySelectionPolicy.isLikelyBuiltInSecondaryDisplay(
                        d.displayId, isDefault, isPresentation, d.flags, d.name, isDualScreenHandheld
                    )
                )
            }
        }
        refreshDisplayBanner()
    }

    /**
     * The display the companion window is on. The host commits the topology only after that window is
     * shown, but keeps it when the window is dismissed later and offers its restore button instead.
     */
    private fun attachedCompanionDisplayId(): Int? {
        val external = topology as? DisplayTopology.ExternalCompanionDisplay ?: return null
        val restoreOffered = (0 until floatingChromeLayer.childCount).map(floatingChromeLayer::getChildAt).any {
            it.visibility == VISIBLE && it !== recovery && it !== quickPill && it !== displayBanner
        }
        return external.displayId.takeIf { !restoreOffered }
    }

    private fun refreshDisplayBanner() {
        // Off-window there is no host display to compare against; attaching reads the displays again.
        val host = display?.displayId ?: return
        val state = bannerController.resolve(
            host, displays, displayLabels, attachedCompanionDisplayId(), settings.externalMonitorRole, isDualScreenHandheld
        )
        displayBanner.bind(state.takeIf { !sheetOpen })
    }

    /** The host listens for this setting and re-routes the displays itself. */
    private fun swapDisplays(state: ExternalDisplayBannerState) {
        settings.externalMonitorRole = state.role.toggled()
        refreshDisplayBanner()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        chromeScope?.cancel()
        chromeScope = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope ->
            scope.launch { viewModel.coreCoordinator.raHardcoreChanges.collect { refreshQuickPill() } }
            scope.launch { viewModel.activeRomIdentity.collect { refreshQuickPill() } }
        }
        displayManager?.registerDisplayListener(displayListener, timer)
        readDisplays()
    }

    /** Ends the HUD's collection and background work; call once when the activity is destroyed. */
    fun release() {
        dismissRecovery()
        cancelMotion()
        glanceHudView.release()
    }

    fun setLocalCompanionView(view: CompanionScreenView) {
        localCompanionHost.addView(view, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }

    fun clearLocalCompanionView() = localCompanionHost.removeAllViews()

    fun applyLayout(layout: ResolvedAdaptiveLayout, open: Boolean, input: AdaptiveLayoutInput) {
        val previous = resolved
        val mode = layout.companionHostMode
        val changed = previous == null || previous.companionHostMode != mode ||
            previous.companionPaneRect != layout.companionPaneRect || previous.gamePaneRect != layout.gamePaneRect
        val toggled = sheetOpen != open
        resolved = layout
        sheetOpen = open
        // A built-in handheld panel is the controller; tapping it to hand back focus is not a request for touch.
        val isBuiltInExternalDisplay =
            (input.topology as? DisplayTopology.ExternalCompanionDisplay)?.isBuiltInDisplay == true
        canRecover = input.touch.preference == TouchControlsPreference.AUTO_LAST_INPUT &&
            input.touch.hasPhysicalGamepad && !open && !isBuiltInExternalDisplay &&
            layout.touchControlsLayout == TouchControlsLayout.HIDDEN
        gamePaneHost.isClickable = canRecover
        if (!canRecover || changed) dismissRecovery()
        if (changed) stylePanel(mode)
        if (changed || toggled) {
            headerDrag = false
            showPanel(layout, animate = !changed && mode.isModal && isLaidOut)
        }
        if (toggled) {
            gamePaneHost.descendantFocusability = if (open) FOCUS_BLOCK_DESCENDANTS else FOCUS_AFTER_DESCENDANTS
            if (open) gamePaneHost.clearFocus()
            gamePaneHost.importantForAccessibility = if (open) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                else IMPORTANT_FOR_ACCESSIBILITY_AUTO
            touchControlsLayer.importantForAccessibility = if (open) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                else IMPORTANT_FOR_ACCESSIBILITY_YES
            touchControlsLayer.isEnabled = !open
        }
        // Outer-corner controls float over a docked pane; their empty space still passes touches
        // through to it. Closed or open modal sheets keep child order, so the scrim and sheet
        // stay above the controls.
        val floatTouchOverDock = !open &&
            (mode == CompanionHostMode.DOCKED_RIGHT || mode == CompanionHostMode.DOCKED_BOTTOM)
        touchControlsLayer.translationZ = if (floatTouchOverDock) 1f else 0f
        // Hidden also stops the HUD's 10 Hz re-binding and cancels its damage calculations.
        glanceHudView.displayMode = layout.glanceHudMode.toBattleGlanceDisplayMode(open)
        glanceHudHost.visibility = if (glanceHudView.displayMode == BattleGlanceDisplayMode.HIDDEN) GONE else VISIBLE
        with(touchControlsLayer) {
            if (previous?.touchControlsRect != layout.touchControlsRect ||
                previous?.touchControlsLayout != layout.touchControlsLayout) clearHeldState()
            controlsLayout = layout.touchControlsLayout
            videoViewportInView = layout.videoInControls()
            val controls = layout.touchControlsRect
            touchSafeInsetsInView = if (controls == null) InsetsPx.ZERO else {
                val safe = input.geometry.touchSafeRect.clippedTo(controls)
                InsetsPx(safe.left - controls.left, safe.top - controls.top,
                    controls.right - safe.right, controls.bottom - safe.bottom)
            }
            visibility = if (controlsLayout == TouchControlsLayout.HIDDEN) GONE else VISIBLE
        }
        placeQuickPill(layout, input)
        topology = input.topology
        refreshDisplayBanner()
        if (previous != layout || toggled) requestLayout()
    }

    private fun stylePanel(mode: CompanionHostMode) {
        localCompanionHost.setBackgroundColor(DualDexTheme.Color.background)
        localCompanionHost.foreground = if (mode.isModal) GradientDrawable().apply {
            setColor(android.graphics.Color.TRANSPARENT)
            setStroke(dp(1), DualDexTheme.Color.border)
        } else null
    }

    private fun cancelMotion() {
        localCompanionHost.animate().cancel()
        overlayScrimView.animate().cancel()
    }

    private var backPreviewing = false

    /** Moves the open sheet with a Back gesture. Visual only: [sheetOpen] and auto-pause are untouched. */
    fun previewSheetBackProgress(progress: Float) {
        val layout = resolved ?: return
        val rect = layout.companionPaneRect ?: return
        if (!sheetOpen) return
        val preview = PredictiveBackSheetController.preview(
            layout.companionHostMode, progress, width - rect.left, height - rect.top
        ) ?: return
        cancelMotion()
        backPreviewing = true
        localCompanionHost.translationX = preview.translationX
        localCompanionHost.translationY = preview.translationY
        overlayScrimView.alpha = preview.scrimAlpha
    }

    /** Settles the sheet back to fully open. No-op unless a preview is showing. */
    fun cancelSheetBackPreview() {
        if (!backPreviewing) return
        backPreviewing = false
        if (!sheetOpen) return
        cancelMotion()
        val easing = DecelerateInterpolator()
        overlayScrimView.animate().alpha(1f).setDuration(180).setInterpolator(easing)
        localCompanionHost.animate().translationX(0f).translationY(0f).setDuration(180).setInterpolator(easing)
    }

    private fun showPanel(layout: ResolvedAdaptiveLayout, animate: Boolean) {
        cancelMotion()
        backPreviewing = false
        val panel = localCompanionHost
        val mode = layout.companionHostMode
        if (!animate) {
            panel.translationX = 0f
            panel.translationY = 0f
            panel.visibility = if (localCompanionVisible) VISIBLE else GONE
            overlayScrimView.visibility = if (sheetOpen) VISIBLE else GONE
            overlayScrimView.alpha = if (sheetOpen) 1f else 0f
            return
        }
        val rect = layout.companionPaneRect ?: return
        val x = if (mode == CompanionHostMode.MODAL_SIDE_SHEET) (width - rect.left).toFloat() else 0f
        val y = if (mode == CompanionHostMode.MODAL_FULL_SHEET) (height - rect.top).toFloat() else 0f
        if (panel.visibility == GONE) {
            panel.translationX = x
            panel.translationY = y
        }
        panel.visibility = VISIBLE
        overlayScrimView.visibility = VISIBLE
        val easing = DecelerateInterpolator()
        overlayScrimView.animate().alpha(if (sheetOpen) 1f else 0f).setDuration(180).setInterpolator(easing)
        panel.animate().translationX(if (sheetOpen) 0f else x).translationY(if (sheetOpen) 0f else y)
            .setDuration(180).setInterpolator(easing).withEndAction {
                if (!sheetOpen && resolved?.companionHostMode?.isModal == true) {
                    panel.visibility = GONE
                    overlayScrimView.visibility = GONE
                }
            }
    }

    private var headerDrag = false
    private var startX = 0f
    private var startY = 0f
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!sheetOpen) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                val header = (localCompanionHost.getChildAt(0) as? CompanionScreenView)?.sheetHeader
                headerDrag = false
                if (header != null && header.isShown) {
                    header.getDrawingRect(headerBounds)
                    offsetDescendantRectToMyCoords(header, headerBounds)
                    headerDrag = headerBounds.contains(startX.toInt(), startY.toInt())
                }
            }
            MotionEvent.ACTION_MOVE -> if (headerDrag) {
                val dx = event.x - startX
                val dy = event.y - startY
                val side = resolved?.companionHostMode == CompanionHostMode.MODAL_SIDE_SHEET
                val distance = if (side) dx else dy
                val cross = if (side) dy else dx
                if (distance > dp(56) && distance > abs(cross)) {
                    onToggle?.invoke()
                    return true
                }
            }
            else -> headerDrag = false
        }
        return false
    }
    private val headerBounds = Rect()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!sheetOpen && event.actionMasked == MotionEvent.ACTION_DOWN &&
            event.x >= gamePaneHost.left && event.x < gamePaneHost.right &&
            event.y >= gamePaneHost.top && event.y < gamePaneHost.bottom
        ) onGameTouch?.invoke()
        return super.dispatchTouchEvent(event)
    }

    /** Reached only by taps no child consumed, e.g. the empty portrait deck below the game. */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!canRecover) return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) showRecovery()
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val resized = measuredWidth != w || measuredHeight != h
        setMeasuredDimension(w, h)
        if (resized) onGeometryChanged?.invoke()
        val layout = resolved ?: return
        fun measureChildAt(view: View, rect: RectPx?) {
            if (rect != null && view.visibility != GONE) {
                view.measure(MeasureSpec.makeMeasureSpec(rect.width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(rect.height, MeasureSpec.EXACTLY))
            }
        }
        measureChildAt(gamePaneHost, layout.gamePaneRect)
        measureChildAt(touchControlsLayer, layout.touchControlsRect)
        measureChildAt(glanceHudHost, layout.glanceHudRect)
        val full = RectPx(0, 0, w, h)
        measureChildAt(overlayScrimView, full)
        val pane = layout.companionPaneRect
        if (pane != null && localCompanionHost.visibility != GONE) {
            val overlap = (ime.bottom - (h - pane.bottom)).coerceIn(0, pane.height)
            localCompanionHost.setPadding(0, 0, 0, overlap)
            measureChildAt(localCompanionHost, pane)
        }
        measureChildAt(floatingChromeLayer, full)
    }

    private val divider = Paint()
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val pane = resolved?.companionPaneRect ?: return
        divider.color = DualDexTheme.Color.border
        val x = pane.left.toFloat()
        val y = pane.top.toFloat()
        when (resolved?.companionHostMode) {
            CompanionHostMode.DOCKED_RIGHT -> canvas.drawRect(x - dp(2), y, x, pane.bottom.toFloat(), divider)
            CompanionHostMode.DOCKED_BOTTOM -> canvas.drawRect(x, y - dp(2), pane.right.toFloat(), y, divider)
            else -> Unit
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        getLocationInWindow(windowLoc)
        if (windowLoc[0] != rootWindowX || windowLoc[1] != rootWindowY) {
            rootWindowX = windowLoc[0]
            rootWindowY = windowLoc[1]
            // The fold moved relative to this root. Re-resolve after this pass, not inside it.
            if (foldSummaries.isNotEmpty()) post { onGeometryChanged?.invoke() }
        }
        val layout = resolved ?: return
        fun place(view: View, rect: RectPx?) {
            if (rect != null && view.visibility != GONE) view.layout(rect.left, rect.top, rect.right, rect.bottom)
        }
        place(gamePaneHost, layout.gamePaneRect)
        place(touchControlsLayer, layout.touchControlsRect)
        place(glanceHudHost, layout.glanceHudRect)
        overlayScrimView.layout(0, 0, r - l, b - t)
        place(localCompanionHost, layout.companionPaneRect)
        if (revealEditor && localCompanionHost.visibility == VISIBLE) {
            revealEditor = false
            localCompanionHost.findFocus()?.let { editor ->
                editor.requestRectangleOnScreen(Rect(0, 0, editor.width, editor.height), true)
            }
        }
        floatingChromeLayer.layout(0, 0, r - l, b - t)
        // Center the temporary action over the game even when the dock takes half the window.
        val game = layout.gamePaneRect
        if (recovery.visibility == VISIBLE && game != null) {
            recovery.translationX = game.left + (game.width - recovery.width) / 2f - recovery.left
            recovery.translationY = game.top + (game.height - recovery.height) / 2f - recovery.top
        }
    }

    override fun onDetachedFromWindow() {
        chromeScope?.cancel()
        chromeScope = null
        displayManager?.unregisterDisplayListener(displayListener)
        dismissRecovery()
        cancelMotion()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val BANNER_TOP_DP = 70
    }
}
