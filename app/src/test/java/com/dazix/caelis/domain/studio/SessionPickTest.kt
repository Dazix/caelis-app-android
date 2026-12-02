package com.dazix.caelis.domain.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionPickTest {

    @Test
    fun aSingleSessionIsSelectedWithoutAPick() {
        assertEquals(5L, SessionPick.selected(listOf(5L), picked = null, jobStart = null))
    }

    @Test
    fun severalSessionsWithoutAPickSelectNone() {
        assertNull(SessionPick.selected(listOf(9L, 5L), picked = null, jobStart = null))
    }

    @Test
    fun thePickIsKeptWhileItIsListed() {
        assertEquals(5L, SessionPick.selected(listOf(9L, 5L), picked = 5L, jobStart = null))
    }

    @Test
    fun aPickNoLongerListedIsDropped() {
        // Fell out of the 20-session history: with several left, the user picks again.
        assertNull(SessionPick.selected(listOf(9L, 7L), picked = 5L, jobStart = null))
        assertEquals(9L, SessionPick.selected(listOf(9L), picked = 5L, jobStart = null))
    }

    @Test
    fun theJobsSessionOutranksThePick() {
        assertEquals(9L, SessionPick.selected(listOf(9L, 5L), picked = 5L, jobStart = 9L))
    }

    @Test
    fun aJobOfAnUnlistedSessionIsIgnored() {
        assertEquals(5L, SessionPick.selected(listOf(9L, 5L), picked = 5L, jobStart = 3L))
    }

    @Test
    fun noSessionsSelectNothing() {
        assertNull(SessionPick.selected(emptyList(), picked = 5L, jobStart = 5L))
    }

    private data class Item(val start: Long, val photos: Int?, val videos: Int? = null)

    private fun order(vararg items: Item): List<Long> =
        SessionPick.ordered(items.toList(), { it.start }, { it.photos }, { it.videos }).map { it.start }

    @Test
    fun emptySessionsArePushedToTheEndNewestFirstInEachGroup() {
        val result = order(
            Item(1000L, photos = 0, videos = 0),
            Item(4000L, photos = 0, videos = 0),
            Item(2000L, photos = 12, videos = 0),
            Item(3000L, photos = 5, videos = 0),
        )
        assertEquals(listOf(3000L, 2000L, 4000L, 1000L), result)
    }

    @Test
    fun unknownPhotoCountsStayInChronologicalOrder() {
        val result = order(
            Item(3000L, photos = null, videos = null),
            Item(2000L, photos = 0, videos = 0),
            Item(1000L, photos = 8, videos = 0),
        )
        assertEquals(listOf(3000L, 1000L, 2000L), result)
    }

    @Test
    fun videoOnlySessionsStayBeforeEmptySessions() {
        val result = order(
            Item(3000L, photos = 0, videos = 0),
            Item(2000L, photos = 0, videos = 3),
            Item(1000L, photos = 10, videos = 0),
        )
        assertEquals(listOf(2000L, 1000L, 3000L), result)
    }

    @Test
    fun unknownVideoCountIsNotEmpty() {
        // Without a granted folder the videos are never counted: 0 photos may be a video session.
        val result = order(
            Item(3000L, photos = 0, videos = 0),
            Item(2000L, photos = 0, videos = null),
            Item(1000L, photos = 4, videos = null),
        )
        assertEquals(listOf(2000L, 1000L, 3000L), result)
    }

    @Test
    fun emptyAndAllZeroListsOrderCleanly() {
        assertEquals(emptyList<Long>(), order())
        assertEquals(
            listOf(2000L, 1000L),
            order(Item(1000L, photos = 0, videos = 0), Item(2000L, photos = 0, videos = 0)),
        )
    }
}
