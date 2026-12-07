package com.dazix.caelis.domain.arframe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PsiHistoryTest {

    private val ms = 1_000_000L

    @Test
    fun `empty history answers NaN`() {
        val h = PsiHistory()
        assertTrue(h.isEmpty)
        assertTrue(h.at(5 * ms).isNaN())
    }

    @Test
    fun `the sample at or before the instant is taken`() {
        val h = PsiHistory()
        h.add(10 * ms, 1f)
        h.add(20 * ms, 2f)
        h.add(30 * ms, 3f)
        assertEquals(1f, h.at(10 * ms), 0f)
        assertEquals(1f, h.at(19 * ms), 0f)
        assertEquals(2f, h.at(20 * ms), 0f)
        assertEquals(3f, h.at(500 * ms), 0f)
    }

    @Test
    fun `before the oldest sample the oldest is taken`() {
        val h = PsiHistory()
        h.add(10 * ms, 1f)
        h.add(20 * ms, 2f)
        assertEquals(1f, h.at(1 * ms), 0f)
    }

    @Test
    fun `a full ring keeps the newest samples`() {
        val h = PsiHistory(capacity = 4)
        for (i in 1..10) h.add(i * 10 * ms, i.toFloat())
        assertEquals(10f, h.at(200 * ms), 0f)
        assertEquals(8f, h.at(85 * ms), 0f)
        // 7..10 are left; anything older answers the oldest kept.
        assertEquals(7f, h.at(15 * ms), 0f)
    }

    @Test
    fun `an out of order sample is ignored`() {
        val h = PsiHistory()
        h.add(20 * ms, 2f)
        h.add(10 * ms, 9f)
        assertEquals(2f, h.at(15 * ms), 0f)
    }

    @Test
    fun `clear empties it`() {
        val h = PsiHistory()
        h.add(10 * ms, 1f)
        h.clear()
        assertTrue(h.isEmpty)
        assertTrue(h.at(10 * ms).isNaN())
    }
}
