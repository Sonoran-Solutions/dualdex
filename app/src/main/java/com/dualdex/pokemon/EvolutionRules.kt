package com.dualdex.pokemon

/** The action that triggers an evolution. */
enum class EvolutionMethod {
    /** Any level-up at or above [EvolutionRule.level] (0 = any level-up). */
    LEVEL_UP,
    /** Using [EvolutionRule.itemId] on the Pokémon. */
    USE_ITEM,
    TRADE,
    /** Any other trigger; described by an [EvolutionCondition.Circumstance]. */
    OTHER
}

/** An extra requirement on top of the [EvolutionMethod]. Every condition of a rule must hold. */
sealed class EvolutionCondition {
    data class MinFriendship(val value: Int) : EvolutionCondition()
    data class KnowsMove(val moveId: Int) : EvolutionCondition()
    data class HoldsItem(val itemId: Int) : EvolutionCondition()
    data class Gender(val female: Boolean) : EvolutionCondition()

    /** [sign] is the required sign of (Attack - Defense): -1, 0 or 1. */
    data class AttackVsDefense(val sign: Int) : EvolutionCondition()

    /** `(pid >> 16) % 10` must be in [min]..[max]. */
    data class UpperPidMod10(val min: Int, val max: Int) : EvolutionCondition()

    /** `pid % 100` must be in [min]..[max]. */
    data class PidMod100(val min: Int, val max: Int) : EvolutionCondition()

    /** Toxtricity's split of the 25 displayed natures. */
    data class AmpedNature(val amped: Boolean) : EvolutionCondition()

    /**
     * A situation DualDex does not read, phrased to follow "Level up …" ("at night", "in Ice Path").
     * [routine] marks situations that come round by themselves (time of day, being outside a region),
     * which are shown as a reminder and do not hold back readiness.
     */
    data class Circumstance(val text: String, val routine: Boolean = false) : EvolutionCondition()
}

/** One evolution declared by a pack's source tables. Species, item and move IDs are the pack's own ROM IDs. */
data class EvolutionRule(
    val method: EvolutionMethod,
    val targetSpeciesId: Int,
    val level: Int = 0,
    val itemId: Int = 0,
    val conditions: List<EvolutionCondition> = emptyList(),
    /** True when the build lets this species evolve while holding an Everstone. */
    val ignoresEverstone: Boolean = false,
    /** True when the rule reads the time of day, so it never fires in a game without a clock. */
    val requiresClock: Boolean = false,
    /** Why no game using the pack can ever trigger the rule, e.g. a bug in the build. Null when it can fire. */
    val unavailableReason: String? = null,
    /** Extra caveat, e.g. a restriction that applies to only some games sharing the pack. */
    val note: String? = null
)
