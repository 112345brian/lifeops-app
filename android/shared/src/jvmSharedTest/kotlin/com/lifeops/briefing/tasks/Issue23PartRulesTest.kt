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
        assertEquals(listOf("b", "a"), changed(rules.addPart("w", "b", waiting, before = "a")).single().partIds)
    }

    @Test
    fun `a loop two devices made is ignored by every reading`() {
        val both = listOf(task("a", "b"), task("b", "a"))
        assertTrue(rules.parts("a", both).isEmpty())
        assertTrue(rules.wholes("a", both).isEmpty())
        assertTrue(rules.allParts("a", both).isEmpty())
        assertTrue(rules.blockers("a", both).isEmpty())
        assertTrue(rules.openParts("a", both).isEmpty())
        val mixed = listOf(task("w", "p"), task("p", after = listOf("w")))
        assertTrue(waitingOn(mixed).isEmpty())
        assertTrue(rules.blockers("w", mixed).isEmpty())
        assertTrue(rules.blockers("p", mixed).isEmpty())
        val orders = listOf(
            task("x", "a", "b", ordered = true), task("y", "b", "a", ordered = true), task("a"), task("b"),
        )
        assertTrue(rules.blockers("a", orders).isEmpty())
        assertTrue(rules.blockers("b", orders).isEmpty())
    }

    @Test
    fun `a task in two wholes is counted once`() {
        val tasks = listOf(task("top", "x", "y"), task("x", "s"), task("y", "s"), task("s", done = true))
        assertEquals(listOf("x", "y", "s"), ids(rules.allParts("top", tasks)))
        assertEquals(listOf("x", "y"), ids(rules.wholes("s", tasks)))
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
        var whole = task("w")
        val others = listOf(task("a"), task("b"), task("c"), task("d"))
        fun add(part: String, before: String? = null) {
            changed(rules.addPart("w", part, others + whole, before)).forEach { whole = it }
        }
        add("a")
        add("b")
        add("c", before = "a")
        add("d", before = "a")
        assertEquals(listOf("c", "d", "a", "b"), whole.partIds)
        add("c")
        assertEquals(listOf("d", "a", "b", "c"), whole.partIds)
        add("c", before = "gone")
        add("a", before = "a")
        assertEquals(listOf("d", "a", "b", "c"), whole.partIds)
        whole = changed(rules.removePart("w", "a", others + whole)).single()
        assertEquals(listOf("d", "b", "c"), whole.partIds)
        assertTrue(changed(rules.removePart("w", "a", others + whole)).isEmpty())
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
