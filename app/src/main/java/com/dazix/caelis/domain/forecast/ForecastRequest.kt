package com.dazix.caelis.domain.forecast

import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * A position already rounded for sending: the only kind of position that may reach a URL. The
 * constructor is private and the only factory rounds, so no code path can hand an exact one over.
 */
class RoundedPoint private constructor(val latitude: Double, val longitude: Double) {

    override fun equals(other: Any?): Boolean =
        other is RoundedPoint && other.latitude == latitude && other.longitude == longitude

    override fun hashCode(): Int = 31 * latitude.hashCode() + longitude.hashCode()

    override fun toString(): String = "RoundedPoint($latitude, $longitude)"

    companion object {
        internal fun of(latitude: Double, longitude: Double, grid: Double): RoundedPoint =
            RoundedPoint(roundTo(latitude.coerceIn(-90.0, 90.0), grid), roundTo(wrapLongitude(longitude), grid))

        private fun roundTo(value: Double, grid: Double): Double = (value / grid).roundToLong() * grid

        private fun wrapLongitude(lon: Double): Double {
            var l = (lon + 180.0) % 360.0
            if (l < 0) l += 360.0
            return l - 180.0
        }
    }
}

/**
 * What the forecast asks the network for, and the only place its URLs are built.
 *
 * Privacy rule: a request carries the observer's position rounded to [GRID_DEGREES] (0.1°, about
 * 11 km north–south) and the horizon points derived from that rounded position, nothing finer and
 * nothing else; the Kp request carries no position at all. The model grids are 2–11 km, so the rounding
 * costs the forecast next to nothing and keeps the exact spot (a home, a hide) out of a third party's
 * access log.
 */
object ForecastRequest {

    const val GRID_DEGREES = 0.1

    /** Distances of the horizon-window points from the observer, nearest first. */
    val HORIZON_DISTANCES_KM = listOf(30.0, 80.0)

    const val FORECAST_DAYS = 7

    const val OPEN_METEO_BASE = "https://api.open-meteo.com/v1/forecast"

    /** SWPC's three-day planetary Kp forecast; the URL has no query, so it says nothing about the user. */
    const val NOAA_KP_URL = "https://services.swpc.noaa.gov/products/noaa-planetary-k-index-forecast.json"

    val PRESSURE_LEVELS = listOf(925, 850, 700)

    val HOURLY_VARIABLES: List<String> = listOf(
        "cloud_cover", "cloud_cover_low", "cloud_cover_mid", "cloud_cover_high",
        "temperature_2m", "dew_point_2m", "relative_humidity_2m", "visibility", "wind_speed_10m",
        "precipitation_probability", "precipitation",
    ) + PRESSURE_LEVELS.flatMap { p ->
        listOf("temperature_${p}hPa", "relative_humidity_${p}hPa", "geopotential_height_${p}hPa")
    }

    fun round(latitude: Double, longitude: Double): RoundedPoint = RoundedPoint.of(latitude, longitude, GRID_DEGREES)

    /**
     * The point [distanceKm] from [from] along [bearingDegrees] (great circle), rounded again so a
     * derived point is never finer than the grid either.
     */
    fun destination(from: RoundedPoint, bearingDegrees: Double, distanceKm: Double): RoundedPoint {
        val r = distanceKm / EARTH_RADIUS_KM
        val lat1 = Math.toRadians(from.latitude)
        val lon1 = Math.toRadians(from.longitude)
        val b = Math.toRadians(bearingDegrees)
        val lat2 = asin(sin(lat1) * cos(r) + cos(lat1) * sin(r) * cos(b))
        val lon2 = lon1 + atan2(sin(b) * sin(r) * cos(lat1), cos(r) - sin(lat1) * sin(lat2))
        return round(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }

    /** Bearings are rounded to this before use, so the points (and the cache) change weekly, not daily. */
    const val BEARING_STEP_DEGREES = 5.0

    /** The observer first, then the sunrise points, then the sunset points (each nearest first). */
    fun points(observer: RoundedPoint, sunriseAzimuth: Double?, sunsetAzimuth: Double?): ForecastPoints {
        fun along(azimuth: Double?): List<RoundedPoint> {
            if (azimuth == null) return emptyList()
            val bearing = Math.round(azimuth / BEARING_STEP_DEGREES) * BEARING_STEP_DEGREES
            return HORIZON_DISTANCES_KM.map { destination(observer, bearing, it) }
        }
        return ForecastPoints(observer, along(sunriseAzimuth), along(sunsetAzimuth))
    }

    fun weatherUrl(points: ForecastPoints): String {
        val all = points.all
        val lat = all.joinToString(",") { format(it.latitude) }
        val lon = all.joinToString(",") { format(it.longitude) }
        return "$OPEN_METEO_BASE?latitude=$lat&longitude=$lon" +
            "&hourly=${HOURLY_VARIABLES.joinToString(",")}" +
            "&forecast_days=$FORECAST_DAYS&timezone=GMT&wind_speed_unit=ms&timeformat=unixtime"
    }

    /**
     * Cache identity of a request: the rounded points, as a short hash so no position is spelled out
     * in a file name that a log line or a bug report might quote.
     */
    fun cacheKey(points: ForecastPoints): String {
        val text = points.all.joinToString(";") { "${format(it.latitude)},${format(it.longitude)}" }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun format(v: Double): String = String.format(Locale.US, "%.1f", v)

    private const val EARTH_RADIUS_KM = 6371.0
}

/** The points of one weather request; [all] is the order the response comes back in. */
data class ForecastPoints(
    val observer: RoundedPoint,
    val towardSunrise: List<RoundedPoint>,
    val towardSunset: List<RoundedPoint>,
) {
    val all: List<RoundedPoint> get() = listOf(observer) + towardSunrise + towardSunset
}
