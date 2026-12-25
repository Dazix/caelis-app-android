package com.dazix.caelis.domain.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebMercatorTest {

    @Test
    fun `world corners and equator`() {
        assertEquals(0.0, WebMercator.x(-180.0), 1e-12)
        assertEquals(1.0, WebMercator.x(180.0), 1e-12)
        assertEquals(0.5, WebMercator.y(0.0), 1e-12)
        assertEquals(0.0, WebMercator.y(WebMercator.MAX_LATITUDE), 1e-8)
        assertEquals(1.0, WebMercator.y(-WebMercator.MAX_LATITUDE), 1e-8)
    }

    @Test
    fun `y grows southwards`() {
        assertTrue(WebMercator.y(50.0) < WebMercator.y(40.0))
    }

    @Test
    fun `latitude beyond the cut is clamped, not infinite`() {
        assertEquals(WebMercator.y(WebMercator.MAX_LATITUDE), WebMercator.y(90.0), 1e-12)
        assertEquals(WebMercator.y(-WebMercator.MAX_LATITUDE), WebMercator.y(-90.0), 1e-12)
    }

    @Test
    fun `round trip of lat and lon`() {
        for (lat in listOf(-80.0, -33.3, 0.0, 14.7, 50.087, 84.0)) {
            for (lon in listOf(-179.9, -45.5, 0.0, 15.0, 179.9)) {
                assertEquals(lat, WebMercator.lat(WebMercator.y(lat)), 1e-9)
                assertEquals(lon, WebMercator.lon(WebMercator.x(lon)), 1e-9)
            }
        }
    }

    @Test
    fun `viewport centre projects to the middle of the screen`() {
        val v = MapViewport.ofGeo(50.0, 15.0, 5.0, 800.0, 600.0)
        val p = v.project(50.0, 15.0)
        assertEquals(400.0, p.x, 1e-6)
        assertEquals(300.0, p.y, 1e-6)
        assertEquals(256.0 * 32.0, v.worldSizePx, 1e-9)
    }

    @Test
    fun `project and unproject round trip`() {
        val v = MapViewport.ofGeo(50.0, 15.0, 7.3, 1080.0, 1920.0)
        for ((lat, lon) in listOf(50.2 to 15.3, 49.9 to 14.8, 50.0 to 15.0)) {
            val s = v.project(lat, lon)
            val g = v.unproject(s.x, s.y)
            assertEquals(lat, g.lat, 1e-9)
            assertEquals(lon, g.lon, 1e-9)
        }
    }

    @Test
    fun `pan moves the content with the finger`() {
        val v = MapViewport.ofGeo(50.0, 15.0, 6.0, 800.0, 600.0)
        val before = v.project(50.1, 15.1)
        val after = v.pan(30.0, -20.0).project(50.1, 15.1)
        assertEquals(before.x + 30.0, after.x, 1e-6)
        assertEquals(before.y - 20.0, after.y, 1e-6)
    }

    @Test
    fun `zoom about a focal point keeps it fixed`() {
        val v = MapViewport.ofGeo(50.0, 15.0, 6.0, 800.0, 600.0)
        val focal = v.unproject(650.0, 120.0)
        val z = v.zoomAbout(1.5, 650.0, 120.0)
        val s = z.project(focal.lat, focal.lon)
        assertEquals(650.0, s.x, 1e-6)
        assertEquals(120.0, s.y, 1e-6)
        assertEquals(7.5, z.zoom, 1e-12)
    }

    @Test
    fun `zoom is clamped`() {
        val v = MapViewport.ofGeo(0.0, 0.0, 21.0, 100.0, 100.0)
        assertEquals(MapViewport.MAX_ZOOM, v.zoomAbout(5.0, 50.0, 50.0).zoom, 0.0)
        assertEquals(MapViewport.MIN_ZOOM, v.zoomAbout(-50.0, 50.0, 50.0).zoom, 0.0)
    }

    @Test
    fun `panning north never shows beyond the Mercator cut`() {
        val v = MapViewport.ofGeo(60.0, 10.0, 4.0, 800.0, 600.0)
        val pushed = v.pan(0.0, 1.0e9)
        val top = pushed.unproject(400.0, 0.0)
        assertEquals(WebMercator.MAX_LATITUDE, top.lat, 1e-6)
        val bottom = v.pan(0.0, -1.0e9).unproject(400.0, 600.0)
        assertEquals(-WebMercator.MAX_LATITUDE, bottom.lat, 1e-6)
    }

    @Test
    fun `a world shorter than the screen is centred`() {
        val v = MapViewport.ofGeo(70.0, 0.0, 0.0, 800.0, 1200.0)
        assertEquals(0.5, v.centerY, 0.0)
    }

    @Test
    fun `longitude wraps across the antimeridian`() {
        val v = MapViewport.ofGeo(10.0, 179.9, 6.0, 800.0, 600.0)
        val east = v.project(10.0, -179.9)
        assertTrue("other side of 180 is drawn to the right", east.x > 400.0 && east.x < 800.0)
        val g = v.unproject(799.0, 300.0)
        assertTrue("unprojected longitude is wrapped", g.lon in -180.0..-170.0)
    }

    @Test
    fun `panning across 180 keeps the centre in range`() {
        val v = MapViewport.ofGeo(0.0, 179.0, 3.0, 800.0, 600.0).pan(-2000.0, 0.0)
        assertTrue(v.centerX in 0.0..1.0)
        assertTrue(v.center.lon in -180.0..180.0)
    }

    @Test
    fun `wrapLon`() {
        assertEquals(-170.0, MapViewport.wrapLon(190.0), 1e-9)
        assertEquals(170.0, MapViewport.wrapLon(-190.0), 1e-9)
        assertEquals(-180.0, MapViewport.wrapLon(180.0), 1e-9)
        assertEquals(15.0, MapViewport.wrapLon(15.0), 1e-9)
    }
}
