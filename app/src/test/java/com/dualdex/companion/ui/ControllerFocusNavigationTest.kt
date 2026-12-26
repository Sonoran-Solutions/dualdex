package com.dualdex.companion.ui

import com.dualdex.companion.CompanionNavigation
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.ui.FocusDirection.DOWN
import com.dualdex.companion.ui.FocusDirection.LEFT
import com.dualdex.companion.ui.FocusDirection.RIGHT
import com.dualdex.companion.ui.FocusDirection.UP
import com.dualdex.companion.ui.FocusRegion.CONTENT
import com.dualdex.companion.ui.FocusRegion.HEADER
import com.dualdex.companion.ui.FocusRegion.NAV_BAR
import com.dualdex.companion.ui.FocusRegion.SINK
import com.dualdex.pokemon.LocationStrategy
import com.dualdex.pokemon.RegionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Walks a model of the shell (header buttons, a grid of content controls, the tab bar) using only
 * [CompanionFocusPolicy] decisions, the way the view does, and proves there is no focus trap.
 */
class ControllerFocusNavigationTest {
    private val primary = CompanionNavigation.primaryTabs

    /** [index] is the header button, the content cell, or the primary tab. */
    private data class Spot(val region: FocusRegion, val index: Int = 0)

    /** One screen: [rows] x [columns] controls, possibly none, with a [headers]-button header. */
    private class Shell(val tab: CompanionTab, val rows: Int, val columns: Int, val headers: Int = 2) {
        val selected = CompanionNavigation.primaryTabs.indexOf(CompanionNavigation.primaryTabFor(tab))
        val cells = rows * columns

        /** The geometric candidate Android would offer, or null at the edge of the window. */
        private fun neighbour(from: Spot, direction: FocusDirection): Spot? = when (from.region) {
            CONTENT -> {
                val row = from.index / columns
                val column = from.index % columns
                when (direction) {
                    LEFT -> if (column > 0) Spot(CONTENT, from.index - 1) else null
                    RIGHT -> if (column < columns - 1) Spot(CONTENT, from.index + 1) else null
                    UP -> if (row > 0) Spot(CONTENT, from.index - columns) else if (headers > 0) Spot(HEADER) else null
                    DOWN -> if (row < rows - 1) Spot(CONTENT, from.index + columns) else Spot(NAV_BAR, 0)
                }
            }
            HEADER -> when (direction) {
                LEFT -> if (from.index > 0) Spot(HEADER, from.index - 1) else null
                RIGHT -> if (from.index < headers - 1) Spot(HEADER, from.index + 1) else null
                else -> null
            }
            else -> null
        }

        private fun contentTarget(from: FocusRegion): Spot = when {
            cells > 0 -> Spot(CONTENT)
            CompanionFocusPolicy.emptyPaneExit(from) == HEADER && headers > 0 -> Spot(HEADER)
            else -> Spot(NAV_BAR, selected)
        }

        fun press(from: Spot, direction: FocusDirection): Spot {
            val next = neighbour(from, direction)
            val tabs = CompanionNavigation.primaryTabs.size
            return when (CompanionFocusPolicy.resolveMove(from.region, direction, next?.region)) {
                FocusMove.NEIGHBOUR -> next!!
                FocusMove.CONTENT_TARGET -> contentTarget(from.region)
                FocusMove.SELECTED_TAB -> Spot(NAV_BAR, selected)
                FocusMove.PREVIOUS_TAB -> Spot(NAV_BAR, Math.floorMod(from.index - 1, tabs))
                FocusMove.NEXT_TAB -> Spot(NAV_BAR, (from.index + 1) % tabs)
                FocusMove.STAY -> from
            }
        }

        fun reachableFrom(start: Spot): Set<Spot> {
            val seen = linkedSetOf(start)
            val queue = ArrayDeque(listOf(start))
            while (queue.isNotEmpty()) {
                val spot = queue.removeFirst()
                for (direction in FocusDirection.values()) press(spot, direction).let { if (seen.add(it)) queue.add(it) }
            }
            return seen
        }

        fun everySpot(): List<Spot> = List(headers) { Spot(HEADER, it) } + List(cells) { Spot(CONTENT, it) } +
            CompanionNavigation.primaryTabs.indices.map { Spot(NAV_BAR, it) }
    }

    private fun everyShell() = CompanionTab.values().flatMap { tab ->
        listOf(0 to 0, 1 to 1, 6 to 1, 1 to 5, 3 to 2, 5 to 6).flatMap { (rows, columns) ->
            listOf(0, 2).map { headers -> Shell(tab, rows, columns, headers) }
        }
    }

    @Test
    fun everyControlOnEveryScreenIsReachableAndCanBeLeft() {
        for (shell in everyShell()) {
            val all = shell.everySpot().toSet()
            for (start in shell.everySpot() + Spot(SINK)) {
                assertEquals(
                    "${shell.tab} ${shell.rows}x${shell.columns} headers=${shell.headers} from $start",
                    all, shell.reachableFrom(start) - Spot(SINK)
                )
            }
        }
    }

    @Test
    fun leavingContentDownwardsLandsOnTheTabOfThisScreen() {
        for (tab in CompanionTab.values()) {
            val shell = Shell(tab, 2, 3)
            val bar = shell.press(Spot(CONTENT, 5), DOWN)
            assertEquals(CompanionNavigation.primaryTabFor(tab), primary[bar.index])
            assertEquals(CONTENT, shell.press(bar, UP).region)
        }
    }

    @Test
    fun shoulderButtonsCycleEveryPrimaryTabAndWrap() {
        var tab = primary.first()
        val forward = primary.map { tab.also { tab = CompanionFocusPolicy.cycle(it, 1) } }
        assertEquals(primary, forward)
        assertEquals(primary.first(), tab)
        assertEquals(primary.last(), CompanionFocusPolicy.cycle(primary.first(), -1))
        for (each in primary) {
            assertEquals(each, CompanionFocusPolicy.cycle(CompanionFocusPolicy.cycle(each, 1), -1))
        }
    }

    @Test
    fun secondaryScreensCycleFromMoreAndBackOutToIt() {
        val secondary = CompanionTab.values().filter { it !in primary }
        assertEquals(10, secondary.size)
        assertTrue(CompanionTab.CHAMPIONS in secondary)
        for (tab in secondary) {
            assertEquals(CompanionFocusPolicy.cycle(CompanionTab.MORE, 1), CompanionFocusPolicy.cycle(tab, 1))
            assertEquals(CompanionFocusPolicy.cycle(CompanionTab.MORE, -1), CompanionFocusPolicy.cycle(tab, -1))
            assertEquals(
                CompanionBackStep.RETURN_TO_MORE,
                CompanionFocusPolicy.resolveBack(hasDocsHistory = false, hasDetail = false, isSecondaryScreen = true, focus = CONTENT)
            )
        }
    }

    /** Repeated Back always terminates at the tab bar and closes exactly one level per press. */
    @Test
    fun backUnwindsOneLevelAtATimeAndTerminates() {
        for (docs in listOf(false, true)) for (detail in listOf(false, true)) for (second in listOf(false, true)) {
            for (start in FocusRegion.values()) {
                var hasDocs = docs
                var hasDetail = detail
                var isSecondary = second
                var focus = start
                val steps = generateSequence {
                    CompanionFocusPolicy.resolveBack(hasDocs, hasDetail, isSecondary, focus)
                        .takeIf { it != CompanionBackStep.NONE }
                        ?.also {
                            when (it) {
                                CompanionBackStep.DOCS_HISTORY -> hasDocs = false
                                CompanionBackStep.CLOSE_DETAIL -> hasDetail = false
                                CompanionBackStep.RETURN_TO_MORE -> isSecondary = false
                                else -> focus = NAV_BAR
                            }
                        }
                }.take(10).toList()
                assertEquals("each step once", steps.distinct(), steps)
                assertEquals("in unwinding order", steps.sorted(), steps)
                assertTrue(!hasDocs && !hasDetail && !isSecondary && focus in setOf(NAV_BAR, SINK))
            }
        }
    }

    @Test
    fun nestedControlsOpenTowardsTheirOwnSide() {
        assertEquals(RIGHT, CompanionFocusPolicy.nestedDirection(0.4f, 0.1f))
        assertEquals(LEFT, CompanionFocusPolicy.nestedDirection(-0.4f, 0.1f))
        assertEquals(DOWN, CompanionFocusPolicy.nestedDirection(0.1f, 0.4f))
        assertEquals(UP, CompanionFocusPolicy.nestedDirection(0.1f, -0.4f))
        FocusDirection.values().forEach { assertEquals(it, it.opposite.opposite) }
    }

    @Test
    fun focusFollowsTheSameControlAcrossARebuild() {
        assertEquals(2, CompanionFocusPolicy.restoredIndex(1, "Zubat", listOf("All", "Abra", "Zubat")))
        assertEquals("nearest duplicate", 3, CompanionFocusPolicy.restoredIndex(4, "Edit", listOf("Edit", "a", "b", "Edit")))
        assertEquals("row removed", 1, CompanionFocusPolicy.restoredIndex(1, "Gone", listOf("a", "b", "c")))
        assertEquals("list shrank", 0, CompanionFocusPolicy.restoredIndex(7, "Gone", listOf("a")))
        assertEquals("unlabelled", 1, CompanionFocusPolicy.restoredIndex(1, null, listOf(null, null)))
        assertNull(CompanionFocusPolicy.restoredIndex(3, "a", emptyList()))
        assertNull(CompanionFocusPolicy.restoredIndex(-1, "a", listOf("a")))
    }

    private fun keys(vararg labels: String, ids: Map<Int, Any> = emptyMap()) =
        labels.mapIndexed { index, label -> FocusKey(ids[index], label, index) }

    /** Returning to a tab finds the control in a rebuilt hierarchy, independently per destination. */
    @Test
    fun everyDestinationRestoresItsOwnControlAfterARebuild() {
        val memory = FocusMemory<Pair<CompanionTab, Boolean>>()
        val pokedex = CompanionTab.POKEDEX to false
        val more = CompanionTab.MORE to false
        val achievements = CompanionTab.MORE to true
        memory.remember(pokedex, FocusKey(25, "Number 25, Pikachu, seen", 3))
        memory.remember(more, FocusKey(null, "Settings", 2))
        memory.remember(achievements, FocusKey(null, "Sign in", 0))

        // Rebuilt with a new row above, and Pikachu's own label changed because it was caught.
        val rebuilt = keys(
            "All", "Seen", "Show more", "Number 24, Arbok", "Number 25, Pikachu, caught",
            ids = mapOf(3 to 24, 4 to 25)
        )
        assertEquals(4, memory.resolve(pokedex, rebuilt))
        assertEquals(1, memory.resolve(more, keys("Guide", "Settings", "Saves")))
        assertEquals(0, memory.resolve(achievements, keys("Sign in", "Settings")))
        assertNull("never visited", memory.resolve(CompanionTab.BAG to false, rebuilt))
        assertNull("nothing left", memory.resolve(pokedex, emptyList()))
        assertEquals("position when the control is gone", 1, memory.resolve(pokedex, keys("a", "b")))
    }

    @Test
    fun openingAPokedexEntryFocusesTheCardAndClosingReturnsToTheRow() {
        val rows = keys("Number 1", "Number 4, seen", "Number 7", ids = mapOf(0 to 1, 1 to 4, 2 to 7))
        val card = keys("Close Charmander details")
        val focus = DetailFocus()

        assertEquals("into the card, not back to the row", 0, focus.opened(rows[1], card))
        val rebuilt = keys("Number 1", "Number 2", "Number 4, caught", ids = mapOf(0 to 1, 1 to 2, 2 to 4))
        assertEquals("same species in the rebuilt list", 2, focus.closed(rebuilt))
        assertNull("only once", focus.closed(rebuilt))

        // Opening another row while a card is open returns to the latest one.
        focus.opened(rows[0], card)
        focus.opened(rows[2], card)
        assertEquals(2, focus.closed(rows))

        focus.opened(rows[2], card)
        assertEquals("row filtered out", 0, focus.closed(rows.take(1)))
        focus.opened(rows[2], card)
        assertNull("empty list", focus.closed(emptyList()))
        assertNull("card without controls", focus.opened(rows[0], emptyList()))
    }

    @Test
    fun mapAreaButtonsVisitEverySectionOfEveryCanvas() {
        for (strategy in LocationStrategy.values()) for (region in RegionId.values()) {
            val sections = MapScreenPresenter.sectionsFor(strategy, region)
            for (step in listOf(1, -1)) {
                val visited = generateSequence(MapScreenPresenter.adjacentSection(sections, null, step)) {
                    MapScreenPresenter.adjacentSection(sections, it, step)
                }.take(sections.size).map { it.id }.toSet()
                assertEquals("$strategy $region", sections.map { it.id }.toSet(), visited)
            }
        }
        assertNull(MapScreenPresenter.adjacentSection(emptyList(), null, 1))
        assertNotNull(MapScreenPresenter.adjacentSection(
            MapScreenPresenter.sectionsFor(LocationStrategy.HEART_AND_SOUL_205, RegionId.JOHTO), null, 1
        ))
    }
}
