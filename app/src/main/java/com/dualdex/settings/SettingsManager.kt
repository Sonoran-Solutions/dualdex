package com.dualdex.settings

import android.content.Context
import android.content.SharedPreferences
import com.dualdex.adaptive.ExternalMonitorRole
import com.dualdex.adaptive.TouchControlsPreference
import com.dualdex.adaptive.UserLayoutOverride
import com.dualdex.companion.ui.CompanionVisualStyle
import com.dualdex.emulator.ConsoleShader
import com.dualdex.emulator.FloatingStickConfig
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.ShaderFilter
import com.dualdex.emulator.TouchControlsLayoutEngine
import com.dualdex.emulator.TouchCustomLayout
import com.dualdex.emulator.TouchErgonomicsConfig
import com.dualdex.emulator.TouchHapticStrength
import com.dualdex.emulator.TouchLayoutPreset
import com.dualdex.emulator.TouchLayoutProfileKey
import com.dualdex.emulator.TouchVisualSkin
import com.dualdex.emulator.TurboCadence
import com.dualdex.emulator.TurboConfig
import com.dualdex.retroachievements.RaHardcorePolicy

/** When the on-screen touch controls are shown (#153). */
enum class TouchOverlayMode(val label: String) { AUTO("Auto"), ALWAYS("Always"), NEVER("Never"), HYBRID("Utility Only") }

fun TouchOverlayMode.toTouchControlsPreference() = when (this) {
    TouchOverlayMode.AUTO -> TouchControlsPreference.AUTO_LAST_INPUT
    TouchOverlayMode.ALWAYS -> TouchControlsPreference.ALWAYS
    TouchOverlayMode.NEVER -> TouchControlsPreference.CONTROLLER_ONLY
    TouchOverlayMode.HYBRID -> TouchControlsPreference.HYBRID_UTILITY_ONLY
}

/** Vibration for on-screen controls. [CRISP] is the platform's virtual-key effect. */
enum class TouchHapticMode(val strength: TouchHapticStrength) {
    OFF(TouchHapticStrength.OFF), LIGHT(TouchHapticStrength.SUBTLE), CRISP(TouchHapticStrength.NORMAL)
}

enum class CompanionToggleShortcut { L3, R3, OFF }

/** What the physical L2/R2 triggers do (#14). */
enum class TriggerShortcutMode(val label: String) {
    QUICK_SAVE_LOAD("Quick Save / Load"),
    FAST_FORWARD("Speed Down / Up"),
    HOLD_SPEED("Hold Slow / Fast"),
    DISABLED("Disabled")
}

/**
 * Tracks independent L2 (slow-mo) and R2 (fast-forward) hold state for
 * [TriggerShortcutMode.HOLD_SPEED].
 *
 * When both triggers are held simultaneously, the most recently pressed trigger takes precedence.
 * Releasing one trigger while the other remains held restores the remaining trigger's speed override
 * rather than resetting speed back to 1x.
 */
class HoldSpeedState {
    var holdSlowActive: Boolean = false
        private set
    var holdFastActive: Boolean = false
        private set
    private var lastPressed: InputManager.Trigger? = null

    fun onTriggerHold(trigger: InputManager.Trigger, held: Boolean): Float {
        when (trigger) {
            InputManager.Trigger.L2 -> {
                val wasHeld = holdSlowActive
                holdSlowActive = held
                if (held && !wasHeld) lastPressed = InputManager.Trigger.L2
            }
            InputManager.Trigger.R2 -> {
                val wasHeld = holdFastActive
                holdFastActive = held
                if (held && !wasHeld) lastPressed = InputManager.Trigger.R2
            }
        }
        return effectiveSpeed()
    }

    fun reset() {
        holdSlowActive = false
        holdFastActive = false
        lastPressed = null
    }

    fun effectiveSpeed(): Float = when {
        holdSlowActive && holdFastActive ->
            if (lastPressed == InputManager.Trigger.L2) {
                SettingsManager.HOLD_SLOW_SPEED
            } else {
                SettingsManager.HOLD_FAST_SPEED
            }
        holdSlowActive -> SettingsManager.HOLD_SLOW_SPEED
        holdFastActive -> SettingsManager.HOLD_FAST_SPEED
        else -> 0f
    }
}

/** Hotkey binding for triggering in-memory rewind. */
enum class RewindHotkey(val label: String) {
    SELECT_L1("Select + L1"),
    L2("L2"),
    OFF("Off")
}

/**
 * Resolves the effective runtime rewind hotkey binding. Returns [RewindHotkey.OFF] whenever
 * rewind is disabled by the user or blocked by [RaHardcorePolicy], so physical buttons (`Select`,
 * `L1`, `L2`) pass through untouched under Hardcore mode.
 */
fun effectiveRewindHotkey(
    rewindEnabled: Boolean,
    configuredHotkey: RewindHotkey,
    policy: RaHardcorePolicy
): RewindHotkey = if (!rewindEnabled || !policy.mayUseRewind) RewindHotkey.OFF else configuredHotkey

/** Original Game Boy (DMG) colors. [coreOptionValue] is mGBA's own name for its `mgba_gb_colors` option. */
enum class DmgPalette(val label: String, val coreOptionValue: String) {
    GRAYSCALE("Grayscale", "Grayscale"),
    DMG_GREEN("DMG Green", "DMG Green"),
    POCKET("Game Boy Pocket", "GB Pocket"),
    LIGHT("Game Boy Light", "GB Light")
}

/** One row of the shader picker: a plain [ShaderFilter], or a [ConsoleShader] drawn in its place. */
data class ShaderPreset(val filter: ShaderFilter, val console: ConsoleShader?) {
    val label: String
        get() = when (console) {
            ConsoleShader.GBA_COLOR_CORRECT -> "GBA LCD Color Correction"
            ConsoleShader.GBC_LCD_GRID -> "GBC LCD Color Correction"
            ConsoleShader.DMG_GREEN -> "DMG Green LCD"
            null -> filter.displayName
        }
    val description: String get() = console?.description ?: filter.description

    companion object {
        /** Console presets are offered only when the running renderer can draw them. */
        fun choices(consoleShaders: Boolean): List<ShaderPreset> =
            ShaderFilter.entries.map { ShaderPreset(it, null) } +
                if (consoleShaders) ConsoleShader.entries.map { ShaderPreset(ShaderFilter.NEAREST, it) } else emptyList()
    }
}

/**
 * Live effects only the hosting Activity can apply, because it owns the renderer, core and audio
 * driver. Installed by its [DisplayAudioBinding] and cleared when it is destroyed. Settings hides a control whose
 * hook is null, so it never offers a switch that does nothing.
 */
object DisplayAudioHost {
    var applyConsoleShader: ((ConsoleShader?) -> Unit)? = null
    var applyIntegerScaling: ((Boolean) -> Unit)? = null
    var applyDmgPalette: ((DmgPalette) -> Unit)? = null
    var applyPitchSteadyAudio: ((Boolean) -> Unit)? = null
}

open class SettingsManager(private val prefs: SharedPreferences) {

    val lastSchemaMigrationOutcome: StorageSchemaMigration.Outcome

    val schemaMigrationResult: StorageSchemaMigration.Outcome
        get() = lastSchemaMigrationOutcome

    /**
     * True when persisted storage/settings schema is newer than supported by this build, or unreadable.
     * All preference writes and destructive legacy cleanups are blocked to protect newer data.
     */
    val isSchemaReadOnly: Boolean
        get() = lastSchemaMigrationOutcome is StorageSchemaMigration.Outcome.UnsupportedNewerSchema

    init {
        lastSchemaMigrationOutcome = StorageSchemaMigration.migrate(prefs)
        // Only scrub retired keys when the stored schema is not from a newer unsupported version.
        if (!isSchemaReadOnly &&
            (prefs.contains("key_gemini_api_key") || prefs.contains("key_gemini_model"))
        ) {
            prefs.edit()
                .remove("key_gemini_api_key")
                .remove("key_gemini_model")
                .apply()
        }
    }

    constructor(context: Context) : this(
        context.getSharedPreferences("dualdex_settings", Context.MODE_PRIVATE)
    )

    private inline fun editIfWritable(block: SharedPreferences.Editor.() -> Unit) {
        if (isSchemaReadOnly) return
        prefs.edit().apply(block).apply()
    }

    val storageSchemaVersion: Int
        get() = StorageSchemaMigration.storedVersion(prefs, StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION)

    val settingsSchemaVersion: Int
        get() = StorageSchemaMigration.storedVersion(prefs, StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION)

    var shaderFilter: ShaderFilter
        get() {
            val name = prefs.safeString(KEY_SHADER_FILTER, ShaderFilter.NEAREST.name)
            return try {
                ShaderFilter.valueOf(name ?: ShaderFilter.NEAREST.name)
            } catch (e: Exception) {
                ShaderFilter.NEAREST
            }
        }
        set(value) {
            editIfWritable { putString(KEY_SHADER_FILTER, value.name) }
        }

    /** Console-style shader drawn instead of [shaderFilter]; null when a plain filter is in use. */
    val consoleShader: ConsoleShader?
        get() = ConsoleShader.entries.firstOrNull { it.name == prefs.safeString(KEY_CONSOLE_SHADER, null) }

    /** A console preset leaves [shaderFilter] stored as it was, for builds that know only that key. */
    var shaderPreset: ShaderPreset
        get() = consoleShader?.let { ShaderPreset(ShaderFilter.NEAREST, it) } ?: ShaderPreset(shaderFilter, null)
        set(value) = editIfWritable {
            if (value.console != null) {
                putString(KEY_CONSOLE_SHADER, value.console.name)
            } else {
                remove(KEY_CONSOLE_SHADER)
                putString(KEY_SHADER_FILTER, value.filter.name)
            }
        }

    var dmgPalette: DmgPalette
        get() = DmgPalette.entries.firstOrNull { it.name == prefs.safeString(KEY_DMG_PALETTE, null) } ?: DmgPalette.GRAYSCALE
        set(value) = editIfWritable { putString(KEY_DMG_PALETTE, value.name) }

    /** Scale the picture only by whole numbers, leaving a border, so every pixel is the same size. */
    var isIntegerScalingEnabled: Boolean
        get() = prefs.safeBoolean(KEY_INTEGER_SCALING, false)
        set(value) = editIfWritable { putBoolean(KEY_INTEGER_SCALING, value) }

    /** Keep the normal pitch during fast-forward (WSOLA) instead of the chipmunk effect. */
    var isPitchSteadyFastForwardEnabled: Boolean
        get() = prefs.safeBoolean(KEY_PITCH_STEADY_AUDIO, true)
        set(value) = editIfWritable { putBoolean(KEY_PITCH_STEADY_AUDIO, value) }

    /** Companion visual style (#133). Navigator by default; Quiet Handheld stays selectable for A/B. */
    var companionVisualStyle: CompanionVisualStyle
        get() = prefs.safeString(KEY_COMPANION_VISUAL_STYLE, null)
            ?.let { name -> CompanionVisualStyle.values().firstOrNull { it.name == name } }
            ?: CompanionVisualStyle.NAVIGATOR
        set(value) {
            editIfWritable { putString(KEY_COMPANION_VISUAL_STYLE, value.name) }
        }

    var fastForwardMultiplier: Int
        get() = prefs.safeInt(KEY_FAST_FORWARD, MIN_SPEED).coerceIn(MIN_SPEED, MAX_SPEED)
        set(value) {
            editIfWritable { putInt(KEY_FAST_FORWARD, value) }
        }

    var triggerShortcutMode: TriggerShortcutMode
        get() = TriggerShortcutMode.values().firstOrNull { it.name == prefs.safeString(KEY_TRIGGER_MODE, null) }
            ?: TriggerShortcutMode.QUICK_SAVE_LOAD
        set(value) {
            editIfWritable { putString(KEY_TRIGGER_MODE, value.name) }
        }

    var swapAB: Boolean
        get() = prefs.safeBoolean(KEY_SWAP_AB, false)
        set(value) {
            editIfWritable { putBoolean(KEY_SWAP_AB, value) }
        }

    /**
     * One-time device default for [swapAB]: only an untouched config (no stored value) takes the
     * device default; the marker stops it ever running again. Skipped when schema is read-only.
     */
    fun migrateSwapABDefault(manufacturer: String?, brand: String?, model: String?) {
        if (isSchemaReadOnly) return
        if (prefs.safeBoolean(KEY_SWAP_AB_MIGRATED, false)) return
        val e = prefs.edit().putBoolean(KEY_SWAP_AB_MIGRATED, true)
        if (!prefs.contains(KEY_SWAP_AB)) e.putBoolean(KEY_SWAP_AB, swapABByDefault(manufacturer, brand, model))
        e.apply()
    }

    var isAutoPauseOnModalOverlayEnabled: Boolean
        get() = prefs.safeBoolean(KEY_AUTO_PAUSE_MODAL, true)
        set(value) = editIfWritable { putBoolean(KEY_AUTO_PAUSE_MODAL, value) }

    /** Stops decorative companion motion even when Android's own animations stay on. */
    var isReduceMotionEnabled: Boolean
        get() = prefs.getBoolean(KEY_REDUCE_MOTION, false)
        set(value) = editIfWritable { putBoolean(KEY_REDUCE_MOTION, value) }

    var companionToggleShortcut: CompanionToggleShortcut
        get() {
            val stored = prefs.safeString(KEY_COMPANION_SHORTCUT, null)
            return CompanionToggleShortcut.values().firstOrNull { it.name == stored } ?: CompanionToggleShortcut.L3
        }
        set(value) = editIfWritable { putString(KEY_COMPANION_SHORTCUT, value.name) }

    var externalMonitorRole: ExternalMonitorRole
        get() = ExternalMonitorRole.entries.firstOrNull { it.name == prefs.safeString(KEY_MONITOR_ROLE, null) }
            ?: ExternalMonitorRole.COMPANION
        set(value) = editIfWritable { putString(KEY_MONITOR_ROLE, value.name) }

    var userLayoutOverride: UserLayoutOverride
        get() = UserLayoutOverride.entries.firstOrNull { it.name == prefs.safeString(KEY_LAYOUT_OVERRIDE, null) }
            ?: UserLayoutOverride.AUTO
        set(value) = editIfWritable { putString(KEY_LAYOUT_OVERRIDE, value.name) }

    var touchControlsScale: Float
        get() = TouchControlsLayoutEngine.clampScale(
            prefs.safeFloat(KEY_TOUCH_SCALE, TouchControlsLayoutEngine.DEFAULT_SCALE)
        )
        set(value) = editIfWritable { putFloat(KEY_TOUCH_SCALE, TouchControlsLayoutEngine.clampScale(value)) }

    var touchControlsOpacity: Float
        get() = TouchControlsLayoutEngine.clampOpacity(
            prefs.safeFloat(KEY_TOUCH_OPACITY, TouchControlsLayoutEngine.DEFAULT_OPACITY)
        )
        set(value) = editIfWritable { putFloat(KEY_TOUCH_OPACITY, TouchControlsLayoutEngine.clampOpacity(value)) }

    /** Unknown names, wrong types and out-of-range or non-finite numbers all read back as safe values. */
    var touchErgonomics: TouchErgonomicsConfig
        get() {
            val default = TouchErgonomicsConfig()
            val preset = prefs.safeString(KEY_TOUCH_PRESET)
            return TouchErgonomicsConfig(
                preset = TouchLayoutPreset.entries.firstOrNull { it.name == preset } ?: default.preset,
                dpadDeadzoneFraction = prefs.safeFloat(KEY_TOUCH_DEADZONE, default.dpadDeadzoneFraction),
                diagonalBiasDegrees = prefs.safeFloat(KEY_TOUCH_DIAGONAL, default.diagonalBiasDegrees),
                dpadOffsetXDp = prefs.safeFloat(KEY_TOUCH_DPAD_X, default.dpadOffsetXDp),
                dpadOffsetYDp = prefs.safeFloat(KEY_TOUCH_DPAD_Y, default.dpadOffsetYDp),
                faceOffsetXDp = prefs.safeFloat(KEY_TOUCH_FACE_X, default.faceOffsetXDp),
                faceOffsetYDp = prefs.safeFloat(KEY_TOUCH_FACE_Y, default.faceOffsetYDp),
                hapticStrength = readTouchHapticStrength(),
                swapShouldersWithMirror = prefs.safeBoolean(KEY_TOUCH_SWAP_SHOULDERS, default.swapShouldersWithMirror)
            ).sanitized()
        }
        set(value) = editIfWritable {
            val clean = value.sanitized()
            putString(KEY_TOUCH_PRESET, clean.preset.name)
            putFloat(KEY_TOUCH_DEADZONE, clean.dpadDeadzoneFraction)
            putFloat(KEY_TOUCH_DIAGONAL, clean.diagonalBiasDegrees)
            putFloat(KEY_TOUCH_DPAD_X, clean.dpadOffsetXDp)
            putFloat(KEY_TOUCH_DPAD_Y, clean.dpadOffsetYDp)
            putFloat(KEY_TOUCH_FACE_X, clean.faceOffsetXDp)
            putFloat(KEY_TOUCH_FACE_Y, clean.faceOffsetYDp)
            putString(KEY_TOUCH_HAPTIC, clean.hapticStrength.name)
            remove(KEY_LEGACY_TOUCH_HAPTICS)
            putBoolean(KEY_TOUCH_SWAP_SHOULDERS, clean.swapShouldersWithMirror)
        }

    private fun SharedPreferences.Editor.removeTouchLayout() {
        TOUCH_ERGONOMICS_KEYS.forEach { remove(it) }
        remove(KEY_TOUCH_SCALE)
        remove(KEY_LEGACY_TOUCH_HAPTICS)
        TouchLayoutProfileKey.ALL.forEach { remove(KEY_TOUCH_LAYOUT_PREFIX + it.storageId) }
    }

    /** All profile edits, preset, calibration, offsets, haptics and size. Visibility mode and opacity are not layout. */
    fun resetTouchLayoutToDefaults() = editIfWritable { removeTouchLayout() }

    fun resetAdaptiveDefaults() = editIfWritable {
        removeTouchLayout()
        remove(KEY_LAYOUT_OVERRIDE)
        remove(KEY_MONITOR_ROLE)
        remove(KEY_TOUCH_OVERLAY)
        remove(KEY_TOUCH_OPACITY)
        remove(KEY_COMPANION_SHORTCUT)
        remove(KEY_AUTO_PAUSE_MODAL)
    }

    var touchOverlayMode: TouchOverlayMode
        get() {
            val name = prefs.safeString(KEY_TOUCH_OVERLAY)
            return TouchOverlayMode.entries.firstOrNull { it.name == name } ?: TouchOverlayMode.AUTO
        }
        set(value) {
            editIfWritable { putString(KEY_TOUCH_OVERLAY, value.name) }
        }

    var touchVisualSkin: TouchVisualSkin
        get() {
            val name = prefs.safeString(KEY_TOUCH_SKIN)
            return TouchVisualSkin.entries.firstOrNull { it.name == name } ?: TouchVisualSkin.MODERN_TRANSLUCENT
        }
        set(value) = editIfWritable { putString(KEY_TOUCH_SKIN, value.name) }

    /** Replaces the on-screen D-pad with a stick that appears on the D-pad side. */
    var isFloatingStickEnabled: Boolean
        get() = prefs.safeBoolean(KEY_TOUCH_FLOATING_STICK, false)
        set(value) = editIfWritable { putBoolean(KEY_TOUCH_FLOATING_STICK, value) }

    /** See [FloatingStickConfig.diagonalBias]; 0 is 4-way. */
    var floatingStickDiagonalBias: Float
        get() = FloatingStickConfig.clampBias(
            prefs.safeFloat(KEY_TOUCH_STICK_DIAGONALS, FloatingStickConfig.DEFAULT_DIAGONAL_BIAS)
        )
        set(value) = editIfWritable { putFloat(KEY_TOUCH_STICK_DIAGONALS, FloatingStickConfig.clampBias(value)) }

    /** On-screen auto-fire. The input router disables pulses during RetroAchievements Hardcore. */
    var touchTurbo: TurboConfig
        get() {
            val cadence = prefs.safeString(KEY_TOUCH_TURBO_CADENCE)
            return TurboConfig(
                buttons = prefs.safeInt(KEY_TOUCH_TURBO_BUTTONS, 0) and TurboConfig.ELIGIBLE_MASK,
                cadence = TurboCadence.entries.firstOrNull { it.name == cadence } ?: TurboCadence.HZ_15
            )
        }
        set(value) = editIfWritable {
            putInt(KEY_TOUCH_TURBO_BUTTONS, value.buttons and TurboConfig.ELIGIBLE_MASK)
            putString(KEY_TOUCH_TURBO_CADENCE, value.cadence.name)
        }

    private fun readTouchHapticStrength(): TouchHapticStrength {
        val name = prefs.safeString(KEY_TOUCH_HAPTIC)
        val current = TouchHapticStrength.entries.firstOrNull { it.name == name }
        val default = TouchHapticStrength.NORMAL
        if (!prefs.contains(KEY_LEGACY_TOUCH_HAPTICS)) return current ?: default

        val legacy = prefs.safeString(KEY_LEGACY_TOUCH_HAPTICS)
        val strength = current ?: TouchHapticMode.entries.firstOrNull { it.name == legacy }?.strength ?: default
        editIfWritable {
            putString(KEY_TOUCH_HAPTIC, strength.name)
            remove(KEY_LEGACY_TOUCH_HAPTICS)
        }
        return strength
    }

    /** Compatibility for callers using the original three haptic levels. */
    var touchHapticMode: TouchHapticMode
        get() {
            val strength = readTouchHapticStrength()
            return TouchHapticMode.entries.firstOrNull { it.strength == strength } ?: TouchHapticMode.CRISP
        }
        set(value) = editIfWritable {
            putString(KEY_TOUCH_HAPTIC, value.strength.name)
            remove(KEY_LEGACY_TOUCH_HAPTICS)
        }

    /**
     * In [TouchOverlayMode.AUTO], fade the controls out on gamepad input and restore them on a screen
     * touch. Off keeps them on screen. The other modes are explicit choices and ignore this.
     */
    var isTouchAutoHideOnGamepad: Boolean
        get() = prefs.safeBoolean(KEY_TOUCH_AUTO_HIDE, true)
        set(value) = editIfWritable { putBoolean(KEY_TOUCH_AUTO_HIDE, value) }

    /** The custom layout for [key]; missing or corrupt data is the console default. */
    fun touchLayout(key: TouchLayoutProfileKey): TouchCustomLayout =
        TouchCustomLayout.fromJson(prefs.safeString(KEY_TOUCH_LAYOUT_PREFIX + key.storageId, null))

    /** Saves every entry in one edit; a default layout removes its stored value. */
    fun setTouchLayouts(layouts: Map<TouchLayoutProfileKey, TouchCustomLayout>) = editIfWritable {
        for ((key, layout) in layouts) {
            val name = KEY_TOUCH_LAYOUT_PREFIX + key.storageId
            if (layout.isDefault) remove(name) else putString(name, layout.toJson())
        }
    }

    fun resetAllTouchLayouts() = setTouchLayouts(TouchLayoutProfileKey.ALL.associateWith { TouchCustomLayout.DEFAULT })

    /** Speed step remembered per ROM (by storage key); falls back to the global step. */
    fun romSpeed(romKey: String?): Int =
        romKey?.let { prefs.safeInt(KEY_ROM_SPEED_PREFIX + it, 0) }?.takeIf { it > 0 }?.coerceIn(MIN_SPEED, MAX_SPEED)
            ?: fastForwardMultiplier

    fun setRomSpeed(romKey: String?, speed: Int) {
        editIfWritable {
            putInt(KEY_FAST_FORWARD, speed)
            if (romKey != null) putInt(KEY_ROM_SPEED_PREFIX + romKey, speed)
        }
    }

    fun registerChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(l)

    fun unregisterChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(l)

    var isSmartFastForwardEnabled: Boolean
        // ponytail: off until verified on a real ROM (#153 review); flip the default once it is.
        get() = prefs.safeBoolean(KEY_SMART_FAST_FORWARD, false)
        set(value) {
            editIfWritable { putBoolean(KEY_SMART_FAST_FORWARD, value) }
        }

    var isRewindEnabled: Boolean
        get() = prefs.safeBoolean(KEY_REWIND_ENABLED, false)
        set(value) {
            editIfWritable { putBoolean(KEY_REWIND_ENABLED, value) }
        }

    var rewindHotkey: RewindHotkey
        get() = RewindHotkey.values().firstOrNull { it.name == prefs.safeString(KEY_REWIND_HOTKEY, null) }
            ?: RewindHotkey.SELECT_L1
        set(value) {
            editIfWritable { putString(KEY_REWIND_HOTKEY, value.name) }
        }

    /** Boot-time resume (#153): on ROM load, boot the newest eligible save state. */
    var isBootResumeEnabled: Boolean
        get() = prefs.safeBoolean(KEY_BOOT_RESUME, true)
        set(value) {
            editIfWritable { putBoolean(KEY_BOOT_RESUME, value) }
        }

    var retroAchievementsHardcore: Boolean
        get() = prefs.safeBoolean("key_ra_hardcore", false)
        set(value) {
            editIfWritable { putBoolean("key_ra_hardcore", value) }
        }

    var retroAchievementsBanners: Boolean
        get() = prefs.safeBoolean("key_ra_banners", true)
        set(value) {
            editIfWritable { putBoolean("key_ra_banners", value) }
        }

    var retroAchievementsSound: Boolean
        get() = prefs.safeBoolean("key_ra_sound", false)
        set(value) {
            editIfWritable { putBoolean("key_ra_sound", value) }
        }

    /** Smart fast-forward's learned field/battle callbacks, per ROM SHA-256. */
    fun smartFastForwardLearned(romSha256: String): String? = prefs.safeString(KEY_SMART_FF_LEARNED + romSha256, null)

    fun setSmartFastForwardLearned(romSha256: String, encoded: String) =
        editIfWritable { putString(KEY_SMART_FF_LEARNED + romSha256, encoded) }

    var isAudioEnabled: Boolean
        get() = prefs.safeBoolean(KEY_AUDIO_ENABLED, true)
        set(value) {
            editIfWritable { putBoolean(KEY_AUDIO_ENABLED, value) }
        }

    var isStretchToFitEnabled: Boolean
        get() = prefs.safeBoolean(KEY_STRETCH_TO_FIT, false)
        set(value) {
            editIfWritable { putBoolean(KEY_STRETCH_TO_FIT, value) }
        }

    var romsFolderUri: String?
        get() = prefs.safeString(KEY_ROMS_FOLDER_URI, null)
        set(value) {
            editIfWritable { putString(KEY_ROMS_FOLDER_URI, value) }
        }

    var savesFolderUri: String?
        get() = prefs.safeString(KEY_SAVES_FOLDER_URI, null)
        set(value) {
            editIfWritable { putString(KEY_SAVES_FOLDER_URI, value) }
        }

    /** #153 opt-in: SAF tree where `<rom>.sav` is shared with other emulators; null = sharing off. */
    var shareSavesFolderUri: String?
        get() = prefs.safeString(KEY_SHARE_SAVES_FOLDER_URI, null)
        set(value) {
            editIfWritable { putString(KEY_SHARE_SAVES_FOLDER_URI, value) }
        }

    var lastPlayedRomUri: String?
        get() = prefs.safeString(KEY_LAST_PLAYED_ROM_URI, null)
        set(value) {
            editIfWritable {
                if (value == null) remove(KEY_LAST_PLAYED_ROM_URI)
                else putString(KEY_LAST_PLAYED_ROM_URI, value)
            }
        }

    var lastPlayedRomTitle: String?
        get() = prefs.safeString(KEY_LAST_PLAYED_ROM_TITLE, null)
        set(value) {
            editIfWritable {
                if (value == null) remove(KEY_LAST_PLAYED_ROM_TITLE)
                else putString(KEY_LAST_PLAYED_ROM_TITLE, value)
            }
        }

    /** Clears recorded Continue state atomically. */
    fun clearLastPlayedRom() {
        editIfWritable {
            remove(KEY_LAST_PLAYED_ROM_URI)
            remove(KEY_LAST_PLAYED_ROM_TITLE)
        }
    }

    /** Optional status bar above the game (#153). Off by default. */
    var isGameStatusBarEnabled: Boolean
        get() = prefs.safeBoolean(KEY_GAME_STATUS_BAR, false)
        set(value) {
            editIfWritable { putBoolean(KEY_GAME_STATUS_BAR, value) }
        }

    /** Whether the Battle Console opens automatically when a battle starts. */
    var isBattleAutoOpenEnabled: Boolean
        get() {
            val hasCurrentValue = prefs.contains(KEY_BATTLE_AUTO_OPEN)
            val currentValue = prefs.safeBoolean(KEY_BATTLE_AUTO_OPEN, true)
            val hasLegacyValue = prefs.contains(LEGACY_KEY_BATTLE_AUTO_OPEN)
            val legacyValue = prefs.safeBoolean(LEGACY_KEY_BATTLE_AUTO_OPEN, true)
            val resolvedValue = BattleAutoOpenPreference.resolve(
                hasCurrentValue = hasCurrentValue,
                currentValue = currentValue,
                hasLegacyValue = hasLegacyValue,
                legacyValue = legacyValue
            )
            // Preserve the former preference while migrating its now-correct meaning,
            // unless schema is read-only from a newer unsupported version.
            if (!isSchemaReadOnly && !hasCurrentValue && hasLegacyValue) {
                prefs.edit()
                    .putBoolean(KEY_BATTLE_AUTO_OPEN, resolvedValue)
                    .remove(LEGACY_KEY_BATTLE_AUTO_OPEN)
                    .apply()
            }
            return resolvedValue
        }
        set(value) {
            editIfWritable {
                putBoolean(KEY_BATTLE_AUTO_OPEN, value)
                remove(LEGACY_KEY_BATTLE_AUTO_OPEN)
            }
        }

    var isInteractiveBattleControlsEnabled: Boolean
        get() = prefs.safeBoolean(KEY_INTERACTIVE_BATTLE_CONTROLS_ENABLED, false)
        set(value) {
            editIfWritable { putBoolean(KEY_INTERACTIVE_BATTLE_CONTROLS_ENABLED, value) }
        }

    /** Whether Battle-tab move tiles show the damage % line. Display only; Details keeps it. */
    var isMoveTileDamageShown: Boolean
        get() = prefs.safeBoolean(KEY_MOVE_TILE_DAMAGE_SHOWN, true)
        set(value) {
            editIfWritable { putBoolean(KEY_MOVE_TILE_DAMAGE_SHOWN, value) }
        }

    /** Whether Battle-tab move tiles show the effectiveness label. Display only; Details keeps it. */
    var isMoveTileEffectivenessShown: Boolean
        get() = prefs.safeBoolean(KEY_MOVE_TILE_EFFECTIVENESS_SHOWN, true)
        set(value) {
            editIfWritable { putBoolean(KEY_MOVE_TILE_EFFECTIVENESS_SHOWN, value) }
        }

    var legacySavesCheckedOnFirstOpen: Boolean
        get() = prefs.safeBoolean(KEY_LEGACY_SAVES_CHECKED, false)
        set(value) {
            editIfWritable { putBoolean(KEY_LEGACY_SAVES_CHECKED, value) }
        }

    /** Whether the first-run inline onboarding card on the Library screen has been dismissed. */
    var isOnboardingDismissed: Boolean
        get() = prefs.safeBoolean(KEY_ONBOARDING_DISMISSED, false)
        set(value) {
            editIfWritable { putBoolean(KEY_ONBOARDING_DISMISSED, value) }
        }

    companion object {
        const val STORAGE_SCHEMA_VERSION = StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION
        const val SETTINGS_SCHEMA_VERSION = StorageSchemaMigration.CURRENT_SETTINGS_SCHEMA_VERSION

        const val MIN_SPEED = 1
        const val MAX_SPEED = 4

        /** L2/R2 speed stepping, clamped to the Settings range (1x-4x). */
        /** Hold-to-speed rates for [TriggerShortcutMode.HOLD_SPEED]. */
        const val HOLD_SLOW_SPEED = 0.5f
        const val HOLD_FAST_SPEED = MAX_SPEED.toFloat()

        /** AYN (Odin/Thor) and Retroid handhelds label A/B Nintendo-style but report Xbox keycodes. */
        fun swapABByDefault(manufacturer: String?, brand: String?, model: String?): Boolean =
            listOf(manufacturer, brand, model).any { v ->
                val t = v?.trim()?.lowercase() ?: return@any false
                t == "ayn" || t.startsWith("ayn ") || t.startsWith("odin") || t.contains("retroid")
            }

        fun steppedSpeed(current: Int, delta: Int): Int = (current + delta).coerceIn(MIN_SPEED, MAX_SPEED)

        private const val KEY_SWAP_AB = "key_swap_ab"
        private const val KEY_SWAP_AB_MIGRATED = "key_swap_ab_device_default_applied"
        private const val KEY_AUTO_PAUSE_MODAL = "auto_pause_modal_overlay"
        private const val KEY_REDUCE_MOTION = "reduce_motion"
        private const val KEY_COMPANION_SHORTCUT = "companion_toggle_shortcut"
        const val KEY_MONITOR_ROLE = "external_monitor_role"
        const val KEY_LAYOUT_OVERRIDE = "adaptive_layout_override"
        private const val KEY_TOUCH_SCALE = "touch_controls_scale"
        private const val KEY_TOUCH_OPACITY = "touch_controls_opacity"
        private const val KEY_TOUCH_PRESET = "touch_layout_preset"
        private const val KEY_TOUCH_DEADZONE = "touch_dpad_deadzone"
        private const val KEY_TOUCH_DIAGONAL = "touch_dpad_diagonal_bias"
        private const val KEY_TOUCH_DPAD_X = "touch_dpad_offset_x"
        private const val KEY_TOUCH_DPAD_Y = "touch_dpad_offset_y"
        private const val KEY_TOUCH_FACE_X = "touch_face_offset_x"
        private const val KEY_TOUCH_FACE_Y = "touch_face_offset_y"
        private const val KEY_TOUCH_HAPTIC = "touch_haptic_strength"
        private const val KEY_TOUCH_SWAP_SHOULDERS = "touch_swap_shoulders_with_mirror"
        private val TOUCH_ERGONOMICS_KEYS = listOf(
            KEY_TOUCH_PRESET, KEY_TOUCH_DEADZONE, KEY_TOUCH_DIAGONAL, KEY_TOUCH_DPAD_X, KEY_TOUCH_DPAD_Y,
            KEY_TOUCH_FACE_X, KEY_TOUCH_FACE_Y, KEY_TOUCH_HAPTIC, KEY_TOUCH_SWAP_SHOULDERS
        )
        private const val KEY_TOUCH_OVERLAY = "key_touch_overlay_mode"
        private const val KEY_TOUCH_SKIN = "touch_controls_skin"
        private const val KEY_TOUCH_FLOATING_STICK = "touch_floating_stick"
        private const val KEY_TOUCH_STICK_DIAGONALS = "touch_floating_stick_diagonals"
        private const val KEY_TOUCH_TURBO_BUTTONS = "touch_turbo_buttons"
        private const val KEY_TOUCH_TURBO_CADENCE = "touch_turbo_cadence"
        private const val KEY_LEGACY_TOUCH_HAPTICS = "touch_haptic_mode"
        private const val KEY_TOUCH_AUTO_HIDE = "touch_auto_hide_on_gamepad"
        private const val KEY_TOUCH_LAYOUT_PREFIX = "touch_layout_"
        private const val KEY_ROM_SPEED_PREFIX = "key_rom_speed_"
        private const val KEY_TRIGGER_MODE = "key_trigger_shortcut_mode"
        private const val KEY_SHADER_FILTER = "key_shader_filter"
        private const val KEY_CONSOLE_SHADER = "key_console_shader"
        private const val KEY_DMG_PALETTE = "key_dmg_palette"
        private const val KEY_INTEGER_SCALING = "key_integer_scaling"
        private const val KEY_PITCH_STEADY_AUDIO = "key_pitch_steady_audio"
        private const val KEY_FAST_FORWARD = "key_fast_forward"
        private const val KEY_SMART_FAST_FORWARD = "key_smart_fast_forward"
        private const val KEY_REWIND_ENABLED = "key_rewind_enabled"
        private const val KEY_REWIND_HOTKEY = "key_rewind_hotkey"
        private const val KEY_SMART_FF_LEARNED = "key_smart_ff_learned_"
        private const val KEY_BOOT_RESUME = "key_boot_resume"
        private const val KEY_COMPANION_VISUAL_STYLE = "key_companion_visual_style"
        private const val KEY_AUDIO_ENABLED = "key_audio_enabled"
        private const val KEY_STRETCH_TO_FIT = "key_stretch_to_fit"
        private const val KEY_ROMS_FOLDER_URI = "key_roms_folder_uri"
        private const val KEY_SAVES_FOLDER_URI = "key_saves_folder_uri"
        private const val KEY_SHARE_SAVES_FOLDER_URI = "key_share_saves_folder_uri"
        private const val KEY_LAST_PLAYED_ROM_URI = "key_last_played_rom_uri"
        private const val KEY_LAST_PLAYED_ROM_TITLE = "key_last_played_rom_title"
        private const val KEY_BATTLE_AUTO_OPEN = "key_battle_auto_open"
        const val KEY_GAME_STATUS_BAR = "key_game_status_bar"
        private const val LEGACY_KEY_BATTLE_AUTO_OPEN = "key_battle_tab_enabled"
        private const val KEY_INTERACTIVE_BATTLE_CONTROLS_ENABLED = "key_interactive_battle_controls_enabled"
        private const val KEY_MOVE_TILE_DAMAGE_SHOWN = "key_move_tile_damage_shown"
        private const val KEY_MOVE_TILE_EFFECTIVENESS_SHOWN = "key_move_tile_effectiveness_shown"
        private const val KEY_LEGACY_SAVES_CHECKED = "key_legacy_saves_checked"
        private const val KEY_ONBOARDING_DISMISSED = "key_onboarding_dismissed"
    }
}
