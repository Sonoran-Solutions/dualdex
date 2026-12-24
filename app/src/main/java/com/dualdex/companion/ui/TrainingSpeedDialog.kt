package com.dualdex.companion.ui

import android.app.AlertDialog
import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.resolveSpeciesByRomSpeciesId
import com.dualdex.training.EvPreset
import com.dualdex.training.SheetLine
import com.dualdex.training.SheetTone
import com.dualdex.training.TrainingSheetModel

/** Read-only "Training & Speed" sheet for one of the player's own party Pokémon. */
internal object TrainingSpeedDialog {

    /** Shows a snapshot of [mon]; it does not follow later polling updates. */
    fun open(owner: View, mon: ParsedPokemon, pack: GameDataPack, gameId: Int, itemName: (Int) -> String) {
        val context = owner.context
        val model = TrainingSheetModel(mon, pack, gameId, itemName)
        val name = mon.nickname.ifBlank { pack.resolveSpeciesByRomSpeciesId(mon.species).name }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(DualDexTheme.Spacing.section)
            setPadding(pad, context.dp(DualDexTheme.Spacing.compact), pad, context.dp(DualDexTheme.Spacing.compact))
        }
        model.sections.forEach { section ->
            addBanner(content, section.title)
            section.lines.forEach { content.addView(lineView(context, it)) }
        }
        if (model.canPlanSpread) addSpreadPlanner(content, model)

        DualDexComponents.showDialog(
            AlertDialog.Builder(context)
                .setTitle("Training & Speed: $name, Lv. ${mon.level}")
                .setView(ScrollView(context).apply { addView(content) })
                .setPositiveButton("Close", null),
            owner = owner
        )
    }

    private fun addSpreadPlanner(content: LinearLayout, model: TrainingSheetModel) {
        val context = content.context
        addBanner(content, "TARGET SPREAD")
        val result = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val buttons = mutableListOf<TextView>()
        EvPreset.entries.forEach { preset ->
            val button = DualDexComponents.secondaryButton(context, preset.title)
            button.contentDescription = "Plan ${preset.title} spread"
            button.setOnClickListener {
                buttons.forEach { it.isSelected = it === button }
                result.removeAllViews()
                result.addView(lineView(context, SheetLine(preset.title, SheetTone.GOOD)))
                model.spreadLines(preset).forEach { result.addView(lineView(context, it)) }
            }
            buttons += button
            content.addView(button, matchWidth().apply { topMargin = context.dp(DualDexTheme.Spacing.tight) })
        }
        content.addView(result, matchWidth())
    }

    private fun addBanner(content: LinearLayout, title: String) {
        val context = content.context
        content.addView(DualDexComponents.pixelSectionBanner(context, title), matchWidth().apply {
            topMargin = context.dp(DualDexTheme.Spacing.standard)
        })
    }

    private fun lineView(context: Context, line: SheetLine) = TextView(context).apply {
        text = line.text
        textSize = DualDexTheme.Type.meta
        setTextColor(
            when (line.tone) {
                SheetTone.NORMAL -> DualDexTheme.Color.textPrimary
                SheetTone.MUTED -> DualDexTheme.Color.textSecondary
                SheetTone.GOOD -> DualDexTheme.Color.success
                SheetTone.WARNING -> DualDexTheme.Color.warning
            }
        )
        setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
    }

    private fun matchWidth() =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
}
