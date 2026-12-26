package com.dualdex.settings

import android.content.SharedPreferences
import com.dualdex.emulator.FloatingStickConfig
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.RomDurableResumeTest.FakeSharedPreferences
import com.dualdex.emulator.TouchConsoleProfile
import com.dualdex.emulator.TouchControlId
import com.dualdex.emulator.TouchControlPlacement
import com.dualdex.emulator.TouchCustomLayout
import com.dualdex.emulator.TouchErgonomicsConfig
import com.dualdex.emulator.TouchHapticStrength
import com.dualdex.emulator.TouchLayoutPreset
import com.dualdex.emulator.TouchLayoutProfileKey
import com.dualdex.emulator.TouchPosture
import com.dualdex.emulator.TouchVisualSkin
import com.dualdex.emulator.TurboCadence
import com.dualdex.emulator.TurboConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchControlSettingsTest {
    private fun layout(x: Float) = TouchCustomLayout.DEFAULT.with(TouchControlId.DPAD, TouchControlPlacement(x, 0.5f, 1.2f, 0.4f))

    @Test
    fun defaultsKeepTheExistingBehaviour() {
        SettingsManager(FakeSharedPreferences()).apply {
            assertEquals(TouchVisualSkin.MODERN_TRANSLUCENT, touchVisualSkin)
            assertFalse(isFloatingStickEnabled)
            assertEquals(FloatingStickConfig.DEFAULT_DIAGONAL_BIAS, floatingStickDiagonalBias, 0f)
            assertEquals(TurboConfig(0, TurboCadence.HZ_15), touchTurbo)
            assertEquals(TouchHapticMode.CRISP, touchHapticMode)
            assertTrue(isTouchAutoHideOnGamepad)
            for (key in TouchLayoutProfileKey.ALL) assertTrue(touchLayout(key).isDefault)
        }
    }

    @Test
    fun legacyHapticsMigrateOnceAndCanonicalStrengthWins() {
        for ((mode, expected) in mapOf(
            "OFF" to TouchHapticStrength.OFF, "LIGHT" to TouchHapticStrength.SUBTLE, "CRISP" to TouchHapticStrength.NORMAL
        )) {
            val prefs = FakeSharedPreferences()
            prefs.edit().putString("touch_haptic_mode", mode).apply()
            val settings = SettingsManager(prefs)
            assertEquals(expected, settings.touchErgonomics.hapticStrength)
            assertEquals(expected.name, prefs.getString("touch_haptic_strength", null))
            assertFalse(prefs.contains("touch_haptic_mode"))
            assertEquals(mode, SettingsManager(prefs).touchHapticMode.name)

            prefs.edit().putString("touch_haptic_strength", "STRONG").putString("touch_haptic_mode", mode).apply()
            assertEquals(TouchHapticStrength.STRONG, settings.touchErgonomics.hapticStrength)
            assertFalse(prefs.contains("touch_haptic_mode"))
            settings.touchHapticMode = TouchHapticMode.LIGHT
            assertEquals("SUBTLE", prefs.getString("touch_haptic_strength", null))
            assertFalse(prefs.contains("touch_haptic_mode"))
        }
    }

    @Test
    fun newerSchemaReadsLegacyHapticsWithoutMigratingOrResetting() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putInt(StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION, 99)
            .putString("touch_haptic_mode", "OFF").apply()
        val before = prefs.all
        val settings = SettingsManager(prefs)
        assertEquals(TouchHapticStrength.OFF, settings.touchErgonomics.hapticStrength)
        settings.resetTouchLayoutToDefaults()
        assertEquals(before, prefs.all)
    }

    @Test
    fun oneTapResetClearsCalibrationAndAllProfileEdits() {
        val prefs = FakeSharedPreferences()
        val settings = SettingsManager(prefs)
        settings.setTouchLayouts(TouchLayoutProfileKey.ALL.associateWith { layout(0.4f) })
        settings.touchErgonomics = TouchErgonomicsConfig(TouchLayoutPreset.LEFT_HANDED, 0.3f, 60f, 12f, -12f)
        prefs.edit().putString("touch_haptic_mode", "OFF").apply()
        settings.resetTouchLayoutToDefaults()
        val reloaded = SettingsManager(prefs)
        assertEquals(TouchErgonomicsConfig(), reloaded.touchErgonomics)
        assertTrue(TouchLayoutProfileKey.ALL.all { reloaded.touchLayout(it).isDefault })
        assertFalse(prefs.contains("touch_haptic_mode"))
    }

    @Test
    fun preferencesSurviveANewManager() {
        val prefs = FakeSharedPreferences()
        SettingsManager(prefs).apply {
            touchVisualSkin = TouchVisualSkin.HIGH_CONTRAST
            isFloatingStickEnabled = true
            floatingStickDiagonalBias = 0.3f
            touchTurbo = TurboConfig(InputManager.BTN_A or InputManager.BTN_R, TurboCadence.HZ_20)
            touchHapticMode = TouchHapticMode.LIGHT
            isTouchAutoHideOnGamepad = false
        }
        SettingsManager(prefs).apply {
            assertEquals(TouchVisualSkin.HIGH_CONTRAST, touchVisualSkin)
            assertTrue(isFloatingStickEnabled)
            assertEquals(0.3f, floatingStickDiagonalBias, 0f)
            assertEquals(TurboConfig(InputManager.BTN_A or InputManager.BTN_R, TurboCadence.HZ_20), touchTurbo)
            assertEquals(TouchHapticMode.LIGHT, touchHapticMode)
            assertFalse(isTouchAutoHideOnGamepad)
        }
    }

    @Test
    fun everyPostureAndConsoleKeepsItsOwnLayout() {
        val prefs = FakeSharedPreferences()
        val layouts = TouchLayoutProfileKey.ALL.withIndex().associate { (i, key) -> key to layout(0.1f + i * 0.05f) }
        SettingsManager(prefs).setTouchLayouts(layouts)
        val reloaded = SettingsManager(prefs)
        assertEquals(12, layouts.size)
        for ((key, expected) in layouts) assertEquals(key.storageId, expected, reloaded.touchLayout(key))

        reloaded.resetAllTouchLayouts()
        for (key in TouchLayoutProfileKey.ALL) assertTrue(SettingsManager(prefs).touchLayout(key).isDefault)
        assertTrue("reset leaves no keys behind", prefs.all.keys.none { it.startsWith("touch_layout_") })
    }

    @Test
    fun savingADefaultLayoutRemovesOnlyThatProfile() {
        val settings = SettingsManager(FakeSharedPreferences())
        val gba = TouchLayoutProfileKey(TouchPosture.PORTRAIT_PHONE, TouchConsoleProfile.GBA)
        val gb = TouchLayoutProfileKey(TouchPosture.PORTRAIT_PHONE, TouchConsoleProfile.GB_GBC)
        settings.setTouchLayouts(mapOf(gba to layout(0.2f), gb to layout(0.3f)))
        settings.setTouchLayouts(mapOf(gba to TouchCustomLayout.DEFAULT))
        assertTrue(settings.touchLayout(gba).isDefault)
        assertEquals(layout(0.3f), settings.touchLayout(gb))
    }

    @Test
    fun corruptValuesFallBackWithoutThrowing() {
        val key = TouchLayoutProfileKey(TouchPosture.TABLETOP, TouchConsoleProfile.NDS)
        val prefs = FakeSharedPreferences()
        prefs.edit()
            .putString("touch_controls_skin", "NEON")
            .putString("touch_haptic_mode", "")
            .putString("touch_turbo_cadence", "HZ_9000")
            .putInt("touch_turbo_buttons", -1)
            .putFloat("touch_floating_stick_diagonals", Float.NaN)
            .putString("touch_layout_TABLETOP_NDS", """{"version":1,"controls":{"DPAD":{"x":NaN,"y":0.5}}}""")
            .apply()
        SettingsManager(prefs).apply {
            assertEquals(TouchVisualSkin.MODERN_TRANSLUCENT, touchVisualSkin)
            assertEquals(TouchHapticMode.CRISP, touchHapticMode)
            assertEquals(TurboConfig(TurboConfig.ELIGIBLE_MASK, TurboCadence.HZ_15), touchTurbo)
            assertEquals(0, touchTurbo.buttons and (InputManager.BTN_START or InputManager.BTN_UP))
            assertEquals(0.5f, floatingStickDiagonalBias, 0f)
            assertTrue(touchLayout(key).isDefault)
        }
    }

    /** Casts like Android's SharedPreferencesImpl, so a wrongly typed value throws ClassCastException. */
    private class StrictPreferences(private val values: FakeSharedPreferences) : SharedPreferences by values {
        override fun getString(key: String?, defValue: String?): String? = (values.all[key] ?: defValue) as String?
        override fun getInt(key: String?, defValue: Int): Int = (values.all[key] ?: defValue) as Int
        override fun getFloat(key: String?, defValue: Float): Float = (values.all[key] ?: defValue) as Float
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (values.all[key] ?: defValue) as Boolean
    }

    @Test
    fun valuesOfTheWrongTypeReadAsDefaultsAndCanBeRewritten() {
        val key = TouchLayoutProfileKey(TouchPosture.PORTRAIT_PHONE, TouchConsoleProfile.GBA)
        val prefs = StrictPreferences(FakeSharedPreferences())
        prefs.edit().apply {
            for (name in listOf(
                "touch_controls_skin", "touch_haptic_mode", "touch_turbo_cadence", "key_touch_overlay_mode",
                "touch_layout_${key.storageId}", "touch_turbo_buttons"
            )) putBoolean(name, true)
            for (name in listOf(
                "touch_floating_stick", "touch_auto_hide_on_gamepad", "touch_floating_stick_diagonals",
                "touch_controls_scale", "touch_controls_opacity", "key_fast_forward"
            )) putString(name, "corrupt")
        }.apply()
        try {
            prefs.getString("touch_controls_skin", null)
            throw AssertionError("the stub must throw like Android does")
        } catch (_: ClassCastException) {}

        SettingsManager(prefs).apply {
            assertEquals(TouchVisualSkin.MODERN_TRANSLUCENT, touchVisualSkin)
            assertEquals(TouchHapticMode.CRISP, touchHapticMode)
            assertEquals(TurboConfig(0, TurboCadence.HZ_15), touchTurbo)
            assertEquals(TouchOverlayMode.AUTO, touchOverlayMode)
            assertTrue(touchLayout(key).isDefault)
            assertFalse(isFloatingStickEnabled)
            assertTrue(isTouchAutoHideOnGamepad)
            assertEquals(FloatingStickConfig.DEFAULT_DIAGONAL_BIAS, floatingStickDiagonalBias, 0f)
            assertEquals(1f, touchControlsScale, 0f)
            assertEquals(0.55f, touchControlsOpacity, 0f)
            assertEquals(1, fastForwardMultiplier)
            assertEquals(1, settingsSchemaVersion)

            touchVisualSkin = TouchVisualSkin.CLASSIC_RETRO
            isFloatingStickEnabled = true
            setTouchLayouts(mapOf(key to layout(0.3f)))
        }
        SettingsManager(prefs).apply {
            assertEquals(TouchVisualSkin.CLASSIC_RETRO, touchVisualSkin)
            assertTrue(isFloatingStickEnabled)
            assertEquals(layout(0.3f), touchLayout(key))
        }
    }

    /** An unreadable marker is an unknown schema, not a missing one: nothing may be migrated or written. */
    @Test
    fun anUnreadableSchemaMarkerMakesTheStoreReadOnly() {
        val markers = listOf(
            StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION
        )
        for (unreadable in markers) for (other in listOf(null, 1)) {
            val prefs = StrictPreferences(FakeSharedPreferences())
            prefs.edit().apply {
                putString(unreadable, "2.0-beta")
                if (other != null) putInt((markers - unreadable).single(), other)
                putString("key_gemini_model", "keep")
                putBoolean("key_battle_tab_enabled", false)
                putBoolean("touch_controls_skin", true)
            }.apply()
            val before = prefs.all.toMap()
            SettingsManager(prefs).apply {
                val name = "$unreadable, other marker $other"
                assertTrue(name, lastSchemaMigrationOutcome is StorageSchemaMigration.Outcome.UnsupportedNewerSchema)
                assertTrue(name, isSchemaReadOnly)
                assertEquals("$name: ordinary fallback", TouchVisualSkin.MODERN_TRANSLUCENT, touchVisualSkin)
                touchVisualSkin = TouchVisualSkin.CLASSIC_RETRO
                fastForwardMultiplier = 3
                migrateSwapABDefault("AYN", "AYN", "Odin 2")
                resetAllTouchLayouts()
                assertEquals(name, before, prefs.all)
            }
        }
    }

    @Test
    fun existingKeysAndSchemaVersionAreUntouched() {
        val prefs = FakeSharedPreferences()
        SettingsManager(prefs).apply {
            touchOverlayMode = TouchOverlayMode.ALWAYS
            touchControlsScale = 1.12f
            setTouchLayouts(mapOf(TouchLayoutProfileKey.ALL.first() to layout(0.4f)))
            resetAllTouchLayouts()
        }
        SettingsManager(prefs).apply {
            assertTrue(lastSchemaMigrationOutcome is StorageSchemaMigration.Outcome.AlreadyCurrent)
            assertEquals(1, settingsSchemaVersion)
            assertEquals(TouchOverlayMode.ALWAYS, touchOverlayMode)
            assertEquals(1.12f, touchControlsScale, 0f)
        }
    }

    @Test
    fun aNewerSchemaBlocksEveryTouchWrite() {
        val key = TouchLayoutProfileKey.ALL.first()
        val prefs = FakeSharedPreferences()
        prefs.edit().putInt(StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION, 99).apply()
        val before = prefs.all
        SettingsManager(prefs).apply {
            assertTrue(isSchemaReadOnly)
            touchVisualSkin = TouchVisualSkin.CLASSIC_RETRO
            isFloatingStickEnabled = true
            floatingStickDiagonalBias = 0f
            touchTurbo = TurboConfig(InputManager.BTN_A)
            touchHapticMode = TouchHapticMode.OFF
            isTouchAutoHideOnGamepad = false
            setTouchLayouts(mapOf(key to layout(0.4f)))
            resetAllTouchLayouts()
        }
        assertEquals(before, prefs.all)
    }
}
