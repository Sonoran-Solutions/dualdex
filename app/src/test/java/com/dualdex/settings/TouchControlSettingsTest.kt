package com.dualdex.settings

import com.dualdex.emulator.FloatingStickConfig
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.RomDurableResumeTest.FakeSharedPreferences
import com.dualdex.emulator.TouchConsoleProfile
import com.dualdex.emulator.TouchControlId
import com.dualdex.emulator.TouchControlPlacement
import com.dualdex.emulator.TouchCustomLayout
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
