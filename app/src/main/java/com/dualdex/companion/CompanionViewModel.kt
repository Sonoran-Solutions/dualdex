package com.dualdex.companion

import android.net.Uri
import com.dualdex.chronicle.BattleChronicleLog
import com.dualdex.chronicle.ChronicleExportTransfer
import com.dualdex.chronicle.LiveBattleChronicleFeed
import com.dualdex.chronicle.LiveBattleObservation
import com.dualdex.chronicle.LiveChronicleField
import com.dualdex.chronicle.NuzlockeChronicleBuilder
import com.dualdex.chronicle.RunChronicleReport
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.LoadedRomStatus
import com.dualdex.emulator.RomIdentity
import com.dualdex.nuzlocke.EncounterOutcome
import com.dualdex.nuzlocke.NuzlockeBattleKind
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.nuzlocke.NuzlockeStore
import com.dualdex.nuzlocke.NuzlockeTracker
import com.dualdex.nuzlocke.NuzlockeWriteQueue
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.LocationResolution
import com.dualdex.pokemon.LocationStrategy
import com.dualdex.pokemon.RegionId
import com.dualdex.pokemon.LocationUnavailableReason
import com.dualdex.pokemon.PcBoxAvailability
import com.dualdex.pokemon.PcBoxSlot
import com.dualdex.pokemon.PcBoxSnapshot
import com.dualdex.pokemon.PlayerLocation
import com.dualdex.pokemon.PokedexSnapshot
import com.dualdex.pokemon.RegionMapDatabase
import com.dualdex.pokemon.RegionMapSection
import com.dualdex.pokemon.RomIconCache
import com.dualdex.pokemon.resolveSpeciesByRomSpeciesId
import com.dualdex.pokemon.unbound.UnboundMapNames
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.state.SnapshotInvalidationReason
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Re-export of [com.dualdex.pokemon.hns.BattlerRuntimeObservation] for backward compatibility. */
typealias BattlerRuntimeObservation = com.dualdex.pokemon.hns.BattlerRuntimeObservation

data class RomItem(
    val title: String,
    val fileName: String,
    val uri: Uri,
    val sizeFormatted: String,
    /** Cached scan verdict; null when the file could not be inspected. */
    val status: com.dualdex.romhack.RomCompatibilityStatus? = null,
    val sha256: String = "",
    val profileName: String = ""
)

internal data class SessionObservationToken(
    val romSha256: String,
    val coreGeneration: Long,
    val sessionRevision: Long,
    val compatibility: RuntimeRomTrust
)

/**
 * Single serialized, coalescing/reconciling writer for syncing the persisted rewind preference to
 * [LibretroCoreCoordinator]. Guarantees at most one apply cycle runs at a time, always reads the
 * latest preference on each attempt, catches coordinator timeout/contention exceptions without
 * crashing (rethrowing [CancellationException]), and retries with bounded exponential backoff
 * while dirty until converged or cancelled.
 */
internal class RewindPreferenceSynchronizer(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val retryDelayMs: Long = 100L,
    private val maxRetryDelayMs: Long = 2_000L,
    private val onError: (String, Throwable) -> Unit = { msg, t ->
        android.util.Log.w("DualDex", msg, t)
    },
    private val applyToCore: (Boolean) -> Unit
) {
    private val stateLock = Any()
    private var dirty = false
    private var workerRunning = false
    private var latestReader: (() -> Boolean)? = null
    @Volatile
    private var activeJob: Job? = null

    fun requestSync(readLatestEnabled: () -> Boolean) {
        val shouldLaunch: Boolean
        synchronized(stateLock) {
            latestReader = readLatestEnabled
            dirty = true
            shouldLaunch = !workerRunning
            if (shouldLaunch) {
                workerRunning = true
            }
        }
        if (shouldLaunch) {
            val job = scope.launch(dispatcher, start = CoroutineStart.LAZY) {
                runSyncLoop()
            }
            synchronized(stateLock) {
                activeJob = job
            }
            job.start()
        }
    }

    internal fun retainsReaderForTest(): Boolean = synchronized(stateLock) { latestReader != null }

    internal suspend fun awaitIdleForTest() {
        while (true) {
            val job = synchronized(stateLock) {
                if (!workerRunning && !dirty) return
                activeJob
            }
            job?.join()
        }
    }

    private suspend fun runSyncLoop() {
        var exitedNormally = false
        var consecutiveFailures = 0
        try {
            while (true) {
                val reader: (() -> Boolean)?
                synchronized(stateLock) {
                    if (!dirty) {
                        workerRunning = false
                        exitedNormally = true
                        // Converged: drop the caller's lambda so it cannot pin a view or activity.
                        latestReader = null
                        return
                    }
                    dirty = false
                    reader = latestReader
                }
                if (reader == null) continue

                val target: Boolean? = try {
                    reader()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onError("Failed reading latest rewind preference (attempt ${consecutiveFailures + 1})", e)
                    null
                }

                val succeeded = if (target == null) {
                    false
                } else {
                    try {
                        applyToCore(target)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IllegalStateException) {
                        onError("Rewind preference sync timed out or contended (attempt ${consecutiveFailures + 1})", e)
                        false
                    } catch (e: java.util.concurrent.TimeoutException) {
                        onError("Rewind preference sync timed out (attempt ${consecutiveFailures + 1})", e)
                        false
                    } catch (e: Exception) {
                        onError("Rewind preference sync failed (attempt ${consecutiveFailures + 1})", e)
                        false
                    }
                }

                var verified = false
                if (succeeded && target != null) {
                    val currentAfter: Boolean? = try {
                        reader()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onError("Failed verifying latest rewind preference after apply (attempt ${consecutiveFailures + 1})", e)
                        null
                    }
                    if (currentAfter != null) {
                        verified = true
                        consecutiveFailures = 0
                        if (currentAfter != target) {
                            synchronized(stateLock) {
                                dirty = true
                            }
                        }
                    }
                }
                if (!verified) {
                    consecutiveFailures++
                    synchronized(stateLock) {
                        dirty = true
                    }
                    if (retryDelayMs > 0L) {
                        val shift = (consecutiveFailures - 1).coerceAtMost(4)
                        val backoffMs = (retryDelayMs shl shift).coerceAtMost(maxRetryDelayMs)
                        delay(backoffMs)
                    } else {
                        kotlinx.coroutines.yield()
                    }
                }
            }
        } finally {
            if (!exitedNormally) {
                synchronized(stateLock) {
                    workerRunning = false
                    // Cancelled (even mid-backoff with a pending request): nothing runs the reader
                    // again until a new request supplies a fresh one, so never pin this one.
                    latestReader = null
                }
            }
        }
    }
}

enum class CompanionTab(val title: String) {
    // Existing screen identities remain stable for direct navigation callers.
    HOME("Library"),
    PARTY("Party"),
    MAP("Map"),
    POKEDEX("Pokédex"),
    BAG("Bag & Trainer"),
    GUIDE("Guide"),
    CALC("Calculator"),
    TYPES("Type Matchups"),
    DOCS("Docs"),
    CHEATS("Cheats"),
    SAVES("Saves"),
    BATTLE("Battle"),
    SETTINGS("Settings"),
    MORE("More")
}

class CompanionViewModel(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    var coreCoordinator: LibretroCoreCoordinator = LibretroCoreCoordinator.defaultInstance,
    nuzlockeStore: NuzlockeStore? = null,
    vanillaTouchBattleControllerFactory: ((com.dualdex.battle.BattleInputDispatcher) -> com.dualdex.battle.VanillaTouchBattleController)? = null
) {
    /**
     * Session setters and observation publication share this monitor. Polling takes the core
     * lock first, then this monitor; setters never acquire the core lock. This makes publication
     * atomic against session invalidation without a reverse lock edge.
     */
    private val observationSessionLock = Any()
    private var observationSessionRevision = 0L
    private var lastObservedCoreGeneration: Long? = null

    private val _selectedTab = MutableStateFlow(CompanionTab.HOME)
    val selectedTab: StateFlow<CompanionTab> = _selectedTab.asStateFlow()
    private val _achievementsOpen = MutableStateFlow(false)
    val achievementsOpen = _achievementsOpen.asStateFlow()

    fun openAchievements() {
        _achievementsOpen.value = true
        _selectedTab.value = CompanionTab.MORE
    }

    private val _scannedRoms = MutableStateFlow<List<RomItem>>(emptyList())
    val scannedRoms: StateFlow<List<RomItem>> = _scannedRoms.asStateFlow()

    private val _playerParty = MutableStateFlow<List<ParsedPokemon>>(emptyList())
    val playerParty: StateFlow<List<ParsedPokemon>> = _playerParty.asStateFlow()

    private val _pcBoxSnapshot = MutableStateFlow(PcBoxSnapshot.unavailable(PcBoxAvailability.IDLE))
    val pcBoxSnapshot: StateFlow<PcBoxSnapshot> = _pcBoxSnapshot.asStateFlow()
    private class PcBoxRequest(val coreGeneration: Long)
    private var pcBoxRequest: PcBoxRequest? = null // guarded by observationSessionLock
    private val _pcBoxCalcAttacker = MutableStateFlow<PcBoxSlot?>(null)
    val pcBoxCalcAttacker: StateFlow<PcBoxSlot?> = _pcBoxCalcAttacker.asStateFlow()

    /** Session-isolated species mini-icon cache (cleared on every ROM switch/unload). */
    val romIconCache = RomIconCache()

    /** Session-bound decoded region-map backdrops; empty unless a verified spec was supplied. */
    val romRegionMapCache = com.dualdex.pokemon.RomRegionMapCache()
    private var activeRegionMapSpecs: Map<RegionId, com.dualdex.pokemon.RegionMapGraphicsSpec> = emptyMap()

    /**
     * Live anti-cheat-verified Pokédex snapshot (issue #154 §3). Populated only on demand when
     * the Pokédex tab is active and cleared immediately on ROM switch/unload or untrusted ROMs.
     */
    private val _pokedexSnapshot = MutableStateFlow<PokedexSnapshot?>(null)
    val pokedexSnapshot: StateFlow<PokedexSnapshot?> = _pokedexSnapshot.asStateFlow()

    /** Indexed by native party slot; empty/invalid records stay null instead of shifting slots. */
    private val _enemyParty = MutableStateFlow<List<ParsedPokemon?>>(emptyList())
    val enemyParty: StateFlow<List<ParsedPokemon?>> = _enemyParty.asStateFlow()

    private val _selectedMemberIndex = MutableStateFlow(0)
    val selectedMemberIndex: StateFlow<Int> = _selectedMemberIndex.asStateFlow()

    private val _activeEnemyMemberIndex = MutableStateFlow(-1)
    val activeEnemyMemberIndex: StateFlow<Int> = _activeEnemyMemberIndex.asStateFlow()

    /**
     * Authoritative active-opponent resolution, including the cases where no opponent may be
     * named (transition, unknown, doubles). A -1 index is always accompanied by a state that
     * explains why, so the UI can be honest instead of showing a guessed enemy.
     */
    private val _activeEnemyResolution = MutableStateFlow(com.dualdex.battle.ActiveEnemyResolution())
    val activeEnemyResolution: StateFlow<com.dualdex.battle.ActiveEnemyResolution> =
        _activeEnemyResolution.asStateFlow()

    private val _activePlayerBattlerIndex = MutableStateFlow(-1)
    val activePlayerBattlerIndex: StateFlow<Int> = _activePlayerBattlerIndex.asStateFlow()

    private val _isInBattle = MutableStateFlow(false)
    val isInBattle: StateFlow<Boolean> = _isInBattle.asStateFlow()

    private val _battlePresence = MutableStateFlow(com.dualdex.battle.BattlePresence.UNKNOWN)
    val battlePresence: StateFlow<com.dualdex.battle.BattlePresence> = _battlePresence.asStateFlow()

    private val _isBattleAutoOpenEnabled = MutableStateFlow(true)
    val isBattleAutoOpenEnabled: StateFlow<Boolean> = _isBattleAutoOpenEnabled.asStateFlow()

    private val _isInteractiveBattleControlsEnabled = MutableStateFlow(false)
    val isInteractiveBattleControlsEnabled: StateFlow<Boolean> = _isInteractiveBattleControlsEnabled.asStateFlow()

    private val _isMoveTileDamageShown = MutableStateFlow(true)
    val isMoveTileDamageShown: StateFlow<Boolean> = _isMoveTileDamageShown.asStateFlow()

    private val _isMoveTileEffectivenessShown = MutableStateFlow(true)
    val isMoveTileEffectivenessShown: StateFlow<Boolean> = _isMoveTileEffectivenessShown.asStateFlow()

    private val _activeGameId = MutableStateFlow(0)
    val activeGameId: StateFlow<Int> = _activeGameId.asStateFlow()

    private val _activeRomTitle = MutableStateFlow("")
    val activeRomTitle: StateFlow<String> = _activeRomTitle.asStateFlow()

    private val _activeRomHeaderTitle = MutableStateFlow<String?>(null)
    val activeRomHeaderTitle: StateFlow<String?> = _activeRomHeaderTitle.asStateFlow()

    private val _activeRomIdentity = MutableStateFlow<RomIdentity?>(null)
    val activeRomIdentity: StateFlow<RomIdentity?> = _activeRomIdentity.asStateFlow()

    private val _activeProfile = MutableStateFlow(RomHackProfile.UNSUPPORTED)
    val activeProfile: StateFlow<RomHackProfile> = _activeProfile.asStateFlow()

    private val _runtimeRomTrust = MutableStateFlow(RuntimeRomTrust())
    val runtimeRomTrust: StateFlow<RuntimeRomTrust> = _runtimeRomTrust.asStateFlow()

    // null means no battle stat stages were observed, including outside a battle.
    private val _playerStatStages = MutableStateFlow<com.dualdex.battle.StatStages?>(null)
    val playerStatStages: StateFlow<com.dualdex.battle.StatStages?> = _playerStatStages.asStateFlow()

    private val _enemyStatStages = MutableStateFlow<com.dualdex.battle.StatStages?>(null)
    val enemyStatStages: StateFlow<com.dualdex.battle.StatStages?> = _enemyStatStages.asStateFlow()

    private val _battleUiSnapshot = MutableStateFlow(com.dualdex.battle.BattleUiSnapshot())
    val battleUiSnapshot: StateFlow<com.dualdex.battle.BattleUiSnapshot> = _battleUiSnapshot.asStateFlow()

    private val _vanillaIsWildBattle = MutableStateFlow(false)

    var battleInputAdapter: com.dualdex.battle.BattleInputAdapter = com.dualdex.battle.BattleInputAdapter(
        dispatcher = com.dualdex.battle.DefaultBattleInputDispatcher { coreCoordinator },
        isPaused = { !coreCoordinator.emulationRunning || !coreCoordinator.raHardcorePolicy.mayUseInteractiveBattleControls },
        frameReader = { coreCoordinator.completedFrames },
        stateReader = { readBattleUiSnapshot() }
    )

    internal val vanillaTouchDispatcher: com.dualdex.battle.BattleInputDispatcher =
        com.dualdex.battle.DefaultBattleInputDispatcher { coreCoordinator }

    var vanillaTouchBattleController: com.dualdex.battle.VanillaTouchBattleController =
        vanillaTouchBattleControllerFactory?.invoke(vanillaTouchDispatcher)
            ?: com.dualdex.battle.VanillaTouchBattleController(dispatcher = vanillaTouchDispatcher)

    /**
     * Authoritative live reader seams for vanilla wild-battle flags and battle party-menu cursor.
     * Both default to null so unimplemented/unverified reads fail closed without guessing.
     */
    internal var vanillaWildBattleProvider: ((gameId: Int, romSha256: String) -> Boolean?)? = null
    internal var vanillaPartyMenuCursorProvider: ((gameId: Int, romSha256: String) -> Int?)? = null

    fun isVanillaTouchBattleSupported(): Boolean =
        isVanillaGen3Verified(_activeProfile.value, _runtimeRomTrust.value)

    fun isVanillaTouchBattleActive(): Boolean =
        isVanillaTouchBattleSupported() &&
            _isInteractiveBattleControlsEnabled.value &&
            coreCoordinator.raHardcorePolicy.mayUseInteractiveBattleControls

    fun hasVerifiedVanillaPartyCursor(): Boolean {
        val identity = _activeRomIdentity.value ?: return false
        val profile = _activeProfile.value
        if (!profile.partyCursorVerified || !profile.partySwitchVerified || !profile.partyActionMenuVerified) {
            return false
        }
        val provider = vanillaPartyMenuCursorProvider ?: return false
        return isVanillaGen3Verified(profile, _runtimeRomTrust.value) &&
            provider(profile.gameId, identity.sha256) != null
    }

    fun isVanillaSwitchEligible(uiSnap: com.dualdex.battle.BattleUiSnapshot = _battleUiSnapshot.value): Boolean =
        isVanillaTouchBattleActive() &&
            uiSnap.playerBattlerCount == 1 &&
            (uiSnap.state == com.dualdex.battle.BattleUiState.COMMAND_MENU ||
                uiSnap.state == com.dualdex.battle.BattleUiState.PARTY_MENU) &&
            hasVerifiedVanillaPartyCursor()

    fun currentVanillaTouchActionAvailability(): com.dualdex.battle.BattleTouchActionAvailability {
        val profile = _activeProfile.value
        val trust = _runtimeRomTrust.value
        val identity = _activeRomIdentity.value
        val userEnabled = _isInteractiveBattleControlsEnabled.value &&
            coreCoordinator.raHardcorePolicy.mayUseInteractiveBattleControls
        val verified = identity != null &&
            trust.mayReadBattleState &&
            identity.sha256.equals(trust.activeRomSha256, ignoreCase = true) &&
            isVanillaGen3Verified(profile, trust)
        if (!verified || identity == null) {
            return com.dualdex.battle.BattleTouchActionAvailability.from(
                com.dualdex.battle.VanillaBattleControlContext(
                    exactRuntimeVerified = false,
                    userEnabled = userEnabled,
                    inBattle = false,
                    isWildBattle = false,
                    playerBattlerCount = null,
                    uiState = com.dualdex.battle.BattleUiState.UNKNOWN,
                    activePartySlot = -1,
                    partyPids = emptyList(),
                    partyAliveMask = emptyList(),
                    partyMenuCursorSlot = null,
                    moveSlotOccupied = emptyList(),
                    partyMenuCursorSupported = false
                )
            )
        }
        val uiSnap = _battleUiSnapshot.value
        val party = _playerParty.value
        val activeSlot = _activePlayerBattlerIndex.value
        val activeMon = party.getOrNull(activeSlot)?.takeIf { it.isValid && !it.isEmpty }
        val moveSlotOccupied = if (activeMon != null) {
            (0 until 4).map { idx -> (activeMon.moves.getOrNull(idx) ?: 0) > 0 }
        } else {
            emptyList()
        }
        val isWild = vanillaWildBattleProvider?.invoke(profile.gameId, identity.sha256)
            ?: _vanillaIsWildBattle.value
        val partyCursor = vanillaPartyMenuCursorProvider?.invoke(profile.gameId, identity.sha256)
        val partyCursorSupported = profile.partyCursorVerified &&
            profile.partySwitchVerified &&
            profile.partyActionMenuVerified &&
            vanillaPartyMenuCursorProvider != null
        return com.dualdex.battle.BattleTouchActionAvailability.from(
            com.dualdex.battle.VanillaBattleControlContext(
                exactRuntimeVerified = true,
                userEnabled = userEnabled,
                inBattle = _isInBattle.value,
                isWildBattle = isWild,
                playerBattlerCount = uiSnap.playerBattlerCount,
                uiState = uiSnap.state,
                activePartySlot = activeSlot,
                partyPids = party.map { if (it.isValid && !it.isEmpty) it.pid else 0L },
                partyAliveMask = party.map { it.isValid && !it.isEmpty && it.currentHp > 0 },
                partyMenuCursorSlot = partyCursor,
                moveSlotOccupied = moveSlotOccupied,
                partyMenuCursorSupported = partyCursorSupported
            )
        )
    }

    internal fun buildVanillaBattleControlContext(): com.dualdex.battle.VanillaBattleControlContext {
        fun closedContext(
            userEnabled: Boolean = false,
            stateGeneration: Long = 0L
        ) = com.dualdex.battle.VanillaBattleControlContext(
            exactRuntimeVerified = false,
            userEnabled = userEnabled,
            inBattle = false,
            isWildBattle = false,
            playerBattlerCount = null,
            uiState = com.dualdex.battle.BattleUiState.UNKNOWN,
            activePartySlot = -1,
            partyPids = emptyList(),
            partyAliveMask = emptyList(),
            partyMenuCursorSlot = null,
            moveSlotOccupied = emptyList(),
            partyMenuCursorSupported = false,
            battlePresence = com.dualdex.battle.BattlePresence.UNKNOWN,
            stateGeneration = stateGeneration
        )
        return try {
            coreCoordinator.executeExclusive(50L) {
                synchronized(observationSessionLock) {
                    val identity = _activeRomIdentity.value
                    val trust = _runtimeRomTrust.value
                    val profile = _activeProfile.value
                    val loaded = coreCoordinator.loadedRomSnapshotLocked()
                    val sessionMatches = identity != null &&
                        trust.mayReadBattleState &&
                        loaded.status == LoadedRomStatus.BOUND &&
                        loaded.sha256.equals(identity.sha256, ignoreCase = true) &&
                        loaded.sha256.equals(trust.activeRomSha256, ignoreCase = true)
                    val userEnabled = _isInteractiveBattleControlsEnabled.value &&
                        coreCoordinator.raHardcorePolicy.mayUseInteractiveBattleControls
                    if (!sessionMatches || !isVanillaGen3Verified(profile, trust)) {
                        return@synchronized closedContext(
                            userEnabled = userEnabled,
                            stateGeneration = coreCoordinator.stateGeneration
                        )
                    }

                    val expectedGen = loaded.coreGeneration
                    if (expectedGen != coreCoordinator.stateGeneration) {
                        return@synchronized closedContext(
                            userEnabled = userEnabled,
                            stateGeneration = coreCoordinator.stateGeneration
                        )
                    }

                    val presence = com.dualdex.battle.BattlePresence.fromNativeCode(
                        coreCoordinator.readBattlePresence(profile.gameId)
                    )
                    if (coreCoordinator.stateGeneration != expectedGen) {
                        return@synchronized closedContext(
                            userEnabled = userEnabled,
                            stateGeneration = coreCoordinator.stateGeneration
                        )
                    }
                    if (presence != com.dualdex.battle.BattlePresence.OBSERVED) {
                        return@synchronized com.dualdex.battle.VanillaBattleControlContext(
                            exactRuntimeVerified = true,
                            userEnabled = userEnabled,
                            inBattle = false,
                            isWildBattle = false,
                            playerBattlerCount = null,
                            uiState = com.dualdex.battle.BattleUiState.UNKNOWN,
                            activePartySlot = -1,
                            partyPids = emptyList(),
                            partyAliveMask = emptyList(),
                            partyMenuCursorSlot = null,
                            moveSlotOccupied = emptyList(),
                            partyMenuCursorSupported = false,
                            battlePresence = presence,
                            stateGeneration = expectedGen
                        )
                    }

                    val parsedUi = coreCoordinator.readBattleUiState(profile.gameId)
                        ?.let { com.dualdex.battle.BattleUiSnapshot.fromNativePacked(it) }
                    val partySlots = coreCoordinator.readPartyFromCore(profile.gameId)
                        ?.map { it?.takeIf { mon -> mon.isValid && !mon.isEmpty } }
                    val activeSlot = if (partySlots != null) {
                        coreCoordinator.getActiveBattlerSlot(profile.gameId)
                    } else {
                        -1
                    }
                    val activeMon = if (partySlots != null && activeSlot in partySlots.indices) {
                        partySlots[activeSlot]
                    } else {
                        null
                    }
                    if (coreCoordinator.stateGeneration != expectedGen ||
                        parsedUi == null ||
                        partySlots == null ||
                        activeMon == null
                    ) {
                        val currentGen = coreCoordinator.stateGeneration
                        return@synchronized com.dualdex.battle.VanillaBattleControlContext(
                            exactRuntimeVerified = true,
                            userEnabled = userEnabled,
                            inBattle = true,
                            isWildBattle = false,
                            playerBattlerCount = null,
                            uiState = com.dualdex.battle.BattleUiState.UNKNOWN,
                            activePartySlot = -1,
                            partyPids = emptyList(),
                            partyAliveMask = emptyList(),
                            partyMenuCursorSlot = null,
                            moveSlotOccupied = emptyList(),
                            partyMenuCursorSupported = false,
                            battlePresence = if (currentGen == expectedGen) {
                                com.dualdex.battle.BattlePresence.OBSERVED
                            } else {
                                com.dualdex.battle.BattlePresence.UNKNOWN
                            },
                            stateGeneration = currentGen
                        )
                    }

                    val moveSlotOccupied = (0 until 4).map { idx ->
                        (activeMon.moves.getOrNull(idx) ?: 0) > 0
                    }
                    val loadedSha = loaded.sha256.orEmpty()
                    val isWild = vanillaWildBattleProvider?.invoke(profile.gameId, loadedSha) ?: false
                    val partyCursor = vanillaPartyMenuCursorProvider?.invoke(profile.gameId, loadedSha)
                    val partyCursorSupported = profile.partyCursorVerified &&
                        profile.partySwitchVerified &&
                        profile.partyActionMenuVerified &&
                        vanillaPartyMenuCursorProvider != null

                    com.dualdex.battle.VanillaBattleControlContext(
                        exactRuntimeVerified = true,
                        userEnabled = userEnabled,
                        inBattle = true,
                        isWildBattle = isWild,
                        playerBattlerCount = parsedUi.playerBattlerCount,
                        uiState = parsedUi.state,
                        activePartySlot = activeSlot,
                        partyPids = partySlots.map { it?.pid ?: 0L },
                        partyAliveMask = partySlots.map { it != null && it.currentHp > 0 },
                        partyMenuCursorSlot = partyCursor,
                        moveSlotOccupied = moveSlotOccupied,
                        partyMenuCursorSupported = partyCursorSupported,
                        battlePresence = com.dualdex.battle.BattlePresence.OBSERVED,
                        stateGeneration = expectedGen
                    )
                }
            }
        } catch (_: LibretroCoreCoordinator.LockTimeoutException) {
            closedContext()
        }
    }

    suspend fun selectVanillaMove(moveIndex: Int): com.dualdex.battle.TouchBattleOutcome =
        vanillaTouchBattleController.selectMove(moveIndex) { buildVanillaBattleControlContext() }

    suspend fun openVanillaBag(): com.dualdex.battle.TouchBattleOutcome =
        vanillaTouchBattleController.openBag { buildVanillaBattleControlContext() }

    suspend fun runFromVanillaBattle(): com.dualdex.battle.TouchBattleOutcome =
        vanillaTouchBattleController.runFromBattle { buildVanillaBattleControlContext() }

    /**
     * Executes [runFromVanillaBattle] and evaluates post-run feedback against the tri-state
     * [com.dualdex.battle.BattlePresence] on the exact same [LibretroCoreCoordinator.stateGeneration].
     */
    internal suspend fun executeVanillaRun(): Pair<com.dualdex.battle.TouchBattleOutcome, String?> {
        val (outcome, actionGen) = vanillaTouchBattleController.runFromBattleWithGeneration {
            buildVanillaBattleControlContext()
        }
        if (outcome != com.dualdex.battle.TouchBattleOutcome.Accepted) {
            return outcome to null
        }
        val postCtx = withContext(Dispatchers.IO) {
            buildVanillaBattleControlContext()
        }
        return outcome to formatVanillaRunFeedback(actionGen, postCtx)
    }

    suspend fun switchVanillaPokemon(targetPid: Long): com.dualdex.battle.TouchBattleOutcome =
        vanillaTouchBattleController.switchToPokemon(targetPid) { buildVanillaBattleControlContext() }

    /** @param inBattle the battle state a poll is about to publish; `null` uses the published one. */
    internal fun readBattleUiSnapshot(
        inBattle: Boolean? = null
    ): com.dualdex.battle.BattleUiSnapshot? = try {
        coreCoordinator.executeExclusive(50L) {
            synchronized(observationSessionLock) {
                val identity = _activeRomIdentity.value
                val trust = _runtimeRomTrust.value
                val loaded = coreCoordinator.loadedRomSnapshotLocked()
                if (loaded.coreGeneration != lastObservedCoreGeneration) {
                    observationSessionRevision++
                    clearLiveMemoryObservationsLocked()
                    lastObservedCoreGeneration = loaded.coreGeneration
                    invalidateRetainedRuntimePackLocked(
                        clearForUnloadOrMismatch = loaded.status != LoadedRomStatus.BOUND ||
                            !loaded.sha256.equals(identity?.sha256, ignoreCase = true)
                    )
                }
                if (identity == null || !trust.mayReadLiveMemory ||
                    loaded.status != LoadedRomStatus.BOUND ||
                    !loaded.sha256.equals(identity.sha256, ignoreCase = true) ||
                    !loaded.sha256.equals(trust.activeRomSha256, ignoreCase = true)
                ) {
                    invalidateMismatchedLoadedSessionLocked(loaded.coreGeneration)
                    return@synchronized com.dualdex.battle.BattleUiSnapshot()
                }

                val profile = _activeProfile.value
                if (!trust.mayReadBattleState || !profile.battleUiVerified) {
                    return@synchronized com.dualdex.battle.BattleUiSnapshot()
                }
                val raw = com.dualdex.battle.BattleUiSnapshot.fromNativePacked(
                    coreCoordinator.readBattleUiState(profile.gameId) ?: return@synchronized null
                )
                com.dualdex.battle.BattleInteractionPolicy.evaluate(
                    profile = profile,
                    runtimeTrust = trust,
                    userEnabled = _isInteractiveBattleControlsEnabled.value &&
                        coreCoordinator.raHardcorePolicy.mayUseInteractiveBattleControls,
                    inBattle = inBattle ?: _isInBattle.value, // read only now: a new session cleared it above
                    uiState = raw.state,
                    selectedActionIndex = raw.selectedActionIndex,
                    selectedMoveIndex = raw.selectedMoveIndex,
                    battlerIndex = raw.battlerIndex,
                    playerBattlerCount = raw.playerBattlerCount
                )
            }
        }
    } catch (_: LibretroCoreCoordinator.LockTimeoutException) {
        null
    }

    @Volatile
    private var activeGameDataPackRomBindingGeneration: Long = coreCoordinator.romBindingGeneration

    @Volatile
    private var activeGameDataPackRaRom: com.dualdex.retroachievements.RaRom? = coreCoordinator.raRom.value

    @Volatile
    private var _activeGameDataPack: com.dualdex.pokemon.GameDataPack =
        com.dualdex.pokemon.GameDataPackRegistry.getForProfile(_activeProfile.value, _activeRomIdentity.value?.sha256)

    val activeGameDataPack: com.dualdex.pokemon.GameDataPack
        get() {
            val current = _activeGameDataPack
            if (current !is com.dualdex.pokemon.RuntimeRomDataPack) return current
            val activeSha = _activeRomIdentity.value?.sha256
            val currentBindingGen = coreCoordinator.romBindingGeneration
            val currentRaRom = coreCoordinator.raRom.value
            val romUnloadedOrSwitched =
                currentBindingGen != activeGameDataPackRomBindingGeneration ||
                    currentRaRom !== activeGameDataPackRaRom
            if (activeSha != null &&
                activeSha.equals(current.romSha256, ignoreCase = true) &&
                !romUnloadedOrSwitched &&
                com.dualdex.pokemon.GameDataPackRegistry.resolveForSession(_activeProfile.value, activeSha) === current
            ) {
                return current
            }
            return synchronized(observationSessionLock) {
                val lockedCurrent = _activeGameDataPack
                if (lockedCurrent !is com.dualdex.pokemon.RuntimeRomDataPack) return@synchronized lockedCurrent
                val lockedSha = _activeRomIdentity.value?.sha256
                val lockedBindingGen = coreCoordinator.romBindingGeneration
                val lockedRaRom = coreCoordinator.raRom.value
                val lockedUnloadedOrSwitched =
                    lockedBindingGen != activeGameDataPackRomBindingGeneration ||
                        lockedRaRom !== activeGameDataPackRaRom
                if (lockedSha == null ||
                    !lockedSha.equals(lockedCurrent.romSha256, ignoreCase = true) ||
                    lockedUnloadedOrSwitched ||
                    com.dualdex.pokemon.GameDataPackRegistry.resolveForSession(_activeProfile.value, lockedSha) !== lockedCurrent
                ) {
                    val refreshed = com.dualdex.pokemon.GameDataPackRegistry.getForProfile(
                        _activeProfile.value,
                        if (lockedUnloadedOrSwitched) null else lockedSha
                    )
                    _activeGameDataPack = refreshed
                    activeGameDataPackRomBindingGeneration = lockedBindingGen
                    activeGameDataPackRaRom = lockedRaRom
                    refreshed
                } else {
                    lockedCurrent
                }
            }
        }

    /** Called under observationSessionLock whenever the profile or loaded identity changes. */
    private fun publishGameDataPackLocked(
        profile: RomHackProfile = _activeProfile.value,
        sha256: String? = _activeRomIdentity.value?.sha256
    ) {
        activeGameDataPackRomBindingGeneration = coreCoordinator.romBindingGeneration
        activeGameDataPackRaRom = coreCoordinator.raRom.value
        _activeGameDataPack = com.dualdex.pokemon.GameDataPackRegistry.getForProfile(profile, sha256)
    }

    /**
     * Atomic snapshot of ROM identity, active [GameDataPack], and [romIconCache] binding
     * generation captured together under [observationSessionLock] so UI render passes can never
     * mix ROM A's data pack with ROM B's SHA-256 or icon binding.
     */
    data class SessionVisualSnapshot(
        val romSha256: String?,
        val pack: com.dualdex.pokemon.GameDataPack,
        val iconBindingGeneration: Long
    )

    fun sessionVisualSnapshot(): SessionVisualSnapshot = synchronized(observationSessionLock) {
        val pack = activeGameDataPack
        SessionVisualSnapshot(
            romSha256 = _activeRomIdentity.value?.sha256?.lowercase(),
            pack = pack,
            iconBindingGeneration = romIconCache.bindingGeneration()
        )
    }

    /**
     * Atomic PC Box render snapshot pairing the current [PcBoxSnapshot], runtime trust flag, and
     * [SessionVisualSnapshot] from a single [observationSessionLock] critical section so PC Box
     * grid/detail renders can never pair an old box observation with a newer ROM's pack or icon
     * binding.
     */
    data class PcBoxRenderSnapshot(
        val pcBox: PcBoxSnapshot,
        val activeGameId: Int,
        val mayReadLiveMemory: Boolean,
        val visual: SessionVisualSnapshot
    )

    fun pcBoxRenderSnapshot(): PcBoxRenderSnapshot = synchronized(observationSessionLock) {
        val pack = activeGameDataPack
        PcBoxRenderSnapshot(
            pcBox = _pcBoxSnapshot.value,
            activeGameId = _activeGameId.value,
            mayReadLiveMemory = _runtimeRomTrust.value.mayReadLiveMemory,
            visual = SessionVisualSnapshot(
                romSha256 = _activeRomIdentity.value?.sha256?.lowercase(),
                pack = pack,
                iconBindingGeneration = romIconCache.bindingGeneration()
            )
        )
    }

    /**
     * Atomic Party render snapshot pairing the current party, selection, game ID, Nuzlocke state,
     * runtime trust, and [SessionVisualSnapshot] from a single [observationSessionLock] critical
     * section so Party slot/detail renders can never mix two ROM sessions.
     */
    data class PartyRenderSnapshot(
        val party: List<ParsedPokemon>,
        val selectedMemberIndex: Int,
        val activeGameId: Int,
        val nuzlockeState: NuzlockeRunState?,
        val playerLocation: PlayerLocation?,
        val resolvedLocation: RegionMapSection?,
        val nuzlockePersistenceError: String?,
        val runtimeRomTrust: RuntimeRomTrust,
        val visual: SessionVisualSnapshot
    )

    fun partyRenderSnapshot(): PartyRenderSnapshot = synchronized(observationSessionLock) {
        val pack = activeGameDataPack
        PartyRenderSnapshot(
            party = _playerParty.value,
            selectedMemberIndex = _selectedMemberIndex.value,
            activeGameId = _activeGameId.value,
            nuzlockeState = _nuzlockeState.value,
            playerLocation = _playerLocation.value,
            resolvedLocation = _resolvedLocation.value,
            nuzlockePersistenceError = _nuzlockePersistenceError.value,
            runtimeRomTrust = _runtimeRomTrust.value,
            visual = SessionVisualSnapshot(
                romSha256 = _activeRomIdentity.value?.sha256?.lowercase(),
                pack = pack,
                iconBindingGeneration = romIconCache.bindingGeneration()
            )
        )
    }

    /**
     * Atomic Pokédex render snapshot pairing the current [PokedexSnapshot], game ID, runtime trust,
     * active ROM/profile metadata, and [SessionVisualSnapshot] from a single
     * [observationSessionLock] critical section so Pokédex list/detail renders can never mix one
     * ROM's seen/caught flags with another ROM's pack, profile name, or icons.
     */
    data class PokedexRenderSnapshot(
        val pokedexSnapshot: PokedexSnapshot?,
        val activeGameId: Int,
        val runtimeRomTrust: RuntimeRomTrust,
        val hasActiveRom: Boolean,
        val activeProfileName: String,
        val pokedexLayoutVerified: Boolean,
        val visual: SessionVisualSnapshot
    )

    fun pokedexRenderSnapshot(): PokedexRenderSnapshot = synchronized(observationSessionLock) {
        val pack = activeGameDataPack
        val sha = _activeRomIdentity.value?.sha256?.lowercase()
        val gameId = _activeGameId.value
        PokedexRenderSnapshot(
            pokedexSnapshot = _pokedexSnapshot.value,
            activeGameId = gameId,
            runtimeRomTrust = _runtimeRomTrust.value,
            hasActiveRom = _activeRomIdentity.value != null,
            activeProfileName = _activeProfile.value.name,
            pokedexLayoutVerified = LibretroCoreCoordinator.isPokedexLayoutVerified(gameId, sha),
            visual = SessionVisualSnapshot(
                romSha256 = sha,
                pack = pack,
                iconBindingGeneration = romIconCache.bindingGeneration()
            )
        )
    }

    data class BagTrainerRenderSnapshot(
        val trainerCard: com.dualdex.pokemon.TrainerCardSnapshot?,
        val bag: com.dualdex.pokemon.BagSnapshot?,
        val pokedexCaught: Int?,
        val pokedexSeen: Int?,
        val activeGameId: Int,
        val romLoaded: Boolean,
        val layoutSupported: Boolean,
        val profileName: String,
        val visual: SessionVisualSnapshot
    )

    fun bagTrainerRenderSnapshot(): BagTrainerRenderSnapshot = synchronized(observationSessionLock) {
        val pack = activeGameDataPack
        val sha = _activeRomIdentity.value?.sha256?.lowercase()
        val gameId = _activeGameId.value
        val generationCurrent = lastObservedCoreGeneration == coreCoordinator.stateGeneration
        val dex = if (generationCurrent) _pokedexSnapshot.value else null
        val trust = _runtimeRomTrust.value
        BagTrainerRenderSnapshot(
            trainerCard = if (generationCurrent) _trainerCardSnapshot.value else null,
            bag = if (generationCurrent) _bagSnapshot.value else null,
            pokedexCaught = dex?.caughtCount,
            pokedexSeen = dex?.seenCount,
            activeGameId = gameId,
            romLoaded = _activeRomIdentity.value != null,
            layoutSupported = trust.mayReadLiveMemory && LibretroCoreCoordinator.isBagTrainerLayoutVerified(gameId, sha),
            profileName = _activeProfile.value.name,
            visual = SessionVisualSnapshot(
                romSha256 = sha,
                pack = pack,
                iconBindingGeneration = romIconCache.bindingGeneration()
            )
        )
    }

    data class GuideRenderSnapshot(
        val context: com.dualdex.guide.GuideLiveContext,
        val romSha256: String?,
        val profileName: String
    )

    fun guideRenderSnapshot(): GuideRenderSnapshot = synchronized(observationSessionLock) {
        val profile = _activeProfile.value
        val trust = _runtimeRomTrust.value
        val gameId = _activeGameId.value
        val sha = _activeRomIdentity.value?.sha256?.lowercase()
        val generationCurrent = lastObservedCoreGeneration == coreCoordinator.stateGeneration
        val card = if (generationCurrent) _trainerCardSnapshot.value else null
        val dex = if (generationCurrent) _pokedexSnapshot.value else null
        val party = if (generationCurrent) _playerParty.value else emptyList()
        val areaName = if (generationCurrent) _resolvedLocation.value?.name else null
        val partyDexIds = party.mapNotNull { mon ->
            if (!mon.isValid || mon.isEmpty || mon.isEgg || mon.species <= 0) {
                null
            } else if (gameId == 1 || gameId == 2) {
                com.dualdex.pokemon.RuntimeRomTableReader.GEN3_INTERNAL_TO_NATIONAL_DEX[mon.species]
            } else {
                mon.species
            }
        }.toSet()
        val seenIds = dex?.let { snap ->
            (1..snap.maxDexEntries).filterTo(LinkedHashSet()) { snap.isSeen(it) }
        }
        val caughtIds = dex?.let { snap ->
            (1..snap.maxDexEntries).filterTo(LinkedHashSet()) { snap.isCaught(it) }
        }
        GuideRenderSnapshot(
            context = com.dualdex.guide.GuideLiveContext(
                profileId = profile.id,
                gameId = gameId,
                isSupportedProfile = trust.exactRuntimeVerified && profile.isVerified,
                areaName = areaName,
                badgeBits = card?.badgeBits,
                badgeCount = card?.badgeCount,
                partyNationalDexIds = partyDexIds,
                seenDexIds = seenIds,
                caughtDexIds = caughtIds,
                spoilerSafe = true
            ),
            romSha256 = sha,
            profileName = profile.name
        )
    }

    /** Test-only direct read of the retained pack field without triggering getter reconciliation. */
    internal fun retainedGameDataPackForTest(): com.dualdex.pokemon.GameDataPack = _activeGameDataPack

    /**
     * Called under observationSessionLock whenever the core unloads or changes ROM bindings
     * so a retained [com.dualdex.pokemon.RuntimeRomDataPack] is dropped immediately while
     * same-ROM resets and save-state loads preserve the active hydrated pack.
     */
    private fun invalidateRetainedRuntimePackLocked(clearForUnloadOrMismatch: Boolean) {
        val current = _activeGameDataPack
        val refreshed = com.dualdex.pokemon.GameDataPackRegistry.getForProfile(
            _activeProfile.value,
            if (clearForUnloadOrMismatch) null else _activeRomIdentity.value?.sha256
        )
        if (current is com.dualdex.pokemon.RuntimeRomDataPack || refreshed !== current) {
            _activeGameDataPack = refreshed
        }
        activeGameDataPackRomBindingGeneration = coreCoordinator.romBindingGeneration
        activeGameDataPackRaRom = coreCoordinator.raRom.value
    }

    private val _playerLocation = MutableStateFlow<PlayerLocation?>(null)
    val playerLocation: StateFlow<PlayerLocation?> = _playerLocation.asStateFlow()

    private val _resolvedLocation = MutableStateFlow<RegionMapSection?>(null)
    val resolvedLocation: StateFlow<RegionMapSection?> = _resolvedLocation.asStateFlow()

    /**
     * Why [resolvedLocation] is null, when it is. Null means either "resolved" or
     * "not attempted yet"; [LocationUnavailableReason] lets the UI say something
     * true instead of showing a default location.
     */
    private val _locationUnavailableReason = MutableStateFlow<LocationUnavailableReason?>(null)
    val locationUnavailableReason: StateFlow<LocationUnavailableReason?> =
        _locationUnavailableReason.asStateFlow()

    /**
     * The map table selected from the active profile. This is the memory-layout
     * selection: it is never changed by which region the user is browsing.
     */
    private val _locationStrategy = MutableStateFlow(LocationStrategy.UNVERIFIED)
    private val unboundMapNames = UnboundMapNames()
    val locationStrategy: StateFlow<LocationStrategy> = _locationStrategy.asStateFlow()

    /**
     * Runtime H&S 2.0.5 challenge settings (issue #9). Observation state only: it never
     * authorizes a calculator capability by itself and carries no source defaults. Non-UNAVAILABLE
     * only while the running ROM is exactly trusted, because it is read inside the same
     * [RuntimeRomTrust.mayReadLiveMemory] gate as every other live observation.
     */
    private val _challengeSettings =
        MutableStateFlow<com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot?>(null)
    val challengeSettings: StateFlow<com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot?> =
        _challengeSettings.asStateFlow()

    private val _playerBattlerState = MutableStateFlow<BattlerRuntimeObservation?>(null)
    val playerBattlerState: StateFlow<BattlerRuntimeObservation?> = _playerBattlerState.asStateFlow()

    private val _hnsBattlers = MutableStateFlow<List<BattlerRuntimeObservation>>(emptyList())
    val hnsBattlers = _hnsBattlers.asStateFlow()
    private val _selectedHnsEnemyBattler = MutableStateFlow<Int?>(null)
    val selectedHnsEnemyBattler = _selectedHnsEnemyBattler.asStateFlow()

    fun selectHnsEnemyBattler(index: Int) {
        _selectedHnsEnemyBattler.value = index.takeIf { wanted -> _hnsBattlers.value.any {
            it.state.battlerIndex == wanted && it.state.doubles?.battlers?.getOrNull(wanted)?.position?.and(1) == 1
        } }
    }

    fun selectedHnsPlayerObservation(slot: Int): BattlerRuntimeObservation? =
        _hnsBattlers.value.singleOrNull { it.state.partySlot == slot &&
            it.state.doubles?.battlers?.getOrNull(it.state.battlerIndex ?: -1)?.position?.and(1) == 0 }

    fun selectedHnsEnemyObservation(): BattlerRuntimeObservation? = _selectedHnsEnemyBattler.value?.let { index ->
        _hnsBattlers.value.singleOrNull { it.state.battlerIndex == index }
    }

    private val _enemyBattlerState = MutableStateFlow<BattlerRuntimeObservation?>(null)
    val enemyBattlerState: StateFlow<BattlerRuntimeObservation?> = _enemyBattlerState.asStateFlow()

    private val _livePlayerBattler = MutableStateFlow<com.dualdex.pokemon.LiveBattlerSnapshot?>(null)
    val livePlayerBattler: StateFlow<com.dualdex.pokemon.LiveBattlerSnapshot?> = _livePlayerBattler.asStateFlow()

    private val _liveEnemyBattler = MutableStateFlow<com.dualdex.pokemon.LiveBattlerSnapshot?>(null)
    val liveEnemyBattler: StateFlow<com.dualdex.pokemon.LiveBattlerSnapshot?> = _liveEnemyBattler.asStateFlow()

    private val _nuzlockeState = MutableStateFlow<NuzlockeRunState?>(null)
    val nuzlockeState: StateFlow<NuzlockeRunState?> = _nuzlockeState.asStateFlow()

    private val _nuzlockePersistenceError = MutableStateFlow<String?>(null)
    val nuzlockePersistenceError: StateFlow<String?> = _nuzlockePersistenceError.asStateFlow()

    private val _trainerCardSnapshot = MutableStateFlow<com.dualdex.pokemon.TrainerCardSnapshot?>(null)
    val trainerCardSnapshot: StateFlow<com.dualdex.pokemon.TrainerCardSnapshot?> = _trainerCardSnapshot.asStateFlow()

    private val _bagSnapshot = MutableStateFlow<com.dualdex.pokemon.BagSnapshot?>(null)
    val bagSnapshot: StateFlow<com.dualdex.pokemon.BagSnapshot?> = _bagSnapshot.asStateFlow()

    private var nuzlockeWriteQueue: NuzlockeWriteQueue? = null
    private var nuzlockeErrorRevision = 0L
    @Volatile private var nuzlockeStore: NuzlockeStore? = nuzlockeStore
    private var nuzlockeTracker: NuzlockeTracker? = null
    /** Identifies this view model to [NuzlockeWriteQueue.claimRun], which must not retain it. */
    private val nuzlockeSession = Any()
    private val nuzlockeQueueListener: (String, Long, Result<Unit>) -> Unit = ::onNuzlockeWriteFinished

    /** In-memory battle log of the active Nuzlocke run; guarded by [observationSessionLock]. */
    private val battleChronicle = LiveBattleChronicleFeed { chronicleClock() }

    /**
     * Whether [_playerParty] is what the latest poll read. The screen keeps the last known party
     * through a failed read; an export must not present it as the current squad.
     */
    @Volatile private var playerPartyIsCurrent = false

    /** Wall clock of the battle log and the run tracker; tests replace it to compare whole exports. */
    internal var chronicleClock: () -> Long = System::currentTimeMillis

    /** Pending run-summary export; retained here so it survives activity recreation. */
    val chronicleExport = ChronicleExportTransfer()

    init {
        coreCoordinator.setInteractiveBattleControlsAllowed(_isInteractiveBattleControlsEnabled.value)
        nuzlockeStore?.let { store ->
            nuzlockeWriteQueue = NuzlockeWriteQueue.sharedFor(store).also {
                it.addWeakListener(nuzlockeQueueListener)
            }
        }
    }

    /**
     * Attaches a [NuzlockeStore] for per-ROM persistence. When [replace] is false, an already
     * attached store (e.g., one injected by a test or host) is preserved. If a ROM identity is
     * already active, its persisted state is loaded immediately.
     */
    fun attachNuzlockeStore(store: NuzlockeStore, replace: Boolean = false) {
        synchronized(observationSessionLock) {
            if (nuzlockeStore != null && !replace) return
            // Still goes to the store the run came from.
            interruptNuzlockeSessionLocked()
            nuzlockeStore = store
            nuzlockeWriteQueue = NuzlockeWriteQueue.sharedFor(store).also {
                it.addWeakListener(nuzlockeQueueListener)
            }
            val sha = _activeRomIdentity.value?.sha256?.takeIf { it.isNotBlank() }
            if (sha != null) {
                reloadNuzlockeForRomLocked(sha)
            }
        }
    }

    private fun ensureNuzlockeForRomLocked(romSha256: String?) {
        val normalized = romSha256?.trim()?.takeIf { it.isNotEmpty() }
        if (normalized == null) {
            clearNuzlockeSessionLocked()
            return
        }
        battleChronicle.bindRom(normalized)
        interruptNuzlockeSessionLocked()
        val current = nuzlockeTracker
        if (current != null && current.state.romSha256.equals(normalized, ignoreCase = true)) {
            _nuzlockeState.value = current.state
            return
        }
        reloadNuzlockeForRomLocked(normalized)
    }

    private fun reloadNuzlockeForRomLocked(romSha256: String) {
        val canonical = NuzlockeStore.canonicalSha256(romSha256) ?: romSha256.trim().lowercase()
        val store = nuzlockeStore
        val queue = nuzlockeWriteQueue ?: store?.let {
            NuzlockeWriteQueue.sharedFor(it).also { shared ->
                shared.addWeakListener(nuzlockeQueueListener)
                nuzlockeWriteQueue = shared
            }
        }
        val queueSnapshot = queue?.claimRun(canonical, nuzlockeSession)
        val loaded = (queueSnapshot?.state ?: store?.load(canonical))?.withLostBattlesPending()
            ?: NuzlockeRunState(romSha256 = canonical)
        val tracker = nuzlockeTracker
        if (tracker == null) {
            nuzlockeTracker = NuzlockeTracker(loaded) { chronicleClock() }
        } else {
            tracker.loadState(loaded)
        }
        _nuzlockePersistenceError.value = queueSnapshot?.lastError
        nuzlockeErrorRevision = queueSnapshot?.lastCompletedRevision ?: 0L
        _nuzlockeState.value = loaded
    }

    /**
     * Ends what the tracker and the battle log observed of the running session, e.g. on a core reset or
     * state load, and persists the encounter this leaves unresolved. The run itself goes on; see
     * [resetNuzlockeRun].
     *
     * Not persisted once another view model has opened the run, e.g. when this one is closed late: that
     * one already loaded the encounter as unresolved and may have changed or reset the run since.
     */
    private fun interruptNuzlockeSessionLocked() {
        battleChronicle.interrupt(SnapshotInvalidationReason.ROM_RESET)
        val tracker = nuzlockeTracker ?: return
        if (tracker.interruptSession()) publishAndEnqueueNuzlockeLocked(tracker.state, nuzlockeSession)
    }

    private fun clearNuzlockeSessionLocked() {
        interruptNuzlockeSessionLocked()
        nuzlockeTracker = null
        battleChronicle.bindRom(null)
        _nuzlockePersistenceError.value = null
        nuzlockeErrorRevision = 0L
        _nuzlockeState.value = null
    }

    private fun publishAndEnqueueNuzlockeLocked(updated: NuzlockeRunState, session: Any? = null) {
        _nuzlockeState.value = updated
        val store = nuzlockeStore ?: return
        val canonical = NuzlockeStore.canonicalSha256(updated.romSha256) ?: return
        val queue = nuzlockeWriteQueue ?: NuzlockeWriteQueue.sharedFor(store).also {
            it.addWeakListener(nuzlockeQueueListener)
            nuzlockeWriteQueue = it
        }
        queue.enqueueLatest(store, canonical, updated, session)
    }

    private fun onNuzlockeWriteFinished(romSha256: String, revision: Long, result: Result<Unit>) {
        synchronized(observationSessionLock) {
            val activeSha = _activeRomIdentity.value?.sha256?.let { NuzlockeStore.canonicalSha256(it) }
            if (activeSha != romSha256) return
            if (revision <= nuzlockeErrorRevision) return
            nuzlockeErrorRevision = revision
            _nuzlockePersistenceError.value = result.exceptionOrNull()?.let { err ->
                NuzlockeWriteQueue.formatError(err)
            }
        }
    }

    internal fun awaitNuzlockePersistence(timeoutMs: Long = 5000L): Boolean =
        nuzlockeWriteQueue?.awaitIdle(timeoutMs) ?: true

    private fun mutateNuzlocke(action: (NuzlockeTracker) -> Boolean) {
        synchronized(observationSessionLock) {
            val tracker = nuzlockeTracker ?: return
            if (!action(tracker)) return
            publishAndEnqueueNuzlockeLocked(tracker.state)
        }
    }

    fun setNuzlockeEnabled(enabled: Boolean) = mutateNuzlocke { tracker ->
        tracker.setEnabled(enabled).also { changed ->
            // Not left to the next poll: tracking may be back on by then.
            if (changed) battleChronicle.interrupt(SnapshotInvalidationReason.PROVIDER_DISCONNECT)
        }
    }

    fun setNuzlockeDupesClause(enabled: Boolean) = mutateNuzlocke { it.setDupesClause(enabled) }

    fun setNuzlockeLevelCap(levelCap: Int?) = mutateNuzlocke { it.setLevelCap(levelCap) }

    fun overrideNuzlockeEncounter(areaKey: String, outcome: EncounterOutcome) =
        mutateNuzlocke { it.overrideEncounterOutcome(areaKey, outcome) }

    fun reviveNuzlockeFallen(monKey: String) = mutateNuzlocke { it.reviveFallen(monKey) }

    fun resetNuzlockeRun() {
        // One critical section: a poll in between would log the old run's battle into the new run.
        synchronized(observationSessionLock) {
            battleChronicle.clear()
            mutateNuzlocke { it.resetRun() }
        }
    }

    /** One consistent view of the active run for the run-summary export; `null` without a run. */
    class ChronicleSource internal constructor(
        private val run: NuzlockeRunState,
        private val party: List<ParsedPokemon>?,
        private val profileTitle: String?,
        private val badgeCount: Int?,
        private val battleLog: BattleChronicleLog,
        private val pack: com.dualdex.pokemon.GameDataPack
    ) {
        fun report(isChampion: Boolean): RunChronicleReport = NuzlockeChronicleBuilder.build(
            run = run,
            party = party,
            profileTitle = profileTitle,
            badgeCount = badgeCount,
            isChampion = isChampion,
            battleLog = battleLog,
            speciesName = { pack.resolveSpeciesByRomSpeciesId(it).name }
        )
    }

    fun chronicleSource(): ChronicleSource? = synchronized(observationSessionLock) {
        val run = _nuzlockeState.value?.takeIf { it.enabled } ?: return null
        ChronicleSource(
            run = run,
            party = _playerParty.value.takeIf { playerPartyIsCurrent },
            // The profile name, not the library title: that one can be the user's own file name.
            profileTitle = _activeProfile.value.takeIf { it != RomHackProfile.UNSUPPORTED }?.name,
            badgeCount = _trainerCardSnapshot.value?.badgeCount,
            battleLog = battleChronicle.log(run.romSha256),
            pack = activeGameDataPack
        )
    }

    /**
     * Orders [stopPolling] against the commits of a poll that is already running, since cancelling
     * its coroutine cannot interrupt it. A poll publishes only under this lock and only while
     * [pollGeneration] is still the one it was started with. Always the innermost lock: core lock,
     * [observationSessionLock], then this one. Only in-memory state is touched under it: a poll reads
     * everything into a [PolledMemory] first, so stopping never waits for a memory reader.
     */
    private val pollCommitLock = Any()
    @Volatile private var pollGeneration = 0L
    private var pollingJob: Job? = null
    private var generationWatcherJob: Job? = null
    private val battlePresenceStabilizer = com.dualdex.battle.BattlePresenceStabilizer()

    private val playerPartyStabilizer = LiveObservationStabilizer()
    private val enemyPartyStabilizer = LiveObservationStabilizer()
    private val playerLocationStabilizer = LiveObservationStabilizer()

    fun selectTab(tab: CompanionTab) {
        _achievementsOpen.value = false
        _selectedTab.value = tab
        if (_runtimeRomTrust.value.mayReadLiveMemory) {
            if (tab == CompanionTab.POKEDEX || tab == CompanionTab.BAG || tab == CompanionTab.GUIDE) {
                refreshPokedex()
            }
            if (tab == CompanionTab.BAG || tab == CompanionTab.GUIDE) {
                refreshBagAndTrainerCard()
            }
        }
    }

    /**
     * Reads the live Trainer Card and Bag snapshots on demand under the core lock.
     * Fails closed to `null` if the active ROM is untrusted, unbound, or unsupported.
     */
    fun refreshBagAndTrainerCard() {
        val shouldAttempt = synchronized(observationSessionLock) {
            val allowed = _runtimeRomTrust.value.mayReadLiveMemory && _activeRomIdentity.value != null
            if (!allowed) {
                if (_trainerCardSnapshot.value != null) _trainerCardSnapshot.value = null
                if (_bagSnapshot.value != null) _bagSnapshot.value = null
            }
            allowed
        }
        if (!shouldAttempt) return
        scope.launch {
            refreshBagAndTrainerCardSync()
        }
    }

    internal fun refreshBagAndTrainerCardSync() {
        val coordinator = coreCoordinator
        val (revision, identity, trust) = synchronized(observationSessionLock) {
            Triple(observationSessionRevision, _activeRomIdentity.value, _runtimeRomTrust.value)
        }
        if (!trust.mayReadLiveMemory || identity == null) {
            synchronized(observationSessionLock) {
                if (revision == observationSessionRevision) {
                    if (_trainerCardSnapshot.value != null) _trainerCardSnapshot.value = null
                    if (_bagSnapshot.value != null) _bagSnapshot.value = null
                }
            }
            return
        }
        try {
            coordinator.executeExclusive(50L) {
                synchronized(observationSessionLock) {
                    if (revision != observationSessionRevision ||
                        trust != _runtimeRomTrust.value ||
                        identity != _activeRomIdentity.value
                    ) {
                        return@executeExclusive
                    }
                    val loaded = coordinator.loadedRomSnapshotLocked()
                    if (loaded.status != LoadedRomStatus.BOUND ||
                        !loaded.sha256.equals(identity.sha256, ignoreCase = true) ||
                        !loaded.sha256.equals(trust.activeRomSha256, ignoreCase = true)
                    ) {
                        invalidateMismatchedLoadedSessionLocked(loaded.coreGeneration)
                        return@executeExclusive
                    }
                    if (lastObservedCoreGeneration != loaded.coreGeneration) {
                        observationSessionRevision++
                        clearLiveMemoryObservationsLocked(keepPcBoxRequestFor = loaded.coreGeneration)
                        lastObservedCoreGeneration = loaded.coreGeneration
                    }
                    val gid = _activeGameId.value
                    val nextCard = coordinator.readTrainerCard(gid, trust)
                    if (nextCard != _trainerCardSnapshot.value) _trainerCardSnapshot.value = nextCard
                    val nextBag = coordinator.readBag(gid, trust)
                    if (nextBag != _bagSnapshot.value) _bagSnapshot.value = nextBag
                }
            }
        } catch (_: LibretroCoreCoordinator.LockTimeoutException) {
            // Retain last valid observation for this session; cleared on session change.
        }
    }

    /**
     * Reads the live Pokédex snapshot on demand under the core lock.
     * Fails closed to `null` if the active ROM is untrusted, unbound, or unsupported.
     */
    fun refreshPokedex() {
        val shouldAttempt = synchronized(observationSessionLock) {
            val allowed = _runtimeRomTrust.value.mayReadLiveMemory && _activeRomIdentity.value != null
            if (!allowed && _pokedexSnapshot.value != null) {
                _pokedexSnapshot.value = null
            }
            allowed
        }
        if (!shouldAttempt) {
            return
        }
        scope.launch {
            refreshPokedexSync()
        }
    }

    internal fun refreshPokedexSync(): PokedexSnapshot? {
        val coordinator = coreCoordinator
        val (revision, identity, trust) = synchronized(observationSessionLock) {
            Triple(observationSessionRevision, _activeRomIdentity.value, _runtimeRomTrust.value)
        }
        if (!trust.mayReadLiveMemory || identity == null) {
            synchronized(observationSessionLock) {
                if (revision == observationSessionRevision && _pokedexSnapshot.value != null) {
                    _pokedexSnapshot.value = null
                }
            }
            return null
        }
        return try {
            coordinator.executeExclusive(50L) {
                synchronized(observationSessionLock) {
                    if (revision != observationSessionRevision ||
                        trust != _runtimeRomTrust.value ||
                        identity != _activeRomIdentity.value
                    ) {
                        return@executeExclusive _pokedexSnapshot.value
                    }
                    val loaded = coordinator.loadedRomSnapshotLocked()
                    if (loaded.status != LoadedRomStatus.BOUND ||
                        !loaded.sha256.equals(identity.sha256, ignoreCase = true) ||
                        !loaded.sha256.equals(trust.activeRomSha256, ignoreCase = true)
                    ) {
                        invalidateMismatchedLoadedSessionLocked(loaded.coreGeneration)
                        return@executeExclusive null
                    }
                    if (lastObservedCoreGeneration != loaded.coreGeneration) {
                        observationSessionRevision++
                        clearLiveMemoryObservationsLocked(keepPcBoxRequestFor = loaded.coreGeneration)
                        lastObservedCoreGeneration = loaded.coreGeneration
                    }
                    val snap = coordinator.readPokedex(_activeGameId.value, trust)
                    if (snap != _pokedexSnapshot.value) {
                        _pokedexSnapshot.value = snap
                    }
                    snap
                }
            }
        } catch (_: LibretroCoreCoordinator.LockTimeoutException) {
            _pokedexSnapshot.value
        }
    }

    /** Test/UI injection seam for Pokédex snapshots. */
    fun updatePokedexSnapshot(snapshot: PokedexSnapshot?) {
        synchronized(observationSessionLock) {
            val currentCoreGen = coreCoordinator.stateGeneration
            if (lastObservedCoreGeneration != currentCoreGen) {
                observationSessionRevision++
                clearLiveMemoryObservationsLocked(keepPcBoxRequestFor = currentCoreGen)
                lastObservedCoreGeneration = currentCoreGen
            }
            _pokedexSnapshot.value = snapshot
        }
    }

    fun setScannedRoms(roms: List<RomItem>) {
        _scannedRoms.value = roms
    }

    fun selectMember(index: Int) {
        if (index in 0..5) {
            _selectedMemberIndex.value = index
        }
    }

    /** Test hook invoked after queuing [pcBoxRequest] and before acquiring the core lock. */
    @Volatile
    internal var onBeforePcBoxExecuteForTest: (() -> Unit)? = null

    /** Take a single observation after opening the viewer or requesting another box. */
    fun refreshPcBox(boxIndex: Int = PcBoxSnapshot.CURRENT_BOX) {
        val coordinator = coreCoordinator
        val request = synchronized(observationSessionLock) {
            if (!_runtimeRomTrust.value.mayReadLiveMemory || _activeRomIdentity.value == null) return
            _pcBoxSnapshot.value = PcBoxSnapshot.unavailable(PcBoxAvailability.LOADING)
            PcBoxRequest(coordinator.stateGeneration).also { pcBoxRequest = it }
        }
        scope.launch {
            try {
                onBeforePcBoxExecuteForTest?.invoke()
                coordinator.executeExclusive(50L) {
                    synchronized(observationSessionLock) {
                        if (pcBoxRequest !== request) return@executeExclusive
                        if (coordinator !== coreCoordinator) {
                            pcBoxRequest = null
                            _pcBoxSnapshot.value = PcBoxSnapshot.unavailable(PcBoxAvailability.IDLE)
                            return@executeExclusive
                        }
                        val loaded = coordinator.loadedRomSnapshotLocked()
                        val identity = _activeRomIdentity.value
                        val trust = _runtimeRomTrust.value
                        val romMatches = loaded.status == LoadedRomStatus.BOUND &&
                            identity != null &&
                            trust.mayReadLiveMemory &&
                            loaded.sha256.equals(identity.sha256, ignoreCase = true) &&
                            loaded.sha256.equals(trust.activeRomSha256, ignoreCase = true)
                        _pcBoxSnapshot.value = when {
                            !romMatches -> {
                                invalidateMismatchedLoadedSessionLocked(loaded.coreGeneration)
                                PcBoxSnapshot.unavailable()
                            }
                            loaded.coreGeneration != request.coreGeneration -> {
                                // Stale box request queued before a same-ROM reset or save-state
                                // load: reject the box read without evicting the hydrated pack.
                                PcBoxSnapshot.unavailable()
                            }
                            else -> coordinator.readPcBoxFromCore(_activeGameId.value, boxIndex)
                        }
                        pcBoxRequest = null
                    }
                }
            } catch (_: LibretroCoreCoordinator.LockTimeoutException) {
                synchronized(observationSessionLock) {
                    if (pcBoxRequest === request) {
                        pcBoxRequest = null
                        _pcBoxSnapshot.value = PcBoxSnapshot.unavailable(PcBoxAvailability.UNREADABLE)
                    }
                }
            }
        }
    }

    fun sendPcBoxToCalc(snapshot: PcBoxSnapshot, slot: PcBoxSlot) {
        synchronized(observationSessionLock) {
            if (snapshot !== _pcBoxSnapshot.value || lastObservedCoreGeneration != coreCoordinator.stateGeneration ||
                !_runtimeRomTrust.value.mayReadLiveMemory ||
                snapshot.slots.getOrNull(slot.index) != slot || !slot.canSendToCalc
            ) return
            _pcBoxCalcAttacker.value = slot
            selectTab(CompanionTab.CALC)
        }
    }

    fun clearPcBoxCalcAttacker() {
        _pcBoxCalcAttacker.value = null
    }

    /**
     * Re-derive the active location strategy from the typed profile.
     *
     * A strategy change invalidates every live observation first, so a location
     * read with the previous game's map table can never be presented under the
     * new game. This is the only place the strategy changes.
     */
    private fun publishLocationStrategy() {
        val next = LocationStrategy.forProfile(_activeProfile.value)
        if (_locationStrategy.value != next) {
            clearLiveMemoryObservations()
            _locationStrategy.value = next
        }
    }

    fun setRomInfo(gameId: Int, romTitle: String, profile: RomHackProfile? = null) {
        synchronized(observationSessionLock) {
            unboundMapNames.reset()
            romIconCache.clear()
            clearRegionMapSessionLocked()
            observationSessionRevision++
            _activeGameId.value = gameId
            _activeRomTitle.value = romTitle
            _activeRomHeaderTitle.value = null
            if (profile != null) {
                _activeProfile.value = profile
                _activeGameId.value = profile.gameId
            }
            // No compatibility evidence was supplied, so live memory stays disabled.
            _runtimeRomTrust.value = RuntimeRomTrust()
            publishGameDataPackLocked()
            publishLocationStrategy()
            clearLiveMemoryObservationsLocked()
        }
    }

    fun setRomIdentity(identity: RomIdentity?) {
        synchronized(observationSessionLock) {
            unboundMapNames.reset()
            romIconCache.clear()
            clearRegionMapSessionLocked()
            observationSessionRevision++
            _activeRomIdentity.value = identity
            _activeRomTitle.value = identity?.displayName.orEmpty()
            _activeRomHeaderTitle.value = null
            _runtimeRomTrust.value = RuntimeRomTrust()
            if (identity == null) {
                _activeProfile.value = RomHackProfile.UNSUPPORTED
                _activeGameId.value = 0
            }
            publishGameDataPackLocked()
            publishLocationStrategy()
            clearLiveMemoryObservationsLocked()
            ensureNuzlockeForRomLocked(identity?.sha256)
        }
    }

    /**
     * Publishes a completed ROM switch. Observations are cleared, the new [GameDataPack] is
     * installed, and [romIconCache] is bound BEFORE `_activeRomIdentity` is published so no UI
     * observer can render fallback icons with the previous pack or stale observations during
     * transition.
     */
    fun setRomSession(
        compatibility: RomCompatibility,
        identity: RomIdentity,
        iconRomBytes: ByteArray? = null,
        iconTableSpec: com.dualdex.pokemon.RomIconTableSpec? = null,
        headerTitle: String? = null,
        regionMapRomBytes: ByteArray? = null,
        regionMapSpecs: Map<RegionId, com.dualdex.pokemon.RegionMapGraphicsSpec> = emptyMap()
    ) {
        synchronized(observationSessionLock) {
            unboundMapNames.reset()
            observationSessionRevision++
            clearLiveMemoryObservationsLocked()

            _activeProfile.value = compatibility.profile
            _activeGameId.value = compatibility.profile.gameId
            publishGameDataPackLocked(compatibility.profile, identity.sha256)
            if (iconRomBytes != null && iconTableSpec != null) {
                romIconCache.bindRom(identity.sha256, iconRomBytes, iconTableSpec)
            } else {
                romIconCache.bindRom(identity.sha256, null, null)
            }
            // Fail closed: bytes are retained only when a verified spec exists; otherwise the
            // procedural vector map is used and no ROM reference is held for the map.
            if (regionMapRomBytes != null && regionMapSpecs.isNotEmpty()) {
                activeRegionMapSpecs = regionMapSpecs.toMap()
                romRegionMapCache.bindRom(identity.sha256, regionMapRomBytes)
            } else {
                clearRegionMapSessionLocked()
                romRegionMapCache.bindRom(identity.sha256, null)
            }
            _activeRomTitle.value = identity.displayName
            _activeRomHeaderTitle.value = headerTitle?.trim()?.takeIf { it.isNotEmpty() }
            _runtimeRomTrust.value = RuntimeRomTrust.from(compatibility, identity.sha256)
            _activeRomIdentity.value = identity

            // The strategy follows the newly published profile, and publishing it
            // drops observations taken under the previous one.
            publishLocationStrategy()
            ensureNuzlockeForRomLocked(identity.sha256)

            // A ROM that is not exactly verified never authorizes memory parsing.
            if (!_runtimeRomTrust.value.mayReadLiveMemory) {
                clearLiveMemoryObservationsLocked()
            }
        }
    }

    private fun clearRegionMapSessionLocked() {
        activeRegionMapSpecs = emptyMap()
        romRegionMapCache.clear()
    }

    /**
     * Region-map backdrop decoded from the active ROM for [region], or `null` (procedural vector
     * fallback) when no verified spec exists, decoding fails, or no ROM session is active.
     */
    fun regionMapBackdrop(region: RegionId): com.dualdex.pokemon.DecodedRegionMap? =
        synchronized(observationSessionLock) {
            val sha = _activeRomIdentity.value?.sha256 ?: return null
            val spec = activeRegionMapSpecs[region] ?: return null
            romRegionMapCache.getMap(sha, spec, romRegionMapCache.bindingGeneration())
        }

    internal fun observedCoreGeneration(): Long? = synchronized(observationSessionLock) {
        lastObservedCoreGeneration
    }

    internal fun startGenerationWatcherOnlyForTest() {
        if (generationWatcherJob?.isActive == true) return
        generationWatcherJob = scope.launch {
            coreCoordinator.stateGenerationFlow.collect { generation ->
                synchronized(observationSessionLock) {
                    if (lastObservedCoreGeneration != generation) {
                        observationSessionRevision++
                        clearLiveMemoryObservationsLocked(keepPcBoxRequestFor = generation)
                        lastObservedCoreGeneration = generation
                        val romUnloadedOrSwitched =
                            coreCoordinator.romBindingGeneration != activeGameDataPackRomBindingGeneration ||
                                coreCoordinator.raRom.value !== activeGameDataPackRaRom
                        if (romUnloadedOrSwitched) {
                            invalidateRetainedRuntimePackLocked(clearForUnloadOrMismatch = true)
                        }
                    }
                }
            }
        }
    }

    /**
     * Enters the clean "no ROM" state: identity, trust, and all live observations are dropped.
     * Used after a failed load that already tore the previous session down.
     */
    fun clearRomSession() {
        synchronized(observationSessionLock) {
            unboundMapNames.reset()
            observationSessionRevision++
            clearLiveMemoryObservationsLocked()
            battlePresenceStabilizer.reset()
            _activeProfile.value = RomHackProfile.UNSUPPORTED
            _activeGameId.value = 0
            publishGameDataPackLocked(RomHackProfile.UNSUPPORTED, null)
            romIconCache.clear()
            clearRegionMapSessionLocked()
            _runtimeRomTrust.value = RuntimeRomTrust()
            _activeRomTitle.value = ""
            _activeRomHeaderTitle.value = null
            _activeRomIdentity.value = null
            publishLocationStrategy()
            clearNuzlockeSessionLocked()
        }
    }

    fun setProfile(profile: RomHackProfile) {
        synchronized(observationSessionLock) {
            unboundMapNames.reset()
            romIconCache.clear()
            clearRegionMapSessionLocked()
            observationSessionRevision++
            _activeProfile.value = profile
            _activeGameId.value = profile.gameId
            _activeRomTitle.value = profile.name
            _activeRomHeaderTitle.value = null
            _runtimeRomTrust.value = RuntimeRomTrust()
            publishGameDataPackLocked()
            publishLocationStrategy()
            clearLiveMemoryObservationsLocked()
        }
    }

    fun startPolling(intervalMs: Long = 200L) {
        synchronized(pollCommitLock) {
            if (pollingJob?.isActive == true) return

            startGenerationWatcherOnlyForTest()

            val generation = pollGeneration
            pollingJob = scope.launch(Dispatchers.IO) {
                while (isActive) {
                    try {
                        // Universal capability gate: without an exact-verified ROM the poller must not
                        // invoke a single profile-dependent reader. Whatever was observed earlier is
                        // invalidated immediately rather than left on screen as stale data.
                        pollTick(generation)
                    } catch (e: Throwable) {
                        android.util.Log.e("DualDex_Companion", "Error in memory poller: ${e.message}", e)
                    }
                    delay(intervalMs)
                }
            }
        }
    }

    /** Runs [block] unless polling was stopped since [generation]; false if it was. */
    private inline fun commitPoll(generation: Long, block: () -> Unit): Boolean =
        synchronized(pollCommitLock) {
            if (generation != pollGeneration) return@synchronized false
            block()
            true
        }

    /**
     * Executes one polling step synchronously without delay.
     * Useful for deterministic testing of the compatibility gate and stabilizers.
     *
     * @param generation the [pollGeneration] this poll belongs to; nothing is published once it is over.
     */
    internal fun pollTick(generation: Long = pollGeneration) {
        val (revision, identity, trust) = synchronized(observationSessionLock) {
            Triple(observationSessionRevision, _activeRomIdentity.value, _runtimeRomTrust.value)
        }
        if (!trust.mayReadLiveMemory || identity == null) {
            synchronized(observationSessionLock) {
                commitPoll(generation) {
                    if (revision == observationSessionRevision) clearLiveMemoryObservationsLocked()
                }
            }
            return
        }

        try {
            // One core transaction makes every native observation belong to one runtime
            // generation. The timeout bounds lock acquisition only, not transaction duration.
            coreCoordinator.executeExclusive(50L) {
                synchronized(observationSessionLock) {
                    val loaded = coreCoordinator.loadedRomSnapshotLocked()
                    val admitted = commitPoll(generation) {
                        if (revision != observationSessionRevision ||
                            trust != _runtimeRomTrust.value || identity != _activeRomIdentity.value
                        ) return@executeExclusive

                        if (loaded.status != LoadedRomStatus.BOUND ||
                            !loaded.sha256.equals(identity.sha256, ignoreCase = true) ||
                            !loaded.sha256.equals(trust.activeRomSha256, ignoreCase = true)
                        ) {
                            invalidateMismatchedLoadedSessionLocked(loaded.coreGeneration)
                            return@executeExclusive
                        }

                        if (lastObservedCoreGeneration != loaded.coreGeneration) {
                            observationSessionRevision++
                            clearLiveMemoryObservationsLocked(keepPcBoxRequestFor = loaded.coreGeneration)
                            lastObservedCoreGeneration = loaded.coreGeneration
                        }
                        // Always reconcile the active pack once the loaded ROM is verified as BOUND
                        // with a matching hash so same-ROM resets, save-state loads, or watcher races
                        // never strand a verified session on static fallback data.
                        invalidateRetainedRuntimePackLocked(clearForUnloadOrMismatch = false)
                        val token = SessionObservationToken(
                            romSha256 = loaded.sha256!!,
                            coreGeneration = loaded.coreGeneration,
                            sessionRevision = observationSessionRevision,
                            compatibility = trust
                        )
                        // The token remains valid through the complete reader/transformation/
                        // publication batch because both core and session owners stay locked.
                        check(token.coreGeneration == coreCoordinator.stateGeneration)
                    }
                    if (admitted) pollVerifiedRomMemory(generation)
                }
            }
        } catch (_: LibretroCoreCoordinator.LockTimeoutException) {
            // No observation was admitted; retain only the stabilizer's same-session behavior.
        }
    }

    /** Caller holds the core lock, then [observationSessionLock]. */
    private fun invalidateMismatchedLoadedSessionLocked(generation: Long) {
        playerPartyIsCurrent = false
        invalidateRetainedRuntimePackLocked(clearForUnloadOrMismatch = true)
        if (lastObservedCoreGeneration != generation) {
            unboundMapNames.reset()
            observationSessionRevision++
            clearLiveMemoryObservationsLocked(keepPcBoxRequestFor = generation)
            lastObservedCoreGeneration = generation
        }
    }

    internal fun sanitizeRoweParty(
        rawParty: Array<out ParsedPokemon?>?,
        pack: com.dualdex.pokemon.GameDataPack = activeGameDataPack
    ): List<ParsedPokemon> {
        if (rawParty == null) return emptyList()
        val result = ArrayList<ParsedPokemon>(rawParty.size)
        for (member in rawParty) {
            if (member == null || member.isEmpty || !member.isValid) {
                return emptyList()
            }
            val normalized = resolveRoweMemberForm(member, pack)
            if (normalized.rawForm == 0 && normalized.species <= 0) {
                return emptyList()
            }
            result.add(normalized)
        }
        return result
    }

    internal fun resolveRoweMemberForm(
        member: ParsedPokemon,
        pack: com.dualdex.pokemon.GameDataPack = activeGameDataPack
    ): ParsedPokemon {
        if (member.rawForm == 0) return member
        val resolvedSpecies = pack.resolveFormSpecies(member.rawSpecies, member.rawForm)
            ?.takeIf { it > 0 && pack.getSpecies(it) != null }
        return if (resolvedSpecies != null) {
            member.copy(species = resolvedSpecies, rawSpecies = member.rawSpecies, rawForm = member.rawForm)
        } else {
            // Keep unverified alternate forms explicitly unresolved (species = 0) instead of
            // silently mislabeling them as form 0 (rawSpecies) or publishing an unvalidated target.
            member.copy(species = 0, rawSpecies = member.rawSpecies, rawForm = member.rawForm)
        }
    }

    /**
     * Everything one poll read, before any of it is published. Values the poll had no reason to read
     * are `null` or empty; [selectedTab] is the tab the on-demand reads were made for.
     */
    private class PolledMemory(
        val gameId: Int,
        val party: Array<out ParsedPokemon?>?,
        val enemyParty: Array<out ParsedPokemon?>?,
        val presence: com.dualdex.battle.BattlePresence,
        val battle: PolledBattle?,
        val location: PlayerLocation?,
        val unboundMapNames: Map<Int, String>,
        val challengeSettings: com.dualdex.pokemon.hns.HnsChallengeSettingsSnapshot,
        val battlers: PolledBattlers?,
        val selectedTab: CompanionTab,
        val pokedex: PokedexSnapshot?,
        val trainerCard: com.dualdex.pokemon.TrainerCardSnapshot?,
        val bag: com.dualdex.pokemon.BagSnapshot?
    )

    /** Read only while in battle. */
    private class PolledBattle(
        val activePlayerSlot: Int,
        val activeEnemy: com.dualdex.battle.ActiveEnemyResolution,
        val playerStages: IntArray?,
        val enemyStages: IntArray?,
        val uiSnapshot: com.dualdex.battle.BattleUiSnapshot?,
        val vanillaIsWild: Boolean,
        /** From the battle-type flags; `UNKNOWN` without a run to track. */
        val flaggedKind: NuzlockeBattleKind
    )

    /** Read only where the battle layout is verified. */
    private class PolledBattlers(
        val hns: List<com.dualdex.pokemon.hns.HnsBattlerRuntimeState>,
        val player: com.dualdex.pokemon.hns.HnsBattlerRuntimeState,
        val enemy: com.dualdex.pokemon.hns.HnsBattlerRuntimeState,
        val livePlayer: com.dualdex.pokemon.LiveBattlerSnapshot?,
        val liveEnemy: com.dualdex.pokemon.LiveBattlerSnapshot?
    )

    /**
     * Reads profile-dependent memory. Only reachable while [RuntimeRomTrust.mayReadLiveMemory] holds,
     * so every offset used here belongs to the verified layout of the running ROM.
     */
    private fun pollVerifiedRomMemory(generation: Long) {
        playerPartyIsCurrent = false
        val gameId = _activeGameId.value
        val party: Array<out ParsedPokemon?>? = coreCoordinator.readPartyFromCore(gameId)
        // Polling may be stopped during any of these reads, and then nothing is published any more.
        if (gameId == ROWE_2_1_9_1_GAME_ID) {
            commitPoll(generation) { publishRoweParty(party) }
        } else {
            val memory = readPolledMemory(gameId, party)
            commitPoll(generation) { publishPolledMemory(memory) }
        }
    }

    /**
     * Every memory read of a poll after the party. Publishes nothing and must not be called under
     * [pollCommitLock], because a reader may block.
     */
    private fun readPolledMemory(gameId: Int, party: Array<out ParsedPokemon?>?): PolledMemory {
        val trust = _runtimeRomTrust.value
        // Battle-derived reads are gated one level below mayReadLiveMemory. An exact hash proves
        // WHICH build is running; it does not prove that the configured `battle_mons_offset` is that
        // build's address. Where the profile cannot assert the latter (see
        // RomHackProfile.battleStateReadVerified), the battle globals are not dereferenced at all,
        // while the structurally-proven party and location reads continue.
        val battleStateReadable = trust.mayReadBattleState
        val enemyParty = if (battleStateReadable) coreCoordinator.readEnemyPartyFromCore(gameId) else null
        val presence = if (battleStateReadable) {
            com.dualdex.battle.BattlePresence.fromNativeCode(coreCoordinator.readBattlePresence(gameId))
        } else {
            // Not "no battle": the question cannot be answered from this layout, so the answer is
            // withheld rather than defaulted, and nothing battle-derived is published from it.
            com.dualdex.battle.BattlePresence.UNKNOWN
        }
        val battle = if (battlePresenceStabilizer.preview(presence)) readPolledBattle(gameId, trust) else null

        val location = coreCoordinator.readPlayerLocation(gameId)
        val mapNames = if (location != null && location.isValid && location != _playerLocation.value) {
            readUnboundMapNames()
        } else {
            emptyMap()
        }
        val challengeSettings = coreCoordinator.readChallengeSettings(gameId)
        val battlers = if (battleStateReadable) readPolledBattlers(gameId) else null

        // Live Pokédex, Bag, & Trainer Card: read strictly on demand while those tabs are active
        // (zero overhead on Party/Battle/Map/Home tabs).
        val tab = _selectedTab.value
        val showsCard = tab == CompanionTab.BAG || tab == CompanionTab.GUIDE
        return PolledMemory(
            gameId = gameId,
            party = party,
            enemyParty = enemyParty,
            presence = presence,
            battle = battle,
            location = location,
            unboundMapNames = mapNames,
            challengeSettings = challengeSettings,
            battlers = battlers,
            selectedTab = tab,
            pokedex = if (showsCard || tab == CompanionTab.POKEDEX) coreCoordinator.readPokedex(gameId, trust) else null,
            trainerCard = if (showsCard) coreCoordinator.readTrainerCard(gameId, trust) else null,
            bag = if (tab == CompanionTab.BAG) coreCoordinator.readBag(gameId, trust) else null
        )
    }

    private fun readPolledBattle(gameId: Int, trust: RuntimeRomTrust): PolledBattle {
        val loadedSha = _activeRomIdentity.value?.sha256
        return PolledBattle(
            activePlayerSlot = coreCoordinator.getActiveBattlerSlot(gameId),
            activeEnemy = coreCoordinator.resolveActiveEnemy(gameId),
            playerStages = coreCoordinator.readBattleStatStages(gameId, 0),
            enemyStages = coreCoordinator.readBattleStatStages(gameId, 1),
            uiSnapshot = readBattleUiSnapshot(inBattle = true),
            vanillaIsWild = loadedSha != null && isVanillaGen3Verified(_activeProfile.value, trust) &&
                vanillaWildBattleProvider?.invoke(gameId, loadedSha) == true,
            flaggedKind = if (trust.mayReadBattleState && nuzlockeTracker?.state?.enabled == true) {
                readVerifiedBattleKind(gameId, trust.activeRomSha256)
            } else {
                NuzlockeBattleKind.UNKNOWN
            }
        )
    }

    private fun readPolledBattlers(gameId: Int): PolledBattlers {
        fun live(role: Int) = if (gameId == HNS_GAME_ID) null else coreCoordinator.readLiveBattlerState(gameId, role)
        return PolledBattlers(
            hns = coreCoordinator.readHnsBattlers(gameId),
            player = coreCoordinator.readBattlerRuntimeState(gameId, com.dualdex.pokemon.hns.HnsBattlerRole.PLAYER),
            enemy = coreCoordinator.readBattlerRuntimeState(gameId, com.dualdex.pokemon.hns.HnsBattlerRole.OPPONENT),
            livePlayer = live(com.dualdex.pokemon.LiveBattlerSnapshot.ROLE_PLAYER),
            liveEnemy = live(com.dualdex.pokemon.LiveBattlerSnapshot.ROLE_OPPONENT)
        )
    }

    private fun publishRoweParty(playerPartyRaw: Array<out ParsedPokemon?>?) {
        // R.O.W.E. v2.1.9.1 Experimental (gameId = 10): strictly player-party-only.
        // Never invoke enemy, battle, location, or H&S challenge readers; distinguish valid empty
        // party (emptyArray -> publish empty immediately) from failed/incoherent read (null or
        // null/invalid element -> clear immediately without retaining stale party state).
        val nextParty = sanitizeRoweParty(playerPartyRaw, activeGameDataPack)
        if (nextParty != _playerParty.value) {
            _playerParty.value = nextParty
        }
        playerPartyIsCurrent = nextParty.isNotEmpty()
        if (nextParty.isEmpty() && _selectedMemberIndex.value != 0) {
            _selectedMemberIndex.value = 0
        } else if (_selectedMemberIndex.value !in nextParty.indices && nextParty.isNotEmpty()) {
            _selectedMemberIndex.value = 0
        }
        if (_enemyParty.value.isNotEmpty()) _enemyParty.value = emptyList()
        _battlePresence.value = com.dualdex.battle.BattlePresence.UNKNOWN
        if (_isInBattle.value) updateCoverageBattlePresence(false)
        if (_activeEnemyMemberIndex.value != -1) _activeEnemyMemberIndex.value = -1
        if (_activeEnemyResolution.value != com.dualdex.battle.ActiveEnemyResolution()) {
            _activeEnemyResolution.value = com.dualdex.battle.ActiveEnemyResolution()
        }
        _activePlayerBattlerIndex.value = -1
        _playerStatStages.value = null
        _enemyStatStages.value = null
        _battleUiSnapshot.value = com.dualdex.battle.BattleUiSnapshot()
        if (_playerBattlerState.value != null) _playerBattlerState.value = null
        if (_enemyBattlerState.value != null) _enemyBattlerState.value = null
        if (_livePlayerBattler.value != null) _livePlayerBattler.value = null
        if (_liveEnemyBattler.value != null) _liveEnemyBattler.value = null
        if (_hnsBattlers.value.isNotEmpty()) _hnsBattlers.value = emptyList()
        if (_selectedHnsEnemyBattler.value != null) _selectedHnsEnemyBattler.value = null
        if (_challengeSettings.value != null) _challengeSettings.value = null
    }

    /** Publishes one poll. The caller holds [pollCommitLock], so nothing here may read memory. */
    private fun publishPolledMemory(memory: PolledMemory) {
        val gameId = memory.gameId
        val playerPartyRaw = memory.party
        val enemyPartyRaw = memory.enemyParty
        val presence = memory.presence
        val freshParty = playerPartyRaw
            ?.filterNotNull()
            ?.filter { !it.isEmpty && it.isValid }
            ?.takeIf { it.isNotEmpty() }
        var partyGone = false
        if (!freshParty.isNullOrEmpty()) {
            playerPartyStabilizer.onValidRead()
            if (freshParty != _playerParty.value) {
                _playerParty.value = freshParty
            }
            playerPartyIsCurrent = true
        } else if (playerPartyStabilizer.onInvalidRead() == LiveObservationDecision.CLEAR) {
            partyGone = playerPartyRaw?.all { it == null || it.isEmpty } == true
            // Player party previously kept stale members here; sustained invalid reads must clear it.
            if (_playerParty.value.isNotEmpty()) {
                _playerParty.value = emptyList()
            }
            if (_selectedMemberIndex.value != 0) {
                _selectedMemberIndex.value = 0
            }
        }

        if (enemyPartyRaw == null) {
            // A failed read is not evidence that the battle ended: debounce it.
            if (enemyPartyStabilizer.onInvalidRead() == LiveObservationDecision.CLEAR &&
                _enemyParty.value.isNotEmpty()
            ) {
                _enemyParty.value = emptyList()
            }
        } else {
            enemyPartyStabilizer.onValidRead()
            publishEnemyPartySlots(enemyPartyRaw.asList())
        }

        _battlePresence.value = presence
        val inBattle = battlePresenceStabilizer.update(presence)
        var freshUiState = com.dualdex.battle.BattleUiState.UNKNOWN
        if (inBattle != _isInBattle.value) {
            updateCoverageBattlePresence(inBattle)
        }
        val battle = memory.battle
        if (battle != null) {
            val activeSlot = battle.activePlayerSlot
            if (activeSlot in _playerParty.value.indices) {
                _activePlayerBattlerIndex.value = activeSlot
            } else {
                _activePlayerBattlerIndex.value = -1
            }
            // The opponent comes from authoritative battler state only. A fainted-but-not-yet-
            // replaced opponent is a transition: the slot is withheld until the announcement
            // resolves, which is a temporary UNKNOWN rather than the previous enemy.
            val enemyResolution = battle.activeEnemy
            val resolvedSlot = enemyResolution.partySlot
                ?.takeIf { !enemyResolution.isFainted && _enemyParty.value.getOrNull(it) != null }
                ?: -1
            if (resolvedSlot != _activeEnemyMemberIndex.value) {
                _activeEnemyMemberIndex.value = resolvedSlot
            }
            val publicResolution =
                if (resolvedSlot < 0 && enemyResolution.state == com.dualdex.battle.ActiveEnemyState.SLOT) {
                    enemyResolution.copy(
                        state = com.dualdex.battle.ActiveEnemyState.UNKNOWN,
                        partySlot = null
                    )
                } else {
                    enemyResolution
                }
            if (publicResolution != _activeEnemyResolution.value) {
                _activeEnemyResolution.value = publicResolution
            }

            _playerStatStages.value = com.dualdex.battle.StatStages.fromRawArray(battle.playerStages)
            _enemyStatStages.value = com.dualdex.battle.StatStages.fromRawArray(battle.enemyStages)

            battle.uiSnapshot?.let {
                _battleUiSnapshot.value = it
                freshUiState = it.state
            }
            _vanillaIsWildBattle.value = battle.vanillaIsWild
        } else {
            _vanillaIsWildBattle.value = false
            if (_activeEnemyMemberIndex.value != -1) {
                _activeEnemyMemberIndex.value = -1
            }
            if (_activeEnemyResolution.value != com.dualdex.battle.ActiveEnemyResolution()) {
                _activeEnemyResolution.value = com.dualdex.battle.ActiveEnemyResolution()
            }
            _activePlayerBattlerIndex.value = -1
            _playerStatStages.value = null
            _enemyStatStages.value = null
            _battleUiSnapshot.value = com.dualdex.battle.BattleUiSnapshot()
            // Live battler ability/types die with the battle: nothing is retained
            // through teardown, and the reader cannot serve stale gBattleMons words.
            if (_playerBattlerState.value != null) _playerBattlerState.value = null
            if (_enemyBattlerState.value != null) _enemyBattlerState.value = null
            if (_livePlayerBattler.value != null) _livePlayerBattler.value = null
            if (_liveEnemyBattler.value != null) _liveEnemyBattler.value = null
        }

        val loc = memory.location
        if (loc != null && loc.isValid) {
            playerLocationStabilizer.onValidRead()
            if (loc != _playerLocation.value) {
                publishResolvedLocation(loc, memory.unboundMapNames)
            }
        } else if (playerLocationStabilizer.onInvalidRead() == LiveObservationDecision.CLEAR) {
            // Location previously retained its last known value indefinitely on failed reads.
            clearResolvedLocation(LocationUnavailableReason.INVALID_READ)
        }

        // Challenge settings are save-state, not battle state: they only exist for the exact
        // trusted H&S 2.0.5 layout (the native reader itself fails closed for every other game).
        // A failed read is published as UNAVAILABLE — never replaced with a source default, and
        // never carried across a ROM/profile switch because clearLiveMemoryObservations() runs on
        // every session change.
        val challengeSnapshot = memory.challengeSettings
        val nextChallenge =
            if (challengeSnapshot.status != com.dualdex.pokemon.hns.HnsChallengeSettingsStatus.UNAVAILABLE) {
                challengeSnapshot
            } else {
                null
            }
        if (nextChallenge != _challengeSettings.value) {
            _challengeSettings.value = nextChallenge
        }

        // Live battler ability + effective types + current held item (issue #9): observation
        // only. The read is gated on the authoritative lifecycle/battler machinery in the native
        // reader, so it fails closed on every trust/lifecycle failure and never retains a
        // previous battler's state. The ability ID is named against the active data pack's
        // pinned catalogue and the item ID against the exact H&S item catalogue; neither
        // catalogue is the source of the observation and neither enables calculator capability
        // here.
        val battlers = memory.battlers
        if (battlers != null) {
            _hnsBattlers.value = battlers.hns.filter {
                it.status == com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED && it.doubles != null
            }.map { BattlerRuntimeObservation(it, it.resolveAbilityIdentity(activeGameDataPack), it.resolveItemIdentity()) }
            if (_hnsBattlers.value.none { it.state.battlerIndex == _selectedHnsEnemyBattler.value })
                _selectedHnsEnemyBattler.value = null
            publishBattlerRuntimeState(battlers.player, _playerBattlerState)
            publishBattlerRuntimeState(battlers.enemy, _enemyBattlerState)
            publishLiveBattlerState(battlers.livePlayer, _livePlayerBattler)
            publishLiveBattlerState(battlers.liveEnemy, _liveEnemyBattler)
        } else {
            _hnsBattlers.value = emptyList()
            _selectedHnsEnemyBattler.value = null
            // The same unproven battle base feeds this reader, so it is not invoked either.
            if (_playerBattlerState.value != null) _playerBattlerState.value = null
            if (_enemyBattlerState.value != null) _enemyBattlerState.value = null
            if (_livePlayerBattler.value != null) _livePlayerBattler.value = null
            if (_liveEnemyBattler.value != null) _liveEnemyBattler.value = null
        }

        // Nuzlocke tracker: strictly fed from exact-verified live observations while enabled.
        val tracker = nuzlockeTracker
        if (tracker != null && tracker.state.enabled) {
            // The published flows keep their last value through a failed read; a permanent record must not.
            val freshEnemyParty = _enemyParty.value.takeIf { enemyPartyRaw != null }
            val freshLocation = loc?.takeIf { it.isValid }
            val freshAreaName = _resolvedLocation.value?.name?.takeIf { freshLocation != null }
            val battleKind = observedBattleKind(battle, presence)
            val pack = activeGameDataPack
            var changed = tracker.onObservation(
                party = freshParty,
                enemyParty = freshEnemyParty.orEmpty(),
                activeEnemyIndex = _activeEnemyMemberIndex.value,
                battleKind = battleKind,
                inBattle = inBattle,
                presence = presence,
                location = freshLocation,
                areaName = freshAreaName,
                speciesNameResolver = { speciesId ->
                    pack.resolveSpeciesByRomSpeciesId(speciesId).name.ifBlank { "#$speciesId" }
                }
            )
            if (partyGone && !inBattle && presence == com.dualdex.battle.BattlePresence.NOT_OBSERVED) {
                // No battle and, for several reads in a row, no party at all: the game is back at the
                // title screen (soft reset, credits), where no save is loaded.
                changed = tracker.interruptActiveEncounter() || changed
                battleChronicle.interrupt(SnapshotInvalidationReason.TITLE_TRANSITION)
            } else {
                battleChronicle.onTick(
                    chronicleObservation(
                        gameId = gameId,
                        inBattle = inBattle,
                        presence = presence,
                        battleKind = battleKind,
                        freshParty = freshParty,
                        freshEnemyParty = freshEnemyParty,
                        freshAreaName = freshAreaName,
                        freshUiState = freshUiState,
                        pack = pack
                    )
                )
            }
            if (changed) {
                publishAndEnqueueNuzlockeLocked(tracker.state)
            }
        } else {
            battleChronicle.interrupt(SnapshotInvalidationReason.PROVIDER_DISCONNECT)
        }

        val activeTab = memory.selectedTab
        if (activeTab == CompanionTab.POKEDEX || activeTab == CompanionTab.BAG || activeTab == CompanionTab.GUIDE) {
            if (memory.pokedex != _pokedexSnapshot.value) {
                _pokedexSnapshot.value = memory.pokedex
            }
        }
        if (activeTab == CompanionTab.BAG || activeTab == CompanionTab.GUIDE) {
            if (memory.trainerCard != _trainerCardSnapshot.value) {
                _trainerCardSnapshot.value = memory.trainerCard
            }
            if (activeTab == CompanionTab.BAG && memory.bag != _bagSnapshot.value) {
                _bagSnapshot.value = memory.bag
            }
        }
    }

    private fun chronicleObservation(
        gameId: Int,
        inBattle: Boolean,
        presence: com.dualdex.battle.BattlePresence,
        battleKind: NuzlockeBattleKind,
        freshParty: List<ParsedPokemon>?,
        freshEnemyParty: List<ParsedPokemon?>?,
        freshAreaName: String?,
        freshUiState: com.dualdex.battle.BattleUiState,
        pack: com.dualdex.pokemon.GameDataPack
    ): LiveBattleObservation {
        val doubles = _hnsBattlers.value.firstNotNullOfOrNull { it.state.doubles }
        // Positions alternate sides: 0/2 are the player's, 1/3 the foe's.
        fun doublesSlots(side: Int) = (0..1).map { flank ->
            doubles?.battlers?.firstOrNull { it.position == flank * 2 + side && doubles.alive(it.index) }?.partySlot
        }
        // H&S has battle-type memory, so there the single-battler stage reader is only trusted on a
        // poll that verified a single battle. Skipped changes are picked up by the next one that does.
        val stagesTrusted = gameId != HNS_GAME_ID ||
            battleKind == NuzlockeBattleKind.WILD_SINGLE || battleKind == NuzlockeBattleKind.TRAINER_SINGLE
        return LiveBattleObservation(
            inBattle = inBattle,
            presence = presence,
            party = freshParty,
            enemyParty = freshEnemyParty,
            playerSlots = if (doubles != null) doublesSlots(0) else listOf(_activePlayerBattlerIndex.value.takeIf { it >= 0 }),
            foeSlots = if (doubles != null) doublesSlots(1) else listOf(_activeEnemyMemberIndex.value.takeIf { it >= 0 }),
            playerStages = _playerStatStages.value.takeIf { stagesTrusted },
            foeStages = _enemyStatStages.value.takeIf { stagesTrusted },
            battleKind = battleKind,
            areaName = freshAreaName,
            uiState = freshUiState,
            field = if (gameId == HNS_GAME_ID) {
                LiveChronicleField.hns(_playerBattlerState.value, _enemyBattlerState.value)
            } else {
                LiveChronicleField.other(_activeProfile.value, _livePlayerBattler.value, _liveEnemyBattler.value)
            },
            rulesetId = _activeProfile.value.id,
            speciesName = { pack.resolveSpeciesByRomSpeciesId(it).name }
        )
    }

    /**
     * The battle type as the player can see it, for the Nuzlocke tracker and the battle log. Both end
     * up in the export, so it never looks at the enemy party, whose size gives away unseen reserves:
     * without a verified battle-type flag the answer is `UNKNOWN`.
     */
    private fun observedBattleKind(
        battle: PolledBattle?,
        presence: com.dualdex.battle.BattlePresence
    ): NuzlockeBattleKind {
        if (!_runtimeRomTrust.value.mayReadBattleState) return NuzlockeBattleKind.UNKNOWN
        if (battle == null) {
            return if (presence == com.dualdex.battle.BattlePresence.NOT_OBSERVED) {
                NuzlockeBattleKind.NONE
            } else {
                NuzlockeBattleKind.UNKNOWN
            }
        }
        val enemy = _activeEnemyResolution.value
        if (enemy.state == com.dualdex.battle.ActiveEnemyState.AMBIGUOUS || enemy.opponentBattlers > 1) {
            return NuzlockeBattleKind.DOUBLES
        }
        val flagged = battle.flaggedKind
        return when {
            // True however many battlers are left standing.
            flagged == NuzlockeBattleKind.DOUBLES || flagged == NuzlockeBattleKind.MULTI_OR_PARTNER -> flagged
            // "Single" flags only count while an opponent is on the field; they are reset around a battle.
            enemy.state != com.dualdex.battle.ActiveEnemyState.SLOT -> NuzlockeBattleKind.UNKNOWN
            _vanillaIsWildBattle.value -> NuzlockeBattleKind.WILD_SINGLE
            else -> flagged
        }
    }

    private fun readVerifiedBattleKind(gameId: Int, romSha256: String?): NuzlockeBattleKind {
        if (gameId != HNS_GAME_ID || !HNS_205_SHA256.equals(romSha256, ignoreCase = true)) {
            return NuzlockeBattleKind.UNKNOWN
        }
        val flags = coreCoordinator.readGbaMemory(HNS_BATTLE_TYPE_FLAGS_ADDR, 4)?.takeIf { it.size == 4 }?.let {
            (it[0].toInt() and 0xFF) or
                ((it[1].toInt() and 0xFF) shl 8) or
                ((it[2].toInt() and 0xFF) shl 16) or
                ((it[3].toInt() and 0xFF) shl 24)
        }
        val battlersCount = coreCoordinator.readGbaMemory(HNS_BATTLERS_COUNT_ADDR, 1)
            ?.takeIf { it.size == 1 }?.let { it[0].toInt() and 0xFF }
        return when {
            // Either one rules out a single battle, even if the other disagrees or cannot be read.
            flags != null && (flags and HNS_BATTLE_TYPE_MULTI_MASK) != 0 -> NuzlockeBattleKind.MULTI_OR_PARTNER
            battlersCount == 4 || (flags != null && (flags and HNS_BATTLE_TYPE_DOUBLE) != 0) -> NuzlockeBattleKind.DOUBLES
            // A single battle takes both.
            flags == null || battlersCount != 2 -> NuzlockeBattleKind.UNKNOWN
            (flags and HNS_BATTLE_TYPE_TRAINER) != 0 -> NuzlockeBattleKind.TRAINER_SINGLE
            else -> NuzlockeBattleKind.WILD_SINGLE
        }
    }

    /** Publishes one role's live battler state with its catalogue identity. */
    private fun publishBattlerRuntimeState(
        state: com.dualdex.pokemon.hns.HnsBattlerRuntimeState,
        target: MutableStateFlow<BattlerRuntimeObservation?>
    ) {
        val next =
            if (state.status.isObservation) {
                BattlerRuntimeObservation(
                    state = state,
                    abilityIdentity = state.resolveAbilityIdentity(activeGameDataPack),
                    itemIdentity = state.resolveItemIdentity()
                )
            } else {
                null
            }
        if (next != target.value) {
            target.value = next
        }
    }

    /** Publishes one side's live Singles gBattleMons snapshot; `null` for H&S, which has its own. */
    private fun publishLiveBattlerState(
        state: com.dualdex.pokemon.LiveBattlerSnapshot?,
        target: MutableStateFlow<com.dualdex.pokemon.LiveBattlerSnapshot?>
    ) {
        val next = state?.takeIf { it.status != com.dualdex.pokemon.LiveBattlerStatus.UNAVAILABLE }
        if (next != target.value) {
            target.value = next
        }
    }

    /**
     * Resolve a valid raw read through the active location strategy.
     *
     * The strategy is chosen from the profile, never from the raw values, so an
     * unknown map id can only produce "unavailable" -- never another game's
     * location and never the previously shown one.
     */
    private fun publishResolvedLocation(loc: PlayerLocation, names: Map<Int, String>) {
        _playerLocation.value = loc
        val resolution: LocationResolution =
            RegionMapDatabase.resolveLocationDetailed(_locationStrategy.value, loc, names)
        _resolvedLocation.value = resolution.section
        _locationUnavailableReason.value = resolution.reason
    }

    /** Session-cached map names that only exist in the Unbound ROM; empty for every other game. */
    private fun readUnboundMapNames(): Map<Int, String> =
        if (_locationStrategy.value == LocationStrategy.UNBOUND) {
            unboundMapNames.names(_runtimeRomTrust.value, coreCoordinator::readGbaMemory)
        } else {
            emptyMap()
        }

    /** Drops live location state so no stale marker or name can survive. */
    private fun clearResolvedLocation(reason: LocationUnavailableReason? = null) {
        if (_playerLocation.value != null) _playerLocation.value = null
        if (_resolvedLocation.value != null) _resolvedLocation.value = null
        _locationUnavailableReason.value = reason
    }

    /**
     * Drops every memory-derived observation and re-arms the invalid-read stabilizers.
     *
     * Idempotent: assigning an equal value to a StateFlow does not re-emit, so callers may invoke
     * this on every poll tick while the compatibility gate is closed.
     */
    fun clearLiveMemoryObservations() {
        synchronized(observationSessionLock) {
            observationSessionRevision++
            clearLiveMemoryObservationsLocked()
        }
    }

    private fun clearLiveMemoryObservationsLocked(keepPcBoxRequestFor: Long? = null) {
        if (keepPcBoxRequestFor == null || pcBoxRequest?.coreGeneration != keepPcBoxRequestFor) {
            pcBoxRequest = null
            _pcBoxSnapshot.value = PcBoxSnapshot.unavailable(PcBoxAvailability.IDLE)
        }
        clearPcBoxCalcAttacker()
        _hnsBattlers.value = emptyList()
        _selectedHnsEnemyBattler.value = null
        if (_playerParty.value.isNotEmpty()) _playerParty.value = emptyList()
        playerPartyIsCurrent = false
        if (_enemyParty.value.isNotEmpty()) _enemyParty.value = emptyList()
        if (_selectedMemberIndex.value != 0) _selectedMemberIndex.value = 0
        if (_activePlayerBattlerIndex.value != -1) _activePlayerBattlerIndex.value = -1
        if (_activeEnemyMemberIndex.value != -1) _activeEnemyMemberIndex.value = -1
        if (_activeEnemyResolution.value != com.dualdex.battle.ActiveEnemyResolution()) {
            _activeEnemyResolution.value = com.dualdex.battle.ActiveEnemyResolution()
        }
        updateCoverageBattlePresence(false)
        if (_battlePresence.value != com.dualdex.battle.BattlePresence.UNKNOWN) {
            _battlePresence.value = com.dualdex.battle.BattlePresence.UNKNOWN
        }
        _playerStatStages.value = null
        _enemyStatStages.value = null
        _vanillaIsWildBattle.value = false
        if (_battleUiSnapshot.value != com.dualdex.battle.BattleUiSnapshot()) {
            _battleUiSnapshot.value = com.dualdex.battle.BattleUiSnapshot()
        }
        if (_playerBattlerState.value != null) _playerBattlerState.value = null
        if (_enemyBattlerState.value != null) _enemyBattlerState.value = null
        if (_livePlayerBattler.value != null) _livePlayerBattler.value = null
        if (_liveEnemyBattler.value != null) _liveEnemyBattler.value = null
        _playerLocation.value = null
        _resolvedLocation.value = null
        _locationUnavailableReason.value = null
        _challengeSettings.value = null
        if (_pokedexSnapshot.value != null) _pokedexSnapshot.value = null
        if (_trainerCardSnapshot.value != null) _trainerCardSnapshot.value = null
        if (_bagSnapshot.value != null) _bagSnapshot.value = null
        playerPartyStabilizer.reset()
        enemyPartyStabilizer.reset()
        playerLocationStabilizer.reset()
        battlePresenceStabilizer.reset()
        // Core reset, state load, ROM change or lost trust: the running battle's continuity is gone.
        interruptNuzlockeSessionLocked()
    }

    /** Set by the owning activity: synchronously stop / restart the emulator frame loop. */
    @Volatile var pauseEmulation: () -> Unit = {}
    @Volatile var resumeEmulation: () -> Unit = {}

    /** Nothing a poll reads is published any more once this returns, not even by one already running. */
    fun stopPolling() {
        synchronized(pollCommitLock) {
            pollGeneration++
            pollingJob?.cancel()
            pollingJob = null
            generationWatcherJob?.cancel()
            generationWatcherJob = null
            playerPartyIsCurrent = false
        }
    }

    /**
     * Ends this view model for good: stops polling, cancels every coroutine it launched on its
     * scope (rewind sync, snapshot refreshes, watchers), and drops the activity-bound emulation callbacks.
     * The running encounter is persisted as unresolved here, because the generation watcher that does it
     * for a core reset is already stopped. This waits for a poll that is still reading.
     */
    fun close() {
        stopPolling()
        scope.cancel()
        synchronized(observationSessionLock) { interruptNuzlockeSessionLocked() }
        pauseEmulation = {}
        resumeEmulation = {}
    }

    internal val rewindPreferenceSynchronizer = RewindPreferenceSynchronizer(
        scope = scope
    ) { enabled ->
        coreCoordinator.setRewindEnabled(enabled)
    }

    /**
     * Serialized, coalescing entrypoint for syncing the latest persisted rewind enabled flag to
     * [coreCoordinator]. Shared by [com.dualdex.MainActivity] and [com.dualdex.companion.ui.SettingsScreenView].
     */
    fun syncRewindEnabled(readLatestEnabled: () -> Boolean) {
        rewindPreferenceSynchronizer.requestSync(readLatestEnabled)
    }

    fun setBattleAutoOpenEnabled(enabled: Boolean) {
        _isBattleAutoOpenEnabled.value = enabled
    }

    fun setInteractiveBattleControlsEnabled(enabled: Boolean) {
        _isInteractiveBattleControlsEnabled.value = enabled
        coreCoordinator.setInteractiveBattleControlsAllowed(enabled)
    }

    fun setMoveTileDamageShown(shown: Boolean) {
        _isMoveTileDamageShown.value = shown
    }

    fun setMoveTileEffectivenessShown(shown: Boolean) {
        _isMoveTileEffectivenessShown.value = shown
    }

    fun setActiveEnemyMemberIndex(index: Int) {
        // Manual selection (parity with the manual party editor). The authoritative resolution is
        // marked SLOT; index is a physical party slot, including when preceding slots are empty.
        _activeEnemyMemberIndex.value = index
        _activeEnemyResolution.value = if (index in 0..5) {
            com.dualdex.battle.ActiveEnemyResolution(
                state = com.dualdex.battle.ActiveEnemyState.SLOT,
                partySlot = index
            )
        } else {
            com.dualdex.battle.ActiveEnemyResolution()
        }
    }

    fun setActivePlayerBattlerIndex(index: Int) {
        _activePlayerBattlerIndex.value = index
    }

    /**
     * Increments on every not-in-battle -> in-battle transition. Battle presence is polled whether or
     * not the Battle tab is visible, so this identifies a battle even across identical rematches.
     */
    @Volatile var battleSessionId: Long = 0L
        private set

    private fun updateCoverageBattlePresence(active: Boolean) {
        com.dualdex.coverage.HnsCoverage.battle(active)
        if (active && !_isInBattle.value) battleSessionId++
        _isInBattle.value = active
    }

    fun setIsInBattle(inBattle: Boolean) {
        updateCoverageBattlePresence(inBattle)
        if (!inBattle) {
            _activeEnemyMemberIndex.value = -1
            _activeEnemyResolution.value = com.dualdex.battle.ActiveEnemyResolution()
            _activePlayerBattlerIndex.value = -1
            _playerStatStages.value = null
            _enemyStatStages.value = null
            _battleUiSnapshot.value = com.dualdex.battle.BattleUiSnapshot()
            _vanillaIsWildBattle.value = false
        }
    }

    fun updateManualParty(party: List<ParsedPokemon>) {
        _playerParty.value = party
    }

    private fun publishEnemyPartySlots(party: List<ParsedPokemon?>) {
        val slots = party.map { mon -> mon?.takeIf { !it.isEmpty && it.isValid } }
        _enemyParty.value = if (slots.any { it != null }) slots else emptyList()
    }

    fun updateEnemyParty(party: List<ParsedPokemon?>) {
        publishEnemyPartySlots(party)
        val inBattle = _enemyParty.value.isNotEmpty()
        updateCoverageBattlePresence(inBattle)
        if (!inBattle) {
            _activeEnemyMemberIndex.value = -1
            _activeEnemyResolution.value = com.dualdex.battle.ActiveEnemyResolution()
            _activePlayerBattlerIndex.value = -1
            _playerStatStages.value = null
            _enemyStatStages.value = null
            _battleUiSnapshot.value = com.dualdex.battle.BattleUiSnapshot()
            _vanillaIsWildBattle.value = false
        }
    }

    /**
     * Publish a player location directly (test/UI injection seam).
     *
     * Kept consistent with the polling path: a valid location is resolved through
     * the active strategy, and an absent or invalid one clears live location state
     * instead of leaving a stale value behind.
     */
    fun updatePlayerLocation(location: PlayerLocation?) {
        if (location == null || !location.isValid) {
            clearResolvedLocation(LocationUnavailableReason.INVALID_READ)
            return
        }
        publishResolvedLocation(location, readUnboundMapNames())
    }

    fun updatePlayerStatStages(stages: com.dualdex.battle.StatStages) {
        _playerStatStages.value = stages
    }

    fun updateEnemyStatStages(stages: com.dualdex.battle.StatStages) {
        _enemyStatStages.value = stages
    }

    fun updateBattleUiSnapshot(snapshot: com.dualdex.battle.BattleUiSnapshot) {
        _battleUiSnapshot.value = snapshot
    }

    companion object {
        internal fun formatVanillaRunFeedback(
            actionGeneration: Long,
            postCtx: com.dualdex.battle.VanillaBattleControlContext
        ): String {
            val sameGeneration = postCtx.stateGeneration == actionGeneration
            val confirmedOutOfBattle = postCtx.exactRuntimeVerified &&
                sameGeneration &&
                !postCtx.inBattle &&
                postCtx.battlePresence == com.dualdex.battle.BattlePresence.NOT_OBSERVED
            return when {
                confirmedOutOfBattle -> "Ran from battle"
                postCtx.exactRuntimeVerified &&
                    sameGeneration &&
                    postCtx.inBattle &&
                    postCtx.battlePresence == com.dualdex.battle.BattlePresence.OBSERVED -> "Sent Run input"
                else -> "Run input sent — battle state unconfirmed"
            }
        }

        private val VANILLA_GEN3_TOUCH_SHA256_BY_GAME_ID: Map<Int, Set<String>> = mapOf(
            // vanilla_emerald (GAME_EMERALD = 1)
            1 to setOf("a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af"),
            // vanilla_firered Rev 0 & Rev 1 (GAME_FIRERED = 2)
            2 to setOf(
                "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac",
                "729041b940afe031302d630fdbe57c0c145f3f7b6d9b8eca5e98678d0ca4d059"
            )
        )

        /**
         * True only for exact-verified vanilla FireRed (Rev 0 / Rev 1) and vanilla Emerald builds
         * whose profile, metadata layout, and running ROM SHA-256 all match the verified allowlist.
         */
        fun isVanillaGen3Verified(
            profile: RomHackProfile,
            runtimeTrust: RuntimeRomTrust?
        ): Boolean {
            if (runtimeTrust?.mayReadBattleState != true) return false
            if (!profile.battleStateReadVerified || !profile.battleUiVerified || !profile.interactiveControlsVerified) {
                return false
            }
            if (!profile.isSupportedVanillaGen3()) return false
            if (profile.id != "vanilla_firered" && profile.id != "vanilla_emerald") return false
            val activeSha = runtimeTrust.activeRomSha256?.takeIf { it.isNotBlank() }?.lowercase() ?: return false
            if (profile.sha256Hashes.none { it.equals(activeSha, ignoreCase = true) }) return false
            return VANILLA_GEN3_TOUCH_SHA256_BY_GAME_ID[profile.gameId]?.contains(activeSha) == true
        }

        private const val HNS_GAME_ID = 8
        private const val ROWE_2_1_9_1_GAME_ID = 10
        private const val HNS_205_SHA256 = "edf76ecf2a1c23a65c62ab63b1c0e775965978c81baeed20e249e96b3417679b"
        private const val HNS_BATTLE_TYPE_FLAGS_ADDR = 0x020000AC
        private const val HNS_BATTLERS_COUNT_ADDR = 0x020000B0
        private const val HNS_BATTLE_TYPE_DOUBLE = 1 shl 0
        private const val HNS_BATTLE_TYPE_LINK = 1 shl 1
        private const val HNS_BATTLE_TYPE_TRAINER = 1 shl 3
        private const val HNS_BATTLE_TYPE_MULTI = 1 shl 6
        private const val HNS_BATTLE_TYPE_TWO_OPPONENTS = 1 shl 15
        private const val HNS_BATTLE_TYPE_INGAME_PARTNER = 1 shl 22
        private const val HNS_BATTLE_TYPE_MULTI_MASK =
            HNS_BATTLE_TYPE_MULTI or HNS_BATTLE_TYPE_TWO_OPPONENTS or HNS_BATTLE_TYPE_INGAME_PARTNER or HNS_BATTLE_TYPE_LINK
    }
}
