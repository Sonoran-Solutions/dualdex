package com.dualdex.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldProvenanceTest {

    // ---- FieldProvenance enum ----

    @Test
    fun enum_hasExactlySixStatesInTrustOrder() {
        assertEquals(
            listOf(
                FieldProvenance.CONFIRMED,
                FieldProvenance.IMPORTED,
                FieldProvenance.INFERRED,
                FieldProvenance.STALE,
                FieldProvenance.CONFLICTED,
                FieldProvenance.UNKNOWN
            ),
            FieldProvenance.values().toList()
        )
    }

    @Test
    fun trustRank_isStrictlyDescendingFromConfirmedToUnknown() {
        assertEquals(5, FieldProvenance.CONFIRMED.trustRank)
        assertEquals(4, FieldProvenance.IMPORTED.trustRank)
        assertEquals(3, FieldProvenance.INFERRED.trustRank)
        assertEquals(2, FieldProvenance.STALE.trustRank)
        assertEquals(1, FieldProvenance.CONFLICTED.trustRank)
        assertEquals(0, FieldProvenance.UNKNOWN.trustRank)
        val ranks = FieldProvenance.values().map { it.trustRank }
        assertEquals(ranks.size, ranks.toSet().size)
        assertEquals(ranks.sortedDescending(), ranks)
    }

    @Test
    fun isAuthoritative_onlyConfirmed() {
        for (state in FieldProvenance.values()) {
            assertEquals(state.name, state == FieldProvenance.CONFIRMED, state.isAuthoritative)
        }
    }

    @Test
    fun isActionable_confirmedImportedInferred() {
        val actionable = setOf(
            FieldProvenance.CONFIRMED,
            FieldProvenance.IMPORTED,
            FieldProvenance.INFERRED
        )
        for (state in FieldProvenance.values()) {
            assertEquals(state.name, state in actionable, state.isActionable)
        }
    }

    @Test
    fun requiresCaution_inferredStaleConflictedUnknown_butNotImported() {
        assertFalse(FieldProvenance.CONFIRMED.requiresCaution)
        assertFalse(FieldProvenance.IMPORTED.requiresCaution)
        assertTrue(FieldProvenance.INFERRED.requiresCaution)
        assertTrue(FieldProvenance.STALE.requiresCaution)
        assertTrue(FieldProvenance.CONFLICTED.requiresCaution)
        assertTrue(FieldProvenance.UNKNOWN.requiresCaution)
    }

    @Test
    fun weakest_vararg_returnsLowestTrustRank() {
        assertEquals(
            FieldProvenance.INFERRED,
            FieldProvenance.weakest(
                FieldProvenance.CONFIRMED,
                FieldProvenance.INFERRED,
                FieldProvenance.IMPORTED
            )
        )
        assertEquals(
            FieldProvenance.CONFLICTED,
            FieldProvenance.weakest(FieldProvenance.STALE, FieldProvenance.CONFLICTED)
        )
        assertEquals(
            FieldProvenance.UNKNOWN,
            FieldProvenance.weakest(FieldProvenance.CONFIRMED, FieldProvenance.UNKNOWN)
        )
        assertEquals(FieldProvenance.CONFIRMED, FieldProvenance.weakest(FieldProvenance.CONFIRMED))
    }

    @Test
    fun weakest_iterable_returnsLowestTrustRank() {
        assertEquals(
            FieldProvenance.STALE,
            FieldProvenance.weakest(
                listOf(FieldProvenance.IMPORTED, FieldProvenance.STALE, FieldProvenance.CONFIRMED)
            )
        )
        assertEquals(
            FieldProvenance.IMPORTED,
            FieldProvenance.weakest(setOf(FieldProvenance.IMPORTED, FieldProvenance.CONFIRMED))
        )
    }

    @Test
    fun weakest_empty_isUnknown() {
        assertEquals(FieldProvenance.UNKNOWN, FieldProvenance.weakest())
        assertEquals(FieldProvenance.UNKNOWN, FieldProvenance.weakest(emptyList()))
    }

    // ---- ProvenancedValue invariants & factories ----

    @Test
    fun invariant_unknownRejectsValue() {
        assertThrows(IllegalArgumentException::class.java) {
            ProvenancedValue("Pikachu", FieldProvenance.UNKNOWN)
        }
    }

    @Test
    fun invariant_unknownRejectsConflictingValue() {
        assertThrows(IllegalArgumentException::class.java) {
            ProvenancedValue(null, FieldProvenance.UNKNOWN, conflictingValue = "Raichu")
        }
    }

    @Test
    fun invariant_nonUnknownRejectsNullValue() {
        for (state in FieldProvenance.values()) {
            if (state == FieldProvenance.UNKNOWN) continue
            assertThrows(state.name, IllegalArgumentException::class.java) {
                ProvenancedValue<String>(null, state, conflictingValue = "x")
            }
            assertThrows(state.name, IllegalArgumentException::class.java) {
                ProvenancedValue<String>(null, state)
            }
        }
    }

    @Test
    fun invariant_conflictedRequiresConflictingValue() {
        assertThrows(IllegalArgumentException::class.java) {
            ProvenancedValue("Pikachu", FieldProvenance.CONFLICTED)
        }
    }

    @Test
    fun invariant_onlyConflictedMayCarryConflictingValue() {
        assertThrows(IllegalArgumentException::class.java) {
            ProvenancedValue("Pikachu", FieldProvenance.CONFIRMED, conflictingValue = "Raichu")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProvenancedValue("Pikachu", FieldProvenance.STALE, conflictingValue = "Raichu")
        }
    }

    @Test
    fun invariant_conflictedRequiresActionableConflictOrigin() {
        assertThrows(IllegalArgumentException::class.java) {
            ProvenancedValue("a", FieldProvenance.CONFLICTED, conflictingValue = "b")
        }
        for (bad in listOf(FieldProvenance.STALE, FieldProvenance.CONFLICTED, FieldProvenance.UNKNOWN)) {
            assertThrows(bad.name, IllegalArgumentException::class.java) {
                ProvenancedValue("a", FieldProvenance.CONFLICTED, conflictingValue = "b", conflictOrigin = bad)
            }
            assertThrows(bad.name, IllegalArgumentException::class.java) {
                ProvenancedValue.conflicted("a", "b", conflictOrigin = bad)
            }
        }
        for (origin in listOf(FieldProvenance.CONFIRMED, FieldProvenance.IMPORTED, FieldProvenance.INFERRED)) {
            val ok = ProvenancedValue("a", FieldProvenance.CONFLICTED, conflictingValue = "b", conflictOrigin = origin)
            assertEquals(origin, ok.conflictOrigin)
        }
    }

    @Test
    fun invariant_nonConflictedRejectsConflictOrigin() {
        for (state in FieldProvenance.values()) {
            if (state == FieldProvenance.CONFLICTED) continue
            val value = if (state == FieldProvenance.UNKNOWN) null else "a"
            assertThrows(state.name, IllegalArgumentException::class.java) {
                ProvenancedValue(value, state, conflictOrigin = FieldProvenance.CONFIRMED)
            }
        }
    }

    @Test
    fun invariant_rejectsNegativeTimestamp() {
        assertThrows(IllegalArgumentException::class.java) {
            ProvenancedValue.confirmed("Pikachu", observedAtMs = -1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProvenancedValue<String>(null, FieldProvenance.UNKNOWN, observedAtMs = -1L)
        }
        val atZero = ProvenancedValue.confirmed("Pikachu", observedAtMs = 0L)
        assertEquals(0L, atZero.observedAtMs)
    }

    @Test
    fun factories_setProvenanceAndFields() {
        val confirmed = ProvenancedValue.confirmed(50, 10L, "ram")
        assertEquals(50, confirmed.value)
        assertEquals(FieldProvenance.CONFIRMED, confirmed.provenance)
        assertEquals(10L, confirmed.observedAtMs)
        assertEquals("ram", confirmed.sourceDetail)
        assertNull(confirmed.conflictingValue)

        assertEquals(FieldProvenance.IMPORTED, ProvenancedValue.imported(50).provenance)
        assertEquals(FieldProvenance.INFERRED, ProvenancedValue.inferred(50).provenance)
        assertEquals(FieldProvenance.STALE, ProvenancedValue.stale(50).provenance)
        assertNull(ProvenancedValue.imported(50).observedAtMs)
        assertNull(ProvenancedValue.imported(50).sourceDetail)

        val conflicted = ProvenancedValue.conflicted("Leftovers", "Sitrus Berry", 7L, "two readers")
        assertEquals(FieldProvenance.CONFLICTED, conflicted.provenance)
        assertEquals("Leftovers", conflicted.value)
        assertEquals("Sitrus Berry", conflicted.conflictingValue)
        assertEquals(7L, conflicted.observedAtMs)
        assertEquals("two readers", conflicted.sourceDetail)
        assertEquals(FieldProvenance.INFERRED, conflicted.conflictOrigin)
        assertEquals(
            FieldProvenance.CONFIRMED,
            ProvenancedValue.conflicted("a", "b", conflictOrigin = FieldProvenance.CONFIRMED).conflictOrigin
        )
        assertNull(confirmed.conflictOrigin)

        val unknown = ProvenancedValue.unknown<String>("hidden")
        assertEquals(FieldProvenance.UNKNOWN, unknown.provenance)
        assertNull(unknown.value)
        assertNull(unknown.conflictingValue)
        assertNull(unknown.observedAtMs)
        assertEquals("hidden", unknown.sourceDetail)
    }

    // ---- Staleness ----

    @Test
    fun isStaleAt_ageBelowMax_isFresh() {
        assertFalse(ProvenancedValue.confirmed(1, observedAtMs = 1_000L).isStaleAt(1_499L, 500L))
    }

    @Test
    fun isStaleAt_ageEqualToMax_isFresh() {
        assertFalse(ProvenancedValue.confirmed(1, observedAtMs = 1_000L).isStaleAt(1_500L, 500L))
    }

    @Test
    fun isStaleAt_ageAboveMax_isStale() {
        assertTrue(ProvenancedValue.confirmed(1, observedAtMs = 1_000L).isStaleAt(1_501L, 500L))
        assertTrue(ProvenancedValue.imported(1, observedAtMs = 1_000L).isStaleAt(1_501L, 500L))
        assertTrue(ProvenancedValue.inferred(1, observedAtMs = 1_000L).isStaleAt(1_501L, 500L))
    }

    @Test
    fun isStaleAt_maxAgeZero_staleOnlyOnceTimeAdvances() {
        val value = ProvenancedValue.confirmed(1, observedAtMs = 1_000L)
        assertFalse(value.isStaleAt(1_000L, 0L))
        assertTrue(value.isStaleAt(1_001L, 0L))
    }

    @Test
    fun isStaleAt_nowBeforeObservation_isFresh() {
        assertFalse(ProvenancedValue.confirmed(1, observedAtMs = 1_000L).isStaleAt(900L, 0L))
    }

    @Test
    fun isStaleAt_rejectsNegativeNow() {
        for (value in listOf(
            ProvenancedValue.confirmed(1, observedAtMs = 1_000L),
            ProvenancedValue.confirmed(1),
            ProvenancedValue.stale(1),
            ProvenancedValue.unknown<Int>()
        )) {
            assertThrows(IllegalArgumentException::class.java) { value.isStaleAt(-1L, 0L) }
            assertThrows(IllegalArgumentException::class.java) { value.isStaleAt(Long.MIN_VALUE, 0L) }
            assertThrows(IllegalArgumentException::class.java) { value.evaluateStaleness(-1L, 0L) }
        }
    }

    @Test
    fun isStaleAt_nowBeforeObservation_neverUnderflows() {
        val late = ProvenancedValue.confirmed(1, observedAtMs = Long.MAX_VALUE)
        assertFalse(late.isStaleAt(0L, 0L))
        assertFalse(late.isStaleAt(Long.MAX_VALUE - 1L, 0L))
        assertFalse(late.isStaleAt(Long.MAX_VALUE, 0L))
        val early = ProvenancedValue.confirmed(1, observedAtMs = 0L)
        assertTrue(early.isStaleAt(Long.MAX_VALUE, 0L))
        assertFalse(early.isStaleAt(Long.MAX_VALUE, Long.MAX_VALUE))
        assertTrue(early.isStaleAt(Long.MAX_VALUE, Long.MAX_VALUE - 1L))
    }

    @Test
    fun isStaleAt_withoutTimestamp_neverAgesOut() {
        assertFalse(ProvenancedValue.confirmed(1).isStaleAt(Long.MAX_VALUE, 0L))
    }

    @Test
    fun isStaleAt_alreadyStale_isAlwaysStale() {
        assertTrue(ProvenancedValue.stale(1).isStaleAt(0L, 1_000L))
        assertTrue(ProvenancedValue.stale(1, observedAtMs = 100L).isStaleAt(100L, 1_000L))
    }

    @Test
    fun isStaleAt_unknownAndConflicted_areNotStale() {
        assertFalse(ProvenancedValue.unknown<Int>().isStaleAt(10_000L, 0L))
        assertFalse(ProvenancedValue.conflicted(1, 2, observedAtMs = 0L).isStaleAt(10_000L, 0L))
    }

    @Test
    fun isStaleAt_rejectsNegativeMaxAge() {
        assertThrows(IllegalArgumentException::class.java) {
            ProvenancedValue.confirmed(1, observedAtMs = 0L).isStaleAt(10L, -1L)
        }
    }

    @Test
    fun evaluateStaleness_transitionsExpiredActionableValuesToStale() {
        for (fresh in listOf(
            ProvenancedValue.confirmed("Rain", 1_000L, "ram"),
            ProvenancedValue.imported("Rain", 1_000L, "ram"),
            ProvenancedValue.inferred("Rain", 1_000L, "ram")
        )) {
            val aged = fresh.evaluateStaleness(2_000L, 999L)
            assertEquals(FieldProvenance.STALE, aged.provenance)
            assertEquals("Rain", aged.value)
            assertEquals(1_000L, aged.observedAtMs)
            assertEquals("ram", aged.sourceDetail)
        }
    }

    @Test
    fun evaluateStaleness_leavesFreshAndBoundaryValuesUntouched() {
        val value = ProvenancedValue.confirmed("Rain", 1_000L)
        assertSame(value, value.evaluateStaleness(1_200L, 500L))
        assertSame(value, value.evaluateStaleness(1_500L, 500L))
        val untimed = ProvenancedValue.confirmed("Rain")
        assertSame(untimed, untimed.evaluateStaleness(Long.MAX_VALUE, 0L))
    }

    @Test
    fun evaluateStaleness_preservesUnknownConflictedAndStale() {
        val unknown = ProvenancedValue.unknown<String>()
        val conflicted = ProvenancedValue.conflicted("Rain", "Sun", 0L)
        val stale = ProvenancedValue.stale("Rain", 0L)
        assertSame(unknown, unknown.evaluateStaleness(99_999L, 0L))
        assertSame(conflicted, conflicted.evaluateStaleness(99_999L, 0L))
        assertSame(stale, stale.evaluateStaleness(99_999L, 0L))
    }

    @Test
    fun markStale_transitionsActionable_andPreservesUnknownConflictedStale() {
        val marked = ProvenancedValue.confirmed("Rain", 5L, "ram").markStale()
        assertEquals(ProvenancedValue.stale("Rain", 5L, "ram"), marked)
        assertEquals(FieldProvenance.STALE, ProvenancedValue.imported(1).markStale().provenance)
        assertEquals(FieldProvenance.STALE, ProvenancedValue.inferred(1).markStale().provenance)

        val unknown = ProvenancedValue.unknown<String>()
        val conflicted = ProvenancedValue.conflicted("Rain", "Sun")
        val stale = ProvenancedValue.stale("Rain")
        assertSame(unknown, unknown.markStale())
        assertSame(conflicted, conflicted.markStale())
        assertSame(stale, stale.markStale())
    }

    // ---- mergeWith ----

    @Test
    fun merge_unknownIsAbsorbedFromEitherSide() {
        val unknown = ProvenancedValue.unknown<String>()
        for (known in listOf(
            ProvenancedValue.confirmed("Pikachu"),
            ProvenancedValue.imported("Pikachu"),
            ProvenancedValue.inferred("Pikachu"),
            ProvenancedValue.stale("Pikachu"),
            ProvenancedValue.conflicted("Pikachu", "Raichu")
        )) {
            assertSame(known, unknown.mergeWith(known))
            assertSame(known, known.mergeWith(unknown))
        }
        assertSame(unknown, unknown.mergeWith(unknown))
    }

    @Test
    fun merge_confirmedBeatsEveryLowerState() {
        val confirmed = ProvenancedValue.confirmed("Pikachu", 5L)
        for (lower in listOf(
            ProvenancedValue.imported("Raichu", 99L),
            ProvenancedValue.inferred("Raichu", 99L),
            ProvenancedValue.stale("Raichu", 99L),
            ProvenancedValue.conflicted("Raichu", "Pichu", 99L)
        )) {
            assertSame(confirmed, lower.mergeWith(confirmed))
            assertSame(confirmed, confirmed.mergeWith(lower))
        }
    }

    @Test
    fun merge_higherTrustIncomingClearsStaleAndConflictedState() {
        val inferred = ProvenancedValue.inferred("Pikachu", 10L)
        assertSame(inferred, ProvenancedValue.stale("Raichu", 99L).mergeWith(inferred))

        // A conflict is cleared only by an observation ranked above its origin.
        val imported = ProvenancedValue.imported("Pikachu", 10L)
        val overConflicted = ProvenancedValue.conflicted("Raichu", "Pichu", 99L).mergeWith(imported)
        assertSame(imported, overConflicted)
        assertNull(overConflicted.conflictingValue)
        assertNull(overConflicted.conflictOrigin)
    }

    @Test
    fun merge_fullRankMatrix_nonConflictStates_higherRankAlwaysWins() {
        val samples = mapOf(
            FieldProvenance.CONFIRMED to ProvenancedValue.confirmed("a"),
            FieldProvenance.IMPORTED to ProvenancedValue.imported("b"),
            FieldProvenance.INFERRED to ProvenancedValue.inferred("c"),
            FieldProvenance.STALE to ProvenancedValue.stale("d")
        )
        for ((currentState, current) in samples) {
            for ((incomingState, incoming) in samples) {
                if (currentState == incomingState) continue
                val expected =
                    if (incomingState.trustRank > currentState.trustRank) incoming else current
                assertSame("$currentState <- $incomingState", expected, current.mergeWith(incoming))
            }
        }
    }

    @Test
    fun merge_conflictMatrix_onlyStrictlyHigherTrustThanOriginDisplacesConflict() {
        val actionable = listOf(FieldProvenance.CONFIRMED, FieldProvenance.IMPORTED, FieldProvenance.INFERRED)
        for (origin in actionable) {
            val conflict = ProvenancedValue.conflicted("e", "f", conflictOrigin = origin)
            for (state in actionable) {
                val single = ProvenancedValue("z", state)
                val label = "CONFLICTED($origin) vs $state"
                // conflict <- single: cleared only when single outranks the origin.
                val forward = conflict.mergeWith(single)
                if (state.trustRank > origin.trustRank) {
                    assertSame(label, single, forward)
                } else {
                    assertSame(label, conflict, forward)
                }
                // single <- conflict: single survives only when it outranks the origin.
                val backward = single.mergeWith(conflict)
                if (state.trustRank > origin.trustRank) {
                    assertSame(label, single, backward)
                } else {
                    assertSame(label, conflict, backward)
                }
            }
            val stale = ProvenancedValue.stale("z", 1_000L)
            assertSame("CONFLICTED($origin) <- STALE", conflict, conflict.mergeWith(stale))
            assertSame("STALE <- CONFLICTED($origin)", conflict, stale.mergeWith(conflict))
        }
    }

    @Test
    fun merge_staleNeverOverwritesConflictInEitherDirection() {
        val conflict = ProvenancedValue.conflicted("Leftovers", "Sitrus Berry", 500L)
        val stale = ProvenancedValue.stale("Oran Berry", 10_000L)
        assertSame(conflict, conflict.mergeWith(stale))
        assertSame(conflict, stale.mergeWith(conflict))
        assertEquals(FieldProvenance.CONFLICTED, conflict.mergeWith(stale).provenance)
        assertEquals(FieldProvenance.CONFLICTED, stale.mergeWith(conflict).provenance)
    }

    @Test
    fun merge_lowerTrustInferredDoesNotClearHigherTrustConflict() {
        for (origin in listOf(FieldProvenance.CONFIRMED, FieldProvenance.IMPORTED)) {
            val conflict = ProvenancedValue("A", origin, 1L).mergeWith(ProvenancedValue("B", origin, 2L))
            assertEquals(FieldProvenance.CONFLICTED, conflict.provenance)
            assertEquals(origin, conflict.conflictOrigin)
            val merged = conflict.mergeWith(ProvenancedValue.inferred("C", 3L))
            assertSame(origin.name, conflict, merged)
            assertEquals(FieldProvenance.CONFLICTED, merged.provenance)
            assertEquals("A", merged.value)
            assertEquals("B", merged.conflictingValue)
        }
        // Order independence for the reviewer's example.
        val viaInferredFirst = ProvenancedValue.confirmed("A")
            .mergeWith(ProvenancedValue.inferred("C"))
            .mergeWith(ProvenancedValue.confirmed("B"))
        val viaInferredLast = ProvenancedValue.confirmed("A")
            .mergeWith(ProvenancedValue.confirmed("B"))
            .mergeWith(ProvenancedValue.inferred("C"))
        assertEquals(viaInferredFirst, viaInferredLast)
        assertEquals(FieldProvenance.CONFLICTED, viaInferredLast.provenance)
    }

    @Test
    fun merge_threeWayEqualTrustDisagreement_staysConflicted_advancingTimestamp() {
        val conflict = ProvenancedValue.confirmed("A", 100L).mergeWith(ProvenancedValue.confirmed("B", 200L))
        val third = conflict.mergeWith(ProvenancedValue.confirmed("C", 300L))
        assertEquals(
            ProvenancedValue.conflicted("A", "B", 300L, conflictOrigin = FieldProvenance.CONFIRMED),
            third
        )
        assertFalse(third.provenance.isAuthoritative)
        assertTrue(third.provenance.requiresCaution)
        // An older or untimed third reading leaves the conflict untouched.
        assertSame(third, third.mergeWith(ProvenancedValue.confirmed("D", 50L)))
        assertSame(third, third.mergeWith(ProvenancedValue.confirmed("D")))
        // Re-reading one of the candidates does not resolve it either.
        assertEquals(FieldProvenance.CONFLICTED, third.mergeWith(ProvenancedValue.confirmed("A", 400L)).provenance)
    }

    @Test
    fun merge_higherTrustConfirmedClearsImportedOrInferredConflict() {
        for (origin in listOf(FieldProvenance.IMPORTED, FieldProvenance.INFERRED)) {
            val conflict = ProvenancedValue.conflicted("Leftovers", "Sitrus Berry", 5L, conflictOrigin = origin)
            val confirmed = ProvenancedValue.confirmed("X", 1L)
            assertSame(origin.name, confirmed, conflict.mergeWith(confirmed))
            assertSame(origin.name, confirmed, confirmed.mergeWith(conflict))
        }
        // An IMPORTED reading clears an INFERRED conflict, but not an IMPORTED one.
        val imported = ProvenancedValue.imported("X")
        assertSame(imported, ProvenancedValue.conflicted("a", "b").mergeWith(imported))
        val importedConflict = ProvenancedValue.conflicted("a", "b", conflictOrigin = FieldProvenance.IMPORTED)
        assertSame(importedConflict, importedConflict.mergeWith(imported))
    }

    @Test
    fun merge_bothConflicted_higherOriginWins() {
        val inferredConflict = ProvenancedValue.conflicted("a", "b", 900L)
        val confirmedConflict = ProvenancedValue.conflicted("c", "d", 1L, conflictOrigin = FieldProvenance.CONFIRMED)
        assertSame(confirmedConflict, inferredConflict.mergeWith(confirmedConflict))
        assertSame(confirmedConflict, confirmedConflict.mergeWith(inferredConflict))
    }

    @Test
    fun merge_lowerTrustIncomingIsIgnored() {
        val imported = ProvenancedValue.imported("Pikachu", 1L)
        assertSame(imported, imported.mergeWith(ProvenancedValue.inferred("Raichu", 500L)))
        assertSame(imported, imported.mergeWith(ProvenancedValue.stale("Raichu", 500L)))
        assertSame(imported, imported.mergeWith(ProvenancedValue.conflicted("Raichu", "Pichu", 500L)))
    }

    @Test
    fun merge_equalTrustSameValue_advancesTimestampOnly() {
        val current = ProvenancedValue.confirmed("Pikachu", 100L, "first")
        val merged = current.mergeWith(ProvenancedValue.confirmed("Pikachu", 250L, "second"))
        assertEquals(FieldProvenance.CONFIRMED, merged.provenance)
        assertEquals("Pikachu", merged.value)
        assertEquals(250L, merged.observedAtMs)
        assertEquals("first", merged.sourceDetail)
        assertNull(merged.conflictingValue)
    }

    @Test
    fun merge_equalTrustSameValue_olderOrUntimedIncomingKeepsThis() {
        val current = ProvenancedValue.inferred("Pikachu", 100L)
        assertSame(current, current.mergeWith(ProvenancedValue.inferred("Pikachu", 100L)))
        assertSame(current, current.mergeWith(ProvenancedValue.inferred("Pikachu", 50L)))
        assertSame(current, current.mergeWith(ProvenancedValue.inferred("Pikachu")))
    }

    @Test
    fun merge_equalTrustSameValue_untimedThisAdoptsIncomingTimestamp() {
        val merged = ProvenancedValue.imported("Pikachu")
            .mergeWith(ProvenancedValue.imported("Pikachu", 42L))
        assertEquals(ProvenancedValue.imported("Pikachu", 42L), merged)
    }

    @Test
    fun merge_equalTrustDifferentValue_becomesConflictedPreservingBothCandidates() {
        for (state in listOf(
            FieldProvenance.CONFIRMED,
            FieldProvenance.IMPORTED,
            FieldProvenance.INFERRED
        )) {
            val current = ProvenancedValue("Leftovers", state, 100L, "reader A")
            val incoming = ProvenancedValue("Sitrus Berry", state, 300L, "reader B")
            val merged = current.mergeWith(incoming)
            assertEquals(state.name, FieldProvenance.CONFLICTED, merged.provenance)
            assertEquals("Leftovers", merged.value)
            assertEquals("Sitrus Berry", merged.conflictingValue)
            assertEquals(300L, merged.observedAtMs)
            assertEquals("reader A", merged.sourceDetail)
            assertEquals(state, merged.conflictOrigin)
        }
    }

    @Test
    fun merge_equalTrustDifferentValue_usesLatestTimestampEvenWhenIncomingIsOlder() {
        val merged = ProvenancedValue.confirmed("Leftovers", 300L)
            .mergeWith(ProvenancedValue.confirmed("Sitrus Berry", 100L))
        assertEquals(
            ProvenancedValue.conflicted("Leftovers", "Sitrus Berry", 300L, conflictOrigin = FieldProvenance.CONFIRMED),
            merged
        )

        val untimed = ProvenancedValue.confirmed("Leftovers")
            .mergeWith(ProvenancedValue.confirmed("Sitrus Berry"))
        assertEquals(
            ProvenancedValue.conflicted("Leftovers", "Sitrus Berry", conflictOrigin = FieldProvenance.CONFIRMED),
            untimed
        )
    }

    @Test
    fun merge_conflictThenConfirmed_resolvesToConfirmed() {
        val conflicted = ProvenancedValue.imported("Leftovers", 1L)
            .mergeWith(ProvenancedValue.imported("Sitrus Berry", 2L))
        assertEquals(FieldProvenance.CONFLICTED, conflicted.provenance)
        assertEquals(FieldProvenance.IMPORTED, conflicted.conflictOrigin)
        val confirmed = ProvenancedValue.confirmed("Sitrus Berry", 3L)
        assertSame(confirmed, conflicted.mergeWith(confirmed))
    }

    @Test
    fun merge_bothStaleDisagreeing_strictlyNewerWins_neverEscalatesToConflicted() {
        val older = ProvenancedValue.stale("Rain", 100L)
        val newer = ProvenancedValue.stale("Sun", 200L)
        val untimed = ProvenancedValue.stale("Hail")
        assertSame(newer, older.mergeWith(newer))
        assertSame(newer, newer.mergeWith(older))
        // Tie and untimed incoming keep the current value.
        assertSame(older, older.mergeWith(ProvenancedValue.stale("Sun", 100L)))
        assertSame(older, older.mergeWith(untimed))
        // A timed incoming beats an untimed current value.
        assertSame(older, untimed.mergeWith(older))
        // Neither timed: current value is kept.
        assertSame(untimed, untimed.mergeWith(ProvenancedValue.stale("Sun")))
    }

    @Test
    fun merge_bothStaleSameValue_advancesTimestamp() {
        val merged = ProvenancedValue.stale("Rain", 100L).mergeWith(ProvenancedValue.stale("Rain", 200L))
        assertEquals(ProvenancedValue.stale("Rain", 200L), merged)
    }

    @Test
    fun merge_bothConflicted_sameCandidatesAdvanceTimestamp_differentCandidatesNewerWins() {
        val current = ProvenancedValue.conflicted("Rain", "Sun", 100L)
        assertEquals(
            ProvenancedValue.conflicted("Rain", "Sun", 200L),
            current.mergeWith(ProvenancedValue.conflicted("Rain", "Sun", 200L))
        )
        val newerOther = ProvenancedValue.conflicted("Rain", "Hail", 200L)
        val olderOther = ProvenancedValue.conflicted("Rain", "Hail", 50L)
        assertSame(newerOther, current.mergeWith(newerOther))
        assertSame(current, current.mergeWith(olderOther))
    }

    // ---- resolveConflict ----

    @Test
    fun resolveConflict_defaultsToConfirmedAndKeepsTimestampAndDetail() {
        val conflicted = ProvenancedValue.conflicted("Leftovers", "Sitrus Berry", 7L, "two readers")
        val resolved = conflicted.resolveConflict("Sitrus Berry")
        assertEquals(ProvenancedValue.confirmed("Sitrus Berry", 7L, "two readers"), resolved)
        assertNull(resolved.conflictingValue)
    }

    @Test
    fun resolveConflict_acceptsExplicitProvenanceTimestampAndDetail() {
        val conflicted = ProvenancedValue.conflicted("Leftovers", "Sitrus Berry", 7L, "two readers")
        val resolved = conflicted.resolveConflict(
            chosenValue = "Lum Berry",
            provenance = FieldProvenance.IMPORTED,
            observedAtMs = 99L,
            sourceDetail = "user pick"
        )
        assertEquals(ProvenancedValue.imported("Lum Berry", 99L, "user pick"), resolved)
        assertEquals(
            FieldProvenance.INFERRED,
            conflicted.resolveConflict("Leftovers", FieldProvenance.INFERRED).provenance
        )
    }

    @Test
    fun resolveConflict_rejectsNonActionableProvenance() {
        val conflicted = ProvenancedValue.conflicted("Leftovers", "Sitrus Berry")
        for (state in listOf(
            FieldProvenance.STALE,
            FieldProvenance.CONFLICTED,
            FieldProvenance.UNKNOWN
        )) {
            assertThrows(state.name, IllegalArgumentException::class.java) {
                conflicted.resolveConflict("Leftovers", state)
            }
        }
    }

    // ---- map ----

    @Test
    fun map_preservesProvenanceTimestampAndDetail() {
        val mapped = ProvenancedValue.inferred("Pikachu", 12L, "guess").map { it.length }
        assertEquals(ProvenancedValue.inferred(7, 12L, "guess"), mapped)
    }

    @Test
    fun map_transformsConflictingValueToo() {
        val mapped = ProvenancedValue.conflicted(
            "Pikachu",
            "Mew",
            12L,
            "two readers",
            conflictOrigin = FieldProvenance.IMPORTED
        ).map { it.length }
        assertEquals(FieldProvenance.CONFLICTED, mapped.provenance)
        assertEquals(FieldProvenance.IMPORTED, mapped.conflictOrigin)
        assertEquals(7, mapped.value)
        assertEquals(3, mapped.conflictingValue)
        assertEquals(12L, mapped.observedAtMs)
        assertEquals("two readers", mapped.sourceDetail)
    }

    @Test
    fun map_conflictedSurvivesTransformThatCollapsesCandidates() {
        val mapped = ProvenancedValue.conflicted("Pikachu", "Raichu!").map { it.length }
        assertEquals(FieldProvenance.CONFLICTED, mapped.provenance)
        assertEquals(7, mapped.value)
        assertEquals(7, mapped.conflictingValue)
    }

    @Test
    fun map_unknownStaysUnknownWithoutInvokingTransform() {
        var calls = 0
        val mapped = ProvenancedValue.unknown<String>("hidden").map {
            calls++
            it.length
        }
        assertEquals(ProvenancedValue.unknown<Int>("hidden"), mapped)
        assertEquals(0, calls)
    }
}
