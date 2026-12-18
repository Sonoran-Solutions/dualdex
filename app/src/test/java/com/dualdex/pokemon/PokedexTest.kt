package com.dualdex.pokemon

import com.dualdex.companion.CompanionNavigation
import com.dualdex.companion.CompanionTab
import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.emulator.syntheticRomBridge
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PokedexTest {

    @Test
    fun snapshotBitIndexingMapsDexNumberToBitNMinusOne() {
        val snap = PokedexSnapshot.fromDexSets(
            seen = setOf(1, 8, 9, 25, 151, 252, 385, 386),
            caught = setOf(1, 25, 386),
            maxDexEntries = 386,
            nationalUnlocked = true
        )
        assertEquals(8, snap.seenCount)
        assertEquals(3, snap.caughtCount)
        assertTrue(snap.nationalUnlocked)

        // Exact bit positions: No. 1 -> byte 0 bit 0, No. 8 -> byte 0 bit 7, No. 9 -> byte 1 bit 0
        assertEquals(0x81, snap.seenBits[0].toInt() and 0xFF)
        assertEquals(0x01, snap.seenBits[1].toInt() and 0xFF)
        // No. 25 -> bit 24 -> byte 3 bit 0
        assertEquals(0x01, snap.seenBits[3].toInt() and 0xFF)
        assertEquals(0x01, snap.caughtBits[3].toInt() and 0xFF)
        // No. 385 -> bit 384 (byte 48 bit 0), No. 386 -> bit 385 (byte 48 bit 1)
        assertEquals(0x03, snap.seenBits[48].toInt() and 0xFF)
        assertEquals(0x02, snap.caughtBits[48].toInt() and 0xFF)

        assertTrue(snap.isSeen(1))
        assertTrue(snap.isSeen(25))
        assertTrue(snap.isSeen(386))
        assertFalse(snap.isSeen(2))
        assertFalse(snap.isSeen(0))
        assertFalse(snap.isSeen(-1))
        assertFalse(snap.isSeen(387))

        assertTrue(snap.isCaught(1))
        assertTrue(snap.isCaught(25))
        assertTrue(snap.isCaught(386))
        assertFalse(snap.isCaught(151))
        assertFalse(snap.isCaught(385))
    }

    @Test
    fun wireDecoderValidatesBoundsSubsetAndCountsFailClosed() {
        val wire = ByteArray(PokedexSnapshot.NATIVE_WIRE_SIZE)
        writeInt32Le(wire, 0, 386) // max_dex_entries
        writeInt32Le(wire, 4, 1)   // national_dex_unlocked
        writeInt32Le(wire, 8, 2)   // seen_count
        writeInt32Le(wire, 12, 1)  // caught_count
        // Seen: #1 (bit 0) and #25 (bit 24); Caught: #25 (bit 24)
        wire[16 + 0] = 0x01
        wire[16 + 3] = 0x01
        wire[16 + 160 + 3] = 0x01

        val decoded = PokedexSnapshot.fromNativeBytes(wire)
        assertNotNull(decoded)
        assertEquals(386, decoded!!.maxDexEntries)
        assertTrue(decoded.nationalUnlocked)
        assertEquals(2, decoded.seenCount)
        assertEquals(1, decoded.caughtCount)
        assertTrue(decoded.isSeen(1))
        assertTrue(decoded.isSeen(25))
        assertTrue(decoded.isCaught(25))
        assertFalse(decoded.isCaught(1))

        // Null / truncated buffer fails closed.
        assertNull(PokedexSnapshot.fromNativeBytes(null))
        assertNull(PokedexSnapshot.fromNativeBytes(ByteArray(32)))

        // Caught without seen fails closed.
        val corruptSubset = wire.copyOf()
        corruptSubset[16 + 160 + 0] = 0x02 // caught #2 without seen #2
        writeInt32Le(corruptSubset, 12, 2)
        assertNull(PokedexSnapshot.fromNativeBytes(corruptSubset))

        // Mismatched seen_count fails closed.
        val corruptCount = wire.copyOf()
        writeInt32Le(corruptCount, 8, 5)
        assertNull(PokedexSnapshot.fromNativeBytes(corruptCount))
    }

    @Test
    fun filtersAllSeenCaughtMissingAndAppliesRegionalVsNationalCaps() {
        val snap = PokedexSnapshot.fromDexSets(
            seen = setOf(1, 4, 25, 252),
            caught = setOf(1, 252),
            maxDexEntries = 386,
            nationalUnlocked = false
        )

        val frRegional = PokedexLogic.dexNumbers(PokedexRegionMode.REGIONAL, gameId = 2, maxDexEntries = 386)
        val frNational = PokedexLogic.dexNumbers(PokedexRegionMode.NATIONAL, gameId = 2, maxDexEntries = 386)
        val emRegional = PokedexLogic.dexNumbers(PokedexRegionMode.REGIONAL, gameId = 1, maxDexEntries = 386)
        assertEquals((1..151).toList(), frRegional)
        assertEquals((1..386).toList(), frNational)
        assertEquals(202, emRegional.size)
        assertEquals(202, emRegional.toSet().size)
        assertTrue(emRegional.all { it in 1..386 })
        assertEquals(252, emRegional.first())
        assertEquals(386, emRegional.last())
        assertTrue(25 in emRegional && 183 in emRegional && 227 in emRegional && 384 in emRegional && 385 in emRegional)
        assertFalse(1 in emRegional || 150 in emRegional)

        val allRegional = PokedexLogic.buildEntries(frRegional, Gen3VanillaDataPack, snap, PokedexFilter.ALL)
        val seenRegional = PokedexLogic.buildEntries(frRegional, Gen3VanillaDataPack, snap, PokedexFilter.SEEN)
        val caughtRegional = PokedexLogic.buildEntries(frRegional, Gen3VanillaDataPack, snap, PokedexFilter.CAUGHT)
        val missingRegional = PokedexLogic.buildEntries(frRegional, Gen3VanillaDataPack, snap, PokedexFilter.MISSING)

        assertEquals(151, allRegional.size)
        assertEquals(listOf(1, 4, 25), seenRegional.map { it.dexNum })
        assertEquals(listOf(1), caughtRegional.map { it.dexNum })
        assertEquals(150, missingRegional.size)
        assertFalse(missingRegional.any { it.dexNum == 1 })

        // Emerald Regional mode lists all 202 Hoenn residents (including Pikachu #25) and computes /202 totals.
        val allHoenn = PokedexLogic.buildEntries(emRegional, Gen3VanillaDataPack, snap, PokedexFilter.ALL)
        val seenHoenn = PokedexLogic.buildEntries(emRegional, Gen3VanillaDataPack, snap, PokedexFilter.SEEN)
        val caughtHoenn = PokedexLogic.buildEntries(emRegional, Gen3VanillaDataPack, snap, PokedexFilter.CAUGHT)
        assertEquals(202, allHoenn.size)
        assertEquals(listOf(252, 25), seenHoenn.map { it.dexNum })
        assertEquals(listOf(252), caughtHoenn.map { it.dexNum })
        assertEquals(2, snap.seenInList(emRegional))
        assertEquals(1, snap.caughtInList(emRegional))
        assertEquals(50, PokedexLogic.completionPercent(101, emRegional.size))

        // National scope includes Treecko (#252).
        val caughtNational = PokedexLogic.buildEntries(frNational, Gen3VanillaDataPack, snap, PokedexFilter.CAUGHT)
        assertEquals(listOf(1, 252), caughtNational.map { it.dexNum })
    }

    @Test
    fun spoilerSafeMasksUnseenInLiveModeButAllowsReferenceLookupWithoutSnapshot() {
        val snap = PokedexSnapshot.fromDexSets(
            seen = setOf(25),
            caught = setOf(25),
            maxDexEntries = 151,
            nationalUnlocked = false
        )

        // Live + spoilerSafe=true masks unseen Mewtwo (#150) as "???" and blocks name-spoiler search.
        val maskedAll = PokedexLogic.buildEntries(1..151, Gen3VanillaDataPack, snap, PokedexFilter.ALL, spoilerSafe = true)
        val pika = maskedAll.first { it.dexNum == 25 }
        val mewtwo = maskedAll.first { it.dexNum == 150 }
        assertFalse(pika.spoilerMasked)
        assertEquals("Pikachu", pika.displayName)
        assertTrue(mewtwo.spoilerMasked)
        assertEquals("???", mewtwo.displayName)

        val searchMewtwoMasked = PokedexLogic.buildEntries(
            1..151, Gen3VanillaDataPack, snap, PokedexFilter.ALL, query = "Mewtwo", spoilerSafe = true
        )
        assertTrue(searchMewtwoMasked.isEmpty())

        // Searching by dex number still locates masked #150 without revealing its name.
        val searchByNum = PokedexLogic.buildEntries(
            1..151, Gen3VanillaDataPack, snap, PokedexFilter.ALL, query = "#150", spoilerSafe = true
        )
        assertEquals(1, searchByNum.size)
        assertEquals("???", searchByNum[0].displayName)

        // Turning spoilerSafe off reveals Mewtwo.
        val unmasked = PokedexLogic.buildEntries(
            1..151, Gen3VanillaDataPack, snap, PokedexFilter.ALL, query = "Mewtwo", spoilerSafe = false
        )
        assertEquals(listOf("Mewtwo"), unmasked.map { it.displayName })

        // Reference mode (snapshot == null) never masks names so players can browse stats.
        val reference = PokedexLogic.buildEntries(
            1..151, Gen3VanillaDataPack, snapshot = null, filter = PokedexFilter.ALL, query = "Mewtwo", spoilerSafe = true
        )
        assertEquals(1, reference.size)
        assertFalse(reference[0].spoilerMasked)
        assertEquals("Mewtwo", reference[0].displayName)
    }

    @Test
    fun viewModelPollsPokedexOnlyWhenTabActiveAndClearsOnSessionSwitch() = runBlocking {
        val expectedDex = PokedexSnapshot.fromDexSets(
            seen = setOf(1, 25),
            caught = setOf(1),
            maxDexEntries = 386,
            nationalUnlocked = false
        )
        var dexReads = 0
        val core = object : LibretroCoreCoordinator(bridge = syntheticRomBridge()) {
            override fun readPokedex(gameId: Int, runtimeTrust: RuntimeRomTrust): PokedexSnapshot? {
                assertTrue(lock.isHeldByCurrentThread)
                assertEquals(2, gameId)
                dexReads++
                return expectedDex
            }
        }
        val vm = CompanionViewModel(scope = this, coreCoordinator = core)
        val first = RomIdentity("a".repeat(64), "FireRed A")
        val second = RomIdentity("b".repeat(64), "FireRed B")

        // Before a trusted session is active, refreshPokedexSync fails closed and performs zero reads.
        assertNull(vm.refreshPokedexSync())
        assertEquals(0, dexReads)

        // Activate verified FireRed session while on HOME tab: pollTick must NOT poll Pokédex.
        bindSyntheticRom(core, first)
        vm.setRomSession(compatibility(first), first)
        vm.selectTab(CompanionTab.PARTY)
        vm.pollTick()
        assertEquals(0, dexReads)
        assertNull(vm.pokedexSnapshot.value)

        // Populate icon cache for first ROM to confirm session-switch isolation too.
        vm.romIconCache.getIcon(first.sha256, 25, PokemonType.ELECTRIC)
        assertEquals(1, vm.romIconCache.size())

        // Navigating to POKEDEX and polling/refreshing populates the live snapshot.
        assertEquals(CompanionTab.MORE, CompanionNavigation.primaryTabFor(CompanionTab.POKEDEX))
        vm.selectTab(CompanionTab.POKEDEX)
        yield()
        assertTrue(dexReads >= 1)
        assertEquals(expectedDex, vm.pokedexSnapshot.value)

        // Switching to a second ROM immediately clears pokedexSnapshot AND romIconCache!
        bindSyntheticRom(core, second)
        vm.setRomSession(compatibility(second), second)
        yield()
        assertNull(vm.pokedexSnapshot.value)
        assertEquals(0, vm.romIconCache.size())

        // Re-populate and verify clearRomSession() also clears both.
        vm.updatePokedexSnapshot(expectedDex)
        vm.romIconCache.getIcon(second.sha256, 1, PokemonType.GRASS)
        assertNotNull(vm.pokedexSnapshot.value)
        assertEquals(1, vm.romIconCache.size())

        vm.clearRomSession()
        assertNull(vm.pokedexSnapshot.value)
        assertEquals(0, vm.romIconCache.size())
    }

    @Test
    fun coordinatorReadPokedexValidatesTrustBoundRomAndLayoutHash() {
        val expectedDex = PokedexSnapshot.fromDexSets(
            seen = setOf(25, 252),
            caught = setOf(252),
            maxDexEntries = 386,
            nationalUnlocked = true
        )
        var nativeCalls = 0
        val core = object : LibretroCoreCoordinator(bridge = syntheticRomBridge()) {
            override fun readPokedexNative(gameId: Int): PokedexSnapshot? {
                nativeCalls++
                return expectedDex
            }
        }

        val fireRedSha = "3d0c79f1627022e18765766f6cb5ea067f6b5bf7dca115552189ad65a5c3a8ac"
        val emeraldSha = "a9dec84dfe7f62ab2220bafaef7479da0929d066ece16a6885f6226db19085af"
        val otherSha = "c".repeat(64)

        val fireRedTrust = RuntimeRomTrust.from(
            RomCompatibility.verified(
                RomHackProfile(
                    id = "vanilla_firered",
                    name = "Pokemon FireRed",
                    baseGame = "FireRed",
                    gameId = 2,
                    sha256Hashes = listOf(fireRedSha),
                    isVerified = true,
                    memoryLayoutVerified = true
                ),
                fireRedSha
            ),
            fireRedSha
        )
        val emeraldTrust = RuntimeRomTrust.from(
            RomCompatibility.verified(
                RomHackProfile(
                    id = "vanilla_emerald",
                    name = "Pokemon Emerald",
                    baseGame = "Emerald",
                    gameId = 1,
                    sha256Hashes = listOf(emeraldSha),
                    isVerified = true,
                    memoryLayoutVerified = true
                ),
                emeraldSha
            ),
            emeraldSha
        )

        // Unloaded core fails closed.
        assertTrue(LibretroCoreCoordinator.isPokedexLayoutVerified(2, fireRedSha))
        assertTrue(LibretroCoreCoordinator.isPokedexLayoutVerified(1, emeraldSha))
        assertFalse(LibretroCoreCoordinator.isPokedexLayoutVerified(1, otherSha))
        assertFalse(LibretroCoreCoordinator.isPokedexLayoutVerified(6, fireRedSha))
        assertNull(core.readPokedex(2, fireRedTrust))
        assertEquals(0, nativeCalls)

        // Unbound ROM fails closed even with valid trust.
        assertTrue(core.loadRom("synthetic:unbound"))
        assertNull(core.readPokedex(2, fireRedTrust))
        assertEquals(0, nativeCalls)

        // Bind FireRed ROM.
        bindSyntheticRom(core, RomIdentity(fireRedSha, "Pokemon FireRed"))

        // Untrusted RuntimeRomTrust fails closed.
        assertNull(core.readPokedex(2, RuntimeRomTrust()))
        assertEquals(0, nativeCalls)

        // Mismatched trust hash fails closed.
        assertNull(core.readPokedex(2, emeraldTrust))
        assertEquals(0, nativeCalls)

        // Mismatched gameId layout (Emerald layout 1 requested while FireRed ROM is bound) fails closed.
        assertNull(core.readPokedex(1, fireRedTrust))
        assertEquals(0, nativeCalls)

        // Unsupported layout gameId fails closed even if trust matches the bound hash.
        val hnsTrust = RuntimeRomTrust.from(
            RomCompatibility.verified(
                RomHackProfile(
                    id = "heart_and_soul",
                    name = "Heart & Soul",
                    baseGame = "Emerald",
                    gameId = 8,
                    sha256Hashes = listOf(otherSha),
                    isVerified = true,
                    memoryLayoutVerified = true
                ),
                otherSha
            ),
            otherSha
        )
        bindSyntheticRom(core, RomIdentity(otherSha, "Heart & Soul"))
        assertNull(core.readPokedex(8, hnsTrust))
        assertNull(core.readPokedex(1, hnsTrust))
        assertEquals(0, nativeCalls)

        // Matching FireRed hash + trust + gameId = 2 succeeds.
        bindSyntheticRom(core, RomIdentity(fireRedSha, "Pokemon FireRed"))
        assertEquals(expectedDex, core.readPokedex(2, fireRedTrust))
        assertEquals(1, nativeCalls)

        // Matching Emerald hash + trust + gameId = 1 succeeds.
        bindSyntheticRom(core, RomIdentity(emeraldSha, "Pokemon Emerald"))
        assertNull(core.readPokedex(2, emeraldTrust))
        assertEquals(expectedDex, core.readPokedex(1, emeraldTrust))
        assertEquals(2, nativeCalls)
    }

    @Test
    fun buildEntriesUsesNationalDexLookupForRuntimeRomDataPack() {
        val treecko = SpeciesInfo(
            id = 277,
            name = "Treecko",
            type1 = PokemonType.GRASS,
            type2 = null,
            baseHP = 40,
            baseAtk = 45,
            baseDef = 35,
            baseSpA = 65,
            baseSpD = 55,
            baseSpe = 70
        )
        val chimecho = SpeciesInfo(
            id = 411,
            name = "Chimecho",
            type1 = PokemonType.PSYCHIC,
            type2 = null,
            baseHP = 65,
            baseAtk = 50,
            baseDef = 70,
            baseSpA = 95,
            baseSpD = 80,
            baseSpe = 65
        )
        val pack = RuntimeRomDataPack(
            romSha256 = "f".repeat(64),
            id = "runtime_emerald",
            generation = 3,
            hasFairyType = false,
            hasPhysicalSpecialSplit = false,
            speciesById = mapOf(277 to treecko, 411 to chimecho),
            movesById = emptyMap(),
            itemsById = emptyMap(),
            typeChart = null,
            speciesToNationalDex = mapOf(277 to 252, 411 to 358)
        )
        val snapshot = PokedexSnapshot.fromDexSets(
            seen = setOf(252, 358),
            caught = setOf(252),
            maxDexEntries = 386,
            nationalUnlocked = false
        )

        val entries = PokedexLogic.buildEntries(
            dexNumbers = listOf(252, 358),
            pack = pack,
            snapshot = snapshot
        )

        assertEquals(2, entries.size)
        assertEquals(252, entries[0].dexNum)
        assertEquals("Treecko", entries[0].displayName)
        assertTrue(entries[0].caught)
        assertEquals(358, entries[1].dexNum)
        assertEquals("Chimecho", entries[1].displayName)
        assertTrue(entries[1].seen)
        assertFalse(entries[1].caught)
    }

    @Test
    fun unboundDataPackMapsNationalDexEntriesAfter251ViaPinnedBaseFormInverse() {
        val unbound = com.dualdex.pokemon.unbound.UnboundDataPack
        assertEquals(277, unbound.romSpeciesIdForNationalDex(252))
        assertEquals("Treecko", unbound.getSpeciesByNationalDex(252)?.name)
        assertEquals(277, unbound.getSpeciesByNationalDex(252)?.id)

        assertEquals(305, unbound.romSpeciesIdForNationalDex(277))
        assertEquals("Swellow", unbound.getSpeciesByNationalDex(277)?.name)
        assertEquals(305, unbound.getSpeciesByNationalDex(277)?.id)

        assertEquals(411, unbound.romSpeciesIdForNationalDex(358))
        assertEquals("Chimecho", unbound.getSpeciesByNationalDex(358)?.name)

        val entries = PokedexLogic.buildEntries(
            dexNumbers = listOf(252, 277, 358),
            pack = unbound,
            snapshot = null
        )
        assertEquals(listOf("Treecko", "Swellow", "Chimecho"), entries.map { it.displayName })
    }

    @Test
    fun baseStatsDisplayGateRefusesUnverifiedVanillaGen3AndAcceptsAuthoritativePacks() {
        // Static Gen3VanillaDataPack inherits Gen VI+ base stats from SpeciesDatabase (Pikachu 40/50/320
        // vs Gen III 30/40/300) and must NOT report base stats as verified.
        assertFalse(PokedexLogic.hasVerifiedBaseStats(25, Gen3VanillaDataPack))
        assertFalse(PokedexLogic.hasVerifiedBaseStats(252, Gen3VanillaDataPack))
        assertFalse(PokedexLogic.hasVerifiedBaseStats(252, com.dualdex.pokemon.unbound.UnboundDataPack))
        // R.O.W.E. v2.1.9.1 pins exact u16 gBaseStats via RoweBaseStatsTable (0x08502C54).
        assertTrue(PokedexLogic.hasVerifiedBaseStats(25, com.dualdex.pokemon.rowe.RoweDataPack))

        // Source-pinned H&S and verified hydrated packs report base stats as verified.
        // Type-overridden Gen3VanillaDataPack species (e.g. #36 Clefable, #40 Wigglytuff) still
        // back their stats with later-generation SpeciesDatabase and MUST report false.
        assertFalse(PokedexLogic.hasVerifiedBaseStats(36, Gen3VanillaDataPack))
        assertFalse(PokedexLogic.hasVerifiedBaseStats(40, Gen3VanillaDataPack))
        assertTrue(PokedexLogic.hasVerifiedBaseStats(25, com.dualdex.pokemon.hns.HeartAndSoul205DataPack))
        val verifiedHydrated = RuntimeRomDataPack(
            romSha256 = "c".repeat(64),
            id = "runtime_emerald",
            generation = 3,
            hasFairyType = false,
            hasPhysicalSpecialSplit = false,
            speciesById = mapOf(25 to SpeciesInfo(25, "Pikachu", PokemonType.ELECTRIC, null, 35, 55, 30, 50, 40, 90)),
            movesById = emptyMap(),
            itemsById = emptyMap(),
            typeChart = null,
            speciesBaseStatsVerified = true
        )
        assertTrue(PokedexLogic.hasVerifiedBaseStats(25, verifiedHydrated))
        val unverifiedHydrated = RuntimeRomDataPack(
            romSha256 = "d".repeat(64),
            id = "runtime_rowe",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(25 to SpeciesInfo(25, "Pikachu", PokemonType.ELECTRIC, null, 0, 0, 0, 0, 0, 0)),
            movesById = emptyMap(),
            itemsById = emptyMap(),
            typeChart = null,
            speciesBaseStatsVerified = false
        )
        assertFalse(PokedexLogic.hasVerifiedBaseStats(25, unverifiedHydrated))
    }

    @Test
    fun vanillaGen3RomRowResolutionMapsRow277ToTreeckoAndDecodesPokeblockToken() {
        val treecko = Gen3VanillaDataPack.resolveSpeciesByRomSpeciesId(277)
        assertEquals("Treecko", treecko.name)
        assertEquals(PokemonType.GRASS, treecko.type1)
        assertNull(treecko.type2)

        val emptySlot = Gen3VanillaDataPack.resolveSpeciesByRomSpeciesId(252)
        assertEquals("Unknown Species #252", emptySlot.name)

        val pokeblockCase = byteArrayOf(
            0x55, 0x56, 0x57, 0x58, 0x59, 0x00,
            0xBD.toByte(), 0xBB.toByte(), 0xCD.toByte(), 0xBF.toByte(), 0xFF.toByte()
        )
        assertEquals("Pokéblock CASE", Gen3TextDecoder.decode(pokeblockCase, 0, pokeblockCase.size))
    }

    private fun compatibility(identity: RomIdentity): RomCompatibility {
        val profile = RomHackProfile(
            id = "synthetic-firered",
            name = "Synthetic FireRed",
            baseGame = "FireRed",
            gameId = 2,
            sha256Hashes = listOf(identity.sha256),
            isVerified = true,
            memoryLayoutVerified = true
        )
        return RomCompatibility.verified(profile, identity.sha256)
    }

    private fun writeInt32Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
