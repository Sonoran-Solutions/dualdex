package com.dualdex.companion.ui

import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.DamageBlockerPresentation
import com.dualdex.battle.DamageConfidence
import com.dualdex.battle.EffectivenessLabel
import com.dualdex.battle.EffectivenessTone
import com.dualdex.battle.FoeSlot
import com.dualdex.battle.MovePresentation
import com.dualdex.battle.MoveTileModels
import com.dualdex.battle.ParticipantSummaryBuilder
import com.dualdex.battle.PartyMovePp
import com.dualdex.battle.StatStages
import com.dualdex.battle.SwitchDefenseTone
import com.dualdex.battle.SwitchRecommendation
import com.dualdex.calculator.CalcSupport
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveDatabase
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.romhack.RomHackProfile
import kotlin.math.abs
import com.dualdex.battle.SpeedComparison as BattleSpeedComparison

/** Layouts of the single-screen glance HUD (plan §3.3 / §5.1 #1), chosen by the host from its band height. */
enum class BattleGlanceDisplayMode { HIDDEN, FLOATING_PEEK_PILL, COMPACT_STRIP_1ROW, TACTICAL_HUD_2ROW }

/** One of the six party mini-bars. */
data class PartyGlanceSlot(
    val index: Int,
    val label: String,
    val hpFraction: Float,
    val isFainted: Boolean,
    val statusTag: String?,
    val isLead: Boolean,
    val isEmpty: Boolean,
    /** An unhatched Egg: occupies a slot but can never battle or lead. */
    val isEgg: Boolean = false
)

/** One chip of the compact 2×2 move grid. Empty move slots are omitted. */
data class MoveGlanceChip(
    val moveName: String,
    val typeName: String,
    /** Null when hidden by the user's setting or when no label is available. */
    val effectivenessLabel: String?,
    /** Null when hidden by the user's setting or while the calculation is still pending. */
    val damageSummary: String?,
    val isBest: Boolean,
    val effectivenessTone: EffectivenessTone = EffectivenessTone.UNKNOWN,
    /** Source move slot (0..3); chips are compacted, so this is not always the chip's position. */
    val slot: Int = -1
)

/** The battle pages of the glance HUD, in swipe order. */
enum class GlanceHudPane(val label: String) {
    MOVES("Moves"),
    SWITCH_ADVISOR("Switch"),
    FOE_TEAM("Foe team")
}

/**
 * Which battle page is showing and which move is expanded on it. Transitions that change nothing
 * return the same instance, so polling never allocates here.
 */
data class GlanceHudPagerState(
    val pane: GlanceHudPane = GlanceHudPane.MOVES,
    /** Source slot of the move whose breakdown is open; only ever set on [GlanceHudPane.MOVES]. */
    val expandedMoveSlot: Int? = null,
    private val battlerIndex: Int? = null
) {
    fun show(target: GlanceHudPane): GlanceHudPagerState =
        if (target == pane) this else copy(pane = target, expandedMoveSlot = null)

    /** The pager button: wraps around so one target reaches every page. */
    fun cycled(): GlanceHudPagerState = show(GlanceHudPane.entries[(pane.ordinal + 1) % GlanceHudPane.entries.size])

    /** A finger moving left shows the next page. Stops at the ends; short or vertical drags do nothing. */
    fun swiped(dx: Float, dy: Float, thresholdPx: Float): GlanceHudPagerState {
        if (abs(dx) < thresholdPx || abs(dx) <= abs(dy)) return this
        val target = pane.ordinal + if (dx < 0) 1 else -1
        return show(GlanceHudPane.entries[target.coerceIn(0, GlanceHudPane.entries.lastIndex)])
    }

    fun toggleMove(slot: Int): GlanceHudPagerState =
        if (pane != GlanceHudPane.MOVES) this else copy(expandedMoveSlot = slot.takeIf { it != expandedMoveSlot })

    /** The 1-row strip has no chips: each tap opens the next move, strongest first, then closes. */
    fun cycleMove(moves: List<MoveGlanceChip>): GlanceHudPagerState {
        if (pane != GlanceHudPane.MOVES) return this
        val order = moves.sortedByDescending { it.isBest }.map { it.slot }
        return copy(expandedMoveSlot = order.getOrNull(order.indexOf(expandedMoveSlot) + 1))
    }

    /** Leaving battle starts over; switching the active Pokémon closes a breakdown of the old one's move. */
    fun forBattle(inBattle: Boolean, activePlayerIndex: Int): GlanceHudPagerState = when {
        !inBattle -> if (this == INITIAL) this else INITIAL
        battlerIndex == activePlayerIndex -> this
        else -> copy(expandedMoveSlot = null, battlerIndex = activePlayerIndex)
    }

    companion object {
        val INITIAL = GlanceHudPagerState()
    }
}

/**
 * The opened move. Number fields are null unless the calculator returned that number for this
 * exact matchup; [note] then says why, in the Battle tab's own words.
 */
data class MoveGlanceBreakdown(
    val slot: Int,
    val moveName: String,
    val typeName: String,
    val hpRange: String?,
    val percentRange: String?,
    val koChance: String?,
    val effectivenessLabel: String?,
    val effectivenessTone: EffectivenessTone,
    val note: String?
) {
    val damageLine: String? get() = listOfNotNull(hpRange, percentRange, koChance).joinToString(" · ").ifEmpty { null }

    val spoken: String
        get() = listOfNotNull(
            moveName, typeName.ifBlank { null }, effectivenessLabel,
            damageLine?.replace("–", " to ")?.replace("%", " percent")?.replace("~", "about "), note
        ).joinToString(", ")
}

enum class SwitchAdviceStatus { UNAVAILABLE, PENDING, READY }

/** One switch-in, worded by [com.dualdex.battle.SwitchAdvisor]. */
data class SwitchGlanceRow(
    val slot: Int,
    val name: String,
    val reason: String,
    val offense: String,
    val defense: String,
    val confidence: String,
    val defenseTone: SwitchDefenseTone
)

/** [name] is null until that foe has been revealed this battle. */
data class FoeGlanceSlot(val slot: Int, val name: String?, val isActive: Boolean, val isFainted: Boolean)

/**
 * Who moves first on known stats and stages. Named with the `Glance` prefix because
 * `BattleConsoleScreenView` star-imports `com.dualdex.battle.SpeedComparison` into this package,
 * and a same-package `SpeedComparison` would shadow it there.
 */
enum class GlanceSpeedComparison { FASTER, SLOWER, TIE, UNKNOWN }

/** Everything the glance HUD draws. Data class so an unchanged 10 Hz poll skips the re-bind. */
data class BattleGlanceSnapshot(
    val isInBattle: Boolean,
    val romTitle: String,
    val routeLabel: String?,
    val nuzlockeStatusLabel: String?,
    /** Always [BattleGlanceHudModel.PARTY_SLOTS] entries. */
    val partySlots: List<PartyGlanceSlot>,
    val playerName: String?,
    val playerLevel: Int,
    val playerHpPct: Int,
    val playerTypes: List<String>,
    val enemyName: String?,
    val enemyLevel: Int,
    val enemyHpPct: Int,
    val enemyTypes: List<String>,
    val speedComparison: GlanceSpeedComparison,
    val moves: List<MoveGlanceChip>,
    /** One line for the 1-row strip; null when no move can be singled out. */
    val topMoveSummary: String?,
    val pane: GlanceHudPane = GlanceHudPane.MOVES,
    val expandedMove: MoveGlanceBreakdown? = null,
    val switchRows: List<SwitchGlanceRow> = emptyList(),
    /** Why [switchRows] is empty; null when it is not, or on another page. */
    val switchNote: String? = null,
    val foeTeam: List<FoeGlanceSlot> = emptyList()
) {
    val foeRevealedCount: Int get() = foeTeam.count { it.name != null }
    val foeFaintedCount: Int get() = foeTeam.count { it.isFainted }
    val foeTeamSummary: String
        get() = if (foeTeam.isEmpty()) "No trainer team to show"
        else "Seen $foeRevealedCount/${foeTeam.size} · Fainted $foeFaintedCount"

    val hasRom: Boolean get() = romTitle.isNotBlank()
    val partyCount: Int get() = partySlots.count { !it.isEmpty }
    /** Occupied slots that can be sent out at all (Eggs excluded). */
    val battlerCount: Int get() = partySlots.count { !it.isEmpty && !it.isEgg }
    val eggCount: Int get() = partySlots.count { !it.isEmpty && it.isEgg }
    val healthyCount: Int get() = partySlots.count { !it.isEmpty && !it.isEgg && !it.isFainted }

    /** Text of the floating peek pill. */
    val peekLabel: String
        get() = when {
            isInBattle && enemyName != null -> "Battle · Foe $enemyHpPct%"
            isInBattle -> "Battle"
            partyCount == 0 -> if (hasRom) "Companion" else "No game"
            battlerCount == 0 -> listOfNotNull("Eggs $eggCount", routeLabel).joinToString(" · ")
            else -> listOfNotNull("Party $healthyCount/$battlerCount", routeLabel).joinToString(" · ")
        }

    /** Spoken summary for the pill and the expand button. */
    val spokenSummary: String
        get() = if (isInBattle) {
            listOfNotNull(
                "In battle",
                playerName?.let { "$it $playerHpPct percent HP" },
                enemyName?.let { "foe $it $enemyHpPct percent HP" },
                BattleGlanceHudModel.speedSpoken(speedComparison),
                topMoveSummary?.let { "best move ${it.replace("–", " to ").replace("%", " percent")}" }
            ).joinToString(", ")
        } else {
            listOfNotNull(
                when {
                    partyCount == 0 -> if (hasRom) "No party" else "No game loaded"
                    battlerCount == 0 -> "No Pokémon able to battle"
                    else -> "Party $healthyCount of $battlerCount able to battle"
                },
                routeLabel,
                nuzlockeStatusLabel
            ).joinToString(", ")
        }
}

/**
 * Pure presentation rules for [BattleGlanceHudView]. Nothing is calculated here: names and types
 * come from [ParticipantSummaryBuilder], status tags and HP scaling from [PartySlotModel], move
 * text from [MoveTileModels] and turn order from the battle console's speed comparison.
 */
object BattleGlanceHudModel {
    const val PARTY_SLOTS = PartySlotModel.SLOT_COUNT
    private const val HP_FRACTION_SCALE = 1000
    const val MAX_SWITCH_ROWS = 3

    /** The no-ROM / nothing-read state: six empty slots and no labels. */
    val EMPTY: BattleGlanceSnapshot = BattleGlanceSnapshot(
        isInBattle = false,
        romTitle = "",
        routeLabel = null,
        nuzlockeStatusLabel = null,
        partySlots = List(PARTY_SLOTS) { emptySlot(it) },
        playerName = null,
        playerLevel = 0,
        playerHpPct = 0,
        playerTypes = emptyList(),
        enemyName = null,
        enemyLevel = 0,
        enemyHpPct = 0,
        enemyTypes = emptyList(),
        speedComparison = GlanceSpeedComparison.UNKNOWN,
        moves = emptyList(),
        topMoveSummary = null
    )

    /**
     * The opponent the HUD may name, by the Battle tab's rule: only when the native resolution
     * says SLOT (or the user picked a doubles target), never a guessed slot 0.
     */
    fun resolveActiveEnemy(
        isInBattle: Boolean,
        enemyParty: List<ParsedPokemon?>,
        activeEnemyIndex: Int,
        resolution: ActiveEnemyResolution,
        doublesTargetChosen: Boolean = false
    ): ParsedPokemon? =
        if (isInBattle && (resolution.hasResolvedSlot || doublesTargetChosen)) {
            enemyParty.getOrNull(activeEnemyIndex)?.takeIf { isUsable(it) && !it.isEgg }
        } else {
            null
        }

    /**
     * @param enemy the resolved opponent (see [resolveActiveEnemy]); ignored out of battle.
     * @param activeBattler the player's active Pokémon as the battle holds it; the party record stands
     *   in when null. A Game Boy party record does not have the stats used in battle.
     * @param movePresentations the active Pokémon's moves by source slot, as the Battle tab
     *   computes them; empty while pending, in which case chips show names only.
     * @param livePlayerMoves the active Pokémon's observed moves ([PartyMovePp.observedMoves]), null
     *   when unread, in which case its party moves are shown.
     * @param pager the page to present, and the move to break down on it.
     * @param switchRecommendations ranked by [com.dualdex.battle.SwitchAdvisor]; shown only when
     *   [switchStatus] is READY.
     * @param foeSlots trainer team from [com.dualdex.battle.FoeTeamTracker], which hides unseen foes.
     * @param areaKey Nuzlocke area key (`mapGroup:mapNum`) of a valid player location.
     */
    fun buildSnapshot(
        romTitle: String,
        isInBattle: Boolean,
        party: List<ParsedPokemon>,
        activePlayerIndex: Int,
        enemy: ParsedPokemon?,
        playerStages: StatStages?,
        enemyStages: StatStages?,
        profile: RomHackProfile,
        dataPack: GameDataPack,
        movePresentations: List<MovePresentation?> = emptyList(),
        livePlayerMoves: List<Int>? = null,
        routeName: String? = null,
        areaKey: String? = null,
        nuzlocke: NuzlockeRunState? = null,
        showDamage: Boolean = true,
        showEffectiveness: Boolean = true,
        activeBattler: ParsedPokemon? = null,
        pager: GlanceHudPagerState = GlanceHudPagerState.INITIAL,
        switchStatus: SwitchAdviceStatus = SwitchAdviceStatus.UNAVAILABLE,
        switchRecommendations: List<SwitchRecommendation> = emptyList(),
        foeSlots: List<FoeSlot> = emptyList()
    ): BattleGlanceSnapshot {
        // Out of battle the lead is the first Pokémon Gen III would send out: Eggs are skipped.
        val leadIndex = if (isInBattle) {
            PartySlotModel.resolveActiveLeadIndex(true, activePlayerIndex, party.size)
        } else {
            party.indexOfFirst { isUsable(it) && !it.isEgg }
        }
        val slots = List(PARTY_SLOTS) { index ->
            val mon = party.getOrNull(index)?.takeIf { isUsable(it) } ?: return@List emptySlot(index)
            PartyGlanceSlot(
                index = index,
                label = if (mon.isEgg) "Egg" else ParticipantSummaryBuilder.build(mon, index, profile, null, null, dataPack).displayName,
                hpFraction = if (mon.isEgg) 0f else PartySlotModel.scaledHp(mon.currentHp, mon.maxHp, HP_FRACTION_SCALE) / HP_FRACTION_SCALE.toFloat(),
                isFainted = !mon.isEgg && mon.maxHp > 0 && mon.currentHp <= 0,
                statusTag = PartySlotModel.statusLabel(mon),
                isLead = index == leadIndex && !mon.isEgg,
                isEmpty = false,
                isEgg = mon.isEgg
            )
        }

        val active = (activeBattler?.takeIf { isInBattle } ?: party.getOrNull(leadIndex))?.takeIf { isUsable(it) && !it.isEgg }
        val foe = enemy?.takeIf { isInBattle && isUsable(it) && !it.isEgg }
        val activeSummary = active?.let { ParticipantSummaryBuilder.build(it, leadIndex, profile, playerStages, null, dataPack) }
        val foeSummary = foe?.let { ParticipantSummaryBuilder.build(it, 0, profile, enemyStages, null, dataPack) }

        val speed = if (isInBattle && active != null && foe != null) {
            speedOf(
                BattleSpeedComparison.ofBattlers(active, playerStages, foe, enemyStages, dataPack)
            )
        } else {
            GlanceSpeedComparison.UNKNOWN
        }

        val moves = if (isInBattle && active != null && activeSummary != null) {
            moveChips(PartyMovePp.currentMoves(active, livePlayerMoves), foe, dataPack, movePresentations, showDamage, showEffectiveness)
        } else {
            emptyList()
        }
        val best = moves.firstOrNull { it.isBest }
        val pane = if (isInBattle) pager.pane else GlanceHudPane.MOVES
        val expanded = pager.expandedMoveSlot?.let { slot -> moves.firstOrNull { it.slot == slot } }
        val switchRows = if (pane == GlanceHudPane.SWITCH_ADVISOR && switchStatus == SwitchAdviceStatus.READY) {
            switchRows(switchRecommendations)
        } else {
            emptyList()
        }

        return BattleGlanceSnapshot(
            isInBattle = isInBattle,
            romTitle = romTitle,
            routeLabel = routeName?.takeIf { it.isNotBlank() } ?: areaKey?.let { "Area $it" },
            nuzlockeStatusLabel = nuzlockeLabel(nuzlocke, areaKey),
            partySlots = slots,
            playerName = activeSummary?.displayName,
            playerLevel = active?.level ?: 0,
            playerHpPct = active?.let { hpPercent(it.currentHp, it.maxHp) } ?: 0,
            playerTypes = activeSummary?.typeNames.orEmpty(),
            enemyName = foeSummary?.displayName,
            enemyLevel = foe?.level ?: 0,
            enemyHpPct = foe?.let { hpPercent(it.currentHp, it.maxHp) } ?: 0,
            enemyTypes = foeSummary?.typeNames.orEmpty(),
            speedComparison = speed,
            moves = moves,
            topMoveSummary = best?.let {
                listOfNotNull(it.moveName, it.damageSummary, it.effectivenessLabel).joinToString(" · ")
            },
            pane = pane,
            expandedMove = expanded?.let {
                moveBreakdown(it, movePresentations.getOrNull(it.slot), foe?.maxHp, showDamage)
            },
            switchRows = switchRows,
            switchNote = if (pane == GlanceHudPane.SWITCH_ADVISOR && switchRows.isEmpty()) {
                switchNote(switchStatus, switchRecommendations.isNotEmpty())
            } else {
                null
            },
            foeTeam = if (isInBattle) {
                foeSlots.map { FoeGlanceSlot(it.slot, it.name(dataPack), it.active, it.fainted) }
            } else {
                emptyList()
            }
        )
    }

    /**
     * The advisor's best [MAX_SWITCH_ROWS], leaving out Pokémon a known hit could knock out on the
     * way in. A foe move the calculator refused stays visible as the row's "Threat unknown".
     */
    fun switchRows(recommendations: List<SwitchRecommendation>): List<SwitchGlanceRow> =
        recommendations.asSequence()
            .filter { it.defenseTone != SwitchDefenseTone.DANGER }
            .take(MAX_SWITCH_ROWS)
            .map {
                SwitchGlanceRow(
                    slot = it.slot,
                    name = it.displayName,
                    reason = it.reasonTag,
                    offense = it.offenseSummary,
                    defense = it.defenseBadge,
                    confidence = it.confidenceTier.badgeLabel,
                    defenseTone = it.defenseTone
                )
            }
            .toList()

    private fun switchNote(status: SwitchAdviceStatus, hadCandidates: Boolean): String = when (status) {
        SwitchAdviceStatus.PENDING -> "Calculating switch-ins…"
        SwitchAdviceStatus.UNAVAILABLE -> "Needs a single known foe and a healthy bench"
        SwitchAdviceStatus.READY -> if (hadCandidates) "No safe switch-in found" else "No switch estimate for this matchup"
    }

    /** Same wording and rounding as the chip and the Battle tab's details; never fills in a missing number. */
    fun moveBreakdown(
        chip: MoveGlanceChip,
        pres: MovePresentation?,
        defenderMaxHp: Int?,
        showDamage: Boolean
    ): MoveGlanceBreakdown {
        val known = pres?.takeIf { it.moveId > 0 }
        val refused = known?.damageConfidence == DamageConfidence.UNAVAILABLE
        val hasRange = known != null && showDamage && !known.isStatMove && known.repeatedStrike == null &&
            known.maxDamage > 0 && !refused
        val estimate = known != null && (known.calculatorSupport == CalcSupport.ESTIMATED ||
            known.damageConfidence == DamageConfidence.ESTIMATE)
        val prefix = if (estimate) "~" else ""
        val note = when {
            known == null -> "Calculating…"
            !showDamage -> "Damage is hidden in Settings"
            known.isStatMove -> "Status move · no direct damage"
            // Before any damage text: a refusal may still carry leftover figures.
            refused -> known.damageUnavailableText
            hasRange -> listOfNotNull(
                "Estimate".takeIf { estimate },
                known.damageScope,
                DamageBlockerPresentation.ignoredText(known.damageIgnoredMechanics).trim().ifEmpty { null }
            ).joinToString(" · ").ifEmpty { null }
            // Leads the text: the hit counts run over several lines and the HUD clips the last ones.
            known.repeatedStrike != null -> (if (estimate) "Estimate · " else "") + known.repeatedStrike.presentation
            else -> known.damageDisplayText
        }
        return MoveGlanceBreakdown(
            slot = chip.slot,
            moveName = chip.moveName,
            typeName = chip.typeName,
            hpRange = if (hasRange) "$prefix${known!!.minDamage}–${known.maxDamage} HP" else null,
            percentRange = defenderMaxHp?.takeIf { hasRange && it > 0 }?.let {
                "$prefix${known!!.minDamage * 100 / it}–${known.maxDamage * 100 / it}%"
            },
            koChance = known?.koChanceText?.takeIf { hasRange && it.isNotBlank() },
            effectivenessLabel = chip.effectivenessLabel,
            effectivenessTone = chip.effectivenessTone,
            note = note
        )
    }

    /** 0..100, clamped, and never 0 while the Pokémon still has HP (`GetScaledHPFraction`). */
    fun hpPercent(currentHp: Int, maxHp: Int): Int = PartySlotModel.scaledHp(currentHp, maxHp, 100)

    /** Nuzlocke label for the current area, worded like the Party screen's area pill. */
    fun nuzlockeLabel(state: NuzlockeRunState?, areaKey: String?): String? {
        if (state == null || !state.enabled) return null
        if (areaKey == null) return "Nuzlocke: —"
        return "Nuzlocke: ${state.encounters[areaKey]?.outcome?.label ?: "Open"}"
    }

    fun speedOf(comparison: BattleSpeedComparison): GlanceSpeedComparison = when {
        comparison.playerMovesFirst == true -> GlanceSpeedComparison.FASTER
        comparison.playerMovesFirst == false -> GlanceSpeedComparison.SLOWER
        comparison.isSpeedTie -> GlanceSpeedComparison.TIE
        else -> GlanceSpeedComparison.UNKNOWN
    }

    /** Badge text; null when the order is unknown so the badge is hidden rather than guessed. */
    fun speedBadge(comparison: GlanceSpeedComparison): String? = when (comparison) {
        GlanceSpeedComparison.FASTER -> "⚡ FAST"
        GlanceSpeedComparison.SLOWER -> "SLOW"
        GlanceSpeedComparison.TIE -> "TIE"
        GlanceSpeedComparison.UNKNOWN -> null
    }

    fun speedSpoken(comparison: GlanceSpeedComparison): String? = when (comparison) {
        GlanceSpeedComparison.FASTER -> "you are faster"
        GlanceSpeedComparison.SLOWER -> "you are slower"
        GlanceSpeedComparison.TIE -> "speed tie"
        GlanceSpeedComparison.UNKNOWN -> null
    }

    private fun isRefused(pres: MovePresentation?) =
        pres != null && !pres.isStatMove && pres.damageConfidence == DamageConfidence.UNAVAILABLE

    private fun isUsable(mon: ParsedPokemon): Boolean = !mon.isEmpty && mon.isValid

    private fun emptySlot(index: Int) = PartyGlanceSlot(
        index = index, label = "", hpFraction = 0f, isFainted = false, statusTag = null, isLead = false, isEmpty = true
    )

    private fun moveChips(
        currentMoves: List<Int>,
        defender: ParsedPokemon?,
        dataPack: GameDataPack,
        presentations: List<MovePresentation?>,
        showDamage: Boolean,
        showEffectiveness: Boolean
    ): List<MoveGlanceChip> {
        val defenderMaxHp = defender?.maxHp?.takeIf { it > 0 }
        val slots = (0 until MoveTileModels.MOVE_SLOTS).filter { (currentMoves.getOrNull(it) ?: 0) > 0 }
        val known = slots.mapNotNull { slot ->
            presentations.getOrNull(slot)?.takeIf { it.moveId > 0 }?.let { slot to it }
        }.toMap()
        val tiles = known.mapValues { (_, pres) ->
            MoveTileModels.from(pres, defenderMaxHp, showDamage, showEffectiveness, selectionAllowed = false)
        }

        // The strongest usable hit, but only from what the user has chosen to see.
        val usable = slots.filter { tiles[it]?.outOfPp == false }
        val byDamage = if (showDamage) {
            usable.filter { (known[it]?.maxDamage ?: 0) > 0 && !isRefused(known[it]) }.maxByOrNull { known[it]?.maxDamage ?: 0 }
        } else {
            null
        }
        val bestSlot = byDamage ?: if (showEffectiveness) {
            usable.firstOrNull { known[it]?.effectiveness == EffectivenessLabel.EXTREMELY_EFFECTIVE.displayName }
                ?: usable.firstOrNull { tiles[it]?.effectivenessTone == EffectivenessTone.STRONG }
        } else {
            null
        }

        return slots.map { slot ->
            val tile = tiles[slot]
            if (tile == null) {
                MoveGlanceChip(
                    // Same pack-aware lookup as the calculation, so ROM hacks never flash a vanilla name.
                    moveName = MoveDatabase.get(currentMoves[slot], dataPack).name,
                    typeName = "",
                    effectivenessLabel = null,
                    damageSummary = null,
                    isBest = false,
                    slot = slot
                )
            } else {
                MoveGlanceChip(
                    moveName = tile.name,
                    typeName = tile.typeName,
                    effectivenessLabel = tile.effectivenessText,
                    // The tile text reads only the figures, which a refusal may have left behind.
                    damageSummary = if (showDamage && isRefused(known[slot])) "Damage n/a" else tile.damageText,
                    isBest = slot == bestSlot,
                    effectivenessTone = if (tile.effectivenessText != null) tile.effectivenessTone else EffectivenessTone.UNKNOWN,
                    slot = slot
                )
            }
        }
    }
}

/**
 * Battle-start behaviour while the companion sheet is collapsed (plan §3.4, the modal-mode half
 * of `BattleAutoOpenReturn`): a new battle pulses the peek pill and never opens the sheet over
 * gameplay; dismissing the sheet mid-battle silences that battle; and a repeated emission of the
 * same battle state (resize, layout transition, re-attach) changes nothing.
 */
class SingleScreenBattlePeekPolicy {
    var inBattle: Boolean = false
        private set
    var battleGeneration: Int = 0
        private set
    var dismissedInBattleGeneration: Int? = null
        private set
    var pulseActive: Boolean = false
        private set

    val shouldShowBattlePulse: Boolean
        get() = inBattle && pulseActive && !isAutoReopenSuppressedForCurrentBattle

    val isAutoReopenSuppressedForCurrentBattle: Boolean
        get() = inBattle && dismissedInBattleGeneration == battleGeneration

    fun onBattleStateChanged(nowInBattle: Boolean, isSheetOpen: Boolean) {
        if (nowInBattle == inBattle) return
        inBattle = nowInBattle
        dismissedInBattleGeneration = null
        if (nowInBattle) {
            battleGeneration++
            pulseActive = !isSheetOpen
        } else {
            pulseActive = false
        }
    }

    fun onSheetDismissedByUser() {
        if (!inBattle) return
        dismissedInBattleGeneration = battleGeneration
        pulseActive = false
    }

    fun onSheetOpened() {
        pulseActive = false
    }
}
