package com.dualdex.champions

import com.dualdex.calculator.StatBlock
import com.dualdex.pokemon.NatureInfo
import com.dualdex.pokemon.NatureTable
import com.dualdex.pokemon.StatType

/** The six stats, in Showdown order. [key] is the calculator JSON key, [label] the Showdown label. */
enum class BattleStat(val key: String, val label: String, private val natureStat: StatType?) {
    HP("hp", "HP", null),
    ATK("atk", "Atk", StatType.ATTACK),
    DEF("def", "Def", StatType.DEFENSE),
    SPA("spa", "SpA", StatType.SP_ATTACK),
    SPD("spd", "SpD", StatType.SP_DEFENSE),
    SPE("spe", "Spe", StatType.SPEED);

    fun of(block: StatBlock): Int = when (this) {
        HP -> block.hp
        ATK -> block.atk
        DEF -> block.def
        SPA -> block.spa
        SPD -> block.spd
        SPE -> block.spe
    }

    /** Nature multiplier in percent: 110, 100 or 90. Integer so that `floor` is exact. */
    fun naturePercent(nature: NatureInfo): Int = when {
        natureStat == null || nature.isNeutral -> 100
        natureStat == nature.increasedStat -> 110
        natureStat == nature.decreasedStat -> 90
        else -> 100
    }

    companion object {
        fun fromLabel(label: String): BattleStat? = values().firstOrNull { it.label.equals(label, ignoreCase = true) }

        fun block(value: (BattleStat) -> Int): StatBlock =
            StatBlock(value(HP), value(ATK), value(DEF), value(SPA), value(SPD), value(SPE))

        fun total(block: StatBlock): Int = values().sumOf { it.of(block) }

        /** Exact lookup; unlike [NatureTable.getByName] an unknown name is not silently Hardy. */
        fun natureOrNull(name: String): NatureInfo? =
            NatureTable.getAll().firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
    }
}
