package com.dualdex.calculator

import com.dualdex.battle.StatStages
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.gen12.Gen12JoinConflict
import com.dualdex.pokemon.gen12.Gen12LiveBattle

/**
 * The one place an observed Game Boy battle becomes calculator participants, so the move cards and the
 * switch advisor cannot disagree about the same battler. All return null for an unknown species.
 */
object Gen12LiveOperands {

    fun player(battle: Gen12LiveBattle, pack: GameDataPack): CalcParticipantState? = active(
        battle.player, battle.playerStages, pack,
        badges = battle.badgesMask?.let(CalcGen12Badges::fromGen1Mask),
        blockers = buildSet {
            if (battle.playerConflicts.isNotEmpty()) add(CalcLimitation.GEN12_IDENTITY_CONFLICT)
            if (!battle.playerTypesAreSpeciesTypes) add(CalcLimitation.GEN12_TYPE_CHANGED)
        }
    )

    fun enemy(battle: Gen12LiveBattle, pack: GameDataPack): CalcParticipantState? = active(
        battle.enemy, battle.enemyStages, pack,
        // Only the player has badges; the opponent observably has none.
        badges = CalcGen12Badges(),
        blockers = if (battle.enemyTypesAreSpeciesTypes) emptySet() else setOf(CalcLimitation.GEN12_TYPE_CHANGED)
    )

    /**
     * A benched party member as it would enter [battle]: its record's stats, no stages, and the player's
     * badges. After an identity conflict the party itself is in doubt, so it is refused as well.
     */
    fun bench(mon: ParsedPokemon, battle: Gen12LiveBattle, pack: GameDataPack): CalcParticipantState? =
        state(mon, StatStages(), pack, CalcGen12Participant(
            isActiveBattler = false,
            badges = battle.badgesMask?.let(CalcGen12Badges::fromGen1Mask),
            happiness = happiness(mon, pack),
            blockers = if (battle.playerConflicts.isEmpty()) emptySet()
                else setOf(CalcLimitation.GEN12_IDENTITY_CONFLICT)
        ))

    private fun active(
        mon: ParsedPokemon,
        stages: StatStages,
        pack: GameDataPack,
        badges: CalcGen12Badges?,
        blockers: Set<CalcLimitation>
    ) = state(mon, stages, pack, CalcGen12Participant(
        finalStats = StatBlock(
            atk = mon.attack, def = mon.defense, spa = mon.spAttack, spd = mon.spDefense, spe = mon.speed
        ),
        isActiveBattler = true,
        badges = badges,
        happiness = happiness(mon, pack),
        blockers = blockers
    ))

    private fun state(mon: ParsedPokemon, stages: StatStages, pack: GameDataPack, gen12: CalcGen12Participant) =
        pack.getSpeciesByRomSpeciesId(mon.species)?.let {
            CalcInputPreparation.fromParsed(mon, it.name, boosts = stages.toBoostStatBlock()).copy(gen12 = gen12)
        }

    private fun happiness(mon: ParsedPokemon, pack: GameDataPack) = mon.friendship.takeIf { pack.generation == 2 }
}

/** The battle-wide facts behind [Gen12LiveOperands] that the participants' own cache keys do not hold. */
data class Gen12BattleKey(
    val badgesMask: Int?,
    val playerTypesAreSpeciesTypes: Boolean,
    val enemyTypesAreSpeciesTypes: Boolean,
    val playerConflicts: Set<Gen12JoinConflict>
) {
    companion object {
        fun from(battle: Gen12LiveBattle?): Gen12BattleKey? = battle?.let {
            Gen12BattleKey(
                it.badgesMask, it.playerTypesAreSpeciesTypes, it.enemyTypesAreSpeciesTypes, it.playerConflicts
            )
        }
    }
}
