package com.dualdex.emulator

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** Physical state is retained; move macros exclusively own the effective input mask. */
object ControllerInputRouter {
    private const val COMBINED_LOCK_TIMEOUT_MS = 17L

    private val inputMutex = Mutex()
    private val automationMutex = Mutex()
    private val lock = Any()
    // Serialize writes separately: physical updates must not wait on a core-lock acquisition
    // during exclusive macros, and leaf [lock] is never held across a core-lock wait.
    private val dispatchLock = Any()
    // Everything held: [gamepadMask] or [touchMask]. The two sources are written under [lock].
    @Volatile private var physicalMask = 0
    private var gamepadMask = 0
    private var touchMask = 0
    private var automatedMask = 0
    private var automatedGeneration: Long? = null
    private var automatedCoordinator: LibretroCoreCoordinator? = null
    private var automatedAuthorizeWrite: (() -> Boolean)? = null
    // Tracks cores whose native button mask may still hold an automated bit (including after
    // router automatedMask has been cleared to 0 while the release write is still acquiring
    // core.lock). Guarded exclusively by leaf [lock].
    private val dirtyAutomatedCores: MutableSet<LibretroCoreCoordinator> =
        Collections.newSetFromMap(IdentityHashMap())
    private var dirtyAutomatedAny = false
    private var latchedMask = 0
    private var exclusive = false
    private var activeExclusiveToken: Any? = null
    private var activeExclusiveJob: Job? = null

    // On-screen turbo, guarded by [lock]. [turboHeld] is the part of [physicalMask] held only by
    // turbo touch buttons; [turboOutput] is the part of that which is pressed on this frame.
    private val turboScheduler = TurboInputScheduler()
    private var turboHeld = 0
    private var turboOutput = 0
    // Touches whose turbo Hardcore ended: no input until lifted. The gamepad's own hold still counts.
    private var revokedTouchMask = 0

    private class ExclusiveAutomationToken(
        val token: Any
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<ExclusiveAutomationToken>
    }

    internal var coordinatorProvider: () -> LibretroCoreCoordinator = {
        LibretroCoreCoordinator.defaultInstance
    }

    @Volatile internal var beforeAutomatedReleaseWriteHook: (() -> Unit)? = null
    @Volatile internal var beforeExclusiveTeardownWriteHook: (() -> Unit)? = null

    class PhysicalButtonHeld : RuntimeException()

    private fun physicalEffectiveMask(): Int {
        if (exclusive) return 0
        val held = gamepadMask or (touchMask and revokedTouchMask.inv())
        return ((held and turboHeld.inv()) or turboOutput) and latchedMask.inv()
    }

    private fun effectiveMask() = physicalEffectiveMask() or automatedMask

    /**
     * Recomputes the turbo pulses for [held] at [frame]. The live Hardcore policy is read here, under
     * [lock], every time pulses are about to be published: Hardcore activation sets the policy and
     * then takes [lock] in [revokeAutomatedMaskAndSync], all under the core lock that frames need,
     * so no frame can run with a pulse published after activation.
     */
    private fun updateTurboLocked(
        held: Int, cadence: TurboCadence, coordinator: LibretroCoreCoordinator, frame: Long
    ) {
        if (held or turboHeld == 0) return
        if (!coordinator.raHardcorePolicy.mayUseTouchTurbo) {
            stopTurboLocked()
            return
        }
        turboScheduler.config = TurboConfig(TurboConfig.ELIGIBLE_MASK, cadence)
        turboHeld = held
        turboOutput = turboScheduler.output(held, frame)
    }

    /** Touches that were pulsing stay released until pressed again; a new press is a normal hold. */
    private fun stopTurboLocked() {
        revokedTouchMask = revokedTouchMask or (turboHeld and touchMask)
        turboHeld = 0
        turboOutput = 0
        turboScheduler.reset()
    }

    /** Runs turbo on [coordinator]'s completed frames until [scope] ends. */
    fun driveTurbo(scope: CoroutineScope, coordinator: LibretroCoreCoordinator = coordinatorProvider()): Job =
        // Unconfined resumes on the thread that completed the frame, which still holds the core lock,
        // so every frame is seen exactly once and its successor cannot start before the new mask.
        scope.launch(Dispatchers.Unconfined) {
            coordinator.frameCompletions.collect { onFrameCompleted(coordinator, it) }
        }

    internal fun onFrameCompleted(coordinator: LibretroCoreCoordinator, frame: Long) {
        synchronized(lock) {
            // The pulse train pauses during an automated press, whose native writes are ordered
            // separately; the write that ends the press republishes the current output.
            if (turboHeld == 0 || exclusive || automatedMask != 0) return
            val before = physicalEffectiveMask()
            updateTurboLocked(turboHeld, turboScheduler.config.cadence, coordinator, frame)
            val mask = physicalEffectiveMask()
            if (mask == before) return
            try {
                coordinator.setInputButtons(mask)
            } catch (_: UnsatisfiedLinkError) {
                // Host JVM checks do not load the native library.
            }
        }
    }

    internal fun markAutomatedNativeDirty(coordinator: LibretroCoreCoordinator) {
        synchronized(lock) {
            dirtyAutomatedCores.add(coordinator)
        }
    }

    /**
     * Clears any active automated bits belonging to [coordinator] (or unbound) and, whenever
     * an automated mask was live OR a prior automated write/in-progress release has not yet
     * synced zero automated bits to native, immediately reconciles the native button mask to the
     * current effective physical mask inside leaf [lock]. Executing the native write under leaf
     * [lock] preserves `core.lock -> lock`, totally orders generation revocation and Hardcore
     * activation with physical input updates, and guarantees the first replacement frame never
     * observes stale automated bits even when a timed release already cleared [automatedMask].
     * Turbo pulses are input assistance too, so Hardcore activation ends them in the same write.
     */
    internal fun revokeAutomatedMaskAndSync(coordinator: LibretroCoreCoordinator): Int = synchronized(lock) {
        val matches = automatedCoordinator == null || automatedCoordinator === coordinator
        val hadAutomated = matches && automatedMask != 0
        val endsTurbo = turboHeld != 0 && !coordinator.raHardcorePolicy.mayUseTouchTurbo
        if (endsTurbo) stopTurboLocked()
        val needsNativeSync = hadAutomated || endsTurbo || dirtyAutomatedAny || coordinator in dirtyAutomatedCores
        if (matches) {
            automatedMask = 0
            automatedGeneration = null
            automatedCoordinator = null
            automatedAuthorizeWrite = null
        }
        val physical = physicalEffectiveMask()
        if (needsNativeSync) {
            try {
                coordinator.setInputButtons(physical)
            } catch (_: UnsatisfiedLinkError) {
                // Host JVM checks do not load the native library.
            }
            dirtyAutomatedCores.remove(coordinator)
            if (dirtyAutomatedCores.isEmpty() && automatedMask == 0) {
                dirtyAutomatedAny = false
            }
        }
        physical
    }

    internal fun writeExplicitMaskFor(
        coordinator: LibretroCoreCoordinator,
        mask: Int,
        markDirty: Boolean
    ) {
        synchronized(lock) {
            if (markDirty) {
                dirtyAutomatedCores.add(coordinator)
            }
            coordinator.setInputButtons(mask)
            if (!markDirty && automatedMask == 0) {
                dirtyAutomatedCores.remove(coordinator)
                if (dirtyAutomatedCores.isEmpty()) {
                    dirtyAutomatedAny = false
                }
            }
        }
    }

    /**
     * Atomically reads the live effective physical mask under leaf [lock], optionally combines it
     * with [automatedMask], and writes the native button mask. Callers may hold [dispatchLock]
     * and/or [coordinator].lock; [lock] is always a leaf lock and never waits on any other lock.
     */
    internal fun writeLiveMaskFor(
        coordinator: LibretroCoreCoordinator,
        automatedMask: Int = 0,
        includeAutomated: Boolean = false
    ) {
        synchronized(lock) {
            val physical = physicalEffectiveMask()
            val effective = if (includeAutomated) physical or automatedMask else physical
            if (includeAutomated && automatedMask != 0) {
                dirtyAutomatedCores.add(coordinator)
            }
            try {
                coordinator.setInputButtons(effective)
            } catch (_: UnsatisfiedLinkError) {
                // Host JVM checks do not load the native library.
            }
            if (!includeAutomated || automatedMask == 0) {
                dirtyAutomatedCores.remove(coordinator)
                if (dirtyAutomatedCores.isEmpty() && this.automatedMask == 0) {
                    dirtyAutomatedAny = false
                }
            }
        }
    }

    private fun clearAutomatedMaskIfMatchesLocked(
        coordinator: LibretroCoreCoordinator,
        expectedGeneration: Long?
    ) {
        if ((automatedCoordinator == null || automatedCoordinator === coordinator) &&
            automatedGeneration == expectedGeneration
        ) {
            automatedMask = 0
            automatedGeneration = null
            automatedCoordinator = null
            automatedAuthorizeWrite = null
        }
    }

    private fun clearAutomatedMaskIfMatches(
        coordinator: LibretroCoreCoordinator,
        expectedGeneration: Long?
    ) {
        synchronized(lock) {
            clearAutomatedMaskIfMatchesLocked(coordinator, expectedGeneration)
        }
    }

    /**
     * Publishes what the [gamepad] and the on-screen controls ([touch]) hold. [turbo] applies to
     * touch only, and a button the gamepad also holds is a real hold and never pulses; see [driveTurbo].
     */
    fun setPhysicalMask(gamepad: Int, touch: Int = 0, turbo: TurboConfig = TurboConfig()) {
        val needsAutomatedDispatch: Boolean
        synchronized(lock) {
            gamepadMask = gamepad
            touchMask = touch
            physicalMask = gamepad or touch
            latchedMask = latchedMask and physicalMask
            revokedTouchMask = revokedTouchMask and touch
            // A revoked touch stays out of turbo even once Hardcore ends; only lifting it clears that.
            val turboMask = touch and turbo.buttons and gamepad.inv() and revokedTouchMask.inv()
            if (turboMask or turboHeld != 0) {
                val core = automatedCoordinator ?: coordinatorProvider()
                updateTurboLocked(turboMask, turbo.cadence, core, core.completedFrames)
            }
            if (exclusive) return
            if (automatedMask == 0) {
                val targetCore = automatedCoordinator ?: coordinatorProvider()
                try {
                    targetCore.setInputButtons(physicalEffectiveMask())
                } catch (_: UnsatisfiedLinkError) {
                    // Host JVM checks do not load the native library.
                }
                dirtyAutomatedCores.remove(targetCore)
                return
            }
            needsAutomatedDispatch = true
        }
        if (needsAutomatedDispatch) {
            synchronized(dispatchLock) {
                val automated: Int
                val generation: Long?
                val targetCore: LibretroCoreCoordinator
                val authorize: (() -> Boolean)?
                synchronized(lock) {
                    if (exclusive) return
                    automated = automatedMask
                    generation = automatedGeneration
                    targetCore = automatedCoordinator ?: coordinatorProvider()
                    authorize = automatedAuthorizeWrite
                    if (automated == 0) {
                        try {
                            targetCore.setInputButtons(physicalEffectiveMask())
                        } catch (_: UnsatisfiedLinkError) {
                            // Host JVM checks do not load the native library.
                        }
                        dirtyAutomatedCores.remove(targetCore)
                        return
                    }
                }
                dispatchCombinedMask(targetCore, automated, generation, authorize)
            }
        }
    }

    /** Everything held, with turbo buttons solid. */
    fun getPhysicalMask(): Int = physicalMask
    fun getEffectiveMask(): Int = synchronized(lock) { effectiveMask() }

    private val defaultDispatch: (Int) -> Unit = ::dispatchEffectiveMask

    private fun dispatchEffectiveMask(mask: Int) {
        try {
            coordinatorProvider().setInputButtons(mask)
        } catch (_: UnsatisfiedLinkError) {
            // Host JVM checks do not load the native library.
        }
    }

    private fun dispatchCombinedMask(
        coordinator: LibretroCoreCoordinator,
        automated: Int,
        generation: Long?,
        authorizeWrite: (() -> Boolean)? = null
    ) {
        if (automated == 0) {
            writeLiveMaskFor(coordinator)
            return
        }
        val allowed = try {
            coordinator.executeExclusive(COMBINED_LOCK_TIMEOUT_MS) {
                coordinator.setRoutedCombinedInputLocked(automated, generation, authorizeWrite)
            }
        } catch (_: UnsatisfiedLinkError) {
            // Host JVM checks without a native library cannot write native buttons.
            true
        } catch (_: Exception) {
            // Never write unvalidated automated bits when core lock is contended or authorizeWrite
            // throws; clear matching automated state under dispatchLock and preserve live physical input.
            synchronized(lock) {
                clearAutomatedMaskIfMatchesLocked(coordinator, generation)
                try {
                    coordinator.setInputButtons(physicalEffectiveMask())
                } catch (_: UnsatisfiedLinkError) {}
                dirtyAutomatedCores.remove(coordinator)
                if (dirtyAutomatedCores.isEmpty() && automatedMask == 0) {
                    dirtyAutomatedAny = false
                }
            }
            return
        }
        if (!allowed) {
            clearAutomatedMaskIfMatches(coordinator, generation)
        }
    }

    private fun setAutomatedMask(mask: Int, setButtons: (Int) -> Unit) {
        synchronized(dispatchLock) {
            val clearedAutomated: Boolean
            val effective = synchronized(lock) {
                clearedAutomated = mask == 0 && automatedMask != 0
                automatedMask = mask
                if (mask != 0) {
                    dirtyAutomatedAny = true
                } else {
                    automatedGeneration = null
                    automatedCoordinator = null
                    automatedAuthorizeWrite = null
                }
                effectiveMask()
            }
            if (clearedAutomated) {
                beforeAutomatedReleaseWriteHook?.invoke()
            }
            setButtons(effective)
            if (mask == 0) {
                synchronized(lock) {
                    if (automatedMask == 0 && dirtyAutomatedCores.isEmpty()) {
                        dirtyAutomatedAny = false
                    }
                }
            }
        }
    }

    private fun setAutomatedState(
        mask: Int,
        expectedGeneration: Long?,
        coordinator: LibretroCoreCoordinator?,
        authorizeWrite: (() -> Boolean)? = null,
        setCombinedButtons: (physicalMask: Int, automatedMask: Int) -> Unit
    ) {
        synchronized(dispatchLock) {
            val physical: Int
            val clearedAutomated: Boolean
            synchronized(lock) {
                clearedAutomated = mask == 0 && automatedMask != 0
                automatedMask = mask
                automatedGeneration = if (mask != 0) expectedGeneration else null
                automatedCoordinator = if (mask != 0) coordinator else null
                automatedAuthorizeWrite = if (mask != 0) authorizeWrite else null
                if (mask != 0) {
                    if (coordinator != null) {
                        dirtyAutomatedCores.add(coordinator)
                    } else {
                        dirtyAutomatedAny = true
                    }
                }
                physical = physicalEffectiveMask()
            }
            if (clearedAutomated) {
                beforeAutomatedReleaseWriteHook?.invoke()
            }
            try {
                setCombinedButtons(physical, mask)
            } catch (t: Throwable) {
                if (mask != 0) {
                    // Clear rejected/failed automated state BEFORE releasing dispatchLock so a
                    // concurrent physical update cannot redispatch the rejected mask.
                    synchronized(lock) {
                        if (coordinator == null || automatedCoordinator === coordinator) {
                            automatedMask = 0
                            automatedGeneration = null
                            automatedCoordinator = null
                            automatedAuthorizeWrite = null
                        }
                        if (coordinator != null) {
                            dirtyAutomatedCores.remove(coordinator)
                        }
                        if (automatedMask == 0 && dirtyAutomatedCores.isEmpty()) {
                            dirtyAutomatedAny = false
                        }
                    }
                }
                throw t
            }
            if (mask == 0) {
                synchronized(lock) {
                    if (automatedMask == 0) {
                        if (coordinator != null) {
                            dirtyAutomatedCores.remove(coordinator)
                        }
                        if (dirtyAutomatedCores.isEmpty()) {
                            dirtyAutomatedAny = false
                        }
                    }
                }
            }
        }
    }

    suspend fun <T> withExclusiveAutomation(
        setButtons: (Int) -> Unit = defaultDispatch,
        block: suspend () -> T
    ): T = automationMutex.withLock {
        val token = Any()
        synchronized(lock) {
            if (physicalMask != 0) throw PhysicalButtonHeld()
            exclusive = true
            activeExclusiveToken = token
        }
        try {
            setAutomatedMask(0, setButtons)
            withContext(ExclusiveAutomationToken(token)) {
                val ownerJob = coroutineContext[Job]
                synchronized(lock) {
                    activeExclusiveJob = ownerJob
                }
                block()
            }
        } finally {
            synchronized(dispatchLock) {
                synchronized(lock) {
                    automatedMask = 0
                    automatedGeneration = null
                    automatedCoordinator = null
                    latchedMask = latchedMask or physicalMask
                    exclusive = false
                    activeExclusiveToken = null
                    activeExclusiveJob = null
                }
                beforeExclusiveTeardownWriteHook?.invoke()
                // Restore physical routing, but held buttons need release/repress for JOY_NEW.
                // Read and apply the live physical mask under leaf [lock] so a fresh physical press
                // arriving after clearing [exclusive] is never erased by a stale zero snapshot.
                if (setButtons === defaultDispatch) {
                    writeLiveMaskFor(coordinatorProvider())
                } else {
                    setButtons(0)
                }
            }
        }
    }

    suspend fun sendAutomatedButton(
        buttonMask: Int,
        durationMs: Long,
        delayMs: Long,
        setButtons: (Int) -> Unit = defaultDispatch
    ): Boolean = automationMutex.withLock {
        inputMutex.withLock {
            val core = coordinatorProvider()
            val generation = core.stateGeneration
            val useDefaultDispatch = setButtons === defaultDispatch
            try {
                if (useDefaultDispatch) {
                    setAutomatedState(buttonMask, generation, core) { _, automated ->
                        dispatchCombinedMask(core, automated, generation)
                    }
                } else {
                    setAutomatedMask(buttonMask, setButtons)
                }
                delay(durationMs)
            } finally {
                if (useDefaultDispatch) {
                    setAutomatedState(0, null, core) { _, _ ->
                        dispatchCombinedMask(core, 0, null)
                    }
                } else {
                    setAutomatedMask(0, setButtons)
                }
            }
            if (delayMs > 0) delay(delayMs)
            true
        }
    }

    /**
     * Sends a timed automated button press bound to [coordinator] and [expectedGeneration].
     * Concurrent physical input updates validate the automated portion under [coordinator]'s lock
     * so revoked automated bits can never be reasserted during Hardcore or after a state change.
     *
     * When invoked from within the coroutine that currently owns [withExclusiveAutomation]
     * (verified via a coroutine-scoped token matching [activeExclusiveToken]), avoids re-acquiring
     * the non-reentrant [automationMutex]; any concurrent caller outside that coroutine blocks on
     * [automationMutex] until the exclusive session ends.
     */
    suspend fun sendAuthorizedAutomatedButton(
        buttonMask: Int,
        durationMs: Long,
        delayMs: Long,
        expectedGeneration: Long,
        coordinator: LibretroCoreCoordinator,
        authorizeWrite: (() -> Boolean)? = null,
        setCombinedButtons: (physicalMask: Int, automatedMask: Int) -> Unit
    ): Boolean {
        val callerToken = coroutineContext[ExclusiveAutomationToken]?.token
        val callerJob = coroutineContext[Job]
        val isSameExclusiveSession = callerToken != null && synchronized(lock) {
            exclusive && activeExclusiveToken === callerToken
        }
        suspend fun runPress(): Boolean = inputMutex.withLock {
            try {
                setAutomatedState(buttonMask, expectedGeneration, coordinator, authorizeWrite, setCombinedButtons)
                delay(durationMs)
            } finally {
                setAutomatedState(0, null, coordinator, null, setCombinedButtons)
            }
            if (delayMs > 0) delay(delayMs)
            true
        }
        if (isSameExclusiveSession) {
            val isOwnerJob = callerJob != null && synchronized(lock) {
                exclusive && activeExclusiveToken === callerToken && activeExclusiveJob === callerJob
            }
            if (!isOwnerJob) {
                // Reject token-inheriting child coroutines immediately: a structured child waiting
                // on automationMutex would deadlock withContext() teardown.
                return false
            }
            return runPress()
        }
        return automationMutex.withLock { runPress() }
    }

    /** Each edge spans a completed core frame. Cancellation always releases automation. */
    suspend fun sendAutomatedFrameButton(
        buttonMask: Int,
        settleFrames: Int,
        waitFrames: suspend (Int) -> Boolean,
        setButtons: (Int) -> Unit = defaultDispatch
    ): Boolean = inputMutex.withLock {
        if (synchronized(lock) { !exclusive && physicalMask and buttonMask != 0 }) return@withLock false
        try {
            setAutomatedMask(buttonMask, setButtons)
            if (!waitFrames(1)) return@withLock false
        } finally {
            setAutomatedMask(0, setButtons)
        }
        waitFrames(1 + settleFrames)
    }

    suspend fun <T> withRouterLock(action: suspend () -> T): T = inputMutex.withLock { action() }

    fun reset() {
        beforeAutomatedReleaseWriteHook = null
        beforeExclusiveTeardownWriteHook = null
        synchronized(dispatchLock) {
            synchronized(lock) {
                physicalMask = 0
                gamepadMask = 0
                touchMask = 0
                revokedTouchMask = 0
                automatedMask = 0
                automatedGeneration = null
                automatedCoordinator = null
                automatedAuthorizeWrite = null
                dirtyAutomatedCores.clear()
                dirtyAutomatedAny = false
                latchedMask = 0
                turboHeld = 0
                turboOutput = 0
                turboScheduler.reset()
                exclusive = false
                activeExclusiveToken = null
                activeExclusiveJob = null
                dispatchEffectiveMask(0)
            }
        }
    }
}
