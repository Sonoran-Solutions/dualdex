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
import com.dualdex.companion.ui.CompanionScreenView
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
    private val onRestoredSavesImported: (() -> Unit)? = null
) : Presentation(context, display) {

    var companionScreenView: CompanionScreenView? = null
        private set
    private val presentationScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val state = ownership(currentFocus)
        return router.onKeyEvent(event, state) ||
            (state != InputOwnershipState.DIALOG && super.dispatchKeyEvent(event))
    }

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
        companionScreenView?.release()
        showScreen()
    }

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
        ).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        companionScreenView = screen
        setContentView(screen)
    }

    override fun onStop() {
        onFocusChanged(false)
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
