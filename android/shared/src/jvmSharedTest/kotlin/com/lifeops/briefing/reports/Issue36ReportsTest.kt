package com.lifeops.briefing.reports

import java.time.ZoneOffset

import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class Issue36ReportsTest {
    private val zone = ZoneOffset.UTC
    private fun at(text: String) = Instant.parse("${text}T12:00:00Z").toEpochMilli()
    private val minute = 60_000L

    private fun task(id: String, minutes: Long = 60, done: Boolean = false, finished: String? = null) =
        SyncTask(
            id, id, minutes * minute, earliestStartEpochMillis = 0, completed = done,
            completedAtEpochMillis = finished?.let(::at),
        )

    @Test
    fun `finished tasks with time are listed once, newest finish first, and totalled`() {
        val tasks = listOf(
            task("old", done = true).copy(completedDurationMillis = 5 * minute),
            task("new", 30, done = true, finished = "2027-01-12").copy(completedDurationMillis = 20 * minute),
            task("untimed", done = true),
            task("open").copy(completedDurationMillis = minute),
        )
        val listed = estimateVsSpent(tasks + tasks)
        assertEquals(listOf("new", "old"), listed.map { it.id })
        assertEquals(WorkTotals(2, 2, 90 * minute, 25 * minute), totals(listed + listed))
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
