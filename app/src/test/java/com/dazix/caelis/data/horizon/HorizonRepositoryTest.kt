package com.dazix.caelis.data.horizon

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dazix.caelis.data.DebugPreferences
import com.dazix.caelis.data.HorizonSettings
import com.dazix.caelis.data.SettingsStore
import com.dazix.caelis.domain.horizon.DemResolution
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.solar.GeoLocation
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A whole run, from a position to a profile, with both tile servers played by [Servers]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizonRepositoryTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val store = SettingsStore(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val servers = Servers()
    private val repository = HorizonRepository(context, store, scope, servers)

    /** What the repository runs for as long as it lives (its notifications), so not part of a run. */
    private val standing = scope.coroutineContext.job.children.toSet()

    /** 7 km from the eastern neighbour and 17 km from the southern ones: two full tiles, two coarse. */
    private val place = GeoLocation(50.15, 14.9)
    private val settings = HorizonSettings(
        enabled = true,
        networkConsent = true,
        autoRange = false,
        maxRangeKm = 40,
    )

    /** Flat land at sea level; what is asked, and in what order, is what the tests are about. */
    private class Servers : DemTileDownloader({ true }) {
        val asked: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
        @Volatile var headFails = false
        @Volatile var noSignal = false
        @Volatile var getFails: (DemTileKey) -> Boolean = { false }
        @Volatile var gate: CountDownLatch? = null
        val started = CountDownLatch(1)

        fun count(prefix: String) = asked.count { it.startsWith(prefix) }

        override suspend fun compactLength(key: DemTileKey, resolution: DemResolution): Long? {
            asked += "host HEAD ${resolution.path} $key"
            if (noSignal) throw java.net.UnknownHostException("no signal")
            if (headFails) throw IOException("down")
            return 1_000_000L
        }

        override suspend fun downloadCompact(key: DemTileKey, resolution: DemResolution, out: OutputStream, onProgress: ((Long, Long) -> Unit)?) {
            asked += "host GET ${resolution.path} $key"
            if (noSignal) throw java.net.UnknownHostException("no signal")
            started.countDown()
            gate?.await(20, TimeUnit.SECONDS)
            out.write(ByteArray(1000))
            if (getFails(key)) throw IOException("damaged")
            out.write(ByteArray(COARSE_BYTES - 1000))
            onProgress?.invoke(1_000_000L, 1_000_000L)
        }

        override suspend fun contentLength(key: DemTileKey): Long {
            asked += "skadi HEAD $key"
            if (noSignal) throw java.net.UnknownHostException("no signal")
            return 7_000_000L
        }

        override suspend fun download(key: DemTileKey, out: OutputStream, onProgress: ((Long, Long) -> Unit)?) {
            asked += "skadi GET $key"
            if (noSignal) throw java.net.UnknownHostException("no signal")
            out.write(ByteArray(COARSE_BYTES))
            onProgress?.invoke(7_000_000L, 7_000_000L)
        }

        override suspend fun downloadLandmarks(key: DemTileKey, out: OutputStream) = false
    }

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.INTERNET)
        wipe()
    }

    @After
    fun tearDown() {
        scope.cancel()
        wipe()
        runBlocking { store.saveDebugPreferences(DebugPreferences()) }
    }

    private fun wipe() {
        listOf("dem", DemTileCache.COARSE_DIR_NAME).forEach { File(context.cacheDir, it).deleteRecursively() }
        profiles.deleteRecursively()
    }

    private val profiles get() = File(context.filesDir, "horizons")

    private fun storedProfiles() = profiles.list().orEmpty().toList()

    private fun switchOn() = runBlocking { store.saveDebugPreferences(DebugPreferences(compactDemTiles = true)) }

    private fun run(at: GeoLocation = place, with: HorizonSettings = settings): HorizonState = runBlocking {
        repository.ensureProfile(at, with)
        settled()
    }

    private suspend fun settled(): HorizonState = withTimeout(30_000) {
        repository.state.first {
            it is HorizonState.Ready || it is HorizonState.Failed || it is HorizonState.AwaitingConfirmation || it is HorizonState.NeedsTiles
        }
    }

    @Test
    fun `switched off, a run asks Skadi for sizes and tiles and nobody else`() {
        assertTrue(run() is HorizonState.Ready)

        assertEquals(0, servers.count("host"))
        assertEquals(4, servers.count("skadi HEAD"))
        assertEquals(4, servers.count("skadi GET"))
        assertFalse(File(context.cacheDir, DemTileCache.COARSE_DIR_NAME).exists())
    }

    @Test
    fun `switched on, the near tiles come in full and the far ones coarse`() {
        switchOn()

        assertTrue(run() is HorizonState.Ready)

        assertEquals(
            setOf("host GET 1s N50E014", "host GET 1s N50E015", "host GET 3s N49E014", "host GET 3s N49E015"),
            servers.asked.filter { "GET" in it }.toSet(),
        )
        assertEquals(setOf("N49E014.hgt", "N49E015.hgt"), File(context.cacheDir, "dem3").list()!!.toSet())
        assertEquals(setOf("N50E014.hgt", "N50E015.hgt"), File(context.cacheDir, "dem").list()!!.toSet())
        val stats = repository.lastRunStats.value!!
        assertEquals(4 to 0, stats.fromHost to stats.fromSkadi)
        assertEquals(4_000_000L, stats.downloadedBytes)
    }

    @Test
    fun `a host that does not answer is asked once and Skadi serves the run`() {
        switchOn()
        servers.headFails = true

        assertTrue(run() is HorizonState.Ready)

        assertEquals(1, servers.count("host"))
        assertEquals(4, servers.count("skadi GET"))
    }

    @Test
    fun `both stages of an automatic radius wait for a dead host once`() {
        switchOn()
        servers.headFails = true

        // 200 m from the corner of four tiles, so any radius needs the neighbours after the first tile.
        assertTrue(run(at = GeoLocation(50.002, 14.002), with = settings.copy(autoRange = true)) is HorizonState.Ready)

        assertTrue("one tile only: the second stage never ran", servers.count("skadi GET") > 1)
        assertEquals(1, servers.count("host"))
    }

    @Test
    fun `a tile the host cannot deliver comes from Skadi in the same run`() {
        switchOn()
        servers.getFails = { it == DemTileKey(50, 15) }

        assertTrue(run() is HorizonState.Ready)

        assertEquals("tried once", 1, servers.count("host GET 1s N50E015"))
        assertEquals(1, servers.count("skadi GET N50E015"))
        assertEquals("nothing half-written is left", emptyList<String>(), File(context.cacheDir, "dem").list()!!.filter { it.endsWith(".part") })
    }

    @Test
    fun `falling back asks again when the larger files pass the limit`() {
        switchOn()
        servers.getFails = { true }

        // 4 MB from the host is under the limit, 28 MB from Skadi is not.
        val state = run(with = settings.copy(confirmAboveMb = 10))

        assertEquals(HorizonState.AwaitingConfirmation(tiles = 4, knownBytes = 28_000_000L), state)
        assertEquals(0, servers.count("skadi GET"))
    }

    @Test
    fun `a host that dies while the run waits for a tap costs one tap, not one per tile`() {
        switchOn()
        assertTrue(run(with = settings.copy(autoDownload = false)) is HorizonState.AwaitingConfirmation)

        servers.headFails = true
        servers.getFails = { true }
        val state = runBlocking {
            repository.confirmDownload()
            withTimeout(30_000) { repository.state.first { it is HorizonState.Ready || it is HorizonState.Failed } }
        }

        assertTrue("got $state", state is HorizonState.Ready)
        assertEquals(1, servers.count("host GET"))
    }

    @Test
    fun `switching the source during a download leaves no profile of the old one`() = runBlocking {
        switchOn()
        servers.gate = CountDownLatch(1)
        profiles.mkdirs()
        File(profiles, "old.bin").writeBytes(ByteArray(3))
        repository.ensureProfile(place, settings)
        assertTrue(servers.started.await(20, TimeUnit.SECONDS))

        store.saveDebugPreferences(DebugPreferences())
        val switching = async(Dispatchers.Default) { repository.onDemSourceChanged() }
        withTimeout(10_000) { while (storedProfiles().isNotEmpty()) delay(10) }
        assertTrue("the old run is still in its download", switching.isActive)
        servers.gate!!.countDown()
        withTimeout(20_000) { switching.await() }

        assertNull(repository.profile.value)
        assertEquals(HorizonState.Idle, repository.state.value)
        assertEquals(emptyList<String>(), storedProfiles())
        assertEquals("the run stopped at the tile it was on", 1, servers.count("host GET"))
    }

    // ---- No signal, and a neighbour only in every third post ----

    /** 14 km from the eastern neighbour, so that one comes coarse; [place] then needs it in full. */
    private val fartherWest = GeoLocation(50.15, 14.8)

    private fun goOffline() {
        switchOn()
        assertTrue(move(fartherWest) is HorizonState.Ready)
        assertTrue(File(context.cacheDir, "dem3/N50E015.hgt").isFile)
        assertEquals(1, storedProfiles().size)
        servers.noSignal = true
        servers.asked.clear()
    }

    /**
     * The state [at] ends in, read once the run is over: the previous state still shows when it starts,
     * a failed download is reported before the coarse tiles are tried, and names are added after Ready.
     */
    private fun move(at: GeoLocation): HorizonState = runBlocking {
        repository.ensureProfile(at, settings)
        idle()
        repository.state.value
    }

    private suspend fun idle() = withTimeout(10_000) {
        while (scope.coroutineContext.job.children.any { it !in standing && it.isActive }) delay(10)
    }

    @Test
    fun `without a signal a coarse neighbour is better than no horizon, but is not kept`() {
        goOffline()

        val state = move(place)

        assertEquals(place, (state as HorizonState.Ready).profile.observer)
        assertTrue("it was tried first", servers.asked.isNotEmpty())
        assertEquals("stored, it would never be computed again from the full tile", 1, storedProfiles().size)
    }

    @Test
    fun `the horizon drawn from a coarse neighbour is replaced once there is a signal`() = runBlocking {
        goOffline()
        assertTrue(move(place) is HorizonState.Ready)
        servers.noSignal = false
        servers.asked.clear()

        // The position is reported every second; the network is not to be asked every second.
        move(place)
        assertEquals(emptyList<String>(), servers.asked.toList())

        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(1))
        assertTrue(move(place) is HorizonState.Ready)

        assertEquals("the proper one is kept", 2, storedProfiles().size)
        assertEquals(1, servers.count("host GET 1s N50E015"))
        assertFalse(File(context.cacheDir, "dem3/N50E015.hgt").exists())
    }

    @Test
    fun `the ground under the observer is never taken coarse`() {
        goOffline()

        // Inside the neighbour now. Measured, a coarse own tile puts the skyline whole degrees off.
        val state = move(GeoLocation(50.15, 15.1))

        assertEquals(HorizonState.Failed.Reason.NETWORK, (state as HorizonState.Failed).reason)
    }

    @Test
    fun `switched off, coarse tiles left in the cache are not used`() {
        goOffline()
        runBlocking { store.saveDebugPreferences(DebugPreferences()) }

        assertTrue(move(place) is HorizonState.Failed)
    }

    private companion object {
        const val COARSE_BYTES = 1201 * 1201 * 2
    }
}
