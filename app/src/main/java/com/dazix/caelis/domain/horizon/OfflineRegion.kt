package com.dazix.caelis.domain.horizon

/**
 * A user-defined named geographic region pre-downloaded for offline terrain horizon calculations.
 *
 * Stored in permanent app files (`filesDir/dem_offline/`) so that the Android cache manager will
 * never delete them under storage pressure. Overlapping regions share physical `.hgt` files to
 * guarantee zero data duplication on disk.
 *
 * [requiredTiles] is authoritative: it is what was downloaded, and deleting a region counts the other
 * regions' tiles from it. The [shape] only says how the user chose them, so an old region is never
 * recomputed from its circle (a later change of the tile rule would otherwise make it claim or
 * release tiles it never held).
 *
 * @param id Unique identifier (UUID).
 * @param name User-visible label, e.g. "Senja - Norsko".
 * @param shape How the region was chosen.
 * @param requiredTiles List of 1°×1° DEM tile keys the region holds.
 * @param totalSizeBytes Total byte size of the required tiles on disk.
 * @param createdAtMs Timestamp when the offline region was saved.
 */
data class OfflineRegion(
    val id: String,
    val name: String,
    val shape: Shape,
    val requiredTiles: List<DemTileKey>,
    val totalSizeBytes: Long,
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    /**
     * Deliberately not `TileSelection.Circle`: that one validates the editor's radius range and step,
     * and a stored region must read back whatever radius it was saved with.
     */
    sealed interface Shape {
        /** A circle around a point. */
        data class Circle(val lat: Double, val lon: Double, val radiusKm: Int) : Shape

        /** A hand-picked set of tiles: no centre or radius exists, the list shows the tile count. */
        data object TileSet : Shape
    }
}
