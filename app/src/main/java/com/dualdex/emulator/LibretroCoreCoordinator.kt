package com.dualdex.emulator

import android.os.SystemClock
import android.util.Log
import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.pokemon.Gen1BattleSnapshot
import com.dualdex.pokemon.Gen1GameVariant
import com.dualdex.pokemon.Gen1PartySnapshot
import com.dualdex.pokemon.Gen2BattleSnapshot
import com.dualdex.pokemon.Gen2GameVariant
import com.dualdex.pokemon.Gen2PartySnapshot
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PcBoxAvailability
import com.dualdex.pokemon.PcBoxSnapshot
import com.dualdex.pokemon.PlayerLocation
import com.dualdex.pokemon.PokedexSnapshot
import com.dualdex.pokemon.PokemonBridge
import com.dualdex.pokemon.nds.NdsBattleSnapshot
import com.dualdex.pokemon.nds.NdsBoxSnapshot
import com.dualdex.pokemon.nds.NdsGen4Progress
import com.dualdex.pokemon.nds.NdsGen4Variant
import com.dualdex.pokemon.nds.NdsGen5Progress
import com.dualdex.pokemon.nds.NdsGen5Variant
import com.dualdex.pokemon.nds.NdsPartySnapshot
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.retroachievements.RaCoreSession
import com.dualdex.retroachievements.RaHardcorePolicy
import com.dualdex.retroachievements.RaRom
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

enum class LoadedRomStatus { UNLOADED, UNBOUND, BOUND }

/** Immutable, lock-consistent statement about the image currently owned by the core. */
data class LoadedRomSnapshot(
    val status: LoadedRomStatus,
    val sha256: String?,
    val coreGeneration: Long
)

/**
 * Single-owner execution and synchronization coordinator for the native Libretro core.
 *
 * Two layers:
 *
 * - [lock] (fair, reentrant) is the *transaction* boundary. It orders the high-frequency emulation
 *   loop ([stepFrame]) against mutating operations (save, load, flush, import, unload, switch ROM,
 *   reset, cheat changes) and protected memory readers invoked from background coroutines or
 *   lifecycle callbacks, prevents starvation, and makes composite transactions
 *   ([executeExclusive], e.g. ROM switch, SRAM backup and commit) atomic with respect to the core.
 * - Every libretro call itself (bridge or JNI: retro_run, core/ROM load and unload, serialize and
 *   unserialize, SRAM, reset, cheats, live memory reads) runs on one dedicated daemon owner thread
 *   through a FIFO command queue ([EmulatorThreadExecutor]). The core and the callbacks it fires
 *   are therefore only ever entered from that thread, never from whichever caller won the lock.
 *
 * A caller first acquires [lock] within its timeout. If that fails, nothing is queued, nothing runs
 * and [LockTimeoutException] is thrown. Once it holds the lock, it hands each libretro call to the
 * owner thread and waits for the outcome, which is returned or rethrown on the caller. Transaction
 * blocks run on the calling thread, so lock-holder identity, reentrancy and
 * `lock.isHeldByCurrentThread` checks are unchanged. Nested coordinator calls inside a block reuse
 * the held lock, and coordinator calls made *from* the owner thread (inside a libretro call) run
 * inline, so neither can deadlock on the queue.
 *
 * Scope of the lock: it serializes access to *core state*, i.e. anything that runs inside or
 * reads the emulated machine's memory. That is [stepFrame] plus every core mutation and every
 * protected memory reader below.
 *
 * It deliberately does NOT serialize the high-frequency framebuffer and audio-ring snapshots
 * ([getVideoFrame], [getAudioSamples], [clearAudio]). Those buffers are owned natively and
 * protected by g_video_mutex / g_audio_mutex, and they hold no core state. Serializing them
 * through the core lock made the render thread lose frames whenever the core was busy; see
 * [getVideoFrame]. They never wait for the lock or the owner thread.
 */
open class LibretroCoreCoordinator(
    var bridge: LibretroCoreBridge? = null,
    val lock: ReentrantLock = ReentrantLock(true),
    val rewindBuffer: RewindBuffer = RewindBuffer()
) {
    /** Owner thread for every libretro call this coordinator makes; see the class KDoc. */
    internal var coreThread = EmulatorThreadExecutor("DualDexEmuCore")
        private set

    internal constructor(
        bridge: LibretroCoreBridge? = null,
        coreIdleTimeoutMs: Long,
        lock: ReentrantLock = ReentrantLock(true),
        rewindBuffer: RewindBuffer = RewindBuffer()
    ) : this(bridge, lock, rewindBuffer) {
        coreThread = EmulatorThreadExecutor("DualDexEmuCore", coreIdleTimeoutMs)
    }

    /**
     * True when the current thread may touch the core: it holds [lock], or it is the owner thread
     * running a libretro call handed over by the lock holder.
     */
    private fun ownsCore(): Boolean = lock.isHeldByCurrentThread || coreThread.isCurrentThread

    /** Runs one libretro call on the owner thread on behalf of the current core owner. */
    private fun <T> onCoreThread(call: () -> T): T {
        check(ownsCore()) { "libretro call outside a core transaction" }
        return coreThread.execute(call)
    }

    /**
     * Runs [block] on the dedicated emulator owner thread for the caller's held core transaction.
     * Callers must already hold [lock] (or already be executing on the owner thread).
     */
    internal fun <T> executeOnCoreThread(block: () -> T): T = onCoreThread(block)

    private val pacingLock = Any()
    private val nextPacingToken = AtomicLong(0L)
    @Volatile private var activePacingToken: Long = 0L

    /**
     * Claims shared pacing ownership on this coordinator, superseding any earlier pacing session
     * across views/controllers sharing this coordinator.
     */
    internal fun beginPacingSession(): Long = synchronized(pacingLock) {
        val token = nextPacingToken.incrementAndGet()
        activePacingToken = token
        emulationRunning = true
        token
    }

    /**
     * Releases shared pacing ownership only if [token] is still the current active pacing session.
     * Returns true if this call cleared [emulationRunning].
     */
    internal fun endPacingSession(token: Long): Boolean = synchronized(pacingLock) {
        if (token != 0L && activePacingToken == token) {
            activePacingToken = 0L
            emulationRunning = false
            true
        } else {
            false
        }
    }

    internal fun isPacingSessionActive(token: Long): Boolean =
        token != 0L && activePacingToken == token

    /** Test hook executed on the owner thread during [cleanup] when running with a fake [bridge]. */
    internal var onCleanupHookForTest: (() -> Unit)? = null

    companion object {
        private const val TAG = "LibretroCoordinator"

        /** mGBA's palette option for original Game Boy games, and the value it defaults to. */
        private const val OPTION_GB_PALETTE = "mgba_gb_colors"
        private const val DEFAULT_GB_PALETTE = "Grayscale"

        private val POKEDEX_LAYOUT_SHA256_BY_GAME_ID: Map<Int, Set<String>> = mapOf(
            // vanilla_emerald (GAME_EMERALD = 1)
            1 to setOf("a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af"),
            // vanilla_firered Rev 0 & Rev 1 (GAME_FIRERED = 2)
            2 to setOf(
                "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac",
                "729041b940afe031302d630fdbe57c0c145f3f7b6d9b8eca5e98678d0ca4d059"
            )
        )

        /** True only when live Pokédex memory offsets are verified for this exact `(gameId, sha256)`. */
        fun isPokedexLayoutVerified(gameId: Int, romSha256: String?): Boolean {
            val normalized = romSha256?.takeIf { it.isNotBlank() }?.lowercase() ?: return false
            return POKEDEX_LAYOUT_SHA256_BY_GAME_ID[gameId]?.contains(normalized) == true
        }

        /** True only when live Bag / Trainer Card memory offsets are verified for this exact `(gameId, sha256)`. */
        fun isBagTrainerLayoutVerified(gameId: Int, romSha256: String?): Boolean =
            isPokedexLayoutVerified(gameId, romSha256)

        @JvmStatic
        val defaultInstance = LibretroCoreCoordinator()
    }

    // Only RomSessionManager binds a successfully loaded image, inside its switch transaction.
    private var cheatRomSha256: String? = null
    private var cheatRomSystem = SystemId.GBA

    /** A direct load is playable but remains unbound until RomSessionManager authorizes it. */
    private var romUnloaded = true
    private var loadedRomSha256: String? = null

    /** System of the loaded ROM; null when nothing is loaded or a direct load could not tell. */
    @Volatile var activeSystem: SystemId? = null
        private set

    /**
     * mGBA palette preset name (e.g. "Grayscale") for original Game Boy games, applied by the next
     * GB load. Null restores the core default. GBC games always use their own colors.
     */
    @Volatile var dmgPalettePreset: String? = null

    /** What the loaded system presents, known before its first frame; null when no ROM is loaded. */
    val systemVideoGeometry: CoreVideoGeometry?
        get() = activeSystem?.let(SystemDescriptor::forSystem)?.let(CoreVideoGeometry::forSystem)

    /** How the two NDS screens are arranged, shared by every surface that draws this core. */
    internal val ndsDisplay = NdsDisplayController()

    /** Whether the player closed the NDS lid. The host opens it for every game and console reset, Hardcore's included. */
    @Volatile internal var ndsLidClosed: Boolean = false
        private set

    /** Path of the core library in the host; null when none is loaded or the last load failed. */
    @Volatile internal var loadedCorePath: String? = null
        private set

    /**
     * Digest the rewind ring may bind to: the loaded ROM's, or null for a system that does not
     * support rewind. A null binding stores nothing, so NDS states (tens of MiB) are never captured.
     */
    private fun rewindSessionSha(): String? = loadedRomSha256?.takeIf {
        activeSystem?.let(SystemDescriptor::forSystem)?.rewindSupportedByDefault != false
    }

    /**
     * Display aspect for a [fbWidth] x [fbHeight] frame: the system's own when the frame is its
     * native size, else square pixels. The size check keeps the previous game's last frame, still
     * published just after a switch, from being stretched to the new system's aspect.
     */
    fun displayAspectFor(fbWidth: Int, fbHeight: Int): Float {
        val descriptor = activeSystem?.let(SystemDescriptor::forSystem) ?: return CoreVideoGeometry.SQUARE_PIXELS
        return if (descriptor.nativeWidth == fbWidth && descriptor.nativeHeight == fbHeight) {
            descriptor.defaultAspectRatio
        } else {
            CoreVideoGeometry.SQUARE_PIXELS
        }
    }

    @Volatile private var raHardcoreArmed = false
    /** Written under the core lock before [raHardcoreChanges] and [raRom] announce the change. */
    @Volatile internal var raSession = RaCoreSession()
        private set
    private val _raRom = MutableStateFlow<RaRom?>(null)
    internal val raRom = _raRom.asStateFlow()
    private val _raHardcore = MutableStateFlow(RaHardcorePolicy())
    val raHardcoreChanges = _raHardcore.asStateFlow()
    val raHardcorePolicy: RaHardcorePolicy get() = raSession.policy

    /** Arm the next ROM before its atomic load, battery restore, and optional state restore. */
    internal fun armRaHardcore(armed: Boolean) {
        raHardcoreArmed = armed
    }

    private fun isPolicyProtected(policy: RaHardcorePolicy): Boolean =
        !policy.mayLoadSaveState || !policy.mayUseCheats

    internal open fun syncRaHardcoreProtectedNative(protectedSession: Boolean) {
        if (bridge == null) {
            onCoreThread { setRaHardcoreProtectedNative(protectedSession) }
        }
    }

    internal open fun setRaHardcoreProtectedNative(protectedSession: Boolean) {
        try {
            LibretroHost.nativeSetRaHardcoreProtected(protectedSession)
        } catch (_: UnsatisfiedLinkError) {}
    }

    internal open fun raHardcoreNative(active: Boolean) {
        try {
            LibretroHost.nativeRaHardcore(active)
        } catch (_: UnsatisfiedLinkError) {}
    }

    /** Weak, so a save manager is not kept alive by the process-wide [defaultInstance]. */
    private val hardcoreActivationListeners =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<Runnable, Boolean>()))

    /**
     * Runs [listener] every time Hardcore becomes active, by toggle or by a ROM load, on the
     * activating thread with [lock] held. It must not wait for another lock. Held weakly: the caller
     * keeps the reference.
     */
    internal fun addHardcoreActivationListener(listener: Runnable) {
        hardcoreActivationListeners.add(listener)
    }

    internal fun removeHardcoreActivationListener(listener: Runnable) {
        hardcoreActivationListeners.remove(listener)
    }

    /** Publish the ROM and policy together before notifying policy observers and activation listeners. */
    private fun publishRaSession(session: RaCoreSession) {
        val activated = session.policy.isHardcoreActive && !raHardcorePolicy.isHardcoreActive
        raSession = session
        _raHardcore.value = session.policy
        if (!activated) return
        val listeners = synchronized(hardcoreActivationListeners) { hardcoreActivationListeners.toList() }
        for (listener in listeners) {
            runCatching { listener.run() }.onFailure { Log.e(TAG, "Hardcore activation listener failed", it) }
        }
    }

    internal fun setRaHardcoreLocked(active: Boolean) {
        check(ownsCore())
        val changed = raHardcorePolicy.isHardcoreActive != active
        val policy = RaHardcorePolicy(active)
        if (changed) {
            publishRaSession(raSession.copy(policy = policy))
            if (active) {
                // Cancel any outstanding injected press and reconcile the native button mask
                // before a reset starts a protected run.
                advanceGeneration()
            }
            rewindBuffer.bindSession(rewindSessionSha(), stateGeneration)
            rewindFrameCounter = 0L
        }
        rewindBuffer.enforceHardcorePolicy(policy)
        if (!policy.mayUseRewind) {
            rewindFrameCounter = 0L
        }
        syncRaHardcoreProtectedNative(isPolicyProtected(policy))
        // Clear live cheats as soon as the session revokes cheat access, under the same core lock.
        if (changed && !raSession.policy.mayUseCheats) cheatReset()
        if (changed && bridge == null) {
            onCoreThread { raHardcoreNative(active) }
        }
        // Turning Hardcore on resets the core, which boots a DS with its lid open. Setting it on both
        // sides keeps them equal even if the native client had no active game and skipped the reset.
        if (changed && active) setLidClosed(false)
    }

    private fun updateRaRom(md5: String? = null) {
        val rom = md5?.takeIf { it.length == 32 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
            ?.let { RaRom(it, stateGeneration, activeSystem ?: SystemId.GBA) }
        val policy = RaHardcorePolicy(raHardcoreArmed && rom != null)
        publishRaSession(RaCoreSession(rom, policy))
        // The load's advanceGeneration() ran before this activation, so input published since then
        // was still judged by the old policy.
        if (policy.isHardcoreActive) ControllerInputRouter.revokeAutomatedMaskAndSync(this)
        rewindBuffer.enforceHardcorePolicy(policy)
        if (!policy.mayUseRewind) {
            rewindFrameCounter = 0L
        }
        syncRaHardcoreProtectedNative(isPolicyProtected(policy))
        _raRom.value = rom
    }

    @Volatile var emulationRunning = false
        internal set
    @Volatile private var _rewindEnabled = false
    private val pendingRewindEnabled = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
    val rewindEnabled: Boolean
        get() = _rewindEnabled
    private var rewindFrameCounter = 0L

    /**
     * Leaf policy lock serializing interactive battle-control permission changes against native
     * automated button writes (strict lock order: core.lock -> interactivePolicyLock ->
     * ControllerInputRouter.lock). Never acquires core.lock or observationSessionLock.
     */
    private val interactivePolicyLock = Any()
    @Volatile private var _interactiveBattleControlsAllowed = true
    val interactiveBattleControlsAllowed: Boolean
        get() = _interactiveBattleControlsAllowed

    fun setInteractiveBattleControlsAllowed(allowed: Boolean) {
        synchronized(interactivePolicyLock) {
            _interactiveBattleControlsAllowed = allowed
            if (!allowed) {
                ControllerInputRouter.revokeAutomatedMaskAndSync(this)
            }
        }
    }

    init {
        rewindBuffer.setEnabled(_rewindEnabled)
        rewindBuffer.enforceHardcorePolicy(raHardcorePolicy)
    }

    private fun applyRewindEnabledLocked(enabled: Boolean) {
        check(ownsCore())
        _rewindEnabled = enabled
        if (!enabled) {
            rewindFrameCounter = 0L
        }
        rewindBuffer.setEnabled(enabled)
        if (enabled) {
            rewindBuffer.bindSession(rewindSessionSha(), stateGeneration)
        } else {
            rewindBuffer.clear()
        }
    }

    private fun reconcilePendingRewindEnabledLocked() {
        val pending = pendingRewindEnabled.getAndSet(null) ?: return
        applyRewindEnabledLocked(pending)
    }

    fun setRewindEnabled(enabled: Boolean) {
        pendingRewindEnabled.set(enabled)
        executeExclusive {
            reconcilePendingRewindEnabledLocked()
        }
    }

    fun rewindStats(): RewindStats = rewindBuffer.peekStats()
    private val _frameCompletions = MutableStateFlow(0L)
    val frameCompletions = _frameCompletions.asStateFlow()
    val completedFrames: Long get() = frameCompletions.value

    /** Invalidates in-flight input before replacing core state, even when the mutation fails. */
    @Volatile var stateGeneration = 0L
        private set
    private val _stateGenerationFlow = MutableStateFlow(0L)
    val stateGenerationFlow: StateFlow<Long> = _stateGenerationFlow

    /**
     * Advances ONLY when the bound ROM image itself changes (`loadCore`, `loadRom`, `unloadRom`,
     * `cleanup`), NOT on same-ROM state transitions (`resetCore`, `loadState`, `loadSaveRam`).
     */
    @Volatile internal var romBindingGeneration = 0L
        private set

    internal fun bindCheatRom(identity: RomIdentity, system: SystemId = SystemId.GBA) {
        check(ownsCore())
        cheatRomSystem = system
        cheatRomSha256 = identity.sha256.takeIf { identity.isValid }?.lowercase()
    }

    private fun advanceGeneration() {
        stateGeneration++
        _stateGenerationFlow.value = stateGeneration
        ControllerInputRouter.revokeAutomatedMaskAndSync(this)
    }

    /** Must be called under [lock]; arbitrary display/profile code cannot assert provenance. */
    internal fun loadedRomSnapshotLocked(): LoadedRomSnapshot {
        check(ownsCore())
        val hash = loadedRomSha256
        return LoadedRomSnapshot(
            status = when {
                romUnloaded -> LoadedRomStatus.UNLOADED
                hash != null -> LoadedRomStatus.BOUND
                else -> LoadedRomStatus.UNBOUND
            },
            sha256 = hash,
            coreGeneration = stateGeneration
        )
    }

    /** Inspects the current core-owned image under the same lock as frame execution/mutations. */
    fun loadedRomSnapshot(): LoadedRomSnapshot = executeExclusive { loadedRomSnapshotLocked() }

    internal fun isCheatRom(identity: RomIdentity): Boolean {
        check(ownsCore())
        return identity.isValid && cheatRomSha256 == identity.sha256.lowercase()
    }

    /** System of the bound cheat ROM, or null when [identity] is not it. */
    internal fun cheatSystem(identity: RomIdentity): SystemId? = cheatRomSystem.takeIf { isCheatRom(identity) }

    val isExclusiveLocked: Boolean
        get() = lock.isLocked

    class LockTimeoutException(message: String) : IllegalStateException(message)

    /**
     * Executes an exclusive operation with respect to the Libretro core.
     * While held, frame execution (nativeStepFrame) and other operations yield.
     * Supports reentrant execution on the same thread without self-deadlock.
     *
     * [block] runs on the calling thread while it holds [lock]; the libretro calls it makes through
     * this coordinator run on the owner thread. If [lock] cannot be acquired within [timeoutMs],
     * [block] never runs and [LockTimeoutException] is thrown.
     */
    private fun tryAcquireLock(timeoutMs: Long): Boolean {
        if (lock.isHeldByCurrentThread) {
            lock.lock()
            return true
        }
        if (timeoutMs <= 0) return lock.tryLock()
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var interrupted = Thread.interrupted()
        try {
            while (true) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) return false
                try {
                    return lock.tryLock(remainingNs, TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    open fun <T> executeExclusive(timeoutMs: Long = 5000L, block: () -> T): T {
        // Called from inside a libretro call: the owner thread already acts for the lock holder,
        // which is blocked waiting for it, so waiting for the lock here would self-deadlock.
        if (coreThread.isCurrentThread) return block()
        // Nested reader holds overlap their enclosing poll; measure the outer transaction once.
        val diag = FastForwardDiagnostics.enabled && !lock.isHeldByCurrentThread
        val waitStart = if (diag) SystemClock.elapsedRealtimeNanos() else 0L
        val acquired = tryAcquireLock(timeoutMs)
        if (!acquired) {
            if (diag) FastForwardDiagnostics.onCompanionTimeout()
            val msg = "Timed out after ${timeoutMs}ms waiting for Libretro core exclusive lock"
            Log.e(TAG, msg)
            throw LockTimeoutException(msg)
        }
        val acquiredNs = if (diag) SystemClock.elapsedRealtimeNanos() else 0L
        try {
            return block()
        } finally {
            if (diag) {
                FastForwardDiagnostics.onCompanionRead(
                    waitNs = acquiredNs - waitStart,
                    holdNs = SystemClock.elapsedRealtimeNanos() - acquiredNs
                )
            }
            lock.unlock()
        }
    }

    /**
     * Advances the emulation core by one frame.
     * Called by EmulatorSurfaceView at display refresh rate (~60fps).
     * Yields cleanly if an exclusive operation (save/load/switch) holds the core lock.
     *
     * The calling thread (DualDexEmuLoop) only paces frames and takes the fair [lock] in turn with
     * queued control commands; retro_run itself executes on the owner thread.
     */
    fun stepFrame(): Boolean = stepFrameInternal(pacingToken = null)

    /**
     * Advances one frame only if [token] is still the coordinator's active pacing session,
     * checking session validity before lock acquisition, after acquiring the core lock, and again
     * at frame admission on the emulator owner thread.
     */
    internal fun stepFrameForSession(token: Long): Boolean {
        if (!isPacingSessionActive(token)) return false
        return stepFrameInternal(pacingToken = token)
    }

    private fun stepFrameInternal(pacingToken: Long?): Boolean {
        if (coreThread.isCurrentThread) return stepFrameOwned(pacingToken)
        val diag = FastForwardDiagnostics.enabled
        val waitStart = if (diag) SystemClock.elapsedRealtimeNanos() else 0L
        try {
            lock.lockInterruptibly()
        } catch (_: InterruptedException) {
            return false
        }
        val acquiredNs = if (diag) SystemClock.elapsedRealtimeNanos() else 0L
        try {
            if (pacingToken != null && !isPacingSessionActive(pacingToken)) return false
            return stepFrameOwned(pacingToken)
        } finally {
            if (diag) {
                FastForwardDiagnostics.noteStepLock(
                    waitNs = acquiredNs - waitStart,
                    holdNs = SystemClock.elapsedRealtimeNanos() - acquiredNs
                )
            }
            lock.unlock()
        }
    }

    private fun stepFrameOwned(pacingToken: Long? = null): Boolean {
        if (romUnloaded) return false
        if (pacingToken != null && !isPacingSessionActive(pacingToken)) return false
        val stepped = onCoreThread {
            if (pacingToken != null && !isPacingSessionActive(pacingToken)) {
                return@onCoreThread false
            }
            val coreBridge = bridge
            val didStep = if (coreBridge != null) {
                coreBridge.stepFrame()
            } else {
                LibretroHost.nativeStepFrame()
                true
            }
            if (didStep) {
                captureRewindSnapshotOnCoreThreadIfDue()
            }
            didStep
        }
        // Published by the core owner (the lock holder), as before, so frame waiters resume on
        // the same thread and under the same lock as they did when retro_run ran inline.
        if (stepped) _frameCompletions.value++
        return stepped
    }

    private fun captureRewindSnapshotOnCoreThreadIfDue() {
        reconcilePendingRewindEnabledLocked()
        if (!_rewindEnabled || !raHardcorePolicy.mayUseRewind || romUnloaded) return
        val sha = rewindSessionSha() ?: return
        val gen = stateGeneration
        val frameNum = ++rewindFrameCounter
        if (!rewindBuffer.shouldCaptureFrame(frameNum)) return
        val rawBytes = try {
            val coreBridge = bridge
            if (coreBridge != null) {
                coreBridge.serializeStateBytes()
            } else {
                try {
                    LibretroHost.nativeSerializeState()
                } catch (_: UnsatisfiedLinkError) {
                    null
                }
            }
        } catch (_: Throwable) {
            null
        }
        if (rawBytes != null && rawBytes.isNotEmpty()) {
            rewindBuffer.enforceHardcorePolicy(raHardcorePolicy)
            rewindBuffer.pushState(rawBytes, sha, gen)
        }
    }

    /**
     * Restores the most recent buffered rewind snapshot strictly on the emulator owner thread.
     * Preserves earlier snapshots for consecutive rewind steps while advancing [stateGeneration]
     * so in-flight battle macros and stale companion observations cancel immediately.
     */
    fun rewindStep(): Boolean = executeExclusive {
        reconcilePendingRewindEnabledLocked()
        if (!_rewindEnabled || !raHardcorePolicy.mayUseRewind || romUnloaded) {
            return@executeExclusive false
        }
        val sha = rewindSessionSha() ?: return@executeExclusive false
        rewindBuffer.enforceHardcorePolicy(raHardcorePolicy)
        if (!raHardcorePolicy.mayUseRewind) {
            return@executeExclusive false
        }
        val oldGen = stateGeneration
        val snapshot = rewindBuffer.popState(sha, oldGen) ?: return@executeExclusive false
        advanceGeneration()
        val newGen = stateGeneration
        var transferSucceeded = false
        try {
            val restored = onCoreThread {
                val coreBridge = bridge
                val ok = if (coreBridge != null) {
                    coreBridge.unserializeStateBytes(snapshot)
                } else {
                    try {
                        LibretroHost.nativeUnserializeState(snapshot)
                    } catch (_: UnsatisfiedLinkError) {
                        false
                    }
                }
                if (ok && coreBridge == null) {
                    try {
                        LibretroHost.nativeClearAudio()
                    } catch (_: UnsatisfiedLinkError) {}
                }
                ok
            }
            if (restored) {
                transferSucceeded = rewindBuffer.advanceGenerationForRewind(sha, oldGen, newGen)
            }
            restored
        } finally {
            rewindFrameCounter = 0L
            if (!transferSucceeded) {
                rewindBuffer.bindSession(rewindSessionSha(), stateGeneration)
            }
        }
    }

    /** Makes [coreLibPath] the loaded core, keeping it when it already is. Any running game is dropped otherwise. */
    fun ensureCore(coreLibPath: String): Boolean = executeExclusive {
        loadedCorePath == coreLibPath || loadCore(coreLibPath)
    }

    fun loadCore(coreLibPath: String): Boolean = executeExclusive {
        romBindingGeneration++
        ndsLidClosed = false
        loadedCorePath = null
        cheatRomSha256 = null
        loadedRomSha256 = null
        romUnloaded = true
        activeSystem = null
        rewindFrameCounter = 0L
        updateRaRom()
        advanceGeneration()
        rewindBuffer.bindSession(null, stateGeneration)
        val wasPinned = coreThread.isPinned
        coreThread.setPinned(true)
        var loaded = false
        try {
            loaded = onCoreThread {
                bridge?.loadCore(coreLibPath) ?: try {
                    LibretroHost.nativeLoadCore(coreLibPath)
                } catch (_: UnsatisfiedLinkError) {
                    true
                }
            }
            loadedCorePath = coreLibPath.takeIf { loaded }
            return@executeExclusive loaded
        } finally {
            if (!loaded && !wasPinned) {
                coreThread.setPinned(false)
            }
        }
    }

    fun loadRom(romPath: String): Boolean = executeExclusive {
        loadRomLocked(romPath, SystemDescriptor.fromFilename(romPath)?.id, null, null)
    }

    /** Loads [gamePath] through the streaming path; the image is never read into the JVM heap. */
    fun loadGamePath(gamePath: String, system: SystemId): Boolean = executeExclusive {
        loadRomLocked(gamePath, system, null, null)
    }

    /**
     * The session manager calls this only after hashing the exact cached file passed below.
     * [raHash] identifies the game to RetroAchievements; blank means it cannot be identified.
     */
    internal fun loadVerifiedRom(
        romPath: String,
        identity: RomIdentity,
        system: SystemId = SystemId.GBA,
        raHash: String = identity.md5
    ): Boolean = executeExclusive {
        require(identity.isValid && identity.sha256.matches(Regex("[0-9a-fA-F]{64}")))
        loadRomLocked(romPath, system, identity.sha256.lowercase(), raHash.lowercase())
    }

    private fun loadRomLocked(
        romPath: String,
        system: SystemId?,
        authorizedSha256: String?,
        md5: String?
    ): Boolean {
        check(ownsCore())
        romBindingGeneration++
        cheatRomSha256 = null
        loadedRomSha256 = null
        romUnloaded = true
        activeSystem = null
        rewindFrameCounter = 0L
        advanceGeneration()
        rewindBuffer.bindSession(null, stateGeneration)
        val ok = onCoreThread {
            if (system == SystemId.GB) {
                setCoreOptionNative(OPTION_GB_PALETTE, dmgPalettePreset ?: DEFAULT_GB_PALETTE)
            }
            val coreBridge = bridge
            if (system == SystemId.NDS) {
                coreBridge?.loadGamePath(romPath, system) ?: try {
                    LibretroHost.nativeLoadGamePath(romPath, system.nativeId)
                } catch (_: UnsatisfiedLinkError) {
                    false
                }
            } else coreBridge?.loadRom(romPath, system) ?: try {
                LibretroHost.nativeLoadRom(romPath, system.nativeId)
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
        romUnloaded = !ok
        ndsLidClosed = false
        activeSystem = system.takeIf { ok }
        if (ok) loadedRomSha256 = authorizedSha256
        updateRaRom(md5.takeIf { ok })
        rewindFrameCounter = 0L
        rewindBuffer.bindSession(rewindSessionSha(), stateGeneration)
        rewindBuffer.enforceHardcorePolicy(raHardcorePolicy)
        return ok
    }

    private fun setCoreOptionNative(key: String, value: String): Boolean =
        bridge?.setCoreOption(key, value) ?: try {
            LibretroHost.nativeSetCoreOption(key, value)
        } catch (_: UnsatisfiedLinkError) {
            false
        }

    /** Overrides a libretro core option; load-time options take effect on the next ROM load. */
    fun setCoreOption(key: String, value: String): Boolean = executeExclusive {
        onCoreThread { setCoreOptionNative(key, value) }
    }

    /** Directories reported to the core. Set before loading the ROM that needs them. */
    fun setDirectories(systemDir: String?, saveDir: String?): Boolean = executeExclusive {
        onCoreThread {
            bridge?.setDirectories(systemDir, saveDir) ?: try {
                LibretroHost.nativeSetDirectories(systemDir, saveDir)
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    fun unloadRom(): Boolean = executeExclusive {
        romBindingGeneration++
        ndsLidClosed = false
        cheatRomSha256 = null
        romUnloaded = true
        activeSystem = null
        loadedRomSha256 = null
        rewindFrameCounter = 0L
        updateRaRom()
        advanceGeneration()
        rewindBuffer.bindSession(null, stateGeneration)
        onCoreThread {
            bridge?.unloadRom() ?: try {
                LibretroHost.nativeUnloadRom()
            } catch (_: UnsatisfiedLinkError) {
                true
            }
        }
    }

    fun getSaveRamSize(): Long = executeExclusive {
        onCoreThread {
            bridge?.getSaveRamSize() ?: try {
                LibretroHost.nativeGetSaveRamSize()
            } catch (_: UnsatisfiedLinkError) {
                0L
            }
        }
    }

    /** RTC block the core appends to the battery save; 0 for a cartridge without a clock. */
    fun getRtcSize(): Long = executeExclusive {
        onCoreThread {
            val coreBridge = bridge
            if (coreBridge != null) {
                coreBridge.getRtcSize()
            } else {
                try {
                    LibretroHost.nativeGetRtcSize()
                } catch (_: UnsatisfiedLinkError) {
                    0L
                }
            }
        }
    }

    /**
     * Whether the core's own memory map or geometry shows a GBA. Unlike [activeSystem], which follows
     * the file name, this is safe to base a destructive decision on; false whenever it is unknown.
     */
    fun isGbaConfirmed(): Boolean = executeExclusive {
        onCoreThread {
            bridge?.isGbaConfirmed() ?: try {
                LibretroHost.nativeIsGbaConfirmed()
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    /** Applies [dmgPalettePreset] to the running game. Waits for the core, so not for the main thread. */
    fun applyDmgPalettePreset(): Boolean = executeExclusive {
        if (activeSystem != null && activeSystem != SystemId.GB) return@executeExclusive false
        val preset = dmgPalettePreset ?: return@executeExclusive false
        onCoreThread { setCoreOptionNative(OPTION_GB_PALETTE, preset) }
    }

    fun getSaveStateSize(): Long = executeExclusive {
        onCoreThread {
            bridge?.getSaveStateSize() ?: try {
                LibretroHost.nativeGetSaveStateSize()
            } catch (_: UnsatisfiedLinkError) {
                0L
            }
        }
    }

    fun saveState(statePath: String): Boolean = executeExclusive {
        onCoreThread {
            bridge?.saveState(statePath) ?: try {
                LibretroHost.nativeSaveState(statePath)
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    fun loadState(statePath: String): Boolean = executeExclusive {
        if (!raHardcorePolicy.mayLoadSaveState) return@executeExclusive false
        advanceGeneration()
        rewindFrameCounter = 0L
        rewindBuffer.bindSession(rewindSessionSha(), stateGeneration)
        onCoreThread {
            bridge?.loadState(statePath) ?: try {
                LibretroHost.nativeLoadState(statePath)
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    fun loadSaveRam(savePath: String): Boolean = executeExclusive {
        advanceGeneration()
        rewindFrameCounter = 0L
        rewindBuffer.bindSession(rewindSessionSha(), stateGeneration)
        onCoreThread {
            bridge?.loadSaveRam(savePath) ?: try {
                LibretroHost.nativeLoadSaveRam(savePath)
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    fun flushSaveRam(savePath: String): Boolean = executeExclusive {
        onCoreThread {
            bridge?.flushSaveRam(savePath) ?: try {
                LibretroHost.nativeFlushSaveRam(savePath)
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        }
    }

    fun resetCore(): Unit = executeExclusive {
        advanceGeneration()
        rewindFrameCounter = 0L
        rewindBuffer.bindSession(rewindSessionSha(), stateGeneration)
        onCoreThread {
            val coreBridge = bridge
            if (coreBridge != null) {
                coreBridge.resetCore()
            } else {
                try {
                    LibretroHost.nativeResetCore()
                } catch (_: UnsatisfiedLinkError) {}
            }
        }
        ndsLidClosed = false
    }

    /**
     * Drops buffered PCM from the native audio ring.
     *
     * Deliberately NOT serialized by the coordinator lock or the owner thread, like
     * [getAudioSamples]: it only resets the ring, which g_audio_mutex protects, and never touches
     * core state. A UI-thread caller (Activity resume) therefore never waits for a busy core.
     */
    fun clearAudio() {
        if (bridge == null) {
            try {
                LibretroHost.nativeClearAudio()
            } catch (_: UnsatisfiedLinkError) {}
        }
    }

    fun cleanup(): Unit = executeExclusive {
        romBindingGeneration++
        ndsLidClosed = false
        cheatRomSha256 = null
        loadedRomSha256 = null
        romUnloaded = true
        activeSystem = null
        rewindFrameCounter = 0L
        updateRaRom()
        advanceGeneration()
        rewindBuffer.bindSession(null, stateGeneration)
        loadedCorePath = null
        if (bridge == null) {
            onCoreThread {
                LibretroHost.nativeCleanup()
            }
        } else {
            onCleanupHookForTest?.let { hook ->
                onCoreThread { hook() }
            }
        }
        // Unpin only after teardown succeeds so a failed cleanup never allows the owner thread
        // to retire while the native core is still initialized.
        coreThread.setPinned(false)
    }

    fun cheatReset(): Unit = executeExclusive {
        onCoreThread {
            val coreBridge = bridge
            if (coreBridge != null) {
                coreBridge.cheatReset()
            } else {
                try {
                    LibretroHost.nativeCheatReset()
                } catch (_: UnsatisfiedLinkError) {}
            }
        }
    }

    fun cheatSet(index: Int, enabled: Boolean, code: String): Unit = executeExclusive {
        // Reject every cheatSet (including enabled=false): packaged mGBA ignores the enabled flag.
        if (!raHardcorePolicy.mayUseCheats) return@executeExclusive
        onCoreThread {
            val coreBridge = bridge
            if (coreBridge != null) {
                coreBridge.cheatSet(index, enabled, code)
            } else {
                try {
                    LibretroHost.nativeCheatSet(index, enabled, code)
                } catch (_: UnsatisfiedLinkError) {}
            }
        }
    }

    /**
     * Copies the latest native framebuffer snapshot into [directBuffer].
     *
     * Deliberately NOT serialized by the coordinator lock. The framebuffer snapshot is owned
     * and protected natively by g_video_mutex: the video refresh callback takes it while
     * writing the buffer, and libretro_host_copy_video_frame() takes it while reading it, so
     * the copy can never observe a torn frame.
     *
     * Routing this through the frame lock was measurably harmful. stepFrame() holds the
     * coordinator for the whole duration of retro_run (2.5-4.3 ms per frame at 2x on an AYN
     * Thor), which is 30-50% of wall-clock time at fast-forward. Because this call is untimed
     * tryLock(), the GL render thread (120 Hz on this device) silently failed 22-33% of its
     * attempts and skipped the texture upload, so the top screen dropped updates exactly while
     * the game was moving and the core was working hardest.
     */
    fun getVideoFrame(directBuffer: ByteBuffer, outMetadata: IntArray): Boolean {
        val diag = FastForwardDiagnostics.enabled
        val start = if (diag) SystemClock.elapsedRealtimeNanos() else 0L
        val ok = LibretroHost.nativeGetVideoFrame(directBuffer, outMetadata)
        if (diag) {
            FastForwardDiagnostics.onVideoRead(
                waitNs = 0L,
                holdNs = SystemClock.elapsedRealtimeNanos() - start,
                hasFrame = ok
            )
        }
        return ok
    }

    /**
     * Drains resampled PCM from the native audio ring.
     *
     * Deliberately NOT serialized by the coordinator lock, for the same reason as
     * [getVideoFrame]: the ring buffer is owned and protected natively by g_audio_mutex, which
     * both the core's audio batch callback and this reader take. The reader only ever touches
     * the ring, never core memory, so overlapping it with retro_run is safe.
     */
    fun getAudioSamples(outBuffer: ShortArray): Int {
        val diag = FastForwardDiagnostics.enabled
        val start = if (diag) SystemClock.elapsedRealtimeNanos() else 0L
        val n = LibretroHost.nativeGetAudioSamples(outBuffer)
        if (diag) {
            FastForwardDiagnostics.onAudioRead(
                waitNs = 0L,
                holdNs = SystemClock.elapsedRealtimeNanos() - start,
                samples = n
            )
        }
        return n
    }

    open fun setInputButtons(buttonMask: Int) {
        LibretroHost.nativeSetInputButtons(buttonMask)
    }

    /**
     * Touch position as `RETRO_DEVICE_POINTER` axes; see [NdsDualScreenLayout.pointerFor].
     *
     * Like [setInputButtons], the three calls below skip the lock and the owner thread: they only
     * publish an atomic input snapshot that the core samples on its next frame.
     */
    open fun setPointer(x: Int, y: Int, pressed: Boolean) =
        publishInput({ it.setPointer(x, y, pressed) }) { LibretroHost.nativeSetPointer(x, y, pressed) }

    /** Blows into the NDS microphone while [active]. */
    open fun setMicActive(active: Boolean) =
        publishInput({ it.setMicActive(active) }) { LibretroHost.nativeSetMicActive(active) }

    /** Closes or opens the NDS lid; most games sleep while it is closed. */
    open fun setLidClosed(closed: Boolean) {
        publishInput({ it.setLidClosed(closed) }) { LibretroHost.nativeSetLidClosed(closed) }
        ndsLidClosed = closed
    }

    private inline fun publishInput(toBridge: (LibretroCoreBridge) -> Unit, toHost: () -> Unit) {
        val coreBridge = bridge
        if (coreBridge != null) {
            toBridge(coreBridge)
        } else {
            try {
                toHost()
            } catch (_: UnsatisfiedLinkError) {}
        }
    }

    /**
     * Fills [out] from NDS main RAM at the absolute [address]. False, leaving [out] unspecified,
     * unless an NDS ROM is loaded and the whole range lies in `0x02000000 until 0x02400000`.
     */
    open fun readNdsMainRam(address: Int, out: ByteArray): Boolean = try {
        executeExclusive(50L) {
            activeSystem == SystemId.NDS && onCoreThread {
                bridge?.readNdsMainRam(address, out) ?: LibretroHost.nativeReadNdsMainRam(address, out)
            }
        }
    } catch (_: LinkageError) {
        false
    } catch (_: Exception) {
        false
    }

    /**
     * Writes an automated battle-console button mask under the core lock.
     * Release (`buttonMask == 0`) is always permitted so buttons never stick; any non-zero press
     * requires matching [expectedGeneration], [RaHardcorePolicy.mayUseInteractiveBattleControls],
     * and any caller-supplied [authorizeWrite] check evaluated under the same core lock.
     */
    internal fun setAuthorizedAutomatedInputLocked(
        buttonMask: Int,
        expectedGeneration: Long,
        authorizeWrite: (() -> Boolean)? = null
    ): Boolean {
        check(ownsCore())
        if (buttonMask == 0) {
            setInputButtons(0)
            return true
        }
        if (!_interactiveBattleControlsAllowed ||
            !raHardcorePolicy.mayUseInteractiveBattleControls ||
            stateGeneration != expectedGeneration ||
            (authorizeWrite != null && !authorizeWrite())) {
            return false
        }
        return synchronized(interactivePolicyLock) {
            if (!_interactiveBattleControlsAllowed ||
                !raHardcorePolicy.mayUseInteractiveBattleControls ||
                stateGeneration != expectedGeneration) {
                return@synchronized false
            }
            ControllerInputRouter.writeExplicitMaskFor(this, buttonMask, markDirty = true)
            true
        }
    }

    /**
     * Writes combined physical + automated button bits under the core lock.
     * Physical input and unconditional release (`automatedMask == 0`) are always preserved;
     * non-zero automated bits are included only when [expectedGeneration] matches
     * [stateGeneration], [interactiveBattleControlsAllowed] is true, and
     * [RaHardcorePolicy.mayUseInteractiveBattleControls] allows automation.
     */
    internal fun setCombinedInputLocked(
        physicalMask: Int,
        automatedMask: Int,
        expectedGeneration: Long?
    ): Boolean {
        check(ownsCore())
        if (automatedMask == 0) {
            setInputButtons(physicalMask)
            return true
        }
        return synchronized(interactivePolicyLock) {
            val allowed = expectedGeneration != null &&
                _interactiveBattleControlsAllowed &&
                raHardcorePolicy.mayUseInteractiveBattleControls &&
                stateGeneration == expectedGeneration
            ControllerInputRouter.writeExplicitMaskFor(
                this,
                if (allowed) physicalMask or automatedMask else physicalMask,
                markDirty = allowed
            )
            allowed
        }
    }

    /**
     * Validates [automatedMask] against [expectedGeneration], [raHardcorePolicy],
     * [interactiveBattleControlsAllowed], and optional [authorizeWrite] under the core lock,
     * then atomically re-checks [interactiveBattleControlsAllowed] under [interactivePolicyLock]
     * and combines it with the live physical mask inside [ControllerInputRouter]'s leaf lock.
     */
    internal fun setRoutedCombinedInputLocked(
        automatedMask: Int,
        expectedGeneration: Long?,
        authorizeWrite: (() -> Boolean)? = null
    ): Boolean {
        check(ownsCore())
        if (automatedMask == 0) {
            ControllerInputRouter.writeLiveMaskFor(this)
            return true
        }
        val preAllowed = expectedGeneration != null &&
            _interactiveBattleControlsAllowed &&
            raHardcorePolicy.mayUseInteractiveBattleControls &&
            stateGeneration == expectedGeneration &&
            (authorizeWrite == null || authorizeWrite())
        return synchronized(interactivePolicyLock) {
            val allowed = preAllowed &&
                _interactiveBattleControlsAllowed &&
                raHardcorePolicy.mayUseInteractiveBattleControls &&
                stateGeneration == expectedGeneration
            ControllerInputRouter.writeLiveMaskFor(this, automatedMask, includeAutomated = allowed)
            allowed
        }
    }

    open fun setAuthorizedAutomatedInput(
        buttonMask: Int,
        expectedGeneration: Long,
        timeoutMs: Long = 17L
    ): Boolean = executeExclusive(timeoutMs) {
        setAuthorizedAutomatedInputLocked(buttonMask, expectedGeneration)
    }

    fun setTargetAudioSampleRate(rate: Int) {
        LibretroHost.nativeSetTargetAudioSampleRate(rate)
    }

    fun getOutputAudioSampleRate(): Int = LibretroHost.nativeGetOutputAudioSampleRate()

    fun getTargetFps(): Double = LibretroHost.nativeGetTargetFps()

    fun getAudioSampleRate(): Double = LibretroHost.nativeGetAudioSampleRate()

    // Protected memory reader access
    open fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? = try {
        executeExclusive(50L) { onCoreThread { LibretroHost.nativeReadPartyFromCore(gameId) } }
    } catch (_: UnsatisfiedLinkError) {
        null
    } catch (_: Exception) {
        null
    }

    /**
     * Live Game Boy reads. Null unless a GB/GBC ROM is loaded and its WRAM currently validates as
     * [variant]'s layout. The caller picks [variant] from the verified ROM identity.
     */
    open fun readGen1Party(variant: Gen1GameVariant): Gen1PartySnapshot? =
        readGameBoy { PokemonBridge.readGen1Party(variant) }

    open fun readGen1Battle(variant: Gen1GameVariant): Gen1BattleSnapshot? =
        readGameBoy { PokemonBridge.readGen1Battle(variant) }

    open fun readGen2Party(variant: Gen2GameVariant): Gen2PartySnapshot? =
        readGameBoy { PokemonBridge.readGen2Party(variant) }

    open fun readGen2Battle(variant: Gen2GameVariant): Gen2BattleSnapshot? =
        readGameBoy { PokemonBridge.readGen2Battle(variant) }

    private fun <T> readGameBoy(read: () -> T?): T? = readForSystem(SystemId.GB, SystemId.GBC, read = read)

    /**
     * Live Nintendo DS reads. Null unless an NDS ROM is loaded and its main RAM currently validates as
     * [variant]'s layout. The caller picks [variant] from the verified ROM identity.
     */
    open fun readNdsGen4Party(variant: NdsGen4Variant): NdsPartySnapshot? =
        readForSystem(SystemId.NDS) { PokemonBridge.readNdsGen4Party(variant) }

    open fun readNdsGen4Box(variant: NdsGen4Variant, boxIndex: Int): NdsBoxSnapshot? =
        readForSystem(SystemId.NDS) { PokemonBridge.readNdsGen4Box(variant, boxIndex) }

    open fun readNdsGen4Progress(variant: NdsGen4Variant): NdsGen4Progress? =
        readForSystem(SystemId.NDS) { PokemonBridge.readNdsGen4Progress(variant) }

    open fun readNdsGen4Battle(variant: NdsGen4Variant): NdsBattleSnapshot? =
        readForSystem(SystemId.NDS) { PokemonBridge.readNdsGen4Battle(variant) }

    open fun readNdsGen5Party(variant: NdsGen5Variant): NdsPartySnapshot? =
        readForSystem(SystemId.NDS) { PokemonBridge.readNdsGen5Party(variant) }

    open fun readNdsGen5Box(variant: NdsGen5Variant, boxIndex: Int): NdsBoxSnapshot? =
        readForSystem(SystemId.NDS) { PokemonBridge.readNdsGen5Box(variant, boxIndex) }

    open fun readNdsGen5Progress(variant: NdsGen5Variant): NdsGen5Progress? =
        readForSystem(SystemId.NDS) { PokemonBridge.readNdsGen5Progress(variant) }

    /** Always null today: no layout describes the Gen 5 battle state. */
    open fun readNdsGen5Battle(variant: NdsGen5Variant): NdsBattleSnapshot? =
        readForSystem(SystemId.NDS) { PokemonBridge.readNdsGen5Battle(variant) }

    private fun <T> readForSystem(vararg systems: SystemId, read: () -> T?): T? = try {
        executeExclusive(50L) {
            if (activeSystem in systems) onCoreThread(read) else null
        }
    } catch (_: LinkageError) {
        null
    } catch (_: Exception) {
        null
    }

    open fun readPcBoxFromCore(gameId: Int, boxIndex: Int): PcBoxSnapshot = try {
        executeExclusive(50L) { onCoreThread { PokemonBridge.readPcBoxFromCore(gameId, boxIndex) } }
    } catch (_: LinkageError) {
        PcBoxSnapshot.unavailable(PcBoxAvailability.UNREADABLE)
    } catch (_: LockTimeoutException) {
        PcBoxSnapshot.unavailable(PcBoxAvailability.UNREADABLE)
    }

    /**
     * Thread-safe live Pokédex seen/caught read under the core lock with timeout.
     *
     * Requires non-optional [runtimeTrust] (`mayReadLiveMemory`), a [LoadedRomStatus.BOUND] core
     * ROM whose SHA-256 matches both [runtimeTrust] and the requested [gameId] layout allowlist.
     * Returns `null` whenever trust, binding, layout, or anti-cheat verification fails, or the
     * core is busy.
     */
    open fun readPokedex(gameId: Int, runtimeTrust: RuntimeRomTrust): PokedexSnapshot? = try {
        if (!runtimeTrust.mayReadLiveMemory) {
            null
        } else {
            executeExclusive(50L) {
                val loaded = loadedRomSnapshotLocked()
                if (loaded.status != LoadedRomStatus.BOUND) {
                    return@executeExclusive null
                }
                val loadedSha = loaded.sha256?.takeIf { it.isNotBlank() }?.lowercase()
                    ?: return@executeExclusive null
                if (!loadedSha.equals(runtimeTrust.activeRomSha256, ignoreCase = true) ||
                    !loadedSha.equals(runtimeTrust.detectedSha256, ignoreCase = true) ||
                    runtimeTrust.profileSha256Hashes.none { it.equals(loadedSha, ignoreCase = true) }
                ) {
                    return@executeExclusive null
                }
                val allowedHashes = POKEDEX_LAYOUT_SHA256_BY_GAME_ID[gameId]
                    ?: return@executeExclusive null
                if (loadedSha !in allowedHashes) {
                    return@executeExclusive null
                }
                onCoreThread { readPokedexNative(gameId) }
            }
        }
    } catch (_: LinkageError) {
        null
    } catch (_: LockTimeoutException) {
        null
    } catch (_: Exception) {
        null
    }

    protected open fun readPokedexNative(gameId: Int): PokedexSnapshot? =
        PokemonBridge.readPokedexFromCore(gameId)

    open fun readTrainerCard(gameId: Int, runtimeTrust: RuntimeRomTrust): com.dualdex.pokemon.TrainerCardSnapshot? =
        readSaveBlockSurface(gameId, runtimeTrust) { readTrainerCardNative(gameId) }

    open fun readBag(gameId: Int, runtimeTrust: RuntimeRomTrust): com.dualdex.pokemon.BagSnapshot? =
        readSaveBlockSurface(gameId, runtimeTrust) { readBagNative(gameId) }

    protected open fun readTrainerCardNative(gameId: Int): com.dualdex.pokemon.TrainerCardSnapshot? =
        PokemonBridge.readTrainerCardFromCore(gameId)

    protected open fun readBagNative(gameId: Int): com.dualdex.pokemon.BagSnapshot? =
        PokemonBridge.readBagFromCore(gameId)

    private fun <T> readSaveBlockSurface(
        gameId: Int,
        runtimeTrust: RuntimeRomTrust,
        reader: () -> T?
    ): T? = try {
        if (!runtimeTrust.mayReadLiveMemory) {
            null
        } else {
            executeExclusive(50L) {
                val loaded = loadedRomSnapshotLocked()
                if (loaded.status != LoadedRomStatus.BOUND) {
                    return@executeExclusive null
                }
                val loadedSha = loaded.sha256?.takeIf { it.isNotBlank() }?.lowercase()
                    ?: return@executeExclusive null
                if (!loadedSha.equals(runtimeTrust.activeRomSha256, ignoreCase = true) ||
                    !loadedSha.equals(runtimeTrust.detectedSha256, ignoreCase = true) ||
                    runtimeTrust.profileSha256Hashes.none { it.equals(loadedSha, ignoreCase = true) } ||
                    !isBagTrainerLayoutVerified(gameId, loadedSha)
                ) {
                    return@executeExclusive null
                }
                onCoreThread { reader() }
            }
        }
    } catch (_: LinkageError) {
        null
    } catch (_: LockTimeoutException) {
        null
    } catch (_: Exception) {
        null
    }

    open fun readEnemyPartyFromCore(gameId: Int): Array<ParsedPokemon>? = try {
        executeExclusive(50L) { onCoreThread { LibretroHost.nativeReadEnemyPartyFromCore(gameId) } }
    } catch (_: UnsatisfiedLinkError) {
        null
    } catch (_: Exception) {
        null
    }

    open fun getActiveBattlerSlot(gameId: Int): Int = try {
        executeExclusive(50L) { onCoreThread { LibretroHost.nativeGetActiveBattlerSlot(gameId) } }
    } catch (_: UnsatisfiedLinkError) {
        -1
    } catch (_: Exception) {
        -1
    }

    open fun getActiveEnemyBattlerSlot(gameId: Int): Int = try {
        executeExclusive(50L) { onCoreThread { LibretroHost.nativeGetActiveEnemyBattlerSlot(gameId) } }
    } catch (_: UnsatisfiedLinkError) {
        -1
    } catch (_: Exception) {
        -1
    }

    /**
     * Authoritative active-opponent resolution.
     *
     * One native call returns the state, battler index, party slot, opponent battler count and
     * faint flag together, so the state and the slot can never disagree. A failure, an
     * unsupported layout or a missing native library degrades to [ActiveEnemyResolution]'s
     * default, which is UNKNOWN with no slot -- never "slot 0".
     */
    open fun resolveActiveEnemy(gameId: Int): ActiveEnemyResolution = try {
        ActiveEnemyResolution.fromNativeArray(
            executeExclusive(50L) { onCoreThread { LibretroHost.nativeResolveActiveEnemy(gameId) } }
        )
    } catch (_: UnsatisfiedLinkError) {
        ActiveEnemyResolution()
    } catch (_: Exception) {
        ActiveEnemyResolution()
    }

    open fun readBattleStatStages(gameId: Int, battlerIndex: Int): IntArray? = try {
        executeExclusive(50L) { onCoreThread { LibretroHost.nativeReadBattleStatStages(gameId, battlerIndex) } }
    } catch (_: UnsatisfiedLinkError) {
        null
    } catch (_: Exception) {
        null
    }

    open fun readBattleUiState(gameId: Int): Int? = try {
        executeExclusive(50L) { onCoreThread { LibretroHost.nativeReadBattleUiState(gameId) } }
    } catch (_: UnsatisfiedLinkError) {
        null
    } catch (_: Exception) {
        null
    }

    open fun readBattlePresence(gameId: Int): Int = try {
        executeExclusive(50L) { onCoreThread { LibretroHost.nativeReadBattlePresence(gameId) } }
    } catch (_: UnsatisfiedLinkError) {
        2
    } catch (_: Exception) {
        2
    }

    /** Raw emulated-memory read for smart fast-forward; null when unmapped or unavailable. */
    open fun readGbaMemory(address: Int, length: Int): ByteArray? = try {
        val out = ByteArray(length)
        if (executeExclusive(50L) { onCoreThread { LibretroHost.nativeReadGbaMemory(address, out) } }) out else null
    } catch (_: UnsatisfiedLinkError) {
        null
    } catch (_: Exception) {
        null
    }

    open fun mainStructAddress(gameId: Int): Int = try {
        LibretroHost.nativeGetMainStructAddress(gameId)
    } catch (_: UnsatisfiedLinkError) {
        0
    }

    open fun readPlayerLocation(gameId: Int): PlayerLocation? = try {
        executeExclusive(50L) { onCoreThread { LibretroHost.nativeReadPlayerLocation(gameId) } }
    } catch (_: UnsatisfiedLinkError) {
        null
    } catch (_: Exception) {
        null
    }

    /**
     * H&S 2.0.5 runtime challenge settings through the production native reader.
     * Every failure degrades to null (UNAVAILABLE) — never to a default.
     */
    open fun readChallengeSettings(gameId: Int): com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot = try {
        com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot.fromNativeArray(
            executeExclusive(50L) { onCoreThread { LibretroHost.nativeReadChallengeSettings(gameId) } }
        )
    } catch (_: UnsatisfiedLinkError) {
        com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot()
    } catch (_: Exception) {
        com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot()
    }

    /**
     * H&S 2.0.5 live battler ability + effective types through the production
     * native reader. Every failure degrades to the model's UNAVAILABLE default —
     * never to a declared ability, a party slot or a retained observation.
     */
    open fun readBattlerRuntimeState(
        gameId: Int,
        role: Int
    ): com.dualdex.pokemon.hns.HnsBattlerRuntimeState = try {
        com.dualdex.pokemon.hns.HnsBattlerRuntimeState.fromNativeArray(
            executeExclusive(50L) { onCoreThread { LibretroHost.nativeReadBattlerRuntimeState(gameId, role) } }
        )
    } catch (_: UnsatisfiedLinkError) {
        com.dualdex.pokemon.hns.HnsBattlerRuntimeState()
    } catch (_: Exception) {
        com.dualdex.pokemon.hns.HnsBattlerRuntimeState()
    }

    /** Freeze emulation once while reading all explicitly indexed battlers. Legacy role reads
     * remain ambiguous in Doubles; this API never selects a participant for the user. */
    open fun readHnsBattlers(gameId: Int): List<com.dualdex.pokemon.hns.HnsBattlerRuntimeState> = try {
        executeExclusive(50L) {
            onCoreThread {
                (0..3).map { index -> com.dualdex.pokemon.hns.HnsBattlerRuntimeState.fromNativeArray(
                    LibretroHost.nativeReadBattlerRuntimeState(gameId, index + 2)) }
            }
        }
    } catch (_: UnsatisfiedLinkError) { emptyList() }
      catch (_: Exception) { emptyList() }

    /**
     * Live Singles `gBattleMons` snapshot for verified non-H&S battle-capable ROM hacks
     * (CFRU, pokeemerald-expansion Trio, and R.O.W.E. 2.1.9.1). Fails closed to
     * [com.dualdex.pokemon.LiveBattlerStatus.UNAVAILABLE] on any error or unsupported game.
     */
    open fun readLiveBattlerState(
        gameId: Int,
        role: Int
    ): com.dualdex.pokemon.LiveBattlerSnapshot = try {
        executeExclusive(50L) {
            onCoreThread {
                com.dualdex.pokemon.PokemonBridge.readLiveBattlerFromCore(gameId, role)
            }
        }
    } catch (_: UnsatisfiedLinkError) {
        com.dualdex.pokemon.LiveBattlerSnapshot()
    } catch (_: Exception) {
        com.dualdex.pokemon.LiveBattlerSnapshot()
    }

}
