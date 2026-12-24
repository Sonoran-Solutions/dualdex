package com.dualdex.settings

import android.content.SharedPreferences
import com.dualdex.emulator.RomDurableResumeTest.FakeSharedPreferences
import com.dualdex.emulator.TouchErgonomicsConfig
import com.dualdex.emulator.TouchHapticStrength
import com.dualdex.emulator.TouchLayoutPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchErgonomicsSettingsTest {
    private val floatKeys = listOf(
        "touch_dpad_deadzone", "touch_dpad_diagonal_bias", "touch_dpad_offset_x", "touch_dpad_offset_y",
        "touch_face_offset_x", "touch_face_offset_y"
    )
    private val custom = TouchErgonomicsConfig(
        TouchLayoutPreset.ONE_HANDED_LEFT, 0.28f, 22.5f, -12f, 7.5f, 24f, -24f, TouchHapticStrength.STRONG,
        swapShouldersWithMirror = false
    )

    private fun corrupted(value: Float) = SettingsManager(FakeSharedPreferences().apply {
        edit().apply { floatKeys.forEach { putFloat(it, value) } }.apply()
    }).touchErgonomics

    @Test
    fun defaultsMatchTheDocumentedCalibration() {
        val c = SettingsManager(FakeSharedPreferences()).touchErgonomics
        assertEquals(TouchErgonomicsConfig(), c)
        assertEquals(TouchLayoutPreset.STANDARD, c.preset)
        assertEquals(0.20f, c.dpadDeadzoneFraction, 0f)
        assertEquals(45f, c.diagonalBiasDegrees, 0f)
        assertEquals(TouchHapticStrength.NORMAL, c.hapticStrength)
        assertTrue(c.swapShouldersWithMirror)
    }

    @Test
    fun everyValueRoundTrips() {
        val prefs = FakeSharedPreferences()
        SettingsManager(prefs).touchErgonomics = custom
        assertEquals(custom, SettingsManager(prefs).touchErgonomics)
        for (preset in TouchLayoutPreset.entries) for (haptic in TouchHapticStrength.entries) {
            val c = TouchErgonomicsConfig(preset = preset, hapticStrength = haptic)
            SettingsManager(prefs).touchErgonomics = c
            assertEquals(c, SettingsManager(prefs).touchErgonomics)
        }
    }

    @Test
    fun unknownEnumNamesFallBackWithoutLosingOtherValues() {
        val prefs = FakeSharedPreferences()
        SettingsManager(prefs).touchErgonomics = custom
        prefs.edit().putString("touch_layout_preset", "UPSIDE_DOWN").putString("touch_haptic_strength", "").apply()
        assertEquals(
            custom.copy(preset = TouchLayoutPreset.STANDARD, hapticStrength = TouchHapticStrength.NORMAL),
            SettingsManager(prefs).touchErgonomics
        )
    }

    @Test
    fun outOfRangeAndNonFiniteNumbersAreMadeSafeOnRead() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(TouchErgonomicsConfig(), corrupted(bad))
        }
        assertEquals(
            TouchErgonomicsConfig(TouchLayoutPreset.STANDARD, 0.38f, 60f, 24f, 24f, 24f, 24f), corrupted(1000f)
        )
        assertEquals(
            TouchErgonomicsConfig(TouchLayoutPreset.STANDARD, 0.10f, 22.5f, -24f, -24f, -24f, -24f), corrupted(-1000f)
        )
    }

    @Test
    fun unsafeNumbersAreNeverStored() {
        val prefs = FakeSharedPreferences()
        SettingsManager(prefs).touchErgonomics =
            TouchErgonomicsConfig(TouchLayoutPreset.COMPACT, Float.NaN, 500f, Float.NEGATIVE_INFINITY, 99f, -99f, 3f)
        assertEquals(
            listOf(0.20f, 60f, 0f, 24f, -24f, 3f), floatKeys.map { prefs.getFloat(it, -1f) }
        )
    }

    /** Android's own implementation throws when a key holds another type; the shared fake does not. */
    @Test
    fun wronglyTypedPreferencesFallBackInsteadOfCrashing() {
        val fake = FakeSharedPreferences()
        val thrown = HashMap<String, Int>()
        val throwing = object : SharedPreferences by fake {
            // The visibility mode predates the "touch_" names.
            private fun corrupt(key: String?): Boolean {
                if (key == null || !(key.startsWith("touch_") || key == "key_touch_overlay_mode")) return false
                thrown.merge(key, 1, Int::plus)
                return true
            }
            override fun getFloat(key: String?, defValue: Float) =
                if (corrupt(key)) throw ClassCastException() else fake.getFloat(key, defValue)
            override fun getString(key: String?, defValue: String?) =
                if (corrupt(key)) throw ClassCastException() else fake.getString(key, defValue)
            override fun getBoolean(key: String?, defValue: Boolean) =
                if (corrupt(key)) throw ClassCastException() else fake.getBoolean(key, defValue)
        }
        val settings = SettingsManager(throwing)
        assertEquals(TouchErgonomicsConfig(), settings.touchErgonomics)
        assertEquals(1f, settings.touchControlsScale, 0f)
        assertEquals(0.55f, settings.touchControlsOpacity, 0f)
        assertEquals(null, thrown["key_touch_overlay_mode"])
        assertEquals(TouchOverlayMode.AUTO, settings.touchOverlayMode)
        assertEquals("the legacy key really threw", 1, thrown["key_touch_overlay_mode"])
        assertTrue("every other key threw too: $thrown", thrown.keys.containsAll(
            floatKeys + listOf(
                "touch_layout_preset", "touch_haptic_strength", "touch_swap_shoulders_with_mirror",
                "touch_controls_scale", "touch_controls_opacity"
            )
        ))
    }

    @Test
    fun nonFiniteScaleAndOpacityUseTheDefaultsOnReadAndWrite() {
        val prefs = FakeSharedPreferences()
        val settings = SettingsManager(prefs)
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            prefs.edit().putFloat("touch_controls_scale", bad).putFloat("touch_controls_opacity", bad).apply()
            assertEquals(1f, settings.touchControlsScale, 0f)
            assertEquals(0.55f, settings.touchControlsOpacity, 0f)

            settings.touchControlsScale = bad
            settings.touchControlsOpacity = bad
            assertEquals(1f, prefs.getFloat("touch_controls_scale", -1f), 0f)
            assertEquals(0.55f, prefs.getFloat("touch_controls_opacity", -1f), 0f)
        }
        settings.touchControlsScale = 9f
        settings.touchControlsOpacity = 0f
        assertEquals("finite values still clamp", 1.25f to 0.25f, settings.touchControlsScale to settings.touchControlsOpacity)
    }

    @Test
    fun resetRestoresTheTouchLayoutAndNothingElse() {
        val prefs = FakeSharedPreferences()
        val settings = SettingsManager(prefs)
        settings.touchErgonomics = custom
        settings.touchControlsScale = 1.25f
        settings.touchControlsOpacity = 0.90f
        settings.touchOverlayMode = TouchOverlayMode.ALWAYS
        settings.swapAB = true

        settings.resetTouchLayoutToDefaults()

        assertEquals(TouchErgonomicsConfig(), SettingsManager(prefs).touchErgonomics)
        assertEquals(1f, settings.touchControlsScale, 0f)
        assertTrue((floatKeys + "touch_layout_preset").none(prefs::contains))
        assertEquals(0.90f, settings.touchControlsOpacity, 0f)
        assertEquals(TouchOverlayMode.ALWAYS, settings.touchOverlayMode)
        assertTrue(settings.swapAB)
    }

    @Test
    fun adaptiveResetAlsoClearsTheTouchLayout() {
        val settings = SettingsManager(FakeSharedPreferences())
        settings.touchErgonomics = custom
        settings.resetAdaptiveDefaults()
        assertEquals(TouchErgonomicsConfig(), settings.touchErgonomics)
    }

    @Test
    fun newerSchemaIsLeftUntouched() {
        val prefs = FakeSharedPreferences().apply {
            edit().putInt(StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, 99)
                .putInt(StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION, 99)
                .putString("touch_layout_preset", "COMPACT").apply()
        }
        val settings = SettingsManager(prefs)
        settings.touchErgonomics = custom
        assertFalse(prefs.contains("touch_dpad_deadzone"))
        settings.resetTouchLayoutToDefaults()
        assertEquals(TouchLayoutPreset.COMPACT, settings.touchErgonomics.preset)
    }
}
