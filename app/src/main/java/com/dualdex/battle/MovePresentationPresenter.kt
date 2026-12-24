package com.dualdex.battle

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Builds the active battler's move tiles off the main thread, once per distinct
 * [BattleMovePresentationCacheKey], for the Battle tab and the glance HUD. Every new key drops the
 * previous tiles and supersedes the calculation in flight, so only the latest request can publish.
 */
class MovePresentationPresenter(private val dispatcher: CoroutineDispatcher = Dispatchers.Default) {
    private var requestedKey: BattleMovePresentationCacheKey? = null
    private var generation = 0L
    private var isReady = false
    private var job: Job? = null

    /** Indexed by source move slot (null = empty slot); empty while a calculation is pending. */
    var moves: List<MovePresentation?> = emptyList()
        private set

    /** Requests the tiles of [key]. A null [scope] (detached view) only drops tiles of another key. */
    fun request(
        scope: CoroutineScope?,
        key: BattleMovePresentationCacheKey,
        build: () -> List<MovePresentation?>,
        onResult: () -> Unit
    ) {
        if (key == requestedKey && (isReady || job?.isActive == true)) return
        clear()
        if (scope == null) return
        requestedKey = key
        val requestGeneration = generation
        job = scope.launch {
            val built = withContext(dispatcher) { build() }
            if (generation != requestGeneration) return@launch
            moves = built
            isReady = true
            onResult()
        }
    }

    /** Cancels any calculation in flight and drops the tiles, so no stale matchup is ever shown. */
    fun clear() {
        generation++
        job?.cancel()
        job = null
        requestedKey = null
        isReady = false
        moves = emptyList()
    }
}
