package com.dazix.caelis.domain.horizon

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** How far a point is from a 1° tile. */
object TileDistance {

    const val EARTH_RADIUS_KM = 6371.0088

    /**
     * Great-circle distance from [lat] / [lon] in degrees to the nearest point of the tile's rectangle,
     * 0 inside it. Candidates: the point clamped into the rectangle (right when it lies inside the
     * latitude/longitude span), the foot of the perpendicular on each meridian edge, the
     * four corners, and the pole when the rectangle touches one (every tile of that row
     * contains it, whatever its longitude). Parallel edges are not searched beyond their
     * corners: a one-degree arc of a parallel bends too little to matter at 5 km steps.
     */
    fun toTileKm(lat: Double, lon: Double, key: DemTileKey): Double {
        val cLat = Math.toRadians(lat)
        val cLon = Math.toRadians(lon)
        val south = Math.toRadians(key.latSouth.toDouble())
        val north = Math.toRadians(key.latSouth + 1.0)
        val west = Math.toRadians(key.lonWest.toDouble())
        val east = Math.toRadians(key.lonWest + 1.0)

        var best = Double.MAX_VALUE
        fun consider(lat: Double, lon: Double) {
            best = min(best, angleBetween(cLat, cLon, lat, lon))
        }

        // Longitude of the point relative to the tile, as the shortest signed way round.
        val mid = (west + east) / 2.0
        val rel = wrapRad(cLon - mid)
        val half = (east - west) / 2.0
        if (abs(rel) <= half) {
            consider(cLat.coerceIn(south, north), cLon)
        } else {
            // The nearer meridian edge, and the foot of the perpendicular on it.
            val edgeLon = if (rel > 0) east else west
            val dLon = wrapRad(cLon - edgeLon)
            if (abs(dLon) < PI / 2.0) {
                val foot = atan(tan(cLat) / cos(dLon))
                consider(foot.coerceIn(south, north), edgeLon)
            }
            consider(south, edgeLon)
            consider(north, edgeLon)
            // Parallel edges inside the span are covered by the in-span branch above.
        }
        if (key.latSouth == 89) consider(PI / 2.0, 0.0)
        if (key.latSouth == -90) consider(-PI / 2.0, 0.0)
        return best * EARTH_RADIUS_KM
    }

    private fun angleBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val s = sin((lat2 - lat1) / 2.0)
        val t = sin((lon2 - lon1) / 2.0)
        val a = s * s + cos(lat1) * cos(lat2) * t * t
        return 2.0 * asin(min(1.0, sqrt(a)))
    }

    private fun wrapRad(a: Double): Double = a - floor((a + PI) / (2 * PI)) * 2 * PI
}
