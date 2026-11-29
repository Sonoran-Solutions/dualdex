package com.dualdex.companion.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Wave6UxSafetyAndGuardsTest {

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "LICENSE").isFile && File(it, "app/src/main/assets/profiles").isDirectory }
            ?: error("Could not locate repository root from ${System.getProperty("user.dir")}")

    @Test
    fun slotOverwriteStateRequiresConfirmationOnlyForOccupiedSlotsAndResetsOnRomSwitch() {
        val state = SaveSlotOverwriteState()
        val romA = "aa".repeat(32)
        val romB = "bb".repeat(32)

        // Empty slot saves immediately with no pending prompt.
        assertEquals(
            SaveSlotOverwriteState.TapAction.SAVE_IMMEDIATELY,
            state.onSaveTapped(romA, slotIndex = 1, slotExists = false, existingFormattedDate = "Empty")
        )
        assertNull(state.pending)

        // Occupied slot triggers inline confirmation prompt.
        assertEquals(
            SaveSlotOverwriteState.TapAction.PROMPT_CONFIRMATION,
            state.onSaveTapped(romA, slotIndex = 4, slotExists = true, existingFormattedDate = "2026-11-29 08:00:00")
        )
        val pending = state.pending
        assertNotNull(pending)
        assertEquals(4, pending!!.slotIndex)
        assertEquals("2026-11-29 08:00:00", pending.existingFormattedDate)

        // Confirming under a different ROM fails closed and clears pending.
        assertNull(state.confirm(romB))
        assertNull(state.pending)

        // Re-arm and confirm under matching ROM (case-insensitive).
        assertEquals(
            SaveSlotOverwriteState.TapAction.PROMPT_CONFIRMATION,
            state.onSaveTapped(romA, slotIndex = 7, slotExists = true, existingFormattedDate = "2026-11-29 08:15:00")
        )
        assertEquals(7, state.confirm(romA.uppercase()))
        assertNull(state.pending)
        assertNull(state.confirm(romA))

        // Active ROM switch auto-cancels pending overwrite.
        assertEquals(
            SaveSlotOverwriteState.TapAction.PROMPT_CONFIRMATION,
            state.onSaveTapped(romA, slotIndex = 2, slotExists = true, existingFormattedDate = "2026-11-29 08:20:00")
        )
        state.syncActiveRom(romB)
        assertNull(state.pending)

        // Cancel clears pending overwrite.
        state.onSaveTapped(romA, slotIndex = 3, slotExists = true, existingFormattedDate = "2026-11-29 08:25:00")
        state.cancel()
        assertNull(state.pending)
    }

    @Test
    fun batteryImportConfirmationStateGuardsExistingBatterySaveAndResetsOnRomSwitch() {
        val state = BatterySaveImportConfirmationState()
        val romA = "cc".repeat(32)
        val romB = "dd".repeat(32)

        assertEquals(
            BatterySaveImportConfirmationState.TapAction.LAUNCH_PICKER_IMMEDIATELY,
            state.onImportTapped(romA, hasExistingBatterySave = false)
        )
        assertFalse(state.isPendingFor(romA))

        assertEquals(
            BatterySaveImportConfirmationState.TapAction.PROMPT_CONFIRMATION,
            state.onImportTapped(romA, hasExistingBatterySave = true)
        )
        assertTrue(state.isPendingFor(romA.uppercase()))
        assertFalse(state.isPendingFor(romB))

        // Switching active ROM auto-cancels pending import confirmation.
        state.syncActiveRom(romB)
        assertFalse(state.isPendingFor(romA))
        assertFalse(state.confirm(romA))

        // Re-arm and confirm for matching ROM.
        state.onImportTapped(romA, hasExistingBatterySave = true)
        assertTrue(state.confirm(romA))
        assertFalse(state.isPendingFor(romA))
    }

    @Test
    fun saveUxCopyClearlyDistinguishesBatterySaveSlotsQuickSaveAndAutoResume() {
        assertTrue(SaveUxCopy.OVERVIEW_BULLETS.contains("Battery Save (.sav)", ignoreCase = true))
        assertTrue(SaveUxCopy.OVERVIEW_BULLETS.contains("canonical", ignoreCase = true))
        assertTrue(SaveUxCopy.OVERVIEW_BULLETS.contains("Slot 1–10", ignoreCase = true))
        assertTrue(SaveUxCopy.OVERVIEW_BULLETS.contains("compatible", ignoreCase = true))
        assertTrue(SaveUxCopy.QUICK_SAVE_DESC.contains("onPause()", ignoreCase = false))
        assertTrue(SaveUxCopy.QUICK_SAVE_DESC.contains("never overwrites", ignoreCase = true))
        assertTrue(SaveUxCopy.SLOTS_DESC.contains("RAM", ignoreCase = true))
        assertTrue(SaveUxCopy.SLOTS_DESC.contains("compatible", ignoreCase = true))
        assertTrue(SaveUxCopy.BATTERY_IMPORT_WARNING.contains("backed up first", ignoreCase = true))
    }

    @Test
    fun homeAndSaveViewsContainZeroRawDialogCallsIssue178() {
        val root = repositoryRoot()
        val forbiddenPatterns = listOf(
            Regex("\\bAlertDialog\\b"),
            Regex("\\bDialog\\("),
            Regex("\\bPopupWindow\\b"),
            Regex("\\bDialogFragment\\b"),
            Regex("WindowManager\\.addView"),
            Regex("\\.error\\s*="),
            Regex("\\bshowDialog\\b"),
            Regex("DualDexComponents\\.confirm")
        )
        for (relPath in listOf(
            "app/src/main/java/com/dualdex/companion/ui/HomeScreenView.kt",
            "app/src/main/java/com/dualdex/companion/ui/SaveStateScreenView.kt"
        )) {
            val file = File(root, relPath)
            assertTrue("$relPath must exist", file.isFile)
            val source = file.readText()
            for (pattern in forbiddenPatterns) {
                assertFalse(
                    "$relPath must remain #178-safe (matched ${pattern.pattern})",
                    pattern.containsMatchIn(source)
                )
            }
        }
    }
}
