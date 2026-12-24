package com.dualdex.champions.ui

import com.dualdex.calculator.StatBlock
import com.dualdex.champions.BattleStat
import com.dualdex.champions.PreviewMoveCategory
import com.dualdex.pokemon.MoveDatabase
import com.dualdex.pokemon.PokemonType
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONException
import org.json.JSONObject

/** A species or Mega form as the Champions calculator knows it. */
data class DexSpecies(
    val name: String,
    val types: List<PokemonType>,
    val baseStats: StatBlock,
    /** The stated ability, or the engine's default when none was stated. */
    val ability: String?,
    /** The held item; for a Mega form always its stone. */
    val item: String?
)

data class DexMove(
    val name: String,
    val type: PokemonType,
    val category: PreviewMoveCategory,
    /** Total over all strikes; 0 for status moves, fixed damage and power that depends on the battle. */
    val power: Int,
    val isSpread: Boolean
) {
    val scalesWithType: Boolean get() = category != PreviewMoveCategory.STATUS && name !in FIXED_DAMAGE

    private companion object {
        val FIXED_DAMAGE = setOf(
            "Dragon Rage", "Endeavor", "Final Gambit", "Nature's Madness", "Night Shade", "Ruination", "Seismic Toss", "Sonic Boom", "Super Fang"
        )
    }
}

sealed interface DexResult<out T> {
    data class Found<T>(val value: T) : DexResult<T>
    data class Missing(val message: String) : DexResult<Nothing>
}

/**
 * Species and move facts, read from the responses of `champions_calc_bundle.js`. That bundle already
 * carries the Champions Mega forms and move changes, so the companion needs no second data table that
 * could disagree with its calculator.
 *
 * [evaluate] runs one request and returns null when the engine is unavailable. Answers are cached;
 * unavailability is not. Thread-safe, but slow on a cache miss: do not call it on the main thread.
 */
class ChampionsDex(private val evaluate: (String) -> String?) {
    private val answers = ConcurrentHashMap<String, DexResult<JSONObject>>()

    fun species(name: String, megaForm: String? = null, ability: String? = null, item: String? = null): DexResult<DexSpecies> =
        // A Mega form fixes the ability, whatever the base form had.
        probe(combatant(name, megaForm, ability.takeIf { megaForm == null }, item), "Splash").convert { root ->
            val pokemon = root.getJSONObject("attacker")
            val base = pokemon.getJSONObject("baseStats")
            val types = pokemon.getJSONArray("types")
            DexSpecies(
                name = pokemon.getString("species"),
                types = (0 until types.length()).map { type(types.getString(it)) },
                baseStats = BattleStat.block { base.getInt(it.key) },
                ability = pokemon.stringOrNull("ability"),
                item = pokemon.stringOrNull("item")
            )
        }

    /** The Champions Mega forms of [species]; empty when it has none. Null when the engine is unavailable. */
    fun megaForms(species: String): List<DexSpecies>? = ChampionsMegaNames.candidates(species).mapNotNull { form ->
        when (val result = species(species, form)) {
            is DexResult.Found -> result.value
            UNAVAILABLE -> return null
            is DexResult.Missing -> null
        }
    }

    /** [name] as [user] uses it: Pixilate, Dragonize, Ogerpon's masks and the like change a move's type. */
    fun move(name: String, user: JSONObject? = null): DexResult<DexMove> {
        val own = user?.let { probe(it, name).convert(::readMove) }
        if (own is DexResult.Found) return own
        val plain = probe(combatant("Snorlax", null, "Immunity", null), name).convert(::readMove)
        if (plain is DexResult.Found || plain == UNAVAILABLE) return plain
        // Known moves the engine refuses to calculate (Counter, Fissure, ...) still have a type.
        val known = MoveDatabase.getByName(name.trim()) ?: return plain
        return DexResult.Found(DexMove(known.name, known.type, PreviewMoveCategory.valueOf(known.category.name), 0, false))
    }

    private fun readMove(root: JSONObject): DexMove {
        val category = PreviewMoveCategory.valueOf(root.getString("moveCategory").uppercase())
        val power = if (category == PreviewMoveCategory.STATUS) 0 else totalPower(root)
        return DexMove(root.getString("moveName"), type(root.getString("moveType")), category, power.coerceIn(0, 250), root.getBoolean("isSpread"))
    }

    /** `movePower` is the power of the first strike only. */
    private fun totalPower(root: JSONObject): Int {
        val first = root.getInt("movePower")
        val strikes = root.getJSONArray("damageByHit")
        val count = strikes.length()
        fun strongest(strike: Int) = strikes.getJSONArray(strike).let { rolls -> (0 until rolls.length()).maxOfOrNull(rolls::getInt) ?: 0 }
        return when {
            // The second strike has twice the power of the first, the third three times.
            root.getString("moveName") in ESCALATING -> first * count * (count + 1) / 2
            // Parental Bond adds a strike at a quarter of the damage, but not to moves that strike twice on their own.
            count == 2 && root.getJSONObject("attacker").stringOrNull("ability") == "Parental Bond" && strongest(1) * 2 < strongest(0) -> first * 5 / 4
            else -> first * count
        }
    }

    private fun probe(attacker: JSONObject, move: String): DexResult<JSONObject> {
        val request = JSONObject().put("mode", "champions_sp").put("attacker", attacker).put("defender", target())
            .put("move", JSONObject().put("name", move)).toString()
        answers[request]?.let { return it }
        val response = evaluate(request) ?: return UNAVAILABLE
        val result = try {
            val root = JSONObject(response)
            if (root.getBoolean("success")) DexResult.Found(root) else DexResult.Missing(root.getString("error"))
        } catch (e: JSONException) {
            DexResult.Missing("Malformed calculator response: ${e.message}")
        }
        // Species and move names are typed by the user, so the number of different ones is not bounded.
        if (answers.size >= MAX_CACHED) answers.clear()
        answers[request] = result
        return result
    }

    private fun <T> DexResult<JSONObject>.convert(read: (JSONObject) -> T): DexResult<T> = when (this) {
        is DexResult.Missing -> this
        is DexResult.Found -> try {
            DexResult.Found(read(value))
        } catch (e: JSONException) {
            DexResult.Missing("Malformed calculator response: ${e.message}")
        } catch (e: IllegalArgumentException) {
            DexResult.Missing("Malformed calculator response: ${e.message}")
        }
    }

    companion object {
        val UNAVAILABLE = DexResult.Missing("The Champions calculator is not available")
        private const val MAX_CACHED = 512
        private val ESCALATING = setOf("Triple Axel", "Triple Kick")

        /** No immunities, and a Speed no other probe shares, so nothing about the target hides a move's facts. */
        private fun target() = combatant("Vaporeon", null, "Hydration", null)

        /**
         * For probes only, never for a damage calculation: the engine refuses Rivalry without both genders,
         * and "N" leaves it neutral.
         */
        fun combatant(species: String, megaForm: String?, ability: String?, item: String?): JSONObject =
            JSONObject().put("species", species).put("nature", "Serious").put("gender", "N").putOpt("megaForm", megaForm).putOpt("ability", ability).putOpt("item", item)

        private fun type(name: String): PokemonType = requireNotNull(PokemonType.fromString(name)) { "unknown type $name" }

        private fun JSONObject.stringOrNull(key: String): String? = if (isNull(key)) null else getString(key)
    }
}

/** Mega form names. A form is `<species>-Mega`, optionally with `-X`, `-Y` or `-Z`; three do not follow the rule. */
object ChampionsMegaNames {
    private val IRREGULAR = mapOf(
        "Floette-Eternal" to "Floette-Mega", "Meowstic" to "Meowstic-M-Mega", "Tatsugiri" to "Tatsugiri-Curly-Mega"
    )
    private val MEGA = Regex("^(.+)-Mega(-[XYZ])?$", RegexOption.IGNORE_CASE)

    fun candidates(species: String): List<String> {
        val irregular = IRREGULAR.entries.firstOrNull { it.key.equals(species.trim(), ignoreCase = true) }
        return if (irregular != null) listOf(irregular.value) else listOf("", "-X", "-Y", "-Z").map { "${species.trim()}-Mega$it" }
    }

    /** `Charizard-Mega-Y` to (`Charizard`, `Charizard-Mega-Y`); any other name to (name, null). */
    fun split(name: String): Pair<String, String?> {
        val irregular = IRREGULAR.entries.firstOrNull { it.value.equals(name, ignoreCase = true) }
        if (irregular != null) return irregular.key to irregular.value
        val match = MEGA.matchEntire(name) ?: return name to null
        return match.groupValues[1] to "${match.groupValues[1]}-Mega${match.groupValues[2].uppercase()}"
    }
}
