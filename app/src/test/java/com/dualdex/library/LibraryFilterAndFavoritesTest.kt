package com.dualdex.library

import com.dualdex.emulator.RomDurableResumeTest.FakeSharedPreferences
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.settings.StrictSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LibraryFilterAndFavoritesTest {
    @get:Rule val tmp = TemporaryFolder()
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

    private val profiled = listOf(
        profiled("Emerald", "Emerald.gba", "Pokemon Emerald", RomCompatibilityStatus.VERIFIED),
        profiled("Emerald Kaizo", "Kaizo.gba", "Pokemon Emerald Kaizo", RomCompatibilityStatus.RECOGNIZED_UNVERIFIED),
        profiled("Expanded", "Expanded.gba", "", RomCompatibilityStatus.RECOGNIZED_UNVERIFIED),
        profiled("Homebrew", "Homebrew.gba", "", RomCompatibilityStatus.UNSUPPORTED),
        profiled("Emerald GB", "Emerald.gb", "", RomCompatibilityStatus.UNSUPPORTED),
        profiled("Unread", "Unread.gba", "", null),
        profiled("FireRed", "FireRed.gba", "Pokemon FireRed", RomCompatibilityStatus.RECOGNIZED_UNVERIFIED)
    )

    private fun profiled(title: String, fileName: String, profile: String, status: RomCompatibilityStatus?) =
        RomLibraryIndex.LibraryEntryInput(title, fileName, "content://tree/$fileName", "1 MB", status, "", profile)

    @Test
    fun profileChipsSeparateVanillaGamesFromHacks() {
        val entries = RomLibraryIndex.annotate(profiled, lastPlayedLookup = { _, _ -> null })
        fun titles(profile: LibraryProfileFilter) = LibraryFilterState(profile = profile).titles(entries)
        assertEquals(listOf("All", "Vanilla", "ROM Hacks"), LibraryProfileFilter.entries.map { it.label })
        assertEquals(profiled.size, titles(LibraryProfileFilter.ALL).size)
        assertEquals(listOf("Emerald", "FireRed"), titles(LibraryProfileFilter.VANILLA))
        assertEquals(listOf("Emerald Kaizo", "Expanded"), titles(LibraryProfileFilter.ROM_HACKS))
    }

    @Test
    fun profileChipCombinesWithEveryOtherControl() {
        val entries = RomLibraryIndex.annotate(
            profiled,
            lastPlayedLookup = { uri, _ -> if (uri.endsWith("Expanded.gba")) 5L else null },
            isFavorite = { uri, _ -> uri.endsWith("Kaizo.gba") || uri.endsWith("Emerald.gba") }
        )
        val hacks = LibraryFilterState(profile = LibraryProfileFilter.ROM_HACKS)
        assertEquals(listOf("Emerald Kaizo"), hacks.copy(query = "emerald").titles(entries))
        assertEquals(listOf("Emerald Kaizo"), hacks.copy(favoritesOnly = true).titles(entries))
        assertEquals(emptyList<String>(), hacks.copy(system = LibrarySystemFilter.GB_GBC).titles(entries))
        assertEquals(
            "favorites lead, then the most recent",
            listOf("Emerald Kaizo", "Expanded"), hacks.copy(sort = LibrarySortOrder.RECENT).titles(entries)
        )
        val vanilla = LibraryFilterState(profile = LibraryProfileFilter.VANILLA, system = LibrarySystemFilter.GBA)
        assertEquals(listOf("Emerald", "FireRed"), vanilla.copy(sort = LibrarySortOrder.SYSTEM).titles(entries))
        assertEquals(listOf("Emerald"), vanilla.copy(query = "emer", favoritesOnly = true).titles(entries))
    }

    @Test
    fun vanillaNamesMatchTheBundledProfiles() {
        assertEquals(
            profiles.filter { it.id.startsWith("vanilla_") }.map { it.name }.toSet(), RomLibraryIndex.VANILLA_PROFILE_NAMES
        )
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

    @Test
    fun valuesOfAnotherTypeReadAsDefaultsAndCanBeReplaced() {
        val prefs = StrictSharedPreferences()
        prefs.edit().putString("favorites", "x").putInt("hidden", 1).putBoolean("last_played_at_ms_json", true)
            .putInt("persisted_rom_uris_json", 2).putInt("steamgriddb_key", 3).putInt("name:u", 4)
            .putString("accept:$hashA", "yes").apply()
        val library = LibraryPrefs(prefs)
        assertEquals(emptySet<String>(), library.favorites())
        assertEquals(emptySet<String>(), library.hidden())
        assertEquals(emptyList<String>(), library.persistedRomUris())
        assertEquals(null, library.lastPlayedAtMs("u", hashA))
        assertEquals(null, library.steamGridDbKey)
        assertEquals(null, library.customName("u"))
        assertFalse(library.isUnsupportedAccepted(hashA))

        library.setFavorite("content://rom", hashA, true)
        assertTrue(library.isFavorite("content://rom", hashA))
    }

    // ---- ROM info ----

    private val profiles = ProfileLoader.loadAllProfiles(
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles") }.first { it.isDirectory }
    )

    private fun profile(id: String) = profiles.first { it.id == id }

    @Test
    fun romsOfOtherSystemsNeverMatchAGbaProfile() {
        // A GBA-looking header as well: at those offsets a Game Boy ROM holds code.
        val header = ByteArray(192).also { "POKEMON EMERBPEE".toByteArray().copyInto(it, 0xA0) }
        val hns = profile("heart_and_soul")
        for (name in listOf("HNS.gbc", "Unbound.gb", "Emerald.nds")) {
            for (sha in listOf(sums.sha256, hns.sha256Hashes.first())) {
                val compat = RomHackDetector.detectCompatibilityFromBytes(header, sha, profiles, name, 16L * 1024 * 1024)
                assertEquals(name, RomCompatibilityStatus.UNSUPPORTED, compat.status)
                assertEquals(name, null, compat.detectedProfile)
                val info = RomInfo.details(name, sums, compat)
                assertEquals(name, "None", info.profile)
                assertEquals(name, "None", info.dataPack)
                assertEquals(name, "Not available", info.calculator)
            }
        }
        val gba = RomHackDetector.detectCompatibilityFromBytes(header, "", profiles, "HNS.gba", 1L)
        assertEquals("the same name still matches as GBA", hns, gba.detectedProfile)
    }

    @Test
    fun libraryScanScopesDetectionToTheRomsSystem() {
        val dir = tmp.newFolder()
        for (name in listOf("HNS.gba", "HNS.gbc", "Unbound.gb", "Emerald.nds")) File(dir, name).writeBytes(ByteArray(512))
        val records = LibraryScanner.scanPrivateRomDirectory(dir, RomScanCache(File(tmp.root, "cache.json"), profiles), profiles)
        assertEquals(
            mapOf("HNS.gba" to "Pokemon Heart & Soul", "HNS.gbc" to "", "Unbound.gb" to "", "Emerald.nds" to ""),
            records.associate { it.fileName to it.profileName }
        )
    }

    @Test
    fun renamingARomAtTheSameUriIsNotServedFromTheCache() {
        val dir = tmp.newFolder()
        val cacheFile = File(tmp.root, "rename-cache.json")
        // Like a SAF document whose ID, size and modification time all survive a rename.
        fun scan(): String {
            val cache = RomScanCache(cacheFile, profiles)
            val records = LibraryScanner.scanPrivateRomDirectory(dir, cache, profiles) { "content://roms/document/7" }
            cache.retainAndSave(setOf("content://roms/document/7"))
            return records.single().profileName
        }
        val gba = File(dir, "HNS.gba").apply { writeBytes(ByteArray(512)); setLastModified(1_700_000_000_000L) }
        assertEquals("Pokemon Heart & Soul", scan())

        val gbc = File(dir, "HNS.gbc")
        assertTrue(gba.renameTo(gbc))
        assertEquals(1_700_000_000_000L, gbc.lastModified())
        assertEquals("a Game Boy Color ROM must not keep the GBA profile", "", scan())
        assertTrue(gbc.renameTo(File(dir, "Other.gba")))
        assertEquals("a name that matches nothing must not keep the old result", "", scan())
        assertTrue(File(dir, "Other.gba").renameTo(gba))
        assertEquals("Pokemon Heart & Soul", scan())

        val cached = RomScanCache(cacheFile, profiles)
        val key = "content://roms/document/7"
        assertEquals("the new name is cached", "HNS.gba", cached.lookup(key, 512, 1_700_000_000_000L, "hns.GBA")?.fileName)
        assertEquals(null, cached.lookup(key, 512, 1_700_000_000_000L, "HNS.gbc"))
    }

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
