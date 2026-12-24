package com.dualdex.chronicle

import com.dualdex.battle.StatusConditionDecoder
import com.dualdex.nuzlocke.EncounterOutcome
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.nuzlocke.monIdentityKey
import com.dualdex.pokemon.ParsedPokemon

enum class ChronicleRunStatus(val label: String) {
    IN_PROGRESS("In progress"),
    CHAMPION("Champion"),
    WIPED("Wiped")
}

data class RunMetadata(
    val title: String,
    /** First 8 hex digits of the ROM SHA-256; never a file name or path. */
    val romFingerprint: String?,
    val status: ChronicleRunStatus,
    val dupesClause: Boolean,
    val levelCap: Int?,
    val badgeCount: Int?
) {
    init {
        requireText("title", title)
        require(romFingerprint == null || FINGERPRINT.matches(romFingerprint)) { "romFingerprint must be 8 hex digits" }
        require(levelCap == null || levelCap in 1..100) { "levelCap must be in 1..100" }
        require(badgeCount == null || badgeCount in 0..MAX_BADGES) { "badgeCount must be in 0..$MAX_BADGES" }
    }

    companion object {
        const val MAX_BADGES = 99
        private val FINGERPRINT = Regex("[0-9a-f]{8}")
    }
}

data class ChronicleEncounter(
    val areaName: String,
    val species: String,
    val level: Int,
    val outcome: EncounterOutcome,
    val recordedAtMs: Long
) {
    init {
        requireText("areaName", areaName)
        requireText("species", species)
        require(level >= 0 && recordedAtMs >= 0L) { "level and recordedAtMs must be >= 0" }
    }
}

/** [maxHp] 0 means the game's HP could not be read. */
data class ChronicleSquadMember(
    val nickname: String,
    val species: String,
    val level: Int,
    val currentHp: Int,
    val maxHp: Int,
    val status: String
) {
    init {
        requireText("nickname", nickname)
        requireText("species", species)
        requireText("status", status)
        require(level >= 0 && maxHp >= 0 && currentHp in 0..maxHp) { "level or HP out of range" }
    }
}

/** [order] is the 1-based order of death. */
data class ChronicleFallen(
    val order: Int,
    val nickname: String,
    val species: String,
    val level: Int,
    val areaName: String,
    val fallenAtMs: Long
) {
    init {
        requireText("nickname", nickname)
        requireText("species", species)
        requireText("areaName", areaName)
        require(order >= 1 && level >= 0 && fallenAtMs >= 0L) { "order, level or fallenAtMs out of range" }
    }
}

/** Immutable, already sanitized run report; everything an exporter may print is in here. */
data class RunChronicleReport(
    val metadata: RunMetadata,
    val encounters: List<ChronicleEncounter>,
    val squad: List<ChronicleSquadMember>,
    val fallen: List<ChronicleFallen>,
    val battles: List<BattleChronicleSession>,
    val truncatedBattlesCount: Int
) {
    init {
        require(fallen.withIndex().all { (i, mon) -> mon.order == i + 1 }) { "fallen order must be 1..n" }
        require(battles.size <= MAX_BATTLES) { "at most $MAX_BATTLES battles" }
        require(battles.zipWithNext().all { (a, b) -> a.battleNumber < b.battleNumber }) { "battles must be in order" }
        require(truncatedBattlesCount >= 0) { "truncatedBattlesCount must be >= 0" }
    }

    val totalLosses: Int get() = fallen.size

    /** `false` if the party could not be read: an empty [squad] then does not mean "nobody is left". */
    val squadKnown: Boolean get() = squad.isNotEmpty() || metadata.status == ChronicleRunStatus.WIPED

    /** Share of the current squad plus the graveyard that is still alive; `null` with no data. */
    val survivalPercent: Int?
        get() = if (squadKnown) squad.size * 100 / (squad.size + fallen.size).coerceAtLeast(1) else null

    fun encounterCount(outcome: EncounterOutcome): Int = encounters.count { it.outcome == outcome }
}

/** Combines the persisted run, the live party and the battle log into a [RunChronicleReport]. */
object NuzlockeChronicleBuilder {
    private const val DEFAULT_TITLE = "Pokémon Nuzlocke"

    /**
     * @param party current party, or `null` when it cannot be read. Eggs, empty and invalid slots,
     *   fainted members and members already in the graveyard are not part of the surviving squad.
     * @param isChampion the player's own statement that the run is finished; no supported game
     *   exposes a verified "Hall of Fame entered" signal, so this is never guessed.
     */
    fun build(
        run: NuzlockeRunState,
        party: List<ParsedPokemon>? = null,
        profileTitle: String? = null,
        badgeCount: Int? = null,
        isChampion: Boolean = false,
        battleLog: BattleChronicleLog = BattleChronicleLog(),
        speciesName: (Int) -> String = { "#$it" }
    ): RunChronicleReport {
        val members = party.orEmpty().filter { monIdentityKey(it).isNotEmpty() }
        val survivors = members.filter { mon ->
            monIdentityKey(mon) !in run.fallen && (mon.maxHp <= 0 || mon.currentHp > 0)
        }
        return RunChronicleReport(
            metadata = RunMetadata(
                title = ChronicleTextSanitizer.profileTitle(profileTitle, DEFAULT_TITLE),
                romFingerprint = NuzlockeStore.canonicalSha256(run.romSha256)?.take(8),
                status = when {
                    isChampion -> ChronicleRunStatus.CHAMPION
                    members.isNotEmpty() && survivors.isEmpty() -> ChronicleRunStatus.WIPED
                    else -> ChronicleRunStatus.IN_PROGRESS
                },
                dupesClause = run.dupesClause,
                levelCap = run.levelCap?.takeIf { it in 1..100 },
                badgeCount = badgeCount?.takeIf { it in 0..RunMetadata.MAX_BADGES }
            ),
            encounters = run.encounters.values
                .sortedWith(compareBy({ it.recordedAtMs }, { it.areaKey }))
                .map {
                    ChronicleEncounter(
                        areaName = ChronicleTextSanitizer.singleLine(it.areaName, "Unknown Area"),
                        species = speciesText(it.speciesName, it.speciesId),
                        level = it.level.coerceAtLeast(0),
                        outcome = it.outcome,
                        recordedAtMs = it.recordedAtMs.coerceAtLeast(0L)
                    )
                },
            squad = survivors.map {
                val species = speciesText(speciesName(it.species), it.species)
                val maxHp = it.maxHp.coerceAtLeast(0)
                ChronicleSquadMember(
                    nickname = ChronicleTextSanitizer.singleLine(it.nickname, species),
                    species = species,
                    level = it.level.coerceAtLeast(0),
                    currentHp = it.currentHp.coerceIn(0, maxHp),
                    maxHp = maxHp,
                    status = StatusConditionDecoder.decode(it.statusCondition).displayName
                )
            },
            fallen = run.fallen.values
                .sortedWith(compareBy({ it.fallenAtMs }, { it.nickname }, { it.speciesId }, { it.level }, { it.areaName }))
                .mapIndexed { index, mon ->
                    val species = speciesText(mon.speciesName, mon.speciesId)
                    ChronicleFallen(
                        order = index + 1,
                        nickname = ChronicleTextSanitizer.singleLine(mon.nickname, species),
                        species = species,
                        level = mon.level.coerceAtLeast(0),
                        areaName = ChronicleTextSanitizer.singleLine(mon.areaName, "Unknown Area"),
                        fallenAtMs = mon.fallenAtMs.coerceAtLeast(0L)
                    )
                },
            battles = battleLog.battles.toList(),
            truncatedBattlesCount = battleLog.truncatedBattlesCount
        )
    }

    private fun speciesText(name: String, id: Int): String = ChronicleTextSanitizer.singleLine(name, "#$id")
}
