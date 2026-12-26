package com.dualdex.companion.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/**
 * Disk work that must finish once started, with a result only a living UI may see.
 *
 * The work runs in [persistence], which no view can cancel. [run]'s `deliver` runs in the owner's
 * scope: once the owner is detached and its scope cancelled, the result is dropped and no toast,
 * refresh or Activity callback happens. `work` must not capture a view, because it outlives them.
 */
internal class OwnerBoundAction(private val persistence: CoroutineScope) {
    /** [deliver] gets null if [work] threw. */
    fun <T : Any> run(owner: CoroutineScope, work: () -> T, deliver: suspend (T?) -> Unit): Job {
        val result = persistence.async { runCatching(work).getOrNull() }
        return owner.launch { deliver(result.await()) }
    }

    companion object {
        val shared = OwnerBoundAction(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    }
}
