package com.dualdex.settings

import com.dualdex.emulator.ConsoleShader
import com.dualdex.emulator.RomDurableResumeTest.FakeSharedPreferences
import com.dualdex.emulator.ShaderFilter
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
}
