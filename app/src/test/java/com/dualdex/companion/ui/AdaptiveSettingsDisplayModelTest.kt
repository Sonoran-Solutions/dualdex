package com.dualdex.companion.ui

import com.dualdex.adaptive.ExternalMonitorRole
import com.dualdex.adaptive.UserLayoutOverride
import com.dualdex.settings.CompanionToggleShortcut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveSettingsDisplayModelTest {
    private val model = AdaptiveSettingsDisplayModel

    @Test fun layoutPickerCoversEveryOverrideInDisplayOrder() {
        assertEquals(UserLayoutOverride.entries.toSet(), model.layouts.toSet())
        assertEquals(
            listOf("Auto", "Docked Split", "50/50 Crease", "Clamshell Tabletop", "Fullscreen"),
            model.layouts.map(model::layoutLabel)
        )
        assertEquals("Fullscreen", model.layoutLabel(UserLayoutOverride.GAME_FULLSCREEN))
        assertEquals("50/50 Crease", model.layoutLabel(UserLayoutOverride.CREASE_EQUAL_SPLIT))
    }

    @Test fun monitorAndShortcutLabelsMatchTheirSegmentOrder() {
        assertEquals(listOf("Companion", "Game"), ExternalMonitorRole.entries.map(model::monitorLabel))
        assertEquals(listOf("L3", "R3", "Off"), CompanionToggleShortcut.entries.map(model::shortcutLabel))
        assertEquals("Physical controller mapping (gamepads & dual-screen handhelds)", model.CONTROLLER_SUBTITLE)
    }

    @Test fun scaleStepsRoundTripAndClamp() {
        assertEquals(listOf(0.80f, 0.90f, 1f, 1.12f, 1.25f), model.scaleSteps)
        assertEquals(listOf("80%", "90%", "100%", "112%", "125%"), model.scaleSteps.map(model::percentLabel))
        model.scaleSteps.forEachIndexed { index, step -> assertEquals(index, model.scaleIndex(step)) }
        assertEquals(0, model.scaleIndex(-1f))
        assertEquals(1, model.scaleIndex(0.85f))
        assertEquals(2, model.scaleIndex(1.059f))
        assertEquals(3, model.scaleIndex(1.06f))
        assertEquals(4, model.scaleIndex(2f))
        assertEquals(2, model.scaleIndex(Float.NaN))
    }

    @Test fun opacityStepsRoundTripAndClamp() {
        assertEquals(listOf(0.25f, 0.40f, 0.55f, 0.72f, 0.90f), model.opacitySteps)
        assertEquals(listOf("25%", "40%", "55%", "72%", "90%"), model.opacitySteps.map(model::percentLabel))
        model.opacitySteps.forEachIndexed { index, step -> assertEquals(index, model.opacityIndex(step)) }
        assertEquals(0, model.opacityIndex(0f))
        assertEquals(1, model.opacityIndex(0.42f))
        assertEquals(2, model.opacityIndex(0.634f))
        assertEquals(3, model.opacityIndex(0.635f))
        assertEquals(4, model.opacityIndex(1f))
        assertEquals(2, model.opacityIndex(Float.NaN))
        assertEquals("73%", model.percentLabel(0.726f))
    }

    @Test fun segmentsStayAtLeast48DpWideOnNarrowPanes() {
        // Screen padding, card padding and the control's own padding, both sides of each.
        val chrome = 32 + 16 + 4
        for (steps in listOf(model.scaleSteps, model.opacitySteps, model.deadzoneSteps, model.offsetSteps)) {
            assertEquals("three segments, then two", 3, segmentColumns(280 - chrome, steps.size, 48))
        }
        for (density in listOf(1f, 1.5f, 2.625f, 3f)) for (pane in 200..480 step 4) for (count in 2..6) {
            val available = ((pane - chrome) * density).toInt()
            val target = (48 * density).toInt()
            val columns = segmentColumns(available, count, target)
            assertTrue("$count in $pane dp @$density: $columns", columns in 1..count && available / columns >= target)
            if (available >= count * target) assertEquals("one row wherever it fits", count, columns)
        }
        assertEquals("never zero columns", 1, segmentColumns(0, 5, 48))
        assertEquals(5, segmentColumns(308, 5, 48))
    }

    @Test fun touchCalibrationStepsRoundTripAndLabelTheirDirection() {
        model.deadzoneSteps.forEachIndexed { i, step -> assertEquals(i, model.deadzoneIndex(step)) }
        model.diagonalSteps.forEachIndexed { i, step -> assertEquals(i, model.diagonalIndex(step)) }
        model.offsetSteps.forEachIndexed { i, step -> assertEquals(i, model.offsetIndex(step)) }
        assertEquals(model.diagonalSteps.size, model.diagonalLabels.size)
        assertEquals("20%", model.percentLabel(model.deadzoneSteps[model.deadzoneIndex(Float.NaN)]))
        assertEquals("Balanced", model.diagonalLabels[model.diagonalIndex(Float.NaN)])
        assertEquals(0f, model.offsetSteps[model.offsetIndex(Float.POSITIVE_INFINITY)], 0f)
        assertEquals(
            listOf("Left 24", "Left 12", "0", "Right 12", "Right 24"),
            model.offsetSteps.map { model.offsetLabel(it, "Left", "Right") }
        )
    }
}
