package com.dazix.caelis.domain.solar

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** How far below the horizon the Sun's centre must be (geometric, no refraction). */
enum class TwilightDepth(val elevationDegrees: Double) {
    CIVIL(-6.0),
    NAUTICAL(-12.0),
    ASTRONOMICAL(-18.0),
}

/**
 * The stretch of one night during which the Sun stays below [TwilightDepth].
 *
 * [start] and [end] are null exactly when [neverDark] (a summer night at high latitude that never gets
 * that deep). With [alwaysDark] (polar night) the window covers the whole noon-to-noon span asked for.
 */
data class DarkWindow(
    val start: Instant?,
    val end: Instant?,
    val neverDark: Boolean = false,
    val alwaysDark: Boolean = false,
) {
    val duration: Duration get() = if (start != null && end != null) Duration.between(start, end) else Duration.ZERO

    fun contains(instant: Instant): Boolean =
        start != null && end != null && !instant.isBefore(start) && instant.isBefore(end)
}

/**
 * Civil, nautical and astronomical darkness for "the night of" a local date: from that date's local
 * noon to the next day's, so the evening and the following morning are one window.
 *
 * The crossings are found by stepping ten minutes and bisecting each sign change to a second; the
 * Sun moves at most 0.25° in that time, so no crossing of a −18° threshold can hide between two steps
 * except at the very edge of a "never dark" night, where missing a few seconds of darkness is harmless.
 */
object TwilightCalculator {

    private const val STEP_SECONDS = 600L

    fun night(date: LocalDate, location: GeoLocation, zone: ZoneId, depth: TwilightDepth): DarkWindow {
        val from = date.atTime(LocalTime.NOON).atZone(zone).toInstant()
        val to = date.plusDays(1).atTime(LocalTime.NOON).atZone(zone).toInstant()
        return window(from, to, location, depth.elevationDegrees)
    }

    /** The first stretch in [from, to) with the Sun below [threshold] degrees. */
    fun window(from: Instant, to: Instant, location: GeoLocation, threshold: Double): DarkWindow {
        fun below(t: Instant) = SolarPositionCalculator.computePosition(t, location).elevationDegrees < threshold

        var start: Instant? = if (below(from)) from else null
        var end: Instant? = null
        var previous = from
        var previousBelow = below(from)
        var t = from.plusSeconds(STEP_SECONDS)
        var anyAbove = !previousBelow
        while (true) {
            val now = if (t.isAfter(to)) to else t
            val nowBelow = below(now)
            if (!nowBelow) anyAbove = true
            if (nowBelow != previousBelow) {
                val crossing = bisect(previous, now, previousBelow, location, threshold)
                if (nowBelow && start == null) {
                    start = crossing
                } else if (!nowBelow && start != null) {
                    end = crossing
                    break
                }
            }
            if (!now.isBefore(to)) break
            previous = now
            previousBelow = nowBelow
            t = now.plusSeconds(STEP_SECONDS)
        }
        return when {
            start == null -> DarkWindow(null, null, neverDark = true)
            !anyAbove -> DarkWindow(from, to, alwaysDark = true)
            else -> DarkWindow(start, end ?: to)
        }
    }

    private fun bisect(a: Instant, b: Instant, aBelow: Boolean, location: GeoLocation, threshold: Double): Instant {
        var lo = a
        var hi = b
        while (Duration.between(lo, hi).seconds > 1) {
            val mid = lo.plusSeconds(Duration.between(lo, hi).seconds / 2)
            val midBelow = SolarPositionCalculator.computePosition(mid, location).elevationDegrees < threshold
            if (midBelow == aBelow) lo = mid else hi = mid
        }
        return hi
    }
}
