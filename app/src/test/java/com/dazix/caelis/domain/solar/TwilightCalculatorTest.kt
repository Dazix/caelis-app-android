package com.dazix.caelis.domain.solar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class TwilightCalculatorTest {

    private val prague = GeoLocation(50.0755, 14.4378)
    private val tromso = GeoLocation(69.6496, 18.9560)
    private val pragueZone = ZoneId.of("Europe/Prague")
    private val tromsoZone = ZoneId.of("Europe/Oslo")

    private fun local(i: java.time.Instant?, zone: ZoneId): LocalTime =
        i!!.atZone(zone).toLocalTime()

    private fun assertNear(expected: LocalTime, actual: LocalTime, minutes: Long) {
        val gap = Duration.between(expected, actual).abs()
        // Across midnight Duration.between of LocalTimes is not what we want; none of the cases here cross it.
        assertTrue("expected ~$expected, got $actual", gap <= Duration.ofMinutes(minutes))
    }

    @Test
    fun `a winter night in Prague is astronomically dark from early evening to early morning`() {
        // Worked by hand: declination -23.44, cos H = (sin -18 - sin 50.08 sin -23.44) / (cos 50.08 cos 23.44)
        // gives H = 90.4 deg = 6 h 01.5 min either side of local solar noon (12:00.6 CET with the
        // longitude and an equation of time of +1.6 min): 18:02 and 05:59.
        val w = TwilightCalculator.night(LocalDate.of(2026, 12, 21), prague, pragueZone, TwilightDepth.ASTRONOMICAL)
        assertFalse(w.neverDark)
        assertFalse(w.alwaysDark)
        assertNear(LocalTime.of(18, 2), local(w.start, pragueZone), 3)
        assertNear(LocalTime.of(5, 59), local(w.end, pragueZone), 3)
    }

    @Test
    fun `the start is the exact crossing, to the second`() {
        val w = TwilightCalculator.night(LocalDate.of(2026, 12, 21), prague, pragueZone, TwilightDepth.ASTRONOMICAL)
        val before = SolarPositionCalculator.computePosition(w.start!!.minusSeconds(2), prague).elevationDegrees
        val after = SolarPositionCalculator.computePosition(w.start!!.plusSeconds(1), prague).elevationDegrees
        assertTrue(before >= -18.0)
        assertTrue(after < -18.0)
    }

    @Test
    fun `a midsummer night in Prague never gets astronomically dark but does get nautically dark`() {
        // The Sun bottoms out near -16.5 deg at 50 N on the solstice.
        val date = LocalDate.of(2026, 6, 21)
        val astro = TwilightCalculator.night(date, prague, pragueZone, TwilightDepth.ASTRONOMICAL)
        assertTrue(astro.neverDark)
        assertNull(astro.start)
        assertEquals(Duration.ZERO, astro.duration)
        val nautical = TwilightCalculator.night(date, prague, pragueZone, TwilightDepth.NAUTICAL)
        assertFalse(nautical.neverDark)
        assertTrue(nautical.duration > Duration.ofHours(2))
    }

    @Test
    fun `polar night in Tromso keeps the Sun below the horizon for the whole span`() {
        val date = LocalDate.of(2026, 12, 21)
        val from = date.atTime(LocalTime.NOON).atZone(tromsoZone).toInstant()
        val to = from.plus(Duration.ofDays(1))
        val w = TwilightCalculator.window(from, to, tromso, SolarPositionCalculator.SUNSET_HORIZON_ELEVATION_DEGREES)
        assertTrue(w.alwaysDark)
        assertEquals(Duration.ofDays(1), w.duration)
        // ...but the noon twilight is brighter than civil darkness, so the civil night does end.
        val civil = TwilightCalculator.night(date, tromso, tromsoZone, TwilightDepth.CIVIL)
        assertFalse(civil.alwaysDark)
    }

    @Test
    fun `midnight sun in Tromso never gets civilly dark`() {
        val w = TwilightCalculator.night(LocalDate.of(2026, 6, 21), tromso, tromsoZone, TwilightDepth.CIVIL)
        assertTrue(w.neverDark)
        assertFalse(w.contains(LocalDate.of(2026, 6, 22).atStartOfDay(tromsoZone).toInstant()))
    }
}
