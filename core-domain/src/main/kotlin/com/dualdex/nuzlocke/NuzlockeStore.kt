package com.dualdex.nuzlocke

import com.dualdex.json.JsonDepthGuard
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/** Marks the filesystem seam that tests use to inject faults. Production code must not opt in. */
@RequiresOptIn("Test-only: production code must use NuzlockeStore(baseDir).", RequiresOptIn.Level.ERROR)
@Target(AnnotationTarget.CLASS, AnnotationTarget.CONSTRUCTOR)
@Retention(AnnotationRetention.BINARY)
annotation class NuzlockeStoreTestApi

/**
 * Persists per-ROM [NuzlockeRunState] JSON files under [baseDir]`/<romSha256>.json`
 * using strict canonical SHA-256 validation, fsync'd write-to-temp + atomic rename +
 * parent-directory fsync, and fail-closed rejection on mismatched or corrupt files.
 * Writes to the same ROM are serialized across stores sharing the canonical directory.
 */
@OptIn(NuzlockeStoreTestApi::class)
class NuzlockeStore @NuzlockeStoreTestApi constructor(
    private val baseDir: File,
    private val fileOps: FileOps
) {
    constructor(baseDir: File) : this(baseDir, DefaultFileOps)

    @NuzlockeStoreTestApi
    interface FileOps {
        fun forceFile(channel: FileChannel)
        fun atomicMove(source: Path, target: Path)
        fun forceDir(dir: Path)
    }

    @NuzlockeStoreTestApi
    object DefaultFileOps : FileOps {
        override fun forceFile(channel: FileChannel) {
            channel.force(true)
        }

        override fun atomicMove(source: Path, target: Path) {
            Files.move(
                source,
                target,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        }

        override fun forceDir(dir: Path) {
            FileChannel.open(dir, StandardOpenOption.READ).use { dirChannel ->
                dirChannel.force(true)
            }
        }
    }

    val directory: File get() = baseDir

    /** Identifies the directory across stores that spell its path differently. */
    val canonicalDirectory: File by lazy {
        runCatching { baseDir.canonicalFile }.getOrElse { baseDir.absoluteFile }
    }

    /**
     * Held by every write, and by a caller that has to check a file and replace it in one step. It is
     * held across disk I/O, so take it last: no other lock may be acquired while holding it.
     */
    internal fun writeLock(canonicalRomSha256: String): Any =
        writeLocks.computeIfAbsent(File(canonicalDirectory, "$canonicalRomSha256.json")) { Any() }

    fun fileForRom(romSha256: String): File? {
        val canonical = canonicalSha256(romSha256) ?: return null
        return File(baseDir, "$canonical.json")
    }

    /**
     * Loads and validates the persisted state for [romSha256]. Returns `null` if the ROM hash is
     * invalid, the file is missing/corrupt, or the embedded `romSha256` does not match [romSha256].
     */
    fun loadOrNull(romSha256: String): NuzlockeRunState? {
        val bytes = runCatching { readBytes(romSha256) }.getOrNull() ?: return null
        return parseOrNull(romSha256, bytes)
    }

    /** Validates [bytes], the content of the file of [romSha256], as [loadOrNull] does. */
    internal fun parseOrNull(romSha256: String, bytes: ByteArray): NuzlockeRunState? = try {
        decode(bytes.toString(StandardCharsets.UTF_8), expectedRomSha256 = romSha256)
    } catch (_: Exception) {
        null
    }

    fun load(romSha256: String): NuzlockeRunState {
        val canonical = canonicalSha256(romSha256) ?: return NuzlockeRunState(romSha256 = romSha256)
        return loadOrNull(canonical) ?: NuzlockeRunState(romSha256 = canonical)
    }

    /** The exact content of the file of [romSha256], or `null` if there is none. */
    @Throws(IOException::class)
    fun readBytes(romSha256: String): ByteArray? =
        fileForRom(romSha256)?.takeIf { it.exists() }?.readBytes()

    /**
     * Atomically writes [state] strictly to the destination bound by [expectedRomSha256].
     * Refuses if [expectedRomSha256] or `state.romSha256` is not a valid canonical SHA-256 or if
     * they do not match. Never swallows fsync errors and never falls back to a non-atomic move.
     *
     * [onReplaced] gets the bytes written as soon as they are the content of the file. The save can
     * still fail after that, when the directory cannot be synced.
     */
    fun saveResult(
        expectedRomSha256: String,
        state: NuzlockeRunState,
        onReplaced: (ByteArray) -> Unit = {}
    ): Result<Unit> {
        val canonicalExpected = canonicalSha256(expectedRomSha256)
            ?: return Result.failure(IllegalArgumentException("Invalid target ROM SHA-256"))
        val canonicalState = canonicalSha256(state.romSha256)
            ?: return Result.failure(IllegalArgumentException("Invalid state ROM SHA-256"))
        if (canonicalState != canonicalExpected) {
            return Result.failure(
                IllegalArgumentException(
                    "State ROM SHA-256 mismatch: expected $canonicalExpected, got $canonicalState"
                )
            )
        }

        val canonicalStateObj = if (state.romSha256 == canonicalExpected) {
            state
        } else {
            state.copy(romSha256 = canonicalExpected)
        }

        synchronized(writeLock(canonicalExpected)) {
            val target = File(baseDir, "$canonicalExpected.json")
            var tmp: Path? = null
            return try {
                if (!baseDir.exists() && !baseDir.mkdirs() && !baseDir.isDirectory) {
                    return Result.failure(IOException("Unable to create Nuzlocke directory: $baseDir"))
                }
                if (!baseDir.isDirectory) {
                    return Result.failure(IOException("Nuzlocke path is not a directory: $baseDir"))
                }
                val payload = encode(canonicalStateObj).toByteArray(StandardCharsets.UTF_8)
                // A unique, exclusively created name: a restore or another store instance may be
                // writing this ROM's file too, and must never share a temp file with this write.
                val staged = Files.createTempFile(baseDir.toPath(), "${target.name}.", ".tmp").also { tmp = it }
                FileChannel.open(staged, StandardOpenOption.WRITE).use { channel ->
                    val buffer = ByteBuffer.wrap(payload)
                    while (buffer.hasRemaining()) {
                        channel.write(buffer)
                    }
                    fileOps.forceFile(channel)
                }
                fileOps.atomicMove(staged, target.toPath())
                onReplaced(payload)
                fileOps.forceDir(baseDir.toPath())
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                tmp?.let { runCatching { Files.deleteIfExists(it) } }
            }
        }
    }

    fun save(expectedRomSha256: String, state: NuzlockeRunState): Boolean =
        saveResult(expectedRomSha256, state).isSuccess

    fun encode(state: NuzlockeRunState): String {
        val root = JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("romSha256", state.romSha256)
            put("enabled", state.enabled)
            put("dupesClause", state.dupesClause)
            if (state.levelCap != null) {
                put("levelCap", state.levelCap)
            } else {
                put("levelCap", JSONObject.NULL)
            }
            put("levelCapMode", state.levelCapMode.name)
            put("preset", state.preset.name)
            state.manualBadges?.let { put("manualBadges", it) }
            state.capTableId?.let { put("capTableId", it) }
            put("encounters", JSONArray().apply {
                for (enc in state.encounters.values) {
                    put(JSONObject().apply {
                        put("areaKey", enc.areaKey)
                        put("areaName", enc.areaName)
                        put("speciesId", enc.speciesId)
                        put("speciesName", enc.speciesName)
                        put("level", enc.level)
                        put("outcome", enc.outcome.name)
                        put("recordedAtMs", enc.recordedAtMs)
                    })
                }
            })
            put("fallen", JSONArray().apply {
                for (mon in state.fallen.values) {
                    put(JSONObject().apply {
                        put("monKey", mon.monKey)
                        put("speciesId", mon.speciesId)
                        put("speciesName", mon.speciesName)
                        put("nickname", mon.nickname)
                        put("level", mon.level)
                        put("areaName", mon.areaName)
                        put("fallenAtMs", mon.fallenAtMs)
                    })
                }
            })
        }
        return root.toString(2)
    }

    fun decode(raw: String, expectedRomSha256: String): NuzlockeRunState? {
        val canonicalExpected = canonicalSha256(expectedRomSha256) ?: return null
        if (!JsonDepthGuard.isSafe(raw)) return null
        val root = JSONObject(raw)
        if (root.has("schemaVersion") && root.optInt("schemaVersion", -1) != SCHEMA_VERSION) {
            return null
        }
        val embeddedSha = canonicalSha256(root.optString("romSha256", "")) ?: return null
        if (embeddedSha != canonicalExpected) return null

        val enabled = root.optBoolean("enabled", false)
        val dupesClause = root.optBoolean("dupesClause", true)
        val levelCap = if (root.isNull("levelCap")) null else root.optInt("levelCap", 0).takeIf { it > 0 }

        val encounters = LinkedHashMap<String, AreaEncounter>()
        val encountersArr = root.optJSONArray("encounters")
        if (encountersArr != null) {
            for (i in 0 until encountersArr.length()) {
                val obj = encountersArr.optJSONObject(i) ?: continue
                val areaKey = obj.optString("areaKey", "")
                val speciesId = obj.optInt("speciesId", 0)
                if (areaKey.isBlank() || speciesId <= 0) continue
                val outcomeName = obj.optString("outcome", "")
                val outcome = EncounterOutcome.values().firstOrNull { it.name == outcomeName } ?: continue
                encounters[areaKey] = AreaEncounter(
                    areaKey = areaKey,
                    areaName = obj.optString("areaName", "Area $areaKey"),
                    speciesId = speciesId,
                    speciesName = obj.optString("speciesName", "#$speciesId"),
                    level = obj.optInt("level", 0).coerceAtLeast(0),
                    outcome = outcome,
                    recordedAtMs = obj.optLong("recordedAtMs", 0L)
                )
            }
        }

        val fallen = LinkedHashMap<String, FallenMon>()
        val fallenArr = root.optJSONArray("fallen")
        if (fallenArr != null) {
            for (i in 0 until fallenArr.length()) {
                val obj = fallenArr.optJSONObject(i) ?: continue
                val monKey = obj.optString("monKey", "")
                val speciesId = obj.optInt("speciesId", 0)
                if (monKey.isBlank() || speciesId <= 0) continue
                val speciesName = obj.optString("speciesName", "#$speciesId")
                fallen[monKey] = FallenMon(
                    monKey = monKey,
                    speciesId = speciesId,
                    speciesName = speciesName,
                    nickname = obj.optString("nickname", speciesName).ifBlank { speciesName },
                    level = obj.optInt("level", 0).coerceAtLeast(0),
                    areaName = obj.optString("areaName", "Unknown Area"),
                    fallenAtMs = obj.optLong("fallenAtMs", 0L)
                )
            }
        }

        // Added after schema 1 shipped: absent or unrecognised values take the model's defaults, so
        // files from older (and newer) builds keep loading.
        val base = NuzlockeRunState(
            romSha256 = canonicalExpected,
            enabled = enabled,
            dupesClause = dupesClause,
            levelCap = levelCap,
            encounters = encounters,
            fallen = fallen
        )
        val capMode = root.optString("levelCapMode", "")
        val preset = root.optString("preset", "")
        return base.copy(
            levelCapMode = LevelCapMode.values().firstOrNull { it.name == capMode } ?: base.levelCapMode,
            preset = NuzlockePreset.values().firstOrNull { it.name == preset } ?: base.preset,
            manualBadges = root.optInt("manualBadges", -1).takeIf { it in 0..GymCapTable.BADGES },
            capTableId = root.optString("capTableId", "").takeIf { it.isNotBlank() }
        )
    }

    companion object {
        private const val SCHEMA_VERSION = 1
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
        private val writeLocks = ConcurrentHashMap<File, Any>()
        private val ROOT_KEYS = setOf(
            "schemaVersion", "romSha256", "enabled", "dupesClause", "levelCap", "encounters", "fallen"
        )
        private val RUN_RULE_KEYS = setOf("levelCapMode", "preset")
        private val OPTIONAL_RUN_RULE_KEYS = setOf("manualBadges", "capTableId")
        private val ENCOUNTER_KEYS = setOf(
            "areaKey", "areaName", "speciesId", "speciesName", "level", "outcome", "recordedAtMs"
        )
        private val FALLEN_KEYS = setOf(
            "monKey", "speciesId", "speciesName", "nickname", "level", "areaName", "fallenAtMs"
        )

        /**
         * Whether [json] is a complete run for [expectedRomSha256], exactly as [encode] writes it.
         * [decode] is lenient so a damaged local file still opens; a run that enters a backup or
         * replaces another one must pass this instead. Older schema 1 files lack the run-rule
         * fields. Files with run rules must have both selectors and type-checked optional values.
         */
        fun validateStrictJson(json: String, expectedRomSha256: String): Boolean {
            val expected = canonicalSha256(expectedRomSha256) ?: return false
            // First, because `org.json` also parses text that is not JSON.
            if (!JsonDepthGuard.isStrict(json)) return false
            return try {
                val root = JSONObject(json)
                hasValidRootKeysAndRules(root) &&
                    root.get("schemaVersion") == SCHEMA_VERSION &&
                    root.get("romSha256") == expected &&
                    root.get("enabled") is Boolean &&
                    root.get("dupesClause") is Boolean &&
                    (root.isNull("levelCap") || root.isPositiveInt("levelCap")) &&
                    isValidList(root.get("encounters"), ENCOUNTER_KEYS, "areaKey", "recordedAtMs") { item ->
                        EncounterOutcome.values().any { it.name == item.get("outcome") }
                    } &&
                    isValidList(root.get("fallen"), FALLEN_KEYS, "monKey", "fallenAtMs") { it.get("nickname") is String }
            } catch (_: JSONException) {
                false
            }
        }

        private fun hasValidRootKeysAndRules(root: JSONObject): Boolean {
            val keys = root.keys().asSequence().toSet()
            if (keys == ROOT_KEYS) return true
            if (keys - OPTIONAL_RUN_RULE_KEYS != ROOT_KEYS + RUN_RULE_KEYS) return false
            return LevelCapMode.values().any { it.name == root.opt("levelCapMode") } &&
                NuzlockePreset.values().any { it.name == root.opt("preset") } &&
                (!root.has("manualBadges") || (root.opt("manualBadges") as? Int ?: -1) in 0..GymCapTable.BADGES) &&
                (!root.has("capTableId") || (root.opt("capTableId") as? String)?.isNotBlank() == true)
        }

        /** Checks the fields both record types share. [idKey] must be unique: [decode] keys its map by it. */
        private fun isValidList(
            value: Any,
            keys: Set<String>,
            idKey: String,
            timeKey: String,
            isValidRest: (JSONObject) -> Boolean
        ): Boolean {
            val array = value as? JSONArray ?: return false
            val ids = HashSet<String>()
            return (0 until array.length()).all { index ->
                val item = array.opt(index) as? JSONObject ?: return false
                val id = item.opt(idKey) as? String ?: return false
                val time = item.opt(timeKey)
                item.keys().asSequence().toSet() == keys && id.isNotBlank() && ids.add(id) &&
                    item.get("areaName") is String && item.get("speciesName") is String &&
                    item.isPositiveInt("speciesId") && (item.get("level") as? Int ?: -1) >= 0 &&
                    (time is Int || time is Long) && (time as Number).toLong() >= 0 && isValidRest(item)
            }
        }

        private fun JSONObject.isPositiveInt(key: String) = (get(key) as? Int ?: 0) > 0

        fun canonicalSha256(romSha256: String?): String? {
            val normalized = romSha256?.trim()?.lowercase() ?: return null
            return normalized.takeIf { SHA256_REGEX.matches(it) }
        }
    }
}
