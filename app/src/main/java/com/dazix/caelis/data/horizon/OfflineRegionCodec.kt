package com.dazix.caelis.data.horizon

import com.dazix.caelis.domain.horizon.DemTileKey
import com.dazix.caelis.domain.horizon.OfflineRegion

/**
 * Pure Kotlin serialization codec for [OfflineRegion] records.
 *
 * Ensures zero external library dependencies and fast, deterministic JVM unit testing.
 * Uses a tab-delimited format with one region per line.
 */
object OfflineRegionCodec {

    /** Rows written before the shape field existed; they are always circles. */
    private const val LEGACY_FIELD_COUNT = 8
    private const val FIELD_COUNT = 9
    private const val SHAPE_CIRCLE = "circle"
    private const val SHAPE_TILES = "tiles"

    /**
     * Serializes a list of [OfflineRegion]s into a newline/tab-delimited string.
     */
    fun encode(regions: List<OfflineRegion>): String {
        return regions.joinToString("\n") { region ->
            listOf(
                region.id,
                escape(region.name),
                // A tile set has no centre or radius: empty fields, which the reader ignores.
                (region.shape as? OfflineRegion.Shape.Circle)?.lat?.toString().orEmpty(),
                (region.shape as? OfflineRegion.Shape.Circle)?.lon?.toString().orEmpty(),
                (region.shape as? OfflineRegion.Shape.Circle)?.radiusKm?.toString().orEmpty(),
                region.requiredTiles.joinToString(",") { it.name },
                region.totalSizeBytes.toString(),
                region.createdAtMs.toString(),
                when (region.shape) {
                    is OfflineRegion.Shape.Circle -> SHAPE_CIRCLE
                    OfflineRegion.Shape.TileSet -> SHAPE_TILES
                },
            ).joinToString("\t")
        }
    }

    /**
     * Deserializes a string back into a list of [OfflineRegion]s.
     * Safely ignores malformed or corrupted lines without throwing exceptions.
     */
    fun decode(raw: String): List<OfflineRegion> {
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence()
            .mapNotNull { line ->
                val tokens = line.split("\t")
                if (tokens.size < LEGACY_FIELD_COUNT) return@mapNotNull null
                // Eight fields is a row from before tile sets: a circle. A ninth that is neither
                // known word is a row from a newer build; skipped rather than guessed at.
                val shapeName = if (tokens.size >= FIELD_COUNT) tokens[8] else SHAPE_CIRCLE
                val id = tokens[0].takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val name = unescape(tokens[1])
                val shape = when (shapeName) {
                    SHAPE_CIRCLE -> OfflineRegion.Shape.Circle(
                        lat = tokens[2].toDoubleOrNull() ?: return@mapNotNull null,
                        lon = tokens[3].toDoubleOrNull() ?: return@mapNotNull null,
                        radiusKm = tokens[4].toIntOrNull() ?: return@mapNotNull null,
                    )
                    SHAPE_TILES -> OfflineRegion.Shape.TileSet
                    else -> return@mapNotNull null
                }
                val requiredTiles = if (tokens[5].isBlank()) {
                    emptyList()
                } else {
                    tokens[5].split(",").mapNotNull { DemTileKey.parse(it) }
                }
                val totalSizeBytes = tokens[6].toLongOrNull() ?: return@mapNotNull null
                val createdAtMs = tokens[7].toLongOrNull() ?: 0L

                OfflineRegion(
                    id = id,
                    name = name,
                    shape = shape,
                    requiredTiles = requiredTiles,
                    totalSizeBytes = totalSizeBytes,
                    createdAtMs = createdAtMs,
                )
            }
            .toList()
    }

    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")

    private fun unescape(s: String): String =
        s.replace("\\n", "\n").replace("\\t", "\t").replace("\\\\", "\\")
}
