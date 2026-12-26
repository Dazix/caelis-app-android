package com.dazix.caelis.data.horizon

import android.content.Context
import android.util.Log
import com.dazix.caelis.domain.horizon.DemResolution
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.DemTileRequest
import com.dazix.caelis.domain.horizon.HgtTile
import com.dazix.caelis.domain.horizon.OfflineRegion
import com.dazix.caelis.domain.map.OfflineEstimator
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** State of an offline terrain region download. */
sealed interface OfflineDownloadState {
    data object Idle : OfflineDownloadState

    data class Downloading(
        val regionName: String,
        val currentTile: DemTileKey,
        val tileIndex: Int,
        val totalTiles: Int,
        val tileProgress: Float,
        val overallProgress: Float,
    ) : OfflineDownloadState

    data class Success(val region: OfflineRegion) : OfflineDownloadState

    data class Failed(val error: String, val cause: Throwable? = null) : OfflineDownloadState
}

/** Pre-computed storage and network requirements for a requested region. */
data class DownloadEstimate(
    val requiredTiles: List<DemTileKey>,
    val missingFromOffline: List<DemTileKey>,
    val promoteFromCache: List<DemTileKey>,
    val needNetworkDownload: List<DemTileKey>,
    val estimatedTotalBytes: Long,
    val estimatedNetworkBytes: Long,
)

/**
 * Orchestrates smart offline terrain tile fetching and persistence.
 *
 * Checks storage layers in order:
 * 1. `filesDir/dem_offline/` -> Skip download if present.
 * 2. `cacheDir/dem/` -> Gracefully promote (move/copy) to `dem_offline/` to save network bandwidth.
 * 3. Network -> Fetch decompressed tile stream via [DemTileSource] directly into `dem_offline/`.
 */
class OfflineTerrainDownloader(
    context: Context,
    private val regionRepository: OfflineRegionRepository,
    private val tileCache: DemTileCache,
    downloader: DemTileDownloader,
    // The user started this download on purpose, so no Wi-Fi-only policy here; consent is still the downloader's.
    private val landmarks: LandmarkSource = LandmarkSource(LandmarkTileCache(context), downloader, mayDownload = { true }),
    private val source: DemTileSource = DemTileSource(downloader) { false },
) {

    private val offlineDirectory = File(context.filesDir, OfflineRegionRepository.OFFLINE_DIR_NAME)
    private val cacheDirectory = File(context.cacheDir, "dem")

    private val _state = MutableStateFlow<OfflineDownloadState>(OfflineDownloadState.Idle)
    val state: StateFlow<OfflineDownloadState> = _state.asStateFlow()

    private var activeJob: Job? = null

    /**
     * Estimates tile counts and network requirements for a prospective region without downloading.
     */
    fun estimate(tiles: Collection<DemTileKey>): DownloadEstimate {
        val required = tiles.toList()
        val missingFromOffline = required.filterNot { regionRepository.hasOfflineTile(it) }
        val promoteFromCache = missingFromOffline.filter { isCached(it) }
        val needNetwork = missingFromOffline.filterNot { promoteFromCache.contains(it) }

        // The sizes come from the same pure function the map's confirm dialog is tested against.
        val numbers = OfflineEstimator.estimate(
            tiles = required.toSet(),
            inOffline = { regionRepository.hasOfflineTile(it) },
            inCache = { isCached(it) },
            avgCompressedBytes = AVERAGE_COMPRESSED_TILE_BYTES,
            offlineSize = { regionRepository.fileFor(it).length() },
        )

        return DownloadEstimate(
            requiredTiles = required,
            missingFromOffline = missingFromOffline,
            promoteFromCache = promoteFromCache,
            needNetworkDownload = needNetwork,
            estimatedTotalBytes = numbers.diskBytes,
            estimatedNetworkBytes = numbers.networkBytes,
        )
    }

    /**
     * The exact compressed download size of the tiles in [tiles] that need the network, from one HEAD
     * request each (consent is asked per call by [DemTileDownloader]). Null when any
     * tile's server gives no length: the caller then shows the average estimate marked "≈" instead of
     * a sum with a hole in it. Errors (no consent, server status, no connection) propagate.
     */
    suspend fun exactLength(tiles: Collection<DemTileKey>): Long? = withContext(Dispatchers.IO) {
        var total = 0L
        var hostDown = false
        for (key in tiles) {
            if (regionRepository.hasOfflineTile(key) || isCached(key)) continue
            val offer = locate(listOf(key), wantSizes = true, skipHost = hostDown).single()
            if (offer.provisional) hostDown = true
            if (offer.bytes == DemTileDownloader.UNKNOWN_LENGTH) return@withContext null
            total += offer.bytes
        }
        total
    }

    /**
     * Where [tiles] will come from. Full ones only: an offline region serves an observer standing
     * anywhere in it, and has to do so with no connection.
     */
    private suspend fun locate(tiles: List<DemTileKey>, wantSizes: Boolean, skipHost: Boolean = false): List<DemTileOffer> =
        source.locate(tiles.map { DemTileRequest(it, DemResolution.FULL) }, wantSizes, skipHost)

    /** The tiles in `cacheDir/dem` that are whole enough to promote; a file listing, so off the main thread. */
    fun cachedTileKeys(): Set<DemTileKey> {
        val files = cacheDirectory.listFiles() ?: return emptySet()
        val keys = HashSet<DemTileKey>()
        for (file in files) {
            if (!file.isFile || file.length() <= 0) continue
            val key = DemTileKey.parse(file.name) ?: continue
            // A name like N50E014.hgt.part parses too once its suffix is stripped; only the final name counts.
            if (file.name == key.fileName) keys += key
        }
        return keys
    }

    private fun isCached(key: DemTileKey): Boolean {
        val cacheFile = File(cacheDirectory, key.fileName)
        return cacheFile.isFile && cacheFile.length() > 0
    }

    /**
     * Downloads and stores [tiles] for the region [name]. [tiles] is what the user chose and what
     * the saved region will hold; the [shape] is only remembered with it.
     */
    suspend fun downloadRegion(
        name: String,
        shape: OfflineRegion.Shape,
        tiles: List<DemTileKey>,
    ): Result<OfflineRegion> = withContext(Dispatchers.IO) {
        offlineDirectory.mkdirs()
        sweepStaleParts()
        val requiredTiles = tiles.distinct()
        val totalCount = requiredTiles.size

        try {
            // All at once, so a host that is down is waited for once and not before every tile.
            val toFetch = requiredTiles.filterNot { regionRepository.hasOfflineTile(it) || isCached(it) }
            toFetch.firstOrNull()?.let { first ->
                // Shown as running from here: a request per tile takes seconds, a dead host its timeout.
                _state.value = OfflineDownloadState.Downloading(
                    regionName = name,
                    currentTile = first,
                    tileIndex = 1,
                    totalTiles = totalCount,
                    tileProgress = 0f,
                    overallProgress = 0f,
                )
            }
            val offers = locate(toFetch, wantSizes = false).associateBy { it.key }
            var hostDown = offers.values.any { it.provisional }
            requiredTiles.forEachIndexed { index, key ->
                val tileIndex = index + 1
                val offlineDestination = regionRepository.fileFor(key)

                // 1. Check if already in permanent offline storage
                if (offlineDestination.isFile && offlineDestination.length() > 0) {
                    val progress = tileIndex.toFloat() / totalCount
                    _state.value = OfflineDownloadState.Downloading(
                        regionName = name,
                        currentTile = key,
                        tileIndex = tileIndex,
                        totalTiles = totalCount,
                        tileProgress = 1f,
                        overallProgress = progress,
                    )
                    return@forEachIndexed
                }

                // 2. Check if in volatile cache — promote to save bandwidth
                val cachedFile = File(cacheDirectory, key.fileName)
                if (cachedFile.isFile && cachedFile.length() > 0 && HgtTile.isPlausibleGridLength(cachedFile.length())) {
                    Log.i(TAG, "promoting cached tile ${key.logName()} to offline storage")
                    if (cachedFile.renameTo(offlineDestination) || copyAtomically(cachedFile, offlineDestination)) {
                        val progress = tileIndex.toFloat() / totalCount
                        _state.value = OfflineDownloadState.Downloading(
                            regionName = name,
                            currentTile = key,
                            tileIndex = tileIndex,
                            totalTiles = totalCount,
                            tileProgress = 1f,
                            overallProgress = progress,
                        )
                        return@forEachIndexed
                    }
                }

                // 3. Otherwise download directly to offline directory
                // A name of its own per call, as in DemTileCache: two downloads of overlapping regions
                // must not write into one `<tile>.part`. This folder is never evicted, so a crash
                // leftover stays until sweepStaleParts removes it.
                val context = currentCoroutineContext()
                suspend fun transfer(offer: DemTileOffer) {
                    val tempPart = File.createTempFile("${key.name}-", DemTileCache.PART_SUFFIX, offlineDirectory)
                    try {
                        _state.value = OfflineDownloadState.Downloading(
                            regionName = name,
                            currentTile = key,
                            tileIndex = tileIndex,
                            totalTiles = totalCount,
                            tileProgress = 0f,
                            overallProgress = (tileIndex - 1).toFloat() / totalCount,
                        )

                        tempPart.outputStream().use { out ->
                            source.fetch(offer, out) { received, total ->
                                // The read blocks; without this a cancelled download runs to the tile's end.
                                context.ensureActive()
                                val tileProgress = DemTileDownloader.fraction(received, total)
                                val overall = (tileIndex - 1 + tileProgress) / totalCount
                                _state.value = OfflineDownloadState.Downloading(
                                    regionName = name,
                                    currentTile = key,
                                    tileIndex = tileIndex,
                                    totalTiles = totalCount,
                                    tileProgress = tileProgress,
                                    overallProgress = overall,
                                )
                            }
                        }

                        val length = tempPart.length()
                        if (length < DemTileCache.MIN_PLAUSIBLE_TILE_BYTES || !HgtTile.isPlausibleGridLength(length)) {
                            throw IOException("tile ${key.name} came back as $length bytes (corrupted grid)")
                        }

                        if (offlineDestination.exists()) offlineDestination.delete()
                        if (!tempPart.renameTo(offlineDestination)) {
                            throw IOException("cannot rename ${tempPart.name} to ${offlineDestination.name}")
                        }
                    } finally {
                        tempPart.delete()
                    }
                }

                // Asked again when the host has gone down since, or when Android reclaimed a tile that
                // was in the cache a moment ago.
                val offer = offers[key]?.takeUnless { it.compact && hostDown }
                    ?: locate(listOf(key), wantSizes = false, skipHost = hostDown).single()
                try {
                    transfer(offer)
                } catch (e: DemTileDownloader.NotPermittedException) {
                    throw e
                } catch (e: IOException) {
                    if (!offer.compact) throw e
                    // It announced the tile and did not deliver it. Skadi has the same one, and trying
                    // the host again would end the same way for as long as its file is damaged.
                    Log.w(TAG, "tile ${key.logName()} failed on the app's host: ${e.logClass}", e.inDebug())
                    hostDown = true
                    transfer(locate(listOf(key), wantSizes = false, skipHost = true).single())
                }
            }

            // Peak names for the same square, so a profile made later with no signal can probably be named.
            // Best effort only: the tiles go to the reclaimable cacheDir (the region's elevation tiles
            // are in filesDir), so Android may drop them, and a failed prefetch is only logged. The
            // region is downloaded either way, and a profile without names is filled in when online.
            if (!landmarks.prefetch(requiredTiles)) Log.i(TAG, "peak tiles for ${regionLogName(name)} were not all fetched")

            // Calculate actual physical size of all required tiles on disk
            val actualTotalBytes = requiredTiles.sumOf { regionRepository.fileFor(it).length() }
            val region = OfflineRegion(
                id = UUID.randomUUID().toString(),
                name = name,
                shape = shape,
                requiredTiles = requiredTiles,
                totalSizeBytes = actualTotalBytes,
            )

            regionRepository.saveRegion(region)
            _state.value = OfflineDownloadState.Success(region)
            Result.success(region)
        } catch (e: CancellationException) {
            Log.i(TAG, "offline region download cancelled")
            _state.value = OfflineDownloadState.Idle
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "offline region download failed: ${e.logClass}", e.inDebug())
            _state.value = OfflineDownloadState.Failed(e.message ?: "Download failed", e)
            Result.failure(e)
        }
    }

    fun resetState() {
        _state.value = OfflineDownloadState.Idle
    }

    /**
     * Copies [src] to [dst] through a temporary file and a rename. A copy straight into [dst] that was
     * killed halfway left a truncated tile under its final name, and step 1 then took it as present.
     */
    private fun copyAtomically(src: File, dst: File): Boolean {
        val temporary = try {
            File.createTempFile("${dst.nameWithoutExtension}-", DemTileCache.PART_SUFFIX, offlineDirectory)
        } catch (e: IOException) {
            return false
        }
        return try {
            src.inputStream().use { input ->
                temporary.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (dst.exists()) dst.delete()
            temporary.renameTo(dst)
        } catch (e: IOException) {
            false
        } finally {
            temporary.delete()
        }
    }

    /** A crash or a killed process leaves its `.part` file behind, and filesDir is never reclaimed. */
    private fun sweepStaleParts() {
        val now = System.currentTimeMillis()
        offlineDirectory.listFiles()?.forEach {
            if (it.isFile && it.name.endsWith(DemTileCache.PART_SUFFIX) && now - it.lastModified() >= DemTileCache.STALE_PART_MS) {
                it.delete()
            }
        }
    }

    companion object {
        private const val TAG = "OfflineTerrainDownloader"
        /**
         * Average size of one tile as it crosses the network (gzip), for the estimate before the
         * exact HEAD lengths are known. Measured 2026-12-11 from `Content-Length` of
         * `https://s3.amazonaws.com/elevation-tiles-prod/skadi/<N50>/<N50E014>.hgt.gz` for 17 land
         * tiles of varied terrain: 2.8 to 17.4 MB, mean 8.3 MB (flat N52E005 2.8, Alps N46E011 17.1,
         * Himalaya N28E085 17.4, Prague N50E014 7.5). Sea tiles are far smaller (N55E004: 0.16 MB), so
         * a coastal selection is over-estimated, which is the safe side for a size warning.
         */
        const val AVERAGE_COMPRESSED_TILE_BYTES = 8_000_000L

        /** What a tile occupies on disk once unpacked: the 3601 x 3601 grid of 16-bit samples. */
        const val DISK_TILE_BYTES = HgtTile.MAX_GRID_BYTES
    }
}
