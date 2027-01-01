package com.lifeops.briefing.scheduling

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class FeasibilityTest {
    private val now = Instant.parse("2026-12-26T12:00:00Z")
    private fun due(id: String, hours: Long, at: String) = Due(id, Duration.ofHours(hours), Instant.parse(at))
    private fun run(vararg tasks: Due) = fits(tasks.toList(), now, WorkHours(Duration.ofHours(3)), ZoneOffset.UTC)

    @Test
    fun `counts earlier work against a later deadline`() {
        val result = run(due("later", 4, "2026-12-28T00:00:00Z"), due("soon", 3, "2026-12-27T00:00:00Z"))
        assertEquals(Duration.ZERO, result.getValue("soon").spare)
        assertTrue(result.getValue("soon").tight)
        // Two days of 3 h minus 7 h of work.
        assertEquals(Duration.ofHours(-1), result.getValue("later").spare)
        assertTrue(result.getValue("later").short)
    }

    @Test
    fun `today only offers the time that is left`() {
        assertEquals(Duration.ZERO, run(due("a", 1, "2026-12-26T13:00:00Z")).getValue("a").spare)
    }

    @Test
    fun `plenty of time is neither short nor tight`() {
        val fit = run(due("a", 2, "2027-01-05T00:00:00Z")).getValue("a")
        assertFalse(fit.short)
        assertFalse(fit.tight)
    }

    @Test
    fun `work that cannot start yet only has the time from its start`() {
        val start = Instant.parse("2027-01-04T00:00:00Z")
        val fit = run(Due("a", Duration.ofHours(10), Instant.parse("2027-01-06T00:00:00Z"), start)).getValue("a")
        // Two days of 3 h, however much time there is before the start.
        assertEquals(Duration.ofHours(-4), fit.spare)
        assertEquals(2L, fit.lateDays)
        // Nothing else to move.
        assertEquals(null, fit.move)
    }

    @Test
    fun `work starting together after a later start is counted together`() {
        val start = Instant.parse("2027-01-04T00:00:00Z")
        fun task(id: String, deadline: String) = Due(id, Duration.ofHours(4), Instant.parse(deadline), start)
        val result = run(task("a", "2027-01-06T00:00:00Z"), task("b", "2027-01-06T00:00:00Z"),
            due("early", 3, "2026-12-30T00:00:00Z"))
        assertFalse(result.getValue("early").short)
        assertFalse(result.getValue("a").short)
        assertEquals(Duration.ofHours(-2), result.getValue("b").spare)
    }

    @Test
    fun `a later start does not spoil work that can be done before it`() {
        val result = run(Due("soon", Duration.ofHours(1), Instant.parse("2027-01-02T00:00:00Z"),
            Instant.parse("2027-01-01T23:00:00Z")), due("free", 6, "2027-01-03T00:00:00Z"))
        assertFalse(result.getValue("soon").short)
        assertFalse(result.getValue("free").short)
    }

    @Test
    fun `a start after the deadline is short by all of it`() {
        val fit = run(Due("a", Duration.ofHours(1), Instant.parse("2026-12-28T00:00:00Z"),
            Instant.parse("2026-12-30T00:00:00Z"))).getValue("a")
        assertEquals(Duration.ofHours(-1), fit.spare)
        assertEquals(3L, fit.lateDays)
    }

    @Test
    fun `days off and weekday hours change the time on offer`() {
        // The 26th is a Saturday, so the 28th is a Monday.
        val hours = WorkHours(Duration.ofHours(3), mapOf(DayOfWeek.SUNDAY to Duration.ZERO),
            setOf(LocalDate.parse("2026-12-28")))
        val fit = fits(listOf(due("a", 5, "2026-12-29T00:00:00Z")), now, hours, ZoneOffset.UTC).getValue("a")
        assertEquals(Duration.ofHours(-2), fit.spare)
        assertEquals(1L, fit.lateDays)
        assertEquals("Short 2 h", fit.label("a") { "Task" })
    }

    @Test
    fun `with no hours at all it is short but never late by a number`() {
        val fit = fits(listOf(due("a", 2, "2027-01-04T00:00:00Z")), now, WorkHours(Duration.ZERO), ZoneOffset.UTC).getValue("a")
        assertEquals(null, fit.lateDays)
        assertEquals("Short 2 h", fit.label("a") { "Task" })
    }

    @Test
    fun `the lowest priority task competing for the time is the one to move`() {
        fun task(id: String, priority: Int, at: String) =
            Due(id, Duration.ofHours(3), Instant.parse(at), priority = priority)
        val result = run(task("chore", 0, "2026-12-27T00:00:00Z"), task("exam", 2, "2026-12-28T00:00:00Z"),
            task("essay", 1, "2026-12-28T00:00:00Z"), task("unrelated", 0, "2027-02-01T00:00:00Z"))
        val short = result.values.first { it.short }
        assertEquals("chore", short.move)
        assertEquals("Short 3 h. Move Laundry", short.label("essay") { "Laundry" })
    }

    @Test
    fun `no task is named when moving it would leave time missing`() {
        // 9 h due tomorrow, 6 h on offer: the 15 minute task cannot make up 3 h.
        val call = Due("call", Duration.ofMinutes(15), Instant.parse("2026-12-26T00:00:00Z"))
        val essay = run(call, due("essay", 9, "2026-12-28T00:00:00Z")).getValue("essay")
        assertEquals(null, essay.move)
        assertEquals("Short ${essay.spare.words()}", essay.label("essay") { "Call the bank" })
    }

    @Test
    fun `a task big enough to close the gap is named, a higher priority one is not`() {
        fun task(id: String, hours: Long, priority: Int) =
            Due(id, Duration.ofHours(hours), Instant.parse("2026-12-28T00:00:00Z"), priority = priority)
        assertEquals("b", run(task("b", 3, 0), task("z", 6, 0)).getValue("z").move)
        assertEquals(null, run(task("b", 3, 2), task("z", 6, 0)).getValue("z").move)
    }

    @Test
    fun `what others wait for is not offered for moving`() {
        val soon = Instant.parse("2026-12-28T00:00:00Z")
        val result = run(Due("a", Duration.ofHours(3), soon), Due("b", Duration.ofHours(6), soon, after = listOf("a")))
        assertEquals(null, result.getValue("b").move)
    }

    @Test
    fun `stored hours come back and damage is left out`() {
        val hours = WorkHours(Duration.ofHours(3), mapOf(DayOfWeek.MONDAY to Duration.ofHours(1)),
            setOf(LocalDate.parse("2027-01-01")))
        assertEquals(hours, workHours(Duration.ofHours(3), hours.encode()))
        assertEquals(WorkHours(Duration.ofHours(3)), workHours(Duration.ofHours(3), null))
        assertEquals(WorkHours(Duration.ofHours(3)), workHours(Duration.ofHours(3), "9=60,1=x,;soon,"))
        assertEquals(emptyMap<DayOfWeek, Duration>(),
            hours.withDay(DayOfWeek.MONDAY, Duration.ofHours(3)).weekly)
    }

    @Test
    fun `the order favours priority or due dates as chosen`() {
        data class Row(val id: String, val priority: Int, val due: Long?, val done: Boolean = false)
        val rows = listOf(
            Row("undated high", 1, null), Row("plain soon", 0, 1), Row("high later", 1, 9),
            Row("asap", PRIORITY_ASAP, null), Row("done", PRIORITY_ASAP, 0, true),
        )
        fun order(prefer: Prefer) =
            rows.sortedWith(taskOrder<Row>(prefer, { it.done }, { it.priority }, { it.due })).map { it.id }
        assertEquals(listOf("asap", "high later", "undated high", "plain soon", "done"), order(Prefer.PRIORITY))
        assertEquals(listOf("asap", "plain soon", "high later", "undated high", "done"), order(Prefer.DEADLINES))
    }

    @Test
    fun `the preference is read from the synced settings`() {
        assertEquals(Prefer.PRIORITY, hourSets(emptyMap()).prefer)
        assertEquals(Prefer.DEADLINES, hourSets(preferChange(Prefer.DEADLINES)).prefer)
        assertEquals(Prefer.PRIORITY, hourSets(mapOf(PREFER_KEY to "nonsense")).prefer)
    }

    @Test
    fun `old work without a deadline lingers`() {
        val day = 24L * 60 * 60 * 1000
        assertTrue(isLingering(null, 0, false, 31 * day))
        assertFalse(isLingering(null, 0, false, 30 * day))
        assertFalse(isLingering(100 * day, 0, false, 31 * day))
        assertFalse(isLingering(null, 0, true, 31 * day))
    }

    @Test
    fun `a passed deadline is overdue`() {
        assertTrue(run(due("a", 1, "2026-12-25T00:00:00Z")).getValue("a").overdue)
        assertTrue(run().isEmpty())
    }
}
