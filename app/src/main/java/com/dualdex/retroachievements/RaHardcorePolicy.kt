package com.dualdex.retroachievements

import kotlin.reflect.KProperty1

/**
 * Read by the core's mutation gates and by the companion.
 *
 * [isHardcoreActive] is the only switch. Every `may*` capability must derive from it, and each one
 * must be listed exactly once in [RaHardcoreAssist] so the companion can name what is locked;
 * `RaHardcoreSingleSwitchContractTest` enforces both.
 */
data class RaHardcorePolicy(val isHardcoreActive: Boolean = false) {
    val mayLoadSaveState: Boolean get() = !isHardcoreActive
    val mayUseCheats: Boolean get() = !isHardcoreActive
    val mayUseInteractiveBattleControls: Boolean get() = !isHardcoreActive
    val mayAutoResumeState: Boolean get() = mayLoadSaveState
    val mayUseRewind: Boolean get() = mayLoadSaveState
    val mayUseTouchTurbo: Boolean get() = !isHardcoreActive

    /** The assists this policy refuses right now, in display order. */
    val lockedAssists: List<RaHardcoreAssist> get() = RaHardcoreAssist.values().filterNot { it.capability.get(this) }

    companion object {
        const val SUMMARY =
            "Hardcore disables cheats, loading save states, auto-resume, rewind, touch battle controls, and on-screen touch turbo. " +
                "Fast-forward and physical turbo buttons stay available."
    }
}

/** One player-facing assist per [RaHardcorePolicy] capability. Fast-forward and physical turbo buttons are not gated. */
enum class RaHardcoreAssist(val label: String, val capability: KProperty1<RaHardcorePolicy, Boolean>) {
    CHEATS("Cheats", RaHardcorePolicy::mayUseCheats),
    LOAD_STATE("Load State", RaHardcorePolicy::mayLoadSaveState),
    AUTO_RESUME("Auto-Resume", RaHardcorePolicy::mayAutoResumeState),
    REWIND("Rewind", RaHardcorePolicy::mayUseRewind),
    TOUCH_BATTLE("Touch Battle Controls", RaHardcorePolicy::mayUseInteractiveBattleControls),
    TOUCH_TURBO("Touch Turbo", RaHardcorePolicy::mayUseTouchTurbo)
}
