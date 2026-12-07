package com.dazix.caelis.domain.forecast

import java.time.Instant

/**
 * Morning radiation fog where the observer is: air near saturation (small dew-point spread), little
 * wind, a clear night to cool the ground, or the model already showing visibility under a kilometre.
 * [chance] 0–100. [minVisibilityMeters] and [minSpreadC] are over the dawn window, null when the model
 * has no value there. The model often misses thin ground fog; the screen says so.
 */
data class RadiationFog(
    val chance: Int,
    val minSpreadC: Double?,
    val maxWindMs: Double?,
    val nightCloud: Double?,
    val minVisibilityMeters: Double?,
    val peak: Instant?,
) {
    val band: ScoreBand get() = ScoreBand.of(chance)
}

/** Why a sea of fog was not judged at all. */
enum class SeaOfFogUnknown {
    /** No height for the viewpoint: no terrain profile for this place yet. */
    NO_ELEVATION,
    /** The viewpoint is not meaningfully above the model's ground there: nothing to look down on. */
    TOO_LOW,
    /** The model hour carried no vertical profile. */
    NO_PROFILE,
}

/**
 * Looking down on a fog or stratus layer: humid air near the ground that ends below the observer, dry
 * air above it, and (what holds it there) a temperature inversion. [chance] 0–100, [layerTopMeters]
 * the estimated top of the humid layer, both over the morning window. [groundMeters] is the ground of
 * the column it was found in: the place's own, or a valley of the ring around it.
 */
data class SeaOfFog(
    val chance: Int,
    val layerTopMeters: Double?,
    val inversion: Boolean,
    val peak: Instant?,
    val groundMeters: Double? = null,
) {
    val band: ScoreBand get() = ScoreBand.of(chance)
}

data class FogOutlook(
    val radiation: RadiationFog?,
    val seaOfFog: SeaOfFog?,
    val seaOfFogUnknown: SeaOfFogUnknown?,
)

object FogForecaster {

    /** Saturated enough to count as cloud or fog in a model layer. */
    internal const val HUMID_RH = 95.0

    /** Dry enough above the layer for a clear view over it. */
    internal const val DRY_RH = 85.0

    /** A viewpoint needs this much height over the model ground to look down on anything. */
    internal const val MIN_HEIGHT_ABOVE_GROUND_M = 150.0

    /**
     * @param series the observer's point.
     * @param sunrise the morning in question; the dawn window is 3 h before to 1 h after it, the night
     * the 6 h before that.
     * @param observerElevationMeters the viewpoint's height above sea level, null when unknown.
     * @param surroundings the ring of points around the place. A sea of fog lies in the valleys, and
     * with the place sent exactly the place's own column stands on the summit itself, with nothing below
     * it to judge; each valley is judged on its own column and the best one counts.
     */
    fun outlook(
        series: WeatherSeries,
        sunrise: Instant,
        observerElevationMeters: Double?,
        surroundings: List<WeatherSeries> = emptyList(),
    ): FogOutlook {
        fun morningOf(s: WeatherSeries) = s.between(sunrise.minusSeconds(3 * 3600), sunrise.plusSeconds(2 * 3600 + 1))
        val dawn = series.between(sunrise.minusSeconds(3 * 3600), sunrise.plusSeconds(3600 + 1))
        val night = series.between(sunrise.minusSeconds(9 * 3600), sunrise.minusSeconds(3 * 3600))
        val radiation = radiation(dawn, night)
        val verdicts = (listOf(series) + surroundings).map { seaOfFog(morningOf(it), it.elevationMeters, observerElevationMeters) }
        val judged = verdicts.mapNotNull { it.first }
        val (sea, unknown) = when {
            judged.isNotEmpty() -> judged.maxBy { it.chance } to null
            // Not judged anywhere: say the most telling reason, a height first, then "too low".
            else -> null to verdicts.mapNotNull { it.second }.minByOrNull { it.ordinal }
        }
        return FogOutlook(radiation, sea, unknown)
    }

    internal fun radiation(dawn: List<WeatherHour>, night: List<WeatherHour>): RadiationFog? {
        if (dawn.isEmpty()) return null
        val nightCloud = night.mapNotNull { h ->
            val low = h.cloudLow ?: return@mapNotNull null
            val mid = h.cloudMid ?: return@mapNotNull null
            maxOf(low, mid) / 100.0
        }.takeIf { it.isNotEmpty() }?.average()
        var best = 0.0
        var peak: Instant? = null
        for (h in dawn) {
            val spread = h.dewPointSpread ?: continue
            val wind = h.windSpeedMs ?: 2.0
            var p = spreadFactor(spread) * windFactor(wind) * (1.0 - 0.6 * (nightCloud ?: 0.5))
            val vis = h.visibilityMeters
            if (vis != null && vis < 1000.0) p = maxOf(p, 0.85)
            else if (vis != null && vis < 3000.0) p = minOf(1.0, p + 0.15)
            if (p > best) {
                best = p
                peak = h.time
            }
        }
        return RadiationFog(
            chance = Math.round(best * 100).toInt(),
            minSpreadC = dawn.mapNotNull { it.dewPointSpread }.minOrNull(),
            maxWindMs = dawn.mapNotNull { it.windSpeedMs }.maxOrNull(),
            nightCloud = nightCloud,
            minVisibilityMeters = dawn.mapNotNull { it.visibilityMeters }.minOrNull(),
            peak = peak,
        )
    }

    internal fun spreadFactor(spread: Double): Double = when {
        spread <= 0.5 -> 1.0
        spread <= 1.5 -> 0.85
        spread <= 2.5 -> 0.5
        spread <= 4.0 -> 0.2
        else -> 0.0
    }

    internal fun windFactor(wind: Double): Double = when {
        wind <= 2.0 -> 1.0
        wind <= 3.0 -> 0.8
        wind <= 5.0 -> 0.4
        else -> 0.1
    }

    private data class ProfilePoint(val heightM: Double, val temperatureC: Double?, val rh: Double?)

    internal fun seaOfFog(
        morning: List<WeatherHour>,
        groundElevation: Double?,
        observerElevation: Double?,
    ): Pair<SeaOfFog?, SeaOfFogUnknown?> {
        if (observerElevation == null) return null to SeaOfFogUnknown.NO_ELEVATION
        val ground = groundElevation ?: return null to SeaOfFogUnknown.NO_PROFILE
        if (observerElevation < ground + MIN_HEIGHT_ABOVE_GROUND_M) return null to SeaOfFogUnknown.TOO_LOW
        var best: SeaOfFog? = null
        var anyProfile = false
        for (h in morning) {
            val profile = buildList {
                // The 2 m values at the model's ground, saturated if the model sees fog or low stratus.
                val surfaceRh = when {
                    (h.visibilityMeters ?: Double.MAX_VALUE) < 1000.0 -> 100.0
                    (h.cloudLow ?: 0.0) >= 70.0 -> maxOf(h.relativeHumidity ?: 0.0, HUMID_RH)
                    else -> h.relativeHumidity
                }
                add(ProfilePoint(ground, h.temperatureC, surfaceRh))
                h.levels.forEach { l ->
                    val z = l.heightMeters ?: return@forEach
                    if (z > ground) add(ProfilePoint(z, l.temperatureC, l.relativeHumidity))
                }
            }.sortedBy { it.heightM }
            if (profile.size < 2) continue
            anyProfile = true
            val below = profile.filter { it.heightM < observerElevation }
            val above = profile.firstOrNull { it.heightM >= observerElevation } ?: continue
            if (below.isEmpty()) continue
            // The humid layer must start at the ground and run without a gap.
            val humidRun = below.takeWhile { (it.rh ?: 0.0) >= HUMID_RH }
            if (humidRun.isEmpty()) continue
            val aboveRh = above.rh ?: continue
            val dryAbove = when {
                aboveRh < 70.0 -> 1.0
                aboveRh < DRY_RH -> 0.75
                aboveRh < HUMID_RH -> 0.3
                else -> 0.0
            }
            val column = below + above
            val inversion = column.zipWithNext().any { (a, b) ->
                val ta = a.temperatureC
                val tb = b.temperatureC
                ta != null && tb != null && tb > ta
            }
            val lowCloud = (h.cloudLow ?: 0.0) / 100.0
            val p = dryAbove * (if (inversion) 1.0 else 0.55) * (0.6 + 0.4 * lowCloud)
            // The layer top lies between the last humid point and the next one up.
            val lastHumid = humidRun.last()
            val next = profile.firstOrNull { it.heightM > lastHumid.heightM }
            val top = if (next != null) (lastHumid.heightM + next.heightM) / 2 else lastHumid.heightM
            val chance = Math.round(p * 100).toInt()
            if (best == null || chance > best.chance) best = SeaOfFog(chance, top, inversion, h.time, ground)
        }
        if (!anyProfile) return null to SeaOfFogUnknown.NO_PROFILE
        return (best ?: SeaOfFog(0, null, false, null, ground)) to null
    }
}
