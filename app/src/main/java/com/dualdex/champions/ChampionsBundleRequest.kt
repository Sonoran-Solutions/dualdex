package com.dualdex.champions

import com.dualdex.calculator.CalcGameTypes
import com.dualdex.calculator.StatBlock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The two stat systems of `champions_calc_bundle.js`. One request never mixes them. */
sealed interface ChampionsStatSpread {
    /** Pokémon Champions: Stat Points, flat Level 50, no IVs. */
    data class StatPoints(val spread: ChampionsSpSpread) : ChampionsStatSpread

    /** Standard Gen 9: EVs, IVs and level. */
    data class EvIv(
        val evs: StatBlock = StatBlock(),
        val ivs: StatBlock = StatBlock(31, 31, 31, 31, 31, 31),
        val level: Int = 50
    ) : ChampionsStatSpread {
        init {
            require(BattleStat.values().all { it.of(evs) in 0..252 }) { "EVs must be in 0..252: $evs" }
            require(BattleStat.total(evs) <= 510) { "EV total ${BattleStat.total(evs)} exceeds 510" }
            require(BattleStat.values().all { it.of(ivs) in 0..31 }) { "IVs must be in 0..31: $ivs" }
            require(level in 1..100) { "Level must be in 1..100, got $level" }
        }
    }
}

data class ChampionsCombatant(
    val species: String,
    val spread: ChampionsStatSpread,
    val nature: String,
    /** Required unless [megaForm] fixes it, so the engine never has to guess. */
    val ability: String? = null,
    /**
     * Whether a conditional ability is in effect: Intimidate or Flash Fire triggered, Slow Start or
     * Unburden running, and for Disguise / Ice Face `false` once it is broken. Null leaves it to the
     * bundle, which treats Disguise / Ice Face as intact and the others as not active, and says so in
     * [ChampionsBundleResponse.Success.assumptions].
     */
    val abilityOn: Boolean? = null,
    val item: String? = null,
    /** Full form name, e.g. `Charizard-Mega-X`; the bundle validates it against its Mega registry. */
    val megaForm: String? = null,
    val teraType: String? = null,
    val boosts: StatBlock = StatBlock(),
    /** `brn`, `par`, `psn`, `tox`, `slp`, `frz`, or null when healthy. */
    val status: String? = null,
    val currentHp: Int? = null,
    val gender: String? = null,
    /** Protosynthesis / Quark Drive stat; null lets the bundle derive it. */
    val boostedStat: BattleStat? = null,
    val alliesFainted: Int = 0
) {
    init {
        require(species.isNotBlank()) { "Species is required" }
        require(BattleStat.natureOrNull(nature) != null) { "Unknown nature: $nature" }
        require(ability != null || megaForm != null) { "$species: ability is required" }
        require(megaForm == null || teraType == null) { "$species cannot be both Mega Evolved and Terastallized" }
        require(boosts.hp == 0 && BattleStat.values().all { it.of(boosts) in -6..6 }) { "Stat stages must be in -6..6: $boosts" }
        require(boostedStat != BattleStat.HP) { "HP cannot be the boosted stat" }
        require(alliesFainted in 0..5) { "alliesFainted must be in 0..5, got $alliesFainted" }
        require(currentHp == null || currentHp >= 1) { "currentHp must be at least 1, got $currentHp" }
    }
}

data class ChampionsMove(
    val name: String,
    val isCrit: Boolean = false,
    val hits: Int? = null,
    val isStellarFirstUse: Boolean = false,
    /** Only one target left: a spread move loses its x0.75, and Dragon Darts strikes it twice. */
    val hitsSingleTarget: Boolean = false,
    /**
     * Assurance: the target already lost HP this turn. Avalanche / Revenge: it already damaged the
     * user. Null means normal power, reported as an assumption. Other moves do not accept it.
     */
    val isPowerDoubled: Boolean? = null
)

data class ChampionsSide(
    val reflect: Boolean = false,
    val lightScreen: Boolean = false,
    val auroraVeil: Boolean = false,
    val tailwind: Boolean = false,
    val helpingHand: Boolean = false,
    val friendGuard: Boolean = false,
    val protected: Boolean = false
)

data class ChampionsField(
    val gameType: String = CalcGameTypes.DOUBLES,
    /** `Sun`, `Rain`, `Sand` or `Snow`. */
    val weather: String? = null,
    /** `Electric`, `Grassy`, `Misty` or `Psychic`. */
    val terrain: String? = null,
    val trickRoom: Boolean = false,
    /** Ruin abilities of Pokémon other than the attacker and the defender. */
    val beadsOfRuin: Boolean = false,
    val swordOfRuin: Boolean = false,
    val tabletsOfRuin: Boolean = false,
    val vesselOfRuin: Boolean = false,
    val attackerSide: ChampionsSide = ChampionsSide(),
    val defenderSide: ChampionsSide = ChampionsSide()
)

/** A request to `champions_calc_bundle.js`, or through [toGen69Json] to `gen69_calc_bundle.js` (`DualDexCalc.calculateDamage`). */
data class ChampionsBundleRequest(
    val attacker: ChampionsCombatant,
    val defender: ChampionsCombatant,
    val move: ChampionsMove,
    val field: ChampionsField = ChampionsField()
) {
    init {
        require((attacker.spread is ChampionsStatSpread.StatPoints) == (defender.spread is ChampionsStatSpread.StatPoints)) {
            "Attacker and defender must use the same stat system"
        }
    }

    val mode: String get() = if (attacker.spread is ChampionsStatSpread.StatPoints) MODE_CHAMPIONS_SP else MODE_GEN9_EV

    fun toJson(): String = body().put("mode", mode).toString()

    /**
     * The same matchup for `gen69_calc_bundle.js`. Mechanics [generation] does not have are left out
     * when they are off, and passed on when they are on, so that the bundle refuses them by name.
     */
    fun toGen69Json(generation: Int): String {
        require(generation in GEN69_RULESETS) { "Generation must be one of ${GEN69_RULESETS.keys}, got $generation" }
        require(mode == MODE_GEN9_EV) { "Generation $generation uses EVs and IVs, not Stat Points" }
        val json = body().put("gen", generation)
        val field = json.getJSONObject("field")
        fun dropOff(target: JSONObject, vararg keys: String) =
            keys.filter { target.opt(it) == false || target.opt(it) == 0 }.forEach(target::remove)
        if (generation < 9) {
            for (side in listOf("attacker", "defender")) dropOff(json.getJSONObject(side), "alliesFainted")
            dropOff(json.getJSONObject("move"), "isStellarFirstUse")
            dropOff(field, "isBeadsOfRuin", "isSwordOfRuin", "isTabletsOfRuin", "isVesselOfRuin")
            // Snow replaced Hail in Generation 9.
            if (this.field.weather == "Snow") field.put("weather", "Hail")
        }
        if (generation < 7) for (side in listOf("attackerSide", "defenderSide")) dropOff(field.getJSONObject(side), "isAuroraVeil")
        return json.toString()
    }

    private fun body(): JSONObject = JSONObject()
        .put("attacker", combatant(attacker))
        .put("defender", combatant(defender))
        .put(
            "move",
            JSONObject().put("name", move.name).put("isCrit", move.isCrit).putOpt("hits", move.hits)
                .put("isStellarFirstUse", move.isStellarFirstUse).put("hitsSingleTarget", move.hitsSingleTarget)
                .putOpt("isPowerDoubled", move.isPowerDoubled)
        )
        .put(
            "field",
            JSONObject().put("gameType", field.gameType).putOpt("weather", field.weather).putOpt("terrain", field.terrain)
                .put("isTrickRoom", field.trickRoom)
                .put("isBeadsOfRuin", field.beadsOfRuin).put("isSwordOfRuin", field.swordOfRuin)
                .put("isTabletsOfRuin", field.tabletsOfRuin).put("isVesselOfRuin", field.vesselOfRuin)
                .put("attackerSide", side(field.attackerSide)).put("defenderSide", side(field.defenderSide))
        )

    private fun combatant(c: ChampionsCombatant): JSONObject {
        val json = JSONObject().put("species", c.species).put("nature", c.nature)
            .putOpt("ability", c.ability).putOpt("abilityOn", c.abilityOn).putOpt("item", c.item).putOpt("megaForm", c.megaForm).putOpt("teraType", c.teraType)
            .putOpt("status", c.status).putOpt("curHP", c.currentHp).putOpt("gender", c.gender)
            .putOpt("boostedStat", c.boostedStat?.key).put("alliesFainted", c.alliesFainted)
            .put("boosts", block(c.boosts, BattleStat.values().filter { it != BattleStat.HP }))
        when (val spread = c.spread) {
            is ChampionsStatSpread.StatPoints -> json.put("sps", block(spread.spread.points))
            is ChampionsStatSpread.EvIv -> json.put("evs", block(spread.evs)).put("ivs", block(spread.ivs)).put("level", spread.level)
        }
        return json
    }

    private fun side(s: ChampionsSide) = JSONObject()
        .put("isReflect", s.reflect).put("isLightScreen", s.lightScreen).put("isAuroraVeil", s.auroraVeil)
        .put("isTailwind", s.tailwind).put("isHelpingHand", s.helpingHand).put("isFriendGuard", s.friendGuard)
        .put("isProtected", s.protected)

    private fun block(b: StatBlock, stats: List<BattleStat> = BattleStat.values().toList()) =
        stats.fold(JSONObject()) { json, stat -> json.put(stat.key, stat.of(b)) }

    companion object {
        const val ASSET_NAME = "champions_calc_bundle.js"
        const val MODE_CHAMPIONS_SP = "champions_sp"
        const val MODE_GEN9_EV = "gen9_ev"

        /** Generation to the `ruleset` that `gen69_calc_bundle.js` answers with. */
        val GEN69_RULESETS = mapOf(6 to "gen6_xy_oras", 7 to "gen7_sm_usum", 8 to "gen8_swsh_bdsp", 9 to "gen9_sv")
    }
}

sealed interface ChampionsBundleResponse {
    data class Success(
        val mode: String,
        /** One list of 16 ascending rolls per strike. */
        val damageByHit: List<List<Int>>,
        val minDamage: Int,
        val maxDamage: Int,
        val attackerStats: StatBlock,
        val defenderStats: StatBlock,
        val defenderMaxHp: Int,
        val attackerSpeed: Int,
        val defenderSpeed: Int,
        val description: String,
        val koChance: String,
        /** Values the engine filled in or treats as hypothetical; show these next to the result. */
        val assumptions: List<String>
    ) : ChampionsBundleResponse

    /** The bundle refused the request, or its response was not the expected shape. */
    data class Failure(val message: String) : ChampionsBundleResponse

    companion object {
        private const val ROLLS = 16

        private val CHAMPIONS_BUNDLE_MODES = setOf(ChampionsBundleRequest.MODE_CHAMPIONS_SP, ChampionsBundleRequest.MODE_GEN9_EV)

        /** Never throws; anything unexpected (including a null engine result) is a [Failure]. */
        fun parse(json: String?): ChampionsBundleResponse = parse(json, CHAMPIONS_BUNDLE_MODES)

        /** Also a [Failure] when the engine answered for another ruleset than [expectedRuleset]. */
        fun parse(json: String?, expectedRuleset: String): ChampionsBundleResponse = parse(json, setOf(expectedRuleset))

        private fun parse(json: String?, rulesets: Set<String>): ChampionsBundleResponse {
            if (json == null) return Failure("The calculator returned no result")
            return try {
                val root = JSONObject(json)
                when (root.get("success")) {
                    true -> success(root, rulesets)
                    false -> Failure(string(root, "error"))
                    else -> Failure("Malformed calculator response: success is not a boolean")
                }
            } catch (e: JSONException) {
                Failure("Malformed calculator response: ${e.message}")
            }
        }

        private fun success(root: JSONObject, rulesets: Set<String>): Success {
            val hits = list(root.getJSONArray("damageByHit")) { strike -> list(strike as? JSONArray ?: malformed("damageByHit"), ::int) }
            if (hits.isEmpty() || hits.any { rolls -> rolls.size != ROLLS || rolls.first() < 0 || rolls != rolls.sorted() }) malformed("damageByHit")
            val min = int(root.get("minDamage"))
            val max = int(root.get("maxDamage"))
            // Long: huge rolls must not wrap around to a total that happens to match.
            if (min.toLong() != hits.sumOf { it.first().toLong() } || max.toLong() != hits.sumOf { it.last().toLong() }) malformed("damage range")
            val mode = string(root, "ruleset")
            if (mode !in rulesets) malformed("ruleset")
            val defender = root.getJSONObject("defender")
            val speed = root.getJSONObject("speed")
            return Success(
                mode = mode,
                damageByHit = hits,
                minDamage = min,
                maxDamage = max,
                attackerStats = stats(root.getJSONObject("attacker")),
                defenderStats = stats(defender),
                defenderMaxHp = atLeast(1, "maxHP", defender.get("maxHP")),
                attackerSpeed = atLeast(0, "speed", speed.get("attacker")),
                defenderSpeed = atLeast(0, "speed", speed.get("defender")),
                description = string(root, "desc"),
                koChance = string(root, "koChance"),
                assumptions = list(root.getJSONArray("assumptions")) { it as? String ?: malformed("assumptions") }
            )
        }

        private fun stats(side: JSONObject): StatBlock =
            side.getJSONObject("stats").let { json -> BattleStat.block { atLeast(1, it.key, json.get(it.key)) } }

        // org.json's typed getters coerce ("12" -> 12, 1.9 -> 1); these do not.
        private fun int(value: Any?): Int = value as? Int ?: malformed("expected an integer, got $value")

        private fun atLeast(minimum: Int, what: String, value: Any?): Int =
            int(value).also { if (it < minimum) malformed("$what must be at least $minimum, got $it") }

        private fun string(json: JSONObject, key: String): String = json.get(key) as? String ?: malformed(key)

        private fun <T> list(array: JSONArray, convert: (Any?) -> T): List<T> = (0 until array.length()).map { convert(array.get(it)) }

        private fun malformed(what: String): Nothing = throw JSONException(what)
    }
}
