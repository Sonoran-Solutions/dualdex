package com.dualdex.backup

import com.dualdex.backup.CloudBackupStatus.Event
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class CloudBackupStatusTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun recordNeverWritesThroughLinks() {
        val tree = BackupTestTree(temp.newFolder("app"))
        val battery = tree.battery(tree.rom(1))
        val saved = battery.readBytes()
        val link = File(tree.files, "${CloudBackupStatus.FILE_NAME}.tmp")
        Files.createSymbolicLink(link.toPath(), battery.toPath())
        tree.status.record(Event.CLOUD_PREPARED)
        assertArrayEquals(saved, battery.readBytes())
        assertEquals(Event.CLOUD_PREPARED, tree.status.last(restore = false)?.event)
        assertEquals(setOf("saves_v2", link.name, CloudBackupStatus.FILE_NAME), tree.files.list()!!.toSet())

        // The status file itself, and the storage root.
        val status = File(tree.files, CloudBackupStatus.FILE_NAME)
        Files.delete(status.toPath())
        Files.createSymbolicLink(status.toPath(), battery.toPath())
        tree.status.record(Event.CLOUD_FAILED)
        assertArrayEquals(saved, battery.readBytes())
        assertNull(tree.status.last(restore = false))
        val outside = temp.newFolder("outside")
        val root = File(temp.root, "linked")
        Files.createSymbolicLink(root.toPath(), outside.toPath())
        CloudBackupStatus(root).record(Event.CLOUD_FAILED)
        assertEquals(0, outside.list()!!.size)
    }
}
