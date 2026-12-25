package com.dazix.caelis.domain.map

import com.dazix.caelis.domain.horizon.HgtTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapRenderingPolicyTest {

    private fun view(lat: Double = 50.0, lon: Double = 15.0, zoom: Double = 7.0) =
        MapViewport.ofGeo(lat, lon, zoom, 1000.0, 2000.0)

    @Test
    fun `nothing is built yet, so the first frame builds`() {
        assertTrue(BasemapBuildPolicy.needsRebuild(null, view(), BasemapLod.FINE))
    }

    @Test
    fun `a small pan only moves the built paths`() {
        val built = BasemapBuildPolicy.frameFor(view(), BasemapLod.FINE)
        val panned = view().pan(-300.0, 500.0) // under half a screen each way
        assertFalse(BasemapBuildPolicy.needsRebuild(built, panned, BasemapLod.FINE))
    }

    @Test
    fun `a pan of more than half a screen rebuilds before the edge of the built area shows`() {
        val built = BasemapBuildPolicy.frameFor(view(), BasemapLod.FINE)
        assertTrue(BasemapBuildPolicy.needsRebuild(built, view().pan(-700.0, 0.0), BasemapLod.FINE))
        assertTrue(BasemapBuildPolicy.needsRebuild(built, view().pan(0.0, 1300.0), BasemapLod.FINE))
    }

    @Test
    fun `a zoom within the tolerance scales, a bigger one and a level switch rebuild`() {
        val built = BasemapBuildPolicy.frameFor(view(), BasemapLod.FINE)
        assertFalse(BasemapBuildPolicy.needsRebuild(built, view(zoom = 7.5), BasemapLod.FINE))
        assertTrue(BasemapBuildPolicy.needsRebuild(built, view(zoom = 7.7), BasemapLod.FINE))
        assertTrue(BasemapBuildPolicy.needsRebuild(built, view(), BasemapLod.COARSE))
    }

    @Test
    fun `a pan across the antimeridian is measured the short way round`() {
        val built = BasemapBuildPolicy.frameFor(view(lon = 179.9), BasemapLod.FINE)
        assertFalse(BasemapBuildPolicy.needsRebuild(built, view(lon = -179.95), BasemapLod.FINE))
    }

    @Test
    fun `the built region is three screens and cut at the poles of the projection`() {
        val vp = view(lat = 84.0)
        val region = BasemapBuildPolicy.regionFor(BasemapBuildPolicy.frameFor(vp, BasemapLod.FINE))
        assertEquals(0.0, region.minY, 0.0)
        val w = vp.widthPx / vp.worldSizePx
        assertEquals(3.0 * w, region.maxX - region.minX, 1e-9)
    }

    @Test
    fun `labels are kept in order of importance and a name over a kept one is dropped`() {
        val boxes = listOf(
            PlaceLabelBox(0.0, 0.0, 50.0, 10.0),
            PlaceLabelBox(40.0, 5.0, 90.0, 15.0), // overlaps the first
            PlaceLabelBox(60.0, 0.0, 110.0, 10.0),
        )
        assertEquals(listOf(0, 2), PlaceLabelDeclutter.select(boxes))
        assertEquals(listOf(0), PlaceLabelDeclutter.select(boxes, maxLabels = 1))
    }

    private fun confirm(exact: Long?, free: Long, network: Int = 3, missing: Int = 3, estimate: Long = 24_000_000L) =
        DownloadConfirmPolicy.build(
            tileCount = 4, networkTileCount = network, estimatedNetworkBytes = estimate,
            exactBytes = exact, missingOfflineCount = missing, freeBytes = free,
        )

    @Test
    fun `an exact size is shown as it is, a missing one as an estimate marked approximate`() {
        val exact = confirm(exact = 20_000_000L, free = 10_000_000_000L)
        assertEquals(20_000_000L, exact.networkBytes)
        assertFalse(exact.approximate)

        val unknown = confirm(exact = null, free = 10_000_000_000L)
        assertEquals(24_000_000L, unknown.networkBytes)
        assertTrue(unknown.approximate)
    }

    @Test
    fun `nothing to download is exact zero, never approximate`() {
        val none = confirm(exact = 0L, free = 10_000_000_000L, network = 0, missing = 2, estimate = 0L)
        assertFalse(none.approximate)
        assertFalse(confirm(exact = null, free = 10_000_000_000L, network = 0, estimate = 0L).approximate)
    }

    @Test
    fun `it does not fit when the new tiles and the reserve exceed the free space`() {
        val need = 3L * HgtTile.MAX_GRID_BYTES
        assertTrue(confirm(1L, free = need + DownloadConfirmPolicy.DISK_RESERVE_BYTES).fits)
        assertFalse(confirm(1L, free = need + DownloadConfirmPolicy.DISK_RESERVE_BYTES - 1).fits)
        assertEquals(need, confirm(1L, free = 0L).diskBytes)
    }

    @Test
    fun `from one gigabyte the warning is stronger`() {
        assertFalse(confirm(DownloadConfirmPolicy.STRONG_WARNING_BYTES - 1, free = Long.MAX_VALUE).strongWarning)
        assertTrue(confirm(DownloadConfirmPolicy.STRONG_WARNING_BYTES, free = Long.MAX_VALUE).strongWarning)
        // An estimate counts too: a big unknown selection must not skip the warning.
        assertTrue(confirm(null, free = Long.MAX_VALUE, estimate = 2L shl 30).strongWarning)
    }

    @Test
    fun `the exact check is asked for a few tiles only`() {
        assertFalse(DownloadConfirmPolicy.wantsExactLength(0))
        assertTrue(DownloadConfirmPolicy.wantsExactLength(1))
        assertTrue(DownloadConfirmPolicy.wantsExactLength(DownloadConfirmPolicy.EXACT_SIZE_MAX_TILES))
        assertFalse(DownloadConfirmPolicy.wantsExactLength(DownloadConfirmPolicy.EXACT_SIZE_MAX_TILES + 1))
    }
}
