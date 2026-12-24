package com.dualdex.emulator

import com.dualdex.adaptive.RectPx
import com.dualdex.emulator.InputManager.Companion.BTN_A
import com.dualdex.emulator.InputManager.Companion.BTN_B
import com.dualdex.emulator.InputManager.Companion.BTN_L
import com.dualdex.emulator.InputManager.Companion.BTN_L2
import com.dualdex.emulator.InputManager.Companion.BTN_R
import com.dualdex.emulator.InputManager.Companion.BTN_R2
import com.dualdex.emulator.InputManager.Companion.BTN_SELECT
import com.dualdex.emulator.InputManager.Companion.BTN_START
import com.dualdex.emulator.InputManager.Companion.BTN_X
import com.dualdex.emulator.InputManager.Companion.BTN_Y
import kotlin.math.max
import kotlin.math.roundToInt

/** The button set drawn for each console family. The D-pad (or stick) is always present. */
enum class TouchConsoleProfile(val label: String, val buttonBits: Int) {
    GBA("GBA", BTN_A or BTN_B or BTN_L or BTN_R or BTN_START or BTN_SELECT),
    GB_GBC("GB / GBC", BTN_A or BTN_B or BTN_START or BTN_SELECT),

    /**
     * MIC and SWAP are ordinary held buttons on L2/R2, where libretro DS cores conventionally map
     * them. DualDex bundles no DS core yet, so this profile is layout-ready but not reachable in play.
     */
    NDS(
        "Nintendo DS",
        BTN_A or BTN_B or BTN_X or BTN_Y or BTN_L or BTN_R or BTN_START or BTN_SELECT or BTN_L2 or BTN_R2
    );

    fun has(bit: Int) = buttonBits and bit != 0

    /** The part of a DS composite frame that takes stylus input; null when there is none. */
    fun touchScreenRect(video: RectPx?): FloatRect? {
        if (this != NDS || video == null || video.isEmpty) return null
        val l = video.left.toFloat()
        val t = video.top.toFloat()
        val r = video.right.toFloat()
        val b = video.bottom.toFloat()
        return when {
            video.height > video.width -> FloatRect(l, (t + b) / 2f, r, b)
            video.width >= 2 * video.height -> FloatRect((l + r) / 2f, t, r, b)
            else -> null
        }
    }

    companion object {
        /**
         * The console family of the running core, from its native frame size. The host disables
         * mGBA's Super Game Boy border, so Game Boy frames are always 160 x 144.
         */
        fun fromFrame(width: Int, height: Int): TouchConsoleProfile = when {
            width == 160 && height == 144 -> GB_GBC
            (width == 256 && (height == 192 || height == 384)) || (width == 512 && height == 192) -> NDS
            else -> GBA
        }
    }
}

/** One independently placeable control. The face buttons move together as a cluster. */
enum class TouchControlId(val label: String, val bits: Int = 0, val utility: TouchUtilityAction? = null) {
    DPAD("D-Pad"),
    FACE("Face buttons", bits = BTN_A or BTN_B or BTN_X or BTN_Y),
    L("L", bits = BTN_L),
    R("R", bits = BTN_R),
    SELECT("Select", bits = BTN_SELECT),
    START("Start", bits = BTN_START),
    MIC("Mic", bits = BTN_L2),
    SWAP("Swap screens", bits = BTN_R2),
    COMPANION("Companion pill", utility = TouchUtilityAction.COMPANION),
    FAST_FORWARD("Fast-forward pill", utility = TouchUtilityAction.FAST_FORWARD),
    REWIND("Rewind pill", utility = TouchUtilityAction.REWIND),
    PAUSE_SAVE("Save menu pill", utility = TouchUtilityAction.PAUSE_SAVE);

    companion object {
        private val ALL = values()
        fun forBit(bit: Int): TouchControlId = ALL.first { it.bits and bit != 0 }
        fun forUtility(action: TouchUtilityAction): TouchControlId = ALL.first { it.utility == action }
    }
}

enum class TouchVisualSkin(val label: String) {
    CLASSIC_RETRO("Classic"),
    MODERN_TRANSLUCENT("Modern"),
    HIGH_CONTRAST("Contrast"),
    MINIMAL_OUTLINE("Outline")
}

/** ARGB colours and stroke widths for one control. */
data class TouchSkinStyle(
    val fill: Int,
    val pressedFill: Int,
    val activeFill: Int,
    val rim: Int,
    val pressedRim: Int,
    val ring: Int,
    val text: Int,
    val pressedText: Int,
    val rimDp: Float = 1.5f,
    val pressedRimDp: Float = 2f
)

/** Pure ARGB maths rather than `android.graphics.Color`, so skins are testable on the JVM. */
object TouchSkins {
    // DualDexTheme's dark accent and lead accent.
    private const val ACCENT = 0x5B9CFF
    private const val YELLOW = 0xFFD447
    private const val WHITE = 0xFFFFFF
    private const val INK = 0x10141C

    /** High contrast stays legible whatever the opacity slider says. */
    const val HIGH_CONTRAST_MIN_ALPHA = 0.75f

    fun argb(alpha: Float, rgb: Int): Int = ((alpha.coerceIn(0f, 1f) * 255).roundToInt() shl 24) or (rgb and WHITE)

    fun style(skin: TouchVisualSkin, console: TouchConsoleProfile, id: TouchControlId, opacity: Float): TouchSkinStyle {
        val o = opacity
        return when (skin) {
            TouchVisualSkin.MODERN_TRANSLUCENT -> TouchSkinStyle(
                fill = argb(o * 0.5f, WHITE),
                pressedFill = argb(o * 1.2f, WHITE),
                activeFill = argb(o * 1.1f, ACCENT),
                rim = argb(o, WHITE),
                pressedRim = argb(o + 0.35f, ACCENT),
                ring = argb(o + 0.2f, ACCENT),
                text = argb(o * 1.2f, WHITE),
                pressedText = argb(o + 0.35f, INK)
            )
            TouchVisualSkin.CLASSIC_RETRO -> TouchSkinStyle(
                fill = argb(o * 1.3f, retroBody(console, id)),
                pressedFill = argb(o + 0.35f, WHITE),
                activeFill = argb(o + 0.35f, ACCENT),
                rim = argb(o + 0.2f, INK),
                pressedRim = argb(o + 0.35f, ACCENT),
                ring = argb(o + 0.2f, ACCENT),
                text = argb(o + 0.35f, WHITE),
                pressedText = argb(o + 0.35f, INK),
                rimDp = 2f
            )
            TouchVisualSkin.HIGH_CONTRAST -> {
                val a = max(o, HIGH_CONTRAST_MIN_ALPHA)
                TouchSkinStyle(
                    fill = argb(a, 0x000000),
                    pressedFill = argb(1f, YELLOW),
                    activeFill = argb(a, 0x0B3B8C),
                    rim = argb(1f, WHITE),
                    pressedRim = argb(1f, WHITE),
                    ring = argb(1f, YELLOW),
                    text = argb(1f, WHITE),
                    pressedText = argb(1f, 0x000000),
                    rimDp = 2.5f,
                    pressedRimDp = 3f
                )
            }
            TouchVisualSkin.MINIMAL_OUTLINE -> TouchSkinStyle(
                fill = 0,
                pressedFill = argb(o * 0.6f, ACCENT),
                activeFill = argb(o * 0.4f, ACCENT),
                rim = argb(o + 0.15f, WHITE),
                pressedRim = argb(o + 0.35f, ACCENT),
                ring = argb(o + 0.2f, ACCENT),
                text = argb(o + 0.15f, WHITE),
                pressedText = argb(o + 0.35f, WHITE)
            )
        }
    }

    private fun retroBody(console: TouchConsoleProfile, id: TouchControlId): Int = when (console) {
        TouchConsoleProfile.GB_GBC -> when (id) {
            TouchControlId.FACE -> 0x9B2257 // DMG magenta
            TouchControlId.DPAD -> 0x2B2B33
            else -> 0x6E6E78
        }
        TouchConsoleProfile.GBA -> when (id) {
            TouchControlId.FACE, TouchControlId.DPAD -> 0x7C7F92
            else -> 0x4B4391 // indigo shell
        }
        TouchConsoleProfile.NDS -> when (id) {
            TouchControlId.FACE, TouchControlId.DPAD -> 0x3A3D45
            else -> 0x5D616B
        }
    }
}
