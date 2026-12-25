package com.dazix.caelis.domain.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingPlaceChoiceTest {
    @Test
    fun `neither box ticked never continues`() {
        assertFalse(IncomingPlaceChoice.canContinue(save = false, download = false, name = "Peak", hasPosition = true))
    }

    @Test
    fun `saving needs a name`() {
        assertFalse(IncomingPlaceChoice.canContinue(save = true, download = false, name = " ", hasPosition = true))
        assertFalse(IncomingPlaceChoice.canContinue(save = true, download = true, name = "", hasPosition = true))
        assertTrue(IncomingPlaceChoice.canContinue(save = true, download = true, name = "Peak", hasPosition = true))
    }

    @Test
    fun `download alone needs no name`() {
        assertTrue(IncomingPlaceChoice.canContinue(save = false, download = true, name = "", hasPosition = true))
    }

    @Test
    fun `no position never continues`() {
        assertFalse(IncomingPlaceChoice.canContinue(save = false, download = true, name = "Peak", hasPosition = false))
    }

    @Test
    fun `prefetch radius is the first form option`() {
        assertEquals(50, IncomingPlaceChoice.PREFETCH_RADIUS_KM)
    }

    @Test
    fun `a blank name is reported only while saving`() {
        assertTrue(IncomingPlaceChoice.nameMissing(save = true, name = "  "))
        assertFalse(IncomingPlaceChoice.nameMissing(save = true, name = "Peak"))
        assertFalse(IncomingPlaceChoice.nameMissing(save = false, name = ""))
    }
}
