package com.dualdex.backup

import com.dualdex.emulator.storage.RomSaveMetadata
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.nuzlocke.NuzlockeStore
import java.io.File
import java.io.RandomAccessFile

/** Synthetic app-private storage under a temp folder. Contains no ROM or real save bytes. */
internal class BackupTestTree(root: File) {
    val files = File(root, "files").apply { mkdirs() }
    val prefs = File(root, "shared_prefs").apply { mkdirs() }
    val snapshot get() = File(files, QuotaBackupSelection.CLOUD_SNAPSHOT_PATH)
    val status get() = CloudBackupStatus(files)

    fun rom(index: Int): String = CloudBackupSnapshotCodec.sha256("rom-$index".toByteArray())

    fun bytes(size: Int, seed: Int): ByteArray = ByteArray(size) { (it * 31 + seed).toByte() }

    fun file(path: String, bytes: ByteArray, modified: Long = 1_700_000_000_000): File = File(files, path).apply {
        parentFile!!.mkdirs()
        writeBytes(bytes)
        setLastModified(modified)
    }

    fun sparse(path: String, size: Long): File = File(files, path).apply {
        parentFile!!.mkdirs()
        RandomAccessFile(this, "rw").use { it.setLength(size) }
    }

    fun battery(rom: String, seed: Int = 1, size: Int = 4096, modified: Long = 1_700_000_000_000) =
        file("saves_v2/$rom/battery.sav", bytes(size, seed), modified)

    fun metadata(rom: String, name: String = "Game") =
        file("saves_v2/$rom/metadata.json", RomSaveMetadata(rom, name, createdAt = 1, updatedAt = 1).toJson().toByteArray())

    fun nuzlocke(rom: String) = check(NuzlockeStore(File(files, "nuzlocke")).save(rom, NuzlockeRunState(rom, enabled = true)))

    fun preference(name: String, body: String) = File(prefs, name).writeText(
        "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n$body\n</map>\n"
    )

    fun legacyCatalog(rom: String) = preference(
        "dualdex_legacy_catalog.xml", "    <string name=\"assigned_${"c".repeat(64)}\">$rom</string>"
    )

    fun source(path: String, bytes: ByteArray, modified: Long = 1_700_000_000_000) =
        CloudBackupSnapshotCodec.Source(path, bytes.size.toLong(), modified) { bytes }

    /** Every regular file below the app storage with its content digest. */
    fun digests(root: File = files): Map<String, String> = root.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(root).path to CloudBackupSnapshotCodec.sha256(it.readBytes()) }
}
