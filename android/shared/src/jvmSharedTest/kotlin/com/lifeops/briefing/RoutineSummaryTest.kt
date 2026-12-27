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
        assertEquals("Weekly", late.line)
        assertEquals(RoutineFlag.SKIPPED, routineSummary(1, 7, null, true).flag)
    }

    @Test
    fun `says only how often, or when an unusual interval is next`() {
        val today = now.toLocalDate() // a Saturday
        fun line(times: Int, per: Int, since: Int?, skipped: Boolean = false) =
            routineSummary(times, per, RoutineStatus.SinceLast(daysSinceLast = since, due = false), skipped, today = today).line
        assertEquals("Daily", line(1, 1, null))
        assertEquals("4\u00d7 a week", line(4, 7, null))
        assertEquals("Next today", line(1, 6, null))
        assertEquals("Next today", line(1, 6, 30))
        assertEquals("Next tomorrow", line(1, 6, 5))
        assertEquals("Next Wed", line(1, 6, 2))
        assertEquals("Next 7 Jan", line(1, 14, 2))
        assertEquals("Every 6 days", line(1, 6, 30, skipped = true))
        assertEquals("Every 6 days", routineSummary(1, 6, null, false, today = today).line)
    }
}
