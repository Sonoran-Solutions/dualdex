package com.dualdex.core.calc

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** A `libdualdex_calc.so` that loads but lacks the JNI exports must not crash the app. */
class BridgeLinkageTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun missingJniExportsMakeTheBridgeUnavailable() {
        // Any loadable library without our exports will do. The bridge loads once per process, so use a fresh JVM.
        val javaHome = File(System.getProperty("java.home"))
        File(javaHome, "lib/${System.mapLibraryName("prefs")}")
            .copyTo(File(tempFolder.root, System.mapLibraryName("dualdex_calc")))
        val output = tempFolder.newFile("output.txt")
        val process = ProcessBuilder(
            File(javaHome, "bin/java").path,
            "-Djava.library.path=${tempFolder.root}",
            "-cp", System.getProperty("java.class.path"),
            BridgeLinkageProbe::class.java.name,
        ).redirectErrorStream(true).redirectOutput(output).start()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw AssertionError("probe timed out: ${output.readText()}")
        }
        assertEquals(output.readText(), 0, process.exitValue())
        assertEquals(
            listOf(
                "loaded=true",
                "initialized=false",
                "available=false",
                "Failure(reason=Calculator library is not available)",
            ),
            output.readLines(),
        )
    }
}

object BridgeLinkageProbe {
    private const val REQUEST =
        """{"attacker":{"species":"Pikachu"},"defender":{"species":"Squirtle"},"move":{"name":"Thunderbolt"}}"""

    @JvmStatic
    fun main(args: Array<String>) {
        println("loaded=${QuickJsCalcBridge.isAvailable}")
        println("initialized=${QuickJsCalcBridge.initialize("void 0;")}")
        println("available=${QuickJsCalcBridge.isAvailable}")
        println(QuickJsCalcBridge.calculate(REQUEST))
        QuickJsCalcBridge.cleanup()
    }
}
