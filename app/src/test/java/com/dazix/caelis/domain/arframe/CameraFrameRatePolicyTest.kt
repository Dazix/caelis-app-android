package com.dazix.caelis.domain.arframe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraFrameRatePolicyTest {

    private fun r(lower: Int, upper: Int) = CameraFrameRatePolicy.FpsRange(lower, upper)

    @Test
    fun `a fixed 30 fps range is chosen when the camera offers it`() {
        // Pixel 7 Pro back camera, as dumpsys media.camera lists it.
        val offered = listOf(r(15, 15), r(15, 30), r(30, 30), r(15, 60), r(60, 60))
        assertEquals(r(30, 30), CameraFrameRatePolicy.choose(offered))
    }

    @Test
    fun `the default 15 to 30 range is never chosen while a fixed 30 exists`() {
        val offered = listOf(r(15, 30), r(30, 30))
        assertEquals(r(30, 30), CameraFrameRatePolicy.choose(offered))
    }

    @Test
    fun `without a fixed 30 the range with the highest floor that still stops at 30 is chosen`() {
        val offered = listOf(r(7, 30), r(24, 30), r(15, 30), r(60, 60))
        assertEquals(r(24, 30), CameraFrameRatePolicy.choose(offered))
    }

    @Test
    fun `a range above 30 is never chosen, 60 fps halves the longest exposure again`() {
        assertNull(CameraFrameRatePolicy.choose(listOf(r(60, 60), r(15, 60))))
    }

    @Test
    fun `a range that cannot reach 30 leaves the camera default`() {
        assertNull(CameraFrameRatePolicy.choose(listOf(r(15, 15), r(10, 24))))
    }

    @Test
    fun `nothing reported leaves the camera default`() {
        assertNull(CameraFrameRatePolicy.choose(emptyList()))
    }

    @Test
    fun `a nonsensical range is ignored`() {
        assertEquals(r(30, 30), CameraFrameRatePolicy.choose(listOf(r(40, 30), r(0, 30), r(30, 30))))
        assertNull(CameraFrameRatePolicy.choose(listOf(r(40, 30), r(-5, 30))))
    }
}
