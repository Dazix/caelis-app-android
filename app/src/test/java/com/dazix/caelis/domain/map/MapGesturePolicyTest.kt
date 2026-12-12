package com.dazix.caelis.domain.map

import com.dazix.caelis.domain.horizon.DemTileKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapGesturePolicyTest {

    @Test
    fun `a tile is selectable from 32 dp, at the density of the device`() {
        // 1 degree = 256 * 2^z / 360 px: z = 6 -> 45.5 px, z = 7 -> 91 px.
        assertFalse(MapGesturePolicy.tilesSelectable(6.0, density = 2.0)) // 45.5 < 64
        assertTrue(MapGesturePolicy.tilesSelectable(7.0, density = 2.0)) // 91 >= 64
        assertTrue(MapGesturePolicy.tilesSelectable(6.0, density = 1.0)) // 45.5 >= 32
        assertEquals(MapGesturePolicy.tilesSelectable(6.0, 1.0), MapGesturePolicy.gridVisible(6.0, 1.0))
    }

    @Test
    fun `the zoom in hint is for the tile style only and only while tiles are too small`() {
        assertTrue(MapGesturePolicy.showZoomInHint(SelectionStyle.TILES, 4.0, 2.0))
        assertFalse(MapGesturePolicy.showZoomInHint(SelectionStyle.TILES, 8.0, 2.0))
        assertFalse(MapGesturePolicy.showZoomInHint(SelectionStyle.CIRCLE, 4.0, 2.0))
    }

    @Test
    fun `the fine level of detail starts at zoom 4`() {
        assertEquals(BasemapLod.COARSE, MapGesturePolicy.lodFor(3.99))
        assertEquals(BasemapLod.FINE, MapGesturePolicy.lodFor(4.0))
    }

    @Test
    fun `smaller cities appear only closer in`() {
        assertEquals(0, MapGesturePolicy.maxPlaceRank(2.0))
        assertEquals(1, MapGesturePolicy.maxPlaceRank(4.0))
        assertEquals(4, MapGesturePolicy.maxPlaceRank(9.0))
        var previous = 0
        for (z in 2..11) {
            val rank = MapGesturePolicy.maxPlaceRank(z.toDouble())
            assertTrue(rank >= previous)
            previous = rank
        }
    }

    @Test
    fun `doubling the finger distance is one zoom step and the zoom stays within the map's range`() {
        assertEquals(1.0, MapGesturePolicy.pinchZoomDelta(100.0, 200.0), 1e-9)
        assertEquals(-1.0, MapGesturePolicy.pinchZoomDelta(200.0, 100.0), 1e-9)
        assertEquals(0.0, MapGesturePolicy.pinchZoomDelta(0.0, 100.0), 0.0)
        assertEquals(1.0, MapGesturePolicy.clampZoomDelta(MapGesturePolicy.MAX_ZOOM - 1.0, 3.0), 1e-9)
        assertEquals(-0.5, MapGesturePolicy.clampZoomDelta(MapGesturePolicy.MIN_ZOOM + 0.5, -4.0), 1e-9)
    }

    @Test
    fun `the handle is offered only when it is clear of the centre`() {
        assertFalse(MapGesturePolicy.handleSeparable(6.0, 56.0))
        assertFalse(MapGesturePolicy.handleSeparable(112.0, 56.0))
        assertTrue(MapGesturePolicy.handleSeparable(113.0, 56.0))
    }

    @Test
    fun `the handle grabs within 28 dp and the radius follows its distance in 5 km steps`() {
        assertTrue(MapGesturePolicy.hitsHandle(55.0, 56.0))
        assertFalse(MapGesturePolicy.hitsHandle(57.0, 56.0))
        val zoom = 7.0
        val pxPerKm = MapGesturePolicy.pxPerKm(50.0, zoom)
        assertEquals(80, MapGesturePolicy.radiusForHandleDistance(80.0 * pxPerKm, 50.0, zoom))
        assertEquals(85, MapGesturePolicy.radiusForHandleDistance(83.0 * pxPerKm, 50.0, zoom))
        assertEquals(10, MapGesturePolicy.radiusForHandleDistance(1.0, 50.0, zoom))
        assertEquals(200, MapGesturePolicy.radiusForHandleDistance(9999.0 * pxPerKm, 50.0, zoom))
    }

    @Test
    fun `a tile exists only where the projection does`() {
        assertEquals(DemTileKey(49, 16), MapGesturePolicy.tileAt(49.19, 16.61))
        assertEquals(DemTileKey(-34, -71), MapGesturePolicy.tileAt(-33.5, -70.2))
        assertEquals(DemTileKey(0, -180), MapGesturePolicy.tileAt(0.5, 180.0)) // wraps
        assertNotNull(MapGesturePolicy.tileAt(84.5, 0.0))
        assertNull(MapGesturePolicy.tileAt(85.5, 0.0))
        assertNull(MapGesturePolicy.tileAt(-85.5, 0.0))
    }

    @Test
    fun `a tile that straddles the antimeridian view keeps its width`() {
        val vp = MapViewport.ofGeo(10.0, 180.0, 8.0, 800.0, 800.0)
        val east = TileGrid.rect(vp, DemTileKey(10, 179))
        val west = TileGrid.rect(vp, DemTileKey(10, -180))
        assertEquals(vp.worldSizePx / 360.0, east.width, 1e-6)
        assertEquals(east.left + east.width, west.left, 1e-3)
    }

    @Test
    fun `visible tiles cover the screen and wrap across 180`() {
        val vp = MapViewport.ofGeo(10.0, 180.0, 7.0, 800.0, 800.0)
        val keys = TileGrid.visible(vp)
        assertTrue(keys.contains(DemTileKey(10, 179)))
        assertTrue(keys.contains(DemTileKey(10, -180)))
        assertTrue(keys.all { it.latSouth in -85..84 })
    }
}
