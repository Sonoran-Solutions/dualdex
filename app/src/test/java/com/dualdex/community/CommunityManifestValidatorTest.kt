package com.dualdex.community

import com.dualdex.community.CommunityManifestFixtures.builtIns
import com.dualdex.community.CommunityManifestFixtures.bytes
import com.dualdex.community.CommunityManifestFixtures.codes
import com.dualdex.community.CommunityManifestFixtures.manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityManifestValidatorTest {

    private fun validate(raw: ByteArray) = CommunityManifestValidator.validate(raw, builtIns)

    /** The same cases, with the same codes, that the Python validator is tested against. */
    @Test
    fun sharedVectorsMatchThePythonValidator() {
        assertTrue(CommunityManifestFixtures.cases.size > 100)
        val mismatches = CommunityManifestFixtures.cases.mapNotNull { case ->
            @Suppress("UNCHECKED_CAST")
            val raw = (case["raw"] as String?)?.toByteArray()
                ?: escaped(CommunityManifestFixtures.tree(case["set"] as List<List<Any?>>)).toByteArray()
            val actual = codes(validate(raw))
            if (actual == case["codes"]) null else "${case["name"]}: expected ${case["codes"]}, got $actual"
        }
        assertEquals(emptyList<String>(), mismatches)
    }

    /** JSON text for any vector value, with control characters escaped so they reach the field checks. */
    private fun escaped(node: Any?): String = when (node) {
        is Map<*, *> -> node.entries.joinToString(",", "{", "}") { "${escaped(it.key)}:${escaped(it.value)}" }
        is List<*> -> node.joinToString(",", "[", "]") { escaped(it) }
        is String -> node.toCharArray().joinToString("", "\"", "\"") { "\\u%04x".format(it.code) }
        StrictJson.NotAnInteger -> "5.5"
        else -> node.toString()
    }

    @Test
    fun everyBuiltInIdNameAndHashIsRefused() {
        assertEquals(17, builtIns.size)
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
