package com.dualdex.romhack

import android.content.Context
import android.util.Log
import com.dualdex.pokemon.VanillaMonIconSpec
import com.dualdex.system.SystemId
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

class ProfileValidationException(
    val errors: List<ProfileSchemaValidator.ValidationError>
) : IllegalArgumentException(
    errors.joinToString("; ") { "[${it.profileId ?: "<unknown>"}:${it.field}] ${it.code}: ${it.message}" }
)

data class ProfileLoadFailure(
    val source: String,
    val errors: List<ProfileSchemaValidator.ValidationError>
)

data class ValidatedCatalogResult(
    val profiles: List<RomHackProfile>,
    val failures: List<ProfileLoadFailure>
)

object ProfileLoader {

    private const val TAG = "ProfileLoader"

    fun loadProfilesFromAssets(context: Context): List<RomHackProfile> {
        val result = loadProfilesFromAssetsValidated(context)
        for (failure in result.failures) {
            val summary = failure.errors.joinToString("; ") { "[${it.field}] ${it.code}: ${it.message}" }
            Log.e(TAG, "Rejected invalid ROM profile '${failure.source}': $summary")
        }
        return result.profiles
    }

    fun loadProfilesFromAssetsValidated(context: Context): ValidatedCatalogResult {
        val namedEntries = linkedMapOf<String, String>()
        val readFailures = mutableListOf<ProfileLoadFailure>()
        try {
            val assetManager = context.assets
            val files = (assetManager.list("profiles") ?: emptyArray())
                .filter { it.endsWith(".json") }
                .sorted()
            for (filename in files) {
                try {
                    val jsonStr = assetManager.open("profiles/$filename").bufferedReader().use { it.readText() }
                    namedEntries[filename] = jsonStr
                } catch (e: Exception) {
                    readFailures.add(
                        ProfileLoadFailure(
                            source = filename,
                            errors = listOf(
                                ProfileSchemaValidator.ValidationError(
                                    profileId = null,
                                    field = "<io>",
                                    code = "ASSET_READ_FAILED",
                                    message = e.message ?: "Failed to read profile asset"
                                )
                            )
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enumerate profile assets: ${e.message}", e)
            readFailures.add(
                ProfileLoadFailure(
                    source = "profiles",
                    errors = listOf(
                        ProfileSchemaValidator.ValidationError(
                            profileId = null,
                            field = "<io>",
                            code = "ASSET_LIST_FAILED",
                            message = e.message ?: "Failed to list profile assets"
                        )
                    )
                )
            )
            return ValidatedCatalogResult(profiles = emptyList(), failures = readFailures)
        }

        val catalogResult = loadAllProfilesValidated(namedEntries)
        return ValidatedCatalogResult(
            profiles = catalogResult.profiles,
            failures = readFailures + catalogResult.failures
        )
    }

    fun loadAllProfiles(profilesDir: File): List<RomHackProfile> =
        loadAllProfilesValidated(profilesDir).profiles

    fun loadAllProfilesValidated(profilesDir: File): ValidatedCatalogResult {
        if (!profilesDir.isDirectory) {
            return ValidatedCatalogResult(
                profiles = emptyList(),
                failures = listOf(
                    ProfileLoadFailure(
                        source = profilesDir.path,
                        errors = listOf(
                            ProfileSchemaValidator.ValidationError(
                                profileId = null,
                                field = "<io>",
                                code = "MISSING_PROFILES_DIR",
                                message = "Profiles directory does not exist: ${profilesDir.path}"
                            )
                        )
                    )
                )
            )
        }

        val files = profilesDir.listFiles { file -> file.isFile && file.extension == "json" }
            ?.sortedBy { it.name }
            .orEmpty()
        val namedEntries = linkedMapOf<String, String>()
        for (file in files) {
            namedEntries[file.name] = file.readText()
        }
        return loadAllProfilesValidated(namedEntries)
    }

    fun loadAllProfiles(namedJsonEntries: Map<String, String>): List<RomHackProfile> =
        loadAllProfilesValidated(namedJsonEntries).profiles

    /**
     * Parses and validates a catalog of raw profile JSON documents fail-closed.
     *
     * Any profile failing JSON parsing, schema validation, or catalog-level uniqueness/hash
     * collision checks is rejected and recorded in [ValidatedCatalogResult.failures]; it is never
     * admitted to [ValidatedCatalogResult.profiles] and never replaced with a fallback profile.
     */
    fun loadAllProfilesValidated(namedJsonEntries: Map<String, String>): ValidatedCatalogResult {
        val candidates = mutableListOf<Pair<String, RomHackProfile>>()
        val failures = mutableListOf<ProfileLoadFailure>()

        for ((source, jsonStr) in namedJsonEntries.toSortedMap()) {
            when (val validation = ProfileSchemaValidator.validateRawProfileJson(jsonStr, requireSchemaVersion = true)) {
                is ProfileSchemaValidator.ValidationResult.Invalid -> {
                    failures.add(ProfileLoadFailure(source = source, errors = validation.errors))
                }
                is ProfileSchemaValidator.ValidationResult.Valid -> {
                    try {
                        val profile = parseProfileInternal(JSONObject(jsonStr), requireSchemaVersion = true)
                        candidates.add(source to profile)
                    } catch (e: Exception) {
                        failures.add(
                            ProfileLoadFailure(
                                source = source,
                                errors = listOf(
                                    ProfileSchemaValidator.ValidationError(
                                        profileId = null,
                                        field = "<root>",
                                        code = "PARSE_FAILED",
                                        message = e.message ?: "Failed to parse profile JSON"
                                    )
                                )
                            )
                        )
                    }
                }
            }
        }

        val idCounts = candidates.groupingBy { it.second.id }.eachCount()
        val hashOwners = linkedMapOf<String, MutableSet<String>>()
        for ((source, profile) in candidates) {
            for (hash in profile.sha256Hashes) {
                hashOwners.getOrPut(hash.lowercase()) { linkedSetOf() }.add("${profile.id}@$source")
            }
        }
        val collidingHashes = hashOwners.filterValues { it.size > 1 }.keys

        val admitted = mutableListOf<RomHackProfile>()
        for ((source, profile) in candidates) {
            val collisionErrors = mutableListOf<ProfileSchemaValidator.ValidationError>()
            if ((idCounts[profile.id] ?: 0) > 1) {
                collisionErrors.add(
                    ProfileSchemaValidator.ValidationError(
                        profileId = profile.id,
                        field = "id",
                        code = "DUPLICATE_PROFILE_ID",
                        message = "Duplicate profile id '${profile.id}' in catalog"
                    )
                )
            }
            val matchedCollidingHashes = profile.sha256Hashes.filter { it.lowercase() in collidingHashes }
            for (collidingHash in matchedCollidingHashes) {
                collisionErrors.add(
                    ProfileSchemaValidator.ValidationError(
                        profileId = profile.id,
                        field = "sha256Hashes",
                        code = "COLLIDING_SHA256",
                        message = "SHA-256 hash '$collidingHash' collides across multiple profiles"
                    )
                )
            }
            if (collisionErrors.isEmpty()) {
                admitted.add(profile)
            } else {
                failures.add(ProfileLoadFailure(source = source, errors = collisionErrors))
            }
        }

        if (admitted.isNotEmpty()) {
            val finalCheck = ProfileSchemaValidator.validateCatalog(admitted)
            if (finalCheck is ProfileSchemaValidator.ValidationResult.Invalid) {
                failures.add(ProfileLoadFailure(source = "<catalog>", errors = finalCheck.errors))
                return ValidatedCatalogResult(profiles = emptyList(), failures = failures)
            }
        }

        return ValidatedCatalogResult(profiles = admitted, failures = failures)
    }

    /**
     * Parses a single profile JSON string.
     *
     * Existing synthetic unit-test fixtures that omit `schemaVersion` or pin-hashes remain
     * compatible when called with default parameters (`requireSchemaVersion = false`,
     * `validate = false`). Call [parseValidatedProfile] or pass `validate = true` (and
     * `requireSchemaVersion = true`) for strict fail-closed validation.
     */
    @JvmOverloads
    fun parseProfile(
        jsonStr: String,
        requireSchemaVersion: Boolean = false,
        validate: Boolean = false
    ): RomHackProfile {
        if (validate) {
            val result = ProfileSchemaValidator.validateRawProfileJson(
                jsonStr,
                requireSchemaVersion = requireSchemaVersion
            )
            if (result is ProfileSchemaValidator.ValidationResult.Invalid) {
                throw ProfileValidationException(result.errors)
            }
        }
        val json = JSONObject(jsonStr)
        return parseProfileInternal(json, requireSchemaVersion = requireSchemaVersion)
    }

    fun parseValidatedProfile(jsonStr: String): RomHackProfile =
        parseProfile(jsonStr, requireSchemaVersion = true, validate = true)

    internal fun parseProfileInternal(
        json: JSONObject,
        requireSchemaVersion: Boolean
    ): RomHackProfile {
        val schemaVersion = parseSchemaVersion(json, requireSchemaVersion)
        val id = json.getString("id")
        val name = json.getString("name")
        val baseGame = json.getString("baseGame")
        val gameId = json.optInt("gameId", 0)
        val developer = json.optString("developer", "")
        val engine = json.optString("engine", "Vanilla")
        val hasEvs = json.optBoolean("hasEvs", true)
        val hasIvs = json.optBoolean("hasIvs", true)
        val hasPhysSpecSplit = json.optBoolean("hasPhysSpecSplit", false)
        val steelResistsGhostDark = json.optBoolean("steelResistsGhostDark", true)
        val cfruOffsets = json.optBoolean("cfruOffsets", false)
        val playerPartyOffset = json.optLong("playerPartyOffset", 0L)
        val enemyPartyOffset = json.optLong("enemyPartyOffset", 0L)
        val docsUrl = if (json.has("docsUrl") && !json.isNull("docsUrl")) json.getString("docsUrl") else null

        val headerTitles = mutableListOf<String>()
        val headerArray = json.optJSONArray("headerTitles") ?: JSONArray()
        for (i in 0 until headerArray.length()) {
            headerTitles.add(headerArray.getString(i))
        }

        val gameCodes = mutableListOf<String>()
        val gameCodeArray = json.optJSONArray("gameCodes") ?: JSONArray()
        for (i in 0 until gameCodeArray.length()) {
            gameCodes.add(gameCodeArray.getString(i))
        }

        val systemKey = json.optString("systemId", SystemId.GBA.id)
        val system = SystemId.entries.firstOrNull { it.id == systemKey }
            ?: throw IllegalArgumentException("Unknown systemId '$systemKey'")

        val sha256Hashes = mutableListOf<String>()
        val hashArray = json.optJSONArray("sha256Hashes") ?: JSONArray()
        for (i in 0 until hashArray.length()) {
            sha256Hashes.add(hashArray.getString(i).lowercase())
        }

        val customSpecies = mutableMapOf<Int, SpeciesOverride>()
        val speciesObj = json.optJSONObject("customSpecies")
        if (speciesObj != null) {
            val keys = speciesObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val sId = key.toIntOrNull() ?: continue
                val sData = speciesObj.getJSONObject(key)
                val sOverride = SpeciesOverride(
                    name = sData.getString("name"),
                    type1 = sData.getString("type1"),
                    type2 = if (sData.has("type2") && !sData.isNull("type2")) sData.getString("type2") else null,
                    hp = sData.optInt("hp", 70),
                    atk = sData.optInt("atk", 70),
                    def = sData.optInt("def", 70),
                    spa = sData.optInt("spa", 70),
                    spd = sData.optInt("spd", 70),
                    spe = sData.optInt("spe", 70)
                )
                customSpecies[sId] = sOverride
            }
        }

        return RomHackProfile(
            id = id,
            name = name,
            baseGame = baseGame,
            gameId = gameId,
            developer = developer,
            engine = engine,
            hasEvs = hasEvs,
            hasIvs = hasIvs,
            hasPhysSpecSplit = hasPhysSpecSplit,
            steelResistsGhostDark = steelResistsGhostDark,
            cfruOffsets = cfruOffsets,
            playerPartyOffset = playerPartyOffset,
            enemyPartyOffset = enemyPartyOffset,
            docsUrl = docsUrl,
            headerTitles = headerTitles,
            sha256Hashes = sha256Hashes,
            customSpecies = customSpecies,
            isVerified = json.optBoolean("isVerified", false),
            interactiveControlsVerified = json.optBoolean("interactiveControlsVerified", false),
            memoryLayoutVerified = json.optBoolean("memoryLayoutVerified", false),
            // Absent means false: a profile that does not assert this may not read battle state.
            battleStateReadVerified = json.optBoolean("battleStateReadVerified", false),
            battleUiVerified = json.optBoolean("battleUiVerified", false),
            commandCursorVerified = json.optBoolean("commandCursorVerified", false),
            moveCursorVerified = json.optBoolean("moveCursorVerified", false),
            partyCursorVerified = json.optBoolean("partyCursorVerified", false),
            moveSelectionVerified = json.optBoolean("moveSelectionVerified", false),
            partySwitchVerified = json.optBoolean("partySwitchVerified", false),
            partyActionMenuVerified = json.optBoolean("partyActionMenuVerified", false),
            gameDataPackId = if (json.has("gameDataPackId") && !json.isNull("gameDataPackId")) json.getString("gameDataPackId") else null,
            iconTables = parseIconTables(json.optJSONObject("iconTables")),
            schemaVersion = schemaVersion,
            system = system,
            gameCodes = gameCodes
        )
    }

    private fun parseIconTables(tables: JSONObject?): Map<String, VanillaMonIconSpec> {
        if (tables == null) return emptyMap()
        return tables.keys().asSequence().associateWith { sha256 ->
            val table = tables.getJSONObject(sha256)
            VanillaMonIconSpec(
                iconPtrTableGba = table.getLong("iconPointerTable"),
                paletteIndexTableGba = table.getLong("paletteIndexTable"),
                paletteTableGba = table.getLong("paletteTable"),
                speciesCount = table.getInt("speciesCount"),
                paletteCount = table.optInt("paletteCount", 6),
                paletteTableUsesSpritePaletteStruct = table.optBoolean("paletteTableHasPointers", true),
                frameCount = table.optInt("frameCount", 2),
                iconDataLz77 = table.optBoolean("lz77", false),
                unownFormBaseId = if (table.has("unownFormBase")) table.getInt("unownFormBase") else null
            )
        }
    }

    private fun parseSchemaVersion(json: JSONObject, requireSchemaVersion: Boolean): Int {
        if (!json.has("schemaVersion") || json.isNull("schemaVersion")) {
            if (requireSchemaVersion) {
                throw ProfileValidationException(
                    listOf(
                        ProfileSchemaValidator.ValidationError(
                            profileId = (json.opt("id") as? String)?.takeIf { it.isNotBlank() },
                            field = "schemaVersion",
                            code = "MISSING_SCHEMA_VERSION",
                            message = "Missing required schemaVersion field"
                        )
                    )
                )
            }
            return RomHackProfile.CURRENT_SCHEMA_VERSION
        }
        val raw = json.opt("schemaVersion")
        return when (raw) {
            is Int -> raw
            is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else {
                throw JSONException("schemaVersion out of Int range: $raw")
            }
            else -> throw JSONException("schemaVersion must be an integer")
        }
    }
}
