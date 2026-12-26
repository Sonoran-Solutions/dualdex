package com.dualdex.companion

import android.app.Presentation
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.dualdex.companion.ui.CompanionScreenView
import com.dualdex.emulator.EmulatorSurfaceView
import com.dualdex.emulator.InputOwnershipRouter
import com.dualdex.emulator.InputOwnershipState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/**
 * A Presentation instance is single-use in the current display architecture. MainActivity
 * dismisses an existing instance before creating and showing a replacement, so a stopped
 * presentation is never re-shown with a cancelled scope.
 */
class CompanionPresentation(
    context: Context,
    display: Display,
    private val viewModel: CompanionViewModel,
    private val router: InputOwnershipRouter,
    private val ownership: (View?) -> InputOwnershipState,
    private val onFocusChanged: (Boolean) -> Unit,
    private val onBack: () -> Unit,
    private val onOpenRomRequested: (() -> Unit)? = null,
    private val onShaderChanged: ((com.dualdex.emulator.ShaderFilter) -> Unit)? = null,
    private val onSpeedChanged: ((Int) -> Unit)? = null,
    private val onImportSaveRequested: (() -> Unit)? = null,
    private val onExportSaveRequested: (() -> Unit)? = null,
    private val onChooseRomsFolderRequested: (() -> Unit)? = null,
    private val onRefreshRomsRequested: (() -> Unit)? = null,
    private val onPlayRomRequested: ((Uri, String) -> Unit)? = null,
    private val onStretchChanged: ((Boolean) -> Unit)? = null,
    private val onChooseSavesFolderRequested: (() -> Unit)? = null,
    private val onVisualStyleChanged: (() -> Unit)? = null,
    /** Builds the surface that takes this display over while it shows a DS screen. */
    private val createNdsSurface: ((Context) -> EmulatorSurfaceView)? = null,
    private val onRestoredSavesImported: (() -> Unit)? = null
) : Presentation(context, display) {

    var companionScreenView: CompanionScreenView? = null
        private set
    private lateinit var content: FrameLayout
    private var ndsSurface: EmulatorSurfaceView? = null

    /** True while a DS screen covers the companion. */
    val isShowingNdsScreen: Boolean get() = ndsSurface != null

    /** The companion while it is what this display shows; null while a DS screen covers it. */
    val visibleCompanionScreenView: CompanionScreenView? get() = companionScreenView.takeIf { !isShowingNdsScreen }
    private val presentationScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = router.dispatchKeyEvent(
        event, ownership(currentFocus),
        toViews = { window?.superDispatchKeyEvent(event) == true },
        toWindow = { super.dispatchKeyEvent(event) }
    )

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val state = ownership(currentFocus)
        return router.onGenericMotionEvent(event, state) ||
            (state != InputOwnershipState.DIALOG && super.dispatchGenericMotionEvent(event))
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        onFocusChanged(hasFocus)
    }

    @Deprecated("Forward legacy Presentation Back to the activity dispatcher")
    override fun onBackPressed() = onBack()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        content = FrameLayout(context)
        setContentView(content)
        showScreen()

        // Observe player party updates and notify bottom screen UI
        presentationScope.launch {
            viewModel.playerParty.collectLatest {
                companionScreenView?.notifyPartyUpdated()
            }
        }

        // Observe profile changes
        presentationScope.launch {
            viewModel.activeProfile.collectLatest {
                companionScreenView?.notifyProfileChanged()
            }
        }
    }

    /**
     * Rebuilds the companion content in place (e.g. after a visual-style change) without
     * dismissing this Presentation, so the top screen and emulator are untouched.
     */
    fun rebuildContent() {
        companionScreenView?.let {
            it.release()
            content.removeView(it)
        }
        showScreen()
    }

    /**
     * Shows a DS screen here instead of the companion, or gives the display back. The companion is
     * only hidden, so it keeps its tab and scroll position. Does nothing when nothing changes.
     */
    fun setNdsScreenShown(shown: Boolean) {
        if (shown == isShowingNdsScreen || !isShowing) return
        val screen = companionScreenView ?: return
        if (shown) {
            val surface = createNdsSurface?.invoke(context) ?: return
            ndsSurface = surface
            screen.visibility = View.GONE
            content.addView(surface, matchParent())
            surface.requestFocus()
        } else {
            removeNdsSurface()
            screen.visibility = View.VISIBLE
            screen.requestFocus()
        }
    }

    /** Lifts a stylus held on this display (pause, focus loss, game closed). */
    fun releaseNdsInput() {
        ndsSurface?.releaseAllInputs()
    }

    /** The activity's lifecycle does not reach this window, so it forwards both. */
    fun onHostPause() {
        ndsSurface?.onPause()
    }

    fun onHostResume() {
        ndsSurface?.onResume()
    }

    private fun removeNdsSurface() {
        ndsSurface?.let(content::removeView)
        ndsSurface = null
    }

    private fun matchParent() =
        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun showScreen() {
        val screen = CompanionScreenView(
            context = context,
            viewModel = viewModel,
            onOpenRomRequested = onOpenRomRequested,
            onShaderChanged = onShaderChanged,
            onSpeedChanged = onSpeedChanged,
            onImportSaveRequested = onImportSaveRequested,
            onExportSaveRequested = onExportSaveRequested,
            onChooseRomsFolderRequested = onChooseRomsFolderRequested,
            onRefreshRomsRequested = onRefreshRomsRequested,
            onPlayRomRequested = onPlayRomRequested,
            onStretchChanged = onStretchChanged,
            onChooseSavesFolderRequested = onChooseSavesFolderRequested,
            onVisualStyleChanged = onVisualStyleChanged,
            onRestoredSavesImported = onRestoredSavesImported
        )
        companionScreenView = screen
        if (ndsSurface != null) screen.visibility = View.GONE
        content.addView(screen, 0, matchParent())
    }

    override fun onStop() {
        onFocusChanged(false)
        removeNdsSurface()
        companionScreenView?.release()
        super.onStop()
        // MainActivity reconstructs this Presentation before any future show().
        presentationScope.cancel()
        companionScreenView = null
    }

    fun refreshSavesTab() {
        companionScreenView?.refreshSavesTab()
    }

    fun refreshHomeScreen() {
        companionScreenView?.refreshHomeScreen()
    }
}
