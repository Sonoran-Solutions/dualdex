package com.dualdex

import com.dualdex.settings.RewindHotkey
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.TriggerShortcutMode

/**
 * Owning action assigned when L2 is pressed and held until L2 is released or reset.
 */
enum class L2PressAction {
    NONE,
    REWIND,
    HOLD_SPEED
}

/**
 * Tracks the owning action for an L2 trigger press from press-down through release so mid-press
 * RA Hardcore or preference changes cannot leave hold-speed stuck or misroute a release edge.
 */
internal class L2TriggerPressTracker(
    private val effectiveRewindHotkey: () -> RewindHotkey,
    private val triggerShortcutMode: () -> TriggerShortcutMode,
    private val onTriggerRewind: () -> Unit = {},
    private val onStopRewind: () -> Unit = {},
    private val onSetHoldSpeed: (Float) -> Unit = {}
) {
    var activeAction: L2PressAction = L2PressAction.NONE
        private set

    /**
     * Handles the discrete L2 press edge (`ACTION_DOWN` / analog threshold crossing).
     * Returns true when L2 was claimed as the Rewind hotkey.
     */
    fun onL2ShortcutPressed(): Boolean {
        if (activeAction != L2PressAction.NONE) {
            return activeAction == L2PressAction.REWIND
        }
        if (effectiveRewindHotkey() == RewindHotkey.L2) {
            activeAction = L2PressAction.REWIND
            onTriggerRewind()
            return true
        }
        return false
    }

    /**
     * Handles L2 hold-state transitions (`held = true` on press, `held = false` on release).
     * Release always unwinds the exact [L2PressAction] started when L2 was pressed.
     */
    fun onL2HoldChanged(held: Boolean) {
        if (held) {
            if (activeAction == L2PressAction.REWIND) {
                return
            }
            if (effectiveRewindHotkey() == RewindHotkey.L2) {
                activeAction = L2PressAction.REWIND
                return
            }
            if (triggerShortcutMode() == TriggerShortcutMode.HOLD_SPEED) {
                activeAction = L2PressAction.HOLD_SPEED
                onSetHoldSpeed(SettingsManager.HOLD_SLOW_SPEED)
            } else {
                activeAction = L2PressAction.NONE
            }
        } else {
            val owner = activeAction
            activeAction = L2PressAction.NONE
            when (owner) {
                L2PressAction.HOLD_SPEED -> onSetHoldSpeed(0f)
                L2PressAction.REWIND -> onStopRewind()
                L2PressAction.NONE -> Unit
            }
        }
    }

    /** Clears any in-flight L2 press on pause, focus loss, or ROM unload. */
    fun reset() {
        val owner = activeAction
        activeAction = L2PressAction.NONE
        when (owner) {
            L2PressAction.HOLD_SPEED -> onSetHoldSpeed(0f)
            L2PressAction.REWIND -> onStopRewind()
            L2PressAction.NONE -> Unit
        }
    }
}
