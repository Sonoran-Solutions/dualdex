package com.dualdex.state

import com.dualdex.battle.StatStages
import com.dualdex.calculator.CalcInputPreparation
import com.dualdex.pokemon.BagTrainerLogic
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.gen12.Gen2Items
import com.dualdex.pokemon.gen12.Gen2MapNames
import com.dualdex.pokemon.resolveMove
import com.dualdex.pokemon.resolveSpeciesByRomSpeciesId

/** The fields read from a battle struct for one active battler. */
data class LiveBattlerReading(
    val species: Int,
    val level: Int,
    val currentHp: Int,
    val maxHp: Int,
    val statusCondition: Long,
    val heldItem: Int,
    val moves: List<Int>
) {
    companion object {
        fun of(mon: ParsedPokemon) = LiveBattlerReading(
            mon.species, mon.level, mon.currentHp, mon.maxHp, mon.statusCondition, mon.heldItem, mon.moves.toList()
        )

        fun of(snapshot: LiveBattlerSnapshot?): LiveBattlerReading? =
            snapshot?.takeIf { it.status == LiveBattlerStatus.OBSERVED }?.let {
                LiveBattlerReading(
                    it.species, it.level, it.hp, it.maxHp, it.status1.toLong() and 0xFFFFFFFFL, it.item, it.moves
                )
            }
    }
}

/**
 * One side's active battler: its battle-struct reading, its party record, or both.
 *
 * @property recordIsStale the record is retained from an earlier tick. It then neither stands in for a
 *   missing reading nor contradicts a fresh one, because the battler may have changed since.
 */
data class ActiveBattler(
    val slot: Int,
    val live: LiveBattlerReading?,
    val record: ParsedPokemon?,
    val stages: StatStages?,
    val recordIsStale: Boolean = false
)

/**
 * Everything one poll tick observed. Null always means "not observed".
 *
 * @property partyIsStale the party is retained from an earlier tick because this read failed.
 * @property partyObservedAtMs when a stale party was really read; stale values keep that time.
 * @property locationObservedAtMs the same for a stale location.
 * @property itemVariant which Gen 2 item table the running game uses; null leaves its items unknown.
 * @property weather `"None"` when observed clear.
 */
data class LiveSnapshotInput(
    val pack: GameDataPack,
    val party: List<ParsedPokemon>,
    val partyIsStale: Boolean = false,
    val partyObservedAtMs: Long? = null,
    val player: ActiveBattler? = null,
    val opponent: ActiveBattler? = null,
    val battleFormat: String? = null,
    val weather: String? = null,
    val opponentSideConditions: Set<String>? = null,
    val locationName: String? = null,
    val locationIsStale: Boolean = false,
    val locationObservedAtMs: Long? = null,
    val badgesMask: Int? = null,
    val itemVariant: Gen2MapNames.Variant? = null
)

/**
 * Builds a [VersionedBattleSnapshot] from one tick, giving every field its [FieldProvenance]:
 *
 * | Observation                                            | Provenance                              |
 * |--------------------------------------------------------|-----------------------------------------|
 * | read from verified live memory this tick               | [FieldProvenance.CONFIRMED]             |
 * | battle field taken from the party record instead       | [FieldProvenance.INFERRED], [PARTY_FALLBACK] |
 * | follows from the game's rules                          | [FieldProvenance.INFERRED], [DERIVED]   |
 * | the reader has no such field                           | [FieldProvenance.UNKNOWN], [NOT_EXPOSED] |
 * | could have been read but was not                       | [FieldProvenance.UNKNOWN]               |
 * | an item or move id the game does not have              | [FieldProvenance.UNKNOWN], with the id  |
 * | retained from an earlier tick                          | [FieldProvenance.STALE]                 |
 * | battle struct and fresh party record disagree on the   | [FieldProvenance.CONFLICTED]            |
 * | level, or in Gen 1/2 on the species                    |                                         |
 */
object LiveSnapshotFactory {
    const val LIVE_MEMORY = "live memory"
    const val PARTY_FALLBACK = "party record fallback"
    const val DERIVED = "derived from game rules"
    const val NOT_EXPOSED = "not exposed by the reader"

    /** Bit 0 = Boulder .. bit 7 = Earth, the order FireRed kept. */
    private val KANTO_BADGES = BagTrainerLogic.badgeNamesForGame(gameId = 2)

    fun build(
        input: LiveSnapshotInput,
        sessionId: String,
        sequence: Long,
        timestampMs: Long,
        packVersion: String
    ): VersionedBattleSnapshot {
        val context = Context(input.pack, input.itemVariant, timestampMs)
        fun since(isStale: Boolean, observedAtMs: Long?) =
            if (isStale && observedAtMs != null) Context(input.pack, input.itemVariant, observedAtMs) else context
        val partyContext = since(input.partyIsStale, input.partyObservedAtMs)
        val inBattle = input.player != null || input.opponent != null
        return VersionedBattleSnapshot(
            sessionId = sessionId,
            sourceKind = ObservationSourceKind.EMBEDDED_LIBRETRO,
            sequenceOrFrame = sequence,
            timestampMs = timestampMs,
            rulesetId = input.pack.id,
            packVersion = packVersion,
            playerCombatants = listOfNotNull(input.player?.let(context::battler)),
            opponentCombatants = listOfNotNull(input.opponent?.let(context::battler)),
            fieldState = if (inBattle) context.field(input) else BattleFieldSnapshot(),
            playerParty = input.party.mapIndexed { slot, mon ->
                partyContext.partyMember(slot, mon).let { if (input.partyIsStale) it.markStale() else it }
            },
            location = input.locationName?.let { name ->
                since(input.locationIsStale, input.locationObservedAtMs).live(name).let { if (input.locationIsStale) it.markStale() else it }
            } ?: ProvenancedValue.unknown(if (input.pack.generation <= 2) NOT_EXPOSED else null),
            badges = input.badgesMask?.let { mask ->
                context.live(KANTO_BADGES.filterIndexedTo(LinkedHashSet<String>()) { bit, _ ->
                    mask and (1 shl bit) != 0
                } as Set<String>)
            } ?: ProvenancedValue.unknown(NOT_EXPOSED)
        )
    }

    private fun BattleCombatantSnapshot.markStale() = copy(
        species = species.markStale(),
        level = level.markStale(),
        currentHp = currentHp.markStale(),
        maxHp = maxHp.markStale(),
        status = status.markStale(),
        heldItem = heldItem.markStale(),
        ability = ability.markStale(),
        moves = moves.map { it.markStale() },
        statStages = statStages.markStale()
    )

    private class Context(val pack: GameDataPack, val itemVariant: Gen2MapNames.Variant?, val atMs: Long) {
        fun <T : Any> live(value: T) = ProvenancedValue.confirmed(value, atMs, LIVE_MEMORY)
        fun <T : Any> fallback(value: T) = ProvenancedValue.inferred(value, atMs, PARTY_FALLBACK)
        fun <T : Any> derived(value: T) = ProvenancedValue.inferred(value, atMs, DERIVED)

        fun partyMember(slot: Int, mon: ParsedPokemon): BattleCombatantSnapshot =
            combatant(slot, LiveBattlerReading.of(mon), stages = null, itemKnown = mon.heldItemKnown) { live(it) }

        fun battler(battler: ActiveBattler): BattleCombatantSnapshot? {
            val live = battler.live
            val record = battler.record?.takeUnless { battler.recordIsStale }
            if (live != null) {
                val observed = combatant(battler.slot, live, battler.stages, itemKnown = true) { live(it) }
                // Two verified reads of one fact: a disagreement is kept as a conflict, never hidden.
                if (record == null) return observed
                return observed.copy(
                    level = observed.level.mergeWith(live(record.level)),
                    // Later games have Transform-like effects that legitimately differ from the record.
                    species = if (pack.generation > 2) observed.species
                        else observed.species.mergeWith(live(speciesName(record.species)))
                )
            }
            return record?.let {
                combatant(battler.slot, LiveBattlerReading.of(it), battler.stages, it.heldItemKnown) { value ->
                    fallback(value)
                }
            }
        }

        private fun combatant(
            slot: Int,
            reading: LiveBattlerReading,
            stages: StatStages?,
            itemKnown: Boolean,
            tag: (Any) -> ProvenancedValue<out Any>
        ): BattleCombatantSnapshot {
            @Suppress("UNCHECKED_CAST")
            fun <T : Any> tagged(value: T): ProvenancedValue<T> = tag(value) as ProvenancedValue<T>
            val status = CalcInputPreparation.statusNameOfWord(reading.statusCondition)
            return BattleCombatantSnapshot(
                slotIndex = slot,
                species = tagged(speciesName(reading.species)),
                level = tagged(reading.level),
                currentHp = tagged(reading.currentHp),
                maxHp = tagged(reading.maxHp),
                status = if (status == CalcInputPreparation.UNKNOWN_STATUS) ProvenancedValue.unknown()
                    else tagged(status ?: "none"),
                heldItem = when {
                    pack.generation == 1 -> derived("None")
                    !itemKnown -> ProvenancedValue.unknown(NOT_EXPOSED)
                    reading.heldItem <= 0 -> tagged("None")
                    else -> itemName(reading.heldItem)?.let { tagged(it) }
                        ?: ProvenancedValue.unknown("unrecognised item #${reading.heldItem}")
                },
                ability = ProvenancedValue.unknown(NOT_EXPOSED),
                moves = reading.moves.filter { it > 0 }.map { id ->
                    if (pack.getMove(id) == null && !pack.allowGlobalFallback) {
                        ProvenancedValue.unknown("unrecognised move #$id")
                    } else {
                        tagged(pack.resolveMove(id).name)
                    }
                },
                // Stages are always a battle-struct read, even when the rest falls back to the party.
                statStages = stages?.let {
                    live(BattleStatStages(it.atk, it.def, it.spa, it.spd, it.spe, it.acc, it.eva))
                } ?: ProvenancedValue.unknown()
            )
        }

        private fun speciesName(romSpecies: Int): String = pack.resolveSpeciesByRomSpeciesId(romSpecies).name

        /** Null for an id the running Gen 2 game does not use. */
        private fun itemName(id: Int): String? = when {
            pack.generation == 2 -> itemVariant?.let { Gen2Items.name(id, it) }
            else -> BagTrainerLogic.resolveItemName(id, 0, pack)
        }

        fun field(input: LiveSnapshotInput): BattleFieldSnapshot {
            val gen = pack.generation
            return BattleFieldSnapshot(
                battleFormat = when {
                    gen <= 2 -> derived("Singles")
                    input.battleFormat != null -> live(input.battleFormat)
                    else -> ProvenancedValue.unknown()
                },
                weather = when {
                    gen == 1 -> derived("None")
                    input.weather != null -> live(input.weather)
                    else -> ProvenancedValue.unknown(NOT_EXPOSED.takeIf { gen == 2 })
                },
                // Terrain and Trick Room do not exist before Gen IV.
                terrain = if (gen <= 3) derived("None") else ProvenancedValue.unknown(),
                trickRoomActive = if (gen <= 3) derived(false) else ProvenancedValue.unknown(),
                playerSideConditions = ProvenancedValue.unknown(NOT_EXPOSED),
                opponentSideConditions = input.opponentSideConditions?.let { live(it) }
                    ?: ProvenancedValue.unknown(NOT_EXPOSED.takeIf { gen <= 2 })
            )
        }
    }
}
