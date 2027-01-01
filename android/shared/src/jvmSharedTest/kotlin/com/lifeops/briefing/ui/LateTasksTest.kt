package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.calendarPlan
import com.lifeops.briefing.calendar.CalendarPlan
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.ignoredByDay
import com.lifeops.briefing.calendar.lateTasks
import com.lifeops.briefing.calendar.missesDeadline
import com.lifeops.briefing.calendar.postponed
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LateTasksTest {
    private val zone = ZoneOffset.UTC
    private val hours = WorkHours(Duration.ofHours(8))
    private val monday = LocalDate.parse("2026-12-28")
    private val now = at("08:00")

    private fun at(time: String, day: Int = 28) = Instant.parse("2026-12-${day}T$time:00Z")

    private fun task(id: String, minutes: Long, due: Instant? = null, drop: Boolean = false, done: Boolean = false) =
        SyncTask(
            id, id, minutes * 60_000, earliestStartEpochMillis = now.toEpochMilli(),
            deadlineEpochMillis = due?.toEpochMilli(), dropIfMissed = drop, completed = done,
        )

    private fun plan(tasks: List<SyncTask>) = calendarPlan(tasks, emptyList(), hours, now, monday.plusDays(3), zone)

    private class Settled(val plan: CalendarPlan, val ignored: List<SyncTask>)

    private fun settled(tasks: List<SyncTask>) = plan(tasks).let { Settled(it, it.ignored) }

    @Test
    fun `late and unplaced tasks are listed once each, by due date`() {
        val tasks = listOf(
            task("later", 120, at("09:30")), task("sooner", 120, at("09:00")), task("fine", 30),
            task("huge", 1_000_000), task("done", 60, at("07:00"), done = true),
        )
        assertEquals(listOf("sooner", "later", "huge"), lateTasks(plan(tasks)).map { it.id })
    }

    @Test
    fun `nothing late means nothing listed`() = assertEquals(emptyList<SyncTask>(), lateTasks(plan(listOf(task("a", 30)))))

    @Test
    fun `an auto-ignored task that cannot be on time is not scheduled and gives its time back`() {
        val result = settled(listOf(task("skip", 120, at("09:00"), drop = true), task("next", 60, at("12:00"))))
        assertEquals(listOf("skip"), result.ignored.map { it.id })
        assertTrue(result.plan.items.none { it.task?.id == "skip" })
        assertEquals(at("08:00"), result.plan.items.single().span.start)
        assertEquals(emptyList<SyncTask>(), lateTasks(result.plan))
    }

    @Test
    fun `only as many are ignored as it takes`() {
        // Either fits by 10:00, not both.
        val result = settled(listOf(task("a", 90, at("10:00"), drop = true), task("b", 90, at("10:00"), drop = true)))
        assertEquals(1, result.ignored.size)
        assertEquals(1, result.plan.items.mapNotNull { it.task?.id }.distinct().size)
    }

    @Test
    fun `auto-ignore does nothing without a due date or on a locked task`() {
        val locked = task("locked", 60, at("09:00"), drop = true)
            .copy(pinnedBlocksJson = encodePins(listOf(TimeSpan(at("10:00"), at("11:00")))))
        val result = settled(listOf(locked, task("huge", 1_000_000, drop = true)))
        assertEquals(emptyList<SyncTask>(), result.ignored)
    }

    @Test
    fun `an ignored repeat keeps its later occurrences`() {
        val daily = task("r", 120, at("09:00"), drop = true)
            .copy(recurrenceJson = """{"frequency":"DAILY","interval":1}""")
        val result = settled(listOf(daily))
        assertEquals(listOf("r"), result.ignored.map { it.id })
        assertTrue(result.plan.items.all { it.preview })
        assertEquals(plan(listOf(daily)).items.count { it.preview }, result.plan.items.size)
    }

    @Test
    fun `ignored tasks are chipped on their due day, then on today`() {
        val ahead = task("ahead", 60, at("09:00", 29), drop = true)
        val past = task("past", 60, at("07:00"), drop = true)
        // A passed one moves to today, so that it can still be opened.
        assertEquals(mapOf(monday.plusDays(1) to listOf(ahead), monday to listOf(past)), ignoredByDay(listOf(ahead, past), now, zone))
    }

    @Test
    fun `postponing moves the due date and keeps its time of day`() {
        val due = task("a", 60, at("17:30"))
        assertEquals(at("17:30", 30).toEpochMilli(), postponed(due, monday.plusDays(2), zone).deadlineEpochMillis)
        assertEquals(due.earliestStartEpochMillis, postponed(due, monday.plusDays(2), zone).earliestStartEpochMillis)
    }

    @Test
    fun `postponing a task without a due date moves when it can start`() {
        val moved = postponed(task("a", 60), monday.plusDays(2), zone)
        assertEquals(null, moved.deadlineEpochMillis)
        assertEquals(at("00:00", 30).toEpochMilli(), moved.earliestStartEpochMillis)
    }

    @Test
    fun `a change that cannot be met is told apart`() {
        val tasks = listOf(task("a", 120, at("20:00", 30)))
        assertTrue(!missesDeadline(tasks, tasks[0].copy(deadlineEpochMillis = at("23:59").toEpochMilli()), ::plan))
        assertTrue(missesDeadline(tasks, tasks[0].copy(deadlineEpochMillis = at("09:00").toEpochMilli()), ::plan))
    }
}
