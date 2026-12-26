package com.dazix.caelis.data.horizon

import com.dazix.caelis.data.horizon.DemTileDownloader.Companion.UNKNOWN_LENGTH
import com.dazix.caelis.domain.horizon.DemResolution
import com.dazix.caelis.domain.horizon.DemResolution.COARSE
import com.dazix.caelis.domain.horizon.DemResolution.FULL
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.DemTileRequest
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DemTileSourceTest {

    private val near = DemTileRequest(DemTileKey(50, 14), FULL)
    private val far = DemTileRequest(DemTileKey(50, 15), COARSE)
    private val third = DemTileRequest(DemTileKey(50, 16), COARSE)

    /** Stands in for both servers and writes down, in order, what each of them was asked. */
    private class FakeDownloader(private val host: (DemTileKey, DemResolution) -> Long?) : DemTileDownloader({ true }) {
        val asked = mutableListOf<String>()

        override suspend fun compactLength(key: DemTileKey, resolution: DemResolution): Long? {
            asked += "host HEAD $key ${resolution.path}"
            return host(key, resolution)
        }

        override suspend fun contentLength(key: DemTileKey): Long {
            asked += "skadi HEAD $key"
            return 7_000_000L
        }

        override suspend fun download(key: DemTileKey, out: OutputStream, onProgress: ((Long, Long) -> Unit)?) {
            asked += "skadi GET $key"
        }

        override suspend fun downloadCompact(
            key: DemTileKey,
            resolution: DemResolution,
            out: OutputStream,
            onProgress: ((Long, Long) -> Unit)?,
        ) {
            asked += "host GET $key ${resolution.path}"
        }
    }

    private fun locate(downloader: DemTileDownloader, vararg requests: DemTileRequest, enabled: Boolean = true, sizes: Boolean = true) =
        runBlocking { DemTileSource(downloader) { enabled }.locate(requests.toList(), sizes) }

    @Test
    fun `switched off, the app's host is never contacted`() {
        val downloader = FakeDownloader { _, _ -> error("asked") }

        assertEquals(
            listOf(DemTileOffer(near.key, FULL, compact = false, bytes = 7_000_000L, provisional = false)),
            locate(downloader, near, enabled = false),
        )
        assertEquals(listOf("skadi HEAD N50E014"), downloader.asked)
    }

    @Test
    fun `switched off and without sizes, nothing is sent at all`() {
        val downloader = FakeDownloader { _, _ -> error("asked") }

        val offer = locate(downloader, near, enabled = false, sizes = false).single()

        assertEquals(UNKNOWN_LENGTH, offer.bytes)
        assertEquals(emptyList<String>(), downloader.asked)
    }

    @Test
    fun `a tile the host has is offered as asked for, with its size`() {
        val downloader = FakeDownloader { _, resolution -> if (resolution == FULL) 3_800_000L else 900_000L }

        assertEquals(
            listOf(
                DemTileOffer(near.key, FULL, compact = true, bytes = 3_800_000L, provisional = false),
                DemTileOffer(far.key, COARSE, compact = true, bytes = 900_000L, provisional = false),
            ),
            locate(downloader, near, far),
        )
        assertEquals(listOf("host HEAD N50E014 1s", "host HEAD N50E015 3s"), downloader.asked)
    }

    @Test
    fun `a tile the host does not have comes from Skadi in full, and only that one`() {
        val downloader = FakeDownloader { key, _ -> if (key == far.key) null else 900_000L }

        assertEquals(
            listOf(
                DemTileOffer(far.key, FULL, compact = false, bytes = 7_000_000L, provisional = false),
                DemTileOffer(third.key, COARSE, compact = true, bytes = 900_000L, provisional = false),
            ),
            locate(downloader, far, third),
        )
    }

    @Test
    fun `a host that is down is asked once and Skadi serves the rest`() {
        val failures = listOf(SocketTimeoutException("no answer"), DemTileDownloader.ServerException(503))
        for (failure in failures) {
            val downloader = FakeDownloader { _, _ -> throw failure }

            val offers = locate(downloader, near, far, third)

            assertEquals("$failure", 1, downloader.asked.count { it.startsWith("host") })
            assertTrue("$failure", offers.all { !it.compact && it.resolution == FULL && it.bytes == 7_000_000L })
            assertTrue("the host may be back next time", offers.all { it.provisional })
        }
    }

    @Test
    fun `what was found before the host went down is kept`() {
        val downloader = FakeDownloader { key, _ -> if (key == near.key) 3_800_000L else throw IOException("gone") }

        val offers = locate(downloader, near, far)

        assertEquals(listOf(true, false), offers.map { it.compact })
        assertEquals(listOf(false, true), offers.map { it.provisional })
    }

    @Test
    fun `a refused consent is not taken for a host that is down`() {
        val downloader = FakeDownloader { _, _ -> throw DemTileDownloader.NotPermittedException() }

        val error = runCatching { locate(downloader, near, far) }.exceptionOrNull()

        assertTrue("got $error", error is DemTileDownloader.NotPermittedException)
        assertEquals("Skadi must not be tried behind the user's back", 1, downloader.asked.size)
    }

    @Test
    fun `a run that already found the host down does not wait for it again`() {
        val downloader = FakeDownloader { _, _ -> error("asked") }

        val offer = runBlocking { DemTileSource(downloader) { true }.locate(listOf(far), wantSizes = true, skipHost = true) }.single()

        assertEquals(DemTileOffer(far.key, FULL, compact = false, bytes = 7_000_000L, provisional = true), offer)
    }

    // ---- Between runs ----

    @Test
    fun `an answer is remembered, so waiting for a tap sends nothing more`() = runBlocking {
        val downloader = FakeDownloader { key, _ -> if (key == near.key) 3_800_000L else null }
        val memory = DemOfferMemory(DemTileSource(downloader) { true })
        assertFalse(memory.knows(listOf(near, far)))

        val first = memory.locate(listOf(near, far))
        val asked = downloader.asked.size

        assertTrue(memory.knows(listOf(near, far)))
        assertEquals(first, memory.locate(listOf(near, far)))
        assertEquals(asked, downloader.asked.size)

        // The same tile in another resolution is another file with another size.
        assertFalse(memory.knows(listOf(near.copy(resolution = COARSE))))

        memory.forget(near)
        assertFalse(memory.knows(listOf(near)))
        assertTrue(memory.knows(listOf(far)))
        memory.clear()
        assertFalse(memory.knows(listOf(far)))
    }

    @Test
    fun `a way round a dead host is not remembered, and the host is asked once a run`() = runBlocking {
        var up = false
        val downloader = FakeDownloader { _, _ -> if (up) 900_000L else throw IOException("down") }
        val memory = DemOfferMemory(DemTileSource(downloader) { true })

        assertTrue(memory.locate(listOf(near, far, third)).none { it.compact })
        assertEquals(1, downloader.asked.count { it.startsWith("host") })

        up = true
        assertTrue(memory.locate(listOf(near, far, third)).all { it.compact })
    }

    @Test
    fun `what was remembered of a host is not used once the run knows it is down`() = runBlocking {
        val downloader = FakeDownloader { _, _ -> 900_000L }
        val memory = DemOfferMemory(DemTileSource(downloader) { true })
        memory.locate(listOf(near, far))

        assertTrue(memory.locate(listOf(near, far), skipHost = true).none { it.compact })
        assertTrue("it may be back for the next run", memory.locate(listOf(near, far)).all { it.compact })
    }

    @Test
    fun `an offer is fetched from where it was found`() = runBlocking {
        val downloader = FakeDownloader { _, _ -> 1L }
        val source = DemTileSource(downloader) { true }

        source.fetch(DemTileOffer(far.key, COARSE, compact = true, bytes = 1L, provisional = false), ByteArrayOutputStream())
        source.fetch(DemTileOffer(near.key, FULL, compact = false, bytes = 1L, provisional = false), ByteArrayOutputStream())

        assertEquals(listOf("host GET N50E015 3s", "skadi GET N50E014"), downloader.asked)
    }
}
