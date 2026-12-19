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
    private val defenderMaxHp: Int
) {
    internal fun toJson(): JSONObject = JSONObject()
        .put("typeSystem", UnboundCalcInputs.TYPE_SYSTEM)
        .put("field", JSONObject().put("gameType", CalcGameTypes.SINGLES))
        .put("unbound", JSONObject(values))
        .put("display", JSONObject()
            .put("attackerName", attackerName)
            .put("defenderName", defenderName)
            .put("moveName", moveName)
            .put("defenderMaxHP", defenderMaxHp))
}

/** Adapts reviewed ordinary-hit operands to the bounded schema in unbound-cfru.js. */
internal object UnboundCalcInputs {
    const val TYPE_SYSTEM = "unbound_cfru"

    private const val MOVE_FLAG_SHEER_FORCE = 1 shl 0
    private const val MOVE_FLAG_CONTACT = 1 shl 1
    private const val MOVE_FLAG_PUNCH = 1 shl 2
    private const val MOVE_FLAG_BITE = 1 shl 3
    private const val MOVE_FLAG_RECOIL = 1 shl 4
    private const val MOVE_FLAG_PULSE = 1 shl 5
    private const val MOVE_FLAG_SOUND = 1 shl 6

    private const val HOLD_EFFECT_NONE = 0
    private const val HOLD_EFFECT_CHOICE = 29      // param: 0 = Choice Band, 1 = Choice Specs (Unbound gItems[176/177])
    private const val HOLD_EFFECT_ASSAULT_VEST = 70
    private const val HOLD_EFFECT_EVIOLITE = 71    // Unbound gItems[495]
    private const val HOLD_EFFECT_PLATE = 72       // param: CFRU type ID (Unbound Plates gItems[496..512])
    private const val HOLD_EFFECT_LIFE_ORB = 74
    private const val HOLD_EFFECT_EXPERT_BELT = 92
    private const val HOLD_EFFECT_MUSCLE_BAND = 112
    private const val HOLD_EFFECT_WISE_GLASSES = 119
    private const val HOLD_EFFECT_TYPE_BOOST = 129 // param: CFRU type ID (Unbound type-boost/Incense)

    // Audited exact-pack Unbound internal move IDs (194 ordinary single-hit fixed-power moves
    // across all 18 modern types). Strictly excludes status moves, multi-hit moves, fixed/level/
    // OHKO damage, cross-stat routing (Psyshock, Foul Play, Body Press), dynamic split/type,
    // variable-power moves (Eruption, Gyro Ball, Knock Off, Acrobatics, Facade, Hex, etc.),
    // screen-breaking moves (Brick Break), and always-crit moves.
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
        742, 753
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
        596, 607, 737
    )
    private val contactMoveIds: Set<Int> = setOf(
        1, 2, 5, 7, 8, 9, 10, 15, 17, 21, 22, 25, 29, 33, 34, 36,
        38, 44, 64, 65, 66, 70, 98, 122, 127, 141, 152, 158, 163, 172, 183, 185,
        209, 211, 223, 224, 231, 232, 238, 242, 245, 249, 276, 299, 305, 309, 310, 325,
        332, 337, 342, 344, 348, 357, 358, 361, 363, 365, 366, 371, 375, 376, 379, 380,
        382, 387, 390, 397, 398, 400, 401, 403, 406, 410, 417, 423, 424, 431, 432, 433,
        434, 442, 447, 455, 463, 545, 550, 559, 593, 596, 610, 663, 728, 753
    )
    private val punchMoveIds: Set<Int> = setOf(
        5, 7, 8, 9, 183, 223, 309, 325, 363, 371, 379, 593, 663
    )
    private val biteMoveIds: Set<Int> = setOf(44, 158, 242, 305, 431, 432, 433)
    private val recoilMoveIds: Set<Int> = setOf(36, 38, 66, 344, 361, 380, 423, 434, 447, 545)
    private val pulseMoveIds: Set<Int> = setOf(352, 359, 367, 370, 517)
    private val soundMoveIds: Set<Int> = setOf(304, 362, 418, 473)

    private val typeIds = ((0..8) + (10..17) + 23).associateBy(PokemonType::fromGbaId)

    // Exact Unbound/CFRU internal ability IDs (verified in UnboundNameTables.ABILITY).
    private val attackerAbilities = setOf(
        0, 37, 55, 62, 65, 66, 67, 68, 72, 73, 82, 85, 88, 91, 92, 93, 95, 96, 99,
        127, 128, 129, 147, 174, 177, 215, 236, 246, 259
    )
    private val defenderAbilities = setOf(
        0, 10, 11, 18, 25, 26, 31, 47, 80, 81, 97, 98, 101, 113, 131, 148, 161,
        166, 169, 177, 246, 248, 261
    )
    private val pinchAttackerAbilities = setOf(65, 66, 67, 68) // Overgrow, Blaze, Torrent, Swarm
    private val fullHpDefenderAbilities = setOf(81, 169)       // Multiscale, Shadow Shield
    private val flagSensitiveAttackerAbilities = setOf(91, 92, 93, 127, 128, 129, 246)
    private val flagSensitiveDefenderAbilities = setOf(161, 246)

    private val abilityNames = (attackerAbilities + defenderAbilities).mapNotNull { id ->
        val ability = UnboundDataPack.getAbility(id) as? DeclaredAbility.Declared
        ability?.name?.lowercase()?.let { it to id }
    }.toMap()

    private data class ModelledItem(
        val unboundItemId: Int,
        val attackerEffect: Int = HOLD_EFFECT_NONE,
        val attackerParam: Int = 0,
        val defenderEffect: Int = HOLD_EFFECT_NONE
    )

    // Exact Unbound internal item IDs verified from UnboundNameTables.ITEM.
    private val modelledItemsById: Map<Int, ModelledItem> = listOf(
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
        ModelledItem(512, attackerEffect = HOLD_EFFECT_PLATE, attackerParam = 23)       // Pixie Plate
    ).associateBy { it.unboundItemId }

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
        return flags
    }

    /**
     * Live-battle Singles entrypoint gated strictly on [RomHackProfile.battleStateReadVerified].
     *
     * Refuses with [CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE] when the profile has not
     * verified live battle state reads, refuses Doubles / terrain / unmodelled weather, and requires
     * both active Singles battlers to provide complete LIVE_READ battle observations (never party
     * fallback).
     */
    fun prepareLiveBattleSingles(
        profile: RomHackProfile,
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>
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
        return prepare(request, limitations)
    }

    fun prepare(
        request: DamageCalculationRequest,
        limitations: MutableSet<CalcLimitation>
    ): CalcUnboundOperands? {
        fun refuse(reason: CalcLimitation): Nothing? {
            limitations += reason
            return null
        }

        if (request.field.gameType != CalcGameTypes.SINGLES || request.field.terrain != null) {
            return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        }
        val weather = when (request.field.weather) {
            null -> 0
            "Rain" -> 1
            "Sand" -> 8
            "Sun" -> 32
            else -> return refuse(CalcLimitation.FIELD_CONDITION_NOT_MODELLED)
        }
        val move = UnboundDataPack.getMoveByName(request.move.name)
            ?: return refuse(CalcLimitation.MOVE_NOT_IN_PINNED_DATA)
        if (request.attacker.unbound?.partyMoveIds?.let { move.id !in it } == true ||
            request.attacker.unbound?.liveMoveIds?.let { move.id !in it } == true
        ) {
            return refuse(CalcLimitation.MOVE_NOT_IN_PINNED_DATA)
        }
        val moveType = typeIds[move.type]
        if (move.id !in ordinaryMoves || move.category == MoveCategory.STATUS ||
            move.power !in 1..150 || moveType == null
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

        if (attacker.ability in flagSensitiveAttackerAbilities ||
            defender.ability in flagSensitiveDefenderAbilities
        ) {
            values["move_flags"] = computeMoveFlags(move.id)
        }
        if (attacker.item.attackerEffect == HOLD_EFFECT_CHOICE ||
            attacker.item.attackerEffect == HOLD_EFFECT_PLATE ||
            attacker.item.attackerEffect == HOLD_EFFECT_TYPE_BOOST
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

        return CalcUnboundOperands(
            values = values,
            attackerName = attacker.name,
            defenderName = defender.name,
            moveName = move.name,
            defenderMaxHp = defender.maxHp
        )
    }

    private data class Participant(
        val name: String,
        val nationalDex: Int,
        val stats: CalcRawStats,
        val curHp: Int,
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

        val status = if (party) observed?.partyStatus else when (input.status) {
            null -> 0L
            "brn" -> 16L
            else -> null
        }
        val statusWord = when (status) {
            0L -> 0
            16L -> 16
            else -> return refuse(CalcLimitation.STATUS_NOT_MODELLED)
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
        val needsObservedHp = (isAttacker && ability in pinchAttackerAbilities) ||
            (!isAttacker && ability in fullHpDefenderAbilities)
        if (live && needsObservedHp && input.curHP == null) {
            return refuse(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN)
        }
        val curHp = input.curHP ?: maxHp

        if (party) limitations += CalcLimitation.UNBOUND_PARTY_OPERANDS_ASSUMED

        return Participant(species.name, nationalDex, stats, curHp, maxHp, ids, boosts, statusWord, ability, modelledItem)
    }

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
