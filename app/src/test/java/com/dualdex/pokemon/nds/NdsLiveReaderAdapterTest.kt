package com.dualdex.pokemon.nds

import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.emulator.syntheticRomBridge
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.system.SystemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Builds the wires that `test_wire` in `native/tests/test_nds_readers.c` builds from the same values and
 * asserts the same size and hash, so the C writer and the Kotlin reader cannot drift apart unnoticed.
 */
class NdsLiveReaderAdapterTest {
    private class Wire(generation: Int, kind: Int) {
        private val out = ByteArrayOutputStream()
        init { u8(generation, kind) }
        fun u8(vararg values: Int) = apply { values.forEach(out::write) }
        fun u16(vararg values: Int) = apply { values.forEach { u8(it and 0xFF, it shr 8 and 0xFF) } }
        fun u32(value: Long) = apply { u16((value and 0xFFFF).toInt(), (value shr 16 and 0xFFFF).toInt()) }
        fun text(value: String, size: Int) = apply { out.write(value.toByteArray().copyOf(size)) }
        fun bytes(): ByteArray = out.toByteArray()
    }

    private fun fnv(bytes: ByteArray): Long = bytes.fold(0x811C9DC5L) { hash, byte ->
        ((hash xor (byte.toLong() and 0xFF)) * 0x01000193L) and 0xFFFFFFFFL
    }

    private fun Wire.pokemon(n: Int, hasParty: Boolean) = apply {
        u8(1).u32(0x89ABCDEFL).u16(0xB0B1, 0xC0C1).u8(1).u16(445 + n, 270).u32(0x01020304L).u8(255, 8, 0, 13)
        u16(400, 401, 402, 403).u8(10, 11, 12, 13).u8(0, 1, 2, 3)
        u8(31, 30, 29, 28, 27, 26).u8(1, 252, 3, 200, 5, 6)
        u8(0, 1, 0, 1, 1, 0x12).text("Gible\u00E9", 34).text("Cynthia", 25)
        if (hasParty) u8(1).u32(0x90).u8(62).u16(200, 210, 211, 212, 213, 214, 215) else u8(0)
    }

    private fun Wire.battler(position: Int) = apply {
        if (position == 2) { u8(0); return@apply }
        u8(1, position and 1, position).u16(445 + position).u8(0, 0, 2).u16(220, 24).u8(4, 16, 50)
        u16(0x0101, 0x0202, 0x0303, 0x0304, 0x0305, 0x0306, 0x0307)
        u16(89, 90, 91, 92).u8(5, 6, 7, 8).u8(-6, 6, -1, 1, 2, -2, 3)
        u32(0x40).u32(0x01000002).u8(0, 0, 1).u16(77)
    }

    private fun partyWire(generation: Int = 4) =
        Wire(generation, 1).u8(2).pokemon(0, true).pokemon(1, false).bytes()

    private fun battleWire() = Wire(4, 4).u8(1, 1, 4).apply { repeat(4) { battler(it) } }
        .u8(2, 0).u32(3).u8(4, 5)
        .u8(*IntArray(13))
        .u8(1, 0, 0, 0, 1, 2, 0, 0, 0, 0, 0, 3, 0)
        .bytes()

    @Test
    fun partyWireMatchesTheNativeWriterAndDecodesEveryField() {
        val wire = partyWire()
        assertEquals(254, wire.size)
        assertEquals(0x9EC51F17L, fnv(wire))
        val (first, second) = NdsWireReader.party(wire, 4)!!.members
        assertEquals(
            NdsPokemon(
                pid = 0x89ABCDEFL, otId = 0xB0B1, otSecretId = 0xC0C1, isShiny = true, species = 445, heldItem = 270,
                experience = 0x01020304L, friendship = 255, ability = 8, hasHiddenAbility = false, nature = 13,
                moves = List(4) { NdsMoveSlot(400 + it, 10 + it) }, ppUps = listOf(0, 1, 2, 3),
                ivs = NdsStatBytes(31, 30, 29, 28, 27, 26), evs = NdsStatBytes(1, 252, 3, 200, 5, 6),
                isEgg = false, isNicknamed = true, isFatefulEncounter = false, gender = NdsGender.FEMALE, form = 1,
                pokerus = 0x12, nickname = "Gible\u00E9", otName = "Cynthia",
                party = NdsPartyStats(NdsStatus(0x90), 62, 200, 210, NdsStats(211, 212, 213, 214, 215))
            ),
            first
        )
        assertTrue(first.party!!.status.isBurned && first.party!!.status.isBadlyPoisoned)
        assertEquals(446, second.species)
        assertNull("a record without party stats has none", second.party)
    }

    @Test
    fun boxWireMatchesTheNativeWriter() {
        val wire = Wire(5, 2).u8(17).apply { repeat(29) { u8(0) } }.pokemon(2, false).bytes()
        assertEquals(148, wire.size)
        assertEquals(0x3405AD00L, fnv(wire))
        val box = NdsWireReader.box(wire, 5)!!
        assertEquals(17, box.boxIndex)
        assertEquals(30, box.slots.size)
        assertEquals(listOf(29), box.slots.indices.filter { box.slots[it] != null })
        assertEquals(447, box.slots[29]!!.species)
    }

    @Test
    fun battleWireMatchesTheNativeWriterAndDecodesEveryField() {
        val wire = battleWire()
        assertEquals(223, wire.size)
        assertEquals(0x4478978FL, fnv(wire))
        val battle = NdsWireReader.battle(wire, 4)!!.battle!!
        assertTrue(battle.isDoubles)
        assertNull(battle.battlers[2])
        assertEquals(
            NdsBattler(
                side = 1, partySlot = 1, species = 446, form = 0, isShiny = false, gender = NdsGender.NONE,
                heldItem = 220, ability = 24, type1 = 4, type2 = 16, level = 50, currentHp = 0x0101, maxHp = 0x0202,
                stats = NdsStats(0x0303, 0x0304, 0x0305, 0x0306, 0x0307),
                moves = List(4) { NdsMoveSlot(89 + it, 5 + it) }, stages = NdsStatStages(-6, 6, -1, 1, 2, -2, 3),
                status = NdsStatus(0x40), volatileRaw = 0x01000002L, isTransformed = false, isIllusion = false,
                hasSubstitute = true, substituteHp = 77
            ),
            battle.battlers[1]
        )
        assertEquals(NdsWeather.SANDSTORM, battle.weather)
        assertEquals(listOf(3L, 4L, 5L), listOf(battle.weatherTurns, battle.trickRoomTurns.toLong(), battle.gravityTurns.toLong()))
        assertTrue(battle.opponentSide.reflect && battle.opponentSide.stealthRock)
        assertEquals(3, battle.opponentSide.spikesLayers)
        assertTrue(!battle.playerSide.reflect && battle.playerSide.spikesLayers == 0)
        assertEquals(NdsBattleSnapshot(null), NdsWireReader.battle(byteArrayOf(4, 4, 0), 4))
    }

    @Test
    fun progressWiresDecodeAndAnUnknownGen5MapStaysUnknown() {
        val gen4 = Wire(4, 3).u16(0x1234, 0x5678).u8(0xFF, 0x0F).u16(411).u32(-7L and 0xFFFFFFFFL).u32(900).bytes()
        assertEquals(NdsGen4Progress(0x1234, 0x5678, 0xFF, 0x0F, 411, -7, 900), NdsWireReader.gen4Progress(gen4))
        assertEquals(NdsGen5Progress(7, null), NdsWireReader.gen5Progress(byteArrayOf(5, 3, 7, 0, 0, 0)))
    }

    @Test
    fun malformedWiresNeverDecodeToAPartialSnapshot() {
        val party = partyWire()
        assertNull(NdsWireReader.party(null, 4))
        for (size in party.indices) assertNull("truncated at $size", NdsWireReader.party(party.copyOf(size), 4))
        assertNull("trailing byte", NdsWireReader.party(party + 0, 4))
        assertNull("other generation", NdsWireReader.party(party, 5))
        assertNull("other kind", NdsWireReader.box(party, 4))
        assertNull("seven members", NdsWireReader.party(byteArrayOf(4, 1, 7), 4))
        assertNull("a flag that is neither 0 nor 1", NdsWireReader.battle(byteArrayOf(4, 4, 2), 4))
        val battle = battleWire()
        assertNull("three battlers", NdsWireReader.battle(battle.clone().also { it[4] = 3 }, 4))
        assertNotNull(NdsWireReader.battle(battle, 4))
    }

    @Test
    fun variantsBelongToOneProfileAndTheTwoCartridgeHackHasNone() {
        assertEquals((0..7).toList(), NdsGen4Variant.entries.map { it.nativeId })
        assertEquals((0..5).toList(), NdsGen5Variant.entries.map { it.nativeId })
        NdsGen4Variant.entries.forEach { assertEquals(it, NdsGen4Variant.forProfile(it.profileId)) }
        assertEquals(NdsGen5Variant.WHITE2, NdsGen5Variant.forProfile("nds_white2"))
        assertNull(NdsGen5Variant.forProfile("nds_blaze_black2_volt_white2_redux"))
        assertNull(NdsGen4Variant.forProfile("vanilla_emerald"))
    }

    // --- companion polling ---------------------------------------------------------------------

    private class NdsCore : LibretroCoreCoordinator(bridge = syntheticRomBridge()) {
        val calls = mutableListOf<String>()
        override fun readPartyFromCore(gameId: Int): Array<ParsedPokemon>? {
            calls += "gba"
            return null
        }
        override fun readNdsGen4Party(variant: NdsGen4Variant): NdsPartySnapshot {
            calls += "party4 $variant"
            return NdsPartySnapshot(emptyList())
        }
        override fun readNdsGen4Battle(variant: NdsGen4Variant): NdsBattleSnapshot {
            calls += "battle4 $variant"
            return NdsBattleSnapshot(null)
        }
        override fun readNdsGen5Party(variant: NdsGen5Variant): NdsPartySnapshot {
            calls += "party5 $variant"
            return NdsPartySnapshot(emptyList())
        }
        override fun readNdsGen5Battle(variant: NdsGen5Variant): NdsBattleSnapshot? {
            calls += "battle5 $variant"
            return null
        }
    }

    private val sha = "d".repeat(64)

    private fun poll(profile: RomHackProfile, compatibility: RomCompatibility): Pair<NdsCore, CompanionViewModel> {
        val core = NdsCore()
        val viewModel = CompanionViewModel(coreCoordinator = core)
        val identity = RomIdentity(sha, profile.name)
        viewModel.setRomSession(compatibility, identity)
        bindSyntheticRom(core, identity)
        viewModel.pollTick()
        return core to viewModel
    }

    private fun profile(id: String, battle: Boolean) = RomHackProfile(
        id = id, name = id, baseGame = "Platinum", gameId = 0, system = SystemId.NDS, sha256Hashes = listOf(sha),
        isVerified = true, memoryLayoutVerified = true, battleStateReadVerified = battle
    )

    @Test
    fun anUnverifiedDsProfileIsNeverRead() {
        val shipped = profile("nds_platinum", battle = false).copy(
            isVerified = false, memoryLayoutVerified = false, sha256Hashes = emptyList()
        )
        val (core, viewModel) = poll(
            shipped,
            RomCompatibility.recognizedUnverified(
                shipped, sha, com.dualdex.romhack.ProfileMatchMethod.BASE_GAME_FALLBACK, "header"
            )
        )
        assertTrue("${core.calls}", core.calls.isEmpty())
        assertNull(viewModel.ndsLiveState.value)
    }

    @Test
    fun aVerifiedDsProfileUsesOnlyTheDsReadersItsFlagsAllow() {
        val partyOnly = profile("nds_platinum", battle = false)
        val (core, viewModel) = poll(partyOnly, RomCompatibility.verified(partyOnly, sha))
        assertEquals(listOf("party4 PLATINUM"), core.calls)
        assertEquals(NdsLiveState(NdsPartySnapshot(emptyList()), null), viewModel.ndsLiveState.value)

        val full = profile("nds_heartgold", battle = true)
        assertEquals(
            listOf("party4 HEARTGOLD", "battle4 HEARTGOLD"), poll(full, RomCompatibility.verified(full, sha)).first.calls
        )

        val gen5 = profile("nds_black", battle = true)
        val (gen5Core, gen5ViewModel) = poll(gen5, RomCompatibility.verified(gen5, sha))
        assertEquals(listOf("party5 BLACK", "battle5 BLACK"), gen5Core.calls)
        assertNull("the Gen 5 battle reader has no layout", gen5ViewModel.ndsLiveState.value!!.battle)

        viewModel.setRomIdentity(null)
        assertNull("unloading clears the snapshot", viewModel.ndsLiveState.value)
    }
}
