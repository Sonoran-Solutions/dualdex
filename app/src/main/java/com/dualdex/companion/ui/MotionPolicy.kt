package com.dualdex.companion.ui

import android.content.Context
import android.provider.Settings
import com.dualdex.settings.SettingsManager

/** One answer to "may this decorative motion play?" for every animated companion surface. */
object MotionPolicy {
    /** Android's "Remove animations" sets the animator scale to 0; either opt-out wins. */
    fun shouldAnimate(animatorDurationScale: Float, reduceMotionPreference: Boolean): Boolean =
        !reduceMotionPreference && animatorDurationScale > 0f

    fun shouldAnimate(context: Context): Boolean = shouldAnimate(
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f),
        SettingsManager(context).isReduceMotionEnabled
    )
}
