package com.dualdex

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Pure-JVM guard for THIRD_PARTY_NOTICES.md (roadmap §2.5 / RELEASE_CHECKLIST Phase 10).
 *
 * Fails when the notices drift from their sources of truth: the in-app asset
 * mirror, docs/MGBA_CORE_PROVENANCE.md, the QuickJS-NG submodule pin and URL,
 * the @smogon/calc npm pin and the jQuery code inside it, or the direct Gradle dependency coordinates.
 */
class ThirdPartyNoticeIntegrityTest {

    private val root: File by lazy { findRepoRoot() }

    private fun findRepoRoot(): File {
        val start = File(requireNotNull(System.getProperty("user.dir")) { "user.dir is not set" }).absoluteFile
        val found = generateSequence(start) { it.parentFile }
            .firstOrNull { File(it, "ci.sh").isFile && File(it, "settings.gradle.kts").isFile }
        return requireNotNull(found) { "Could not locate DualDex repo root (ci.sh + settings.gradle.kts) above $start" }
    }

    private fun required(relative: String): File {
        val file = File(root, relative)
        if (!file.isFile) fail("Required file is missing: $relative (repo root: $root)")
        return file
    }

    private fun read(relative: String): String = required(relative).readText(Charsets.UTF_8)

    private val notices: String by lazy { read(NOTICES) }

    private fun assertNoticesContain(fragment: String, why: String) {
        assertTrue("$NOTICES must contain `$fragment` ($why)", notices.contains(fragment))
    }

    @Test
    fun requiredSourcesExist() {
        listOf(
            NOTICES,
            ASSET_NOTICES,
            MGBA_PROVENANCE,
            *MODULE_BUILDS.toTypedArray(),
            GITMODULES,
            CALC_PACKAGE_JSON,
            CALC_PACKAGE_LOCK,
            CALC_BUNDLE,
        ).forEach { required(it) }
    }

    @Test
    fun assetMirrorIsByteForByteIdentical() {
        val rootBytes = required(NOTICES).readBytes()
        val assetBytes = required(ASSET_NOTICES).readBytes()
        assertTrue("$NOTICES must not be empty", rootBytes.isNotEmpty())
        assertArrayEquals(
            "$ASSET_NOTICES must be a byte-for-byte copy of $NOTICES (re-copy the root file)",
            rootBytes,
            assetBytes,
        )
    }

    @Test
    fun mgbaProvenanceMatchesProvenanceDoc() {
        val provenance = read(MGBA_PROVENANCE)

        val version = requireNotNull(
            Regex("""\*\*Embedded version \(`projectVersion`\):\*\*\s*`([^`]+)`""").find(provenance)
        ) { "$MGBA_PROVENANCE: embedded projectVersion line not found" }.groupValues[1]
        val commit = requireNotNull(
            Regex("""\*\*Attributed upstream mGBA commit:\*\*\s*`([0-9a-f]{40})`""").find(provenance)
        ) { "$MGBA_PROVENANCE: attributed upstream commit line not found" }.groupValues[1]

        assertEquals("0.11-1-e31759b", version)
        assertEquals("e31759b24e7a4e3899285ff720d7b573ac328ae7", commit)
        assertTrue("$MGBA_PROVENANCE must declare MPL-2.0", provenance.contains("MPL-2.0"))
        assertTrue("$MGBA_PROVENANCE must name libmgba_libretro.so", provenance.contains("libmgba_libretro.so"))

        assertNoticesContain("`$version`", "mGBA embedded version")
        assertNoticesContain("`$commit`", "mGBA upstream commit")
        assertNoticesContain("MPL-2.0", "mGBA license")
        assertNoticesContain("libmgba_libretro.so", "mGBA packaged filename")
        assertNoticesContain("https://github.com/mgba-emu/mgba", "mGBA upstream URL")
        assertNoticesContain("cores/mgba-src", "mGBA original build checkout")
        assertNoticesContain("dlopen()", "MPL-2.0 dynamic-loading boundary")
        assertNoticesContain("§3.2", "MPL-2.0 source-availability obligation")

        // Every pinned (unstripped and stripped) SHA-256 in the provenance tables.
        val digests = Regex("""\|\s*`[^`]+`\s*\|[^\n]*?`([0-9a-f]{64})`""")
            .findAll(provenance).map { it.groupValues[1] }.toList()
        assertEquals("$MGBA_PROVENANCE should pin 4 core SHA-256 digests (2 ABIs x unstripped/stripped)", 4, digests.size)
        digests.forEach { assertNoticesContain(it, "mGBA pinned SHA-256 from $MGBA_PROVENANCE") }
    }

    @Test
    fun melonDsNoticeShipsItsCorrespondingSource() {
        val asset = read(ASSET_NOTICES)
        for (fragment in listOf("libmelondsds_libretro.so", "Corresponding Source (GPL-3.0 §6)")) {
            assertNoticesContain(fragment, "GPL-3.0 core shipped in the APK")
            assertTrue("$ASSET_NOTICES must contain `$fragment`", fragment in asset)
        }
    }

    @Test
    fun quickJsSubmodulePinAndUrlMatch() {
        val gitmodules = read(GITMODULES)
        val section = requireNotNull(
            Regex("""\[submodule "native/quickjs"\]([^\[]*)""").find(gitmodules)
        ) { "$GITMODULES: native/quickjs submodule section not found" }.groupValues[1]
        val path = requireNotNull(Regex("""(?m)^\s*path\s*=\s*(\S+)\s*$""").find(section)) {
            "$GITMODULES: native/quickjs path missing"
        }.groupValues[1]
        val url = requireNotNull(Regex("""(?m)^\s*url\s*=\s*(\S+)\s*$""").find(section)) {
            "$GITMODULES: native/quickjs url missing"
        }.groupValues[1]
        assertEquals("native/quickjs", path)
        assertEquals("https://github.com/quickjs-ng/quickjs.git", url)
        assertNoticesContain(url, "QuickJS-NG upstream URL from $GITMODULES")

        val documented = requireNotNull(
            Regex("""Pinned submodule commit\s*\|\s*`([0-9a-f]{40})`""").find(notices)
        ) { "$NOTICES: QuickJS-NG 'Pinned submodule commit' row with a 40-char SHA not found" }.groupValues[1]
        assertEquals(QUICKJS_PINNED_COMMIT, documented)

        val quickJsSection = notices.substringAfter("### 1.2 QuickJS-NG", "").substringBefore("\n### ")
        assertTrue("$NOTICES: QuickJS-NG section not found", quickJsSection.isNotEmpty())
        assertTrue("QuickJS-NG must be documented as MIT", quickJsSection.contains("**MIT**"))

        // Strict check against the superproject tree when this is a git checkout
        // (`.git` is a directory, or a file in worktrees). Source tarballs skip it.
        if (File(root, ".git").exists()) {
            val process = ProcessBuilder("git", "-C", root.path, "ls-tree", "HEAD", "native/quickjs")
                .redirectErrorStream(true)
                .start()
            process.outputStream.close()
            val output = process.inputStream.bufferedReader().readText().trim()
            if (!process.waitFor(30L, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                fail("git ls-tree timed out")
            }
            assertEquals("git ls-tree HEAD native/quickjs failed: $output", 0, process.exitValue())
            val treeSha = requireNotNull(
                Regex("""^160000 commit ([0-9a-f]{40})\tnative/quickjs$""").find(output)
            ) { "Unexpected git ls-tree output for native/quickjs: '$output'" }.groupValues[1]
            assertEquals("THIRD_PARTY_NOTICES.md QuickJS-NG pin must match the superproject gitlink", treeSha, documented)
        }
    }

    @Test
    fun smogonCalcVersionMatchesNpmPin() {
        val packageJson = JSONObject(read(CALC_PACKAGE_JSON))
        val range = packageJson.getJSONObject("dependencies").getString("@smogon/calc")
        val declared = range.trimStart('^', '~', '=', 'v')
        assertTrue("Unexpected @smogon/calc range '$range'", Regex("""\d+\.\d+\.\d+""").matches(declared))

        val lockPackages = JSONObject(read(CALC_PACKAGE_LOCK)).getJSONObject("packages")
        val smogon = lockPackages.getJSONObject("node_modules/@smogon/calc")
        val locked = smogon.getString("version")
        assertEquals("$CALC_PACKAGE_LOCK must lock the declared @smogon/calc version", declared, locked)
        assertEquals("MIT", smogon.getString("license"))

        assertNoticesContain("`@smogon/calc@$locked`", "exact bundled @smogon/calc version")
        val calcSection = notices.substringAfter("### 2.1 `@smogon/calc`", "").substringBefore("\n## ")
        assertTrue("$NOTICES: @smogon/calc section not found", calcSection.isNotEmpty())
        assertTrue("@smogon/calc must be documented as MIT", calcSection.contains("**MIT**"))

        val esbuild = lockPackages.getJSONObject("node_modules/esbuild")
        assertEquals("MIT", esbuild.getString("license"))
        val esbuildRow = notices.lines().firstOrNull { it.startsWith("| `esbuild` |") }
        val row = requireNotNull(esbuildRow) { "$NOTICES: esbuild build-tooling row not found" }
        assertTrue("esbuild row must carry locked version ${esbuild.getString("version")}", row.contains("`${esbuild.getString("version")}`"))
        assertTrue("esbuild must be documented as build-time only", row.contains("Not shipped"))
    }

    /** `@smogon/calc` adapts jQuery 2.0.3 code, so the notice is due for as long as the bundle carries it. */
    @Test
    fun bundledJQueryCodeIsAttributed() {
        assertTrue("$CALC_BUNDLE no longer carries the jQuery type map", read(CALC_BUNDLE).contains("\"[object RegExp]\":\"regexp\""))
        val section = notices.substringAfter("### 2.2 jQuery", "").substringBefore("\n## ")
        listOf(
            "jQuery JavaScript Library v2.0.3",
            "**MIT**",
            "Copyright 2013 jQuery Foundation and other contributors",
            "Copyright 2005, 2013 jQuery Foundation, Inc. and other contributors",
        ).forEach { assertTrue("$NOTICES: jQuery section must contain '$it'", section.contains(it)) }
    }

    @Test
    fun everyDirectGradleDependencyIsDocumented() {
        val coordinates = MODULE_BUILDS.flatMap { parseDirectDependencies(read(it)) }
        assertTrue(
            "No implementation(...) coordinates parsed from $MODULE_BUILDS; the parser is out of date",
            coordinates.any { it.first == "implementation" },
        )
        assertTrue(
            "No testImplementation(...) coordinates parsed from $MODULE_BUILDS; the parser is out of date",
            coordinates.any { it.first == "testImplementation" },
        )
        val missing = coordinates.map { it.second }.filterNot { notices.contains("`$it`") }
        assertTrue("$NOTICES is missing direct Gradle dependencies (add or bump them there): $missing", missing.isEmpty())
    }

    @Test
    fun dependencyParserIgnoresCommentsAndRejectsNonLiteralCoordinates() {
        val parsed = parseDirectDependencies(
            """
            dependencies {
                implementation(project(":core-domain"))
                implementation("a.b:c:1.0")
                // implementation("commented:out:9.9")
                /* testImplementation("block:comment:1.0") */
                testImplementation("junit:junit:4.13.2") // trailing comment
                androidTestImplementation("androidx.test:runner:1.6.1")
            }
            """.trimIndent()
        )
        assertEquals(
            listOf(
                "implementation" to "a.b:c:1.0",
                "testImplementation" to "junit:junit:4.13.2",
                "androidTestImplementation" to "androidx.test:runner:1.6.1",
            ),
            parsed,
        )
        try {
            parseDirectDependencies("""implementation(libs.foo)""")
            fail("Non-literal dependency notation must fail loudly")
        } catch (expected: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun noHostPathsLeak() {
        HOST_PATH_MARKERS.forEach { marker ->
            assertFalse("$NOTICES must not contain host path marker '$marker'", notices.contains(marker))
        }
    }

    companion object {
        private const val NOTICES = "THIRD_PARTY_NOTICES.md"
        private const val ASSET_NOTICES = "app/src/main/assets/THIRD_PARTY_NOTICES.md"
        private const val MGBA_PROVENANCE = "docs/MGBA_CORE_PROVENANCE.md"
        private val MODULE_BUILDS =
            listOf("app", "app-champions", "core-calc", "core-domain").map { "$it/build.gradle.kts" }
        private const val GITMODULES = ".gitmodules"
        private const val CALC_PACKAGE_JSON = "tools/calc-bundler/package.json"
        private const val CALC_PACKAGE_LOCK = "tools/calc-bundler/package-lock.json"
        private const val CALC_BUNDLE = "app/src/main/assets/calc_bundle.js"
        private const val QUICKJS_PINNED_COMMIT = "25e19942427cf8a7ea995720a0617c3a4f1f958b"
        private val HOST_PATH_MARKERS = listOf("/home/", "/Users/", "/media/", "C:\\Users")

        private val CONFIGURATION_CALL =
            Regex("""^\s*(implementation|api|compileOnly|testImplementation|androidTestImplementation)\s*\((?!\s*project\()""")
        private val LITERAL_COORDINATE =
            Regex("""^\s*(implementation|api|compileOnly|testImplementation|androidTestImplementation)\s*\(\s*"([^":\s]+):([^":\s]+):([^"\s]+)"\s*\)""")

        /**
         * Returns (configuration, "group:artifact:version") for every direct
         * dependency in a Gradle Kotlin DSL script, skipping comments and
         * `project(...)` module dependencies. Fails if
         * a dependency uses notation the notices check cannot verify.
         */
        fun parseDirectDependencies(script: String): List<Pair<String, String>> {
            val withoutBlockComments = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL).replace(script, "")
            return withoutBlockComments.lines()
                .map { it.substringBefore("//") }
                .filter { CONFIGURATION_CALL.containsMatchIn(it) }
                .map { line ->
                    val match = LITERAL_COORDINATE.find(line)
                        ?: throw IllegalStateException(
                            "Unsupported dependency notation (use a literal \"group:artifact:version\"): ${line.trim()}"
                        )
                    val (configuration, group, artifact, version) = match.destructured
                    configuration to "$group:$artifact:$version"
                }
        }
    }
}
