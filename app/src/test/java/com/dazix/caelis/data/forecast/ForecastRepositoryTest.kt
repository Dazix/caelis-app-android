package com.dazix.caelis.data.forecast

import com.dazix.caelis.domain.forecast.ForecastPoints
import com.dazix.caelis.domain.forecast.ForecastRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Duration
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForecastRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val twoPoints: ByteArray =
        javaClass.classLoader!!.getResourceAsStream("forecast/open_meteo_two_points.json")!!.readBytes()
    private val kp: ByteArray =
        javaClass.classLoader!!.getResourceAsStream("forecast/noaa_kp_forecast.json")!!.readBytes()

    /** Two points, the shape of the fixture: the observer and one towards sunset. */
    private val points = ForecastPoints(
        observer = ForecastRequest.round(50.1, 14.4),
        towardSunrise = emptyList(),
        towardSunset = listOf(ForecastRequest.round(50.2, 14.0)),
    )

    private class FakeClient(
        var weather: suspend () -> ByteArray,
        var kp: suspend () -> ByteArray,
    ) : ForecastClient(consent = { true }) {
        var weatherCalls = 0
        var kpCalls = 0
        override suspend fun fetchWeather(points: ForecastPoints): ByteArray { weatherCalls++; return weather() }
        override suspend fun fetchKp(): ByteArray { kpCalls++; return kp() }
    }

    private var now = Instant.parse("2026-12-04T12:00:00Z")

    private fun repo(client: FakeClient, consent: Boolean? = true, internet: Boolean = true) = ForecastRepository(
        directory = folder.root,
        client = client,
        consent = { consent },
        hasInternetPermission = { internet },
        clock = { now },
    )

    @Test
    fun `never asked, said no, or no permission means no call at all`() = runTest {
        val client = FakeClient({ twoPoints }, { kp })
        assertEquals(ForecastState.NeedsConsent, repo(client, consent = null).load(points))
        assertEquals(ForecastState.Declined, repo(client, consent = false).load(points))
        assertEquals(ForecastState.NoInternetPermission, repo(client, internet = false).load(points))
        assertEquals(0, client.weatherCalls + client.kpCalls)
    }

    @Test
    fun `an unreadable consent is a no`() = runTest {
        val client = FakeClient({ twoPoints }, { kp })
        val r = ForecastRepository(folder.root, client, consent = { throw IOException("store") }, hasInternetPermission = { true }, clock = { now })
        assertEquals(ForecastState.Declined, r.load(points))
        assertEquals(0, client.weatherCalls)
    }

    @Test
    fun `a fresh download is ready and cached, and a second load within the TTL does not call again`() = runTest {
        val client = FakeClient({ twoPoints }, { kp })
        val r = repo(client)
        val first = r.load(points) as ForecastState.Ready
        assertFalse(first.stale)
        assertEquals(1, first.data.towardSunset.size)
        assertTrue(first.data.kp.isNotEmpty())
        now = now.plus(Duration.ofMinutes(20))
        val second = repo(client).load(points) as ForecastState.Ready
        assertFalse(second.stale)
        assertEquals(1, client.weatherCalls)
        assertEquals(1, client.kpCalls)
        assertTrue(folder.root.listFiles()!!.none { it.name.contains("50.1") })
    }

    @Test
    fun `the series after the horizon points are the ring around the place, from the cache too`() = runTest {
        val ringPoints = ForecastPoints(
            observer = ForecastRequest.round(50.1, 14.4),
            towardSunrise = emptyList(),
            towardSunset = emptyList(),
            surroundings = listOf(ForecastRequest.round(50.2, 14.0)),
        )
        val client = FakeClient({ twoPoints }, { kp })
        val fresh = repo(client).load(ringPoints) as ForecastState.Ready
        assertTrue(fresh.data.towardSunset.isEmpty())
        assertEquals(1, fresh.data.surroundings.size)
        now = now.plus(Duration.ofMinutes(20))
        val cached = repo(client).load(ringPoints) as ForecastState.Ready
        assertEquals(1, client.weatherCalls)
        assertEquals(1, cached.data.surroundings.size)
    }

    @Test
    fun `offline after the TTL shows the cached forecast as stale with the reason`() = runTest {
        val client = FakeClient({ twoPoints }, { kp })
        repo(client).load(points)
        now = now.plus(Duration.ofHours(2))
        client.weather = { throw IOException("offline") }
        client.kp = { throw IOException("offline") }
        val state = repo(client).load(points) as ForecastState.Ready
        assertTrue(state.stale)
        assertEquals(ForecastState.Failure.OFFLINE, state.error)
        assertTrue("kp kept from cache", state.data.kp.isNotEmpty())
    }

    @Test
    fun `a failed Kp download leaves the weather standing`() = runTest {
        val client = FakeClient({ twoPoints }, { throw ForecastClient.ServerException(503) })
        val state = repo(client).load(points) as ForecastState.Ready
        assertFalse(state.stale)
        assertTrue(state.data.kp.isEmpty())
        assertEquals(null, state.data.kpFetchedAt)
    }

    @Test
    fun `nothing cached and the server failing is a failure, and a wrong point count is malformed`() = runTest {
        val failing = FakeClient({ throw ForecastClient.ServerException(500) }, { kp })
        assertEquals(ForecastState.Failed(ForecastState.Failure.SERVER), repo(failing).load(points))
        val single = FakeClient({ """{"latitude":1,"longitude":1,"hourly":{"time":[]}}""".toByteArray() }, { kp })
        assertEquals(ForecastState.Failed(ForecastState.Failure.MALFORMED), repo(single).load(points))
    }

    @Test
    fun `force refreshes even within the TTL`() = runTest {
        val client = FakeClient({ twoPoints }, { kp })
        val r = repo(client)
        r.load(points)
        r.load(points, force = true)
        assertEquals(2, client.weatherCalls)
    }

    @Test
    fun `a forced refresh shows the cache as refreshing, not as failed, until the download ends`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val client = FakeClient({ twoPoints }, { kp })
        val r = repo(client)
        r.load(points)
        client.weather = {
            started.complete(Unit)
            gate.await()
            twoPoints
        }
        val load = async { r.load(points, force = true) }
        started.await()
        val during = r.state.value as ForecastState.Ready
        assertTrue(during.refreshing)
        assertFalse("a fresh cache is not stale because a refresh was asked for", during.stale)
        assertEquals(null, during.error)
        gate.complete(Unit)
        val after = load.await() as ForecastState.Ready
        assertFalse(after.refreshing)
        assertFalse(after.stale)
        assertEquals(after, r.state.value)
    }

    @Test
    fun `a failed forced refresh ends stale with the reason only once it has failed`() = runTest {
        val client = FakeClient({ twoPoints }, { kp })
        val r = repo(client)
        r.load(points)
        now = now.plus(Duration.ofHours(2))
        client.weather = { throw IOException("offline") }
        val after = r.load(points, force = true) as ForecastState.Ready
        assertFalse(after.refreshing)
        assertTrue(after.stale)
        assertEquals(ForecastState.Failure.OFFLINE, after.error)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `refresh with restart cancels an in-flight download when consent is withdrawn`() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var consent: Boolean? = true
        val client = FakeClient(
            weather = {
                started.complete(Unit)
                gate.await()
                twoPoints
            },
            kp = { kp },
        )
        val r = ForecastRepository(
            directory = folder.root,
            client = client,
            consent = { consent },
            hasInternetPermission = { true },
            clock = { now },
            scope = this,
        )

        r.refresh(points)
        started.await()

        consent = false
        r.refresh(points, force = false, restart = true)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(ForecastState.Declined, r.state.value)
        assertTrue("cancelled download must not write cache", folder.root.listFiles().isNullOrEmpty())
    }
}
