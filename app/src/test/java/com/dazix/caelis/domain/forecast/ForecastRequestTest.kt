package com.dazix.caelis.domain.forecast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ForecastRequestTest {

    @Test
    fun `a derived position is rounded to a tenth of a degree`() {
        val p = ForecastRequest.round(50.08346, 14.43781)
        assertEquals(50.1, p.latitude, 1e-9)
        assertEquals(14.4, p.longitude, 1e-9)
        val south = ForecastRequest.round(-33.8688, -151.2093)
        assertEquals(-33.9, south.latitude, 1e-9)
        assertEquals(-151.2, south.longitude, 1e-9)
    }

    @Test
    fun `longitude past the antimeridian wraps instead of producing an invalid coordinate`() {
        val p = ForecastRequest.round(10.0, 181.04)
        assertEquals(-179.0, p.longitude, 1e-9)
    }

    @Test
    fun `the saved place is sent as entered, to four decimals and no finer`() {
        val p = ForecastRequest.place(50.7359512, 15.7398876)
        assertEquals(50.736, p.latitude, 1e-12)
        assertEquals(15.7399, p.longitude, 1e-12)
    }

    @Test
    fun `the phone's own position is sent only to a tenth of a degree, and so is all derived from it`() {
        val p = ForecastRequest.approximate(50.7359512, 15.7398876)
        assertEquals(50.7, p.latitude, 1e-12)
        assertEquals(15.7, p.longitude, 1e-12)
        val url = ForecastRequest.weatherUrl(ForecastRequest.points(p, 120.0, 240.0))
        assertTrue("the real position is not in the URL", "50.736" !in url && "15.7399" !in url)
        assertTrue("the observer goes first, rounded", url.contains("latitude=50.7,") && url.contains("longitude=15.7,"))
    }

    @Test
    fun `the URL carries the place, the derived points rounded coarser, and the variable list`() {
        val observer = ForecastRequest.place(50.7359512, 15.7398876)
        val points = ForecastRequest.points(observer, sunriseAzimuth = 128.7, sunsetAzimuth = 231.2)
        val url = ForecastRequest.weatherUrl(points)
        assertTrue(url, url.startsWith("https://api.open-meteo.com/v1/forecast?latitude=50.736,"))
        assertFalse("nothing finer than four decimals", url.contains("50.73595"))
        val lat = url.substringAfter("latitude=").substringBefore("&").split(",")
        val lon = url.substringAfter("longitude=").substringBefore("&").split(",")
        // Place, two toward sunrise, two toward sunset, the ring of six.
        assertEquals(11, lat.size)
        assertEquals(11, lon.size)
        assertEquals("15.7399", lon[0])
        // The horizon points have one decimal, the ring at most two.
        (lat.subList(1, 5) + lon.subList(1, 5)).forEach { assertTrue(it, Regex("-?\\d+\\.\\d").matches(it)) }
        (lat.subList(5, 11) + lon.subList(5, 11)).forEach { assertTrue(it, Regex("-?\\d+\\.\\d{1,2}").matches(it)) }
        assertTrue(url.contains("timezone=GMT"))
        assertTrue(url.contains("wind_speed_unit=ms"))
    }

    @Test
    fun `the ring around the place lies about seven kilometres out on six bearings`() {
        val observer = ForecastRequest.place(50.0, 14.0)
        val ring = ForecastRequest.points(observer, null, null).surroundings
        assertEquals(6, ring.size)
        val north = ring[0]
        // 7 km north is ~0.063 deg of latitude, rounded to 0.01.
        assertEquals(50.06, north.latitude, 1e-9)
        assertEquals(14.0, north.longitude, 1e-9)
        val south = ring[3]
        assertEquals(49.94, south.latitude, 1e-9)
        ring.forEach {
            assertTrue(abs(it.latitude * 100 - Math.round(it.latitude * 100)) < 1e-6)
            assertTrue(abs(it.longitude * 100 - Math.round(it.longitude * 100)) < 1e-6)
        }
    }

    @Test
    fun `the vertical profile asks for every level from 1000 to 700 hPa`() {
        assertEquals(listOf(1000, 975, 950, 925, 900, 850, 800, 700), ForecastRequest.PRESSURE_LEVELS)
        ForecastRequest.PRESSURE_LEVELS.forEach { p ->
            assertTrue(ForecastRequest.HOURLY_VARIABLES.contains("geopotential_height_${p}hPa"))
            assertTrue(ForecastRequest.HOURLY_VARIABLES.contains("relative_humidity_${p}hPa"))
            assertTrue(ForecastRequest.HOURLY_VARIABLES.contains("temperature_${p}hPa"))
        }
    }

    @Test
    fun `the Kp URL has no query, so it says nothing about the user`() {
        assertFalse(ForecastRequest.NOAA_KP_URL.contains("?"))
        assertTrue(ForecastRequest.NOAA_KP_URL.startsWith("https://"))
    }

    @Test
    fun `horizon points lie along the Sun's bearing at about the stated distances`() {
        val observer = ForecastRequest.round(50.0, 14.0)
        val east = ForecastRequest.points(observer, sunriseAzimuth = 90.0, sunsetAzimuth = null)
        assertTrue(east.towardSunset.isEmpty())
        val (near, far) = east.towardSunrise
        assertEquals(50.0, near.latitude, 0.11)
        // 30 km east at 50 N is ~0.42 deg of longitude, 80 km ~1.12 deg (rounded to 0.1).
        assertEquals(14.4, near.longitude, 0.11)
        assertEquals(15.1, far.longitude, 0.11)
        val west = ForecastRequest.points(observer, null, 270.0).towardSunset.first()
        assertEquals(13.6, west.longitude, 0.11)
    }

    @Test
    fun `a bearing that moves by a degree a day keeps the same points and cache key`() {
        val observer = ForecastRequest.round(50.0, 14.0)
        val a = ForecastRequest.points(observer, 126.1, 233.9)
        val b = ForecastRequest.points(observer, 126.9, 233.2)
        assertEquals(a, b)
        assertEquals(ForecastRequest.cacheKey(a), ForecastRequest.cacheKey(b))
    }

    @Test
    fun `the cache key is a short hash, different per place, with no coordinate in it`() {
        val a = ForecastRequest.points(ForecastRequest.round(50.0, 14.0), 125.0, 235.0)
        val b = ForecastRequest.points(ForecastRequest.round(49.0, 14.0), 125.0, 235.0)
        val key = ForecastRequest.cacheKey(a)
        assertEquals(16, key.length)
        assertTrue(key.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals(key, ForecastRequest.cacheKey(b))
    }

    @Test
    fun `a derived point is rounded too`() {
        val p = ForecastRequest.destination(ForecastRequest.round(50.0, 14.0), 37.0, 30.0)
        assertTrue(abs(p.latitude * 10 - Math.round(p.latitude * 10)) < 1e-6)
        assertTrue(abs(p.longitude * 10 - Math.round(p.longitude * 10)) < 1e-6)
    }
}
