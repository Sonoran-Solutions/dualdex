package com.dualdex.companion.ui

/**
 * Colour-blind-safe badge contract: every state that the UI also colours has a symbol and a word
 * of its own, so no two states differ by hue alone.
 */
object SemanticBadges {
    data class Badge(val symbol: String, val label: String) {
        val text: String get() = "$symbol $label"
    }

    enum class HpSeverity(val symbol: String, val label: String) {
        HEALTHY("●", "Healthy"), CAUTION("▲", "Caution"), CRITICAL("!", "Critical"),
        FAINTED("✕", "Fainted"), UNKNOWN("?", "HP unknown")
    }

    /** Same bands as [DualDexComponents.hpColor]. */
    fun hpSeverity(current: Int, maximum: Int): HpSeverity = when {
        maximum <= 0 -> HpSeverity.UNKNOWN
        current <= 0 -> HpSeverity.FAINTED
        current > maximum * 0.5f -> HpSeverity.HEALTHY
        current > maximum * 0.2f -> HpSeverity.CAUTION
        else -> HpSeverity.CRITICAL
    }

    /** "84/120", or "▲ 40/120" once the bar changes colour. */
    fun hpText(current: Int, maximum: Int, severity: HpSeverity = hpSeverity(current, maximum)): String {
        val value = "$current/$maximum"
        return if (severity == HpSeverity.HEALTHY || severity == HpSeverity.UNKNOWN) value
        else "${severity.symbol} $value"
    }

    /** Defensive multiplier of an incoming type. */
    fun effectiveness(multiplier: Double): Badge = when {
        multiplier <= 0.0 -> Badge("0×", "Immune")
        multiplier < 0.5 -> Badge("¼×", "Resist")
        multiplier < 1.0 -> Badge("½×", "Resist")
        multiplier == 1.0 -> Badge("1×", "Neutral")
        multiplier < 4.0 -> Badge("2×", "Weak")
        else -> Badge("4×", "Weak")
    }

    enum class Trust(val symbol: String, val label: String) {
        VERIFIED("✓", "VERIFIED"), UNVERIFIED("?", "UNVERIFIED"), ESTIMATE("≈", "ESTIMATE");

        val text: String get() = "$symbol $label"
    }
}
