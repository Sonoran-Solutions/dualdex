package com.dualdex.emulator

import android.view.InputDevice
import android.view.KeyEvent
import com.dualdex.adaptive.BackAction

enum class DesktopShortcut {
    TOGGLE_COMPANION, QUICK_SAVE, QUICK_LOAD,

    /** Hardcore forbids loading. Still consumed, so the player sees why nothing loaded. */
    QUICK_LOAD_REFUSED,
    NEXT_TAB, PREVIOUS_TAB, BACK, TOGGLE_FULLSCREEN
}

/**
 * Hardware-keyboard shortcuts for Chromebook, DeX and desktop windowing. Every binding is a function
 * key, Escape, or needs Ctrl/Alt, so an unmodified gameplay key can never match.
 */
object DesktopShortcutPolicy {
    data class Context(
        val ownership: InputOwnershipState,
        val hasActiveRom: Boolean,
        val mayLoadState: Boolean,
        val isCompanionVisible: Boolean,
        /** What Back would do right now; Escape only forwards when that cannot leave the app. */
        val backAction: BackAction
    )

    private enum class Modifiers { NONE, CTRL, CTRL_SHIFT, ALT, OTHER }

    private fun modifiers(metaState: Int): Modifiers {
        val ctrl = metaState and KeyEvent.META_CTRL_MASK != 0
        val shift = metaState and KeyEvent.META_SHIFT_MASK != 0
        val alt = metaState and KeyEvent.META_ALT_MASK != 0
        return when {
            metaState and KeyEvent.META_META_MASK != 0 -> Modifiers.OTHER
            !ctrl && !shift && !alt -> Modifiers.NONE
            ctrl && !shift && !alt -> Modifiers.CTRL
            ctrl && shift && !alt -> Modifiers.CTRL_SHIFT
            alt && !ctrl && !shift -> Modifiers.ALT
            else -> Modifiers.OTHER // Includes AltGr, reported as Ctrl+Alt on some layouts.
        }
    }

    /** Null leaves the key to the normal game and view routing. */
    fun resolve(
        keyCode: Int, action: Int, repeatCount: Int, metaState: Int, source: Int, flags: Int, context: Context
    ): DesktopShortcut? {
        if (action != KeyEvent.ACTION_DOWN || repeatCount != 0) return null
        if (!InputManager.isExactSource(source, InputDevice.SOURCE_KEYBOARD) ||
            flags and KeyEvent.FLAG_SOFT_KEYBOARD != 0
        ) return null
        if (context.ownership == InputOwnershipState.TEXT_ENTRY) return null

        val modifiers = modifiers(metaState)
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            return DesktopShortcut.BACK.takeIf { modifiers == Modifiers.NONE && escapeStaysInApp(context) }
        }
        if (context.ownership == InputOwnershipState.DIALOG) return null

        return when (modifiers) {
            Modifiers.NONE -> when (keyCode) {
                KeyEvent.KEYCODE_F1 -> DesktopShortcut.TOGGLE_COMPANION
                KeyEvent.KEYCODE_F5 -> quickSave(context)
                KeyEvent.KEYCODE_F8 -> quickLoad(context)
                KeyEvent.KEYCODE_F11 -> DesktopShortcut.TOGGLE_FULLSCREEN
                else -> null
            }
            Modifiers.CTRL -> when (keyCode) {
                KeyEvent.KEYCODE_M -> DesktopShortcut.TOGGLE_COMPANION
                KeyEvent.KEYCODE_S -> quickSave(context)
                KeyEvent.KEYCODE_L -> quickLoad(context)
                KeyEvent.KEYCODE_TAB -> DesktopShortcut.NEXT_TAB.takeIf { context.isCompanionVisible }
                else -> null
            }
            Modifiers.CTRL_SHIFT ->
                DesktopShortcut.PREVIOUS_TAB.takeIf { keyCode == KeyEvent.KEYCODE_TAB && context.isCompanionVisible }
            Modifiers.ALT -> DesktopShortcut.TOGGLE_FULLSCREEN.takeIf { keyCode == KeyEvent.KEYCODE_ENTER }
            Modifiers.OTHER -> null
        }
    }

    private fun quickSave(context: Context) = DesktopShortcut.QUICK_SAVE.takeIf { context.hasActiveRom }

    private fun quickLoad(context: Context) = when {
        !context.hasActiveRom -> null
        context.mayLoadState -> DesktopShortcut.QUICK_LOAD
        else -> DesktopShortcut.QUICK_LOAD_REFUSED
    }

    private fun escapeStaysInApp(context: Context) = when (context.backAction) {
        BackAction.DISMISS_TRANSIENT_POPUP -> true
        // Behind some other dialog, Back would act on a layer the user cannot see.
        BackAction.DOCS_WEBVIEW_GO_BACK, BackAction.CLOSE_MODAL_SHEET, BackAction.COMPANION_SECONDARY_BACK ->
            context.ownership != InputOwnershipState.DIALOG
        BackAction.MOVE_TASK_TO_BACK, BackAction.SHOW_EXIT_CONFIRM_DIALOG, BackAction.SYSTEM_BACK_FINISH -> false
    }
}
