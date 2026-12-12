package com.dazix.caelis.domain.map

import com.dazix.caelis.domain.horizon.HgtTile

/**
 * What the confirm dialog before an offline download says and allows. Pure: the numbers come from the
 * downloader (HEAD lengths, tile counts) and from the file system (free bytes).
 */
data class DownloadConfirm(
    val tileCount: Int,
    /** Tiles that must cross the network (not in `dem_offline/`, not in the cache). */
    val networkTileCount: Int,
    val networkBytes: Long,
    /** True when [networkBytes] is the average estimate, not the sum of announced lengths: shown with "≈". */
    val approximate: Boolean,
    /** What the new tiles will occupy in `dem_offline/`, which Android never reclaims. */
    val diskBytes: Long,
    val freeBytes: Long,
    val fits: Boolean,
    /** A download of a gigabyte or more: the dialog says so louder. */
    val strongWarning: Boolean,
)

object DownloadConfirmPolicy {

    const val STRONG_WARNING_BYTES = 1L shl 30

    /** Left free on purpose: a full disk breaks more than the terrain. */
    const val DISK_RESERVE_BYTES = 100L * 1024L * 1024L

    /**
     * One HEAD request per tile is a round trip each; past this many the dialog would sit on
     * "checking" for a minute, so it shows the estimate marked "≈" instead of an exact sum.
     */
    const val EXACT_SIZE_MAX_TILES = 60

    fun wantsExactLength(networkTileCount: Int): Boolean =
        networkTileCount in 1..EXACT_SIZE_MAX_TILES

    /**
     * @param exactBytes the summed announced lengths, or null when the check was skipped or failed
     * @param missingOfflineCount tiles that will be written to `dem_offline/`
     */
    fun build(
        tileCount: Int,
        networkTileCount: Int,
        estimatedNetworkBytes: Long,
        exactBytes: Long?,
        missingOfflineCount: Int,
        freeBytes: Long,
    ): DownloadConfirm {
        val approximate = exactBytes == null && networkTileCount > 0
        val network = exactBytes ?: estimatedNetworkBytes
        val disk = missingOfflineCount.toLong() * HgtTile.MAX_GRID_BYTES
        return DownloadConfirm(
            tileCount = tileCount,
            networkTileCount = networkTileCount,
            networkBytes = network,
            approximate = approximate,
            diskBytes = disk,
            freeBytes = freeBytes,
            fits = disk + DISK_RESERVE_BYTES <= freeBytes,
            strongWarning = network >= STRONG_WARNING_BYTES,
        )
    }
}
