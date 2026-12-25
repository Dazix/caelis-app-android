package com.dazix.caelis.domain.map

/** A city name's box on screen and the dot beside it, in pixels. */
data class PlaceLabelBox(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    fun overlaps(other: PlaceLabelBox): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top
}

/**
 * Picks which city names get drawn. Candidates come most populous first; a name is kept only when its
 * box does not touch one already kept, so the big city wins and the small one beside it is left out
 * instead of printed over it. [maxLabels] bounds the work of a frame in a dense region.
 */
object PlaceLabelDeclutter {
    const val MAX_LABELS = 80

    fun select(candidates: List<PlaceLabelBox>, maxLabels: Int = MAX_LABELS): List<Int> {
        val kept = ArrayList<PlaceLabelBox>()
        val indexes = ArrayList<Int>()
        for ((i, box) in candidates.withIndex()) {
            if (indexes.size >= maxLabels) break
            if (kept.none { it.overlaps(box) }) {
                kept += box
                indexes += i
            }
        }
        return indexes
    }
}
