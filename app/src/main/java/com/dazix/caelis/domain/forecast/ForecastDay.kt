package com.dazix.caelis.domain.forecast

import com.dazix.caelis.domain.solar.DarkWindow
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.domain.solar.LunarDayTimesCalculator
import com.dazix.caelis.domain.solar.LunarPositionCalculator
import com.dazix.caelis.domain.solar.SolarDayTimes
import com.dazix.caelis.domain.solar.SolarDayTimesCalculator
import com.dazix.caelis.domain.solar.TwilightCalculator
import com.dazix.caelis.domain.solar.TwilightDepth
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Everything the forecast screen shows for one local date: that day's sunrise and sunset, the fog of
 * its morning, and the night that follows it (evening of [date] to the next morning).
 */
data class ForecastDay(
    val date: LocalDate,
    val sun: SolarDayTimes,
    val sunrise: GoldenScore?,
    val sunset: GoldenScore?,
    val fog: FogOutlook?,
    val night: NightSkyScore?,
    val astronomicalNight: DarkWindow,
    val nauticalNight: DarkWindow,
    val moonIllumination: Double,
    /** The Moon-Sun elongation at midnight after [date], 0-360° (under 180 waxing), for drawing its phase. */
    val moonElongationDegrees: Double,
    val aurora: AuroraSlot?,
    /** The local hours of the day, for the timeline. */
    val hours: List<WeatherHour>,
)

/** Turns one fetch into days. Pure: the same data, place and date give the same days. */
object ForecastPlanner {

    fun days(
        data: ForecastData,
        location: GeoLocation,
        zone: ZoneId,
        observerElevationMeters: Double?,
        today: LocalDate,
        dayCount: Int = ForecastRequest.FORECAST_DAYS,
    ): Pair<List<ForecastDay>, AuroraOutlook?> {
        val dates = (0 until dayCount).map { today.plusDays(it.toLong()) }
        val nautical = dates.associateWith { TwilightCalculator.night(it, location, zone, TwilightDepth.NAUTICAL) }
        val aurora = data.kp.takeIf { it.isNotEmpty() }?.let {
            AuroraForecaster.outlook(location.latitude, location.longitude, it, nautical.values.toList(), data.local)
        }
        val days = dates.mapNotNull { date ->
            val dayStart = date.atStartOfDay(zone).toInstant()
            val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
            val hours = data.local.between(dayStart, dayEnd)
            if (hours.isEmpty()) return@mapNotNull null
            val sun = SolarDayTimesCalculator.calculate(date, location, zone)
            val astro = TwilightCalculator.night(date, location, zone, TwilightDepth.ASTRONOMICAL)
            val naut = nautical.getValue(date)
            ForecastDay(
                date = date,
                sun = sun,
                sunrise = sun.sunriseUtc?.let { golden(data.local, data.towardSunrise, it) },
                sunset = sun.sunsetUtc?.let { golden(data.local, data.towardSunset, it) },
                fog = sun.sunriseUtc?.let { FogForecaster.outlook(data.local, it, observerElevationMeters, data.surroundings) },
                night = NightSkyScoring.score(data.local, location, astro, naut),
                astronomicalNight = astro,
                nauticalNight = naut,
                moonIllumination = LunarDayTimesCalculator.calculate(date, location, zone).illuminationPercent / 100.0,
                moonElongationDegrees = LunarPositionCalculator.computePosition(dayEnd, location).elongationDegrees,
                aurora = aurora?.bestIn(naut),
                hours = hours,
            )
        }
        return days to aurora
    }

    private fun golden(local: WeatherSeries, towardSun: List<WeatherSeries>, at: Instant): GoldenScore? =
        GoldenScoring.score(local.at(at), towardSun.map { it.at(at) })
}
