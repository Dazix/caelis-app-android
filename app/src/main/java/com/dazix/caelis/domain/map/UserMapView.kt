package com.dazix.caelis.domain.map

import kotlin.math.log2
import kotlin.math.pow

/** Where the picker draws its map from. */
enum class MapSource(val key: String) {
    BUILT_IN("built_in"),
    USER_MAPS("user_maps");

    companion object {
        /** An unknown or absent stored value is the built-in map, which always exists. */
        fun fromKey(key: String?): MapSource = entries.firstOrNull { it.key == key } ?: BUILT_IN
    }
}

object MapSourcePolicy {

    /**
     * The "Built-in | My maps" switch is offered only when at least one listed file can be read now.
     * A list of files that are all unavailable would put "My maps" on a screen that has nothing to
     * show; the list on the previous screen says why each one is unavailable.
     */
    fun switchVisible(availableFiles: Int): Boolean = availableFiles > 0

    /**
     * What is drawn: the remembered [chosen] source, unless it is "My maps" and no file is readable
     * (the file was moved, the grant lost). The remembered choice itself is left alone, so the screen
     * returns to the user's maps once the file is back.
     */
    fun effective(chosen: MapSource, availableFiles: Int): MapSource =
        if (chosen == MapSource.USER_MAPS && availableFiles > 0) MapSource.USER_MAPS else MapSource.BUILT_IN
}

/**
 * The arithmetic between [MapViewport] (Compose, world = 256 px * 2^zoom) and mapsforge's
 * `MapViewPosition` (world = tileSize * scaleFactor, where the tile size is the display's
 * `DisplayModel.tileSize`: 256 times the device density, not 256). Both are Web Mercator, so the
 * centre carries over unchanged and only the scale needs converting. The tile size is a parameter,
 * read from the live `DisplayModel`, because the library rounds it and an assumed density would put
 * the overlay a few pixels off at the edges of the screen.
 */
object MapsforgeSync {

    /** mapsforge's own largest zoom level; the view is told to allow it, the default is lower. */
    const val MAX_ZOOM_LEVEL = 24

    /**
     * Below this the files have nothing to draw (map files carry detail from about zoom 8, and the
     * library would render empty tiles for a whole country at once); the built-in map stands alone.
     */
    const val MIN_ZOOM = 5.0

    /** The `scaleFactor` of mapsforge that makes its world exactly as large as the viewport's at [zoom]. */
    fun scaleFactor(zoom: Double, tilePx: Int): Double {
        require(tilePx > 0) { "tile size must be positive" }
        return 2.0.pow(zoom) * MapViewport.TILE_PX / tilePx
    }

    /** Inverse of [scaleFactor]. */
    fun zoomOf(scaleFactor: Double, tilePx: Int): Double {
        require(tilePx > 0 && scaleFactor > 0.0) { "tile size and scale must be positive" }
        return log2(scaleFactor * tilePx / MapViewport.TILE_PX)
    }

    /**
     * Whether the library can show this zoom at all: its scale is limited to zoom levels
     * 0..[MAX_ZOOM_LEVEL] (a scale of 1 is one tile for the world), and the picture is pointless far out.
     * Outside it the view is hidden rather than clamped, because a clamped scale is a map that no
     * longer lines up with the overlay.
     */
    fun canShow(zoom: Double, tilePx: Int): Boolean {
        if (zoom < MIN_ZOOM) return false
        val scale = scaleFactor(zoom, tilePx)
        return scale >= 1.0 && scale <= 2.0.pow(MAX_ZOOM_LEVEL)
    }
}

/** What the picker says about the map files' coverage for the current view. */
object UserMapCoveragePolicy {

    /**
     * True when the centre of the view is outside every file: the user is looking at the built-in map
     * only and is told why. No coverage at all (nothing readable) is not "outside": there is a
     * separate message for that.
     */
    fun centreOutside(coverage: MapCoverage?, centre: GeoPoint): Boolean =
        coverage != null && !coverage.contains(centre.lat, centre.lon)

    /**
     * The corners of the coverage box in the order they are drawn (clockwise from north-west), or null
     * when there is nothing sensible to outline.
     */
    fun outline(coverage: MapCoverage?): List<GeoPoint>? {
        val c = coverage?.takeIf { it.isValid } ?: return null
        return listOf(
            GeoPoint(c.maxLat, c.minLon),
            GeoPoint(c.maxLat, c.maxLon),
            GeoPoint(c.minLat, c.maxLon),
            GeoPoint(c.minLat, c.minLon),
        )
    }
}
