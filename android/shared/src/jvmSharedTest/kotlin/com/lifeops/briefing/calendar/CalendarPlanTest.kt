package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarPlanTest {
    private val zone = ZoneOffset.UTC
    private val hours = WorkHours(Duration.ofHours(8))
    private val monday = LocalDate.parse("2026-12-28")
    private val now = at("08:00")

    private fun at(time: String, day: Int = 28) = Instant.parse("2026-12-${day}T$time:00Z")
    private fun span(from: String, to: String, day: Int = 28) = TimeSpan(at(from, day), at(to, day))

    private fun task(
        id: String, minutes: Long, deadline: Instant? = null, pinned: List<TimeSpan> = emptyList(),
        recurrence: String? = null, dependencies: String = "[]", done: Boolean = false,
    ) = SyncTask(
        id, id, minutes * 60_000, earliestStartEpochMillis = now.toEpochMilli(), deadlineEpochMillis = deadline?.toEpochMilli(),
        pinnedBlocksJson = encodePins(pinned), recurrenceJson = recurrence, dependenciesJson = dependencies,
        completed = done,
    )

    private fun event(id: String, span: TimeSpan, busy: Boolean = true) = CalEvent(id, 1, id, span, busy = busy)

    private fun plan(tasks: List<SyncTask>, events: List<CalEvent> = emptyList(), through: LocalDate = monday.plusDays(3)) =
        calendarPlan(tasks, events, hours, now, through, zone)

    private fun blocks(plan: CalendarPlan, id: String) = plan.items.filter { it.task?.id == id }.map { it.span }

    @Test
    fun `a task goes around a busy event and splits`() {
        val result = plan(listOf(task("a", 180)), listOf(event("meeting", span("09:00", "10:00"))))
        assertEquals(listOf(span("08:00", "09:00"), span("10:00", "12:00")), blocks(result, "a"))
        assertTrue(result.unplaced.isEmpty())
    }

    @Test
    fun `a free event does not push tasks away`() {
        val result = plan(listOf(task("a", 120)), listOf(event("birthday", span("08:00", "20:00"), busy = false)))
        assertEquals(listOf(span("08:00", "10:00")), blocks(result, "a"))
    }

    @Test
    fun `work past the daily maximum carries to the next day`() {
        val result = plan(listOf(task("a", 600)))
        assertEquals(listOf(span("08:00", "16:00"), span("08:00", "10:00", 29)), blocks(result, "a"))
    }

    @Test
    fun `a locked time stays and counts as part of the work`() {
        val result = plan(listOf(task("a", 180, pinned = listOf(span("15:00", "16:00"))), task("b", 60)))
        assertEquals(listOf(span("08:00", "10:00"), span("15:00", "16:00")), blocks(result, "a"))
        assertEquals(listOf(span("10:00", "11:00")), blocks(result, "b"))
    }

    @Test
    fun `a wholly locked task is drawn only where it is locked`() {
        val result = plan(listOf(task("a", 60, pinned = listOf(span("08:00", "09:00"))), task("b", 60)))
        assertEquals(listOf(span("08:00", "09:00")), blocks(result, "a"))
        assertEquals(listOf(span("09:00", "10:00")), blocks(result, "b"))
        assertTrue(result.items.first { it.task?.id == "a" }.pinned)
    }

    @Test
    fun `a task waits for a locked one to end`() {
        val result = plan(listOf(
            task("first", 60, pinned = listOf(span("13:00", "14:00"))),
            task("then", 60, dependencies = "[\"first\"]"),
        ))
        assertEquals(listOf(span("14:00", "15:00")), blocks(result, "then"))
    }

    @Test
    fun `a task waiting on one finished a day earlier in the plan follows it`() {
        val result = plan(listOf(task("long", 540), task("then", 60, dependencies = "[\"long\"]")))
        assertEquals(listOf(span("09:00", "10:00", 29)), blocks(result, "then"))
    }

    @Test
    fun `a finished task stays where it was locked`() {
        val result = plan(listOf(task("a", 60, pinned = listOf(span("07:00", "08:00")), done = true)))
        assertEquals(listOf(true), result.items.map { it.done })
    }

    @Test
    fun `colour says how close to due the work ends`() {
        val result = plan(listOf(
            task("late", 60, deadline = at("08:30")),
            task("soon", 60, deadline = at("20:00")),
            task("fine", 60, deadline = at("20:00", 31)),
        ))
        fun urgency(id: String) = result.items.first { it.task?.id == id }.urgency
        assertEquals(Urgency.LATE, urgency("late"))
        assertEquals(Urgency.SOON, urgency("soon"))
        assertEquals(Urgency.ON_TIME, urgency("fine"))
    }

    @Test
    fun `a repeating task shows its later occurrences`() {
        val daily = task("run", 30, deadline = at("20:00"), recurrence = "{\"every\":1,\"unit\":\"day\"}")
        val items = plan(listOf(daily)).items
        assertEquals(listOf(false, true, true, true), items.take(4).map { it.preview })
        assertEquals(listOf(28, 29, 30, 31), items.take(4).map { it.span.start.atZone(zone).dayOfMonth })
        assertEquals(listOf("run", "run", "run", "run"), items.take(4).map { it.task!!.id })
    }

    @Test
    fun `what cannot fit is named`() {
        val result = calendarPlan(listOf(task("huge", 100_000)), emptyList(), hours, now, monday, zone)
        assertEquals(listOf("huge"), result.unplaced.map { it.id })
    }

    @Test
    fun `nothing locked leaves the planner's input as it was`() {
        val due = listOf(Due("a", Duration.ofHours(1), Instant.MAX))
        val busy = listOf(span("09:00", "10:00"))
        assertEquals(
            AroundPins(due, busy, Duration.ofHours(2)),
            aroundPins(due, listOf(task("a", 60)), busy, Duration.ofHours(2), monday, zone),
        )
    }

    @Test
    fun `locked time is busy and comes off the day's maximum`() {
        val tasks = listOf(task("a", 60, pinned = listOf(span("09:00", "10:00"))), task("b", 60))
        val due = listOf(Due("a", Duration.ofHours(1), Instant.MAX), Due("b", Duration.ofHours(1), Instant.MAX))
        val around = aroundPins(due, tasks, emptyList(), Duration.ofHours(3), monday, zone)
        assertEquals(listOf("b"), around.due.map { it.id })
        assertEquals(listOf(span("09:00", "10:00")), around.busy)
        assertEquals(Duration.ofHours(2), around.limit)
    }

    @Test
    fun `the day's plan lists locked times still ahead`() {
        val tasks = listOf(task("a", 60, pinned = listOf(span("07:00", "07:30"), span("15:00", "16:00"))))
        assertEquals(
            listOf("b" to span("09:00", "10:00"), "a" to span("15:00", "16:00")),
            withPins(listOf("b" to span("09:00", "10:00")), tasks, monday, now, zone),
        )
    }

    @Test
    fun `damaged pins are ignored`() {
        assertEquals(emptyList<TimeSpan>(), pins("nonsense"))
        assertEquals(emptyList<TimeSpan>(), pins("[{\"start\":10},{\"start\":20,\"end\":20},3]"))
    }

    @Test
    fun `today's schedule is the calendar's today`() {
        val tasks = listOf(
            task("a", 120, deadline = at("18:00")), task("b", 60, dependencies = "[\"a\"]"),
            task("c", 90, pinned = listOf(span("13:00", "13:30"))), task("done", 60, done = true),
        )
        val events = listOf(event("meeting", span("09:00", "10:00")))
        val calendar = plan(tasks, events).items
            .filter { it.task != null && !it.done && it.span.start < at("00:00", 29) }
            .map { it.task!!.id to it.span }
        val today = todayPlan(tasks, listOf(span("09:00", "10:00")), hours, now, zone)
        assertEquals(calendar.sortedBy { it.second.start }, today)
    }

    @Test
    fun `lingering work gets no time`() {
        val old = SyncTask("old", "old", 3_600_000, earliestStartEpochMillis = now.minus(Duration.ofDays(40)).toEpochMilli())
        assertEquals(emptyList<Pair<String, TimeSpan>>(), todayPlan(listOf(old), emptyList(), hours, now, zone))
    }

    // One free hour a day, 09:00 to 10:00.
    private val nine = LocalTime.of(9, 0)
    private val ten = LocalTime.of(10, 0)

    private fun urgent(id: String, minutes: Long, due: Instant, priority: Int = 0, dependencies: String = "[]") =
        task(id, minutes, due, dependencies = dependencies).copy(priority = priority)

    private fun hourADay(vararg tasks: SyncTask, through: LocalDate = monday.plusDays(3)) =
        planDays(tasks.toList(), emptyList(), hours, now, through, zone, from = nine, until = ten)

    private fun order(days: PlannedDays) = days.blocks.map { it.first }

    private val dueToday = urgent("today", 60, at("10:00"))
    private val important = urgent("important", 60, at("10:00", 31), priority = 1)

    @Test
    fun `a task due today goes ahead of a higher priority one that can wait`() {
        assertEquals(listOf("today", "important"), order(hourADay(dueToday, important)))
    }

    @Test
    fun `priority order stays when nothing would be late`() {
        val roomy = urgent("roomy", 60, at("10:00", 29))
        assertEquals(listOf("important", "roomy"), order(hourADay(roomy, important)))
    }

    @Test
    fun `a task that would be late either way stays where it is`() {
        val tooBig = urgent("big", 120, at("10:00"))
        assertEquals("important", order(hourADay(tooBig, important)).first())
    }

    @Test
    fun `a task is not saved at the expense of another deadline`() {
        val both = urgent("important", 60, at("10:00"), priority = 1)
        assertEquals(listOf("important", "today"), order(hourADay(dueToday, both)))
    }

    @Test
    fun `what a protected task waits for moves ahead with it`() {
        val first = task("first", 60)
        val then = urgent("then", 60, at("10:00", 29), dependencies = "[\"first\"]")
        val busier = urgent("important", 120, at("10:00", 31), priority = 1)
        assertEquals(listOf("first", "then", "important", "important"), order(hourADay(first, then, busier)))
    }

    @Test
    fun `today's plan protects a deadline that falls after today`() {
        val tomorrow = urgent("tomorrow", 120, at("10:00", 29))
        val plan = todayPlan(listOf(tomorrow, important), emptyList(), hours, now, zone, nine, ten)
        assertEquals(listOf("tomorrow"), plan.map { it.first })
    }

    @Test
    fun `the calendar shows the protected task on time`() {
        val result = calendarPlan(
            listOf(dueToday, important), emptyList(), hours, now, monday.plusDays(3), zone, nine, ten,
        )
        assertEquals(listOf(span("09:00", "10:00")), blocks(result, "today"))
        assertTrue(result.items.none { it.urgency == Urgency.LATE })
    }
}
