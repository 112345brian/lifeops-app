package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GymSegmentsTest {
    @Test
    fun `blocks only for a countable target`() {
        assertEquals(listOf(true, false), gymSegments(1, 2))
        assertNull(gymSegments(1, 1))
        assertNull(gymSegments(0, 11))
    }

    @Test
    fun `money says its age only once stale`() {
        val limit = STALE_THRESHOLD_MINUTES * 60_000
        assertNull(staleMoneyAge(0, limit - 1))
        assertEquals("2h ago", staleMoneyAge(0, limit))
    }
}
