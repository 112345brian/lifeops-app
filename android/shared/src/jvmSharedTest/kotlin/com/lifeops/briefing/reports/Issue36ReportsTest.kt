package com.lifeops.briefing.reports

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.withPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class Issue36ReportsTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2027, 1, 14)
    private fun at(text: String) = Instant.parse("${text}T12:00:00Z").toEpochMilli()
    private val minute = 60_000L

    private fun task(id: String, minutes: Long = 60, done: Boolean = false, made: String? = null, finished: String? = null) =
        SyncTask(
            id, id, minutes * minute, earliestStartEpochMillis = 0, completed = done,
            createdAtEpochMillis = made?.let(::at), completedAtEpochMillis = finished?.let(::at),
        )

    @Test
    fun `a part of two wholes counts once in the total`() {
        val tasks = listOf(
            task("a").withPart("shared"),
            task("b").withPart("shared").copy(noOwnWork = true),
            task("shared", 30, done = true).copy(completedDurationMillis = 20 * minute),
        )
        val rows = progress(tasks)
        assertEquals(listOf("a", "b"), rows.map { it.whole.id })
        assertEquals(1, rows[0].done)
        val all = totals(listedTasks(rows))
        assertEquals(WorkTotals(3, 1, 90 * minute, 20 * minute), all)
    }

    @Test
    fun `an unknown finish date is unknown everywhere`() {
        val tasks = listOf(
            task("dated", done = true, made = "2027-01-04", finished = "2027-01-12"),
            task("old", done = true),
            task("open", made = "2027-01-13"),
        )
        val weeks = throughput(tasks, today, zone, weeks = 2)
        assertEquals(listOf(0, 1), weeks.weeks.map { it.finished.size })
        assertEquals(listOf("old"), weeks.unknown.map { it.id })

        val burn = burnUp(tasks, today, zone, weeks = 2)
        assertEquals(listOf(2, 3), burn.points.map { it.scope })
        assertEquals(listOf(0, 1), burn.points.map { it.done })
        assertEquals(listOf("old"), burn.doneUnknown.map { it.id })
        assertEquals(listOf("old"), burn.madeUnknown.map { it.id })

        val lead = leadTimes(tasks, zone)
        assertEquals(listOf(8L, null), lead.map { it.days })
        assertEquals(8.0, medianDays(lead)!!, 0.0)
        assertNull(medianDays(lead.filter { it.days == null }))
    }

    @Test
    fun `the worklog adds up to the time spent and can be edited`() {
        val logged = task("t").copy(
            completedDurationMillis = 5 * minute,
            spentJson = """{"timer:${at("2027-01-10")}":600000,"log:${at("2027-01-11")}:ab":1200000}""",
        )
        val sessions = worklog(listOf(logged))
        assertEquals(logged.spentDurationMillis, sessions.sumOf { it.millis })
        assertEquals(listOf("logged", "timer", "earlier"), sessions.map(::sessionKind))
        assertEquals("unknown", sessionWhen(sessions.last(), zone))

        val entry = sessions.first().entry!!
        assertEquals(20 * minute, logged.withSession(entry, 5 * minute).spentDurationMillis)
        val without = logged.withSession(entry, 0)
        assertEquals(2, worklog(listOf(without)).size)
        assertEquals(logged, logged.withSession("log:0:none", minute))
    }

    @Test
    fun `csv has a header and guards formulas`() {
        val sessions = listOf(Session("local:1", "=1+1", "log:${at("2027-01-11")}:a", at("2027-01-11"), 2 * minute))
        assertEquals(
            "when,task,minutes,kind,task id\r\n2027-01-11 12:00,'=1+1,2,logged,local:1\r\n",
            worklogCsv(sessions, zone),
        )
    }

    @Test
    fun `asks once after input comes back from a long gap`() {
        val timers = mapOf("t" to 0L)
        val first = idleStep(IdleState(), 60 * minute, 0, timers)
        val still = idleStep(first, 90 * minute, 30 * minute, timers)
        assertNull(still.awaySince)
        val back = idleStep(still, 91 * minute, 0, timers)
        assertEquals(60 * minute, back.awaySince)
        assertEquals(back.awaySince, idleStep(back, 92 * minute, 0, timers).awaySince)
        assertEquals(mapOf("t" to 60L), minutesUntil(back.awaySince!!, timers))
    }

    @Test
    fun `nothing to ask with a short gap, no timer or no reading`() {
        val first = idleStep(IdleState(), minute, 0, mapOf("t" to 0L))
        assertNull(idleStep(first, 6 * minute, 0, mapOf("t" to 0L)).awaySince)
        assertNull(idleStep(first, 60 * minute, 0, emptyMap()).awaySince)
        assertNull(idleStep(first, 60 * minute, null, mapOf("t" to 0L)).awaySince)
        // Started after the user left.
        assertEquals(emptyMap<String, Long>(), minutesUntil(minute, mapOf("t" to 2 * minute)))
    }
}
