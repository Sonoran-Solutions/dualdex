package com.dualdex.backup

import com.dualdex.emulator.storage.SaveStateFiles
import com.dualdex.system.SystemDescriptor

/**
 * Pure policy for Android backup: which transport gets what, which paths may enter a cloud
 * snapshot, and which of them fit the quota. No Android or filesystem access.
 */
object QuotaBackupSelection {
    const val MAX_PAYLOAD_BYTES = 20L * 1024 * 1024
    const val CONTAINER_RESERVE_BYTES = 256L * 1024
    const val DEFAULT_BUDGET_BYTES = MAX_PAYLOAD_BYTES - CONTAINER_RESERVE_BYTES
    const val MAX_ENTRIES = 4096

    const val CLOUD_SNAPSHOT_DIR = "cloud_backup"
    const val CLOUD_SNAPSHOT_PATH = "$CLOUD_SNAPSHOT_DIR/dualdex-snapshot-v1.zip"
    const val LEGACY_CATALOG_FILE = "dualdex_legacy_catalog.xml"
    const val LEGACY_CATALOG_PATH = "sharedpref/$LEGACY_CATALOG_FILE"

    /** Declaration order is packing priority. [maxEntryBytes] bounds both backup and restore reads. */
    enum class Category(val tier: Int, val maxEntryBytes: Int) {
        CANONICAL_BATTERY(1, SystemDescriptor.all().maxOf { it.maxSaveBytes }.toInt()),
        SAVE_METADATA(1, 256 * 1024),
        NUZLOCKE(1, 1024 * 1024),
        LEGACY_ASSIGNMENTS(1, 1024 * 1024),
        STATE(2, 8 * 1024 * 1024)
    }

    enum class Verdict { SUCCESS, PARTIAL, REFUSAL }
    enum class BackupRoute { CLOUD_SNAPSHOT, DEVICE_TRANSFER, REFUSAL }
    enum class RestoreRoute { STAGE_CLOUD_SNAPSHOT, FULL_TREE, REJECT }

    /** What a snapshot-relative path is; [romSha256] is null only for the legacy-assignment file. */
    data class PathClass(val category: Category, val romSha256: String?)

    data class Candidate(
        val relativePath: String,
        val sizeBytes: Long,
        val modifiedAtMillis: Long,
        val integrityValid: Boolean = true
    ) {
        val pathClass: PathClass? = classify(relativePath)
    }

    data class Result(
        val selected: List<Candidate>,
        val excluded: Map<Candidate, String>,
        val selectedBytes: Long,
        val coveredRomIdentities: Set<String>,
        val unprotectedRomIdentities: Set<String>,
        val inventoryComplete: Boolean,
        val budgetExceeded: Boolean,
        /** Battery saves and metadata alone outnumber [MAX_ENTRIES], so no archive could hold them. */
        val entryLimitExceeded: Boolean,
        val verdict: Verdict
    )

    /**
     * The complete snapshot path grammar. Anything else (ROMs, other preferences, sidecars,
     * thumbnails, recovery copies, traversal, absolute or Windows paths) is null.
     */
    fun classify(relativePath: String): PathClass? {
        if (relativePath == LEGACY_CATALOG_PATH) return PathClass(Category.LEGACY_ASSIGNMENTS, null)
        NUZLOCKE_PATH.matchEntire(relativePath)?.let {
            return PathClass(Category.NUZLOCKE, it.groupValues[1])
        }
        val (rom, name) = SAVE_PATH.matchEntire(relativePath)?.destructured ?: return null
        return when {
            name == SaveStateFiles.BATTERY -> PathClass(Category.CANONICAL_BATTERY, rom)
            name == METADATA_FILE -> PathClass(Category.SAVE_METADATA, rom)
            SaveStateFiles.isResumeStateName(name) -> PathClass(Category.STATE, rom)
            else -> null
        }
    }

    /** Largest archive allowed for [reportedQuotaBytes]: 80% of the quota, never above 20 MiB. */
    fun archiveLimitFor(reportedQuotaBytes: Long?): Long {
        val usableQuota = reportedQuotaBytes?.takeIf { it > 0 }?.let { quota ->
            quota / 5 * 4 + quota % 5 * 4 / 5
        } ?: MAX_PAYLOAD_BYTES
        return minOf(MAX_PAYLOAD_BYTES, usableQuota)
    }

    fun budgetFor(reportedQuotaBytes: Long?): Long =
        (archiveLimitFor(reportedQuotaBytes) - CONTAINER_RESERVE_BYTES).coerceAtLeast(0)

    fun dispatch(clientSideEncryption: Boolean, deviceToDeviceTransfer: Boolean): BackupRoute = when {
        deviceToDeviceTransfer -> BackupRoute.DEVICE_TRANSFER
        clientSideEncryption -> BackupRoute.CLOUD_SNAPSHOT
        else -> BackupRoute.REFUSAL
    }

    /** On API 28–34 restore callbacks lack transport flags; the unique archive path identifies cloud payloads. */
    fun routeRestore(relativePath: String): RestoreRoute = when {
        !isSafeRelativePath(relativePath) -> RestoreRoute.REJECT
        relativePath == CLOUD_SNAPSHOT_PATH -> RestoreRoute.STAGE_CLOUD_SNAPSHOT
        relativePath.substringBefore('/') in SAVE_ROOTS || relativePath == LEGACY_CATALOG_PATH -> RestoreRoute.FULL_TREE
        else -> RestoreRoute.REJECT
    }

    fun isSafeRelativePath(path: String): Boolean = path.isNotBlank() && '\\' !in path && '\u0000' !in path &&
        path.split('/').none { it.isBlank() || it == "." || it == ".." }

    /**
     * Packs candidates into [budgetBytes] in strict priority order.
     *
     * - Battery saves and their metadata are one unit: if they do not all fit the budget and
     *   [MAX_ENTRIES], nothing is selected ([Verdict.REFUSAL]) rather than silently dropping one ROM's only save.
     * - The remaining Tier 1 records follow, then states newest first. A record that does not fit
     *   is skipped and later, smaller ones are still considered.
     * - An invalid record is excluded and reported; it never blocks the other ROMs, because a refused
     *   backup can delete the previous cloud copy (docs/BACKUP_REFUSAL_ISSUE_194_ANALYSIS.md).
     *
     * [entryOverheadBytes] is charged per record for ZIP headers and its manifest line.
     */
    fun select(
        candidates: List<Candidate>,
        inventoryComplete: Boolean,
        budgetBytes: Long = DEFAULT_BUDGET_BYTES,
        entryOverheadBytes: Long = 0
    ): Result {
        require(budgetBytes >= 0) { "budget must not be negative" }
        val exclusions = linkedMapOf<Candidate, String>()
        val duplicates = candidates.groupingBy { it.relativePath }.eachCount().filterValues { it > 1 }.keys
        val valid = candidates.filter { candidate ->
            val reason = invalidReason(candidate)
                ?: "duplicate source record".takeIf { candidate.relativePath in duplicates }
            if (reason != null) exclusions[candidate] = reason
            reason == null
        }.sortedWith(PACKING_ORDER)

        fun batteryOwners(records: Collection<Candidate>) = records.mapNotNull { it.pathClass }
            .filter { it.category == Category.CANONICAL_BATTERY }.mapNotNull { it.romSha256 }.toSortedSet()

        val discovered = batteryOwners(candidates)
        val (essential, optional) = valid.partition {
            it.pathClass?.category == Category.CANONICAL_BATTERY || it.pathClass?.category == Category.SAVE_METADATA
        }
        fun cost(candidate: Candidate) = candidate.sizeBytes + entryOverheadBytes
        val essentialCost = essential.sumOf(::cost)
        val tooMany = essential.size > MAX_ENTRIES
        if (!inventoryComplete || essentialCost > budgetBytes || tooMany) {
            val reason = if (tooMany) "essential collection exceeds the entry limit" else "essential collection refused as a whole"
            valid.forEach { exclusions[it] = reason }
            return Result(
                emptyList(), exclusions, 0, emptySet(), discovered, inventoryComplete,
                essentialCost > budgetBytes, tooMany, Verdict.REFUSAL
            )
        }

        val selected = essential.toMutableList()
        var remaining = budgetBytes - essentialCost
        for (candidate in optional) {
            when {
                selected.size >= MAX_ENTRIES -> exclusions[candidate] = "entry limit reached"
                cost(candidate) > remaining -> exclusions[candidate] = "does not fit the remaining budget"
                else -> {
                    selected += candidate
                    remaining -= cost(candidate)
                }
            }
        }
        val covered = batteryOwners(selected)
        return Result(
            selected, exclusions, selected.sumOf { it.sizeBytes }, covered, discovered - covered, true, false, false,
            if (exclusions.isEmpty()) Verdict.SUCCESS else Verdict.PARTIAL
        )
    }

    private fun invalidReason(candidate: Candidate): String? {
        val pathClass = candidate.pathClass ?: return "path is not allowlisted for cloud snapshots"
        return when {
            candidate.sizeBytes !in 1..pathClass.category.maxEntryBytes -> "invalid file size"
            !candidate.integrityValid -> "integrity check failed"
            else -> null
        }
    }

    /** Category priority; only Tier 2 then prefers the most recent file. The path makes the order total. */
    private val PACKING_ORDER = compareBy<Candidate> { it.pathClass?.category?.ordinal }
        .thenByDescending { if (it.pathClass?.category?.tier == 2) it.modifiedAtMillis else 0L }
        .thenBy { it.relativePath }

    const val METADATA_FILE = "metadata.json"
    private val SAVE_ROOTS = setOf("saves_v2", "saves", "saves_fallback")
    private val SAVE_PATH = Regex("saves_v2/([0-9a-f]{64})/([A-Za-z0-9_.]+)")
    private val NUZLOCKE_PATH = Regex("nuzlocke/([0-9a-f]{64})\\.json")
}
