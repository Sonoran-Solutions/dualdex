package com.dualdex.search

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.PokedexEntry
import com.dualdex.pokemon.PokedexFilter
import com.dualdex.pokemon.PokedexLogic
import com.dualdex.pokemon.PokedexSnapshot
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesInfo

/** Species facets; all of them must pass. Stat minimums of 0 are inactive. */
data class SpeciesSearchFilter(
    val query: String = "",
    /** One type, or two for a dual-type AND match. */
    val types: Set<PokemonType> = emptySet(),
    /** The typing takes less than neutral damage from this type; an immunity also counts. */
    val resistsType: PokemonType? = null,
    val immuneToType: PokemonType? = null,
    val minBst: Int = 0,
    val minHp: Int = 0,
    val minAttack: Int = 0,
    val minDefense: Int = 0,
    val minSpAtk: Int = 0,
    val minSpDef: Int = 0,
    val minSpeed: Int = 0,
    val status: PokedexFilter = PokedexFilter.ALL
) {
    init {
        require(listOf(minBst, minHp, minAttack, minDefense, minSpAtk, minSpDef, minSpeed).all { it >= 0 }) {
            "Stat minimums must not be negative"
        }
    }

    val hasStatFilter: Boolean
        get() = minBst > 0 || minHp > 0 || minAttack > 0 || minDefense > 0 ||
            minSpAtk > 0 || minSpDef > 0 || minSpeed > 0

    internal val revealsSpecies: Boolean
        get() = types.isNotEmpty() || resistsType != null || immuneToType != null || hasStatFilter
}

data class MoveSearchFilter(
    val query: String = "",
    val type: PokemonType? = null,
    val category: MoveCategory? = null,
    val minPower: Int = 0
) {
    init {
        require(minPower >= 0) { "minPower must not be negative" }
    }
}

/** Offline search over the active [GameDataPack]. Blank queries keep canonical ID order. */
object CompanionSearchEngine {
    /** Above every move ID in the supported packs; absent IDs are skipped. */
    private const val MAX_MOVE_ID = 1_023
    private const val GEN3_MOVE_MAX_ID = 354

    /** A type-name hit ("fire") ranks after real name hits but before loose ones. */
    private val TYPE_NAME_SCORE = MatchTier.SUBSEQUENCE.ceiling
    private val DEX_EXACT_SCORE = MatchTier.EXACT.ceiling
    private val DEX_PARTIAL_SCORE = MatchTier.SUBSTRING.ceiling

    fun searchSpecies(
        pack: GameDataPack,
        filter: SpeciesSearchFilter = SpeciesSearchFilter(),
        snapshot: PokedexSnapshot? = null,
        dexNumbers: List<Int> = (1..PokedexLogic.defaultMaxEntries(0, snapshot, pack)).toList(),
        spoilerSafe: Boolean = true
    ): List<PokedexEntry> {
        val entries = PokedexLogic.buildEntries(
            dexNumbers = dexNumbers,
            pack = pack,
            snapshot = snapshot,
            filter = filter.status,
            spoilerSafe = spoilerSafe
        ).filter { entry ->
            // A masked entry that passed a facet would reveal the typing or stats it hides.
            if (entry.spoilerMasked) !filter.revealsSpecies else matchesFacets(entry, filter, pack)
        }
        return rankEntries(entries, filter.query)
    }

    /** Orders [entries] by relevance to [query]; masked entries match by dex number only. */
    fun rankEntries(entries: List<PokedexEntry>, query: String): List<PokedexEntry> {
        if (query.isBlank()) return entries
        val text = FuzzyMatcher.normalize(query)
        val number = DexNumberQuery.parse(query)
        return entries
            .mapNotNull { entry -> score(entry, text, number)?.let { entry to it } }
            .sortedWith(compareByDescending<Pair<PokedexEntry, Int>> { it.second }.thenBy { it.first.dexNum })
            .map { it.first }
    }

    fun searchMoves(pack: GameDataPack, filter: MoveSearchFilter = MoveSearchFilter()): List<MoveInfo> {
        // The Gen III pack is backed by a shared later-generation list; its own moves end at 354.
        val maxId = if (pack.allowGlobalFallback && pack.generation <= 3) GEN3_MOVE_MAX_ID else MAX_MOVE_ID
        val moves = (1..maxId).mapNotNull(pack::getMove).filter { move ->
            move.name.any(Char::isLetterOrDigit) &&
                (filter.type == null || move.type == filter.type) &&
                (filter.category == null || (move.categoryVerified && move.category == filter.category)) &&
                move.power >= filter.minPower
        }
        return if (filter.query.isBlank()) moves
        else FuzzyMatcher.rank(filter.query, moves, MoveInfo::id, MoveInfo::name)
    }

    private fun matchesFacets(entry: PokedexEntry, filter: SpeciesSearchFilter, pack: GameDataPack): Boolean {
        val species = entry.species
        if (!filter.types.all { it == species.type1 || it == species.type2 }) return false
        if (filter.resistsType != null && incoming(filter.resistsType, species, pack) >= 1.0) return false
        if (filter.immuneToType != null && incoming(filter.immuneToType, species, pack) > 0.0) return false
        if (!filter.hasStatFilter) return true
        // The Pokédex hides base stats it cannot verify, so they must not decide a filter either.
        return PokedexLogic.hasVerifiedBaseStats(entry.dexNum, pack) &&
            entry.baseStatTotal >= filter.minBst &&
            species.baseHP >= filter.minHp &&
            species.baseAtk >= filter.minAttack &&
            species.baseDef >= filter.minDefense &&
            species.baseSpA >= filter.minSpAtk &&
            species.baseSpD >= filter.minSpDef &&
            species.baseSpe >= filter.minSpeed
    }

    /** Typing only: which ability an individual has is not a property of the species. */
    private fun incoming(attack: PokemonType, species: SpeciesInfo, pack: GameDataPack): Double =
        pack.getEffectiveness(attack, species.type1) *
            (species.type2?.takeIf { it != species.type1 }?.let { pack.getEffectiveness(attack, it) } ?: 1.0)

    private fun score(entry: PokedexEntry, text: FuzzyMatcher.Text, number: DexNumberQuery?): Int? {
        val numberScore = number?.score(entry.dexNum)
        if (entry.spoilerMasked) return numberScore
        val nameScore = FuzzyMatcher.match(text, FuzzyMatcher.normalize(entry.species.name))?.score
        val typeScore = TYPE_NAME_SCORE.takeIf {
            text.compact.isNotEmpty() && listOfNotNull(entry.species.type1, entry.species.type2)
                .any { text.compact in it.displayName.lowercase() }
        }
        return listOfNotNull(numberScore, nameScore, typeScore).maxOrNull()
    }

    /** `#25` and `025` name one entry; a bare `25` also lists numbers that contain it. */
    private class DexNumberQuery(private val value: Int, private val digits: String, private val exactOnly: Boolean) {
        fun score(dexNum: Int): Int? = when {
            dexNum == value -> DEX_EXACT_SCORE
            !exactOnly && digits in dexNum.toString() -> DEX_PARTIAL_SCORE
            else -> null
        }

        companion object {
            private const val MAX_DIGITS = 6

            fun parse(query: String): DexNumberQuery? {
                val trimmed = query.trim()
                val digits = trimmed.removePrefix("#").trim()
                if (digits.length !in 1..MAX_DIGITS || !digits.all { it in '0'..'9' }) return null
                return DexNumberQuery(digits.toInt(), digits, trimmed.startsWith("#") || digits.startsWith("0"))
            }
        }
    }
}
