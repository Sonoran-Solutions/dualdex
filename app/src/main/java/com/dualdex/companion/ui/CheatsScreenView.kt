package com.dualdex.companion.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import com.dualdex.companion.CompanionTab
import com.dualdex.cheats.CheatExchange
import com.dualdex.cheats.CheatExchangeFormat
import com.dualdex.cheats.CheatItem
import com.dualdex.cheats.CheatManager
import com.dualdex.cheats.CheatResult
import com.dualdex.cheats.CheatSystem
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.RomIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Searchable per-ROM cheat list for the Quiet Handheld Companion design system: flat rows with
 * inline toggles, tap-to-expand code details, and import/export. Decisions about what to show live
 * in [CheatsUiPolicy]; this class only builds views and forwards actions to [CheatManager].
 */
class CheatsScreenView(
    context: Context,
    private val viewModel: CompanionViewModel
) : LinearLayout(context) {

    /** Its coordinator carries the live RetroAchievements Hardcore policy the manager enforces. */
    private val cheatManager = CheatManager(context, coreCoordinator = viewModel.coreCoordinator)
    private val hardcoreBanner: TextView
    private val activeRomLabel: TextView
    private val addBtn: TextView
    private val importBtn: TextView
    private val exportBtn: TextView
    private val presetBtn: TextView
    private val disableAllBtn: TextView
    private val filterCard: LinearLayout
    private val cheatsListContainer: LinearLayout

    // Track which cheat rows are currently expanded
    private val expandedCheatIds = mutableSetOf<String>()
    private var cheats: List<CheatItem> = emptyList()
    private var system: CheatSystem? = null
    private var query = ""
    private var filter = CheatListFilter.ALL
    private var viewScope: CoroutineScope? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)
        setPadding(
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.section),
            0
        )

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        val mainContent = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.major))
        }
        scroll.addView(mainContent)
        addView(scroll)

        // 1. Hardcore banner
        hardcoreBanner = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            val inset = context.dp(DualDexTheme.Spacing.standard)
            setPadding(inset, inset, inset, inset)
            background = DualDexComponents.roundedDrawable(
                context = context,
                color = DualDexTheme.Color.elevatedSurface,
                radiusDp = DualDexTheme.Radius.control,
                strokeColor = DualDexTheme.Color.warning
            )
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        mainContent.addView(hardcoreBanner, sectionParams())

        // 2. Header and toolbar
        activeRomLabel = metaText("").apply {
            setPadding(0, context.dp(DualDexTheme.Spacing.tight / 2), 0, context.dp(DualDexTheme.Spacing.compact))
        }
        addBtn = DualDexComponents.secondaryButton(context, "Add Cheat") { showCheatEditor(existing = null) }
        importBtn = DualDexComponents.secondaryButton(context, "Import", ::showImportChoices)
        exportBtn = DualDexComponents.secondaryButton(context, "Export", ::showExportChoices)
        presetBtn = DualDexComponents.secondaryButton(context, "Load Presets", ::confirmLoadPresets)
        disableAllBtn = DualDexComponents.ghostControl(context, "Disable All") {
            getActiveRomIdentity()?.let { report(cheatManager.disableAllCheats(it)) }
        }
        val headerCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.screenTitle(context, "Cheats"))
            addView(activeRomLabel)
            addView(metaText(
                "Custom codes are user-supplied and unverified. Syntax checks do not establish safety or compatibility."
            ).apply {
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.standard))
            })
            addView(buttonRow(addBtn, importBtn, exportBtn))
            addView(buttonRow(presetBtn, disableAllBtn), LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(DualDexTheme.Spacing.compact) })
        }
        mainContent.addView(headerCard, sectionParams())

        // 3. Search and filters
        filterCard = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(DualDexComponents.styledInput(context, "Search name or code").apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                contentDescription = "Search cheats by name or code"
                doAfterTextChanged {
                    query = it?.toString().orEmpty()
                    renderList()
                }
            }, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                bottomMargin = context.dp(DualDexTheme.Spacing.compact)
            })
            addView(DualDexSegmentedControl(context, CheatListFilter.entries.map { it.label }) { index ->
                filter = CheatListFilter.entries[index]
                renderList()
            })
        }
        mainContent.addView(filterCard, sectionParams())

        // 4. Cheats list
        cheatsListContainer = LinearLayout(context).apply { orientation = VERTICAL }
        mainContent.addView(cheatsListContainer)

        refreshUI()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewScope?.cancel()
        viewScope = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope ->
            scope.launch { viewModel.coreCoordinator.raHardcoreChanges.collectLatest { refreshUI() } }
            scope.launch {
                val transfer = viewModel.cheatFileTransfer
                transfer.pendingImport.collectLatest { pending ->
                    if (pending == null || !transfer.takeImport(pending)) return@collectLatest
                    val identity = getActiveRomIdentity()
                    if (identity != null && identity.sha256.equals(pending.romSha256, ignoreCase = true)) {
                        showImportPreview(identity, pending.text)
                    } else {
                        toast("The game changed; import the file again.")
                    }
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        viewScope?.cancel()
        viewScope = null
    }

    private fun getActiveRomIdentity(): RomIdentity? = viewModel.activeRomIdentity.value?.takeIf { it.isValid }

    /** Re-reads saved cheats, the loaded system and the Hardcore policy, then redraws. */
    fun refreshUI() {
        val identity = getActiveRomIdentity()
        val banner = CheatsUiPolicy.hardcoreBanner(viewModel.coreCoordinator.raHardcorePolicy)
        val editable = identity != null && banner == null
        hardcoreBanner.text = banner.orEmpty()
        hardcoreBanner.visibility = if (banner == null) View.GONE else View.VISIBLE

        cheats = identity?.let { cheatManager.getCheats(it) }.orEmpty()
        system = identity?.let { cheatManager.systemFor(it) }
        val hasPresets = identity != null && cheatManager.getPresets(identity).isNotEmpty()
        activeRomLabel.text = if (identity == null) "No active game loaded" else
            "Game: ${identity.displayName} (${identity.shortHash})" +
                system?.let { " · ${it.label}" }.orEmpty() +
                if (hasPresets) "" else "\nNo verified built-in cheats for this exact ROM."
        addBtn.isEnabled = editable
        importBtn.isEnabled = editable
        exportBtn.isEnabled = cheats.isNotEmpty()
        presetBtn.isEnabled = editable && hasPresets
        presetBtn.contentDescription = if (hasPresets) "Load verified built-in cheats"
            else "Load Presets unavailable: no verified built-in cheats for this exact ROM"
        disableAllBtn.isEnabled = editable
        filterCard.visibility = if (cheats.isEmpty()) View.GONE else View.VISIBLE
        renderList()
    }

    private fun renderList() {
        cheatsListContainer.removeAllViews()
        val identity = getActiveRomIdentity()
        if (identity == null) {
            cheatsListContainer.addView(DualDexComponents.emptyState(
                context,
                "No game loaded",
                "Open a game from your Library to view and configure cheats."
            ))
            return
        }
        val page = CheatsUiPolicy.page(cheats, query, filter)
        if (page.rows.isEmpty()) {
            val (title, detail) = CheatsUiPolicy.emptyMessage(cheats.size)
            cheatsListContainer.addView(DualDexComponents.emptyState(context, title, detail))
            return
        }
        page.rows.forEach { cheat ->
            cheatsListContainer.addView(cheatRow(identity, cheat), LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.compact) })
        }
        if (page.hidden > 0) {
            cheatsListContainer.addView(metaText(
                "Showing ${page.rows.size} of ${page.matches}. Search to narrow the list."
            ))
        }
    }

    private fun cheatRow(identity: RomIdentity, cheat: CheatItem): View {
        val state = CheatsUiPolicy.row(cheat, system, viewModel.coreCoordinator.raHardcorePolicy)
        val isExpanded = cheat.id in expandedCheatIds
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context, elevated = false)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact)
            )
        }

        // Clickable header row
        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            isClickable = true
            AccessibilityHelpers.makeControl(
                this,
                "${cheat.name}, ${if (cheat.enabled) "enabled" else "off"}, details ${if (isExpanded) "expanded" else "collapsed"}"
            )
            setOnClickListener {
                if (isExpanded) expandedCheatIds.remove(cheat.id) else expandedCheatIds.add(cheat.id)
                renderList()
            }
        }
        titleRow.addView(TextView(context).apply {
            text = cheat.name
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f)
        })
        titleRow.addView(DualDexComponents.smallButton(
            context = context,
            text = state.toggleLabel,
            style = if (cheat.enabled && state.toggleEnabled) DualDexButtonStyle.PRIMARY else DualDexButtonStyle.GHOST
        ) {
            report(cheatManager.toggleCheat(identity, cheat.id, !cheat.enabled))
        }.apply {
            isEnabled = state.toggleEnabled
            contentDescription = "${cheat.name}: ${state.toggleLabel}"
        }, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
            marginEnd = context.dp(DualDexTheme.Spacing.compact)
        })
        titleRow.addView(TextView(context).apply {
            text = if (isExpanded) "▼" else "›"
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = if (isExpanded) DualDexTheme.Type.compact else DualDexTheme.Type.chevron
            gravity = Gravity.CENTER
        })
        card.addView(titleRow)

        val badges = listOfNotNull(
            state.formatBadge?.let { badge(it, DualDexTheme.Color.textSecondary) },
            state.provenanceBadge?.let {
                badge(it, if (cheat.disabledReason == null) DualDexTheme.Color.success else DualDexTheme.Color.textSecondary)
            }
        )
        if (badges.isNotEmpty()) card.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            badges.forEach { view ->
                addView(view, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = context.dp(DualDexTheme.Spacing.compact)
                    bottomMargin = context.dp(DualDexTheme.Spacing.tight)
                })
            }
        })
        state.note?.let { card.addView(metaText(it)) }
        if (isExpanded) card.addView(cheatDetails(identity, cheat, state))
        return card
    }

    private fun cheatDetails(identity: RomIdentity, cheat: CheatItem, state: CheatRowState): View =
        LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.tight))
            addView(TextView(context).apply {
                text = cheat.code
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                typeface = Typeface.MONOSPACE
                setPadding(
                    context.dp(DualDexTheme.Spacing.standard),
                    context.dp(DualDexTheme.Spacing.compact),
                    context.dp(DualDexTheme.Spacing.standard),
                    context.dp(DualDexTheme.Spacing.compact)
                )
                background = DualDexComponents.roundedDrawable(
                    context = context,
                    color = DualDexTheme.Color.surfaceDisabled,
                    radiusDp = DualDexTheme.Radius.control
                )
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(DualDexTheme.Spacing.compact)
            })
            addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.END
                if (!cheat.isPreset) addView(DualDexComponents.smallButton(context, "Edit") {
                    showCheatEditor(cheat)
                }.apply { isEnabled = state.canEdit }, LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = context.dp(DualDexTheme.Spacing.compact) })
                addView(DualDexComponents.smallButton(context, "Delete", DualDexButtonStyle.DESTRUCTIVE) {
                    confirmDelete(identity, cheat)
                }.apply { isEnabled = state.canDelete })
            })
        }

    private fun confirmDelete(identity: RomIdentity, cheat: CheatItem) {
        val action = romBoundAction(identity) {
            expandedCheatIds.remove(cheat.id)
            report(cheatManager.deleteCheat(identity, cheat.id))
        }
        val dialog = DualDexComponents.showDialog(
            AlertDialog.Builder(context)
                .setTitle("Delete cheat?")
                .setMessage("Delete \"${cheat.name}\"? This cannot be undone.")
                .setNegativeButton("Cancel") { _, _ -> action.cancel() }
                .setOnCancelListener { action.cancel() }
                .setPositiveButton("Delete") { _, _ -> action.confirm() },
            owner = this,
            onDismiss = action::cancel
        )
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(DualDexTheme.Color.danger)
    }

    private fun confirmLoadPresets() {
        val identity = getActiveRomIdentity() ?: return
        val action = romBoundAction(identity) { report(cheatManager.loadPresets(identity)) }
        val dialog = DualDexComponents.showDialog(
            AlertDialog.Builder(context)
                .setTitle("Load preset cheats?")
                .setMessage("This will replace all cheats for this game, including custom cheats.")
                .setNegativeButton("Cancel") { _, _ -> action.cancel() }
                .setOnCancelListener { action.cancel() }
                .setPositiveButton("Replace Cheats") { _, _ -> action.confirm() },
            owner = this,
            onDismiss = action::cancel
        )
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(DualDexTheme.Color.danger)
    }

    /** Adds a cheat, or edits [existing] while keeping its identity and on/off choice. */
    private fun showCheatEditor(existing: CheatItem?) {
        val identity = getActiveRomIdentity() ?: return
        val activeSystem = cheatManager.systemFor(identity) ?: return toast(CheatResult.stale.message)

        val nameInput = DualDexComponents.styledInput(context, "e.g. 999 Rare Candies").apply {
            isSingleLine = true
            setText(existing?.name.orEmpty())
        }
        val codeInput = codeInput(CheatsUiPolicy.inputHint(activeSystem)).apply { setText(existing?.code.orEmpty()) }
        val feedback = metaText("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun updateFeedback() {
            val code = codeInput.text.toString()
            val result = CheatsUiPolicy.inputFeedback(code, activeSystem)
            feedback.text = if (code.isBlank()) "" else result.message
            feedback.setTextColor(if (result.valid) DualDexTheme.Color.success else DualDexTheme.Color.warning)
        }
        codeInput.doAfterTextChanged { updateFeedback() }
        updateFeedback()

        val action = romBoundAction(identity) {
            val name = nameInput.text.toString().trim().ifEmpty { "Custom Cheat" }
            val code = codeInput.text.toString().trim()
            when {
                code.isBlank() -> toast("Enter a cheat code first.")
                existing == null ->
                    report(cheatManager.addCheat(identity, CheatItem(name = name, code = code, enabled = true)))
                else -> report(cheatManager.updateCheat(identity, existing.copy(name = name, code = code)))
            }
        }
        val builder = AlertDialog.Builder(context)
            .setTitle(if (existing == null) "Add Cheat Code" else "Edit Cheat Code")
            .setView(dialogForm(
                metaText("Cheat Name:"), nameInput,
                metaText("Cheat Code:"), codeInput, feedback,
                metaText(CheatsUiPolicy.inputHelp(activeSystem))
            ))
            .setPositiveButton(if (existing == null) "Add & Enable" else "Save") { _, _ -> action.confirm() }
            .setNegativeButton("Cancel") { _, _ -> action.cancel() }
            .setOnCancelListener { action.cancel() }
        DualDexComponents.showDialog(builder, owner = this, onDismiss = action::cancel)
    }

    private fun showImportChoices() {
        val identity = getActiveRomIdentity() ?: return
        val file = "Choose a .cht or text file"
        val paste = "Paste text"
        val transfer = viewModel.cheatFileTransfer
        val choices = if (transfer.showImportPicker == null) listOf(paste) else listOf(file, paste)
        DualDexComponents.showChoicePicker(this, "Import cheats", choices, "", { it }) { choice ->
            if (choice == file) transfer.requestImport(identity.sha256)
            else showPasteImport(identity)
        }
    }

    private fun showPasteImport(identity: RomIdentity) {
        val input = codeInput("[Cheat name]\ncode lines, or .cht text")
        val action = romBoundAction(identity) { showImportPreview(identity, input.text.toString()) }
        val builder = AlertDialog.Builder(context)
            .setTitle("Paste cheats")
            .setView(dialogForm(metaText("Nothing is saved until you review the result."), input))
            .setPositiveButton("Review") { _, _ -> action.confirm() }
            .setNegativeButton("Cancel") { _, _ -> action.cancel() }
            .setOnCancelListener { action.cancel() }
        DualDexComponents.showDialog(builder, owner = this, onDismiss = action::cancel)
    }

    private fun showImportPreview(identity: RomIdentity, text: String) {
        val activeSystem = cheatManager.systemFor(identity) ?: return toast(CheatResult.stale.message)
        val parsed = CheatExchange.parse(text, activeSystem)
        val preview = CheatsUiPolicy.importPreview(parsed)
        val action = romBoundAction(identity) { report(cheatManager.importCheats(identity, parsed.entries)) }
        val builder = AlertDialog.Builder(context)
            .setTitle(preview.title)
            .setMessage(preview.message)
            .setNegativeButton(if (preview.canImport) "Cancel" else "Close") { _, _ -> action.cancel() }
            .setOnCancelListener { action.cancel() }
        if (preview.canImport) builder.setPositiveButton("Import") { _, _ -> action.confirm() }
        DualDexComponents.showDialog(builder, owner = this, onDismiss = action::cancel)
    }

    private fun showExportChoices() {
        val identity = getActiveRomIdentity() ?: return
        val copy = "Copy .cht text"
        val files = mapOf(
            "Save .cht file" to CheatExchangeFormat.CHT,
            "Save text file" to CheatExchangeFormat.TEXT
        )
        val transfer = viewModel.cheatFileTransfer
        val choices = if (transfer.showExportPicker == null) listOf(copy) else files.keys + copy
        DualDexComponents.showChoicePicker(this, "Export cheats", choices.toList(), "", { it }) { choice ->
            val format = files[choice] ?: CheatExchangeFormat.CHT
            val export = cheatManager.exportCheats(identity, format)
            when {
                export == null -> toast("Cheats could not be read for export.")
                export.error != null -> toast(export.error, Toast.LENGTH_LONG)
                export.exported == 0 -> toast("No valid custom cheats to export.")
                else -> {
                    if (export.skipped > 0) {
                        toast("Skipping ${export.skipped} built-in, quarantined or malformed cheats.")
                    }
                    if (choice == copy) copyToClipboard(export.text)
                    else transfer.requestExport(CheatsUiPolicy.exportFileName(identity, format), export.text)
                }
            }
        }
    }

    private fun copyToClipboard(text: String) {
        val copied = runCatching {
            (context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("DualDex cheats", text))
        }.isSuccess
        toast(if (copied) "Cheats copied." else "Could not copy cheats.")
    }

    private fun report(result: CheatResult) {
        refreshUI()
        toast(result.message)
    }

    private fun toast(message: String, duration: Int = Toast.LENGTH_SHORT) =
        Toast.makeText(context, message, duration).show()

    // ---- View helpers ----------------------------------------------------------------------

    private fun sectionParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = context.dp(DualDexTheme.Spacing.section)
    }

    private fun metaText(value: String) = TextView(context).apply {
        text = value
        setTextColor(DualDexTheme.Color.textSecondary)
        textSize = DualDexTheme.Type.meta
    }

    private fun badge(value: String, color: Int) = TextView(context).apply {
        text = value
        textSize = DualDexTheme.Type.compact
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(color)
        setPadding(
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.tight / 2),
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.tight / 2)
        )
        background = DualDexComponents.roundedDrawable(
            context = context,
            color = DualDexTheme.Color.surfaceDisabled,
            radiusDp = DualDexTheme.Radius.pill,
            strokeColor = DualDexTheme.Color.border
        )
    }

    private fun buttonRow(vararg buttons: TextView) = LinearLayout(context).apply {
        orientation = HORIZONTAL
        buttons.forEachIndexed { i, button ->
            val inset = context.dp(DualDexTheme.Spacing.tight)
            button.setPadding(inset, 0, inset, 0)
            addView(button, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f).apply {
                if (i < buttons.lastIndex) marginEnd = context.dp(DualDexTheme.Spacing.compact)
            })
        }
    }

    private fun codeInput(hintText: String) = EditText(context).apply {
        hint = hintText
        textSize = DualDexTheme.Type.compact
        typeface = Typeface.MONOSPACE
        minLines = 4
        setTextColor(DualDexTheme.Color.textPrimary)
        setHintTextColor(DualDexTheme.Color.textDisabled)
        background = DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, selected = false)
        setPadding(
            context.dp(DualDexTheme.Spacing.standard),
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.standard),
            context.dp(DualDexTheme.Spacing.compact)
        )
    }

    /** Scrolling dialog body that keeps whichever input has focus visible above the keyboard. */
    private fun dialogForm(vararg rows: View) = ScrollView(context).apply {
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.compact)
            )
            rows.forEach { view ->
                addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(DualDexTheme.Spacing.compact)
                })
            }
        })
        rows.filterIsInstance<EditText>().forEach { input ->
            input.setOnFocusChangeListener { view, focused ->
                if (focused) view.post {
                    view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), false)
                }
            }
        }
        DualDexComponents.keepFocusedFieldVisibleOnShrink(this)
    }

    private fun romBoundAction(identity: RomIdentity, action: () -> Unit) = RomBoundAction(
        isStillCurrent = {
            isAttachedToWindow &&
                viewModel.selectedTab.value == CompanionTab.CHEATS &&
                getActiveRomIdentity()?.sha256.equals(identity.sha256, ignoreCase = true)
        },
        onStale = {
            if (isAttachedToWindow) {
                Toast.makeText(context, "Game or screen changed; reopen Cheats before continuing.", Toast.LENGTH_SHORT).show()
            }
        },
        action = action
    )
}
