package com.dualdex.core.calc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Runs the calc_bundle.js that `:core-calc` packages (under Node) through the contract. */
class ShippedBundleContractTest {
    private val root: File =
        generateSequence(File(requireNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "ci.sh").isFile && File(it, "settings.gradle.kts").isFile }

    private fun calculate(attacker: String, move: String): CalcBridgeResult {
        val request = """{"gen":3,"attacker":{"species":"$attacker","level":50},""" +
            """"defender":{"species":"Squirtle","level":50},"move":{"name":"$move"}}"""
        assertNull(CalcContract.requestError(request))
        val output = File.createTempFile("calc-response", ".json")
        try {
            val process = ProcessBuilder(
                "node",
                File(root, "tools/calc-bundler/run_production_request.js").path,
                File(root, "app/src/main/assets/calc_bundle.js").path,
            ).redirectErrorStream(true).redirectOutput(output).start()
            process.outputStream.use { it.write(request.toByteArray()) }
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw AssertionError("node timed out")
            }
            assertEquals(output.readText(), 0, process.exitValue())
            return CalcContract.parseResponse(output.readText())
        } finally {
            output.delete()
        }
    }

    private fun assertDamage(expected: IntRange, attacker: String, move: String) {
        val result = calculate(attacker, move)
        assertTrue("$attacker $move: $result", result is CalcBridgeResult.Success)
        result as CalcBridgeResult.Success
        assertEquals("$attacker $move", expected, result.minDamage..result.maxDamage)
        assertTrue(result.description, result.description.contains("${expected.first}-${expected.last}"))
    }

    @Test
    fun singleHitMove() = assertDamage(91..108, "Pikachu", "Thunderbolt")

    @Test
    fun multiHitMovesReportTheirTotal() {
        assertDamage(22..26, "Pikachu", "Double Kick")
        assertDamage(56..68, "Hitmonlee", "Double Kick")
    }

    @Test
    fun engineErrorsStayFailures() {
        assertTrue(calculate("NotAPokemon", "Thunderbolt") is CalcBridgeResult.Failure)
    }
}
