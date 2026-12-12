package com.dazix.caelis.domain.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserMapViewTest {

    // ---- source choice ----

    @Test fun anUnknownStoredSourceIsTheBuiltInMap() {
        assertEquals(MapSource.BUILT_IN, MapSource.fromKey(null))
        assertEquals(MapSource.BUILT_IN, MapSource.fromKey("satellite"))
    }

    @Test fun everySourceSurvivesItsKey() {
        for (s in MapSource.entries) assertEquals(s, MapSource.fromKey(s.key))
    }

    @Test fun theSwitchNeedsAReadableFile() {
        assertFalse(MapSourcePolicy.switchVisible(0))
        assertTrue(MapSourcePolicy.switchVisible(1))
    }

    @Test fun myMapsFallsBackToBuiltInWithoutReadableFilesButIsNotForgotten() {
        assertEquals(MapSource.BUILT_IN, MapSourcePolicy.effective(MapSource.USER_MAPS, 0))
        assertEquals(MapSource.USER_MAPS, MapSourcePolicy.effective(MapSource.USER_MAPS, 2))
        assertEquals(MapSource.BUILT_IN, MapSourcePolicy.effective(MapSource.BUILT_IN, 2))
    }

    // ---- zoom / scale ----

    @Test fun scaleFactorMakesBothWorldsEquallyLarge() {
        for (tile in listOf(256, 384, 640, 704)) {
            for (zoom in listOf(5.0, 9.37, 14.0, 21.5)) {
                val scale = MapsforgeSync.scaleFactor(zoom, tile)
                // mapsforge's world is tileSize * scaleFactor; the viewport's is 256 * 2^zoom.
                assertEquals(MapViewport.ofGeo(0.0, 0.0, zoom, 100.0, 100.0).worldSizePx, tile * scale, 1e-6 * tile * scale)
            }
        }
    }

    @Test fun zoomOfInvertsScaleFactor() {
        for (tile in listOf(256, 640)) {
            for (zoom in listOf(5.0, 11.25, 20.0)) {
                assertEquals(zoom, MapsforgeSync.zoomOf(MapsforgeSync.scaleFactor(zoom, tile), tile), 1e-9)
            }
        }
    }

    @Test fun aPointLandsOnTheSamePixelInBothProjections() {
        val tile = 640
        val w = 1080.0
        val h = 1800.0
        val zoom = 12.3
        val vp = MapViewport.ofGeo(50.05, 14.4, zoom, w, h)
        val scale = MapsforgeSync.scaleFactor(zoom, tile)
        // mapsforge: pixel = fraction of the world * tileSize * scaleFactor, the centre of the view at the centre.
        fun mapsforgeX(lon: Double) =
            w / 2 + (WebMercator.x(lon) - WebMercator.x(vp.center.lon)) * tile * scale
        fun mapsforgeY(lat: Double) =
            h / 2 + (WebMercator.y(lat) - WebMercator.y(vp.center.lat)) * tile * scale
        for ((lat, lon) in listOf(50.1 to 14.5, 49.99 to 14.3, 50.05 to 14.4)) {
            val p = vp.project(lat, lon)
            assertEquals(p.x, mapsforgeX(lon), 1e-6)
            assertEquals(p.y, mapsforgeY(lat), 1e-6)
        }
    }

    @Test fun theViewIsHiddenWhereTheLibraryCannotFollow() {
        // A 2.5x display: tiles of 640 px, so zoom 0 would be a scale of 0.4, below one tile for the world.
        assertFalse(MapsforgeSync.canShow(0.0, 640))
        assertFalse(MapsforgeSync.canShow(MapsforgeSync.MIN_ZOOM - 0.01, 640))
        assertTrue(MapsforgeSync.canShow(MapsforgeSync.MIN_ZOOM, 640))
        assertTrue(MapsforgeSync.canShow(14.0, 640))
        assertTrue(MapsforgeSync.canShow(MapViewport.MAX_ZOOM, 640))
    }

    @Test fun aTinyTileSizeCannotPushTheScaleBelowOne() {
        // 256 px tiles at zoom 5 are a scale of 32; the lower bound only bites with a huge tile size.
        assertTrue(MapsforgeSync.canShow(5.0, 256))
        assertFalse(MapsforgeSync.canShow(5.0, 256 * 64))
    }

    // ---- coverage ----

    private val coverage = MapCoverage(48.5, 12.0, 51.1, 18.9)

    @Test fun theCentreInsideTheFilesIsNotOutside() {
        assertFalse(UserMapCoveragePolicy.centreOutside(coverage, GeoPoint(50.0, 14.4)))
    }

    @Test fun theCentreOutsideTheFilesIs() {
        assertTrue(UserMapCoveragePolicy.centreOutside(coverage, GeoPoint(45.0, 14.4)))
    }

    @Test fun noCoverageIsNeverOutside() {
        assertFalse(UserMapCoveragePolicy.centreOutside(null, GeoPoint(45.0, 14.4)))
    }

    @Test fun theOutlineGoesClockwiseFromTheNorthWest() {
        val corners = UserMapCoveragePolicy.outline(coverage)
        assertNotNull(corners)
        assertEquals(
            listOf(GeoPoint(51.1, 12.0), GeoPoint(51.1, 18.9), GeoPoint(48.5, 18.9), GeoPoint(48.5, 12.0)),
            corners,
        )
    }

    @Test fun anInvalidCoverageHasNoOutline() {
        assertNull(UserMapCoveragePolicy.outline(MapCoverage(10.0, 10.0, 5.0, 20.0)))
        assertNull(UserMapCoveragePolicy.outline(null))
    }
}
