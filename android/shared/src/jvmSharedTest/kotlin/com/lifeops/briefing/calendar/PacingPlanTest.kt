package com.lifeops.briefing.calendar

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

class PacingPlanTest {
    private val hours = WorkHours(Duration.ofHours(8))
    private val now = Instant.parse("2027-01-01T08:00:00Z")
    private fun day(n: Int) = LocalDate.parse("2027-01-%02d".format(n))

    /** Owed by the end of [due]. */
    private fun task(
        id: String, h: Long, due: Int?, priority: Int = 0, from: Int = 1, dependencies: String = "[]",
    ) = SyncTask(
        id, id, h * 3_600_000, priority = priority, dependenciesJson = dependencies,
        earliestStartEpochMillis = Instant.parse("2027-01-%02dT08:00:00Z".format(from)).toEpochMilli(),
        deadlineEpochMillis = due?.let { day(it).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() },
    )

    private fun plan(vararg tasks: SyncTask, through: Int = 31, kept: List<Pair<String, TimeSpan>> = emptyList()) =
        planDays(tasks.toList(), emptyList(), hours, now, day(through), ZoneOffset.UTC, kept = kept)

    private fun PlannedDays.perDay(id: String): Map<LocalDate, Duration> = blocks.filter { it.first == id }
        .groupBy { it.second.start.atZone(ZoneOffset.UTC).toLocalDate() }
        .mapValues { (_, all) -> all.fold(Duration.ZERO) { sum, it -> sum + it.second.duration } }

    @Test
    fun aLongTaskIsSpreadAndDoneBeforeItIsDue() {
        val days = plan(task("essay", 30, 22)).perDay("essay")
        assertTrue(days.values.all { it <= Duration.ofMinutes(105) })
        assertEquals(Duration.ofHours(30), days.values.fold(Duration.ZERO, Duration::plus))
        assertTrue(days.keys.max() <= day(19))
        assertTrue(days.keys.max() >= day(17))
    }

    @Test
    fun todaysShareIsTheSameWhateverSpanIsPlanned() {
        assertEquals(Duration.ofMinutes(105), plan(task("essay", 30, 22), through = 1).perDay("essay")[day(1)])
    }

    @Test
    fun shortAndUndatedTasksAreNotPaced() {
        assertEquals(Duration.ofHours(4), plan(task("form", 4, 22)).perDay("form")[day(1)])
        assertEquals(Duration.ofHours(8), plan(task("someday", 30, null)).perDay("someday")[day(1)])
    }

    @Test
    fun timeKeptTodayCountsAgainstTodaysShare() {
        val kept = "essay" to TimeSpan(Instant.parse("2027-01-01T08:00:00Z"), Instant.parse("2027-01-01T09:00:00Z"))
        val days = plan(task("essay", 30, 22), kept = listOf(kept)).perDay("essay")
        assertTrue(days.getValue(day(1)) <= Duration.ofMinutes(105))
    }

    @Test
    fun theCapGoesWhenItWouldMakeTheTaskLate() {
        // Something more pressing takes every day from the third on.
        val essay = task("essay", 12, 11)
        val rush = task("rush", 72, 11, priority = 1, from = 3).copy(wholeBlock = false, estimateGuessed = true)
        val result = plan(essay, rush)
        assertEquals(Duration.ZERO, result.left.getValue("essay"))
        assertTrue(result.finished.getValue("essay") <= Instant.ofEpochMilli(essay.deadlineEpochMillis!!))
    }

    @Test
    fun whatWaitsForAPacedTaskDoesNotStartFirst() {
        val result = plan(task("essay", 30, 22), task("send", 1, null, dependencies = "[\"essay\"]"))
        val sent = result.blocks.single { it.first == "send" }.second
        assertTrue(sent.start >= result.finished.getValue("essay"))
    }
}
