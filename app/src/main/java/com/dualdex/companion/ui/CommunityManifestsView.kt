package com.dualdex.companion.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.dualdex.community.CommunityManifestError
import com.dualdex.community.CommunityManifestRegistry
import com.dualdex.community.CommunityManifestStore
import com.dualdex.community.CommunityManifestValidator
import com.dualdex.community.InstalledCommunityManifest
import com.dualdex.community.ManifestValidation
import com.dualdex.community.RejectedCommunityManifest
import com.dualdex.companion.CompanionViewModel
import com.dualdex.system.SystemDescriptor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pure-JVM wording for the Community Profiles card. */
object CommunityManifestsPresenter {

    const val TRUST_BADGE = "Community · Manual companion only (no live RAM read)"
    const val INTRO =
        "Import a .json profile written by a ROM hack author. It adds level caps, notes and links for that hack. " +
            "Changes apply the next time you open the ROM."
    private const val MAX_SHOWN_ERRORS = 4

    fun details(entry: InstalledCommunityManifest): String {
        val m = entry.manifest
        val caps = if (m.levelCaps.size == 1) "1 level cap" else "${m.levelCaps.size} level caps"
        return "by ${m.author} · ${SystemDescriptor.forSystem(m.console).shortName} · $caps\n" +
            "${m.manifestId} · SHA-256 ${m.digest.take(12)}"
    }

    fun rejected(entry: RejectedCommunityManifest): String =
        "${entry.manifestId} is no longer valid and is not used.\n${errors(entry.errors)}"

    fun importMessage(result: ManifestValidation): String = when (result) {
        is ManifestValidation.Valid -> "Imported ${result.manifest.displayName}."
        is ManifestValidation.Invalid -> "Not imported.\n${errors(result.errors)}"
    }

    fun errors(errors: List<CommunityManifestError>): String {
        val shown = errors.take(MAX_SHOWN_ERRORS).joinToString("\n") { error ->
            if (error.field.startsWith("<")) "• ${error.message}" else "• ${error.field}: ${error.message}"
        }
        val hidden = errors.size - MAX_SHOWN_ERRORS
        return if (hidden > 0) "$shown\n• and $hidden more" else shown
    }
}

/** The parts of an On/Off control that [toggleManifest] drives. */
internal interface ManifestToggleControl {
    fun setEnabled(enabled: Boolean)
    fun showOn(on: Boolean)
}

/**
 * Applies one On/Off choice, with [control] disabled until it is stored. The control moved as soon as
 * it was tapped, and a failed write leaves the registry state equal to before, which its StateFlow
 * does not emit again, so the control is always set back from what is actually stored.
 */
internal suspend fun toggleManifest(
    registry: CommunityManifestRegistry,
    manifestId: String,
    on: Boolean,
    control: ManifestToggleControl,
    io: CoroutineDispatcher = Dispatchers.IO
): CommunityManifestError? {
    control.setEnabled(false)
    try {
        return withContext(io) { registry.setEnabled(manifestId, on) }
    } finally {
        control.showOn(registry.isEnabled(manifestId))
        control.setEnabled(true)
    }
}

/** Settings card that imports, lists, toggles and removes community manifests. */
class CommunityManifestsView(
    context: Context,
    private val viewModel: CompanionViewModel
) : LinearLayout(context) {

    private val registry: CommunityManifestRegistry? = CommunityManifestRegistry.active
    private var viewScope: CoroutineScope? = null
    private val statusView = label("", DualDexTheme.Color.textSecondary, DualDexTheme.Type.meta)
    private val rows = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = VERTICAL
        statusView.visibility = GONE
        addView(
            DualDexComponents.surfaceCard(context, elevated = false).apply {
                addView(DualDexComponents.sectionTitle(context, "Community Profiles"))
                addView(label(CommunityManifestsPresenter.INTRO, DualDexTheme.Color.textSecondary, DualDexTheme.Type.meta))
                addView(DualDexComponents.secondaryButton(context, "Import Profile (.json)") {
                    val request = CommunityManifestRegistry.requestImport
                    if (registry == null || request == null) toast("Importing is not available right now") else request()
                }, buttonParams())
                addView(statusView)
                addView(rows)
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewScope?.cancel()
        val source = registry ?: return
        viewScope = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope ->
            scope.launch { source.state.collectLatest(::render) }
        }
    }

    override fun onDetachedFromWindow() {
        viewScope?.cancel()
        viewScope = null
        super.onDetachedFromWindow()
    }

    private fun render(state: CommunityManifestRegistry.State) {
        val storageError = state.storageError
        val outcome = state.lastImport
        val failed = storageError != null || outcome is ManifestValidation.Invalid
        statusView.text = when {
            storageError != null -> storageError.message
            outcome != null -> CommunityManifestsPresenter.importMessage(outcome)
            else -> ""
        }
        statusView.setTextColor(if (failed) DualDexTheme.Color.danger else DualDexTheme.Color.accent)
        statusView.visibility = if (statusView.text.isEmpty()) GONE else VISIBLE

        rows.removeAllViews()
        state.listing.installed.forEach { addInstalled(it) }
        state.listing.rejected.forEach { entry ->
            addDivider()
            rows.addView(label(CommunityManifestsPresenter.rejected(entry), DualDexTheme.Color.danger, DualDexTheme.Type.meta))
            rows.addView(removeButton(entry.manifestId, entry.manifestId), buttonParams())
        }
        if (state.listing.installed.isEmpty() && state.listing.rejected.isEmpty()) {
            rows.addView(label("No community profiles installed (up to ${CommunityManifestStore.MAX_MANIFESTS}).",
                DualDexTheme.Color.textSecondary, DualDexTheme.Type.meta))
        }
    }

    private fun title(entry: InstalledCommunityManifest) =
        label("${entry.manifest.displayName} ${entry.manifest.version}", DualDexTheme.Color.textPrimary, DualDexTheme.Type.body).apply {
            typeface = Typeface.DEFAULT_BOLD
            isAccessibilityHeading = true
        }

    private fun addInstalled(entry: InstalledCommunityManifest) {
        val manifest = entry.manifest
        addDivider()
        rows.addView(title(entry))
        rows.addView(label(CommunityManifestsPresenter.TRUST_BADGE, DualDexTheme.Color.warning, DualDexTheme.Type.compact))
        rows.addView(label(CommunityManifestsPresenter.details(entry), DualDexTheme.Color.textSecondary, DualDexTheme.Type.meta))
        rows.addView(label(manifest.description, DualDexTheme.Color.textSecondary, DualDexTheme.Type.meta))
        if (viewModel.activeProfile.value.communityManifest?.manifestId == manifest.manifestId) {
            rows.addView(label("Matched the running game", DualDexTheme.Color.accent, DualDexTheme.Type.compact))
        }

        val states = listOf("Off", "On")
        lateinit var control: DualDexSegmentedControl
        control = DualDexComponents.segmentedControl(
            context = context,
            items = states,
            initialIndex = if (entry.enabled) 1 else 0,
            onItemSelected = { index -> toggle(manifest.manifestId, index == 1, control) }
        )
        states.forEachIndexed { i, state -> control.getChildAt(i).contentDescription = "${manifest.displayName}, $state" }
        rows.addView(control)
        val links = manifest.guideLinks.map { it.label to it.url } + listOfNotNull(manifest.sourceUrl?.let { "Source" to it })
        links.forEach { (name, url) ->
            // The whole address stays visible: the label is the author's text, not proof of a destination.
            rows.addView(DualDexComponents.ghostControl(context, "$name\n$url") { openLink(url) },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        rows.addView(removeButton(manifest.manifestId, manifest.displayName), buttonParams())
    }

    private fun removeButton(manifestId: String, name: String): TextView =
        DualDexComponents.destructiveButton(context, "Remove") {
            DualDexComponents.confirm(context, "Remove community profile?",
                "\"$name\" is deleted from DualDex. Your ROMs and saves are not changed.",
                "Remove",
                owner = this@CommunityManifestsView) {
                mutate { it.remove(manifestId) }
            }
        }.apply { contentDescription = "Remove $name" }

    private fun toggle(manifestId: String, on: Boolean, segments: DualDexSegmentedControl) {
        val target = registry ?: return
        val control = object : ManifestToggleControl {
            override fun setEnabled(enabled: Boolean) { segments.isEnabled = enabled }
            override fun showOn(on: Boolean) = segments.setSelectedIndex(if (on) 1 else 0)
        }
        // Immediate, so the control is already disabled when a second queued tap arrives.
        CoroutineScope(Dispatchers.Main.immediate).launch {
            toggleManifest(target, manifestId, on, control)?.let { toast(it.message) }
        }
    }

    /** File work outlives a detached view on purpose; only the failure notice needs the main thread. */
    private fun mutate(action: (CommunityManifestRegistry) -> CommunityManifestError?) {
        val target = registry ?: return
        CoroutineScope(Dispatchers.IO).launch {
            val error = action(target) ?: return@launch
            withContext(Dispatchers.Main) { toast(error.message) }
        }
    }

    private fun openLink(url: String) {
        if (!CommunityManifestValidator.isSafeHttpsUrl(url)) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { toast("No web browser app available to open link") }
    }

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    private fun label(value: String, color: Int, size: Float) = TextView(context).apply {
        text = value
        setTextColor(color)
        textSize = size
        setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.tight))
    }

    private fun addDivider() = rows.addView(
        DualDexComponents.divider(context),
        LayoutParams(LayoutParams.MATCH_PARENT, context.dp(1)).apply {
            topMargin = context.dp(DualDexTheme.Spacing.compact)
            bottomMargin = context.dp(DualDexTheme.Spacing.compact)
        }
    )

    private fun buttonParams() = LayoutParams(LayoutParams.MATCH_PARENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
        topMargin = context.dp(DualDexTheme.Spacing.tight)
    }
}
