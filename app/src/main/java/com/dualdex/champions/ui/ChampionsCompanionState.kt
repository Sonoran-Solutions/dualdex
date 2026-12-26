package com.dualdex.champions.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.dualdex.calculator.StatBlock
import com.dualdex.champions.BattleStat
import com.dualdex.champions.ChampionsSpSpread
import com.dualdex.companion.modern.CleanRoomPkBinaryParser
import com.dualdex.companion.modern.ModernConsoleCatalog
import com.dualdex.companion.modern.PkFormat
import com.dualdex.companion.modern.PkParseResult
import com.dualdex.companion.modern.PkPokemon
import com.dualdex.companion.modern.PokepasteParser
import com.dualdex.companion.modern.PokepasteSet
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One team member. [set] is what a Pokepaste says about it, so an import can be exported again
 * without losing anything; [megaForm] is the companion's own Mega Evolution toggle.
 */
data class ChampionsTeamSlot(val set: PokepasteSet, val megaForm: String? = null) {
    init {
        require(set.species.isNotBlank()) { "Species is required" }
        require(set.nature == null || BattleStat.natureOrNull(set.nature) != null) { "Unknown nature: ${set.nature}" }
        require(set.moves.size <= PokepasteParser.MAX_MOVES) { "At most ${PokepasteParser.MAX_MOVES} moves" }
        require(set.sps == null || set.evs == null) { "EVs and SPs cannot be combined" }
    }

    /** All zero until the user states Stat Points; EVs are never converted silently. */
    val spread: ChampionsSpSpread get() = set.sps ?: ChampionsSpSpread()
    val natureName: String get() = set.nature ?: NEUTRAL_NATURE

    /** SP edits turn a main-series set into a Champions set, which has no EVs, IVs or level. */
    fun withSpread(spread: ChampionsSpSpread): ChampionsTeamSlot =
        copy(set = set.copy(sps = spread, evs = null, ivs = null, level = null))

    /** Mega Evolution needs its stone, so turning it on also sets the item. */
    fun withMega(form: DexSpecies?): ChampionsTeamSlot =
        if (form == null) copy(megaForm = null) else copy(set = set.copy(item = form.item ?: set.item), megaForm = form.name)

    /** The opposite of [fromSet]: a paste has no other place for the Mega form than the species name. */
    fun toSet(): PokepasteSet = if (megaForm == null) set else set.copy(species = megaForm)

    companion object {
        const val NEUTRAL_NATURE = "Serious"

        /** A paste may name the Mega form as the species. */
        fun fromSet(set: PokepasteSet): ChampionsTeamSlot {
            val (species, megaForm) = ChampionsMegaNames.split(set.species)
            return ChampionsTeamSlot(set.copy(species = species), megaForm)
        }
    }
}

/** Always [SIZE] slots; null is an empty one. */
data class ChampionsTeam(val slots: List<ChampionsTeamSlot?> = List(SIZE) { null }) {
    init {
        require(slots.size == SIZE) { "A team has $SIZE slots, got ${slots.size}" }
    }

    val members: List<ChampionsTeamSlot> get() = slots.filterNotNull()

    fun with(index: Int, slot: ChampionsTeamSlot?): ChampionsTeam {
        require(index in 0 until SIZE) { "Slot must be in 0..${SIZE - 1}, got $index" }
        return ChampionsTeam(slots.mapIndexed { i, old -> if (i == index) slot else old })
    }

    companion object {
        const val SIZE = PokepasteParser.MAX_TEAM_SIZE
    }
}

sealed interface TeamImportResult {
    /** [notices] are things the user should know, not errors. */
    data class Imported(val team: ChampionsTeam, val notices: List<String>) : TeamImportResult
    data class Rejected(val problems: List<String>) : TeamImportResult
}

object ChampionsTeamTransfer {
    /** All or nothing: a paste with any error replaces nothing. */
    fun import(paste: String): TeamImportResult {
        val result = PokepasteParser.parse(paste)
        if (!result.isValid) return TeamImportResult.Rejected(result.errors.map { "Line ${it.line}: ${it.message}" })
        val slots = result.sets.map(ChampionsTeamSlot::fromSet)
        val notices = result.diagnostics.map { "Line ${it.line}: ${it.message}" } +
            slots.filter { it.set.evs != null }.map { "${it.set.species} has EVs, which Champions does not use. Set its Stat Points." }
        return TeamImportResult.Imported(ChampionsTeam(List(ChampionsTeam.SIZE) { slots.getOrNull(it) }), notices)
    }

    /** The paste, or null with nothing to export or with a name the format cannot carry. */
    fun export(team: ChampionsTeam): String? {
        val sets = team.members.map { it.toSet() }
        if (sets.isEmpty()) return null
        return try {
            PokepasteParser.export(sets)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** Raw text of the slot editor. Everything is checked together so that the user sees every problem at once. */
data class ChampionsSlotForm(
    val species: String,
    val item: String,
    val ability: String,
    val nature: String,
    val moves: List<String>,
    val sps: Map<BattleStat, String>
) {
    /** Points entered so far, counting unreadable fields as 0; may exceed the budget while typing. */
    val usedPoints: Int get() = BattleStat.values().sumOf { (sps[it].orEmpty().trim().toIntOrNull() ?: 0).coerceIn(0, 999) }

    fun problems(): List<String> = buildList {
        if (species.isBlank()) add("Species is required")
        if (BattleStat.natureOrNull(nature) == null) add("Unknown nature: $nature")
        val names = moves.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (names.distinct().size != names.size) add("The same move is listed twice")
        val unreadable = BattleStat.values().filter { stat -> sps[stat].orEmpty().isNotBlank() && points(stat) == null }
        unreadable.forEach { add("${it.label} SP must be a whole number") }
        if (unreadable.isEmpty()) addAll(ChampionsSpSpread.validate(block()))
    }

    /** The edited slot, or null when [problems] is not empty. Keeps what the form does not show. */
    fun applyTo(existing: ChampionsTeamSlot?): ChampionsTeamSlot? {
        if (problems().isNotEmpty()) return null
        val (name, namedMega) = ChampionsMegaNames.split(species.trim())
        val same = existing?.takeIf { it.set.species.equals(name, ignoreCase = true) }
        val set = (same?.set ?: PokepasteSet(species = name)).copy(
            species = name,
            item = item.trim().ifEmpty { null },
            ability = ability.trim().ifEmpty { null },
            nature = checkNotNull(BattleStat.natureOrNull(nature)).name,
            moves = moves.map { it.trim() }.filter { it.isNotEmpty() }
        )
        // Another item than before means another (or no) Mega Stone.
        val mega = namedMega ?: same?.megaForm?.takeIf { set.item == same.set.item }
        val slot = ChampionsTeamSlot(set, mega)
        val spread = ChampionsSpSpread(block())
        // Opening and saving the editor must not turn "not stated" into "stated as 0", nor drop EVs.
        return if (spread.total == 0 && slot.set.sps == null) slot else slot.withSpread(spread)
    }

    private fun points(stat: BattleStat): Int? = sps[stat].orEmpty().trim().ifEmpty { "0" }.toIntOrNull()
    private fun block(): StatBlock = BattleStat.block { points(it) ?: 0 }

    companion object {
        fun of(slot: ChampionsTeamSlot?) = ChampionsSlotForm(
            species = slot?.set?.species.orEmpty(),
            item = slot?.set?.item.orEmpty(),
            ability = slot?.set?.ability.orEmpty(),
            nature = slot?.natureName ?: ChampionsTeamSlot.NEUTRAL_NATURE,
            moves = List(PokepasteParser.MAX_MOVES) { slot?.set?.moves?.getOrNull(it).orEmpty() },
            sps = BattleStat.values().associateWith { stat -> slot?.let { stat.of(it.spread.points) }?.takeIf { it > 0 }?.toString().orEmpty() }
        )
    }
}

/** What the read-only `.pk6`-`.pk9` inspector shows. It never changes the team. */
data class PkInspection(val fileName: String, val lines: List<String>, val isError: Boolean, /** Shown with every reading. */ val disclaimer: String) {
    companion object {
        /** Larger than any accepted format, so that oversized files are still recognised as such. */
        private const val MAX_READ_BYTES = 1024

        /** The catalogue states per format that the offsets are unconfirmed; this is the same text. */
        private fun disclaimer(format: PkFormat?): String =
            ModernConsoleCatalog.games.filter { it.pkFormat != null }.let { games -> games.firstOrNull { it.pkFormat == format } ?: games.first() }
                .limitation.orEmpty()

        fun read(fileName: String, bytes: ByteArray): PkInspection {
            val format = PkFormat.fromFileName(fileName)
                ?: return PkInspection(fileName, listOf("Not a .pk6, .pk7, .pk8 or .pk9 file"), true, disclaimer(null))
            return when (val result = CleanRoomPkBinaryParser.parse(bytes, format)) {
                is PkParseResult.Failure -> PkInspection(fileName, listOf(result.message), true, disclaimer(format))
                is PkParseResult.Success -> PkInspection(fileName, describe(result.pokemon), false, disclaimer(format))
            }
        }

        /** Reads at most [MAX_READ_BYTES], whatever the size of the file. */
        fun read(fileName: String, input: InputStream): PkInspection {
            val buffer = ByteArray(MAX_READ_BYTES)
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            return read(fileName, buffer.copyOf(size))
        }

        fun unreadable(fileName: String) = PkInspection(fileName, listOf("The file could not be read"), true, disclaimer(null))

        private fun describe(pokemon: PkPokemon): List<String> = listOfNotNull(
            pokemon.nationalDexNumber?.let { "National Dex #$it" } ?: "Species index ${pokemon.speciesIndex} (Scarlet/Violet order)",
            pokemon.level?.let { "Level $it" } ?: "Level not stored in box files",
            "Nature ${pokemon.nature.name}" + if (pokemon.statNature != pokemon.nature) " (stats: ${pokemon.statNature.name})" else "",
            "Ability #${pokemon.abilityId}",
            if (pokemon.heldItemId == 0) "No held item" else "Held item #${pokemon.heldItemId}",
            "Moves " + pokemon.moveIds.joinToString { "#$it" },
            "EVs " + stats(pokemon.evs),
            "IVs " + stats(pokemon.ivs),
            pokemon.teraType?.let { "Tera Type ${it.displayName}" },
            "Egg".takeIf { pokemon.isEgg }
        )

        private fun stats(block: StatBlock) = BattleStat.values().joinToString(" / ") { "${it.of(block)} ${it.label}" }
    }
}

enum class ChampionsTab(val title: String) { TEAM("Team"), SPEED("Speed"), PREVIEW("Preview"), CALC("Calc") }

data class ChampionsCompanionState(
    val tab: ChampionsTab = ChampionsTab.TEAM,
    val mine: ChampionsTeam = ChampionsTeam(),
    val theirs: ChampionsTeam = ChampionsTeam(),
    val speed: SpeedConditions = SpeedConditions(),
    val calc: CalcSelection = CalcSelection(),
    /** Latest message about an import; cleared by the next one. */
    val notices: List<String> = emptyList(),
    val pkInspection: PkInspection? = null
) {
    fun team(side: ChampionsSideId): ChampionsTeam = if (side == ChampionsSideId.MINE) mine else theirs

    fun withTeam(side: ChampionsSideId, team: ChampionsTeam, notices: List<String> = emptyList()): ChampionsCompanionState =
        if (side == ChampionsSideId.MINE) copy(mine = team, notices = notices) else copy(theirs = team, notices = notices)
}

enum class ChampionsSideId(val label: String) { MINE("Your team"), THEIRS("Opponent") }

/**
 * Survives view rebuilds and display changes, like the rest of the companion session. Independent of any
 * loaded ROM. [scope] must live as long as the session.
 */
class ChampionsCompanionSession(private val scope: CoroutineScope) {
    val state = MutableStateFlow(ChampionsCompanionState())

    /** Shared by every view of the session so that its cache is, too. */
    @Volatile var dex: ChampionsDex? = null

    /** Opens the system file picker; set by the activity, which reports back through [state]. */
    @Volatile var requestPkFile: (() -> Unit)? = null

    private val pkLock = Any()
    private var pkRequest = 0L
    private var pkJob: Job? = null

    /** Shows the PK file at [uri]. Keeps nothing of [context] but its application. */
    fun inspectPk(context: Context, uri: Uri) {
        val app = context.applicationContext
        inspectPk({ DocumentFile.fromSingleUri(app, uri)?.name }, { app.contentResolver.openInputStream(uri) })
    }

    /** Both functions run in the background and may be slow or throw. The latest call wins, whichever finishes last. */
    internal fun inspectPk(fileName: () -> String?, open: () -> InputStream?): Job = synchronized(pkLock) {
        val request = ++pkRequest
        pkJob?.cancel()
        scope.launch(Dispatchers.IO) {
            var name = ""
            val inspection = try {
                name = fileName().orEmpty()
                ensureActive()
                open()?.use { PkInspection.read(name, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("DualDex", "Could not read the PK file: ${e.message}")
                null
            } ?: PkInspection.unreadable(name)
            // Cancelling does not interrupt a blocked read, so an overtaken one still gets here.
            synchronized(pkLock) {
                if (request == pkRequest) state.update { it.copy(pkInspection = inspection) }
            }
        }.also { pkJob = it }
    }
}
