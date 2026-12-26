package com.dualdex.settings

import android.content.SharedPreferences
import com.dualdex.emulator.RomDurableResumeTest.FakeSharedPreferences

/** Like the real implementation, throws [ClassCastException] when a value has another type than asked for. */
@Suppress("UNCHECKED_CAST")
class StrictSharedPreferences(
    private val stored: FakeSharedPreferences = FakeSharedPreferences()
) : SharedPreferences by stored {
    private inline fun <reified T> typed(key: String?): T? = stored.all[key]?.let { it as T }

    override fun getString(key: String?, defValue: String?): String? = typed<String>(key) ?: defValue
    override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? =
        typed<Set<*>>(key) as Set<String>? ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = typed<Int>(key) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = typed<Long>(key) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = typed<Float>(key) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = typed<Boolean>(key) ?: defValue
}
