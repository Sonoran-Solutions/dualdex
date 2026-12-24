package com.dualdex.companion.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.companion.CompanionViewModel
import com.dualdex.nuzlocke.AreaEncounter
import com.dualdex.nuzlocke.BadgeCountSource
import com.dualdex.nuzlocke.EncounterOutcome
import com.dualdex.nuzlocke.FallenMon
import com.dualdex.nuzlocke.GymCapTable
import com.dualdex.nuzlocke.LevelCapFlagKind
import com.dualdex.nuzlocke.LevelCapMode
import com.dualdex.nuzlocke.LevelCapStatus
import com.dualdex.nuzlocke.NuzlockeLevelCaps
import com.dualdex.nuzlocke.NuzlockePreset
import com.dualdex.nuzlocke.NuzlockeRunExport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Run rules, the current level cap, the per-area encounter log and the graveyard. */
class NuzlockeScreenView(
    context: Context,
    private val viewModel: CompanionViewModel,
    onBack: () -> Unit
) : ScrollView(context) {

    private val scopeController = AttachedScopeController()
    private val compact = context.dp(DualDexTheme.Spacing.compact)
    private val section = context.dp(DualDexTheme.Spacing.section)

    private val noticeText = text(color = DualDexTheme.Color.textSecondary)
    private val runContent = column()

    private val enabledControl = DualDexComponents.segmentedControl(context, listOf("Off", "On")) {
        viewModel.setNuzlockeEnabled(it == 1)
    }
    private val presetControl = DualDexComponents.segmentedControl(context, NuzlockePreset.values().map { it.label }) {
        viewModel.applyNuzlockePreset(NuzlockePreset.values()[it])
    }
    private val rulesText = text(color = DualDexTheme.Color.textSecondary)

    private val capModeControl = DualDexComponents.segmentedControl(context, LevelCapMode.values().map { it.label }) {
        viewModel.setNuzlockeLevelCapMode(LevelCapMode.values()[it])
    }
    private val capBanner = text(size = DualDexTheme.Type.sectionTitle).apply {
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val capDetail = text(color = DualDexTheme.Color.textSecondary)
    private val capWarnings = text(color = DualDexTheme.Color.warning)
    private val capStepper = stepper("level cap") { delta ->
        viewModel.nuzlockeState.value?.let { viewModel.setNuzlockeLevelCap(((it.levelCap ?: 0) + delta).coerceIn(1, 100)) }
    }
    private val badgeStepper = stepper("badges") { delta ->
        viewModel.nuzlockeState.value?.let {
            // The first press reveals 0 badges instead of skipping past it.
            viewModel.setNuzlockeManualBadges(it.manualBadges?.plus(delta)?.coerceIn(0, GymCapTable.BADGES) ?: 0)
        }
    }
    private val tableButton = DualDexComponents.secondaryButton(context, "") { selectNextTable() }

    private val encounterTitle = DualDexComponents.sectionTitle(context, "Route Encounter Log")
    private val encounterList = column()
    private val graveyardTitle = DualDexComponents.sectionTitle(context, "Graveyard")
    private val graveyardList = column()
    private val exportFeedback = text(color = DualDexTheme.Color.accent).apply { visibility = View.GONE }

    private var shownEncounters: Map<String, AreaEncounter>? = null
    private var shownFallen: Map<String, FallenMon>? = null

    private class Stepper(val root: LinearLayout, val value: TextView)

    init {
        isVerticalScrollBarEnabled = true
        setBackgroundColor(DualDexTheme.Color.background)
        val content = column().apply { setPadding(section, section, section, context.dp(DualDexTheme.Spacing.major)) }
        addView(content)

        content.addView(DualDexComponents.ghostControl(context, "‹ More", onBack))
        content.addView(DualDexComponents.screenTitle(context, "Nuzlocke"))
        content.addView(noticeText)
        content.addView(runContent)

        runContent.addView(card("Run") {
            addView(enabledControl, spaced())
            addView(presetControl, spaced())
            addView(rulesText, spaced())
        })
        runContent.addView(card("Level cap") {
            addView(capModeControl, spaced())
            addView(capBanner, spaced())
            addView(capDetail)
            addView(capWarnings)
            addView(capStepper.root)
            addView(badgeStepper.root)
            addView(tableButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)
            ).apply { topMargin = compact })
        })
        runContent.addView(card(null) {
            addView(encounterTitle)
            addView(encounterList, spaced())
        })
        runContent.addView(card(null) {
            addView(graveyardTitle)
            addView(graveyardList, spaced())
        })
        runContent.addView(DualDexComponents.secondaryButton(context, "Export Run Log") { exportRun() }, spaced())
        runContent.addView(exportFeedback)
        refreshUI()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scopeController.onAttach { scope: CoroutineScope ->
            scope.launch {
                merge(
                    viewModel.nuzlockeState, viewModel.nuzlockePersistenceError, viewModel.playerParty,
                    viewModel.observedBadges, viewModel.activeProfile, viewModel.challengeSettings
                ).collectLatest { refreshUI() }
            }
        }
    }

    override fun onDetachedFromWindow() {
        scopeController.onDetach()
        exportFeedback.visibility = View.GONE
        super.onDetachedFromWindow()
    }

    fun refreshUI() {
        val state = viewModel.nuzlockeState.value
        val error = viewModel.nuzlockePersistenceError.value
        noticeText.text = when {
            state == null -> "Load a game to start or continue a run."
            error != null -> "This run could not be saved: $error"
            !viewModel.runtimeRomTrust.value.mayReadLiveMemory ->
                "Live tracking isn't verified for this game. Encounters and deaths won't be recorded."
            else -> ""
        }
        noticeText.setTextColor(if (error != null) DualDexTheme.Color.danger else DualDexTheme.Color.textSecondary)
        noticeText.visibility = if (noticeText.text.isEmpty()) View.GONE else View.VISIBLE
        runContent.visibility = if (state == null) View.GONE else View.VISIBLE
        if (state == null) return

        enabledControl.setSelectedIndex(if (state.enabled) 1 else 0)
        presetControl.setSelectedIndex(state.preset.ordinal)
        rulesText.text = state.preset.rules.joinToString("\n") { "• $it" }

        bindLevelCap(viewModel.nuzlockeLevelCapStatus())

        if (state.encounters != shownEncounters) {
            shownEncounters = state.encounters
            val encounters = state.encounters.values
            encounterTitle.text = "Route Encounter Log (${encounters.size})"
            bindRows(encounterList, encounters.sortedByDescending { it.recordedAtMs }, "No encounters yet") {
                Triple(it.areaName, "${it.speciesName} Lv${it.level} · ${it.outcome.label}", outcomeColor(it.outcome))
            }
        }
        if (state.fallen != shownFallen) {
            shownFallen = state.fallen
            val fallen = state.fallen.values
            graveyardTitle.text = "Graveyard (${fallen.size})"
            bindRows(graveyardList, fallen.sortedByDescending { it.fallenAtMs }, "No deaths yet") {
                val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it.fallenAtMs))
                Triple("${it.nickname} (${it.speciesName}) Lv${it.level}", "${it.areaName} · $date", DualDexTheme.Color.textSecondary)
            }
        }
    }

    private fun bindLevelCap(status: LevelCapStatus) {
        capModeControl.setSelectedIndex(status.mode.ordinal)
        val cap = status.cap
        setTextIfChanged(capBanner, when {
            cap != null && status.nextFight != null -> "${status.nextFight} cap: Lv$cap"
            cap != null -> "Cap: Lv$cap"
            else -> status.unavailableReason ?: "No level cap"
        })
        capBanner.setTextColor(
            if (status.overCap.isNotEmpty()) DualDexTheme.Color.danger else DualDexTheme.Color.textPrimary
        )

        val badges = status.badges
        capDetail.text = listOfNotNull(
            badges?.let {
                "${it.count} of ${GymCapTable.BADGES} badges, " +
                    if (it.source == BadgeCountSource.LIVE) "read from the game" else "entered by you"
            },
            status.note
        ).joinToString("\n")
        capDetail.visibility = if (capDetail.text.isEmpty()) View.GONE else View.VISIBLE

        capWarnings.text = status.flags.joinToString("\n") { "${it.name} Lv${it.level}: ${it.kind.label}" }
        capWarnings.visibility = if (status.flags.isEmpty()) View.GONE else View.VISIBLE
        capWarnings.setTextColor(
            if (status.flags.any { it.kind == LevelCapFlagKind.OVER }) DualDexTheme.Color.danger
            else DualDexTheme.Color.warning
        )

        capStepper.root.visibility = if (status.mode == LevelCapMode.CUSTOM) View.VISIBLE else View.GONE
        capStepper.value.text = "Cap Lv${cap ?: "?"}"

        val gym = status.mode == LevelCapMode.PROFILE_GYM_PROGRESSION && status.table != null
        badgeStepper.root.visibility =
            if (gym && badges?.source != BadgeCountSource.LIVE) View.VISIBLE else View.GONE
        badgeStepper.value.text = "Badges: ${badges?.count ?: "?"}"
        tableButton.visibility = if (gym && tables().size > 1) View.VISIBLE else View.GONE
        tableButton.text = "Difficulty: ${status.table?.label}"
    }

    private fun tables() = NuzlockeLevelCaps.tablesFor(viewModel.activeProfile.value.id)

    private fun selectNextTable() {
        val tables = tables()
        val current = tables.indexOfFirst { it.id == viewModel.nuzlockeLevelCapStatus().table?.id }
        if (current >= 0) viewModel.setNuzlockeCapTable(tables[(current + 1) % tables.size].id)
    }

    private fun exportRun() {
        val state = viewModel.nuzlockeState.value ?: return
        val log = NuzlockeRunExport.toMarkdown(
            state = state,
            gameName = viewModel.activeProfile.value.name,
            capStatus = viewModel.nuzlockeLevelCapStatus(),
            exportedAtMs = System.currentTimeMillis()
        )
        val clipboard = (context.applicationContext ?: context)
            .getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val copied = clipboard != null && runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText("Nuzlocke run log", log))
        }.isSuccess
        exportFeedback.text = if (copied) "Run log copied to clipboard" else "Could not copy to clipboard"
        exportFeedback.visibility = View.VISIBLE
        exportFeedback.announceForAccessibility(exportFeedback.text)
    }

    private fun <T> bindRows(
        list: LinearLayout,
        rows: List<T>,
        empty: String,
        describe: (T) -> Triple<String, String, Int>
    ) {
        list.removeAllViews()
        if (rows.isEmpty()) list.addView(text(color = DualDexTheme.Color.textSecondary).apply { text = empty })
        rows.forEach { row ->
            val (title, detail, color) = describe(row)
            list.addView(text().apply { text = title; setPadding(0, compact, 0, 0) })
            list.addView(text(size = DualDexTheme.Type.meta, color = color).apply { text = detail })
        }
    }

    private fun outcomeColor(outcome: EncounterOutcome): Int = when (outcome) {
        EncounterOutcome.CAUGHT -> DualDexTheme.Color.success
        EncounterOutcome.MISSED -> DualDexTheme.Color.danger
        EncounterOutcome.PENDING -> DualDexTheme.Color.warning
        EncounterOutcome.MET, EncounterOutcome.DUPES_SKIPPED -> DualDexTheme.Color.textSecondary
    }

    private fun setTextIfChanged(view: TextView, value: String) {
        // Rewriting identical text would make the live region announce it again.
        if (view.text.toString() != value) view.text = value
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private fun spaced() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = compact }

    private fun card(title: String?, build: LinearLayout.() -> Unit): LinearLayout =
        DualDexComponents.surfaceCard(context).apply {
            title?.let { addView(DualDexComponents.sectionTitle(context, it)) }
            build()
            layoutParams = spaced()
        }

    private fun text(size: Float = DualDexTheme.Type.body, color: Int = DualDexTheme.Color.textPrimary) =
        TextView(context).apply {
            textSize = size
            setTextColor(color)
        }

    private fun stepper(noun: String, onStep: (Int) -> Unit): Stepper {
        val value = text().apply { setPadding(compact, 0, compact, 0) }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, compact, 0, 0)
            addView(DualDexComponents.smallButton(context, "−") { onStep(-1) }.apply { contentDescription = "Decrease $noun" })
            addView(value)
            addView(DualDexComponents.smallButton(context, "+") { onStep(1) }.apply { contentDescription = "Increase $noun" })
        }
        return Stepper(row, value)
    }
}
