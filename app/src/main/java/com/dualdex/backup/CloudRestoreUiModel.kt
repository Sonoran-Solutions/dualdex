package com.dualdex.backup

import com.dualdex.backup.CloudRestorePlan.Classification
import java.text.DateFormat
import java.util.Date

/** Everything the Settings "Android Backup" card shows, as plain text and flags. */
data class CloudRestoreUiModel(
    val statusLine: String,
    /** Null when nothing is staged, so the card stays a single status line. */
    val stagedLine: String?,
    val pendingNew: Int,
    /** Exactly what a confirmed replace may touch. */
    val conflicts: Set<CloudRestorePlan.UnitKey>,
    val canImport: Boolean,
    val canReplace: Boolean,
    val canDiscard: Boolean,
    val replaceMessage: String,
    val discardMessage: String
) {
    val pendingCount: Int get() = pendingNew + conflicts.size

    companion object {
        private const val MAX_NAMES = 5
        private const val MAX_NAME_CHARS = 40

        fun build(
            plan: CloudRestorePlan,
            lastBackup: CloudBackupStatus.Record?,
            lastRestore: CloudBackupStatus.Record?,
            readOnly: Boolean,
            formatTime: (Long) -> String = {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))
            }
        ): CloudRestoreUiModel {
            fun units(classification: Classification) =
                plan.items.filter { it.classification == classification }.distinctBy { it.unit }
            val new = units(Classification.SAFE_TO_IMPORT_NEW)
            val conflicts = units(Classification.CONFLICT_LOCAL_EXISTS)
            val unusable = units(Classification.REJECTED_INVALID).size + plan.unusableFiles + if (plan.rejection != null) 1 else 0
            val staged = new.isNotEmpty() || conflicts.isNotEmpty() || unusable > 0

            fun line(label: String, record: CloudBackupStatus.Record) = "$label (${formatTime(record.atMs)}): ${record.event.summary}"
            val status = listOfNotNull(
                lastBackup?.let { line("Last backup", it) } ?: "No Android backup recorded yet",
                // The staged line below already says it, and more precisely.
                lastRestore?.takeIf { !staged }?.let { line("Last restore", it) }
            ).joinToString("\n")

            val stagedLine = listOfNotNull(
                "${items(new.size)} ready to import".takeIf { new.isNotEmpty() },
                "${items(conflicts.size)} waiting because this device already has a save".takeIf { conflicts.isNotEmpty() },
                "$unusable damaged or unsupported (kept until discarded)".takeIf { unusable > 0 },
                "changes are disabled because this data belongs to a newer DualDex version".takeIf { readOnly }
            ).joinToString("\n", prefix = "Restored data:\n") { "• $it" }

            return CloudRestoreUiModel(
                statusLine = status,
                stagedLine = stagedLine.takeIf { staged },
                pendingNew = new.size,
                conflicts = conflicts.mapTo(linkedSetOf()) { it.unit },
                canImport = new.isNotEmpty() && !readOnly,
                canReplace = conflicts.isNotEmpty() && !readOnly,
                canDiscard = staged && !readOnly,
                replaceMessage = "The restored copy replaces the save on this device for:\n" + names(conflicts) +
                    "\n\nEach replaced save is kept next to the new one as a .bak file, in place of any older .bak. " +
                    "Local save states stay; a restored state for the same slot is dropped.",
                discardMessage = "Restored data that was not imported is deleted from this device" +
                    (if (new.isEmpty()) "" else ", including ${items(new.size)} with no other save here") +
                    ". Saves already on this device are not changed."
            )
        }

        fun resultMessage(outcome: CloudBackupRestoreCoordinator.Outcome): String = listOfNotNull(
            "${items(outcome.imported)} imported".takeIf { outcome.imported > 0 },
            "close the running game to import its save".takeIf { outcome.deferred > 0 },
            "${outcome.failed} failed and kept for another try".takeIf { outcome.failed > 0 }
        ).joinToString("; ").ifEmpty { "Nothing was imported" }.replaceFirstChar { it.uppercase() }

        private fun items(count: Int) = if (count == 1) "1 restored item" else "$count restored items"

        private fun names(items: List<CloudRestorePlan.Item>): String {
            val lines = items.take(MAX_NAMES).map { item ->
                // The title comes from the restored file: keep it to one short, printable line.
                val title = item.displayName.orEmpty().filter { it.isLetterOrDigit() || it in " .,:;!?&'()+-_[]" }
                    .trim().take(MAX_NAME_CHARS).ifEmpty { "Game ${item.romSha256.take(8)}" }
                "• $title" + if (item.kind == CloudRestorePlan.Kind.NUZLOCKE) " (Nuzlocke run)" else ""
            }
            return (lines + listOfNotNull("• and ${items.size - MAX_NAMES} more".takeIf { items.size > MAX_NAMES })).joinToString("\n")
        }
    }
}
