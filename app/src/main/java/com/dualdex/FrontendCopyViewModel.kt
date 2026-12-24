package com.dualdex

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Progress of the frontend ROM copy, keyed by the frontend's ROM reference. */
sealed class CopyState {
    object Idle : CopyState()
    data class InProgress(val reference: String) : CopyState()
    data class Ready(val reference: String, val file: File, val title: String) : CopyState()
    data class Failed(val reference: String, val error: Throwable) : CopyState()
}

/**
 * Pure state machine behind [FrontendCopyViewModel]: decides whether a launch needs a new copy and
 * which copy's result is still wanted. Not thread-safe; call it from one thread (main).
 */
class FrontendCopyCoordinator {
    private val _state = MutableStateFlow<CopyState>(CopyState.Idle)
    val state: StateFlow<CopyState> = _state.asStateFlow()

    private var activeTicket = 0L

    /**
     * Requests a copy of [reference]. Returns a ticket when a new copy must start, or null when
     * the same reference is already in flight or ready (a recreated activity just keeps
     * observing). A different reference, or a retry after failure, supersedes whatever came before.
     */
    fun begin(reference: String): Long? {
        val key = reference.trim()
        when (val current = _state.value) {
            is CopyState.InProgress -> if (current.reference == key) return null
            is CopyState.Ready -> if (current.reference == key) return null
            else -> Unit
        }
        _state.value = CopyState.InProgress(key)
        return ++activeTicket
    }

    /** Publishes a finished copy. Returns false (and changes nothing) if [ticket] was superseded. */
    fun complete(ticket: Long, file: File, title: String): Boolean =
        finish(ticket) { reference -> CopyState.Ready(reference, file, title) }

    /** Publishes a failed copy. Returns false (and changes nothing) if [ticket] was superseded. */
    fun fail(ticket: Long, error: Throwable): Boolean =
        finish(ticket) { reference -> CopyState.Failed(reference, error) }

    private fun finish(ticket: Long, result: (String) -> CopyState): Boolean {
        val current = _state.value as? CopyState.InProgress ?: return false
        if (ticket != activeTicket) return false
        _state.value = result(current.reference)
        return true
    }

    /**
     * Marks a delivered [Ready] / [Failed] result as handled, so it is acted on once. Ignored if
     * the state has moved on since [delivered] was observed.
     */
    fun consume(delivered: CopyState) {
        if (_state.value === delivered) _state.value = CopyState.Idle
    }
}

/** Launch-time decisions for [FrontendLaunchActivity], kept pure so they are JVM-tested. */
object FrontendLaunchPolicy {
    /**
     * Whether `onCreate` must resolve the launch intent itself: always on a first create, and on
     * a recreation only when no copy is in flight or waiting. [stateBeforeObserving] must be read
     * before the activity starts collecting: on `Dispatchers.Main.immediate` the collector consumes
     * a cached `Ready` / `Failed` synchronously, which turns the state `Idle` and would otherwise
     * launch a second time.
     */
    fun shouldResolveLaunchIntent(hasSavedState: Boolean, stateBeforeObserving: CopyState): Boolean =
        !hasSavedState || stateBeforeObserving is CopyState.Idle
}

/**
 * Owns the frontend `content://` ROM copy so it survives [FrontendLaunchActivity] being recreated
 * (rotation, fold) mid-copy: the new activity instance observes [state] and plays the ROM as soon
 * as it is ready, instead of stranding a blank translucent task.
 */
class FrontendCopyViewModel : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val coordinator = FrontendCopyCoordinator()
    private var job: Job? = null

    val state: StateFlow<CopyState> get() = coordinator.state

    /**
     * Copies the ROM for [reference] unless that reference is already in flight or ready. [copy]
     * runs on the IO dispatcher and outlives the calling activity, so it must not capture one.
     * Returns whether a new copy was started.
     */
    fun startCopy(reference: String, title: String, copy: () -> File): Boolean {
        val ticket = coordinator.begin(reference) ?: return false
        job?.cancel()
        job = scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(copy) }
            result
                .onSuccess { coordinator.complete(ticket, it, title) }
                .onFailure { coordinator.fail(ticket, it) }
        }
        return true
    }

    fun consume(delivered: CopyState) = coordinator.consume(delivered)

    override fun onCleared() {
        scope.cancel()
    }
}
