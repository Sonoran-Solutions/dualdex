package com.dualdex.companion.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.dualdex.community.CommunityManifestRegistry
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.RomItem
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.library.AppUpdater
import com.dualdex.library.CoverArt
import com.dualdex.library.LibraryFilterState
import com.dualdex.library.LibraryPrefs
import com.dualdex.library.LibraryScanDiagnostics
import com.dualdex.library.LibraryScanner
import com.dualdex.library.LibrarySortOrder
import com.dualdex.library.LibraryProfileFilter
import com.dualdex.library.LibrarySystemFilter
import com.dualdex.library.OnboardingPolicy
import com.dualdex.library.PatchFlow
import com.dualdex.library.RomInfo
import com.dualdex.library.RomLibraryIndex
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibilityMessages
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.settings.SettingsManager
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.util.WeakHashMap

/**
 * The ROM library. Scan-time ROM metadata intentionally stays conservative and never infers trust.
 * All confirmations, ROM actions, info panels, and first-run onboarding render strictly inline
 * (#178-safe: zero modal or popup windows).
 */
class HomeScreenView(
    context: Context,
    private val viewModel: CompanionViewModel,
    private val onChooseRomsFolderRequested: (() -> Unit)? = null,
    private val onRefreshRomsRequested: (() -> Unit)? = null,
    private val onPlayRomRequested: ((Uri, String) -> Unit)? = null,
    private val onOpenRomRequested: (() -> Unit)? = null
) : LinearLayout(context), CompanionBackHandler {

    private sealed class InlineRowPanel {
        data class UnsupportedConfirm(val uriString: String) : InlineRowPanel()
        data class Actions(val uriString: String) : InlineRowPanel()
        data class Rename(val uriString: String) : InlineRowPanel()
        data class SteamGridKey(val uriString: String) : InlineRowPanel()
        data class Info(val uriString: String, val loading: Boolean, val text: String) : InlineRowPanel()

        val targetUriString: String
            get() = when (this) {
                is UnsupportedConfirm -> uriString
                is Actions -> uriString
                is Rename -> uriString
                is SteamGridKey -> uriString
                is Info -> uriString
            }
    }

    private val settingsManager = SettingsManager(context)
    private val libraryPrefs = LibraryPrefs(context)
    private var viewScope: CoroutineScope? = null

    private val onboardingCard: LinearLayout
    private val onboardingTitle: TextView
    private val onboardingBody: TextView
    private val onboardingChooseFolderBtn: TextView
    private val onboardingSettingsBtn: TextView
    private val onboardingSavesBtn: TextView
    private val onboardingDismissBtn: TextView
    private var dismissedOnboardingInSession = false

    private val staleBannerCard: LinearLayout
    private val staleBannerMessage: TextView
    private val staleChooseFolderBtn: TextView
    private val staleRefreshBtn: TextView
    private val stalePruneBtn: TextView
    private val staleDismissBtn: TextView

    private val resumeCard: LinearLayout
    private val resumeBody: LinearLayout
    private val resumeTextColumn: LinearLayout
    private val resumeButton: TextView
    private val resumeGameLabel: TextView
    private val resumeMetaLabel: TextView
    private val folderStatusText: TextView
    private val searchInput: EditText
    private val favoritesFilterBtn: TextView
    private val sortBtn: TextView
    private val patchButton: TextView
    private val patchBanner: LinearLayout
    private val patchMessage: TextView
    private val playPatchedButton: TextView
    private val cancelPatchButton: TextView
    private val romsContainer: LinearLayout

    private var allRoms: List<RomItem> = emptyList()
    private var scanDiagnostics = LibraryScanDiagnostics()
    private val unreadableUris = LinkedHashSet<String>()
    private var transientAccessNotice: String? = null
    private var transientContinueUri: String? = null
    private var activeRowPanel: InlineRowPanel? = null
    private var showHidden = false
    private var filter = LibraryFilterState()
    /** An IPS patch is waiting for its base ROM: a row tap answers that instead of playing. */
    private var choosingPatchBase = false

    private val actionStrips = ResponsiveActionStrips(this)
    private var sideBySideResume = false
    private var shortPanePadding = false
    private var coverThumbDp = SecondaryScreensPassAResponsivePolicy.COVER_THUMB_DP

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
        val content = LinearLayout(context).apply { orientation = VERTICAL }
        scroll.addView(content)
        addView(scroll)
        DualDexComponents.keepFocusedFieldVisibleOnShrink(scroll)

        content.addView(DualDexComponents.screenTitle(context, "Library"), LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.section) })

        // First-run inline onboarding card (#178-safe, zero dialogs)
        onboardingCard = DualDexComponents.surfaceCard(context, elevated = true).apply {
            val headerRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            onboardingTitle = DualDexComponents.sectionTitle(context, OnboardingPolicy.TITLE)
            headerRow.addView(onboardingTitle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            onboardingDismissBtn = DualDexComponents.smallButton(
                context,
                OnboardingPolicy.DISMISS_LABEL,
                DualDexButtonStyle.GHOST
            ) {
                dismissedOnboardingInSession = true
                settingsManager.isOnboardingDismissed = true
                updateOnboardingCard()
            }
            headerRow.addView(onboardingDismissBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(headerRow)

            onboardingBody = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.standard))
            }
            addView(onboardingBody)

            onboardingChooseFolderBtn = DualDexComponents.primaryButton(
                context,
                OnboardingPolicy.PRIMARY_ACTION_CHOOSE_FOLDER
            ) {
                onChooseRomsFolderRequested?.invoke()
            }
            addView(onboardingChooseFolderBtn, LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ))

            onboardingSettingsBtn = DualDexComponents.secondaryButton(context, OnboardingPolicy.SETTINGS_LINK_LABEL) {
                viewModel.selectTab(CompanionTab.SETTINGS)
            }
            onboardingSavesBtn = DualDexComponents.secondaryButton(context, OnboardingPolicy.SAVES_LINK_LABEL) {
                viewModel.selectTab(CompanionTab.SAVES)
            }
            val quickLinksRow = actionStrips.strip(onboardingSettingsBtn, onboardingSavesBtn)
            addView(quickLinksRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(DualDexTheme.Spacing.compact)
            })
        }
        content.addView(onboardingCard, LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.section) })

        // Inline stale/revoked ROM access banner (#178-safe)
        staleBannerCard = DualDexComponents.surfaceCard(context, elevated = true).apply {
            visibility = View.GONE
            addView(DualDexComponents.sectionTitle(context, "ROM Access Notice"))
            staleBannerMessage = TextView(context).apply {
                setTextColor(DualDexTheme.Color.warning)
                textSize = DualDexTheme.Type.meta
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(staleBannerMessage)

            staleRefreshBtn = DualDexComponents.secondaryButton(context, "Refresh Library") {
                transientAccessNotice = null
                transientContinueUri = null
                unreadableUris.clear()
                onRefreshRomsRequested?.invoke()
                renderStaleBanner()
                refilter()
            }
            stalePruneBtn = DualDexComponents.secondaryButton(context, "Prune Stale") {
                pruneStaleEntries()
            }
            addView(actionStrips.strip(staleRefreshBtn, stalePruneBtn))

            staleChooseFolderBtn = DualDexComponents.secondaryButton(context, "Choose ROM Folder") {
                onChooseRomsFolderRequested?.invoke()
            }
            staleDismissBtn = DualDexComponents.ghostControl(context, "Dismiss") {
                transientAccessNotice = null
                transientContinueUri = null
                renderStaleBanner()
            }
            val row2 = actionStrips.strip(staleChooseFolderBtn, staleDismissBtn)
            addView(row2, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(DualDexTheme.Spacing.compact)
            })
        }
        content.addView(staleBannerCard, LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.section) })

        resumeCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context, elevated = true)
            setPadding(
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.standard)
            )
            resumeGameLabel = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.body
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            }
            resumeMetaLabel = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.standard))
            }
            resumeTextColumn = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(DualDexComponents.sectionTitle(context, "Continue"))
                addView(resumeGameLabel)
                addView(resumeMetaLabel)
            }
            resumeButton = DualDexComponents.primaryButton(context, "Resume") {
                val uriStr = settingsManager.lastPlayedRomUri
                val title = settingsManager.lastPlayedRomTitle ?: "Game"
                if (uriStr.isNullOrBlank()) {
                    Toast.makeText(context, "No previous game recorded", Toast.LENGTH_SHORT).show()
                    return@primaryButton
                }
                launchWithReadabilityCheck(Uri.parse(uriStr), title, isContinueTarget = true)
            }
            resumeBody = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(resumeTextColumn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                addView(resumeButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            addView(resumeBody, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        content.addView(resumeCard, LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.section) })

        val controls = actionStrips.strip(
            DualDexComponents.secondaryButton(context, "Open ROM File") { onOpenRomRequested?.invoke() },
            DualDexComponents.ghostControl(context, "ROM Folder") { onChooseRomsFolderRequested?.invoke() },
            DualDexComponents.ghostControl(context, "Refresh") { onRefreshRomsRequested?.invoke() }
        )
        content.addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val libraryControls = actionStrips.strip(
            DualDexComponents.ghostControl(context, "Show Hidden") {
                showHidden = !showHidden
                refilter()
            },
            DualDexComponents.ghostControl(context, "Check for Updates") {
                AppUpdater.check(context, userInitiated = true, owner = this@HomeScreenView)
            }
        )
        content.addView(libraryControls, LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(DualDexTheme.Spacing.compact) })

        patchButton = DualDexComponents.secondaryButton(context, "Patch ROM (.bps/.ups/.ips)") {
            PatchFlow.pickPatchRequest?.invoke()
        }.apply { visibility = View.GONE }
        content.addView(patchButton, LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(DualDexTheme.Spacing.compact) })

        patchMessage = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.meta
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextIsSelectable(true)
        }
        playPatchedButton = DualDexComponents.ghostControl(context, "Play patched ROM")
        cancelPatchButton = DualDexComponents.ghostControl(context, "Cancel patch") { PatchFlow.cancelBaseChoice() }
        patchBanner = DualDexComponents.surfaceCard(context).apply {
            visibility = View.GONE
            addView(patchMessage)
            addView(cancelPatchButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(playPatchedButton, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        content.addView(patchBanner, LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(DualDexTheme.Spacing.compact) })

        folderStatusText = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.section))
        }
        content.addView(folderStatusText)

        searchInput = DualDexComponents.styledInput(context, "Search games").apply {
            setSingleLine(true)
            minHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) =
                    updateFilter(filter.copy(query = s?.toString().orEmpty()))
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        content.addView(searchInput, LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.compact) })

        val systemFilters = LibrarySystemFilter.entries
        content.addView(
            DualDexComponents.segmentedControl(
                context = context,
                items = systemFilters.map { it.label },
                initialIndex = systemFilters.indexOf(filter.system),
                onItemSelected = { updateFilter(filter.copy(system = systemFilters[it])) }
            ),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        val profileFilters = LibraryProfileFilter.entries
        content.addView(
            DualDexComponents.segmentedControl(
                context = context,
                items = profileFilters.map { it.label },
                initialIndex = profileFilters.indexOf(filter.profile),
                onItemSelected = { updateFilter(filter.copy(profile = profileFilters[it])) }
            ),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(DualDexTheme.Spacing.compact)
            }
        )
        favoritesFilterBtn = DualDexComponents.ghostControl(context, "") {
            updateFilter(filter.copy(favoritesOnly = !filter.favoritesOnly))
        }
        sortBtn = DualDexComponents.ghostControl(context, "") {
            val orders = LibrarySortOrder.entries
            updateFilter(filter.copy(sort = orders[(filter.sort.ordinal + 1) % orders.size]))
        }
        content.addView(actionStrips.strip(favoritesFilterBtn, sortBtn), LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = context.dp(DualDexTheme.Spacing.compact)
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })
        renderFilterControls()

        content.addView(DualDexComponents.sectionTitle(context, "Games"), LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.compact) })

        romsContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.major))
        }
        content.addView(romsContainer)

        updateOnboardingCard()
        renderStaleBanner()
        updateResumeCard()
        updateFolderStatus()
    }

    fun updateOnboardingCard() {
        val model = OnboardingPolicy.build(
            isOnboardingDismissed = settingsManager.isOnboardingDismissed,
            dismissedInSession = dismissedOnboardingInSession,
            hasConfiguredFolder = !settingsManager.romsFolderUri.isNullOrBlank()
        )
        if (!model.isVisible) {
            onboardingCard.visibility = View.GONE
            return
        }
        onboardingCard.visibility = View.VISIBLE
        onboardingTitle.text = model.title
        onboardingBody.text = model.summaryPoints.joinToString("\n\n") { "• $it" }
        onboardingChooseFolderBtn.text = model.primaryActionLabel
        onboardingSettingsBtn.text = model.settingsLinkLabel
        onboardingSavesBtn.text = model.savesLinkLabel
        onboardingDismissBtn.text = model.dismissLabel
    }

    private fun renderStaleBanner() {
        val hasStalePersisted = scanDiagnostics.stalePersistedUris.isNotEmpty()
        val hasUnreadable = unreadableUris.isNotEmpty()
        val folderRevoked = scanDiagnostics.folderAccessRevoked
        val message = when {
            transientAccessNotice != null -> transientAccessNotice!!
            folderRevoked && hasStalePersisted ->
                "Access to your ROM folder and ${scanDiagnostics.stalePersistedUris.size} opened ROM file(s) was lost or moved. Your DualDex saves are safe."
            folderRevoked ->
                "Access to your configured ROM folder was revoked or moved. Re-select the folder to scan your games; DualDex saves remain safe."
            hasStalePersisted ->
                "${scanDiagnostics.stalePersistedUris.size} previously opened ROM file(s) could not be read (deleted, moved, or permission revoked). Your saves remain intact."
            else -> null
        }

        if (message == null) {
            staleBannerCard.visibility = View.GONE
            return
        }

        staleBannerCard.visibility = View.VISIBLE
        staleBannerMessage.text = message
        stalePruneBtn.visibility = if (hasStalePersisted || hasUnreadable || transientContinueUri != null) {
            View.VISIBLE
        } else {
            View.GONE
        }
        staleChooseFolderBtn.visibility = if (folderRevoked) View.VISIBLE else View.GONE
        staleDismissBtn.visibility = if (transientAccessNotice != null) View.VISIBLE else View.GONE
    }

    private fun pruneStaleEntries() {
        val toPrune = LinkedHashSet<String>()
        toPrune.addAll(scanDiagnostics.stalePersistedUris)
        toPrune.addAll(unreadableUris)
        if (toPrune.isNotEmpty()) {
            libraryPrefs.prunePersistedRomUris(toPrune)
        }
        transientContinueUri?.let { uriStr ->
            if (settingsManager.lastPlayedRomUri == uriStr) {
                settingsManager.clearLastPlayedRom()
                updateResumeCard()
            }
        }
        unreadableUris.clear()
        transientAccessNotice = null
        transientContinueUri = null
        onRefreshRomsRequested?.invoke()
        renderStaleBanner()
        refilter()
    }

    fun updateResumeCard() {
        val lastTitle = settingsManager.lastPlayedRomTitle
        val lastUri = settingsManager.lastPlayedRomUri
        if (!lastUri.isNullOrBlank() && !lastTitle.isNullOrBlank()) {
            resumeCard.visibility = View.VISIBLE
            resumeGameLabel.text = lastTitle
            val rom = allRoms.firstOrNull { it.uri.toString() == lastUri }
            val meta = listOfNotNull(
                RomLibraryIndex.formatLastPlayed(libraryPrefs.lastPlayedAtMs(lastUri, rom?.sha256)),
                SystemDescriptor.fromFilename(rom?.fileName)?.displayName,
                rom?.profileName?.takeIf { it.isNotBlank() && it != lastTitle }
            ).joinToString(" · ")
            resumeMetaLabel.text = meta
            resumeMetaLabel.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
        } else {
            resumeCard.visibility = View.GONE
        }
    }

    fun updateFolderStatus() {
        updateOnboardingCard()
        folderStatusText.text = when {
            scanDiagnostics.folderAccessRevoked ->
                "ROM folder unavailable · re-select folder or refresh"
            settingsManager.romsFolderUri != null ->
                "ROM folder configured · ${allRoms.size} game${if (allRoms.size == 1) "" else "s"} found"
            allRoms.isNotEmpty() ->
                "${allRoms.size} game${if (allRoms.size == 1) "" else "s"} in library"
            else ->
                "Choose a ROM folder or open a ROM file to add games to your library."
        }
    }

    private fun renderPatchStatus(status: PatchFlow.Status) {
        patchButton.visibility = if (PatchFlow.pickPatchRequest != null) View.VISIBLE else View.GONE
        patchButton.isEnabled = status != PatchFlow.Status.Patching
        if (choosingPatchBase != status is PatchFlow.Status.ChooseBase) {
            choosingPatchBase = !choosingPatchBase
            renderRoms()
        }
        patchBanner.visibility = if (status == PatchFlow.Status.Idle) View.GONE else View.VISIBLE
        playPatchedButton.visibility = View.GONE
        playPatchedButton.setOnClickListener(null)
        cancelPatchButton.visibility = if (status is PatchFlow.Status.ChooseBase) View.VISIBLE else View.GONE
        patchMessage.text = when (status) {
            PatchFlow.Status.Idle -> ""
            PatchFlow.Status.Patching -> "Matching the base ROM and verifying the patch…"
            is PatchFlow.Status.ChooseBase ->
                "IPS patches don't say which ROM they are for, so DualDex can't check. Tap the base ROM for " +
                    "\"${status.patchName}\" in the list below. Your original ROM is not changed, but the wrong " +
                    "choice makes a broken game."
            is PatchFlow.Status.Failed -> status.reason
            is PatchFlow.Status.Saved -> {
                if (onPlayRomRequested != null) {
                    playPatchedButton.visibility = View.VISIBLE
                    val unsupported = status.compatibility.status == RomCompatibilityStatus.UNSUPPORTED
                    playPatchedButton.text = if (unsupported) "Play anyway" else "Play patched ROM"
                    playPatchedButton.setOnClickListener {
                        if (unsupported) libraryPrefs.acceptUnsupported(status.compatibility.sha256)
                        onPlayRomRequested.invoke(status.uri, status.fileName.substringBeforeLast('.'))
                    }
                }
                val location = if (status.linkedFolder == null) "DualDex storage" else "the ROM folder"
                val compatibility = status.compatibility
                val badge = RomCompatibilityMessages.badge(compatibility.status)
                val profile = compatibility.detectedProfile?.name?.let { " · $it" }.orEmpty()
                "Saved ${status.fileName} in $location\n$badge$profile\nSHA-256 ${compatibility.sha256}"
            }
        }
    }

    private fun refilter() = renderRoms()

    private fun updateFilter(next: LibraryFilterState) {
        filter = next
        renderFilterControls()
        renderRoms()
    }

    private fun renderFilterControls() {
        favoritesFilterBtn.text = if (filter.favoritesOnly) "★ Favorites only" else "☆ Favorites only"
        favoritesFilterBtn.isSelected = filter.favoritesOnly
        favoritesFilterBtn.contentDescription =
            "Show favorites only, ${if (filter.favoritesOnly) "on" else "off"}"
        sortBtn.text = "Sort: ${filter.sort.label}"
    }

    private fun displayTitle(rom: RomItem) = libraryPrefs.customName(rom.uri.toString()) ?: rom.title

    private fun renderRoms() {
        romsContainer.removeAllViews()
        val hidden = libraryPrefs.hidden()
        val favorites = libraryPrefs.favorites()
        val entriesByUri = allRoms.associateBy { it.uri.toString() }
        val annotatedAll = RomLibraryIndex.annotate(
            entries = allRoms.map { rom ->
                RomLibraryIndex.LibraryEntryInput(
                    title = displayTitle(rom),
                    fileName = rom.fileName,
                    uriString = rom.uri.toString(),
                    sizeFormatted = rom.sizeFormatted,
                    status = rom.status,
                    sha256 = rom.sha256,
                    profileName = rom.profileName
                )
            },
            lastPlayedLookup = { uriStr, sha -> libraryPrefs.lastPlayedAtMs(uriStr, sha) },
            isFavorite = { uriStr, sha -> RomLibraryIndex.isFavorite(favorites, uriStr, sha) }
        )

        val visible = if (showHidden) {
            annotatedAll
        } else {
            annotatedAll.filter { it.entry.uriString !in hidden }
        }
        val filtered = filter.apply(visible)

        if (filtered.isEmpty()) {
            val detail = if (allRoms.isEmpty()) {
                "Choose a ROM folder or open a ROM file to get started."
            } else {
                "Try a different search or filter."
            }
            romsContainer.addView(DualDexComponents.emptyState(context, "No games found", detail))
            return
        }

        filtered.forEachIndexed { index, annotated ->
            val rom = entriesByUri[annotated.entry.uriString] ?: return@forEachIndexed
            val uriStr = annotated.entry.uriString
            val isHidden = uriStr in hidden
            val isUnavailable = uriStr in unreadableUris

            val rowView = buildRomRowView(rom, annotated, isHidden, isUnavailable)
            romsContainer.addView(rowView)

            if (activeRowPanel?.targetUriString == uriStr) {
                romsContainer.addView(
                    buildInlineRowPanel(rom, activeRowPanel!!),
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = context.dp(DualDexTheme.Spacing.tight)
                        bottomMargin = context.dp(DualDexTheme.Spacing.compact)
                    }
                )
            }

            if (index < filtered.lastIndex) {
                romsContainer.addView(DualDexComponents.divider(context), LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    context.dp(DualDexTheme.Control.defaultStroke)
                ).apply {
                    marginStart = context.dp(DualDexTheme.Spacing.standard)
                    marginEnd = context.dp(DualDexTheme.Spacing.standard)
                })
            }
        }
    }

    private fun buildRomRowView(
        rom: RomItem,
        annotated: RomLibraryIndex.AnnotatedLibraryEntry,
        isHidden: Boolean,
        isUnavailable: Boolean
    ): LinearLayout {
        val title = annotated.entry.title
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact)
            )
            background = DualDexComponents.controlBackground(context, DualDexButtonStyle.GHOST, selected = false)
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            tag = annotated.entry.uriString
            contentDescription = "$title, ${annotated.compatibilityBadge}. " +
                if (choosingPatchBase) "Tap to use as the patch's base ROM." else "Tap to play, long-press for info and options."
            setOnClickListener {
                if (choosingPatchBase) PatchFlow.applyToBase(context, rom.uri, rom.fileName) else requestPlay(rom)
            }
            setOnLongClickListener {
                activeRowPanel = if (activeRowPanel?.targetUriString == annotated.entry.uriString) {
                    null
                } else {
                    InlineRowPanel.Actions(annotated.entry.uriString)
                }
                refilter()
                true
            }
        }

        if (rom.sha256.isNotEmpty()) {
            val cover = CoverArt.file(context, rom.sha256)
            if (cover.exists()) {
                BitmapFactory.decodeFile(cover.absolutePath)?.let { bmp ->
                    row.addView(ImageView(context).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = null
                    }, LayoutParams(context.dp(coverThumbDp), context.dp(coverThumbDp)).apply {
                        marginEnd = context.dp(DualDexTheme.Spacing.compact)
                    })
                }
            }
        }

        val textCol = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        textCol.addView(TextView(context).apply {
            text = title
            setTextColor(if (isUnavailable) DualDexTheme.Color.textDisabled else DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })

        // Compatibility badge + hack/version + Duplicate + Unavailable + Hidden tags
        val badgeParts = mutableListOf<String>()
        badgeParts += annotated.compatibilityBadge
        annotated.hackVersionLabel?.let { badgeParts += it }
        if (annotated.isDuplicate) badgeParts += "Duplicate"
        if (isUnavailable) badgeParts += "Unavailable"
        if (isHidden) badgeParts += "Hidden"

        val badgeColor = when {
            isUnavailable -> DualDexTheme.Color.danger
            rom.status == RomCompatibilityStatus.VERIFIED -> DualDexTheme.Color.success
            rom.status == RomCompatibilityStatus.RECOGNIZED_UNVERIFIED ||
                rom.status == RomCompatibilityStatus.COMMUNITY_UNVERIFIED -> DualDexTheme.Color.warning
            rom.status == RomCompatibilityStatus.UNSUPPORTED -> DualDexTheme.Color.textSecondary
            else -> DualDexTheme.Color.textSecondary
        }
        textCol.addView(TextView(context).apply {
            // The symbol repeats what the badge colour says.
            val trust = when (rom.status) {
                RomCompatibilityStatus.VERIFIED -> SemanticBadges.Trust.VERIFIED.symbol + " "
                RomCompatibilityStatus.RECOGNIZED_UNVERIFIED -> SemanticBadges.Trust.UNVERIFIED.symbol + " "
                else -> ""
            }
            text = trust + badgeParts.joinToString(" · ")
            setTextColor(badgeColor)
            textSize = DualDexTheme.Type.compact
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, context.dp(SecondaryScreensPassAResponsivePolicy.MICRO_GAP_DP), 0, 0)
        })

        val metaParts = mutableListOf(rom.fileName, rom.sizeFormatted)
        annotated.lastPlayedLabel?.let { metaParts += it }
        textCol.addView(TextView(context).apply {
            text = metaParts.joinToString(" · ")
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(SecondaryScreensPassAResponsivePolicy.MICRO_GAP_DP), 0, 0)
        })

        row.addView(textCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(context).apply {
            text = if (annotated.isFavorite) "★" else "☆"
            setTextColor(if (annotated.isFavorite) DualDexTheme.Color.accent else DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.chevron
            gravity = Gravity.CENTER
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            background = DualDexComponents.controlBackground(context, DualDexButtonStyle.GHOST, selected = false)
            contentDescription = if (annotated.isFavorite) "Remove $title from favorites" else "Add $title to favorites"
            setOnClickListener {
                libraryPrefs.setFavorite(annotated.entry.uriString, annotated.normalizedSha256, !annotated.isFavorite)
                refilter()
            }
        }, LayoutParams(context.dp(DualDexTheme.Spacing.touchTarget), context.dp(DualDexTheme.Spacing.touchTarget)))
        row.addView(TextView(context).apply {
            text = "›"
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.chevron
            gravity = Gravity.CENTER
            contentDescription = null
        }, LayoutParams(context.dp(DualDexTheme.Spacing.major), LayoutParams.MATCH_PARENT))
        return row
    }

    override val hasBackStep: Boolean get() = activeRowPanel != null

    override fun stepBack() {
        val origin = activeRowPanel?.targetUriString ?: return
        activeRowPanel = null
        refilter()
        romsContainer.findViewWithTag<View>(origin)?.requestFocus()
    }

    private fun buildInlineRowPanel(rom: RomItem, panel: InlineRowPanel): LinearLayout {
        val card = DualDexComponents.surfaceCard(context, elevated = true)
        val uriStr = rom.uri.toString()
        val title = displayTitle(rom)

        when (panel) {
            is InlineRowPanel.UnsupportedConfirm -> {
                card.addView(DualDexComponents.sectionTitle(context, "Play unverified ROM?"))
                card.addView(TextView(context).apply {
                    text = "DualDex doesn't recognize \"${rom.fileName}\". You can play it without companion data."
                    setTextColor(DualDexTheme.Color.textSecondary)
                    textSize = DualDexTheme.Type.meta
                    setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.standard))
                })
                card.addView(actionStrips.strip(
                    DualDexComponents.primaryButton(context, "Play anyway") {
                        activeRowPanel = null
                        if (rom.sha256.isNotEmpty()) libraryPrefs.acceptUnsupported(rom.sha256)
                        launchWithReadabilityCheck(rom.uri, title, isContinueTarget = false)
                    },
                    DualDexComponents.secondaryButton(context, "Cancel") {
                        activeRowPanel = null
                        refilter()
                    }
                ))
            }

            is InlineRowPanel.Actions -> {
                val hidden = libraryPrefs.isHidden(uriStr)
                card.addView(DualDexComponents.sectionTitle(context, title))

                val row1 = actionStrips.strip(
                    DualDexComponents.secondaryButton(context, "Info") {
                        loadRomInfoInline(rom)
                    },
                    DualDexComponents.secondaryButton(context, "Rename") {
                        activeRowPanel = InlineRowPanel.Rename(uriStr)
                        refilter()
                    },
                    DualDexComponents.secondaryButton(context, if (hidden) "Unhide" else "Hide") {
                        libraryPrefs.setHidden(uriStr, !hidden)
                        activeRowPanel = null
                        refilter()
                    }
                )
                card.addView(row1, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(DualDexTheme.Spacing.compact)
                })

                val row2Buttons = mutableListOf<View>()
                if (rom.sha256.isNotEmpty() && CoverArt.pickRequest != null) {
                    row2Buttons += DualDexComponents.secondaryButton(context, "Set cover") {
                        CoverArt.pickRequest?.invoke(rom.sha256)
                    }
                }
                if (rom.sha256.isNotEmpty()) {
                    row2Buttons += DualDexComponents.secondaryButton(context, "Fetch icon") {
                        startFetchIcon(rom)
                    }
                }
                if (uriStr in libraryPrefs.persistedRomUris()) {
                    row2Buttons += DualDexComponents.secondaryButton(context, "Forget") {
                        libraryPrefs.removePersistedRomUri(uriStr)
                        activeRowPanel = null
                        onRefreshRomsRequested?.invoke()
                        refilter()
                    }
                }
                row2Buttons += DualDexComponents.ghostControl(context, "Close") {
                    activeRowPanel = null
                    refilter()
                }
                val row2 = actionStrips.strip(*row2Buttons.toTypedArray())
                card.addView(row2, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(DualDexTheme.Spacing.compact)
                })
            }

            is InlineRowPanel.Rename -> {
                card.addView(DualDexComponents.sectionTitle(context, "Rename ROM"))
                val input = singleLineInput(rom.title).apply { setText(title) }
                card.addView(input, LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT
                ).apply { topMargin = context.dp(DualDexTheme.Spacing.compact) })
                val btnRow = actionStrips.strip(
                    DualDexComponents.primaryButton(context, "Save") {
                        val name = input.text.toString().trim()
                        libraryPrefs.setCustomName(uriStr, name.takeIf { it != rom.title })
                        activeRowPanel = null
                        refilter()
                    },
                    DualDexComponents.secondaryButton(context, "Reset") {
                        libraryPrefs.setCustomName(uriStr, null)
                        activeRowPanel = null
                        refilter()
                    },
                    DualDexComponents.ghostControl(context, "Cancel") {
                        activeRowPanel = InlineRowPanel.Actions(uriStr)
                        refilter()
                    }
                )
                card.addView(btnRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(DualDexTheme.Spacing.compact)
                })
            }

            is InlineRowPanel.SteamGridKey -> {
                card.addView(DualDexComponents.sectionTitle(context, "SteamGridDB API key"))
                card.addView(TextView(context).apply {
                    text = "Optional. Your own key from steamgriddb.com/profile/preferences/api. Stored only on this device."
                    setTextColor(DualDexTheme.Color.textSecondary)
                    textSize = DualDexTheme.Type.meta
                    setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
                })
                val input = singleLineInput("SteamGridDB API key")
                card.addView(input, LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    LayoutParams.WRAP_CONTENT
                ))
                val btnRow = actionStrips.strip(
                    DualDexComponents.primaryButton(context, "Save") {
                        libraryPrefs.steamGridDbKey = input.text.toString()
                        if (!libraryPrefs.steamGridDbKey.isNullOrBlank()) {
                            startFetchIcon(rom)
                        } else {
                            activeRowPanel = InlineRowPanel.Actions(uriStr)
                            refilter()
                        }
                    },
                    DualDexComponents.ghostControl(context, "Cancel") {
                        activeRowPanel = InlineRowPanel.Actions(uriStr)
                        refilter()
                    }
                )
                card.addView(btnRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = context.dp(DualDexTheme.Spacing.compact)
                })
            }

            is InlineRowPanel.Info -> {
                card.addView(DualDexComponents.sectionTitle(context, "$title — Info"))
                card.addView(TextView(context).apply {
                    text = if (panel.loading) "Reading ${rom.fileName}…" else panel.text
                    setTextColor(DualDexTheme.Color.textSecondary)
                    textSize = DualDexTheme.Type.meta
                    setTextIsSelectable(true)
                    setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
                })
                card.addView(DualDexComponents.ghostControl(context, "Close") {
                    activeRowPanel = null
                    refilter()
                }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
        return card
    }

    /** Single-line field that keeps a 48 dp target (set after `setSingleLine`, which resets lines). */
    private fun singleLineInput(hint: CharSequence): EditText =
        DualDexComponents.styledInput(context, hint).apply {
            setSingleLine(true)
            minHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
        }

    /** Adapts strips, padding, the Continue card and cover size before the children are measured. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        val fontScale = resources.configuration.fontScale
        val widthPx = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0
        else MeasureSpec.getSize(widthMeasureSpec)
        val widthDp = widthPx / density
        val heightDp = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) 0f
        else MeasureSpec.getSize(heightMeasureSpec) / density

        val shortPane = SecondaryScreensPassAResponsivePolicy.isShortPane(heightDp)
        if (shortPane != shortPanePadding) {
            shortPanePadding = shortPane
            setPadding(
                paddingLeft,
                context.dp(SecondaryScreensPassAResponsivePolicy.screenVerticalPaddingDp(heightDp)),
                paddingRight,
                paddingBottom
            )
        }

        val sideBySide = SecondaryScreensPassAResponsivePolicy.useSideBySideResumeCard(widthDp, heightDp, fontScale)
        if (sideBySide != sideBySideResume) {
            sideBySideResume = sideBySide
            applyResumeCardLayout(sideBySide)
        }

        val thumbDp = SecondaryScreensPassAResponsivePolicy.coverThumbSizeDp(widthDp, fontScale)
        if (thumbDp != coverThumbDp) {
            coverThumbDp = thumbDp
            // Rows are rebuilt outside the measure pass; the list is not laid out mid-rebuild.
            post { if (isAttachedToWindow) refilter() }
        }

        actionStrips.update(widthPx)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun applyResumeCardLayout(sideBySide: Boolean) {
        if (sideBySide) {
            resumeBody.orientation = HORIZONTAL
            resumeBody.gravity = Gravity.CENTER_VERTICAL
            resumeTextColumn.layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(DualDexTheme.Spacing.standard)
            }
            resumeButton.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        } else {
            resumeBody.orientation = VERTICAL
            resumeBody.gravity = Gravity.NO_GRAVITY
            resumeTextColumn.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            resumeButton.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
    }

    /** Unsupported (or uninspectable) ROMs need an inline one-time "add anyway?" confirmation. */
    private fun requestPlay(rom: RomItem) {
        val title = displayTitle(rom)
        val supported = rom.status != null && rom.status != RomCompatibilityStatus.UNSUPPORTED
        if (supported || (rom.sha256.isNotEmpty() && libraryPrefs.isUnsupportedAccepted(rom.sha256))) {
            launchWithReadabilityCheck(rom.uri, title, isContinueTarget = false)
            return
        }
        activeRowPanel = InlineRowPanel.UnsupportedConfirm(rom.uri.toString())
        refilter()
    }

    private fun launchWithReadabilityCheck(uri: Uri, title: String, isContinueTarget: Boolean) {
        val uriStr = uri.toString()
        val scope = viewScope
        if (scope == null) {
            onPlayRomRequested?.invoke(uri, title)
            return
        }
        scope.launch {
            val readable = withContext(Dispatchers.IO) {
                LibraryScanner.isRomUriReadable(context, uri)
            }
            if (!isActive || !isAttachedToWindow) return@launch
            if (readable) {
                unreadableUris.remove(uriStr)
                if (transientContinueUri == uriStr) {
                    transientContinueUri = null
                    transientAccessNotice = null
                }
                renderStaleBanner()
                onPlayRomRequested?.invoke(uri, title)
            } else {
                unreadableUris += uriStr
                if (isContinueTarget) {
                    transientContinueUri = uriStr
                    transientAccessNotice =
                        "Could not resume \"$title\": the ROM was deleted, moved, or folder permission was revoked. Your DualDex saves are preserved."
                } else {
                    transientContinueUri = null
                    transientAccessNotice =
                        "Could not open \"$title\": the ROM was deleted, moved, or permission was revoked. Refresh the library or prune stale entries; your DualDex saves are preserved."
                }
                renderStaleBanner()
                refilter()
            }
        }
    }

    private fun startFetchIcon(rom: RomItem) {
        val key = libraryPrefs.steamGridDbKey
        if (key.isNullOrBlank()) {
            activeRowPanel = InlineRowPanel.SteamGridKey(rom.uri.toString())
            refilter()
            return
        }
        val term = rom.profileName.ifBlank { displayTitle(rom) }
        viewScope?.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { CoverArt.fetchSteamGridDbIcon(context, rom.sha256, term, key) }
            }
            if (!isAttachedToWindow) return@launch
            result.onSuccess {
                activeRowPanel = null
                refilter()
            }.onFailure { err ->
                Log.w("DualDex", "Icon fetch failed: ${err.message}", err)
                Toast.makeText(
                    context,
                    UserFacingErrorMapper.fromThrowable(err, UserFacingErrorMapper.ErrorOperation.LIBRARY_ACTION),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun loadRomInfoInline(rom: RomItem) {
        val uriStr = rom.uri.toString()
        activeRowPanel = InlineRowPanel.Info(uriStr, loading = true, text = "")
        refilter()
        viewScope?.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { buildRomInfo(rom) }
            }
            if (!isAttachedToWindow) return@launch
            val text = result.getOrElse { err ->
                Log.w("DualDex", "Could not read ROM info: ${err.message}", err)
                if (err is FileNotFoundException || err is SecurityException) {
                    unreadableUris += uriStr
                    transientAccessNotice =
                        "Could not inspect \"${displayTitle(rom)}\": the file was deleted, moved, or permission was revoked."
                    renderStaleBanner()
                }
                UserFacingErrorMapper.fromThrowable(err, UserFacingErrorMapper.ErrorOperation.LOAD_ROM)
            }
            activeRowPanel = InlineRowPanel.Info(uriStr, loading = false, text = text)
            refilter()
        }
    }

    private fun buildRomInfo(rom: RomItem): String {
        val stream = context.contentResolver.openInputStream(rom.uri)
            ?: throw FileNotFoundException("ROM stream returned null")
        val (header, sums) = LibraryScanner.headerAndChecksums(stream)
        val profiles = CommunityManifestRegistry.withCommunityProfiles(ProfileLoader.loadProfilesFromAssets(context))
        val compatibility = RomHackDetector.detectCompatibilityFromBytes(
            header, sums.sha256, profiles, rom.fileName, sums.size
        )
        // The title/code fields sit at GBA header offsets and mean nothing for other systems.
        val h = sums.header?.takeIf { SystemDescriptor.fromFilename(rom.fileName)?.id == SystemId.GBA }
        val identity = RomIdentity.create(sums.sha256, displayTitle(rom))
        val saveDir = SaveStateManager.getInstance(context).canonicalRomDirPath(identity)
        val files = saveDir.listFiles()?.filter { it.length() > 0 }.orEmpty()
        val slots = files.mapNotNull { Regex("""slot_(\d+)\.state""").matchEntire(it.name)?.groupValues?.get(1)?.toInt() }.sorted()
        val backups = files.filter { it.name.endsWith(".bak") || ".backup" in it.name || ".pre-import-" in it.name }
        val resume = files.firstOrNull { it.name == "auto_resume.state" }
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        val lastPlayed = libraryPrefs.lastPlayedAtMs(rom.uri.toString(), sums.sha256)
            ?.let { RomLibraryIndex.formatLastPlayed(it) }
        return buildString {
            RomInfo.details(rom.fileName, sums, compatibility).rows().forEach { (label, value) ->
                appendLine("$label: $value")
            }
            h?.let {
                appendLine("Header: ${it.title} · ${it.gameCode} · maker ${it.makerCode} · revision ${it.revision}")
            }
            lastPlayed?.let { appendLine(it) }
            if (h != null) appendLine("Save chip: ${sums.saveType}")
            appendLine("Battery save: ${if (files.any { it.name == "battery.sav" }) "present" else "none"}")
            appendLine("State slots used: ${if (slots.isEmpty()) "none" else slots.joinToString()}")
            appendLine("Backups: ${if (backups.isEmpty()) "none" else backups.joinToString { it.name }}")
            append("Resume: ${resume?.let { "saved ${fmt.format(java.util.Date(it.lastModified()))}" } ?: "none"}")
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewScope?.cancel()
        viewScope = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope ->
            AppUpdater.onLibraryOpened(context, this)
            scope.launch {
                PatchFlow.status.collectLatest(::renderPatchStatus)
            }
            scope.launch {
                LibraryScanner.scanDiagnostics.collectLatest { diag ->
                    scanDiagnostics = diag
                    renderStaleBanner()
                    updateFolderStatus()
                }
            }
            scope.launch {
                viewModel.scannedRoms.collectLatest { roms ->
                    allRoms = roms
                    renderRoms()
                    updateResumeCard()
                    updateFolderStatus()
                }
            }
        }
        updateOnboardingCard()
        renderStaleBanner()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        viewScope?.cancel()
        viewScope = null
    }
}

/**
 * Button strips for one screen. Each strip shares a single equal-width row while every visible
 * button keeps a comfortable width, and otherwise wraps the buttons at their natural width so
 * nothing clips on narrow rails or at large font scales. Buttons keep their 48 dp minimum height
 * and grow with wrapped labels.
 */
internal class ResponsiveActionStrips(private val root: View) {
    // Strips inside rebuilt inline panels are dropped with their panel; weak keys let them go.
    private val strips = WeakHashMap<ChipFlowLayout, Unit>()

    fun strip(vararg buttons: View): ChipFlowLayout {
        val context = root.context
        val gap = context.dp(SecondaryScreensPassAResponsivePolicy.ACTION_GAP_DP)
        val vertical = context.dp(DualDexTheme.Spacing.tight)
        val strip = ChipFlowLayout(context, gap, gap)
        strip.equalWidthSingleRow = true
        buttons.forEach { button ->
            button.setPadding(button.paddingLeft, vertical, button.paddingRight, vertical)
            strip.addView(button)
        }
        strips[strip] = Unit
        return strip
    }

    /** Call from the owning screen's `onMeasure`, before `super`, with the screen's own width. */
    fun update(rootWidthPx: Int) {
        // UNSPECIFIED probes report 0; keep the current layout rather than flipping adapted strips.
        if (rootWidthPx <= 0) return
        val density = root.resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        val fontScale = root.resources.configuration.fontScale
        for (strip in strips.keys.toList()) {
            var insetPx = root.paddingLeft + root.paddingRight
            var ancestor: View? = strip.parent as? View
            while (ancestor != null && ancestor !== root) {
                insetPx += ancestor.paddingLeft + ancestor.paddingRight
                ancestor = ancestor.parent as? View
            }
            // Strips not (yet) attached under this root have no meaningful width budget.
            if (ancestor !== root) continue
            val visibleButtons = (0 until strip.childCount).count { strip.getChildAt(it).visibility != View.GONE }
            val availableDp = (rootWidthPx - insetPx) / density
            strip.equalWidthSingleRow = !SecondaryScreensPassAResponsivePolicy.shouldWrapActionStrip(
                availableDp,
                fontScale,
                visibleButtons
            )
        }
    }
}
