package com.dazix.caelis.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dazix.caelis.R
import com.dazix.caelis.data.AdvancedSettings
import com.dazix.caelis.domain.SessionSnapshot
import com.dazix.caelis.domain.TapTarget
import com.dazix.caelis.overlay.CalibrationOverlay
import com.dazix.caelis.overlay.ModeRecordingOverlay
import com.dazix.caelis.service.CustomReplayResult
import com.dazix.caelis.service.CameraProfile
import com.dazix.caelis.service.CameraProfiles
import com.dazix.caelis.ui.location.IncomingPlaceSheet
import com.dazix.caelis.ui.location.LocalDownloadTerrainForPlace

/**
 * The whole UI: one activity, one view model, plain state hoisting instead of a navigation library.
 */
class MainActivity : ComponentActivity() {
    // The same instance CaelisApp gets from viewModel(): same owner, same default key.
    private val mainViewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Every screen is a Scaffold whose bars consume the system insets themselves, so the app
        // draws behind the status and navigation bars instead of being letterboxed by them.
        enableEdgeToEdge()
        // Only a fresh start: a recreated activity still carries the intent it was started with,
        // and offering the same shared place again after a rotation would be a bug.
        if (savedInstanceState == null) handlePlaceIntent(intent)
        setContent {
            CaelisTheme {
                CaelisApp(mainViewModel)
            }
        }
        // CameraX initialises on its own threads (camera enumeration, no device opened, no
        // permission needed). Started on the first AR entry instead, it was not ready until ~490 ms
        // into the screen and the camera picture arrived ~1.1 s after the tap. Posted, so it does not
        // compete with the first frame of the app itself.
        window.decorView.post { ProcessCameraProvider.getInstance(applicationContext) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleTask: a share while the app is open arrives here, not in onCreate.
        handlePlaceIntent(intent)
    }

    /** A text shared from a map app or a geo: link. Any app can send one, so it is only parsed. */
    private fun handlePlaceIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> if (intent.type == "text/plain") {
                mainViewModel.receiveSharedPlace(
                    text = intent.getStringExtra(Intent.EXTRA_TEXT),
                    subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
                )
            }
            Intent.ACTION_VIEW -> if (intent.data?.scheme == "geo") {
                mainViewModel.receiveSharedPlace(text = intent.dataString, subject = null)
            }
        }
    }
}

@Composable
private fun CaelisApp(viewModel: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val screen by viewModel.screen.collectAsStateWithLifecycle()
    val setup by viewModel.setup.collectAsStateWithLifecycle()
    val advanced by viewModel.advanced.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val blockers by viewModel.blockers.collectAsStateWithLifecycle()
    val calibration by viewModel.calibrationTarget.collectAsStateWithLifecycle()
    val floorMs by viewModel.intervalFloorMs.collectAsStateWithLifecycle()
    val serviceUnavailable by viewModel.serviceUnavailable.collectAsStateWithLifecycle()
    val apps by viewModel.visibleApps.collectAsStateWithLifecycle()
    val appsLoading by viewModel.appsLoading.collectAsStateWithLifecycle()
    val query by viewModel.appQuery.collectAsStateWithLifecycle()
    val nightVisionTheme by viewModel.nightVisionTheme.collectAsStateWithLifecycle()
    val nightVisionActivationMode by viewModel.nightVisionActivationMode.collectAsStateWithLifecycle()
    val customStartTime by viewModel.customStartTime.collectAsStateWithLifecycle()
    val customEndTime by viewModel.customEndTime.collectAsStateWithLifecycle()
    val debugPreferences by viewModel.debugPreferences.collectAsStateWithLifecycle()
    val notificationPrompted by viewModel.notificationPermissionPrompted.collectAsStateWithLifecycle()
    val incomingPlace by viewModel.incomingPlace.collectAsStateWithLifecycle()

    // Every one of these is granted outside the app, so the state is re-read on each resume.
    LifecycleResumeEffect(Unit) {
        viewModel.refreshSystemState()
        onPauseOrDispose { }
    }

    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshSystemState() }

    LaunchedEffect(notificationPrompted, permissions.notificationsGranted) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !permissions.notificationsGranted &&
            notificationPrompted == false
        ) {
            viewModel.markNotificationPermissionPrompted()
            notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val coroutineScope = rememberCoroutineScope()
    val toastHostState = remember(coroutineScope) { AppToastHostState(coroutineScope) }

    // Read from the platform, not from the result map: a request Android no longer shows (refused
    // twice) answers at once with everything denied, and the state is what the screens show anyway.
    // A refusal or Back turns capture verification off, which cannot work without photos; the toast
    // says why, since a request Android skipped showed nothing. "Select photos" keeps it on: from
    // Android 14 that grants READ_MEDIA_VISUAL_USER_SELECTED only (both are declared; see the
    // manifest for what happened while only one was), and the screen points to the app's settings.
    // The interval after capture is never switched off here: it works without photos.
    val mediaLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshSystemState()
        val now = Permissions.read(context)
        val access = PhotoAccessPrompt.access(now.readMediaImagesGranted, now.readMediaPartialGranted)
        if (setup.verifyCaptures && PhotoAccessPrompt.verifyOffAfterAnswer(access)) {
            viewModel.updateSetup { it.copy(verifyCaptures = false) }
            Toast.makeText(context, R.string.setup_verify_turned_off, Toast.LENGTH_LONG).show()
        }
    }

    // Calibration is not an activity result any more: the capture surface is an overlay window put up
    // over the *real* camera app, so it outlives this activity going to the background and reports
    // back through CalibrationOverlay.lastResult, which the view model collects. Starting it from this
    // (foreground) context is what keeps the camera launch from being a background activity start.
    val overlayMissingMessage = stringResource(R.string.home_block_overlay)
    val startCalibration: () -> Unit = {
        if (!CalibrationOverlay.start(context, setup.targetPackage)) {
            if (permissions.canDrawOverlays) {
                // Permission is there, so the surface itself refused to come up.
                toastHostState.showToast(R.string.ovl_calib_unavailable)
            } else {
                toastHostState.showToast(overlayMissingMessage)
                context.launchSafely(Permissions.overlaySettings(context), toastHostState)
            }
        }
    }

    // Recording a mode is an overlay over the camera app, like calibration, and reports back through
    // ModeRecordingOverlay.lastResult, which the view model collects into the draft.
    val startModeRecording: () -> Unit = {
        val pkg = viewModel.modeDraft.value.packageName
        if (pkg != null) {
            when (ModeRecordingOverlay.start(context, pkg)) {
                ModeRecordingOverlay.StartResult.STARTED -> Unit
                ModeRecordingOverlay.StartResult.NO_OVERLAY_PERMISSION -> {
                    toastHostState.showToast(overlayMissingMessage)
                    context.launchSafely(Permissions.overlaySettings(context), toastHostState)
                }
                ModeRecordingOverlay.StartResult.NO_SERVICE ->
                    toastHostState.showToast(R.string.custom_mode_needs_service)
                ModeRecordingOverlay.StartResult.FAILED ->
                    toastHostState.showToast(R.string.ovl_calib_unavailable)
            }
        }
    }
    // The test runs over the camera app, where our own toast host is not on screen: a system toast is.
    val testResources = LocalResources.current
    val testModeDraft: () -> Unit = {
        val started = viewModel.testModeDraft { result ->
            val message = when (result) {
                null -> testResources.getString(R.string.custom_mode_test_no_app)
                CustomReplayResult.Switched -> testResources.getString(R.string.custom_mode_test_switched)
                CustomReplayResult.Already -> testResources.getString(R.string.custom_mode_test_already)
                CustomReplayResult.Cancelled -> testResources.getString(R.string.custom_mode_test_cancelled)
                is CustomReplayResult.StepNotFound ->
                    testResources.getString(R.string.custom_mode_test_step_failed, result.index + 1)
                is CustomReplayResult.ScreenMismatch ->
                    testResources.getString(R.string.custom_mode_test_screen_mismatch, result.index + 1)
                is CustomReplayResult.GestureRejected ->
                    testResources.getString(R.string.custom_mode_test_step_failed, result.index + 1)
            }
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
        }
        if (!started) toastHostState.showToast(R.string.custom_mode_needs_service)
    }

    // The profile the *session* will run with, not the one the package alone suggests: a periodic tap
    // runs CameraProfiles.passthrough whatever app it names, so gating the Advanced extras on
    // forPackage offered "launch in Night Sight" and the adaptive long-exposure wait as supported for
    // a periodic tap on Google Camera, where both silently do nothing.
    val profile = remember(setup.mode, setup.targetPackage) {
        CameraProfiles.forTrigger(setup.triggerMode())
    }

    BackHandler(enabled = screen != Screen.HOME) { viewModel.back() }

    val homeScrollState = rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }
    val saveableStateHolder = rememberSaveableStateHolder()

    androidx.compose.runtime.CompositionLocalProvider(
        LocalToastHostState provides toastHostState,
        LocalDownloadTerrainForPlace provides viewModel::downloadTerrainForPlace,
    ) {
        androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {
            AppNavigationShell(
                current = screen,
                onNavigate = viewModel::navigate,
                // Top-level navigation bar is shown on home, the forecast and settings; sub-screens and standalone tools leave by Back.
                enabled = screen == Screen.HOME || screen == Screen.SETTINGS || screen == Screen.FORECAST,
            ) {
                // Screens arrive on the expressive springs: a small scale-up under a cross-fade, which is the
                // expressive "container transform without a shared element" and reads as one surface being
                // replaced rather than two sliding past each other.
                // Read off the theme here rather than inside `transitionSpec`, which is not a composable scope.
                val spatial = ExpressiveMotion.spatial<Float>()
                val effects = ExpressiveMotion.effects<Float>()
                AnimatedContent(
                    targetState = screen,
                    transitionSpec = {
                        (scaleIn(initialScale = 0.94f, animationSpec = spatial) +
                            fadeIn(animationSpec = effects))
                            .togetherWith(
                                scaleOut(targetScale = 0.94f, animationSpec = spatial) +
                                    fadeOut(animationSpec = effects)
                            )
                            .using(SizeTransform(clip = false))
                    },
                    label = "screen",
                ) { visible ->
                    saveableStateHolder.SaveableStateProvider(key = visible) {
                        CaelisScreen(
                            screen = visible,
                            viewModel = viewModel,
                            setup = setup,
                            advanced = advanced,
                            permissions = permissions,
                            snapshot = snapshot,
                            blockers = blockers,
                            calibration = calibration,
                            floorMs = floorMs,
                            serviceUnavailable = serviceUnavailable,
                            apps = apps,
                            appsLoading = appsLoading,
                            query = query,
                            profile = profile,
                            nightVisionTheme = nightVisionTheme,
                            nightVisionActivationMode = nightVisionActivationMode,
                            customStartTime = customStartTime,
                            customEndTime = customEndTime,
                            debugPreferences = debugPreferences,
                            homeScrollState = homeScrollState,
                            startCalibration = startCalibration,
        startModeRecording = startModeRecording,
        testModeDraft = testModeDraft,
                            onRequestNotifications = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    context.launchSafely(Permissions.notificationSettings(context))
                                }
                            },
                            onRequestMediaPermission = {
                                mediaLauncher.launch(Permissions.photoRequest())
                            },
                        )
                    }
                }
            }

            // Over whichever screen is open: a share can arrive at any moment.
            incomingPlace?.let { incoming ->
                val horizonLocation by viewModel.horizonLocation.collectAsStateWithLifecycle()
                val hasFix by viewModel.horizonHasGpsFix.collectAsStateWithLifecycle()
                val resources = LocalResources.current
                IncomingPlaceSheet(
                    incoming = incoming,
                    gpsLocation = horizonLocation.takeIf { hasFix },
                    onContinue = { place, prefill ->
                        viewModel.continueIncomingPlace(place, prefill)
                        place?.let {
                            toastHostState.showToast(resources.getString(R.string.incoming_place_saved, it.name))
                        }
                    },
                    onDismiss = viewModel::dismissIncomingPlace,
                )
            }

            AppToastHost(
                hostState = toastHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 80.dp)
                    .navigationBarsPadding(),
            )
        }
    }
}

/**
 * One screen, chosen by [screen]. Split out of [CaelisApp] only so the animated container
 * above it has a single child to swap; every argument is still the hoisted state the view model owns.
 */
@Composable
private fun CaelisScreen(
    screen: Screen,
    viewModel: MainViewModel,
    setup: SetupUiState,
    advanced: AdvancedSettings,
    permissions: PermissionState,
    snapshot: SessionSnapshot,
    blockers: List<StartBlocker>,
    calibration: TapTarget?,
    floorMs: Long,
    serviceUnavailable: Boolean,
    apps: List<AppEntry>,
    appsLoading: Boolean,
    query: String,
    profile: CameraProfile,
    nightVisionTheme: com.dazix.caelis.domain.nightsky.NightVisionTheme,
    nightVisionActivationMode: com.dazix.caelis.domain.nightsky.NightVisionActivationMode,
    customStartTime: java.time.LocalTime,
    customEndTime: java.time.LocalTime,
    debugPreferences: com.dazix.caelis.data.DebugPreferences,
    homeScrollState: ScrollState,
    startCalibration: () -> Unit,
    startModeRecording: () -> Unit,
    testModeDraft: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestMediaPermission: () -> Unit,
) {
    val context = LocalContext.current
    val customModes by viewModel.customModes.collectAsStateWithLifecycle()
    val modeDraft by viewModel.modeDraft.collectAsStateWithLifecycle()
    val horizonSettings by viewModel.horizonSettings.collectAsStateWithLifecycle()
    val arCoreSettings by viewModel.arCoreSettings.collectAsStateWithLifecycle()
    val forecastConsent by viewModel.forecastConsent.collectAsStateWithLifecycle()
    val horizonState by viewModel.horizonState.collectAsStateWithLifecycle()
    val focusTerrainDownload by viewModel.focusTerrainDownload.collectAsStateWithLifecycle()
    val horizonLocation by viewModel.horizonLocation.collectAsStateWithLifecycle()
    val effectiveHorizonRangeKm by viewModel.effectiveHorizonRangeKm.collectAsStateWithLifecycle()
    val storageMetrics by viewModel.storageMetrics.collectAsStateWithLifecycle()
    val offlineRegions by viewModel.offlineRegions.collectAsStateWithLifecycle()
    val offlineDownloadState by viewModel.offlineDownloadState.collectAsStateWithLifecycle()
    val offlineDraft by viewModel.offlineDraft.collectAsStateWithLifecycle()
    val userMaps by viewModel.userMaps.collectAsStateWithLifecycle()
    val userMapFailure by viewModel.userMapFailure.collectAsStateWithLifecycle()
    val offlineMapSource by viewModel.offlineMapSource.collectAsStateWithLifecycle()
    val offlineTilesOnDevice by viewModel.offlineTilesOnDevice.collectAsStateWithLifecycle()
    val offlineCachedTiles by viewModel.offlineCachedTiles.collectAsStateWithLifecycle()

    // LocalResources, not LocalContext: a Configuration change does not invalidate LocalContext
    // reads, so a string fetched through the context can be stale after a locale switch.
    val resources = LocalResources.current

    // The system file chooser for a hand-imported elevation tile. Present in every build, including
    // one made from source with INTERNET removed from the manifest.
    val terrainImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importTerrainTile(uri) { result ->
                val message = when (result) {
                    is com.dazix.caelis.data.horizon.DemTileImporter.Result.Imported ->
                        resources.getString(R.string.horizon_import_ok, result.key.name)
                    is com.dazix.caelis.data.horizon.DemTileImporter.Result.NotATile ->
                        resources.getString(R.string.horizon_import_not_a_tile)
                    is com.dazix.caelis.data.horizon.DemTileImporter.Result.Failed ->
                        resources.getString(R.string.horizon_import_failed)
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    val openAccessibilitySettings = rememberAccessibilityDisclosure {
        context.launchSafely(Permissions.accessibilitySettings())
    }

    when (screen) {
        Screen.HOME -> HomeScreen(
            snapshot = snapshot,
            setup = setup,
            calibrated = calibration != null,
            blockers = blockers,
            serviceUnavailable = serviceUnavailable,
            handheldWarning = advanced.handheldWarning,
            scrollState = homeScrollState,
            onStart = viewModel::start,
            onStop = viewModel::stop,
            onPause = viewModel::pause,
            onResume = viewModel::resume,
            onNavigate = viewModel::navigate,
            onCalibrate = startCalibration,
            onOpenAccessibilitySettings = openAccessibilitySettings,
            onOpenOverlaySettings = { context.launchSafely(Permissions.overlaySettings(context)) },
            onDismissServiceMessage = viewModel::dismissServiceMessage,
            launchMode = LaunchModeOptions.inForce(advanced, profile, setup.targetPackage, customModes)
                ?.let { launchModeName(it) },
        )

        Screen.SETUP -> SetupScreen(
            state = setup,
            floorMs = floorMs,
            mediaPermissionGranted = permissions.readMediaImagesGranted,
            mediaPermissionPartial = permissions.readMediaPartialGranted,
            onChange = { updated -> viewModel.updateSetup { updated } },
            onJitterChange = viewModel::setTargetJitter,
            onRequestMediaPermission = onRequestMediaPermission,
            onOpenAppSettings = { context.launchSafely(Permissions.appInfo(context)) },
            onBack = viewModel::back,
        )

        Screen.RAMP -> RampScreen(
            state = setup,
            floorMs = floorMs,
            onChange = { updated -> viewModel.updateSetup { updated } },
            onBack = viewModel::back,
        )

        Screen.ADVANCED -> AdvancedScreen(
            settings = advanced,
            profile = profile,
            targetLabel = setup.targetPackage?.let { setup.targetLabel ?: it },
            overlayAllowed = permissions.canDrawOverlays,
            mediaPermissionGranted = permissions.readMediaImagesGranted,
            mediaPermissionPartial = permissions.readMediaPartialGranted,
            onChange = { updated -> viewModel.updateAdvanced { updated } },
            onRequestMediaPermission = onRequestMediaPermission,
            onOpenAppSettings = { context.launchSafely(Permissions.appInfo(context)) },
            onBack = viewModel::back,
            targetPackage = setup.targetPackage,
            customModes = customModes,
            onManageCustomModes = viewModel::openCustomModes,
        )

        Screen.CUSTOM_MODES -> CustomModesScreen(
            modes = customModes,
            onNew = viewModel::newCustomMode,
            onEdit = viewModel::editCustomMode,
            onBack = viewModel::back,
        )

        Screen.CUSTOM_MODE_EDIT -> CustomModeEditScreen(
            draft = modeDraft,
            onChange = viewModel::updateModeDraft,
            onRecord = startModeRecording,
            onTest = testModeDraft,
            onSave = viewModel::saveModeDraft,
            onDelete = viewModel::deleteModeDraft,
            onBack = viewModel::back,
        )

        Screen.ONBOARDING -> OnboardingScreen(
            permissions = permissions,
            onOpenAppInfo = { context.launchSafely(Permissions.appInfo(context)) },
            onOpenAccessibilitySettings = openAccessibilitySettings,
            onOpenOverlaySettings = { context.launchSafely(Permissions.overlaySettings(context)) },
            onRequestNotifications = onRequestNotifications,
            onRequestBatteryExemption = {
                context.launchSafely(Permissions.batteryOptimizationExemption(context))
            },
            onOpenExactAlarmSettings = {
                context.launchSafely(Permissions.exactAlarmSettings(context))
            },
            onRefresh = viewModel::refreshSystemState,
            onBack = viewModel::back,
        )

        Screen.APP_PICKER -> AppPickerScreen(
            apps = apps,
            query = query,
            loading = appsLoading,
            selectedPackage = setup.targetPackage,
            onQueryChange = viewModel::setAppQuery,
            onSelect = viewModel::selectApp,
            onClear = viewModel::clearApp,
            onBack = viewModel::back,
        )

        Screen.SUN_AR -> com.dazix.caelis.ui.solar.SunArScreen(
            onBack = viewModel::back,
            onOpenTerrainSettings = viewModel::openTerrainDownloadSettings,
        )

        Screen.NIGHT_SKY_AR -> com.dazix.caelis.ui.nightsky.NightSkyArScreen(
            onBack = viewModel::back,
            onOpenTerrainSettings = viewModel::openTerrainDownloadSettings,
        )

        Screen.SETTINGS -> SettingsScreen(
            theme = nightVisionTheme,
            activationMode = nightVisionActivationMode,
            startTime = customStartTime,
            endTime = customEndTime,
            debugPreferences = debugPreferences,
            storageMetrics = storageMetrics,
            horizonSettings = horizonSettings,
            arCoreSettings = arCoreSettings,
            geospatialAvailable = viewModel.geospatialAvailable,
            onArCoreConsentChange = viewModel::setArCoreConsent,
            onGeospatialConsentChange = viewModel::setGeospatialConsent,
            forecastConsent = forecastConsent == true,
            onForecastConsentChange = viewModel::setForecastConsent,
            horizonState = horizonState,
            canDownloadTerrain = viewModel.canDownloadTerrain,
            missingTerrainTiles = remember(horizonState, horizonSettings, horizonLocation) { viewModel.missingTerrainTiles() },
            cachedTerrainBytes = remember(horizonState) { viewModel.cachedTerrainBytes() },
            effectiveRangeKm = effectiveHorizonRangeKm,
            onHorizonEnabledChange = viewModel::setHorizonEnabled,
            onHorizonAutoRangeChange = viewModel::setHorizonAutoRange,
            onHorizonRangeChange = viewModel::setHorizonRangeKm,
            onHorizonAutoDownloadChange = viewModel::setHorizonAutoDownload,
            onHorizonConfirmLimitChange = viewModel::setHorizonConfirmLimitMb,
            onConfirmTerrainDownload = viewModel::confirmTerrainDownload,
            onHorizonShadeOccludedChange = viewModel::setHorizonShadeOccluded,
            onHorizonWifiOnlyChange = viewModel::setHorizonWifiOnly,
            onHorizonRealInNightSkyChange = viewModel::setRealHorizonInNightSky,
            onHorizonNetworkConsent = viewModel::answerHorizonConsent,
            // The button is the tap that confirms the run, whatever its size.
            onDownloadTerrain = { viewModel.downloadTerrainForCurrentLocation(userConfirmed = true) },
            onImportTerrain = { terrainImportLauncher.launch(arrayOf("*/*")) },
            onClearTerrainCache = viewModel::clearTerrainCache,
            onClearDemCache = viewModel::clearDemCache,
            onClearProfiles = viewModel::clearProfiles,
            onStartLocationUpdates = viewModel::startHorizonLocationUpdates,
            onStopLocationUpdates = viewModel::stopHorizonLocationUpdates,
            onRefreshLocation = viewModel::refreshHorizonLocation,
            onThemeChange = viewModel::setNightVisionTheme,
            onActivationModeChange = viewModel::setNightVisionActivationMode,
            onStartTimeChange = viewModel::setCustomStartTime,
            onEndTimeChange = viewModel::setCustomEndTime,
            onDebugPreferencesChange = viewModel::setDebugPreferences,
            onNavigateToOfflineTerrain = { viewModel.navigate(Screen.OFFLINE_TERRAIN) },
            focusTerrainDownload = focusTerrainDownload,
            onTerrainDownloadFocused = viewModel::terrainDownloadFocused,
            onBack = viewModel::back,
        )

        Screen.OFFLINE_TERRAIN -> com.dazix.caelis.ui.horizon.OfflineTerrainScreen(
            draft = offlineDraft,
            onDraftChange = viewModel::updateOfflineDraft,
            savedRegions = offlineRegions,
            downloadState = offlineDownloadState,
            currentLocation = horizonLocation,
            onEstimate = viewModel::estimateOfflineTiles,
            onExactLength = viewModel::exactOfflineLength,
            freeDiskBytes = viewModel::freeDiskBytes,
            onDownloadRegion = viewModel::downloadOfflineRegion,
            onChooseOnMap = {
                viewModel.refreshOfflineTilesOnDevice()
                viewModel.navigate(Screen.OFFLINE_TERRAIN_MAP)
            },
            onCancelDownload = viewModel::cancelOfflineDownload,
            onResetDownloadState = viewModel::resetOfflineDownloadState,
            onDeleteRegion = viewModel::deleteOfflineRegion,
            mapFiles = userMaps,
            mapFailure = userMapFailure,
            onAddMapFile = viewModel::addUserMap,
            onRemoveMapFile = viewModel::removeUserMap,
            onRefreshMapFiles = viewModel::refreshUserMaps,
            onBack = viewModel::back,
        )

        Screen.OFFLINE_TERRAIN_MAP -> com.dazix.caelis.ui.horizon.OfflineTerrainMapScreen(
            draft = offlineDraft,
            onDraftChange = viewModel::updateOfflineDraft,
            tilesOnDevice = offlineTilesOnDevice,
            cachedTiles = offlineCachedTiles,
            phoneLocation = horizonLocation,
            userMaps = userMaps,
            mapSource = offlineMapSource,
            onMapSourceChange = viewModel::setOfflineMapSource,
            onRefreshUserMaps = viewModel::refreshUserMaps,
            openUserMaps = viewModel::openUserMaps,
            onDone = viewModel::back,
        )

        Screen.STUDIO -> com.dazix.caelis.ui.studio.StudioScreen(onBack = viewModel::back)

        Screen.FORECAST -> com.dazix.caelis.ui.forecast.ForecastScreen()
    }
}

private fun Context.launchSafely(intent: Intent, toastHostState: AppToastHostState? = null) {
    val result = runCatching { startActivity(intent) }
    if (result.isFailure) {
        toastHostState?.showToast(R.string.common_unsupported)
            ?: runCatching { Toast.makeText(this, R.string.common_unsupported, Toast.LENGTH_LONG).show() }
    }
}
