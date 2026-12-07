package com.dazix.caelis.domain.forecast

import java.time.Instant

/**
 * One pressure level of the model's vertical profile, 1000 to 700 hPa: roughly sea level to 3000 m,
 * about 250 m apart; [heightMeters] is the model's own geopotential height for that hour, never a constant.
 */
data class PressureLevel(
    val hPa: Int,
    val temperatureC: Double?,
    val relativeHumidity: Double?,
    val heightMeters: Double?,
)

/**
 * One forecast hour. Every value is nullable: a model that does not carry a variable for a place
 * (visibility is missing outside some domains) must read as "unknown", never as 0.
 * Cloud covers and humidity are percent, visibility metres, wind m/s.
 */
data class WeatherHour(
    val time: Instant,
    val cloudTotal: Double? = null,
    val cloudLow: Double? = null,
    val cloudMid: Double? = null,
    val cloudHigh: Double? = null,
    val temperatureC: Double? = null,
    val dewPointC: Double? = null,
    val relativeHumidity: Double? = null,
    val visibilityMeters: Double? = null,
    val windSpeedMs: Double? = null,
    val precipitationProbability: Double? = null,
    val precipitationMm: Double? = null,
    val levels: List<PressureLevel> = emptyList(),
) {
    /** Temperature minus dew point; the smaller, the closer the air is to fog. */
    val dewPointSpread: Double?
        get() = if (temperatureC != null && dewPointC != null) temperatureC - dewPointC else null
}

/** The hourly series of one grid point. [elevationMeters] is the model's terrain height there. */
data class WeatherSeries(
    val latitude: Double,
    val longitude: Double,
    val elevationMeters: Double?,
    val hours: List<WeatherHour>,
) {
    /** The hour whose start is nearest [instant], within 90 minutes, or null. */
    fun at(instant: Instant): WeatherHour? {
        var best: WeatherHour? = null
        var bestGap = Long.MAX_VALUE
        for (h in hours) {
            val gap = kotlin.math.abs(h.time.epochSecond - instant.epochSecond)
            if (gap < bestGap) {
                best = h
                bestGap = gap
            }
        }
        return best?.takeIf { bestGap <= 90 * 60 }
    }

    fun between(from: Instant, to: Instant): List<WeatherHour> =
        hours.filter { !it.time.isBefore(from) && it.time.isBefore(to) }
}

/** Whether a Kp value was measured or is a forecast; SWPC also has "estimated" (provisional). */
enum class KpKind { OBSERVED, ESTIMATED, PREDICTED }

/** One three-hour Kp slot starting at [start]. */
data class KpSlot(val start: Instant, val kp: Double, val kind: KpKind) {
    val end: Instant get() = start.plusSeconds(3 * 3600)
}

/**
 * Everything one fetch brings: the observer's own point, the points towards the sunrise and sunset
 * horizons (nearest first), the ring around the place ([surroundings], where the valleys of a sea of fog
 * are looked for), and the Kp outlook. [kp] is empty when the aurora fetch failed or has not run; the
 * weather is still shown.
 */
data class ForecastData(
    val local: WeatherSeries,
    val towardSunrise: List<WeatherSeries>,
    val towardSunset: List<WeatherSeries>,
    val kp: List<KpSlot>,
    val weatherFetchedAt: Instant,
    val kpFetchedAt: Instant?,
    val surroundings: List<WeatherSeries> = emptyList(),
) {
    /** In request order ([ForecastPoints.all]). */
    val allSeries: List<WeatherSeries> get() = listOf(local) + towardSunrise + towardSunset + surroundings
}
