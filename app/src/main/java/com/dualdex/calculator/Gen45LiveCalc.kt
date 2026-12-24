package com.dualdex.calculator

import com.dualdex.battle.BattlePresence
import com.dualdex.pokemon.NatureTable
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.nds.NdsActiveBattle
import com.dualdex.pokemon.nds.NdsBattler
import com.dualdex.pokemon.nds.NdsDataPack
import com.dualdex.pokemon.nds.NdsDrayanoOverrides
import com.dualdex.pokemon.nds.NdsFormes
import com.dualdex.pokemon.nds.NdsGender
import com.dualdex.pokemon.nds.NdsLiveState
import com.dualdex.pokemon.nds.NdsPokemon
import com.dualdex.pokemon.nds.NdsStatBytes
import com.dualdex.pokemon.nds.NdsStats
import com.dualdex.pokemon.nds.NdsStatus
import com.dualdex.pokemon.nds.NdsWeather
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust

/**
 * Turns DS memory snapshots into calculator inputs. A value the game holds but this app cannot name is
 * recorded as unknown, which the boundary refuses. Whether a snapshot may be used at all is decided by
 * [CalcRequestBoundary], not here.
 */
object Gen45LiveCalc {
    const val NOT_READABLE = "Live data is off: this game's memory layout is not verified. Enter values by hand."
    const val GEN5_BATTLE_NOT_READABLE = "Gen 5 battles cannot be read from the game. Enter values by hand."

    /** In-game Gen 4 type order. 9 is the "???" type, which no calculation can represent. */
    private val GEN4_TYPES = listOf(
        PokemonType.NORMAL, PokemonType.FIGHTING, PokemonType.FLYING, PokemonType.POISON, PokemonType.GROUND,
        PokemonType.ROCK, PokemonType.BUG, PokemonType.GHOST, PokemonType.STEEL, null, PokemonType.FIRE,
        PokemonType.WATER, PokemonType.GRASS, PokemonType.ELECTRIC, PokemonType.PSYCHIC, PokemonType.ICE,
        PokemonType.DRAGON, PokemonType.DARK
    )

    /** A party record outside battle, or null for an egg, a box record or an unknown species. */
    fun fromParty(pack: NdsDataPack, mon: NdsPokemon, slot: Int): CalcParticipantState? {
        val party = mon.party ?: return null
        if (mon.isEgg) return null
        val species = NdsFormes.name(pack, mon.species, mon.form) ?: return null
        return CalcParticipantState(
            species = species,
            level = party.level,
            nature = NatureTable.getAll().getOrNull(mon.nature)?.name,
            item = itemName(pack, mon.heldItem),
            ability = pack.abilityName(mon.ability),
            status = statusName(party.status),
            curHP = party.currentHp.takeIf { it > 0 },
            ivs = mon.ivs.toStatBlock(),
            evs = mon.evs.toStatBlock(),
            origin = CalcInputOrigin.LIVE_READ,
            unknownFields = unknownFields(pack, mon.ability, mon.heldItem),
            partySlot = slot,
            abilityId = mon.ability,
            itemId = mon.heldItem,
            itemProvenance = CalcItemProvenance.PARTY_STORAGE,
            gen45 = CalcGen45Participant(
                stats = party.stats.toStatBlock(party.maxHp),
                gender = genderName(mon.gender),
                friendship = mon.friendship,
                blockers = hpBlockers(party.currentHp, party.maxHp)
            )
        )
    }

    /**
     * An active battler. IVs and friendship come from [record], its party record, when that is known to be
     * the same Pokemon; without them only the few moves that need them are refused.
     */
    fun fromBattler(pack: NdsDataPack, battler: NdsBattler, record: NdsPokemon?): CalcParticipantState? {
        val species = NdsFormes.name(pack, battler.species, battler.form) ?: return null
        val types = listOf(battler.type1, battler.type2).map(GEN4_TYPES::getOrNull)
        val own = record?.takeIf {
            !it.isEgg && it.species == battler.species && !battler.isTransformed && !battler.isIllusion
        }
        return CalcParticipantState(
            species = species,
            level = battler.level,
            item = itemName(pack, battler.heldItem),
            ability = pack.abilityName(battler.ability),
            status = statusName(battler.status),
            boosts = battler.stages.let {
                StatBlock(atk = it.attack, def = it.defense, spa = it.spAttack, spd = it.spDefense, spe = it.speed)
            },
            curHP = battler.currentHp.takeIf { it > 0 },
            ivs = own?.ivs?.toStatBlock(),
            origin = CalcInputOrigin.LIVE_READ,
            unknownFields = unknownFields(pack, battler.ability, battler.heldItem),
            partySlot = battler.partySlot,
            abilityId = battler.ability,
            itemId = battler.heldItem,
            itemProvenance = CalcItemProvenance.BATTLE_EFFECTIVE,
            gen45 = CalcGen45Participant(
                stats = battler.stats.toStatBlock(battler.maxHp),
                gender = genderName(battler.gender),
                friendship = own?.friendship,
                types = types.filterNotNull().distinct().map { it.displayName },
                isBattler = true,
                blockers = hpBlockers(battler.currentHp, battler.maxHp) + setOfNotNull(
                    CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED.takeIf { null in types },
                    CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN.takeIf { battler.isIllusion }
                )
            )
        )
    }

    /** The party members that can be picked as attacker; empty unless the game may be read and no battle runs. */
    fun partyAttackers(profile: RomHackProfile, trust: RuntimeRomTrust?, live: NdsLiveState?): List<Gen45LiveAttacker> {
        val pack = packFor(profile) ?: return emptyList()
        if (!Gen45CalcInputs.mayReadLive(profile, trust) || live?.battle == null || live.battle.battle != null) {
            return emptyList()
        }
        return live.party?.members.orEmpty().mapIndexedNotNull { slot, mon ->
            fromParty(pack, mon, slot)?.let { Gen45LiveAttacker(profile, trust, BattlePresence.NOT_OBSERVED, it) }
        }
    }

    /** The field as seen by an attacker on [attackerSide] (0 is the player), or null in fog. */
    fun field(battle: NdsActiveBattle, attackerSide: Int, hasFairyType: Boolean): CalcFieldInput? {
        val attacking = if (attackerSide == 0) battle.playerSide else battle.opponentSide
        val defending = if (attackerSide == 0) battle.opponentSide else battle.playerSide
        val weather = when (battle.weather) {
            NdsWeather.NONE -> null
            NdsWeather.RAIN -> "Rain"
            NdsWeather.SANDSTORM -> "Sand"
            NdsWeather.SUN -> "Sun"
            NdsWeather.HAIL -> "Hail"
            NdsWeather.FOG -> return null
        }
        return CalcFieldInput(
            gameType = if (battle.isDoubles) CalcGameTypes.DOUBLES else CalcGameTypes.SINGLES,
            weather = weather,
            defenderSide = SideConditions(isReflect = defending.reflect, isLightScreen = defending.lightScreen),
            gen45 = CalcGen45Field(
                isGravity = battle.gravityTurns > 0,
                isTrickRoom = battle.trickRoomTurns > 0,
                attackerSide = CalcGen45Side(isTailwind = attacking.tailwindTurns > 0),
                // Entry hazards are left out: the target is already on the field.
                defenderSide = CalcGen45Side(isSafeguard = defending.safeguard, isTailwind = defending.tailwindTurns > 0),
                hasFairyType = hasFairyType
            )
        )
    }

    /** Authorizes one move of an active battle read. Null when a participant or the field has no name here. */
    fun build(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        live: NdsLiveState,
        attackerPosition: Int,
        defenderPosition: Int,
        moveId: Int
    ): CalcRequestOutcome? {
        val pack = packFor(profile) ?: return null
        val battle = live.battle?.battle ?: return null
        val attacker = battle.battlers.getOrNull(attackerPosition) ?: return null
        val defender = battle.battlers.getOrNull(defenderPosition) ?: return null
        fun record(battler: NdsBattler) =
            if (battler.side == 0) live.party?.members?.getOrNull(battler.partySlot) else null
        val hasFairy = NdsDrayanoOverrides.forProfile(profile.id)?.hasFairyType == true
        val attackerState = fromBattler(pack, attacker, record(attacker)) ?: return null
        val defenderState = fromBattler(pack, defender, record(defender)) ?: return null
        val substitute = setOf(CalcLimitation.GEN45_SUBSTITUTE_UP).takeIf { defender.hasSubstitute }.orEmpty()
        return CalcRequestBoundary.build(
            profile = profile,
            trust = trust,
            attacker = attackerState,
            defender = defenderState.copy(
                gen45 = defenderState.gen45?.let { it.copy(blockers = it.blockers + substitute) }
            ),
            move = CalcMoveInput(name = pack.getMove(moveId)?.name ?: return null),
            field = field(battle, attacker.side, hasFairy) ?: return null,
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED
        )
    }

    /**
     * What the Calc tab says about the running game: why nothing is read, or the damage of every move the
     * player's battlers can use on each opponent. Null when [profile] is not a DS game or no battle runs.
     */
    fun describe(
        profile: RomHackProfile,
        trust: RuntimeRomTrust?,
        live: NdsLiveState?,
        calculate: (DamageCalculationRequest) -> DamageCalculationResponse = DamageCalculator::calculate
    ): String? {
        val pack = packFor(profile) ?: return null
        if (!Gen45CalcInputs.mayReadLive(profile, trust)) return NOT_READABLE
        if (pack.generation == 5) return GEN5_BATTLE_NOT_READABLE
        if (trust?.mayReadBattleState != true) return NOT_READABLE
        val battle = live?.battle?.battle ?: return null
        val lines = mutableListOf<String>()
        val limitations = linkedSetOf<CalcLimitation>()
        battle.battlers.forEachIndexed { from, attacker ->
            if (attacker == null || attacker.side != 0) return@forEachIndexed
            battle.battlers.forEachIndexed inner@{ to, defender ->
                if (defender == null || defender.side == 0) return@inner
                val name = { battler: NdsBattler -> pack.getSpecies(battler.species)?.name ?: "Unknown Pokemon" }
                lines += "${name(attacker)} vs. ${name(defender)}"
                attacker.moves.filter { it.moveId != 0 }.forEach { slot ->
                    val move = pack.getMove(slot.moveId)?.name ?: "Unknown move"
                    val result = when (val outcome = build(profile, trust, live, from, to, slot.moveId)) {
                        null -> "no result"
                        is CalcRequestOutcome.Refused -> {
                            limitations += outcome.verdict.nonBlockingLimitations
                            val reasons = outcome.verdict.blockingLimitations.map(CalcCapabilityVerdict::describe)
                            "no result — ${reasons.joinToString("; ")}"
                        }
                        is CalcRequestOutcome.Ready -> {
                            limitations += outcome.verdict.limitations
                            Gen45ManualCalc.damageText(CalcAuthorizedExecution.calculate(outcome.verdict, calculate))
                        }
                    }
                    lines += "  $move: $result"
                }
            }
        }
        if (lines.isEmpty()) return null
        // What applies to the whole read is said once here; a refused move only adds what blocks it.
        val headline = listOf("read from the battle") + limitations.map(CalcCapabilityVerdict::describe)
        return "${CalcResultPresentation.ESTIMATED_PREFIX} — ${headline.joinToString("; ")}\n${lines.joinToString("\n")}"
    }

    private fun packFor(profile: RomHackProfile): NdsDataPack? =
        Gen45CalcInputs.rulesetFor(profile)?.let(Gen45CalcInputs::packFor)

    private fun itemName(pack: NdsDataPack, id: Int): String? = if (id == 0) null else pack.heldItemName(id)

    private fun unknownFields(pack: NdsDataPack, ability: Int, item: Int): List<CalcInputField> = listOfNotNull(
        CalcInputField.ABILITY.takeIf { pack.abilityName(ability) == null },
        CalcInputField.ITEM.takeIf { item != 0 && pack.heldItemName(item) == null }
    )

    private fun hpBlockers(current: Int, max: Int): Set<CalcLimitation> = when {
        current == 0 -> setOf(CalcLimitation.GEN45_BATTLER_FAINTED)
        current > max -> setOf(CalcLimitation.STAT_VALUES_OUT_OF_RANGE)
        else -> emptySet()
    }

    private fun genderName(gender: NdsGender): String = when (gender) {
        NdsGender.MALE -> "M"
        NdsGender.FEMALE -> "F"
        NdsGender.NONE -> "N"
    }

    private fun statusName(status: NdsStatus): String? = when {
        status.isBadlyPoisoned -> "tox"
        status.isPoisoned -> "psn"
        status.isBurned -> "brn"
        status.isFrozen -> "frz"
        status.isParalyzed -> "par"
        status.sleepTurns > 0 -> "slp"
        else -> null
    }

    private fun NdsStatBytes.toStatBlock() =
        StatBlock(hp = hp, atk = attack, def = defense, spa = spAttack, spd = spDefense, spe = speed)

    private fun NdsStats.toStatBlock(maxHp: Int) =
        StatBlock(hp = maxHp, atk = attack, def = defense, spa = spAttack, spd = spDefense, spe = speed)
}
