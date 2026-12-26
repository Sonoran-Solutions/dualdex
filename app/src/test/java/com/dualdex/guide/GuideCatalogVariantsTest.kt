package com.dualdex.guide

import com.dualdex.pokemon.SpeciesDatabase
import com.dualdex.romhack.ProfileLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** LeafGreen, Ruby, Sapphire, Emerald Legacy and Emerald Kaizo guides, alongside the games they share a region with. */
class GuideCatalogVariantsTest {

    private data class Game(val profileId: String, val prefix: String, val caps: List<Int?>)

    private val newGames = listOf(
        Game("vanilla_leafgreen", "lg", listOf(14, 21, 24, 29, 43, 43, 47, 50, 63)),
        Game("vanilla_ruby", "ruby", listOf(15, 18, 23, 28, 31, 33, 42, 43, 58)),
        Game("vanilla_sapphire", "sapphire", listOf(15, 18, 23, 28, 31, 33, 42, 43, 58)),
        Game("emerald_legacy", "legacy", listOf(15, 19, 25, 32, 33, 38, 45, 51, 58)),
        Game("emerald_kaizo", "kaizo", listOf(15, 19, 29, 42, 48, 55, 70, 77, null))
    )
    private val sharedGames = listOf("vanilla_firered", "vanilla_emerald")

    private fun profileGameId(id: String): Int {
        val file = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles/$id.json") }
            .first { it.isFile }
        return ProfileLoader.parseProfile(file.readText()).gameId
    }

    private fun context(id: String, area: String? = null, badgeBits: Int? = null, seen: Set<Int>? = null) =
        GuideLiveContext(
            profileId = id, gameId = profileGameId(id), isSupportedProfile = true, areaName = area,
            badgeBits = badgeBits, badgeCount = null, partyNationalDexIds = emptySet(),
            seenDexIds = seen, caughtDexIds = null
        )

    private fun catalog(id: String) = supportedCatalogFor(id, profileGameId(id), true)

    private fun entry(id: String, entryId: String) = catalog(id).single { it.id == entryId }

    @Test
    fun everyBundledProfileResolvesItsOwnCompleteCatalog() {
        newGames.forEach { game ->
            val entries = catalog(game.profileId)
            assertTrue(game.profileId, entries.all { it.id.startsWith("${game.prefix}.") })
            GuidePage.values().forEach { page ->
                assertTrue("${game.profileId} $page", buildCards(page, context(game.profileId), GuideRevealState()).size >= 3)
            }
            val bosses = entries.filter { it.page == GuidePage.NEXT_BOSS }
            assertEquals(game.profileId, (0..7).toList() + null, bosses.map { it.badgeIndex })
            assertEquals(game.profileId, game.caps, bosses.map { it.levelCap })
        }
    }

    @Test
    fun everyCardRevealsTitleThenHintThenAnswer() {
        for (game in newGames) for (page in GuidePage.values()) {
            val state = GuideRevealState()
            val live = context(game.profileId, seen = emptySet())
            for (entry in catalog(game.profileId).filter { it.page == page }) {
                fun card() = buildCards(page, live, state).single { it.entry.id == entry.id }
                val masked = entry.requiredSpeciesDex != null
                card().let {
                    assertNull(it.visibleHint); assertNull(it.visibleAnswer)
                    assertEquals(if (masked) GUIDE_MASKED_SPECIES_TITLE else entry.title, it.displayTitle)
                }
                state.tap(page, entry.id)
                card().let {
                    assertEquals(entry.hint, it.visibleHint); assertNull(it.visibleAnswer); assertEquals(masked, it.isTitleMasked)
                }
                state.tap(page, entry.id)
                card().let { assertEquals(entry.answer, it.visibleAnswer); assertEquals(entry.title, it.displayTitle) }
                state.tap(page, entry.id)
                assertNull(card().visibleHint)
            }
        }
    }

    /** Species named in [text] as whole words. */
    private fun speciesIn(text: String): Set<Int> {
        val folded = " ${foldText(text)} "
        return speciesNames.filterValues { folded.contains(" $it ") }.keys
    }

    private val speciesNames: Map<Int, String> by lazy {
        (1..386).associateWith { foldText(SpeciesDatabase.get(it).name) }
    }

    @Test
    fun hintsAndTitlesNameNoSpeciesAndAnswersDeclareEveryOneTheyName() {
        assertTrue("the species table must cover Generation III", speciesNames.values.toSet().size >= 385) // both Nidoran fold alike
        for (id in newGames.map { it.profileId } + sharedGames) for (entry in catalog(id)) {
            assertEquals("${entry.id} hint", emptySet<Int>(), speciesIn(entry.hint))
            assertEquals("${entry.id} title", setOfNotNull(entry.requiredSpeciesDex), speciesIn(entry.title))
            if (entry.page != GuidePage.TIPS) {
                val declared = entry.spoilerSpeciesDexIds + setOfNotNull(entry.requiredSpeciesDex)
                assertEquals("${entry.id} undeclared", emptySet<Int>(), speciesIn(entry.answer) - declared)
            }
        }
    }

    @Test
    fun statedAceLevelsMatchTheLevelCap() {
        val level = Regex("Lv\\.(\\d+)")
        for (id in newGames.map { it.profileId } + sharedGames) {
            catalog(id).filter { it.page == GuidePage.NEXT_BOSS && it.levelCap != null }.forEach { entry ->
                assertEquals(entry.id, entry.levelCap, level.findAll(entry.answer).maxOf { it.groupValues[1].toInt() })
            }
        }
    }

    @Test
    fun badgesAdvanceToTheGamesOwnNextBoss() {
        val eighthGym = mapOf(
            "vanilla_leafgreen" to "lg.boss.giovanni", "vanilla_ruby" to "ruby.boss.wallace",
            "vanilla_sapphire" to "sapphire.boss.wallace", "emerald_legacy" to "legacy.boss.wallace",
            "emerald_kaizo" to "kaizo.boss.sootopolis"
        )
        for (game in newGames) {
            fun next(bits: Int) = buildCards(GuidePage.NEXT_BOSS, context(game.profileId, badgeBits = bits), GuideRevealState())
                .single { it.isNextBoss }.entry.id
            assertEquals(eighthGym[game.profileId], next(0x7F))
            assertEquals("${game.prefix}.boss.league", next(0xFF))
        }
    }

    @Test
    fun currentAreaComesFirstInEveryGame() {
        val expected = mapOf(
            ("vanilla_leafgreen" to "Route 7") to "lg.here.routes_5_8",
            ("vanilla_leafgreen" to "Route 1") to "lg.here.route1",
            ("vanilla_ruby" to "Cave of Origin") to "ruby.here.sootopolis",
            ("vanilla_sapphire" to "Mt. Pyre") to "sapphire.here.mt_pyre",
            ("emerald_legacy" to "METEOR FALLS") to "legacy.here.meteor_falls",
            ("emerald_kaizo" to "Rustboro City") to "kaizo.here.rustboro"
        )
        expected.forEach { (where, entryId) ->
            val live = context(where.first, area = where.second)
            val cards = buildCards(GuidePage.HERE, live, GuideRevealState())
            assertEquals(entryId, cards.first().entry.id)
            assertTrue(cards.first().isCurrentArea)
            assertNull(guideAreaNote(live))
        }
    }

    @Test
    fun versionsKeepTheirOwnExclusivesVillainsAndLeaders() {
        fun text(id: String, vararg skip: String) =
            catalog(id).filter { it.id !in skip }.joinToString("\n") { "${it.title} ${it.hint} ${it.answer}" }

        val ruby = text("vanilla_ruby", "ruby.tip.exclusives")
        val sapphire = text("vanilla_sapphire", "sapphire.tip.exclusives")
        listOf("Team Magma", "Groudon", "Mawile", "Seedot").forEach {
            assertTrue(it, it in ruby); assertFalse(it, it in sapphire)
        }
        listOf("Team Aqua", "Kyogre", "Sableye", "Lotad").forEach {
            assertTrue(it, it in sapphire); assertFalse(it, it in ruby)
        }
        for (rubySapphire in listOf(ruby, sapphire)) {
            // Emerald-only content must not leak through the shared catalog.
            listOf("Juan", "Mirage Tower", "Match Call phone", "Kingdra", "Emerald").forEach { assertFalse(it, it in rubySapphire) }
            assertTrue("Champion Steven" in rubySapphire)
        }
        val legacy = text("emerald_legacy")
        assertFalse("Juan" in legacy)
        assertFalse("Trade Clamperl" in legacy)
        assertTrue("Champion Steven" in legacy)

        val leafGreen = text("vanilla_leafgreen", "lg.tip.exclusives", "lg.here.routes_5_8", "lg.here.fuchsia")
        assertFalse("FireRed" in leafGreen)
        assertFalse("Arbok" in leafGreen)
        assertEquals(
            entry("vanilla_firered", "frlg.boss.misty").copy(id = "lg.boss.misty"),
            entry("vanilla_leafgreen", "lg.boss.misty")
        )
    }

    @Test
    fun legacyEarlyRouteHintCreditsTheLotadSeedotSplitToRubyAndSapphire() {
        // Vanilla Emerald already has both lines on Route 102.
        val hint = entry("emerald_legacy", "legacy.here.routes_101_103").hint
        assertTrue(hint, "Ruby and Sapphire" in hint)
        assertFalse(hint, "Emerald" in hint)
    }

    @Test
    fun partySpeciesResolveToNationalDexInEveryGameWithACatalog() {
        for (id in newGames.map { it.profileId } + sharedGames) {
            val gameId = profileGameId(id)
            fun dex(species: Int) = GuideCatalog.nationalDexForRomSpecies(gameId, species)
            assertEquals(id, listOf(25, 252, 255, 280, 358), listOf(25, 277, 280, 392, 411).map(::dex))
            assertNull("$id empty row", dex(252))
        }
        // Heart & Soul already stores National Dex IDs.
        val hns = profileGameId("heart_and_soul")
        assertEquals(280, GuideCatalog.nationalDexForRomSpecies(hns, 280))
        assertNull("no catalog, no established ID domain", GuideCatalog.nationalDexForRomSpecies(9, 25))
    }

    @Test
    fun kaizoClaimsNoRosterAndAlwaysSaysItIsGeneral() {
        catalog("emerald_kaizo").filter { it.page != GuidePage.TIPS }.forEach { entry ->
            assertTrue(entry.id, "publishes no source" in entry.answer)
            if (entry.page == GuidePage.NEXT_BOSS) {
                assertTrue(entry.id, entry.spoilerSpeciesDexIds.isEmpty() && speciesIn(entry.answer).isEmpty())
            }
        }
    }

    @Test
    fun deriveReplacesInPlaceAppendsAndRejectsMistakes() {
        val base = listOf("a", "b", "c").map { GuideCatalog.tip("old.$it", it, "hint", "answer") }
        val replacement = GuideCatalog.tip("new.b", "B", "hint", "answer")
        val added = GuideCatalog.tip("new.d", "D", "hint", "answer")
        val derived = GuideCatalogVariants.derive(base, "old", "new", listOf(added, replacement), drop = setOf("new.a"))
        assertEquals(listOf("new.b", "new.c", "new.d"), derived.map { it.id })
        assertEquals("B", derived.first().title)

        val renamed = GuideCatalogVariants.derive(base, "old", "new", listOf(added), rename = mapOf("new.b" to "new.d"))
        assertEquals("a renamed entry keeps the inherited position", listOf("new.a", "new.d", "new.c"), renamed.map { it.id })
        assertEquals("D", renamed[1].title)

        fun rejects(
            entries: List<GuideEntry> = emptyList(),
            from: String = "old",
            drop: Set<String> = emptySet(),
            rename: Map<String, String> = emptyMap()
        ) {
            assertThrows(IllegalArgumentException::class.java) {
                GuideCatalogVariants.derive(base, from, "new", entries, drop, rename)
            }
        }
        rejects(rename = mapOf("new.b" to "new.d"))
        rejects(entries = listOf(added), rename = mapOf("new.typo" to "new.d"))
        rejects(from = "other")
        rejects(drop = setOf("new.typo"))
        rejects(entries = listOf(replacement, replacement))
        rejects(entries = listOf(base.first()))
        rejects(entries = listOf(replacement), drop = setOf("new.b"))
    }
}
