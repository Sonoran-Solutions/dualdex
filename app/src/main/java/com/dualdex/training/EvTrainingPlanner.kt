package com.dualdex.training

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.NatureInfo
import com.dualdex.pokemon.NatureTable
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.StatType
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack

/** The six EV-trainable stats in display order, with the items that raise or lower each one's EVs. */
enum class TrainingStat(
    val label: String,
    /** The stat a nature modifies, or null for HP. */
    val natureStat: StatType?,
    val reducingBerry: String,
    val powerItem: String
) {
    HP("HP", null, "Pomeg Berry", "Power Weight"),
    ATTACK("Atk", StatType.ATTACK, "Kelpsy Berry", "Power Bracer"),
    DEFENSE("Def", StatType.DEFENSE, "Qualot Berry", "Power Belt"),
    SP_ATTACK("SpA", StatType.SP_ATTACK, "Hondew Berry", "Power Lens"),
    SP_DEFENSE("SpD", StatType.SP_DEFENSE, "Grepa Berry", "Power Band"),
    SPEED("Spe", StatType.SPEED, "Tamato Berry", "Power Anklet");

    fun ev(mon: ParsedPokemon): Int = when (this) {
        HP -> mon.hpEv
        ATTACK -> mon.attackEv
        DEFENSE -> mon.defenseEv
        SP_ATTACK -> mon.spAttackEv
        SP_DEFENSE -> mon.spDefenseEv
        SPEED -> mon.speedEv
    }

    fun iv(mon: ParsedPokemon): Int = when (this) {
        HP -> mon.hpIv
        ATTACK -> mon.attackIv
        DEFENSE -> mon.defenseIv
        SP_ATTACK -> mon.spAttackIv
        SP_DEFENSE -> mon.spDefenseIv
        SPEED -> mon.speedIv
    }

    fun live(mon: ParsedPokemon): Int = when (this) {
        HP -> mon.maxHp
        ATTACK -> mon.attack
        DEFENSE -> mon.defense
        SP_ATTACK -> mon.spAttack
        SP_DEFENSE -> mon.spDefense
        SPEED -> mon.speed
    }

    fun base(species: SpeciesInfo): Int = when (this) {
        HP -> species.baseHP
        ATTACK -> species.baseAtk
        DEFENSE -> species.baseDef
        SP_ATTACK -> species.baseSpA
        SP_DEFENSE -> species.baseSpD
        SPEED -> species.baseSpe
    }
}

enum class EvCapRuleset(val perStatMax: Int) {
    GEN_3_TO_5(255),
    GEN_6_PLUS(252);

    companion object {
        const val TOTAL_MAX = 510

        /** EVs count in steps of 4, so 253-255 never add anything over 252. */
        const val EFFECTIVE_STAT_MAX = 252
    }
}

/** How one EV-reducing berry changes a stat's EVs. */
enum class BerryRuleset {
    /** Gen III (Emerald), Gen V and later: lowers the stat by 10, not below 0. */
    MINUS_TEN,

    /** Gen IV: as [MINUS_TEN], but anything still above 100 drops straight to 100. */
    GEN_4_DROP_TO_100;

    fun afterOne(ev: Int): Int {
        val lowered = (ev - 10).coerceAtLeast(0)
        return if (this == GEN_4_DROP_TO_100) lowered.coerceAtMost(100) else lowered
    }
}

/** The held item used while EV training. A Pokémon holds one item, so these never combine. */
enum class TrainingItem(val evBonus: Int, val multiplier: Int) {
    NONE(0, 1),
    MACHO_BRACE(0, 2),
    /** Power Weight/Bracer/Belt/Lens/Band/Anklet, Gen IV-VI. */
    POWER_ITEM_GEN_4_TO_6(4, 1),
    /** The same items from Gen VII on. */
    POWER_ITEM_GEN_7_PLUS(8, 1)
}

/** EV rules of the running game. */
data class TrainingRules(val evCap: EvCapRuleset, val berries: BerryRuleset, val bestItem: TrainingItem) {
    companion object {
        fun forPack(pack: GameDataPack): TrainingRules = when {
            // Pinned H&S config: P_EV_CAP, I_POWER_ITEM_BOOST and I_BERRY_EV_JUMP are all GEN_LATEST.
            pack === HeartAndSoul205DataPack ->
                TrainingRules(EvCapRuleset.GEN_6_PLUS, BerryRuleset.MINUS_TEN, TrainingItem.POWER_ITEM_GEN_7_PLUS)
            pack.generation <= 3 ->
                TrainingRules(EvCapRuleset.GEN_3_TO_5, BerryRuleset.MINUS_TEN, TrainingItem.MACHO_BRACE)
            else -> TrainingRules(
                evCap = if (pack.generation <= 5) EvCapRuleset.GEN_3_TO_5 else EvCapRuleset.GEN_6_PLUS,
                berries = if (pack.generation == 4) BerryRuleset.GEN_4_DROP_TO_100 else BerryRuleset.MINUS_TEN,
                bestItem = if (pack.generation <= 6) TrainingItem.POWER_ITEM_GEN_4_TO_6 else TrainingItem.POWER_ITEM_GEN_7_PLUS
            )
        }
    }
}

/** A target spread. Construction fails unless each stat is 0..252 and the total is at most 510. */
data class EvSpread(
    val hp: Int = 0,
    val attack: Int = 0,
    val defense: Int = 0,
    val spAttack: Int = 0,
    val spDefense: Int = 0,
    val speed: Int = 0
) {
    init {
        for (stat in TrainingStat.entries) {
            require(this[stat] in 0..EvCapRuleset.EFFECTIVE_STAT_MAX) { "${stat.label} EVs must be 0..252, was ${this[stat]}" }
        }
        require(total <= EvCapRuleset.TOTAL_MAX) { "A spread holds at most 510 EVs, was $total" }
    }

    val total: Int get() = hp + attack + defense + spAttack + spDefense + speed

    operator fun get(stat: TrainingStat): Int = when (stat) {
        TrainingStat.HP -> hp
        TrainingStat.ATTACK -> attack
        TrainingStat.DEFENSE -> defense
        TrainingStat.SP_ATTACK -> spAttack
        TrainingStat.SP_DEFENSE -> spDefense
        TrainingStat.SPEED -> speed
    }
}

enum class EvPreset(val title: String, val spread: EvSpread) {
    PHYSICAL_SWEEPER("Physical Sweeper", EvSpread(attack = 252, speed = 252, hp = 4)),
    SPECIAL_SWEEPER("Special Sweeper", EvSpread(spAttack = 252, speed = 252, hp = 4)),
    BULKY_PHYSICAL("Bulky Physical", EvSpread(hp = 252, attack = 252, defense = 4)),
    BULKY_SPECIAL("Bulky Special", EvSpread(hp = 252, spAttack = 252, spDefense = 4)),
    MIXED_WALL("Mixed Wall", EvSpread(hp = 252, defense = 128, spDefense = 128))
}

/** One stat's fixed inputs, able to project its value for any EV count and level. */
data class StatInputs(
    val stat: TrainingStat,
    val base: Int,
    val iv: Int,
    val natureNum: Int,
    val isShedinja: Boolean = false
) {
    fun at(ev: Int, level: Int): Int =
        if (stat == TrainingStat.HP) EvTrainingPlanner.hp(base, iv, ev, level, isShedinja)
        else EvTrainingPlanner.nonHp(base, iv, ev, level, natureNum)
}

data class EvLevelProjection(
    val level: Int,
    val value: Int,
    /** EVs that could be removed without lowering [value] at [level]. */
    val wastedEvs: Int,
    /** EVs still needed for the next point at [level], or null when 252 EVs cannot reach one. */
    val evsToNextPoint: Int?
)

/** Everything about one stat that depends on its base stat. */
data class StatProjection(
    val inputs: StatInputs,
    val current: EvLevelProjection,
    val atLevel50: EvLevelProjection,
    val atLevel100: EvLevelProjection
)

data class StatTraining(
    val stat: TrainingStat,
    val ev: Int,
    /** Null when the active pack has no verified base stats for the species. */
    val projection: StatProjection?
) {
    /** EVs past the last multiple of 4. They never count, at any level and whatever the base stat. */
    val uncountedEvs: Int get() = ev % 4
}

data class EvTrainingReport(
    val level: Int,
    val rules: TrainingRules,
    val stats: List<StatTraining>,
    /**
     * False when the game's own current stats differ from the formula. Gen III only recalculates
     * stats on level-up or PC withdrawal, so freshly earned EVs cause this too. Null without projections.
     */
    val matchesLiveStats: Boolean?
) {
    val totalEvsUsed: Int = stats.sumOf { it.ev }
    val remainingTotalEvs: Int = EvCapRuleset.TOTAL_MAX - totalEvsUsed
    val hasProjections: Boolean get() = stats.all { it.projection != null }

    operator fun get(stat: TrainingStat): StatTraining = stats.first { it.stat == stat }
}

sealed class EvTrainingResult {
    data class Ready(val report: EvTrainingReport) : EvTrainingResult()
    data class Unavailable(val reason: String) : EvTrainingResult()
}

/** Change in the stat's value once the target is reached. */
data class StatGain(val atCurrentLevel: Int, val atLevel50: Int, val atLevel100: Int)

data class StatSpreadDelta(
    val stat: TrainingStat,
    val currentEv: Int,
    val targetEv: Int,
    /** Fewest [TrainingStat.reducingBerry] that bring the stat to or below the target. */
    val berries: Int,
    /** EVs left after eating [berries]; below [targetEv] when the last berry overshoots. */
    val postBerryEv: Int,
    /** Null when the active pack has no verified base stats for the species. */
    val gain: StatGain?
) {
    /** EVs the berries really remove, including any overshoot. */
    val berryReduction: Int get() = currentEv - postBerryEv

    /** EVs to earn after the berries, including any overshoot to win back. */
    val evsNeeded: Int get() = targetEv - postBerryEv
}

data class SpreadPlan(val target: EvSpread, val deltas: List<StatSpreadDelta>) {
    val totalEvsNeeded: Int get() = deltas.sumOf { it.evsNeeded }
    val totalBerryReduction: Int get() = deltas.sumOf { it.berryReduction }

    operator fun get(stat: TrainingStat): StatSpreadDelta = deltas.first { it.stat == stat }
}

/** Exact EV arithmetic. Invalid arguments throw [IllegalArgumentException]; nothing is clamped into range. */
object EvTrainingPlanner {

    fun natureNum(nature: NatureInfo, stat: StatType?): Int = when {
        stat == null || nature.isNeutral -> 10
        stat == nature.increasedStat -> 11
        stat == nature.decreasedStat -> 9
        else -> 10
    }

    fun hp(base: Int, iv: Int, ev: Int, level: Int, isShedinja: Boolean = false): Int {
        requireValid(base, iv, ev, level)
        return if (isShedinja) 1 else ((2 * base + iv + ev / 4) * level) / 100 + level + 10
    }

    fun nonHp(base: Int, iv: Int, ev: Int, level: Int, natureNum: Int): Int {
        requireValid(base, iv, ev, level)
        require(natureNum in 9..11) { "Nature multiplier must be 9, 10 or 11 tenths, was $natureNum" }
        return ((((2 * base + iv + ev / 4) * level) / 100 + 5) * natureNum) / 10
    }

    private fun requireValid(base: Int, iv: Int, ev: Int, level: Int) {
        require(base in 1..255) { "Base stat must be 1..255, was $base" }
        require(iv in 0..31) { "IV must be 0..31, was $iv" }
        require(ev in 0..255) { "EV must be 0..255, was $ev" }
        require(level in 1..100) { "Level must be 1..100, was $level" }
    }

    fun project(inputs: StatInputs, ev: Int, level: Int): EvLevelProjection {
        val value = inputs.at(ev, level)
        val leastEv = (0..ev).first { inputs.at(it, level) == value }
        val nextEv = (ev + 1..EvCapRuleset.EFFECTIVE_STAT_MAX).firstOrNull { inputs.at(it, level) > value }
        return EvLevelProjection(level, value, ev - leastEv, nextEv?.minus(ev))
    }

    /**
     * Reads [mon] (always the player's own Pokémon). Values that depend on base stats are only projected when
     * the active [pack] has verified ones; a record the game itself could not hold is refused.
     */
    fun analyze(mon: ParsedPokemon, pack: GameDataPack): EvTrainingResult {
        if (!mon.isValid || mon.isEmpty) return EvTrainingResult.Unavailable("No Pokémon in this slot")
        if (mon.isEgg) return EvTrainingResult.Unavailable("Eggs cannot be trained")
        if (!mon.ivsEvsKnown) return EvTrainingResult.Unavailable("IVs and EVs cannot be read in this game")
        val species = pack.getSpeciesByRomSpeciesId(mon.species)
            ?: return EvTrainingResult.Unavailable("This species is not in the active game data")
        val rules = TrainingRules.forPack(pack)
        val verified = pack.hasVerifiedBaseStats(mon.species)
        if (mon.level !in 1..100 || TrainingStat.entries.any {
                it.iv(mon) !in 0..31 || (verified && it.base(species) !in 1..255)
            }
        ) return EvTrainingResult.Unavailable("Stats for this Pokémon are out of range")
        if (TrainingStat.entries.any { it.ev(mon) !in 0..rules.evCap.perStatMax } ||
            TrainingStat.entries.sumOf { it.ev(mon) } > EvCapRuleset.TOTAL_MAX
        ) return EvTrainingResult.Unavailable("EVs for this Pokémon are over this game's limits")

        // Mints change the nature the game computes stats with, not the displayed one.
        val nature = NatureTable.getOrNull(mon.hiddenNature)
            ?: return EvTrainingResult.Unavailable("The nature of this Pokémon is not valid")
        // IDs differ between packs, and every pack takes this name from its own species table.
        val isShedinja = species.name.equals("Shedinja", ignoreCase = true)
        val stats = TrainingStat.entries.map { stat ->
            val ev = stat.ev(mon)
            StatTraining(stat, ev, if (!verified) null else {
                val inputs = StatInputs(stat, stat.base(species), stat.iv(mon), natureNum(nature, stat.natureStat), isShedinja)
                StatProjection(inputs, project(inputs, ev, mon.level), project(inputs, ev, 50), project(inputs, ev, 100))
            })
        }
        return EvTrainingResult.Ready(
            EvTrainingReport(
                level = mon.level,
                rules = rules,
                stats = stats,
                matchesLiveStats = if (!verified) null else stats.all { it.projection?.current?.value == it.stat.live(mon) }
            )
        )
    }

    fun planSpread(report: EvTrainingReport, target: EvSpread): SpreadPlan = SpreadPlan(
        target,
        report.stats.map { training ->
            val goal = target[training.stat]
            var ev = training.ev
            var berries = 0
            while (ev > goal) {
                ev = report.rules.berries.afterOne(ev)
                berries++
            }
            fun StatInputs.gain(level: Int) = at(goal, level) - at(training.ev, level)
            StatSpreadDelta(
                stat = training.stat,
                currentEv = training.ev,
                targetEv = goal,
                berries = berries,
                postBerryEv = ev,
                gain = training.projection?.inputs?.run { StatGain(gain(report.level), gain(50), gain(100)) }
            )
        }
    )

    /** EVs earned per defeated Pokémon: `(yield + power item) × Macho Brace × Pokérus`. */
    fun evsPerBattle(baseYield: Int, item: TrainingItem = TrainingItem.NONE, pokerus: Boolean = false): Int {
        require(baseYield in 1..3) { "A wild Pokémon yields 1..3 EVs in a stat, was $baseYield" }
        return (baseYield + item.evBonus) * item.multiplier * (if (pokerus) 2 else 1)
    }

    /** Battles needed to earn at least [evsNeeded]; the last one may overshoot. */
    fun battlesNeeded(
        evsNeeded: Int,
        baseYield: Int,
        item: TrainingItem = TrainingItem.NONE,
        pokerus: Boolean = false
    ): Int {
        require(evsNeeded in 0..EvCapRuleset.TOTAL_MAX) { "EVs needed must be 0..510, was $evsNeeded" }
        val perBattle = evsPerBattle(baseYield, item, pokerus)
        return (evsNeeded + perBattle - 1) / perBattle
    }
}
