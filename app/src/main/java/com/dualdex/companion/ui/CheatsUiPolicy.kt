package com.dualdex.companion.ui

import com.dualdex.cheats.CheatCodePayload
import com.dualdex.cheats.CheatExchangeFormat
import com.dualdex.cheats.CheatFormat
import com.dualdex.cheats.CheatImport
import com.dualdex.cheats.CheatItem
import com.dualdex.cheats.CheatSystem
import com.dualdex.cheats.CheatValidation
import com.dualdex.emulator.RomIdentity
import com.dualdex.retroachievements.RaHardcorePolicy

enum class CheatListFilter(val label: String) {
    ALL("All"), ENABLED("Enabled"), QUARANTINED("Quarantined"), CUSTOM("Custom")
}

data class CheatListPage(val rows: List<CheatItem>, val matches: Int) {
    val hidden: Int get() = matches - rows.size
}

data class CheatRowState(
    val toggleLabel: String,
    val toggleEnabled: Boolean,
    val formatBadge: String?,
    val provenanceBadge: String?,
    val note: String?,
    val canEdit: Boolean,
    val canDelete: Boolean
)

data class CheatInputFeedback(val valid: Boolean, val message: String)

data class CheatImportPreview(val title: String, val message: String, val canImport: Boolean)

/** View-free decisions for [CheatsScreenView]. */
object CheatsUiPolicy {
    /** Rows are plain views, so a long list is paged by searching rather than inflated whole. */
    const val MAX_VISIBLE_ROWS = 100
    private const val MAX_LISTED_REJECTIONS = 5

    /** Every whitespace-separated term must appear in the name or the code. */
    fun page(cheats: List<CheatItem>, query: String, filter: CheatListFilter): CheatListPage {
        val terms = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val matches = cheats.filter { cheat ->
            when (filter) {
                CheatListFilter.ALL -> true
                CheatListFilter.ENABLED -> cheat.enabled
                CheatListFilter.QUARANTINED -> cheat.disabledReason != null
                CheatListFilter.CUSTOM -> !cheat.isPreset
            } && terms.all { cheat.name.contains(it, ignoreCase = true) || cheat.code.contains(it, ignoreCase = true) }
        }
        return CheatListPage(matches.take(MAX_VISIBLE_ROWS), matches.size)
    }

    fun row(cheat: CheatItem, system: CheatSystem?, policy: RaHardcorePolicy): CheatRowState {
        val allowed = policy.mayUseCheats
        return CheatRowState(
            toggleLabel = if (!cheat.enabled) "Off" else if (allowed) "Enabled" else "Blocked",
            toggleEnabled = allowed,
            formatBadge = system?.let { formatBadge(cheat.code, it) },
            provenanceBadge = when {
                !cheat.isPreset -> null
                cheat.disabledReason == null -> "VERIFIED BUILT-IN"
                else -> "DISABLED BUILT-IN"
            },
            note = cheat.disabledReason ?: "User-supplied / unverified".takeIf { !cheat.isPreset },
            canEdit = allowed && !cheat.isPreset,
            canDelete = allowed
        )
    }

    fun formatBadge(code: String, system: CheatSystem): String? =
        (CheatCodePayload.validate(code, system) as? CheatValidation.Valid)
            ?.formats?.joinToString(" + ") { it.label }

    fun inputHint(system: CheatSystem): String = CheatFormat.forSystem(system).joinToString("\n") { it.syntax }

    fun inputHelp(system: CheatSystem): String =
        "${system.label} formats: " + CheatFormat.forSystem(system).joinToString("; ") { "${it.label} (${it.syntax})" } +
            ". One code per line. Custom codes are unverified."

    fun inputFeedback(code: String, system: CheatSystem): CheatInputFeedback =
        when (val result = CheatCodePayload.validate(code, system)) {
            is CheatValidation.Valid -> {
                val count = result.payload.count { it == '\n' } + 1
                CheatInputFeedback(true, "Valid ${result.formats.joinToString(" + ") { it.label }} syntax" +
                    " ($count ${if (count == 1) "line" else "lines"}). Effect not verified.")
            }
            is CheatValidation.Invalid -> CheatInputFeedback(false, result.reason)
        }

    /** Null while cheats are allowed. */
    fun hardcoreBanner(policy: RaHardcorePolicy): String? = if (policy.mayUseCheats) null else
        "RetroAchievements Hardcore is active\n${RaHardcorePolicy.SUMMARY}\n" +
            "Your saved cheats are kept. Change the mode in More → Achievements."

    fun importPreview(parsed: CheatImport): CheatImportPreview {
        parsed.error?.let { return CheatImportPreview("Cannot import", it, canImport = false) }
        val rejected = parsed.rejected.take(MAX_LISTED_REJECTIONS).joinToString("") { "\n• $it" } +
            (parsed.rejected.size - MAX_LISTED_REJECTIONS).let { if (it > 0) "\n• and $it more" else "" }
        val skipped = if (parsed.rejected.isEmpty()) "" else "\n\nNot imported (${parsed.rejected.size}):$rejected"
        if (parsed.entries.isEmpty()) {
            return CheatImportPreview("Nothing to import", "No entry has a usable code for this game.$skipped", false)
        }
        return CheatImportPreview(
            "Import ${parsed.entries.size} ${if (parsed.entries.size == 1) "cheat" else "cheats"}?",
            "Imported cheats are user-supplied and unverified. They stay off until you enable each one.$skipped",
            canImport = true
        )
    }

    fun exportFileName(identity: RomIdentity, format: CheatExchangeFormat): String =
        "${identity.sanitizedTitle}_cheats.${format.extension}"

    fun emptyMessage(totalCheats: Int): Pair<String, String> = if (totalCheats == 0) {
        "No cheats configured" to "Use Add Cheat or Import to enter user-supplied, unverified codes."
    } else "No matching cheats" to "Change the search or filter to see your other cheats."
}
