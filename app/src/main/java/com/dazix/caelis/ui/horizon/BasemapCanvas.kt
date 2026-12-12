package com.dazix.caelis.ui.horizon

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import com.dazix.caelis.domain.map.BasemapLayerPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.dazix.caelis.domain.map.Basemap
import com.dazix.caelis.domain.map.BasemapBounds
import com.dazix.caelis.domain.map.BasemapBuildPolicy
import com.dazix.caelis.domain.map.BasemapLayerKind
import com.dazix.caelis.domain.map.BasemapPath
import com.dazix.caelis.domain.map.BuiltFrame
import com.dazix.caelis.domain.map.MapGesturePolicy
import com.dazix.caelis.domain.map.MapViewport
import com.dazix.caelis.domain.map.PlaceLabelBox
import com.dazix.caelis.domain.map.PlaceLabelDeclutter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext
import kotlin.math.pow

/** A city of the built map: its place in the built frame's pixels and what to print. */
internal class BuiltPlace(val xPx: Float, val yPx: Float, val rank: Int, val name: String)

/**
 * The paths of the map for one [BuiltFrame]. Coordinates are in pixels of that frame, **relative to
 * its centre**: a world point at zoom 11 is far beyond what a Float holds to the pixel, a point
 * relative to the centre is not. Drawing is then one translate and one scale of the canvas, so a pan
 * or a pinch never touches the paths; see [BasemapBuildPolicy] for when they are made again.
 */
internal class BuiltBasemap(
    val frame: BuiltFrame,
    val land: Path,
    val lakes: Path,
    val rivers: Path,
    val boundaries: Path,
    val places: List<BuiltPlace>,
) {
    val worldPx: Double = MapViewport.TILE_PX * 2.0.pow(frame.zoom)
}

/** The colours of the map, all taken from the theme by the caller. */
internal class BasemapColors(
    val water: Color,
    val land: Color,
    val border: Color,
    val place: Color,
    val placeText: Color,
)

/**
 * Keeps the built paths current with [viewport]: builds off the main thread when the policy says the
 * view has left what was built, and keeps drawing the old paths until the new ones are ready, so a
 * pan never shows an empty map. A build in progress is finished, not cancelled by a newer view.
 */
@Composable
internal fun rememberBuiltBasemap(basemap: Basemap?, viewport: State<MapViewport?>, languageTag: String): State<BuiltBasemap?> {
    val built = remember(basemap, languageTag) { mutableStateOf<BuiltBasemap?>(null) }
    LaunchedEffect(basemap, languageTag) {
        if (basemap == null) return@LaunchedEffect
        // collect, not collectLatest: a build must run to the end. During one continuous pan the viewport
        // changes every frame and a build takes longer than a frame, so cancelling it for each new view
        // meant none ever finished and a band of bare water grew at the edge. snapshotFlow re-reads the
        // viewport once the build is done, so the next frame built is for where the view is by then.
        snapshotFlow { viewport.value }.filterNotNull().collect { view ->
            val lod = MapGesturePolicy.lodFor(view.zoom)
            if (BasemapBuildPolicy.needsRebuild(built.value?.frame, view, lod)) {
                val frame = BasemapBuildPolicy.frameFor(view, lod)
                built.value = withContext(Dispatchers.Default) { buildBasemap(basemap, frame, languageTag) }
            }
        }
    }
    return built
}

/**
 * The built-in map, drawn into an offscreen layer for a reference view and only moved by the layer's
 * scale and translation while the view pans or pinches ([BasemapLayerPolicy]). Filling the land path
 * every frame cost 27 ms a pan frame and 46 ms a tap on a Pixel 7 Pro. The layer is larger than the
 * screen by [BasemapLayerPolicy.MARGIN] on every side so a pan shows drawn map, and is drawn again
 * when the view leaves that margin, zooms too far, or comes to rest.
 */
@Composable
internal fun BasemapLayer(
    built: State<BuiltBasemap?>,
    viewport: State<MapViewport?>,
    colors: BasemapColors,
    textMeasurer: TextMeasurer,
    placeStyle: TextStyle,
    modifier: Modifier = Modifier,
) {
    var reference by remember { mutableStateOf<MapViewport?>(null) }
    LaunchedEffect(viewport) {
        snapshotFlow { viewport.value }.filterNotNull().collectLatest { view ->
            if (BasemapLayerPolicy.needsRedraw(reference, view)) {
                reference = view
            } else if (!BasemapLayerPolicy.matches(reference, view)) {
                // Cancelled by the next frame of a gesture: only a view at rest is drawn sharp again.
                delay(BasemapLayerPolicy.SETTLE_MS)
                reference = view
            }
        }
    }
    Canvas(
        modifier
            .clipToBounds()
            .layout { measurable, constraints ->
                val w = constraints.maxWidth
                val h = constraints.maxHeight
                val lw = BasemapLayerPolicy.layerWidth(w.toDouble()).roundToInt()
                val lh = BasemapLayerPolicy.layerWidth(h.toDouble()).roundToInt()
                val placeable = measurable.measure(Constraints.fixed(lw, lh))
                layout(w, h) { placeable.place((w - lw) / 2, (h - lh) / 2) }
            }
            .graphicsLayer {
                val ref = reference
                val view = viewport.value
                if (ref != null && view != null) {
                    val t = BasemapLayerPolicy.transform(ref, view)
                    scaleX = t.scale.toFloat()
                    scaleY = t.scale.toFloat()
                    translationX = t.translationX.toFloat()
                    translationY = t.translationY.toFloat()
                }
                compositingStrategy = CompositingStrategy.Offscreen
            },
    ) {
        val ref = reference ?: return@Canvas
        drawBasemap(built.value, ref.withSize(size.width.toDouble(), size.height.toDouble()), colors, textMeasurer, placeStyle)
    }
}

private const val SIMPLIFY_PX = 0.6

internal suspend fun buildBasemap(basemap: Basemap, frame: BuiltFrame, languageTag: String): BuiltBasemap? {
    val level = basemap.levelFor(frame.lod) ?: return null
    val region = BasemapBuildPolicy.regionFor(frame)
    val worldPx = MapViewport.TILE_PX * 2.0.pow(frame.zoom)
    // Points closer together than this (in world units) are one pixel's worth of detail: dropped.
    val tolerance = SIMPLIFY_PX / worldPx
    val context = currentCoroutineContext()

    fun layerPath(kind: BasemapLayerKind, closed: Boolean): Path {
        val path = Path()
        path.fillType = PathFillType.EvenOdd
        var counter = 0
        for (feature in level.layer(kind).features) {
            if ((++counter and 63) == 0) context.ensureActive()
            for (shift in -1..1) {
                if (!feature.bounds.shifted(shift).intersects(region)) continue
                for (ring in feature.paths) addPath(path, ring, shift, frame, worldPx, tolerance, closed)
            }
        }
        return path
    }

    val land = Path().apply {
        fillType = PathFillType.EvenOdd
        addPath(layerPath(BasemapLayerKind.LAND, true))
        addPath(layerPath(BasemapLayerKind.MINOR_ISLANDS, true))
    }
    context.ensureActive()
    val lakes = layerPath(BasemapLayerKind.LAKES, true)
    val rivers = layerPath(BasemapLayerKind.RIVERS, false)
    val boundaries = layerPath(BasemapLayerKind.BOUNDARIES, false)
    context.ensureActive()

    val places = ArrayList<BuiltPlace>()
    for (place in level.layer(BasemapLayerKind.PLACES).places) {
        for (shift in -1..1) {
            val x = place.x + shift
            if (x < region.minX || x > region.maxX || place.y < region.minY || place.y > region.maxY) continue
            places += BuiltPlace(
                ((x - frame.centerX) * worldPx).toFloat(),
                ((place.y - frame.centerY) * worldPx).toFloat(),
                place.rank,
                place.displayName(languageTag),
            )
        }
    }
    return BuiltBasemap(frame, land, lakes, rivers, boundaries, places)
}

private fun BasemapBounds.shifted(shift: Int): BasemapBounds =
    if (shift == 0) this else BasemapBounds(minX + shift, minY, maxX + shift, maxY)

private fun addPath(
    into: Path,
    ring: BasemapPath,
    shift: Int,
    frame: BuiltFrame,
    worldPx: Double,
    tolerance: Double,
    closed: Boolean,
) {
    if (ring.size < 2) return
    val firstX = ring.x(0)
    val firstY = ring.y(0)
    var lastX = firstX
    var lastY = firstY
    into.moveTo(
        ((firstX + shift - frame.centerX) * worldPx).toFloat(),
        ((firstY - frame.centerY) * worldPx).toFloat(),
    )
    for (i in 1 until ring.size) {
        val x = ring.x(i)
        val y = ring.y(i)
        if (kotlin.math.abs(x - lastX) < tolerance && kotlin.math.abs(y - lastY) < tolerance && i != ring.size - 1) continue
        into.lineTo(
            ((x + shift - frame.centerX) * worldPx).toFloat(),
            ((y - frame.centerY) * worldPx).toFloat(),
        )
        lastX = x
        lastY = y
    }
    if (closed) into.close()
    // A ring that collapsed to a line at this zoom is left in: an even-odd fill of a zero-area ring paints nothing.
}

/**
 * Draws the built map under the current view: one translate and scale of the canvas. Stroke widths
 * are divided by the scale so a line is the same width in pixels at every zoom.
 */
internal fun DrawScope.drawBasemap(
    built: BuiltBasemap?,
    viewport: MapViewport,
    colors: BasemapColors,
    textMeasurer: TextMeasurer,
    placeStyle: TextStyle,
) {
    drawRect(colors.water, size = size)
    if (built == null) return

    val scale = viewport.worldSizePx / built.worldPx
    val originX = viewport.widthPx / 2.0 +
        MapViewport.wrapDelta(built.frame.centerX - viewport.centerX) * viewport.worldSizePx
    val originY = viewport.heightPx / 2.0 + (built.frame.centerY - viewport.centerY) * viewport.worldSizePx
    val hairline = (1.dp.toPx() / scale).toFloat()

    withTransform({
        translate(originX.toFloat(), originY.toFloat())
        scale(scale.toFloat(), scale.toFloat(), pivot = Offset.Zero)
    }) {
        drawPath(built.land, colors.land)
        drawPath(built.lakes, colors.water)
        drawPath(built.rivers, colors.water, style = Stroke(width = hairline * 1.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(built.boundaries, colors.border, style = Stroke(width = hairline, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    drawPlaces(built, viewport, scale, originX, originY, colors, textMeasurer, placeStyle)
}

private fun DrawScope.drawPlaces(
    built: BuiltBasemap,
    viewport: MapViewport,
    scale: Double,
    originX: Double,
    originY: Double,
    colors: BasemapColors,
    textMeasurer: TextMeasurer,
    style: TextStyle,
) {
    val maxRank = MapGesturePolicy.maxPlaceRank(viewport.zoom)
    val width = viewport.widthPx
    val height = viewport.heightPx
    val dot = 2.5.dp.toPx()
    val gap = 4.dp.toPx()

    class Candidate(val x: Float, val y: Float, val name: String)

    val candidates = ArrayList<Candidate>()
    for (place in built.places) {
        if (place.rank > maxRank) continue
        val x = (originX + place.xPx * scale).toFloat()
        val y = (originY + place.yPx * scale).toFloat()
        if (x < -40f || y < -20f || x > width + 40f || y > height + 20f) continue
        candidates += Candidate(x, y, place.name)
        if (candidates.size >= CANDIDATE_LIMIT) break
    }
    if (candidates.isEmpty()) return

    val layouts = candidates.map { textMeasurer.measure(it.name, style, maxLines = 1, constraints = Constraints()) }
    val boxes = candidates.mapIndexed { i, c ->
        val layout = layouts[i]
        PlaceLabelBox(
            (c.x - dot).toDouble(),
            (c.y - layout.size.height / 2.0),
            (c.x + dot + gap + layout.size.width).toDouble(),
            (c.y + layout.size.height / 2.0),
        )
    }
    for (index in PlaceLabelDeclutter.select(boxes)) {
        val c = candidates[index]
        drawCircle(colors.place, radius = dot, center = Offset(c.x, c.y))
        drawText(
            layouts[index],
            color = colors.placeText,
            topLeft = Offset(c.x + dot + gap, c.y - layouts[index].size.height / 2f),
        )
    }
}

private const val CANDIDATE_LIMIT = 250
