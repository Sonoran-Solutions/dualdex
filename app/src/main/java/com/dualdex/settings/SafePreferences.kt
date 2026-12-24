package com.dualdex.settings

import android.content.SharedPreferences

/*
 * [SharedPreferences] throws ClassCastException when a key holds another type than the one asked for,
 * as after a restore or a build that stored it differently. These reads return the default instead,
 * so one bad value cannot stop the app from starting. The next write replaces it.
 */

private inline fun <T> readOr(default: T, read: () -> T): T = try {
    read()
} catch (_: ClassCastException) {
    default
}

internal fun SharedPreferences.safeString(key: String, default: String? = null): String? =
    readOr(default) { getString(key, default) }

internal fun SharedPreferences.safeStringSet(key: String): Set<String> =
    readOr(emptySet()) { getStringSet(key, emptySet()).orEmpty().onEach { it.length } }

internal fun SharedPreferences.safeBoolean(key: String, default: Boolean): Boolean =
    readOr(default) { getBoolean(key, default) }

internal fun SharedPreferences.safeInt(key: String, default: Int): Int = readOr(default) { getInt(key, default) }

internal fun SharedPreferences.safeFloat(key: String, default: Float): Float = readOr(default) { getFloat(key, default) }
