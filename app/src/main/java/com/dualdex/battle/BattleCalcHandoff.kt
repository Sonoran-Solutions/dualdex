package com.dualdex.battle

import com.dualdex.calculator.CalcCapabilityPolicy
import com.dualdex.calculator.CalcFieldInput
import com.dualdex.calculator.CalcGameTypes
import com.dualdex.calculator.CalcInputField
import com.dualdex.calculator.CalcInputOrigin
import com.dualdex.calculator.CalcInputPreparation
import com.dualdex.calculator.CalcLiveFieldResolver
import com.dualdex.calculator.CalcParticipantPresenter
import com.dualdex.calculator.CalcParticipantState
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.LiveSideStatus
import com.dualdex.calculator.LiveWeatherStatus
import com.dualdex.calculator.SideConditions
import com.dualdex.calculator.StatBlock
import com.dualdex.calculator.TierBCalcInputs
import com.dualdex.calculator.UnboundCalcInputs
import com.dualdex.calculator.VanillaGen3CalcInputs
import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ItemDatabase
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.LiveBattlerTypeEncoding
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.hns.BattlerRuntimeObservation
import com.dualdex.pokemon.resolveSpeciesByRomSpeciesId
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust

/** One of the player's own Pokémon, fully known because it is theirs. */
data class HandoffAttacker(
    val partySlot: Int,
    val displayName: String,
    val moveIds: List<Int>,
    /** Observed stages for the active battler; null when unread. A benched member has none (neutral). */
    val stages: StatStages?,
    /** Calculator participant, always [CalcInputOrigin.MANUAL]: a what-if is not a live reading. */
    val participant: CalcParticipantState,
    /** Things about this Pokémon the calculation leaves out. */
    val notes: List<String> = emptyList()
)

/** The opponent, limited to what the player can see or has already been shown. */
data class HandoffFoe(
    val slot: Int,
    val speciesName: String,
    val level: Int,
    val typeNames: List<String>,
    val stages: StatStages?,
    val status: String?,
    val hpPercent: Int?,
    /** Revealed moves only. The rest of the moveset is unknown, not empty. */
    val revealedMoveIds: List<Int>,
    /** Revealed held item; null while unknown, [CalcInputPreparation.NO_ITEM] once seen to be gone. */
    val item: String?,
    val ability: String?,
    val unknownFields: Set<CalcInputField>
)

data class HandoffField(
    val gameType: String,
    val weather: String?,
    val isReflect: Boolean,
    val isLightScreen: Boolean,
    /** Live conditions that were unread, or that the calculator cannot represent. */
    val notes: List<String>
)

/** Immutable snapshot of a live battle, ready to be edited as a hypothetical in the Calc tab. */
data class BattleCalcHandoffPayload(
    val battleSession: Long,
    val profile: RomHackProfile,
    val dataPack: GameDataPack,
    /** Conscious party members by slot; includes [activeSlot]. */
    val attackers: List<HandoffAttacker>,
    val activeSlot: Int,
    val foe: HandoffFoe,
    val field: HandoffField
)

sealed interface BattleCalcHandoffResult {
    data class Ready(val payload: BattleCalcHandoffPayload) : BattleCalcHandoffResult
    data class Unavailable(val reason: String) : BattleCalcHandoffResult
}

/** Everything read from the running game in one poll. */
data class BattleCalcHandoffInput(
    val profile: RomHackProfile,
    val dataPack: GameDataPack,
    val trust: RuntimeRomTrust,
    val inBattle: Boolean,
    val battleSession: Long,
    val party: List<ParsedPokemon>,
    val activePlayerSlot: Int,
    val playerStages: StatStages?,
    val foe: ParsedPokemon?,
    val foeSlot: Int?,
    val foeStages: StatStages?,
    val foeIntel: FoeIntel?,
    val opponentBattlers: Int = 1,
    val playerBattlerState: BattlerRuntimeObservation? = null,
    val enemyBattlerState: BattlerRuntimeObservation? = null,
    val livePlayerBattler: LiveBattlerSnapshot? = null,
    val liveEnemyBattler: LiveBattlerSnapshot? = null
)

object BattleCalcHandoff {

    /** Snapshots the battle, or explains why it cannot. Never fills a gap with a guess. */
    fun build(input: BattleCalcHandoffInput): BattleCalcHandoffResult {
        fun unavailable(reason: String) = BattleCalcHandoffResult.Unavailable(reason)

        if (!input.trust.mayReadBattleState) return unavailable("Live battle data isn't verified for this game")
        if (!input.inBattle) return unavailable("No battle in progress")
        val active = input.party.getOrNull(input.activePlayerSlot)?.takeIf(::isUsable)
            ?: return unavailable("Your active Pokémon isn't identified yet")
        if (active.currentHp <= 0) return unavailable("Your active Pokémon has fainted")
        val foe = input.foe?.takeIf(::isUsable)
        val foeSlot = input.foeSlot
        if (foe == null || foeSlot == null) return unavailable("The opponent isn't identified yet")

        return BattleCalcHandoffResult.Ready(
            BattleCalcHandoffPayload(
                battleSession = input.battleSession,
                profile = input.profile,
                dataPack = input.dataPack,
                attackers = input.party.mapIndexedNotNull { slot, mon ->
                    if (isUsable(mon) && !mon.isEgg && mon.currentHp > 0) attacker(input, slot, mon) else null
                },
                activeSlot = input.activePlayerSlot,
                foe = foe(input, foe, foeSlot),
                field = field(input)
            )
        )
    }

    /** Display name of an item id under [profile], or null when the id has no trustworthy name. */
    fun itemName(profile: RomHackProfile, itemId: Int): String? = when {
        itemId <= 0 -> CalcInputPreparation.NO_ITEM
        ruleset(profile) == CalcRuleset.HNS_2_0_5 ->
            com.dualdex.pokemon.hns.Hns205ItemCatalogue.get(itemId)?.sourceName
        ruleset(profile) == CalcRuleset.VANILLA_GEN3 -> VanillaGen3CalcInputs.resolveItemName(itemId)
        else -> ItemDatabase.get(itemId, profile.hasPhysSpecSplit).name.takeUnless { it.startsWith("Item #") }
    }

    /** Display name of an ability id under [profile], or null when the id has no trustworthy name. */
    fun abilityName(profile: RomHackProfile, abilityId: Int): String? = when (ruleset(profile)) {
        CalcRuleset.HNS_2_0_5 ->
            (com.dualdex.pokemon.hns.HeartAndSoul205DataPack.getAbility(abilityId) as? DeclaredAbility.Declared)?.name
        CalcRuleset.VANILLA_GEN3 -> abilityId.takeIf { it > 0 }?.let(VanillaGen3CalcInputs::resolveAbilityName)
        else -> null
    }

    internal fun ruleset(profile: RomHackProfile): CalcRuleset? =
        CalcCapabilityPolicy.capabilityFor(profile)?.ruleset

    private fun isUsable(mon: ParsedPokemon) = mon.isValid && !mon.isEmpty && mon.species > 0

    private fun attacker(input: BattleCalcHandoffInput, slot: Int, mon: ParsedPokemon): HandoffAttacker {
        val profile = input.profile
        val isActive = slot == input.activePlayerSlot
        val isHns = ruleset(profile) == CalcRuleset.HNS_2_0_5
        val species = input.dataPack.resolveSpeciesByRomSpeciesId(mon.species).name
        val live = input.livePlayerBattler?.takeIf {
            isActive && it.status == LiveBattlerStatus.OBSERVED && it.partySlot == slot && it.species == mon.species
        }
        val base = CalcParticipantPresenter.attacker(
            party = input.party,
            selectedIndex = slot,
            speciesNameOf = { species },
            isExpansionItems = profile.hasPhysSpecSplit,
            playerBattlerState = input.playerBattlerState,
            isExactHns = isHns,
            activeBattle = true
        )
        val notes = mutableListOf<String>()

        val declared = mon.declaredAbility(input.dataPack) as? DeclaredAbility.Declared
        val ability = when {
            isHns && isActive -> base.ability
            live != null && live.typeEncoding == LiveBattlerTypeEncoding.VANILLA_GEN3 -> abilityName(profile, live.ability)
            live != null -> declared?.takeIf { it.abilityId == live.ability }?.name
            else -> declared?.name
        }
        if (ability == null) notes += "$species: ability unknown, no effect assumed"
        val item = when {
            isHns -> base.item
            live != null -> itemName(profile, live.item)
            !mon.heldItemKnown -> null
            else -> itemName(profile, mon.heldItem)
        }
        if (item == null) notes += "$species: held item unknown, none assumed"
        if (mon.natureModified) notes += "$species: mint not applied to its stats"
        if (CalcInputField.IVS in base.unknownFields) notes += "$species: IVs and EVs unavailable, calculator defaults used"

        return HandoffAttacker(
            partySlot = slot,
            displayName = mon.nickname.ifBlank { species },
            moveIds = (live?.moves ?: mon.moves.toList()).filter { it > 0 },
            stages = if (isActive) input.playerStages else StatStages(),
            participant = CalcParticipantState(
                species = species,
                level = mon.level,
                nature = base.nature,
                item = modelledItem(profile, item, species, notes),
                ability = modelledAbility(profile, ability, species, notes),
                status = base.status,
                curHP = base.curHP,
                ivs = base.ivs,
                evs = base.evs,
                origin = CalcInputOrigin.MANUAL
            ),
            notes = notes
        )
    }

    private fun foe(input: BattleCalcHandoffInput, mon: ParsedPokemon, slot: Int): HandoffFoe {
        val intel = input.foeIntel?.takeIf { it.slot == slot }
        val item = intel?.item?.let { if (it.held) itemName(input.profile, it.itemId) else CalcInputPreparation.NO_ITEM }
        val ability = intel?.abilityId?.let { abilityName(input.profile, it) }
        val status = CalcInputPreparation.statusNameOf(mon)
        val statusKnown = status != CalcInputPreparation.UNKNOWN_STATUS
        val (type1, type2) = MoveEffectiveness.defenderTypesOf(mon, input.profile, input.dataPack)
        return HandoffFoe(
            slot = slot,
            speciesName = input.dataPack.resolveSpeciesByRomSpeciesId(mon.species).name,
            level = mon.level,
            typeNames = listOfNotNull(type1, type2).map { it.displayName },
            stages = input.foeStages,
            status = status.takeIf { statusKnown },
            hpPercent = intel?.hpPercent,
            revealedMoveIds = intel?.moves.orEmpty().map { it.moveId },
            item = item,
            ability = ability,
            unknownFields = buildSet {
                // The party struct has these, but the player has no way to have seen them.
                add(CalcInputField.IVS)
                add(CalcInputField.EVS)
                add(CalcInputField.NATURE)
                add(CalcInputField.CURRENT_HP)
                if (item == null) add(CalcInputField.ITEM)
                if (ability == null) add(CalcInputField.ABILITY)
                if (input.foeStages == null) add(CalcInputField.BOOSTS)
                if (!statusKnown) add(CalcInputField.STATUS)
            }
        )
    }

    private fun field(input: BattleCalcHandoffInput): HandoffField {
        val livePlayer = input.livePlayerBattler
        val liveEnemy = input.liveEnemyBattler
        val resolved = when {
            ruleset(input.profile) == CalcRuleset.HNS_2_0_5 ->
                CalcLiveFieldResolver.resolveHns(input.playerBattlerState, input.enemyBattlerState)
            livePlayer != null && liveEnemy != null ->
                CalcLiveFieldResolver.resolveNonHns(input.profile, livePlayer, liveEnemy)
            else -> null
        }
        val doubles = input.opponentBattlers > 1 ||
            listOfNotNull(
                livePlayer?.battlersCount, liveEnemy?.battlersCount,
                input.playerBattlerState?.state?.battlersCount, input.enemyBattlerState?.state?.battlersCount
            ).any { it > 2 }
        return HandoffField(
            gameType = if (doubles) CalcGameTypes.DOUBLES else CalcGameTypes.SINGLES,
            weather = resolved?.weatherName,
            isReflect = resolved?.defenderSide?.isReflect == true,
            isLightScreen = resolved?.defenderSide?.isLightScreen == true,
            notes = buildList {
                when (resolved?.weatherStatus) {
                    LiveWeatherStatus.CLEAR, LiveWeatherStatus.MODELLED -> Unit
                    LiveWeatherStatus.UNMODELLED -> add("Live weather can't be modelled, clear assumed")
                    else -> add("Live weather unknown, clear assumed")
                }
                when (resolved?.defenderSideStatus) {
                    LiveSideStatus.NONE, LiveSideStatus.MODELLED -> Unit
                    LiveSideStatus.UNMODELLED -> add("A foe side effect can't be modelled")
                    else -> add("Foe screens unknown, none assumed")
                }
                if (resolved?.hasUnmodelledFieldOrVolatile == true) add("Terrain or another active effect isn't applied")
            }
        )
    }

    /** Keeps an ability the engine can apply; otherwise drops it and says so in [notes]. */
    private fun modelledAbility(
        profile: RomHackProfile, name: String?, owner: String, notes: MutableList<String>
    ): String? {
        val ruleset = ruleset(profile)
        // H&S judges relevance per move, and refuses a blank ability, so it always gets a name.
        if (ruleset == CalcRuleset.HNS_2_0_5) return name ?: NO_ABILITY
        if (name == null) return null
        val modelled = when (ruleset) {
            CalcRuleset.VANILLA_GEN3 -> CalcCapabilityPolicy.canonicalAbility(name)
            CalcRuleset.UNBOUND_CFRU -> name.takeIf { UnboundCalcInputs.abilityId(it) != null }
            CalcRuleset.EXPANSION_TIER_B -> TierBCalcInputs.canonicalExpansionAbility(name)
            else -> null
        }
        if (modelled == null) notes += "$owner: $name isn't applied"
        return modelled
    }

    private fun modelledItem(
        profile: RomHackProfile, name: String?, owner: String, notes: MutableList<String>
    ): String? {
        if (name == null || name == CalcInputPreparation.NO_ITEM) return null
        val modelled = when (ruleset(profile)) {
            CalcRuleset.HNS_2_0_5 -> name
            CalcRuleset.VANILLA_GEN3 -> CalcCapabilityPolicy.canonicalItem(name)
            CalcRuleset.UNBOUND_CFRU -> name.takeIf { UnboundCalcInputs.itemId(it) != null }
            CalcRuleset.EXPANSION_TIER_B -> TierBCalcInputs.canonicalExpansionItem(name)
            else -> null
        }
        if (modelled == null) notes += "$owner: $name isn't applied"
        return modelled
    }

    internal fun foeItem(payload: BattleCalcHandoffPayload, notes: MutableList<String>): String? =
        modelledItem(payload.profile, payload.foe.item, "Foe", notes)

    internal fun foeAbility(payload: BattleCalcHandoffPayload, notes: MutableList<String>): String? =
        modelledAbility(payload.profile, payload.foe.ability, "Foe", notes)

    private const val NO_ABILITY = "None"
}

/** One end of the range of spreads the foe could have. */
data class FoeSpreadBound(val label: String, val defender: CalcParticipantState)

/** The editable hypothetical the Calc tab works on. Edits never touch the snapshot in [payload]. */
data class BattleWhatIf(
    val payload: BattleCalcHandoffPayload,
    val attackerSlot: Int = payload.activeSlot,
    val weather: String? = payload.field.weather,
    val isReflect: Boolean = payload.field.isReflect,
    val isLightScreen: Boolean = payload.field.isLightScreen,
    val attackerStages: StatStages = payload.attackers.first { it.partySlot == attackerSlot }.stages ?: StatStages(),
    val defenderStages: StatStages = payload.foe.stages ?: StatStages()
) {
    val attacker: HandoffAttacker get() = payload.attackers.first { it.partySlot == attackerSlot }

    /** Switches attacker. Stages belong to the battler on the field, so they do not carry over. */
    fun withAttacker(slot: Int): BattleWhatIf {
        if (slot == attackerSlot) return this
        val next = payload.attackers.firstOrNull { it.partySlot == slot } ?: return this
        return copy(attackerSlot = slot, attackerStages = next.stages ?: StatStages())
    }

    fun attackerState(): CalcParticipantState =
        attacker.participant.copy(boosts = attackerStages.toBoostStatBlock())

    fun fieldInput(): CalcFieldInput = CalcFieldInput(
        gameType = payload.field.gameType,
        weather = weather,
        defenderSide = if (isReflect || isLightScreen) SideConditions(isReflect, isLightScreen) else null
    )

    /**
     * The foe at both ends of what its hidden IVs, EVs and nature allow against a [category] move.
     * The real damage lies between the two results, so no spread has to be invented.
     */
    fun foeBounds(category: MoveCategory): List<FoeSpreadBound> {
        val physical = category != MoveCategory.SPECIAL
        val maxEv = if (payload.profile.hasEvs) 252 else 0
        val frail = foeState(if (physical) "Lonely" else "Naughty", StatBlock(), StatBlock())
        val bulky = foeState(
            nature = if (physical) "Bold" else "Calm",
            ivs = StatBlock(31, 31, 31, 31, 31, 31),
            evs = if (physical) StatBlock(hp = maxEv, def = maxEv) else StatBlock(hp = maxEv, spd = maxEv)
        )
        return listOf(FoeSpreadBound("Frailest spread", frail), FoeSpreadBound("Bulkiest spread", bulky))
    }

    private fun foeState(nature: String, ivs: StatBlock, evs: StatBlock) = CalcParticipantState(
        species = payload.foe.speciesName,
        level = payload.foe.level,
        nature = nature,
        item = BattleCalcHandoff.foeItem(payload, mutableListOf()),
        ability = BattleCalcHandoff.foeAbility(payload, mutableListOf()),
        status = payload.foe.status,
        boosts = defenderStages.toBoostStatBlock(),
        ivs = ivs,
        evs = evs,
        origin = CalcInputOrigin.MANUAL
    )

    /** Everything the result takes for granted, in plain words. */
    fun assumptions(): List<String> = buildList {
        val unknown = payload.foe.unknownFields
        add("Foe IVs, EVs and nature are hidden, so damage is shown as a range")
        if (CalcInputField.ITEM in unknown) add("Foe item not revealed, none assumed")
        if (CalcInputField.ABILITY in unknown) add("Foe ability not revealed, so the result may miss or assume its effect")
        if (CalcInputField.BOOSTS in unknown) add("Foe stat stages not read, neutral assumed")
        if (CalcInputField.STATUS in unknown) add("Foe status not recognised, none assumed")
        val foeNotes = mutableListOf<String>()
        BattleCalcHandoff.foeItem(payload, foeNotes)
        BattleCalcHandoff.foeAbility(payload, foeNotes)
        addAll(foeNotes)
        if (attacker.stages == null) add("Your stat stages not read, neutral assumed")
        addAll(attacker.notes)
        addAll(payload.field.notes)
    }
}
