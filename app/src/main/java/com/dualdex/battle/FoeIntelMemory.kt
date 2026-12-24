package com.dualdex.battle

import com.dualdex.pokemon.ParsedPokemon

/** A foe move the player has already watched being used. */
data class FoeMoveIntel(val moveId: Int, val ppUsed: Int)

/** A foe held item the battle itself gave away. [held] is false once it was used up or removed. */
data class FoeItemIntel(val itemId: Int, val held: Boolean)

/**
 * This foe holding only what the player has been shown: the [revealed] item, or nothing. Applied
 * before a calculation, because the engine's numbers and KO text both give a held item away.
 */
fun ParsedPokemon.withRevealedItem(revealed: FoeItemIntel?): ParsedPokemon =
    copy(heldItem = revealed?.takeIf { it.held }?.itemId ?: 0, heldItemKnown = true)

/**
 * What the player has legitimately learned about one foe this battle.
 *
 * Unrevealed facts are absent rather than flagged: nothing in here can be used to recover them.
 */
data class FoeIntel(
    val slot: Int,
    /** Revealed moves in the order they were first seen; never more than [MOVE_SLOTS]. */
    val moves: List<FoeMoveIntel> = emptyList(),
    val item: FoeItemIntel? = null,
    /** Current ability, known only after it visibly changed while the foe was on the field. */
    val abilityId: Int? = null,
    val hpPercent: Int? = null
) {
    /** "Seen: Earthquake · Crunch · ? · ?". Always four entries, so the real move count stays hidden. */
    fun seenMovesLabel(moveName: (Int) -> String): String =
        "Seen: " + List(MOVE_SLOTS) { i -> moves.getOrNull(i)?.let { moveName(it.moveId) } ?: "?" }
            .joinToString(" · ")

    companion object {
        const val MOVE_SLOTS = 4
    }
}

/**
 * Live `gBattleMons` item/ability words for an active foe. Kept separate from the party struct
 * because Knock Off, Trick and Skill Swap change only the battle copy.
 */
data class FoeBattlerWords(val itemId: Int?, val abilityId: Int?)

/**
 * Spoiler-safe per-battle foe memory, keyed by `(battleSession, enemySlot, pid)`.
 *
 * The enemy party struct holds the foe's whole moveset, so a raw read is never published. The first
 * read of an active foe is kept only as a private baseline to compare against; a fact becomes
 * [FoeIntel] when a later read of the same foe shows the battle changed it:
 * - a move, when its PP dropped while the moveset stayed the same;
 * - an item, when the held item changed (used up, knocked off, swapped);
 * - an ability, when it changed while the foe stayed on the field.
 */
class FoeIntelMemory {
    private data class Key(val slot: Int, val pid: Long)

    private class Entry(var intel: FoeIntel) {
        var moves: List<Int> = emptyList()
        var pp: List<Int> = emptyList()
        var partyItem: Int? = null
        var battlerItem: Int? = null
        var battlerAbility: Int? = null
    }

    private val entries = mutableMapOf<Key, Entry>()
    private var session: Long? = null
    private var onField = emptySet<Key>()

    /** Battle over, ROM switched, state loaded or trust lost: forget everything. */
    @Synchronized
    fun clear() {
        entries.clear()
        onField = emptySet()
        session = null
    }

    /**
     * Feeds one verified live poll and returns the intel for the foes currently on the field.
     *
     * @param active the foes on the field, by enemy party slot. Benched foes must not be passed.
     * @param words live battler words for a slot, or null when they were not read for that exact foe
     */
    @Synchronized
    fun observe(
        battleSession: Long,
        active: Map<Int, ParsedPokemon>,
        words: (slot: Int, mon: ParsedPokemon) -> FoeBattlerWords? = { _, _ -> null }
    ): Map<Int, FoeIntel> {
        if (battleSession != session) {
            clear()
            session = battleSession
        }
        val present = active.filterValues { it.isValid && !it.isEmpty }
        val result = present.mapValues { (slot, mon) ->
            val key = Key(slot, mon.pid)
            val entry = entries.getOrPut(key) { Entry(FoeIntel(slot)) }
            observeMoves(entry, mon)
            observeItem(entry, mon, words(slot, mon)?.itemId)
            observeAbility(entry, words(slot, mon)?.abilityId, stayedIn = key in onField)
            if (mon.maxHp > 0) {
                entry.intel = entry.intel.copy(hpPercent = hpPercent(mon.currentHp, mon.maxHp))
            }
            entry.intel
        }
        onField = present.map { (slot, mon) -> Key(slot, mon.pid) }.toSet()
        return result
    }

    private fun observeMoves(entry: Entry, mon: ParsedPokemon) {
        val moves = mon.moves.toList()
        val pp = mon.pp.toList()
        if (moves.size != FoeIntel.MOVE_SLOTS || pp.size != FoeIntel.MOVE_SLOTS || moves.all { it <= 0 }) return
        if (moves == entry.moves) {
            var seen = entry.intel.moves
            for (i in moves.indices) {
                val used = entry.pp[i] - pp[i]
                if (moves[i] <= 0 || used <= 0) continue
                val known = seen.indexOfFirst { it.moveId == moves[i] }
                seen = if (known >= 0) {
                    seen.toMutableList().also { it[known] = it[known].copy(ppUsed = it[known].ppUsed + used) }
                } else {
                    seen + FoeMoveIntel(moves[i], used)
                }
            }
            entry.intel = entry.intel.copy(moves = seen.take(FoeIntel.MOVE_SLOTS))
        }
        // A different moveset is a new baseline, never evidence that something was used.
        entry.moves = moves
        entry.pp = pp
    }

    private fun observeItem(entry: Entry, mon: ParsedPokemon, battlerItem: Int?) {
        // Each source is only ever compared with itself; they legitimately disagree after Knock Off.
        val partyItem = mon.heldItem.takeIf { mon.heldItemKnown }
        val partyChange = itemChange(entry.partyItem, partyItem)
        val battlerChange = itemChange(entry.battlerItem, battlerItem)
        (battlerChange ?: partyChange)?.let { entry.intel = entry.intel.copy(item = it) }
        partyItem?.let { entry.partyItem = it }
        battlerItem?.let { entry.battlerItem = it }
    }

    private fun itemChange(before: Int?, now: Int?): FoeItemIntel? = when {
        before == null || now == null || before == now -> null
        now > 0 -> FoeItemIntel(now, held = true)
        else -> FoeItemIntel(before, held = false)
    }

    private fun observeAbility(entry: Entry, ability: Int?, stayedIn: Boolean) {
        if (!stayedIn) {
            // Switching restores the original ability, which was never shown: start over.
            entry.intel = entry.intel.copy(abilityId = null)
            entry.battlerAbility = ability
            return
        }
        if (ability == null) return
        val before = entry.battlerAbility
        if (before != null && before != ability) {
            entry.intel = entry.intel.copy(abilityId = ability.takeIf { it > 0 })
        }
        entry.battlerAbility = ability
    }

    private fun hpPercent(hp: Int, max: Int): Int =
        if (hp <= 0) 0 else (hp * 100 / max).coerceIn(1, 100)
}
