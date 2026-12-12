package com.dazix.caelis.domain.map

import com.dazix.caelis.domain.horizon.LandmarkNames
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The two levels of detail of the built-in map: Natural Earth 1:50m for zoomed out, 1:10m for zoomed in. */
enum class BasemapLod(val id: Int) {
    COARSE(0),
    FINE(1),
    ;

    companion object {
        fun of(id: Int): BasemapLod? = entries.firstOrNull { it.id == id }
    }
}

/** What a layer of the map is; [id] is the byte in the file. Polygons: land to lakes. Polylines: boundaries, rivers. */
enum class BasemapLayerKind(val id: Int, val isPolygon: Boolean) {
    LAND(0, true),
    MINOR_ISLANDS(1, true),
    LAKES(2, true),
    BOUNDARIES(3, false),
    RIVERS(4, false),
    PLACES(5, false),
    ;

    companion object {
        fun of(id: Int): BasemapLayerKind? = entries.firstOrNull { it.id == id }
    }
}

/** An axis-aligned box in Web Mercator world units (0..1, y down); the feature's, to cull without touching its points. */
data class BasemapBounds(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    fun intersects(other: BasemapBounds): Boolean =
        minX <= other.maxX && maxX >= other.minX && minY <= other.maxY && maxY >= other.minY
}

/**
 * One ring (polygon) or one polyline, as a flat array of quantized points. The array is private and
 * never handed out, so the value is immutable; [x] and [y] answer in world units.
 *
 * A ring is stored open: the closing edge from the last point to the first is implied.
 */
class BasemapPath internal constructor(private val quantized: IntArray, val isHole: Boolean) {
    val size: Int get() = quantized.size / 2

    fun x(index: Int): Double = quantized[2 * index] * BasemapCodec.UNIT
    fun y(index: Int): Double = quantized[2 * index + 1] * BasemapCodec.UNIT
}

/**
 * A polygon (the first path is its outer ring, the rest are holes; fill even-odd) or a polyline (one
 * path). [bounds] covers every point.
 */
class BasemapFeature internal constructor(val bounds: BasemapBounds, val paths: List<BasemapPath>)

/**
 * A city. [rank] is 0 for 5 million inhabitants or more down to 4 for under 100 000. [name] is the
 * local one; [names] holds the others the file carries, keyed by language (`cs`, `de`, `en`, `pl`,
 * `sk`), as a peak's names are. Which to print is [displayName]'s answer, never a language check.
 */
data class BasemapPlace(
    val x: Double,
    val y: Double,
    val rank: Int,
    val isCapital: Boolean,
    val populationThousands: Int,
    val name: String,
    val names: Map<String, String> = emptyMap(),
) {
    /** The name to print for an app language such as `cs`, `cs-CZ` or `en`; the same choice as a peak's ([LandmarkNames.pick]). */
    fun displayName(languageTag: String): String = LandmarkNames.pick(name, names, languageTag)
}

/** One layer of one level. Polygon and polyline layers fill [features]; the places layer fills [places], most populous first. */
class BasemapLayer internal constructor(
    val kind: BasemapLayerKind,
    val features: List<BasemapFeature>,
    val places: List<BasemapPlace>,
)

class BasemapLevel internal constructor(val lod: BasemapLod, private val layers: Map<BasemapLayerKind, BasemapLayer>) {
    /** A layer the file does not carry at this level (for example rivers, when the size cap left them out) is empty, never null. */
    fun layer(kind: BasemapLayerKind): BasemapLayer =
        layers[kind] ?: BasemapLayer(kind, emptyList(), emptyList())

    val kinds: Set<BasemapLayerKind> get() = layers.keys
}

class Basemap internal constructor(private val levels: Map<BasemapLod, BasemapLevel>) {
    val lods: Set<BasemapLod> get() = levels.keys

    fun level(lod: BasemapLod): BasemapLevel? = levels[lod]

    /** The finest level that is not finer than [lod]: the fine one when asked for it and present, else the coarse one. */
    fun levelFor(lod: BasemapLod): BasemapLevel? = levels[lod] ?: levels[BasemapLod.COARSE]
}

/**
 * Reader of `basemap.bin`, the built-in world map written by `data_pipeline/generate_basemap.py`.
 * The Python script's docstring is the authority on the layout; this is what it says, version 2
 * (version 1 had one name per place; it is refused, never half-read).
 * Everything fixed-width is big-endian; `varint` is an unsigned LEB128 (7 bits per byte, low group
 * first, high bit = another byte follows) and `zigzag` a varint of `(v << 1) xor (v >> 63)`.
 *
 * ```
 * int    magic       0x43424D50 ("CBMP")
 * ushort version     2
 * ubyte  coordBits   22: a coordinate is an integer 0..2^22 over the Web Mercator world square
 * ubyte  lodCount
 * lodCount times:
 *   ubyte lodId (0 coarse = 1:50m, 1 fine = 1:10m), ubyte layerCount, uint byteLength of the layers
 *   layerCount times:
 *     ubyte kind (0 land, 1 minor islands, 2 lakes, 3 boundaries, 4 rivers, 5 places)
 *     uint featureCount, uint byteLength of the features
 *     kinds 0-4, featureCount times:
 *       varint minX, minY, (maxX - minX), (maxY - minY), partCount
 *       partCount times: varint (pointCount << 1) | isHole; varint x0 - minX, y0 - minY;
 *                        then pointCount - 1 times zigzag dx, zigzag dy from the previous point
 *     kind 5, featureCount times:
 *       varint x, y; ubyte (rank << 1) | isCapital; varint population / 1000;
 *       varint nameLength, UTF-8 bytes (the local name)
 *       ubyte otherCount, then otherCount times:
 *         ubyte tagLength, ASCII bytes (a language); varint nameLength, UTF-8 bytes
 * ```
 *
 * Coordinates come out in Web Mercator world units 0..1 with y down, the same frame as
 * [WebMercator]: `x = (lon + 180) / 360`. Point (0, 0) is -180 deg, +85.0511 deg. A feature never
 * wraps over the antimeridian; it ends at the edge of the square.
 *
 * Pure Kotlin. The file is trusted only as far as it is well-formed: [decode] returns `null` for a
 * bad magic or version, a truncated or overlong body, a point outside the world square or a count
 * larger than the bytes that remain, and never throws on malformed input. A level the app does not
 * know is skipped by its byte length, so a later version that adds one stays readable.
 */
object BasemapCodec {
    /** `CBMP`. */
    private const val MAGIC = 0x43424D50

    private const val VERSION = 2

    /** The quantization the file declares; a different one is a different format, not a different precision. */
    private const val COORD_BITS = 22

    private const val GRID = 1 shl COORD_BITS

    /** World units per quantization step. */
    internal const val UNIT = 1.0 / GRID

    /** Longest place name: Natural Earth's longest is under 60 characters. */
    private const val MAX_NAME_BYTES = 256

    /** Longest language tag; the data carries two-letter ones. */
    private const val MAX_TAG_BYTES = 16

    fun decode(bytes: ByteArray): Basemap? = decode(ByteBuffer.wrap(bytes))

    fun decode(source: ByteBuffer): Basemap? = try {
        val buf = source.duplicate().order(ByteOrder.BIG_ENDIAN)
        read(buf)
    } catch (_: BufferUnderflowException) {
        null
    } catch (_: MalformedException) {
        null
    }

    private class MalformedException : Exception()

    private fun fail(): Nothing = throw MalformedException()

    private fun read(buf: ByteBuffer): Basemap? {
        if (buf.int != MAGIC) return null
        if ((buf.short.toInt() and 0xFFFF) != VERSION) return null
        if (buf.get().toInt() != COORD_BITS) return null
        val lodCount = buf.get().toInt() and 0xFF
        val levels = LinkedHashMap<BasemapLod, BasemapLevel>()
        repeat(lodCount) {
            val lodId = buf.get().toInt() and 0xFF
            val layerCount = buf.get().toInt() and 0xFF
            val length = buf.int
            if (length < 0 || length > buf.remaining()) fail()
            val end = buf.position() + length
            val lod = BasemapLod.of(lodId)
            if (lod == null) {
                buf.position(end)
                return@repeat
            }
            if (levels.containsKey(lod)) fail()
            val layers = LinkedHashMap<BasemapLayerKind, BasemapLayer>()
            repeat(layerCount) {
                val layer = readLayer(buf, end) ?: return@repeat
                if (layers.put(layer.kind, layer) != null) fail()
            }
            if (buf.position() != end) fail()
            levels[lod] = BasemapLevel(lod, layers)
        }
        if (buf.hasRemaining()) return null
        return Basemap(levels)
    }

    /** `null` for a kind this version does not know, after skipping its bytes. */
    private fun readLayer(buf: ByteBuffer, levelEnd: Int): BasemapLayer? {
        val kindId = buf.get().toInt() and 0xFF
        val count = buf.int
        val length = buf.int
        // A feature is at least a few bytes, so a count beyond the bytes left is corrupt; checked
        // before anything is allocated from it.
        if (count < 0 || length < 0 || length > levelEnd - buf.position() || count > length) fail()
        val end = buf.position() + length
        val kind = BasemapLayerKind.of(kindId)
        if (kind == null) {
            buf.position(end)
            return null
        }
        val features = ArrayList<BasemapFeature>()
        val places = ArrayList<BasemapPlace>()
        repeat(count) {
            if (kind == BasemapLayerKind.PLACES) {
                places += readPlace(buf, end)
            } else {
                features += readFeature(buf, end)
            }
        }
        if (buf.position() != end) fail()
        return BasemapLayer(kind, features, places)
    }

    private fun readFeature(buf: ByteBuffer, end: Int): BasemapFeature {
        val minX = varint(buf, end)
        val minY = varint(buf, end)
        val maxX = minX + varint(buf, end)
        val maxY = minY + varint(buf, end)
        if (maxX > GRID || maxY > GRID) fail()
        val partCount = varint(buf, end)
        if (partCount < 1 || partCount > end - buf.position()) fail()
        val paths = ArrayList<BasemapPath>(partCount)
        repeat(partCount) {
            val head = varint(buf, end)
            val pointCount = head ushr 1
            // Two bytes a point at the least, minus the first one that is stored whole.
            if (pointCount < 1 || pointCount - 1 > (end - buf.position()) / 2) fail()
            val q = IntArray(pointCount * 2)
            var x = minX + varint(buf, end)
            var y = minY + varint(buf, end)
            q[0] = x
            q[1] = y
            for (i in 1 until pointCount) {
                x += zigzag(buf, end)
                y += zigzag(buf, end)
                q[2 * i] = x
                q[2 * i + 1] = y
            }
            // Every point in its own box: a culling box that lies is worse than none.
            for (i in 0 until pointCount) {
                if (q[2 * i] !in minX..maxX || q[2 * i + 1] !in minY..maxY) fail()
            }
            paths += BasemapPath(q, isHole = (head and 1) == 1)
        }
        return BasemapFeature(BasemapBounds(minX * UNIT, minY * UNIT, maxX * UNIT, maxY * UNIT), paths)
    }

    private fun readPlace(buf: ByteBuffer, end: Int): BasemapPlace {
        val x = varint(buf, end)
        val y = varint(buf, end)
        if (x > GRID || y > GRID) fail()
        val flags = buf.get().toInt() and 0xFF
        val population = varint(buf, end)
        val name = readText(buf, end)
        if (!buf.hasRemaining()) fail()
        val others = buf.get().toInt() and 0xFF
        val names = HashMap<String, String>(others * 2)
        repeat(others) {
            if (!buf.hasRemaining()) fail()
            val tagLength = buf.get().toInt() and 0xFF
            if (tagLength < 1 || tagLength > MAX_TAG_BYTES || tagLength > end - buf.position()) fail()
            val tag = ByteArray(tagLength).also { buf.get(it) }.toString(Charsets.US_ASCII)
            // A tag twice would make the name depend on the order; a bad file, not a choice.
            if (names.put(tag, readText(buf, end)) != null) fail()
        }
        return BasemapPlace(x * UNIT, y * UNIT, flags ushr 1, (flags and 1) == 1, population, name, names)
    }

    private fun readText(buf: ByteBuffer, end: Int): String {
        val length = varint(buf, end)
        if (length > MAX_NAME_BYTES || length > end - buf.position()) fail()
        return ByteArray(length).also { buf.get(it) }.toString(Charsets.UTF_8)
    }

    /** An unsigned varint that must fit an Int and stay inside the layer ([end]). */
    private fun varint(buf: ByteBuffer, end: Int): Int {
        var result = 0L
        var shift = 0
        while (true) {
            if (buf.position() >= end) fail()
            val b = buf.get().toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
            if (shift > 28) fail()
        }
        if (result > Int.MAX_VALUE) fail()
        return result.toInt()
    }

    private fun zigzag(buf: ByteBuffer, end: Int): Int {
        val v = varint(buf, end)
        return (v ushr 1) xor -(v and 1)
    }
}
