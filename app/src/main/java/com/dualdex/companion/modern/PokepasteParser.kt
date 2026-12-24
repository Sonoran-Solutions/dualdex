package com.dualdex.companion.modern

import com.dualdex.calculator.StatBlock
import com.dualdex.champions.BattleStat
import com.dualdex.champions.ChampionsSpSpread
import com.dualdex.pokemon.PokemonType

enum class PokepasteGender(val symbol: String) { MALE("M"), FEMALE("F") }

/**
 * One Pokémon of a Showdown / Pokepaste team. Names are free text: this layer checks the
 * format, not whether a species, move or item exists in a particular game.
 *
 * Null means "not stated in the paste". [evs] and [sps] (Champions Stat Points) exclude each other.
 */
data class PokepasteSet(
    val species: String,
    val nickname: String? = null,
    val gender: PokepasteGender? = null,
    val item: String? = null,
    val ability: String? = null,
    val level: Int? = null,
    val shiny: Boolean = false,
    val teraType: PokemonType? = null,
    val evs: StatBlock? = null,
    val sps: ChampionsSpSpread? = null,
    val nature: String? = null,
    val ivs: StatBlock? = null,
    val moves: List<String> = emptyList()
)

data class PokepasteDiagnostic(
    val severity: Severity,
    /** 1-based line of the paste. */
    val line: Int,
    val message: String
) {
    enum class Severity { WARNING, ERROR }
}

/** A Pokémon with any error is left out of [sets], so everything in [sets] is safe to use. */
data class PokepasteResult(val sets: List<PokepasteSet>, val diagnostics: List<PokepasteDiagnostic>) {
    val errors: List<PokepasteDiagnostic> get() = diagnostics.filter { it.severity == PokepasteDiagnostic.Severity.ERROR }
    val isValid: Boolean get() = sets.isNotEmpty() && errors.isEmpty()
}

/** Clean-room parser and exporter for the public Showdown / Pokepaste team text format. */
object PokepasteParser {
    const val MAX_TEAM_SIZE = 6
    const val MAX_MOVES = 4
    const val MAX_INPUT_CHARS = 32 * 1024
    const val MAX_LINE_CHARS = 200
    const val DEFAULT_LEVEL = 100
    private const val MAX_EV_TOTAL = 510
    private const val CHAMPIONS_LEVEL = 50

    private val TEAM_HEADER = Regex("^===.*===$")
    private val GENDER_SUFFIX = Regex("^(.*\\S)\\s+\\(([MF])\\)$")
    private val NICKNAMED = Regex("^(.*\\S)\\s+\\(([^()]+)\\)$")
    private val NATURE_LINE = Regex("^(\\S+)\\s+Nature$", RegexOption.IGNORE_CASE)
    private val STAT_ENTRY = Regex("^(\\d{1,4})\\s+([A-Za-z]{2,3})$")

    /** Valid Showdown attributes this app has no use for. */
    private val IGNORED_ATTRIBUTES = setOf("happiness", "hidden power", "dynamax level", "gigantamax", "pokeball", "size")

    fun parse(text: String): PokepasteResult {
        if (text.length > MAX_INPUT_CHARS) {
            return failure("Paste is ${text.length} characters long; the maximum is $MAX_INPUT_CHARS")
        }
        val rawLines = text.removePrefix("\uFEFF").lines()
        // Before trimming and before headers are skipped, both of which would hide the problem.
        // Such input is not a text paste at all, so nothing of it is imported.
        rawLines.forEachIndexed { index, raw ->
            if (raw.length > MAX_LINE_CHARS) return failure("Line is longer than $MAX_LINE_CHARS characters", index + 1)
            if (raw.any { it.isISOControl() && it != '\t' }) return failure("Line contains control characters", index + 1)
        }
        val blocks = mutableListOf<MutableList<IndexedValue<String>>>()
        var startNew = true
        rawLines.map { it.replace('\u00A0', ' ').trim() }.withIndex().forEach { line ->
            if (line.value.isEmpty() || TEAM_HEADER.matches(line.value)) {
                startNew = true
            } else {
                if (startNew) blocks.add(mutableListOf())
                startNew = false
                blocks.last().add(line)
            }
        }
        if (blocks.isEmpty()) return failure("Paste contains no Pokémon")

        val diagnostics = mutableListOf<PokepasteDiagnostic>()
        if (blocks.size > MAX_TEAM_SIZE) {
            diagnostics += PokepasteDiagnostic(
                PokepasteDiagnostic.Severity.ERROR,
                blocks[MAX_TEAM_SIZE].first().index + 1,
                "Paste has ${blocks.size} Pokémon; only the first $MAX_TEAM_SIZE were read"
            )
        }
        val sets = blocks.take(MAX_TEAM_SIZE).mapNotNull { SetReader(it, diagnostics).read() }
        return PokepasteResult(sets, diagnostics)
    }

    private fun failure(message: String, line: Int = 1) =
        PokepasteResult(emptyList(), listOf(PokepasteDiagnostic(PokepasteDiagnostic.Severity.ERROR, line, message)))

    private class SetReader(
        private val lines: List<IndexedValue<String>>,
        private val diagnostics: MutableList<PokepasteDiagnostic>
    ) {
        private var line = 0
        private var failed = false
        /** Attribute to the line it was given on. */
        private val seen = mutableMapOf<String, Int>()
        private val moves = mutableListOf<String>()
        private var set = PokepasteSet(species = "")

        fun read(): PokepasteSet? {
            lines.forEachIndexed { position, (index, text) ->
                line = index + 1
                when {
                    '\t' in text -> error("Line contains control characters")
                    position == 0 -> readHeader(text)
                    text.startsWith("-") -> readMove(text.drop(1).trim())
                    else -> readAttribute(text)
                }
            }
            validateStatPoints()
            return if (failed) null else set.copy(moves = moves.toList())
        }

        /** Champions has neither IVs nor levels. Checked last, so the order of the lines does not matter. */
        private fun validateStatPoints() {
            if (set.sps == null) return
            if (set.ivs != null) error("IVs and SPs cannot be combined", seen.getValue("iv"))
            val level = set.level
            if (level != null && level != CHAMPIONS_LEVEL) error("A set with SPs is always Level $CHAMPIONS_LEVEL, got $level", seen.getValue("level"))
        }

        private fun error(message: String, at: Int = line) {
            failed = true
            diagnostics += PokepasteDiagnostic(PokepasteDiagnostic.Severity.ERROR, at, message)
        }

        private fun warn(message: String) {
            diagnostics += PokepasteDiagnostic(PokepasteDiagnostic.Severity.WARNING, line, message)
        }

        /** `Nickname (Species) (M) @ Item`, everything but the species optional. */
        private fun readHeader(text: String) {
            if (text.startsWith("-") || text.startsWith("@") || ATTRIBUTES.keys.any { text.startsWith("$it:", ignoreCase = true) }) {
                return error("Expected a Pokémon name, got \"$text\"")
            }
            val at = text.lastIndexOf(" @")
            // " @" must be followed by a space or the end; "Name @Item" is not the documented form.
            val hasItem = at >= 0 && (at + 2 == text.length || text[at + 2] == ' ')
            var name = if (hasItem) text.substring(0, at).trim() else text
            val item = if (hasItem) text.substring(at + 2).trim() else null
            if (item != null && item.isEmpty()) return error("Missing item name after @")

            val gendered = GENDER_SUFFIX.matchEntire(name)
            val gender = gendered?.let { match -> PokepasteGender.values().first { it.symbol == match.groupValues[2] } }
            if (gendered != null) name = gendered.groupValues[1]
            val nicknamed = NICKNAMED.matchEntire(name)
            val species = (nicknamed?.groupValues?.get(2) ?: name).trim()
            if (species.isEmpty() || species.any { it in "()" }) return error("Cannot read a species from \"$text\"")
            set = set.copy(
                species = species,
                nickname = nicknamed?.groupValues?.get(1)?.takeIf { it != species },
                gender = gender,
                item = item
            )
        }

        private fun readMove(name: String) {
            when {
                name.isEmpty() -> warn("Empty move slot ignored")
                moves.size == MAX_MOVES -> error("More than $MAX_MOVES moves")
                moves.any { it.equals(name, ignoreCase = true) } -> error("Duplicate move: $name")
                else -> moves += name
            }
        }

        private fun readAttribute(text: String) {
            NATURE_LINE.matchEntire(text)?.let { match ->
                if (!firstTime("Nature")) return
                val nature = BattleStat.natureOrNull(match.groupValues[1]) ?: return error("Unknown nature: ${match.groupValues[1]}")
                set = set.copy(nature = nature.name)
                return
            }
            val key = text.substringBefore(':').trim()
            val value = text.substringAfter(':', "").trim()
            val reader = ATTRIBUTES.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
            when {
                !text.contains(':') -> error("Unrecognised line: \"$text\"")
                // ignoreCase folds "ı" and "ſ" to ASCII letters but lowercase() does not, so firstTime() would lose track of them.
                key.any { it.code > 0x7F } -> error("Unknown attribute: $key")
                key.lowercase() in IGNORED_ATTRIBUTES -> warn("$key is not imported")
                reader == null -> error("Unknown attribute: $key")
                value.isEmpty() -> error("$key has no value")
                firstTime(key) -> reader(value)
            }
        }

        private fun firstTime(key: String): Boolean {
            // "SP:" and "SPs:" are the same attribute.
            val unique = seen.putIfAbsent(key.lowercase().removeSuffix("s"), line) == null
            if (!unique) error("$key is given twice")
            return unique
        }

        private val ATTRIBUTES: Map<String, (String) -> Unit>
            get() = mapOf(
                "Ability" to { value -> set = set.copy(ability = value) },
                "Level" to { value ->
                    val level = value.toIntOrNull()
                    if (level == null || level !in 1..100) error("Level must be in 1..100, got $value") else set = set.copy(level = level)
                },
                "Shiny" to { value ->
                    when (value.lowercase()) {
                        "yes" -> set = set.copy(shiny = true)
                        "no" -> Unit
                        else -> error("Shiny must be Yes or No, got $value")
                    }
                },
                "Tera Type" to { value ->
                    val type = PokemonType.fromString(value)
                    if (type == null) error("Unknown Tera Type: $value") else set = set.copy(teraType = type)
                },
                "EVs" to { value ->
                    val evs = readStats("EV", value, default = 0, max = 252)
                    when {
                        evs == null -> Unit
                        set.sps != null -> error("EVs and SPs cannot be combined")
                        BattleStat.total(evs) > MAX_EV_TOTAL -> error("EV total ${BattleStat.total(evs)} exceeds $MAX_EV_TOTAL")
                        else -> set = set.copy(evs = evs)
                    }
                },
                "SPs" to ::readSps,
                "SP" to ::readSps,
                "IVs" to { value -> readStats("IV", value, default = 31, max = 31)?.let { set = set.copy(ivs = it) } }
            )

        private fun readSps(value: String) {
            val points = readStats("SP", value, default = 0, max = ChampionsSpSpread.MAX_PER_STAT) ?: return
            val problems = ChampionsSpSpread.validate(points)
            when {
                set.evs != null -> error("EVs and SPs cannot be combined")
                problems.isNotEmpty() -> problems.forEach { error(it) }
                else -> set = set.copy(sps = ChampionsSpSpread(points))
            }
        }

        /** `252 Atk / 4 SpD / 252 Spe` */
        private fun readStats(what: String, value: String, default: Int, max: Int): StatBlock? {
            val given = mutableMapOf<BattleStat, Int>()
            for (entry in value.split('/').map { it.trim() }) {
                val match = STAT_ENTRY.matchEntire(entry)
                val stat = match?.let { BattleStat.fromLabel(it.groupValues[2]) }
                val amount = match?.groupValues?.get(1)?.toIntOrNull()
                when {
                    stat == null || amount == null -> error("Cannot read ${what}s from \"$entry\"")
                    amount > max -> error("${stat.label} $what $amount exceeds $max")
                    given.put(stat, amount) != null -> error("${stat.label} $what is given twice")
                    else -> continue
                }
                return null
            }
            return BattleStat.block { given[it] ?: default }
        }
    }

    /** Text that [parse] reads back to the same sets. */
    fun export(sets: List<PokepasteSet>): String {
        require(sets.size in 1..MAX_TEAM_SIZE) { "A team has 1..$MAX_TEAM_SIZE Pokémon, got ${sets.size}" }
        val text = sets.joinToString("\n\n", postfix = "\n", transform = ::exportSet)
        // Names are free text and could carry syntax of their own; never emit a paste that means something else.
        val reread = parse(text)
        require(reread.errors.isEmpty() && reread.sets == sets) {
            "This team cannot be written as a Pokepaste: ${reread.errors.firstOrNull()?.message ?: "a name contains reserved syntax"}"
        }
        return text
    }

    private fun exportSet(set: PokepasteSet): String = buildList {
        val name = if (set.nickname == null) set.species else "${set.nickname} (${set.species})"
        add(name + (set.gender?.let { " (${it.symbol})" } ?: "") + (set.item?.let { " @ $it" } ?: ""))
        set.ability?.let { add("Ability: $it") }
        set.level?.let { add("Level: $it") }
        if (set.shiny) add("Shiny: Yes")
        set.teraType?.let { add("Tera Type: ${it.displayName}") }
        set.evs?.let { add("EVs: ${exportStats(it, 0)}") }
        set.sps?.let { add("SPs: ${exportStats(it.points, 0)}") }
        set.nature?.let { add("$it Nature") }
        set.ivs?.let { add("IVs: ${exportStats(it, 31)}") }
        set.moves.forEach { add("- $it") }
    }.joinToString("\n")

    /** Leaves out default values, but always names at least one stat so the line stays readable. */
    private fun exportStats(block: StatBlock, default: Int): String =
        BattleStat.values().filter { it.of(block) != default }.ifEmpty { listOf(BattleStat.HP) }
            .joinToString(" / ") { "${it.of(block)} ${it.label}" }
}
