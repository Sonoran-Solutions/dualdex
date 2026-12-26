package com.dualdex.companion.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContracts
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.BackupStatus
import com.dualdex.emulator.PreservedAutoResume
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.SaveOpOutcome
import com.dualdex.emulator.SaveSlotInfo
import com.dualdex.emulator.SaveStateManager
import com.dualdex.emulator.SaveStateThumbnailStore
import com.dualdex.emulator.SaveStateUndoManager
import com.dualdex.emulator.storage.LegacyCandidate
import com.dualdex.emulator.storage.SaveBackupExporter
import com.dualdex.emulator.storage.SaveShareStore
import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.emulator.storage.UnifiedSaveArchive
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.romhack.RomHackProfile
import com.dualdex.settings.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PendingSlotOverwrite(
    val romSha256: String,
    val slotIndex: Int,
    val existingFormattedDate: String
)

/**
 * Where a save screen registers its archive pickers, and under which keys.
 *
 * Both displays use the same Activity's registry, and while the companion moves between them both
 * screens are attached for a moment. With shared keys the one going away would unregister the
 * pickers of the one that stays.
 */
internal class ArchivePickerHost private constructor(val registry: ActivityResultRegistry, val keyPrefix: String) {
    companion object {
        /** [own] is the registry of the Activity the screen is in; [host] the one supplied to a second display. */
        fun select(own: ActivityResultRegistry?, host: ActivityResultRegistry?): ArchivePickerHost? =
            own?.let { ArchivePickerHost(it, "save_archive") }
                ?: host?.let { ArchivePickerHost(it, "save_archive_secondary") }
    }
}

/**
 * Pure-JVM state machine for inline `#178`-safe save-slot overwrite confirmations.
 * Empty slots save immediately; occupied slots require explicit confirmation and auto-reset
 * if the active ROM changes before confirmation.
 */
class SaveSlotOverwriteState {
    var pending: PendingSlotOverwrite? = null
        private set

    enum class TapAction { SAVE_IMMEDIATELY, PROMPT_CONFIRMATION }

    fun onSaveTapped(
        romSha256: String?,
        slotIndex: Int,
        slotExists: Boolean,
        existingFormattedDate: String
    ): TapAction {
        if (romSha256.isNullOrBlank() || !slotExists) {
            pending = null
            return TapAction.SAVE_IMMEDIATELY
        }
        pending = PendingSlotOverwrite(
            romSha256 = romSha256.lowercase(Locale.US),
            slotIndex = slotIndex,
            existingFormattedDate = existingFormattedDate
        )
        return TapAction.PROMPT_CONFIRMATION
    }

    fun confirm(currentRomSha256: String?): Int? {
        val current = pending ?: return null
        pending = null
        if (currentRomSha256.isNullOrBlank() ||
            !current.romSha256.equals(currentRomSha256, ignoreCase = true)
        ) {
            return null
        }
        return current.slotIndex
    }

    fun cancel() {
        pending = null
    }

    fun syncActiveRom(currentRomSha256: String?) {
        val current = pending ?: return
        if (currentRomSha256.isNullOrBlank() ||
            !current.romSha256.equals(currentRomSha256, ignoreCase = true)
        ) {
            pending = null
        }
    }
}

/**
 * Pure-JVM state machine for inline `#178`-safe battery save import confirmation when a
 * canonical `battery.sav` already exists for the active ROM.
 */
class BatterySaveImportConfirmationState {
    var pendingRomSha256: String? = null
        private set

    enum class TapAction { LAUNCH_PICKER_IMMEDIATELY, PROMPT_CONFIRMATION }

    fun onImportTapped(
        romSha256: String?,
        hasExistingBatterySave: Boolean
    ): TapAction {
        if (romSha256.isNullOrBlank() || !hasExistingBatterySave) {
            pendingRomSha256 = null
            return TapAction.LAUNCH_PICKER_IMMEDIATELY
        }
        pendingRomSha256 = romSha256.lowercase(Locale.US)
        return TapAction.PROMPT_CONFIRMATION
    }

    fun isPendingFor(currentRomSha256: String?): Boolean {
        val expected = pendingRomSha256 ?: return false
        return !currentRomSha256.isNullOrBlank() && expected.equals(currentRomSha256, ignoreCase = true)
    }

    fun confirm(currentRomSha256: String?): Boolean {
        val expected = pendingRomSha256 ?: return false
        pendingRomSha256 = null
        return !currentRomSha256.isNullOrBlank() && expected.equals(currentRomSha256, ignoreCase = true)
    }

    fun cancel() {
        pendingRomSha256 = null
    }

    fun syncActiveRom(currentRomSha256: String?) {
        val expected = pendingRomSha256 ?: return
        if (currentRomSha256.isNullOrBlank() || !expected.equals(currentRomSha256, ignoreCase = true)) {
            pendingRomSha256 = null
        }
    }
}

/** Plain-language save-type distinctions shown inline on the Saves screen. */
object SaveUxCopy {
    const val OVERVIEW_BULLETS =
        "• Battery Save (.sav): persistent in-game cartridge save and canonical source of truth.\n" +
            "• Save States (Slot 1–10): emulator RAM snapshots; may not remain compatible across emulator/core versions.\n" +
            "• Quick Save & Auto-Resume: automatic pause resume is separate from manual Quick Save so pausing never overwrites your Quick Save."

    const val QUICK_SAVE_DESC =
        "Manual Quick Save is an intentional single-slot snapshot. Automatic pause resume (auto_resume.state) runs on pause/close and is stored separately so onPause() never overwrites your Quick Save."

    const val SLOTS_DESC =
        "Emulator RAM snapshots across Slots 1–10. Save states may not remain compatible across emulator or core versions; keep in-game Battery Saves (.sav) as your canonical save."

    const val BATTERY_DESC =
        "Persistent in-game cartridge save (.sav) — your canonical source of truth in protected app storage, compatible across emulator versions and standard GBA emulators."

    const val BATTERY_IMPORT_WARNING =
        "Replacing existing battery save — current save will be backed up first."
}

/**
 * Redesigned Saves screen adhering to the Quiet Handheld Companion design system.
 * Provides fast quick-save/load, compact manual slot management, cartridge battery save
 * import/export, and plain-language storage mirror status, with 100% inline `#178`-safe
 * confirmations.
 */
class SaveStateScreenView(
    context: Context,
    private val viewModel: CompanionViewModel,
    private val onImportSaveRequested: (() -> Unit)? = null,
    private val onExportSaveRequested: (() -> Unit)? = null,
    private val onChooseSavesFolderRequested: (() -> Unit)? = null,
    private val onBackupAllSavesRequested: (() -> Unit)? = null
) : LinearLayout(context), CompanionBackHandler {

    private sealed class SharePendingConfirmation {
        data object StopSharing : SharePendingConfirmation()
        data class LoadShared(val romSha256: String) : SharePendingConfirmation()
    }

    private val saveStateManager = SaveStateManager.getInstance(context)
    private val settingsManager = SettingsManager(context)
    private val undoManager = SaveStateUndoManager(saveStateManager)
    private val thumbnailStore = SaveStateThumbnailStore(saveStateManager.canonicalBaseDirPath())
    private var viewScope: CoroutineScope? = null
    private val busyDependentButtons = mutableListOf<Pair<TextView, Boolean>>()
    private val activeOperationIds = mutableSetOf<Long>()
    private var nextOperationId = 0L
    private var refreshGeneration = 0L

    private val slotOverwriteState = SaveSlotOverwriteState()
    private val batteryImportConfirmState = BatterySaveImportConfirmationState()
    private var sharePendingConfirmation: SharePendingConfirmation? = null
    private var hasCanonicalBatterySave = false
    private var cachedSlots: List<SaveSlotInfo> = emptyList()
    private var cachedThumbs: Map<Int, Bitmap?> = emptyMap()
    private var cachedSlotsIdentity: RomIdentity? = null
    private var cachedSlotsProfile: RomHackProfile? = null
    private var cachedLegacyCandidates: List<LegacyCandidate> = emptyList()

    private val actionStrips = ResponsiveActionStrips(this)
    private var slotColumns = SecondaryScreensPassAResponsivePolicy.DEFAULT_SAVE_SLOT_COLUMNS
    private var shortPanePadding = false

    // Inline feedback banner (#178-safe: strictly inline)
    private val inlineStatusBannerView: TextView

    // Active Game Context Views
    private val emptyGameView: LinearLayout
    private val gameContextCard: LinearLayout
    private val gameTitleView: TextView
    private val gameMetaView: TextView
    private val gameStorageKeyView: TextView

    // Preserved Auto-Resume Views (strictly inline)
    private val preservedResumeCard: LinearLayout
    private val preservedResumeStatusView: TextView
    private val preservedResumeBtnRow: ChipFlowLayout
    private val resumePreservedBtn: TextView
    private val keepCurrentSessionBtn: TextView
    private var displayedPreservedResume: Pair<RomIdentity, PreservedAutoResume>? = null

    // Quick Save & Auto-Resume Views
    private val quickSaveCard: LinearLayout
    private val quickSaveStatusView: TextView
    private val autoResumeStatusView: TextView
    private val qSaveBtn: TextView
    private val qLoadBtn: TextView
    private val undoLoadBtn: TextView
    private var hasUndo = false

    // Save Slots Views
    private val slotsSection: LinearLayout
    private val slotsContainer: LinearLayout

    // Battery Save Views
    private val batterySaveCard: LinearLayout
    private val batterySaveStatusView: TextView
    private val importBtn: TextView
    private val exportBtn: TextView
    private val batteryImportConfirmCard: LinearLayout
    private val batteryImportConfirmProceedBtn: TextView
    private val batteryImportConfirmCancelBtn: TextView

    // Save archive (.sav + clock + checksums in one ZIP)
    private val exportArchiveBtn: TextView
    private val importArchiveBtn: TextView
    private val archiveUnavailableView: TextView
    private val archiveConfirmCard: LinearLayout
    private val archiveConfirmMessageView: TextView
    private val archiveConfirmProceedBtn: TextView
    private val archiveConfirmCancelBtn: TextView
    private var exportArchiveLauncher: ActivityResultLauncher<String>? = null
    private var importArchiveLauncher: ActivityResultLauncher<Array<String>>? = null
    private var pendingArchiveExportSha: String? = null
    private var pendingArchive: UnifiedSaveArchive.Contents? = null

    // Storage Views
    private val storageCard: LinearLayout
    private val storageLocationView: TextView
    private val storageMirrorStatusView: TextView
    private val chooseFolderBtn: TextView
    private val syncSafBtn: TextView
    private val backupAllBtn: TextView
    private val backupStatusView: TextView

    // Save sharing with other emulators (#153, opt-in)
    private val shareStatusView: TextView
    private val shareFolderBtn: TextView
    private val loadSharedBtn: TextView
    private val shareConfirmCard: LinearLayout
    private val shareConfirmMessageView: TextView
    private val shareConfirmProceedBtn: TextView
    private val shareConfirmCancelBtn: TextView

    // Legacy Migration Views
    private val legacySection: LinearLayout
    private val legacyContainer: LinearLayout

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
            DualDexComponents.screenTitle(context, "Saves"),
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(DualDexTheme.Spacing.compact)
            }
        )

        inlineStatusBannerView = TextView(context).apply {
            textSize = DualDexTheme.Type.meta
            setTextColor(DualDexTheme.Color.textPrimary)
            background = DualDexComponents.surface(context, elevated = true)
            setPadding(
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.compact)
            )
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        content.addView(
            inlineStatusBannerView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(DualDexTheme.Spacing.section)
            }
        )

        // 1.5 Save Types Overview Card (inline distinction)
        val saveTypesCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "How DualDex Saves Work"))
            addView(TextView(context).apply {
                text = SaveUxCopy.OVERVIEW_BULLETS
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            })
        }
        content.addView(
            saveTypesCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(DualDexTheme.Spacing.section)
            }
        )

        // 2. Active Game Context Card
        gameContextCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            gameTitleView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.sectionTitle
                typeface = Typeface.DEFAULT_BOLD
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            addView(gameTitleView)

            gameMetaView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            }
            addView(gameMetaView)

            gameStorageKeyView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textDisabled)
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            }
            addView(gameStorageKeyView)
        }
        content.addView(gameContextCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // Empty state when no game is active
        emptyGameView = DualDexComponents.emptyState(
            context,
            "No game loaded",
            "Open a game from your Library to manage save states and cartridge saves."
        ).apply {
            background = DualDexComponents.surface(context, elevated = false)
            visibility = View.GONE
        }
        content.addView(emptyGameView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 2.5 Preserved Auto-Resume Card (shown when boot auto-resume was skipped for Hardcore lookup)
        preservedResumeCard = DualDexComponents.surfaceCard(context, elevated = true).apply {
            visibility = View.GONE
            addView(DualDexComponents.sectionTitle(context, "Preserved Auto-Resume"))

            preservedResumeStatusView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.standard))
            }
            addView(preservedResumeStatusView)

            resumePreservedBtn = DualDexComponents.primaryButton(context, "Resume Previous") {
                val (identity, expected) = displayedPreservedResume ?: return@primaryButton
                performAsyncOperation(
                    "Previous session restored!",
                    "Could not restore previous session!",
                    UserFacingErrorMapper.ErrorOperation.LOAD_SAVE_STATE
                ) {
                    saveStateManager.restorePreservedAutoResume(identity, expected)
                }
            }
            keepCurrentSessionBtn = DualDexComponents.secondaryButton(context, "Keep Current") {
                val (identity, expected) = displayedPreservedResume ?: return@secondaryButton
                performAsyncOperation(
                    "Keeping current session",
                    "No preserved auto-resume to clear",
                    UserFacingErrorMapper.ErrorOperation.SAVE_STATE
                ) {
                    saveStateManager.keepCurrentSessionOverPreservedAutoResume(identity, expected)
                }
            }
            preservedResumeBtnRow = actionStrips.strip(resumePreservedBtn, keepCurrentSessionBtn)
            addView(preservedResumeBtnRow)
        }
        content.addView(preservedResumeCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 3. Quick Save & Auto-Resume Section
        quickSaveCard = DualDexComponents.surfaceCard(context, elevated = true).apply {
            addView(DualDexComponents.sectionTitle(context, "Quick Save & Auto-Resume"))

            addView(TextView(context).apply {
                text = SaveUxCopy.QUICK_SAVE_DESC
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            })

            quickSaveStatusView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            }
            addView(quickSaveStatusView)

            autoResumeStatusView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(
                    0,
                    context.dp(SecondaryScreensPassAResponsivePolicy.MICRO_GAP_DP),
                    0,
                    context.dp(DualDexTheme.Spacing.standard)
                )
            }
            addView(autoResumeStatusView)

            qSaveBtn = DualDexComponents.primaryButton(context, "Quick Save") {
                val identity = getRomIdentity() ?: return@primaryButton
                performDetailedOperation("Quick state saved!", UserFacingErrorMapper.ErrorOperation.SAVE_STATE) {
                    val ok = saveStateManager.quickSave(identity)
                    SaveOpOutcome(ok, if (ok) null else UserFacingErrorMapper.saveStateWriteFailed("Quick Save"))
                }
            }
            qLoadBtn = DualDexComponents.secondaryButton(context, "Quick Load") {
                val identity = getRomIdentity() ?: return@secondaryButton
                performDetailedOperation("Quick state loaded!", UserFacingErrorMapper.ErrorOperation.LOAD_SAVE_STATE) {
                    saveStateManager.quickLoadDetailed(identity)
                }
            }
            addView(actionStrips.strip(qSaveBtn, qLoadBtn))

            undoLoadBtn = DualDexComponents.ghostControl(context, "Undo Last Quick-Load") {
                val identity = getRomIdentity() ?: return@ghostControl
                performDetailedOperation(
                    "Restored the game from before the last load",
                    UserFacingErrorMapper.ErrorOperation.LOAD_SAVE_STATE
                ) {
                    undoManager.undoLastLoad(identity)
                }
            }
            addView(undoLoadBtn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(DualDexTheme.Spacing.compact)
            })
        }
        content.addView(quickSaveCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 4. Save Slots Section (1 - 10)
        slotsSection = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(DualDexComponents.sectionTitle(context, "Save States (Slots 1–10)"), LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.tight) })

            addView(TextView(context).apply {
                text = SaveUxCopy.SLOTS_DESC
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
            })

            slotsContainer = LinearLayout(context).apply {
                orientation = VERTICAL
            }
            addView(slotsContainer)
        }
        content.addView(slotsSection, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 5. Battery Save (.sav) Section
        batterySaveCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "Battery Save (.sav)"))

            val desc = TextView(context).apply {
                text = SaveUxCopy.BATTERY_DESC
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(desc)

            batterySaveStatusView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.body
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.standard))
            }
            addView(batterySaveStatusView)

            importBtn = DualDexComponents.secondaryButton(context, "Import Battery Save (.sav)") {
                val identity = getRomIdentity() ?: return@secondaryButton
                val existsOnDisk = hasCanonicalBatterySave ||
                    saveStateManager.canonicalFilePath(identity, SaveStateFiles.BATTERY).let { it.isFile && it.length() > 0L }
                when (batteryImportConfirmState.onImportTapped(identity.sha256, existsOnDisk)) {
                    BatterySaveImportConfirmationState.TapAction.LAUNCH_PICKER_IMMEDIATELY -> {
                        renderBatteryImportConfirmation()
                        onImportSaveRequested?.invoke()
                    }
                    BatterySaveImportConfirmationState.TapAction.PROMPT_CONFIRMATION -> {
                        renderBatteryImportConfirmation()
                    }
                }
            }
            exportBtn = DualDexComponents.secondaryButton(context, "Export .sav") {
                onExportSaveRequested?.invoke()
            }
            addView(actionStrips.strip(importBtn, exportBtn))

            // Inline #178-safe warning & confirmation before replacing existing battery.sav
            batteryImportConfirmCard = DualDexComponents.surfaceCard(context, elevated = true).apply {
                visibility = View.GONE
                addView(TextView(context).apply {
                    text = SaveUxCopy.BATTERY_IMPORT_WARNING
                    setTextColor(DualDexTheme.Color.warning)
                    textSize = DualDexTheme.Type.meta
                    typeface = Typeface.DEFAULT_BOLD
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
                })
                batteryImportConfirmProceedBtn = DualDexComponents.primaryButton(context, "Choose .sav File") {
                    val sha = getRomIdentity()?.sha256
                    val confirmed = batteryImportConfirmState.confirm(sha)
                    renderBatteryImportConfirmation()
                    if (confirmed) {
                        onImportSaveRequested?.invoke()
                    }
                }
                batteryImportConfirmCancelBtn = DualDexComponents.secondaryButton(context, "Cancel") {
                    batteryImportConfirmState.cancel()
                    renderBatteryImportConfirmation()
                }
                addView(actionStrips.strip(batteryImportConfirmProceedBtn, batteryImportConfirmCancelBtn))
            }
            addView(batteryImportConfirmCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(DualDexTheme.Spacing.compact)
            })
        }
        content.addView(batterySaveCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 5b. One-game save archive
        val archiveCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "Save Archive (.zip)"))
            addView(TextView(context).apply {
                text = "This game's battery save, its clock file if it has one, and checksums in one file. " +
                    "An archive is checked in full before anything is replaced."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            })
            exportArchiveBtn = DualDexComponents.secondaryButton(context, "Export Save Archive") {
                val identity = getRomIdentity() ?: return@secondaryButton
                pendingArchiveExportSha = identity.sha256
                launchPicker { exportArchiveLauncher?.launch(UnifiedSaveArchive.suggestedFileName(identity.displayName)) }
            }
            importArchiveBtn = DualDexComponents.secondaryButton(context, "Import Save Archive") {
                // Providers label ZIPs inconsistently; the contents are what gets checked.
                launchPicker { importArchiveLauncher?.launch(arrayOf("*/*")) }
            }
            addView(actionStrips.strip(exportArchiveBtn, importArchiveBtn))
            archiveUnavailableView = TextView(context).apply {
                text = "Save archives are not available on this screen."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
                visibility = View.GONE
            }
            addView(archiveUnavailableView)

            archiveConfirmCard = DualDexComponents.surfaceCard(context, elevated = true).apply {
                visibility = View.GONE
                archiveConfirmMessageView = TextView(context).apply {
                    setTextColor(DualDexTheme.Color.warning)
                    textSize = DualDexTheme.Type.meta
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
                }
                addView(archiveConfirmMessageView)
                archiveConfirmProceedBtn = DualDexComponents.destructiveButton(context, "Replace Save") {
                    val contents = pendingArchive
                    val identity = getRomIdentity()
                    pendingArchive = null
                    renderArchiveControls()
                    if (contents != null && identity != null) importArchive(identity, contents)
                }
                archiveConfirmCancelBtn = DualDexComponents.secondaryButton(context, "Cancel") {
                    pendingArchive = null
                    renderArchiveControls()
                }
                addView(actionStrips.strip(archiveConfirmProceedBtn, archiveConfirmCancelBtn))
            }
            addView(archiveConfirmCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(DualDexTheme.Spacing.compact)
            })
        }
        content.addView(archiveCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 6. Save Storage & Mirror Section
        storageCard = DualDexComponents.surfaceCard(context, elevated = false).apply {
            addView(DualDexComponents.sectionTitle(context, "Save Storage"))

            val desc = TextView(context).apply {
                text = "DualDex saves directly to private internal storage. You can optionally mirror saves to a shared folder for PC transfer or external backup."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(desc)

            storageLocationView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.body
            }
            addView(storageLocationView)

            storageMirrorStatusView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.standard))
            }
            addView(storageMirrorStatusView)

            chooseFolderBtn = DualDexComponents.secondaryButton(context, "Choose Folder") {
                onChooseSavesFolderRequested?.invoke()
            }
            syncSafBtn = DualDexComponents.secondaryButton(context, "Sync to Folder") {
                val identity = getRomIdentity() ?: return@secondaryButton
                performDetailedOperation(
                    "Saves synced to mirror folder",
                    UserFacingErrorMapper.ErrorOperation.MIRROR_SYNC
                ) {
                    saveStateManager.syncCanonicalToSafOutcome(identity)
                }
            }
            addView(actionStrips.strip(chooseFolderBtn, syncSafBtn))

            addView(DualDexComponents.sectionTitle(context, "Backup All Saves"), LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(DualDexTheme.Spacing.section) })
            addView(TextView(context).apply {
                text = "Export every game's battery saves (.sav), save states, and a checksummed manifest.json to a single ZIP archive."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            })
            backupAllBtn = DualDexComponents.secondaryButton(context, "Export / Backup All Saves") {
                val handler = onBackupAllSavesRequested ?: SaveBackupExporter.requestBackupExport
                if (handler != null) {
                    handler.invoke()
                } else {
                    showInlineStatus(UserFacingErrorMapper.backupExportFailed(), isSuccess = false)
                }
            }
            addView(backupAllBtn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            backupStatusView = TextView(context).apply {
                textSize = DualDexTheme.Type.compact
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
                visibility = View.GONE
            }
            addView(backupStatusView)

            addView(DualDexComponents.sectionTitle(context, "Share With Other Emulators"), LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(DualDexTheme.Spacing.section) })
            shareStatusView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.standard))
            }
            addView(shareStatusView)

            shareFolderBtn = DualDexComponents.secondaryButton(context, "Share Folder") {
                if (settingsManager.shareSavesFolderUri != null) {
                    sharePendingConfirmation = SharePendingConfirmation.StopSharing
                    renderShareConfirmation()
                } else {
                    SaveShareStore.requestFolderPicker?.invoke(SaveShareStore.initialPickerUri(context))
                }
            }
            loadSharedBtn = DualDexComponents.secondaryButton(context, "LOAD SAVE") {
                val identity = getRomIdentity() ?: return@secondaryButton
                sharePendingConfirmation = SharePendingConfirmation.LoadShared(identity.sha256)
                renderShareConfirmation()
            }
            addView(actionStrips.strip(shareFolderBtn, loadSharedBtn))

            // Inline #178-safe confirmation for share folder actions
            shareConfirmCard = DualDexComponents.surfaceCard(context, elevated = true).apply {
                visibility = View.GONE
                shareConfirmMessageView = TextView(context).apply {
                    setTextColor(DualDexTheme.Color.warning)
                    textSize = DualDexTheme.Type.meta
                    setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
                }
                addView(shareConfirmMessageView)
                shareConfirmProceedBtn = DualDexComponents.destructiveButton(context, "Confirm") {
                    val pending = sharePendingConfirmation
                    sharePendingConfirmation = null
                    renderShareConfirmation()
                    when (pending) {
                        SharePendingConfirmation.StopSharing -> {
                            settingsManager.shareSavesFolderUri = null
                            refreshUI()
                        }
                        is SharePendingConfirmation.LoadShared -> {
                            val identity = getRomIdentity()
                            if (identity == null || !identity.sha256.equals(pending.romSha256, ignoreCase = true)) {
                                showInlineStatus("Active game changed; review and try again.", isSuccess = false)
                                return@destructiveButton
                            }
                            performAsyncOperation(
                                "Shared save loaded",
                                "Could not load shared save (missing, wrong size, or backup failed)",
                                UserFacingErrorMapper.ErrorOperation.IMPORT_BATTERY_SAVE
                            ) {
                                saveStateManager.loadSharedSave(identity)
                            }
                        }
                        null -> Unit
                    }
                }
                shareConfirmCancelBtn = DualDexComponents.secondaryButton(context, "Cancel") {
                    sharePendingConfirmation = null
                    renderShareConfirmation()
                }
                addView(actionStrips.strip(shareConfirmProceedBtn, shareConfirmCancelBtn))
            }
            addView(shareConfirmCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(DualDexTheme.Spacing.compact)
            })
        }
        content.addView(storageCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.section)
        })

        // 7. Legacy Saves Section (Hidden by default, shown only if unmigrated saves exist)
        legacySection = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = View.GONE
            addView(DualDexComponents.sectionTitle(context, "Discovered Legacy Saves"), LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(DualDexTheme.Spacing.tight) })

            val desc = TextView(context).apply {
                text = "Unmigrated saves found from earlier DualDex versions. Selecting migrate will associate them with the active game."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(desc)

            legacyContainer = LinearLayout(context).apply { orientation = VERTICAL }
            addView(legacyContainer)
        }
        content.addView(legacySection, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        refreshUI()
    }

    private fun getRomIdentity(): RomIdentity? = viewModel.activeRomIdentity.value?.takeIf { it.isValid }

    private val isBusy: Boolean
        get() = activeOperationIds.isNotEmpty()

    private fun renderBatteryImportConfirmation() {
        val sha = getRomIdentity()?.sha256
        val show = !isBusy && batteryImportConfirmState.isPendingFor(sha)
        batteryImportConfirmCard.visibility = if (show) View.VISIBLE else View.GONE
        batteryImportConfirmProceedBtn.isEnabled = !isBusy && sha != null
        batteryImportConfirmCancelBtn.isEnabled = !isBusy
    }

    private fun renderArchiveControls() {
        val identity = getRomIdentity()
        val contents = pendingArchive?.takeIf { it.romSha256.equals(identity?.sha256, ignoreCase = true) }
        pendingArchive = contents
        val hasPicker = exportArchiveLauncher != null
        exportArchiveBtn.isEnabled = !isBusy && identity != null && hasPicker
        importArchiveBtn.isEnabled = !isBusy && identity != null && hasPicker
        archiveUnavailableView.visibility = if (isAttachedToWindow && !hasPicker) View.VISIBLE else View.GONE
        archiveConfirmCard.visibility = if (contents != null && !isBusy) View.VISIBLE else View.GONE
        if (contents != null) {
            val saved = SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault()).format(Date(contents.exportedAtMs))
            archiveConfirmMessageView.text = "Replace this game's battery save with the archive from $saved " +
                "(${contents.batterySav.size / 1024} KB${if (contents.rtc != null) " and clock" else ""})? " +
                "The current save is backed up first and the game restarts."
        }
    }

    private fun launchPicker(launch: () -> Unit) {
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            showInlineStatus("No file picker is available on this device.", isSuccess = false)
        }
    }

    private fun registerArchivePickers() {
        val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<ComponentActivity>().firstOrNull()
        val host = ArchivePickerHost.select(activity?.activityResultRegistry, hostPickerRegistry) ?: return
        exportArchiveLauncher = host.registry.register(
            "${host.keyPrefix}_export", ActivityResultContracts.CreateDocument("application/zip")
        ) { uri -> if (uri != null) exportArchive(uri) }
        importArchiveLauncher = host.registry.register(
            "${host.keyPrefix}_import", ActivityResultContracts.OpenDocument()
        ) { uri -> if (uri != null) inspectArchive(uri) }
    }

    private fun exportArchive(uri: Uri) {
        val identity = getRomIdentity()
        if (identity == null || !identity.sha256.equals(pendingArchiveExportSha, ignoreCase = true)) {
            showInlineStatus("Active game changed; export the archive again.", isSuccess = false)
            return
        }
        performDetailedOperation("Save archive exported", UserFacingErrorMapper.ErrorOperation.EXPORT_BATTERY_SAVE) {
            // "wt": a longer file being replaced must not keep its old tail.
            saveStateManager.exportSaveArchive(identity) { context.contentResolver.openOutputStream(uri, "wt") }
        }
    }

    /** Checks the picked archive; nothing is changed until the inline confirmation is accepted. */
    private fun inspectArchive(uri: Uri) {
        val identity = getRomIdentity() ?: return
        performDetailedOperation(
            "Archive checked. Confirm below to replace the save.",
            UserFacingErrorMapper.ErrorOperation.IMPORT_BATTERY_SAVE
        ) {
            val result = context.contentResolver.openInputStream(uri)?.use(UnifiedSaveArchive::read)
            when {
                result is UnifiedSaveArchive.ReadResult.Rejected -> SaveOpOutcome(false, result.reason)
                result !is UnifiedSaveArchive.ReadResult.Valid -> SaveOpOutcome(false, "The archive could not be opened.")
                !result.contents.romSha256.equals(identity.sha256, ignoreCase = true) ->
                    SaveOpOutcome(false, "This archive belongs to a different game or ROM version.")
                else -> {
                    withContext(Dispatchers.Main) { pendingArchive = result.contents }
                    SaveOpOutcome(true)
                }
            }
        }
    }

    private fun importArchive(identity: RomIdentity, contents: UnifiedSaveArchive.Contents) {
        performDetailedOperation(
            "Save archive imported. The game restarted with it.",
            UserFacingErrorMapper.ErrorOperation.IMPORT_BATTERY_SAVE
        ) {
            saveStateManager.importSaveArchive(identity, contents)
        }
    }

    /** Decodes to about a tile's size, so an unexpectedly large picture cannot exhaust memory. */
    private fun decodeThumbnail(image: ByteArray): Bitmap? = runCatching {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, options)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > MAX_THUMBNAIL_EDGE_PX) options.inSampleSize *= 2
        BitmapFactory.decodeByteArray(image, 0, image.size, options)
    }.getOrNull()

    private fun renderShareConfirmation() {
        val currentSha = getRomIdentity()?.sha256
        val pending = sharePendingConfirmation
        if (pending is SharePendingConfirmation.LoadShared &&
            (currentSha == null || !pending.romSha256.equals(currentSha, ignoreCase = true))
        ) {
            sharePendingConfirmation = null
        }
        when (sharePendingConfirmation) {
            SharePendingConfirmation.StopSharing -> {
                shareConfirmCard.visibility = View.VISIBLE
                shareConfirmMessageView.text =
                    "Stop sharing saves? DualDex stops copying <rom>.sav to the shared folder. Files already there are left alone."
                shareConfirmProceedBtn.text = "Stop Sharing"
            }
            is SharePendingConfirmation.LoadShared -> {
                shareConfirmCard.visibility = View.VISIBLE
                shareConfirmMessageView.text =
                    "Load the shared save? Your current save is backed up as <rom>.backup-<date>.sav in the shared folder, then the shared <rom>.sav replaces it and the game restarts. Auto-resume is cleared so an old state can't overwrite it."
                shareConfirmProceedBtn.text = "Load Save"
            }
            null -> {
                shareConfirmCard.visibility = View.GONE
            }
        }
        shareConfirmProceedBtn.isEnabled = !isBusy
        shareConfirmCancelBtn.isEnabled = !isBusy
    }

    private fun renderBusyState() {
        val identity = getRomIdentity()
        val hasGame = identity != null
        val mayLoad = viewModel.coreCoordinator.raHardcorePolicy.mayLoadSaveState
        val preserved = identity?.let { saveStateManager.preservedAutoResumeFor(it) }
        if (identity != null && preserved != null) {
            preservedResumeCard.visibility = View.VISIBLE
            if (mayLoad) {
                displayedPreservedResume = identity to preserved
                preservedResumeStatusView.text =
                    "Boot auto-resume (${preserved.resumeFileName}) was skipped while checking RetroAchievements. " +
                        "Automatic saves will not overwrite it until you choose which session to keep."
                preservedResumeBtnRow.visibility = View.VISIBLE
                resumePreservedBtn.isEnabled = !isBusy && hasGame
                keepCurrentSessionBtn.isEnabled = !isBusy && hasGame
            } else {
                displayedPreservedResume = null
                preservedResumeStatusView.text =
                    "Boot auto-resume (${preserved.resumeFileName}) is protected while RetroAchievements Hardcore is active. " +
                        "Automatic pause and switch saves will not overwrite it."
                preservedResumeBtnRow.visibility = View.GONE
                resumePreservedBtn.isEnabled = false
                keepCurrentSessionBtn.isEnabled = false
            }
        } else {
            displayedPreservedResume = null
            preservedResumeCard.visibility = View.GONE
        }
        qSaveBtn.isEnabled = !isBusy && hasGame
        qLoadBtn.isEnabled = !isBusy && hasGame && mayLoad
        undoLoadBtn.isEnabled = !isBusy && hasGame && hasUndo && mayLoad
        shareFolderBtn.isEnabled = !isBusy
        loadSharedBtn.isEnabled = !isBusy && hasGame && settingsManager.shareSavesFolderUri != null
        importBtn.isEnabled = !isBusy && hasGame
        exportBtn.isEnabled = !isBusy && hasGame
        chooseFolderBtn.isEnabled = !isBusy
        syncSafBtn.isEnabled = !isBusy && hasGame
        backupAllBtn.isEnabled = !isBusy
        busyDependentButtons.forEach { (button, enabledWithoutBusy) ->
            button.isEnabled = !isBusy && enabledWithoutBusy
        }
        renderBatteryImportConfirmation()
        renderArchiveControls()
        renderShareConfirmation()
    }

    private fun showInlineStatus(message: String, isSuccess: Boolean) {
        inlineStatusBannerView.text = message
        inlineStatusBannerView.setTextColor(
            if (isSuccess) DualDexTheme.Color.accent else DualDexTheme.Color.danger
        )
        inlineStatusBannerView.visibility = View.VISIBLE
    }

    private fun renderBackupStatus(status: BackupStatus?) {
        if (status == null) {
            backupStatusView.visibility = View.GONE
            return
        }
        backupStatusView.text = status.message
        backupStatusView.setTextColor(
            if (status.isSuccess) DualDexTheme.Color.accent else DualDexTheme.Color.danger
        )
        backupStatusView.visibility = View.VISIBLE
        showInlineStatus(status.message, status.isSuccess)
    }

    private fun beginBusyOperation(): Long {
        val id = ++nextOperationId
        activeOperationIds += id
        renderBusyState()
        return id
    }

    private fun endBusyOperation(id: Long) {
        if (activeOperationIds.remove(id)) renderBusyState()
    }

    private fun performAsyncOperation(
        successMsg: String,
        failureMsg: String,
        errorOperation: UserFacingErrorMapper.ErrorOperation,
        operation: suspend () -> Boolean
    ) {
        performDetailedOperation(successMsg, errorOperation) {
            val ok = operation()
            SaveOpOutcome(ok, if (ok) null else failureMsg)
        }
    }

    private fun performDetailedOperation(
        successMsg: String,
        errorOperation: UserFacingErrorMapper.ErrorOperation,
        operation: suspend () -> SaveOpOutcome
    ) {
        val scope = viewScope ?: return
        val operationId = beginBusyOperation()
        scope.launch(Dispatchers.IO) {
            val outcome = try {
                operation()
            } catch (e: Exception) {
                SaveOpOutcome(
                    false,
                    UserFacingErrorMapper.fromThrowable(e, errorOperation)
                )
            }
            withContext(NonCancellable + Dispatchers.Main) {
                endBusyOperation(operationId)
                if (isAttachedToWindow) {
                    val message = if (outcome.success) {
                        outcome.userMessage?.takeIf { it.isNotBlank() } ?: successMsg
                    } else {
                        UserFacingErrorMapper.sanitizeUserMessage(
                            outcome.userMessage,
                            UserFacingErrorMapper.fromThrowable(null, errorOperation)
                        )
                    }
                    showInlineStatus(message, outcome.success)
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    refreshUI()
                }
            }
        }
    }

    fun refreshUI() {
        val myGeneration = ++refreshGeneration
        val identity = getRomIdentity()
        val profile = viewModel.activeProfile.value

        slotOverwriteState.syncActiveRom(identity?.sha256)
        batteryImportConfirmState.syncActiveRom(identity?.sha256)

        val sharing = settingsManager.shareSavesFolderUri != null
        shareFolderBtn.text = if (sharing) "Stop Sharing" else "Share Folder"
        shareStatusView.text = if (sharing) {
            "On: in-game saves are also copied to <rom>.sav in the shared folder. A save changed by another " +
                "emulator is never overwritten; use LOAD SAVE to bring it in."
        } else {
            "Off. Pick the folder where your other emulator stores battery saves to keep a plain <rom>.sav that other emulators can use."
        }
        if (identity == null || !identity.isValid) {
            hasUndo = false
            hasCanonicalBatterySave = false
            cachedSlots = emptyList()
            cachedThumbs = emptyMap()
            cachedSlotsIdentity = null
            cachedSlotsProfile = null
            cachedLegacyCandidates = emptyList()
            gameContextCard.visibility = View.GONE
            emptyGameView.visibility = View.VISIBLE
            busyDependentButtons.clear()
            renderBusyState()

            quickSaveStatusView.text = "No active game loaded."
            autoResumeStatusView.text = "Auto-Resume: inactive (no active game)."
            batterySaveStatusView.text = "No active game loaded."
            storageLocationView.text = "Internal Storage: Active (Private)"
            storageMirrorStatusView.text = "Shared Mirror: Inactive"

            slotsContainer.removeAllViews()
            val emptySlotText = TextView(context).apply {
                text = "No save slots available without an active game."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.compact), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            slotsContainer.addView(emptySlotText)

            legacySection.visibility = View.GONE
            legacyContainer.removeAllViews()
            return
        }

        emptyGameView.visibility = View.GONE
        gameContextCard.visibility = View.VISIBLE
        gameTitleView.text = identity.displayName
        gameMetaView.text = "Build ${identity.shortHash} · ${profile.name.ifBlank { "Standard GBA" }}"
        gameStorageKeyView.text = "Storage Key: ${identity.storageKey}"

        renderBusyState()

        quickSaveStatusView.text = "Checking quick save status..."
        autoResumeStatusView.text = "Checking auto-resume status..."
        batterySaveStatusView.text = "Checking battery save status..."
        storageMirrorStatusView.text = "Checking mirror status..."

        val scope = viewScope ?: CoroutineScope(Dispatchers.Main + SupervisorJob())
        scope.launch(Dispatchers.IO) {
            val isSaf = saveStateManager.isUsingSaf()
            val mirrorStatus = saveStateManager.getSafMirrorStatus(identity)
            val dirDesc = saveStateManager.getSaveDirectoryDescription()

            val bInfo = saveStateManager.getBatterySaveInfo(identity, profile.name, profile.id)
            val qFile = saveStateManager.canonicalFilePath(identity, SaveStateFiles.QUICK_SAVE)
            val qLastModified = if (qFile.exists() && qFile.length() > 0L) qFile.lastModified() else 0L
            val autoResumeFile = saveStateManager.canonicalFilePath(identity, SaveStateFiles.AUTO_RESUME)
            val autoResumeModified = if (autoResumeFile.exists() && autoResumeFile.length() > 0L) autoResumeFile.lastModified() else 0L

            val slots = saveStateManager.getAllSlotsInfo(identity, SaveStateFiles.SLOT_COUNT, profile.name, profile.id)
            if (!settingsManager.isSchemaReadOnly) {
                synchronized(SaveStateManager.globalSaveLock) { thumbnailStore.deleteOrphans(identity.storageKey) }
            }
            val thumbs = slots.associate { slot ->
                slot.slotIndex to thumbnailStore.read(identity.storageKey, slot.slotIndex)?.let(::decodeThumbnail)
            }
            val undoAvailable = undoManager.isAvailable(identity)
            val candidates = saveStateManager.discoverLegacyCandidates()

            withContext(Dispatchers.Main) {
                if (!isActive || !isAttachedToWindow || myGeneration != refreshGeneration) return@withContext
                if (getRomIdentity() != identity || viewModel.activeProfile.value != profile) return@withContext

                hasCanonicalBatterySave = bInfo.exists

                // Quick Save & Auto-Resume status
                val sdf = SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.getDefault())
                quickSaveStatusView.text = if (qLastModified > 0L) {
                    "Quick Save: ${sdf.format(Date(qLastModified))}"
                } else {
                    "Quick Save: none created yet."
                }
                autoResumeStatusView.text = if (autoResumeModified > 0L) {
                    "Auto-Resume (onPause/close): ${sdf.format(Date(autoResumeModified))} — kept separate from Quick Save"
                } else {
                    "Auto-Resume (onPause/close): none saved yet — kept separate from Quick Save"
                }

                // Battery Save status
                batterySaveStatusView.text = if (bInfo.exists) {
                    val sizeKb = bInfo.sizeBytes / 1024
                    "Active Save: ${sizeKb} KB · ${bInfo.formattedDate}"
                } else {
                    "No .sav file found on disk (auto-saves on in-game save / pause)."
                }

                // Storage status
                storageLocationView.text = "Internal Storage: Active (Private)"
                storageMirrorStatusView.text = if (isSaf) {
                    "Shared Mirror: $dirDesc (${mirrorStatus})"
                } else {
                    "Shared Mirror: None configured (select a folder to enable PC sync)"
                }

                // Slots
                hasUndo = undoAvailable
                cachedSlots = slots
                cachedThumbs = thumbs
                cachedSlotsIdentity = identity
                cachedSlotsProfile = profile
                cachedLegacyCandidates = candidates
                renderSlots(slots, thumbs, identity, profile)

                // Legacy Candidates
                renderLegacyCandidates(candidates, identity)
            }
        }
    }

    /**
     * Thumbnail grid, [slotColumns] per row (two by default). Tap a filled tile to load it; SAVE
     * writes the slot (showing an inline `#178`-safe overwrite prompt directly below the row when
     * it would overwrite).
     */
    private fun renderSlots(
        slots: List<SaveSlotInfo>,
        thumbs: Map<Int, Bitmap?>,
        identity: RomIdentity,
        profile: RomHackProfile
    ) {
        busyDependentButtons.clear()
        slotsContainer.removeAllViews()
        val current = slots.filter { it.exists }.maxByOrNull { it.timestampMs }?.slotIndex
        val pendingOverwrite = slotOverwriteState.pending?.takeIf {
            it.romSha256.equals(identity.sha256, ignoreCase = true)
        }
        val columns = slotColumns.coerceAtLeast(1)
        slots.chunked(columns).forEachIndexed { rowIndex, pair ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (i in 0 until columns) {
                val slot = pair.getOrNull(i)
                // Empty cells keep the last row's tiles the same width as the rows above.
                val cell = if (slot != null) {
                    slotTile(slot, thumbs[slot.slotIndex], slot.slotIndex == current, identity, profile)
                } else {
                    View(context)
                }
                row.addView(cell, LayoutParams(0, if (slot != null) LayoutParams.WRAP_CONTENT else 0, 1f).apply {
                    if (i < columns - 1) {
                        marginEnd = context.dp(SecondaryScreensPassAResponsivePolicy.SAVE_SLOT_GAP_DP)
                    }
                })
            }
            slotsContainer.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                if (rowIndex > 0) topMargin = context.dp(DualDexTheme.Spacing.compact)
            })

            if (pendingOverwrite != null && pair.any { it.slotIndex == pendingOverwrite.slotIndex }) {
                slotsContainer.addView(
                    slotOverwriteConfirmCard(pendingOverwrite, identity),
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = context.dp(DualDexTheme.Spacing.compact)
                    }
                )
            }
        }
        renderBusyState()
    }

    override val hasBackStep: Boolean get() = slotOverwriteState.pending != null

    override fun stepBack() = cancelSlotOverwrite()

    private fun cancelSlotOverwrite() {
        slotOverwriteState.cancel()
        getRomIdentity()?.let { renderSlots(cachedSlots, cachedThumbs, it, viewModel.activeProfile.value) }
    }

    private fun slotOverwriteConfirmCard(
        pending: PendingSlotOverwrite,
        identity: RomIdentity
    ): LinearLayout = DualDexComponents.surfaceCard(context, elevated = true).apply {
        addView(TextView(context).apply {
            text = "Overwrite Slot ${pending.slotIndex}?"
            setTextColor(DualDexTheme.Color.warning)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        addView(TextView(context).apply {
            text = "Saved ${pending.existingFormattedDate}. The previous state is kept as a .bak until the next overwrite."
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
        })
        val confirmBtn = DualDexComponents.destructiveButton(context, "Confirm Overwrite") {
            val active = getRomIdentity()
            val slotToWrite = slotOverwriteState.confirm(active?.sha256)
            renderSlots(cachedSlots, cachedThumbs, identity, viewModel.activeProfile.value)
            if (slotToWrite == null || active == null || !active.sha256.equals(identity.sha256, ignoreCase = true)) {
                showInlineStatus("Active game changed; slot overwrite canceled.", isSuccess = false)
                return@destructiveButton
            }
            performDetailedOperation(
                "Slot $slotToWrite saved!",
                UserFacingErrorMapper.ErrorOperation.SAVE_STATE
            ) {
                val ok = saveStateManager.saveSlot(active, slotToWrite)
                SaveOpOutcome(ok, if (ok) null else UserFacingErrorMapper.saveStateWriteFailed("Slot $slotToWrite"))
            }
        }
        busyDependentButtons += confirmBtn to true

        val cancelBtn = DualDexComponents.secondaryButton(context, "Cancel") {
            cancelSlotOverwrite()
        }
        busyDependentButtons += cancelBtn to true
        addView(actionStrips.strip(confirmBtn, cancelBtn))
    }

    private fun slotTile(
        slot: SaveSlotInfo,
        thumb: Bitmap?,
        isCurrent: Boolean,
        identity: RomIdentity,
        profile: RomHackProfile
    ): View = LinearLayout(context).apply {
        orientation = VERTICAL
        background = if (isCurrent) {
            DualDexComponents.lcdPanel(context, strokeColor = DualDexTheme.Color.accent)
        } else {
            DualDexComponents.surface(context)
        }
        val pad = context.dp(DualDexTheme.Spacing.compact)
        setPadding(pad, pad, pad, pad)
        contentDescription = "Slot ${slot.slotIndex}" + if (slot.exists) ", saved ${slot.formattedDate}" else ", empty"

        // GBA aspect (3:2) from the tile width.
        val image = object : ImageView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val w = MeasureSpec.getSize(widthMeasureSpec)
                setMeasuredDimension(w, w * 2 / 3)
            }
        }.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(DualDexTheme.Color.background)
            if (thumb != null) {
                setImageBitmap(thumb)
                drawable?.isFilterBitmap = false // pixel art: no smoothing when scaled up
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        addView(TextView(context).apply {
            text = "Slot ${slot.slotIndex}" + if (isCurrent) " · current" else ""
            setTextColor(if (isCurrent) DualDexTheme.Color.accent else DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
        })
        addView(TextView(context).apply {
            text = if (slot.exists) slot.formattedDate else "Empty"
            setTextColor(if (slot.exists) DualDexTheme.Color.textSecondary else DualDexTheme.Color.textDisabled)
            textSize = DualDexTheme.Type.meta
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })

        if (slot.exists) {
            val mayLoad = viewModel.coreCoordinator.raHardcorePolicy.mayLoadSaveState
            setOnClickListener {
                if (isBusy) return@setOnClickListener
                if (!viewModel.coreCoordinator.raHardcorePolicy.mayLoadSaveState) {
                    val msg = UserFacingErrorMapper.invalidOrIncompatibleSaveState(
                        "Slot ${slot.slotIndex}",
                        hardcoreBlocked = true
                    )
                    showInlineStatus(msg, isSuccess = false)
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                performDetailedOperation(
                    "Slot ${slot.slotIndex} loaded (Undo Last Quick-Load reverts)",
                    UserFacingErrorMapper.ErrorOperation.LOAD_SAVE_STATE
                ) {
                    saveStateManager.loadSlotDetailed(identity, slot.slotIndex, profile.name, profile.id)
                }
            }
            AccessibilityHelpers.makeControl(
                this, "${if (mayLoad) "Load slot" else "Slot"} ${slot.slotIndex}, saved ${slot.formattedDate}"
            )
            // setOnClickListener() and makeControl() both enable the tile, so gate it afterwards.
            isClickable = mayLoad
            isFocusable = mayLoad
        }

        val saveBtn = DualDexComponents.secondaryButton(context, "SAVE") {
            val action = slotOverwriteState.onSaveTapped(
                romSha256 = identity.sha256,
                slotIndex = slot.slotIndex,
                slotExists = slot.exists,
                existingFormattedDate = slot.formattedDate
            )
            when (action) {
                SaveSlotOverwriteState.TapAction.SAVE_IMMEDIATELY -> {
                    performDetailedOperation(
                        "Slot ${slot.slotIndex} saved!",
                        UserFacingErrorMapper.ErrorOperation.SAVE_STATE
                    ) {
                        val ok = saveStateManager.saveSlot(identity, slot.slotIndex)
                        SaveOpOutcome(ok, if (ok) null else UserFacingErrorMapper.saveStateWriteFailed("Slot ${slot.slotIndex}"))
                    }
                }
                SaveSlotOverwriteState.TapAction.PROMPT_CONFIRMATION -> {
                    renderSlots(cachedSlots, cachedThumbs, identity, profile)
                }
            }
        }
        saveBtn.contentDescription = "Save to slot ${slot.slotIndex}"
        busyDependentButtons += saveBtn to true
        addView(saveBtn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(DualDexTheme.Spacing.tight)
        })
    }

    private fun renderLegacyCandidates(candidates: List<LegacyCandidate>, identity: RomIdentity) {
        legacyContainer.removeAllViews()
        if (candidates.isEmpty()) {
            legacySection.visibility = View.GONE
            return
        }

        legacySection.visibility = View.VISIBLE
        candidates.forEachIndexed { index, cand ->
            val candRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
                background = DualDexComponents.surface(context, elevated = false)
                setPadding(
                    context.dp(DualDexTheme.Spacing.standard),
                    context.dp(DualDexTheme.Spacing.compact),
                    context.dp(DualDexTheme.Spacing.compact),
                    context.dp(DualDexTheme.Spacing.compact)
                )
            }

            val textLayout = LinearLayout(context).apply {
                orientation = VERTICAL
                val title = TextView(context).apply {
                    text = cand.sourceFile.name
                    setTextColor(DualDexTheme.Color.textPrimary)
                    textSize = DualDexTheme.Type.body
                    typeface = Typeface.DEFAULT_BOLD
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                }
                val meta = TextView(context).apply {
                    val sizeKb = cand.sizeBytes / 1024
                    text = "${cand.suggestedTitle} · ${sizeKb} KB"
                    setTextColor(DualDexTheme.Color.textSecondary)
                    textSize = DualDexTheme.Type.meta
                    setPadding(0, context.dp(SecondaryScreensPassAResponsivePolicy.MICRO_GAP_DP), 0, 0)
                }
                addView(title)
                addView(meta)
            }
            candRow.addView(textLayout, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

            val migrateBtn = DualDexComponents.secondaryButton(context, "Migrate") {
                performAsyncOperation(
                    "Migrated ${cand.sourceFile.name}!",
                    "Migration failed",
                    UserFacingErrorMapper.ErrorOperation.SAVE_STATE
                ) {
                    val res = saveStateManager.assignLegacyCandidate(cand, identity)
                    res.isSuccess
                }
            }
            busyDependentButtons += migrateBtn to true
            candRow.addView(migrateBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(DualDexTheme.Spacing.compact)
            })

            legacyContainer.addView(candRow, LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = if (index == candidates.lastIndex) 0 else context.dp(DualDexTheme.Spacing.compact)
            })
        }
        renderBusyState()
    }

    /** Adapts strips, padding and the slot grid before the children are measured. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        val widthPx = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0
        else MeasureSpec.getSize(widthMeasureSpec)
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

        val gridWidthDp = if (widthPx > 0) (widthPx - paddingLeft - paddingRight) / density else 0f
        val columns = SecondaryScreensPassAResponsivePolicy.saveSlotColumns(gridWidthDp, heightDp)
        if (columns != slotColumns) {
            slotColumns = columns
            // Tiles are rebuilt outside the measure pass; the grid is not laid out mid-rebuild.
            post { rebuildSlotGridForLayoutChange() }
        }

        actionStrips.update(widthPx)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * Re-renders the cached slots with the current column count. Mirrors the tail of [refreshUI]
     * (slots, then legacy candidates) so the busy-dependent button list stays complete, and skips
     * when the cache belongs to another game: the pending refresh renders that one.
     */
    private fun rebuildSlotGridForLayoutChange() {
        if (!isAttachedToWindow || cachedSlots.isEmpty()) return
        val identity = cachedSlotsIdentity ?: return
        val profile = cachedSlotsProfile ?: return
        if (getRomIdentity() != identity || viewModel.activeProfile.value != profile) return
        renderSlots(cachedSlots, cachedThumbs, identity, profile)
        renderLegacyCandidates(cachedLegacyCandidates, identity)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewScope?.cancel()
        viewScope = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope ->
            scope.launch {
                viewModel.activeRomIdentity.collectLatest { refreshUI() }
            }
            scope.launch {
                viewModel.activeProfile.collectLatest { refreshUI() }
            }
            scope.launch {
                viewModel.coreCoordinator.raHardcoreChanges.collectLatest { refreshUI() }
            }
            scope.launch {
                saveStateManager.preservedAutoResume.collectLatest { refreshUI() }
            }
            scope.launch {
                saveStateManager.backupStatus.collectLatest { renderBackupStatus(it) }
            }
        }
        // After the scope exists: a result picked while this view was detached is delivered during registration.
        registerArchivePickers()
        renderBackupStatus(saveStateManager.backupStatus.value)
        refreshUI()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        viewScope?.cancel()
        viewScope = null
        refreshGeneration++
        exportArchiveLauncher?.unregister()
        importArchiveLauncher?.unregister()
        exportArchiveLauncher = null
        importArchiveLauncher = null
        pendingArchive = null
        activeOperationIds.clear()
        busyDependentButtons.clear()
        renderBusyState()
    }

    companion object {
        private const val MAX_THUMBNAIL_EDGE_PX = 1024

        /**
         * Set by the Activity for the second-screen companion, whose window context does not lead
         * back to an Activity. Cleared when that Activity is destroyed.
         */
        var hostPickerRegistry: ActivityResultRegistry? = null
    }
}
