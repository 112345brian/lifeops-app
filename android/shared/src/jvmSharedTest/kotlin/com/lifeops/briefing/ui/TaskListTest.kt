package com.lifeops.briefing.ui

import java.time.Instant
import java.time.Duration
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.FakePartRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class TaskListTest {
    private val zone = ZoneId.of("UTC")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun task(id: String, due: Long? = null, priority: Int = 0, list: String? = null, done: Boolean = false,
        notes: String? = null, location: String? = null, waits: String = "[]") =
        SyncTask(id, "Task $id", 60_000, earliestStartEpochMillis = 0, deadlineEpochMillis = due, priority = priority,
            completed = done, tags = listOfNotNull(list), notes = notes, location = location, dependenciesJson = waits)

    private val mon = at("2027-01-04T17:00")
    private val wed = at("2027-01-06T17:00")
    private val listed = listOf(task("a", mon), task("b", wed), task("c"), task("high", mon, priority = 1))

    @Test
    fun `each view holds its own tasks`() {
        val inbox = task("1")
        val filed = task("2", list = "Course")
        val done = task("3", list = "Course", done = true)
        val all = listOf(inbox, filed, done)
        fun ids(view: TaskView) = all.filter(view::holds).map { it.id }
        assertEquals(listOf("1"), ids(TaskView.Inbox))
        assertEquals(listOf("1", "2", "3"), ids(TaskView.All))
        assertEquals(listOf("3"), ids(TaskView.Completed))
        assertEquals(listOf("2", "3"), ids(TaskView.Named("Course")))
        for (view in listOf(TaskView.Inbox, TaskView.All, TaskView.Completed, TaskView.Named("a:b"))) {
            assertEquals(view, TaskView.of(view.key))
        }
        assertEquals(TaskView.All, TaskView.of(""))
        assertEquals(listOf("Course", "Home"), tagNames(all + task("4", list = "Home")))
    }

    @Test
    fun `a drag that crosses a due date says what the date would become`() {
        // Dragged up over an earlier due date.
        assertEquals(DueChange(mon), crossedDue(listed, Drop("b", null, "a", 0)))
        // Dragged down past a later one.
        assertEquals(DueChange(wed), crossedDue(listed, Drop("a", "b", "c", 0)))
        // Undated above a dated one takes its date; dated below an undated one loses its date.
        assertEquals(DueChange(wed), crossedDue(listed, Drop("c", "a", "b", 0)))
        assertEquals(DueChange(null), crossedDue(listed, Drop("a", "c", null, 0)))
    }

    @Test
    fun `no question when the order of due dates holds, or the drag changes priority`() {
        assertNull(crossedDue(listed, Drop("b", "a", "c", 0)))
        assertNull(crossedDue(listed, Drop("c", null, "high", 1)))
        // A neighbour under another heading is not crossed.
        assertNull(crossedDue(listed, Drop("b", "a", "high", 0)))
        assertNull(crossedDue(listed, Drop("gone", null, "a", 0)))
    }

    @Test
    fun `bulk changes edit one field each`() {
        val now = at("2027-01-01T09:00")
        val one = task("1", mon, priority = 1, list = "Course").copy(placedAfter = "[]", earliestStartEpochMillis = wed)
        fun Bulk.on(task: SyncTask) = edit(zone, now)!!(task)
        assertEquals(emptyList<String>(), Bulk.Tag("  ").on(one).tags)
        assertEquals(listOf("Course", "Home"), Bulk.Tag(" Home ").on(one).tags)
        assertNull(Bulk.Priority(2).on(one).placedAfter)
        assertEquals("[]", Bulk.Priority(1).on(one).placedAfter)
        // The time of day stays; an undated task is due at the end of the day.
        assertEquals(at("2027-02-01T17:00"), Bulk.DueOn(LocalDate.of(2027, 2, 1)).on(one).deadlineEpochMillis)
        assertEquals(at("2027-02-01T23:59"), Bulk.DueOn(LocalDate.of(2027, 2, 1)).on(task("2")).deadlineEpochMillis)
        assertNull(Bulk.DueOn(null).on(one).deadlineEpochMillis)
        assertEquals(now, Bulk.StartAt(null).on(one).earliestStartEpochMillis)
        assertEquals(mon, Bulk.StartAt(mon).on(one).earliestStartEpochMillis)
        assertNull(Bulk.Complete.edit(zone, now))
        assertNull(Bulk.Delete.edit(zone, now))
    }

    @Test
    fun `a repeat keeps its lead when it is told when it can be started`() {
        val weekly = task("1", wed).copy(recurrenceJson = """{"every":1,"unit":"week"}""")
        val changed = Bulk.StartAt(mon).edit(zone, 0)!!(weekly)
        assertTrue(changed.recurrenceJson!!, "\"lead\":2880" in changed.recurrenceJson!!)
    }

    @Test
    fun `what is waited for is finished first`() {
        val tasks = listOf(task("a", waits = """["b"]"""), task("b", waits = """["c"]"""), task("c"),
            task("loop", waits = """["loop"]"""))
        assertEquals(listOf("c", "b", "a", "loop"), inFinishOrder(listOf("a", "b", "c", "loop", "gone"), tasks))
    }

    @Test
    fun `search reads title, notes and location, and lists open tasks first`() {
        val tasks = listOf(task("done", notes = "Library book", done = true), task("n", notes = "return the BOOK"),
            task("l", location = "Bookshop"), task("x"))
        assertEquals(listOf("n", "l", "done"), searchTasks(tasks, " book ").map { it.id })
        assertEquals(listOf("n"), searchTasks(tasks, "book return").map { it.id })
        assertEquals(listOf("x"), searchTasks(tasks, "task x\u0000").map { it.id })
        assertTrue(searchTasks(tasks, "  ").isEmpty())
        assertTrue(searchTasks(tasks, "\u0000").isEmpty())
    }

    @Test
    fun `the due line is coloured by whether it can be met`() {
        val now = at("2027-01-05T00:00")
        val day = Duration.ofDays(1).toMillis()
        val due = now + 3 * day
        fun fit(spare: Long, finish: Long? = null) = Fit(
            Duration.ofHours(spare), Duration.ofHours(1), false, finish = finish?.let(Instant::ofEpochMilli),
        )
        fun tone(fit: Fit?, at: Long? = due, done: Boolean = false) = dueTone(done, at, now, fit, 1)
        assertEquals(DueTone.LATE, tone(null, at = now - 1))
        assertEquals(DueTone.LATE, tone(fit(-1)))
        // Orange within the buffer days of the due time, as on the calendar, however tight the hours are.
        assertEquals(DueTone.TIGHT, tone(fit(5, finish = due - day / 2)))
        assertEquals(DueTone.FITS, tone(fit(0, finish = due - 2 * day)))
        assertEquals(DueTone.NONE, tone(null))
        assertEquals(DueTone.NONE, tone(null, at = now - 1, done = true))
    }

    @Test
    fun `a shift click picks the run from the last row picked`() {
        val shown = listOf("a", "b", "c", "d")
        assertEquals(setOf("b", "c", "d"), rangePicked(shown, setOf("b"), "b", "d"))
        assertEquals(setOf("a", "b", "c"), rangePicked(shown, setOf("c"), "c", "a"))
        assertEquals(setOf("c"), rangePicked(shown, emptySet(), null, "c"))
        assertEquals(setOf("x", "c"), rangePicked(shown, setOf("x"), "x", "c"))
    }

    @Test
    fun `a row with no work of its own says no duration`() {
        assertEquals("1 min", rowDuration(task("a")))
        assertNull(rowDuration(task("a").copy(noOwnWork = true)))
        assertNull(rowDuration(task("a", done = true)))
    }

    @Test
    fun `a blocked row says why`() {
        fun words(task: SyncTask, vararg blockers: Blocker) =
            blockedWords(task, listed, FakePartRules(mapOf(task.id to blockers.toList())))
        val a = listed[0]
        assertNull(words(a))
        assertEquals("Blocked: waiting for Task b", words(a, Blocker.WaitsFor("b")))
        assertEquals("Blocked: waiting for Task b", words(a, Blocker.OpenPart("b"), Blocker.WaitsFor("b")))
        assertEquals("Blocked: after Task c", words(a, Blocker.EarlierPart("c", "high")))
        assertEquals("Blocked: waiting on the post", words(a, Blocker.WaitingOn("the post", null)))
        assertEquals(
            "Blocked: waiting for Task b, gone; waiting on the post",
            words(a, Blocker.WaitsFor("b"), Blocker.WaitsFor("gone"), Blocker.EarlierPart("b", "high"),
                Blocker.WaitingOn("the post", null)),
        )
    }
}
