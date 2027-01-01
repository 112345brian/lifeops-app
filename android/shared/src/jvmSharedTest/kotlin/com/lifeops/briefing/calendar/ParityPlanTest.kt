package com.lifeops.briefing.calendar

import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.bufferChange
import com.lifeops.briefing.scheduling.hourSets
import com.lifeops.briefing.scheduling.lockChange
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.completedWithRepeat
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParityPlanTest {
    private val zone = ZoneOffset.UTC
    private val hours = WorkHours(Duration.ofHours(8))
    private val monday = LocalDate.parse("2026-12-28")
    private val now = at("08:00")
    private val daily = """{"every":1,"unit":"day"}"""
    private val habit = """{"every":2,"unit":"day","from":"done"}"""

    private fun at(time: String, day: Int = 28) = Instant.parse("2026-12-${day}T$time:00Z")
    private fun span(from: String, to: String, day: Int = 28) = TimeSpan(at(from, day), at(to, day))

    private fun task(
        id: String, minutes: Long, deadline: Instant? = null, recurrence: String? = null, priority: Int = 0,
        list: String? = null, earliest: Instant = at("00:00", 20), dependencies: String = "[]",
    ) = SyncTask(
        id, id, minutes * 60_000, earliestStartEpochMillis = earliest.toEpochMilli(),
        deadlineEpochMillis = deadline?.toEpochMilli(), recurrenceJson = recurrence, priority = priority,
        listName = list, dependenciesJson = dependencies,
    )

    private fun plan(tasks: List<SyncTask>, at: Instant = now, h: WorkHours = hours) =
        calendarPlan(tasks, emptyList(), h, at, monday.plusDays(3), zone)

    private fun starts(plan: CalendarPlan, id: String) = plan.items.filter { it.task?.id == id }.map { it.span.start }

    private fun locked(on: Boolean) = hours.copy(sets = hourSets(lockChange(on)))

    // Replanning

    @Test
    fun `time passing alone moves nothing`() {
        val standing = StandingPlan()
        val tasks = listOf(task("a", 60), task("b", 60))
        val first = standing.calendar(tasks, emptyList(), hours, now, monday, zone)
        val later = standing.calendar(tasks, emptyList(), hours, at("09:30"), monday, zone)
        assertEquals(first.items.map { it.span }, later.items.map { it.span })
    }

    @Test
    fun `a change replans from now and drops past blocks unless locked`() {
        for (lock in listOf(false, true)) {
            val standing = StandingPlan()
            standing.calendar(listOf(task("a", 60)), emptyList(), locked(lock), now, monday, zone)
            val after = standing.calendar(
                listOf(task("a", 60), task("b", 30, priority = 2)), emptyList(), locked(lock), at("08:30"), monday, zone,
            )
            assertEquals(listOf(if (lock) at("08:00") else at("09:00")), starts(after, "a"))
            assertEquals(listOf(if (lock) at("09:00") else at("08:30")), starts(after, "b"))
        }
    }

    @Test
    fun `recalculate lets go of locked started blocks`() {
        val standing = StandingPlan()
        val tasks = listOf(task("a", 60))
        standing.calendar(tasks, emptyList(), locked(true), now, monday, zone)
        standing.recalculate()
        assertEquals(listOf(at("12:00")), starts(standing.calendar(tasks, emptyList(), locked(true), at("12:00"), monday, zone), "a"))
    }

    @Test
    fun `screens still loading do not replan`() {
        val standing = StandingPlan()
        val mine = hours.copy(sets = HourSets(estimateMinutes = 30))
        val tasks = listOf(task("a", 60))
        val event = listOf(CalEvent("m", 1, "m", span("15:00", "16:00")))
        standing.calendar(tasks, event, mine, now, monday, zone)
        standing.calendar(emptyList(), emptyList(), hours, at("10:00"), monday, zone)
        standing.calendar(tasks, emptyList(), hours, at("10:00"), monday, zone)
        standing.calendar(tasks, emptyList(), mine, at("10:00"), monday, zone)
        val again = standing.calendar(tasks, event, mine, at("10:00"), monday, zone)
        assertEquals(listOf(now), starts(again, "a"))
    }

    @Test
    fun `today's schedule stands with the calendar`() {
        val standing = StandingPlan()
        val tasks = listOf(task("a", 60), task("b", 60))
        standing.calendar(tasks, emptyList(), hours, now, monday, zone)
        val today = standing.today(tasks, emptyList(), hours, at("09:30"), zone)
        assertEquals(listOf("b" to span("09:00", "10:00")), today)
    }

    // Repeats

    @Test
    fun `missed fixed repeats are ignored and do not pile up`() {
        val missed = task("run", 30, deadline = at("20:00", 23), recurrence = daily)
        val result = plan(listOf(missed))
        val today = result.items.filter { it.span.start < at("00:00", 29) }
        assertEquals(1, today.size)
        assertTrue(today.single().preview)
        assertTrue(result.unplaced.isEmpty())
        val verdict = syncFits(listOf(missed), hours, now, zone).getValue("run")
        assertTrue(verdict.overdue)
    }

    @Test
    fun `auto-ignore can be turned off for a repeat`() {
        val kept = task("run", 30, deadline = at("20:00", 23), recurrence = """{"every":1,"unit":"day","keep":true}""")
        assertTrue(Recurrence.parse(kept.recurrenceJson)!!.keepMissed)
        assertEquals(kept.recurrenceJson?.contains("keep"), Recurrence.parse(kept.recurrenceJson)!!.toJson().contains("keep"))
        // The missed one and today's.
        assertEquals(2, plan(listOf(kept)).items.count { it.span.start < at("00:00", 29) })
    }

    @Test
    fun `a missed habit stays owed and shows no guessed dates`() {
        val missed = task("stretch", 30, deadline = at("20:00", 23), recurrence = habit)
        val result = plan(listOf(missed))
        assertEquals(1, result.items.size)
        assertFalse(result.items.single().preview)
        assertEquals(Urgency.LATE, result.items.single().urgency)
        assertTrue(syncFits(listOf(missed), hours, now, zone).getValue("stretch").overdue)
    }

    /** rollMissed asks for the next of an unfinished task: a habit has none until done. */
    @Test
    fun `a miss never starts a habit's next countdown`() {
        val missed = task("stretch", 30, deadline = at("20:00", 23), recurrence = habit).copy(dropIfMissed = true)
        assertNull(nextInstance(missed, now.toEpochMilli(), zone))
        val done = completedWithRepeat(listOf(missed), "stretch", true, now.toEpochMilli(), zone)
        assertEquals(at("20:00", 30).toEpochMilli(), done.single { !it.completed }.deadlineEpochMillis)
    }

    @Test
    fun `today's schedule names a repeat by the task that exists`() {
        val tasks = listOf(task("run", 30, deadline = at("20:00", 23), recurrence = daily))
        assertEquals(listOf("run"), todayPlan(tasks, emptyList(), hours, now, zone).map { it.first })
    }

    @Test
    fun `a fixed repeat keeps its clock time, across a clock change`() {
        val york = java.time.ZoneId.of("America/New_York")
        fun on(day: Int, hour: Int) = java.time.LocalDateTime.of(2027, 3, day, hour, 0).atZone(york).toInstant()
        for (due in listOf(on(8, 20), null)) {
            val fixed = task("gym", 60, deadline = due, recurrence = """{"every":1,"unit":"week"}""")
                .copy(pinnedBlocksJson = encodePins(listOf(TimeSpan(on(8, 9), on(8, 10)))))
            val next = nextInstance(fixed, on(8, 11).toEpochMilli(), york)!!
            assertEquals(listOf(TimeSpan(on(15, 9), on(15, 10))), next.pinned)
        }
    }

    @Test
    fun `a lock on part of a repeat's work is not repeated`() {
        val moved = task("essay", 120, deadline = at("20:00"), recurrence = daily)
            .copy(pinnedBlocksJson = encodePins(listOf(span("09:00", "10:00"))))
        assertTrue(nextInstance(moved, at("11:00").toEpochMilli(), zone)!!.pinned.isEmpty())
    }

    @Test
    fun `later fixed occurrences are drawn at their time`() {
        val fixed = task("gym", 60, deadline = at("20:00", 23), recurrence = daily)
            .copy(pinnedBlocksJson = encodePins(listOf(span("17:00", "18:00", 23))))
        val items = plan(listOf(fixed)).items
        val today = items.filter { it.span == span("17:00", "18:00") }
        assertEquals(listOf(true), today.map { it.preview && it.pinned })
        assertEquals(listOf("gym" to span("17:00", "18:00")), todayPlan(listOf(fixed), emptyList(), hours, now, zone))
    }

    // Undated and Inbox

    @Test
    fun `an old undated task is still planned, after dated ones`() {
        val old = task("old", 60, earliest = now.minus(Duration.ofDays(40)))
        val result = plan(listOf(old, task("due", 60, deadline = at("20:00", 30))))
        assertEquals(listOf(at("09:00")), starts(result, "old"))
    }

    @Test
    fun `inbox tasks are never scheduled`() {
        val inbox = task("idea", 60, deadline = at("20:00"), list = "Inbox")
        val result = plan(listOf(inbox))
        assertTrue(result.items.isEmpty() && result.unplaced.isEmpty())
        assertTrue(syncFits(listOf(inbox), hours, now, zone).isEmpty())
    }

    // Verdicts

    @Test
    fun `a task made late by priority order says so`() {
        val tasks = listOf(
            task("soon", 120, deadline = at("11:00")),
            task("important", 120, deadline = at("20:00", 31), priority = 1),
        )
        val verdict = syncFits(tasks, hours, now, zone).getValue("soon")
        assertTrue(verdict.short)
        assertEquals(Duration.ofMinutes(-60), verdict.spare)
        assertFalse(syncFits(tasks, hours, now, zone).getValue("important").short)
    }

    @Test
    fun `in the evening the verdict says late when the plan goes to tomorrow`() {
        val tasks = listOf(task("a", 120, deadline = at("23:59")))
        val verdict = syncFits(tasks, hours, at("21:00"), zone).getValue("a")
        assertTrue(verdict.short)
        assertEquals(1L, verdict.lateDays)
    }

    @Test
    fun `what a late task waits behind is late with it`() {
        val tasks = listOf(
            task("first", 60),
            task("then", 60, deadline = at("09:00"), dependencies = "[\"first\"]"),
        )
        val verdicts = syncFits(tasks, hours, now, zone)
        assertTrue(verdicts.getValue("first").short && verdicts.getValue("then").short)
    }

    // Buffer days

    @Test
    fun `buffer days set when a task turns orange`() {
        val tasks = listOf(task("a", 60, deadline = at("20:00", 30)))
        fun urgency(days: Int?) = plan(
            tasks, h = if (days == null) hours else hours.copy(sets = hourSets(bufferChange(days))),
        ).items.single().urgency
        assertEquals(1, hours.sets.bufferDays)
        assertEquals(Urgency.ON_TIME, urgency(null))
        assertEquals(Urgency.SOON, urgency(3))
        assertEquals(Urgency.ON_TIME, urgency(0))
        assertFalse(hours.sets.lockStarted)
    }
}
