package com.dualdex.chronicle

import com.dualdex.chronicle.BattleChronicleEvent.BattleEnded
import com.dualdex.chronicle.BattleChronicleEvent.BattleStarted
import com.dualdex.chronicle.BattleChronicleEvent.DamageDelta
import com.dualdex.chronicle.BattleChronicleEvent.FaintEvent
import com.dualdex.chronicle.BattleChronicleEvent.FieldConditionChanged
import com.dualdex.chronicle.BattleChronicleEvent.StatStageChanged
import com.dualdex.chronicle.BattleChronicleEvent.StatusChanged
import com.dualdex.chronicle.BattleChronicleEvent.SwitchEvent
import com.dualdex.chronicle.ChronicleJsonWriter.obj
import com.dualdex.nuzlocke.EncounterOutcome
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ChronicleExportFormat(val label: String, val mimeType: String, val extension: String) {
    MARKDOWN("Markdown", "text/markdown", "md"),
    JSON("JSON", "application/json", "json")
}

/** Deterministic exporters: the same report always yields byte-identical output. */
object ChronicleExporter {
    const val SCHEMA_VERSION = 1

    const val TRUNCATION_NOTICE =
        "> **Export truncated:** the remaining lines were omitted to stay within the 512 KiB limit."

    private val TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC)

    fun export(report: RunChronicleReport, format: ChronicleExportFormat): String = when (format) {
        ChronicleExportFormat.MARKDOWN -> toMarkdown(report)
        ChronicleExportFormat.JSON -> toJson(report)
    }

    fun suggestedFileName(report: RunChronicleReport, format: ChronicleExportFormat): String {
        val slug = com.dualdex.emulator.RomIdentity.sanitizeTitle(report.metadata.title)
        val fingerprint = report.metadata.romFingerprint?.let { "-$it" }.orEmpty()
        return "dualdex-run-$slug$fingerprint.${format.extension}"
    }

    // ---- Markdown -----------------------------------------------------------------------------

    /** GitHub-Flavored Markdown, cut at a line boundary with [TRUNCATION_NOTICE] if it is too big. */
    fun toMarkdown(report: RunChronicleReport): String {
        val tail = "\n$TRUNCATION_NOTICE\n"
        val budget = MAX_EXPORT_BYTES - utf8Size(tail)
        val out = StringBuilder()
        var used = 0
        // Set once the text no longer fits together with the notice; the cut goes back to here.
        var cutAt = -1
        for (line in markdownLines(report)) {
            used += utf8Size(line) + 1
            if (cutAt < 0 && used > budget) cutAt = out.length
            if (used > MAX_EXPORT_BYTES) {
                out.setLength(cutAt)
                return out.append(tail).toString()
            }
            out.append(line).append('\n')
        }
        return out.toString()
    }

    private fun utf8Size(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    private fun markdownLines(report: RunChronicleReport): Sequence<String> = sequence {
        val meta = report.metadata
        yield("# ${esc(meta.title)} — Nuzlocke Chronicle")
        yield("")
        yield("## Run Summary")
        yield("")
        yield("- **Status:** ${meta.status.label}")
        yield("- **Dupes Clause:** ${if (meta.dupesClause) "On" else "Off"}")
        yield("- **Level cap:** ${meta.levelCap?.let { "Lv. $it" } ?: "None"}")
        yield("- **Badges:** ${meta.badgeCount ?: "Unknown"}")
        yield("- **Losses:** ${report.totalLosses}")
        yield("- **Survival:** ${survivalText(report)}")
        yield("- **ROM fingerprint:** ${meta.romFingerprint ?: "Unknown"}")
        yield("")

        yield(if (meta.status == ChronicleRunStatus.CHAMPION) "## Hall of Fame" else "## Active Squad")
        yield("")
        if (report.squad.isEmpty()) {
            yield(if (report.squadKnown) "_No surviving party members recorded._" else "_The current party could not be read._")
        } else {
            yield("| Nickname | Species | Level | HP | Status |")
            yield("| --- | --- | ---: | ---: | --- |")
            for (mon in report.squad) {
                val hp = if (mon.maxHp > 0) "${mon.currentHp}/${mon.maxHp}" else "Unknown"
                yield("| ${esc(mon.nickname)} | ${esc(mon.species)} | ${mon.level} | $hp | ${esc(mon.status)} |")
            }
        }
        yield("")

        yield("## Graveyard")
        yield("")
        if (report.fallen.isEmpty()) {
            yield("_No losses recorded._")
        } else {
            yield("| # | Nickname | Species | Level | Area | Fell at |")
            yield("| ---: | --- | --- | ---: | --- | --- |")
            for (mon in report.fallen) {
                yield(
                    "| ${mon.order} | ${esc(mon.nickname)} | ${esc(mon.species)} | ${mon.level} " +
                        "| ${esc(mon.areaName)} | ${timestamp(mon.fallenAtMs)} |"
                )
            }
        }
        yield("")

        yield("## Encounter Ledger")
        yield("")
        yield(OUTCOME_ORDER.joinToString(" · ") { "${it.label}: ${report.encounterCount(it)}" })
        yield("")
        if (report.encounters.isEmpty()) {
            yield("_No encounters recorded._")
        } else {
            yield("| # | Area | Species | Level | Outcome | Recorded at |")
            yield("| ---: | --- | --- | ---: | --- | --- |")
            report.encounters.forEachIndexed { index, encounter ->
                yield(
                    "| ${index + 1} | ${esc(encounter.areaName)} | ${esc(encounter.species)} | ${encounter.level} " +
                        "| ${encounter.outcome.label} | ${timestamp(encounter.recordedAtMs)} |"
                )
            }
        }
        yield("")

        yield("## Battle Chronicle")
        yield("")
        yield("- **Battles in this log:** ${report.battles.size}")
        yield("- **Older battles dropped:** ${report.truncatedBattlesCount}")
        yield("- Foe HP is shown as a percentage, as on the in-game bar.")
        for (battle in report.battles) {
            yield("")
            yieldAll(battleLines(battle))
        }
    }

    private fun battleLines(battle: BattleChronicleSession): Sequence<String> = sequence {
        val start = battle.start
        yield("### Battle ${battle.battleNumber}: ${start.kind.label}${start.areaName?.let { ", ${esc(it)}" }.orEmpty()}")
        yield("")
        yield("- **Started:** ${timestamp(battle.startedAtMs)}")
        yield("- **Outcome:** ${battle.outcome?.label ?: "In progress"}")
        yield("- **Turns:** ${battle.totalTurns ?: "Unknown"}")
        yield("- **Knockouts:** ${knockouts(battle)}")
        if (battle.truncatedEventsCount > 0) {
            yield("- **Older events dropped:** ${battle.truncatedEventsCount}")
        }
        yield("")
        for (event in battle.events) {
            yield("- ${event.turn?.let { "Turn $it: " }.orEmpty()}${describe(event)}")
        }
    }

    private fun knockouts(battle: BattleChronicleSession): String =
        battle.events.filterIsInstance<FaintEvent>()
            .joinToString(", ") { "${it.side.label} ${esc(it.species)} (Lv. ${it.level})" }
            .ifEmpty { "None recorded" }

    private fun describe(event: BattleChronicleEvent): String = when (event) {
        is BattleStarted -> {
            val field = listOfNotNull(
                event.weather?.takeIf { it != CONDITION_NONE }?.let { "weather ${esc(it)}" },
                event.terrain?.takeIf { it != CONDITION_NONE }?.let { "terrain ${esc(it)}" }
            )
            "Battle began: ${leads(event.playerLeads)} vs. ${leads(event.foeLeads)}" +
                if (field.isEmpty()) "" else " (${field.joinToString(", ")})"
        }
        is DamageDelta -> {
            val unit = if (event.side == ChronicleSide.FOE) "%" else "/${event.maxHp}"
            val sign = if (event.percentDelta > 0) "+" else ""
            "${subject(event.side, event.species)} HP ${event.hpBefore}$unit → ${event.hpAfter}$unit " +
                "($sign${event.percentDelta}%)${if (event.knockedOut) ", KO" else ""}"
        }
        is SwitchEvent -> "${event.side.label} switched ${battler(event.outgoing)} → ${battler(event.incoming)}"
        is StatusChanged ->
            "${subject(event.side, event.species)} status ${esc(event.previous)} → ${esc(event.current)}"
        is FieldConditionChanged ->
            "${event.condition.label} ${esc(event.previous ?: "Unknown")} → ${esc(event.current)}"
        is StatStageChanged ->
            "${subject(event.side, event.species)} ${event.stat.label} ${signed(event.oldStage)} → ${signed(event.newStage)}"
        is FaintEvent -> "${subject(event.side, event.species)} (Lv. ${event.level}) fainted"
        is BattleEnded -> "Battle ended: ${event.outcome.label}"
    }

    private fun subject(side: ChronicleSide, species: String) = "${side.label} ${esc(species)}"
    private fun battler(battler: ChronicleBattler) = "${esc(battler.species)} (Lv. ${battler.level})"
    private fun leads(leads: List<ChronicleBattler>) = leads.joinToString(" + ", transform = ::battler)
    private fun signed(stage: Int) = if (stage > 0) "+$stage" else stage.toString()
    private fun esc(text: String) = ChronicleTextSanitizer.escapeMarkdown(text)

    private fun survivalText(report: RunChronicleReport): String = report.survivalPercent
        ?.let { "$it% (${report.squad.size} alive in party, ${report.totalLosses} fallen)" } ?: "No data"

    private fun timestamp(ms: Long): String = if (ms <= 0L) "Unknown" else TIMESTAMP.format(Instant.ofEpochMilli(ms))

    private val OUTCOME_ORDER = listOf(
        EncounterOutcome.CAUGHT, EncounterOutcome.MISSED, EncounterOutcome.DUPES_SKIPPED,
        EncounterOutcome.PENDING, EncounterOutcome.MET
    )

    // ---- JSON schema v1 -----------------------------------------------------------------------

    /**
     * Compact schema v1 JSON. If the battles do not fit in [MAX_EXPORT_BYTES], the oldest are left
     * out and added to `truncatedBattles`, so the document always stays complete and valid.
     *
     * @throws ChronicleSizeException if the run itself does not fit even without battles.
     */
    fun toJson(report: RunChronicleReport): String {
        fun droppedCount(kept: Int) = report.truncatedBattlesCount + report.battles.size - kept
        // Everything except the battles and the digits of the counter, which depend on the cut.
        val shell = utf8Size(
            ChronicleJsonWriter.write(reportJson(report.copy(battles = emptyList(), truncatedBattlesCount = 0)))
        ) - 1
        var kept = 0
        var battleBytes = 0
        for (battle in report.battles.asReversed()) {
            val comma = if (kept > 0) 1 else 0
            val grown = battleBytes + comma + utf8Size(ChronicleJsonWriter.write(battleJson(battle)))
            if (shell + droppedCount(kept + 1).toString().length + grown > MAX_EXPORT_BYTES) break
            battleBytes = grown
            kept++
        }
        val fitted = report.copy(
            battles = report.battles.takeLast(kept),
            truncatedBattlesCount = droppedCount(kept)
        )
        return ChronicleJsonWriter.write(reportJson(fitted)).also(::encodeBounded)
    }

    private fun reportJson(report: RunChronicleReport) = obj(
        "schemaVersion" to SCHEMA_VERSION,
        "run" to report.metadata.let {
            obj(
                "title" to it.title,
                "romFingerprint" to it.romFingerprint,
                "status" to it.status.name,
                "dupesClause" to it.dupesClause,
                "levelCap" to it.levelCap,
                "badgeCount" to it.badgeCount
            )
        },
        "encounterSummary" to obj(*OUTCOME_ORDER.map { it.name to report.encounterCount(it) }.toTypedArray()),
        "encounters" to report.encounters.map {
            obj(
                "areaName" to it.areaName,
                "species" to it.species,
                "level" to it.level,
                "outcome" to it.outcome.name,
                "recordedAtMs" to it.recordedAtMs
            )
        },
        "squad" to report.squad.map {
            obj(
                "nickname" to it.nickname,
                "species" to it.species,
                "level" to it.level,
                "currentHp" to it.currentHp,
                "maxHp" to it.maxHp,
                "status" to it.status
            )
        },
        "graveyard" to report.fallen.map {
            obj(
                "order" to it.order,
                "nickname" to it.nickname,
                "species" to it.species,
                "level" to it.level,
                "areaName" to it.areaName,
                "fallenAtMs" to it.fallenAtMs
            )
        },
        "survival" to obj("totalLosses" to report.totalLosses, "survivalPercent" to report.survivalPercent),
        "truncatedBattles" to report.truncatedBattlesCount,
        "battles" to report.battles.map(::battleJson)
    )

    private fun battleJson(battle: BattleChronicleSession) = obj(
        "battleNumber" to battle.battleNumber,
        "startedAtMs" to battle.startedAtMs,
        "endedAtMs" to battle.endedAtMs,
        "truncatedEvents" to battle.truncatedEventsCount,
        "events" to battle.events.map(::eventJson)
    )

    private fun battlerJson(battler: ChronicleBattler) = obj("species" to battler.species, "level" to battler.level)

    private fun eventJson(event: BattleChronicleEvent): Map<String, Any?> = when (event) {
        is BattleStarted -> obj(
            "type" to "BattleStarted",
            "turn" to event.turn,
            "kind" to event.kind.name,
            "areaName" to event.areaName,
            "playerLeads" to event.playerLeads.map(::battlerJson),
            "foeLeads" to event.foeLeads.map(::battlerJson),
            "weather" to event.weather,
            "terrain" to event.terrain
        )
        is DamageDelta -> obj(
            "type" to "DamageDelta",
            "turn" to event.turn,
            "side" to event.side.name,
            "species" to event.species,
            "hpBefore" to event.hpBefore,
            "hpAfter" to event.hpAfter,
            "maxHp" to event.maxHp,
            "percentDelta" to event.percentDelta,
            "knockedOut" to event.knockedOut
        )
        is SwitchEvent -> obj(
            "type" to "SwitchEvent",
            "turn" to event.turn,
            "side" to event.side.name,
            "outgoing" to battlerJson(event.outgoing),
            "incoming" to battlerJson(event.incoming)
        )
        is StatusChanged -> obj(
            "type" to "StatusChanged",
            "turn" to event.turn,
            "side" to event.side.name,
            "species" to event.species,
            "previous" to event.previous,
            "current" to event.current
        )
        is FieldConditionChanged -> obj(
            "type" to "FieldConditionChanged",
            "turn" to event.turn,
            "condition" to event.condition.name,
            "previous" to event.previous,
            "current" to event.current
        )
        is StatStageChanged -> obj(
            "type" to "StatStageChanged",
            "turn" to event.turn,
            "side" to event.side.name,
            "species" to event.species,
            "stat" to event.stat.name,
            "oldStage" to event.oldStage,
            "newStage" to event.newStage
        )
        is FaintEvent -> obj(
            "type" to "FaintEvent",
            "turn" to event.turn,
            "side" to event.side.name,
            "species" to event.species,
            "level" to event.level
        )
        is BattleEnded -> obj(
            "type" to "BattleEnded",
            "outcome" to event.outcome.name,
            "totalTurns" to event.totalTurns
        )
    }
}

/**
 * Strictly parses a schema v1 chronicle: exact keys and types, known enum values, sanitized text,
 * in-range numbers, and derived totals that match the data they summarize.
 *
 * @throws ChronicleFormatException for anything else, including input over [MAX_EXPORT_BYTES].
 */
fun parseChronicleJson(text: String): RunChronicleReport {
    try {
        encodeBounded(text)
    } catch (e: ChronicleSizeException) {
        throw ChronicleFormatException(e.message.orEmpty(), e)
    }
    val document = ChronicleJsonReader(text).readDocument()
    return try {
        ChronicleSchemaV1.report(document)
    } catch (e: ChronicleFormatException) {
        throw e
    } catch (e: IllegalArgumentException) {
        // The model classes validate every range; report their refusal as a format error.
        throw ChronicleFormatException("Invalid chronicle: ${e.message}", e)
    }
}

/** One JSON object whose keys must be exactly those that are read. */
private class Fields(value: Any?, private val where: String) {
    private val map: Map<*, *> = value as? Map<*, *> ?: fail("expected an object")
    private val read = HashSet<String>()

    private fun raw(key: String): Any? {
        if (!map.containsKey(key)) fail("missing \"$key\"")
        read += key
        return map[key]
    }

    fun string(key: String): String = raw(key) as? String ?: fail("\"$key\" must be a string")
    fun stringOrNull(key: String): String? = if (raw(key) == null) null else string(key)
    fun boolean(key: String): Boolean = raw(key) as? Boolean ?: fail("\"$key\" must be a boolean")
    fun long(key: String): Long = raw(key) as? Long ?: fail("\"$key\" must be an integer")
    fun longOrNull(key: String): Long? = if (raw(key) == null) null else long(key)
    fun int(key: String): Int = long(key).let {
        if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else fail("\"$key\" is out of range")
    }
    fun intOrNull(key: String): Int? = if (raw(key) == null) null else int(key)
    fun child(key: String): Fields = Fields(raw(key), "$where.$key")
    fun <T> list(key: String, read: (Fields) -> T): List<T> =
        (raw(key) as? List<*> ?: fail("\"$key\" must be an array"))
            .mapIndexed { index, item -> Fields(item, "$where.$key[$index]").parse(read) }

    inline fun <reified E : Enum<E>> enum(key: String): E {
        val name = string(key)
        return enumValues<E>().firstOrNull { it.name == name } ?: fail("unknown value for \"$key\"")
    }

    /** Runs [body], then refuses keys it did not read. */
    fun <T> parse(body: (Fields) -> T): T = body(this).also {
        if (map.size != read.size) fail("unexpected key")
    }

    fun fail(reason: String): Nothing = throw ChronicleFormatException("Invalid chronicle at $where: $reason")
}

private object ChronicleSchemaV1 {
    fun report(document: Any?): RunChronicleReport = Fields(document, "$").parse { root ->
        if (root.int("schemaVersion") != ChronicleExporter.SCHEMA_VERSION) root.fail("unsupported schemaVersion")
        val report = RunChronicleReport(
            metadata = root.child("run").parse {
                RunMetadata(
                    title = it.string("title"),
                    romFingerprint = it.stringOrNull("romFingerprint"),
                    status = it.enum("status"),
                    dupesClause = it.boolean("dupesClause"),
                    levelCap = it.intOrNull("levelCap"),
                    badgeCount = it.intOrNull("badgeCount")
                )
            },
            encounters = root.list("encounters") {
                ChronicleEncounter(
                    it.string("areaName"), it.string("species"), it.int("level"), it.enum("outcome"), it.long("recordedAtMs")
                )
            },
            squad = root.list("squad") {
                ChronicleSquadMember(
                    it.string("nickname"), it.string("species"), it.int("level"),
                    it.int("currentHp"), it.int("maxHp"), it.string("status")
                )
            },
            fallen = root.list("graveyard") {
                ChronicleFallen(
                    it.int("order"), it.string("nickname"), it.string("species"), it.int("level"),
                    it.string("areaName"), it.long("fallenAtMs")
                )
            },
            battles = root.list("battles", ::battle),
            truncatedBattlesCount = root.int("truncatedBattles")
        )
        root.child("encounterSummary").parse { summary ->
            for (outcome in EncounterOutcome.values()) {
                if (summary.int(outcome.name) != report.encounterCount(outcome)) summary.fail("count mismatch")
            }
        }
        root.child("survival").parse {
            if (it.int("totalLosses") != report.totalLosses || it.intOrNull("survivalPercent") != report.survivalPercent) {
                it.fail("count mismatch")
            }
        }
        report
    }

    private fun battle(fields: Fields) = BattleChronicleSession(
        battleNumber = fields.int("battleNumber"),
        startedAtMs = fields.long("startedAtMs"),
        endedAtMs = fields.longOrNull("endedAtMs"),
        truncatedEventsCount = fields.int("truncatedEvents"),
        events = fields.list("events", ::event)
    )

    private fun battler(fields: Fields) = ChronicleBattler(fields.string("species"), fields.int("level"))

    private fun event(f: Fields): BattleChronicleEvent = when (f.string("type")) {
        "BattleStarted" -> BattleStarted(
            f.intOrNull("turn"), f.enum("kind"), f.stringOrNull("areaName"),
            f.list("playerLeads", ::battler), f.list("foeLeads", ::battler),
            f.stringOrNull("weather"), f.stringOrNull("terrain")
        )
        "DamageDelta" -> DamageDelta(
            f.intOrNull("turn"), f.enum("side"), f.string("species"), f.int("hpBefore"), f.int("hpAfter"),
            f.int("maxHp"), f.int("percentDelta"), f.boolean("knockedOut")
        )
        "SwitchEvent" -> SwitchEvent(
            f.intOrNull("turn"), f.enum("side"),
            f.child("outgoing").parse(::battler), f.child("incoming").parse(::battler)
        )
        "StatusChanged" -> StatusChanged(
            f.intOrNull("turn"), f.enum("side"), f.string("species"), f.string("previous"), f.string("current")
        )
        "FieldConditionChanged" -> FieldConditionChanged(
            f.intOrNull("turn"), f.enum("condition"), f.stringOrNull("previous"), f.string("current")
        )
        "StatStageChanged" -> StatStageChanged(
            f.intOrNull("turn"), f.enum("side"), f.string("species"), f.enum("stat"), f.int("oldStage"), f.int("newStage")
        )
        "FaintEvent" -> FaintEvent(f.intOrNull("turn"), f.enum("side"), f.string("species"), f.int("level"))
        "BattleEnded" -> BattleEnded(f.enum("outcome"), f.intOrNull("totalTurns"))
        else -> f.fail("unknown event type")
    }
}
