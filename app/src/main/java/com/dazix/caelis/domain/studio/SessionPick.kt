package com.dazix.caelis.domain.studio

/**
 * Which finished session Studio works on, by its start. The session of a job wins (its progress or
 * result must stay in view), then the one the user picked while it is still listed, and with a
 * single session that one: there is nothing to choose. With several and no pick, none, so no action
 * runs on a session the user did not mean.
 */
object SessionPick {

    fun selected(starts: List<Long>, picked: Long?, jobStart: Long?): Long? = when {
        jobStart != null && jobStart in starts -> jobStart
        picked != null && picked in starts -> picked
        starts.size == 1 -> starts.single()
        else -> null
    }

    /**
     * Newest first, with sessions known to have neither photos nor video clips pushed to the end
     * (still newest first among themselves). A session with either count unknown (`null`) keeps its
     * chronological place: videos are counted only from a granted folder, so without one a session
     * shot as video shows 0 photos and unknown videos, and it is not empty.
     */
    fun <T> ordered(
        items: List<T>,
        startWallMs: (T) -> Long,
        photos: (T) -> Int?,
        videos: (T) -> Int? = { null },
    ): List<T> = items.sortedWith(
        compareBy<T> { photos(it) == 0 && videos(it) == 0 }
            .thenByDescending { startWallMs(it) },
    )
}
