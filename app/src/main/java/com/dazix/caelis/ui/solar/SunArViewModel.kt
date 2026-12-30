package com.dazix.caelis.ui.solar

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dazix.caelis.BuildConfig
import com.dazix.caelis.ar.AlignDiagnostics
import com.dazix.caelis.ar.CameraFovCalculator
import com.dazix.caelis.ar.CameraFrameGeometry
import com.dazix.caelis.ar.DeviceOrientation
import com.dazix.caelis.ar.FovResult
import com.dazix.caelis.ar.FrameGrabber
import com.dazix.caelis.ar.OrientationTracker
import com.dazix.caelis.ar.SkylineAligner
import com.dazix.caelis.ar.SolarLocationProvider
import com.dazix.caelis.ar.pose.SensorPose
import com.dazix.caelis.ar.pose.SensorPoseSource
import com.dazix.caelis.data.HorizonSettings
import com.dazix.caelis.data.SettingsStore
import com.dazix.caelis.data.horizon.DemTileImporter
import com.dazix.caelis.data.horizon.DemRunStats
import com.dazix.caelis.data.horizon.HorizonRepository
import com.dazix.caelis.data.horizon.HorizonState
import com.dazix.caelis.domain.arframe.LatestRequestGate
import com.dazix.caelis.domain.horizon.AutoAlignPolicy
import com.dazix.caelis.domain.horizon.HeadingRefinePolicy
import com.dazix.caelis.domain.horizon.HorizonProfile
import com.dazix.caelis.domain.horizon.StillnessDetector
import com.dazix.caelis.domain.horizon.SkylineRefusal
import com.dazix.caelis.data.location.SavedPlaceRepository
import com.dazix.caelis.domain.location.Observer
import com.dazix.caelis.domain.location.ObserverPolicy
import com.dazix.caelis.domain.location.PlaceScreen
import com.dazix.caelis.domain.location.SavedPlace
import com.dazix.caelis.domain.solar.BubbleInterval
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.domain.solar.LunarCoordinates
import com.dazix.caelis.domain.solar.LunarPositionCalculator
import com.dazix.caelis.domain.solar.LunarTrajectory
import com.dazix.caelis.domain.solar.LunarTrajectoryPlanner
import com.dazix.caelis.domain.solar.SolarCoordinates
import com.dazix.caelis.domain.solar.SolarPositionCalculator
import com.dazix.caelis.domain.solar.SolarTrajectory
import com.dazix.caelis.domain.solar.SolarTrajectoryPlanner
import com.dazix.caelis.domain.solar.TerrainEvent
import com.dazix.caelis.domain.solar.TerrainRiseSetCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/**
 * When the Sun actually clears, and is lost behind, the real terrain — as opposed to the flat-Earth
 * times in [SolarTrajectory].
 *
 * [hiddenAllDay] is its own field rather than "both times are null", because a north-facing gorge in
 * winter is a real answer worth saying out loud, and it looks exactly like a failed computation
 * otherwise.
 */
data class TerrainTimes(
    val sunrise: TerrainEvent? = null,
    val sunset: TerrainEvent? = null,
    val hiddenAllDay: Boolean = false,
    val moonrise: TerrainEvent? = null,
    val moonset: TerrainEvent? = null,
    val moonHiddenAllDay: Boolean = false,
    /** Whether these were computed against a drawn skyline at all; false means "use the almanac". */
    val terrainActive: Boolean = false,
) {
    /** Whether the day summary has a terrain row to show (the Sun only, as it always did). */
    val hasAny: Boolean get() = sunrise != null || sunset != null || hiddenAllDay
}

/**
 * What came of pressing "align automatically".
 *
 * Every unsuccessful case is its own value rather than a bare null, because the reason is the useful
 * part: "point at a skyline" and "switch the terrain layer on" ask for different things from a user
 * standing in a field.
 */
sealed interface AutoAlignResult {
    /** A frame has been asked for and is being matched. */
    data object Working : AutoAlignResult

    /** No terrain profile yet, so there is nothing to align against. */
    data object NoProfile : AutoAlignResult

    /** The camera is not bound — no permission, or it failed to open. */
    data object NoCamera : AutoAlignResult

    /**
     * Nothing in the frame looked like this terrain's skyline: fog, darkness, a wall, a fit that did
     * not stand out. [reason] is the gate that refused it, null when it is not known.
     */
    data class NoSkyline(val reason: SkylineRefusal? = null) : AutoAlignResult

    /**
     * The calibration has been moved onto the skyline.
     *
     * @param azimuthDetermined false when the terrain in view was too flat to pin the compass, so
     *   only the vertical half of the correction was applied.
     */
    data class Aligned(val residualDegrees: Double, val azimuthDetermined: Boolean) : AutoAlignResult
}

data class SunArUiState(
    val selectedDate: LocalDate = LocalDate.now(),
    val isToday: Boolean = true,
    val bubbleInterval: BubbleInterval = BubbleInterval.ONE_HOUR,
    val location: GeoLocation = GeoLocation.DEFAULT,
    val hasGpsFix: Boolean = false,
    val trajectory: SolarTrajectory = SolarTrajectoryPlanner.planTrajectory(
        LocalDate.now(),
        GeoLocation.DEFAULT,
        BubbleInterval.ONE_HOUR,
    ),
    val lunarTrajectory: LunarTrajectory = LunarTrajectoryPlanner.planTrajectory(
        LocalDate.now(),
        GeoLocation.DEFAULT,
        BubbleInterval.ONE_HOUR,
    ),
    val currentSunPosition: SolarCoordinates = SolarCoordinates(
        azimuthDegrees = 0.0,
        elevationDegrees = 0.0,
    ),
    val currentMoonPosition: LunarCoordinates = LunarCoordinates(
        azimuthDegrees = 0.0,
        elevationDegrees = 0.0,
        distanceKm = 384400.0,
        illuminationFraction = 0.5,
    ),
    val keepScreenOn: Boolean = false,
    /** Golden and blue hour coloured on the sun's arc. */
    val lightHours: Boolean = true,
    /** Hides the sun and moon paths, their labels, discs and off-screen pointers (default off). */
    val hidePaths: Boolean = false,
    val isCalibrated: Boolean = false,
    /** A pan holds the sensors; only under a virtual place, see [Observer.dragPans]. */
    val isPanned: Boolean = false,
    val cameraFov: FovResult = FovResult(
        horizontalDegrees = CameraFovCalculator.DEFAULT_PORTRAIT_FOV_DEGREES,
        isDynamicStreamCalculated = false,
    ),
    val horizonSettings: HorizonSettings = HorizonSettings(),
    /** `null` until a profile exists for where the observer is standing. */
    val horizonProfile: HorizonProfile? = null,
    val horizonState: HorizonState = HorizonState.Idle,
    /** False in a build made from source with the `INTERNET` line removed from the manifest. */
    val canDownloadTerrain: Boolean = true,
    val terrainTimes: TerrainTimes = TerrainTimes(),
    val showConsentDialog: Boolean = false,
    val debugPreferences: com.dazix.caelis.data.DebugPreferences = com.dazix.caelis.data.DebugPreferences(),
    val effectiveRangeKm: Int? = null,
    val activeTileCount: Int = 0,
    val terrainRunStats: DemRunStats? = null,
    /** Where the sky is computed from: the phone's GPS position, or a saved virtual place. */
    val observer: Observer = ObserverPolicy.observe(GeoLocation.DEFAULT, false, null, ZoneId.systemDefault()),
    val places: List<SavedPlace> = emptyList(),
    val placeSyncEnabled: Boolean = false,
) {
    val cameraFovHorizontal: Float get() = cameraFov.horizontalDegrees
    val isDynamicStreamCalculated: Boolean get() = cameraFov.isDynamicStreamCalculated
    /** Draw the terrain layer only when it is switched on *and* there is something to draw. */
    val isHorizonVisible: Boolean get() = horizonSettings.enabled && horizonProfile != null
}

@OptIn(FlowPreview::class)
class SunArViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    private val orientationTracker = OrientationTracker(application)
    private val locationProvider = SolarLocationProvider(application)
    private val horizonRepository = HorizonRepository.getInstance(application)
    private val placeRepository = SavedPlaceRepository.getInstance(application)

    val horizonSettings: StateFlow<HorizonSettings> = settingsStore.horizon.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        HorizonSettings(),
    )

    /**
     * Where the sky is computed from. The GPS position stays the magnetic declination's input either
     * way (it corrects the compass where the phone is), so [locationProvider] keeps feeding that.
     */
    val observer: StateFlow<Observer> = combine(
        locationProvider.location,
        locationProvider.hasGpsFix,
        placeRepository.placeFor(PlaceScreen.SUN_AR),
    ) { gps, fix, place ->
        ObserverPolicy.observe(gps, fix, place, ZoneId.systemDefault())
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        ObserverPolicy.observe(
            locationProvider.location.value,
            locationProvider.hasGpsFix.value,
            placeRepository.placeFor(PlaceScreen.SUN_AR).value,
            ZoneId.systemDefault(),
        ),
    )
    private val observerLocation: StateFlow<GeoLocation> = observer.map { it.location }
        .stateIn(viewModelScope, SharingStarted.Eagerly, observer.value.location)
    private val observerZone: StateFlow<ZoneId> = observer.map { it.zone }
        .stateIn(viewModelScope, SharingStarted.Eagerly, observer.value.zone)
    /** The zone "today" was last taken in; see the place-change collector in init. */
    private var previousZone: ZoneId = observer.value.zone

    val places: StateFlow<List<SavedPlace>> = placeRepository.places
    private val placeSyncEnabled: StateFlow<Boolean> = placeRepository.selection.map { it.sync }
        .stateIn(viewModelScope, SharingStarted.Eagerly, placeRepository.selection.value.sync)

    /**
     * The shared profile, only while it belongs to this screen's observer: the repository holds one
     * profile for the whole app, and Night Sky may have asked for another place a moment ago.
     */
    val horizonProfile: StateFlow<HorizonProfile?> = combine(horizonRepository.profile, observerLocation) { profile, loc ->
        profile?.takeIf { ObserverPolicy.profileBelongsTo(it, loc) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val horizonState: StateFlow<HorizonState> = horizonRepository.state

    /** Shared with Night Sky for the process; see [HorizonRepository.heightAboveTerrainCm]. */
    val heightAboveTerrainCm: StateFlow<Int> = horizonRepository.heightAboveTerrainCm

    fun setHeightAboveTerrain(cm: Int) = horizonRepository.setHeightAboveTerrain(cm)

    /** The user tapped Download on a terrain run waiting for confirmation. */
    fun confirmTerrainDownload() = horizonRepository.confirmDownload()

    val effectiveRangeKm: StateFlow<Int?> = horizonRepository.effectiveRangeKm
    val activeTileCount: StateFlow<Int> = horizonRepository.activeTileCount
    val debugPreferences: StateFlow<com.dazix.caelis.data.DebugPreferences> = settingsStore.debugPreferences.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        com.dazix.caelis.data.DebugPreferences(),
    )

    init {
        viewModelScope.launch {
            debugPreferences.collect {
                orientationTracker.compassLogEnabled = it.logCompass
                orientationTracker.tiltRecoveryEnabled = !it.disableTiltRecovery
            }
        }
    }

    /** Whether this build declares `INTERNET` at all. Constant for the life of the process. */
    val canDownloadTerrain: Boolean = horizonRepository.canDownload

    private val selectedDateState = MutableStateFlow(LocalDate.now())
    val selectedDate: StateFlow<LocalDate> = selectedDateState.asStateFlow()

    private val bubbleIntervalState = MutableStateFlow(BubbleInterval.ONE_HOUR)
    val bubbleInterval: StateFlow<BubbleInterval> = bubbleIntervalState.asStateFlow()

    /**
     * The field of view the camera is actually delivering.
     *
     * There is no zoom on this screen, so this is simply what [CameraPreview] measured — no division
     * by a zoom ratio, and no way for the image and the overlay to end up at different scales.
     */
    private val baseCameraFovState = MutableStateFlow(
        FovResult(
            horizontalDegrees = CameraFovCalculator.DEFAULT_PORTRAIT_FOV_DEGREES,
            isDynamicStreamCalculated = false,
        ),
    )
    val cameraFov: StateFlow<FovResult> = baseCameraFovState.asStateFlow()
    val cameraFovHorizontal: StateFlow<Float> = baseCameraFovState.map { it.horizontalDegrees }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        CameraFovCalculator.DEFAULT_PORTRAIT_FOV_DEGREES,
    )

    val orientation: StateFlow<DeviceOrientation?> = orientationTracker.orientation

    /** The sensor tracker as a pose source, for the screen's pose rig ([com.dazix.caelis.ar.pose.SkyPoseRig]). */
    val sensorPose: SensorPose = SensorPoseSource(orientationTracker)

    /** The frame loop's pose, at the camera image's instant [timestampNs] (0 = live). Allocation-free. */
    fun getRenderMatrix(timestampNs: Long, out: FloatArray) = orientationTracker.getRenderMatrix(timestampNs, out)
    val headingState: StateFlow<com.dazix.caelis.domain.arframe.HeadingState> = orientationTracker.headingState
    val location: StateFlow<GeoLocation> = locationProvider.location
    val hasGpsFix: StateFlow<Boolean> = locationProvider.hasGpsFix
    val isApproximateLocation: StateFlow<Boolean> = locationProvider.isApproximate

    val keepScreenOn: StateFlow<Boolean> = settingsStore.sunArKeepScreenOn.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        false,
    )

    /** Whether the golden and blue hour are coloured on the sun's arc (default on). */
    val lightHours: StateFlow<Boolean> = settingsStore.sunArLightHours.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        true,
    )

    /** Whether Sun AR hides the sun and moon paths and markers (default off). */
    val hidePaths: StateFlow<Boolean> = settingsStore.sunArHidePaths.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        false,
    )

    val isSensorTrackingPaused: StateFlow<Boolean> = orientationTracker.isSensorTrackingPaused.asStateFlow()

    val panAzimuthOffset = MutableStateFlow(0f)
    val panPitchOffset = MutableStateFlow(0f)
    /**
     * Whether a standing correction is in force.
     *
     * Not "are the sensors paused": with GPS they never are, dragging calibrates and keeps tracking,
     * so the only thing that makes the overlay non-default is a non-zero offset. Under a virtual
     * place a drag pans and holds them; that is [SunArUiState.isPanned], not a calibration.
     */
    val isCalibrated: StateFlow<Boolean> = combine(panAzimuthOffset, panPitchOffset) { az, pitch ->
        az != 0f || pitch != 0f
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val currentSunPosState = MutableStateFlow(
        SolarPositionCalculator.computePosition(Instant.now(), observer.value.location)
    )
    val currentSunPosition: StateFlow<SolarCoordinates> = currentSunPosState.asStateFlow()

    private val currentMoonPosState = MutableStateFlow(
        LunarPositionCalculator.computePosition(Instant.now(), observer.value.location)
    )
    val currentMoonPosition: StateFlow<LunarCoordinates> = currentMoonPosState.asStateFlow()

    // The day and its clock times are the observer's: a virtual place in another zone has its own
    // midnight, and its sunrise is planned and labelled in its local time.
    val trajectory: StateFlow<SolarTrajectory> = combine(
        selectedDateState,
        observerLocation,
        bubbleIntervalState,
        observerZone,
    ) { date, loc, interval, zone ->
        SolarTrajectoryPlanner.planTrajectory(date, loc, interval, zone)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        SolarTrajectoryPlanner.planTrajectory(LocalDate.now(), GeoLocation.DEFAULT, BubbleInterval.ONE_HOUR)
    )

    val lunarTrajectory: StateFlow<LunarTrajectory> = combine(
        selectedDateState,
        observerLocation,
        bubbleIntervalState,
        observerZone,
    ) { date, loc, interval, zone ->
        LunarTrajectoryPlanner.planTrajectory(date, loc, interval, zone)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        LunarTrajectoryPlanner.planTrajectory(LocalDate.now(), GeoLocation.DEFAULT, BubbleInterval.ONE_HOUR)
    )

    /**
     * The terrain crossing times, recomputed whenever the day, the place or the skyline changes.
     *
     * Kept out of the per-frame path deliberately: this walks 720 trajectory samples and bisects
     * each crossing, which is far too much to do on a canvas redraw but nothing at all once a minute.
     */
    val terrainTimes: StateFlow<TerrainTimes> = combine(
        trajectory,
        lunarTrajectory,
        horizonProfile,
        horizonSettings,
        observerZone,
    ) { traj, lTraj, prof, cfg, zone ->
        if (prof == null || !cfg.enabled) {
            TerrainTimes()
        } else {
            TerrainTimes(
                sunrise = TerrainRiseSetCalculator.terrainSunrise(traj, prof, zone),
                sunset = TerrainRiseSetCalculator.terrainSunset(traj, prof, zone),
                hiddenAllDay = TerrainRiseSetCalculator.isSunHiddenAllDay(traj, prof),
                moonrise = TerrainRiseSetCalculator.terrainMoonrise(lTraj, prof, zone),
                moonset = TerrainRiseSetCalculator.terrainMoonset(lTraj, prof, zone),
                moonHiddenAllDay = TerrainRiseSetCalculator.isMoonHiddenAllDay(lTraj, prof),
                terrainActive = true,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, TerrainTimes())

    private val showConsentDialogState = MutableStateFlow(false)

    val uiState: StateFlow<SunArUiState> = combine(
        selectedDateState,
        bubbleIntervalState,
        locationProvider.location,
        locationProvider.hasGpsFix,
        trajectory,
        lunarTrajectory,
        currentSunPosState,
        currentMoonPosState,
        keepScreenOn,
        isCalibrated,
        cameraFov,
        horizonSettings,
        horizonProfile,
        horizonState,
        terrainTimes,
        showConsentDialogState,
        debugPreferences,
        effectiveRangeKm,
        activeTileCount,
        observer,
        places,
        placeSyncEnabled,
        isSensorTrackingPaused,
        lightHours,
        hidePaths,
        horizonRepository.lastRunStats,
    ) { args: Array<Any?> ->
        val date = args[0] as LocalDate
        val interval = args[1] as BubbleInterval
        val loc = args[2] as GeoLocation
        val gps = args[3] as Boolean
        val traj = args[4] as SolarTrajectory
        val lTraj = args[5] as LunarTrajectory
        val sunPos = args[6] as SolarCoordinates
        val moonPos = args[7] as LunarCoordinates
        val keepOn = args[8] as Boolean
        val calib = args[9] as Boolean
        val fov = args[10] as FovResult
        val horizonCfg = args[11] as HorizonSettings
        val horizonProf = args[12] as HorizonProfile?
        val horizonSt = args[13] as HorizonState
        val terrain = args[14] as TerrainTimes
        val showConsent = args[15] as Boolean
        val debugPrefs = args[16] as com.dazix.caelis.data.DebugPreferences
        val effRange = args[17] as Int?
        val actTiles = args[18] as Int
        val obs = args[19] as Observer
        @Suppress("UNCHECKED_CAST")
        val placeList = args[20] as List<SavedPlace>
        val sync = args[21] as Boolean
        val panned = args[22] as Boolean
        val bands = args[23] as Boolean
        val pathsHidden = args[24] as Boolean
        val runStats = args[25] as DemRunStats?

        SunArUiState(
            selectedDate = date,
            isToday = date == LocalDate.now(obs.zone),
            bubbleInterval = interval,
            location = loc,
            hasGpsFix = gps,
            trajectory = traj,
            lunarTrajectory = lTraj,
            currentSunPosition = sunPos,
            currentMoonPosition = moonPos,
            keepScreenOn = keepOn,
            lightHours = bands,
            hidePaths = pathsHidden,
            isCalibrated = calib,
            isPanned = panned,
            cameraFov = fov,
            horizonSettings = horizonCfg,
            horizonProfile = horizonProf,
            horizonState = horizonSt,
            canDownloadTerrain = canDownloadTerrain,
            terrainTimes = terrain,
            showConsentDialog = showConsent,
            debugPreferences = debugPrefs,
            effectiveRangeKm = effRange,
            activeTileCount = actTiles,
            terrainRunStats = runStats,
            observer = obs,
            places = placeList,
            placeSyncEnabled = sync,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SunArUiState())

    init {
        // Restore the one compass correction this phone has.
        viewModelScope.launch {
            val initialAz = settingsStore.arAzimuthOffset.firstOrNull() ?: 0f
            val initialPitch = settingsStore.arElevationOffset.firstOrNull() ?: 0f
            panAzimuthOffset.value = initialAz
            panPitchOffset.value = initialPitch
            // setCalibration, never setPanOffsets: the latter pauses the sensors, so restoring a
            // saved calibration used to open this screen with the overlay frozen in place.
            orientationTracker.setCalibration(initialAz, initialPitch)
        }

        // Debounced because a drag emits on every frame and each write would hit the disk.
        viewModelScope.launch {
            combine(panAzimuthOffset, panPitchOffset) { az, pitch -> Pair(az, pitch) }
                .drop(1)
                .debounce(300L)
                .collect { (az, pitch) -> settingsStore.saveArCalibration(az, pitch) }
        }

        // Update magnetic declination whenever location updates. Always the GPS position, also under
        // a virtual place: the declination corrects the compass where the phone physically is.
        viewModelScope.launch {
            locationProvider.location.collect { loc ->
                orientationTracker.updateLocation(loc)
            }
        }

        // The first visit to an AR screen asks the download question, whether or not the layer is on:
        // answering it is what switches the real horizon on. Read from the store, not from
        // [horizonSettings], whose placeholder before the first read has no answer and would flash the
        // dialog at everyone who already gave one.
        viewModelScope.launch {
            if (!settingsStore.currentHorizon().networkConsentAnswered && canDownloadTerrain) {
                showConsentDialogState.value = true
            }
        }

        // Keep a terrain profile for wherever the observer currently is.
        //
        // Only a change of the request counts (ObserverPolicy.profileRequestKey: the place, the
        // position rounded to about 110 m as the repository does): fused, GPS and network each report
        // every second, and a debounce on the raw observer never settled, so a screen switched from a
        // virtual place back to GPS never asked for its profile. Debounced on top because a settling
        // fix may cross a few cells, each a candidate for a 26 MB download. A virtual place needs no
        // fix: its position is exact.
        viewModelScope.launch {
            combine(observer, horizonSettings) { obs, cfg -> obs to cfg }
                .distinctUntilChanged { a, b ->
                    a.second == b.second &&
                        ObserverPolicy.profileRequestKey(a.first) == ObserverPolicy.profileRequestKey(b.first)
                }
                .debounce(1_000L)
                .collect { (obs, cfg) ->
                    if (obs.canRequestProfile) {
                        horizonRepository.ensureProfile(obs.location, cfg)
                    }
                }
        }

        // Entering or leaving a virtual place. Leaving it is a fresh look at the real skyline, so the
        // automatic alignment may try again; the "today" of the date bar follows the new zone.
        viewModelScope.launch {
            observer.map { it.place?.id }.distinctUntilChanged().drop(1).collect {
                if (selectedDateState.value == LocalDate.now(previousZone)) {
                    selectedDateState.value = LocalDate.now(observer.value.zone)
                }
                previousZone = observer.value.zone
                // A pan is a look round the place it was dragged at. Another place, and above all the
                // real sky (where a drag calibrates and nothing could end the pan), starts live.
                endPan()
                if (!observer.value.isVirtual) {
                    finishAutomaticAttempt(accepted = false)
                    autoAlignPolicy.reset()
                }
            }
        }

        // Ticker to update sun and moon positions every 2 seconds for selected date at current
        // time-of-day — the observer's time of day, so a place in another zone shows its own "now".
        viewModelScope.launch {
            while (isActive) {
                val date = selectedDateState.value
                val obs = observer.value
                val loc = obs.location
                val now = Instant.now()
                val localTime = now.atZone(obs.zone).toLocalTime()
                val targetInstant = date.atTime(localTime).atZone(obs.zone).toInstant()
                currentSunPosState.value = SolarPositionCalculator.computePosition(targetInstant, loc)
                currentMoonPosState.value = LunarPositionCalculator.computePosition(targetInstant, loc)
                delay(2000L)
            }
        }
    }

    fun setCameraFov(fovResult: FovResult) {
        if (baseCameraFovState.value != fovResult) {
            baseCameraFovState.value = fovResult
        }
    }

    fun setCameraFov(fovDeg: Float, includesZoom: Boolean = false) {
        setCameraFov(FovResult(horizontalDegrees = fovDeg, isDynamicStreamCalculated = includesZoom))
    }

    /**
     * Dragging a finger across the viewfinder walks the overlay onto the real skyline.
     *
     * Where the phone is, it is a calibration, not a pan: the sensors keep running, so letting go
     * snaps nothing back and turning around still works. Under a virtual place there is no skyline
     * to walk onto ([Observer.dragPans]): the drag is Night Sky's pan instead, holding the sensors
     * until [endPan], and nothing is stored. Both use the same pixels-to-degrees factor and sign.
     */
    fun onPanGesture(deltaX: Float, deltaY: Float, viewWidth: Float, fovDeg: Float) {
        val factor = fovDeg / viewWidth.coerceAtLeast(1f)
        if (observer.value.dragPans) {
            orientationTracker.onPanGesture(deltaX, deltaY, factor)
            return
        }
        nudgeCalibration(
            deltaAzimuthDeg = -deltaX * factor,
            deltaElevationDeg = deltaY * factor,
        )
    }

    /**
     * Nudges the standing calibration, leaving the sensors live.
     *
     * This is what both the drag and the alignment panel drive: the user walks the silhouette onto
     * the real ridge while the overlay keeps following the phone.
     */
    fun nudgeCalibration(deltaAzimuthDeg: Float, deltaElevationDeg: Float) {
        // The calibration corrects this phone's compass against a skyline the camera sees. Behind a
        // virtual place there is none, and a drag would store a correction measured against nothing.
        if (!observer.value.autoAlignAllowed) return
        // A hand alignment outranks an automatic one for the rest of the session.
        autoAlignPolicy.onManualAlignment()
        // Only the azimuth is what the skyline check keeps the heading at; a height nudge leaves it.
        if (deltaAzimuthDeg != 0f) {
            abandonHeadingCheck()
            refinePolicy.onManualAlignment(orientationTracker.swingCount)
        }
        orientationTracker.nudgeCalibrationBy(deltaAzimuthDeg, deltaElevationDeg)
        panAzimuthOffset.value = orientationTracker.calibrationAzimuthOffsetDeg
        panPitchOffset.value = orientationTracker.calibrationPitchOffsetDeg
    }

    private val autoAlignPolicy = AutoAlignPolicy()
    private val stillness = StillnessDetector()
    private var automaticAttemptInFlight = false
    private val stillnessMatrix = FloatArray(16)

    /** What the automatic alignment needs from the screen; see [setAutoAlignEnvironment]. */
    private var autoViewportWidth = 0f
    private var autoViewportHeight = 0f
    private var autoDisplayRotation = 0
    private var sensorsOwnPose = false
    private var autoAlignLoop: Job? = null

    private val autoAligningState = MutableStateFlow(false)

    /**
     * True while Sun AR is still looking for the skyline by itself: a profile is drawn, the session
     * has not been aligned yet (by a fit or by hand), and the sensors own the pose.
     */
    val isSearchingForSkyline: StateFlow<Boolean> = autoAligningState.asStateFlow()

    /**
     * The viewport the overlay is drawn in, the display rotation, and whether the sensors (not
     * ARCore) currently draw the pose. The automatic alignment runs only on the sensor path: ARCore's
     * world is aligned to north by its own estimator, and a fit fighting it would just move the
     * calibration back and forth.
     */
    fun setAutoAlignEnvironment(viewportWidth: Float, viewportHeight: Float, displayRotation: Int, sensorsOwnPose: Boolean) {
        autoViewportWidth = viewportWidth
        autoViewportHeight = viewportHeight
        autoDisplayRotation = displayRotation
        this.sensorsOwnPose = sensorsOwnPose
    }

    private fun finishAutomaticAttempt(accepted: Boolean) {
        if (!automaticAttemptInFlight) return
        automaticAttemptInFlight = false
        autoAlignPolicy.onAttemptFinished(android.os.SystemClock.elapsedRealtime(), accepted)
    }

    /**
     * Polls [AutoAlignPolicy] while the screen's sensors run. Five times a second is plenty for "is
     * the phone still and is everything there", and it touches no allocation but the attempt itself.
     */
    private fun startAutoAlignLoop() {
        autoAlignLoop?.cancel()
        autoAlignPolicy.reset()
        abandonHeadingCheck()
        refinePolicy.reset()
        stillness.reset()
        autoAlignLoop = viewModelScope.launch {
            while (isActive) {
                delay(AUTO_ALIGN_POLL_MS)
                val now = android.os.SystemClock.elapsedRealtime()
                orientationTracker.getRenderMatrix(0L, stillnessMatrix)
                // The back camera's optical axis in the world: minus the device Z column.
                val still = stillness.add(now, -stillnessMatrix[2].toDouble(), -stillnessMatrix[6].toDouble(), -stillnessMatrix[10].toDouble())
                // Not before the game vector has settled: the heading it then locks would keep
                // turning for seconds afterwards (GameVectorSettle).
                // Never under a virtual place: the camera shows where the phone is, not that skyline.
                val ready = observer.value.autoAlignAllowed &&
                    sensorsOwnPose && orientationTracker.isGameVectorSettled &&
                    horizonProfile.value != null && horizonSettings.value.enabled &&
                    frameGrabber != null &&
                    autoViewportWidth > 1f && autoViewportHeight > 1f &&
                    autoAlignState.value != AutoAlignResult.Working
                autoAligningState.value = ready && !autoAlignPolicy.isSettled
                if (autoAlignPolicy.decide(now, ready, still) == AutoAlignPolicy.Decision.ATTEMPT) {
                    autoAlign(autoViewportWidth, autoViewportHeight, autoDisplayRotation, automatic = true)
                    continue
                }
                // Asked on every poll, ready or not: it has to see every swing.
                when (
                    refinePolicy.decide(
                        nowMs = now,
                        ready = ready && autoAlignPolicy.isSettled,
                        still = still,
                        swingCount = orientationTracker.swingCount,
                        headingHeld = orientationTracker.isHeadingHeld,
                    )
                ) {
                    HeadingRefinePolicy.Decision.MEASURE_BASELINE -> checkHeadingAgainstSkyline(baseline = true)
                    HeadingRefinePolicy.Decision.REFINE -> checkHeadingAgainstSkyline(baseline = false)
                    HeadingRefinePolicy.Decision.WAIT -> Unit
                }
            }
        }
    }

    private val refinePolicy = HeadingRefinePolicy()
    private val refineGate = LatestRequestGate()
    private var refineTimeout: Job? = null
    private var refineEase: Job? = null

    /**
     * Fits the skyline again with the session already aligned, and turns the heading by what moved
     * since ([HeadingRefinePolicy]): the game vector's yaw comes back off after a fast swing. Sensor
     * path only, silent (nothing is shown either way), and never counted as an alignment.
     *
     * @param baseline the first fit after a hand alignment, which only measures where the fit puts
     *   the ridge against where the hand did.
     */
    private fun checkHeadingAgainstSkyline(baseline: Boolean) {
        val grabber = frameGrabber ?: return
        val profile = horizonProfile.value ?: return
        val viewportWidth = autoViewportWidth
        val viewportHeight = autoViewportHeight
        val displayRotation = autoDisplayRotation
        refineTimeout?.cancel()
        refinePolicy.onAttemptStarted()
        val request = refineGate.begin()
        refineTimeout = viewModelScope.launch {
            delay(AUTO_ALIGN_FRAME_TIMEOUT_MS)
            if (refineGate.finish(request)) refinePolicy.onAttemptAbandoned(android.os.SystemClock.elapsedRealtime())
        }
        grabber.grabNext { frame ->
            viewModelScope.launch {
                if (!refineGate.isCurrent(request)) return@launch
                refineTimeout?.cancel()
                // Against the pose without the calibration, as the automatic alignment: the answer is
                // the whole calibration, compared below with the one standing now.
                val referenceMatrix = FloatArray(16)
                if (frame.pose != null || !orientationTracker.getReferenceMatrix(frame.timestampNs, referenceMatrix)) {
                    if (refineGate.finish(request)) refinePolicy.onAttemptAbandoned(android.os.SystemClock.elapsedRealtime())
                    return@launch
                }
                val geometry = CameraFrameGeometry.fillCenter(
                    frameWidth = frame.width,
                    frameHeight = frame.height,
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight,
                    rotationMatrix = referenceMatrix,
                    displayRotation = displayRotation,
                    fovHorizontalDegrees = cameraFovHorizontal.value,
                )
                val fit = withContext(Dispatchers.Default) {
                    SkylineAligner.fit(frame = frame, geometry = geometry, profile = profile)
                }
                if (!refineGate.finish(request)) return@launch
                val now = android.os.SystemClock.elapsedRealtime()
                // A flat skyline pins the height only, and the height is not what is checked here.
                val fitAzimuth = fit.match?.takeIf { it.azimuthDetermined }?.azimuthOffsetDegrees
                val calibration = orientationTracker.calibrationAzimuthOffsetDeg.toDouble()
                val step = if (baseline) {
                    refinePolicy.onBaseline(now, fitAzimuth, calibration)
                    null
                } else {
                    refinePolicy.onRefine(now, fitAzimuth, calibration)
                }
                if (BuildConfig.DEBUG) {
                    Log.d(
                        "CaelisAlign",
                        "headingCheck baseline=$baseline fit=%s cal=%.2f base=%.2f step=%s pending=%s suspended=%s refusal=%s".format(
                            fitAzimuth?.let { "%.2f".format(it) } ?: "-",
                            calibration,
                            refinePolicy.baselineDegrees,
                            step?.let { "%.2f".format(it) } ?: "-",
                            refinePolicy.pendingStepDegrees?.let { "%.2f".format(it) } ?: "-",
                            refinePolicy.suspended,
                            fit.refusal ?: "-",
                        ),
                    )
                }
                if (step != null && step != 0.0) easeHeadingBy(step.toFloat())
            }
        }
    }

    /**
     * Turns the heading by [stepDeg] over [HEADING_EASE_MS] rather than at once: a degree's jump of
     * the whole overlay reads as a glitch, a quick glide onto the ridge as a correction.
     */
    private fun easeHeadingBy(stepDeg: Float) {
        refineEase?.cancel()
        refineEase = viewModelScope.launch {
            val start = android.os.SystemClock.elapsedRealtime()
            var applied = 0f
            try {
                while (true) {
                    val t = ((android.os.SystemClock.elapsedRealtime() - start) / HEADING_EASE_MS.toFloat()).coerceIn(0f, 1f)
                    val target = stepDeg * (1f - (1f - t) * (1f - t))
                    orientationTracker.shiftHeadingBy(target - applied)
                    applied = target
                    if (t >= 1f) break
                    delay(HEADING_EASE_FRAME_MS)
                }
            } finally {
                panAzimuthOffset.value = orientationTracker.calibrationAzimuthOffsetDeg
            }
        }
    }

    /** Drops a skyline check in flight and an unfinished glide: something else now decides the heading. */
    private fun abandonHeadingCheck() {
        refineTimeout?.cancel()
        refineGate.invalidate()
        refineEase?.cancel()
        refinePolicy.onAttemptAbandoned(android.os.SystemClock.elapsedRealtime())
    }

    /** Replaces the standing calibration with a measured one (the automatic alignment). */
    private fun applyCalibration(azimuthDeg: Float, pitchDeg: Float) {
        orientationTracker.setCalibration(azimuthDeg, pitchDeg)
        panAzimuthOffset.value = orientationTracker.calibrationAzimuthOffsetDeg
        panPitchOffset.value = orientationTracker.calibrationPitchOffsetDeg
    }

    /** Set by [com.dazix.caelis.ar.CameraPreview] once bound; null when the camera is unavailable. */
    private var frameGrabber: FrameGrabber? = null

    fun attachFrameGrabber(grabber: FrameGrabber?) {
        frameGrabber = grabber
    }

    private val autoAlignState = MutableStateFlow<AutoAlignResult?>(null)
    private val autoAlignGate = LatestRequestGate()
    private var autoAlignTimeout: Job? = null

    /** The outcome of the last automatic alignment, for the UI to report. Cleared when consumed. */
    val autoAlign: StateFlow<AutoAlignResult?> = autoAlignState.asStateFlow()

    fun consumeAutoAlignResult() {
        autoAlignState.value = null
    }

    /**
     * Matches the camera image against the terrain profile and applies the offset it finds.
     *
     * Refuses rather than guesses. A wrong alignment is worse than none because it looks measured:
     * the user has no way to tell a fit to a cloud bank from a fit to a ridge, so the decision is
     * made here on the residual and reported either way.
     */
    fun autoAlign(viewportWidth: Float, viewportHeight: Float, displayRotation: Int) =
        autoAlign(viewportWidth, viewportHeight, displayRotation, automatic = false)

    /**
     * @param automatic started by [AutoAlignPolicy] rather than the button: nothing is reported
     *   except a success, and the outcome goes back to the policy, which decides about a retry.
     */
    private fun autoAlign(viewportWidth: Float, viewportHeight: Float, displayRotation: Int, automatic: Boolean) {
        // Whatever was still outstanding is abandoned first, also when this call is refused below:
        // an old timer or a late frame must not speak for a request that is no longer the one shown.
        autoAlignTimeout?.cancel()
        autoAlignGate.invalidate()
        finishAutomaticAttempt(accepted = false)
        // The camera hands one frame to one caller: a skyline check waiting for it has lost it.
        abandonHeadingCheck()
        if (automatic) {
            automaticAttemptInFlight = true
            autoAlignPolicy.onAttemptStarted()
        }
        fun publish(result: AutoAlignResult) {
            if (!automatic) {
                if (result is AutoAlignResult.Aligned) autoAlignPolicy.onManualAlignment()
                autoAlignState.value = result
                return
            }
            finishAutomaticAttempt(accepted = result is AutoAlignResult.Aligned)
            if (result is AutoAlignResult.Aligned) autoAlignState.value = result
        }
        val grabber = frameGrabber
        val profile = horizonProfile.value
        when {
            !observer.value.autoAlignAllowed -> {
                publish(AutoAlignResult.NoCamera)
                return
            }
            profile == null || !horizonSettings.value.enabled -> {
                publish(AutoAlignResult.NoProfile)
                return
            }
            grabber == null -> {
                publish(AutoAlignResult.NoCamera)
                return
            }
        }

        if (!automatic) autoAlignState.value = AutoAlignResult.Working
        // A camera that was handed over (ARCore <-> CameraX) while the frame was being awaited takes
        // the request with it; without this the screen would say "working" for ever.
        // The timer belongs to this request alone (token) and ends with its frame: a bare "is it still
        // Working?" check let an earlier timer fail a later request after a fraction of its window.
        val request = autoAlignGate.begin()
        autoAlignTimeout = viewModelScope.launch {
            delay(AUTO_ALIGN_FRAME_TIMEOUT_MS)
            if (autoAlignGate.finish(request)) publish(AutoAlignResult.NoCamera)
        }
        grabber.grabNext { frame ->
            // The camera may call back from its own thread; the gate and the timer are main-thread state.
            viewModelScope.launch {
                // A frame that arrives after the timeout, or for a request that was replaced, is not ours.
                if (!autoAlignGate.isCurrent(request)) return@launch
                autoAlignTimeout?.cancel()
                val arPose = frame.pose
                // The sensor path fits against the pose *without* the standing calibration, so the
                // answer is the whole calibration rather than a step on top of whatever was stored.
                // A stored value from another session (the gyro-held heading it was measured against
                // is gone) or one stuck at the clamp then cannot bias the fit or push it off its range.
                // ARCore's frame pose has the calibration in, and its answer stays a step.
                val referenceMatrix = FloatArray(16)
                val absolute = arPose == null &&
                    orientationTracker.getReferenceMatrix(frame.timestampNs, referenceMatrix)
                val geometry = if (arPose != null) {
                    // ARCore frame: the Y plane, the pose the overlay was drawn with for *that* frame
                    // (nothing to interpolate) and the field of view and image-to-screen scale as
                    // ARCore maps this very image onto the viewport.
                    CameraFrameGeometry(
                        frameWidth = frame.width,
                        frameHeight = frame.height,
                        viewportWidth = viewportWidth,
                        viewportHeight = viewportHeight,
                        fillScale = arPose.fillScale,
                        rotationMatrix = arPose.rotationMatrix,
                        displayRotation = displayRotation,
                        fovHorizontalDegrees = arPose.fovHorizontalDegrees,
                    )
                } else {
                    // Sensor path: CameraX luma, and the rotation-vector pose SLERPed to that frame's
                    // timestamp.
                    val poseMatrix = if (absolute) {
                        referenceMatrix
                    } else {
                        FloatArray(16).also { orientationTracker.getSynchronizedMatrix(frame.timestampNs, it) }
                    }
                    CameraFrameGeometry.fillCenter(
                        frameWidth = frame.width,
                        frameHeight = frame.height,
                        viewportWidth = viewportWidth,
                        viewportHeight = viewportHeight,
                        rotationMatrix = poseMatrix,
                        displayRotation = displayRotation,
                        fovHorizontalDegrees = cameraFovHorizontal.value,
                    )
                }
                val calibrationAz = orientationTracker.calibrationAzimuthOffsetDeg
                val calibrationPitch = orientationTracker.calibrationPitchOffsetDeg
                val fit = withContext(Dispatchers.Default) {
                    SkylineAligner.fit(frame = frame, geometry = geometry, profile = profile)
                }
                if (BuildConfig.DEBUG) {
                    AlignDiagnostics.record(
                        context = getApplication(),
                        frame = frame,
                        geometry = geometry,
                        absolute = absolute,
                        calibrationAzimuthDeg = calibrationAz,
                        calibrationPitchDeg = calibrationPitch,
                        fov = baseCameraFovState.value,
                        profile = profile,
                        fit = fit,
                    )
                }
                // The user may have asked again, or reset, while the fit ran off the main thread.
                if (!autoAlignGate.finish(request)) return@launch
                // ...or dragged the overlay onto the ridge by hand, which outranks this fit.
                if (automatic && autoAlignPolicy.isSettled) {
                    finishAutomaticAttempt(accepted = false)
                    return@launch
                }
                val match = fit.match
                if (match == null) {
                    publish(AutoAlignResult.NoSkyline(fit.refusal))
                    return@launch
                }
                val targetAz: Float
                val targetPitch: Float
                if (absolute) {
                    targetAz = match.azimuthOffsetDegrees.toFloat()
                    targetPitch = match.elevationOffsetDegrees.toFloat()
                } else {
                    targetAz = calibrationAz + match.azimuthOffsetDegrees.toFloat()
                    targetPitch = calibrationPitch + match.elevationOffsetDegrees.toFloat()
                }
                // Clamping a measured answer would apply something that was never measured.
                if (abs(targetAz) > OrientationTracker.MAX_CALIBRATION_AZIMUTH ||
                    abs(targetPitch) > OrientationTracker.MAX_CALIBRATION_PITCH
                ) {
                    publish(AutoAlignResult.NoSkyline(SkylineRefusal.OUT_OF_RANGE))
                    return@launch
                }
                // A flat skyline determines the height only: the azimuth stays what it was.
                applyCalibration(
                    azimuthDeg = if (match.azimuthDetermined) targetAz else calibrationAz,
                    pitchDeg = targetPitch,
                )
                // A determined fit is a measured heading even when its correction rounds to zero.
                if (match.azimuthDetermined) {
                    orientationTracker.lockHeading()
                    // The overlay is where the fit put it: that is the skyline check's baseline.
                    refinePolicy.onFitAccepted(android.os.SystemClock.elapsedRealtime(), orientationTracker.swingCount)
                }
                if (automatic && !match.azimuthDetermined) {
                    // The height is in, the compass is not: keep looking for a ridge that pins it,
                    // without announcing a half result on every retry.
                    finishAutomaticAttempt(accepted = false)
                    return@launch
                }
                publish(
                    AutoAlignResult.Aligned(
                        residualDegrees = match.residualDegrees,
                        azimuthDetermined = match.azimuthDetermined,
                    ),
                )
            }
        }
    }

    /** Keeps the pan the user just dragged as the standing calibration and resumes tracking. */
    fun commitCalibration() {
        orientationTracker.commitPanAsCalibration()
        panAzimuthOffset.value = orientationTracker.calibrationAzimuthOffsetDeg
        panPitchOffset.value = orientationTracker.calibrationPitchOffsetDeg
    }

    fun adjustAzimuthOffset(deltaDeg: Float) {
        nudgeCalibration(deltaAzimuthDeg = deltaDeg, deltaElevationDeg = 0.0f)
    }

    fun adjustElevationOffset(deltaDeg: Float) {
        nudgeCalibration(deltaAzimuthDeg = 0.0f, deltaElevationDeg = deltaDeg)
    }

    fun resetAzimuthOffset() {
        resetCalibration()
    }

    fun resumeSensorTracking() {
        orientationTracker.clearCalibration()
        orientationTracker.resumeSensorTracking()
        panAzimuthOffset.value = 0f
        panPitchOffset.value = 0f
        viewModelScope.launch {
            settingsStore.saveArCalibration(0f, 0f)
        }
    }

    /**
     * Ends a pan and returns to the live sensors. The standing calibration stays exactly as it was:
     * the pan never touched it, and it belongs to the real skyline (nothing is stored or cleared).
     */
    fun endPan() {
        if (orientationTracker.isSensorTrackingPaused.value) orientationTracker.resumeSensorTracking()
    }

    fun resetCalibration() {
        // Disabled in the UI under a virtual place; the stored correction belongs to the real skyline.
        if (!observer.value.autoAlignAllowed) return
        resumeSensorTracking()
        // A reset says "the alignment is wrong": look for the skyline again.
        finishAutomaticAttempt(accepted = false)
        autoAlignPolicy.reset()
        abandonHeadingCheck()
        refinePolicy.reset()
    }

    fun startSensors() {
        // Coming back to the screen is a live view again; a pan held from before is dropped.
        endPan()
        orientationTracker.start()
        locationProvider.startUpdates()
        // A new session is a fresh compass reference (start() unlocks the heading), so it needs
        // aligning again however well the last one was.
        startAutoAlignLoop()
        // The terrain profile is one slot for the whole app and Night Sky may have filled it with
        // another place: the screen in front asks for its own again (stored, so instant on return).
        val obs = observer.value
        if (obs.canRequestProfile) {
            viewModelScope.launch {
                val cfg = settingsStore.currentHorizon()
                if (cfg.enabled) horizonRepository.ensureProfile(obs.location, cfg)
            }
        }
    }

    fun stopSensors() {
        autoAlignLoop?.cancel()
        autoAlignLoop = null
        autoAligningState.value = false
        orientationTracker.stop()
        locationProvider.stopUpdates()
    }

    fun refreshLocation() {
        locationProvider.refreshLocation()
    }

    fun nextDay() {
        selectedDateState.value = selectedDateState.value.plusDays(1)
    }

    fun prevDay() {
        selectedDateState.value = selectedDateState.value.minusDays(1)
    }

    fun setToday() {
        selectedDateState.value = LocalDate.now(observer.value.zone)
    }

    // ==== Virtual places ====

    /** Shows [id] on this screen (and on Night Sky while the selection is synced); null is GPS. */
    fun selectPlace(id: String?) {
        viewModelScope.launch { placeRepository.select(PlaceScreen.SUN_AR, id) }
    }

    fun savePlace(place: SavedPlace) {
        viewModelScope.launch { placeRepository.save(place) }
    }

    fun deletePlace(id: String) {
        viewModelScope.launch { placeRepository.delete(id) }
    }

    fun setPlaceSync(sync: Boolean) {
        viewModelScope.launch { placeRepository.setSync(sync, PlaceScreen.SUN_AR) }
    }

    fun setDate(date: LocalDate) {
        selectedDateState.value = date
    }

    fun setBubbleInterval(interval: BubbleInterval) {
        bubbleIntervalState.value = interval
    }

    fun toggleKeepScreenOn() {
        setKeepScreenOn(!keepScreenOn.value)
    }

    fun setKeepScreenOn(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.saveSunArKeepScreenOn(enabled)
        }
    }

    fun toggleLightHours() {
        val enabled = !lightHours.value
        viewModelScope.launch {
            settingsStore.saveSunArLightHours(enabled)
        }
    }

    fun toggleHidePaths() {
        val enabled = !hidePaths.value
        viewModelScope.launch {
            settingsStore.saveSunArHidePaths(enabled)
        }
    }

    // ==== Terrain horizon ====
    //
    // Only the two things this screen owns. Everything shared — search radius, eye height, the
    // download, the tile cache — is configured once in the app's Settings and reached through
    // MainViewModel, because it describes where you are standing rather than which screen is open.

    fun requestToggleHorizon() {
        val current = horizonSettings.value
        if (!current.enabled && !current.networkConsentAnswered && canDownloadTerrain) {
            showConsentDialogState.value = true
        } else {
            toggleHorizon()
        }
    }

    fun dismissConsentDialog() {
        showConsentDialogState.value = false
    }

    /**
     * Records the user's answer to the network question and switches the real horizon on, here and
     * in Night Sky: the question is asked once for the whole feature.
     *
     * A "no" is stored just as durably as a yes: the prompt must not come back on the next launch.
     * The layer is on either way, because the hand-import path still works without a network, and
     * until tiles are there the screen says they are missing.
     */
    fun answerNetworkConsent(granted: Boolean, wifiOnly: Boolean? = null) {
        showConsentDialogState.value = false
        viewModelScope.launch {
            val current = settingsStore.currentHorizon()
            val updated = current.copy(
                networkConsent = granted,
                enabled = true,
                realHorizonInNightSky = true,
                wifiOnly = if (granted && wifiOnly != null) wifiOnly else current.wifiOnly,
            )
            settingsStore.saveHorizon(updated)
            // Night Sky's two ground switches are exclusive; its stylised landscape still stands in
            // while the real skyline is missing (RealHorizonPolicy.showsStylisedLandscape).
            settingsStore.saveNightSkyLandscapeVisible(false)
            if (granted) {
                requestProfileHere(updated)
            }
        }
    }

    /**
     * Asks for the profile of where this screen looks from. A virtual place is exact and asks at once;
     * GPS waits for a fix (the default fallback must never become a skyline).
     */
    private suspend fun requestProfileHere(settings: HorizonSettings) {
        val obs = observer.value
        if (obs.isVirtual || locationProvider.hasGpsFix.value) {
            horizonRepository.ensureProfile(obs.location, settings)
            return
        }
        horizonRepository.setLocating(locationProvider.satellitesAvailable())
        val hasFix = locationProvider.awaitGpsFix()
        // The user may have picked a place while the GPS was being waited for.
        val now = observer.value
        if (hasFix || now.isVirtual) {
            horizonRepository.ensureProfile(now.location, settings)
        } else {
            horizonRepository.setLocationFailed()
        }
    }

    /** Show or hide the terrain silhouette. The only horizon control on this screen. */
    fun toggleHorizon() {
        viewModelScope.launch {
            val current = settingsStore.currentHorizon()
            val updated = current.copy(enabled = !current.enabled)
            settingsStore.saveHorizon(updated)
            if (updated.enabled && updated.networkDownloadAllowed) {
                requestProfileHere(updated)
            }
        }
    }

    /** Show or hide the peak names on the terrain skyline. Needs no download: the names are in the profile. */
    fun togglePeakNames() {
        viewModelScope.launch {
            val current = settingsStore.currentHorizon()
            settingsStore.saveHorizon(current.copy(peakNamesInSunAr = !current.peakNamesInSunAr))
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopSensors()
    }

    companion object {
        /** Steps the alignment panel nudges by: coarse enough to see, fine enough to land on. */
        const val COARSE_NUDGE_DEGREES = 0.5f
        const val FINE_NUDGE_DEGREES = 0.1f

        /** How long an automatic alignment waits for the camera to hand over its frame. */
        const val AUTO_ALIGN_FRAME_TIMEOUT_MS = 4_000L

        /** How often the automatic alignment checks whether it can try. */
        const val AUTO_ALIGN_POLL_MS = 200L

        /** How long a skyline check's heading step takes to glide in. */
        const val HEADING_EASE_MS = 250L
        private const val HEADING_EASE_FRAME_MS = 16L
    }
}
