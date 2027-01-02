package com.lifeops.briefing.tasks

import com.lifeops.briefing.rules.blockedTasks
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.views.BuiltInViews
import com.lifeops.briefing.views.offeredView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parts and waits-for are one link, stored in two places. */
class OneLinkTest {
    private val rules = DefaultPartRules

    private fun task(id: String, vararg after: String, done: Boolean = false) = SyncTask(
        id, id, 60_000, earliestStartEpochMillis = 0, completed = done,
        dependenciesJson = after.joinToString(",", "[", "]") { "\"$it\"" },
    )

    private fun ids(tasks: List<SyncTask>) = tasks.map { it.id }
    private fun changed(result: LinkResult) = (result as LinkResult.Done).changed

    @Test
    fun `parts are what is waited for, ordered ones first`() {
        val tasks = listOf(task("w", "b", "gone", " ", "w", "a").withPart("a"), task("a"), task("b", done = true))
        assertEquals(listOf("a", "b"), ids(rules.parts("w", tasks)))
        assertEquals(listOf("a", "b"), ids(rules.allParts("w", tasks)))
        assertEquals(listOf("w"), ids(rules.wholes("b", tasks)))
        assertEquals(listOf("a"), ids(rules.openParts("w", tasks)))
        assertTrue(rules.parts("gone", tasks).isEmpty())
    }

    @Test
    fun `a link is reported once as what blocks`() {
        val tasks = listOf(task("w", "a", "b").withPart("a"), task("a"), task("b"))
        assertEquals(listOf(Blocker.OpenPart("a"), Blocker.WaitsFor("b")), rules.blockers("w", tasks))
    }

    @Test
    fun `removing a part takes it from both places`() {
        val whole = task("w", "a", "b", "gone").withPart("a")
        val tasks = listOf(whole, task("a"), task("b"))
        val without = changed(rules.removePart("w", "a", tasks)).single()
        assertEquals(listOf("b", "gone"), without.linkIds)
        val waited = changed(rules.removePart("w", "b", tasks)).single()
        assertEquals(listOf("a", "gone"), waited.linkIds)
        assertEquals(whole.partOrderJson, waited.partOrderJson)
        assertTrue(changed(rules.removePart("w", "nothing", tasks)).isEmpty())
    }

    @Test
    fun `a part goes where asked among those only waited for`() {
        val tasks = listOf(task("w", "b", "c").withPart("a"), task("a"), task("b"), task("c"), task("d"))
        val before = changed(rules.addPart("w", "d", tasks, before = "c")).single()
        assertEquals(listOf("a", "b", "d", "c"), before.linkIds)
        assertEquals("[\"b\",\"c\"]", before.dependenciesJson)
        assertEquals(listOf("a", "b", "c", "d"), changed(rules.addPart("w", "d", tasks)).single().linkIds)
        assertTrue(changed(rules.addPart("w", "c", tasks)).isEmpty())
    }

    @Test
    fun `a loop through a plain wait is refused`() {
        val tasks = listOf(task("w", "a"), task("a"))
        assertEquals(LinkResult.Refused("That would make a loop"), rules.addPart("a", "w", tasks))
    }

    @Test
    fun `a list changed in place is read again`() {
        val tasks = mutableListOf(task("w", "a"), task("a"))
        assertEquals(listOf("a"), ids(rules.parts("w", tasks)))
        tasks[0] = task("w")
        assertTrue(rules.parts("w", tasks).isEmpty())
    }

    @Test
    fun `waits in order take turns, and the task can be named`() {
        val tasks = listOf(task("w", "a", "b").copy(partsInOrder = true), task("a"), task("b"))
        assertEquals(listOf(Blocker.EarlierPart("a", "w")), blockedTasks(tasks)["b"])
        assertEquals(listOf(QuickWhole("w", "w")), wholesIn(tasks))
    }

    @Test
    fun `a repeat copies a fresh ordered part and is still untouched`() {
        val sock = task("local:s", done = true).copy(freshEachRepeat = true)
        val previous = task("local:w").withPart("local:s")
        val renewed = freshSubtasks(listOf(previous, sock), previous, previous.copy(id = "local:w~1"))
        val copy = renewed.made.single()
        assertEquals(listOf(copy.id), renewed.next.linkIds)
        assertEquals(setOf("local:s"), renewed.old)
        assertTrue(partsKept(previous, renewed.next))
        assertFalse(partsKept(previous, renewed.next.withPart("local:other")))
        assertFalse(partsKept(previous, renewed.next.withoutPart(copy.id)))
        assertEquals(setOf(copy.id), untouchedSubtasks(listOf(previous, sock, renewed.next, copy), renewed.next))
    }

    @Test
    fun `the view once called Board is still found by that name`() {
        assertEquals("By status", BuiltInViews.BOARD.name)
        assertEquals(BuiltInViews.BOARD, offeredView("board", emptyList()))
        assertEquals(BuiltInViews.BOARD, offeredView("By status", emptyList()))
    }
}
