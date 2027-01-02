package com.lifeops.briefing.tasks

import com.lifeops.briefing.availability.dependencyChoices
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.availability.withDependencies
import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Issue23PartRulesTest {
    private val rules = DefaultPartRules
    private val loop = LinkResult.Refused("That would make a loop")

    private fun task(
        id: String, vararg parts: String, after: List<String> = emptyList(),
        done: Boolean = false, ordered: Boolean = false,
    ) = parts.fold(
        SyncTask(
            id, id, 60_000, earliestStartEpochMillis = 0, completed = done, partsInOrder = ordered,
            dependenciesJson = after.joinToString(",", "[", "]") { "\"$it\"" },
        ),
    ) { whole, part -> whole.withPart(part) }

    private fun changed(result: LinkResult) = (result as LinkResult.Done).changed
    private fun ids(tasks: List<SyncTask>) = tasks.map { it.id }

    @Test
    fun `a loop across parts and waits-for is refused`() {
        val tasks = listOf(task("w", "a"), task("a", "b"), task("b"), task("c", after = listOf("w")))
        assertEquals(loop, rules.addPart("b", "w", tasks))
        assertEquals(loop, rules.addPart("b", "c", tasks))
        assertEquals(loop, rules.setWaitsFor("b", listOf("c"), tasks))
        assertThrows(IllegalArgumentException::class.java) { tasks[2].withDependencies(listOf("w"), tasks) }
        assertEquals(emptyList<String>(), ids(dependencyChoices("b", tasks)))
    }

    @Test
    fun `a loop with the order of parts is refused`() {
        val tasks = listOf(task("w", "a", "b", ordered = true), task("a"), task("b"))
        assertEquals(loop, rules.setWaitsFor("a", listOf("b"), tasks))
        val waiting = listOf(task("w", "a", ordered = true), task("a", after = listOf("b")), task("b"))
        assertEquals(loop, rules.addPart("w", "b", waiting))
        assertEquals(listOf("b", "a"), changed(rules.addPart("w", "b", waiting, before = "a")).single { it.id == "w" }.partIds)
    }

    @Test
    fun `a loop two devices made is broken the same way by every reading`() {
        val both = listOf(task("a", "b"), task("b", "a"))
        // The smallest id comes out to the top level.
        assertEquals(listOf("b"), ids(rules.parts("a", both)))
        assertTrue(rules.wholes("a", both).isEmpty())
        assertEquals(listOf("b"), ids(rules.allParts("a", both.reversed())))
        assertTrue(rules.parts("b", both).isEmpty())
        assertTrue(rules.blockers("b", both).isEmpty())
        val mixed = listOf(task("w", "p"), task("p", after = listOf("w")))
        // The subtask link stands and the wait against it is ignored.
        assertEquals(mapOf("w" to listOf("p")), waitingOn(mixed))
        assertEquals(listOf(Blocker.OpenPart("p")), rules.blockers("w", mixed))
        assertTrue(rules.blockers("p", mixed).isEmpty())
        val orders = listOf(
            task("x", "a", "b", ordered = true), task("y", "b", "a", ordered = true), task("a"), task("b"),
        )
        // Both are x's, so only x's order counts.
        assertTrue(rules.blockers("a", orders).isEmpty())
        assertEquals(listOf(Blocker.EarlierPart("a", "x")), rules.blockers("b", orders))
    }

    @Test
    fun `a task claimed by two wholes has one parent`() {
        val tasks = listOf(task("top", "x", "y"), task("x", "s"), task("y", "s"), task("s", done = true))
        assertEquals(listOf("x", "y", "s"), ids(rules.allParts("top", tasks)))
        assertEquals(listOf("x"), ids(rules.wholes("s", tasks)))
        assertEquals(listOf("x", "y"), ids(rules.openParts("top", tasks)))
    }

    @Test
    fun `parts in order wait for the nearest open one, and so do their parts`() {
        val tasks = listOf(
            task("w", "a", "done", "b", ordered = true), task("a"), task("done", done = true),
            task("b", "deep"), task("deep"),
        )
        assertTrue(rules.blockers("a", tasks).isEmpty())
        assertEquals(listOf(Blocker.OpenPart("deep"), Blocker.EarlierPart("a", "w")), rules.blockers("b", tasks))
        assertEquals(listOf(Blocker.EarlierPart("a", "w")), rules.blockers("deep", tasks))
        assertTrue(rules.blockers("done", tasks).isEmpty())
    }

    @Test
    fun `waits-for and waiting on block, blank text does not`() {
        val tasks = listOf(
            task("a", after = listOf("b", "gone")).copy(waitingOn = "the post", checkAgainEpochMillis = 5),
            task("b"), task("c").copy(waitingOn = " "),
        )
        assertEquals(listOf(Blocker.WaitsFor("b"), Blocker.WaitingOn("the post", 5)), rules.blockers("a", tasks))
        assertTrue(rules.blockers("c", tasks).isEmpty())
        assertTrue(rules.blockers("gone", tasks).isEmpty())
    }

    @Test
    fun `parts are added, moved and removed`() {
        var all = listOf(task("w"), task("a"), task("b"), task("c"), task("d"))
        fun apply(result: LinkResult) {
            val by = changed(result).associateBy { it.id }
            all = all.map { by[it.id] ?: it }
        }
        fun whole() = all.first()
        fun add(part: String, before: String? = null) = apply(rules.addPart("w", part, all, before))
        add("a")
        add("b")
        add("c", before = "a")
        add("d", before = "a")
        assertEquals(listOf("c", "d", "a", "b"), whole().partIds)
        add("c")
        assertEquals(listOf("d", "a", "b", "c"), whole().partIds)
        add("c", before = "gone")
        add("a", before = "a")
        assertEquals(listOf("d", "a", "b", "c"), whole().partIds)
        apply(rules.removePart("w", "a", all))
        assertEquals(listOf("d", "b", "c"), whole().partIds)
        assertEquals(null, all.single { it.id == "a" }.parentId)
        assertTrue(changed(rules.removePart("w", "a", all)).isEmpty())
    }

    @Test
    fun `bad input is refused and changes nothing`() {
        val tasks = listOf(task("a", after = listOf("gone")))
        assertTrue(rules.addPart("a", "a", tasks) is LinkResult.Refused)
        assertTrue(rules.addPart("a", "", tasks) is LinkResult.Refused)
        assertTrue(rules.addPart("none", "a", tasks) is LinkResult.Refused)
        assertTrue(rules.removePart("none", "a", tasks) is LinkResult.Refused)
        assertTrue(rules.setWaitsFor("a", listOf("a"), tasks) is LinkResult.Refused)
        assertTrue(rules.setWaitsFor("a", listOf("nope"), tasks) is LinkResult.Refused)
        assertEquals("[]", changed(rules.setWaitsFor("a", listOf("gone"), tasks)).single().dependenciesJson)
    }
}
