package com.dualdex.calculator

import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.ReviewedCfruConfigs
import com.dualdex.pokemon.RuntimeRomDataPack
import com.dualdex.pokemon.SpeciesDatabase
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.rowe.RoweDataPack
import com.dualdex.romhack.RomHackProfile
import org.json.JSONArray
import org.json.JSONObject

/**
 * Validated Singles operands for the Expansion Tier-B UQ4.12 addon bundle.
 *
 * [extendedOperands] carries the opt-in operands of `expansion-tierb-entry.js` (move effect, terrain,
 * grounding, non-burn status, ...) by their wire name. The engine validates every key and value and
 * refuses a mechanic whose operands are missing.
 */
data class CalcExpansionTierBOperands internal constructor(
    internal val level: Int,
    internal val power: Int,
    internal val category: String,
    internal val moveType: String,
    internal val attack: Int,
    internal val spAttack: Int,
    internal val defense: Int,
    internal val spDefense: Int,
    internal val attackStage: Int,
    internal val spAttackStage: Int,
    internal val defenseStage: Int,
    internal val spDefenseStage: Int,
    internal val attackerTypes: List<String>,
    internal val defenderTypes: List<String>,
    internal val attackerBurned: Boolean,
    internal val weather: String,
    internal val isReflect: Boolean,
    internal val isLightScreen: Boolean,
    internal val isCrit: Boolean,
    internal val attackerName: String,
    internal val defenderName: String,
    internal val moveName: String,
    internal val defenderMaxHp: Int,
    internal val attackerAbility: String = "None",
    internal val defenderAbility: String = "None",
    internal val attackerItem: String = "None",
    internal val defenderItem: String = "None",
    internal val attackerHp: Int? = null,
    internal val attackerMaxHp: Int? = null,
    internal val defenderHp: Int? = null,
    internal val defenderCanEvolve: Boolean? = null,
    internal val isContact: Boolean = false,
    internal val isPunch: Boolean = false,
    internal val isBite: Boolean = false,
    internal val isSheerForce: Boolean = false,
    internal val isRecoil: Boolean = false,
    internal val extendedOperands: Map<String, Any> = emptyMap()
) {
    internal fun toJson(): JSONObject {
        val expansion = JSONObject()
            .put("level", level)
            .put("power", power)
            .put("category", category)
            .put("moveType", moveType)
            .put("attack", attack)
            .put("spAttack", spAttack)
            .put("defense", defense)
            .put("spDefense", spDefense)
            .put("attackStage", attackStage)
            .put("spAttackStage", spAttackStage)
            .put("defenseStage", defenseStage)
            .put("spDefenseStage", spDefenseStage)
            .put("attackerTypes", JSONArray(attackerTypes))
            .put("defenderTypes", JSONArray(defenderTypes))
            .put("attackerBurned", attackerBurned)
            .put("weather", weather)
            .put("isReflect", isReflect)
            .put("isLightScreen", isLightScreen)
            .put("isCrit", isCrit)
            .put("attackerAbility", attackerAbility)
            .put("defenderAbility", defenderAbility)
            .put("attackerItem", attackerItem)
            .put("defenderItem", defenderItem)
            .put("isContact", isContact)
            .put("isPunch", isPunch)
            .put("isBite", isBite)
            .put("isSheerForce", isSheerForce)
            .put("isRecoil", isRecoil)
        if (attackerHp != null && attackerMaxHp != null) {
            expansion.put("attackerHp", attackerHp)
            expansion.put("attackerMaxHp", attackerMaxHp)
        }
        if (defenderHp != null) {
            expansion.put("defenderHp", defenderHp)
        }
        if (defenderCanEvolve != null) {
            expansion.put("defenderCanEvolve", defenderCanEvolve)
        }
        extendedOperands.forEach { (name, value) -> expansion.put(name, value) }
        return JSONObject()
            .put("typeSystem", TierBCalcInputs.EXPANSION_TYPE_SYSTEM)
            .put("field", JSONObject().put("gameType", CalcGameTypes.SINGLES))
            .put("expansion", expansion)
            .put("display", JSONObject()
                .put("attackerName", attackerName)
                .put("defenderName", defenderName)
                .put("moveName", moveName)
                .put("defenderMaxHP", defenderMaxHp))
    }
}

/**
 * Strict fail-closed operand validation and preparation for Tier-B ESTIMATED engines:
 * - [CalcRuleset.EXPANSION_TIER_B] -> `expansion_tierb_calc_bundle.js` (`typeSystem = "expansion_tierb"`)
 * - [CalcRuleset.CFRU_TIER_B] -> `unbound_calc_bundle.js` (`typeSystem = "unbound_cfru"`)
 *
 * Refuses unverified ROMs, Doubles, Status moves, moves outside the reviewed tables, missing species or
 * moves, custom-species profiles, and unmodeled modifiers/fields with zero silent coercion. Expansion
 * mechanics beyond the ordinary hit are admitted only when the request states every value they read;
 * the CFRU rulesets stay limited to what `unbound-cfru.js` models.
 */
internal object TierBCalcInputs {
    const val EXPANSION_TYPE_SYSTEM = "expansion_tierb"

    private const val EXPANSION_MAX_POWER = 250
    private const val CFRU_MAX_POWER = 150

    private const val FLAG_CONTACT = 1
    private const val FLAG_PUNCH = 2
    private const val FLAG_BITE = 4
    private const val FLAG_SHEER_FORCE = 8
    private const val FLAG_SOUND = 16
    private const val FLAG_PULSE = 32
    private const val FLAG_SLICING = 64
    private const val FLAG_BALLISTIC = 128
    private const val FLAG_WIND = 256
    private const val FLAG_PRIORITY = 512
    private const val FLAG_RECOIL = 1024

    // unbound-cfru.js wire constants for CFRU_TIER_B (matching tools/calc-bundler/unbound-cfru.js).
    private const val CFRU_MOVE_FLAG_SHEER_FORCE = 1 shl 0
    private const val CFRU_MOVE_FLAG_CONTACT = 1 shl 1
    private const val CFRU_MOVE_FLAG_PUNCH = 1 shl 2
    private const val CFRU_MOVE_FLAG_BITE = 1 shl 3
    private const val CFRU_MOVE_FLAG_RECOIL = 1 shl 4
    private const val CFRU_MOVE_FLAG_PULSE = 1 shl 5
    private const val CFRU_MOVE_FLAG_SOUND = 1 shl 6

    private const val CFRU_HOLD_EFFECT_NONE = 0
    private const val CFRU_HOLD_EFFECT_CHOICE = 29
    private const val CFRU_HOLD_EFFECT_ASSAULT_VEST = 70
    private const val CFRU_HOLD_EFFECT_EVIOLITE = 71
    private const val CFRU_HOLD_EFFECT_PLATE = 72
    private const val CFRU_HOLD_EFFECT_LIFE_ORB = 74
    private const val CFRU_HOLD_EFFECT_EXPERT_BELT = 92
    private const val CFRU_HOLD_EFFECT_MUSCLE_BAND = 112
    private const val CFRU_HOLD_EFFECT_WISE_GLASSES = 119
    private const val CFRU_HOLD_EFFECT_TYPE_BOOST = 129

    /**
     * Strictly reviewed ordinary single-hit fixed-power move IDs across Gen 1-9 (National Dex IDs).
     *
     * Excludes multi-hit moves (e.g. Double Kick, Double Slap, Bonemerang, Scale Shot),
     * defense-swap moves (Psyshock, Psystrike, Secret Sword), attack-swap / cross-stat moves
     * (Foul Play, Body Press), fixed/level/OHKO damage, weight/speed/HP/stat/status/terrain/
     * turn-order/item-scaled or variable-power moves, semi-invulnerable & Minimize power-doubling
     * moves (e.g. Surf, Earthquake, Gust, Body Slam), recoil/explosion/drain/two-turn moves,
     * screen-breaking/protect-breaking/Mold-Breaker moves (Brick Break, Psychic Fangs, Darkest
     * Lariat), always-crit moves, and dynamic/dual-type overrides (Freeze-Dry, Flying Press).
     */
    private val ordinaryHitMoveIds: Set<Int> = setOf(
        1, 2, 5, 6, 7, 8, 9, 10, 11, 15, 17, 20, 21, 22, 25, 27,
        29, 30, 33, 35, 37, 40, 44, 51, 52, 53, 55, 56, 58, 59, 60, 61,
        62, 63, 64, 65, 70, 75, 80, 83, 84, 85, 87, 88, 93, 94, 98, 121,
        122, 123, 124, 125, 126, 127, 128, 129, 132, 145, 146, 152, 157, 158, 161, 163,
        172, 177, 181, 183, 185, 188, 189, 190, 192, 196, 200, 209, 211, 221, 223, 224,
        225, 231, 232, 233, 238, 242, 245, 246, 247, 249, 257, 276, 290, 295, 296, 299,
        302, 304, 305, 306, 307, 308, 309, 310, 314, 315, 317, 318, 324, 325, 326, 327,
        328, 330, 332, 337, 338, 341, 342, 345, 348, 351, 352, 354, 359, 369, 370, 395,
        396, 398, 399, 400, 401, 402, 403, 404, 405, 406, 408, 410, 411, 412, 414, 416,
        418, 420, 421, 422, 423, 424, 425, 426, 427, 428, 429, 430, 431, 434, 435, 436,
        437, 438, 439, 440, 441, 442, 443, 444, 448, 451, 453, 454, 459, 460, 463, 465,
        466, 481, 482, 488, 490, 491, 503, 517, 521, 522, 527, 529, 531, 534, 536, 539,
        542, 545, 547, 549, 550, 551, 552, 555, 556, 557, 572, 574, 583, 584, 585, 586,
        591, 592, 595, 605, 609, 611, 612, 615, 616, 618, 619, 620, 662, 664, 665, 667,
        670, 675, 676, 677, 679, 680, 684, 687, 688, 691, 692, 693, 705, 708, 709, 710,
        711, 716, 745, 746, 778, 779, 780, 784, 785, 786, 787, 789, 790, 793, 794, 795,
        803, 806, 807, 812, 815, 819, 821, 822, 823, 824, 825, 826, 827, 828, 830, 831,
        832, 833, 836, 838, 840, 841, 843, 845, 846, 847, 848, 855, 857, 859, 864, 869,
        871, 872, 874, 884, 885, 886, 890, 893, 895, 901, 903, 917, 919
    )

    /**
     * Exact reviewed ordinary-hit move allowlist & modern Gen 8/9 move flags keyed by normalized
     * lowercase move name so hydrated `pokeemerald-expansion` ROM packs (whose numeric IDs above
     * Gen 6 omit Z-Moves/Max Moves) match unambiguously without ID drift.
     *
     * Bitmask: 1 = contact (Tough Claws), 2 = punch (Iron Fist), 4 = bite (Strong Jaw),
     * 8 = secondary effect (Sheer Force).
     */
    internal val expansionOrdinaryMoveFlagsByName: Map<String, Int> = mapOf(
        "pound" to 1, "karate chop" to 1, "mega punch" to 3, "pay day" to 0,
        "fire punch" to 11, "ice punch" to 11, "thunder punch" to 11, "scratch" to 1,
        "vise grip" to 1, "cut" to 1, "wing attack" to 1, "bind" to 1,
        "slam" to 1, "vine whip" to 1, "mega kick" to 1, "rolling kick" to 9,
        "headbutt" to 9, "horn attack" to 1, "tackle" to 1, "wrap" to 1,
        "thrash" to 1, "poison sting" to 8, "bite" to 13, "acid" to 8,
        "ember" to 8, "flamethrower" to 8, "water gun" to 0, "hydro pump" to 0,
        "ice beam" to 8, "blizzard" to 8, "psybeam" to 8, "bubble beam" to 8,
        "aurora beam" to 8, "hyper beam" to 0, "peck" to 1, "drill peck" to 1,
        "strength" to 1, "razor leaf" to 0, "petal dance" to 1, "fire spin" to 0,
        "thunder shock" to 8, "thunderbolt" to 8, "thunder" to 8, "rock throw" to 0,
        "confusion" to 8, "psychic" to 8, "quick attack" to 1, "egg bomb" to 0,
        "lick" to 9, "smog" to 8, "sludge" to 8, "bone club" to 8,
        "fire blast" to 8, "waterfall" to 9, "clamp" to 1, "swift" to 0,
        "constrict" to 9, "bubble" to 8, "dizzy punch" to 11, "crabhammer" to 1,
        "rock slide" to 8, "hyper fang" to 13, "tri attack" to 8, "slash" to 1,
        "flame wheel" to 9, "aeroblast" to 0, "powder snow" to 8, "mach punch" to 3,
        "feint attack" to 1, "sludge bomb" to 8, "mud-slap" to 8, "octazooka" to 8,
        "zap cannon" to 8, "icy wind" to 8, "outrage" to 1, "spark" to 9,
        "steel wing" to 9, "sacred fire" to 8, "dynamic punch" to 11, "megahorn" to 1,
        "dragon breath" to 8, "iron tail" to 9, "metal claw" to 9, "vital throw" to 1,
        "cross chop" to 1, "crunch" to 13, "extreme speed" to 1, "ancient power" to 8,
        "shadow ball" to 8, "rock smash" to 9, "heat wave" to 8, "superpower" to 1,
        "secret power" to 8, "luster purge" to 8, "mist ball" to 8, "blaze kick" to 9,
        "needle arm" to 9, "hyper voice" to 0, "poison fang" to 13, "crush claw" to 9,
        "blast burn" to 0, "hydro cannon" to 0, "meteor mash" to 11, "astonish" to 9,
        "air cutter" to 0, "overheat" to 0, "rock tomb" to 8, "silver wind" to 8,
        "signal beam" to 8, "shadow punch" to 3, "extrasensory" to 8, "sky uppercut" to 3,
        "sand tomb" to 0, "muddy water" to 8, "aerial ace" to 1, "dragon claw" to 1,
        "frenzy plant" to 0, "mud shot" to 8, "poison tail" to 9, "magical leaf" to 0,
        "leaf blade" to 1, "shock wave" to 0, "water pulse" to 8, "psycho boost" to 0,
        "hammer arm" to 3, "u-turn" to 1, "close combat" to 1, "force palm" to 9,
        "aura sphere" to 0, "poison jab" to 9, "dark pulse" to 8, "night slash" to 1,
        "aqua tail" to 1, "seed bomb" to 0, "air slash" to 8, "x-scissor" to 1,
        "bug buzz" to 8, "dragon pulse" to 0, "power gem" to 0, "vacuum wave" to 0,
        "focus blast" to 8, "energy ball" to 8, "earth power" to 8, "giga impact" to 1,
        "bullet punch" to 3, "ice shard" to 0, "shadow claw" to 1, "thunder fang" to 13,
        "ice fang" to 13, "fire fang" to 13, "shadow sneak" to 1, "mud bomb" to 8,
        "psycho cut" to 0, "zen headbutt" to 9, "mirror shot" to 8, "flash cannon" to 8,
        "rock climb" to 9, "draco meteor" to 0, "discharge" to 8, "lava plume" to 8,
        "leaf storm" to 0, "power whip" to 1, "rock wrecker" to 0, "cross poison" to 9,
        "gunk shot" to 8, "iron head" to 9, "magnet bomb" to 0, "stone edge" to 0,
        "chatter" to 8, "charge beam" to 8, "aqua jet" to 1, "attack order" to 0,
        "roar of time" to 0, "spacial rend" to 0, "magma storm" to 0, "seed flare" to 8,
        "ominous wind" to 8, "flame burst" to 0, "sludge wave" to 8, "flame charge" to 9,
        "low sweep" to 9, "acid spray" to 8, "scald" to 8, "inferno" to 8,
        "volt switch" to 0, "struggle bug" to 8, "electroweb" to 8, "drill run" to 1,
        "heart stamp" to 9, "razor shell" to 9, "leaf tornado" to 8, "night daze" to 8,
        "hurricane" to 8, "searing shot" to 8, "relic song" to 8, "glaciate" to 8,
        "bolt strike" to 9, "blue flare" to 8, "fiery dance" to 8, "snarl" to 8,
        "icicle crash" to 8, "v-create" to 1, "petal blizzard" to 0, "disarming voice" to 0,
        "play rough" to 9, "fairy wind" to 0, "moonblast" to 8, "boomburst" to 0,
        "diamond storm" to 8, "steam eruption" to 8, "mystical fire" to 8, "dazzling gleam" to 0,
        "nuzzle" to 9, "infestation" to 1, "power-up punch" to 11, "thousand waves" to 0,
        "land's wrath" to 0, "origin pulse" to 0, "precipice blades" to 0, "dragon ascent" to 1,
        "spirit shackle" to 8, "sparkling aria" to 8, "ice hammer" to 3, "high horsepower" to 1,
        "leafage" to 0, "throat chop" to 9, "pollen puff" to 0, "anchor shot" to 9,
        "lunge" to 9, "fire lash" to 9, "smart strike" to 1, "core enforcer" to 0,
        "trop kick" to 9, "clanging scales" to 0, "dragon hammer" to 1, "brutal swing" to 1,
        "fleur cannon" to 0, "shadow bone" to 8, "accelerock" to 1, "liquidation" to 9,
        "prismatic laser" to 0, "zing zap" to 9, "snipe shot" to 0, "jaw lock" to 5,
        "drum beating" to 8, "snap trap" to 1, "pyro ball" to 8, "breaking swipe" to 9,
        "branch poke" to 1, "overdrive" to 0, "apple acid" to 8, "spirit break" to 9,
        "strange steam" to 8, "false surrender" to 1, "meteor assault" to 0, "eternabeam" to 0,
        "grassy glide" to 1, "skitter smack" to 9, "burning jealousy" to 8, "flip turn" to 1,
        "scorching sands" to 8, "thunder cage" to 0, "freezing glare" to 8, "fiery wrath" to 8,
        "thunderous kick" to 9, "glacial lance" to 0, "astral barrage" to 0, "eerie spell" to 8,
        "dire claw" to 9, "psyshield bash" to 9, "stone axe" to 9, "springtide storm" to 8,
        "mystical power" to 8, "raging fury" to 0, "mountain gale" to 8, "headlong rush" to 3,
        "esper wing" to 8, "bitter malice" to 8, "triple arrows" to 8, "ceaseless edge" to 9,
        "bleakwind storm" to 8, "wildbolt storm" to 8, "sandsear storm" to 8, "lumina crash" to 8,
        "jet punch" to 3, "spin out" to 1, "salt cure" to 8, "kowtow cleave" to 1,
        "torch song" to 8, "aqua step" to 9, "make it rain" to 0, "pounce" to 9,
        "trailblaze" to 9, "chilling water" to 8, "armor cannon" to 0, "gigaton hammer" to 0,
        "aqua cutter" to 0, "blood moon" to 0, "syrup bomb" to 8, "psychic noise" to 8,
        "malignant chain" to 8
    )

    /**
     * Move classes read by the extended abilities, for the ordinary moves above and keyed the same way
     * (`src/data/moves_info.h`): 16 = sound, 32 = pulse, 64 = slicing, 128 = ballistic, 256 = wind,
     * 512 = positive priority.
     */
    private val expansionMoveClassFlagsByName: Map<String, Int> = mapOf(
        "accelerock" to 512, "acid spray" to 128, "aerial ace" to 64, "aeroblast" to 256,
        "air cutter" to 320, "air slash" to 64, "aqua cutter" to 64, "aqua jet" to 512,
        "aura sphere" to 160, "bleakwind storm" to 256, "blizzard" to 256, "boomburst" to 16,
        "bug buzz" to 16, "bullet punch" to 512, "ceaseless edge" to 64, "chatter" to 16,
        "clanging scales" to 16, "cross poison" to 64, "cut" to 64, "dark pulse" to 32,
        "disarming voice" to 16, "dragon pulse" to 32, "eerie spell" to 16, "egg bomb" to 128,
        "energy ball" to 128, "extreme speed" to 512, "fairy wind" to 256, "focus blast" to 128,
        "heat wave" to 256, "hurricane" to 256, "hyper voice" to 16, "ice shard" to 512,
        "icy wind" to 256, "jet punch" to 512, "kowtow cleave" to 64, "leaf blade" to 64,
        "mach punch" to 512, "magnet bomb" to 128, "mist ball" to 128, "mud bomb" to 128,
        "night slash" to 64, "octazooka" to 128, "ominous wind" to 256, "origin pulse" to 32,
        "overdrive" to 16, "petal blizzard" to 256, "pollen puff" to 128, "psychic noise" to 16,
        "psycho cut" to 64, "pyro ball" to 128, "quick attack" to 512, "razor leaf" to 64,
        "razor shell" to 64, "relic song" to 16, "rock wrecker" to 128, "sandsear storm" to 256,
        "searing shot" to 128, "seed bomb" to 128, "shadow ball" to 128, "shadow sneak" to 512,
        "silver wind" to 256, "slash" to 64, "sludge bomb" to 128, "snarl" to 16,
        "sparkling aria" to 16, "springtide storm" to 256, "stone axe" to 64, "syrup bomb" to 128,
        "torch song" to 16, "vacuum wave" to 512, "water pulse" to 32, "wildbolt storm" to 256,
        "x-scissor" to 64, "zap cannon" to 128
    )

    /**
     * A move whose damage depends on more than its listed power, type, and category, or that this
     * table admits only when both participants' abilities are stated.
     *
     * [effect] and [multiHit] are the `moveEffect` / `multiHit` wire values of
     * `expansion-tierb-entry.js`; [flags] uses the same bitmask as the ordinary-move tables plus
     * 1024 = recoil.
     */
    internal data class ExtendedMove(
        val flags: Int,
        val effect: String? = null,
        val multiHit: String? = null
    )

    /**
     * Reviewed extended moves. Left out because a request cannot state what they read: weights (Low
     * Kick, Grass Knot, Heavy Slam, Heat Crash), effective speed (Gyro Ball, Electro Ball), the rolled
     * Magnitude, and Terastallization (Tera Blast).
     */
    internal val extendedMovesByName: Map<String, ExtendedMove> = mapOf(
        "psyshock" to ExtendedMove(0, effect = "TargetDefense"),
        "psystrike" to ExtendedMove(0, effect = "TargetDefense"),
        "secret sword" to ExtendedMove(64, effect = "TargetDefense"),
        "body press" to ExtendedMove(1, effect = "BodyPress"),
        "foul play" to ExtendedMove(1, effect = "FoulPlay"),
        "sacred sword" to ExtendedMove(65, effect = "IgnoreTargetStages"),
        "darkest lariat" to ExtendedMove(1, effect = "IgnoreTargetStages"),
        "chip away" to ExtendedMove(1, effect = "IgnoreTargetStages"),
        "knock off" to ExtendedMove(1, effect = "KnockOff"),
        "acrobatics" to ExtendedMove(1, effect = "Acrobatics"),
        "eruption" to ExtendedMove(0, effect = "UserHpPower"),
        "water spout" to ExtendedMove(0, effect = "UserHpPower"),
        "dragon energy" to ExtendedMove(0, effect = "UserHpPower"),
        "flail" to ExtendedMove(1, effect = "Flail"),
        "reversal" to ExtendedMove(1, effect = "Flail"),
        "facade" to ExtendedMove(1, effect = "Facade"),
        "brine" to ExtendedMove(0, effect = "Brine"),
        "venoshock" to ExtendedMove(0, effect = "Venoshock"),
        "hex" to ExtendedMove(0, effect = "Hex"),
        "stored power" to ExtendedMove(0, effect = "StoredPower"),
        "power trip" to ExtendedMove(1, effect = "StoredPower"),
        "weather ball" to ExtendedMove(128, effect = "WeatherBall"),
        "earthquake" to ExtendedMove(0, effect = "GrassyTerrainHalved"),
        "bulldoze" to ExtendedMove(8, effect = "GrassyTerrainHalved"),
        "freeze-dry" to ExtendedMove(8, effect = "FreezeDry"),
        "flying press" to ExtendedMove(1, effect = "FlyingPress"),
        "seismic toss" to ExtendedMove(1, effect = "LevelDamage"),
        "night shade" to ExtendedMove(0, effect = "LevelDamage"),
        "super fang" to ExtendedMove(1, effect = "HalfTargetHp"),
        "dragon rage" to ExtendedMove(0, effect = "DragonRage"),
        "sonic boom" to ExtendedMove(0, effect = "SonicBoom"),
        "surf" to ExtendedMove(0),
        "photon geyser" to ExtendedMove(0),
        "shell side arm" to ExtendedMove(8),
        "seasonal beam" to ExtendedMove(0),
        "double-edge" to ExtendedMove(1025),
        "take down" to ExtendedMove(1025),
        "submission" to ExtendedMove(1025),
        "brave bird" to ExtendedMove(1025),
        "flare blitz" to ExtendedMove(1033),
        "wood hammer" to ExtendedMove(1025),
        "wild charge" to ExtendedMove(1025),
        "head smash" to ExtendedMove(1025),
        "volt tackle" to ExtendedMove(1033),
        "head charge" to ExtendedMove(1025),
        "light of ruin" to ExtendedMove(1024),
        "wave crash" to ExtendedMove(1025),
        "double kick" to ExtendedMove(1, multiHit = "Two"),
        "bonemerang" to ExtendedMove(0, multiHit = "Two"),
        "gear grind" to ExtendedMove(1, multiHit = "Two"),
        "dual chop" to ExtendedMove(1, multiHit = "Two"),
        "double hit" to ExtendedMove(1, multiHit = "Two"),
        "dual wingbeat" to ExtendedMove(1, multiHit = "Two"),
        "twineedle" to ExtendedMove(8, multiHit = "Two"),
        "twin beam" to ExtendedMove(0, multiHit = "Two"),
        "tachyon cutter" to ExtendedMove(64, multiHit = "Two"),
        "dragon darts" to ExtendedMove(0, multiHit = "Two"),
        "double slap" to ExtendedMove(1, multiHit = "TwoToFive"),
        "comet punch" to ExtendedMove(3, multiHit = "TwoToFive"),
        "fury attack" to ExtendedMove(1, multiHit = "TwoToFive"),
        "pin missile" to ExtendedMove(0, multiHit = "TwoToFive"),
        "spike cannon" to ExtendedMove(0, multiHit = "TwoToFive"),
        "barrage" to ExtendedMove(128, multiHit = "TwoToFive"),
        "fury swipes" to ExtendedMove(1, multiHit = "TwoToFive"),
        "bone rush" to ExtendedMove(0, multiHit = "TwoToFive"),
        "arm thrust" to ExtendedMove(1, multiHit = "TwoToFive"),
        "bullet seed" to ExtendedMove(128, multiHit = "TwoToFive"),
        "icicle spear" to ExtendedMove(0, multiHit = "TwoToFive"),
        "rock blast" to ExtendedMove(128, multiHit = "TwoToFive"),
        "tail slap" to ExtendedMove(1, multiHit = "TwoToFive"),
        "scale shot" to ExtendedMove(0, multiHit = "TwoToFive")
    )

    /** Extended moves whose listed power is a placeholder the engine replaces or ignores. */
    private val placeholderPowerEffects: Set<String> =
        setOf("Flail", "LevelDamage", "HalfTargetHp", "DragonRage", "SonicBoom")

    private const val FLOWER_GIFT = "Flower Gift"
    private const val PHOTON_GEYSER = "photon geyser"
    private const val SHELL_SIDE_ARM = "shell side arm"
    private const val SEASONAL_BEAM = "seasonal beam"

    /** Exact ability names `expansion-tierb-entry.js` models or has audited as neutral. */
    internal val expansionAbilitiesByLowercase: Map<String, String> = listOf(
        "None", "Huge Power", "Pure Power", "Hustle", "Guts", "Blaze", "Torrent", "Overgrow",
        "Swarm", "Technician", "Adaptability", "Tough Claws", "Iron Fist", "Strong Jaw",
        "Sheer Force", "Reckless", "Sniper", "Tinted Lens", "Thick Fat", "Filter", "Solid Rock",
        "Multiscale", "Fur Coat", "Sand Force", "Solar Power", "Levitate", "Flash Fire",
        "Water Absorb", "Storm Drain", "Dry Skin", "Volt Absorb", "Lightning Rod", "Motor Drive",
        "Sap Sipper", "Earth Eater", "Well-Baked Body", "Soundproof", "Bulletproof", "Wind Rider",
        "Queenly Majesty", "Dazzling", "Armor Tail", "Pixilate", "Refrigerate", "Aerilate",
        "Galvanize", "Normalize", "Liquid Voice", "Mold Breaker", "Teravolt", "Turboblaze",
        "Vessel of Ruin", "Sword of Ruin", "Tablets of Ruin", "Beads of Ruin", "Dark Aura",
        "Fairy Aura", "Aura Break", "Cloud Nine", "Air Lock", "Unaware", "Scrappy", "Mind's Eye",
        "Infiltrator", "Long Reach", "Skill Link", "Parental Bond", "Battle Armor", "Shell Armor",
        "Unnerve", "Ripen", "Comatose", "Ice Scales", "Fluffy", "Punk Rock", "Heatproof",
        "Purifying Salt", "Prism Armor", "Shadow Shield", "Marvel Scale", "Grass Pelt",
        "Flower Gift", "Gorilla Tactics", "Analytic", "Defeatist", "Slow Start", "Water Bubble",
        "Steelworker", "Steely Spirit", "Transistor", "Dragon's Maw", "Rocky Payload", "Sharpness",
        "Mega Launcher", "Supreme Overlord", "Protosynthesis", "Quark Drive", "Orichalcum Pulse",
        "Hadron Engine", "Stakeout", "Neuroforce", "Toxic Boost", "Flare Boost", "Friend Guard",
        "Battery", "Power Spot", "Stench", "Limber", "Sand Veil", "Static", "Oblivious",
        "Compound Eyes", "Insomnia", "Immunity", "Shield Dust", "Own Tempo", "Suction Cups",
        "Shadow Tag", "Effect Spore", "Synchronize", "Clear Body", "Natural Cure", "Serene Grace",
        "Illuminate", "Poison Point", "Inner Focus", "Magma Armor", "Water Veil", "Magnet Pull",
        "Rain Dish", "Pressure", "Early Bird", "Flame Body", "Run Away", "Keen Eye",
        "Hyper Cutter", "Pickup", "Cute Charm", "Sticky Hold", "Shed Skin", "Rock Head",
        "Arena Trap", "Vital Spirit", "White Smoke", "Tangled Feet", "Snow Cloak", "Poison Heal",
        "Hydration", "Magic Guard", "No Guard", "Leaf Guard", "Anticipation", "Forewarn",
        "Ice Body", "Honey Gather", "Frisk", "Bad Dreams", "Contrary", "Cursed Body", "Healer",
        "Overcoat", "Poison Touch", "Regenerator", "Big Pecks", "Wonder Skin", "Magic Bounce",
        "Prankster", "Victory Star", "Aroma Veil", "Flower Veil", "Sweet Veil", "Gooey",
        "Corrosion", "Full Metal Body", "Pastel Veil", "Good as Gold", "Mycelium Might",
        "Toxic Chain", "Thermal Exchange", "Drizzle", "Drought", "Sand Stream", "Snow Warning",
        "Electric Surge", "Psychic Surge", "Misty Surge", "Grassy Surge", "Intimidate",
        "Speed Boost", "Swift Swim", "Chlorophyll", "Sand Rush", "Slush Rush", "Surge Surfer",
        "Moxie", "Beast Boost"
    ).associateBy { it.lowercase() }

    /** Attacker abilities that read battle history no request carries. */
    private val unstatableAttackerAbilities: Set<String> = setOf(
        "Supreme Overlord", "Slow Start", "Stakeout", "Analytic", "Protosynthesis", "Quark Drive"
    )
    private val unstatableDefenderAbilities: Set<String> = setOf("Protosynthesis", "Quark Drive")

    /** The second Parental Bond strike sees HP or an item the first strike changed. */
    private val parentalBondRefusedEffects: Set<String> =
        setOf("KnockOff", "Brine", "LevelDamage", "HalfTargetHp", "DragonRage", "SonicBoom")

    /**
     * Admitted moves whose first Parental Bond strike can change what the second one is calculated
     * from (`additionalEffects` in upstream 1.15.2 `src/data/moves_info.h`): every guaranteed stat
     * stage change, every chance-based one to a stat the second strike reads (the user's Attack or
     * Sp. Atk, the target's Defense or Sp. Def), and Core Enforcer's ability suppression. Secret Power
     * is included because the battle environment, which no request carries, can make it lower Defense.
     */
    internal val stateChangingMoves: Set<String> = setOf(
        "acid", "acid spray", "ancient power", "apple acid", "aqua step", "armor cannon",
        "bitter malice", "breaking swipe", "bug buzz", "bulldoze", "charge beam", "chilling water",
        "clanging scales", "close combat", "core enforcer", "crunch", "crush claw", "draco meteor",
        "dragon ascent", "drum beating", "earth power", "electroweb", "energy ball", "esper wing",
        "fiery dance", "fire lash", "flame charge", "flash cannon", "fleur cannon", "focus blast",
        "glaciate", "hammer arm", "headlong rush", "ice hammer", "icy wind", "iron tail", "leaf storm",
        "liquidation", "low sweep", "lumina crash", "lunge", "luster purge", "make it rain",
        "metal claw", "meteor mash", "mud shot", "mud-slap", "mystical fire", "mystical power",
        "ominous wind", "overheat", "pounce", "power-up punch", "psychic", "psycho boost",
        "psyshield bash", "razor shell", "rock smash", "rock tomb", "secret power", "seed flare",
        "shadow ball", "shadow bone", "silver wind", "skitter smack", "snarl", "spin out", "spirit break",
        "struggle bug", "superpower", "thunderous kick", "torch song", "trailblaze", "triple arrows",
        "trop kick", "v-create"
    )

    /** `thawsUser` in upstream 1.15.2 `src/data/moves_info.h`: cures Freeze and Frostbite before damage. */
    private val userThawingMoves: Set<String> = setOf(
        "flame wheel", "sacred fire", "flare blitz", "scald", "fusion flare", "steam eruption",
        "burn up", "sizzly slide", "pyro ball", "scorching sands", "hydro steam", "matcha gotcha"
    )

    private val speciesLockedItemHolders: Map<String, Set<String>> = mapOf(
        "Light Ball" to setOf("pikachu"),
        "Thick Club" to setOf("cubone", "marowak"),
        "Deep Sea Tooth" to setOf("clamperl"),
        "Deep Sea Scale" to setOf("clamperl"),
        "Soul Dew" to setOf("latias", "latios"),
        "Adamant Orb" to setOf("dialga"),
        "Lustrous Orb" to setOf("palkia"),
        "Griseous Orb" to setOf("giratina")
    )

    /** Whether Knock Off can remove these depends on the holder's species. */
    private val knockOffRefusedItems: Set<String> = setOf("Griseous Orb", "Booster Energy")

    private val moldBreakerAbilities: Set<String> = setOf("Mold Breaker", "Teravolt", "Turboblaze")

    private val extendedWeathers: Map<String, TierBWeather> =
        TierBWeather.values().filter { it.isExtended }.associateBy { it.engineName }

    private val sunWeathers: Set<TierBWeather> = setOf(TierBWeather.SUN, TierBWeather.HARSH_SUNLIGHT)

    private val terrains: Set<String> = setOf("Electric", "Grassy", "Misty", "Psychic")

    /** `CalcPokemonInput.status` value -> engine status name. "frostbite" is manual-only. */
    private val statusNames: Map<String, String> = mapOf(
        "brn" to "Burn", "psn" to "Poison", "tox" to "Toxic", "par" to "Paralysis",
        "slp" to "Sleep", "frz" to "Freeze", "frostbite" to "Frostbite"
    )

    /**
     * ROM-verified pokeemerald-expansion ability IDs for the 32 modelled Expansion Tier-B abilities.
     * Verified against `gAbilitiesInfo` / `gAbilityNames` across Emerald Imperium 1.3.1, Emerald
     * Seaglass 3.0, R.O.W.E. 2.1.9.1 (all 32/32 match), and Pokémon Lazarus 2.0 (31/32 match;
     * ability 47 is custom "Thick Layers" and is explicitly excluded for `pokemon_lazarus`).
     */
    internal val expansionAbilityIdToName: Map<Int, String> = mapOf(
        10 to "Volt Absorb",
        11 to "Water Absorb",
        18 to "Flash Fire",
        26 to "Levitate",
        31 to "Lightning Rod",
        37 to "Huge Power",
        47 to "Thick Fat",
        55 to "Hustle",
        62 to "Guts",
        65 to "Overgrow",
        66 to "Blaze",
        67 to "Torrent",
        68 to "Swarm",
        74 to "Pure Power",
        87 to "Dry Skin",
        89 to "Iron Fist",
        91 to "Adaptability",
        94 to "Solar Power",
        97 to "Sniper",
        101 to "Technician",
        110 to "Tinted Lens",
        111 to "Filter",
        114 to "Storm Drain",
        116 to "Solid Rock",
        120 to "Reckless",
        125 to "Sheer Force",
        136 to "Multiscale",
        157 to "Sap Sipper",
        159 to "Sand Force",
        169 to "Fur Coat",
        173 to "Strong Jaw",
        181 to "Tough Claws"
    )

    private val pinchAbilityTypes: Map<String, PokemonType> = mapOf(
        "Blaze" to PokemonType.FIRE,
        "Torrent" to PokemonType.WATER,
        "Overgrow" to PokemonType.GRASS,
        "Swarm" to PokemonType.BUG
    )

    internal val expansionItemsByLowercase: Map<String, String> = listOf(
        "None", "Choice Band", "Choice Specs", "Life Orb", "Muscle Band", "Wise Glasses",
        "Expert Belt", "Eviolite", "Assault Vest", "Punching Glove", "Loaded Dice",
        "Booster Energy", "Deep Sea Scale", "Air Balloon", "Iron Ball", "Soul Dew", "Adamant Orb",
        "Lustrous Orb", "Griseous Orb", "Light Ball", "Thick Club", "Deep Sea Tooth", "Silk Scarf",
        "Black Belt", "Sharp Beak", "Poison Barb", "Soft Sand", "Hard Stone", "Silver Powder",
        "Spell Tag", "Metal Coat", "Charcoal", "Mystic Water", "Miracle Seed", "Magnet",
        "Twisted Spoon", "Never-Melt Ice", "Dragon Fang", "Black Glasses", "Fairy Feather",
        "Fist Plate", "Sky Plate", "Toxic Plate", "Earth Plate", "Stone Plate", "Insect Plate",
        "Spooky Plate", "Iron Plate", "Flame Plate", "Splash Plate", "Meadow Plate", "Zap Plate",
        "Mind Plate", "Icicle Plate", "Draco Plate", "Dread Plate", "Pixie Plate", "Chilan Berry",
        "Chople Berry", "Coba Berry", "Kebia Berry", "Shuca Berry", "Charti Berry", "Tanga Berry",
        "Kasib Berry", "Babiri Berry", "Occa Berry", "Passho Berry", "Rindo Berry", "Wacan Berry",
        "Payapa Berry", "Yache Berry", "Haban Berry", "Colbur Berry", "Roseli Berry", "Normal Gem",
        "Fighting Gem", "Flying Gem", "Poison Gem", "Ground Gem", "Rock Gem", "Bug Gem",
        "Ghost Gem", "Steel Gem", "Fire Gem", "Water Gem", "Grass Gem", "Electric Gem",
        "Psychic Gem", "Ice Gem", "Dragon Gem", "Dark Gem", "Fairy Gem"
    ).associateBy { it.lowercase() }

    private val expansionItemsByNormalizedKey: Map<String, String> =
        expansionItemsByLowercase.values.associateBy(::normalizeItemKey)

    /**
     * Canonical Gen 1-8 National Dex (1..898) Not-Fully-Evolved species IDs (Gen 9 evolution rules)
     * used to gate Eviolite's 1.5x Def/SpD boost in Expansion Tier-B. Species outside 1..898
     * (custom/alternate form slots) fail closed when Eviolite is equipped.
     */
    private val gen1To8NfeSpeciesIds: Set<Int> = setOf(
        1, 2, 4, 5, 7, 8, 10, 11, 13, 14, 16, 17, 19, 21, 23, 25,
        27, 29, 30, 32, 33, 35, 37, 39, 41, 42, 43, 44, 46, 48, 50, 52,
        54, 56, 57, 58, 60, 61, 63, 64, 66, 67, 69, 70, 72, 74, 75, 77,
        79, 81, 82, 84, 86, 88, 90, 92, 93, 95, 96, 98, 100, 102, 104, 108,
        109, 111, 112, 113, 114, 116, 117, 118, 120, 123, 125, 126, 129, 133, 137, 138,
        140, 147, 148, 152, 153, 155, 156, 158, 159, 161, 163, 165, 167, 170, 172, 173,
        174, 175, 176, 177, 179, 180, 183, 187, 188, 190, 191, 193, 194, 198, 200, 203,
        204, 206, 207, 209, 215, 216, 217, 218, 220, 221, 223, 228, 231, 233, 234, 236,
        238, 239, 240, 246, 247, 252, 253, 255, 256, 258, 259, 261, 263, 265, 266, 268,
        270, 271, 273, 274, 276, 278, 280, 281, 283, 285, 287, 288, 290, 293, 294, 296,
        298, 299, 300, 304, 305, 307, 309, 315, 316, 318, 320, 322, 325, 328, 329, 331,
        333, 339, 341, 343, 345, 347, 349, 353, 355, 356, 360, 361, 363, 364, 366, 371,
        372, 374, 375, 387, 388, 390, 391, 393, 394, 396, 397, 399, 401, 403, 404, 406,
        408, 410, 412, 415, 418, 420, 422, 425, 427, 431, 433, 434, 436, 438, 439, 440,
        443, 444, 446, 447, 449, 451, 453, 456, 458, 459, 495, 496, 498, 499, 501, 502,
        504, 506, 507, 509, 511, 513, 515, 517, 519, 520, 522, 524, 525, 527, 529, 532,
        533, 535, 536, 540, 541, 543, 544, 546, 548, 551, 552, 554, 557, 559, 562, 564,
        566, 568, 570, 572, 574, 575, 577, 578, 580, 582, 583, 585, 588, 590, 592, 595,
        597, 599, 600, 602, 603, 605, 607, 608, 610, 611, 613, 616, 619, 622, 624, 625,
        627, 629, 633, 634, 636, 650, 651, 653, 654, 656, 657, 659, 661, 662, 664, 665,
        667, 669, 670, 672, 674, 677, 679, 680, 682, 684, 686, 688, 690, 692, 694, 696,
        698, 704, 705, 708, 710, 712, 714, 722, 723, 725, 726, 728, 729, 731, 732, 734,
        736, 737, 739, 742, 744, 747, 749, 751, 753, 755, 757, 759, 761, 762, 767, 769,
        772, 782, 783, 789, 790, 803, 810, 811, 813, 814, 816, 817, 819, 821, 822, 824,
        825, 827, 829, 831, 833, 835, 837, 838, 840, 843, 846, 848, 850, 852, 854, 856,
        857, 859, 860, 868, 872, 878, 884, 885, 886, 891
    )

    /**
     * Strictly audited CFRU ROM-internal ordinary single-hit move IDs (157 moves), cross-checked
     * directly against `gBattleMoves` effect/power/type/split bytes on Unbound v2.1.1.1,
     * Radical Red v4.10, and GS Chronicles v2.7.6 (and Odyssey v4.1 for IDs < 355).
     *
     * Used whenever a CFRU profile is backed by a ROM-hydrated [RuntimeRomDataPack] (whose move
     * IDs are CFRU ROM-internal rather than National/Expansion IDs), preventing CFRU-internal
     * multi-hit / variable-power / special-effect moves (e.g. 437 Dual Chop, 438 Double Hit,
     * 440 Acrobatics, 421 Storm Throw, 422 Venoshock, 430 Payback, 436 Hex, 454 Wake-Up Slap,
     * 460 Brine, 482 Stored Power, 503 Round, 555/556 Fusion Flare/Bolt, 572 Thousand Arrows,
     * 585 Darkest Lariat) from being misadmitted under National ID numbers.
     */
    internal val cfruOrdinaryHitMoveIds: Set<Int> = setOf(
        1, 2, 5, 7, 8, 9, 10, 17, 21, 22, 25, 33, 34, 40, 44, 51,
        52, 53, 55, 56, 58, 59, 60, 61, 62, 64, 65, 75, 84, 85, 88, 93,
        94, 98, 122, 124, 126, 127, 129, 152, 157, 158, 161, 163, 177, 181, 183, 185,
        188, 189, 196, 209, 211, 223, 224, 225, 231, 232, 238, 242, 245, 246, 247, 249,
        257, 276, 295, 299, 304, 305, 309, 314, 315, 317, 318, 324, 325, 330, 332, 337,
        341, 342, 345, 348, 351, 352, 356, 357, 358, 359, 362, 363, 365, 366, 367, 368,
        369, 370, 372, 373, 374, 375, 378, 379, 381, 382, 383, 384, 385, 387, 388, 389,
        390, 391, 396, 397, 398, 399, 400, 401, 403, 404, 413, 417, 418, 419, 424, 428,
        429, 431, 432, 433, 434, 449, 455, 459, 461, 463, 464, 473, 493, 512, 517, 531,
        537, 549, 550, 551, 559, 575, 593, 595, 596, 607, 610, 737, 753
    )

    private const val ODYSSEY_MAX_AUDITED_MOVE_ID = 354

    // Gen 8 National Dex NFE set (excludes Gen 9 cross-gen evolutions Primeape, Girafarig,
    // Dunsparce, Ursaring, Stantler, Bisharp, Duraludon — matching UnboundCalcInputs).
    private val cfruGen8NfeNationalDexIds: Set<Int> =
        gen1To8NfeSpeciesIds - setOf(57, 203, 206, 217, 234, 625, 884)

    // Species with same-type form/evolution ambiguity (Basculin White-Stripe, Floette Eternal)
    // that fail closed under Eviolite on CFRU Tier-B.
    private val cfruEvioliteAmbiguousNationalDexIds: Set<Int> = setOf(550, 670)

    // Audited CFRU-internal move-flag sets over cfruOrdinaryHitMoveIds (cross-checked against
    // gBattleMoves flags/+0x08 and secondaryEffectChance/+0x05 across Unbound, RR 4.10, GSC 2.7.6).
    private val cfruSheerForceMoveIds: Set<Int> = setOf(
        7, 8, 9, 34, 40, 44, 51, 52, 53, 58, 59, 60, 61, 62, 84, 85,
        93, 94, 122, 124, 126, 127, 157, 158, 161, 181, 188, 189, 196, 209, 211, 223,
        225, 231, 232, 242, 246, 247, 249, 257, 295, 299, 305, 309, 317, 318, 324, 330,
        341, 342, 352, 356, 362, 366, 367, 368, 372, 373, 374, 375, 378, 382, 383, 385,
        388, 401, 404, 413, 417, 418, 419, 424, 431, 432, 433, 434, 449, 455, 459, 463,
        464, 531, 537, 549, 550, 551, 575, 596, 607, 737
    )
    private val cfruContactMoveIds: Set<Int> = setOf(
        1, 2, 5, 7, 8, 9, 10, 17, 21, 22, 25, 33, 34, 44, 64, 65,
        98, 122, 127, 152, 158, 163, 183, 185, 209, 211, 223, 224, 231, 232, 238, 242,
        245, 249, 276, 299, 305, 309, 325, 332, 337, 342, 348, 357, 358, 363, 365, 366,
        375, 379, 382, 387, 390, 397, 398, 400, 401, 403, 417, 424, 431, 432, 433, 434,
        455, 463, 550, 559, 593, 596, 610, 753
    )
    private val cfruPunchMoveIds: Set<Int> = setOf(5, 7, 8, 9, 183, 223, 309, 325, 363, 379, 593)
    private val cfruBiteMoveIds: Set<Int> = setOf(44, 158, 242, 305, 431, 432, 433)
    private val cfruRecoilMoveIds: Set<Int> = setOf(434)
    private val cfruPulseMoveIds: Set<Int> = setOf(352, 359, 367, 370, 517)
    private val cfruSoundMoveIds: Set<Int> = setOf(304, 362, 418, 473)

    // Radical Red v4.10 ROM-audited gBattleMoves divergences inside cfruOrdinaryHitMoveIds:
    // Mud-Slap (189), Mud Bomb (385), Razor Shell (455), Night Daze (537) have secondaryEffectChance=0;
    // InfernoMarch (753) is non-contact with a 30% burn secondary effect.
    private val radicalRedNoSheerForceMoveIds: Set<Int> = setOf(189, 385, 455, 537)
    private val radicalRedNoSheerForceMoveNames: Set<String> =
        setOf("mud-slap", "mud bomb", "razor shell", "night daze")
    private const val RADICAL_RED_INFERNO_MARCH_ID = 753
    private const val CFRU_FAIRY_WIND_MOVE_ID = 461
    private const val CFRU_ABILITY_SHEER_FORCE = 92

    // Name-keyed pulse/sound/recoil sets for unhydrated ModernDataPack CFRU Tier-B requests.
    private val pulseMoveNames: Set<String> =
        setOf("water pulse", "aura sphere", "dark pulse", "dragon pulse", "origin pulse")
    private val soundMoveNames: Set<String> = setOf(
        "hyper voice", "bug buzz", "chatter", "relic song", "snarl", "disarming voice",
        "boomburst", "sparkling aria", "clanging scales", "overdrive", "eerie spell",
        "torch song", "psychic noise"
    )
    private val recoilMoveNames: Set<String> = setOf("flare blitz")

    private val cfruAllAttackerWireAbilities: Set<Int> = setOf(
        0, 37, 55, 62, 65, 66, 67, 68, 72, 73, 82, 85, 88, 91, 92, 93, 95, 96, 99,
        127, 128, 129, 147, 174, 177, 215, 236, 246, 259
    )
    private val cfruAllDefenderWireAbilities: Set<Int> = setOf(
        0, 10, 11, 18, 25, 26, 31, 47, 80, 81, 97, 98, 101, 113, 131, 148, 161,
        166, 169, 177, 246, 248, 261
    )
    private val cfruPinchAttackerAbilities: Set<Int> = setOf(65, 66, 67, 68)
    private val cfruFullHpDefenderAbilities: Set<Int> = setOf(81, 169)
    private val cfruFlagSensitiveAttackerAbilities: Set<Int> = setOf(91, 92, 93, 127, 128, 129, 246)
    private val cfruFlagSensitiveDefenderAbilities: Set<Int> = setOf(161, 246)

    private fun normalizeAbilityKey(name: String): String =
        name.trim().lowercase().replace(" ", "").replace("-", "").replace("'", "")

    private fun normalizeItemKey(name: String): String =
        name.trim().lowercase().replace("-", "").replace(" ", "")

    // Canonical Unbound/CFRU wire ability IDs keyed by normalized lowercase ability name.
    private val cfruWireAbilityByKey: Map<String, Int> = mapOf(
        "voltabsorb" to 10,
        "waterabsorb" to 11,
        "flashfire" to 18,
        "wonderguard" to 25,
        "levitate" to 26,
        "lightningrod" to 31,
        "hugepower" to 37,
        "thickfat" to 47,
        "hustle" to 55,
        "guts" to 62,
        "overgrow" to 65,
        "blaze" to 66,
        "torrent" to 67,
        "swarm" to 68,
        "transistor" to 72,
        "dragonsmaw" to 73,
        "motordrive" to 80,
        "multiscale" to 81,
        "technician" to 82,
        "sniper" to 85,
        "adaptability" to 88,
        "reckless" to 91,
        "sheerforce" to 92,
        "ironfist" to 93,
        "sandforce" to 95,
        "solarpower" to 96,
        "heatproof" to 97,
        "dryskin" to 98,
        "tintedlens" to 99,
        "filter" to 101,
        "sapsipper" to 113,
        "megalauncher" to 127,
        "toughclaws" to 128,
        "strongjaw" to 129,
        "stormdrain" to 131,
        "flareboost" to 147,
        "furcoat" to 148,
        "fluffy" to 161,
        "prismarmor" to 166,
        "shadowshield" to 169,
        "steelworker" to 174,
        "waterbubble" to 177,
        "gorillatactics" to 215,
        "neuroforce" to 236,
        "punkrock" to 246,
        "icescales" to 248,
        "purepower" to 259,
        "solidrock" to 261
    )

    private data class CfruModelledItem(
        val key: String,
        val attackerEffect: Int = CFRU_HOLD_EFFECT_NONE,
        val attackerParam: Int = 0,
        val defenderEffect: Int = CFRU_HOLD_EFFECT_NONE
    )

    private val cfruNoItem = CfruModelledItem("none")

    // Exact 47 CFRU modelled items matching tools/calc-bundler/unbound-cfru.js.
    private val cfruAllItemsByKey: Map<String, CfruModelledItem> = listOf(
        CfruModelledItem("choiceband", attackerEffect = CFRU_HOLD_EFFECT_CHOICE, attackerParam = 0),
        CfruModelledItem("choicespecs", attackerEffect = CFRU_HOLD_EFFECT_CHOICE, attackerParam = 1),
        CfruModelledItem("lifeorb", attackerEffect = CFRU_HOLD_EFFECT_LIFE_ORB),
        CfruModelledItem("muscleband", attackerEffect = CFRU_HOLD_EFFECT_MUSCLE_BAND),
        CfruModelledItem("wiseglasses", attackerEffect = CFRU_HOLD_EFFECT_WISE_GLASSES),
        CfruModelledItem("expertbelt", attackerEffect = CFRU_HOLD_EFFECT_EXPERT_BELT),
        CfruModelledItem("assaultvest", defenderEffect = CFRU_HOLD_EFFECT_ASSAULT_VEST),
        CfruModelledItem("eviolite", defenderEffect = CFRU_HOLD_EFFECT_EVIOLITE),
        CfruModelledItem("silkscarf", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 0),
        CfruModelledItem("blackbelt", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 1),
        CfruModelledItem("fistplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 1),
        CfruModelledItem("sharpbeak", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 2),
        CfruModelledItem("skyplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 2),
        CfruModelledItem("poisonbarb", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 3),
        CfruModelledItem("toxicplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 3),
        CfruModelledItem("softsand", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 4),
        CfruModelledItem("earthplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 4),
        CfruModelledItem("hardstone", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 5),
        CfruModelledItem("stoneplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 5),
        CfruModelledItem("rockincense", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 5),
        CfruModelledItem("silverpowder", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 6),
        CfruModelledItem("insectplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 6),
        CfruModelledItem("spelltag", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 7),
        CfruModelledItem("spookyplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 7),
        CfruModelledItem("metalcoat", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 8),
        CfruModelledItem("ironplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 8),
        CfruModelledItem("charcoal", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 10),
        CfruModelledItem("flameplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 10),
        CfruModelledItem("mysticwater", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 11),
        CfruModelledItem("splashplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 11),
        CfruModelledItem("seaincense", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 11),
        CfruModelledItem("waveincense", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 11),
        CfruModelledItem("miracleseed", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 12),
        CfruModelledItem("meadowplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 12),
        CfruModelledItem("roseincense", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 12),
        CfruModelledItem("magnet", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 13),
        CfruModelledItem("zapplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 13),
        CfruModelledItem("twistedspoon", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 14),
        CfruModelledItem("mindplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 14),
        CfruModelledItem("oddincense", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 14),
        CfruModelledItem("nevermeltice", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 15),
        CfruModelledItem("icicleplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 15),
        CfruModelledItem("dragonfang", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 16),
        CfruModelledItem("dracoplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 16),
        CfruModelledItem("blackglasses", attackerEffect = CFRU_HOLD_EFFECT_TYPE_BOOST, attackerParam = 17),
        CfruModelledItem("dreadplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 17),
        CfruModelledItem("pixieplate", attackerEffect = CFRU_HOLD_EFFECT_PLATE, attackerParam = 23)
    ).associateBy { it.key }

    // ROM-audited per-hack internal ability ID -> canonical Unbound wire ability ID tables.
    // Radical Red v4.10 disassembly proves ABILITY(bank) @ 0x090757D0 reads strictly u8
    // gBattleMons[bank]+0x20 (0..255) and gBaseStats @ 0x097B98EC folds Pure Power -> 37
    // (Huge Power) and Filter -> 100 (Solid Rock); 256/263 exist only in display sAbilityNames.
    private val radicalRedAbilityIdToWire: Map<Int, Int> = (
        (cfruAllAttackerWireAbilities + cfruAllDefenderWireAbilities)
            - setOf(0, 72, 73, 93, 101, 166, 169, 174, 259, 261)
        ).associateWith { it } + mapOf(
        38 to 73,   // Dragon's Maw
        100 to 261, // Solid Rock
        208 to 72,  // Transistor
        256 to 259, // Pure Power
        263 to 101  // Filter
    )
    private val gsChroniclesAbilityIdToWire: Map<Int, Int> =
        ((cfruAllAttackerWireAbilities + cfruAllDefenderWireAbilities) - 0).associateWith { it }
    private val odysseyAbilityIdToWire: Map<Int, Int> = mapOf(
        10 to 10, 11 to 11, 18 to 18, 25 to 25, 26 to 26, 37 to 37, 47 to 47, 55 to 55,
        62 to 62, 65 to 65, 66 to 66, 67 to 67, 68 to 68,
        74 to 259,  // Pure Power
        92 to 88,   // Adaptability
        98 to 85,   // Sniper
        102 to 82,  // Technician
        111 to 99,  // Tinted Lens
        112 to 101, // Filter
        117 to 261, // Solid Rock
        137 to 81,  // Multiscale
        139 to 147, // Flare Boost
        170 to 148  // Fur Coat
    )

    // ROM-audited per-hack internal gItems ID -> normalized item key tables.
    // Radical Red v4.10: 42 verified CFRU hold-effect items (129/72/29/70/71/74/92/112/119);
    // all 5 incenses (220 Sea param=10; 650/652/653/654 Odd/Rock/Rose/Wave vanilla holdEffect
    // 57/47/48/52 rather than 129) fail closed.
    private val radicalRedItemIdToKey: Map<Int, String> = mapOf(
        186 to "choiceband", 188 to "silverpowder", 199 to "metalcoat", 203 to "softsand",
        204 to "hardstone", 205 to "miracleseed", 206 to "blackglasses", 207 to "blackbelt",
        208 to "magnet", 209 to "mysticwater", 210 to "sharpbeak", 211 to "poisonbarb",
        212 to "nevermeltice", 213 to "spelltag", 214 to "twistedspoon", 215 to "charcoal",
        216 to "dragonfang", 217 to "silkscarf",
        490 to "fistplate", 491 to "skyplate", 492 to "toxicplate", 493 to "earthplate",
        494 to "stoneplate", 495 to "insectplate", 496 to "spookyplate", 497 to "ironplate",
        498 to "flameplate", 499 to "splashplate", 500 to "meadowplate", 501 to "zapplate",
        502 to "mindplate", 503 to "icicleplate", 504 to "dracoplate", 505 to "dreadplate",
        506 to "pixieplate",
        674 to "muscleband", 675 to "wiseglasses", 676 to "expertbelt", 678 to "lifeorb",
        696 to "choicespecs", 700 to "eviolite", 711 to "assaultvest"
    )
    // GS Chronicles v2.7.6: 20 verified CFRU hold-effect items (29/70/71/74/112 + 14 plates with
    // holdEffect=72 and exact CFRU type param). All 16 vanilla per-type hold-effect (42..60)
    // items (199, 203..217), Silver Powder/Sea Incense (param=10), Draco/Dread/Pixie Plate
    // (param=0), and absent items (Wise Glasses, Expert Belt, 4 incenses) fail closed.
    private val gsChroniclesItemIdToKey: Map<Int, String> = mapOf(
        186 to "choiceband", 226 to "choicespecs", 228 to "lifeorb", 231 to "assaultvest",
        232 to "eviolite",
        496 to "fistplate", 497 to "skyplate", 498 to "toxicplate", 499 to "earthplate",
        500 to "stoneplate", 501 to "insectplate", 502 to "spookyplate", 503 to "ironplate",
        504 to "flameplate", 505 to "splashplate", 506 to "meadowplate", 507 to "zapplate",
        508 to "mindplate", 509 to "icicleplate", 577 to "muscleband"
    )
    private val odysseyItemIdToKey: Map<Int, String> = mapOf(
        186 to "choiceband", 226 to "choicespecs", 229 to "lifeorb",
        232 to "assaultvest", 235 to "expertbelt"
    )

    private enum class CfruHackPolicy(
        val allowSandWeather: Boolean,
        val attackerWireAbilities: Set<Int>,
        val defenderWireAbilities: Set<Int>,
        val abilityIdToWire: Map<Int, Int>,
        val allowedItemKeys: Set<String>,
        val itemIdToKey: Map<Int, String>,
        val nfeNationalDexIds: Set<Int>
    ) {
        // Radical Red v4.10: refuses Iron Fist (30% in RR vs 20% CFRU), Steelworker/Prism Armor/
        // Shadow Shield (replaced by Zero To Hero / Tablets / Beads of Ruin), and all 5 incenses
        // (Sea Incense param=10; Odd/Rock/Rose/Wave Incense vanilla holdEffect 57/47/48/52 != 129).
        RADICAL_RED(
            allowSandWeather = true,
            attackerWireAbilities = cfruAllAttackerWireAbilities - setOf(93, 174),
            defenderWireAbilities = cfruAllDefenderWireAbilities - setOf(166, 169),
            abilityIdToWire = radicalRedAbilityIdToWire,
            allowedItemKeys = radicalRedItemIdToKey.values.toSet(),
            itemIdToKey = radicalRedItemIdToKey,
            nfeNationalDexIds = gen1To8NfeSpeciesIds
        ),

        // GS Chronicles v2.7.6: all 49 abilities match Unbound ID-for-ID; admits 20 verified CFRU
        // hold-effect items (Choice Band/Specs, Life Orb, Assault Vest, Eviolite, Muscle Band, and
        // 14 Plates with exact type param) and fails closed on vanilla holdEffect (42..60) type
        // items, absent items, and divergent-param items (Silver Powder/Sea Incense/3 Plates).
        GS_CHRONICLES(
            allowSandWeather = true,
            attackerWireAbilities = cfruAllAttackerWireAbilities,
            defenderWireAbilities = cfruAllDefenderWireAbilities,
            abilityIdToWire = gsChroniclesAbilityIdToWire,
            allowedItemKeys = gsChroniclesItemIdToKey.values.toSet(),
            itemIdToKey = gsChroniclesItemIdToKey,
            nfeNationalDexIds = cfruGen8NfeNationalDexIds
        ),

        // Pokemon Odyssey v4.1: Gen 3 FireRed engine hooks (no Sandstorm Rock SpD boost, no Gen 5+
        // Lightning Rod immunity, 6 stubbed abilities unused, Gen 3 10%/5% type-boost items, custom
        // Etrian evolutions -> Eviolite refused). Admits 23 ROM-verified abilities & 5 exact items.
        POKEMON_ODYSSEY(
            allowSandWeather = false,
            attackerWireAbilities = setOf(0, 37, 55, 62, 65, 66, 67, 68, 82, 85, 88, 99, 147, 259),
            defenderWireAbilities = setOf(0, 10, 11, 18, 25, 26, 47, 81, 101, 148, 261),
            abilityIdToWire = odysseyAbilityIdToWire,
            allowedItemKeys = odysseyItemIdToKey.values.toSet(),
            itemIdToKey = odysseyItemIdToKey,
            nfeNationalDexIds = emptySet()
        ),

        // Generic / synthetic CFRU profile (full unbound-cfru.js parity; numeric itemIds refused).
        GENERIC(
            allowSandWeather = true,
            attackerWireAbilities = cfruAllAttackerWireAbilities,
            defenderWireAbilities = cfruAllDefenderWireAbilities,
            abilityIdToWire = gsChroniclesAbilityIdToWire,
            allowedItemKeys = cfruAllItemsByKey.keys,
            itemIdToKey = emptyMap(),
            nfeNationalDexIds = cfruGen8NfeNationalDexIds
        );

        companion object {
            fun forProfile(profile: RomHackProfile): CfruHackPolicy = when {
                profile.id.equals("radical_red", ignoreCase = true) -> RADICAL_RED
                profile.id.equals("gs_chronicles", ignoreCase = true) -> GS_CHRONICLES
                profile.id.equals("pokemon_odyssey", ignoreCase = true) -> POKEMON_ODYSSEY
                else -> GENERIC
            }
        }
    }

    /** Exact 18 modern types (excludes Stellar and any unknown/custom type). */
    private val modernTypes: Set<PokemonType> = setOf(
        PokemonType.NORMAL, PokemonType.FIGHTING, PokemonType.FLYING, PokemonType.POISON,
        PokemonType.GROUND, PokemonType.ROCK, PokemonType.BUG, PokemonType.GHOST,
        PokemonType.STEEL, PokemonType.FIRE, PokemonType.WATER, PokemonType.GRASS,
        PokemonType.ELECTRIC, PokemonType.PSYCHIC, PokemonType.ICE, PokemonType.DRAGON,
        PokemonType.DARK, PokemonType.FAIRY
    )

    private val cfruTypeIds: Map<PokemonType, Int> = ((0..8) + (10..17) + 23)
        .associateBy(PokemonType::fromGbaId)

    private val natureNames = listOf(
        "Hardy", "Lonely", "Brave", "Adamant", "Naughty", "Bold", "Docile", "Relaxed",
        "Impish", "Lax", "Timid", "Hasty", "Serious", "Jolly", "Naive", "Modest", "Mild",
        "Quiet", "Bashful", "Rash", "Calm", "Gentle", "Sassy", "Careful", "Quirky"
    )

    fun isNeutralAbility(name: String?): Boolean =
        name == null || name.trim().equals("None", ignoreCase = true)

    fun isNoItem(name: String?): Boolean =
        name == null || name.trim().equals(CalcInputPreparation.NO_ITEM, ignoreCase = true)

    fun canonicalExpansionAbility(name: String?): String? =
        if (isNeutralAbility(name)) "None" else expansionAbilitiesByLowercase[name!!.trim().lowercase()]

    fun canonicalExpansionItem(name: String?): String? =
        if (isNoItem(name)) "None" else expansionItemsByLowercase[name!!.trim().lowercase()]

    /**
     * Live reads on Tier-B hacks carry an unknown ability because no per-hack gBattleMons
     * effective-ability reader is required for Tier-B. Only ABILITY may be unknown; missing
     * stat stages, status, item, or other fields still fail closed.
     */
    fun hasOnlyAssumedLiveAbilities(request: DamageCalculationRequest): Boolean {
        val live = listOf(request.attacker, request.defender).filter { it.origin == CalcInputOrigin.LIVE_READ }
        return live.isNotEmpty() &&
            live.any { CalcInputField.ABILITY in it.unknownFields } &&
            live.all { participant ->
                participant.unknownFields.all { it == CalcInputField.ABILITY } &&
                    isNeutralAbility(participant.ability) &&
                    (participant.abilityId == null || participant.abilityId == 0)
            }
    }

    fun prepareExpansion(
        profile: RomHackProfile,
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>,
        activeRomSha256: String? = null
    ): CalcExpansionTierBOperands? {
        val validated = validateCommon(
            profile = profile,
            request = request,
            maxPower = EXPANSION_MAX_POWER,
            allowSandWeather = true,
            allowExpansionModifiers = true,
            isCfru = false,
            limitations = limitations,
            activeRomSha256 = activeRomSha256
        ) ?: return null
        val attackerAbility = validated.attacker.ability
        val defenderAbility = validated.defender.ability
        val move = validated.extendedMove

        // Flash Fire on an attacker using a Fire move depends on whether Flash Fire was activated.
        // Shell Side Arm makes contact only as a physical move, which the wire operands cannot express.
        val mayBeFire = validated.moveType == PokemonType.FIRE || move?.effect == "WeatherBall"
        if ((attackerAbility == "Flash Fire" && mayBeFire) ||
            attackerAbility in unstatableAttackerAbilities ||
            defenderAbility in unstatableDefenderAbilities ||
            (attackerAbility == "Parental Bond" && move?.multiHit == null &&
                (move?.effect in parentalBondRefusedEffects ||
                    validated.moveName.trim().lowercase() in stateChangingMoves ||
                    // The first strike can inflict or cure the status Marvel Scale reads.
                    defenderAbility == "Marvel Scale")) ||
            (validated.weather in sunWeathers &&
                (mayBeCherrimSunshine(validated.attacker) || mayBeCherrimSunshine(validated.defender))) ||
            (move?.effect == "KnockOff" && validated.defender.item in knockOffRefusedItems) ||
            (validated.moveName.trim().equals(SHELL_SIDE_ARM, ignoreCase = true) &&
                (attackerAbility == "Tough Claws" || defenderAbility == "Fluffy"))
        ) {
            limitations += CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED
            return null
        }

        // HP-dependent mechanics require authoritative HP on live reads; manual defaults to full HP.
        val pinchActiveType = pinchAbilityTypes[attackerAbility]
        val readsAttackerHp = pinchActiveType == validated.moveType ||
            (pinchActiveType != null && move?.effect == "WeatherBall") ||
            attackerAbility == "Defeatist" || move?.effect == "UserHpPower" || move?.effect == "Flail"
        val readsDefenderHp = defenderAbility == "Multiscale" || defenderAbility == "Shadow Shield" ||
            move?.effect == "Brine" || move?.effect == "HalfTargetHp"
        if ((request.attacker.origin == CalcInputOrigin.LIVE_READ && readsAttackerHp && request.attacker.curHP == null) ||
            (request.defender.origin == CalcInputOrigin.LIVE_READ && readsDefenderHp && request.defender.curHP == null)
        ) {
            limitations += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            return null
        }
        // Stored Power also counts accuracy and evasion stages, which live reads do not carry.
        if (move?.effect == "StoredPower" && request.attacker.origin == CalcInputOrigin.LIVE_READ) {
            limitations += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            return null
        }

        val defenderCanEvolve = if (validated.defender.item == "Eviolite") {
            if (validated.defender.speciesId !in 1..898) {
                limitations += CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED
                return null
            }
            validated.defender.speciesId in gen1To8NfeSpeciesIds
        } else {
            null
        }

        val moveFlags = validated.expansionMoveFlags
        return CalcExpansionTierBOperands(
            level = request.attacker.level,
            power = validated.movePower,
            category = when {
                validated.isAdaptiveCategory -> "Adaptive"
                validated.isPhysical -> "Physical"
                else -> "Special"
            },
            moveType = validated.moveType.displayName,
            attack = validated.attacker.stats.attack,
            spAttack = validated.attacker.stats.spAttack,
            defense = validated.defender.stats.defense,
            spDefense = validated.defender.stats.spDefense,
            attackStage = validated.attacker.boosts.atk,
            spAttackStage = validated.attacker.boosts.spa,
            defenseStage = validated.defender.boosts.def,
            spDefenseStage = validated.defender.boosts.spd,
            attackerTypes = validated.attacker.types.map { it.displayName },
            defenderTypes = validated.defender.types.map { it.displayName },
            attackerBurned = validated.attacker.burned,
            weather = validated.weather.engineName,
            isReflect = validated.isReflect,
            isLightScreen = validated.isLightScreen,
            isCrit = request.move.isCrit,
            attackerName = validated.attacker.name,
            defenderName = validated.defender.name,
            moveName = validated.moveName,
            defenderMaxHp = validated.defender.maxHp,
            attackerAbility = validated.attacker.ability,
            defenderAbility = validated.defender.ability,
            attackerItem = validated.attacker.item,
            defenderItem = validated.defender.item,
            attackerHp = validated.attacker.curHp,
            attackerMaxHp = validated.attacker.maxHp,
            defenderHp = validated.defender.curHp,
            defenderCanEvolve = defenderCanEvolve,
            isContact = (moveFlags and FLAG_CONTACT) != 0,
            isPunch = (moveFlags and FLAG_PUNCH) != 0,
            isBite = (moveFlags and FLAG_BITE) != 0,
            isSheerForce = (moveFlags and FLAG_SHEER_FORCE) != 0,
            isRecoil = (moveFlags and FLAG_RECOIL) != 0,
            extendedOperands = extendedOperands(validated)
        )
    }

    /** Wire operands for every mechanic beyond the ordinary hit; see `EXPANSION_OPTIONAL_FIELDS`. */
    private fun extendedOperands(validated: ValidatedCommon): Map<String, Any> = buildMap {
        val attacker = validated.attacker
        val defender = validated.defender
        val move = validated.extendedMove
        val flags = validated.expansionMoveFlags
        val ignoresTargetAbility = validated.moveName.trim().equals(PHOTON_GEYSER, ignoreCase = true)

        val attackerGrounded = isGrounded(attacker, attacker.ability)
        if (validated.terrain != null) {
            val effectiveDefenderAbility =
                if (ignoresTargetAbility || attacker.ability in moldBreakerAbilities) "None" else defender.ability
            put("terrain", validated.terrain)
            put("attackerGrounded", attackerGrounded)
            put("defenderGrounded", isGrounded(defender, effectiveDefenderAbility))
        }
        put("isSound", (flags and FLAG_SOUND) != 0)
        put("isPulse", (flags and FLAG_PULSE) != 0)
        put("isSlicing", (flags and FLAG_SLICING) != 0)
        put("isBallistic", (flags and FLAG_BALLISTIC) != 0)
        put("isWind", (flags and FLAG_WIND) != 0)
        put(
            "isPriority",
            (flags and FLAG_PRIORITY) != 0 ||
                (validated.terrain == "Grassy" && attackerGrounded &&
                    validated.moveName.trim().equals("Grassy Glide", ignoreCase = true))
        )
        val normalizedMoveName = validated.moveName.trim().lowercase()
        put("thawsUser", normalizedMoveName in userThawingMoves)
        put("isStateChanging", normalizedMoveName in stateChangingMoves)
        // Unmodified speeds, which order the final modifiers; not the effective speeds of Gyro Ball.
        put("attackerRawSpeed", attacker.stats.speed)
        put("defenderRawSpeed", defender.stats.speed)
        // A holder that could be Sunshine Form was already refused where the form matters.
        if (attacker.ability == FLOWER_GIFT) put("attackerIsCherrimSunshine", false)
        if (defender.ability == FLOWER_GIFT) put("defenderIsCherrimSunshine", false)
        put("attackerStatus", attacker.status)
        put("defenderStatus", defender.status)
        if (ignoresTargetAbility) put("ignoresTargetAbility", true)
        move?.multiHit?.let { put("multiHit", it) }
        move?.effect?.let { put("moveEffect", it) }
        when (move?.effect) {
            "BodyPress" -> {
                put("attackerDefense", attacker.stats.defense)
                put("attackerDefenseStage", attacker.boosts.def)
            }
            "FoulPlay" -> {
                put("defenderAttack", defender.stats.attack)
                put("defenderAttackStage", defender.boosts.atk)
            }
            "StoredPower" -> put(
                "attackerBoostCount",
                with(attacker.boosts) { listOf(atk, def, spa, spd, spe) }.sumOf { it.coerceAtLeast(0) }
            )
        }
        speciesLockedItemHolders[attacker.item]?.let {
            put("attackerItemSpeciesMatch", attacker.name.trim().lowercase() in it)
        }
        speciesLockedItemHolders[defender.item]?.let {
            put("defenderItemSpeciesMatch", defender.name.trim().lowercase() in it)
        }
    }

    /**
     * Flower Gift boosts only Sunshine Form Cherrim, whose species ID is not verified per hack and whose
     * name is the base form's, so in sun a Cherrim holder's form cannot be established.
     */
    private fun mayBeCherrimSunshine(participant: ValidatedParticipant): Boolean =
        participant.ability == FLOWER_GIFT && participant.name.trim().startsWith("cherrim", ignoreCase = true)

    private fun isGrounded(participant: ValidatedParticipant, ability: String): Boolean =
        participant.item == "Iron Ball" ||
            !(PokemonType.FLYING in participant.types || ability == "Levitate" || participant.item == "Air Balloon")

    private fun statesAbility(input: CalcPokemonInput): Boolean =
        (input.ability != null || input.abilityId != null) && CalcInputField.ABILITY !in input.unknownFields

    private fun statesItem(input: CalcPokemonInput): Boolean =
        !input.itemOutOfDomain &&
            (input.item != null || input.itemId != null || input.unbound?.partyHeldItemId != null)

    fun prepareCfru(
        profile: RomHackProfile,
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>,
        activeRomSha256: String? = null
    ): CalcUnboundOperands? {
        val cfruPolicy = CfruHackPolicy.forProfile(profile)
        val validated = validateCommon(
            profile = profile,
            request = request,
            maxPower = CFRU_MAX_POWER,
            allowSandWeather = cfruPolicy.allowSandWeather,
            allowExpansionModifiers = false,
            isCfru = true,
            cfruPolicy = cfruPolicy,
            limitations = limitations,
            activeRomSha256 = activeRomSha256
        ) ?: return null
        val isOdyssey = cfruPolicy == CfruHackPolicy.POKEMON_ODYSSEY
        if (!validated.hasFairyType || isOdyssey) {
            if (validated.moveType == PokemonType.FAIRY ||
                PokemonType.FAIRY in validated.attacker.types ||
                PokemonType.FAIRY in validated.defender.types
            ) {
                limitations += CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED
                return null
            }
        }
        if (isOdyssey) {
            if (validated.moveId in ReviewedCfruConfigs.ODYSSEY_AETHER_MOVE_IDS ||
                validated.attacker.speciesId in ReviewedCfruConfigs.ODYSSEY_AETHER_SPECIES_IDS ||
                validated.defender.speciesId in ReviewedCfruConfigs.ODYSSEY_AETHER_SPECIES_IDS ||
                validated.defender.types.any { defType ->
                    (validated.moveType to defType) in ReviewedCfruConfigs.ODYSSEY_ALTERED_TYPE_MATCHUPS
                }
            ) {
                limitations += CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED
                return null
            }
        }
        val moveTypeId = cfruTypeIds[validated.moveType]
        val atkTypeIds = validated.attacker.types.mapNotNull(cfruTypeIds::get)
        val defTypeIds = validated.defender.types.mapNotNull(cfruTypeIds::get)
        if (moveTypeId == null || atkTypeIds.size != validated.attacker.types.size ||
            defTypeIds.size != validated.defender.types.size
        ) {
            limitations += CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED
            return null
        }

        // HP-dependent abilities require authoritative curHP on live reads; manual defaults to full HP.
        val atkAbility = validated.attacker.cfruAbilityWireId
        val defAbility = validated.defender.cfruAbilityWireId
        if (request.attacker.origin == CalcInputOrigin.LIVE_READ &&
            atkAbility in cfruPinchAttackerAbilities &&
            request.attacker.curHP == null
        ) {
            limitations += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            return null
        }
        if (request.defender.origin == CalcInputOrigin.LIVE_READ &&
            defAbility in cfruFullHpDefenderAbilities &&
            request.defender.curHP == null
        ) {
            limitations += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            return null
        }

        val weatherCode = when (validated.weather) {
            TierBWeather.NONE -> 0
            TierBWeather.RAIN -> 1
            TierBWeather.SAND -> 8
            TierBWeather.SUN -> 32
            else -> {
                limitations += CalcLimitation.FIELD_CONDITION_NOT_MODELLED
                return null
            }
        }
        val screens = (if (validated.isReflect) 1 else 0) + (if (validated.isLightScreen) 2 else 0)
        val atkItem = validated.attacker.cfruItem
        val defItem = validated.defender.cfruItem
        val values = linkedMapOf(
            "level" to request.attacker.level,
            "power" to validated.movePower,
            "category" to if (validated.isPhysical) 0 else 1,
            "move_type" to moveTypeId,
            "attack" to validated.attacker.stats.attack,
            "sp_attack" to validated.attacker.stats.spAttack,
            "defense" to validated.defender.stats.defense,
            "sp_defense" to validated.defender.stats.spDefense,
            "attack_stage" to (validated.attacker.boosts.atk + 6),
            "sp_attack_stage" to (validated.attacker.boosts.spa + 6),
            "defense_stage" to (validated.defender.boosts.def + 6),
            "sp_defense_stage" to (validated.defender.boosts.spd + 6),
            "attacker_type_1" to atkTypeIds.first(),
            "attacker_type_2" to atkTypeIds.last(),
            "defender_type_1" to defTypeIds.first(),
            "defender_type_2" to defTypeIds.last(),
            "attacker_status" to if (validated.attacker.burned) 16 else 0,
            "weather" to weatherCode,
            "screens" to screens,
            "critical" to if (request.move.isCrit) 1 else 0,
            "attacker_ability" to atkAbility,
            "defender_ability" to defAbility,
            "attacker_hold_effect" to atkItem.attackerEffect,
            "defender_hold_effect" to defItem.defenderEffect
        )

        // gBattleMoves[461] ("Fairy Wind") in Unbound, Radical Red 4.10, and GS Chronicles 2.7.6
        // carries effect=0 (EFFECT_HIT) alongside a stray secondaryEffectChance=30; fail closed
        // under Sheer Force rather than assuming whether a build gates on effect vs chance.
        val normalizedMoveName = validated.moveName.trim().lowercase()
        if (atkAbility == CFRU_ABILITY_SHEER_FORCE &&
            ((validated.isHydratedRomPack && validated.moveId == CFRU_FAIRY_WIND_MOVE_ID) ||
                normalizedMoveName == "fairy wind")
        ) {
            limitations += CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED
            return null
        }

        if (atkAbility in cfruFlagSensitiveAttackerAbilities ||
            defAbility in cfruFlagSensitiveDefenderAbilities
        ) {
            values["move_flags"] = computeCfruMoveFlags(
                cfruPolicy = cfruPolicy,
                isHydratedRomPack = validated.isHydratedRomPack,
                moveId = validated.moveId,
                normalizedMoveName = normalizedMoveName,
                expansionMoveFlags = validated.expansionMoveFlags
            )
        }
        if (atkItem.attackerEffect == CFRU_HOLD_EFFECT_CHOICE ||
            atkItem.attackerEffect == CFRU_HOLD_EFFECT_PLATE ||
            atkItem.attackerEffect == CFRU_HOLD_EFFECT_TYPE_BOOST
        ) {
            values["attacker_item_param"] = atkItem.attackerParam
        }
        if (atkAbility in cfruPinchAttackerAbilities) {
            values["attacker_pinch_active"] =
                if (validated.attacker.curHp * 3 <= validated.attacker.maxHp) 1 else 0
        }
        if (defAbility in cfruFullHpDefenderAbilities) {
            values["defender_full_hp"] =
                if (validated.defender.curHp == validated.defender.maxHp) 1 else 0
        }
        if (defItem.defenderEffect == CFRU_HOLD_EFFECT_EVIOLITE) {
            val canEvolve = resolveCfruDefenderCanEvolve(
                cfruPolicy = cfruPolicy,
                isHydratedRomPack = validated.isHydratedRomPack,
                defenderSpecies = validated.defender.species,
                defenderTypes = validated.defender.types
            )
            if (canEvolve == null) {
                limitations += CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED
                return null
            }
            values["defender_can_evolve"] = if (canEvolve) 1 else 0
        }

        return CalcUnboundOperands(
            values = values,
            attackerName = validated.attacker.name,
            defenderName = validated.defender.name,
            moveName = validated.moveName,
            defenderMaxHp = validated.defender.maxHp
        )
    }

    private fun computeCfruMoveFlags(
        cfruPolicy: CfruHackPolicy,
        isHydratedRomPack: Boolean,
        moveId: Int,
        normalizedMoveName: String,
        expansionMoveFlags: Int
    ): Int {
        var flags = 0
        if (isHydratedRomPack) {
            if (moveId in cfruSheerForceMoveIds) flags = flags or CFRU_MOVE_FLAG_SHEER_FORCE
            if (moveId in cfruContactMoveIds) flags = flags or CFRU_MOVE_FLAG_CONTACT
            if (moveId in cfruPunchMoveIds) flags = flags or CFRU_MOVE_FLAG_PUNCH
            if (moveId in cfruBiteMoveIds) flags = flags or CFRU_MOVE_FLAG_BITE
            if (moveId in cfruRecoilMoveIds) flags = flags or CFRU_MOVE_FLAG_RECOIL
            if (moveId in cfruPulseMoveIds) flags = flags or CFRU_MOVE_FLAG_PULSE
            if (moveId in cfruSoundMoveIds) flags = flags or CFRU_MOVE_FLAG_SOUND
            if (cfruPolicy == CfruHackPolicy.RADICAL_RED) {
                if (moveId in radicalRedNoSheerForceMoveIds) {
                    flags = flags and CFRU_MOVE_FLAG_SHEER_FORCE.inv()
                }
                if (moveId == RADICAL_RED_INFERNO_MARCH_ID) {
                    flags = (flags and CFRU_MOVE_FLAG_CONTACT.inv()) or CFRU_MOVE_FLAG_SHEER_FORCE
                }
            }
        } else {
            if ((expansionMoveFlags and FLAG_SHEER_FORCE) != 0) flags = flags or CFRU_MOVE_FLAG_SHEER_FORCE
            if ((expansionMoveFlags and FLAG_CONTACT) != 0) flags = flags or CFRU_MOVE_FLAG_CONTACT
            if ((expansionMoveFlags and FLAG_PUNCH) != 0) flags = flags or CFRU_MOVE_FLAG_PUNCH
            if ((expansionMoveFlags and FLAG_BITE) != 0) flags = flags or CFRU_MOVE_FLAG_BITE
            if (normalizedMoveName in recoilMoveNames) flags = flags or CFRU_MOVE_FLAG_RECOIL
            if (normalizedMoveName in pulseMoveNames) flags = flags or CFRU_MOVE_FLAG_PULSE
            if (normalizedMoveName in soundMoveNames) flags = flags or CFRU_MOVE_FLAG_SOUND
            if (cfruPolicy == CfruHackPolicy.RADICAL_RED &&
                normalizedMoveName in radicalRedNoSheerForceMoveNames
            ) {
                flags = flags and CFRU_MOVE_FLAG_SHEER_FORCE.inv()
            }
        }
        return flags
    }

    private fun resolveCfruDefenderCanEvolve(
        cfruPolicy: CfruHackPolicy,
        isHydratedRomPack: Boolean,
        defenderSpecies: SpeciesInfo,
        defenderTypes: List<PokemonType>
    ): Boolean? {
        if (cfruPolicy.nfeNationalDexIds.isEmpty()) return null
        val canonical = SpeciesDatabase.getByName(defenderSpecies.name) ?: return null
        if (canonical.id !in 1..898 || canonical.id in cfruEvioliteAmbiguousNationalDexIds) return null
        // On hydrated CFRU ROM packs (or observed-type overrides), regional/alternate forms can
        // share the base display name; require identical base typing so e.g. Galarian Corsola /
        // Hisuian Sneasel fail closed instead of inheriting base-form NFE status.
        val canonicalTypes = listOfNotNull(canonical.type1, canonical.type2)
        if ((isHydratedRomPack && (defenderSpecies.type1 != canonical.type1 || defenderSpecies.type2 != canonical.type2)) ||
            defenderTypes != canonicalTypes
        ) {
            return null
        }
        return canonical.id in cfruPolicy.nfeNationalDexIds
    }

    private fun resolveExpansionAbility(
        input: CalcPokemonInput,
        profile: RomHackProfile
    ): String? {
        val numericId = input.abilityId ?: return canonicalExpansionAbility(input.ability)
        if (numericId == 0) {
            return if (isNeutralAbility(input.ability)) "None" else null
        }
        // Pokémon Lazarus v2.0 replaces ability ID 47 (Thick Fat) with custom "Thick Layers".
        if (numericId == 47 && profile.id.equals("pokemon_lazarus", ignoreCase = true)) {
            return null
        }
        val mapped = expansionAbilityIdToName[numericId] ?: return null
        if (!isNeutralAbility(input.ability) && canonicalExpansionAbility(input.ability) != mapped) {
            return null
        }
        return mapped
    }

    private fun resolveExpansionItem(
        input: CalcPokemonInput,
        observed: CalcUnboundParticipant?,
        pack: com.dualdex.pokemon.GameDataPack
    ): String? {
        if (input.itemOutOfDomain) return null
        val observedId = observed?.partyHeldItemId
        val inputId = input.itemId
        if (inputId != null && observedId != null && inputId != observedId) {
            return null
        }
        val numericId = inputId ?: observedId ?: return canonicalExpansionItem(input.item)
        if (numericId == 0) {
            return if (isNoItem(input.item)) "None" else null
        }
        val hydratedName = when (pack) {
            is RuntimeRomDataPack -> pack.getItemName(numericId)
            is com.dualdex.pokemon.rowe.RoweDataPack -> pack.getItemName(numericId)
            else -> null
        } ?: return null
        val mapped = expansionItemsByNormalizedKey[normalizeItemKey(hydratedName)]
            ?.takeUnless { it == "None" }
            ?: return null
        if (!isNoItem(input.item)) {
            val named = canonicalExpansionItem(input.item) ?: return null
            if (named != mapped) return null
        }
        return mapped
    }

    private fun resolveCfruAbility(
        input: CalcPokemonInput,
        cfruPolicy: CfruHackPolicy,
        isAttacker: Boolean
    ): Int? {
        val allowedWireIds = if (isAttacker) {
            cfruPolicy.attackerWireAbilities
        } else {
            cfruPolicy.defenderWireAbilities
        }
        val namedWireId = if (isNeutralAbility(input.ability)) {
            0
        } else {
            cfruWireAbilityByKey[normalizeAbilityKey(input.ability!!)] ?: return null
        }
        val numericId = input.abilityId
        val resolvedWireId = when {
            numericId == null -> namedWireId
            numericId == 0 -> if (!isNeutralAbility(input.ability)) return null else 0
            else -> {
                val mapped = cfruPolicy.abilityIdToWire[numericId] ?: return null
                if (!isNeutralAbility(input.ability) && namedWireId != mapped) return null
                mapped
            }
        }
        return resolvedWireId.takeIf { it in allowedWireIds }
    }

    private fun resolveCfruItem(
        input: CalcPokemonInput,
        cfruPolicy: CfruHackPolicy
    ): CfruModelledItem? {
        if (input.itemOutOfDomain) return null
        val observedId = input.unbound?.partyHeldItemId
        val inputId = input.itemId
        if (inputId != null && observedId != null && inputId != observedId) {
            return null
        }
        val numericId: Int? = inputId ?: observedId
        val namedKey = if (isNoItem(input.item)) null else normalizeItemKey(input.item!!)
        val resolvedKey = when {
            numericId == null -> namedKey ?: return cfruNoItem
            numericId == 0 -> if (namedKey != null) return null else return cfruNoItem
            else -> {
                val mappedKey = cfruPolicy.itemIdToKey[numericId] ?: return null
                if (namedKey != null && namedKey != mappedKey) return null
                mappedKey
            }
        }
        if (resolvedKey !in cfruPolicy.allowedItemKeys) return null
        return cfruAllItemsByKey[resolvedKey]
    }

    private enum class TierBWeather(val engineName: String, val isExtended: Boolean = false) {
        NONE("None"), RAIN("Rain"), SUN("Sun"), SAND("Sand"),
        SNOW("Snow", isExtended = true),
        HAIL("Hail", isExtended = true),
        HARSH_SUNLIGHT("Harsh Sunlight", isExtended = true),
        HEAVY_RAIN("Heavy Rain", isExtended = true),
        STRONG_WINDS("Strong Winds", isExtended = true)
    }

    private data class ValidatedParticipant(
        val species: SpeciesInfo,
        val speciesId: Int,
        val name: String,
        val stats: CalcRawStats,
        val maxHp: Int,
        val curHp: Int,
        val types: List<PokemonType>,
        val boosts: StatBlock,
        val status: String,
        val ability: String,
        val item: String,
        val cfruAbilityWireId: Int = 0,
        val cfruItem: CfruModelledItem = cfruNoItem
    ) {
        val burned: Boolean get() = status == "Burn"
    }

    private data class ValidatedCommon(
        val attacker: ValidatedParticipant,
        val defender: ValidatedParticipant,
        val moveId: Int,
        val moveName: String,
        val movePower: Int,
        val moveType: PokemonType,
        val isPhysical: Boolean,
        val isAdaptiveCategory: Boolean,
        val expansionMoveFlags: Int,
        val extendedMove: ExtendedMove?,
        val isHydratedRomPack: Boolean,
        val hasFairyType: Boolean,
        val weather: TierBWeather,
        val terrain: String?,
        val isReflect: Boolean,
        val isLightScreen: Boolean
    )

    private fun validateCommon(
        profile: RomHackProfile,
        request: DamageCalculationRequest,
        maxPower: Int,
        allowSandWeather: Boolean,
        allowExpansionModifiers: Boolean,
        isCfru: Boolean,
        cfruPolicy: CfruHackPolicy? = null,
        limitations: MutableSet<CalcLimitation>,
        activeRomSha256: String? = null
    ): ValidatedCommon? {
        fun refuse(reason: CalcLimitation): Nothing? {
            limitations += reason
            return null
        }

        if (profile.customSpecies.isNotEmpty()) {
            return refuse(CalcLimitation.SPECIES_NOT_IN_PINNED_DATA)
        }

        if (request.field.gameType != CalcGameTypes.SINGLES) {
            return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        }

        // Every mechanic beyond the ordinary hit interacts with abilities (weather suppression, stat and
        // type overrides, immunities), so it is admitted only when neither ability is an assumption.
        val abilitiesStated = allowExpansionModifiers &&
            statesAbility(request.attacker) && statesAbility(request.defender)

        // Terrain additionally needs both items: Air Balloon and Iron Ball decide grounding. No live
        // reader decodes terrain, so on a live request the value can only be the caller's and could
        // contradict the observed field.
        val terrain = request.field.terrain?.takeUnless { it.isBlank() }
        val hasLiveParticipant = request.attacker.origin == CalcInputOrigin.LIVE_READ ||
            request.defender.origin == CalcInputOrigin.LIVE_READ
        if (terrain != null && (terrain !in terrains || hasLiveParticipant || !abilitiesStated ||
                !statesItem(request.attacker) || !statesItem(request.defender))
        ) {
            return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        }

        val weather = when (request.field.weather) {
            null -> TierBWeather.NONE
            "Rain" -> TierBWeather.RAIN
            "Sun" -> TierBWeather.SUN
            "Sand" -> if (allowSandWeather) TierBWeather.SAND else return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
            else -> extendedWeathers[request.field.weather]?.takeIf { abilitiesStated }
                ?: return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        }

        val pack = GameDataPackRegistry.getForProfile(profile, activeRomSha256)
        val isHydratedRomPack = pack is RuntimeRomDataPack
        val move = pack.getMoveByName(request.move.name)
            ?: return refuse(CalcLimitation.MOVE_NOT_IN_PINNED_DATA)
        if (request.attacker.unbound?.liveMoveIds?.let { move.id !in it } == true) {
            return refuse(CalcLimitation.MOVE_NOT_IN_PINNED_DATA)
        }

        // Strictly gate on the reviewed ordinary single-hit allowlist and verified move category;
        // status, unverified-category, zero-power, variable-power, multi-hit, defense-swap, recoil,
        // and unreviewed moves fail closed. Hydrated CFRU ROM packs use CFRU-internal move IDs
        // (distinct from National/Expansion IDs), and Odyssey custom moves (>= 355) are refused.
        val normalizedMoveName = move.name.trim().lowercase()
        val ordinaryMoveFlags = expansionOrdinaryMoveFlagsByName[normalizedMoveName]
        val isAdaptiveCategory = allowExpansionModifiers && isAdaptiveCategory(pack, move.id, normalizedMoveName)
        val extendedMove = extendedMovesByName[normalizedMoveName]
            ?.takeIf { abilitiesStated && isExtendedMoveStated(it, normalizedMoveName, isAdaptiveCategory, request) }
        val allowedMoveIds = if (isCfru && isHydratedRomPack) cfruOrdinaryHitMoveIds else ordinaryHitMoveIds
        val isOdysseyCustomMove = isCfru &&
            profile.id.equals("pokemon_odyssey", ignoreCase = true) &&
            move.id > ODYSSEY_MAX_AUDITED_MOVE_ID
        val moveAllowed = if (allowExpansionModifiers) {
            ordinaryMoveFlags != null || extendedMove != null
        } else {
            !isOdysseyCustomMove && move.id in allowedMoveIds
        }
        val hasPlaceholderPower = extendedMove?.effect in placeholderPowerEffects
        if (!moveAllowed || (!move.categoryVerified && !isAdaptiveCategory) ||
            move.category == MoveCategory.STATUS || (move.power !in 2..maxPower && !hasPlaceholderPower)
        ) {
            return refuse(CalcLimitation.TIER_B_MOVE_NOT_MODELLED)
        }
        if (move.type !in modernTypes) {
            return refuse(CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED)
        }

        val attacker = validateParticipant(
            input = request.attacker,
            profile = profile,
            pack = pack,
            allowExpansionModifiers = allowExpansionModifiers,
            cfruPolicy = cfruPolicy,
            isAttacker = true,
            allowNonBurnStatus = abilitiesStated,
            limitations = limitations
        )
        val defender = validateParticipant(
            input = request.defender,
            profile = profile,
            pack = pack,
            allowExpansionModifiers = allowExpansionModifiers,
            cfruPolicy = cfruPolicy,
            isAttacker = false,
            allowNonBurnStatus = abilitiesStated,
            limitations = limitations
        )
        if (attacker == null || defender == null) return null

        val side = request.field.defenderSide
        return ValidatedCommon(
            attacker = attacker,
            defender = defender,
            moveId = move.id,
            moveName = move.name,
            movePower = if (hasPlaceholderPower) 1 else move.power,
            moveType = move.type,
            isPhysical = move.category == MoveCategory.PHYSICAL,
            isAdaptiveCategory = isAdaptiveCategory,
            expansionMoveFlags = extendedMove?.flags
                ?: ((ordinaryMoveFlags ?: 0) or (expansionMoveClassFlagsByName[normalizedMoveName] ?: 0)),
            extendedMove = extendedMove,
            isHydratedRomPack = isHydratedRomPack,
            hasFairyType = pack.hasFairyType,
            weather = weather,
            terrain = terrain,
            isReflect = side?.isReflect == true,
            isLightScreen = side?.isLightScreen == true
        )
    }

    /**
     * The higher staged attacking stat picks the category: R.O.W.E. moves with gBattleMoves split == 3,
     * and Photon Geyser on the upstream-derived packs (R.O.W.E. marks its own moves through the split).
     */
    private fun isAdaptiveCategory(
        pack: com.dualdex.pokemon.GameDataPack,
        moveId: Int,
        normalizedMoveName: String
    ): Boolean = if (RoweDataPack.isRowePack(pack)) {
        RoweDataPack.isAdaptiveCategoryMove(pack, moveId)
    } else {
        normalizedMoveName == PHOTON_GEYSER
    }

    /** True when [request] states everything [move] reads beyond the participants' abilities. */
    private fun isExtendedMoveStated(
        move: ExtendedMove,
        normalizedMoveName: String,
        isAdaptiveCategory: Boolean,
        request: DamageCalculationRequest
    ): Boolean = when {
        // Upstream Shell Side Arm picks its category from projected damage with a random tie; only
        // R.O.W.E.'s split == 3 rule is modelled.
        normalizedMoveName == PHOTON_GEYSER || normalizedMoveName == SEASONAL_BEAM ||
            normalizedMoveName == SHELL_SIDE_ARM -> isAdaptiveCategory
        move.effect == "KnockOff" -> statesItem(request.defender)
        // Loaded Dice raises the minimum strike count of a two-to-five-hit move.
        move.effect == "Acrobatics" || move.multiHit == "TwoToFive" -> statesItem(request.attacker)
        else -> true
    }

    private fun validateParticipant(
        input: CalcPokemonInput,
        profile: RomHackProfile,
        pack: com.dualdex.pokemon.GameDataPack,
        allowExpansionModifiers: Boolean,
        cfruPolicy: CfruHackPolicy?,
        isAttacker: Boolean,
        allowNonBurnStatus: Boolean,
        limitations: MutableSet<CalcLimitation>
    ): ValidatedParticipant? {
        fun refuse(reason: CalcLimitation): Nothing? {
            limitations += reason
            return null
        }

        val observed = input.unbound
        val isLive = input.origin == CalcInputOrigin.LIVE_READ
        if (isLive && (input.boosts == null ||
                input.unknownFields.any { it != CalcInputField.ABILITY })
        ) {
            return refuse(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
        }

        val species = if (observed != null) {
            val byId = pack.getSpecies(observed.speciesId)
            if (byId == null || !byId.name.equals(input.species.trim(), ignoreCase = true)) {
                return refuse(CalcLimitation.SPECIES_NOT_IN_PINNED_DATA)
            }
            byId
        } else {
            pack.getSpeciesByName(input.species)
                ?: return refuse(CalcLimitation.SPECIES_NOT_IN_PINNED_DATA)
        }

        if (input.level !in CalcCapabilityPolicy.LEVEL_RANGE) {
            return refuse(CalcLimitation.LEVEL_OUT_OF_RANGE)
        }

        val boosts = input.boosts ?: StatBlock()
        if (boosts.hp != 0 ||
            listOf(boosts.atk, boosts.def, boosts.spa, boosts.spd, boosts.spe)
                .any { it !in CalcCapabilityPolicy.BOOST_RANGE }
        ) {
            return refuse(CalcLimitation.BOOSTS_OUT_OF_RANGE)
        }

        val types = observed?.types ?: listOfNotNull(species.type1, species.type2)
        if (types.size !in 1..2 || types.any { it !in modernTypes }) {
            return refuse(CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED)
        }

        val (stats, maxHp) = if (observed != null) {
            observed.stats to observed.maxHp
        } else {
            computeStats(input, species) ?: return refuse(CalcLimitation.STAT_VALUES_OUT_OF_RANGE)
        }
        if (listOf(stats.attack, stats.spAttack, stats.defense, stats.spDefense, maxHp)
                .any { it !in 1..999 } ||
            (allowExpansionModifiers && stats.speed !in 1..999) ||
            (input.curHP != null && input.curHP !in 1..maxHp)
        ) {
            return refuse(CalcLimitation.STAT_VALUES_OUT_OF_RANGE)
        }

        // statusNameOfWord names only exact encodings. CFRU never sets allowNonBurnStatus, so its raw
        // word can only be 0 or 16.
        val observedStatus = observed?.partyStatus
        if (observedStatus != null && CalcInputPreparation.statusNameOfWord(observedStatus) != input.status) {
            return refuse(CalcLimitation.STATUS_NOT_MODELLED)
        }
        val status = if (input.status == null) "None" else statusNames[input.status]
        if (status == null || (status != "None" && status != "Burn" && !allowNonBurnStatus)) {
            return refuse(CalcLimitation.STATUS_NOT_MODELLED)
        }

        val canonicalAbility: String
        val canonicalItem: String
        var cfruAbilityWireId = 0
        var cfruItem = cfruNoItem
        if (allowExpansionModifiers) {
            canonicalAbility = resolveExpansionAbility(input, profile)
                ?: return refuse(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED)
            canonicalItem = resolveExpansionItem(input, observed, pack)
                ?: return refuse(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED)
        } else if (cfruPolicy != null) {
            cfruAbilityWireId = resolveCfruAbility(input, cfruPolicy, isAttacker)
                ?: return refuse(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED)
            cfruItem = resolveCfruItem(input, cfruPolicy)
                ?: return refuse(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED)
            canonicalAbility = input.ability?.trim().takeUnless { it.isNullOrEmpty() } ?: "None"
            canonicalItem = input.item?.trim().takeUnless { it.isNullOrEmpty() } ?: "None"
        } else {
            if (!isNeutralAbility(input.ability) || (input.abilityId != null && input.abilityId != 0)) {
                return refuse(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED)
            }
            if (input.itemOutOfDomain || !isNoItem(input.item) ||
                (input.itemId != null && input.itemId != 0) ||
                (observed?.partyHeldItemId != null && observed.partyHeldItemId != 0)
            ) {
                return refuse(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED)
            }
            canonicalAbility = "None"
            canonicalItem = "None"
        }

        return ValidatedParticipant(
            species = species,
            speciesId = species.id,
            name = species.name,
            stats = stats,
            maxHp = maxHp,
            curHp = input.curHP ?: maxHp,
            types = types,
            boosts = boosts,
            status = status,
            ability = canonicalAbility,
            item = canonicalItem,
            cfruAbilityWireId = cfruAbilityWireId,
            cfruItem = cfruItem
        )
    }

    private fun computeStats(input: CalcPokemonInput, species: SpeciesInfo): Pair<CalcRawStats, Int>? {
        val nature = natureNames.indexOfFirst { it.equals(input.nature ?: "Hardy", ignoreCase = true) }
        val ivs = input.ivs ?: StatBlock(31, 31, 31, 31, 31, 31)
        val evs = input.evs ?: StatBlock()
        if (nature < 0 ||
            listOf(ivs.hp, ivs.atk, ivs.def, ivs.spa, ivs.spd, ivs.spe)
                .any { it !in CalcCapabilityPolicy.IV_RANGE } ||
            listOf(evs.hp, evs.atk, evs.def, evs.spa, evs.spd, evs.spe)
                .any { it !in CalcCapabilityPolicy.EV_RANGE }
        ) return null

        fun scaled(base: Int, iv: Int, ev: Int): Int = (2 * base + iv + ev / 4) * input.level / 100
        fun stat(base: Int, iv: Int, ev: Int, index: Int): Int {
            val raised = nature / 5
            val lowered = nature % 5
            val modifier = if (raised == lowered) 100 else when (index) {
                raised -> 110
                lowered -> 90
                else -> 100
            }
            return (scaled(base, iv, ev) + 5) * modifier / 100
        }

        val hp = if (species.baseHP == 1) 1 else scaled(species.baseHP, ivs.hp, evs.hp) + input.level + 10
        return CalcRawStats(
            attack = stat(species.baseAtk, ivs.atk, evs.atk, 0),
            defense = stat(species.baseDef, ivs.def, evs.def, 1),
            speed = stat(species.baseSpe, ivs.spe, evs.spe, 2),
            spAttack = stat(species.baseSpA, ivs.spa, evs.spa, 3),
            spDefense = stat(species.baseSpD, ivs.spd, evs.spd, 4)
        ) to hp
    }
}
