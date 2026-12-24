package com.dualdex.nuzlocke

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Renders a run as Markdown that also reads well as plain text. */
object NuzlockeRunExport {
    fun toMarkdown(
        state: NuzlockeRunState,
        gameName: String,
        capStatus: LevelCapStatus,
        exportedAtMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { this.timeZone = timeZone }
        fun day(ms: Long) = if (ms > 0) date.format(Date(ms)) else "unknown date"

        val encounters = state.encounters.values.sortedBy { it.recordedAtMs }
        val caught = encounters.filter { it.outcome == EncounterOutcome.CAUGHT }
        val missed = encounters.filter { it.outcome == EncounterOutcome.MISSED }
        val fallen = state.fallen.values.sortedBy { it.fallenAtMs }

        return buildString {
            appendLine("# Nuzlocke Run: ${clean(gameName)}")
            appendLine()
            appendLine("- Exported: ${day(exportedAtMs)}")
            appendLine("- Rules: ${state.preset.label}")
            state.preset.rules.forEach { appendLine("  - $it") }
            appendLine("- Dupes Clause: ${if (state.dupesClause) "On" else "Off"}")
            appendLine("- Level cap: ${capLine(capStatus)}")
            appendLine("- Encounters: ${encounters.size} · Caught: ${caught.size} · " +
                "Missed: ${missed.size} · Deaths: ${fallen.size}")

            section("Encounters", encounters) {
                "${clean(it.areaName)}: ${clean(it.speciesName)} Lv${it.level} (${it.outcome.label}, ${day(it.recordedAtMs)})"
            }
            section("Catches", caught) { "${clean(it.speciesName)} Lv${it.level}, ${clean(it.areaName)}" }
            section("Misses", missed) { "${clean(it.speciesName)} Lv${it.level}, ${clean(it.areaName)}" }
            section("Graveyard", fallen) {
                val name = clean(it.nickname)
                val species = clean(it.speciesName)
                val who = if (name.equals(species, ignoreCase = true)) name else "$name ($species)"
                "$who Lv${it.level}, ${clean(it.areaName)}, ${day(it.fallenAtMs)}"
            }
        }
    }

    private fun capLine(status: LevelCapStatus): String {
        val cap = status.cap ?: return status.unavailableReason ?: "Off"
        val context = listOfNotNull(
            status.nextFight,
            status.table?.label,
            if (status.badges?.source == BadgeCountSource.MANUAL) "badges entered by hand" else null
        )
        return "Lv$cap" + if (context.isEmpty()) "" else context.joinToString(", ", " (", ")")
    }

    private fun <T> StringBuilder.section(title: String, rows: List<T>, line: (T) -> String) {
        appendLine()
        appendLine("## $title (${rows.size})")
        appendLine()
        if (rows.isEmpty()) appendLine("None") else rows.forEach { appendLine("- ${line(it)}") }
    }

    /** Names are player-entered: keep each on one line and stop it from acting as Markdown. */
    private fun clean(text: String): String =
        text.replace(Regex("\\s+"), " ").trim().replace(Regex("([\\\\`*_\\[\\]<>#|])"), "\\\\$1")
}
