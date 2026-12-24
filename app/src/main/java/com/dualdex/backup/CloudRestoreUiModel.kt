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
    /** Exactly what a confirmed replace may touch, bound to the copies described in [replaceMessage]. */
    val conflicts: Set<CloudRestorePlan.ReviewedUnit>,
    /** Binds a confirmed discard to what [discardMessage] described. */
    val discardToken: String,
    val canImport: Boolean,
    val canReplace: Boolean,
    val canDiscard: Boolean,
    val replaceMessage: String,
    val discardMessage: String
) {
    val pendingCount: Int get() = pendingNew + conflicts.size

    companion object {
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
            val blocked = units(Classification.BLOCKED_SLOTS_IN_USE)
            val unusable = units(Classification.REJECTED_INVALID).size + plan.unusableFiles + if (plan.rejection != null) 1 else 0
            val staged = new.isNotEmpty() || conflicts.isNotEmpty() || blocked.isNotEmpty() || unusable > 0

            fun line(label: String, record: CloudBackupStatus.Record) = "$label (${formatTime(record.atMs)}): ${record.event.summary}"
            val status = listOfNotNull(
                lastBackup?.let { line("Last backup", it) } ?: "No Android backup recorded yet",
                // The staged line below already says it, and more precisely.
                lastRestore?.takeIf { !staged }?.let { line("Last restore", it) }
            ).joinToString("\n")

            val stagedLine = listOfNotNull(
                "${items(new.size)} ready to import${origins(new)}".takeIf { new.isNotEmpty() },
                "${items(conflicts.size)} waiting because this device already has a save${origins(conflicts)}".takeIf { conflicts.isNotEmpty() },
                "${items(blocked.size)} with only save states, whose slots are in use on this device${origins(blocked)} (kept until discarded)"
                    .takeIf { blocked.isNotEmpty() },
                "$unusable damaged or unsupported (kept until discarded)".takeIf { unusable > 0 },
                "changes are disabled because this data belongs to a newer DualDex version".takeIf { readOnly }
            ).joinToString("\n", prefix = "Restored data:\n") { "• $it" }

            return CloudRestoreUiModel(
                statusLine = status,
                stagedLine = stagedLine.takeIf { staged },
                pendingNew = new.size,
                conflicts = conflicts.mapTo(linkedSetOf()) { it.reviewed },
                discardToken = plan.discardToken,
                canImport = new.isNotEmpty() && !readOnly,
                canReplace = conflicts.isNotEmpty() && !readOnly,
                canDiscard = staged && !readOnly,
                replaceMessage = "The restored copy replaces the save on this device for:\n" + names(plan, conflicts) +
                    "\n\nEach replaced save is kept next to the new one as a .bak file, in place of any older .bak. " +
                    "Local save states stay; a restored state for the same slot is dropped.",
                discardMessage = "Restored data that was not imported is deleted from this device" +
                    (if (new.isEmpty()) "" else ", including ${items(new.size)} with no other save here") + "." +
                    names(plan, new + conflicts + blocked).let { if (it.isEmpty()) "" else "\n\n$it" } +
                    (if (unusable > 0) "\n• $unusable damaged or unsupported" else "") +
                    "\n\nSaves already on this device are not changed."
            )
        }

        const val STALE_REVIEW_MESSAGE = "Saves or restored data changed since you reviewed them. Nothing was changed; review and try again."

        fun resultMessage(outcome: CloudBackupRestoreCoordinator.Outcome): String = if (outcome.staleReview) STALE_REVIEW_MESSAGE else listOfNotNull(
            "${items(outcome.imported)} imported".takeIf { outcome.imported > 0 },
            "close the running game to import its save".takeIf { outcome.deferred > 0 },
            "${outcome.failed} failed and kept for another try".takeIf { outcome.failed > 0 }
        ).joinToString("; ").ifEmpty { "Nothing was imported" }.replaceFirstChar { it.uppercase() }

        private fun items(count: Int) = if (count == 1) "1 restored item" else "$count restored items"

        private fun origin(item: CloudRestorePlan.Item) = when (item.source) {
            CloudRestorePlan.Source.CLOUD_SNAPSHOT -> "cloud backup"
            CloudRestorePlan.Source.DEVICE_TRANSFER -> "device transfer"
        }

        private fun origins(items: List<CloudRestorePlan.Item>) =
            items.map(::origin).distinct().joinToString(" and ", prefix = " (from ", postfix = ")")

        /** One line per item, never shortened: the user is authorizing something for each of them. */
        private fun names(plan: CloudRestorePlan, items: List<CloudRestorePlan.Item>): String {
            // A Nuzlocke run carries no title of its own; the same game's save record may.
            val titles = plan.items.mapNotNull { item -> item.displayName?.let { item.romSha256 to printable(it) } }
                .filter { it.second.isNotEmpty() }.toMap()
            val ambiguous = titles.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
            return items.joinToString("\n") { item ->
                val id = item.romSha256.take(8)
                val title = titles[item.romSha256]?.let { if (it in ambiguous) "$it [$id]" else it } ?: "Game $id"
                "• $title" + (if (item.kind == CloudRestorePlan.Kind.NUZLOCKE) " (Nuzlocke run)" else "") + ", from ${origin(item)}"
            }
        }

        /** The title comes from the restored file: keep it to one short, printable line. */
        private fun printable(title: String) = title.filter { it.isLetterOrDigit() || it in " .,:;!?&'()+-_[]" }
            .trim().take(MAX_NAME_CHARS)
    }
}
