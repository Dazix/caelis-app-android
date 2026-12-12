package com.dazix.caelis.domain.map

import kotlin.math.abs
import kotlin.math.pow

/** How a layer drawn for one view is moved to show another: scale about the layer centre, then translate. */
data class LayerTransform(val scale: Double, val translationX: Double, val translationY: Double)

/**
 * The built-in map is drawn once into an offscreen layer for a *reference* view and then only moved.
 * Filling the land path is the expensive part of a frame: on a Pixel 7 Pro a tap that redrew it took
 * 46 ms and a pan frame 27 ms, so tiles reacted late and a pan stuttered. Moving a drawn layer costs
 * nothing on the CPU; the map is drawn again only when the view has left the margin around the layer,
 * zoomed too far for the stretched picture to stay sharp, or come to rest.
 */
object BasemapLayerPolicy {
    /** Extra layer on each side, as a fraction of the screen, so a pan reveals drawn map, not an edge. */
    const val MARGIN = 0.25

    /** Zoom steps the stretched picture may differ from the drawn one before it is drawn again. */
    const val MAX_ZOOM_DRIFT = 0.5

    /** A view standing still this long is drawn again at its own zoom, so a pinch ends sharp. */
    const val SETTLE_MS = 150L

    /** The layer's size for a screen: the screen plus the margin on every side. */
    fun layerWidth(screenPx: Double): Double = screenPx * (1 + 2 * MARGIN)

    /** Whether [view] can no longer be shown by moving the layer drawn for [reference]. */
    fun needsRedraw(reference: MapViewport?, view: MapViewport): Boolean {
        if (reference == null) return true
        if (reference.widthPx != view.widthPx || reference.heightPx != view.heightPx) return true
        if (abs(view.zoom - reference.zoom) > MAX_ZOOM_DRIFT) return true
        val t = transform(reference, view)
        // The drawn margin, in screen pixels at the current scale, must still cover the screen's edge.
        val spareX = (layerWidth(reference.widthPx) * t.scale - view.widthPx) / 2
        val spareY = (layerWidth(reference.heightPx) * t.scale - view.heightPx) / 2
        return abs(t.translationX) > spareX || abs(t.translationY) > spareY
    }

    /** Whether the layer shows [view] exactly as drawn (nothing to settle). */
    fun matches(reference: MapViewport?, view: MapViewport): Boolean =
        reference != null && reference.zoom == view.zoom &&
            reference.centerX == view.centerX && reference.centerY == view.centerY &&
            reference.widthPx == view.widthPx && reference.heightPx == view.heightPx

    /**
     * The layer, centred on the screen and drawn for [reference], shows [view] after scaling by
     * `scale` about its centre and moving by the translation. A world point drawn at
     * `centre + (p - ref.c) * W_ref` must land at `centre + (p - view.c) * W_view`.
     */
    fun transform(reference: MapViewport, view: MapViewport): LayerTransform {
        val scale = 2.0.pow(view.zoom - reference.zoom)
        val world = view.worldSizePx
        return LayerTransform(
            scale = scale,
            translationX = MapViewport.wrapDelta(reference.centerX - view.centerX) * world,
            translationY = (reference.centerY - view.centerY) * world,
        )
    }
}
