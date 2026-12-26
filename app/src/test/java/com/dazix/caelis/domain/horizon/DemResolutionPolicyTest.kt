package com.dazix.caelis.domain.horizon

import com.dazix.caelis.domain.horizon.DemResolution.COARSE
import com.dazix.caelis.domain.horizon.DemResolution.FULL
import com.dazix.caelis.domain.solar.GeoLocation
import java.nio.ShortBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemResolutionPolicyTest {

    private val own = DemTileKey(50, 14)
    private val north = DemTileKey(51, 14)

    /** Latitude that lies [km] south of the 51st parallel, the edge between [own] and [north]. */
    private fun latitudeSouthOfEdge(km: Double) = 51.0 - Math.toDegrees(km / 6371.0088)

    private fun resolutionOf(key: DemTileKey, lat: Double, lon: Double, compact: Boolean = true) =
        DemResolutionPolicy.requests(lat, lon, listOf(key), compact).single().also { assertEquals(key, it.key) }.resolution

    @Test
    fun `the tile the observer stands in is always full`() {
        assertEquals(FULL, resolutionOf(own, 50.5, 14.5))
    }

    @Test
    fun `a neighbour is full within ten kilometres and coarse beyond`() {
        assertEquals(FULL, resolutionOf(north, latitudeSouthOfEdge(9.9), 14.5))
        assertEquals(COARSE, resolutionOf(north, latitudeSouthOfEdge(10.1), 14.5))
    }

    @Test
    fun `the distance goes the short way over the antimeridian`() {
        // At the equator, 0.05 degrees from the line is 5.6 km and 0.2 degrees is 22 km.
        val across = DemTileKey(0, -180)
        assertEquals(FULL, resolutionOf(across, 0.5, 179.95))
        assertEquals(COARSE, resolutionOf(across, 0.5, 179.8))
    }

    @Test
    fun `without compact tiles everything is full, as Skadi has nothing else`() {
        val keys = DemTileKey.coveringBox(49.0, 52.0, 13.0, 16.0)

        val requests = DemResolutionPolicy.requests(50.5, 14.5, keys, compact = false)

        assertEquals(keys.map { DemTileRequest(it, FULL) }, requests)
    }

    /**
     * What the ten kilometres are for. A narrow ridge 5 km inside the neighbouring tile is the case
     * where every third post is not enough, and sharp summits further out the case where it is.
     */
    @Test
    fun `the mixed resolutions draw the skyline of the full one`() {
        val observer = GeoLocation(50.15, 14.9)
        val rangeMeters = 40_000.0
        val keys = listOf(DemTileKey(50, 14), DemTileKey(50, 15), DemTileKey(49, 14), DemTileKey(49, 15))
        val full = keys.associateWith { tile(it, FULL.side) }
        val coarse = keys.associateWith { tile(it, COARSE.side) }

        fun profile(tiles: List<HgtTile>) =
            HorizonProfileCalculator.compute(CompositeElevationGrid(tiles), observer, maxRangeMeters = rangeMeters)

        fun largestError(a: HorizonProfile, b: HorizonProfile): Double =
            a.elevationsDegrees.indices.maxOf { abs(a.elevationsDegrees[it] - b.elevationsDegrees[it]) }.toDouble()

        val requests = DemResolutionPolicy.requests(observer.latitude, observer.longitude, keys, compact = true)
        assertEquals(
            "the scene has to mix both",
            listOf(FULL, FULL, COARSE, COARSE),
            requests.map { it.resolution },
        )
        val reference = profile(keys.map { full.getValue(it) })
        val mixed = profile(requests.map { (if (it.resolution == FULL) full else coarse).getValue(it.key) })
        // The observer's tile stays full here: the point is what coarse data does to the near neighbour.
        val coarseNeighbour = profile(keys.map { (if (it == own) full else coarse).getValue(it) })

        val error = largestError(reference, mixed)
        assertTrue("mixed is $error degrees off", error <= 0.05)
        assertTrue("the scene does not need the rule", largestError(reference, coarseNeighbour) > 0.05)
    }

    private fun tile(key: DemTileKey, side: Int): HgtTile {
        val samples = ShortArray(side * side)
        val kmPerDegree = 111.2
        val kmPerDegreeLon = kmPerDegree * cos(Math.toRadians(50.0))
        for (row in 0 until side) {
            val lat = key.latSouth + 1 - row / (side - 1.0)
            for (col in 0 until side) {
                val lon = key.lonWest + col / (side - 1.0)
                var height = 300.0 + 40.0 * sin(lat * 90.0) * cos(lon * 70.0)
                // 200 m wide, 5 km east of the 15th meridian.
                val ridgeKm = (lon - 15.0) * kmPerDegreeLon - 5.0
                if (abs(ridgeKm) < 1.0) height += 300.0 * exp(-(ridgeKm / 0.1) * (ridgeKm / 0.1) / 2.0)
                // Summits 30 km south.
                val northKm = (lat - 49.88) * kmPerDegree
                val eastKm = (lon - 14.9) * kmPerDegreeLon
                if (abs(northKm) < 5.0) {
                    height += 1100.0 * exp(-(northKm * northKm) / 2.0) * exp(-(eastKm * eastKm) / 18.0)
                }
                samples[row * side + col] = height.toInt().toShort()
            }
        }
        return HgtTile(key, ShortBuffer.wrap(samples))
    }
}
