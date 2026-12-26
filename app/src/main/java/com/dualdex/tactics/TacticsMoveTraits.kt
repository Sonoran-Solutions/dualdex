package com.dualdex.tactics

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.HnsMoveMechanicsCategory
import com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.*
import com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry

/**
 * Which moves break the two shortcuts the tactics tools take: "the same damage every turn" and
 * "listed type and power describe the hit". Names cover every ROM; for H&S the pinned
 * [HnsMoveMechanicsRegistry] is consulted as well.
 */
internal object TacticsMoveTraits {
    private fun names(vararg names: String): Set<String> = names.map(::key).toSet()

    /** "Self-Destruct", "SelfDestruct" and "Self Destruct" are one move across games. */
    private fun key(name: String): String = name.filter(Char::isLetterOrDigit).lowercase()

    private val ONE_HIT_KO = names("Fissure", "Horn Drill", "Guillotine", "Sheer Cold")

    /** Damage comes from HP, level, a constant, or the damage taken: type effectiveness never scales it. */
    private val TYPELESS = ONE_HIT_KO + names(
        "Seismic Toss", "Night Shade", "Sonic Boom", "Dragon Rage", "Psywave", "Super Fang", "Nature's Madness",
        "Ruination", "Guardian of Alola", "Endeavor", "Final Gambit", "Counter", "Mirror Coat", "Metal Burst",
        "Comeuppance", "Bide", "Struggle"
    )

    private val VARIABLE_TYPE = names(
        "Hidden Power", "Weather Ball", "Natural Gift", "Judgment", "Techno Blast", "Multi-Attack", "Revelation Dance",
        "Terrain Pulse", "Tera Blast", "Tera Starstorm", "Aura Wheel", "Raging Bull", "Ivy Cudgel", "Nature Power"
    )

    private val VARIABLE_HITS = names(
        "Double Slap", "Comet Punch", "Fury Attack", "Fury Swipes", "Pin Missile", "Spike Cannon", "Barrage", "Bone Rush",
        "Arm Thrust", "Bullet Seed", "Icicle Spear", "Rock Blast", "Tail Slap", "Water Shuriken", "Scale Shot",
        "Triple Kick", "Triple Axel", "Population Bomb", "Beat Up"
    )

    /** Power that follows HP, weight, speed, friendship, items, status, turn order, or chance. */
    private val VARIABLE_POWER = names(
        "Return", "Frustration", "Low Kick", "Grass Knot", "Heavy Slam", "Heat Crash", "Gyro Ball", "Electro Ball",
        "Magnitude", "Present", "Fling", "Trump Card", "Wring Out", "Crush Grip", "Hard Press", "Spit Up", "Flail", "Reversal",
        "Eruption", "Water Spout", "Dragon Energy", "Stored Power", "Power Trip", "Punishment", "Acrobatics", "Hex",
        "Facade", "Venoshock", "Barb Barrage", "Infernal Parade", "Brine", "Assurance", "Payback", "Avalanche", "Revenge",
        "Pursuit", "Smelling Salts", "Wake-Up Slap", "Rollout", "Ice Ball", "Fury Cutter", "Echoed Voice", "Round", "Rage",
        "Rage Fist", "Last Respects", "Retaliate", "Lash Out", "Stomping Tantrum", "Temper Flare", "Bolt Beak",
        "Fishious Rend", "Knock Off", "Fickle Beam", "Expanding Force", "Rising Voltage", "Psyblade", "Misty Explosion",
        "Fusion Flare", "Fusion Bolt", "Water Pledge", "Fire Pledge", "Grass Pledge", "Pika Papow", "Veevee Volley"
    )

    /** Attacks with another stat, category, or type chart than the listed ones. */
    private val SPECIAL_FORMULA = names(
        "Foul Play", "Body Press", "Psyshock", "Psystrike", "Secret Sword", "Photon Geyser", "Shell Side Arm",
        "Freeze-Dry", "Flying Press", "Thousand Arrows", "Collision Course", "Electro Drift", "Future Sight", "Doom Desire"
    )

    private val UNBOUNDED = TYPELESS + VARIABLE_TYPE + VARIABLE_HITS + VARIABLE_POWER + SPECIAL_FORMULA

    private val HALVES_DEFENSE_BEFORE_GEN5 = names("Explosion", "Self-Destruct")

    private val FIXED_HITS: Map<String, Int> =
        names(
            "Double Kick", "Bonemerang", "Twineedle", "Dual Chop", "Gear Grind", "Double Hit", "Double Iron Bash",
            "Dragon Darts", "Dual Wingbeat", "Twin Beam", "Tachyon Cutter"
        ).associateWith { 2 } + names("Surging Strikes", "Triple Dive").associateWith { 3 }

    private val ALWAYS_CRITICAL = names(
        "Storm Throw", "Frost Breath", "Zippy Zap", "Wicked Blow", "Surging Strikes", "Flower Trick"
    )

    /** Never takes the last HP, on any turn. */
    private val NON_LETHAL = names("False Swipe", "Hold Back")

    /** The hit itself, or the right to use it, changes from one turn to the next. */
    private val NOT_REPEATABLE = ONE_HIT_KO + VARIABLE_HITS + NON_LETHAL + names(
        // Follows either side's HP.
        "Super Fang", "Nature's Madness", "Ruination", "Guardian of Alola", "Endeavor", "Eruption", "Water Spout",
        "Dragon Energy", "Flail", "Reversal", "Crush Grip", "Wring Out", "Hard Press", "Final Gambit", "Pain Split", "Brine",
        // First turn only, or needs something the plan cannot promise every turn.
        "Fake Out", "First Impression", "Belch", "Focus Punch", "Counter", "Mirror Coat", "Metal Burst", "Comeuppance",
        "Bide", "Spit Up", "Future Sight", "Doom Desire", "Sucker Punch", "Thunderclap", "Upper Hand", "Shell Trap",
        "Pursuit", "Assurance", "Payback", "Avalanche", "Revenge", "Last Resort", "Retaliate", "Lash Out", "Snore",
        "Dream Eater", "Smelling Salts", "Wake-Up Slap", "Barb Barrage", "Infernal Parade", "Steel Roller",
        // Consumes the user, its item, or its type.
        "Explosion", "Self-Destruct", "Misty Explosion", "Mind Blown", "Steel Beam", "Chloroblast", "Fling",
        "Natural Gift", "Burn Up", "Double Shock",
        // Recharge, or barred from consecutive use.
        "Hyper Beam", "Giga Impact", "Blast Burn", "Frenzy Plant", "Hydro Cannon", "Rock Wrecker", "Roar of Time",
        "Prismatic Laser", "Eternabeam", "Meteor Assault", "Gigaton Hammer", "Blood Moon",
        // Charges first.
        "Solar Beam", "Solar Blade", "Razor Wind", "Sky Attack", "Skull Bash", "Meteor Beam", "Electro Shot",
        "Freeze Shock", "Ice Burn", "Fly", "Dig", "Dive", "Bounce", "Phantom Force", "Shadow Force", "Sky Drop",
        // Escalates or is rolled anew.
        "Rollout", "Ice Ball", "Fury Cutter", "Echoed Voice", "Rage", "Rage Fist", "Last Respects", "Trump Card",
        "Magnitude", "Present", "Psywave", "Fickle Beam",
        // Removes one side from the field.
        "U-turn", "Volt Switch", "Flip Turn", "Circle Throw", "Dragon Tail",
        // Changes the stats behind its own next hit.
        "Overheat", "Draco Meteor", "Leaf Storm", "Psycho Boost", "Fleur Cannon", "Make It Rain", "Superpower",
        "Hammer Arm", "Ice Hammer", "Spin Out", "V-create", "Power-Up Punch", "Torch Song", "Mystical Power",
        "Charge Beam", "Acid Spray", "Fire Lash", "Apple Acid", "Grav Apple", "Lumina Crash", "Thunderous Kick"
    )

    private val HNS_NOT_REPEATABLE: Set<HnsMoveMechanicsCategory> = setOf(
        FIXED_SINGLE_HIT_EXPLOSION, FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW, FIXED_SINGLE_HIT_BELCH,
        FIXED_SINGLE_HIT_BRINE, FIXED_SINGLE_HIT_ROLLOUT, FIXED_SINGLE_HIT_HP_SCALED, FIXED_SINGLE_HIT_SITUATIONAL,
        FIXED_SINGLE_HIT_TARGET_HP_SCALED, FIXED_SINGLE_HIT_SOLAR, FIXED_SINGLE_HIT_CHARGE_PREVIEW,
        FIXED_TWO_HIT_PLAIN, VARIABLE_MULTI_HIT_PLAIN, VARIABLE_MULTI_HIT_SCALE_SHOT,
        UNSUPPORTED_STATE_DEPENDENT, UNSUPPORTED_FORMULA_DIFFERENT
    )

    private val HNS_UNBOUNDED: Set<HnsMoveMechanicsCategory> = setOf(
        FIXED_SINGLE_HIT_STATUS_DOUBLE, FIXED_SINGLE_HIT_BRINE, FIXED_SINGLE_HIT_GYRO_BALL,
        FIXED_SINGLE_HIT_ELECTRO_BALL, FIXED_SINGLE_HIT_ROLLOUT, FIXED_SINGLE_HIT_FIXED_DAMAGE,
        FIXED_SINGLE_HIT_HP_SCALED, FIXED_SINGLE_HIT_WEIGHT_SCALED, FIXED_SINGLE_HIT_PSYSHOCK,
        FIXED_SINGLE_HIT_CROSS_STAT_ATTACK, FIXED_SINGLE_HIT_TARGET_HP_SCALED, FIXED_SINGLE_HIT_FACADE,
        FIXED_SINGLE_HIT_EXACT_FORMULA, VARIABLE_MULTI_HIT_PLAIN, VARIABLE_MULTI_HIT_SCALE_SHOT,
        UNSUPPORTED_STATE_DEPENDENT, UNSUPPORTED_FORMULA_DIFFERENT, ITEM_DEPENDENT_HANDLED_ELSEWHERE
    )

    /** Overlay and runtime packs append to the id of the pack they wrap. */
    private fun isHns(pack: GameDataPack): Boolean = pack.id.startsWith(HeartAndSoul205DataPack.id)

    private fun hnsCategory(moveId: Int?, pack: GameDataPack): HnsMoveMechanicsCategory? =
        if (isHns(pack)) HnsMoveMechanicsRegistry.classify(moveId).category else null

    /** True only when hitting again next turn deals the same damage distribution. */
    fun isRepeatable(name: String, moveId: Int?, pack: GameDataPack): Boolean {
        val key = key(name)
        // Since Gen 6 the first Knock Off is boosted by the item it removes.
        if (key in NOT_REPEATABLE || (key == "knockoff" && pack.generation >= 6)) return false
        return hnsCategory(moveId, pack) !in HNS_NOT_REPEATABLE
    }

    /**
     * Like [isRepeatable], for tools that judge the total damage of a turn: every hit of a fixed
     * multi-hit move lands again next turn, even where the planner has no single-hit rolls for it.
     */
    fun repeatsTotalDamage(move: MoveInfo, pack: GameDataPack): Boolean =
        key(move.name) in FIXED_HITS || isRepeatable(move.name, move.id, pack)

    /**
     * True when the calculator's total stands for one assumed hit count, so its low end proves nothing.
     * The H&S engine reports totals over every possible count instead.
     */
    fun totalAssumesHitCount(name: String, pack: GameDataPack): Boolean = key(name) in VARIABLE_HITS && !isHns(pack)

    fun isNonLethal(name: String): Boolean = key(name) in NON_LETHAL

    /**
     * Longest KO, in turns, that [move] can deliver alone with [pp] uses left. 0 means it never takes
     * the last HP or cannot be used. Every hit of a multi-hit move shares one use.
     */
    fun maxKoTurns(move: MoveInfo, pp: Int, pack: GameDataPack): Int = when {
        pp <= 0 || isNonLethal(move.name) -> 0
        !repeatsTotalDamage(move, pack) -> 1
        else -> pp
    }

    /** False when the hit cannot be bounded from the listed type, category, and power. */
    fun isBounded(move: MoveInfo, pack: GameDataPack): Boolean {
        val key = key(move.name)
        // Power 0 or 1 is the ROM tables' marker for variable, fixed, and one-hit-KO damage.
        if (move.power <= 1 || key in UNBOUNDED) return false
        if (pack.generation < 5 && key in HALVES_DEFENSE_BEFORE_GEN5) return false
        return key in FIXED_HITS || hnsCategory(move.id, pack) !in HNS_UNBOUNDED
    }

    /** True when the listed type says nothing about super-effective coverage. */
    fun lacksListedTypeCoverage(move: MoveInfo): Boolean = key(move.name).let { it in TYPELESS || it in VARIABLE_TYPE }

    fun fixedHitCount(name: String): Int? = FIXED_HITS[key(name)]

    fun hitCount(move: MoveInfo): Int = fixedHitCount(move.name) ?: 1

    fun alwaysCritical(move: MoveInfo): Boolean = key(move.name) in ALWAYS_CRITICAL

    /** H&S pairs modern data with `B_CRIT_MULTIPLIER GEN_3`, so the pack's generation alone would understate it. */
    fun criticalMultiplier(pack: GameDataPack): Double = if (pack.generation >= 6 && !isHns(pack)) 1.5 else 2.0
}
