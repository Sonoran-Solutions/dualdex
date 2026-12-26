package com.dualdex.emulator

/**
 * One holder's pause of the frame loop, returned by [EmulationPauseGate.pause] and given back to
 * [EmulationPauseGate.resume]. [game] is the load it paused, or null if no game was loaded.
 * Compared by identity, so it can only ever release itself.
 */
internal class PauseTicket(val game: Long?)

/**
 * Pause state of the frame loop, shared by everything that saves or replaces the loaded game. The
 * session owns it, so a pause outlives the activity it began under.
 *
 * A pause ends only through its own ticket, and the loop may run again only once every ticket of
 * the loaded game was given back. So a failed Close Game cannot clear the pause of a ROM switch
 * that is waiting for it. A ticket is void once its game was unloaded: it neither resumes a later
 * game nor holds it back.
 *
 * The loop is started and stopped under this gate's monitor, so a start can never slip in after a
 * concurrent [pause] has stopped the loop. Lock order: [SaveStateManager.globalSaveLock], then this
 * monitor, then the locks of the loop itself. Never take the save lock in a callback.
 *
 * [loadedGame] is [SaveStateManager.loadedGameGeneration].
 */
internal class EmulationPauseGate(private val loadedGame: () -> Long?) {
    private val tickets = mutableSetOf<PauseTicket>()
    private var closed = false

    @Volatile var isPaused = false
        private set

    /** Pauses and runs [stopLoop]; when this returns the loop is stopped and cannot be started. */
    @Synchronized
    fun pause(stopLoop: () -> Unit): PauseTicket {
        val ticket = PauseTicket(loadedGame())
        tickets.removeAll { it.game != ticket.game }
        tickets += ticket
        isPaused = true
        stopLoop()
        return ticket
    }

    /**
     * Gives [ticket] back. [post] defers the work to the thread that owns the frame loop;
     * [restart] runs there only if nothing else holds a pause by then. A null ticket, from a pause
     * requested after the session ended, releases nothing.
     */
    fun resume(ticket: PauseTicket?, post: (() -> Unit) -> Unit, restart: () -> Unit) {
        post { if (release(ticket)) restart() }
    }

    /** Runs [startLoop] unless paused, and returns whether it ran. */
    @Synchronized
    fun startUnlessPaused(startLoop: () -> Unit): Boolean {
        if (isPaused) return false
        startLoop()
        return true
    }

    /** Ends the session for good: every ticket is void and the loop can never be started again. */
    @Synchronized
    fun close() {
        closed = true
        isPaused = true
        tickets.clear()
    }

    @Synchronized
    private fun release(ticket: PauseTicket?): Boolean {
        if (ticket != null && !closed) {
            tickets -= ticket
            val game = loadedGame()
            if (game != null && ticket.game == game && tickets.none { it.game == game }) isPaused = false
        }
        return !isPaused
    }
}
