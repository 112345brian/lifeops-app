package com.lifeops.desktop

import androidx.compose.ui.input.key.Key
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.SortBy
import com.lifeops.briefing.views.TaskFilter
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TableModelTest {
    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2027-01-04T12:00:00Z")

    private fun task(id: String, title: String = id, done: Boolean = false) =
        SyncTask(id, title, 30 * 60_000L, earliestStartEpochMillis = 0, completed = done)

    private fun ctx(vararg tasks: SyncTask) = TableContext(tasks.toList(), HourSets(), now, zone, listOf("Course"))

    private fun changes(ids: List<String>, column: TableColumn, text: String, ctx: TableContext) =
        (tableEdit(ids, column, text, ctx) as TableEdit.Change).changes

    private fun refused(ids: List<String>, column: TableColumn, text: String, ctx: TableContext) =
        tableEdit(ids, column, text, ctx) is TableEdit.Refused

    private fun applied(tasks: List<SyncTask>, step: TableStep) =
        tasks.map { step.edits[it.id]?.invoke(it) ?: it }

    @Test
    fun `text left as the cell shows it changes nothing`() {
        val one = task("a").copy(notes = "two\nlines", deadlineEpochMillis = now.toEpochMilli())
        val ctx = ctx(one)
        for (column in TableColumn.values()) {
            if (column == TableColumn.DONE || column == TableColumn.SOURCE) continue
            assertEquals(column.label, emptyList<Any>(), changes(listOf("a"), column, cellText(one, column, ctx), ctx))
        }
    }

    @Test
    fun `typing narrows a saved view that has text of its own`() {
        val tasks = arrayOf(task("a", "Essay draft"), task("b", "Essay notes"), task("c", "Draft letter"))
        val view = SavedView("1", "Essays", TaskFilter(text = "essay"))
        fun shown(typed: String) = tableShown(view, typed, SortBy.HAND, false, tasks.toList(), ctx(*tasks)).map { it.id }
        assertEquals(setOf("a", "b"), shown("").toSet())
        assertEquals(listOf("a"), shown("draft"))
    }

    @Test
    fun `a task with no work of its own shows no length`() {
        val project = task("w").copy(noOwnWork = true).withPart("a")
        val ctx = ctx(project, task("a"))
        assertEquals("none", cellText(project, TableColumn.WORK, ctx))
        // Other edits leave it that way.
        val moved = changes(listOf("w"), TableColumn.DUE, "2027-01-08", ctx).single().second
        assertEquals("none", cellText(moved, TableColumn.WORK, ctx))
    }

    @Test
    fun `columns widen with the text, and the pinned title leaves room for the rest`() {
        assertEquals(132, columnWidth(TableColumn.DUE, 1f, 1000f))
        assertEquals(198, columnWidth(TableColumn.DUE, 1.5f, 1000f))
        assertEquals(132, columnWidth(TableColumn.DUE, 0.8f, 1000f))
        assertEquals(280, columnWidth(TableColumn.TITLE, 1f, 1000f))
        assertEquals(270, columnWidth(TableColumn.TITLE, 1.5f, 600f))
        assertEquals(160, columnWidth(TableColumn.TITLE, 1f, 0f))
        // 1024 wide less the sidebar and padding: the title gives way so that At is whole.
        assertEquals(168, columnWidth(TableColumn.TITLE, 1f, 736f))
    }

    @Test
    fun `no two columns share a name, and none speaks of parts`() {
        val labels = TableColumn.values().map { it.label }
        assertEquals(labels, labels.distinct())
        assertTrue(labels.none { it.startsWith("Part") })
    }

    @Test
    fun `typed values are read`() {
        assertEquals(90L, typedLength("1h 30m"))
        assertEquals(90L, typedLength("1.5 h"))
        assertEquals(45L, typedLength("45"))
        val ctx = ctx(task("a"))
        val due = changes(listOf("a"), TableColumn.DUE, "2027-01-08", ctx).single().second
        assertEquals(Instant.parse("2027-01-08T23:59:00Z").toEpochMilli(), due.deadlineEpochMillis)
        val work = changes(listOf("a"), TableColumn.WORK, "none", ctx).single().second
        assertTrue(work.noOwnWork)
        assertEquals("every 2 weeks", repeatText(typedRepeat("every 2 weeks")))
        assertEquals("weekdays", repeatText(typedRepeat("weekdays")))
        assertEquals("yearly after done", repeatText(typedRepeat("yearly after done")))
        val at = changes(listOf("a"), TableColumn.AT, "2027-01-05 09:00-10:30", ctx).single().second
        assertEquals("Jan 5, 9:00 AM-10:30 AM", cellText(at, TableColumn.AT, ctx(at)))
    }

    @Test
    fun `bad input is refused, edge inputs included`() {
        val ctx = ctx(task("a"), task("b"))
        val one = listOf("a")
        assertTrue(refused(one, TableColumn.TITLE, "  \u0000 ", ctx))
        assertTrue(refused(one, TableColumn.WORK, "", ctx))
        assertTrue(refused(one, TableColumn.WORK, "999999999", ctx))
        assertTrue(refused(one, TableColumn.DUE, "someday soon", ctx))
        assertTrue(refused(one, TableColumn.AT, "2027-01-05 25:00-26:00", ctx))
        assertTrue(refused(one, TableColumn.PRIORITY, "7", ctx))
        assertTrue(refused(one, TableColumn.PARTS, "nothing like it", ctx))
        assertTrue(refused(one, TableColumn.CHECK_AGAIN, "2027-01-08", ctx))
        assertTrue(refused(listOf("a", "b"), TableColumn.TITLE, "Same", ctx))
    }

    @Test
    fun `one bulk change is one step and one undo puts all of it back`() {
        val before = listOf(task("a"), task("b").copy(priority = 1), task("c"))
        val ctx = ctx(*before.toTypedArray())
        val step = TableStep("x", changes(listOf("a", "b"), TableColumn.PRIORITY, "ASAP", ctx))
        val after = applied(before, step)
        assertEquals(listOf(2, 2, 0), after.map { it.priority })
        assertTrue(step.happened(after))
        assertFalse(step.happened(before))

        val sent = mutableListOf<Map<String, (SyncTask) -> SyncTask>>()
        @Suppress("UNCHECKED_CAST")
        val commands = Proxy.newProxyInstance(
            TaskCommands::class.java.classLoader, arrayOf(TaskCommands::class.java),
        ) { _, method, args ->
            if (method.name == "changeAll") sent += args[0] as Map<String, (SyncTask) -> SyncTask>
            null
        } as TaskCommands
        step.undo(after, commands)
        assertEquals(1, sent.size)
        assertEquals(before, after.map { sent.single()[it.id]?.invoke(it) ?: it })
    }

    @Test
    fun `undo keeps what was changed since`() {
        val was = task("a")
        val new = was.copy(location = "Library", priority = 1)
        val later = new.copy(location = "Home")
        val undone = later.patched(new, was, guarded = true)
        assertEquals("Home", undone.location)
        assertEquals(0, undone.priority)
    }

    @Test
    fun `adding several as part of one keeps their order, and undo takes them out`() {
        val before = listOf(task("w", "Move"), task("a"), task("b"))
        val ctx = ctx(*before.toTypedArray())
        val step = TableStep("x", changes(listOf("a", "b"), TableColumn.PART_OF, "move", ctx))
        val after = applied(before, step)
        assertEquals(listOf("a", "b"), after[0].partIds)
        val undone = after.map { task ->
            step.changes.firstOrNull { it.first.id == task.id }?.let { (was, new) -> task.patched(new, was, true) } ?: task
        }
        assertEquals(emptyList<String>(), undone[0].partIds)
    }

    @Test
    fun `a loop changes nothing at all`() {
        val ctx = ctx(task("w", "Move").withPart("a"), task("a"), task("b"))
        // "b" could be a part of "a", "a" itself cannot.
        assertTrue(refused(listOf("b", "a"), TableColumn.PART_OF, "a", ctx))
    }

    @Test
    fun `parts are put in the order typed`() {
        val ctx = ctx(task("w").withPart("a").withPart("b"), task("a"), task("b"), task("c"))
        val whole = changes(listOf("w"), TableColumn.PARTS, "c; b", ctx).single { it.first.id == "w" }.second
        assertEquals(listOf("c", "b"), whole.partIds)
    }

    @Test
    fun `re-dating moves each by a day, one with no date from today`() {
        val ctx = ctx(task("a").copy(deadlineEpochMillis = Instant.parse("2027-01-08T17:00:00Z").toEpochMilli()), task("b"))
        val moved = shiftDue(listOf("a", "b"), 1, ctx).changes.map { dueText(it.second.deadlineEpochMillis!!, zone) }
        assertEquals(listOf("2027-01-09 17:00", "2027-01-05 23:59"), moved)
    }

    @Test
    fun `finishing goes parts first, and toggling reopens when all are done`() {
        val tasks = listOf(task("w").withPart("p"), task("p"))
        assertEquals(listOf("p", "w"), toggleDone(listOf("w", "p"), tasks)!!.finished)
        assertEquals(listOf("d"), toggleDone(listOf("d"), listOf(task("d", done = true)))!!.reopened)
        assertNull(toggleDone(listOf("gone"), tasks))
    }

    @Test
    fun `rows nest parts, fold, and cut a loop`() {
        val tasks = listOf(task("a"), task("w").withPart("a"), task("x").withPart("y"), task("y").withPart("x"))
        val rows = tableRows(tasks, emptySet())
        assertEquals(listOf("w" to 0, "a" to 1, "x" to 0, "y" to 1), rows.map { it.task.id to it.depth })
        val folded = tableRows(tasks, setOf("/w"))
        assertEquals(listOf("w", "x", "y"), folded.map { it.task.id })
    }

    @Test
    fun `a typed line makes a task, a part when asked`() {
        val made = newTask("Pack boxes 2h #course", "w", ctx(task("w")))!!
        assertEquals("Pack boxes", made.title)
        assertEquals(120L, made.minutes)
        assertEquals(listOf("Course"), made.tags)
        assertEquals("w", made.extras.partOf)
        assertNull(newTask("   ", null, ctx()))
    }

    @Test
    fun `keys move, extend and pick what a change is made to`() {
        assertEquals(TableAction.UNDO, tableAction(Key.Z, ctrl = true, shift = false, alt = false))
        assertEquals(TableAction.NEW_PART, tableAction(Key.Enter, ctrl = true, shift = true, alt = false))
        // The window's own letters are left to it.
        for (key in listOf(Key.N, Key.C, Key.Slash)) assertNull(tableAction(key, false, false, false))
        assertNull(editAction(Key.Enter, shift = true, lines = true))
        assertEquals(EditAction.COMMIT_DOWN, editAction(Key.Enter, shift = false, lines = true))

        val rows = tableRows(listOf(task("a"), task("b"), task("c")), emptySet())
        val start = settled(TableCursor(), rows, 0)
        assertEquals("a", start.task)
        assertEquals("b", moved(start, TableAction.DOWN, rows).task)
        assertEquals("a", moved(start, TableAction.UP, rows).task)
        assertEquals(setOf("a", "b"), rowsBetween(rows, rows[0].key, rows[1].key))
        assertEquals(listOf("a", "c"), targets(start, setOf("c", "a"), rows))
        assertEquals(listOf("a"), targets(start, setOf("c"), rows))
        // A cursor whose row has gone stays at its place.
        assertEquals("b", settled(TableCursor("/gone", "gone"), rows, 1).task)
    }

    @Test
    fun `dates are shown as the lists write them, and typed back in that form or the old one`() {
        val due = Instant.parse("2027-01-05T10:00:00Z").toEpochMilli()
        val later = Instant.parse("2028-01-05T22:30:00Z").toEpochMilli()
        val one = task("a").copy(deadlineEpochMillis = due)
        assertEquals("Jan 5, 10:00 AM", cellText(one, TableColumn.DUE, ctx(one)))
        assertEquals("Jan 5, 2028, 10:30 PM", cellText(one.copy(deadlineEpochMillis = later), TableColumn.DUE, ctx(one)))
        assertEquals("", cellText(one, TableColumn.START, ctx(one)))
        val other = task("b")
        fun typed(text: String, column: TableColumn = TableColumn.DUE) =
            changes(listOf("b"), column, text, ctx(other)).single().second
        assertEquals(due, typed("Jan 5, 10:00 AM").deadlineEpochMillis)
        assertEquals(due, typed("january 5 10am").deadlineEpochMillis)
        assertEquals(due, typed("2027-01-05 10:00").deadlineEpochMillis)
        assertEquals(later, typed("Jan 5, 2028, 10:30 PM").deadlineEpochMillis)
        assertEquals(due, typed("Jan 5, 10:00 AM", TableColumn.START).earliestStartEpochMillis)
        val span = typed("Jan 5, 9:00 AM-10:30 AM", TableColumn.AT)
        assertEquals(span, typed("2027-01-05 09:00-10:30", TableColumn.AT))
        assertEquals("Jan 5, 9:00 AM-10:30 AM", cellText(span, TableColumn.AT, ctx(span)))
        assertTrue(refused(listOf("b"), TableColumn.DUE, "Feb 30, 10:00 AM", ctx(other)))
        assertTrue(refused(listOf("b"), TableColumn.DUE, "Jan 5, 13:00 PM", ctx(other)))
        assertTrue(refused(listOf("b"), TableColumn.AT, "Jan 5, 9:00 AM", ctx(other)))
    }
}
