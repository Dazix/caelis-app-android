package com.dazix.caelis.domain.map

import com.dazix.caelis.domain.horizon.DemTileKey
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Every threshold and yes/no decision of the offline-terrain map that does not need a finger or a
 * canvas, so a JVM test pins it. The composable only measures (pixels, density, time) and asks.
 */
object MapGesturePolicy {

    /** A tile narrower than this on screen is not a fair touch target (the 48 dp rule, with the grid's own gap). */
    const val MIN_TILE_DP = 32.0

    /** A press that moves less than this is a tap, not the start of a pan. */
    const val TAP_SLOP_DP = 8.0

    /** How far from the drawn handle a press still grabs it; 28 dp each way is a 56 dp target. */
    const val HANDLE_HIT_DP = 28.0

    const val LONG_PRESS_MS = 400L

    /** Width of the side zones where the system back gesture starts; the AR screens use the same 28 dp. */
    const val SYSTEM_EDGE_DP = 28.0

    /**
     * The map is a picker for 1 degree squares: past 11 a tile is over 1400 px wide and the 1:10m
     * data has nothing more to show. Below 2 the world is smaller than a phone is wide.
     */
    const val MIN_ZOOM = 2.0
    const val MAX_ZOOM = 11.0

    /** Zoom from which the fine (1:10m) level is drawn instead of the 1:50m one. */
    const val FINE_LOD_ZOOM = 4.0

    /** Width in pixels of a 1 degree tile at [zoom]; its height is never smaller (Mercator stretches towards the poles). */
    fun tileSizePx(zoom: Double): Double = MapViewport.TILE_PX * 2.0.pow(zoom) / 360.0

    fun tilesSelectable(zoom: Double, density: Double): Boolean =
        tileSizePx(zoom) >= MIN_TILE_DP * density

    /** The 1 degree grid is drawn from the zoom at which tiles can be picked. */
    fun gridVisible(zoom: Double, density: Double): Boolean = tilesSelectable(zoom, density)

    /** The "zoom in" hint belongs to the tile style only: the circle is placed by a tap at any zoom. */
    fun showZoomInHint(style: SelectionStyle, zoom: Double, density: Double): Boolean =
        style == SelectionStyle.TILES && !tilesSelectable(zoom, density)

    fun lodFor(zoom: Double): BasemapLod =
        if (zoom >= FINE_LOD_ZOOM) BasemapLod.FINE else BasemapLod.COARSE

    /**
     * Least populous rank of a city that is named at [zoom] (rank 0 is the biggest). Names are what
     * crowds the map first, so they are thinned by the zoom and, on top, by `PlaceLabelDeclutter`.
     */
    fun maxPlaceRank(zoom: Double): Int = when {
        zoom < 3.0 -> 0
        zoom < 4.5 -> 1
        zoom < 6.0 -> 2
        zoom < 7.5 -> 3
        else -> 4
    }

    fun isTap(movedPx: Double, slopPx: Double): Boolean = movedPx <= slopPx

    fun hitsHandle(distancePx: Double, handlePx: Double): Boolean = distancePx <= handlePx

    /**
     * Whether the handle is far enough from the centre to be grabbed. At a low zoom the whole circle is
     * a few pixels wide, its handle's hit zone covers the centre and every press near the circle became
     * a radius drag that swallowed the pan and the tap; there the handle is not offered by touch.
     */
    fun handleSeparable(reachPx: Double, handlePx: Double): Boolean = reachPx > 2 * handlePx

    /** Zoom change of a pinch: one doubling of the finger distance is one zoom step. */
    fun pinchZoomDelta(previousSpan: Double, span: Double): Double {
        if (previousSpan <= 0.0 || span <= 0.0) return 0.0
        return ln(span / previousSpan) / ln(2.0)
    }

    /** [deltaZoom] cut so that [zoom] stays within [MIN_ZOOM]..[MAX_ZOOM]. */
    fun clampZoomDelta(zoom: Double, deltaZoom: Double): Double =
        (zoom + deltaZoom).coerceIn(MIN_ZOOM, MAX_ZOOM) - zoom

    /** Screen pixels per kilometre at [lat]: Mercator scale, so it grows towards the poles. */
    fun pxPerKm(lat: Double, zoom: Double): Double {
        val worldKm = 2.0 * Math.PI * TileSelection.EARTH_RADIUS_KM
        return MapViewport.TILE_PX * 2.0.pow(zoom) / (worldKm * cos(Math.toRadians(lat)))
    }

    /** The radius a handle dragged to [distancePx] from the centre stands for, snapped to the editor's steps. */
    fun radiusForHandleDistance(distancePx: Double, lat: Double, zoom: Double): Int =
        TileSelection.Circle.snapRadius(distancePx / pxPerKm(lat, zoom))

    /**
     * The tile under a geographic point, or null when it lies where the map has no tile to pick:
     * the projection stops at 85.05 deg, and a tile that sticks out past it is cut off on screen.
     */
    fun tileAt(lat: Double, lon: Double): DemTileKey? {
        val row = floor(lat).toInt()
        if (row < -MAX_ROW || row > MAX_ROW - 1) return null
        return DemTileKey(row, floor(MapViewport.wrapLon(lon)).toInt().coerceIn(-180, 179))
    }

    private const val MAX_ROW = 85

    fun distance(x1: Double, y1: Double, x2: Double, y2: Double): Double {
        val dx = x1 - x2
        val dy = y1 - y2
        return sqrt(dx * dx + dy * dy)
    }

}

/** A tile's rectangle on screen. */
data class TileRect(val left: Double, val top: Double, val width: Double, val height: Double)

/** Screen positions of the 1 degree grid lines: [xs] are meridians, [ys] parallels. */
data class GridLines(val xs: List<Double>, val ys: List<Double>)

object TileGrid {

    /** Where the integer-degree lines of the grid fall on screen, cut at the projection's limit. */
    fun lines(viewport: MapViewport): GridLines {
        val spanDeg = viewport.widthPx / viewport.worldSizePx * 360.0
        val centerLon = viewport.center.lon
        val firstLon = floor(centerLon - spanDeg / 2.0).toInt()
        val xs = ArrayList<Double>()
        for (i in 0..(floor(spanDeg).toInt() + 2)) {
            val lon = firstLon + i
            xs += viewport.widthPx / 2.0 + (lon - centerLon) / 360.0 * viewport.worldSizePx
        }
        val top = viewport.unproject(0.0, 0.0).lat
        val bottom = viewport.unproject(0.0, viewport.heightPx).lat
        val ys = ArrayList<Double>()
        for (lat in floor(bottom).toInt().coerceAtLeast(-85)..floor(top).toInt().plus(1).coerceAtMost(85)) {
            ys += viewport.project(lat.toDouble(), centerLon).y
        }
        return GridLines(xs, ys)
    }

    /**
     * The rectangle of [key] on screen. The right edge is the left plus one degree of world width,
     * not the projection of lon + 1: with the view centred on 180 deg the second would land a whole
     * world away and give a rectangle of zero width.
     */
    fun rect(viewport: MapViewport, key: DemTileKey): TileRect {
        val topLeft = viewport.project((key.latSouth + 1).toDouble(), key.lonWest.toDouble())
        val bottom = viewport.project(key.latSouth.toDouble(), key.lonWest.toDouble())
        return TileRect(
            left = topLeft.x,
            top = topLeft.y,
            width = viewport.worldSizePx / 360.0,
            height = bottom.y - topLeft.y,
        )
    }

    /**
     * Every tile whose rectangle touches the screen, at most [limit] of them (the grid is only drawn
     * where tiles are big enough to pick, which is a few dozen). Longitudes wrap, so a view across
     * 180 deg lists both sides.
     */
    fun visible(viewport: MapViewport, limit: Int = 4000): List<DemTileKey> {
        val topLeft = viewport.unproject(0.0, 0.0)
        val bottomRight = viewport.unproject(viewport.widthPx, viewport.heightPx)
        val rowTo = floor(topLeft.lat).toInt().coerceIn(-85, 84)
        val rowFrom = floor(bottomRight.lat).toInt().coerceIn(-85, 84)
        val spanDeg = viewport.widthPx / viewport.worldSizePx * 360.0
        val startLon = floor(viewport.center.lon - spanDeg / 2.0).toInt()
        val count = (floor(spanDeg).toInt() + 2).coerceAtMost(360)

        val result = ArrayList<DemTileKey>()
        for (row in rowTo downTo rowFrom) {
            for (i in 0 until count) {
                if (result.size >= limit) return result
                val lon = ((startLon + i + 180) % 360 + 360) % 360 - 180
                result += DemTileKey(row, lon)
            }
        }
        return result
    }
}
