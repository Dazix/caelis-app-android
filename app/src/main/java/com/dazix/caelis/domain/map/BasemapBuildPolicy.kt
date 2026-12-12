package com.dazix.caelis.domain.map

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * What the map was last built for. The paths of the basemap are made for a stretch of the world
 * around the view, not for the screen alone, so a pan only moves them and the costly build runs
 * when the view leaves that stretch, the zoom has changed enough to need other detail, or the level
 * of detail switches.
 */
data class BuiltFrame(
    val lod: BasemapLod,
    val zoom: Double,
    val centerX: Double,
    val centerY: Double,
    /** Half the viewport's size in world units at the time: the unit the margins are counted in. */
    val halfWidth: Double,
    val halfHeight: Double,
)

object BasemapBuildPolicy {

    /** Margin around the viewport that is built, in viewport sizes: the built area is three screens wide and tall. */
    const val BUILD_MARGIN = 1.0

    /** How far the view may drift from where it was built before a rebuild, in viewport sizes. */
    const val SAFE_DRIFT = 0.5

    /** Zoom change that asks for new detail; smaller ones are only a scale of the built paths. */
    const val ZOOM_TOLERANCE = 0.6

    fun frameFor(viewport: MapViewport, lod: BasemapLod): BuiltFrame = BuiltFrame(
        lod = lod,
        zoom = viewport.zoom,
        centerX = viewport.centerX,
        centerY = viewport.centerY,
        halfWidth = viewport.widthPx / 2.0 / viewport.worldSizePx,
        halfHeight = viewport.heightPx / 2.0 / viewport.worldSizePx,
    )

    /**
     * The world rectangle to build, around the frame's centre. x is **not** wrapped (it may run below
     * 0 or above 1): the builder places each feature at the copy of the world that falls inside it.
     */
    fun regionFor(frame: BuiltFrame): BasemapBounds {
        val w = frame.halfWidth * (1.0 + 2.0 * BUILD_MARGIN)
        val h = frame.halfHeight * (1.0 + 2.0 * BUILD_MARGIN)
        return BasemapBounds(
            minX = frame.centerX - w,
            minY = max(0.0, frame.centerY - h),
            maxX = frame.centerX + w,
            maxY = min(1.0, frame.centerY + h),
        )
    }

    fun needsRebuild(built: BuiltFrame?, viewport: MapViewport, lod: BasemapLod): Boolean {
        if (built == null || built.lod != lod) return true
        if (abs(viewport.zoom - built.zoom) > ZOOM_TOLERANCE) return true

        val halfW = viewport.widthPx / 2.0 / viewport.worldSizePx
        val halfH = viewport.heightPx / 2.0 / viewport.worldSizePx
        val dx = MapViewport.wrapDelta(viewport.centerX - built.centerX)

        val builtW = built.halfWidth * (1.0 + 2.0 * BUILD_MARGIN)
        val builtH = built.halfHeight * (1.0 + 2.0 * BUILD_MARGIN)
        // The view's edges must stay inside the built area less the drift margin; y is cut at the world's edge.
        val safeW = builtW - built.halfWidth * 2.0 * SAFE_DRIFT
        if (abs(dx) + halfW > safeW) return true
        val top = max(0.0, viewport.centerY - halfH)
        val bottom = min(1.0, viewport.centerY + halfH)
        val safeTop = max(0.0, built.centerY - builtH + built.halfHeight * 2.0 * SAFE_DRIFT)
        val safeBottom = min(1.0, built.centerY + builtH - built.halfHeight * 2.0 * SAFE_DRIFT)
        // At the world's edge the built area is already as tall as the world, so there is nothing more to build.
        val edgeTop = built.centerY - builtH <= 0.0
        val edgeBottom = built.centerY + builtH >= 1.0
        if (!edgeTop && top < safeTop) return true
        if (!edgeBottom && bottom > safeBottom) return true
        return false
    }
}
