package com.dazix.caelis.data.horizon

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dazix.caelis.domain.horizon.DemResolution
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.LandmarkPeak
import com.dazix.caelis.domain.horizon.LandmarkTileCodec
import com.dazix.caelis.domain.horizon.OfflineRegion
import com.dazix.caelis.domain.map.TileSelection
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineTerrainDownloaderTest {

    private lateinit var context: Context
    private lateinit var offlineDir: File
    private lateinit var cacheDir: File
    private lateinit var repository: OfflineRegionRepository
    private lateinit var tileCache: DemTileCache
    private lateinit var fakeDownloader: DemTileDownloader
    private lateinit var offlineDownloader: OfflineTerrainDownloader

    private val downloadedKeys = mutableListOf<DemTileKey>()
    // LandmarkSource fetches a few tiles at once on Dispatchers.IO, so the stub is called concurrently.
    private val landmarkKeys: MutableList<DemTileKey> = java.util.Collections.synchronizedList(mutableListOf())
    private var landmarkServerDown = false
    private val announcedLengths = mutableMapOf<DemTileKey, Long>()
    private val lengthAsked = mutableListOf<DemTileKey>()
    private lateinit var landmarkDir: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        offlineDir = File(context.filesDir, OfflineRegionRepository.OFFLINE_DIR_NAME).apply {
            deleteRecursively()
            mkdirs()
        }
        cacheDir = File(context.cacheDir, "dem").apply {
            deleteRecursively()
            mkdirs()
        }
        downloadedKeys.clear()
        landmarkKeys.clear()
        announcedLengths.clear()
        lengthAsked.clear()
        landmarkServerDown = false
        File(context.cacheDir, DemTileCache.COARSE_DIR_NAME).deleteRecursively()
        landmarkDir = File(context.cacheDir, "landmarks").apply { deleteRecursively() }

        repository = OfflineRegionRepository(context)
        tileCache = DemTileCache(context)

        fakeDownloader = object : DemTileDownloader(consent = { true }) {
            override suspend fun download(
                key: DemTileKey,
                out: OutputStream,
                onProgress: ((receivedBytes: Long, totalBytes: Long) -> Unit)?,
            ) {
                downloadedKeys.add(key)
                // Write valid 1201x1201 short grid bytes
                val validTileBytes = ByteArray(1201 * 1201 * 2)
                out.write(validTileBytes)
                onProgress?.invoke(validTileBytes.size.toLong(), validTileBytes.size.toLong())
            }

            override suspend fun contentLength(key: DemTileKey): Long {
                lengthAsked.add(key)
                return announcedLengths[key] ?: UNKNOWN_LENGTH
            }

            override suspend fun downloadLandmarks(key: DemTileKey, out: OutputStream): Boolean {
                landmarkKeys.add(key)
                // An HTTP error, not a lost connection: LandmarkSource stops trying the other tiles after
                // an IOException, so whether the third tile was asked would depend on whether it had
                // already started when the first one failed (it had not, once, on CI). A status error is
                // each tile's own answer, so every tile is asked on every run.
                if (landmarkServerDown) throw DemTileDownloader.ServerException(503)
                LandmarkTileCodec.write(out, listOf(LandmarkPeak(key.latSouth + 0.5, key.lonWest + 0.5, 1000, "Hill")))
                return true
            }
        }

        offlineDownloader = OfflineTerrainDownloader(context, repository, tileCache, fakeDownloader)
    }

    @After
    fun tearDown() {
        offlineDir.deleteRecursively()
        cacheDir.deleteRecursively()
        landmarkDir.deleteRecursively()
    }

    @Test
    fun `estimate correctly classifies tiles into offline, cached, and network`() {
        val tile1 = DemTileKey(50, 14)
        val tile2 = DemTileKey(50, 15)

        // tile1 is already in offline storage
        File(offlineDir, tile1.fileName).writeBytes(ByteArray(1201 * 1201 * 2))

        // tile2 is in volatile cache
        File(cacheDir, tile2.fileName).writeBytes(ByteArray(1201 * 1201 * 2))

        val estimate = offlineDownloader.estimate(TileSelection.Circle(50.5, 14.5, 50).tiles())
        assertTrue(estimate.requiredTiles.contains(tile1))
        assertTrue(estimate.promoteFromCache.contains(tile2) || !estimate.needNetworkDownload.contains(tile1))
    }

    @Test
    fun `downloadRegion promotes cached tile to offline storage without network download`() = runBlocking {
        val targetLat = 50.5
        val targetLon = 14.5
        val required = TileSelection.Circle(targetLat, targetLon, 20).tiles().toList()
        assertEquals(1, required.size)
        val key = required.first()

        // Put tile in volatile cache
        val cacheFile = File(cacheDir, key.fileName).apply {
            writeBytes(ByteArray(1201 * 1201 * 2))
        }
        assertTrue(cacheFile.exists())

        val result = offlineDownloader.downloadRegion("Prague Area", OfflineRegion.Shape.Circle(targetLat, targetLon, 20), TileSelection.Circle(targetLat, targetLon, 20).tiles().toList())
        assertTrue(result.isSuccess)

        // Network should NOT have been hit for key
        assertFalse(downloadedKeys.contains(key))

        // Tile should now exist in offline storage
        val offlineFile = File(offlineDir, key.fileName)
        assertTrue(offlineFile.exists())
        assertEquals(1201 * 1201 * 2L, offlineFile.length())

        // Region repository should contain the region
        assertEquals(1, repository.offlineRegions.value.size)
        assertEquals("Prague Area", repository.offlineRegions.value.first().name)
    }

    @Test
    fun `downloadRegion downloads missing tile via downloader when not in cache or offline`() = runBlocking {
        val targetLat = 69.3
        val targetLon = 17.5
        val required = TileSelection.Circle(targetLat, targetLon, 20).tiles().toList()
        val key = required.first()

        val result = offlineDownloader.downloadRegion("Senja", OfflineRegion.Shape.Circle(targetLat, targetLon, 20), TileSelection.Circle(targetLat, targetLon, 20).tiles().toList())
        assertTrue(result.isSuccess)

        // Downloader should have been called
        assertTrue(downloadedKeys.contains(key))

        // Tile should exist in offline storage
        val offlineFile = File(offlineDir, key.fileName)
        assertTrue(offlineFile.exists())
        assertEquals(1201 * 1201 * 2L, offlineFile.length())
    }

    @Test
    fun `a crash leftover part file is swept, a live one and the region's tiles are not`() = runBlocking {
        // filesDir is never reclaimed by Android, so nothing but this sweep would ever remove one.
        val stale = File(offlineDir, "N10E010-crash.part").apply {
            writeBytes(ByteArray(5))
            setLastModified(System.currentTimeMillis() - 60 * 60 * 1000L)
        }
        val live = File(offlineDir, "N11E011-inflight.part").apply { writeBytes(ByteArray(5)) }
        val key = TileSelection.Circle(69.3, 17.5, 20).tiles().toList().first()

        assertTrue(offlineDownloader.downloadRegion("Senja", OfflineRegion.Shape.Circle(69.3, 17.5, 20), TileSelection.Circle(69.3, 17.5, 20).tiles().toList()).isSuccess)

        assertFalse(stale.exists())
        assertTrue("another download may still be writing it", live.exists())
        val parts = offlineDir.list()!!.filter { it.endsWith(".part") }
        assertEquals("only the live one is left", listOf(live.name), parts)
        assertEquals(1201 * 1201 * 2L, File(offlineDir, key.fileName).length())
    }

    @Test
    fun `downloadRegion also fetches the peak tiles of the region`() = runBlocking {
        val keys = TileSelection.Circle(69.3, 17.5, 20).tiles().toList()

        assertTrue(offlineDownloader.downloadRegion("Senja", OfflineRegion.Shape.Circle(69.3, 17.5, 20), TileSelection.Circle(69.3, 17.5, 20).tiles().toList()).isSuccess)

        assertEquals(keys.toSet(), landmarkKeys.toSet())
        keys.forEach { assertTrue("peak tile ${it.name} is cached", File(landmarkDir, "${it.name}.peaks").isFile) }
    }

    @Test
    fun `a failing peak server never fails the region download`() = runBlocking {
        landmarkServerDown = true
        val keys = TileSelection.Circle(69.3, 17.5, 20).tiles().toList()

        val result = offlineDownloader.downloadRegion("Senja", OfflineRegion.Shape.Circle(69.3, 17.5, 20), TileSelection.Circle(69.3, 17.5, 20).tiles().toList())

        assertTrue("terrain must still arrive", result.isSuccess)
        keys.forEach { assertTrue(File(offlineDir, it.fileName).exists()) }
        assertEquals("every peak tile was tried", keys.size, landmarkKeys.size)
        assertEquals(emptyList<String>(), landmarkDir.listFiles().orEmpty().map { it.name })
    }

    @Test
    fun `a hand-picked tile set is downloaded as chosen and saved as a tile set`() = runBlocking {
        val tiles = listOf(DemTileKey(46, 11), DemTileKey(48, 11))

        val region = offlineDownloader.downloadRegion("Alpy", OfflineRegion.Shape.TileSet, tiles).getOrThrow()

        assertEquals(OfflineRegion.Shape.TileSet, region.shape)
        assertEquals("the gap tile is not invented", tiles, region.requiredTiles)
        assertEquals(tiles.toSet(), downloadedKeys.toSet())
        assertEquals(repository.offlineRegions.value.single().requiredTiles, tiles)
    }

    @Test
    fun `estimate sizes the network share by the compressed average and the disk by the unpacked grid`() {
        val offline = DemTileKey(50, 14)
        val cached = DemTileKey(50, 15)
        val missing = DemTileKey(50, 16)
        File(offlineDir, offline.fileName).writeBytes(ByteArray(1201 * 1201 * 2))
        File(cacheDir, cached.fileName).writeBytes(ByteArray(10))

        val estimate = offlineDownloader.estimate(listOf(offline, cached, missing))

        assertEquals(listOf(cached), estimate.promoteFromCache)
        assertEquals(listOf(missing), estimate.needNetworkDownload)
        assertEquals(OfflineTerrainDownloader.AVERAGE_COMPRESSED_TILE_BYTES, estimate.estimatedNetworkBytes)
        assertEquals(
            1201L * 1201 * 2 + 2 * OfflineTerrainDownloader.DISK_TILE_BYTES,
            estimate.estimatedTotalBytes,
        )
    }

    @Test
    fun `the average compressed size is below the unpacked size it used to be confused with`() {
        assertTrue(OfflineTerrainDownloader.AVERAGE_COMPRESSED_TILE_BYTES in 1_000_000L..20_000_000L)
        assertTrue(OfflineTerrainDownloader.DISK_TILE_BYTES > 25_000_000L)
    }

    @Test
    fun `exactLength sums the announced lengths of tiles that need the network only`() = runBlocking {
        val offline = DemTileKey(50, 14)
        val cached = DemTileKey(50, 15)
        val a = DemTileKey(50, 16)
        val b = DemTileKey(50, 17)
        File(offlineDir, offline.fileName).writeBytes(ByteArray(1201 * 1201 * 2))
        File(cacheDir, cached.fileName).writeBytes(ByteArray(10))
        announcedLengths[a] = 7_000_000L
        announcedLengths[b] = 3_000_000L

        assertEquals(10_000_000L, offlineDownloader.exactLength(listOf(offline, cached, a, b)))
        assertEquals("already stored tiles cost no request", listOf(a, b), lengthAsked)
    }

    @Test
    fun `exactLength is null when one tile announces no length`() = runBlocking {
        val a = DemTileKey(50, 16)
        val b = DemTileKey(50, 17)
        announcedLengths[a] = 7_000_000L

        assertEquals(null, offlineDownloader.exactLength(listOf(a, b)))
    }

    // ---- With the app's own host switched on ----

    private val host = mutableMapOf<DemTileKey, ByteArray>()
    private val hostAsked = mutableListOf<String>()
    private var hostDown = false
    private var hostDamaged = false

    private lateinit var regionDownloader: OfflineTerrainDownloader
    private val statesWhileAsked = mutableListOf<OfflineDownloadState>()

    /** The host's half on top of [fakeDownloader]: it has the tiles in [host], and knows nothing of the rest. */
    private fun withHost(): OfflineTerrainDownloader {
        val downloader = object : DemTileDownloader(consent = { true }) {
            override suspend fun compactLength(key: DemTileKey, resolution: DemResolution): Long? {
                hostAsked += "HEAD ${resolution.path} $key"
                statesWhileAsked += regionDownloader.state.value
                if (hostDown) throw java.net.SocketTimeoutException("down")
                return if (key in host) 4_000_000L else null
            }

            override suspend fun downloadCompact(
                key: DemTileKey,
                resolution: DemResolution,
                out: OutputStream,
                onProgress: ((receivedBytes: Long, totalBytes: Long) -> Unit)?,
            ) {
                hostAsked += "GET ${resolution.path} $key"
                if (hostDamaged) {
                    out.write(ByteArray(100))
                    throw java.io.IOException("damaged")
                }
                out.write(host.getValue(key))
            }

            override suspend fun download(key: DemTileKey, out: OutputStream, onProgress: ((receivedBytes: Long, totalBytes: Long) -> Unit)?) =
                fakeDownloader.download(key, out, onProgress)

            override suspend fun contentLength(key: DemTileKey) = fakeDownloader.contentLength(key)
            override suspend fun downloadLandmarks(key: DemTileKey, out: OutputStream) = fakeDownloader.downloadLandmarks(key, out)
        }
        regionDownloader =
            OfflineTerrainDownloader(context, repository, tileCache, downloader, source = DemTileSource(downloader) { true })
        return regionDownloader
    }

    @Test
    fun `a region takes full tiles from the host and the rest from Skadi`() = runBlocking {
        val onHost = DemTileKey(50, 14)
        val elsewhere = DemTileKey(50, 15)
        val grid = ByteArray(3601 * 3601 * 2) { (it % 11).toByte() }
        host[onHost] = grid

        val region = withHost().downloadRegion("Praha", OfflineRegion.Shape.TileSet, listOf(onHost, elsewhere))

        assertTrue(region.isSuccess)
        assertTrue(grid.contentEquals(File(offlineDir, onHost.fileName).readBytes()))
        assertEquals(listOf(elsewhere), downloadedKeys)
        assertTrue("an offline region holds full tiles only: $hostAsked", hostAsked.none { "3s" in it })
    }

    @Test
    fun `a host that is down costs a region one timeout, not one per tile`() = runBlocking {
        hostDown = true
        val tiles = listOf(DemTileKey(50, 14), DemTileKey(50, 15), DemTileKey(50, 16))

        assertTrue(withHost().downloadRegion("Praha", OfflineRegion.Shape.TileSet, tiles).isSuccess)

        assertEquals(1, hostAsked.size)
        assertEquals(tiles, downloadedKeys)
    }

    @Test
    fun `a tile the host delivers damaged comes from Skadi, and the host is left alone after that`() = runBlocking {
        val tiles = listOf(DemTileKey(50, 14), DemTileKey(50, 15), DemTileKey(50, 16))
        tiles.forEach { host[it] = ByteArray(0) }
        hostDamaged = true

        assertTrue(withHost().downloadRegion("Praha", OfflineRegion.Shape.TileSet, tiles).isSuccess)

        assertEquals(1, hostAsked.count { it.startsWith("GET") })
        assertEquals(tiles, downloadedKeys)
        assertEquals(tiles.map { it.fileName }.toSet(), offlineDir.list()!!.filter { ".hgt" in it || ".part" in it }.toSet())
    }

    @Test
    fun `the download shows as running while the host is asked for the tiles`() = runBlocking {
        val tiles = listOf(DemTileKey(50, 14), DemTileKey(50, 15))

        withHost().downloadRegion("Praha", OfflineRegion.Shape.TileSet, tiles)

        assertEquals(2, statesWhileAsked.size)
        assertTrue("got $statesWhileAsked", statesWhileAsked.all { it is OfflineDownloadState.Downloading })
    }

    @Test
    fun `exactLength adds up what each tile's own server announces`() = runBlocking {
        val onHost = DemTileKey(50, 14)
        val elsewhere = DemTileKey(50, 15)
        host[onHost] = ByteArray(0)
        announcedLengths[elsewhere] = 7_000_000L

        assertEquals(11_000_000L, withHost().exactLength(listOf(onHost, elsewhere)))
        assertEquals(listOf(elsewhere), lengthAsked)
    }

    @Test
    fun `a tile the cache has only coarse is downloaded, never promoted`() = runBlocking {
        val key = DemTileKey(50, 14)
        tileCache.store(key, DemResolution.COARSE) { it.write(ByteArray(1201 * 1201 * 2) { 1 }) }
        host[key] = ByteArray(3601 * 3601 * 2)
        val downloader = withHost()

        assertEquals(emptySet<DemTileKey>(), downloader.cachedTileKeys())
        assertEquals(listOf(key), downloader.estimate(listOf(key)).needNetworkDownload)
        assertTrue(downloader.downloadRegion("Praha", OfflineRegion.Shape.TileSet, listOf(key)).isSuccess)

        assertEquals(3601L * 3601 * 2, File(offlineDir, key.fileName).length())
    }

    @Test
    fun `exactLength of nothing to fetch is zero and asks nobody`() = runBlocking {
        assertEquals(0L, offlineDownloader.exactLength(emptyList()))
        assertTrue(lengthAsked.isEmpty())
    }
}
