package com.dazix.caelis.domain.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BasemapLayerPolicyTest {
    private val ref = MapViewport.ofGeo(50.0, 15.0, 7.0, 1080.0, 2000.0)

    /** Where the layer drawn for [reference] puts a world point after the transform, on a screen centred like the layer. */
    private fun shown(reference: MapViewport, view: MapViewport, lat: Double, lon: Double): Pair<Double, Double> {
        val drawn = reference.project(lat, lon)
        val t = BasemapLayerPolicy.transform(reference, view)
        val cx = reference.widthPx / 2
        val cy = reference.heightPx / 2
        return Pair(cx + (drawn.x - cx) * t.scale + t.translationX, cy + (drawn.y - cy) * t.scale + t.translationY)
    }

    @Test
    fun `moved layer puts a point where the view projects it, after a pan`() {
        val view = ref.pan(130.0, -240.0)
        val (x, y) = shown(ref, view, 50.3, 15.4)
        val expected = view.project(50.3, 15.4)
        assertEquals(expected.x, x, 1e-6)
        assertEquals(expected.y, y, 1e-6)
    }

    @Test
    fun `moved layer puts a point where the view projects it, after a pinch`() {
        val view = ref.zoomAbout(0.4, 300.0, 700.0)
        val (x, y) = shown(ref, view, 49.8, 14.7)
        val expected = view.project(49.8, 14.7)
        assertEquals(expected.x, x, 1e-6)
        assertEquals(expected.y, y, 1e-6)
    }

    @Test
    fun `the same view needs nothing`() {
        assertFalse(BasemapLayerPolicy.needsRedraw(ref, ref))
        assertTrue(BasemapLayerPolicy.matches(ref, ref))
    }

    @Test
    fun `no layer yet is drawn`() {
        assertTrue(BasemapLayerPolicy.needsRedraw(null, ref))
        assertFalse(BasemapLayerPolicy.matches(null, ref))
    }

    @Test
    fun `a pan inside the margin only moves the layer`() {
        // The margin is a quarter of the screen on each side.
        val view = ref.pan(1080.0 * 0.24, 0.0)
        assertFalse(BasemapLayerPolicy.needsRedraw(ref, view))
        assertFalse(BasemapLayerPolicy.matches(ref, view))
    }

    @Test
    fun `a pan past the margin draws again`() {
        assertTrue(BasemapLayerPolicy.needsRedraw(ref, ref.pan(1080.0 * 0.26, 0.0)))
        assertTrue(BasemapLayerPolicy.needsRedraw(ref, ref.pan(0.0, -2000.0 * 0.26)))
    }

    @Test
    fun `zooming in shrinks nothing, zooming out uses up the margin`() {
        // Zoomed in, the stretched layer covers more than the screen.
        assertFalse(BasemapLayerPolicy.needsRedraw(ref, ref.zoomAbout(0.4, 540.0, 1000.0)))
        // Zoomed out by 0.6, the layer (1.5 screens) shrinks to under one screen.
        assertTrue(BasemapLayerPolicy.needsRedraw(ref, ref.zoomAbout(-0.6, 540.0, 1000.0)))
    }

    @Test
    fun `too much zoom drift draws again even when covered`() {
        assertTrue(BasemapLayerPolicy.needsRedraw(ref, ref.zoomAbout(0.6, 540.0, 1000.0)))
    }

    @Test
    fun `a size change draws again`() {
        assertTrue(BasemapLayerPolicy.needsRedraw(ref, ref.withSize(2000.0, 1080.0)))
    }

    @Test
    fun `the antimeridian is crossed the short way`() {
        val west = MapViewport.ofGeo(0.0, 179.9, 6.0, 1080.0, 2000.0)
        val east = MapViewport.ofGeo(0.0, -179.9, 6.0, 1080.0, 2000.0)
        val t = BasemapLayerPolicy.transform(west, east)
        // 0.2° of longitude at zoom 6, not almost a whole world.
        val expected = -0.2 / 360.0 * east.worldSizePx
        assertEquals(expected, t.translationX, 1e-6)
    }
}
