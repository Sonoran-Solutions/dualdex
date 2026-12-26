package com.dualdex.companion.ui

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.gen12.Gen2HiddenPower
import com.dualdex.pokemon.gen12.Gen2Items
import com.dualdex.pokemon.gen12.Gen2MapNames
import com.dualdex.pokemon.resolveMove

/** Frame states of an in-game-style party slot (issue #151). */
enum class SlotFrame { NORMAL, SELECTED, FAINTED, SELECTED_FAINTED, NO_HP, NO_HP_SELECTED, EMPTY }

/** Six canonical GBA pixel-grid slot visual states (eggs and empty slots share the no-HP states). */
enum class PartySlotVisualState { NORMAL, SELECTED, FAINTED, SELECTED_FAINTED, NO_HP_NORMAL, NO_HP_SELECTED }

/** Gen 3 HP bar colour bands (`GetHPBarLevel`). */
enum class HpBarLevel { GREEN, YELLOW, RED, EMPTY }

/** Everything one slot draws. Data class so an unchanged 10 Hz poll skips the re-render. */
data class PartySlotState(
    val name: String,
    val level: Int,
    val currentHp: Int,
    val maxHp: Int,
    val status: String?,
    val gender: Char?,
    val shiny: Boolean,
    val isEgg: Boolean,
    val selected: Boolean,
    val isFallenNuzlocke: Boolean = false,
    val isActiveLead: Boolean = false,
) {
    val frame: SlotFrame get() = PartySlotModel.frameFor(this)
    val visualState: PartySlotVisualState get() = PartySlotModel.visualStateFor(this)
}

/** One cell of the Status page's stat grid. */
data class PartyStatCell(val label: String, val value: String, val detail: String)

/**
 * Where a slot's text and HP bar go, in GBA pixels from the window's top-left corner.
 * [textX] is the left edge of the level, HP bar, HP number and status column.
 */
data class PartySlotLayout(
    val textX: Int,
    val levelY: Int,
    val badgeY: Int,
    val nameY: Int,
    val hpBarY: Int,
    val hpTextY: Int,
    val statusX: Int,
    val statusY: Int,
    val compactBall: Boolean
)

/**
 * How the six slots are arranged at an integer GBA pixel scale. [cellWidth] is the pixel width
 * each slot view gets; the rendered slot `(windowWidth + 2 * PAD) * scale` never exceeds it.
 */
data class PartyGridSpec(val columns: Int, val rows: Int, val scale: Int, val windowWidth: Int, val cellWidth: Int) {
    val slotPixelWidth: Int get() = (windowWidth + PartySlotModel.PAD * 2) * scale
    val slotPixelHeight: Int get() = PartySlotModel.slotViewHeight * scale
    fun totalHeight(gapPx: Int): Int = slotPixelHeight * rows + gapPx * (rows - 1)
}

/**
 * Pure presentation rules for the party slots, kept free of Android types so they are unit tested.
 * Thresholds follow the public pret decompilations' `battle_interface.c`; nothing is copied from
 * game assets.
 */
object PartySlotModel {
    /** Logical (GBA pixel) height of the slot window, and its minimum width. */
    const val WINDOW_HEIGHT = 46
    const val MIN_WINDOW_WIDTH = 80
    /** Logical padding around the window, used by the controller-focus cursor. */
    const val PAD = 2
    const val SLOT_COUNT = 6
    private const val HEALTHBAR_PIXELS = 48

    /** `GetScaledHPFraction`: never 0 while the Pokémon still has HP. */
    fun scaledHp(hp: Int, maxHp: Int, scale: Int): Int {
        if (maxHp <= 0 || hp <= 0) return 0
        val result = (hp.coerceAtMost(maxHp) * scale) / maxHp
        return if (result == 0) 1 else result
    }

    /** `GetHPBarLevel`: full is green; then >50% green, >20% yellow, otherwise red. */
    fun hpBarLevel(hp: Int, maxHp: Int): HpBarLevel {
        if (maxHp > 0 && hp >= maxHp) return HpBarLevel.GREEN
        val fraction = scaledHp(hp, maxHp, HEALTHBAR_PIXELS)
        return when {
            fraction > HEALTHBAR_PIXELS * 50 / 100 -> HpBarLevel.GREEN
            fraction > HEALTHBAR_PIXELS * 20 / 100 -> HpBarLevel.YELLOW
            fraction > 0 -> HpBarLevel.RED
            else -> HpBarLevel.EMPTY
        }
    }

    /**
     * The one HP colour authority for the Party screen: the slot bar and the detail meter both
     * map [hpBarLevel] through this, so the same Pokémon never shows two different bands.
     */
    fun hpColor(hp: Int, maxHp: Int): Int = when (hpBarLevel(hp, maxHp)) {
        HpBarLevel.GREEN -> DualDexTheme.Color.success
        HpBarLevel.YELLOW -> DualDexTheme.Color.warning
        HpBarLevel.RED, HpBarLevel.EMPTY -> DualDexTheme.Color.danger
    }

    /** Symbol counterpart of [hpColor], from the same bands. */
    fun hpSeverity(hp: Int, maxHp: Int): SemanticBadges.HpSeverity = when {
        maxHp <= 0 -> SemanticBadges.HpSeverity.UNKNOWN
        else -> when (hpBarLevel(hp, maxHp)) {
            HpBarLevel.GREEN -> SemanticBadges.HpSeverity.HEALTHY
            HpBarLevel.YELLOW -> SemanticBadges.HpSeverity.CAUTION
            HpBarLevel.RED -> SemanticBadges.HpSeverity.CRITICAL
            HpBarLevel.EMPTY -> SemanticBadges.HpSeverity.FAINTED
        }
    }

    /**
     * Status badge text. Uses the same bit layout as the calculator's live read; fainted wins.
     * A non-zero condition matching no known bit shows "???" rather than looking healthy.
     */
    fun statusLabel(mon: ParsedPokemon): String? {
        if (mon.isEgg) return null
        if (mon.maxHp > 0 && mon.currentHp <= 0) return "FNT"
        val s = mon.statusCondition
        return when {
            s == 0L -> null
            (s and (1L shl 7)) != 0L -> "TOX"
            (s and (1L shl 3)) != 0L -> "PSN"
            (s and (1L shl 4)) != 0L -> "BRN"
            (s and (1L shl 5)) != 0L -> "FRZ"
            (s and (1L shl 6)) != 0L -> "PAR"
            (s and 0x7L) != 0L -> "SLP"
            else -> "???"
        }
    }

    /**
     * Gen 3 gender from the species gender-ratio byte and the personality value
     * (`GetGenderFromSpeciesAndPersonality`). Null when unknown or genderless.
     */
    fun gender(pid: Long, genderRatio: Int?): Char? = when (genderRatio) {
        null, 255 -> null
        0 -> '♂'
        254 -> '♀'
        else -> if (genderRatio > (pid and 0xFF).toInt()) '♀' else '♂'
    }

    /**
     * The six stat grid cells in HP/Atk/Def/SpA/SpD/Spe order. Gen 1/2 records carry DVs in the IV
     * fields and 16-bit Stat Exp in the EV fields; Gen 1 has one Special, so its fifth cell is null.
     */
    fun statCells(mon: ParsedPokemon, generation: Int): List<PartyStatCell?> {
        val values = listOf(mon.maxHp, mon.attack, mon.defense, mon.spAttack, mon.spDefense, mon.speed)
        val ivs = listOf(mon.hpIv, mon.attackIv, mon.defenseIv, mon.spAttackIv, mon.spDefenseIv, mon.speedIv)
        val evs = listOf(mon.hpEv, mon.attackEv, mon.defenseEv, mon.spAttackEv, mon.spDefenseEv, mon.speedEv)
        val labels = if (generation == 1) {
            listOf("HP", "ATK", "DEF", "SPC", null, "SPE")
        } else {
            listOf("HP", "ATK", "DEF", "SPA", "SPD", "SPE")
        }
        return labels.mapIndexed { i, label ->
            label?.let {
                PartyStatCell(
                    label = it,
                    value = values[i].toString(),
                    detail = when {
                        generation <= 2 && mon.ivsEvsKnown -> "DV ${ivs[i]}\nStat Exp ${evs[i]}"
                        generation <= 2 -> "DV —\nStat Exp —"
                        mon.ivsEvsKnown -> "IV ${ivs[i]} · EV ${evs[i]}"
                        else -> "IV — · EV —"
                    }
                )
            }
        }
    }

    /** The line under the stat grid. */
    fun statFooter(mon: ParsedPokemon, generation: Int): String = when {
        generation <= 2 -> "DVs 0–15 · Stat Exp 0–65535 per stat"
        mon.ivsEvsKnown -> "EV total  ${mon.totalEvs} / 510"
        else -> "EV total  Unavailable"
    }

    /** Gen 2 Hidden Power, fixed by the DVs; null in every other generation and for eggs. */
    fun hiddenPowerLabel(mon: ParsedPokemon, generation: Int): String? {
        if (generation != 2 || mon.isEgg) return null
        val hiddenPower = Gen2HiddenPower.of(mon) ?: return null
        return "Hidden Power  ${hiddenPower.type.displayName} ${hiddenPower.power}"
    }

    /** A known move as [mon] uses it, so a Gen 2 Hidden Power shows the type and power of its DVs. */
    fun moveOf(mon: ParsedPokemon, moveId: Int, pack: GameDataPack): MoveInfo =
        Gen2HiddenPower.resolve(pack.resolveMove(moveId), mon, pack.generation)

    /**
     * One row per stat of both Gen 1/2 battlers' DVs and Stat Exp: label, player, opponent. Empty in
     * later generations and when neither battler is known.
     */
    fun battleTrainingRows(
        player: ParsedPokemon?,
        opponent: ParsedPokemon?,
        generation: Int
    ): List<Triple<String, String, String>> {
        if (generation > 2) return emptyList()
        val sides = listOf(player, opponent).map { mon ->
            mon?.takeIf { it.isValid && !it.isEmpty }?.let { statCells(it, generation) }
        }
        val labels = sides.firstNotNullOfOrNull { it } ?: return emptyList()
        return labels.indices.mapNotNull { i ->
            labels[i]?.let { Triple(it.label, sides[0]?.get(i)?.detail ?: "—", sides[1]?.get(i)?.detail ?: "—") }
        }
    }

    /**
     * Gen 2 held item from the running game's item table; null in Gen 1, which has no held items. An id
     * [variant] does not use, or any id when the variant is unknown, is shown as unknown.
     */
    fun gbHeldItemLabel(mon: ParsedPokemon, generation: Int, variant: Gen2MapNames.Variant?): String? = when {
        generation != 2 -> null
        !mon.heldItemKnown -> "Held item  Unavailable"
        mon.heldItem <= 0 -> "Held item  None"
        else -> "Held item  " +
            (variant?.let { Gen2Items.name(mon.heldItem, it) } ?: "Unknown (#${mon.heldItem})")
    }

    fun frameFor(state: PartySlotState): SlotFrame {
        val fainted = !state.isEgg && state.maxHp > 0 && state.currentHp <= 0
        return when {
            state.isEgg -> if (state.selected) SlotFrame.NO_HP_SELECTED else SlotFrame.NO_HP
            fainted -> if (state.selected) SlotFrame.SELECTED_FAINTED else SlotFrame.FAINTED
            else -> if (state.selected) SlotFrame.SELECTED else SlotFrame.NORMAL
        }
    }

    /** Maps a slot state (or null for an empty slot) onto the 6 canonical visual slot states. */
    fun visualStateFor(state: PartySlotState?): PartySlotVisualState {
        if (state == null) return PartySlotVisualState.NO_HP_NORMAL
        val fainted = !state.isEgg && state.maxHp > 0 && state.currentHp <= 0
        return when {
            state.isEgg -> if (state.selected) PartySlotVisualState.NO_HP_SELECTED else PartySlotVisualState.NO_HP_NORMAL
            fainted -> if (state.selected) PartySlotVisualState.SELECTED_FAINTED else PartySlotVisualState.FAINTED
            else -> if (state.selected) PartySlotVisualState.SELECTED else PartySlotVisualState.NORMAL
        }
    }

    /**
     * Resolves which party slot should carry the active-lead emphasis (`0 until partySize`),
     * or `-1` when no slot can be identified as active lead.
     *
     * In battle, an unresolved or out-of-range [activePlayerBattlerIndex] (e.g., doubles or
     * faint-and-replace transitions) returns `-1` rather than falsely marking slot `0` as lead.
     * Out of battle, slot `0` is the party lead whenever the party is non-empty.
     */
    fun resolveActiveLeadIndex(
        isInBattle: Boolean,
        activePlayerBattlerIndex: Int,
        partySize: Int
    ): Int {
        if (partySize <= 0) return -1
        return if (isInBattle) {
            if (activePlayerBattlerIndex in 0 until partySize) activePlayerBattlerIndex else -1
        } else {
            0
        }
    }

    /** Edge of a ROM mini-icon, drawn 1:1 on the slot's pixel grid so it scales by whole pixels. */
    const val ICON_SIZE = 32
    /** Top-left of the mini-icon, just inside the window outline. */
    const val ICON_X = 1
    const val ICON_Y = 1

    /** Layout with the procedural Poké Ball: the ball sits in the corner and text spans the slot. */
    val BALL_LAYOUT = PartySlotLayout(
        textX = 4, levelY = 5, badgeY = 5, nameY = 16, hpBarY = 28, hpTextY = 37,
        statusX = 4, statusY = 36, compactBall = false
    )

    /** Layout with a 32×32 mini-icon: stats sit beside it and the name runs along the bottom. */
    val ICON_LAYOUT = PartySlotLayout(
        textX = ICON_X + ICON_SIZE + 1, levelY = 3, badgeY = 12, nameY = 35, hpBarY = 20, hpTextY = 27,
        statusX = ICON_X + ICON_SIZE + 1, statusY = 11, compactBall = true
    )

    /**
     * Whether the slot runs its two-frame idle animation: only the selected slot, only while the
     * Pokémon is healthy, and only when Android's animator setting is on.
     */
    fun shouldAnimate(state: PartySlotState?, animatorsEnabled: Boolean): Boolean =
        animatorsEnabled && state != null && state.selected && !state.isFallenNuzlocke &&
            state.visualState != PartySlotVisualState.SELECTED_FAINTED

    /** True when the slot may show a ROM mini-icon; eggs, fainted and fallen Pokémon keep procedural art. */
    fun mayShowIcon(state: PartySlotState?): Boolean =
        state != null && state.currentHp > 0 && !state.isEgg && !state.isFallenNuzlocke

    /** Mini-icon frame to draw; frame 0 unless the idle animation is on its second beat. */
    fun iconFrame(animating: Boolean, secondBeat: Boolean, frameCount: Int): Int =
        if (animating && secondBeat && frameCount > 1) 1 else 0

    /** Returns pixel-grid cell metrics (stretch-to-fill extra columns) for [spec]. */
    fun cellMetrics(spec: PartyGridSpec): PixelCellMetrics =
        PixelGridMetrics.computeCellMetrics(
            cellW = spec.cellWidth,
            cellH = spec.slotPixelHeight,
            baseW = MIN_WINDOW_WIDTH + PAD * 2,
            baseH = slotViewHeight,
            minScale = spec.scale
        )

    /** Logical size of one slot view including the focus padding. */
    val slotViewHeight: Int get() = WINDOW_HEIGHT + PAD * 2

    /** Smallest scale whose slot height meets [minTouchPx] (the 48dp target). */
    fun minScaleFor(minTouchPx: Int): Int =
        ((minTouchPx + slotViewHeight - 1) / slotViewHeight).coerceAtLeast(1)

    /**
     * Arranges six slots in [width] pixels, aiming to fit within [maxHeight].
     *
     * Tries 3×2, 2×3, then 1×6. A layout is only eligible if a slot at [minScale] (the 48dp
     * touch floor) fits its cell's width. Among eligible layouts that also fit [maxHeight], the
     * largest scale wins (more columns on a tie). If none fits the height, the eligible layout
     * with the most columns is used at [minScale] and the host scrolls it. Only when even one
     * column cannot hold [minScale] does the scale drop below it, never below 1; the supported
     * floor is a cell of `MIN_WINDOW_WIDTH + 2 * PAD` (84) pixels. Extra width widens the window
     * (the HP bar grows) instead of letterboxing.
     */
    fun chooseGrid(width: Int, maxHeight: Int, gapPx: Int, minScale: Int = 1): PartyGridSpec {
        val minSlot = MIN_WINDOW_WIDTH + PAD * 2
        fun spec(columns: Int, scale: Int): PartyGridSpec {
            val cellWidth = ((width - gapPx * (columns - 1)) / columns).coerceAtLeast(0)
            val windowWidth = (cellWidth / scale - PAD * 2).coerceAtLeast(MIN_WINDOW_WIDTH)
            return PartyGridSpec(columns, SLOT_COUNT / columns, scale, windowWidth, cellWidth)
        }
        var bestFitting: PartyGridSpec? = null
        var widestScrolling: PartyGridSpec? = null
        for (columns in intArrayOf(3, 2, 1)) {
            val rows = SLOT_COUNT / columns
            val cellWidth = (width - gapPx * (columns - 1)) / columns
            val byWidth = cellWidth / minSlot
            if (byWidth < minScale) continue
            val byHeight = (maxHeight - gapPx * (rows - 1)) / rows / slotViewHeight
            if (byHeight >= minScale) {
                val candidate = spec(columns, minOf(byWidth, byHeight))
                if (bestFitting == null || candidate.scale > bestFitting.scale) bestFitting = candidate
            } else if (widestScrolling == null) {
                widestScrolling = spec(columns, minScale)
            }
        }
        bestFitting?.let { return it }
        widestScrolling?.let { return it }
        // Narrower than one column at the touch floor: shrink to whatever one column holds.
        return spec(1, (width / minSlot).coerceAtLeast(1))
    }

    /**
     * Height the grid may fill. A constrained (AT_MOST / EXACTLY) offer uses [maxHeightFraction]
     * of it, including a zero offer, which yields 0. An UNSPECIFIED offer uses that fraction of
     * the host's [viewportHeightBudgetPx] (at least 1), so a short rail or sheet is respected;
     * only without a host budget does it fall back to half of [fallbackDisplayHeightPx].
     */
    fun resolveHeightBudget(
        offeredHeightPx: Int,
        isUnspecified: Boolean,
        maxHeightFraction: Float,
        viewportHeightBudgetPx: Int,
        fallbackDisplayHeightPx: Int
    ): Int = when {
        !isUnspecified -> (offeredHeightPx.coerceAtLeast(0) * maxHeightFraction).toInt()
        viewportHeightBudgetPx > 0 -> (viewportHeightBudgetPx * maxHeightFraction).toInt().coerceAtLeast(1)
        else -> fallbackDisplayHeightPx / 2
    }

    /**
     * Classic mode's tile, with the same semantics as the Navigator slot. Selection is left out: the
     * tile sets `isSelected`, which TalkBack already speaks.
     */
    fun classicAccessibilityLabel(index: Int, mon: ParsedPokemon, displayName: String): String = accessibilityLabel(
        index,
        PartySlotState(
            name = displayName,
            level = mon.level,
            currentHp = mon.currentHp,
            maxHp = mon.maxHp,
            status = statusLabel(mon),
            gender = null,
            shiny = mon.isShiny,
            isEgg = mon.isEgg,
            selected = false
        ),
        noun = "Party member"
    )

    fun accessibilityLabel(index: Int, state: PartySlotState?, noun: String = "Party slot"): String {
        val slot = "$noun ${index + 1}"
        if (state == null) return "$slot, empty"
        if (state.isEgg) {
            return buildString {
                append("$slot, Egg")
                if (state.isActiveLead) append(", active lead")
                if (state.selected) append(", selected")
            }
        }
        return buildString {
            append("$slot, ${state.name}, level ${state.level}, ")
            append(AccessibilityHelpers.hpDescription(state.currentHp, state.maxHp))
            when (state.status) {
                null -> Unit
                "FNT" -> append(", fainted")
                else -> append(", ${AccessibilityHelpers.statusDescription(state.status)}")
            }
            if (state.isFallenNuzlocke) append(", fallen (Nuzlocke)")
            if (state.isActiveLead) append(", active lead")
            if (state.selected) append(", selected")
        }
    }
}
