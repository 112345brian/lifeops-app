package com.lifeops.briefing.ui

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.withPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartsSectionTest {
    private fun task(id: String) = SyncTask(id, id, 3_600_000, earliestStartEpochMillis = 0)

    @Test
    fun `waiting on is cleaned, and blank is nothing`() {
        val waiting = task("a").waitingOnText(" the\u0000 bank ", 5)
        assertEquals("the bank", waiting.waitingOn)
        assertEquals(5L, waiting.checkAgainEpochMillis)
        val cleared = waiting.waitingOnText(" \u0000 ", 5)
        assertNull(cleared.waitingOn)
        assertNull(cleared.checkAgainEpochMillis)
        assertEquals(200, task("a").waitingOnText("x".repeat(5000), null).waitingOn?.length)
    }

    @Test
    fun `each reason is said`() {
        val tasks = listOf(task("a"), task("b"))
        val words = blockerWords(
            listOf(
                Blocker.OpenPart("a"), Blocker.OpenPart("b"), Blocker.WaitsFor("a"),
                Blocker.EarlierPart("b", "w"), Blocker.WaitingOn("post", null),
            ),
            tasks,
        )
        assertEquals(listOf("Waits for a, b", "After b", "Waiting on post"), words)
        assertEquals(emptyList<String>(), blockerWords(emptyList(), tasks))
    }

    @Test
    fun `never offered is the task, one it waits for either way, a finished one or a loop`() {
        val whole = task("box").withPart("part").copy(dependenciesJson = """["waited"]""")
        val tasks = listOf(
            whole, task("part"), task("waited"), task("free"), task("done").copy(completed = true),
            task("after").copy(dependenciesJson = """["box"]"""),
        )
        assertEquals(listOf("free"), waitCandidates(whole, tasks).map { it.id })
        assertEquals(setOf("part", "waited"), waitedFor(whole, tasks).mapTo(HashSet()) { it.id })
    }

    @Test
    fun `removing a wait takes out both kinds of link`() {
        val whole = task("w").withPart("a").copy(dependenciesJson = """["a","b"]""")
        val tasks = listOf(whole, task("a"), task("b"))
        assertEquals(listOf("b"), waitedFor(whole.withoutWait("a"), tasks).map { it.id })
        assertEquals(listOf("a"), waitedFor(whole.withoutWait("b"), tasks).map { it.id })
        assertEquals(whole, whole.withoutWait("gone"))
    }

    @Test
    fun `parts that wait backwards cannot be put in order`() {
        val whole = task("w").withPart("a").withPart("b")
        assertNull(inOrderRefusal("w", listOf(whole, task("a"), task("b"))))
        val backwards = listOf(whole, task("a").copy(dependenciesJson = """["b"]"""), task("b"))
        assertEquals("That would make a loop", inOrderRefusal("w", backwards))
        // A finished task holds nothing back.
        val over = listOf(whole, task("a").copy(dependenciesJson = """["b"]"""), task("b").copy(completed = true))
        assertNull(inOrderRefusal("w", over))
    }
}
