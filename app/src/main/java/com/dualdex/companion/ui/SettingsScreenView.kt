package com.dualdex.companion.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.dualdex.BuildInfo
import com.dualdex.BuildInfoFormatter
import com.dualdex.CompanionCapabilitiesSummary
import com.dualdex.DiagnosticsFormatter
import com.dualdex.DiagnosticsSnapshot
import com.dualdex.DisplayDescriptor
import com.dualdex.adaptive.ExternalMonitorRole
import com.dualdex.battle.BattleInteractionPolicy
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.CoreLocator
import com.dualdex.emulator.CoreProvenance
import com.dualdex.emulator.FloatingStickConfig
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.ShaderFilter
import com.dualdex.emulator.TouchLayoutEditorOverlayView
import com.dualdex.emulator.TouchVisualSkin
import com.dualdex.emulator.TurboCadence
import com.dualdex.emulator.TurboConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.dualdex.settings.AboutSectionSummary
import com.dualdex.settings.CompanionToggleShortcut
import com.dualdex.settings.ControllerMappingSummary
import com.dualdex.settings.RewindHotkey
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.TouchHapticMode
import com.dualdex.settings.TouchOverlayMode
import com.dualdex.settings.TriggerShortcutMode

/**
 * Redesigned Settings screen adhering to the Quiet Handheld Companion design system.
 * Groups settings logically (Display, Emulation, Save Storage, Preferences, Controls,
 * and About/Diagnostics) using neutral surfaces, segmented controls, and
 * density-independent spacing.
 */
class SettingsScreenView(
    context: Context,
    private val viewModel: CompanionViewModel,
    private val onShaderChanged: ((ShaderFilter) -> Unit)? = null,
    private val onSpeedChanged: ((Int) -> Unit)? = null,
    private val onStretchChanged: ((Boolean) -> Unit)? = null,
    private val onTabSelected: ((com.dualdex.companion.CompanionTab) -> Unit)? = null,
    private val onChooseSavesFolderRequested: (() -> Unit)? = null,
    private val onVisualStyleChanged: (() -> Unit)? = null
) : LinearLayout(context) {

    private val settingsManager = SettingsManager(context)
    private lateinit var syncAdaptiveSettings: () -> Unit
    private lateinit var syncTouchControlSettings: () -> Unit
    private lateinit var speedSegment: DualDexSegmentedControl
    private lateinit var triggerSegment: DualDexSegmentedControl
    private lateinit var abLayoutSegment: DualDexSegmentedControl
    private lateinit var triggerMappingValue: TextView
    private lateinit var abMappingValue: TextView
    private lateinit var rewindSegment: DualDexSegmentedControl
    private lateinit var rewindHotkeySegment: DualDexSegmentedControl
    private lateinit var rewindStatusText: TextView
    private lateinit var rewindMappingValue: TextView
    private lateinit var touchSegment: DualDexSegmentedControl
    private lateinit var touchDisclaimer: TextView
    private lateinit var coreAttributionTv: TextView
    private var viewScope: CoroutineScope? = null
    private val speedValues = listOf(1, 2, 3, 4)
    private val triggerModes = TriggerShortcutMode.values().toList()
    private val rewindHotkeys = RewindHotkey.values().toList()

    // Keeps the Emulation speed and L2/R2 mode controls in step with changes made by the controller shortcut.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> post { syncControllerSettings() } }

    private fun triggerMappingText(mode: TriggerShortcutMode) = ControllerMappingSummary.triggerMappingText(mode)

    private fun rewindMappingText(): String {
        val policy = viewModel.coreCoordinator.raHardcorePolicy
        return when {
            !policy.mayUseRewind -> "Locked (RA Hardcore)"
            !settingsManager.isRewindEnabled -> "Off"
            else -> settingsManager.rewindHotkey.label
        }
    }

    private fun syncControllerSettings() {
        syncAdaptiveSettings()
        syncTouchControlSettings()
        speedSegment.setSelectedIndex(speedValues.indexOf(settingsManager.fastForwardMultiplier).coerceAtLeast(0))
        val mode = settingsManager.triggerShortcutMode
        triggerSegment.setSelectedIndex(triggerModes.indexOf(mode))
        triggerMappingValue.text = triggerMappingText(mode)
        val swapped = settingsManager.swapAB
        abLayoutSegment.setSelectedIndex(if (swapped) 1 else 0)
        abMappingValue.text = ControllerMappingSummary.abMappingText(swapped)
        syncHardcoreAndPolicyStatus()
    }

    private fun syncHardcoreAndPolicyStatus() {
        val policy = viewModel.coreCoordinator.raHardcorePolicy
        val rewindAllowed = policy.mayUseRewind
        val rewindOn = rewindAllowed && settingsManager.isRewindEnabled
        val hk = settingsManager.rewindHotkey

        rewindSegment.setSelectedIndex(if (rewindOn) 1 else 0)
        rewindSegment.alpha = if (rewindAllowed) 1.0f else 0.5f
        rewindHotkeySegment.setSelectedIndex(rewindHotkeys.indexOf(hk).coerceAtLeast(0))
        rewindHotkeySegment.alpha = if (rewindAllowed) 1.0f else 0.5f
        rewindMappingValue.text = rewindMappingText()
        syncTouchControlSettings()

        if (!rewindAllowed) {
            rewindStatusText.text = "Locked by RetroAchievements Hardcore mode — Rewind is disabled and history is cleared."
            rewindStatusText.setTextColor(DualDexTheme.Color.warning)
        } else if (rewindOn) {
            val l2Note = if (hk == RewindHotkey.L2) " (L2 overrides L2/R2 trigger shortcut)" else ""
            rewindStatusText.text = "Captures compressed states in RAM every 0.5s (32 MiB cap) · Hotkey: ${hk.label}$l2Note."
            rewindStatusText.setTextColor(DualDexTheme.Color.textSecondary)
        } else {
            rewindStatusText.text = "Off — no RAM snapshots buffered."
            rewindStatusText.setTextColor(DualDexTheme.Color.textSecondary)
        }

        val interactiveAllowed = policy.mayUseInteractiveBattleControls
        touchSegment.setSelectedIndex(if (settingsManager.isInteractiveBattleControlsEnabled) 1 else 0)
        touchSegment.alpha = if (interactiveAllowed) 1.0f else 0.5f
        val trust = viewModel.runtimeRomTrust.value
        when {
            !interactiveAllowed -> {
                touchDisclaimer.text = "Blocked by RetroAchievements Hardcore mode — interactive battle controls stay read-only."
                touchDisclaimer.setTextColor(DualDexTheme.Color.warning)
            }
            trust.hasActiveRom && !trust.exactRuntimeVerified -> {
                touchDisclaimer.text = "Current ROM is unverified — interactive battle controls stay read-only."
                touchDisclaimer.setTextColor(DualDexTheme.Color.textSecondary)
            }
            else -> {
                touchDisclaimer.text = "Allows verified touch controls in singles battles on exact-verified supported ROMs (Heart & Soul 2.0.5 move selection, and verified vanilla FireRed/Emerald when battle UI state is available). All other ROMs stay read-only."
                touchDisclaimer.setTextColor(DualDexTheme.Color.textDisabled)
            }
        }
    }

    private fun runSessionAction(ok: String, failed: String, action: () -> Boolean) {
        CoroutineScope(Dispatchers.IO).launch {
            val success = try { action() } catch (e: Exception) { false }
            withContext(Dispatchers.Main) { Toast.makeText(context, if (success) ok else failed, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun collectDisplayDescriptors(): List<DisplayDescriptor> {
        val dm = ((context.applicationContext ?: context).getSystemService(Context.DISPLAY_SERVICE)) as? DisplayManager
            ?: return emptyList()
        val presentationDisplays = try {
            dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        } catch (_: Throwable) {
            emptyArray()
        }
        val presentationIds = presentationDisplays.map { it.displayId }.toSet()
        val displaysById = LinkedHashMap<Int, Display>()
        val rawAllDisplays = try {
            dm.displays ?: emptyArray()
        } catch (_: Throwable) {
            emptyArray()
        }
        for (d in rawAllDisplays) {
            displaysById[d.displayId] = d
        }
        for (d in presentationDisplays) {
            displaysById.putIfAbsent(d.displayId, d)
        }
        return displaysById.values.map { display ->
            val mode = runCatching { display.mode }.getOrNull()
            val (widthPx, heightPx) = if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
                mode.physicalWidth to mode.physicalHeight
            } else {
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                runCatching { display.getRealMetrics(metrics) }
                metrics.widthPixels to metrics.heightPixels
            }
            DisplayDescriptor(
                displayId = display.displayId,
                isPresentationCategory = display.displayId in presentationIds,
                isDefaultDisplay = display.displayId == Display.DEFAULT_DISPLAY,
                widthPx = widthPx,
                heightPx = heightPx
            )
        }
    }

    private val coreCacheLock = Any()
    private var cachedCoreKey: String? = null
    private var cachedCoreSummary: String? = null

    private fun resolveCoreVersionSummary(coreFile: java.io.File?, cpuAbi: String): String {
        val key = if (coreFile != null && coreFile.isFile) {
            "${coreFile.absolutePath}|${coreFile.length()}|${coreFile.lastModified()}|$cpuAbi"
        } else {
            "missing|$cpuAbi"
        }
        synchronized(coreCacheLock) {
            val existing = cachedCoreSummary
            if (cachedCoreKey == key && existing != null) {
                return existing
            }
        }
        val computed = CoreProvenance.diagnosticsSummaryForFile(coreFile, cpuAbi)
        synchronized(coreCacheLock) {
            cachedCoreKey = key
            cachedCoreSummary = computed
        }
        return computed
    }

    private fun openExternalHttpsLink(url: String) {
        if (!AboutSectionSummary.isAllowedExternalUrl(url)) {
            Toast.makeText(context, "Unsupported external link", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.onFailure {
            Toast.makeText(context, "No web browser app available to open link", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildDiagnosticsSnapshot(): DiagnosticsSnapshot {
        val identity = viewModel.activeRomIdentity.value?.takeIf { it.isValid }
        val trust = viewModel.runtimeRomTrust.value
        val profile = viewModel.activeProfile.value
        val hasActiveRom = identity != null
        val cpuAbi = Build.SUPPORTED_ABIS?.firstOrNull().orEmpty().ifBlank { "unknown" }
        val locatedCoreFile = CoreLocator.locate(context.applicationInfo?.nativeLibraryDir)
        val romTitle = if (hasActiveRom) {
            DiagnosticsFormatter.selectSafeRomTitle(
                headerTitle = viewModel.activeRomHeaderTitle.value,
                profileId = profile.id,
                profileName = profile.name,
                compatibilityStatus = trust.activeStatus
            )
        } else {
            null
        }

        return DiagnosticsSnapshot(
            versionName = BuildInfo.versionName,
            versionCode = BuildInfo.versionCode,
            buildType = BuildInfo.buildType,
            androidRelease = Build.VERSION.RELEASE ?: "unknown",
            androidSdkInt = Build.VERSION.SDK_INT,
            deviceManufacturer = Build.MANUFACTURER ?: "unknown",
            deviceModel = Build.MODEL ?: "unknown",
            cpuAbi = cpuAbi,
            displays = collectDisplayDescriptors(),
            activeRomSha256 = identity?.sha256,
            activeProfileId = if (hasActiveRom) profile.id else null,
            activeProfileName = if (hasActiveRom) profile.name else null,
            compatibilityStatus = if (hasActiveRom) trust.activeStatus else null,
            exactRuntimeVerified = hasActiveRom && trust.exactRuntimeVerified,
            engine = if (hasActiveRom) profile.engine else null,
            baseGame = if (hasActiveRom) profile.baseGame else null,
            capabilities = CompanionCapabilitiesSummary(
                liveMemoryRead = trust.mayReadLiveMemory,
                battleStateRead = trust.mayReadBattleState,
                interactiveBattleControls = BattleInteractionPolicy.isInteractiveVerified(profile, trust) &&
                    viewModel.isInteractiveBattleControlsEnabled.value,
                battleAutoOpen = viewModel.isBattleAutoOpenEnabled.value,
                smartFastForward = settingsManager.isSmartFastForwardEnabled,
                moveTileDamage = viewModel.isMoveTileDamageShown.value,
                moveTileEffectiveness = viewModel.isMoveTileEffectivenessShown.value
            ),
            coreVersion = resolveCoreVersionSummary(locatedCoreFile, cpuAbi),
            activeRomTitle = romTitle
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        settingsManager.registerChangeListener(prefsListener)
        viewScope?.cancel()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        viewScope = scope
        scope.launch { viewModel.coreCoordinator.raHardcoreChanges.collectLatest { syncHardcoreAndPolicyStatus() } }
        scope.launch { viewModel.runtimeRomTrust.collectLatest { syncHardcoreAndPolicyStatus() } }
        scope.launch {
            val cpuAbi = Build.SUPPORTED_ABIS?.firstOrNull().orEmpty().ifBlank { "unknown" }
            val nativeLibDir = context.applicationInfo?.nativeLibraryDir
            val resolved = withContext(Dispatchers.IO) {
                resolveCoreVersionSummary(CoreLocator.locate(nativeLibDir), cpuAbi)
            }
            coreAttributionTv.text = AboutSectionSummary.build(
                versionName = BuildInfo.versionName,
                versionCode = BuildInfo.versionCode,
                buildType = BuildInfo.buildType,
                coreSummary = resolved
            ).coreAttributionLine
        }
        syncControllerSettings()
    }

    override fun onDetachedFromWindow() {
        viewScope?.cancel()
        viewScope = null
        settingsManager.unregisterChangeListener(prefsListener)
        super.onDetachedFromWindow()
    }

    private fun addCaption(card: LinearLayout, label: String): TextView = TextView(context).apply {
        text = label
        textSize = DualDexTheme.Type.meta
        setTextColor(DualDexTheme.Color.textSecondary)
        setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
        card.addView(this)
    }

    /** A titled segmented control that is inert while settings are read-only. */
    private fun addSegment(
        card: LinearLayout, title: String, labels: List<String>, select: (Int) -> Unit
    ): DualDexSegmentedControl {
        val writable = !settingsManager.isSchemaReadOnly
        addCaption(card, title)
        val control = DualDexComponents.segmentedControl(context, labels) { index ->
            if (writable) select(index)
        }
        control.isEnabled = writable
        for (i in labels.indices) {
            control.getChildAt(i).apply {
                isEnabled = writable
                contentDescription = "$title, ${labels[i]}"
                setPadding(0, 0, 0, 0)
            }
        }
        card.addView(control)
        return control
    }

    private fun buildTouchControlsCard(): LinearLayout {
        val writable = !settingsManager.isSchemaReadOnly
        val pad = context.dp(DualDexTheme.Spacing.compact)
        val card = DualDexComponents.surfaceCard(context).apply {
            setPadding(pad, paddingTop, pad, paddingBottom)
            addView(DualDexComponents.sectionTitle(context, "Touch Controls"))
        }
        fun action(button: TextView) {
            button.isEnabled = writable
            card.addView(button, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = pad })
        }

        action(DualDexComponents.primaryButton(context, "Customize Layout…") {
            TouchLayoutEditorOverlayView.requestOpen?.invoke()
        })
        addCaption(card, "Move, resize and fade each control over the game. Layouts are saved per console and screen shape.")

        val skins = TouchVisualSkin.values().toList()
        val skin = addSegment(card, "Skin", skins.map { it.label }) { settingsManager.touchVisualSkin = skins[it] }

        val stick = addSegment(card, "Floating Thumbstick", listOf("Off (D-Pad)", "On")) {
            settingsManager.isFloatingStickEnabled = it == 1
        }
        val biases = listOf(0f, 0.3f, FloatingStickConfig.DEFAULT_DIAGONAL_BIAS, 0.7f)
        val diagonals = addSegment(card, "Thumbstick Diagonals", listOf("4-Way", "Narrow", "Even", "Wide")) {
            settingsManager.floatingStickDiagonalBias = biases[it]
        }

        addCaption(card, "Turbo Buttons (hold to auto-fire)")
        val turboRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val turboButtons = TurboConfig.ELIGIBLE.map { (label, bit) ->
            DualDexComponents.smallButton(context, label) {
                val turbo = settingsManager.touchTurbo
                settingsManager.touchTurbo = turbo.copy(buttons = turbo.buttons xor bit)
                syncTouchControlSettings()
            }.also {
                it.isEnabled = writable
                turboRow.addView(it, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        card.addView(turboRow)
        val cadences = TurboCadence.values().reversed()
        val cadence = addSegment(card, "Turbo Speed", cadences.map { it.label }) {
            settingsManager.touchTurbo = settingsManager.touchTurbo.copy(cadence = cadences[it])
        }
        val turboStatus = addCaption(card, "")

        val haptics = TouchHapticMode.values().toList()
        val haptic = addSegment(card, "Haptic Feedback", haptics.map { it.label }) {
            settingsManager.touchHapticMode = haptics[it]
        }
        val autoHide = addSegment(card, "Auto-Hide on Gamepad", listOf("On (Default)", "Off")) {
            settingsManager.isTouchAutoHideOnGamepad = it == 0
        }
        addCaption(card, "In Auto mode, controls fade out when a gamepad is used and return when you touch the game.")

        syncTouchControlSettings = {
            skin.setSelectedIndex(skins.indexOf(settingsManager.touchVisualSkin))
            stick.setSelectedIndex(if (settingsManager.isFloatingStickEnabled) 1 else 0)
            val bias = settingsManager.floatingStickDiagonalBias
            diagonals.setSelectedIndex(biases.indices.minByOrNull { kotlin.math.abs(biases[it] - bias) } ?: 2)
            val turbo = settingsManager.touchTurbo
            turboButtons.forEachIndexed { i, button ->
                val (label, bit) = TurboConfig.ELIGIBLE[i]
                val on = turbo.buttons and bit != 0
                button.isSelected = on
                button.background = DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, on)
                button.contentDescription = "Turbo $label, ${if (on) "on" else "off"}"
            }
            cadence.setSelectedIndex(cadences.indexOf(turbo.cadence))
            val locked = turbo.effective(viewModel.coreCoordinator.raHardcorePolicy.isHardcoreActive) != turbo
            turboStatus.text = if (locked) "Paused by RetroAchievements Hardcore mode — turbo buttons act as normal buttons."
                else "Applies to on-screen buttons only."
            turboStatus.setTextColor(if (locked) DualDexTheme.Color.warning else DualDexTheme.Color.textSecondary)
            haptic.setSelectedIndex(haptics.indexOf(settingsManager.touchHapticMode))
            autoHide.setSelectedIndex(if (settingsManager.isTouchAutoHideOnGamepad) 0 else 1)
        }
        syncTouchControlSettings()

        action(DualDexComponents.secondaryButton(context, "Reset All Layouts") {
            DualDexComponents.confirm(
                context, "Reset all touch layouts?",
                "Every console and screen shape returns to its default control positions.",
                "Reset", owner = this
            ) {
                settingsManager.resetAllTouchLayouts()
                Toast.makeText(context, "Touch layouts reset", Toast.LENGTH_SHORT).show()
            }
        })
        if (!writable) card.alpha = 0.6f
        return card
    }

    private fun buildAdaptiveCard(): LinearLayout {
        val model = AdaptiveSettingsDisplayModel
        val writable = !settingsManager.isSchemaReadOnly
        val pad = context.dp(DualDexTheme.Spacing.compact)
        val card = DualDexComponents.surfaceCard(context).apply {
            setPadding(pad, paddingTop, pad, paddingBottom)
            addView(DualDexComponents.sectionTitle(context, "Adaptive Display & Touch"))
        }

        fun caption(label: String) = addCaption(card, label)
        fun segment(title: String, labels: List<String>, select: (Int) -> Unit) = addSegment(card, title, labels, select)

        val layoutPicker = DualDexComponents.secondaryButton(context, "") {
            if (writable) {
                DualDexComponents.showChoicePicker(
                    this, "Layout Override", model.layouts, settingsManager.userLayoutOverride, model::layoutLabel
                ) { layout ->
                    settingsManager.userLayoutOverride = layout
                    syncAdaptiveSettings()
                }
            }
        }
        layoutPicker.isEnabled = writable
        card.addView(layoutPicker, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = pad
        })

        val roles = ExternalMonitorRole.entries
        val monitor = segment("External Monitor Role", roles.map(model::monitorLabel)) {
            settingsManager.externalMonitorRole = roles[it]
        }
        caption("Applies to external HDMI/USB-C/DeX monitors; built-in handheld displays stay Companion.")

        val modes = listOf(TouchOverlayMode.AUTO, TouchOverlayMode.ALWAYS, TouchOverlayMode.NEVER, TouchOverlayMode.HYBRID)
        val touch = segment("Touch Controls Mode", listOf("Auto", "Always", "Off", "Hybrid")) {
            settingsManager.touchOverlayMode = modes[it]
        }
        val scale = segment("Touch Controls Scale", model.scaleSteps.map(model::percentLabel)) {
            settingsManager.touchControlsScale = model.scaleSteps[it]
        }
        val opacity = segment("Touch Controls Opacity", model.opacitySteps.map(model::percentLabel)) {
            settingsManager.touchControlsOpacity = model.opacitySteps[it]
        }
        val shortcuts = CompanionToggleShortcut.entries
        val shortcut = segment("Companion Toggle Shortcut", shortcuts.map(model::shortcutLabel)) {
            settingsManager.companionToggleShortcut = shortcuts[it]
        }
        val pause = segment("Auto-Pause on Modal Overlay", listOf("On (Default)", "Off")) {
            settingsManager.isAutoPauseOnModalOverlayEnabled = it == 0
        }
        caption("Pauses gameplay when a full-screen modal sheet covers >50% of video; docked rails stay live.")

        syncAdaptiveSettings = {
            layoutPicker.text = "Layout Override: ${model.layoutLabel(settingsManager.userLayoutOverride)} ▾"
            monitor.setSelectedIndex(roles.indexOf(settingsManager.externalMonitorRole))
            touch.setSelectedIndex(modes.indexOf(settingsManager.touchOverlayMode))
            scale.setSelectedIndex(model.scaleIndex(settingsManager.touchControlsScale))
            opacity.setSelectedIndex(model.opacityIndex(settingsManager.touchControlsOpacity))
            shortcut.setSelectedIndex(shortcuts.indexOf(settingsManager.companionToggleShortcut))
            pause.setSelectedIndex(if (settingsManager.isAutoPauseOnModalOverlayEnabled) 0 else 1)
        }
        syncAdaptiveSettings()

        val reset = DualDexComponents.secondaryButton(context, "Reset Adaptive Defaults") {
            if (writable) {
                settingsManager.resetAdaptiveDefaults()
                syncAdaptiveSettings()
                Toast.makeText(context, "Adaptive display & touch defaults restored", Toast.LENGTH_SHORT).show()
            }
        }
        reset.isEnabled = writable
        card.addView(reset, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = pad
        })
        if (!writable) card.alpha = 0.6f
        return card
    }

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
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.major))
        }
        scroll.addView(content)
        addView(scroll)

        // 1. Screen Title
        content.addView(
            DualDexComponents.screenTitle(context, "Settings"),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(DualDexTheme.Spacing.section)
            }
        )

        // 2. Display Section
        val displayCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "Display"))

            addView(TextView(context).apply {
                text = "Companion Style"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            val styles = listOf(CompanionVisualStyle.NAVIGATOR, CompanionVisualStyle.QUIET_HANDHELD)
            addView(DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Navigator", "Classic"),
                initialIndex = styles.indexOf(settingsManager.companionVisualStyle).coerceAtLeast(0),
                onItemSelected = { idx ->
                    val chosen = styles[idx]
                    if (chosen != DualDexTheme.style) {
                        settingsManager.companionVisualStyle = chosen
                        DualDexTheme.style = chosen
                        // The host rebuilds the companion shell; post so this click finishes first.
                        post { onVisualStyleChanged?.invoke() }
                    }
                }
            ))
            addView(TextView(context).apply {
                text = "Navigator is the device-style companion; Classic is the original neutral theme."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.standard))
            })

            // Shader Filter
            val filterLabel = TextView(context).apply {
                text = "Shader Filter"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
            }
            addView(filterLabel)

            val filters = ShaderFilter.values()
            val filterNames = filters.map { filter ->
                when (filter) {
                    ShaderFilter.NEAREST -> "Nearest"
                    ShaderFilter.SHARP_BILINEAR -> "Bilinear"
                    ShaderFilter.LCD_GRID -> "LCD Grid"
                    ShaderFilter.CRT_SCANLINE -> "Scanlines"
                }
            }
            val curFilter = settingsManager.shaderFilter
            val initialFilterIdx = filters.indexOf(curFilter).coerceAtLeast(0)

            val shaderDescView = TextView(context).apply {
                text = "${curFilter.displayName} · ${curFilter.description}"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.standard))
            }

            val shaderSegment = DualDexComponents.segmentedControl(
                context = context,
                items = filterNames,
                initialIndex = initialFilterIdx,
                onItemSelected = { idx ->
                    val chosen = filters[idx]
                    settingsManager.shaderFilter = chosen
                    onShaderChanged?.invoke(chosen)
                    shaderDescView.text = "${chosen.displayName} · ${chosen.description}"
                }
            )
            addView(shaderSegment)
            addView(shaderDescView)

            // Aspect Ratio / Scaling
            val aspectLabel = TextView(context).apply {
                text = "Aspect Ratio"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.tight))
            }
            addView(aspectLabel)

            val isStretch = settingsManager.isStretchToFitEnabled
            val aspectSegment = DualDexComponents.segmentedControl(
                context = context,
                items = listOf("3:2 Standard (Letterbox)", "Stretch to Fill"),
                initialIndex = if (isStretch) 1 else 0,
                onItemSelected = { idx ->
                    val stretch = (idx == 1)
                    settingsManager.isStretchToFitEnabled = stretch
                    onStretchChanged?.invoke(stretch)
                }
            )
            addView(aspectSegment)
        }
        content.addView(displayCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        content.addView(buildAdaptiveCard(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        content.addView(buildTouchControlsCard(), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 3. Emulation Section
        val emulationCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "Emulation"))

            val speedLabel = TextView(context).apply {
                text = "Fast-Forward Speed"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
            }
            addView(speedLabel)

            val speeds = listOf(1, 2, 3, 4)
            val speedLabels = listOf("1x Normal", "2x Fast", "3x Turbo", "4x Max")
            val currentSpeed = settingsManager.fastForwardMultiplier
            val initialSpeedIdx = speeds.indexOf(currentSpeed).coerceIn(0, speeds.size - 1)

            speedSegment = DualDexComponents.segmentedControl(
                context = context,
                items = speedLabels,
                initialIndex = initialSpeedIdx,
                onItemSelected = { idx ->
                    val chosen = speeds[idx]
                    settingsManager.fastForwardMultiplier = chosen
                    onSpeedChanged?.invoke(chosen)
                }
            )
            addView(speedSegment)

            addView(TextView(context).apply {
                text = "Smart Fast-Forward (experimental: menus at 1x, battles stay fast)"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            addView(DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Off", "On"),
                initialIndex = if (settingsManager.isSmartFastForwardEnabled) 1 else 0,
                onItemSelected = { idx -> settingsManager.isSmartFastForwardEnabled = idx == 1 }
            ))

            addView(TextView(context).apply {
                text = "Rewind (In-Memory Snapshots)"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.standard), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            rewindSegment = DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Off", "On"),
                initialIndex = if (viewModel.coreCoordinator.raHardcorePolicy.mayUseRewind && settingsManager.isRewindEnabled) 1 else 0,
                onItemSelected = { idx ->
                    val wantOn = (idx == 1)
                    if (wantOn && !viewModel.coreCoordinator.raHardcorePolicy.mayUseRewind) {
                        rewindSegment.setSelectedIndex(0)
                        syncHardcoreAndPolicyStatus()
                        Toast.makeText(
                            context,
                            "Rewind is locked while RetroAchievements Hardcore is active",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        settingsManager.isRewindEnabled = wantOn
                        // The retained synchronizer may hold this reader: capture the settings
                        // (SharedPreferences only, no Context), never this view.
                        val prefs = settingsManager
                        viewModel.syncRewindEnabled { prefs.isRewindEnabled }
                        syncHardcoreAndPolicyStatus()
                    }
                }
            )
            addView(rewindSegment)

            addView(TextView(context).apply {
                text = "Rewind Hotkey"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            rewindHotkeySegment = DualDexComponents.segmentedControl(
                context = context,
                items = rewindHotkeys.map { it.label },
                initialIndex = rewindHotkeys.indexOf(settingsManager.rewindHotkey).coerceAtLeast(0),
                onItemSelected = { idx ->
                    settingsManager.rewindHotkey = rewindHotkeys[idx]
                    syncHardcoreAndPolicyStatus()
                }
            )
            addView(rewindHotkeySegment)

            rewindStatusText = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            }
            addView(rewindStatusText)
        }
        content.addView(emulationCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 3b. Game session: restart / close (#153), both confirmed and both flush the battery save first.
        val sessionCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "Game"))
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                addView(DualDexComponents.secondaryButton(context, "Restart Game") {
                    val identity = viewModel.activeRomIdentity.value?.takeIf { it.isValid } ?: return@secondaryButton
                    DualDexComponents.confirm(context, "Restart game?",
                        "The cartridge save is written first. Progress since your last in-game save is lost.",
                        "Restart",
                        owner = this@SettingsScreenView,
                        isCurrent = { viewModel.activeRomIdentity.value?.sha256.equals(identity.sha256, ignoreCase = true) }) {
                        runSessionAction("Game restarted", "Restart refused: could not write the cartridge save") {
                            SaveStateManager.getInstance(context).restartGame(identity)
                        }
                    }
                }, LayoutParams(0, context.dp(DualDexTheme.Spacing.touchTarget), 1f).apply {
                    marginEnd = context.dp(DualDexTheme.Spacing.compact)
                })
                addView(DualDexComponents.destructiveButton(context, "Close Game") {
                    val identity = viewModel.activeRomIdentity.value?.takeIf { it.isValid } ?: return@destructiveButton
                    DualDexComponents.confirm(context, "Close game?",
                        "The cartridge save and a resume state are written, then the game is unloaded. " +
                            "Opening it again resumes where you left off.",
                        "Close",
                        owner = this@SettingsScreenView,
                        isCurrent = { viewModel.activeRomIdentity.value?.sha256.equals(identity.sha256, ignoreCase = true) }) {
                        runSessionAction("Game closed", "Close refused: could not write the cartridge save") {
                            SaveStateManager.getInstance(context).closeGame(
                                identity,
                                pauseEmulation = { viewModel.stopPolling(); viewModel.pauseEmulation() },
                                resumeEmulation = { viewModel.resumeEmulation(); viewModel.startPolling(100L) }
                            ).also { ok -> if (ok) post { viewModel.clearRomSession() } }
                        }
                    }
                }, LayoutParams(0, context.dp(DualDexTheme.Spacing.touchTarget), 1f))
            }
            addView(row)
            addView(TextView(context).apply {
                text = "Resume on launch (boot into the newest save state newer than the cartridge save)"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            addView(DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Off", "On"),
                initialIndex = if (settingsManager.isBootResumeEnabled) 1 else 0,
                onItemSelected = { idx -> settingsManager.isBootResumeEnabled = idx == 1 }
            ))
        }
        content.addView(sessionCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 4. Save Storage Section
        val storageCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "Save Storage"))

            val desc = TextView(context).apply {
                text = "DualDex saves directly to private internal storage. You can optionally mirror saves to a shared folder (such as Documents) to sync saves with PC or other devices."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(desc)

            val storageDescView = TextView(context).apply {
                val current = settingsManager.savesFolderUri
                text = if (!current.isNullOrBlank()) "Active Location: Custom Shared Folder" else "Active Location: Internal App Storage (Private)"
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.body
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.standard))
            }
            addView(storageDescView)

            val btnRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                val pickFolderBtn = DualDexComponents.secondaryButton(context, "Choose Folder") {
                    onChooseSavesFolderRequested?.invoke()
                }
                addView(pickFolderBtn, LayoutParams(0, context.dp(DualDexTheme.Spacing.touchTarget), 1f).apply {
                    marginEnd = context.dp(DualDexTheme.Spacing.compact)
                })

                val resetBtn = DualDexComponents.ghostControl(context, "Reset to Internal") {
                    settingsManager.savesFolderUri = null
                    storageDescView.text = "Active Location: Internal App Storage (Private)"
                    Toast.makeText(context, "Reset saves storage to internal app storage", Toast.LENGTH_SHORT).show()
                }
                addView(resetBtn, LayoutParams(0, context.dp(DualDexTheme.Spacing.touchTarget), 1f))
            }
            addView(btnRow)
        }
        content.addView(storageCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 5. Preferences & Experimental Section
        val preferencesCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "Preferences"))

            // Battle Console Auto-Open
            val autoOpenLabel = TextView(context).apply {
                text = "Auto-Open Battle Console on Battle Start"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
            }
            addView(autoOpenLabel)

            val isAutoOpen = settingsManager.isBattleAutoOpenEnabled
            val autoOpenSegment = DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Off", "On"),
                initialIndex = if (isAutoOpen) 1 else 0,
                onItemSelected = { idx ->
                    val enabled = (idx == 1)
                    settingsManager.isBattleAutoOpenEnabled = enabled
                    viewModel.setBattleAutoOpenEnabled(enabled)
                    Toast.makeText(
                        context,
                        if (enabled) "Battle Console will open when battle starts" else "Auto-open disabled",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
            addView(autoOpenSegment)

            addView(TextView(context).apply {
                text = "Status Bar Above Game"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.standard), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            addView(DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Off", "On"),
                initialIndex = if (settingsManager.isGameStatusBarEnabled) 1 else 0,
                onItemSelected = { idx -> settingsManager.isGameStatusBarEnabled = idx == 1 }
            ))

            // Battle move tiles: optional damage % and effectiveness lines
            addView(TextView(context).apply {
                text = "Move Tiles: Damage %"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.standard), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            addView(DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Off", "On"),
                initialIndex = if (settingsManager.isMoveTileDamageShown) 1 else 0,
                onItemSelected = { idx ->
                    settingsManager.isMoveTileDamageShown = idx == 1
                    viewModel.setMoveTileDamageShown(idx == 1)
                }
            ))

            addView(TextView(context).apply {
                text = "Move Tiles: Effectiveness"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.standard), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            addView(DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Off", "On"),
                initialIndex = if (settingsManager.isMoveTileEffectivenessShown) 1 else 0,
                onItemSelected = { idx ->
                    settingsManager.isMoveTileEffectivenessShown = idx == 1
                    viewModel.setMoveTileEffectivenessShown(idx == 1)
                }
            ))

            // Interactive Touch Controls
            val touchControlsLabel = TextView(context).apply {
                text = "Interactive Touch Controls (Experimental)"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.standard), 0, context.dp(DualDexTheme.Spacing.tight))
            }
            addView(touchControlsLabel)

            val isInteractive = settingsManager.isInteractiveBattleControlsEnabled
            touchSegment = DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Read-Only (Default)", "Allowed"),
                initialIndex = if (isInteractive) 1 else 0,
                onItemSelected = { idx ->
                    val enabled = (idx == 1)
                    settingsManager.isInteractiveBattleControlsEnabled = enabled
                    viewModel.setInteractiveBattleControlsEnabled(enabled)
                    syncHardcoreAndPolicyStatus()
                    val msg = when {
                        enabled && !viewModel.coreCoordinator.raHardcorePolicy.mayUseInteractiveBattleControls ->
                            "Saved preference, but RetroAchievements Hardcore blocks battle touch controls"
                        enabled -> "Verified touch controls allowed when supported"
                        else -> "Touch controls set to read-only"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            )
            addView(touchSegment)

            touchDisclaimer = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textDisabled)
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            }
            addView(touchDisclaimer)
        }
        content.addView(preferencesCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 6. Controls Reference Section
        val controlsCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "Controls"))

            val subtitle = TextView(context).apply {
                text = AdaptiveSettingsDisplayModel.CONTROLLER_SUBTITLE
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(subtitle)

            addView(TextView(context).apply {
                text = "L2 / R2 Behavior"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            triggerSegment = DualDexComponents.segmentedControl(
                context = context,
                items = triggerModes.map { it.label },
                initialIndex = triggerModes.indexOf(settingsManager.triggerShortcutMode),
                onItemSelected = { idx ->
                    settingsManager.triggerShortcutMode = triggerModes[idx]
                    triggerMappingValue.text = triggerMappingText(triggerModes[idx])
                }
            )
            addView(triggerSegment)
            addView(TextView(context).apply {
                text = "A / B Layout"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            abLayoutSegment = DualDexComponents.segmentedControl(
                context = context,
                items = listOf("Standard", "Swapped"),
                initialIndex = if (settingsManager.swapAB) 1 else 0,
                onItemSelected = { idx ->
                    val swapped = idx == 1
                    settingsManager.swapAB = swapped
                    abMappingValue.text = ControllerMappingSummary.abMappingText(swapped)
                }
            )
            addView(abLayoutSegment)
            addView(View(context), LayoutParams(LayoutParams.MATCH_PARENT, context.dp(DualDexTheme.Spacing.compact)))

            val mappingRows = ControllerMappingSummary.rows(
                triggerShortcutMode = settingsManager.triggerShortcutMode,
                swapAB = settingsManager.swapAB
            ) + ControllerMappingSummary.MappingRow("Rewind", rewindMappingText())

            mappingRows.forEachIndexed { index, rowSpec ->
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = context.dp(28)
                    val keyTv = TextView(context).apply {
                        text = rowSpec.control
                        setTextColor(DualDexTheme.Color.textPrimary)
                        textSize = DualDexTheme.Type.body
                        typeface = Typeface.DEFAULT_BOLD
                    }
                    val valTv = TextView(context).apply {
                        if (rowSpec.control == ControllerMappingSummary.CONTROL_L2_R2) triggerMappingValue = this
                        if (rowSpec.control == ControllerMappingSummary.CONTROL_AB) abMappingValue = this
                        if (rowSpec.control == "Rewind") rewindMappingValue = this
                        text = rowSpec.action
                        setTextColor(DualDexTheme.Color.textSecondary)
                        textSize = DualDexTheme.Type.body
                        gravity = Gravity.END
                    }
                    addView(keyTv, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.1f))
                    addView(valTv, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.4f))
                }
                addView(row)
                if (index < mappingRows.lastIndex) {
                    addView(DualDexComponents.divider(context), LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        context.dp(1)
                    ).apply {
                        topMargin = context.dp(DualDexTheme.Spacing.tight)
                        bottomMargin = context.dp(DualDexTheme.Spacing.tight)
                    })
                }
            }
        }
        content.addView(controlsCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 7. About & Diagnostics Section
        val aboutCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "About & Diagnostics"))

            val aboutSummary = AboutSectionSummary.build(
                versionName = BuildInfo.versionName,
                versionCode = BuildInfo.versionCode,
                buildType = BuildInfo.buildType
            )

            val versionTv = TextView(context).apply {
                text = aboutSummary.appVersionLine
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.body
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, 0)
            }
            addView(versionTv)

            val buildMetaTv = TextView(context).apply {
                text = aboutSummary.buildMetaLine
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            }
            addView(buildMetaTv)

            coreAttributionTv = TextView(context).apply {
                text = aboutSummary.coreAttributionLine
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(coreAttributionTv)

            val diagnosticsTv = TextView(context).apply {
                text = "Target: 59.7 FPS · EWRAM Poller: 10 Hz · Audio: 32,768 Hz stereo PCM"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(diagnosticsTv)

            val copyDiagnosticsFeedbackTv = TextView(context).apply {
                text = ""
                setTextColor(DualDexTheme.Color.accent)
                textSize = DualDexTheme.Type.compact
                visibility = View.GONE
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }

            val copyDiagnosticsBtn = DualDexComponents.secondaryButton(context, "Copy Diagnostics") {
                val report = DiagnosticsFormatter.format(buildDiagnosticsSnapshot())
                val clipboard = ((context.applicationContext ?: context)
                    .getSystemService(Context.CLIPBOARD_SERVICE)) as? ClipboardManager
                val copied = try {
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("DualDex Diagnostics", report))
                        true
                    } else {
                        false
                    }
                } catch (_: Throwable) {
                    false
                }
                copyDiagnosticsFeedbackTv.text = if (copied) {
                    "Copied to clipboard"
                } else {
                    "Could not copy to clipboard"
                }
                copyDiagnosticsFeedbackTv.setTextColor(
                    if (copied) DualDexTheme.Color.accent else DualDexTheme.Color.danger
                )
                copyDiagnosticsFeedbackTv.visibility = View.VISIBLE
            }
            addView(
                copyDiagnosticsBtn,
                LayoutParams(LayoutParams.MATCH_PARENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                    topMargin = context.dp(DualDexTheme.Spacing.tight)
                    bottomMargin = context.dp(DualDexTheme.Spacing.tight)
                }
            )
            addView(copyDiagnosticsFeedbackTv)

            com.dualdex.coverage.HnsCoverageFactory.addSettingsActions(this)

            addView(
                DualDexComponents.divider(context),
                LayoutParams(LayoutParams.MATCH_PARENT, context.dp(1)).apply {
                    topMargin = context.dp(DualDexTheme.Spacing.compact)
                    bottomMargin = context.dp(DualDexTheme.Spacing.compact)
                }
            )

            aboutSummary.actionLinks.forEach { link ->
                addView(
                    DualDexComponents.secondaryButton(context, link.label) {
                        openExternalHttpsLink(link.url)
                    },
                    LayoutParams(LayoutParams.MATCH_PARENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                        bottomMargin = context.dp(DualDexTheme.Spacing.tight)
                    }
                )
            }

            val offlinePrivacyTv = TextView(context).apply {
                text = aboutSummary.offlinePrivacySummary
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setLineSpacing(4f, 1f)
                visibility = View.GONE
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            var privacyExpanded = false
            lateinit var privacyToggleBtn: TextView
            privacyToggleBtn = DualDexComponents.ghostControl(context, "Show Privacy Summary (Offline)") {
                privacyExpanded = !privacyExpanded
                offlinePrivacyTv.visibility = if (privacyExpanded) View.VISIBLE else View.GONE
                privacyToggleBtn.text = if (privacyExpanded) {
                    "Hide Privacy Summary (Offline)"
                } else {
                    "Show Privacy Summary (Offline)"
                }
            }
            addView(
                privacyToggleBtn,
                LayoutParams(LayoutParams.MATCH_PARENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                    bottomMargin = context.dp(DualDexTheme.Spacing.tight)
                }
            )
            addView(offlinePrivacyTv)

            val licensesTv = TextView(context).apply {
                text = aboutSummary.licenseAttributionText
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setLineSpacing(4f, 1f)
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(licensesTv)

            val noticesTv = TextView(context).apply {
                text = aboutSummary.nonAffiliationNotice
                setTextColor(DualDexTheme.Color.textDisabled)
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            }
            addView(noticesTv)
        }
        content.addView(aboutCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        syncHardcoreAndPolicyStatus()
    }
}
