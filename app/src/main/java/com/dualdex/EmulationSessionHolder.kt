package com.dualdex

import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import com.dualdex.adaptive.LastInputSource
import com.dualdex.companion.BattleAutoOpenCoordinator
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.AudioDriver
import com.dualdex.emulator.CoreOwner
import com.dualdex.emulator.EmulationPauseGate
import com.dualdex.emulator.InputManager
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.RomSessionManager
import com.dualdex.romhack.RomHackProfile
import com.dualdex.settings.HoldSpeedState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** How a [MainActivity] instance came to be created, which decides what it must (re)build. */
enum class SessionStart {
    /** First launch: no saved state and no surviving session. */
    FRESH_LAUNCH,

    /** The activity was recreated but its [EmulationSessionHolder] survived with a live core. */
    ACTIVITY_RECREATION,

    /** Saved state exists but the session is new: the process (or the whole session) died. */
    PROCESS_DEATH_RESTORE
}

/**
 * Pure lifecycle decisions for the emulation session, kept free of Android so they are unit-tested
 * on the JVM. The session moves through six transitions:
 *
 * 1. Fresh launch: claim the core, load core and profiles, handle the launch intent, start polling.
 * 2. Activity recreation: the holder, core, and poller stay alive; the new activity only rebinds.
 * 3. Process death: everything is rebuilt and the ROM recorded in saved state is reloaded.
 * 4. Explicit ROM switch: `RomSessionManager` owns it; the session only records the new ROM.
 * 5. In-place resize / display switch / density change: no session transition at all.
 * 6. Termination: [EmulationSessionHolder.onCleared] flushes, stops polling, and frees the core.
 */
object EmulationSessionPolicy {

    /** A surviving session wins over saved state: saved state alone cannot tell 2 and 3 apart. */
    fun classifyStart(hasSavedState: Boolean, sessionInitialized: Boolean): SessionStart = when {
        sessionInitialized -> SessionStart.ACTIVITY_RECREATION
        hasSavedState -> SessionStart.PROCESS_DEATH_RESTORE
        else -> SessionStart.FRESH_LAUNCH
    }

    /**
     * What `MainActivity.onCreate` must do for [start]. Activity-bound work (closures, views,
     * listeners, audio) is rebuilt on every start and is deliberately not listed here.
     */
    data class StartPlan(
        /** Claim the process-wide core, load the core library and profiles. */
        val initializeCore: Boolean,
        /** Act on the launch intent (a frontend ROM hand-off). */
        val handleLaunchIntent: Boolean,
        /** Reload the ROM recorded in saved instance state. */
        val restoreSavedRom: Boolean
    )

    fun startPlan(start: SessionStart): StartPlan = when (start) {
        SessionStart.FRESH_LAUNCH ->
            StartPlan(initializeCore = true, handleLaunchIntent = true, restoreSavedRom = false)
        SessionStart.ACTIVITY_RECREATION ->
            StartPlan(initializeCore = false, handleLaunchIntent = false, restoreSavedRom = false)
        SessionStart.PROCESS_DEATH_RESTORE ->
            StartPlan(initializeCore = true, handleLaunchIntent = false, restoreSavedRom = true)
    }

    /**
     * Whether `MainActivity.onDestroy` should flush the battery save itself. Only a recreation
     * needs it (a precaution, the session lives on); on a permanent destroy the holder's
     * [terminate] has already flushed and torn the core down.
     */
    fun shouldFlushOnActivityDestroy(
        isChangingConfigurations: Boolean,
        isCoreOwner: Boolean,
        hasValidRom: Boolean
    ): Boolean = isChangingConfigurations && isCoreOwner && hasValidRom

    /**
     * Ends the session. Every core-touching step is skipped unless [token] still owns the core,
     * so a stale session can never flush from or clean up a core a newer one is using. Returns
     * whether this session was the owner.
     */
    fun terminate(
        coreOwner: CoreOwner,
        token: Any,
        hasValidRom: Boolean,
        flushBatterySave: () -> Unit,
        stopPolling: () -> Unit,
        cleanupCore: () -> Unit
    ): Boolean {
        val owner = coreOwner.isOwner(token)
        if (owner && hasValidRom) flushBatterySave()
        stopPolling()
        coreOwner.release(token)
        if (owner) cleanupCore()
        return owner
    }
}

/** Which density-baked or theme-baked chrome an in-place configuration change invalidated. */
data class ConfigChangeDelta(val densityChanged: Boolean, val nightModeChanged: Boolean) {
    val requiresChromeRebuild: Boolean get() = densityChanged || nightModeChanged

    companion object {
        /** Night-mode bits only; other `uiMode` bits (dock, car, ...) never trigger a rebuild. */
        fun nightBits(uiMode: Int): Int = uiMode and Configuration.UI_MODE_NIGHT_MASK

        fun detect(oldDensityDpi: Int, newDensityDpi: Int, oldUiMode: Int, newUiMode: Int): ConfigChangeDelta =
            ConfigChangeDelta(
                densityChanged = oldDensityDpi != newDensityDpi,
                nightModeChanged = nightBits(oldUiMode) != nightBits(newUiMode)
            )
    }
}

/** A ROM worth reloading after process death: the running one, or the one still loading. */
data class PersistedRomTarget(val pathOrUri: String, val title: String?, val isDurable: Boolean)

/**
 * Everything about the running game that must outlive a [MainActivity] instance. AndroidX keeps
 * this alive across activity recreation and calls [onCleared] only when the activity is destroyed
 * for good, which is the one place the core is torn down.
 *
 * Nothing stored here may capture an Activity: the activity clears its closures in `onDestroy`
 * and rebinds them in `onCreate`.
 */
class EmulationSessionHolder : ViewModel() {

    val companionViewModel: CompanionViewModel = CompanionViewModel()
    val inputManager: InputManager = InputManager()
    var lastInputSource = LastInputSource.NONE

    /** Battle auto-open and peek-pulse state; must not replay across recreation or resize. */
    val battleAutoOpenCoordinator = BattleAutoOpenCoordinator()
    val holdSpeedState: HoldSpeedState = HoldSpeedState()

    /**
     * The session's only audio output. Retained so a recreated activity restarts this driver
     * instead of opening a second, competing AudioTrack and audio thread.
     */
    val audioDriver: AudioDriver = AudioDriver(32768)

    /**
     * Retained so ROM switches stay serialized by one [RomSessionManager] mutex across activity
     * recreation. Built once from application-scoped dependencies only (see [romSessionManager]).
     */
    private var romSessions: RomSessionManager? = null

    /** Returns the session's manager, building it with [create] the first time. Main thread only. */
    fun romSessionManager(create: () -> RomSessionManager): RomSessionManager =
        romSessions ?: create().also { romSessions = it }

    /** Identity used with [CoreOwner]; stable across recreation, unlike the activity. */
    val coreOwnerToken: Any = Any()

    var isCoreLoaded: Boolean = false
    @Volatile var coreLoadFailureMessage: String? = null
    var loadedProfiles: List<RomHackProfile> = emptyList()
    var launchedFromFrontend: Boolean = false
    var lastRomPathOrUri: String? = null
    var lastRomTitle: String? = null
    /** Whether the last ROM's URI grant is durable, i.e. may be recorded as the Continue target. */
    var lastRomIsDurable: Boolean = true
    var hasHandledInitialLaunchIntent: Boolean = false
    var isNuzlockeAttached: Boolean = false
    /** Startup import of restored saves. A ROM load waits for it, so a blank save never becomes a conflict. */
    var startupRestoreImport: Job? = null
    /** The library game whose cover the user is picking; survives recreation and process death. */
    var pendingCoverSha: String? = null

    /** The ROM a still-running `handleSelectedRom` is loading, so saved state can name it. */
    var pendingRomPathOrUri: String? = null
        private set
    var pendingRomTitle: String? = null
        private set
    private var pendingRomIsDurable: Boolean = true
    private var pendingRomTicket = 0L

    /** Records an in-flight ROM load. Returns the ticket that [finishRomLoad] must present. */
    fun beginRomLoad(pathOrUri: String, title: String?, isDurable: Boolean): Long {
        pendingRomPathOrUri = pathOrUri
        pendingRomTitle = title
        pendingRomIsDurable = isDurable
        return ++pendingRomTicket
    }

    /**
     * Ends the load for [ticket]; on success it becomes the last ROM. A load superseded by a newer
     * [beginRomLoad] still records its success but never clears the newer pending target.
     */
    fun finishRomLoad(ticket: Long, success: Boolean, pathOrUri: String, title: String?, isDurable: Boolean) {
        if (success) {
            lastRomPathOrUri = pathOrUri
            lastRomTitle = title
            lastRomIsDurable = isDurable
        }
        if (ticket == pendingRomTicket) {
            pendingRomPathOrUri = null
            pendingRomTitle = null
            pendingRomIsDurable = true
        }
    }

    /**
     * What `onSaveInstanceState` should record: an in-flight load wins (it is what the user asked
     * for last), else the last ROM only while it is actually running.
     */
    fun romToPersist(hasRunningRom: Boolean): PersistedRomTarget? {
        pendingRomPathOrUri?.let { return PersistedRomTarget(it, pendingRomTitle, pendingRomIsDurable) }
        val last = lastRomPathOrUri ?: return null
        return if (hasRunningRom) PersistedRomTarget(last, lastRomTitle, lastRomIsDurable) else null
    }

    /** True once a first `onCreate` got far enough that a later one is a recreation. */
    val isInitialized: Boolean get() = isCoreLoaded || hasHandledInitialLaunchIntent

    /**
     * Flushes a ROM's battery save at termination. Must be application-scoped (it runs after the
     * activity is gone), so it is given the process-wide save manager and never an Activity.
     */
    @Volatile var flushBatterySave: ((RomIdentity) -> Unit)? = null

    /** Owns session work that may outlive an activity (ROM switches); cancelled in [onCleared]. */
    val sessionScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** True once [onCleared] ran; in-flight session work must then stop touching core and UI. */
    @Volatile var isCleared: Boolean = false
        private set

    /**
     * Activity-bound UI hooks for session work that finishes after a recreation. Bound in
     * `MainActivity.onCreate`, cleared in `onDestroy` and [onCleared]. Main thread only.
     */
    var onRefreshHomeScreen: (() -> Unit)? = null
    var onScanLibrary: (() -> Unit)? = null

    /** Names the game in the core; bound to the process-wide save manager, never to an Activity. */
    @Volatile internal var loadedGameGeneration: () -> Long? = { null }

    /**
     * Pause state of the frame loop. Retained, so an activity recreated while a ROM switch or a
     * Close Game holds a pause cannot start the loop before that pause is given back.
     */
    internal val pauseGate = EmulationPauseGate { loadedGameGeneration() }

    /**
     * Hooks into the live activity's frame loop, bound and cleared like the UI hooks above.
     * [onStopLoop] may run on any thread; the other two run on the main thread only.
     */
    @Volatile internal var onStopLoop: (() -> Unit)? = null
    internal var onReleaseInputs: (() -> Unit)? = null
    internal var onRestartLoop: (() -> Unit)? = null

    /** Runs work on the main thread, at once if already there. Replaced by JVM tests. */
    internal var postToMain: (() -> Unit) -> Unit = { work ->
        val main = Looper.getMainLooper()
        if (Looper.myLooper() == main) work() else Handler(main).post(work)
    }

    init {
        // Bound for the whole session, not per activity: a pause taken or given back while no
        // activity is bound must still count, and a resume queued by a destroyed activity must
        // restart the loop of the live one.
        companionViewModel.pauseEmulation = {
            val ticket = pauseGate.pause { onStopLoop?.invoke() }
            postToMain { onReleaseInputs?.invoke() }
            ticket
        }
        companionViewModel.resumeEmulation = { ticket ->
            pauseGate.resume(ticket, post = { postToMain(it) }) { onRestartLoop?.invoke() }
        }
    }

    override fun onCleared() {
        isCleared = true
        sessionScope.cancel()
        onRefreshHomeScreen = null
        onScanLibrary = null
        // AndroidX clears the holder before the activity's own onDestroy body runs, so this is
        // still bound to the live surface: stop the stepping loop before the core goes away.
        companionViewModel.pauseEmulation()
        pauseGate.close()
        onStopLoop = null
        onReleaseInputs = null
        onRestartLoop = null
        // Stop draining audio before the core that feeds it can be freed below, and for good:
        // a switch still in flight must never reopen a track on the dead session.
        audioDriver.shutdown()
        val identity = companionViewModel.activeRomIdentity.value?.takeIf { it.isValid }
        val flush = flushBatterySave
        EmulationSessionPolicy.terminate(
            coreOwner = CoreOwner.process,
            token = coreOwnerToken,
            hasValidRom = identity != null && flush != null,
            flushBatterySave = { if (identity != null) flush?.invoke(identity) },
            stopPolling = { companionViewModel.stopPolling() },
            cleanupCore = { LibretroCoreCoordinator.defaultInstance.cleanup() }
        )
        flushBatterySave = null
        // Stops polling, cancels the view model's coroutines, and drops its emulation callbacks.
        companionViewModel.close()
        romSessions = null
        inputManager.onShortcut = null
        inputManager.onTriggerHold = null
        inputManager.onChord = null
        isCoreLoaded = false
    }
}
