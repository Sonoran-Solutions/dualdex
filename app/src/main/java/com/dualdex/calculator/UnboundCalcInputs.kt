package com.dualdex.calculator

import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesDatabase
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.pokemon.unbound.UnboundSpeciesTable
import com.dualdex.romhack.RomHackProfile
import org.json.JSONObject

/** Numeric CFRU operands produced by the exact-ROM capability policy. */
class CalcUnboundOperands internal constructor(
    private val values: Map<String, Int>,
    private val attackerName: String,
    private val defenderName: String,
    private val moveName: String,
    private val defenderMaxHp: Int,
    private val gameType: String = CalcGameTypes.SINGLES
) {
    internal fun toJson(): JSONObject = JSONObject()
        .put("typeSystem", UnboundCalcInputs.TYPE_SYSTEM)
        .put("field", JSONObject().put("gameType", gameType))
        .put("unbound", JSONObject(values))
        .put("display", JSONObject()
            .put("attackerName", attackerName)
            .put("defenderName", defenderName)
            .put("moveName", moveName)
            .put("defenderMaxHP", defenderMaxHp))
}

/**
 * Battle state that [DamageCalculationRequest] has no field for. Null always means "not observed":
 * a mechanic that needs an unobserved value is refused, never assumed inactive.
 *
 * Supplying a context is also what opts a request in to terrain, Hail, Doubles, and the
 * state-dependent or multi-hit moves; without one the adapter admits plain Singles hits only.
 */
internal data class UnboundBattleContext(
    /** Grounded state during this hit, i.e. after any Mold Breaker effect on the target's Levitate. */
    val attackerGrounded: Boolean? = null,
    val defenderGrounded: Boolean? = null,
    /** Required for a Doubles request and rejected on a Singles one. */
    val doubles: UnboundDoublesState? = null,
    val attackerTailwind: Boolean? = null,
    val defenderTailwind: Boolean? = null,
    /** Effective weight in hectograms, after Heavy Metal, Light Metal, and Autotomize. */
    val attackerWeight: Int? = null,
    val defenderWeight: Int? = null,
    /** Stat stages (-6..6) that [StatBlock] lacks; Stored Power and Power Trip count them. */
    val attackerAccuracyStage: Int? = null,
    val attackerEvasionStage: Int? = null,
    /** Whether Knock Off could take the target's item (false for a wild attacker on the player). */
    val defenderItemRemovable: Boolean? = null,
    /** The target has already acted this turn (Analytic). */
    val defenderAlreadyMoved: Boolean? = null,
    /** The target switched in this turn (Stakeout). */
    val stakeoutActive: Boolean? = null,
    val flashFireActive: Boolean? = null,
    val slowStartActive: Boolean? = null,
    /** Current Metronome item bonus: 0, 20, 40, 60, 80, or 100. */
    val metronomePercent: Int? = null
)

/**
 * Doubles state. Every value must be observed, so none has a default. A null partner ability means
 * that no living partner is on that side; it does not mean the ability is unknown.
 */
internal data class UnboundDoublesState(
    val helpingHand: Boolean,
    val attackerPartnerAbilityId: Int?,
    val defenderPartnerAbilityId: Int?
)

/** Adapts reviewed operands to the bounded schema in unbound-cfru.js. */
internal object UnboundCalcInputs {
    const val TYPE_SYSTEM = "unbound_cfru"

    private const val MOVE_FLAG_SHEER_FORCE = 1 shl 0
    private const val MOVE_FLAG_CONTACT = 1 shl 1
    private const val MOVE_FLAG_PUNCH = 1 shl 2
    private const val MOVE_FLAG_BITE = 1 shl 3
    private const val MOVE_FLAG_RECOIL = 1 shl 4
    private const val MOVE_FLAG_PULSE = 1 shl 5
    private const val MOVE_FLAG_SOUND = 1 shl 6
    private const val MOVE_FLAG_CHANGES_STATS = 1 shl 7
    private const val MOVE_FLAG_THAWS_USER = 1 shl 8

    private const val TERRAIN_GRASSY = 2
    private const val GROUND_TYPE = 4
    private val WEIGHT_RANGE = 1..99_999

    private const val HOLD_EFFECT_NONE = 0
    private const val HOLD_EFFECT_CHOICE = 29      // param: 0 = Choice Band, 1 = Choice Specs (Unbound gItems[176/177])
    private const val HOLD_EFFECT_SOUL_DEW = 34
    private const val HOLD_EFFECT_DEEP_SEA_TOOTH = 35
    private const val HOLD_EFFECT_DEEP_SEA_SCALE = 36
    private const val HOLD_EFFECT_LIGHT_BALL = 45
    private const val HOLD_EFFECT_THICK_CLUB = 65
    private const val HOLD_EFFECT_ASSAULT_VEST = 70
    private const val HOLD_EFFECT_EVIOLITE = 71    // Unbound gItems[495]
    private const val HOLD_EFFECT_PLATE = 72       // param: CFRU type ID (Unbound Plates gItems[496..512])
    private const val HOLD_EFFECT_LIFE_ORB = 74
    private const val HOLD_EFFECT_EXPERT_BELT = 92
    private const val HOLD_EFFECT_GEM = 94         // param: CFRU type ID (Unbound gItems[590..607])
    private const val HOLD_EFFECT_RESIST_BERRY = 95 // param: CFRU type ID (Unbound gItems[539..555, 560])
    private const val HOLD_EFFECT_METRONOME = 111
    private const val HOLD_EFFECT_MUSCLE_BAND = 112
    private const val HOLD_EFFECT_WISE_GLASSES = 119
    private const val HOLD_EFFECT_TYPE_BOOST = 129 // param: CFRU type ID (Unbound type-boost/Incense)

    // MOVE_KIND in unbound-cfru.js: the damage rule that makes a move more than a plain hit.
    private const val KIND_ORDINARY = 0
    private const val KIND_FIXED_DAMAGE = 1
    private const val KIND_LEVEL_DAMAGE = 2
    private const val KIND_HALF_TARGET_HP = 3
    private const val KIND_HITS_DEFENSE = 4
    private const val KIND_BODY_PRESS = 5
    private const val KIND_FOUL_PLAY = 6
    private const val KIND_PHOTON_GEYSER = 7
    private const val KIND_IGNORES_DEFENSE_STAGES = 8
    private const val KIND_KNOCK_OFF = 9
    private const val KIND_ACROBATICS = 10
    private const val KIND_HP_SCALED = 11
    private const val KIND_LOW_HP = 12
    private const val KIND_FACADE = 13
    private const val KIND_BRINE = 14
    private const val KIND_VENOSHOCK = 15
    private const val KIND_HEX = 16
    private const val KIND_TARGET_WEIGHT = 17
    private const val KIND_WEIGHT_RATIO = 18
    private const val KIND_GYRO_BALL = 19
    private const val KIND_ELECTRO_BALL = 20
    private const val KIND_BOOST_COUNT = 21
    private const val KIND_WEATHER_BALL = 22
    private const val KIND_FREEZE_DRY = 23
    private const val KIND_FLYING_PRESS = 24
    private const val KIND_BREAKS_SCREENS = 25
    private const val KIND_SOLAR_BEAM = 26
    private const val KIND_EARTHQUAKE = 27

    // Unbound internal move ID -> damage rule. Admitted only with an UnboundBattleContext.
    internal val specialMoveKinds: Map<Int, Int> = mapOf(
        49 to KIND_FIXED_DAMAGE, 82 to KIND_FIXED_DAMAGE,       // Sonic Boom, Dragon Rage
        69 to KIND_LEVEL_DAMAGE, 101 to KIND_LEVEL_DAMAGE,      // Seismic Toss, Night Shade
        162 to KIND_HALF_TARGET_HP,                             // Super Fang
        502 to KIND_HITS_DEFENSE, 528 to KIND_HITS_DEFENSE,     // Psyshock, Psystrike
        548 to KIND_HITS_DEFENSE,                               // Secret Sword
        692 to KIND_BODY_PRESS, 535 to KIND_FOUL_PLAY, 662 to KIND_PHOTON_GEYSER,
        507 to KIND_IGNORES_DEFENSE_STAGES, 543 to KIND_IGNORES_DEFENSE_STAGES, // Chip Away, Sacred Sword
        282 to KIND_KNOCK_OFF, 440 to KIND_ACROBATICS,
        284 to KIND_HP_SCALED, 323 to KIND_HP_SCALED, 740 to KIND_HP_SCALED, // Eruption, Water Spout, Dragon Energy
        175 to KIND_LOW_HP, 179 to KIND_LOW_HP,                 // Flail, Reversal
        263 to KIND_FACADE, 460 to KIND_BRINE, 422 to KIND_VENOSHOCK, 436 to KIND_HEX,
        67 to KIND_TARGET_WEIGHT, 377 to KIND_TARGET_WEIGHT,    // Low Kick, Grass Knot
        532 to KIND_WEIGHT_RATIO, 544 to KIND_WEIGHT_RATIO,     // Heavy Slam, Heat Crash
        510 to KIND_GYRO_BALL, 534 to KIND_ELECTRO_BALL,
        482 to KIND_BOOST_COUNT, 602 to KIND_BOOST_COUNT,       // Stored Power, Power Trip
        311 to KIND_WEATHER_BALL, 501 to KIND_FREEZE_DRY, 644 to KIND_FLYING_PRESS,
        280 to KIND_BREAKS_SCREENS,                             // Brick Break
        76 to KIND_SOLAR_BEAM, 611 to KIND_SOLAR_BEAM           // Solar Beam, Solar Blade
    )
    private val fixedDamage: Map<Int, Int> = mapOf(49 to 20, 82 to 40)
    private val grassyHalvedMoveIds: Set<Int> = setOf(89, 404)  // Earthquake, Bulldoze

    // Plain fixed-power moves that strike repeatedly. Admitted only with an UnboundBattleContext.
    // Triple Kick / Triple Axel (escalating power) and Dragon Darts (retargeting) stay refused.
    private const val MOVE_TWINEEDLE = 41
    internal val twoStrikeMoves: Set<Int> = setOf(24, MOVE_TWINEEDLE, 155, 437, 438, 505, 730)
    internal val twoToFiveStrikeMoves: Set<Int> = setOf(
        3, 4, 31, 42, 131, 140, 154, 198, 292, 331, 333, 350, 504, 715
    )

    // Move targets for the Doubles spread reduction.
    private val bothFoesMoveIds: Set<Int> = setOf(
        51, 59, 75, 129, 157, 181, 196, 257, 284, 304, 314, 323, 330, 418, 419, 517, 539, 549, 702,
        737, 740, 742
    )
    private val foesAndAllyMoveIds: Set<Int> = setOf(57, 89, 120, 153, 368, 383, 404, 473, 531, 575, 582)

    // Self-Destruct, Explosion, V-create, Eternabeam.
    private val highPowers: Set<Int> = setOf(160, 180, 200, 250)
    private val explosionMoveIds: Set<Int> = setOf(120, 153)

    // CFRU's Parental Bond never doubles these: its ban list and the two-turn moves.
    private val parentalBondBannedMoveIds: Set<Int> = explosionMoveIds + setOf(76, 611)
    // The engine has no source-backed second strike for these.
    private val parentalBondUnmodelledKinds: Set<Int> = setOf(
        KIND_FIXED_DAMAGE, KIND_LEVEL_DAMAGE, KIND_HALF_TARGET_HP, KIND_KNOCK_OFF, KIND_BRINE
    )
    // Moves whose CFRU effect can move an Attack, Defense, Sp. Atk, or Sp. Def stage of either side.
    // CFRU applies it before the second Parental Bond strike, which the engine derives from
    // first-strike stats, so an active Parental Bond refuses all of them, chance effects included.
    private val statChangingMoveIds: Set<Int> = setOf(
        315, 354, 369, 428,                         // Overheat, Psycho Boost, Draco Meteor, Leaf Storm
        276, 365, 379, 554, 559, 593, 753,          // EFFECT_SUPERPOWER: Superpower, Close Combat, V-create, ...
        246, 318, 388,                              // Ancient Power, Silver Wind, Ominous Wind
        232, 309, 211,                              // Metal Claw, Meteor Mash, Steel Wing
        231, 242, 249, 455, 596, 607,               // target Defense: Iron Tail, Crunch, Rock Smash, ...
        51, 94, 247, 295, 362, 372, 373, 374, 449,  // target Sp. Def: Acid, Psychic, Shadow Ball, ...
        62, 463,                                    // target Attack: Aurora Beam, Play Rough
        296, 418, 419, 464                          // target Sp. Atk: Mist Ball, Snarl, Struggle Bug, Moonblast
    )
    // Admitted moves whose CFRU effect can give the target a primary status, whatever the chance. The
    // first strike can thereby switch on Marvel Scale's Defense boost before a later strike.
    private val statusInflictingMoveIds: Set<Int> = setOf(
        7, 52, 53, 126, 172, 221, 257, 299, 383, 434, 459, 551, 575, // EFFECT_BURN_HIT
        8, 58, 59, 181, 501,                                         // EFFECT_FREEZE_HIT
        9, 34, 84, 85, 87, 122, 209, 225, 344, 368, 375, 550,        // EFFECT_PARALYZE_HIT, EFFECT_THUNDER
        40, MOVE_TWINEEDLE, 124, 188, 305, 342, 366, 378, 424, 531,  // EFFECT_POISON_HIT, EFFECT_BAD_POISON_HIT
        161, 431, 432, 433                                           // Tri Attack and the elemental Fangs
    )
    // CFRU gMovesCanUnfreezeAttacker: Flame Wheel, Sacred Fire, Flare Blitz, Scald, Steam Eruption,
    // Fusion Flare, Burn Up, Pyro Ball, Scorching Sands. The user is cured before damage.
    private val userThawingMoveIds: Set<Int> = setOf(172, 221, 434, 459, 520, 555, 583, 696, 731)

    // Audited exact-pack Unbound internal move IDs (ordinary single-hit fixed-power moves across
    // all 18 modern types). Moves with their own damage rule or several strikes are listed above;
    // status, OHKO, always-crit, and remaining variable-power moves are not modelled.
    internal val ordinaryMoves: Set<Int> = setOf(
        1, 2, 5, 7, 8, 9, 10, 15, 17, 21, 22, 25, 29, 33, 34, 36,
        38, 40, 44, 51, 52, 53, 55, 56, 57, 58, 59, 60, 61, 62, 63, 64,
        65, 66, 70, 71, 72, 75, 84, 85, 87, 88, 89, 93, 94, 98, 122, 124,
        126, 127, 129, 141, 152, 157, 158, 161, 163, 172, 177, 181, 183, 185, 188, 189,
        196, 202, 209, 211, 221, 223, 224, 225, 231, 232, 238, 242, 245, 246, 247, 249,
        257, 276, 295, 296, 299, 304, 305, 309, 310, 314, 315, 317, 318, 324, 325, 326,
        330, 332, 337, 341, 342, 344, 345, 348, 351, 352, 354, 356, 357, 358, 359, 361,
        362, 363, 365, 366, 367, 368, 369, 370, 371, 372, 373, 374, 375, 376, 378, 379,
        380, 381, 382, 383, 384, 385, 387, 388, 389, 390, 391, 394, 396, 397, 398, 399,
        400, 401, 403, 404, 406, 410, 413, 417, 418, 419, 423, 424, 428, 429, 431, 432,
        433, 434, 441, 442, 443, 447, 449, 455, 459, 461, 463, 464, 473, 493, 512, 517,
        531, 537, 545, 549, 550, 551, 559, 575, 593, 595, 596, 607, 610, 663, 728, 737,
        742, 753,
        11, 30, 120, 121, 153, 307, 308, 327, 338, 492, 539, 554, 582, 701, 702, 711
    )

    // Audited move-flag sets keyed directly by Unbound internal move ID (never aliased to
    // National Dex or H&S internal IDs, which diverge for Gen 7-9 moves).
    private val sheerForceMoveIds: Set<Int> = setOf(
        7, 8, 9, 29, 34, 40, 44, 51, 52, 53, 58, 59, 60, 61, 62, 84,
        85, 87, 93, 94, 122, 124, 126, 127, 157, 158, 161, 172, 181, 188, 189, 196,
        209, 211, 221, 223, 225, 231, 232, 242, 246, 247, 249, 257, 295, 296, 299, 305,
        309, 310, 317, 318, 324, 326, 330, 341, 342, 344, 352, 356, 362, 366, 367, 368,
        372, 373, 374, 375, 378, 382, 383, 385, 388, 401, 404, 406, 413, 417, 418, 419,
        424, 431, 432, 433, 434, 449, 455, 459, 463, 464, 531, 537, 549, 550, 551, 575,
        596, 607, 737,
        41, 501
    )
    private val contactMoveIds: Set<Int> = setOf(
        1, 2, 5, 7, 8, 9, 10, 15, 17, 21, 22, 25, 29, 33, 34, 36,
        38, 44, 64, 65, 66, 70, 98, 122, 127, 141, 152, 158, 163, 172, 183, 185,
        209, 211, 223, 224, 231, 232, 238, 242, 245, 249, 276, 299, 305, 309, 310, 325,
        332, 337, 342, 344, 348, 357, 358, 361, 363, 365, 366, 371, 375, 376, 379, 380,
        382, 387, 390, 397, 398, 400, 401, 403, 406, 410, 417, 423, 424, 431, 432, 433,
        434, 442, 447, 455, 463, 545, 550, 559, 593, 596, 610, 663, 728, 753,
        3, 4, 11, 24, 30, 31, 67, 69, 154, 162, 175, 179, 263, 280, 282, 292, 327, 377, 437, 438,
        440, 504, 505, 507, 510, 532, 535, 543, 544, 554, 582, 602, 611, 644, 692, 701, 730
    )
    private val punchMoveIds: Set<Int> = setOf(
        4, 5, 7, 8, 9, 183, 223, 309, 325, 327, 363, 371, 379, 593, 663
    )
    private val biteMoveIds: Set<Int> = setOf(44, 158, 242, 305, 431, 432, 433)
    private val recoilMoveIds: Set<Int> = setOf(36, 38, 66, 344, 361, 380, 423, 434, 447, 545)
    private val pulseMoveIds: Set<Int> = setOf(352, 359, 367, 370, 517)
    private val soundMoveIds: Set<Int> = setOf(304, 362, 418, 473, 702)

    private val typeIds = ((0..8) + (10..17) + 23).associateBy(PokemonType::fromGbaId)

    // Exact Unbound/CFRU internal ability IDs (verified in UnboundNameTables.ABILITY).
    private val attackerAbilities = setOf(
        0, 18, 33, 34, 37, 55, 62, 65, 66, 67, 68, 72, 73, 79, 82, 83, 85, 88, 91, 92, 93, 95, 96, 99,
        102, 124, 125, 127, 128, 129, 135, 136, 137, 138, 141, 144, 145, 146, 147, 151, 152, 162, 171,
        174, 177, 192, 215, 230, 236, 237, 246, 259, 262, 263
    )
    private val defenderAbilities = setOf(
        0, 10, 11, 18, 25, 26, 31, 33, 34, 47, 63, 80, 81, 97, 98, 101, 113, 124, 131, 141, 148, 161,
        166, 169, 171, 177, 186, 208, 246, 248, 249, 261
    )
    // Swift Swim, Chlorophyll, Sand Rush, Slush Rush -> the weather that doubles Speed.
    private val weatherSpeedAbilities = mapOf(33 to 1, 34 to 32, 124 to 8, 171 to 128)
    private val pinchAttackerAbilities = setOf(65, 66, 67, 68) // Overgrow, Blaze, Torrent, Swarm
    private val fullHpDefenderAbilities = setOf(81, 169)       // Multiscale, Shadow Shield
    private val typeChangeAbilities = setOf(135, 136, 137, 138, 237) // the -ate abilities, Normalize
    private const val ABILITY_FLASH_FIRE = 18
    private const val ABILITY_MARVEL_SCALE = 63
    private const val ABILITY_SKILL_LINK = 79
    private const val ABILITY_ANALYTIC = 125
    private const val ABILITY_NORMALIZE = 138
    private const val ABILITY_DEFEATIST = 144
    private const val ABILITY_SLOW_START = 145
    private const val ABILITY_PARENTAL_BOND = 151
    private const val ABILITY_STEELY_SPIRIT = 162
    private const val ABILITY_FRIEND_GUARD = 224
    private const val ABILITY_STAKEOUT = 230
    private const val ABILITY_BATTERY = 233
    private const val ABILITY_POWER_SPOT = 251
    private const val ABILITY_DAMP = 6
    private const val ABILITY_UNNERVE = 192
    // Partner abilities reviewed against CFRU: each is either modelled (Battery, Power Spot, Steely
    // Spirit, Friend Guard, Unnerve, Damp) or leaves the other battlers' hits alone. 0 is no ability.
    // Left out, and so refused:
    // - IDs without an exact-ROM identity in UnboundNameTables: 74 Neutralizing Gas, 77, 153/154 As
    //   One, 164, 178, 208, 235, 239, 255, 269, 271 and above.
    // - Field-wide damage effects: 13 Cloud Nine, 256 Air Lock, 132..134 auras, 205 Flower Gift,
    //   212..214 primal weather.
    // - Redirecting or blocking the hit: 31 Lightning Rod, 131 Storm Drain, 221 Dazzling, 268 Queenly
    //   Majesty. Symbiosis (229) hands the user a new item mid-move.
    internal val reviewedPartnerAbilities: Set<Int> = listOf(
        0..12, 14..30, 32..73, 75..76, 78..130, 135..152, 155..163, 165..177, 179..204, 206..207,
        209..211, 215..220, 222..228, 230..234, 236..238, 240..254, 257..267, 270..270
    ).flatten().toSet()
    private val flagSensitiveAttackerAbilities = setOf(91, 92, 93, 127, 128, 129, ABILITY_PARENTAL_BOND, 246)
    private val flagSensitiveDefenderAbilities = setOf(161, 208, 246)

    private val abilityNames = (attackerAbilities + defenderAbilities).mapNotNull { id ->
        val ability = UnboundDataPack.getAbility(id) as? DeclaredAbility.Declared
        ability?.name?.lowercase()?.let { it to id }
    }.toMap()

    private data class ModelledItem(
        val unboundItemId: Int,
        val attackerEffect: Int = HOLD_EFFECT_NONE,
        val attackerParam: Int = 0,
        val defenderEffect: Int = HOLD_EFFECT_NONE,
        val defenderParam: Int = 0,
        /** National Dex IDs that activate a species-locked item; empty when any holder works. */
        val holders: Set<Int> = emptySet()
    )

    // Public CFRU calls 604 Ice Gem, but the pinned exact-ROM name table does not identify it.
    private const val UNIDENTIFIED_ITEM_ID = 604

    // Exact Unbound internal item IDs verified from UnboundNameTables.ITEM.
    private val modelledItemsById: Map<Int, ModelledItem> = (listOf(
        ModelledItem(0),
        ModelledItem(176, attackerEffect = HOLD_EFFECT_CHOICE, attackerParam = 0),      // Choice Band
        ModelledItem(177, attackerEffect = HOLD_EFFECT_CHOICE, attackerParam = 1),      // Choice Specs
        ModelledItem(55, attackerEffect = HOLD_EFFECT_LIFE_ORB),                        // Life Orb
        ModelledItem(577, attackerEffect = HOLD_EFFECT_MUSCLE_BAND),                    // Muscle Band
        ModelledItem(585, attackerEffect = HOLD_EFFECT_WISE_GLASSES),                   // Wise Glasses
        ModelledItem(235, attackerEffect = HOLD_EFFECT_EXPERT_BELT),                    // Expert Belt
        ModelledItem(494, defenderEffect = HOLD_EFFECT_ASSAULT_VEST),                   // Assault Vest
        ModelledItem(495, defenderEffect = HOLD_EFFECT_EVIOLITE),                       // Eviolite
        // Type-boosting items, Plates, and Incenses (x12/10 BP in CFRU AdjustBasePower).
        ModelledItem(217, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 0),  // Silk Scarf
        ModelledItem(207, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 1),  // Black Belt
        ModelledItem(496, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 1),       // Fist Plate
        ModelledItem(210, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 2),  // Sharp Beak
        ModelledItem(497, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 2),       // Sky Plate
        ModelledItem(211, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 3),  // Poison Barb
        ModelledItem(498, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 3),       // Toxic Plate
        ModelledItem(203, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 4),  // Soft Sand
        ModelledItem(499, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 4),       // Earth Plate
        ModelledItem(204, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 5),  // Hard Stone
        ModelledItem(500, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 5),       // Stone Plate
        ModelledItem(256, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 5),  // Rock Incense
        ModelledItem(188, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 6),  // Silver Powder
        ModelledItem(501, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 6),       // Insect Plate
        ModelledItem(213, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 7),  // Spell Tag
        ModelledItem(502, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 7),       // Spooky Plate
        ModelledItem(199, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 8),  // Metal Coat
        ModelledItem(503, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 8),       // Iron Plate
        ModelledItem(215, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 10), // Charcoal
        ModelledItem(504, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 10),      // Flame Plate
        ModelledItem(209, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 11), // Mystic Water
        ModelledItem(505, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 11),      // Splash Plate
        ModelledItem(220, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 11), // Sea Incense
        ModelledItem(258, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 11), // Wave Incense
        ModelledItem(205, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 12), // Miracle Seed
        ModelledItem(506, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 12),      // Meadow Plate
        ModelledItem(257, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 12), // Rose Incense
        ModelledItem(208, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 13), // Magnet
        ModelledItem(507, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 13),      // Zap Plate
        ModelledItem(214, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 14), // Twisted Spoon
        ModelledItem(508, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 14),      // Mind Plate
        ModelledItem(254, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 14), // Odd Incense
        ModelledItem(212, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 15), // Never-Melt Ice
        ModelledItem(509, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 15),      // Icicle Plate
        ModelledItem(216, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 16), // Dragon Fang
        ModelledItem(510, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 16),      // Draco Plate
        ModelledItem(206, attackerEffect = HOLD_EFFECT_TYPE_BOOST, attackerParam = 17), // Black Glasses
        ModelledItem(511, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 17),      // Dread Plate
        ModelledItem(512, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 23),      // Pixie Plate
        ModelledItem(576, attackerEffect = HOLD_EFFECT_METRONOME),
        ModelledItem(191, attackerEffect = HOLD_EFFECT_SOUL_DEW, holders = setOf(380, 381)),
        ModelledItem(192, attackerEffect = HOLD_EFFECT_DEEP_SEA_TOOTH, holders = setOf(366)),
        ModelledItem(193, defenderEffect = HOLD_EFFECT_DEEP_SEA_SCALE, holders = setOf(366)),
        ModelledItem(202, attackerEffect = HOLD_EFFECT_LIGHT_BALL, holders = setOf(25)),
        ModelledItem(224, attackerEffect = HOLD_EFFECT_THICK_CLUB, holders = setOf(104, 105)),
        ModelledItem(555, defenderEffect = HOLD_EFFECT_RESIST_BERRY, defenderParam = 0),  // Chilan
        ModelledItem(560, defenderEffect = HOLD_EFFECT_RESIST_BERRY, defenderParam = 23)  // Roseli
    ) + listOf(10, 11, 13, 12, 15, 1, 3, 4, 2, 14, 6, 5, 7, 16, 17, 8).mapIndexed { index, type ->
        // Occa .. Babiri
        ModelledItem(539 + index, defenderEffect = HOLD_EFFECT_RESIST_BERRY, defenderParam = type)
    } + listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 11, 12, 13, 14, 15, 16, 17, 23).mapIndexed { index, type ->
        // Normal Gem .. Fairy Gem
        ModelledItem(590 + index, attackerEffect = HOLD_EFFECT_GEM, attackerParam = type)
    }.filter { it.unboundItemId != UNIDENTIFIED_ITEM_ID }).associateBy { it.unboundItemId }

    private fun normalizeItemKey(name: String): String =
        name.trim().lowercase().replace("-", "").replace(" ", "")

    private val modelledItemIdsByNormalizedName: Map<String, Int> = modelledItemsById.keys
        .filter { it > 0 }
        .associateBy { id -> normalizeItemKey(UnboundDataPack.getItem(id).name) }

    // Gen 1-8 base-form National Dex IDs that can still evolve (for Eviolite; SOURCE_APPROXIMATE
    // until Phase 0 extracts Unbound's exact evolution table).
    private val nfeNationalDexIds: Set<Int> = setOf(
        1, 2, 4, 5, 7, 8, 10, 11, 13, 14, 16, 17, 19, 21, 23, 25, 27, 29, 30, 32,
        33, 35, 37, 39, 41, 42, 43, 44, 46, 48, 50, 52, 54, 56, 58, 60, 61, 63, 64, 66,
        67, 69, 70, 72, 74, 75, 77, 79, 81, 82, 84, 86, 88, 90, 92, 93, 95, 96, 98, 100,
        102, 104, 108, 109, 111, 112, 113, 114, 116, 117, 118, 120, 123, 125, 126, 129, 133, 137, 138, 140,
        147, 148, 152, 153, 155, 156, 158, 159, 161, 163, 165, 167, 170, 172, 173, 174, 175, 176, 177, 179,
        180, 183, 187, 188, 190, 191, 193, 194, 198, 200, 204, 207, 209, 215, 216, 218, 220, 221, 223, 228,
        231, 233, 236, 238, 239, 240, 246, 247, 252, 253, 255, 256, 258, 259, 261, 263, 265, 266, 268, 270,
        271, 273, 274, 276, 278, 280, 281, 283, 285, 287, 288, 290, 293, 294, 296, 298, 299, 300, 304, 305,
        307, 309, 315, 316, 318, 320, 322, 325, 328, 329, 331, 333, 339, 341, 343, 345, 347, 349, 353, 355,
        356, 360, 361, 363, 364, 366, 371, 372, 374, 375, 387, 388, 390, 391, 393, 394, 396, 397, 399, 401,
        403, 404, 406, 408, 410, 412, 415, 418, 420, 422, 425, 427, 431, 433, 434, 436, 438, 439, 440, 443,
        444, 446, 447, 449, 451, 453, 456, 458, 459, 495, 496, 498, 499, 501, 502, 504, 506, 507, 509, 511,
        513, 515, 517, 519, 520, 522, 524, 525, 527, 529, 532, 533, 535, 536, 540, 541, 543, 544, 546, 548,
        551, 552, 554, 557, 559, 562, 564, 566, 568, 570, 572, 574, 575, 577, 578, 580, 582, 583, 585, 588,
        590, 592, 595, 597, 599, 600, 602, 603, 605, 607, 608, 610, 611, 613, 616, 619, 622, 624, 627, 629,
        633, 634, 636, 650, 651, 653, 654, 656, 657, 659, 661, 662, 664, 665, 667, 669, 670, 672, 674, 677,
        679, 680, 682, 684, 686, 688, 690, 692, 694, 696, 698, 704, 705, 708, 710, 712, 714, 722, 723, 725,
        726, 728, 729, 731, 732, 734, 736, 737, 739, 742, 744, 747, 749, 751, 753, 755, 757, 759, 761, 762,
        767, 769, 772, 782, 783, 789, 790, 803, 810, 811, 813, 814, 816, 817, 819, 821, 822, 824, 825, 827,
        829, 831, 833, 835, 837, 838, 840, 843, 846, 848, 850, 852, 854, 856, 857, 859, 860, 868, 872, 878,
        885, 886, 891
    )

    // The global catalogue supplies a National Dex identity only. Every lookup must resolve to
    // a unique mapped base-form ID in the pinned pack before its data may be used.
    private val baseIdByDex = UnboundSpeciesTable.NATIONAL_DEX.indices
        .filter { isBaseSpecies(it) && UnboundSpeciesTable.NATIONAL_DEX[it] > 0 }
        .groupBy { UnboundSpeciesTable.NATIONAL_DEX[it] }
        .mapValues { (_, ids) -> ids.singleOrNull() }

    private fun isBaseSpecies(id: Int): Boolean =
        UnboundSpeciesTable.FORM_CLASS.getOrNull(id) == UnboundSpeciesTable.FORM_BASE

    fun isSupportedAbilityId(id: Int): Boolean = id in attackerAbilities || id in defenderAbilities

    fun abilityId(name: String): Int? =
        if (name.equals("None", ignoreCase = true)) 0 else abilityNames[name.lowercase()]

    fun isNoItem(name: String?): Boolean =
        name == null || name.equals(CalcInputPreparation.NO_ITEM, ignoreCase = true)

    fun isSupportedItemId(id: Int): Boolean = id in modelledItemsById

    fun itemId(name: String?): Int? =
        if (isNoItem(name)) 0 else modelledItemIdsByNormalizedName[normalizeItemKey(name!!)]

    private fun computeMoveFlags(unboundMoveId: Int): Int {
        var flags = 0
        if (unboundMoveId in sheerForceMoveIds) flags = flags or MOVE_FLAG_SHEER_FORCE
        if (unboundMoveId in contactMoveIds) flags = flags or MOVE_FLAG_CONTACT
        if (unboundMoveId in punchMoveIds) flags = flags or MOVE_FLAG_PUNCH
        if (unboundMoveId in biteMoveIds) flags = flags or MOVE_FLAG_BITE
        if (unboundMoveId in recoilMoveIds) flags = flags or MOVE_FLAG_RECOIL
        if (unboundMoveId in pulseMoveIds) flags = flags or MOVE_FLAG_PULSE
        if (unboundMoveId in soundMoveIds) flags = flags or MOVE_FLAG_SOUND
        if (unboundMoveId in statChangingMoveIds) flags = flags or MOVE_FLAG_CHANGES_STATS
        if (unboundMoveId in userThawingMoveIds) flags = flags or MOVE_FLAG_THAWS_USER
        return flags
    }

    /**
     * Live-battle Singles entrypoint gated strictly on [RomHackProfile.battleStateReadVerified].
     *
     * Refuses with [CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE] when the profile has not
     * verified live battle state reads, refuses Doubles, and requires both active Singles battlers to
     * provide complete LIVE_READ battle observations (never party fallback). Hail and state-dependent
     * moves additionally need an observed [context]. Terrain is refused, see [prepare].
     */
    fun prepareLiveBattleSingles(
        profile: RomHackProfile,
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>,
        context: UnboundBattleContext? = null
    ): CalcUnboundOperands? {
        if (!profile.battleStateReadVerified) {
            limitations += CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE
            return null
        }
        if (request.field.gameType != CalcGameTypes.SINGLES) {
            limitations += CalcLimitation.FIELD_CONDITION_NOT_MODELLED
            return null
        }
        val bothLiveBattle = listOf(request.attacker, request.defender).all { p ->
            p.origin == CalcInputOrigin.LIVE_READ &&
                p.unbound != null &&
                p.unbound.partyMoveIds == null &&
                p.unbound.types != null &&
                p.boosts != null &&
                p.abilityId != null &&
                p.itemId != null &&
                p.unknownFields.isEmpty()
        }
        if (!bothLiveBattle) {
            limitations += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            return null
        }
        return prepare(request, limitations, context)
    }

    fun prepare(
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>,
        context: UnboundBattleContext? = null
    ): CalcUnboundOperands? {
        fun refuse(reason: CalcLimitation): Nothing? {
            limitations += reason
            return null
        }

        val doubles = context?.doubles
        val formatObserved = when (request.field.gameType) {
            CalcGameTypes.SINGLES -> doubles == null
            CalcGameTypes.DOUBLES -> doubles != null
            else -> false
        }
        if (!formatObserved) return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        // No reader observes a live Doubles field, so a supplied context cannot vouch for one.
        if (doubles != null && request.isFromLiveRead()) return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        val weather = when (request.field.weather) {
            null -> 0
            "Rain" -> 1
            "Sand" -> 8
            "Sun" -> 32
            "Hail" -> if (context != null) 128 else return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
            // CFRU has no Snow; the engine's Gen 9 Snow rule must never stand in for this ROM.
            else -> return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        }
        val terrain = when (request.field.terrain) {
            null -> 0
            "Electric" -> 1
            "Grassy" -> 2
            "Misty" -> 3
            "Psychic" -> 4
            else -> return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        }
        if (terrain != 0 && (context?.attackerGrounded == null || context.defenderGrounded == null)) {
            return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        }
        // Nothing reconciles request.field.terrain with the terrain in live RAM, so a manual choice
        // must not change a live battle's damage, whatever the context says about grounding.
        val liveBattle = listOf(request.attacker, request.defender).any {
            it.origin == CalcInputOrigin.LIVE_READ && it.unbound?.partyMoveIds == null
        }
        if (terrain != 0 && liveBattle) return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        val move = UnboundDataPack.getMoveByName(request.move.name)
            ?: return refuse(CalcLimitation.MOVE_NOT_IN_PINNED_DATA)
        if (request.attacker.unbound?.partyMoveIds?.let { move.id !in it } == true ||
            request.attacker.unbound?.liveMoveIds?.let { move.id !in it } == true
        ) {
            return refuse(CalcLimitation.MOVE_NOT_IN_PINNED_DATA)
        }
        val moveType = typeIds[move.type]
        val kind = specialMoveKinds[move.id]
            ?: if (terrain == TERRAIN_GRASSY && move.id in grassyHalvedMoveIds) KIND_EARTHQUAKE else KIND_ORDINARY
        val multiHit = move.id in twoStrikeMoves || move.id in twoToFiveStrikeMoves
        val needsContext = move.id in specialMoveKinds || multiHit
        if ((move.id !in ordinaryMoves && !(needsContext && context != null)) ||
            move.category == MoveCategory.STATUS ||
            (move.power !in 1..150 && move.power !in highPowers) || moveType == null
        ) return refuse(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED)

        val attacker = participant(request.attacker, attackerAbilities, isAttacker = true, limitations)
        val defender = participant(request.defender, defenderAbilities, isAttacker = false, limitations)
        if (attacker == null || defender == null) return null

        val side = request.field.defenderSide
        val screens = (if (side?.isReflect == true) 1 else 0) + (if (side?.isLightScreen == true) 2 else 0)
        val values = linkedMapOf(
            "level" to request.attacker.level,
            "power" to move.power,
            "category" to if (move.category == MoveCategory.PHYSICAL) 0 else 1,
            "move_type" to moveType,
            "attack" to attacker.stats.attack,
            "sp_attack" to attacker.stats.spAttack,
            "defense" to defender.stats.defense,
            "sp_defense" to defender.stats.spDefense,
            "attack_stage" to (attacker.boosts.atk + 6),
            "sp_attack_stage" to (attacker.boosts.spa + 6),
            "defense_stage" to (defender.boosts.def + 6),
            "sp_defense_stage" to (defender.boosts.spd + 6),
            "attacker_type_1" to attacker.types.first(),
            "attacker_type_2" to attacker.types.last(),
            "defender_type_1" to defender.types.first(),
            "defender_type_2" to defender.types.last(),
            "attacker_status" to attacker.status,
            "weather" to weather,
            "screens" to screens,
            "critical" to if (request.move.isCrit) 1 else 0,
            "attacker_ability" to attacker.ability,
            "defender_ability" to defender.ability,
            "attacker_hold_effect" to attacker.item.attackerEffect,
            "defender_hold_effect" to defender.item.defenderEffect
        )

        if (attacker.status == STATUS_FROSTBITE || attacker.ability in flagSensitiveAttackerAbilities ||
            defender.ability in flagSensitiveDefenderAbilities
        ) {
            values["move_flags"] = computeMoveFlags(move.id)
        }
        if (attacker.item.attackerEffect == HOLD_EFFECT_CHOICE ||
            attacker.item.attackerEffect == HOLD_EFFECT_PLATE ||
            attacker.item.attackerEffect == HOLD_EFFECT_TYPE_BOOST ||
            attacker.item.attackerEffect == HOLD_EFFECT_GEM
        ) {
            values["attacker_item_param"] = attacker.item.attackerParam
        }
        if (attacker.ability in pinchAttackerAbilities) {
            values["attacker_pinch_active"] = if (attacker.curHp * 3 <= attacker.maxHp) 1 else 0
        }
        if (defender.ability in fullHpDefenderAbilities) {
            values["defender_full_hp"] = if (defender.curHp == defender.maxHp) 1 else 0
        }
        if (defender.item.defenderEffect == HOLD_EFFECT_EVIOLITE) {
            if (defender.nationalDex !in 1..905) return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
            values["defender_can_evolve"] = if (defender.nationalDex in nfeNationalDexIds) 1 else 0
        }

        if (defender.item.defenderEffect == HOLD_EFFECT_RESIST_BERRY) {
            if (doubles?.attackerPartnerAbilityId == ABILITY_UNNERVE) {
                return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
            }
            values["defender_item_param"] = defender.item.defenderParam
        }
        // The exact ROM enables both of these CFRU build switches (UNBOUND_BATTLE_GLOBALS_EVIDENCE).
        if (attacker.item.attackerEffect == HOLD_EFFECT_GEM) values["old_gem_boost"] = 1
        if (attacker.ability in typeChangeAbilities) values["old_ate_boost"] = 1
        if (attacker.item.attackerEffect != HOLD_EFFECT_NONE && attacker.item.holders.isNotEmpty()) {
            values["attacker_species_item_active"] = if (attacker.nationalDex in attacker.item.holders) 1 else 0
        }
        if (defender.item.defenderEffect != HOLD_EFFECT_NONE && defender.item.holders.isNotEmpty()) {
            values["defender_species_item_active"] = if (defender.nationalDex in defender.item.holders) 1 else 0
        }
        if (attacker.item.attackerEffect == HOLD_EFFECT_METRONOME) {
            values["attacker_metronome_percent"] = context?.metronomePercent
                ?.takeIf { it in 0..100 && it % 20 == 0 }
                ?: return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
        }
        if (attacker.ability == ABILITY_DEFEATIST) {
            values["attacker_hp"] = attacker.curHp
            values["attacker_max_hp"] = attacker.maxHp
        }
        if (defender.ability == ABILITY_MARVEL_SCALE) values["defender_status"] = defender.status

        fun Boolean.flag(): Int = if (this) 1 else 0
        val stateFlag: Pair<String, Boolean?>? = when (attacker.ability) {
            ABILITY_FLASH_FIRE -> "flash_fire_active" to context?.flashFireActive
            ABILITY_ANALYTIC -> "defender_already_moved" to context?.defenderAlreadyMoved
            ABILITY_SLOW_START -> "slow_start_active" to context?.slowStartActive
            ABILITY_STAKEOUT -> "stakeout_active" to context?.stakeoutActive
            else -> null
        }
        if (stateFlag != null) {
            values[stateFlag.first] = stateFlag.second?.flag()
                ?: return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
        }

        if (terrain != 0) values["terrain"] = terrain
        context?.attackerGrounded?.let { values["attacker_grounded"] = it.flag() }
        context?.defenderGrounded?.let { values["defender_grounded"] = it.flag() }

        var targetCount = 1
        if (doubles != null) {
            val partners = listOfNotNull(doubles.attackerPartnerAbilityId, doubles.defenderPartnerAbilityId)
            if (partners.any { it !in reviewedPartnerAbilities } ||
                (move.id in explosionMoveIds && ABILITY_DAMP in partners)
            ) return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)

            val defenderSideCount = if (doubles.defenderPartnerAbilityId != null) 2 else 1
            val hitsAlly = move.id in foesAndAllyMoveIds
            val spread = hitsAlly || move.id in bothFoesMoveIds
            if (spread) targetCount = defenderSideCount
            if (hitsAlly && doubles.attackerPartnerAbilityId != null) targetCount++
            values["is_spread"] = spread.flag()
            values["target_count"] = targetCount
            values["defender_side_count"] = defenderSideCount
            values["helping_hand"] = doubles.helpingHand.flag()
            values["battery"] = (doubles.attackerPartnerAbilityId == ABILITY_BATTERY).flag()
            values["power_spot"] = (doubles.attackerPartnerAbilityId == ABILITY_POWER_SPOT).flag()
            values["steely_spirit"] = (doubles.attackerPartnerAbilityId == ABILITY_STEELY_SPIRIT).flag()
            values["friend_guard"] = (doubles.defenderPartnerAbilityId == ABILITY_FRIEND_GUARD).flag()
        }

        if (multiHit) {
            values["hits_min"] = if (move.id in twoStrikeMoves) 2
                else if (attacker.ability == ABILITY_SKILL_LINK) 5 else 2
            values["hits_max"] = if (move.id in twoStrikeMoves) 2 else 5
        }
        val healthyMarvelScale = defender.ability == ABILITY_MARVEL_SCALE && defender.status == 0
        val canTriggerMarvelScale = healthyMarvelScale && move.id in statusInflictingMoveIds
        if (multiHit && healthyMarvelScale) {
            if (canTriggerMarvelScale) return refuse(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED)
            values["move_inflicts_status"] = 0
        }
        if (attacker.ability == ABILITY_PARENTAL_BOND) {
            // Twineedle is not an EFFECT_DOUBLE_HIT move, so CFRU would stack both mechanics.
            if (kind in parentalBondUnmodelledKinds || move.id == MOVE_TWINEEDLE) {
                return refuse(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED)
            }
            val active = !multiHit && move.id !in parentalBondBannedMoveIds && targetCount < 2
            if (active && (move.id in statChangingMoveIds || canTriggerMarvelScale)) {
                return refuse(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED)
            }
            values["parental_bond_active"] = active.flag()
            if (active && healthyMarvelScale) values["move_inflicts_status"] = 0
        }
        // Under Grassy Terrain the engine wants every Ground move to say whether it is halved.
        if (kind != KIND_ORDINARY || (terrain == TERRAIN_GRASSY && moveType == GROUND_TYPE)) {
            values["move_kind"] = kind
        }
        moveKindOperands(kind, move.id, moveType, attacker, defender, context, values)?.let { return refuse(it) }

        return CalcUnboundOperands(
            values = values,
            attackerName = attacker.name,
            defenderName = defender.name,
            moveName = move.name,
            defenderMaxHp = defender.maxHp,
            gameType = request.field.gameType
        )
    }

    /**
     * Adds the operands that [kind] requires to [values]; returns why it cannot when a value is
     * unobserved or out of range.
     */
    private fun moveKindOperands(
        kind: Int,
        moveId: Int,
        moveType: Int,
        attacker: Participant,
        defender: Participant,
        context: UnboundBattleContext?,
        values: MutableMap<String, Int>
    ): CalcLimitation? {
        when (kind) {
            KIND_FIXED_DAMAGE -> values["fixed_damage"] = fixedDamage.getValue(moveId)
            KIND_HALF_TARGET_HP, KIND_BRINE -> {
                if (!defender.hpObserved) return CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
                values["defender_hp"] = defender.curHp
                if (kind == KIND_BRINE) values["defender_max_hp"] = defender.maxHp
            }
            KIND_HP_SCALED, KIND_LOW_HP -> {
                if (!attacker.hpObserved) return CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
                values["attacker_hp"] = attacker.curHp
                values["attacker_max_hp"] = attacker.maxHp
            }
            KIND_BODY_PRESS -> {
                values["attacker_defense"] = attacker.stats.defense
                values["attacker_defense_stage"] = attacker.boosts.def + 6
            }
            KIND_FOUL_PLAY -> {
                values["defender_attack"] = defender.stats.attack
                values["defender_attack_stage"] = defender.boosts.atk + 6
            }
            KIND_KNOCK_OFF -> {
                val removable = if (defender.item.unboundItemId == 0) false else context?.defenderItemRemovable
                    ?: return CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
                values["defender_item_removable"] = if (removable) 1 else 0
            }
            KIND_ACROBATICS -> {
                // A Gem that matches the move's final type is consumed before damage.
                val finalType = if (attacker.ability == ABILITY_NORMALIZE) 0 else moveType
                val gemConsumed = attacker.item.attackerEffect == HOLD_EFFECT_GEM &&
                    attacker.item.attackerParam == finalType
                values["attacker_itemless"] = if (attacker.item.unboundItemId == 0 || gemConsumed) 1 else 0
            }
            KIND_VENOSHOCK, KIND_HEX -> values["defender_status"] = defender.status
            KIND_TARGET_WEIGHT, KIND_WEIGHT_RATIO -> {
                values["defender_weight"] = context?.defenderWeight?.takeIf { it in WEIGHT_RANGE }
                    ?: return CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
                if (kind == KIND_WEIGHT_RATIO) {
                    values["attacker_weight"] = context.attackerWeight?.takeIf { it in WEIGHT_RANGE }
                        ?: return CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
                }
            }
            KIND_GYRO_BALL, KIND_ELECTRO_BALL -> {
                val attackerTailwind = context?.attackerTailwind ?: return CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
                val defenderTailwind = context.defenderTailwind ?: return CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
                if (attacker.stats.speed !in 1..999 || defender.stats.speed !in 1..999) {
                    return CalcLimitation.STAT_VALUES_OUT_OF_RANGE
                }
                // CFRU divides by the target's effective Speed, which truncation can bring to zero.
                if (kind == KIND_ELECTRO_BALL &&
                    effectiveSpeed(defender, values.getValue("weather"), defenderTailwind) == 0
                ) return CalcLimitation.STAT_VALUES_OUT_OF_RANGE
                values["attacker_speed"] = attacker.stats.speed
                values["attacker_speed_stage"] = attacker.boosts.spe + 6
                values["attacker_tailwind"] = if (attackerTailwind) 1 else 0
                values["defender_speed"] = defender.stats.speed
                values["defender_speed_stage"] = defender.boosts.spe + 6
                values["defender_tailwind"] = if (defenderTailwind) 1 else 0
                values["defender_status"] = defender.status
            }
            KIND_BOOST_COUNT -> {
                val accuracy = context?.attackerAccuracyStage ?: return CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
                val evasion = context.attackerEvasionStage ?: return CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
                val boosts = attacker.boosts
                val stages = listOf(boosts.atk, boosts.def, boosts.spa, boosts.spd, boosts.spe, accuracy, evasion)
                if (stages.any { it !in CalcCapabilityPolicy.BOOST_RANGE }) return CalcLimitation.BOOSTS_OUT_OF_RANGE
                values["attacker_positive_stages"] = stages.sumOf { it.coerceAtLeast(0) }
            }
        }
        return null
    }

    /** CFRU SpeedCalc for a target: stage, weather ability, Tailwind, paralysis, truncating each time. */
    private fun effectiveSpeed(target: Participant, weather: Int, tailwind: Boolean): Int {
        val stage = target.boosts.spe
        var speed = if (stage < 0) target.stats.speed * 2 / (2 - stage) else target.stats.speed * (2 + stage) / 2
        if (weather != 0 && weatherSpeedAbilities[target.ability] == weather) speed *= 2
        if (tailwind) speed *= 2
        if (target.status == STATUS_PARALYSIS) speed /= 2
        return speed
    }

    private data class Participant(
        val name: String,
        val nationalDex: Int,
        val stats: CalcRawStats,
        val curHp: Int,
        /** False when [curHp] is the full-HP default of a manual participant. */
        val hpObserved: Boolean,
        val maxHp: Int,
        val types: List<Int>,
        val boosts: StatBlock,
        val status: Int,
        val ability: Int,
        val item: ModelledItem
    )

    private fun participant(
        input: CalcPokemonInput,
        abilities: Set<Int>,
        isAttacker: Boolean,
        limitations: MutableSet<CalcLimitation>
    ): Participant? {
        fun refuse(reason: CalcLimitation): Nothing? {
            limitations += reason
            return null
        }

        val observed = input.unbound
        val live = input.origin == CalcInputOrigin.LIVE_READ
        val party = live && observed?.partyMoveIds != null
        if (live && (observed == null || input.boosts == null ||
                input.unknownFields.isNotEmpty() ||
                input.abilityId == null ||
                (!party && (observed.types == null || input.itemId == null)))
        ) return refuse(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)

        val speciesId = observed?.speciesId ?: SpeciesDatabase.getByName(input.species)?.id?.let(baseIdByDex::get)
        val species = speciesId?.takeIf(::isBaseSpecies)?.let(UnboundDataPack::getSpecies)
        if (species == null || input.species.trim().endsWith(UnboundDataPack.FORM_UNVERIFIED_SUFFIX, ignoreCase = true)) {
            return refuse(CalcLimitation.SPECIES_NOT_IN_PINNED_DATA)
        }
        val nationalDex = UnboundSpeciesTable.NATIONAL_DEX.getOrElse(speciesId) { 0 }
        if (input.level !in CalcCapabilityPolicy.LEVEL_RANGE) return refuse(CalcLimitation.LEVEL_OUT_OF_RANGE)

        val boosts = input.boosts ?: StatBlock()
        if (boosts.hp != 0 || listOf(boosts.atk, boosts.def, boosts.spa, boosts.spd, boosts.spe)
                .any { it !in CalcCapabilityPolicy.BOOST_RANGE }
        ) return refuse(CalcLimitation.BOOSTS_OUT_OF_RANGE)

        val types = observed?.types ?: listOfNotNull(species.type1, species.type2)
        val ids = types.mapNotNull(typeIds::get)
        if (types.size !in 1..2 || ids.size != types.size) {
            return refuse(CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED)
        }

        val (stats, maxHp) = if (observed != null) observed.stats to observed.maxHp
            else benchmarkStats(input, species) ?: return refuse(CalcLimitation.STAT_VALUES_OUT_OF_RANGE)
        if (listOf(stats.attack, stats.spAttack, stats.defense, stats.spDefense, maxHp).any { it !in 1..999 } ||
            (input.curHP != null && input.curHP !in 1..maxHp)
        ) return refuse(CalcLimitation.STAT_VALUES_OUT_OF_RANGE)

        val status = if (party) statusWord(observed?.partyStatus) else statusByName[input.status]
        // A sleeping attacker does not make an ordinary hit.
        if (status == null || (isAttacker && status in SLEEP_TURNS)) {
            return refuse(CalcLimitation.STATUS_NOT_MODELLED)
        }

        if (input.itemOutOfDomain) return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
        val namedItemId = if (isNoItem(input.item)) 0 else itemId(input.item)
            ?: return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
        val resolvedItemId = when {
            party -> {
                val pid = observed?.partyHeldItemId ?: return refuse(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
                if (input.itemId != null && input.itemId != pid) return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
                pid
            }
            live -> input.itemId ?: return refuse(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
            input.itemId != null -> input.itemId
            else -> namedItemId
        }
        if (input.item != null && namedItemId != resolvedItemId) {
            return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
        }
        val modelledItem = modelledItemsById[resolvedItemId]
            ?: return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)

        val namedAbilityId = input.ability?.let(::abilityId)
        val ability = when {
            live -> input.abilityId ?: return refuse(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
            input.abilityId != null -> input.abilityId
            input.ability != null -> namedAbilityId ?: return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
            else -> 0
        }
        if (ability !in abilities || (input.ability != null && namedAbilityId != ability)) {
            return refuse(CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
        }

        // HP-conditional abilities require observed curHP on live reads (never default to full HP).
        val needsObservedHp = (isAttacker && (ability in pinchAttackerAbilities || ability == ABILITY_DEFEATIST)) ||
            (!isAttacker && ability in fullHpDefenderAbilities)
        if (live && needsObservedHp && input.curHP == null) {
            return refuse(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
        }
        val curHp = input.curHP ?: maxHp

        if (party) limitations += CalcLimitation.UNBOUND_PARTY_OPERANDS_ASSUMED

        return Participant(
            name = species.name,
            nationalDex = nationalDex,
            stats = stats,
            curHp = curHp,
            hpObserved = input.curHP != null,
            maxHp = maxHp,
            types = ids,
            boosts = boosts,
            status = status,
            ability = ability,
            item = modelledItem
        )
    }

    private val SLEEP_TURNS = 1..7
    private const val STATUS_FROSTBITE = 32
    private const val STATUS_PARALYSIS = 64

    // status1 bits. Unbound enables FROSTBITE, so its freeze bit is Frostbite and does not stop moves.
    private val statusByName: Map<String?, Int> = mapOf(
        null to 0, "slp" to 1, "psn" to 8, "brn" to 16, "frz" to STATUS_FROSTBITE,
        "par" to STATUS_PARALYSIS, "tox" to 128
    )

    /** Reduces a raw party status word to one modelled condition; null when it is not exactly one. */
    private fun statusWord(raw: Long?): Int? =
        raw?.let { statusByName[CalcInputPreparation.statusNameOfWord(it)] }

    private val natureNames = listOf(
        "Hardy", "Lonely", "Brave", "Adamant", "Naughty", "Bold", "Docile", "Relaxed",
        "Impish", "Lax", "Timid", "Hasty", "Serious", "Jolly", "Naive", "Modest", "Mild",
        "Quiet", "Bashful", "Rash", "Calm", "Gentle", "Sassy", "Careful", "Quirky"
    )

    private fun benchmarkStats(input: CalcPokemonInput, species: SpeciesInfo): Pair<CalcRawStats, Int>? {
        val nature = natureNames.indexOfFirst { it.equals(input.nature ?: "Hardy", ignoreCase = true) }
        val ivs = input.ivs ?: StatBlock(31, 31, 31, 31, 31, 31)
        val evs = input.evs ?: StatBlock()
        if (nature < 0 ||
            listOf(ivs.hp, ivs.atk, ivs.def, ivs.spa, ivs.spd, ivs.spe).any { it !in CalcCapabilityPolicy.IV_RANGE } ||
            listOf(evs.hp, evs.atk, evs.def, evs.spa, evs.spd, evs.spe).any { it !in CalcCapabilityPolicy.EV_RANGE }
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
