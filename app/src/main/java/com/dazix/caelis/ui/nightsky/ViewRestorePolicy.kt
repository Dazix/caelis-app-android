package com.dazix.caelis.ui.nightsky

/**
 * What Night Sky does with the user's view when its screen starts again.
 *
 * Entering the screen starts from the phone's own direction: a pan is dropped (the calibration is
 * kept) and manual mode is ended. A configuration change (the app's language, dark theme, rotation,
 * window size) rebuilds the screen under the same view model, and once dropped the pan there too:
 * switching the app language for store screenshots threw the sky back to the phone's direction
 * every time, and so did turning the phone.
 */
object ViewRestorePolicy {

    /**
     * @property dropPan return to the phone's direction (clear the pan, resume tracking)
     * @property enableSensors switch manual mode off
     * @property startTracker start the orientation tracker (the sensors are wanted)
     */
    data class Start(val dropPan: Boolean, val enableSensors: Boolean, val startTracker: Boolean)

    /** [keepView]: the last stop was for a configuration change. */
    fun onStart(keepView: Boolean, sensorTrackingEnabled: Boolean): Start = when {
        keepView -> Start(dropPan = false, enableSensors = false, startTracker = sensorTrackingEnabled)
        sensorTrackingEnabled -> Start(dropPan = true, enableSensors = false, startTracker = true)
        // setSensorTrackingEnabled(true) starts the tracker itself.
        else -> Start(dropPan = true, enableSensors = true, startTracker = false)
    }
}
