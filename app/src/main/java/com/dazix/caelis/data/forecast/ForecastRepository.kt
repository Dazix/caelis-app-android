package com.dazix.caelis.data.forecast

import android.content.Context
import android.util.Log
import com.dazix.caelis.data.SettingsStore
import com.dazix.caelis.data.horizon.NetworkAvailability
import com.dazix.caelis.data.horizon.inDebug
import com.dazix.caelis.data.horizon.logClass
import com.dazix.caelis.domain.forecast.ForecastData
import com.dazix.caelis.domain.forecast.ForecastPoints
import com.dazix.caelis.domain.forecast.ForecastRequest
import com.dazix.caelis.domain.forecast.KpSlot
import com.dazix.caelis.domain.forecast.WeatherSeries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant

/** What the forecast screen can show right now. */
sealed interface ForecastState {
    data object Idle : ForecastState

    /** Never asked: the screen offers the consent card and fetches nothing. */
    data object NeedsConsent : ForecastState

    /** Said no in Settings; a cached forecast is not shown either, it would only grow older unseen. */
    data object Declined : ForecastState

    /** A build without the INTERNET permission: the feature cannot exist there. */
    data object NoInternetPermission : ForecastState

    data object Loading : ForecastState

    /**
     * [data] is what there is; [stale] when it is older than its time to live, [error] why the refresh
     * that should have replaced it failed (null after a fresh download). [refreshing] while a download
     * that may replace it is still running: nothing has failed yet, so the screen must not say so.
     */
    data class Ready(
        val data: ForecastData,
        val stale: Boolean,
        val error: Failure? = null,
        val refreshing: Boolean = false,
    ) : ForecastState

    data class Failed(val failure: Failure) : ForecastState

    enum class Failure { OFFLINE, SERVER, MALFORMED }
}

/**
 * Downloads, caches and serves the forecast. Process singleton like `HorizonRepository`: the screen
 * comes and goes, a download in flight should not start twice or die with it.
 *
 * Cache: `cacheDir/forecast/`, not backed up and reclaimable by Android, which is right for data that
 * is worthless after a day. The weather file is named by [ForecastRequest.cacheKey] (a hash, so no
 * position is spelled out on disk or in a log), written atomically. Nothing here logs a position.
 */
class ForecastRepository internal constructor(
    private val directory: File,
    private val client: ForecastClient,
    private val consent: suspend () -> Boolean?,
    private val hasInternetPermission: () -> Boolean,
    private val clock: () -> Instant = Instant::now,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    private val _state = MutableStateFlow<ForecastState>(ForecastState.Idle)
    val state: StateFlow<ForecastState> = _state.asStateFlow()

    private val lock = Mutex()
    private var job: Job? = null
    private var lastKey: String? = null

    /**
     * Shows what is cached for [points] at once, then downloads if it is due (or [force]). A repeated
     * call for the same points leaves a load in flight alone unless [restart]: a consent change must,
     * or a withdrawal during a download would end showing that download instead of Declined.
     */
    fun refresh(points: ForecastPoints, force: Boolean = false, restart: Boolean = force) {
        val key = ForecastRequest.cacheKey(points)
        if (!restart && key == lastKey && job?.isActive == true) return
        job?.cancel()
        lastKey = key
        job = scope.launch { load(points, force) }
    }

    /** The work of [refresh], suspending; published to [state] and returned. */
    suspend fun load(points: ForecastPoints, force: Boolean = false): ForecastState = lock.withLock {
        val result = loadLocked(points, force)
        _state.value = result
        result
    }

    private suspend fun loadLocked(points: ForecastPoints, force: Boolean): ForecastState {
        if (!hasInternetPermission()) return ForecastState.NoInternetPermission
        val agreed = try {
            consent()
        } catch (e: IOException) {
            // An unreadable settings store is "no", never a guess in favour of the network.
            Log.w(TAG, "consent unreadable: ${e.logClass}", e.inDebug())
            false
        }
        when (agreed) {
            null -> return ForecastState.NeedsConsent
            false -> return ForecastState.Declined
            true -> Unit
        }
        val key = ForecastRequest.cacheKey(points)
        val weatherFile = File(directory, "weather_$key.json")
        val kpFile = File(directory, KP_FILE)
        val now = clock()

        val cached = readCached(weatherFile, kpFile, points)
        val weatherDue = force || cached == null || age(cached.weatherFetchedAt, now) >= WEATHER_TTL
        val kpDue = force || cached?.kpFetchedAt == null || age(cached.kpFetchedAt, now) >= KP_TTL
        if (!weatherDue && !kpDue) return ForecastState.Ready(cached, stale = false)
        // The cache is shown while the download runs. Stale by its age, never by `force`: a refresh tap
        // once showed "refresh failed" for the length of every successful download.
        _state.value = if (cached != null) {
            ForecastState.Ready(cached, stale = age(cached.weatherFetchedAt, now) >= WEATHER_TTL, refreshing = true)
        } else {
            ForecastState.Loading
        }

        var failure: ForecastState.Failure? = null
        var weather: List<WeatherSeries>? = null
        var weatherAt: Instant? = cached?.weatherFetchedAt
        if (weatherDue) {
            try {
                val bytes = client.fetchWeather(points)
                val parsed = ForecastCodec.parseWeather(bytes)
                // Checked before it is kept: a response for the wrong number of points would put one
                // place's sky on another's horizon.
                if (parsed.size != points.all.size) throw ForecastCodec.MalformedException("point count")
                writeAtomically(weatherFile, bytes)
                weather = parsed
                weatherAt = now
            } catch (e: IOException) {
                failure = failureOf(e)
                Log.w(TAG, "weather fetch failed: ${e.logClass}", e.inDebug())
            }
        }
        var kp: List<KpSlot>? = null
        var kpAt: Instant? = cached?.kpFetchedAt
        if (kpDue) {
            try {
                val bytes = client.fetchKp()
                kp = ForecastCodec.parseKp(bytes)
                writeAtomically(kpFile, bytes)
                kpAt = now
            } catch (e: IOException) {
                // The aurora is one card of five: a failed Kp download leaves the weather standing.
                Log.w(TAG, "kp fetch failed: ${e.logClass}", e.inDebug())
            }
        }

        val series = weather ?: cached?.allSeries
            ?: return ForecastState.Failed(failure ?: ForecastState.Failure.SERVER)
        val data = assemble(series, points, kp ?: cached?.kp.orEmpty(), weatherAt ?: now, kpAt)
        val stale = weather == null && weatherDue
        sweep(keep = weatherFile)
        return ForecastState.Ready(data, stale = stale, error = if (stale) failure else null)
    }

    private fun failureOf(e: IOException): ForecastState.Failure = when (e) {
        is ForecastCodec.MalformedException -> ForecastState.Failure.MALFORMED
        is ForecastClient.ServerException -> ForecastState.Failure.SERVER
        else -> ForecastState.Failure.OFFLINE
    }

    private fun assemble(
        series: List<WeatherSeries>,
        points: ForecastPoints,
        kp: List<KpSlot>,
        weatherAt: Instant,
        kpAt: Instant?,
    ): ForecastData {
        val sunriseCount = points.towardSunrise.size
        val sunsetCount = points.towardSunset.size
        return ForecastData(
            local = series.first(),
            towardSunrise = series.drop(1).take(sunriseCount),
            towardSunset = series.drop(1 + sunriseCount).take(sunsetCount),
            surroundings = series.drop(1 + sunriseCount + sunsetCount),
            kp = kp,
            weatherFetchedAt = weatherAt,
            kpFetchedAt = kpAt,
        )
    }

    private suspend fun readCached(weatherFile: File, kpFile: File, points: ForecastPoints): ForecastData? =
        withContext(Dispatchers.IO) {
            try {
                if (!weatherFile.isFile) return@withContext null
                val series = ForecastCodec.parseWeather(weatherFile.readBytes())
                if (series.size != points.all.size) return@withContext null
                val kpOk = kpFile.isFile
                val kp = if (kpOk) ForecastCodec.parseKp(kpFile.readBytes()) else emptyList()
                assemble(
                    series,
                    points,
                    kp,
                    Instant.ofEpochMilli(weatherFile.lastModified()),
                    if (kpOk) Instant.ofEpochMilli(kpFile.lastModified()) else null,
                )
            } catch (e: IOException) {
                Log.w(TAG, "cache unreadable: ${e.logClass}", e.inDebug())
                null
            }
        }

    private fun age(at: Instant, now: Instant): Duration = Duration.between(at, now)

    /** Temporary file + rename: a crash mid-write keeps the old forecast, never half of a new one. */
    private suspend fun writeAtomically(target: File, bytes: ByteArray) = withContext(Dispatchers.IO) {
        directory.mkdirs()
        val temp = File.createTempFile(target.name, ".part", directory)
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) throw IOException("rename failed")
            }
            // The fetch time is the file's own: no clock of ours is written anywhere.
            target.setLastModified(clock().toEpochMilli())
        } catch (e: IOException) {
            temp.delete()
            throw e
        }
    }

    /** Keeps the newest few places' forecasts; switching back and forth between two stays instant. */
    private fun sweep(keep: File) {
        val files = directory.listFiles { f -> f.name.startsWith("weather_") } ?: return
        files.sortedByDescending { it.lastModified() }
            .filter { it != keep }
            .drop(MAX_CACHED_PLACES - 1)
            .forEach { it.delete() }
        directory.listFiles { f -> f.name.endsWith(".part") && clock().toEpochMilli() - f.lastModified() > STALE_PART_MS }
            ?.forEach { it.delete() }
    }

    companion object {
        private const val TAG = "Forecast"
        const val DIRECTORY = "forecast"
        private const val KP_FILE = "kp.json"
        val WEATHER_TTL: Duration = Duration.ofHours(1)
        val KP_TTL: Duration = Duration.ofMinutes(30)
        private const val MAX_CACHED_PLACES = 6
        private const val STALE_PART_MS = 10L * 60 * 1000

        @Volatile
        private var instance: ForecastRepository? = null

        fun getInstance(context: Context): ForecastRepository =
            instance ?: synchronized(this) {
                instance ?: run {
                    val app = context.applicationContext
                    val settings = SettingsStore(app)
                    ForecastRepository(
                        directory = File(app.cacheDir, DIRECTORY),
                        // Read on every request, never captured: withdrawing consent stops the next one.
                        client = ForecastClient(consent = { settings.currentForecastConsent() == true }),
                        consent = { settings.currentForecastConsent() },
                        hasInternetPermission = { NetworkAvailability.hasInternetPermission(app) },
                    )
                }.also { instance = it }
            }
    }
}
