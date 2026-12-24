package com.dualdex.library

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IpsPatcherTest {
    @get:Rule val tmp = TemporaryFolder()
    private val source = "abcdefgh".toByteArray()

    @Test
    fun literalRecordsOverwriteAndExtendTheSource() {
        assertTarget("aXYdefgh", ips { literal(1, "XY") })
        assertTarget("abcdefgZZ", ips { literal(7, "ZZ") })
        assertTarget("abcdefgh\u0000\u0000Q", ips { literal(10, "Q") })
        assertTarget("aBBdefgh", ips { literal(1, "AA"); literal(1, "BB") })
    }

    @Test
    fun runLengthRecordsFill() {
        assertTarget("abRRRRgh", ips { run(2, 4, 'R') })
        assertTarget("abcdefRRRRR", ips { run(6, 5, 'R') })
    }

    @Test
    fun sizeAfterEofTruncatesIncludingRecordsPastTheCut() {
        assertTarget("aXc", ips(finalSize = 3) { literal(1, "X") })
        assertTarget("abcX", ips(finalSize = 4) { literal(3, "XYZ"); run(2, 1, 'c'); run(6, 9, 'R') })
        assertTarget("abcdefgh", ips(finalSize = 8) { })
        assertFailure(ips(finalSize = 9) { }, "final size is larger")
        assertFailure(ips(finalSize = 0) { }, "empty ROM")
    }

    @Test
    fun ips32UsesFourByteOffsets() {
        val offset = 0x0100_0002 // does not fit in the three bytes of an IPS offset
        val result = apply(ips32 { literal(offset, "HI"); run(0, 2, 'R') }) as PatchOutcome.Success
        assertEquals(offset + 2, result.outputBytes.size)
        assertArrayEquals("HI".toByteArray(), result.outputBytes.copyOfRange(offset, offset + 2))
        assertArrayEquals("RRcd".toByteArray(), result.outputBytes.copyOf(4))
        // 0x454F46 spells EOF only in the three-byte format.
        val eofOffset = apply(ips32 { literal(0x454F46, "!") }) as PatchOutcome.Success
        assertEquals(0x454F47, eofOffset.outputBytes.size)
    }

    /** The outcome of [patch], after checking that the in-memory and file paths agree on it. */
    private fun applyBothWays(patch: ByteArray): PatchOutcome {
        val file = tmp.newFile().apply { writeBytes(patch) }
        val fromMemory = apply(patch)
        val fromFile = RomPatcher.apply(source, file)
        assertEquals(fromMemory is PatchOutcome.Success, fromFile is PatchOutcome.Success)
        if (fromMemory is PatchOutcome.Success) {
            assertArrayEquals(fromMemory.outputBytes, (fromFile as PatchOutcome.Success).outputBytes)
        } else {
            assertEquals((fromMemory as PatchOutcome.Failure).reason, (fromFile as PatchOutcome.Failure).reason)
        }
        return fromMemory
    }

    @Test
    fun ips32SizeAfterEeofTruncates() {
        val exact = "IPS32EEOF".toByteArray() + byteArrayOf(0, 0, 0, 3)
        assertArrayEquals("abc".toByteArray(), (applyBothWays(exact) as PatchOutcome.Success).outputBytes)
        assertEquals(RomPatcher.inspect(exact), RomPatcher.inspect(tmp.newFile().apply { writeBytes(exact) }))
        val cut = ips32(finalSize = 4) { literal(3, "XYZ"); run(6, 9, 'R') }
        assertArrayEquals("abcX".toByteArray(), (applyBothWays(cut) as PatchOutcome.Success).outputBytes)
        assertArrayEquals(source, (applyBothWays(ips32(finalSize = 8) { }) as PatchOutcome.Success).outputBytes)
    }

    @Test
    fun ips32FinalSizeIsValidatedAsUnsigned() {
        fun reason(patch: ByteArray) = (applyBothWays(patch) as PatchOutcome.Failure).reason
        assertTrue(reason(ips32(finalSize = 0) { }).contains("empty ROM"))
        assertTrue(reason(ips32(finalSize = 9) { }).contains("final size is larger than the patched ROM"))
        // The last one is 0xFFFFFFFF, which must not become -1.
        for (size in listOf(RomPatcher.MAX_ROM_BYTES + 1, Int.MIN_VALUE, -1)) {
            val patch = ips32(finalSize = size) { }
            assertTrue(reason(patch), reason(patch).contains("ROM limit"))
            assertThrows(IllegalArgumentException::class.java) { RomPatcher.inspect(patch) }
        }
        for (extra in listOf(1, 2, 3, 5, 6, 8)) {
            assertTrue("$extra", reason(ips32 { literal(0, "X") } + ByteArray(extra)).contains("unexpected data"))
        }
    }

    @Test
    fun everyTruncationIsRejected() {
        for (patch in listOf(ips { literal(1, "XY"); run(2, 4, 'R') }, ips32 { literal(1, "XY"); run(2, 4, 'R') })) {
            for (length in 0 until patch.size) {
                val cut = patch.copyOf(length)
                assertTrue("length $length", apply(cut) is PatchOutcome.Failure)
                assertThrows("length $length", IllegalArgumentException::class.java) { RomPatcher.inspect(cut) }
            }
        }
    }

    @Test
    fun corruptHeadersAndTrailingBytesAreRejected() {
        assertFailure("PATCX".toByteArray() + "EOF".toByteArray(), "Unknown patch format")
        assertFailure("IPS64".toByteArray() + "EEOF".toByteArray(), "Unknown patch format")
        for (extra in listOf(1, 2, 4, 5)) {
            assertFailure(ips { literal(0, "X") } + ByteArray(extra), "unexpected data")
        }
        assertFailure(ips32 { literal(0, "X") } + ByteArray(3), "unexpected data")
    }

    @Test
    fun writesAndRunsPastTheRomLimitAreRejected() {
        val limit = RomPatcher.MAX_ROM_BYTES
        assertFailure(ips32 { literal(limit - 1, "XY") }, "ROM limit")
        assertFailure(ips32 { run(limit - 1, 2, 'R') }, "ROM limit")
        assertFailure(ips32 { run(limit - 100, 0xFFFF, 'R') }, "ROM limit")
        assertFailure(ips32 { literal(-1, "X") }, "ROM limit") // 0xFFFFFFFF must not become negative
        assertFailure(ips { run(3, 0, 'R') }, "no length")
        assertTrue(apply(ips32 { run(limit - 2, 2, 'R') }) is PatchOutcome.Success)
    }

    @Test
    fun allocationBudgetIsChecked() {
        val outcome = RomPatcher.applyWithBudget(source, ips { literal(4_000, "X") }, maxAggregateBytes = 1_000)
        assertTrue(outcome is PatchOutcome.Failure)
    }

    @Test
    fun fileAndMemoryPathsAgreeThroughRomPatcher() {
        val patch = ips(finalSize = 7) { literal(1, "XY"); run(4, 9, 'R') }
        val file = tmp.newFile("hack.ips").apply { writeBytes(patch) }
        val fromMemory = RomPatcher.apply(source, patch) as PatchOutcome.Success
        val fromFile = RomPatcher.apply(source, file) as PatchOutcome.Success
        assertArrayEquals("aXYdRRR".toByteArray(), fromMemory.outputBytes)
        assertArrayEquals(fromMemory.outputBytes, fromFile.outputBytes)
        assertEquals(PatchFormat.IPS, fromFile.format)
        assertEquals(RomPatcher.inspect(patch), RomPatcher.inspect(file))
        assertArrayEquals("the base ROM is never modified", "abcdefgh".toByteArray(), source)
    }

    @Test
    fun headerAdmitsThatIpsDoesNotIdentifyItsBaseRom() {
        val patch = ips { literal(0, "X") }
        val header = RomPatcher.inspect(patch)
        assertFalse(header.format.identifiesSource)
        assertFalse(PatchFormat.IPS32.identifiesSource)
        assertTrue(PatchFormat.BPS.identifiesSource && PatchFormat.UPS.identifiesSource)
        assertEquals(PatchHeader.UNKNOWN_SIZE, header.sourceSize)
        assertEquals(PatchHeader.UNKNOWN_CRC32, header.sourceCrc32)
        assertEquals(CRC32().apply { update(patch) }.value, header.patchCrc32)
    }

    private fun apply(patch: ByteArray) = RomPatcher.apply(source, patch)

    private fun assertTarget(expected: String, patch: ByteArray) {
        val outcome = apply(patch)
        assertTrue(outcome.toString(), outcome is PatchOutcome.Success)
        assertEquals(expected, String((outcome as PatchOutcome.Success).outputBytes, Charsets.ISO_8859_1))
    }

    private fun assertFailure(patch: ByteArray, reason: String) {
        val outcome = apply(patch)
        assertTrue(outcome.toString(), outcome is PatchOutcome.Failure)
        val actual = (outcome as PatchOutcome.Failure).reason
        assertTrue(actual, actual.contains(reason))
    }

    private class Records(private val offsetBytes: Int) {
        val out = ByteArrayOutputStream()
        fun number(value: Int, bytes: Int) {
            for (shift in (bytes - 1) * 8 downTo 0 step 8) out.write(value ushr shift)
        }
        fun literal(offset: Int, text: String) {
            number(offset, offsetBytes); number(text.length, 2); out.write(text.toByteArray())
        }
        fun run(offset: Int, length: Int, fill: Char) {
            number(offset, offsetBytes); number(0, 2); number(length, 2); out.write(fill.code)
        }
    }

    private fun ips(finalSize: Int? = null, block: Records.() -> Unit): ByteArray = Records(3).run {
        out.write("PATCH".toByteArray()); block(); out.write("EOF".toByteArray())
        if (finalSize != null) number(finalSize, 3)
        out.toByteArray()
    }

    private fun ips32(finalSize: Int? = null, block: Records.() -> Unit): ByteArray = Records(4).run {
        out.write("IPS32".toByteArray()); block(); out.write("EEOF".toByteArray())
        if (finalSize != null) number(finalSize, 4)
        out.toByteArray()
    }
}
