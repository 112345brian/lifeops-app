package com.lifeops.desktop

import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class Issue34TimelineTest {
    private val zone = ZoneOffset.UTC
    private fun at(day: Int, hour: Int = 12) = LocalDateTime.of(2027, 1, day, hour, 0).toInstant(zone).toEpochMilli()

    private fun task(id: String, from: Int, due: Int, waits: String = "[]") = SyncTask(
        id, id, 3_600_000, earliestStartEpochMillis = at(from), deadlineEpochMillis = at(due), dependenciesJson = waits,
    )

    private val tasks = listOf(task("a", 4, 6), task("b", 6, 8, """["a"]"""), task("c", 8, 9, """["b"]"""))

    @Test
    fun `a drag changes only the dates it takes hold of`() {
        val a = tasks[0]
        assertEquals(a.copy(earliestStartEpochMillis = at(5), deadlineEpochMillis = at(7)),
            dragged(a, TimelineDrag.MOVE, 1, zone))
        assertEquals(a.copy(earliestStartEpochMillis = at(5)), dragged(a, TimelineDrag.START, 1, zone))
        assertEquals(a.copy(deadlineEpochMillis = at(9)), dragged(a, TimelineDrag.DUE, 3, zone))
        // One end stops at the other.
        assertEquals(at(6), dragged(a, TimelineDrag.START, 10, zone).earliestStartEpochMillis)
        assertEquals(at(4), dragged(a, TimelineDrag.DUE, -10, zone).deadlineEpochMillis)
    }

    @Test
    fun `declining moves only that bar`() {
        assertEquals(setOf("a"), timelineEdits("a", TimelineDrag.MOVE, 2, tasks, false, zone).keys)
        val all = applied(tasks, timelineEdits("a", TimelineDrag.MOVE, 2, tasks, true, zone))
        assertEquals(listOf(at(8), at(10), at(11)), all.map { it.deadlineEpochMillis })
    }

    @Test
    fun `undo puts back what is still as the drag left it`() {
        val edits = timelineEdits("a", TimelineDrag.MOVE, 2, tasks, true, zone)
        val step = timelineStep(tasks, edits)
        val moved = applied(tasks, edits)
        assertEquals(tasks, applied(moved, undoEdits(step)))
        val since = moved.map { if (it.id == "b") it.copy(deadlineEpochMillis = at(20)) else it }
        val back = applied(since, undoEdits(step))
        assertEquals(at(20), back[1].deadlineEpochMillis)
        assertEquals(tasks[0], back[0])
    }

    @Test
    fun `a whole waits for its parts, once each`() {
        val whole = task("w", 8, 10, """["a"]""").copy(partOrderJson = """{"a":0,"b":1}""")
        val all = listOf(tasks[0], tasks[1], whole)
        assertEquals(listOf("a", "b"), beforeIds(whole, all))
        assertEquals(listOf("w"), dependentsOf("b", listOf(tasks[1], whole)).map { it.id })
    }

    @Test
    fun `a bar says its name, dates and that it is late`() {
        val row = timelineRows(listOf(tasks[0]), emptyList(), zone).single()
        fun day(n: Int) = "Jan $n"
        assertEquals("a, start ${day(4)}, due ${day(6)}", barWords(row, LocalDate.of(2027, 1, 6), zone))
        assertEquals("a, start ${day(4)}, due ${day(6)}, late", barWords(row, LocalDate.of(2027, 1, 7), zone))
    }

    @Test
    fun `rows run from start to due and skip what is done or has no date`() {
        val undated = SyncTask("d", "d", 1, earliestStartEpochMillis = at(1))
        val rows = timelineRows(tasks + undated + task("e", 1, 2).copy(completed = true), emptyList(), zone)
        assertEquals(listOf("a", "b", "c"), rows.map { it.task.id })
        assertTrue(rows.all { it.hasStart && it.hasDue })
    }
}
