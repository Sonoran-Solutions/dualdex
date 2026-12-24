package com.dualdex.cheats

import com.dualdex.emulator.RomIdentity

/** Exact target approvals only. Live-memory/profile verification grants no cheat authority.
 * Production intentionally has no approvals: see docs/CHEAT_COMPATIBILITY.md.
 * Constructor injection is for synthetic tests; it does not install production approvals. */
class CheatPresetPolicy internal constructor(
    private val catalog: Map<String, List<CheatItem>> = emptyMap()
) {
    fun presets(identity: RomIdentity): List<CheatItem> =
        if (identity.isValid) catalog[identity.sha256.lowercase()].orEmpty().map {
            it.copy(isPreset = true, enabled = false, disabledReason = null)
        } else emptyList()

    fun approves(
        identity: RomIdentity, entry: CheatItem, system: CheatSystem = CheatSystem.GBA
    ): Boolean =
        entry.isPreset && presets(identity).any { it.id == entry.id && it.code == entry.code } &&
            CheatCodePayload.normalize(entry.code, system) != null

    companion object {
        val production = CheatPresetPolicy()
    }
}

data class CheatResult(val accepted: Boolean, val message: String) {
    companion object {
        val stale = CheatResult(false, "Cheats not applied: the loaded ROM changed or is unavailable.")
        val unavailable = CheatResult(false, "No verified built-in cheats for this exact ROM.")
    }
}
