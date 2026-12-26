package com.dualdex.retroachievements

import com.dualdex.system.SystemId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RaAccountStatus { SIGNED_OUT, SIGNING_IN, SIGNED_IN }
enum class RaGameStatus { NONE, LOADING, ACTIVE, NO_SET, UNAVAILABLE }

data class RaAchievement(
    val id: Long,
    val title: String,
    val description: String,
    val points: Int,
    val unlocked: Boolean,
    val isMissable: Boolean,
    val measuredProgress: Float?,
    val category: Int
)

data class RaLeaderboardAttempt(val title: String, val value: String)

data class RaSessionState(
    val account: RaAccountStatus = RaAccountStatus.SIGNED_OUT,
    val username: String? = null,
    val game: RaGameStatus = RaGameStatus.NONE,
    val gameTitle: String? = null,
    val hardcoreRequested: Boolean = false,
    val hardcorePolicy: RaHardcorePolicy = RaHardcorePolicy(),
    val richPresence: String = "",
    val achievements: List<RaAchievement> = emptyList(),
    val attempts: List<RaLeaderboardAttempt> = emptyList(),
    val offline: Boolean = false,
    val message: String? = null,
    val canRetrySignIn: Boolean = false,
    val showBanners: Boolean = true,
    val playUnlockSound: Boolean = false,
    /** The core's ROM load this state describes. It trails the core until the service catches up. */
    val observedRom: RaRom? = null
) {
    /**
     * Hardcore locks are on and unlocks are being tracked. [hardcorePolicy] alone only says the locks
     * are on: they also protect a game while saved sign-in is being retried or its set is loading.
     */
    val isTrackingHardcore: Boolean
        get() = hardcorePolicy.isHardcoreActive && account == RaAccountStatus.SIGNED_IN && game == RaGameStatus.ACTIVE
}

data class RaUnlockBanner(val id: Long, val title: String, val points: Int, internal val sequence: Long = 0)

internal class RaUnlockQueue {
    private val pending = ArrayDeque<RaUnlockBanner>()
    private val current = MutableStateFlow<RaUnlockBanner?>(null)
    val banner = current.asStateFlow()
    private var sequence = 0L

    @Synchronized
    fun add(unlock: RaUnlockBanner) {
        val entry = unlock.copy(sequence = ++sequence)
        if (current.value == null) current.value = entry else pending.addLast(entry)
    }

    @Synchronized
    fun dismiss(entry: RaUnlockBanner) {
        if (current.value == entry) current.value = pending.removeFirstOrNull()
    }

    @Synchronized
    fun clear() {
        pending.clear()
        current.value = null
    }
}

/** One ROM load in the core. [generation] differs for every load, so reloading the same ROM is not equal. */
data class RaRom(val md5: String, val generation: Long, val system: SystemId)

/** The loaded ROM and the policy the core enforces for it, published as one value so they always match. */
internal data class RaCoreSession(val rom: RaRom? = null, val policy: RaHardcorePolicy = RaHardcorePolicy())
