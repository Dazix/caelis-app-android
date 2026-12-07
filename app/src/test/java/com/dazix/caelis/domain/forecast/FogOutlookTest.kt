package com.dazix.caelis.domain.forecast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class FogOutlookTest {

    private val sunrise = Instant.parse("2026-12-05T06:40:00Z")

    /** Hourly series from 12 h before sunrise to 4 h after, every hour built by [make]. */
    private fun series(ground: Double? = 250.0, make: (Instant) -> WeatherHour): WeatherSeries {
        val start = sunrise.minusSeconds(12 * 3600).let { Instant.ofEpochSecond(it.epochSecond / 3600 * 3600) }
        return WeatherSeries(50.1, 14.4, ground, (0..16).map { make(start.plusSeconds(it * 3600L)) })
    }

    private fun levels(t925: Double, rh925: Double, t850: Double, rh850: Double, t700: Double = -8.0, rh700: Double = 40.0) =
        listOf(
            PressureLevel(925, t925, rh925, 750.0),
            PressureLevel(850, t850, rh850, 1450.0),
            PressureLevel(700, t700, rh700, 2950.0),
        )

    @Test
    fun `a calm clear night near saturation gives strong radiation fog`() {
        val s = series { WeatherHour(it, cloudLow = 0.0, cloudMid = 0.0, temperatureC = 1.0, dewPointC = 0.6, windSpeedMs = 1.0) }
        val fog = FogForecaster.outlook(s, sunrise, observerElevationMeters = null).radiation!!
        assertEquals(100, fog.chance)
        assertEquals(ScoreBand.EXCELLENT, fog.band)
        assertEquals(0.4, fog.minSpreadC!!, 1e-9)
    }

    @Test
    fun `wind and a wide spread rule fog out`() {
        val s = series { WeatherHour(it, cloudLow = 0.0, cloudMid = 0.0, temperatureC = 6.0, dewPointC = 0.0, windSpeedMs = 7.0) }
        assertEquals(0, FogForecaster.outlook(s, sunrise, null).radiation!!.chance)
    }

    @Test
    fun `model visibility under a kilometre is fog whatever the other inputs say`() {
        val s = series { WeatherHour(it, cloudLow = 100.0, cloudMid = 100.0, temperatureC = 3.0, dewPointC = 0.0, windSpeedMs = 4.0, visibilityMeters = 400.0) }
        val fog = FogForecaster.outlook(s, sunrise, null).radiation!!
        assertTrue(fog.chance >= 85)
        assertEquals(400.0, fog.minVisibilityMeters!!, 1e-9)
    }

    @Test
    fun `no dawn hours means no radiation verdict`() {
        val s = WeatherSeries(50.1, 14.4, 250.0, emptyList())
        assertNull(FogForecaster.outlook(s, sunrise, null).radiation)
    }

    @Test
    fun `a humid valley under a warm dry layer is a sea of fog for a viewpoint above it`() {
        val s = series {
            WeatherHour(it, cloudLow = 100.0, temperatureC = 0.0, dewPointC = 0.0, relativeHumidity = 100.0,
                visibilityMeters = 300.0, levels = levels(t925 = -1.0, rh925 = 98.0, t850 = 5.0, rh850 = 40.0))
        }
        val out = FogForecaster.outlook(s, sunrise, observerElevationMeters = 1100.0)
        assertNull(out.seaOfFogUnknown)
        val sea = out.seaOfFog!!
        assertTrue(sea.inversion)
        assertEquals(100, sea.chance)
        // Top between the humid 925 level (750 m) and the dry 850 one (1450 m).
        assertEquals(1100.0, sea.layerTopMeters!!, 1e-9)
    }

    @Test
    fun `a viewpoint inside the humid layer sees fog, not a sea of it`() {
        val s = series {
            WeatherHour(it, cloudLow = 100.0, temperatureC = 0.0, relativeHumidity = 100.0,
                levels = levels(t925 = -1.0, rh925 = 98.0, t850 = -3.0, rh850 = 97.0))
        }
        assertEquals(0, FogForecaster.outlook(s, sunrise, 1100.0).seaOfFog!!.chance)
    }

    @Test
    fun `without an inversion the layer is less likely to hold`() {
        val warm = series {
            WeatherHour(it, cloudLow = 100.0, temperatureC = 0.0, relativeHumidity = 100.0,
                levels = levels(t925 = -1.0, rh925 = 98.0, t850 = 5.0, rh850 = 40.0))
        }
        val cold = series {
            WeatherHour(it, cloudLow = 100.0, temperatureC = 6.0, relativeHumidity = 100.0,
                levels = levels(t925 = 2.0, rh925 = 98.0, t850 = -2.0, rh850 = 40.0))
        }
        val a = FogForecaster.outlook(warm, sunrise, 1100.0).seaOfFog!!
        val b = FogForecaster.outlook(cold, sunrise, 1100.0).seaOfFog!!
        assertTrue(!b.inversion && b.chance < a.chance)
    }

    @Test
    fun `sea of fog is not judged without a height, or from the valley floor`() {
        val s = series { WeatherHour(it, levels = levels(-1.0, 98.0, 5.0, 40.0)) }
        assertEquals(SeaOfFogUnknown.NO_ELEVATION, FogForecaster.outlook(s, sunrise, null).seaOfFogUnknown)
        assertEquals(SeaOfFogUnknown.TOO_LOW, FogForecaster.outlook(s, sunrise, 300.0).seaOfFogUnknown)
        val noGround = series(ground = null) { WeatherHour(it) }
        assertEquals(SeaOfFogUnknown.NO_PROFILE, FogForecaster.outlook(noGround, sunrise, 1100.0).seaOfFogUnknown)
        assertNotNull(FogForecaster.outlook(s, sunrise, 1100.0).seaOfFog)
    }

    @Test
    fun `a summit whose own column has nothing below it finds the sea of fog in a valley of the ring`() {
        // The place sent exactly: its own column stands on the summit (ground 1550 m), too high to judge.
        val summit = series(ground = 1550.0) { WeatherHour(it, temperatureC = 4.0, relativeHumidity = 40.0) }
        val dryValley = series(ground = 800.0) {
            WeatherHour(it, temperatureC = 2.0, relativeHumidity = 60.0,
                levels = levels(t925 = 1.0, rh925 = 50.0, t850 = 0.0, rh850 = 40.0))
        }
        val foggyValley = series(ground = 600.0) {
            WeatherHour(it, cloudLow = 100.0, temperatureC = 0.0, relativeHumidity = 100.0, visibilityMeters = 200.0,
                levels = levels(t925 = -1.0, rh925 = 98.0, t850 = 5.0, rh850 = 40.0))
        }
        val alone = FogForecaster.outlook(summit, sunrise, 1600.0)
        assertEquals(SeaOfFogUnknown.TOO_LOW, alone.seaOfFogUnknown)

        val out = FogForecaster.outlook(summit, sunrise, 1600.0, surroundings = listOf(dryValley, foggyValley))
        assertNull(out.seaOfFogUnknown)
        val sea = out.seaOfFog!!
        assertEquals(600.0, sea.groundMeters!!, 1e-9)
        assertTrue(sea.inversion)
        assertTrue(sea.chance >= 65)
    }

    @Test
    fun `without a height nothing in the ring is judged either`() {
        val valley = series(ground = 600.0) { WeatherHour(it, levels = levels(-1.0, 98.0, 5.0, 40.0)) }
        val out = FogForecaster.outlook(series(ground = 1550.0) { WeatherHour(it) }, sunrise, null, listOf(valley))
        assertEquals(SeaOfFogUnknown.NO_ELEVATION, out.seaOfFogUnknown)
        assertNull(out.seaOfFog)
    }
}
