package com.dazix.caelis.ui.horizon

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import com.dazix.caelis.domain.arframe.SystemGestureZone
import com.dazix.caelis.domain.map.MapGesturePolicy
import kotlinx.coroutines.coroutineScope

/**
 * What the picker's gestures do, as the screen implements it. Every decision (is this a tap, did
 * the second tap come in time, how far does a pinch zoom) is in [MapGesturePolicy]; this interface
 * is only where the finger meets the state.
 */
internal interface MapGestureHost {
    /** Pixels per dp, for the policy's dp thresholds. */
    val density: Float

    /** Whether a press at the point grabs the circle's radius handle (circle style, a centre set). */
    fun handleHit(x: Float, y: Float): Boolean

    fun onPan(dx: Float, dy: Float)
    fun onZoom(deltaZoom: Double, focalX: Float, focalY: Float)
    fun onTap(x: Float, y: Float)
    fun onHandleDrag(x: Float, y: Float)

    /** A long press: true when it started a brush stroke (tile style, tiles big enough to pick). */
    fun onPaintStart(x: Float, y: Float): Boolean
    fun onPaintMove(x: Float, y: Float)

    /** Every gesture that moved something is over (the view may be stored, the handle label hidden). */
    fun onGestureEnd()
}

private enum class Mode { UNDECIDED, PAN, PINCH, HANDLE, PAINT }

/**
 * One finger pans, two pinch; a tap and the long-press stroke belong to the selection style, and a
 * press on the radius handle drags it. There is no double tap on purpose: telling it from a tap meant
 * holding every tap back ~300 ms, and on the phone each tile then reacted noticeably late. Undoing the
 * first tap of a double tap instead made the tile flash, so zoom is a pinch only.
 */
internal fun Modifier.mapGestures(host: MapGestureHost): Modifier = pointerInput(host) {
    val slop = MapGesturePolicy.TAP_SLOP_DP * host.density

    coroutineScope {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // The back gesture starts at a side edge. When the system takes it over, the app sees the press
            // end without movement, exactly like a tap, and the back swipe toggled the tile under the finger.
            // A press from that zone never selects (no tap, stroke or handle); a pan or pinch still works.
            val fromSystemEdge = SystemGestureZone.contains(
                down.position.x, down.position.y, size.width.toFloat(), size.height.toFloat(),
                sideSlopPx = MapGesturePolicy.SYSTEM_EDGE_DP.toFloat() * host.density, bottomSlopPx = 0f,
            )

            // The press time on the wall clock: pointer uptime is a different clock, and only elapsed time matters here.
            val start = System.currentTimeMillis()
            var mode = if (!fromSystemEdge && host.handleHit(down.position.x, down.position.y)) Mode.HANDLE else Mode.UNDECIDED
            var last = down.position
            var previousSpan = 0.0
            var previousCentroid = Offset.Zero
            var moved = false

            while (true) {
                val waitMs = MapGesturePolicy.LONG_PRESS_MS - (System.currentTimeMillis() - start)
                val event: PointerEvent? =
                    if (mode == Mode.UNDECIDED && !moved && waitMs > 0 && currentEvent.changes.count { it.pressed } == 1) {
                        withTimeoutOrNull(waitMs) { awaitPointerEvent() }
                    } else {
                        awaitPointerEvent()
                    }
                if (event == null) {
                    // Held still for the long-press time: a brush stroke, if this style and zoom allow one.
                    if (!fromSystemEdge && host.onPaintStart(down.position.x, down.position.y)) mode = Mode.PAINT else moved = true
                    continue
                }

                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) {
                    val up = event.changes.firstOrNull()
                    if (mode == Mode.UNDECIDED && !moved && !fromSystemEdge && up != null) host.onTap(up.position.x, up.position.y)
                    break
                }

                if (pressed.size >= 2) {
                    val a = pressed[0].position
                    val b = pressed[1].position
                    val span = MapGesturePolicy.distance(a.x.toDouble(), a.y.toDouble(), b.x.toDouble(), b.y.toDouble())
                    val centroid = Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
                    if (mode == Mode.PINCH) {
                        host.onZoom(MapGesturePolicy.pinchZoomDelta(previousSpan, span), centroid.x, centroid.y)
                        host.onPan(centroid.x - previousCentroid.x, centroid.y - previousCentroid.y)
                    }
                    mode = Mode.PINCH
                    moved = true
                    previousSpan = span
                    previousCentroid = centroid
                    event.changes.forEach(PointerInputChange::consume)
                    continue
                }

                val change = pressed[0]
                if (mode == Mode.PINCH) {
                    // One finger lifted: carry on as a pan from where the other one stands.
                    mode = Mode.PAN
                    last = change.position
                    continue
                }
                if (!change.positionChanged()) continue
                val pos = change.position
                when (mode) {
                    Mode.HANDLE -> {
                        moved = true
                        host.onHandleDrag(pos.x, pos.y)
                        change.consume()
                    }
                    Mode.PAINT -> {
                        host.onPaintMove(pos.x, pos.y)
                        change.consume()
                    }
                    Mode.UNDECIDED -> {
                        val travelled = MapGesturePolicy.distance(
                            down.position.x.toDouble(), down.position.y.toDouble(), pos.x.toDouble(), pos.y.toDouble(),
                        )
                        if (!MapGesturePolicy.isTap(travelled, slop)) {
                            mode = Mode.PAN
                            moved = true
                            host.onPan(pos.x - last.x, pos.y - last.y)
                            last = pos
                            change.consume()
                        }
                    }
                    Mode.PAN -> {
                        host.onPan(pos.x - last.x, pos.y - last.y)
                        last = pos
                        change.consume()
                    }
                    Mode.PINCH -> Unit
                }
            }
            if (mode != Mode.UNDECIDED) host.onGestureEnd()
        }
    }
}
