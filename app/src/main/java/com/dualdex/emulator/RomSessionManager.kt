package com.dualdex.emulator

import android.content.Context
import android.net.Uri
import android.util.Log
import com.dualdex.cheats.CheatManager
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.storage.UserFacingErrorMapper
import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.HydrationResult
import com.dualdex.pokemon.RegionId
import com.dualdex.pokemon.RegionMapGraphicsSpec
import com.dualdex.pokemon.RomIconDecoder
import com.dualdex.pokemon.RomIconTableSpec
import com.dualdex.pokemon.RuntimeRomDataPack
import com.dualdex.pokemon.RuntimeRomPackHydrator
import com.dualdex.pokemon.RuntimeRomTableConfig
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RomHackProfile
import com.dualdex.settings.SettingsManager
import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed class SwitchResult {
    data class Success(val identity: RomIdentity, val profile: RomHackProfile) : SwitchResult()
    data class Failure(
        val reason: String,
        val isAccessError: Boolean = false,
        val cause: Throwable? = null
    ) : SwitchResult()
}

open class RomSessionManager(
    private val context: Context? = null,
    private val viewModel: CompanionViewModel? = null,
    private val saveStateManager: SaveStateManager = context?.let { SaveStateManager.getInstance(it) } ?: SaveStateManager(),
    private val settingsManager: SettingsManager? = context?.let { SettingsManager(it) },
    private val cheatManager: CheatManager = CheatManager(context),
    private val audioDriver: AudioDriver? = null,
    private val customRomCacheDir: File? = null,
    coreBridge: LibretroCoreBridge? = null,
    customCoordinator: LibretroCoreCoordinator? = null,
    private val customStreamOpener: ((Uri) -> java.io.InputStream?)? = null,
    runtimeTableConfigs: Map<String, RuntimeRomTableConfig> = emptyMap(),
    iconTableSpecs: Map<String, RomIconTableSpec> = emptyMap(),
    regionMapSpecs: Map<String, Map<RegionId, RegionMapGraphicsSpec>> = emptyMap(),
    /** Where the bundled cores live; host tests without a [context] name their own or have none. */
    private val nativeLibDir: File? = context?.applicationInfo?.nativeLibraryDir?.let(::File)
) {
    // Layout addresses belong to a specific build. Header/profile heuristics supply no spec.
    private val runtimeTableConfigs = runtimeTableConfigs.mapKeys { it.key.lowercase() }
    private val iconTableSpecs = iconTableSpecs.mapKeys { it.key.lowercase() }
    // Explicit, verified region-map graphics only (keyed by ROM SHA-256); empty means the
    // procedural vector map. Offsets are never guessed or derived from header heuristics.
    private val regionMapSpecs = regionMapSpecs.mapKeys { it.key.lowercase() }
    private val runtimeHydrator = RuntimeRomPackHydrator()

    var coreCoordinator: LibretroCoreCoordinator = customCoordinator
        ?: saveStateManager.coreCoordinator

    var coreBridge: LibretroCoreBridge? = coreBridge
        set(value) {
            field = value
            coreCoordinator.bridge = value
        }

    init {
        cheatManager.coreCoordinator = coreCoordinator
        if (coreBridge != null) {
            coreCoordinator.bridge = coreBridge
        }
    }

    private val sessionMutex = kotlinx.coroutines.sync.Mutex()
    private val romCacheDir: File
        get() = (customRomCacheDir ?: File(context?.filesDir ?: File("build/test_rom_cache"), "rom_cache")).apply {
            if (!exists()) mkdirs()
        }

    /** Private directories the core may query. Without a [context] (host tests) none are published. */
    private fun publishCoreDirectories() {
        val root = File(context?.filesDir ?: return, "libretro")
        val system = File(root, "system").apply { mkdirs() }
        val save = File(root, "save").apply { mkdirs() }
        coreCoordinator.setDirectories(system.absolutePath, save.absolutePath)
    }

    /** See [SaveStateManager.preserveRejectedBatterySave]; with a read-only store battery.sav is never written either. */
    private fun preserveRejectedBatterySave(identity: RomIdentity): Boolean =
        settingsManager?.isSchemaReadOnly == true || saveStateManager.preserveRejectedBatterySave(identity)

    protected open fun openRomStream(uri: Uri): java.io.InputStream? {
        if (customStreamOpener != null) {
            return customStreamOpener.invoke(uri)
        }
        return if (uri.scheme == "file" || uri.scheme == null) {
            val path = uri.path ?: uri.toString()
            val f = File(path)
            if (f.exists()) f.inputStream() else null
        } else {
            context?.contentResolver?.openInputStream(uri)
        }
    }

    /**
     * Source name used to decide the ROM's system and to match community manifests. A `content://`
     * URI is always resolved through its provider's display name first: a document id is the
     * provider's own and may end in `.gba` without being the file name. Falls back to the URI string,
     * which may still identify a bundled game but is never file name evidence for a manifest.
     */
    protected open fun resolveSourceDisplayName(uri: Uri): String? {
        if (uri.scheme.equals("content", ignoreCase = true)) {
            val resolved = runCatching { queryProviderDisplayName(uri) }.getOrNull()
            if (!resolved.isNullOrBlank()) return resolved
        }
        return uri.toString()
    }

    /** The provider's `DISPLAY_NAME` for a `content://` [uri], or null when it reports none. */
    internal open fun queryProviderDisplayName(uri: Uri): String? =
        context?.let { androidx.documentfile.provider.DocumentFile.fromSingleUri(it, uri)?.name }

    /**
     * Executes a safe, serialized ROM switch transaction.
     * Guarantees:
     * 1. Incoming ROM is fully copied, verified by size and SHA-256 before touching active session.
     * 2. Old game is flushed to canonical store before unload.
     * 3. If old flush fails, switch aborts and old game remains active.
     * 4. Old game is unloaded before new game is loaded under core exclusive lock.
     * 5. New identity and profile are ONLY published after new ROM load succeeds.
     *
     * [onEmulationPause] runs before the old game is flushed and once more when the new one is
     * loaded; [onEmulationResume] ends the latest of these pauses.
     */
    suspend fun switchRom(
        uri: Uri?,
        loadedProfiles: List<RomHackProfile>,
        preferredTitle: String? = null,
        isDurable: Boolean = true,
        onEmulationPause: (() -> Unit)? = null,
        onEmulationResume: (() -> Unit)? = null,
        isSessionAlive: () -> Boolean = { true }
    ): SwitchResult {
        if (uri == null) return SwitchResult.Failure(
            reason = UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.ROM),
            isAccessError = true
        )
        return executeSwitch(
            streamProvider = { openRomStream(uri) },
            identifierStr = uri.toString(),
            sourceDisplayNameProvider = { resolveSourceDisplayName(uri) },
            loadedProfiles = loadedProfiles,
            preferredTitle = preferredTitle,
            isDurable = isDurable,
            onEmulationPause = onEmulationPause,
            onEmulationResume = onEmulationResume,
            isSessionAlive = isSessionAlive
        )
    }

    suspend fun switchRomFile(
        file: File,
        loadedProfiles: List<RomHackProfile>,
        preferredTitle: String? = null,
        isDurable: Boolean = true,
        onEmulationPause: (() -> Unit)? = null,
        onEmulationResume: (() -> Unit)? = null,
        isSessionAlive: () -> Boolean = { true }
    ): SwitchResult {
        return executeSwitch(
            streamProvider = { if (file.exists()) file.inputStream() else null },
            identifierStr = file.absolutePath,
            sourceDisplayNameProvider = { file.name },
            loadedProfiles = loadedProfiles,
            preferredTitle = preferredTitle,
            isDurable = isDurable,
            onEmulationPause = onEmulationPause,
            onEmulationResume = onEmulationResume,
            isSessionAlive = isSessionAlive
        )
    }

    /**
     * Restarts polling and the frame loop unless a Close Game has already unloaded the game. Under
     * the save lock, so the resume cannot be requested in the middle of a close and outlive it.
     */
    private fun resumeLoadedGame(onEmulationResume: (() -> Unit)?) = synchronized(SaveStateManager.globalSaveLock) {
        if (saveStateManager.activeIdentity != null) {
            viewModel?.startPolling(100L)
            onEmulationResume?.invoke()
        }
    }

    private suspend fun executeSwitch(
        streamProvider: () -> java.io.InputStream?,
        identifierStr: String,
        sourceDisplayNameProvider: () -> String?,
        loadedProfiles: List<RomHackProfile>,
        preferredTitle: String? = null,
        isDurable: Boolean = true,
        onEmulationPause: (() -> Unit)? = null,
        onEmulationResume: (() -> Unit)? = null,
        isSessionAlive: () -> Boolean = { true }
    ): SwitchResult = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            var paused = false
            var coreMutationStarted = false
            var installedRuntimePack: RuntimeRomDataPack? = null
            try {
                // 0. Decide the system from the source name before opening, copying, or
                // unloading anything, so a ROM the bundled core cannot run leaves the active
                // session untouched.
                val sourceDisplayName = sourceDisplayNameProvider()
                val targetSystem = targetSystemFor(sourceDisplayName, identifierStr)
                if (!targetSystem.emulationSupportedByBundledCore) {
                    return@withLock SwitchResult.Failure(
                        reason = "${targetSystem.displayName} (.${targetSystem.canonicalExtension}) emulation is not supported by the bundled emulator core yet.",
                        isAccessError = false
                    )
                }
                val isGba = targetSystem.id == SystemId.GBA
                val isNds = targetSystem.id == SystemId.NDS
                // The startup core plays GBA, GB and GBC, so only NDS depends on finding its own.
                val coreFile = CoreLocator.locate(nativeLibDir, targetSystem.id)
                if (isNds && coreFile == null) {
                    return@withLock SwitchResult.Failure(UserFacingErrorMapper.missingNdsCore())
                }

                // 1. Prepare new ROM in cache before touching running session
                val tmpIncoming = File(romCacheDir, "incoming_${System.currentTimeMillis()}.tmp")

                val inputStream = try {
                    streamProvider()
                } catch (e: SecurityException) {
                    Log.w(TAG, "SecurityException opening ROM stream: ${e.message}")
                    return@withLock SwitchResult.Failure(
                        reason = UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.ROM),
                        isAccessError = true,
                        cause = e
                    )
                } catch (e: java.io.FileNotFoundException) {
                    Log.w(TAG, "FileNotFoundException opening ROM stream: ${e.message}")
                    return@withLock SwitchResult.Failure(
                        reason = UserFacingErrorMapper.revokedOrMissingSafUri(UserFacingErrorMapper.SafTarget.ROM),
                        isAccessError = true,
                        cause = e
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Exception opening ROM stream: ${e.message}", e)
                    return@withLock SwitchResult.Failure(
                        reason = UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.LOAD_ROM),
                        isAccessError = true,
                        cause = e
                    )
                }

                if (inputStream == null) {
                    return@withLock SwitchResult.Failure(
                        reason = UserFacingErrorMapper.nullSourceStream(UserFacingErrorMapper.ErrorOperation.LOAD_ROM),
                        isAccessError = true
                    )
                }

                val outputStream = try {
                    FileOutputStream(tmpIncoming)
                } catch (e: Exception) {
                    try { inputStream.close() } catch (_: Exception) {}
                    Log.w(TAG, "Failed to create cache file for ROM: ${e.message}", e)
                    return@withLock SwitchResult.Failure(
                        reason = UserFacingErrorMapper.romCacheWriteFailed(),
                        isAccessError = false,
                        cause = e
                    )
                }

                val incomingDigest = MessageDigest.getInstance("SHA-256")
                val bytesCopied = try {
                    inputStream.use { input ->
                        outputStream.use { output ->
                            val buffer = ByteArray(RomIdentity.HASH_CHUNK_BYTES)
                            var total = 0L
                            while (true) {
                                val read = try {
                                    input.read(buffer)
                                } catch (e: Exception) {
                                    throw RomSourceReadException(e)
                                }
                                if (read < 0) break
                                if (total + read > targetSystem.maxRomBytes) throw RomTooLargeException()
                                try {
                                    output.write(buffer, 0, read)
                                } catch (e: Exception) {
                                    throw LocalCacheWriteException(e)
                                }
                                incomingDigest.update(buffer, 0, read)
                                total += read
                            }
                            output.flush()
                            total
                        }
                    }
                } catch (_: RomTooLargeException) {
                    if (tmpIncoming.exists()) tmpIncoming.delete()
                    Log.w(TAG, "ROM exceeds the ${targetSystem.shortName} size limit; switch aborted before core mutation")
                    return@withLock SwitchResult.Failure(
                        reason = "ROM exceeds the ${targetSystem.maxRomBytes / (1024 * 1024)} MiB size limit for ${targetSystem.shortName}.",
                        isAccessError = false
                    )
                } catch (e: RomSourceReadException) {
                    if (tmpIncoming.exists()) tmpIncoming.delete()
                    val cause = e.cause ?: e
                    Log.w(TAG, "Exception reading ROM source stream: ${cause.message}", cause)
                    return@withLock SwitchResult.Failure(
                        reason = UserFacingErrorMapper.fromThrowable(
                            cause,
                            UserFacingErrorMapper.ErrorOperation.LOAD_ROM,
                            origin = UserFacingErrorMapper.ErrorOrigin.SOURCE_OPEN
                        ),
                        isAccessError = true,
                        cause = cause
                    )
                } catch (e: LocalCacheWriteException) {
                    if (tmpIncoming.exists()) tmpIncoming.delete()
                    val cause = e.cause ?: e
                    Log.w(TAG, "Exception writing ROM to cache: ${cause.message}", cause)
                    return@withLock SwitchResult.Failure(
                        reason = UserFacingErrorMapper.fromThrowable(
                            cause,
                            UserFacingErrorMapper.ErrorOperation.LOAD_ROM,
                            isLocalCachePath = true
                        ),
                        isAccessError = false,
                        cause = cause
                    )
                } catch (e: Exception) {
                    if (tmpIncoming.exists()) tmpIncoming.delete()
                    Log.w(TAG, "Unexpected error copying ROM: ${e.message}", e)
                    return@withLock SwitchResult.Failure(
                        reason = UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorOperation.LOAD_ROM),
                        isAccessError = false,
                        cause = e
                    )
                }

                val incomingLength = tmpIncoming.length()
                if (bytesCopied == 0L || !tmpIncoming.exists() || incomingLength == 0L) {
                    if (tmpIncoming.exists()) tmpIncoming.delete()
                    return@withLock SwitchResult.Failure(
                        reason = UserFacingErrorMapper.invalidRom(),
                        isAccessError = false
                    )
                }

                val hash = with(RomIdentity) { incomingDigest.hexDigest() }

                val cachedRomFile = File(romCacheDir, cachedRomFileName(hash, sourceDisplayName, identifierStr))
                if (!cachedRomFile.exists() || cachedRomFile.length() != incomingLength) {
                    val installed = try {
                        Files.move(
                            tmpIncoming.toPath(),
                            cachedRomFile.toPath(),
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING
                        )
                        true
                    } catch (e: Exception) {
                        try {
                            Files.move(
                                tmpIncoming.toPath(),
                                cachedRomFile.toPath(),
                                StandardCopyOption.REPLACE_EXISTING
                            )
                            true
                        } catch (e2: Exception) {
                            tmpIncoming.renameTo(cachedRomFile)
                        }
                    }
                    if (!installed) {
                        if (tmpIncoming.exists()) tmpIncoming.delete()
                        return@withLock SwitchResult.Failure(UserFacingErrorMapper.romCacheWriteFailed())
                    }
                } else {
                    tmpIncoming.delete()
                }

                // Verify cache installation: existence, size, and re-hash
                if (!cachedRomFile.exists() || cachedRomFile.length() != incomingLength) {
                    return@withLock SwitchResult.Failure(UserFacingErrorMapper.romCacheWriteFailed())
                }
                val cachedIdentity = RomIdentity.fromFile(cachedRomFile)
                val finalHash = cachedIdentity.sha256
                if (!finalHash.equals(hash, ignoreCase = true)) {
                    return@withLock SwitchResult.Failure(UserFacingErrorMapper.romCacheWriteFailed())
                }

                val (detection, gameTitle) = detectSessionCompatibility(
                    cachedRomFile, targetSystem, finalHash, loadedProfiles, preferredTitle, sourceDisplayName
                )
                val profile = detection.profile
                profile.communityManifest?.let {
                    Log.i(TAG, "ROM matched community manifest '${it.manifestId}' (${detection.status}); live memory stays disabled")
                }
                val newIdentity = cachedIdentity.copy(
                    displayName = gameTitle.ifBlank { cachedIdentity.displayName }
                )
                val raHash = if (isNds) NdsRetroAchievementsHash.compute(cachedRomFile).orEmpty() else newIdentity.md5

                if (!newIdentity.isValid || !newIdentity.sha256.equals(finalHash, ignoreCase = true) ||
                    !detection.sha256.equals(finalHash, ignoreCase = true)
                ) {
                    return@withLock SwitchResult.Failure(UserFacingErrorMapper.invalidRom())
                }

                val runtimePack = runtimeTableConfigs[finalHash.lowercase()]
                    ?.takeIf { isGba && GameDataPackRegistry.permitsRuntimeTables(profile) }
                    ?.let { config ->
                        when (val result = runtimeHydrator.hydrate(cachedRomFile, config, finalHash)) {
                            is HydrationResult.Success -> result.pack
                            is HydrationResult.Unavailable -> {
                                Log.i(TAG, "Runtime ROM tables unavailable: ${result.reason}")
                                null
                            }
                        }
                    }
                runtimeHydrator.clearActive()

                // A session torn down (or superseded as core owner) while the ROM was being
                // prepared must not touch the process-wide core, saves, or audio at all.
                if (!isSessionAlive()) {
                    return@withLock SwitchResult.Failure(SESSION_ENDED_REASON)
                }

                // 2. Pause emulation and memory polling
                paused = true
                onEmulationPause?.invoke()
                audioDriver?.stop()
                viewModel?.stopPolling()

                // 3. Execute the entire core-sensitive switch sequence in ONE continuous exclusive transaction
                // The save manager's identity is process-wide and names what the core holds; a
                // view model can be stale when another entry point switched ROMs meanwhile.
                var switchAbortedDueToFlush = false
                var switchFailureReason: String? = null
                var switchAbortedDueToDeadSession = false
                var sessionGeneration = 0L

                val switchSuccess = synchronized(SaveStateManager.globalSaveLock) {
                    val loaded = coreCoordinator.executeExclusive {
                        // Re-checked under the exclusive lock: the session may have ended while
                        // this switch waited for it.
                        if (!isSessionAlive()) {
                            switchAbortedDueToDeadSession = true
                            return@executeExclusive false
                        }
                        val oldIdentity = saveStateManager.activeIdentity
                        if (oldIdentity != null && oldIdentity.isValid &&
                            !saveStateManager.mustDiscardLiveBattery(oldIdentity)
                        ) {
                            val flushResult = saveStateManager.flushBatterySave(oldIdentity)
                            if (flushResult !is com.dualdex.emulator.storage.SaveWriteResult.Success) {
                                Log.e(TAG, "Failed to flush SRAM for previous game ${oldIdentity.displayName}. Aborting ROM switch!")
                                switchAbortedDueToFlush = true
                                return@executeExclusive false
                            }
                            saveStateManager.saveAutoResume(oldIdentity)
                        }

                        coreMutationStarted = true
                        // From here on the old game is gone, so a Close Game still waiting for it is
                        // refused even if this load fails.
                        saveStateManager.activeIdentity = null
                        oldIdentity?.let { GameDataPackRegistry.clearRuntimePack(it.sha256) }
                        coreCoordinator.unloadRom()
                        coreCoordinator.clearAudio()

                        publishCoreDirectories()
                        if (coreFile != null && !coreCoordinator.ensureCore(coreFile.absolutePath)) {
                            Log.e(TAG, "Failed to load ${coreFile.name} for ${targetSystem.shortName}")
                            switchFailureReason =
                                if (isNds) UserFacingErrorMapper.missingNdsCore() else UserFacingErrorMapper.missingCore()
                            return@executeExclusive false
                        }
                        val ok = coreCoordinator.loadVerifiedRom(
                            cachedRomFile.absolutePath, newIdentity, targetSystem.id, raHash
                        )
                        if (!ok) {
                            Log.e(TAG, "Core failed to load ROM: ${cachedRomFile.absolutePath}")
                            coreCoordinator.unloadRom()
                            return@executeExclusive false
                        }

                        sessionGeneration = saveStateManager.setActiveGame(newIdentity, profile.name, profile.id)
                        val restoredSave = saveStateManager.loadBatterySave(newIdentity, profile.name, profile.id)
                        if (restoredSave) {
                            Log.i(TAG, "Restored existing battery save for ${newIdentity.storageKey}")
                        } else if (!preserveRejectedBatterySave(newIdentity)) {
                            Log.e(TAG, "Aborting ROM load for ${newIdentity.storageKey}: unreadable battery save could not be backed up")
                            switchFailureReason = REJECTED_SAVE_BACKUP_FAILED_REASON
                            coreCoordinator.unloadRom()
                            saveStateManager.activeIdentity = null
                            return@executeExclusive false
                        }
                        // #153: resume where the player left off (newest of auto-resume and manual states).
                        if (settingsManager?.isBootResumeEnabled != false) {
                            if (coreCoordinator.raHardcorePolicy.mayAutoResumeState) {
                                // A resume state is staged like the battery save, which a linked folder just refused.
                                if (saveStateManager.hasContainedSaveFolders(newIdentity)) {
                                    saveStateManager.loadNewestResumeState(newIdentity)?.let {
                                        Log.i(TAG, "Resumed ${newIdentity.storageKey} from $it")
                                    }
                                } else {
                                    Log.w(TAG, "Skipping boot resume for ${newIdentity.storageKey}: save folders are not contained")
                                }
                            } else {
                                when (val preserved = saveStateManager.preserveSkippedAutoResume(newIdentity)) {
                                    is PreserveAutoResumeResult.Preserved -> {
                                        Log.i(
                                            TAG,
                                            "Preserved skipped boot-resume state ${preserved.record.resumeFileName} for ${newIdentity.storageKey}"
                                        )
                                    }
                                    PreserveAutoResumeResult.None -> Unit
                                    is PreserveAutoResumeResult.Failed -> {
                                        Log.e(
                                            TAG,
                                            "Aborting ROM load for ${newIdentity.storageKey}: ${preserved.reason}"
                                        )
                                        switchFailureReason = preserved.reason
                                        coreCoordinator.unloadRom()
                                        saveStateManager.activeIdentity = null
                                        return@executeExclusive false
                                    }
                                }
                            }
                        }

                        coreCoordinator.bindCheatRom(newIdentity, targetSystem.id)
                        // In Hardcore this only resets the core's cheats and dispatches none.
                        val cheatResult = cheatManager.applyCheats(newIdentity)
                        if (!cheatResult.accepted) Log.i(TAG, "Cheats not applied: ${cheatResult.message}")
                        val loadedRom = coreCoordinator.raRom
                        val loadToken = loadedRom.value
                        if (runtimePack != null && loadToken != null) {
                            // The core publishes a new token per verified load and drops it on
                            // unload, including Close Game through SaveStateManager.
                            GameDataPackRegistry.registerRuntimePack(finalHash, runtimePack, profile.id) {
                                loadedRom.value === loadToken
                            }
                            installedRuntimePack = runtimePack
                        }
                        true
                    }
                    // The pause above belongs to the previous game and ended with it, whether this
                    // switch or a Close Game unloaded that. Hold the new game until it is published.
                    if (loaded) onEmulationPause?.invoke()
                    loaded
                }

                if (switchAbortedDueToDeadSession) {
                    // Nothing was mutated; the dead session's audio and core stay stopped.
                    return@withLock SwitchResult.Failure(SESSION_ENDED_REASON)
                }

                if (switchAbortedDueToFlush) {
                    if (!isSessionAlive()) return@withLock SwitchResult.Failure(SESSION_ENDED_REASON)
                    audioDriver?.start()
                    resumeLoadedGame(onEmulationResume)
                    return@withLock SwitchResult.Failure(UserFacingErrorMapper.romFlushBeforeSwitchFailed())
                }

                if (!switchSuccess) {
                    saveStateManager.activeIdentity = null
                    viewModel?.clearRomSession()
                    viewModel?.stopPolling()
                    return@withLock SwitchResult.Failure(
                        UserFacingErrorMapper.sanitizeUserMessage(
                            switchFailureReason,
                            if (isNds) UserFacingErrorMapper.invalidNdsRom() else UserFacingErrorMapper.invalidRom()
                        )
                    )
                }

                // 4. Post-switch initialization: audio and settings. A session that ended
                // after the load must never restart audio or resume emulation.
                if (!isSessionAlive()) return@withLock SwitchResult.Failure(SESSION_ENDED_REASON)
                audioDriver?.updateSampleRate()
                audioDriver?.start()

                // 5. Publish new identity and resume emulation outside the core transaction
                if (isDurable) {
                    settingsManager?.lastPlayedRomUri = identifierStr
                    settingsManager?.lastPlayedRomTitle = gameTitle
                } else {
                    settingsManager?.clearLastPlayedRom()
                }

                // Load and verify a strictly bounded ROM byte snapshot for icon decoding BEFORE
                // publishing the new session identity so observers never cache fallback bitmaps
                // under the new SHA prior to binding, a growing file can never allocate past
                // MAX_GBA_ROM_BYTES, and a mutated file can never be paired with another digest's layout.
                // The icon tables, region maps, and 0xA0 header title are GBA cartridge layouts;
                // other systems skip them instead of decoding unrelated bytes.
                val iconSpec = if (isGba) {
                    iconTableSpecs[finalHash.lowercase()]
                        ?: runtimeTableConfigs[finalHash.lowercase()]?.iconTableSpec
                } else {
                    null
                }
                val regionMapSpecsForRom = regionMapSpecs[finalHash.lowercase()]?.takeIf { isGba }.orEmpty()
                // One bounded read feeds both the icon and region-map decoders.
                val verifiedIconBytes = if (iconSpec != null || regionMapSpecsForRom.isNotEmpty()) {
                    readBoundedRomBytes(cachedRomFile, RomIconDecoder.MAX_GBA_ROM_BYTES.toInt())?.takeIf { bytes ->
                        val actualSha = java.security.MessageDigest.getInstance("SHA-256")
                            .digest(bytes)
                            .joinToString("") { "%02x".format(it) }
                        actualSha.equals(finalHash, ignoreCase = true)
                    }
                } else {
                    null
                }
                val headerTitle = if (isGba) readGbaHeaderTitle(cachedRomFile) else null
                val published = viewModel?.setRomSession(
                    compatibility = detection,
                    identity = newIdentity,
                    iconRomBytes = verifiedIconBytes,
                    iconTableSpec = if (verifiedIconBytes != null) iconSpec else null,
                    romFile = cachedRomFile.takeIf { isGba },
                    // The parent of rom_cache, so a symlinked rom_cache itself is refused too.
                    romTrustedDir = romCacheDir.absoluteFile.parentFile,
                    headerTitle = headerTitle,
                    regionMapRomBytes = verifiedIconBytes,
                    regionMapSpecs = if (verifiedIconBytes != null) regionMapSpecsForRom else emptyMap(),
                    sessionToken = sessionGeneration
                )
                // The view model was closed for good, or already shows a newer session.
                if (published == false) return@withLock SwitchResult.Failure(SESSION_ENDED_REASON)

                resumeLoadedGame(onEmulationResume)

                Log.i(TAG, "ROM switch completed successfully to ${newIdentity.displayName} (${newIdentity.storageKey})")
                return@withLock SwitchResult.Success(newIdentity, profile)
            } catch (e: Exception) {
                Log.e(TAG, "Unexpected exception during ROM switch: ${e.message}", e)
                // An exception before unload leaves the old core/session intact. Once the
                // transaction started mutating the core, never keep UI identity claiming it.
                if (coreMutationStarted) {
                    installedRuntimePack?.let { GameDataPackRegistry.clearRuntimePack(it) }
                    saveStateManager.activeIdentity = null
                    viewModel?.clearRomSession()
                    viewModel?.stopPolling()
                } else if (paused && isSessionAlive()) {
                    // As when the core lock timed out: the old game goes on.
                    audioDriver?.start()
                    resumeLoadedGame(onEmulationResume)
                }
                return@withLock SwitchResult.Failure(
                    reason = UserFacingErrorMapper.fromThrowable(e, UserFacingErrorMapper.ErrorContext.ROM_OPEN),
                    isAccessError = false,
                    cause = e
                )
            }
        }
    }

    private class RomSourceReadException(cause: Throwable) : Exception(cause)
    private class RomTooLargeException : Exception()
    private class LocalCacheWriteException(cause: Throwable) : Exception(cause)

    companion object {
        private const val TAG = "RomSessionManager"
        /** Failure reason when the owning session ended before or during the switch. */
        const val SESSION_ENDED_REASON = "The game session ended before the ROM could load."

        internal const val REJECTED_SAVE_BACKUP_FAILED_REASON =
            "The existing save could not be read or backed up, so the game was not started."

        /**
         * Reads a ROM file using a strictly capped chunked read so neither read volume nor
         * intermediate backing-buffer allocations can grow beyond [maxBytes] (plus one 64 KiB
         * chunk buffer). Returns `null` if empty, larger than [maxBytes], or unreadable.
         */
        internal fun readBoundedRomBytes(file: File, maxBytes: Int): ByteArray? {
            if (maxBytes <= 0) return null
            return runCatching {
                file.inputStream().use { input ->
                    val chunkSize = 64 * 1024
                    val chunks = ArrayList<ByteArray>()
                    var total = 0
                    while (total < maxBytes) {
                        val remaining = maxBytes - total
                        val bufSize = minOf(chunkSize, remaining)
                        val chunk = ByteArray(bufSize)
                        val n = input.read(chunk, 0, bufSize)
                        if (n <= 0) break
                        chunks.add(if (n == bufSize) chunk else chunk.copyOf(n))
                        total += n
                    }
                    if (total <= 0) return null
                    // If we hit the exact cap, probe for 1 trailing byte to reject oversized files
                    // without ever allocating a buffer larger than maxBytes.
                    if (total == maxBytes && input.read() != -1) return null
                    val result = ByteArray(total)
                    var pos = 0
                    for (chunk in chunks) {
                        System.arraycopy(chunk, 0, result, pos, chunk.size)
                        pos += chunk.size
                    }
                    result
                }
            }.getOrNull()
        }

        /**
         * The system of a ROM being switched to: [sourceDisplayName]'s, else [identifierStr]'s,
         * else GBA, so every existing GBA source and opaque reference keeps its behavior.
         */
        internal fun targetSystemFor(sourceDisplayName: String?, identifierStr: String? = null): SystemDescriptor =
            SystemDescriptor.fromFilename(sourceDisplayName)
                ?: SystemDescriptor.fromFilename(identifierStr)
                ?: SystemDescriptor.forSystem(SystemId.GBA)

        /**
         * ROM cache file name for a verified SHA-256 [hash]. The extension follows the source
         * name's system so the core sees the right ROM type; unknown or missing names stay
         * `<hash>.gba`, which keeps every existing GBA cache entry a hit.
         */
        internal fun cachedRomFileName(hash: String, sourceDisplayName: String?, identifierStr: String? = null): String =
            "$hash.${targetSystemFor(sourceDisplayName, identifierStr).canonicalExtension}"

        /**
         * Compatibility and session title for a verified cached ROM. GBA ROMs go through
         * [RomHackDetector]; when neither the bytes nor [preferredTitle] name a hack, the source file
         * name may, because the cached file is named by hash. That covers a ROM opened from the
         * document picker, and reopening it from Continue under its stored title. The session title
         * never comes from a GBA source name, so save identity stays the same.
         *
         * Game Boy sessions match by hash or source name, DS sessions by hash or game code
         * and source name. Both keep [preferredTitle] or the source title regardless of the detected profile.
         */
        internal fun detectSessionCompatibility(
            cachedRomFile: File,
            system: SystemDescriptor,
            sha256: String,
            loadedProfiles: List<RomHackProfile>,
            preferredTitle: String?,
            sourceDisplayName: String?
        ): Pair<RomCompatibility, String> {
            val sourceName = sourceFileName(sourceDisplayName)
            // A document id can look like a file name, but only a provider-reported name, local
            // path or file URI can supply keyword evidence for a community manifest.
            val source = sourceDisplayName.orEmpty().trimStart()
            val manifestName = sourceName.takeUnless {
                "://" in source && (source.startsWith("content://", ignoreCase = true) ||
                    SystemDescriptor.fromFilename(source) == null)
            }
            if (system.id == SystemId.GBA) {
                fun detect(title: String?) = RomHackDetector.detectCompatibility(
                    cachedRomFile, loadedProfiles, title, system.id, sourceFileName = manifestName
                )
                val detection = detect(preferredTitle)
                val hackBySourceName = if (detection.namesHackOrExactRom()) {
                    null
                } else {
                    sourceName?.let { detect(it) }
                        ?.takeIf { it.namesHackOrExactRom() }
                }
                return (hackBySourceName ?: detection) to sessionTitle(preferredTitle, detection)
            }
            val sourceTitle = sourceTitleStem(sourceDisplayName)
            val requestedTitle = preferredTitle?.takeIf { it.isNotBlank() }
            val header = if (system.id == SystemId.NDS) {
                runCatching {
                    val bytes = ByteArray(com.dualdex.library.RomInfo.HEADER_SIZE)
                    java.io.DataInputStream(cachedRomFile.inputStream()).use { it.readFully(bytes) }
                    bytes
                }.getOrNull()
            } else null
            val detection = RomHackDetector.detectCompatibilityFromBytes(
                headerBytes = header ?: ByteArray(0),
                sha256 = sha256,
                profiles = loadedProfiles,
                fileName = sourceName ?: requestedTitle.orEmpty(),
                romLength = cachedRomFile.length(),
                system = system.id,
                sourceFileName = manifestName
            )
            return detection to (requestedTitle ?: sourceTitle ?: cachedRomFile.nameWithoutExtension)
        }

        /**
         * Extracts the filename segment from [sourceDisplayName]. URI strings (`scheme://...`)
         * are decoded via [SystemDescriptor.lastNameSegment]; plain provider display names and
         * filesystem paths preserve punctuation such as colons (`Pokemon: Prism.gbc`).
         */
        internal fun sourceFileName(sourceDisplayName: String?): String? {
            val trimmed = sourceDisplayName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return if (trimmed.contains("://")) {
                SystemDescriptor.lastNameSegment(trimmed)
            } else {
                trimmed.substringAfterLast('/').substringAfterLast('\\').trim().takeIf { it.isNotEmpty() }
            }
        }

        /** True when detection is more specific than a base-game guess, so a file name cannot improve it. */
        private fun RomCompatibility.namesHackOrExactRom(): Boolean =
            matchMethod == ProfileMatchMethod.EXACT_SHA256 ||
                detectedProfile?.let { !RomHackDetector.isVanillaProfile(it) } == true

        /** The source file name without a recognized ROM extension, or null when it names nothing. */
        internal fun sourceTitleStem(sourceDisplayName: String?): String? {
            val segment = sourceFileName(sourceDisplayName) ?: return null
            val stem = if (SystemDescriptor.fromFilename(segment) != null) segment.substringBeforeLast('.') else segment
            return stem.trim().takeIf { it.isNotEmpty() }
        }

        internal fun readGbaHeaderTitle(romFile: File): String? = runCatching {
            val headerBytes = ByteArray(com.dualdex.library.RomInfo.HEADER_SIZE)
            romFile.inputStream().use { input ->
                var offset = 0
                while (offset < headerBytes.size) {
                    val read = input.read(headerBytes, offset, headerBytes.size - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset < headerBytes.size) return null
            }
            com.dualdex.library.RomInfo.parseHeader(headerBytes)?.title?.takeIf { it.isNotBlank() }
        }.getOrNull()

        /**
         * Session title, which is also the display name in [RomIdentity.legacyStorageKey]. An
         * expanded FireRed/Emerald-based hack keeps the vanilla name it had before it stopped being
         * presented as vanilla, so pre-SHA save folders are still found by migration.
         */
        internal fun sessionTitle(preferredTitle: String?, detection: RomCompatibility): String =
            preferredTitle ?: (detection.baseGameProfileName ?: detection.profile.name).ifEmpty { "current_game" }
    }
}
