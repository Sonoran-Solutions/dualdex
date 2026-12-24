package com.dualdex.library

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32

/**
 * Clean-room IPS (`PATCH`…`EOF`) and IPS32 (`IPS32`…`EEOF`) decoder.
 *
 * A record is a big-endian offset (3 bytes for IPS, 4 for IPS32), a 2-byte length and that many
 * bytes; length 0 means a 2-byte run length and one fill byte. A final size as wide as an offset may
 * follow the end marker, which shortens the output.
 *
 * The format stores no checksums and does not say which ROM it is for, so the structure is all
 * that can be verified: every record is checked before the output is allocated, and the caller
 * must have the user name the base ROM.
 */
object IpsPatcher {
    /** [offsetBytes] is also the width of the optional final size. */
    private class Layout(val offsetBytes: Int, val endMarker: Long)

    /** [extent] is the end of the furthest write; [finalSize] is the optional size after the end marker. */
    private class Scan(val extent: Int, val finalSize: Int?)

    private fun layoutOf(format: PatchFormat): Layout = when (format) {
        PatchFormat.IPS -> Layout(offsetBytes = 3, endMarker = 0x454F46)
        PatchFormat.IPS32 -> Layout(offsetBytes = 4, endMarker = 0x45454F46)
        PatchFormat.BPS, PatchFormat.UPS -> throw PatchException("${format.name} is not an IPS format.")
    }

    internal fun inspect(patch: ByteArray, format: PatchFormat): PatchHeader =
        inspect(patch.size.toLong(), format) { ByteArrayInputStream(patch) }

    internal fun inspect(patchFile: File, format: PatchFormat): PatchHeader =
        inspect(patchFile.length(), format) { FileInputStream(patchFile) }

    internal fun apply(
        source: ByteArray,
        patch: ByteArray,
        format: PatchFormat,
        maxAggregateBytes: Long = RomPatcher.MAX_AGGREGATE_BYTES
    ): PatchResult = apply(source, patch.size.toLong(), format, maxAggregateBytes) { ByteArrayInputStream(patch) }

    internal fun apply(
        source: ByteArray,
        patchFile: File,
        format: PatchFormat,
        maxAggregateBytes: Long = RomPatcher.MAX_AGGREGATE_BYTES
    ): PatchResult = apply(source, patchFile.length(), format, maxAggregateBytes) { FileInputStream(patchFile) }

    private fun inspect(patchSize: Long, format: PatchFormat, open: () -> InputStream): PatchHeader {
        RomPatcher.checkAllocationBudget(sourceSize = 0L, patchSize = patchSize, targetSize = 0L)
        scan(patchSize, format, open)
        return PatchHeader(
            format = format,
            sourceSize = PatchHeader.UNKNOWN_SIZE,
            targetSize = PatchHeader.UNKNOWN_SIZE,
            sourceCrc32 = PatchHeader.UNKNOWN_CRC32,
            targetCrc32 = PatchHeader.UNKNOWN_CRC32,
            patchCrc32 = crc32(open())
        )
    }

    private fun apply(
        source: ByteArray,
        patchSize: Long,
        format: PatchFormat,
        maxAggregateBytes: Long,
        open: () -> InputStream
    ): PatchResult = try {
        RomPatcher.checkAllocationBudget(source.size.toLong(), patchSize, 0L, maxAggregateBytes)
        val scan = scan(patchSize, format, open)
        val written = maxOf(source.size, scan.extent)
        // A final size only ever cuts the output. A larger one means the wrong base or a bad patch.
        if (scan.finalSize != null && scan.finalSize > written) {
            throw PatchException("IPS final size is larger than the patched ROM. Check that this is the right base ROM.")
        }
        val targetSize = scan.finalSize ?: written
        if (targetSize == 0) throw PatchException("IPS patch would produce an empty ROM.")
        RomPatcher.checkAllocationBudget(source.size.toLong(), patchSize, targetSize.toLong(), maxAggregateBytes)

        val target = source.copyOf(targetSize)
        IpsReader(open(), patchSize).use { reader ->
            readRecords(reader, format, object : RecordSink {
                override fun literal(offset: Int, length: Int) = reader.copyTo(target, offset, length)
                override fun fill(offset: Int, length: Int, value: Byte) {
                    if (offset < target.size) target.fill(value, offset, minOf(offset + length, target.size))
                }
            })
        }
        PatchResult.Success(target, crc32(target))
    } catch (e: IllegalArgumentException) {
        PatchResult.Failure(e.message.orEmpty())
    }

    /** Walks every record without allocating output, so [apply] knows the exact target size. */
    private fun scan(patchSize: Long, format: PatchFormat, open: () -> InputStream): Scan {
        var extent = 0
        val finalSize = IpsReader(open(), patchSize).use { reader ->
            readRecords(reader, format, object : RecordSink {
                override fun literal(offset: Int, length: Int) {
                    reader.skip(length)
                    extent = maxOf(extent, offset + length)
                }
                override fun fill(offset: Int, length: Int, value: Byte) {
                    extent = maxOf(extent, offset + length)
                }
            })
        }
        return Scan(extent, finalSize)
    }

    private interface RecordSink {
        /** Must consume exactly [length] bytes from the reader. */
        fun literal(offset: Int, length: Int)
        fun fill(offset: Int, length: Int, value: Byte)
    }

    /** Feeds each record to [sink] and returns the final size after the end marker, if there is one. */
    private fun readRecords(reader: IpsReader, format: PatchFormat, sink: RecordSink): Int? {
        val layout = layoutOf(format)
        for (expected in format.magic) {
            if (reader.byte() != expected.code) throw PatchException("Invalid ${format.magic} header.")
        }
        while (true) {
            // IPS cannot tell a record at offset 0x454F46 from the end marker. Reading it as the end
            // leaves unexplained bytes behind, so such a patch is refused rather than misapplied.
            val offset = reader.number(layout.offsetBytes)
            if (offset == layout.endMarker) break
            val length = reader.number(2).toInt()
            if (length != 0) {
                checkRange(offset, length)
                sink.literal(offset.toInt(), length)
            } else {
                val run = reader.number(2).toInt()
                if (run == 0) throw PatchException("IPS run has no length.")
                checkRange(offset, run)
                sink.fill(offset.toInt(), run, reader.byte().toByte())
            }
        }
        return when {
            reader.remaining == 0L -> null
            reader.remaining == layout.offsetBytes.toLong() -> {
                // Unsigned: compared before it is narrowed, so four bytes cannot turn negative.
                val size = reader.number(layout.offsetBytes)
                if (size > RomPatcher.MAX_ROM_BYTES) {
                    throw PatchException("IPS final size is larger than the ${RomPatcher.MAX_ROM_BYTES / (1024 * 1024)} MiB ROM limit.")
                }
                size.toInt()
            }
            else -> throw PatchException("${format.name} patch has unexpected data after its end marker.")
        }
    }

    private fun checkRange(offset: Long, length: Int) {
        if (offset + length > RomPatcher.MAX_ROM_BYTES) {
            throw PatchException("IPS record writes past the ${RomPatcher.MAX_ROM_BYTES / (1024 * 1024)} MiB ROM limit.")
        }
    }

    private class IpsReader(input: InputStream, size: Long) : Closeable {
        private val stream = BufferedInputStream(input, 64 * 1024)
        var remaining: Long = size
            private set

        fun byte(): Int {
            if (remaining <= 0L) throw truncated()
            val value = stream.read()
            if (value < 0) throw truncated()
            remaining--
            return value
        }

        fun number(bytes: Int): Long {
            var value = 0L
            repeat(bytes) { value = (value shl 8) or byte().toLong() }
            return value
        }

        fun skip(length: Int) {
            if (length > remaining) throw truncated()
            repeat(length) { byte() }
        }

        /** Reads [length] bytes to [offset], dropping any that a final size cuts off. */
        fun copyTo(target: ByteArray, offset: Int, length: Int) {
            if (length > remaining) throw truncated()
            val kept = (target.size - offset).coerceIn(0, length)
            var copied = 0
            while (copied < kept) {
                val count = stream.read(target, offset + copied, kept - copied)
                if (count <= 0) throw truncated()
                copied += count
            }
            remaining -= kept
            skip(length - kept)
        }

        private fun truncated() = PatchException("Truncated IPS patch data.")

        override fun close() = stream.close()
    }

    private fun crc32(input: InputStream): Long = input.use {
        val crc = CRC32()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            if (count == 0) throw IOException("Could not read the patch.")
            crc.update(buffer, 0, count)
        }
        crc.value
    }
}
