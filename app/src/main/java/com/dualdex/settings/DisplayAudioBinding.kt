package com.dualdex.settings

import com.dualdex.emulator.AudioDriver
import com.dualdex.emulator.ConsoleShader
import com.dualdex.emulator.LibretroCoreCoordinator

/**
 * Connects the display and audio settings to one Activity's renderer, the core and the audio driver.
 *
 * [DisplayAudioHost] is process-wide, so one binding serves Settings on the main screen and on a
 * second display alike. A recreated Activity may install its binding before the old one is
 * destroyed, so [release] only removes hooks that are still this binding's own.
 */
class DisplayAudioBinding(
    private val settings: SettingsManager,
    private val core: LibretroCoreCoordinator,
    private val audioDriver: AudioDriver,
    private val setConsoleShader: (ConsoleShader?) -> Unit,
    private val setIntegerScaling: (Boolean) -> Unit,
    /** Runs work that waits for the core away from the main thread. */
    private val runOffMainThread: (() -> Unit) -> Unit
) {
    private val applyDmgPalette: (DmgPalette) -> Unit = { palette ->
        // The core re-reads this on every ROM load; the call below only updates a running game.
        core.dmgPalettePreset = palette.coreOptionValue
        runOffMainThread { core.applyDmgPalettePreset() }
    }
    private val applyPitchSteadyAudio: (Boolean) -> Unit = { audioDriver.pitchSteadyFastForwardEnabled = it }

    /** Installs the hooks and applies the stored values. */
    fun install() {
        DisplayAudioHost.applyConsoleShader = setConsoleShader
        DisplayAudioHost.applyIntegerScaling = setIntegerScaling
        DisplayAudioHost.applyDmgPalette = applyDmgPalette
        DisplayAudioHost.applyPitchSteadyAudio = applyPitchSteadyAudio
        setConsoleShader(settings.consoleShader)
        setIntegerScaling(settings.isIntegerScalingEnabled)
        applyDmgPalette(settings.dmgPalette)
        applyPitchSteadyAudio(settings.isPitchSteadyFastForwardEnabled)
    }

    fun release() {
        if (DisplayAudioHost.applyConsoleShader === setConsoleShader) DisplayAudioHost.applyConsoleShader = null
        if (DisplayAudioHost.applyIntegerScaling === setIntegerScaling) DisplayAudioHost.applyIntegerScaling = null
        if (DisplayAudioHost.applyDmgPalette === applyDmgPalette) DisplayAudioHost.applyDmgPalette = null
        if (DisplayAudioHost.applyPitchSteadyAudio === applyPitchSteadyAudio) DisplayAudioHost.applyPitchSteadyAudio = null
    }
}
