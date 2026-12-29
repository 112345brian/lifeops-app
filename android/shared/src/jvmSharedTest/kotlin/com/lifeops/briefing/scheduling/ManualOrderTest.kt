package com.lifeops.briefing.scheduling

import com.lifeops.briefing.ai.judgePrompt
import com.lifeops.briefing.calendar.todayPlan
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.decodeTask
import com.lifeops.briefing.sync.encode
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.tasks.todayTasks
import com.lifeops.briefing.ui.ListRow
import com.lifeops.briefing.ui.Drop
import com.lifeops.briefing.ui.dropOf
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class ManualOrderTest {
    private val now = Instant.parse("2027-01-04T09:00:00Z")
    private val hours = WorkHours(Duration.ofHours(8))
    private val day = 86_400_000L

    private fun task(id: String, due: Int? = null, priority: Int = 0, done: Boolean = false, placed: String? = null) =
        SyncTask(id, id, 3_600_000, earliestStartEpochMillis = now.toEpochMilli(),
            deadlineEpochMillis = due?.let { now.toEpochMilli() + it * day }, priority = priority, completed = done,
            placedAfter = placed)

    private fun order(tasks: List<SyncTask>) =
        inTaskOrder(tasks, syncFits(tasks, hours, now, ZoneOffset.UTC)).map { it.id }

    /** Drags [moved] so that it ends up between [above] and [below], as the list shows it. */
    private fun List<SyncTask>.drag(moved: String, above: String?, below: String?, priority: Int = 0): List<SyncTask> {
        val byId = associateBy { it.id }
        val listed = order(this).map(byId::getValue).filter { !it.completed }
            .sortedByDescending { listGroup(it.priority) }
        val changes = moveChanges(listed, moved, above, below, priority)
        return map { changes[it.id]?.invoke(it) ?: it }
    }

    private val four = listOf(task("a", 1), task("b", 2), task("c", 3), task("d", 4))

    @Test fun `tasks never moved are in the automatic order`() {
        assertEquals(listOf("a", "b", "c", "d"), order(four.shuffled()))
    }

    @Test fun `a task moved to the top beats overdue and ASAP`() {
        val tasks = listOf(task("late", -1), task("soon", 1), task("later", 5)).drag("later", null, "late")
        assertEquals(listOf("later", "late", "soon"), order(tasks))
    }

    @Test fun `only the moved task is stored`() {
        assertEquals(listOf("c"), four.drag("c", "a", "b").filter { it.placedAfter != null }.map { it.id })
        assertEquals(listOf("a", "c", "b", "d"), order(four.drag("c", "a", "b")))
    }

    @Test fun `it moves up as what is above it gets done, and new urgent work goes over it`() {
        val moved = four.drag("a", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), order(moved))
        val later = moved.map { if (it.id == "c") it.copy(completed = true) else it } + task("new", -1)
        assertEquals(listOf("new", "b", "a", "d", "c"), order(later))
        val alone = moved.map { if (it.id == "b" || it.id == "c") it.copy(completed = true) else it }
        assertEquals(listOf("a", "d"), order(alone).take(2))
    }

    @Test fun `a second move to the top goes over the first`() {
        val tasks = four.drag("c", null, "a").drag("d", null, "c")
        assertEquals(listOf("d", "c", "a", "b"), order(tasks))
        assertEquals(listOf("c", "d", "a", "b"), order(tasks.drag("c", null, "d")))
    }

    @Test fun `two devices that each put one under the other still list both`() {
        val tasks = listOf(task("a", 1, placed = """["b"]"""), task("b", 2, placed = """["a"]"""), task("c", 3))
        assertEquals(setOf("a", "b", "c"), order(tasks).toSet())
        assertEquals(order(tasks), order(tasks.reversed()))
    }

    @Test fun `a damaged place is as if never moved`() {
        assertEquals(listOf("a", "b"), order(listOf(task("a", 1), task("b", 2, placed = "[oops"))))
    }

    @Test fun `dropping under another heading takes its priority`() {
        val tasks = listOf(task("urgent", 9, priority = 2), task("a", 1), task("b", 2)).drag("b", null, "urgent", priority = 2)
        assertEquals(2, tasks.first { it.id == "b" }.priority)
        assertEquals(listOf("b", "urgent", "a"), order(tasks))
    }

    @Test fun `the top of a lower heading stays under the higher one`() {
        val tasks = listOf(task("urgent", 9, priority = 2), task("a", 1), task("b", 2)).drag("b", "urgent", "a")
        assertEquals(listOf("urgent", "b", "a"), order(tasks))
    }

    @Test fun `the day is planned in the moved order`() {
        val tasks = four.drag("d", null, "a")
        val plan = todayPlan(tasks, emptyList(), hours, now, ZoneOffset.UTC)
        assertEquals(listOf("d", "a", "b", "c"), plan.map { it.first })
    }

    @Test fun `today's list keeps a moved task over FlowSavvy's`() {
        val theirs = NextTasksState(listOf(NextTask("7", "Theirs", null)))
        val tasks = four.drag("b", null, "a")
        assertEquals(listOf("b", "7", "a", "c", "d"),
            todayTasks(theirs, tasks, hours, now, ZoneOffset.UTC).tasks.map { it.id })
        assertEquals(listOf("7", "a", "b", "c", "d"),
            todayTasks(theirs, four, hours, now, ZoneOffset.UTC).tasks.map { it.id })
    }

    @Test fun `a move reaches the other device`() {
        val moved = four.drag("c", null, "a")
        val ops = changes(emptyList(), emptyList(), four, "phone", 1000)
        val after = materialize(ops + changes(ops, four, moved, "phone", 2000))
        assertEquals(order(moved), order(after))
        val c = moved.first { it.id == "c" }
        assertEquals(c, decodeTask(c.encode()))
    }

    @Test fun `the next repeat starts where it falls`() {
        val repeating = task("r", 1, placed = "[]").copy(recurrenceJson = Recurrence(1, Recurrence.Unit.DAY).toJson())
        assertNull(nextInstance(repeating, now.toEpochMilli(), ZoneOffset.UTC)!!.placedAfter)
    }

    @Test fun `the model is told a hand-set order, and only then`() {
        assertEquals(emptyList<SyncTask>(), handOrder(four, emptyMap()))
        val moved = four.drag("d", null, "a")
        assertTrue("set by hand" in judgePrompt(moved, emptyList(), now, ZoneOffset.UTC))
        assertTrue("d; a; b; c" in judgePrompt(moved, emptyList(), now, ZoneOffset.UTC))
        assertFalse("set by hand" in judgePrompt(four, emptyList(), now, ZoneOffset.UTC))
    }

    @Test fun `a drop is read from the rows around it`() {
        val rows = listOf(
            ListRow.Open("x"), ListRow.Heading(2, "Do ASAP"), ListRow.Open("a"),
            ListRow.Heading(0, "Normal"), ListRow.Open("b"),
        )
        // Above the first heading counts as under it.
        assertEquals(Drop("x", null, "a", 2), dropOf(rows, "x"))
        assertEquals(Drop("b", "a", null, 0), dropOf(rows, "b"))
        assertNull(dropOf(rows, "gone"))
    }
}
