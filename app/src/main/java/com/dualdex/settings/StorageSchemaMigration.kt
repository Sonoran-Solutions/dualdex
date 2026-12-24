package com.dualdex.settings

import android.content.SharedPreferences

/**
 * Deterministic, idempotent schema versioning and migration for persisted DualDex
 * settings and save-storage metadata.
 *
 * Refuses to modify or downgrade preferences written by an unknown newer schema version.
 */
object StorageSchemaMigration {

    const val CURRENT_STORAGE_SCHEMA_VERSION = 1
    const val CURRENT_SETTINGS_SCHEMA_VERSION = 1

    const val KEY_STORAGE_SCHEMA_VERSION = "key_storage_schema_version"
    const val KEY_SETTINGS_SCHEMA_VERSION = "key_settings_schema_version"

    private const val LEGACY_KEY_GEMINI_API_KEY = "key_gemini_api_key"
    private const val LEGACY_KEY_GEMINI_MODEL = "key_gemini_model"
    private const val LEGACY_KEY_BATTLE_AUTO_OPEN = "key_battle_tab_enabled"
    private const val KEY_BATTLE_AUTO_OPEN = "key_battle_auto_open"
    private const val KEY_FAST_FORWARD = "key_fast_forward"

    sealed class Outcome {
        data class Migrated(
            val previousStorageVersion: Int,
            val currentStorageVersion: Int,
            val previousSettingsVersion: Int,
            val currentSettingsVersion: Int
        ) : Outcome()

        data class AlreadyCurrent(
            val storageVersion: Int,
            val settingsVersion: Int
        ) : Outcome()

        data class UnsupportedNewerSchema(
            val foundStorageVersion: Int,
            val supportedStorageVersion: Int,
            val foundSettingsVersion: Int,
            val supportedSettingsVersion: Int
        ) : Outcome()
    }

    /**
     * The stored version under [key], 0 when there is none. This app only ever writes an Int, so any
     * other type is from a build it does not know and counts as newer: read-only, never overwritten.
     */
    internal fun storedVersion(prefs: SharedPreferences, key: String): Int = try {
        prefs.getInt(key, 0)
    } catch (_: ClassCastException) {
        Int.MAX_VALUE
    }

    /**
     * Evaluates and applies deterministic schema migrations on [prefs].
     *
     * - Future schema versions (> current) are never modified or downgraded.
     * - Current versions return [Outcome.AlreadyCurrent] with no writes.
     * - Version 0 (unversioned legacy configs) migrates cleanly to version 1.
     */
    fun migrate(
        prefs: SharedPreferences,
        targetStorageVersion: Int = CURRENT_STORAGE_SCHEMA_VERSION,
        targetSettingsVersion: Int = CURRENT_SETTINGS_SCHEMA_VERSION
    ): Outcome {
        val currentStorage = storedVersion(prefs, KEY_STORAGE_SCHEMA_VERSION)
        val currentSettings = storedVersion(prefs, KEY_SETTINGS_SCHEMA_VERSION)

        if (currentStorage > targetStorageVersion || currentSettings > targetSettingsVersion) {
            return Outcome.UnsupportedNewerSchema(
                foundStorageVersion = currentStorage,
                supportedStorageVersion = targetStorageVersion,
                foundSettingsVersion = currentSettings,
                supportedSettingsVersion = targetSettingsVersion
            )
        }

        if (currentStorage == targetStorageVersion && currentSettings == targetSettingsVersion) {
            return Outcome.AlreadyCurrent(
                storageVersion = currentStorage,
                settingsVersion = currentSettings
            )
        }

        val editor = prefs.edit()

        if (currentSettings < 1) {
            // v0 -> v1: scrub retired Assistant keys, resolve renamed battle auto-open key,
            // and clamp any out-of-range fast-forward speed multiplier.
            if (prefs.contains(LEGACY_KEY_GEMINI_API_KEY)) {
                editor.remove(LEGACY_KEY_GEMINI_API_KEY)
            }
            if (prefs.contains(LEGACY_KEY_GEMINI_MODEL)) {
                editor.remove(LEGACY_KEY_GEMINI_MODEL)
            }
            if (prefs.contains(LEGACY_KEY_BATTLE_AUTO_OPEN)) {
                if (!prefs.contains(KEY_BATTLE_AUTO_OPEN)) {
                    val resolved = BattleAutoOpenPreference.resolve(
                        hasCurrentValue = false,
                        currentValue = true,
                        hasLegacyValue = true,
                        legacyValue = prefs.safeBoolean(LEGACY_KEY_BATTLE_AUTO_OPEN, true)
                    )
                    editor.putBoolean(KEY_BATTLE_AUTO_OPEN, resolved)
                }
                editor.remove(LEGACY_KEY_BATTLE_AUTO_OPEN)
            }
            if (prefs.contains(KEY_FAST_FORWARD)) {
                val speed = prefs.safeInt(KEY_FAST_FORWARD, SettingsManager.MIN_SPEED)
                val clamped = speed.coerceIn(SettingsManager.MIN_SPEED, SettingsManager.MAX_SPEED)
                if (clamped != speed) {
                    editor.putInt(KEY_FAST_FORWARD, clamped)
                }
            }
        }

        editor.putInt(KEY_STORAGE_SCHEMA_VERSION, targetStorageVersion)
        editor.putInt(KEY_SETTINGS_SCHEMA_VERSION, targetSettingsVersion)
        editor.apply()

        return Outcome.Migrated(
            previousStorageVersion = currentStorage,
            currentStorageVersion = targetStorageVersion,
            previousSettingsVersion = currentSettings,
            currentSettingsVersion = targetSettingsVersion
        )
    }
}
