package com.lifeops.briefing.tasks

import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.availability.NotAvailableException
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class TaskTreeTest {
    private val hour = 3_600_000L
    private val zone = ZoneId.of("UTC")
    private val now = 1_800_000_000_000L

    private fun task(id: String, parent: String? = null, done: Boolean = false) = SyncTask(
        id, id, hour, earliestStartEpochMillis = 0, parentId = parent, completed = done,
    )

    private fun List<SyncTask>.named(id: String) = single { it.id == id }
    private fun List<SyncTask>.done() = filter { it.completed }.map { it.id }.toSet()
    private fun tick(all: List<SyncTask>, id: String, done: Boolean = true, at: Long = now) =
        completedWithRepeat(all, id, done, at, zone)

    @Test
    fun `subtasks nest to any depth and one whose parent is gone is at top level`() {
        val all = listOf(task("a"), task("b", "a"), task("c", "b"), task("d", "gone"), task("e", "e"))
        val tree = TaskTree(all)
        assertEquals(listOf("b", "c"), tree.descendants("a"))
        assertEquals(listOf("b", "a"), tree.ancestors("c"))
        assertNull(tree.parent("d"))
        assertNull(tree.parent("e"))
        assertEquals(listOf(0, 1), treeRows("a", all).map { it.depth })
    }

    @Test
    fun `a loop of parents is broken the same way in any order`() {
        val loop = listOf(task("b", "a"), task("c", "b"), task("a", "c"), task("d", "a"))
        for (tasks in listOf(loop, loop.reversed())) {
            val tree = TaskTree(tasks)
            assertNull(tree.parent("a"))
            assertEquals("a", tree.parent("b"))
            assertEquals("b", tree.parent("c"))
            assertEquals(setOf("b", "c", "d"), tree.descendants("a").toSet())
        }
    }

    @Test
    fun `a loop through a subtask and a wait ignores the wait`() {
        val all = listOf(task("p"), task("c", "p").copy(dependenciesJson = """["p"]"""))
        assertEquals(mapOf("p" to listOf("c")), waitingOn(all))
    }

    @Test
    fun `older parts and split steps become subtasks and other waits stay`() {
        val old = listOf(
            task("local:w").copy(
                partOrderJson = """{"a":0,"x":-1}""",
                dependenciesJson = """["local:sub-w-1","other","a"]""",
            ),
            task("a"), task("x"), task("other"), task("local:sub-w-1"),
        )
        val now = adopted(old)
        assertEquals("local:w", now.named("a").parentId)
        assertEquals("local:w", now.named("local:sub-w-1").parentId)
        assertNull(now.named("x").parentId)
        assertNull(now.named("other").parentId)
        assertEquals(listOf("other"), dependencyIds(now.named("local:w").dependenciesJson))
        assertEquals(listOf("a", "local:sub-w-1"), TaskTree(now).children("local:w"))
        assertEquals(now, adopted(now))
    }

    @Test
    fun `a part of two keeps one parent and is waited for by the other`() {
        val old = listOf(task("n").withPart("p"), task("m").withPart("p"), task("p"))
        val now = adopted(old)
        assertEquals("m", now.named("p").parentId)
        assertEquals(listOf("p"), dependencyIds(now.named("n").dependenciesJson))
    }

    @Test
    fun `a subtask taken out does not come back`() {
        val parent = adopted(listOf(task("w").withPart("p"), task("p")))
        val removed = DefaultPartRules.removePart("w", "p", parent) as LinkResult.Done
        val after = parent.map { t -> removed.changed.find { it.id == t.id } ?: t }
        assertNull(TaskTree(adopted(after)).parent("p"))
    }

    @Test
    fun `finishing a parent finishes all below it and undo puts back just those`() {
        val all = listOf(task("a"), task("b", "a"), task("c", "b"), task("d", "a", done = true))
        val ticked = tick(all, "a")
        assertEquals(setOf("a", "b", "c", "d"), ticked.done())
        val undone = tick(ticked, "a", done = false, at = now + 5)
        assertEquals(setOf("d"), undone.done())
    }

    @Test
    fun `the last open subtask finishes only a parent with no work of its own`() {
        val own = listOf(task("p"), task("c", "p"))
        assertEquals(setOf("c"), tick(own, "c").done())
        val bare = listOf(task("g").copy(noOwnWork = true), task("p", "g").copy(noOwnWork = true), task("c", "p"))
        val ticked = tick(bare, "c")
        assertEquals(setOf("g", "p", "c"), ticked.done())
        assertEquals(emptySet<String>(), tick(ticked, "c", done = false).done())
    }

    @Test
    fun `a parent waiting for something else is not finished`() {
        val all = listOf(task("p").copy(dependenciesJson = """["x"]"""), task("c", "p"), task("x"))
        assertThrows(NotAvailableException::class.java) { tick(all, "p") }
    }

    @Test
    fun `a parent is done only when all below it is`() {
        val all = listOf(task("p", done = true), task("c", "p", done = true), task("g", "c"))
        assertEquals(emptySet<String>(), settled(all).done())
    }

    @Test
    fun `a new subtask is a share of the parent's work`() {
        val parent = task("p").copy(estimatedDurationMillis = 10 * hour, spentJson = """{"log:1:a":3600000}""")
        val with = withSubtask(listOf(parent), "p", task("c").copy(estimatedDurationMillis = 4 * hour))
        assertEquals(6 * hour, with.named("p").estimatedDurationMillis)
        assertEquals(TreeHours(hour, 9 * hour), treeHours("p", with))
        val more = withSubtask(with, "p", task("d").copy(estimatedDurationMillis = 8 * hour))
        assertTrue(more.named("p").noOwnWork)
        assertEquals(TreeHours(hour, 12 * hour), treeHours("p", more))
        val guessed = withSubtask(listOf(task("p").copy(estimateGuessed = true)), "p", task("c"))
        assertTrue(guessed.named("p").noOwnWork)
        assertTrue(withSubtask(listOf(task("p", done = true)), "p", task("c")).done().isEmpty())
    }

    @Test
    fun `a repeating parent brings its subtree and undo takes it back`() {
        val parent = task("local:p").copy(
            recurrenceJson = Recurrence(1, Recurrence.Unit.DAY).toJson(), deadlineEpochMillis = now + hour,
        )
        val all = listOf(
            parent,
            task("local:c", "local:p").copy(freshEachRepeat = true),
            task("local:g", "local:c").copy(freshEachRepeat = true),
            task("local:once", "local:p"),
        )
        val ticked = tick(all, "local:p")
        val next = ticked.named("local:p~1")
        val tree = TaskTree(ticked)
        val copies = tree.descendants(next.id).map { ticked.named(it) }
        assertEquals(listOf("local:c", "local:g"), copies.map { it.title })
        assertTrue(copies.none { it.completed })
        assertEquals(listOf("local:c", "local:once"), tree.children("local:p").sorted())
        assertEquals(all.map { it.id }.toSet(), tick(ticked, "local:p", done = false).map { it.id }.toSet())
        assertTrue(tick(ticked, "local:p", done = false).done().isEmpty())
    }

    @Test
    fun `deleting a parent takes the subtree`() {
        val all = listOf(task("a"), task("b", "a"), task("c", "b"), task("d"))
        assertEquals(listOf("d"), withoutSubtree(all, "a").map { it.id })
    }

    @Test
    fun `indent nests under the one before and outdent takes it back`() {
        val all = listOf(task("w").withPart("a").withPart("b"), task("a", "w"), task("b", "w"))
        assertNull(indentParent("a", all))
        val inside = com.lifeops.briefing.ui.indented(all, "b")
        assertEquals("a", TaskTree(inside).parent("b"))
        val out = com.lifeops.briefing.ui.outdented(inside, "b")
        assertEquals(listOf("a", "b"), TaskTree(out).children("w"))
    }

    @Test
    fun `a subtask cannot be moved under its own subtask`() {
        val all = listOf(task("a"), task("b", "a"), task("c", "b"))
        assertTrue(DefaultPartRules.addPart("c", "a", all) is LinkResult.Refused)
    }

    private fun sync(log: List<TaskOp>, before: List<SyncTask>, after: List<SyncTask>, device: String, at: Long) =
        changes(log, before, after, device, at)

    @Test
    fun `a parent ticked on one device while a subtask is added on another stays open`() {
        val start = listOf(task("p"), task("a", "p"))
        val log = sync(emptyList(), emptyList(), start, "phone", 10)
        val base = materialize(log)
        val ticked = sync(log, base, tick(base, "p", at = 20), "phone", 20)
        val added = sync(log, base, base + task("b", "p"), "desk", 21)
        for (merged in listOf(log + ticked + added, log + added + ticked)) {
            val seen = materialize(merged)
            assertEquals(setOf("a"), seen.done())
            assertEquals("p", seen.named("b").parentId)
            // The tick stands: finishing the new one finishes the parent again.
            val finished = sync(merged, seen, tick(seen, "b", at = 30), "desk", 30)
            assertEquals(setOf("p", "a", "b"), materialize(merged + finished).done())
        }
    }

    @Test
    fun `moves that cross on two devices make no loop`() {
        val log = sync(emptyList(), emptyList(), listOf(task("a"), task("b")), "phone", 10)
        val base = materialize(log)
        val one = sync(log, base, base.map { if (it.id == "a") it.copy(parentId = "b") else it }, "phone", 20)
        val two = sync(log, base, base.map { if (it.id == "b") it.copy(parentId = "a") else it }, "desk", 21)
        val seen = materialize(log + one + two)
        assertEquals("a", TaskTree(seen).parent("b"))
        assertNull(TaskTree(seen).parent("a"))
    }

    @Test
    fun `a subtask taken out stays out after sync`() {
        val log = sync(emptyList(), emptyList(), listOf(task("w").withPart("p"), task("p")), "phone", 10)
        val base = materialize(log)
        assertEquals("w", base.named("p").parentId)
        val done = DefaultPartRules.removePart("w", "p", base) as LinkResult.Done
        val after = base.map { t -> done.changed.find { it.id == t.id } ?: t }
        val seen = materialize(log + sync(log, base, after, "desk", 20))
        assertNull(seen.named("p").parentId)
        assertFalse("p" in TaskTree(seen).children("w"))
    }
}
