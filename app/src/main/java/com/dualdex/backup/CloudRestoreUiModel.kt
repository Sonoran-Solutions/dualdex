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
    /** Binds a confirmed discard to what [discardMessage] described. Null when that could not be read completely. */
    val discardToken: String?,
    val canImport: Boolean,
    val canReplace: Boolean,
    val canDiscard: Boolean,
    /** Button, dialog title and dialog button for [conflicts]; they say "add" when no save is replaced. */
    val replaceLabel: String,
    val replaceTitle: String,
    val replaceAction: String,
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
            // A replace or import uses one staged copy per unit. Everything that describes what is
            // staged, and above all a discard, covers every copy.
            fun staged(classification: Classification) = plan.items.filter { it.classification == classification }
            fun units(items: List<CloudRestorePlan.Item>) = items.distinctBy { it.unit }
            val new = staged(Classification.SAFE_TO_IMPORT_NEW)
            val (conflicts, unreadable) = staged(Classification.CONFLICT_LOCAL_EXISTS).partition { !it.fingerprint.isNullOrBlank() }
            val (additions, replacements) = conflicts.partition { it.onlyAddsStates }
            val blocked = staged(Classification.BLOCKED_SLOTS_IN_USE)
            val reviewed = units(conflicts)
            val onlyAdds = reviewed.isNotEmpty() && reviewed.all { it.onlyAddsStates }
            val named = new + conflicts + unreadable + blocked
            val unusable = staged(Classification.REJECTED_INVALID).size + plan.unusableFiles + if (plan.rejection != null) 1 else 0
            val anyStaged = named.isNotEmpty() || unusable > 0
            val isReadable = !plan.discardToken.isNullOrBlank()

            fun line(label: String, record: CloudBackupStatus.Record) = "$label (${formatTime(record.atMs)}): ${record.event.summary}"
            val status = listOfNotNull(
                lastBackup?.let { line("Last backup", it) } ?: "No Android backup recorded yet",
                // The staged line below already says it, and more precisely.
                lastRestore?.takeIf { !anyStaged }?.let { line("Last restore", it) }
            ).joinToString("\n")

            val stagedLine = listOfNotNull(
                "${items(new.size)} ready to import${origins(new)}".takeIf { new.isNotEmpty() },
                "${items(replacements.size)} waiting because this device already has a save${origins(replacements)}"
                    .takeIf { replacements.isNotEmpty() },
                "${items(additions.size)} with only save states, which can be added next to the save on this device${origins(additions)}"
                    .takeIf { additions.isNotEmpty() },
                "${items(unreadable.size)} that cannot be compared with this device's save right now${origins(unreadable)}"
                    .takeIf { unreadable.isNotEmpty() },
                "${items(blocked.size)} with only save states, whose slots are in use on this device${origins(blocked)} (kept until discarded)"
                    .takeIf { blocked.isNotEmpty() },
                "$unusable damaged or unsupported (kept until discarded)".takeIf { unusable > 0 },
                "some files cannot be read, so nothing can be replaced or discarded right now".takeIf { anyStaged && !isReadable },
                "changes are disabled because this data belongs to a newer DualDex version".takeIf { readOnly }
            ).joinToString("\n", prefix = "Restored data:\n") { "• $it" }

            return CloudRestoreUiModel(
                statusLine = status,
                stagedLine = stagedLine.takeIf { anyStaged },
                pendingNew = units(new).size,
                conflicts = reviewed.mapTo(linkedSetOf()) { it.reviewed },
                discardToken = plan.discardToken,
                canImport = new.isNotEmpty() && !readOnly,
                canReplace = reviewed.isNotEmpty() && isReadable && !readOnly,
                canDiscard = anyStaged && isReadable && !readOnly,
                replaceLabel = if (onlyAdds) "Add Restored Save States" else "Replace Conflicting Saves",
                replaceTitle = if (onlyAdds) "Add save states?" else "Replace saves on this device?",
                replaceAction = if (onlyAdds) "Add" else "Replace",
                replaceMessage = replaceMessage(plan, reviewed),
                discardMessage = discardMessage(plan, named, new.size, unusable)
            )
        }

        private fun replaceMessage(plan: CloudRestorePlan, items: List<CloudRestorePlan.Item>): String {
            val (additions, replacements) = items.partition { it.onlyAddsStates }
            return listOfNotNull(
                ("The restored copy replaces the save on this device for:\n" + names(plan, replacements) +
                    "\n\nEach replaced save is kept next to the new one as a .bak file, in place of any older .bak. If the save " +
                    "here may be damaged and its .bak looks more complete, that .bak stays and the save is kept as a pre-import copy.")
                    .takeIf { replacements.isNotEmpty() },
                ("Add save states (keeps your current battery save unchanged) for:\n" + names(plan, additions) +
                    "\n\nAdded states can be loaded by hand and never resume by themselves.")
                    .takeIf { additions.isNotEmpty() },
                "Local save states stay; a restored state for the same slot is dropped."
            ).joinToString("\n\n")
        }

        /** Names every staged copy, also when one game has several: a discard deletes them all. */
        private fun discardMessage(plan: CloudRestorePlan, items: List<CloudRestorePlan.Item>, newCount: Int, unusable: Int): String {
            val count = when {
                items.isEmpty() -> "Restored data that was not imported is"
                items.size == 1 -> "1 restored item that was not imported is"
                else -> "${items.size} restored items that were not imported are"
            }
            return "$count deleted from this device" +
                (if (newCount == 0) "" else ", including ${items(newCount)} with no other save here") + "." +
                names(plan, items).let { if (it.isEmpty()) "" else "\n\n$it" } +
                (if (unusable > 0) "\n• $unusable damaged or unsupported" else "") +
                "\n\nSaves already on this device are not changed."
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
                val what = when {
                    item.kind == CloudRestorePlan.Kind.NUZLOCKE -> " (Nuzlocke run)"
                    item.onlyAddsStates -> " (save states)"
                    else -> ""
                }
                "• $title$what, from ${origin(item)}"
            }
        }

        /** The title comes from the restored file: keep it to one short, printable line. */
        private fun printable(title: String) = title.filter { it.isLetterOrDigit() || it in " .,:;!?&'()+-_[]" }
            .trim().take(MAX_NAME_CHARS)
    }
}
