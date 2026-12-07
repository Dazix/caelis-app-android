package com.dazix.caelis.domain.forecast

import com.dazix.caelis.domain.solar.DarkWindow
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.domain.solar.TwilightCalculator
import com.dazix.caelis.domain.solar.TwilightDepth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class AuroraAndNightSkyTest {

    private val prague = GeoLocation(50.0755, 14.4378)
    private val zone = ZoneId.of("Europe/Prague")

    @Test
    fun `geomagnetic latitudes match the dipole model`() {
        // The dipole pole leans towards Canada: Prague is ~50 deg geomagnetic, Tromso ~67, Fairbanks ~65,
        // and Hobart in the south ~-50 (published dipole coordinates, IGRF 2025).
        assertEquals(49.8, AuroraForecaster.geomagneticLatitude(50.08, 14.44), 1.0)
        assertEquals(67.0, AuroraForecaster.geomagneticLatitude(69.65, 18.96), 1.0)
        assertEquals(65.0, AuroraForecaster.geomagneticLatitude(64.84, -147.72), 1.5)
        assertEquals(-50.0, AuroraForecaster.geomagneticLatitude(-42.9, 147.3), 1.5)
    }

    @Test
    fun `Prague needs a strong storm, Tromso almost nothing`() {
        val m = AuroraForecaster.geomagneticLatitude(50.08, 14.44)
        assertEquals(AuroraVisibility.UNLIKELY, AuroraForecaster.visibility(m, 4.0))
        assertEquals(AuroraVisibility.LOW_ON_HORIZON, AuroraForecaster.visibility(m, 7.0))
        assertEquals(AuroraVisibility.OVERHEAD, AuroraForecaster.visibility(m, 9.0))
        val t = AuroraForecaster.geomagneticLatitude(69.65, 18.96)
        assertEquals(AuroraVisibility.OVERHEAD, AuroraForecaster.visibility(t, 0.33))
    }

    @Test
    fun `slots are judged for darkness and cloud, and the best of a night is picked by Kp`() {
        val date = LocalDate.of(2026, 12, 4)
        val night = TwilightCalculator.night(date, prague, zone, TwilightDepth.NAUTICAL)
        val noon = Instant.parse("2026-12-04T12:00:00Z")
        val evening = Instant.parse("2026-12-04T21:00:00Z")
        val late = Instant.parse("2026-12-05T00:00:00Z")
        val kp = listOf(KpSlot(noon, 8.0, KpKind.PREDICTED), KpSlot(evening, 7.0, KpKind.PREDICTED), KpSlot(late, 5.0, KpKind.PREDICTED))
        val series = WeatherSeries(50.1, 14.4, 250.0, (0 until 3).map { WeatherHour(evening.plusSeconds(it * 3600L), cloudTotal = 20.0) })
        val out = AuroraForecaster.outlook(prague.latitude, prague.longitude, kp, listOf(night), series)
        assertTrue(out.northern)
        assertFalse("noon is not dark", out.slots[0].dark)
        assertTrue(out.slots[1].dark)
        assertEquals(0.2, out.slots[1].meanCloud!!, 1e-9)
        assertTrue(out.slots[1].worthGoingOut)
        assertEquals(7.0, out.bestIn(night)!!.slot.kp, 1e-9)
        assertTrue(out.kpForHorizon in 5.0..7.0)
        assertTrue(out.kpForOverhead in 8.0..9.5)
    }

    @Test
    fun `a never-dark night has no best aurora slot`() {
        val out = AuroraForecaster.outlook(50.0, 14.0, listOf(KpSlot(Instant.EPOCH, 9.0, KpKind.PREDICTED)), emptyList(), null)
        assertNull(out.bestIn(DarkWindow(null, null, neverDark = true)))
    }

    private fun nightSeries(cloud: Double): WeatherSeries {
        val start = Instant.parse("2026-12-04T12:00:00Z")
        return WeatherSeries(50.1, 14.4, 250.0, (0 until 30).map { WeatherHour(start.plusSeconds(it * 3600L), cloudTotal = cloud) })
    }

    @Test
    fun `a clear moonless night scores high, clouds take it down`() {
        // 2026-12-09 is near new Moon, 2026-11-24 near full.
        val date = LocalDate.of(2026, 12, 9)
        val astro = TwilightCalculator.night(date, prague, zone, TwilightDepth.ASTRONOMICAL)
        val naut = TwilightCalculator.night(date, prague, zone, TwilightDepth.NAUTICAL)
        val clearStart = astro.start!!.minusSeconds(astro.start!!.epochSecond % 3600)
        val clear = WeatherSeries(50.1, 14.4, 250.0, (0 until 16).map { WeatherHour(clearStart.plusSeconds(it * 3600L), cloudTotal = 0.0) })
        val s = NightSkyScoring.score(clear, prague, astro, naut)!!
        assertEquals(TwilightDepth.ASTRONOMICAL, s.depth)
        assertTrue("got ${s.score}, moon ${s.moonIllumination}", s.score >= 80)
        val cloudy = WeatherSeries(50.1, 14.4, 250.0, clear.hours.map { it.copy(cloudTotal = 90.0) })
        assertTrue(NightSkyScoring.score(cloudy, prague, astro, naut)!!.score <= 10)
    }

    @Test
    fun `a bright Moon up all night washes the score out`() {
        val date = LocalDate.of(2026, 11, 24)
        val astro = TwilightCalculator.night(date, prague, zone, TwilightDepth.ASTRONOMICAL)
        val naut = TwilightCalculator.night(date, prague, zone, TwilightDepth.NAUTICAL)
        val clearStart = astro.start!!.minusSeconds(astro.start!!.epochSecond % 3600)
        val clear = WeatherSeries(50.1, 14.4, 250.0, (0 until 16).map { WeatherHour(clearStart.plusSeconds(it * 3600L), cloudTotal = 0.0) })
        val s = NightSkyScoring.score(clear, prague, astro, naut)!!
        assertTrue("moon ${s.moonIllumination}", s.moonIllumination > 0.9)
        assertTrue("got ${s.score}", s.score < 40)
    }

    @Test
    fun `a white night falls back to nautical darkness, capped, and no darkness at all is no score`() {
        val date = LocalDate.of(2026, 6, 21)
        val astro = TwilightCalculator.night(date, prague, zone, TwilightDepth.ASTRONOMICAL)
        val naut = TwilightCalculator.night(date, prague, zone, TwilightDepth.NAUTICAL)
        val start = naut.start!!.minusSeconds(naut.start!!.epochSecond % 3600)
        val clear = WeatherSeries(50.1, 14.4, 250.0, (0 until 8).map { WeatherHour(start.plusSeconds(it * 3600L), cloudTotal = 0.0) })
        val s = NightSkyScoring.score(clear, prague, astro, naut)!!
        assertEquals(TwilightDepth.NAUTICAL, s.depth)
        assertTrue(s.score <= 60)
        val never = DarkWindow(null, null, neverDark = true)
        assertNull(NightSkyScoring.score(nightSeries(0.0), prague, never, never))
    }
}
