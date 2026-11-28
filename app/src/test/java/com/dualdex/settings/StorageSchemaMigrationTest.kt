package com.dualdex.settings

import com.dualdex.emulator.RomDurableResumeTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageSchemaMigrationTest {

    @Test
    fun freshPreferences_migrateFromV0ToV1Deterministically() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences()
        val settings = SettingsManager(prefs)

        assertTrue(settings.lastSchemaMigrationOutcome is StorageSchemaMigration.Outcome.Migrated)
        val migrated = settings.lastSchemaMigrationOutcome as StorageSchemaMigration.Outcome.Migrated
        assertEquals(0, migrated.previousStorageVersion)
        assertEquals(SettingsManager.STORAGE_SCHEMA_VERSION, migrated.currentStorageVersion)
        assertEquals(0, migrated.previousSettingsVersion)
        assertEquals(SettingsManager.SETTINGS_SCHEMA_VERSION, migrated.currentSettingsVersion)

        assertEquals(StorageSchemaMigration.CURRENT_STORAGE_SCHEMA_VERSION, settings.storageSchemaVersion)
        assertEquals(StorageSchemaMigration.CURRENT_SETTINGS_SCHEMA_VERSION, settings.settingsSchemaVersion)
    }

    @Test
    fun v0LegacyPreferences_cleanlyMigrateLegacyKeysAndClampSpeed() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences().apply {
            edit()
                .putString("key_gemini_api_key", "secret-token")
                .putString("key_gemini_model", "legacy-model")
                .putBoolean("key_battle_tab_enabled", false)
                .putInt("key_fast_forward", 99)
                .apply()
        }

        val settings = SettingsManager(prefs)

        assertTrue(settings.lastSchemaMigrationOutcome is StorageSchemaMigration.Outcome.Migrated)
        assertFalse(prefs.contains("key_gemini_api_key"))
        assertFalse(prefs.contains("key_gemini_model"))
        assertFalse(prefs.contains("key_battle_tab_enabled"))
        assertFalse(settings.isBattleAutoOpenEnabled)
        assertEquals(SettingsManager.MAX_SPEED, settings.fastForwardMultiplier)
        assertEquals(1, settings.storageSchemaVersion)
        assertEquals(1, settings.settingsSchemaVersion)
    }

    @Test
    fun migration_isIdempotentOnSubsequentInitializations() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences()
        val first = SettingsManager(prefs)
        assertTrue(first.lastSchemaMigrationOutcome is StorageSchemaMigration.Outcome.Migrated)

        val second = SettingsManager(prefs)
        assertTrue(second.lastSchemaMigrationOutcome is StorageSchemaMigration.Outcome.AlreadyCurrent)
        assertEquals(1, second.storageSchemaVersion)
        assertEquals(1, second.settingsSchemaVersion)
    }

    @Test
    fun forwardVersionGuard_refusesToModifyUnknownNewerSchemas() {
        val prefs = RomDurableResumeTest.FakeSharedPreferences().apply {
            edit()
                .putInt(StorageSchemaMigration.KEY_STORAGE_SCHEMA_VERSION, 99)
                .putInt(StorageSchemaMigration.KEY_SETTINGS_SCHEMA_VERSION, 42)
                .putString("future_only_setting", "keep-intact")
                .putString("key_gemini_api_key", "do-not-touch-future-schema")
                .apply()
        }

        val settings = SettingsManager(prefs)

        assertTrue(settings.lastSchemaMigrationOutcome is StorageSchemaMigration.Outcome.UnsupportedNewerSchema)
        val guard = settings.lastSchemaMigrationOutcome as StorageSchemaMigration.Outcome.UnsupportedNewerSchema
        assertEquals(99, guard.foundStorageVersion)
        assertEquals(42, guard.foundSettingsVersion)
        assertEquals(99, settings.storageSchemaVersion)
        assertEquals(42, settings.settingsSchemaVersion)
        assertEquals("keep-intact", prefs.getString("future_only_setting", null))
        assertTrue(prefs.contains("key_gemini_api_key"))
    }
}
