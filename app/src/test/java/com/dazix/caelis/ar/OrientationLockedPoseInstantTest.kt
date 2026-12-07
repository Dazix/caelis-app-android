package com.dazix.caelis.ar

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * After an alignment the gyro holds the heading: the lock adds `lockedψ − ψ` to the rotation vector.
 * The overlay is drawn with the pose of the camera image, tens of milliseconds old; corrected with
 * the newest ψ instead of ψ from the image's instant, a step of the magnetometer fusion arriving in
 * between showed for those frames as a sideways twitch of the whole skyline (field test above a
 * sea of fog, 2026-12-07).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrientationLockedPoseInstantTest {

    private val ms = 1_000_000L
    private val rotationVector: Sensor = ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR)
    private val gameVector: Sensor = ShadowSensor.newInstance(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private fun yawQuat(deg: Double): FloatArray {
        val half = Math.toRadians(deg) / 2.0
        return floatArrayOf(0f, 0f, sin(half).toFloat(), cos(half).toFloat())
    }

    private fun OrientationTracker.pair(tNs: Long, gameYawDeg: Double, psiDeg: Double) {
        // Both streams carry the same timestamp on the Pixel; the game one arrives first here.
        onSensorChanged(
            SensorEventBuilder.newBuilder().setSensor(gameVector)
                .setValues(yawQuat(gameYawDeg)).setTimestamp(tNs).build(),
        )
        onSensorChanged(
            SensorEventBuilder.newBuilder().setSensor(rotationVector)
                .setValues(yawQuat(gameYawDeg + psiDeg)).setTimestamp(tNs).build(),
        )
    }

    /** Heading of the matrix's device Y axis in the world, degrees; enough to compare two poses. */
    private fun yawOf(m: FloatArray): Double = Math.toDegrees(atan2(m[1].toDouble(), m[5].toDouble()))

    private fun lockedTracker(): Pair<OrientationTracker, Long> {
        val sm = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.SENSOR_SERVICE) as SensorManager
        shadowOf(sm).addSensor(rotationVector)
        shadowOf(sm).addSensor(gameVector)
        val tracker = OrientationTracker(ApplicationProvider.getApplicationContext())
        // 2.5 s of pairs, phone turning slowly, ψ steady at 14°: the game vector settles.
        var t = 1_000 * ms
        for (i in 0 until 250) {
            tracker.pair(t, gameYawDeg = 30.0 + 0.02 * i, psiDeg = 14.0)
            t += 10 * ms
        }
        tracker.lockHeading()
        tracker.pair(t, gameYawDeg = 35.0, psiDeg = 14.0)
        assertTrue("the lock holds", tracker.isHeadingHeld)
        return tracker to t
    }

    @Test
    fun `a psi step after the image instant does not move the pose drawn for that image`() {
        val (tracker, t0) = lockedTracker()
        var t = t0
        for (i in 1..8) {
            t += 10 * ms
            tracker.pair(t, gameYawDeg = 35.0 + 0.02 * i, psiDeg = 14.0)
        }
        val imageInstant = t - 35 * ms
        val before = FloatArray(16)
        assertTrue(tracker.getSynchronizedMatrix(imageInstant, before))

        // The fusion steps the rotation vector's heading by 0.5° (ψ 14.0 -> 14.5), game vector unmoved.
        for (i in 1..5) {
            t += 10 * ms
            tracker.pair(t, gameYawDeg = 35.16 + 0.02 * i, psiDeg = 14.5)
        }
        val after = FloatArray(16)
        assertTrue(tracker.getSynchronizedMatrix(imageInstant, after))

        assertEquals(yawOf(before), yawOf(after), 0.02)
    }

    @Test
    fun `a pose after the step is held on the gyro too`() {
        val (tracker, t0) = lockedTracker()
        var t = t0
        val reference = FloatArray(16)
        t += 10 * ms
        tracker.pair(t, gameYawDeg = 35.0, psiDeg = 14.0)
        assertTrue(tracker.getSynchronizedMatrix(t, reference))
        t += 10 * ms
        tracker.pair(t, gameYawDeg = 35.0, psiDeg = 14.5)
        val stepped = FloatArray(16)
        assertTrue(tracker.getSynchronizedMatrix(t, stepped))
        // Same game heading, ψ moved: the drawn heading must not.
        assertEquals(yawOf(reference), yawOf(stepped), 0.02)
    }
}
