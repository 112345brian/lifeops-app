package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.hourSets
import com.lifeops.briefing.scheduling.lockChange
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.ui.scheduledSpans
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerRulesTest {
    private val zone = ZoneOffset.UTC
    private val hours = WorkHours(Duration.ofHours(8))
    private val monday = LocalDate.parse("2026-12-28")
    private val now = at("08:00")
    private val habit = """{"every":2,"unit":"day","from":"done"}"""

    private fun at(time: String, day: Int = 28) = Instant.parse("2026-12-${day}T$time:00Z")

    private fun task(
        id: String, minutes: Long, due: Instant? = null, drop: Boolean = false, recurrence: String? = null,
    ) = SyncTask(
        id, id, minutes * 60_000, earliestStartEpochMillis = at("00:00", 20).toEpochMilli(),
        deadlineEpochMillis = due?.toEpochMilli(), dropIfMissed = drop, recurrenceJson = recurrence,
    )

    private fun plan(tasks: List<SyncTask>, at: Instant = now) =
        calendarPlan(tasks, emptyList(), hours, at, monday.plusDays(3), zone)

    private fun planned(tasks: List<SyncTask>) = plan(tasks).items.mapNotNull { it.task?.id }.distinct()

    @Test
    fun `an overdue one-off with auto-ignore gets no time from any reader`() {
        val tasks = listOf(task("old", 60, at("09:00", 27), drop = true), task("next", 60))
        assertEquals(listOf("next"), planned(tasks))
        assertEquals(listOf("next"), todayPlan(tasks, emptyList(), hours, now, zone).map { it.first })
    }

    @Test
    fun `one that cannot be finished on time is ignored, and takes no time from the rest`() {
        val tasks = listOf(task("skip", 120, at("09:00"), drop = true), task("next", 60, at("12:00")))
        assertEquals(listOf("next"), planned(tasks))
        assertEquals(listOf("next"), todayPlan(tasks, emptyList(), hours, now, zone).map { it.first })
        val verdicts = syncFits(tasks, hours, now, zone)
        assertTrue(!verdicts.getValue("skip").short && !verdicts.getValue("skip").tight)
    }

    @Test
    fun `a habit is never ignored`() {
        val tasks = listOf(task("stretch", 120, at("09:00"), drop = true, recurrence = habit))
        assertEquals(listOf("stretch"), planned(tasks))
        assertTrue(syncFits(tasks, hours, now, zone).getValue("stretch").short)
    }

    @Test
    fun `the plan is laid out again on a new day`() {
        for (lock in listOf(false, true)) {
            val standing = StandingPlan()
            val mine = hours.copy(sets = hourSets(lockChange(lock)))
            val tasks = listOf(task("a", 60))
            standing.calendar(tasks, emptyList(), mine, at("23:00", 27), monday, zone)
            val first = standing.calendar(tasks, emptyList(), mine, at("07:00"), monday, zone)
            assertEquals(listOf(at("08:00")), first.items.map { it.span.start })
            val next = standing.calendar(tasks, emptyList(), mine, at("10:00", 29), monday.plusDays(1), zone)
            // Locked: what had started stays where it was.
            assertEquals(listOf(if (lock) at("08:00") else at("10:00", 29)), next.items.map { it.span.start })
        }
    }

    @Test
    fun `the editor reads the standing plan`() {
        StandingPlan.shared.recalculate()
        val tasks = listOf(task("a", 60))
        StandingPlan.shared.calendar(tasks, emptyList(), hours, now, monday, zone)
        val spans = scheduledSpans("a", tasks, emptyList(), hours, at("08:30"), zone)
        assertEquals(listOf(TimeSpan(now, at("09:00"))), spans)
        StandingPlan.shared.recalculate()
    }

    @Test
    fun `an ignored overdue one-off is still marked, on today`() {
        val tasks = listOf(task("old", 60, at("09:00", 27), drop = true))
        val ignored = plan(tasks).ignored
        assertEquals(listOf("old"), ignored.map { it.id })
        assertEquals(mapOf(monday to ignored), ignoredByDay(ignored, now, zone))
    }

    @Test
    fun `the device's working day is read by the verdicts and the calendar`() {
        val mine = hours.copy(dayFrom = LocalTime.of(10, 0), dayUntil = LocalTime.of(11, 0))
        val tasks = listOf(task("a", 90, at("20:00")))
        assertTrue(syncFits(tasks, mine, now, zone).getValue("a").short)
        assertEquals(at("10:00"), calendarPlan(tasks, emptyList(), mine, now, monday, zone).items.first().span.start)
    }

    /** The Tasks screen reads busy time from now on, the calendar from the start of the day. */
    @Test
    fun `today's schedule and the calendar lay out the same blocks`() {
        val standing = StandingPlan()
        val meeting = CalEvent("m", 1, "m", TimeSpan(at("08:00"), at("09:00")))
        val tasks = listOf(task("a", 60), task("b", 60))
        val first = standing.calendar(tasks, listOf(meeting), hours, now, monday, zone)
        val today = standing.today(tasks, emptyList(), hours, at("09:30"), zone)
        val shown = first.items.filter { it.task != null && it.span.end > at("09:30") }.map { it.task!!.id to it.span }
        assertEquals(shown, today)
    }
}
