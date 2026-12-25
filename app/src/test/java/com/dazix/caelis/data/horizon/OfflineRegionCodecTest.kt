package com.dazix.caelis.data.horizon

import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.OfflineRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineRegionCodecTest {

    private val circle1 = OfflineRegion(
        id = "id-1",
        name = "Senja\t&\nNorsko \\ Test",
        shape = OfflineRegion.Shape.Circle(69.3456, 17.5678, 100),
        requiredTiles = listOf(DemTileKey(69, 17), DemTileKey(69, 18)),
        totalSizeBytes = 51_926_402L,
        createdAtMs = 1700000000L,
    )
    private val circle2 = OfflineRegion(
        id = "id-2",
        name = "Krkonoše - Sněžka",
        shape = OfflineRegion.Shape.Circle(50.736, 15.740, 50),
        requiredTiles = listOf(DemTileKey(50, 15)),
        totalSizeBytes = 25_963_201L,
        createdAtMs = 1700000100L,
    )
    private val tileSet = OfflineRegion(
        id = "id-3",
        name = "Alpy ručně",
        shape = OfflineRegion.Shape.TileSet,
        requiredTiles = listOf(DemTileKey(46, 11), DemTileKey(47, 11), DemTileKey(-34, -71), DemTileKey(0, 179)),
        totalSizeBytes = 4L,
        createdAtMs = 1700000200L,
    )

    @Test
    fun `empty list encodes to empty string and decodes to empty list`() {
        val encoded = OfflineRegionCodec.encode(emptyList())
        assertEquals("", encoded)
        assertTrue(OfflineRegionCodec.decode(encoded).isEmpty())
    }

    @Test
    fun `roundtrip preserves circles and tile sets with special characters`() {
        val list = listOf(circle1, circle2, tileSet)
        val decoded = OfflineRegionCodec.decode(OfflineRegionCodec.encode(list))
        assertEquals(list, decoded)
    }

    @Test
    fun `a row has nine fields and a tile set leaves centre and radius empty`() {
        val fields = OfflineRegionCodec.encode(listOf(tileSet)).split("\t")
        assertEquals(9, fields.size)
        assertEquals(listOf("", "", ""), fields.subList(2, 5))
        assertEquals("tiles", fields[8])

        val circleFields = OfflineRegionCodec.encode(listOf(circle2)).split("\t")
        assertEquals(9, circleFields.size)
        assertEquals("circle", circleFields[8])
    }

    @Test
    fun `an eight field row from before tile sets reads as a circle and keeps its tiles`() {
        val legacy = "old\tSenja\t69.3\t17.5\t100\tN69E017,N69E018\t51926402\t1700000000"
        val decoded = OfflineRegionCodec.decode(legacy).single()
        assertEquals(OfflineRegion.Shape.Circle(69.3, 17.5, 100), decoded.shape)
        // Stored tiles are authoritative: never recomputed from the circle.
        assertEquals(listOf(DemTileKey(69, 17), DemTileKey(69, 18)), decoded.requiredTiles)
        assertEquals(1700000000L, decoded.createdAtMs)
    }

    @Test
    fun `the reader ignores whatever stands in the centre fields of a tile set row`() {
        val row = "t\tName\t12.0\tnot-a-number\t\tN46E011\t1\t5\ttiles"
        assertEquals(OfflineRegion.Shape.TileSet, OfflineRegionCodec.decode(row).single().shape)
    }

    @Test
    fun `a circle row with empty centre fields is malformed`() {
        assertTrue(OfflineRegionCodec.decode("c\tName\t\t\t\tN46E011\t1\t5\tcircle").isEmpty())
    }

    @Test
    fun `an unknown shape word is skipped, not read as a circle`() {
        assertTrue(OfflineRegionCodec.decode("c\tName\t1.0\t2.0\t50\tN46E011\t1\t5\thexagon").isEmpty())
    }

    @Test
    fun `a good row survives a bad neighbour`() {
        val raw = OfflineRegionCodec.encode(listOf(circle2)) + "\nshort\trow\n" + OfflineRegionCodec.encode(listOf(tileSet))
        assertEquals(listOf(circle2, tileSet), OfflineRegionCodec.decode(raw))
    }

    @Test
    fun `malformed lines are safely ignored during decode`() {
        val corrupted = "corrupted line\n\n\nanother bad\tline"
        assertTrue(OfflineRegionCodec.decode(corrupted).isEmpty())
    }
}
