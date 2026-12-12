package com.dazix.caelis.domain.map

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh

/**
 * Spherical Web Mercator on the unit square: x runs 0..1 west to east, y runs 0..1 **north to
 * south** (screen convention, the same as slippy-map tiles), so one projection serves the Compose
 * map now and a mapsforge raster later.
 *
 * Latitude is cut at [MAX_LATITUDE]: beyond it the projection leaves the square (y < 0), and the
 * poles are at infinity. The cut is what makes the world exactly square.
 */
object WebMercator {

    const val MAX_LATITUDE = 85.05112878

    fun x(lonDeg: Double): Double = (lonDeg + 180.0) / 360.0

    fun y(latDeg: Double): Double {
        val s = sin(Math.toRadians(latDeg.coerceIn(-MAX_LATITUDE, MAX_LATITUDE)))
        return (0.5 - ln((1.0 + s) / (1.0 - s)) / (4.0 * PI)).coerceIn(0.0, 1.0)
    }

    /** Not wrapped: the caller decides whether 1.2 means 1.2 or 0.2. */
    fun lon(x: Double): Double = x * 360.0 - 180.0

    fun lat(y: Double): Double =
        Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y.coerceIn(0.0, 1.0)))))
}

/** A point in degrees. */
data class GeoPoint(val lat: Double, val lon: Double)

/** A point in screen pixels, origin top left. */
data class ScreenPoint(val x: Double, val y: Double)

/**
 * The camera of a map: where the centre of the screen is, how far in, how big the screen is.
 * Immutable; every gesture returns a new one.
 *
 * Scale follows the 256 px tile convention (world side = 256 * 2^zoom px), which is what raster
 * tile sources and mapsforge use, so a later tile layer needs no conversion.
 *
 * [centerX] is the world fraction and is kept in 0..1 (wrapped), [centerY] is clamped so the
 * viewport never shows beyond [WebMercator.MAX_LATITUDE]: past it there is no map, only void.
 */
class MapViewport private constructor(
    val centerX: Double,
    val centerY: Double,
    val zoom: Double,
    val widthPx: Double,
    val heightPx: Double,
) {
    val worldSizePx: Double get() = TILE_PX * 2.0.pow(zoom)

    val center: GeoPoint get() = GeoPoint(WebMercator.lat(centerY), WebMercator.lon(centerX))

    /** [lon] is wrapped to the copy of the world nearest the centre, so a pan across 180° has no seam. */
    fun project(lat: Double, lon: Double): ScreenPoint {
        val dx = wrapDelta(WebMercator.x(lon) - centerX)
        val dy = WebMercator.y(lat) - centerY
        return ScreenPoint(widthPx / 2.0 + dx * worldSizePx, heightPx / 2.0 + dy * worldSizePx)
    }

    /** The geographic point under a screen pixel; longitude is wrapped into -180..180. */
    fun unproject(px: Double, py: Double): GeoPoint {
        val x = centerX + (px - widthPx / 2.0) / worldSizePx
        val y = centerY + (py - heightPx / 2.0) / worldSizePx
        return GeoPoint(WebMercator.lat(y), wrapLon(WebMercator.lon(x)))
    }

    /** Dragging the map by ([dxPx], [dyPx]) moves the content with the finger, so the centre goes the other way. */
    fun pan(dxPx: Double, dyPx: Double): MapViewport =
        of(centerX - dxPx / worldSizePx, centerY - dyPx / worldSizePx, zoom, widthPx, heightPx)

    /**
     * Zooms by [deltaZoom] keeping the geographic point under ([focalPx], [focalPy]) where it is,
     * which is what a pinch is expected to do.
     */
    fun zoomAbout(deltaZoom: Double, focalPx: Double, focalPy: Double): MapViewport {
        val newZoom = (zoom + deltaZoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val newWorld = TILE_PX * 2.0.pow(newZoom)
        val fx = centerX + (focalPx - widthPx / 2.0) / worldSizePx
        val fy = centerY + (focalPy - heightPx / 2.0) / worldSizePx
        return of(
            fx - (focalPx - widthPx / 2.0) / newWorld,
            fy - (focalPy - heightPx / 2.0) / newWorld,
            newZoom, widthPx, heightPx,
        )
    }

    fun withSize(widthPx: Double, heightPx: Double): MapViewport =
        of(centerX, centerY, zoom, widthPx, heightPx)

    fun withZoom(zoom: Double): MapViewport = of(centerX, centerY, zoom, widthPx, heightPx)

    fun centeredOn(lat: Double, lon: Double): MapViewport =
        of(WebMercator.x(lon), WebMercator.y(lat), zoom, widthPx, heightPx)

    companion object {
        const val TILE_PX = 256.0
        const val MIN_ZOOM = 0.0
        const val MAX_ZOOM = 22.0

        fun of(
            centerX: Double,
            centerY: Double,
            zoom: Double,
            widthPx: Double,
            heightPx: Double,
        ): MapViewport {
            require(widthPx > 0.0 && heightPx > 0.0) { "viewport size must be positive" }
            val z = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
            val world = TILE_PX * 2.0.pow(z)
            val halfH = heightPx / 2.0 / world
            // A world shorter than the screen (zoomed far out) cannot be kept in view at both edges:
            // it is centred instead of being allowed to slide off, which would show void above 85°.
            val cy = if (halfH >= 0.5) 0.5 else centerY.coerceIn(halfH, 1.0 - halfH)
            return MapViewport(centerX - floor(centerX), cy, z, widthPx, heightPx)
        }

        fun ofGeo(lat: Double, lon: Double, zoom: Double, widthPx: Double, heightPx: Double): MapViewport =
            of(WebMercator.x(lon), WebMercator.y(lat), zoom, widthPx, heightPx)

        /** The smallest-magnitude equivalent of a world-x difference, in -0.5..0.5. */
        internal fun wrapDelta(d: Double): Double = d - floor(d + 0.5)

        /** Longitude wrapped into [-180, 180). */
        fun wrapLon(lon: Double): Double = lon - floor((lon + 180.0) / 360.0) * 360.0
    }
}
