package com.dualdex.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideEngineTest {

    private fun ctx(
        profileId: String = GuideCatalog.FIRERED_PROFILE_ID,
        gameId: Int = GuideCatalog.FIRERED_GAME_ID,
        supported: Boolean = true,
        areaName: String? = null,
        badgeBits: Int? = null,
        badgeCount: Int? = null,
        party: Set<Int> = emptySet(),
        seen: Set<Int>? = null,
        spoilerSafe: Boolean = true
    ) = GuideLiveContext(
        profileId = profileId,
        gameId = gameId,
        isSupportedProfile = supported,
        areaName = areaName,
        badgeBits = badgeBits,
        badgeCount = badgeCount,
        partyNationalDexIds = party,
        seenDexIds = seen,
        caughtDexIds = null,
        spoilerSafe = spoilerSafe
    )

    private val emerald get() = ctx(GuideCatalog.EMERALD_PROFILE_ID, GuideCatalog.EMERALD_GAME_ID)
    private val hns get() = ctx(GuideCatalog.HNS_PROFILE_ID, GuideCatalog.HNS_GAME_ID)

    private val catalogs = mapOf(
        ("vanilla_firered" to 2) to GuideCatalog.fireRed,
        ("vanilla_leafgreen" to 3) to GuideCatalog.leafGreen,
        ("vanilla_emerald" to 1) to GuideCatalog.emerald,
        ("vanilla_ruby" to 4) to GuideCatalog.ruby,
        ("vanilla_sapphire" to 5) to GuideCatalog.sapphire,
        ("emerald_legacy" to 11) to GuideCatalog.emeraldLegacy,
        ("emerald_kaizo" to 12) to GuideCatalog.emeraldKaizo,
        ("heart_and_soul" to 8) to GuideCatalog.heartAndSoul
    )

    // --- Reveal state -------------------------------------------------------------------------

    @Test
    fun tapCyclesCollapsedHintAnswerCollapsed() {
        val state = GuideRevealState()
        assertEquals(GuideRevealStage.COLLAPSED, state.stageOf(GuidePage.TIPS, "a"))
        assertEquals(GuideRevealStage.HINT, state.tap(GuidePage.TIPS, "a"))
        assertEquals(GuideRevealStage.ANSWER, state.tap(GuidePage.TIPS, "a"))
        assertEquals(GuideRevealStage.COLLAPSED, state.tap(GuidePage.TIPS, "a"))
        assertNull(state.openEntryId(GuidePage.TIPS))
        assertEquals("Tap for HINT", GuideRevealStage.COLLAPSED.nextTapLabel)
        assertEquals("Tap for ANSWER", GuideRevealStage.HINT.nextTapLabel)
        assertEquals("Tap to hide", GuideRevealStage.ANSWER.nextTapLabel)
    }

    @Test
    fun onlyOneEntryOpenPerPageButPagesAreIndependent() {
        val state = GuideRevealState()
        state.tap(GuidePage.TIPS, "a")
        state.tap(GuidePage.TIPS, "a") // a -> ANSWER
        state.tap(GuidePage.EVOLUTIONS, "x")
        assertEquals(GuideRevealStage.HINT, state.tap(GuidePage.TIPS, "b"))
        assertEquals(GuideRevealStage.COLLAPSED, state.stageOf(GuidePage.TIPS, "a"))
        assertEquals(GuideRevealStage.HINT, state.stageOf(GuidePage.EVOLUTIONS, "x"))
        // Re-opening the neighbour starts from HINT again, never jumping to its old ANSWER.
        assertEquals(GuideRevealStage.HINT, state.tap(GuidePage.TIPS, "a"))
    }

    @Test
    fun resetForRomCollapsesOnlyWhenRomChanges() {
        val state = GuideRevealState()
        assertTrue(state.resetForRom("AAAA"))
        state.tap(GuidePage.TIPS, "a")
        assertFalse(state.resetForRom("aaaa")) // same ROM, case-insensitive
        assertEquals(GuideRevealStage.HINT, state.stageOf(GuidePage.TIPS, "a"))
        assertTrue(state.resetForRom("bbbb"))
        assertEquals(GuideRevealStage.COLLAPSED, state.stageOf(GuidePage.TIPS, "a"))
        state.tap(GuidePage.TIPS, "a")
        state.collapseAll()
        assertNull(state.openEntryId(GuidePage.TIPS))
    }

    @Test
    fun cardsExposeHintAndAnswerOnlyAtTheirStage() {
        val state = GuideRevealState()
        val id = buildCards(GuidePage.TIPS, ctx(), state).first().entry.id
        val collapsed = buildCards(GuidePage.TIPS, ctx(), state).first()
        assertNull(collapsed.visibleHint)
        assertNull(collapsed.visibleAnswer)
        state.tap(GuidePage.TIPS, id)
        val hint = buildCards(GuidePage.TIPS, ctx(), state).first()
        assertEquals(hint.entry.hint, hint.visibleHint)
        assertNull(hint.visibleAnswer)
        assertEquals("Tap for ANSWER", hint.nextTapLabel)
        state.tap(GuidePage.TIPS, id)
        val answer = buildCards(GuidePage.TIPS, ctx(), state).first()
        assertEquals(answer.entry.answer, answer.visibleAnswer)
        assertEquals("Tap to hide", answer.nextTapLabel)
    }

    // --- Fail-closed catalogs ---------------------------------------------------------------

    @Test
    fun unsupportedOrUnknownProfilesGetNoGuide() {
        assertTrue(supportedCatalogFor(GuideCatalog.FIRERED_PROFILE_ID, GuideCatalog.FIRERED_GAME_ID, false).isEmpty())
        assertTrue(supportedCatalogFor("ghost_grey", 6, true).isEmpty())
        assertTrue(supportedCatalogFor("radical_red", 7, true).isEmpty())
        // A FireRed-based hack reporting the FireRed game id must not inherit the FireRed guide.
        assertTrue(supportedCatalogFor("ghost_grey", GuideCatalog.FIRERED_GAME_ID, true).isEmpty())
        // Profile id paired with the wrong game id also fails closed.
        assertTrue(supportedCatalogFor(GuideCatalog.FIRERED_PROFILE_ID, 6, true).isEmpty())
        assertTrue(supportedCatalogFor(GuideCatalog.HNS_PROFILE_ID, 6, true).isEmpty())
        // Every supported id works with its own game id and no other game's.
        catalogs.forEach { (profile, _) ->
            (0..20).filter { it != profile.second }.forEach { wrongId ->
                assertTrue("${profile.first} with $wrongId", supportedCatalogFor(profile.first, wrongId, true).isEmpty())
            }
            assertTrue(supportedCatalogFor(profile.first, profile.second, false).isEmpty())
        }

        val state = GuideRevealState()
        val ghostGrey = ctx(profileId = "ghost_grey", gameId = 6)
        GuidePage.values().forEach { page ->
            assertTrue(buildCards(page, ghostGrey, state).isEmpty())
            assertTrue(buildCards(page, ctx(supported = false), state).isEmpty())
        }
        assertNull(guideAreaNote(ghostGrey))
    }

    @Test
    fun catalogsAreDisjointAndWellFormed() {
        val catalogs = catalogs.values
        catalogs.forEach { catalog ->
            assertEquals(catalog.size, catalog.map { it.id }.toSet().size)
            GuidePage.values().forEach { page -> assertTrue(catalog.any { it.page == page }) }
            val gyms = catalog.filter { it.page == GuidePage.NEXT_BOSS && it.badgeIndex != null }
            assertEquals((0..7).toList(), gyms.map { it.badgeIndex })
            // The League is the entry right after the last Gym.
            val bosses = catalog.filter { it.page == GuidePage.NEXT_BOSS }
            assertEquals(listOf(bosses[8]), catalog.filter { it.isLeagueMilestone })
            catalog.forEach { assertTrue(it.hint.isNotBlank() && it.answer.isNotBlank()) }
        }
        val allIds = catalogs.flatten().map { it.id }
        assertEquals(allIds.size, allIds.toSet().size)
        assertEquals(listOf(14, 21, 24, 29, 43, 43, 47, 50, 63), GuideCatalog.fireRed.filter { it.page == GuidePage.NEXT_BOSS }.map { it.levelCap })
        assertEquals(listOf(15, 19, 24, 29, 31, 33, 42, 46, 58), GuideCatalog.emerald.filter { it.page == GuidePage.NEXT_BOSS }.map { it.levelCap })
    }

    // --- HERE --------------------------------------------------------------------------------

    @Test
    fun herePrioritizesCurrentAreaWithNormalizedMatch() {
        val cards = buildCards(GuidePage.HERE, ctx(areaName = "MT. MOON"), GuideRevealState())
        assertEquals("frlg.here.mt_moon", cards.first().entry.id)
        assertTrue(cards.first().isCurrentArea)
        assertTrue(cards.drop(1).none { it.isCurrentArea })
        assertNull(guideAreaNote(ctx(areaName = "Mt. Moon")))

        // Word-boundary matching: Route 10 is not Route 1.
        assertNull(buildCards(GuidePage.HERE, ctx(areaName = "Route 10"), GuideRevealState()).firstOrNull { it.isCurrentArea })
        assertEquals("em.here.routes_101_103",
            buildCards(GuidePage.HERE, emerald.copy(areaName = "Route 102"), GuideRevealState()).first().entry.id)
    }

    @Test
    fun hereFallsBackToAlphabeticalWithNoteWhenAreaUnknown() {
        listOf(null, "Somewhere Unmapped").forEach { area ->
            val context = ctx(areaName = area)
            val cards = buildCards(GuidePage.HERE, context, GuideRevealState())
            assertTrue(cards.isNotEmpty())
            assertTrue(cards.none { it.isCurrentArea })
            assertEquals(cards.map { it.entry.title.lowercase() }.sorted(), cards.map { it.entry.title.lowercase() })
            assertEquals(GUIDE_AREA_UNAVAILABLE_NOTE, guideAreaNote(context))
        }
    }

    // --- NEXT BOSS ----------------------------------------------------------------------------

    private fun nextBossId(context: GuideLiveContext): String? =
        buildCards(GuidePage.NEXT_BOSS, context, GuideRevealState()).singleOrNull { it.isNextBoss }?.entry?.id

    @Test
    fun nextBossFromBadgeBitsAndBadgeCountAcrossGames() {
        // FireRed: bits 0..2 set -> Erika next.
        val fr = buildCards(GuidePage.NEXT_BOSS, ctx(badgeBits = 0b111), GuideRevealState())
        assertEquals(listOf(true, true, true, false), fr.take(4).map { it.isDone })
        assertEquals("frlg.boss.erika", fr.single { it.isNextBoss }.entry.id)
        // Out-of-order bits: the first gap is next.
        assertEquals("frlg.boss.misty", nextBossId(ctx(badgeBits = 0b101)))
        // Badge count only.
        assertEquals("frlg.boss.koga", nextBossId(ctx(badgeCount = 4)))
        // All badges -> League is next and is never auto-ticked.
        assertEquals("frlg.boss.league", nextBossId(ctx(badgeBits = 0xFF)))

        assertEquals("em.boss.roxanne", nextBossId(emerald.copy(badgeCount = 0)))
        assertEquals("em.boss.juan", nextBossId(emerald.copy(badgeBits = 0x7F)))
        assertEquals("em.boss.norman", nextBossId(emerald.copy(badgeCount = 4)))

        assertEquals("hns.boss.morty", nextBossId(hns.copy(badgeBits = 0b111)))
        val hnsDone = buildCards(GuidePage.NEXT_BOSS, hns.copy(badgeCount = 8), GuideRevealState())
        assertEquals("hns.boss.league", hnsDone.single { it.isNextBoss }.entry.id)
        assertFalse(hnsDone.first { it.entry.id == "hns.boss.kanto" }.isDone)
    }

    @Test
    fun nextBossFollowsGymOrderWhenBadgeBitsDoNot() {
        // Fantina's badge is bit 4 but is won third; Cyrus gives no badge and comes before Volkner.
        val platinum = ctx("nds_platinum", gameId = 0)
        fun done(context: GuideLiveContext) = buildCards(GuidePage.NEXT_BOSS, context, GuideRevealState())
            .filter { it.isDone }.map { it.entry.id }
        val three = listOf("pt.boss.roark", "pt.boss.gardenia", "pt.boss.fantina")
        assertEquals("pt.boss.fantina", nextBossId(platinum.copy(badgeBits = 0b11)))
        assertEquals("pt.boss.maylene", nextBossId(platinum.copy(badgeBits = 0b10011)))
        assertEquals(three, done(platinum.copy(badgeBits = 0b10011)))
        assertEquals("pt.boss.maylene", nextBossId(platinum.copy(badgeCount = 3)))
        assertEquals(three, done(platinum.copy(badgeCount = 3)))
        assertEquals("pt.boss.volkner", nextBossId(platinum.copy(badgeBits = 0x7F)))
        assertEquals("pt.boss.league", nextBossId(platinum.copy(badgeBits = 0xFF)))
        assertEquals("pt.boss.league", nextBossId(platinum.copy(badgeCount = 8)))
        // A checkpoint can never be ticked, so it must not hold up the next Gym.
        assertEquals("rp.boss.gardenia", nextBossId(ctx("nds_renegade_platinum", gameId = 0, badgeBits = 1)))
        assertNull(nextBossId(ctx("nds_diamond", gameId = 0, badgeBits = 1)))
    }

    @Test
    fun badgeBitsWinOverBadgeCountAndMissingDataHighlightsNothing() {
        assertEquals("frlg.boss.brock", nextBossId(ctx(badgeBits = 0, badgeCount = 5)))
        val unknown = buildCards(GuidePage.NEXT_BOSS, ctx(), GuideRevealState())
        assertTrue(unknown.isNotEmpty())
        assertTrue(unknown.none { it.isDone || it.isNextBoss })
    }

    @Test
    fun nextBossSurvivesSearchFiltering() {
        val cards = buildCards(GuidePage.NEXT_BOSS, ctx(badgeCount = 1), GuideRevealState(), query = "surge")
        assertEquals(1, cards.size)
        assertFalse(cards.single().isNextBoss) // Misty is next, even though she's filtered out.
    }

    // --- EVOLUTIONS ---------------------------------------------------------------------------

    @Test
    fun evolutionsPrioritizePartyAndSupportSearch() {
        val party = setOf(93, 25) // Haunter, Pikachu
        val cards = buildCards(GuidePage.EVOLUTIONS, ctx(party = party), GuideRevealState())
        assertEquals(setOf("frlg.evo.pikachu", "frlg.evo.haunter"), cards.take(2).map { it.entry.id }.toSet())
        assertTrue(cards.take(2).all { it.isInParty })
        assertTrue(cards.drop(2).none { it.isInParty })

        val search = buildCards(GuidePage.EVOLUTIONS, ctx(spoilerSafe = false), GuideRevealState(), query = "eev")
        assertEquals(listOf("frlg.evo.eevee"), search.map { it.entry.id })
        val byMethod = buildCards(GuidePage.EVOLUTIONS, ctx(), GuideRevealState(), query = "link trade")
        assertTrue(byMethod.isNotEmpty())
        assertTrue(byMethod.all { it.entry.hint == "Link trade" })
    }

    @Test
    fun spoilerSafeMasksUnseenTitlesUntilAnswerAndGatesAnswerSearch() {
        val state = GuideRevealState()
        val seen = setOf(1, 4, 7) // starters only
        val safe = ctx(seen = seen)
        val haunter = buildCards(GuidePage.EVOLUTIONS, safe, state).single { it.entry.id == "frlg.evo.haunter" }
        assertTrue(haunter.isTitleMasked)
        assertEquals(GUIDE_MASKED_SPECIES_TITLE, haunter.displayTitle)
        state.tap(GuidePage.EVOLUTIONS, "frlg.evo.haunter")
        assertTrue(buildCards(GuidePage.EVOLUTIONS, safe, state).single { it.entry.id == "frlg.evo.haunter" }.isTitleMasked)
        state.tap(GuidePage.EVOLUTIONS, "frlg.evo.haunter")
        val revealed = buildCards(GuidePage.EVOLUTIONS, safe, state).single { it.entry.id == "frlg.evo.haunter" }
        assertFalse(revealed.isTitleMasked)
        assertEquals("Haunter", revealed.displayTitle)

        // Seen and party species are never masked; spoiler-off never masks.
        assertFalse(buildCards(GuidePage.EVOLUTIONS, safe, GuideRevealState()).single { it.entry.id == "frlg.evo.bulbasaur" }.isTitleMasked)
        assertFalse(buildCards(GuidePage.EVOLUTIONS, ctx(seen = seen, party = setOf(93)), GuideRevealState())
            .single { it.entry.id == "frlg.evo.haunter" }.isTitleMasked)
        assertTrue(buildCards(GuidePage.EVOLUTIONS, ctx(seen = seen, spoilerSafe = false), GuideRevealState()).none { it.isTitleMasked })

        // Searching an unseen evolved form never surfaces its card while spoiler-safe.
        assertTrue(buildCards(GuidePage.EVOLUTIONS, safe, GuideRevealState(), query = "gengar").isEmpty())
        assertTrue(buildCards(GuidePage.EVOLUTIONS, safe, GuideRevealState(), query = "haunter").isEmpty())
        assertEquals(listOf("frlg.evo.haunter"),
            buildCards(GuidePage.EVOLUTIONS, ctx(seen = seen, spoilerSafe = false), GuideRevealState(), query = "gengar").map { it.entry.id })

        // Missing Pokédex seen data (e.g. H&S or before Pokédex read) still masks non-party evolutions.
        val noDexSafe = hns.copy(partyNationalDexIds = setOf(175), seenDexIds = null, spoilerSafe = true)
        val hnsCards = buildCards(GuidePage.EVOLUTIONS, noDexSafe, GuideRevealState())
        assertTrue(hnsCards.any { it.isTitleMasked && it.displayTitle == GUIDE_MASKED_SPECIES_TITLE })
        assertFalse(hnsCards.single { it.entry.requiredSpeciesDex == 175 }.isTitleMasked)

        // Collapsed/hint answers are never searchable in spoiler-safe mode (even without spoilerSpeciesDexIds).
        val emState = GuideRevealState()
        assertTrue(buildCards(GuidePage.TIPS, emerald.copy(spoilerSafe = true), emState, query = "rayquaza").isEmpty())
        emState.tap(GuidePage.TIPS, "em.tip.rayquaza") // HINT
        assertTrue(buildCards(GuidePage.TIPS, emerald.copy(spoilerSafe = true), emState, query = "rayquaza").isEmpty())
        emState.tap(GuidePage.TIPS, "em.tip.rayquaza") // ANSWER
        assertEquals(
            listOf("em.tip.rayquaza"),
            buildCards(GuidePage.TIPS, emerald.copy(spoilerSafe = true), emState, query = "rayquaza").map { it.entry.id }
        )
        assertEquals(
            listOf("em.tip.rayquaza"),
            buildCards(GuidePage.TIPS, emerald.copy(spoilerSafe = false), GuideRevealState(), query = "rayquaza").map { it.entry.id }
        )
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
