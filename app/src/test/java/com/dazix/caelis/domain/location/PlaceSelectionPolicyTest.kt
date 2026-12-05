package com.dazix.caelis.domain.location

import com.dazix.caelis.domain.location.PlaceScreen.FORECAST
import com.dazix.caelis.domain.location.PlaceScreen.NIGHT_SKY
import com.dazix.caelis.domain.location.PlaceScreen.SUN_AR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaceSelectionPolicyTest {

    private val p = PlaceSelectionPolicy

    @Test
    fun `by default the two screens choose independently`() {
        val s = p.select(PlaceSelection(), SUN_AR, "alps")
        assertEquals("alps", p.selectedFor(s, SUN_AR))
        assertNull("Night Sky stays on GPS", p.selectedFor(s, NIGHT_SKY))
    }

    @Test
    fun `with sync on a choice on either screen is the choice of both`() {
        val synced = PlaceSelection(sync = true)
        val s = p.select(synced, NIGHT_SKY, "tatra")
        assertEquals("tatra", p.selectedFor(s, SUN_AR))
        assertEquals("tatra", p.selectedFor(s, NIGHT_SKY))
    }

    @Test
    fun `switching sync on adopts the choice of the screen it was pressed on`() {
        val s = PlaceSelection(sunAr = "alps", nightSky = "tatra")
        val fromNight = p.setSync(s, true, NIGHT_SKY)
        assertEquals("tatra", p.selectedFor(fromNight, SUN_AR))
        assertEquals("tatra", p.selectedFor(fromNight, NIGHT_SKY))
        val fromSun = p.setSync(s, true, SUN_AR)
        assertEquals("alps", p.selectedFor(fromSun, NIGHT_SKY))
    }

    @Test
    fun `switching sync off changes nothing either screen shows`() {
        val s = PlaceSelection(sync = true, shared = "alps", sunAr = "old", nightSky = null)
        val off = p.setSync(s, false, SUN_AR)
        assertEquals("alps", p.selectedFor(off, SUN_AR))
        assertEquals("alps", p.selectedFor(off, NIGHT_SKY))
        // ...and from then on they move apart again.
        assertNull(p.selectedFor(p.select(off, SUN_AR, null), SUN_AR))
        assertEquals("alps", p.selectedFor(p.select(off, SUN_AR, null), NIGHT_SKY))
    }

    @Test
    fun `setting sync to what it already is changes nothing`() {
        val s = PlaceSelection(sync = true, shared = "alps", sunAr = "x")
        assertEquals(s, p.setSync(s, true, SUN_AR))
    }

    @Test
    fun `a deleted place falls back to GPS wherever it was chosen`() {
        val s = PlaceSelection(sync = false, shared = "alps", sunAr = "alps", nightSky = "tatra", forecast = "alps")
        val after = p.onPlaceDeleted(s, "alps")
        assertEquals(PlaceSelection(sync = false, shared = null, sunAr = null, nightSky = "tatra", forecast = null), after)
    }

    @Test
    fun `the forecast joins sync like the AR screens, GPS included`() {
        // The owner reversed "saved places only": the forecast takes GPS (sent rounded to ~10 km) and
        // the synced choice, so all three screens follow one selection.
        val s = p.select(PlaceSelection(sunAr = "alps"), FORECAST, "tatra")
        assertEquals("tatra", p.selectedFor(s, FORECAST))
        assertEquals("alps", p.selectedFor(s, SUN_AR))
        val synced = p.setSync(s, true, FORECAST)
        assertEquals("tatra", p.selectedFor(synced, SUN_AR))
        assertEquals("tatra", p.selectedFor(synced, NIGHT_SKY))
        val gpsFromSun = p.select(synced, SUN_AR, null)
        assertNull("GPS on one screen is GPS on the forecast too", p.selectedFor(gpsFromSun, FORECAST))
        val fromForecast = p.select(gpsFromSun, FORECAST, "krkonose")
        assertEquals("krkonose", p.selectedFor(fromForecast, NIGHT_SKY))
        val unsynced = p.setSync(fromForecast, false, NIGHT_SKY)
        assertEquals("switching sync off keeps what the forecast shows", "krkonose", p.selectedFor(unsynced, FORECAST))
        assertEquals("krkonose", p.selectedFor(unsynced, SUN_AR))
        assertEquals("tatra", p.selectedFor(p.select(unsynced, SUN_AR, "tatra"), SUN_AR))
        assertEquals("and from then on they move apart", "krkonose", p.selectedFor(p.select(unsynced, SUN_AR, "tatra"), FORECAST))
    }

    @Test
    fun `a slot pointing at a place that no longer exists resolves to GPS`() {
        val place = SavedPlace("alps", "Alps", 46.0, 8.0, "Europe/Zurich", 0L)
        val s = PlaceSelection(sunAr = "gone", nightSky = "alps")
        assertNull(p.resolve(s, SUN_AR, listOf(place)))
        assertEquals(place, p.resolve(s, NIGHT_SKY, listOf(place)))
    }
}
