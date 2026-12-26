package com.dualdex.backup

import com.dualdex.backup.CloudBackupRestoreCoordinator.Outcome
import com.dualdex.backup.CloudBackupRestoreStager.DiscardResult
import com.dualdex.backup.CloudBackupStatus.Event
import com.dualdex.backup.CloudRestorePlan.Kind
import com.dualdex.backup.CloudRestorePlan.UnitKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class CloudBackupRestoreCoordinatorTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var source: BackupTestTree
    private lateinit var target: BackupTestTree
    private var activeRom: String? = null
    private var readOnly = false
    private lateinit var coordinator: CloudBackupRestoreCoordinator
    private val romA get() = source.rom(1)
    private val romB get() = source.rom(2)
    private val staging get() = File(target.files, CloudBackupRestoreStager.STAGING_DIR)

    @Before fun setUp() {
        source = BackupTestTree(temp.newFolder("old-device"))
        target = BackupTestTree(temp.newFolder("new-device"))
        coordinator = CloudBackupRestoreCoordinator(target.files, { readOnly }, { activeRom })
        source.battery(romA, seed = 1)
        source.metadata(romA, "Alpha")
        source.battery(romB, seed = 2)
        source.metadata(romB, "Beta")
    }

    /** Goes through the same policy the Android agent uses. */
    private fun restoreFromCloud() {
        target.cloudRestore(source.cloudBackup())
    }

    private fun reviewed(rom: String, kind: Kind = Kind.SAVES) =
        coordinator.uiModel().conflicts.filterTo(hashSetOf()) { it.unit == UnitKey(kind, rom) }.also { assertEquals(1, it.size) }
    private fun discard() = coordinator.discard(coordinator.uiModel().discardToken)
    private fun bak(rom: String) = File(target.files, "saves_v2/$rom/battery.sav.bak")

    private fun battery(rom: String) = File(target.files, "saves_v2/$rom/battery.sav")
    private fun live() = target.digests().filterKeys { it.startsWith("saves_v2/") || it.startsWith("nuzlocke/") }
    private val restoreRecord get() = target.status.last(restore = true)

    @Test fun freshInstallImportsEverythingAtStartupAndCleansStaging() {
        restoreFromCloud()
        assertEquals(Outcome(imported = 2), coordinator.importNonConflictingOnStartup())
        assertArrayEquals(source.bytes(4096, 1), battery(romA).readBytes())
        assertArrayEquals(source.bytes(4096, 2), battery(romB).readBytes())
        assertFalse(staging.exists())
        assertEquals(Event.RESTORE_IMPORTED, restoreRecord?.event)
        assertEquals(2L, restoreRecord?.counts?.get("IMPORTED"))
        // Repeating it changes nothing, including the record.
        val before = target.digests()
        assertEquals(Outcome(), coordinator.importNonConflictingOnStartup())
        assertEquals(before, target.digests())
    }

    @Test fun mixedInstallImportsOnlyTheNewRomAndKeepsTheConflictStaged() {
        val local = target.battery(romB, seed = 50).readBytes()
        restoreFromCloud()
        assertEquals(Outcome(imported = 1, conflicts = 1), coordinator.importNonConflictingOnStartup())
        assertArrayEquals(source.bytes(4096, 1), battery(romA).readBytes())
        assertArrayEquals(local, battery(romB).readBytes())
        assertFalse(File(target.files, "saves_v2/$romB/battery.sav.bak").exists())

        // Still there for Settings after another start, and the first import stays on record.
        val before = target.digests()
        assertEquals(Outcome(conflicts = 1), coordinator.importNonConflictingOnStartup())
        assertEquals(before, target.digests())
        assertEquals(Event.RESTORE_PENDING_IMPORT, restoreRecord?.event)
        assertEquals(1L, restoreRecord?.counts?.get("IMPORTED"))
        val model = coordinator.uiModel()
        assertEquals(listOf(UnitKey(Kind.SAVES, romB)), model.conflicts.map { it.unit })
        assertTrue(model.canReplace && model.canDiscard)
        assertFalse(model.canImport)
        assertTrue("Beta" in model.replaceMessage && "Alpha" !in model.replaceMessage)
    }

    @Test fun confirmedReplaceBacksUpTheLocalSaveAndCleansStaging() {
        val local = target.battery(romB, seed = 50).readBytes()
        restoreFromCloud()
        coordinator.importNonConflictingOnStartup()
        assertEquals(Outcome(imported = 1), coordinator.replaceConflicts(coordinator.uiModel().conflicts))
        assertArrayEquals(source.bytes(4096, 2), battery(romB).readBytes())
        assertArrayEquals(local, File(target.files, "saves_v2/$romB/battery.sav.bak").readBytes())
        assertFalse(staging.exists())
        assertEquals(Event.RESTORE_IMPORTED, restoreRecord?.event)
    }

    @Test fun replaceTouchesOnlyTheReviewedConflicts() {
        target.battery(romA, seed = 40)
        val localB = target.battery(romB, seed = 50).readBytes()
        restoreFromCloud()
        assertEquals(Outcome(imported = 1, conflicts = 1), coordinator.replaceConflicts(reviewed(romA)))
        assertArrayEquals(localB, battery(romB).readBytes())
    }

    @Test fun discardDeletesStagingWithoutTouchingSavesOrFollowingLinks() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        val outside = temp.newFolder("outside")
        val victim = File(outside, "keep").apply { writeText("x") }
        val link = File(staging, "link").toPath()
        Files.createSymbolicLink(link, outside.toPath())
        val before = live()
        // What a link stands for cannot be shown to the user, so nothing at all is discarded.
        assertNull(coordinator.uiModel().discardToken)
        assertFalse(coordinator.uiModel().canDiscard)
        for (token in listOf(null, "", " ")) assertEquals(DiscardResult.STALE_REVIEW, coordinator.discard(token))
        assertTrue(File(staging, "pending.zip").exists())
        Files.delete(link)
        assertEquals(DiscardResult.DISCARDED, discard())
        assertFalse(staging.exists())
        assertTrue(victim.exists())
        assertEquals(before, live())
        assertEquals(Event.RESTORE_DISCARDED, restoreRecord?.event)
        assertEquals(0, coordinator.uiModel().pendingCount)
        assertNull(coordinator.uiModel().stagedLine)
    }

    @Test fun startupWaitsWhileARomIsLoadedAndTheButtonSkipsOnlyThatRom() {
        restoreFromCloud()
        activeRom = romA
        val before = target.digests()
        assertEquals(Outcome(), coordinator.importNonConflictingOnStartup())
        assertEquals(before, target.digests())
        assertEquals(Outcome(imported = 1, deferred = 1, pendingNew = 1), coordinator.importNew())
        assertFalse(battery(romA).exists())
        assertTrue(battery(romB).exists())
    }

    @Test fun newerStorageSchemaBlocksEveryChange() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        readOnly = true
        val before = target.digests()
        coordinator.importNonConflictingOnStartup()
        coordinator.importNew()
        coordinator.replaceConflicts(reviewed(romB))
        assertEquals(DiscardResult.FAILED, discard())
        assertEquals(before, target.digests())
        val model = coordinator.uiModel()
        assertFalse(model.canImport || model.canReplace || model.canDiscard)
    }

    @Test fun damagedStagedSnapshotIsReportedAndNeverApplied() {
        restoreFromCloud()
        val pending = File(staging, "pending.zip")
        pending.writeBytes(pending.readBytes().also { it[200] = (it[200].toInt() xor 1).toByte() })
        assertEquals(Outcome(rejected = 1), coordinator.importNonConflictingOnStartup())
        assertTrue(live().isEmpty())
        assertEquals(Event.RESTORE_REJECTED, restoreRecord?.event)
        val model = coordinator.uiModel()
        assertTrue(model.canDiscard)
        assertFalse(model.canImport || model.canReplace)
    }

    @Test fun deviceTransferConflictIsOfferedInSettingsButNeverImportedAtStartup() {
        val local = target.battery(romB, seed = 50).readBytes()
        val policy = DualDexBackupPolicy(target.files, target.prefs)
        fun transfer(name: String, bytes: ByteArray) = policy.restoreFile(
            bytes.inputStream(), bytes.size.toLong(), File(target.files, "saves_v2/$romB/$name"), false, 1_650_000_000_000
        ) { error("must be staged") }
        transfer("battery.sav", target.bytes(4096, 7))
        transfer("battery.sav.bak", target.bytes(4096, 8))
        policy.restoreFinished()

        assertEquals(Outcome(conflicts = 1), coordinator.importNonConflictingOnStartup())
        assertArrayEquals(local, battery(romB).readBytes())
        assertEquals(Outcome(imported = 1), coordinator.replaceConflicts(coordinator.uiModel().conflicts))
        assertArrayEquals(target.bytes(4096, 7), battery(romB).readBytes())
        assertEquals(1_650_000_000_000, battery(romB).lastModified())
        assertArrayEquals(local, File(target.files, "saves_v2/$romB/battery.sav.bak").readBytes())
        // The old device's recovery copy cannot be imported, so it is kept until the user discards it.
        assertTrue(File(staging, "device_tree/saves_v2/$romB/battery.sav.bak").exists())
        assertEquals(0, coordinator.uiModel().pendingCount)
        assertTrue(coordinator.uiModel().canDiscard)
    }

    @Test fun sameRomStagedTwiceNeverPushesTheLocalSaveOutOfBak() {
        val local = target.battery(romB, seed = 50).readBytes()
        restoreFromCloud()
        target.file("cloud_restore_staging/device_tree/saves_v2/$romB/battery.sav", target.bytes(4096, 7))
        val outcome = coordinator.replaceConflicts(reviewed(romB))
        assertEquals(1, outcome.imported)
        assertArrayEquals(source.bytes(4096, 2), battery(romB).readBytes())
        assertArrayEquals(local, File(target.files, "saves_v2/$romB/battery.sav.bak").readBytes())
        assertEquals(1, outcome.conflicts)
    }

    @Test fun secondConfirmationOfAnOldScreenIsStaleAndKeepsTheOriginalInBak() {
        val local = target.battery(romB, seed = 50).readBytes()
        restoreFromCloud()
        coordinator.importNonConflictingOnStartup()
        target.deviceRestore(1_650_000_000_000, "saves_v2/$romB/battery.sav" to target.bytes(4096, 7))
        // Two Settings screens, both loaded before either acts.
        val first = coordinator.uiModel()
        val second = coordinator.uiModel()
        assertEquals(1, coordinator.replaceConflicts(first.conflicts).imported)
        val before = live()
        val outcome = coordinator.replaceConflicts(second.conflicts)
        assertTrue(outcome.staleReview)
        assertEquals(0, outcome.imported + outcome.failed)
        assertEquals(before, live())
        assertArrayEquals(source.bytes(4096, 2), battery(romB).readBytes())
        assertArrayEquals(local, bak(romB).readBytes())
        assertEquals(CloudRestoreUiModel.STALE_REVIEW_MESSAGE, CloudRestoreUiModel.resultMessage(outcome))
        // The transferred copy is still there and can be chosen after a fresh look at what it replaces.
        assertEquals(listOf(CloudRestorePlan.Source.DEVICE_TRANSFER), coordinator.uiModel().conflicts.map { it.source })
    }

    @Test fun replaceIsStaleOnceTheLocalSaveOrTheStagedCopyChanged() {
        target.battery(romA, seed = 40)
        target.battery(romB, seed = 50)
        restoreFromCloud()
        val shown = coordinator.uiModel().conflicts
        val played = target.battery(romB, seed = 51).readBytes()
        assertTrue(coordinator.replaceConflicts(shown).staleReview)
        // Nothing is applied, not even the ROM whose review still matches.
        assertArrayEquals(target.bytes(4096, 40), battery(romA).readBytes())
        assertArrayEquals(played, battery(romB).readBytes())
        assertFalse(bak(romA).exists() || bak(romB).exists())

        val reshown = coordinator.uiModel().conflicts
        source.battery(romB, seed = 3)
        restoreFromCloud()
        assertTrue(coordinator.replaceConflicts(reshown).staleReview)
        assertArrayEquals(played, battery(romB).readBytes())
        assertEquals(2, coordinator.replaceConflicts(coordinator.uiModel().conflicts).imported)
    }

    @Test fun replaceIsStaleOnceALocalStateChangedBehindTheSameSizeAndTime() {
        target.battery(romB, seed = 50)
        val state = target.file("saves_v2/$romB/slot_1.state", target.bytes(500, 1))
        restoreFromCloud()
        val shown = coordinator.uiModel().conflicts
        target.file("saves_v2/$romB/slot_1.state", target.bytes(500, 2))
        val before = live()
        assertTrue(coordinator.replaceConflicts(shown).staleReview)
        assertEquals(before, live())
        assertEquals("slot_1.state", target.bootState(romB))
        assertArrayEquals(target.bytes(500, 2), state.readBytes())
        assertEquals(1, coordinator.replaceConflicts(coordinator.uiModel().conflicts).imported)
    }

    @Test fun replaceWithoutACompleteFingerprintIsRefused() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        val before = live()
        for (missing in listOf(null, "")) {
            assertTrue(coordinator.replaceConflicts(coordinator.uiModel().conflicts.mapTo(hashSetOf()) { it.copy(fingerprint = missing) }).staleReview)
        }
        // A link next to the save cannot be read, so there is nothing complete to confirm.
        Files.createSymbolicLink(File(target.files, "saves_v2/$romB/notes").toPath(), temp.newFolder("elsewhere").toPath())
        assertTrue(coordinator.uiModel().conflicts.isEmpty())
        assertFalse(coordinator.uiModel().canReplace)
        assertEquals(before, live())
    }

    @Test fun aLinkedLocalSaveBlocksDiscardAndKeepsTheStagedCopy() {
        val outside = File(temp.newFolder("outside"), "battery.sav").apply { writeBytes(target.bytes(4096, 60)) }
        target.battery(romB, seed = 50)
        restoreFromCloud()
        val shown = coordinator.uiModel()
        assertTrue(battery(romB).delete())
        Files.createSymbolicLink(battery(romB).toPath(), outside.toPath())
        val model = coordinator.uiModel()
        assertNull(model.discardToken)
        assertFalse(model.canDiscard || model.canReplace)
        for (token in listOf(shown.discardToken, model.discardToken)) assertEquals(DiscardResult.STALE_REVIEW, coordinator.discard(token))
        assertTrue(coordinator.replaceConflicts(shown.conflicts).staleReview)
        // Startup must not write the good staged copy off as damaged either, or it could be discarded afterwards.
        coordinator.importNonConflictingOnStartup()
        assertEquals(listOf("pending.zip", "resolved.txt"), staging.list()!!.sorted())
        assertNull(coordinator.uiModel().discardToken)
        assertArrayEquals(target.bytes(4096, 60), outside.readBytes())
        Files.delete(battery(romB).toPath())
        assertEquals(1, coordinator.importNonConflictingOnStartup().imported)
        assertArrayEquals(source.bytes(4096, 2), battery(romB).readBytes())
    }

    @Test fun aLinkInStagingBlocksReplacementAsWellAsDiscard() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        val shown = coordinator.uiModel()
        assertTrue(shown.canReplace && shown.canDiscard)
        val before = live()
        val outside = temp.newFolder("outside")
        for (path in listOf("link", "device_tree/saves_v2/$romA/battery.sav")) {
            val link = File(staging, path).apply { parentFile!!.mkdirs() }.toPath()
            Files.createSymbolicLink(link, outside.toPath())
            val model = coordinator.uiModel()
            assertFalse(path, model.canReplace || model.canDiscard)
            assertTrue(path, "nothing can be replaced or discarded" in model.stagedLine!!)
            for (reviewed in listOf(shown.conflicts, model.conflicts)) if (reviewed.isNotEmpty()) {
                assertTrue(path, coordinator.replaceConflicts(reviewed).staleReview)
            }
            assertEquals(path, DiscardResult.STALE_REVIEW, coordinator.discard(shown.discardToken))
            assertEquals(path, before, live())
            Files.delete(link)
        }
        assertEquals(1, coordinator.replaceConflicts(coordinator.uiModel().conflicts).imported)
    }

    /** Neither action is offered, and confirmations of [shown] or of what is shown now do nothing. */
    private fun assertNothingCanBeConfirmed(what: String, shown: CloudRestoreUiModel) {
        val model = coordinator.uiModel()
        assertNull(what, model.discardToken)
        assertFalse(what, model.canReplace || model.canDiscard)
        assertTrue(what, "nothing can be replaced or discarded" in model.stagedLine!!)
        for (reviewed in listOf(shown.conflicts, model.conflicts)) if (reviewed.isNotEmpty()) {
            assertTrue(what, coordinator.replaceConflicts(reviewed).staleReview)
        }
        for (token in listOf(shown.discardToken, model.discardToken)) {
            assertEquals(what, DiscardResult.STALE_REVIEW, coordinator.discard(token))
        }
    }

    @Test fun localRunHiddenBehindAnInaccessibleFolderBlocksReplaceDiscardAndImport() {
        source.nuzlocke(romB)
        target.battery(romB, seed = 50)
        restoreFromCloud()
        val shown = coordinator.uiModel()
        assertTrue(shown.canReplace && shown.canDiscard)
        target.nuzlocke(romB)
        val before = live()
        target.withoutAccess(File(target.files, "nuzlocke")) {
            assertNothingCanBeConfirmed("inaccessible folder", shown)
            // The run that cannot be seen is not mistaken for a missing one either.
            assertEquals(1, coordinator.importNew().imported)
        }
        assertEquals(before, live().filterKeys { romA !in it })
        assertTrue(File(staging, "pending.zip").exists())
        assertEquals(2, coordinator.replaceConflicts(coordinator.uiModel().conflicts).imported)
    }

    @Test fun unreadableLocalIdentityRecordBlocksReplaceAndDiscard() {
        target.battery(romB, seed = 50)
        target.metadata(romB, "Local")
        for (name in listOf("metadata.json", "metadata.json.bak")) {
            val record = target.file("saves_v2/$romB/$name", target.bytes(200, 1))
            restoreFromCloud()
            val shown = coordinator.uiModel()
            assertTrue(name, shown.canReplace && shown.canDiscard)
            val before = live()
            target.withoutAccess(record) { assertNothingCanBeConfirmed(name, shown) }
            assertEquals(name, before, live())
            // Its content is part of what was reviewed, too.
            target.file("saves_v2/$romB/$name", target.bytes(200, 2))
            assertTrue(name, coordinator.replaceConflicts(shown.conflicts).staleReview)
            assertEquals(name, DiscardResult.STALE_REVIEW, coordinator.discard(shown.discardToken))
        }
        assertEquals(1, coordinator.replaceConflicts(coordinator.uiModel().conflicts).imported)
    }

    @Test fun replaceIsStaleOnceAStagedTemporaryFileItWouldDeleteChanged() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        val before = live()
        for (purpose in listOf("snapshot", "import", "resolved")) {
            val path = "cloud_restore_staging/$purpose-${java.util.UUID.randomUUID()}.tmp"
            val none = coordinator.uiModel()
            target.file(path, target.bytes(300, 1))
            val shown = coordinator.uiModel()
            val changed = target.file(path, target.bytes(300, 2)) // Same size and time.
            for (old in listOf(none, shown)) {
                assertTrue(purpose, coordinator.replaceConflicts(old.conflicts).staleReview)
                assertEquals(purpose, DiscardResult.STALE_REVIEW, coordinator.discard(old.discardToken))
            }
            assertArrayEquals(purpose, target.bytes(300, 2), changed.readBytes())
            assertEquals(purpose, before, live())
        }
        assertEquals(1, coordinator.replaceConflicts(coordinator.uiModel().conflicts).imported)
    }

    @Test fun titlesInMalformedIdentityRecordsNeverReachADialog() {
        target.battery(romB, seed = 50)
        val record = File(source.files, "saves_v2/$romB/metadata.json").readText()
        val battery = "saves_v2/$romB/battery.sav" to target.bytes(4096, 2)
        val run = "nuzlocke/$romB.json"
        source.nuzlocke(romB)
        target.nuzlocke(romB)
        val unquoted = record.replace("\"displayName\"", "displayName").toByteArray()
        val badUtf8 = record.replace("Beta", "Beta\u00ff").toByteArray(Charsets.ISO_8859_1)
        for (metadata in listOf(unquoted, badUtf8)) {
            // As if staged before contents were checked on receipt. The run is a valid conflict of the same game.
            target.file("cloud_restore_staging/pending.zip", target.archiveOf(
                battery, "saves_v2/$romB/metadata.json" to metadata, run to File(source.files, run).readBytes()
            ))
            val model = coordinator.uiModel()
            assertEquals(listOf(UnitKey(Kind.NUZLOCKE, romB)), model.conflicts.map { it.unit })
            for (message in listOf(model.replaceMessage, model.discardMessage)) {
                assertFalse(message, "Beta" in message)
                assertTrue(message, "Game ${romB.take(8)}" in message)
            }
        }
    }

    @Test fun replaceIsStaleOnceALeftoverTemporaryFileItWouldOverwriteChanged() {
        source.nuzlocke(romB)
        target.nuzlocke(romB)
        target.battery(romB, seed = 50)
        target.metadata(romA)
        restoreFromCloud()
        coordinator.importNonConflictingOnStartup()
        val paths = listOf("nuzlocke/$romB.json.tmp", "nuzlocke/$romB.json.bak", "saves_v2/$romB/battery.sav.tmp",
            "saves_v2/$romB/slot_1.state.tmp", "saves_v2/$romB/metadata.json.tmp")
        for (path in paths) {
            target.file(path, target.bytes(300, 1))
            val shown = coordinator.uiModel()
            assertEquals(2, shown.conflicts.size)
            target.file(path, target.bytes(300, 2)) // Same size and time.
            val before = live()
            assertTrue(path, coordinator.replaceConflicts(shown.conflicts).staleReview)
            assertEquals(path, DiscardResult.STALE_REVIEW, coordinator.discard(shown.discardToken))
            assertEquals(path, before, live())
        }
        assertEquals(2, coordinator.replaceConflicts(coordinator.uiModel().conflicts).imported)
    }

    @Test fun discardIsStaleOnceAnUnsupportedFileChangedBehindTheSameSizeAndTime() {
        target.file("saves/Old.sav", byteArrayOf(9))
        target.deviceRestore(1_650_000_000_000, "saves/Old.sav" to target.bytes(500, 1))
        val token = coordinator.uiModel().discardToken
        val staged = target.file("cloud_restore_staging/device_tree/saves/Old.sav", target.bytes(500, 2), 1_650_000_000_000)
        assertEquals(DiscardResult.STALE_REVIEW, coordinator.discard(token))
        assertArrayEquals(target.bytes(500, 2), staged.readBytes())
        assertEquals(DiscardResult.DISCARDED, discard())
    }

    @Test fun stateForAFreeSlotIsAddedWithoutTouchingTheBatterySave() {
        val local = target.battery(romA, seed = 40).readBytes()
        target.cloudRestore(target.archiveOf("saves_v2/$romA/slot_1.state" to byteArrayOf(3, 4)))
        val model = coordinator.uiModel()
        assertEquals("Add", model.replaceAction)
        assertTrue("keeps your current battery save unchanged" in model.replaceMessage)
        assertEquals(Outcome(imported = 1), coordinator.replaceConflicts(model.conflicts))
        assertArrayEquals(local, battery(romA).readBytes())
        assertArrayEquals(byteArrayOf(3, 4), File(target.files, "saves_v2/$romA/slot_1.state").readBytes())
        assertFalse(bak(romA).exists() || File(target.files, "saves_v2/$romA/resume_barrier").exists())
        assertNull(target.bootState(romA))
    }

    @Test fun discardNamesTheCloudAndTheTransferredCopyOfTheSameGame() {
        target.battery(romB, seed = 50)
        target.cloudRestore(target.archiveOf("saves_v2/$romB/battery.sav" to target.bytes(4096, 2)))
        target.deviceRestore(1_650_000_000_000, "saves_v2/$romB/battery.sav" to target.bytes(4096, 7))
        val message = coordinator.uiModel().discardMessage
        assertTrue(message, message.startsWith("2 restored items"))
        for (origin in listOf("cloud backup", "device transfer")) assertTrue(message, "• Game ${romB.take(8)}, from $origin" in message)
    }

    @Test fun discardIsStaleOnceMoreWasStagedOrTheLocalSaveIsGone() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        var token = coordinator.uiModel().discardToken
        target.deviceRestore(1_650_000_000_000, "saves_v2/$romB/battery.sav" to target.bytes(4096, 7))
        val before = target.digests()
        assertEquals(DiscardResult.STALE_REVIEW, coordinator.discard(token))
        assertEquals(before, target.digests())
        // The staged copy has become the only one left.
        token = coordinator.uiModel().discardToken
        assertTrue(battery(romB).delete())
        assertEquals(DiscardResult.STALE_REVIEW, coordinator.discard(token))
        assertTrue(File(staging, "pending.zip").exists())
        assertEquals(DiscardResult.DISCARDED, discard())
        assertFalse(staging.exists())
    }

    @Test fun deeplyNestedStagedDataIsSetAsideAtStartupAndLaterRestoresWork() {
        // As if staged before contents were checked on receipt.
        val nested = "{\"a\":".repeat(5_000) + "1" + "}".repeat(5_000)
        val metadata = "{\"sha256\":\"$romA\",\"displayName\":\"Alpha\",\"x\":$nested}".toByteArray()
        target.file("cloud_restore_staging/pending.zip", target.archiveOf("saves_v2/$romA/metadata.json" to metadata))
        assertEquals(1, coordinator.importNonConflictingOnStartup().rejected)
        assertEquals(listOf("rejected.zip"), staging.list()!!.toList())
        assertTrue(live().isEmpty())
        assertEquals(Outcome(), coordinator.importNonConflictingOnStartup())
        restoreFromCloud()
        assertEquals(2, coordinator.importNonConflictingOnStartup().imported)
        assertArrayEquals(source.bytes(4096, 1), battery(romA).readBytes())
    }

    @Test fun identityRecordsWithoutASaveNeverStayPending() {
        target.battery(romB, seed = 50)
        target.metadata(romB, "Local name")
        val local = live()
        target.cloudRestore(target.archiveOf(*listOf(romA, romB).map { rom ->
            "saves_v2/$rom/metadata.json" to File(source.files, "saves_v2/$rom/metadata.json").readBytes()
        }.toTypedArray()))
        assertEquals(Outcome(imported = 2), coordinator.importNonConflictingOnStartup())
        assertFalse(staging.exists())
        assertEquals(local, live() - "saves_v2/$romA/metadata.json")
    }

    @Test fun statesWhoseSlotsAreTakenAreShownButNeverOfferedForReplacement() {
        val state = target.file("saves_v2/$romA/slot_1.state", byteArrayOf(1, 2))
        target.cloudRestore(target.archiveOf("saves_v2/$romA/slot_1.state" to byteArrayOf(3, 4)))
        assertEquals(Outcome(blocked = 1), coordinator.importNonConflictingOnStartup())
        var model = coordinator.uiModel()
        assertFalse(model.canReplace || model.canImport)
        assertTrue(model.canDiscard)
        assertTrue("slots are in use" in model.stagedLine!!)
        assertArrayEquals(byteArrayOf(1, 2), state.readBytes())
        // Once the slot is free the same copy can be used, and then nothing is left over.
        target.battery(romA, seed = 40)
        assertTrue(state.delete())
        model = coordinator.uiModel()
        assertTrue(model.canReplace)
        assertEquals(Outcome(imported = 1), coordinator.replaceConflicts(model.conflicts))
        assertArrayEquals(byteArrayOf(3, 4), state.readBytes())
        assertNull("a restored state must not roll back the local save", target.bootState(romA))
        assertFalse(staging.exists())
    }

    @Test fun recordedStatusHoldsNoTitlesPathsOrHashes() {
        target.battery(romB, seed = 50)
        restoreFromCloud()
        coordinator.importNonConflictingOnStartup()
        val raw = File(target.files, CloudBackupStatus.FILE_NAME).readText()
        for (secret in listOf(romA, romB, "Alpha", "Beta", "saves_v2", temp.root.path)) assertFalse(secret, secret in raw)
    }
}
