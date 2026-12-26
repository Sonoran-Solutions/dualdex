package com.dualdex.calculator

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.NatureTable
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.nds.Gen4DataPack
import com.dualdex.pokemon.nds.Gen5DataPack
import com.dualdex.pokemon.nds.NdsDataPack
import com.dualdex.pokemon.nds.NdsDrayanoOverrides
import com.dualdex.pokemon.nds.NdsFormes
import com.dualdex.pokemon.nds.NdsGen4Variant
import com.dualdex.pokemon.nds.NdsGen5Variant
import com.dualdex.pokemon.nds.NdsHackRules
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.system.SystemId
import org.json.JSONArray
import org.json.JSONObject

/** Gen 4/5 facts the shared participant fields cannot carry. Null means "not given". */
data class CalcGen45Participant(
    /**
     * Stats without stages that replace the computed ones. In manual entry 0 means "not supplied"; a live
     * read has to supply every one, and a 0 there is refused.
     */
    val stats: StatBlock? = null,
    /** "M", "F" or "N". */
    val gender: String? = null,
    /** 0..255, for Return and Frustration. */
    val friendship: Int? = null,
    /** Flash Fire, Plus, Minus, Slow Start, Unburden, Intimidate or Download is currently in effect. */
    val isAbilityActive: Boolean = false,
    /** One or two types that replace the species' own: a hack's typing, or one read from a battle. */
    val types: List<String>? = null,
    /** All six base stats of a hack's version of the species. */
    val baseStats: StatBlock? = null,
    /** Live reads only: an active battler rather than a party record. */
    val isBattler: Boolean = false,
    /** Reasons found while reading this participant from the game. */
    val blockers: Set<CalcLimitation> = emptySet()
)

/** What a Gen 4/5 move needs beyond its name. The overrides carry a hack's changed values. */
data class CalcGen45Move(
    val hits: Int? = null,
    val type: String? = null,
    val basePower: Int? = null,
    val category: MoveCategory? = null
)

data class CalcGen45Side(
    val isSafeguard: Boolean = false,
    val isTailwind: Boolean = false,
    val isProtected: Boolean = false,
    val isForesight: Boolean = false,
    /** Attacker's side, Doubles only. */
    val isHelpingHand: Boolean = false,
    /** Defender's side, Gen 5 Doubles only. */
    val isFriendGuard: Boolean = false,
    /** Hazards count towards the KO chance, not the damage. */
    val isStealthRock: Boolean = false,
    val spikes: Int = 0
)

data class CalcGen45Field(
    val isGravity: Boolean = false,
    val isTrickRoom: Boolean = false,
    val attackerSide: CalcGen45Side = CalcGen45Side(),
    val defenderSide: CalcGen45Side = CalcGen45Side(),
    /** Use the Fairy type of a hack that adds it; see [NdsDrayanoOverrides]. */
    val hasFairyType: Boolean = false
)

/** One side of [CalcGen45Operands]: canonical names, plus the request values as validated. */
data class CalcGen45Combatant(
    val species: String,
    val nature: String?,
    val ability: String?,
    val item: String?,
    /** Something without a damage effect is held that the engine has no record of; [item] is then null. */
    val hasInertHeldItem: Boolean,
    val types: List<String>?,
    val input: CalcPokemonInput
)

/** The exact operands sent to `gen45_calc_bundle.js`; see `tools/calc-bundler/gen45_entry.js`. */
data class CalcGen45Operands(
    val gen: Int,
    val attacker: CalcGen45Combatant,
    val defender: CalcGen45Combatant,
    val moveName: String,
    val isCrit: Boolean,
    val move: CalcGen45Move,
    /** Set for a Fairy move this generation does not have; [move] then holds all its values. */
    val customMoveTarget: String?,
    val gameType: String,
    val weather: String?,
    val screens: SideConditions,
    val field: CalcGen45Field
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("gen", gen)
        if (field.hasFairyType) put("allowFairyOverride", true)
        put("attacker", combatantJson(attacker))
        put("defender", combatantJson(defender))
        put("move", moveJson())
        put("field", JSONObject().apply {
            put("gameType", gameType)
            weather?.let { put("weather", it) }
            put("isGravity", field.isGravity)
            put("isTrickRoom", field.isTrickRoom)
            put("attackerSide", sideJson(field.attackerSide))
            put("defenderSide", sideJson(field.defenderSide)
                .put("isReflect", screens.isReflect)
                .put("isLightScreen", screens.isLightScreen))
        })
    }

    private fun moveJson() = JSONObject().apply {
        put("name", moveName)
        put("isCrit", isCrit)
        move.hits?.let { put("hits", it) }
        val overrides = JSONObject()
        move.type?.let { overrides.put("type", it) }
        move.basePower?.let { overrides.put("basePower", it) }
        move.category?.let { overrides.put("category", if (it == MoveCategory.PHYSICAL) "Physical" else "Special") }
        customMoveTarget?.let {
            put("isCustom", true)
            overrides.put("target", it)
        }
        if (overrides.length() > 0) put("overrides", overrides)
    }

    private fun combatantJson(side: CalcGen45Combatant) = JSONObject().apply {
        val input = side.input
        val extra = input.gen45 ?: CalcGen45Participant()
        put("species", side.species)
        put("level", input.level)
        side.nature?.let { put("nature", it) }
        side.ability?.let { put("ability", it) }
        if (extra.isAbilityActive) put("abilityOn", true)
        side.item?.let { put("item", it) }
        if (side.hasInertHeldItem) put("hasInertHeldItem", true)
        extra.gender?.let { put("gender", it) }
        extra.friendship?.let { put("friendship", it) }
        input.ivs?.let { put("ivs", stats(it)) }
        input.evs?.let { put("evs", stats(it)) }
        input.boosts?.let { put("boosts", stats(it).apply { remove("hp") }) }
        input.status?.let { put("status", it) }
        input.curHP?.let { put("curHP", it) }
        extra.stats?.let { block ->
            val supplied = stats(block)
            if (input.origin != CalcInputOrigin.LIVE_READ) {
                supplied.keys().asSequence().toList().forEach { if (supplied.getInt(it) == 0) supplied.remove(it) }
            }
            if (supplied.length() > 0) put("liveStats", supplied)
        }
        val overrides = JSONObject()
        side.types?.let { overrides.put("types", JSONArray(it)) }
        extra.baseStats?.let { overrides.put("baseStats", stats(it)) }
        if (overrides.length() > 0) put("overrides", overrides)
    }

    private fun stats(block: StatBlock) = JSONObject()
        .put("hp", block.hp).put("atk", block.atk).put("def", block.def)
        .put("spa", block.spa).put("spd", block.spd).put("spe", block.spe)

    private fun sideJson(side: CalcGen45Side) = JSONObject()
        .put("isSafeguard", side.isSafeguard).put("isTailwind", side.isTailwind)
        .put("isProtected", side.isProtected).put("isForesight", side.isForesight)
        .put("isHelpingHand", side.isHelpingHand).put("isFriendGuard", side.isFriendGuard)
        .put("isSR", side.isStealthRock).put("spikes", side.spikes)
}

/**
 * Adapts a shared calculation request to the Gen 4 and Gen 5 engine. Anything the engine cannot represent
 * is refused with a named limitation. The engine validates every value again, so a combination missed
 * here fails there instead of being changed.
 */
object Gen45CalcInputs {
    /** Also the data-pack IDs. */
    const val GEN4_TYPE_SYSTEM = "nds_gen4"
    const val GEN5_TYPE_SYSTEM = "nds_gen5"
    const val MAX_STAT = 999
    const val MAX_EV_TOTAL = 510

    val WEATHERS = listOf("Sun", "Rain", "Sand", "Hail")
    private val GENDERS = setOf("M", "F", "N")

    /** No ordinary damage roll describes these. */
    private val UNMODELLED_MOVES = setOf(
        "Bide", "Counter", "Mirror Coat", "Metal Burst", "Endeavor", "Psywave", "Super Fang", "Beat Up",
        "Triple Kick", "Fissure", "Guillotine", "Horn Drill", "Sheer Cold"
    )
    private val VARIABLE_HIT_MOVES = setOf(
        "Double Slap", "Comet Punch", "Fury Attack", "Pin Missile", "Spike Cannon", "Barrage", "Fury Swipes",
        "Bone Rush", "Arm Thrust", "Bullet Seed", "Icicle Spear", "Rock Blast", "Tail Slap"
    )

    /** Their power depends on a random or counted value that has to be given. */
    private val GIVEN_POWER_MOVES = setOf("Present", "Magnitude", "Spit Up", "Trump Card")
    private val FRIENDSHIP_MOVES = setOf("Return", "Frustration")
    private const val HIDDEN_POWER = "Hidden Power"

    /** Gen 5 moves that land a critical hit without being asked to. */
    private val ALWAYS_CRITICAL_MOVES = setOf("Frost Breath", "Storm Throw")

    /**
     * Held items the engine does not list. None changes damage by itself, but holding one still halves
     * Acrobatics, so the engine is told that something is held. Fling, whose power depends on which item
     * it is, is refused.
     */
    private val ITEMS_WITHOUT_DAMAGE_EFFECT = setOf(
        "Exp. Share", "Soothe Bell", "Amulet Coin", "Cleanse Tag", "Smoke Ball", "Everstone", "Lucky Egg",
        "Red Scarf", "Blue Scarf", "Pink Scarf", "Green Scarf", "Yellow Scarf", "Luck Incense", "Pure Incense"
    )

    fun isGen45(ruleset: CalcRuleset?): Boolean =
        ruleset == CalcRuleset.GEN4_NDS || ruleset == CalcRuleset.GEN5_NDS

    fun isTypeSystem(typeSystem: String?): Boolean =
        typeSystem == GEN4_TYPE_SYSTEM || typeSystem == GEN5_TYPE_SYSTEM

    fun packFor(ruleset: CalcRuleset): NdsDataPack =
        if (ruleset == CalcRuleset.GEN4_NDS) Gen4DataPack else Gen5DataPack

    /** The ruleset of a registered DS profile, or null. */
    fun rulesetFor(profile: RomHackProfile): CalcRuleset? {
        if (profile.system != SystemId.NDS) return null
        val ruleset = when {
            NdsGen4Variant.entries.any { it.profileId == profile.id } -> CalcRuleset.GEN4_NDS
            NdsGen5Variant.entries.any { it.profileId == profile.id } -> CalcRuleset.GEN5_NDS
            else -> return null
        }
        val pack = packFor(ruleset)
        return ruleset.takeIf {
            profile.gameDataPackId.equals(pack.id, ignoreCase = true) &&
                profile.engine.trim().equals("Gen ${pack.generation}", ignoreCase = true) &&
                profile.hasPhysSpecSplit && profile.customSpecies.isEmpty()
        }
    }

    /**
     * The profile behind a ruleset picked by hand in the Calc tab. It asserts nothing about a ROM, so it
     * can never authorize a live read. [hack] is the hack being played, which stays the subject of the
     * calculation whether or not Fairy is used. [hasFairyType] without a hack that has it selects the hack
     * of that generation that does.
     */
    fun manualProfile(ruleset: CalcRuleset, hasFairyType: Boolean = false, hack: NdsHackRules? = null): RomHackProfile {
        require(isGen45(ruleset)) { "$ruleset is not a Gen 4/5 ruleset" }
        val pack = packFor(ruleset)
        val played = hack?.takeIf { it.generation == pack.generation && (it.hasFairyType || !hasFairyType) }
        val gen4 = ruleset == CalcRuleset.GEN4_NDS
        return RomHackProfile(
            id = when {
                played != null -> played.profileId
                hasFairyType -> NdsDrayanoOverrides.fairyHack(pack.generation).profileId
                gen4 -> NdsGen4Variant.PLATINUM.profileId
                else -> NdsGen5Variant.BLACK2.profileId
            },
            name = if (gen4) "Gen 4 (DPPt / HGSS)" else "Gen 5 (BW / B2W2)",
            baseGame = if (gen4) "Platinum" else "Black 2",
            gameId = 0,
            engine = "Gen ${pack.generation}",
            hasPhysSpecSplit = true,
            gameDataPackId = pack.id,
            system = SystemId.NDS
        )
    }

    /** Whether anything read from the running game may be used for [profile]. */
    fun mayReadLive(profile: RomHackProfile, trust: RuntimeRomTrust?): Boolean =
        profile.isVerified && profile.memoryLayoutVerified && CalcCapabilityPolicy.isExactRuntimeVerified(profile, trust)

    fun abilityName(ruleset: CalcRuleset, name: String): String? =
        packFor(ruleset).abilityNames.firstOrNull { it.equals(name.trim(), ignoreCase = true) }

    fun itemName(ruleset: CalcRuleset, name: String): String? =
        packFor(ruleset).heldItems.values.firstOrNull { it.equals(name.trim(), ignoreCase = true) }

    /** The move [name] in this ruleset; with [hasFairyType], also a Fairy move the hack added. */
    fun move(ruleset: CalcRuleset, name: String, hasFairyType: Boolean): MoveInfo? =
        packFor(ruleset).getMoveByName(name.trim())
            ?: NdsDrayanoOverrides.fairyMoves.takeIf { hasFairyType }
                ?.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    fun isModelledMove(move: MoveInfo): Boolean =
        move.category != MoveCategory.STATUS && move.name !in UNMODELLED_MOVES

    /** Validates [request], adding a limitation for whatever the engine cannot represent; null if refused. */
    internal fun prepare(
        profile: RomHackProfile,
        ruleset: CalcRuleset,
        request: DamageCalculationRequest,
        limitations: MutableCollection<CalcLimitation>
    ): CalcGen45Operands? {
        val pack = packFor(ruleset)
        val field = request.field.gen45 ?: CalcGen45Field()
        val hasFairy = field.hasFairyType
        if (hasFairy) {
            limitations += if (NdsDrayanoOverrides.forProfile(profile.id)?.hasFairyType == true) {
                CalcLimitation.GEN45_FAIRY_VALUES_ASSUMED
            } else {
                CalcLimitation.GEN45_FAIRY_NOT_IN_GAME
            }
        }

        val weather = request.field.weather?.trim()?.takeIf { it.isNotEmpty() && !it.equals("None", true) }
        val engineWeather = weather?.let { raw -> WEATHERS.firstOrNull { it.equals(raw, ignoreCase = true) } }
        val isDoubles = request.field.gameType == CalcGameTypes.DOUBLES
        if ((!isDoubles && request.field.gameType != CalcGameTypes.SINGLES) || request.field.terrain != null ||
            (weather != null && engineWeather == null) ||
            (field.attackerSide.isHelpingHand && !isDoubles) || field.defenderSide.isHelpingHand ||
            (field.defenderSide.isFriendGuard && (!isDoubles || pack.generation < 5)) ||
            field.attackerSide.isFriendGuard ||
            listOf(field.attackerSide, field.defenderSide).any { it.spikes !in 0..3 }
        ) limitations += CalcLimitation.FIELD_CONDITION_NOT_MODELLED

        val attacker = combatant(pack, ruleset, request.attacker, hasFairy, limitations)
        val defender = combatant(pack, ruleset, request.defender, hasFairy, limitations)

        val move = move(ruleset, request.move.name, hasFairy)
        val given = request.move.gen45 ?: CalcGen45Move()
        checkType(given.type, hasFairy, limitations)
        if (given.basePower != null && given.basePower !in 1..255) limitations += CalcLimitation.STAT_VALUES_OUT_OF_RANGE
        when {
            move == null -> limitations += CalcLimitation.MOVE_NOT_IN_PINNED_DATA
            !isModelledMove(move) || given.category == MoveCategory.STATUS ->
                limitations += CalcLimitation.GEN45_MOVE_NOT_MODELLED
            isInputMissing(move, given, request, attacker, defender) ->
                limitations += CalcLimitation.GEN45_MOVE_INPUT_MISSING
        }

        if (move == null || attacker == null || defender == null || limitations.any { it.blocksCalculation }) return null
        val isAdded = pack.getMoveByName(move.name) == null
        return CalcGen45Operands(
            gen = pack.generation,
            attacker = attacker,
            defender = defender,
            moveName = move.name,
            isCrit = request.move.isCrit,
            move = if (!isAdded) given else given.copy(
                type = given.type ?: move.type.displayName,
                basePower = given.basePower ?: move.power,
                category = given.category ?: move.category
            ),
            customMoveTarget = when {
                !isAdded -> null
                NdsDrayanoOverrides.hitsBothFoes(move) -> "allAdjacentFoes"
                else -> "normal"
            },
            gameType = request.field.gameType,
            weather = engineWeather,
            screens = request.field.defenderSide ?: SideConditions(),
            field = field
        )
    }

    private fun checkType(type: String?, hasFairy: Boolean, limitations: MutableCollection<CalcLimitation>) {
        when (type?.let(PokemonType::fromString)) {
            null, PokemonType.STELLAR -> if (type != null) limitations += CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED
            PokemonType.FAIRY -> if (!hasFairy) limitations += CalcLimitation.GEN45_FAIRY_NOT_IN_GAME
            else -> Unit
        }
    }

    private fun isInputMissing(
        move: MoveInfo,
        given: CalcGen45Move,
        request: DamageCalculationRequest,
        attacker: CalcGen45Combatant?,
        defender: CalcGen45Combatant?
    ): Boolean {
        val user = request.attacker
        val rivalry = attacker?.ability == "Rivalry" &&
            listOf(attacker, defender).any { it != null && it.input.gen45?.gender == null }
        return rivalry || when (move.name) {
            in VARIABLE_HIT_MOVES -> given.hits == null && attacker?.ability != "Skill Link"
            in GIVEN_POWER_MOVES -> given.basePower == null
            in FRIENDSHIP_MOVES -> given.basePower == null && user.gen45?.friendship == null
            HIDDEN_POWER -> user.ivs == null && (given.basePower == null || given.type == null)
            "Fling" -> attacker?.item == null
            "Natural Gift" -> attacker?.item?.endsWith("Berry") != true
            else -> false
        }
    }

    private fun combatant(
        pack: NdsDataPack,
        ruleset: CalcRuleset,
        input: CalcPokemonInput,
        hasFairy: Boolean,
        limitations: MutableCollection<CalcLimitation>
    ): CalcGen45Combatant? {
        val extra = input.gen45 ?: CalcGen45Participant()
        val isLive = input.origin == CalcInputOrigin.LIVE_READ
        val blockers = extra.blockers.toMutableSet()
        fun StatBlock.all() = listOf(hp, atk, def, spa, spd, spe)

        val speciesId = NdsFormes.speciesId(pack, input.species)
        val species = speciesId?.let { id ->
            NdsFormes.formes(id).firstOrNull { it.equals(input.species.trim(), ignoreCase = true) }
                ?: pack.getSpecies(id)?.name
        }
        if (species == null) blockers += CalcLimitation.SPECIES_NOT_IN_PINNED_DATA
        if (input.level !in 1..100) blockers += CalcLimitation.LEVEL_OUT_OF_RANGE

        val nature = input.nature?.let { name ->
            NatureTable.getAll().firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
        }
        if (input.nature != null && nature == null) blockers += CalcLimitation.STAT_VALUES_OUT_OF_RANGE

        val ability = input.ability?.trim()?.takeIf { it.isNotEmpty() }
        val abilityName = ability?.let { abilityName(ruleset, it) }
        if (ability == null) {
            blockers += if (isLive) CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN else CalcLimitation.GEN45_ABILITY_NOT_SET
        } else if (abilityName == null) blockers += CalcLimitation.GEN45_ABILITY_NOT_IN_GAME

        val item = input.item?.trim()?.takeIf { it.isNotEmpty() && !it.equals("None", ignoreCase = true) }
        val itemName = item?.let { itemName(ruleset, it) }
        if (item != null && itemName == null) blockers += CalcLimitation.GEN45_ITEM_NOT_IN_GAME

        val evs = input.evs?.all().orEmpty()
        if (input.ivs?.all().orEmpty().any { it !in 0..31 } || evs.any { it !in 0..255 } || evs.sum() > MAX_EV_TOTAL ||
            extra.stats?.all().orEmpty().any { it !in 0..MAX_STAT } ||
            extra.baseStats?.all().orEmpty().any { it !in 1..255 } ||
            (extra.friendship != null && extra.friendship !in 0..255) ||
            (extra.gender != null && extra.gender !in GENDERS) || (input.curHP != null && input.curHP < 1)
        ) blockers += CalcLimitation.STAT_VALUES_OUT_OF_RANGE
        if (isLive) {
            // A stat missing here would silently be replaced by one computed from the species.
            if (extra.stats == null) blockers += CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
            else if (extra.stats.all().any { it < 1 }) blockers += CalcLimitation.STAT_VALUES_OUT_OF_RANGE
        }
        if (input.boosts?.let { it.hp != 0 || it.all().any { stage -> stage !in -6..6 } } == true) {
            blockers += CalcLimitation.BOOSTS_OUT_OF_RANGE
        }
        val status = input.status?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (status != null && status !in CalcCapabilityPolicy.MODELLED_STATUSES) blockers += CalcLimitation.STATUS_NOT_MODELLED

        if (extra.types != null && (extra.types.size !in 1..2 || extra.types.distinct().size != extra.types.size)) {
            blockers += CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED
        }
        extra.types?.forEach { checkType(it, hasFairy, blockers) }
        val fairyTypes = speciesId?.takeIf { hasFairy }?.let(NdsDrayanoOverrides::fairyTyping)?.map { it.displayName }

        limitations += blockers
        if (species == null || blockers.any { it.blocksCalculation }) return null
        return CalcGen45Combatant(
            species = species,
            nature = nature?.name,
            ability = abilityName,
            item = itemName?.takeUnless { it in ITEMS_WITHOUT_DAMAGE_EFFECT },
            hasInertHeldItem = itemName in ITEMS_WITHOUT_DAMAGE_EFFECT,
            types = extra.types?.map { PokemonType.fromString(it)!!.displayName } ?: fairyTypes,
            input = input.copy(status = status)
        )
    }

    fun validRolls(rolls: List<Int>, min: Int, max: Int): Boolean =
        rolls.size == 16 && rolls.first() == min && rolls.last() == max && min >= 0 &&
            rolls.zipWithNext().all { (low, high) -> low <= high }

    /** One roll vector per hit, or null unless they are what [rolls] adds up. */
    private fun hitRolls(json: JSONObject, rolls: List<Int>): List<List<Int>>? {
        val hits = json.optJSONArray("hitDamage") ?: return null
        val parsed = List(hits.length()) { hit ->
            val values = hits.optJSONArray(hit) ?: return null
            List(values.length()) { values.opt(it) as? Int ?: return null }
        }
        return parsed.takeIf {
            it.isNotEmpty() && json.opt("hits") == it.size && json.opt("synchronizedRolls") == (it.size > 1) &&
                it.all { hit -> hit.size == 16 && validRolls(hit, hit.first(), hit.last()) } &&
                rolls.indices.all { roll -> it.sumOf { hit -> hit[roll].toLong() } == rolls[roll].toLong() }
        }
    }

    /** Parses the engine's answer, refusing one that does not describe [request]. */
    internal fun parseResponse(request: DamageCalculationRequest, response: String): DamageCalculationResponse {
        fun failure(message: String) = DamageCalculationResponse(success = false, error = message)
        val invalid = failure("Invalid Gen 4/5 calculator result")
        val json = runCatching { JSONObject(response) }.getOrNull() ?: return invalid
        if (json.opt("success") != true) return failure(json.optString("error", "Unknown error"))
        val operands = request.gen45Operands ?: return invalid
        val damage = json.optJSONArray("damage") ?: return invalid
        val rolls = List(damage.length()) { damage.opt(it) as? Int ?: return invalid }
        val min = json.opt("minDamage") as? Int ?: return invalid
        val max = json.opt("maxDamage") as? Int ?: return invalid
        val maxHp = json.opt("defenderMaxHP") as? Int ?: return invalid
        val isCrit = json.opt("isCrit") as? Boolean ?: return invalid
        // A requested critical hit may be prevented; one nobody asked for has to come from the move.
        val isCritExplained = !isCrit || operands.isCrit || (operands.gen == 5 && operands.moveName in ALWAYS_CRITICAL_MOVES)
        if (!validRolls(rolls, min, max) || !isCritExplained || maxHp < 1 || json.opt("gen") != operands.gen ||
            json.opt("gameType") != operands.gameType || json.opt("requestedIsCrit") != operands.isCrit ||
            json.opt("fairyOverride") != operands.field.hasFairyType ||
            json.opt("attackerName") != operands.attacker.species ||
            json.opt("defenderName") != operands.defender.species || json.opt("moveName") != operands.moveName
        ) return invalid
        val hitRolls = hitRolls(json, rolls) ?: return invalid
        return DamageCalculationResponse(
            success = true,
            minDamage = min,
            maxDamage = max,
            range = rolls,
            damageRolls = hitRolls.singleOrNull().orEmpty(),
            desc = json.optString("desc"),
            moveName = operands.moveName,
            moveCategory = json.optString("moveCategory"),
            moveType = json.optString("moveType"),
            movePower = json.optInt("movePower"),
            attackerName = operands.attacker.species,
            defenderName = operands.defender.species,
            defenderMaxHP = maxHp,
            koChanceText = json.optString("koChanceText"),
            isCrit = isCrit,
            hitRolls = hitRolls
        )
    }
}
