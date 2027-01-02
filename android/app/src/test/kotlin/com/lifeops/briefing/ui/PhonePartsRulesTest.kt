package com.lifeops.briefing.ui

import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.views.Status
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePartsRulesTest {
    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2027-01-01T09:00:00Z")
    private val day = 86_400_000L

    private fun task(id: String) = SyncTask(id, id, 3_600_000, earliestStartEpochMillis = 0)
    private fun whole(vararg parts: String) = parts.fold(task("w")) { whole, part -> whole.withPart(part) }
    private fun ready(id: String, tasks: List<SyncTask>) = canSwipeDone(id, tasks, now.toEpochMilli())

    @Test
    fun `a free open task can be swiped into Done`() {
        assertTrue(ready("a", listOf(task("a"))))
    }

    @Test
    fun `a blocked task cannot be swiped into Done`() {
        val waits = task("a").copy(dependenciesJson = """["b"]""")
        assertFalse(ready("a", listOf(waits, task("b"))))
        assertFalse(ready("a", listOf(task("a").copy(waitingOn = "the landlord"))))
        assertFalse(ready("w", listOf(whole("a"), task("a"))))
        val ordered = listOf(whole("a", "b").copy(partsInOrder = true), task("a"), task("b"))
        assertTrue(ready("a", ordered))
        assertFalse(ready("b", ordered))
    }

    @Test
    fun `a finished, unknown or not yet started task cannot be swiped`() {
        assertFalse(ready("a", listOf(task("a").copy(completed = true))))
        assertFalse(ready("gone", listOf(task("a"))))
        assertFalse(ready("", emptyList()))
        assertFalse(ready("a", listOf(task("a").copy(earliestStartEpochMillis = now.toEpochMilli() + 1))))
    }

    @Test
    fun `the board has every column, each part in one`() {
        val tasks = listOf(
            whole("blocked", "ready", "doing", "done"),
            task("blocked").copy(waitingOn = "x"), task("ready"),
            task("doing").copy(completedDurationMillis = 1), task("done").copy(completed = true), task("other"),
        )
        val board = partsBoard("w", tasks, Prefer.PRIORITY, now, zone).mapValues { column -> column.value.map { it.id } }
        assertEquals(Status.entries.toList(), board.keys.toList())
        assertEquals(listOf("blocked"), board[Status.BLOCKED])
        assertEquals(listOf("ready"), board[Status.READY])
        assertEquals(listOf("doing"), board[Status.DOING])
        assertEquals(listOf("done"), board[Status.DONE])
        assertTrue(partsBoard("gone", tasks, Prefer.PRIORITY, now, zone).values.all { it.isEmpty() })
    }

    @Test
    fun `next actions leave out what is blocked, done or not yet started`() {
        val tasks = listOf(
            whole("a", "blocked", "done", "later"), task("a"), task("blocked").copy(waitingOn = "x"),
            task("done").copy(completed = true),
            task("later").copy(earliestStartEpochMillis = now.toEpochMilli() + day),
        )
        assertEquals(listOf("a"), nextActions("w", tasks, Prefer.PRIORITY, now, zone).map { it.id })
    }

    @Test
    fun `the agenda holds the open dated parts, soonest day first`() {
        val tasks = listOf(
            whole("second", "first", "undated", "done"),
            task("second").copy(deadlineEpochMillis = now.toEpochMilli() + 2 * day),
            task("first").copy(deadlineEpochMillis = now.toEpochMilli() + day, waitingOn = "x"),
            task("undated"), task("done").copy(completed = true, deadlineEpochMillis = now.toEpochMilli()),
        )
        val agenda = partsAgenda("w", tasks, Prefer.PRIORITY, now, zone)
        assertEquals(listOf(listOf("first"), listOf("second")), agenda.map { group -> group.tasks.map { it.id } })
    }

    @Test
    fun `only open tasks with a part that exists lead to the screen`() {
        val tasks = listOf(
            whole("a"), task("a"), task("empty"), task("lost").withPart("gone"),
            task("over").withPart("a").copy(completed = true),
        )
        assertEquals(listOf("w"), wholesWithParts(tasks).map { it.id })
        val waits = listOf(task("v").copy(dependenciesJson = """["a"]"""), task("a"))
        assertEquals(listOf("v"), wholesWithParts(waits).map { it.id })
    }
}
