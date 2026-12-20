package com.dualdex.state

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionedBattleSnapshotTest {

    // ---- Fixtures ----

    private fun combatant(
        slotIndex: Int = 0,
        species: ProvenancedValue<String> = ProvenancedValue.confirmed("Pikachu", 1_000L),
        level: ProvenancedValue<Int> = ProvenancedValue.confirmed(50, 1_000L),
        currentHp: ProvenancedValue<Int> = ProvenancedValue.confirmed(120, 1_000L),
        maxHp: ProvenancedValue<Int> = ProvenancedValue.confirmed(120, 1_000L),
        moves: List<ProvenancedValue<String>> = emptyList()
    ): BattleCombatantSnapshot =
        BattleCombatantSnapshot(
            slotIndex = slotIndex,
            species = species,
            level = level,
            currentHp = currentHp,
            maxHp = maxHp,
            moves = moves
        )

    private fun confirmedField(observedAtMs: Long = 1_000L): BattleFieldSnapshot =
        BattleFieldSnapshot(
            battleFormat = ProvenancedValue.confirmed("Singles", observedAtMs),
            weather = ProvenancedValue.confirmed("None", observedAtMs),
            terrain = ProvenancedValue.confirmed("None", observedAtMs),
            trickRoomActive = ProvenancedValue.confirmed(false, observedAtMs),
            playerSideConditions = ProvenancedValue.confirmed(emptySet<String>(), observedAtMs),
            opponentSideConditions = ProvenancedValue.confirmed(setOf("Spikes"), observedAtMs)
        )

    private fun snapshot(
        sessionId: String = "session-a",
        sequence: Long = 1L,
        timestampMs: Long = 1_000L,
        playerCombatants: List<BattleCombatantSnapshot> = listOf(combatant()),
        opponentCombatants: List<BattleCombatantSnapshot> = listOf(combatant()),
        fieldState: BattleFieldSnapshot = confirmedField()
    ): VersionedBattleSnapshot =
        VersionedBattleSnapshot(
            sessionId = sessionId,
            sourceKind = ObservationSourceKind.EMBEDDED_LIBRETRO,
            sequenceOrFrame = sequence,
            timestampMs = timestampMs,
            rulesetId = "gen3_vanilla",
            packVersion = "1.0.0",
            playerCombatants = playerCombatants,
            opponentCombatants = opponentCombatants,
            fieldState = fieldState
        )

    private fun accepted(decision: GuardDecision): GuardDecision.Accepted {
        assertTrue("expected Accepted but was $decision", decision is GuardDecision.Accepted)
        return decision as GuardDecision.Accepted
    }

    private fun rejected(decision: GuardDecision): GuardDecision.Rejected {
        assertTrue("expected Rejected but was $decision", decision is GuardDecision.Rejected)
        return decision as GuardDecision.Rejected
    }

    // ---- Enums ----

    @Test
    fun enums_exposeTheContractEntries() {
        assertEquals(
            listOf("EMBEDDED_LIBRETRO", "MANUAL_IMPORT", "RESTRICTED_EXTERNAL"),
            ObservationSourceKind.values().map { it.name }
        )
        assertEquals(
            listOf(
                "ROM_RESET",
                "TITLE_TRANSITION",
                "BATTLE_EXIT",
                "PROVIDER_DISCONNECT",
                "SESSION_SWITCH",
                "MANUAL_CLEAR"
            ),
            SnapshotInvalidationReason.values().map { it.name }
        )
        assertEquals(
            listOf("NON_MONOTONIC_SEQUENCE", "SESSION_INVALIDATED", "TOMBSTONED_SESSION"),
            RejectionReason.values().map { it.name }
        )
    }

    // ---- Validation invariants ----

    @Test
    fun statStages_defaultToZero_andAcceptBounds() {
        assertEquals(BattleStatStages(0, 0, 0, 0, 0, 0, 0), BattleStatStages())
        val extremes = BattleStatStages(atk = -6, def = 6, spa = -6, spd = 6, spe = -6, accuracy = 6, evasion = -6)
        assertEquals(-6, extremes.atk)
        assertEquals(6, extremes.def)
        assertEquals(-6, extremes.evasion)
    }

    @Test
    fun statStages_rejectOutOfRangeForEveryStat() {
        for (bad in listOf(-7, 7)) {
            assertThrows(IllegalArgumentException::class.java) { BattleStatStages(atk = bad) }
            assertThrows(IllegalArgumentException::class.java) { BattleStatStages(def = bad) }
            assertThrows(IllegalArgumentException::class.java) { BattleStatStages(spa = bad) }
            assertThrows(IllegalArgumentException::class.java) { BattleStatStages(spd = bad) }
            assertThrows(IllegalArgumentException::class.java) { BattleStatStages(spe = bad) }
            assertThrows(IllegalArgumentException::class.java) { BattleStatStages(accuracy = bad) }
            assertThrows(IllegalArgumentException::class.java) { BattleStatStages(evasion = bad) }
        }
    }

    @Test
    fun combatant_rejectsNegativeSlotIndex_andDefaultsOptionalFieldsToUnknown() {
        assertThrows(IllegalArgumentException::class.java) { combatant(slotIndex = -1) }
        val mon = combatant(slotIndex = 0)
        assertEquals(FieldProvenance.UNKNOWN, mon.status.provenance)
        assertEquals(FieldProvenance.UNKNOWN, mon.heldItem.provenance)
        assertEquals(FieldProvenance.UNKNOWN, mon.ability.provenance)
        assertEquals(FieldProvenance.UNKNOWN, mon.statStages.provenance)
        assertTrue(mon.moves.isEmpty())
    }

    @Test
    fun snapshot_rejectsBlankIdentifiers() {
        for (blank in listOf("", "   ")) {
            assertThrows(IllegalArgumentException::class.java) { snapshot(sessionId = blank) }
            assertThrows(IllegalArgumentException::class.java) {
                snapshot().copy(rulesetId = blank)
            }
            assertThrows(IllegalArgumentException::class.java) {
                snapshot().copy(packVersion = blank)
            }
        }
    }

    @Test
    fun snapshot_rejectsNegativeSequenceAndTimestamp_acceptsZero() {
        assertThrows(IllegalArgumentException::class.java) { snapshot(sequence = -1L) }
        assertThrows(IllegalArgumentException::class.java) { snapshot(timestampMs = -1L) }
        val zero = snapshot(sequence = 0L, timestampMs = 0L)
        assertEquals(0L, zero.sequenceOrFrame)
        assertEquals(0L, zero.timestampMs)
    }

    @Test
    fun snapshot_defaultsAreEmptyAndValid() {
        val bare = VersionedBattleSnapshot(
            sessionId = "s",
            sourceKind = ObservationSourceKind.MANUAL_IMPORT,
            sequenceOrFrame = 0L,
            timestampMs = 0L,
            rulesetId = "champions_reg_m_d",
            packVersion = "2026.1"
        )
        assertTrue(bare.isValid)
        assertNull(bare.invalidationReason)
        assertTrue(bare.playerCombatants.isEmpty())
        assertTrue(bare.opponentCombatants.isEmpty())
        assertEquals(BattleFieldSnapshot(), bare.fieldState)
    }

    @Test
    fun snapshot_rejectsInvalidatedSnapshotCarryingBattleData() {
        assertThrows(IllegalArgumentException::class.java) {
            snapshot().copy(invalidationReason = SnapshotInvalidationReason.BATTLE_EXIT)
        }
        assertThrows(IllegalArgumentException::class.java) {
            snapshot(playerCombatants = emptyList(), opponentCombatants = emptyList())
                .copy(invalidationReason = SnapshotInvalidationReason.BATTLE_EXIT)
        }
    }

    // ---- Provenance roll-up ----

    @Test
    fun combatantWeakestProvenance_coversCoreFieldsMovesAndPopulatedOptionalFields() {
        assertEquals(FieldProvenance.CONFIRMED, combatant().weakestProvenance())
        assertEquals(
            FieldProvenance.IMPORTED,
            combatant(level = ProvenancedValue.imported(50)).weakestProvenance()
        )
        assertEquals(
            FieldProvenance.INFERRED,
            combatant(
                moves = listOf(
                    ProvenancedValue.confirmed("Thunderbolt"),
                    ProvenancedValue.inferred("Surf")
                )
            ).weakestProvenance()
        )
        assertEquals(
            FieldProvenance.UNKNOWN,
            combatant(currentHp = ProvenancedValue.unknown()).weakestProvenance()
        )
        // UNKNOWN optional fields (status, heldItem, ability, statStages) are skipped...
        assertEquals(FieldProvenance.UNKNOWN, combatant().heldItem.provenance)
        assertEquals(FieldProvenance.CONFIRMED, combatant().weakestProvenance())
        // ...but populated ones participate, so they are never masked as CONFIRMED.
        assertEquals(
            FieldProvenance.CONFLICTED,
            combatant().copy(heldItem = ProvenancedValue.conflicted("Leftovers", "Sitrus Berry"))
                .weakestProvenance()
        )
        assertEquals(
            FieldProvenance.STALE,
            combatant().copy(ability = ProvenancedValue.stale("Static")).weakestProvenance()
        )
        assertEquals(
            FieldProvenance.INFERRED,
            combatant().copy(status = ProvenancedValue.inferred("PAR")).weakestProvenance()
        )
        assertEquals(
            FieldProvenance.IMPORTED,
            combatant().copy(statStages = ProvenancedValue.imported(BattleStatStages(atk = 2)))
                .weakestProvenance()
        )
        assertEquals(
            FieldProvenance.CONFIRMED,
            combatant().copy(
                status = ProvenancedValue.confirmed("None"),
                heldItem = ProvenancedValue.confirmed("Leftovers"),
                ability = ProvenancedValue.confirmed("Static"),
                statStages = ProvenancedValue.confirmed(BattleStatStages())
            ).weakestProvenance()
        )
    }

    @Test
    fun overallProvenance_inheritsConflictFromPopulatedOptionalField() {
        val snap = snapshot(
            opponentCombatants = listOf(
                combatant().copy(heldItem = ProvenancedValue.conflicted("Leftovers", "Sitrus Berry"))
            )
        )
        assertEquals(FieldProvenance.CONFLICTED, snap.overallProvenance())
    }

    // ---- Immutability & value semantics ----

    @Test
    fun combatant_defensivelyCopiesMoves() {
        val moves = mutableListOf(ProvenancedValue.confirmed("Thunderbolt"))
        val mon = combatant(moves = moves)
        val before = mon.hashCode()
        moves.add(ProvenancedValue.confirmed("Surf"))
        moves[0] = ProvenancedValue.inferred("Tackle")
        assertEquals(listOf(ProvenancedValue.confirmed("Thunderbolt")), mon.moves)
        assertEquals(before, mon.hashCode())
        assertThrows(UnsupportedOperationException::class.java) {
            (mon.moves as MutableList<ProvenancedValue<String>>).add(ProvenancedValue.confirmed("Surf"))
        }
        // copy(...) copies too.
        val copied = mon.copy(moves = moves)
        moves.clear()
        assertEquals(2, copied.moves.size)
    }

    @Test
    fun field_defensivelyCopiesSideConditionSets() {
        val player = mutableSetOf("Reflect")
        val opponentA = mutableSetOf("Spikes")
        val opponentB = mutableSetOf("Light Screen")
        val field = BattleFieldSnapshot(
            playerSideConditions = ProvenancedValue.confirmed<Set<String>>(player, 1L, "ram"),
            opponentSideConditions = ProvenancedValue.conflicted<Set<String>>(
                opponentA,
                opponentB,
                2L,
                conflictOrigin = FieldProvenance.CONFIRMED
            )
        )
        val before = field.hashCode()
        player.add("Safeguard")
        opponentA.clear()
        opponentB.add("Spikes")
        assertEquals(setOf("Reflect"), field.playerSideConditions.value)
        assertEquals(setOf("Spikes"), field.opponentSideConditions.value)
        assertEquals(setOf("Light Screen"), field.opponentSideConditions.conflictingValue)
        // Provenance metadata survives normalization.
        assertEquals(FieldProvenance.CONFIRMED, field.playerSideConditions.provenance)
        assertEquals(1L, field.playerSideConditions.observedAtMs)
        assertEquals("ram", field.playerSideConditions.sourceDetail)
        assertEquals(FieldProvenance.CONFIRMED, field.opponentSideConditions.conflictOrigin)
        assertEquals(before, field.hashCode())
        val stored = requireNotNull(field.playerSideConditions.value)
        assertThrows(UnsupportedOperationException::class.java) {
            (stored as MutableSet<String>).add("Tailwind")
        }
    }

    @Test
    fun snapshot_defensivelyCopiesCombatantLists() {
        val players = mutableListOf(combatant())
        val opponents = mutableListOf(combatant(slotIndex = 1))
        val snap = snapshot(playerCombatants = players, opponentCombatants = opponents)
        val before = snap.hashCode()
        players.clear()
        opponents.add(combatant(slotIndex = 2))
        assertEquals(1, snap.playerCombatants.size)
        assertEquals(1, snap.opponentCombatants.size)
        assertEquals(before, snap.hashCode())
        assertEquals(FieldProvenance.CONFIRMED, snap.overallProvenance())
    }

    @Test
    fun invalidatedSnapshot_cannotBeRefilledThroughCallerList() {
        val buffer = mutableListOf<BattleCombatantSnapshot>()
        val tombstone = VersionedBattleSnapshot(
            sessionId = "session-a",
            sourceKind = ObservationSourceKind.EMBEDDED_LIBRETRO,
            sequenceOrFrame = 1L,
            timestampMs = 0L,
            rulesetId = "gen3_vanilla",
            packVersion = "1.0.0",
            playerCombatants = buffer,
            opponentCombatants = buffer,
            invalidationReason = SnapshotInvalidationReason.BATTLE_EXIT
        )
        buffer.add(combatant())
        assertFalse(tombstone.isValid)
        assertTrue(tombstone.playerCombatants.isEmpty())
        assertTrue(tombstone.opponentCombatants.isEmpty())
        assertEquals(FieldProvenance.UNKNOWN, tombstone.overallProvenance())

        // Same for a tombstone derived via invalidated(...) from a buffer-backed snapshot.
        val live = snapshot(playerCombatants = buffer)
        val derived = live.invalidated(SnapshotInvalidationReason.MANUAL_CLEAR)
        buffer.add(combatant(slotIndex = 1))
        assertTrue(derived.playerCombatants.isEmpty())
        assertEquals(1, live.playerCombatants.size)
    }

    @Test
    fun valueSemantics_equalsHashCodeCopyAndToStringMatchDataClassBehaviour() {
        val a = snapshot(playerCombatants = mutableListOf(combatant()))
        val b = snapshot(playerCombatants = listOf(combatant()))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertEquals(a, a.copy())
        assertNotEquals(a, a.copy(sequenceOrFrame = 2L))
        assertNotEquals(a, a.copy(opponentCombatants = emptyList()))
        assertEquals(2L, a.copy(sequenceOrFrame = 2L).sequenceOrFrame)
        assertEquals(combatant(), combatant())
        assertEquals(combatant().hashCode(), combatant().hashCode())
        assertNotEquals(combatant(), combatant(slotIndex = 1))
        assertEquals(confirmedField(), confirmedField())
        assertEquals(confirmedField().hashCode(), confirmedField().hashCode())
        assertNotEquals(confirmedField(), confirmedField(observedAtMs = 2L))
        assertNotEquals(a, Any())
        assertTrue(a.toString().startsWith("VersionedBattleSnapshot(sessionId=session-a, "))
        assertTrue(combatant().toString().startsWith("BattleCombatantSnapshot(slotIndex=0, "))
        assertTrue(BattleFieldSnapshot().toString().startsWith("BattleFieldSnapshot(battleFormat="))
    }

    @Test
    fun fieldWeakestProvenance_coversAllSixFields() {
        assertEquals(FieldProvenance.UNKNOWN, BattleFieldSnapshot().weakestProvenance())
        assertEquals(FieldProvenance.CONFIRMED, confirmedField().weakestProvenance())
        assertEquals(
            FieldProvenance.STALE,
            confirmedField().copy(weather = ProvenancedValue.stale("Rain")).weakestProvenance()
        )
        assertEquals(
            FieldProvenance.UNKNOWN,
            confirmedField().copy(terrain = ProvenancedValue.unknown()).weakestProvenance()
        )
        assertEquals(
            FieldProvenance.INFERRED,
            confirmedField()
                .copy(opponentSideConditions = ProvenancedValue.inferred(setOf("Reflect")))
                .weakestProvenance()
        )
    }

    @Test
    fun overallProvenance_isConfirmedWhenEverythingIsConfirmed() {
        assertEquals(FieldProvenance.CONFIRMED, snapshot().overallProvenance())
    }

    @Test
    fun overallProvenance_inheritsWeakestFromCombatantCoreField() {
        val snap = snapshot(
            opponentCombatants = listOf(
                combatant(),
                combatant(slotIndex = 1, maxHp = ProvenancedValue.inferred(300))
            )
        )
        assertEquals(FieldProvenance.INFERRED, snap.overallProvenance())
    }

    @Test
    fun overallProvenance_inheritsWeakestFromMoves() {
        val snap = snapshot(
            playerCombatants = listOf(
                combatant(
                    moves = listOf(
                        ProvenancedValue.confirmed("Thunderbolt"),
                        ProvenancedValue.conflicted("Surf", "Ice Beam")
                    )
                )
            )
        )
        assertEquals(FieldProvenance.CONFLICTED, snap.overallProvenance())
    }

    @Test
    fun overallProvenance_inheritsWeakestFromField() {
        val snap = snapshot(
            fieldState = confirmedField().copy(weather = ProvenancedValue.imported("Rain"))
        )
        assertEquals(FieldProvenance.IMPORTED, snap.overallProvenance())
        assertEquals(
            FieldProvenance.UNKNOWN,
            snapshot(fieldState = BattleFieldSnapshot()).overallProvenance()
        )
    }

    @Test
    fun overallProvenance_isUnknownWithoutCombatants_andWhenInvalidated() {
        val empty = snapshot(playerCombatants = emptyList(), opponentCombatants = emptyList())
        assertEquals(FieldProvenance.UNKNOWN, empty.overallProvenance())

        val oneSided = snapshot(opponentCombatants = emptyList())
        assertEquals(FieldProvenance.CONFIRMED, oneSided.overallProvenance())

        val invalidated = snapshot().invalidated(SnapshotInvalidationReason.BATTLE_EXIT)
        assertEquals(FieldProvenance.UNKNOWN, invalidated.overallProvenance())
    }

    // ---- invalidated(...) ----

    @Test
    fun invalidated_clearsBattleDataAndIncrementsSequence() {
        val live = snapshot(sequence = 41L, timestampMs = 5_000L)
        val invalidated = live.invalidated(SnapshotInvalidationReason.ROM_RESET)
        assertFalse(invalidated.isValid)
        assertEquals(SnapshotInvalidationReason.ROM_RESET, invalidated.invalidationReason)
        assertEquals(42L, invalidated.sequenceOrFrame)
        assertEquals(5_000L, invalidated.timestampMs)
        assertTrue(invalidated.playerCombatants.isEmpty())
        assertTrue(invalidated.opponentCombatants.isEmpty())
        assertEquals(BattleFieldSnapshot(), invalidated.fieldState)
        // Identity is preserved.
        assertEquals(live.sessionId, invalidated.sessionId)
        assertEquals(live.sourceKind, invalidated.sourceKind)
        assertEquals(live.rulesetId, invalidated.rulesetId)
        assertEquals(live.packVersion, invalidated.packVersion)
        // The original is untouched.
        assertTrue(live.isValid)
        assertEquals(1, live.playerCombatants.size)
    }

    @Test
    fun invalidated_acceptsExplicitSequenceAndTimestamp_rejectsNonIncreasingSequence() {
        val live = snapshot(sequence = 41L, timestampMs = 5_000L)
        val invalidated = live.invalidated(
            SnapshotInvalidationReason.TITLE_TRANSITION,
            nextSequence = 100L,
            atTimestampMs = 9_000L
        )
        assertEquals(100L, invalidated.sequenceOrFrame)
        assertEquals(9_000L, invalidated.timestampMs)
        assertThrows(IllegalArgumentException::class.java) {
            live.invalidated(SnapshotInvalidationReason.TITLE_TRANSITION, nextSequence = 41L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            live.invalidated(SnapshotInvalidationReason.TITLE_TRANSITION, nextSequence = 40L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            live.invalidated(SnapshotInvalidationReason.TITLE_TRANSITION, atTimestampMs = -1L)
        }
    }

    // ---- Snapshot staleness ----

    @Test
    fun evaluateStaleness_agesCombatantsMovesAndField_respectingBoundary() {
        val snap = snapshot(
            playerCombatants = listOf(
                combatant(
                    species = ProvenancedValue.confirmed("Pikachu", 1_000L),
                    level = ProvenancedValue.confirmed(50, 2_000L),
                    moves = listOf(
                        ProvenancedValue.confirmed("Thunderbolt", 1_000L),
                        ProvenancedValue.imported("Surf")
                    )
                ).copy(ability = ProvenancedValue.inferred("Static", 1_000L))
            ),
            fieldState = confirmedField(observedAtMs = 1_000L)
                .copy(weather = ProvenancedValue.confirmed("Rain", 2_000L))
        )

        // age == maxAge for the 1_000L values: still fresh.
        assertEquals(snap, snap.evaluateStaleness(nowMs = 1_500L, maxAgeMs = 500L))

        val aged = snap.evaluateStaleness(nowMs = 2_001L, maxAgeMs = 1_000L)
        val mon = aged.playerCombatants[0]
        assertEquals(FieldProvenance.STALE, mon.species.provenance)
        assertEquals("Pikachu", mon.species.value)
        assertEquals(FieldProvenance.CONFIRMED, mon.level.provenance)
        assertEquals(FieldProvenance.STALE, mon.ability.provenance)
        assertEquals(FieldProvenance.STALE, mon.moves[0].provenance)
        assertEquals(FieldProvenance.IMPORTED, mon.moves[1].provenance)
        assertEquals(FieldProvenance.UNKNOWN, mon.heldItem.provenance)
        assertEquals(FieldProvenance.STALE, aged.opponentCombatants[0].species.provenance)
        assertEquals(FieldProvenance.STALE, aged.fieldState.battleFormat.provenance)
        assertEquals(FieldProvenance.CONFIRMED, aged.fieldState.weather.provenance)
        assertEquals(FieldProvenance.STALE, aged.overallProvenance())
        // Identity is unchanged and the source snapshot is not mutated.
        assertEquals(snap.sequenceOrFrame, aged.sequenceOrFrame)
        assertEquals(snap.timestampMs, aged.timestampMs)
        assertEquals(FieldProvenance.CONFIRMED, snap.overallProvenance())
    }

    @Test
    fun evaluateStaleness_leavesInvalidatedSnapshotUntouched_andRejectsNegativeMaxAge() {
        val invalidated = snapshot().invalidated(SnapshotInvalidationReason.MANUAL_CLEAR)
        assertSame(invalidated, invalidated.evaluateStaleness(99_999L, 0L))
        assertThrows(IllegalArgumentException::class.java) {
            snapshot().evaluateStaleness(10L, -1L)
        }
    }

    // ---- SnapshotSessionGuard: sequencing ----

    @Test
    fun guard_startsEmpty() {
        val guard = SnapshotSessionGuard()
        assertNull(guard.currentSnapshot())
        assertNull(guard.currentValidSnapshot())
        assertNull(guard.invalidate(SnapshotInvalidationReason.MANUAL_CLEAR, 0L))
        assertNull(guard.onRomReset(0L))
        assertNull(guard.onTitleTransition(0L))
        assertNull(guard.onBattleExit(0L))
        assertNull(guard.onProviderDisconnect(0L))
        assertNull(guard.currentSnapshot())
    }

    @Test
    fun guard_acceptsStrictlyIncreasingSequences() {
        val guard = SnapshotSessionGuard()
        val first = snapshot(sequence = 0L)
        val second = snapshot(sequence = 1L)
        val third = snapshot(sequence = 500L)

        val firstDecision = accepted(guard.offer(first))
        assertSame(first, firstDecision.snapshot)
        assertNull(firstDecision.replacedSessionId)
        assertNull(accepted(guard.offer(second)).replacedSessionId)
        assertSame(third, accepted(guard.offer(third)).snapshot)

        assertSame(third, guard.currentSnapshot())
        assertSame(third, guard.currentValidSnapshot())
    }

    @Test
    fun guard_rejectsDuplicateAndRegressedSequencesWithoutCorruptingLatest() {
        val guard = SnapshotSessionGuard()
        val latest = snapshot(sequence = 10L)
        accepted(guard.offer(latest))

        val duplicate = snapshot(sequence = 10L, timestampMs = 2_000L)
        val duplicateDecision = rejected(guard.offer(duplicate))
        assertEquals(RejectionReason.NON_MONOTONIC_SEQUENCE, duplicateDecision.reason)
        assertSame(duplicate, duplicateDecision.snapshot)
        assertSame(latest, guard.currentSnapshot())

        val regressed = snapshot(sequence = 9L, timestampMs = 3_000L)
        assertEquals(
            RejectionReason.NON_MONOTONIC_SEQUENCE,
            rejected(guard.offer(regressed)).reason
        )
        assertSame(latest, guard.currentSnapshot())
        assertSame(latest, guard.currentValidSnapshot())

        // The sequence floor is unchanged by the rejections.
        accepted(guard.offer(snapshot(sequence = 11L)))
    }

    // ---- SnapshotSessionGuard: invalidation ----

    @Test
    fun guard_everyReasonInvalidatesImmediately() {
        for (reason in SnapshotInvalidationReason.values()) {
            val guard = SnapshotSessionGuard()
            accepted(guard.offer(snapshot(sequence = 7L, timestampMs = 1_000L)))

            val invalidated = requireNotNull(guard.invalidate(reason, 2_000L))
            assertEquals(reason.name, reason, invalidated.invalidationReason)
            assertFalse(invalidated.isValid)
            assertEquals(8L, invalidated.sequenceOrFrame)
            assertEquals(2_000L, invalidated.timestampMs)
            assertTrue(invalidated.playerCombatants.isEmpty())
            assertTrue(invalidated.opponentCombatants.isEmpty())
            assertEquals(BattleFieldSnapshot(), invalidated.fieldState)
            assertEquals(FieldProvenance.UNKNOWN, invalidated.overallProvenance())

            assertSame(invalidated, guard.currentSnapshot())
            assertNull(reason.name, guard.currentValidSnapshot())
        }
    }

    @Test
    fun guard_convenienceMethodsMapToTheirReasons() {
        val cases = listOf<Pair<SnapshotInvalidationReason, (SnapshotSessionGuard) -> VersionedBattleSnapshot?>>(
            SnapshotInvalidationReason.ROM_RESET to { g: SnapshotSessionGuard -> g.onRomReset(2_000L) },
            SnapshotInvalidationReason.TITLE_TRANSITION to { g: SnapshotSessionGuard -> g.onTitleTransition(2_000L) },
            SnapshotInvalidationReason.BATTLE_EXIT to { g: SnapshotSessionGuard -> g.onBattleExit(2_000L) },
            SnapshotInvalidationReason.PROVIDER_DISCONNECT to { g: SnapshotSessionGuard -> g.onProviderDisconnect(2_000L) }
        )
        for ((reason, action) in cases) {
            val guard = SnapshotSessionGuard()
            accepted(guard.offer(snapshot(sequence = 3L)))
            val invalidated = requireNotNull(action(guard))
            assertEquals(reason, invalidated.invalidationReason)
            assertEquals(4L, invalidated.sequenceOrFrame)
            assertEquals(2_000L, invalidated.timestampMs)
            assertTrue(invalidated.playerCombatants.isEmpty())
            assertNull(guard.currentValidSnapshot())
        }
    }

    @Test
    fun guard_invalidationTimestampNeverRegresses_andRejectsNegative() {
        val guard = SnapshotSessionGuard()
        accepted(guard.offer(snapshot(sequence = 1L, timestampMs = 5_000L)))
        assertThrows(IllegalArgumentException::class.java) {
            guard.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, -1L)
        }
        // The failed call changed nothing.
        val stillValid = requireNotNull(guard.currentValidSnapshot())
        assertEquals(1L, stillValid.sequenceOrFrame)

        val invalidated = requireNotNull(guard.onBattleExit(0L))
        assertEquals(5_000L, invalidated.timestampMs)
    }

    @Test
    fun guard_romResetAndProviderDisconnect_rejectLateInFlightFramesOnSameSession() {
        for (reason in listOf(
            SnapshotInvalidationReason.ROM_RESET,
            SnapshotInvalidationReason.PROVIDER_DISCONNECT,
            SnapshotInvalidationReason.SESSION_SWITCH
        )) {
            val guard = SnapshotSessionGuard()
            accepted(guard.offer(snapshot(sequence = 10L)))
            val invalidated = requireNotNull(guard.invalidate(reason, 2_000L))
            assertTrue(guard.isTombstoned("session-a"))

            // Late frames from an in-flight async reader: lower, equal, and much higher.
            for (lateSequence in listOf(5L, 11L, 12L, 10_000L)) {
                val late = snapshot(sequence = lateSequence, timestampMs = 3_000L)
                val decision = rejected(guard.offer(late))
                assertEquals(reason.name, RejectionReason.SESSION_INVALIDATED, decision.reason)
                assertSame(late, decision.snapshot)
            }
            assertSame(invalidated, guard.currentSnapshot())
            assertNull(guard.currentValidSnapshot())
        }
    }

    @Test
    fun guard_battleExitAndTitleTransition_allowReentryOnStrictlyHigherSequence() {
        for (reason in listOf(
            SnapshotInvalidationReason.BATTLE_EXIT,
            SnapshotInvalidationReason.TITLE_TRANSITION,
            SnapshotInvalidationReason.MANUAL_CLEAR
        )) {
            val guard = SnapshotSessionGuard()
            accepted(guard.offer(snapshot(sequence = 10L)))
            val invalidated = requireNotNull(guard.invalidate(reason, 2_000L))
            assertEquals(11L, invalidated.sequenceOrFrame)
            assertFalse(guard.isTombstoned("session-a"))
            assertNull(guard.currentValidSnapshot())

            // The invalidation consumed sequence 11; 10 and 11 are no longer acceptable.
            assertEquals(
                RejectionReason.NON_MONOTONIC_SEQUENCE,
                rejected(guard.offer(snapshot(sequence = 10L))).reason
            )
            assertEquals(
                RejectionReason.NON_MONOTONIC_SEQUENCE,
                rejected(guard.offer(snapshot(sequence = 11L))).reason
            )
            assertNull(reason.name, guard.currentValidSnapshot())

            val nextBattle = snapshot(sequence = 12L, timestampMs = 4_000L)
            val decision = accepted(guard.offer(nextBattle))
            assertNull(decision.replacedSessionId)
            val current = requireNotNull(guard.currentValidSnapshot())
            assertSame(nextBattle, current)
        }
    }

    @Test
    fun guard_repeatedInvalidationKeepsBumpingSequence_andCanEscalateToTerminal() {
        val guard = SnapshotSessionGuard()
        accepted(guard.offer(snapshot(sequence = 10L)))
        val exit = requireNotNull(guard.onBattleExit(2_000L))
        val reset = requireNotNull(guard.onRomReset(3_000L))
        assertEquals(11L, exit.sequenceOrFrame)
        assertEquals(12L, reset.sequenceOrFrame)
        assertEquals(SnapshotInvalidationReason.ROM_RESET, reset.invalidationReason)
        assertEquals(
            RejectionReason.SESSION_INVALIDATED,
            rejected(guard.offer(snapshot(sequence = 99L))).reason
        )
    }

    // ---- SnapshotSessionGuard: session switching & tombstones ----

    @Test
    fun guard_switchesToFreshSessionAndReportsReplacedSession() {
        val guard = SnapshotSessionGuard()
        accepted(guard.offer(snapshot(sessionId = "session-a", sequence = 900L)))

        // The new session's sequence floor is its own first sequence, not the old one.
        val fresh = snapshot(sessionId = "session-b", sequence = 3L)
        val decision = accepted(guard.offer(fresh))
        assertEquals("session-a", decision.replacedSessionId)
        assertSame(fresh, decision.snapshot)
        assertSame(fresh, guard.currentValidSnapshot())

        assertEquals(
            RejectionReason.NON_MONOTONIC_SEQUENCE,
            rejected(guard.offer(snapshot(sessionId = "session-b", sequence = 3L))).reason
        )
        val next = accepted(guard.offer(snapshot(sessionId = "session-b", sequence = 4L)))
        assertNull(next.replacedSessionId)
    }

    @Test
    fun guard_replacedSessionIsTombstoned_soItsLateFramesCannotSwitchBack() {
        val guard = SnapshotSessionGuard()
        accepted(guard.offer(snapshot(sessionId = "session-a", sequence = 10L)))
        val fresh = snapshot(sessionId = "session-b", sequence = 1L)
        accepted(guard.offer(fresh))
        assertTrue(guard.isTombstoned("session-a"))
        assertFalse(guard.isTombstoned("session-b"))

        val late = rejected(guard.offer(snapshot(sessionId = "session-a", sequence = 11L)))
        assertEquals(RejectionReason.TOMBSTONED_SESSION, late.reason)
        assertSame(fresh, guard.currentValidSnapshot())
    }

    @Test
    fun guard_freshSessionAfterTerminalInvalidation_thenOldSessionStaysTombstoned() {
        val guard = SnapshotSessionGuard()
        accepted(guard.offer(snapshot(sessionId = "session-a", sequence = 10L)))
        requireNotNull(guard.onRomReset(2_000L))

        // While session-a is still the current (closed) session: SESSION_INVALIDATED.
        assertEquals(
            RejectionReason.SESSION_INVALIDATED,
            rejected(guard.offer(snapshot(sessionId = "session-a", sequence = 50L))).reason
        )

        val fresh = snapshot(sessionId = "session-b", sequence = 0L, timestampMs = 3_000L)
        val decision = accepted(guard.offer(fresh))
        assertEquals("session-a", decision.replacedSessionId)
        assertSame(fresh, guard.currentValidSnapshot())

        // Once another session has begun, reviving session-a is TOMBSTONED_SESSION.
        val revival = rejected(guard.offer(snapshot(sessionId = "session-a", sequence = 10_000L)))
        assertEquals(RejectionReason.TOMBSTONED_SESSION, revival.reason)
        assertSame(fresh, guard.currentValidSnapshot())

        // Still tombstoned even after the newer session is itself closed.
        requireNotNull(guard.onProviderDisconnect(4_000L))
        assertEquals(
            RejectionReason.TOMBSTONED_SESSION,
            rejected(guard.offer(snapshot(sessionId = "session-a", sequence = 20_000L))).reason
        )
        assertEquals(
            RejectionReason.SESSION_INVALIDATED,
            rejected(guard.offer(snapshot(sessionId = "session-b", sequence = 20_000L))).reason
        )
        assertNull(guard.currentValidSnapshot())
    }

    // ---- SnapshotSessionGuard: pre-invalidated incoming snapshots ----

    @Test
    fun guard_acceptsPreInvalidatedSnapshot_nonTerminalClearsValidStateButKeepsSession() {
        val guard = SnapshotSessionGuard()
        accepted(guard.offer(snapshot(sequence = 10L)))
        val exit = snapshot(sequence = 10L)
            .invalidated(SnapshotInvalidationReason.BATTLE_EXIT, nextSequence = 15L)

        val decision = accepted(guard.offer(exit))
        assertSame(exit, decision.snapshot)
        assertSame(exit, guard.currentSnapshot())
        assertNull(guard.currentValidSnapshot())
        assertFalse(guard.isTombstoned("session-a"))

        assertEquals(
            RejectionReason.NON_MONOTONIC_SEQUENCE,
            rejected(guard.offer(snapshot(sequence = 15L))).reason
        )
        val nextBattle = snapshot(sequence = 16L)
        accepted(guard.offer(nextBattle))
        assertSame(nextBattle, guard.currentValidSnapshot())
    }

    @Test
    fun guard_acceptsPreInvalidatedSnapshot_terminalTombstonesSession() {
        val guard = SnapshotSessionGuard()
        accepted(guard.offer(snapshot(sequence = 10L)))
        val reset = snapshot(sequence = 10L).invalidated(SnapshotInvalidationReason.ROM_RESET)

        accepted(guard.offer(reset))
        assertNull(guard.currentValidSnapshot())
        assertTrue(guard.isTombstoned("session-a"))
        assertEquals(
            RejectionReason.SESSION_INVALIDATED,
            rejected(guard.offer(snapshot(sequence = 500L))).reason
        )
    }

    @Test
    fun guard_preInvalidatedSnapshotStillObeysMonotonicity() {
        val guard = SnapshotSessionGuard()
        val live = snapshot(sequence = 10L)
        accepted(guard.offer(live))
        val staleExit = snapshot(sequence = 4L).invalidated(SnapshotInvalidationReason.BATTLE_EXIT)
        assertEquals(
            RejectionReason.NON_MONOTONIC_SEQUENCE,
            rejected(guard.offer(staleExit)).reason
        )
        assertSame(live, guard.currentValidSnapshot())
    }

    // ---- SnapshotSessionGuard: staleness on read ----

    @Test
    fun guard_currentValidSnapshot_evaluatesStalenessOnlyInTwoArgumentOverload() {
        val guard = SnapshotSessionGuard()
        val live = snapshot(sequence = 1L)
        accepted(guard.offer(live))

        assertSame(live, guard.currentValidSnapshot())
        assertThrows(IllegalArgumentException::class.java) { guard.currentValidSnapshot(-1L, 0L) }
        assertThrows(IllegalArgumentException::class.java) { guard.currentValidSnapshot(0L, -1L) }

        val fresh = requireNotNull(guard.currentValidSnapshot(nowMs = 1_500L, maxAgeMs = 500L))
        assertEquals(FieldProvenance.CONFIRMED, fresh.overallProvenance())

        val aged = requireNotNull(guard.currentValidSnapshot(nowMs = 1_501L, maxAgeMs = 500L))
        assertEquals(FieldProvenance.STALE, aged.overallProvenance())
        assertEquals(FieldProvenance.STALE, aged.playerCombatants[0].species.provenance)

        // Reading with staleness never mutates the stored snapshot.
        assertSame(live, guard.currentSnapshot())
        val stored = requireNotNull(guard.currentValidSnapshot())
        assertEquals(FieldProvenance.CONFIRMED, stored.overallProvenance())
    }

    // ---- SnapshotSessionGuard: explicit session lifecycle ----

    @Test
    fun guard_constructorValidatesArguments() {
        assertThrows(IllegalArgumentException::class.java) { SnapshotSessionGuard(maxTombstones = 0) }
        assertThrows(IllegalArgumentException::class.java) { SnapshotSessionGuard(initialSessionId = " ") }
        assertEquals(512, SnapshotSessionGuard.DEFAULT_MAX_TOMBSTONES)
        val guard = SnapshotSessionGuard(initialSessionId = "session-a")
        assertNull(guard.currentSnapshot())
        assertFalse(guard.isTombstoned("session-a"))
        assertNull(accepted(guard.offer(snapshot(sequence = 0L))).replacedSessionId)
    }

    @Test
    fun guard_startSession_switchesTombstonesAndResetsFloor_idempotentForActive() {
        val guard = SnapshotSessionGuard()
        assertThrows(IllegalArgumentException::class.java) { guard.startSession("") }
        accepted(guard.offer(snapshot(sessionId = "session-a", sequence = 900L)))

        guard.startSession("session-b")
        assertTrue(guard.isTombstoned("session-a"))
        assertNull(guard.currentSnapshot())
        assertNull(guard.currentValidSnapshot())

        val first = snapshot(sessionId = "session-b", sequence = 0L)
        assertNull(accepted(guard.offer(first)).replacedSessionId)
        guard.startSession("session-b")
        assertSame(first, guard.currentValidSnapshot())
        assertEquals(
            RejectionReason.TOMBSTONED_SESSION,
            rejected(guard.offer(snapshot(sessionId = "session-a", sequence = 901L))).reason
        )
        assertThrows(IllegalStateException::class.java) { guard.startSession("session-a") }
        assertSame(first, guard.currentValidSnapshot())
    }

    @Test
    fun guard_tombstoneSession_closesActiveSessionAndRejectsItsFrames() {
        val guard = SnapshotSessionGuard()
        assertThrows(IllegalArgumentException::class.java) { guard.tombstoneSession("  ") }
        val live = snapshot(sequence = 1L)
        accepted(guard.offer(live))

        guard.tombstoneSession("session-a")
        assertTrue(guard.isTombstoned("session-a"))
        assertNull(guard.currentValidSnapshot())
        assertNull(guard.currentValidSnapshot(nowMs = 0L, maxAgeMs = 0L))
        assertSame(live, guard.currentSnapshot())
        assertNull(guard.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 0L))
        assertEquals(
            RejectionReason.SESSION_INVALIDATED,
            rejected(guard.offer(snapshot(sequence = 2L))).reason
        )
        // An unrelated session can still start afterwards.
        val fresh = snapshot(sessionId = "session-b", sequence = 0L)
        assertEquals("session-a", accepted(guard.offer(fresh)).replacedSessionId)
        assertSame(fresh, guard.currentValidSnapshot())
    }

    // ---- SnapshotSessionGuard: invalidation before any snapshot & fencing ----

    @Test
    fun guard_terminalInvalidationBeforeFirstSnapshot_tombstonesDeclaredSession() {
        for (reason in listOf(
            SnapshotInvalidationReason.ROM_RESET,
            SnapshotInvalidationReason.PROVIDER_DISCONNECT,
            SnapshotInvalidationReason.SESSION_SWITCH
        )) {
            val guard = SnapshotSessionGuard(initialSessionId = "session-a")
            assertNull(guard.invalidate(reason, 0L))
            assertTrue(reason.name, guard.isTombstoned("session-a"))
            assertNull(guard.currentSnapshot())

            // A late async frame for the closed session is rejected...
            assertEquals(
                RejectionReason.SESSION_INVALIDATED,
                rejected(guard.offer(snapshot(sequence = 5L))).reason
            )
            // ...and cannot hijack the next session once it starts.
            val fresh = snapshot(sessionId = "session-b", sequence = 0L)
            assertEquals("session-a", accepted(guard.offer(fresh)).replacedSessionId)
            assertEquals(
                RejectionReason.TOMBSTONED_SESSION,
                rejected(guard.offer(snapshot(sequence = 6L))).reason
            )
            assertSame(fresh, guard.currentValidSnapshot())
        }
    }

    @Test
    fun guard_nonTerminalInvalidationBeforeFirstSnapshot_fencesEarlierFrames() {
        val guard = SnapshotSessionGuard(initialSessionId = "session-a")
        assertNull(guard.onBattleExit(0L, atSequenceOrFrame = 50L))
        // A lower fence never lowers the floor.
        assertNull(guard.onTitleTransition(0L, atSequenceOrFrame = 10L))
        assertFalse(guard.isTombstoned("session-a"))
        assertEquals(
            RejectionReason.NON_MONOTONIC_SEQUENCE,
            rejected(guard.offer(snapshot(sequence = 50L))).reason
        )
        accepted(guard.offer(snapshot(sequence = 51L)))
    }

    @Test
    fun guard_invalidationWithoutAnySession_isNoOp() {
        val guard = SnapshotSessionGuard()
        assertNull(guard.onRomReset(0L))
        assertNull(guard.onBattleExit(0L, atSequenceOrFrame = 99L))
        assertFalse(guard.isTombstoned("session-a"))
        accepted(guard.offer(snapshot(sequence = 0L)))
    }

    @Test
    fun guard_invalidate_atSequenceOrFrameFencesInFlightFrames() {
        val guard = SnapshotSessionGuard()
        accepted(guard.offer(snapshot(sequence = 10L)))
        assertThrows(IllegalArgumentException::class.java) {
            guard.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 0L, atSequenceOrFrame = -1L)
        }
        val exit = requireNotNull(guard.onBattleExit(2_000L, atSequenceOrFrame = 100L))
        assertEquals(100L, exit.sequenceOrFrame)
        assertEquals(
            RejectionReason.NON_MONOTONIC_SEQUENCE,
            rejected(guard.offer(snapshot(sequence = 100L))).reason
        )
        accepted(guard.offer(snapshot(sequence = 101L)))

        // A fence below the current sequence still bumps by exactly one.
        val clear = requireNotNull(
            guard.invalidate(SnapshotInvalidationReason.MANUAL_CLEAR, 0L, atSequenceOrFrame = 5L)
        )
        assertEquals(102L, clear.sequenceOrFrame)
    }

    @Test
    fun guard_terminalInvalidationIsImmutable() {
        val guard = SnapshotSessionGuard()
        accepted(guard.offer(snapshot(sequence = 10L)))
        val reset = requireNotNull(guard.onRomReset(2_000L))
        assertEquals(11L, reset.sequenceOrFrame)

        assertNull(guard.onBattleExit(3_000L))
        assertNull(guard.onProviderDisconnect(3_000L))
        assertNull(guard.invalidate(SnapshotInvalidationReason.MANUAL_CLEAR, 3_000L, atSequenceOrFrame = 1_000L))
        assertSame(reset, guard.currentSnapshot())
        val stored = requireNotNull(guard.currentSnapshot())
        assertEquals(SnapshotInvalidationReason.ROM_RESET, stored.invalidationReason)
        assertEquals(
            RejectionReason.SESSION_INVALIDATED,
            rejected(guard.offer(snapshot(sequence = 2_000L))).reason
        )
    }

    // ---- SnapshotSessionGuard: bounded tombstones ----

    @Test
    fun guard_boundedTombstones_evictEldestFirst() {
        val guard = SnapshotSessionGuard(maxTombstones = 3)
        for (id in listOf("s1", "s2", "s3")) guard.tombstoneSession(id)
        assertTrue(guard.isTombstoned("s1"))
        guard.tombstoneSession("s4")
        assertFalse(guard.isTombstoned("s1"))
        assertTrue(guard.isTombstoned("s2"))
        assertTrue(guard.isTombstoned("s3"))
        assertTrue(guard.isTombstoned("s4"))
        // Re-tombstoning refreshes recency: s2 survives the next eviction, s3 does not.
        guard.tombstoneSession("s2")
        guard.tombstoneSession("s5")
        assertFalse(guard.isTombstoned("s3"))
        assertTrue(guard.isTombstoned("s2"))
        assertTrue(guard.isTombstoned("s4"))
        assertTrue(guard.isTombstoned("s5"))
    }

    @Test
    fun guard_boundedTombstones_neverEvictActiveSessionTombstone() {
        val guard = SnapshotSessionGuard(initialSessionId = "active", maxTombstones = 2)
        assertNull(guard.onRomReset(0L))
        guard.tombstoneSession("x")
        guard.tombstoneSession("y")
        assertTrue(guard.isTombstoned("active"))
        assertFalse(guard.isTombstoned("x"))
        assertTrue(guard.isTombstoned("y"))
        assertEquals(
            RejectionReason.SESSION_INVALIDATED,
            rejected(guard.offer(snapshot(sessionId = "active", sequence = 1L))).reason
        )
    }

    // ---- SnapshotSessionGuard: concurrency ----

    @Test
    fun guard_concurrentOfferAndInvalidate_staysMonotonicAndTerminalTombstoneHolds() {
        val guard = SnapshotSessionGuard()
        val offerThreads = 4
        val perThread = 200
        val parties = offerThreads + 2 // offerers + invalidator + test thread
        val barrier = CyclicBarrier(parties)
        val errors = ConcurrentLinkedQueue<Throwable>()
        val acceptedSequences = ConcurrentLinkedQueue<Long>()
        val lateAccepted = ConcurrentLinkedQueue<Long>()
        val lateRejectionReasons = ConcurrentLinkedQueue<RejectionReason>()
        val lateInvalidations = ConcurrentLinkedQueue<VersionedBattleSnapshot>()
        fun await() {
            barrier.await(30L, TimeUnit.SECONDS)
        }

        val workers = ArrayList<Thread>()
        for (t in 0 until offerThreads) {
            workers.add(Thread {
                try {
                    await() // phase 1 start
                    for (k in 0 until perThread) {
                        val sequence = 1L + t + k.toLong() * offerThreads
                        val decision = guard.offer(snapshot(sequence = sequence))
                        if (decision is GuardDecision.Accepted) acceptedSequences.add(sequence)
                    }
                    await() // phase 1 end
                    await() // phase 2 start (after terminal reset)
                    for (k in 0 until perThread) {
                        val sequence = 1_000_000L + t + k.toLong() * offerThreads
                        when (val decision = guard.offer(snapshot(sequence = sequence))) {
                            is GuardDecision.Accepted -> lateAccepted.add(sequence)
                            is GuardDecision.Rejected -> lateRejectionReasons.add(decision.reason)
                        }
                    }
                } catch (e: Throwable) {
                    errors.add(e)
                }
            })
        }
        workers.add(Thread {
            try {
                await()
                for (k in 0 until perThread) {
                    val invalidated = guard.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, k.toLong())
                    if (invalidated != null) acceptedSequences.add(invalidated.sequenceOrFrame)
                }
                await()
                await()
                for (k in 0 until perThread) {
                    val late = guard.invalidate(
                        SnapshotInvalidationReason.MANUAL_CLEAR,
                        k.toLong(),
                        atSequenceOrFrame = 2_000_000L + k
                    )
                    if (late != null) lateInvalidations.add(late)
                }
            } catch (e: Throwable) {
                errors.add(e)
            }
        })
        workers.forEach { it.start() }

        await() // release phase 1
        await() // wait for phase 1 to finish
        val beforeReset = requireNotNull(guard.currentSnapshot())
        val reset = requireNotNull(guard.onRomReset(0L))
        await() // release phase 2
        for (worker in workers) {
            worker.join(TimeUnit.SECONDS.toMillis(30L))
            assertFalse("worker did not finish", worker.isAlive)
        }

        assertTrue("unexpected errors: $errors", errors.isEmpty())
        // Every accepted sequence is distinct, and the guard ended phase 1 at the maximum,
        // which is only possible if acceptance was strictly monotonic.
        val accepted = acceptedSequences.toList()
        assertTrue(accepted.isNotEmpty())
        assertEquals(accepted.size, accepted.toSet().size)
        assertEquals(accepted.maxOrNull(), beforeReset.sequenceOrFrame)
        assertEquals(beforeReset.sequenceOrFrame + 1L, reset.sequenceOrFrame)

        // After the terminal reset nothing is accepted and the tombstone is immutable.
        assertTrue("late frames accepted: $lateAccepted", lateAccepted.isEmpty())
        assertEquals(offerThreads * perThread, lateRejectionReasons.size)
        assertTrue(lateRejectionReasons.all { it == RejectionReason.SESSION_INVALIDATED })
        assertTrue("late invalidations: $lateInvalidations", lateInvalidations.isEmpty())
        assertSame(reset, guard.currentSnapshot())
        assertTrue(guard.isTombstoned("session-a"))
        assertNull(guard.currentValidSnapshot())
    }

    // ---- GameStateProvider driven through the guard ----

    private class FakeGameStateProvider(
        override val sourceKind: ObservationSourceKind,
        override val sessionId: String
    ) : GameStateProvider {
        private val guard = SnapshotSessionGuard()
        private val listeners = ArrayList<(VersionedBattleSnapshot) -> Unit>()
        private var closed = false

        fun publish(snapshot: VersionedBattleSnapshot): GuardDecision {
            val decision = guard.offer(snapshot)
            if (!closed && decision is GuardDecision.Accepted) {
                deliver(snapshot)
            }
            return decision
        }

        fun currentValidSnapshot(): VersionedBattleSnapshot? = guard.currentValidSnapshot()

        override fun latestSnapshot(): VersionedBattleSnapshot? = guard.currentSnapshot()

        override fun addListener(listener: (VersionedBattleSnapshot) -> Unit) {
            listeners.add(listener)
        }

        override fun removeListener(listener: (VersionedBattleSnapshot) -> Unit) {
            listeners.remove(listener)
        }

        override fun invalidate(
            reason: SnapshotInvalidationReason,
            timestampMs: Long,
            atSequenceOrFrame: Long?
        ) {
            if (closed) return
            val invalidated = guard.invalidate(reason, timestampMs, atSequenceOrFrame)
            if (invalidated != null) {
                deliver(invalidated)
            }
        }

        override fun close() {
            if (closed) return
            invalidate(SnapshotInvalidationReason.PROVIDER_DISCONNECT)
            closed = true
            listeners.clear()
        }

        private fun deliver(snapshot: VersionedBattleSnapshot) {
            for (listener in ArrayList(listeners)) {
                listener(snapshot)
            }
        }
    }

    @Test
    fun provider_exposesIdentityAndStartsWithoutSnapshot() {
        val provider: GameStateProvider =
            FakeGameStateProvider(ObservationSourceKind.RESTRICTED_EXTERNAL, "session-a")
        assertEquals(ObservationSourceKind.RESTRICTED_EXTERNAL, provider.sourceKind)
        assertEquals("session-a", provider.sessionId)
        assertNull(provider.latestSnapshot())
        // Invalidating before anything was observed is a no-op.
        provider.invalidate(SnapshotInvalidationReason.MANUAL_CLEAR)
        assertNull(provider.latestSnapshot())
    }

    @Test
    fun provider_deliversOnlyAcceptedSnapshotsToListeners() {
        val provider = FakeGameStateProvider(ObservationSourceKind.EMBEDDED_LIBRETRO, "session-a")
        val received = ArrayList<VersionedBattleSnapshot>()
        val listener: (VersionedBattleSnapshot) -> Unit = { received.add(it) }
        provider.addListener(listener)

        val first = snapshot(sequence = 1L)
        val second = snapshot(sequence = 2L)
        accepted(provider.publish(first))
        rejected(provider.publish(snapshot(sequence = 1L, timestampMs = 9_000L)))
        accepted(provider.publish(second))

        assertEquals(2, received.size)
        assertSame(first, received[0])
        assertSame(second, received[1])
        assertSame(second, provider.latestSnapshot())
    }

    @Test
    fun provider_invalidateNotifiesListenersWithClearedSnapshot() {
        val provider = FakeGameStateProvider(ObservationSourceKind.EMBEDDED_LIBRETRO, "session-a")
        val received = ArrayList<VersionedBattleSnapshot>()
        val listener: (VersionedBattleSnapshot) -> Unit = { received.add(it) }
        provider.addListener(listener)

        accepted(provider.publish(snapshot(sequence = 1L, timestampMs = 1_000L)))
        provider.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 2_000L)

        assertEquals(2, received.size)
        val invalidated = received[1]
        assertEquals(SnapshotInvalidationReason.BATTLE_EXIT, invalidated.invalidationReason)
        assertEquals(2L, invalidated.sequenceOrFrame)
        assertEquals(2_000L, invalidated.timestampMs)
        assertTrue(invalidated.playerCombatants.isEmpty())
        assertSame(invalidated, provider.latestSnapshot())
        assertNull(provider.currentValidSnapshot())

        // The default timestamp argument is usable and never regresses the clock.
        accepted(provider.publish(snapshot(sequence = 3L, timestampMs = 3_000L)))
        provider.invalidate(SnapshotInvalidationReason.TITLE_TRANSITION)
        assertEquals(4, received.size)
        assertEquals(3_000L, received[3].timestampMs)
        assertEquals(SnapshotInvalidationReason.TITLE_TRANSITION, received[3].invalidationReason)

        // An explicit fence is forwarded through the provider.
        provider.invalidate(SnapshotInvalidationReason.MANUAL_CLEAR, 3_000L, atSequenceOrFrame = 10L)
        assertEquals(5, received.size)
        assertEquals(10L, received[4].sequenceOrFrame)
        assertEquals(
            RejectionReason.NON_MONOTONIC_SEQUENCE,
            rejected(provider.publish(snapshot(sequence = 10L, timestampMs = 4_000L))).reason
        )
    }

    @Test
    fun provider_removeListenerStopsDeliveryForThatListenerOnly() {
        val provider = FakeGameStateProvider(ObservationSourceKind.EMBEDDED_LIBRETRO, "session-a")
        val kept = ArrayList<VersionedBattleSnapshot>()
        val removed = ArrayList<VersionedBattleSnapshot>()
        val keptListener: (VersionedBattleSnapshot) -> Unit = { kept.add(it) }
        val removedListener: (VersionedBattleSnapshot) -> Unit = { removed.add(it) }
        provider.addListener(keptListener)
        provider.addListener(removedListener)

        accepted(provider.publish(snapshot(sequence = 1L)))
        provider.removeListener(removedListener)
        accepted(provider.publish(snapshot(sequence = 2L)))
        provider.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 2_000L)

        assertEquals(3, kept.size)
        assertEquals(1, removed.size)
    }

    @Test
    fun provider_closeDisconnectsNotifiesOnceAndBlocksLateFrames() {
        val provider = FakeGameStateProvider(ObservationSourceKind.EMBEDDED_LIBRETRO, "session-a")
        val received = ArrayList<VersionedBattleSnapshot>()
        val listener: (VersionedBattleSnapshot) -> Unit = { received.add(it) }
        provider.addListener(listener)
        accepted(provider.publish(snapshot(sequence = 1L)))

        provider.close()

        assertEquals(2, received.size)
        assertEquals(SnapshotInvalidationReason.PROVIDER_DISCONNECT, received[1].invalidationReason)
        val latest = requireNotNull(provider.latestSnapshot())
        assertFalse(latest.isValid)
        assertEquals(SnapshotInvalidationReason.PROVIDER_DISCONNECT, latest.invalidationReason)
        assertNull(provider.currentValidSnapshot())

        // A late in-flight frame, a second close(), and a late invalidate() deliver nothing.
        val late = rejected(provider.publish(snapshot(sequence = 100L)))
        assertEquals(RejectionReason.SESSION_INVALIDATED, late.reason)
        provider.close()
        provider.invalidate(SnapshotInvalidationReason.ROM_RESET, 9_000L)
        assertEquals(2, received.size)
        assertSame(latest, provider.latestSnapshot())
    }
}
