package com.dualdex.calculator

import com.dualdex.companion.ui.CalcTabScreenView
import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.LiveBattlerTypeEncoding
import com.dualdex.pokemon.hns.BattlerRuntimeObservation
import com.dualdex.pokemon.hns.HnsBattlerRuntimeState
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CalcLiveFieldResolverTest {

    private fun bundledProfile(id: String): RomHackProfile {
        val file = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles/$id.json") }
            .first { it.isFile }
        return ProfileLoader.parseProfile(file.readText())
    }

    private fun liveSnap(
        encoding: LiveBattlerTypeEncoding,
        partySlot: Int = 0,
        battlerIndex: Int = 0,
        status: LiveBattlerStatus = LiveBattlerStatus.OBSERVED,
        battlersCount: Int = 2,
        moves: List<Int> = listOf(53, 163, 0, 0),
        fieldStateObserved: Boolean = true,
        battleWeather: Int = 0,
        fieldStatuses: Int = 0,
        sideStatus: Int = 0,
        statuses3: Int = 0,
        statuses4: Int = 0,
        extraBattleFlags: Int = 0
    ): LiveBattlerSnapshot = LiveBattlerSnapshot(
        status = status,
        battlerIndex = battlerIndex,
        partySlot = partySlot,
        battlersCount = battlersCount,
        typeEncoding = encoding,
        species = 6,
        attack = 120,
        defense = 95,
        speed = 118,
        spAttack = 130,
        spDefense = 100,
        hp = 140,
        maxHp = 160,
        level = 50,
        moves = moves,
        fieldStateObserved = fieldStateObserved,
        battleWeather = battleWeather,
        fieldStatuses = fieldStatuses,
        sideStatus = sideStatus,
        statuses3 = statuses3,
        statuses4 = statuses4,
        extraBattleFlags = extraBattleFlags
    )

    private fun hnsObs(
        battlerIndex: Int,
        partySlot: Int,
        weather: Int = 0,
        sideStatuses: Int = 0,
        weatherReadable: Boolean = true,
        sideStatusesReadable: Boolean = true
    ): BattlerRuntimeObservation = BattlerRuntimeObservation(
        state = HnsBattlerRuntimeState(
            status = HnsBattlerRuntimeStatus.OBSERVED,
            battlerIndex = battlerIndex,
            partySlot = partySlot,
            battlersCount = 2,
            battlersCountReadable = true,
            weatherReadable = weatherReadable,
            battleWeather = weather,
            sideStatusesReadable = sideStatusesReadable,
            sideStatuses = sideStatuses
        )
    )

    @Test
    fun `CFRU live weather and defender screens sync to Live auto and Odyssey Sand warns`() {
        val unbound = bundledProfile("unbound")
        val pClear = liveSnap(LiveBattlerTypeEncoding.CFRU, statuses3 = 0x00080000)
        val eClear = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1, statuses3 = 0x00080000)

        val clearUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound,
            inBattle = true,
            isExactHns = false,
            isPcBoxHypothetical = false,
            selectedPartySlot = 0,
            manualWeather = "Sun",
            manualHasScreens = true,
            livePlayerBattler = pClear,
            liveEnemyBattler = eClear
        )
        assertTrue(clearUi.isLiveControlled)
        assertNull("Live clear must override manual Sun", clearUi.displayWeather)
        assertFalse(clearUi.displayReflect)
        assertFalse(clearUi.displayLightScreen)
        assertFalse(clearUi.displayAnyScreen)
        assertFalse(clearUi.isWarning)
        assertEquals("Live (auto): Clear · No Screens", clearUi.statusNote)
        assertEquals("Live (auto): No Screens", clearUi.screensCheckboxLabel)

        // Rain + Reflect only
        val rainReflectUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound,
            inBattle = true,
            isExactHns = false,
            isPcBoxHypothetical = false,
            selectedPartySlot = 0,
            manualWeather = null,
            manualHasScreens = false,
            livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battleWeather = 0x0001, statuses3 = 0x00080000),
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1, battleWeather = 0x0001, sideStatus = 0x0001, statuses3 = 0x00080000)
        )
        assertTrue(rainReflectUi.isLiveControlled)
        assertEquals("Rain", rainReflectUi.displayWeather)
        assertTrue(rainReflectUi.displayReflect)
        assertFalse(rainReflectUi.displayLightScreen)
        assertTrue(rainReflectUi.displayAnyScreen)
        assertFalse(rainReflectUi.isWarning)
        assertEquals("Live (auto): Rain · Reflect", rainReflectUi.statusNote)
        assertEquals("Live (auto): Reflect", rainReflectUi.screensCheckboxLabel)

        // Sun + Light Screen only
        val sunLsUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound,
            inBattle = true,
            isExactHns = false,
            isPcBoxHypothetical = false,
            selectedPartySlot = 0,
            manualWeather = null,
            manualHasScreens = false,
            livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battleWeather = 0x0020, statuses3 = 0x00080000),
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1, battleWeather = 0x0020, sideStatus = 0x0002, statuses3 = 0x00080000)
        )
        assertEquals("Sun", sunLsUi.displayWeather)
        assertFalse(sunLsUi.displayReflect)
        assertTrue(sunLsUi.displayLightScreen)
        assertEquals("Live (auto): Sun · Light Screen", sunLsUi.statusNote)
        assertEquals("Live (auto): Light Screen", sunLsUi.screensCheckboxLabel)

        // Sand + Both screens: modelled on Unbound, unmodelled warning on Odyssey
        val pSand = liveSnap(LiveBattlerTypeEncoding.CFRU, battleWeather = 0x0008)
        val eSandBoth = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1, battleWeather = 0x0008, sideStatus = 0x0003)
        val unboundSand = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
            livePlayerBattler = pSand, liveEnemyBattler = eSandBoth
        )
        assertEquals("Sand", unboundSand.displayWeather)
        assertTrue(unboundSand.displayReflect && unboundSand.displayLightScreen)
        assertFalse(unboundSand.isWarning)
        assertEquals("Live (auto): Sand · Reflect + Light Screen", unboundSand.statusNote)

        val odyssey = bundledProfile("pokemon_odyssey")
        val odysseySand = CalcLiveFieldResolver.resolveUiState(
            profile = odyssey, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
            livePlayerBattler = pSand, liveEnemyBattler = eSandBoth
        )
        assertTrue(odysseySand.isLiveControlled)
        assertNull(odysseySand.displayWeather)
        assertTrue("Odyssey Sand must warn as unmodelled", odysseySand.isWarning)
        assertTrue(odysseySand.statusNote.contains("Unmodelled weather"))
    }

    @Test
    fun `Expansion Trio and ROWE clear syncs cleanly while non-zero weather and volatiles warn`() {
        val imperium = bundledProfile("emerald_imperium")
        val rowe = bundledProfile("rowe")

        val impClearReflect = CalcLiveFieldResolver.resolveUiState(
            profile = imperium,
            inBattle = true,
            isExactHns = false,
            isPcBoxHypothetical = false,
            selectedPartySlot = 0,
            manualWeather = "Rain",
            manualHasScreens = false,
            livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, battleWeather = 0),
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, battlerIndex = 1, battleWeather = 0, sideStatus = 0x0001)
        )
        assertTrue(impClearReflect.isLiveControlled)
        assertNull(impClearReflect.displayWeather)
        assertTrue(impClearReflect.displayReflect)
        assertFalse(impClearReflect.displayLightScreen)
        assertFalse(impClearReflect.isWarning)
        assertEquals("Live (auto): Clear · Reflect", impClearReflect.statusNote)

        for ((w, expectedWeather) in listOf(0x0001 to "Rain", 0x0010 to "Sand", 0x0040 to "Sun")) {
            val impW = CalcLiveFieldResolver.resolveUiState(
                profile = imperium, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
                selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
                livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, battleWeather = w),
                liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, battlerIndex = 1, battleWeather = w)
            )
            assertFalse("Expansion ordinary weather 0x${w.toString(16)} must sync", impW.isWarning)
            assertEquals(expectedWeather, impW.displayWeather)
        }
        for (w in listOf(0x0002, 0x0008, 0x0020, 0x1000, 0x0005)) {
            val impUnmodelled = CalcLiveFieldResolver.resolveUiState(
                profile = imperium, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
                selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
                livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, battleWeather = w),
                liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.EXPANSION_1BASED, battlerIndex = 1, battleWeather = w)
            )
            assertTrue("Expansion unmodelled weather 0x${w.toString(16)} must warn", impUnmodelled.isWarning)
            assertNull(impUnmodelled.displayWeather)
            assertTrue(impUnmodelled.statusNote.contains("Unmodelled weather"))
        }

        for ((w, expectedWeather) in listOf(0x0001 to "Rain", 0x0008 to "Sand", 0x0020 to "Sun")) {
            val roweW = CalcLiveFieldResolver.resolveUiState(
                profile = rowe, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
                selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
                livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.ROWE_0BASED, battleWeather = w),
                liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.ROWE_0BASED, battlerIndex = 1, battleWeather = w)
            )
            assertFalse("R.O.W.E. ordinary weather 0x${w.toString(16)} must sync", roweW.isWarning)
            assertEquals(expectedWeather, roweW.displayWeather)
        }
        for (w in listOf(0x0002, 0x0004, 0x0040, 0x0200, 0x0005)) {
            val roweUnmodelled = CalcLiveFieldResolver.resolveUiState(
                profile = rowe, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
                selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
                livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.ROWE_0BASED, battleWeather = w),
                liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.ROWE_0BASED, battlerIndex = 1, battleWeather = w)
            )
            assertTrue("R.O.W.E. unmodelled weather 0x${w.toString(16)} must warn", roweUnmodelled.isWarning)
            assertNull(roweUnmodelled.displayWeather)
            assertTrue(roweUnmodelled.statusNote.contains("Unmodelled weather"))
        }

        val emerald = bundledProfile("vanilla_emerald")
        for ((w, expectedWeather) in listOf(0x0001 to "Rain", 0x0008 to "Sand", 0x0020 to "Sun")) {
            val vanillaW = CalcLiveFieldResolver.resolveUiState(
                profile = emerald, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
                selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
                livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.VANILLA_GEN3, battleWeather = w),
                liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.VANILLA_GEN3, battlerIndex = 1, battleWeather = w)
            )
            assertFalse("Vanilla Gen III ordinary weather 0x${w.toString(16)} must sync", vanillaW.isWarning)
            assertEquals(expectedWeather, vanillaW.displayWeather)
        }
        for (w in listOf(0x0002, 0x0004, 0x0010, 0x0040, 0x0080, 0x0005)) {
            val vanillaUnmodelled = CalcLiveFieldResolver.resolveUiState(
                profile = emerald, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
                selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
                livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.VANILLA_GEN3, battleWeather = w),
                liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.VANILLA_GEN3, battlerIndex = 1, battleWeather = w)
            )
            assertTrue("Vanilla Gen III unmodelled weather 0x${w.toString(16)} must warn", vanillaUnmodelled.isWarning)
            assertNull(vanillaUnmodelled.displayWeather)
            assertTrue(vanillaUnmodelled.statusNote.contains("Unmodelled weather"))
        }

        // Unmodelled Aurora Veil, Terrain, Volatile, CFRU gimmick all warn
        val unbound = bundledProfile("unbound")
        val veilUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
            livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.CFRU),
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1, sideStatus = 0x1000)
        )
        assertTrue(veilUi.isWarning)
        assertTrue(veilUi.statusNote.contains("Unmodelled side status"))

        val terrainUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
            livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, fieldStatuses = 1),
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1, fieldStatuses = 1)
        )
        assertTrue(terrainUi.isWarning)
        assertTrue(terrainUi.statusNote.contains("Terrain/field active"))

        val gimmickUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 0, manualWeather = null, manualHasScreens = false,
            livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, extraBattleFlags = 2),
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1)
        )
        assertTrue(gimmickUi.isWarning)
        assertTrue(gimmickUi.statusNote.contains("Active gimmick/battle rule"))
    }

    @Test
    fun `leaving battle selecting bench mon PC Box Doubles and torn reads behave honestly`() {
        val unbound = bundledProfile("unbound")
        val pRain = liveSnap(LiveBattlerTypeEncoding.CFRU, partySlot = 0, battleWeather = 0x0001)
        val eRain = liveSnap(LiveBattlerTypeEncoding.CFRU, partySlot = 0, battlerIndex = 1, battleWeather = 0x0001)

        // 1. Out of battle restores preserved manual weather & screens
        val outOfBattle = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = false, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 0, manualWeather = "Hail", manualHasScreens = true,
            livePlayerBattler = pRain, liveEnemyBattler = eRain
        )
        assertFalse(outOfBattle.isLiveControlled)
        assertEquals("Hail", outOfBattle.displayWeather)
        assertTrue(outOfBattle.displayReflect && outOfBattle.displayLightScreen)
        assertEquals(CalcLiveFieldResolver.MANUAL_SCREENS_LABEL, outOfBattle.screensCheckboxLabel)
        assertEquals(CalcLiveFieldResolver.MANUAL_FIELD_NOTE, outOfBattle.statusNote)

        // 2. Selecting bench mon (slot 2 while active player is slot 0) restores manual toggles immediately
        val benchUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 2, manualWeather = "Sun", manualHasScreens = true,
            livePlayerBattler = pRain, liveEnemyBattler = eRain
        )
        assertFalse("Bench selection must restore manual toggles", benchUi.isLiveControlled)
        assertEquals("Sun", benchUi.displayWeather)
        assertTrue(benchUi.displayAnyScreen)

        // 3. PC Box hypothetical restores manual toggles
        val pcBoxUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = true, isExactHns = false, isPcBoxHypothetical = true,
            selectedPartySlot = 0, manualWeather = "Sand", manualHasScreens = false,
            livePlayerBattler = pRain, liveEnemyBattler = eRain
        )
        assertFalse(pcBoxUi.isLiveControlled)
        assertEquals("Sand", pcBoxUi.displayWeather)
        assertFalse(pcBoxUi.displayAnyScreen)

        // 4. Doubles AMBIGUOUS or unobserved field state does not lock controls to fake Live (auto)
        val doublesUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 0, manualWeather = "Sun", manualHasScreens = false,
            livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, status = LiveBattlerStatus.AMBIGUOUS, battlersCount = 4),
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1, status = LiveBattlerStatus.AMBIGUOUS, battlersCount = 4)
        )
        assertFalse(doublesUi.isLiveControlled)

        val unobservedUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 0, manualWeather = "Sun", manualHasScreens = false,
            livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, fieldStateObserved = false),
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1, fieldStateObserved = false)
        )
        assertFalse(unobservedUi.isLiveControlled)

        // 5. Torn read (weather disagrees between player and enemy) locks & warns unavailable
        val tornUi = CalcLiveFieldResolver.resolveUiState(
            profile = unbound, inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
            selectedPartySlot = 0, manualWeather = "Sun", manualHasScreens = false,
            livePlayerBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battleWeather = 0x0001),
            liveEnemyBattler = liveSnap(LiveBattlerTypeEncoding.CFRU, battlerIndex = 1, battleWeather = 0)
        )
        assertTrue(tornUi.isLiveControlled)
        assertTrue(tornUi.isWarning)
        assertNull(tornUi.displayWeather)
        assertTrue(tornUi.statusNote.contains("unavailable"))
    }

    @Test
    fun `HNS live field UI sync matches ordinary weather and screens and unlocks for bench`() {
        val hns = bundledProfile("heart_and_soul")
        val ids = HnsBattlerRuntimeStateIds

        val rainReflect = CalcLiveFieldResolver.resolveUiState(
            profile = hns,
            inBattle = true,
            isExactHns = true,
            isPcBoxHypothetical = false,
            selectedPartySlot = 1,
            manualWeather = "Sun",
            manualHasScreens = false,
            playerBattlerState = hnsObs(battlerIndex = 0, partySlot = 1, weather = ids.B_WEATHER_RAIN_NORMAL),
            enemyBattlerState = hnsObs(battlerIndex = 1, partySlot = 0, weather = ids.B_WEATHER_RAIN_NORMAL, sideStatuses = ids.SIDE_STATUS_REFLECT)
        )
        assertTrue(rainReflect.isLiveControlled)
        assertEquals("Rain", rainReflect.displayWeather)
        assertTrue(rainReflect.displayReflect)
        assertFalse(rainReflect.displayLightScreen)
        assertFalse(rainReflect.isWarning)
        assertEquals("Live (auto): Rain · Reflect", rainReflect.statusNote)

        // Primal Rain bit (1 << 2 = 0x4) warns as unmodelled
        val primalRain = CalcLiveFieldResolver.resolveUiState(
            profile = hns,
            inBattle = true,
            isExactHns = true,
            isPcBoxHypothetical = false,
            selectedPartySlot = 1,
            manualWeather = null,
            manualHasScreens = false,
            playerBattlerState = hnsObs(battlerIndex = 0, partySlot = 1, weather = 0x4),
            enemyBattlerState = hnsObs(battlerIndex = 1, partySlot = 0, weather = 0x4)
        )
        assertTrue(primalRain.isLiveControlled)
        assertTrue(primalRain.isWarning)
        assertNull(primalRain.displayWeather)

        // Selecting bench slot 0 unlocks manual toggles
        val benchHns = CalcLiveFieldResolver.resolveUiState(
            profile = hns,
            inBattle = true,
            isExactHns = true,
            isPcBoxHypothetical = false,
            selectedPartySlot = 0,
            manualWeather = "Sun",
            manualHasScreens = true,
            playerBattlerState = hnsObs(battlerIndex = 0, partySlot = 1, weather = ids.B_WEATHER_RAIN_NORMAL),
            enemyBattlerState = hnsObs(battlerIndex = 1, partySlot = 0, weather = ids.B_WEATHER_RAIN_NORMAL)
        )
        assertFalse(benchHns.isLiveControlled)
        assertEquals("Sun", benchHns.displayWeather)
        assertTrue(benchHns.displayAnyScreen)
    }

    @Test
    fun `authorized field suffix and displayed move IDs stay synced to live state`() {
        assertEquals("", CalcLiveFieldResolver.formatAuthorizedFieldSuffix(CalcFieldInput()))
        assertEquals(
            " [Weather: Rain] [Reflect]",
            CalcLiveFieldResolver.formatAuthorizedFieldSuffix(
                CalcFieldInput(weather = "Rain", defenderSide = SideConditions(isReflect = true))
            )
        )
        assertEquals(
            " [Light Screen]",
            CalcLiveFieldResolver.formatAuthorizedFieldSuffix(
                CalcFieldInput(weather = null, defenderSide = SideConditions(isLightScreen = true))
            )
        )
        assertEquals(
            " [Weather: Sun] [Reflect + Light Screen]",
            CalcLiveFieldResolver.formatAuthorizedFieldSuffix(
                CalcFieldInput(weather = "Sun", defenderSide = SideConditions(isReflect = true, isLightScreen = true))
            )
        )

        val partyMoves = intArrayOf(33, 45, 0, 0)
        val transformedLive = liveSnap(LiveBattlerTypeEncoding.CFRU, partySlot = 1, moves = listOf(53, 85, 0, 0))
        // Active non-H&S Singles battler uses live gBattleMons.moves[4]
        assertEquals(
            listOf(53, 85),
            CalcTabScreenView.resolveDisplayedMoves(
                inBattle = true,
                isExactHns = false,
                isPcBoxHypothetical = false,
                selectedPartySlot = 1,
                attackerMoves = partyMoves, attackerPp = null,
                livePlayerBattler = transformedLive
            ).map { it.id }
        )
        // Bench slot, out of battle, PC Box, or H&S falls back to attackerMoves
        assertEquals(
            listOf(33, 45),
            CalcTabScreenView.resolveDisplayedMoves(
                inBattle = true, isExactHns = false, isPcBoxHypothetical = false,
                selectedPartySlot = 0, attackerMoves = partyMoves, attackerPp = null, livePlayerBattler = transformedLive
            ).map { it.id }
        )
        assertEquals(
            listOf(33, 45),
            CalcTabScreenView.resolveDisplayedMoves(
                inBattle = false, isExactHns = false, isPcBoxHypothetical = false,
                selectedPartySlot = 1, attackerMoves = partyMoves, attackerPp = null, livePlayerBattler = transformedLive
            ).map { it.id }
        )
        assertEquals(
            listOf(33, 45),
            CalcTabScreenView.resolveDisplayedMoves(
                inBattle = true, isExactHns = true, isPcBoxHypothetical = false,
                selectedPartySlot = 1, attackerMoves = partyMoves, attackerPp = null, livePlayerBattler = transformedLive
            ).map { it.id }
        )
    }

    @Test
    fun `UI live field state stays in exact parity with CalcRequestBoundary authorization`() {
        val unbound = bundledProfile("unbound")
        val trust = RuntimeRomTrust.from(
            RomCompatibility.verified(unbound, unbound.sha256Hashes.first()),
            unbound.sha256Hashes.first()
        )
        val pSnap = liveSnap(
            encoding = LiveBattlerTypeEncoding.CFRU,
            partySlot = 0,
            battlerIndex = 0,
            moves = listOf(53, 163, 0, 0),
            battleWeather = 0x0001,
            statuses3 = 0x00080000
        ).copy(species = 6, type1 = 10, type2 = 2, type3 = 20, ability = 66)
        val eSnap = liveSnap(
            encoding = LiveBattlerTypeEncoding.CFRU,
            partySlot = 0,
            battlerIndex = 1,
            moves = listOf(56, 0, 0, 0),
            battleWeather = 0x0001,
            sideStatus = 0x0001,
            statuses3 = 0x00080000
        ).copy(species = 9, type1 = 11, type2 = 11, type3 = 20, ability = 47)

        val uiState = CalcLiveFieldResolver.resolveUiState(
            profile = unbound,
            inBattle = true,
            isExactHns = false,
            isPcBoxHypothetical = false,
            selectedPartySlot = 0,
            manualWeather = "Sun",
            manualHasScreens = false,
            livePlayerBattler = pSnap,
            liveEnemyBattler = eSnap
        )
        assertTrue(uiState.isLiveControlled)
        assertFalse(uiState.isWarning)
        assertEquals("Rain", uiState.displayWeather)
        assertTrue(uiState.displayReflect)
        assertFalse(uiState.displayLightScreen)

        val outcome = CalcRequestBoundary.build(
            profile = unbound,
            trust = trust,
            attacker = CalcInputPreparation.fromLiveBattler(pSnap, "Charizard"),
            defender = CalcInputPreparation.fromLiveBattler(eSnap, "Blastoise"),
            move = CalcMoveInput("Flamethrower"),
            field = CalcFieldInput(
                weather = "Sun",
                gameType = CalcGameTypes.SINGLES,
                defenderSide = SideConditions(isReflect = false, isLightScreen = true)
            ),
            activeBattle = true,
            battlePresence = com.dualdex.battle.BattlePresence.OBSERVED,
            livePlayerBattler = pSnap,
            liveEnemyBattler = eSnap
        )
        assertTrue("Expected Ready parity with UI state, got $outcome", outcome is CalcRequestOutcome.Ready)
        val ready = outcome as CalcRequestOutcome.Ready
        assertEquals(uiState.displayWeather, ready.request.field.weather)
        assertEquals(uiState.displayReflect, ready.request.field.defenderSide?.isReflect == true)
        assertEquals(uiState.displayLightScreen, ready.request.field.defenderSide?.isLightScreen == true)
        assertEquals(
            " [Weather: Rain] [Reflect]",
            CalcLiveFieldResolver.formatAuthorizedFieldSuffix(ready.request.field)
        )
    }
}
