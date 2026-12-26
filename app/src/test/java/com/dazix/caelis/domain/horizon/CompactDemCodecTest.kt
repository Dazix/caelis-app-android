package com.dazix.caelis.domain.horizon

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactDemCodecTest {

    /** Written by `data_pipeline/test_generate_dem.py --write-fixture`, not by the encoder below. */
    private val fixture = resource("void_edge.dem")
    private val fixtureHgt = resource("void_edge.hgt")

    @Test
    fun `a tile made by the pipeline decodes to its hgt byte for byte`() {
        assertArrayEquals(fixtureHgt, decode(fixture, side = 9))
    }

    @Test
    fun `heights over the whole range of the type and voids survive`() {
        val random = Random(1)
        val side = 40
        val samples = ShortArray(side * side) {
            if (it % 7 == 0) HgtTile.VOID_SAMPLE.toShort() else random.nextInt(-32768, 32768).toShort()
        }

        assertArrayEquals(hgt(samples), decode(encode(samples, side), side))
    }

    @Test
    fun `a file that arrives a few bytes at a time decodes the same`() {
        val trickle = object : InputStream() {
            private val inner = ByteArrayInputStream(fixture)
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, minOf(len, 3))
        }
        val out = ByteArrayOutputStream()

        CompactDemCodec.decode(trickle, out, 9)

        assertArrayEquals(fixtureHgt, out.toByteArray())
    }

    @Test
    fun `a foreign file, another version and the other resolution are refused`() {
        assertRefused("magic", withInt(0, 0x12345678))
        assertRefused("version", withInt(4, 2))
        assertRefused("side", fixture, side = 1201)
        assertRefused("empty", ByteArray(0))
        assertRefused("web page", "<html><body>Sign in to the Wi-Fi</body></html>".toByteArray())
    }

    @Test
    fun `a payload that is cut off, damaged, short or long is refused`() {
        val header = fixture.copyOf(12)
        val residuals = GZIPInputStream(ByteArrayInputStream(fixture, 12, fixture.size - 12)).readBytes()

        assertRefused("cut off", fixture.copyOf(fixture.size - 20))
        // The last eight bytes are the checksum and the length: all the rows are there without them.
        assertRefused("cut off in the trailer", fixture.copyOf(fixture.size - 4))
        assertRefused("damaged", fixture.copyOf().also { it[fixture.size - 6] = (it[fixture.size - 6] + 1).toByte() })
        assertRefused("short", header + gzip(residuals.copyOf(residuals.size - 2)))
        assertRefused("long", header + gzip(residuals + ByteArray(2)))
    }

    private fun assertRefused(what: String, data: ByteArray, side: Int = 9) {
        val error = runCatching { decode(data, side) }.exceptionOrNull()
        assertTrue("$what: got $error", error is IOException)
    }

    private fun decode(data: ByteArray, side: Int): ByteArray =
        ByteArrayOutputStream().also { CompactDemCodec.decode(ByteArrayInputStream(data), it, side) }.toByteArray()

    private fun encode(samples: ShortArray, side: Int): ByteArray =
        ByteArrayOutputStream().also { CompactDemCodec.encode(samples, side, it) }.toByteArray()

    private fun hgt(samples: ShortArray): ByteArray =
        ByteBuffer.allocate(samples.size * 2).also { it.asShortBuffer().put(samples) }.array()

    private fun gzip(data: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(data) } }.toByteArray()

    private fun withInt(offset: Int, value: Int): ByteArray =
        fixture.copyOf().also { ByteBuffer.wrap(it).putInt(offset, value) }

    private fun resource(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/dem/$name")) { "missing fixture $name" }.use { it.readBytes() }
}
