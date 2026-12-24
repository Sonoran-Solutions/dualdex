package com.dualdex.champions

/** Everything that changes a Speed stat in battle. */
data class SpeedModifiers(
    val stage: Int = 0,
    val tailwind: Boolean = false,
    val choiceScarf: Boolean = false,
    /** Protosynthesis / Quark Drive active with Speed as the boosted stat. */
    val paradoxSpeedBoost: Boolean = false,
    val paralyzed: Boolean = false
) {
    init {
        require(stage in -6..6) { "Speed stage must be in -6..6, got $stage" }
    }
}

data class SpeedEntry(
    val name: String,
    /** The unmodified Speed stat, e.g. from [ChampionsSpSpread.stats]. */
    val speed: Int,
    val modifiers: SpeedModifiers = SpeedModifiers(),
    /** Priority of the move being used. Trick Room never reorders priority brackets. */
    val priority: Int = 0
) {
    init {
        require(speed in 1..ChampionsSpeedLadder.MAX_SPEED) { "Speed must be in 1..${ChampionsSpeedLadder.MAX_SPEED}, got $speed" }
        require(priority in -7..5) { "Move priority must be in -7..5, got $priority" }
    }

    val effectiveSpeed: Int get() = ChampionsSpeedLadder.effectiveSpeed(speed, modifiers)
}

/** All entries that act at the same moment. More than one entry is an exact speed tie. */
data class SpeedTier(val priority: Int, val entries: List<SpeedEntry>) {
    val isTie: Boolean get() = entries.size > 1
}

/** Exact effective Speed and turn order, using the main-series rounding. */
object ChampionsSpeedLadder {
    const val MAX_SPEED = 10000

    /** Lowest Speed that wraps around in Trick Room and acts first; see [trickRoomValue]. */
    const val TRICK_ROOM_WRAP_SPEED = 1809

    private const val ONE = 4096
    private const val ONE_AND_A_HALF = 6144
    private const val DOUBLE = 8192

    /** Stage, then the chained x2 / x1.5 modifiers (half rounds down), then paralysis (floor), then the cap. */
    fun effectiveSpeed(speed: Int, modifiers: SpeedModifiers): Int {
        val stage = modifiers.stage
        val staged = if (stage >= 0) speed * (2 + stage) / 2 else speed * 2 / (2 - stage)
        val chained = listOfNotNull(
            DOUBLE.takeIf { modifiers.tailwind },
            ONE_AND_A_HALF.takeIf { modifiers.paradoxSpeedBoost },
            ONE_AND_A_HALF.takeIf { modifiers.choiceScarf }
        ).fold(ONE) { acc, modifier -> (acc * modifier + ONE / 2) / ONE }
        var result = ((staged.toLong() * chained + ONE / 2 - 1) / ONE).toInt()
        if (modifiers.paralyzed) result /= 2
        return result.coerceAtMost(MAX_SPEED)
    }

    /**
     * The value the games compare under Trick Room: `10000 - speed`, kept to 13 bits. Up to 1808
     * the result is `1808 - speed`, so slower is better. At [TRICK_ROOM_WRAP_SPEED] it jumps to
     * 8191, ahead of everything below it, and falls again from there.
     */
    fun trickRoomValue(effectiveSpeed: Int): Int = (MAX_SPEED - effectiveSpeed) and 0x1FFF

    private fun orderValue(entry: SpeedEntry, trickRoom: Boolean): Int =
        entry.effectiveSpeed.let { if (trickRoom) trickRoomValue(it) else it }

    /** Positive when [a] acts before [b], negative when after, 0 on a speed tie. */
    fun compare(a: SpeedEntry, b: SpeedEntry, trickRoom: Boolean): Int =
        if (a.priority != b.priority) a.priority.compareTo(b.priority)
        else orderValue(a, trickRoom).compareTo(orderValue(b, trickRoom))

    /** First to act first. Tied entries share a tier and keep their input order. */
    fun ladder(entries: List<SpeedEntry>, trickRoom: Boolean = false): List<SpeedTier> =
        entries.groupBy { it.priority to orderValue(it, trickRoom) }
            .toSortedMap(compareByDescending<Pair<Int, Int>> { it.first }.thenByDescending { it.second })
            .map { (key, tied) -> SpeedTier(key.first, tied) }
}
