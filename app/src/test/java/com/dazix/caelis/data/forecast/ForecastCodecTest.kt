package com.dazix.caelis.data.forecast

import com.dazix.caelis.domain.forecast.ForecastRequest
import com.dazix.caelis.domain.forecast.KpKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/**
 * Robolectric for a real `org.json`: in a plain JVM test the `android.jar` stubs return defaults
 * (`isReturnDefaultValues`) and would "parse" every response into zeros.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForecastCodecTest {

    private fun resource(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("forecast/$name")!!.readBytes()

    @Test
    fun `a two-point Open-Meteo response reads as two series in request order`() {
        val series = ForecastCodec.parseWeather(resource("open_meteo_two_points.json"))
        assertEquals(2, series.size)
        val first = series[0]
        assertEquals(50.1, first.latitude, 0.05)
        assertEquals(221.0, first.elevationMeters!!, 1e-9)
        assertEquals(48, first.hours.size)
        val h = first.hours[0]
        assertEquals(Instant.ofEpochSecond(1796342400), h.time)
        assertEquals(100.0, h.cloudTotal!!, 1e-9)
        assertEquals(23540.0, h.visibilityMeters!!, 1e-9)
        // Every requested level is there; the fixture predates the finer profile and carries only
        // 925/850/700, so the others must read as unknown, never as 0.
        assertEquals(ForecastRequest.PRESSURE_LEVELS, h.levels.map { it.hPa })
        val l925 = h.levels.single { it.hPa == 925 }
        assertTrue("geopotential height of 925 hPa is a few hundred metres", l925.heightMeters!! in 300.0..1200.0)
        h.levels.filter { it.hPa !in setOf(925, 850, 700) }.forEach {
            assertNull(it.temperatureC)
            assertNull(it.relativeHumidity)
            assertNull(it.heightMeters)
        }
        assertTrue(series[1].longitude < 14.2)
    }

    @Test
    fun `a single point response is an object, not an array, and still reads`() {
        val json = """{"latitude":50.1,"longitude":14.4,"elevation":200,"hourly":{"time":[1796342400],"cloud_cover":[null],"cloud_cover_low":[12]}}"""
        val s = ForecastCodec.parseWeather(json.toByteArray()).single()
        val h = s.hours.single()
        assertNull("null is unknown, not 0", h.cloudTotal)
        assertEquals(12.0, h.cloudLow!!, 1e-9)
        assertNull("a variable the response does not carry is unknown", h.visibilityMeters)
    }

    @Test(expected = ForecastCodec.MalformedException::class)
    fun `an error response is malformed, not an empty forecast`() {
        ForecastCodec.parseWeather("""{"error":true,"reason":"Latitude must be in range"}""".toByteArray())
    }

    @Test(expected = ForecastCodec.MalformedException::class)
    fun `garbage is malformed`() {
        ForecastCodec.parseWeather("<html>".toByteArray())
    }

    @Test
    fun `the current SWPC Kp shape reads, sorted, with observed and predicted told apart`() {
        val slots = ForecastCodec.parseKp(resource("noaa_kp_forecast.json"))
        assertTrue(slots.size > 40)
        assertEquals(Instant.parse("2026-11-27T00:00:00Z"), slots.first().start)
        assertEquals(2.0, slots.first().kp, 1e-9)
        assertEquals(KpKind.OBSERVED, slots.first().kind)
        assertEquals(KpKind.PREDICTED, slots.last().kind)
        assertEquals(slots.sortedBy { it.start }, slots)
    }

    @Test
    fun `the older array-of-arrays Kp shape reads too`() {
        val json = """[["time_tag","kp","observed","noaa_scale"],["2024-05-10 18:00:00","8.67","observed","G4"],["2024-05-10 21:00:00","9.00","predicted",null]]"""
        val slots = ForecastCodec.parseKp(json.toByteArray())
        assertEquals(2, slots.size)
        assertEquals(Instant.parse("2024-05-10T18:00:00Z"), slots[0].start)
        assertEquals(9.0, slots[1].kp, 1e-9)
        assertEquals(KpKind.PREDICTED, slots[1].kind)
    }

    @Test
    fun `an out-of-range Kp or an unreadable time drops the row, not the response`() {
        val json = """[{"time_tag":"2026-12-04T00:00:00","kp":12,"observed":"predicted"},{"time_tag":"tomorrow","kp":3,"observed":"predicted"},{"time_tag":"2026-12-04T03:00:00","kp":3.33,"observed":"estimated"}]"""
        val slots = ForecastCodec.parseKp(json.toByteArray())
        assertEquals(1, slots.size)
        assertEquals(KpKind.ESTIMATED, slots.single().kind)
    }
}
