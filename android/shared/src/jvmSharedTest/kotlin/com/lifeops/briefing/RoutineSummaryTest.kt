package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class RoutineSummaryTest {
    private val now = LocalDateTime.parse("2026-12-26T10:00:00")

    @Test
    fun `a skip covers the period once a week but only the day for gym`() {
        val monday = listOf("2026-12-21T09:00:00")
        assertTrue(isSkipped(1, 7, monday, emptyList(), now))
        assertFalse(isSkipped(4, 7, monday, emptyList(), now))
        assertTrue(isSkipped(4, 7, listOf("2026-12-26T01:00:00"), emptyList(), now))
        assertFalse(isSkipped(1, 7, listOf("2026-12-19T09:00:00"), emptyList(), now))
    }

    @Test
    fun `doing it afterwards beats the skip and junk is ignored`() {
        val skip = listOf("2026-12-24T09:00:00")
        assertFalse(isSkipped(1, 7, skip, listOf("2026-12-24T18:00:00"), now))
        assertFalse(isSkipped(1, 7, listOf("", "junk"), emptyList(), now))
    }

    @Test
    fun `names late, due and skipped`() {
        val late = routineSummary(1, 7, RoutineStatus.SinceLast(daysSinceLast = 9, due = true), false)
        assertEquals(RoutineFlag.LATE to "2 days", late.flag to late.aside)
        assertEquals("Every week, last done 9 days ago.", late.line)
        assertEquals(RoutineFlag.SKIPPED, routineSummary(1, 7, null, true).flag)
        assertEquals("Every week, not logged yet.",
            routineSummary(1, 7, RoutineStatus.SinceLast(daysSinceLast = null, due = true), false).line)
    }
}
