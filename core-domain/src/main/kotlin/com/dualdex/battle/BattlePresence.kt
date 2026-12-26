package com.dualdex.battle

/** Presence answers whether a plausible live battle participant is observed; it is not a menu state. */
enum class BattlePresence {
    NOT_OBSERVED,
    OBSERVED,
    UNKNOWN;

    companion object {
        fun fromNativeCode(code: Int): BattlePresence = when (code) {
            0 -> NOT_OBSERVED
            1 -> OBSERVED
            else -> UNKNOWN
        }
    }
}
