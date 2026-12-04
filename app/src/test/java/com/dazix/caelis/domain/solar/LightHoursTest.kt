package com.dazix.caelis.domain.solar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class LightHoursTest {

    @Test
    fun `each band owns its lower edge and not its upper one`() {
        assertEquals(LightHour.NONE, LightHours.of(6.0))
        assertEquals(LightHour.GOLDEN, LightHours.of(5.99))
        assertEquals(LightHour.GOLDEN, LightHours.of(0.0))
        assertEquals(LightHour.GOLDEN, LightHours.of(-4.0))
        assertEquals(LightHour.BLUE, LightHours.of(-4.01))
        assertEquals(LightHour.BLUE, LightHours.of(-6.0))
        assertEquals(LightHour.NONE, LightHours.of(-6.01))
        assertEquals(LightHour.NONE, LightHours.of(40.0))
        assertEquals(LightHour.NONE, LightHours.of(-30.0))
    }

    @Test
    fun `a segment is judged at its middle`() {
        assertEquals(LightHour.GOLDEN, LightHours.forSegment(5.5, 6.3))
        assertEquals(LightHour.NONE, LightHours.forSegment(5.8, 6.4))
        assertEquals(LightHour.BLUE, LightHours.forSegment(-3.9, -4.3))
    }

    /**
     * A flat "projection": azimuth is x, elevation (upwards) is -y, 10 px per degree; behind = az > 300.
     * It writes the depth into out[2] as SkyProjector does: a two-slot buffer crashed on the device.
     */
    private val flat: (Double, Double, FloatArray) -> Boolean = { az, el, out ->
        out[0] = (az * 10).toFloat()
        out[1] = (-el * 10).toFloat()
        out[2] = 1f
        az <= 300.0
    }

    @Test
    fun `the hit test projects through the real SkyProjector`() {
        val trajectory = prague(LocalDate.of(2026, 3, 20))
        val projector = com.dazix.caelis.domain.arframe.SkyProjector()
        // Must not throw: SkyProjector writes x, y and depth.
        LightHours.hit(trajectory.pathPoints, trajectory.dayTimes.solarNoonUtc, 0f, 0f, 24f) { az, el, out ->
            projector.projectAltAz(az, el, out)
        }
    }

    private fun prague(date: LocalDate) = SolarTrajectoryPlanner.planTrajectory(
        date, GeoLocation(50.0755, 14.4378), zoneId = ZoneId.of("Europe/Prague"),
    )

    @Test
    fun `a tap on the evening golden stretch finds it, a tap beside it nothing`() {
        val trajectory = prague(LocalDate.of(2026, 3, 20))
        val evening = trajectory.pathPoints.first {
            it.instant > trajectory.dayTimes.solarNoonUtc && LightHours.of(it.coordinates.apparentElevationDegrees) == LightHour.GOLDEN
        }.coordinates
        val x = (evening.azimuthDegrees * 10).toFloat()
        val y = (-evening.apparentElevationDegrees * 10).toFloat()
        val noon = trajectory.dayTimes.solarNoonUtc

        assertEquals(LightHourHit(LightHour.GOLDEN, morning = false), LightHours.hit(trajectory.pathPoints, noon, x + 3f, y, 24f, flat))
        assertEquals(null, LightHours.hit(trajectory.pathPoints, noon, x, y - 200f, 24f, flat))
    }

    @Test
    fun `a tap on the morning blue stretch finds the morning`() {
        val trajectory = prague(LocalDate.of(2026, 3, 20))
        val morning = trajectory.pathPoints.first {
            it.instant < trajectory.dayTimes.solarNoonUtc && LightHours.of(it.coordinates.apparentElevationDegrees) == LightHour.BLUE
        }.coordinates
        val hit = LightHours.hit(
            trajectory.pathPoints, trajectory.dayTimes.solarNoonUtc,
            (morning.azimuthDegrees * 10).toFloat(), (-morning.apparentElevationDegrees * 10).toFloat(), 24f, flat,
        )
        assertEquals(LightHourHit(LightHour.BLUE, morning = true), hit)
        assertEquals(trajectory.blueHour.morning, hit?.window(trajectory.blueHour))
    }

    @Test
    fun `a stretch behind the camera is not hit`() {
        val trajectory = prague(LocalDate.of(2026, 3, 20))
        val behind: (Double, Double, FloatArray) -> Boolean = { _, _, out -> out[0] = 0f; out[1] = 0f; out[2] = -1f; false }
        assertEquals(null, LightHours.hit(trajectory.pathPoints, trajectory.dayTimes.solarNoonUtc, 0f, 0f, 24f, behind))
    }

    @Test
    fun `an all-day band's evening tap shows the one window there is`() {
        val times = LightHourTimes(morning = "09:40–14:20", evening = null)
        assertEquals("09:40–14:20", LightHourHit(LightHour.GOLDEN, morning = false).window(times))
    }

    @Test
    fun `windows are formatted in the observer's zone`() {
        val zone = ZoneId.of("Europe/Prague")
        fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 3, 20, h, m, 0, 0, zone).toInstant()
        val times = SolarTrajectoryPlanner.lightHourTimes(at(5, 12), at(5, 58), at(17, 30), at(18, 16), zone)
        assertEquals("05:12–05:58", times.morning)
        assertEquals("17:30–18:16", times.evening)
    }

    @Test
    fun `a window missing an end is null`() {
        val zone = ZoneId.of("Europe/Oslo")
        fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 6, 21, h, m, 0, 0, zone).toInstant()
        // Polar day: the sun starts the day inside the band and only leaves it upwards.
        val times = SolarTrajectoryPlanner.lightHourTimes(null, at(1, 30), at(22, 40), null, zone)
        assertEquals(null, times.morning)
        assertEquals(null, times.evening)
    }

    @Test
    fun `a band never left through its top is one window for the whole day`() {
        val zone = ZoneId.of("Europe/Oslo")
        fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 12, 21, h, m, 0, 0, zone).toInstant()
        val times = SolarTrajectoryPlanner.lightHourTimes(at(9, 40), null, null, at(14, 20), zone)
        assertEquals("09:40–14:20", times.morning)
        assertEquals(null, times.evening)
    }

    @Test
    fun `Tromso's polar night plans one all-day golden window`() {
        val tromso = GeoLocation(69.6492, 18.9553)
        val trajectory = SolarTrajectoryPlanner.planTrajectory(
            LocalDate.of(2026, 12, 21), tromso, zoneId = ZoneId.of("Europe/Oslo"),
        )
        val golden = trajectory.goldenHour
        assertEquals("one window: $golden", null, golden.evening)
        val morning = golden.morning ?: error("no all-day golden window")
        assertTrue(morning, morning.matches(Regex("""\d\d:\d\d–\d\d:\d\d""")))
        // The blue hour is still crossed twice: below -4° before and after the golden band.
        assertTrue("${trajectory.blueHour}", trajectory.blueHour.morning != null && trajectory.blueHour.evening != null)
    }
}
