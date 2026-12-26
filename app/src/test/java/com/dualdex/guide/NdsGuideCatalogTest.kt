package com.dualdex.guide

import com.dualdex.pokemon.nds.Gen5DataPack
import com.dualdex.pokemon.nds.NdsDrayanoOverrides
import com.dualdex.pokemon.nds.NdsEvolutionTable
import com.dualdex.romhack.ProfileLoader
import com.dualdex.system.SystemId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NdsGuideCatalogTest {
    private val directory = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
        .map { File(it, "app/src/main/assets/profiles") }.first { it.isDirectory }

    /** Profile ID and `gameId` as written in each profile JSON. */
    private val profileKeys: Map<String, Int> = directory.listFiles { file -> file.extension == "json" }!!
        .map { JSONObject(it.readText()) }
        .filter { it.has("id") && it.has("gameId") }
        .associate { it.getString("id") to it.getInt("gameId") }

    private val retail = listOf(
        listOf("nds_platinum"),
        listOf("nds_heartgold", "nds_soulsilver"),
        listOf("nds_black", "nds_white"),
        listOf("nds_black2", "nds_white2")
    )
    private val hacks = listOf(
        "nds_renegade_platinum", "nds_sacred_gold_storm_silver",
        "nds_blaze_black2_volt_white2_redux", "nds_platinum_kaizo"
    )
    private val groups = retail + hacks.map { listOf(it) }

    private fun catalog(profileId: String): List<GuideEntry> =
        GuideCatalog.catalogFor(profileId, profileKeys.getValue(profileId))!!

    private fun caps(profileId: String) = GuideCatalog.levelCapsFor(profileId, profileKeys.getValue(profileId))

    private val speciesNames: Map<Int, Regex> = (1..649).associateWith {
        Regex("(?<!\\w)" + Regex.escape(Gen5DataPack.getSpecies(it)!!.name) + "(?![\\w-])")
    }

    private fun speciesIn(text: String): Set<Int> = speciesNames.filterValues { it.containsMatchIn(text) }.keys

    // --- keying ----------------------------------------------------------------------------------

    @Test
    fun onlyTheListedProfilesHaveADsCatalogAndDiamondAndPearlHaveNone() {
        val ndsIds = ProfileLoader.loadAllProfilesValidated(directory).profiles
            .filter { it.system == SystemId.NDS }.map { it.id }.toSet()
        assertEquals(13, ndsIds.size)
        assertEquals(ndsIds - setOf("nds_diamond", "nds_pearl"), groups.flatten().toSet())
        for (id in ndsIds) {
            val found = GuideCatalog.catalogFor(id, profileKeys.getValue(id))
            if (id == "nds_diamond" || id == "nds_pearl") assertNull(id, found) else assertNotNull(id, found)
        }
        val gba = setOf(
            GuideCatalog.FIRERED_PROFILE_ID, GuideCatalog.LEAFGREEN_PROFILE_ID,
            GuideCatalog.EMERALD_PROFILE_ID, GuideCatalog.RUBY_PROFILE_ID, GuideCatalog.SAPPHIRE_PROFILE_ID,
            GuideCatalog.EMERALD_LEGACY_PROFILE_ID, GuideCatalog.EMERALD_KAIZO_PROFILE_ID, GuideCatalog.HNS_PROFILE_ID
        )
        for ((id, gameId) in profileKeys - ndsIds) {
            assertEquals(id, id in gba, GuideCatalog.catalogFor(id, gameId) != null)
        }
    }

    @Test
    fun aWrongGameIdOrANearlyRightProfileIdGetsNothing() {
        for (id in groups.flatten()) {
            for (gameId in listOf(-1, 1, 2, 4, 8)) {
                assertNull("$id/$gameId", GuideCatalog.catalogFor(id, gameId))
                assertTrue("$id/$gameId", GuideCatalog.levelCapsFor(id, gameId).isEmpty())
            }
        }
        for (id in listOf("", "platinum", "NDS_PLATINUM", "nds_platinum ", "nds_diamond", "vanilla_firered")) {
            assertNull(id, GuideCatalog.catalogFor(id, NdsGuideCatalog.NDS_GAME_ID))
            assertTrue(id, GuideCatalog.levelCapsFor(id, NdsGuideCatalog.NDS_GAME_ID).isEmpty())
        }
    }

    @Test
    fun noCatalogSharesAnEntryWithAnotherGame() {
        for (pair in groups.filter { it.size == 2 }) assertSame(catalog(pair[0]), catalog(pair[1]))
        val all = groups.map { catalog(it.first()) } +
            listOf(
                GuideCatalog.fireRed, GuideCatalog.leafGreen, GuideCatalog.emerald, GuideCatalog.ruby,
                GuideCatalog.sapphire, GuideCatalog.emeraldLegacy, GuideCatalog.emeraldKaizo, GuideCatalog.heartAndSoul
            )
        val ids = all.flatten().map { it.id }
        assertEquals("entry IDs are unique across every game", ids.size, ids.toSet().size)
        for (group in groups) {
            val prefix = catalog(group.first()).map { it.id.substringBefore('.') }.toSet()
            assertEquals("$group", 1, prefix.size)
        }
    }

    @Test
    fun theGuideStaysHiddenWhileTheProfileIsUnverified() {
        val profiles = ProfileLoader.loadAllProfilesValidated(directory).profiles.associateBy { it.id }
        for (id in groups.flatten()) {
            val profile = profiles.getValue(id)
            assertFalse(id, profile.isVerified)
            assertTrue(id, supportedCatalogFor(id, profile.gameId, profile.isVerified).isEmpty())
            assertTrue(id, supportedCatalogFor(id, profile.gameId, true).isNotEmpty())
        }
    }

    // --- spoiler contract --------------------------------------------------------------------------

    @Test
    fun hintsAndTitlesNameNoSpeciesAndAnswersDeclareEveryOneTheyName() {
        for (entry in groups.flatMap { catalog(it.first()) }) {
            val required = setOfNotNull(entry.requiredSpeciesDex)
            assertEquals("${entry.id} hint", emptySet<Int>(), speciesIn(entry.hint))
            assertEquals("${entry.id} title", required, speciesIn(entry.title))
            assertEquals("${entry.id} areas", emptySet<Int>(), speciesIn(entry.areaNames.joinToString()))
            assertEquals("${entry.id} answer", speciesIn(entry.answer) - required, entry.spoilerSpeciesDexIds)
            assertFalse("${entry.id} level in the title", Regex("Lv\\.").containsMatchIn(entry.title))
            assertTrue(entry.id, entry.hint.isNotBlank() && entry.answer.isNotBlank())
        }
    }

    private fun context(profileId: String, badgeBits: Int? = null, badgeCount: Int? = null) = GuideLiveContext(
        profileId, NdsGuideCatalog.NDS_GAME_ID, isSupportedProfile = true, areaName = null,
        badgeBits = badgeBits, badgeCount = badgeCount, partyNationalDexIds = emptySet(), seenDexIds = emptySet(),
        caughtDexIds = null
    )

    /** Late-story opponents and Champions. Iris is also an ordinary Gym Leader in White. */
    private val storyIdentity = Regex("\\b(N|Ghetsis|Iris|Alder|Cyrus|Cynthia|Giratina|Lance|Red|Archer|Champion \\p{Lu}\\w+)\\b")

    @Test
    fun storyIdentitiesStayInTheAnswer() {
        for (id in groups.flatten()) {
            for (page in GuidePage.values()) {
                for (card in buildCards(page, context(id), GuideRevealState())) {
                    val shown = listOf(card.displayTitle, card.entry.hint) + card.entry.areaNames
                    if (card.entry.id == "bw.boss.opelucid") continue
                    for (text in shown) assertNull("$id ${card.entry.id}: $text", storyIdentity.find(text)?.value)
                }
            }
            for (cap in caps(id)) {
                if (cap.entryId != "bw.boss.opelucid") assertNull(cap.title, storyIdentity.find(cap.title)?.value)
            }
        }
        val answers = groups.flatMap { catalog(it.first()) }.associate { it.id to it.answer }
        for ((entryId, name) in listOf(
            "pt.boss.cyrus" to "Cyrus", "pt.boss.league" to "Champion Cynthia", "hgss.boss.red" to "Red",
            "bw.boss.plasma" to "Ghetsis", "b2w2.boss.ghetsis" to "Ghetsis", "b2w2.boss.league" to "Champion Iris",
            "rp.boss.cyrus_celestic" to "Cyrus", "rp.boss.galactic_hq" to "Cyrus", "rp.boss.cyrus_distortion" to "Cyrus",
            "sgss.boss.radio_tower" to "Archer", "sgss.boss.red" to "Red",
            "bb2vw2r.boss.ghetsis" to "Ghetsis", "bb2vw2r.boss.league" to "Champion Iris"
        )) assertTrue("$entryId answers with $name", name in answers.getValue(entryId))
    }

    @Test
    fun spoilerSafeSearchNeverFindsAnUnseenAce() {
        val context = context("nds_platinum")
        fun search(query: String, context: GuideLiveContext) =
            GuidePage.values().flatMap { buildCards(it, context, GuideRevealState(), query) }.map { it.entry.id }
        assertTrue(search("Garchomp", context).isEmpty())
        assertTrue(search("Giratina", context).isEmpty())
        assertTrue("pt.boss.league" in search("Garchomp", context.copy(spoilerSafe = false)))
        assertEquals(listOf("pt.boss.roark"), search("Roark", context))
    }

    // --- bosses and level caps -----------------------------------------------------------------------

    @Test
    fun theLeagueIsNextOnceAllEightBadgesAreWon() {
        val leagues = mapOf(
            "nds_platinum" to "pt.boss.league",
            "nds_heartgold" to "hgss.boss.league", "nds_soulsilver" to "hgss.boss.league",
            "nds_black" to "bw.boss.league", "nds_white" to "bw.boss.league",
            "nds_black2" to "b2w2.boss.league", "nds_white2" to "b2w2.boss.league",
            "nds_renegade_platinum" to "rp.boss.league",
            "nds_sacred_gold_storm_silver" to "sgss.boss.league",
            "nds_blaze_black2_volt_white2_redux" to "bb2vw2r.boss.league",
            "nds_platinum_kaizo" to "pk.boss.league"
        )
        assertEquals(groups.flatten().toSet(), leagues.keys)
        for ((id, league) in leagues) {
            assertEquals(id, listOf(league), catalog(id).filter { it.isLeagueMilestone }.map { it.id })
            for (context in listOf(context(id, badgeBits = 0xFF), context(id, badgeCount = 8))) {
                val next = buildCards(GuidePage.NEXT_BOSS, context, GuideRevealState()).filter { it.isNextBoss }
                assertEquals("$id $context", listOf(league), next.map { it.entry.id })
                assertFalse(id, next.single().isDone)
            }
        }
    }

    @Test
    fun lenoraWarnsAboutTheTurnAfterYourOwnKnockout() {
        val hint = catalog("nds_black").single { it.id == "bw.boss.lenora" }.hint
        assertTrue(hint, "after you knock out one of her team" in hint && "Retaliate doubles" in hint)
    }

    @Test
    fun everyCatalogCoversAllEightBadgesInTheOrderTheyAreWon() {
        val platinumOrder = listOf(0, 1, 4, 2, 3, 5, 6, 7)
        for (group in groups) {
            val entries = catalog(group.first())
            val bosses = entries.filter { it.page == GuidePage.NEXT_BOSS }
            val platinumBased = "platinum" in group.first()
            assertEquals(
                "$group", if (platinumBased) platinumOrder else (0..7).toList(), bosses.mapNotNull { it.badgeIndex }
            )
            assertTrue("$group", bosses.last().badgeIndex == null)
            for (page in listOf(GuidePage.EVOLUTIONS, GuidePage.TIPS)) {
                assertTrue("$group $page", entries.count { it.page == page } >= 3)
            }
            assertTrue("no area notes were written", entries.none { it.page == GuidePage.HERE })
        }
    }

    @Test
    fun levelCapsMatchTheBossCardsAndNeverDropByMistake() {
        for (id in groups.flatten()) {
            val bosses = catalog(id).filter { it.page == GuidePage.NEXT_BOSS }
            val caps = caps(id)
            assertEquals(id, bosses.map { it.id }, caps.map { it.entryId })
            for ((boss, cap) in bosses.zip(caps)) {
                assertEquals(boss.id, boss.badgeIndex, cap.badgeIndex)
                assertEquals(boss.id, boss.levelCap, cap.levelCap)
                assertTrue(boss.id, cap.levelCap in 10..100)
                assertTrue("${boss.id} states its cap", "Lv.${cap.levelCap}" in boss.answer)
                val highest = Regex("Lv\\.(\\d+)").findAll(boss.answer).maxOf { it.groupValues[1].toInt() }
                // The Dialga and Palkia battle is meant to be above the cap.
                if (boss.id != "rp.boss.cyrus_distortion") assertEquals(boss.id, cap.levelCap, highest)
            }
            for ((earlier, later) in caps.zipWithNext()) {
                // Pryce really is one level below Jasmine in HeartGold and SoulSilver.
                if (later.entryId != "hgss.boss.pryce") {
                    assertTrue("${earlier.entryId} -> ${later.entryId}", later.levelCap >= earlier.levelCap)
                }
            }
        }
    }

    @Test
    fun documentedLevelCaps() {
        fun gyms(id: String) = caps(id).filter { it.badgeIndex != null }.map { it.levelCap }
        assertEquals(listOf(14, 22, 26, 32, 37, 41, 44, 50), gyms("nds_platinum"))
        assertEquals(listOf(13, 17, 19, 25, 31, 35, 34, 41), gyms("nds_heartgold"))
        assertEquals(listOf(14, 20, 23, 27, 31, 35, 39, 43), gyms("nds_white"))
        assertEquals(listOf(13, 18, 24, 30, 33, 39, 48, 51), gyms("nds_black2"))
        assertEquals(listOf(16, 26, 33, 39, 44, 53, 56, 62), gyms("nds_renegade_platinum"))
        assertEquals(listOf(15, 21, 22, 29, 35, 40, 43, 50), gyms("nds_sacred_gold_storm_silver"))
        assertEquals(listOf(14, 21, 29, 38, 45, 55, 64, 68), gyms("nds_blaze_black2_volt_white2_redux"))
        assertEquals(listOf(16, 28, 38, 47, 54, 65, 74, 84), gyms("nds_platinum_kaizo"))
        assertEquals(62, caps("nds_platinum").last().levelCap)
        assertEquals(78, caps("nds_renegade_platinum").last().levelCap)
    }

    @Test
    fun onlyHackCapsCarryACaution() {
        for (id in retail.flatten()) assertTrue(id, caps(id).all { it.note == null })
        for (id in hacks) assertTrue(id, caps(id).all { "not your ROM" in it.note!! })
        // Nothing was found about the hack's teams, so none may be claimed.
        assertTrue(catalog("nds_platinum_kaizo").filter { it.page == GuidePage.NEXT_BOSS }.all { it.spoilerSpeciesDexIds.isEmpty() })
    }

    @Test
    fun evolutionCardsAgreeWithTheReferenceTables() {
        for (group in groups) {
            val id = group.first()
            val generation = if ("black" in id) 5 else 4
            for (entry in catalog(id).filter { it.page == GuidePage.EVOLUTIONS }) {
                val species = entry.requiredSpeciesDex!!
                val evolutions = NdsDrayanoOverrides.overridePackFor(id)?.evolutionChange(species).orEmpty()
                    .ifEmpty { NdsEvolutionTable.evolutionsFrom(generation, species) }
                assertTrue(entry.id, evolutions.isNotEmpty())
                for (evolution in evolutions) {
                    assertTrue("${entry.id} -> ${evolution.toId}", evolution.toId in entry.spoilerSpeciesDexIds)
                    evolution.minLevel?.let { assertTrue("${entry.id} Lv.$it", "Lv.$it" in entry.answer) }
                }
            }
        }
    }
}
