package com.dualdex.community

import com.dualdex.community.CommunityManifestFixtures.builtIns
import com.dualdex.community.CommunityManifestFixtures.bytes
import com.dualdex.community.CommunityManifestFixtures.codes
import com.dualdex.community.CommunityManifestFixtures.manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer
import java.util.Locale

class CommunityManifestValidatorTest {

    private fun validate(raw: ByteArray) = CommunityManifestValidator.validate(raw, builtIns)

    private val keywordCase = Regex("(?:generic|valid) keyword '(.+)' with BPEE")

    // These positive vectors predate their bundled games. Check both catalog states.
    private fun assertVector(raw: ByteArray, expected: Any?, keyword: String?, label: String) {
        val owner = when (keyword) {
            "Crystal Clear" -> "gbc_crystal_clear"
            "Polished Crystal", "PolishedCrystal", "Pokemon Polished Crystal" -> "gbc_polished_crystal"
            "Pokemon FireRed Rocket Edition" -> "firered_rocket_edition"
            else -> null
        }
        if (owner != null) {
            val before = CommunityManifestValidator.validate(raw, builtIns.filterNot { it.id == owner })
            assertEquals(label, expected, codes(before))
            assertEquals(label, listOf("BUILTIN_KEYWORD_COLLISION"), codes(validate(raw)))
        } else {
            assertEquals(label, expected, codes(validate(raw)))
        }
    }

    /** The same cases, with the same codes, that the Python validator is tested against. */
    @Test
    fun sharedVectorsMatchThePythonValidator() {
        assertTrue(CommunityManifestFixtures.cases.size > 100)
        for (case in CommunityManifestFixtures.cases) {
            @Suppress("UNCHECKED_CAST")
            val raw = (case["raw"] as String?)?.toByteArray()
                ?: escaped(CommunityManifestFixtures.tree(case["set"] as List<List<Any?>>)).toByteArray()
            val name = case["name"] as String
            assertVector(raw, case["codes"], keywordCase.matchEntire(name)?.groupValues?.get(1), name)
        }
    }

    /** JSON text for any vector value, with control characters escaped so they reach the field checks. */
    private fun escaped(node: Any?): String = when (node) {
        is Map<*, *> -> node.entries.joinToString(",", "{", "}") { "${escaped(it.key)}:${escaped(it.value)}" }
        is List<*> -> node.joinToString(",", "[", "]") { escaped(it) }
        is String -> node.toCharArray().joinToString("", "\"", "\"") { "\\u%04x".format(it.code) }
        StrictJson.NotAnInteger -> "5.5"
        else -> node.toString()
    }

    /** The JDK's own country list, so a missing country does not depend on someone thinking of it. */
    @Test
    fun everyIsoCountryNameIsGeographic() {
        val names = listOf("en", "es", "fr", "de", "it", "pt", "nl").flatMap { language ->
            Locale.getISOCountries().flatMap { country ->
                // "Myanmar (Burma)" is two names.
                Locale(language, country).getDisplayCountry(Locale(language)).split(" (", ")")
            }
        }.map { Normalizer.normalize(it, Normalizer.Form.NFKD).replace(Regex("\\p{M}"), "").replace('\u2019', '\'') }
            .filter { Regex("[A-Za-z0-9 &'._-]{4,32}").matches(it) } // Only what a keyword may contain.
        assertTrue("${names.size}", names.size > 240 * 7)
        assertEquals(emptyList<String>(), names.filterNot { CommunityTextPolicy.isGeographicKeyword(CommunityTextPolicy.squash(it)) })
    }

    /** Detection ignores separators, so every way of joining a keyword's words must get the same codes. */
    @Test
    fun separatorsNeverChangeAKeywordDecision() {
        val keywords = listOf(
            "USA und EU", "Espana y USA", "France et les Pays Bas", "Spanish Y English", "Espana y Portugal",
            "France et Italie", "Deutschland und Frankreich", "El Salvador", "Bosnia and Herzegovina",
            "United States of America",
        ).associateWith<String, Any?> { listOf("GENERIC_KEYWORD") }.toMutableMap()
        for (case in CommunityManifestFixtures.cases) {
            val keyword = keywordCase.matchEntire(case["name"] as String)?.groupValues?.get(1) ?: continue
            if (case["codes"] == emptyList<String>() || case["codes"] == listOf("GENERIC_KEYWORD")) {
                keywords[keyword] = case["codes"]
            }
        }
        assertTrue("${keywords.size}", keywords.size > 100)
        for ((keyword, expected) in keywords) {
            val words = keyword.split(Regex("[ -]+"))
            val variants = joinedWith(words, "", " ", "-") + words.joinToString("_") + words.joinToString(".")
            for (variant in variants) assertVector(keywordBytes(variant), expected, keyword, variant)
        }
    }

    /** Detection reads "&" as "and", so one next to a connector must not make the keyword look specific. */
    @Test
    fun ampersandsDoNotHideAConnector() {
        val keywords = listOf(
            "Emerald Ed. Alpha", "Pokemon Red e Blue", "Pokemon Emerald EUR y J", "Pokemon Emerald DA y FR",
            "Pokemon Green e Red", "Pokemon Green och Red", "Pokemon Emerald JP Ed. Alpha", "Pokemon Emerald US Ed. Alpha",
            "Pokemon Emerald FR og DE", "Pokemon Emerald US or Japan", "Pokemon Emerald FR og Canada", "JP or Europe",
            "Pokemon Emerald JP or Global", "Pokemon Emerald US o Global", "Pokemon Emerald EN or Multi",
        )
        val accepted = keywords.flatMap { joinedWith(it.split(' '), "", " ", "&") }
            .filter { codes(validate(keywordBytes(it))) != listOf("GENERIC_KEYWORD") }
        assertEquals(emptyList<String>(), accepted)
    }

    private fun joinedWith(words: List<String>, vararg separators: String): List<String> =
        words.drop(1).fold(listOf(words[0])) { joined, word -> joined.flatMap { start -> separators.map { start + it + word } } }

    private fun keywordBytes(keyword: String) =
        bytes(listOf("detection", mapOf("romCode" to "BPEE", "headerKeywords" to listOf(keyword))))

    @Test
    fun everyBuiltInIdNameAndHashIsRefused() {
        assertEquals(44, builtIns.size)
        for (profile in builtIns) {
            assertEquals(profile.id, listOf("BUILTIN_ID_COLLISION"), codes(validate(bytes(listOf("manifestId", profile.id)))))
            assertEquals(profile.name, listOf("BUILTIN_NAME_COLLISION"), codes(validate(bytes(listOf("displayName", profile.name)))))
            for (hash in profile.sha256Hashes) {
                assertEquals(profile.id, listOf("BUILTIN_SHA256_COLLISION"),
                    codes(validate(bytes(listOf("detection.sha256", listOf(hash))))))
            }
        }
    }

    @Test
    fun sizeLimitIsExact() {
        val base = bytes()
        fun padded(size: Int) = base + ByteArray(size - base.size) { ' '.code.toByte() }
        assertEquals(emptyList<String>(), codes(validate(padded(CommunityManifestValidator.MAX_BYTES))))
        assertEquals(listOf("OVERSIZED"), codes(validate(padded(CommunityManifestValidator.MAX_BYTES + 1))))
    }

    @Test
    fun maximumSizeNestingBombIsRejectedWithoutRecursing() {
        val bomb = ByteArray(CommunityManifestValidator.MAX_BYTES) { '['.code.toByte() }
        assertEquals(listOf("EXCESSIVE_NESTING"), codes(validate(bomb)))
    }

    @Test
    fun invalidUtf8AndBinaryPayloadsAreRejected() {
        assertEquals(listOf("INVALID_ENCODING"), codes(validate(bytes() + 0xFF.toByte())))
        assertEquals(listOf("CONTROL_CHARACTER"), codes(validate(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1))))
    }

    @Test
    fun missingBuiltInCatalogFailsClosed() {
        assertEquals(listOf("BUILTIN_CATALOG_UNAVAILABLE"), codes(CommunityManifestValidator.validate(bytes(), emptyList())))
    }

    @Test
    fun digestMatchesThePythonValidator() {
        assertEquals(CommunityManifestFixtures.baseDigest, manifest().digest)
    }

    @Test
    fun validManifestKeepsItsMetadata() {
        val m = manifest()
        assertEquals("starlight-saga", m.manifestId)
        assertEquals(CommunityCalcFamily.EXPANSION, m.calcFamily)
        assertEquals(CommunityEvPolicy.DISABLED, m.evPolicy)
        assertEquals(listOf(15, 22, 80), m.levelCaps.map { it.level })
        assertEquals("https://example.com/starlight/caps?v=1#gyms", m.guideLinks.single().url)
    }

    @Test
    fun untrustedKeyNamesAreNotEchoed() {
        val raw = """{"<b>/data/data/x</b>": 1}""".toByteArray()
        val errors = (validate(raw) as ManifestValidation.Invalid).errors
        assertTrue(errors.any { it.code == "UNKNOWN_FIELD" && it.field == "<key>" })
        assertTrue(errors.none { "/data" in it.field || "/data" in it.message })
    }
}
