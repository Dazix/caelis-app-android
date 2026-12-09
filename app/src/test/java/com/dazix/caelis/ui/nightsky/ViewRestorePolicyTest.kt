package com.dazix.caelis.ui.nightsky

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewRestorePolicyTest {

    @Test
    fun `entering the screen returns to the phone's direction`() {
        assertEquals(
            ViewRestorePolicy.Start(dropPan = true, enableSensors = false, startTracker = true),
            ViewRestorePolicy.onStart(keepView = false, sensorTrackingEnabled = true),
        )
    }

    @Test
    fun `entering the screen ends manual mode, and switching it off starts the tracker`() {
        assertEquals(
            ViewRestorePolicy.Start(dropPan = true, enableSensors = true, startTracker = false),
            ViewRestorePolicy.onStart(keepView = false, sensorTrackingEnabled = false),
        )
    }

    @Test
    fun `a configuration change keeps a pan and runs the sensors under it`() {
        // A language switch for store screenshots threw the panned sky back to the phone's direction.
        assertEquals(
            ViewRestorePolicy.Start(dropPan = false, enableSensors = false, startTracker = true),
            ViewRestorePolicy.onStart(keepView = true, sensorTrackingEnabled = true),
        )
    }

    @Test
    fun `a configuration change keeps manual mode`() {
        assertEquals(
            ViewRestorePolicy.Start(dropPan = false, enableSensors = false, startTracker = false),
            ViewRestorePolicy.onStart(keepView = true, sensorTrackingEnabled = false),
        )
    }
}
