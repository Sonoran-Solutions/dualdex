package com.dualdex.library

import com.dualdex.emulator.RomDurableResumeTest.FakeSharedPreferences
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LibraryFilterAndFavoritesTest {
    private val hashA = "a".repeat(64)
    private val hashB = "b".repeat(64)

    private fun entry(title: String, fileName: String, sha256: String = "") =
        RomLibraryIndex.LibraryEntryInput(title, fileName, "content://tree/$fileName", "1 MB", null, sha256, "")

    private val roms = listOf(
        entry("Emerald", "Emerald.gba", hashA),
        entry("Crystal", "Crystal.gbc"),
        entry("Red", "Red.gb"),
        entry("Platinum", "Platinum.nds"),
        entry("Amber Hack", "amber_v2.gba", hashB)
    )

    private fun annotated(favorites: Set<String> = emptySet(), played: Map<String, Long> = emptyMap()) =
        RomLibraryIndex.annotate(
            roms,
            lastPlayedLookup = { uri, _ -> played[uri.substringAfterLast('/')] },
            isFavorite = { uri, sha -> RomLibraryIndex.isFavorite(favorites, uri, sha) }
        )

    private fun LibraryFilterState.titles(entries: List<RomLibraryIndex.AnnotatedLibraryEntry> = annotated()) =
        apply(entries).map { it.entry.title }

    // ---- Filtering ----

    @Test
    fun defaultStateShowsEverythingByName() {
        assertEquals(listOf("Amber Hack", "Crystal", "Emerald", "Platinum", "Red"), LibraryFilterState().titles())
    }

    @Test
    fun searchMatchesTitleOrFileNameIgnoringCaseAndOuterSpaces() {
        assertEquals(listOf("Emerald"), LibraryFilterState(query = "  EMER ").titles())
        assertEquals(listOf("Amber Hack"), LibraryFilterState(query = "amber_v2").titles())
        assertEquals(emptyList<String>(), LibraryFilterState(query = "zzz").titles())
        assertEquals("text is not a pattern", emptyList<String>(), LibraryFilterState(query = ".*").titles())
    }

    @Test
    fun systemChipsSelectTheirSystems() {
        fun titles(system: LibrarySystemFilter) = LibraryFilterState(system = system).titles()
        assertEquals(5, titles(LibrarySystemFilter.ALL).size)
        assertEquals(listOf("Amber Hack", "Emerald"), titles(LibrarySystemFilter.GBA))
        assertEquals(listOf("Crystal", "Red"), titles(LibrarySystemFilter.GB_GBC))
        assertEquals(listOf("Platinum"), titles(LibrarySystemFilter.NDS))
        assertEquals(listOf("All", "GBA", "GB/GBC", "NDS"), LibrarySystemFilter.entries.map { it.label })
    }

    @Test
    fun filtersCombine() {
        val entries = annotated(favorites = setOf("sha256:$hashA", "uri:content://tree/Red.gb"))
        assertEquals(listOf("Emerald", "Red"), LibraryFilterState(favoritesOnly = true).titles(entries))
        val state = LibraryFilterState(query = "e", system = LibrarySystemFilter.GBA, favoritesOnly = true)
        assertEquals(listOf("Emerald"), state.titles(entries))
    }

    // ---- Sorting ----

    @Test
    fun recentSortPutsNewestFirstAndNeverPlayedLastByName() {
        val entries = annotated(played = mapOf("Red.gb" to 2_000L, "Emerald.gba" to 1_000L))
        assertEquals(
            listOf("Red", "Emerald", "Amber Hack", "Crystal", "Platinum"),
            LibraryFilterState(sort = LibrarySortOrder.RECENT).titles(entries)
        )
    }

    @Test
    fun systemSortGroupsSystems() {
        val systems = LibraryFilterState(sort = LibrarySortOrder.SYSTEM).apply(annotated()).map { it.system }
        assertEquals(systems.sortedBy { it!!.ordinal }, systems)
        assertEquals(4, systems.toSet().size)
    }

    @Test
    fun favoritesArePinnedInEverySort() {
        val entries = annotated(favorites = setOf("uri:content://tree/Red.gb"), played = mapOf("Emerald.gba" to 9L))
        for (sort in LibrarySortOrder.entries) {
            assertEquals(sort.name, "Red", LibraryFilterState(sort = sort).titles(entries).first())
        }
    }

    // ---- Favorites persistence ----

    @Test
    fun favoritePersistsAndSurvivesAMovedFile() {
        val prefs = FakeSharedPreferences()
        LibraryPrefs(prefs).setFavorite("content://old", hashA, true)
        val reopened = LibraryPrefs(prefs)
        assertTrue(reopened.isFavorite("content://old", hashA))
        assertTrue("same ROM at a new location", reopened.isFavorite("content://new", hashA.uppercase()))
        assertFalse(reopened.isFavorite("content://old", hashB))
    }

    @Test
    fun favoriteSetBeforeHashingIsKeptAndCanBeRemovedAfterwards() {
        val library = LibraryPrefs(FakeSharedPreferences())
        library.setFavorite("content://rom", null, true)
        assertTrue(library.isFavorite("content://rom", hashA))
        library.setFavorite("content://rom", hashA, false)
        assertFalse(library.isFavorite("content://rom", hashA))
        assertEquals(emptySet<String>(), library.favorites())
    }

    @Test
    fun readOnlyStorageIgnoresFavoriteChanges() {
        val prefs = FakeSharedPreferences()
        LibraryPrefs(prefs, isReadOnly = { true }).setFavorite("content://rom", hashA, true)
        assertTrue(LibraryPrefs(prefs).favorites().isEmpty())
    }

    // ---- ROM info ----

    private fun profile(id: String) = ProfileLoader.loadAllProfiles(
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles") }.first { it.isDirectory }
    ).first { it.id == id }

    private val sums = RomInfo.checksums("abc".toByteArray().inputStream())

    @Test
    fun infoShowsAllChecksumsAndNeverAPath() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", sums.md5)
        val info = RomInfo.details("content://com.host/tree/%2Fstorage/emulated/0/ROMs/Emerald.gba", sums, RomCompatibility.unsupported(sums.sha256))
        val rows = info.rows().toMap()
        assertEquals("Emerald.gba", rows["File"])
        assertEquals("352441c2", rows["CRC32"])
        assertEquals(sums.md5, rows["MD5"])
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", rows["SHA-256"])
        assertTrue(rows.getValue("Size"), rows.getValue("Size").contains("3 bytes"))
        assertFalse(info.rows().any { (_, value) -> "storage" in value || "content:" in value })
    }

    @Test
    fun unrecognizedRomPromisesNothing() {
        val info = RomInfo.details("x.gba", sums, RomCompatibility.unsupported(sums.sha256))
        assertEquals("None", info.profile)
        assertEquals("Emulation only", info.tier)
        assertEquals("Not recognized", info.verification)
        assertEquals("None", info.dataPack)
        assertEquals("Not available", info.calculator)
    }

    @Test
    fun verifiedAndUnverifiedBuildsOfTheSameGameReadDifferently() {
        val hns = profile("heart_and_soul")
        val exact = RomInfo.details("hns.gba", sums, RomCompatibility.verified(hns, sums.sha256))
        assertEquals("Companion with live game data", exact.tier)
        assertEquals("hns_2_0_5", exact.dataPack)

        val other = RomInfo.details(
            "hns.gba", sums,
            RomCompatibility.recognizedUnverified(hns, sums.sha256, ProfileMatchMethod.FILENAME_KEYWORD, "name")
        )
        assertEquals("Reference data only, no live game data", other.tier)
        assertTrue(other.verification, other.verification.contains("not verified"))
        assertEquals("hns_2_0_5 (may not match this version)", other.dataPack)
        assertFalse(other.calculator, other.calculator.contains("Verified"))
    }

    @Test
    fun genericDataPackAndUnplayableSystemAreSaidOutright() {
        val modern = RomInfo.details("k.gba", sums, RomCompatibility.verified(profile("emerald_kaizo"), sums.sha256))
        assertTrue(modern.dataPack, modern.dataPack.contains("not specific to this game"))
        val nds = RomInfo.details("Platinum.nds", sums, RomCompatibility.unsupported(sums.sha256))
        assertEquals("Not playable in this version of DualDex", nds.tier)
    }
}
