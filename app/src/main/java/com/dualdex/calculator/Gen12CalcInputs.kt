package com.dualdex.calculator

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.gen12.Gen12GameSystem
import com.dualdex.pokemon.gen12.Gen1DataPack
import com.dualdex.pokemon.gen12.Gen2DataPack
import com.dualdex.pokemon.gen12.Gen2Items
import com.dualdex.pokemon.gen12.Gen2MapNames
import com.dualdex.pokemon.gen12.RetailGbDataPack
import com.dualdex.romhack.RomHackProfile
import com.dualdex.system.SystemId
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * The Gen 1 badge stat boosts (x9/8). Only ever built from an observed badge byte: null means
 * "not observed", and an unobserved badge never boosts a stat.
 */
data class CalcGen12Badges(
    val atk: Boolean = false,
    val def: Boolean = false,
    val spe: Boolean = false,
    val spc: Boolean = false
) {
    companion object {
        /** [mask] is `wObtainedBadges`: Boulder boosts Attack, Thunder Defense, Soul Speed, Volcano Special. */
        fun fromGen1Mask(mask: Int): CalcGen12Badges = CalcGen12Badges(
            atk = mask and (1 shl 0) != 0,
            def = mask and (1 shl 2) != 0,
            spe = mask and (1 shl 4) != 0,
            spc = mask and (1 shl 6) != 0
        )
    }
}

/**
 * Gen 1/2 facts the shared participant fields cannot carry.
 *
 * DVs and 16-bit Stat Exp travel in [CalcPokemonInput.ivs] / [CalcPokemonInput.evs], with the single
 * Special value in both `spa` and `spd`; the HP DV is always derived from the other four.
 *
 * Two kinds of stat can replace a computed one, and 0 in either means "not supplied":
 * - [finalStats] are battle-struct stats that already include stages, badge boosts and burn. The engine
 *   uses them as they are, except on a critical hit, which ignores them. Their `hp` is unused.
 * - [rawStats] are status-screen or party-record stats. Stages, badges, burn and screens still apply to
 *   them, and a critical hit uses them. `rawStats.hp` is the maximum HP behind every percentage, KO
 *   chance and description.
 *
 * @property isActiveBattler whether a live participant is fighting right now, and so must bring its
 *   [finalStats]. Only a benched switch candidate, which has nothing but its party record, is false.
 * @property happiness 0..255, which decides the power of Return and Frustration; null when unknown.
 * @property blockers why this observation must not be calculated with, for example because the battle
 *   and party records disagree about which Pokemon it is.
 */
data class CalcGen12Participant(
    val finalStats: StatBlock? = null,
    val isActiveBattler: Boolean = true,
    val badges: CalcGen12Badges? = null,
    val rawStats: StatBlock? = null,
    val happiness: Int? = null,
    val blockers: Set<CalcLimitation> = emptySet()
)

/** One side of a [CalcGen12Operands] request, already validated by [Gen12CalcInputs.prepare]. */
data class CalcGen12Side(
    val species: String,
    val level: Int,
    val dvs: StatBlock,
    val statExp: StatBlock,
    val boosts: StatBlock,
    val status: String?,
    val curHp: Int?,
    val item: String?,
    val finalStats: StatBlock?,
    val badges: CalcGen12Badges?,
    val rawStats: StatBlock? = null
)

/** The exact operands sent to `gen12_calc_bundle.js`; see `tools/calc-bundler/gen12_entry.js`. */
data class CalcGen12Operands(
    val gen: Int,
    val attacker: CalcGen12Side,
    val defender: CalcGen12Side,
    val moveName: String,
    val isCrit: Boolean,
    val weather: String?,
    val defenderReflect: Boolean,
    val defenderLightScreen: Boolean,
    /** Return and Frustration only: their power at the user's happiness. */
    val movePower: Int? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("gen", gen)
        put("attacker", sideJson(attacker))
        put("defender", sideJson(defender))
        put("move", JSONObject().put("name", moveName).put("isCrit", isCrit).apply {
            movePower?.let { put("overrides", JSONObject().put("basePower", it)) }
        })
        put("field", JSONObject().apply {
            weather?.let { put("weather", it) }
            put("defenderSide", JSONObject()
                .put("isReflect", defenderReflect)
                .put("isLightScreen", defenderLightScreen))
        })
    }

    private fun sideJson(side: CalcGen12Side): JSONObject = JSONObject().apply {
        put("species", side.species)
        put("level", side.level)
        put("dvs", JSONObject()
            .put("atk", side.dvs.atk).put("def", side.dvs.def)
            .put("spe", side.dvs.spe).put("spc", side.dvs.spa))
        put("statExp", JSONObject()
            .put("hp", side.statExp.hp).put("atk", side.statExp.atk).put("def", side.statExp.def)
            .put("spe", side.statExp.spe).put("spc", side.statExp.spa))
        put("boosts", splitSpecial(side.boosts))
        side.status?.let { put("status", it) }
        side.curHp?.let { put("curHP", it) }
        side.item?.let { put("item", it) }
        side.rawStats?.let { supplied(splitSpecial(it).put("hp", it.hp)) }?.let { put("rawStats", it) }
        side.finalStats?.let { supplied(splitSpecial(it)) }?.let { put("liveStats", it) }
        side.badges?.let {
            put("badges", JSONObject()
                .put("atk", it.atk).put("def", it.def).put("spe", it.spe).put("spc", it.spc))
        }
    }

    /** Only the stats that were supplied, or null when none was. */
    private fun supplied(stats: JSONObject): JSONObject? = stats.apply {
        keys().asSequence().toList().forEach { if (getInt(it) == 0) remove(it) }
    }.takeIf { it.length() > 0 }

    /** Gen 1 has one Special stat (`spc`); Gen 2 splits it. */
    private fun splitSpecial(block: StatBlock): JSONObject = JSONObject().apply {
        put("atk", block.atk)
        put("def", block.def)
        put("spe", block.spe)
        if (gen == 1) {
            put("spc", block.spa)
        } else {
            put("spa", block.spa)
            put("spd", block.spd)
        }
    }
}

/**
 * Adapts a shared calculation request to the Gen 1 (Red/Blue/Yellow) and Gen 2 (Gold/Silver/Crystal)
 * engine. Every input is validated here and an input the engine cannot represent is refused with a
 * named limitation; nothing is silently dropped except nature and ability, which these games lack.
 */
object Gen12CalcInputs {
    const val GEN1_TYPE_SYSTEM = "gen1_rby"
    const val GEN2_TYPE_SYSTEM = "gen2_gsc"
    const val ROLL_COUNT = 39
    const val MAX_DV = 15
    const val MAX_STAT_EXP = 65535
    const val MAX_STAT = 999

    /** Exact retail profiles only: Crystal Clear and other hacks reuse the pack but not the rules. */
    private val RULESET_BY_PROFILE_ID = mapOf(
        "gb_red" to CalcRuleset.GEN1_RBY,
        "gb_blue" to CalcRuleset.GEN1_RBY,
        "gb_yellow" to CalcRuleset.GEN1_RBY,
        "gbc_gold" to CalcRuleset.GEN2_GSC,
        "gbc_silver" to CalcRuleset.GEN2_GSC,
        "gbc_crystal" to CalcRuleset.GEN2_GSC
    )

    /** Fields these games do not have, so a live read without them is still complete. */
    private val FIELDS_ABSENT_FROM_GEN12 = setOf(CalcInputField.NATURE, CalcInputField.ABILITY)

    /** Battle statuses the engine models. */
    private val STATUSES = setOf("brn", "par", "psn", "tox", "slp", "frz")
    private val GEN2_WEATHER = listOf("Sun", "Rain", "Sand")

    /** Held items other than type boosters that change damage. */
    private val DAMAGE_ITEMS = setOf("Thick Club", "Light Ball", "Metal Powder")

    /**
     * Damaging moves the engine has no honest single-hit answer for: multi-hit moves (it returns a
     * matrix), one-hit KOs, and moves whose damage depends on unread or random state, several of
     * which it would report as 0 damage.
     */
    private val UNMODELLED_MOVES = setOf(
        "Double Slap", "Comet Punch", "Double Kick", "Fury Attack", "Twineedle", "Pin Missile",
        "Spike Cannon", "Barrage", "Fury Swipes", "Bonemerang", "Triple Kick", "Bone Rush", "Beat Up",
        "Guillotine", "Horn Drill", "Fissure", "Counter", "Mirror Coat", "Bide", "Psywave",
        "Super Fang", "Magnitude", "Present"
    )

    /** Moves that get stronger with consecutive use, which no battle read counts. */
    private val TURN_DEPENDENT_MOVES = setOf("Rollout", "Fury Cutter", "Rage")
    private const val RETURN = "Return"
    private const val FRUSTRATION = "Frustration"

    /** Whether [moveName]'s power is set by the user's happiness. */
    fun usesHappiness(moveName: String): Boolean =
        moveName.equals(RETURN, ignoreCase = true) || moveName.equals(FRUSTRATION, ignoreCase = true)

    /** Gen 2 power of Return or Frustration, or null when [happiness] is missing or impossible. */
    fun happinessPower(moveName: String, happiness: Int?): Int? {
        if (happiness == null || happiness !in 0..255) return null
        val points = if (moveName.equals(FRUSTRATION, ignoreCase = true)) 255 - happiness else happiness
        return (points * 10 / 25).coerceAtLeast(1)
    }

    /** What a Gen 1/2 estimate leaves out and the player has to know, beyond it being an estimate. */
    private val CAVEATS = setOf(
        CalcLimitation.GEN12_BADGE_BOOST_UNOBSERVED,
        CalcLimitation.GEN12_LIVE_FIELD_UNREAD,
        CalcLimitation.GEN12_FIRST_USE_POWER_ASSUMED
    )

    /** The text to show next to an estimate that carries [limitations], or null when there is none. */
    fun caveatText(limitations: Collection<CalcLimitation>): String? =
        limitations.filter { it in CAVEATS }.distinct().takeIf { it.isNotEmpty() }
            ?.joinToString("; ", transform = CalcCapabilityVerdict::describe)
            ?.replaceFirstChar { it.uppercase() }

    fun isGen12(ruleset: CalcRuleset?): Boolean =
        ruleset == CalcRuleset.GEN1_RBY || ruleset == CalcRuleset.GEN2_GSC

    fun isTypeSystem(typeSystem: String?): Boolean =
        typeSystem == GEN1_TYPE_SYSTEM || typeSystem == GEN2_TYPE_SYSTEM

    fun packFor(ruleset: CalcRuleset): RetailGbDataPack =
        if (ruleset == CalcRuleset.GEN1_RBY) Gen1DataPack else Gen2DataPack

    /** The Gen 1/2 ruleset of a registered retail profile, or null. */
    fun rulesetFor(profile: RomHackProfile): CalcRuleset? {
        val ruleset = RULESET_BY_PROFILE_ID[profile.id] ?: return null
        val pack = packFor(ruleset)
        return ruleset.takeIf {
            profile.gameDataPackId.equals(pack.id, ignoreCase = true) &&
                profile.engine.trim().equals("Gen ${pack.generation}", ignoreCase = true) &&
                !profile.hasPhysSpecSplit && profile.customSpecies.isEmpty()
        }
    }

    /**
     * The profile behind a ruleset the user picks by hand in the Calc tab while another game (or no
     * game) is running. It asserts nothing about a ROM, so it can never authorize a live read.
     */
    fun manualProfile(ruleset: CalcRuleset): RomHackProfile {
        require(isGen12(ruleset)) { "$ruleset is not a Gen 1/2 ruleset" }
        val gen1 = ruleset == CalcRuleset.GEN1_RBY
        return RomHackProfile(
            id = if (gen1) "gb_red" else "gbc_crystal",
            name = if (gen1) "Gen 1 (RBY)" else "Gen 2 (GSC)",
            baseGame = if (gen1) "Red" else "Crystal",
            gameId = 0,
            engine = if (gen1) "Gen 1" else "Gen 2",
            gameDataPackId = packFor(ruleset).id,
            system = if (gen1) SystemId.GB else SystemId.GBC
        )
    }

    /** The unified HP DV: the low bit of the Attack, Defense, Speed and Special DVs. */
    fun hpDv(atk: Int, def: Int, spe: Int, spc: Int): Int =
        (atk and 1 shl 3) or (def and 1 shl 2) or (spe and 1 shl 1) or (spc and 1)

    /**
     * Damage-relevant fields a live read left unknown. Ability and nature do not exist in these
     * games, nor do held items in Gen 1, so their absence is not missing evidence.
     */
    fun unknownLiveFields(ruleset: CalcRuleset, request: DamageCalculationRequest): List<CalcInputField> =
        request.unknownLiveFields().filterNot {
            it in FIELDS_ABSENT_FROM_GEN12 || (it == CalcInputField.ITEM && ruleset == CalcRuleset.GEN1_RBY)
        }

    /**
     * Whether [input] is a live battler without its battle-struct stats. Its party record cannot stand
     * in for them: stages, badge boosts and burn would be missing or applied a second time. [inBattle]
     * makes a live read that does not say what it is count as a battler.
     */
    fun lacksBattleStats(input: CalcPokemonInput, inBattle: Boolean): Boolean =
        input.origin == CalcInputOrigin.LIVE_READ && input.gen12?.finalStats == null &&
            (input.gen12?.isActiveBattler ?: inBattle)

    /** Canonical name of a selectable Gen 2 item, or null when [name] is not a Gen 2 item. */
    fun gen2ItemId(name: String, variant: Gen2MapNames.Variant = Gen2MapNames.Variant.CRYSTAL): Int? =
        (1..255).firstOrNull { Gen2Items.name(it, variant)?.equals(name.trim(), ignoreCase = true) == true }

    /** Items that change damage, for the manual picker. */
    val damageItemNames: List<String> by lazy {
        // The ids only Crystal uses are key items without a damage effect, so one list serves all three.
        (1..255).mapNotNull { id ->
            Gen2Items.name(id, Gen2MapNames.Variant.CRYSTAL)?.takeIf { affectsDamage(id, it) }
        }.sorted()
    }

    private fun affectsDamage(id: Int, name: String): Boolean =
        Gen2Items.boostedType(id) != null || name in DAMAGE_ITEMS

    /** Whether the engine can answer for [moveName]; used by the picker and by [prepare]. */
    fun isModelledMove(ruleset: CalcRuleset, moveName: String): Boolean {
        val move = packFor(ruleset).getMoveByName(moveName) ?: return false
        return move.category != MoveCategory.STATUS && move.name !in UNMODELLED_MOVES
    }

    /**
     * Validates [request] for [ruleset], adding a limitation for everything the engine cannot
     * represent. Returns null when any of them blocks the calculation. [profile] decides which Gen 2
     * item table applies.
     */
    internal fun prepare(
        profile: RomHackProfile,
        ruleset: CalcRuleset,
        request: DamageCalculationRequest,
        limitations: MutableCollection<CalcLimitation>
    ): CalcGen12Operands? {
        val pack = packFor(ruleset)
        val gen = pack.generation

        val itemVariant = Gen12GameSystem.forProfile(profile)?.itemVariant

        val move = pack.getMoveByName(request.move.name)
        var movePower: Int? = null
        if (move == null) {
            limitations += CalcLimitation.MOVE_NOT_IN_PINNED_DATA
        } else if (!isModelledMove(ruleset, move.name)) {
            limitations += CalcLimitation.GEN12_MOVE_NOT_MODELLED
        } else if (move.name in TURN_DEPENDENT_MOVES) {
            // By hand the user can still ask for the first use; a live battle may be further along.
            limitations += if (request.isFromLiveRead()) {
                CalcLimitation.GEN12_MOVE_NOT_MODELLED
            } else {
                CalcLimitation.GEN12_FIRST_USE_POWER_ASSUMED
            }
        } else if (usesHappiness(move.name)) {
            movePower = happinessPower(move.name, request.attacker.gen12?.happiness)
            if (movePower == null) limitations += CalcLimitation.GEN12_HAPPINESS_UNKNOWN
        }

        val rawWeather = request.field.weather?.trim()?.takeIf { it.isNotEmpty() && !it.equals("None", true) }
        val weather = rawWeather?.let { raw ->
            GEN2_WEATHER.firstOrNull { gen == 2 && it.equals(raw, ignoreCase = true) }
        }
        if (request.field.gameType != CalcGameTypes.SINGLES || request.field.terrain != null ||
            (rawWeather != null && weather == null)
        ) limitations += CalcLimitation.FIELD_CONDITION_NOT_MODELLED

        val attacker = prepareSide(pack, itemVariant, request.attacker, limitations)
        val defender = prepareSide(pack, itemVariant, request.defender, limitations)

        // Gen 1: the attacker's badges raise its offence and the defender's its bulk, so an unknown on
        // either side matters. Gen 2 adds a badge bonus per move type that the engine does not model.
        val badgesKnown = gen == 1 && listOf(request.attacker, request.defender).all {
            it.gen12?.badges != null || (it.gen12?.finalStats?.let(::isComplete) == true)
        }
        if (!badgesKnown) limitations += CalcLimitation.GEN12_BADGE_BOOST_UNOBSERVED

        if (move == null || attacker == null || defender == null ||
            limitations.any { it.blocksCalculation }
        ) return null
        return CalcGen12Operands(
            gen = gen,
            attacker = attacker,
            defender = defender,
            moveName = move.name,
            isCrit = request.move.isCrit,
            weather = weather,
            defenderReflect = request.field.defenderSide?.isReflect == true,
            defenderLightScreen = request.field.defenderSide?.isLightScreen == true,
            movePower = movePower
        )
    }

    private fun isComplete(stats: StatBlock): Boolean =
        listOf(stats.atk, stats.def, stats.spa, stats.spd).all { it > 0 }

    private fun prepareSide(
        pack: RetailGbDataPack,
        itemVariant: Gen2MapNames.Variant?,
        input: CalcPokemonInput,
        limitations: MutableCollection<CalcLimitation>
    ): CalcGen12Side? {
        val blockers = mutableListOf<CalcLimitation>()
        val gen1 = pack.generation == 1
        fun unified(block: StatBlock) = block.spa == block.spd
        fun StatBlock.all() = listOf(hp, atk, def, spa, spd, spe)

        val species = pack.getSpeciesByName(input.species)
        if (species == null) blockers += CalcLimitation.SPECIES_NOT_IN_PINNED_DATA
        if (input.level !in 1..100) blockers += CalcLimitation.LEVEL_OUT_OF_RANGE

        // A manual entry defaults to perfect DVs and no Stat Exp; a live read must supply both.
        if (input.origin == CalcInputOrigin.LIVE_READ && (input.ivs == null || input.evs == null)) {
            blockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
        }
        val dvs = input.ivs ?: StatBlock(MAX_DV, MAX_DV, MAX_DV, MAX_DV, MAX_DV, MAX_DV)
        val statExp = input.evs ?: StatBlock()
        if (dvs.all().any { it !in 0..MAX_DV } || !unified(dvs) ||
            statExp.all().any { it !in 0..MAX_STAT_EXP } || !unified(statExp)
        ) blockers += CalcLimitation.STAT_VALUES_OUT_OF_RANGE

        val boosts = input.boosts ?: StatBlock()
        if (boosts.all().any { it !in -6..6 } || (gen1 && !unified(boosts))) {
            blockers += CalcLimitation.BOOSTS_OUT_OF_RANGE
        }

        blockers += input.gen12?.blockers.orEmpty()
        val finalStats = input.gen12?.finalStats
        val rawStats = if (input.origin == CalcInputOrigin.LIVE_READ) {
            liveRawStats(input, finalStats, blockers)
        } else {
            input.gen12?.rawStats
        }
        for (stats in listOfNotNull(finalStats, rawStats)) {
            if (stats.all().any { it !in 0..MAX_STAT } || (gen1 && !unified(stats))) {
                blockers += CalcLimitation.STAT_VALUES_OUT_OF_RANGE
            }
        }

        val status = input.status?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (status != null && status !in STATUSES) blockers += CalcLimitation.STATUS_NOT_MODELLED

        val item = resolveItem(itemVariant, input, blockers)

        limitations += blockers
        if (blockers.isNotEmpty() || species == null) return null
        return CalcGen12Side(
            species = species.name,
            level = input.level,
            dvs = dvs,
            statExp = statExp,
            boosts = boosts,
            // A battle-struct Attack already contains the burn halving; sending the status too would
            // halve it twice, which the engine refuses. A status-screen Attack does not contain it.
            status = status?.takeUnless { it == "brn" && (finalStats?.atk ?: 0) > 0 },
            curHp = input.curHP,
            item = item,
            finalStats = finalStats,
            badges = input.gen12?.badges?.takeIf { gen1 },
            rawStats = rawStats
        )
    }

    /**
     * The unmodified stats behind a live participant, refusing one that cannot be fighting.
     *
     * An active battler has to bring its own [finalStats], so only its maximum HP is taken from here. A
     * benched one has just its party record, which is exactly what the games load when it is sent out,
     * before burn and badge boosts.
     */
    private fun liveRawStats(
        input: CalcPokemonInput,
        finalStats: StatBlock?,
        blockers: MutableCollection<CalcLimitation>
    ): StatBlock? {
        val record = input.unbound
        val stats = finalStats ?: record?.stats?.let {
            StatBlock(atk = it.attack, def = it.defense, spa = it.spAttack, spd = it.spDefense, spe = it.speed)
        }
        val maxHp = record?.maxHp ?: 0
        val curHp = input.curHP ?: 0
        if (curHp <= 0) blockers += CalcLimitation.GEN12_BATTLER_FAINTED
        if (lacksBattleStats(input, inBattle = false) || stats == null || maxHp <= 0 || curHp > maxHp ||
            listOf(stats.atk, stats.def, stats.spa, stats.spd, stats.spe).any { it <= 0 }
        ) blockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
        return if (finalStats != null) StatBlock(hp = maxHp.coerceAtLeast(0)) else stats?.copy(hp = maxHp)
    }

    /**
     * The engine name of a damage-relevant item, or null when there is none to apply. [variant] is null
     * in Gen 1, which has no held items.
     */
    private fun resolveItem(
        variant: Gen2MapNames.Variant?,
        input: CalcPokemonInput,
        blockers: MutableCollection<CalcLimitation>
    ): String? {
        // A live read carries the numeric id; its display name came from another game's item table.
        val live = input.origin == CalcInputOrigin.LIVE_READ
        val name = input.item?.trim()?.takeIf { it.isNotEmpty() && it != CalcInputPreparation.NO_ITEM }
        val id = if (live) {
            input.unbound?.partyHeldItemId ?: run {
                if (variant != null) blockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
                return null
            }
        } else {
            name?.let { typed -> variant?.let { gen2ItemId(typed, it) } ?: -1 } ?: 0
        }
        if (id == 0) return null
        val itemName = variant?.let { Gen2Items.name(id, it) }
        if (itemName == null) {
            blockers += CalcLimitation.GEN12_ITEM_NOT_MODELLED
            return null
        }
        return itemName.takeIf { affectsDamage(id, it) }
    }

    internal fun validRolls(rolls: List<Int>, min: Int, max: Int): Boolean =
        rolls.size == ROLL_COUNT && rolls.first() == min && rolls.last() == max && min >= 0 &&
            rolls.zipWithNext().all { (low, high) -> low <= high }

    /** OHKO chance as the engine's description words it: rounded to tenths, without a trailing ".0". */
    internal fun koChanceText(koRolls: Int): String = when (koRolls) {
        0 -> ""
        ROLL_COUNT -> "guaranteed OHKO"
        else -> {
            val tenths = (koRolls * 1000.0 / ROLL_COUNT).roundToInt()
            val percent = if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10}.${tenths % 10}"
            "$percent% chance to OHKO"
        }
    }

    /** Parses the engine's answer; anything malformed or from the wrong ruleset is an error. */
    internal fun parseResponse(request: DamageCalculationRequest, json: String): DamageCalculationResponse {
        val invalid = DamageCalculationResponse(success = false, error = "Invalid Gen 1/2 calculator result")
        val operands = request.gen12Operands ?: return invalid
        val result = runCatching { JSONObject(json) }.getOrNull() ?: return invalid
        if (result.opt("success") != true) {
            return DamageCalculationResponse(success = false, error = result.optString("error", "Unknown error"))
        }
        val damage = result.optJSONArray("damage") ?: return invalid
        val rolls = (0 until damage.length()).map { damage.opt(it) as? Int ?: return invalid }
        val min = result.opt("minDamage") as? Int ?: return invalid
        val max = result.opt("maxDamage") as? Int ?: return invalid
        // The engine's own maximum HP, so percentages here agree with its description and KO text.
        val maxHp = result.optJSONObject("defenderRawStats")?.opt("hp") as? Int ?: return invalid
        val suppliedHp = operands.defender.rawStats?.hp?.takeIf { it > 0 }
        if (result.opt("ruleset") != request.typeSystem || result.opt("gen") != operands.gen ||
            maxHp <= 0 || (suppliedHp != null && suppliedHp != maxHp) || !validRolls(rolls, min, max)
        ) return invalid

        val remainingHp = operands.defender.curHp?.takeIf { it > 0 } ?: maxHp
        val koRolls = rolls.count { it >= remainingHp }
        return DamageCalculationResponse(
            success = true,
            minDamage = min,
            maxDamage = max,
            range = rolls,
            damageRolls = rolls,
            desc = result.optString("desc", ""),
            moveName = operands.moveName,
            moveCategory = result.optString("moveCategory", ""),
            moveType = result.optString("moveType", ""),
            movePower = result.optInt("movePower", 0),
            attackerName = operands.attacker.species,
            defenderName = operands.defender.species,
            defenderMaxHP = maxHp,
            koChanceText = koChanceText(koRolls)
        )
    }
}
