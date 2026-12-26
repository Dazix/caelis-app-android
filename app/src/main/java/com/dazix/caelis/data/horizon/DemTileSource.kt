package com.dazix.caelis.data.horizon

import com.dazix.caelis.domain.horizon.DemResolution
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.DemTileRequest
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Where one tile will come from and what will arrive.
 *
 * @property resolution what the file really holds, which is where it has to be stored. Skadi has full
 *   tiles only, so it can be more than was asked for.
 * @property bytes the size as it crosses the network, [DemTileDownloader.UNKNOWN_LENGTH] when unknown.
 * @property provisional the app's host did not answer, so this is a way round and not to be remembered.
 */
data class DemTileOffer(
    val key: DemTileKey,
    val resolution: DemResolution,
    val compact: Boolean,
    val bytes: Long,
    val provisional: Boolean,
)

/**
 * Decides between the app's own tile host (small files, a part of the world) and Skadi (everything).
 *
 * The decision is made before a download and not by a failed one: what will arrive sets the size the
 * user is asked about and the folder the tile belongs in.
 *
 * @param compactEnabled whether the app's host may be used at all; read on every [locate].
 */
class DemTileSource(
    private val downloader: DemTileDownloader,
    private val compactEnabled: suspend () -> Boolean,
) {

    /**
     * Finds each of [requests], in order. [wantSizes] asks Skadi for the size of what it will serve;
     * without it a run that uses Skadi alone sends nothing here.
     *
     * A host that fails to answer is not asked again for the rest of [requests]: at a 15 s timeout
     * per tile a region would wait minutes for a server that is down. [skipHost] carries that over from
     * an earlier call of the same run.
     */
    @Throws(IOException::class)
    suspend fun locate(requests: List<DemTileRequest>, wantSizes: Boolean, skipHost: Boolean = false): List<DemTileOffer> {
        val compact = compactEnabled()
        var hostDown = skipHost
        return requests.map { request ->
            currentCoroutineContext().ensureActive()
            if (compact && !hostDown) {
                try {
                    downloader.compactLength(request.key, request.resolution)?.let { bytes ->
                        return@map DemTileOffer(request.key, request.resolution, compact = true, bytes, provisional = false)
                    }
                } catch (e: DemTileDownloader.NotPermittedException) {
                    throw e
                } catch (e: IOException) {
                    hostDown = true
                }
            }
            DemTileOffer(
                key = request.key,
                resolution = DemResolution.FULL,
                compact = false,
                bytes = if (wantSizes) downloader.contentLength(request.key) else DemTileDownloader.UNKNOWN_LENGTH,
                provisional = compact && hostDown,
            )
        }
    }

    /** Writes the decompressed `.hgt` grid of [offer] to [out]; [onProgress] as in [DemTileDownloader.download]. */
    @Throws(IOException::class)
    suspend fun fetch(
        offer: DemTileOffer,
        out: OutputStream,
        onProgress: ((receivedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ) {
        if (offer.compact) {
            downloader.downloadCompact(offer.key, offer.resolution, out, onProgress)
        } else {
            downloader.download(offer.key, out, onProgress)
        }
    }
}

/**
 * What [source] has found, so a location fix every few seconds does not send another round of HEAD
 * requests for a run that is waiting for a tap. A tile's size does not change within a process.
 */
internal class DemOfferMemory(private val source: DemTileSource) {

    private val offers = ConcurrentHashMap<DemTileRequest, DemTileOffer>()

    fun knows(requests: List<DemTileRequest>): Boolean = requests.all { offers.containsKey(it) }

    /** As [DemTileSource.locate] with sizes; a provisional offer is returned but not remembered. */
    @Throws(IOException::class)
    suspend fun locate(requests: List<DemTileRequest>, skipHost: Boolean = false): List<DemTileOffer> {
        var hostDown = skipHost
        // One at a time, so what is already known survives a connection lost halfway.
        return requests.map { request ->
            // An offer of a host that has since gone down would fail every tile of the run in turn.
            offers[request]?.takeUnless { it.compact && hostDown } ?: source.locate(listOf(request), wantSizes = true, skipHost = hostDown).single().also {
                if (it.provisional) hostDown = true else offers[request] = it
            }
        }
    }

    fun forget(request: DemTileRequest) {
        offers.remove(request)
    }

    fun clear() = offers.clear()
}

/** What the last computed profile was made of, for the terrain diagnostics. */
data class DemRunStats(
    val fullTiles: Int,
    val coarseTiles: Int,
    val fromHost: Int,
    val fromSkadi: Int,
    val downloadedBytes: Long,
)
