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

        val frRegional = PokedexLogic.dexRange(PokedexRegionMode.REGIONAL, gameId = 2, maxDexEntries = 386)
        val frNational = PokedexLogic.dexRange(PokedexRegionMode.NATIONAL, gameId = 2, maxDexEntries = 386)
        val emRegional = PokedexLogic.dexRange(PokedexRegionMode.REGIONAL, gameId = 1, maxDexEntries = 386)
        assertEquals(1..151, frRegional)
        assertEquals(1..386, frNational)
        assertEquals(252..386, emRegional)

        val allRegional = PokedexLogic.buildEntries(frRegional, Gen3VanillaDataPack, snap, PokedexFilter.ALL)
        val seenRegional = PokedexLogic.buildEntries(frRegional, Gen3VanillaDataPack, snap, PokedexFilter.SEEN)
        val caughtRegional = PokedexLogic.buildEntries(frRegional, Gen3VanillaDataPack, snap, PokedexFilter.CAUGHT)
        val missingRegional = PokedexLogic.buildEntries(frRegional, Gen3VanillaDataPack, snap, PokedexFilter.MISSING)

        assertEquals(151, allRegional.size)
        assertEquals(listOf(1, 4, 25), seenRegional.map { it.dexNum })
        assertEquals(listOf(1), caughtRegional.map { it.dexNum })
        assertEquals(150, missingRegional.size)
        assertFalse(missingRegional.any { it.dexNum == 1 })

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
            override fun readPokedex(gameId: Int, runtimeTrust: RuntimeRomTrust?): PokedexSnapshot? {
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
