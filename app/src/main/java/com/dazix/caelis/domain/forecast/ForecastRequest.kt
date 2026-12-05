package com.dazix.caelis.domain.forecast

import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * A position already rounded for sending: the only kind of position that may reach a URL. The
 * constructor is private and the only factory rounds, so no code path can hand an unrounded one over;
 * which grid a point is rounded to is decided in [ForecastRequest] alone.
 */
class RoundedPoint private constructor(val latitude: Double, val longitude: Double) {

    override fun equals(other: Any?): Boolean =
        other is RoundedPoint && other.latitude == latitude && other.longitude == longitude

    override fun hashCode(): Int = 31 * latitude.hashCode() + longitude.hashCode()

    override fun toString(): String = "RoundedPoint($latitude, $longitude)"

    companion object {
        internal fun of(latitude: Double, longitude: Double, grid: Double): RoundedPoint =
            RoundedPoint(roundTo(latitude.coerceIn(-90.0, 90.0), grid), roundTo(wrapLongitude(longitude), grid))

        private fun roundTo(value: Double, grid: Double): Double {
            // Divide by the inverse grid rather than multiply by the grid: 0.0001 * n leaves binary
            // noise (50.73600000000001) that would show in the URL.
            val steps = (1.0 / grid).roundToLong().toDouble()
            return (value * steps).roundToLong() / steps
        }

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
 * Privacy rule (`docs/invariants/forecast.md`): a saved place the user typed or picked is sent as
 * entered, to [PLACE_GRID_DEGREES] (about 10 m) ([place]). The owner decided that: on a summit the
 * model's grid cell and the height Open-Meteo corrects the 2 m temperature to are what the forecast is
 * for, and a point rounded to 10 km landed in the valley below. The phone's own position is sent only
 * approximate, to [GRID_DEGREES] (0.1°, about 10 km) ([approximate]); the user did not type it, and the
 * owner chose that grid. The points derived from either are rounded from the already rounded point and
 * coarser still where they sample an area: the horizon points to [GRID_DEGREES], the surroundings to
 * [SURROUNDINGS_GRID_DEGREES] (0.01°). Nothing else about the user is sent; the Kp request carries no
 * position at all.
 */
object ForecastRequest {

    /** The saved place itself: four decimals, about 10 m. */
    const val PLACE_GRID_DEGREES = 0.0001

    /** The horizon-window points toward the Sun. */
    const val GRID_DEGREES = 0.1

    /** The ring around the place that looks for valleys a sea of fog could lie in. */
    const val SURROUNDINGS_GRID_DEGREES = 0.01

    /** Distances of the horizon-window points from the observer, nearest first. */
    val HORIZON_DISTANCES_KM = listOf(30.0, 80.0)

    /**
     * The ring of points around the place: far enough to reach the valley floor below a summit (Sněžka
     * to Pec, Ještěd to the Liberec basin are 4-6 km), near enough to be the land seen from it.
     */
    const val SURROUNDINGS_DISTANCE_KM = 7.0
    val SURROUNDINGS_BEARINGS = listOf(0.0, 60.0, 120.0, 180.0, 240.0, 300.0)

    const val FORECAST_DAYS = 7

    const val OPEN_METEO_BASE = "https://api.open-meteo.com/v1/forecast"

    /** SWPC's three-day planetary Kp forecast; the URL has no query, so it says nothing about the user. */
    const val NOAA_KP_URL = "https://services.swpc.noaa.gov/products/noaa-planetary-k-index-forecast.json"

    /**
     * Every level Open-Meteo has up to 700 hPa: about every 250 m from sea level to 3 km. With only
     * 925/850/700 a summit at 1000 m was compared with dry air 450 m above it, and the top of a fog
     * layer could only be placed to within 700 m.
     */
    val PRESSURE_LEVELS = listOf(1000, 975, 950, 925, 900, 850, 800, 700)

    val HOURLY_VARIABLES: List<String> = listOf(
        "cloud_cover", "cloud_cover_low", "cloud_cover_mid", "cloud_cover_high",
        "temperature_2m", "dew_point_2m", "relative_humidity_2m", "visibility", "wind_speed_10m",
        "precipitation_probability", "precipitation",
    ) + PRESSURE_LEVELS.flatMap { p ->
        listOf("temperature_${p}hPa", "relative_humidity_${p}hPa", "geopotential_height_${p}hPa")
    }

    /** The saved place as it is sent. */
    fun place(latitude: Double, longitude: Double): RoundedPoint =
        RoundedPoint.of(latitude, longitude, PLACE_GRID_DEGREES)

    /** The phone's own position as it is sent: 0.1°, about 10 km, never finer. */
    fun approximate(latitude: Double, longitude: Double): RoundedPoint = round(latitude, longitude)

    fun round(latitude: Double, longitude: Double): RoundedPoint = RoundedPoint.of(latitude, longitude, GRID_DEGREES)

    /**
     * The point [distanceKm] from [from] along [bearingDegrees] (great circle), rounded to [grid] so a
     * derived point is never finer than its purpose needs.
     */
    fun destination(
        from: RoundedPoint,
        bearingDegrees: Double,
        distanceKm: Double,
        grid: Double = GRID_DEGREES,
    ): RoundedPoint {
        val r = distanceKm / EARTH_RADIUS_KM
        val lat1 = Math.toRadians(from.latitude)
        val lon1 = Math.toRadians(from.longitude)
        val b = Math.toRadians(bearingDegrees)
        val lat2 = asin(sin(lat1) * cos(r) + cos(lat1) * sin(r) * cos(b))
        val lon2 = lon1 + atan2(sin(b) * sin(r) * cos(lat1), cos(r) - sin(lat1) * sin(lat2))
        return RoundedPoint.of(Math.toDegrees(lat2), Math.toDegrees(lon2), grid)
    }

    /** Bearings are rounded to this before use, so the points (and the cache) change weekly, not daily. */
    const val BEARING_STEP_DEGREES = 5.0

    /** The place first, then the sunrise points, the sunset points (each nearest first), the ring. */
    fun points(observer: RoundedPoint, sunriseAzimuth: Double?, sunsetAzimuth: Double?): ForecastPoints {
        fun along(azimuth: Double?): List<RoundedPoint> {
            if (azimuth == null) return emptyList()
            val bearing = Math.round(azimuth / BEARING_STEP_DEGREES) * BEARING_STEP_DEGREES
            return HORIZON_DISTANCES_KM.map { destination(observer, bearing, it) }
        }
        val ring = SURROUNDINGS_BEARINGS.map {
            destination(observer, it, SURROUNDINGS_DISTANCE_KM, SURROUNDINGS_GRID_DEGREES)
        }
        return ForecastPoints(observer, along(sunriseAzimuth), along(sunsetAzimuth), ring)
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
     * Cache identity of a request: the points, as a short hash so no position is spelled out in a file
     * name that a log line or a bug report might quote.
     */
    fun cacheKey(points: ForecastPoints): String {
        val text = points.all.joinToString(";") { "${format(it.latitude)},${format(it.longitude)}" }
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    /** As short as the point's grid allows: 50.7, 15.74, 50.736 (never more than four decimals). */
    private fun format(v: Double): String =
        java.math.BigDecimal(String.format(Locale.US, "%.4f", v)).stripTrailingZeros().let {
            if (it.scale() < 1) it.setScale(1) else it
        }.toPlainString()

    private const val EARTH_RADIUS_KM = 6371.0
}

/** The points of one weather request; [all] is the order the response comes back in. */
data class ForecastPoints(
    val observer: RoundedPoint,
    val towardSunrise: List<RoundedPoint>,
    val towardSunset: List<RoundedPoint>,
    val surroundings: List<RoundedPoint> = emptyList(),
) {
    val all: List<RoundedPoint> get() = listOf(observer) + towardSunrise + towardSunset + surroundings
}
