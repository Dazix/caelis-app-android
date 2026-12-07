package com.dazix.caelis.data.forecast

import com.dazix.caelis.domain.forecast.ForecastRequest
import com.dazix.caelis.domain.forecast.KpKind
import com.dazix.caelis.domain.forecast.KpSlot
import com.dazix.caelis.domain.forecast.PressureLevel
import com.dazix.caelis.domain.forecast.WeatherHour
import com.dazix.caelis.domain.forecast.WeatherSeries
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/**
 * Reads the two responses. A missing variable or a `null` in a series is "unknown" for that hour,
 * never 0 (a model without visibility must not read as thick fog); a response that is not the shape
 * expected at all is an [IOException], the same as a failed download, so the caller keeps what it had.
 */
object ForecastCodec {

    class MalformedException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /** Open-Meteo: one object for one point, an array of them for several, in request order. */
    fun parseWeather(bytes: ByteArray): List<WeatherSeries> = try {
        when (val root = JSONTokener(String(bytes, Charsets.UTF_8)).nextValue()) {
            is JSONArray -> (0 until root.length()).map { series(root.getJSONObject(it)) }
            is JSONObject -> listOf(series(root))
            else -> throw MalformedException("weather response is neither an object nor an array")
        }
    } catch (e: JSONException) {
        throw MalformedException("weather response unreadable", e)
    }

    private fun series(o: JSONObject): WeatherSeries {
        if (o.optBoolean("error", false)) throw MalformedException("weather server reported an error")
        val hourly = o.getJSONObject("hourly")
        val times = hourly.getJSONArray("time")
        fun column(name: String): JSONArray? = hourly.optJSONArray(name)
        val columns = ForecastRequest.HOURLY_VARIABLES.associateWith { column(it) }
        fun value(name: String, i: Int): Double? {
            val array = columns[name] ?: return null
            if (i >= array.length() || array.isNull(i)) return null
            return array.optDouble(i).takeUnless { it.isNaN() }
        }
        val hours = (0 until times.length()).map { i ->
            WeatherHour(
                time = Instant.ofEpochSecond(times.getLong(i)),
                cloudTotal = value("cloud_cover", i),
                cloudLow = value("cloud_cover_low", i),
                cloudMid = value("cloud_cover_mid", i),
                cloudHigh = value("cloud_cover_high", i),
                temperatureC = value("temperature_2m", i),
                dewPointC = value("dew_point_2m", i),
                relativeHumidity = value("relative_humidity_2m", i),
                visibilityMeters = value("visibility", i),
                windSpeedMs = value("wind_speed_10m", i),
                precipitationProbability = value("precipitation_probability", i),
                precipitationMm = value("precipitation", i),
                levels = ForecastRequest.PRESSURE_LEVELS.map { p ->
                    PressureLevel(
                        hPa = p,
                        temperatureC = value("temperature_${p}hPa", i),
                        relativeHumidity = value("relative_humidity_${p}hPa", i),
                        heightMeters = value("geopotential_height_${p}hPa", i),
                    )
                },
            )
        }
        return WeatherSeries(
            latitude = o.optDouble("latitude"),
            longitude = o.optDouble("longitude"),
            elevationMeters = o.optDouble("elevation").takeUnless { it.isNaN() },
            hours = hours,
        )
    }

    /**
     * SWPC Kp forecast. Read in both shapes SWPC has served: an array of objects
     * (`time_tag`, `kp`, `observed`) and the older array of arrays with a header row. Times are UTC
     * without a zone suffix.
     */
    fun parseKp(bytes: ByteArray): List<KpSlot> = try {
        val root = JSONArray(String(bytes, Charsets.UTF_8))
        val slots = mutableListOf<KpSlot>()
        var header: List<String>? = null
        for (i in 0 until root.length()) {
            when (val row = root.get(i)) {
                is JSONObject -> slot(row.optString("time_tag"), row.opt("kp"), row.optString("observed"))?.let(slots::add)
                is JSONArray -> {
                    val cells = (0 until row.length()).map { row.opt(it) }
                    if (header == null) {
                        header = cells.map { it.toString() }
                        continue
                    }
                    val h = header
                    fun cell(name: String) = h.indexOf(name).takeIf { it >= 0 }?.let { cells.getOrNull(it) }
                    slot(cell("time_tag")?.toString().orEmpty(), cell("kp"), cell("observed")?.toString().orEmpty())
                        ?.let(slots::add)
                }
            }
        }
        slots.sortedBy { it.start }
    } catch (e: JSONException) {
        throw MalformedException("kp response unreadable", e)
    }

    private fun slot(timeTag: String, kpValue: Any?, observed: String): KpSlot? {
        val kp = when (kpValue) {
            is Number -> kpValue.toDouble()
            is String -> kpValue.toDoubleOrNull()
            else -> null
        } ?: return null
        if (kp.isNaN() || kp < 0.0 || kp > 9.0) return null
        val start = parseUtc(timeTag) ?: return null
        val kind = when (observed.lowercase()) {
            "observed" -> KpKind.OBSERVED
            "estimated" -> KpKind.ESTIMATED
            else -> KpKind.PREDICTED
        }
        return KpSlot(start, kp, kind)
    }

    private fun parseUtc(tag: String): Instant? {
        val t = tag.trim().removeSuffix("Z").replace(' ', 'T')
        return try {
            LocalDateTime.parse(t).toInstant(ZoneOffset.UTC)
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
