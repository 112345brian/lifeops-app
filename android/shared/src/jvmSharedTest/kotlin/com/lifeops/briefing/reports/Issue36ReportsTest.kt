package com.lifeops.briefing.reports

import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class Issue36ReportsTest {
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
