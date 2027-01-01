package com.lifeops.briefing.scheduling

import com.lifeops.briefing.ai.pressedTasks
import com.lifeops.briefing.calendar.calendarPlan
import com.lifeops.briefing.calendar.lateTasks
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaysOutTest {
    private val zone = ZoneOffset.UTC
    private val now = Instant.parse("2027-01-04T00:00:00Z")
    private val hours = WorkHours(Duration.ofHours(3))

    private fun at(text: String) = Instant.parse(text).toEpochMilli()

    private fun task(id: String, work: Long, due: String?, priority: Int = 0, from: Instant = now) = SyncTask(
        id, id.replaceFirstChar(Char::uppercase), work * 3_600_000, earliestStartEpochMillis = from.toEpochMilli(),
        deadlineEpochMillis = due?.let(::at), priority = priority,
    )

    private val essay = task("essay", 9, "2027-01-05T17:00:00Z")

    @Test
    fun `the first date that fits keeps the time of day`() {
        val date = firstFit(listOf(essay), "essay", hours, now, zone)!!
        assertEquals(LocalDate.parse("2027-01-06"), date)
        assertEquals(at("2027-01-06T17:00:00Z"), dueOn(essay, date, zone))
        assertEquals("Enough time, 0 min to spare".substringBefore(","),
            laterOutcome(listOf(essay), "essay", dueOn(essay, date, zone), hours, now, zone, emptyList())
                .let { if (it.startsWith("Tight")) "Enough time" else it.substringBefore(",") })
    }

    @Test
    fun `no date fits with no hours at all`() {
        assertEquals(null, firstFit(listOf(essay), "essay", WorkHours(Duration.ZERO), now, zone))
    }

    @Test
    fun `a later date says what it makes short`() {
        val tasks = listOf(task("a", 6, "2027-01-06T00:00:00Z"), task("b", 6, "2027-01-08T00:00:00Z"))
        val result = laterOutcome(tasks, "b", at("2027-01-06T00:00:00Z"), hours, now, zone, emptyList())
        assertTrue(result, result.startsWith("Short 6 h"))
    }

    @Test
    fun `dropping says what it frees and what is still short`() {
        assertEquals("Frees 9 h · Everything fits", dropOutcome(listOf(essay), "essay", hours, now, zone, emptyList()))
        val two = listOf(essay, task("other", 9, "2027-01-05T17:00:00Z"))
        assertEquals("Frees 9 h · Still short: 1", dropOutcome(two, "other", hours, now, zone, emptyList()))
    }

    @Test
    fun `more hours names the least daily max that is enough`() {
        // Monday and the Tuesday up to 17:00.
        assertEquals("4 h 30 min a day fits",
            hoursOutcome(Limit.DailyMax, listOf(essay), "essay", hours, now, zone, emptyList()))
        val huge = listOf(task("essay", 90, "2027-01-05T17:00:00Z"))
        assertEquals("Still short at 16 h a day",
            hoursOutcome(Limit.DailyMax, huge, "essay", hours, now, zone, emptyList()))
    }

    @Test
    fun `days off lifted says whether that is enough`() {
        val off = WorkHours(Duration.ofHours(8), daysOff = setOf(LocalDate.parse("2027-01-04")))
        assertEquals("Without days off: fits",
            hoursOutcome(Limit.DayOff, listOf(essay), "essay", off, now, zone, emptyList()))
    }

    @Test
    fun `the sweep holds overdue, short and lingering tasks and nothing else`() {
        val tasks = listOf(
            task("late", 1, "2027-01-03T00:00:00Z"), essay, task("fine", 1, "2027-03-01T00:00:00Z"),
            task("old", 1, null, from = now.minus(Duration.ofDays(40))), task("new", 1, null),
            task("done", 1, "2027-01-01T00:00:00Z").copy(completed = true),
        )
        val verdicts = syncFits(tasks, hours, now, zone)
        assertEquals(setOf("late", "essay", "old"), sweepTasks(tasks, verdicts, now).map { it.id }.toSet())
    }

    @Test
    fun `a task missed over a week ago is overdue but takes no hours`() {
        val old = task("old", 30, "2026-12-20T00:00:00Z")
        val verdicts = syncFits(listOf(old, essay), hours, now, zone)
        assertTrue(verdicts.getValue("old").overdue && verdicts.getValue("old").released)
        assertEquals(syncFits(listOf(essay), hours, now, zone).getValue("essay"), verdicts.getValue("essay"))
        assertFalse("old" in pressedTasks(listOf(old, essay), verdicts))
        assertEquals("Frees 9 h · Everything fits", dropOutcome(listOf(old, essay), "essay", hours, now, zone, emptyList()))
        // Six days ago is still being asked about, and still counted.
        val recent = task("old", 30, "2026-12-29T00:00:00Z")
        val counted = syncFits(listOf(recent, essay), hours, now, zone)
        assertFalse(counted.getValue("old").released)
        assertTrue(counted.getValue("essay").short)
        assertEquals(syncDayLoads(listOf(essay), hours, now, zone), syncDayLoads(listOf(old, essay), hours, now, zone))
    }

    @Test
    fun `what something waits for is counted however long ago it was due`() {
        val first = task("first", 30, "2026-12-20T00:00:00Z")
        val then = essay.copy(dependenciesJson = "[\"first\"]")
        val verdicts = syncFits(listOf(first, then), hours, now, zone)
        assertTrue(verdicts.getValue("first").overdue && verdicts.getValue("first").released)
        assertTrue(verdicts.getValue("essay").short)
    }

    @Test
    fun `the planner gives a long missed task no time but still lists it as late`() {
        val old = task("old", 3, "2026-12-20T00:00:00Z")
        val plan = calendarPlan(listOf(old, essay), emptyList(), hours, now, LocalDate.parse("2027-01-10"), zone)
        assertFalse(plan.blocks.any { it.first == "old" })
        assertTrue(plan.blocks.any { it.first == "essay" })
        assertTrue(lateTasks(plan).any { it.id == "old" })
    }

    @Test
    fun `lately missed tasks are asked about, newest first`() {
        val tasks = listOf(
            task("older", 1, "2026-12-30T00:00:00Z"), task("newer", 1, "2027-01-03T00:00:00Z"),
            task("long ago", 1, "2026-12-01T00:00:00Z"), task("done", 1, "2027-01-03T00:00:00Z").copy(completed = true),
            task("moves on", 1, "2027-01-03T00:00:00Z").copy(dropIfMissed = true), essay, task("undated", 1, null),
        )
        assertEquals(listOf("newer", "older"), missedTasks(tasks, now).map { it.id })
    }

    @Test
    fun `the week adds up what is due and what there is time for`() {
        val tasks = listOf(
            essay, task("late", 1, "2027-01-01T00:00:00Z"), task("midnight", 2, "2027-01-07T00:00:00Z"),
            task("next month", 5, "2027-02-01T00:00:00Z"), task("undated", 5, null),
        )
        val days = syncDayLoads(tasks, hours, now, zone)
        assertEquals("Next 7 days: 12 h due, 21 h free", weekLine(days))
        assertEquals(listOf(1L, 9L, 2L, 0L, 0L, 0L, 0L), days.map { it.due.toHours() })
        assertEquals(listOf(false, true, true, false, false, false, false), overBy(days))
    }

    @Test
    fun `what a due task waits for is owed with it`() {
        val tasks = listOf(task("first", 2, null), task("then", 1, "2027-01-05T00:00:00Z")
            .copy(dependenciesJson = "[\"first\"]"))
        assertEquals(3L, syncDayLoads(tasks, hours, now, zone).first().due.toHours())
    }
}
