package com.dualdex.emulator.storage

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Makes replacing a ROM's `battery.sav` with a restored one recoverable. Local states must be barred
 * from boot resume before the swap, but if the app dies in between, they still belong to the battery
 * save that is there and must become eligible again, or later resume writes would rotate them away.
 *
 * [begin] records what it is about to change, then bars the states. The caller swaps the battery
 * save and calls [finish]. [recover] settles an interrupted replacement by looking at which battery
 * save is in place. Call everything with `SaveStateManager.globalSaveLock` held.
 */
internal object BatteryReplaceJournal {
    const val FILE_NAME = "battery_replace.pending"
    private const val HEADER = "dualdex-battery-replace 1"
    private const val ABSENT = "absent"
    private val SHA256 = Regex("[0-9a-f]{64}")
    private val HEX_BYTES = Regex("([0-9a-f]{2})+")

    private data class Intent(
        val oldBatterySha256: String?,
        val targetBatterySha256: String,
        val priorBarrierMs: Long?,
        /** States from the future that get a `.no_autoload` marker they did not have. */
        val excludedStates: List<String>,
        /**
         * States whose `.bak` is from the future and loses the provenance record that makes it
         * eligible, with that record's exact bytes. A record that does not verify is left alone.
         */
        val removedProvenance: Map<String, ByteArray>
    ) {
        fun encode() = (
            listOf(HEADER, "old ${oldBatterySha256 ?: ABSENT}", "target $targetBatterySha256", "barrier ${priorBarrierMs ?: ABSENT}") +
                excludedStates.map { "excluded $it" } + removedProvenance.map { (name, bytes) -> "provenance $name ${toHex(bytes)}" }
            ).joinToString("\n", postfix = "\n")
    }

    /**
     * Bars every state now in [romDir], and its `.bak`, from boot resume. Those up to [nowMs] fall
     * behind `resume_barrier`. Later ones are marked one by one, because a barrier in the future
     * would also bar states created from now on.
     */
    @Throws(IOException::class)
    fun begin(romDir: File, targetBatterySha256: String, nowMs: Long) {
        val journal = File(romDir, FILE_NAME)
        if (exists(journal)) throw IOException("An earlier battery replacement is unresolved")
        val barrier = File(romDir, SaveStateFiles.RESUME_BARRIER)
        if (exists(barrier) && !isRegular(barrier)) throw IOException("Resume barrier is not a file")
        val battery = File(romDir, SaveStateFiles.BATTERY)
        val intent = Intent(
            oldBatterySha256 = if (exists(battery)) FileDigest.sha256(battery) else null,
            targetBatterySha256 = targetBatterySha256,
            priorBarrierMs = if (exists(barrier)) barrier.lastModified() else null,
            excludedStates = SaveStateFiles.allResumeStateNames.filter {
                val state = File(romDir, it)
                state.lastModified() > nowMs && !AtomicSaveFile.isAutoLoadExcluded(state)
            },
            removedProvenance = SaveStateFiles.allResumeStateNames.filter {
                File(romDir, "$it.bak").lastModified() > nowMs && AtomicSaveFile.hasVerifiedBackup(File(romDir, it))
            }.associateWith { AtomicSaveFile.backupProvenanceFile(File(romDir, it)).readBytes() }
        )
        writeDurably(journal, intent.encode())
        for (name in intent.excludedStates) writeDurably(AtomicSaveFile.autoLoadExcludedFile(File(romDir, name)), "excluded\n")
        for (name in intent.removedProvenance.keys) Files.deleteIfExists(AtomicSaveFile.backupProvenanceFile(File(romDir, name)).toPath())
        writeDurably(barrier, nowMs.toString(), nowMs)
    }

    /** The new battery save is in place and verified. */
    @Throws(IOException::class)
    fun finish(romDir: File) {
        syncDirectory(romDir) // The swap must be durable before the record of it goes away.
        Files.deleteIfExists(File(romDir, FILE_NAME).toPath())
        syncDirectory(romDir)
    }

    /**
     * Settles a replacement that never reached [finish]; does nothing when there is none. If the old
     * battery save is still in place, resume eligibility goes back to exactly what it was. Otherwise
     * the states stay barred. Safe to repeat. False when it could not be settled and is still pending.
     */
    fun recover(romDir: File): Boolean {
        val journal = File(romDir, FILE_NAME)
        return try {
            if (!exists(journal)) return true
            if (Files.isSymbolicLink(romDir.toPath()) || !isRegular(journal)) return false
            // Written atomically, so an unreadable record is not a torn write. Protect the battery save.
            decode(journal.readText())?.let { if (!isSwapped(romDir, it)) rollBack(romDir, it) }
            finish(romDir)
            true
        } catch (_: IOException) {
            false
        }
    }

    private fun isSwapped(romDir: File, intent: Intent): Boolean {
        val battery = File(romDir, SaveStateFiles.BATTERY)
        // A missing file is a swap that broke off; its `.bak` is the old save.
        if (!exists(battery)) return false
        return when (FileDigest.sha256(battery)) {
            // Also when both are the same bytes: the restore is still pending and can be repeated.
            intent.oldBatterySha256 -> false
            intent.targetBatterySha256 -> true
            else -> true // Neither: something newer than the old states was written since.
        }
    }

    private fun rollBack(romDir: File, intent: Intent) {
        val barrier = File(romDir, SaveStateFiles.RESUME_BARRIER)
        if (intent.priorBarrierMs == null) {
            Files.deleteIfExists(barrier.toPath())
        } else {
            writeDurably(barrier, intent.priorBarrierMs.toString(), intent.priorBarrierMs)
        }
        for (name in intent.excludedStates) Files.deleteIfExists(AtomicSaveFile.autoLoadExcludedFile(File(romDir, name)).toPath())
        // Never rebuilt from the backup as it is now: that would vouch for a file nothing had verified.
        for ((name, bytes) in intent.removedProvenance) writeDurably(AtomicSaveFile.backupProvenanceFile(File(romDir, name)), bytes)
        syncDirectory(romDir)
    }

    private fun decode(text: String): Intent? {
        val lines = text.lines().filter { it.isNotEmpty() }
        if (lines.size < 4 || lines[0] != HEADER) return null
        fun value(index: Int, key: String) = lines[index].takeIf { it.startsWith("$key ") }?.substring(key.length + 1)
        val old = value(1, "old")?.takeIf { it == ABSENT || SHA256.matches(it) } ?: return null
        val target = value(2, "target")?.takeIf(SHA256::matches) ?: return null
        val barrier = value(3, "barrier") ?: return null
        val barrierMs = if (barrier == ABSENT) null else barrier.toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val excluded = ArrayList<String>()
        val provenance = LinkedHashMap<String, ByteArray>()
        for (parts in lines.drop(4).map { it.split(' ') }) {
            if (parts.size < 2 || !SaveStateFiles.isResumeStateName(parts[1])) return null
            when {
                parts[0] == "excluded" && parts.size == 2 -> excluded += parts[1]
                parts[0] == "provenance" && parts.size == 3 -> provenance[parts[1]] = fromHex(parts[2]) ?: return null
                else -> return null
            }
        }
        return Intent(old.takeIf { it != ABSENT }, target, barrierMs, excluded, provenance)
    }

    private fun toHex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun fromHex(hex: String): ByteArray? =
        if (!HEX_BYTES.matches(hex)) null else hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun exists(file: File) = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)
    private fun isRegular(file: File) = Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    /** Content and time are on disk before [file] appears under its name, and the name before this returns. */
    private fun writeDurably(file: File, content: String, modifiedAtMs: Long? = null) =
        writeDurably(file, content.toByteArray(Charsets.UTF_8), modifiedAtMs)

    private fun writeDurably(file: File, content: ByteArray, modifiedAtMs: Long? = null) {
        val directory = file.parentFile!!
        val temp = Files.createTempFile(directory.toPath(), "${file.name}.", ".tmp")
        try {
            FileChannel.open(temp, StandardOpenOption.WRITE).use { channel ->
                val bytes = ByteBuffer.wrap(content)
                while (bytes.hasRemaining()) channel.write(bytes)
                if (modifiedAtMs != null && !temp.toFile().setLastModified(modifiedAtMs)) throw IOException("Time could not be set")
                channel.force(true)
            }
            Files.move(temp, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
        syncDirectory(directory)
    }

    private fun syncDirectory(directory: File) =
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
}
