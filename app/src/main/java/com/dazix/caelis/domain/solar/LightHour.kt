package com.dazix.caelis.domain.solar

/** The photographer's light the sun gives at a given height: golden hour, blue hour or neither. */
enum class LightHour { GOLDEN, BLUE, NONE }

/**
 * The bands of the golden and the blue hour by the sun's apparent elevation, as photographers
 * plan them (PhotoPills): golden from −4° to +6°, blue from −6° to −4° right below it. One source
 * for the arc's colours and the times in the sheet, so the two cannot disagree.
 */
object LightHours {
    const val GOLDEN_TOP_DEGREES = 6.0
    const val GOLDEN_BOTTOM_DEGREES = -4.0
    const val BLUE_BOTTOM_DEGREES = -6.0

    /** Golden is `[-4, 6)`, blue `[-6, -4)`; the band's lower edge belongs to it. */
    fun of(apparentElevationDegrees: Double): LightHour = when {
        apparentElevationDegrees >= GOLDEN_TOP_DEGREES -> LightHour.NONE
        apparentElevationDegrees >= GOLDEN_BOTTOM_DEGREES -> LightHour.GOLDEN
        apparentElevationDegrees >= BLUE_BOTTOM_DEGREES -> LightHour.BLUE
        else -> LightHour.NONE
    }

    /** The band of an arc segment between two path points, judged at its middle. */
    fun forSegment(elevation1Degrees: Double, elevation2Degrees: Double): LightHour =
        of((elevation1Degrees + elevation2Degrees) * 0.5)

    /**
     * Which golden or blue stretch of the sun's arc a tap at ([x], [y]) lands on: the nearest band
     * segment within [radiusPx] of the tap, or null. [project] puts an azimuth and elevation on
     * the screen (into `out[0]`, `out[1]`; `out[2]` is the depth) and answers false behind the
     * camera, as `SkyProjector.projectAltAz` does. Before solar noon a stretch is the morning's.
     */
    fun hit(
        path: List<SolarTrajectoryPoint>,
        solarNoon: java.time.Instant,
        x: Float,
        y: Float,
        radiusPx: Float,
        project: (azimuth: Double, elevation: Double, out: FloatArray) -> Boolean,
    ): LightHourHit? {
        // Three slots: SkyProjector writes x, y and the depth; two crashed the first tap on the device.
        val a = FloatArray(3)
        val b = FloatArray(3)
        var best: LightHourHit? = null
        var bestDistanceSq = radiusPx * radiusPx
        for (i in 0 until path.size - 1) {
            val c1 = path[i].coordinates
            val c2 = path[i + 1].coordinates
            val band = forSegment(c1.apparentElevationDegrees, c2.apparentElevationDegrees)
            if (band == LightHour.NONE) continue
            if (!project(c1.azimuthDegrees, c1.apparentElevationDegrees, a)) continue
            if (!project(c2.azimuthDegrees, c2.apparentElevationDegrees, b)) continue
            val d = distanceSqToSegment(x, y, a[0], a[1], b[0], b[1])
            if (d <= bestDistanceSq) {
                bestDistanceSq = d
                best = LightHourHit(band, morning = path[i].instant < solarNoon)
            }
        }
        return best
    }

    private fun distanceSqToSegment(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val lengthSq = dx * dx + dy * dy
        val t = if (lengthSq <= 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / lengthSq).coerceIn(0f, 1f)
        val px = ax + t * dx - x
        val py = ay + t * dy - y
        return px * px + py * py
    }
}

/** A tap on the golden or blue stretch of the sun's arc: which band, in the morning or the evening. */
data class LightHourHit(val band: LightHour, val morning: Boolean) {
    /** This stretch's window from [times]; a band lasting the whole day has only the morning one. */
    fun window(times: LightHourTimes): String? = if (morning) times.morning else times.evening ?: times.morning
}
