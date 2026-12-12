package com.dazix.caelis.domain.map

import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.HgtTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TileSelectionTest {

    private fun key(lat: Int, lon: Int) = DemTileKey(lat, lon)

    @Test
    fun `small circle inside one tile selects only it`() {
        val tiles = TileSelection.Circle(50.5, 15.5, 10).tiles()
        assertEquals(setOf(key(50, 15)), tiles)
    }

    @Test
    fun `circle at 50N reaches neighbours that are really within radius`() {
        // 1 deg of latitude is 111 km, so 20 km north of 50.9 crosses into N51 but not N52.
        val tiles = TileSelection.Circle(50.9, 15.5, 20).tiles()
        assertTrue(key(50, 15) in tiles)
        assertTrue(key(51, 15) in tiles)
        assertFalse(key(52, 15) in tiles)
        assertFalse(key(49, 15) in tiles)
        // At 50N a degree of longitude is ~71 km: 0.5 deg east is 36 km, out of reach.
        assertFalse(key(50, 16) in tiles)
    }

    @Test
    fun `at the equator the corner tiles of the covering box are excluded`() {
        val circle = TileSelection.Circle(0.5, 0.5, 200)
        val tiles = circle.tiles()
        val box = DemTileKey.coveringBox(0.5 - 1.8, 0.5 + 1.8, 0.5 - 1.8, 0.5 + 1.8)
        assertTrue(tiles.size < box.size)
        assertTrue(key(0, 0) in tiles)
        // (2,2) is 1.5 deg north and east of the centre in both axes: 2.1 deg away, past 1.8 deg.
        assertFalse(key(2, 2) in tiles)
        assertFalse(key(-2, -2) in tiles)
        assertFalse(key(2, -2) in tiles)
        assertFalse(key(-2, 2) in tiles)
        assertTrue(key(0, 2) in tiles)
        assertTrue(key(-2, 0) in tiles)
    }

    @Test
    fun `radius edge decides inclusion`() {
        // Tile (0,2) starts 0.5 deg of longitude east of the centre: 55.6 km on the equator.
        assertFalse(key(0, 2) in TileSelection.Circle(0.5, 1.5, 55).tiles())
        assertTrue(key(0, 2) in TileSelection.Circle(0.5, 1.5, 60).tiles())
    }

    @Test
    fun `circle across the antimeridian takes both sides`() {
        val tiles = TileSelection.Circle(50.5, 179.9, 50).tiles()
        assertTrue(key(50, 179) in tiles)
        assertTrue(key(50, -180) in tiles)
        assertFalse(key(50, 178) in tiles)
        assertFalse(key(50, -179) in tiles)
    }

    @Test
    fun `centre longitude may be given unwrapped`() {
        assertEquals(
            TileSelection.Circle(50.5, -179.9, 50).tiles(),
            TileSelection.Circle(50.5, 180.1, 50).tiles(),
        )
    }

    @Test
    fun `circle near the pole covers the whole polar row`() {
        val tiles = TileSelection.Circle(89.5, 10.0, 100).tiles()
        val row = tiles.filter { it.latSouth == 89 }
        assertEquals(360, row.size)
        assertTrue(key(89, -180) in tiles)
        assertTrue(key(89, 179) in tiles)
        assertTrue(key(88, 10) in tiles)
        // 100 km is 0.9 deg: 88 reaches 89.5 - 0.9 = 88.6, so the row 87 is out.
        assertTrue(tiles.none { it.latSouth == 87 })
    }

    @Test
    fun `circle at the south pole stays on valid keys`() {
        val tiles = TileSelection.Circle(-90.0, 0.0, 100).tiles()
        assertEquals(360, tiles.count { it.latSouth == -90 })
    }

    @Test
    fun `radius is validated`() {
        assertThrows(IllegalArgumentException::class.java) { TileSelection.Circle(0.0, 0.0, 5) }
        assertThrows(IllegalArgumentException::class.java) { TileSelection.Circle(0.0, 0.0, 205) }
        assertThrows(IllegalArgumentException::class.java) { TileSelection.Circle(0.0, 0.0, 12) }
        assertEquals(10, TileSelection.Circle.snapRadius(1.0))
        assertEquals(200, TileSelection.Circle.snapRadius(999.0))
        assertEquals(35, TileSelection.Circle.snapRadius(33.0))
    }

    @Test
    fun `toggle adds and removes`() {
        val a = key(50, 14)
        val t = TileSelection.Tiles(emptySet()).toggle(a)
        assertEquals(setOf(a), t.tiles())
        assertTrue(t.toggle(a).tiles().isEmpty())
    }

    @Test
    fun `paint follows the stroke direction and ignores no-ops`() {
        val a = key(50, 14)
        val t = TileSelection.Tiles(setOf(a))
        assertSame(t, t.paint(a, adding = true))
        assertSame(t, t.paint(key(1, 1), adding = false))
        assertEquals(setOf(a, key(50, 15)), t.paint(key(50, 15), adding = true).tiles())
        assertTrue(t.paint(a, adding = false).tiles().isEmpty())
    }

    @Test
    fun `first switch seeds tiles from the circle and the circle is kept`() {
        val circle = TileSelection.Circle(50.9, 15.5, 20)
        val state = SelectionState(SelectionStyle.CIRCLE, circle)
        assertEquals(null, state.tiles)

        val tiles = state.withStyle(SelectionStyle.TILES)
        assertTrue(tiles.tilesSeeded)
        assertEquals(circle.tiles(), tiles.selected())

        val edited = tiles.toggle(key(60, 10))
        val back = edited.withStyle(SelectionStyle.CIRCLE)
        assertEquals(circle, back.circle)
        assertEquals(circle.tiles(), back.selected())
        assertTrue(key(60, 10) in back.tiles!!.keys)
    }

    @Test
    fun `later circle changes do not overwrite hand-made tiles`() {
        val state = SelectionState(SelectionStyle.CIRCLE, TileSelection.Circle(50.5, 15.5, 10))
            .withStyle(SelectionStyle.TILES)
            .toggle(key(51, 15))
            .withStyle(SelectionStyle.CIRCLE)
            .withCircle(TileSelection.Circle(10.5, 10.5, 50))
            .withStyle(SelectionStyle.TILES)
        assertEquals(setOf(key(50, 15), key(51, 15)), state.selected())
    }

    @Test
    fun `editing tiles before any switch seeds from the circle`() {
        val state = SelectionState(SelectionStyle.TILES, TileSelection.Circle(50.5, 15.5, 10))
            .paint(key(0, 0), adding = true)
        assertEquals(setOf(key(50, 15), key(0, 0)), state.selected())
    }

    @Test
    fun `estimate counts missing tiles, network and disk`() {
        val inOffline = key(50, 14)
        val cached = key(50, 15)
        val fresh = key(51, 15)
        val e = OfflineEstimator.estimate(
            tiles = setOf(inOffline, cached, fresh),
            inOffline = { it == inOffline },
            inCache = { it == cached },
            avgCompressedBytes = 10_000_000L,
            offlineSize = { 5_000_000L },
        )
        assertEquals(3, e.tileCount)
        assertEquals(2, e.missingCount)
        assertEquals(10_000_000L, e.networkBytes)
        assertEquals(5_000_000L + 2 * HgtTile.MAX_GRID_BYTES, e.diskBytes)
    }

    @Test
    fun `estimate of nothing is zero`() {
        val e = OfflineEstimator.estimate(emptySet(), { false }, { false }, 1L, { 1L })
        assertEquals(OfflineEstimate(0, 0, 0L, 0L), e)
    }

    @Test
    fun `key snapshots give the numbers of the per-tile lookups the form uses`() {
        val offline = setOf(key(50, 14))
        val cached = setOf(key(50, 15), key(51, 14))
        val tiles = setOf(key(50, 14), key(50, 15), key(51, 14), key(51, 15))
        val fromLookups = OfflineEstimator.estimate(tiles, { it in offline }, { it in cached }, 10_000_000L, { 5_000_000L })
        val fromSnapshots = OfflineEstimator.estimate(tiles, offline, cached, 10_000_000L, { 5_000_000L })
        assertEquals(fromLookups, fromSnapshots)
        assertEquals(10_000_000L, fromSnapshots.networkBytes)
    }

    @Test
    fun `a selection wholly in the cache costs no download`() {
        val tiles = setOf(key(50, 14), key(50, 15))
        val e = OfflineEstimator.estimate(tiles, emptySet(), tiles, 10_000_000L, { 1L })
        assertEquals(0L, e.networkBytes)
        assertEquals(2, e.missingCount)
    }
}
