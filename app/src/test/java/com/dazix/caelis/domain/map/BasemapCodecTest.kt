package com.dazix.caelis.domain.map

import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fixture is written by `data_pipeline/generate_basemap.py --fixture`, not by Kotlin, so the
 * encoder and this reader are tested against each other (see `fixture_model` there for what is in it).
 */
class BasemapCodecTest {

    private val step = 1.0 / (1 shl 22)

    private fun fixtureBytes(): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("basemap/basemap_fixture.bin")) {
            "fixture missing from test resources"
        }.use { it.readBytes() }

    private fun fixture(): Basemap = checkNotNull(BasemapCodec.decode(fixtureBytes())) { "fixture must decode" }

    private fun assertWorld(expected: Double, actual: Double) = assertEquals(expected, actual, step)

    @Test
    fun `both levels and their layers are read`() {
        val map = fixture()
        assertEquals(setOf(BasemapLod.COARSE, BasemapLod.FINE), map.lods)
        val coarse = checkNotNull(map.level(BasemapLod.COARSE))
        assertEquals(
            setOf(
                BasemapLayerKind.LAND, BasemapLayerKind.LAKES, BasemapLayerKind.BOUNDARIES,
                BasemapLayerKind.RIVERS, BasemapLayerKind.PLACES,
            ),
            coarse.kinds,
        )
        assertEquals(2, coarse.layer(BasemapLayerKind.LAND).features.size)
        val fine = checkNotNull(map.level(BasemapLod.FINE))
        assertEquals(1, fine.layer(BasemapLayerKind.MINOR_ISLANDS).features.size)
    }

    @Test
    fun `a missing layer is empty, not null`() {
        val fine = checkNotNull(fixture().level(BasemapLod.FINE))
        assertTrue(fine.layer(BasemapLayerKind.RIVERS).features.isEmpty())
        assertTrue(fine.layer(BasemapLayerKind.RIVERS).places.isEmpty())
    }

    @Test
    fun `polygon has its outer ring then its hole in world units`() {
        val island = checkNotNull(fixture().level(BasemapLod.COARSE)).layer(BasemapLayerKind.LAND).features[0]
        assertEquals(2, island.paths.size)
        val outer = island.paths[0]
        val hole = island.paths[1]
        assertFalse(outer.isHole)
        assertTrue(hole.isHole)
        assertEquals(4, outer.size)
        assertWorld(WebMercator.x(14.0), outer.x(0))
        assertWorld(WebMercator.y(50.0), outer.y(0))
        assertWorld(WebMercator.x(15.0), outer.x(2))
        assertWorld(WebMercator.y(51.0), outer.y(2))
        assertWorld(WebMercator.x(14.4), hole.x(0))
        assertWorld(WebMercator.y(50.6), hole.y(3))
    }

    @Test
    fun `bounds hug the points and cull`() {
        val island = checkNotNull(fixture().level(BasemapLod.COARSE)).layer(BasemapLayerKind.LAND).features[0]
        val b = island.bounds
        assertWorld(WebMercator.x(14.0), b.minX)
        assertWorld(WebMercator.x(15.0), b.maxX)
        assertWorld(WebMercator.y(51.0), b.minY)
        assertWorld(WebMercator.y(50.0), b.maxY)
        val prague = BasemapBounds(WebMercator.x(14.4), WebMercator.y(50.1), WebMercator.x(14.5), WebMercator.y(50.0))
        assertTrue(b.intersects(prague))
        val sydney = BasemapBounds(WebMercator.x(151.0), WebMercator.y(-33.0), WebMercator.x(151.5), WebMercator.y(-34.0))
        assertFalse(b.intersects(sydney))
        for (p in island.paths) for (i in 0 until p.size) {
            assertTrue(p.x(i) in b.minX..b.maxX && p.y(i) in b.minY..b.maxY)
        }
    }

    @Test
    fun `a polyline is a single open path`() {
        val river = checkNotNull(fixture().level(BasemapLod.COARSE)).layer(BasemapLayerKind.RIVERS).features.single()
        assertEquals(1, river.paths.size)
        val path = river.paths.single()
        assertEquals(4, path.size)
        assertFalse(path.isHole)
        // Deltas run both ways here (north-east then south-east), so the zigzag signs are exercised.
        assertWorld(WebMercator.x(14.1), path.x(0))
        assertWorld(WebMercator.y(49.9), path.y(3))
        assertTrue(path.y(1) > path.y(0))
        assertTrue(path.y(2) > path.y(1))
    }

    @Test
    fun `feature on the eastern edge ends at 1`() {
        val edge = checkNotNull(fixture().level(BasemapLod.COARSE)).layer(BasemapLayerKind.LAND).features[1]
        assertEquals(1.0, edge.bounds.maxX, 0.0)
    }

    @Test
    fun `places carry rank, capital flag, population and a non-ascii local name`() {
        val places = checkNotNull(fixture().level(BasemapLod.COARSE)).layer(BasemapLayerKind.PLACES).places
        assertEquals(listOf("Praha", "New York", "東京"), places.map { it.name })
        val prague = places[0]
        assertTrue(prague.isCapital)
        assertEquals(3, prague.rank)
        assertEquals(1_300, prague.populationThousands)
        assertWorld(WebMercator.x(14.4378), prague.x)
        assertWorld(WebMercator.y(50.0755), prague.y)
        assertEquals(0, places[1].rank)
        assertFalse(places[1].isCapital)
        assertEquals(35_700, places[2].populationThousands)
        assertEquals("Brno", checkNotNull(fixture().level(BasemapLod.FINE)).layer(BasemapLayerKind.PLACES).places.single().name)
    }

    @Test
    fun `a place carries its names by language and the app language picks one`() {
        val places = checkNotNull(fixture().level(BasemapLod.COARSE)).layer(BasemapLayerKind.PLACES).places
        val prague = places[0]
        assertEquals(mapOf("en" to "Prague", "cs" to "Praha", "sk" to "Praha", "pl" to "Praga", "de" to "Prag"), prague.names)
        assertEquals("Prague", prague.displayName("en"))
        assertEquals("Praha", prague.displayName("cs-CZ"))
        assertEquals("Praga", prague.displayName("pl"))
        assertEquals("Prag", prague.displayName("de_AT"))
        // No name in the app language: the local one, in Latin script (as a peak's).
        val newYork = places[1]
        assertEquals("New York", newYork.displayName("de"))
        // Tokyo: the local name is in another script, so a language without its own name reads the English one.
        val tokyo = places[2]
        assertEquals("Tokio", tokyo.displayName("cs"))
        assertEquals("Tokyo", tokyo.displayName("pl"))
        assertEquals("Tokyo", tokyo.displayName("en"))
    }

    @Test
    fun `levelFor answers the level asked for when present`() {
        val full = fixture()
        assertEquals(BasemapLod.FINE, full.levelFor(BasemapLod.FINE)?.lod)
        assertEquals(BasemapLod.COARSE, full.levelFor(BasemapLod.COARSE)?.lod)
    }

    @Test
    fun `reads from a ByteBuffer and leaves the caller's position alone`() {
        val buffer = ByteBuffer.wrap(fixtureBytes())
        assertNotNull(BasemapCodec.decode(buffer))
        assertEquals(0, buffer.position())
    }

    @Test
    fun `every truncation is refused, none throws`() {
        val bytes = fixtureBytes()
        for (length in 0 until bytes.size) {
            assertNull("prefix of $length bytes", BasemapCodec.decode(bytes.copyOf(length)))
        }
    }

    @Test
    fun `wrong magic, version, quantization and trailing bytes are refused`() {
        val bytes = fixtureBytes()
        assertNull(BasemapCodec.decode(bytes.copyOf().also { it[0] = 0 }))
        // Version 1 (one name per place) is a different layout, so it is refused rather than misread.
        assertNull(BasemapCodec.decode(bytes.copyOf().also { it[5] = 1 }))
        assertNull(BasemapCodec.decode(bytes.copyOf().also { it[5] = 3 }))
        assertNull(BasemapCodec.decode(bytes.copyOf().also { it[6] = 20 }))
        assertNull(BasemapCodec.decode(bytes + byteArrayOf(0)))
    }

    @Test
    fun `a corrupted byte never throws`() {
        val bytes = fixtureBytes()
        for (i in bytes.indices) {
            for (value in intArrayOf(0x00, 0x7F, 0x80, 0xFF)) {
                // Null or a map, both fine: what matters is that bad input is an answer, not a crash.
                BasemapCodec.decode(bytes.copyOf().also { it[i] = value.toByte() })
            }
        }
    }

    @Test
    fun `a huge feature count does not allocate`() {
        val bytes = fixtureBytes()
        // Header 8 bytes, lod header 6, then the first layer: kind (1) and the count (4 bytes).
        val corrupt = bytes.copyOf()
        corrupt[15] = 0x7F
        assertNull(BasemapCodec.decode(corrupt))
    }

    @Test
    fun `the shipped basemap decodes with both levels, the Czech Republic and a size under the cap`() {
        val file = File("src/main/res/raw/basemap.bin")
        assertTrue("run from the app module: ${file.absolutePath}", file.isFile)
        // Deflated in the APK it is smaller still; the owner's ceiling is 10 MB of APK.
        assertTrue("basemap.bin is ${file.length()} bytes", file.length() < 10L * 1024 * 1024)
        val map = checkNotNull(BasemapCodec.decode(file.readBytes()))
        assertEquals(setOf(BasemapLod.COARSE, BasemapLod.FINE), map.lods)
        val fine = checkNotNull(map.level(BasemapLod.FINE))
        assertTrue(fine.layer(BasemapLayerKind.LAND).features.size > 1000)
        assertTrue(fine.layer(BasemapLayerKind.BOUNDARIES).features.isNotEmpty())
        assertTrue(fine.layer(BasemapLayerKind.RIVERS).features.isNotEmpty())
        val prague = fine.layer(BasemapLayerKind.PLACES).places.first { it.names["en"] == "Prague" }
        assertTrue(prague.isCapital)
        assertEquals("Praha", prague.displayName("cs"))
        assertEquals("Prag", prague.displayName("de"))
        assertEquals("Prague", prague.displayName("en"))
        val places = fine.layer(BasemapLayerKind.PLACES).places
        fun shown(english: String, tag: String) = places.first { it.names["en"] == english }.displayName(tag)
        assertEquals("Vídeň", shown("Vienna", "cs"))
        assertEquals("Wien", shown("Vienna", "de"))
        assertEquals("Mnichov", shown("Munich", "cs"))
        assertEquals("München", shown("Munich", "de"))
        assertEquals("Krakov", shown("Kraków", "cs"))
        assertEquals("Ústí nad Labem", shown("Ústí nad Labem", "cs"))
        assertEquals(WebMercator.x(14.42), prague.x, 0.001)
        assertEquals(WebMercator.y(50.09), prague.y, 0.001)
        val land = BasemapBounds(WebMercator.x(14.0), WebMercator.y(51.0), WebMercator.x(15.0), WebMercator.y(50.0))
        assertTrue("land around Prague", fine.layer(BasemapLayerKind.LAND).features.any { it.bounds.intersects(land) })
    }
}
