package com.dualdex.emulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CorePackagingTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun locatePrefersCanonicalLibmgbaOverDevFallback() {
        val libDir = temp.newFolder("jniLibs")
        val canonical = File(libDir, CoreLocator.CANONICAL_CORE_FILENAME).apply { writeText("canonical") }
        File(libDir, CoreLocator.DEV_FALLBACK_CORE_FILENAME).apply { writeText("fallback") }

        assertEquals("libmgba_libretro.so", CoreLocator.CANONICAL_CORE_FILENAME)
        assertEquals("mgba_libretro.so", CoreLocator.DEV_FALLBACK_CORE_FILENAME)
        assertEquals(canonical.absolutePath, CoreLocator.locate(libDir)?.absolutePath)
        assertEquals(canonical.absolutePath, CoreLocator.locate(libDir.absolutePath)?.absolutePath)
    }

    @Test
    fun locateUsesCanonicalWhenPresentAlone() {
        val libDir = temp.newFolder("jniLibs")
        val canonical = File(libDir, CoreLocator.CANONICAL_CORE_FILENAME).apply { writeText("canonical") }

        assertEquals(canonical.absolutePath, CoreLocator.locate(libDir)?.absolutePath)
    }

    @Test
    fun locateFallsBackToUnprefixedDevCoreWhenCanonicalIsAbsent() {
        val libDir = temp.newFolder("jniLibs")
        val fallback = File(libDir, CoreLocator.DEV_FALLBACK_CORE_FILENAME).apply { writeText("fallback") }

        assertEquals(fallback.absolutePath, CoreLocator.locate(libDir)?.absolutePath)
    }

    @Test
    fun locateReturnsNullWhenAbsentOrInvalidDirectory() {
        val emptyDir = temp.newFolder("empty")
        assertNull(CoreLocator.locate(emptyDir))
        assertNull(CoreLocator.locate(File(emptyDir, "missing")))
        assertNull(CoreLocator.locate(null as File?))
        assertNull(CoreLocator.locate(null as String?))
        assertNull(CoreLocator.locate("   "))
    }

    @Test
    fun locateIgnoresDirectoryWithCanonicalName() {
        val libDir = temp.newFolder("jniLibs")
        File(libDir, CoreLocator.CANONICAL_CORE_FILENAME).mkdir()
        val fallback = File(libDir, CoreLocator.DEV_FALLBACK_CORE_FILENAME).apply { writeText("fallback") }

        assertEquals(fallback.absolutePath, CoreLocator.locate(libDir)?.absolutePath)
    }
}
