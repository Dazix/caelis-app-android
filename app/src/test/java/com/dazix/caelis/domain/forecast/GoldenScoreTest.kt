package com.dazix.caelis.domain.forecast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class GoldenScoreTest {

    private val t = Instant.parse("2026-12-04T15:00:00Z")

    private fun hour(low: Double, mid: Double, high: Double, total: Double? = null, rain: Double = 0.0) =
        WeatherHour(t, cloudTotal = total ?: maxOf(low, mid, high), cloudLow = low, cloudMid = mid, cloudHigh = high,
            precipitationProbability = rain)

    @Test
    fun `broken high cloud over a clear horizon is the best there is`() {
        val s = GoldenScoring.score(hour(0.0, 20.0, 40.0), listOf(hour(0.0, 10.0, 30.0), hour(5.0, 0.0, 20.0)))!!
        assertTrue("got ${s.score}", s.score >= 85)
        assertEquals(ScoreBand.EXCELLENT, s.band)
        assertTrue(GoldenReason.GOOD_CANVAS in s.reasons)
    }

    @Test
    fun `a perfectly clear sky glows but scores weak`() {
        val s = GoldenScoring.score(hour(0.0, 0.0, 0.0), listOf(hour(0.0, 0.0, 0.0)))!!
        assertEquals(35, s.score)
        assertEquals(ScoreBand.WEAK, s.band)
        assertEquals(listOf(GoldenReason.NO_CANVAS), s.reasons)
    }

    @Test
    fun `low cloud towards the Sun closes the window however good the canvas`() {
        val s = GoldenScoring.score(hour(0.0, 30.0, 40.0), listOf(hour(10.0, 0.0, 0.0), hour(90.0, 0.0, 0.0)))!!
        assertTrue("got ${s.score}", s.score <= 10)
        assertTrue(GoldenReason.HORIZON_BLOCKED in s.reasons)
        assertEquals(0.9, s.horizonLow!!, 1e-9)
    }

    @Test
    fun `an overcast canvas and local low cloud score weak with their reasons`() {
        val s = GoldenScoring.score(hour(80.0, 100.0, 100.0), emptyList())!!
        assertTrue(s.score < 10)
        assertTrue(GoldenReason.OVERCAST in s.reasons)
        assertTrue(GoldenReason.LOW_CLOUD_HERE in s.reasons)
        assertNull("no horizon point means the window is unknown, not open", s.horizonLow)
    }

    @Test
    fun `likely rain is a reason and a penalty`() {
        val dry = GoldenScoring.score(hour(0.0, 30.0, 30.0), emptyList())!!
        val wet = GoldenScoring.score(hour(0.0, 30.0, 30.0, rain = 80.0), emptyList())!!
        assertTrue(wet.score < dry.score / 2)
        assertTrue(GoldenReason.RAIN in wet.reasons)
    }

    @Test
    fun `no local hour or no cloud layers means no score, not a zero`() {
        assertNull(GoldenScoring.score(null, emptyList()))
        assertNull(GoldenScoring.score(WeatherHour(t, cloudLow = 0.0), emptyList()))
    }

    @Test
    fun `the canvas curve peaks between 30 and 70 percent and is continuous`() {
        assertEquals(1.0, GoldenScoring.canvasFactor(0.3), 1e-9)
        assertEquals(1.0, GoldenScoring.canvasFactor(0.7), 1e-9)
        assertEquals(0.15, GoldenScoring.canvasFactor(1.0), 1e-9)
        assertEquals(GoldenScoring.canvasFactor(0.2999), GoldenScoring.canvasFactor(0.3), 1e-3)
        assertEquals(GoldenScoring.canvasFactor(0.9999), GoldenScoring.canvasFactor(1.0), 1e-3)
    }

    @Test
    fun `bands follow focai's thresholds`() {
        assertEquals(ScoreBand.WEAK, ScoreBand.of(39))
        assertEquals(ScoreBand.DECENT, ScoreBand.of(40))
        assertEquals(ScoreBand.DECENT, ScoreBand.of(64))
        assertEquals(ScoreBand.EXCELLENT, ScoreBand.of(65))
    }
}
