package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.companion.CompanionTab

/** Secondary companion destinations, kept out of the five-item primary navigation. */
class MoreScreenView(
    context: Context,
    private val diagnosticsSession: () -> DiagnosticsSession,
    private val onTabSelected: (CompanionTab) -> Unit,
    onAchievementsSelected: () -> Unit,
    onNuzlockeSelected: () -> Unit
) : ScrollView(context) {
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.major)
        )
    }
    // Expands in place: More has no back stack of its own for a sub-screen.
    private var inspector: DiagnosticsInspectorView? = null
    private val diagnosticsRow = row(
        "Diagnostics", "Build, game, and capability details, plus a safe bug report", ::toggleDiagnostics
    )

    val isDiagnosticsExpanded: Boolean get() = inspector != null

    init {
        isVerticalScrollBarEnabled = true
        setBackgroundColor(DualDexTheme.Color.background)

        addView(content)

        content.addView(title("More"))
        content.addView(description("Utilities and secondary companion tools."), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.section) })

        content.addView(sectionTitle("Battle tools"))
        content.addView(row("Pokédex", "Live seen/caught progress and species stats", CompanionTab.POKEDEX))
        content.addView(row("Bag & Trainer", "Live Trainer Card badges, money, and 5-pocket Bag", CompanionTab.BAG))
        content.addView(row("Hint-First Guide", "Spoiler-safe area hints, next boss, and evolutions", CompanionTab.GUIDE))
        content.addView(row("Calculator", "Manual damage calculations", CompanionTab.CALC))
        content.addView(row("Nuzlocke", "Run rules, level caps, encounters, and graveyard", onNuzlockeSelected))
        content.addView(row("Type Matchups", "Manual strengths and weaknesses", CompanionTab.TYPES))
        content.addView(row("Champions Companion", "Team builder, Speed tiers, Team Preview and calculator; no ROM needed", CompanionTab.CHAMPIONS))

        content.addView(sectionTitle("Utilities").apply {
            setPadding(0, context.dp(DualDexTheme.Spacing.section), 0, context.dp(DualDexTheme.Spacing.compact))
        })
        content.addView(row("Saves", "Battery saves, states, and recovery", CompanionTab.SAVES))
        content.addView(row("Docs", "Game documentation", CompanionTab.DOCS))
        content.addView(row("Cheats", "Manage game-specific cheats", CompanionTab.CHEATS))
        content.addView(row("Achievements", "RetroAchievements progress, account, and Hardcore settings", onAchievementsSelected))
        content.addView(row("Settings", "Display, controls, and storage", CompanionTab.SETTINGS))
        content.addView(diagnosticsRow)
        describeDiagnosticsRow()
    }

    private fun toggleDiagnostics() {
        if (isDiagnosticsExpanded) {
            collapseDiagnostics()
            return
        }
        inspector = DiagnosticsInspectorView(context, diagnosticsSession).also { content.addView(it) }
        describeDiagnosticsRow()
        post {
            if (MotionPolicy.shouldAnimate(context)) smoothScrollTo(0, diagnosticsRow.top)
            else scrollTo(0, diagnosticsRow.top)
        }
    }

    fun collapseDiagnostics() {
        content.removeView(inspector ?: return)
        inspector = null
        describeDiagnosticsRow()
    }

    private fun describeDiagnosticsRow() {
        diagnosticsRow.contentDescription = "Diagnostics, ${if (isDiagnosticsExpanded) "expanded" else "collapsed"}"
    }

    private fun title(value: String) = TextView(context).apply {
        text = value
        setTextColor(DualDexTheme.Color.textPrimary)
        textSize = DualDexTheme.Type.screenTitle
        typeface = Typeface.DEFAULT_BOLD
        isAccessibilityHeading = true
    }

    private fun description(value: String) = TextView(context).apply {
        text = value
        setTextColor(DualDexTheme.Color.textSecondary)
        textSize = DualDexTheme.Type.body
        setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
    }

    private fun sectionTitle(value: String) = TextView(context).apply {
        text = value
        setTextColor(DualDexTheme.Color.textSecondary)
        textSize = DualDexTheme.Type.meta
        typeface = Typeface.DEFAULT_BOLD
        isAccessibilityHeading = true
        setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
    }

    private fun row(title: String, subtitle: String, tab: CompanionTab) =
        row(title, subtitle) { onTabSelected(tab) }

    private fun row(title: String, subtitle: String, action: () -> Unit): View =
        DualDexComponents.menuRow(context, title, subtitle, action).apply {
            // Let the subtitle wrap to a second line on narrow rails instead of losing its tail.
            ((getChildAt(0) as? ViewGroup)?.getChildAt(1) as? TextView)?.apply {
                setSingleLine(false)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.tight) }
        }
}
