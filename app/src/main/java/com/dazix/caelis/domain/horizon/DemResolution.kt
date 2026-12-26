package com.dazix.caelis.domain.horizon

/** How densely a tile is sampled; [path] is its directory on the app's own tile host. */
enum class DemResolution(val side: Int, val path: String) {
    /** 1 arcsecond, about 30 m. What Skadi has, and the only kind an offline region may hold. */
    FULL(3601, "1s"),

    /** 3 arcseconds, about 90 m: every third post of [FULL]. */
    COARSE(1201, "3s"),
    ;

    /** Length of the decompressed grid. */
    val gridBytes: Long get() = side.toLong() * side * 2L
}

/** A tile and the least resolution that is good enough for what it is wanted for. */
data class DemTileRequest(val key: DemTileKey, val resolution: DemResolution)

object DemResolutionPolicy {

    /**
     * Terrain closer than this needs every post. Measured 2026-12-06 on six places against a skyline
     * made of 1 arcsecond tiles only: with 10 km the largest error was 0.024 degrees (half a pixel on
     * a Pixel 7 Pro), with the observer's own tile alone in full it was 0.26 degrees.
     */
    const val FULL_WITHIN_KM = 10.0

    /** What a skyline seen from [lat] / [lon] needs of each of [keys]. Not [compact]: Skadi, full only. */
    fun requests(lat: Double, lon: Double, keys: List<DemTileKey>, compact: Boolean): List<DemTileRequest> =
        keys.map { key ->
            val far = compact && TileDistance.toTileKm(lat, lon, key) > FULL_WITHIN_KM
            DemTileRequest(key, if (far) DemResolution.COARSE else DemResolution.FULL)
        }
}
