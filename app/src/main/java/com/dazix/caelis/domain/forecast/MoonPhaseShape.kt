package com.dazix.caelis.domain.forecast

import kotlin.math.abs
import kotlin.math.cos

/**
 * How to draw the Moon's lit part as the sky shows it: one half of the disc plus half of the
 * terminator, an ellipse as tall as the disc and [terminatorWidth] of its radius wide. A crescent
 * takes the terminator out of the lit half ([gibbous] false), a gibbous Moon adds it on the dark side.
 *
 * The lit side faces the Sun: on the right while waxing seen from the northern hemisphere, on the left
 * from the southern one, where the same Moon stands upside down; waning mirrors both.
 */
data class MoonPhaseShape(
    val litOnRight: Boolean,
    val gibbous: Boolean,
    /** Half-width of the terminator ellipse as a fraction of the radius, 0 at a quarter, 1 at new or full. */
    val terminatorWidth: Double,
    /** Lit fraction of the disc, 0 new to 1 full. */
    val illumination: Double,
) {
    companion object {
        fun of(elongationDegrees: Double, latitude: Double): MoonPhaseShape {
            val e = (elongationDegrees % 360.0 + 360.0) % 360.0
            val c = cos(Math.toRadians(e))
            val waxing = e < 180.0
            return MoonPhaseShape(
                litOnRight = waxing == (latitude >= 0.0),
                gibbous = c < 0.0,
                terminatorWidth = abs(c),
                illumination = (1.0 - c) / 2.0,
            )
        }
    }
}
