package com.dualdex.emulator

import com.dualdex.emulator.RomSaveIntegrityTest.Companion.HASH_A
import com.dualdex.emulator.RomSaveIntegrityTest.Companion.SRAM_SIZE_128K
import com.dualdex.emulator.storage.SaveStateFiles
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files

class PreImportBatteryBackupTest {

    private lateinit var tempDir: File
    private lateinit var bridge: RomSaveIntegrityTest.TestCoreBridge
    private lateinit var ssm: SaveStateManager
    private val identity = RomIdentity.create(HASH_A, "Pokemon Emerald")

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("dualdex_pre_import_").toFile()
        bridge = RomSaveIntegrityTest.TestCoreBridge()
        ssm = SaveStateManager(customBaseDir = tempDir, coreBridge = bridge)
        ssm.setActiveGame(identity)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun firstImportCreatesNoPreImportBackup_subsequentImportsCreateBoundedBackups() {
        val romDir = ssm.getCanonicalRomDir(identity)
        val canonicalBattery = File(romDir, SaveStateFiles.BATTERY)

        // 1. First import when no canonical battery.sav exists -> no pre-import backup created.
        val payload1 = ByteArray(SRAM_SIZE_128K) { 0x11 }
        assertTrue(ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(payload1)).success)
        assertArrayEquals(payload1, canonicalBattery.readBytes())
        assertEquals(
            0,
            romDir.listFiles { f -> SaveStateManager.isPreImportBatteryBackupName(f.name) }?.size ?: 0
        )

        // 2. Second import -> creates pre-import backup with payload1, updates canonical to payload2,
        // and preserves .bak with payload1.
        val payload2 = ByteArray(SRAM_SIZE_128K) { 0x22 }
        val outcome2 = ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(payload2))
        assertTrue(outcome2.success)
        assertTrue(outcome2.userMessage!!.contains("backed up", ignoreCase = true))
        assertArrayEquals(payload2, canonicalBattery.readBytes())
        assertArrayEquals(payload1, File(romDir, "${SaveStateFiles.BATTERY}.bak").readBytes())

        val backupsAfter2 = romDir.listFiles { f -> SaveStateManager.isPreImportBatteryBackupName(f.name) }.orEmpty()
        assertEquals(1, backupsAfter2.size)
        assertArrayEquals(payload1, backupsAfter2[0].readBytes())

        // 3. Import 3 more times -> retention cap keeps at most MAX_PRE_IMPORT_BACKUPS (3) newest backups.
        for (i in 3..5) {
            val payload = ByteArray(SRAM_SIZE_128K) { i.toByte() }
            assertTrue(ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(payload)).success)
        }
        val backupsAfter5 = romDir.listFiles { f -> SaveStateManager.isPreImportBatteryBackupName(f.name) }.orEmpty()
        assertEquals(SaveStateManager.MAX_PRE_IMPORT_BACKUPS, backupsAfter5.size)
        val expectedLatestPreImportBytes = setOf(0x22.toByte(), 3.toByte(), 4.toByte())
        assertEquals(expectedLatestPreImportBytes, backupsAfter5.map { it.readBytes()[0] }.toSet())
    }

    @Test
    fun failedPreImportBackupAbortsSafelyWithoutMutatingCanonicalOrLiveSram() {
        val romDir = ssm.getCanonicalRomDir(identity)
        val canonicalBattery = File(romDir, SaveStateFiles.BATTERY)
        val prior = ByteArray(SRAM_SIZE_128K) { 0x4A }
        canonicalBattery.writeBytes(prior)
        bridge.currentSramBytes = prior.copyOf()

        // Make ROM directory read-only so pre-import backup write fails.
        romDir.setWritable(false)
        try {
            val candidate = ByteArray(SRAM_SIZE_128K) { 0x7B }
            val outcome = ssm.importBatterySaveDetailed(identity, ByteArrayInputStream(candidate))
            assertFalse(outcome.success)
            assertArrayEquals(prior, canonicalBattery.readBytes())
            assertArrayEquals(prior, bridge.currentSramBytes)
        } finally {
            romDir.setWritable(true)
        }
    }
}
