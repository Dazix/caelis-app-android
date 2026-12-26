package com.dazix.caelis.data.horizon

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.dazix.caelis.data.HorizonSettings
import com.dazix.caelis.data.SettingsStore
import com.dazix.caelis.domain.horizon.CompositeElevationGrid
import com.dazix.caelis.domain.horizon.DemResolution
import com.dazix.caelis.domain.horizon.DemResolutionPolicy
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.DemTileRequest
import com.dazix.caelis.domain.horizon.DownloadGate
import com.dazix.caelis.domain.horizon.HorizonProfile
import com.dazix.caelis.domain.horizon.HorizonProfileCalculator
import com.dazix.caelis.domain.horizon.HorizonRangeEstimator
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.notify.TerrainNotifications
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.cos

/** What the terrain horizon layer is currently doing, for the UI to report honestly. */
sealed interface HorizonState {

    /** Nothing asked for yet, or the feature is off. */
    data object Idle : HorizonState

    /**
     * Waiting for a location fix before resolving or downloading. [satellites] is false on a device
     * that has no GPS to wait for, where saying "waiting for GPS signal" would be untrue.
     */
    data class Locating(val satellites: Boolean = true) : HorizonState

    /** Tiles are needed and the app cannot fetch them itself — the user has to import them. */
    data class NeedsTiles(val keys: List<DemTileKey>) : HorizonState

    /** Asking the server how large the missing tiles are, before any of them is fetched. */
    data object Sizing : HorizonState

    /**
     * The run waits for a tap: [tiles] tiles of [knownBytes] (compressed), plus [unknownTiles] whose
     * size the server did not announce. [moreMayFollow] while an automatic radius is not yet known:
     * the observer's tile decides whether its neighbours are needed, so the run may grow after it.
     */
    data class AwaitingConfirmation(
        val tiles: Int,
        val knownBytes: Long,
        val unknownTiles: Int = 0,
        val moreMayFollow: Boolean = false,
    ) : HorizonState

    /**
     * Tile [index] of [total] of the whole run is on its way, [key] being the one in flight.
     * [receivedBytes] and [totalBytes] count the **whole run** (finished tiles plus this one), so three
     * tiles read as one download and not as three. The bytes are compressed, as they cross the
     * network; [totalBytes] is [DemTileDownloader.UNKNOWN_LENGTH] when a size was not announced.
     * [total] can grow once, when an automatic radius adds the observer's neighbours.
     */
    data class Downloading(
        val key: DemTileKey,
        val index: Int,
        val total: Int,
        val progress: Float,
        val receivedBytes: Long = 0L,
        val totalBytes: Long = DemTileDownloader.UNKNOWN_LENGTH,
    ) : HorizonState

    data class Computing(val progress: Float) : HorizonState

    data class Ready(val profile: HorizonProfile) : HorizonState

    data class Failed(val reason: Reason, val cause: Throwable? = null) : HorizonState {
        enum class Reason { NETWORK, METERED, STORAGE, NO_DATA, LOCATION }
    }
}

/**
 * Owns the path from "where the observer is standing" to "a horizon profile to draw".
 *
 * Three sources are tried in order, and the first that answers wins:
 *  1. a profile already computed for this spot, read straight off disk — this is what makes the
 *     feature work in a valley with no signal, which is exactly where it is wanted;
 *  2. elevation tiles already in the cache, imported or downloaded earlier;
 *  3. a download, and only when the user has agreed to one.
 *
 * The tiles are disposable; the profile is not. See [DemTileCache] and [HorizonProfileCodec].
 */
class HorizonRepository internal constructor(
    context: Context,
    private val settingsStore: SettingsStore,
    private val scope: CoroutineScope,
    // Internal for tests, which play the servers; everything else goes through getInstance.
    private val downloader: DemTileDownloader = DemTileDownloader(
        // Read per call, not captured once: turning consent off in settings must take effect now.
        consent = { settingsStore.currentHorizon().networkDownloadAllowed },
    ),
) {

    private val appContext = context.applicationContext
    private val cache = DemTileCache(appContext)
    private val importer = DemTileImporter(appContext)

    private val tileSource = DemTileSource(downloader, compactEnabled = ::compactTilesEnabled)
    private val offerMemory = DemOfferMemory(tileSource)

    private val landmarkCache = LandmarkTileCache(appContext)
    private val landmarkSource = LandmarkSource(
        cache = landmarkCache,
        downloader = downloader,
        mayDownload = {
            val settings = settingsStore.currentHorizon()
            canDownload && settings.networkDownloadAllowed &&
                !(settings.wifiOnly && NetworkAvailability.isMetered(appContext))
        },
    )

    private val profileDirectory = File(appContext.filesDir, "horizons")
    private val notifications = TerrainNotifications(appContext)

    val offlineRegionRepository = OfflineRegionRepository(appContext)
    val offlineDownloader = OfflineTerrainDownloader(
        appContext,
        offlineRegionRepository,
        cache,
        downloader,
        source = tileSource,
    )

    private val _state = MutableStateFlow<HorizonState>(HorizonState.Idle)
    val state: StateFlow<HorizonState> = _state.asStateFlow()

    init {
        scope.launch {
            state.collect { notifications.update(it) }
        }
    }

    private val _profile = MutableStateFlow<HorizonProfile?>(null)
    val profile: StateFlow<HorizonProfile?> = _profile.asStateFlow()

    private var inFlight: Job? = null

    /**
     * When the profile on screen was drawn with a coarse tile where a full one belongs, because the
     * full one could not be fetched; null for a proper one. Such a profile is shown, never stored.
     */
    @Volatile
    private var approximateSinceMs: Long? = null

    /** Names being added to a profile that is already shown; separate from [inFlight], which is a whole resolve. */
    private var namingJob: Job? = null
    private var lastNamingAttemptMs: Long? = null
    private val _effectiveRangeKm = MutableStateFlow<Int?>(null)

    /** The radius actually in use, which with an automatic setting is worked out from the terrain. */
    val effectiveRangeKm: StateFlow<Int?> = _effectiveRangeKm.asStateFlow()

    private val _activeTileCount = MutableStateFlow(0)

    /** The number of DEM tiles spanning the current effective search radius. */
    val activeTileCount: StateFlow<Int> = _activeTileCount.asStateFlow()

    private val _lastRunStats = MutableStateFlow<DemRunStats?>(null)

    /** What the last profile computed in this process was made of; null until there is one. */
    val lastRunStats: StateFlow<DemRunStats?> = _lastRunStats.asStateFlow()

    /** Automatic radius per rounded position, so a settling GPS does not re-probe every few seconds. */
    private val estimatedRangeKm = mutableMapOf<Pair<Double, Double>, Int>()

    private var lastRequest: Request? = null

    private data class Request(val latitude: Double, val longitude: Double, val rangeKm: Int, val eyeCm: Int)

    /** The request the user tapped Download for; it fetches whatever the gate would have asked about. */
    private var confirmedRequest: Request? = null

    /** What the last [ensureProfile] was for, so a new height can ask again for the same spot. */
    private var lastLocation: GeoLocation? = null
    private var lastSettings: HorizonSettings? = null

    private val _heightAboveTerrainCm = MutableStateFlow(HorizonSettings.DEFAULT_EYE_HEIGHT_CM)

    /**
     * How high above the terrain the observer's eye is, for this process only, shared by both AR
     * screens: there is one profile, and two heights would recompute it on every switch of screen.
     * Never stored — a height left from yesterday's lookout tower would skew today's horizon unseen.
     */
    val heightAboveTerrainCm: StateFlow<Int> = _heightAboveTerrainCm.asStateFlow()

    /** True when this build can download at all. False in a source build with `INTERNET` removed. */
    val canDownload: Boolean get() = NetworkAvailability.hasInternetPermission(appContext)

    /**
     * Sets the height above terrain and asks again for the last spot. A height computed before comes
     * back from disk at once (it is part of the stored profile's name); a new one is computed, and
     * fetches tiles through the same gate as any other run if Android has reclaimed them.
     */
    fun setHeightAboveTerrain(cm: Int) {
        if (cm == _heightAboveTerrainCm.value) return
        _heightAboveTerrainCm.value = cm
        val location = lastLocation ?: return
        val settings = lastSettings ?: return
        ensureProfile(location, settings)
    }

    /**
     * The user tapped Download for the run that is waiting: fetch it, whatever its size, including
     * the neighbours an automatic radius adds after the first tile.
     */
    fun confirmDownload() {
        val request = lastRequest ?: return
        val location = lastLocation ?: return
        val settings = lastSettings ?: return
        confirmedRequest = request
        ensureProfile(location, settings, userConfirmed = true)
    }

    /**
     * Makes sure a profile exists for [location], computing or fetching one if needed.
     *
     * Repeated calls for the same rounded position and the same settings are ignored while one is
     * already running, or while one waits for a tap: the location provider emits every few seconds,
     * and each emission must start neither another 26 MB download nor another round of HEAD requests.
     *
     * @param userConfirmed the call comes from a tap on a download button, so the run needs no
     *   further confirmation whatever its size.
     */
    fun ensureProfile(location: GeoLocation, requested: HorizonSettings, userConfirmed: Boolean = false) {
        // The height belongs to this process, not to the stored settings; whatever a caller passed is
        // replaced, so a screen can never ask for a profile at a height the other screen does not see.
        val settings = requested.copy(eyeHeightCm = _heightAboveTerrainCm.value)
        lastLocation = location
        lastSettings = settings
        if (!settings.enabled) {
            inFlight?.cancel()
            _state.value = HorizonState.Idle
            return
        }

        val request = Request(
            latitude = roundPosition(location.latitude),
            longitude = roundPosition(location.longitude),
            // The *requested* radius, not the effective one: with an automatic radius the effective
            // value is not known until the observer's tile has been read, and a request that has not
            // run yet must still be recognised as the same request.
            rangeKm = if (settings.autoRange) AUTO_RANGE_REQUEST else settings.maxRangeKm,
            eyeCm = settings.eyeHeightCm,
        )
        if (userConfirmed) confirmedRequest = request
        if (request == lastRequest && inFlight?.isActive == true) return
        if (request == lastRequest && !userConfirmed && _state.value is HorizonState.AwaitingConfirmation) return
        // A profile still on screen while this request waits for a tap is the previous one (another
        // height, the last spot), kept drawn meanwhile; it is not this request's answer.
        if (request == lastRequest && _profile.value != null && _state.value !is HorizonState.AwaitingConfirmation &&
            !canImproveApproximate()
        ) {
            // Same spot, same settings, a profile on screen: nothing to compute, but one shown without
            // names (offline at the time, consent since given) is named now, from its stored form.
            retryNames(location, settings)
            return
        }

        lastRequest = request
        namingJob?.cancel()
        inFlight?.cancel()
        inFlight = scope.launch { resolve(location, settings) }
    }

    /** Whether it is worth asking for the full tile again that an approximate profile went without. */
    private fun canImproveApproximate(): Boolean {
        val since = approximateSinceMs ?: return false
        return SystemClock.elapsedRealtime() - since >= APPROXIMATE_RETRY_MS && NetworkAvailability.isConnected(appContext)
    }

    /**
     * Names the profile on screen again when it was published without. Needs only the profile and the
     * peak tiles, never the DEM, so it works with the elevation tiles long reclaimed.
     */
    private fun retryNames(location: GeoLocation, requested: HorizonSettings) {
        val shown = _profile.value
        val last = lastNamingAttemptMs
        val since = last?.let { SystemClock.elapsedRealtime() - it }
        if (!ProfileNamer.needsNames(shown, namingJob?.isActive == true, since)) return
        // The radius the profile was made with, not the requested one: it names the stored file and
        // the tiles to ask for. Unknown only before the first resolve has got that far.
        val rangeKm = _effectiveRangeKm.value ?: return
        val settings = requested.copy(maxRangeKm = rangeKm)
        namingJob = scope.launch { addLandmarks(shown ?: return@launch, tilesFor(location, settings), settings) }
    }

    /** Forgets the current position so the next [ensureProfile] recomputes rather than reusing. */
    fun invalidate() {
        approximateSinceMs = null
        namingJob?.cancel()
        lastNamingAttemptMs = null
        lastRequest = null
        _profile.value = null
        _effectiveRangeKm.value = null
        _activeTileCount.value = 0
        _state.value = HorizonState.Idle
    }

    /** Indicates the app is waiting for coordinates before downloading or computing. */
    fun setLocating(satellites: Boolean) {
        inFlight?.cancel()
        _state.value = HorizonState.Locating(satellites)
    }

    /** Sets the state to failed due to location timeout / no usable fix. */
    fun setLocationFailed() {
        inFlight?.cancel()
        _state.value = HorizonState.Failed(HorizonState.Failed.Reason.LOCATION)
    }

    private suspend fun resolve(location: GeoLocation, requested: HorizonSettings) {
        // The square the observer is standing in is not one tile among several: without it the ray
        // march finds nothing within the first two kilometres on every azimuth, gives up, and falls
        // back to the geometric dip — a flat ring that draws exactly like a real skyline. Everything
        // below treats it as mandatory and the outer ring as best-effort.
        val observerKey = DemTileKey.containing(location.latitude, location.longitude)
        val run = RunProgress()

        // Resolve the search radius before anything else is fetched. With an automatic radius the
        // answer comes out of the observer's own tile, which has to be downloaded either way, so a
        // valley floor never pulls down eight neighbours to discover they change nothing.
        val settings = withEffectiveRange(location, requested, observerKey, run) ?: return
        _effectiveRangeKm.value = settings.maxRangeKm

        val keys = tilesFor(location, settings)
        _activeTileCount.value = keys.size

        val cached = withContext(Dispatchers.IO) { readStoredProfile(location, settings) }
        if (cached != null) {
            approximateSinceMs = null
            publish(cached)
            // A profile from before peak names existed, or from a run with no connection, gets them now.
            if (!cached.landmarksResolved) addLandmarks(cached, keys, settings)
            return
        }

        val compact = compactTilesEnabled()
        val requests = DemResolutionPolicy.requests(
            lat = location.latitude,
            lon = location.longitude,
            keys = keys,
            compact = compact,
        )
        val missing = cache.missing(requests)
        var usable = requests
        if (missing.isNotEmpty()) {
            val fetched = fetchMissing(missing, settings, run, moreMayFollow = false)
            if (!fetched) usable = coarseStandIns(requests, observerKey).takeIf { compact } ?: return
        }
        val approximate = usable !== requests

        val tiles = withContext(Dispatchers.IO) { usable.mapNotNull { cache.open(it.key, it.resolution) } }
        // Trim only now, and never the tiles this run needs. Reclaiming space from the working set
        // does not save a download; it corrupts the answer.
        withContext(Dispatchers.IO) { cache.trim(protect = keys.toSet()) }

        if (tiles.none { it.key == observerKey }) {
            Log.w(TAG, "no tile for the observer's own square ${observerKey.logName()}; refusing to invent a horizon")
            _state.value = HorizonState.NeedsTiles(listOf(observerKey))
            return
        }
        Log.i(TAG, "computing horizon from ${tiles.size} tile(s), ${requests.size - missing.size} were already cached")
        val coarse = tiles.count { it.gridSize == DemResolution.COARSE.side }

        val profile = withContext(Dispatchers.Default) {
            HorizonProfileCalculator.compute(
                grid = CompositeElevationGrid(tiles),
                observer = location,
                eyeHeightMeters = settings.eyeHeightMeters,
                maxRangeMeters = settings.maxRangeMeters,
                onProgress = { _state.value = HorizonState.Computing(it) },
            )
        }

        if (!profile.isUsable) {
            // Mostly the mathematical horizon wearing a terrain colour. Saying "no data" is the
            // honest answer; drawing it would be a confident wrong one.
            Log.w(TAG, "profile covers only ${profile.coveredSamples} of ${HorizonProfile.SAMPLE_COUNT} azimuths")
            _state.value = HorizonState.Failed(HorizonState.Failed.Reason.NO_DATA)
            return
        }

        _lastRunStats.value = DemRunStats(
            fullTiles = tiles.size - coarse,
            coarseTiles = coarse,
            fromHost = run.fromHost,
            fromSkadi = run.doneTiles - run.fromHost,
            downloadedBytes = run.doneBytes,
        )

        // The skyline is stored and shown before any name is looked for: peak tiles are a second round
        // of requests, and a slow or absent connection must not hold the horizon back.
        approximateSinceMs = if (approximate) SystemClock.elapsedRealtime() else null
        if (!approximate) withContext(Dispatchers.IO) { writeStoredProfile(profile, settings) }
        publish(profile)
        addLandmarks(profile, keys, settings)
    }

    /**
     * [requests] with the coarse tiles on disk accepted in place of the full neighbours that could not
     * be fetched, or null when that is not the situation or still leaves a hole. A near ridge drawn from
     * every third post was at most 0.26 degrees off (measured 2026-12-06), which beats no skyline in a
     * valley with no signal.
     *
     * Never the observer's own tile: there the error was 5 to 16 degrees. And only when the download was
     * not possible; one that waits for a tap or was refused is the user's to decide.
     */
    private fun coarseStandIns(requests: List<DemTileRequest>, observerKey: DemTileKey): List<DemTileRequest>? {
        val reason = (_state.value as? HorizonState.Failed)?.reason
        // Without any network the system reports the connection as metered, hence both.
        if (reason != HorizonState.Failed.Reason.NETWORK && reason != HorizonState.Failed.Reason.METERED) return null
        val relaxed = requests.map { if (it.key == observerKey) it else it.copy(resolution = DemResolution.COARSE) }
        return relaxed.takeIf { cache.missing(it).isEmpty() }
    }

    private suspend fun addLandmarks(profile: HorizonProfile, keys: List<DemTileKey>, settings: HorizonSettings) {
        lastNamingAttemptMs = SystemClock.elapsedRealtime()
        ProfileNamer(
            source = landmarkSource,
            // Naming rewrites the stored profile, and an approximate one must not get there this way.
            store = { if (approximateSinceMs == null) withContext(Dispatchers.IO) { writeStoredProfile(it, settings) } },
            current = { _profile.value },
            publish = ::publish,
        ).name(profile, keys)
    }

    /**
     * Returns [requested] with a concrete search radius filled in, or null when the observer's own
     * tile could not be obtained and there is therefore nothing to estimate from.
     *
     * Estimates are remembered per rounded position: the location provider emits every few seconds
     * and the probe is a full profile computation, cheap but not free.
     */
    private suspend fun withEffectiveRange(
        location: GeoLocation,
        requested: HorizonSettings,
        observerKey: DemTileKey,
        run: RunProgress,
    ): HorizonSettings? {
        if (!requested.autoRange) return requested

        val positionKey = roundPosition(location.latitude) to roundPosition(location.longitude)
        estimatedRangeKm[positionKey]?.let { return requested.copy(maxRangeKm = it) }
        // The estimate is stored next to the profiles: working it out again opens the observer's
        // tile and marches its rays, which kept a stored profile off the screen for over a second
        // after every process start.
        withContext(Dispatchers.IO) { readStoredRange(positionKey) }?.let {
            estimatedRangeKm[positionKey] = it
            return requested.copy(maxRangeKm = it)
        }

        // In full whatever the source: the estimate marches rays from the observer's own feet.
        if (!cache.contains(observerKey)) {
            val request = DemTileRequest(observerKey, DemResolution.FULL)
            if (!fetchMissing(listOf(request), requested, run, moreMayFollow = true)) return null
        }
        val observerTile = withContext(Dispatchers.IO) { cache.open(observerKey) }
        if (observerTile == null) {
            _state.value = HorizonState.NeedsTiles(listOf(observerKey))
            return null
        }

        val suggested = withContext(Dispatchers.Default) {
            HorizonRangeEstimator.suggestRangeMeters(
                grid = observerTile,
                observer = location,
                eyeHeightMeters = requested.eyeHeightMeters,
                probeRangeMeters = HorizonSettings.AUTO_PROBE_RANGE_KM * 1000.0,
                maxRangeMeters = HorizonSettings.RANGE_CHOICES_KM.last() * 1000.0,
            )
        }
        // Rounded up onto one of the offered values so a profile's file name still says, exactly,
        // what it was computed with — and so the same spot does not recompute over a 300 m drift.
        val km = HorizonSettings.RANGE_CHOICES_KM.firstOrNull { it * 1000.0 >= suggested }
            ?: HorizonSettings.RANGE_CHOICES_KM.last()
        Log.i(TAG, "automatic range for ${observerKey.logName()}: ${(suggested / 1000).toInt()} km -> $km km")
        estimatedRangeKm[positionKey] = km
        withContext(Dispatchers.IO) { writeStoredRange(positionKey, km) }
        return requested.copy(maxRangeKm = km)
    }

    private fun rangeFile(position: Pair<Double, Double>) =
        File(profileDirectory, "auto-range_${position.first}_${position.second}.txt")

    /** A stored automatic radius, or null when there is none or it is not one of the offered values. */
    private fun readStoredRange(position: Pair<Double, Double>): Int? = try {
        rangeFile(position).takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
            ?.takeIf { it in HorizonSettings.RANGE_CHOICES_KM }
    } catch (e: IOException) {
        null
    }

    private fun writeStoredRange(position: Pair<Double, Double>, km: Int) {
        try {
            profileDirectory.mkdirs()
            rangeFile(position).writeText(km.toString())
        } catch (e: IOException) {
            // Losing it costs one estimate next time, nothing more.
            Log.w(TAG, "cannot store automatic range: ${e.logClass}", e.inDebug())
        }
    }

    /**
     * One resolve's downloads, which may come in two stages (the observer's tile, then the ring an
     * automatic radius asks for): counted together so the limit and the progress are of the run.
     */
    private class RunProgress {
        var doneTiles = 0
        var plannedTiles = 0
        var doneBytes = 0L
        var plannedBytes = 0L
        var anyUnknown = false
        var fromHost = 0

        /** The app's own host did not answer in this run; asking it again costs another timeout. */
        var hostDown = false

        /** Drops what was planned but not fetched, before the rest is planned again. */
        fun replan() {
            plannedTiles = doneTiles
            plannedBytes = doneBytes
            anyUnknown = false
        }

        val totalBytes: Long get() = if (anyUnknown) DemTileDownloader.UNKNOWN_LENGTH else plannedBytes
    }

    /**
     * Fetches [missing], after the gate has let it: sizes first (HEAD), then the mode and limit decide
     * whether it starts now, waits for a tap ([HorizonState.AwaitingConfirmation]) or not at all.
     *
     * @param moreMayFollow this is the first stage of an automatic radius, so a run waiting for a tap
     *   says that its size is a lower bound.
     * @return true when every missing tile is now on disk.
     */
    private suspend fun fetchMissing(
        missing: List<DemTileRequest>,
        settings: HorizonSettings,
        run: RunProgress,
        moreMayFollow: Boolean,
    ): Boolean {
        if (!canDownload || !settings.networkDownloadAllowed) {
            _state.value = HorizonState.NeedsTiles(missing.map { it.key })
            return false
        }
        // Before the HEAD requests too: they are network contact on the metered connection the user
        // asked to keep the app off.
        if (settings.wifiOnly && NetworkAvailability.isMetered(appContext)) {
            _state.value = HorizonState.Failed(HorizonState.Failed.Reason.METERED)
            return false
        }

        val offers = try {
            locate(missing, run)
        } catch (e: DemTileDownloader.NotPermittedException) {
            _state.value = HorizonState.NeedsTiles(missing.map { it.key })
            return false
        } catch (e: IOException) {
            Log.w(TAG, "sizing ${missing.size} tile(s) failed: ${e.logClass}", e.inDebug())
            _state.value = HorizonState.Failed(HorizonState.Failed.Reason.NETWORK, e)
            return false
        }

        val sizes = offers.map { if (it.bytes >= 0) it.bytes else DownloadGate.UNKNOWN }

        val confirmed = confirmedRequest != null && confirmedRequest == lastRequest
        when (
            val decision = DownloadGate.decide(
                mode = settings.downloadMode,
                limitBytes = settings.confirmAboveBytes,
                alreadyBytes = run.doneBytes,
                remainingSizes = sizes,
                confirmed = confirmed,
            )
        ) {
            DownloadGate.Decision.Refuse -> {
                _state.value = HorizonState.NeedsTiles(missing.map { it.key })
                return false
            }
            is DownloadGate.Decision.Ask -> {
                _state.value = HorizonState.AwaitingConfirmation(
                    tiles = decision.tiles,
                    knownBytes = decision.knownBytes,
                    unknownTiles = decision.unknownTiles,
                    moreMayFollow = moreMayFollow,
                )
                return false
            }
            DownloadGate.Decision.Proceed -> Unit
        }

        run.plannedTiles += missing.size
        sizes.forEach { if (it >= 0) run.plannedBytes += it else run.anyUnknown = true }

        val context = currentCoroutineContext()
        missing.zip(offers).forEach { (request, offer) ->
            val key = offer.key
            val index = run.doneTiles + 1
            fun publishProgress(received: Long) {
                val totalBytes = run.totalBytes
                val sofar = run.doneBytes + received
                _state.value = HorizonState.Downloading(
                    key = key,
                    index = index,
                    total = run.plannedTiles,
                    progress = DemTileDownloader.fraction(sofar, totalBytes),
                    receivedBytes = sofar,
                    totalBytes = totalBytes,
                )
            }
            publishProgress(0L)
            var tileBytes = 0L
            try {
                // Under what arrives, not what was asked for: Skadi has no coarse tiles.
                cache.store(key, offer.resolution) { out ->
                    tileSource.fetch(offer, out) { received, _ ->
                        // The read blocks; without this a cancelled run goes on to the tile's end.
                        context.ensureActive()
                        tileBytes = received
                        publishProgress(received)
                    }
                }
            } catch (e: DemTileDownloader.NotPermittedException) {
                _state.value = HorizonState.NeedsTiles(missing.map { it.key })
                return false
            } catch (e: IOException) {
                Log.w(TAG, "tile ${key.logName()} failed: ${e.logClass}", e.inDebug())
                if (offer.compact) {
                    // The host announced the tile and did not deliver it: gone since, or the file is
                    // damaged, and then asking again would end the same way every time. The rest of the
                    // run goes to Skadi, through the gate once more, because its files are larger.
                    offerMemory.forget(request)
                    run.hostDown = true
                    run.replan()
                    return fetchMissing(cache.missing(missing), settings, run, moreMayFollow)
                }
                _state.value = HorizonState.Failed(HorizonState.Failed.Reason.NETWORK, e)
                return false
            }
            run.doneTiles += 1
            if (offer.compact) run.fromHost += 1
            run.doneBytes += tileBytes
        }
        return true
    }

    /** Where each of [requests] will come from and how large it is. */
    private suspend fun locate(requests: List<DemTileRequest>, run: RunProgress): List<DemTileOffer> {
        if (!offerMemory.knows(requests)) _state.value = HorizonState.Sizing
        val offers = withContext(Dispatchers.IO) { offerMemory.locate(requests, skipHost = run.hostDown) }
        if (offers.any { it.provisional }) run.hostDown = true
        return offers
    }

    private suspend fun compactTilesEnabled(): Boolean = settingsStore.debugPreferences.first().compactDemTiles

    /**
     * Terrain now comes from another source: every stored horizon is dropped and nothing computed from
     * the old one may appear afterwards. Waits for the runs in progress to end, because the write of a
     * finished profile is not interrupted by a cancellation and would land after the clean-up.
     *
     * Tiles stay. A full tile is the same in both, and a coarse one never answers for a full one.
     */
    suspend fun onDemSourceChanged() {
        // Before the wait as well: the switch is already saved, and a process killed during the wait
        // would come back to the old horizons under the new source.
        withContext(Dispatchers.IO) { clearProfiles() }
        inFlight?.cancelAndJoin()
        namingJob?.cancelAndJoin()
        offerMemory.clear()
        _lastRunStats.value = null
        withContext(Dispatchers.IO) { clearProfiles() }
    }

    private fun publish(profile: HorizonProfile) {
        _profile.value = profile
        _state.value = HorizonState.Ready(profile)
    }

    /** Every tile the search radius can reach from [location]. */
    fun tilesFor(location: GeoLocation, settings: HorizonSettings): List<DemTileKey> {
        val rangeMeters = settings.maxRangeMeters
        val latSpan = rangeMeters / HorizonProfileCalculator.EARTH_RADIUS_METERS * (180.0 / Math.PI)
        // Longitude degrees shrink towards the poles; the guard keeps the divisor away from zero so
        // an observer in Svalbard asks for a sane number of tiles instead of the whole parallel.
        val cosLat = cos(location.latitude * Math.PI / 180.0).coerceAtLeast(MIN_COS_LATITUDE)
        val lonSpan = latSpan / cosLat

        return DemTileKey.coveringBox(
            minLatitude = (location.latitude - latSpan).coerceIn(-90.0, 89.999),
            maxLatitude = (location.latitude + latSpan).coerceIn(-90.0, 89.999),
            minLongitude = location.longitude - lonSpan,
            maxLongitude = location.longitude + lonSpan,
        )
    }

    /** Tiles the search radius needs that are not on disk yet; [compact] as a run would ask for them. */
    fun missingTilesFor(location: GeoLocation, settings: HorizonSettings, compact: Boolean): List<DemTileKey> =
        cache.missing(
            DemResolutionPolicy.requests(location.latitude, location.longitude, tilesFor(location, settings), compact),
        ).map { it.key }

    suspend fun importTile(uri: Uri): DemTileImporter.Result = withContext(Dispatchers.IO) {
        importer.import(uri, cache).also { if (it is DemTileImporter.Result.Imported) lastRequest = null }
    }

    fun cachedTileBytes(): Long = cache.totalBytes()

    fun getDemCacheSizeBytes(): Long = cache.totalBytes()

    fun getProfilesSizeBytes(): Long =
        profileDirectory.listFiles()?.filter { it.extension == "bin" }?.sumOf { it.length() } ?: 0L

    fun storedProfileCount(): Int = profileDirectory.listFiles()?.count { it.extension == "bin" } ?: 0

    fun getStoredProfileCount(): Int = storedProfileCount()

    fun getDemOfflineSizeBytes(): Long = offlineRegionRepository.getOfflineSizeBytes()

    fun getOfflineRegionCount(): Int = offlineRegionRepository.getRegionCount()

    /** Returns a current snapshot of disk metrics for DEM tile caches, offline regions, and computed horizon profiles. */
    fun getStorageMetrics(): StorageMetrics = StorageMetrics(
        demCacheSizeBytes = getDemCacheSizeBytes(),
        demCacheLimitBytes = DemTileCache.DEFAULT_MAX_BYTES,
        profilesSizeBytes = getProfilesSizeBytes(),
        profileCount = storedProfileCount(),
        demOfflineSizeBytes = getDemOfflineSizeBytes(),
        offlineRegionCount = getOfflineRegionCount(),
    )

    /**
     * Safely drops every downloaded DEM tile. Cancels any in-flight download or calculation first
     * to avoid race conditions or torn file reads. Computed profiles are untouched.
     */
    fun clearDemCache() {
        inFlight?.cancel()
        inFlight = null
        cache.clear()
        landmarkCache.clear()
        _activeTileCount.value = 0
        _effectiveRangeKm.value = null
        lastRequest = null
    }

    /** Drops every downloaded tile. Computed profiles are untouched: they cost nothing and are the point. */
    fun clearTileCache() = clearDemCache()

    /** Drops all stored horizon profiles and automatic radii from filesDir/horizons/ and invalidates in-memory profile. */
    fun clearProfiles() {
        profileDirectory.listFiles()?.filter { it.extension == "bin" || it.extension == "part" || it.name.startsWith("auto-range_") }?.forEach { it.delete() }
        estimatedRangeKm.clear()
        _profile.value = null
        invalidate()
    }

    /** Drops every computed profile as well, returning the feature to a fresh state. */
    fun clearEverything() {
        clearDemCache()
        clearProfiles()
        notifications.cancel()
    }

    private fun profileFile(location: GeoLocation, settings: HorizonSettings) = File(
        profileDirectory,
        HorizonProfileCodec.fileName(
            latitude = roundPosition(location.latitude),
            longitude = roundPosition(location.longitude),
            maxRangeKm = settings.maxRangeKm,
            eyeHeightCm = settings.eyeHeightCm,
        ),
    )

    private fun readStoredProfile(location: GeoLocation, settings: HorizonSettings): HorizonProfile? {
        val file = profileFile(location, settings)
        if (!file.isFile) return null
        return try {
            // An unusable cached profile is treated as no cache at all, so a flat one written by an
            // earlier run is recomputed instead of being served back forever.
            file.inputStream().use { HorizonProfileCodec.read(it) }?.takeIf { it.isUsable }
        } catch (e: IOException) {
            null
        }
    }

    private fun writeStoredProfile(profile: HorizonProfile, settings: HorizonSettings) {
        try {
            profileDirectory.mkdirs()
            // Temp file then atomic move: this also rewrites an already good profile when names are
            // added, and a kill or full disk halfway through a direct write left a truncated file that
            // reads as null, losing the skyline and the DEM download behind it.
            val temporary = File.createTempFile("profile-", ".part", profileDirectory)
            try {
                temporary.outputStream().use { HorizonProfileCodec.write(it, profile) }
                Files.move(
                    temporary.toPath(),
                    profileFile(profile.observer, settings).toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } finally {
                temporary.delete()
            }
        } catch (e: IOException) {
            // A profile that cannot be cached is still a profile that can be drawn. Losing the cache
            // costs a recomputation next time; failing the screen over it would cost the feature.
            Log.w(TAG, "cannot cache horizon profile: ${e.logClass}", e.inDebug())
        }
    }

    companion object {
        private const val TAG = "HorizonRepository"

        /** Stands in for "work it out yourself" in the de-duplication key. Not a real radius. */
        private const val AUTO_RANGE_REQUEST = -1

        /** Positions arrive every second; a full tile that could not be had is asked for at most this often. */
        private const val APPROXIMATE_RETRY_MS = 30_000L

        @Volatile
        private var instance: HorizonRepository? = null

        /**
         * The one repository for the whole process.
         *
         * A singleton for the same reason [com.dazix.caelis.data.SessionRepository] is one: three
         * screens care about the same state. With one instance per view model, opening Settings and
         * then Sun AR started the same 26 MB download twice, and both would have driven the same
         * progress notification from different coroutines.
         *
         * Its scope outlives every view model on purpose — a download must survive leaving the
         * screen that started it, which is precisely when the phone goes into a pocket.
         */
        fun getInstance(context: Context): HorizonRepository =
            instance ?: synchronized(this) {
                instance ?: HorizonRepository(
                    context = context.applicationContext,
                    settingsStore = SettingsStore(context.applicationContext),
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
                ).also { instance = it }
            }

        /** About 110 m of latitude: close enough that the skyline has not meaningfully moved. */
        private const val POSITION_ROUNDING = 1000.0

        private const val MIN_COS_LATITUDE = 0.05

        fun roundPosition(value: Double): Double = Math.round(value * POSITION_ROUNDING) / POSITION_ROUNDING
    }
}
