package com.dualdex.companion.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.dualdex.chronicle.ChronicleExportFormat
import com.dualdex.chronicle.ChronicleExportTransfer
import com.dualdex.chronicle.ChronicleExporter
import com.dualdex.chronicle.ChronicleRunStatus
import com.dualdex.chronicle.ChronicleSizeException
import com.dualdex.chronicle.RunChronicleReport
import com.dualdex.companion.CompanionViewModel
import com.dualdex.nuzlocke.EncounterOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Export Run Summary": a short preview plus copy and save actions for the active Nuzlocke run. */
internal object ChronicleExportDialog {

    /** Reads the run off the main thread, then shows the dialog if [owner] is still on screen. */
    fun open(owner: View, viewModel: CompanionViewModel) {
        CoroutineScope(Dispatchers.Main).launch {
            val source = withContext(Dispatchers.Default) {
                // Read badges for the report even if the active tab and rules did not need them.
                viewModel.refreshBagAndTrainerCardSync()
                viewModel.chronicleSource()
            }
            when {
                source == null -> toast(owner.context, "Turn on Nuzlocke tracking to export a run summary.")
                owner.isAttachedToWindow -> show(owner, viewModel, source)
            }
        }
    }

    private fun show(owner: View, viewModel: CompanionViewModel, source: CompanionViewModel.ChronicleSource) {
        val context = owner.context
        var champion = false
        var report = source.report(isChampion = false)

        val preview = TextView(context).apply {
            text = previewText(report)
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
        }
        val note = TextView(context).apply {
            text = "Battles are kept only while DualDex is running. Foe moves, items, abilities and unseen " +
                "team members are never included."
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, 0)
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(DualDexTheme.Spacing.section)
            setPadding(pad, pad, pad, pad)
            addView(preview)
            addView(note)
        }
        fun addAction(button: TextView) = content.addView(
            button,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = context.dp(DualDexTheme.Spacing.compact) }
        )

        lateinit var championButton: TextView
        championButton = DualDexComponents.secondaryButton(context, championLabel(champion)) {
            champion = !champion
            report = source.report(champion)
            championButton.text = championLabel(champion)
            preview.text = previewText(report)
        }
        addAction(championButton)
        addAction(DualDexComponents.primaryButton(context, "Copy Markdown") {
            render(context, report, ChronicleExportFormat.MARKDOWN) { copy(context, it) }
        })
        fun addSave(format: ChronicleExportFormat, label: String) =
            addAction(DualDexComponents.secondaryButton(context, label) {
                render(context, report, format) { text ->
                    val fileName = ChronicleExporter.suggestedFileName(report, format)
                    when (viewModel.chronicleExport.request(format, fileName, text)) {
                        ChronicleExportTransfer.RequestResult.LAUNCHED -> Unit
                        ChronicleExportTransfer.RequestResult.BUSY ->
                            toast(context, "Another export is still in progress. Finish or cancel it first.")
                        ChronicleExportTransfer.RequestResult.UNAVAILABLE ->
                            toast(context, "No file picker is available on this device.")
                    }
                }
            })
        addSave(ChronicleExportFormat.MARKDOWN, "Export Markdown (.md)")
        addSave(ChronicleExportFormat.JSON, "Export JSON (.json)")

        DualDexComponents.showDialog(
            AlertDialog.Builder(context)
                .setTitle("Export Run Summary")
                .setView(ScrollView(context).apply {
                    setBackgroundColor(DualDexTheme.Color.background)
                    addView(content)
                })
                .setNegativeButton("Close", null),
            owner = owner
        )
    }

    internal fun championLabel(champion: Boolean): String =
        if (champion) "Run marked as Champion (tap to undo)" else "Mark run as Champion"

    internal fun previewText(report: RunChronicleReport): String {
        val squad = if (report.metadata.status == ChronicleRunStatus.CHAMPION) "Hall of Fame" else "Surviving squad"
        val dropped = report.truncatedBattlesCount.takeIf { it > 0 }?.let { " ($it older dropped)" }.orEmpty()
        return listOf(
            report.metadata.title,
            "Status: ${report.metadata.status.label}",
            "Badges: ${report.metadata.badgeCount ?: "Unknown"}",
            "$squad: ${if (report.squadKnown) report.squad.size else "Unknown"}",
            "Graveyard: ${report.totalLosses}",
            "Encounters: ${report.encounters.size} (${report.encounterCount(EncounterOutcome.CAUGHT)} caught)",
            "Recorded battles: ${report.battles.size}$dropped"
        ).joinToString("\n")
    }

    private fun render(
        context: Context,
        report: RunChronicleReport,
        format: ChronicleExportFormat,
        onReady: (String) -> Unit
    ) {
        val text = try {
            ChronicleExporter.export(report, format)
        } catch (_: ChronicleSizeException) {
            toast(context, "This run is too large to export as ${format.label}.")
            return
        }
        onReady(text)
    }

    private fun copy(context: Context, text: String) {
        val clipboard = (context.applicationContext ?: context)
            .getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val copied = try {
            clipboard?.setPrimaryClip(ClipData.newPlainText("DualDex run summary", text))
            clipboard != null
        } catch (_: RuntimeException) {
            // The clipboard travels over Binder, which refuses very large payloads.
            false
        }
        toast(
            context,
            if (copied) "Run summary copied as Markdown." else "Too large to copy. Export the Markdown file instead."
        )
    }

    private fun toast(context: Context, message: String) =
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}
