package com.dazix.caelis.ui.horizon

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dazix.caelis.R
import com.dazix.caelis.data.horizon.OfflineTerrainDownloader
import com.dazix.caelis.data.horizon.StorageMetrics
import com.dazix.caelis.data.map.BasemapHolder
import com.dazix.caelis.data.map.OpenedUserMaps
import com.dazix.caelis.data.map.UserMapStatus
import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.map.Basemap
import com.dazix.caelis.domain.map.GeoPoint
import com.dazix.caelis.domain.map.MapCamera
import com.dazix.caelis.domain.map.MapCoverage
import com.dazix.caelis.domain.map.MapGesturePolicy
import com.dazix.caelis.domain.map.MapInitialView
import com.dazix.caelis.domain.map.MapSource
import com.dazix.caelis.domain.map.MapSourcePolicy
import com.dazix.caelis.domain.map.MapViewport
import com.dazix.caelis.domain.map.OfflineDraft
import com.dazix.caelis.domain.map.OfflineEstimator
import com.dazix.caelis.domain.map.SelectionStyle
import com.dazix.caelis.domain.map.TileGrid
import com.dazix.caelis.domain.map.TileSelection
import com.dazix.caelis.domain.map.UserMapAvailability
import com.dazix.caelis.domain.map.UserMapCoveragePolicy
import com.dazix.caelis.domain.solar.GeoLocation
import com.dazix.caelis.ui.AppIcons
import kotlinx.coroutines.launch
import kotlin.math.ceil

/**
 * Full-screen picker of the offline-terrain region on the built-in map. It changes the shared
 * [OfflineDraft] only; it starts no download, reads no network and needs none (the map is a
 * resource of the app), so the text-field path of the form stays complete without it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineTerrainMapScreen(
    draft: OfflineDraft,
    onDraftChange: ((OfflineDraft) -> OfflineDraft) -> Unit,
    tilesOnDevice: Set<DemTileKey>,
    cachedTiles: Set<DemTileKey>,
    phoneLocation: GeoLocation?,
    userMaps: List<UserMapStatus>,
    mapSource: MapSource,
    onMapSourceChange: (MapSource) -> Unit,
    onRefreshUserMaps: () -> Unit,
    openUserMaps: suspend () -> OpenedUserMaps,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    // A file may have been moved since the list screen was left; the switch is shown from what is readable now.
    LaunchedEffect(Unit) { onRefreshUserMaps() }
    val availableMaps = remember(userMaps) { userMaps.filter { it.availability == UserMapAvailability.Available } }
    val source = MapSourcePolicy.effective(mapSource, availableMaps.size)
    var basemap by remember { mutableStateOf(BasemapHolder.peek()) }
    var loadFailed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (basemap == null) {
            basemap = BasemapHolder.get(context)
            loadFailed = basemap == null
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.offline_map_title)) },
                navigationIcon = {
                    IconButton(onClick = onDone) {
                        Icon(AppIcons.Back, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
        bottomBar = {
            SelectionBar(draft = draft, tilesOnDevice = tilesOnDevice, cachedTiles = cachedTiles, onDone = onDone)
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            MapPicker(
                basemap = basemap,
                draft = draft,
                onDraftChange = onDraftChange,
                // Hatched as "already on the device" whether kept or only cached: neither is downloaded again,
                // and the bottom bar says so. Hatching only dem_offline left cached tiles looking like new ones.
                tilesOnDevice = remember(tilesOnDevice, cachedTiles) { tilesOnDevice + cachedTiles },
                phoneLocation = phoneLocation,
                source = source,
                switchVisible = MapSourcePolicy.switchVisible(availableMaps.size),
                onSourceChange = onMapSourceChange,
                userMapFiles = availableMaps,
                openUserMaps = openUserMaps,
            )
            if (basemap == null) {
                Text(
                    text = stringResource(if (loadFailed) R.string.offline_map_load_failed else R.string.offline_map_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            }
        }
    }
}

@Composable
private fun SelectionBar(
    draft: OfflineDraft,
    tilesOnDevice: Set<DemTileKey>,
    cachedTiles: Set<DemTileKey>,
    onDone: () -> Unit,
) {
    val tiles = remember(draft.style, draft.circleCenter, draft.radiusKm, draft.tiles) { draft.selectedTiles() }
    val estimate = remember(tiles, tilesOnDevice, cachedTiles) {
        OfflineEstimator.estimate(
            tiles = tiles,
            offlineKeys = tilesOnDevice,
            cachedKeys = cachedTiles,
            avgCompressedBytes = OfflineTerrainDownloader.AVERAGE_COMPRESSED_TILE_BYTES,
            offlineSize = { OfflineTerrainDownloader.DISK_TILE_BYTES },
        )
    }
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = when {
                        tiles.isEmpty() -> stringResource(R.string.offline_map_summary_none)
                        // Tiles only in the cache need no download either: "≈ 0 B to download" read as a fault.
                        estimate.networkBytes == 0L -> stringResource(
                            R.string.offline_map_summary_on_device,
                            pluralStringResource(R.plurals.offline_tile_count, tiles.size, tiles.size),
                        )
                        else -> stringResource(
                            R.string.offline_map_summary,
                            pluralStringResource(R.plurals.offline_tile_count, tiles.size, tiles.size),
                            StorageMetrics.formatBytes(estimate.networkBytes),
                        )
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.offline_map_legend),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.offline_map_done))
            }
        }
    }
}

/** A brush stroke in progress: whether it adds or removes, and where the finger was last. */
private class Brush {
    var adding = true
    var lastX = 0f
    var lastY = 0f
}

@Composable
private fun MapPicker(
    basemap: Basemap?,
    draft: OfflineDraft,
    onDraftChange: ((OfflineDraft) -> OfflineDraft) -> Unit,
    tilesOnDevice: Set<DemTileKey>,
    phoneLocation: GeoLocation?,
    source: MapSource,
    switchVisible: Boolean,
    onSourceChange: (MapSource) -> Unit,
    userMapFiles: List<UserMapStatus>,
    openUserMaps: suspend () -> OpenedUserMaps,
) {
    val localDensity = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val currentDraft by rememberUpdatedState(draft)
    // The radius and the brush strokes live here while the finger is down and go to the shared draft
    // once, at the end: each move event through the ViewModel recomposed the whole app and re-ran the
    // size estimate of the bottom bar at touch rate.
    var live by remember { mutableStateOf<OfflineDraft?>(null) }
    var gestureEnds by remember { mutableStateOf(0) }
    val shown = live ?: draft
    val currentOnDraftChange by rememberUpdatedState(onDraftChange)
    val currentPhone by rememberUpdatedState(phoneLocation)

    val viewportState = remember { mutableStateOf<MapViewport?>(null) }
    var viewport by viewportState
    var size by remember { mutableStateOf(IntSize.Zero) }
    var draggingHandle by remember { mutableStateOf(false) }

    LaunchedEffect(size) {
        if (size.width > 0 && size.height > 0) {
            val w = size.width.toDouble()
            val h = size.height.toDouble()
            viewport = viewport?.withSize(w, h) ?: run {
                val camera = MapInitialView.choose(
                    saved = currentDraft.camera,
                    formCenter = currentDraft.circleCenter,
                    radiusKm = currentDraft.radiusKm,
                    phone = currentPhone?.let { GeoPoint(it.latitude, it.longitude) },
                    minSidePx = minOf(w, h),
                )
                MapViewport.ofGeo(camera.lat, camera.lon, camera.zoom, w, h)
            }
        }
    }

    // The city names are chosen for the app language when the paths are built, so a language switch (which
    // rebuilds the activity anyway) cannot leave the old names behind.
    val languageTag = LocalConfiguration.current.locales[0].toLanguageTag()
    val built = rememberBuiltBasemap(basemap, viewportState, languageTag)
    // Only the zoom is read in composition: a pan changes the viewport every frame and must only redraw.
    val densityNow = localDensity.density.toDouble()
    val zoomHint by remember(shown.style, densityNow) {
        derivedStateOf {
            viewportState.value?.zoom?.let { MapGesturePolicy.showZoomInHint(shown.style, it, densityNow) } == true
        }
    }
    val userMapsShown = source == MapSource.USER_MAPS
    val fileKey = remember(userMapFiles) { userMapFiles.map { it.file.uri } }
    val coverage = remember(userMapFiles) { MapCoverage.union(userMapFiles.mapNotNull { it.coverage }) }
    val coverageOutline = remember(coverage) { UserMapCoveragePolicy.outline(coverage) }
    // Set by the layer when no file could be opened after all; reset when the set of files changes and when the
    // user re-selects My maps, so switching away and back is a retry after a transient failure.
    var userMapsFailed by remember(fileKey, userMapsShown) { mutableStateOf(false) }
    val outsideMaps by remember(coverage, userMapsShown) {
        derivedStateOf {
            userMapsShown && viewportState.value?.let { UserMapCoveragePolicy.centreOutside(coverage, it.center) } == true
        }
    }
    val brush = remember { Brush() }
    val textMeasurer = rememberTextMeasurer(cacheSize = 128)

    val tapScope = rememberCoroutineScope()
    val host = remember {
        object : MapGestureHost {
            override val density: Float get() = localDensity.density

            private fun circleHandle(): Offset? {
                val vp = viewport ?: return null
                val d = live ?: currentDraft
                if (d.style != SelectionStyle.CIRCLE) return null
                val c = d.circleCenter ?: return null
                val centre = vp.project(c.lat, c.lon)
                val reach = d.radiusKm * MapGesturePolicy.pxPerKm(c.lat, vp.zoom)
                return Offset((centre.x + reach).toFloat(), centre.y.toFloat())
            }

            override fun handleHit(x: Float, y: Float): Boolean {
                val handle = circleHandle() ?: return false
                val vp = viewport ?: return false
                val c = (live ?: currentDraft).circleCenter ?: return false
                val hitPx = MapGesturePolicy.HANDLE_HIT_DP * localDensity.density
                // At a low zoom the handle sits a few pixels from the centre: grabbing it there would
                // turn every press near the circle into a radius drag. The semantics actions remain.
                val reachPx = (live ?: currentDraft).radiusKm * MapGesturePolicy.pxPerKm(c.lat, vp.zoom)
                if (!MapGesturePolicy.handleSeparable(reachPx, hitPx)) return false
                return MapGesturePolicy.hitsHandle(
                    MapGesturePolicy.distance(x.toDouble(), y.toDouble(), handle.x.toDouble(), handle.y.toDouble()),
                    hitPx,
                )
            }

            override fun onPan(dx: Float, dy: Float) {
                viewport = viewport?.pan(dx.toDouble(), dy.toDouble())
            }

            override fun onZoom(deltaZoom: Double, focalX: Float, focalY: Float) {
                val vp = viewport ?: return
                viewport = vp.zoomAbout(MapGesturePolicy.clampZoomDelta(vp.zoom, deltaZoom), focalX.toDouble(), focalY.toDouble())
            }

            override fun onTap(x: Float, y: Float) {
                val vp = viewport ?: return
                val point = vp.unproject(x.toDouble(), y.toDouble())
                val change: (OfflineDraft) -> OfflineDraft = when (currentDraft.style) {
                    SelectionStyle.CIRCLE -> { d -> d.withCenter(point.lat, point.lon) }
                    SelectionStyle.TILES -> {
                        if (!MapGesturePolicy.tilesSelectable(vp.zoom, localDensity.density.toDouble())) return
                        val key = MapGesturePolicy.tileAt(point.lat, point.lon) ?: return
                        val toggle: (OfflineDraft) -> OfflineDraft = { d -> d.toggle(key) }
                        toggle
                    }
                }
                // Shown from the local draft in this frame; the ViewModel, whose update recomposes the whole
                // app (22 ms a tap on a Pixel 7 Pro), gets it one frame later, so the tile reacts at once.
                // No persistView(): a tap does not move the view.
                live = change(live ?: currentDraft)
                tapScope.launch {
                    withFrameNanos { }
                    currentOnDraftChange(change)
                }
            }

            override fun onHandleDrag(x: Float, y: Float) {
                val vp = viewport ?: return
                val c = (live ?: currentDraft).circleCenter ?: return
                val centre = vp.project(c.lat, c.lon)
                val dist = MapGesturePolicy.distance(x.toDouble(), y.toDouble(), centre.x, centre.y)
                draggingHandle = true
                val km = MapGesturePolicy.radiusForHandleDistance(dist, c.lat, vp.zoom)
                live = (live ?: currentDraft).withRadius(km)
            }

            override fun onPaintStart(x: Float, y: Float): Boolean {
                val vp = viewport ?: return false
                if (currentDraft.style != SelectionStyle.TILES) return false
                if (!MapGesturePolicy.tilesSelectable(vp.zoom, localDensity.density.toDouble())) return false
                val point = vp.unproject(x.toDouble(), y.toDouble())
                val key = MapGesturePolicy.tileAt(point.lat, point.lon) ?: return false
                // The first tile decides whether the stroke adds or removes, so one drag never does both.
                brush.adding = key !in ((live ?: currentDraft).tiles?.keys ?: emptySet())
                brush.lastX = x
                brush.lastY = y
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                val adding = brush.adding
                live = (live ?: currentDraft).paint(key, adding)
                return true
            }

            override fun onPaintMove(x: Float, y: Float) {
                val vp = viewport ?: return
                // A fast drag jumps over tiles: sample the line from the last point in steps of half a tile.
                val step = MapGesturePolicy.tileSizePx(vp.zoom) / 2.0
                val distance = MapGesturePolicy.distance(brush.lastX.toDouble(), brush.lastY.toDouble(), x.toDouble(), y.toDouble())
                val count = ceil(distance / step).toInt().coerceIn(1, 200)
                val keys = LinkedHashSet<DemTileKey>()
                for (i in 1..count) {
                    val px = brush.lastX + (x - brush.lastX) * i / count
                    val py = brush.lastY + (y - brush.lastY) * i / count
                    val point = vp.unproject(px.toDouble(), py.toDouble())
                    MapGesturePolicy.tileAt(point.lat, point.lon)?.let { keys += it }
                }
                brush.lastX = x
                brush.lastY = y
                val adding = brush.adding
                if (keys.isNotEmpty()) live = keys.fold(live ?: currentDraft) { acc, key -> acc.paint(key, adding) }
            }

            override fun onGestureEnd() {
                draggingHandle = false
                live?.let { done ->
                    currentOnDraftChange { it.copy(radiusKm = done.radiusKm, tiles = done.tiles, tilesSeeded = done.tilesSeeded) }
                }
                gestureEnds++
                persistView()
            }

            /** Stored with the draft at the end of a gesture, not on dispose: leaving the screen resets the draft. */
            private fun persistView() {
                val vp = viewport ?: return
                val centre = vp.center
                currentOnDraftChange { it.withCamera(MapCamera(centre.lat, centre.lon, vp.zoom)) }
            }
        }
    }

    val scheme = MaterialTheme.colorScheme
    val colors = remember(scheme) {
        BasemapColors(
            water = scheme.secondaryContainer,
            land = scheme.surfaceContainerLowest,
            border = scheme.outline,
            place = scheme.onSurface,
            placeText = scheme.onSurfaceVariant,
        )
    }
    val overlay = remember(scheme) {
        OverlayColors(
            selected = scheme.primary,
            hatch = scheme.tertiary,
            grid = scheme.outline.copy(alpha = 0.45f),
            handleRing = scheme.onPrimary,
            labelBackground = scheme.surface.copy(alpha = 0.88f),
            labelText = scheme.onSurface,
            phone = scheme.secondary,
            coverage = scheme.outline,
        )
    }
    val placeStyle = MaterialTheme.typography.labelSmall
    val labelStyle = MaterialTheme.typography.labelLarge

    // Dropped once the shared draft has caught up with the gesture, so the screen never flashes the old one.
    LaunchedEffect(draft, gestureEnds) { live = null }

    val selectedTiles = remember(shown.style, shown.circleCenter, shown.radiusKm, shown.tiles) { shown.selectedTiles() }
    val canvasDescription = stringResource(R.string.offline_map_canvas_desc)
    val radiusLabel = stringResource(R.string.offline_terrain_radius_km, shown.radiusKm)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .semantics { contentDescription = canvasDescription },
    ) {
        // The built-in map is under both sources: outside the user's files it is all there is.
        // Its own composable with stable inputs, so a tap that changes the selection skips it entirely.
        BasemapLayer(built, viewportState, colors, textMeasurer, placeStyle, Modifier.fillMaxSize())

        if (userMapsShown && !userMapsFailed) {
            UserMapLayer(
                viewport = viewportState,
                fileKey = fileKey,
                openUserMaps = openUserMaps,
                onFailed = { userMapsFailed = true },
            )
        }

        // On top of the map view, so that every touch reaches the gestures here and none the map view's own:
        // a sibling above blocks the ones below, and the two sources then behave alike.
        Canvas(Modifier.fillMaxSize().mapGestures(host)) {
            val vp = viewport ?: return@Canvas
            if (userMapsShown) drawCoverageOutline(vp, coverageOutline, overlay.coverage)
            drawSelectionLayers(
                vp = vp,
                draft = shown,
                selectedTiles = selectedTiles,
                tilesOnDevice = tilesOnDevice,
                phone = phoneLocation,
                dragging = draggingHandle,
                colors = overlay,
                textMeasurer = textMeasurer,
                labelStyle = labelStyle,
                radiusLabel = radiusLabel,
            )
        }

        RadiusHandleSemantics(shown, viewportState, onDraftChange)

        MapOverlays(
            draft = shown,
            zoomHint = zoomHint,
            onDraftChange = onDraftChange,
            source = source,
            switchVisible = switchVisible,
            onSourceChange = onSourceChange,
            outsideMaps = outsideMaps,
            userMapsFailed = userMapsShown && userMapsFailed,
        )
    }
}

/**
 * The radius handle has no drag for a screen reader, so it gets a node of its own with the two
 * actions that do the same in 5 km steps. Invisible: the drawn handle is the visual.
 */
@Composable
private fun RadiusHandleSemantics(
    draft: OfflineDraft,
    viewportState: State<MapViewport?>,
    onDraftChange: ((OfflineDraft) -> OfflineDraft) -> Unit,
) {
    val center = draft.circleCenter
    if (center == null || draft.style != SelectionStyle.CIRCLE) return
    val description = stringResource(R.string.offline_map_handle_desc, draft.radiusKm)
    val more = stringResource(R.string.offline_map_radius_more)
    val less = stringResource(R.string.offline_map_radius_less)
    val target = 48.dp
    Box(
        Modifier
            .offset {
                val viewport = viewportState.value ?: return@offset IntOffset.Zero
                val c = viewport.project(center.lat, center.lon)
                val reach = draft.radiusKm * MapGesturePolicy.pxPerKm(center.lat, viewport.zoom)
                val half = (target / 2).roundToPx()
                IntOffset((c.x + reach).toInt() - half, c.y.toInt() - half)
            }
            .size(target)
            .semantics {
                contentDescription = description
                customActions = listOf(
                    CustomAccessibilityAction(more) {
                        onDraftChange { it.withRadius(it.radiusKm + TileSelection.Circle.RADIUS_STEP_KM) }
                        true
                    },
                    CustomAccessibilityAction(less) {
                        onDraftChange { it.withRadius(it.radiusKm - TileSelection.Circle.RADIUS_STEP_KM) }
                        true
                    },
                )
            },
    )
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.MapOverlays(
    draft: OfflineDraft,
    zoomHint: Boolean,
    onDraftChange: ((OfflineDraft) -> OfflineDraft) -> Unit,
    source: MapSource,
    switchVisible: Boolean,
    onSourceChange: (MapSource) -> Unit,
    outsideMaps: Boolean,
    userMapsFailed: Boolean,
) {
    // Style switch first, hint below it: the buttons are what a first-time user looks for.
    Column(
        modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        StyleSwitch(draft, onDraftChange)
        if (switchVisible) SourceSwitch(source, onSourceChange)
        val note = when {
            userMapsFailed -> R.string.offline_map_user_failed
            outsideMaps -> R.string.offline_map_outside_maps
            else -> null
        }
        if (note != null) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)) {
                Text(
                    text = stringResource(note),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
    val message = when {
        zoomHint -> R.string.offline_map_zoom_hint
        draft.style == SelectionStyle.CIRCLE && draft.circleCenter == null -> R.string.offline_map_circle_hint
        draft.style == SelectionStyle.TILES && draft.tiles?.keys.isNullOrEmpty() -> R.string.offline_map_tiles_hint
        else -> null
    } ?: return
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
    ) {
        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

/** Circle or tiles; each style keeps its own state (see [OfflineDraft.withStyle]). */
@Composable
private fun StyleSwitch(draft: OfflineDraft, change: ((OfflineDraft) -> OfflineDraft) -> Unit) {
    val label = stringResource(R.string.offline_map_style_group)
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.padding(4.dp).semantics { contentDescription = label }) {
            val options = listOf(
                SelectionStyle.CIRCLE to R.string.offline_map_style_circle,
                SelectionStyle.TILES to R.string.offline_map_style_tiles,
            )
            options.forEachIndexed { index, (style, text) ->
                SegmentedButton(
                    selected = draft.style == style,
                    onClick = { change { it.withStyle(style) } },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(text))
                }
            }
        }
    }
}

/** Built-in map or the user's map files; the choice is remembered by the caller. */
@Composable
private fun SourceSwitch(source: MapSource, change: (MapSource) -> Unit) {
    val label = stringResource(R.string.offline_map_source_group)
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.padding(4.dp).semantics { contentDescription = label }) {
            val options = listOf(
                MapSource.BUILT_IN to R.string.offline_map_source_builtin,
                MapSource.USER_MAPS to R.string.offline_map_source_user,
            )
            options.forEachIndexed { index, (value, text) ->
                SegmentedButton(
                    selected = source == value,
                    onClick = { change(value) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(text))
                }
            }
        }
    }
}

private class OverlayColors(
    val selected: Color,
    val hatch: Color,
    val grid: Color,
    val handleRing: Color,
    val labelBackground: Color,
    val labelText: Color,
    val phone: Color,
    val coverage: Color,
)

/**
 * Where the user's files end: a dashed outline. The built-in map shows through outside it when the
 * map view's background is transparent, and the outline says where that happens either way.
 */
private fun DrawScope.drawCoverageOutline(vp: MapViewport, corners: List<GeoPoint>?, color: Color) {
    if (corners == null) return
    val path = androidx.compose.ui.graphics.Path()
    corners.forEachIndexed { i, corner ->
        val p = vp.project(corner.lat, corner.lon)
        if (i == 0) path.moveTo(p.x.toFloat(), p.y.toFloat()) else path.lineTo(p.x.toFloat(), p.y.toFloat())
    }
    path.close()
    val dash = 8.dp.toPx()
    drawPath(
        path,
        color,
        style = Stroke(
            width = 1.5.dp.toPx(),
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(dash, dash)),
        ),
    )
}

private fun DrawScope.drawSelectionLayers(
    vp: MapViewport,
    draft: OfflineDraft,
    selectedTiles: Set<DemTileKey>,
    tilesOnDevice: Set<DemTileKey>,
    phone: GeoLocation?,
    dragging: Boolean,
    colors: OverlayColors,
    textMeasurer: TextMeasurer,
    labelStyle: TextStyle,
    radiusLabel: String,
) {
    val widthPx = size.width
    val heightPx = size.height
    val density = this.density

    // Already on the device: hatching, a pattern rather than a colour alone.
    for (key in tilesOnDevice) {
        val r = TileGrid.rect(vp, key)
        if (!r.intersects(widthPx, heightPx)) continue
        if (r.width < 14.0) {
            // Too small for hatching: a tinted fill with an outline and a diagonal, still a pattern and not colour alone.
            val topLeft = Offset(r.left.toFloat(), r.top.toFloat())
            val tileSize = Size(r.width.toFloat(), r.height.toFloat())
            drawRect(colors.hatch.copy(alpha = 0.22f), topLeft, tileSize)
            drawRect(colors.hatch.copy(alpha = 0.45f), topLeft, tileSize, style = Stroke(width = 1.dp.toPx()))
            drawLine(colors.hatch.copy(alpha = 0.45f), Offset(topLeft.x, topLeft.y + tileSize.height), Offset(topLeft.x + tileSize.width, topLeft.y), strokeWidth = 1.dp.toPx())
            continue
        }
        clipRect(r.left.toFloat(), r.top.toFloat(), (r.left + r.width).toFloat(), (r.top + r.height).toFloat()) {
            val gap = 10.dp.toPx()
            var offset = -r.height.toFloat()
            while (offset < r.width) {
                drawLine(
                    colors.hatch.copy(alpha = 0.3f),
                    Offset(r.left.toFloat() + offset, (r.top + r.height).toFloat()),
                    Offset(r.left.toFloat() + offset + r.height.toFloat(), r.top.toFloat()),
                    strokeWidth = 1.dp.toPx(),
                )
                offset += gap
            }
        }
    }

    // Selected: a fill and an outline, so the selection reads without the colour.
    for (key in selectedTiles) {
        val r = TileGrid.rect(vp, key)
        if (!r.intersects(widthPx, heightPx)) continue
        val topLeft = Offset(r.left.toFloat(), r.top.toFloat())
        val tileSize = Size(r.width.toFloat(), r.height.toFloat())
        drawRect(colors.selected.copy(alpha = 0.28f), topLeft, tileSize)
        drawRect(colors.selected, topLeft, tileSize, style = Stroke(width = (if (r.width >= 6.0) 2 else 1).dp.toPx()))
    }

    if (MapGesturePolicy.gridVisible(vp.zoom, density.toDouble())) {
        val lines = TileGrid.lines(vp)
        for (x in lines.xs) drawLine(colors.grid, Offset(x.toFloat(), 0f), Offset(x.toFloat(), heightPx), strokeWidth = 1.dp.toPx())
        for (y in lines.ys) drawLine(colors.grid, Offset(0f, y.toFloat()), Offset(widthPx, y.toFloat()), strokeWidth = 1.dp.toPx())
    }

    // The phone: a dot with a ring, distinct from the circle's centre (a plain dot, with the handle).
    phone?.let {
        val p = vp.project(it.latitude, it.longitude)
        val centre = Offset(p.x.toFloat(), p.y.toFloat())
        drawCircle(colors.handleRing, radius = 8.dp.toPx(), center = centre)
        drawCircle(colors.phone, radius = 5.dp.toPx(), center = centre)
        drawCircle(colors.phone, radius = 9.dp.toPx(), center = centre, style = Stroke(width = 1.5.dp.toPx()))
    }

    val circleCenter = draft.circleCenter
    if (draft.style == SelectionStyle.CIRCLE && circleCenter != null) {
        val c = vp.project(circleCenter.lat, circleCenter.lon)
        val centre = Offset(c.x.toFloat(), c.y.toFloat())
        val radiusPx = (draft.radiusKm * MapGesturePolicy.pxPerKm(circleCenter.lat, vp.zoom)).toFloat()
        drawCircle(colors.selected.copy(alpha = 0.10f), radius = radiusPx, center = centre)
        drawCircle(colors.selected, radius = radiusPx, center = centre, style = Stroke(width = 2.dp.toPx()))
        drawCircle(colors.selected, radius = 4.dp.toPx(), center = centre)

        val handle = Offset(centre.x + radiusPx, centre.y)
        drawCircle(colors.handleRing, radius = (if (dragging) 15 else 12).dp.toPx(), center = handle)
        drawCircle(colors.selected, radius = (if (dragging) 12 else 9).dp.toPx(), center = handle)

        val layout = textMeasurer.measure(radiusLabel, labelStyle, maxLines = 1, constraints = Constraints())
        val pad = 6.dp.toPx()
        val labelTopLeft = Offset(handle.x - layout.size.width / 2f, handle.y - 20.dp.toPx() - layout.size.height - pad)
        drawRoundRect(
            colors.labelBackground,
            Offset(labelTopLeft.x - pad, labelTopLeft.y - pad / 2),
            Size(layout.size.width + pad * 2, layout.size.height + pad),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx()),
        )
        drawText(layout, color = colors.labelText, topLeft = labelTopLeft)
    }
}

private fun com.dazix.caelis.domain.map.TileRect.intersects(widthPx: Float, heightPx: Float): Boolean =
    left < widthPx && left + width > 0.0 && top < heightPx && top + height > 0.0
