package com.dualdex.cheats

import android.content.Context
import android.util.Log
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.retroachievements.RaHardcorePolicy
import org.json.JSONArray
import org.json.JSONObject

/**
 * @param fileStore optional atomic per-ROM files. Entries found only in the older storage are still
 *   read, and move to [fileStore] on their next write; the older copy is left untouched.
 * @param hardcorePolicyProvider extra Hardcore gate. The live policy on [coreCoordinator], which
 *   RetroAchievements updates under the core lock, is always enforced too, so a provider can only
 *   tighten it. It runs under the core lock and must return a snapshot without taking locks.
 */
class CheatManager(
    private val context: Context? = null,
    private val memoryStorage: MutableMap<String, String>? = null,
    var coreCoordinator: LibretroCoreCoordinator = LibretroCoreCoordinator.defaultInstance,
    private val presetPolicy: CheatPresetPolicy = CheatPresetPolicy.production,
    private val fileStore: CheatStore? = null,
    private val hardcorePolicyProvider: (() -> RaHardcorePolicy)? = null
) {
    private val prefs by lazy { context?.getSharedPreferences("dualdex_cheats", Context.MODE_PRIVATE) }
    private fun key(identity: RomIdentity) = "cheats_${identity.sha256.lowercase()}"
    private fun read(key: String): String? =
        fileStore?.read(key) ?: memoryStorage?.get(key) ?: prefs?.getString(key, null)
    private fun write(key: String, value: String) {
        if (fileStore != null) fileStore.write(key, value)
        else if (memoryStorage != null) memoryStorage[key] = value
        else prefs?.edit()?.putString(key, value)?.apply()
    }

    /** Stored data exists but cannot be trusted or parsed; it must be retained, not replaced. */
    private class UnreadableCheats(cause: Throwable?) : Exception(cause)

    /** The core held by one transaction and whether Hardcore allowed cheats when it started. */
    private class Session(val core: LibretroCoreCoordinator, val cheatsAllowed: Boolean)

    /** All storage reads (including quarantine writes), edits and dispatch share one
     * transaction across instances. Always core -> storage, matching ROM switching.
     * Locked helpers never acquire another coordinator while holding storageLock.
     * Hardcore only changes under the core lock, so [Session.cheatsAllowed] cannot go stale. */
    private fun <T> transaction(block: (Session) -> T): T {
        val core = coreCoordinator
        return core.executeExclusive {
            val cheatsAllowed = core.raHardcorePolicy.mayUseCheats &&
                (hardcorePolicyProvider?.invoke()?.mayUseCheats ?: true)
            synchronized(storageLock) { block(Session(core, cheatsAllowed)) }
        }
    }

    private fun operation(block: (Session) -> CheatResult): CheatResult = try {
        transaction(block)
    } catch (e: UnreadableCheats) {
        Log.e(TAG, "Saved cheats are unreadable", e)
        CheatResult(false, UNREADABLE)
    } catch (e: Exception) {
        Log.e(TAG, "Error changing or applying cheat settings", e)
        CheatResult(false, "Cheat settings could not be changed or applied.")
    }

    /** An operation Hardcore refuses outright, before it touches saved cheats. */
    private fun softcoreOperation(block: (Session) -> CheatResult): CheatResult = operation { session ->
        if (session.cheatsAllowed) block(session) else hardcoreBlocked(session.core)
    }

    private fun hardcoreBlocked(core: LibretroCoreCoordinator): CheatResult {
        core.cheatReset()
        return CheatResult(false, HARDCORE_BLOCKED)
    }

    fun getPresets(identity: RomIdentity): List<CheatItem> = presetPolicy.presets(identity)

    /** The console of the loaded ROM, or null when [identity] is not the image in the core. */
    fun systemFor(identity: RomIdentity): CheatSystem? = try {
        val core = coreCoordinator
        core.executeExclusive { systemLocked(core, identity) }
    } catch (e: Exception) {
        Log.e(TAG, "Error reading the loaded system", e)
        null
    }

    private fun systemLocked(core: LibretroCoreCoordinator, identity: RomIdentity): CheatSystem? =
        core.cheatSystem(identity)?.let(CheatSystem::of)

    private fun sanitize(identity: RomIdentity, item: CheatItem, system: CheatSystem?): CheatItem {
        val reason = when {
            item.disabledReason == UNKNOWN_SOURCE -> UNKNOWN_SOURCE
            item.isPreset && !presetPolicy.approves(identity, item, system ?: CheatSystem.GBA) -> UNVERIFIED
            else -> codeProblem(item.code, system)
        }
        return item.copy(enabled = item.enabled && reason == null, disabledReason = reason)
    }

    /** With no [system], the ROM is not loaded and nothing can be dispatched, so any console's
     * syntax is kept; the entry is checked again against the real console once it loads. */
    private fun codeProblem(code: String, system: CheatSystem?): String? {
        if (system == null) {
            return if (CheatSystem.entries.any { CheatCodePayload.normalize(code, it) != null }) null else MALFORMED
        }
        return when (val result = CheatCodePayload.validate(code, system)) {
            is CheatValidation.Valid -> null
            is CheatValidation.Invalid -> if (result.otherSystem != null) WRONG_SYSTEM else MALFORMED
        }
    }

    fun getCheats(identity: RomIdentity, fallbackGameKey: String? = null): List<CheatItem> = try {
        transaction { readCheatsLocked(it.core, identity) }
    } catch (e: Exception) {
        Log.e(TAG, "Error reading cheat settings", e)
        emptyList()
    }

    /** The only path to stored text, so [CheatJsonGuard] runs before every read, edit and write.
     * Called only inside transaction: a read can also persist legacy quarantine. Never returns an
     * empty list for data it could not read, so callers cannot mistake it for "no cheats". */
    private fun readCheatsLocked(core: LibretroCoreCoordinator, identity: RomIdentity): List<CheatItem> {
        if (!identity.isValid) return emptyList()
        val original = parseStored(identity) ?: return getPresets(identity)
        val system = systemLocked(core, identity)
        val safe = original.map { sanitize(identity, it, system) }
        if (safe != original) persist(identity, safe)
        return safe
    }

    private fun parseStored(identity: RomIdentity): List<CheatItem>? = try {
        read(key(identity))?.let { json ->
            if (!CheatJsonGuard.isSafe(json)) throw UnreadableCheats(null)
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                // Old explicit false is user-entered custom provenance. Anything else is
                // quarantined, retaining text and identity rather than granting custom status.
                val source = obj.opt("isPreset")
                CheatItem(
                    id = obj.optString("id"), name = obj.optString("name"),
                    code = obj.optString("code"), enabled = obj.optBoolean("enabled", false),
                    isPreset = source != false,
                    disabledReason = if (source !is Boolean) UNKNOWN_SOURCE
                        else obj.optString("disabledReason").takeIf { it.isNotBlank() }
                )
            }
        }
    } catch (e: UnreadableCheats) {
        throw e
    } catch (e: Exception) {
        throw UnreadableCheats(e)
    } catch (e: StackOverflowError) {
        // The guard bounds nesting, so this is not expected; the text must be retained even so.
        throw UnreadableCheats(e)
    }

    private fun persist(identity: RomIdentity, cheats: List<CheatItem>) {
        val arr = JSONArray()
        cheats.forEach { c ->
            arr.put(JSONObject().apply {
                put("id", c.id); put("name", c.name); put("code", c.code)
                put("enabled", c.enabled); put("isPreset", c.isPreset)
                put("disabledReason", c.disabledReason ?: "")
            })
        }
        write(key(identity), arr.toString())
    }

    /** Explicit whole-list replacement. Read/modify operations use the atomic methods below. */
    fun saveCheats(identity: RomIdentity, cheats: List<CheatItem>): CheatResult =
        softcoreOperation { saveCheatsLocked(it.core, identity, cheats) }

    private fun saveCheatsLocked(
        core: LibretroCoreCoordinator, identity: RomIdentity, cheats: List<CheatItem>
    ): CheatResult {
        if (!identity.isValid) return CheatResult.stale
        // Throws rather than overwriting an unreadable store.
        val current = readCheatsLocked(core, identity)
        // A list saved before the limit existed may still be edited or shrink, but never grow.
        if (cheats.size > CheatExchange.MAX_ENTRIES && cheats.size > current.size) {
            return CheatResult(false, TOO_MANY)
        }
        val previous = current.associateBy { it.id }
        val system = systemLocked(core, identity)
        persist(identity, cheats.map { candidate ->
            val old = previous[candidate.id]
            // Editing/saving cannot launder a quarantined built-in into a custom entry.
            sanitize(identity, if (old?.isPreset == true) candidate.copy(
                isPreset = true, disabledReason = old.disabledReason
            ) else candidate, system)
        })
        return CheatResult(true, "Cheat settings saved.")
    }

    fun addCheat(identity: RomIdentity, cheat: CheatItem): CheatResult = softcoreOperation { session ->
        val core = session.core
        if (!identity.isValid) return@softcoreOperation CheatResult.stale
        val current = readCheatsLocked(core, identity)
        if (current.any { it.id == cheat.id }) {
            return@softcoreOperation CheatResult(false, "Cheat identity already exists.")
        }
        if (current.size >= CheatExchange.MAX_ENTRIES) return@softcoreOperation CheatResult(false, TOO_MANY)
        val safe = sanitize(identity, cheat, systemLocked(core, identity))
        val saved = saveCheatsLocked(core, identity, current + safe)
        if (!saved.accepted) return@softcoreOperation saved
        val result = applyCheatsLocked(session, identity)
        if (safe.disabledReason != null) CheatResult(false, safe.disabledReason) else result
    }

    /** Adds [entries] as new custom cheats that are always disabled, so an import never changes
     * what the core is running. Codes already saved for this ROM are skipped whatever their name or
     * formatting. That includes quarantined built-ins, and entries that are themselves built-in or of
     * unknown origin are refused: an import must not turn either into an editable custom cheat. */
    fun importCheats(identity: RomIdentity, entries: List<CheatItem>): CheatResult = softcoreOperation { session ->
        val core = session.core
        val system = systemLocked(core, identity) ?: return@softcoreOperation CheatResult.stale
        val current = readCheatsLocked(core, identity)
        // Also whatever importing the saved text itself would yield, such as codes under a [name] line.
        val builtIn = current.filter { it.isPreset }
            .flatMap { saved -> CheatExchange.parse(saved.code, system).entries.map { it.code } + saved.code }
            .mapTo(HashSet(), CheatCodePayload::comparisonKey)
        val (refused, allowed) = entries.partition {
            it.isPreset || it.disabledReason == UNKNOWN_SOURCE || it.disabledReason == UNVERIFIED ||
                CheatCodePayload.comparisonKey(it.code) in builtIn
        }
        val seen = current.mapTo(HashSet()) { CheatCodePayload.comparisonKey(it.code) }
        val fresh = allowed.filter { seen.add(CheatCodePayload.comparisonKey(it.code)) }.map {
            CheatItem(name = it.name, code = it.code, enabled = false, isPreset = false)
        }
        val duplicates = allowed.size - fresh.size
        val skipped = (if (duplicates > 0) " Skipped $duplicates already saved." else "") +
            if (refused.isNotEmpty()) " Skipped ${refused.size} built-in or of unknown origin." else ""
        if (fresh.isEmpty()) return@softcoreOperation CheatResult(false, "No new cheats to import.$skipped")
        if (current.size + fresh.size > CheatExchange.MAX_ENTRIES) {
            return@softcoreOperation CheatResult(false, TOO_MANY)
        }
        val saved = saveCheatsLocked(core, identity, current + fresh)
        if (!saved.accepted) saved
        else CheatResult(true, "Imported ${fresh.size} cheats, all off and unverified.$skipped")
    }

    /** Read-only, so also available in Hardcore. Null when the ROM is not loaded or unreadable. */
    fun exportCheats(identity: RomIdentity, format: CheatExchangeFormat): CheatExport? = try {
        transaction { session ->
            systemLocked(session.core, identity)?.let { system ->
                CheatExchange.export(readCheatsLocked(session.core, identity), system, format)
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Error exporting cheats", e)
        null
    }

    fun updateCheat(identity: RomIdentity, updated: CheatItem): CheatResult = softcoreOperation { session ->
        updateCheatLocked(session, identity, updated)
    }

    private fun updateCheatLocked(session: Session, identity: RomIdentity, updated: CheatItem): CheatResult {
        val current = readCheatsLocked(session.core, identity)
        if (current.none { it.id == updated.id }) return CheatResult(false, "Cheat no longer exists.")
        val saved = saveCheatsLocked(
            session.core, identity, current.map { if (it.id == updated.id) updated else it }
        )
        if (!saved.accepted) return saved
        val safe = readCheatsLocked(session.core, identity).first { it.id == updated.id }
        val result = applyCheatsLocked(session, identity)
        return if (safe.disabledReason != null) CheatResult(false, safe.disabledReason) else result
    }

    fun deleteCheat(identity: RomIdentity, cheatId: String): CheatResult = softcoreOperation { session ->
        val saved = saveCheatsLocked(
            session.core, identity, readCheatsLocked(session.core, identity).filter { it.id != cheatId }
        )
        if (!saved.accepted) saved else applyCheatsLocked(session, identity)
    }

    fun toggleCheat(identity: RomIdentity, cheatId: String, enabled: Boolean): CheatResult =
        softcoreOperation { session ->
            val item = readCheatsLocked(session.core, identity).firstOrNull { it.id == cheatId }
                ?: return@softcoreOperation CheatResult(false, "Cheat no longer exists.")
            updateCheatLocked(session, identity, item.copy(enabled = enabled))
        }

    fun disableAllCheats(identity: RomIdentity): CheatResult = softcoreOperation { session ->
        val saved = saveCheatsLocked(
            session.core, identity, readCheatsLocked(session.core, identity).map { it.copy(enabled = false) }
        )
        if (!saved.accepted) saved else applyCheatsLocked(session, identity)
    }

    fun loadPresets(identity: RomIdentity): CheatResult = softcoreOperation { session ->
        loadPresetsLocked(session, identity)
    }

    private fun loadPresetsLocked(session: Session, identity: RomIdentity): CheatResult {
        if (!session.core.isCheatRom(identity)) return CheatResult.stale
        val presets = getPresets(identity)
        if (presets.isEmpty()) return CheatResult.unavailable
        val saved = saveCheatsLocked(session.core, identity, presets)
        return if (saved.accepted) applyCheatsLocked(session, identity) else saved
    }

    fun resetToDefaultPresets(identity: RomIdentity, fallbackGameKey: String? = null): List<CheatItem> = try {
        transaction { session ->
            val result = if (session.cheatsAllowed) loadPresetsLocked(session, identity)
                else hardcoreBlocked(session.core)
            if (result.accepted) readCheatsLocked(session.core, identity) else emptyList()
        }
    } catch (e: Exception) {
        Log.e(TAG, "Error loading presets", e)
        emptyList()
    }

    fun applyCheats(identity: RomIdentity): CheatResult = operation { session ->
        applyCheatsLocked(session, identity)
    }

    /** Core and shared storage locks are already held, including during automatic ROM load. */
    private fun applyCheatsLocked(session: Session, identity: RomIdentity): CheatResult {
        val core = session.core
        // Before the binding check: in Hardcore no ROM may keep dispatched cheats.
        if (!session.cheatsAllowed) return hardcoreBlocked(core)
        val system = systemLocked(core, identity) ?: return CheatResult.stale
        val cheats = try {
            readCheatsLocked(core, identity)
        } catch (e: Exception) {
            core.cheatReset()
            throw e
        }
        core.cheatReset()
        var index = 0
        cheats.forEach { c ->
            if (c.enabled && c.disabledReason == null &&
                (!c.isPreset || presetPolicy.approves(identity, c, system))) {
                CheatCodePayload.normalize(c.code, system)?.let { payload ->
                    core.cheatSet(index++, true, payload)
                }
            }
        }
        return CheatResult(true, "Cheat settings applied ($index enabled).")
    }

    // Legacy name-only APIs have no identity or authorization; never select defaults.
    fun getPresetsForGame(gameKey: String): List<CheatItem> = emptyList()
    fun getCheats(gameKey: String): List<CheatItem> = emptyList()
    fun saveCheats(gameKey: String, cheats: List<CheatItem>) {}
    fun addCheat(gameKey: String, cheat: CheatItem) {}
    fun updateCheat(gameKey: String, updated: CheatItem) {}
    fun deleteCheat(gameKey: String, cheatId: String) {}
    fun toggleCheat(gameKey: String, cheatId: String, enabled: Boolean) {}
    fun resetToDefaultPresets(gameKey: String): List<CheatItem> = emptyList()
    fun applyCheats(gameKey: String) {}

    companion object {
        // Process-wide, not per instance/coordinator/store: screen and session managers
        // share Android preferences, and even separately injected coordinators must agree.
        private val storageLock = Any()
        private const val TAG = "CheatManager"
        const val UNVERIFIED = "Disabled: no verified built-in approval for this exact ROM and code."
        const val UNKNOWN_SOURCE = "Disabled: saved cheat provenance is missing or ambiguous."
        const val MALFORMED = "Disabled: empty, placeholder or malformed code."
        const val WRONG_SYSTEM = "Disabled: this code is for a different console than this game."
        const val HARDCORE_BLOCKED = "Cheats are disabled while RetroAchievements Hardcore Mode is active."
        private const val UNREADABLE = "Saved cheat data is unreadable; retained without changes."
        private const val TOO_MANY = "A game can have at most ${CheatExchange.MAX_ENTRIES} saved cheats."
    }
}
