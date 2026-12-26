package com.dazix.caelis.data.horizon

import android.content.Context
import android.util.Log
import com.dazix.caelis.domain.horizon.DemResolution
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.DemTileRequest
import com.dazix.caelis.domain.horizon.HgtTile
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Holds decompressed elevation tiles on disk.
 *
 * Volatile tiles live in `cacheDir/dem/` and can be evicted under storage pressure.
 * Permanent offline pre-downloaded tiles live in `filesDir/dem_offline/` and are never evicted.
 *
 * [DemResolution.COARSE] tiles live apart, in `cacheDir/dem3/`: everything in `cacheDir/dem/` counts as
 * "already on the device" on the offline map and is promoted into `dem_offline/` for good, where a tile
 * of every third post would stand in for the terrain under the observer's feet.
 *
 * Tiles are read through a memory mapping rather than onto the heap — 26 MB per tile, up to four
 * tiles for one observer, would be an obvious way to be killed for memory on a mid-range phone.
 */
class DemTileCache(
    private val directory: File,
    private val offlineDirectory: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val coarseDirectory: File = File(directory.parentFile, COARSE_DIR_NAME),
) {

    constructor(context: Context, maxBytes: Long = DEFAULT_MAX_BYTES) : this(
        File(context.cacheDir, "dem"),
        File(context.filesDir, OfflineRegionRepository.OFFLINE_DIR_NAME),
        maxBytes,
    )

    fun fileFor(key: DemTileKey): File {
        val offlineFile = File(offlineDirectory, key.fileName)
        if (offlineFile.isFile && offlineFile.length() > 0) return offlineFile
        return File(directory, key.fileName)
    }

    /** Direct reference to volatile cache tile file. */
    fun cacheFileFor(key: DemTileKey): File = File(directory, key.fileName)

    /** The best tile on disk that is good enough for [resolution]; a full one serves any request. */
    private fun bestFile(key: DemTileKey, resolution: DemResolution): File? {
        val full = fileFor(key)
        if (full.isFile && full.length() > 0) return full
        if (resolution == DemResolution.FULL) return null
        return File(coarseDirectory, key.fileName).takeIf { it.isFile && it.length() > 0 }
    }

    fun contains(key: DemTileKey, resolution: DemResolution = DemResolution.FULL): Boolean =
        bestFile(key, resolution) != null

    /** Those of [requests] that nothing on disk satisfies. */
    fun missing(requests: List<DemTileRequest>): List<DemTileRequest> =
        requests.filterNot { contains(it.key, it.resolution) }

    /**
     * Opens [key] in [resolution] or better, or returns `null` when it is not cached/offline or cannot
     * be mapped.
     *
     * Touches the file's timestamp first if it lives in volatile cache, so the eviction order reflects use.
     */
    fun open(key: DemTileKey, resolution: DemResolution = DemResolution.FULL): HgtTile? {
        val file = bestFile(key, resolution) ?: return null

        return try {
            file.setLastModified(System.currentTimeMillis())
            FileInputStream(file).use { stream ->
                val buffer = stream.channel
                    .map(FileChannel.MapMode.READ_ONLY, 0, file.length())
                    .order(ByteOrder.BIG_ENDIAN)
                    .asShortBuffer()
                // The mapping outlives the channel, which is why the stream can be closed here.
                HgtTile(key, buffer)
            }
        } catch (e: IOException) {
            Log.w(TAG, "cannot map tile ${key.logName()}: ${e.logClass}", e.inDebug())
            null
        } catch (e: IllegalArgumentException) {
            // Not a square grid: a truncated download or somebody's unrelated file. Drop it so the
            // next attempt refetches rather than failing the same way forever.
            Log.w(TAG, "discarding unusable tile ${key.logName()}: ${e.logClass}", e.inDebug())
            file.delete()
            null
        }
    }

    /**
     * Writes a tile to volatile cache through [body], atomically: the destination name appears only
     * once the whole payload is on disk, so an interrupted download cannot be mistaken for a complete tile.
     *
     * [resolution] is what the payload **is**, not what was asked for: it decides the folder.
     */
    @Throws(IOException::class)
    suspend fun store(
        key: DemTileKey,
        resolution: DemResolution = DemResolution.FULL,
        body: suspend (OutputStream) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val home = if (resolution == DemResolution.COARSE) coarseDirectory else directory
        home.mkdirs()
        sweepStaleParts()
        val destination = File(home, key.fileName)
        // A name of its own per call, as in LandmarkTileCache: a download and a hand import of the
        // same tile can overlap, and a shared `<tile>.part` let one truncate or delete the other's
        // half-written file from under it.
        val temporary = File.createTempFile("${key.name}-", PART_SUFFIX, home)

        try {
            temporary.outputStream().use { body(it) }
            val length = temporary.length()
            if (length < MIN_PLAUSIBLE_TILE_BYTES || !HgtTile.isPlausibleGridLength(length)) {
                throw IOException("tile ${key.name} came back as $length bytes, which is not a whole grid")
            }
            // A full tile may be any grid a user imports by hand; a coarse one comes only from our host.
            if (resolution == DemResolution.COARSE && length != resolution.gridBytes) {
                throw IOException("coarse tile ${key.name} came back as $length bytes")
            }
            if (destination.exists()) destination.delete()
            if (!temporary.renameTo(destination)) {
                throw IOException("cannot move ${temporary.name} into place")
            }
            if (resolution == DemResolution.FULL) File(coarseDirectory, key.fileName).delete()
        } finally {
            temporary.delete()
        }
    }

    /** Copies an already-decompressed tile in from a stream the caller owns. */
    @Throws(IOException::class)
    suspend fun storeFrom(key: DemTileKey, input: InputStream) = store(key) { input.copyTo(it, COPY_BUFFER) }

    private fun volatileFiles(): List<File> =
        listOf(directory, coarseDirectory).flatMap { it.listFiles()?.asList().orEmpty() }.filter { it.isFile }

    fun totalBytes(): Long = volatileFiles().sumOf { it.length() }

    /** Total size in bytes of all cached DEM tiles and temporary files, both resolutions. */
    fun getDemCacheSizeBytes(): Long = totalBytes()

    /** The full tiles in `cacheDir/dem/`; a coarse one is not "on the device" to anything that asks. */
    fun cachedKeys(): List<DemTileKey> =
        directory.listFiles()?.mapNotNull { DemTileKey.parse(it.name) } ?: emptyList()

    /**
     * Drops the least recently used volatile tiles, of both resolutions, until they are back under [maxBytes].
     * Never touches `filesDir/dem_offline/`.
     */
    fun trim(protect: Set<DemTileKey> = emptySet()) {
        val files = volatileFiles()
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return

        val protectedNames = protect.mapTo(HashSet()) { it.fileName }
        files.asSequence()
            .filterNot { it.name in protectedNames }
            // A transfer in flight is not a tile to reclaim; deleting it only fails that download.
            .filterNot { it.isLivePart() }
            .sortedBy { it.lastModified() }
            .forEach { file ->
                if (total <= maxBytes) return
                val size = file.length()
                if (file.delete()) total -= size
            }
    }

    /**
     * Deletes all volatile cached `.hgt` tiles, of both resolutions. A recent `.part` file is somebody's
     * transfer in flight and is left alone; old ones are crash leftovers and go too.
     */
    fun clear() {
        volatileFiles().forEach { if (!it.isLivePart()) it.delete() }
    }

    /** A crash or a killed process leaves its `.part` file behind; with a name per call, nothing reuses it. */
    private fun sweepStaleParts() {
        volatileFiles().forEach { if (it.name.endsWith(PART_SUFFIX) && !it.isLivePart()) it.delete() }
    }

    /** The file's time moves with every write, so this is "written to recently", not "started recently". */
    private fun File.isLivePart() =
        name.endsWith(PART_SUFFIX) && System.currentTimeMillis() - lastModified() < STALE_PART_MS

    companion object {
        private const val TAG = "DemTileCache"

        const val PART_SUFFIX = ".part"

        /** Next to `cacheDir/dem/`, see the class comment for why not inside it. */
        const val COARSE_DIR_NAME = "dem3"

        /** Far longer than the downloader's 30 s read timeout lets a transfer sit without a write. */
        const val STALE_PART_MS = 10 * 60 * 1000L

        /**
         * About sixty 1 arcsecond tiles (26 MB each).
         *
         * A 60 km radius spans up to six tiles at mid latitudes, and auto-range can extend further, so
         * one place can take 150-250 MB. 512 MB was used up by three places, and every visit to a fourth
         * evicted one of them and downloaded it again on the way back. Android may still reclaim the
         * cache under storage pressure; the profiles drawn from it live elsewhere and survive that.
         */
        const val DEFAULT_MAX_BYTES: Long = 1536L * 1024 * 1024

        /** Anything smaller than a 3 arcsecond tile is a truncated transfer, not data. */
        const val MIN_PLAUSIBLE_TILE_BYTES = 1201L * 1201L * 2L / 4

        private const val COPY_BUFFER = 64 * 1024
    }
}
