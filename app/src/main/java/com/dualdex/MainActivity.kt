package com.dualdex

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager as DeviceManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.dualdex.adaptive.*
import com.dualdex.backup.CloudBackupRestoreCoordinator
import com.dualdex.backup.CloudRestoreUiModel
import com.dualdex.calculator.DamageCalculator
import com.dualdex.community.CommunityManifestRegistry
import com.dualdex.community.CommunityManifestStore
import com.dualdex.companion.CompanionNavigation
import com.dualdex.companion.CompanionPresentation
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.ui.BattleGlanceHudView
import com.dualdex.companion.ui.CompanionScreenView
import com.dualdex.companion.ui.DualDexComponents
import com.dualdex.companion.ui.DualDexTheme
import com.dualdex.companion.ui.SaveStateScreenView
import com.dualdex.emulator.AudioDriver
import com.dualdex.emulator.ControllerInputRouter
import com.dualdex.emulator.CoreLocator
import com.dualdex.emulator.CoreOwner
import com.dualdex.emulator.DesktopShortcut
import com.dualdex.emulator.DesktopShortcutPolicy
import com.dualdex.emulator.DualWindowFocusTracker
import com.dualdex.emulator.EditorBackKeyRelay
import com.dualdex.emulator.EmulatorSurfaceView
import com.dualdex.emulator.FloatingStickConfig
import com.dualdex.emulator.GameFrameLayout
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.InputOwnershipRouter
import com.dualdex.emulator.InputOwnershipState
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.LibretroHost
import com.dualdex.emulator.PauseTicket
import com.dualdex.emulator.QuickStateShortcut
import com.dualdex.emulator.NdsControlStrip
import com.dualdex.emulator.NdsDualScreenLayout
import com.dualdex.emulator.NdsLayoutMode
import com.dualdex.emulator.NdsPlacement
import com.dualdex.emulator.NdsRect
import com.dualdex.emulator.NdsScreen
import com.dualdex.emulator.NdsSurfaceRole
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.RomUriPermissionManager
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.ShaderFilter
import com.dualdex.emulator.SmartFastForward
import com.dualdex.emulator.TouchConsoleProfile
import com.dualdex.emulator.TouchControlsGeometry
import com.dualdex.emulator.TouchControlsMath
import com.dualdex.emulator.TouchCustomLayout
import com.dualdex.emulator.TouchLayoutEditorOverlayView
import com.dualdex.emulator.TouchLayoutEditorTarget
import com.dualdex.emulator.TouchLayoutProfileKey
import com.dualdex.emulator.TouchOverlayView
import com.dualdex.emulator.TouchPosture
import com.dualdex.emulator.TouchRestoreGestureGate
import com.dualdex.emulator.TouchUtilityAction
import com.dualdex.emulator.touchExclusions
import com.dualdex.emulator.storage.SaveBackupExporter
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibilityMessages
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.settings.DisplayAudioBinding
import com.dualdex.settings.RewindHotkey
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.TouchOverlayMode
import com.dualdex.settings.TriggerShortcutMode
import com.dualdex.settings.toTouchControlsPreference
import com.dualdex.settings.effectiveRewindHotkey
import com.dualdex.system.SystemId
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), DisplayManager.DisplayListener {

    /** Survives activity recreation; owns the companion view model, input state, and core ownership. */
    private val session by lazy { ViewModelProvider(this)[EmulationSessionHolder::class.java] }
    private val viewModel: CompanionViewModel get() = session.companionViewModel
    private val saveStateManager by lazy { SaveStateManager.getInstance(applicationContext) }
    private val settingsManager by lazy { SettingsManager(this) }
    /** The session's retained ROM switcher; built from application-scoped dependencies only. */
    private val romSessionManager: com.dualdex.emulator.RomSessionManager
        get() {
            val holder = session
            return holder.romSessionManager {
                val app = applicationContext
                com.dualdex.emulator.RomSessionManager(
                    context = app,
                    viewModel = holder.companionViewModel,
                    saveStateManager = SaveStateManager.getInstance(app),
                    settingsManager = SettingsManager(app),
                    audioDriver = holder.audioDriver,
                    runtimeTableConfigs = com.dualdex.pokemon.RuntimeRomPackHydrator.defaultReviewedConfigs()
                )
            }
        }
    /** Read by the session's pause callback, which may run off the main thread. */
    @Volatile private var emulatorView: EmulatorSurfaceView? = null
    private var companionPresentation: CompanionPresentation? = null
    private var currentCompanionScreenView: CompanionScreenView? = null
    private var displayManager: DisplayManager? = null
    private var restoreBottomScreenBtn: TextView? = null
    private var ndsControls: NdsControlStrip? = null
    /** Bundled profiles, then the enabled community ones as of now, so a toggle needs no restart. */
    private val loadedProfiles: List<RomHackProfile>
        get() = CommunityManifestRegistry.withCommunityProfiles(session.loadedProfiles)
    private val audioDriver: AudioDriver get() = session.audioDriver
    private var romScanJob: kotlinx.coroutines.Job? = null
    private val displayAudioBinding by lazy {
        DisplayAudioBinding(
            settings = settingsManager,
            core = LibretroCoreCoordinator.defaultInstance,
            audioDriver = audioDriver,
            setConsoleShader = { shader -> emulatorView?.setConsoleShader(shader) },
            setIntegerScaling = { enabled -> emulatorView?.setIntegerScaling(enabled) },
            runOffMainThread = { work ->
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching(work).onFailure { Log.w("DualDex", "Display setting not applied: ${it.message}") }
                }
            }
        )
    }
    private val holdSpeedState get() = session.holdSpeedState

    /** The one content view; its game pane is attached once and never reparented. */
    private var adaptiveRoot: AdaptiveRootContainer? = null
    private var gameFrameLayout: GameFrameLayout? = null
    private var touchOverlay: TouchOverlayView? = null
    private var lastAppliedDensityDpi: Int = 0
    private var lastAppliedUiModeNight: Int = 0

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()


    private val openRomLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val oldLastPlayed = settingsManager.lastPlayedRomUri
            val grantResult = RomUriPermissionManager.takePersistableReadPermission(contentResolver, uri)
            val isDurable = grantResult.isDurable
            // Capture previous individual URI candidate for release, but ONLY release it
            // after the new ROM switch transaction completes successfully.
            val previousDurableUriToRelease = if (isDurable) oldLastPlayed else null
            handleSelectedRom(
                uri = uri,
                isDurable = isDurable,
                previousDurableUriToRelease = previousDurableUriToRelease,
                newlyAcquiredPersistableGrant = grantResult.isNewlyAcquired,
                trackAsPersistedLibraryRom = isDurable
            )
        }
    }

    private val rewindInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lastRewindTriggerMs: Long = 0L
    private val l2PressTracker by lazy {
        L2TriggerPressTracker(
            effectiveRewindHotkey = ::currentEffectiveRewindHotkey,
            triggerShortcutMode = { settingsManager.triggerShortcutMode },
            onTriggerRewind = { triggerRewindShortcut() },
            onSetHoldSpeed = { speed ->
                val held = speed > 0f
                emulatorView?.holdSpeed = holdSpeedState.onTriggerHold(InputManager.Trigger.L2, held)
            }
        )
    }

    /**
     * Releases every held emulation input on pause, focus loss, or ROM unload. Input release runs
     * first so held L2/R2 report `held = false` to their owners; the resets then clear anything left.
     */
    private fun releaseAllEmulationInputs() {
        touchOverlay?.clearHeldState()
        inputRouter.clearTrackedKeys()
        emulatorView?.releaseAllInputs() // buttons, chords, touch, triggers
        companionPresentation?.releaseNdsInput() // a stylus on the second display
        ndsControls?.releaseMic()
        l2PressTracker.reset()
        holdSpeedState.reset()
        emulatorView?.holdSpeed = 0f
    }

    private fun currentEffectiveRewindHotkey(): RewindHotkey =
        effectiveRewindHotkey(
            rewindEnabled = settingsManager.isRewindEnabled,
            configuredHotkey = settingsManager.rewindHotkey,
            policy = LibretroCoreCoordinator.defaultInstance.raHardcorePolicy
        )

    private fun syncEffectiveRewindBinding(syncCoordinatorRewindFlag: Boolean = true) {
        touchOverlay?.rewindAvailable = settingsManager.isRewindEnabled &&
            LibretroCoreCoordinator.defaultInstance.raHardcorePolicy.mayUseRewind
        val effective = currentEffectiveRewindHotkey()
        emulatorView?.setRewindChordEnabled(effective == RewindHotkey.SELECT_L1)
        if (syncCoordinatorRewindFlag) {
            // The retained synchronizer may hold this reader: capture the settings (which hold
            // only SharedPreferences), never this activity.
            val prefs = settingsManager
            viewModel.syncRewindEnabled { prefs.isRewindEnabled }
        }
    }

    /** L2/R2 (#14): behaviour follows the Settings "L2 / R2 Behavior" mode (or Rewind L2 hotkey). */
    private fun onControllerShortcut(trigger: InputManager.Trigger) {
        if (trigger == InputManager.Trigger.L2 && l2PressTracker.onL2ShortcutPressed()) {
            return
        }
        when (settingsManager.triggerShortcutMode) {
            TriggerShortcutMode.DISABLED, TriggerShortcutMode.HOLD_SPEED -> Unit
            TriggerShortcutMode.FAST_FORWARD -> {
                val emu = emulatorView ?: return
                val delta = if (trigger == InputManager.Trigger.L2) -1 else 1
                val speed = SettingsManager.steppedSpeed(emu.getSpeedMultiplier(), delta)
                applySpeedStep(speed) // Settings screen follows via its prefs listener
                Toast.makeText(this, "Speed ${speed}x", Toast.LENGTH_SHORT).show()
            }
            TriggerShortcutMode.QUICK_SAVE_LOAD -> quickStateShortcut(
                if (trigger == InputManager.Trigger.L2) DesktopShortcut.QUICK_SAVE else DesktopShortcut.QUICK_LOAD
            )
        }
    }

    /** The touch pill is its own control, so only hardware hotkeys honour [RewindHotkey.OFF]. */
    private fun triggerRewindShortcut(requireHotkeyEnabled: Boolean = true) {
        if (!settingsManager.isRewindEnabled ||
            (requireHotkeyEnabled && settingsManager.rewindHotkey == RewindHotkey.OFF)
        ) return
        val coordinator = LibretroCoreCoordinator.defaultInstance
        val now = android.os.SystemClock.uptimeMillis()
        if (!coordinator.raHardcorePolicy.mayUseRewind) {
            if (now - lastRewindTriggerMs >= 1000L) {
                lastRewindTriggerMs = now
                Toast.makeText(
                    this,
                    "Rewind is disabled in RetroAchievements Hardcore mode.",
                    Toast.LENGTH_SHORT
                ).show()
            }
            return
        }
        if (now - lastRewindTriggerMs < 200L) return
        if (!rewindInFlight.compareAndSet(false, true)) return
        lastRewindTriggerMs = now
        lifecycleScope.launch(Dispatchers.IO) {
            val rewound = try {
                coordinator.rewindStep()
            } catch (_: Exception) {
                false
            } finally {
                rewindInFlight.set(false)
            }
            if (!rewound) {
                withContext(Dispatchers.Main) {
                    val msg = if (!coordinator.raHardcorePolicy.mayUseRewind) {
                        "Rewind is disabled in RetroAchievements Hardcore mode."
                    } else {
                        "No rewind snapshots available"
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun quickStateShortcut(request: DesktopShortcut) {
        if (request == DesktopShortcut.QUICK_LOAD_REFUSED) {
            QuickStateShortcut.refusal(request, mayLoadState = false)?.let {
                Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
            }
            return
        }
        val identity = viewModel.activeRomIdentity.value?.takeIf { it.isValid } ?: return
        QuickStateShortcut.refusal(request) {
            LibretroCoreCoordinator.defaultInstance.raHardcorePolicy.mayLoadSaveState
        }?.let {
            Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
            return
        }
        val holder = session
        val manager = saveStateManager
        val app = applicationContext
        holder.sessionScope.launch {
            val msg = QuickStateShortcut.run(manager, identity, request) {
                !holder.isCleared && CoreOwner.process.isOwner(holder.coreOwnerToken)
            } ?: return@launch
            withContext(Dispatchers.Main) {
                Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val chooseFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                Log.w("DualDex", "Could not take persistable URI permission: ${e.message}")
            }
            settingsManager.romsFolderUri = uri.toString()
            scanCurrentLibrary()
        }
    }

    private val chooseSavesFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val permissionGranted = try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                true
            } catch (e: Exception) {
                Log.w("DualDex", "Could not take persistable URI permission for saves: ${e.message}")
                false
            }
            if (!permissionGranted) {
                Toast.makeText(
                    this,
                    UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.SAVES_FOLDER),
                    Toast.LENGTH_LONG
                ).show()
                return@registerForActivityResult
            }
            settingsManager.savesFolderUri = uri.toString()
            CoroutineScope(Dispatchers.IO).launch {
                val identity = viewModel.activeRomIdentity.value
                val outcome = if (identity != null && identity.isValid) {
                    saveStateManager.syncCanonicalToSafOutcome(identity)
                } else null
                withContext(Dispatchers.Main) {
                    val msg = outcome?.userMessage
                    if (!msg.isNullOrBlank()) {
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                    companionPresentation?.refreshSavesTab()
                    currentCompanionScreenView?.refreshSavesTab()
                }
            }
        }
    }

    /** #153 save sharing: opt-in folder where `<rom>.sav` is shared with other emulators. */
    private val chooseShareSavesFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                settingsManager.shareSavesFolderUri = uri.toString()
                Toast.makeText(this, "Save sharing on: saves are copied as <rom>.sav", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this,
                    UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.SHARE_FOLDER),
                    Toast.LENGTH_LONG
                ).show()
            }
            companionPresentation?.refreshSavesTab()
            currentCompanionScreenView?.refreshSavesTab()
        }
    }

    private val importSaveLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val identity = viewModel.activeRomIdentity.value
            if (identity == null || !identity.isValid) {
                Toast.makeText(this@MainActivity, "No active ROM loaded", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            CoroutineScope(Dispatchers.IO).launch {
                val outcome = saveStateManager.importBatterySaveDetailed(identity, uri)
                withContext(Dispatchers.Main) {
                    if (outcome.success) {
                        Toast.makeText(this@MainActivity, "Imported battery save! Core reset to load save.", Toast.LENGTH_LONG).show()
                        companionPresentation?.refreshSavesTab()
                        currentCompanionScreenView?.refreshSavesTab()
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            outcome.userMessage ?: UserFacingErrorMapper.invalidBatterySave(),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    /** Champions companion: shows one PK file. The read is bounded, needs no ROM and changes nothing. */
    private val inspectPkLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        // Owned by the retained session: this activity may be gone before the read ends.
        if (uri != null) viewModel.championsSession.inspectPk(applicationContext, uri)
    }

    private val exportSaveLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        if (uri != null) {
            val identity = viewModel.activeRomIdentity.value
            if (identity == null || !identity.isValid) {
                Toast.makeText(this@MainActivity, "No active ROM loaded", Toast.LENGTH_SHORT).show()
                return@registerForActivityResult
            }
            CoroutineScope(Dispatchers.IO).launch {
                val outcome = saveStateManager.exportBatterySaveDetailed(identity, uri)
                withContext(Dispatchers.Main) {
                    if (outcome.success) {
                        Toast.makeText(this@MainActivity, "Exported battery save successfully!", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            outcome.userMessage ?: UserFacingErrorMapper.batterySaveExportFailed(),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    // Pending state and stream work belong to the session's CheatFileTransfer. These openers run after
    // this activity may be gone, so they capture only the application's resolver and the picked URI.
    private val importCheatsLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val resolver = applicationContext.contentResolver
        viewModel.cheatFileTransfer.onImportPicked(uri?.let { picked -> { resolver.openInputStream(picked) } })
    }

    // A generic type keeps the suggested .cht/.txt name unchanged.
    private val exportCheatsLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        val resolver = applicationContext.contentResolver
        viewModel.cheatFileTransfer.onExportPicked(uri?.let { picked -> { resolver.openOutputStream(picked, "wt") } })
    }

    private var pendingStagedBackup: SaveBackupExporter.StagedBackup.Ready? = null
    private var isStagingBackupExport: Boolean = false

    private fun clearPendingStagedBackup() {
        val stale = pendingStagedBackup
        pendingStagedBackup = null
        if (stale != null) {
            saveStateManager.discardStagedBackup(stale)
        }
    }

    private fun startBackupExportFlow() {
        if (isStagingBackupExport) return
        clearPendingStagedBackup()
        isStagingBackupExport = true
        CoroutineScope(Dispatchers.IO).launch {
            val staged = saveStateManager.stageBackupForExport()
            var handedOff = false
            try {
                withContext(Dispatchers.Main) {
                    isStagingBackupExport = false
                    when (staged) {
                        is SaveBackupExporter.StagedBackup.Ready -> {
                            if (!isDestroyed && !isFinishing) {
                                clearPendingStagedBackup()
                                pendingStagedBackup = staged
                                handedOff = true
                                exportAllSavesLauncher.launch(SaveBackupExporter.suggestedFileName())
                            }
                        }
                        is SaveBackupExporter.StagedBackup.Failed -> {
                            saveStateManager.publishBackupStatus(staged.failure)
                            val statusMsg = saveStateManager.backupStatus.value?.message
                                ?: UserFacingErrorMapper.backupExportFailed()
                            Toast.makeText(this@MainActivity, statusMsg, Toast.LENGTH_LONG).show()
                            companionPresentation?.refreshSavesTab()
                            currentCompanionScreenView?.refreshSavesTab()
                        }
                    }
                    Unit
                }
            } finally {
                if (!handedOff && staged is SaveBackupExporter.StagedBackup.Ready) {
                    saveStateManager.discardStagedBackup(staged)
                }
            }
        }
    }

    private val exportAllSavesLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri: Uri? ->
        val staged = pendingStagedBackup
        pendingStagedBackup = null
        if (uri == null) {
            saveStateManager.discardStagedBackup(staged)
            return@registerForActivityResult
        }
        if (staged == null) {
            val expiredFailure = SaveBackupExporter.ExportResult.Failure(
                "Backup session expired before export completed. Please tap Export / Backup All Saves again."
            )
            saveStateManager.publishBackupStatus(expiredFailure)
            val statusMsg = saveStateManager.backupStatus.value?.message
                ?: UserFacingErrorMapper.backupExportFailed()
            Toast.makeText(this@MainActivity, statusMsg, Toast.LENGTH_LONG).show()
            companionPresentation?.refreshSavesTab()
            currentCompanionScreenView?.refreshSavesTab()
            return@registerForActivityResult
        }
        CoroutineScope(Dispatchers.IO).launch {
            val result = saveStateManager.exportStagedBackup(staged, uri)
            saveStateManager.publishBackupStatus(result)
            withContext(Dispatchers.Main) {
                val statusMsg = saveStateManager.backupStatus.value?.message
                    ?: UserFacingErrorMapper.backupExportFailed()
                Toast.makeText(this@MainActivity, statusMsg, Toast.LENGTH_LONG).show()
                companionPresentation?.refreshSavesTab()
                currentCompanionScreenView?.refreshSavesTab()
            }
        }
    }

    private val exportChronicleLaunchers = com.dualdex.chronicle.ChronicleExportFormat.values().associateWith { format ->
        registerForActivityResult(ActivityResultContracts.CreateDocument(format.mimeType)) { uri: Uri? ->
            onChronicleDocumentPicked(format, uri)
        }
    }

    private fun onChronicleDocumentPicked(format: com.dualdex.chronicle.ChronicleExportFormat, uri: Uri?) {
        val transfer = viewModel.chronicleExport
        val pending = transfer.take(format)
        if (uri == null) {
            pending?.let(transfer::cancel)
            return
        }
        // Application-scoped on purpose: the write may outlive this activity.
        val app = applicationContext
        if (pending == null) {
            Toast.makeText(app, "The export expired. Please export the run summary again.", Toast.LENGTH_LONG).show()
            return
        }
        val resolver = app.contentResolver
        session.sessionScope.launch {
            val written = transfer.write(pending) { resolver.openOutputStream(uri, "wt") }
            withContext(Dispatchers.Main) {
                val message = if (written) {
                    "Run summary exported as ${format.label}."
                } else {
                    "Could not write the run summary. The chosen file may be incomplete."
                }
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun scanCurrentLibrary() {
        val folderUri = settingsManager.romsFolderUri
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        romScanJob?.cancel()
        romScanJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val romList = com.dualdex.library.LibraryScanner.scan(applicationContext, folderUri, loadedProfiles)
                withContext(Dispatchers.Main) {
                    viewModel.setScannedRoms(romList)
                    companionPresentation?.refreshHomeScreen()
                    currentCompanionScreenView?.refreshHomeScreen()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("DualDex", "Error scanning ROMs library: ${e.message}", e)
            }
        }
    }

    private val pickCoverLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val sha = session.pendingCoverSha ?: return@registerForActivityResult
        session.pendingCoverSha = null
        if (uri != null && com.dualdex.library.CoverArt.setFromUri(this, sha, uri)) {
            scanCurrentLibrary()
        }
    }

    private val importCommunityManifestLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val registry = CommunityManifestRegistry.active
        if (uri != null && registry != null) {
            val resolver = applicationContext.contentResolver
            // The outcome is published through registry.state, which the Settings card renders.
            CoroutineScope(Dispatchers.IO).launch { registry.importFrom { resolver.openInputStream(uri) } }
        }
    }

    private val pickPatchLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        com.dualdex.library.PatchFlow.onPatchPicked(this, uri)
    }

    private val windowFocus = DualWindowFocusTracker()
    private val overlayPause = OverlayAutoPauseController()
    private var exitDialog: AlertDialog? = null
    private var stateMenuPaused = false
    /** True from the moment the layout editor starts opening until it has closed; pauses emulation. */
    private var editingTouchLayout = false
    private var touchLayoutEditor: TouchLayoutEditorOverlayView? = null
    private var touchProfileKey: TouchLayoutProfileKey? = null
    private val companionDialogs = mutableSetOf<AlertDialog>()
    private val dialogActive get() = exitDialog != null || companionDialogs.isNotEmpty()
    private val dialogObserver: (AlertDialog, Boolean) -> Unit = { dialog, shown ->
        if (shown) {
            companionDialogs.add(dialog)
            releaseAllEmulationInputs()
            dialog.setOnKeyListener { _, _, event -> inputRouter.onKeyEvent(event, InputOwnershipState.DIALOG) }
        } else {
            companionDialogs.remove(dialog)
            // Quick Load opens a second, ROM-bound confirmation before dismissing the menu.
            if (stateMenuPaused && companionDialogs.isEmpty()) {
                stateMenuPaused = false
                updateOverlayPause(resumeOnClose = false)
                resumeIfAllowed()
            }
        }
    }
    private var activityResumed = false
    /** The session's, so a pause held by a running ROM switch also binds a recreated activity. */
    private val pauseGate get() = session.pauseGate

    private fun canRunLoop() = !pauseGate.isPaused && !stateMenuPaused && !editingTouchLayout &&
        exitDialog == null && !isFinishing && !isDestroyed && activityResumed

    private fun isGameInteractive() = canRunLoop() && !overlayPause.isPausedByOverlay &&
        adaptiveRoot?.sheetOpen == false && viewModel.activeRomIdentity.value?.isValid == true

    private val inputRouter: InputOwnershipRouter by lazy {
        InputOwnershipRouter(
            input = session.inputManager,
            isGameInteractive = ::isGameInteractive,
            hasActiveRom = { viewModel.activeRomIdentity.value?.isValid == true },
            isModalSheetOpen = { adaptiveRoot?.sheetOpen == true },
            shortcut = { settingsManager.companionToggleShortcut },
            onToggleCompanionOverlay = ::toggleCompanion,
            onDismissModalOverlay = { setSheetOpen(false) },
            onDeviceDisconnected = ::releaseAllEmulationInputs,
            onCompanionBack = { backTargetScreen()?.handleControllerBack() }
        )
    }

    private val devices by lazy { getSystemService(DeviceManager::class.java) }
    private val deviceListener = object : DeviceManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = Unit
        override fun onInputDeviceChanged(deviceId: Int) = Unit
        override fun onInputDeviceRemoved(deviceId: Int) {
            inputRouter.onInputDeviceRemoved(deviceId)
            resolveAdaptiveLayout()
        }
    }

    private fun ownership(focus: View?) = InputOwnershipRouter.stateFor(
        focus, dialog = dialogActive || editingTouchLayout, modal = overlayPause.isPausedByOverlay || adaptiveRoot?.sheetOpen == true
    )

    private fun observeGamepad(event: KeyEvent) {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            InputOwnershipRouter.isTrueGamepadEvent(event.keyCode, event.source) &&
            TouchOverlayView.isCapableDevice(event.device)
        ) recordInput(LastInputSource.GAMEPAD)
    }

    private fun observeGamepad(event: MotionEvent) {
        if (!InputManager.isGamepadMotion(event.actionMasked, event.source) ||
            !TouchOverlayView.isCapableDevice(event.device)
        ) return
        val active = TouchControlsMath.isActiveGamepadMotion(
            event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y),
            event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y),
            maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)),
            maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
        )
        if (active) recordInput(LastInputSource.GAMEPAD)
    }

    // A second focused display can still deliver events here while the companion has a dialog.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (editingTouchLayout && !dialogActive) {
            // The router suppresses window dispatch for DIALOG ownership. Here the editor
            // owns this window, so let its focused view and the Back dispatcher handle keys.
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE || event.keyCode == KeyEvent.KEYCODE_BUTTON_B) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) closeTouchLayoutEditor()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        observeGamepad(event)
        return handleDesktopShortcut(event, currentFocus) ||
            inputRouter.dispatchKeyEvent(
                event, ownership(currentFocus),
                toViews = { window.superDispatchKeyEvent(event) },
                toWindow = { super.dispatchKeyEvent(event) }
            )
    }

    /** Hardware-keyboard shortcuts for either window; runs before the key can reach the game. */
    private fun handleDesktopShortcut(event: KeyEvent, focus: View?): Boolean {
        val owner = ownership(focus)
        val shortcut = DesktopShortcutPolicy.resolve(
            keyCode = event.keyCode,
            action = event.action,
            repeatCount = event.repeatCount,
            metaState = event.metaState,
            source = event.source,
            flags = event.flags,
            context = DesktopShortcutPolicy.Context(
                // A web page's own text field is an editor too.
                ownership = if (owner == InputOwnershipState.WEBVIEW && focus?.onCheckIsTextEditor() == true) {
                    InputOwnershipState.TEXT_ENTRY
                } else owner,
                hasActiveRom = viewModel.activeRomIdentity.value?.isValid == true,
                mayLoadState = LibretroCoreCoordinator.defaultInstance.raHardcorePolicy.mayLoadSaveState,
                isCompanionVisible = adaptiveRoot?.localCompanionVisible == true ||
                    companionPresentation?.isShowing == true,
                backAction = resolveBackAction()
            )
        ) ?: return false
        inputRouter.swallowUntilUp(event.deviceId, event.keyCode)
        when (shortcut) {
            DesktopShortcut.TOGGLE_COMPANION -> toggleOrFocusCompanion()
            DesktopShortcut.QUICK_LOAD_REFUSED -> {
                QuickStateShortcut.refusal(shortcut, mayLoadState = false)?.let {
                    Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
                }
            }
            DesktopShortcut.QUICK_SAVE, DesktopShortcut.QUICK_LOAD ->
                quickStateShortcut(shortcut)
            DesktopShortcut.NEXT_TAB -> cycleCompanionTab(1)
            DesktopShortcut.PREVIOUS_TAB -> cycleCompanionTab(-1)
            DesktopShortcut.BACK -> navigateBack(resolveBackAction())
            DesktopShortcut.TOGGLE_FULLSCREEN -> {
                immersive = !immersive
                applySystemBars()
            }
        }
        return true
    }

    private fun cycleCompanionTab(step: Int) =
        viewModel.selectTab(CompanionNavigation.adjacentPrimaryTab(viewModel.selectedTab.value, step))

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        observeGamepad(event)
        return inputRouter.onGenericMotionEvent(event, ownership(currentFocus)) ||
            (!dialogActive && super.dispatchGenericMotionEvent(event))
    }

    private val presentationEditorBack = EditorBackKeyRelay(
        isEditing = { editingTouchLayout }, dismiss = { onBackPressedDispatcher.onBackPressed() }
    )

    // Presentation forwards to the router itself. Intercept editor Back and desktop shortcuts first.
    private fun observePresentationInput(window: Window) {
        val original = window.callback ?: return
        window.callback = object : Window.Callback by original {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                observeGamepad(event)
                return presentationEditorBack.onKey(event.keyCode, event.action, event.isCanceled) ||
                    handleDesktopShortcut(event, window.currentFocus) || original.dispatchKeyEvent(event)
            }

            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
                observeGamepad(event)
                return original.dispatchGenericMotionEvent(event)
            }
        }
    }

    private fun recordInput(source: LastInputSource) {
        if (editingTouchLayout) return
        if (source == LastInputSource.TOUCH) touchOverlay?.restoreFromAutoHide()
        if (session.lastInputSource == source) return
        session.lastInputSource = source
        if (source == LastInputSource.GAMEPAD && beginTouchAutoHide()) return
        resolveAdaptiveLayout()
    }

    /** Fades visible controls out; the layout drops them once the fade ends. */
    private fun beginTouchAutoHide(): Boolean {
        val overlay = touchOverlay ?: return false
        if (overlay.controlsLayout == TouchControlsLayout.HIDDEN) return false
        return overlay.fadeOutForGamepad {
            resolveAdaptiveLayout()
            // The gamepad may have gone mid-fade, in which case the layout keeps the controls.
            if (overlay.controlsLayout != TouchControlsLayout.HIDDEN) overlay.restoreFromAutoHide()
        }
    }

    private val touchRestoreGate = TouchRestoreGestureGate()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!touchRestoreGate.consumes(event.actionMasked) { touchRestoresControls(event) }) {
            return super.dispatchTouchEvent(event)
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            focusGame() // As any other touch on the game does.
            recordInput(LastInputSource.TOUCH)
        }
        return true
    }

    /** A finger on the game or its empty control deck, while auto-hide has the controls away. */
    private fun touchRestoresControls(event: MotionEvent): Boolean {
        val root = adaptiveRoot ?: return false
        val overlay = touchOverlay ?: return false
        if (!overlay.autoHideOnGamepad || editingTouchLayout || dialogActive || root.sheetOpen ||
            event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER
        ) return false
        if (overlay.controlsLayout != TouchControlsLayout.HIDDEN && !overlay.isFadingOut) return false
        // A built-in handheld keeps AUTO controls hidden whatever was touched last.
        if ((topology as? DisplayTopology.ExternalCompanionDisplay)?.isBuiltInDisplay == true) return false
        // The DS stylus and strip still receive their first touch while controls are hidden.
        if (isNdsSession()) {
            val emu = emulatorView ?: return false
            val at = IntArray(2).also(emu::getLocationInWindow)
            if (emu.ndsPlacements.any {
                    it.screen == NdsScreen.BOTTOM && it.rect.contains(event.x - at[0], event.y - at[1])
                }) return false
            ndsControls?.takeIf { it.isShown }?.let { strip ->
                strip.getLocationInWindow(at)
                if (event.x - at[0] in 0f..strip.width.toFloat() && event.y - at[1] in 0f..strip.height.toFloat()) return false
            }
        }
        val layout = root.resolved ?: return false
        fun RectPx.hit() = event.x >= left && event.x < right && event.y >= top && event.y < bottom
        return !(root.localCompanionVisible && layout.companionPaneRect?.hit() == true) && layout.glanceHudRect?.hit() != true
    }

    private var topology: DisplayTopology = DisplayTopology.SingleWindow
    private var railCollapsed = false

    private fun toggleCompanion() {
        val root = adaptiveRoot ?: return
        when {
            companionPresentation?.isShowingNdsScreen == true -> returnSecondDisplayToCompanion()
            topology is DisplayTopology.ExternalCompanionDisplay -> {
                if (restoreBottomScreenBtn?.isShown == true) restoreBottomScreenBtn?.performClick()
            }
            railCollapsed -> {
                val typing = hasFocusedTextEditor()
                railCollapsed = false
                resolveAdaptiveLayout()
                if (root.resolved?.companionHostMode?.isModal == true) setSheetOpen(true)
                else notifyCompanionOpened(typing)
            }
            root.resolved?.companionHostMode?.isModal == true -> setSheetOpen(!root.sheetOpen)
            else -> {
                railCollapsed = true
                focusGame()
                // Collapsing the rail is a dismissal: keep this battle from pulsing or retabbing later.
                session.battleAutoOpenCoordinator.onSheetDismissedByUser()
                resolveAdaptiveLayout()
            }
        }
    }

    /** Every caller acts for the user (scrim, ✕, header swipe, shortcut, Back, pill, HUD). */
    private fun setSheetOpen(open: Boolean) {
        val root = adaptiveRoot ?: return
        if (root.sheetOpen == open) return
        // Read before the sheet takes focus, and silence the pulse before the layout syncs it.
        val typing = hasFocusedTextEditor()
        if (!open) session.battleAutoOpenCoordinator.onSheetDismissedByUser()
        resolveAdaptiveLayout(open)
        if (open && root.sheetOpen) notifyCompanionOpened(typing)
    }

    private fun hasFocusedTextEditor(): Boolean =
        currentFocus?.onCheckIsTextEditor() == true ||
            companionPresentation?.currentFocus?.onCheckIsTextEditor() == true

    private fun currentCompanionHostMode(): CompanionHostMode = adaptiveRoot?.resolved?.companionHostMode
        ?: if (topology is DisplayTopology.ExternalCompanionDisplay) CompanionHostMode.EXTERNAL_PRESENTATION
        else CompanionHostMode.MODAL_FULL_SHEET

    private fun applyBattleDecision(decision: com.dualdex.companion.BattleAutoOpenDecision) {
        decision.switchToTab?.let(viewModel::selectTab)
        adaptiveRoot?.setBattlePulse(decision.shouldPulseGlanceHud)
    }

    /** The companion sheet opened, or its docked rail was uncollapsed. */
    private fun notifyCompanionOpened(wasTyping: Boolean) = applyBattleDecision(
        session.battleAutoOpenCoordinator.onSheetOpened(
            isAutoOpenEnabled = viewModel.isBattleAutoOpenEnabled.value,
            isAchievementsOpen = viewModel.achievementsOpen.value,
            currentTab = viewModel.selectedTab.value,
            isTextEditorFocused = wasTyping
        )
    )

    private fun onGlanceHudExpand(openBattleTab: Boolean) {
        val root = adaptiveRoot ?: return
        if (dialogActive) return
        if (!root.localCompanionVisible) toggleCompanion()
        if (openBattleTab && root.localCompanionVisible) viewModel.selectTab(CompanionTab.BATTLE)
    }

    private var lastGeometry: WindowGeometrySnapshot? = null

    private fun applyLayoutPreset(preset: UserLayoutOverride) {
        settingsManager.userLayoutOverride = preset
        railCollapsed = false
        // Reveal the chosen layout rather than leaving a modal sheet over it.
        resolveAdaptiveLayout(requestOpen = false)
    }

    private fun syncLayoutPresetAction() {
        val view = currentCompanionScreenView ?: return
        val geometry = lastGeometry ?: return
        val current = settingsManager.userLayoutOverride
        val target = AdaptivePresetPolicy.quickToggleTarget(current)
        view.updateLayoutPresetAction(
            visible = AdaptivePresetPolicy.shouldShowQuickClamshellToggle(geometry, topology, current),
            label = if (target == UserLayoutOverride.AUTO) "⇄ Auto" else "⇄ Clamshell",
            contentDesc = "Switch layout to ${AdaptivePresetPolicy.labelFor(target)}. Long press for all layouts."
        )
    }

    private fun showLayoutPresetPicker() {
        val root = adaptiveRoot ?: return
        val geometry = lastGeometry ?: return
        val presets = AdaptivePresetPolicy.availablePresets(
            geometry, topology, currentCoreSpec(root), currentTouchState(root)
        )
        if (presets.isEmpty()) return
        DualDexComponents.showDialog(
            AlertDialog.Builder(this).setTitle("Layout")
                .setSingleChoiceItems(
                    presets.map(AdaptivePresetPolicy::labelFor).toTypedArray(),
                    presets.indexOf(settingsManager.userLayoutOverride)
                ) { dialog, index ->
                    applyLayoutPreset(presets[index])
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null),
            owner = root
        )
    }

    private fun currentTouchState(root: AdaptiveRootContainer): TouchControlsState {
        val mode = settingsManager.touchOverlayMode
        return TouchControlsState(
            when {
                // The editor needs the touch arrangement on screen whatever the preference is.
                editingTouchLayout -> TouchControlsPreference.ALWAYS
                mode == TouchOverlayMode.AUTO && !settingsManager.isTouchAutoHideOnGamepad -> TouchControlsPreference.ALWAYS
                else -> mode.toTouchControlsPreference()
            },
            // Fading controls stay in the layout until the fade ends.
            if (root.touchControlsLayer.isFadingOut) LastInputSource.TOUCH else session.lastInputSource,
            root.touchControlsLayer.hasCapableGamepad()
        )
    }

    private fun currentCoreSpec(root: AdaptiveRootContainer) =
        CorePresentationSpec.GBA(settingsManager.isGameStatusBarEnabled).copy(displayAspect = root.gamePaneHost.videoAspect)

    private fun resolveAdaptiveLayout(requestOpen: Boolean = adaptiveRoot?.sheetOpen == true) {
        val root = adaptiveRoot ?: return
        val bounds = if (root.measuredWidth > 0 && root.measuredHeight > 0) {
            RectPx(0, 0, root.measuredWidth, root.measuredHeight)
        } else WindowManagerCompat.currentWindowBounds(this).let { RectPx(0, 0, it.width(), it.height()) }
        val geometry = root.geometry(bounds)
        // The DS screens go on both sides of the fold, so the game needs the window the companion
        // would otherwise dock into; it stays reachable as a sheet.
        val ndsAroundFold = isNdsSession() && topology is DisplayTopology.SingleWindow &&
            ndsDisplay.state.mode == NdsLayoutMode.FOLDABLE_CLAMSHELL && horizontalFold(geometry) != null
        val input = AdaptiveLayoutInput(
            geometry = if (ndsAroundFold) geometry.copy(fold = null) else geometry,
            topology = topology,
            touch = currentTouchState(root),
            core = currentCoreSpec(root),
            layoutOverride = if (railCollapsed || ndsAroundFold) UserLayoutOverride.GAME_FULLSCREEN else settingsManager.userLayoutOverride,
            autoPauseOnModalFullSheet = settingsManager.isAutoPauseOnModalOverlayEnabled,
            isModalSheetOpen = requestOpen
        )
        val layout = DisplayLayoutPolicy.resolve(input)
        val open = requestOpen && layout.companionHostMode.isModal
        val toggled = open != root.sheetOpen
        if (toggled && open) releaseAllEmulationInputs()
        if (toggled && !open && sheetBackPreview.onSheetClosed()) showSheetBackPreview(null)
        syncTouchProfile(layout, geometry)
        root.applyLayout(layout, open, input)
        touchLayoutEditor?.let { editor ->
            val controls = layout.touchControlsRect ?: return@let
            val key = touchProfileKey ?: return@let
            editor.windowInsetsPx = geometry.touchSafeInsets
            editor.retarget(editorTarget(key, controls, root.touchControlsLayer))
        }
        currentCompanionScreenView?.setChromeDensity(layout.chromeDensity)
        root.setBattlePulse(session.battleAutoOpenCoordinator.currentPulseActive(layout.companionHostMode, open))
        lastGeometry = geometry
        syncLayoutPresetAction()
        syncNdsDisplay()
        val orientation = when (layout.orientationLock) {
            OrientationPolicy.LOCK_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            OrientationPolicy.UNLOCKED_USER -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (requestedOrientation != orientation) requestedOrientation = orientation
        if (toggled) {
            if (open) root.localCompanionHost.requestFocus() else focusGame()
        }
        updateOverlayPause()
    }

    private val ndsDisplay get() = LibretroCoreCoordinator.defaultInstance.ndsDisplay

    private fun isNdsSession() = viewModel.activeRomIdentity.value?.isValid == true &&
        LibretroCoreCoordinator.defaultInstance.activeSystem == SystemId.NDS

    private fun horizontalFold(geometry: WindowGeometrySnapshot?): RectPx? =
        geometry?.fold?.takeIf { it.orientation == FoldOrientation.HORIZONTAL }?.boundsInRoot

    /**
     * Applies the DS arrangement to the views: who has the second display, the hinge, and the DS
     * controls. Outside an NDS session this leaves the companion where it is and hides the controls.
     */
    private fun syncNdsDisplay() {
        val nds = isNdsSession()
        companionPresentation?.setNdsScreenShown(
            NdsDualScreenLayout.takesSecondDisplay(SystemId.NDS.takeIf { nds }, ndsDisplay.state)
        )
        syncNdsHinge()
        val root = adaptiveRoot ?: return
        val controls = ndsControls ?: return
        val shown = nds && !root.sheetOpen
        if (!shown) controls.releaseMic()
        controls.visibility = if (shown) View.VISIBLE else View.GONE
        placeNdsControls()
    }

    /** The fold moves relative to the game view whenever either is laid out again. */
    private fun syncNdsHinge() {
        val root = adaptiveRoot ?: return
        val emu = emulatorView ?: return
        val fold = horizontalFold(lastGeometry)?.takeIf { topology is DisplayTopology.SingleWindow }
        val rootAt = IntArray(2).also(root::getLocationInWindow)
        val emuAt = IntArray(2).also(emu::getLocationInWindow)
        emu.foldHinge = NdsDualScreenLayout.hingeInSurface(
            fold?.let { NdsRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) },
            left = emuAt[0] - rootAt[0], top = emuAt[1] - rootAt[1], width = emu.width, height = emu.height
        )
    }

    /** Keeps the DS controls on the game and off the HUD and the touch controls, see [NdsDualScreenLayout]. */
    private fun placeNdsControls() {
        val root = adaptiveRoot ?: return
        val controls = ndsControls?.takeIf { it.visibility == View.VISIBLE } ?: return
        val layout = root.resolved ?: return
        if (root.measuredWidth <= 0 || root.measuredHeight <= 0) return
        val layer = root.floatingChromeLayer
        val touch = root.touchControlsLayer
        val (preferredWidth, preferredHeight) = NdsControlStrip.preferredSizePx(resources.displayMetrics.density)
        val placed = NdsDualScreenLayout.placeControlStrip(
            layout = layout,
            touch = if (touch.visibility == View.VISIBLE) touch.geometry else TouchControlsGeometry.EMPTY,
            hudVisible = root.glanceHudHost.visibility == View.VISIBLE,
            windowWidth = root.measuredWidth,
            windowHeight = root.measuredHeight,
            safeInsets = InsetsPx(layer.paddingLeft, layer.paddingTop, layer.paddingRight, layer.paddingBottom),
            stripWidth = controls.measuredWidth.takeIf { it > 0 } ?: preferredWidth,
            stripHeight = controls.measuredHeight.takeIf { it > 0 } ?: preferredHeight
        ) ?: return
        controls.translationX = placed.left - layer.paddingLeft
        controls.translationY = placed.top - layer.paddingTop
    }

    /** (Re)builds the DS controls; their sizes are baked from density. */
    @SuppressLint("RtlHardcoded")
    private fun installNdsControls(root: AdaptiveRootContainer) {
        ndsControls?.let(root.floatingChromeLayer::removeView)
        val controls = NdsControlStrip(
            this,
            onSwap = { ndsDisplay.swapScreens() },
            onMic = { active -> LibretroCoreCoordinator.defaultInstance.setMicActive(active) },
            onMenu = ::showNdsMenu
        ).apply { visibility = View.GONE }
        ndsControls = controls
        root.floatingChromeLayer.addView(
            controls,
            // LEFT, not START: placeNdsControls() offsets it from the left edge in window pixels.
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.LEFT
            )
        )
    }

    private fun setNdsLayoutMode(mode: NdsLayoutMode) {
        ndsDisplay.setMode(mode)
        resolveAdaptiveLayout()
    }

    private fun returnSecondDisplayToCompanion() = setNdsLayoutMode(NdsLayoutMode.DS_BOTH_TOP_COMPANION_BOTTOM)

    private fun showNdsMenu() {
        val root = adaptiveRoot ?: return
        if (dialogActive || !isNdsSession()) return
        val core = LibretroCoreCoordinator.defaultInstance
        val modes = NdsDualScreenLayout.availableModes(
            hasSecondDisplay = topology is DisplayTopology.ExternalCompanionDisplay,
            hasHorizontalFold = horizontalFold(lastGeometry) != null
        )
        val lidClosed = core.ndsLidClosed
        DualDexComponents.showDialog(
            AlertDialog.Builder(this).setTitle("DS screens")
                .setSingleChoiceItems(
                    modes.map { it.label }.toTypedArray(), modes.indexOf(ndsDisplay.state.mode)
                ) { dialog, index ->
                    setNdsLayoutMode(modes[index])
                    dialog.dismiss()
                }
                .setNeutralButton(if (lidClosed) "Open lid" else "Close lid") { _, _ -> core.setLidClosed(!lidClosed) }
                .setNegativeButton("Cancel", null),
            owner = root
        )
    }

    private fun resumeIfAllowed() {
        if (!canRunLoop() || overlayPause.isPausedByOverlay) return
        // A worker may pause at any time, so the gate checks again and starts in one step.
        pauseGate.startUnlessPaused {
            emulatorView?.resumeEmulationLoop()
            audioDriver.start()
        }
    }

    private fun updateOverlayPause(resumeOnClose: Boolean = true) {
        val open = adaptiveRoot?.sheetOpen == true
        val action = overlayPause.onOverlayStateChanged(
            sheetOpen = open,
            obscuresOverHalfGame = adaptiveRoot?.resolved?.modalSheetObscuresOverHalfGame == true,
            autoPauseEnabled = settingsManager.isAutoPauseOnModalOverlayEnabled,
            isGameRunning = canRunLoop() && viewModel.activeRomIdentity.value?.isValid == true
        )
        when (action) {
            OverlayAutoPauseController.Action.PAUSE_EMULATION -> {
                releaseAllEmulationInputs()
                emulatorView?.pauseEmulationLoop()
            }
            OverlayAutoPauseController.Action.RESUME_EMULATION -> if (resumeOnClose) resumeIfAllowed()
            OverlayAutoPauseController.Action.NONE -> Unit
        }
    }

    private fun backTargetScreen(): CompanionScreenView? =
        currentCompanionScreenView?.takeIf { adaptiveRoot?.localCompanionVisible == true }
            ?: companionPresentation?.visibleCompanionScreenView

    private fun resolveBackAction(): BackAction {
        val screen = backTargetScreen()
        return BackNavigationPolicy.resolve(
            // A Back forwarded by the presentation may arrive while the main dialog owns focus.
            hasTransientPopup = exitDialog?.isShowing == true,
            canDocsWebViewGoBack = screen?.canHandleDocsBackPress() == true,
            isModalCompanionSheetOpen = adaptiveRoot?.sheetOpen == true,
            canNavigateBackFromSecondaryScreen = screen?.canNavigateBackFromSecondaryScreen() == true,
            isLaunchedFromFrontend = session.launchedFromFrontend,
            hasActiveRomSession = viewModel.activeRomIdentity.value?.isValid == true
        )
    }

    private val sheetBackPreview = PredictiveBackSheetController()

    private val layeredBack = object : OnBackPressedCallback(true) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) =
            showSheetBackPreview(sheetBackPreview.start(resolveBackAction(), backEvent.progress))

        override fun handleOnBackProgressed(backEvent: BackEventCompat) =
            showSheetBackPreview(sheetBackPreview.update(resolveBackAction(), backEvent.progress))

        override fun handleOnBackCancelled() {
            sheetBackPreview.end()
            showSheetBackPreview(null)
        }

        override fun handleOnBackPressed() {
            if (editingTouchLayout) {
                handleOnBackCancelled()
                closeTouchLayoutEditor()
                return
            }
            val action = resolveBackAction()
            if (sheetBackPreview.commit(action)) navigateBack(action) else showSheetBackPreview(null)
        }
    }

    /** Only moves views. The sheet closes, and emulation resumes, when Back commits. */
    private fun showSheetBackPreview(progress: Float?) {
        val root = adaptiveRoot ?: return
        if (progress != null) root.previewSheetBackProgress(progress) else root.cancelSheetBackPreview()
    }

    /**
     * Escape and the companion window's Back call this directly, not through the dispatcher, so
     * they cannot be mistaken for the end of a Back gesture still in progress on this window.
     */
    private fun navigateBack(action: BackAction) {
        val screen = backTargetScreen()
        // A committed close animates on from the previewed position instead.
        if (action != BackAction.CLOSE_MODAL_SHEET) showSheetBackPreview(null)
        when (action) {
            BackAction.DISMISS_TRANSIENT_POPUP -> exitDialog?.cancel()
            BackAction.DOCS_WEBVIEW_GO_BACK -> screen?.handleDocsBackPress()
            BackAction.CLOSE_MODAL_SHEET -> setSheetOpen(false)
            BackAction.COMPANION_SECONDARY_BACK -> screen?.handleBackFromSecondary()
            BackAction.MOVE_TASK_TO_BACK -> moveTaskToBack(true)
            BackAction.SHOW_EXIT_CONFIRM_DIALOG -> showExitDialog()
            BackAction.SYSTEM_BACK_FINISH -> finish()
        }
    }

    private fun showExitDialog() {
        if (exitDialog != null || isFinishing || isDestroyed) return
        releaseAllEmulationInputs()
        emulatorView?.pauseEmulationLoop()
        val dialog = AlertDialog.Builder(this)
            .setTitle("Exit DualDex?")
            .setNegativeButton("Resume", null)
            .setPositiveButton("Exit DualDex") { _, _ ->
                // finish() enters the owner-checked onPause battery flush and auto-resume save.
                finish()
            }
            .setOnKeyListener { _, _, event -> inputRouter.onKeyEvent(event, InputOwnershipState.DIALOG) }
            .create()
        exitDialog = dialog
        dialog.setOnDismissListener {
            exitDialog = null
            resumeIfAllowed()
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    /** Plays a ROM forwarded by [FrontendLaunchActivity]; any other intent ends frontend mode. */
    private fun handleLaunchIntent(intent: Intent) {
        val path = intent.getStringExtra(FrontendLaunchActivity.EXTRA_ROM_PATH)
        session.launchedFromFrontend = path != null
        if (path != null) handleSelectedRom(Uri.fromFile(File(path)), intent.getStringExtra(FrontendLaunchActivity.EXTRA_TITLE))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DualDexComponents.onDialogVisibilityChanged = dialogObserver
        // SDK 35+ enforces all of this; set it explicitly so older releases lay out the same way.
        // AdaptiveRootContainer keeps content out of the bar and cutout insets.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
        @Suppress("DEPRECATION")
        window.setSoftInputMode(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            else WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        applySystemBars()
        devices?.registerInputDeviceListener(deviceListener, null)
        val start = EmulationSessionPolicy.classifyStart(
            hasSavedState = savedInstanceState != null,
            sessionInitialized = session.isInitialized
        )
        val plan = EmulationSessionPolicy.startPlan(start)
        Log.i("DualDex", "MainActivity.onCreate: $start")
        if (plan.initializeCore) CoreOwner.process.claim(session.coreOwnerToken)
        onBackPressedDispatcher.addCallback(this, layeredBack)
        if (session.pendingCoverSha == null) {
            session.pendingCoverSha = savedInstanceState?.getString(STATE_PENDING_COVER_SHA)
        }
        // Bound per instance, so a ROM switch that outlives an activity drives the live one.
        session.onRefreshHomeScreen = {
            companionPresentation?.refreshHomeScreen()
            currentCompanionScreenView?.refreshHomeScreen()
        }
        session.onScanLibrary = { scanCurrentLibrary() }
        // Pause stays synchronous on any thread (callers stop the loop before touching the core);
        // only the view-bound input release is posted.
        val saves = saveStateManager
        session.loadedGameGeneration = { saves.loadedGameGeneration }
        session.onStopLoop = { emulatorView?.pauseEmulationLoop() }
        session.onReleaseInputs = { releaseAllEmulationInputs() }
        session.onRestartLoop = {
            if (activityResumed) {
                updateOverlayPause(resumeOnClose = false)
                resumeIfAllowed()
            } else {
                // A switch that finished while paused restarted audio; onResume restarts
                // both the loop and audio.
                audioDriver.stop()
            }
        }
        lastAppliedDensityDpi = resources.configuration.densityDpi
        lastAppliedUiModeNight = ConfigChangeDelta.nightBits(resources.configuration.uiMode)

        try {
            if (plan.initializeCore) {
                // 1. Initialize QuickJS damage calculator engine in background
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    try {
                        DamageCalculator.initialize(applicationContext)
                    } catch (e: Throwable) {
                        Log.e("DualDex", "Failed to init DamageCalculator: ${e.message}")
                    }
                }

                // 2. Load ROM Hack JSON profiles from assets
                session.loadedProfiles = ProfileLoader.loadProfilesFromAssets(this)
                CommunityManifestRegistry.active =
                    CommunityManifestRegistry(CommunityManifestStore(filesDir), session.loadedProfiles)
                Log.i("DualDex", "Loaded ${loadedProfiles.size} ROM hack profiles.")

                // 3. Initialize mGBA Libretro core
                val libDir = applicationInfo.nativeLibraryDir
                val coreFile = CoreLocator.locate(libDir)
                val loaded = coreFile != null &&
                    LibretroCoreCoordinator.defaultInstance.loadCore(coreFile.absolutePath)
                Log.i("DualDex", "Loaded mGBA Libretro core: $loaded (path=${coreFile?.absolutePath}, dir=$libDir)")
                session.isCoreLoaded = loaded
                if (loaded) {
                    session.coreLoadFailureMessage = null
                } else {
                    val message = UserFacingErrorMapper.missingCore()
                    session.coreLoadFailureMessage = message
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }

                // The holder flushes at termination, after this activity is gone: hand it the
                // process-wide save manager, never anything that captures the activity.
                session.flushBatterySave = { identity -> saves.flushBatterySave(identity, mirrorSafAsync = true) }
                importRestoredSavesOnStartup()
            }

            // 4. Register DisplayManager listener for AYN Thor secondary display
            displayManager = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            displayManager?.registerDisplayListener(this, null)

            // 5. Apply feature gates
            if (settingsManager.isSchemaReadOnly) {
                Toast.makeText(
                    this,
                    "Settings and saves belong to a newer DualDex version; changes stay disabled to protect your data.",
                    Toast.LENGTH_LONG
                ).show()
            }
            syncEffectiveRewindBinding(syncCoordinatorRewindFlag = true)
            viewModel.setBattleAutoOpenEnabled(settingsManager.isBattleAutoOpenEnabled)
            viewModel.setInteractiveBattleControlsEnabled(settingsManager.isInteractiveBattleControlsEnabled)
            viewModel.setMoveTileDamageShown(settingsManager.isMoveTileDamageShown)
            viewModel.setMoveTileEffectivenessShown(settingsManager.isMoveTileEffectivenessShown)

            // 5.5 Input defaults (#153): one-time AYN/Retroid A/B swap for untouched configs
            settingsManager.migrateSwapABDefault(Build.MANUFACTURER, Build.BRAND, Build.MODEL)
            settingsManager.registerChangeListener(inputPrefsListener)
            // Arm RetroAchievements hardcore policy and saved-token sign-in before launch intents run.
            com.dualdex.retroachievements.RetroAchievementsService.get(applicationContext)
            com.dualdex.library.CoverArt.pickRequest = { sha ->
                session.pendingCoverSha = sha
                pickCoverLauncher.launch(arrayOf("image/*"))
            }
            viewModel.championsSession.requestPkFile = { inspectPkLauncher.launch(arrayOf("*/*")) }
            com.dualdex.library.PatchFlow.pickPatchRequest = {
                runOnUiThread { pickPatchLauncher.launch(arrayOf("*/*")) }
            }
            if (!session.isNuzlockeAttached) {
                viewModel.attachNuzlockeStore(
                    com.dualdex.nuzlocke.NuzlockeStore(File(filesDir, "nuzlocke"))
                )
                session.isNuzlockeAttached = true
            }
            com.dualdex.emulator.storage.SaveShareStore.requestFolderPicker = { initial ->
                runOnUiThread { chooseShareSavesFolderLauncher.launch(initial) }
            }
            CommunityManifestRegistry.requestImport = {
                runOnUiThread { importCommunityManifestLauncher.launch(arrayOf("*/*")) }
            }
            SaveBackupExporter.requestBackupExport = {
                runOnUiThread { startBackupExportFlow() }
            }
            viewModel.cheatFileTransfer.showImportPicker = {
                runOnUiThread { importCheatsLauncher.launch(arrayOf("*/*")) }
            }
            viewModel.cheatFileTransfer.showExportPicker = { name ->
                runOnUiThread { exportCheatsLauncher.launch(name) }
            }

            viewModel.chronicleExport.launchPicker = { format, fileName ->
                exportChronicleLaunchers.getValue(format).launch(fileName)
            }
            TouchLayoutEditorOverlayView.requestOpen = ::openTouchLayoutEditor

            // 6. Setup display UI
            DualDexTheme.style = settingsManager.companionVisualStyle
            setContentView(buildAdaptiveRoot())
            // Before any companion is built: both screens' settings and save pickers go through these.
            displayAudioBinding.install()
            SaveStateScreenView.hostPickerRegistry = activityResultRegistry
            setupDisplays()
            syncEffectiveRewindBinding(syncCoordinatorRewindFlag = false)

            CommunityManifestRegistry.active?.let { registry ->
                lifecycleScope.launch {
                    registry.state.map { state -> state.listing.installed.filter { it.enabled } }
                        .distinctUntilChanged()
                        .collectIndexed { index, _ ->
                            // The first value too: it may have changed while no activity was alive.
                            com.dualdex.library.PatchFlow.refreshCompatibility { loadedProfiles }
                            if (index > 0) scanCurrentLibrary()
                        }
                }
            }
            lifecycleScope.launch {
                LibretroCoreCoordinator.defaultInstance.raHardcoreChanges.collect {
                    syncEffectiveRewindBinding(syncCoordinatorRewindFlag = false)
                }
            }
            ControllerInputRouter.driveTurbo(lifecycleScope)

            lifecycleScope.launch {
                viewModel.isInBattle.collect { inBattle ->
                    applyBattleDecision(
                        session.battleAutoOpenCoordinator.onBattleStateChanged(
                            inBattle = inBattle,
                            isAutoOpenEnabled = viewModel.isBattleAutoOpenEnabled.value,
                            isAchievementsOpen = viewModel.achievementsOpen.value,
                            currentTab = viewModel.selectedTab.value,
                            companionHostMode = currentCompanionHostMode(),
                            isSheetOpen = adaptiveRoot?.sheetOpen == true,
                            isTextEditorFocused = hasFocusedTextEditor()
                        )
                    )
                }
            }

            // Re-apply the remembered speed step whenever the active ROM changes.
            lifecycleScope.launch {
                viewModel.activeRomIdentity.collect { id ->
                    if (id == null) {
                        releaseAllEmulationInputs()
                    }
                    updateOverlayPause()
                    val valid = id?.takeIf { it.isValid }
                    val speed = settingsManager.romSpeed(valid?.storageKey)
                    emulatorView?.setSpeedMultiplier(speed)
                    touchOverlay?.fastForwardActive = speed > 1
                    // Rebinds here, not in handleSelectedRom, so a switch that finished during or
                    // across a recreation still reaches this activity's surface and companion.
                    emulatorView?.smartFastForward = valid?.let { createSmartFastForward(it, viewModel.activeGameId.value) }
                    // A DS game may take the second display or the fold; any other gives them back.
                    resolveAdaptiveLayout()
                    companionPresentation?.refreshHomeScreen()
                    currentCompanionScreenView?.refreshHomeScreen()
                    companionPresentation?.refreshSavesTab()
                    currentCompanionScreenView?.refreshSavesTab()
                }
            }
            val patchRefreshTracker = com.dualdex.library.PatchRefreshTracker(
                (com.dualdex.library.PatchFlow.status.value as? com.dualdex.library.PatchFlow.Status.Saved)?.saveId
            )
            lifecycleScope.launch {
                com.dualdex.library.PatchFlow.status.collect { st ->
                    patchRefreshTracker.onPatchStatus(
                        status = st,
                        currentFolderUri = { settingsManager.romsFolderUri },
                        triggerScan = { scanCurrentLibrary() }
                    )
                }
            }

            // 7. Scan saved ROMs folder and private patched ROMs
            try {
                scanCurrentLibrary()
            } catch (e: Exception) {
                Log.w("DualDex", "Failed to scan ROM library: ${e.message}")
            }

            // 7.5 Check and migrate legacy saves from previous app version on first open
            if (!settingsManager.legacySavesCheckedOnFirstOpen) {
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val migration = saveStateManager.checkAndMigrateLegacySavesOnFirstOpen()
                        settingsManager.legacySavesCheckedOnFirstOpen = true
                        if (migration.filesFound > 0) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    this@MainActivity,
                                    "DualDex found ${migration.filesFound} legacy save file(s) across ${migration.gameTitles.size} game(s). Ready to play!",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("DualDex", "Error checking legacy saves on startup: ${e.message}", e)
                    }
                }
            }

            // 8. Start background memory poller (10Hz). startPolling() returns early while a
            // poller is active, so a recreation keeps the surviving loop instead of adding one.
            viewModel.startPolling(100L)

            if (plan.handleLaunchIntent) handleLaunchIntent(intent)
            if (plan.restoreSavedRom) restoreRomFromSavedState(savedInstanceState)
            session.hasHandledInitialLaunchIntent = true
        } catch (e: Throwable) {
            Log.e("DualDex", "Fatal error in onCreate: ${e.message}", e)
            Toast.makeText(
                this,
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorContext.STARTUP),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Runs before the library scan and any ROM load; captures only the session and application context. */
    private fun importRestoredSavesOnStartup() {
        val holder = session
        val app = applicationContext
        holder.startupRestoreImport = holder.sessionScope.launch {
            val outcome = CloudBackupRestoreCoordinator.create(app).importNonConflictingOnStartup()
            if (outcome.imported == 0) return@launch
            withContext(Dispatchers.Main) {
                holder.onScanLibrary?.invoke()
                Toast.makeText(app, CloudRestoreUiModel.resultMessage(outcome), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun onRestoredSavesImported() {
        scanCurrentLibrary()
        companionPresentation?.refreshSavesTab()
        currentCompanionScreenView?.refreshSavesTab()
    }

    /** After process death the session is empty: reload the ROM that was running, with auto-resume. */
    private fun restoreRomFromSavedState(state: Bundle?) {
        if (state == null) return
        session.launchedFromFrontend = state.getBoolean(STATE_FROM_FRONTEND)
        val saved = state.getString(STATE_ROM_URI) ?: return
        handleSelectedRom(
            uri = Uri.parse(saved),
            preferredTitle = state.getString(STATE_ROM_TITLE),
            isDurable = state.getBoolean(STATE_ROM_DURABLE, true)
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_FROM_FRONTEND, session.launchedFromFrontend)
        session.pendingCoverSha?.let { outState.putString(STATE_PENDING_COVER_SHA, it) }
        // The running ROM, or one still loading, is worth reloading after process death.
        session.romToPersist(hasRunningRom = viewModel.activeRomIdentity.value?.isValid == true)?.let { rom ->
            outState.putString(STATE_ROM_URI, rom.pathOrUri)
            outState.putString(STATE_ROM_TITLE, rom.title)
            outState.putBoolean(STATE_ROM_DURABLE, rom.isDurable)
        }
    }

    private fun createSmartFastForward(identity: RomIdentity, gameId: Int): SmartFastForward? {
        if (!identity.isValid) return null
        val core = LibretroCoreCoordinator.defaultInstance
        val sha = identity.sha256.lowercase()
        // Profile-layout reads (gMain address, player location) only for the exact verified ROM, by
        // the same gate as the companion; any other ROM keeps the IWRAM-only gMain discovery, except
        // a community-matched one, which SmartFastForward never reads.
        val trust = viewModel.runtimeRomTrust.value
        val exact = SmartFastForward.mayReadProfileMemory(trust, identity.sha256)
        return SmartFastForward(
            memory = { address, length -> core.readGbaMemory(address, length) },
            knownMainAddress = if (exact) core.mainStructAddress(gameId) else 0,
            learned = SmartFastForward.Learned.decode(settingsManager.smartFastForwardLearned(sha)),
            location = {
                if (!exact) null
                else core.readPlayerLocation(gameId)?.let { SmartFastForward.packLocation(it.mapGroup, it.mapNum, it.x, it.y) }
            },
            onLearned = { settingsManager.setSmartFastForwardLearned(sha, it.encode()) },
            isEnabled = { settingsManager.isSmartFastForwardEnabled },
            trust = { viewModel.runtimeRomTrust.value },
        )
    }

    private fun handleSelectedRom(
        uri: Uri,
        preferredTitle: String? = null,
        isDurable: Boolean = true,
        previousDurableUriToRelease: String? = null,
        newlyAcquiredPersistableGrant: Boolean = false,
        trackAsPersistedLibraryRom: Boolean = false
    ) {
        // Resolved now, on the main thread: the switch may outlive this activity instance, so the
        // callbacks below go through the retained session, never this instance's views.
        val holder = session
        val vm = holder.companionViewModel
        val manager = romSessionManager
        val profiles = loadedProfiles
        val app = applicationContext
        val prefs = settingsManager
        val loadTicket = holder.beginRomLoad(uri.toString(), preferredTitle, isDurable)
        holder.sessionScope.launch {
            holder.startupRestoreImport?.join()
            var pause: PauseTicket? = null
            val result = manager.switchRom(
                uri = uri,
                loadedProfiles = profiles,
                preferredTitle = preferredTitle,
                isDurable = isDurable,
                // Only the stepping loop is suspended here. Calling the GLSurfaceView
                // onPause()/onResume() pair instead would tear down the render thread for the
                // whole switch; because opening a ROM does not pause the Activity, the matching
                // onResume() never arrives and the top screen stays black. Both callbacks resolve
                // the activity bound at call time, so a recreation mid-switch drives the new one.
                onEmulationPause = { pause = vm.pauseEmulation() },
                onEmulationResume = {
                    vm.resumeEmulation(pause)
                    // Companion refresh follows from activeRomIdentity in the live activity.
                    android.os.Handler(android.os.Looper.getMainLooper()).post { vm.selectTab(CompanionTab.PARTY) }
                },
                // A cleared session, or one a newer session took the core from, must not switch.
                isSessionAlive = { !holder.isCleared && CoreOwner.process.isOwner(holder.coreOwnerToken) }
            )

            withContext(Dispatchers.Main) {
                // No post-exit toasts or UI work once the session is gone.
                if (holder.isCleared) return@withContext
                holder.finishRomLoad(
                    ticket = loadTicket,
                    success = result is com.dualdex.emulator.SwitchResult.Success,
                    pathOrUri = uri.toString(),
                    title = preferredTitle,
                    isDurable = isDurable
                )
                val libraryPrefs = com.dualdex.library.LibraryPrefs(app)
                val persistedLibraryUris = libraryPrefs.persistedRomUris().toSet()
                when (result) {
                    is com.dualdex.emulator.SwitchResult.Success -> {
                        libraryPrefs.recordLastPlayed(
                            uriString = uri.toString(),
                            sha256 = result.identity.sha256,
                            playedAtMs = System.currentTimeMillis()
                        )
                        if (trackAsPersistedLibraryRom && isDurable) {
                            libraryPrefs.addPersistedRomUri(uri.toString())
                            holder.onScanLibrary?.invoke()
                        }
                        if (previousDurableUriToRelease != null) {
                            RomUriPermissionManager.releasePersistableReadPermissionIfRedundant(
                                contentResolver = app.contentResolver,
                                oldUriStr = previousDurableUriToRelease,
                                newUriStr = uri.toString(),
                                protectedUris = setOfNotNull(
                                    prefs.romsFolderUri,
                                    prefs.savesFolderUri
                                ) + persistedLibraryUris
                            )
                        }
                        // The resume card reads the last-played record written just above.
                        holder.onRefreshHomeScreen?.invoke()
                        Toast.makeText(
                            app,
                            RomCompatibilityMessages.loadedMessage(
                                result.profile, vm.runtimeRomTrust.value.status, preferredTitle
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    is com.dualdex.emulator.SwitchResult.Failure -> {
                        if (newlyAcquiredPersistableGrant) {
                            RomUriPermissionManager.releasePersistableReadPermissionOnFailure(
                                contentResolver = app.contentResolver,
                                candidateUriStr = uri.toString(),
                                currentContinueUriStr = prefs.lastPlayedRomUri,
                                protectedUris = setOfNotNull(
                                    prefs.romsFolderUri,
                                    prefs.savesFolderUri
                                ) + persistedLibraryUris,
                                isNewlyAcquired = true
                            )
                        }
                        val wasContinueTarget = prefs.lastPlayedRomUri == uri.toString()
                        if (wasContinueTarget && result.isAccessError) {
                            prefs.clearLastPlayedRom()
                            holder.onRefreshHomeScreen?.invoke()
                            Toast.makeText(
                                app,
                                UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.ROM),
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            if (result.isAccessError) {
                                holder.onScanLibrary?.invoke()
                            }
                            Toast.makeText(
                                app,
                                UserFacingErrorMapper.forRomSwitchFailure(
                                    failure = result,
                                    coreMissing = holder.coreLoadFailureMessage != null
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }
    }

    /**
     * Builds the permanent root with the game pane already attached. Called once per activity
     * instance from onCreate; no later display, style, or density change detaches the emulator
     * surface again.
     */
    private fun buildAdaptiveRoot(): AdaptiveRootContainer {
        val emu = EmulatorSurfaceView(this, inputManager = session.inputManager).apply {
            setStretchToFit(settingsManager.isStretchToFitEnabled)
            setShaderFilter(settingsManager.shaderFilter)
            setSpeedMultiplier(settingsManager.romSpeed(viewModel.activeRomIdentity.value?.storageKey))
            setSwapAB(settingsManager.swapAB)
            setShortcutHandler(::onControllerShortcut)
            setTriggerHoldHandler(::onTriggerHold)
            setRewindChordEnabled(currentEffectiveRewindHotkey() == RewindHotkey.SELECT_L1)
            setChordHandler { chord ->
                when (chord.id) {
                    InputManager.CHORD_TOGGLE_FAST_FORWARD -> post {
                        val speed = toggleFastForward()
                        touchOverlay?.fastForwardActive = speed > 1
                        Toast.makeText(this@MainActivity, "Speed ${speed}x", Toast.LENGTH_SHORT).show()
                    }
                    InputManager.CHORD_REWIND -> post {
                        triggerRewindShortcut()
                    }
                }
            }
        }
        emulatorView = emu
        emu.onEffectiveSpeedChanged = { rate -> audioDriver.speedMultiplier = rate }
        // Smart fast-forward for an already-running ROM is bound by the activeRomIdentity
        // collector in onCreate, which also covers a switch that finishes later.
        var dsShortcuts = 0
        val overlay = TouchOverlayView(this) { mask ->
            val blocked = dialogActive || editingTouchLayout || overlayPause.isPausedByOverlay || adaptiveRoot?.sheetOpen == true
            if (mask == 0 || !blocked) {
                // The native DS host reserves L2/R2 for the lid. Use the strip's actions instead.
                val shortcuts = mask and (InputManager.BTN_L2 or InputManager.BTN_R2)
                val changed = dsShortcuts xor shortcuts
                dsShortcuts = shortcuts
                emu.setTouchMask(mask and shortcuts.inv())
                if (changed and InputManager.BTN_L2 != 0) {
                    LibretroCoreCoordinator.defaultInstance.setMicActive(shortcuts and InputManager.BTN_L2 != 0)
                }
                if (changed and shortcuts and InputManager.BTN_R2 != 0) ndsDisplay.swapScreens()
            }
        }.apply {
            managedVisibility = true
            onUtilityAction = ::onTouchUtility
            onGamepadCapabilityChanged = { capable ->
                if (!capable) restoreFromAutoHide()
                // Connecting hides untouched controls at once; let them fade like the first input does.
                else if (session.lastInputSource != LastInputSource.TOUCH && !editingTouchLayout) beginTouchAutoHide()
                resolveAdaptiveLayout()
            }
            fastForwardActive = emu.getSpeedMultiplier() > 1
        }
        touchOverlay = overlay
        syncTouchSettings()
        val frame = GameFrameLayout(this, viewModel, settingsManager).apply { setGameView(emu) }
        gameFrameLayout = frame
        emu.onNdsPlacementsChanged = { resolveAdaptiveLayout() }
        emu.onVideoGeometryChanged = { geometry ->
            frame.videoAspect = geometry.displayAspect
            resolveAdaptiveLayout()
        }
        val glanceHud = BattleGlanceHudView(this, viewModel) { openBattleTab -> onGlanceHudExpand(openBattleTab) }
        return AdaptiveRootContainer(this, frame, overlay, glanceHud).also { root ->
            adaptiveRoot = root
            root.onGameTouch = ::focusGame
            root.onToggle = ::toggleCompanion
            root.onRecoverTouch = { recordInput(LastInputSource.TOUCH) }
            root.onGeometryChanged = { resolveAdaptiveLayout() }
            root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                syncNdsHinge()
                placeNdsControls()
            }
            // The controls also move without a layout pass, e.g. when their scale changes.
            overlay.onGeometryRebuilt = ::placeNdsControls
            installNdsControls(root)
            ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
                fun edges(types: Int) = insets.getInsets(types).let { EdgeInsetsPx(it.left, it.top, it.right, it.bottom) }
                val render = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                root.updateInsets(
                    edges(render), edges(render or WindowInsetsCompat.Type.systemGestures()),
                    edges(WindowInsetsCompat.Type.ime())
                )
                WindowInsetsCompat.CONSUMED
            }
        }
    }

    private val bars by lazy { WindowInsetsControllerCompat(window, window.decorView) }

    /** Off only while a desktop user has asked (F11 / Alt+Enter) to keep the system bars on screen. */
    private var immersive = true

    private fun applySystemBars() {
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        // The window background behind the bars is always black.
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        if (immersive) bars.hide(WindowInsetsCompat.Type.systemBars())
        else bars.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun focusGame() {
        companionPresentation?.let { presentation ->
            presentation.visibleCompanionScreenView?.requestFocus()
            presentation.window?.let { WindowInsetsControllerCompat(it, it.decorView).hide(WindowInsetsCompat.Type.ime()) }
        }
        emulatorView?.requestFocus()
        bars.hide(WindowInsetsCompat.Type.ime())
    }

    private fun onTriggerHold(trigger: InputManager.Trigger, held: Boolean) {
        if (trigger == InputManager.Trigger.L2) {
            l2PressTracker.onL2HoldChanged(held)
            return
        }
        if (settingsManager.triggerShortcutMode != TriggerShortcutMode.HOLD_SPEED) {
            holdSpeedState.reset()
            emulatorView?.holdSpeed = 0f
            return
        }
        val emu = emulatorView ?: return
        emu.holdSpeed = holdSpeedState.onTriggerHold(trigger, held)
    }

    /** Explicit speed step: applied now and remembered for this ROM (and as the global default). */
    private fun applySpeedStep(speed: Int) {
        emulatorView?.setSpeedMultiplier(speed)
        touchOverlay?.fastForwardActive = speed > 1
        settingsManager.setRomSpeed(viewModel.activeRomIdentity.value?.takeIf { it.isValid }?.storageKey, speed)
    }

    private fun syncTouchSettings() {
        session.inputManager.touchTurbo = settingsManager.touchTurbo // The input router enforces Hardcore.
        touchOverlay?.apply {
            mode = settingsManager.touchOverlayMode
            utilityOnlyMode = mode.toTouchControlsPreference() == TouchControlsPreference.HYBRID_UTILITY_ONLY
            controlsScale = settingsManager.touchControlsScale
            controlsOpacity = settingsManager.touchControlsOpacity
            ergonomics = settingsManager.touchErgonomics
            skin = settingsManager.touchVisualSkin
            floatingStick = FloatingStickConfig(settingsManager.floatingStickDiagonalBias)
                .takeIf { settingsManager.isFloatingStickEnabled }
            autoHideOnGamepad = mode == TouchOverlayMode.AUTO && settingsManager.isTouchAutoHideOnGamepad
        }
    }

    /** Selects the button set and custom layout for the running console and window shape. */
    private fun syncTouchProfile(layout: ResolvedAdaptiveLayout, geometry: WindowGeometrySnapshot) {
        val overlay = touchOverlay ?: return
        val controls = layout.touchControlsRect ?: return
        val video = emulatorView?.currentVideoGeometry
        val key = TouchLayoutProfileKey(
            TouchPosture.resolve(
                geometry.windowBoundsPx.width, geometry.windowBoundsPx.height, geometry.density, layout.touchControlsLayout
            ),
            when {
                isNdsSession() -> TouchConsoleProfile.NDS
                video != null -> TouchConsoleProfile.fromFrame(video.fbWidth, video.fbHeight)
                else -> TouchConsoleProfile.GBA
            }
        )
        touchProfileKey = key
        overlay.consoleProfile = key.consoleProfile
        overlay.customLayout = settingsManager.touchLayout(key)
        val dock = layout.companionPaneRect?.takeIf {
            layout.companionHostMode == CompanionHostMode.DOCKED_RIGHT || layout.companionHostMode == CompanionHostMode.DOCKED_BOTTOM
        }
        overlay.stickPassThroughInView = listOfNotNull(dock?.let {
            RectPx(it.left - controls.left, it.top - controls.top, it.right - controls.left, it.bottom - controls.top)
        })
        overlay.exclusionsInView = layout.touchExclusions(geometry.fold)
        overlay.ndsScreensInView = if (key.consoleProfile == TouchConsoleProfile.NDS) {
            val emu = emulatorView ?: return
            val game = layout.gamePaneRect ?: return
            val dx = game.left + emu.left - controls.left
            val dy = game.top + emu.top - controls.top
            emu.ndsPlacements.map { (screen, r) ->
                NdsPlacement(screen, NdsRect(r.left + dx, r.top + dy, r.right + dx, r.bottom + dy))
            }
        } else null
    }

    private fun editorTarget(key: TouchLayoutProfileKey, controls: RectPx, overlay: TouchOverlayView) = TouchLayoutEditorTarget(
        key, controls,
        // Always the full control set at rest, even from Utility Only mode or with the floating stick on.
        overlay.layoutRequest(controls.width, controls.height)
            .copy(customLayout = TouchCustomLayout.DEFAULT, utilityOnly = false, floatingStick = false)
    )

    /** Pauses the game and opens the layout editor over its last frame. */
    private fun openTouchLayoutEditor() {
        val root = adaptiveRoot ?: return
        val overlay = touchOverlay ?: return
        val host = root.parent as? FrameLayout ?: return
        if (editingTouchLayout || dialogActive || isFinishing || isDestroyed) return
        if (settingsManager.isSchemaReadOnly) {
            Toast.makeText(this, "Settings are read-only in this version of DualDex.", Toast.LENGTH_SHORT).show()
            return
        }
        editingTouchLayout = true
        releaseAllEmulationInputs()
        emulatorView?.pauseEmulationLoop()
        overlay.restoreFromAutoHide()
        setSheetOpen(false)
        resolveAdaptiveLayout()
        val controls = root.resolved?.touchControlsRect
        val geometry = lastGeometry
        val key = touchProfileKey
        if (controls == null || controls.isEmpty || geometry == null || key == null) {
            closeTouchLayoutEditor()
            Toast.makeText(this, "This window is too small for touch controls.", Toast.LENGTH_SHORT).show()
            return
        }
        overlay.suppressDrawing = true
        val editor = TouchLayoutEditorOverlayView(
            context = this,
            target = editorTarget(key, controls, overlay),
            skin = settingsManager.touchVisualSkin,
            globalOpacity = settingsManager.touchControlsOpacity,
            loadLayout = settingsManager::touchLayout,
            onSave = { layouts ->
                settingsManager.setTouchLayouts(layouts)
                closeTouchLayoutEditor()
            },
            onCancel = ::closeTouchLayoutEditor
        )
        editor.windowInsetsPx = geometry.touchSafeInsets
        touchLayoutEditor = editor
        host.addView(editor, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        editor.requestFocus() // So a gamepad or keyboard can edit at once.
        root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    /** Leaves the editor, discarding unsaved edits, and resumes the game. */
    private fun closeTouchLayoutEditor() {
        touchLayoutEditor?.let { (it.parent as? FrameLayout)?.removeView(it) }
        touchLayoutEditor = null
        editingTouchLayout = false
        touchOverlay?.suppressDrawing = false
        adaptiveRoot?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        resolveAdaptiveLayout()
        focusGame()
        resumeIfAllowed()
    }

    private fun onTouchUtility(action: TouchUtilityAction) {
        if (dialogActive || adaptiveRoot?.sheetOpen == true) return
        when (action) {
            TouchUtilityAction.COMPANION -> toggleCompanion()
            TouchUtilityAction.FAST_FORWARD -> emulatorView?.toggleFastForward()?.let(::applySpeedStep)
            TouchUtilityAction.REWIND -> triggerRewindShortcut(requireHotkeyEnabled = false)
            TouchUtilityAction.PAUSE_SAVE -> showStateMenu()
        }
    }

    /** Toggles a sheet or collapsed rail; a companion that is already docked gets focus instead. */
    private fun toggleOrFocusCompanion() {
        val root = adaptiveRoot ?: return
        when {
            railCollapsed || root.resolved?.companionHostMode?.isModal == true -> toggleCompanion()
            companionPresentation?.isShowingNdsScreen == true -> returnSecondDisplayToCompanion()
            topology is DisplayTopology.ExternalCompanionDisplay -> setupDisplays()
            else -> root.localCompanionHost.requestFocus()
        }
    }

    private fun showStateMenu() {
        val root = adaptiveRoot ?: return
        val identity = viewModel.activeRomIdentity.value?.takeIf { it.isValid }
        fun current() = identity != null && identity == viewModel.activeRomIdentity.value &&
            CoreOwner.process.isOwner(session.coreOwnerToken)
        val companion = "Open Full Companion"
        val layoutPreset = "Layout: ${AdaptivePresetPolicy.labelFor(settingsManager.userLayoutOverride)}"
            .takeIf { topology is DisplayTopology.SingleWindow }
        val items = listOfNotNull(
            "Quick Save".takeIf { identity != null }, "Quick Load".takeIf { identity != null }, companion, layoutPreset
        ).toTypedArray()
        DualDexComponents.showDialog(
            AlertDialog.Builder(this).setTitle("Save / Load")
                .setItems(items) { _, index ->
                    when (items[index]) {
                        layoutPreset -> showLayoutPresetPicker()
                        companion -> toggleOrFocusCompanion()
                        "Quick Save" -> if (current()) quickStateShortcut(DesktopShortcut.QUICK_SAVE)
                        "Quick Load" -> DualDexComponents.confirm(
                            this, "Quick Load?", "Replace current progress with the quick save?",
                            "Load", owner = root, isCurrent = ::current
                        ) { quickStateShortcut(DesktopShortcut.QUICK_LOAD) }
                    }
                }
                .setNegativeButton("Cancel", null),
            owner = root
        )
        if (current() && canRunLoop()) {
            stateMenuPaused = true
            emulatorView?.pauseEmulationLoop()
        }
    }

    /** Tokens are read at view construction, so a style change rebuilds the companion shell. */
    private fun rebuildCompanionForStyleChange() {
        adaptiveRoot?.refreshChrome()
        val presentation = companionPresentation
        if (presentation?.isShowing == true) {
            presentation.rebuildContent()
        } else {
            releaseLocalCompanionView()
            setupDisplays()
        }
    }

    /** Releases the local companion (and its cached docs WebView) before it is replaced or dropped. */
    private fun releaseLocalCompanionView() {
        val view = currentCompanionScreenView ?: return
        currentCompanionScreenView = null
        adaptiveRoot?.clearLocalCompanionView()
        view.release()
    }

    private fun currentHostDisplayId(): Int {
        val hostDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { display }.getOrNull()
        } else {
            @Suppress("DEPRECATION")
            runCatching { windowManager?.defaultDisplay }.getOrNull()
        }
        return hostDisplay?.displayId ?: Display.DEFAULT_DISPLAY
    }

    private fun readDisplaySizePx(display: Display): Pair<Int, Int> {
        val mode = runCatching { display.mode }.getOrNull()
        if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
            return mode.physicalWidth to mode.physicalHeight
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        runCatching { display.getRealMetrics(metrics) }
        return metrics.widthPixels to metrics.heightPixels
    }

    /** Whether the display last returned by [resolveCompanionDisplay] is a built-in panel. */
    private var companionDisplayIsBuiltIn = false

    private fun resolveCompanionDisplay(dm: DisplayManager?): Display? {
        if (dm == null) return null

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
        if (displaysById.isEmpty()) return null

        // Some dual-panel firmware omits the presentation category on the internal screen.
        val device = "${Build.MANUFACTURER} ${Build.BRAND} ${Build.MODEL}".lowercase()
        val handheld = ("ayn" in device && "thor" in device) ||
            ("ayaneo" in device && "pocketds" in device.replace(" ", ""))
        val descriptors = displaysById.values.map { d ->
            val (widthPx, heightPx) = readDisplaySizePx(d)
            DisplayDescriptor(
                displayId = d.displayId,
                isPresentationCategory = d.displayId in presentationIds,
                isDefaultDisplay = d.displayId == Display.DEFAULT_DISPLAY,
                widthPx = widthPx,
                heightPx = heightPx,
                // Display 0 is the device's own panel, which matters when DualDex runs on Display 1.
                isBuiltInDisplay = d.displayId == Display.DEFAULT_DISPLAY ||
                    DisplaySelectionPolicy.isLikelyBuiltInSecondaryDisplay(
                        d.displayId, d.displayId == Display.DEFAULT_DISPLAY,
                        d.displayId in presentationIds, d.flags, d.name,
                        isKnownDualScreenHandheld = handheld
                    )
            )
        }

        val selected = DisplaySelectionPolicy.selectCompanionDisplay(
            hostDisplayId = currentHostDisplayId(),
            allDisplays = descriptors,
            externalMonitorRole = settingsManager.externalMonitorRole
        ) ?: return null

        companionDisplayIsBuiltIn = selected.isBuiltInDisplay
        return displaysById[selected.displayId]
    }

    /** Chooses the arrangement for the current displays. Never touches the game pane's attachment. */
    private fun setupDisplays() {
        val root = adaptiveRoot ?: return
        val companionDisplay = resolveCompanionDisplay(displayManager)
        if (companionDisplay == null) {
            setupLocalCompanion()
            return
        }
        val current = companionPresentation
        if (current?.isShowing == true && current.display?.displayId == companionDisplay.displayId) {
            // An unrelated display came or went: keep the companion that is already showing.
            if (restoreBottomScreenBtn == null) installRestoreButton(root)
            restoreBottomScreenBtn?.visibility = View.GONE
            resolveAdaptiveLayout()
            return
        }
        installRestoreButton(root)
        showPresentation(companionDisplay)
    }

    /** (Re)builds the "Restore Companion" pill; its padding and radii are baked from density. */
    private fun installRestoreButton(root: AdaptiveRootContainer) {
        val restoreBtn = TextView(this).apply {
            text = "📱 Restore Companion"
            minimumHeight = dpToPx(48)
            gravity = Gravity.CENTER
            isFocusable = true
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dpToPx(12), dpToPx(6), dpToPx(12), dpToPx(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D9121624"))
                cornerRadius = dpToPx(16).toFloat()
                setStroke(dpToPx(1), Color.parseColor("#806366F1"))
            }
            elevation = dpToPx(8).toFloat()
            visibility = if (companionPresentation?.isShowing == true) View.GONE else View.VISIBLE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dpToPx(14)
                marginEnd = dpToPx(14)
            }
            setOnClickListener {
                val targetDisplay = resolveCompanionDisplay(displayManager)
                if (targetDisplay != null) {
                    showPresentation(targetDisplay)
                    if (companionPresentation?.isShowing == true) {
                        Toast.makeText(this@MainActivity, "Restored companion screen", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(this@MainActivity, "Secondary display not found", Toast.LENGTH_SHORT).show()
                }
            }
        }
        restoreBottomScreenBtn?.let { root.floatingChromeLayer.removeView(it) }
        restoreBottomScreenBtn = restoreBtn
        root.floatingChromeLayer.addView(restoreBtn)
    }

    private fun setupLocalCompanion() {
        val root = adaptiveRoot ?: return
        topology = DisplayTopology.SingleWindow
        companionPresentation?.dismiss()
        companionPresentation = null
        restoreBottomScreenBtn?.visibility = View.GONE
        resolveAdaptiveLayout()
        if (currentCompanionScreenView != null) return

        val companionView = CompanionScreenView(
            context = this,
            viewModel = viewModel,
            onOpenRomRequested = { openRomLauncher.launch(arrayOf("*/*")) },
            onShaderChanged = { filter: ShaderFilter -> emulatorView?.setShaderFilter(filter) },
            onSpeedChanged = { speed: Int -> applySpeedStep(speed) },
            onImportSaveRequested = { importSaveLauncher.launch(arrayOf("*/*", "application/octet-stream")) },
            onExportSaveRequested = {
                val key = viewModel.activeRomTitle.value.ifEmpty { "current_game" }.replace("[^a-zA-Z0-9_-]".toRegex(), "_")
                exportSaveLauncher.launch("$key.sav")
            },
            onChooseRomsFolderRequested = { chooseFolderLauncher.launch(null) },
            onRefreshRomsRequested = {
                val folder = settingsManager.romsFolderUri
                scanCurrentLibrary()
                if (folder.isNullOrBlank()) {
                    chooseFolderLauncher.launch(null)
                }
            },
            onPlayRomRequested = { uri: Uri, title: String ->
                handleSelectedRom(uri, title)
            },
            onStretchChanged = { stretch: Boolean ->
                emulatorView?.setStretchToFit(stretch)
            },
            onChooseSavesFolderRequested = { chooseSavesFolderLauncher.launch(null) },
            onVisualStyleChanged = ::rebuildCompanionForStyleChange,
            onRestoredSavesImported = ::onRestoredSavesImported,
            onCloseOrCollapseRequested = {
                if (root.localCompanionVisible) toggleCompanion()
            },
            onQuickClamshellToggle = {
                applyLayoutPreset(AdaptivePresetPolicy.quickToggleTarget(settingsManager.userLayoutOverride))
            },
            onLayoutPresetPickerRequested = ::showLayoutPresetPicker,
            chromeDensity = adaptiveRoot?.resolved?.chromeDensity ?: ChromeDensity.COMPACT
        )
        currentCompanionScreenView = companionView
        root.setLocalCompanionView(companionView)
        syncLayoutPresetAction()
    }

    /** The other DS screen, for the second display. It only draws and takes the stylus. */
    private fun createSecondNdsSurface(context: Context) =
        EmulatorSurfaceView(context, inputManager = session.inputManager).apply {
            surfaceRole = NdsSurfaceRole.SECONDARY
            setConsoleShader(settingsManager.consoleShader)
            setIntegerScaling(settingsManager.isIntegerScalingEnabled)
            setStretchToFit(settingsManager.isStretchToFitEnabled)
            setShaderFilter(settingsManager.shaderFilter)
        }

    private fun showPresentation(display: Display) {
        try {
            companionPresentation?.dismiss()
            companionPresentation = CompanionPresentation(
                context = this,
                display = display,
                viewModel = viewModel,
                router = inputRouter,
                ownership = ::ownership,
                onFocusChanged = { focused -> updateWindowFocus(presentation = true, focused = focused) },
                onBack = { navigateBack(resolveBackAction()) },
                onOpenRomRequested = { openRomLauncher.launch(arrayOf("*/*")) },
                onShaderChanged = { filter: ShaderFilter -> emulatorView?.setShaderFilter(filter) },
                onSpeedChanged = { speed: Int -> applySpeedStep(speed) },
                onImportSaveRequested = { importSaveLauncher.launch(arrayOf("*/*", "application/octet-stream")) },
                onExportSaveRequested = {
                    val key = viewModel.activeRomTitle.value.ifEmpty { "current_game" }.replace("[^a-zA-Z0-9_-]".toRegex(), "_")
                    exportSaveLauncher.launch("$key.sav")
                },
                onChooseRomsFolderRequested = { chooseFolderLauncher.launch(null) },
                onRefreshRomsRequested = {
                    val folder = settingsManager.romsFolderUri
                    scanCurrentLibrary()
                    if (folder.isNullOrBlank()) {
                        chooseFolderLauncher.launch(null)
                    }
                },
                onPlayRomRequested = { uri: Uri, title: String ->
                    handleSelectedRom(uri, title)
                },
                onStretchChanged = { stretch: Boolean ->
                    emulatorView?.setStretchToFit(stretch)
                },
                onChooseSavesFolderRequested = { chooseSavesFolderLauncher.launch(null) },
                onVisualStyleChanged = ::rebuildCompanionForStyleChange,
                createNdsSurface = ::createSecondNdsSurface,
                onRestoredSavesImported = ::onRestoredSavesImported
            ).apply {
                setOnDismissListener {
                    runOnUiThread {
                        // A replaced presentation reports its dismissal after the new one is up.
                        if (topology is DisplayTopology.ExternalCompanionDisplay && companionPresentation?.isShowing != true) {
                            restoreBottomScreenBtn?.visibility = View.VISIBLE
                        }
                    }
                }
                show()
                window?.let(::observePresentationInput)
            }
            restoreBottomScreenBtn?.visibility = View.GONE
        } catch (e: Throwable) {
            Log.e("DualDex", "Error showing CompanionPresentation: ${e.message}, falling back to local companion", e)
            restoreBottomScreenBtn?.visibility = View.VISIBLE
            setupLocalCompanion()
            return
        }
        // Only commit the topology after show succeeds. A rejected display must not evict Docs.
        topology = DisplayTopology.ExternalCompanionDisplay(display.displayId, companionDisplayIsBuiltIn)
        railCollapsed = false
        resolveAdaptiveLayout()
        releaseLocalCompanionView()
    }

    override fun onDisplayAdded(displayId: Int) {
        setupDisplays()
    }

    override fun onDisplayRemoved(displayId: Int) = setupDisplays()

    override fun onDisplayChanged(displayId: Int) {
        val target = resolveCompanionDisplay(displayManager)?.displayId
        if (target != (topology as? DisplayTopology.ExternalCompanionDisplay)?.displayId) setupDisplays()
        else resolveAdaptiveLayout()
    }

    /**
     * Density and night-mode changes are handled in place (see `configChanges` in the manifest):
     * only chrome that baked pixel sizes at construction is rebuilt. The emulator surface, core,
     * and audio are untouched.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val delta = ConfigChangeDelta.detect(
            oldDensityDpi = lastAppliedDensityDpi,
            newDensityDpi = newConfig.densityDpi,
            oldUiMode = lastAppliedUiModeNight,
            newUiMode = newConfig.uiMode
        )
        if (!delta.requiresChromeRebuild) {
            resolveAdaptiveLayout()
            return
        }
        lastAppliedDensityDpi = newConfig.densityDpi
        lastAppliedUiModeNight = ConfigChangeDelta.nightBits(newConfig.uiMode)
        val root = adaptiveRoot ?: return
        gameFrameLayout?.refreshDensityMetrics()
        root.refreshChrome()
        installNdsControls(root)
        resolveAdaptiveLayout()
        if (topology is DisplayTopology.ExternalCompanionDisplay) {
            // The presentation lives on another display with its own metrics; leave it alone.
            installRestoreButton(root)
        } else if (currentCompanionScreenView != null) {
            releaseLocalCompanionView()
            setupLocalCompanion()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applySystemBars()
        updateWindowFocus(presentation = false, focused = hasFocus)
    }

    private val checkExternalFocus = Runnable {
        if (windowFocus.bothUnfocused && !isDestroyed) releaseAllEmulationInputs()
    }

    private fun updateWindowFocus(presentation: Boolean, focused: Boolean) {
        windowFocus.update(presentation, focused)
        val root = adaptiveRoot ?: return
        root.removeCallbacks(checkExternalFocus)
        if (isDestroyed || focused || dialogActive) return
        if (!windowFocus.bothUnfocused) return
        if (companionPresentation?.isShowing == true) {
            root.postOnAnimationDelayed(checkExternalFocus, 16L)
        } else {
            releaseAllEmulationInputs()
        }
    }

    override fun onPause() {
        activityResumed = false
        super.onPause()
        releaseAllEmulationInputs()
        emulatorView?.onPause()
        companionPresentation?.onHostPause()
        audioDriver.stop()
        // Auto-flush cartridge battery save (.sav) and save auto-resume state on pause
        // Offload SAF mirroring asynchronously to prevent blocking on slow cloud DocumentProviders
        val identity = viewModel.activeRomIdentity.value
        // Only the core owner writes per-ROM files; the save manager also refuses a stale identity.
        if (identity != null && identity.isValid && CoreOwner.process.isOwner(session.coreOwnerToken)) {
            saveStateManager.flushBatterySave(identity, mirrorSafAsync = true)
            saveStateManager.saveAutoResume(identity)
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        updateOverlayPause(resumeOnClose = false)
        LibretroCoreCoordinator.defaultInstance.clearAudio()
        // Restore the GL surface even when the sheet still owns the emulation pause.
        emulatorView?.onResume()
        companionPresentation?.onHostResume()
        resumeIfAllowed()
        com.dualdex.library.AppUpdater.onHostResume(this)

        if (topology is DisplayTopology.ExternalCompanionDisplay) {
            if (companionPresentation?.isShowing != true) {
                restoreBottomScreenBtn?.visibility = View.VISIBLE
            } else {
                restoreBottomScreenBtn?.visibility = View.GONE
            }
        }
    }

    private val inputPrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == SettingsManager.KEY_LAYOUT_OVERRIDE || key == null) railCollapsed = false
        syncTouchSettings()
        if (key == SettingsManager.KEY_MONITOR_ROLE || key == null) setupDisplays() else resolveAdaptiveLayout()
        emulatorView?.setSwapAB(settingsManager.swapAB)
        syncEffectiveRewindBinding(syncCoordinatorRewindFlag = true)
        if (settingsManager.triggerShortcutMode != TriggerShortcutMode.HOLD_SPEED) {
            if (l2PressTracker.activeAction == L2PressAction.HOLD_SPEED) {
                l2PressTracker.reset()
            }
            holdSpeedState.reset()
            emulatorView?.holdSpeed = 0f
        }
    }

    /**
     * Fold features are collected only while STARTED. `repeatOnLifecycle` would need
     * lifecycle-runtime-ktx, which is not a dependency, so the job is scoped by hand.
     */
    private var foldCollection: kotlinx.coroutines.Job? = null

    /** Also only while STARTED: outcomes wait in the session until an activity can show them. */
    private var cheatMessageCollection: kotlinx.coroutines.Job? = null

    override fun onStart() {
        super.onStart()
        foldCollection?.cancel()
        foldCollection = lifecycleScope.launch {
            WindowManagerCompat.foldSummaryUpdates(this@MainActivity).collect { summaries ->
                adaptiveRoot?.updateFoldSummaries(summaries)
            }
        }
        cheatMessageCollection?.cancel()
        cheatMessageCollection = lifecycleScope.launch {
            val transfer = viewModel.cheatFileTransfer
            transfer.messages.collect {
                transfer.takeMessages().forEach { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show() }
            }
        }
    }

    override fun onStop() {
        foldCollection?.cancel()
        foldCollection = null
        cheatMessageCollection?.cancel()
        cheatMessageCollection = null
        super.onStop()
    }

    override fun onDestroy() {
        // Read before super.onDestroy(); on a recreation the session, core, and poller live on.
        val recreating = isChangingConfigurations
        devices?.unregisterInputDeviceListener(deviceListener)
        adaptiveRoot?.removeCallbacks(checkExternalFocus)
        if (DualDexComponents.onDialogVisibilityChanged === dialogObserver) {
            DualDexComponents.onDialogVisibilityChanged = null
        }
        companionDialogs.toList().forEach { it.dismiss() }
        companionDialogs.clear()
        exitDialog?.dismiss()
        settingsManager.unregisterChangeListener(inputPrefsListener)
        releaseLocalCompanionView()
        adaptiveRoot?.release()
        // Everything below captures this activity; the retained session must not keep it alive.
        session.onStopLoop = null
        session.onReleaseInputs = null
        session.onRestartLoop = null
        com.dualdex.library.CoverArt.pickRequest = null
        viewModel.championsSession.requestPkFile = null
        com.dualdex.library.PatchFlow.pickPatchRequest = null
        com.dualdex.emulator.storage.SaveShareStore.requestFolderPicker = null
        SaveBackupExporter.requestBackupExport = null
        CommunityManifestRegistry.requestImport = null
        displayAudioBinding.release()
        if (SaveStateScreenView.hostPickerRegistry === activityResultRegistry) SaveStateScreenView.hostPickerRegistry = null
        viewModel.cheatFileTransfer.showImportPicker = null
        viewModel.cheatFileTransfer.showExportPicker = null
        viewModel.chronicleExport.launchPicker = null
        TouchLayoutEditorOverlayView.requestOpen = null
        session.inputManager.onShortcut = null
        session.inputManager.onTriggerHold = null
        session.inputManager.onChord = null
        session.onRefreshHomeScreen = null
        session.onScanLibrary = null
        // Stop stepping before anything can tear the core down, whichever teardown runs first.
        emulatorView?.onPause()
        emulatorView?.onEffectiveSpeedChanged = null
        emulatorView?.onNdsPlacementsChanged = null
        emulatorView?.onVideoGeometryChanged = null
        clearPendingStagedBackup()
        super.onDestroy()
        // A permanent destroy is handled by EmulationSessionHolder.onCleared(), which has already
        // flushed, stopped polling, released CoreOwner, and cleaned up the core.
        val identity = viewModel.activeRomIdentity.value
        if (EmulationSessionPolicy.shouldFlushOnActivityDestroy(
                isChangingConfigurations = recreating,
                isCoreOwner = CoreOwner.process.isOwner(session.coreOwnerToken),
                hasValidRom = identity != null && identity.isValid
            ) && identity != null
        ) {
            saveStateManager.flushBatterySave(identity, mirrorSafAsync = true)
        }
        audioDriver.stop()
        displayManager?.unregisterDisplayListener(this)
        companionPresentation?.dismiss()
        companionPresentation = null
        // A ROM switch or posted callback outliving this instance must find no views to touch.
        emulatorView = null
        adaptiveRoot = null
        gameFrameLayout = null
        touchOverlay = null
        touchLayoutEditor = null
        restoreBottomScreenBtn = null
        ndsControls = null
    }

    private companion object {
        const val STATE_ROM_URI = "com.dualdex.state.ROM_URI"
        const val STATE_ROM_TITLE = "com.dualdex.state.ROM_TITLE"
        const val STATE_ROM_DURABLE = "com.dualdex.state.ROM_DURABLE"
        const val STATE_FROM_FRONTEND = "com.dualdex.state.FROM_FRONTEND"
        const val STATE_PENDING_COVER_SHA = "com.dualdex.state.PENDING_COVER_SHA"
    }
}
