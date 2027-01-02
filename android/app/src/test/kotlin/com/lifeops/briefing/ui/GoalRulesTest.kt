package com.lifeops.briefing.ui

import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.withPart
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoalRulesTest {
    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2027-01-01T09:00:00Z")
    private val day = 86_400_000L

    private fun task(id: String) = SyncTask(id, id, 3_600_000, earliestStartEpochMillis = 0)
    private fun whole(vararg parts: String) = parts.fold(task("w")) { whole, part -> whole.withPart(part) }
    private fun ready(id: String, tasks: List<SyncTask>) = canFinish(id, tasks, now.toEpochMilli())

    @Test
    fun `a free open task can be finished`() {
        assertTrue(ready("a", listOf(task("a"))))
    }

    @Test
    fun `a blocked task cannot be finished`() {
        val waits = task("a").copy(dependenciesJson = """["b"]""")
        assertFalse(ready("a", listOf(waits, task("b"))))
        assertFalse(ready("a", listOf(task("a").copy(waitingOn = "the landlord"))))
        assertFalse(ready("w", listOf(whole("a"), task("a"))))
        val ordered = listOf(whole("a", "b").copy(partsInOrder = true), task("a"), task("b"))
        assertTrue(ready("a", ordered))
        assertFalse(ready("b", ordered))
    }

    @Test
    fun `a finished, unknown or not yet started task cannot be finished`() {
        assertFalse(ready("a", listOf(task("a").copy(completed = true))))
        assertFalse(ready("gone", listOf(task("a"))))
        assertFalse(ready("", emptyList()))
        assertFalse(ready("a", listOf(task("a").copy(earliestStartEpochMillis = now.toEpochMilli() + 1))))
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
    fun `only open tasks with a part that exists are offered to the widget`() {
        val tasks = listOf(
            whole("a"), task("a"), task("empty"), task("lost").withPart("gone"),
            task("over").withPart("b").copy(completed = true), task("b"),
        )
        assertEquals(listOf("w"), wholesWithParts(tasks).map { it.id })
        val waits = listOf(task("v").copy(dependenciesJson = """["a"]"""), task("a"))
        // Waiting for a task does not make it a part.
        assertEquals(emptyList<String>(), wholesWithParts(waits).map { it.id })
    }

    @Test
    fun `a goal lists every step once as ready, blocked or done`() {
        val tasks = listOf(
            whole("deep", "done", "later"), task("deep").copy(dependenciesJson = """["under","done","gone"]"""),
            task("under"), task("done").copy(completed = true),
            task("later").copy(earliestStartEpochMillis = now.toEpochMilli() + day), task("other"),
        )
        val goal = goalOf("w", tasks, now.toEpochMilli())!!
        assertEquals(listOf("under"), goal.ready.map { it.id })
        assertEquals(listOf("deep", "later"), goal.blocked.map { it.id })
        assertEquals(listOf("done"), goal.done.map { it.id })
        assertEquals(4, goal.steps)
        assertEquals(4 * 3_600_000L, goal.leftMillis)
    }

    @Test
    fun `a goal with no steps, a finished one and a missing one`() {
        val alone = goalOf("a", listOf(task("a")), now.toEpochMilli())!!
        assertEquals(0, alone.steps)
        assertEquals(3_600_000L, alone.leftMillis)
        assertEquals(0L, goalOf("a", listOf(task("a").copy(completed = true)), now.toEpochMilli())!!.leftMillis)
        assertEquals(null, goalOf("gone", listOf(task("a")), now.toEpochMilli()))
        assertEquals(null, goalOf("", emptyList(), now.toEpochMilli()))
    }
}
