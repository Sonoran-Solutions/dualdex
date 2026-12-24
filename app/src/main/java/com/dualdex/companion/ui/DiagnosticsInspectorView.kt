package com.dualdex.companion.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.dualdex.BuildInfo
import com.dualdex.CompanionCapabilitiesSummary
import com.dualdex.DiagnosticsSnapshot
import com.dualdex.DisplayDescriptor
import com.dualdex.companion.RomSessionVerdict
import com.dualdex.emulator.CoreLocator
import com.dualdex.emulator.CoreProvenance
import com.dualdex.emulator.SaveStateManager
import com.dualdex.retroachievements.RetroAchievementsService
import com.dualdex.system.SystemDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Inline (never a dialog, #178) diagnostics panel; hosted and expanded by [MoreScreenView]. */
class DiagnosticsInspectorView(
    context: Context,
    private val session: () -> DiagnosticsSession
) : LinearLayout(context) {
    private val copy = DualDexComponents.primaryButton(context, "Copy Sanitized Bug Report") { load(copyWhenReady = true) }
    private val status = text("", DualDexTheme.Type.meta, DualDexTheme.Color.textSecondary).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val rows = LinearLayout(context).apply { orientation = VERTICAL }
    private var scope: CoroutineScope? = null
    private var loading: Job? = null

    init {
        orientation = VERTICAL
        background = DualDexComponents.surface(context, elevated = true)
        val inset = context.dp(DualDexTheme.Spacing.standard)
        setPadding(inset, inset, inset, inset)
        addView(text(
            "File paths, ROM file names, account names, and sign-in tokens are left out.",
            DualDexTheme.Type.meta, DualDexTheme.Color.textSecondary
        ))
        addView(copy, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(DualDexTheme.Spacing.compact)
        })
        addView(status)
        addView(rows)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scope?.cancel()
        scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        load(copyWhenReady = false)
    }

    override fun onDetachedFromWindow() {
        scope?.cancel()
        scope = null
        super.onDetachedFromWindow()
    }

    /** Collects a fresh model every time, so a copied report never describes an earlier game. */
    private fun load(copyWhenReady: Boolean) {
        val current = scope ?: return
        loading?.cancel()
        status.text = "Collecting diagnostics…"
        loading = current.launch {
            val model = try {
                withContext(Dispatchers.IO) {
                    DiagnosticsInspectorModel.collectForStableSession(session) { collect(context, it) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status.text = "Could not collect diagnostics. Try again."
                return@launch
            }
            if (model == null) {
                status.text = "The game changed while collecting. Try again."
                return@launch
            }
            render(model)
            status.text = when {
                !copyWhenReady -> ""
                copyToClipboard(model.formatSanitizedBugReport()) -> "Copied. Review it before posting."
                else -> "Could not copy to clipboard"
            }
        }
    }

    private fun render(model: DiagnosticsInspectorModel) {
        rows.removeAllViews()
        model.sections.forEach { section ->
            rows.addView(DualDexComponents.sectionTitle(context, section.title).apply {
                isAccessibilityHeading = true
                setPadding(0, context.dp(DualDexTheme.Spacing.section), 0, context.dp(DualDexTheme.Spacing.tight))
            })
            section.rows.forEach { row ->
                rows.addView(text(row.label, DualDexTheme.Type.compact, DualDexTheme.Color.textSecondary))
                rows.addView(text(row.value, DualDexTheme.Type.body, DualDexTheme.Color.textPrimary).apply {
                    setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.tight))
                })
            }
        }
    }

    private fun copyToClipboard(report: String): Boolean = runCatching {
        val clipboard = context.applicationContext.getSystemService(ClipboardManager::class.java)
            ?: return@runCatching false
        clipboard.setPrimaryClip(ClipData.newPlainText("DualDex Bug Report", report))
        true
    }.getOrDefault(false)

    private fun text(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value
        textSize = size
        typeface = Typeface.DEFAULT
        setTextColor(color)
    }

    companion object {
        private fun romCacheDir(context: Context) = File(context.applicationContext.filesDir, "rom_cache")

        /** Console of the running game, or null when nothing is loaded or it cannot be identified. */
        internal fun activeSystem(context: Context): SystemDescriptor? =
            SaveStateManager.getInstance(context).activeIdentity?.takeIf { it.isValid }
                ?.let { DiagnosticsInspectorModel.systemOfCachedRom(romCacheDir(context), it.sha256) }

        /** Describes the running game with the verdict its session published; nothing is detected again. */
        private fun collect(context: Context, session: RomSessionVerdict): DiagnosticsInspectorModel {
            val app = context.applicationContext
            val (identity, profile) = session
            // A session bound without compatibility evidence has an identity but an empty verdict.
            val trust = session.trust.takeIf { it.hasActiveRom || identity == null }
                ?: session.trust.copy(activeRomSha256 = identity?.sha256)
            val system = identity?.let { DiagnosticsInspectorModel.systemOfCachedRom(romCacheDir(app), it.sha256) }
            val abi = Build.SUPPORTED_ABIS?.firstOrNull().orEmpty().ifBlank { "unknown" }
            val snapshot = DiagnosticsSnapshot(
                versionName = BuildInfo.versionName,
                versionCode = BuildInfo.versionCode,
                buildType = BuildInfo.buildType,
                androidRelease = Build.VERSION.RELEASE ?: "unknown",
                androidSdkInt = Build.VERSION.SDK_INT,
                deviceManufacturer = Build.MANUFACTURER ?: "unknown",
                deviceModel = Build.MODEL ?: "unknown",
                cpuAbi = abi,
                displays = displays(app),
                activeRomSha256 = identity?.sha256,
                activeProfileId = profile.id,
                activeProfileName = profile.name,
                compatibilityStatus = trust.activeStatus,
                exactRuntimeVerified = trust.exactRuntimeVerified,
                engine = profile.engine,
                baseGame = profile.baseGame,
                capabilities = CompanionCapabilitiesSummary(
                    liveMemoryRead = trust.mayReadLiveMemory,
                    battleStateRead = trust.mayReadBattleState
                ),
                coreVersion = CoreProvenance.diagnosticsSummaryForFile(
                    CoreLocator.locate(app.applicationInfo?.nativeLibraryDir), abi
                )
            )
            return DiagnosticsInspectorModel(
                snapshot, system, profile, trust, RetroAchievementsService.get(app).state.value
            )
        }

        private fun displays(context: Context): List<DisplayDescriptor> {
            val manager = context.getSystemService(DisplayManager::class.java) ?: return emptyList()
            val presentation = manager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            val presentationIds = presentation.map { it.displayId }.toSet()
            return (manager.displays + presentation).distinctBy { it.displayId }.map { display ->
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                display.getRealMetrics(metrics)
                DisplayDescriptor(
                    displayId = display.displayId,
                    isPresentationCategory = display.displayId in presentationIds,
                    isDefaultDisplay = display.displayId == Display.DEFAULT_DISPLAY,
                    widthPx = metrics.widthPixels,
                    heightPx = metrics.heightPixels
                )
            }
        }
    }
}
