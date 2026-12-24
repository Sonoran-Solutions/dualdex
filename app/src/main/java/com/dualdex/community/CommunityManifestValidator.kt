package com.dualdex.community

import com.dualdex.romhack.RomHackProfile
import com.dualdex.system.SystemId
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.Normalizer

data class CommunityManifestError(val field: String, val code: String, val message: String)

sealed class ManifestValidation {
    data class Valid(val manifest: CommunityManifestV1) : ManifestValidation()
    data class Invalid(val errors: List<CommunityManifestError>) : ManifestValidation()
}

/**
 * Fail-closed validator for untrusted community manifests.
 *
 * `tools/ci/validate_community_manifest.py` mirrors every rule and error code here; both are tested
 * against `app/src/test/resources/community/manifest_vectors.json`. Change them together.
 */
object CommunityManifestValidator {

    const val MAX_BYTES = 256 * 1024
    const val MAX_DEPTH = 16
    const val MAX_SHA256 = 16
    const val MAX_KEYWORDS = 8
    const val MAX_LEVEL_CAPS = 64
    const val MAX_GUIDE_LINKS = 16

    val MANIFEST_ID = Regex("[a-z0-9][a-z0-9_-]{1,47}")
    private val SHA256 = Regex("[0-9a-f]{64}")
    private val ROM_CODE = Regex("[A-Z0-9]{4}")
    private val VERSION = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,31}")
    private val KEYWORD = Regex("[A-Za-z0-9][A-Za-z0-9 &'._-]{2,31}")
    private val GAME_CODE_LIKE = Regex("[AB][A-Z0-9]{2}[A-Z]")
    private val HTTPS_URL = Regex(
        "https://(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z][A-Za-z0-9-]{1,62}" +
            "(?:/[A-Za-z0-9._~!$&'()*+,;=:@%/?#-]*)?"
    )
    private const val MAX_URL = 512

    private val ROOT_KEYS = setOf(
        "schemaVersion", "manifestId", "displayName", "author", "version", "description",
        "sourceUrl", "console", "detection", "capabilities"
    )
    private val DETECTION_KEYS = setOf("sha256", "romCode", "headerKeywords")
    private val CAPABILITY_KEYS = setOf("calcFamily", "evPolicy", "levelCaps", "notes", "guideLinks")
    private val LEVEL_CAP_KEYS = setOf("milestone", "level")
    private val GUIDE_LINK_KEYS = setOf("label", "url")

    /** Keys that ask for trust, memory access or code. Unknown keys fail anyway; these say why. */
    private val FORBIDDEN_KEY_PARTS = listOf("verified", "offset", "memory", "trust", "address")
    private val FORBIDDEN_KEYS = setOf(
        "gameid", "gamedatapackid", "profileid", "status", "script", "scripts", "javascript", "js",
        "wasm", "native", "nativecode", "nativelib", "library", "dex", "bytecode", "executable",
        "exec", "eval", "payload", "code", "binary", "plugin"
    )

    /** Three-letter prefixes shared by every ROM built on a retail Gen III game, in any region. */
    private val VANILLA_ROM_CODE_PREFIXES = setOf("BPE", "BPR", "BPG", "AXV", "AXP")

    /** A keyword found inside any of these would match official games or ordinary file-name tags. */
    private val GENERIC_NAMES: List<String> = listOf(
        "Red", "Blue", "Green", "Yellow", "Gold", "Silver", "Crystal", "Ruby", "Sapphire", "Emerald",
        "FireRed", "LeafGreen", "Diamond", "Pearl", "Platinum", "HeartGold", "SoulSilver", "Black",
        "White", "Black 2", "White 2"
    ).map { squash("Pokemon $it Version") } +
        listOf("pokemongame", "pokemonromhack", "gameboyadvance", "gameboycolor", "nintendods", "usaeuropejapan", "english")

    fun isGenericRomCode(code: String): Boolean = code.take(3) in VANILLA_ROM_CODE_PREFIXES

    fun isSafeHttpsUrl(url: String): Boolean = url.length <= MAX_URL && HTTPS_URL.matches(url)

    /** Accent-folded lowercase ASCII alphanumerics, so "Pokémon Emerald" cannot pass as a new name. */
    internal fun squash(text: String): String =
        Normalizer.normalize(text.replace("&", "and"), Normalizer.Form.NFKD)
            .filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
            .lowercase()

    /** [builtIns] is the bundled catalog; without it collisions cannot be ruled out, so all fail. */
    fun validate(bytes: ByteArray, builtIns: List<RomHackProfile>): ManifestValidation {
        if (bytes.size > MAX_BYTES) return OVERSIZED
        if (bytes.any { it in 0..0x1F && it.toInt() !in WHITESPACE_BYTES }) {
            return invalid("CONTROL_CHARACTER", "The file contains NUL or control bytes")
        }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            return invalid("INVALID_ENCODING", "The file is not valid UTF-8 text")
        }
        val root = try {
            StrictJson.parse(text, MAX_DEPTH)
        } catch (e: StrictJson.JsonException) {
            return invalid(e.code, e.message.orEmpty())
        }
        return validateTree(root, builtIns)
    }

    internal fun validateTree(root: Any?, builtIns: List<RomHackProfile>): ManifestValidation {
        if (root !is Map<*, *>) return invalid("INVALID_ROOT_TYPE", "The manifest must be a JSON object")
        if (builtIns.isEmpty()) {
            return invalid("BUILTIN_CATALOG_UNAVAILABLE", "Built-in profiles are unavailable, so collisions cannot be checked")
        }
        val checker = Checker(builtIns)
        val manifest = checker.manifest(root)
        return if (checker.errors.isEmpty() && manifest != null) {
            ManifestValidation.Valid(manifest)
        } else {
            ManifestValidation.Invalid(checker.errors.distinct())
        }
    }

    private fun invalid(code: String, message: String) =
        ManifestValidation.Invalid(listOf(CommunityManifestError("<file>", code, message)))

    internal val OVERSIZED = invalid("OVERSIZED", "The file is larger than ${MAX_BYTES / 1024} KiB")

    private val WHITESPACE_BYTES = setOf(0x09, 0x0A, 0x0D)

    private class Checker(private val builtIns: List<RomHackProfile>) {
        val errors = mutableListOf<CommunityManifestError>()

        private fun fail(field: String, code: String, message: String): Nothing? {
            errors += CommunityManifestError(field, code, message)
            return null
        }

        fun manifest(root: Map<*, *>): CommunityManifestV1? {
            forbidEscalation(root, "")
            knownKeys(root, "", ROOT_KEYS)

            when (val version = root["schemaVersion"]) {
                null -> fail("schemaVersion", "MISSING_REQUIRED_FIELD", "schemaVersion is required")
                !is Long -> fail("schemaVersion", "INVALID_FIELD_TYPE", "schemaVersion must be an integer")
                CommunityManifestV1.SCHEMA_VERSION.toLong() -> Unit
                else -> fail("schemaVersion", "UNSUPPORTED_SCHEMA_VERSION", "Only schemaVersion 1 is supported")
            }
            val id = manifestId(root)
            val name = text(root, "", "displayName", 64)
            if (name != null && (squash(name).isEmpty() || builtIns.any { squash(it.name) == squash(name) })) {
                fail("displayName", "BUILTIN_NAME_COLLISION", "displayName must be distinct from every built-in profile name")
            }
            val author = text(root, "", "author", 64)
            val version = pattern(root, "", "version", VERSION, "INVALID_VERSION", "version may use letters, digits and . _ + - (max 32)")
            val description = text(root, "", "description", 500)
            val sourceUrl = url(root, "", "sourceUrl", required = false)
            val console = choice(root, "", "console", SystemId.entries.associateBy { it.id })
            val detection = obj(root, "detection")
            val capabilities = obj(root, "capabilities")

            var sha: List<String> = emptyList()
            var romCode: String? = null
            var keywords: List<String> = emptyList()
            if (detection != null) {
                knownKeys(detection, "detection.", DETECTION_KEYS)
                val before = errors.size
                sha = strings(detection, "detection.", "sha256", MAX_SHA256) { field, value -> sha256(field, value) }
                romCode = romCode(detection, console)
                keywords = strings(detection, "detection.", "headerKeywords", MAX_KEYWORDS) { field, value -> keyword(field, value) }
                if (errors.size == before && sha.isEmpty() && keywords.isEmpty()) {
                    when {
                        romCode == null ->
                            fail("detection", "NO_DETECTION_RULE", "detection needs a sha256, a headerKeyword or a distinct romCode")
                        isGenericRomCode(romCode) ->
                            fail("detection.romCode", "VANILLA_HEADER_HIJACK", "A retail game code needs an exact sha256 or a distinct headerKeyword")
                    }
                }
            }

            var family: CommunityCalcFamily? = null
            var evPolicy: CommunityEvPolicy? = null
            var caps: List<CommunityLevelCap> = emptyList()
            var notes: String? = null
            var links: List<CommunityGuideLink> = emptyList()
            if (capabilities != null) {
                val at = "capabilities."
                knownKeys(capabilities, at, CAPABILITY_KEYS)
                family = choice(capabilities, at, "calcFamily", CommunityCalcFamily.entries.associateBy { it.id })
                evPolicy = if ("evPolicy" in capabilities) {
                    choice(capabilities, at, "evPolicy", CommunityEvPolicy.entries.associateBy { it.id })
                } else null
                caps = levelCaps(capabilities)
                notes = if ("notes" in capabilities) text(capabilities, at, "notes", 2000) else null
                links = guideLinks(capabilities)
            }

            if (errors.isNotEmpty()) return null
            return CommunityManifestV1(
                manifestId = id ?: return null,
                displayName = name ?: return null,
                author = author ?: return null,
                version = version ?: return null,
                description = description ?: return null,
                sourceUrl = sourceUrl,
                console = console ?: return null,
                sha256 = sha,
                romCode = romCode,
                headerKeywords = keywords,
                calcFamily = family ?: return null,
                evPolicy = evPolicy,
                levelCaps = caps,
                notes = notes,
                guideLinks = links
            )
        }

        // ---- Structure ------------------------------------------------------------------------

        /** Untrusted key names are only echoed back when they are short and plain. */
        private fun label(key: Any?): String =
            (key as? String)?.takeIf { it.length in 1..40 && it.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' } }
                ?: "<key>"

        private fun isForbidden(key: Any?): Boolean {
            val plain = (key as? String).orEmpty()
                .filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.lowercase()
            return plain in FORBIDDEN_KEYS || FORBIDDEN_KEY_PARTS.any { it in plain }
        }

        private fun forbidEscalation(node: Any?, path: String) {
            when (node) {
                is Map<*, *> -> for ((key, value) in node) {
                    val at = path + label(key)
                    if (isForbidden(key)) {
                        fail(at, "FORBIDDEN_FIELD", "Community manifests cannot declare memory layouts, verification or code")
                    }
                    forbidEscalation(value, "$at.")
                }
                is List<*> -> node.forEach { forbidEscalation(it, path) }
            }
        }

        private fun knownKeys(node: Map<*, *>, path: String, allowed: Set<String>) {
            for (key in node.keys) {
                if (key !in allowed && !isForbidden(key)) {
                    fail(path + label(key), "UNKNOWN_FIELD", "Unknown field")
                }
            }
        }

        private fun obj(node: Map<*, *>, key: String): Map<*, *>? = when {
            key !in node -> fail(key, "MISSING_REQUIRED_FIELD", "$key is required")
            else -> node[key] as? Map<*, *> ?: fail(key, "INVALID_FIELD_TYPE", "$key must be an object")
        }

        private fun string(node: Map<*, *>, path: String, key: String): String? = when {
            key !in node -> fail(path + key, "MISSING_REQUIRED_FIELD", "$key is required")
            else -> node[key] as? String ?: fail(path + key, "INVALID_FIELD_TYPE", "$key must be a string")
        }

        private fun text(node: Map<*, *>, path: String, key: String, max: Int): String? =
            string(node, path, key)?.let { value ->
                when {
                    value.codePointCount(0, value.length) > max ->
                        fail(path + key, "STRING_TOO_LONG", "$key is limited to $max characters")
                    value.codePoints().anyMatch(::isForbiddenCodePoint) ->
                        fail(path + key, "CONTROL_CHARACTER", "$key contains control or invisible characters")
                    value.isEmpty() || value.first() == ' ' || value.last() == ' ' ->
                        fail(path + key, "BLANK_OR_PADDED", "$key must not be blank or start or end with a space")
                    else -> value
                }
            }

        /** Controls, bidi/zero-width formatting, lone surrogates, and every separator but U+0020. */
        private fun isForbiddenCodePoint(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.SURROGATE,
            Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
            Character.SPACE_SEPARATOR -> cp != 0x20
            else -> false
        }

        private fun pattern(node: Map<*, *>, path: String, key: String, regex: Regex, code: String, message: String): String? =
            string(node, path, key)?.let { if (regex.matches(it)) it else fail(path + key, code, message) }

        private fun url(node: Map<*, *>, path: String, key: String, required: Boolean): String? {
            if (!required && key !in node) return null
            return string(node, path, key)?.let {
                if (isSafeHttpsUrl(it)) it else fail(path + key, "INVALID_URL", "$key must be a plain https:// web address")
            }
        }

        private fun <T : Any> choice(node: Map<*, *>, path: String, key: String, options: Map<String, T>): T? =
            string(node, path, key)?.let {
                options[it] ?: fail(path + key, "INVALID_CHOICE", "$key must be one of ${options.keys.joinToString(", ")}")
            }

        /** A bounded, non-empty list, or null when [key] is absent or unusable. */
        private fun list(node: Map<*, *>, path: String, key: String, max: Int): List<*>? {
            if (key !in node) return null
            val items = node[key] as? List<*> ?: return fail(path + key, "INVALID_FIELD_TYPE", "$key must be an array")
            return when {
                items.isEmpty() -> fail(path + key, "EMPTY_LIST", "$key must be omitted or non-empty")
                items.size > max -> fail(path + key, "TOO_MANY_ITEMS", "$key is limited to $max entries")
                else -> items
            }
        }

        private fun strings(node: Map<*, *>, path: String, key: String, max: Int, check: (String, String) -> String?): List<String> {
            val seen = HashSet<String>()
            return list(node, path, key, max).orEmpty().mapIndexedNotNull { i, item ->
                val at = "$path$key[$i]"
                when {
                    item !is String -> fail(at, "INVALID_FIELD_TYPE", "$key entries must be strings")
                    !seen.add(item) -> fail(at, "DUPLICATE_ITEM", "$key repeats an entry")
                    else -> check(at, item)
                }
            }
        }

        // ---- Identity and detection -----------------------------------------------------------

        private fun manifestId(root: Map<*, *>): String? {
            val id = pattern(root, "", "manifestId", MANIFEST_ID, "INVALID_MANIFEST_ID",
                "manifestId must be 2-48 characters of a-z, 0-9, _ or -, starting with a letter or digit") ?: return null
            val normalized = id.replace('-', '_')
            val reserved = normalized.startsWith("vanilla") || normalized == RomHackProfile.UNSUPPORTED.id ||
                builtIns.any { it.id == normalized }
            return if (reserved) fail("manifestId", "BUILTIN_ID_COLLISION", "manifestId is reserved for a built-in profile") else id
        }

        private fun sha256(field: String, value: String): String? = when {
            !SHA256.matches(value) -> fail(field, "INVALID_SHA256", "sha256 must be 64 lowercase hex characters")
            builtIns.any { p -> p.sha256Hashes.any { it.equals(value, ignoreCase = true) } } ->
                fail(field, "BUILTIN_SHA256_COLLISION", "This ROM hash belongs to a built-in profile")
            else -> value
        }

        private fun romCode(detection: Map<*, *>, console: SystemId?): String? {
            if ("romCode" !in detection) return null
            val code = pattern(detection, "detection.", "romCode", ROM_CODE, "INVALID_ROM_CODE",
                "romCode must be 4 characters of A-Z or 0-9") ?: return null
            return if (console != null && console != SystemId.GBA) {
                fail("detection.romCode", "ROM_CODE_UNSUPPORTED_CONSOLE", "romCode is only defined for gba manifests")
            } else code
        }

        private fun keyword(field: String, value: String): String? {
            val plain = squash(value)
            return when {
                !KEYWORD.matches(value) || plain.length < 4 ->
                    fail(field, "INVALID_KEYWORD", "headerKeywords need 4-32 plain characters")
                GAME_CODE_LIKE.matches(value.trim().uppercase()) ->
                    fail(field, "VANILLA_HEADER_HIJACK", "A game code is not a distinct hack keyword")
                GENERIC_NAMES.any { plain in it } ->
                    fail(field, "GENERIC_KEYWORD", "This keyword would match official games")
                builtIns.any { p -> squash(p.name) == plain || p.headerTitles.any { squash(it) == plain } } ->
                    fail(field, "BUILTIN_KEYWORD_COLLISION", "This keyword belongs to a built-in profile")
                else -> value
            }
        }

        // ---- Capabilities ---------------------------------------------------------------------

        private fun levelCaps(node: Map<*, *>): List<CommunityLevelCap> {
            val milestones = HashSet<String>()
            var previous = 0
            return list(node, "capabilities.", "levelCaps", MAX_LEVEL_CAPS).orEmpty().mapIndexedNotNull { i, item ->
                val at = "capabilities.levelCaps[$i]"
                if (item !is Map<*, *>) return@mapIndexedNotNull fail(at, "INVALID_FIELD_TYPE", "Each level cap must be an object")
                knownKeys(item, "$at.", LEVEL_CAP_KEYS)
                val milestone = text(item, "$at.", "milestone", 64)
                if (milestone != null && !milestones.add(milestone)) {
                    fail("$at.milestone", "DUPLICATE_ITEM", "Level caps repeat a milestone")
                }
                val level = when {
                    "level" !in item -> fail("$at.level", "MISSING_REQUIRED_FIELD", "level is required")
                    else -> (item["level"] as? Long)?.takeIf { it in 1L..100L }?.toInt()
                        ?: fail("$at.level", "INVALID_LEVEL", "level must be an integer from 1 to 100")
                }
                if (level != null) {
                    if (level <= previous) fail("$at.level", "LEVEL_CAPS_NOT_ASCENDING", "Level caps must strictly increase")
                    previous = level
                }
                if (milestone != null && level != null) CommunityLevelCap(milestone, level) else null
            }
        }

        private fun guideLinks(node: Map<*, *>): List<CommunityGuideLink> =
            list(node, "capabilities.", "guideLinks", MAX_GUIDE_LINKS).orEmpty().mapIndexedNotNull { i, item ->
                val at = "capabilities.guideLinks[$i]"
                if (item !is Map<*, *>) return@mapIndexedNotNull fail(at, "INVALID_FIELD_TYPE", "Each guide link must be an object")
                knownKeys(item, "$at.", GUIDE_LINK_KEYS)
                val label = text(item, "$at.", "label", 64)
                val url = url(item, "$at.", "url", required = true)
                if (label != null && url != null) CommunityGuideLink(label, url) else null
            }
    }
}
