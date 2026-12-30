package com.dazix.caelis.domain.horizon

import com.dazix.caelis.domain.horizon.HeadingRefinePolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadingRefinePolicyTest {

    private fun HeadingRefinePolicy.ask(nowMs: Long, swings: Int = 0, ready: Boolean = true, still: Boolean = true, held: Boolean = true) =
        decide(nowMs, ready = ready, still = still, swingCount = swings, headingHeld = held)

    /** An accepted fit, then a swing (count 1) at 10 s. */
    private fun afterFitAndSwing(): HeadingRefinePolicy = HeadingRefinePolicy().apply {
        onFitAccepted(nowMs = 0L, swingCount = 0)
        assertEquals(Decision.WAIT, ask(10_000L, swings = 1))
    }

    /**
     * A refine attempt at [t] answering [first], the confirming one [HeadingRefinePolicy.CONFIRM_MS]
     * later answering [second]; returns the second answer. The first never moves anything.
     */
    private fun HeadingRefinePolicy.twoFits(t: Long, swings: Int, first: Double, second: Double, cal: Double): Double? {
        onAttemptStarted()
        assertNull(onRefine(t, fitAzimuthDegrees = first, calibrationDegrees = cal))
        assertEquals(Decision.WAIT, ask(t + HeadingRefinePolicy.CONFIRM_MS - 1, swings = swings))
        assertEquals(Decision.REFINE, ask(t + HeadingRefinePolicy.CONFIRM_MS, swings = swings))
        onAttemptStarted()
        return onRefine(t + HeadingRefinePolicy.CONFIRM_MS, fitAzimuthDegrees = second, calibrationDegrees = cal)
    }

    @Test
    fun `nothing is refined before an alignment`() {
        val policy = HeadingRefinePolicy()
        assertEquals(Decision.WAIT, policy.ask(0L))
        assertEquals(Decision.WAIT, policy.ask(60_000L, swings = 3))
    }

    @Test
    fun `a swing after an accepted fit is refined once the phone has settled`() {
        val policy = afterFitAndSwing()
        assertEquals(Decision.WAIT, policy.ask(10_000L + HeadingRefinePolicy.SETTLE_MS - 1, swings = 1))
        assertEquals(Decision.REFINE, policy.ask(10_000L + HeadingRefinePolicy.SETTLE_MS, swings = 1))
    }

    @Test
    fun `only a still, ready phone with a held heading is refined`() {
        val policy = afterFitAndSwing()
        val t = 20_000L
        assertEquals(Decision.WAIT, policy.ask(t, swings = 1, still = false))
        assertEquals(Decision.WAIT, policy.ask(t, swings = 1, ready = false))
        assertEquals(Decision.WAIT, policy.ask(t, swings = 1, held = false))
        assertEquals(Decision.REFINE, policy.ask(t, swings = 1))
    }

    @Test
    fun `the step is what moved since the fit`() {
        val policy = afterFitAndSwing()
        policy.ask(12_000L, swings = 1)
        // The calibration is 4°, the fits now want 5.1° and 5.3°: the game vector jumped 1.2°.
        val step = policy.twoFits(12_500L, swings = 1, first = 5.1, second = 5.3, cal = 4.0)
        assertEquals(1.2, step!!, 1e-9)
        // Checked: no further attempt until the next swing or the period.
        val checked = 12_500L + HeadingRefinePolicy.CONFIRM_MS
        assertEquals(Decision.WAIT, policy.ask(checked + 500L, swings = 1))
        assertEquals(Decision.REFINE, policy.ask(checked + HeadingRefinePolicy.PERIOD_MS, swings = 1))
    }

    @Test
    fun `a step within the fit's noise moves nothing`() {
        val policy = afterFitAndSwing()
        policy.ask(12_000L, swings = 1)
        policy.onAttemptStarted()
        assertEquals(0.0, policy.onRefine(12_500L, fitAzimuthDegrees = 4.1, calibrationDegrees = 4.0)!!, 0.0)
    }

    @Test
    fun `a step beyond a swing's jump is refused and retried`() {
        val policy = afterFitAndSwing()
        policy.ask(12_000L, swings = 1)
        policy.onAttemptStarted()
        assertNull(policy.onRefine(12_500L, fitAzimuthDegrees = 8.0, calibrationDegrees = 4.0))
        assertEquals(Decision.WAIT, policy.ask(12_500L + HeadingRefinePolicy.RETRY_MS - 1, swings = 1))
        assertEquals(Decision.REFINE, policy.ask(12_500L + HeadingRefinePolicy.RETRY_MS, swings = 1))
    }

    @Test
    fun `a refused periodic check waits for the next period`() {
        val policy = HeadingRefinePolicy()
        policy.onFitAccepted(nowMs = 0L, swingCount = 0)
        val t = HeadingRefinePolicy.PERIOD_MS
        assertEquals(Decision.REFINE, policy.ask(t))
        policy.onAttemptStarted()
        assertNull(policy.onRefine(t, fitAzimuthDegrees = null, calibrationDegrees = 0.0))
        assertEquals(Decision.WAIT, policy.ask(t + HeadingRefinePolicy.RETRY_MS))
        assertEquals(Decision.REFINE, policy.ask(2 * t))
    }

    @Test
    fun `a frame from before a later swing is dropped`() {
        val policy = afterFitAndSwing()
        policy.ask(12_000L, swings = 1)
        policy.onAttemptStarted()
        policy.ask(12_100L, swings = 2)
        assertNull(policy.onRefine(12_300L, fitAzimuthDegrees = 5.0, calibrationDegrees = 4.0))
        assertEquals(Decision.REFINE, policy.ask(12_100L + HeadingRefinePolicy.SETTLE_MS, swings = 2))
    }

    @Test
    fun `a hand alignment is kept, the step is relative to its measured baseline`() {
        val policy = HeadingRefinePolicy()
        policy.onManualAlignment(swingCount = 0)
        assertEquals(Decision.MEASURE_BASELINE, policy.ask(1_000L))
        policy.onAttemptStarted()
        // The hand put the calibration at 3°, the fit would have said 3.4°.
        policy.onBaseline(1_200L, fitAzimuthDegrees = 3.4, calibrationDegrees = 3.0)
        assertTrue(policy.hasBaseline)
        assertEquals(0.4, policy.baselineDegrees, 1e-9)

        assertEquals(Decision.WAIT, policy.ask(5_000L, swings = 1))
        assertEquals(Decision.REFINE, policy.ask(7_000L, swings = 1))
        // After the swing the fits say 2.4°: the heading moved -1° and the hand's 3° becomes 2°.
        assertEquals(-1.0, policy.twoFits(7_200L, swings = 1, first = 2.4, second = 2.4, cal = 3.0)!!, 1e-9)
    }

    @Test
    fun `a swing before the baseline leaves nothing to refine until the next alignment`() {
        val policy = HeadingRefinePolicy()
        policy.onManualAlignment(swingCount = 0)
        assertEquals(Decision.WAIT, policy.ask(500L, swings = 1, still = false))
        assertEquals(Decision.WAIT, policy.ask(10_000L, swings = 1))
        assertEquals(Decision.WAIT, policy.ask(60_000L, swings = 1))
        assertFalse(policy.hasBaseline)

        policy.onManualAlignment(swingCount = 1)
        assertEquals(Decision.MEASURE_BASELINE, policy.ask(61_000L, swings = 1))
    }

    @Test
    fun `a baseline measured across a swing is not taken`() {
        val policy = HeadingRefinePolicy()
        policy.onManualAlignment(swingCount = 0)
        assertEquals(Decision.MEASURE_BASELINE, policy.ask(1_000L))
        policy.onAttemptStarted()
        policy.ask(1_100L, swings = 1)
        policy.onBaseline(1_300L, fitAzimuthDegrees = 3.4, calibrationDegrees = 3.0)
        assertFalse(policy.hasBaseline)
    }

    @Test
    fun `a refused baseline is retried`() {
        val policy = HeadingRefinePolicy()
        policy.onManualAlignment(swingCount = 0)
        policy.ask(1_000L)
        policy.onAttemptStarted()
        policy.onBaseline(1_000L, fitAzimuthDegrees = null, calibrationDegrees = 3.0)
        assertEquals(Decision.WAIT, policy.ask(1_000L + HeadingRefinePolicy.RETRY_MS - 1))
        assertEquals(Decision.MEASURE_BASELINE, policy.ask(1_000L + HeadingRefinePolicy.RETRY_MS))
    }

    @Test
    fun `nothing is asked while an attempt is in flight, and an abandoned one is retried`() {
        val policy = afterFitAndSwing()
        policy.ask(12_000L, swings = 1)
        policy.onAttemptStarted()
        assertEquals(Decision.WAIT, policy.ask(13_000L, swings = 1))
        policy.onAttemptAbandoned(13_000L)
        assertEquals(Decision.REFINE, policy.ask(13_000L + HeadingRefinePolicy.RETRY_MS, swings = 1))
    }

    @Test
    fun `a hand alignment drops the answer of an attempt in flight`() {
        val policy = afterFitAndSwing()
        policy.ask(12_000L, swings = 1)
        policy.onAttemptStarted()
        policy.onManualAlignment(swingCount = 1)
        assertNull(policy.onRefine(12_300L, fitAzimuthDegrees = 5.2, calibrationDegrees = 4.0))
    }

    @Test
    fun `a reset ends refining`() {
        val policy = afterFitAndSwing()
        policy.reset()
        assertEquals(Decision.WAIT, policy.ask(60_000L, swings = 1))
    }

    @Test
    fun `the step wraps round north`() {
        val policy = afterFitAndSwing()
        policy.ask(12_000L, swings = 1)
        assertEquals(1.0, policy.twoFits(12_500L, swings = 1, first = -179.5, second = -179.5, cal = 179.5)!!, 1e-9)
    }

    @Test
    fun `two fits that disagree move nothing and wait for the next period`() {
        // Ještěd over a sea of fog: the fit's minimum wandered by degrees between frames.
        val policy = afterFitAndSwing()
        policy.ask(12_000L, swings = 1)
        assertNull(policy.twoFits(12_500L, swings = 1, first = 5.5, second = 3.2, cal = 4.0))
        val checked = 12_500L + HeadingRefinePolicy.CONFIRM_MS
        assertNull(policy.pendingStepDegrees)
        assertEquals(Decision.WAIT, policy.ask(checked + HeadingRefinePolicy.PERIOD_MS - 1, swings = 1))
        assertEquals(Decision.REFINE, policy.ask(checked + HeadingRefinePolicy.PERIOD_MS, swings = 1))
    }

    @Test
    fun `a first fit is not confirmed across a swing`() {
        val policy = afterFitAndSwing()
        policy.ask(12_000L, swings = 1)
        policy.onAttemptStarted()
        assertNull(policy.onRefine(12_500L, fitAzimuthDegrees = 5.2, calibrationDegrees = 4.0))
        assertEquals(1.2, policy.pendingStepDegrees!!, 1e-9)
        policy.ask(13_000L, swings = 2, still = false)
        assertNull(policy.pendingStepDegrees)
        // After the new swing the pair starts over.
        assertNull(policy.twoFits(13_000L + HeadingRefinePolicy.SETTLE_MS, swings = 2, first = 4.5, second = 2.0, cal = 4.0))
    }

    @Test
    fun `a confirmed step back without a swing between stops refining until the next alignment`() {
        val policy = HeadingRefinePolicy()
        policy.onFitAccepted(nowMs = 0L, swingCount = 0)
        val t1 = HeadingRefinePolicy.PERIOD_MS
        assertEquals(Decision.REFINE, policy.ask(t1))
        assertEquals(0.8, policy.twoFits(t1, swings = 0, first = 0.8, second = 0.8, cal = 0.0)!!, 1e-9)

        val t2 = t1 + HeadingRefinePolicy.CONFIRM_MS + HeadingRefinePolicy.PERIOD_MS
        assertEquals(Decision.REFINE, policy.ask(t2))
        // The calibration now stands at 0.8° and the fits pull it back the other way.
        assertNull(policy.twoFits(t2, swings = 0, first = 0.0, second = 0.0, cal = 0.8))
        assertTrue(policy.suspended)
        assertEquals(Decision.WAIT, policy.ask(t2 + 10 * HeadingRefinePolicy.PERIOD_MS))
        assertEquals(Decision.WAIT, policy.ask(t2 + 11 * HeadingRefinePolicy.PERIOD_MS, swings = 1))

        policy.onFitAccepted(nowMs = t2 + 12 * HeadingRefinePolicy.PERIOD_MS, swingCount = 1)
        assertFalse(policy.suspended)
    }

    @Test
    fun `steps in opposite directions with a swing between them are both taken`() {
        val policy = HeadingRefinePolicy()
        policy.onFitAccepted(nowMs = 0L, swingCount = 0)
        val t1 = HeadingRefinePolicy.PERIOD_MS
        policy.ask(t1)
        assertEquals(0.8, policy.twoFits(t1, swings = 0, first = 0.8, second = 0.8, cal = 0.0)!!, 1e-9)

        val swingAt = t1 + 5_000L
        policy.ask(swingAt, swings = 1, still = false)
        val t2 = swingAt + HeadingRefinePolicy.SETTLE_MS
        assertEquals(Decision.REFINE, policy.ask(t2, swings = 1))
        assertEquals(-1.5, policy.twoFits(t2, swings = 1, first = -0.7, second = -0.7, cal = 0.8)!!, 1e-9)
        assertFalse(policy.suspended)
    }
}
