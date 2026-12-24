package com.dualdex.emulator.storage

import android.content.Context
import android.util.Log
import com.dualdex.emulator.RomIdentity
import java.io.File
import java.util.Locale

enum class MigrationResult {
    SUCCESS,
    SUCCESS_SOURCE_CLEANUP_FAILED,
    FAILURE;

    val isSuccess: Boolean
        get() = this == SUCCESS || this == SUCCESS_SOURCE_CLEANUP_FAILED
}

open class LegacySaveCatalog(
    private val context: Context? = null,
    private val customLegacyDir: File? = null,
    private val customFallbackDir: File? = null
) {

    private val memoryAssignments = mutableMapOf<String, String>()
    private val prefs by lazy {
        context?.getSharedPreferences("dualdex_legacy_catalog", Context.MODE_PRIVATE)
    }

    private val legacyDir: File
        get() = customLegacyDir ?: File(context?.filesDir, "saves")

    private val fallbackDir: File
        get() = customFallbackDir ?: File(context?.filesDir, "saves_fallback")

    /**
     * Scan available legacy save files and generate suggestions without mutating or claiming them.
     */
    fun discoverCandidates(): List<LegacyCandidate> {
        val candidates = mutableListOf<LegacyCandidate>()
        val seenSources = mutableSetOf<String>()

        // 1. Scan app-internal legacy dir (filesDir/saves)
        if (legacyDir.exists() && legacyDir.isDirectory) {
            val files = legacyDir.listFiles { f ->
                f.isFile && f.length() > 0L &&
                    !AtomicSaveFile.isInternalSidecarName(f.name) &&
                    !f.name.endsWith(".migrated.bak") &&
                    !f.name.endsWith(".orig.bak") &&
                    (f.name.endsWith(".sav") || f.name.endsWith(".state"))
            } ?: emptyArray()

            for (file in files) {
                if (seenSources.add(file.absolutePath)) {
                    val candidate = parseCandidate(file)
                    candidates.add(candidate)
                }
            }
        }

        // 2. Scan legacy staged folders in saves_fallback
        if (fallbackDir.exists() && fallbackDir.isDirectory) {
            val legacySubdirs = fallbackDir.listFiles { f ->
                f.isDirectory && f.name.startsWith("legacy_")
            } ?: emptyArray()

            for (dir in legacySubdirs) {
                val base = dir.name.removePrefix("legacy_")
                val files = dir.listFiles { f ->
                    f.isFile && f.length() > 0L &&
                        !AtomicSaveFile.isInternalSidecarName(f.name) &&
                        !f.name.endsWith(".migrated.bak") &&
                        !f.name.endsWith(".orig.bak")
                } ?: emptyArray()

                for (file in files) {
                    if (seenSources.add(file.absolutePath)) {
                        candidates.add(
                            LegacyCandidate(
                                sourceFile = file,
                                baseName = base,
                                suggestedTitle = base.replace('_', ' '),
                                targetFileName = file.name,
                                sizeBytes = file.length(),
                                isAssigned = isSourceAssigned(file),
                                assignedRomHash = getAssignedRomHash(file)
                            )
                        )
                    }
                }
            }
        }

        return candidates
    }

    private fun parseCandidate(file: File): LegacyCandidate {
        val name = file.name
        val baseName = when {
            name.endsWith(".sav") -> name.removeSuffix(".sav")
            name.contains("_slot_") -> name.substringBefore("_slot_")
            name.endsWith("_quicksave.state") -> name.removeSuffix("_quicksave.state")
            name.endsWith(".state") -> name.removeSuffix(".state")
            else -> name.substringBeforeLast(".")
        }

        val targetFileName = when {
            name.endsWith(".sav") -> "battery.sav"
            name.contains("_slot_") -> "slot_${name.substringAfter("_slot_")}"
            name.endsWith("_quicksave.state") -> "quicksave.state"
            else -> name
        }

        val suggestedTitle = if (baseName.equals("current_game", ignoreCase = true)) {
            "Unlabeled Save (current_game)"
        } else {
            baseName.replace('_', ' ')
        }

        return LegacyCandidate(
            sourceFile = file,
            baseName = baseName,
            suggestedTitle = suggestedTitle,
            targetFileName = targetFileName,
            sizeBytes = file.length(),
            isAssigned = isSourceAssigned(file),
            assignedRomHash = getAssignedRomHash(file)
        )
    }

    /**
     * Score a legacy candidate against a given ROM identity and active profile title.
     * Produces heuristic match suggestions (0 to 100) ONLY. Never automatically moves or claims files.
     */
    fun scoreCandidate(
        candidate: LegacyCandidate,
        identity: RomIdentity,
        profileTitle: String?
    ): Int {
        val baseNorm = normalizeName(candidate.baseName)
        val idNorm = normalizeName(identity.displayName)
        val profileNorm = normalizeName(profileTitle ?: "")

        // Exact match against ROM display title
        if (baseNorm.isNotEmpty() && baseNorm == idNorm) return 100

        // Substring / partial title match
        if (baseNorm.isNotEmpty() && (idNorm.contains(baseNorm) || baseNorm.contains(idNorm))) return 85

        // Match against detected profile title
        if (profileNorm.isNotEmpty() && (profileNorm == baseNorm || profileNorm.contains(baseNorm))) return 80

        // Never auto-match "current_game" to any specific ROM
        if (candidate.baseName.equals("current_game", ignoreCase = true)) return 10

        return 0
    }

    fun isSuggestedMatch(candidate: LegacyCandidate, identity: RomIdentity, profileName: String? = null): Boolean {
        return scoreCandidate(candidate, identity, profileName) >= 50
    }

    private fun normalizeName(name: String): String {
        return name.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]"), "")
            .trim()
    }

    fun isFuzzyMatch(fileName: String, gameTitle: String, profileName: String?): Boolean {
        val baseNorm = normalizeName(File(fileName).nameWithoutExtension)
        if (baseNorm.equals("currentgame", ignoreCase = true)) return false

        val titleNorm = normalizeName(gameTitle)
        val profileNorm = normalizeName(profileName ?: "")

        return (titleNorm.isNotEmpty() && (titleNorm.contains(baseNorm) || baseNorm.contains(titleNorm))) ||
            (profileNorm.isNotEmpty() && (profileNorm.contains(baseNorm) || baseNorm.contains(profileNorm)))
    }

    fun getSourceKey(file: File): String {
        val normPath = file.canonicalPath.lowercase(Locale.ROOT)
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(normPath.toByteArray(Charsets.UTF_8))
        return "assigned_" + hash.joinToString("") { "%02x".format(it) }
    }

    open fun isSourceAssigned(file: File): Boolean {
        val key = getSourceKey(file)
        return memoryAssignments.containsKey(key) || prefs?.contains(key) == true
    }

    open fun getAssignedRomHash(file: File): String? {
        val key = getSourceKey(file)
        return memoryAssignments[key] ?: prefs?.getString(key, null)
    }

    /**
     * Explicitly migrate a legacy candidate to a target canonical directory.
     * Fails closed: only marks source migrated after destination commit succeeds and is verified.
     * Reports SUCCESS_SOURCE_CLEANUP_FAILED if destination commit succeeds but source marking fails.
     */
    open fun assignCandidateToRom(
        candidate: LegacyCandidate,
        targetRomIdentity: RomIdentity,
        canonicalDir: File
    ): MigrationResult {
        if (!targetRomIdentity.isValid) {
            Log.e(TAG, "Cannot migrate to invalid target ROM identity")
            return MigrationResult.FAILURE
        }

        val source = candidate.sourceFile
        if (AtomicSaveFile.isInternalSidecarName(source.name) ||
            AtomicSaveFile.isInternalSidecarName(candidate.targetFileName)
        ) {
            Log.e(TAG, "Refusing to assign internal sidecar file: ${source.name} -> ${candidate.targetFileName}")
            return MigrationResult.FAILURE
        }
        // Checked before the backups beside the source are written, which must not lead elsewhere either.
        val linked = listOf(source, File(source.parentFile, "${source.name}.orig.bak"), File(source.parentFile, "${source.name}.migrated.bak"))
            .firstOrNull(AtomicSaveFile::isReachedThroughLink)
        if (linked != null) {
            Log.e(TAG, "Refusing to migrate ${source.name}: ${linked.name} is reached through a symbolic link")
            return MigrationResult.FAILURE
        }
        if (!source.exists() || source.length() == 0L) {
            Log.e(TAG, "Source legacy file does not exist: ${source.absolutePath}")
            return MigrationResult.FAILURE
        }

        // Check if already claimed by a different ROM hash
        val currentAssignedHash = getAssignedRomHash(source)
        if (currentAssignedHash != null && !currentAssignedHash.equals(targetRomIdentity.sha256, ignoreCase = true)) {
            Log.e(TAG, "Source ${source.name} is already assigned to ROM $currentAssignedHash, rejecting silent overwrite to ${targetRomIdentity.sha256}")
            return MigrationResult.FAILURE
        }

        val targetFile = File(canonicalDir, candidate.targetFileName)
        val expectedSize = source.length()

        // 1. Preserve legacy backup before mutating anything (fail-closed if backup cannot be written)
        val origBak = File(source.parentFile, "${source.name}.orig.bak")
        if (!origBak.exists() || !origBak.isFile || origBak.length() != expectedSize) {
            val backupOk = try {
                source.copyTo(origBak, overwrite = true)
                origBak.exists() && origBak.isFile && origBak.length() == expectedSize
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create .orig.bak for ${source.name}: ${e.message}")
                false
            }
            if (!backupOk) {
                Log.e(TAG, "Legacy migration aborted: failed to create durable .orig.bak for ${source.name}")
                return MigrationResult.FAILURE
            }
        }

        // 2. Create durable copy in canonical store using AtomicSaveFile (preserving explicit-only exclusion
        // and source timestamp provenance for state, battery, and resume_barrier files)
        val sourceExcluded = AtomicSaveFile.isAutoLoadExcluded(source)
        val isFreshnessAnchor = candidate.targetFileName == SaveStateFiles.BATTERY ||
            candidate.targetFileName == SaveStateFiles.RESUME_BARRIER
        val committed = AtomicSaveFile.copyFromStaging(
            stagingFile = source,
            targetFile = targetFile,
            markAutoLoadExcluded = sourceExcluded,
            preserveSourceTimestampForAutoLoad = candidate.targetFileName.endsWith(".state"),
            preserveSourceTimestamp = isFreshnessAnchor
        )
        if (!committed || !targetFile.exists() || targetFile.length() != expectedSize) {
            Log.e(TAG, "Failed to commit legacy candidate ${source.name} to canonical destination ${targetFile.absolutePath}")
            return MigrationResult.FAILURE
        }

        // 3. Record association
        val key = getSourceKey(source)
        memoryAssignments[key] = targetRomIdentity.sha256
        prefs?.edit()?.putString(key, targetRomIdentity.sha256)?.apply()

        // 4. Mark legacy source as migrated only AFTER successful destination verification
        val migratedFile = File(source.parentFile, "${source.name}.migrated.bak")
        var cleanupSuccess = try {
            source.renameTo(migratedFile)
        } catch (e: Exception) {
            false
        }
        if (!cleanupSuccess && source.exists()) {
            try {
                source.copyTo(migratedFile, overwrite = true)
                cleanupSuccess = source.delete()
            } catch (e: Exception) {
                Log.w(TAG, "Could not copy/delete source to .migrated.bak: ${e.message}")
                cleanupSuccess = false
            }
        }

        if (!cleanupSuccess) {
            Log.w(TAG, "Migration destination committed, but source cleanup to .migrated.bak failed for ${source.name}")
            return MigrationResult.SUCCESS_SOURCE_CLEANUP_FAILED
        }

        Log.i(TAG, "Successfully migrated legacy save ${source.name} to ${targetFile.absolutePath}")
        return MigrationResult.SUCCESS
    }

    companion object {
        private const val TAG = "LegacySaveCatalog"
    }
}
