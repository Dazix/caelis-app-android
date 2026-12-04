package com.dazix.caelis.domain.forecast

import com.dazix.caelis.domain.solar.DarkWindow
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/** Where the aurora would be, if the Kp forecast holds. */
enum class AuroraVisibility {
    /** The oval reaches the observer: overhead or high in the sky. */
    OVERHEAD,
    /** The oval stays poleward but its upper part shows low over the poleward horizon; a camera sees it best. */
    LOW_ON_HORIZON,
    UNLIKELY,
}

/** One Kp slot judged for this observer, with whether it is dark and how cloudy it is then. */
data class AuroraSlot(
    val slot: KpSlot,
    val visibility: AuroraVisibility,
    val dark: Boolean,
    val meanCloud: Double?,
) {
    /** Visible in principle, dark enough and not overcast. */
    val worthGoingOut: Boolean
        get() = visibility != AuroraVisibility.UNLIKELY && dark && (meanCloud ?: 0.0) < 0.8
}

/**
 * Aurora chances for the observer's geomagnetic latitude.
 *
 * [kpForHorizon] and [kpForOverhead] are the Kp the observer needs (above 9 means "practically never").
 * [northern] tells which horizon to face: the poleward one.
 */
data class AuroraOutlook(
    val geomagneticLatitude: Double,
    val northern: Boolean,
    val kpForHorizon: Double,
    val kpForOverhead: Double,
    val slots: List<AuroraSlot>,
) {
    /** The best slot of a night (dark, by Kp), or null without a dark slot. */
    fun bestIn(window: DarkWindow): AuroraSlot? =
        slots.filter { s -> overlaps(s.slot, window) }.maxByOrNull { it.slot.kp }

    private fun overlaps(slot: KpSlot, window: DarkWindow): Boolean {
        val start = window.start ?: return false
        val end = window.end ?: return false
        return slot.start.isBefore(end) && slot.end.isAfter(start)
    }
}

object AuroraForecaster {

    /**
     * North geomagnetic (dipole) pole from IGRF-14 for 2025.0. It wanders ~0.05° a year; a decade of
     * drift moves an observer's geomagnetic latitude by well under the precision of a Kp step, so it is
     * a constant and not a model.
     */
    internal const val POLE_LATITUDE = 80.8
    internal const val POLE_LONGITUDE = -72.8

    /**
     * Equatorward edge of the overhead oval in geomagnetic latitude: 67° at Kp 0, two degrees lower per
     * Kp step (the usual rule of thumb behind SWPC's Kp maps: Kp 9 reaches ~49°, as in May 2024 over
     * central Europe).
     */
    internal fun ovalEdge(kp: Double): Double = 67.0 - 2.0 * kp

    /**
     * How far equatorward of the edge the aurora's 100–300 km high top still clears the horizon:
     * about 6° of latitude, ~650 km.
     */
    internal const val HORIZON_REACH_DEGREES = 6.0

    fun geomagneticLatitude(latitude: Double, longitude: Double): Double {
        val phi = Math.toRadians(latitude)
        val phiP = Math.toRadians(POLE_LATITUDE)
        val dLambda = Math.toRadians(longitude - POLE_LONGITUDE)
        val s = sin(phi) * sin(phiP) + cos(phi) * cos(phiP) * cos(dLambda)
        return Math.toDegrees(asin(s.coerceIn(-1.0, 1.0)))
    }

    fun visibility(geomagneticLatitude: Double, kp: Double): AuroraVisibility {
        val m = abs(geomagneticLatitude)
        val edge = ovalEdge(kp)
        return when {
            m >= edge -> AuroraVisibility.OVERHEAD
            m >= edge - HORIZON_REACH_DEGREES -> AuroraVisibility.LOW_ON_HORIZON
            else -> AuroraVisibility.UNLIKELY
        }
    }

    /**
     * @param darkWindows the nights covered by [kp] (nautical darkness: an aurora shows long before
     * astronomical night).
     */
    fun outlook(
        latitude: Double,
        longitude: Double,
        kp: List<KpSlot>,
        darkWindows: List<DarkWindow>,
        series: WeatherSeries?,
    ): AuroraOutlook {
        val m = geomagneticLatitude(latitude, longitude)
        val slots = kp.map { slot ->
            val dark = darkWindows.any { w ->
                val s = w.start
                val e = w.end
                s != null && e != null && slot.start.isBefore(e) && slot.end.isAfter(s)
            }
            val cloud = series?.between(slot.start, slot.end)?.mapNotNull { it.cloudTotal?.div(100.0) }
                ?.takeIf { it.isNotEmpty() }?.average()
            AuroraSlot(slot, visibility(m, slot.kp), dark, cloud)
        }
        return AuroraOutlook(
            geomagneticLatitude = m,
            northern = m >= 0,
            kpForHorizon = ((67.0 - HORIZON_REACH_DEGREES - abs(m)) / 2.0).coerceAtLeast(0.0),
            kpForOverhead = ((67.0 - abs(m)) / 2.0).coerceAtLeast(0.0),
            slots = slots,
        )
    }
}
