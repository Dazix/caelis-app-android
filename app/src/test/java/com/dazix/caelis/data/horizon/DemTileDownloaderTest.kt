package com.dazix.caelis.data.horizon

import com.dazix.caelis.domain.horizon.CompactDemCodec
import com.dazix.caelis.domain.horizon.DemResolution.COARSE
import com.dazix.caelis.domain.horizon.DemResolution.FULL
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.HgtTile
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The real [DemTileDownloader.download] against a server on the loopback interface, which is what a
 * compromised or redirected tile host would look like from the phone.
 */
class DemTileDownloaderTest {

    private val key = DemTileKey.containing(50.0, 15.0)
    private lateinit var server: HttpServer
    private var payload = ByteArray(0)
    private var status = 200
    private val userAgents = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val requests = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { exchange ->
                requests += "${exchange.requestMethod} ${exchange.requestURI}"
                userAgents += exchange.requestHeaders.getFirst("User-Agent")
                if (exchange.requestMethod == "HEAD") {
                    exchange.responseHeaders.add("Content-Length", payload.size.toString())
                    exchange.sendResponseHeaders(status, -1)
                } else {
                    exchange.sendResponseHeaders(status, payload.size.toLong())
                    exchange.responseBody.use { it.write(payload) }
                }
                exchange.close()
            }
            start()
        }
    }

    @After
    fun stop() = server.stop(0)

    private fun downloader() = DemTileDownloader(
        consent = { true },
        baseUrl = "http://127.0.0.1:${server.address.port}",
        compactBaseUrl = "http://127.0.0.1:${server.address.port}/v1",
    )

    // ---- The app's own host ----

    private val coarseSamples = ShortArray(COARSE.side * COARSE.side) { (it % 1201 / 3 + it / 1201).toShort() }

    private fun compact(samples: ShortArray, side: Int): ByteArray =
        ByteArrayOutputStream().also { CompactDemCodec.encode(samples, side, it) }.toByteArray()

    @Test
    fun `a compact tile is asked for by name and arrives as a plain grid`() = runBlocking {
        payload = compact(coarseSamples, COARSE.side)
        val out = ByteArrayOutputStream()
        val progress = mutableListOf<Pair<Long, Long>>()

        downloader().downloadCompact(key, COARSE, out) { received, total -> progress += received to total }

        assertEquals(listOf("GET /v1/3s/N50/N50E015.dem"), requests.toList())
        val expected = ByteBuffer.allocate(COARSE.gridBytes.toInt()).also { it.asShortBuffer().put(coarseSamples) }.array()
        assertArrayEquals(expected, out.toByteArray())
        // The bytes that cross the network, not the grid they expand to.
        assertEquals(payload.size.toLong() to payload.size.toLong(), progress.last())
        assertEquals(payload.size.toLong(), progress.first().second)
    }

    @Test
    fun `the size comes from a HEAD, and a 404 means the host does not have the tile`() = runBlocking {
        payload = ByteArray(1234)
        assertEquals(1234L, downloader().compactLength(key, FULL))
        status = 404
        assertNull(downloader().compactLength(key, FULL))
        assertEquals(List(2) { "HEAD /v1/1s/N50/N50E015.dem" }, requests.toList())

        status = 503
        val error = runCatching { downloader().compactLength(key, FULL) }.exceptionOrNull()
        assertTrue("got $error", error is DemTileDownloader.ServerException)
    }

    @Test
    fun `a compact tile that is something else ends in an error`() = runBlocking {
        val bomb = compact(ShortArray(4), 2).copyOf(12).also { ByteBuffer.wrap(it).putInt(8, FULL.side) } +
            gzipZeros(HgtTile.MAX_GRID_BYTES + 1)
        val wrong = mapOf(
            "a coarse tile for a full one" to compact(coarseSamples, COARSE.side),
            "a web page" to "<html></html>".toByteArray(),
            "more rows than its side" to bomb,
        )
        for ((what, body) in wrong) {
            payload = body
            val sink = CountingSink()

            val error = runCatching { downloader().downloadCompact(key, FULL, sink) }.exceptionOrNull()

            assertTrue("$what: got $error", error is IOException)
            assertTrue("$what wrote ${sink.count} bytes", sink.count <= HgtTile.MAX_GRID_BYTES)
        }
    }

    @Test
    fun `the app's own host is not told the phone's model and Android version`() = runBlocking {
        // The platform's default User-Agent carries both, and the privacy policy lists what this host gets.
        payload = compact(coarseSamples, COARSE.side)

        downloader().compactLength(key, COARSE)
        downloader().downloadCompact(key, COARSE, CountingSink())

        assertEquals(listOf("Caelis", "Caelis"), userAgents.toList())
    }

    @Test
    fun `without consent the host hears nothing`() = runBlocking {
        val refused = DemTileDownloader(consent = { false }, compactBaseUrl = "http://127.0.0.1:${server.address.port}/v1")

        val errors = listOf(
            runCatching { refused.compactLength(key, FULL) },
            runCatching { refused.downloadCompact(key, FULL, CountingSink()) },
        ).map { it.exceptionOrNull() }

        assertTrue("got $errors", errors.all { it is DemTileDownloader.NotPermittedException })
        assertEquals(emptyList<String>(), requests.toList())
    }

    // ---- Skadi ----

    @Test
    fun `a gzip that inflates past the largest tile stops at that size, not at a full disk`() = runBlocking {
        // Zeros compress about a thousandfold: this is a few tens of kilobytes on the wire.
        payload = gzipZeros(HgtTile.MAX_GRID_BYTES + 1)
        assertTrue("the bomb has to be small to mean anything", payload.size < 100 * 1024)
        val sink = CountingSink()

        val error = runCatching { downloader().download(key, sink) }.exceptionOrNull()

        assertTrue("got $error", error is BoundedOutputStream.LimitExceededException)
        assertTrue("wrote ${sink.count} bytes", sink.count <= HgtTile.MAX_GRID_BYTES)
    }

    @Test
    fun `a 1 arcsecond tile, the largest there is, still goes through whole`() = runBlocking {
        payload = gzipZeros(HgtTile.MAX_GRID_BYTES)
        val sink = CountingSink()

        downloader().download(key, sink)

        assertEquals(HgtTile.MAX_GRID_BYTES, sink.count)
    }

    private fun gzipZeros(count: Long): ByteArray {
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { gzip ->
            val chunk = ByteArray(64 * 1024)
            var left = count
            while (left > 0) {
                val n = minOf(left, chunk.size.toLong()).toInt()
                gzip.write(chunk, 0, n)
                left -= n
            }
        }
        return compressed.toByteArray()
    }

    /** Counts instead of keeping 26 MB on the heap. */
    private class CountingSink : OutputStream() {
        var count = 0L
        override fun write(b: Int) {
            count++
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            count += len
        }
    }
}
