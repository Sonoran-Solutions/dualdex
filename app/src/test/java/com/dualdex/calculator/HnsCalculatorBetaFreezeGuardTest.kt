package com.dualdex.calculator

import com.dualdex.pokemon.hns.HnsMoveMechanicsCategory
import com.dualdex.pokemon.hns.HnsMoveMechanicsRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * H&S calculator beta-freeze / post-beta monotonic-baseline guard
 * (`tools/hns-move-mechanics/calculator_beta_freeze.json`).
 *
 * After explicit project-owner approval lifting the pre-beta freeze on 2026-12-17
 * (`state == "lifted-by-owner"`), this guard enforces the 422-move `0.9.0-beta.1` snapshot
 * monotonically:
 * - Every frozen baseline move ID must remain admitted in its recorded family (no silent
 *   removals or family regressions).
 * - New post-beta move admissions beyond the 422 baseline are allowed cleanly.
 *
 * If the snapshot state is not lifted, exact equality against `admittedMoves` is enforced.
 * Set `DUALDEX_FREEZE_RECORD=true` only to regenerate the snapshot for a reviewed change.
 */
class HnsCalculatorBetaFreezeGuardTest {
    private val root get() = generateSequence(File(checkNotNull(System.getProperty("user.dir")))) { it.parentFile }
        .first { File(it, "ci.sh").isFile }
    private val snapshotFile get() = File(root, "tools/hns-move-mechanics/calculator_beta_freeze.json")

    /** Categories that are NOT admitted. Everything else in the registry is an admitted family. */
    private val notAdmitted = setOf(
        HnsMoveMechanicsCategory.UNSUPPORTED_STATE_DEPENDENT,
        HnsMoveMechanicsCategory.UNSUPPORTED_FORMULA_DIFFERENT,
        HnsMoveMechanicsCategory.ITEM_DEPENDENT_HANDLED_ELSEWHERE,
        HnsMoveMechanicsCategory.UNCLASSIFIED,
    )

    private fun observedAdmissions(): Map<Int, String> =
        (0..1000).mapNotNull { id ->
            val entry = HnsMoveMechanicsRegistry.classify(id)
            if (entry.category in notAdmitted) null else id to entry.category.name
        }.toMap()

    internal fun evaluateBaselineViolations(
        frozenBaseline: Map<Int, String>,
        observed: Map<Int, String>,
        lifted: Boolean
    ): List<String> {
        val violations = mutableListOf<String>()
        if (frozenBaseline.size < FROZEN_BASELINE_MOVE_COUNT) {
            violations += "Frozen baseline has ${frozenBaseline.size} moves; expected at least $FROZEN_BASELINE_MOVE_COUNT"
        }
        val missingIds = frozenBaseline.keys - observed.keys
        if (missingIds.isNotEmpty()) {
            violations += "Silent regression: baseline admitted move(s) removed: ${missingIds.sorted()}"
        }
        val changedFamilies = frozenBaseline.entries
            .filter { (id, expected) -> id in observed && observed[id] != expected }
            .sortedBy { it.key }
            .map { (id, expected) -> "$id ($expected -> ${observed[id]})" }
        if (changedFamilies.isNotEmpty()) {
            violations += "Silent regression: baseline admitted move family changed: $changedFamilies"
        }
        if (!lifted) {
            val extraIds = observed.keys - frozenBaseline.keys
            if (extraIds.isNotEmpty()) {
                violations += "Freeze is active; unexpected new admission(s): ${extraIds.sorted()}"
            }
        }
        return violations
    }

    @Test fun `admitted H and S move families preserve the 422 frozen beta baseline monotonically`() {
        val observed = observedAdmissions()
        val doc = JSONObject(snapshotFile.readText())
        if (System.getenv("DUALDEX_FREEZE_RECORD") == "true") {
            val map = JSONObject()
            observed.toSortedMap().forEach { (id, category) -> map.put(id.toString(), category) }
            doc.put("admittedMoves", map)
            snapshotFile.writeText(doc.toString(2) + "\n")
            return
        }

        val state = doc.optString("state")
        val lifted = state == LIFTED_STATE
        if (lifted) {
            assertEquals("Owner approval is required for lifted freeze state", "project-owner", doc.optString("liftedBy"))
            assertTrue("Lifted freeze state must record liftedDate", doc.optString("liftedDate").isNotBlank())
        } else {
            assertEquals("Unexpected freeze state in calculator_beta_freeze.json", FROZEN_STATE, state)
        }

        val frozen = doc.getJSONObject("admittedMoves")
        val frozenMap = frozen.keys().asSequence().associate { it.toInt() to frozen.getString(it) }
        assertTrue(
            "Baseline snapshot must contain at least $FROZEN_BASELINE_MOVE_COUNT admitted moves",
            frozenMap.size >= FROZEN_BASELINE_MOVE_COUNT
        )
        assertTrue(
            "Observed registry must preserve at least ${frozenMap.size} admitted moves",
            observed.size >= frozenMap.size
        )

        val violations = evaluateBaselineViolations(frozenMap, observed, lifted)
        assertEquals(
            "H&S calculator baseline guard failed:\n${violations.joinToString("\n")}",
            emptyList<String>(),
            violations
        )
    }

    @Test fun `monotonic baseline guard allows new post-beta admissions and catches regressions`() {
        val baseline = (1..FROZEN_BASELINE_MOVE_COUNT).associateWith { "ORDINARY_PROVEN_EQUIVALENT" }

        // Exact baseline passes under both lifted and frozen states.
        assertEquals(emptyList<String>(), evaluateBaselineViolations(baseline, baseline, lifted = true))
        assertEquals(emptyList<String>(), evaluateBaselineViolations(baseline, baseline, lifted = false))

        // Adding a new post-beta move passes when lifted, and fails when frozen.
        val expanded = baseline + (900 to "FIXED_SINGLE_HIT_RAPID_SPIN")
        assertEquals(emptyList<String>(), evaluateBaselineViolations(baseline, expanded, lifted = true))
        assertTrue(
            evaluateBaselineViolations(baseline, expanded, lifted = false)
                .any { "unexpected new admission" in it }
        )

        // Removing a baseline move fails even when lifted.
        val regressed = baseline - 229
        assertTrue(
            evaluateBaselineViolations(baseline, regressed, lifted = true)
                .any { "baseline admitted move(s) removed" in it && "229" in it }
        )

        // Reclassifying a baseline move fails even when lifted.
        val reclassified = baseline + (229 to "FIXED_SINGLE_HIT_BRINE")
        assertTrue(
            evaluateBaselineViolations(baseline, reclassified, lifted = true)
                .any { "baseline admitted move family changed" in it && "229" in it }
        )
    }

    companion object {
        private const val FROZEN_BASELINE_MOVE_COUNT = 422
        private const val LIFTED_STATE = "lifted-by-owner"
        private const val FROZEN_STATE = "effective-on-reviewed-PR-merge"
    }
}
