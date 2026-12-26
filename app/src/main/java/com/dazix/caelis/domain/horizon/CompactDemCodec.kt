package com.dazix.caelis.domain.horizon

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The `.dem` file of the app's own tile host: an `.hgt` grid stored as differences from what its
 * neighbours predict, which gzip packs to about half of the plain grid.
 *
 * ```
 * magic   int32  "CDEM"
 * version int32  1
 * side    int32  3601 or 1201
 * payload gzip(big-endian int16 residuals, row by row)
 * ```
 *
 * The prediction is `W + N - NW`, `W` in row 0, `N` in column 0. All of it wraps at 16 bits, here and
 * in the encoder (`data_pipeline/generate_dem.py`), which is what carries a void (-32768) through.
 */
object CompactDemCodec {

    private const val MAGIC = 0x4344454D
    private const val VERSION = 1
    private const val GZIP_BUFFER = 64 * 1024

    /**
     * Writes the plain `.hgt` grid of [input] to [out], one row in memory at a time. Never writes more
     * than [expectedSide]² posts, whatever the file claims or inflates to.
     *
     * @throws IOException when the file is not a tile of [expectedSide], or is damaged or incomplete.
     *   Part of the grid may have reached [out] by then, so the caller must drop it.
     */
    @Throws(IOException::class)
    fun decode(input: InputStream, out: OutputStream, expectedSide: Int) {
        val header = DataInputStream(input)
        val magic = header.readInt()
        if (magic != MAGIC) throw IOException("not a compact tile: magic $magic")
        val version = header.readInt()
        if (version != VERSION) throw IOException("compact tile version $version, expected $VERSION")
        val side = header.readInt()
        if (side != expectedSide) throw IOException("compact tile of side $side, expected $expectedSide")

        val residuals = DataInputStream(GZIPInputStream(input, GZIP_BUFFER))
        val bytes = ByteArray(side * 2)
        // The row above, overwritten from the left as the current one is decoded.
        val row = IntArray(side)
        for (y in 0 until side) {
            residuals.readFully(bytes)
            var west = 0
            var northWest = 0
            for (x in 0 until side) {
                val residual = (bytes[2 * x].toInt() shl 8) or (bytes[2 * x + 1].toInt() and 0xFF)
                val north = row[x]
                // In row 0 "north" is still 0 everywhere, and in column 0 so are both others, so the
                // one formula covers the edges as well.
                val height = (west + north - northWest + residual).toShort().toInt()
                northWest = north
                west = height
                row[x] = height
                bytes[2 * x] = (height shr 8).toByte()
                bytes[2 * x + 1] = height.toByte()
            }
            out.write(bytes)
        }
        // Reading past the last row is also what makes gzip check the length and the checksum.
        if (residuals.read() != -1) throw IOException("compact tile holds more than $side rows")
    }

    /** The inverse of [decode], for tests; the published tiles are made by the pipeline. */
    fun encode(samples: ShortArray, side: Int, out: OutputStream) {
        require(samples.size == side * side) { "${samples.size} samples for a side of $side" }
        DataOutputStream(out).apply {
            writeInt(MAGIC)
            writeInt(VERSION)
            writeInt(side)
            flush()
        }
        val gzip = GZIPOutputStream(out, GZIP_BUFFER)
        val data = DataOutputStream(gzip.buffered(GZIP_BUFFER))
        for (y in 0 until side) {
            for (x in 0 until side) {
                val i = y * side + x
                val west = if (x > 0) samples[i - 1].toInt() else 0
                val north = if (y > 0) samples[i - side].toInt() else 0
                val northWest = if (x > 0 && y > 0) samples[i - side - 1].toInt() else 0
                data.writeShort(samples[i] - (west + north - northWest))
            }
        }
        data.flush()
        gzip.finish()
    }
}
