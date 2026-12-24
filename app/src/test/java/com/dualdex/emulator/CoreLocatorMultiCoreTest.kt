package com.dualdex.emulator

import com.dualdex.system.SystemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CoreLocatorMultiCoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "docs/MELONDS_CORE_PROVENANCE.md").isFile }

    private fun libDir(vararg names: String) = temp.newFolder().also { dir -> names.forEach { File(dir, it).writeText(it) } }

    @Test
    fun eachSystemGetsItsOwnCore() {
        val dir = libDir("libmgba_libretro.so", "mgba_libretro.so", "libmelondsds_libretro.so", "melondsds_libretro.so")
        for (system in listOf(SystemId.GBA, SystemId.GB, SystemId.GBC)) {
            assertEquals("$system", "libmgba_libretro.so", CoreLocator.locate(dir, system)?.name)
            assertEquals("$system", "libmgba_libretro.so", CoreLocator.canonicalFilename(system))
        }
        assertEquals("libmelondsds_libretro.so", CoreLocator.locate(dir, SystemId.NDS)?.name)
        assertEquals("libmelondsds_libretro.so", CoreLocator.locate(dir.absolutePath, SystemId.NDS)?.name)
        assertEquals("libmelondsds_libretro.so", CoreLocator.canonicalFilename(SystemId.NDS))
        assertEquals("callers without a system keep mGBA", "libmgba_libretro.so", CoreLocator.locate(dir)?.name)
    }

    @Test
    fun ndsFallsBackToTheDevNameAndNeverToMgba() {
        assertEquals("melondsds_libretro.so", CoreLocator.locate(libDir("melondsds_libretro.so"), SystemId.NDS)?.name)
        assertNull(CoreLocator.locate(libDir("libmgba_libretro.so", "mgba_libretro.so"), SystemId.NDS))
        assertNull(CoreLocator.locate(libDir("libmelondsds_libretro.so"), SystemId.GBA))
        assertNull(CoreLocator.locate(libDir("libmelondsds_libretro.so")))
    }

    @Test
    fun invalidDirectoriesHoldNoCore() {
        val dir = temp.newFolder()
        File(dir, "libmelondsds_libretro.so").mkdir()
        assertNull(CoreLocator.locate(dir, SystemId.NDS))
        assertNull(CoreLocator.locate(File(dir, "missing"), SystemId.NDS))
        assertNull(CoreLocator.locate(null as File?, SystemId.NDS))
        assertNull(CoreLocator.locate(" ", SystemId.NDS))
    }

    @Test
    fun theCommittedLibrariesAreThePinnedOnesAndDocumented() {
        val doc = File(root, "docs/MELONDS_CORE_PROVENANCE.md").readText()
        assertTrue(MelonDsProvenance.UPSTREAM_COMMIT in doc && MelonDsProvenance.MELONDS_COMMIT in doc)
        assertEquals(setOf("arm64-v8a", "x86_64"), MelonDsProvenance.MELONDSDS_SOURCE_SHA256_BY_ABI.keys)
        assertEquals(MelonDsProvenance.MELONDSDS_SOURCE_SHA256_BY_ABI.keys, MelonDsProvenance.MELONDSDS_APK_SHA256_BY_ABI.keys)
        for ((abi, sha) in MelonDsProvenance.MELONDSDS_SOURCE_SHA256_BY_ABI) {
            val lib = File(root, "app/src/main/jniLibs/$abi/${MelonDsProvenance.CANONICAL_FILENAME}")
            assertEquals(abi, sha, RomIdentity.calculateSha256(lib))
            assertTrue(abi, sha in doc && MelonDsProvenance.MELONDSDS_APK_SHA256_BY_ABI.getValue(abi) in doc)
        }
    }

    @Test
    fun provenanceIsClaimedOnlyForThePinnedBinary() {
        val sha = MelonDsProvenance.MELONDSDS_APK_SHA256_BY_ABI.getValue("arm64-v8a")
        assertTrue(MelonDsProvenance.isPinned("arm64-v8a", "libmelondsds_libretro.so", sha.uppercase()))
        assertFalse(MelonDsProvenance.isPinned("x86_64", "libmelondsds_libretro.so", sha))
        assertFalse(MelonDsProvenance.isPinned("armeabi-v7a", "libmelondsds_libretro.so", sha))
        assertFalse(MelonDsProvenance.isPinned("arm64-v8a", "melondsds_libretro.so", sha))
        assertFalse(MelonDsProvenance.isPinned("arm64-v8a", "libmelondsds_libretro.so", null))

        val other = File(libDir("libmelondsds_libretro.so"), "libmelondsds_libretro.so")
        assertEquals(
            "melonDS DS (libretro, unverified binary: libmelondsds_libretro.so, arm64-v8a)",
            MelonDsProvenance.diagnosticsSummaryForFile(other, "arm64-v8a")
        )
        assertEquals(
            "missing (libmelondsds_libretro.so not found)",
            MelonDsProvenance.diagnosticsSummaryForFile(null, "arm64-v8a")
        )
    }

    @Test
    fun diagnosticsNameTheCoreThatPlaysTheSystem() {
        val dir = libDir("libmgba_libretro.so", "libmelondsds_libretro.so").absolutePath
        fun summary(system: SystemId?) = BundledCoreProvenance.diagnosticsSummary(dir, system, "arm64-v8a")
        val mgba = CoreProvenance.diagnosticsSummaryForFile(CoreLocator.locate(dir, SystemId.GBA), "arm64-v8a")
        val melonDs = MelonDsProvenance.diagnosticsSummaryForFile(CoreLocator.locate(dir, SystemId.NDS), "arm64-v8a")
        assertTrue("libmgba_libretro.so" in mgba && "melonDS DS" in melonDs)

        for (system in listOf(SystemId.GBA, SystemId.GB, SystemId.GBC)) assertEquals("$system", mgba, summary(system))
        assertEquals(melonDs, summary(SystemId.NDS))
        assertEquals("no game loaded", "$mgba; $melonDs", summary(null))
        assertEquals(
            "missing (libmelondsds_libretro.so not found)",
            BundledCoreProvenance.diagnosticsSummary(libDir("libmgba_libretro.so").absolutePath, SystemId.NDS, "arm64-v8a")
        )
    }
}
