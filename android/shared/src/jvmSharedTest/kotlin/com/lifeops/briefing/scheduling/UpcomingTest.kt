package com.lifeops.briefing.scheduling

import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.NotableEvent
import com.lifeops.briefing.data.RemoteDue
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class UpcomingTest {
    private val zone = ZoneId.of("America/New_York")
    private val now = local("2027-01-01T09:00:00")
    private val millis = now.toEpochMilli()

    private fun local(at: String) = LocalDateTime.parse(at).atZone(zone).toInstant()
    private fun due(hours: Long) = millis + Duration.ofHours(hours).toMillis()
    private fun task(id: String, priority: Int = 0, deadline: Long? = null) = NextTask(id, id, null, priority, deadline)
    private fun event(title: String, date: String, priority: Int = 0) = NotableEvent(title, date, "Friday", null, priority)

    private fun names(rows: List<UpcomingRow>) = rows.map {
        when (it) {
            is UpcomingRow.Due -> it.task.title
            is UpcomingRow.Happening -> it.event.title
        }
    }

    // Four tasks due, a normal event and then an important one.
    private val tasks = (1..4).map { task("t$it", deadline = due(48L * it)) }
    private val events = listOf(event("Lunch", "2027-01-02"), event("Interview", "2027-01-05", priority = 1))

    private fun pick(rows: Int, of: List<NextTask> = tasks, at: List<NotableEvent> = events) =
        names(pickUpcoming(of, at, rows, millis))

    @Test
    fun `the scenario at each number of rows`() {
        assertEquals(emptyList<String>(), pick(0))
        assertEquals(listOf("Interview"), pick(1))
        assertEquals(listOf("Interview", "t1"), pick(2))
        assertEquals(listOf("Interview", "t1", "Lunch"), pick(3))
        assertEquals(listOf("Interview", "t1", "Lunch", "t2"), pick(4))
        assertEquals(6, pick(20).size)
    }

    @Test
    fun `only one kind fills the rows by itself`() {
        assertEquals(listOf("t1", "t2"), pick(2, at = emptyList()))
        assertEquals(listOf("Interview", "Lunch"), pick(2, of = emptyList()))
    }

    @Test
    fun `one row goes to an overdue or urgent task, and to the event on a tie`() {
        assertEquals(listOf("late"), pick(1, of = listOf(task("late", deadline = due(-1)))))
        assertEquals(listOf("soon"), pick(1, of = listOf(task("soon", deadline = due(2)))))
        assertEquals(listOf("Interview"), pick(1, of = listOf(task("high", priority = 1))))
        assertEquals(listOf("Lunch"), pick(1, of = listOf(task("plain")), at = listOf(events[0])))
    }

    @Test
    fun `an overdue task is not hidden by an important one`() {
        val mixed = listOf(task("asap", priority = 2), task("plain"), task("late", deadline = due(-5)))
        assertEquals(listOf("late", "Interview", "asap"), pick(3, of = mixed))
    }

    @Test
    fun `importance counts only within two weeks`() {
        val mixed = listOf(task("plain"), task("far", priority = 1, deadline = due(24L * 30)), task("near", priority = 1, deadline = due(72)))
        assertEquals(listOf("near", "plain", "far"), rankedTasks(mixed, millis).map { it.title })
    }

    @Test
    fun `equals keep their order`() {
        assertEquals(listOf("t1", "t2", "t3", "t4"), rankedTasks(tasks, millis).map { it.title })
        assertEquals(listOf("a", "c"), topKeepingOrder(listOf("a", "b", "c"), 2) { if (it == "b") 0 else 1 })
    }

    @Test
    fun `a ticked task keeps its row`() {
        val all = listOf(task("done"), task("high", priority = 1))
        assertEquals(listOf("done"), names(pickUpcoming(all, emptyList(), 1, millis, keep = setOf("done"))))
    }

    @Test
    fun `today's events come with the later ones, less those over`() {
        val today = listOf(TodayEvent("Standup", "2027-01-01T08:00:00"), TodayEvent("Dinner", "2027-01-01T18:00:00"))
        val known = listOf(CalendarEvent("Standup",
            TimeSpan(local("2027-01-01T08:00:00"), local("2027-01-01T08:30:00")), false, true))
        val on = stillOn(today, known, now, zone)
        assertEquals(listOf("Dinner"), on.map { it.title })
        assertEquals(listOf("Dinner", "Lunch", "Interview"),
            upcomingEvents(on, events, LocalDate.of(2027, 1, 1)).map { it.title })
    }

    @Test
    fun `an important event is kept past the limit`() {
        val days = (2..12).map { d ->
            val from = local("2027-01-%02dT10:00:00".format(d))
            CalendarEvent("e$d", TimeSpan(from, from.plusSeconds(3600)), false, true,
                tags = if (d == 12) listOf("big") else emptyList())
        }
        val coming = comingUp(days, now, zone, days = 14, priorityOf = { if ("big" in it.tags) 1 else 0 })
        assertEquals((2..8).map { "e$it" } + "e12", coming.map { it.title })
        assertEquals(1, coming.last().priority)
    }

    @Test
    fun `a tag on the phone's copy marks an event both have`() {
        val shown = listOf(TodayEvent("Dinner", "2027-01-01T18:00:00"))
        val phone = listOf(TodayEvent("Dinner", "2027-01-01T18:00:00", priority = 1))
        assertEquals(phone, mergeTodayEvents(shown, phone))
    }

    private fun stored(id: String, deadline: Long?, hours: Long = 1, done: Boolean = false) = SyncTask(
        id, id, Duration.ofHours(hours).toMillis(), earliestStartEpochMillis = 0,
        deadlineEpochMillis = deadline, completed = done,
    )

    private fun fit(spareHours: Long, needed: Long = 4) =
        Fit(Duration.ofHours(spareHours), Duration.ofHours(needed), overdue = false)

    @Test
    fun `counts take overdue first, then short, tight or due today`() {
        val tasks = listOf(
            stored("late", due(-1)), stored("short", due(100)), stored("tight", due(100)),
            stored("today", due(10)), stored("fine", due(100)), stored("done", due(-1), done = true),
            stored("someday", null),
        )
        // "late" is also short, and counts once.
        val verdicts = mapOf("late" to fit(-1), "short" to fit(-2), "tight" to fit(0), "fine" to fit(20),
            "today" to fit(20))
        assertEquals(DueBadges(overdue = 1, near = 3), dueBadges(tasks, verdicts, emptyList(), now, zone))
        assertEquals(DueBadges(), dueBadges(emptyList(), emptyMap(), emptyList(), now, zone))
    }

    @Test
    fun `counts include FlowSavvy's, less those copied here`() {
        val remote = listOf(
            RemoteDue("1", due(-1)), RemoteDue("2", due(10)), RemoteDue("3", due(100), atRisk = true),
            RemoteDue("4", due(100)), RemoteDue("5", due(-1)),
        )
        val copy = stored("flowsavvy:5", null).copy(sourceProvider = "flowsavvy", sourceId = "5")
        assertEquals(DueBadges(overdue = 1, near = 2), dueBadges(listOf(copy), emptyMap(), remote, now, zone))
    }

    @Test
    fun `the new fields survive being stored`() {
        val state = NextTasksState(tasks = listOf(task("a", priority = 2, deadline = 5)),
            remoteDue = listOf(RemoteDue("1", 7, atRisk = true)))
        assertEquals(state, NextTasksState.fromJson(state.toJson()))
    }
}
