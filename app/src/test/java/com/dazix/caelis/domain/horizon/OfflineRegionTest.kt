package com.dazix.caelis.domain.horizon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

// The tile rule of a circle lives in domain.map.TileSelection (TileSelectionTest); this model only
// remembers what was chosen and what was downloaded.
class OfflineRegionTest {

    @Test
    fun `circle region stores and exposes all fields faithfully`() {
        val key1 = DemTileKey(69, 17)
        val key2 = DemTileKey(69, 18)
        val region = OfflineRegion(
            id = "test-uuid-123",
            name = "Senja - Norsko",
            shape = OfflineRegion.Shape.Circle(69.3, 17.5, 100),
            requiredTiles = listOf(key1, key2),
            totalSizeBytes = 52_000_000L,
            createdAtMs = 123456789L,
        )

        assertEquals("test-uuid-123", region.id)
        assertEquals("Senja - Norsko", region.name)
        assertEquals(OfflineRegion.Shape.Circle(69.3, 17.5, 100), region.shape)
        assertEquals(listOf(key1, key2), region.requiredTiles)
        assertEquals(52_000_000L, region.totalSizeBytes)
        assertEquals(123456789L, region.createdAtMs)
    }

    @Test
    fun `a stored radius outside the editor's range is still representable`() {
        // A region saved by an older build must read back as it was, whatever the editor allows now.
        val shape = OfflineRegion.Shape.Circle(50.0, 14.0, 7)
        assertEquals(7, shape.radiusKm)
    }

    @Test
    fun `tile set and circle are different shapes`() {
        assertNotEquals(OfflineRegion.Shape.TileSet, OfflineRegion.Shape.Circle(0.0, 0.0, 10))
    }
}
