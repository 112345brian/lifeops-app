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
        assertEquals(listOf("2 parts open", "Waiting for a", "After b", "Waiting on post"), words)
        assertEquals(emptyList<String>(), blockerWords(emptyList(), tasks))
    }

    @Test
    fun `existing tasks are offered only for a search, and never the task or its parts`() {
        val whole = task("box").withPart("box part")
        val tasks = listOf(whole, task("box part"), task("box two"), task("box done").copy(completed = true))
        assertEquals(listOf("box two"), partCandidates(whole, tasks, " box ").map { it.id })
        assertEquals(emptyList<SyncTask>(), partCandidates(whole, tasks, " \u0000 "))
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
