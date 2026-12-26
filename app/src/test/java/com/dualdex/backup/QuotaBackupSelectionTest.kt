package com.dualdex.backup

import com.dualdex.backup.QuotaBackupSelection.BackupRoute
import com.dualdex.backup.QuotaBackupSelection.Candidate
import com.dualdex.backup.QuotaBackupSelection.Category
import com.dualdex.backup.QuotaBackupSelection.RestoreRoute
import com.dualdex.backup.QuotaBackupSelection.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuotaBackupSelectionTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)

    private fun canonical(id: String, size: Long = 100) = listOf(
        Candidate("saves_v2/$id/battery.sav", size, 1),
        Candidate("saves_v2/$id/metadata.json", 10, 1)
    )

    private fun state(id: String, name: String, size: Long, modified: Long) =
        Candidate("saves_v2/$id/$name.state", size, modified)

    private fun select(records: List<Candidate>, budget: Long = 1_000, inventoryComplete: Boolean = true) =
        QuotaBackupSelection.select(records, inventoryComplete, budget)

    @Test fun oneRomSmallCanonicalSaveIsCovered() {
        val result = select(canonical(a))
        assertEquals(Verdict.SUCCESS, result.verdict)
        assertEquals(setOf(a), result.coveredRomIdentities)
        assertEquals(110, result.selectedBytes)
    }

    @Test fun multipleRomsRemainHashIsolated() {
        val result = select(canonical(a) + canonical(b))
        assertEquals(setOf(a, b), result.coveredRomIdentities)
        assertEquals(220, result.selectedBytes)
    }

    @Test fun largestDsBatteryFitsOnlyWithinBudget() {
        val size = 8L * 1024 * 1024
        val saves = canonical(a, size)
        assertEquals(Verdict.SUCCESS, select(saves, budget = size + 10).verdict)
        assertEquals(Verdict.REFUSAL, select(saves, budget = size + 9).verdict)
    }

    @Test fun incompleteInventoryIsRefused() {
        val result = select(canonical(a), inventoryComplete = false)
        assertEquals(Verdict.REFUSAL, result.verdict)
        assertTrue(result.selected.isEmpty())
        assertEquals(setOf(a), result.unprotectedRomIdentities)
    }

    @Test fun pathGrammarAdmitsOnlySnapshotFiles() {
        assertEquals(Category.CANONICAL_BATTERY, QuotaBackupSelection.classify("saves_v2/$a/battery.sav")?.category)
        assertEquals(Category.SAVE_METADATA, QuotaBackupSelection.classify("saves_v2/$a/metadata.json")?.category)
        assertEquals(Category.STATE, QuotaBackupSelection.classify("saves_v2/$a/slot_10.state")?.category)
        assertEquals(Category.NUZLOCKE, QuotaBackupSelection.classify("nuzlocke/$a.json")?.category)
        assertEquals(Category.LEGACY_ASSIGNMENTS,
            QuotaBackupSelection.classify("sharedpref/dualdex_legacy_catalog.xml")?.category)
        listOf(
            "saves_v2/$a/battery.sav.bak", "saves_v2/$a/battery.sav.tmp", "saves_v2/$a/slot_1.png",
            "saves_v2/$a/slot_11.state", "saves_v2/$a/undo_load.state", "saves_v2/$a/battery.pre-import-20260101-000000.sav",
            "saves_v2/${a.uppercase()}/battery.sav", "saves_v2/$a/../$b/battery.sav", "saves_v2/$a/x/battery.sav",
            "saves_v2\\$a\\battery.sav", "/saves_v2/$a/battery.sav", "saves_v2/$a/battery.sav\u0000", "saves_v2/$a/battery.sav\n",
            "saves/Emerald.sav", "saves_fallback/x/battery.sav", "rom_cache/$a.gba", "nuzlocke/$a.json.tmp",
            "sharedpref/dualdex_retroachievements_account.xml", "sharedpref/dualdex_library.xml",
            "sharedpref/dualdex_settings.xml", "save_staging/x.tmp", "../evil", ""
        ).forEach { assertNull(it, QuotaBackupSelection.classify(it)) }
    }

    @Test fun batteryWithoutMetadataIsStillProtected() {
        val result = select(listOf(canonical(a).first()))
        assertEquals(Verdict.SUCCESS, result.verdict)
        assertEquals(setOf(a), result.coveredRomIdentities)
    }

    @Test fun invalidRecordsAreReportedWithoutBlockingOtherRoms() {
        val oversized = Candidate("saves_v2/$b/battery.sav", Category.CANONICAL_BATTERY.maxEntryBytes + 1L, 1)
        val badMetadata = canonical(a).last().copy(integrityValid = false)
        val result = select(listOf(canonical(a).first(), badMetadata, oversized))
        assertEquals(Verdict.PARTIAL, result.verdict)
        assertEquals(setOf(a), result.coveredRomIdentities)
        assertEquals(setOf(b), result.unprotectedRomIdentities)
        assertEquals("invalid file size", result.excluded[oversized])
        assertEquals("integrity check failed", result.excluded[badMetadata])
    }

    @Test fun duplicateRecordsAreExcluded() {
        val result = select(canonical(a) + canonical(a).first() + canonical(b))
        assertEquals(setOf(b), result.coveredRomIdentities)
        assertEquals(setOf(a), result.unprotectedRomIdentities)
    }

    @Test fun essentialDataOverBudgetRefusesEntireCollection() {
        val records = canonical(a) + canonical(b)
        assertEquals(Verdict.SUCCESS, select(records, budget = 220).verdict)
        val result = select(records, budget = 219)
        assertEquals(Verdict.REFUSAL, result.verdict)
        assertTrue(result.selected.isEmpty())
        assertTrue(result.budgetExceeded)
        assertEquals(setOf(a, b), result.unprotectedRomIdentities)
    }

    @Test fun entryOverheadCountsAgainstTheBudget() {
        assertEquals(Verdict.SUCCESS, QuotaBackupSelection.select(canonical(a), true, 130, 10).verdict)
        assertEquals(Verdict.REFUSAL, QuotaBackupSelection.select(canonical(a), true, 129, 10).verdict)
    }

    @Test fun moreEssentialsThanOneArchiveCanHoldAreRefusedAtSelection() {
        fun batteries(count: Int) = (1..count).map { Candidate("saves_v2/%064x/battery.sav".format(it), 1, 1) }
        val overhead = CloudBackupSnapshotCodec.ENTRY_OVERHEAD_BYTES
        fun pack(records: List<Candidate>) =
            QuotaBackupSelection.select(records, true, QuotaBackupSelection.DEFAULT_BUDGET_BYTES, overhead)
        val refused = pack(batteries(QuotaBackupSelection.MAX_ENTRIES + 1))
        assertEquals(Verdict.REFUSAL, refused.verdict)
        assertTrue(refused.entryLimitExceeded && refused.selected.isEmpty())
        assertFalse(refused.budgetExceeded)
        assertEquals(QuotaBackupSelection.MAX_ENTRIES + 1, refused.unprotectedRomIdentities.size)
        assertEquals(setOf("essential collection exceeds the entry limit"), refused.excluded.values.toSet())

        val state = state(a, "slot_1", 1, 1)
        val full = pack(batteries(QuotaBackupSelection.MAX_ENTRIES) + state)
        assertEquals(QuotaBackupSelection.MAX_ENTRIES, full.selected.size)
        assertEquals("entry limit reached", full.excluded[state])
        assertFalse(full.entryLimitExceeded)
    }

    @Test fun tierOnePacksBeforeAnyState() {
        val nuzlocke = Candidate("nuzlocke/$a.json", 50, 1)
        val catalog = Candidate(QuotaBackupSelection.LEGACY_CATALOG_PATH, 40, 1)
        val newest = state(a, "auto_resume", 60, 9_000)
        val result = select(listOf(newest, catalog, nuzlocke) + canonical(a), budget = 200)
        assertEquals(canonical(a) + nuzlocke + catalog, result.selected)
        assertEquals("does not fit the remaining budget", result.excluded[newest])
        assertEquals(Verdict.PARTIAL, result.verdict)
    }

    @Test fun statesAreNewestFirstWithPathTieBreakAndOversizedOnesAreSkipped() {
        val old = state(a, "slot_1", 100, 10)
        val tieA = state(a, "slot_3", 100, 20)
        val tieB = state(b, "slot_2", 100, 20)
        val huge = state(a, "quicksave", 5_000, 30)
        val records = listOf(old, tieB, huge, tieA) + canonical(a)
        val result = select(records, budget = 310)
        assertEquals(canonical(a) + tieA + tieB, result.selected)
        assertEquals(setOf(old, huge), result.excluded.keys)
        assertEquals(result, select(records.reversed(), budget = 310))
    }

    @Test fun budgetIncludesReserveAndAdaptsToQuota() {
        assertEquals(QuotaBackupSelection.DEFAULT_BUDGET_BYTES, QuotaBackupSelection.budgetFor(null))
        assertEquals(QuotaBackupSelection.DEFAULT_BUDGET_BYTES, QuotaBackupSelection.budgetFor(-1))
        assertEquals(QuotaBackupSelection.DEFAULT_BUDGET_BYTES, QuotaBackupSelection.budgetFor(Long.MAX_VALUE))
        assertEquals(16_000_000L - QuotaBackupSelection.CONTAINER_RESERVE_BYTES, QuotaBackupSelection.budgetFor(20_000_000L))
        assertEquals(0L, QuotaBackupSelection.budgetFor(1L))
    }

    @Test fun transportDispatchCoversAllFlagCombinations() {
        assertEquals(BackupRoute.REFUSAL, QuotaBackupSelection.dispatch(false, false))
        assertEquals(BackupRoute.CLOUD_SNAPSHOT, QuotaBackupSelection.dispatch(true, false))
        assertEquals(BackupRoute.DEVICE_TRANSFER, QuotaBackupSelection.dispatch(false, true))
        assertEquals(BackupRoute.DEVICE_TRANSFER, QuotaBackupSelection.dispatch(true, true))
    }

    @Test fun restoreRoutingSeparatesSnapshotTreeAndUnknownPaths() {
        assertEquals(RestoreRoute.STAGE_CLOUD_SNAPSHOT, QuotaBackupSelection.routeRestore(QuotaBackupSelection.CLOUD_SNAPSHOT_PATH))
        listOf("saves_v2", "saves_v2/$a/battery.sav", "saves/x.sav.bak", "saves_fallback/x/y", "sharedpref/dualdex_legacy_catalog.xml")
            .forEach { assertEquals(it, RestoreRoute.FULL_TREE, QuotaBackupSelection.routeRestore(it)) }
        listOf("rom_cache/game.gba", "cloud_backup/other.zip", "sharedpref/dualdex_library.xml", "saves/../rom_cache/x", "/saves/x", "saves\\x")
            .forEach { assertEquals(it, RestoreRoute.REJECT, QuotaBackupSelection.routeRestore(it)) }
        assertFalse(QuotaBackupSelection.isSafeRelativePath("saves/\u0000"))
    }
}
