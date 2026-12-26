package com.dualdex.romhack

import com.dualdex.system.SystemId
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI

/**
 * Pure-JVM, deterministic, fail-closed schema and trust-invariant validator for [RomHackProfile]
 * definitions and profile catalogs.
 */
object ProfileSchemaValidator {

    val ID_SLUG_REGEX: Regex = Regex("^[a-z0-9_]+$")
    val SHA256_HEX_REGEX: Regex = Regex("^[0-9a-f]{64}$")
    val NDS_GAME_CODE_REGEX: Regex = Regex("^[A-Z0-9]{4}$")

    val EWRAM_RANGE: LongRange = 0x02000000L..0x0203FFFFL
    val IWRAM_RANGE: LongRange = 0x03000000L..0x03007FFFL
    val ROM_RANGE: LongRange = 0x08000000L..0x09FFFFFFL

    private val BOOLEAN_FIELDS = listOf(
        "hasEvs",
        "hasIvs",
        "hasPhysSpecSplit",
        "steelResistsGhostDark",
        "cfruOffsets",
        "isVerified",
        "interactiveControlsVerified",
        "memoryLayoutVerified",
        "battleStateReadVerified",
        "battleUiVerified",
        "commandCursorVerified",
        "moveCursorVerified",
        "partyCursorVerified",
        "moveSelectionVerified",
        "partySwitchVerified",
        "partyActionMenuVerified"
    )

    /** Address fields of an `iconTables` entry and the alignment each needs. */
    private val ICON_TABLE_ADDRESSES = mapOf("iconPointerTable" to 4L, "paletteIndexTable" to 1L, "paletteTable" to 4L)
    private val ICON_TABLE_COUNTS = mapOf(
        "speciesCount" to 1..4096,
        "paletteCount" to 1..16,
        "frameCount" to 1..2,
        "unownFormBase" to 1..4096
    )
    private val ICON_TABLE_FLAGS = listOf("paletteTableHasPointers", "lz77")

    data class ValidationError(
        val profileId: String?,
        val field: String,
        val code: String,
        val message: String
    )

    sealed class ValidationResult {
        abstract val isValid: Boolean
        abstract val errors: List<ValidationError>

        data object Valid : ValidationResult() {
            override val isValid: Boolean = true
            override val errors: List<ValidationError> = emptyList()
        }

        data class Invalid(override val errors: List<ValidationError>) : ValidationResult() {
            override val isValid: Boolean = false
        }
    }

    fun isValidGbaAddressOrUnset(offset: Long): Boolean =
        offset == 0L || offset in EWRAM_RANGE || offset in IWRAM_RANGE || offset in ROM_RANGE

    fun isValidHttpsUrl(url: String): Boolean {
        if (url.isBlank()) return false
        if (url.any { it.isWhitespace() || it.code < 0x20 }) return false
        if (!url.startsWith("https://")) return false
        return try {
            val uri = URI(url)
            uri.scheme == "https" && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Validates a raw profile JSON string, checking JSON types, required fields, schemaVersion,
     * raw hash casing/uniqueness, and all [RomHackProfile] invariants.
     */
    fun validateRawProfileJson(
        rawJson: String,
        requireSchemaVersion: Boolean = true
    ): ValidationResult {
        val errors = mutableListOf<ValidationError>()
        val json = parseJsonObjectStrict(rawJson, errors)
            ?: return ValidationResult.Invalid(errors)

        val profileId = (json.opt("id") as? String)?.takeIf { it.isNotBlank() }
        validateRawJsonObject(json, profileId, requireSchemaVersion, errors)
        if (errors.isNotEmpty()) {
            return ValidationResult.Invalid(errors)
        }

        val profile = try {
            ProfileLoader.parseProfileInternal(json, requireSchemaVersion = requireSchemaVersion)
        } catch (e: Exception) {
            errors.add(
                ValidationError(
                    profileId = profileId,
                    field = "<root>",
                    code = "PARSE_FAILED",
                    message = e.message ?: "Failed to parse profile JSON"
                )
            )
            return ValidationResult.Invalid(errors)
        }

        validateProfileModel(profile, errors)
        return toResult(errors)
    }

    /**
     * Validates a parsed [RomHackProfile] and optionally its [rawJson] representation.
     */
    fun validateProfile(
        profile: RomHackProfile,
        rawJson: String? = null,
        requireSchemaVersion: Boolean = (rawJson != null)
    ): ValidationResult {
        val errors = mutableListOf<ValidationError>()
        if (rawJson != null) {
            val json = parseJsonObjectStrict(rawJson, errors, fallbackProfileId = profile.id.takeIf { it.isNotBlank() })
            if (json != null) {
                validateRawJsonObject(json, profile.id.takeIf { it.isNotBlank() }, requireSchemaVersion, errors)
            }
        }
        validateProfileModel(profile, errors)
        return toResult(errors.distinct())
    }

    /**
     * Validates every profile in [profiles] as well as catalog-level uniqueness invariants
     * (no duplicate profile IDs and no colliding SHA-256 hashes across different profiles).
     */
    fun validateCatalog(profiles: List<RomHackProfile>): ValidationResult {
        val errors = mutableListOf<ValidationError>()

        for (profile in profiles) {
            validateProfileModel(profile, errors)
        }

        val byId = profiles
            .filter { it.id.isNotBlank() }
            .groupBy { it.id }
        for ((id, matching) in byId) {
            if (matching.size > 1) {
                errors.add(
                    ValidationError(
                        profileId = id,
                        field = "id",
                        code = "DUPLICATE_PROFILE_ID",
                        message = "Duplicate profile id '$id' appears ${matching.size} times in catalog"
                    )
                )
            }
        }

        val hashOwners = linkedMapOf<String, MutableList<String>>()
        for (profile in profiles) {
            val ownerId = profile.id.ifBlank { "<blank>" }
            for (hash in profile.sha256Hashes) {
                if (hash.isBlank()) continue
                val normalized = hash.lowercase()
                hashOwners.getOrPut(normalized) { mutableListOf() }.add(ownerId)
            }
        }
        for ((hash, owners) in hashOwners) {
            val distinctOwners = owners.distinct()
            if (distinctOwners.size > 1) {
                errors.add(
                    ValidationError(
                        profileId = distinctOwners.joinToString(","),
                        field = "sha256Hashes",
                        code = "COLLIDING_SHA256",
                        message = "SHA-256 hash '$hash' collides across profiles: ${distinctOwners.joinToString(", ")}"
                    )
                )
            }
        }

        return toResult(errors.distinct())
    }

    private fun parseJsonObjectStrict(
        rawJson: String,
        errors: MutableList<ValidationError>,
        fallbackProfileId: String? = null
    ): JSONObject? {
        if (rawJson.isBlank()) {
            errors.add(
                ValidationError(
                    profileId = fallbackProfileId,
                    field = "<root>",
                    code = "MALFORMED_JSON",
                    message = "Profile JSON is blank"
                )
            )
            return null
        }
        return try {
            val tokener = JSONTokener(rawJson)
            val root = tokener.nextValue()
            if (root !is JSONObject) {
                errors.add(
                    ValidationError(
                        profileId = fallbackProfileId,
                        field = "<root>",
                        code = "INVALID_ROOT_TYPE",
                        message = "Profile JSON root must be an object"
                    )
                )
                return null
            }
            if (tokener.nextClean() != '\u0000') {
                errors.add(
                    ValidationError(
                        profileId = fallbackProfileId,
                        field = "<root>",
                        code = "MALFORMED_JSON",
                        message = "Unexpected trailing characters after JSON object"
                    )
                )
                return null
            }
            root
        } catch (e: JSONException) {
            errors.add(
                ValidationError(
                    profileId = fallbackProfileId,
                    field = "<root>",
                    code = "MALFORMED_JSON",
                    message = e.message ?: "Malformed JSON"
                )
            )
            null
        }
    }

    private fun validateRawJsonObject(
        json: JSONObject,
        profileId: String?,
        requireSchemaVersion: Boolean,
        errors: MutableList<ValidationError>
    ) {
        if (!json.has("schemaVersion") || json.isNull("schemaVersion")) {
            if (requireSchemaVersion) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "schemaVersion",
                        code = "MISSING_SCHEMA_VERSION",
                        message = "Missing required schemaVersion field"
                    )
                )
            }
        } else {
            val rawVersion = json.opt("schemaVersion")
            val parsedVersion = asExactInt(rawVersion)
            if (parsedVersion == null) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "schemaVersion",
                        code = "INVALID_SCHEMA_VERSION_TYPE",
                        message = "schemaVersion must be an integer"
                    )
                )
            } else if (parsedVersion != RomHackProfile.CURRENT_SCHEMA_VERSION) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "schemaVersion",
                        code = "UNSUPPORTED_SCHEMA_VERSION",
                        message = "Unsupported schemaVersion $parsedVersion (expected ${RomHackProfile.CURRENT_SCHEMA_VERSION})"
                    )
                )
            }
        }

        for (requiredField in listOf("id", "name", "baseGame")) {
            if (!json.has(requiredField) || json.isNull(requiredField)) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = requiredField,
                        code = "MISSING_REQUIRED_FIELD",
                        message = "Missing required field '$requiredField'"
                    )
                )
            } else if (json.opt(requiredField) !is String) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = requiredField,
                        code = "INVALID_FIELD_TYPE",
                        message = "Field '$requiredField' must be a string"
                    )
                )
            }
        }

        for (optionalStringField in listOf("developer", "engine", "docsUrl", "gameDataPackId")) {
            if (json.has(optionalStringField) && !json.isNull(optionalStringField)) {
                if (json.opt(optionalStringField) !is String) {
                    errors.add(
                        ValidationError(
                            profileId = profileId,
                            field = optionalStringField,
                            code = "INVALID_FIELD_TYPE",
                            message = "Field '$optionalStringField' must be a string or null"
                        )
                    )
                }
            } else if (optionalStringField == "engine" && json.has("engine") && json.isNull("engine")) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "engine",
                        code = "BLANK_ENGINE",
                        message = "Field 'engine' must not be null"
                    )
                )
            }
        }

        if (json.has("gameId")) {
            if (json.isNull("gameId") || asExactInt(json.opt("gameId")) == null) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "gameId",
                        code = "INVALID_FIELD_TYPE",
                        message = "Field 'gameId' must be an integer"
                    )
                )
            }
        }

        for (offsetField in listOf("playerPartyOffset", "enemyPartyOffset")) {
            if (json.has(offsetField)) {
                val raw = json.opt(offsetField)
                val parsed = if (json.isNull(offsetField)) null else asExactLong(raw)
                if (parsed == null) {
                    errors.add(
                        ValidationError(
                            profileId = profileId,
                            field = offsetField,
                            code = "INVALID_FIELD_TYPE",
                            message = "Field '$offsetField' must be an integer"
                        )
                    )
                }
            }
        }

        for (boolField in BOOLEAN_FIELDS) {
            if (json.has(boolField) && (json.isNull(boolField) || json.opt(boolField) !is Boolean)) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = boolField,
                        code = "INVALID_FIELD_TYPE",
                        message = "Field '$boolField' must be a boolean"
                    )
                )
            }
        }

        if (json.has("headerTitles") && !json.isNull("headerTitles")) {
            val arr = json.opt("headerTitles")
            if (arr !is JSONArray) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "headerTitles",
                        code = "INVALID_FIELD_TYPE",
                        message = "Field 'headerTitles' must be an array of strings"
                    )
                )
            } else {
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    if (item !is String || item.isBlank()) {
                        errors.add(
                            ValidationError(
                                profileId = profileId,
                                field = "headerTitles[$i]",
                                code = "INVALID_HEADER_TITLE",
                                message = "headerTitles[$i] must be a non-blank string"
                            )
                        )
                    }
                }
            }
        }

        if (json.has("systemId")) {
            val rawSystem = json.opt("systemId")
            if (SystemId.entries.none { it.id == rawSystem }) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "systemId",
                        code = "INVALID_SYSTEM_ID",
                        message = "Field 'systemId' must be one of ${SystemId.entries.joinToString { it.id }}"
                    )
                )
            }
        }

        if (json.has("gameCodes")) {
            val arr = json.opt("gameCodes")
            if (arr !is JSONArray || (0 until arr.length()).any { arr.opt(it) !is String }) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "gameCodes",
                        code = "INVALID_FIELD_TYPE",
                        message = "Field 'gameCodes' must be an array of strings"
                    )
                )
            }
        }

        if (json.has("sha256Hashes") && !json.isNull("sha256Hashes")) {
            val arr = json.opt("sha256Hashes")
            if (arr !is JSONArray) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "sha256Hashes",
                        code = "INVALID_FIELD_TYPE",
                        message = "Field 'sha256Hashes' must be an array of SHA-256 hex strings"
                    )
                )
            } else {
                val seen = HashSet<String>()
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    if (item !is String || !SHA256_HEX_REGEX.matches(item)) {
                        errors.add(
                            ValidationError(
                                profileId = profileId,
                                field = "sha256Hashes[$i]",
                                code = "INVALID_SHA256_FORMAT",
                                message = "sha256Hashes[$i] must be an exact 64-character lowercase hex SHA-256 string"
                            )
                        )
                    } else if (!seen.add(item)) {
                        errors.add(
                            ValidationError(
                                profileId = profileId,
                                field = "sha256Hashes[$i]",
                                code = "DUPLICATE_SHA256",
                                message = "Duplicate SHA-256 hash '$item' within profile"
                            )
                        )
                    }
                }
            }
        }

        if (json.has("iconTables") && !json.isNull("iconTables")) {
            validateRawIconTables(json.opt("iconTables"), profileId, errors)
        }

        if (json.has("customSpecies") && !json.isNull("customSpecies")) {
            val speciesObj = json.opt("customSpecies")
            if (speciesObj !is JSONObject) {
                errors.add(
                    ValidationError(
                        profileId = profileId,
                        field = "customSpecies",
                        code = "INVALID_FIELD_TYPE",
                        message = "Field 'customSpecies' must be an object"
                    )
                )
            } else {
                val keys = speciesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val speciesId = key.toIntOrNull()
                    if (speciesId == null || speciesId <= 0) {
                        errors.add(
                            ValidationError(
                                profileId = profileId,
                                field = "customSpecies.$key",
                                code = "INVALID_CUSTOM_SPECIES_ID",
                                message = "customSpecies key '$key' must be a positive integer"
                            )
                        )
                        continue
                    }
                    val entry = speciesObj.opt(key)
                    if (entry !is JSONObject) {
                        errors.add(
                            ValidationError(
                                profileId = profileId,
                                field = "customSpecies.$key",
                                code = "INVALID_FIELD_TYPE",
                                message = "customSpecies.$key must be an object"
                            )
                        )
                        continue
                    }
                    val sName = entry.opt("name")
                    val sType1 = entry.opt("type1")
                    if (sName !is String || sName.isBlank()) {
                        errors.add(
                            ValidationError(
                                profileId = profileId,
                                field = "customSpecies.$key.name",
                                code = "INVALID_CUSTOM_SPECIES_FIELD",
                                message = "customSpecies.$key.name must be a non-blank string"
                            )
                        )
                    }
                    if (sType1 !is String || sType1.isBlank()) {
                        errors.add(
                            ValidationError(
                                profileId = profileId,
                                field = "customSpecies.$key.type1",
                                code = "INVALID_CUSTOM_SPECIES_FIELD",
                                message = "customSpecies.$key.type1 must be a non-blank string"
                            )
                        )
                    }
                    if (entry.has("type2") && !entry.isNull("type2")) {
                        val sType2 = entry.opt("type2")
                        if (sType2 !is String || sType2.isBlank()) {
                            errors.add(
                                ValidationError(
                                    profileId = profileId,
                                    field = "customSpecies.$key.type2",
                                    code = "INVALID_CUSTOM_SPECIES_FIELD",
                                    message = "customSpecies.$key.type2 must be null or a non-blank string"
                                )
                            )
                        }
                    }
                    for (statField in listOf("hp", "atk", "def", "spa", "spd", "spe")) {
                        if (entry.has(statField)) {
                            val statVal = if (entry.isNull(statField)) null else asExactInt(entry.opt(statField))
                            if (statVal == null || statVal < 0) {
                                errors.add(
                                    ValidationError(
                                        profileId = profileId,
                                        field = "customSpecies.$key.$statField",
                                        code = "INVALID_CUSTOM_SPECIES_STAT",
                                        message = "customSpecies.$key.$statField must be a non-negative integer"
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun validateRawIconTables(raw: Any?, profileId: String?, errors: MutableList<ValidationError>) {
        fun invalid(field: String, message: String) {
            errors.add(ValidationError(profileId, field, "INVALID_ICON_TABLE", "$field $message"))
        }
        if (raw !is JSONObject) {
            invalid("iconTables", "must be an object keyed by ROM SHA-256")
            return
        }
        for (sha256 in raw.keys()) {
            val path = "iconTables.$sha256"
            val table = raw.opt(sha256) as? JSONObject
            if (table == null) {
                invalid(path, "must be an object")
                continue
            }
            for ((name, alignment) in ICON_TABLE_ADDRESSES) {
                val address = asExactLong(table.opt(name))
                if (address == null || address !in ROM_RANGE || address % alignment != 0L) {
                    invalid("$path.$name", "must be a $alignment-byte aligned GBA ROM address")
                }
            }
            for ((name, range) in ICON_TABLE_COUNTS) {
                val required = name == "speciesCount"
                if ((required || table.has(name)) && asExactInt(table.opt(name))?.let { it in range } != true) {
                    invalid("$path.$name", "must be an integer in $range")
                }
            }
            for (name in ICON_TABLE_FLAGS) {
                if (table.has(name) && table.opt(name) !is Boolean) invalid("$path.$name", "must be a boolean")
            }
        }
    }

    private fun validateProfileModel(
        profile: RomHackProfile,
        errors: MutableList<ValidationError>
    ) {
        val pid = profile.id.takeIf { it.isNotBlank() }

        if (profile.schemaVersion != RomHackProfile.CURRENT_SCHEMA_VERSION) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "schemaVersion",
                    code = "UNSUPPORTED_SCHEMA_VERSION",
                    message = "Unsupported schemaVersion ${profile.schemaVersion} (expected ${RomHackProfile.CURRENT_SCHEMA_VERSION})"
                )
            )
        }

        if (profile.id.isBlank()) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "id",
                    code = "BLANK_ID",
                    message = "Profile id must not be blank"
                )
            )
        } else if (!ID_SLUG_REGEX.matches(profile.id)) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "id",
                    code = "INVALID_ID_FORMAT",
                    message = "Profile id '${profile.id}' must match [a-z0-9_]+"
                )
            )
        }

        if (profile.name.isBlank()) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "name",
                    code = "BLANK_NAME",
                    message = "Profile name must not be blank"
                )
            )
        }

        if (profile.baseGame.isBlank()) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "baseGame",
                    code = "BLANK_BASE_GAME",
                    message = "Profile baseGame must not be blank"
                )
            )
        }

        if (profile.engine.isBlank()) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "engine",
                    code = "BLANK_ENGINE",
                    message = "Profile engine must not be blank"
                )
            )
        }

        if (profile.gameId < 0) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "gameId",
                    code = "NEGATIVE_GAME_ID",
                    message = "Profile gameId (${profile.gameId}) must be >= 0"
                )
            )
        }

        if (profile.system == SystemId.NDS) {
            if (profile.gameCodes.isEmpty() || profile.gameCodes.toSet().size != profile.gameCodes.size ||
                profile.gameCodes.any { !NDS_GAME_CODE_REGEX.matches(it) }
            ) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "gameCodes",
                        code = "INVALID_GAME_CODES",
                        message = "An NDS profile needs distinct 4-character uppercase game codes, got ${profile.gameCodes}"
                    )
                )
            }
            // These address the GBA readers, which must never run on a DS core.
            if (profile.gameId != 0 || profile.playerPartyOffset != 0L || profile.enemyPartyOffset != 0L) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "gameId",
                        code = "GBA_LAYOUT_ON_NDS_PROFILE",
                        message = "An NDS profile must leave gameId, playerPartyOffset and enemyPartyOffset at 0"
                    )
                )
            }
        } else if (profile.gameCodes.isNotEmpty()) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "gameCodes",
                    code = "GAME_CODES_WITHOUT_NDS",
                    message = "gameCodes is only valid for NDS profiles"
                )
            )
        }

        val seenHashes = HashSet<String>()
        for ((index, hash) in profile.sha256Hashes.withIndex()) {
            if (!SHA256_HEX_REGEX.matches(hash)) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "sha256Hashes[$index]",
                        code = "INVALID_SHA256_FORMAT",
                        message = "SHA-256 hash '$hash' must be an exact 64-character lowercase hex string"
                    )
                )
            } else if (!seenHashes.add(hash)) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "sha256Hashes[$index]",
                        code = "DUPLICATE_SHA256",
                        message = "Duplicate SHA-256 hash '$hash' within profile"
                    )
                )
            }
        }

        // Fail-closed trust & capability invariant checks across ALL verification flags.
        if (profile.isVerified && profile.sha256Hashes.isEmpty()) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "isVerified",
                    code = "VERIFIED_WITHOUT_HASHES",
                    message = "isVerified=true requires at least one pinned sha256Hashes entry"
                )
            )
        }

        // gameId selects a GBA layout. A DS layout belongs to its own reader, and gameId stays 0 there.
        val lacksGameId = profile.system != SystemId.NDS && profile.gameId <= 0
        if (profile.isVerified && lacksGameId) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "isVerified",
                    code = "VERIFIED_WITHOUT_GAME_ID",
                    message = "isVerified=true requires gameId > 0"
                )
            )
        }

        if (profile.memoryLayoutVerified) {
            if (!profile.isVerified) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "memoryLayoutVerified",
                        code = "MEMORY_LAYOUT_WITHOUT_VERIFIED",
                        message = "memoryLayoutVerified=true requires isVerified=true"
                    )
                )
            }
            if (lacksGameId) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "memoryLayoutVerified",
                        code = "MEMORY_LAYOUT_WITHOUT_GAME_ID",
                        message = "memoryLayoutVerified=true requires gameId > 0"
                    )
                )
            }
        }

        if (profile.battleStateReadVerified && !profile.memoryLayoutVerified) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "battleStateReadVerified",
                    code = "BATTLE_STATE_WITHOUT_MEMORY_LAYOUT",
                    message = "battleStateReadVerified=true requires memoryLayoutVerified=true"
                )
            )
        }

        if (profile.battleUiVerified && !profile.battleStateReadVerified) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "battleUiVerified",
                    code = "BATTLE_UI_WITHOUT_BATTLE_STATE",
                    message = "battleUiVerified=true requires battleStateReadVerified=true"
                )
            )
        }

        if (profile.interactiveControlsVerified) {
            if (!profile.battleStateReadVerified) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "interactiveControlsVerified",
                        code = "INTERACTIVE_CONTROLS_WITHOUT_BATTLE_STATE",
                        message = "interactiveControlsVerified=true requires battleStateReadVerified=true"
                    )
                )
            }
            if (!profile.battleUiVerified) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "interactiveControlsVerified",
                        code = "INTERACTIVE_CONTROLS_WITHOUT_BATTLE_UI",
                        message = "interactiveControlsVerified=true requires battleUiVerified=true"
                    )
                )
            }
        }

        if (profile.commandCursorVerified && !profile.battleUiVerified) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "commandCursorVerified",
                    code = "COMMAND_CURSOR_WITHOUT_BATTLE_UI",
                    message = "commandCursorVerified=true requires battleUiVerified=true"
                )
            )
        }

        if (profile.moveCursorVerified && !profile.battleUiVerified) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "moveCursorVerified",
                    code = "MOVE_CURSOR_WITHOUT_BATTLE_UI",
                    message = "moveCursorVerified=true requires battleUiVerified=true"
                )
            )
        }

        if (profile.partyCursorVerified && !profile.battleUiVerified) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "partyCursorVerified",
                    code = "PARTY_CURSOR_WITHOUT_BATTLE_UI",
                    message = "partyCursorVerified=true requires battleUiVerified=true"
                )
            )
        }

        if (profile.moveSelectionVerified &&
            (!profile.battleUiVerified || !profile.commandCursorVerified || !profile.moveCursorVerified)
        ) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "moveSelectionVerified",
                    code = "MOVE_SELECTION_MISSING_PREREQUISITES",
                    message = "moveSelectionVerified=true requires battleUiVerified, commandCursorVerified, and moveCursorVerified"
                )
            )
        }

        if (profile.partyActionMenuVerified &&
            (!profile.battleUiVerified || !profile.partyCursorVerified)
        ) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "partyActionMenuVerified",
                    code = "PARTY_ACTION_MENU_MISSING_PREREQUISITES",
                    message = "partyActionMenuVerified=true requires battleUiVerified and partyCursorVerified"
                )
            )
        }

        if (profile.partySwitchVerified &&
            (!profile.battleUiVerified || !profile.commandCursorVerified ||
                !profile.partyCursorVerified || !profile.partyActionMenuVerified)
        ) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "partySwitchVerified",
                    code = "PARTY_SWITCH_MISSING_PREREQUISITES",
                    message = "partySwitchVerified=true requires battleUiVerified, commandCursorVerified, partyCursorVerified, and partyActionMenuVerified"
                )
            )
        }

        // Memory offset sanity checks.
        if (!isValidGbaAddressOrUnset(profile.playerPartyOffset)) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "playerPartyOffset",
                    code = "INVALID_MEMORY_OFFSET",
                    message = "playerPartyOffset ${formatOffset(profile.playerPartyOffset)} must be 0 or within GBA EWRAM/IWRAM/ROM bounds"
                )
            )
        }
        if (!isValidGbaAddressOrUnset(profile.enemyPartyOffset)) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "enemyPartyOffset",
                    code = "INVALID_MEMORY_OFFSET",
                    message = "enemyPartyOffset ${formatOffset(profile.enemyPartyOffset)} must be 0 or within GBA EWRAM/IWRAM/ROM bounds"
                )
            )
        }

        // URL safety.
        val docsUrl = profile.docsUrl
        if (!docsUrl.isNullOrBlank() && !isValidHttpsUrl(docsUrl)) {
            errors.add(
                ValidationError(
                    profileId = pid,
                    field = "docsUrl",
                    code = "INVALID_DOCS_URL",
                    message = "docsUrl '$docsUrl' must be a valid https:// URL"
                )
            )
        }

        for (sha256 in profile.iconTables.keys) {
            if (sha256 !in profile.sha256Hashes) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "iconTables.$sha256",
                        code = "ICON_TABLE_WITHOUT_HASH",
                        message = "iconTables key '$sha256' must be one of this profile's sha256Hashes"
                    )
                )
            }
        }

        // Custom species sanity.
        for ((speciesId, override) in profile.customSpecies) {
            if (speciesId <= 0) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "customSpecies.$speciesId",
                        code = "INVALID_CUSTOM_SPECIES_ID",
                        message = "customSpecies id $speciesId must be > 0"
                    )
                )
            }
            if (override.name.isBlank()) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "customSpecies.$speciesId.name",
                        code = "INVALID_CUSTOM_SPECIES_FIELD",
                        message = "customSpecies.$speciesId.name must not be blank"
                    )
                )
            }
            if (override.type1.isBlank()) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "customSpecies.$speciesId.type1",
                        code = "INVALID_CUSTOM_SPECIES_FIELD",
                        message = "customSpecies.$speciesId.type1 must not be blank"
                    )
                )
            }
            if (override.type2 != null && override.type2.isBlank()) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "customSpecies.$speciesId.type2",
                        code = "INVALID_CUSTOM_SPECIES_FIELD",
                        message = "customSpecies.$speciesId.type2 must be null or non-blank"
                    )
                )
            }
            if (override.hp < 0 || override.atk < 0 || override.def < 0 ||
                override.spa < 0 || override.spd < 0 || override.spe < 0
            ) {
                errors.add(
                    ValidationError(
                        profileId = pid,
                        field = "customSpecies.$speciesId",
                        code = "INVALID_CUSTOM_SPECIES_STAT",
                        message = "customSpecies.$speciesId stats must be >= 0"
                    )
                )
            }
        }
    }

    private fun asExactInt(value: Any?): Int? = when (value) {
        is Int -> value
        is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else null
        else -> null
    }

    private fun asExactLong(value: Any?): Long? = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }

    private fun formatOffset(offset: Long): String =
        if (offset >= 0L) "0x${offset.toString(16)}" else offset.toString()

    private fun toResult(errors: List<ValidationError>): ValidationResult =
        if (errors.isEmpty()) ValidationResult.Valid else ValidationResult.Invalid(errors)
}
