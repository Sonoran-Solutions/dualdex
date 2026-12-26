package com.dualdex.settings

import com.dualdex.emulator.AudioDriver
import com.dualdex.emulator.ConsoleShader
import com.dualdex.emulator.LibretroCoreBridge
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomDurableResumeTest.FakeSharedPreferences
import com.dualdex.emulator.ShaderFilter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShaderAndAudioSettingsTest {
    private val prefs = FakeSharedPreferences()
    private val settings = SettingsManager(prefs)

    /** A second manager over the same storage, as after an app restart. */
    private fun reopened() = SettingsManager(prefs)

    @Test
    fun defaultsMatchTheBehaviorBeforeTheseSettingsExisted() {
        assertEquals(ShaderPreset(ShaderFilter.NEAREST, null), settings.shaderPreset)
        assertNull(settings.consoleShader)
        assertEquals(DmgPalette.GRAYSCALE, settings.dmgPalette)
        assertFalse(settings.isIntegerScalingEnabled)
        assertTrue(settings.isPitchSteadyFastForwardEnabled)
    }

    @Test
    fun everyShaderPresetRoundTrips() {
        val choices = ShaderPreset.choices(consoleShaders = true)
        assertEquals(ShaderFilter.entries.size + ConsoleShader.entries.size, choices.size)
        assertEquals("labels are distinct", choices.size, choices.map { it.label }.toSet().size)
        for (preset in choices) {
            settings.shaderPreset = preset
            assertEquals(preset, reopened().shaderPreset)
            assertEquals(preset.console, reopened().consoleShader)
        }
    }

    @Test
    fun consolePresetsAreOfferedOnlyWhenTheRendererSupportsThem() {
        assertTrue(ShaderPreset.choices(consoleShaders = false).all { it.console == null })
    }

    @Test
    fun existingShaderKeyKeepsWorkingInBothDirections() {
        prefs.edit().putString("key_shader_filter", "CRT_SCANLINE").apply()
        assertEquals(ShaderPreset(ShaderFilter.CRT_SCANLINE, null), settings.shaderPreset)

        settings.shaderPreset = ShaderPreset(ShaderFilter.NEAREST, ConsoleShader.GBA_COLOR_CORRECT)
        assertEquals("an older build still finds its filter", "CRT_SCANLINE", prefs.getString("key_shader_filter", null))

        settings.shaderPreset = ShaderPreset(ShaderFilter.SHARP_BILINEAR, null)
        assertNull(settings.consoleShader)
        assertEquals(ShaderFilter.SHARP_BILINEAR, settings.shaderFilter)
    }

    @Test
    fun paletteScalingAndAudioRoundTrip() {
        for (palette in DmgPalette.entries) {
            settings.dmgPalette = palette
            assertEquals(palette, reopened().dmgPalette)
        }
        for (enabled in listOf(true, false)) {
            settings.isIntegerScalingEnabled = enabled
            settings.isPitchSteadyFastForwardEnabled = enabled
            assertEquals(enabled, reopened().isIntegerScalingEnabled)
            assertEquals(enabled, reopened().isPitchSteadyFastForwardEnabled)
        }
        assertEquals(
            listOf("Grayscale", "DMG Green", "GB Pocket", "GB Light"),
            DmgPalette.entries.map { it.coreOptionValue }
        )
    }

    @Test
    fun unknownStoredNamesFallBackToDefaults() {
        prefs.edit().putString("key_console_shader", "HOLOGRAM").putString("key_dmg_palette", "PLAID").apply()
        assertNull(settings.consoleShader)
        assertEquals(ShaderFilter.NEAREST, settings.shaderPreset.filter)
        assertEquals(DmgPalette.GRAYSCALE, settings.dmgPalette)
    }

    @Test
    fun newerSchemaBlocksWrites() {
        prefs.edit().putInt(
            StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION, SettingsManager.SETTINGS_SCHEMA_VERSION + 1
        ).apply()
        val readOnly = reopened()
        assertTrue(readOnly.isSchemaReadOnly)
        readOnly.shaderPreset = ShaderPreset(ShaderFilter.NEAREST, ConsoleShader.DMG_GREEN)
        readOnly.dmgPalette = DmgPalette.LIGHT
        readOnly.isIntegerScalingEnabled = true
        readOnly.isPitchSteadyFastForwardEnabled = false
        for (key in listOf("key_console_shader", "key_dmg_palette", "key_integer_scaling", "key_pitch_steady_audio")) {
            assertFalse(key, prefs.contains(key))
        }
    }

    // ---- Values of the wrong type ----

    @Test
    fun valuesOfAnotherTypeReadAsDefaults() {
        val strict = StrictSharedPreferences()
        val keys = listOf(
            "key_shader_filter", "key_console_shader", "key_dmg_palette", "key_companion_visual_style",
            "key_trigger_shortcut_mode", "key_roms_folder_uri", "key_last_played_rom_uri"
        )
        val edit = strict.edit()
        for (key in keys) edit.putInt(key, 7)
        for (key in listOf("key_integer_scaling", "key_pitch_steady_audio", "key_fast_forward", "touch_controls_scale", "key_battle_auto_open")) {
            edit.putString(key, "oops")
        }
        edit.apply()
        val settings = SettingsManager(strict)
        assertFalse(settings.isSchemaReadOnly)
        assertEquals(ShaderPreset(ShaderFilter.NEAREST, null), settings.shaderPreset)
        assertEquals(DmgPalette.GRAYSCALE, settings.dmgPalette)
        assertFalse(settings.isIntegerScalingEnabled)
        assertTrue(settings.isPitchSteadyFastForwardEnabled)
        assertEquals(SettingsManager.MIN_SPEED, settings.fastForwardMultiplier)
        assertEquals(1f, settings.touchControlsScale, 0f)
        assertTrue(settings.isBattleAutoOpenEnabled)
        assertNull(settings.romsFolderUri)

        settings.dmgPalette = DmgPalette.POCKET
        assertEquals("a write repairs the key", DmgPalette.POCKET, SettingsManager(strict).dmgPalette)
    }

    @Test
    fun anUnreadableSchemaVersionCountsAsNewerAndIsNeverOverwritten() {
        for (key in listOf(StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION)) {
            val strict = StrictSharedPreferences()
            strict.edit().putString(key, "2.0").apply()
            val settings = SettingsManager(strict)
            assertTrue(settings.isSchemaReadOnly)
            settings.dmgPalette = DmgPalette.LIGHT
            assertEquals(mapOf(key to "2.0"), strict.all)
        }
    }

    // ---- The host the controls act on ----

    private class Host(val settings: SettingsManager) {
        val options = mutableListOf<Pair<String, String>>()
        val core = LibretroCoreCoordinator(object : LibretroCoreBridge {
            override fun setCoreOption(key: String, value: String): Boolean = options.add(key to value)
        })
        val audio = AudioDriver()
        var shader: ConsoleShader? = null
        var integerScaling: Boolean? = null
        val binding = DisplayAudioBinding(
            settings, core, audio,
            setConsoleShader = { shader = it }, setIntegerScaling = { integerScaling = it }, runOffMainThread = { it() }
        )
    }

    @After
    fun clearHost() {
        DisplayAudioHost.applyConsoleShader = null
        DisplayAudioHost.applyIntegerScaling = null
        DisplayAudioHost.applyDmgPalette = null
        DisplayAudioHost.applyPitchSteadyAudio = null
    }

    @Test
    fun storedValuesReachTheHostOnStartAndOnEveryRomLoad() {
        settings.shaderPreset = ShaderPreset(ShaderFilter.NEAREST, ConsoleShader.GBC_LCD_GRID)
        settings.isIntegerScalingEnabled = true
        settings.dmgPalette = DmgPalette.POCKET
        settings.isPitchSteadyFastForwardEnabled = false

        val host = Host(reopened())
        host.binding.install()
        assertEquals(ConsoleShader.GBC_LCD_GRID, host.shader)
        assertEquals(true, host.integerScaling)
        assertFalse(host.audio.pitchSteadyFastForwardEnabled)
        assertEquals(listOf("mgba_gb_colors" to "GB Pocket"), host.options)

        host.options.clear()
        assertTrue(host.core.loadRom("red.gb"))
        assertEquals(listOf("mgba_gb_colors" to "GB Pocket"), host.options)
    }

    @Test
    fun changesReachTheHostWhileRunning() {
        val host = Host(settings)
        host.binding.install()
        host.options.clear()
        DisplayAudioHost.applyConsoleShader!!(ConsoleShader.DMG_GREEN)
        DisplayAudioHost.applyIntegerScaling!!(true)
        DisplayAudioHost.applyPitchSteadyAudio!!(false)
        DisplayAudioHost.applyDmgPalette!!(DmgPalette.LIGHT)
        DisplayAudioHost.applyDmgPalette!!(DmgPalette.DMG_GREEN)
        assertEquals(ConsoleShader.DMG_GREEN, host.shader)
        assertEquals(true, host.integerScaling)
        assertFalse(host.audio.pitchSteadyFastForwardEnabled)
        assertEquals(listOf("GB Light", "DMG Green"), host.options.map { it.second })
        assertEquals("DMG Green", host.core.dmgPalettePreset)
    }

    @Test
    fun releaseClearsOnlyItsOwnHooks() {
        val old = Host(settings).apply { binding.install() }
        val recreated = Host(settings).apply { binding.install() }
        old.binding.release()
        DisplayAudioHost.applyIntegerScaling!!(true)
        assertEquals("the live activity keeps its hooks", true, recreated.integerScaling)
        assertEquals(false, old.integerScaling)

        recreated.binding.release()
        assertNull(DisplayAudioHost.applyConsoleShader)
        assertNull(DisplayAudioHost.applyIntegerScaling)
        assertNull(DisplayAudioHost.applyDmgPalette)
        assertNull(DisplayAudioHost.applyPitchSteadyAudio)
    }
}
