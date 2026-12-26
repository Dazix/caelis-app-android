package com.dazix.caelis.domain.map

import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.HgtTile
import com.dazix.caelis.domain.horizon.TileDistance
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/** What the user marked on the map to be kept offline: a circle or a hand-picked set of tiles. */
sealed interface TileSelection {
    fun tiles(): Set<DemTileKey>

    /**
     * A circle around a point. [tiles] returns only tiles the circle really touches; the covering
     * box of the circle would add four corner tiles that lie out of reach (about a fifth of a
     * 200 km selection), downloaded for nothing.
     */
    data class Circle(val lat: Double, val lon: Double, val radiusKm: Int) : TileSelection {
        init {
            require(lat in -90.0..90.0) { "lat out of range: $lat" }
            require(radiusKm in MIN_RADIUS_KM..MAX_RADIUS_KM && radiusKm % RADIUS_STEP_KM == 0) {
                "radiusKm must be $MIN_RADIUS_KM..$MAX_RADIUS_KM in steps of $RADIUS_STEP_KM, got $radiusKm"
            }
        }

        override fun tiles(): Set<DemTileKey> {
            val angular = radiusKm / EARTH_RADIUS_KM
            val cLat = Math.toRadians(lat)
            val poleReached = angular >= PI / 2.0 - abs(cLat)

            val dLatDeg = Math.toDegrees(angular)
            val rowFrom = floor(lat - dLatDeg).toInt().coerceIn(-90, 89)
            val rowTo = floor(lat + dLatDeg).toInt().coerceIn(-90, 89)

            // Longitude half-width of the circle; once a pole lies inside it, every meridian does.
            val allLongitudes = poleReached
            val dLonDeg = if (allLongitudes) 180.0 else Math.toDegrees(asin(sin(angular) / cos(cLat)))
            val colFrom = floor(MapViewport.wrapLon(lon) - dLonDeg).toInt()
            val colTo = floor(MapViewport.wrapLon(lon) + dLonDeg).toInt()
            val colCount = if (allLongitudes) 360 else min(360, colTo - colFrom + 1)

            val result = LinkedHashSet<DemTileKey>()
            for (row in rowTo downTo rowFrom) {
                for (i in 0 until colCount) {
                    var col = colFrom + i
                    col = ((col + 180) % 360 + 360) % 360 - 180
                    val key = DemTileKey(row, col)
                    if (TileDistance.toTileKm(lat, lon, key) <= radiusKm) result += key
                }
            }
            return result
        }

        fun toTiles(): Tiles = Tiles(tiles())

        companion object {
            const val MIN_RADIUS_KM = 10
            const val MAX_RADIUS_KM = 200
            const val RADIUS_STEP_KM = 5

            fun snapRadius(km: Double): Int =
                ((Math.round(km / RADIUS_STEP_KM)) * RADIUS_STEP_KM).toInt()
                    .coerceIn(MIN_RADIUS_KM, MAX_RADIUS_KM)
        }
    }

    /** A hand-picked set of tiles. */
    data class Tiles(val keys: Set<DemTileKey>) : TileSelection {
        override fun tiles(): Set<DemTileKey> = keys

        fun toggle(key: DemTileKey): Tiles = Tiles(if (key in keys) keys - key else keys + key)

        /** Brush stroke: the first tile of a drag decides add or remove, every later one follows it. */
        fun paint(key: DemTileKey, adding: Boolean): Tiles = when {
            adding && key !in keys -> Tiles(keys + key)
            !adding && key in keys -> Tiles(keys - key)
            else -> this
        }
    }

    companion object {
        const val EARTH_RADIUS_KM = TileDistance.EARTH_RADIUS_KM
    }
}

enum class SelectionStyle { CIRCLE, TILES }

/**
 * The editor's state across a switch of style. The circle is never overwritten by tile edits, so
 * switching back restores it; the tile set is seeded from the circle on the first switch only,
 * so later circle changes do not wipe hand-made edits.
 */
data class SelectionState(
    val style: SelectionStyle,
    val circle: TileSelection.Circle,
    val tiles: TileSelection.Tiles? = null,
    val tilesSeeded: Boolean = false,
) {
    fun selected(): Set<DemTileKey> = when (style) {
        SelectionStyle.CIRCLE -> circle.tiles()
        SelectionStyle.TILES -> tiles?.keys ?: emptySet()
    }

    fun withStyle(newStyle: SelectionStyle): SelectionState {
        if (newStyle == SelectionStyle.TILES && !tilesSeeded) {
            return copy(style = newStyle, tiles = circle.toTiles(), tilesSeeded = true)
        }
        return copy(style = newStyle)
    }

    fun withCircle(newCircle: TileSelection.Circle): SelectionState = copy(circle = newCircle)

    fun toggle(key: DemTileKey): SelectionState = editTiles { it.toggle(key) }

    fun paint(key: DemTileKey, adding: Boolean): SelectionState = editTiles { it.paint(key, adding) }

    private fun editTiles(edit: (TileSelection.Tiles) -> TileSelection.Tiles): SelectionState {
        val base = tiles ?: circle.toTiles()
        return copy(tiles = edit(base), tilesSeeded = true)
    }
}

/**
 * What the confirm dialog says. [networkBytes] is approximate (compressed size varies per tile),
 * [diskBytes] is what the offline folder will hold, which Android never reclaims.
 */
data class OfflineEstimate(
    val tileCount: Int,
    val missingCount: Int,
    val networkBytes: Long,
    val diskBytes: Long,
)

object OfflineEstimator {
    /**
     * @param inOffline already in `dem_offline/`, costs nothing more
     * @param inCache in the reclaimable cache: promoted by copy, so no network, but disk is used
     * @param avgCompressedBytes typical download size of one tile
     * @param offlineSize the real size of a tile already offline
     */
    fun estimate(
        tiles: Set<DemTileKey>,
        inOffline: (DemTileKey) -> Boolean,
        inCache: (DemTileKey) -> Boolean,
        avgCompressedBytes: Long,
        offlineSize: (DemTileKey) -> Long,
    ): OfflineEstimate {
        var missing = 0
        var network = 0L
        var disk = 0L
        for (key in tiles) {
            if (inOffline(key)) {
                disk += offlineSize(key)
            } else {
                missing++
                disk += HgtTile.MAX_GRID_BYTES
                if (!inCache(key)) network += avgCompressedBytes
            }
        }
        return OfflineEstimate(tiles.size, missing, network, disk)
    }

    /**
     * The same estimate from snapshots of the tile keys on the device. The map picker and the Offline
     * terrain form both go through this, so the same selection cannot read "30 MB to download" on one
     * and "all already on the device" on the other (it did, when the map ignored `cacheDir/dem`).
     */
    fun estimate(
        tiles: Set<DemTileKey>,
        offlineKeys: Set<DemTileKey>,
        cachedKeys: Set<DemTileKey>,
        avgCompressedBytes: Long,
        offlineSize: (DemTileKey) -> Long,
    ): OfflineEstimate = estimate(
        tiles = tiles,
        inOffline = { it in offlineKeys },
        inCache = { it in cachedKeys },
        avgCompressedBytes = avgCompressedBytes,
        offlineSize = offlineSize,
    )
}
