package com.dazix.caelis.ui.forecast

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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
import com.dazix.caelis.domain.location.Observer
import com.dazix.caelis.domain.location.ObserverPolicy
import com.dazix.caelis.domain.location.PlaceScreen
import com.dazix.caelis.domain.location.SavedPlace
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.domain.solar.SolarDayTimesCalculator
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

/** What the forecast screen draws. */
data class ForecastUiState(
    /** The chosen saved place as an observer; null until the user picks one. */
    val observer: Observer?,
    val state: ForecastState,
    val days: List<ForecastDay>,
    val aurora: AuroraOutlook?,
    val selectedDay: Int,
    /** The viewpoint's height for the sea-of-fog verdict, null when there is none. */
    val elevationMeters: Double?,
    val places: List<SavedPlace>,
)

/**
 * The forecast is asked for a saved place only, never for the phone's own position: the user chooses
 * what a third party learns, and GPS is not even started on this screen. Without a chosen place
 * nothing is fetched.
 */
class ForecastViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    private val repository = ForecastRepository.getInstance(application)
    private val placeRepository = SavedPlaceRepository.getInstance(application)
    private val horizonRepository = HorizonRepository.getInstance(application)

    private val selectedDayState = MutableStateFlow(0)
    private val planned = MutableStateFlow<Pair<List<ForecastDay>, AuroraOutlook?>>(emptyList<ForecastDay>() to null)

    private val observer: StateFlow<Observer?> = placeRepository.placeFor(PlaceScreen.FORECAST)
        .map { place -> place?.let(::observerAt) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, placeRepository.placeFor(PlaceScreen.FORECAST).value?.let(::observerAt))

    /**
     * The viewpoint's height for the sea of fog: the terrain profile's ground under the place when the
     * shared profile is this spot's (exact, from the elevation model, plus the eye). Without one,
     * [viewpointHeight] falls back to the height Open-Meteo reports for the place itself.
     */
    private val elevation: StateFlow<Double?> = combine(observer, horizonRepository.state) { obs, h ->
        val profile = (h as? HorizonState.Ready)?.profile
        if (obs != null && profile != null && ObserverPolicy.profileBelongsTo(profile, obs.location)) {
            Math.round((profile.observerGroundElevationMeters + profile.eyeHeightMeters) / 10.0) * 10.0
        } else {
            null
        }
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val uiState: StateFlow<ForecastUiState> = combine(
        observer,
        repository.state,
        planned,
        combine(selectedDayState, elevation) { d, e -> d to e },
        placeRepository.places,
    ) { obs, state, (days, aurora), (day, elev), places ->
        ForecastUiState(
            observer = obs,
            // A forecast left over from a place that is no longer chosen is not this screen's.
            state = if (obs == null) ForecastState.Idle else state,
            days = if (obs == null) emptyList() else days,
            aurora = if (obs == null) null else aurora,
            selectedDay = day.coerceIn(0, (days.size - 1).coerceAtLeast(0)),
            elevationMeters = viewpointHeight(elev, (state as? ForecastState.Ready)?.data),
            places = places,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        ForecastUiState(observer.value, ForecastState.Idle, emptyList(), null, 0, null, emptyList()),
    )

    init {
        // Ask whenever the place or the consent changes; the repository decides whether that means the
        // cache, a download or nothing at all. A consent change restarts even a download in flight for the
        // same place, so a withdrawal ends as Declined, not as the forecast that download brings.
        viewModelScope.launch {
            var lastConsent: Any? = Unset
            combine(observer, settingsStore.forecastConsent) { o, consent -> o to consent }
                .collect { (o, consent) ->
                    val consentChanged = lastConsent !== Unset && lastConsent != consent
                    lastConsent = consent
                    if (o != null) request(o.location, o.zone, force = false, restart = consentChanged)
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
                        ForecastPlanner.days(data, o.location, o.zone, viewpointHeight(e, data), LocalDate.now(o.zone))
                    }
                }
            }
        }
    }

    /**
     * The terrain profile's height when there is one, else the place's own height as Open-Meteo reports
     * it. The place is sent as entered, so that height is the elevation model's at the place itself
     * (Sněžka 1571 m for 1603), not a valley's: good enough to look down on a fog layer, and the sea of
     * fog no longer needs the place opened in Sun AR first.
     */
    private fun viewpointHeight(profileHeight: Double?, data: ForecastData?): Double? =
        profileHeight ?: data?.local?.elevationMeters

    private fun observerAt(place: SavedPlace): Observer =
        // GeoLocation.DEFAULT is never used: with a place, the policy takes the place's position and zone.
        ObserverPolicy.observe(GeoLocation.DEFAULT, false, place, ZoneId.systemDefault())

    private fun request(location: GeoLocation, zone: ZoneId, force: Boolean, restart: Boolean = force) {
        val today = SolarDayTimesCalculator.calculate(LocalDate.now(zone), location, zone)
        val points = ForecastRequest.points(
            ForecastRequest.place(location.latitude, location.longitude),
            today.sunriseAzimuth,
            today.sunsetAzimuth,
        )
        repository.refresh(points, force = force, restart = restart)
    }

    fun refresh() {
        observer.value?.let { request(it.location, it.zone, force = true) }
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

    fun savePlace(place: SavedPlace) {
        viewModelScope.launch { placeRepository.save(place) }
    }

    fun deletePlace(id: String) {
        viewModelScope.launch { placeRepository.delete(id) }
    }

    private object Unset
}
