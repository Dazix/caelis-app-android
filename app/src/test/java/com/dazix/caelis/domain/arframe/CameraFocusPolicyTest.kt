package com.dazix.caelis.domain.arframe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraFocusPolicyTest {

    @Test
    fun `a camera that can focus by hand is fixed at infinity`() {
        // Pixel 7 Pro main camera: minimum focus distance around 10 dioptres.
        assertTrue(CameraFocusPolicy.lockAtInfinity(10f))
    }

    @Test
    fun `a fixed-focus camera keeps its default`() {
        assertFalse(CameraFocusPolicy.lockAtInfinity(0f))
    }

    @Test
    fun `an unreported or nonsensical distance keeps the default`() {
        assertFalse(CameraFocusPolicy.lockAtInfinity(null))
        assertFalse(CameraFocusPolicy.lockAtInfinity(Float.NaN))
        assertFalse(CameraFocusPolicy.lockAtInfinity(-1f))
    }

    @Test
    fun `infinity is zero dioptres`() {
        assertEquals(0f, CameraFocusPolicy.INFINITY_DIOPTERS, 0f)
    }
}
