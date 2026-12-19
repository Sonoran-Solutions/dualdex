package com.dualdex

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import androidx.lifecycle.lifecycleScope
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.dualdex.calculator.DamageCalculator
import com.dualdex.companion.CompanionPresentation
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.CompanionViewModel
import com.dualdex.companion.ui.CompanionScreenView
import com.dualdex.companion.ui.DualDexTheme
import com.dualdex.emulator.AudioDriver
import com.dualdex.emulator.CoreLocator
import com.dualdex.emulator.CoreOwner
import com.dualdex.emulator.EmulatorSurfaceView
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.LibretroHost
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.SmartFastForward
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.ShaderFilter
import com.dualdex.emulator.RomUriPermissionManager
import com.dualdex.emulator.storage.SaveBackupExporter
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibilityMessages
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.settings.RewindHotkey
import com.dualdex.settings.SettingsManager
import com.dualdex.settings.TriggerShortcutMode
import com.dualdex.settings.effectiveRewindHotkey
import com.dualdex.emulator.TouchOverlayView
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity(), DisplayManager.DisplayListener {

    private val viewModel = CompanionViewModel()
    private val saveStateManager by lazy { SaveStateManager.getInstance(this) }
    private val settingsManager by lazy { SettingsManager(this) }
    private val romSessionManager by lazy {
        com.dualdex.emulator.RomSessionManager(
            context = this,
            viewModel = viewModel,
            saveStateManager = saveStateManager,
            settingsManager = settingsManager,
            audioDriver = audioDriver,
            runtimeTableConfigs = com.dualdex.pokemon.RuntimeRomPackHydrator.defaultReviewedConfigs()
        )
    }
    private var emulatorView: EmulatorSurfaceView? = null
    private var companionPresentation: CompanionPresentation? = null
    private var currentCompanionScreenView: CompanionScreenView? = null
    private var displayManager: DisplayManager? = null
    private var restoreBottomScreenBtn: TextView? = null
    private var loadedProfiles: List<RomHackProfile> = emptyList()
    private val audioDriver = AudioDriver(32768)
    private var romScanJob: kotlinx.coroutines.Job? = null
    @Volatile private var coreLoadFailureMessage: String? = null
    private val holdSpeedState = com.dualdex.settings.HoldSpeedState()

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
            onTriggerRewind = ::triggerRewindShortcut,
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
        emulatorView?.resetTriggerHolds() // InputManager.releaseAllInputs(): buttons, touch, triggers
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
        val effective = currentEffectiveRewindHotkey()
        emulatorView?.setRewindChordEnabled(effective == RewindHotkey.SELECT_L1)
        if (syncCoordinatorRewindFlag) {
            viewModel.syncRewindEnabled { settingsManager.isRewindEnabled }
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
            TriggerShortcutMode.QUICK_SAVE_LOAD -> quickStateShortcut(trigger == InputManager.Trigger.L2)
        }
    }

    private fun triggerRewindShortcut() {
        if (!settingsManager.isRewindEnabled || settingsManager.rewindHotkey == RewindHotkey.OFF) {
            return
        }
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

    private fun quickStateShortcut(save: Boolean) {
        val identity = viewModel.activeRomIdentity.value?.takeIf { it.isValid } ?: return
        if (!save && !LibretroCoreCoordinator.defaultInstance.raHardcorePolicy.mayLoadSaveState) {
            Toast.makeText(
                this,
                UserFacingErrorMapper.invalidOrIncompatibleSaveState("Quick Save", hardcoreBlocked = true),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        CoroutineScope(Dispatchers.IO).launch {
            val msg = try {
                if (save) {
                    if (saveStateManager.quickSave(identity)) "Quick saved"
                    else UserFacingErrorMapper.saveStateWriteFailed("Quick Save")
                } else {
                    val outcome = saveStateManager.quickLoadDetailed(identity)
                    if (outcome.success) "Quick loaded"
                    else outcome.userMessage ?: UserFacingErrorMapper.invalidOrIncompatibleSaveState("Quick Save")
                }
            } catch (e: Exception) {
                UserFacingErrorMapper.fromThrowable(
                    e,
                    if (save) UserFacingErrorMapper.ErrorContext.SAVE_STATE_SAVE
                    else UserFacingErrorMapper.ErrorContext.SAVE_STATE_LOAD
                )
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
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
        val sha = pendingCoverSha ?: return@registerForActivityResult
        pendingCoverSha = null
        if (uri != null && com.dualdex.library.CoverArt.setFromUri(this, sha, uri)) {
            scanCurrentLibrary()
        }
    }
    private var pendingCoverSha: String? = null

    private val pickPatchLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        com.dualdex.library.PatchFlow.onPatchPicked(this, uri)
    }

    /** True after a [FrontendLaunchActivity] hand-off: Back then returns to the frontend. */
    private val backToFrontend = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { moveTaskToBack(true) }
    }

    /** Plays a ROM forwarded by [FrontendLaunchActivity]; any other intent ends frontend mode. */
    private fun handleLaunchIntent(intent: Intent) {
        val path = intent.getStringExtra(FrontendLaunchActivity.EXTRA_ROM_PATH)
        backToFrontend.isEnabled = path != null
        if (path != null) handleSelectedRom(Uri.fromFile(File(path)), intent.getStringExtra(FrontendLaunchActivity.EXTRA_TITLE))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CoreOwner.process.claim(this)
        onBackPressedDispatcher.addCallback(this, backToFrontend)
        viewModel.pauseEmulation = { emulatorView?.pauseEmulationLoop() }
        viewModel.resumeEmulation = { emulatorView?.resumeEmulationLoop() }

        try {
            // 1. Initialize QuickJS damage calculator engine in background
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                try {
                    DamageCalculator.initialize(applicationContext)
                } catch (e: Throwable) {
                    Log.e("DualDex", "Failed to init DamageCalculator: ${e.message}")
                }
            }

            // 2. Load ROM Hack JSON profiles from assets
            loadedProfiles = ProfileLoader.loadProfilesFromAssets(this)
            Log.i("DualDex", "Loaded ${loadedProfiles.size} ROM hack profiles.")

            // 3. Initialize mGBA Libretro core
            val libDir = applicationInfo.nativeLibraryDir
            val coreFile = CoreLocator.locate(libDir)

            if (coreFile != null) {
                val loaded = LibretroCoreCoordinator.defaultInstance.loadCore(coreFile.absolutePath)
                Log.i("DualDex", "Loaded mGBA Libretro core: $loaded (path=${coreFile.absolutePath})")
                if (loaded) {
                    coreLoadFailureMessage = null
                    audioDriver.start()
                } else {
                    coreLoadFailureMessage = UserFacingErrorMapper.missingCore()
                    Toast.makeText(this, coreLoadFailureMessage, Toast.LENGTH_LONG).show()
                }
            } else {
                Log.w("DualDex", "Core file not found in $libDir")
                coreLoadFailureMessage = UserFacingErrorMapper.missingCore()
                Toast.makeText(this, coreLoadFailureMessage, Toast.LENGTH_LONG).show()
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
                pendingCoverSha = sha
                pickCoverLauncher.launch(arrayOf("image/*"))
            }
            com.dualdex.library.PatchFlow.pickPatchRequest = {
                runOnUiThread { pickPatchLauncher.launch(arrayOf("*/*")) }
            }
            viewModel.attachNuzlockeStore(
                com.dualdex.nuzlocke.NuzlockeStore(File(filesDir, "nuzlocke"))
            )
            com.dualdex.emulator.storage.SaveShareStore.requestFolderPicker = { initial ->
                runOnUiThread { chooseShareSavesFolderLauncher.launch(initial) }
            }
            SaveBackupExporter.requestBackupExport = {
                runOnUiThread { startBackupExportFlow() }
            }

            // 6. Setup display UI
            DualDexTheme.style = settingsManager.companionVisualStyle
            setupDisplays()
            syncEffectiveRewindBinding(syncCoordinatorRewindFlag = false)

            lifecycleScope.launch {
                LibretroCoreCoordinator.defaultInstance.raHardcoreChanges.collect {
                    syncEffectiveRewindBinding(syncCoordinatorRewindFlag = false)
                }
            }

            // Re-apply the remembered speed step whenever the active ROM changes.
            lifecycleScope.launch {
                viewModel.activeRomIdentity.collect { id ->
                    if (id == null) {
                        releaseAllEmulationInputs()
                    }
                    emulatorView?.setSpeedMultiplier(settingsManager.romSpeed(id?.takeIf { it.isValid }?.storageKey))
                }
            }
            val patchRefreshTracker = com.dualdex.library.PatchRefreshTracker(
                com.dualdex.library.PatchFlow.status.value as? com.dualdex.library.PatchFlow.Status.Saved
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

            // 8. Start background memory poller (10Hz)
            viewModel.startPolling(100L)

            if (savedInstanceState == null) handleLaunchIntent(intent)
        } catch (e: Throwable) {
            Log.e("DualDex", "Fatal error in onCreate: ${e.message}", e)
            Toast.makeText(
                this,
                UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorContext.STARTUP),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun createSmartFastForward(identity: RomIdentity, gameId: Int): SmartFastForward? {
        if (!identity.isValid) return null
        val core = LibretroCoreCoordinator.defaultInstance
        val sha = identity.sha256.lowercase()
        // Profile-layout reads (gMain address, player location) only for the exact verified ROM, by
        // the same gate as the companion; any other ROM keeps the IWRAM-only gMain discovery.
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
        CoroutineScope(Dispatchers.IO).launch {
            val result = romSessionManager.switchRom(
                uri = uri,
                loadedProfiles = loadedProfiles,
                preferredTitle = preferredTitle,
                isDurable = isDurable,
                onEmulationPause = {
                    // Only the stepping loop is suspended here. Calling the GLSurfaceView
                    // onPause()/onResume() pair instead would tear down the render thread for the
                    // whole switch; because opening a ROM does not pause the Activity, the
                    // matching onResume() never arrives and the top screen stays black.
                    runOnUiThread {
                        releaseAllEmulationInputs()
                        emulatorView?.pauseEmulationLoop()
                    }
                },
                onEmulationResume = {
                    runOnUiThread {
                        emulatorView?.resumeEmulationLoop()
                        viewModel.selectTab(CompanionTab.PARTY)
                        companionPresentation?.refreshSavesTab()
                        currentCompanionScreenView?.refreshSavesTab()
                        companionPresentation?.refreshHomeScreen()
                        currentCompanionScreenView?.refreshHomeScreen()
                    }
                }
            )

            withContext(Dispatchers.Main) {
                val libraryPrefs = com.dualdex.library.LibraryPrefs(this@MainActivity)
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
                            scanCurrentLibrary()
                        }
                        if (previousDurableUriToRelease != null) {
                            RomUriPermissionManager.releasePersistableReadPermissionIfRedundant(
                                contentResolver = contentResolver,
                                oldUriStr = previousDurableUriToRelease,
                                newUriStr = uri.toString(),
                                protectedUris = setOfNotNull(
                                    settingsManager.romsFolderUri,
                                    settingsManager.savesFolderUri
                                ) + persistedLibraryUris
                            )
                        }
                        companionPresentation?.refreshHomeScreen()
                        currentCompanionScreenView?.refreshHomeScreen()
                        emulatorView?.smartFastForward = createSmartFastForward(result.identity, result.profile.gameId)
                        Toast.makeText(
                            this@MainActivity,
                            "Loaded: ${RomCompatibilityMessages.profileLabel(result.profile, viewModel.runtimeRomTrust.value.status)}" +
                                if (result.profile.id == RomHackProfile.UNSUPPORTED.id) "" else " (${result.profile.engine})",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    is com.dualdex.emulator.SwitchResult.Failure -> {
                        if (newlyAcquiredPersistableGrant) {
                            RomUriPermissionManager.releasePersistableReadPermissionOnFailure(
                                contentResolver = contentResolver,
                                candidateUriStr = uri.toString(),
                                currentContinueUriStr = settingsManager.lastPlayedRomUri,
                                protectedUris = setOfNotNull(
                                    settingsManager.romsFolderUri,
                                    settingsManager.savesFolderUri
                                ) + persistedLibraryUris,
                                isNewlyAcquired = true
                            )
                        }
                        val wasContinueTarget = settingsManager.lastPlayedRomUri == uri.toString()
                        if (wasContinueTarget && result.isAccessError) {
                            settingsManager.clearLastPlayedRom()
                            companionPresentation?.refreshHomeScreen()
                            currentCompanionScreenView?.refreshHomeScreen()
                            Toast.makeText(
                                this@MainActivity,
                                UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.ROM),
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            if (result.isAccessError) {
                                scanCurrentLibrary()
                            }
                            Toast.makeText(
                                this@MainActivity,
                                UserFacingErrorMapper.forRomSwitchFailure(
                                    failure = result,
                                    coreMissing = coreLoadFailureMessage != null
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }
    }

    private var gameFrame: FrameLayout? = null
    private var touchOverlay: TouchOverlayView? = null

    /** The game surface plus the touch overlay above it, created once and re-parented on layout changes. */
    private fun gameContainer(): FrameLayout {
        gameFrame?.let { (it.parent as? ViewGroup)?.removeView(it); return it }
        val emu = EmulatorSurfaceView(this).apply {
            setStretchToFit(settingsManager.isStretchToFitEnabled)
            setSpeedMultiplier(settingsManager.romSpeed(viewModel.activeRomIdentity.value?.storageKey))
            setSwapAB(settingsManager.swapAB)
            setShortcutHandler(::onControllerShortcut)
            setTriggerHoldHandler(::onTriggerHold)
            setRewindChordEnabled(currentEffectiveRewindHotkey() == RewindHotkey.SELECT_L1)
            setChordHandler { chord ->
                when (chord.id) {
                    InputManager.CHORD_TOGGLE_FAST_FORWARD -> post {
                        val speed = toggleFastForward()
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
        val overlay = TouchOverlayView(this) { mask -> emu.setTouchMask(mask) }.apply {
            mode = settingsManager.touchOverlayMode
        }
        touchOverlay = overlay
        val match = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        return FrameLayout(this).apply {
            addView(emu, match)
            addView(overlay, FrameLayout.LayoutParams(match))
        }.also { gameFrame = it }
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
        settingsManager.setRomSpeed(viewModel.activeRomIdentity.value?.takeIf { it.isValid }?.storageKey, speed)
    }

    /** Tokens are read at view construction, so a style change rebuilds the companion shell. */
    private fun rebuildCompanionForStyleChange() {
        val presentation = companionPresentation
        if (presentation?.isShowing == true) {
            presentation.rebuildContent()
        } else {
            releaseLocalCompanionView()
            setupDisplays()
        }
    }

    /** Releases the split-screen companion (and its cached docs WebView) before it is replaced or dropped. */
    private fun releaseLocalCompanionView() {
        val view = currentCompanionScreenView ?: return
        currentCompanionScreenView = null
        (view.parent as? ViewGroup)?.removeView(view)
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

        val descriptors = displaysById.values.map { d ->
            val (widthPx, heightPx) = readDisplaySizePx(d)
            DisplayDescriptor(
                displayId = d.displayId,
                isPresentationCategory = d.displayId in presentationIds,
                isDefaultDisplay = d.displayId == Display.DEFAULT_DISPLAY,
                widthPx = widthPx,
                heightPx = heightPx
            )
        }

        val selected = DisplaySelectionPolicy.selectCompanionDisplay(
            hostDisplayId = currentHostDisplayId(),
            allDisplays = descriptors
        ) ?: return null

        return displaysById[selected.displayId]
    }

    private fun setupDisplays() {
        val dm = displayManager ?: run {
            setupSplitScreen()
            return
        }

        val companionDisplay = resolveCompanionDisplay(dm)

        if (companionDisplay != null) {
            // Dual-screen mode (AYN Thor, AYANEO Pocket DS, or other multi-display handheld)
            Log.i(
                "DualDex",
                "Dual-screen detected (host display=${currentHostDisplayId()}). Attaching CompanionPresentation to display ${companionDisplay.displayId}."
            )

            val topRoot = FrameLayout(this).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            topRoot.addView(gameFrameFor(gameContainer()), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))

            val restoreBtn = TextView(this).apply {
                text = "📱 Restore Companion"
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
                val lp = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                    topMargin = dpToPx(14)
                    marginEnd = dpToPx(14)
                }
                layoutParams = lp
                setOnClickListener {
                    val targetDisplay = resolveCompanionDisplay(displayManager)
                    if (targetDisplay != null) {
                        showPresentation(targetDisplay)
                        Toast.makeText(this@MainActivity, "Restored companion screen", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@MainActivity, "Secondary display not found", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            restoreBottomScreenBtn = restoreBtn
            topRoot.addView(restoreBtn)

            releaseLocalCompanionView()
            setContentView(topRoot)

            showPresentation(companionDisplay)
        } else {
            setupSplitScreen()
        }
    }

    /** Emulator surface inside the frame that adds the optional status bar (#153). */
    private fun gameFrameFor(emu: View): com.dualdex.emulator.GameFrameLayout {
        val frame = (emu.parent as? com.dualdex.emulator.GameFrameLayout)
            ?: com.dualdex.emulator.GameFrameLayout(this, viewModel, settingsManager)
        (frame.parent as? ViewGroup)?.removeView(frame)
        frame.setGameView(emu)
        return frame
    }

    private fun setupSplitScreen() {
        Log.i("DualDex", "Running in split-screen fallback mode.")
        releaseLocalCompanionView()
        restoreBottomScreenBtn?.visibility = View.GONE
        val splitLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        splitLayout.addView(gameFrameFor(gameContainer()), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1.0f
        ))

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
            onVisualStyleChanged = ::rebuildCompanionForStyleChange
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1.0f
            )
        }
        currentCompanionScreenView = companionView
        splitLayout.addView(companionView)

        setContentView(splitLayout)
    }

    private fun showPresentation(display: Display) {
        try {
            companionPresentation?.dismiss()
            companionPresentation = CompanionPresentation(
                context = this,
                display = display,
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
            onVisualStyleChanged = ::rebuildCompanionForStyleChange
            ).apply {
                setOnDismissListener {
                    runOnUiThread {
                        restoreBottomScreenBtn?.visibility = View.VISIBLE
                    }
                }
                show()
            }
            restoreBottomScreenBtn?.visibility = View.GONE
        } catch (e: Throwable) {
            Log.e("DualDex", "Error showing CompanionPresentation: ${e.message}, falling back to split screen", e)
            restoreBottomScreenBtn?.visibility = View.VISIBLE
            setupSplitScreen()
        }
    }

    override fun onDisplayAdded(displayId: Int) {
        setupDisplays()
    }

    override fun onDisplayRemoved(displayId: Int) {
        if (companionPresentation?.display?.displayId == displayId) {
            companionPresentation?.dismiss()
            companionPresentation = null
            setupDisplays()
        }
    }

    override fun onDisplayChanged(displayId: Int) {
        if (resolveCompanionDisplay(displayManager) != null) {
            if (companionPresentation?.isShowing != true) {
                runOnUiThread {
                    restoreBottomScreenBtn?.visibility = View.VISIBLE
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            releaseAllEmulationInputs()
        }
    }

    override fun onPause() {
        super.onPause()
        releaseAllEmulationInputs()
        emulatorView?.onPause()
        audioDriver.stop()
        // Auto-flush cartridge battery save (.sav) and save auto-resume state on pause
        // Offload SAF mirroring asynchronously to prevent blocking on slow cloud DocumentProviders
        val identity = viewModel.activeRomIdentity.value
        // Only the core owner writes per-ROM files; the save manager also refuses a stale identity.
        if (identity != null && identity.isValid && CoreOwner.process.isOwner(this)) {
            saveStateManager.flushBatterySave(identity, mirrorSafAsync = true)
            saveStateManager.saveAutoResume(identity)
        }
    }

    override fun onResume() {
        super.onResume()
        LibretroCoreCoordinator.defaultInstance.clearAudio()
        emulatorView?.onResume()
        audioDriver.start()
        com.dualdex.library.AppUpdater.onHostResume(this)

        if (resolveCompanionDisplay(displayManager) != null) {
            if (companionPresentation?.isShowing != true) {
                restoreBottomScreenBtn?.visibility = View.VISIBLE
            } else {
                restoreBottomScreenBtn?.visibility = View.GONE
            }
        }
    }

    private val inputPrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        emulatorView?.setSwapAB(settingsManager.swapAB)
        syncEffectiveRewindBinding(syncCoordinatorRewindFlag = true)
        touchOverlay?.mode = settingsManager.touchOverlayMode
        if (settingsManager.triggerShortcutMode != TriggerShortcutMode.HOLD_SPEED) {
            if (l2PressTracker.activeAction == L2PressAction.HOLD_SPEED) {
                l2PressTracker.reset()
            }
            holdSpeedState.reset()
            emulatorView?.holdSpeed = 0f
        }
    }

    override fun onDestroy() {
        settingsManager.unregisterChangeListener(inputPrefsListener)
        releaseLocalCompanionView()
        com.dualdex.library.PatchFlow.pickPatchRequest = null
        com.dualdex.emulator.storage.SaveShareStore.requestFolderPicker = null
        SaveBackupExporter.requestBackupExport = null
        clearPendingStagedBackup()
        super.onDestroy()
        val owner = CoreOwner.process.release(this)
        val identity = viewModel.activeRomIdentity.value
        if (owner && identity != null && identity.isValid) {
            saveStateManager.flushBatterySave(identity, mirrorSafAsync = true)
        }
        audioDriver.stop()
        viewModel.stopPolling()
        displayManager?.unregisterDisplayListener(this)
        companionPresentation?.dismiss()
        companionPresentation = null
        emulatorView?.onPause()
        // A newer activity already re-initialised the core; tearing it down would kill its game.
        if (owner) LibretroCoreCoordinator.defaultInstance.cleanup()
    }
}
