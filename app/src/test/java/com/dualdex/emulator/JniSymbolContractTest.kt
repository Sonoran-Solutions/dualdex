package com.dualdex.emulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * Every Kotlin native method must be found under its unmangled `Java_*` name in `dualdex_jni.c`.
 * The RetroAchievements backend is faked in every other host test, so nothing else notices that a
 * `nativeRaLogin$app_debug` has no C counterpart.
 */
class JniSymbolContractTest {

    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "app/src/main/cpp/dualdex_jni.c").isFile }

    /** JNI symbol to its parameter count without `env` and `thiz`. */
    private val exported: Map<String, Int> by lazy {
        Regex("""\b(Java_com_dualdex_\w+)\s*\(([^)]*)\)""")
            .findAll(withoutComments(File(root, "app/src/main/cpp/dualdex_jni.c").readText()))
            .associate { it.groupValues[1] to it.groupValues[2].split(',').size - 2 }
    }

    private fun withoutComments(source: String) =
        source.replace(Regex("""(?s)/\*.*?\*/"""), " ").replace(Regex("""//[^\n]*"""), " ")

    private fun kotlinSources(): Map<String, String> =
        File(root, "app/src/main/java/com/dualdex").walkTopDown().filter { it.extension == "kt" }
            .associate { it.name to withoutComments(it.readText()) }

    @Test
    fun noNativeMethodIsInternal() {
        val sources = kotlinSources()
        assertTrue("sources found", sources.size > 50)
        val modifiers = Regex("""((?:\b(?:public|private|protected|internal|external|final|override|open)\s+)+)fun\s+(\w+)""")
        val natives = sources.flatMap { (file, text) ->
            modifiers.findAll(text).map { Triple(file, it.groupValues[1].trim().split(Regex("""\s+""")), it.groupValues[2]) }
                .filter { (_, words, _) -> "external" in words }
        }
        assertTrue("native methods found", natives.size > 50)
        assertEquals(
            "internal names are mangled on the JVM and cannot link",
            emptyList<String>(),
            natives.filter { (_, words, _) -> "internal" in words }.map { (file, _, name) -> "$file:$name" }
        )
    }

    @Test
    fun everyCompiledNativeMethodHasAMatchingCFunction() {
        for (name in listOf(
            "com.dualdex.emulator.LibretroHost",
            "com.dualdex.pokemon.PokemonBridge",
            "com.dualdex.calculator.DamageCalculator"
        )) {
            // Not initialized: only the names the compiler emitted matter.
            val natives = Class.forName(name, false, javaClass.classLoader).declaredMethods
                .filter { Modifier.isNative(it.modifiers) }
            assertTrue("$name has native methods", natives.isNotEmpty())
            val prefix = "Java_${name.replace('.', '_')}_"
            assertEquals(
                name,
                natives.associate { prefix + it.name to it.parameterCount }.toSortedMap(),
                exported.filterKeys { it.startsWith(prefix) }.toSortedMap()
            )
        }
    }

    @Test
    fun retroAchievementsAndNdsEntryPointsAreLinked() {
        val natives = Class.forName("com.dualdex.emulator.LibretroHost", false, javaClass.classLoader)
            .declaredMethods.filter { Modifier.isNative(it.modifiers) }.map { it.name }
        for (method in listOf(
            "nativeRaLogin", "nativeRaLoadGame", "nativeSetRaHardcoreProtected", "nativeGetRtcSize", "nativeIsGbaConfirmed",
            "nativeUnloadCore", "nativeLoadGamePath", "nativeSetPointer", "nativeSetMicActive",
            "nativeSetLidClosed", "nativeReadNdsMainRam"
        )) {
            assertTrue(method, method in natives)
            assertTrue(method, "Java_com_dualdex_emulator_LibretroHost_$method" in exported)
        }
    }
}
