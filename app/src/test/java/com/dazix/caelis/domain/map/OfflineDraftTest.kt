package com.dazix.caelis.domain.map

import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.OfflineRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineDraftTest {

    @Test
    fun `typing coordinates sets the circle's centre and bad text clears it`() {
        val typed = OfflineDraft().withCoordsText("49.19, 16.61")
        assertEquals(GeoPoint(49.19, 16.61), typed.circleCenter)
        assertNull(typed.withCoordsText("49.19, ").circleCenter)
        assertEquals(SelectionSummary.None, typed.withCoordsText("nonsense").summary())
    }

    @Test
    fun `a tap on the map writes the centre back into the text`() {
        val draft = OfflineDraft().withCenter(49.19, 16.61)
        assertEquals("49.19000, 16.61000", draft.coordsText)
        assertEquals(GeoPoint(49.19, 16.61), draft.circleCenter)
        assertEquals(SelectionSummary.Circle(50, 49.19, 16.61), draft.summary())
    }

    @Test
    fun `a centre across 180 degrees is wrapped`() {
        assertEquals(-179.5, OfflineDraft().withCenter(10.0, 180.5).circleCenter!!.lon, 1e-9)
    }

    @Test
    fun `the first switch to tiles seeds them from the circle and the circle survives the way back`() {
        val circle = OfflineDraft().withCenter(49.19, 16.61).withRadius(80)
        val tiles = circle.withStyle(SelectionStyle.TILES)
        assertEquals(circle.circle()!!.tiles(), tiles.selectedTiles())
        assertTrue(tiles.tilesSeeded)

        val edited = tiles.toggle(DemTileKey(49, 16))
        val back = edited.withStyle(SelectionStyle.CIRCLE)
        assertEquals(circle.circle(), back.circle())
        assertEquals(circle.circle()!!.tiles(), back.selectedTiles())
    }

    @Test
    fun `a later circle change does not wipe hand-made tile edits`() {
        val draft = OfflineDraft().withCenter(49.19, 16.61).withStyle(SelectionStyle.TILES)
            .toggle(DemTileKey(10, 10))
        val moved = draft.withStyle(SelectionStyle.CIRCLE).withCenter(40.0, 20.0).withStyle(SelectionStyle.TILES)
        assertTrue(DemTileKey(10, 10) in moved.selectedTiles())
        assertEquals(draft.selectedTiles(), moved.selectedTiles())
    }

    @Test
    fun `switching to tiles without a circle leaves them empty and seedable later`() {
        val tiles = OfflineDraft().withStyle(SelectionStyle.TILES)
        assertTrue(tiles.selectedTiles().isEmpty())
        assertFalse(tiles.tilesSeeded)
        val later = tiles.withStyle(SelectionStyle.CIRCLE).withCenter(49.0, 16.0).withStyle(SelectionStyle.TILES)
        assertTrue(later.selectedTiles().isNotEmpty())
    }

    @Test
    fun `painting adds or removes by the first tile's state`() {
        val base = OfflineDraft().withStyle(SelectionStyle.TILES)
        val added = base.paint(DemTileKey(1, 1), adding = true).paint(DemTileKey(1, 2), adding = true)
        assertEquals(2, (added.summary() as SelectionSummary.Tiles).count)
        val removed = added.paint(DemTileKey(1, 1), adding = false).paint(DemTileKey(5, 5), adding = false)
        assertEquals(setOf(DemTileKey(1, 2)), removed.selectedTiles())
    }

    @Test
    fun `download needs a name and something selected`() {
        val circle = OfflineDraft().withCenter(49.19, 16.61)
        assertFalse(circle.canDownload())
        assertTrue(circle.withName("Brno").canDownload())
        assertFalse(OfflineDraft(name = "x").canDownload())
        assertFalse(OfflineDraft(name = "x").withStyle(SelectionStyle.TILES).canDownload())
    }

    @Test
    fun `the saved shape is the circle or the tile set`() {
        val draft = OfflineDraft().withCenter(49.19, 16.61).withRadius(120)
        assertEquals(OfflineRegion.Shape.Circle(49.19, 16.61, 120), draft.shape())
        assertEquals(OfflineRegion.Shape.TileSet, draft.withStyle(SelectionStyle.TILES).shape())
    }

    @Test
    fun `a radius is snapped to the editor's steps`() {
        assertEquals(85, OfflineDraft().withRadius(83).radiusKm)
        assertEquals(10, OfflineDraft().withRadius(1).radiusKm)
        assertEquals(200, OfflineDraft().withRadius(999).radiusKm)
    }

    @Test
    fun `a handed over place starts as a 50 km circle around it`() {
        val draft = OfflineDraft.fromPlace("Praděd", 50.083, 17.231)
        assertEquals("Praděd", draft.name)
        assertEquals(50, draft.radiusKm)
        assertEquals(SelectionStyle.CIRCLE, draft.style)
        assertTrue(draft.canDownload())
    }

    @Test
    fun `the phone's position starts an untouched draft once and never replaces a chosen centre`() {
        val offered = OfflineDraft().offerLocation(50.0, 14.4)
        assertEquals(GeoPoint(50.0, 14.4), offered.circleCenter)
        // Cleared by the user, then offered again on return from the map: stays cleared.
        val cleared = offered.withCoordsText("")
        assertNull(cleared.offerLocation(1.0, 2.0).circleCenter)
        // A handed-over place wins.
        assertEquals(GeoPoint(49.0, 16.0), OfflineDraft.fromPlace("x", 49.0, 16.0).offerLocation(50.0, 14.4).circleCenter)
        // Typed text that does not parse is the user's, too.
        assertEquals("nonsense", OfflineDraft(coordsText = "nonsense").offerLocation(1.0, 2.0).coordsText)
    }

    @Test
    fun `the map opens on the form's centre, then the phone, then Europe, and keeps a saved view`() {
        val saved = MapCamera(1.0, 2.0, 5.0)
        val centre = GeoPoint(49.19, 16.61)
        val phone = GeoPoint(50.0, 14.4)
        assertEquals(saved, MapInitialView.choose(saved, centre, 50, phone, 1000.0))

        val fromForm = MapInitialView.choose(null, centre, 50, phone, 1000.0)
        assertEquals(49.19, fromForm.lat, 0.0)
        // The circle fills about 60 % of the shorter side.
        val widthPx = 2.0 * 50 * MapGesturePolicy.pxPerKm(49.19, fromForm.zoom)
        assertEquals(600.0, widthPx, 1.0)

        assertEquals(50.0, MapInitialView.choose(null, null, 50, phone, 1000.0).lat, 0.0)
        assertEquals(MapCamera(50.0, 10.0, 3.5), MapInitialView.choose(null, null, 50, null, 1000.0))
    }
}
