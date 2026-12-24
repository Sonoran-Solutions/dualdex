package com.dualdex.battle

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Computes the move cards of [com.dualdex.companion.ui.BattleConsoleScreenView] in the background and
 * shows only the matchup asked for last. Like [SwitchAdvisorPresenter], a return to the completed
 * matchup is a cache hit that also supersedes whatever is still being calculated. Main thread only.
 */
class BattleMovePresenter(private val dispatcher: CoroutineDispatcher = Dispatchers.Default) {
    private var requestToken = 0L
    private var pendingKey: BattleMovePresentationCacheKey? = null
    private var activeJob: Job? = null
    private var completedKey: BattleMovePresentationCacheKey? = null
    private var completed: List<MovePresentation?> = emptyList()

    /** Indexed by source move slot (null = empty slot); empty while a calculation is pending. */
    var presentations: List<MovePresentation?> = emptyList()
        private set

    /** Runs [compute] unless [key] is already shown or on its way. Without a [scope] nothing is started. */
    fun requestUpdate(
        scope: CoroutineScope?,
        key: BattleMovePresentationCacheKey,
        compute: () -> List<MovePresentation?>,
        onResult: () -> Unit
    ) {
        if (key == completedKey) {
            cancel()
            presentations = completed
            return
        }
        if (key == pendingKey && activeJob?.isActive == true) return

        // Never leave the previous matchup's ranges on screen while the new ones are prepared.
        cancel()
        presentations = emptyList()
        if (scope == null) return
        val token = requestToken
        pendingKey = key
        activeJob = scope.launch {
            val result = withContext(dispatcher) { compute() }
            if (requestToken != token) return@launch
            completedKey = key
            completed = result
            presentations = result
            onResult()
        }
    }

    /** Supersedes the calculation in flight, whose result is then never shown. */
    fun cancel() {
        requestToken++
        pendingKey = null
        activeJob?.cancel()
        activeJob = null
    }

    fun clear() {
        cancel()
        completedKey = null
        completed = emptyList()
        presentations = emptyList()
    }
}
