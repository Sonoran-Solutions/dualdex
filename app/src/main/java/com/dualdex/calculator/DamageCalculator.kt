package com.dualdex.calculator

import android.content.Context
import android.content.res.AssetManager
import com.dualdex.champions.ChampionsBundleRequest
import com.dualdex.champions.ChampionsBundleResponse
import com.dualdex.companion.modern.ModernConsoleCatalog
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.hns.Hns205SpeciesMechanics
import com.dualdex.tactics.TacticsMoveTraits
import org.json.JSONArray
import org.json.JSONObject

/** The calculator bundles with a QuickJS context of their own. [nativeId] is the `JsCalcRuleset` value in js_calc_engine.h. */
enum class ModernCalcEngine(internal val nativeId: Int, internal val assetName: String) {
    CHAMPIONS(CalcRulesetId.CHAMPIONS, ChampionsBundleRequest.ASSET_NAME),
    GEN69(CalcRulesetId.GEN69, ModernConsoleCatalog.GEN69_ASSET_NAME)
}

object DamageCalculator {

    init {
        System.loadLibrary("dualdex_native")
    }

    private val hosts = CalcEngineHostHolder()
    @Volatile private var gen45Assets: AssetManager? = null
    private var isGen45Initialized = false

    private external fun nativeInitRuleset(ruleset: Int, bundleJs: String): Boolean
    private external fun nativeCalculateRuleset(ruleset: Int, inputJson: String): String?
    private external fun nativeCleanupRuleset(ruleset: Int)

    private val readyEngines = mutableSetOf<ModernCalcEngine>()

    fun initialize(context: Context): Boolean {
        if (hosts.current != null) return true

        val assets = context.applicationContext.assets
        gen45Assets = assets
        fun read(name: String) = assets.open(name).bufferedReader().use { it.readText() }
        fun create() = CalcEngineHost(
            loadBundle = { engine ->
                when (engine) {
                    CalcEngine.DEFAULT -> read("calc_bundle.js") + "\n;" + read("unbound_calc_bundle.js") +
                        "\n;" + read("expansion_tierb_calc_bundle.js")
                    CalcEngine.GEN12 -> read("gen12_calc_bundle.js")
                }
            },
            init = ::nativeInitRuleset,
            evaluate = ::nativeCalculateRuleset,
            cleanup = ::nativeCleanupRuleset
        )
        return try {
            hosts.initialize(::create)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /** Loads the Gen 4/5 bundle on first use, so other games never pay for it. Call off the main thread. */
    @Synchronized
    private fun ensureGen45(): Boolean {
        if (isGen45Initialized) return true
        val source = gen45Assets ?: return false
        isGen45Initialized = runCatching {
            val bundle = source.open("gen45_calc_bundle.js").bufferedReader().use { it.readText() }
            nativeInitRuleset(CalcRulesetId.GEN45, bundle)
        }.getOrDefault(false)
        return isGen45Initialized
    }

    /** Frees the Gen 4/5 engine; the next Gen 4/5 calculation loads it again. */
    @Synchronized
    fun releaseGen45() {
        if (isGen45Initialized) nativeCleanupRuleset(CalcRulesetId.GEN45)
        isGen45Initialized = false
    }

    @Synchronized
    private fun calculateGen45(request: DamageCalculationRequest): DamageCalculationResponse {
        if (!ensureGen45()) return DamageCalculationResponse(success = false, error = "Calculator not initialized")
        val response = nativeCalculateRuleset(CalcRulesetId.GEN45, buildCalcRequestJson(request))
            ?: return DamageCalculationResponse(success = false, error = "Native calculation returned null")
        return parseCalcResponseJson(request, response)
    }

    /** Reloads the GBA engine after Gen 1/2 use. Call off the main thread: it evaluates a bundle. */
    fun restoreDefaultEngine() {
        runCatching { hosts.current?.ensure(CalcEngine.DEFAULT) }
    }

    fun calculate(request: DamageCalculationRequest): DamageCalculationResponse {
        if (Gen45CalcInputs.isTypeSystem(request.typeSystem)) return calculateGen45(request)
        val host = hosts.current
            ?: return DamageCalculationResponse(success = false, error = "Calculator not initialized")
        val reqJson = buildCalcRequestJson(request)
        val engine = if (Gen12CalcInputs.isTypeSystem(request.typeSystem)) CalcEngine.GEN12 else CalcEngine.DEFAULT
        val resJsonStr = runCatching { host.calculate(engine, reqJson) }.getOrNull()
            ?: return DamageCalculationResponse(success = false, error = "Native calculation returned null")

        return parseCalcResponseJson(request, resJsonStr)
    }

    /**
     * Runs one raw request in [engine], loading its bundle on first use; call it off the main thread.
     * Null when the engine is unavailable. A refused request is a `success: false` response instead.
     */
    fun evaluateModern(context: Context, engine: ModernCalcEngine, requestJson: String): String? {
        val isReady = synchronized(readyEngines) {
            engine in readyEngines || loadModern(context, engine).also { if (it) readyEngines += engine }
        }
        return if (isReady) nativeCalculateRuleset(engine.nativeId, requestJson) else null
    }

    private fun loadModern(context: Context, engine: ModernCalcEngine): Boolean = try {
        nativeInitRuleset(engine.nativeId, context.assets.open(engine.assetName).bufferedReader().use { it.readText() })
    } catch (e: java.io.IOException) {
        android.util.Log.e("DualDex", "Cannot read ${engine.assetName}", e)
        false
    }

    /** Champions Stat Points, or the EV system of [generation] 6..9 when one is given. */
    fun calculateModern(context: Context, request: ChampionsBundleRequest, generation: Int? = null): ChampionsBundleResponse =
        if (generation == null) {
            ChampionsBundleResponse.parse(evaluateModern(context, ModernCalcEngine.CHAMPIONS, request.toJson()), request.mode)
        } else {
            ChampionsBundleResponse.parse(
                evaluateModern(context, ModernCalcEngine.GEN69, request.toGen69Json(generation)),
                ChampionsBundleRequest.GEN69_RULESETS.getValue(generation)
            )
        }

    fun calculateFromParsed(
        attacker: ParsedPokemon,
        defenderSpecies: String,
        moveName: String,
        gen: Int = 3
    ): DamageCalculationResponse {
        val req = DamageCalculationRequest(
            gen = gen,
            attacker = CalcPokemonInput(
                species = com.dualdex.pokemon.SpeciesDatabase.get(attacker.species).name,
                level = attacker.level,
                nature = attacker.natureName,
                ivs = StatBlock(attacker.hpIv, attacker.attackIv, attacker.defenseIv, attacker.spAttackIv, attacker.spDefenseIv, attacker.speedIv),
                evs = StatBlock(attacker.hpEv, attacker.attackEv, attacker.defenseEv, attacker.spAttackEv, attacker.spDefenseEv, attacker.speedEv)
            ),
            defender = CalcPokemonInput(
                species = defenderSpecies,
                level = attacker.level
            ),
            move = CalcMoveInput(name = moveName)
        )
        return calculate(req)
    }
}

internal data class AddonDisplayMetadata(
    val attackerName: String,
    val defenderName: String,
    val moveName: String,
    val defenderMaxHp: Int
)

internal fun expectedAddonDisplayMetadata(request: DamageCalculationRequest): AddonDisplayMetadata? = when (request.typeSystem) {
    TierBCalcInputs.EXPANSION_TYPE_SYSTEM -> request.expansionTierBOperands?.let {
        AddonDisplayMetadata(it.attackerName, it.defenderName, it.moveName, it.defenderMaxHp)
    }
    UnboundCalcInputs.TYPE_SYSTEM -> request.unboundOperands?.toJson()?.optJSONObject("display")?.let { display ->
        val atk = (display.opt("attackerName") as? String)?.takeIf { it.isNotBlank() } ?: return null
        val def = (display.opt("defenderName") as? String)?.takeIf { it.isNotBlank() } ?: return null
        val mov = (display.opt("moveName") as? String)?.takeIf { it.isNotBlank() } ?: return null
        val maxHp = (display.opt("defenderMaxHP") as? Int)?.takeIf { it in 1..999 } ?: return null
        AddonDisplayMetadata(atk, def, mov, maxHp)
    }
    else -> null
}

/** [value] as a non-empty list of non-negative integers, or null when it is anything else. */
private fun rollsOrNull(value: Any?): List<Int>? {
    val array = value as? JSONArray ?: return null
    return List(array.length()) { (array.opt(it) as? Int)?.takeIf { roll -> roll >= 0 } ?: return null }
        .takeIf { it.isNotEmpty() }
}

/** Parses the engine response without loading JNI, shared by production and JVM regressions. */
internal fun parseCalcResponseJson(
    request: DamageCalculationRequest,
    resJsonStr: String
): DamageCalculationResponse {
    if (Gen12CalcInputs.isTypeSystem(request.typeSystem)) return Gen12CalcInputs.parseResponse(request, resJsonStr)
    if (Gen45CalcInputs.isTypeSystem(request.typeSystem)) return Gen45CalcInputs.parseResponse(request, resJsonStr)
    val isUnbound = request.typeSystem == UnboundCalcInputs.TYPE_SYSTEM
    val isExpansionTierB = request.typeSystem == TierBCalcInputs.EXPANSION_TYPE_SYSTEM
    val isAddon = isUnbound || isExpansionTierB
    val isTierB = isExpansionTierB ||
        (isUnbound && CalcLimitation.TIER_B_ESTIMATED_ENGINE in request.preparationLimitations)
    val engine = if (isUnbound) "Unbound " else if (isExpansionTierB) "addon " else ""
    val invalidResultError = "Invalid ${engine}calculator result"
    val invalidRollError = "Invalid ${engine}damage roll"
    val resObj = runCatching { JSONObject(resJsonStr) }.getOrNull()
        ?: return DamageCalculationResponse(success = false, error = invalidResultError)
    val success = if (isAddon) resObj.opt("success") == true else resObj.optBoolean("success", false)
    if (!success) {
        return DamageCalculationResponse(
            success = false,
            error = resObj.optString("error", "Unknown error")
        )
    }

    // Validate the two wire endpoints independently of the full distribution used by the planner.
    val damage = resObj.opt("damage")
    val endpoints = rollsOrNull(resObj.opt("range"))
    val repeated = HnsRepeatedStrikeAuthority.isFamily(request)
    val isMatrix = !isAddon && (resObj.opt("minDamage") is JSONArray || resObj.opt("maxDamage") is JSONArray ||
        (damage is JSONArray && (0 until damage.length()).any { damage.opt(it) is JSONArray }))
    var minDamage = resObj.opt("minDamage") as? Int ?: 0
    var maxDamage = resObj.opt("maxDamage") as? Int ?: 0
    val reportedRolls = when {
        repeated -> {
            if (resObj.optJSONArray("range")?.length() != 0 || resObj.optJSONArray("damage")?.length() != 0 ||
                resObj.opt("minDamage") !is Int || resObj.opt("maxDamage") !is Int || minDamage !in 0..maxDamage
            ) return DamageCalculationResponse(success = false, error = invalidResultError)
            emptyList()
        }
        isMatrix -> {
            val fixedHits = TacticsMoveTraits.fixedHitCount(request.move.name)
            val matrix = damage as? JSONArray
            val hits = matrix?.let { rows -> List(rows.length()) { rollsOrNull(rows.opt(it)).orEmpty() } }.orEmpty()
            val fixed = fixedHits != null && fixedHits == hits.size
            fun matches(key: String, hit: List<Int>, total: Int) =
                rollsOrNull(resObj.opt(key)) == hit || (fixed && resObj.opt(key) == total)
            if (hits.isEmpty() || hits.any { it.isEmpty() } || endpoints?.size != 2 ||
                endpoints[0].toLong() != hits.sumOf { it.min().toLong() } ||
                endpoints[1].toLong() != hits.sumOf { it.max().toLong() } ||
                !matches("minDamage", hits.first(), endpoints[0]) || !matches("maxDamage", hits.last(), endpoints[1])
            ) return DamageCalculationResponse(success = false, error = "Invalid multi-hit damage")
            // Only a known, fixed count makes the engine's assumed total usable.
            minDamage = if (fixed) endpoints[0] else 0
            maxDamage = if (fixed) endpoints[1] else 0
            emptyList()
        }
        isAddon -> rollsOrNull(damage) ?: return DamageCalculationResponse(success = false, error = invalidRollError)
        else -> {
            if (endpoints?.size != 2 || resObj.opt("minDamage") !is Int || resObj.opt("maxDamage") !is Int ||
                minDamage !in 0..maxDamage
            ) return DamageCalculationResponse(success = false, error = invalidResultError)
            // Legacy readers may supply just the endpoints or one fixed value.
            val rolls = when (damage) {
                null -> null
                is Int -> listOf(damage)
                else -> rollsOrNull(damage) ?: return DamageCalculationResponse(success = false, error = invalidRollError)
            }
            if (rolls != null && (minDamage != rolls.min() || maxDamage != rolls.max()))
                return DamageCalculationResponse(success = false, error = invalidResultError)
            if (endpoints == listOf(minDamage, maxDamage)) rolls
            else {
                // Fixed damage once per hit (Parental Bond Seismic Toss). No total distribution.
                if (rolls == null || rolls.size !in 2..15 || minDamage != maxDamage ||
                    endpoints.any { it.toLong() != minDamage.toLong() * rolls.size }
                ) return DamageCalculationResponse(success = false, error = invalidResultError)
                emptyList()
            }
        }
    }
    val rangeList = when {
        repeated -> emptyList()
        damage is Int || reportedRolls.isNullOrEmpty() -> endpoints.orEmpty()
        else -> reportedRolls
    }
    var validatedExpansionEffectiveness: Double? = null
    if (isAddon) {
        val min = resObj.opt("minDamage") as? Int
        val max = resObj.opt("maxDamage") as? Int
        if (resObj.opt("typeSystem") != request.typeSystem || min == null || max == null ||
            endpoints != listOf(min, max) ||
            !validUnboundRolls(rangeList, min, max)
        ) return DamageCalculationResponse(success = false, error = invalidResultError)

        val hasAnyDisplayField = resObj.has("attackerName") || resObj.has("defenderName") ||
            resObj.has("moveName") || resObj.has("defenderMaxHP")
        if (isTierB || hasAnyDisplayField) {
            val expected = expectedAddonDisplayMetadata(request)
                ?: return DamageCalculationResponse(success = false, error = invalidResultError)
            val attackerName = (resObj.opt("attackerName") as? String)?.takeIf { it.isNotBlank() }
            val defenderName = (resObj.opt("defenderName") as? String)?.takeIf { it.isNotBlank() }
            val moveName = (resObj.opt("moveName") as? String)?.takeIf { it.isNotBlank() }
            val defenderMaxHp = resObj.opt("defenderMaxHP") as? Int
            if (isTierB) {
                if (attackerName != expected.attackerName ||
                    defenderName != expected.defenderName ||
                    moveName != expected.moveName ||
                    defenderMaxHp != expected.defenderMaxHp
                ) return DamageCalculationResponse(success = false, error = invalidResultError)
            } else {
                if ((resObj.has("attackerName") && attackerName != expected.attackerName) ||
                    (resObj.has("defenderName") && defenderName != expected.defenderName) ||
                    (resObj.has("moveName") && moveName != expected.moveName) ||
                    (resObj.has("defenderMaxHP") && defenderMaxHp != expected.defenderMaxHp)
                ) return DamageCalculationResponse(success = false, error = invalidResultError)
            }
        }

        if (isExpansionTierB) {
            val effectiveness = (resObj.opt("effectiveness") as? Number)?.toDouble()
            if (effectiveness == null || !effectiveness.isFinite() ||
                !((effectiveness == 0.0 && rangeList.all { it == 0 }) ||
                    (effectiveness > 0.0 && rangeList.all { it >= 1 }))
            ) return DamageCalculationResponse(success = false, error = invalidResultError)
            validatedExpansionEffectiveness = effectiveness
        }
    }

    val immunityCauses = mutableListOf<CalcImmunityCause>()
    val causeArray = resObj.optJSONArray("immunityCauses") ?: JSONArray()
    for (i in 0 until causeArray.length()) {
        val cause = causeArray.optJSONObject(i) ?: continue
        val kind = cause.optString("kind")
        val source = cause.optString("source")
        val name = cause.optString("name")
        if (kind.isNotBlank() && source.isNotBlank() && name.isNotBlank()) {
            immunityCauses += CalcImmunityCause(kind, source, name)
        }
    }

    val sequence = parseRepeatedStrikeResult(resObj)
    val hnsMoveId = if (request.typeSystem == "hns_2_0_5")
        com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id else null
    if (repeated != (sequence != null))
        return DamageCalculationResponse(success = false, error = "Repeated-strike result missing or malformed")
    val semiPreview = request.typeSystem == "hns_2_0_5" &&
        hnsMoveId in com.dualdex.pokemon.hns.Hns205MoveEffects.semiInvulnerablePreviewMoveIds
    if (semiPreview && resObj.optString("damageScope") != CalcResultPresentation.DAMAGING_TURN_PREVIEW_SCOPE)
        return DamageCalculationResponse(success = false, error = "Damaging-turn preview scope missing or malformed")
    return DamageCalculationResponse(
        success = true,
        // A conditional move keeps its assumptions even if the engine omitted them.
        damageScope = hnsMoveId?.let { id ->
            resObj.optNullableString("damageScope")?.takeIf { it.isNotBlank() }
                ?: HnsPostBetaMoveAuthority.damageScopeCaveat(id, request.hnsLiveBattleState?.attackerTimesGotHit)
        },
        repeatedStrike = sequence,
        minDamage = minDamage,
        maxDamage = maxDamage,
        range = rangeList,
        damageRolls = if (sequence != null) emptyList() else reportedRolls ?: rangeList,
        rollsAreEndpointsOnly = reportedRolls == null && rangeList.distinct().size > 1,
        desc = resObj.optString("desc", ""),
        moveName = resObj.optString("moveName", ""),
        moveCategory = resObj.optString("moveCategory", ""),
        moveType = resObj.optString("moveType", ""),
        movePower = resObj.optInt("movePower", 0),
        attackerName = resObj.optString("attackerName", ""),
        defenderName = resObj.optString("defenderName", ""),
        defenderMaxHP = resObj.optInt("defenderMaxHP", 0),
        koChanceText = resObj.optString("koChanceText", ""),
        effectiveness = if (isExpansionTierB) validatedExpansionEffectiveness
            else if (resObj.has("effectiveness")) resObj.optDouble("effectiveness") else null,
        immunityCauses = immunityCauses,
        engineEcho = if (resObj.has("attackerAbility") || resObj.has("defenderAbility") ||
            resObj.has("attackerItem") || resObj.has("defenderItem")
        ) {
            CalcEngineOperandEcho(
                attackerAbility = resObj.optNullableString("attackerAbility"),
                defenderAbility = resObj.optNullableString("defenderAbility"),
                attackerItem = resObj.optNullableString("attackerItem"),
                defenderItem = resObj.optNullableString("defenderItem"),
                hasCompleteContract = listOf(
                    "attackerAbility", "defenderAbility", "attackerItem", "defenderItem"
                ).all(resObj::has)
            )
        } else null
    )
}

/**
 * Serialises [request] into the JSON contract consumed by the native QuickJS
 * engine (`js_calc_calculate`).
 *
 * Top-level on purpose: JVM unit tests can then assert exactly what the
 * application sends to the engine - including `field.gameType`, whose casing
 * selects the singles or doubles damage path (issue #29) - without triggering
 * [DamageCalculator]'s `System.loadLibrary` initialiser.
 */
internal fun buildCalcRequestJson(request: DamageCalculationRequest): String =
    when (request.typeSystem) {
        UnboundCalcInputs.TYPE_SYSTEM ->
            request.unboundOperands?.toJson()?.toString()
                ?: JSONObject().put("typeSystem", UnboundCalcInputs.TYPE_SYSTEM).toString()
        TierBCalcInputs.EXPANSION_TYPE_SYSTEM ->
            request.expansionTierBOperands?.toJson()?.toString()
                ?: JSONObject().put("typeSystem", TierBCalcInputs.EXPANSION_TYPE_SYSTEM).toString()
        // The engine rejects unknown keys, so the internal type-system tag is never sent; an empty
        // object (operands missing) is refused by it.
        Gen12CalcInputs.GEN1_TYPE_SYSTEM, Gen12CalcInputs.GEN2_TYPE_SYSTEM ->
            (request.gen12Operands?.toJson() ?: JSONObject()).toString()
        Gen45CalcInputs.GEN4_TYPE_SYSTEM, Gen45CalcInputs.GEN5_TYPE_SYSTEM ->
            (request.gen45Operands?.toJson() ?: JSONObject()).toString()
        else -> JSONObject().apply {
        val pinnedHnsMove = if (request.typeSystem == "hns_2_0_5") {
            com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)
        } else {
            null
        }
        val semiInvulnerablePreview = pinnedHnsMove?.id in
            com.dualdex.pokemon.hns.Hns205MoveEffects.semiInvulnerablePreviewMoveIds
        put("gen", request.gen)
        if (HnsRepeatedStrikeAuthority.isFamily(request)) {
            put("hnsRepeatedStrikePhaseSettled", request.hnsLiveBattleState?.switchInEventsSettled == true)
            put("hnsObservedBattlersCount", request.hnsLiveBattleState?.observedBattlersCount)
            put("hnsRepeatedStrikeOptionStyle", request.hnsRuntimeRules?.optionStyle?.name)
            put("hnsRepeatedStrikeElectrified", request.hnsLiveBattleState?.attackerElectrified)
            val moveId = com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getMoveByName(request.move.name)?.id
            if (moveId != null && HnsRepeatedStrikeCountAuthority.isVariableCountMove(moveId)) {
                val countAuthority = HnsRepeatedStrikeCountAuthority.forRequest(request)
                put("hnsRepeatedStrikeCountMode", countAuthority.mode?.name)
                put("hnsRepeatedStrikeNominalCounts", countAuthority.nominalCounts?.let { JSONArray(it) } ?: JSONObject.NULL)
            }
        }
        request.typeSystem?.let { put("typeSystem", it) }

        // Attacker
        val atkObj = JSONObject().apply {
            put("species", request.attacker.species)
            put("level", request.attacker.level)
            request.attacker.item?.let { put("item", it) }
            if (request.attacker.itemProvenance == CalcItemProvenance.BATTLE_EFFECTIVE) {
                request.attacker.itemId?.let { put("hnsEffectiveItemId", it) }
            }
            request.attacker.nature?.let { put("nature", it) }
            request.attacker.ability?.let { put("ability", it) }
            request.attacker.curHP?.let { put("curHP", it) }
            request.attacker.status?.let { put("status", it) }
            request.attacker.ivs?.let { ivs ->
                put("ivs", JSONObject().apply {
                    put("hp", ivs.hp)
                    put("atk", ivs.atk)
                    put("def", ivs.def)
                    put("spa", ivs.spa)
                    put("spd", ivs.spd)
                    put("spe", ivs.spe)
                })
            }
            request.attacker.evs?.let { evs ->
                put("evs", JSONObject().apply {
                    put("hp", evs.hp)
                    put("atk", evs.atk)
                    put("def", evs.def)
                    put("spa", evs.spa)
                    put("spd", evs.spd)
                    put("spe", evs.spe)
                })
            }
            request.attacker.boosts?.let { b ->
                put("boosts", JSONObject().apply {
                    put("atk", b.atk)
                    put("def", b.def)
                    put("spa", b.spa)
                    put("spd", b.spd)
                    put("spe", b.spe)
                })
            }
            val attackerOverride = request.attackerOverride
            val attackerTypes = request.hnsLiveBattleState?.attackerTypes
                ?: request.vanillaLiveBattleState?.attackerTypes
                ?: attackerOverride?.types
            if (attackerOverride != null || attackerTypes != null) {
                put("overrides", JSONObject().apply {
                    attackerTypes?.let { put("types", JSONArray(it)) }
                    attackerOverride?.let { override ->
                        put("baseStats", JSONObject().apply {
                            put("hp", override.baseStats.hp)
                            put("atk", override.baseStats.atk)
                            put("def", override.baseStats.def)
                            put("spa", override.baseStats.spa)
                            put("spd", override.baseStats.spd)
                            put("spe", override.baseStats.spe)
                        })
                    }
                })
            }
            request.hnsLiveBattleState?.let { live ->
                // Sky Drop's grounded phase is proven from the same two operands.
                if (semiInvulnerablePreview || HnsPostBetaMoveAuthority.isSkyDrop(request)) {
                    live.attackerSemiInvulnerableState?.let { put("hnsAttackerSemiInvulnerableState", it) }
                    live.attackerMultipleTurns?.let { put("hnsMultipleTurns", it) }
                }
                live.attackerHp?.let { put("hp", it) }
                live.attackerMaxHp?.let { put("maxHP", it) }
                request.attacker.abilityId?.let { put("hnsEffectiveAbilityId", it) }
                live.attackerStatus1?.let { put("status1", it) }
                live.attackerSpeciesId?.let { put("hnsSpeciesId", it) }
                live.attackerAutotomizeCount?.let { put("hnsAutotomizeCount", it) }
                live.attackerNeutralizingGas?.let { put("hnsNeutralizingGas", it) }
                live.attackerPersistentVolatiles?.let { put("hnsGastroAcid", it.gastroAcid); put("hnsEndured", it.endured); put("hnsSubstitute", it.substitute) }
                live.attackerPersonality?.let { put("hnsPersonality", it) }
                if (live.attackerGender != com.dualdex.pokemon.hns.HnsBattlerGender.UNKNOWN) {
                    put("hnsGender", live.attackerGender.name)
                }
                live.attackerSideStatuses?.let { put("hnsSideStatuses", it) }
                HnsRolloutAuthority.forRequest(request).operands?.let { state ->
                    put("hnsRolloutTimer", state.timer)
                    put("hnsRechargeTimer", state.rechargeTimer)
                    put("hnsDefenseCurl", state.defenseCurl)
                    put("hnsMultipleTurns", state.multipleTurns)
                    put("hnsLockedMove", state.lockedMove)
                    put("hnsRolloutStablePhase", true)
                }
                live.attackerSlowStartTimer?.let { put("hnsSlowStartTimer", it) }
                live.attackerChargeTimer?.let { put("hnsChargeTimer", it) }
                live.attackerFlashFireBoosted?.let { put("hnsFlashFireBoosted", it) }
                live.attackerTransformed?.let { put("hnsTransformed", it) }
                live.attackerEmbargo?.let { put("hnsEmbargo", it) }
                live.attackerMetronomeItemCounter?.let { put("hnsMetronomeItemCounter", it) }
                live.attackerTransformedMonSpecies?.let { put("hnsTransformedMonSpecies", it) }
                live.attackerBoosterEnergyActivated?.let { put("hnsBoosterEnergyActivated", it) }
                live.attackerParadoxBoostedStat?.let { put("hnsParadoxBoostedStat", it) }
                live.attackerVesselOfRuin?.let { put("hnsVesselOfRuin", it) }
                live.attackerSwordOfRuin?.let { put("hnsSwordOfRuin", it) }
                live.attackerTabletsOfRuin?.let { put("hnsTabletsOfRuin", it) }
                live.attackerBeadsOfRuin?.let { put("hnsBeadsOfRuin", it) }
                live.attackerSupremeOverlordCounter?.let { put("hnsSupremeOverlordCounter", it) }
                live.attackerGimmick?.let { put("hnsActiveGimmick", it) }
                live.attackerSelectedGimmick?.let { put("hnsSelectedGimmick", it) }
                live.attackerAteBerry?.let { put("hnsAttackerAteBerry", it) }
                if (HnsRepeatedStrikeCountAuthority.isEscalatingMove(pinnedHnsMove?.id)) {
                    live.attackerSureHitOnDefender?.let { put("hnsSureHitOnDefender", it) }
                    live.attackerUsedMicleBerry?.let { put("hnsUsedMicleBerry", it) }
                }
                when (pinnedHnsMove?.id) {
                    HnsPostBetaMoveAuthority.MOVE_RETALIATE ->
                        live.attackerRetaliateTimer?.let { put("hnsRetaliateTimer", it) }
                    HnsPostBetaMoveAuthority.MOVE_STOMPING_TANTRUM, HnsPostBetaMoveAuthority.MOVE_TEMPER_FLARE ->
                        live.attackerStompingTantrumTimer?.let { put("hnsStompingTantrumTimer", it) }
                }
                if (live.attackerAnalyticTurnOrder != HnsAnalyticTurnOrder.UNKNOWN) {
                    put("hnsAnalyticTurnOrder", live.attackerAnalyticTurnOrder.name)
                }
            }
            if (request.typeSystem == "hns_2_0_5") {
                put(
                    "hnsAbilityShield",
                    HnsHoldEffectAuthority.abilityShieldActiveIgnoringAbilityForRequest(request, HnsItemSide.ATTACKER) == true
                )
                putHnsHoldEffectDescriptor(this, request, HnsItemSide.ATTACKER)
            }
            (request.hnsLiveBattleState?.attackerRawStats ?: request.vanillaLiveBattleState?.attackerRawStats)?.let { raw ->
                put("rawStats", JSONObject().apply {
                    request.vanillaLiveBattleState?.attackerMaxHp?.let { put("hp", it) }
                    put("attack", raw.attack)
                    put("defense", raw.defense)
                    put("speed", raw.speed)
                    put("spAttack", raw.spAttack)
                    put("spDefense", raw.spDefense)
                })
            }
            request.hnsLiveBattleState?.attackerStatStages?.let { stages ->
                put("statStages", JSONArray(stages))
            }
            request.hnsLiveBattleState?.attackerBadgeBoosts?.let { b ->
                put("badgeBoosts", JSONObject().apply {
                    put("atk", b.atk)
                    put("def", b.def)
                    put("spe", b.spe)
                    put("spa", b.spa)
                    put("spd", b.spd)
                })
            }
        }
        put("attacker", atkObj)

        // Defender
        val defObj = JSONObject().apply {
            put("species", request.defender.species)
            put("level", request.defender.level)
            request.defender.item?.let { put("item", it) }
            if (request.defender.itemProvenance == CalcItemProvenance.BATTLE_EFFECTIVE) {
                request.defender.itemId?.let { put("hnsEffectiveItemId", it) }
            }
            request.defender.nature?.let { put("nature", it) }
            request.defender.ability?.let { put("ability", it) }
            request.defender.curHP?.let { put("curHP", it) }
            request.defender.status?.let { put("status", it) }
            request.defender.ivs?.let { ivs ->
                put("ivs", JSONObject().apply {
                    put("hp", ivs.hp)
                    put("atk", ivs.atk)
                    put("def", ivs.def)
                    put("spa", ivs.spa)
                    put("spd", ivs.spd)
                    put("spe", ivs.spe)
                })
            }
            request.defender.evs?.let { evs ->
                put("evs", JSONObject().apply {
                    put("hp", evs.hp)
                    put("atk", evs.atk)
                    put("def", evs.def)
                    put("spa", evs.spa)
                    put("spd", evs.spd)
                    put("spe", evs.spe)
                })
            }
            request.defender.boosts?.let { b ->
                put("boosts", JSONObject().apply {
                    put("atk", b.atk)
                    put("def", b.def)
                    put("spa", b.spa)
                    put("spd", b.spd)
                    put("spe", b.spe)
                })
            }
            val defenderOverride = request.defenderOverride
            val defenderTypes = request.hnsLiveBattleState?.defenderTypes
                ?: request.vanillaLiveBattleState?.defenderTypes
                ?: defenderOverride?.types
            if (defenderOverride != null || defenderTypes != null) {
                put("overrides", JSONObject().apply {
                    defenderTypes?.let { put("types", JSONArray(it)) }
                    defenderOverride?.let { override ->
                        put("baseStats", JSONObject().apply {
                            put("hp", override.baseStats.hp)
                            put("atk", override.baseStats.atk)
                            put("def", override.baseStats.def)
                            put("spa", override.baseStats.spa)
                            put("spd", override.baseStats.spd)
                            put("spe", override.baseStats.spe)
                        })
                    }
                })
            }
            (request.hnsLiveBattleState?.defenderRawStats ?: request.vanillaLiveBattleState?.defenderRawStats)?.let { raw ->
                put("rawStats", JSONObject().apply {
                    request.vanillaLiveBattleState?.defenderMaxHp?.let { put("hp", it) }
                    put("attack", raw.attack)
                    put("defense", raw.defense)
                    put("speed", raw.speed)
                    put("spAttack", raw.spAttack)
                    put("spDefense", raw.spDefense)
                })
            }
            request.hnsLiveBattleState?.let { live ->
                live.defenderSemiInvulnerableState?.let { put("hnsSemiInvulnerableState", it) }
                live.defenderMinimize?.let { put("hnsMinimize", it) }
                live.defenderAutotomizeCount?.let { put("hnsAutotomizeCount", it) }
                live.defenderHp?.let { put("hpAtHit", it) }
                live.defenderMaxHp?.let { put("maxHpAtHit", it) }
                if (HnsRepeatedStrikeAuthority.isFamily(request)) {
                    live.defenderHp?.let { put("hp", it) }
                    live.defenderMaxHp?.let { put("maxHP", it) }
                }
                live.defenderStatus1?.let { put("status1", it) }
                live.defenderPersistentVolatiles?.let { put("hnsSubstitute", it.substitute); put("hnsEndured", it.endured) }
                if (HnsRepeatedStrikeCountAuthority.isEscalatingMove(pinnedHnsMove?.id)) {
                    live.defenderGlaiveRush?.let { put("hnsGlaiveRush", it) }
                    live.defenderPersistentVolatiles?.let {
                        put("hnsForesight", it.foresight); put("hnsMiracleEye", it.miracleEye); put("hnsTelekinesis", it.telekinesis)
                    }
                }
                request.defender.abilityId?.let { put("hnsEffectiveAbilityId", it) }
                live.defenderSpeciesId?.let { put("hnsSpeciesId", it) }
                live.defenderNeutralizingGas?.let { put("hnsNeutralizingGas", it) }
                live.defenderPersistentVolatiles?.let { put("hnsGastroAcid", it.gastroAcid) }
                live.defenderPersonality?.let { put("hnsPersonality", it) }
                if (live.defenderGender != com.dualdex.pokemon.hns.HnsBattlerGender.UNKNOWN) {
                    put("hnsGender", live.defenderGender.name)
                }
                live.defenderTransformed?.let { put("hnsTransformed", it) }
                live.defenderEmbargo?.let { put("hnsEmbargo", it) }
                live.defenderMetronomeItemCounter?.let { put("hnsMetronomeItemCounter", it) }
                live.defenderTransformedMonSpecies?.let { put("hnsTransformedMonSpecies", it) }
                live.defenderBoosterEnergyActivated?.let { put("hnsBoosterEnergyActivated", it) }
                live.defenderParadoxBoostedStat?.let { put("hnsParadoxBoostedStat", it) }
                live.defenderVesselOfRuin?.let { put("hnsVesselOfRuin", it) }
                live.defenderSwordOfRuin?.let { put("hnsSwordOfRuin", it) }
                live.defenderTabletsOfRuin?.let { put("hnsTabletsOfRuin", it) }
                live.defenderBeadsOfRuin?.let { put("hnsBeadsOfRuin", it) }
                if (live.defenderScreensObserved) put("hnsSideStatuses", live.defenderSideStatuses)
                live.defenderGimmick?.let { put("hnsActiveGimmick", it) }
                live.defenderSlowStartTimer?.let { put("hnsSlowStartTimer", it) }
                live.defenderIsFirstTurn?.let { put("hnsIsFirstTurn", it) }
            }
            if (request.typeSystem == "hns_2_0_5") {
                put(
                    "hnsAbilityShield",
                    HnsHoldEffectAuthority.abilityShieldActiveIgnoringAbilityForRequest(request, HnsItemSide.DEFENDER) == true
                )
                putHnsHoldEffectDescriptor(this, request, HnsItemSide.DEFENDER)
            }
            request.hnsLiveBattleState?.defenderStatStages?.let { stages ->
                put("statStages", JSONArray(stages))
            }
            request.hnsLiveBattleState?.defenderBadgeBoosts?.let { b ->
                put("badgeBoosts", JSONObject().apply {
                    put("atk", b.atk)
                    put("def", b.def)
                    put("spe", b.spe)
                    put("spa", b.spa)
                    put("spd", b.spd)
                })
            }
        }
        request.hnsLiveBattleState?.defenderChosenMove?.let { defObj.put("hnsChosenMove", it) }
        request.hnsLiveBattleState?.defenderProtectedMethod?.let { defObj.put("hnsProtectedMethod", it) }
        request.hnsLiveBattleState?.defenderRecordMoves?.let { defObj.put("hnsRecordMoves", JSONArray(it)) }
        put("defender", defObj)

        // Move
        val hnsFixedSingleHitMove = pinnedHnsMove?.let { move ->
            move.power > 0 && com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry.classify(move.id).category.isSupportedFixedSingleHit
        }
        val hnsMoveAuthority = if (request.typeSystem == "hns_2_0_5") {
            HnsMoveAuthority.forRequest(request, pinnedHnsMove?.let { com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry.classify(it.id).category.isSupportedSelectedStrike })
        } else {
            null
        }
        val moveObj = JSONObject().apply {
            put("name", request.move.name)
            put("isCrit", request.move.isCrit)
            if (request.typeSystem == "hns_2_0_5") {
                // Group C metadata is looked up by the exact pinned move name -> move ID. The
                // request has no caller-owned flags/priority field, so fabricated JSON operands
                // cannot create or bypass an immunity.
                pinnedHnsMove?.let { move ->
                    val moveId = move.id
                    val hnsMoveFlags = com.dualdex.pokemon.hns.Hns205MoveEffects
                        .immunityFlagsById[moveId].orEmpty().toMutableSet()
                    when (hnsMoveAuthority?.soundMove) {
                        true -> hnsMoveFlags += "soundMove"
                        false, null -> hnsMoveFlags -= "soundMove"
                    }
                    put("hnsMoveId", moveId)
                    put("hnsMoveEffect", com.dualdex.pokemon.hns.Hns205MoveEffects.effectById[moveId])
                    put("hnsIsOrdinary", moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.ordinaryMoveIds)
                    put("hnsFixedSingleHit", hnsFixedSingleHitMove == true)
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedTwoHitPlainMoveIds) {
                        put("hnsMoveFamily", "FIXED_TWO_HIT_PLAIN")
                        put("hnsSourceType", "TYPE_${move.type.name}")
                        put("hnsSourceCategory", "DAMAGE_CATEGORY_${move.category.name}")
                        put("hnsSourceTarget", "TARGET_SELECTED")
                        put("hnsSourcePriority", 0)
                        put("hnsSourceStrikeCount", 2)
                        put("hnsMultiHit", false)
                        put("hnsFixedRepeatedStrike", true)
                    }
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.variableMultiHitPlainMoveIds) {
                        put("hnsMoveFamily", "VARIABLE_MULTI_HIT_PLAIN")
                        put("hnsVariableMultiHitPlain", true)
                        put("hnsDescriptorSha256", com.dualdex.pokemon.hns.Hns205MoveEffects.variableMultiHitDescriptorSha256ById[moveId])
                        put("hnsSourceName", move.name)
                        put("hnsSourcePower", move.power)
                        put("hnsSourceType", "TYPE_${move.type.name}")
                        put("hnsSourceCategory", "DAMAGE_CATEGORY_${move.category.name}")
                        put("hnsSourceAccuracy", move.accuracy)
                        put("hnsSourcePp", move.pp)
                        put("hnsSourceTarget", "TARGET_SELECTED")
                        put("hnsSourcePriority", 0)
                        put("hnsSourceStrikeCount", JSONObject.NULL)
                        put("hnsMultiHit", true)
                        put("hnsFixedRepeatedStrike", false)
                        put("hnsSourceAdditionalEffects", JSONArray())
                        put("hnsSourcePreAttackEffects", JSONArray())
                    }
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.variableMultiHitScaleShotMoveIds) {
                        put("hnsMoveFamily", "VARIABLE_MULTI_HIT_SCALE_SHOT")
                        put("hnsScaleShot", true)
                        put("hnsDescriptorSha256", com.dualdex.pokemon.hns.Hns205MoveEffects.scaleShotDescriptorSha256)
                        put("hnsSourceName", move.name)
                        put("hnsSourcePower", move.power)
                        put("hnsSourceType", "TYPE_${move.type.name}")
                        put("hnsSourceCategory", "DAMAGE_CATEGORY_${move.category.name}")
                        put("hnsSourceAccuracy", move.accuracy)
                        put("hnsSourcePp", move.pp)
                        put("hnsSourceTarget", "TARGET_SELECTED")
                        put("hnsSourcePriority", 0)
                        put("hnsSourceStrikeCount", JSONObject.NULL)
                        put("hnsMultiHit", true)
                        put("hnsFixedRepeatedStrike", false)
                        put("hnsSourceAdditionalEffects", JSONArray().put(JSONObject().put("moveEffect", "MOVE_EFFECT_SCALE_SHOT")))
                        put("hnsSourcePreAttackEffects", JSONArray())
                    }
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.semiInvulnerablePreviewMoveIds) {
                        val descriptor = com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry.classify(moveId)
                        val source = com.dualdex.pokemon.hns.Hns205MoveEffects
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW.name)
                        put("hnsSemiInvulnerablePreview", true)
                        put("hnsDescriptorSha256", source.semiInvulnerablePreviewDescriptorSha256ById[moveId])
                        put("hnsSourceName", move.name)
                        put("hnsSourcePower", move.power)
                        put("hnsSourceType", "TYPE_${move.type.name}")
                        put("hnsSourceCategory", "DAMAGE_CATEGORY_${move.category.name}")
                        put("hnsSourceAccuracy", move.accuracy)
                        put("hnsSourcePp", move.pp)
                        put("hnsSourceTarget", "TARGET_SELECTED")
                        put("hnsSourcePriority", 0)
                        put("hnsSourceStrikeCount", 1)
                        put("hnsMultiHit", false)
                        put("hnsFixedRepeatedStrike", false)
                        put("hnsSourceAdditionalEffects", JSONArray().apply {
                            if (moveId == 340) put(JSONObject().put("moveEffect", "MOVE_EFFECT_PARALYSIS").put("chance", 30).put("sheerForceOverride", false).put("preAttackEffect", false))
                            if (moveId == 566) put(JSONObject().put("moveEffect", "MOVE_EFFECT_FEINT").put("chance", 0).put("sheerForceOverride", false).put("preAttackEffect", false))
                        })
                        put("hnsSourcePreAttackEffects", JSONArray())
                        put("hnsGravityBanned", moveId == 19 || moveId == 340)
                        put("hnsSourcePunchingMove", false)
                        put("hnsSourceBallisticMove", false)
                        put("hnsPreparationState", when (moveId) {
                            19, 340 -> com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_ON_AIR
                            91 -> com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_UNDERGROUND
                            291 -> com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_UNDERWATER
                            else -> com.dualdex.pokemon.hns.HnsGroupDLayout.STATE_PHANTOM_FORCE
                        })
                        put("hnsIgnoresProtect", moveId == 566)
                        put("hnsMinimizeDoubleDamage", false)
                        if (descriptor.category != com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_SEMI_INVULNERABLE_PREVIEW)
                            throw IllegalStateException("Semi-invulnerable preview registry mismatch")
                    }
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitBelchMoveIds) {
                        // Belch's only authority is the attacker's observed party-member ateBerry; the
                        // packet carries the pinned descriptor so QuickJS can revalidate it exactly.
                        check(com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry.classify(moveId).category ==
                            com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_BELCH) { "Belch registry mismatch" }
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_BELCH.name)
                        put("hnsDescriptorSha256", com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitBelchDescriptorSha256ById[moveId])
                        put("hnsSourceName", move.name)
                        put("hnsSourcePower", move.power)
                        put("hnsSourceType", "TYPE_${move.type.name}")
                        put("hnsSourceCategory", "DAMAGE_CATEGORY_${move.category.name}")
                        put("hnsSourceAccuracy", move.accuracy)
                        put("hnsSourcePp", move.pp)
                        put("hnsSourceTarget", "TARGET_SELECTED")
                        put("hnsSourcePriority", 0)
                        put("hnsSourceStrikeCount", 1)
                        put("hnsMultiHit", false)
                        put("hnsFixedRepeatedStrike", false)
                        put("hnsSourceAdditionalEffects", JSONArray())
                        put("hnsSourcePreAttackEffects", JSONArray())
                        put("hnsSourcePunchingMove", false)
                        put("hnsSourceBallisticMove", false)
                    }
                    put("hnsIsExplosion", moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitExplosionMoveIds)
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitExplosionMoveIds) put("hnsExplosionUserHpAtDamage", 0)
                    put("hnsIsUnderwater", moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitUnderwaterMoveIds)
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitUnderwaterMoveIds) {
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_UNDERWATER.name)
                        put("hnsDamagesUnderwater", true)
                    }
                    com.dualdex.pokemon.hns.Hns205MoveEffects.statusDoublePowerMaskById[moveId]?.let { mask ->
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_STATUS_DOUBLE.name)
                        put("hnsIsStatusDouble", true)
                        put("hnsStatusDoubleMask", mask)
                    }
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitGyroBallMoveIds)
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_GYRO_BALL.name)
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitElectroBallMoveIds)
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ELECTRO_BALL.name)
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitEscapeMoveIds)
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ESCAPE.name)
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitRapidSpinMoveIds)
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_RAPID_SPIN.name)
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitRolloutMoveIds) {
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_ROLLOUT.name)
                        put("hnsSourceType", "TYPE_${move.type.name}")
                        put("hnsSourceCategory", "DAMAGE_CATEGORY_${move.category.name}")
                        put("hnsSourceTarget", "TARGET_SELECTED")
                        put("hnsSourcePriority", com.dualdex.pokemon.hns.Hns205MoveEffects.basePriorityById[moveId])
                        put("hnsSourceStrikeCount", 1)
                    }
                    if (moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitBrineMoveIds) {
                        put("hnsMoveFamily", com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.FIXED_SINGLE_HIT_BRINE.name)
                    }
                    val postBetaCategory = com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry.classify(moveId).category
                    if (HnsPostBetaMoveAuthority.isPostBetaCategory(postBetaCategory) ||
                        postBetaCategory == com.dualdex.pokemon.hns.HnsMoveMechanicsCategory.ESCALATING_THREE_HIT
                    ) {
                        put("hnsMoveFamily", postBetaCategory.name)
                    }
                    put("hnsIsEarthquake", moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitEarthquakeMoveIds)
                    com.dualdex.pokemon.hns.Hns205MoveEffects.earthquakeDamagesUndergroundById[moveId]?.let { put("hnsDamagesUnderground", it) }
                    put("hnsIsDrain", moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.fixedSingleHitDrainMoveIds)
                    put("hnsMoveFlags", JSONArray(
                        hnsMoveFlags.sorted()
                    ))
                    put("hnsMoveAbilityFlags", JSONArray(
                        com.dualdex.pokemon.hns.Hns205MoveEffects.abilityMoveFlagsById[moveId].orEmpty().sorted()
                    ))
                    put("hnsUnknownPunching", com.dualdex.pokemon.hns.Hns205MoveEffects
                        .unknownAbilityMoveFlagsById[moveId]?.contains("punchingMove") == true)
                    com.dualdex.pokemon.hns.Hns205MoveEffects.makesContactById[moveId]?.let {
                        put("hnsMakesContact", it)
                    }
                    put("hnsUnknownContact", moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.unknownContactMoveIds)
                    com.dualdex.pokemon.hns.Hns205MoveEffects.sheerForceAffectedById[moveId]?.let {
                        put("hnsSheerForceAffected", it)
                    }
                    put("hnsUnknownSheerForce", moveId in com.dualdex.pokemon.hns.Hns205MoveEffects.unknownSheerForceMoveIds)
                    com.dualdex.pokemon.hns.Hns205MoveEffects.unknownImmunityFlagsById[moveId]?.let {
                        put("hnsUnknownMoveFlags", JSONArray(it.sorted()))
                    }
                    com.dualdex.pokemon.hns.Hns205MoveEffects.unknownAbilityMoveFlagsById[moveId]?.let {
                        put("hnsUnknownMoveAbilityFlags", JSONArray(it.sorted()))
                    }
                    com.dualdex.pokemon.hns.Hns205MoveEffects.targetClassByMoveId[moveId]?.let {
                        put("hnsTargetClass", it)
                    }
                    HnsGroupCPolicy.effectivePriority(request, moveId)?.let {
                        put("effectivePriority", it)
                    }
                }
            }
            request.moveOverride?.let { override ->
                put("overrides", JSONObject().apply {
                    put("basePower", override.basePower)
                    put("type", hnsMoveAuthority?.effectiveType?.displayName ?: override.type)
                    (hnsMoveAuthority?.category?.displayName ?: override.category)?.let {
                        put("category", it)
                    }
                    hnsMoveAuthority?.ateBoost?.let { put("ateBoost", it) }
                })
            }
        }
        put("move", moveObj)

        // Field
        val fieldObj = JSONObject().apply {
            put("gameType", request.field.gameType)
            request.field.weather?.let { put("weather", it) }
            request.hnsLiveBattleState?.takeIf { it.weatherObserved }?.let {
                put("hnsWeatherWord", it.weatherWord)
            }
            // H&S terrain abilities read ctx->fieldStatuses. This operand comes only from the
            // boundary-owned live word after capability policy has neutralized ignored bits.
            request.hnsLiveBattleState?.fieldStatuses?.let {
                put("hnsFieldStatuses", it)
            }
            request.hnsLiveBattleState?.attackerTerrainApplicability?.let {
                put("hnsTerrainAttackerAffected", it == HnsTerrainApplicability.AFFECTED)
            }
            request.hnsLiveBattleState?.defenderTerrainApplicability?.let {
                put("hnsTerrainDefenderAffected", it == HnsTerrainApplicability.AFFECTED)
            }
            request.field.terrain?.let { put("terrain", it) }
            // Boundary-owned live target count (GetMoveTargetCount). Absent today because no reader
            // supplies it; when absent the H&S engine fails closed for Doubles spread moves.
            request.hnsLiveBattleState?.moveTargetCount?.let { put("targetCount", it) }
            request.hnsLiveBattleState?.doubles?.let { doubles ->
                put("hnsDoubles", JSONObject().apply {
                    put("helpingHand", doubles.helpingHand)
                    put("attackerPartnerAbility", doubles.attackerPartnerAbility)
                    put("defenderPartnerAbility", doubles.defenderPartnerAbility)
                    put("attackerPartnerSpecies", doubles.attackerPartnerSpecies)
                    put("defenderPartnerSpecies", doubles.defenderPartnerSpecies)
                    put("fieldAbilities", JSONArray(doubles.fieldAbilities.sorted()))
                    put("ruinFlags", doubles.ruinFlags)
                })
            }
            request.field.defenderSide?.let { side ->
                put("defenderSide", JSONObject().apply {
                    if (side.isReflect) put("isReflect", true)
                    if (side.isLightScreen) put("isLightScreen", true)
                })
            }
        }
        put("field", fieldObj)
    }.toString()
    }

private fun putHnsHoldEffectDescriptor(
    target: JSONObject,
    request: DamageCalculationRequest,
    side: HnsItemSide
) {
    val resolution = HnsHoldEffectAuthority.forRequest(request, side)
    target.put("hnsHoldEffectState", resolution.state.name)
    target.put("hnsRawItemId", resolution.itemId ?: JSONObject.NULL)
    target.put("hnsEffectiveHoldEffect", resolution.effectiveHoldEffect ?: JSONObject.NULL)
    target.put("hnsHoldEffectParam", resolution.item?.holdEffectParam ?: JSONObject.NULL)
    target.put(
        "hnsItemType",
        resolution.itemId?.let(com.dualdex.pokemon.hns.HnsItemRegistry::itemTypeName) ?: JSONObject.NULL
    )
    val live = request.hnsLiveBattleState
    val speciesId = if (side == HnsItemSide.ATTACKER) live?.attackerSpeciesId else live?.defenderSpeciesId
    val transformed = if (side == HnsItemSide.ATTACKER) live?.attackerTransformed else live?.defenderTransformed
    val transformedSpecies = if (side == HnsItemSide.ATTACKER) {
        live?.attackerTransformedMonSpecies
    } else {
        live?.defenderTransformedMonSpecies
    }
    target.put("hnsSpeciesId", speciesId ?: JSONObject.NULL)
    target.put("hnsBaseSpeciesId", Hns205SpeciesMechanics.baseSpeciesId(speciesId) ?: JSONObject.NULL)
    val defenseSpecies = when (transformed) {
        true -> transformedSpecies
        false -> speciesId
        null -> null
    }
    target.put("hnsEvioliteCanEvolve", Hns205SpeciesMechanics.canEvolve(defenseSpecies) ?: JSONObject.NULL)
    if (side == HnsItemSide.DEFENDER) {
        val berry = HnsResistBerryAuthority.forRequest(request)
        target.put("hnsResistBerryState", berry.state.name)
        target.put("hnsResistBerryItemId", berry.itemId ?: JSONObject.NULL)
        target.put("hnsResistBerryModifierQ12", berry.modifierQ12 ?: JSONObject.NULL)
        target.put("hnsResistBerryRule", berry.rule)
    }
}

private fun JSONObject.optNullableString(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key)

/** Strict parser: absence and malformed sequence data never become an old single-hit result. */
internal fun parseRepeatedStrikeResult(response: JSONObject): RepeatedStrikeResult? = runCatching {
    val s = response.getJSONObject("repeatedStrike")
    fun integer(value: Any): Int {
        require(value is Number && value.toDouble().isFinite() && value.toDouble() == value.toInt().toDouble())
        return value.toInt()
    }
    fun ints(a: JSONArray) = (0 until a.length()).map { integer(a.get(it)) }
    val totals = s.getJSONArray("totals")
    val later = s.optJSONArray("laterStrikeRolls") ?: JSONArray()
    require(totals.length() in 1..4 && s.getJSONArray("totalUnavailableReasons").length() == 0)
    val parsedTotals = (0 until totals.length()).map { index ->
        val t = totals.getJSONObject(index)
        RepeatedStrikeTotal(integer(t.get("nominalCount")), integer(t.get("minHpLoss")), integer(t.get("maxHpLoss")),
            integer(t.get("minExecutedHits")), integer(t.get("maxExecutedHits")))
    }
    val assumptions = s.getJSONArray("assumptions")
    RepeatedStrikeResult(ints(s.getJSONArray("nominalCounts")), ints(s.getJSONArray("firstStrikeRolls")),
        parsedTotals,
        (0 until assumptions.length()).map(assumptions::getString),
        laterStrikeRolls = (0 until later.length()).map { ints(later.getJSONArray(it)) })
}.getOrNull()
