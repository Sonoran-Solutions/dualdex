package com.dualdex.state

import com.dualdex.battle.BattlePresence
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.gen12.Gen12GameSystem
import com.dualdex.pokemon.gen12.Gen12LiveBattle
import com.dualdex.pokemon.gen12.Gen12LiveState
import com.dualdex.romhack.RuntimeRomTrust
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One tick of Game Boy memory. A null [party] is a failed read; [presence] is
 * [BattlePresence.UNKNOWN] whenever the battle could not, or may not, be read.
 */
data class Gen12Observation(
    val party: List<ParsedPokemon>?,
    val badgesMask: Int?,
    val presence: BattlePresence,
    val battle: Gen12LiveBattle?
)

/**
 * Bridges the native Gen 1/2 readers of a verified Game Boy session to [VersionedBattleSnapshot]s.
 *
 * Fails closed: without [RuntimeRomTrust.mayReadLiveMemory] no reader is called at all, and without
 * [RuntimeRomTrust.mayReadBattleState] the battle readers are not. The caller holds the core lock for
 * [read], as for every other native read.
 *
 * @param guard shared with the session owner, so all sources of one screen obey one session order.
 */
class Gen12GameStateProvider(
    override val sessionId: String,
    private val system: Gen12GameSystem,
    private val core: LibretroCoreCoordinator,
    private val guard: SnapshotSessionGuard
) : GameStateProvider {
    override val sourceKind = ObservationSourceKind.EMBEDDED_LIBRETRO

    private val listeners = CopyOnWriteArrayList<(VersionedBattleSnapshot) -> Unit>()

    /** Null when [trust] does not allow live reads. */
    fun read(trust: RuntimeRomTrust): Gen12Observation? {
        if (!trust.mayReadLiveMemory) return null
        val gen1 = system.gen1Variant
        val gen2 = system.gen2Variant
        val party: List<ParsedPokemon>?
        var badges: Int? = null
        if (gen1 != null) {
            val snapshot = core.readGen1Party(gen1)
            party = snapshot?.members?.map(Gen12LiveState::fromParty)
            badges = snapshot?.badgesMask
        } else {
            party = core.readGen2Party(gen2!!)?.members?.map(Gen12LiveState::fromParty)
        }
        // One unreadable member means the block was mid-update; never publish a shifted party.
        val validParty = party?.takeIf { members -> members.all { it.isValid } }
        if (!trust.mayReadBattleState) {
            return Gen12Observation(validParty, badges, BattlePresence.UNKNOWN, battle = null)
        }

        val inBattle: Boolean?
        val battle: Gen12LiveBattle?
        if (gen1 != null) {
            val snapshot = core.readGen1Battle(gen1)
            inBattle = snapshot?.let { it.battle != null }
            battle = Gen12LiveState.battle(snapshot, validParty.orEmpty())
        } else {
            val snapshot = core.readGen2Battle(gen2!!)
            inBattle = snapshot?.let { it.battle != null }
            battle = Gen12LiveState.battle(snapshot, validParty.orEmpty())
        }
        val presence = when {
            inBattle == false -> BattlePresence.NOT_OBSERVED
            battle != null && battle.player.isValid && battle.enemy.isValid -> BattlePresence.OBSERVED
            else -> BattlePresence.UNKNOWN
        }
        return Gen12Observation(
            validParty, badges, presence, battle.takeIf { presence == BattlePresence.OBSERVED }
        )
    }

    /** Offers one tick to the session guard and notifies listeners when it is accepted. */
    fun publish(input: LiveSnapshotInput, sequence: Long, timestampMs: Long, packVersion: String): GuardDecision {
        val decision = guard.offer(LiveSnapshotFactory.build(input, sessionId, sequence, timestampMs, packVersion))
        if (decision is GuardDecision.Accepted) notifyListeners(decision.snapshot)
        return decision
    }

    override fun latestSnapshot(): VersionedBattleSnapshot? =
        guard.currentSnapshot()?.takeIf { it.sessionId == sessionId }

    override fun addListener(listener: (VersionedBattleSnapshot) -> Unit) {
        listeners += listener
    }

    override fun removeListener(listener: (VersionedBattleSnapshot) -> Unit) {
        listeners -= listener
    }

    override fun invalidate(reason: SnapshotInvalidationReason, timestampMs: Long, atSequenceOrFrame: Long?) {
        // The guard may already have moved on to another session, which is not ours to invalidate.
        if (latestSnapshot() == null) {
            guard.tombstoneSession(sessionId)
            return
        }
        guard.invalidate(reason, timestampMs, atSequenceOrFrame)?.let(::notifyListeners)
    }

    override fun close() {
        invalidate(SnapshotInvalidationReason.PROVIDER_DISCONNECT)
        listeners.clear()
    }

    private fun notifyListeners(snapshot: VersionedBattleSnapshot) = listeners.forEach { it(snapshot) }
}
