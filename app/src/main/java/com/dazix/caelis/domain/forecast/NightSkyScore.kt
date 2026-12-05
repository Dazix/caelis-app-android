package com.dazix.caelis.domain.forecast

import com.dazix.caelis.domain.solar.DarkWindow
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.domain.solar.LunarPositionCalculator
import com.dazix.caelis.domain.solar.TwilightDepth
import java.time.Instant

/**
 * Stars and Milky Way for one night: clouds over the dark window and how much a Moon above the horizon
 * washes it out. Light pollution is not known and not counted; the screen says so.
 *
 * [depth] is the darkness the window was computed for: astronomical, or nautical on a summer night that
 * never gets astronomically dark (the score is then capped, since the sky never really darkens).
 */
data class NightSkyScore(
    val score: Int,
    val window: DarkWindow,
    val depth: TwilightDepth,
    val meanCloud: Double?,
    val moonIllumination: Double,
    val moonUpFraction: Double,
    val clearest: Instant?,
) {
    val band: ScoreBand get() = ScoreBand.of(score)
}

object NightSkyScoring {

    private const val MOON_STEP_SECONDS = 30L * 60

    /**
     * @param astronomical the night's −18° window; [nautical] its −12° one, used when the first never
     * happens. Null when even that never happens (white nights): there is no night to score.
     */
    fun score(
        series: WeatherSeries,
        location: GeoLocation,
        astronomical: DarkWindow,
        nautical: DarkWindow,
    ): NightSkyScore? {
        val (window, depth) = when {
            !astronomical.neverDark -> astronomical to TwilightDepth.ASTRONOMICAL
            !nautical.neverDark -> nautical to TwilightDepth.NAUTICAL
            else -> return null
        }
        val start = window.start ?: return null
        val end = window.end ?: return null

        var samples = 0
        var up = 0
        var illuminationSum = 0.0
        var t = start
        while (t.isBefore(end)) {
            val moon = LunarPositionCalculator.computePosition(t, location)
            samples++
            illuminationSum += moon.illuminationFraction
            if (moon.isAboveHorizon) up++
            t = t.plusSeconds(MOON_STEP_SECONDS)
        }
        val upFraction = if (samples > 0) up.toDouble() / samples else 0.0
        val illumination = if (samples > 0) illuminationSum / samples else 0.0

        val hours = series.between(start.minusSeconds(1800), end)
        val clouds = hours.mapNotNull { it.cloudTotal?.div(100.0) }
        val meanCloud = clouds.takeIf { it.isNotEmpty() }?.average()
        // Above half lit, the Moon drowns the Milky Way; a thin crescent barely matters.
        val moonFactor = 1.0 - 0.85 * moonWeight(illumination) * upFraction
        val cloudFactor = 1.0 - (meanCloud ?: 1.0)
        val depthCap = if (depth == TwilightDepth.NAUTICAL) 0.6 else 1.0
        val score = (100.0 * cloudFactor * moonFactor * depthCap).coerceIn(0.0, 100.0)
        val clearest = hours.filter { it.cloudTotal != null }.minByOrNull { it.cloudTotal!! }?.time
        return NightSkyScore(
            score = Math.round(score).toInt(),
            window = window,
            depth = depth,
            meanCloud = meanCloud,
            moonIllumination = illumination,
            moonUpFraction = upFraction,
            clearest = clearest,
        )
    }

    /** 0 for a new Moon, rising steeply past half lit, 1 at full. */
    internal fun moonWeight(illumination: Double): Double {
        val i = illumination.coerceIn(0.0, 1.0)
        return if (i <= 0.5) i * 0.8 else 0.4 + (i - 0.5) * 1.2
    }
}
