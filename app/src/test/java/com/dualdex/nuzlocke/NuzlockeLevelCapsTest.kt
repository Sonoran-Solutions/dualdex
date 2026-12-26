package com.dualdex.nuzlocke

import com.dualdex.battle.FIXTURE_SHA
import com.dualdex.battle.FakeBattleCore
import com.dualdex.battle.badgeCard
import com.dualdex.battle.fixtureMon
import com.dualdex.battle.fixtureProfile
import com.dualdex.battle.liveViewModel
import com.dualdex.companion.CompanionTab
import com.dualdex.pokemon.hns.HnsBattlerRuntimeState
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone

class NuzlockeLevelCapsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val gymRun = NuzlockeRunState(
        FIXTURE_SHA, enabled = true, levelCapMode = LevelCapMode.PROFILE_GYM_PROGRESSION
    )

    private fun capAt(profileId: String, badges: Int?, state: NuzlockeRunState = gymRun, liveTable: String? = null) =
        NuzlockeLevelCaps.evaluate(state, profileId, badges, liveTableId = liveTable)

    @Test
    fun badgeCountSelectsTheNextGymsCapForEveryGame() {
        val expected = mapOf(
            "vanilla_emerald" to listOf(15, 19, 24, 29, 31, 33, 42, 46, 58),
            "vanilla_firered" to listOf(14, 21, 24, 29, 43, 43, 47, 50, 63),
            "vanilla_leafgreen" to listOf(14, 21, 24, 29, 43, 43, 47, 50, 63),
            "vanilla_ruby" to listOf(15, 18, 23, 28, 31, 33, 42, 43, 58),
            "vanilla_sapphire" to listOf(15, 18, 23, 28, 31, 33, 42, 43, 58),
            "heart_and_soul" to listOf(11, 16, 21, 25, 31, 36, 38, 45, 56),
            "unbound" to listOf(15, 22, 29, 33, 43, 51, 55, 60, 66),
            "radical_red" to listOf(15, 27, 34, 44, 59, 68, 76, 81, 85)
        )
        expected.forEach { (profile, caps) ->
            assertEquals(profile, caps, (0..8).map { capAt(profile, it).cap })
            assertEquals("Gym 1", capAt(profile, 0).nextFight)
            assertEquals("Gym 8", capAt(profile, 7).nextFight)
            assertEquals("League", capAt(profile, 8).nextFight)
        }
    }

    @Test
    fun hacksWithoutTheirOwnTableNeverBorrowTheVanillaOne() {
        listOf("emerald_kaizo", "emerald_legacy", "ghost_grey", "rowe", "").forEach {
            val status = capAt(it, 3)
            assertNull(it, status.cap)
            assertNotNull(it, status.unavailableReason)
        }
    }

    @Test
    fun unknownBadgesGiveNoCapAndALiveCountBeatsAManualOne() {
        assertNull(capAt("vanilla_ruby", null).cap)
        assertNotNull(capAt("vanilla_ruby", null).unavailableReason)
        val manual = gymRun.copy(manualBadges = 2)
        assertEquals(BadgeCount(2, BadgeCountSource.MANUAL), capAt("vanilla_ruby", null, manual).badges)
        assertEquals(23, capAt("vanilla_ruby", null, manual).cap)
        assertEquals(BadgeCount(5, BadgeCountSource.LIVE), capAt("vanilla_ruby", 5, manual).badges)
        assertNull("an impossible read is not a badge count", capAt("vanilla_ruby", 9).cap)
    }

    @Test
    fun difficultyTablesAreSelectableAndTheGamesOwnSettingWins() {
        assertEquals(16, capAt("radical_red", 0, gymRun.copy(capTableId = "radical_red_hardcore")).cap)
        assertEquals(20, capAt("unbound", 0, gymRun.copy(capTableId = "unbound_difficult")).cap)
        assertEquals(8, capAt("heart_and_soul", 0, liveTable = "hns_hard").cap)
        assertEquals("another game's table is ignored", 15,
            capAt("vanilla_emerald", 0, gymRun.copy(capTableId = "unbound_difficult")).cap)
    }

    @Test
    fun unboundsFifthGymCapIsInForceAndTheEarlierCheckpointIsNoted() {
        val vanilla = capAt("unbound", 4)
        assertEquals(43, vanilla.cap)
        assertTrue(vanilla.note!!, vanilla.note!!.contains("Lv37 until Tarmigan Mansion"))
        val difficult = capAt("unbound", 4, gymRun.copy(capTableId = "unbound_difficult"))
        assertEquals(45, difficult.cap)
        assertTrue(difficult.note!!, difficult.note!!.contains("Lv40 until Tarmigan Mansion"))
    }

    @Test
    fun impossibleManualBadgesAreTreatedAsNotSet() {
        listOf(9, -1, Int.MAX_VALUE, Int.MIN_VALUE).forEach {
            val status = capAt("vanilla_ruby", null, gymRun.copy(manualBadges = it))
            assertNull("$it", status.cap)
            assertNotNull("$it", status.unavailableReason)
            assertEquals("a live count still works", 15, capAt("vanilla_ruby", 0, gymRun.copy(manualBadges = it)).cap)
        }
    }

    @Test
    fun partyIsFlaggedWhenApproachingAtOrOverTheCap() {
        val fallen = fixtureMon(pid = 6L, level = 40, nickname = "Gone")
        val party = listOf(
            fixtureMon(pid = 1L, level = 13, nickname = "Fine"),
            fixtureMon(pid = 2L, level = 14, nickname = "Near"),
            fixtureMon(pid = 3L, level = 15, nickname = "Level"),
            fixtureMon(pid = 4L, level = 16, nickname = "Over"),
            fixtureMon(pid = 5L, level = 40, nickname = "Fainted", hp = 0),
            fallen,
            fixtureMon(pid = 7L, level = 40, nickname = "Egg", isEgg = true)
        )
        val key = monIdentityKey(fallen)
        val state = gymRun.copy(fallen = mapOf(key to FallenMon(key, 6, "Charizard", "Gone", 40, "Route 1", 1L)))
        val status = NuzlockeLevelCaps.evaluate(state, "vanilla_emerald", 0, party)
        assertEquals(
            listOf(
                LevelCapFlag("Near", 14, LevelCapFlagKind.APPROACHING),
                LevelCapFlag("Level", 15, LevelCapFlagKind.AT_CAP),
                LevelCapFlag("Over", 16, LevelCapFlagKind.OVER)
            ),
            status.flags
        )
        assertEquals(listOf("Over"), status.overCap.map { it.name })
        assertTrue(NuzlockeLevelCaps.evaluate(state.copy(levelCapMode = LevelCapMode.OFF), "vanilla_emerald", 0, party).flags.isEmpty())
    }

    @Test
    fun presetsSwitchRulesWithoutDiscardingACustomCap() {
        val tracker = NuzlockeTracker(NuzlockeRunState(FIXTURE_SHA, enabled = true, dupesClause = false))
        assertTrue(tracker.applyPreset(NuzlockePreset.HARDCORE))
        assertTrue(tracker.state.dupesClause)
        assertEquals(LevelCapMode.PROFILE_GYM_PROGRESSION, tracker.state.levelCapMode)
        val rules = NuzlockePreset.HARDCORE.rules.joinToString()
        listOf("Set", "No Bag items", "Level cap", "Dupes Clause").forEach { assertTrue(it, rules.contains(it)) }

        assertTrue(tracker.applyPreset(NuzlockePreset.STANDARD))
        assertEquals(LevelCapMode.OFF, tracker.state.levelCapMode)

        tracker.setLevelCap(40)
        tracker.applyPreset(NuzlockePreset.HARDCORE)
        assertEquals(LevelCapMode.CUSTOM to 40, tracker.state.levelCapMode to tracker.state.levelCap)
    }

    @Test
    fun theOldCapSetterStillMeansCustomOrOff() {
        val tracker = NuzlockeTracker(gymRun)
        assertTrue(tracker.setLevelCap(20))
        assertEquals(LevelCapMode.CUSTOM, tracker.state.levelCapMode)
        assertTrue(tracker.setLevelCap(null))
        assertEquals(LevelCapMode.OFF, tracker.state.levelCapMode)
        assertFalse(tracker.setLevelCap(null))
        assertFalse("only gym mode follows the badge count", tracker.syncGymCap(24))
    }

    @Test
    fun filesSavedBeforeCapModesKeepTheirMeaning() {
        val store = NuzlockeStore(tempFolder.newFolder("legacy"))
        fun legacy(cap: String) = """
            {"schemaVersion":1,"romSha256":"$FIXTURE_SHA","enabled":true,"dupesClause":false,"levelCap":$cap,
             "encounters":[{"areaKey":"0:16","areaName":"Route 101","speciesId":263,"speciesName":"Zigzagoon",
               "level":3,"outcome":"CAUGHT","recordedAtMs":5}],
             "fallen":[{"monKey":"1:2","speciesId":25,"speciesName":"Pikachu","nickname":"Sparky","level":9,
               "areaName":"Route 102","fallenAtMs":6}]}
        """
        val capped = store.decode(legacy("24"), FIXTURE_SHA)!!
        assertEquals(LevelCapMode.CUSTOM to 24, capped.levelCapMode to capped.levelCap)
        assertEquals(NuzlockePreset.STANDARD, capped.preset)
        assertEquals("Route 101", capped.encounters.getValue("0:16").areaName)
        assertEquals("Sparky", capped.fallen.getValue("1:2").nickname)
        assertEquals(LevelCapMode.OFF, store.decode(legacy("null"), FIXTURE_SHA)!!.levelCapMode)
    }

    @Test
    fun newFieldsRoundTripUnderTheOriginalSchemaAndBadValuesFallBack() {
        val dir = tempFolder.newFolder("roundtrip")
        val store = NuzlockeStore(dir)
        val state = gymRun.copy(
            levelCap = 33, preset = NuzlockePreset.HARDCORE, manualBadges = 3, capTableId = "unbound_difficult"
        )
        assertTrue(store.save(FIXTURE_SHA, state))
        assertEquals(state, NuzlockeStore(dir).load(FIXTURE_SHA))

        val json = JSONObject(File(dir, "$FIXTURE_SHA.json").readText())
        assertEquals("older builds must still accept the file", 1, json.getInt("schemaVersion"))
        json.put("levelCapMode", "FROM_THE_FUTURE").put("preset", "???").put("manualBadges", 99)
        val decoded = store.decode(json.toString(), FIXTURE_SHA)!!
        assertEquals(LevelCapMode.CUSTOM, decoded.levelCapMode)
        assertEquals(NuzlockePreset.STANDARD, decoded.preset)
        assertNull(decoded.manualBadges)
    }

    @Test
    fun exportListsEncountersCatchesMissesAndGraveyard() {
        fun enc(key: String, area: String, name: String, outcome: EncounterOutcome, at: Long) =
            key to AreaEncounter(key, area, 1, name, 5, outcome, at)
        val state = gymRun.copy(
            preset = NuzlockePreset.HARDCORE,
            encounters = mapOf(
                enc("0:2", "Route 2", "Pidgey", EncounterOutcome.MISSED, 2_000L),
                enc("0:1", "Route 1", "Rattata", EncounterOutcome.CAUGHT, 1_000L)
            ),
            fallen = mapOf("k" to FallenMon("k", 1, "Rattata", "Joey*\n# hi", 12, "Route 3", 86_400_000L))
        )
        val log = NuzlockeRunExport.toMarkdown(
            state, "Pokemon FireRed", capAt("vanilla_firered", 1, state), 172_800_000L, TimeZone.getTimeZone("UTC")
        )
        val lines = log.lines()
        assertEquals("# Nuzlocke Run: Pokemon FireRed", lines.first())
        assertTrue(log, "- Rules: Hardcore" in lines)
        assertTrue(log, "- Level cap: Lv21 (Gym 2, FireRed/LeafGreen)" in lines)
        assertTrue(log, "- Encounters: 2 · Caught: 1 · Missed: 1 · Deaths: 1" in lines)
        assertTrue(log, lines.indexOf("- Route 1: Rattata Lv5 (Caught, 1970-01-01)") in
            1 until lines.indexOf("- Route 2: Pidgey Lv5 (Missed, 1970-01-01)"))
        assertTrue(log, "- Rattata Lv5, Route 1" in lines)
        assertTrue(log, "- Pidgey Lv5, Route 2" in lines)
        assertTrue(log, "- Joey\\* \\# hi (Rattata) Lv12, Route 3, 1970-01-02" in lines)
        assertFalse("the ROM hash is not part of a shared log", log.contains(FIXTURE_SHA))
    }

    @Test
    fun exportOfAnEmptyRunSaysSo() {
        val log = NuzlockeRunExport.toMarkdown(
            NuzlockeRunState(FIXTURE_SHA), "Emerald", LevelCapStatus(LevelCapMode.OFF), 0L
        )
        assertEquals(4, log.lines().count { it == "None" })
        assertTrue(log.contains("- Level cap: Off"))
    }

    // --- Through the real poll ---------------------------------------------------------------

    @Test
    fun liveBadgesDriveTheCapOnlyWhileGymModeNeedsThem() {
        val core = FakeBattleCore().apply { presence = 0; card = badgeCard(2) }
        val vm = liveViewModel(core)
        vm.setNuzlockeEnabled(true)
        repeat(2) { vm.pollTick() }
        assertEquals("no extra reads without gym mode", 0, core.cardReads)

        vm.setNuzlockeLevelCapMode(LevelCapMode.PROFILE_GYM_PROGRESSION)
        assertNull(vm.nuzlockeLevelCapStatus().cap)
        vm.pollTick()
        val status = vm.nuzlockeLevelCapStatus()
        assertEquals(24, status.cap)
        assertEquals(BadgeCountSource.LIVE, status.badges!!.source)
        assertEquals("the Party tab reads the same number", 24, vm.nuzlockeState.value!!.levelCap)
        assertEquals(LevelCapFlagKind.OVER, status.flags.single().kind)

        core.card = badgeCard(3)
        vm.pollTick()
        assertEquals(29, vm.nuzlockeLevelCapStatus().cap)

        core.card = null
        vm.pollTick()
        assertEquals("a failed read is not zero badges", 29, vm.nuzlockeLevelCapStatus().cap)
    }

    @Test
    fun badgesAreForgottenWhenTheSessionChanges() {
        val core = FakeBattleCore().apply { presence = 0; card = badgeCard(4) }
        val vm = liveViewModel(core)
        vm.setNuzlockeEnabled(true)
        vm.setNuzlockeLevelCapMode(LevelCapMode.PROFILE_GYM_PROGRESSION)
        vm.pollTick()
        assertEquals(4, vm.observedBadges.value)
        vm.clearLiveMemoryObservations()
        assertNull(vm.observedBadges.value)
        assertNull(vm.nuzlockeLevelCapStatus().cap)
    }

    @Test
    fun heartAndSoulsRawFlagByteIsNeverCountedAsBadges() {
        // Bit 7 is badge 1 and bits 0-6 are unrelated flags; badges 2-8 aren't in this byte at all.
        listOf(0x00, 0x7F, 0x80, 0xFF).forEach { raw ->
            val core = FakeBattleCore().apply {
                playerState = HnsBattlerRuntimeState(
                    status = HnsBattlerRuntimeStatus.OBSERVED, battlerIndex = 0, partySlot = 0,
                    badgesObserved = true, rawBadgesByte = raw
                )
            }
            val vm = liveViewModel(core, profile = fixtureProfile().copy(id = "heart_and_soul", gameId = 8))
            vm.setNuzlockeEnabled(true)
            vm.setNuzlockeLevelCapMode(LevelCapMode.PROFILE_GYM_PROGRESSION)
            vm.setNuzlockeManualBadges(3)
            repeat(3) { vm.pollTick() }
            assertEquals("the byte really was read", raw, vm.playerBattlerState.value!!.state.rawBadgesByte)
            assertNull(vm.observedBadges.value)
            assertEquals(BadgeCount(3, BadgeCountSource.MANUAL), vm.nuzlockeLevelCapStatus().badges)
            assertEquals(25, vm.nuzlockeState.value!!.levelCap)
        }
    }

    @Test
    fun manualBadgesWorkForGamesWithoutALiveReader() {
        val profile = fixtureProfile().copy(id = "vanilla_leafgreen")
        val vm = liveViewModel(FakeBattleCore().apply { presence = 0 }, profile = profile)
        vm.setNuzlockeEnabled(true)
        vm.applyNuzlockePreset(NuzlockePreset.HARDCORE)
        assertNull(vm.nuzlockeState.value!!.levelCap)
        vm.setNuzlockeManualBadges(1)
        assertEquals(21, vm.nuzlockeState.value!!.levelCap)
        assertEquals(BadgeCountSource.MANUAL, vm.nuzlockeLevelCapStatus().badges!!.source)
    }

    @Test
    fun nuzlockeOpensUnderMoreAndAnyTabClosesIt() {
        val vm = liveViewModel(FakeBattleCore())
        vm.openAchievements()
        vm.openNuzlocke()
        assertEquals(CompanionTab.MORE, vm.selectedTab.value)
        assertTrue(vm.nuzlockeOpen.value)
        assertFalse(vm.achievementsOpen.value)
        vm.openAchievements()
        assertFalse(vm.nuzlockeOpen.value)
        vm.openNuzlocke()
        vm.selectTab(CompanionTab.MORE)
        assertFalse(vm.nuzlockeOpen.value)
    }
}
