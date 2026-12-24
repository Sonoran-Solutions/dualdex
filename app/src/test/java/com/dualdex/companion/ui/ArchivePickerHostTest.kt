package com.dualdex.companion.ui

import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ArchivePickerHostTest {
    private class Registry : ActivityResultRegistry() {
        val launched = mutableListOf<Any?>()
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            launched += input
        }
    }

    @Test
    fun aSecondDisplayUsesTheRegistryItsActivitySupplied() {
        val activity = Registry()
        assertSame(activity, ArchivePickerHost.select(null, activity)!!.registry)
        assertSame(activity, ArchivePickerHost.select(activity, activity)!!.registry)
        assertNull("no pickers without an activity", ArchivePickerHost.select(null, null))
    }

    @Test
    fun screensOnBothDisplaysDoNotShareKeys() {
        val activity = Registry()
        val local = ArchivePickerHost.select(activity, activity)!!
        val secondary = ArchivePickerHost.select(null, activity)!!
        assertNotEquals(local.keyPrefix, secondary.keyPrefix)
        assertEquals("stable, so a result survives a recreated activity", "save_archive", local.keyPrefix)
    }
}
