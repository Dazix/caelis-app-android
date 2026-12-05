package com.dazix.caelis.domain.forecast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoonPhaseShapeTest {

    @Test
    fun `a waxing crescent from the north is lit on the right, terminator cut out of it`() {
        val s = MoonPhaseShape.of(45.0, latitude = 50.0)
        assertTrue(s.litOnRight)
        assertFalse(s.gibbous)
        assertEquals(0.707, s.terminatorWidth, 1e-3)
        assertEquals(0.146, s.illumination, 1e-3)
    }

    @Test
    fun `a waning gibbous Moon is lit on the left and the terminator adds to it`() {
        val s = MoonPhaseShape.of(225.0, latitude = 50.0)
        assertFalse(s.litOnRight)
        assertTrue(s.gibbous)
        assertEquals(0.854, s.illumination, 1e-3)
    }

    @Test
    fun `quarters have a straight terminator, new and full a full-width one`() {
        assertEquals(0.0, MoonPhaseShape.of(90.0, 50.0).terminatorWidth, 1e-9)
        assertEquals(0.0, MoonPhaseShape.of(270.0, 50.0).terminatorWidth, 1e-9)
        assertEquals(0.0, MoonPhaseShape.of(0.0, 50.0).illumination, 1e-9)
        assertEquals(1.0, MoonPhaseShape.of(180.0, 50.0).illumination, 1e-9)
        assertEquals(1.0, MoonPhaseShape.of(360.0, 50.0).terminatorWidth, 1e-9)
    }

    @Test
    fun `the southern hemisphere sees the same Moon mirrored`() {
        assertFalse(MoonPhaseShape.of(45.0, latitude = -33.9).litOnRight)
        assertTrue(MoonPhaseShape.of(300.0, latitude = -33.9).litOnRight)
    }
}
