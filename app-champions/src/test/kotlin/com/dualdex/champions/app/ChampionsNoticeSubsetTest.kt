package com.dualdex.champions.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Keeps the Play-clean notices asset in sync with the root THIRD_PARTY_NOTICES.md. */
class ChampionsNoticeSubsetTest {
    private val root: File =
        generateSequence(File(requireNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "ci.sh").isFile && File(it, "settings.gradle.kts").isFile }

    private val rootNotices = read("THIRD_PARTY_NOTICES.md")
    private val subset = read("app-champions/src/main/assets/THIRD_PARTY_NOTICES.md")

    private fun read(path: String): String {
        val file = File(root, path)
        assertTrue("Missing $path (for native/quickjs run: git submodule update --init)", file.isFile)
        return file.readText()
    }

    private fun section(text: String, heading: String): String {
        val start = text.indexOf(heading)
        assertTrue("Missing section '$heading'", start >= 0)
        return text.substring(start + heading.length).substringBefore("\n## ").substringBefore("\n### ")
    }

    private fun match(pattern: String, text: String): String =
        requireNotNull(Regex(pattern).find(text)) { "No match for $pattern" }.groupValues[1]

    private fun copyrights(text: String): List<String> =
        text.lines().filter { it.startsWith("Copyright") }
            .also { assertTrue("No copyright line", it.isNotEmpty()) }

    private fun quotedLicense(text: String) =
        text.lines().dropWhile { !it.startsWith("> Permission is hereby granted") }.takeWhile { it.startsWith(">") }

    @Test
    fun quickJsNoticeMatchesRootAndSubmoduleLicense() {
        val ours = section(subset, "### 1.1 QuickJS-NG")
        val theirs = section(rootNotices, "### 1.2 QuickJS-NG")
        val pin = """Pinned submodule commit \| `([0-9a-f]{40})`"""
        assertEquals(match(pin, theirs), match(pin, ours))
        assertTrue(theirs.contains("**MIT**") && ours.contains("**MIT**"))

        assertEquals(copyrights(read("native/quickjs/LICENSE")), copyrights(ours))
    }

    @Test
    fun smogonCalcNoticeMatchesRoot() {
        val ours = section(subset, "### 1.2 `@smogon/calc`")
        val theirs = section(rootNotices, "### 2.1 `@smogon/calc`")
        val version = """`@smogon/calc@([^`]+)`"""
        assertEquals(match(version, theirs), match(version, ours))
        assertTrue(theirs.contains("**MIT**") && ours.contains("**MIT**"))
        assertEquals(copyrights(theirs), copyrights(ours))
    }

    /** `@smogon/calc` adapts jQuery code, so the notice is due for as long as the bundle carries it. */
    @Test
    fun bundledJQueryNoticeMatchesRoot() {
        assertTrue(read("app/src/main/assets/calc_bundle.js").contains("\"[object RegExp]\":\"regexp\""))
        val ours = section(subset, "### 1.3 jQuery")
        val theirs = section(rootNotices, "### 2.2 jQuery")
        assertTrue(theirs.contains("v2.0.3") && ours.contains("v2.0.3"))
        assertTrue(theirs.contains("**MIT**") && ours.contains("**MIT**"))
        assertEquals(2, copyrights(theirs).size)
        assertEquals(copyrights(theirs), copyrights(ours))
    }

    @Test
    fun mitLicenseTextIsVerbatim() {
        val expected = quotedLicense(rootNotices)
        assertTrue("Root MIT text not found", expected.size > 10)
        assertEquals(expected, quotedLicense(subset))
    }

    @Test
    fun everyShippedDependencyIsListed() {
        val kotlin = match("""org\.jetbrains\.kotlin\.android"\) version "([^"]+)"""", read("build.gradle.kts"))
        val kotlinSection = section(subset, "## 2. Kotlin standard library")
        assertTrue(kotlinSection.contains("`org.jetbrains.kotlin:kotlin-stdlib` `$kotlin`"))
        assertTrue(kotlinSection.contains("**Apache-2.0**"))

        val shipped = Regex("""(?m)^\s*(?:implementation|api|runtimeOnly|releaseImplementation)\s*\((.*)\)""")
        val declared = listOf("app-champions", "core-calc", "core-domain").flatMap { module ->
            shipped.findAll(read("$module/build.gradle.kts")).map { it.groupValues[1].trim() }
        }
        assertTrue("Dependency parser found nothing", declared.isNotEmpty())
        declared.filterNot { it.startsWith("project(") }.forEach { dependency ->
            assertTrue("Undocumented dependency $dependency", subset.contains("`${dependency.trim('"')}`"))
        }
    }

    @Test
    fun emulatorComponentsAreExcluded() {
        listOf("mgba", "melonds", "rcheevos", "retroachievements", "libretro", "gplv", "mpl-2.0", "mozilla").forEach {
            assertFalse("Play-clean notices must not mention $it", subset.contains(it, ignoreCase = true))
        }
    }
}
