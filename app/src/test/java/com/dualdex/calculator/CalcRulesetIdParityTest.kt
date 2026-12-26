package com.dualdex.calculator

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class CalcRulesetIdParityTest {
    @Test
    fun kotlinSlotsMatchNativeEnum() {
        val header = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "native/include/js_calc_engine.h") }
            .first { it.isFile }.readText()
        val native = Regex("""(?m)^\s*JS_CALC_RULESET_(\w+)\s*=\s*(\d+)\s*(?=,|$)""")
            .findAll(header).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        val slots = mapOf(
            "DEFAULT" to CalcRulesetId.DEFAULT,
            "GEN12" to CalcRulesetId.GEN12,
            "GEN45" to CalcRulesetId.GEN45,
            "CHAMPIONS" to CalcRulesetId.CHAMPIONS,
            "GEN69" to CalcRulesetId.GEN69
        )
        assertEquals((0 until slots.size).toList(), slots.values.toList())
        assertEquals(slots + ("COUNT" to slots.size), native)
        CalcEngine.entries.forEach { assertEquals(slots.getValue(it.name), it.nativeId) }
        ModernCalcEngine.entries.forEach { assertEquals(slots.getValue(it.name), it.nativeId) }
    }
}
