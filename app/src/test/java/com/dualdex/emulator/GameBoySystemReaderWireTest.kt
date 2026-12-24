package com.dualdex.emulator

import com.dualdex.pokemon.GbDvs
import com.dualdex.pokemon.GbMoveSlot
import com.dualdex.pokemon.GbStatExp
import com.dualdex.pokemon.GbWireReader
import com.dualdex.pokemon.Gen1StatStages
import com.dualdex.pokemon.Gen1Stats
import com.dualdex.pokemon.Gen2StatStages
import com.dualdex.pokemon.Gen2Stats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Decoding of the Gen 1/2 wire written field by field by `gb_wire_*` in `dualdex_jni.c`. */
class GameBoySystemReaderWireTest {

    private class Wire {
        private val out = ByteArrayOutputStream()
        fun u8(vararg v: Int) = apply { v.forEach(out::write) }
        fun u16(vararg v: Int) = apply { v.forEach { u8(it and 0xFF, it shr 8) } }
        fun u32(v: Long) = apply { for (shift in 0..24 step 8) out.write((v shr shift).toInt() and 0xFF) }
        fun name(text: String) = apply { out.write(text.toByteArray(Charsets.UTF_8).copyOf(34)) }
        fun bytes(): ByteArray = out.toByteArray()
    }

    private val slots = listOf(GbMoveSlot(1, 35, 0), GbMoveSlot(2, 25, 1), GbMoveSlot(255, 40, 3), GbMoveSlot(0, 0, 0))

    private fun Wire.movesAndDvs() = u8(1, 2, 255, 0).u8(35, 25, 40, 0).u8(0, 1, 3, 0).u8(15, 14, 13, 12, 10)

    private fun Wire.gen1PartyMon() = u8(0x54).u16(25).u8(81, 0x40, 0x17, 0x17, 190).movesAndDvs()
        .u16(210, 260).u16(150, 101, 230, 140).u16(65535).u32(0xFFFFFFL).u16(65535, 40000, 3, 2, 1)
        .name("NIDORAN♂").name("RED")

    private fun Wire.gen1BattleMon() = u8(0x54).u16(25).u8(81, 0, 0x17, 0x17, 190).movesAndDvs()
        .u16(210, 260).u16(999, 101, 230, 140)

    private fun Wire.gen2PartyMon() = u8(251, 0, 1, 146, 100, 0, 255, 0x35).u16(0xBEEF).movesAndDvs()
        .u16(300, 341).u16(236, 237, 238, 239, 240).u16(12345).u32(1059860L).u16(65535, 40000, 3, 2, 1)
        .name("CELEBI").name("KRIS")

    private fun Wire.gen2BattleMon() = u8(249, 0, 3, 70, 0x20, 200, 14, 2).movesAndDvs()
        .u16(300, 341).u16(236, 237, 238, 239, 240)

    private fun gen1Battle() = Wire().u8(1, 2, 1, 2).u8(6, 5, 0x81)
        .gen1BattleMon().u8(6, 0xFA, 0, 1, 0xFF, 2).gen1BattleMon().u8(0, 0, 0, 0, 0, 0).bytes()

    private fun gen2Battle() = Wire().u8(2, 2, 1, 1).u8(3, 2)
        .gen2BattleMon().u8(6, 0xFA, 0, 1, 0xFF, 2, 3).gen2BattleMon().u8(0, 0, 0, 0, 0, 0, 0).bytes()

    @Test
    fun gen1PartyKeepsEveryFieldUnsigned() {
        val party = requireNotNull(GbWireReader.gen1Party(Wire().u8(1, 1, 0xFF, 2).gen1PartyMon().gen1PartyMon().bytes()))
        assertEquals(0xFF, party.badgesMask)
        assertEquals(2, party.members.size)
        val mon = party.members[1]
        assertEquals(listOf(0x54, 25, 81, 0x40, 0x17, 0x17, 190), listOf(
            mon.internalSpecies, mon.nationalSpecies, mon.level, mon.status, mon.type1, mon.type2, mon.catchRateOrHeldItem))
        assertEquals(slots, mon.moves)
        assertEquals(GbDvs(15, 14, 13, 12, 10), mon.dvs)
        assertEquals(210 to 260, mon.hp to mon.maxHp)
        assertEquals(Gen1Stats(150, 101, 230, 140), mon.stats)
        assertEquals(65535, mon.otId)
        assertEquals(0xFFFFFFL, mon.experience)
        assertEquals(GbStatExp(65535, 40000, 3, 2, 1), mon.statExp)
        assertEquals("NIDORAN♂" to "RED", mon.nickname to mon.otName)
    }

    @Test
    fun gen1BattleCarriesActiveSlotBadgesAndSignedStages() {
        val snapshot = requireNotNull(GbWireReader.gen1Battle(gen1Battle()))
        assertEquals(2, snapshot.rawBattleState)
        val battle = requireNotNull(snapshot.battle)
        assertEquals(listOf(6, 5, 0x81), listOf(battle.partyCount, battle.activePartySlot, battle.badgesMask))
        assertEquals(Gen1StatStages(6, -6, 0, 1, -1, 2), battle.playerStages)
        assertEquals(Gen1StatStages(0, 0, 0, 0, 0, 0), battle.enemyStages)
        assertEquals(Gen1Stats(999, 101, 230, 140), battle.player.stats)
        assertEquals(battle.player, battle.enemy)
    }

    @Test
    fun gen2PartyAndBattleDecode() {
        val mon = requireNotNull(GbWireReader.gen2Party(Wire().u8(2, 1, 1).gen2PartyMon().bytes())).members.single()
        assertEquals(listOf(251, 146, 100, 0, 255, 0x35, 0xBEEF), listOf(
            mon.species, mon.heldItem, mon.level, mon.status, mon.happiness, mon.pokerus, mon.caughtData))
        assertTrue(!mon.isEgg && mon.isShiny)
        assertEquals(slots, mon.moves)
        assertEquals(Gen2Stats(236, 237, 238, 239, 240), mon.stats)
        assertEquals(1059860L, mon.experience)
        assertEquals("CELEBI" to "KRIS", mon.nickname to mon.otName)

        val battle = requireNotNull(requireNotNull(GbWireReader.gen2Battle(gen2Battle())).battle)
        assertEquals(3 to 2, battle.partyCount to battle.activePartySlot)
        assertEquals(Gen2StatStages(6, -6, 0, 1, -1, 2, 3), battle.playerStages)
        assertEquals(listOf(249, 3, 70, 0x20, 200, 14, 2), battle.player.run {
            listOf(species, heldItem, level, status, happiness, type1, type2) })
    }

    @Test
    fun emptyPartyAndNoBattleAreValidAndDistinctFromFailure() {
        assertEquals(0, GbWireReader.gen1Party(byteArrayOf(1, 1, 0, 0))!!.members.size)
        assertEquals(0, GbWireReader.gen2Party(byteArrayOf(2, 1, 0))!!.members.size)
        val lost = requireNotNull(GbWireReader.gen1Battle(byteArrayOf(1, 2, 0, -1)))
        assertEquals(0xFF, lost.rawBattleState)
        assertNull(lost.battle)
        assertNull(requireNotNull(GbWireReader.gen2Battle(byteArrayOf(2, 2, 0, 0))).battle)
        assertNull(GbWireReader.gen1Party(null))
        assertNull(GbWireReader.gen2Battle(null))
    }

    @Test
    fun damagedWiresDecodeToNull() {
        val whole = gen1Battle()
        assertNotNull(GbWireReader.gen1Battle(whole))
        for (size in whole.indices) assertNull("size $size", GbWireReader.gen1Battle(whole.copyOf(size)))
        assertNull("trailing byte", GbWireReader.gen1Battle(whole + 0))
        assertNull("other generation", GbWireReader.gen2Battle(whole))
        assertNull("other kind", GbWireReader.gen1Party(whole))
        val seven = Wire().u8(2, 1, 7).apply { repeat(7) { gen2PartyMon() } }.bytes()
        assertNull("seven members", GbWireReader.gen2Party(seven))
    }
}
