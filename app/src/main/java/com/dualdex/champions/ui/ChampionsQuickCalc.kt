package com.dualdex.champions.ui

import com.dualdex.calculator.CalcGameTypes
import com.dualdex.calculator.StatBlock
import com.dualdex.champions.BattleStat
import com.dualdex.champions.ChampionsBundleRequest
import com.dualdex.champions.ChampionsCombatant
import com.dualdex.champions.ChampionsField
import com.dualdex.champions.ChampionsMove
import com.dualdex.champions.ChampionsSide
import com.dualdex.champions.ChampionsStatSpread
import com.dualdex.companion.modern.PokepasteGender

/** Which game's rules the quick calculator uses. [generation] is null for Champions. */
enum class CalcRules(val label: String, val generation: Int?) {
    CHAMPIONS("Champions (66 SP)", null),
    GEN9("Gen 9", 9),
    GEN8("Gen 8", 8),
    GEN7("Gen 7", 7),
    GEN6("Gen 6", 6)
}

data class CalcSelection(
    val rules: CalcRules = CalcRules.CHAMPIONS,
    val attackerSide: ChampionsSideId = ChampionsSideId.MINE,
    /** Slot index on the attacking / defending side. */
    val attacker: Int = 0,
    val defender: Int = 0,
    val move: String? = null,
    val isDoubles: Boolean = true,
    val isCrit: Boolean = false,
    val helpingHand: Boolean = false,
    val reflect: Boolean = false,
    val lightScreen: Boolean = false,
    /** Generation 9 only: use the Tera Types on the sets. */
    val attackerTera: Boolean = false,
    val defenderTera: Boolean = false
) {
    val defenderSide: ChampionsSideId get() = if (attackerSide == ChampionsSideId.MINE) ChampionsSideId.THEIRS else ChampionsSideId.MINE
}

sealed interface QuickCalcRequest {
    /** [notes] list what was filled in here; the engine reports its own assumptions with the result. */
    data class Ready(val request: ChampionsBundleRequest, val generation: Int?, val notes: List<String>) : QuickCalcRequest
    data class Blocked(val reason: String) : QuickCalcRequest
}

/** Turns the selected matchup into a calculator request, or says what is missing. */
object ChampionsQuickCalc {
    private const val MAX_EV_TOTAL = 510
    private const val DEFAULT_LEVEL = 50

    fun build(selection: CalcSelection, board: ChampionsBoard, conditions: SpeedConditions): QuickCalcRequest {
        val attacker = board.side(selection.attackerSide).firstOrNull { it.index == selection.attacker }
            ?: return QuickCalcRequest.Blocked("Choose an attacker")
        val defender = board.side(selection.defenderSide).firstOrNull { it.index == selection.defender }
            ?: return QuickCalcRequest.Blocked("Choose a defender")
        val move = attacker.slot.set.moves.firstOrNull { it == selection.move }
            ?: attacker.slot.set.moves.firstOrNull()
            ?: return QuickCalcRequest.Blocked("${attacker.name} has no moves; add one in the Team tab")
        val notes = mutableListOf<String>()
        fun side(id: ChampionsSideId) = conditions.side(id)
        return try {
            QuickCalcRequest.Ready(
                ChampionsBundleRequest(
                    combatant(attacker, selection.rules, selection.attackerTera, side(selection.attackerSide).paralyzed, notes),
                    combatant(defender, selection.rules, selection.defenderTera, side(selection.defenderSide).paralyzed, notes),
                    ChampionsMove(move, isCrit = selection.isCrit),
                    ChampionsField(
                        gameType = if (selection.isDoubles) CalcGameTypes.DOUBLES else CalcGameTypes.SINGLES,
                        weather = conditions.weather,
                        terrain = conditions.terrain,
                        trickRoom = conditions.trickRoom,
                        attackerSide = ChampionsSide(
                            tailwind = side(selection.attackerSide).tailwind,
                            helpingHand = selection.helpingHand && selection.isDoubles
                        ),
                        defenderSide = ChampionsSide(
                            reflect = selection.reflect,
                            lightScreen = selection.lightScreen,
                            tailwind = side(selection.defenderSide).tailwind
                        )
                    )
                ),
                selection.rules.generation,
                notes
            )
        } catch (e: IllegalArgumentException) {
            QuickCalcRequest.Blocked(e.message ?: "This matchup cannot be calculated")
        }
    }

    private fun combatant(member: ResolvedMember, rules: CalcRules, tera: Boolean, paralyzed: Boolean, notes: MutableList<String>): ChampionsCombatant {
        val set = member.slot.set
        val isMega = member.slot.megaForm != null
        val ability = if (isMega) null else set.ability ?: member.species?.ability?.also { notes += "${member.name}: ability not stated; $it is assumed" }
        if (set.nature == null) notes += "${member.name}: nature not stated; a neutral one is assumed"
        return ChampionsCombatant(
            species = set.species,
            spread = if (rules.generation == null) statPoints(member, notes) else evs(member, notes),
            nature = member.slot.natureName,
            ability = ability,
            item = set.item,
            megaForm = member.slot.megaForm,
            teraType = if (tera && rules == CalcRules.GEN9 && !isMega) {
                requireNotNull(set.teraType) { "${member.name} has no Tera Type; add one to its Pokepaste" }.displayName
            } else null,
            status = if (paralyzed && member.species?.let(ChampionsSpeedBoard::canBeParalyzed) != false) "par" else null,
            gender = when (set.gender) {
                PokepasteGender.MALE -> "M"
                PokepasteGender.FEMALE -> "F"
                null -> null
            }
        )
    }

    private fun statPoints(member: ResolvedMember, notes: MutableList<String>): ChampionsStatSpread {
        if (member.slot.set.sps == null) notes += "${member.name}: no Stat Points stated; 0 SP is assumed"
        return ChampionsStatSpread.StatPoints(member.slot.spread)
    }

    private fun evs(member: ResolvedMember, notes: MutableList<String>): ChampionsStatSpread {
        val set = member.slot.set
        val level = set.level ?: DEFAULT_LEVEL
        val sps = set.sps
        if (sps != null) {
            val evs = sps.toEquivalentEvs()
            require(BattleStat.total(evs) <= MAX_EV_TOTAL) {
                "${member.name}: this Stat Point spread needs ${BattleStat.total(evs)} EVs, more than the $MAX_EV_TOTAL these games allow"
            }
            notes += "${member.name}: Stat Points converted to the EVs with the same Level 50 stats"
            return ChampionsStatSpread.EvIv(evs = evs, level = level)
        }
        if (set.evs == null) notes += "${member.name}: no EVs stated; 0 are assumed"
        if (set.level == null) notes += "${member.name}: Level $DEFAULT_LEVEL is assumed"
        return ChampionsStatSpread.EvIv(set.evs ?: StatBlock(), set.ivs ?: StatBlock(31, 31, 31, 31, 31, 31), level)
    }
}
