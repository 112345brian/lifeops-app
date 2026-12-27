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
        assertEquals("Next Fri", line(1, 6, 30, skipped = true))
        assertEquals("", routineSummary(1, 6, null, false, today = today).line)
    }

    @Test
    fun `a skipped unusual interval says when it comes back`() {
        val today = now.toLocalDate()
        val due = RoutineStatus.SinceLast(daysSinceLast = null, due = true)
        fun line(skippedOn: java.time.LocalDate?) =
            routineSummary(1, 14, due, true, today = today, skippedOn = skippedOn).line
        assertEquals("Next 9 Jan", line(today))
        assertEquals("Next 7 Jan", line(today.minusDays(2)))
        assertEquals("Next 9 Jan", line(null))
    }

    @Test
    fun `an unusual several-times period says when it is next`() {
        val today = now.toLocalDate()
        val days = setOf(today.minusDays(8), today.minusDays(3))
        assertEquals("Next Mon", routineSummary(2, 10, RoutineStatus.Window(due = false, timesThisWindow = 2), false, days, today).line)
        assertEquals("Next today", routineSummary(2, 10, RoutineStatus.Window(due = true, timesThisWindow = 1), false, days, today).line)
    }

    @Test
    fun `done today reads as done and keeps the count`() {
        val today = now.toLocalDate()
        fun gym(done: Set<java.time.LocalDate>, count: Int) =
            routineSummary(4, 7, RoutineStatus.Window(due = count < 4, timesThisWindow = count), false, done, today)
        assertEquals("Done today, 1 of 4", gym(setOf(today), 1).laneState)
        assertEquals("Done today" to "4 of 4", gym(setOf(today), 4).let { it.label to it.aside })
        assertEquals("Due", gym(setOf(today.minusDays(1)), 1).laneState)
        assertEquals("1 of 4" to RoutineFlag.DUE, gym(setOf(today.minusDays(1)), 1).let { it.aside to it.flag })
        val weekly = routineSummary(1, 7, RoutineStatus.SinceLast(due = false, daysSinceLast = 0), false, setOf(today), today)
        assertEquals("Done today", weekly.laneState)
        val thrice = routineSummary(3, 1, RoutineStatus.Window(due = true, timesThisWindow = 1), false, setOf(today), today)
        assertEquals(RoutineFlag.DUE, thrice.flag)
    }

    @Test
    fun `the skip day is only reported while the skip holds`() {
        val skip = listOf("2026-12-21T09:00:00")
        assertEquals(java.time.LocalDate.parse("2026-12-21"), skippedOn(1, 7, skip, emptyList(), now))
        assertEquals(null, skippedOn(4, 7, skip, emptyList(), now))
        assertEquals(null, skippedOn(1, 7, listOf("junk"), emptyList(), now))
    }
}
