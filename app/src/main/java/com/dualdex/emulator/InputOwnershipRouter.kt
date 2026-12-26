package com.dualdex.emulator

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import com.dualdex.settings.CompanionToggleShortcut

enum class InputOwnershipState { DIALOG, TEXT_ENTRY, WEBVIEW, MODAL_OVERLAY, GAME }

/** During a display handoff both windows can briefly report false. Recheck after a frame. */
class DualWindowFocusTracker {
    var mainWindowFocused = false
        private set
    var presentationWindowFocused = false
        private set

    val bothUnfocused get() = !mainWindowFocused && !presentationWindowFocused

    fun update(presentation: Boolean, focused: Boolean) {
        if (presentation) presentationWindowFocused = focused else mainWindowFocused = focused
    }
}

/** Shared by both windows on the UI thread. Only the dispatch adapters need Android objects. */
class InputOwnershipRouter(
    private val input: InputManager,
    private val isGameInteractive: () -> Boolean,
    private val hasActiveRom: () -> Boolean,
    private val isModalSheetOpen: () -> Boolean,
    private val shortcut: () -> CompanionToggleShortcut,
    private val onToggleCompanionOverlay: () -> Unit,
    private val onDismissModalOverlay: () -> Unit,
    private val onDeviceDisconnected: () -> Unit,
    /** B while no game exists to receive it: one level up inside the companion, never Android Back. */
    private val onCompanionBack: () -> Unit = {}
) {
    private val consumedGameKeys = mutableSetOf<Long>()
    // Shortcuts, paused presses and keys already released by a lifecycle boundary.
    private val swallowNextUpKeys = mutableSetOf<Long>()
    private val activeDevices = mutableSetOf<Int>()

    fun clearTrackedKeys() {
        swallowNextUpKeys.addAll(consumedGameKeys)
        consumedGameKeys.clear()
        activeDevices.clear()
    }

    /** The caller acted on this key's down; its repeats and up must reach neither game nor views. */
    fun swallowUntilUp(deviceId: Int, keyCode: Int) {
        swallowNextUpKeys.add(trackingKey(deviceId, keyCode))
    }

    private fun trackingKey(deviceId: Int, keyCode: Int) =
        (deviceId.toLong() shl 32) or (keyCode.toLong() and 0xffffffffL)

    fun onInputDeviceRemoved(deviceId: Int) {
        if (deviceId in activeDevices) onDeviceDisconnected()
    }

    /**
     * The rest of a window's key path once [DesktopShortcutPolicy] has declined the event. [toViews]
     * reaches the view tree only; [toWindow] also reaches the activity's or dialog's own key handling.
     */
    fun dispatchKeyEvent(
        event: KeyEvent, state: InputOwnershipState, toViews: () -> Boolean, toWindow: () -> Boolean
    ) = dispatchKey(
        state, event.deviceId, event.keyCode, event.source, event.action, event.repeatCount, toViews, toWindow
    )

    internal fun dispatchKey(
        state: InputOwnershipState, deviceId: Int, keyCode: Int, source: Int, action: Int, repeatCount: Int = 0,
        toViews: () -> Boolean, toWindow: () -> Boolean
    ): Boolean {
        if (onKey(state, deviceId, keyCode, source, action, repeatCount)) return true
        val dialog = state == InputOwnershipState.DIALOG
        if (isKeyboardEscape(keyCode, source)) {
            // Left unhandled it would still become Back: Dialog maps Escape to onBackPressed, and
            // so do some key layouts. The focused editor or page may use it; nothing else may.
            if (!dialog) toViews()
            return true
        }
        return !dialog && toWindow()
    }

    fun onKeyEvent(event: KeyEvent, state: InputOwnershipState) =
        onKey(state, event.deviceId, event.keyCode, event.source, event.action, event.repeatCount)

    fun onKey(
        state: InputOwnershipState, deviceId: Int, keyCode: Int, source: Int,
        action: Int, repeatCount: Int = 0
    ): Boolean {
        val key = trackingKey(deviceId, keyCode)
        if (action == KeyEvent.ACTION_UP) {
            if (swallowNextUpKeys.remove(key)) return true
            if (consumedGameKeys.remove(key)) {
                // InputManager has one binding per key code, shared across devices.
                if (consumedGameKeys.none { it.toInt() == keyCode }) input.onKeyUp(keyCode)
                return true
            }
        } else if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount == 0) swallowNextUpKeys.remove(key)
            if (key in consumedGameKeys || key in swallowNextUpKeys) return true
        } else return false

        if (state == InputOwnershipState.DIALOG) return false
        val toggle = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_THUMBL -> shortcut() == CompanionToggleShortcut.L3
            KeyEvent.KEYCODE_BUTTON_THUMBR -> shortcut() == CompanionToggleShortcut.R3
            else -> false
        }
        val backButton = keyCode == KeyEvent.KEYCODE_BUTTON_B
        // An editor or WebView can own focus inside the expanded sheet.
        val modal = state == InputOwnershipState.MODAL_OVERLAY || isModalSheetOpen()
        // Keyboard Escape belongs to DesktopShortcutPolicy, which also sees modifiers and editors.
        val dismiss = backButton || (keyCode == KeyEvent.KEYCODE_ESCAPE && !isKeyboardEscape(keyCode, source))
        if (toggle || (modal && dismiss)) {
            if (action == KeyEvent.ACTION_DOWN) {
                swallowNextUpKeys.add(key)
                if (repeatCount == 0) {
                    if (modal) onDismissModalOverlay() else onToggleCompanionOverlay()
                }
            }
            return true
        }
        if (state == InputOwnershipState.MODAL_OVERLAY) return false
        val game = state == InputOwnershipState.GAME
        if (!game && !isTrueGamepadEvent(keyCode, source)) return false
        if (!isGameInteractive()) {
            // Home owns traversal and activation. B must never synthesize Android Back.
            if (!backButton && ((game && !hasActiveRom()) || !input.handlesKey(keyCode))) return false
            // A focused text field or web page must not trap the controller inside the companion.
            if (keyCode in NAVIGATION_KEYS && (modal || !hasActiveRom())) return false
            if (action == KeyEvent.ACTION_DOWN) {
                swallowNextUpKeys.add(key)
                if (backButton && repeatCount == 0 && !hasActiveRom()) onCompanionBack()
            }
            return true
        }

        // Never release a binding for a different device or for a down owned by an editor.
        if (action == KeyEvent.ACTION_UP) return backButton || input.handlesKey(keyCode)
        if (!input.onKeyDown(keyCode, repeatCount)) return backButton
        consumedGameKeys.add(key)
        activeDevices.add(deviceId)
        return true
    }

    fun onGenericMotionEvent(event: MotionEvent, state: InputOwnershipState) =
        onMotion(state, event.deviceId, event.actionMasked, event.source) { input.onGenericMotionEvent(event) }

    internal fun onMotion(
        state: InputOwnershipState, deviceId: Int, action: Int, source: Int, forward: () -> Boolean
    ): Boolean {
        if (!InputManager.isGamepadMotion(action, source)) return false
        when (state) {
            InputOwnershipState.DIALOG, InputOwnershipState.MODAL_OVERLAY -> return false
            // Unhandled motion becomes the D-pad keys that onKey() lets through.
            InputOwnershipState.TEXT_ENTRY, InputOwnershipState.WEBVIEW ->
                if (!isGameInteractive()) return hasActiveRom() && !isModalSheetOpen()
            InputOwnershipState.GAME -> if (!isGameInteractive()) return hasActiveRom()
        }
        activeDevices.add(deviceId)
        return forward()
    }

    companion object {
        private fun isKeyboardEscape(keyCode: Int, source: Int) =
            keyCode == KeyEvent.KEYCODE_ESCAPE && InputManager.isExactSource(source, InputDevice.SOURCE_KEYBOARD)

        private val NAVIGATION_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1
        )

        fun isTrueGamepadEvent(keyCode: Int, source: Int): Boolean =
            InputManager.isExactSource(source, InputDevice.SOURCE_GAMEPAD) ||
                InputManager.isExactSource(source, InputDevice.SOURCE_JOYSTICK) ||
                keyCode in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE ||
                keyCode in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16

        fun stateFor(focus: View?, dialog: Boolean, modal: Boolean): InputOwnershipState {
            if (dialog) return InputOwnershipState.DIALOG
            var view = focus
            while (view != null) {
                if (view is WebView) return InputOwnershipState.WEBVIEW
                view = view.parent as? View
            }
            return when {
                focus?.onCheckIsTextEditor() == true -> InputOwnershipState.TEXT_ENTRY
                modal -> InputOwnershipState.MODAL_OVERLAY
                else -> InputOwnershipState.GAME
            }
        }
    }
}
