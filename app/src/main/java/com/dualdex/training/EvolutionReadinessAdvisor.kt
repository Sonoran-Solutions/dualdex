package com.dualdex.training

import com.dualdex.pokemon.EvolutionCondition
import com.dualdex.pokemon.EvolutionMethod
import com.dualdex.pokemon.EvolutionRule
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.resolveMove

/** Ordered from most to least urgent. */
enum class EvolutionReadiness {
    READY_NOW, APPROACHING, FUTURE,
    /** The pack's table lists it, but the running game can never trigger it. */
    UNAVAILABLE_IN_GAME,
    FINAL_OR_UNKNOWN
}

data class EvolutionOption(
    val targetName: String,
    val method: EvolutionMethod,
    val readiness: EvolutionReadiness,
    val summary: String,
    /** True when the held Everstone would stop this evolution. */
    val blockedByEverstone: Boolean
)

data class EvolutionAdvice(
    val readiness: EvolutionReadiness,
    /** Possible evolutions, most urgent first. Empty for [EvolutionReadiness.FINAL_OR_UNKNOWN]. */
    val options: List<EvolutionOption>,
    val headline: String,
    val everstoneWarning: String?
)

/** Compares the player's own Pokémon with the evolution rules the active pack declares. */
object EvolutionReadinessAdvisor {
    const val APPROACHING_LEVELS = 3
    const val APPROACHING_FRIENDSHIP = 30

    /** Native game IDs of FireRed and LeafGreen, whose code disables evolutions by time of day. */
    private val GAMES_WITHOUT_CLOCK = setOf(2, 3)
    private const val EVERSTONE = "Everstone"
    private val AMPED_NATURES = setOf(0, 2, 3, 4, 6, 8, 9, 11, 13, 14, 19, 22, 24)

    private class Candidate(
        val option: EvolutionOption,
        val friendshipThreshold: Int?
    )

    /**
     * @param gameId native ID of the running game; games sharing a pack can differ in what they allow.
     * @param itemName resolves an item ID of the running game to its display name.
     * @return null for an empty slot, an invalid record or an Egg.
     */
    fun advise(mon: ParsedPokemon, pack: GameDataPack, gameId: Int, itemName: (Int) -> String): EvolutionAdvice? {
        if (!mon.isValid || mon.isEmpty || mon.isEgg) return null
        val rules = pack.getEvolutions(mon.species)
            ?: return finalOrUnknown("No evolution data for this species in this game")
        if (rules.isEmpty()) return finalOrUnknown("Does not evolve")

        val holdsEverstone = mon.heldItemKnown && mon.heldItem > 0 &&
            itemName(mon.heldItem).equals(EVERSTONE, ignoreCase = true)
        val candidates = rules
            .mapNotNull { evaluate(it, mon, pack, gameId, itemName, holdsEverstone) }
            .distinctBy { it.option.summary }
            .sortedBy { it.option.readiness }
        if (candidates.isEmpty()) return finalOrUnknown("This individual cannot evolve (wrong gender, nature or personality)")

        val options = candidates.map { it.option }
        val readiness = options.first().readiness
        val blocked = options.filter { it.blockedByEverstone && it.readiness == EvolutionReadiness.READY_NOW }
        return EvolutionAdvice(
            readiness = readiness,
            options = options,
            headline = headline(readiness, candidates, mon),
            everstoneWarning = if (blocked.isEmpty()) null else
                "Holding an Everstone: take it off to evolve into ${names(blocked)}"
        )
    }

    private fun finalOrUnknown(reason: String) =
        EvolutionAdvice(EvolutionReadiness.FINAL_OR_UNKNOWN, emptyList(), reason, null)

    private fun names(options: List<EvolutionOption>) = options.map { it.targetName }.distinct().joinToString("/")

    private fun headline(readiness: EvolutionReadiness, candidates: List<Candidate>, mon: ParsedPokemon): String {
        val top = candidates.filter { it.option.readiness == readiness }
        // Eevee's two friendship evolutions share one gauge; read them out together.
        val threshold = top.first().friendshipThreshold
        if (readiness == EvolutionReadiness.APPROACHING && threshold != null) {
            val sharing = top.filter { it.friendshipThreshold == threshold }.map { it.option }
            return friendshipText(mon.friendship, threshold, names(sharing))
        }
        if (readiness == EvolutionReadiness.READY_NOW && top.size > 1) return "Can evolve into ${names(top.map { it.option })}"
        return top.first().option.summary
    }

    private fun friendshipText(friendship: Int, threshold: Int, targets: String) =
        "Friendship $friendship/$threshold — ${threshold - friendship} more for $targets"

    /** Returns null when this individual can never satisfy the rule. */
    private fun evaluate(
        rule: EvolutionRule,
        mon: ParsedPokemon,
        pack: GameDataPack,
        gameId: Int,
        itemName: (Int) -> String,
        holdsEverstone: Boolean
    ): Candidate? {
        val target = pack.getSpeciesByRomSpeciesId(rule.targetSpeciesId)?.name ?: "Unknown Species #${rule.targetSpeciesId}"
        if (rule.requiresClock && gameId in GAMES_WITHOUT_CLOCK) {
            val reason = "$target is not possible in FireRed/LeafGreen, which have no clock"
            return Candidate(EvolutionOption(target, rule.method, EvolutionReadiness.UNAVAILABLE_IN_GAME, reason, false), null)
        }
        val details = mutableListOf<String>()
        var unmet = rule.method == EvolutionMethod.TRADE || rule.method == EvolutionMethod.OTHER
        var friendshipThreshold: Int? = null

        for (condition in rule.conditions) {
            when (condition) {
                is EvolutionCondition.MinFriendship -> friendshipThreshold = condition.value
                is EvolutionCondition.KnowsMove -> {
                    details += "knowing ${pack.resolveMove(condition.moveId).name}"
                    if (condition.moveId !in mon.moves) unmet = true
                }
                is EvolutionCondition.HoldsItem -> {
                    details += "holding ${itemName(condition.itemId)}"
                    if (!mon.heldItemKnown || mon.heldItem != condition.itemId) unmet = true
                }
                is EvolutionCondition.AttackVsDefense -> {
                    details += when (condition.sign) {
                        1 -> "with Attack above Defense"
                        -1 -> "with Attack below Defense"
                        else -> "with Attack equal to Defense"
                    }
                    if (mon.attack.compareTo(mon.defense) != condition.sign) unmet = true
                }
                is EvolutionCondition.Gender -> when (isFemale(mon, pack)) {
                    null -> {
                        details += if (condition.female) "if female" else "if male"
                        unmet = true
                    }
                    condition.female -> Unit
                    else -> return null
                }
                is EvolutionCondition.UpperPidMod10 ->
                    if (((mon.pid ushr 16) and 0xFFFF).toInt() % 10 !in condition.min..condition.max) return null
                is EvolutionCondition.PidMod100 ->
                    if (((mon.pid and 0xFFFFFFFFL) % 100).toInt() !in condition.min..condition.max) return null
                is EvolutionCondition.AmpedNature ->
                    if ((mon.nature in AMPED_NATURES) != condition.amped) return null
                is EvolutionCondition.Circumstance -> {
                    details += condition.text
                    if (!condition.routine) unmet = true
                }
            }
        }

        val needsLevelUp = rule.method == EvolutionMethod.LEVEL_UP
        // Retail Gen III has no way to trigger a level-up evolution once a Pokémon is Lv. 100.
        val noLevelsLeft = needsLevelUp && mon.level >= 100 && pack.generation == 3
        val levelGap = if (needsLevelUp) (rule.level - mon.level).coerceAtLeast(0) else 0
        val friendshipGap = ((friendshipThreshold ?: 0) - mon.friendship).coerceAtLeast(0)
        val readiness = when {
            rule.unavailableReason != null -> EvolutionReadiness.UNAVAILABLE_IN_GAME
            unmet || noLevelsLeft -> EvolutionReadiness.FUTURE
            levelGap == 0 && friendshipGap == 0 -> EvolutionReadiness.READY_NOW
            levelGap <= APPROACHING_LEVELS && friendshipGap <= APPROACHING_FRIENDSHIP -> EvolutionReadiness.APPROACHING
            else -> EvolutionReadiness.FUTURE
        }

        val action = when {
            rule.unavailableReason != null -> "$target is not possible"
            noLevelsLeft -> "$target needs a level-up, but this Pokémon is already Lv. 100"
            levelGap > 0 -> "$levelGap ${if (levelGap == 1) "level" else "levels"} to $target (Lv. ${rule.level})"
            friendshipGap > 0 -> friendshipText(mon.friendship, friendshipThreshold!!, target)
            rule.method == EvolutionMethod.LEVEL_UP -> "Level up to evolve into $target"
            rule.method == EvolutionMethod.USE_ITEM -> "Use ${itemName(rule.itemId)} to evolve into $target"
            rule.method == EvolutionMethod.TRADE -> "Trade to evolve into $target"
            else -> "$target:"
        }
        if (levelGap > 0 && friendshipGap > 0) details.add(0, "with friendship ${mon.friendship}/$friendshipThreshold")
        val summary = (listOf(action) + details.joinToString(", ")).filter { it.isNotEmpty() }.joinToString(" ") +
            ((rule.unavailableReason ?: rule.note)?.let { " ($it)" } ?: "")
        return Candidate(
            EvolutionOption(
                target, rule.method, readiness, summary,
                blockedByEverstone = holdsEverstone && !rule.ignoresEverstone && rule.unavailableReason == null
            ),
            friendshipThreshold.takeIf { levelGap == 0 && friendshipGap > 0 }
        )
    }

    /** Null when the pack does not know the species' gender ratio, or the species is genderless. */
    private fun isFemale(mon: ParsedPokemon, pack: GameDataPack): Boolean? =
        when (val ratio = pack.getSpeciesByRomSpeciesId(mon.species)?.genderRatio) {
            null, 255 -> null
            0 -> false
            254 -> true
            else -> ratio > (mon.pid and 0xFF).toInt()
        }
}
