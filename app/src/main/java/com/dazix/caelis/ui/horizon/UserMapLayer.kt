package com.dazix.caelis.ui.horizon

import android.content.Context
import android.graphics.Color
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.dazix.caelis.data.map.MapGraphics
import com.dazix.caelis.data.map.OpenedUserMaps
import com.dazix.caelis.domain.map.MapViewport
import com.dazix.caelis.domain.map.MapsforgeSync
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.mapsforge.core.model.LatLong
import org.mapsforge.map.android.util.AndroidUtil
import org.mapsforge.map.android.view.MapView
import org.mapsforge.map.layer.cache.InMemoryTileCache
import org.mapsforge.map.layer.cache.TileCache
import org.mapsforge.map.layer.renderer.TileRendererLayer
import org.mapsforge.map.rendertheme.internal.MapsforgeThemes

/**
 * The user's map files drawn by mapsforge, as a view under the picker's selection layer.
 *
 * The picker's [MapViewport] is the one truth: every gesture changes it and this view only follows
 * (centre and scale, see [MapsforgeSync]). The view takes no touch of its own. Two gesture systems on
 * the same finger would each pan by their own rules and the selection drawn over the map would
 * drift off the roads it was chosen on.
 *
 * No network: only a [TileRendererLayer] over local files is created. The tile cache is memory only,
 * and the view's background is transparent so that the built-in map shows through where the files
 * have no data.
 */
@Composable
internal fun UserMapLayer(
    viewport: State<MapViewport?>,
    /** The readable files; a change reopens them. */
    fileKey: List<String>,
    openUserMaps: suspend () -> OpenedUserMaps,
    onFailed: () -> Unit,
) {
    val context = LocalContext.current
    val mapView = remember {
        MapGraphics.ensure(context)
        createMapView(context)
    }
    val holder = remember { SessionHolder() }

    // Closed in this order and no other: the layer and the cache go before the files they read from.
    DisposableEffect(mapView) {
        onDispose {
            holder.close()
            mapView.destroyAll()
        }
    }

    LaunchedEffect(mapView, fileKey) {
        // NonCancellable: the files are opened on another thread, and a cancellation arriving as that
        // returns would throw the result away unclosed, leaving the descriptors open for good.
        val opened = withContext(NonCancellable) { openUserMaps() }
        if (!currentCoroutineContext().isActive || opened.isEmpty) {
            val stillWanted = currentCoroutineContext().isActive
            opened.close()
            if (stillWanted) onFailed()
            return@LaunchedEffect
        }
        val installed = try {
            holder.install { UserMapSession(context, mapView, opened) }
        } catch (e: RuntimeException) {
            false
        }
        if (!installed) {
            opened.close()
            onFailed()
            return@LaunchedEffect
        }
        viewport.value?.let { applyViewport(mapView, it) }
    }

    LaunchedEffect(mapView) {
        snapshotFlow { viewport.value }.filterNotNull().collect { applyViewport(mapView, it) }
    }

    AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
}

private fun createMapView(context: Context): MapView {
    val view = MapView(context)
    view.setBuiltInZoomControls(false)
    view.mapScaleBar.isVisible = false
    view.setZoomLevelMin(0)
    view.setZoomLevelMax(MapsforgeSync.MAX_ZOOM_LEVEL.toByte())
    // Transparent all the way: the view's own background and the frame buffer's, so a tile with
    // nothing in it shows the built-in map beneath.
    view.setBackgroundColor(Color.TRANSPARENT)
    view.model.displayModel.setBackgroundColor(Color.TRANSPARENT)
    view.isClickable = false
    view.isFocusable = false
    // Never takes a touch, even if one reaches it: the picker pans and zooms it (see the class comment).
    view.setOnTouchListener { _, _ -> true }
    view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    // Out of sight until the first position has been applied.
    view.visibility = View.INVISIBLE
    return view
}

private fun applyViewport(mapView: MapView, vp: MapViewport) {
    val tilePx = mapView.model.displayModel.tileSize
    if (!MapsforgeSync.canShow(vp.zoom, tilePx)) {
        mapView.visibility = View.INVISIBLE
        return
    }
    val centre = vp.center
    val position = mapView.model.mapViewPosition
    position.setScaleFactor(MapsforgeSync.scaleFactor(vp.zoom, tilePx))
    position.setCenter(LatLong(centre.lat, centre.lon))
    mapView.visibility = View.VISIBLE
}

/** One layer over one set of opened files; [close] undoes exactly what the constructor did. */
private class UserMapSession(context: Context, private val mapView: MapView, private val opened: OpenedUserMaps) {
    private val tileCache: TileCache
    private val layer: TileRendererLayer
    private var closed = false

    init {
        val tilePx = mapView.model.displayModel.tileSize
        // Memory only: nothing of the user's maps is written to the disk by this app.
        tileCache = InMemoryTileCache(AndroidUtil.getMinimumCacheSize(context, tilePx, 1.2, 1f))
        layer = AndroidUtil.createTileRendererLayer(
            tileCache,
            mapView.model.mapViewPosition,
            opened.dataStore,
            MapsforgeThemes.DEFAULT,
            true, // hasAlpha: an empty tile stays transparent instead of being filled with the theme's background
            true,
            false,
        )
        mapView.layerManager.layers.add(layer)
        layer.requestRedraw()
    }

    fun close() {
        if (closed) return
        closed = true
        try {
            mapView.layerManager.layers.remove(layer, true)
            layer.onDestroy()
            tileCache.destroy()
        } catch (_: RuntimeException) {
            // Closing must reach the files below.
        }
        opened.close()
    }
}

/** The current session, replaced when the files change and closed with the view. */
private class SessionHolder {
    private var session: UserMapSession? = null
    private var closed = false

    /** False when the holder was closed already: the session is not built at all then. */
    fun install(create: () -> UserMapSession): Boolean {
        if (closed) return false
        val next = create()
        session?.close()
        session = next
        return true
    }

    fun close() {
        closed = true
        session?.close()
        session = null
    }
}
