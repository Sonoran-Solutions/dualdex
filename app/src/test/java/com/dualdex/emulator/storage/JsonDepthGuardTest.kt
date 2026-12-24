package com.dualdex.emulator.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonDepthGuardTest {
    private fun arrays(depth: Int) = "[".repeat(depth) + "]".repeat(depth)

    @Test fun depthIsCountedExactlyAndWithoutRecursion() {
        assertTrue(JsonDepthGuard.isSafe(arrays(JsonDepthGuard.MAX_DEPTH)))
        assertFalse(JsonDepthGuard.isSafe(arrays(JsonDepthGuard.MAX_DEPTH + 1)))
        assertFalse(JsonDepthGuard.isSafe("[".repeat(1_000_000)))
        assertFalse(JsonDepthGuard.isSafe("{\"a\":".repeat(5_000) + "1" + "}".repeat(5_000)))
        assertTrue(JsonDepthGuard.isSafe("[" + "[],".repeat(10_000) + "[]]"))
    }

    @Test fun bracketsAndEscapesInsideStringsDoNotCount() {
        val brackets = "[{".repeat(100)
        assertTrue(JsonDepthGuard.isSafe("""{"a":"$brackets","b":"\"$brackets","c":"\\"}"""))
        // The string ends after the escaped backslash, so what follows is real nesting.
        assertFalse(JsonDepthGuard.isSafe("""{"c":"\\",""" + "\"d\":" + arrays(40) + "}"))
        assertFalse(JsonDepthGuard.isSafe("\"unterminated"))
        assertFalse(JsonDepthGuard.isSafe("[]]"))
    }

    /** Android's tokener accepts these; each could otherwise make the scan skip real brackets. */
    @Test fun lenientSyntaxThatCouldHideNestingIsRefused() {
        val deep = arrays(40)
        for (json in listOf("{a\"b:$deep}", "{'\"':$deep}", "{/*\"*/\"a\":$deep}", "{\"a\":1 #\"\n,\"b\":$deep}")) {
            assertFalse(json.take(12), JsonDepthGuard.isSafe(json))
        }
    }

    @Test fun ownFormatsPassAndNestedMetadataIsRefusedBeforeParsing() {
        val metadata = RomSaveMetadata("a".repeat(64), "Nidoran [♂] \"x\" \\ / #1 'q'")
        assertEquals(metadata, RomSaveMetadata.fromJson(metadata.toJson()))
        assertNull(RomSaveMetadata.fromJson(metadata.toJson().replaceFirst("{", "{\"x\":${arrays(40)},")))
    }
}
