package com.dualdex.backup

import com.dualdex.backup.CloudBackupRestoreCoordinator.Outcome
import com.dualdex.backup.CloudBackupStatus.Event
import com.dualdex.backup.CloudBackupStatus.Record
import com.dualdex.backup.CloudRestorePlan.Classification
import com.dualdex.backup.CloudRestorePlan.Kind
import com.dualdex.backup.CloudRestorePlan.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudRestoreUiModelTest {
    private fun item(index: Int, classification: Classification, name: String? = "Game $index", kind: Kind = Kind.SAVES,
        source: Source = Source.CLOUD_SNAPSHOT, files: List<String> = emptyList(), fingerprint: String? = "f"): CloudRestorePlan.Item {
        val rom = CloudBackupSnapshotCodec.sha256("$index".toByteArray())
        val entries = files.map { CloudBackupSnapshotCodec.Entry("saves_v2/$rom/$it", 1, "0".repeat(64), 1) }
        return CloudRestorePlan.Item(rom, kind, classification, name, entries, source, fingerprint)
    }

    private fun model(
        vararg items: CloudRestorePlan.Item,
        backup: Record? = null,
        restore: Record? = null,
        readOnly: Boolean = false,
        unusable: Int = 0,
        token: String? = "t"
    ) = CloudRestoreUiModel.build(CloudRestorePlan("m", items.toList(), null, unusable, token), backup, restore, readOnly) { "T$it" }

    @Test fun discardNamesEveryStagedCopyWhileReplaceUsesOne() {
        val model = model(
            item(1, Classification.CONFLICT_LOCAL_EXISTS, null),
            item(1, Classification.CONFLICT_LOCAL_EXISTS, null, source = Source.DEVICE_TRANSFER)
        )
        val id = CloudBackupSnapshotCodec.sha256("1".toByteArray()).take(8)
        assertTrue(model.discardMessage, model.discardMessage.startsWith("2 restored items that were not imported are deleted"))
        assertEquals(
            listOf("• Game $id, from cloud backup", "• Game $id, from device transfer"),
            model.discardMessage.lines().filter { it.startsWith("•") }
        )
        assertTrue("2 restored items waiting" in model.stagedLine!! && "(from cloud backup and device transfer)" in model.stagedLine!!)
        assertEquals(listOf(Source.CLOUD_SNAPSHOT), model.conflicts.map { it.source })
        assertEquals(listOf("• Game $id, from cloud backup"), model.replaceMessage.lines().filter { it.startsWith("•") })
    }

    @Test fun stateOnlyCopiesAreOfferedAsAnAddition() {
        val states = item(1, Classification.CONFLICT_LOCAL_EXISTS, "Ruby", files = listOf("slot_1.state", "metadata.json"))
        val adds = model(states)
        assertTrue(adds.canReplace)
        assertEquals(listOf("Add Restored Save States", "Add save states?", "Add"), listOf(adds.replaceLabel, adds.replaceTitle, adds.replaceAction))
        assertTrue("Add save states (keeps your current battery save unchanged)" in adds.replaceMessage)
        assertTrue("• Ruby (save states), from cloud backup" in adds.replaceMessage)
        assertFalse(adds.replaceMessage, ".bak" in adds.replaceMessage || "replaces" in adds.replaceMessage)
        assertFalse("already has a save" in adds.stagedLine!!)

        val both = model(states, item(2, Classification.CONFLICT_LOCAL_EXISTS, "Emerald", files = listOf("battery.sav", "slot_1.state")))
        assertEquals("Replace", both.replaceAction)
        val (replaces, added) = both.replaceMessage.split("Add save states (")
        assertTrue("• Emerald, from cloud backup" in replaces && "Ruby" !in replaces)
        assertTrue("• Ruby (save states), from cloud backup" in added && "Emerald" !in added)
    }

    @Test fun dataThatCouldNotBeReadIsNeverOfferedForReplaceOrDiscard() {
        val model = model(item(1, Classification.CONFLICT_LOCAL_EXISTS, fingerprint = null), token = null)
        assertFalse(model.canReplace || model.canDiscard)
        assertTrue("cannot be compared" in model.stagedLine!! && "cannot be read" in model.stagedLine!!)
        for (token in listOf(null, "")) {
            val incomplete = model(item(1, Classification.CONFLICT_LOCAL_EXISTS), token = token)
            assertFalse(incomplete.canReplace || incomplete.canDiscard)
            assertTrue("nothing can be replaced or discarded" in incomplete.stagedLine!!)
        }
    }

    @Test fun nothingStagedIsOneQuietStatusWithoutActions() {
        val empty = model()
        assertEquals("No Android backup recorded yet", empty.statusLine)
        assertNull(empty.stagedLine)
        assertFalse(empty.canImport || empty.canReplace || empty.canDiscard)
        val recorded = model(
            backup = Record(Event.CLOUD_QUOTA_EXCEEDED, 5, emptyMap()), restore = Record(Event.RESTORE_IMPORTED, 6, emptyMap())
        )
        assertEquals(
            "Last backup (T5): ${Event.CLOUD_QUOTA_EXCEEDED.summary}\nLast restore (T6): ${Event.RESTORE_IMPORTED.summary}",
            recorded.statusLine
        )
        assertNull(recorded.stagedLine)
    }

    @Test fun actionsFollowWhatIsStaged() {
        val new = model(item(1, Classification.SAFE_TO_IMPORT_NEW))
        assertTrue(new.canImport && new.canDiscard)
        assertFalse(new.canReplace)
        assertTrue("1 restored item with no other save here" in new.discardMessage)
        val conflict = model(item(1, Classification.CONFLICT_LOCAL_EXISTS))
        assertTrue(conflict.canReplace && conflict.canDiscard)
        assertFalse(conflict.canImport)
        val evidence = model(unusable = 2)
        assertEquals(0, evidence.pendingCount)
        assertTrue(evidence.canDiscard)
        assertFalse(evidence.canImport || evidence.canReplace)
        val locked = model(
            item(1, Classification.SAFE_TO_IMPORT_NEW), item(2, Classification.CONFLICT_LOCAL_EXISTS), readOnly = true
        )
        assertEquals(2, locked.pendingCount)
        assertFalse(locked.canImport || locked.canReplace || locked.canDiscard)
    }

    @Test fun replaceMessageNamesTheGamesAndCleansRestoredTitles() {
        val items = (1..7).map { item(it, Classification.CONFLICT_LOCAL_EXISTS) }.toTypedArray()
        val message = model(*items).replaceMessage
        // Confirming replaces all seven, so all seven are named.
        assertEquals((1..7).map { "• Game $it, from cloud backup" }, message.lines().filter { it.startsWith("•") })
        assertTrue((1..7).all { "• Game $it, from cloud backup" in model(*items).discardMessage })
        val odd = model(
            item(1, Classification.CONFLICT_LOCAL_EXISTS, "Evil\u202E\n\u0000Name" + "x".repeat(100)),
            item(2, Classification.CONFLICT_LOCAL_EXISTS, null, Kind.NUZLOCKE)
        ).replaceMessage
        assertTrue("• EvilName" + "x".repeat(32) + ", from cloud backup\n" in odd)
        assertTrue(Regex("• Game [0-9a-f]{8} \\(Nuzlocke run\\)").containsMatchIn(odd))
    }

    @Test fun provenanceAndIdenticalTitlesAreToldApart() {
        val model = model(
            item(1, Classification.CONFLICT_LOCAL_EXISTS, "Emerald"),
            item(2, Classification.CONFLICT_LOCAL_EXISTS, "Emerald", source = Source.DEVICE_TRANSFER),
            item(3, Classification.CONFLICT_LOCAL_EXISTS, "Ruby", source = Source.DEVICE_TRANSFER),
            item(3, Classification.CONFLICT_LOCAL_EXISTS, null, Kind.NUZLOCKE)
        )
        val lines = model.replaceMessage.lines().filter { it.startsWith("•") }
        assertTrue(lines[0], Regex("• Emerald \\[[0-9a-f]{8}], from cloud backup").matches(lines[0]))
        assertTrue(lines[1], Regex("• Emerald \\[[0-9a-f]{8}], from device transfer").matches(lines[1]))
        assertEquals("• Ruby, from device transfer", lines[2])
        assertEquals("• Ruby (Nuzlocke run), from cloud backup", lines[3])
        assertTrue("(from cloud backup and device transfer)" in model.stagedLine!!)
    }

    @Test fun resultMessagesAreHonest() {
        assertEquals("Nothing was imported", CloudRestoreUiModel.resultMessage(Outcome(conflicts = 1)))
        assertEquals("1 restored item imported", CloudRestoreUiModel.resultMessage(Outcome(imported = 1)))
        assertEquals(
            "2 restored items imported; close the running game to import its save; 1 failed and kept for another try",
            CloudRestoreUiModel.resultMessage(Outcome(imported = 2, deferred = 1, failed = 1))
        )
    }
}
