package com.dualdex.emulator

/**
 * Pause flag for the frame loop that a late resume cannot clear.
 *
 * Resuming needs the UI thread, so it runs some time after it was requested. By then another Close
 * Game may have paused, saved, and unloaded the game. Every [pause] starts a new epoch, and a
 * resume takes effect only in the epoch it was requested in and only while [isGameLoaded].
 */
internal class EmulationPauseGate(private val isGameLoaded: () -> Boolean) {
    private var epoch = 0L

    @Volatile var isPaused = false
        private set

    /** Pauses and invalidates every resume requested so far. Call before stopping the frame loop. */
    @Synchronized
    fun pause() {
        epoch++
        isPaused = true
    }

    /**
     * Requests a resume for the current epoch. [post] defers the work to the thread that owns the
     * frame loop; [restart] runs there only if the request is still valid.
     */
    fun resume(post: (() -> Unit) -> Unit, restart: () -> Unit) {
        val requested = synchronized(this) { epoch }
        post { if (unpause(requested)) restart() }
    }

    @Synchronized
    private fun unpause(requested: Long): Boolean {
        if (requested != epoch || !isGameLoaded()) return false
        isPaused = false
        return true
    }
}
