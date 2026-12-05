package com.dazix.caelis.ui.forecast

import android.Manifest
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dazix.caelis.ar.SolarLocationProvider
import com.dazix.caelis.data.SettingsStore
import com.dazix.caelis.data.forecast.ForecastRepository
import com.dazix.caelis.data.forecast.ForecastState
import com.dazix.caelis.data.horizon.HorizonRepository
import com.dazix.caelis.data.horizon.HorizonState
import com.dazix.caelis.data.location.SavedPlaceRepository
import com.dazix.caelis.domain.forecast.AuroraOutlook
import com.dazix.caelis.domain.forecast.ForecastData
import com.dazix.caelis.domain.forecast.ForecastDay
import com.dazix.caelis.domain.forecast.ForecastPlanner
import com.dazix.caelis.domain.forecast.ForecastRequest
import com.dazix.caelis.domain.forecast.RoundedPoint
import com.dazix.caelis.domain.location.Observer
import com.dazix.caelis.domain.location.ObserverPolicy
import com.dazix.caelis.domain.location.PlaceScreen
import com.dazix.caelis.domain.location.SavedPlace
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.domain.solar.SolarDayTimesCalculator
import com.dazix.caelis.ui.Permissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/** Where the forecast's position stands when it is the phone's own. */
enum class ForecastLocation {
    /** A saved place is shown; no position of the phone is involved. */
    PLACE,

    /** "My location" is chosen, but the app may not read the position. */
    NEEDS_PERMISSION,

    /** "My location" is chosen and allowed; no recent position yet. */
    LOCATING,

    /** "My location" with a recent position: the observer is the phone. */
    FOUND,
}

/** What the forecast screen draws. */
data class ForecastUiState(
    /** The place or the phone as an observer; null until there is one (see [location]). */
    val observer: Observer?,
    val location: ForecastLocation,
    val state: ForecastState,
    val days: List<ForecastDay>,
    val aurora: AuroraOutlook?,
    val selectedDay: Int,
    /** The viewpoint's height for the sea-of-fog verdict, null when there is none. */
    val elevationMeters: Double?,
    val places: List<SavedPlace>,
    val placeSyncEnabled: Boolean,
    /** The phone's position for the places sheet's "use my location" fill, null without a recent one. */
    val gpsLocation: GeoLocation?,
)

/**
 * The forecast is asked for the place the user chose, like the AR screens: a saved place, sent as
 * entered, or "My location", sent only rounded to ~10 km ([ForecastRequest.approximate]). The screen
 * asks for approximate location permission only, and reads the position only while it is resumed and
 * "My location" is chosen. Without a place or a recent position nothing is fetched: the default
 * position of the location provider must never reach a request.
 */
class ForecastViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    private val repository = ForecastRepository.getInstance(application)
    private val placeRepository = SavedPlaceRepository.getInstance(application)
    private val horizonRepository = HorizonRepository.getInstance(application)
    private val locationProvider = SolarLocationProvider(application)

    private val selectedDayState = MutableStateFlow(0)
    private val planned = MutableStateFlow<Pair<List<ForecastDay>, AuroraOutlook?>>(emptyList<ForecastDay>() to null)
    private val locationPermitted = MutableStateFlow(hasLocationPermission())
    private val resumed = MutableStateFlow(false)

    private val place: StateFlow<SavedPlace?> = placeRepository.placeFor(PlaceScreen.FORECAST)

    private val locationStatus: StateFlow<ForecastLocation> =
        combine(place, locationPermitted, locationProvider.hasRecentPosition) { p, permitted, recent ->
            when {
                p != null -> ForecastLocation.PLACE
                !permitted -> ForecastLocation.NEEDS_PERMISSION
                !recent -> ForecastLocation.LOCATING
                else -> ForecastLocation.FOUND
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, ForecastLocation.PLACE)

    /**
     * The observer. The phone's position moves every second, but only its ~10 km cell reaches a request,
     * so a new observer is made only when the cell changes: the first exact position in a cell is kept
     * for the Sun's times and for matching the terrain profile, both on the device.
     */
    private val observer: StateFlow<Observer?> =
        combine(place, locationStatus, locationProvider.location) { p, status, gps ->
            when {
                p != null -> observerAt(p)
                status == ForecastLocation.FOUND -> ObserverPolicy.observe(gps, true, null, ZoneId.systemDefault())
                else -> null
            }
        }.distinctUntilChanged { a, b -> identity(a) == identity(b) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, place.value?.let(::observerAt))

    /**
     * The viewpoint's height for the sea of fog: the terrain profile's ground under the observer when the
     * shared profile is this spot's (exact, from the elevation model, plus the eye). Without one,
     * [viewpointHeight] falls back to the height Open-Meteo reports for a saved place.
     */
    private val elevation: StateFlow<Double?> = combine(observer, horizonRepository.state) { obs, h ->
        val profile = (h as? HorizonState.Ready)?.profile
        if (obs != null && profile != null && ObserverPolicy.profileBelongsTo(profile, obs.location)) {
            Math.round((profile.observerGroundElevationMeters + profile.eyeHeightMeters) / 10.0) * 10.0
        } else {
            null
        }
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val placeSync: StateFlow<Boolean> = placeRepository.selection.map { it.sync }
        .stateIn(viewModelScope, SharingStarted.Eagerly, placeRepository.selection.value.sync)

    private val gpsForSheet: StateFlow<GeoLocation?> =
        combine(locationProvider.location, locationProvider.hasRecentPosition) { loc, recent -> loc.takeIf { recent } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val uiState: StateFlow<ForecastUiState> = combine(
        combine(observer, locationStatus, settingsStore.forecastConsent) { o, l, c -> Triple(o, l, c) },
        repository.state,
        planned,
        combine(selectedDayState, elevation) { d, e -> d to e },
        combine(placeRepository.places, placeSync, gpsForSheet) { p, s, g -> Triple(p, s, g) },
    ) { (obs, location, consent), state, (days, aurora), (day, elev), (places, sync, gps) ->
        ForecastUiState(
            observer = obs,
            location = location,
            // Without an observer nothing was asked, so the consent is read here: the question comes
            // before the location permission, which is pointless if the forecast may not go online.
            // A forecast left over from a place that is no longer chosen is not this screen's.
            state = if (obs != null) {
                state
            } else {
                when (consent) {
                    null -> ForecastState.NeedsConsent
                    false -> ForecastState.Declined
                    true -> ForecastState.Idle
                }
            },
            days = if (obs == null) emptyList() else days,
            aurora = if (obs == null) null else aurora,
            selectedDay = day.coerceIn(0, (days.size - 1).coerceAtLeast(0)),
            elevationMeters = obs?.let { viewpointHeight(it, elev, (state as? ForecastState.Ready)?.data) },
            places = places,
            placeSyncEnabled = sync,
            gpsLocation = gps,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        ForecastUiState(observer.value, locationStatus.value, ForecastState.Idle, emptyList(), null, 0, null, emptyList(), false, null),
    )

    init {
        // Ask whenever the observer or the consent changes; the repository decides whether that means the
        // cache, a download or nothing at all. A consent change restarts even a download in flight for the
        // same place, so a withdrawal ends as Declined, not as the forecast that download brings.
        viewModelScope.launch {
            var lastConsent: Any? = Unset
            combine(observer, settingsStore.forecastConsent) { o, consent -> o to consent }
                .collect { (o, consent) ->
                    val consentChanged = lastConsent !== Unset && lastConsent != consent
                    lastConsent = consent
                    if (o != null) request(o, force = false, restart = consentChanged)
                }
        }
        // Re-plan whenever data, place or height change. Planning walks the Sun and Moon for 7 days: off main.
        viewModelScope.launch {
            combine(repository.state, observer, elevation) { s, o, e -> Triple(s, o, e) }.collect { (s, o, e) ->
                val data = (s as? ForecastState.Ready)?.data
                planned.value = if (data == null || o == null) {
                    emptyList<ForecastDay>() to null
                } else {
                    withContext(Dispatchers.Default) {
                        ForecastPlanner.days(data, o.location, o.zone, viewpointHeight(o, e, data), LocalDate.now(o.zone))
                    }
                }
            }
        }
        // The position is read only while the screen is in front, "My location" is chosen and allowed,
        // and the forecast may go online at all.
        viewModelScope.launch {
            combine(resumed, place, locationPermitted, settingsStore.forecastConsent) { r, p, permitted, consent ->
                r && p == null && permitted && consent == true
            }
                .distinctUntilChanged()
                .collect { wanted -> if (wanted) locationProvider.startUpdates() else locationProvider.stopUpdates() }
        }
    }

    /**
     * The terrain profile's height when there is one; else, for a saved place, its height as Open-Meteo
     * reports it. The place is sent as entered, so that height is the elevation model's at the place
     * itself (Sněžka 1571 m for 1603). The phone's own position is sent rounded to ~10 km, so the height
     * reported there is somewhere else's: without a profile it has none, and the sea of fog says so.
     */
    private fun viewpointHeight(observer: Observer, profileHeight: Double?, data: ForecastData?): Double? =
        profileHeight ?: if (observer.isVirtual) data?.local?.elevationMeters else null

    private fun observerAt(place: SavedPlace): Observer =
        // GeoLocation.DEFAULT is never used: with a place, the policy takes the place's position and zone.
        ObserverPolicy.observe(GeoLocation.DEFAULT, false, place, ZoneId.systemDefault())

    /** What a request would carry for [observer]: the saved place itself, or the phone's ~10 km cell. */
    private fun identity(observer: Observer?): Any? = observer?.let { it.place ?: sentPoint(it) }

    private fun sentPoint(observer: Observer): RoundedPoint {
        val loc = observer.location
        return if (observer.isVirtual) {
            ForecastRequest.place(loc.latitude, loc.longitude)
        } else {
            ForecastRequest.approximate(loc.latitude, loc.longitude)
        }
    }

    private fun request(observer: Observer, force: Boolean, restart: Boolean = force) {
        val today = SolarDayTimesCalculator.calculate(LocalDate.now(observer.zone), observer.location, observer.zone)
        val points = ForecastRequest.points(sentPoint(observer), today.sunriseAzimuth, today.sunsetAzimuth)
        repository.refresh(points, force = force, restart = restart)
    }

    private fun hasLocationPermission(): Boolean {
        val app = getApplication<Application>()
        return Permissions.granted(app, Manifest.permission.ACCESS_COARSE_LOCATION) ||
            Permissions.granted(app, Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun refresh() {
        observer.value?.let { request(it, force = true) }
    }

    fun onResume() {
        locationPermitted.value = hasLocationPermission()
        resumed.value = true
    }

    fun onPause() {
        resumed.value = false
    }

    /** After the permission dialog, whatever the answer. */
    fun onLocationPermissionResult() {
        locationPermitted.value = hasLocationPermission()
    }

    fun answerConsent(granted: Boolean) {
        viewModelScope.launch { settingsStore.setForecastConsent(granted) }
    }

    fun selectDay(index: Int) {
        selectedDayState.value = index
    }

    fun selectPlace(id: String?) {
        viewModelScope.launch { placeRepository.select(PlaceScreen.FORECAST, id) }
    }

    fun setPlaceSync(sync: Boolean) {
        viewModelScope.launch { placeRepository.setSync(sync, PlaceScreen.FORECAST) }
    }

    fun savePlace(place: SavedPlace) {
        viewModelScope.launch { placeRepository.save(place) }
    }

    fun deletePlace(id: String) {
        viewModelScope.launch { placeRepository.delete(id) }
    }

    override fun onCleared() {
        locationProvider.stopUpdates()
    }

    private object Unset
}
