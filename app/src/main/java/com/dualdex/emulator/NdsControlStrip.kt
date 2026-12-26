package com.dualdex.emulator

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** The on-screen DS controls: swap the screens in one tap, hold to blow into the microphone, and a menu. */
@SuppressLint("ViewConstructor")
class NdsControlStrip(
    context: Context,
    private val onSwap: () -> Unit,
    private val onMic: (active: Boolean) -> Unit,
    private val onMenu: () -> Unit
) : LinearLayout(context) {

    private val endBlow = Runnable { releaseMic() }
    private var blowing = false

    init {
        orientation = HORIZONTAL
        addView(pill("⇅", "Swap DS screens").apply { setOnClickListener { onSwap() } })
        addView(micPill())
        addView(pill("DS", "DS screen layout and lid").apply { setOnClickListener { onMenu() } })
    }

    /** Stops blowing: on release, and when the game loses its input while the button is held. */
    fun releaseMic() {
        removeCallbacks(endBlow)
        if (!blowing) return
        blowing = false
        onMic(false)
    }

    private fun blow() {
        removeCallbacks(endBlow)
        if (blowing) return
        blowing = true
        onMic(true)
    }

    // The touch listener owns fingers; a click only arrives from an accessibility service or a key,
    // neither of which can hold the button.
    @SuppressLint("ClickableViewAccessibility")
    private fun micPill() = pill("🎤", "Blow into the DS microphone").apply {
        setOnClickListener {
            blow()
            this@NdsControlStrip.postDelayed(endBlow, CLICK_BLOW_MS)
        }
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> blow()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> releaseMic()
            }
            true
        }
    }

    override fun onDetachedFromWindow() {
        releaseMic()
        super.onDetachedFromWindow()
    }

    private fun pill(label: String, description: String) = TextView(context).apply {
        val target = dp(TARGET_DP)
        val margin = dp(MARGIN_DP)
        text = label
        contentDescription = description
        gravity = Gravity.CENTER
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        alpha = 0.7f
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#B3121624"))
            cornerRadius = target / 2f
            setStroke(dp(1), Color.parseColor("#806366F1"))
        }
        layoutParams = LayoutParams(target, target).apply { setMargins(margin, margin, margin, margin) }
    }

    private fun dp(value: Int) = px(value, resources.displayMetrics.density)

    companion object {
        private const val CLICK_BLOW_MS = 1000L
        private const val PILLS = 3
        private const val TARGET_DP = 48
        private const val MARGIN_DP = 4

        private fun px(dp: Int, density: Float) = (dp * density).roundToInt()

        /** Width and height of the whole strip, known before it is measured. */
        fun preferredSizePx(density: Float): Pair<Int, Int> {
            val pill = px(TARGET_DP, density) + 2 * px(MARGIN_DP, density)
            return PILLS * pill to pill
        }
    }
}
